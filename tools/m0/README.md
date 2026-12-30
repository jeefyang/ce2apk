# M0 — 链路验证（PC 侧）

证明「改 manifest → 塞 dex → 对齐 → 重签 → 自检」这条链能跑通。**只做 Java 生命周期（M0a），没有 native `.so`（M0b）。**

## 不克隆仓库也能用：Release 里的 `ce2apk-pc-v<版本>.zip`

每次 GitHub Release 都带一个 PC 工具包 `ce2apk-pc-v<版本>.zip`（由 `python tools/pack_pc_tool.py` 生成，
CI 的 `build-apk` job 打进 `stage/`、release job 挂到 Release，`SHA256SUMS.txt` 里也有它）。

```bash
unzip ce2apk-pc-v0.8.3.zip && cd ce2apk-pc-v0.8.3
cat PC-TOOL-README.txt                       # 依赖 + 三条命令
bash tools/m0/build.sh                       # 需要 JDK 11+ 与 Android SDK
bash tools/m0/run.sh tools/m0/fixtures/game.apk out/game-patched.apk
```

包内布局 = 仓库相对路径（脚本靠 `dirname ../..` 找 ROOT），所以本 README 里所有命令都能直接用：

- `tools/m0/`：`build.sh` `run.sh` `dynboot.sh` `verify.sh` `test_pc_patcher.sh` `ce2apk.jks` `README.md` `src/com/ce2apk/m0/*.java`
- `payload/java/src/**`（Boot + core）、`payload/android/.../ui/**`（悬浮面板）、
  `payload/native/out/libscan-{arm64-v8a,armeabi-v7a,x86_64,x86}.so`（4 个 ABI，已编好）
- `core/c/ce2apk_core.c|.h`、`CHANGELOG.json`、`tools/m0/fixtures/{hello,game}.apk`（试手用；hermit 5 MB 夹具不带）
- **不带** `tools/m0/build/`、`out/`、`compat/`、`dist/`、`*.idsig`：第一次跑 `build.sh` 自己生成

本地重新生成（默认写 `dist/ce2apk-pc-v<版本>.zip`，同一份输入字节可复现）：

```bash
python tools/pack_pc_tool.py             # → dist/ce2apk-pc-v<版本>.zip
python tools/pack_pc_tool.py --out stage # CI 用法
python tools/pack_pc_tool.py --list      # 只列会打包哪些文件
```

## 目录

```
tools/m0/
├── src/com/ce2apk/m0/Axml.java        AXML 编辑器（字符串池追加 + application@name 改/插 + resource map）
├── src/com/ce2apk/m0/PatchTool.java   zip 手术 + 策略检查 + 自检（patch/--dyn/--so 多库）
├── src/com/ce2apk/m0/DexDefinal.java  清目标 Application 的 ACC_FINAL 并重算 dex 校验和
├── src/com/ce2apk/m0/DexInfo.java     dex 类表/标志位查询（体检用）
├── payload/java/src/com/ce2apk/Boot.java   Boot extends Application（打两行日志）
├── fixtures/
│   ├── hello.apk              正向夹具（无 android:name）—— 手工构建，见 mk-hello.sh
│   ├── hello/                 上面那个的源码（AndroidManifest.xml + MainActivity.java）
│   ├── mk-hello.sh            用 aapt2/javac/d8/zipalign/apksigner 构建 hello.apk
│   └── hermit-27.2.0.apk      反向夹具（有自定义 Application → 必须被拒绝）
├── build.sh                      编译 payload.dex + PatchTool/Axml/DexDefinal/DexInfo
├── dynboot.sh <targetClass> <out.dex>  生成「全量动态 Boot dex」：payload 全部类 + Boot extends 目标 + Overlay UI
├── run.sh <in> <out> [soPath]    自动配齐多 ABI 载荷 so → (final? DexDefinal) → dynboot → PatchTool → zipalign → apksigner → 产物自检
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
| `PY` | Windows 先 `python`，其余先 `python3` | `run.sh` 里的产物自检 / ABI 探测内联脚本（只用标准库 zipfile/re） |
| `SOS_DIR` | `payload/native/out` | 自动配载荷 so 时去哪找 `libscan-<abi>.so` |
| `CE2_LIST_SOS` | `0` | 设 `1` → 只打印识别到的 ABI / so 列表并退出（不打补丁，调试用） |

平台差异：`zipalign` 的 `.exe` 后缀只在 `$OSTYPE` 为 `msys*`/`cygwin*` 时加（Linux 直接用无后缀的二进制）；缺工具时会直接报错并提示用哪个变量覆盖。

CI 里的实际调用（`build-apk` job，Ubuntu）：

```bash
export SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/usr/local/lib/android/sdk}}"
export BT="$SDK/build-tools/$ANDROID_BUILD_TOOLS"
export AJ="$SDK/platforms/$ANDROID_PLATFORM/android.jar"
bash tools/m0/build.sh
bash tools/m0/run.sh tools/m0/fixtures/game.apk "stage/CE2APK-Game-v${VER}-arm64-test.apk" payload/native/out/libscan-arm64-v8a.so
```

> 注：`run.sh` 会把解析好的 `JDK` / `SDK` / `BT` / `AJ` 导出给子脚本（`dynboot.sh` 用同一套），所以 CI 里只要传 `JDK=${{ env.JAVA_HOME }}` + export `SDK/BT/AJ` 就够了。

## 跑一遍

```bash
cd tools/m0
bash build.sh                                   # 编译 payload.dex + 工具
bash fixtures/mk-hello.sh                       # （可选）重建正向夹具

