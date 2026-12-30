# CE2APK Android Payload UI (`payload/android`)

纯 Java 代码构建的 Android 载荷面板库（零 `res/layout`、零 `res/values` XML、零 AndroidX 依赖、零系统输入法）。

## 1. 页面与模块结构（M4/M5/M7）

源码位于 `lib/src/main/java/com/ce2apk/`：

- `Boot.java`：载荷入口 `Application`（独立编译用；`tools/m0/build.sh` 打包时使用 `payload/java` 下的 `Boot.java`）。
- `core/Native.java`：从 `payload/java/src/com/ce2apk/core/Native.java` 原样同步的 M1–M8 JNI 契约（含 `scanFirstBytes` / `scanUndo` / `scanCancel` / `scanProgress`、M8 精确 64 位整数接口 `scanFirstLong` / `scanNextLong` / `writeLong` 以及 `il2cppProbe` / `snapshotSave` / `snapshotLoad`）。
- `core/StructLayout.java`：从 `payload/java/src/com/ce2apk/core/StructLayout.java` 原样同步的结构体字段偏移推断与记录格式化工具（`guessFieldOffsets` / `describeRecord`）。
- `core/BytesPattern.java`：从 `payload/java/src/com/ce2apk/core/BytesPattern.java` 原样同步的字节搜索模式解析与格式化器（`parse` / `format` / `hasFixedByte`）。
- `core/StepInfer.java`：从 `payload/java/src/com/ce2apk/core/StepInfer.java` 原样同步的结构步长推断器（`infer(long[])`）。
- `core/ProbeResult.java`：从 `payload/java/src/com/ce2apk/core/ProbeResult.java` 原样同步的探针结果解析器（`parse` / `describe` / `suggestedAction`）。
- `core/ValueFormat.java`：从 `payload/java/src/com/ce2apk/core/ValueFormat.java` 原样同步的数值格式化/解析工具。
- `core/HexCodec.java`：从 `payload/java/src/com/ce2apk/core/HexCodec.java` 原样同步的 Hex 编解码工具（`formatAddr` / `hexByte` / `toHex` / `parseHex` / `ascii`）。
- `ui/Overlay.java`：悬浮宿主，支持 `TYPE_APPLICATION_OVERLAY` → Activity `WindowManager` → `DecorView` 降级挂载。
  - **M2 顶部裁剪修复**：动态监听 `WindowInsets`（`systemBars` + `displayCutout`）、结合 `getWindowVisibleDisplayFrame()`、宿主窗口屏幕坐标 `getLocationOnScreen()` 与 `status_bar_height` / `navigation_bar_height` 兜底计算安全边距；`Panel` 顶对齐且整体高度严格限制在可用安全区内，中间列表区独立滚动，不再出现顶栏被状态栏裁切的问题。
  - 面板显隐回调 `Panel.onPanelShown()` / `onPanelHidden()`，最小化时立即暂停地址表后台轮询与无操作自动收球计时器。
  - **M7 穿透态（F-701）**：支持 `enterPassthrough(5000)` / `exitPassthrough(...)` —— 收缩面板并给悬浮球窗口叠加 `WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE`（DecorView 降级模式下同时由 `FloatingBall.setPassthroughMode(true)` 放行触摸事件），5 秒后自动清除标志位、恢复悬浮球可点击状态并在面板/Toast 提示已自动恢复。
  - 启动时将 `Panel.isAutoRetractEnabled()` 持久化值同步至 `FloatingBall`。
- `ui/FloatingBall.java`：纯 Canvas 悬浮球（≥48dp 触控区、拖拽吸附边缘、闲置半缩进、**M7 穿透态**：半透明紫色外环 + `"穿"` 标记 + `onTouchEvent` 返回 `false` 不拦截触摸）。
- `ui/Keypad.java`：纯 Canvas 自绘内嵌键盘（0-9 / A-F / `.` / `-` / **`?`** / 退格 / 确定 / 清空 / `0x` 开关）；支持浮点强制十进制、Hex 地址/字节强制十六进制，以及 **M5 Bytes 字节通配模式**（`setBytesMode(true)` 锁定 `HEX+?`，启用 `0-9 / A-F / ?`，禁用 `.` 与 `-`）。
- `ui/UiStyle.java`：纯代码配色与圆角 Drawable 工具（含冻结行高亮底色 `BG_FROZEN_ROW`、探针强调色 `PROBE_PURPLE` / `BG_PROBE_ROW`、**F-406 小整数高亮色 `SMALL_INT_HIGHLIGHT`**、**F-407 步长提示色 `STEP_HINT_CYAN` / `STEP_HINT_BG`**）。
- `ui/ProbePanel.java`：**M3 新增纯代码探针进度与结果面板**：
  - **进度态**：显示目标地址与类型、已采样耗时与百分比进度条、以及「取消探测」按钮（调 `Native.probeCancel()`）；轮询每 200ms 在独立后台线程调用 `Native.probeRunning()` / `Native.probeResult()`，全程不阻塞主线程、不弹系统输入法。
  - **结果态**：通过 `ProbeResult.parse(...)` 解析结果串，展示 `describe()` 中文结论、原始 `verdict` 徽章、`samples / changes / periodMs / elapsedMs / orig / sentinel / restore` 明细。
  - **`RESTORE_FAILED` 警告**：当 `verdict == RESTORE_FAILED` 或 `!restoreOk` 时，弹出醒目红框红底警告条提示「原值没恢复回去」。
  - **一键跟进动作（按 `suggestedAction()` 分发）**：
    - `"freeze"` → 后台读取当前值并调 `Native.freeze(addr, type, val)`，同步更新地址表冻结态。
    - `"search_restored"` → 用 `ValueFormat.format(...)` 格式化恢复值，切回「搜索」页并自动填入精确搜索框。
    - `"remove"` → 从地址表移除该条目（若已冻结先解冻）。
    - `"none"` → 显示「知道了」关闭结果卡片。
