# 注入打包器（Patcher）需求文档

- **模块编号**：F-1xx / F-8xx / F-9xx
- **运行位置**：手机端应用（Patcher App），无需 root
- **输入**：用户选择的 APK 文件（单体包）
- **输出**：打好补丁、已签名、已安装的 APK

---

## 1. 职责边界

**负责**：体检 → 决策 → 改 manifest → 注入 dex/so → 重写 ZIP → 对齐 → 签名 → 安装 → 自检。

**不负责**：扫描与修改内存（那是载荷的事）；不修资源；不处理加固包。

**硬约束**：
- 不引入 aapt2（不改 `resources.arsc`，不加资源）
- 只改一条 manifest 属性（`<application android:name>`），不加 `<activity>`
- 其余 ZIP 条目必须原样保留压缩方式与数据

---

## 2. 流程总览

```
[1] 选择 APK
      ↓
[2] 体检（F-101..F-103）──→ 不可注入 → 中止并给出原因
      ↓ 可注入
[3] 决策：Bootstrap 分支 / dex 编号 / ABI / 对齐要求
      ↓
[4] AXML 编辑（F-104..F-106）→ 新 AndroidManifest.xml
      ↓
[5] dex 注入（F-107..F-108）
      ↓
[6] .so 注入（F-109）
      ↓
[7] ZIP 重写（F-110）+ 对齐（F-111）
      ↓
[8] 签名（F-112..F-113）
      ↓
[9] 静态自检（F-114）──→ 失败 → 回滚
      ↓
[10] Shizuku 卸载/安装/启动（F-115..F-116）
      ↓
[11] 启动自检 + 堆栈指纹（F-802..F-803）──→ 失败 → 保存现场并提示
      ↓
[12] 成功：进入目标应用
```

---

## 3. 功能需求明细

### 3.1 体检（F-101 ~ F-103）

| 编号 | 优先级 | 需求 | 输出字段 |
|---|---|---|---|
| F-101 | P0 | 解析 `AndroidManifest.xml`（AXML 二进制格式） | `package`、`application@android:name`、`minSdk`、`targetSdk`、`extractNativeLibs`、`android:debuggable`、声明的 `android:process` 列表 |
| F-102 | P0 | 列出 `lib/` 下 ABI 目录；统计 `classes*.dex` 数量；读取签名证书 SHA-256 | `abis[]`、`dex_count`、`signer_sha256`、`signer_subject` |
| F-103 | P0 | 加固 / 异常包识别，命中则阻断 | 见下表 |

**F-103 阻断规则**

| 特征 | 判定 |
|---|---|
| 无 `classes.dex` | 异常包，阻断 |
| `application@android:name` 指向已知壳类（如 `com.tencent.StubShell.*`、`com.stub.StubApp`） | 加固包，阻断 |
| `classes.dex` 头部魔数不在 `dex\n035` ~ `dex\n041` 之间 | 异常包，阻断 |
| 运行设备 API < 21 | 阻断（`classesN.dex` 需要 ART 多 dex 支持）。**注意判断依据是设备运行时版本，不是 APK 的 `minSdk`**：`minSdk=19` 的包装在 Android 14 上运行环境仍是现代 ART |
| 存在 `config.*.apk` 之外的 split 声明 | 提示「P2 支持，当前仅单体包」 |

### 3.2 AXML 编辑器（F-104 ~ F-106）

| 编号 | 优先级 | 需求 |
|---|---|---|
| F-104 | P0 | 读取 / 修改 / 新增 `<application>` 上的 `android:name` 属性；支持相对名（`.App`、`App`）按 `package` 补全为全限定名 |
| F-105 | P1 | 在 `<manifest>` 子元素中新增 `<uses-permission android:name="android.permission.SYSTEM_ALERT_WINDOW"/>` |
| F-106 | P0 | 写回自检：重新解析产物，校验属性值、属性计数、chunk 尺寸、字符串池索引合法性 |

**实现要点**

