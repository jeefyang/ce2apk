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
  const click = async sel => { await ev(`document.querySelector(${JSON.stringify(sel)}).click(); 'ok'`); await sleep(60); };

  await click('#fpick .file'); await click('#btnBuild'); await sleep(3600); await sleep(2200);
  await click('#btnEnter'); await sleep(200); await click('#ball');

  console.log('A) 默认十进制输入:', await ev(`document.querySelector('#valInput').value`), '| radix btn:', await ev(`document.querySelector('#btnRadix').textContent`));
  await click('#btnRadix');
  console.log('B) 切十六进制后输入框:', await ev(`document.querySelector('#valInput').value`), '| btn:', await ev(`document.querySelector('#btnRadix').textContent`));
  await click('#btnFirst');
  console.log('C) 十六进制搜 64(=100):', await ev(`document.querySelector('#cntText').innerText`));

  await ev(`const el=document.querySelector('#selType'); el.value='bytes'; el.dispatchEvent(new Event('change')); 'ok'`); await sleep(100);
  console.log('D) 切 Bytes 后输入框:', await ev(`document.querySelector('#valInput').value`), '| btn:', await ev(`document.querySelector('#btnRadix').textContent`));
  await click('#btnFirst');
  console.log('E) 字节序列搜 "64 00 00 00":', await ev(`document.querySelector('#cntText').innerText`));
  console.log('   首行预览:', await ev(`document.querySelector('.rrow').innerText.replace(/\\n/g,' | ')`));

  await click('[data-act=spend]');
  await ev(`document.querySelector('#valInput').value='5A 00 00 00'; 'ok'`);
  await click('#btnNext');
  console.log('F) 花钱后搜 "5A 00 00 00":', await ev(`document.querySelector('#cntText').innerText`));
  console.log('   命中:', await ev(`document.querySelector('.rrow').innerText.replace(/\\n/g,' | ')`));

  await click('.rrow .add');
  await sleep(100);
  console.log('G) 地址表条目:', await ev(`document.querySelector('.arow').innerText.replace(/\\n/g,' | ')`));
  await click('.arow .val');
  console.log('H) 键盘模式:', await ev(`document.querySelector('#kpTitle').textContent`), '| 缓冲:', await ev(`document.querySelector('#kpVal').textContent`));

  // 清空并输入 10 00 00 00
  await ev(`document.querySelector('#kpKeys [data-k=clr]').click(); 'ok'`);
  for (const k of ['1','0','sp','0','0','sp','0','0','sp','0','0']) await ev(`document.querySelector('#kpKeys [data-k="${k}"]').click(); 'ok'`);
  console.log('I) 键盘输入后:', await ev(`document.querySelector('#kpVal').textContent`));
  await click('#kpKeys [data-k=ok]');
  await sleep(200);
  console.log('J) 写入后地址表值:', await ev(`document.querySelector('.arow .val').innerText`), '| HUD 金币:', await ev(`document.querySelector('#hudGold').innerText`));

  ws.close();
}
main().catch(e=>{console.error(e);process.exit(1)});