- `ui/StructView.java`：**M8 新增纯代码结构体视图**：
  - 入口：`HexView` 快捷栏「结构体」按钮、地址表顶部「结构体」按钮，以及搜索页 `StepInfer` 步长提示标签（「疑似 NB 结构」点击直达）。
  - 参数区：起始地址（强制十六进制 `Keypad`）、步长（默认取 `StepInfer` 推断值，可手动改 `1~1024 B`）、条数（默认 `8`，可改 `1~64`）、类型切换（`i8 / i16 / i32 / i64 / f32 / f64` 实时重解析）、表格/明细视图切换与 `◀上页 / 下页▶` 翻页（按 `±stride×count` 步进）。
  - 解析管线：后台 `ioExecutor` 调用 `Native.readBytes(addr, stride * count)` 读取连续内存块，经 `StructLayout.guessFieldOffsets` 识别变化字段偏移并高亮表头，经 `StructLayout.describeRecord` 输出每条记录的完整字段串；点击任意记录地址可直跳 `HexView`。
- `ui/HexView.java`：虚拟化 Hex 内存视图：
  - 入口：地址表行点击地址 / `HEX` 按钮、搜索结果行长按、或直接切「内存」页签；快捷栏提供「结构体」入口直切 `StructView`。
  - 展示：每行 8 字节，包含 **64 位地址列（`HexCodec.formatAddr`）+ 8 字节 Hex 列（`HexCodec.hexByte`）+ ASCII 列（`HexCodec.ascii`）**，以目标地址为中心默认展示 ±64 字节，支持 ±16KB 虚拟化滚动。
  - 懒读缓存：基于框架 `ListView` + `ViewHolder` + `LruCache` 按 **256B 对齐块**在后台单线程调用 `Native.readBytes(chunkBase, 256)` 懒加载；读不到（返回 `null`）安全显示 `—` 不崩溃。
  - 跳转：点击顶部地址框或「跳转」按钮弹自绘 `Keypad`（强制十六进制）跳往任意地址；另提供 `-64 / -8 / 居中 / +8 / +64` 快捷微调与「刷新」。
  - 单字节编辑：点击任意可读字节 → 弹 `Keypad`（限制 2 位 hex）→ `HexCodec.parseHex` 校验 → 后台 `Native.writeBytes` 写 1 字节 → 回读刷新当前块并同步刷新地址表。
