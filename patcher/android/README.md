# CE2APK Patcher Android App（M6 / M7）

手机端注入打包器 Android App（Gradle 8.11.1 + AGP 8.7.3 + JDK 21，100% 纯代码 UI，零 `res/layout` 与 `res/values` XML 资源）。

---

## 1. 目录结构

```text
patcher/android/
├── settings.gradle                                      # 根工程 ce2apk-patcher，包含 :app
├── build.gradle                                         # AGP 8.7.3
├── gradle.properties                                    # JDK 21 路径、useAndroidX=true（供 Shizuku AAR）
├── local.properties                                     # sdk.dir=D:\android_sdk
├── README.md                                            # 本文档
└── app/
    ├── build.gradle                                     # compileSdk 35 / minSdk 24 / targetSdk 35；引入 ../../core/src 与 Shizuku
    └── src/main/
        ├── AndroidManifest.xml                          # 声明 MainActivity（launcher）与 rikka.shizuku.ShizukuProvider
        ├── assets/payload/                              # 内置载荷（缺失时界面提示“缺载荷”）
        │   ├── payload.dex                              # 拷贝自 tools/m0/build/payload.dex
        │   ├── libscan-x86_64.so                        # 拷贝自 payload/native/out/libscan-x86_64.so
        │   ├── libscan-arm64-v8a.so                     # 拷贝自 payload/native/out/libscan-arm64-v8a.so
        │   └── libscan-armeabi-v7a.so                   # 拷贝自 payload/native/out/libscan-armeabi-v7a.so
        └── java/com/ce2apk/patcher/
            ├── MainActivity.java                        # 纯代码界面：SAF 选包 / 体检 / 打包进度 / 四级自检 / Shizuku
            └── app/
                ├── PatcherUiTheme.java                  # 纯代码深色主题 Token 与 View/Drawable 构造器
                ├── PayloadAssets.java                   # 载荷解析（优先外部目录覆盖，默认从 assets/payload 解压，按 ABI 选 .so）
                ├── ShizukuInstaller.java                # Shizuku 生命周期/权限、F-115 命令流水线、F-802..F-804 logcat 解析
                └── ErrorBridge.java                     # 安全桥接 PatcherErrors + F-116 pm install 错误码映射
```

核心逻辑通过 `sourceSets.main.java.srcDirs += '../../core/src'` 直接复用 `patcher/core/src` 中的 `Patcher`、`PatcherErrors` 与 **`TamperScan`（M7 反校验指纹扫描）**。

### M7 反校验提示（F-901）

- 在体检卡片（`2. 体检结果`）中新增独立黄色提示区（默认 `GONE`）。
- 体检时在后台工作线程遍历所选 APK 的全部 `classes*.dex`，读取字节后调用 `TamperScan.scan(dex)` 汇总命中并调用 `TamperScan.summary(hits)`（不阻塞 UI 线程，且不依赖 `Patcher.inspect` 是否成功）。
- 当 `summary` 非空时以黄字展示：`疑似有反校验：<summary>（仅提示，不会自动 patch）`；无命中时保持隐藏。

### 载荷位置说明

- 默认随包内置在 `app/src/main/assets/payload/`，运行时解压到 `filesDir/payload/` 并按目标包 ABI（优先与当前设备 ABI 交集）匹配对应的 `libscan-<abi>.so`。
- 若需要热替换载荷而不想重编 App，可将 `payload.dex` 与 `libscan-<abi>.so` 放至 `/sdcard/Android/data/com.ce2apk.patcher/files/payload/`，应用会优先读取该外部覆盖目录。
- 任一文件缺失或为空时，界面会以红字提示「缺载荷」并阻断打包（返回 `PatcherErrors.ERR_NO_PAYLOAD`）。

---

## 2. 构建命令与实测回显

> 仓库已带 Gradle wrapper（8.11.1）：任意平台直接 `cd patcher/android && ./gradlew assembleDebug`（需要 `JAVA_HOME` 指向 JDK 17+；本机 gradle.properties 已固定 JDK 21 路径）。
> CI 也在跑同一命令：见根目录 [`.github/workflows/ci.yml`](../../.github/workflows/ci.yml) —— push 到 main 出 artifact，推 tag `v*` 自动建 GitHub Release。

### 构建命令（Git Bash / MSYS2）

```bash
cd D:/my/ce2apk/patcher/android && \
  JAVA_HOME='D:\Program Files\Eclipse Adoptium\jdk-21.0.6.7-hotspot' \
  /d/tools/gradle-8.11.1/bin/gradle --no-daemon assembleDebug --console=plain
```

