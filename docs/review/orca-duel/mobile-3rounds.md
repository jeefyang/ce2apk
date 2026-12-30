# 移动端 UI 三轮评审（codex × antigravity）

由 Orca 编排，两个不同 agent 同时复审同一份 `prototype/index.html`，每轮「评审 → 修 → 再评审」，共 3 轮。

| 轮 | Run | 评审 | 结果 |
|---|---|---|---|
| R1 | `run_cd1ac7328c41` | codex 9 条 + agy 9 条 | 5 个 P0：`.pbody` 类名冲突、横屏媒体查询/autoOrient 打架、横屏键盘裁掉「确定」、触摸目标 <44、f32/hex 进制错 |
| R2 | `run_3d429ae2b95c` | codex 9 条 + agy 9 条（3 P0） | 面板贴左盖 HUD、hex 有符号/ f32 半成品、196px 键盘列挤爆 |
| R3 | `run_b24314896745` | codex 9 条 + agy 9 条（3 P0） | 3 个都是 R2 修复引入的回归：横屏键盘继承 52% 高度、媒体查询把竖屏面板顶回 8px、键盘标题挤成三行 |

## R1 → 修了什么

- 面板内层 `.pbody` 改名 `.pwrap`（和 Patcher 的 `.pbody` 撞名，白吃 90px 底部 padding）
- 面板结构改成 `.panel > .phead + .prow > (.pwrap + #keypad)`：竖屏 `.prow` column、横屏 row
- 媒体查询 `(pointer:coarse), (max-width:960px)`；`#btnRotate` 设 `__manualOrient` 防止 autoOrient 打回
- 触摸目标：`.iconbtn` 40、`.rrow .add` 36、`.btn.small` 加大、tabs 高 43、hex 字节放大
- f32 强制十进制；`parseInputValue` 按位宽还原 hex 有符号（FFFFFFFF → -1）
- 切 Tab / 类型 / 扫描模式 / 进制 → `hideKeypad()`；`kpPress('ok')` 校验失败→不收键盘
- toast 移到顶部；chip 分层；字号/对比度提一档；清掉残破 CSS

## R2 → 修了什么

- `.phone.landscape .panel{left:auto;right:8px;max-width:calc(100% - 16px)}`（竖屏改成全宽后横屏贴左了）
- 横屏键盘列 196 → 220，按键 `min-height:38px`，`kp-open` 宽 `min(480px, calc(100% - 16px))`
- 媒体查询补 `.phone.landscape .viewport{top:0}`、100dvw/dvh、safe-area
- `.chip.freeze` 保持 z-index 8，`.chip.undo` 提到 45
- 竖屏面板 `top:78`、`.kp-inline{flex:0 0 auto;max-height:52%}`；`commitKeypadIfOpen()` 搜索前先提交草稿
- `hexOf(v,type)`：i8 的 -1 显示 `FF`、i16 就是 `FFFF`；f32 永远十进制
- 穿透态进入前 `__ballUnsink()`；`selScan` 只在 changed/same/up/down 且无历史时提示
- hex 视图改一行 4 字节（窄屏不横向溢出、字节更好点）

## R3 → 修了什么

- `.phone.landscape .kp-inline{max-height:none}`（不再继承 52%）
- 媒体查询只给横屏面板 `top:8`，竖屏保持 `top:74`
- 键盘标题栏改成「标题 + ▾ 一行，值单独一行」；横屏单行 `flex-wrap:nowrap`
- 切进制按「旧进制 + 类型」还原（`FF` 切十进制 → `-1` 而不是 255）
- f32 搜索值先 `Math.fround()`（单精度）
- 键盘加用途标记 `kpTarget`：只有搜索框的草稿会被提交成搜索条件；`AC` 清空也算提交
- `editByte` 不再用单字节值污染条目的 `orig`（改前先存整条的值）
- hex 行内字节用 margin 而不是尾随空格对齐

## 当前状态

- `tests/properties.mjs`：**40 条属性测试全过**
- `tests/_test.mjs` `_test2` `_test3` `_test4`：全过
- 仍留白（评审也标了 P2 或不做）：>960px 宽触屏平板的横屏判定、真机 `safe-area-inset` 完整适配、hex 行内对齐的像素级打磨
