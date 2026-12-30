Reading additional input from stdin. Close stdin to start the turn.
WARNING: This thread is configured to ask a human for approval. `codex exec` runs non-interactively and immediately rejects approval requests it receives.
- To review requests yourself, run this turn from the TUI.
- To change the thread's saved reviewer, pass `--approvals-reviewer auto-review` to `codex exec resume`.
- To disable approval prompts for this and future turns, pass `--config 'approval_policy="never"'` to `codex exec resume`.
OpenAI Codex v0.180.0
--------
workdir: D:\my\ce2apk
model: gpt-6.3-astra
provider: openai
approval: on-request
sandbox: read-only
reasoning effort: none
reasoning summaries: none
session id: 01a2c0dc-121c-7830-924f-6b156a02ddc4
--------
user
你是 UI/交互评审的【挑刺方】。

评审对象：手机端内存修改器（仿 Cheat Engine / 金山游侠 的工作流）的 HTML 交互原型 prototype/index.html，需求见 docs/03-Payload-载荷.md 的「3.6 UI 与交互」（F-701~F-713）与 docs/01-PRD-总览.md 的 S1~S4 场景，pain 见 prototype/README.md。

请通读 prototype/index.html（含 CSS 与 JS）后，**不留情面地**找出这个原型在 UI 与操作逻辑上的真实问题。重点覆盖：
1) 交互流程与状态反馈：按钮何时该亮/灰、计数与上次值、撤销与重做的语义、错误提示与空状态、搜索中/扫描范围的可见性；
2) 误操作风险：改错地址、冻结后被覆盖、撤销把候选集状态弄乱、写入没有确认路径、穿透态误触；
3) 手机单手持握：面板 318px 宽在 390px 屏上遮挡、拇指可达性、键位大小、误触、横屏；
4) 信息密度与层次：搜索页控件是否太多、选项卡切换成本、数值/地址/类型的可读性；
5) 缺失的关键能力：例如 Adress 列表没有描述、没有撤销写入、没有内存范围指示、没有冻结状态持久提示等；
6) 与「手改一次就退」产品定位的偏差。

输出格式（中文，Markdown）：
- 每条编号，附【P0/P1/P2】严重度、问题描述、依据（引用具体元素 id / 函数名 / 行号）、具体改法（不要泛泛而谈）。
- 最后给一份「如果只改 5 条」的优先级列表。
- 不超过 18 条，宁可精不宁多。
- 不要修改任何文件。
hook: SessionStart
hook: SessionStart Completed
hook: UserPromptSubmit
hook: UserPromptSubmit Completed
codex
我会先通读原型和需求，再沿着 S1～S4 逐步核对按钮状态、候选集和实际写入行为。只做只读评审，不修改文件。
hook: PostModelRequest
hook: PreToolUse
hook: PostModelRequest Completed
hook: PreToolUse Completed
exec
"C:\\Program Files\\PowerShell\\7\\pwsh.exe" -Command "[Console]::OutputEncoding=[Text.Encoding]::UTF8; (Get-Content prototype/index.html).Count; Get-Content prototype/README.md -Encoding utf8; Select-String -Path docs/03-Payload-载荷.md,docs/01-PRD-总览.md -Pattern 'F-7|S[1234]' | ForEach-Object {"'$_.Line}' in D:\my\ce2apk
 succeeded in 464ms:
