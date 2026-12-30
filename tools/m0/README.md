# M0 — 链路验证（PC 侧）

证明「改 manifest → 塞 dex → 对齐 → 重签 → 自检」这条链能跑通。**只做 Java 生命周期（M0a），没有 native `.so`（M0b）。**

## 目录

```
tools/m0/
├── src/com/ce2apk/m0/Axml.java        AXML 编辑器（字符串池追加 + application@name 改/插 + resource map）
├── src/com/ce2apk/m0/PatchTool.java   zip 手术 + 策略检查 + 自检
├── payload/java/src/com/ce2apk/Boot.java   Boot extends Application（打两行日志）
├── fixtures/
│   ├── hello.apk              正向夹具（无 android:name）—— 手工构建，见 mk-hello.sh
│   ├── hello/                 上面那个的源码（AndroidManifest.xml + MainActivity.java）
│   ├── mk-hello.sh            用 aapt2/javac/d8/zipalign/apksigner 构建 hello.apk
│   └── hermit-27.2.0.apk      反向夹具（有自定义 Application → 必须被拒绝）
├── build.sh                   编译 payload.dex + PatchTool/Axml
├── run.sh <in> <out> [soPath]          PatchTool → zipalign → apksigner → 产物自检
└── verify.sh <out> <pkg> [--no-so]      设备侧验收（无设备 → NOT_RUN）
```

## 环境变量覆盖（Windows Git Bash 与 Linux/CI runner 通用）

`build.sh` / `run.sh` 不再写死 Windows 路径，全部可用环境变量覆盖；CI 的 `build-apk` job 就是这么在 Ubuntu runner 上调它们的（JDK 来自 `actions/setup-java` 的 `JAVA_HOME`，SDK/build-tools 来自 runner 自带 Android SDK）。

| 变量 | 默认 | 用在哪 |
|---|---|---|
| `JDK` | `/d/Program Files/Eclipse Adoptium/jdk-11.0.26.4-hotspot` | `$JDK/bin/java`、`$JDK/bin/javac`、`$JDK/bin/keytool` |
| `SDK` | `/d/android_sdk` | 下面三个的默认值都从它推 |
| `BT` | `$SDK/build-tools/35.0.1` | `d8.jar` / `zipalign` / `apksigner.jar` 所在目录 |
| `AJ` | `$SDK/platforms/android-35/android.jar` | javac 的 `-classpath` / d8 的 `--lib` |
| `KS` | `tools/m0/ce2apk.jks` | 签名 keystore（`run.sh`） |
| `ZIPALIGN` | `$BT/zipalign`(+`.exe` on Windows) | 对齐与对齐校验 |
| `APKSIGNER_JAR` | `$BT/lib/apksigner.jar` | 签名与验签 |
| `PY` | Windows 先 `python`，其余先 `python3` | `run.sh` 里的产物自检内联脚本（只用标准库 zipfile/re） |

平台差异：`zipalign` 的 `.exe` 后缀只在 `$OSTYPE` 为 `msys*`/`cygwin*` 时加（Linux 直接用无后缀的二进制）；缺工具时会直接报错并提示用哪个变量覆盖。

CI 里的实际调用（`build-apk` job，Ubuntu）：

```bash
export SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/usr/local/lib/android/sdk}}"
export BT="$SDK/build-tools/$ANDROID_BUILD_TOOLS"
export AJ="$SDK/platforms/$ANDROID_PLATFORM/android.jar"
bash tools/m0/build.sh
bash tools/m0/run.sh tools/m0/fixtures/game.apk "stage/CE2APK-Game-v${VER}-arm64-test.apk" payload/native/out/libscan-arm64-v8a.so
```

> 注：`dynboot.sh`（自定义 Application 的动态 Bootstrap 分支）目前仍写死 Windows 路径，只在目标 APK 带 `android:name` 时才会被 `run.sh` 调到；CI 构建的 `fixtures/game.apk` 走静态分支，不涉及。

## 跑一遍

```bash
cd tools/m0
bash build.sh                                   # 编译 payload.dex + 工具
bash fixtures/mk-hello.sh                       # （可选）重建正向夹具
bash run.sh fixtures/hello.apk out/hello-patched.apk      # 正向：应成功
bash run.sh fixtures/hermit-27.2.0.apk out/x.apk         # 反向：应被拒绝（exit 3）
bash verify.sh out/hello-patched.apk com.ce2apk.hello --no-so     # 无设备 → NOT_RUN
```

## 动态 Bootstrap（自定义 Application）

`run.sh` 会先体检：

```
== [0/6] 体检：application@android:name
   发现自定义 Application：com.ce2apk.custom.MyApp
   dex 里：Lcom/ce2apk/custom/MyApp;  flags=0x1  final=false  super=Landroid/app/Application;
   动态 Bootstrap：Lcom/ce2apk/Boot;  flags=0x1  final=false  super=Lcom/ce2apk/custom/MyApp;
```

- 取到 `android:name`（`.MyApp` 这种相对名会按 manifest 的 package 补全）→ 用 `DexInfo` 看它是不是 **final**
- **final 直接拒绝**（`Hermit 27.2.0` 的 `HermitApplication` 就是 `public final`，没法继承）→ exit 3
- 非 final → `dynboot.sh` 生成 `com.ce2apk.Boot extends <目标>`：目标类只做「编译期桩」放进 `--classpath`，**不进产物 dex**（否则会跟 APK 里的真类重复定义），运行时由同一个 classloader 解析到真类
- 产物再校验一次 Boot 的 superclass 是否等于目标类

