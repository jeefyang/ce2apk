# 第二轮评审的背景（M0 进行中）

## 已有
- `docs/00`~`06`：PRD、Patcher、Payload、里程碑、附录、第一轮评审记录
- `prototype/`：交互原型（含商店场景）
- `tools/m0/`：PC 侧 M0 工具
  - `Axml.java`：AXML 编辑（字符串池追加 + `application@android:name` 改值/插入）
  - `PatchTool.java`：读 APK → 改 manifest → 加 `classesN+1.dex` → 丢旧签名 → 写新 zip
  - `payload/java/src/com/ce2apk/Boot.java`：`extends android.app.Application`，在 attachBaseContext/onCreate 打日志
  - `build.sh`：javac + d8 → payload.dex；编译工具
  - `run.sh`：PatchTool → zipalign -p 4 → apksigner（v1+v2+v3，keystore 持久）

## 刚刚的事实（测试对象 Hermit 27.2.0）
`aapt2 dump xmltree` 显示：

```
E: application (line=39)
  A: android:name = "com.chimbori.hermitcrab.HermitApplication"
```

也就是说：**这个包有自定义 Application**，而当前 M0 的 `Boot extends android.app.Application` 会把 `HermitApplication` 顶掉 —— 一旦替换，原 Application 的初始化逻辑（崩溃上报、初始化等）就没了。

## 已知但可能没写进文档的事实
- `Boot` 目前还没有 `System.loadLibrary`（M0 只有 dex，没有 .so；NDK 本机没装）
- 没有在真机/模拟器上安装验证过（adb 没有连接设备）
- PatchTool 未做 zipalign/16KB 页对齐的自检；未验证 `android:extractNativeLibs`
- 只支持单体 APK；不处理 split
- 我们的 Boot 没有把原 Application 的 super 调用保留（因为根本没接管原类）

## 用户的问题
「看看还有其他重要的东西吗，用 codex 和 antigravity 左右互搏争论出结果」
