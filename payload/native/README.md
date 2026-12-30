# payload/native —— libutil.so（构建产物 `libscan-<abi>.so`）

| 文件 | 作用 |
|---|---|
| `util.c` | `JNI_OnLoad` → logcat `[boot] so_loaded`（M0b 验收点）+ `com.ce2apk.core.Native.ping` |
| `maps.h` / `maps.c` | `/proc/self/maps` 解析（rw-p / rw-s 筛选，heap-like 判定）—— M1 的 F-301 |
| `test_maps.c` | 主机自测（13 条） |
| `build.sh` | NDK r27c 编译 `out/libscan-<abi>.so`（armeabi-v7a / arm64-v8a / x86_64） |

```bash
bash payload/native/build.sh            # 三个 ABI
bash payload/native/build.sh x86_64     # 只编一个
```

主机自测（本机没有 Windows 版 gcc，用 WSL 的 gcc 13）：

```bash
wsl -e bash -lc "cd /mnt/d/my/ce2apk/payload/native && gcc -O2 -Wall -Wextra -o out/test_maps test_maps.c maps.c && ./out/test_maps"
# maps 自测：13 通过 / 0 失败
```

## M0b 实测（模拟器 Android 11 x86_64）

```
12-29 10:46:24.730 6558 6558 I CE2APK : [boot] attach_enter
12-29 10:46:24.730 6558 6558 I CE2APK : [boot] so_loaded      ← JNI_OnLoad 打的（native）
12-29 10:46:24.730 6558 6558 I CE2APK : [boot] so_requested
12-29 10:46:24.730 6558 6558 I CE2APK : [boot] attach_return
12-29 10:46:24.730 6558 6558 I CE2APK : [boot] application_created
```

踩过的坑：
- `__android_log_print` 必须 `-llog` 链接，否则 `dlopen failed: cannot locate symbol __android_log_print`
- `zipalign -P 16` 不能和 `-p` 一起用（`-P` 是 16KB 页对齐，`-p` 是 4KB）

## M1 单进程扫描

`jni_scan.c` 直接调用 `scan_session.c`；扫描状态与会话表由 `scan_session.c` 内部锁保护（见下文 P1-3 / P1-4）。类型和模式编号见 Native.java。

- `scanFirst(type, align, mode, v1, v2)` 按 maps 顺序遍历 rw-p / rw-s，排除可执行区。每个区域按相对起点对齐，256 KiB 分批，用 process_vm_readv 复制到本批独立快照（Ce2Mem 视图指向快照）再调用 ce2_engine_first。支持 EXACT、GT、LT、BETWEEN、UNKNOWN。
- `scanNext(mode, v1)` 按最新映射将绝对地址重新分组，用 ce2_engine_next 比较上次位模式。支持 EXACT、CHANGED、SAME、UP、DOWN、INC_BY、DEC_BY。两种扫描成功返回新数量，分配失败或超过 8388608 条（单表 128 MiB）返回 -1，保留旧表。新旧表和引擎临时分配会同时占内存。
- `resultCount()` 返回数量，`resultAddrs(from, count)` 返回截到表尾的绝对地址，负参数返回空数组。`clear()` 释放会话。
- `readRaw(addr, type)` 返回原始位模式，非法地址或类型返回 0。`write(addr, type, value)` 先用 ce2_engine_write 在临时视图编码，检查完整范围后写入，回读一致返回 1，否则返回 0。写入不更新上次扫描的快照。

扫描与读取通过 process_vm_readv 分批复到独立快照，写入通过 process_vm_writev 后分块回读确认；maps 仍作为权限/可写规则的前置检查。若 process_vm_readv/writev 返回 EPERM/ENOSYS（例如 seccomp 禁用），仅禁用对应方向并记录日志。ART 移动对象、取消映射、改变权限或截断共享文件都可能导致漏扫、地址失效、误写或 native 信号崩溃，Java try/catch 只能捕获 Java 异常。同步扫描会占用调用线程。

### Android 11 x86_64 实测