- `ui/Panel.java`：四页签主面板（**搜索 / 地址表 / 内存 / 设置**，竖屏上下 / 横屏左右自适应）：
  1. **搜索页（Tab 0）**：
     - `i8 / i16 / i32 / i64 / f32 / f64 / Bytes` 类型选择、全局 `0x` 开关、全部首次/再次扫描模式、`Native.scanFirst` / `scanNext` / `scanFirstLong` / `scanNextLong` / `scanFirstBytes` / `scanUndo` / `scanCancel` / `scanProgress` / `resultCount` / `resultAddrs` / `readRaw` / `readBytes` / `write` / `writeLong` / `clear`。
     - **M8 64 位精确整数通道**：整数类型（`i8` / `i16` / `i32` / `i64`）在输入能解析为精确 `long`（十进制 / 十六进制 / 负数，规则与 `ValueFormat` 契约一致，避免 `double` 超过 `2^53` 丢精度）时，首次扫描 / 再次扫描 / 改值 / 步进器写入统一走 `Native.scanFirstLong` / `Native.scanNextLong` / `Native.writeLong`；浮点类型（`f32` / `f64`）或解析不出 `long` 时仍走 `ValueFormat.parse` + `Native.scanFirst` / `scanNext` / `write`，原有越界与 `NaN` 行为不变。
     - **M5 数值步进器（`±` 按钮）**：搜索结果行与地址表行的数值框两侧均提供 `−` / `+` 步进按钮（触控区均 `≥ 44dp × 44dp`）：
       - **整数（`i8` / `i16` / `i32` / `i64`）**：短按 `±1`，长按（`≥ 420ms`）每 `150ms` 连续 `±10`；走 `Native.writeLong` 精确写回。
       - **浮点（`f32` / `f64`）**：短按 `±0.1`，长按连续 `±1.0`（使用 `BigDecimal` 计算避免十进制尾数噪声）；走 `Native.write` 写回。
       - **范围与安全校验**：写入前按 `ValueFormat.parse` 校验类型范围并拦截 `i64` 溢回与 `NaN`/`Infinity`；越界直接拒写、停止长按连发并弹短提示 Toast；写入成功后原地刷新该行（若该地址已冻结，同步更新 `Native.freeze` 目标值，且不中断长按手势）。
     - **M4 扫描进度与取消**：首次扫描 / 再次扫描 / Bytes 扫描在后台线程阻塞执行期间，按钮区下方自动展开进度条行（「扫描中… XX%」+ 进度条 +「取消」按钮）；独立轮询线程每 **150ms** 调用 `Native.scanProgress()` 更新百分比，扫描结束自动隐藏；点击「取消」通过独立取消线程立即调用 `Native.scanCancel()`，取消后 UI 自动恢复可用状态。
     - **M4 扫描撤销**：按钮区新增「撤销」按钮，后台调用 `Native.scanUndo()`；返回 `1` 时刷新命中计数、步长提示与结果列表，返回 `0`（无可撤销项）弹出短 Toast 提示「没有可撤销的扫描」。
     - **M5 Bytes 字节序列搜索**：选中 `Bytes` chip 后，点击输入框弹出 `Keypad`（`HEX+?` 模式，支持 `0-9 / A-F / ?`），输入自动按两字符分组显示（如 `41 ?? 4B`）；「首次扫描」先用 `BytesPattern.parse(...)` 与 `hasFixedByte()` 校验（非法或全 `??` 弹 Toast 拒绝），合法则调用 `Native.scanFirstBytes(bp.pat, bp.mask)`；结果行通过 `Native.readBytes` + `HexCodec.toHex` 显示十六进制字节片段（点击行直达 Hex 视图）；`Bytes` 类型与结果下「再次扫描」自动置灰不可用。
     - **F-406 小整数高亮**：结果列表中 `i16` / `i32` 值落在 `1..0x200` 区间时，数值使用 `UiStyle.SMALL_INT_HIGHLIGHT`（亮薄荷绿）高亮显示。
     - **F-407 结构步长提示**：命中数 `>= 8` 时，取前 64 个候选地址调用 `StepInfer.infer(addrs)`，返回值 `> 0` 在「命中 N」旁展示「疑似 NB 结构」青色小标签，返回 `0` 不显示。
     - 结果行统一使用 `HexCodec.formatAddr` 格式化地址；标量行支持 `−` / `+` 步进器、点击值框改值、长按打开 Hex 视图、点击 **`探` 按钮发起 2000ms 探针**（探测中变为 `停` 支持取消）、点击 `+表` 去重加入与地址表共享的同一份 `addressEntries` 列表。
  2. **地址表页（Tab 1）**：
     - 与搜索页共享同一份 `addressEntries` 数据，页签显示条目数与冻结数（如 `地址表 (2❄1)`）。
     - 顶栏下方新增快捷工具行：**「结构体」**（以首条地址与 `StepInfer` 推断步长进入 `StructView`）、**「存快照」**（调 `Native.snapshotSave(getCacheDir()/ce2apk_scan.snap)`）与 **「读快照」**（调 `Native.snapshotLoad(...)` 载入候选集并刷新搜索页供再次扫描）。
     - 每行显示：描述（点击可弹零输入法快捷标签栏改名：`金币 / HP / MP / 数量 / 坐标 / 属性`）、类型标签、地址（`HexCodec.formatAddr`，点击跳 Hex 视图）、**`−` / 值 / `+` 步进条**（点击值走 `Keypad` + `Native.writeLong`/`write`，点击 `±` 步进并若冻结中同步更新 `Native.freeze`）、`HEX` 按钮、**`探针` 按钮**（点击调 `Native.probeStart(addr, type, 2000)`，探测中变为 `停探` 点击调 `Native.probeCancel()`）、冻结开关、删除按钮。
     - **后台周期刷新**：面板打开且位于地址表页时，每 500ms（可在设置页调为 100/250/500/1000ms）在后台线程批量调用 `Native.isMapped` + `Native.readRaw` + `Native.frozenCount` 并原地更新文本，不在主线程读内存、不重建行 View。
     - **真冻结接线**：点击冻结按钮在后台线程调用 `Native.freeze(addr, type, val)` / `Native.unfreeze(addr)`；顶栏「恢复全部」与「清空」调用 `Native.unfreezeAll()`；删除冻结项时先 `Native.unfreeze`。
     - **冻结醒目区分**：冻结行切换暖琥珀底色、粗琥珀边框、`❄ 冻结中` 徽章、琥珀色数值与 `❄ 已冻` 按钮，一眼可见。
  3. **内存页（Tab 2）**：挂载 `HexView`。
  4. **设置页（Tab 3，M7 收尾）**：
     - **「恢复全部（解除全部冻结）」按钮**：后台调用 `Native.unfreezeAll()`，清空地址表全部冻结标记与徽章并弹出 Toast 提示（地址表页顶栏亦提供「恢复全部」快捷按钮）。
     - **穿透模式（F-701）**：点击后缩回悬浮球并开启 5 秒穿透态（设置 `FLAG_NOT_TOUCHABLE`，不拦截底层触摸），5 秒后自动恢复并弹出提示与更新设置页状态文案。
     - **无操作自动收球（F-70x，默认开启 15s）**：面板打开后通过 `dispatchTouchEvent` 监听触摸，连续 15 秒无任何触摸（且无扫描/探针进行中）自动收起缩回悬浮球。
     - **SharedPreferences 持久化（`ce2apk_panel`）**：默认 `0x` 十六进制开关、默认扫描类型（`i8..f64`）、默认扫描模式（`精确/未知/大于/小于/介于`）、默认内存对齐（`1/2/4/8 B`）、探针采样时长（`1000/2000/3000/5000 ms`，默认 `2000 ms`）、无操作自动收球开关（默认开）、地址表刷新间隔、默认扫描范围、悬浮球贴边半缩进、面板不透明度均即改即存（`.commit()`），重启应用自动恢复。
     - **IL2CPP 探测（F-206）**：面板启动时后台调用 `Native.il2cppProbe()`，返回非空结果时在设置页诊断条追加显示 `IL2CPP：<结果>`，返回空串时不显示。
     - Native/挂载/布局诊断信息。

## 2. 如何 Build 与注入实测

### 2.1 Gradle 独立编译（验证 `payload/android` 模块）

```bash
cd D:/my/ce2apk/payload/android && JAVA_HOME='D:\Program Files\Eclipse Adoptium\jdk-21.0.6.7-hotspot' \
    /d/tools/gradle-8.11.1/bin/gradle --no-daemon assembleDebug --console=plain
```

PowerShell 写法：

```powershell
Set-Location D:\my\ce2apk\payload\android
$env:JAVA_HOME = 'D:\Program Files\Eclipse Adoptium\jdk-21.0.6.7-hotspot'
& 'D:\tools\gradle-8.11.1\bin\gradle.bat' --no-daemon assembleDebug --console=plain
```

