// 本文件由 tools/gen_changelog_java.py 根据仓库根目录 CHANGELOG.json 自动生成，请勿手改。
package com.ce2apk.core;

/**
 * 注入端（悬浮面板）内置的版本记录：版本号、日期、标题与更新描述，按版本号从新到旧排列。
 */
public final class ChangelogData {
    private ChangelogData() {}

    /** 当前版本号（与 CHANGELOG.json 顶层 version 一致）。 */
    public static final String VERSION = "0.8.8";

    /** 全部版本号，从新到旧。 */
    public static final String[] VERSIONS = {
            "0.8.8",
            "0.8.7",
            "0.8.6",
            "0.8.4",
            "0.8.3",
            "0.8.2",
            "0.8.1",
            "0.8.0",
            "0.7.0",
            "0.6.0",
    };

    /** 每个版本的发布日期（YYYY-MM-DD）。 */
    public static final String[] DATES = {
            "2026-12-31",
            "2026-12-31",
            "2026-12-31",
            "2026-12-30",
            "2026-12-30",
            "2026-12-30",
            "2026-12-30",
            "2026-12-30",
            "2026-12-30",
            "2026-12-30",
    };

    /** 每个版本的标题。 */
    public static final String[] TITLES = {
            "在线更新前置与版本记录内部滚动优化",
            "手机端免编译器完整打包 + 越界写入四模式开关 + PC 桌面版发版同步",
            "CE 级全量升级：XOR 加密扫描 / 模拟器双模式锁区 / 防搬家追址 / 组合与联合搜索 / 金手指与大端序",
            "修复扫描线程自身的误命中",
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
                    "Patcher App 将「在线更新」提前到第 5 张卡片，「版本记录」置底作为第 6 张卡片，查找更新按钮不再需要拉过长日志",
                    "版本记录区域新增 260dp 限高独立滚动容器与常驻滚动条，处理嵌套滑动手势不与整页冲突",
            },
            {
                    "手机端 Patcher 原生支持完整打补丁：纯 Java 进程内 apksig v1/v2/v3 签名（兼容旧版 Android PKCS12 密钥）、免 javac/d8 微型 DynBoot DEX 合成、跨多 DEX 祖先链类级与方法级 final 清除、4 ABI 全量注入与 minSdk≥21 放宽",
                    "注入端设置页新增「越界写入模式」四态开关（严格拦截 / 钳制上限 / 低位截断 / 金山自由扩宽），覆盖单条修改、地址表、批量修改、冻结与步进器，XOR 自动安全回退",
                    "PC 桌面版构建（tools/pc-gui/build.sh）强制刷新 payload.dex，发版脚本（tools/release.sh）自动联动打包并同步 ce2apk-pc-gui-win64.zip，补齐 CI 属性测试 SDK 透传与全量属性测试",
            },
            {
                    "新增 XOR 加密数值扫描（自动反推密钥、明文读写与冻结）与精简/完全双模式扫描范围选择（一键掌机复古/中型主机/大型主机 + 13 种模拟器 RAM 特征与机种筛选），修复 maps 超 4096 行截断并将 HIT_LIMIT 提至 16M",
                    "新增地址搬家邻域指纹检测与自动重追（verifyAnchor/relocateByAnchor）、1 级指针扫描与绑定（优先扫描 .so 静态数据段）",
                    "新增 All 联合类型首扫、组合搜索（Group）、字符串搜索（UTF-8/UTF-16LE/BE）、无符号显示/输入、浮点近似范围匹配、搜索结果批量改/二分试错，以及 CT 地址表按包名持久化与 JSON 导入导出",
                    "新增冻结模式细分（=/≥/≤ + XOR 回写）、大端序（Big Endian）支持、8 层多层撤销与首/上值对比、Hex 视图实时解码条与帧间变化字节标红高亮、GBA/PSP 金手指直用浮层，以及 Unity IL2CPP 类/字段浏览（F-1002）",
            },
            {
                    "扫描时排除扫描线程自身的栈，避免把输入的搜索值当成游戏数据。",
                    "提示对齐设置在下次首次扫描时生效，补充零命中后的操作说明。",
            },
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