在仓库根目录用 Git Bash 执行，fixtures 和 out 在 tools/m0 下。

```bash
bash payload/native/build.sh
bash tools/m0/build.sh
bash tools/m0/run.sh tools/m0/fixtures/hello.apk tools/m0/out/hello-so.apk payload/native/out/libscan-x86_64.so
bash tools/m0/verify.sh tools/m0/out/hello-so.apk com.ce2apk.hello
```

```
12-29 11:06:16.562  8064  8064 I CE2APK  : [boot] jni_ping=1 scannable=506 selftest=2
12-29 11:06:16.910  8064  8064 I CE2APK  : [boot] m1_hits=3 m1_after=0 m1_read=124076833 array=124076833
PASS: 进程存活 + 所需 boot 日志都在
```

初测 6161 → 4104。临时按区域打印命中，发现 [anon:dalvik-large object space allocation] 中有 1 条，Scudo 堆中有大量扫描缓存副本，栈也有瞬时同值。候选表改为异或保存位模式并在释放前清零引擎输出后，最终实测 3 → 0。扫描覆盖活动栈，复扫时临时值会消失，数量差不固定。冒烟只写相邻两个标记均匹配的命中，JNI 和 Java 数组均读到 124076833（0x7654321）。

三 ABI 编译通过。Hermit 27.2.0 的 Application 为 final，run.sh 退出 3。hello 不带 so 打包成功。

## M2 冻结、字节读写和失效候选

- `jni_scan.c` 用独立 mutex 保护按地址去重的冻结表。freeze 先编码再调用 scan_write_cached 校验、写入并回读，成功才新增或替换。pthread（保存 pthread_t，JNI_OnUnload 时 join）在空表时等待条件变量，每轮获取 maps 快照，命中条目直接写回保存的位模式，失败时累计该条内部计数并继续，轮末休眠 10 ms。条目多时周期会延长。unfreeze 和 unfreezeAll 等待当前轮结束，解除后保留最后的值。clear 只清扫描候选。
- `scan_session.c` 每次打开 /proc/self/maps，检查指针宽度及整段连续权限。readBytes 和 writeBytes 只接受 1 到 1048576 字节。读取要求可读，失败返回 null。写入沿用 M1 的可读、可写、非执行限制，通过 process_vm_writev 写入后分块回读，一致返回 1，否则返回 0，不回滚；读取使用 process_vm_readv。
- resultAddrs 保留扫描时的地址及分页顺序。readRaw 保留失败返回 0 的约定，现也能读取只读映射。UI 先查 isMapped(addr)，为 false 时标记失效，跳过数值显示。它只检查首字节，需要完整宽度时用 readBytes(addr, size)，null 表示不可读。
- maps 是瞬时信息，不能识别同址复用或固定 ART 对象。检查后并发取消映射、改权限或截断文件仍可能引发 native 信号，地址复用可能误写。Java try/catch 只能捕获 Java 异常。启动冒烟同步扫描并等待 100 ms。

### Android 11 x86_64 模拟器实测

沿用上节四条构建、打包和验证命令。三个 ABI 编译通过。m2_mapped 按地址 1 和数组元素的顺序记录，m2_bytes 是元素前四字节。冒烟用 Native.write 覆盖为 123，未单独测试 writeBytes 和 unfreezeAll。

```text
12-29 13:45:33.966  9590  9590 I CE2APK  : [boot] m1_hits=3 m1_after=0 m1_read=124076833 array=124076833
12-29 13:45:34.303  9590  9590 I CE2APK  : [boot] m2_freeze=1 m2_restored=777 m2_unfrozen=true m2_bytes=32325043 m2_mapped=false/true array=777
12-29 13:45:34.348  9590  9590 I CE2APK  : [overlay] mounted mode=DECOR_VIEW
PASS: 进程存活 + 所需 boot 日志都在
```

Hermit 27.2.0 的 final Application 触发拒绝，退出码 3。hello 不带 so 打包及自检通过，退出码 0。

