package com.ce2apk.patcher.app;

import android.content.pm.PackageManager;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

import moe.shizuku.server.IRemoteProcess;
import moe.shizuku.server.IShizukuService;
import rikka.shizuku.Shizuku;

/**
 * Shizuku binder management, F-115 install/launch pipeline, F-116 error mapping,
 * and F-802..F-804 launch + function logcat self-check.
 */
public final class ShizukuInstaller {
    public static final int REQUEST_CODE_SHIZUKU = 0x51A0;

    /** 静态 Bootstrap 类名：目标 APK 的 android:name 被改写成它。 */
    public static final String BOOT_CLASS = "com.ce2apk.Boot";
    /** 动态 Bootstrap 类名：目标自定位 Application 时由 DynBootDex 生成。 */
    public static final String DYN_BOOT_CLASS = "com.ce2apk.DynBoot";

    private ShizukuInstaller() {}

    public enum ConnectionState {
        NOT_CONNECTED,
        PRE_V11_UNSUPPORTED,
        PERMISSION_REQUIRED,
        READY
    }

    public static final class Status {
        public final ConnectionState state;
        public final String summary;

        public Status(ConnectionState state, String summary) {
            this.state = state;
            this.summary = summary;
        }
    }

    public static final class ShellResult {
        public final int exitCode;
        public final String stdout;
        public final String stderr;

        public ShellResult(int exitCode, String stdout, String stderr) {
            this.exitCode = exitCode;
            this.stdout = stdout == null ? "" : stdout;
            this.stderr = stderr == null ? "" : stderr;
        }

        public String combined() {
            if (stderr.isEmpty()) return stdout;
            if (stdout.isEmpty()) return stderr;
            return stdout + "\n" + stderr;
        }
    }

    public static final class StageCheck {
        public final boolean executed;
        public final boolean passed;
        public final String title;
        public final String detail;
        public final String advice;

        public StageCheck(boolean executed, boolean passed, String title, String detail, String advice) {
            this.executed = executed;
            this.passed = passed;
            this.title = title;
            this.detail = detail;
            this.advice = advice;
        }
    }

    public static final class DeployReport {
        public final boolean shizukuAvailable;
        public final StageCheck installCheck;
        public final StageCheck launchCheck;
        public final StageCheck functionCheck;
        public final String rawLog;

        public DeployReport(boolean shizukuAvailable,
                            StageCheck installCheck,
                            StageCheck launchCheck,
                            StageCheck functionCheck,
                            String rawLog) {
            this.shizukuAvailable = shizukuAvailable;
            this.installCheck = installCheck;
            this.launchCheck = launchCheck;
            this.functionCheck = functionCheck;
            this.rawLog = rawLog;
        }
    }

    public interface StepCallback {
        void onLog(String line);
    }