构建产物：`lib/build/outputs/aar/lib-debug.aar`。

### 2.2 合成 `payload.dex`、注入 `hello.apk` 并上模拟器验证

> `tools/m0/build.sh` 会自动合并 `payload/java/src` 与 `payload/android/lib/src/main/java/com/ce2apk/ui/*.java`（`payload/android` 下的 `core/` 拷贝仅用于 Gradle 独立编译，不参与 dex 合成）。

```bash
cd D:/my/ce2apk
bash tools/m0/build.sh
cd tools/m0
bash run.sh fixtures/hello.apk out/hello-so.apk D:/my/ce2apk/payload/native/out/libscan-x86_64.so
bash verify.sh out/hello-so.apk com.ce2apk.hello
```

## 3. 模拟器实测截图

### 横屏布局重做设计（Landscape Redesign）

针对真机与 1080p 手机横屏（如 `2340×1080 @ 440dpi ≈ 851×393dp`，扣除状态栏、左侧挖孔与右侧导航栏后安全区仅 `~753×365dp`；420dpi 约 `~780×383dp`）的「扁、挤、底部按钮裁切、键盘挤没结果区、悬浮球躲进右侧导航栏」问题，制定以下横屏专属布局方案（竖屏保持原有上下排布不变）：

1. **高度预算与顶栏/页签合一（≤ 36dp）**：
   - 原横屏顶栏（`58dp`）+ 独立页签栏（`50dp`）合计占 `108dp`（消耗近 30% 高度）。
   - 横屏下将品牌标题、四个页签（`搜索 / 地址表 / 内存 / 设置`）、状态简报与右侧按钮（`键盘 / 缩球 / ×`）合并为**单行紧凑顶栏（总高 `36dp`，内部按钮/页签 `32dp`，强制 `singleLine` 不换行）**；`Overlay` 横屏外边距收紧至左右 `6dp` / 上下 `4dp`。
   - 释放出 **`~313~335dp` 净内容高度**，彻底消除整体裁切。
2. **两栏主结构（左控右列，键盘占左不遮结果）**：
   - **搜索页**：
     - 键盘关闭时：左栏控制区（`~42%`，限宽 `280~340dp`，依次排布 7 枚类型 chip、值输入+`0x`、扫描模式行、两行不换行的操作按钮组：`[首次扫描 | 再次扫描]` + `[撤销 | 对齐 | 清空]`，以及按需展开的进度条，总高 `~190dp` 完整落在预算内）；右栏结果区（`~58%`，顶条 `命中 N + 步长提示 + 刷新值` + 独立滚动 `ListView`）。
     - 结果行横屏切换为**单行布局**（`~44dp` 高）：`[地址] [−] [数值] [+] [探] [+表]` 全部横向排开不拥挤，一屏可看 5–6 条命中。
     - 键盘展开时：**键盘 + 30dp 实时输入预览条占据左栏（`~305~340dp`）**，临时折叠左侧扫描控制区，**右侧结果列表 100% 保持可见不被遮挡**；收起键盘立即还原左栏控制区。
   - **地址表页**：
     - 键盘关闭时：左侧 `~215dp` 操作侧栏（`+ 添加地址`、`恢复全部 / 清空`、`结构体`、`存快照 / 读快照`、状态摘要与快捷标签网格），右侧 `weight=1` 独立滚动地址列表；地址行切换为**紧凑双行卡片**（首行描述/类型/冻结徽章/地址，次行 `− / 值 / +` 步进器 + `HEX / 探针 / 冻结 / ×` 一字排开）。
     - 键盘展开时：键盘占据左栏，右侧地址列表完整可见。
   - **内存页（`HexView` / `StructView`）**：
     - 宽屏无键盘（`≥ 560dp`）时，工具栏自动合并为**单行 `36dp` 紧凑栏**（`HexView`：`地址框 + 跳转 + 刷新 + 结构体 + -64/-8/居中/+8/+64`；`StructView`：`←Hex + 地址 + 步长 + 条数 + 类型 + 表格/明细 + 读取`），多释放 `~50~68dp` 列表高度；`HexView` 保持 `8B/行`（窄于 `370dp` 自动切 `4B/行`）。
     - 键盘展开时：键盘占据左栏，右侧 `HexView` / `StructView` 保持可见并按实测宽度自动切换紧凑双行工具栏。
   - **设置页**：横屏自动切换为**等宽双栏卡片布局**（左右各 6 项，行高 `36~38dp`），一屏完整展示全部设置项与诊断信息，仍保留外层 `ScrollView` 兜底超矮屏。
   - **探针卡片（`ProbePanel`）**：横屏启用紧凑模式（`34dp` 按钮、收紧内边距、限制最大高度），避免压扁主内容区。
3. **自绘键盘横屏触控保障（键位 ≥ 44dp）**：
   - 取消此前横屏误传 `compact=true` 导致键高压成 `38dp` 的限制；横屏采用紧凑顶栏（`28dp`）+ `3dp` 行距，将全部剩余高度分配给 5 行键帽，在 1080p 手机横屏实测键高 **`44~48dp`**（键宽 `47~78dp`），无滚动、无裁切。
4. **挖孔 / 导航栏安全区与大屏限宽（`Overlay` & `FloatingBall`）**：
   - `Overlay` 结合 `WindowInsets`（`systemBars | displayCutout`）与 `getWindowVisibleDisplayFrame()` 精确扣除横屏左侧挖孔与右侧导航栏，避免双倍留白；同步修复 `DECOR_VIEW` 模式下 `FloatingBall.PositionHost` 未计入可见区右侧导航栏重叠导致闲置缩进躲进导航栏的缺陷。
   - 平板（`minDim >= 600dp`）横屏居中限宽 `≤ 840dp × 580dp`；超宽屏手机横屏（可用宽 `> 860dp`）同样限宽 `≤ 860dp` 居中，不拉满全屏变形。

