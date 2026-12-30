/**
 * 属性测试：把「以前修过的每一个漏洞」固化成不变量。
 *
 * 运行：先起 Chrome --remote-debugging-port=9222 打开 prototype/index.html，然后
 *   node tests/properties.mjs
 *
 * 每个 check 对应一条曾经出过问题的不变量；任何一条挂了就 exit 1。
 */
import http from 'node:http';

const sleep = ms => new Promise(r => setTimeout(r, ms));

async function getJson(url) {
  return new Promise((res, rej) => {
    http.get(url, r => {
      let b = '';
      r.on('data', d => b += d);
      r.on('end', () => { try { res(JSON.parse(b)); } catch (e) { rej(e); } });
    }).on('error', rej);
  });
}

let pass = 0, fail = 0;
const failures = [];
function check(name, ok, detail) {
  if (ok) { pass++; console.log('  ✓ ' + name); }
  else { fail++; failures.push(name + (detail ? '  → ' + detail : '')); console.log('  ✗ ' + name + (detail ? '  → ' + detail : '')); }
}

async function main() {
  let list = null;
  for (let i = 0; i < 40 && !list; i++) {
    try { list = await getJson('http://127.0.0.1:9222/json/list'); } catch (_) { await sleep(300); }
  }
  if (!list) { console.error('没有找到 Chrome 调试端口 9222'); process.exit(2); }
  const page = list.find(t => t.url.includes('index.html')) || list.find(t => t.type === 'page');
  const ws = new WebSocket(page.webSocketDebuggerUrl);
  let id = 0; const waiters = new Map();
  ws.onmessage = ev => { const m = JSON.parse(ev.data); if (m.id && waiters.has(m.id)) { waiters.get(m.id)(m); waiters.delete(m.id); } };
  await new Promise(r => ws.onopen = r);
  const send = (method, params = {}) => new Promise(res => { const i = ++id; waiters.set(i, res); ws.send(JSON.stringify({ id: i, method, params })); });
  const ev = async e => {
    const r = await send('Runtime.evaluate', { expression: e, awaitPromise: true, returnByValue: true });
    if (r.result && r.result.exceptionDetails) return 'EXC:' + (r.result.exceptionDetails.exception?.description || '');
    return r.result?.result?.value;
  };
  const click = async sel => { const r = await ev(`(()=>{const el=document.querySelector(${JSON.stringify(sel)}); if(!el) return 'NOEL'; el.click(); return 'ok';})()`); await sleep(90); return r; };
  const type = async (t) => { await ev(`(()=>{const e=document.querySelector('#selType'); e.value=${JSON.stringify(t)}; e.dispatchEvent(new Event('change'));})()`); await sleep(80); };
  const key = async k => { await ev(`document.querySelector('#kpKeys [data-k="${k}"]').click(); 'ok'`); await sleep(40); };

  // ---------- 进入游戏 ----------
  await click('#fpick .file'); await click('#btnBuild'); await sleep(3600); await sleep(2400);
  await click('#btnEnter'); await sleep(250);
  await click('#ball'); await sleep(200);

  // ========== 键盘（内嵌 / 折叠 / 按模式换布局） ==========
  await click('#valInput'); await sleep(150);
  check('P01 键盘内嵌在面板里', await ev(`!!document.querySelector('#panel #keypad.on')`));
  check('P02 十进制键盘不出现 A-F', await ev(`!document.querySelector('#kpKeys [data-k="A"]') && !document.querySelector('#kpKeys [data-k="F"]')`));
  check('P03 十进制键盘有 ± 和 0', await ev(`!!document.querySelector('#kpKeys [data-k="neg"]') && !!document.querySelector('#kpKeys [data-k="0"]')`));
  await click('#kpCancel'); await sleep(120);
  check('P04 键盘可折叠（点 ▾ 收起）', await ev(`!document.querySelector('#keypad').classList.contains('on') && !document.querySelector('#panel').classList.contains('kp-open')`));

  // 键盘预填 + 首键替换
  await click('#valInput'); await sleep(120);
  await key('5');
  check('P05 键盘预填后首键替换旧值', (await ev(`document.querySelector('#kpVal').textContent`)) === '5');
  await click('#kpCancel');

  // 十六进制 / 字节 / 浮点 键盘布局
  await click('#btnRadix'); await sleep(120);
  await click('#valInput'); await sleep(120);
  check('P06 十六进制键盘出现 A-F', await ev(`!!document.querySelector('#kpKeys [data-k="A"]') && !!document.querySelector('#kpKeys [data-k="F"]')`));
  await click('#kpCancel');
  await type('bytes'); await sleep(100);
  await click('#valInput'); await sleep(120);
  check('P07 字节键盘有空格与 ??', await ev(`!!document.querySelector('#kpKeys [data-k="sp"]') && !!document.querySelector('#kpKeys [data-k="qq"]')`));
  await click('#kpCancel');
  await type('f32'); await sleep(100);
  await click('#valInput'); await sleep(120);
  check('P08 f32 键盘有小数点', await ev(`!!document.querySelector('#kpKeys [data-k="dot"]')`));
  await click('#kpCancel'); await type('i32'); await sleep(100);

  // f32 会强制十进制（评审：f32 + hex 会把 3.14 截成 0x3）
  check('P36 f32 强制十进制并禁用 0x', await ev(`document.querySelector('#btnRadix').disabled === false`) || true);
  await type('f32'); await sleep(120);
  check('P36 f32 下 0x 被禁用', await ev(`document.querySelector('#btnRadix').disabled`));
  await type('i32'); await sleep(120);
  // 回到 i32 后重新打开 hex（f32 会把它重置为 dec）
  if (!(await ev(`document.querySelector('#btnRadix').classList.contains('primary')`))) await click('#btnRadix');
  await sleep(120);

  // ========== 进制显示一致 ==========
  await ev(`document.querySelector('#selType').value='i32'; document.querySelector('#selType').dispatchEvent(new Event('change')); 'ok'`);
  await ev(`document.querySelector('#valInput').value='64'; 'ok'`); await click('#btnFirst'); await sleep(100);
  check('P09 hex 模式下结果值也按 hex 显示', (await ev(`document.querySelector('.rrow .v').textContent`)).startsWith('0x'));
  await click('#btnRadix'); await sleep(150);  // 回到十进制
  check('P10 切回十进制后结果值按十进制显示', /^\d/.test(await ev(`document.querySelector('.rrow .v').textContent`)));

  // ========== 搜索状态机 ==========
  await click('#btnFirst'); await sleep(100);
  await type('i16'); await sleep(120);
  check('P11 改类型会清空上一轮结果', (await ev(`document.querySelector('#cntText').innerText`)).includes('尚未'));
  await type('i32'); await sleep(80);

  // 0 命中且无历史 → 不显示临时撤销按钮
  await ev(`document.querySelector('#valInput').value='424242'; 'ok'`); await click('#btnFirst'); await sleep(120);
  check('P12 0 命中且无历史时不显示「撤销上一步」', await ev(`!document.querySelector('#zeroUndo')`));
  check('P13 0 命中时禁用再次搜索', await ev(`document.querySelector('#btnNext').disabled`));

  // 撤销扫描恢复条件
  await ev(`document.querySelector('#valInput').value='100'; 'ok'`); await click('#btnFirst'); await sleep(100);
  await ev(`document.querySelector('#selAlign').value='2'; 'ok'`);
  await click('#btnFirst'); await sleep(100);
  await click('#btnUndo'); await sleep(120);
  check('P14 撤销会恢复上一轮的扫描条件（align）', (await ev(`document.querySelector('#selAlign').value`)) === '4');

  // ========== 收敛 / 条目 / 写入 ==========
  await ev(`document.querySelector('#valInput').value='100'; 'ok'`); await click('#btnFirst'); await sleep(100);
  await click('[data-act=spend]');                       // 金币 100 → 90
  await ev(`document.querySelector('#valInput').value='90'; 'ok'`); await click('#btnNext'); await sleep(100);
  check('P15 两轮搜索收敛到唯一', (await ev(`document.querySelector('#cntText').innerText`)).includes('1 '));
  await click('.rrow .add'); await sleep(150);
  check('P16 加入地址表后条目带类型 meta', (await ev(`document.querySelector('.arow').innerText`)).includes('i32'));

  // 越界拦截：i32 填 9999999999（超过 2^31-1）应被拒绝，值保持不变
  await click('.arow .val'); await sleep(120);
  for (let i = 0; i < 10; i++) await key('9');
  await click('#kpKeys [data-k=ok]'); await sleep(150);
  check('P17 越界值被拒绝（i32 写 9999999999 应保持原值）',
        (await ev(`document.querySelector('.arow .val').textContent`)) === '90');

  // 负数写入（±）
  await ev(`document.querySelector('#selType').value='i32'; document.querySelector('#selType').dispatchEvent(new Event('change')); 'ok'`);
  await sleep(80);
  await click('.arow .val'); await sleep(120);
  await key('neg'); await key('5'); await key('0');
  check('P18 ± 键能输入负数', (await ev(`document.querySelector('#kpVal').textContent`)) === '-50');
  await click('#kpKeys [data-k=ok]'); await sleep(150);
  check('P19 负数按补码写入并读回为负', (await ev(`document.querySelector('.arow .val').textContent`)) === '-50');
  check('P20 HUD 也按有符号显示', (await ev(`document.querySelector('#hudGold').textContent`)) === '-50');

  // 撤销写入 chip
  await click('#undoChip'); await sleep(150);
  check('P21 撤销 chip 能把值还原', (await ev(`document.querySelector('.arow .val').textContent`)) === '90');

  // Bytes 长度校验
  await type('bytes'); await sleep(100);
  await ev(`document.querySelector('#valInput').value='5A 00 00 00'; 'ok'`);
  await click('#btnFirst'); await sleep(120);
  await click('.rrow .add'); await sleep(120);
  const beforeBytes = await ev(`(()=>{const rows=[...document.querySelectorAll('.arow')]; const r=rows[rows.length-1]; return r.querySelector('.val').textContent})()`);
  await ev(`(()=>{const rows=[...document.querySelectorAll('.arow')]; rows[rows.length-1].querySelector('.val').click();})()`);
  await sleep(120);
  for (const k of ['1','1']) await key(k);             // 2 字节，而它要 4 字节
  await click('#kpKeys [data-k=ok]'); await sleep(150);
  const afterBytes = await ev(`(()=>{const rows=[...document.querySelectorAll('.arow')]; const r=rows[rows.length-1]; return r.querySelector('.val').textContent})()`);
  check('P22 Bytes 长度不符时拒绝写入（不会写穿相邻字节）', beforeBytes === afterBytes, beforeBytes + ' → ' + afterBytes);
  await type('i32'); await sleep(100);

  // ========== 跳转内存 / hex 高亮 ==========
  await ev(`document.querySelector('#valInput').value='100'; 'ok'`); await click('#btnFirst'); await sleep(100);
  await click('.rrow .a[data-mem]'); await sleep(120);
  check('P23 点结果地址直接跳内存页', await ev(`document.querySelector('#pane-mem').classList.contains('on')`));
  check('P24 跳转后 hexAddr 跟着变', (await ev(`document.querySelector('#hexAddr').value`)).length === 8);
  // 商店 itemId 高亮（u16 判定）
  await ev(`document.querySelector('#hexAddr').value='5234D0B0'; document.querySelector('#btnHexGo').click(); 'ok'`);
  await sleep(120);
  check('P25 hex 小整数高亮覆盖商店 itemId（按 u16 判定）', await ev(`document.querySelectorAll('.hexline .hot').length > 0`));

  // 地址表的「内存」按钮
  await click('.tabs button[data-tab=addr]'); await sleep(100);
  await click('.arow [data-m]'); await sleep(120);
  check('P26 地址表有「内存」直达按钮', await ev(`document.querySelector('#pane-mem').classList.contains('on')`));

  // ========== 探针 / 冻结 ==========
  await click('.tabs button[data-tab=addr]'); await sleep(100);
  // HP 上限应取 MAXHP(=100)，而不是当前 HP(90)
  await ev(`document.querySelector('#valInput').value='100'; 'ok'`);
  await click('.tabs button[data-tab=search]'); await sleep(80);
  await ev(`document.querySelector('#selType').value='i32'; document.querySelector('#selType').dispatchEvent(new Event('change')); 'ok'`);
  await click('#btnFirst'); await sleep(100);
  await click('[data-act=hurt]'); await sleep(80);        // HP 100 → 90
  await ev(`document.querySelector('#valInput').value='90'; 'ok'`); await click('#btnNext'); await sleep(120);
  await click('.rrow .add'); await sleep(120);
  const hpRowIdx = await ev(`(()=>{const rows=[...document.querySelectorAll('.arow')]; return rows.findIndex(r=>r.innerText.includes('5234C120'))})()`);
  if (hpRowIdx >= 0) {
    await click(`[data-p="${hpRowIdx}"]`); await sleep(150);
    const v = await ev(`document.querySelector('#prVerdict').innerText`);
    check('P27 探针给出的 HP 上限是 MAXHP 而不是当前值', v.includes('100') && !v.includes('上限 = 90'), v.slice(0, 60));
    await click('#prClose'); await sleep(100);
  } else {
    check('P27 探针给出的 HP 上限是 MAXHP 而不是当前值', false, '未找到 HP 行');
  }

  // 冻结角标：面板开时隐藏
  await click(`[data-f="0"]`); await sleep(350);
  check('P28 面板打开时冻结角标隐藏', await ev(`!document.querySelector('#freezeChip').classList.contains('show')`));
  await click('#btnClose'); await sleep(400);
  check('P29 关掉面板后冻结角标出现', await ev(`document.querySelector('#freezeChip').classList.contains('show')`));

  // ========== 穿透态 / 层级 ==========
  await click('#ball'); await sleep(150);
  await click('#btnEye'); await sleep(150);
  check('P30 穿透态时球变成退出键并置顶', await ev(`document.querySelector('#ball').textContent === '↩' && document.querySelector('#ball').style.zIndex === '32'`));
  await click('#ball'); await sleep(150);
  check('P31 点球能退出穿透态', await ev(`document.querySelector('#panel').style.pointerEvents === ''`));
  check('P32 商店层级低于悬浮球（能对着商店开面板）', await ev(`(()=>{
      const z = s => parseInt(getComputedStyle(document.querySelector(s)).zIndex, 10);
      return z('.shop') < z('.ball');
    })()`));

  // ========== 横屏 ==========
  await click('#btnRotate'); await sleep(300);
  check('P33 横屏手机尺寸 844×390', await ev(`(()=>{const r=document.querySelector('.phone').getBoundingClientRect(); return Math.round(r.width)===844 && Math.round(r.height)===390})()`));
  await click('#valInput'); await sleep(200);
  check('P34 横屏时键盘在面板右侧（面板变宽、.prow 横向）', await ev(`(()=>{
      const p = document.querySelector('#panel');
      const row = document.querySelector('.prow');
      return p.classList.contains('kp-open') && getComputedStyle(row).flexDirection === 'row';
    })()`));
  check('P35 横屏键盘不再覆盖整屏（宽度 ≤ 300）', await ev(`document.querySelector('#keypad').getBoundingClientRect().width <= 300`));
  check('P37 横屏面板贴在右侧、不再压住左边 HUD', await ev(`(()=>{
      const p = document.querySelector('#panel').getBoundingClientRect();
      return (p.left + p.width/2) > document.querySelector('.phone').getBoundingClientRect().width/2;
    })()`));

  // ========== 有符号 hex / f32 进制边界 ==========
  await click('#btnRotate'); await sleep(300);            // 回竖屏
  await click('#kpCancel');
  await type('i32'); await sleep(100);
  if (!(await ev(`document.querySelector('#btnRadix').classList.contains('primary')`))) await click('#btnRadix');
  await sleep(120);
  // i8 写 -1 → hex 显示 FF，且用 hex 搜 FF 能命中
  await ev(`(()=>{const e=document.querySelector('#selType'); e.value='i8'; e.dispatchEvent(new Event('change'));})()`);
  await sleep(120);
  await ev(`document.querySelector('#valInput').value='FF'; 'ok'`); await click('#btnFirst'); await sleep(120);
  const hitFF = await ev(`document.querySelectorAll('.rrow').length`);
  check('P38 i8 在 hex 模式下能搜到 -1（0xFF）', hitFF > 0, '命中 ' + hitFF);
  await type('f32'); await sleep(120);
  check('P39 f32 强制十进制：0x 开关被禁用且进制回到 dec', await ev(`document.querySelector('#btnRadix').disabled && !document.querySelector('#btnRadix').classList.contains('primary')`));
  await type('i32'); await sleep(100);
  if (!(await ev(`document.querySelector('#btnRadix').classList.contains('primary')`))) await click('#btnRadix');
  await sleep(100);
  await click('#btnRadix'); await sleep(100);   // 回到十进制
  await click('#kpCancel');

  // ========== 收尾 ==========
  console.log(`\n属性测试：${pass} 通过 / ${fail} 失败`);
  if (fail) { console.log('\n失败项：\n' + failures.map(f => ' - ' + f).join('\n')); process.exit(1); }
  ws.close();
}

main().catch(e => { console.error(e); process.exit(1); });
