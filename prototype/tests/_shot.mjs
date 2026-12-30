import fs from 'fs';
const sleep = ms => new Promise(r => setTimeout(r, ms));
const shot = async (send, name, clip) => {
  const r = await send('Page.captureScreenshot', clip ? {clip: {...clip, scale:1}} : {});
  fs.writeFileSync(name, Buffer.from(r.result.data, 'base64'));
  console.log('saved', name);
};
async function main(){
  let list;
  for (let i=0;i<30;i++){ try { list = await (await fetch('http://127.0.0.1:9222/json/list')).json(); break;} catch(e){ await sleep(300);} }
  const page = list.find(t => t.url.includes('index.html'));
  const ws = new WebSocket(page.webSocketDebuggerUrl);
  let id=0; const w=new Map();
  ws.onmessage = ev => { const m=JSON.parse(ev.data); if(m.id&&w.has(m.id)){w.get(m.id)(m);w.delete(m.id);} };
  await new Promise(r => ws.onopen = r);
  const send = (method, params={}) => new Promise(res => { const i=++id; w.set(i,res); ws.send(JSON.stringify({id:i,method,params})); });
  const ev = async e => (await send('Runtime.evaluate',{expression:e,awaitPromise:true,returnByValue:true})).result?.result?.value;

  // 手机框的位置
  const clip = {x:0,y:0,width:1280,height:960};

  await ev(`document.querySelector('#fpick .file').click(); 'ok'`);
  await sleep(200);
  await shot(send, 'shot1-patcher.png', clip);

  await ev(`document.querySelector('#btnBuild').click(); 'ok'`);
  await sleep(5000);
  await shot(send, 'shot2-install.png', clip);

  await ev(`document.querySelector('#btnEnter').click(); 'ok'`);
  await sleep(300);
  await ev(`document.querySelector('#ball').click(); 'ok'`);
  await ev(`document.querySelector('#valInput').value='100'; document.querySelector('#btnFirst').click(); 'ok'`);
  await sleep(200);
  await shot(send, 'shot3-search.png', clip);

  await ev(`document.querySelector('[data-act=spend]').click(); document.querySelector('#valInput').value='90'; document.querySelector('#btnNext').click(); 'ok'`);
  await sleep(200);
  await ev(`document.querySelector('.rrow .add').click(); 'ok'`);
  await sleep(200);
  await shot(send, 'shot4-addr.png', clip);

  await ev(`document.querySelectorAll('.tabs button')[2].click(); 'ok'`);
  await sleep(200);
  await shot(send, 'shot5-hex.png', clip);

  ws.close();
}
main().catch(e=>{console.error(e);process.exit(1)});