#### 横屏改造前后对比实测截图（`2340×1080 @ 440dpi`，`emulator-5554`）

- 改造前：`docs/screenshots/landscape-before-search.png` / `landscape-before-keypad.png` / `landscape-before-addresses.png` / `landscape-before-hex.png` / `landscape-before-settings.png`
- 改造后：
  - `docs/screenshots/landscape-after-search.png`：36dp 顶栏页签合一、左栏控制区不裁切、右栏 5.5 条单行结果（`地址 + −/值/+ + 探 + +表`）。
  - `docs/screenshots/landscape-after-keypad.png`：左栏实时编辑预览条 + `≥44dp` 自绘键盘，右栏 1088 条搜索结果完全不被遮挡（首行琥珀高亮编辑态）。
  - `docs/screenshots/landscape-after-addresses.png`：左 212dp 操作侧栏 + 右侧紧凑双行地址卡片（步进器与 `HEX / 探针 / 冻结 / ×` 同行排布）。
  - `docs/screenshots/landscape-after-hex.png`：`HexView` 单行合并工具栏 + 8B/行 64 位内存视图。
  - `docs/screenshots/landscape-after-struct.png`：`StructView` 单行参数栏 + 表格字段偏移高亮。
  - `docs/screenshots/landscape-after-settings.png`：双栏设置页一屏完整显示全部 12 项与诊断条，无需滚动。

### 历史里程碑实测截图

均在 `sdk_gphone_x86_64`（Android 11 / API 30 / 1080×2340 / 440dpi）真跑 `out/hello-so.apk` 截取：

### M8/M9 结构体视图、IL2CPP 探测与快照实测截图与验收

- `docs/screenshots/m9-struct.png`：从 `i32` 精确搜索 `1`（`StepInfer` 推断 `疑似 8B 结构`）后加入地址表并点击「结构体」进入 `StructView` 的实拍，展示起始地址 `0x0000000012C40444`、推断步长 `8B*`、条数 `8`、类型 `i32`、`StructLayout.guessFieldOffsets` 检出的变化偏移 `+0x00 / +0x04`、各记录值及 `StructLayout.describeRecord` 明细列，以及 `◀上页 / 下页▶` 翻页与「表格/明细」切换。
- 已在 `emulator-5554` 实测验证：
  - **IL2CPP 探测**：启动日志 `[ui] il2cpp_probe result=<none>`，非 Unity 包返回空串，设置页诊断条不展示 IL2CPP 行；非空时显示 `IL2CPP：<结果>`。
  - **快照存/读**：地址表点「存快照」→ `[ui] snapshot_save count=97238 path=/data/user/0/com.ce2apk.hello/cache/ce2apk_scan.snap`；点「读快照」→ `[ui] snapshot_load count=97238`。
  - **结构体读取与翻页**：`[ui] struct_read addr=0x0000000012C40444 stride=8 count=8 type=i32 fields=2`，支持点击记录地址直跳 `HexView`、`◀上页 / 下页▶` 翻页及切换类型/明细视图。

### M8 步进器与 64 位精确 API 实测截图与验收

- `docs/screenshots/m8-stepper.png`：`i32` 精确搜索 `123`（走 `Native.scanFirstLong`）后结果行实拍，展示每行 `≥ 44dp` 的 `−` / 值框 / `+` 步进器与 `探` / `+表` 按钮。
- 已在 `emulator-5554` 实测验证：
  - **搜索结果行步进器**：对 `0x0000000012E098A0`（初始 `123`）依次短按 `+`（`124`）、长按 `+`（`+10` → `134`）、短按 `−`（`133`），均经 `Native.writeLong` 返回 `rc=1` 并原地单行刷新。
  - **地址表行步进器**：点击 `+表` 加入地址表后，依次短按 `+`（`134`）、长按 `+`（`144`）、短按 `−`（`143`），原地刷新无重建闪烁。
  - **范围越界拦截**：`i8` 搜索 `127` 后点 `+` 触发 `ValueFormat` 范围校验拒写（`[ui] step_rejected ... 超出 i8 范围 (128)，未写入`），未调用 native 写回并弹短提示。
  - **64 位精确扫描**：`i64` 精确搜索 `9007199254740993`（`2^53 + 1`）直接走 `Native.scanFirstLong` 无精度损失、无回退告警。

### M7 实测截图与验收

- `docs/screenshots/m7-settings.png`：设置页实拍，包含「恢复全部（解除全部冻结）」按钮、「穿透模式（悬浮球不接收触摸）」开关与说明、「无操作自动收球（开启 15s）」、「默认 0x 十六进制」、「默认扫描类型」、「默认扫描模式」、「默认内存对齐」、「探针采样时长（2000 ms）」等持久化配置项与 Native/挂载诊断。
- 已在 `emulator-5554` 实测验证：
  - **无操作自动收球**：打开面板静置 15s 自动触发 `[ui] auto_collapse idleMs=15000` → `[overlay] panel_hidden`。
  - **穿透模式（5s 自动恢复）**：点击后触发 `[overlay] passthrough_enter durationMs=5000` → 5 秒后自动 `[overlay] passthrough_exit auto=true` 并提示恢复。
  - **恢复全部**：点击触发 `[ui] unfreeze_all`（调用 `Native.unfreezeAll()`）、清空地址表冻结显示并弹 Toast。
  - **设置持久化**：修改 `0x`、扫描类型（`i64`）、对齐（`8 B`）、探针时长（`3000 ms`）、自动收球（`关闭`）后执行 `am force-stop` 冷重启，重开设置页确认全部恢复。

