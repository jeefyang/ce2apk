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
  const click = async sel => { await ev(`document.querySelector(${JSON.stringify(sel)}).click(); 'ok'`); await sleep(90); };

  await click('#fpick .file'); await click('#btnBuild'); await sleep(3600); await sleep(2300);
  await click('#btnEnter'); await sleep(200);

  // 打开商店
  await click('[data-act=shop]');
  console.log('1) 商店首行:', await ev(`document.querySelector('.srow').innerText.replace(/\\n/g,' | ')`));

  // 面板：搜 3（买之前）
  await click('#shopClose');
  await click('#ball');
  await ev(`document.querySelector('#valInput').value='3'; 'ok'`); await click('#btnFirst');
  console.log('2) 搜 3:', await ev(`document.querySelector('#cntText').innerText`));

  // 买一件 → 库存 3→2
  await ev(`document.querySelector('#panel').classList.add('hidden'); document.querySelector('#ball').style.display='flex'; 'ok'`);
  await click('[data-act=shop]');
  await click('[data-buy="0"]');
  console.log('3) 买后首行:', await ev(`document.querySelector('.srow').innerText.replace(/\\n/g,' | ')`), '| 金币:', await ev(`document.querySelector('#hudGold').innerText`));

  // 回面板搜 2
  await click('#shopClose');
  await click('#ball');
  await ev(`document.querySelector('#valInput').value='2'; 'ok'`); await click('#btnNext');
  console.log('4) 再搜 2:', await ev(`document.querySelector('#cntText').innerText`), '| 命中:', await ev(`(document.querySelector('.rrow')||{}).innerText||''`).then(x=>String(x).replace(/\n/g,' | ')));

  // hex 视图：定位到商店表
  await click('.tabs button[data-tab=mem]');
  await ev(`document.querySelector('#hexAddr').value='5234D0B0'; document.querySelector('#btnHexGo').click(); 'ok'`);
  await sleep(100);
  console.log('5) hex 第一行:', await ev(`document.querySelector('.hexline').innerText.replace(/\\n/g,' ')`));

  // 点 itemId 的低字节（0x5234D0B0）
  await ev(`document.querySelector('.hb[data-a="' + (0x5234D0B0) + '"]').click(); 'ok'`);
  await sleep(150);
  console.log('6) 标题:', await ev(`document.querySelector('#kpTitle').textContent`));

  // 输入 04 → 变成 龙鳞甲
  for (const k of ['0','4']) await ev(`document.querySelector('#kpKeys [data-k="${k}"]').click(); 'ok'`);
  await click('#kpKeys [data-k=ok]');
  await sleep(150);
  console.log('7) hex 首行:', await ev(`document.querySelector('.hexline').innerText.replace(/\\n/g,' ')`));

  // 看商店
  await ev(`document.querySelector('#panel').classList.add('hidden'); 'ok'`);
  await click('[data-act=shop]');
  console.log('8) 商店首行:', await ev(`document.querySelector('.srow').innerText.replace(/\\n/g,' | ')`));
  await click('#shopClose');

  // 再改价格（+2 字节处）为 1
  await click('#ball'); await click('.tabs button[data-tab=mem]');
  await ev(`document.querySelector('.hb[data-a="' + (0x5234D0B2) + '"]').click(); 'ok'`);
  await sleep(120);
  for (const k of ['0','1']) await ev(`document.querySelector('#kpKeys [data-k="${k}"]').click(); 'ok'`);
  await click('#kpKeys [data-k=ok]');
  await sleep(120);
  await ev(`document.querySelector('#panel').classList.add('hidden'); 'ok'`);
  await click('[data-act=shop]');
  console.log('9) 改价后首行:', await ev(`document.querySelector('.srow').innerText.replace(/\\n/g,' | ')`));

  ws.close();
}
main().catch(e=>{console.error(e);process.exit(1)});