## M3 单地址探针

probeStart 检查类型、正时长和整段可写映射，启动后台 pthread（保存 pthread_t，JNI_OnUnload 时 join）。只允许一个任务，取消是异步的。probeRunning 变为 false 时结果已发布。probeResult 返回最近一次已完成的结果，首次完成前返回 null。

- 整数按有符号宽度加一，接近上限时减一。浮点按自身精度加一，若舍入后未变化则乘 0.99，拒绝非有限原值及非有限或极值哨兵。orig 和 sentinel 对整数给有符号值，对浮点给原始位模式（F32 零扩展）。写入与恢复共用冻结的 scan_write_bytes 校验，避免 I64 经 double 丢精度。
- 工作线程先复查 maps。写入后按单调时钟计时，每次休眠 1 ms，通过 process_vm_readv 自读，内核逐次检查可读范围。循环只累计变化点统计，不分配堆内存。系统限制自读、读失败、哨兵未确认、取消过早或不足 10 个样本时判 INSUFFICIENT。恢复改为条件回滚（P1-2）：当前值仍是哨兵时写回原值（restore=ok/fail）；当前值已是原值（宿主自己写回）时不写；当前值是其它值时不写回，判 REFILL_OTHER 且 restore=conflict。未尝试写入时 restore=skipped 表示无需恢复。
- 无变化判 STABLE。出现第三种值优先判 REFILL_OTHER。至少两个变化点且相邻间隔最大与最小差不超过 6 ms 时判 REFILL_PERIODIC，平均间隔四舍五入为毫秒，14–20 记 17，30–36 记 33，其余保留实测值。剩余情况首次变化小于 20 ms 判 REFILL_PER_FRAME，否则判 REFILL_OTHER。
- 只写一次哨兵，一次恢复后持续不变无法推算周期。两个变化点仅提供一个间隔，周期判断属于估计。调度延迟会漏掉短变化。映射与对象生命周期风险同 M2，恢复不再无条件覆盖宿主新值（见 P1-2 条件回滚）。启动冒烟在 onCreate 同步扫描并等待，正常探针调用异步。实机路径仅在模拟器覆盖稳定值和立即取消。

### Android 11 x86_64 模拟器实测

沿用 M1 四条命令，三 ABI 构建成功。hello 数组无人改写，结束后 Java 读到原值。

~~~text
12-29 14:11:14.265 10797 10797 I CE2APK  : [boot] m3_verdict=STABLE m3_result=verdict=STABLE;periodMs=0;changes=0;samples=145;orig=56070726;sentinel=56070727;elapsedMs=302;restore=ok array=56070726
12-29 14:11:14.271 10797 10797 I CE2APK  : [boot] m3_cancel=1 m3_running=true/false array=56070726
PASS: 进程存活 + 所需 boot 日志都在
~~~

Hermit 27.2.0 退出 3，hello 不带 so 打包退出 0。payload/java/test.sh 中 ValueFormat 480、HexCodec 139、ProbeResult 107 项全部通过。

## M4/M5 字节搜索、单层撤销、进度和取消

- scanFirstBytes 要求等长的 pat、mask（1–4096 字节），拒绝全通配。mask 非零表示逐字节相等。每个可扫映射内步长 1，批次尾部多读模式长度减一的字节，不跨映射拼接。后续数值 scanNext 按命中首字节 I8 比较。进程内的模式自身也可能命中，冒烟用前后标记及 I64 回读确认目标。
- 成功后把旧候选表（含类型、地址和原始值）移交给撤销槽。空表不入槽，撤销一次后槽清空。两张常驻表的分配容量合计超过 8,388,608 条时舍弃撤销，扫描中的临时结果另计。新结果单表超限或分配失败返回 -1，不截断。
- scanProgress 按两遍 maps 的总字节数和已遍历字节数估算，映射变化和提前结束可能使进度跳变。scanCancel 在 state_lock 下按 generation 请求取消，返回 1 后扫描线程在批次边界退出并返回 -1，原候选及撤销槽不变。取消已接受或空闲时进度为 -1；扫描进行中 resultCount / clear / scanUndo 不阻塞（见 P1-3）。