### M4/M5 实测截图

- `docs/screenshots/m4-progress.png`：`i32` 对齐 `1` 首次扫描过程中实时捕获的进度条行（150ms 轮询 `Native.scanProgress()` 显示 `扫描中… 53%` + 进度条 + 红色 `取消` 按钮，同时已实测点击 `取消` 触发 `Native.scanCancel() -> rc=1` 并恢复 UI 可用状态）。
- `docs/screenshots/m4-bytes.png`：`Bytes` 字节模式（选中 `Bytes` chip、`再次扫描` 置灰、`Keypad` `HEX+?` 输入 `41 ?? 4B` 并分组展示、调用 `BytesPattern.parse` + `Native.scanFirstBytes` 命中 456 条，结果行以 `Native.readBytes` + `HexCodec.toHex` 显示 `41 50 4B` / `41 43 4B` / `41 00 4B` 等实读片段，同时已实测全 `??` 弹出 Toast 拒绝）。
- `docs/screenshots/m4-step-hint.png`：`i32` 精确搜索 `1` 命中 100279 条，展示 **F-407 步长提示**（`StepInfer.infer` 在「命中」旁渲染青色 `疑似 4B 结构` 标签）与 **F-406 小整数高亮**（`1` 在 `1..0x200` 内以 `SMALL_INT_HIGHLIGHT` 亮绿色显示；同时已实测 `Native.scanUndo()` 在无可撤时弹 Toast、在再次扫描后撤销恢复 100279 条命中）。

### M3 探针实测截图

- `docs/screenshots/m3-probe-progress.png`：地址表点击 `探针` 发起 `Native.probeStart(0x000000001304215C, T_I32, 2000)` 采样中状态（顶部 `ProbePanel` 进度条实时推进至 `1014 / 2000 ms (50%)` + `取消探测`，目标行值实时反映哨兵 `101`、按钮切换为 `探测中… 取消`）。
- `docs/screenshots/m3-probe-result.png`：探针完成后的结果面板（`ProbeResult.parse` → `REFILL_PER_FRAME`，`describe()` 输出「每帧重算：不到 20ms 就被改回原值」，展示 `samples=930 · changes=1 · period=0ms`、`orig=100 · sentinel=101 · elapsed=2001ms · restore=ok`，并按 `suggestedAction() == "freeze"` 提供「❄ 一键冻结当前值」按钮；同时亦实测了 `STABLE` 结论、`Native.probeCancel()` 中途取消与搜索页 `探` 按钮入口）。

### M2 实测截图

- `docs/screenshots/m2-panel-fixed.png`：修复顶栏裁切后的展开面板（`CE2APK` 顶栏完整位于状态栏下方，底部位于导航栏上方，四页签完整可见）。
- `docs/screenshots/m2-addr-table.png`：搜索 `100` 后点 `+` 加入两条地址并冻结第 1 条（`❄ 冻结中` 琥珀高亮、`Native.freeze` 返回 `1`、`500ms` 后台刷新）。
- `docs/screenshots/m2-hex.png`：点击地址表地址进入 Hex 视图（以 `0x000000001304215C` 为中心显示 ±64 字节、每行 8 字节 + 64 位地址 + ASCII，`Native.readBytes` 实读数据，同时已实测单字节 `Native.writeBytes` 写回与跳转 `0x0` 未映射地址显示 `—` 不崩溃）。

## 4. 尚未完成 / 后续迭代

- **Hex 高级功能**：整段十六进制粘贴（F-405）、长按菜单（F-408）暂未实现。
- **关联探针（F-505）**：多候选两两互测暂未实现。
- **地址表自由文本描述编辑**：当前采用零系统输入法的快捷预设标签栏改名，未提供全键盘自定义文字输入。
- **String 类型搜索**：留待后续里程碑（步进器与穿透态已分别完成）。

## 5. 合并注意事项

1. `lib/src/main/java/com/ce2apk/core/{Native,StructLayout,BytesPattern,StepInfer,ProbeResult,ValueFormat,HexCodec}.java` 仅用于 Gradle 独立构建，`tools/m0/build.sh` 与正式打包统一以 `payload/java/src/com/ce2apk/core/` 为准。
2. `ui/*.java` 必须保持 Java 8 语法兼容（`tools/m0/build.sh` 使用 `javac -source 8 -target 8` 且 `d8 --min-api 21`）。
3. 零 AndroidX、零 XML 资源、零系统 IME 约束继续保持。

## 6. 本轮修复（UI 审查 P0 / P1 / P2）

对照 UI 审查报告完成以下修复并经 Gradle 独立编译、Java 8 `payload.dex` 编译与 `emulator-5554` 实机验证：

- **[P0] 生命周期、跨 Activity 迁移与线程池泄漏**（`Boot.java`、`Overlay.java`、`Panel.java`）：
  - `Overlay` 统一持有 `ApplicationContext` 避免泄漏首个 Activity；通过 `WeakReference<Activity>` 与 `Application.ActivityLifecycleCallbacks`（`WeakHashMap` 前后台跟踪）支持非系统悬浮窗跨 Activity 自动迁移，`onActivityDestroyed` 仅在销毁当前宿主 Activity 时卸载视图，后台时自动隐藏 `WINDOW_MANAGER_OVERLAY` 并停止轮询。
  - `Panel` 新增 `destroy()` / `ensureExecutors()`，在 `Overlay.detach()` 时 `shutdownNow()` 全部后台线程池并清理 `mainHandler` 回调及在途探针。
