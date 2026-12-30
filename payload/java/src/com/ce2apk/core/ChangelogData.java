// 本文件由 tools/gen_changelog_java.py 根据仓库根目录 CHANGELOG.json 自动生成，请勿手改。
package com.ce2apk.core;

/**
 * 注入端（悬浮面板）内置的版本记录：版本号、日期、标题与更新描述，按版本号从新到旧排列。
 */
public final class ChangelogData {
    private ChangelogData() {}

    /** 当前版本号（与 CHANGELOG.json 顶层 version 一致）。 */
    public static final String VERSION = "0.8.3";

    /** 全部版本号，从新到旧。 */
    public static final String[] VERSIONS = {
            "0.8.3",
            "0.8.2",
            "0.8.1",
            "0.8.0",
            "0.7.0",
            "0.6.0",
    };

    /** 每个版本的发布日期（YYYY-MM-DD）。 */
    public static final String[] DATES = {
            "2026-12-30",
            "2026-12-30",
            "2026-12-30",
            "2026-12-30",
            "2026-12-30",
            "2026-12-30",
    };

    /** 每个版本的标题。 */
    public static final String[] TITLES = {
            "PC 全量打包器：多 ABI / 去 final / 动态全量 Boot",
            "属性测试全覆盖 + 应用图标",
            "统一签名，修复在线更新无法覆盖安装",
            "在线更新、版本号产物名与注入端版本记录",
            "版本追踪与更新日志",
            "M6/M7 打包器 App 基线",
    };

    /** NOTES[i] 为 VERSIONS[i] 的更新描述列表。 */
    public static final String[][] NOTES = {
            {
                    "PC 侧 tools/m0 升级为全量打包器：PatchTool 支持多 --so 按 ELF 自动注入 lib/<abi>/libutil.so；payload 新增 x86 的 libscan-x86.so；run.sh 按原包 ABI 自动注入全部匹配载荷",
                    "新增 DexDefinal 清除 final Application 的 ACC_FINAL 并重算 dex 校验和；dynboot.sh 输出全量动态 Boot dex（含 Overlay/UI/Native）",
                    "4 个 GBA 模拟器实测：Retra / Lemuroid / mGBA 0.3 在模拟器装起并 [overlay] mounted 挂上 CE 球与面板；mGBA 0.9（arm64-only）打包自检通过",
            },
            {
                    "把曾经修过的漏洞/缺陷转化为属性测试：新增 payload/java RegressionPropertiesTest（29,660 断言）、patcher/core PatcherPropertyTest（12,847 断言）、core Java ScanProperties + core C test_properties + payload native test_host、prototype 历史修复点属性测试（31 条）、tools 属性测试（29 项），CI 全部接入",
                    "属性测试暴露并修复：core Java 引擎 i64 越界写入、BETWEEN/再次扫描整数参数截断、差值溢出误命中、浮点差值参数校验；版本排序预发布口径、release.sh 空白 --note 校验、release_notes 下载文件名带版本号；prototype parseInputValue 严格校验与 hideKeypad 状态清理",
                    "新增 Patcher App 应用图标（深石板底 + CE 扫描环：VectorDrawable 自适应图标 + 5 档 PNG + 1024 母版 docs/icon/）",
            },
            {
                    "Patcher App 本地构建与 GitHub Actions 构建统一使用仓库内置签名（tools/m0/ce2apk.jks），在线更新下载的 Release APK 可直接覆盖安装升级",
                    "修复：从 GitHub 下载更新包后系统安装器签名不一致（旧版 CI 用临时 debug 证书，INSTALL_FAILED_UPDATE_INCOMPATIBLE）；v0.8.0 及更早从 Release 装的用户需卸载重装一次，此后的版本可在线覆盖升级",
            },
            {
                    "Patcher App 新增「6. 在线更新」：自动查询 GitHub 最新 Release（含发布说明），发现新版本可一键从 GitHub 下载 APK 并调起系统安装器升级",
                    "打包产物文件名带版本号：dist/CE2APK-Patcher-v0.8.0.apk、dist/CE2APK-Game-v0.8.0-arm64-test.apk；Patcher 打包输出名也带版本号（<原名>-patched-v0.8.0-<时间>.apk）",
                    "注入端悬浮面板：标题显示 CE2APK v0.8.0，设置页新增「版本记录」卡片列出全部版本号与更新描述（由 tools/gen_changelog_java.py 从 CHANGELOG.json 生成 ChangelogData，从新到旧排序）",
                    "新增 ChangelogDataTest 自测；CI 增加 ChangelogData 同步校验与 payload 自测；发版脚本同步构建 payload/测试小游戏/Patcher APK",
            },
            {
                    "新增版本号追踪：每个版本的版本号、日期与更新描述统一记录在根目录 CHANGELOG.json，构建时自动写入 versionName / versionCode",
                    "Patcher App 内新增「5. 版本记录」卡片，按版本号从新到旧列出所有版本号和更新描述，并标注当前版本",
                    "标题栏显示当前版本号（v0.7.0）",
            },
            {
                    "手机端打包器 App：选 APK → 体检 → 修改 Manifest → 注入 dex/so → 重写 ZIP → 对齐签名 → Shizuku 安装与四级自检",
                    "体检卡片新增反校验指纹提示（TamperScan，仅提示、不自动 patch）",
                    "横屏两栏布局、Edge-to-Edge 适配与 44dp 触控热区修复",
            },
    };

    /** 版本记录条数。 */
    public static final int COUNT = VERSIONS.length;
}
