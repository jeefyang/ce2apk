# core — 扫描引擎核心（纯 Java，可单测）

这是 M1/M4 的算法基准：等 NDK 到位后 C 版按这套语义实现，两边跑同一组用例对拍。

```
core/src/com/ce2apk/core/
  Memory.java    线性内存（小端读写）
  Types.java     类型：i8/i16/i32/i64/f32/f64，有符号解码、范围、f32 收敛
  Engine.java    扫描引擎
  SelfTest.java  自测（28 条）
```

## 支持的能力

| 类别 | 内容 |
|---|---|
| 首次扫描 | EXACT / GT / LT / BETWEEN / UNKNOWN |
| 再次扫描 | EXACT / CHANGED / SAME / UP / DOWN / INC_BY / DEC_BY |
| 其它 | 字节序列（`??` 通配）、写值（补码 + 范围校验）、撤销一层 |

## 跑

```bash
bash core/build.sh      # 编译 + 跑 SelfTest
# core 自测：28 通过 / 0 失败
```

## 已修的语义坑（antigravity 评审 + codex 评审提出）

- `f64` 的 keep() 之前被截成 float → 现在 f32/f64 各按自己的精度比较
- `NaN` 之间视为「没变」（之前会误判成 CHANGED）
- f32 的 INC_BY/DEC_BY 用相对容差（`max(1e-6, |a|*1e-6)`），不再用死 1e-6
- 整数搜索遇到 NaN / 小数输入 → 直接不命中（之前 `(long)NaN` 会变成 0 命中）
- `write()`：f32 溢出拒绝、i64 先按 double 比范围再转 long（`(long)1e30` 饱和成 MAX_VALUE 的问题）
- `Memory.inRange` 用 long 算加法，避免 int 溢出
- `next()` 对越界候选做保护；`pushUndo()` 空候选不压栈（避免覆盖有效撤销）
