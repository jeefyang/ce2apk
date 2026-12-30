# CE2APK 产品需求文档（总览）

- **版本**：v0.3（已按 `06-评审记录.md` 修订）
- **文档状态**：评审后草案
- **平台**：Patcher 需 Android 11+（API 30+）；载荷随目标应用运行，最低 API 21；目标 APK 的 `minSdk` 不作为阻断条件
- **ABI**：arm64-v8a 必做；armeabi-v7a 条件支持

---

## 1. 背景

在无 root 的 Android 设备上，跨进程读写内存不可行：

- `process_vm_readv` / `ptrace` 需要 tracer 与目标同 uid 且目标 dumpable，或具备 `CAP_SYS_PTRACE`；
  生产版（user build）设备的 SELinux 策略不允许 `untrusted_app` 域持有该能力，`shell`（Shizuku）同样不行。
- `/proc/<pid>/mem` 走同一条 `ptrace_may_access` 检查。

唯一可行路线：**把工具代码注入目标 APK，使其运行在目标进程的同一地址空间内**，从而直接读写该进程内存。
同进程模型允许载荷访问宿主地址空间内**符合映射访问条件**的内存（主要是 `rw-` 段），无需任何额外权限；但未映射页、只读页、guard page、已释放的映射都会让读写失败，所有读写必须按「可失败」处理。

---

## 2. 核心技术路线

```
目标 APK
  ├─ 解包（ZIP 级，不动 resources.arsc）
  ├─ 改 <application android:name> → 我们的 Bootstrap 类
  ├─ 追加 classesN.dex（预编译payload：UI + 扫描桥）
  ├─ 追加 lib/<abi>/libutil.so（扫描引擎 native；构建产物名 libscan-<abi>.so）
  ├─ 重写 ZIP（其余条目原样保留压缩方式与数据）
  ├─ zipalign（STORED 4 字节 / .so 按页大小对齐）
  └─ apksigner（v1+v2+v3，持久 keystore）
        ↓
安装 → Bootstrap 在 attachBaseContext 加载 so
     → registerActivityLifecycleCallbacks
     → 在目标 Activity 的 DecorView 挂载悬浮面板
     → 面板直接读写本进程内存
```

---

## 3. 核心目标

给出一个 APK，解包、注入内存扫描与修改能力、重打包，安装后可在游戏画面上呼出扫描面板，
完成「**搜值 → 收敛 → 定位 → 改值 → 判定 → 冻结**」的完整闭环。

**产品气质**：贴近 CE / 金山游侠的**状态模型与工作流**，而不是像素级复刻界面。
默认是「一手一次性修改（改完可还原）」，而不是「一份常驻金手指清单」。

---

## 4. 名词定义

| 术语 | 含义 |
|---|---|
| 目标 APK | 被打补丁的模拟器或单机游戏安装包 |
| 载荷（payload） | 注入进目标 APK 的全部代码：`.dex` + `.so` |
| Bootstrap | `android:name` 指向的 Application 子类，负责加载 `.so` 并注册生命周期回调 |
| region（区域） | `/proc/self/maps` 中一段连续可读写的地址区间 |
| 候选集 | 一次搜索产生、后续可继续过滤的地址集合 |
| 稠密 / 稀疏模式 | 候选集的两种表示：区域镜像+位图 / (地址,值) 数组 |
| 探针 | 向地址写入哨兵值后高速采样，判定其被改写行为的机制 |
| 锚点 | 规则中用于重新定位基址的手段 |
| 数值类型 | 决定读几个字节、怎么解释：i8/i16/i32/i64/f32/f64 |
| 输入进制 | 决定输入框里的字怎么解析：十进制 / 十六进制（`0x`）。**与类型正交** |
| Bytes 类型 | 原始字节序列（十六进制 + `??` 通配）。它不是「数值的十六进制输入」，是另一种类型 |

---

## 5. 用户场景

### S1 模拟器改数值（主场景）
在 GBA / PSP 模拟器中游戏，看到金币 100，面板搜 100；花掉 10 块，再搜 90，收敛到唯一地址；改成 9999，游戏内生效。

### S2 商店换商品
商店商品库存为 3 → 搜 3 → 买一件 → 搜 2 → 收敛到库存地址；
打开 Hex 邻居视图，识别出同结构中偏移 −2 的 itemId 字段；
改成本商店另一件商品的 ID，商店显示随之改变。
（退出商店重进则恢复，视为一次性修改。）

### S3 未知值定位
不知道某个数值是多少，只知道它会随操作变化。
用「未知初始值」建基线，操作若干次后用「变化 / 变大 / 变小」过滤收敛。

### S4 手改的「微调」纪律
只把 4980 改成 5000，买完正好归零，不做「无限金钱」类常驻锁定。
工具需支持一次写入 + 一键还原原值。

### S5 自检与诊断
打完补丁后自动跑四级自检，失败时给出可读原因与修复建议。

---

## 6. 功能区划

| 编号 | 模块 | 详见 |
|---|---|---|
| F-1xx | 打包与注入（Patcher） | `02-Patcher-注入打包器.md` |
| F-2xx | 注入与启动链（Bootstrap / Host） | `03-Payload-载荷.md` |
| F-3xx | 扫描引擎 | `03-Payload-载荷.md` |
| F-4xx | 内存视图（Hex View） | `03-Payload-载荷.md` |
| F-5xx | 探针 | `03-Payload-载荷.md` |
| F-6xx | 冻结与暂停 | `03-Payload-载荷.md` |
| F-7xx | UI 与交互 | `03-Payload-载荷.md` |
| F-8xx | 自检流水线 | `02-Patcher-注入打包器.md` |
| F-9xx | 反校验（完整性对抗） | `02-Patcher-注入打包器.md` |
| F-10xx | 后期扩展（规则 / IL2CPP / CWCheat / Hook） | `03-Payload-载荷.md` |