- 格式：`RES_XML_TYPE` → `RES_STRING_POOL_TYPE` → `RES_XML_RESOURCE_MAP_TYPE` → 顺序的 XML 节点
- 属性存在时：向字符串池追加新字符串，改属性中的字符串索引
- 属性不存在时：在 `<application>` 元素属性区插入一条属性 = 5 个 dword（`ns` / `name` / `rawValue` / `typedValue` 头 dword（`size:16 | res0:8 | dataType:8`） / `data`），`attributeCount += 1`，`attributeStart` 重算，后续 chunk size 重算
- 属性命名空间必须是 `http://schemas.android.com/apk/res/android`
- 写回后**必须**做自检；否则失败时系统只会返回 `INSTALL_PARSE_FAILED_MANIFEST_MALFORMED`，无法定位

### 3.3 dex 注入（F-107 ~ F-108）

| 编号 | 优先级 | 需求 |
|---|---|---|
| F-107 | P0 | 生成 Bootstrap dex（分支见下） |
| F-108 | P0 | 把预编译的载荷 dex（UI + 扫描桥 + 生命周期回调）以 `classesN.dex` 写入，编号避让已有 dex |

**支持策略（第二轮评审补充）**

| 目标形态 | 处置 |
|---|---|
| `<application>` 无 `android:name`（默认 Application） | ✅ 可直接注入（静态 Bootstrap，插入属性） |
| 有 `android:name`（自定义 Application） | ⛔ **当前阻断**（退出码 3）——静态 Bootstrap 会把原 Application 顶掉；等「动态 Bootstrap（extends 目标类）」 |
| 有属性但读不出值 | ⛔ 阻断（退出码 4）——不能判断原 Application 是谁 |
| Application 类为 final / 混淆不可解析 | ⛔ 后续用支持判定表逐项阻断（06-A08） |

> 已知反例：`Hermit 27.2.0`（`com.chimbori.hermitcrab.HermitApplication`）→ 必须被拒绝，不得静默替换。
> 正向夹具：`tools/m0/fixtures/hello.apk`（无 `android:name`，无 native 库，有可启动 Activity）。

**Bootstrap 分支**

| 场景 | 做法 | 需要现场生成？ |
|---|---|---|
| 目标有 `android:name` | 生成 1 个类：`extends <原Application>`，在 `attachBaseContext` 中 `System.loadLibrary("util")` 后调 `super` | **是**（superclass 动态），用 dexlib2 现场生成，体量极小 |
| 目标无 `android:name` | 使用预编译静态 Bootstrap（`extends android.app.Application`） | 否，直接用预编译产物 |

**产物数量契约**

| 模式 | 新增 dex | 说明 |
|---|---|---|
| 静态（目标无 `android:name`） | 1 个：`classesN.dex`（预编译 payload，含静态 Bootstrap） | 直接搬运 |
| 动态（目标有 `android:name`） | 2 个：`classesN.dex`（预编译 payload，不含 Bootstrap） + `classesN+1.dex`（现场生成，仅含 `com.ce2apk.Boot`） | 生成 dex 只有 1 个类 |

**约束**
- Bootstrap 必须覆盖 CallSuper 语义，不得改变原 Application 的初始化行为
- dex 编号从 `classes2.dex` 起顺延，已存在则跳过
- 载荷 dex 在 PC 端预编译好，随 Patcher 的 assets 分发

### 3.4 原生库注入（F-109）

| 编号 | 优先级 | 需求 |
|---|---|---|
| F-109 | P0 | 按目标 `lib/` 下存在的 ABI 目录，写入对应平台预编译的 `libutil.so`（构建产物名 `libscan-<abi>.so`） |

**约束**
- 只写目标已有的 ABI 目录，不得新增 ABI 目录（否则 `INSTALL_FAILED_NO_MATCHING_ABIS`）
- `.so` 条目必须是 STORED 且按页大小对齐（4KB 页设备 4K 对齐；Android 15 的 16KB 页设备需 16K 对齐，且 ELF LOAD 段本身也要 16KB 对齐 —— 见 `05` §9）
- 名称用中性名字（如 `libutil.so`），避免成为显眼的注入特征

