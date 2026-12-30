# 横屏布局重做（2026-12-30，antigravity `ctx_680871ed33e7`）

用户真机反馈「横屏的样式布局不太行」。`run_00df522efa48`。

## 改前（`docs/screenshots/landscape-before-*.png`）

- 横屏还是竖屏那套纵向堆叠：每行按钮拉满 2340px、高度被压扁
- 「首次扫描」按钮行直接被底部裁掉半个，结果区一点位置没有
- 键盘一弹结果区没了

## 改后（`docs/screenshots/landscape-after-*.png`）

- **两栏**：左栏控制区（类型 chip 行 / 输入框 / 模式 / 首次-再次扫描 / 撤销-对齐-清空），右栏结果列表
- 顶部 36dp 合并头：`CE2APK | 搜索 地址表 内存 设置 | 状态文字 | 键盘 缩球 ×`
- 结果行横屏单行：`地址 | − | 值 | + | 探 | +表`（步进器/探针/加表全在一行）
- 地址表：紧凑两行卡片；Hex/Struct 工具栏单行；设置页两列
- 键盘：横屏占左栏，右栏结果仍可见
- FloatingBall 补了导航栏 safe-inset
- 竖屏保持原来的上下排

## 产物

- gradle payload/android BUILD SUCCESSFUL；tools/m0 verify PASS
- **dist 已重建**：
  - `CE2APK-Patcher-debug.apk` sha256 `1429e91f…b8e7d3`
  - `CE2APK-Game-arm64-test.apk` sha256 `2c133b2d…11d1d3`
  - `SHA256SUMS.txt` 已更新并校验通过