优先级：**P0** 第一版必须有；**P1** 第二版；**P2** 后期或可选。

---

## 7. 非功能需求

| 类别 | 要求 |
|---|---|
| 兼容 | Patcher: API 30+；载荷: API 21+；arm64-v8a 必需；4KB / 16KB 页大小均需支持 |
| 内存 | 快照与候选集全部走 native 内存，不占 Java 堆；峰值受 `MemAvailable` 保护 |
| 性能 | 32MB 区域精确搜索 ≤ 200ms；400MB 全进程未知扫描 ≤ 5s；UI 交互延迟 < 100ms |
| 稳定 | 任何失败路径不得导致目标应用崩溃；写入类操作必须可回滚 |
| 数据安全 | 探测与写入前保存原值；界面提供「恢复全部」 |
| 体积 | 载荷（静态 dex + 多 ABI so）≤ 8MB |
| 可诊断 | 所有模块使用统一 logcat 前缀；自检结果可导出 |

---

## 8. 关键技术约束（设计决定）

1. **不引入 aapt2**。全流程不修改 `resources.arsc`、不新增资源文件 → UI 必须完全代码构建。
   这是整条链路能在手机上跑通的前提（aapt2 是唯一必须编译的原生二进制）。
2. **不碰 `<activity>`**。注入点仅靠 `<application android:name>` 一条属性，避免多次 AXML 结构性修改。
3. **同进程模型**。不做跨进程、不做 ptrace、不引入 Frida 类框架。
4. **快照文件映射**。全进程未知扫描的基线放在 cache 目录的稀疏文件里，由内核管理换页。
5. **不依赖 SIGSTOP 做选择性暂停**：Linux 的 stop 信号是线程组级语义，`tgkill` 定向发送也会停掉整个线程组（含扫描线程与 UI 线程）。扫描改为「短窗口 + 双读校验」，暂停能力挂起（见 `06-评审记录.md` B01）。
6. **`SIGSEGV` 处理必须链到 ART 既有 handler**，禁止直接覆盖（ART 使用 SIGSEGV 做隐式空指针检查与 GC 读屏障）。
7. **SurfaceView 遮挡**：以 overlay window 为回退路径；不使用 Activity 承载面板。
8. **dlopen 限制**：Android 10+ 禁止从可写目录 dlopen，`.so` 只能走 APK 的 `lib/` 目录。
9. **ZIP 外科手术**：除被替换/新增条目外，其余条目保留原始压缩方式与数据，禁止整体重压。

---

## 9. 数据模型（概念）

```
Region      { base, end, perms, offset, name }
CandidateDense  { region_ref, mirror[], bitset[], type, align }
CandidateSparse { addresses[], values[], type }
AddressEntry    { description, address, type, frozen, last_value, original_value }
ProbeResult     { address, verdict, period_us, restored_value, samples[] }
PatchPlan       { package, abi[], dex_count, bootstrap_mode, injected_classes[], checksum }
CheckReport     { manifest_ok, sig_ok, dex_ok, abi_ok, errors[] }
Rule (P2)       { name, anchor{kind, signature}, offset, type, operations[], verified }
```

---

## 10. 风险与未决问题

| 风险 | 影响 | 应对 |
|---|---|---|
| 目标 Application 类被 `appComponentFactory` 替换 | 注入失败 | 增加该属性作为第二注入点 |
| SurfaceView `setZOrderOnTop` 遮挡面板 | 面板不可见 | 切换 overlay window 路径 |
| Android 12+ `setHideOverlayWindows` 屏蔽悬浮窗 | 同上 | 同上 + 前置检测 |
| 全进程未知扫描触发 LMK 杀进程 | 目标应用被 kill | 文件映射 + `MemAvailable` 预算检查 + 提示 |
| 探针写入影响游戏状态 | 状态错乱 | 哨兵小幅化 + 强制还原 + 超时兜底 |
| 加固 / 联网反作弊 | 无法使用 | 明确排除，体检阶段阻断 |
| 拆分包 | 无法安装 | P2 处理，第一版仅支持单体 APK |
| 浮点误差导致误判 | 搜索噪声 | 容差比较 + 类型提示 |

### 待拍板项
1. 「未知初始值」默认范围：全进程 vs 已定位区域（当前：允许全进程，提示可缩小）。
2. 冻结默认关闭还是逐条勾选（当前：逐条勾选，默认关闭）。
3. 撤销扫描层数：**已定为一层**（多层留待后续）。
4. 是否第一版就支持 `armeabi-v7a`。

---

## 11. 验收标准（摘要）

- **PPSSPP**：搜金币 → 收敛 → 改值 → 游戏内生效，全流程无崩溃。
- **GBA 模拟器**：定位 EWRAM 区域后，单次搜索 ≤ 200ms。
- **全进程未知初始扫描**：400MB 进程完成且不掉线，峰值内存 ≤ 可用内存的 50%。
- **探针**：能区分「稳定 / 每帧重写 / clamp / 事件驱动」，2 秒内出结论。
- **打包器**：从选中 APK 到安装成功 ≤ 60 秒；失败时给出可读原因。
- **兜底**：工具自身的参数错误、读失败、取消、资源不足不得导致目标应用崩溃；用户主动改写宿主业务数据产生的副作用如实提示，不承诺撤销。
