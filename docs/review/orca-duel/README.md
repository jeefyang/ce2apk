# Orca 编排：codex × antigravity 同题对打（M0 评审）

**这次是真正的两个不同 agent**（通过 Orca 的 orchestration）：

```bash
orca orchestration run-create --objective "CE2APK M0 评审"
orca orchestration worker-start --run run_5fc970ca3ba0 --agent antigravity --spec-file spec.txt
orca orchestration worker-start --run run_5fc970ca3ba0 --agent codex       --spec-file spec.txt
orca orchestration worker-read   --dispatch ctx_2a71ebcf7c77   # antigravity
orca orchestration worker-read   --dispatch ctx_2a53e572d5a3   # codex
```

| 角色 | agent / model | dispatch |
|---|---|---|
| 甲方 | antigravity / gemini-4-neon | `ctx_2a71ebcf7c77` |
| 乙方 | codex / gpt-6.3-astra | `ctx_2a53e572d5a3` |

同一份只读 spec：评审 `tools/m0` + `payload` + `docs/04` 的 M0 段，各给 3~5 条最重要的问题。

## 两边的结论（合并去重）

| # | 问题 | 提出方 | 处置 |
|---|---|---|---|
| 1 | **新增的 `android:name` 被追加到属性表末尾，违反「按资源 ID 升序」** —— `BackTrackingAttributeFinder` 遇到逆序会提前停；hello 恰好 `label(0x01010001) < name(0x01010003)` 才侥幸通过，真实 APK 有 `allowBackup(0x01010280)` 就静默失效，而 `aapt2 dump` 与自检都误报 OK | agy | ✅ 已按资源 ID 找插入点（label → name → allowBackup）+ 修正 idIndex/classIndex/styleIndex |
| 2 | `getApplicationName` 只用 `findString("name")` 取首个，不看资源 ID → 可能把自定义 Application 误判成没有，绕过 exit 3 | agy + codex | ✅ 改为按 `resourceId==0x01010003` 收集全部候选索引 |
| 3 | `findNameAttrIndex` 回退时 `addString("name")` 会复用没资源 ID 的同名串并覆写 resIds | agy | ✅ 改为 `appendString` 强制新增；res map 补零后写 ID |
| 4 | 追加字符串后没清字符串池的 `SORTED_FLAG(0x01)`（池不再有序，二分查找会失效） | agy | ✅ 有追加就清 |
| 5 | `run.sh` 自检不返回非零码 → 假绿；dex 用字典序排序在 `classes10.dex` 上会错 | agy + codex | ✅ 自检 `sys.exit(1)`，失败即非零；dex 按数字排序并检查连号 |
| 6 | `verify.sh` 抓 logcat 不按 PID 过滤、无设备 exit 0 | agy + codex | ✅ `--pid=$PID`；NOT_RUN 改 exit 2 |
| 7 | `Boot` 类存在性只做字节搜索（区分不了定义/引用） | codex | 🟡 暂留（dexlib2 阶段换真解析） |
| 8 | 日志文案与 `05` 契约不一致（attachBaseContext vs attach_enter） | agy | ✅ Boot.java 与 verify.sh 同步 |
| 9 | 正向夹具没走到「resource map 扩展」分支 | agy + codex | 🟡 已加 `allowBackup` 覆盖「排序插入」；纯无-name 池的夹具待补 |
| 10 | PatchTool 未拦 appComponentFactory / split / 低 minSdk；整包读入可能 OOM | agy | ⏭ 下一轮 |

## 修完之后的实测

```
hello.apk（application 里 label + allowBackup 两个属性）
  → [patch] application@name : (none) -> com.ce2apk.Boot  [自检 OK]
  → dump:  label(0x01010001) → name(0x01010003) → allowBackup(0x01010280)   ← 顺序正确
  → zipalign -c OK / apksigner verify OK / dex+manifest 自检 OK

hermit-27.2.0.apk → REFUSE（exit 3，自定义 Application）
verify.sh → NOT_RUN（exit 2，无设备）
```