### Android 11 x86_64 模拟器实测

从仓库根目录用 Git Bash 执行，fixtures 和 out 位于 tools/m0。

~~~sh
bash payload/native/build.sh && bash tools/m0/build.sh &&
cd tools/m0 &&
bash run.sh fixtures/hello.apk out/hello-so.apk ../../payload/native/out/libscan-x86_64.so &&
bash verify.sh out/hello-so.apk com.ce2apk.hello
~~~

~~~text
OK  /d/my/ce2apk/payload/native/out/libscan-armeabi-v7a.so  38968 bytes  ELF 32-bit LSB shared object, ARM
OK  /d/my/ce2apk/payload/native/out/libscan-arm64-v8a.so  39416 bytes  ELF 64-bit LSB shared object, ARM aarch64
OK  /d/my/ce2apk/payload/native/out/libscan-x86_64.so  35744 bytes  ELF 64-bit LSB shared object, x86-64
== device: sdk_gphone_x86_64  sdk=30  page=4096
12-29 14:23:56.384 11706 11706 I CE2APK  : [boot] m4_bytes=3 m4_undo=1 m4_progress=1 m4_cancel=1 verified=true counts=4/4/4 result=-1 idle=-1 array=1144201745
PASS: 进程存活 + 所需 boot 日志都在
~~~

Hermit 27.2.0 退出 3。hello 无 so 打包成功，verify.sh 加 --no-so 通过，已有 M1–M3 调用仍会记录缺库错误。payload/java/test.sh 通过 480 + 139 + 107 = 726 项。

## M7 模拟器实测（2026-12-29）

hello.apk，sdk_gphone_x86_64，API 30，4 KiB 页，NDK -O2，单次启动。按上面的 hello 带 so 流程构建和 verify，启动后可用 `adb logcat -d -s CE2APK:I` 查看。

```text
[boot] m7_writebytes=ok
[boot] m7_unfreeze_all=ok
[boot] m7_probe_periodic=REFILL_PER_FRAME period=0 changes=1 samples=239
[boot] m7_bench next32mb_ms=424.00260000117123 first_all_ms=363.0041 hits=3
```

- **32 MiB 二次过滤 424.00 ms，未达 ≤20 ms。** bench.c 在独立 Ce2Mem 上按 4 字节对齐做 i32 UNKNOWN，8,388,608 个候选全部进入 SAME 且全部保留。只计 ce2_engine_next，包括构建新结果和释放旧结果，不含初始化、首扫、JNI 或会话层开销。两组偏移与原值数组加输入约 288 MiB，另有分配器开销，低内存设备有压力。
- **全进程首扫 363.00 ms，命中 3 个。** first_all_ms 和 hits 复用 M1 的 Native.scanFirst（进程可扫描区，i32，步长 4，EXACT 0x1234567），避免后台覆盖 UI 扫描会话。本次未测固定 400 MB UNKNOWN，无法判断 ≤5 s 目标。
- M7 线程延迟 1 s，在独立 native 静态地址写入 DE AD BE EF、读回并恢复原字节。冻结两处后检查计数 2 → 0，改写并等 100 ms 确认两处均不再回写。若已有其他冻结项，冒烟避免清空它们。
- 探针采样 500 ms，后台约每 17 ms 写回原值。哨兵只写一次，首次回填在 20 ms 内，此后同值回写没有可见变化，所以判为 REFILL_PER_FRAME。只有一次变化，无法估算间隔，period=0；本次未覆盖多次变化的 REFILL_PERIODIC 分支。

## M7 二次过滤复测（2026-12-29）

API 30 x86_64 模拟器，NDK r27c -O2，独立可执行文件。32 MiB i32 缓冲区按 4 字节对齐，均匀布置目标值 12345。每轮重新首扫，前四组用 EXACT 缩小候选，末组用 UNKNOWN。仅计紧接着的 ce2_engine_next(SAME)，所有候选均保留，校验两次命中数。每组预热 1 轮，再测 5 轮。时间不含首扫、JNI、进程映射和会话管理。

