# GBA 模拟器 PC 全量打包实测报告（v0.8.2）

- **测试时间**：2026-12-30
- **测试环境**：`emulator-5554`（Android 11 / API 30 / `x86_64`，`1080×2340`，440 dpi）
- **打包工具**：`tools/m0/run.sh`（PC 全量打包器：多 ABI 自动配 so + `DexDefinal` 去 final + `dynboot.sh` 全量动态 Boot）
- **载荷**：`payload.dex`（327,544 B，含 `core` + `ui` 面板 + `ChangelogData`）；
  so 四个 ABI —— `libscan-arm64-v8a.so` 65,184 B、`libscan-armeabi-v7a.so` 65,188 B、
  `libscan-x86_64.so` 61,352 B、**`libscan-x86.so` 69,048 B（本轮新增，ELF32 Intel 80386，导出 `JNI_OnLoad`）**
- **签名**：`tools/m0/ce2apk.jks`（alias `ce2apk`），`apksigner` v1+v2+v3
- **复现命令**（无需第三参数，`run.sh` 自己按原包 ABI 配齐 so）：

  ```bash
  bash tools/m0/build.sh
  bash tools/m0/run.sh compat/apks/gba/retra-v1.5.2.apk              out/gba/retra-patched.apk
  bash tools/m0/run.sh compat/apks/gba/lemuroid-v1.17.0.apk          out/gba/lemuroid-patched.apk
  bash tools/m0/run.sh compat/apks/gba/mgba-android-0.3-huhao.apk    out/gba/mgba03-patched.apk
  bash tools/m0/run.sh compat/apks/gba/mgba-android-0.9.0-alpha-bingbai.apk out/gba/mgba09-patched.apk
  ```

---

## 1. 总表

| 原包 | 包名 | minSdk | Application | ABI | dex | 打包 | 产物 | 安装/启动 | 面板 |
|---|---|---|---|---|---|---|---|---|---|
| `retra-v1.5.2.apk` 46,903,795 B | `com.retra.emulator` | 26 | 无（默认 `Application`） | arm64-v8a, armeabi-v7a, x86, x86_64 | 1 | ✅ 2.8 s | `out/gba/retra-patched.apk` 47,388,833 B · sha256 `73019dc11ccbbb3d…` | ✅ | ✅ 球 + 面板 |
| `lemuroid-v1.17.0.apk` 11,985,230 B | `com.swordfish.lemuroid` | 23 | `com.swordfish.lemuroid.app.LemuroidApplication` **final**（super=`LI5/b;` R8 混淆） | 4 | 2 | ✅ 11.1 s | `out/gba/lemuroid-patched.apk` 12,412,963 B · sha256 `61b7136b8e154756…` | ✅ | ✅ 球 |
| `mgba-android-0.3-huhao.apk` 26,813,119 B | `hh.game.mgba_android` | 22 | `hh.game.mgba_android.mGBAApplication` **final** | 4 | 10 | ✅ 15.5 s | `out/gba/mgba03-patched.apk` 24,156,229 B · sha256 `0f8b4e9fb57001f7…` | ✅ | ✅ 球 |
| `mgba-android-0.9.0-alpha-bingbai.apk` 21,915,378 B | `com.mgba.bingbaihanji` | 30 | `com.mgba.bingbaihanji.MgbaApplication` **final** | `arm64-v8a` **仅此一个** | 2 | ✅ 8.7 s | `out/gba/mgba09-patched.apk` 22,159,977 B · sha256 `e3cf814efdb6f755…` | —（arm64-only，x86_64 模拟器装不了） | — |

> 注：`out sha256` 每次构建都不同（ZIP 条目时间戳），**体积与自检结论稳定**；`scannable=NNN` 也随启动浮动几页。

三个自定义 `Application` 的包**全是 `final=true`**（`flags=0x11`）—— 以前的 `run.sh` 会 `exit 3` 拒绝，
现在走 `DexDefinal` 去 `ACC_FINAL` + 全量动态 Boot，全部打出来了。

---

## 2. 逐包实录

### 2.1 `retra-v1.5.2.apk`（Retra，静态 Boot，4 ABI）

