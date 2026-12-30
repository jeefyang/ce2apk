# M7 真目标 APK 兼容性测试报告

> 后续（v0.8.2）：4 个 GBA 模拟器（Retra / Lemuroid / mGBA 0.3 / mGBA 0.9）走「PC 全量打包器」的实测见 [`gba-report.md`](gba-report.md) —— 点 1（多 ABI 载荷）与点 3（`dynboot.sh` 全量动态 dex）在那份报告里已经落地：`libscan-x86.so` 补齐、`run.sh` 自动配齐多 ABI 的 `--so`、`DexDefinal` 去 `ACC_FINAL`、`dynboot.sh` 产出含 `Overlay`/`core` 的全量动态 Boot。

- **测试时间**：2026-12-30
- **测试环境**：`emulator-5554`（Android 11 / API 30 / `x86_64`，`1080×2340`，440 dpi）
- **载荷版本**：
  - `payload.dex`：静态 Bootstrap（含完整 `core` + `ui` 面板，本次修复后 `300,372 B`）
  - `libscan-x86_64.so`（`61,352 B`）、`libscan-arm64-v8a.so`（`65,184 B`）、`libscan-armeabi-v7a.so`（`65,188 B`）
- **测试通道**：
  1. **官方 M6/M7 核心流水线**：`patcher/core`（`Patcher.inspect(apk)`、`Patcher.inspect(apk, so)`、`Patcher.patch`、`TamperScan`）及 `patcher/android` App（`com.ce2apk.patcher`）
  2. **PC M0 流水线**：`tools/m0/run.sh <in.apk> <out.apk> payload/native/out/libscan-x86_64.so`
  3. **多 ABI / 全量动态 Overlay 补充验证**：使用 `payload/native/out/libscan-{arm64-v8a,armeabi-v7a,x86_64}.so` 组合注入验证多架构打包与 `RetroArch` 全量动态 `Boot + Overlay` 实机表现

---

## 1. 兼容性总表

| APK | 包名 | Application | minSdk | ABI | 体检 | 打包 | 安装 | 启动 | 面板 | 备注 |
|---|---|---|---|---|---|---|---|---|---|---|
| `compat/apks/ppsspp.apk` (PPSSPP 1.17.1, 37.7 MB) | `org.ppsspp.ppsspp` | 默认（`null`） | 9 | `arm64-v8a`, `armeabi-v7a`, `x86_64` | **Core 拒**：`ERR_MIN_SDK_TOO_LOW`（无 so）/ `ERR_ABI_MISMATCH`（单 so）；`run.sh` 通过 | Core 拒（预期）；`run.sh` 单 so ✅；3-ABI 补丁 ✅ | ✅ (`303 ms`) | ✅（见 Vulkan 备注） | ✅ 球 + 横屏面板（已修截断） | `so_loaded`、`jni_ping=1 scannable=531 selftest=2`、`[overlay] mounted mode=DECOR_VIEW`；TamperScan 提示 `signature×10 · frida×4 · sourceDir×1`（含误报）；截图 `docs/screenshots/compat/ppsspp.png` |
| `compat/apks/retroarch.apk` (RetroArch 1.19.0, 168.7 MB) | `com.retroarch` | `com.retroarch.playcore.RetroArchApplication` (`final=false`) | 16 | `arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64` | **Core 拒**：`ERR_MIN_SDK_TOO_LOW`（无 so）/ `ERR_ABI_MISMATCH`（单 so）；`run.sh` 动态通过 | Core 拒（预期）；`run.sh` 单 so ✅（仅极简 Boot）；3/4-ABI + 全量动态 Overlay ✅ | ✅ (`233 ms`) | ✅ | `run.sh` 无面板（`dynboot.sh` 不含 UI）；全量动态 Boot ✅ 球 + 面板 | 缺 32 位 `x86` 载荷；实测发现 `RetroActivityFuture` 是 `NativeActivity`，已修 `Overlay.java` 零权限升级 `WINDOW_MANAGER_APP`；`so_loaded`、`jni_ping=1 scannable=515 selftest=2`；截图 `docs/screenshots/compat/retroarch.png` |
| `tools/m0/fixtures/hello.apk` (8.6 KB) | `com.ce2apk.hello` | 默认（`null`） | 24 | 无（纯 Java） | ✅ `OK` | ✅ Core / `run.sh` 均通过 | ✅ (`229 ms`) | ✅ | ✅ `DECOR_VIEW` | `so_loaded`、`jni_ping=1 scannable=513 selftest=2`、`[overlay] mounted mode=DECOR_VIEW` |
| `tools/m0/fixtures/custom.apk` (8.6 KB) | `com.ce2apk.custom` | `com.ce2apk.custom.MyApp` (`final=false`) | 24 | 无（纯 Java） | ✅ `OK` | Core 静态 dex 报 `ERR_NO_PAYLOAD`（需动态 dex）；`run.sh` ✅ | ✅ (`133 ms`) | ✅ | `run.sh` 无面板（`dynboot.sh` 不含 UI） | `so_loaded`、`[boot] application_created`；`patcher/android` 体检已补充“自定义，需动态 payload.dex”提示 |
| `tools/m0/fixtures/game.apk` (12.7 KB) | `com.ce2apk.game` | 默认（`null`） | 24 | 无（纯 Java） | ✅ `OK` | ✅ Core / `run.sh` 均通过 | ✅ (`138 ms`) | ✅ | ✅ `DECOR_VIEW` | `so_loaded`、`jni_ping=1 scannable=516 selftest=2`、`[overlay] mounted mode=DECOR_VIEW` |
| `tools/m0/fixtures/hermit-27.2.0.apk` (5.2 MB) | `com.chimbori.hermitcrab` | `com.chimbori.hermitcrab.HermitApplication` (`final=true`, `flags=0x11`) | 28 | 无（纯 Java） | **拒绝**：`ERR_FINAL_CLASS`（Core 与 `run.sh` exit=3 均拒绝） | 拒绝（预期行为） | — | — | — | `HermitApplication` 声明为 `final`，无法继承；TamperScan 命中 `signature×126 · frida×2 · CRC32×1` |

