# CE2APK 真机测试包（v0.8.1）

| 文件 | 是什么 | 大小 |
|---|---|---|
| `CE2APK-Patcher-v0.8.1.apk` | **手机端打包器**（选 APK → 体检 → 注入打包 → 安装/自检；含在线更新与版本记录） | ~479 KB |
| `CE2APK-Game-v0.8.1-arm64-test.apk` | 已注入的测试小游戏（`com.ce2apk.game`，arm64-v8a）——装上就能看浮球/面板（设置页带版本记录） | 238 KB |

> 两个 APK 都已签好（v2+v3，统一签名 `tools/m0/ce2apk.jks`）。装之前手机要允许「未知来源」；以后版本可在 Patcher App 内「6. 在线更新」直接下载覆盖升级。

## 安装

```bash
adb install -r CE2APK-Patcher-v0.8.1.apk
adb install -r CE2APK-Game-v0.8.1-arm64-test.apk
```

也可以直接拷到手机点安装。

## 路线 A：直接看载荷（最快，1 分钟）

1. 装 `CE2APK-Game-v0.8.1-arm64-test.apk`，打开（界面显示「金币: N / 生命: 1000」，金币每 100ms +1，**点屏幕生命 −10**）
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
5. 打开被注入的 App → 右侧看球（面板标题显示 `CE2APK v0.8.1`，设置页底部有全部版本记录）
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

- payload.dex 326616 B（含 Boot / core / ui 全部，内置 ChangelogData 版本记录）
- libscan-arm64-v8a.so 65184 B · armeabi-v7a 65188 B · x86_64 61352 B
- patcher APK sha256：见同目录 `SHA256SUMS.txt`
