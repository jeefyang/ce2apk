# CE2APK — 注入式安卓内存修改工具

<p align="center"><img src="docs/icon/ce2apk-icon-1024.png" width="140" alt="CE2APK 图标"></p>

[![CI](https://github.com/jeefyang/ce2apk/actions/workflows/ci.yml/badge.svg)](https://github.com/jeefyang/ce2apk/actions/workflows/ci.yml)

> 无 root、同进程注入的安卓内存修改器，工作流对标 Cheat Engine / 金山游侠。
> 目标场景：非联网的模拟器（GBA / PSP）与单机游戏（Unity / 原生 / Godot）。

当前版本：**v0.8.6**（版本号与更新描述见 [`CHANGELOG.json`](CHANGELOG.json)）

## 仓库结构

| 目录 | 内容 |
|---|---|
| `docs/` | 产品/技术文档（00–09 与评审记录），入口：`docs/00-README.md` |
| `patcher/core/` | 手机端打包器核心（纯 Java）：AXML 编辑 / dex 注入 / ZIP 重写 / 对齐 / 签名 / 反校验 |
| `patcher/android/` | 打包器 Android App（Gradle，纯代码 UI，含「版本记录」更新日志页） |
| `payload/native/` | 注入载荷 `libscan-*.so`：进程内存读写 / 扫描会话 / 冻结 / 探针 / 快照 |
| `payload/java/`、`payload/android/` | 注入载荷 Java 层与游戏内悬浮面板（搜索 / 地址表 / 内存 / 设置） |
| `core/` | 扫描引擎语义基准（Java）与 C 移植 |
| `prototype/` | 单文件 HTML 交互原型 |
| `tools/m0/` | PC 侧打补丁工具与测试夹具 |
| `dist/` | 只放说明（`README.md`）与本地构出的产物：**都不入库**（`.gitignore` 忽略）。从 GitHub Releases / Actions artifact `ce2apk-apk` 下载，或本地 `gradlew assembleDebug` / `tools/release.sh` 自己生成（`CE2APK-Patcher-v<版本>.apk`、`CE2APK-Game-v<版本>-arm64-test.apk`、PC 工具 `ce2apk-pc-v<版本>.zip`） |

## 版本追踪

每个版本的版本号和更新描述统一记录在根目录 [`CHANGELOG.json`](CHANGELOG.json)：

```json
{
  "version": "0.7.0",
  "versionCode": 2,
  "releases": [
    { "version": "0.7.0", "date": "2026-12-30", "title": "…", "notes": ["…"] }
  ]
}
```

- 构建打包器 App 时，Gradle 直接读取 `CHANGELOG.json` 写入 `versionName` / `versionCode`，并把文件同步到 APK 的 `assets/changelog.json`，无需改两处。
- Patcher App 内「5. 版本记录（更新日志）」卡片会列出全部版本号与更新描述，按版本号从新到旧排序，并标出当前安装版本。
- 注入端（游戏内悬浮面板）：`python tools/gen_changelog_java.py` 把 `CHANGELOG.json` 生成 `com.ce2apk.core.ChangelogData`（`payload/java` 与 `payload/android` 各一份），面板标题显示 `CE2APK v<版本>`，设置页底部「版本记录」列出全部版本号与更新描述（从新到旧）。
- App 内「6. 在线更新（GitHub Releases）」卡片：自动查询本仓库最新 Release，发现新版本可直接从 GitHub 下载 `CE2APK-Patcher-v<版本>.apk` 并调起系统安装器升级（走 GitHub public API，不需要 token）。
- 签名统一：本地构建与 GitHub Actions 构建都用仓库内置 `tools/m0/ce2apk.jks`（alias `ce2apk`），所以在线更新下载的 Release APK 可以直接覆盖安装；v0.8.0 及更早从 Release 装的用户需卸载重装一次才能进入这条升级链。
- 产物文件名带版本号：`CE2APK-Patcher-v<版本>.apk`、`CE2APK-Game-v<版本>-arm64-test.apk`、`ce2apk-pc-v<版本>.zip`；App 打包输出也带版本号 `<原名>-patched-v<版本>-<时间>.apk`。
- **PC 端打包工具也随 Release 发布**：`ce2apk-pc-v<版本>.zip` —— 解压后在电脑上给**任意**手机 APK 打补丁（多 ABI 自动配 so、自定义 final Application 自动去 final、全量动态 Boot 带悬浮面板）。依赖 JDK 11+ / Android SDK（build-tools 35.0.1 + platforms/android-35）/ python3；解压先看 `PC-TOOL-README.txt`，细节看包里的 `tools/m0/README.md`。本地重新生成：`python tools/pack_pc_tool.py`（默认写 `dist/ce2apk-pc-v<版本>.zip`）。
- **产物不入库**：`dist/*.apk`、`dist/*.zip` 与 `dist/SHA256SUMS.txt` 已在 `.gitignore` 里（仓库不再随版本变大）。两个 APK + PC 工具 zip 由 GitHub Actions 的 `build-apk` job 现场构建（Patcher 走 `./gradlew assembleDebug`，测试小游戏走 `tools/m0/build.sh` + `tools/m0/run.sh`，PC 工具走 `python tools/pack_pc_tool.py --out stage`），平时上传为 artifact `ce2apk-apk`，推 tag `v<版本>` 时自动挂到 GitHub Release（三个文件 + `SHA256SUMS.txt`）。本地跑 `tools/release.sh` 仍会把产物写进 `dist/`，只作本地验证。
- 发新版本用一键脚本（改版本记录 → 生成 ChangelogData → 自测 → 构建 payload / 游戏测试包 / Patcher App → 写本地 dist/ → commit + tag → push）：

```bash
bash tools/release.sh 0.8.0 --title "版本标题" --note "更新描述1" --note "更新描述2"
# 选项：--dry-run 只校验不落盘；--no-build 跳过构建；--no-push 不推送
```

任一步失败会自动回滚 `CHANGELOG.json`；脚本说明见 `tools/release.sh --help`。

## 构建

```bash
# 打包器 App（需要 JDK 21 + Android SDK 35；Gradle 走仓库自带的 wrapper 8.11.1）
cd patcher/android && ./gradlew assembleDebug

# 生成注入端版本记录（改完 CHANGELOG.json 后）
python tools/gen_changelog_java.py && python tools/gen_changelog_java.py --check

# 主机自测
bash patcher/core/test.sh
bash patcher/core/test_errors.sh
bash patcher/core/test_tamper.sh
bash patcher/core/test_version.sh
bash payload/java/test.sh
```

## 自动打包（GitHub Actions）

工作流：[`.github/workflows/ci.yml`](.github/workflows/ci.yml)，不需要配任何 secret（用内置 `GITHUB_TOKEN`）。

| 触发 | 做什么 |
|---|---|
| push 到 `main` | 跑 4 个主机自测 + payload 自测 + 校验 `ChangelogData.java` 与 `CHANGELOG.json` 同步 → `./gradlew assembleDebug` → 校验 APK 的 `versionName`/`versionCode` 与 `CHANGELOG.json` 一致、`assets/changelog.json` 存在 → 上传 artifact `ce2apk-apk`（带版本号的 APK + `SHA256SUMS.txt`） |
| push tag `v*` | 同上构建，并自动创建 GitHub Release，附加 `CE2APK-Patcher-v<版本>.apk`、`CE2APK-Game-v<版本>-arm64-test.apk`、`SHA256SUMS.txt`；Release 说明由 `tools/ci/release_notes.py` 从 `CHANGELOG.json` 对应版本条目生成 |
| pull_request | 只跑自测 + 构建，不发布 |
| 手动 Actions → CI → Run workflow | 填 `release_tag`（如 `v0.7.0`）可对已有 tag 补发/重发 Release；留空则只构建 |

发版流程不变：本地 `bash tools/release.sh 0.8.0 --title "…" --note "…"` 推 tag 之后，GitHub 自动出包并挂到 Releases；App 内点「检查更新」即可下载安装。

- 下载构建产物：仓库 Actions 页 → 对应 run → Artifacts `ce2apk-apk`，或 Releases 页直接下。
- JDK 用 Temurin 21；Android SDK 由 `android-actions/setup-android` 安装 `platforms;android-35` 与 `build-tools;35.0.1`。
- `patcher/android/gradle.properties` 里的 `org.gradle.java.home` 是 Windows 本机路径，CI 用 `-Dorg.gradle.java.home=$JAVA_HOME` 覆盖。

## 文档

- 总览与文档索引：[`docs/00-README.md`](docs/00-README.md)
- 当前状态快照：[`docs/08-当前状态.md`](docs/08-当前状态.md)
- 模拟器测试报告：[`docs/09-模拟测试报告.md`](docs/09-模拟测试报告.md)
