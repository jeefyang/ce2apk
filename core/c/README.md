# core/c —— 扫描引擎的 C 移植（PC 可编译可自测）

`core/src/com/ce2apk/core/*.java` 的语义基准移植成纯 C11：无平台依赖、不依赖 JNI / Android。
同一个算法，两边跑同一套用例（外加一套 298 行的差分脚本）对拍。

```
core/c/
  ce2apk_core.h    对外 API + 结构体定义（Ce2Mem / Ce2Engine / 类型与模式常量）
  ce2apk_core.c    实现（Memory 原语 / Types 解码 / Engine 扫描 / write / undo）
  test_core.c      自测：Java SelfTest 的 28 条照搬 + 32 条 C 侧边界
  build_host.sh    探测编译器 → 编译 → 跑自测（再跑一遍 ASan+UBSan）
  out/             生成物（test_core / test_core_asan）
```

## 跑法

```bash
bash core/c/build_host.sh
# == core-c：wsl 编译器 gcc，CFLAGS=-std=c11 -O2 -Wall -Wextra -Wpedantic
#   ✓ ... (63 条)
# core-c 自测：63 通过 / 0 失败
# == core-c：ASan + UBSan 复跑（跳过 >4GB mmap 那条）
# core-c 自测：59 通过 / 0 失败
# ASan/UBSan：干净（无越界 / 无 UB / 无泄漏）
```

编译器选择顺序：`CC=xxx` → 本机 `gcc`/`cc`/`clang` → `wsl` 里的 gcc。
**为什么走 WSL**：本机只有 Android NDK 的 clang（`/d/android_sdk/ndk/27.2.12479018/.../clang.exe`），
它的 `x86_64-w64-windows-gnu` sysroot 里**没有 host 头文件**（连 `stdio.h` 都找不到），只能编 Android 目标；
所以 PC 侧用 WSL 的 gcc 13.3。C 自测不依赖 Android 工具链，也不需要 `. tools/env.sh`。

单跑（在 WSL 里）：

```bash
cd /mnt/d/my/ce2apk/core/c
gcc -std=c11 -O2 -Wall -Wextra -Wpedantic -o out/test_core test_core.c ce2apk_core.c -lm
./out/test_core
```

## 与 Java 基准的对应关系

### Memory.java → Ce2Mem

| Java | C | 说明 |
|---|---|---|
| `Memory(long base, int size)` | `ce2_mem_alloc(base, len)` | `base` 是 `uint64_t`，`len` 是 `int64_t` |
| （无） | `ce2_mem_view(m, base, data, len)` | 非拥有视图：JNI 里把 `data` 直接指向 `/proc/self/maps` 的匿名段 |
| `size()` | `m->len` | 字段直接可读 |
| `readRaw(off, size)` | `ce2_mem_read_raw(m, off, size)` | 小端，返回 `uint64_t` 位模式；越界返回 0（Java 会抛，见「差异」） |
| `writeRaw(off, size, raw)` | `ce2_mem_write_raw(m, off, size, raw)` | 小端 |
| `inRange(off, size)` | `ce2_mem_in_range(m, off, size)` | `off >= 0 && size > 0 && size <= len && off <= len - size`，**纯 int64 比较，不溢出** |

### Types.java → ce2_type_*

| Java | C |
|---|---|
| `I8..F64 = 0..5` | `CE2_TYPE_I8..CE2_TYPE_F64 = 0..5` |
| `sizeOf(t)` | `ce2_type_size(t)` |
| `isFloat(t)` | `ce2_type_is_float(t)` |
| `signed(raw, t)` | `ce2_type_signed(raw, t)` |
| `asDouble(raw, t)` | `ce2_type_as_double(raw, t)` |
| `maxOf(t)` / `minOf(t)` | `ce2_type_max(t)` / `ce2_type_min(t)` |
| `roundFor(v, t)` | `ce2_type_round_for(v, t)`（F32 → `(double)(float)v`） |
| `(long) v`（JVM 饱和语义） | `ce2_jlong(v)`（NaN→0，越界饱和到 `INT64_MIN/MAX`） |

### Engine.java → Ce2Engine

| Java | C |
|---|---|
| `EXACT..DEC_BY = 0..10` | `CE2_EXACT..CE2_DEC_BY = 0..10`（**编号照 Java**，见「差异」） |
| `new Engine(type, align)` | `ce2_engine_init(e, type, align)`（`align<1` → 1）；释放 `ce2_engine_dispose` |
| `count()` / `addrAt(i)` / `rawAt(i)` | `ce2_engine_count` / `ce2_engine_addr_at` / `ce2_engine_raw_at`（另有 `ce2_engine_abs_at` = `base+off`） |
| `first(m, mode, v1, v2)` | `ce2_engine_first(e, m, mode, v1, v2)` |
| `next(m, mode, v1)` | `ce2_engine_next(e, m, mode, v1)` |
| `firstBytes(m, pat, mask)` | `ce2_engine_first_bytes(e, m, pat, mask, pat_len)`（`mask[i]!=0` = 必须匹配，`0` = `??`） |
| `pushUndo()` / `undo()` | 内部 `push_undo` / `ce2_engine_undo(e)` |
| `write(m, off, type, value)` | `ce2_engine_write(m, off, type, value)`（1 成功 / 0 被拒） |
| `match` / `keep` / `sub`（private） | 文件内 `match_raw` / `keep_raw` / `difference_equals` |

