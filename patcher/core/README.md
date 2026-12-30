# M6 打包器核心

在仓库根目录用 Git Bash 运行 `bash patcher/core/test.sh`。默认使用 D 盘的 JDK 11、Android SDK 35、Build Tools 35.0.1，可覆盖环境变量 `JDK`、`SDK`、`BT`。脚本需要 tools/m0/fixtures 下的 hello、custom、hermit-27.2.0 APK、tools/m0/build/payload.dex、tools/m0/ce2apk.jks、payload/native/out 下三种 ABI 的 libscan 库和 payload 的 Java/UI 源码。产物保存在 `patcher/core/test/build/`。任一断言或外部工具失败都会以非零状态退出。

## 模块

- Patcher 保持原 inspect / patch 签名。七步回调依次报告体检、清单、载荷、重写、对齐检查、签名、静态自检。临时文件建在输出目录，通过后才替换目标，失败保留已有文件。错误文本由 PatcherErrors 提供。
- Axml 按资源 ID 读取和插入 android:name，补全相对类名，追加字符串后清除排序标志，必要时扩展资源映射。拒绝带 style 的池。体检识别 split 标记、uses-split、最低 SDK 和原 ABI 目录。
- Dex 通过 class_defs、type_ids 和 string_ids 查找精确类定义及父类，按 ACC_FINAL 拒绝 final Application。SelfCheck 重读签名包，检查清单、连续唯一 dex 编号、唯一 Boot 定义和父类、so 内容及签名。
- ApkZip 去掉旧签名，按最大 dex 编号加一写入载荷。根据小端 ELF 的 e_machine 选择一个 lib 目录。所有 so 强制 STORED 且按 16 KiB 对齐，其余 STORED 写入时按 4 KiB 对齐。以当前文件位置加 30 字节本地头和 UTF-8 文件名字节数得到基准偏移。0xd935 extra 字段含 6 字节头部和对齐值，再填零到下一个边界。签名前后都从中央目录定位本地头，复算数据偏移，检查 so 16 KiB、其他 STORED 至少 4 字节。
- Signer 用当前 Java 启动 apksigner.jar。可用 JVM 属性 `ce2apk.apksigner` 和 `ce2apk.keystore` 指定路径，默认使用 ANDROID_HOME 下 build-tools/35.0.1/lib/apksigner.jar 和 tools/m0/ce2apk.jks。别名 ce2apk，测试密码 android，仅供测试。设置 `-Dce2apk.debug=true` 可打印异常。

## 实测

2026-12-29 两个 APK 均通过默认 apksigner verify。由于 minSdk 24 的默认验签会跳过 v1，脚本额外指定 --min-sdk-version 23，要求三项都为 true。以下为回显节选。

```text
patcher/core/test/build/out.apk zipalign -c -P 16 4 OK
Verifies
Verified using v1 scheme (JAR signing): true
Verified using v2 scheme (APK Signature Scheme v2): true
Verified using v3 scheme (APK Signature Scheme v3): true
        A: http://schemas.android.com/apk/res/android:name(0x01010003)="com.ce2apk.Boot" (Raw: "com.ce2apk.Boot")
patcher/core/test/build/custom-out.apk zipalign -c -P 16 4 OK
Verifies
Verified using v1 scheme (JAR signing): true
Verified using v2 scheme (APK Signature Scheme v2): true
Verified using v3 scheme (APK Signature Scheme v3): true
        A: http://schemas.android.com/apk/res/android:name(0x01010003)="com.ce2apk.Boot" (Raw: "com.ce2apk.Boot")
Patcher 自测：78 通过 / 0 失败
```

## 限制

- inspect 判断原包条件。patch 需要提供父类匹配的完整 payloadDex。hello 用静态 dex。custom 的测试由脚本临时编译 Boot extends com.ce2apk.custom.MyApp 和完整载荷，MyApp 仅在编译类路径中。核心未内置动态 dex 编译器，父类不符返回 ERR_NO_PAYLOAD。
- 仅支持单 APK、minSdk 至少 24、普通 ZIP 和单个输入 so。已有同路径 libutil.so 会阻断写入。压缩条目重新压缩，大 dex 需要整块内存。未覆盖 ZIP64。
- JDK 11 主机验证覆盖静态阶段。手机端仍需替换签名子进程及适配 Java IO，未执行安装、启动和功能自检。