---

## 2. 逐包体检与运行实录

### 2.1 `compat/apks/ppsspp.apk`（PPSSPP 1.17.1）

- **基础信息**：`org.ppsspp.ppsspp`，1 个 dex（`classes.dex`），655 个 ZIP 条目，解压总大小 83 MB，无自定义 Application，`minSdk=9`，`targetSdk=33`，3 ABI（`arm64-v8a` 6 个 `.so`、`armeabi-v7a` 2 个 `.so`、`x86_64` 2 个 `.so`）。
- **`patcher/core` 体检结论（预期拒绝）**：
  - `Patcher.inspect(apk)` → `injectable=false`，`code=ERR_MIN_SDK_TOO_LOW`（`minSdk=9 < 24`）
  - `Patcher.inspect(apk, libscan-x86_64.so)` → `injectable=false`，`code=ERR_ABI_MISMATCH`（载荷架构与原包不匹配：单 `.so` 无法覆盖 3 ABI 多架构包）
  - `Patcher.patch(...)` → `ok=false`，`code=ERR_MIN_SDK_TOO_LOW`
  - `TamperScan` → `签名校验(signature×10) · Hook 检测(frida×4) · APK 自哈希(sourceDir×1)`
- **`tools/m0/run.sh` 单 ABI 打包**：`out/ppsspp-patched.apk`（37.9 MB），`zipalign -c -P 16 4` OK，`apksigner` v1+v2+v3 OK。
- **3-ABI 全覆盖打包验证**：注入 `lib/{arm64-v8a,armeabi-v7a,x86_64}/libutil.so`（STORED + 16 KB 对齐）产出 `out/ppsspp-multiabi-patched.apk`（38.1 MB），`zipalign -c -P 16 4` OK，`apksigner` v1+v2+v3 OK，覆盖 PPSSPP 全部 3 个 ABI。
- **模拟器运行日志**（`emulator-5554`，启动时加 `-feature -Vulkan` 规避宿主机模拟器 Vulkan 仿真崩溃）：
  ```text
  I CE2APK  : [boot] attach_enter
  I CE2APK  : [boot] so_loaded
  I CE2APK  : [boot] so_requested
  I CE2APK  : [boot] attach_return
  I CE2APK  : [boot] application_created
  I CE2APK  : [boot] proc=org.ppsspp.ppsspp main=true
  I CE2APK  : [boot] jni_ping=1 scannable=531 selftest=2
  I CE2APK  : [overlay] mounted mode=DECOR_VIEW
  I CE2APK  : [ui] il2cpp_probe result=<none>
  I CE2APK  : [overlay] panel_shown
  I CE2APK  : [overlay] panel_bounds mode=DECOR_VIEW loc=(0,0) scrim=2340x1080 visible=[0,0][2340,1080] insets=(136,0,0,0) pad=(164,22,28,22)
  ```