| 首扫命中数 | 中位数（ms） | 最小–最大（ms） |
| ---: | ---: | ---: |
| 10,000 | 0.189 | 0.167–0.272 |
| 32,768 | 0.572 | 0.469–0.741 |
| 100,000 | 2.391 | 1.788–2.602 |
| 1,000,000 | 11.158 | 9.043–11.517 |
| 8,388,608 | 84.630 | 84.308–91.626 |

首扫每 1 KiB 命中一次时，32,768 个候选的二次过滤约 0.57 ms。实测至百万候选均在 20 ms 内，全量仍超标。上次应用启动时单次测得 424.00 ms，本次独立进程、预热和采样方式均不同，不能把差值解释为优化收益。共享内循环位于 core/c/ce2apk_core.c，本次未修改。全量路径需要遍历候选并构建新数组，尚未分离遍历、分配和复制成本；后续可评估稀疏化或位图。

在 payload/native 下复现（CC 指向 NDK 的 x86_64-linux-android24-clang.cmd）：

~~~bash
"$CC" -O2 -Wall -Wextra -Werror bench_next.c ../../core/c/ce2apk_core.c -I../../core/c -lm -o out/bench_next
adb push out/bench_next /data/local/tmp/bench_next
adb shell 'chmod 755 /data/local/tmp/bench_next && /data/local/tmp/bench_next'
~~~

## Native 审查修复（P0 / P1 / 部分 P2，2026-12-30）

### P0 内核通道（第二轮 P1-a / P1-c）

- 读要求完整传输，写返回实际字节数。EPERM / ENOSYS 按方向各记一次日志并禁用该方向的系统调用。M9 允许读取降级到受保护复制。验证型写入仍在已知读系统调用禁用时退出。
- 快照批读失败后按系统页重试，合并连续可读段，保持映射内的对齐与跨页匹配。尾部重叠不可读时仍处理前面的完整候选。跳过不可读页或丢失旧候选所在映射时，原生会话标记 `scan_incomplete() == 1`，复扫继承标记，日志输出 `[scan] incomplete results`。JNI 仍返回实际命中数。
- 残留风险：`process_vm_readv/writev` 只保证**调用瞬间**内核复核范围，不能阻止随后 / 并发的 `munmap`、`mprotect`、文件截断、ART 移动对象或同址复用；写成功后的回读也仍可能与宿主并发写竞争（结果要么按冲突失败，要么返回最后一次回读一致）。`process_vm_writev` 不是事务性的：短传输会返回失败，但已写入的前缀不会自动回滚。

### P1-1 写锁域与探针区间占位

- `scan_session.c` 新增全局 `write_lock`，保护普通 `write`、`writeBytes`、冻结写回、探针写哨兵/回滚的写入 + 回读全过程。
- 新增最多 8 个槽位的「正在探测区间」占位表：`probe_start` 登记 `[addr, addr+size)`，worker 结束（含取消/失败）在 `scan_probe_end` 清除。探针运行时：`freeze` / `write` / `writeBytes` / 冻结写回遇到区间重叠返回 0；探针自己的写用 `scan_probe_write`（只允许写自己已登记的区间）。

### P1-2 探针条件回滚（语义变更）

- 旧行为：探针结束后无条件写回 `orig`，可能覆盖宿主刚写入的新值。
- 新行为：结束时先读当前值：
  - 当前值 == 哨兵：写回 `orig`，成功 `restore=ok`，失败 `restore=fail` + `verdict=RESTORE_FAILED`；
  - 当前值 == `orig`（宿主自己写回了）：不写，`restore=ok`；
  - 其它值：**不写回**，`verdict=REFILL_OTHER`、`restore=conflict`（`ProbeResult.parse` 仍把非 `ok` 视为 `restoreOk=false`）；
  - 读取当前值失败：不写回，`restore=fail` + `verdict=RESTORE_FAILED`。