    public static Status getStatus() {
        try {
            if (!Shizuku.pingBinder()) {
                return new Status(ConnectionState.NOT_CONNECTED, "未连接 Shizuku");
            }
            if (Shizuku.isPreV11()) {
                return new Status(ConnectionState.PRE_V11_UNSUPPORTED, "Shizuku 版本过旧（< v11）");
            }
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                return new Status(ConnectionState.READY, "Shizuku 已连接（已授权）");
            }
            return new Status(ConnectionState.PERMISSION_REQUIRED, "Shizuku 已连接（未授权）");
        } catch (Throwable t) {
            return new Status(ConnectionState.NOT_CONNECTED, "未连接 Shizuku（" + t.getClass().getSimpleName() + "）");
        }
    }

    public static boolean requestPermissionIfNeeded() {
        try {
            if (!Shizuku.pingBinder() || Shizuku.isPreV11()) {
                return false;
            }
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                return true;
            }
            Shizuku.requestPermission(REQUEST_CODE_SHIZUKU);
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * F-115 order:
     * pm uninstall &lt;pkg&gt; -> pm install -r &lt;apk&gt; ->
     * monkey -p &lt;pkg&gt; -c android.intent.category.LAUNCHER 1 -> logcat -d -t 500
     */
    public static DeployReport installLaunchAndVerify(String packageName, File apkFile, StepCallback cb) {
        StringBuilder log = new StringBuilder();
        Status st = getStatus();
        if (st.state != ConnectionState.READY) {
            String msg = st.state == ConnectionState.PERMISSION_REQUIRED
                    ? "Shizuku 已连接但未授权，请先点击“申请 Shizuku 权限”"
                    : "未连接 Shizuku，已降级为手动安装模式";
            String pathHint = apkFile != null ? apkFile.getAbsolutePath() : "无输出 APK";
            appendLog(log, cb, "[Shizuku] " + msg);
            appendLog(log, cb, "[手动安装路径] " + pathHint);
            return new DeployReport(
                    false,
                    new StageCheck(false, false, "安装自检", msg, "请手动安装：" + pathHint),
                    new StageCheck(false, false, "启动自检", "未执行（需 Shizuku）", "手动安装并打开应用后观察悬浮球与 logcat"),
                    new StageCheck(false, false, "功能自检", "未执行（需 Shizuku）", "应用启动后通过悬浮面板验证扫描"),
                    log.toString()
            );
        }

        if (apkFile == null || !apkFile.isFile()) {
            return new DeployReport(
                    true,
                    new StageCheck(true, false, "安装自检", "输出 APK 不存在", "请先执行打包"),
                    new StageCheck(false, false, "启动自检", "未执行", ""),
                    new StageCheck(false, false, "功能自检", "未执行", ""),
                    "APK 文件不存在"
            );
        }

        String pkg = packageName == null ? "" : packageName.trim();

        if (Thread.currentThread().isInterrupted()) {
            return abortedReport(log, cb, null);
        }

        // Step 1: pm uninstall <pkg> (best-effort, original package might not be installed)
        if (!pkg.isEmpty()) {
            appendLog(log, cb, "$ pm uninstall " + pkg);
            ShellResult unRes = exec(new String[]{"pm", "uninstall", pkg}, null);
            appendLog(log, cb, "  exit=" + unRes.exitCode + " " + singleLine(unRes.combined()));
            if (Thread.currentThread().isInterrupted()) {
                return abortedReport(log, cb, null);
            }
        } else {
            appendLog(log, cb, "[跳过] 未获取到 packageName，跳过 pm uninstall");
        }

        // Step 2: pm install -r <apk> (fallback to streaming pm install -r -S <size> if shell lacks path read)
        appendLog(log, cb, "$ pm install -r " + apkFile.getAbsolutePath());
        ShellResult instRes = exec(new String[]{"pm", "install", "-r", apkFile.getAbsolutePath()}, null);
        String instOut = instRes.combined();
        appendLog(log, cb, "  exit=" + instRes.exitCode + " " + singleLine(instOut));
        if (Thread.currentThread().isInterrupted()) {
            return abortedReport(log, cb, null);
        }

        if (!isPmSuccess(instRes)) {
            if (instOut.contains("Permission denied") || instOut.contains("Failed to open") || instOut.contains("Unable to open")) {
                appendLog(log, cb, "$ pm install -r -S " + apkFile.length() + " < " + apkFile.getName());
                instRes = exec(new String[]{"pm", "install", "-r", "-S", String.valueOf(apkFile.length())}, apkFile);
                instOut = instRes.combined();
                appendLog(log, cb, "  exit=" + instRes.exitCode + " " + singleLine(instOut));
                if (Thread.currentThread().isInterrupted()) {
                    return abortedReport(log, cb, null);
                }
            }
        }

        if (!isPmSuccess(instRes)) {
            ErrorBridge.MappedError mapped = ErrorBridge.mapPmInstallFailure(instOut);
            appendLog(log, cb, "[安装失败] " + mapped.code + " | " + mapped.message + " | 建议: " + mapped.advice);
            return new DeployReport(
                    true,
                    new StageCheck(true, false, "安装自检", mapped.code + "：" + mapped.message, mapped.advice),
                    new StageCheck(false, false, "启动自检", "已中止（安装失败）", ""),
                    new StageCheck(false, false, "功能自检", "已中止（安装失败）", ""),
                    log.toString()
            );
        }

        StageCheck installOk = new StageCheck(true, true, "安装自检", "pm install 成功", "");

        if (pkg.isEmpty()) {
            return new DeployReport(
                    true,
                    installOk,
                    new StageCheck(false, false, "启动自检", "缺少包名，无法通过 monkey 启动", "请先执行体检以获取包名"),
                    new StageCheck(false, false, "功能自检", "未执行", ""),
                    log.toString()
            );
        }

        if (Thread.currentThread().isInterrupted()) {
            return abortedReport(log, cb, installOk);
        }

        // Clear old logcat buffer (best-effort) so launch markers come from this launch
        exec(new String[]{"logcat", "-c"}, null);
        if (Thread.currentThread().isInterrupted()) {
            return abortedReport(log, cb, installOk);
        }

        // Step 3: monkey -p <pkg> -c android.intent.category.LAUNCHER 1
        appendLog(log, cb, "$ monkey -p " + pkg + " -c android.intent.category.LAUNCHER 1");
        ShellResult launchRes = exec(
                new String[]{"monkey", "-p", pkg, "-c", "android.intent.category.LAUNCHER", "1"},
                null
        );
        appendLog(log, cb, "  exit=" + launchRes.exitCode + " " + singleLine(launchRes.combined()));

        // Wait up to 4 seconds for app boot & native library init (F-802: within 5s)
        try {
            Thread.sleep(3500L);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return abortedReport(log, cb, installOk);
        }
        if (Thread.currentThread().isInterrupted()) {
            return abortedReport(log, cb, installOk);
        }

        // Step 4: logcat -d -t 500
        appendLog(log, cb, "$ logcat -d -t 500");
        ShellResult logRes = exec(new String[]{"logcat", "-d", "-t", "500"}, null);
        String logcat = logRes.combined();
        appendLog(log, cb, "  已拉取 logcat（" + logcat.length() + " 字符）");

        StageCheck launchCheck = analyzeLaunchLogcat(pkg, launchRes, logcat);
        StageCheck funcCheck = analyzeFunctionLogcat(launchCheck.passed, logcat);

        return new DeployReport(true, installOk, launchCheck, funcCheck, log.toString());
    }

    private static DeployReport abortedReport(StringBuilder log, StepCallback cb, StageCheck installDone) {
        appendLog(log, cb, "[Shizuku] 任务已取消或页面已销毁，停止后续命令");
        StageCheck inst = installDone != null
                ? installDone
                : new StageCheck(false, false, "安装自检", "已中止（任务被中断）", "");
        return new DeployReport(
                true,
                inst,
                new StageCheck(false, false, "启动自检", "已中止（任务被中断）", ""),
                new StageCheck(false, false, "功能自检", "已中止（任务被中断）", ""),
                log.toString()
        );
    }

    /**
     * F-802 & F-803 launch self-check + stack fingerprint diagnosis.
     */
    static StageCheck analyzeLaunchLogcat(String pkg, ShellResult monkeyRes, String logcat) {
        String text = logcat == null ? "" : logcat;

        // Check F-803 crash fingerprints first
        boolean hasFatal = text.contains("FATAL EXCEPTION");
        if (hasFatal) {
            if (text.contains("ClassNotFoundException") && mentionsBootClass(text)) {
                return new StageCheck(true, false, "启动自检",
                        "命中崩溃指纹：ClassNotFoundException（dex 未进入类路径 / 编号冲突）",
                        "检查 F-108（classesN.dex 编号连续性与 Boot / DynBoot 类存在性）");
            }
            if (text.contains("NoClassDefFoundError")) {
                return new StageCheck(true, false, "启动自检",
                        "命中崩溃指纹：NoClassDefFoundError（动态 Bootstrap superclass 名不对）",
                        "检查相对名补全（F-104）");
            }
            if (text.contains("UnsatisfiedLinkError")) {
                return new StageCheck(true, false, "启动自检",
                        "命中崩溃指纹：UnsatisfiedLinkError（.so 加载失败：ABI / 对齐 / 压缩方式）",
                        "检查 F-109 / F-111（lib/<abi>/libutil.so STORED + 页对齐）");
            }
            if (text.contains("android.app.ActivityThread")) {
                return new StageCheck(true, false, "启动自检",
                        "命中崩溃指纹：FATAL EXCEPTION 于 ActivityThread（manifest 结构问题）",
                        "回滚并检查 AXML 写回自检");
            }
            return new StageCheck(true, false, "启动自检",
                    "检测到 FATAL EXCEPTION（应用自定义异常或签名/完整性校验命中）",
                    "查看 logcat 堆栈或按 F-9xx 排查签名校验");
        }

        boolean bootAttached = text.contains("[boot] attach_enter")
                || text.contains("[boot] application_created")
                || text.contains("CE2APK");

        if (monkeyRes.exitCode != 0 && !bootAttached) {
            return new StageCheck(true, false, "启动自检",
                    "monkey 启动失败（exit=" + monkeyRes.exitCode + "）：" + singleLine(monkeyRes.combined()),
                    "确认目标包存在 LAUNCHER Activity");
        }

        if (bootAttached) {
            return new StageCheck(true, true, "启动自检",
                    "应用启动正常，logcat 检测到 CE2APK / [boot] 标记且无 FATAL EXCEPTION",
                    "");
        }

        return new StageCheck(true, false, "启动自检",
                "未在 logcat 检测到 CE2APK 启动标记（进程可能未加载 Bootstrap）",
                "检查 AndroidManifest.xml 的 android:name 是否指向 " + BOOT_CLASS + " / " + DYN_BOOT_CLASS);
    }

    /**
     * 静态 Bootstrap（com.ce2apk.Boot）与动态 Bootstrap（com.ce2apk.DynBoot）都要能识别，
     * 两者的崩溃指纹完全相同，只是类名不同。
     */
    static boolean mentionsBootClass(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        return text.contains(BOOT_CLASS)
                || text.contains(DYN_BOOT_CLASS)
                || text.contains("Boot");
    }

    /**
     * F-804 function self-check based on native library load / scan readiness logs.
     */
    static StageCheck analyzeFunctionLogcat(boolean launchPassed, String logcat) {
        if (!launchPassed) {
            return new StageCheck(false, false, "功能自检", "未通过（启动自检未通过）", "请先修复启动问题");
        }
        String text = logcat == null ? "" : logcat;
        if (text.contains("[boot] so_load_failed")) {
            return new StageCheck(true, false, "功能自检",
                    "原生库加载失败（logcat 出现 [boot] so_load_failed）",
                    "检查 F-109 / F-111（.so ABI 与 STORED 页对齐）");
        }
        if (text.contains("[boot] so_loaded")) {
            return new StageCheck(true, true, "功能自检",
                    "原生扫描库已加载（[boot] so_loaded），可打开目标应用悬浮窗执行内存扫描",
                    "");
        }
        return new StageCheck(true, false, "功能自检",
                "未观测到 [boot] so_loaded 日志",
                "如目标包未含 native 库或仅注入 dex，请确认 .so 注入路径");
    }

    private static boolean isPmSuccess(ShellResult res) {
        return res.exitCode == 0 && res.combined().contains("Success");
    }

    private static ShellResult exec(String[] cmd, File stdinFile) {
        if (Thread.currentThread().isInterrupted()) {
            return new ShellResult(-1, "", "任务已中断");
        }
        IRemoteProcess proc = null;
        try {
            IBinder binder = Shizuku.getBinder();
            if (binder == null || !binder.pingBinder()) {
                return new ShellResult(-1, "", "Shizuku binder 不可用");
            }
            IShizukuService service = IShizukuService.Stub.asInterface(binder);
            if (service == null) {
                return new ShellResult(-1, "", "无法获取 IShizukuService");
            }
            proc = service.newProcess(cmd, null, null);
            if (proc == null) {
                return new ShellResult(-1, "", "Shizuku newProcess 返回 null");
            }

            final ParcelFileDescriptor outPfd = proc.getInputStream();
            final ParcelFileDescriptor errPfd = proc.getErrorStream();
            final ParcelFileDescriptor inPfd = proc.getOutputStream();

            final String[] stdoutHolder = new String[]{""};
            final String[] stderrHolder = new String[]{""};

            Thread tOut = new Thread(() -> stdoutHolder[0] = readAll(outPfd), "shizuku-stdout");
            Thread tErr = new Thread(() -> stderrHolder[0] = readAll(errPfd), "shizuku-stderr");
            tOut.start();
            tErr.start();

            if (inPfd != null) {
                try (OutputStream os = new ParcelFileDescriptor.AutoCloseOutputStream(inPfd)) {
                    if (stdinFile != null && stdinFile.isFile()) {
                        try (FileInputStream fis = new FileInputStream(stdinFile)) {
                            byte[] buf = new byte[32768];
                            int n;
                            while ((n = fis.read(buf)) > 0) {
                                os.write(buf, 0, n);
                            }
                            os.flush();
                        }
                    }
                } catch (IOException ignored) {
                }
            }

            int code = proc.waitFor();
            tOut.join(5000L);
            tErr.join(5000L);
            return new ShellResult(code, stdoutHolder[0], stderrHolder[0]);
        } catch (Throwable t) {
            return new ShellResult(-1, "", t.getClass().getSimpleName() + ": " + t.getMessage());
        } finally {
            if (proc != null) {
                try {
                    proc.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static String readAll(ParcelFileDescriptor pfd) {
        if (pfd == null) return "";
        try (InputStream is = new ParcelFileDescriptor.AutoCloseInputStream(pfd);
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    private static void appendLog(StringBuilder sb, StepCallback cb, String line) {
        sb.append(line).append('\n');
        if (cb != null) {
            cb.onLog(line);
        }
    }

    private static String singleLine(String s) {
        if (s == null) return "";
        return s.replace('\r', ' ').replace('\n', ' ').trim();
    }
}
