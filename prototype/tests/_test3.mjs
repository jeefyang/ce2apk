const sleep = ms => new Promise(r => setTimeout(r, ms));
async function main(){
  let list;
  for (let i=0;i<40;i++){ try { list = await (await fetch('http://127.0.0.1:9222/json/list')).json(); break;} catch(e){ await sleep(300);} }
  const page = list.find(t => t.url.includes('index.html'));
  const ws = new WebSocket(page.webSocketDebuggerUrl);
  let id=0; const w=new Map();
  ws.onmessage = ev => { const m=JSON.parse(ev.data); if(m.id&&w.has(m.id)){ w.get(m.id)(m); w.delete(m.id);} };
  await new Promise(r => ws.onopen = r);
  const send = (method, params={}) => new Promise(res => { const i=++id; w.set(i,res); ws.send(JSON.stringify({id:i,method,params})); });
  const ev = async e => {
    const r = await send('Runtime.evaluate',{expression:e,awaitPromise:true,returnByValue:true});
    if (r.result?.exceptionDetails) return 'EXC:'+(r.result.exceptionDetails.exception?.description||'');
    return r.result?.result?.value;
  };
  const click = async sel => { await ev(`document.querySelector(${JSON.stringify(sel)}).click(); 'ok'`); await sleep(80); };

  await click('#fpick .file'); await click('#btnBuild'); await sleep(3600); await sleep(2300);
  await click('#btnEnter'); await sleep(200); await click('#ball');

  // 1) 首次搜索 → 7 条
  await ev(`document.querySelector('#valInput').value='100'; 'ok'`); await click('#btnFirst');
  console.log('1) 首次:', await ev(`document.querySelector('#cntText').innerText`));

  // 2) 对齐改 1 应该改变命中数（说明真生效）
  await ev(`const s=document.querySelector('#selAlign'); s.value='1'; 'ok'`);
  await click('#btnFirst');
  console.log('2) align=1 命中:', await ev(`document.querySelector('#cntText').innerText`));
  await ev(`document.querySelector('#selAlign').value='4'; 'ok'`); await click('#btnFirst');

  // 3) 撤销应还原条件
  await ev(`document.querySelector('#selAlign').value='2'; 'ok'`); await click('#btnFirst');
  console.log('3a) align=2 命中:', await ev(`document.querySelector('#cntText').innerText`));
  await click('#btnUndo');
  console.log('3b) 撤销后 align:', await ev(`document.querySelector('#selAlign').value`), '| 命中:', await ev(`document.querySelector('#cntText').innerText`));

  // 4) 改一次（先收敛到 1 条）
  await ev(`document.querySelector('#valInput').value='100'; 'ok'`); await click('#btnFirst');
  await click('[data-act=spend]');
  await ev(`document.querySelector('#valInput').value='90'; 'ok'`); await click('#btnNext');
  console.log('4) 收敛:', await ev(`document.querySelector('#cntText').innerText`), '| 按钮:', await ev(`!!document.querySelector('#btnQuickEdit')`));
  await click('#btnQuickEdit');
  console.log('5) 键盘打开:', await ev(`!document.querySelector('#keypad').classList.contains('hidden')`), '| 缓冲:', await ev(`document.querySelector('#kpVal').textContent`));
  for (const k of ['9','9','9','9']) await ev(`document.querySelector('#kpKeys [data-k="${k}"]').click(); 'ok'`);
  await click('#kpKeys [data-k=ok]');
  await sleep(200);
  console.log('6) 写入后 HUD 金币:', await ev(`document.querySelector('#hudGold').innerText`),
              '| 面板已收:', await ev(`document.querySelector('#panel').classList.contains('hidden')`),
              '| 撤销 chip:', await ev(`document.querySelector('#undoChip').classList.contains('show') ? document.querySelector('#undoChip').textContent : 'none'`));
  await click('#undoChip');
  console.log('7) 点 chip 撤销后 金币:', await ev(`document.querySelector('#hudGold').innerText`));

  // 8) 冻结角标 + 穿透态
  await click('#ball'); await sleep(100);
  await click('.tabs button[data-tab=addr]'); await click('.rrow .add');
  await click('[data-f="0"]'); await sleep(400);
  console.log('8) 冻结角标:', await ev(`document.querySelector('#freezeChip').classList.contains('show') ? document.querySelector('#freezeChip').textContent : 'none'`));
  await click('#btnEye');
  console.log('9) 穿透态:', await ev(`document.querySelector('#panel').style.pointerEvents`), '| 球可见:', await ev(`document.querySelector('#ball').style.display`), '| 球文字:', await ev(`document.querySelector('#ball').textContent`));
  await click('#ball');
  console.log('10) 退出穿透:', await ev(`document.querySelector('#panel').style.pointerEvents === '' ? 'ok' : 'still-pass'`));

  // 11) 类型变更清空结果
  await click('.tabs button[data-tab=search]');
  await ev(`document.querySelector('#valInput').value='100'; 'ok'`); await click('#btnFirst');
  await ev(`const el=document.querySelector('#selType'); el.value='i16'; el.dispatchEvent(new Event('change')); 'ok'`);
  await sleep(100);
  console.log('11) 类型变更后:', await ev(`document.querySelector('#cntText').innerText`));

  // 12) 0 命中恢复
  await ev(`const el=document.querySelector('#selType'); el.value='i32'; el.dispatchEvent(new Event('change')); 'ok'`);
  await ev(`document.querySelector('#valInput').value='424242'; 'ok'`); await click('#btnFirst');
  console.log('12) 0 命中恢复按钮:', await ev(`document.querySelector('#zeroUndo') ? 'has-undo-btn' : 'none'`));
  await click('#zeroUndo');

  ws.close();
}
main().catch(e=>{console.error(e);process.exit(1)});