```
== [1/6] 载荷 so（按原包 ABI 自动配齐）：4 个 / ABI=arm64-v8a armeabi-v7a x86 x86_64
   libscan-arm64-v8a.so → lib/arm64-v8a/libutil.so
   libscan-armeabi-v7a.so → lib/armeabi-v7a/libutil.so
   libscan-x86.so → lib/x86/libutil.so
   libscan-x86_64.so → lib/x86_64/libutil.so
== [0/6] 体检：application@android:name
   无 android:name（默认 Application）→ 走静态 Bootstrap
== [2/6] PatchTool 注入  (retra-v1.5.2.apk，payload=payload.dex，so=4 个)
== [2b/6] zipalign -P 16 4
== [5/6] 产物自检
   dex: ['classes.dex', 'classes2.dex']
   lib/arm64-v8a/libutil.so STORED 65184 bytes OK
   lib/armeabi-v7a/libutil.so STORED 65188 bytes OK
   lib/x86/libutil.so STORED 69048 bytes OK
   lib/x86_64/libutil.so STORED 61352 bytes OK
   Boot 类出现在: ['classes2.dex'] / Overlay 类出现在: ['classes2.dex'] / Native 类出现在: ['classes2.dex']
   manifest: 9072 bytes, 含 Boot 字符串: True
   zipalign -c -P 16 4 : OK
   apksigner verify : OK        (v2 true / v3 true)
== [6/6] OK -> out/gba/retra-patched.apk
```

`adb uninstall com.retra.emulator` → `adb install -r out/gba/retra-patched.apk` → `monkey` 启动 → `adb logcat -d -s CE2APK:*`：

```
12-30 10:24:01.410 27542 27542 I CE2APK  : [boot] attach_enter
12-30 10:24:01.410 27542 27542 I CE2APK  : [boot] so_loaded
12-30 10:24:01.410 27542 27542 I CE2APK  : [boot] so_requested
12-30 10:24:01.410 27542 27542 I CE2APK  : [boot] attach_return
12-30 10:24:01.453 27542 27542 I CE2APK  : [boot] application_created
12-30 10:24:01.454 27542 27542 I CE2APK  : [boot] proc=com.retra.emulator main=true
12-30 10:24:01.516 27542 27577 I CE2APK  : [boot] jni_ping=1 scannable=531 selftest=2
12-30 10:24:02.139 27542 27542 I CE2APK  : [overlay] mounted mode=DECOR_VIEW
12-30 10:24:02.446 27542 27542 I CE2APK  : [ui] il2cpp_probe result=<none>
```

- 截图：`docs/screenshots/gba-retra-patched.png`（球在右缘）、`docs/screenshots/gba-retra-panel.png`（点球后弹出面板，「CE2APK v0.8.2 就绪」+ 搜索/地址表/内存/设置 四页签）
- 无 `AndroidRuntime:E` 报错，进程存活；进程号与 `pidof` 一致

### 2.2 `lemuroid-v1.17.0.apk`（Lemuroid，final Application → DexDefinal + 全量动态 Boot，4 ABI）

```
== [0/6] 体检：application@android:name
   发现自定义 Application：com.swordfish.lemuroid.app.LemuroidApplication
   dex 里：Lcom/swordfish/lemuroid/app/LemuroidApplication;  flags=0x11  final=true  super=LI5/b;
   final=true → 先跑 DexDefinal 去掉 ACC_FINAL（否则没法继承它）
[definal] com.swordfish.lemuroid.app.LemuroidApplication flags 0x11 -> 0x01 in classes2.dex
   后续以去 final 的包为准：tools/m0/build/definal.apk
   动态 Bootstrap：Lcom/ce2apk/Boot;  flags=0x1  final=false  super=Lcom/swordfish/lemuroid/app/LemuroidApplication;
== [2/6] PatchTool 注入  (definal.apk，payload=payload-dyn.dex，so=4 个，dyn)
== [5/6] 产物自检
   dex: ['classes.dex', 'classes2.dex', 'classes3.dex']     ← 全量动态 Boot dex = classes3.dex
   Boot/Overlay/Native 类出现在: ['classes3.dex']
   zipalign -c -P 16 4 : OK
   apksigner verify : OK        (v1 true / v2 true / v3 true)
== [6/6] OK -> out/gba/lemuroid-patched.apk
```