- **截图**：
  - 悬浮球：`docs/screenshots/compat/ppsspp-ball.png`
  - 面板（横屏修复后）：`docs/screenshots/compat/ppsspp.png`
  - Android 打包器体检实拍：`docs/screenshots/compat/patcher-ppsspp.png`

### 2.2 `compat/apks/retroarch.apk`（RetroArch 1.19.0）

- **基础信息**：`com.retroarch`，1 个 dex（`classes.dex`），8,658 个 ZIP 条目，解压总大小 304 MB，自定义 Application `com.retroarch.playcore.RetroArchApplication`（`flags=0x1`, `final=false`），`minSdk=16`，`targetSdk=28`，4 ABI（`arm64-v8a` / `armeabi-v7a` / `x86` / `x86_64` 各 1 个 `.so`）。
- **`patcher/core` 体检结论（预期拒绝）**：
  - `Patcher.inspect(apk)` → `injectable=false`，`code=ERR_MIN_SDK_TOO_LOW`（`minSdk=16 < 24`）
  - `Patcher.inspect(apk, libscan-x86_64.so)` → `injectable=false`，`code=ERR_ABI_MISMATCH`（4 ABI 多架构包，单 `.so` 被拒；且仓库中仅有 3 个架构的 `.so`，不含 32 位 `x86`）
  - `Patcher.patch(...)` → `ok=false`，`code=ERR_MIN_SDK_TOO_LOW`
  - `TamperScan` → `签名校验(getPackageInfo×1) · APK 自哈希(sourceDir×1)`
- **`tools/m0/run.sh` 打包与实机验证**：
  - 自动走 `dynboot.sh` 生成 `Boot extends com.retroarch.playcore.RetroArchApplication`（`classes2.dex` = 1,552 B），打包 `out/retroarch-patched.apk`（168.3 MB）成功；安装、启动无崩溃，logcat 输出完整 `[boot] attach_enter → so_loaded → so_requested → attach_return → application_created`。
  - 因 `dynboot.sh` 仅生成极简 `Boot` 未打入 `Overlay`/`ui`，`run.sh` 默认产物不显示悬浮球。
- **全量动态 Overlay + 3-ABI 验证**：
  - 编译继承 `RetroArchApplication` 的完整 `Boot + core + ui` dex（`300,428 B`）并注入 3 个 ABI 的 `libutil.so` 产出 `out/retroarch-overlay-patched.apk`（169.1 MB），`zipalign -c -P 16 4` 与 `apksigner` v1+v2+v3 均通过。
  - 修复 `Overlay.java` 对 `NativeActivity`（`RetroActivityFuture`）的兼容问题后，在零悬浮窗权限下自动升级为 `TYPE_APPLICATION_PANEL` 子窗口，悬浮球与面板均清晰渲染在 RetroArch GLES 主界面之上：
  ```text
  I CE2APK  : [boot] attach_enter
  I CE2APK  : [boot] so_loaded
  I CE2APK  : [boot] so_requested
  I CE2APK  : [boot] attach_return
  I CE2APK  : [boot] application_created
  I CE2APK  : [boot] proc=com.retroarch main=true
  I CE2APK  : [boot] jni_ping=1 scannable=515 selftest=2
  I CE2APK  : [overlay] mounted mode=DECOR_VIEW
  I CE2APK  : [ui] il2cpp_probe result=<none>
  I CE2APK  : [overlay] mounted mode=WINDOW_MANAGER_APP
  I CE2APK  : [overlay] upgraded NativeActivity -> WINDOW_MANAGER_APP
  I CE2APK  : [overlay] panel_shown
  I CE2APK  : [overlay] panel_bounds mode=WINDOW_MANAGER_APP loc=(0,145) scrim=1080x2195 visible=[0,145][1080,2340] insets=(0,0,0,0) pad=(28,22,28,22)
  ```