### 构建命令（PowerShell）

```powershell
cd D:\my\ce2apk\patcher\android
$env:JAVA_HOME = 'D:\Program Files\Eclipse Adoptium\jdk-21.0.6.7-hotspot'
& 'D:\tools\gradle-8.11.1\bin\gradle.bat' --no-daemon assembleDebug --console=plain
```

### 产出 APK

- `patcher/android/app/build/outputs/apk/debug/app-debug.apk`（已同步内置最新 M7 `assets/payload/payload.dex`）

### 实测构建回显

```text
> Task :app:compileDebugJavaWithJavac
> Task :app:dexBuilderDebug
> Task :app:mergeProjectDexDebug
> Task :app:packageDebug
> Task :app:assembleDebug

BUILD SUCCESSFUL in 7s
29 actionable tasks: 4 executed, 25 up-to-date
```

---

## 3. 安装、启动与截图验证

```bash
adb install -r patcher/android/app/build/outputs/apk/debug/app-debug.apk
adb shell am start -W -n com.ce2apk.patcher/.MainActivity
adb shell screencap -p /data/local/tmp/m6-app-main.png
adb pull /data/local/tmp/m6-app-main.png docs/screenshots/m6-app-main.png
adb shell rm /data/local/tmp/m6-app-main.png
```

- 实测设备：`emulator-5554`（Android 11 / API 30 / `x86_64`）
- 安装结果：`Performing Streamed Install` → `Success`
- 启动结果：`LaunchState: COLD`，`TotalTime: 410 ms`，`logcat -s AndroidRuntime:E` 无任何异常
- 截图路径：
  - `docs/screenshots/m6-app-main.png`：M6 主界面截图
  - `docs/screenshots/m7-patcher-tamper.png`：M7 体检卡片反校验提示实拍 —— 选中 `hermit-27.2.0.apk` 后后台扫描 `classes*.dex` 命中并以黄字显示 `疑似有反校验：签名校验(signature×126) · Hook 检测(frida×2) · APK 自哈希(CRC32×1)（仅提示，不会自动 patch）`；同时实测 `hello.apk` 无命中时提示框保持隐藏。
- **兼容性发现（供 `patcher/core` 参考）**：在 Android 11（API 30）上调用 `Patcher.inspect` 会抛出 `NoSuchMethodError: InputStream.readAllBytes()`（`patcher/core/src/com/ce2apk/patcher/ApkZip.java` 使用了 Android API 33+ 才有的 `InputStream.readAllBytes()`）；`MainActivity` 的反校验扫描独立于 `Patcher.inspect` 执行并采用 API 24 兼容流式读取，不受此问题影响。

---

## 4. Shizuku 集成状态（F-115 / F-116 / F-801..F-804）

- **依赖状态**：已从 Maven Central 成功引入 `dev.rikka.shizuku:api:13.1.5` 与 `dev.rikka.shizuku:provider:13.1.5`，并在 `AndroidManifest.xml` 中注册 `rikka.shizuku.ShizukuProvider`（`authorities="${applicationId}.shizuku"`）。
- **调用方式**：通过 `Shizuku.pingBinder()` / `Shizuku.checkSelfPermission()` 检测状态，已授权时通过 `IShizukuService.Stub.asInterface(Shizuku.getBinder()).newProcess(...)` 执行命令，按文档顺序串联：
  1. `pm uninstall <pkg>`
  2. `pm install -r <apk>`（输出 APK 写在 `getExternalFilesDir("out")`；若 shell 无权限读路径则自动降级为 `pm install -r -S <size>` 流式写入）
  3. `monkey -p <pkg> -c android.intent.category.LAUNCHER 1`
  4. 延迟等待启动后执行 `logcat -d -t 500`