InvalidOperation: 
Line |
   2 |  [Console]::OutputEncoding=[Text.Encoding]::UTF8; (Get-Content prototy ��
     |  ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~
     | �޷��������ԡ�������ģʽ�½�֧�ֺ������͵��������á�
1064
# ����ԭ�ͣ�HTML��

���ļ�����������ֱ����������� `index.html` ���ɣ�Chrome / Edge / Safari ���У��ֻ������Ҳ�ܿ�����

## ��ģ����ʲô

��Ӧ `docs/` �����������

| ԭ���� | ��Ӧ�ĵ� |
|---|---|
| ѡ APK �� ��챨�� �� 10 �������ˮ�� �� Shizuku ��װ/���� | `02-Patcher-ע������.md` |
| ��Ϸ�������� �� ��壨���� / ��ַ / �ڴ� ��ҳǩ�� | `03-Payload-�غ�.md` |
| �Ի����ּ��̡���������̽�롢���ᡢ���� | `03-Payload-�غ�.md` F-7xx / F-5xx |
| hex ��ͼ + С�������� | `03-Payload-�غ�.md` F-4xx |

## ��ʾ·��

1. ���б���� `PPSSPP 1.17.6.apk` �� ����챨�棨`application@name` Ϊ�� �� �߾�̬ Bootstrap��
   - Ҳ���Ե�����Ǹ� ios �ӹ̰���������ϡ���ʲô��
2. �㡸��ʼ������� 10 ����ˮ������ �� �Զ� `pm uninstall / pm install / monkey / logcat`
3. �㡸������Ϸ��
4. ���Ҳ� `CE` ������ �� �����
5. ����ֵ�����һ�� �� �Ի�������� `100` �� ���״��������� ��������������
6. �ص���壬����Ϸ��ġ���Ǯ -10���� ��ұ� 90
7. ����壬��ֵ�ĳ� `90` �� ���ٴ��������� ������ `0x5234A8C8` һ��
8. �����е� `��` �� �Զ��е�����ַ��ҳ
9. ����ֵ �� ������ �� `+10` ���� �� �ؿ���Ϸ��Ľ�ұ� 120
10. �������᡹���ٵ���Ϸ��ġ���Ǯ -10���� ��Ҳ��䣨����д��
11. �㡸̽�롹�� �������ۣ�HP ��������� clamp ��ʾ��
12. �е����ڴ桹ҳ �� hex ��ͼ����ɫ�� 1..0x100 ��С����
13. ��ʮ�����ƣ�����ֵ���ұߵ� `0x` �� ������Զ��� `64`��=100���� �״�������������һ��
14. �� Bytes������ѡ `Bytes(hex)` �� ������ `64 00 00 00` �� ��������Ǯ������ `5A 00 00 00` �ٴ����� �� ��������ҵ�ַ

## ���֡�ʮ�����ơ�����

| | ��ʲô | �����ϵ�λ�� |
|---|---|---|
| **�������** | ���������ְ������ƽ�����`100` vs `64`�� | ��ֵ���ұߵ� `0x` ���� |
| **��ֵ����** | �������ֽڡ���ô���ͣ�i8/i16/i32/i64/f32�� | �����͡����� |
| **Bytes ����** | ԭʼ**�ֽ�����**�����ֽ�ƥ�䡢���� `??` ͨ�䡢��Ҫ����� | �����͡�������� `Bytes(hex)` |

- `i32` + `0x ?` + ���� `64` �� ��ֵ���� 100 �� 32 λ����
- `Bytes(hex)` + ���� `64 00 00 00` �� ������ֽ����У��κ�ƫ�ƣ�
- `Bytes(hex)` + ���� `?? ?? 0F 27` �� ֻҪ�����ֽ��� `0F 27`

## ģ���ڴ�ģ��

- һ�� 6000 �� 32 λ�ֵġ��ڴ桹����ַ `0x5234A000`
- Ԥ�ã�`0x5234A8C8`=��� 100��`0x5234C120`=HP 100��`0x5234C124`=MAXHP 100��`0x5234D0B0`=500���۸񣩡�`0x5234D0B4`=3����棩
- �����λΪ 0..999 ��������� ���� ������ `100` �������� 7 ����**���� 10 ������� 90 ��������Ψһ**������ CE ����������һ����
- ��δ֪��ʼֵ�����仯 / δ�� / ��� / ��С���������������Ե㣬�߼������

## Ŀ¼

```
prototype/
������ index.html                  # ԭ�ͱ��壨���ļ���
������ screenshots/                # �Զ���ͼ��shot1 ~ shot5��
������ tests/
    ������ _test.mjs               # ��ͷ�������ͨ����������·��CDP��
    ������ _shot.mjs               # �Զ���ͼ
```

`tests/` ��Ľű��� Chrome �� CDP ������`--remote-debugging-port=9222`�������� Node 22 �Դ��� `WebSocket`��
ִ�й�һ��Ľ����15 ����ȫ��ͨ�����������װ��������Ϸ�������������������ַ������������ֵ��̽���hex�����ᣩ��
- **ģ����**��F-2xx / F-3xx / F-4xx / F-5xx / F-6xx / F-7xx / F-10xx
### 3.6 UI �뽻����F-701 ~ F-713��
| F-701 | P0 | ��������̬����̬����48dp�����߿��ϣ�/ ���̬ / ��͸̬�������մ����� |
| F-702 | P0 | ��ҳǩ������ / ��ַ / �ڴ棨��ַҳ����Ŀ���Ǳ꣩ |
| F-703 | P0 | ȫ�� View ���빹��������Դ�ļ� |
| F-704 | P0 | �Ի������ģʽ��ʮ���ƣ�0-9��/ ʮ��������ֵ��0-9 A-F��/ �ֽ����У�0-9 A-F + �ո� + `??`����������ϵͳ���뷨��Bytes ��������ֵʮ���������빲��ʮ�����Ƽ��̣������岻ͬ |
| F-705 | P0 | ����ҳ�ؼ�״̬����ɨ�������������������������塢��ť������ |
| F-706 | P0 | ����б��У���ַ / ��ǰֵ / �ϴ�ֵ�����м�����Ŀ��ʾ |
| F-707 | P0 | ��ַ���У����� / ��ַ / ���� / ��ǰֵ��ʵʱ��/ ���Ṵѡ |
| F-708 | P0 | �����������ֵ��������1 / ��10 / ������������ |
| F-709 | P0 | �����뻹ԭ��������һ��ɨ�裻������ԭд��ǰԭֵ |
| F-710 | P0 | ʵʱˢ�£���ַ����ǰֵ 100 ms ˢ��һ�� |
| F-711 | P0 | ���䣺������`WindowInsets` �仯������ģʽ�����ñ仯��ǰ��̨�л�������� |
| F-712 | P1 | ���ã�Ĭ������ / ���� / ˢ���� / ɨ�跶Χ���־û��ڶ��� prefs �ļ����� `cheat_panel.xml`�� |
| F-713 | P0 | ������ʾ������ʧ��·�������ɶ�ԭ�򣬲���Ĭ |
### S1 ģ��������ֵ����������
### S2 �̵껻��Ʒ
### S3 δֵ֪��λ
### S4 �ָĵġ�΢��������
| F-7xx | UI �뽻�� | `03-Payload-�غ�.md` |

hook: PreToolUse
hook: PostModelRequest
hook: PreToolUse Completed
hook: PostModelRequest Completed
exec
"C:\\Program Files\\PowerShell\\7\\pwsh.exe" -Command "python -B -X utf8 -c \"from pathlib import Path as P; l=P('prototype/index.html').read_text('utf8').splitlines();print('\\n'.join(str(i+1)+' '+l[i] for i in range(0,5))); s=next(P('docs').glob('01-*')).read_text('utf8');print(s[s.find('### S1'):][:900])\"" in D:\my\ce2apk
 succeeded in 125ms:
1 <!doctype html>
2 <html lang="zh-CN">
3 <head>
4 <meta charset="utf-8">
5 <meta name="viewport" content="width=device-width,initial-scale=1">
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
| F-10xx | 后期扩展（规则 / IL2CPP 

hook: PreToolUse
hook: PostModelRequest
hook: PostModelRequest Completed
hook: PreToolUse Completed
exec
"C:\\Program Files\\PowerShell\\7\\pwsh.exe" -Command "python -B -X utf8 -c \"from pathlib import Path as P; l=P('prototype/index.html').read_text('utf8').splitlines();print('\\n'.join(str(i+1)+' '+l[i] for i in range(0,365))); \"" in D:\my\ce2apk
 succeeded in 125ms:
1 <!doctype html>
2 <html lang="zh-CN">
3 <head>
4 <meta charset="utf-8">
5 <meta name="viewport" content="width=device-width,initial-scale=1">
6 <title>CE2APK · 手机端交互原型</title>
7 <style>
8   :root{
9     --bg:#0b0e13; --bg2:#121722; --panel:#161c28; --line:#243044;
10     --txt:#e6edf7; --dim:#8a97ad; --accent:#4da3ff; --ok:#3ddc97; --warn:#ffb454; --bad:#ff6b6b;
11     --mono:'SFMono-Regular',Consolas,'Liberation Mono',Menlo,monospace;
12   }
13   *{box-sizing:border-box}
14   html,body{height:100%}
15   body{
16     margin:0;background:radial-gradient(1200px 800px at 20% -10%,#16203a 0%,var(--bg) 60%);
17     color:var(--txt);font:14px/1.45 -apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,'PingFang SC','Microsoft YaHei',sans-serif;
18     display:flex;justify-content:center;align-items:center;padding:24px;
19   }
20   .wrap{display:flex;gap:28px;align-items:flex-start}
21   /* ---------- 手机外壳 ---------- */
22   .phone{
23     position:relative;width:390px;height:844px;background:#05070a;border-radius:44px;
24     box-shadow:0 0 0 10px #1a1f2b,0 0 0 12px #0a0d12,0 40px 80px rgba(0,0,0,.6);
25     overflow:hidden;flex:0 0 auto;
26   }
27   .status{position:absolute;top:0;left:0;right:0;height:34px;display:flex;justify-content:space-between;
28     align-items:center;padding:0 22px;font-size:12px;color:#c9d4e6;z-index:60;pointer-events:none}
29   .viewport{position:absolute;inset:34px 0 0 0;overflow:hidden}
30   .view{position:absolute;inset:0;display:flex;flex-direction:column;background:var(--bg);transition:transform .25s ease,opacity .25s ease}
31   .view.hidden{transform:translateX(6%);opacity:0;pointer-events:none}
32 
33   /* ---------- Patcher ---------- */
34   .appbar{padding:14px 18px 10px;border-bottom:1px solid var(--line);background:linear-gradient(180deg,#141b29,#0f141d)}
35   .logo{font-weight:700;letter-spacing:.5px;font-size:19px}
36   .logo span{color:var(--accent)}
37   .sub{color:var(--dim);font-size:12px;margin-top:2px}
38   .pbody{flex:1;overflow:auto;padding:14px 14px 90px}
39   .card{background:var(--panel);border:1px solid var(--line);border-radius:14px;padding:14px;margin-bottom:12px}
40   .card.hidden{display:none}
41   .card h3{margin:0 0 10px;font-size:14px;font-weight:600;color:#cdd8ea;letter-spacing:.3px}
42   .kv{display:flex;justify-content:space-between;gap:10px;padding:5px 0;font-size:13px;border-bottom:1px dashed #1e2838}
43   .kv:last-child{border-bottom:none}
44   .kv .k{color:var(--dim)}
45   .kv .v{font-family:var(--mono);color:#dbe6f6;text-align:right;word-break:break-all}
46   .btn{appearance:none;border:1px solid var(--line);background:#1b2434;color:var(--txt);
47     border-radius:10px;padding:11px 14px;font-size:14px;font-weight:600;cursor:pointer;width:100%}
48   .btn:hover{border-color:#31435e}
49   .btn:active{transform:translateY(1px)}
50   .btn.primary{background:linear-gradient(180deg,#2d6fd6,#1f56ae);border-color:#3b7de0}
51   .btn.primary:disabled{opacity:.45;cursor:not-allowed}
52   .btn.ghost{background:transparent}
53   .btn.small{width:auto;padding:7px 10px;font-size:12px;border-radius:8px;font-weight:500}
54   .badge{display:inline-block;padding:2px 8px;border-radius:99px;font-size:11px;font-weight:600}
55   .badge.ok{background:rgba(61,220,151,.14);color:var(--ok)}
56   .badge.bad{background:rgba(255,107,107,.14);color:var(--bad)}
57   .badge.warn{background:rgba(255,180,84,.14);color:var(--warn)}
58   .steps{list-style:none;margin:0;padding:0}
59   .steps li{display:flex;gap:10px;align-items:flex-start;padding:6px 0;font-size:12.5px;color:#b7c4d8;font-family:var(--mono)}
60   .steps .ico{width:16px;flex:0 0 16px;text-align:center;color:var(--dim)}
61   .steps li.done .ico{color:var(--ok)}
62   .steps li.run .ico{color:var(--accent);animation:spin 1s linear infinite;display:inline-block}
63   @keyframes spin{to{transform:rotate(360deg)}}
64   .console{font-family:var(--mono);font-size:11.5px;color:#9fe6c4;background:#080c12;border:1px solid var(--line);
65     border-radius:10px;padding:10px;white-space:pre-wrap;line-height:1.6;max-height:180px;overflow:auto}
66   .filepick{display:flex;flex-direction:column;gap:8px}
67   .file{display:flex;justify-content:space-between;align-items:center;gap:8px;border:1px solid var(--line);
68     border-radius:10px;padding:10px;cursor:pointer;background:#121825}
69   .file:hover{border-color:#31435e}
70   .file .n{font-size:13px;font-weight:600}
71   .file .p{font-size:11px;color:var(--dim);font-family:var(--mono)}
72 
73   /* ---------- 游戏 ---------- */
74   .game{position:absolute;inset:0;background:
75       radial-gradient(600px 380px at 50% 18%,#1d3557 0%,#0a0f18 70%);overflow:hidden}
76   .game:before{content:'';position:absolute;inset:0;
77     background-image:linear-gradient(rgba(255,255,255,.03) 1px,transparent 1px),linear-gradient(90deg,rgba(255,255,255,.03) 1px,transparent 1px);
78     background-size:32px 32px;opacity:.5}
79   .hud{position:absolute;top:14px;left:14px;right:14px;display:flex;gap:8px;z-index:2}
80   .hud-item{flex:1;background:rgba(10,16,26,.72);border:1px solid #2a3a52;border-radius:10px;padding:8px 10px;
81     display:flex;flex-direction:column;gap:2px;backdrop-filter:blur(6px)}
82   .hud-item .k{font-size:10px;color:#8fa2bd;letter-spacing:1px}
83   .hud-item .v{font-family:var(--mono);font-size:18px;font-weight:700;color:#eaf2ff}
84   .sprite{position:absolute;left:50%;top:36%;width:120px;height:120px;margin-left:-60px;border-radius:18px;
85     background:linear-gradient(160deg,#2f6ea8,#193a5e);border:2px solid #4b8ac0;box-shadow:0 0 40px rgba(77,163,255,.25)}
86   .sprite:after{content:'PPSSPP';position:absolute;inset:0;display:flex;align-items:center;justify-content:center;
87     font-family:var(--mono);font-size:13px;color:#bcd9f5;letter-spacing:2px}
88   .hint{position:absolute;left:14px;right:14px;top:92px;font-size:12px;color:#a9bcd6;background:rgba(10,16,26,.7);
89     border:1px dashed #2f4258;border-radius:10px;padding:8px 10px;z-index:2}
90   .actions{position:absolute;left:14px;right:14px;bottom:18px;display:flex;gap:8px;z-index:2}
91   .gbtn{flex:1;appearance:none;border:1px solid #2d425e;background:rgba(16,24,38,.9);color:#d8e6fa;
92     border-radius:12px;padding:12px 6px;font-size:13px;font-weight:600;cursor:pointer}
93   .gbtn:active{transform:translateY(1px)}
94   .ball{position:absolute;right:6px;top:44%;width:46px;height:46px;border-radius:50%;
95     background:radial-gradient(circle at 35% 30%,#5fb0ff,#1f5fb8 70%);color:#fff;font-weight:800;font-size:13px;
96     display:flex;align-items:center;justify-content:center;cursor:pointer;z-index:20;
97     box-shadow:0 6px 18px rgba(31,95,184,.55),0 0 0 4px rgba(77,163,255,.12);user-select:none}
98   .ball:active{transform:scale(.96)}
99 
100   /* ---------- 面板 ---------- */
101   .panel{position:absolute;right:8px;top:104px;width:318px;max-height:660px;z-index:30;
102     background:rgba(16,21,31,.97);border:1px solid #27364b;border-radius:16px;display:flex;flex-direction:column;
103     box-shadow:0 18px 50px rgba(0,0,0,.6);overflow:hidden;backdrop-filter:blur(8px)}
104   .panel.hidden{display:none}
105   .phead{display:flex;align-items:center;gap:8px;padding:9px 10px;border-bottom:1px solid var(--line);background:#131a27}
106   .dot{width:8px;height:8px;border-radius:50%;background:var(--ok);box-shadow:0 0 8px var(--ok)}
107   .phead .t{font-size:12.5px;font-weight:700;letter-spacing:.4px}
108   .phead .sp{flex:1}
109   .iconbtn{background:transparent;border:1px solid transparent;color:var(--dim);border-radius:8px;width:26px;height:26px;
110     cursor:pointer;font-size:13px}
111   .iconbtn:hover{border-color:var(--line);color:var(--txt)}
112   .tabs{display:flex;border-bottom:1px solid var(--line);background:#111823}
113   .tabs button{flex:1;background:transparent;border:none;color:var(--dim);padding:9px 0;font-size:12.5px;cursor:pointer;
114     border-bottom:2px solid transparent;font-weight:600}
115   .tabs button.on{color:var(--txt);border-bottom-color:var(--accent)}
116   .tabs .cnt{display:inline-block;min-width:16px;padding:0 4px;border-radius:99px;background:#24344a;font-size:10px;color:#b9c9de}
117   .pane{display:none;padding:10px;overflow:auto}
118   .pane.on{display:block}
119   .row{display:flex;gap:8px;margin-bottom:8px;align-items:center}
120   select,input[type=text]{background:#0d131d;border:1px solid var(--line);color:var(--txt);border-radius:9px;
121     padding:8px 9px;font-size:13px;font-family:var(--mono);outline:none;min-width:0}
122   select:focus,input:focus{border-color:#3b6ea8}
123   .grow{flex:1}
124   .lbl{font-size:11px;color:var(--dim);width:44px;flex:0 0 44px}
125   .two{display:flex;gap:8px}
126   .two .btn{padding:10px 8px}
127   .count{display:flex;align-items:center;justify-content:space-between;font-size:12px;color:#b9c9de;margin:8px 0 6px}
128   .count b{color:#fff;font-family:var(--mono);font-size:14px}
129   .list{max-height:210px;overflow:auto;border-top:1px solid var(--line)}
130   .rrow{display:flex;align-items:center;gap:8px;padding:7px 2px;border-bottom:1px solid #1b2433;font-family:var(--mono);font-size:12px}
131   .rrow .a{color:#9ec5f0;flex:1;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
132   .rrow .v{color:#fff}
133   .rrow .pv{color:#5f7391;width:56px;text-align:right}
134   .rrow .add{width:22px;height:22px;border-radius:6px;border:1px solid var(--line);background:#151d2b;color:#9ec5f0;cursor:pointer}
135   .rrow .add:hover{border-color:#3b6ea8}
136   .empty{padding:16px 4px;color:#5f7391;font-size:12px;text-align:center}
137   .arow{border-bottom:1px solid #1b2433;padding:9px 2px}
138   .arow .l1{display:flex;align-items:center;gap:8px}
139   .arow .addr{font-family:var(--mono);font-size:11.5px;color:#9ec5f0}
140   .arow .val{margin-left:auto;font-family:var(--mono);font-size:15px;font-weight:700;color:#fff;cursor:pointer;
141     border-bottom:1px dashed #3b6ea8;padding:0 2px}
142   .arow .l2{display:flex;gap:8px;align-items:center;margin-top:6px}
143   .arow .l2 label{display:flex;align-items:center;gap:5px;font-size:11.5px;color:var(--dim);cursor:pointer}
144   .frozen .val{color:var(--warn)}
145   .hexline{font-family:var(--mono);font-size:11.5px;display:flex;gap:8px;padding:2px 0;white-space:nowrap}
146   .hexline .had{color:#6f8bb0}
147   .hexline .hb{color:#c7d6ea}
148   .hexline .hb.hot{color:#ffb454;font-weight:700}
149   .hexline .ha{color:#4c5f79}
150   .hexhint{font-size:11px;color:var(--dim);margin:6px 0}
151 
152   /* ---------- 浮层（键盘 / 步进器 / 探针） ---------- */
153   .sheet{position:absolute;left:8px;right:8px;bottom:8px;z-index:40;background:#10161f;border:1px solid #2a3a52;
154     border-radius:14px;padding:10px;box-shadow:0 -10px 40px rgba(0,0,0,.6)}
155   .sheet.hidden{display:none}
156   .keys{display:grid;grid-template-columns:repeat(3,1fr);gap:6px}
157   .keys button{padding:12px 0;font-size:16px;font-family:var(--mono);border-radius:10px;border:1px solid var(--line);
158     background:#18202e;color:var(--txt);cursor:pointer}
159   .keys button:active{background:#22304a}
160   .keys button.wide{grid-column:span 2}
161   .sheet .head{display:flex;justify-content:space-between;align-items:center;font-size:12px;color:var(--dim);margin-bottom:8px}
162   .stepper{display:grid;grid-template-columns:repeat(4,1fr);gap:6px}
163   .stepper button{padding:12px 0;font-family:var(--mono);font-size:14px;border-radius:10px;border:1px solid var(--line);
164     background:#18202e;color:var(--txt);cursor:pointer}
165   .stepper button:active{background:#22304a}
166   .stepper .cur{grid-column:span 4;text-align:center;font-family:var(--mono);font-size:25px;font-weight:700;color:#fff;
167     padding:6px 0;border-bottom:1px solid var(--line);margin-bottom:4px}
168   .verdict{font-size:13px;line-height:1.6;color:#cfe0f5}
169   .verdict b{color:#fff}
170   .toast{position:absolute;left:50%;bottom:96px;transform:translateX(-50%) translateY(10px);background:rgba(20,28,40,.96);
171     border:1px solid #2f4258;color:#dfeaf8;padding:9px 14px;border-radius:10px;font-size:12.5px;z-index:70;
172     opacity:0;transition:.2s;pointer-events:none;max-width:300px;text-align:center}
173   .toast.show{opacity:1;transform:translateX(-50%) translateY(0)}
174 
175   /* ---------- 侧栏 ---------- */
176   .side{width:300px;color:var(--dim);font-size:12.5px;line-height:1.7}
177   .side h2{color:#dbe6f6;font-size:15px;margin:0 0 8px}
178   .side ol{padding-left:18px;margin:0 0 14px}
179   .side code{font-family:var(--mono);color:#9ec5f0;background:#0d131d;padding:1px 5px;border-radius:4px}
180   .side .replay{width:100%;margin-top:8px}
181   @media (max-width:780px){
182     body{padding:0;align-items:flex-start}
183     .wrap{flex-direction:column;gap:0}
184     .phone{width:100vw;height:100vh;border-radius:0;box-shadow:none}
185     .side{display:none}
186   }
187 </style>
188 </head>
189 <body>
190 <div class="wrap">
191   <div class="phone">
192     <div class="status"><span>9:41</span><span>▂▄▆ 87%</span></div>
193     <div class="viewport">
194 
195       <!-- ===== Patcher ===== -->
196       <section class="view" id="v-patcher">
197         <div class="appbar">
198           <div class="logo"><span>CE</span>2APK</div>
199           <div class="sub">注入式内存修改 · 手机端打包器</div>
200         </div>
201         <div class="pbody" id="pbody"></div>
202       </section>
203 
204       <!-- ===== Game ===== -->
205       <section class="view hidden" id="v-game">
206         <div class="game">
207           <div class="hud">
208             <div class="hud-item"><span class="k">金币</span><span class="v" id="hudGold">100</span></div>
209             <div class="hud-item"><span class="k">HP</span><span class="v" id="hudHp">100</span></div>
210             <div class="hud-item"><span class="k">关卡</span><span class="v">1-1</span></div>
211           </div>
212           <div class="hint" id="hint">点右侧悬浮球打开面板</div>
213           <div class="sprite"></div>
214           <div class="actions">
215             <button class="gbtn" data-act="spend">花钱 -10</button>
216             <button class="gbtn" data-act="hurt">受伤 -10</button>
217             <button class="gbtn" data-act="heal">治疗 +10</button>
218           </div>
219         </div>
220 
221         <div class="ball" id="ball">CE</div>
222 
223         <!-- 面板 -->
224         <div class="panel hidden" id="panel">
225           <div class="phead">
226             <span class="dot"></span><span class="t">CE2APK</span><span class="sp"></span>
227             <button class="iconbtn" id="btnEye" title="穿透态（不吃触摸）">👁</button>
228             <button class="iconbtn" id="btnClose" title="收起">—</button>
229           </div>
230           <div class="tabs">
231             <button data-tab="search" class="on">搜索</button>
232             <button data-tab="addr">地址 <span class="cnt" id="addrCount">0</span></button>
233             <button data-tab="mem">内存</button>
234           </div>
235 
236           <!-- 搜索页 -->
237           <div class="pane on" id="pane-search">
238             <div class="row">
239               <span class="lbl">扫描</span>
240               <select id="selScan" class="grow">
241                 <option value="exact">精确值</option>
242                 <option value="unknown">未知初始值</option>
243                 <option value="changed">变化（再次）</option>
244                 <option value="same">未变（再次）</option>
245                 <option value="up">变大（再次）</option>
246                 <option value="down">变小（再次）</option>
247               </select>
248             </div>
249             <div class="row">
250               <span class="lbl">数值</span>
251               <input id="valInput" type="text" class="grow" value="100" readonly placeholder="点这里输入">
252               <button class="btn small" id="btnRadix" title="输入进制：十进制 / 十六进制">0x</button>
253             </div>
254             <div class="row">
255               <span class="lbl">类型</span>
256               <select id="selType" class="grow">
257                 <option value="i32">i32</option>
258                 <option value="i16">i16</option>
259                 <option value="i8">i8</option>
260                 <option value="f32">f32</option>
261                 <option value="bytes">Bytes(hex)</option>
262               </select>
263               <span class="lbl" style="width:auto">对齐</span>
264               <select id="selAlign">
265                 <option value="4">4</option>
266                 <option value="2">2</option>
267                 <option value="1">1</option>
268               </select>
269             </div>
270             <div class="two">
271               <button class="btn primary" id="btnFirst">首次搜索</button>
272               <button class="btn" id="btnNext" disabled>再次搜索</button>
273             </div>
274             <div class="count">
275               <span id="cntText">尚未搜索</span>
276               <button class="btn small ghost" id="btnUndo">撤销</button>
277             </div>
278             <div class="list" id="resList"><div class="empty">输入数值，点击「首次搜索」</div></div>
279           </div>
280 
281           <!-- 地址页 -->
282           <div class="pane" id="pane-addr">
283             <div class="list" id="addrList" style="max-height:420px"><div class="empty">还没有地址，先搜一个数值</div></div>
284           </div>
285 
286           <!-- 内存页 -->
287           <div class="pane" id="pane-mem">
288             <div class="row">
289               <span class="lbl">地址</span>
290               <input id="hexAddr" type="text" class="grow" value="5234A8C8">
291               <button class="btn small" id="btnHexGo">跳转</button>
292             </div>
293             <div class="hexhint">橙色 = 落在 1..0x100 的小整数（疑似 ID 字段）</div>
294             <div id="hexView" style="font-size:11px"></div>
295           </div>
296         </div>
297 
298         <!-- 键盘 -->
299         <div class="sheet hidden" id="keypad">
300           <div class="head"><span id="kpTitle">输入数值</span><span id="kpVal">100</span></div>
301           <div class="keys" id="kpKeys"></div>
302         </div>
303 
304         <!-- 步进器 -->
305         <div class="sheet hidden" id="stepper">
306           <div class="head"><span id="stAddr">0x…</span><span id="stTip">点 +/- 立即写入</span></div>
307           <div class="stepper">
308             <div class="cur" id="stCur">0</div>
309             <button data-d="-10">-10</button><button data-d="-1">-1</button>
310             <button data-d="1">+1</button><button data-d="10">+10</button>
311             <button class="btn ghost" id="stRestore" style="grid-column:span 2;padding:11px 0">还原原值</button>
312             <button class="btn primary" id="stClose" style="grid-column:span 2;padding:11px 0">完成</button>
313           </div>
314         </div>
315 
316         <!-- 探针 -->
317         <div class="sheet hidden" id="probeSheet">
318           <div class="head"><span>探针</span><span id="prAddr">0x…</span></div>
319           <div class="verdict" id="prVerdict"></div>
320           <div class="two" style="margin-top:10px">
321             <button class="btn" id="prClose">关闭</button>
322             <button class="btn primary" id="prFollow">用恢复值再搜</button>
323           </div>
324         </div>
325 
326         <div class="toast" id="toast"></div>
327       </section>
328 
329     </div>
330   </div>
331 
332   <aside class="side">
333     <h2>这是什么的原型</h2>
334     <p>对应 <code>docs/</code> 里那套需求的手机端交互：<b>打包器</b> + <b>游戏内悬浮面板</b>。</p>
335     <ol>
336       <li>选一个 APK，看体检报告</li>
337       <li>点「开始打包」，看 10 步流水线</li>
338       <li>Shizuku 安装并启动 → 进入游戏</li>
339       <li>点右侧悬浮球打开面板</li>
340       <li>搜 <code>100</code> → 回游戏点「花钱 -10」→ 再搜 <code>90</code> → 收敛到 1 条</li>
341       <li>点 ＋ 加入地址表 → 点数值用步进器改 → 看游戏里的金币变</li>
342       <li>勾「冻结」试试游戏里再花钱</li>
343       <li>点「探针」看判定结论（HP 那条会给 clamp）</li>
344     </ol>
345     <button class="btn replay" id="btnReplay">重置原型</button>
346   </aside>
347 </div>
348 
349 <script>
350 (function(){
351   'use strict';
352   const $  = s => document.querySelector(s);
353   const $$ = s => Array.from(document.querySelectorAll(s));
354 
355   /* =========================================================
356      模拟内存：word(4 字节) 表；地址 0x5234A000 起 6000 个槽
357      ========================================================= */
358   function mulberry32(a){
359     return function(){
360       a |= 0; a = a + 0x6D2B79F5 | 0;
361       let t = Math.imul(a ^ a >>> 15, 1 | a);
362       t = t + Math.imul(t ^ t >>> 7, 61 | t) ^ t;
363       return ((t ^ t >>> 14) >>> 0) / 4294967296;
364     };
365   }

hook: PostModelRequest
hook: PreToolUse
hook: PostModelRequest Completed
hook: PreToolUse Completed
exec
"C:\\Program Files\\PowerShell\\7\\pwsh.exe" -Command "python -B -X utf8 -c \"from pathlib import Path as P; l=P('prototype/index.html').read_text('utf8').splitlines();print('\\n'.join(str(i+1)+' '+l[i] for i in range(365,1064))); \"" in D:\my\ce2apk
 succeeded in 118ms:
366   const BASE = 0x5234A000, SLOTS = 6000;
367   const GOLD  = 0x5234A8C8;
368   const HP    = 0x5234C120;
369   const MAXHP = 0x5234C124;
370   const PRICE = 0x5234D0B0;
371   const STOCK = 0x5234D0B4;
372 
373   const MEM = new Map();
374   (function seed(){
375     const rnd = mulberry32(20240101);
376     for (let i = 0; i < SLOTS; i++) MEM.set(BASE + i*4, Math.floor(rnd()*1000));
377     MEM.set(GOLD, 100); MEM.set(HP, 100); MEM.set(MAXHP, 100);
378     MEM.set(PRICE, 500); MEM.set(STOCK, 3);
379   })();
380 
381   const hex = a => '0x' + (a >>> 0).toString(16).toUpperCase().padStart(8,'0');
382 
383   function readByte(a){
384     const base = a & ~3;
385     const w = MEM.get(base) || 0;
386     return (w >>> ((a & 3) * 8)) & 0xFF;
387   }
388   function writeByte(a, b){
389     const base = a & ~3;
390     const w = MEM.get(base) || 0;
391     const sh = (a & 3) * 8;
392     MEM.set(base, ((w & ~(0xFF << sh)) | ((b & 0xFF) << sh)) >>> 0);
393   }
394   function readU(a, size){
395     let v = 0;
396     for (let i = 0; i < size; i++) v += readByte(a+i) * Math.pow(256, i);
397     return v;
398   }
399   function writeU(a, size, v){
400     v = Math.max(0, Math.floor(v));
401     for (let i = 0; i < size; i++) writeByte(a+i, Math.floor(v / Math.pow(256,i)) & 0xFF);
402   }
403   const _dv = new DataView(new ArrayBuffer(4));
404   function wordToFloat(w){ _dv.setUint32(0, w >>> 0, true); return _dv.getFloat32(0, true); }
405   const TSIZE = { i32:4, i16:2, i8:1, f32:4 };
406   function readVal(addr, type){
407     if (type === 'f32') return wordToFloat(readU(addr, 4));
408     return readU(addr, TSIZE[type]);
409   }
410   function writeVal(addr, type, v){
411     if (type === 'f32') { _dv.setFloat32(0, v, true); writeU(addr,4,_dv.getUint32(0,true)); }
412     else writeU(addr, TSIZE[type], v);
413   }
414 
415   /* ---- Bytes 类型：十六进制字节序列，支持 ?? 通配 ---- */
416   function bhex(b){ return b.toString(16).padStart(2,'0').toUpperCase(); }
417   function readBytesHex(addr, len){
418     const out = [];
419     for (let i = 0; i < len; i++) out.push(bhex(readByte(addr + i)));
420     return out.join(' ');
421   }
422   function parseBytePattern(str){
423     const parts = String(str).trim().toUpperCase().split(/\s+/).filter(Boolean);
424     if (!parts.length) return null;
425     const pat = [], mask = [];
426     for (const t of parts){
427       if (t === '??' || t === '?'){ pat.push(0); mask.push(0); }
428       else {
429         if (!/^[0-9A-F]{1,2}$/.test(t)) return null;
430         pat.push(parseInt(t, 16)); mask.push(1);
431       }
432     }
433     return { pat, mask, len: pat.length };
434   }
435   function matchBytes(addr, p){
436     for (let i = 0; i < p.len; i++) if (p.mask[i] && readByte(addr + i) !== p.pat[i]) return false;
437     return true;
438   }
439   function writeBytesHex(addr, str){
440     const p = parseBytePattern(str);
441     if (!p) return false;
442     for (let i = 0; i < p.len; i++) if (p.mask[i]) writeByte(addr + i, p.pat[i]);
443     return true;
444   }
445   /* 地址表统一读写入口：数值类型 / bytes */
446   function entryVal(e){
447     return e.type === 'bytes' ? readBytesHex(e.addr, e.len) : readVal(e.addr, e.type);
448   }
449   function entryWrite(e, v){
450     if (e.type === 'bytes') return writeBytesHex(e.addr, v);
451     writeVal(e.addr, e.type, v); return true;
452   }
453 
454   /* =========================================================
455      Patcher
456      ========================================================= */
457   const APKS = [
458     { name:'PPSSPP 1.17.6.apk', pkg:'org.ppsspp.ppsspp', ok:true,
459       info:{ minSdk:24, abi:'arm64-v8a, armeabi-v7a', dex:3, extract:'false', sig:'9E 1C 77 … 3A' } },
460     { name:'MyBoy! 2.0.6.apk', pkg:'com.fastemulator.gba', ok:true,
461       info:{ minSdk:21, abi:'arm64-v8a', dex:2, extract:'false', sig:'4B 02 F5 … 1C' } },
462     { name:'某游戏盒子（加固）.apk', pkg:'com.xxx.gamebox', ok:false,
463       reason:'检测到加固壳类 com.stub.StubApp —— 不支持' }
464   ];
465   const BUILD_STEPS = [
466     '解析 AndroidManifest.xml（AXML）',
467     '体检：minSdk 24 · arm64-v8a · 3 dex · extractNativeLibs=false',
468     '修改 &lt;application android:name&gt; → com.ce2apk.Boot',
469     '生成 Bootstrap dex（dexlib2，1 个类）',
470     '写入 classes4.dex（预编译载荷 UI + 扫描桥）',
471     '写入 lib/arm64-v8a/libutil.so（STORED · 4K 对齐）',
472     '重写 ZIP（214 个原始条目原样保留）',
473     'zipalign',
474     'apksigner sign（v1 + v2 + v3）',
475     '静态自检：manifest · dex · ABI · 签名'
476   ];
477   const INSTALL_LOG = [
478     '$ pm uninstall org.ppsspp.ppsspp',
479     '  Success',
480     '$ pm install -r /data/local/tmp/ppsspp-patched.apk',
481     '  Success',
482     '$ monkey -p org.ppsspp.ppsspp -c android.intent.category.LAUNCHER 1',
483     '$ logcat -d -t 50 | grep CE2APK',
484     '  [CE2APK][boot] so_loaded',
485     '  [CE2APK][boot] panel_attached'
486   ];
487 
488   const pbody = $('#pbody');
489   let picked = null, buildTimer = null, installTimer = null;
490 
491   function renderPatcher(){
492     clearTimeout(buildTimer); clearTimeout(installTimer);
493 
494     if (!picked){
495       pbody.innerHTML = `
496         <div class="card">
497           <h3>选择目标 APK</h3>
498           <div class="filepick" id="fpick">
499             ${APKS.map((a,i)=>`
500               <div class="file" data-i="${i}">
501                 <div>
502                   <div class="n">${a.name}</div>
503                   <div class="p">${a.pkg}</div>
504                 </div>
505                 <span class="badge ${a.ok?'ok':'bad'}">${a.ok?'可注入':'阻断'}</span>
506               </div>`).join('')}
507           </div>
508         </div>
509         <div class="card" style="color:var(--dim);font-size:12.5px">
510           流程：体检 → 改 manifest → 塞 dex/so → 重写 ZIP → 对齐 → 签名 → Shizuku 安装 → 自检
511         </div>`;
512       $$('#fpick .file').forEach(el => el.addEventListener('click', () => {
513         picked = APKS[+el.dataset.i];
514         renderPatcher();
515       }));
516       return;
517     }
518 
519     if (!picked.ok){
520       pbody.innerHTML = `
521         <div class="card">
522           <h3>体检 <span class="badge bad">失败</span></h3>
523           <div class="kv"><span class="k">文件</span><span class="v">${picked.name}</span></div>
524           <div class="kv"><span class="k">包名</span><span class="v">${picked.pkg}</span></div>
525           <div class="kv"><span class="k">原因</span><span class="v" style="color:var(--bad)">${picked.reason}</span></div>
526           <div style="margin-top:12px"><button class="btn" id="btnBack">换一个 APK</button></div>
527         </div>`;
528       $('#btnBack').onclick = () => { picked = null; renderPatcher(); };
529       return;
530     }
531 
532     pbody.innerHTML = `
533       <div class="card">
534         <h3>体检报告 <span class="badge ok">通过</span></h3>
535         <div class="kv"><span class="k">文件</span><span class="v">${picked.name}</span></div>
536         <div class="kv"><span class="k">包名</span><span class="v">${picked.pkg}</span></div>
537         <div class="kv"><span class="k">application@name</span><span class="v">（无）→ 走静态 Bootstrap</span></div>
538         <div class="kv"><span class="k">minSdk / targetSdk</span><span class="v">${picked.info.minSdk} / 34</span></div>
539         <div class="kv"><span class="k">ABI</span><span class="v">${picked.info.abi}</span></div>
540         <div class="kv"><span class="k">dex</span><span class="v">${picked.info.dex} 个（新增 classes4.dex）</span></div>
541         <div class="kv"><span class="k">extractNativeLibs</span><span class="v">${picked.info.extract}</span></div>
542         <div class="kv"><span class="k">签名</span><span class="v">${picked.info.sig} · 非 debug</span></div>
543         <div style="margin-top:12px"><button class="btn primary" id="btnBuild">开始打包</button></div>
544       </div>
545       <div class="card hidden" id="buildCard">
546         <h3>打包中…</h3>
547         <ul class="steps" id="stepList"></ul>
548       </div>
549       <div class="card hidden" id="installCard">
550         <h3>安装与启动（Shizuku）</h3>
551         <div class="console" id="instLog"></div>
552         <div style="margin-top:10px"><button class="btn primary" id="btnEnter" disabled>进入游戏</button></div>
553       </div>
554 
555       <div class="card" style="color:var(--dim);font-size:12px">
556         提示：补丁包与原始包签名不同，首次安装需卸载原版（存档会丢，需提前在模拟器里导出存档）。
557       </div>`;
558 
559     $('#btnBuild').onclick = startBuild;
560   }
561 
562   function startBuild(){
563     $('#btnBuild').disabled = true;
564     const card = $('#buildCard'); card.classList.remove('hidden');
565     const ul = $('#stepList');
566     ul.innerHTML = BUILD_STEPS.map((s,i)=>`<li id="st${i}"><span class="ico">○</span><span>${s}</span></li>`).join('');
567     let i = 0;
568     const tick = () => {
569       if (i > 0){ const p = $('#st'+(i-1)); p.classList.remove('run'); p.classList.add('done'); p.querySelector('.ico').textContent = '✓'; }
570       if (i >= BUILD_STEPS.length){ startInstall(); return; }
571       const cur = $('#st'+i); cur.classList.add('run'); cur.querySelector('.ico').textContent = '⟳';
572       i++; buildTimer = setTimeout(tick, 180 + Math.random()*120);
573     };
574     tick();
575   }
576 
577   function startInstall(){
578     const card = $('#installCard'); card.classList.remove('hidden');
579     const log = $('#instLog');
580     let i = 0;
581     const tick = () => {
582       if (i >= INSTALL_LOG.length){ $('#btnEnter').disabled = false; return; }
583       log.textContent += (i ? '\n' : '') + INSTALL_LOG[i];
584       log.scrollTop = log.scrollHeight;
585       i++; installTimer = setTimeout(tick, 220);
586     };
587     tick();
588     $('#btnEnter').onclick = enterGame;
589   }
590 
591   /* =========================================================
592      搜素引擎（模拟）
593      ========================================================= */
594   const S = { cand: [], hasScan: false, undo: null, lastType: 'i32', lastAlign: 4 };
595   const addrEntries = [];
596   let freezeTimer = null;
597 
598   function toast(msg, ms=1600){
599     const t = $('#toast'); t.textContent = msg; t.classList.add('show');
600     clearTimeout(t._t); t._t = setTimeout(()=>t.classList.remove('show'), ms);
601   }
602 
603   let radix = 'dec';                       // 'dec' | 'hex'（只影响数值输入，不影响类型）
604   function inputMode(){ return $('#selType').value === 'bytes' ? 'bytes' : radix; }
605   function scanValue(){
606     const s = $('#valInput').value.trim();
607     if (s === '') return null;
608     if (inputMode() === 'hex'){
609       const n = parseInt(s.replace(/^0x/i, ''), 16);
610       return Number.isFinite(n) ? n : null;
611     }
612     const n = Number(s);
613     return Number.isFinite(n) ? n : null;
614   }
615 
616   function firstScan(){
617     const type = $('#selType').value, align = +$('#selAlign').value;
618     const mode = $('#selScan').value;
619     if (mode !== 'exact' && mode !== 'unknown'){
620       toast('首次搜索只能用「精确值」或「未知初始值」'); return;
621     }
622     S.undo = S.hasScan ? { cand: S.cand.map(c=>({...c})), hasScan:true } : null;
623 
624     /* Bytes：字节序列匹配，逐字节偏移，不要求对齐 */
625     if (type === 'bytes'){
626       const p = parseBytePattern($('#valInput').value);
627       if (!p){ toast('字节格式：64 00 00 00 或 ?? ?? 0F 27'); return; }
628       const res = [];
629       const end = BASE + SLOTS * 4 - p.len;
630       for (let a = BASE; a <= end; a++){
631         if (matchBytes(a, p)){
632           const cur = readBytesHex(a, p.len);
633           res.push({ addr: a, prev: cur, cur, len: p.len });
634         }
635       }
636       S.cand = res; S.hasScan = true; S.lastType = type; S.lastAlign = 1;
637       renderResults();
638       toast('字节序列搜索完成 · ' + res.length + ' 个命中');
639       return;
640     }
641 
642     const res = [];
643     for (const addr of MEM.keys()){
644       if (addr % align !== 0) continue;
645       if (mode === 'exact'){
646         const v = scanValue();
647         if (v === null){ toast('先输入数值'); return; }
648         if (readVal(addr, type) === v) res.push({ addr, prev:v, cur:v });
649       } else {
650         res.push({ addr, prev:null, cur:readVal(addr,type) });
651       }
652     }
653     S.cand = res; S.hasScan = true;
654     S.lastType = type; S.lastAlign = align;
655     renderResults();
656     if (mode === 'unknown') toast('已建立基线，去游戏里让数值变化，再选「变化」搜一次');
657   }
658 
659   function nextScan(){
660     if (!S.hasScan){ toast('先做一次首次搜索'); return; }
661     const type = $('#selType').value;
662     const mode = $('#selScan').value;
663     if (mode === 'unknown'){ toast('「未知初始值」只能用于首次搜索'); return; }
664 
665     if (type === 'bytes'){
666       const p = parseBytePattern($('#valInput').value);
667       if (!p){ toast('字节格式：64 00 00 00 或 ?? ?? 0F 27'); return; }
668       S.undo = { cand: S.cand.map(c=>({...c})), hasScan:true };
669       S.cand = S.cand.filter(c => matchBytes(c.addr, p))
670                      .map(c => ({ addr: c.addr, prev: c.cur, cur: readBytesHex(c.addr, p.len), len: p.len }));
671       renderResults();
672       return;
673     }
674 
675     S.undo = { cand: S.cand.map(c=>({...c})), hasScan:true };
676     const v = scanValue();
677     const out = [];
678     for (const c of S.cand){
679       const cur = readVal(c.addr, type);
680       let keep = false;
681       switch(mode){
682         case 'exact':   keep = (v !== null && cur === v); break;
683         case 'changed': keep = (cur !== c.cur); break;
684         case 'same':    keep = (cur === c.cur); break;
685         case 'up':      keep = (cur > c.cur); break;
686         case 'down':    keep = (cur < c.cur); break;
687       }
688       if (keep) out.push({ addr:c.addr, prev:c.cur, cur });
689     }
690     S.cand = out;
691     renderResults();
692   }
693 
694   function undoScan(){
695     if (!S.undo){ toast('没有可撤销的扫描'); return; }
696     S.cand = S.undo.cand; S.hasScan = S.undo.hasScan; S.undo = null;
697     renderResults(); toast('已撤销上一次扫描');
698   }
699 
700   function renderResults(){
701     const list = $('#resList');
702     $('#cntText').innerHTML = S.hasScan
703       ? `找到 <b>${S.cand.length.toLocaleString()}</b> 个`
704       : '尚未搜索';
705     $('#btnNext').disabled = !S.hasScan;
706     if (!S.hasScan){ list.innerHTML = '<div class="empty">输入数值，点击「首次搜索」</div>'; return; }
707     if (S.cand.length === 0){ list.innerHTML = '<div class="empty">0 个命中 —— 换个数，或撤销上一步</div>'; return; }
708     const shown = S.cand.slice(0, 80);
709     list.innerHTML = shown.map(c=>`
710       <div class="rrow">
711         <span class="a">${hex(c.addr)}</span>
712         <span class="v">${fmt(c.cur)}</span>
713         <span class="pv">${c.prev===null?'—':fmt(c.prev)}</span>
714         <button class="add" data-addr="${c.addr}" title="加入地址表">＋</button>
715       </div>`).join('')
716       + (S.cand.length > shown.length ? `<div class="empty">… 还有 ${S.cand.length - shown.length} 条</div>` : '');
717     list.querySelectorAll('.add').forEach(b => b.onclick = () => addAddr(+b.dataset.addr));
718   }
719 
720   function fmt(v){
721     if (typeof v !== 'number') return String(v);
722     return Number.isInteger(v) ? v.toLocaleString() : v.toFixed(3);
723   }
724 
725   /* =========================================================
726      地址表
727      ========================================================= */
728   function addAddr(addr){
729     if (addrEntries.some(e=>e.addr===addr)){ toast('已在地址表里'); return; }
730     const type = $('#selType').value;
731     const pat = type === 'bytes' ? parseBytePattern($('#valInput').value) : null;
732     const e = { addr, type, len: pat ? pat.len : 0, frozen: false, freezeVal: null, original: null };
733     e.original = entryVal(e);
734     addrEntries.push(e);
735     switchTab('addr');
736     renderAddr();
737     toast('已加入地址表');
738   }
739 
740   function renderAddr(){
741     $('#addrCount').textContent = addrEntries.length;
742     const box = $('#addrList');
743     if (!addrEntries.length){ box.innerHTML = '<div class="empty">还没有地址，先搜一个数值</div>'; return; }
744     box.innerHTML = addrEntries.map((e,i)=>{
745       const cur = entryVal(e);
746       return `
747       <div class="arow ${e.frozen?'frozen':''}" data-i="${i}">
748         <div class="l1">
749           <span class="addr">${hex(e.addr)}</span>
750           <span class="val" data-v="${i}">${fmt(cur)}</span>
751         </div>
752         <div class="l2">
753           <label><input type="checkbox" data-f="${i}" ${e.frozen?'checked':''}> 冻结</label>
754           <button class="btn small ghost" data-p="${i}">探针</button>
755           <button class="btn small ghost" data-r="${i}">移除</button>
756           <span style="margin-left:auto;color:#5f7391;font-size:11px">${e.type}</span>
757         </div>
758       </div>`;
759     }).join('');
760 
761     box.querySelectorAll('.val').forEach(el => el.onclick = () => openEntryEditor(+el.dataset.v));
762     box.querySelectorAll('[data-f]').forEach(el => el.onchange = () => {
763       const e = addrEntries[+el.dataset.f];
764       e.frozen = el.checked;
765       if (e.frozen){ e.freezeVal = entryVal(e); toast('已冻结（每 100ms 回写）'); }
766       else toast('已取消冻结');
767       renderAddr();
768     });
769     box.querySelectorAll('[data-p]').forEach(el => el.onclick = () => probe(+el.dataset.p));
770     box.querySelectorAll('[data-r]').forEach(el => el.onclick = () => {
771       addrEntries.splice(+el.dataset.r,1); renderAddr();
772     });
773   }
774 
775   /* 冻结：每 100ms 回写 */
776   freezeTimer = setInterval(() => {
777     let dirty = false;
778     for (const e of addrEntries){
779       if (e.frozen && e.freezeVal !== null){
780         const cur = entryVal(e);
781         if (cur !== e.freezeVal){ entryWrite(e, e.freezeVal); dirty = true; }
782       }
783     }
784     if (dirty) renderHud();
785   }, 100);
786 
787   /* 实时刷新地址表数值（只改文本，避免重建 DOM 造成点击丢失） */
788   function refreshAddrValues(){
789     const box = $('#addrList');
790     if (!box) return;
791     box.querySelectorAll('.arow').forEach(row => {
792       const i = +row.dataset.i;
793       const e = addrEntries[i];
794       if (!e) return;
795       const v = row.querySelector('.val');
796       if (v) v.textContent = fmt(entryVal(e));
797       row.classList.toggle('frozen', !!e.frozen);
798     });
799   }
800   setInterval(() => {
801     if ($('#pane-addr').classList.contains('on')) refreshAddrValues();
802     renderHud();
803   }, 300);
804 
805   /* =========================================================
806      步进器
807      ========================================================= */
808   function openEntryEditor(i){
809     const e = addrEntries[i];
810     if (e.type === 'bytes'){
811       openKeypad('bytes', entryVal(e), v => {
812         const old = entryVal(e);
813         if (!writeBytesHex(e.addr, v)){ toast('字节格式：64 00 00 00 或 ?? ?? 0F 27'); return; }
814         if (e.frozen) e.freezeVal = entryVal(e);
815         renderAddr(); renderHud();
816         toast('已写入 ' + v + '（原 ' + old + '）');
817       });
818       return;
819     }
820     openStepper(i);
821   }
822 
823   let stepIdx = -1;
824   function openStepper(i){
825     stepIdx = i;
826     const e = addrEntries[i];
827     $('#stAddr').textContent = hex(e.addr);
828     $('#stCur').textContent = fmt(entryVal(e));
829     $('#stepper').classList.remove('hidden');
830   }
831   function stepBy(d){
832     if (stepIdx < 0) return;
833     const e = addrEntries[stepIdx];
834     const v = readVal(e.addr, e.type) + d;
835     entryWrite(e, v);
836     if (e.frozen) e.freezeVal = entryVal(e);
837     $('#stCur').textContent = fmt(entryVal(e));
838     renderHud(); renderAddr();
839   }
840 
841   /* =========================================================
842      探针
843      ========================================================= */
844   function probe(i){
845     const e = addrEntries[i];
846     const v = entryVal(e);
847     const isHp = e.addr === HP;
848     let html, follow = v;
849     if (isHp){
850       html = `<b>观测</b>：写入哨兵后，约 16.7ms 周期恢复为非原值。<br>
851               <b>可能原因</b>：被限制（clamp），恢复值 = <b>${v}</b>（疑似上限）。<br>
852               <b>建议</b>：用 ${v} 再搜一轮，找上限字段。`;
853       $('#prFollow').style.display = '';
854     } else if (e.frozen){
855       html = `<b>观测</b>：已冻结，值为 <b>${v}</b>（由冻结线程每 100ms 回写）。<br>
856               <b>说明</b>：冻结先于探针判定，建议先取消冻结再探针。`;
857       $('#prFollow').style.display = 'none';
858     } else {
859       html = `<b>观测</b>：写入哨兵后 2 秒内未观察到恢复。<br>
860               <b>结论</b>：稳定，可直接修改。<br>
861               <b>注</b>：探针只给出现象与可能原因，不排除更长时间的延迟写入。`;
862       $('#prFollow').style.display = 'none';
863     }
864     $('#prAddr').textContent = hex(e.addr);
865     $('#prVerdict').innerHTML = html;
866     $('#prFollow').onclick = () => {
867       $('#valInput').value = String(follow);
868       $('#selScan').value = 'exact';
869       $('#prClose').click();
870       firstScan();
871     };
872     $('#probeSheet').classList.remove('hidden');
873   }
874 
875   /* =========================================================
876      Hex 视图
877      ========================================================= */
878   let hexBase = GOLD;
879   function renderHex(){
880     const box = $('#hexView');
881     const start = (hexBase & ~0xF) - 48;
882     let out = '';
883     for (let row = 0; row < 14; row++){
884       const a = start + row*8;
885       let bs = '', as = '';
886       for (let i = 0; i < 8; i++){
887         const b = readByte(a+i);
888         const word = readU((a+i) & ~3, 4);
889         const hot = (word >= 1 && word <= 0x100 && ((a+i) & ~3) >= BASE && ((a+i) & ~3) <= BASE + SLOTS*4);
890         bs += `<span class="hb${hot?' hot':''}">${b.toString(16).padStart(2,'0')}</span> `;
891         as += (b >= 32 && b < 127) ? String.fromCharCode(b) : '.';
892       }
893       out += `<div class="hexline"><span class="had">${hex(a).slice(2)}</span><span>${bs}</span><span class="ha">${as}</span></div>`;
894     }
895     box.innerHTML = out;
896   }
897 
898   /* =========================================================
899      键盘
900      ========================================================= */
901   let kpBuf = '', kpMode = 'dec', kpCb = null;
902 
903   function renderKeys(mode){
904     const k = $('#kpKeys');
905     if (mode === 'dec'){
906       k.innerHTML = ['1','2','3','4','5','6','7','8','9','0'].map(x=>`<button data-k="${x}">${x}</button>`).join('')
907         + '<button data-k="clr">C</button><button data-k="del">⌫</button>'
908         + '<button data-k="ok" class="wide">确定</button><button data-k="cancel">取消</button>';
909     } else {
910       const hex = ['1','2','3','4','5','6','7','8','9','A','B','C','D','E','F','0'];
911       k.innerHTML = hex.map(x=>`<button data-k="${x}">${x}</button>`).join('')
912         + (mode === 'bytes' ? '<button data-k="sp">空格</button><button data-k="qq">??</button>' : '')
913         + '<button data-k="clr">C</button><button data-k="del">⌫</button>'
914         + '<button data-k="ok" class="wide">确定</button><button data-k="cancel">取消</button>';
915     }
916   }
917 
918   function openKeypad(mode, initial, cb){
919     kpMode = mode; kpCb = cb; kpBuf = initial || '';
920     renderKeys(mode);
921     $('#kpTitle').textContent = mode === 'dec' ? '输入数值（十进制）'
922                               : mode === 'hex' ? '输入数值（十六进制）'
923                               : '输入字节序列（十六进制，?? 通配）';
924     $('#kpVal').textContent = kpBuf || '(空)';
925     $('#keypad').classList.remove('hidden');
926   }
927 
928   function kpPress(k){
929     if (k === 'cancel'){ $('#keypad').classList.add('hidden'); return; }
930     if (k === 'ok'){
931       if (!kpBuf.trim()){ toast('还没输入'); return; }
932       const v = kpBuf.trim();
933       $('#keypad').classList.add('hidden');
934       if (kpCb) kpCb(v);
935       return;
936     }
937     if (k === 'del') kpBuf = kpBuf.slice(0, -1);
938     else if (k === 'clr') kpBuf = '';
939     else if (k === 'sp'){ if (kpBuf && !kpBuf.endsWith(' ')) kpBuf += ' '; }
940     else if (k === 'qq'){ if (kpBuf && !kpBuf.endsWith(' ')) kpBuf += ' '; kpBuf += '??'; }
941     else if (kpMode === 'dec'){ if (kpBuf.length < 10) kpBuf += k; }
942     else { if (kpBuf.length < 48) kpBuf += k; }
943     $('#kpVal').textContent = kpBuf || '(空)';
944   }
945 
946   /* =========================================================
947      视图 / 事件绑定
948      ========================================================= */
949   function switchTab(name){
950     $$('.tabs button').forEach(b => b.classList.toggle('on', b.dataset.tab === name));
951     $$('.pane').forEach(p => p.classList.toggle('on', p.id === 'pane-' + name));
952     if (name === 'addr') renderAddr();
953     if (name === 'mem') renderHex();
954   }
955 
956   function renderHud(){
957     $('#hudGold').textContent = fmt(readU(GOLD,4));
958     $('#hudHp').textContent = fmt(readU(HP,4));
959   }
960 
961   function enterGame(){
962     $('#v-patcher').classList.add('hidden');
963     $('#v-game').classList.remove('hidden');
964     renderHud();
965     setTimeout(()=>toast('已进入游戏 · 点右侧 CE 悬浮球', 2200), 300);
966   }
967 
968   function bind(){
969     $('#btnFirst').onclick = firstScan;
970     $('#btnNext').onclick  = nextScan;
971     $('#btnUndo').onclick  = undoScan;
972     $('#valInput').onclick = () => {
973       openKeypad(inputMode(), $('#valInput').value, v => { $('#valInput').value = v; });
974     };
975     $('#btnRadix').onclick = () => {
976       if ($('#selType').value === 'bytes'){ toast('Bytes 类型固定为十六进制字节序列'); return; }
977       radix = radix === 'hex' ? 'dec' : 'hex';
978       $('#btnRadix').textContent = radix === 'hex' ? '0x ✓' : '0x';
979       $('#btnRadix').classList.toggle('primary', radix === 'hex');
980       const cur = $('#valInput').value.trim();
981       if (/^[0-9A-Fa-f]+$/.test(cur)){
982         $('#valInput').value = radix === 'hex'
983           ? Number(cur).toString(16).toUpperCase()
984           : String(parseInt(cur, 16) || 0);
985       }
986       toast(radix === 'hex' ? '输入进制：十六进制（按 0x 解析）' : '输入进制：十进制');
987     };
988     $('#selType').onchange = () => {
989       const t = $('#selType').value;
990       const b = $('#btnRadix');
991       if (t === 'bytes'){
992         b.textContent = 'BYTES'; b.classList.add('primary');
993         $('#valInput').value = '64 00 00 00';
994       } else {
995         b.textContent = radix === 'hex' ? '0x ✓' : '0x';
996         b.classList.toggle('primary', radix === 'hex');
997         if (/\s/.test($('#valInput').value)) $('#valInput').value = '100';
998       }
999       if (S.hasScan) toast('类型已改变，建议重新首次搜索');
1000     };
1001 
1002     $$('.tabs button').forEach(b => b.onclick = () => switchTab(b.dataset.tab));
1003 
1004     $('#ball').onclick = () => { $('#panel').classList.remove('hidden'); $('#ball').style.display = 'none'; $('#hint').style.display = 'none'; };
1005     $('#btnClose').onclick = () => { $('#panel').classList.add('hidden'); $('#ball').style.display = 'flex'; $('#hint').style.display = ''; };
1006     $('#btnEye').onclick = () => {
1007       const p = $('#panel');
1008       p.style.pointerEvents = (p.style.pointerEvents === 'none') ? '' : 'none';
1009       p.style.opacity = (p.style.opacity === '0.45') ? '' : '0.45';
1010       toast(p.style.pointerEvents === 'none' ? '穿透态：面板可见但不吃触摸' : '已恢复可交互');
1011     };
1012 
1013     $$('.gbtn').forEach(b => b.onclick = () => {
1014       const act = b.dataset.act;
1015       if (act === 'spend'){ writeU(GOLD,4, Math.max(0, readU(GOLD,4)-10)); }
1016       if (act === 'hurt'){  writeU(HP,4, Math.max(0, readU(HP,4)-10)); }
1017       if (act === 'heal'){  writeU(HP,4, Math.min(readU(MAXHP,4), readU(HP,4)+10)); }
1018       renderHud();
1019       if (S.hasScan) renderResults();
1020     });
1021 
1022     $('#kpKeys').addEventListener('click', ev => {
1023       const b = ev.target.closest('button[data-k]');
1024       if (b) kpPress(b.dataset.k);
1025     });
1026     $$('#stepper .stepper button[data-d]').forEach(b => b.onclick = () => stepBy(+b.dataset.d));
1027     $('#stClose').onclick = () => { $('#stepper').classList.add('hidden'); stepIdx = -1; };
1028     $('#stRestore').onclick = () => {
1029       if (stepIdx < 0) return;
1030       const e = addrEntries[stepIdx];
1031       entryWrite(e, e.original);
1032       $('#stCur').textContent = fmt(e.original);
1033       renderHud(); renderAddr();
1034       toast('已还原为加入地址表时的原值');
1035     };
1036     $('#prClose').onclick = () => $('#probeSheet').classList.add('hidden');
1037     $('#btnHexGo').onclick = () => {
1038       const v = parseInt($('#hexAddr').value.replace(/^0x/i,''), 16);
1039       if (!Number.isFinite(v)) { toast('地址格式不对'); return; }
1040       hexBase = v; renderHex();
1041     };
1042     $('#btnReplay').onclick = () => location.reload();
1043   }
1044 
1045   /* 提示语随阶段变化 */
1046   let hintStage = 0;
1047   function updateHint(){
1048     const h = $('#hint');
1049     if (!S.hasScan){ h.textContent = '① 打开面板 → 输入 100 → 点「首次搜索」'; }
1050     else if (S.cand.length > 1){ h.textContent = '② 回游戏点「花钱 -10」，再回面板搜 90（选「精确值」）'; }
1051     else if (S.cand.length === 1){ h.textContent = '③ 只剩 1 条 → 点 ＋ 加入地址表 → 点数值用步进器改'; }
1052     else { h.textContent = '命中 0 条 —— 换个值，或撤销上一步'; }
1053   }
1054   setInterval(updateHint, 400);
1055 
1056   /* 启动 */
1057   renderPatcher();
1058   bind();
1059   renderHud();
1060   updateHint();
1061 })();
1062 </script>
1063 </body>
1064 </html>

hook: PreToolUse
hook: PostModelRequest
hook: PostModelRequest Completed
hook: PreToolUse Completed
exec
"C:\\Program Files\\PowerShell\\7\\pwsh.exe" -Command "python -B -X utf8 -c \"from pathlib import Path as P; l=P('prototype/index.html').read_text('utf8').splitlines();print('\\n'.join(str(i+1)+' '+l[i] for i in range(0,0))); s=next(P('docs').glob('03-*')).read_text('utf8');print(s[s.find('### 3.6'):][:1200]);print(P('prototype/README.md').read_text('utf8')[:1350])\"" in D:\my\ce2apk
 succeeded in 116ms:

### 3.6 UI 与交互（F-701 ~ F-713）

| 编号 | 优先级 | 需求 |
|---|---|---|
| F-701 | P0 | 悬浮球三态：球态（≈48dp，贴边可拖）/ 面板态 / 穿透态（不接收触摸） |
| F-702 | P0 | 三页签：搜索 / 地址 / 内存（地址页带条目数角标） |
| F-703 | P0 | 全部 View 代码构建，无资源文件 |
| F-704 | P0 | 自绘键盘三模式：十进制（0-9）/ 十六进制数值（0-9 A-F）/ 字节序列（0-9 A-F + 空格 + `??`）；不依赖系统输入法。Bytes 类型与数值十六进制输入共用十六进制键盘，但语义不同 |
| F-705 | P0 | 搜索页控件状态机：扫描类型驱动输入框可用性与语义、按钮可用性 |
| F-706 | P0 | 结果列表列：地址 / 当前值 / 上次值；命中计数醒目显示 |
| F-707 | P0 | 地址表列：描述 / 地址 / 类型 / 当前值（实时）/ 冻结勾选 |
| F-708 | P0 | 步进器：点击值弹出，±1 / ±10 / 长按连续步进 |
| F-709 | P0 | 撤销与还原：撤销上一轮扫描；逐条还原写入前原值 |
| F-710 | P0 | 实时刷新：地址表当前值 100 ms 刷新一次 |
| F-711 | P0 | 适配：横屏、`WindowInsets` 变化、沉浸模式、配置变化、前后台切换隐藏面板 |
| F-712 | P1 | 设置：默认类型 / 对齐 / 刷新率 / 扫描范围，持久化于独立 prefs 文件（如 `cheat_panel.xml`） |
| F-713 | P0 | 错误提示：所有失败路径给出可读原因，不静默 |

**布局草图**

```
① 搜索页
┌──────────────────────────────┐
│ 扫描类型 [ 未知初始值      ▾ ] │
│ 数值     [              ] □0x │
│ 类型 [ i32 ▾ ]  对齐 [ 4 ▾ ]  │
│ [   首次搜索  ] [ 再次搜索 ]   │
│ 找到 8,388,608 个      [撤销] │
├──────────────────────────────┤
│ 0x5234A8C8  100  100  [＋]    │
│ 0x5234C120  100  100  [＋]    │
└──────────────────────────────┘

② 地址页
┌──────────────────────────────┐
│ 金币      0x5234A8C8  i32  1,234 │
│                      
# 交互原型（HTML）

单文件、零依赖。直接用浏览器打开 `index.html` 即可（Chrome / Edge / Safari 都行；手机浏览器也能开）。

## 它模拟了什么

对应 `docs/` 里的两份需求：

| 原型里 | 对应文档 |
|---|---|
| 选 APK → 体检报告 → 10 步打包流水线 → Shizuku 安装/启动 | `02-Patcher-注入打包器.md` |
| 游戏内悬浮球 → 面板（搜索 / 地址 / 内存 三页签） | `03-Payload-载荷.md` |
| 自绘数字键盘、步进器、探针、冻结、撤销 | `03-Payload-载荷.md` F-7xx / F-5xx |
| hex 视图 + 小整数高亮 | `03-Payload-载荷.md` F-4xx |

## 演示路线

1. 点列表里的 `PPSSPP 1.17.6.apk` → 看体检报告（`application@name` 为空 → 走静态 Bootstrap）
   - 也可以点最后那个 ios 加固包，看「阻断」长什么样
2. 点「开始打包」→ 10 步流水线跑完 → 自动 `pm uninstall / pm install / monkey / logcat`
3. 点「进入游戏」
4. 点右侧 `CE` 悬浮球 → 打开面板
5. 「数值」框点一下 → 自绘键盘输入 `100` → 「首次搜索」→ 看到命中若干条
6. 关掉面板，点游戏里的「花钱 -10」→ 金币变 90
7. 回面板，数值改成 `90` → 「再次搜索」→ 收敛到 `0x5234A8C8` 一条
8. 点那行的 `＋` → 自动切到「地址」页
9. 点数值 → 步进器 → `+10` 三次 → 回看游戏里的金币变 120
10. 勾「冻结」，再点游戏里的「花钱 -10」→ 金币不变（被回写）
11. 点「探针」→ 看到结论（HP 那条会给出 clamp 提示）
12. 切到「内存」页 → hex 视图，橙色是 1..0x100 的小整数
13. 试十六进制：点数值框右边的 `0x` → 输入框自动变 `64`（=100）→ 首次搜索，命中数一样
14. 试 Bytes：类型选 `Bytes(hex)` → 输入框变 `64 00 00 00` → 搜索；花钱后再填 `5A 00 00 00` 再次搜索 → 收敛到金币地址

## 三种「十六进制」别搞混

| | 是什么 | 界面上的位置 |
|---|---|---|
| **输入进制** | 输入框里的字按几进制解析（`100` vs `64`） | 数值框右边的 `0x` 开关 |
| **数值类型** | 读几个字节、怎么解释（i8/i16/i32/i64/f32） | 「类型」下拉 |
| **Bytes 类型** | 原始**字节序列**，逐字节匹配、可用 `??` 通配、不要求对齐 | 「类型」下拉里的 `Bytes(hex)` |

- `i32` + `0x ✓` + 输入 `64` → 找值等于 100 的 32 位整数
- `Bytes(hex)` + 输入 `64 

codex
# CE2APK 手机端交互原型 · 挑刺评审

**总体结论：原型能演示预先安排好的成功路径，但还不能证明它是一款可靠、顺手的手机端内存修改器。**

最大的问题是，用户很难确定自己正在操作哪一轮搜索结果、哪个地址、哪个类型，以及一次修改究竟有没有真正生效。对于一个直接修改内存的工具，这些问题比界面美观重要得多。

我通读了 `prototype/index.html` 全部 1064 行，包括 CSS、DOM、JS，并对照了 F-701～F-713、S1～S4 和 README 演示路线。以下为静态代码评审，未进行真机触控测试，未修改任何文件。

严重度按实际使用后果划分。

| 级别 | 判定标准 | 数量 |
|---|---|---:|
| P0 | 可能改错数据、丢失操作状态、无法恢复，或核心场景无法完成 | 7 |
| P1 | 主流程明显受阻、反馈失真、操作成本过高 | 8 |
| P2 | 信息组织、可读性及体验上的缺陷 | 2 |

---

## 一、误操作与数据安全

### 01.【P0】穿透态是单程票，进去之后出不来

**问题**

点击眼睛进入穿透态后，整个面板停止接收触摸，包括负责退出穿透态的眼睛按钮。与此同时，悬浮球已经被隐藏。

用户看到一个半透明面板，能看见按钮，却无法点击任何按钮。尝试点击时，触摸还可能落到游戏上。

**依据**

- L1004：打开面板时将 `#ball` 设为 `display:none`。
- L1006–1011：`#btnEye` 将整个 `#panel` 设置为 `pointerEvents = 'none'`。
- L227–228：眼睛和收起按钮均位于 `#panel` 内部。
- 违反 F-701 的三态交互要求。

**具体改法**

- 将退出穿透的控制点移到 `#panel` 外部。
- 进入穿透态后恢复悬浮球，显示明确的「恢复操作」图标。
- 穿透态隐藏可点击样式，避免用户误以为按钮仍然可以操作。
- 穿透期间禁止打开编辑器，进入前关闭已有浮层。

---

### 02.【P0】编辑器没有隔离背景操作，可能把 A 地址的修改写到 B 地址

**问题**

这是整个原型里最危险的交互缺陷之一。

步进器记录的是数组下标。打开步进器后，背景地址表仍然可以操作。

例如：

1. 地址表依次有金币、HP、商品价格。
2. 打开金币的步进器。
3. 在背景地址表移除金币。
4. 点击步进器 `+10`。

步进器标题仍显示金币地址，但数组下标 0 已经变成 HP。实际修改的是 HP。

如果删除的是最后一个条目，还可能直接触发 JS 异常。

**依据**

- L153–155：`.sheet` 只是一个底部绝对定位浮层，没有遮罩和背景交互隔离。
- L770–772：移除操作直接执行 `addrEntries.splice()`。
- L823–838：`openStepper()` 保存 `stepIdx`，`stepBy()` 重新按下标取地址。
- L1028–1034：还原操作同样依赖 `stepIdx`。

**具体改法**

- 编辑会话绑定稳定的条目 ID，同时保存地址、类型、长度。
- 编辑期间禁止背景地址表的删除、切换和其他写入操作。
- 写入前再次校验目标条目是否存在、地址和类型是否一致。
- 如果目标已失效，立即关闭编辑器并显示「地址已移除，未执行写入」。

---

### 03.【P0】搜索结果没有绑定搜索类型，用户可以用另一种类型加入地址表

**问题**

搜索结果属于产生它的那一轮搜索，但当前实现允许用户在搜索完成后随意改变类型，然后把旧结果按新类型加入地址表。

例如，先用 `i8` 搜到一个地址，切换为 `i32`，再点击旧结果的 `＋`。用户原本找到的是一个字节，现在可能写入四个字节，连相邻字段一起修改。

切换到 Bytes 后，甚至连写入长度都由当前输入框重新决定。

**依据**

- L594：`S.lastType`、`S.lastAlign` 已经存在。
- L659–691：`nextScan()` 读取当前 `#selType`，没有检查原候选集类型。
- L728–733：`addAddr()` 从当前控件读取类型和字节长度。
- L988–1000：类型变化只弹一句「建议重新首次搜索」。
- 涉及 F-705、F-707。

**具体改法**

- 每轮结果保存独立的类型、对齐、范围和字节长度。
- `addAddr()` 只读取结果自身的元数据。
- 已有候选集时切换类型，提供「开始新搜索」和「取消」。
- 需要重新解释类型时，放到地址详情中单独操作，并展示修改前后的字节范围。

---

### 04.【P0】还原原值的语义错误，而且冻结会把还原结果覆盖掉

**问题**

当前「还原原值」保存的是加入地址表那一刻的值。S4 需要还原的是写入之前的值。

例如：

- 加入地址表时金币为 100。
- 游戏正常消费后变成 90。
- 使用步进器修改为 110。
- 点击还原，实际恢复到 100，平白多了 10。

更严重的是冻结状态下还原，界面提示还原成功，100ms 后又会被写回冻结值。

Bytes 编辑则根本没有还原入口。

**依据**

- L733：`e.original = entryVal(e)` 在加入地址表时执行。
- L775–785：冻结定时器每 100ms 回写 `freezeVal`。
- L836：步进修改会同步更新冻结值。
- L1028–1034：还原没有更新 `freezeVal`。
- L810–818：Bytes 编辑直接写入，没有还原操作。
- 违反 F-709、S4。

**具体改法**

- 首次实际写入之前记录原始字节快照。
- 同一轮连续步进共用一个修改前快照。
- 分开提供「撤销本次修改」和「恢复加入时的值」，后者可以放进更多菜单。
- 冻结状态下还原时明确提供「解除冻结并还原」。
- 所有还原操作必须读回验证，验证失败不能提示成功。

---

### 05.【P0】写入没有真正的确认和取消路径，Bytes 还能越过原字段长度

**问题**

步进器里的「完成」看起来像提交，实际上每次点击都已经写入。用户根本没有取消本轮修改的机会。

Bytes 的风险更大。搜索四字节序列后，编辑时可以输入八字节，当前逻辑会把后面四字节也一起覆盖。

数值越界也会产生意外结果。例如 `i8` 的 255 点击 `+1`，实际结果会变成 0。

**依据**

- L306–312：步进器只有还原和完成。
- L831–839：`stepBy()` 直接写入。
- L439–443：`writeBytesHex()` 按新输入长度逐字节写入。
- L811–816：没有校验 `e.len`。
- L399–402：`writeU()` 对负数钳制，对高位直接截断。
- L1027：完成按钮只负责隐藏浮层。

**具体改法**

- 默认进入预览编辑，展示 `90 → 110`，提供「取消」「写入一次」。
- 保留即时步进模式，但要求用户明确开启，并提供随时撤销。
- Bytes 默认锁定原长度，超长输入直接阻止提交。
- 数值输入按类型校验上下界，禁止静默截断。
- 写入按钮显示实际目标，例如「写入 110 · i32 · 4 字节」。

---

### 06.【P0】撤销只恢复候选数组，恢复不了搜索现场

**问题**

当前撤销无法恢复上一轮的搜索类型、比较条件、输入值、进制和对齐方式。

用户撤销后，眼前显示的是旧结果和新条件的混合状态。再点一次搜索，候选集可能彻底跑偏。

此外，非法的首次搜索也可能提前覆盖已有的撤销记录。

**依据**

- L594：`S.undo` 只有一个槽位。
- L622：`firstScan()` 在完成输入合法性检查之前就覆盖 `S.undo`。
- L668、675：撤销快照只保存 `cand` 和 `hasScan`。
- L694–698：`undoScan()` 没有恢复任何搜索条件。
- L706：即使没有可撤销记录，撤销按钮仍然可点。
- 涉及 F-709。

**具体改法**

- 将每次成功扫描保存为完整快照，包含条件、候选集和比较基线。
- 校验成功且扫描完成后才提交历史记录。
- 将按钮改为「撤销扫描」，与写入撤销明确区分。
- 无历史时置灰。
- 建议提供有限层级的重做，撤销后执行新搜索才清空重做分支。

重做属于体验增强，F-709 本身只明确要求撤销上一轮。

---

### 07.【P0】S2 商店换商品整条流程实际上走不通

**问题**

原型虽然预置了库存和价格，也提供 Hex 视图，但无法完成需求里的商店换商品。

- 没有购买商品的操作。
- 库存不会从 3 变成 2。
- 没有可验证的 itemId 字段。
- 地址表不能直接跳转到对应内存位置。
- Hex 视图只能看，无法选择字段和编辑。

橙色高亮给人一种已经能够识别商品 ID 的错觉，实际上只是在标记部分小整数。

**依据**

- L214–218：游戏只有花钱、受伤、治疗。
- L370–378：定义了 `PRICE`、`STOCK`，没有相应商品交互。
- L878–896：`renderHex()` 只生成静态 HTML。
- L888–890：高亮使用四字节对齐后的 `word`，无法准确表达偏移 −2 的字段。
- L1013–1020：没有库存变化逻辑。
- 对应 PRD S2。

**具体改法**

- 增加一个最小商店场景，提供购买和重新进入商店。
- 地址行提供「查看附近内存」。
- Hex 视图突出当前地址，显示相对偏移，如 `−02`、`+04`。
- 支持点击字节选择字段，查看不同类型解释，再进入编辑确认。
- 修改后立即在商店中体现商品变化，并能验证重进恢复。

---

## 二、搜索流程与状态反馈

### 08.【P1】搜索页没有真正的状态机，非法操作全靠用户试错

**问题**

目前几乎所有控件一直处于可操作状态。

例如：

- 尚未首次搜索，可以选择「变大」。
- 选择「未知初始值」，仍然可以输入数值。
- 搜索结果为 0，「再次搜索」依然可用。
- Bytes 模式下选择「变化」，实际仍按字节匹配执行。
- 建立未知值基线后，比较模式仍停留在「未知初始值」。

S3 用户必须自己理解工具内部规则才能继续。

**依据**

- L240–268：搜索类型和其他控件没有联动。
- L619–621、663：点击之后才检查模式是否合法。
- L665–672：Bytes 分支忽略变化、变大、变小等比较语义。
- L705：再次搜索仅取决于 `S.hasScan`。
- L968–1000：没有 `#selScan` 的状态更新处理。
- 违反 F-705。

**具体改法**

建立统一的 `renderSearchState()`，至少落实以下状态表。

| 状态 | 数值输入 | 主要按钮 | 次要操作 |
|---|---|---|---|
| 尚未搜索 | 精确值时启用 | 首次搜索 | 未知初始值 |
| 已建立基线 | 默认禁用 | 搜索变化 | 变大、变小、未变 |
| 有候选集 | 按比较条件启用 | 再次搜索 | 新搜索、撤销扫描 |
| 0 个命中 | 禁用继续过滤 | 撤销扫描 | 新搜索 |
| 扫描中 | 锁定 | 取消扫描 | 显示进度 |
| Bytes | 字节输入 | 字节匹配 | 隐藏未实现的比较条件 |

---

### 09.【P1】结果列表中的「当前值」其实是旧值，「上次值」也不可信

**问题**

按照 README 操作，首次搜索 100，游戏消费后金币变为 90。重新打开面板，结果行仍然显示 100。

这是因为重新渲染了旧候选数据，没有重新读取内存。

此外，首次精确搜索直接把当前值同时写入上次值，用户看到两个完全相同的数字，却没有列标题解释它们的含义。

地址表承诺的实时刷新也没有达到要求。

**依据**

- L648：首次搜索设置 `prev:v, cur:v`。
- L709–714：结果行直接显示 `c.cur`、`c.prev`。
- L1019：游戏值变化后调用 `renderResults()`，没有刷新候选值。
- L788–803：地址表刷新周期为 300ms。
- F-706、F-710 要求结果列明确，地址表每 100ms 刷新。

**具体改法**

- 增加固定列标题「地址 / 当前 / 上轮」。
- 首次搜索的上轮值显示 `—`。
- 分开保存实时值和扫描基线，实时读取不得污染下一轮比较依据。
- 只刷新可见结果行，变化时短暂高亮。
- 地址表刷新默认恢复为 100ms。

---

### 10.【P1】扫描范围不可见，对齐选项甚至没有产生应有的效果

**问题**

用户选了 `i8 + 对齐1`，会自然认为扫描了全部字节。但当前模拟内存的键都是四字节对齐的，数值搜索只遍历这些键。

同一块 24,000 字节的模拟内存，选择 `i8 + 对齐1`，实际仍然只检查 6,000 个起始位置。

用户搜不到时，无法判断是数值不对、范围不对，还是工具根本没扫那个位置。

同时，扫描没有进行中、取消、耗时或失败状态。

**依据**

- L366、376：模拟内存以四字节为单位建立。
- L643–644：`firstScan()` 遍历 `MEM.keys()`。
- L264–268：界面提供对齐 4、2、1。
- L616–657：同步执行扫描，没有可见的运行状态。
- F-712 的扫描范围设置尚未体现。

**具体改法**

- 在搜索页常驻一行摘要，例如 `模拟内存 · 23.4 KiB · i32 · 对齐4`。
- 点击摘要展开范围、类型、对齐等高级设置。
- 按实际对齐步长遍历合法起始地址。
- 扫描时显示进度、已扫描大小和取消操作。
- 扫描取消或失败后保留上一轮有效候选集。

---

### 11.【P1】0 命中、结果过多和输入错误都缺少真正的恢复路径

**问题**

0 命中提示用户「换个数」，但继续再次搜索仍然是在空候选集上过滤，永远都是 0。

结果超过 80 条时，只告诉用户还有多少条，没有办法浏览剩余结果。

输入错误大多由短暂 Toast 承担；Bytes 编辑时，键盘甚至会在验证之前关闭。

**依据**

- L598–601：Toast 默认仅显示 1600ms。
- L675–690：精确搜索输入无效时可能直接产生空结果。
- L707–716：0 命中只显示文字，列表硬截断 80 条。
- L930–935：键盘先关闭，再执行回调。
- L1038–1040：地址使用宽松的 `parseInt()`，没有范围验证。
- 涉及 F-713。

**具体改法**

- 0 命中直接提供「撤销本轮」「重新搜索」两个操作。
- 结果多时显示「已显示 80 / 6,000」，支持继续加载或虚拟滚动。
- 输入校验失败时保留键盘和输入内容，在字段旁显示原因。
- 地址格式和范围分别校验，越界时明确标为不可读取，不能用零值冒充有效数据。

---

### 12.【P1】自绘键盘的默认行为会让用户第一步就输错

**问题**

README 要求点击输入框输入 `100`。输入框已经预填了 `100`，键盘打开后又继承原内容，直接按 `100` 会得到 `100100`。

十六进制键盘还有两个都叫 `C` 的按键，一个输入十六进制 C，一个清空全部内容。

此外，提供了 `f32` 类型，却无法输入小数点和负号。内存跳转输入框又会调用系统输入法。

**依据**

- L251：`#valInput` 默认值为 `100`。
- L910–914：十六进制数字 C 与清空键 C 同名。
- L918–925、941–942：继承原缓冲区并追加字符。
- L905–908：十进制键盘没有小数点和负号。
- L290：`#hexAddr` 是普通可编辑输入框。
- 涉及 F-704。

**具体改法**

- 打开键盘时默认全选，首次数字输入替换原值。
- 清空键明确写「清空」或 `AC`，避免与十六进制 C 冲突。
- `f32` 模式增加小数点和正负号。
- Bytes 自动按两个十六进制字符分组。
- 地址跳转复用自绘十六进制键盘。

---

## 三、手机单手操作与布局

### 13.【P1】318px 面板在 390px 屏幕上已经接近全屏，横屏适配基本缺失

**问题**

面板占手机宽度约 **81.5%**，右侧留 8px，左侧只剩 64px。它又不能拖动、调整高度或切换停靠方向。

用户需要一边观察游戏，一边修改数值时，只能反复收起和打开。

横屏更严重。以 844×390 为例，宽度超过 780px 后会触发桌面布局，固定高度 844px 的手机外壳重新出现。

**依据**

- L22–29：`.phone` 固定为 390×844，视口裁剪内容。
- L94–98：悬浮球只有固定位置。
- L101–103：面板固定 `top:104px; width:318px; max-height:660px`。
- L181–186：唯一响应式条件是 `max-width:780px`。
- L1004–1005：只有打开与收起，没有拖动逻辑。
- 违反 F-701、F-711。

**具体改法**

- 竖屏默认底部半屏面板，支持向上展开和向下收起。
- 增加只显示当前地址、数值和步进键的迷你编辑条。
- 横屏使用左右可切换的侧边面板，高度基于可用视口计算。
- 悬浮球支持贴边拖动并记忆相对位置。
- 处理安全区、动态视口高度以及前后台切换时的浮层关闭。

---

### 14.【P1】关键按钮过小，而且最容易误触的按钮挨得最近

**问题**

原型在视觉上很精致，但部分交互尺寸明显是鼠标逻辑。

| 控件 | 当前尺寸 | 风险 |
|---|---:|---|
| 结果行 `＋` | 22×22px | 加错地址 |
| 穿透、收起 | 26×26px | 想收起却进入穿透 |
| 地址值 | 约 22px 高，宽度随数字变化 | 数值越短越难点 |
| 冻结勾选 | 浏览器默认尺寸 | 误开启持续写入 |
| 数字键 | 约 44px 高 | 基本可用，紧凑布局仍需验证 |

**依据**

L109–110、134、140–143、156–164、227–228。

**具体改法**

- 关键控件热区至少按 44～48px 设计，图标本身可以保持小尺寸。
- 搜索结果整行支持选中，加入按钮保留独立热区。
- 穿透与收起之间增加距离，并提供可辨认的状态文字。
- 数值区域设置固定最小宽高。
- 将破坏性操作「移除」放入更多菜单，避免与冻结、探针并排争抢空间。

---

### 15.【P1】冻结是持续写入行为，收起面板后却没有任何持久提示

**问题**

用户冻结金币后收起面板，悬浮球仍然只显示 `CE`。过一段时间发现游戏消费异常，很可能已经忘记工具仍在持续回写。

地址角标也只统计地址总数，无法区分收藏了几个地址、正在冻结几个地址。

探针逻辑还存在冲突。冻结 HP 后点击探针，仍优先显示 clamp 判断。

**依据**

- L221：`#ball` 固定显示 `CE`。
- L741：`#addrCount` 只显示地址条目数。
- L765：冻结反馈仅有一次 Toast。
- L775–785：冻结持续执行。
- L849–857：`isHp` 判断优先于 `e.frozen`。

**具体改法**

- 悬浮球显示冻结数量，例如 `❄ 2`，同时改变边框状态。
- 面板顶部持久显示「冻结中 2 项 · 全部解除」。
- 冻结行明确区分当前值和冻结目标。
- 探针检测前先检查冻结冲突。
- 一次性编辑默认不冻结，退出编辑时保留明确的持续写入提示。

---

## 四、信息密度与产品定位

### 16.【P2】地址表缺少描述，结果页缺少列标题，用户只能靠记忆识别地址

**问题**

金币、HP、最大 HP 都可能是 100。加入地址表后，只剩几个相似的十六进制地址和相同数字。

用户需要记住 `0x5234A8C8` 是金币、`0x5234C120` 是 HP。过几分钟，谁还记得？

结果页也缺少列标题，地址还可能因为长数值或 Bytes 被省略。

**依据**

- L130–134：地址允许省略，上一轮值固定宽度 56px。
- L709–715：结果行没有表头。
- L732：地址条目没有描述字段。
- L747–757：地址表只显示地址、值、类型、冻结及操作。
- L720–723：浮点值统一保留三位小数，极小值可能全部显示为 `0.000`。
- F-707 明确要求描述列。

**具体改法**

地址行改为两层信息。

```text
金币                         9,999
0x5234A8C8 · i32          □ 冻结   ⋯
```

- 支持加入时命名及后续重命名。
- 当前数值使用高对比度等宽数字。
- 地址至少保留足够辨认的尾部，不要把差异部分截掉。
- Bytes 独立换行，浮点数根据量级切换科学计数法。
- 加入后的反馈允许立即撤销，避免误加。

---

### 17.【P2】主路径围绕「收藏地址并长期管理」，偏离了「手改一次就退」

**问题**

S1 要求把金币从 90 改成 9999。

当前用户必须先加入地址表、自动跳页、点击数值，再使用步进器。原型既没有直接输入目标值，也没有实现长按连续步进。

从 90 改到 9999，按照当前按钮组合，至少需要 **992 次点击**，即 991 次 `+10` 和 1 次 `-1`。

README 用 `+10` 三次改成 120，恰好绕开了这个问题。

同时，搜索页始终展示类型、对齐、进制等高级控件，真正高频的「再次搜索」和「改一次」反而没有得到优先照顾。

**依据**

- L237–279：搜索页所有配置默认展开。
- L309–312：只有四个步进按钮。
- L728–737：加入地址后强制切换到地址页。
- L1026：仅绑定 `onclick`，没有长按处理。
- 对应 F-708、S1、S4。

**具体改法**

唯一命中后，直接提供以下操作。

```text
找到 1 个结果

0x5234A8C8 · i32
上轮 100 → 当前 90

[ 改一次 ]    [ 加入地址表 ]
```

点击「改一次」后提供目标值输入和微调。

```text
当前 90          目标 9999

[ -10 ] [ -1 ] [ +1 ] [ +10 ]

[ 取消 ]       [ 写入并收起 ]
```

- 允许直接输入目标值。
- 步进器支持长按连续调整，松手立即停止。
- 写入成功后提供短期撤销入口。
- 搜索页将类型、对齐、范围折叠为一行摘要。
- 只有用户主动选择管理地址时，才需要进入地址页。

---

# 如果只改 5 条

按实际风险和主场景收益排序。

| 优先级 | 对应问题 | 必须完成的改动 | 验收标准 |
|---|---|---|---|
| 1 | #02、#03 | **绑定编辑目标和搜索类型** | 删除其他条目、切换类型、撤销扫描后，绝不会写错地址或长度 |
| 2 | #04、#05 | **建立可取消、可验证、可还原的写入流程** | 写入前可取消，写入后可恢复，冻结不会覆盖还原结果 |
| 3 | #01、#15 | **修复穿透死锁，持续显示冻结状态** | 任意状态都能单手恢复操作，收起后仍能识别持续写入 |
| 4 | #06、#08、#09 | **重做搜索状态机和扫描历史** | S3 可以自然完成，撤销后状态完整一致，当前值和上轮值可信 |
| 5 | #13、#17 | **打通单手「搜到 → 改一次 → 收起」路径** | S1 从 90 改到 9999 无需收藏地址、无需反复步进，横竖屏均可操作 |

**最终建议：暂缓增加更多高级功能，先把一次修改做得足够可靠。**

这款产品最有价值的体验应该是，用户找到一个值，清楚知道自己要改什么，改完立刻回到游戏，发现改错了还能恢复。现在的原型距离这个目标，主要差在操作状态的一致性、写入安全性和主路径的简洁性。
hook: PostModelRequest
hook: PostModelRequest Completed
2026-12-29T08:15:54.598097Z ERROR codex_mcp::connection_manager: MCP tool call failed during startup server=node_repl tool="turn_ended"
2026-12-29T08:15:54.598166Z ERROR codex_mcp::connection_manager: MCP tool call failed during startup server=node_repl tool="turn_ended"
2026-12-29T08:15:54.598179Z ERROR codex_mcp::connection_manager: MCP tool call failed during startup server=cua_repl (environment local) tool="turn_ended"
tokens used
32,486
# CE2APK 手机端交互原型 · 挑刺评审

**总体结论：原型能演示预先安排好的成功路径，但还不能证明它是一款可靠、顺手的手机端内存修改器。**

最大的问题是，用户很难确定自己正在操作哪一轮搜索结果、哪个地址、哪个类型，以及一次修改究竟有没有真正生效。对于一个直接修改内存的工具，这些问题比界面美观重要得多。

我通读了 `prototype/index.html` 全部 1064 行，包括 CSS、DOM、JS，并对照了 F-701～F-713、S1～S4 和 README 演示路线。以下为静态代码评审，未进行真机触控测试，未修改任何文件。

严重度按实际使用后果划分。

| 级别 | 判定标准 | 数量 |
|---|---|---:|
| P0 | 可能改错数据、丢失操作状态、无法恢复，或核心场景无法完成 | 7 |
| P1 | 主流程明显受阻、反馈失真、操作成本过高 | 8 |
| P2 | 信息组织、可读性及体验上的缺陷 | 2 |

---

## 一、误操作与数据安全

### 01.【P0】穿透态是单程票，进去之后出不来

**问题**

点击眼睛进入穿透态后，整个面板停止接收触摸，包括负责退出穿透态的眼睛按钮。与此同时，悬浮球已经被隐藏。

用户看到一个半透明面板，能看见按钮，却无法点击任何按钮。尝试点击时，触摸还可能落到游戏上。

**依据**

- L1004：打开面板时将 `#ball` 设为 `display:none`。
- L1006–1011：`#btnEye` 将整个 `#panel` 设置为 `pointerEvents = 'none'`。
- L227–228：眼睛和收起按钮均位于 `#panel` 内部。
- 违反 F-701 的三态交互要求。

**具体改法**

- 将退出穿透的控制点移到 `#panel` 外部。
- 进入穿透态后恢复悬浮球，显示明确的「恢复操作」图标。
- 穿透态隐藏可点击样式，避免用户误以为按钮仍然可以操作。
- 穿透期间禁止打开编辑器，进入前关闭已有浮层。

---

### 02.【P0】编辑器没有隔离背景操作，可能把 A 地址的修改写到 B 地址

**问题**

这是整个原型里最危险的交互缺陷之一。

步进器记录的是数组下标。打开步进器后，背景地址表仍然可以操作。

例如：

1. 地址表依次有金币、HP、商品价格。
2. 打开金币的步进器。
3. 在背景地址表移除金币。
4. 点击步进器 `+10`。

步进器标题仍显示金币地址，但数组下标 0 已经变成 HP。实际修改的是 HP。

如果删除的是最后一个条目，还可能直接触发 JS 异常。

**依据**

- L153–155：`.sheet` 只是一个底部绝对定位浮层，没有遮罩和背景交互隔离。
- L770–772：移除操作直接执行 `addrEntries.splice()`。
- L823–838：`openStepper()` 保存 `stepIdx`，`stepBy()` 重新按下标取地址。
- L1028–1034：还原操作同样依赖 `stepIdx`。

**具体改法**

- 编辑会话绑定稳定的条目 ID，同时保存地址、类型、长度。
- 编辑期间禁止背景地址表的删除、切换和其他写入操作。
- 写入前再次校验目标条目是否存在、地址和类型是否一致。
- 如果目标已失效，立即关闭编辑器并显示「地址已移除，未执行写入」。

---

### 03.【P0】搜索结果没有绑定搜索类型，用户可以用另一种类型加入地址表

**问题**

搜索结果属于产生它的那一轮搜索，但当前实现允许用户在搜索完成后随意改变类型，然后把旧结果按新类型加入地址表。

例如，先用 `i8` 搜到一个地址，切换为 `i32`，再点击旧结果的 `＋`。用户原本找到的是一个字节，现在可能写入四个字节，连相邻字段一起修改。

切换到 Bytes 后，甚至连写入长度都由当前输入框重新决定。

**依据**

- L594：`S.lastType`、`S.lastAlign` 已经存在。
- L659–691：`nextScan()` 读取当前 `#selType`，没有检查原候选集类型。
- L728–733：`addAddr()` 从当前控件读取类型和字节长度。
- L988–1000：类型变化只弹一句「建议重新首次搜索」。
- 涉及 F-705、F-707。

**具体改法**

- 每轮结果保存独立的类型、对齐、范围和字节长度。
- `addAddr()` 只读取结果自身的元数据。
- 已有候选集时切换类型，提供「开始新搜索」和「取消」。
- 需要重新解释类型时，放到地址详情中单独操作，并展示修改前后的字节范围。

---

### 04.【P0】还原原值的语义错误，而且冻结会把还原结果覆盖掉

**问题**

当前「还原原值」保存的是加入地址表那一刻的值。S4 需要还原的是写入之前的值。

例如：

- 加入地址表时金币为 100。
- 游戏正常消费后变成 90。
- 使用步进器修改为 110。
- 点击还原，实际恢复到 100，平白多了 10。

更严重的是冻结状态下还原，界面提示还原成功，100ms 后又会被写回冻结值。

Bytes 编辑则根本没有还原入口。

**依据**

- L733：`e.original = entryVal(e)` 在加入地址表时执行。
- L775–785：冻结定时器每 100ms 回写 `freezeVal`。
- L836：步进修改会同步更新冻结值。
- L1028–1034：还原没有更新 `freezeVal`。
- L810–818：Bytes 编辑直接写入，没有还原操作。
- 违反 F-709、S4。

**具体改法**

- 首次实际写入之前记录原始字节快照。
- 同一轮连续步进共用一个修改前快照。
- 分开提供「撤销本次修改」和「恢复加入时的值」，后者可以放进更多菜单。
- 冻结状态下还原时明确提供「解除冻结并还原」。
- 所有还原操作必须读回验证，验证失败不能提示成功。

---

### 05.【P0】写入没有真正的确认和取消路径，Bytes 还能越过原字段长度

**问题**

步进器里的「完成」看起来像提交，实际上每次点击都已经写入。用户根本没有取消本轮修改的机会。

Bytes 的风险更大。搜索四字节序列后，编辑时可以输入八字节，当前逻辑会把后面四字节也一起覆盖。

数值越界也会产生意外结果。例如 `i8` 的 255 点击 `+1`，实际结果会变成 0。

**依据**

- L306–312：步进器只有还原和完成。
- L831–839：`stepBy()` 直接写入。
- L439–443：`writeBytesHex()` 按新输入长度逐字节写入。
- L811–816：没有校验 `e.len`。
- L399–402：`writeU()` 对负数钳制，对高位直接截断。
- L1027：完成按钮只负责隐藏浮层。

**具体改法**

- 默认进入预览编辑，展示 `90 → 110`，提供「取消」「写入一次」。
- 保留即时步进模式，但要求用户明确开启，并提供随时撤销。
- Bytes 默认锁定原长度，超长输入直接阻止提交。
- 数值输入按类型校验上下界，禁止静默截断。
- 写入按钮显示实际目标，例如「写入 110 · i32 · 4 字节」。

---

### 06.【P0】撤销只恢复候选数组，恢复不了搜索现场

**问题**

当前撤销无法恢复上一轮的搜索类型、比较条件、输入值、进制和对齐方式。

用户撤销后，眼前显示的是旧结果和新条件的混合状态。再点一次搜索，候选集可能彻底跑偏。

此外，非法的首次搜索也可能提前覆盖已有的撤销记录。

**依据**

- L594：`S.undo` 只有一个槽位。
- L622：`firstScan()` 在完成输入合法性检查之前就覆盖 `S.undo`。
- L668、675：撤销快照只保存 `cand` 和 `hasScan`。
- L694–698：`undoScan()` 没有恢复任何搜索条件。
- L706：即使没有可撤销记录，撤销按钮仍然可点。
- 涉及 F-709。

**具体改法**

- 将每次成功扫描保存为完整快照，包含条件、候选集和比较基线。
- 校验成功且扫描完成后才提交历史记录。
- 将按钮改为「撤销扫描」，与写入撤销明确区分。
- 无历史时置灰。
- 建议提供有限层级的重做，撤销后执行新搜索才清空重做分支。

重做属于体验增强，F-709 本身只明确要求撤销上一轮。

---

### 07.【P0】S2 商店换商品整条流程实际上走不通

**问题**

原型虽然预置了库存和价格，也提供 Hex 视图，但无法完成需求里的商店换商品。

- 没有购买商品的操作。
- 库存不会从 3 变成 2。
- 没有可验证的 itemId 字段。
- 地址表不能直接跳转到对应内存位置。
- Hex 视图只能看，无法选择字段和编辑。

橙色高亮给人一种已经能够识别商品 ID 的错觉，实际上只是在标记部分小整数。

**依据**

- L214–218：游戏只有花钱、受伤、治疗。
- L370–378：定义了 `PRICE`、`STOCK`，没有相应商品交互。
- L878–896：`renderHex()` 只生成静态 HTML。
- L888–890：高亮使用四字节对齐后的 `word`，无法准确表达偏移 −2 的字段。
- L1013–1020：没有库存变化逻辑。
- 对应 PRD S2。

**具体改法**

- 增加一个最小商店场景，提供购买和重新进入商店。
- 地址行提供「查看附近内存」。
- Hex 视图突出当前地址，显示相对偏移，如 `−02`、`+04`。
- 支持点击字节选择字段，查看不同类型解释，再进入编辑确认。
- 修改后立即在商店中体现商品变化，并能验证重进恢复。

---

## 二、搜索流程与状态反馈

### 08.【P1】搜索页没有真正的状态机，非法操作全靠用户试错

**问题**

目前几乎所有控件一直处于可操作状态。

例如：

- 尚未首次搜索，可以选择「变大」。
- 选择「未知初始值」，仍然可以输入数值。
- 搜索结果为 0，「再次搜索」依然可用。
- Bytes 模式下选择「变化」，实际仍按字节匹配执行。
- 建立未知值基线后，比较模式仍停留在「未知初始值」。

S3 用户必须自己理解工具内部规则才能继续。

**依据**

- L240–268：搜索类型和其他控件没有联动。
- L619–621、663：点击之后才检查模式是否合法。
- L665–672：Bytes 分支忽略变化、变大、变小等比较语义。
- L705：再次搜索仅取决于 `S.hasScan`。
- L968–1000：没有 `#selScan` 的状态更新处理。
- 违反 F-705。

**具体改法**

建立统一的 `renderSearchState()`，至少落实以下状态表。

| 状态 | 数值输入 | 主要按钮 | 次要操作 |
|---|---|---|---|
| 尚未搜索 | 精确值时启用 | 首次搜索 | 未知初始值 |
| 已建立基线 | 默认禁用 | 搜索变化 | 变大、变小、未变 |
| 有候选集 | 按比较条件启用 | 再次搜索 | 新搜索、撤销扫描 |
| 0 个命中 | 禁用继续过滤 | 撤销扫描 | 新搜索 |
| 扫描中 | 锁定 | 取消扫描 | 显示进度 |
| Bytes | 字节输入 | 字节匹配 | 隐藏未实现的比较条件 |

---

### 09.【P1】结果列表中的「当前值」其实是旧值，「上次值」也不可信

**问题**

按照 README 操作，首次搜索 100，游戏消费后金币变为 90。重新打开面板，结果行仍然显示 100。

这是因为重新渲染了旧候选数据，没有重新读取内存。

此外，首次精确搜索直接把当前值同时写入上次值，用户看到两个完全相同的数字，却没有列标题解释它们的含义。

地址表承诺的实时刷新也没有达到要求。

**依据**

- L648：首次搜索设置 `prev:v, cur:v`。
- L709–714：结果行直接显示 `c.cur`、`c.prev`。
- L1019：游戏值变化后调用 `renderResults()`，没有刷新候选值。
- L788–803：地址表刷新周期为 300ms。
- F-706、F-710 要求结果列明确，地址表每 100ms 刷新。

**具体改法**

- 增加固定列标题「地址 / 当前 / 上轮」。
- 首次搜索的上轮值显示 `—`。
- 分开保存实时值和扫描基线，实时读取不得污染下一轮比较依据。
- 只刷新可见结果行，变化时短暂高亮。
- 地址表刷新默认恢复为 100ms。

---

### 10.【P1】扫描范围不可见，对齐选项甚至没有产生应有的效果

**问题**

用户选了 `i8 + 对齐1`，会自然认为扫描了全部字节。但当前模拟内存的键都是四字节对齐的，数值搜索只遍历这些键。

同一块 24,000 字节的模拟内存，选择 `i8 + 对齐1`，实际仍然只检查 6,000 个起始位置。

用户搜不到时，无法判断是数值不对、范围不对，还是工具根本没扫那个位置。

同时，扫描没有进行中、取消、耗时或失败状态。

**依据**

- L366、376：模拟内存以四字节为单位建立。
- L643–644：`firstScan()` 遍历 `MEM.keys()`。
- L264–268：界面提供对齐 4、2、1。
- L616–657：同步执行扫描，没有可见的运行状态。
- F-712 的扫描范围设置尚未体现。

**具体改法**

- 在搜索页常驻一行摘要，例如 `模拟内存 · 23.4 KiB · i32 · 对齐4`。
- 点击摘要展开范围、类型、对齐等高级设置。
- 按实际对齐步长遍历合法起始地址。
- 扫描时显示进度、已扫描大小和取消操作。
- 扫描取消或失败后保留上一轮有效候选集。

---

### 11.【P1】0 命中、结果过多和输入错误都缺少真正的恢复路径

**问题**

0 命中提示用户「换个数」，但继续再次搜索仍然是在空候选集上过滤，永远都是 0。

结果超过 80 条时，只告诉用户还有多少条，没有办法浏览剩余结果。

输入错误大多由短暂 Toast 承担；Bytes 编辑时，键盘甚至会在验证之前关闭。

**依据**

- L598–601：Toast 默认仅显示 1600ms。
- L675–690：精确搜索输入无效时可能直接产生空结果。
- L707–716：0 命中只显示文字，列表硬截断 80 条。
- L930–935：键盘先关闭，再执行回调。
- L1038–1040：地址使用宽松的 `parseInt()`，没有范围验证。
- 涉及 F-713。

**具体改法**

- 0 命中直接提供「撤销本轮」「重新搜索」两个操作。
- 结果多时显示「已显示 80 / 6,000」，支持继续加载或虚拟滚动。
- 输入校验失败时保留键盘和输入内容，在字段旁显示原因。
- 地址格式和范围分别校验，越界时明确标为不可读取，不能用零值冒充有效数据。

---

### 12.【P1】自绘键盘的默认行为会让用户第一步就输错

**问题**

README 要求点击输入框输入 `100`。输入框已经预填了 `100`，键盘打开后又继承原内容，直接按 `100` 会得到 `100100`。

十六进制键盘还有两个都叫 `C` 的按键，一个输入十六进制 C，一个清空全部内容。

此外，提供了 `f32` 类型，却无法输入小数点和负号。内存跳转输入框又会调用系统输入法。

**依据**

- L251：`#valInput` 默认值为 `100`。
- L910–914：十六进制数字 C 与清空键 C 同名。
- L918–925、941–942：继承原缓冲区并追加字符。
- L905–908：十进制键盘没有小数点和负号。
- L290：`#hexAddr` 是普通可编辑输入框。
- 涉及 F-704。

**具体改法**

- 打开键盘时默认全选，首次数字输入替换原值。
- 清空键明确写「清空」或 `AC`，避免与十六进制 C 冲突。
- `f32` 模式增加小数点和正负号。
- Bytes 自动按两个十六进制字符分组。
- 地址跳转复用自绘十六进制键盘。

---

## 三、手机单手操作与布局

### 13.【P1】318px 面板在 390px 屏幕上已经接近全屏，横屏适配基本缺失

**问题**

面板占手机宽度约 **81.5%**，右侧留 8px，左侧只剩 64px。它又不能拖动、调整高度或切换停靠方向。

用户需要一边观察游戏，一边修改数值时，只能反复收起和打开。

横屏更严重。以 844×390 为例，宽度超过 780px 后会触发桌面布局，固定高度 844px 的手机外壳重新出现。

**依据**

- L22–29：`.phone` 固定为 390×844，视口裁剪内容。
- L94–98：悬浮球只有固定位置。
- L101–103：面板固定 `top:104px; width:318px; max-height:660px`。
- L181–186：唯一响应式条件是 `max-width:780px`。
- L1004–1005：只有打开与收起，没有拖动逻辑。
- 违反 F-701、F-711。

**具体改法**

- 竖屏默认底部半屏面板，支持向上展开和向下收起。
- 增加只显示当前地址、数值和步进键的迷你编辑条。
- 横屏使用左右可切换的侧边面板，高度基于可用视口计算。
- 悬浮球支持贴边拖动并记忆相对位置。
- 处理安全区、动态视口高度以及前后台切换时的浮层关闭。

---

### 14.【P1】关键按钮过小，而且最容易误触的按钮挨得最近

**问题**

原型在视觉上很精致，但部分交互尺寸明显是鼠标逻辑。

| 控件 | 当前尺寸 | 风险 |
|---|---:|---|
| 结果行 `＋` | 22×22px | 加错地址 |
| 穿透、收起 | 26×26px | 想收起却进入穿透 |
| 地址值 | 约 22px 高，宽度随数字变化 | 数值越短越难点 |
| 冻结勾选 | 浏览器默认尺寸 | 误开启持续写入 |
| 数字键 | 约 44px 高 | 基本可用，紧凑布局仍需验证 |

**依据**

L109–110、134、140–143、156–164、227–228。

**具体改法**

- 关键控件热区至少按 44～48px 设计，图标本身可以保持小尺寸。
- 搜索结果整行支持选中，加入按钮保留独立热区。
- 穿透与收起之间增加距离，并提供可辨认的状态文字。
- 数值区域设置固定最小宽高。
- 将破坏性操作「移除」放入更多菜单，避免与冻结、探针并排争抢空间。

---

### 15.【P1】冻结是持续写入行为，收起面板后却没有任何持久提示

**问题**

用户冻结金币后收起面板，悬浮球仍然只显示 `CE`。过一段时间发现游戏消费异常，很可能已经忘记工具仍在持续回写。

地址角标也只统计地址总数，无法区分收藏了几个地址、正在冻结几个地址。

探针逻辑还存在冲突。冻结 HP 后点击探针，仍优先显示 clamp 判断。

**依据**

- L221：`#ball` 固定显示 `CE`。
- L741：`#addrCount` 只显示地址条目数。
- L765：冻结反馈仅有一次 Toast。
- L775–785：冻结持续执行。
- L849–857：`isHp` 判断优先于 `e.frozen`。

**具体改法**

- 悬浮球显示冻结数量，例如 `❄ 2`，同时改变边框状态。
- 面板顶部持久显示「冻结中 2 项 · 全部解除」。
- 冻结行明确区分当前值和冻结目标。
- 探针检测前先检查冻结冲突。
- 一次性编辑默认不冻结，退出编辑时保留明确的持续写入提示。

---

## 四、信息密度与产品定位

### 16.【P2】地址表缺少描述，结果页缺少列标题，用户只能靠记忆识别地址

**问题**

金币、HP、最大 HP 都可能是 100。加入地址表后，只剩几个相似的十六进制地址和相同数字。

用户需要记住 `0x5234A8C8` 是金币、`0x5234C120` 是 HP。过几分钟，谁还记得？

结果页也缺少列标题，地址还可能因为长数值或 Bytes 被省略。

**依据**

- L130–134：地址允许省略，上一轮值固定宽度 56px。
- L709–715：结果行没有表头。
- L732：地址条目没有描述字段。
- L747–757：地址表只显示地址、值、类型、冻结及操作。
- L720–723：浮点值统一保留三位小数，极小值可能全部显示为 `0.000`。
- F-707 明确要求描述列。

**具体改法**

地址行改为两层信息。

```text
金币                         9,999
0x5234A8C8 · i32          □ 冻结   ⋯
```

- 支持加入时命名及后续重命名。
- 当前数值使用高对比度等宽数字。
- 地址至少保留足够辨认的尾部，不要把差异部分截掉。
- Bytes 独立换行，浮点数根据量级切换科学计数法。
- 加入后的反馈允许立即撤销，避免误加。

---

### 17.【P2】主路径围绕「收藏地址并长期管理」，偏离了「手改一次就退」

**问题**

S1 要求把金币从 90 改成 9999。

当前用户必须先加入地址表、自动跳页、点击数值，再使用步进器。原型既没有直接输入目标值，也没有实现长按连续步进。

从 90 改到 9999，按照当前按钮组合，至少需要 **992 次点击**，即 991 次 `+10` 和 1 次 `-1`。

README 用 `+10` 三次改成 120，恰好绕开了这个问题。

同时，搜索页始终展示类型、对齐、进制等高级控件，真正高频的「再次搜索」和「改一次」反而没有得到优先照顾。

**依据**

- L237–279：搜索页所有配置默认展开。
- L309–312：只有四个步进按钮。
- L728–737：加入地址后强制切换到地址页。
- L1026：仅绑定 `onclick`，没有长按处理。
- 对应 F-708、S1、S4。

**具体改法**

唯一命中后，直接提供以下操作。

```text
找到 1 个结果

0x5234A8C8 · i32
上轮 100 → 当前 90

[ 改一次 ]    [ 加入地址表 ]
```

点击「改一次」后提供目标值输入和微调。

```text
当前 90          目标 9999

[ -10 ] [ -1 ] [ +1 ] [ +10 ]

[ 取消 ]       [ 写入并收起 ]
```

- 允许直接输入目标值。
- 步进器支持长按连续调整，松手立即停止。
- 写入成功后提供短期撤销入口。
- 搜索页将类型、对齐、范围折叠为一行摘要。
- 只有用户主动选择管理地址时，才需要进入地址页。

---

# 如果只改 5 条

按实际风险和主场景收益排序。

| 优先级 | 对应问题 | 必须完成的改动 | 验收标准 |
|---|---|---|---|
| 1 | #02、#03 | **绑定编辑目标和搜索类型** | 删除其他条目、切换类型、撤销扫描后，绝不会写错地址或长度 |
| 2 | #04、#05 | **建立可取消、可验证、可还原的写入流程** | 写入前可取消，写入后可恢复，冻结不会覆盖还原结果 |
| 3 | #01、#15 | **修复穿透死锁，持续显示冻结状态** | 任意状态都能单手恢复操作，收起后仍能识别持续写入 |
| 4 | #06、#08、#09 | **重做搜索状态机和扫描历史** | S3 可以自然完成，撤销后状态完整一致，当前值和上轮值可信 |
| 5 | #13、#17 | **打通单手「搜到 → 改一次 → 收起」路径** | S1 从 90 改到 9999 无需收藏地址、无需反复步进，横竖屏均可操作 |

**最终建议：暂缓增加更多高级功能，先把一次修改做得足够可靠。**

这款产品最有价值的体验应该是，用户找到一个值，清楚知道自己要改什么，改完立刻回到游戏，发现改错了还能恢复。现在的原型距离这个目标，主要差在操作状态的一致性、写入安全性和主路径的简洁性。