- **[P0] 屏幕旋转悬浮球越界与横屏安全边距**（`Overlay.java`、`FloatingBall.java`）：
  - `Overlay` 注册 `ComponentCallbacks.onConfigurationChanged`、容器 `OnLayoutChangeListener` 及 `WindowInsets`/`WindowMetrics` 监听，横竖屏切换时实时调用 `FloatingBall.onBoundsChanged()` 将球 clamp 回当前可见区域，并扣除左右导航栏/挖孔安全边距。
- **[P1] 小屏（< 5"）键盘溢出与安全区双倍 padding**（`Panel.java`、`Keypad.java`、`Overlay.java`）：
  - 搜索页顶部控制区包裹为 `MaxHeightScrollView`，竖屏展开键盘时自动折叠次要模式行并按可用高度比例动态缩放 `Keypad` 行高，确保 4.7"（`360×640dp`）屏幕键盘不裁切且结果列表保持可见。
  - `Overlay.applySafePaddingToScrim` 区分已偏移的 WM 窗口与沉浸式 `DecorView`，避免 API 30+ 顶部双倍留白与沉浸模式虚假系统栏 padding。
- **[P1] 跨 Tab 切换 / 隐藏面板 `inputTarget` 残留**（`Panel.java`）：
  - `selectTabInternal` 切换页签与 `onPanelHidden` 时统一清空 `editBuf`、重置 `inputTarget` 并收起自绘键盘。
- **[P1] 已冻结地址探针误判与 detach 状态卡死**（`Panel.java`、`ProbePanel.java`）：
  - 启动探针前检测目标地址是否冻结，若是则先 `Native.unfreeze` 暂停冻结并短暂等待，探测结束/取消/异常后自动 `Native.freeze` 恢复并在 `ProbePanel` 展示提示条（实测不再误判为 `REFILL_PER_FRAME`）。
  - `RESTORE_FAILED` 主操作按钮改为「手动写回原值 / 跳 Hex」；`onDetachedFromWindow` / `destroy` 取消在途 native 探针并复位 `probeInFlight`。
- **[P1] 单线程 `scanExecutor` 饥饿与主线程 `commit()`**（`Panel.java`、`HexView.java`）：
  - 拆分独立 `ioExecutor` 承载分页读取、地址表 500ms 刷新、冻结/解冻、改值与 `HexView` 读写，重型扫描独占 `scanExecutor`；`requestPageAsync` 执行前校验当前可见页 `±1` 避免快滑队列雪崩；`saveSettings` 改为异步 `.apply()`。
- **[P2] 列表性能、触控热区、手势排除与设置项修正**（`Panel.java`、`HexView.java`、`ProbePanel.java`、`FloatingBall.java`）：
  - `SearchResultAdapter` 与 `HexRowAdapter` 在 `ViewHolder` 内缓存复用 Drawable 与点击监听器，消除滑动期 `getView` 重复分配；地址表刷新改用 `HashMap` `O(N)` 更新。
  - 补足高频按钮（搜索结果 `探`/`+`、地址表行按钮、顶部栏、页签、`ProbePanel`、`HexView` 字节格与控制栏）最小触控高度至 `40~44dp`，并为地址表删除 `×` 增加 10dp 间距与 3 秒二次点击确认。
  - `FloatingBall` 在 API 29+ 注册 `setSystemGestureExclusionRects`，缩进比降至 `0.25f`，面板展开时暂停闲置缩进动画并以 `isShown()` 判显隐。
  - 设置页「扫描范围」改为只读说明（避免死开关误导），`triggerUndoScan` 补齐 `scanning` 锁。

### 本轮实测截图（`payload/android/screenshots/`）

- `screenshots/m8-panel-fixed2.png`：修复安全区与 44dp 触控区后的主面板。
- `screenshots/m8-rotation-land.png` / `screenshots/m8-rotation-port.png`：横屏避让右侧导航栏与横转竖回拉可见区实拍。
- `screenshots/m8-small-keypad.png` / `screenshots/m8-tab-cleanup.png`：模拟 4.7"（`720×1280 @ 320dpi`）展开键盘无溢出及切 Tab 自动清状态收键盘实拍。
- `screenshots/m8-scan-1000.png` / `screenshots/m8-probe-frozen.png`：44dp 搜索结果按钮及对已冻结地址发起探针自动暂停→判读 `STABLE`→自动恢复冻结实拍。

## 7. 第二轮 UI 审查修复（6 P1 + 4 P2 全量完成）

对照第二轮 UI 审查报告（0 P0 / 6 P1 / 4 P2）完成以下全部修复，并通过 `payload/android` Gradle 构建、`payload.dex`（Java 8 + `d8 --min-api 21`）编译及 `emulator-5554` 实机验证：

- **[P1] 探针临时解冻僵尸冻结与竞态**（`Panel.java`）：
  - 探测进行中对目标 `probeAddr` 拦截冻结切换、步进与改值（提示“该地址正在探测，请先取消探针”），地址表行同步禁用冻结/步进按钮并标注 `❄ 暂停中` / `暂停冻`。
  - `restorePausedFreezeIfNeeded()` 与 `cancelProbeOnDetach()` 严格校验 `entry != null && entry.frozen` 并读取最新冻结值；`deleteAddressEntry` / `triggerClearAddresses` / `triggerUnfreezeAll` 同步清零 `probePausedFreeze`；`ProbePanel` 提示条按实际是否恢复生成。
- **[P1] `DECOR_VIEW` / `WINDOW_MANAGER_APP` 切后台回前台面板状态机撕裂**（`Overlay.java`）：
  - `setAppInForeground(false)` 对全部挂载模式统一隐藏 `panelWindowHost` 并在非系统悬浮窗模式恢复悬浮球可见；新增 `syncOverlayVisibilityState()` 于 `onActivityResumed` / `onActivityPaused` 及回前台路径统一同步宿主视图与 `panelVisible` 状态。