- 未尝试写入（取消过早 / 读原值失败 / 哨兵构造失败）时 `restore=skipped` 表示无需恢复。

### P1-3 扫描期间 UI 不阻塞

- 移除 `jni_scan.c` 的大粗锁，扫描只在 `scan_session.c` 的 `state_lock` 下短暂更新状态/进度/提交，绝不跨整次扫描持锁。
- 扫描进行中：`resultCount()` 立即返回**上一次已提交的旧候选数**（不等待）；`resultAddrs` 同样立即按当前已提交表拷贝；`clear()` **被忽略**（不等待、不破坏正在扫描的 `current`）；`scanUndo()` 返回 0；`scanCancel()` / `scanProgress()` 永远能立即进入。
- 一次只允许一个扫描：扫描忙碌时新的 `scanFirst/scanNext/scanFirstBytes` 返回 -1。

### P1-4 取消 + 扫描代号

- `state_lock` 下打包 `busy / generation / cancelled / progress`；每次扫描开始分配递增 `generation`。`scanCancel` 只取消当前 busy 的那一轮并返回 1；空闲或旧轮结束后返回 0。提交结果与取消判断在同一把锁下，取消后旧轮结果丢弃、旧 `current/undo` 保持不变；worker 收尾只清理自己 generation 的状态。

### P1-5 JNI_OnUnload 停后台线程

- 冻结线程和探针线程改为保存 `pthread_t`（不再 detach）。`JNI_OnUnload` 调 `freeze_shutdown()`（置停止、广播条件变量、join、释放条目）、`probe_shutdown()`（置停止/取消、join）、`scan_release()`（无扫描时释放会话表）。卸载后新的 `freeze` / `probeStart` 返回 0。
- 残留：`scan_release` 若卸载时恰有扫描线程在跑，只释放非忙状态下的表，扫描中的临时缓冲由该线程自己收尾（Android 正常生命周期下卸载前不应有在途 JNI 调用）。

### P1-6 / P1-7 maps 枚举与 JNI 异常

- `Native.scannableMaps()` 每次调用 `malloc` 自己的 `ce2apk_region` 数组，不再往共享 `static` 上填。
- maps 名字中的非可打印 ASCII（含非法 UTF-8 字节）转义成 `\xNN` 后再 `NewStringUTF`，避免 CheckJNI 崩溃；`FindClass` / `NewObjectArray` / `NewStringUTF` / `SetObjectArrayElement` 每步都检查 `ExceptionCheck`，失败清异常并清理本地引用返回 `NULL`。`readBytes` / `writeBytes` / `resultAddrs` / `probeResult` / `scanFirstBytes` 也补了分配失败与 `ExceptionCheck` 清理。

### P2

- `scan_session.c` 提交结果时只在旧 `current` 非空才替换 `undo`：空结果扫描不会冲掉有效撤销。
- `core/c/ce2apk_core.c`：整数首次扫描 `BETWEEN` 上界拒绝非有限/小数；整数复扫 `EXACT/INC_BY/DEC_BY` 拒绝非有限/小数（返回 -1 且保留候选）；浮点 `INC_BY/DEC_BY` 拒绝非有限参数及 F32 溢出。`core/c` 自测 63 通过 / 0 失败。
- 冻结线程每轮只调用一次 `ce2apk_read_maps` 并把快照传给 `scan_write_cached`，快照达到 4096 项时标记可能截断，对未覆盖的地址逐轮实时复查。
- 已知残留：扫描内循环仍受原引擎两遍数组复制与临时分配影响（32 MiB 全候选二次过滤性能问题未在此次范围修复）；JNI 层 `readBytes` 一次最多 1 MiB 仍会一次性分配临时 `jbyte` 缓冲；未做信号级兜底（理论上内核通道已避免直接解引用造成的常规 SIGSEGV/SIGBUS）。

## 精确整数和 SAME 复测（2026-12-30）

