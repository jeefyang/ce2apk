# Orca 派发 · 2026-12-30（信号兜底 / 真 APK 兼容性测试 / 多进程判定）

`run_277ffc2b937f` + 我自己做的多进程判定

| agent | dispatch | 任务 | 结果 |
|---|---|---|---|
| codex / gpt-6.3-astra | `ctx_1042f2772078` | `sig_guard.c`：sigaltstack + 链回原 handler + 受保护读 | ✅ 三 ABI，模拟器 `m9_sigguard=true` / `m9_guard_fault=ok` |
| antigravity | `ctx_e2b259a8e0c2` | 真 APK 兼容性测试（PPSSPP / RetroArch / 4 夹具）+ 修 3 个 UI bug | ✅ `compat/report.md` + 6 张截图 |
| 我 | — | F-204 多进程判定（Boot.java）| ✅ `[boot] proc=… main=true`；次进程 `panel_skipped_secondary` |

## 信号兜底（docs/03 并发铁律 4）

- `sig_guard.c`：每线程 sigaltstack（静态备用栈）、SIGSEGV/SIGBUS 的 sigaction 保存旧 handler 并**链回**（SIG_DFL/SIG_IGN/函数指针三分支）
- 受保护读：`sigsetjmp` 存点 + handler `siglongjmp` 回来；接进「系统调用被禁 → mincore+memcpy」的降级路径
- 设备实测：空指针、PROT_NONE 页故障恢复都返回失败不崩；`[boot] m9_sigguard=true` + `m9_guard_fault=ok`
- 局限（README 写了）：只保护读；不消除 TOCTOU；不管 SIGKILL / 栈溢出；未在 ARM 实测

## 多进程判定（F-204）

```
[boot] proc=com.ce2apk.hello main=true
```
`Boot.currentProcessName()` 读 `/proc/self/cmdline`；非主进程（`:remote` 之类）不挂面板，打
`[boot] panel_skipped_secondary=<proc>`；读不到进程名保守当主进程。

## 真 APK 兼容性测试（`compat/report.md`）

| APK | 包名 | Application | minSdk | ABI | 结果 |
|---|---|---|---|---|---|
| PPSSPP 1.17.1 (37.7 MB) | `org.ppsspp.ppsspp` | 默认 | 9 | 3 ABI | patcher/core 拒（`ERR_MIN_SDK_TOO_LOW` / `ERR_ABI_MISMATCH`）；`run.sh` 单 so 打包 ✅；**装 + 起 + 面板 ✅**（`scannable=531 selftest=2`，`DECOR_VIEW`）|
| RetroArch 1.19.0 (168.7 MB) | `com.retroarch` | `RetroArchApplication` (非 final) | 16 | 4 ABI | 同上拒；run.sh 单 so ✅；**装 + 起 + 面板 ✅**（全量动态 Boot，`scannable=515`）|
| hello / custom / game | — | — / MyApp / — | 24 | 无 | ✅ 都通 |
| hermit 27.2.0 | `com.chimbori.hermitcrab` | `HermitApplication` **final** | 28 | 无 | ❌ 拒绝（`ERR_FINAL_CLASS`）—— 预期行为 |

- 截图：`docs/screenshots/compat/ppsspp.png`、`retroarch.png`（面板）、`*-ball.png`、`patcher-ppsspp.png`
- antigravity 顺手修的 3 个 UI bug：`NativeActivity` 下零权限升级 `TYPE_APPLICATION_PANEL` + translation 复位；
  1080p 横屏按钮被裁；Patcher App 体检时做 ABI 检查 + 自定义 Application 提示
- 模拟器注意：PPSSPP 需 `-feature -Vulkan` 才能起（宿主机 Vulkan 仿真崩）

## 测试总账（当前）

```
payload/java/test.sh  → 484+139+109+130+72+315+271+113 = 1633 / 0
patcher/core 三套     → 99 + 254 + 281 = 634 / 0
core/c                → 64 / 0（ASan 63/0）
maps                  → 13 / 0
prototype             → 40 / 0
合计 ≈ 2384 条断言
```

## 本轮新发现 / 遗留（记在 compat/report.md）

1. patcher/core 对真包拒的两个原因（minSdk<24、多 ABI 单 so）—— 策略问题，待定
2. 缺 32 位 `x86` 的 libscan（RetroArch 有 x86 目录）
3. `dynboot.sh` 生成的动态 Boot 不含 Overlay UI（动态路径只有极简 Boot）
4. TamperScan 子串误报：`blackfriday` 里能匹配到 `frida`
5. 400MB 性能验收、峰值内存没测
6. M8 还剩 IL2CPP 类/字段枚举、Inline Hook 框架