```
12-30 10:24:12.503 28049 28049 I CE2APK  : [boot] attach_enter
12-30 10:24:12.504 28049 28049 I CE2APK  : [boot] so_loaded
12-30 10:24:12.505 28049 28049 I CE2APK  : [boot] attach_return
12-30 10:24:12.628 28049 28049 I CE2APK  : [boot] application_created
12-30 10:24:12.628 28049 28049 I CE2APK  : [boot] proc=com.swordfish.lemuroid main=true
12-30 10:24:12.702 28049 28110 I CE2APK  : [boot] jni_ping=1 scannable=536 selftest=2
12-30 10:24:12.958 28049 28049 I CE2APK  : [overlay] mounted mode=DECOR_VIEW
```

- 截图：`docs/screenshots/gba-lemuroid-patched.png`（Lemuroid Home + 右缘 CE 球）
- 结论：`final` 去掉了，`Boot extends LemuroidApplication` 正常继承，应用自己的 `onCreate` 也跑了（`application_created`），面板挂上

### 2.3 `mgba-android-0.3-huhao.apk`（mGBA 0.3 汉化版，final + 10 个 dex，4 ABI）

```
== [0/6] 体检：application@android:name
   发现自定义 Application：hh.game.mgba_android.mGBAApplication
   dex 里：Lhh/game/mgba_android/mGBAApplication;  flags=0x11  final=true  super=Landroid/app/Application;
   final=true → 先跑 DexDefinal 去掉 ACC_FINAL
[definal] hh.game.mgba_android.mGBAApplication flags 0x11 -> 0x01 in classes6.dex
== [2/6] PatchTool 注入  (definal.apk，payload=payload-dyn.dex，so=4 个，dyn)
== [5/6] 产物自检
   dex: ['classes.dex' … 'classes11.dex']     ← 原包 10 个 dex + 新 payload 全量动态 dex
   lib/arm64-v8a|armeabi-v7a|x86|x86_64/libutil.so STORED OK
   Boot/Overlay/Native 类出现在: ['classes11.dex']
   zipalign -c -P 16 4 : OK
   apksigner verify : OK        (v1 true / v2 true / v3 true)
== [6/6] OK -> out/gba/mgba03-patched.apk
```

```
12-30 10:24:25.671 28605 28605 I CE2APK  : [boot] attach_enter
12-30 10:24:25.672 28605 28605 I CE2APK  : [boot] so_loaded
12-30 10:24:25.748 28605 28605 I CE2APK  : [boot] application_created
12-30 10:24:25.749 28605 28605 I CE2APK  : [boot] proc=hh.game.mgba_android main=true
12-30 10:24:25.816 28605 28706 I CE2APK  : [boot] jni_ping=1 scannable=545 selftest=2
12-30 10:24:26.014 28605 28605 I CE2APK  : [overlay] mounted mode=DECOR_VIEW
```

- 截图：`docs/screenshots/gba-mgba03-patched.png`（mGBA 列表页 + CE 球）
- 小坑：首次启动 mGBA 会跳系统「所有文件访问」设置页（它要 `MANAGE_EXTERNAL_STORAGE`），那是 `com.android.documentsui`
  的界面，球不在它上面；`adb shell appops set hh.game.mgba_android MANAGE_EXTERNAL_STORAGE allow` + 返回键回到应用即可看到球
- 打包后体积 26.8 MB → 24.2 MB：ZIP 重写时旧 v1 签名文件（`META-INF/*.SF/*.RSA/*.MF`）被移除、部分条目重新压缩，属预期

### 2.4 `mgba-android-0.9.0-alpha-bingbai.apk`（mGBA 0.9.0 alpha，final，arm64-only）