- **截图**：
  - 悬浮球：`docs/screenshots/compat/retroarch-ball.png`
  - 面板：`docs/screenshots/compat/retroarch.png`

### 2.3 Fixtures（`hello` / `custom` / `game` / `hermit-27.2.0`）

- **`hello.apk` & `game.apk`**：`patcher/core` 与 `tools/m0/run.sh` 体检/打包/安装/启动/面板全绿；`patcher/core/test.sh` 99/99 通过。
- **`custom.apk`**：`Patcher.inspect` 返回 `OK`（`com.ce2apk.custom.MyApp`，非 `final`）；使用内置静态 `payload.dex` 调用 `Patcher.patch` 返回 `ERR_NO_PAYLOAD`（`Boot` 父类不匹配 `MyApp`）；`tools/m0/run.sh` 走 `dynboot.sh` 打包/安装/启动通过（`[boot] so_loaded`），但因 `dynboot.sh` 不含 `Overlay` 无面板。Android 打包器体检截图见 `docs/screenshots/compat/patcher-custom.png`。
- **`hermit-27.2.0.apk`**：`com.chimbori.hermitcrab.HermitApplication` 为 `final` 类（`flags=0x11`），`Patcher.inspect` 返回 `ERR_FINAL_CLASS`，`tools/m0/run.sh` 返回 exit 3 拒绝，符合预期。

---

## 3. 本轮顺手修复的问题（`payload/android` & `patcher/android`）

1. **`NativeActivity` 画面下悬浮球不可见 + 迁移偏移 Bug（`payload/android/.../Overlay.java`）**
   - **现象**：RetroArch 主界面 `RetroActivityFuture` 继承自 `android.app.NativeActivity`（调用 `window.takeSurface(this)` 直接接管窗口 Surface，导致挂载在 `DecorView` 上的 Java View 完全不会绘制）；同时 `onActivityResumed` 首次回调时 `decorView.getWindowToken()` 尚为 `null`，`Overlay` 会直接落入 `DECOR_VIEW`。此外，从 `DECOR_VIEW` 迁移到 `WINDOW_MANAGER_*` 时，`FloatingBall` 残留的 `translationX/Y` 未归零，导致球被平移出自身 `132×132` 窗口范围外。
   - **修复**：
     - 在 `attachToWindowManagerInternal` 使用 `TYPE_APPLICATION_PANEL` 并绑定 `windowToken`（零权限即可叠在 `NativeActivity` 原生 Surface 之上）；
     - 若目标为 `NativeActivity` 且首次 `onActivityResumed` 尚未拿到 `windowToken`，在 `decor.post(...)` 等待 token 就绪后自动无感升级为 `WINDOW_MANAGER_APP`；
     - 在 `detachViewsOnly()` 与 `attachToWindowManagerInternal()` 重置 `floatingBall.setTranslationX(0f); setTranslationY(0f)`。
   - **验证**：RetroArch `RetroActivityFuture` 零权限下稳定显示悬浮球与面板（`docs/screenshots/compat/retroarch-ball.png`、`retroarch.png`）。
2. **横屏 1080p 手机面板动作按钮行被底部结果框截断（`payload/android/.../Panel.java`）**
   - **现象**：PPSSPP 横屏运行在 `2340×1080`（`density=2.75`，高 392 dp）上时，`searchControlsScroll` 使用与竖屏相同的 `minListPx = 96 dp`，留给控件区仅 `157 dp`，把第 4 行「首次扫描 / 再次扫描 / 撤销 / 对齐:4 / 清空」按钮下半截硬生生裁掉。
   - **修复**：横屏模式下将 `landMinListPx` 调整为 `64 dp`，使 4 行主控件（含全部 44 dp 按钮）完整显示不裁切，同时结果列表区仍保留约 `74 dp` 可视空间。
   - **验证**：重拍 `docs/screenshots/compat/ppsspp.png`，动作按钮完整无截断。