## 语义对齐要点（Java 那 8 个坑，C 侧同样处理）

1. `f64` 的 `keep` 不截成 float —— `ce2_type_as_double` 按 `type` 走 `float`/`double` 两条路，`keep_raw` 里只在 `F32` 时才 `(float)` 收敛。
2. `NaN` 之间视为「没变」：`CHANGED` 用 `dNaN != pNaN`，`SAME` 用 `dNaN == pNaN`，其余模式一律不命中。
3. `f32` 的 `INC_BY/DEC_BY` 用相对容差 `tol = max(1e-6, |a|*1e-6)`（`a` 先收敛成 float）。
4. 整数搜索遇 `NaN`/小数 → 不命中（`isnan(v1) || isinf(v1)` 或 `v1 != rint(v1)` 直接返回 0，避免 `(long)NaN → 0` 误命中所有 0 值）。
5. `write()`：`f32` 溢出（`(float)value` 变 inf）拒绝、`NaN` 拒绝、`Inf` 拒绝；整数先按 double 比范围再转 `int64`（`(int64_t)1e30` 这种 UB 走 `ce2_jlong`，不会饱和成 MAX 蒙混过关）。
6. `inRange` 用 int64 减法形式，`off = INT64_MAX` 也不会溢出。
7. `next()` 对越界候选跳过（区间被缩小 / 段被取消映射的情况），`pushUndo()` 空候选不压栈，不会冲掉有效撤销。
8. `first()`/`firstBytes()` 分块扫描：2MB 一块，块尾多读 `elem_size-1` / `pat_len-1` 字节重叠区，跨块元素不漏不重；偏移步进跨块仍然保持 `align` 对齐（块起点向上取整到 `align` 的倍数）。

### 地址宽度

- 候选偏移 `int64_t`、位模式 `uint64_t`、内存长度 `int64_t`、base `uint64_t`；
  全文件**没有** `uint32_t` 存地址或偏移（`uint32_t` 只出现在 f32 位模式和 bswap 里）。
  `test_core.c` 用 `_Static_assert` 把这几条钉住，并有一条 4GiB+ 的真实 `mmap` 扫描验证偏移不被截成 32 位。

## 自测：28 条照搬 + 32 条 C 侧边界

前 28 条与 `SelfTest.java` 同名、同参数、同预期、同顺序（`core-c 自测：63 通过 / 0 失败` 里前 28 条就是它们）。
多出来的 32 条覆盖 C 侧关心的地方：

- 内存原语：小端解码、`inRange` 边界、`INT64_MAX` 附近不溢出、`write` 越界不落内存
- `align=0` 归一化为 1；空候选不压栈（撤销仍回到上一层有效结果）；再撤销是 no-op
- `next()` 跳过越界候选（视图从 4096 缩到 100 字节 → 只剩 25 个槽位）
- NaN 语义：`NaN/NaN SAME` 命中、`NaN→数值 CHANGED` 命中、`prev` 每轮更新、浮点 `EXACT NaN` 永不命中
- `f64` 保持 double 精度（`1.0000000001` vs `1.0000000002` 不算 SAME）
- `f32` `INC_BY/DEC_BY` 相对容差：`1000000.125f − 0.1f − 1000000.0 ≈ 0.025` 被 1.0 的容差吸收（固定 1e-6 会漏）
- 整数 `EXACT/GT/LT/BETWEEN` 收到 `NaN`/小数 → 0 命中；`GT 1e30`/`LT -1e30` 与 Java 的 `(long)` 饱和一致
- `write` 拒绝路径：f32 1e39 溢出、f32/f64/i32/i64 的 NaN&Inf、i64 ±1e30、小数写整数；拒绝 `+2^63` 并接受 `-2^63`
- 字节序列：mask 全 0（命中 `len-pat_len+1`）、`pat_len>len`、`pat_len=0`、`pat_len<0`
- 分块重叠：3MB 内存里 i64 值骑在 2MB 块边界、4 字节模式骑在块边界、UNKNOWN 槽位数与偏移严格 +4 递增
- 64 位地址：`base=0x7F0012340000` 时 `base+off` 不截断、`i64 INT64_MIN` 可精确搜到
- `>4GB`：真映射 4GiB+64KiB 匿名段，把 `0x1337C0DE` 放在 `4GiB+0x100`，`EXACT` 命中且偏移完整（`-DCE2_NO_BIG` 可跳过）

