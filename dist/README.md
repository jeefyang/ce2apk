# CE2APK 真机测试包（下载 & 本地构建）

> **仓库不再提交产物。** `dist/*.apk`、`dist/*.zip` 与 `dist/SHA256SUMS.txt` 已进 `.gitignore`，本目录只留这份说明。
> 这样仓库体积不会随每次发版膨胀。

## 去哪拿 APK

| 方式 | 地址 | 适用 |
|---|---|---|
| **GitHub Release**（推荐） | <https://github.com/jeefyang/ce2apk/releases> | 每个 tag `v<版本>` 自动挂上 `CE2APK-Patcher-v<版本>.apk`、`CE2APK-Game-v<版本>-arm64-test.apk`、**PC 工具 `ce2apk-pc-v<版本>.zip`**、`SHA256SUMS.txt` |
| **Actions artifact** | 最近一次 CI 运行的 `ce2apk-apk` 产物 | main 上的未发布版本、想先试试的构建 |
| **本地自己构建** | 见下 | 改完代码想立刻装机验证 |

Patcher App 内「6. 在线更新（GitHub Releases）」也是从上面的 Release 直接下载安装。

## 电脑上给手机 APK 打补丁：`ce2apk-pc-v<版本>.zip`

Release 里的 `ce2apk-pc-v<版本>.zip` 是**PC 端全量打包器**（不是 APK）：

```bash
unzip ce2apk-pc-v<版本>.zip && cd ce2apk-pc-v<版本>
cat PC-TOOL-README.txt            # 依赖 + 快速上手
bash tools/m0/build.sh                                  # 需要 JDK 11+ 与 Android SDK（build-tools 35.0.1 + platforms/android-35）
bash tools/m0/run.sh /path/to/some.apk out/some-patched.apk   # 自动按原包 ABI 配 so；final Application 自动去 final
adb install -r out/some-patched.apk                     # 统一签名 tools/m0/ce2apk.jks，装完点右侧 CE 球
```

路径都能用环境变量覆盖：`JDK=` `SDK=` `BT=` `AJ=` `PY=`（例：`SDK=/d/android_sdk bash tools/m0/build.sh`）。
包里有 4 个 ABI 的 `libscan-*.so`（arm64-v8a / armeabi-v7a / x86_64 / x86）、payload 源码、`tools/m0` 全部脚本与源码、两个小夹具。
本地重新生成：`python tools/pack_pc_tool.py`（写 `dist/ce2apk-pc-v<版本>.zip`）。

## 本地自己构建

```bash
# 1) 打包器 App → patcher/android/app/build/outputs/apk/debug/app-debug.apk
cd patcher/android && ./gradlew assembleDebug

# 2) 或者一步到位（改版本记录 → 生成 ChangelogData → 自测 → 构建 payload /
#    游戏测试包 / Patcher App → 写 dist/CE2APK-Patcher-v<版本>.apk、
#    dist/CE2APK-Game-v<版本>-arm64-test.apk、dist/ce2apk-pc-v<版本>.zip + dist/SHA256SUMS.txt）
bash tools/release.sh 0.9.0 --title "版本标题" --note "更新描述1"
# 只想打本地包、不改版本记录时，按工具链直接跑：
bash tools/m0/build.sh
bash tools/m0/run.sh tools/m0/fixtures/game.apk out/game-patched.apk payload/native/out/libscan-arm64-v8a.so
```

构建出来的 `dist/*.apk` 只用于本地 `adb install`，**不进 git**（`git status` 里看不到它们）。
`tools/m0/build.sh` / `run.sh` 的 JDK / SDK / build-tools / keystore / python 路径都能用环境变量覆盖，
Windows Git Bash 与 Linux runner 通用，说明见 `tools/m0/README.md`。

## 两个 APK 是什么

| 文件 | 是什么 |
|---|---|
| `CE2APK-Patcher-v<版本>.apk` | **手机端打包器**：选 APK → 体检 → 注入打包 → 安装/自检；含「版本记录」与「在线更新」 |
| `CE2APK-Game-v<版本>-arm64-test.apk` | 已注入的测试小游戏（`com.ce2apk.game`，arm64-v8a）——装上就能看浮球 / 面板（设置页带版本记录） |
| `ce2apk-pc-v<版本>.zip` | **PC 端全量打包器**（解压后在电脑上给手机 APK 打补丁；见上） |
| `SHA256SUMS.txt` | 上面三个文件的 SHA-256（每次构建/发布时现算） |

