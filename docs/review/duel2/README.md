# 第二轮左右互搏：M0 的漏洞（三轮）

- **背景**：`context.md`
- **参与方**：`codex-cli` 两个独立会话（查漏方 / 反方）。**Antigravity 依旧无法非交互驱动**（它的 agent 后端 `language_server.exe` 需要 IDE 通过 stdin 握手 `initial metadata`，不是 CLI）。
- **三轮**：`r1-gapfinder.md`（12 条）→ `r2-defender.md`（逐条裁决 + 5 件本轮要做的事）→ `r3-final.md`（查漏方收尾）

## 查漏方 12 条（按阻断程度）

| # | 问题 | 裁决 |
|---|---|---|
| 1 | 自定义 Application 被直接替换（Hermit 样本不成立） | 采纳 |
| 2 | `getApplicationName()` 只读 rawValue，可能把「有」判成「没有」 | 合并进 1 |
| 3 | 根本产生不了 M0 要求的 native 信号（没有 .so） | 部分采纳（拆 M0a/M0b） |
| 4 | 无 `android:name` 分支会写坏字符串池（多次追加互相覆盖）+ 没处理 resource map | 采纳 |
| 5 | 多 dex 只有编号计算，没有可加载性证明 | 部分采纳 |
| 6 | 验收没有设备、无证据采集 | 采纳 |
| 7 | final / 混淆 Application 未列入阻断 | 合并进 1 |
| 8 | 16KB 对齐与 `zipalign -p 4` 冲突 | 部分采纳 |
| 9 | 签名验证没记录证书指纹/方案 | 采纳 |
| 10 | UTF-8 字符串池长度读反 + style offsets 丢失 | 部分采纳（修 UTF-8，拒绝 style） |
| 11 | 启动日志契约三套口径 | 合并进 6 |
| 12 | `build.sh` 会删掉测试输入 | 采纳 |

## 反方裁定：本轮只做 5 件

1. 保住样本（`fixtures/`，编译两次哈希不变）
2. 限制支持范围（拒绝自定义 Application；补 typedValue 解析）
3. 修 AXML（多字符串追加、resource map、UTF-8 长度）
4. 验收成品（run.sh：dex 连号 / Boot 类 / `zipalign -c` / 完整验签 + 证书指纹）
5. 打通展示（`verify.sh`，无设备打印 NOT_RUN）

> 反方补充、查漏方接受的一点：**缺少正向演示样本** → 构建了 `fixtures/hello.apk`，与 Hermit 组成正反夹具。

## 落地结果

| 项 | 状态 |
|---|---|
| fixtures：`hello.apk`（正向）、`hermit-27.2.0.apk`（反向） | ✅ |
| `Axml` 三态 application@name + resource map 扩展 + UTF-8 长度修正 + 拒绝 style | ✅ |
| `PatchTool` 策略拒绝（exit 3/4）+ 写回自检 + dex 连号 + Boot 类存在性 | ✅ |
| `run.sh` 全量自检（zipalign -c / apksigner -v / 证书 SHA-256 / 产物 SHA-256） | ✅ |
| `verify.sh`（无设备 → NOT_RUN） | ✅ |
| 文档：M0 拆 M0a/M0b、支持策略表、日志契约 | ✅ |
| 动态 Bootstrap / NDK / 16KB ELF / 真机验收 | ⏭ 下一轮 |
