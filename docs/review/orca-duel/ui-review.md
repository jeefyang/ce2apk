# Orca 编排 · 原型 UI/交互逻辑评审（codex × antigravity）

- Run：`run_3027ad36abba`（`orca orchestration run-create`）
- 甲方 antigravity / gemini-4-neon：`ctx_f142fa669faa`（8 条：3 P0 / 4 P1 / 1 P2，完整报告写入其 scratch）
- 乙方 codex / gpt-6.3-astra：`ctx_c51b2b47bd91`（8 条：3 P0 / 5 P1）
- 同一份只读 spec：读 `prototype/index.html` + `docs/03` F-701~713 + 上轮 `docs/review/duel/README.md`（不重复已结案项）

## 合并去重后的结论（按严重度）

| # | 问题 | 提出方 | 处置 |
|---|---|---|---|
| 1 | **穿透态死锁**：穿透时点 `#freezeChip` 会隐藏退出球但面板仍 pointer-events:none；`.shop`(z:22) 比 `.ball`(z:20) 高，开商店直接埋掉悬浮球 | agy | ✅ `.shop`→z:10；穿透时球 z:32；面板打开时隐藏冻结角标；`#freezeChip` 先 `exitPassThrough()` 再开面板 |
| 2 | **`quickEdit` 不校验范围**（i8 输 9999 静默截断）、**`writeBytesHex` 不校验长度**（2 字节 itemId 能写穿 price/stock），`stepBy` 拍快照在越界 return 之前 | agy + codex | ✅ 统一 `typeMax()` 范围校验；`writeBytesHex(addr,str,wantLen)` 严格长度；`stepBy` 先校验后拍快照 |
| 3 | **F-705 搜索状态机只做一半**：`#selScan` 无 onchange（未知/变化模式下输入框仍可点）、`#btnUndo` 初始可点、0 命中仍给 `#zeroUndo`、Bytes 下仍跑 `unknown/changed` 且对齐可改 | agy | ✅ 新增 `syncSearchUi()`：模式/类型驱动输入框·进制·对齐·按钮；Bytes 锁 exact + align 1；`#zeroUndo` 仅 `S.undo` 存在时渲染 |
| 4 | **状态反馈矛盾**：HP 探针拿当前值当上限（受伤到 90 就说上限 90）；`#stCur` 不刷新（clamp 后仍显示 110）；`quickEdit`/`editByte` 写后被冻结静默写回；不刷商店 | agy | ✅ `probe` 冻结优先 + 上限取 `MAXHP`；300ms 刷新 `#stCur`；写入口统一同步冻结值 + `renderShop/Addr/Hex` |
| 5 | **削弱「手改一次就退」**：完成写入后 `#hint` 仍复读「③ 只剩 1 条…」；搜索页无重置入口 | agy | ✅ 写入后 hint 切「已写入 · 8 秒内可点左下角撤销」 |
| 6 | **Hex 高亮按 u32 判定，漏掉商店 itemId**（`itemId+price` 拼成 0x000A0001）；`#hexAddr` 用系统键盘（违 F-704）；`editByte` 无撤销 | agy | ✅ 高亮改 u16 边界 `1..0x200`；`#hexAddr` 改只读+自绘十六进制键盘；`editByte` 接入 `S.lastWrite`+`undoChip` |
| 7 | **键盘与类型脱节**：dec 模式没有 `.`/`-`（`f32` 输不了小数）；Bytes 编辑仍预填旧值；`#valInput` 漏传标题 | agy | ✅ dec 键盘加 `.`/`-`；Bytes 编辑不预填 + 标题带原值；`#valInput` 标题带当前值 |
| 8 | **打包器对非 PPSSPP 硬编码**（MyBoy 显示「新增 classes4.dex」、安装日志写死包名）；体检通过后没有换包入口 | agy | 🟡 dex 号与「换一个」按钮已动态化；BUILD_STEPS/INSTALL_LOG 仍为演示文本（下一轮） |
| 9 | `verify`-式问题：`verify.sh` 只查 PID 不看日志来源、`run.sh` 自检不参与退出码（这是 M0 的，不在本轮） | codex | ⏭ 已在 M0 修复 |
| 10 | 遮罩只挡指针，Tab 仍能操作底层控件、关层不恢复焦点 | codex | ⏭ 记录待办（原型是演示，未做 a11y 焦点管理） |

## 复跑（浏览器回归）

```
_test.mjs   主链路 15 项   通过（hex 高亮数 32→22，因为改成了 u16 判定）
_test2.mjs  十六进制/Bytes  通过（键盘标题现在是「改 4 字节 @ …（原 5A 00 00 00）」）
_test3.mjs  评审修复项     通过（冻结角标在面板打开时隐藏；0 命中且无 undo 时不再渲染 #zeroUndo）
_test4.mjs  商店 S2       通过（itemId 01→04，价格 10→1）
```
