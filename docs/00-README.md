# CE2APK — 注入式安卓内存修改工具

> 无 root、同进程注入的安卓内存修改器，工作流对标 Cheat Engine / 金山游侠。
> 目标场景：非联网的模拟器（GBA / PSP）与单机游戏（Unity / 原生 / Godot）。

## 文档索引

| 文件 | 内容 |
|---|---|
| `01-PRD-总览.md` | 产品背景、目标、场景、功能区划、非功能需求、技术约束、风险、验收标准 |
| `02-Patcher-注入打包器.md` | 打包侧：APK 体检、AXML 编辑、dex 注入、ZIP 重写、签名、Shizuku 安装、自检流水线 |
| `03-Payload-载荷.md` | 运行侧：Bootstrap、扫描引擎、快照、Hex 视图、探针、冻结、UI、IL2CPP 助手 |
| `04-里程碑与排期.md` | 里程碑 M0–M8、依赖关系、工作量估算、验收口径 |
| `05-工程补充与附录.md` | 仓库结构、构建依赖、权限与首次运行、JNI 契约、日志规范、存储清理、降级矩阵、测试计划、兼容矩阵、UI 文案、系统调用附录 |
| `06-评审记录.md` | 外部评审（Codex）发现的问题清单、处置结论与已应用的修正 |
| `07-本机环境.md` | 本机 SDK / NDK / Gradle / 模拟器（AVD `ce2apk`）环境与一键脚本 |
| `08-当前状态.md` | 2026-12-30 收尾快照：里程碑状态 / 未做清单 / 代码地图 / 测试总账 |
| `09-模拟测试报告.md` | 模拟器全流程模拟测试：13 步 + 13 张截图 + logcat 证据 |
| `10-真机排查与CE功能对标.md` | Retra +《漆黑的魅影》真机 XOR 排查实证、CE2APK 原理验证与对标 Cheat Engine 实用功能清单 |
| `../CHANGELOG.json` | 版本记录（单一数据源）：当前版本号 / versionCode / 每个版本的日期与更新描述 |
| `review/orca-duel/dev-round2-2026-12-29.md` | Orca 三方派发：M0b native / core→C / payload Android 工程 |
| `review/orca-duel/dev-round3-m1-2026-12-29.md` | Orca 三方派发：M1 扫描会话 / 搜索页 UI / ValueFormat |
| `review/orca-duel/dev-round4-m2-2026-12-29.md` | Orca 三方派发：M2 冻结线程 / 地址表 + hex 视图 / HexCodec |
| `review/orca-duel/dev-round5-m3-2026-12-29.md` | Orca 三方派发：M3 探针 native / 探针 UI / ProbeResult |
| `review/orca-duel/dev-round6-m4-2026-12-29.md` | Orca 三方派发：M4/M5 字节搜索+撤销+进度 / UI / BytesPattern+StepInfer |
| `review/orca-duel/dev-round7-m6-2026-12-29.md` | Orca 三方派发：M6 手机端打包器 core / App / 错误码 |
| `review/orca-duel/dev-round8-m7-2026-12-29.md` | Orca 三方派发：M7 性能基准/冒烟 / UI 收尾 / TamperScan + Android 兼容修复 |
| `review/orca-duel/dev-round9-review-fix-2026-12-29.md` | 深度代码审查（34 条）+ 修复：native / java / UI |
| `review/orca-duel/dev-round10-m8-2026-12-29.md` | M8：精确 i64 + scanNext 位图加速（95.7→4.2ms）/ 步进器 / RuleSet + CWCheat |
| `review/orca-duel/dev-round11-review2-fix-2026-12-29.md` | 第二轮深度审查（26 条，0 P0）+ 修复 + 合流 |
| `review/orca-duel/dev-round12-m8b-2026-12-30.md` | M8：IL2CPP 探测 + 稀疏快照 / 结构体视图 / StructLayout |
| `review/orca-duel/dev-round13-sig-compat-2026-12-30.md` | 信号兜底 / 多进程判定 / 真 APK（PPSSPP+RetroArch）兼容性测试 |
| `review/orca-duel/dev-round14-landscape-2026-12-30.md` | 横屏布局重做（两栏）+ 重建 dist 测试包 |
| `review/codex-review-raw.md` | 评审原文（50 条：A 缺失 17 / B 错误 18 / C 矛盾 15） |
| `review/duel/` | UI 评审左右互搏（三轮：挑刺 → 反驳 → 收尾）与最终裁决 |
| `review/duel2/` | M0 评审左右互搏（查漏 12 条 → 反方收敛 5 件 → 收尾）|

## 原型

| 路径 | 内容 |
|---|---|
| `../prototype/index.html` | 手机端交互原型（单文件，浏览器直接打开）：打包流水线 + 游戏内悬浮面板 |
| `../prototype/README.md` | 原型的演示路线与模拟内存模型 |
| `../prototype/screenshots/` | 自动截图 shot1–shot5 |
| `../prototype/tests/` | 无头浏览器跑通链路的脚本（CDP） |

## 文档版本

- v0.1 初稿（00–04）
- v0.2 新增 05（工程补充与附录）
- v0.3 按 Codex 评审修订（见 `06-评审记录.md`）

## 一句话架构

```
        ┌────────────── 手机端（Patcher App）──────────────┐
        │  选 APK → 体检 → 改 manifest → 塞 dex/so        │
        │  → 重写 ZIP → 对齐 → 签名 → Shizuku 安装         │
        └───────────────────────┬───────────────────────┘
                                │ 产出一个打好补丁的 APK
                                ▼
        ┌────────────── 目标进程（注入后）────────────────┐
        │  Bootstrap(Application) → libutil.so            │
        │  ActivityLifecycleCallbacks → 悬浮面板           │
        │  扫描引擎 / Hex 视图 / 探针 / 冻结 / 规则         │
        └───────────────────────────────────────────────┘
```

## 关键设计决定（贯穿全部文档）

1. **不引入 aapt2** — 不改 `resources.arsc`、不新增资源，UI 全部代码构建。
2. **只改一条 manifest 属性** — `<application android:name>`，不新增 `<activity>`。
3. **同进程模型** — 不 ptrace、不跨进程、不引入 Frida 类框架。
4. **快照用文件映射** — 全进程未知扫描的基线落在 cache 目录的稀疏文件里，交给内核换页。
5. **不依赖 SIGSTOP 做选择性暂停** — Linux 的 stop 信号是线程组级语义，`tgkill` 定向发送仍会停掉整个线程组（含扫描线程与 UI 线程）。扫描改走「短窗口 + 双读校验」，暂停能力挂起（见 06 评审 B01）。
6. **`SIGSEGV` 处理必须链回 ART 既有 handler** — 禁止直接覆盖。

## 明确排除（非目标）

- Root / Magisk / Zygisk 方案
- 联网游戏反作弊（ACE / 易盾 / MTP）与服务器侧校验
- 加固 APK（360 加固 / 腾讯乐固 / 梆梆）
- WebView / JS 引擎内运行的游戏
- 指针链扫描（目标场景内存平坦，无需求）
- 变速器 / 截图 / 攻略等周边功能