另外用一份**不进仓库**的差分脚本（WSL `/tmp/ce2parity`：`Parity.java` vs `parity_c.c`，同一 LCG 生成 8192 字节内存镜像，
覆盖 6 种类型 × 4 种 align × 5 种首次扫描 × 7 种再次扫描 × 字节序列 4 组 × `write` 34 个取值）对拍过：
**298 行输出逐字节一致，`diff` 为空**。

## 发现的与 Java 版本的差异 / 需要说明的点

1. **模式编号**：任务描述里写的是 `EXACT(1)/GT(2)/LT(3)/BETWEEN(4)/UNKNOWN(5)`，但 `Engine.java` 里实际是
   `EXACT=0, GT=1, LT=2, BETWEEN=3, UNKNOWN=4, CHANGED=5, SAME=6, UP=7, DOWN=8, INC_BY=9, DEC_BY=10`。
   C 侧**照 Java 的编号**（语义基准优先），即 `CE2_EXACT=0`，不是 1。JNI 传参时按这套常量走。
2. **`Memory.readRaw` 越界**：Java 抛 `ArrayIndexOutOfBoundsException`；C 没有异常，返回 0。
   引擎自身永远先 `inRange` 再读，所以扫描结果不受影响；`ce2_engine_first/next/first_bytes` 用 `-1` 表示 OOM，
   且 OOM 时**引擎状态不变**（Java 是抛 `OutOfMemoryError`）。
3. **`(long)` 转换**：Java 对越界 double 饱和、`NaN→0`；C 里 `(int64_t)` 越界是 UB，所以统一走 `ce2_jlong()`，
   行为与 JVM 一致（`GT 1e30` 两边都 0 命中；`write i64 9223372036854775808.0` 两边都接受并落 `0x7FFFFFFFFFFFFFFF`）。
4. **`firstBytes` 的候选 `prev` 存 0**：Java 就是 `p[n] = 0`，C 保留（差分脚本里 `E-full/E-wild/E-none` 的 `sumRaw` 一致）。
5. **`pat_len == 0`**：Java 的循环 `off + 0 <= size` 会命中 `len+1` 个偏移，C 保持一致；额外的 `pat_len < 0` 在 C 里返回 `-1`（Java 不存在这种情况）。
6. **`undoType` / `undoAlign`**：Java 存了但从不读，C 保留 `u_type`/`u_align` 两个字段（同样没用到），以后要多层撤销时用。
7. **`match` 里那句 `return mode == GT || mode == LT ? false : false;`**：死三元，两边都是 false，C 直接 `return 0`，语义相同。
8. **`keep` 里 `Types.isFloat(type) && type == F32`**：Java 冗余判断，C 写成 `type == CE2_TYPE_F32`，语义相同。
9. **整数首次扫描的 `BETWEEN` 上界校验**：`v2` 为 NaN/Inf/小数时 C 侧不命中（0 命中），不再把 `v2` 静默截断成整数；`v1` 仍按原规则校验。
10. **整数再次扫描拒绝非法参数**：`EXACT`/`INC_BY`/`DEC_BY` 收到 NaN/Inf/小数或超出 [-2^63, 2^63) 的 double 时 C 侧返回 `-1` 并保留候选（Java 的 `(long)` 截断行为不再沿用）；字段几何类模式（CHANGED/SAME/UP/DOWN）忽略 `v1`。浮点 `INC_BY`/`DEC_BY` 收到非有限值或 F32 溢出返回 `-1`。
11. **`first()` 的容量策略**：Java `int[]` 从 1024 翻倍无上限；C 同样无上限翻倍，但元素是 `int64_t`/`uint64_t`（不是 `int`/`long` 混用），索引 `size_t`。
12. **内存归属**：C 的 `Ce2Mem` 多一个 `owns` 标记；`ce2_mem_view()` 挂上来的指针不会被 `ce2_mem_free()` 释放（JNI 指向匿名段时用这个）。

## 给后面 JNI 层的接口提示

```c
/* 在 /proc/self/maps 里找到匿名可写段之后： */
Ce2Mem seg;
ce2_mem_view(&seg, (uint64_t)start, (uint8_t *)(uintptr_t)start, (int64_t)(end - start));
Ce2Engine e;
ce2_engine_init(&e, CE2_TYPE_I32, 4);
int64_t n = ce2_engine_first(&e, &seg, CE2_UNKNOWN, 0, 0);
/* 命中地址 = ce2_engine_abs_at(&e, &seg, i)，写入用 ce2_engine_write(&seg, off, type, v) */
ce2_engine_dispose(&e);
```

- 引擎不做任何平台调用，`ce2apk_core.c` 只依赖 `<stdlib.h> <string.h> <math.h>`（链接 `-lm`）。
- 想把分块调小/调大（比如按 `/proc/self/maps` 的段逐个扫）直接设 `e.chunk`；`<=0` 回落到 `CE2_CHUNK_DEFAULT`（2MB）。

整数差值使用 difference_equals 在减法前检查溢出，double 与 long 路径均在溢出时判为不匹配。整数首扫的 double 参数越界时返回零命中。