- **降级逻辑**：当设备未启动或未连接 Shizuku（如当前模拟器 `emulator-5554` 未装 Shizuku）时，顶部与第 4 卡片显示「未连接 Shizuku」，自动降级为手动安装模式并展示输出 APK 绝对路径。
- **错误码映射（F-116）与崩溃指纹（F-803）**：
  - `ErrorBridge.mapPmInstallFailure` 覆盖 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`、`INSTALL_FAILED_UID_CHANGED`、`INSTALL_PARSE_FAILED_MANIFEST_MALFORMED`、`INSTALL_FAILED_NO_MATCHING_ABIS`、`INSTALL_FAILED_INSUFFICIENT_STORAGE` 等常见 `pm install` 错误，并结合 `PatcherErrors.message/advice` 展示。
  - `ShizukuInstaller.analyzeLaunchLogcat` / `analyzeFunctionLogcat` 按 F-802..F-804 检测 `CE2APK` / `[boot]` / `[boot] so_loaded` / `FATAL EXCEPTION` 及 `ClassNotFoundException`、`NoClassDefFoundError`、`UnsatisfiedLinkError`、`ActivityThread` 等堆栈指纹。

---

## 5. 当前未做 / 后续项

- **打包取消按钮**：当前未实现打包中途取消（按任务要求可后续补充）。
- **Shizuku 实机授权全链路实测**：`emulator-5554` 当前未安装/激活 Shizuku 服务，只验证了“未连接 Shizuku → 降级提示”路径；需要在安装并激活 Shizuku 的真机或模拟器上完成一次 `pm uninstall → pm install → monkey → logcat` 真跑验收。
- **与 `patcher/core` 联调**：当前 `MainActivity` 已接好 `Patcher.inspect` / `Patcher.patch` 与 `PatcherErrors` 契约，并对 `UnsupportedOperationException` 桩实现做了容错提示；待 `patcher/core` 实现合入后，用 `hello.apk` / `hermit-27.2.0.apk` 在手机端做一次全流程点按验证即可。
- **系统安装器 Intent 快捷跳转与原包回滚 UI**：目前降级模式给出输出 APK 路径供手动安装，未配置 `FileProvider` 拉起系统包安装器及原包备份回滚列表。

---

## 6. 本轮修复（UI 审查 P0 / P1 / P2）

- **[P0] 修复点击「开始打包」后台线程直调 `appendConsole` 崩 UI 与按钮锁死**（`MainActivity.java`）：
  - `appendConsole()` 增加主线程判断，后台线程自动切回 `runUiSafe(...)`（含 `isFinishing() || isDestroyed()` 防护）。
  - `runPatch()`、`runInspect()`、`copyPickedApkToCache()`、`runShizukuInstallAndVerify()` 全部以最外层 `try / finally` 复位 `setBusy(false)`，消除异常路径导致的按钮永久锁死。
- **[P1] Android 15 Edge-to-Edge `WindowInsets` 适配与旋转不杀任务**（`MainActivity.java`、`AndroidManifest.xml`）：
  - 为根视图注册 `OnApplyWindowInsetsListener`，动态应用 `WindowInsets.Type.systemBars() | displayCutout()`（API 24-29 兼容兜底）至顶栏 `header` 与滚动内容区（`scroll.setClipToPadding(false)`），避免状态栏、导航栏与挖孔裁切。
  - `AndroidManifest.xml` 为 `.MainActivity` 增加 `android:configChanges="orientation|screenSize|screenLayout|smallestScreenSize|keyboardHidden"`，屏幕旋转不再重建销毁后台打包/安装任务。
- **[P2] 补足 44dp 触控热区**（`MainActivity.java`、`PatcherUiTheme.java`）：
  - 顶栏可点击 `tvShizukuBadge` 与 `PatcherUiTheme.makeButton()` 统一保证 `minHeight >= 44dp`。
- **同步内置最新 `assets/payload/payload.dex`**，并通过 Gradle 构建与 `emulator-5554` 实测点击「开始打包」（无 `CalledFromWrongThreadException`，打包结束后按钮正常解锁，截图见 `patcher/android/screenshots/m8-patcher-fixed.png`）。

## 8. 第二轮 UI 审查修复（P2）

- **同步内置最新第二轮修复版 `assets/payload/payload.dex`**（264,160 bytes），经 Gradle 构建与 `emulator-5554` 启动实测无异常（截图见 `patcher/android/screenshots/r2-patcher-verified.png`）。
- **[P2] SAF 缓存清理、后台中断与跨线程安全**（`MainActivity.java`、`ShizukuInstaller.java`）：
  - `copyPickedApkToCache()` 复制新 APK 前自动清理 `cacheDir` 下历史 `input_*.apk` 缓存文件，并在复制循环检查线程中断。
  - `ShizukuInstaller.installLaunchAndVerify()` 在各阶段命令前与 `Thread.sleep(3500L)` 捕获 `InterruptedException` 后立即中止并返回中断报告，不再在 Activity 销毁后继续执行 `logcat -d -t 500`。
  - `selectedApkFile` / `selectedApkName` / `lastInspect` / `lastOutputApk` / `resolvedPayload` 补齐 `volatile`；新增 `submitWorker()` 捕获 `RejectedExecutionException` 并立即回滚 `setBusy(false)`；`runPatch()` 补全体检异常改打 `Log.w` + 控制台日志；`scanApkTamperInBackground()` 对已知大小 dex 按定长 `byte[]` 读取降低 2× 瞬时内存峰值。

## 9. 版本追踪与 App 内更新日志（v0.7.0）

- **单一数据源**：仓库根目录 `CHANGELOG.json` 记录 `version`（当前版本号）、`versionCode` 与 `releases[]`（每条的 `version` / `date` / `title` / `notes` 更新描述）。
- **构建自动注入**：`app/build.gradle` 在配置阶段用 `JsonSlurper` 解析 `CHANGELOG.json`，直接写入 `versionName` / `versionCode`；`syncChangelog` 任务把它拷成 `assets/changelog.json`（挂在 `preBuild` 前）。
- **App 内展示**：标题栏显示 `v0.7.0`；底部新增「5. 版本记录（更新日志）」卡片，后台读取 `assets/changelog.json`，由 `patcher/core/src/com/ce2apk/patcher/VersionHistory.java`（纯 Java，自带极简 JSON 解析）解析并按语义化版本号**从新到旧**排序，列出全部版本号、日期、标题与更新描述，当前安装版本标绿「当前」并描边高亮。
- **自测**：`bash patcher/core/test_version.sh`（36 断言：解析、倒序、版本比较、转义、非法输入、根 `CHANGELOG.json` 自洽性）。
- **实测**：`emulator-5554`（1080×2340）安装 v0.7.0 后截图 `docs/screenshots/v070-version-history.png`，日志 `[版本] 已加载 2 条版本记录，当前 v0.7.0`。
- **发新版流程**：`bash tools/release.sh <X.Y.Z> --title "标题" --note "描述"...`（改 `CHANGELOG.json` → 自测 → 构建 → 同步 `dist/` → commit + tag → push；失败自动回滚）。


## 10. 在线更新与版本号产物名（v0.8.0 / v0.8.1）

- **产物文件名带版本号**：`tools/release.sh` 与 CI 产出 `CE2APK-Patcher-v<version>.apk`、`CE2APK-Game-v<version>-arm64-test.apk`；App 内打包输出名也变为 `<原名>-patched-v<version>-<HHmmss>.apk`。
- **在线更新卡片（6. 在线更新）**：启动时自动（也可点「检查更新」）调用 GitHub API `repos/jeefyang/ce2apk/releases/latest`（`UpdateChecker.fetchLatest`，复用 `VersionHistory.compareVersions` 比版本）；有新版本时展示 Release 说明与「下载并安装 vX」按钮。
- **下载与安装**：`UpdateChecker.downloadApk` 直接下 Release 资产 `CE2APK-Patcher-*.apk` 到 `filesDir/updates/`（先写 `.part` 再改名，带进度条）；`ApkProvider`（纯代码 ContentProvider，authority `${applicationId}.apkprovider`，exported=false + grantUriPermissions）把 APK 以 `content://` 暴露给系统安装器；未授权「安装未知应用」时先跳 `ACTION_MANAGE_UNKNOWN_APP_SOURCES`。
- **统一签名**：`app/build.gradle` 的 debug/release 都使用仓库内置 `tools/m0/ce2apk.jks`（alias `ce2apk`，密码 `android`），本地与 CI 产物签名一致（证书 SHA-256 `5d8a2f32…3555`），在线更新下载的包可直接覆盖安装。
- **实测**：emulator-5554 上装 v0.8.0 → 启动自动发现 v0.8.1 → 下载 478.5 KB → 系统安装器弹出 Update 对话框 → 安装成功，`dumpsys package com.ce2apk.patcher` 显示 `versionName=0.8.1 versionCode=4`；截图 `docs/screenshots/v080-update-found.png`、`v080-unknown-sources-setting.png`、`v080-installer-dialog.png`、`v080-updated-to-081-done.png`、`v081-patched-app.png`。


## 11. 应用图标（v0.8.2）

- 图标母版与预览：`docs/icon/ce2apk-icon-1024.png`、`docs/icon/ce2apk-icon-preview.png`。
- Android 资源：`app/src/main/res/` —— 自适应图标（`mipmap-anydpi-v26/ic_launcher.xml` + `ic_launcher_round.xml`、`drawable/ic_launcher_{background,foreground,monochrome}.xml`、`values/ic_launcher_background.xml`）与旧版回退 `mipmap-{m,h,xh,xxh,xxxh}dpi/ic_launcher[_round].png`；Manifest 里 `android:icon` / `android:roundIcon` 指向它们。
- 实测：`emulator-5554` 应用抽屉显示新图标（`docs/screenshots/v081-app-icon.png`）。