## 本轮修复

### 第二轮 Java 审查

- 整数冻结可用 `ValueFormat.parseLong` 和 `Native.freezeLong` 保留 i64 全部位。JNI 实现和 UI 调用由对应模块接入。
- 单库打包要求覆盖全部实际 ABI。载荷 ELF 必须为与机器架构一致的 ELF32 或 ELF64、ET_DYN，程序头表非空且位于文件内。签名后再次检查载荷。
- ZIP 预检拒绝绝对路径、反斜杠、上级路径段及重复名称，返回 `ERR_NOT_APK`。打开 ZIP 前先检查中央目录，目录上限 32 MiB。重写时累计目录头、UTF-8 名称和 extra（含对齐填充），实际输出上限 640 MiB，签名后也检查文件大小。超限返回 `ERR_ZIP_LIMIT`。
- `RuleSet.resolve` 加法溢出返回 -1，`CwCheat.relativeOffset` 减法溢出抛出 ArithmeticException，合法负差保持原值。
- 样式池、预览版 minSdk 代号、追加后超过 131,072 条的字符串池返回 `ERR_AXML_UNSUPPORTED`。清单结构损坏仍返回 `ERR_AXML_MALFORMED`。

### 第一轮修复

- P0、P1-1：Boot 在 onCreate 同步注册悬浮层生命周期，后台只调用 Native.ping、scannableMaps 和 selfTest。删除 M1 至 M7 中的 Java 堆地址扫描、写入、冻结、探针和基准测试。保留 attach_enter、attach_return、application_created 和 JNI_OnLoad 的 so_loaded 日志。
- P1-2：inspect(inApk) 继续收集原包 ABI。需要核对载荷时调用 inspect(inApk, payloadSo)。打包在创建临时文件前检查目标路径，原包没有 ABI 目录时允许使用载荷自身架构，否则必须匹配原目录。架构不符返回 ERR_ABI_MISMATCH，同路径 libutil.so 返回 ERR_LIB_COLLISION。签名后复核原包 ABI、ELF 对应路径和库内容。只有直接匹配 lib/<abi>/*.so 的文件才计入架构。当前接口只接受一份库，多 ABI 原包因覆盖不全返回 ERR_ABI_MISMATCH。
- P1-3：输入和签名产物分别预检，最多 50,000 项、每项 128 MiB、总解压量 512 MiB。清单上限 4 MiB，整块读取的 dex 和载荷各限 64 MiB。整块读取核对声明长度并检查 EOF，重写按实际输出字节扣减预算，包含新增载荷。超限返回 ERR_ZIP_LIMIT，finally 清理临时包。上限约束解压数据量，实际堆占用还包括 ZIP 元数据和解析对象。
- P1-4：AXML 以 long 校验池内偏移、变长前缀、数据和终止符。仅可选索引接受 -1。相同偏移共用解码结果，累计解码数据不超过池大小，字符串最多 131,072 条，元素嵌套最多 1,024 层。
- P1-5：Overlay 使用应用上下文，Activity 挂载随恢复事件迁移，销毁只清理当前宿主的挂载。系统悬浮窗独立保留。
- P2：只读取 manifest 直接子节点 uses-sdk 的 Android 属性 0x0101020c，接受十进制或十六进制整数类型及可解析的整数字符串。体检拒绝重复、缺号、前导零和溢出的 dex 编号。周期或逐帧回填在未确认恢复成功时建议 remove。
- 主机回归覆盖异常清单、ABI、dex 序列、虚报 ZIP 大小、失败清理和探针建议。设备启动日志、Activity 切换与系统悬浮窗仍需在 Android 设备上验证。
