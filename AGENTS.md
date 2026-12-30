# AGENTS.md — CE2APK 项目协作规则

本文件面向所有在本仓库（`/d/my/ce2apk`，GitHub `jeefyang/ce2apk`，分支 `main`）工作的会话、bot 与子 agent。
动手前先看：`docs/00-README.md`（文档索引）、`docs/08-当前状态.md`（当前状态）、根目录 `CHANGELOG.json`（版本记录）。

## 一、任务分级与派发（主人 2026-12-30 定下的规则）

先判断任务的**难度和大小**，再决定谁来做；**不能一个人在一个会话里把中等以上任务全包**：

- **小任务**（单点改动、1–2 个文件、当前会话内带验证就能收口）：
  当前会话直接做完，不用派发。
- **中等 / 大任务、跨多模块任务**（例如：打包器 App + 注入载荷 + UI + 发版脚本一起改）：
  1. 先拆成**互不重叠**的子任务，每个写清：目标、涉及文件/目录、验收信号（命令/断言/预期回显）。
  2. 用 `orca agent launch` 派发给子 agent 并行做；任务书可放 `tools/dispatch/spec-*.txt`。
  3. 主控只做拆解、派发、跟踪（`orca agent list|show|read|send`）、验收、合并，以及最终构建/发版；记下每个子 agent 的会话 id。
  4. 可用子 agent：`orca agent installed`（claude / codex / opencode / pi / omp / copilot / zcode / antigravity / dsh）。
- **独立审查**（挑刺、交叉验证、代码评审）：派给另一个子 agent 做只读评审（不要改文件），主控负责收口修改；
  不要自己既当运动员又当裁判。
- 汇报时说清：怎么拆的、派给谁了、哪些是自己做的、验证证据是什么。

## 二、版本号与发版约定

- **单一数据源**：版本号、日期、标题、更新描述统一写根目录 `CHANGELOG.json`
  （`version` / `versionCode` / `releases[]`），按版本号从新到旧排列。
- **自动注入**：
  - Patcher App：`patcher/android/app/build.gradle` 构建时读取 `CHANGELOG.json` 写入 `versionName` / `versionCode`，
    并同步为 APK 内 `assets/changelog.json`（App 内「5. 版本记录」卡片展示）。
  - 注入端悬浮面板：改完 `CHANGELOG.json` 必须运行 `python tools/gen_changelog_java.py` 重新生成
    `com.ce2apk.core.ChangelogData`（`payload/java` 与 `payload/android` 各一份），
    并用 `python tools/gen_changelog_java.py --check` 确认同步；**不要手改 `ChangelogData.java`**。
- **产物文件名带版本号**：
  - `dist/CE2APK-Patcher-v<version>.apk`
  - `dist/CE2APK-Game-v<version>-arm64-test.apk`
  - App 内打包输出：`<原名>-patched-v<version>-<HHmmss>.apk`
  - CI 与 `dist/SHA256SUMS.txt` 同步这套命名。
- **签名**：本地与 GitHub Actions 统一使用仓库内置 `tools/m0/ce2apk.jks`（alias `ce2apk`，密码 `android`），
  保证 App 内「6. 在线更新」从 GitHub Release 下载的 APK 能直接覆盖安装。
- **在线更新**：Patcher App 查 `https://api.github.com/repos/jeefyang/ce2apk/releases/latest`，
  选资产 `CE2APK-Patcher-*.apk` 下载；发版必须推 tag `v<version>`，CI 才会创建 Release。
- **发版只用一键脚本**（改 `CHANGELOG.json` → 生成 ChangelogData → 自测 → 构建 payload / 游戏测试包 / Patcher App →
  同步 `dist/` → commit + tag → push）：

  ```bash
  bash tools/release.sh 0.9.0 --title "版本标题" --note "更新描述1" --note "更新描述2"
  # 选项：--dry-run 只校验不落盘；--no-build 跳过构建；--no-push 不推送
  ```

  任一步失败脚本会自动回滚 `CHANGELOG.json`。

## 三、自测命令（改动后至少跑相关项）

```bash
bash patcher/core/test_version.sh      # CHANGELOG 解析 + 版本排序（36 断言）
bash patcher/core/test_errors.sh       # PatcherErrors（254 断言）
bash patcher/core/test_tamper.sh       # TamperScan
bash patcher/core/test.sh              # 打包器核心全流程（99 断言）
bash payload/java/test.sh              # payload Java 层，含 ChangelogDataTest（13 断言）
python tools/gen_changelog_java.py --check
```

Patcher App 构建：`cd patcher/android && ./gradlew assembleDebug`（JDK 21 + Android SDK 35）。
模拟器：`emulator-5554`（1080×2340），可用 `adb` 安装/截图验证。

## 四、红线

- 不手改生成文件：`payload/*/.../ChangelogData.java`、`patcher/android/app/build/` 下产物。
- 不把 `out/`、`compat/apks/`、各 `build/`、`.gradle/`、`local.properties`、`orca_ctx.json` 提交进仓库（见 `.gitignore`）。
- 不在未跑相关自测、未实际验证（构建/模拟器/接口回显）的情况下宣称通过或成功。