# 单 so（旧行为，第三个参数给一个 .so）：纯 Java 夹具
bash run.sh fixtures/hello.apk out/hello-patched.apk
# 全量打包：不传第三个参数 → 按原包 lib/<abi>/ 自动配齐所有 ABI 的 libscan-<abi>.so
bash run.sh fixtures/hello.apk out/hello-patched.apk                   # 无 lib/ → 不带 so
bash run.sh ../../compat/apks/gba/retra-v1.5.2.apk out/gba/retra-patched.apk
bash run.sh ../../compat/apks/gba/lemuroid-v1.17.0.apk out/gba/lemuroid-patched.apk

# 先看看会配哪些 so（不打补丁）
CE2_LIST_SOS=1 bash run.sh ../../compat/apks/gba/retra-v1.5.2.apk out/x.apk

bash verify.sh out/hello-patched.apk com.ce2apk.hello --no-so     # 无设备 → NOT_RUN
```

载荷 so 目录默认 `payload/native/out/`（4 个 ABI：`armeabi-v7a` `arm64-v8a` `x86_64` `x86`），
用 `payload/native/build.sh` 生成（默认就编这 4 个）。原包有某个 ABI 但仓库里没对应 `libscan-<abi>.so`
→ `run.sh` 明确报错并 `exit 4`，不会糊弄一个半残的包。

## 动态 Bootstrap（自定义 Application）

`run.sh` 会先体检：

```
== [0/6] 体检：application@android:name
   发现自定义 Application：com.ce2apk.custom.MyApp
   dex 里：Lcom/ce2apk/custom/MyApp;  flags=0x1  final=false  super=Landroid/app/Application;
   动态 Bootstrap：Lcom/ce2apk/Boot;  flags=0x1  final=false  super=Lcom/ce2apk/custom/MyApp;