3. **Android 打包器体检未校验 `.so` ABI 与自定义 Application 报错含糊（`patcher/android/.../MainActivity.java`、`ErrorBridge.java`）**
   - **现象**：
     - `MainActivity.runInspect()` 此前仅调用单参 `Patcher.inspect(target)`，未传入已解析的 `payload.soFile`，多 ABI 包在 `minSdk >= 24` 时体检会误报“可注入”，点击打包后才报 `ERR_ABI_MISMATCH`。
     - 对 `custom.apk` 这类非 `final` 自定义 Application 包，手机端仅内置静态 `payload.dex`，点击打包失败报 `ERR_NO_PAYLOAD`（“缺少载荷”），文案容易误导用户。
     - `patcher/android/app/src/main/assets/payload/` 内置 `payload.dex` 与 `libscan-*.so` 为旧版本。
   - **修复**：
     - `runInspect()` 解析载荷后同步调用 `Patcher.inspect(target, payload.soFile)`，若与基础体检同时命中不同拒绝原因（如 PPSSPP 同时命中 `ERR_MIN_SDK_TOO_LOW` 和 `ERR_ABI_MISMATCH`）一并展示；
     - 体检与打包失败时对自定义 Application 给出明确的“需动态 `payload.dex` / 外部覆盖目录”提示；
     - 补齐 `ErrorBridge` 新增错误码兜底文案，并同步最新 `payload.dex` 与 3 架构 `libscan-*.so` 到 `assets/payload/`，Gradle 构建与 Android 11 实机启动体检均通过（`patcher-ppsspp.png`、`patcher-custom.png`）。

---

## 4. 发现的问题（范围外，待后续处理）

1. **`patcher/core` 单 `.so` 架构限制（预期行为 / 已知限制）**：
   - `ApkZip.supportsLibrary()` 仅允许纯 Java 包或单 ABI 包，真实大包（PPSSPP 3 ABI、RetroArch 4 ABI）使用单 `.so` 注入均被 `ERR_ABI_MISMATCH` 拒绝。
   - 后续若需支持多 ABI 真包，可在 `patcher/core` 将 `payloadSo` 扩展为 `Map<abi, File>` 映射并校验目标包全部 ABI 均被覆盖（同时需补齐 32 位 `libscan-x86.so` 才能覆盖 RetroArch 的 4 ABI）。
2. **`patcher/core` `minSdk >= 24` 硬门槛（预期行为）**：
   - PPSSPP（`minSdk=9`）与 RetroArch（`minSdk=16`）为兼容老系统设置了较低 `minSdk`，因此被 `ERR_MIN_SDK_TOO_LOW` 拒绝；实测二者在 Android 11 上注入 `minSdk 21/24` 载荷均可正常运行。若未来要支持此类老 `minSdk` 包（只保证在 Android 7+ 设备上运行），可考虑改为告警或提供开关。
3. **`tools/m0/dynboot.sh` 未打包 `Overlay` / `core` / `ui`**：
   - `dynboot.sh` 目前只编译一个 1.5 KB 的极简 `Boot` 类，导致所有含自定义 `Application` 的包（`custom.apk`、`retroarch.apk`）用 `tools/m0/run.sh` 注入后只能看到 `[boot]` 日志、没有悬浮球与面板；按 `patcher/core/test.sh` 的方式把 `payload/java/src/com/ce2apk/core` 与 `payload/android/.../ui` 一并编入动态 dex 即可工作。
4. **`TamperScan` 纯子串匹配存在明显误报**：
   - 在 `ppsspp.apk` 中命中 `Hook 检测(frida×4)` 实际源自域名后缀表字符串 `blackfriday`（包含 `frida`）；`signature` 命中大量 Java 泛型元数据 `Ldalvik/annotation/Signature;`。建议后续在 `patcher/core/src/com/ce2apk/patcher/TamperScan.java` 中增加词边界或更精确的特征串以降低误报率。
5. **宿主机 Android Emulator Vulkan 仿真不兼容 PPSSPP（环境问题，非 CE2APK 缺陷）**：
   - `tools/emulator.sh up` 默认 `-gpu swiftshader_indirect` 会开启 Vulkan 仿真；PPSSPP 启动查询 `VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PUSH_DESCRIPTOR_PROPERTIES_KHR [1000080000]` 时会触发宿主机模拟器进程 `abort`。加上 `-feature -Vulkan` 走 GLES 即可稳定启动并完成注入测试。