### 3.5 ZIP 重写与对齐（F-110 ~ F-111）

| 编号 | 优先级 | 需求 |
|---|---|---|
| F-110 | P0 | 外科手术式重写：只替换被修改的条目（`AndroidManifest.xml`、被改的 dex），其余条目**原样保留压缩方式与数据** |
| F-111 | P0 | 对齐：STORED 条目 4 字节对齐；`.so` 4K 页对齐（`zipalign -p 4` 等价逻辑） |

**约束**
- 禁止用 `ZipOutputStream` 整体重压（会把原本 STORED 的 `resources.arsc` / `.so` 压成 Deflate，导致安装失败或 dlopen 加载失败）
- 重写后必须按原顺序排列条目，`resources.arsc` 与 `.so` 优先 STORED

### 3.6 签名（F-112 ~ F-113）

| 编号 | 优先级 | 需求 |
|---|---|---|
| F-112 | P0 | APK Signature Scheme v1 + v2 + v3；keystore 持久化在 Patcher 自身目录；同一包多次补丁使用同一把 key（保证可覆盖升级） |
| F-113 | P1 | 检测原包签名者：仅当证书 Subject 为 `CN=Android Debug, O=Android, C=US` **且证书 DER 字节与 AOSP 标准 debug 证书完全一致**时，才提示可用同一 debug keystore 重签（只比 Subject 不足以证明签名身份相同） |

**约束**
- 签名前必须清掉原 `META-INF/*.RSA|*.DSA|*.EC|*.SF|*.MF`
- Android 11+（targetSdk ≥ 30）要求 v2 及以上签名；仅 v1 会安装失败。targetSdk < 30 的应用仍可仅 v1 安装，但我们一律签 v1+v2+v3
- 使用 `apksig`（纯 Java，ART 上可运行）；签名后必须 `verify`

### 3.7 安装与启动（F-115 ~ F-116）

| 编号 | 优先级 | 需求 |
|---|---|---|
| F-115 | P0 | 通过 Shizuku 执行：`pm uninstall <pkg>` → `pm install -r <apk>` → `monkey -p <pkg> -c android.intent.category.LAUNCHER 1` → `logcat -d -t 500` |
| F-116 | P0 | 错误码映射为可读提示（见下表） |

**错误码映射表**