> 两个 APK 都已签好（v2+v3，统一签名 `tools/m0/ce2apk.jks`）。装之前手机要允许「未知来源」；装过 v0.8.1 及之后的版本可在 Patcher App 内「6. 在线更新」直接下载覆盖升级。

## 安装

```bash
adb install -r CE2APK-Patcher-v<版本>.apk
adb install -r CE2APK-Game-v<版本>-arm64-test.apk
```

也可以直接拷到手机点安装。

## 路线 A：直接看载荷（最快，1 分钟）

1. 装 `CE2APK-Game-v<版本>-arm64-test.apk`，打开（界面显示「金币: N / 生命: 1000」，金币每 100ms +1，**点屏幕生命 −10**）
2. 屏幕右侧应该出现一个 **CE 圆球**（可拖、可吸边；半透明半缩进）
3. 点球 → 打开面板（搜索 / 地址表 / 内存 / 设置 四页签）
4. 试一下：输入 `1000` → 首次扫描 → 点两下屏幕（生命 1000→980）→ 输入 `980` → 再次扫描 → 命中 1
   → 点值改成 `9999` → 关上球看 HUD 变 9999 → 加地址表 → 冻结 → 再点屏幕，值还是 9999
5. logcat 看这几行（`adb logcat -s CE2APK:*`）：
   ```
   [boot] attach_enter / so_loaded / so_requested / attach_return / application_created
   [boot] proc=com.ce2apk.game main=true
   [boot] jni_ping=1 scannable=NNN selftest=2
   [overlay] mounted mode=DECOR_VIEW
   ```

## 路线 B：用打包器打你自己的 APK

1. 打开 **CE2APK 注入打包器** → 「选择 APK」（系统文件选择器，选一个第三方 APK）
2. 点「体检」→ 看包名 / Application / minSdk / ABIs / 能不能注入（不能会红字写原因 + 建议）
3. 点「开始打包」→ 看进度条走到 100%、结果卡片
   - 输出 APK 在 app 私有目录（结果卡片会显示路径）
   - 载荷已内置：`payload.dex`（300 KB）+ `libscan-{arm64-v8a,armeabi-v7a,x86_64}.so`
4. 「Shizuku 安装并自检」：
   - 手机装了 Shizuku 并且已授权 → 自动卸载/安装/拉起/拉 logcat
   - 没装 Shizuku → 右上角红标「未连接 Shizuku」，走降级（自己手动装输出 APK）
5. 打开被注入的 App → 右侧看球（面板标题显示 `CE2APK v<版本>`，设置页底部有全部版本记录）
6. 打包器 App 底部「6. 在线更新」可检查 GitHub 最新 Release 并直接下载安装新版本

## 已知会「被拒绝」的情况（不是 bug）

| 情况 | 错误码 |
|---|---|
| 目标 APK 的 minSdk < 24 | `ERR_MIN_SDK_TOO_LOW` |
| 目标 APK 有多个 ABI 目录（如 arm64 + armeabi），而载荷只有单 ABI | `ERR_ABI_MISMATCH` |
| 目标 Application 是 `final` 类（如 Hermit） | `ERR_FINAL_CLASS` |
| split / 多 APK 包 | `ERR_SPLIT` |

> 已知真机风险：**从未在 ARM 真机上跑过**（之前全在 x86_64 模拟器上验的）。如果 arm64 起不来，
> 请把 `adb logcat -s CE2APK:* AndroidRuntime:E` 的完整输出发回来。

## 出问题时抓日志

```bash
adb logcat -c && adb shell monkey -p <包名> -c android.intent.category.LAUNCHER 1
adb logcat -d -s CE2APK:I AndroidRuntime:E > ce2apk-log.txt
```
把 `ce2apk-log.txt` 发回来即可。

## 构建信息

- payload.dex 约 320 KB（含 Boot / core / ui 全部，内置 ChangelogData 版本记录）
- libscan-arm64-v8a.so 约 65 KB · armeabi-v7a 约 65 KB · x86_64 约 61 KB
- APK 的 sha256：看 Release / artifact 里的 `SHA256SUMS.txt`（本地产物则是 `dist/SHA256SUMS.txt`，不入库）
- 每次构建的版本号、日期、更新描述来源：仓库根 `CHANGELOG.json`