- Native.scanFirstLong(int type, int align, int mode, long v1, long v2) 和 Native.scanNextLong(int mode, long v1) 返回 long。I8/I16/I32/I64 按有符号整数比较，参数从 JNI 到核心保持 int64_t。BETWEEN 包含两端，INC_BY/DEC_BY 差值溢出不匹配。复扫沿用当前类型。浮点首扫或非空浮点会话复扫返回 -1，空会话复扫沿用返回 0 的约定。
- Native.writeLong(long addr, int type, long value) 只接受目标整数类型范围内的值，复用 write 的地址、权限、探针保护和回读检查。成功返回 1，越界、浮点类型或写入失败返回 0。浮点请使用原 double 接口。
- 核心整数 SAME 对连续、完整的 I32 四字节对齐候选按 4096 字节块比较。遇到变化、尾块或稀疏候选时，每 64 项生成一个临时幸存位图，按低位到高位输出。全部保留时用标记记录一层相同快照，首次淘汰才复制此前的幸存项。部分淘汰仍可能分配完整的新表。每次仍要检查当前候选，位图不会跨轮保留。浮点和其他模式沿用逐项过滤。
- 与上文 bench_next.c 相同的 x86_64 模拟器和编译参数，预热一次后取五轮中位数。历史全量中位数为 84.630 ms。下表使用本次修改前后各自重新采集的结果。

| 候选数 | 修改前 ms | 修改后 ms | 修改后范围 ms |
| ---: | ---: | ---: | ---: |
| 10,000 | 0.208 | 0.150 | 0.133–0.161 |
| 32,768 | 0.612 | 0.365 | 0.324–0.405 |
| 100,000 | 2.167 | 1.016 | 0.839–1.458 |
| 1,000,000 | 12.411 | 2.436 | 2.012–3.390 |
| 8,388,608 | 95.708 | 4.223 | 3.481–6.352 |

bench.c 的 next32Millis 另用模拟器独立进程直接调用，预热后五轮中位数 3.251 ms。以上均仅计核心 SAME 全保留，不能推断其他过滤条件或全进程 JNI 时延。会话层仍需枚举映射、读取快照、转换与复制命中表，复扫的临时引擎按步长 1 初始化，仅走位图分支。

在 core/c 下运行补充回归测试（Linux 或 WSL）：

    gcc -std=c11 -O1 -Wall -Wextra -fsanitize=address,undefined test_long_same.c ce2apk_core.c -lm -o out/test_long_same && ./out/test_long_same

## 第二轮 native 审查补充

- P1-b / P1-c：跨页探针启动返回 0。初写与恢复都在写锁内完成 maps 检查，再紧邻写调用复读并比较原值或哨兵。结果附 `atomic=false`，宿主仍可在复读与写入间更新或复用地址，条件写不能保证保留这次更新。
- `initial` 和 `rollback` 分别记录两次写的状态。初写 `none`（未写）或 `conflict`（预期不符）跳过恢复，`partial`（短写）报告 REFILL_OTHER 并跳过恢复，已写前缀可能保留。`unverified` 表示全写后回读失败或不一致，初写出现这种情况仍尝试条件恢复。`ok` 表示全写并验证成功。恢复短写或未验证会报告 RESTORE_FAILED。
- P1-d：冻结缓存可能截断时实时复查。新增 JNI `public static native int freezeLong(long addr, int type, long value)`，返回 1 表示已登记，0 表示失败。整数按目标宽度校验，I64 全程精确。浮点按 F32/F64 做数值转换，冻结表保存最终 64 位容器中的目标字节。
- P2：整数差值溢出一律不匹配，double 整数参数限于 [-2^63, 2^63)。bench_next 的索引先升为 uint64_t 再乘。测 JNI 端到端复扫时，应在 Java 侧首扫结束后用单调时钟包围整个 Native.scanNext 调用，记录候选量及每轮耗时。上文核心基准没有计入 JNI、maps、快照与会话提交，不能当作这一指标。

