# CE2APK PC 桌面打包器（Windows exe）

把手机 APK 拖进窗口 → 自动体检 → 一键打补丁 → 导出可安装的 APK。**双击 `CE2APK-PC.exe` 就能用**，
不需要用户装 JDK / Android SDK / Git Bash —— 运行时（jlink）、引擎、payload、SDK 工具全在包里。

界面（深色，`docs/screenshots/pc-gui.png`）：`1. 选择 APK` → `2. 体检结果`（包名 / Application / minSdk / ABIs /
注入方式 / final 检测）→ `3. 导出与打包`（输出路径 + 开始打包 + 进度条）→ `4. 日志`（每步逐行）。

## 怎么用（给拿到 zip 的人）

1. 下载 Release 附件 `ce2apk-pc-gui-v<版本>-win64.zip`，解压到任意目录（例如 `D:\CE2APK-PC`）。
2. 双击 `CE2APK-PC.exe`。
3. 点「选择 APK…」（或把 .apk 拖进窗口）→ 自动体检：
   - 包名 / Application（无则显示「默认（无 android:name）」）/ minSdk / ABIs / 注入方式（静态 Bootstrap 或动态 Boot）/ final 检测；
   - 顶部「可打包 / 不可打包」结论标签（红字会写原因 + 建议）。
4. 输出路径默认 `<输入目录>\<原名>-patched.apk`，可改或用「另存为…」。
5. 点「开始打包」→ 进度条 + 日志走完（去 final / 动态 Boot / 注入 / 对齐 / 签名 / 自检）→ 弹窗提示，可「打开输出目录」。
6. 把导出的 APK 装到手机/模拟器：`adb install -r <输出.apk>`（或在手机上点安装），启动后屏幕右缘出现 CE 球，点开就是面板。

> Windows SmartScreen 可能提示「未知发布者」——exe 没做代码签名（APK 用的是仓库内置证书签的），选「更多信息 → 仍要运行」即可。
> 只支持 Windows x64。产物约 100 MB（自带 runtime + android.jar + d8.jar）。

## 它到底做了什么（= `tools/m0/run.sh` 的 Windows 版，纯 Java 无 bash）

1. `inspect`：解析 AndroidManifest（`Axml`）拿 package / application@android:name / minSdk，列 zip 里的 `lib/<abi>/` 目录，
   在 `classes*.dex` 里找目标 Application 的 access_flags 判断 `final`（不因为 minSdk<24 拒绝）。
2. 自定义 `Application`：
   - `final=true` → 调 `com.ce2apk.m0.DexDefinal` 去掉 `ACC_FINAL` 并重算 dex 校验和；
   - `DynBootBuilder`：把 `payload-src.zip` 解出来，用一个继承目标 Application 的 `Boot` + payload 全部类
     （core / ui 面板）编译成「全量动态 Boot dex」（javac 用自带 runtime 的 `jdk.compiler`，d8 用包里的 `d8.jar`）。
3. `com.ce2apk.m0.PatchTool patch <in> <raw.apk> <payload.dex> com.ce2apk.Boot [--dyn] --so …`：
   按原包每个 ABI 注入 `lib/<abi>/libutil.so`（STORED，16 KiB 页对齐）。
4. `zipalign.exe -P 16 4`（包里带）→ `apksigner.jar sign`（包里带，keystore 是 `ce2apk.jks`，与 Android 版、CI 同一个，
   所以产物能从 Patcher App 在线更新覆盖安装）→ `apksigner verify` 自检。

自带的资源（打进 jar 的 `/pcres/<name>`，首次用时解压到临时目录）：

| 资源 | 是什么 |
|---|---|
| `payload.dex` | 静态 payload（Boot + core + 悬浮面板 UI + ChangelogData） |
| `payload-src.zip` | payload 源码（`payload/java/src/**` + `payload/android/.../ui/**`），DynBootBuilder 编译动态 Boot 用 |
| `libscan-{arm64-v8a,armeabi-v7a,x86_64,x86}.so` | 4 个 ABI 的载荷 so |
| `android.jar`、`d8.jar`、`apksigner.jar`、`zipalign.exe` | Android SDK 35 / build-tools 35.0.1 里引擎要用的四个工具 |
| `ce2apk.jks` | 统一签名 keystore（alias `ce2apk`，密码 `android`） |
| `version.txt` | 当前版本号（来自根 `CHANGELOG.json`，界面右上角显示） |

## 开发构建（给改代码的人）

Windows Git Bash 下（JDK 21 才有 `jlink` / `jpackage`）：

