const sleep = ms => new Promise(r => setTimeout(r, ms));

async function main(){
  // 连接 chrome 调试端口
  let list;
  for (let i=0;i<30;i++){
    try { list = await (await fetch('http://127.0.0.1:9222/json/list')).json(); break; }
    catch(e){ await sleep(300); }
  }
  if(!list){ console.log('NO CDP'); process.exit(1); }
  const page = list.find(t => t.type === 'page' && t.url.includes('index.html')) || list.find(t=>t.type==='page');
  const ws = new WebSocket(page.webSocketDebuggerUrl);
  let id = 0; const waiters = new Map();
  ws.onmessage = ev => { const m = JSON.parse(ev.data); if(m.id && waiters.has(m.id)){ waiters.get(m.id)(m); waiters.delete(m.id);} };
  await new Promise(r => ws.onopen = r);
  const send = (method, params={}) => new Promise(res => { const i = ++id; waiters.set(i, res); ws.send(JSON.stringify({id:i, method, params})); });
  const ev = async (expr) => {
    const r = await send('Runtime.evaluate', {expression: expr, awaitPromise:true, returnByValue:true});
    if (r.result && r.result.exceptionDetails) return 'EXC:' + JSON.stringify(r.result.exceptionDetails.exception?.description || r.result.exceptionDetails);
    return r.result?.result?.value;
  };

  console.log('1) init:', await ev(`document.querySelector('#pbody').innerText.split('\\n')[0]`));

  await ev(`document.querySelector('#fpick .file').click(); 'ok'`);
  console.log('2) 体检:', await ev(`document.querySelector('#pbody').innerText.includes('体检报告')`));

  await ev(`document.querySelector('#btnBuild').click(); 'ok'`);
  await sleep(4500);
  console.log('3) 打包完成:', await ev(`!!document.querySelector('#btnEnter') && !document.querySelector('#btnEnter').disabled`));

  await sleep(2500);
  console.log('4) 安装按钮可用:', await ev(`document.querySelector('#btnEnter') && !document.querySelector('#btnEnter').disabled`));
  await ev(`document.querySelector('#btnEnter').click(); 'ok'`);
  await sleep(300);
  console.log('5) 进入游戏:', await ev(`!document.querySelector('#v-game').classList.contains('hidden')`));

  await ev(`document.querySelector('#ball').click(); 'ok'`);
  console.log('6) 面板展开:', await ev(`!document.querySelector('#panel').classList.contains('hidden')`));

  await ev(`document.querySelector('#valInput').value='100'; document.querySelector('#btnFirst').click(); 'ok'`);
  console.log('7) 首次搜索:', await ev(`document.querySelector('#cntText').innerText`));

  await ev(`document.querySelector('[data-act=spend]').click(); 'ok'`);
  await ev(`document.querySelector('#valInput').value='90'; document.querySelector('#btnNext').click(); 'ok'`);
  console.log('8) 再次搜索:', await ev(`document.querySelector('#cntText').innerText`));
  console.log('   命中行:', await ev(`(document.querySelector('.rrow')||{}).innerText || 'none'`));

  await ev(`document.querySelector('.rrow .add').click(); 'ok'`);
  await sleep(200);
  console.log('9) 加入地址表:', await ev(`document.querySelector('#addrCount').innerText`));

  await ev(`document.querySelector('.arow .val').click(); 'ok'`);
  await sleep(100);
  console.log('10) 键盘预填:', await ev(`document.querySelector('#kpVal').innerText`), '| 标题:', await ev(`document.querySelector('#kpTitle').innerText`));
  // 首键替换预填值 → 输 120
  for (const k of ['1','2','0']) await ev(`document.querySelector('#kpKeys [data-k="${k}"]').click(); 'ok'`);
  console.log('   输入后缓冲:', await ev(`document.querySelector('#kpVal').innerText`));
  await ev(`document.querySelector('#kpKeys [data-k=ok]').click(); 'ok'`);
  await sleep(100);
  console.log('11) 改后 HUD 金币:', await ev(`document.querySelector('#hudGold').innerText`));
  await sleep(100);
  await ev(`document.querySelector('[data-p="0"]').click(); 'ok'`);
  console.log('12) 探针:', (await ev(`document.querySelector('#prVerdict').innerText`)).slice(0,60));
  await ev(`document.querySelector('#prClose').click(); 'ok'`);

  await ev(`document.querySelectorAll('.tabs button')[2].click(); 'ok'`);
  console.log('13) hex 行数:', await ev(`document.querySelectorAll('.hexline').length`));
  console.log('14) hex 高亮数:', await ev(`document.querySelectorAll('.hexline .hot').length`));

  // 冻结
  await ev(`document.querySelectorAll('.tabs button')[1].click(); 'ok'`);
  await ev(`document.querySelector('[data-f="0"]').click(); 'ok'`);
  await sleep(400);
  const before = await ev(`document.querySelector('#hudGold').innerText`);
  await ev(`document.querySelector('[data-act=spend]').click(); 'ok'`);
  await sleep(400);
  const after = await ev(`document.querySelector('#hudGold').innerText`);
  console.log('15) 冻结前/后 金币:', before, after);

  ws.close();
}
main().catch(e => { console.error('ERR', e); process.exit(1); });
