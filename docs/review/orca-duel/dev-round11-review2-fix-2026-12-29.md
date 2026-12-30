# 第二轮深度审查 + 修复（2026-12-30 凌晨）

审查 run `run_61afbee5b95b` → 修复 run `run_adf97c58abd7`

## 审查（三路只读）

| 审查方 | dispatch | 范围 | 发现 |
|---|---|---|---|
| codex | `ctx_936e2eab00b3` | `payload/native` + `core/c` | 9 条（**0 P0**、4 P1、5 P2） |
| codex | `ctx_955b4b5af514` | `patcher/core` + `payload/java` | 7 条（**0 P0**、3 P1、4 P2） |
| antigravity | `ctx_35850538aaf5` | `payload/android` + `patcher/android` | 10 条（**0 P0**、6 P1、4 P2） |

**没有一个 P0 了** —— 上一轮 34 条修得有效。

主要 P1：
- native：EPERM/ENOSYS 降级把读和写一起退回 `mincore+memcpy`（可崩）；探针写前不复查；短写被当成成功丢长度；maps 4096 截断后冻结静默失效
- java：i64 冻结仍走 double；双 ABI 包只注入一份库；ZIP 元数据（extra/名字）没算进预算（5 万个零长度条目能撑出 800MiB 填充）
- ui：探针临时解冻的「僵尸冻结」竞态；切后台回前台状态机撕裂；步进器队列过冲 / 先写后冻竞态 / ViewHolder 串地址；`executeSafe` 吞异常锁死；小屏键盘/HexView 溢出

## 修复

| agent | dispatch | 改了什么 | 回显 |
|---|---|---|---|
| **codex** | `ctx_da821b2328c9` | native 9 条 + 新增 `freezeLong` JNI：按方向降级、探针条件写、短写三态、maps 扩容、差值/double 边界统一、按页重试+不完整标记、bench 说明 | 三 ABI OK；core-c **64/0**（ASan 63/0）；verify PASS |
| **codex** | `ctx_0c9f632824ca` | java 7 条：`freezeLong` 声明 + `ValueFormat.parseLong`；ABI 全覆盖（空目录不算，逐 ABI 核对）；ZIP 预算含名字/extra/输出大小；路径穿越/重名 preflight；地址回绕；ELF 校验；AXML 报错区分 | Patcher **99/0**、Errors **254/0**、TamperScan 281/0、Java 七套全过 |
| **antigravity** | `ctx_433ba08160f5` | ui 10 条：临时解冻状态机；onResume/onPause 同步；步进器合并+冻结同步+`freezeLong`+tag 校验；异常处理不锁死；小屏/横屏/HexView 布局；平板最大宽；Keypad 回调清理；API 24 无符号解析；整表刷新改局部；SAF 缓存清理 | 两个 gradle BUILD SUCCESSFUL；7 张截图 |

## 我做的合流（修完之后的收尾）

antigravity 为了 API 24 兼容，在 `payload/android` 的 core 拷贝里加了 `parseUnsignedHexLong`，
而 codex 同时在 `payload/java` 那边加了 `parseLong` 与溢出检查 —— 两边岔开了。
我把 `parseUnsignedHexLong/compareUnsignedLong` 合进 `payload/java` 的 ValueFormat（公有、API 21+ 安全），
RuleSet/CwCheat 改用它，再把 `payload/java/src/com/ce2apk/core/*.java` 整份同步到 android 侧。
→ 测试全绿（484/139/109/130/72/315/271），两个 gradle 都 BUILD SUCCESSFUL，模拟器 verify PASS，hermit 仍 exit 3。

## 回归（最终）

```
payload/java/test.sh        → 484+139+109+130+72+315+271 = 1520 通过 / 0 失败
patcher/core/test*.sh       → 99 + 254 + 281 = 634 通过 / 0 失败
core/c/build_host.sh        → 64 / 0（ASan 63/0）
payload/native/build.sh     → 三 ABI OK
tools/m0 run hello(so) + verify → PASS；hermit → exit 3
gradle payload/android / patcher/android → BUILD SUCCESSFUL
```

自动断言总计 ≈ **2231 条**（1520 + 634 + 64 + 13 maps）。

## 仍遗留

- 探针的「读-判断-写」不是原子的（条件写只是缩小窗口），真实竞态仍可能；未做故障注入
- `freezeLong` 没有设备专项测试（JNI 导出确认、编译通过）
- M8 剩下的：IL2CPP 助手 / 结构体视图 / Inline Hook 框架
- M4 快照（mmap 文件 + 零页留洞）、原生信号兜底、Shizuku 实机、5 个真目标 APK 兼容性