```
== [1/6] 载荷 so（按原包 ABI 自动配齐）：1 个 / ABI=arm64-v8a
   发现自定义 Application：com.mgba.bingbaihanji.MgbaApplication（final=true）
   动态 Bootstrap → Dyn 全量 dex = classes3.dex
== [5/6] 产物自检：
   lib/arm64-v8a/libutil.so STORED 65184 bytes OK
   zipalign -c -P 16 4 : OK
   apksigner verify : OK        (v3 true；minSdk 30 上 v3 足够，v1/v2 未签)
== [6/6] OK -> out/gba/mgba09-patched.apk
```

- 原包只有 `arm64-v8a`，x86_64 模拟器**装不了**（`INSTALL_FAILED_NO_MATCHING_ABIS` 类），所以只做到「能打出自检通过的包」；
  真机 / arm64 模拟器的安装与面板验证留待后续。

---

## 3. 本轮修的东西（打包链路）

| 修的东西 | 说明 |
|---|---|
| `payload/native/out/libscan-x86.so`（新增） | 4 个 GBA 包里有 3 个带 `x86` 目录；以前缺这个 ABI 的载荷，`run.sh` 只能打单 ABI。`payload/native/build.sh` 默认 ABIS 加了 `x86`，并显式编出这个 so（其它 3 个 .so 未重编、字节未变） |
| `tools/m0/run.sh` 多 ABI 自动配 so | 不传第三参数时按原包 `lib/<abi>/` 列表配 `libscan-<abi>.so`，全走 `--so`；缺任一 → `exit 4` 并列出缺哪个；传了第三参数仍是旧单 so 行为 |
| `run.sh` 不再拒绝 final | `DexInfo` 报 `final=true` → 调 `DexDefinal`（`build/definal.apk`）→ 后续以它为准 → `dynboot.sh` 全量动态 dex → `PatchTool … --dyn` |
| `run.sh` 自检加强 | 逐个 so 校验（存在/STORED/内容与源一致）；新增 `Lcom/ce2apk/ui/Overlay;`、`Lcom/ce2apk/core/Native;` 断言；`CE2_LIST_SOS=1` 可只列 ABI/so 不打补丁；`SOS_DIR` 可换载荷目录 |
| `run.sh` 导出 `JDK/SDK/BT/AJ` | 子脚本 `dynboot.sh` 用同一套路径 |

> 注：`PatchTool.java`（`--dyn` / `--so` 多库）、`DexDefinal.java`、`dynboot.sh`（全量动态 dex）由 codex 线实现，本报告只做接线与实测。

---

## 4. 遗留 / 待办

1. `mgba-android-0.9.0-alpha-bingbai.apk` 只有 `arm64-v8a` → x86_64 模拟器装不上，装机与面板待 arm64 设备验证。
2. 三个 final Application 的包是「去 `ACC_FINAL` + 动态继承」跑通的；若某个 Application 在 `onCreate` 里做了
   `getClass().getSuperclass()` 之类的反射/签名校验，仍需单独看（本轮 3 个包都无异常）。
3. `lemuroid` 在没装过旧包时 `adb uninstall` 会报 `DELETE_FAILED_INTERNAL_ERROR`（包本来就不存在），无害。
4. `x86` 载荷只在模拟器（API 30, x86_64）上以 x86_64 分支跑过；32 位 `x86` 分支的 so 是被打进包里、且
   `lib/x86/libutil.so` 的 STORED/对齐/字节一致自检通过，但没有单独的 x86（32 位）模拟器实测。
5. ~~`tools/test_tools.sh` 的结构性断言把 `run.sh` 的 PatchTool 调用数写死成 `>= 3`~~ —— 已把该断言改为 `>= 2`
   （`run.sh` 现在只有 `--appname` 体检 + 统一的 `patch` 两处调用，`--so`/`--dyn` 在 `${PATCH_ARGS[@]}` 里动态拼），`bash tools/test_tools.sh` 回到 32 通过 / 0 失败。
6. codex 的 `bash tools/m0/test_pc_patcher.sh`（多 so 排列 / 重复 ABI / 冲突 / 旧位置参数 / DexDefinal 多 dex 与校验和）一并跑过：`multi-so permutations, duplicate ABI, collision and legacy OK` / `Lemuroid flags, SHA-1, Adler-32 and all other entries OK` / `multi-dex, compression, non-final and missing class OK`，rc=0。