## M8 F-206 与 M4 F-312

- 每次 il2cppProbe() 都用 dlsym(RTLD_DEFAULT, ...) 查询 il2cpp_domain_get、il2cpp_class_from_name、il2cpp_field_get_offset。任一可见返回 "il2cpp"，否则返回空串。不缓存、不调用导出函数。libil2cpp.so 以 RTLD_LOCAL 加载、符号隐藏或尚未加载时可能查不到。仅凭符号不能确认运行时已初始化。
- snapshotSave(path) 保存上次扫描时的原始位模式。未建立会话或 clear 后保存返回 -1，有类型的零条结果可保存。复扫沿用首扫步长。文件采用小端 CE2S v1，头为六个 u32（魔数 0x53324543、版本、类型、步长、incomplete、保留零）和 u64 条目数。其后为升序 u64 地址数组，补齐到 4096 字节边界后接等长 u64 raw 数组。
- 同目录 mkstemp 创建私有临时文件，ftruncate 定长，按需 fallocate 预留待写范围，MAP_SHARED 写入，跳过全零 raw 页，msync 后 rename。文件系统需支持预分配，实际节省空间取决于分配粒度。请使用应用私有目录，文件含明文地址和值。
- snapshotLoad(path) 用 pread 分批读取，避免映射输入被截断引发 SIGBUS。校验头、精确长度、8388608 条上限、地址顺序与位宽后提交 native 堆候选，恢复文件中的类型、步长与不完整标记，清除 undo。读写与扫描互斥，成功返回条目数，失败返回 -1，加载失败保留旧会话。绝对地址只适合同一进程生命周期，文件没有内容校验和。
- Git Bash 在仓库根运行 bash payload/native/build.sh，再运行 bash payload/native/smoke/run.sh。需已有 tools/m0 的 hello fixture、PatchTool 类和测试签名。脚本会安装带独立测试 Boot 的 hello，使用应用 cache/ce2apk_snap.bin，完成后删除快照。覆盖地址一致、INC_BY 复扫、错误魔数/版本/类型/步长、截断与合成零值页。
- 2026-12-30 三 ABI 编译通过。x86_64 API 30 模拟器 verify PASS，日志为 `[boot] m8_il2cpp=` 和 `[boot] m8_snap=3/3/3 inc=1 sparse=40960/69632 PASS`。core/c 普通版 64/0，ASan/UBSan 跳过 4 GiB 用例后 63/0。未测 ARM 实机和 IL2CPP 阳性进程。

## M9 信号兜底

- Native.sigGuard() 和首次受保护读取通过 pthread_once 安装 SIGSEGV / SIGBUS 处理器。每次读取复用线程已有的 ≥64 KiB 备用栈，或临时 mmap 64 KiB 并在退出时恢复原栈。最多同时保护 32 次读取，槽位用尽返回失败。
- 仅当前线程在复制期间收到源区间内的同步故障才跳回 sigsetjmp。其余信号按保存的 ART 或宿主处理器转交，默认动作恢复后重新触发，忽略动作直接返回。读取失败时目标缓冲区可能已复制部分数据，调用者须丢弃。
- 仅 process_vm_readv 被 EPERM / ENOSYS 禁用时走此路径。普通 EFAULT 仍走原有失败处理。保护仅覆盖受保护读，不能消除 TOCTOU 或同址复用，也不保护直接写入、栈溢出或 SIGKILL。后安装的第三方信号处理器可能改变行为。
- 运行 bash payload/native/build.sh 和 bash payload/native/smoke/run.sh。后者单独编译带测试 JNI 的 x86_64 库，验证空指针拒绝、PROT_NONE 真故障恢复及恢复后的正常读取。API 30 模拟器 verify PASS，输出 [boot] m9_sigguard=true 和 [boot] m9_guard_fault=ok。三 ABI 编译通过，core/c 64/0，ASan + UBSan 63/0。未在 ARM 真机、强制禁用系统调用或实际 ART 异常场景下验证。