夹具：`fixtures/hello.apk`（无 android:name，静态分支）、`fixtures/custom.apk`（自定义 + 相对名，动态分支）、`fixtures/hermit-27.2.0.apk`（final，必须拒绝）。

## 当前结果（2026-12-29）

**正向 `hello.apk`**

```
[patch] application@name : (none) -> com.ce2apk.Boot   [自检 OK]
[patch] payload dex -> classes2.dex (1092 bytes)
[patch] dex 编号: 1..1 连续，新 dex = classes2.dex
[5/6] 产物自检
   dex: ['classes.dex', 'classes2.dex']
   Boot 类在 classes2.dex: True
   manifest: 1752 bytes, 含 Boot 字符串: True
   zipalign -c -p 4 : OK
   apksigner verify : OK   (v2 true / v3 true，minSdk 24 不签 v1)
[6/6] OK -> out/hello-patched.apk
```

`aapt2 dump xmltree` 回读：

```
E: application (line=5)
  A: android:label(0x01010001)="CE2APK Hello"
  A: android:name(0x01010003)="com.ce2apk.Boot"      ← 插进去的，resource id 对得上
```

**反向 `hermit-27.2.0.apk`**

```
[patch] REFUSE: 目标有自定义 Application: com.chimbori.hermitcrab.HermitApplication
        静态 Bootstrap（extends android.app.Application）会把它顶掉；
        需等下一轮的『动态 Bootstrap』（extends 目标类）才能支持。
exit=3
```

## M0b 原生库注入

在 tools/m0 下用 Git Bash 运行。run.sh 第三个参数是单个 ELF 文件，省略时沿用旧流程。脚本先检查 Application，拒绝 final 类，其余自定义类使用动态 Boot。静态和动态 Boot 都在 super.attachBaseContext 前调用 System.loadLibrary("util")。只有 JNI_OnLoad 打印 so_loaded。

```bash
bash run.sh fixtures/hello.apk out/hello-so.apk ../../payload/native/out/libscan-x86_64.so
bash verify.sh out/hello-so.apk com.ce2apk.hello
```

底层命令为 `java -cp build/classes com.ce2apk.m0.PatchTool patch <in.apk> <out.apk> <payloadDex> <targetClass|none> [soPath] [abi] [dyn]`。none 使用默认 com.ce2apk.Boot。带库时输出已对齐的未签名 APK。默认按 ELF e_machine 183、62、40 分别选择 arm64-v8a、x86_64、armeabi-v7a。可传 ABI 名或 abi=名称 强制覆盖。all 将同一文件写入三个目录，只适合检查布局，无法转换机器码。

同名 lib/<abi>/libutil.so 会被替换。其他条目保留原压缩方式。Build Tools 35.0.1 的 zipalign 帮助确认 -P 16 支持 16 KiB 页，偏移也满足 4 KiB 对齐。带库时使用 -P 16 4，末尾 4 指其他未压缩条目的字节对齐。无库时保留 -p 4。ZIP 对齐不能保证 ELF 段也兼容 16 KiB 页。

PatchTool 回读库的 STORED、大小和 CRC，并执行 zipalign -c。run.sh 在签名后检查库路径唯一、未压缩、内容逐字节一致、对齐、签名、DEX 编号和 Boot 类及清单。verify.sh 强停、清日志、启动后按 PID 和 CE2APK 标签读取本次日志，要求进程存活及 attach_enter、so_loaded、application_created。--no-so 仅跳过 so_loaded。没有设备时返回 NOT_RUN（2）。

### 实测摘录（emulator-5554，SDK 30，x86_64，页大小 4096）

```console
$ bash build.sh
OK -> /d/my/ce2apk/tools/m0/build
$ cp ../../payload/native/out/libscan-x86_64.so /tmp/x86_64.so
$ bash run.sh fixtures/hello.apk out/hello-so.apk /tmp/x86_64.so
   lib/x86_64/libutil.so STORED 5848 bytes OK
   zipalign -c -P 16 4 : OK
   apksigner verify : OK
== [6/6] OK -> out/hello-so.apk
$ bash verify.sh out/hello-so.apk com.ce2apk.hello
   12-29 10:47:10.104  6684  6684 I CE2APK  : [boot] so_loaded
PASS: 进程存活 + 所需 boot 日志都在
$ bash run.sh fixtures/custom.apk out/custom-so.apk /tmp/x86_64.so
== [6/6] OK -> out/custom-so.apk
$ bash verify.sh out/custom-so.apk com.ce2apk.custom
   12-29 10:47:43.878  6884  6884 I CE2APK  : [boot] so_loaded
PASS: 进程存活 + 所需 boot 日志都在
$ bash run.sh fixtures/hello.apk out/hello-patched.apk
== [6/6] OK -> out/hello-patched.apk
$ bash verify.sh out/hello-patched.apk com.ce2apk.hello --no-so
PASS: 进程存活 + 所需 boot 日志都在
$ bash verify.sh out/hello-patched.apk com.ce2apk.hello
缺少 [boot] so_loaded
FAIL: 缺日志或进程没起来
$ bash run.sh fixtures/hermit-27.2.0.apk out/hermit.apk; echo rc=$?
[patch] REFUSE: com.chimbori.hermitcrab.HermitApplication 是 final 类，无法继承 —— 这个包用动态 Bootstrap 做不了
rc=3
```

无库时 Boot 会记录 so_load_failed，应用仍能启动。另用已含同名旧库的夹具验证了覆盖。arm64-v8a 和 armeabi-v7a 已通过打包自检，未做设备验收。仅支持单体 APK。