| 返回码 | 用户提示 | 建议动作 |
|---|---|---|
| `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | 原包还在且签名不同 | 先卸载原版（会清数据） |
| `INSTALL_FAILED_UID_CHANGED` | 应用使用了 `sharedUserId` | 无解，放弃该包 |
| `INSTALL_PARSE_FAILED_MANIFEST_MALFORMED` | manifest 写坏了 | 回到 AXML 自检 |
| `INSTALL_FAILED_NO_MATCHING_ABIS` | `.so` ABI 不匹配 | 检查 ABI 覆盖 |
| `INSTALL_FAILED_INSUFFICIENT_STORAGE` | 存储不足 | 清理后重试 |

**Shizuku 约束**
- 启动前探测服务是否存活（Android 11+ 重启后需重新激活无线调试）
- 服务不可用时降级为「手动安装」提示路径

### 3.8 自检流水线（F-801 ~ F-804）

| 编号 | 优先级 | 需求 |
|---|---|---|
| F-801 | P0 | 四级自检：静态 → 安装 → 启动 → 功能 |
| F-802 | P0 | 启动自检：拉起后 5 秒内拉取 logcat，按统一前缀标记与 `FATAL EXCEPTION` 判定 |
| F-803 | P0 | 堆栈指纹解析（见下表） |
| F-804 | P0 | 功能自检：自动定位一块可扫描区域并报告基址与大小 |

**F-803 堆栈指纹表**

| logcat 中出现 | 归因 | 处置建议 |
|---|---|---|
| `ClassNotFoundException: <我们的Bootstrap>` | dex 未进入类路径 / 编号冲突 | 检查 F-108 |
| `NoClassDefFoundError: <原Application>` | 动态 Bootstrap 的 superclass 名不对 | 检查相对名补全（F-104） |
| `UnsatisfiedLinkError` | `.so` 加载失败（ABI / 对齐 / 压缩方式） | 检查 F-109 / F-111 |
| 应用自定义异常 + 进程退出 | 签名 / 完整性校验命中 | 走 F-9xx |
| `FATAL EXCEPTION` 于 `android.app.ActivityThread` | manifest 结构问题 | 回滚并检查 AXML |

### 3.9 反校验（F-901 ~ F-904，P2）

| 编号 | 优先级 | 需求 |
|---|---|---|
| F-901 | P2 | 指纹扫描：在 dex / native 字符串中检索签名校验、APK 自哈希、调试器/模拟器检测、`TracerPid` 等特征 |
| F-902 | P2 | 判定点定位：从 API 调用点向上回溯，定位返回 boolean 的判定方法 |
| F-903 | P2 | 补丁写入：判定方法替换为常量返回 |
| F-904 | P2 | 交互约束：命中校验的应用必须由用户确认后才 patch，禁止静默覆盖 |

**指纹 API 清单（dex）**

```
Landroid/content/pm/PackageManager;->getPackageInfo
Landroid/content/pm/PackageInfo;->signatures
Landroid/content/pm/PackageInfo;->signingInfo
Landroid/content/pm/Signature;->toByteArray
Landroid/content/pm/Signature;->hashCode
Ljava/security/MessageDigest;->getInstance
Landroid/content/pm/ApplicationInfo;->sourceDir
Ljava/util/zip/CRC32;
Landroid/os/Debug;->isDebuggerConnected
Landroid/os/Build;->FINGERPRINT / MODEL
```

---

## 4. 数据结构

```jsonc
// PatchPlan
{
  "package": "org.ppsspp.ppsspp",
  "abis": ["arm64-v8a", "armeabi-v7a"],
  "dexCount": 3,
  "bootstrapMode": "dynamic",        // "static" | "dynamic"
  "bootstrapClass": "com.ce2apk.Boot",
  "injectedDex": ["classes4.dex"],
  "injectedLibs": ["lib/arm64-v8a/libutil.so", "lib/armeabi-v7a/libutil.so"],
  "align": { "so": 4096, "stored": 4 },
  "extractNativeLibs": false,
  "signerSha256": "…",
  "debugSigned": false
}

// CheckReport
{
  "stage": "static|install|launch|function",
  "passed": true,
  "errors": [
    { "code": "AXML_APP_NAME_MISMATCH", "detail": "…", "hint": "…" }
  ]
}
```

---

## 5. 模块分解与依赖

| 模块 | 依赖 | 优先级 |
|---|---|---|
| M-P1 AXML 解析/编辑 | — | P0 |
| M-P2 ZIP 读写与对齐 | — | P0 |
| M-P3 体检器 | M-P1, M-P2 | P0 |
| M-P4 dex 注入 | dexlib2 | P0 |
| M-P5 原生库注入 | M-P2 | P0 |
| M-P6 签名器 | apksig | P0 |
| M-P7 Shizuku 包装 | Shizuku SDK | P0 |
| M-P8 自检流水线 | M-P3..M-P7 | P0 |
| M-P9 反校验 | M-P4 | P2 |

---

## 6. 验收标准

1. 给定 PPSSPP 单体 APK，能在手机端完成全流程并安装成功，耗时 ≤ 60 秒（不含下载）。
2. 产物静态自检全部通过：manifest 可重解析、签名 verify 通过、dex 类可解析、ABI 覆盖、`.so` 为 STORED 且对齐。
3. 安装后目标应用能正常启动，logcat 出现统一前缀的加载标记。
4. 任一失败路径都能给出可读原因 + 建议动作；临时构建文件默认清理，诊断资料需用户主动保存。
5. 加固包 / split 包在体检阶段被明确阻断，不进入注入流程。
6. 回滚可用：可恢复未打补丁的原始 APK。