```bash
bash tools/pc-gui/build.sh                # 全流程，约 40 秒
bash tools/pc-gui/build.sh --no-selftest  # 只出包
bash tools/pc-gui/build.sh --no-zip       # 不打 zip
```

脚本七步：

| 步 | 干什么 |
|---|---|
| 1 | 检查 JDK21（java/javac/jar/jlink/jpackage）、Android SDK（android.jar / d8.jar / apksigner.jar / zipalign.exe）、源码（要求 `src/com/ce2apk/pc/{Main,PatcherEngine}.java` 存在，缺了直接报错并把缺哪个打出来） |
| 2 | 资源 → `tools/pc-gui/build/resources/pcres/`：`payload.dex`（没有就先跑 `tools/m0/build.sh`）、`payload-src.zip`（现打 zip）、4 个 so、`android.jar`、`d8.jar`、`apksigner.jar`、`zipalign.exe`、`ce2apk.jks`、`version.txt`（读 `CHANGELOG.json`） |
| 3 | `javac -encoding UTF-8` 编译 `tools/pc-gui/src` + `tools/m0/src`（PatchTool/Axml/DexInfo/DexDefinal 一起进 jar） |
| 4 | `jar cfe build/app/CE2APK-PC.jar com.ce2apk.pc.Main -C classes . -C resources .`（脚本会确认 jar 里有 `pcres/payload.dex` 与 `pcres/payload-src.zip`） |
| 5 | `jlink --add-modules java.se,jdk.compiler,jdk.unsupported,jdk.crypto.ec,jdk.zipfs --strip-debug --no-header-files --no-man-pages --compress=zip-6`（`jdk.compiler` 是 DynBootBuilder 的 javac，缺了动态 Boot 会失败） |
| 6 | `jpackage --type app-image --name CE2APK-PC --main-jar CE2APK-PC.jar --main-class com.ce2apk.pc.Main --runtime-image build/runtime --app-version <ver> --dest tools/pc-gui/dist`（有 PIL 就用 `docs/icon/ce2apk-icon-1024.png` 生成 exe 图标），然后打 `dist/ce2apk-pc-gui-v<ver>-win64.zip`（顶层目录 `CE2APK-PC/`） |
| 7 | 自测：用 **app-image 里的 runtime** 跑 `EngineCli inspect` / `EngineCli patch compat/apks/gba/lemuroid-v1.17.0.apk out/pc-gui-lemuroid.apk` → 查 `lib/*/libutil.so` 有 4 个、`apksigner verify` 通过；再启动 `CE2APK-PC.exe`，等 4 秒看进程存活 → `docs/screenshots/pc-gui-launch.png`（整屏） |

产物：

```
tools/pc-gui/dist/CE2APK-PC/CE2APK-PC.exe       ← 双击运行（508 KB，带图标）
tools/pc-gui/dist/CE2APK-PC/app/CE2APK-PC.jar   ← 引擎 + GUI + /pcres 资源（≈39 MB）
tools/pc-gui/dist/CE2APK-PC/runtime/            ← jlink 裁出来的 JDK 21 运行时（≈64 MB）
tools/pc-gui/dist/ce2apk-pc-gui-v<ver>-win64.zip ← 上面整个目录（≈82 MB）
```

环境变量覆盖（默认值都是本机路径）：`JDK=` `SDK=` `BT=` `AJ=` `PY=` `PC_GUI_SRC=`（源码目录，调试/占位用）
`PC_GUI_OUT=`（app-image 输出目录）`PC_GUI_MODULES=`（jlink 模块）`PC_GUI_NO_ICON=1`（不要图标）。

> `tools/pc-gui/build/` 与 `tools/pc-gui/dist/` 是构建产物，**不入库**（`.gitignore` 里应有
> `/tools/pc-gui/build/` 与 `/tools/pc-gui/dist/`）。

## 源码分工

| 文件 | 干什么 |
|---|---|
| `src/com/ce2apk/pc/Main.java`、`UiTheme.java` | Swing GUI（深色主题、拖拽、SwingWorker 后台打包、日志区） |
| `src/com/ce2apk/pc/PatcherEngine.java` | 核心引擎：`inspect` / `patch`（去 final → 动态 Boot → 注入 → 对齐 → 签名 → 自检） |
| `src/com/ce2apk/pc/DynBootBuilder.java` | 编译「全量动态 Boot dex」（javac + d8） |
| `src/com/ce2apk/pc/EngineCli.java` | 无 GUI 自测入口：`inspect <apk>` / `patch <in> <out>` |
