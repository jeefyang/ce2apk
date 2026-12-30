# Orca 深度代码审查 + 修复（2026-12-29 深夜）

审查 run `run_f5815fac869e`，修复 run `run_997f92310fa5` / `run_7a532f6f7ecb`

## 审查（只读，三路并行）

| 审查方 | dispatch | 范围 | 发现 |
|---|---|---|---|
| codex | `ctx_b4671c130cd7` | `payload/native/**` + `core/c/**` | 12 条（P0×1、P1×7、P2×4） |
| codex | `ctx_48b3a9ffc27e` | `patcher/core/**` + `payload/java/**` | 10 条（P0×1、P1×6、P2×3） |
| antigravity | `ctx_3a2d29c8a4cf` | `payload/android/**` + `patcher/android/**` | 12 条（P0×3、P1×5、P2×4） |

合计 **34 条**。最狠的几条：

- **native P0**：`maps` 检查完直接解引用指针 → 区域被 unmap 就 SIGSEGV/SIGBUS；没有信号兜底
- **native P1**：探针 / 冻结 / 普通写三把锁互不协调 → 冻结把哨兵抹掉会让探针误判；探针无条件回滚会覆盖宿主新值
- **java P0**：Boot 的启动冒烟往 Java 堆地址（`int[]`）写值 —— GC 一移动地址就写到别的东西上
- **java P1**：ABI 不匹配仍过自检；解压/重写没有预算（zip bomb）；Axml 字符串池可越界读；Activity 切换后悬浮层消失
- **ui P0**：`MainActivity` 在后台线程直接改 `TextView`（点「开始打包」必崩 / 按钮锁死）；4 个单线程池泄漏；旋转后悬浮球跑出屏幕
- **ui P1**：冻结中的地址探针误报 `REFILL_PER_FRAME`（我模拟测试里也撞到的那条）；小屏键盘溢出；tab 切换残留输入目标

## 修复

| agent | dispatch | 修了什么 | 回显 |
|---|---|---|---|
| **pi**（原派 codex `ctx_fc14dcd45b56` 中途拒答，改派 pi `ctx_04b05d2f4404`） | `ctx_04b05d2f4404` | native 12 条：新增 `mem_io.c`（`process_vm_readv/writev` 分块快照，失败跳过，EPERM/ENOSYS 降级并打日志）；全局写锁 + 8 槽探针区间占位；探针条件回滚（`restore=conflict`）；取消带 generation；`JNI_OnUnload` join 线程；maps 每次独立分配 + 非法 UTF-8 转义；空结果不冲 undo 等 | 三 ABI OK；`core-c 64/0`（ASan 63/0）；模拟器 **verify PASS** |
| **codex** | `ctx_9cdb8c6693ad` | java/patcher：Boot 冒烟改成只调 native `selfTest()`（不再写 Java 堆）；ABI 与同名库冲突体检；ZIP 预算（条目数/解压总量）；Axml 字符串池 long 校验 + 缓存；Activity 迁移；minSdk 只认直接子节点；dex 序列体检；ProbeResult `restoreOk=false` 不再建议 freeze | Patcher **78/0**、Errors **241/0**、TamperScan **281/0**、ValueFormat 480、HexCodec 139、ProbeResult 109、BytesPattern 130、StepInfer 72 |
| **antigravity** | `ctx_5147286f3f4f` | UI 12 条：主线程化所有 UI 更新；executor 生命周期；球位置 clamp（旋转/横竖屏）；WindowInsets；小屏键盘自适应；tab 切换清输入目标；**冻结行探针先临时解冻、完事恢复**；拆线程池；Drawable 缓存；44dp 触摸目标 | 两个 gradle BUILD SUCCESSFUL；模拟器重返验证 |

## 修复后全量回归

```
core/c/build_host.sh        → 64 通过 / 0 失败（ASan 63/0）
payload/java/test.sh        → 480 + 139 + 109 + 130 + 72 = 930 通过 / 0 失败
patcher/core/test.sh        → 78 通过 / 0 失败
patcher/core/test_errors.sh → 241 通过 / 0 失败
patcher/core/test_tamper.sh → 281 通过 / 0 失败
payload/native/build.sh     → 三 ABI OK（x86_64 47.6 KB）
tools/m0 build + run hello(so) → OK；verify → PASS
run.sh hermit → exit 3；无 so → OK
gradle payload/android → BUILD SUCCESSFUL
gradle patcher/android → BUILD SUCCESSFUL
```

合计自动断言 ≈ **1648 条**（+88 新增）。

## 还没修的（下一轮）

- java 那条 **i64 解析精度**（`9007199254740993` 经 double 变 `9007199254740992`）：要改 `Native` 契约把整数传参改成 `long`，牵动两边，本轮回避
- 原生**信号兜底**（SIGSEGV handler 链回 ART）还没做 —— 现在靠 `process_vm_readv` 规避
- 稀疏化 / 位图（32MiB 全候选 84.6ms 不达标）
- Shizuku 实机路径、5 个真目标 APK 兼容性