- **[P1] 步进器过冲、冻结同步竞态、i64 精度与 ViewHolder 串地址**（`Panel.java`、`core/Native.java`）：
  - 步进器增加递增 `stepSessionGen` 与按地址 in-flight 合并队列（`stepInFlightAddrs` / `pendingSteps`），松手或越界立即丢弃过期任务；`showFeedback` 复用单个 `Toast` 避免弹窗排队。
  - 冻结同步改为校验类型匹配且通过 `liveFrozenTypeByAddr` + 原子写冻（整数优先经 `Native.freezeLong`，`payload/android` 拷贝已按 `payload/native/jni_scan.c` 补齐声明并反射兼容尚未合入该声明的 `payload/java`）；`toggleFreezeEntry` 增加每地址在途锁，删行兜底解冻。
  - `StepperTouchHelper` 通过 `StepTargetResolver` 在 `ACTION_DOWN` 锁定 `(addr, type, pos)`，复用变更即止；搜索行点改值仅挂在地址/数值框并加大步进间距，步进成功同步刷新编辑条。
- **[P1] `executeSafe` / `executeIoSafe` 静默吞异常导致锁死**（`Panel.java`、`HexView.java`）：
  - 改为返回 `boolean` 并 `Log.w` 记录拒绝原因；全部调用点失败时立即回滚 `scanning` / `probeInFlight` / `addrRefreshInFlight` / `loadingPages` / `loadingChunks` 等锁并提示，`try / finally` 兜底清理状态。
- **[P1] 小屏横/竖屏键盘裁剪、`ProbePanel` 压扁内容区与 `HexView` 横向溢出**（`Panel.java`、`Keypad.java`、`HexView.java`）：
  - `Keypad` 合并 `configureLayout(compact, maxHeightPx)` 消除双重布局并收紧紧凑顶栏内边距；`Panel` 以 `MaxHeightScrollView` 包裹 `Keypad` 与 `ProbePanel`，扣除实际顶栏/页签/探针高度避免压扁结果列表。
  - `HexView` 在窄宽（`< 370dp`）自动切为 **4 字节/行** + 精简地址列，快捷步进栏加横向滚动并缓存跳转框 Drawable。
- **[P1] 平板满屏拉伸与 `DECOR_VIEW` 分屏误用物理屏尺寸**（`Overlay.java`、`Panel.java`）：
  - 大屏（`min(w, h) >= 600dp`）面板居中限制最大宽高（竖屏 `≤ 560×680dp`、横屏 `≤ 780×680dp`），横屏右侧键盘限制最大宽 `340dp`。
  - `DECOR_VIEW` 优先读取 `decorContainer` 实际窗口 bounds 与下发 `WindowInsets`，不再用 Application `WindowMetrics` 覆盖；修正 WM 右/下 cutout 偏移扣减。
- **[P2] `Keypad` 退格长按 detach 清理**（`Keypad.java`）：`KeyCellView` 重写 `onDetachedFromWindow` / `onVisibilityChanged` / `onWindowVisibilityChanged` 移除 `longPressChecker` 并在触发前校验 `isAttachedToWindow() && isShown()`。
- **[P2] API 24–25 兼容修复**（`core/ValueFormat.java`、`core/RuleSet.java`、`core/CwCheat.java`）：移除全部 `Long.parseUnsignedLong` / `Long.compareUnsigned`（API 26+），替换为 API 21+ 手写无符号 64 位十六进制解析与比较。
- **[P2] 地址表 `ListView` 化、`volatile` 与非阻塞 `destroy()`**（`Panel.java`）：地址表迁移为 `ListView + ViewHolder`（缓存 Drawable、定时刷新原地更新可见行）；`nativeFrozenCountCache` 改为 `volatile` 且统一在主线程写入；`destroy()` 改为异步 daemon 线程取消探针，不阻塞主线程。

### 第二轮实测截图（`payload/android/screenshots/`）

- `screenshots/r2-probe-frozen-disabled.png` / `screenshots/r2-probe-restored.png`：已冻结地址步进 `124→125` 后发起探针，采样期间冻结按钮禁用（`暂停冻` + `❄ 暂停中`），结束后判读 `STABLE` 并自动恢复冻结实拍。
- `screenshots/r2-small-port-keypad.png`：小屏竖屏（`360×640dp`）展开键盘，全部 5 行按键含 `退格`/`确定` 完整可见无裁剪。
- `screenshots/r2-small-land-hex-narrow.png`：小屏横屏（`640×360dp`）展开键盘时 `HexView` 自动切换 `4B/行`（`00 01 02 03`）无横向溢出。
- `screenshots/r2-tablet-centered.png` / `screenshots/r2-tablet-land-centered.png`：平板竖屏与横屏（`1280×800dp`）面板居中限宽留出 scrim 边栏、横屏键盘宽度受限 `≤ 340dp` 实拍。


## 4. 注入端版本记录（v0.8.0）

- 面板标题栏显示 `CE2APK v<version>`（`ChangelogData.VERSION`）。
- 设置页底部新增「版本记录」卡片：`v<version> · <日期>` + 标题 + 更新描述逐条列出，当前版本绿色高亮，**按版本号从新到旧排序**。
- 数据来源：`payload/java/src/com/ce2apk/core/ChangelogData.java`（与 `payload/android/lib/src/main/java/com/ce2apk/core/ChangelogData.java` 同内容），由 `python tools/gen_changelog_java.py` 从根目录 `CHANGELOG.json` 生成；`ChangelogDataTest` 校验长度一致/格式/倒序/无重复。
- 实测：`docs/screenshots/v080-settings-versions.png`（v0.7.0 面板）、`docs/screenshots/v081-game-settings-versions.png`（v0.8.1 面板：0.8.1 / 0.8.0 / 0.7.0 / 0.6.0）。