```

- 取到 `android:name`（`.MyApp` 这种相对名会按 manifest 的 package 补全）→ 用 `DexInfo` 看它是不是 **final**
- **final=true → 不再拒绝**：先跑 `DexDefinal <in.apk> <definal.apk> <dotted.Class>`，把目标 Application 的
  `ACC_FINAL` 清掉（同时重算 `classes*.dex` 的 SHA-1 校验和），后面全部以 `build/definal.apk` 为准
  （`Lemuroid` / `mGBA` / 多数 R8 混淆过的 Application 都是 final，这条路径现在是主路径）
- 非 final → 直接用原包
- 两种都走 `dynboot.sh <targetClass> <out.dex>`：产出**全量动态 Boot dex** —— `com.ce2apk.Boot extends <目标>`
  ＋ payload 全部类（`core` / `ui` 面板 / `ChangelogData`），目标类只做「编译期桩」放进 `--classpath`，
  **不进产物 dex**（否则会跟 APK 里的真类重复定义），运行时由同一个 classloader 解析到真类
- 产物再校验一次 Boot 的 superclass 是否等于目标类

夹具：`fixtures/hello.apk`（无 android:name，静态分支）、`fixtures/custom.apk`（自定义 + 相对名，动态分支）、
`fixtures/hermit-27.2.0.apk`（final → 现在也能打，靠 DexDefinal）。

## PC 全量打包器（多 ABI + 去 final + 全量动态 Boot）

`run.sh` 现在能一把打完「多架构 + 自定义 final Application + 带面板 UI」的包，流程：

| 步骤 | 做什么 |
|---|---|
| `[1/6]` | 读原包 `lib/<abi>/` 得到 ABI 列表 → 逐个配 `payload/native/out/libscan-<abi>.so`（缺就 `exit 4`） |
| `[0/6]` | `PatchTool --appname` 取 `application@android:name` → `DexInfo` 看 `final` 标志 → final 就 `DexDefinal` 去 `ACC_FINAL`（`build/definal.apk`）→ `dynboot.sh` 出全量动态 dex |
| `[2/6]` | `PatchTool patch <in> <out> <payload.dex> com.ce2apk.Boot [--dyn] --so a --so b …`（每个 `--so` 按 ELF 机器类型落到 `lib/<abi>/libutil.so`，STORED） |
| `[2b/6]` | 有 so → `zipalign -P 16 4`（16 KiB 页对齐）；无 so → `zipalign -p 4` |
| `[4/6]` | `apksigner` v1+v2+v3（仓库内置 `ce2apk.jks`） |
| `[5/6]` | 自检：每个 `lib/<abi>/libutil.so` 存在 / STORED / 与源 so 逐字节一致；dex 编号连续；`Lcom/ce2apk/Boot;`、`Lcom/ce2apk/ui/Overlay;`、`Lcom/ce2apk/core/Native;` 都进了 payload dex；manifest 含 `com.ce2apk.Boot`；`zipalign -c`、`apksigner verify` |

4 个 GBA 模拟器的实测（`emulator-5554`，x86_64 / API 30 / 1080×2340，2026-12-30，v0.8.2）：

| 原包 | Application | ABI | 路径 | 产物 | 装机 + 面板 |
|---|---|---|---|---|---|
| `retra-v1.5.2.apk` (46.9 MB) | 无（默认） | 4 | 静态 Boot + 4 so | `out/gba/retra-patched.apk` 47.4 MB | ✅ `[overlay] mounted mode=DECOR_VIEW`，面板「CE2APK v0.8.2 就绪」 |
| `lemuroid-v1.17.0.apk` (12.0 MB) | `…app.LemuroidApplication` **final** | 4 | DexDefinal + 动态全量 Boot + 4 so | `out/gba/lemuroid-patched.apk` 12.4 MB | ✅ 同上（`jni_ping=1 scannable=527`） |
| `mgba-android-0.3-huhao.apk` (26.8 MB，10 个 dex) | `hh.game.mgba_android.mGBAApplication` **final** | 4 | DexDefinal + 动态全量 Boot + 4 so | `out/gba/mgba03-patched.apk` 24.2 MB | ✅（`scannable=531`） |
| `mgba-android-0.9.0-alpha-bingbai.apk` (21.9 MB) | `com.mgba.bingbaihanji.MgbaApplication` **final** | 1（`arm64-v8a`） | DexDefinal + 动态全量 Boot + 1 so | `out/gba/mgba09-patched.apk` 22.2 MB | 未装（x86_64 模拟器装不了 arm64-only 包），仅打包自检 ✅ |

逐包日志、截图与遗留见 [`compat/gba-report.md`](../../compat/gba-report.md)。
`x86` 载荷 `payload/native/out/libscan-x86.so`（69,048 B，ELF32 Intel 80386，导出 `JNI_OnLoad`）就是为这 4 个多架构包补的。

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
