/**
 * 历史修复点属性测试（UI / 前端原型）：
 * 将 mobile-3rounds.md、ui-review.md 及各轮 UI 评审修复的漏洞转化为不变量 / 随机属性测试。
 *
 * 运行方式：
 *   方式 1（复用已启动的 Chrome 9222 端口，与 properties.mjs 相同）：
 *     node prototype/tests/properties-fixes.mjs
 *   方式 2（未检测到 9222 时自动拉起本地 headless Chrome/Edge，跑完自动关闭）：
 *     node prototype/tests/properties-fixes.mjs
 *
 * 输出：属性测试：N 通过 / 0 失败（有失败则 exit 1）
 */
import http from 'node:http';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { spawn } from 'node:child_process';
import { fileURLToPath, pathToFileURL } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const INDEX_HTML = path.resolve(__dirname, '..', 'index.html');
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

function findBrowser() {
  const candidates = [
    process.env.CHROME_PATH,
    'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
    'C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe',
    'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe',
    'C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe',
    '/usr/bin/google-chrome',
    '/usr/bin/chromium',
    '/usr/bin/chromium-browser',
    '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
  ].filter(Boolean);
  for (const p of candidates) {
    if (fs.existsSync(p)) return p;
  }
  return null;
}

async function connectOrLaunch() {
  const port = Number(process.env.CDP_PORT || 9222);
  let list = null;
  try { list = await getJson(`http://127.0.0.1:${port}/json/list`); } catch (_) {}

  const hasReadyPage = arr => Array.isArray(arr) && arr.some(t => t.type === 'page' && t.webSocketDebuggerUrl);
  let proc = null;
  let tmpDir = null;
  if (!hasReadyPage(list)) {
    const browser = findBrowser();
    if (!browser) {
      console.error('未检测到 CDP 端口 ' + port + '，也未找到本机 Chrome/Edge');
      process.exit(2);
    }
    const url = pathToFileURL(INDEX_HTML).href;
    let lastStderr = '';
    for (let attempt = 1; attempt <= 2 && !hasReadyPage(list); attempt++) {
      tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'ce2apk-prop-fixes-'));
      let exited = false;
      let errBuf = '';
      proc = spawn(browser, [
        '--headless=new',
        '--disable-gpu',
        '--no-sandbox',
        '--disable-dev-shm-usage',
        '--no-first-run',
        '--no-default-browser-check',
        '--disable-extensions',
        '--disable-background-networking',
        `--remote-debugging-port=${port}`,
        '--window-size=1280,960',
        `--user-data-dir=${tmpDir}`,
        url,
      ], { stdio: ['ignore', 'ignore', 'pipe'] });
      proc.stderr.on('data', d => { errBuf = (errBuf + d.toString()).slice(-1000); });
      proc.on('exit', () => { exited = true; });
      for (let i = 0; i < 60 && !hasReadyPage(list) && !exited; i++) {
        await sleep(300);
        try { list = await getJson(`http://127.0.0.1:${port}/json/list`); } catch (_) { list = null; }
      }
      if (!hasReadyPage(list)) {
        lastStderr = errBuf.trim();
        try { proc.kill('SIGKILL'); } catch (_) {}
        await sleep(300);
        try { fs.rmSync(tmpDir, { recursive: true, force: true }); } catch (_) {}
        proc = null;
        tmpDir = null;
        list = null;
      }
    }
    if (!hasReadyPage(list)) {
      console.error('启动 headless 浏览器后未能连接 CDP 端口 ' + port + (lastStderr ? '\nstderr: ' + lastStderr : ''));
      process.exit(2);
    }
  }
  const page = list.find(t => t.url.includes('index.html')) || list.find(t => t.type === 'page');
  const ws = new WebSocket(page.webSocketDebuggerUrl);
  let id = 0;
  const waiters = new Map();
  ws.onmessage = ev => {
    const m = JSON.parse(ev.data);
    if (m.id && waiters.has(m.id)) {
      waiters.get(m.id)(m);
      waiters.delete(m.id);
    }
  };
  await new Promise(r => ws.onopen = r);
  const send = (method, params = {}) => new Promise(res => {
    const i = ++id;
    waiters.set(i, res);
    ws.send(JSON.stringify({ id: i, method, params }));
  });
  const cleanup = async () => {
    try { ws.close(); } catch (_) {}
    if (proc) {
      try { proc.kill('SIGKILL'); } catch (_) {}
      await sleep(300);
    }
    if (tmpDir) {
      try { fs.rmSync(tmpDir, { recursive: true, force: true }); } catch (_) {}
    }
  };
  return { send, cleanup };
}

let pass = 0, fail = 0;
const failures = [];
function check(name, ok, detail) {
  if (ok) {
    pass++;
    console.log('  ✓ ' + name);
  } else {
    fail++;
    const msg = name + (detail ? '  → ' + detail : '');
    failures.push(msg);
    console.log('  ✗ ' + msg);
  }
}

async function main() {
  const { send, cleanup } = await connectOrLaunch();
  const ev = async expr => {
    const r = await send('Runtime.evaluate', { expression: expr, awaitPromise: true, returnByValue: true });
    if (r.result && r.result.exceptionDetails) {
      throw new Error('EXC: ' + (r.result.exceptionDetails.exception?.description || JSON.stringify(r.result.exceptionDetails)));
    }
    return r.result?.result?.value;
  };
  const click = async sel => {
    const r = await ev(`(()=>{const el=document.querySelector(${JSON.stringify(sel)}); if(!el) return 'NOEL'; el.click(); return 'ok';})()`);
    await sleep(80);
    return r;
  };
  const setType = async t => {
    await ev(`(()=>{const e=document.querySelector('#selType'); e.value=${JSON.stringify(t)}; e.dispatchEvent(new Event('change'));})()`);
    await sleep(80);
  };
  const setScan = async m => {
    await ev(`(()=>{const e=document.querySelector('#selScan'); e.value=${JSON.stringify(m)}; e.dispatchEvent(new Event('change'));})()`);
    await sleep(80);
  };
  const key = async k => {
    await ev(`document.querySelector('#kpKeys [data-k="${k}"]').click(); 'ok'`);
    await sleep(30);
  };
  const reload = async () => {
    await send('Page.enable');
    const loaded = new Promise(res => {
      const orig = send;
      setTimeout(res, 1200);
    });
    await send('Page.reload', { ignoreCache: true });
    await sleep(600);
    // 等待 __ce2apkTest 挂好
    for (let i = 0; i < 20; i++) {
      const ok = await ev('!!window.__ce2apkTest');
      if (ok) break;
      await sleep(100);
    }
    void loaded;
  };
  const enterGameDirectly = async () => {
    await ev(`(()=>{
      document.querySelector('#v-patcher').classList.add('hidden');
      document.querySelector('#v-game').classList.remove('hidden');
      document.querySelector('#ball').click();
    })()`);
    await sleep(340); // 等待 .view 的 250ms translateX 过渡完成再量几何尺寸
  };

  try {
    // 确保从干净状态开始
    await reload();
    check('PF00 测试探针已就绪且真实源码函数可调用', await ev(`!!window.__ce2apkTest && typeof window.__ce2apkTest.parseInputValueWith === 'function'`));

    // =====================================================================
    // 一、数值输入解析与往返属性（PRNG 多样本 × 全类型 × 双进制）
    // =====================================================================

    const rPF01 = await ev(`(()=>{
      const T = window.__ce2apkTest;
      const cases = [
        ['i8',  'FF', -1], ['i8', 'ff', -1], ['i8', '0xFF', -1], ['i8', '80', -128], ['i8', '7F', 127], ['i8', '00', 0], ['i8', '0', 0],
        ['i16', 'FFFF', -1], ['i16', '0xFFFF', -1], ['i16', '8000', -32768], ['i16', '7FFF', 32767], ['i16', '00FF', 255],
        ['i32', 'FFFFFFFF', -1], ['i32', '0xffffffff', -1], ['i32', '80000000', -2147483648], ['i32', '7FFFFFFF', 2147483647], ['i32', '0000FFFF', 65535],
      ];
      for (const [t, s, expect] of cases) {
        const got = T.parseInputValueWith(s, t, 'hex');
        if (got !== expect) return { ok: false, detail: t + ' ' + s + ' -> ' + got + ' (expect ' + expect + ')' };
      }
      return { ok: true };
    })()`);
    check('PF01 hex 按位宽还原有符号补码（i8/i16/i32 边界含大小写与 0x）', rPF01.ok, rPF01.detail);

    const rPF02 = await ev(`(()=>{
      const T = window.__ce2apkTest;
      const badHex = [
        ['i8', '100'], ['i8', '1FF'], ['i8', 'FFFF'], ['i8', '-1'], ['i8', '1G'], ['i8', 'FFZ'], ['i8', ''], ['i8', '   '],
        ['i16', '10000'], ['i16', 'FFFFF'], ['i16', '-10'], ['i16', 'ABCDX'], ['i16', '0x'],
        ['i32', '100000000'], ['i32', 'FFFFFFFFF'], ['i32', '-1'], ['i32', '12 34'], ['i32', 'xyz'],
      ];
      for (const [t, s] of badHex) {
        const got = T.parseInputValueWith(s, t, 'hex');
        if (!Number.isNaN(got)) return { ok: false, detail: 'hex ' + t + ' "' + s + '" -> ' + got };
      }
      const badDec = [
        ['i8', ''], ['i8', '   '], ['i16', '0x10'], ['i32', '0xFF'], ['i32', '0b101'], ['i32', '0o77'], ['f32', ''], ['f32', 'abc'],
      ];
      for (const [t, s] of badDec) {
        const got = T.parseInputValueWith(s, t, 'dec');
        if (!Number.isNaN(got)) return { ok: false, detail: 'dec ' + t + ' "' + s + '" -> ' + got };
      }
      return { ok: true };
    })()`);
    check('PF02 超位宽 hex / 尾随非法字符 / 空串 / dec 下 0x 前缀一律返回 NaN', rPF02.ok, rPF02.detail);

    const rPF03 = await ev(`(()=>{
      const T = window.__ce2apkTest;
      function prng(a){return ()=>{a|=0;a=a+0x6D2B79F5|0;let t=Math.imul(a^a>>>15,1|a);t=t+Math.imul(t^t>>>7,61|t)^t;return ((t^t>>>14)>>>0)/4294967296;};}
      const rnd = prng(20261230);
      const savedRadix = T.getState().radix;
      let count = 0;
      for (const t of ['i8', 'i16', 'i32']) {
        const mn = T.typeMin(t), mx = T.typeMax(t);
        const samples = [mn, mn + 1, -2, -1, 0, 1, 2, mx - 1, mx];
        for (let i = 0; i < 120; i++) {
          samples.push(Math.floor(rnd() * (mx - mn + 1)) + mn);
        }
        for (const v of samples) {
          // hex 往返
          const h = T.hexOf(v, t);
          if (T.parseInputValueWith(h, t, 'hex') !== v) {
            T.setRadixForTest(savedRadix);
            return { ok: false, detail: 'hexOf roundtrip failed: ' + t + ' ' + v + ' -> ' + h };
          }
          T.setRadixForTest('hex');
          const fv = T.fmtVal(v, t);
          const pv = T.prefillVal(v, t);
          if (fv !== '0x' + h || pv !== h || T.parseInputValue(fv, t) !== v || T.parseInputValue(pv, t) !== v) {
            T.setRadixForTest(savedRadix);
            return { ok: false, detail: 'fmtVal/prefill hex roundtrip failed: ' + t + ' ' + v + ' fv=' + fv + ' pv=' + pv };
          }
          // dec 往返
          T.setRadixForTest('dec');
          const pvDec = T.prefillVal(v, t);
          if (T.parseInputValue(pvDec, t) !== v) {
            T.setRadixForTest(savedRadix);
            return { ok: false, detail: 'dec roundtrip failed: ' + t + ' ' + v + ' pv=' + pvDec };
          }
          count++;
        }
      }
      T.setRadixForTest(savedRadix);
      return { ok: true, count };
    })()`);
    check(`PF03 parseInputValue ↔ hexOf/fmtVal/prefillVal 随机往返一致（${rPF03.count || 0} 样本）`, rPF03.ok, rPF03.detail);

    const rPF04 = await ev(`(()=>{
      const T = window.__ce2apkTest;
      function prng(a){return ()=>{a|=0;a=a+0x6D2B79F5|0;let t=Math.imul(a^a>>>15,1|a);t=t+Math.imul(t^t>>>7,61|t)^t;return ((t^t>>>14)>>>0)/4294967296;};}
      const rnd = prng(987654321);
      const scratch = T.BASE + (T.SLOTS - 4) * 4;
      const origW = T.readVal(scratch, 'i32');
      let count = 0;
      for (const t of ['i8', 'i16', 'i32']) {
        const mn = T.typeMin(t), mx = T.typeMax(t);
        const samples = [mn, mn + 1, -1, 0, 1, mx - 1, mx];
        for (let i = 0; i < 100; i++) samples.push(Math.floor(rnd() * (mx - mn + 1)) + mn);
        for (const v of samples) {
          T.writeVal(scratch, t, v);
          const got = T.readVal(scratch, t);
          if (got !== v) { T.writeVal(scratch, 'i32', origW); return { ok: false, detail: t + ' write ' + v + ' read ' + got }; }
          count++;
        }
      }
      // f32 随机浮点往返（Math.fround 精确匹配）
      const fSamples = [0, -0.5, 0.1, 3.14, -12345.678, 1e-5, 1e6, -99999.25];
      for (let i = 0; i < 100; i++) fSamples.push((rnd() - 0.5) * 200000);
      for (const v of fSamples) {
        T.writeVal(scratch, 'f32', v);
        const got = T.readVal(scratch, 'f32');
        if (got !== Math.fround(v)) { T.writeVal(scratch, 'i32', origW); return { ok: false, detail: 'f32 write ' + v + ' read ' + got }; }
        count++;
      }
      T.writeVal(scratch, 'i32', origW);
      return { ok: true, count };
    })()`);
    check(`PF04 readVal/writeVal 补码与单精度浮点内存往返一致（${rPF04.count || 0} 样本）`, rPF04.ok, rPF04.detail);

    const rPF05 = await ev(`(()=>{
      const T = window.__ce2apkTest;
      const saved = T.getState().radix;
      T.setRadixForTest('hex');
      const vals = [-123.456, -1, 0, 0.125, 3.14, 100, 9999.5];
      for (const v of vals) {
        const fv = T.fmtVal(v, 'f32');
        const pv = T.prefillVal(v, 'f32');
        if (fv.startsWith('0x') || pv.startsWith('0x')) { T.setRadixForTest(saved); return { ok: false, detail: 'f32 formatted as hex: ' + fv + ' / ' + pv }; }
        const parsed = T.parseInputValueWith(String(v), 'f32', 'hex');
        if (parsed !== v) { T.setRadixForTest(saved); return { ok: false, detail: 'f32 parse under hex radix: ' + parsed + ' !== ' + v }; }
      }
      T.setRadixForTest(saved);
      return { ok: true };
    })()`);
    check('PF05 f32 在 hex 进制下仍强制十进制（fmtVal/prefillVal/parseInputValueWith）', rPF05.ok, rPF05.detail);

    // 二、hexOf 位宽格式化与 Bytes 校验属性
    const rPF08 = await ev(`(()=>{
      const T = window.__ce2apkTest;
      function prng(a){return ()=>{a|=0;a=a+0x6D2B79F5|0;let t=Math.imul(a^a>>>15,1|a);t=t+Math.imul(t^t>>>7,61|t)^t;return ((t^t>>>14)>>>0)/4294967296;};}
      const rnd = prng(112233);
      const specs = [
        ['i8', 2, 'FF', '80', '7F', '00'],
        ['i16', 4, 'FFFF', '8000', '7FFF', '0000'],
        ['i32', 8, 'FFFFFFFF', '80000000', '7FFFFFFF', '00000000'],
      ];
      for (const [t, len, neg1, minH, maxH, zeroH] of specs) {
        if (T.hexOf(-1, t) !== neg1) return { ok: false, detail: t + ' -1 -> ' + T.hexOf(-1, t) };
        if (T.hexOf(T.typeMin(t), t) !== minH) return { ok: false, detail: t + ' min -> ' + T.hexOf(T.typeMin(t), t) };
        if (T.hexOf(T.typeMax(t), t) !== maxH) return { ok: false, detail: t + ' max -> ' + T.hexOf(T.typeMax(t), t) };
        if (T.hexOf(0, t) !== zeroH) return { ok: false, detail: t + ' 0 -> ' + T.hexOf(0, t) };
        const mn = T.typeMin(t), mx = T.typeMax(t);
        for (let i = 0; i < 100; i++) {
          const v = Math.floor(rnd() * (mx - mn + 1)) + mn;
          const h = T.hexOf(v, t);
          if (h.length !== len || !/^[0-9A-F]+$/.test(h)) {
            return { ok: false, detail: t + ' ' + v + ' -> "' + h + '" (len ' + h.length + ')' };
          }
        }
      }
      return { ok: true };
    })()`);
    check('PF08 hexOf 按位宽定长格式化（i8=2/i16=4/i32=8，负数补码 FF/FFFF/FFFFFFFF）', rPF08.ok, rPF08.detail);

    const rPF09 = await ev(`(()=>{
      const T = window.__ce2apkTest;
      function prng(a){return ()=>{a|=0;a=a+0x6D2B79F5|0;let t=Math.imul(a^a>>>15,1|a);t=t+Math.imul(t^t>>>7,61|t)^t;return ((t^t>>>14)>>>0)/4294967296;};}
      const rnd = prng(445566);
      const base = T.BASE + (T.SLOTS - 16) * 4;
      const saved = [];
      for (let i = 0; i < 16; i++) saved.push(T.readByte(base + i));
      const restore = () => { for (let i = 0; i < 16; i++) T.writeByte(base + i, saved[i]); };
      // 哨兵字节在前后
      const leftAddr = base, dataAddr = base + 1;
      for (let trial = 0; trial < 40; trial++) {
        const len = 1 + (trial % 8);
        const rightAddr = dataAddr + len;
        T.writeByte(leftAddr, 0xAA);
        T.writeByte(rightAddr, 0x55);
        const initBytes = [];
        for (let i = 0; i < len; i++) { const b = Math.floor(rnd() * 256); T.writeByte(dataAddr + i, b); initBytes.push(b); }
        const tokens = [];
        const expected = [];
        for (let i = 0; i < len; i++) {
          if (rnd() < 0.25) { tokens.push('??'); expected.push(initBytes[i]); }
          else { const nb = Math.floor(rnd() * 256); tokens.push(T.bhex(nb)); expected.push(nb); }
        }
        const ok = T.writeBytesHex(dataAddr, tokens.join(' '), len);
        if (!ok) { restore(); return { ok: false, detail: 'valid write rejected: ' + tokens.join(' ') }; }
        if (T.readByte(leftAddr) !== 0xAA || T.readByte(rightAddr) !== 0x55) {
          restore(); return { ok: false, detail: 'sentinel corrupted' };
        }
        for (let i = 0; i < len; i++) {
          if (T.readByte(dataAddr + i) !== expected[i]) {
            restore(); return { ok: false, detail: 'byte mismatch at ' + i };
          }
        }
        // 长度不匹配必须拒绝且零修改
        const wrongLenStr = tokens.concat(['DE']).join(' ');
        const beforeSnap = T.readBytesHex(dataAddr, len);
        if (T.writeBytesHex(dataAddr, wrongLenStr, len) !== false) {
          restore(); return { ok: false, detail: 'wrong length accepted' };
        }
        if (T.readBytesHex(dataAddr, len) !== beforeSnap || T.readByte(rightAddr) !== 0x55) {
          restore(); return { ok: false, detail: 'memory changed on rejected write' };
        }
      }
      // 非法 token 拒绝
      for (const bad of ['', '   ', 'GG', '123', '01 ZZ']) {
        if (T.parseBytePattern(bad) !== null) { restore(); return { ok: false, detail: 'bad pattern accepted: ' + bad }; }
      }
      restore();
      return { ok: true };
    })()`);
    check('PF09 Bytes 序列解析/通配写/长度拦截不写穿相邻哨兵字节（40 轮随机）', rPF09.ok, rPF09.detail);

    // =====================================================================
    // 进入游戏，测 UI 交互、状态机、布局与约束
    // =====================================================================
    await enterGameDirectly();

    // PF06：UI 切进制按「旧进制 + 类型」无损转换
    const rPF06 = await ev(`(async ()=>{
      const T = window.__ce2apkTest;
      const selType = document.querySelector('#selType');
      const valInput = document.querySelector('#valInput');
      const btnRadix = document.querySelector('#btnRadix');
      const testPairs = [
        ['i8',  '-1', 'FF'], ['i8', '-128', '80'], ['i8', '127', '7F'], ['i8', '-42', 'D6'],
        ['i16', '-1', 'FFFF'], ['i16', '-32768', '8000'], ['i16', '32767', '7FFF'], ['i16', '-256', 'FF00'],
        ['i32', '-1', 'FFFFFFFF'], ['i32', '-2147483648', '80000000'], ['i32', '100', '00000064'],
      ];
      for (const [t, decStr, hexStr] of testPairs) {
        selType.value = t; selType.dispatchEvent(new Event('change'));
        if (T.getState().radix !== 'dec') btnRadix.click();
        valInput.value = decStr;
        btnRadix.click(); // dec -> hex
        if (valInput.value !== hexStr) return { ok: false, detail: t + ' dec->hex: ' + decStr + ' got ' + valInput.value + ' expect ' + hexStr };
        btnRadix.click(); // hex -> dec
        if (valInput.value !== decStr) return { ok: false, detail: t + ' hex->dec: ' + hexStr + ' got ' + valInput.value + ' expect ' + decStr };
      }
      selType.value = 'i32'; selType.dispatchEvent(new Event('change'));
      valInput.value = '100';
      return { ok: true };
    })()`);
    check('PF06 切进制按「旧进制 + 类型」双向无损还原（i8 FF↔-1 / i16 FFFF↔-1 / i32 FFFFFFFF↔-1）', rPF06.ok, rPF06.detail);

    // PF07：f32 搜索单精度 Math.fround() 一致性
    const rPF07 = await ev(`(()=>{
      const T = window.__ce2apkTest;
      const slot = T.BASE + (T.SLOTS - 8) * 4;
      const origW = T.readVal(slot, 'i32');
      const selType = document.querySelector('#selType');
      const selAlign = document.querySelector('#selAlign');
      const valInput = document.querySelector('#valInput');
      selType.value = 'f32'; selType.dispatchEvent(new Event('change'));
      selAlign.value = '4';
      const floats = ['3.14', '0.1', '-7.7', '12.345', '0.3', '-987.654'];
      for (const s of floats) {
        T.writeVal(slot, 'f32', Number(s));
        valInput.value = s;
        document.querySelector('#btnFirst').click();
        const rows = [...document.querySelectorAll('.rrow .a')].map(el => el.textContent);
        if (!rows.includes(T.hex(slot))) {
          T.writeVal(slot, 'i32', origW);
          return { ok: false, detail: 'f32 search missed ' + s + ' at ' + T.hex(slot) };
        }
      }
      T.writeVal(slot, 'i32', origW);
      selType.value = 'i32'; selType.dispatchEvent(new Event('change'));
      valInput.value = '100';
      return { ok: true };
    })()`);
    check('PF07 f32 搜索经 Math.fround() 单精度对齐，非精确十进制浮点全命中', rPF07.ok, rPF07.detail);

    // =====================================================================
    // 三、键盘与输入状态机属性（R1/R2/R3 修复）
    // =====================================================================

    // PF10：校验失败保留输入且不收键盘（多类型越界 + 非整数 + hex超宽 + bytes长度不符 + editByte超255）
    await reload();
    await enterGameDirectly();
    const rPF10 = await ev(`(()=>{
      const T = window.__ce2apkTest;
      const addr = T.GOLD;
      const origGold = T.readVal(addr, 'i32');
      const press = str => {
        for (const ch of str) {
          const k = ch === '-' ? 'neg' : ch === '.' ? 'dot' : ch === ' ' ? 'sp' : ch;
          T.kpPress(k);
        }
      };
      // 准备 i8 / i16 / i32 / bytes 条目加入地址表
      const addWith = (type, len) => {
        document.querySelector('.tabs button[data-tab=search]').click();
        const selType = document.querySelector('#selType');
        selType.value = type; selType.dispatchEvent(new Event('change'));
        if (type === 'bytes') {
          document.querySelector('#valInput').value = T.readBytesHex(addr, len);
        } else {
          if (T.getState().radix !== 'dec') document.querySelector('#btnRadix').click();
          document.querySelector('#valInput').value = String(T.readVal(addr, type));
        }
        document.querySelector('#btnFirst').click();
        const rowBtn = document.querySelector('.rrow .add[data-addr="' + addr + '"]');
        if (rowBtn) rowBtn.click();
      };
      const cases = [
        { type: 'i8',  radix: 'dec', bad: '128' },
        { type: 'i8',  radix: 'dec', bad: '-129' },
        { type: 'i8',  radix: 'hex', bad: '100' },
        { type: 'i16', radix: 'dec', bad: '32768' },
        { type: 'i16', radix: 'dec', bad: '-32769' },
        { type: 'i32', radix: 'dec', bad: '2147483648' },
        { type: 'i32', radix: 'dec', bad: '-2147483649' },
        { type: 'bytes', len: 4, radix: 'dec', bad: '11 22' },
      ];
      for (const c of cases) {
        // 先清空地址表，只留 1 条当前类型的条目
        document.querySelector('.tabs button[data-tab=addr]').click();
        while (document.querySelector('.arow [data-r]')) document.querySelector('.arow [data-r]').click();
        addWith(c.type, c.len || 4);
        if (c.type !== 'bytes' && T.getState().radix !== c.radix) document.querySelector('#btnRadix').click();
        const beforeVal = document.querySelector('.arow .val').textContent;
        document.querySelector('.arow .val').click();
        T.kpPress('clr');
        press(c.bad);
        const typedBuf = document.querySelector('#kpVal').textContent;
        T.kpPress('ok');
        const stillOpen = document.querySelector('#keypad').classList.contains('on');
        const afterBuf = document.querySelector('#kpVal').textContent;
        const afterVal = document.querySelector('.arow .val').textContent;
        const entry = T.getState().addrEntries[0];
        T.hideKeypad();
        if (!stillOpen || afterBuf !== typedBuf || afterVal !== beforeVal || entry.orig !== null) {
          return { ok: false, detail: c.type + '/' + c.radix + ' bad=' + c.bad + ' open=' + stillOpen + ' buf=' + afterBuf + ' val=' + afterVal + ' orig=' + entry.orig };
        }
      }
      // editByte 输入 100（超 00~FF）也应保持键盘打开且保留输入
      const beforeB = T.readByte(addr);
      T.editByte(addr);
      press('100');
      T.kpPress('ok');
      const ebOpen = document.querySelector('#keypad').classList.contains('on');
      const ebBuf = document.querySelector('#kpVal').textContent;
      const afterB = T.readByte(addr);
      T.hideKeypad();
      if (!ebOpen || ebBuf !== '100' || afterB !== beforeB) {
        return { ok: false, detail: 'editByte 100 open=' + ebOpen + ' buf=' + ebBuf + ' byte=' + afterB };
      }
      T.writeVal(addr, 'i32', origGold);
      return { ok: true };
    })()`);
    check('PF10 校验失败一律保留输入、不收键盘、不污染原值与 orig（i8/i16/i32/hex/bytes/byte）', rPF10.ok, rPF10.detail);

    // PF11：commitKeypadIfOpen 在 search 目标下提交草稿（含正常输入与 AC 清空）并收键盘
    const rPF11 = await ev(`(()=>{
      const T = window.__ce2apkTest;
      document.querySelector('.tabs button[data-tab=search]').click();
      const selType = document.querySelector('#selType');
      selType.value = 'i32'; selType.dispatchEvent(new Event('change'));
      if (T.getState().radix !== 'dec') document.querySelector('#btnRadix').click();
      const inp = document.querySelector('#valInput');
      inp.value = '100';
      // 1) 正常草稿 90，不点确定直接点首次搜索
      inp.click();
      T.kpPress('9'); T.kpPress('0');
      const committed = T.commitKeypadIfOpen();
      if (!committed || inp.value !== '90' || document.querySelector('#keypad').classList.contains('on')) {
        return { ok: false, detail: 'draft commit failed: committed=' + committed + ' val=' + inp.value };
      }
      // 2) AC 清空草稿，commitKeypadIfOpen 也算提交，把输入框清掉
      inp.click();
      T.kpPress('7'); T.kpPress('clr');
      const committed2 = T.commitKeypadIfOpen();
      if (!committed2 || inp.value !== '' || document.querySelector('#keypad').classList.contains('on')) {
        return { ok: false, detail: 'AC clear commit failed: committed=' + committed2 + ' val=' + inp.value };
      }
      inp.value = '100';
      return { ok: true };
    })()`);
    check('PF11 commitKeypadIfOpen 在搜索目标下先提交草稿（含 AC 清空）再收键盘', rPF11.ok, rPF11.detail);

    // PF12：commitKeypadIfOpen 在非 search 目标（editByte / 地址编辑 / hexAddr）下不污染 #valInput
    const rPF12 = await ev(`(()=>{
      const T = window.__ce2apkTest;
      document.querySelector('.tabs button[data-tab=search]').click();
      const inp = document.querySelector('#valInput');
      inp.value = '100';
      // 场景 1：editByte（kpTarget='edit'）输入 AA 后不点确定直接触发 commitKeypadIfOpen
      T.editByte(T.GOLD);
      T.kpPress('A'); T.kpPress('A');
      if (T.getState().kpTarget !== 'edit') return { ok: false, detail: 'editByte target=' + T.getState().kpTarget };
      T.commitKeypadIfOpen();
      if (inp.value !== '100' || document.querySelector('#keypad').classList.contains('on')) {
        return { ok: false, detail: 'editByte polluted valInput: ' + inp.value };
      }
      // 场景 2：hexAddr（kpTarget='edit'）
      document.querySelector('.tabs button[data-tab=mem]').click();
      document.querySelector('#hexAddr').click();
      T.kpPress('D'); T.kpPress('E'); T.kpPress('A'); T.kpPress('D');
      T.commitKeypadIfOpen();
      if (inp.value !== '100' || document.querySelector('#keypad').classList.contains('on')) {
        return { ok: false, detail: 'hexAddr polluted valInput: ' + inp.value };
      }
      document.querySelector('.tabs button[data-tab=search]').click();
      return { ok: true };
    })()`);
    check('PF12 非搜索目标（editByte/hexAddr）下 commitKeypadIfOpen 收键盘且绝不污染搜索框', rPF12.ok, rPF12.detail);

    // PF13：切 Tab / 类型 / 扫描模式 / 进制 / 关面板 一律 hideKeypad 且清输入目标与回调
    const rPF13 = await ev(`(()=>{
      const T = window.__ce2apkTest;
      const openSearchKp = () => {
        document.querySelector('#panel').classList.remove('hidden');
        document.querySelector('.tabs button[data-tab=search]').click();
        document.querySelector('#valInput').disabled = false;
        document.querySelector('#valInput').click();
        T.kpPress('4'); T.kpPress('2');
      };
      const assertCleared = label => {
        const st = T.getState();
        const kpOn = document.querySelector('#keypad').classList.contains('on');
        const pnlOpen = document.querySelector('#panel').classList.contains('kp-open');
        if (kpOn || pnlOpen || st.kpTarget !== '' || st.hasKpCb || st.kpBuf !== '') {
          return label + ' leaked: kpOn=' + kpOn + ' pnlOpen=' + pnlOpen + ' target=' + JSON.stringify(st.kpTarget) + ' hasCb=' + st.hasKpCb + ' buf=' + JSON.stringify(st.kpBuf);
        }
        return null;
      };
      // 1) 切 Tab
      openSearchKp();
      document.querySelector('.tabs button[data-tab=addr]').click();
      let err = assertCleared('switchTab'); if (err) return { ok: false, detail: err };
      // 2) 切类型
      openSearchKp();
      const selType = document.querySelector('#selType');
      selType.value = 'i16'; selType.dispatchEvent(new Event('change'));
      err = assertCleared('selType.change'); if (err) return { ok: false, detail: err };
      selType.value = 'i32'; selType.dispatchEvent(new Event('change'));
      // 3) 切扫描模式
      openSearchKp();
      const selScan = document.querySelector('#selScan');
      selScan.value = 'unknown'; selScan.dispatchEvent(new Event('change'));
      err = assertCleared('selScan.change'); if (err) return { ok: false, detail: err };
      selScan.value = 'exact'; selScan.dispatchEvent(new Event('change'));
      // 4) 切进制
      openSearchKp();
      document.querySelector('#btnRadix').click();
      err = assertCleared('btnRadix.click'); if (err) return { ok: false, detail: err };
      document.querySelector('#btnRadix').click();
      // 5) 关面板
      openSearchKp();
      document.querySelector('#btnClose').click();
      err = assertCleared('btnClose.click'); if (err) return { ok: false, detail: err };
      document.querySelector('#ball').click();
      return { ok: true };
    })()`);
    check('PF13 切 Tab / 类型 / 模式 / 进制 / 关面板一律 hideKeypad 且清空输入目标与回调', rPF13.ok, rPF13.detail);

    // PF14：键盘预填首键替换 + ± 号预填/非预填翻转 + 退格 + AC
    const rPF14 = await ev(`(()=>{
      const T = window.__ce2apkTest;
      let res = null;
      // 1) 预填 100 → 按 ± 变 '-' → 再按 5 变 '-5' → 再按 ± 变 '5' → 再按 ± 变 '-5'
      T.openKeypad('int', '100', v => { res = v; }, 'test', 'edit');
      T.kpPress('neg');
      if (T.getState().kpBuf !== '-') return { ok: false, detail: 'prefill neg -> ' + T.getState().kpBuf };
      T.kpPress('5');
      if (T.getState().kpBuf !== '-5') return { ok: false, detail: 'after 5 -> ' + T.getState().kpBuf };
      T.kpPress('neg');
      if (T.getState().kpBuf !== '5') return { ok: false, detail: 'toggle + -> ' + T.getState().kpBuf };
      T.kpPress('neg');
      if (T.getState().kpBuf !== '-5') return { ok: false, detail: 'toggle - -> ' + T.getState().kpBuf };
      T.kpPress('del');
      if (T.getState().kpBuf !== '-') return { ok: false, detail: 'del -> ' + T.getState().kpBuf };
      T.kpPress('clr');
      if (T.getState().kpBuf !== '') return { ok: false, detail: 'clr -> ' + T.getState().kpBuf };
      // 2) 预填 100 → 首键 '7' 替换旧值 → '7' → 次键 '8' 追加 → '78'
      T.openKeypad('int', '100', v => { res = v; }, 'test', 'edit');
      T.kpPress('7'); T.kpPress('8');
      if (T.getState().kpBuf !== '78') return { ok: false, detail: 'replace -> ' + T.getState().kpBuf };
      T.kpPress('ok');
      if (res !== '78') return { ok: false, detail: 'ok cb -> ' + res };
      // 3) 浮点键盘防重复小数点
      T.openKeypad('float', '', v => { res = v; }, 'test', 'edit');
      T.kpPress('3'); T.kpPress('dot'); T.kpPress('1'); T.kpPress('dot'); T.kpPress('4');
      if (T.getState().kpBuf !== '3.14') return { ok: false, detail: 'double dot -> ' + T.getState().kpBuf };
      T.hideKeypad();
      return { ok: true };
    })()`);
    check('PF14 键盘预填首键替换 / ± 号正负幂等翻转 / 防双小数点 / ⌫ / AC 不变量', rPF14.ok, rPF14.detail);

    // PF15：F-705 搜索状态机联动 + 非法输入不冲掉 S.undo
    const rPF15 = await ev(`(()=>{
      const T = window.__ce2apkTest;
      const selScan = document.querySelector('#selScan');
      const selType = document.querySelector('#selType');
      const selAlign = document.querySelector('#selAlign');
      const valInput = document.querySelector('#valInput');
      const btnRadix = document.querySelector('#btnRadix');
      selType.value = 'i32'; selType.dispatchEvent(new Event('change'));
      selAlign.value = '2';
      // 1) 非精确模式禁用 valInput & btnRadix
      for (const m of ['unknown', 'changed', 'same', 'up', 'down']) {
        selScan.value = m; selScan.dispatchEvent(new Event('change'));
        if (!valInput.disabled || !btnRadix.disabled) {
          return { ok: false, detail: 'mode ' + m + ' should disable input & radix' };
        }
      }
      selScan.value = 'exact'; selScan.dispatchEvent(new Event('change'));
      if (valInput.disabled || btnRadix.disabled) return { ok: false, detail: 'exact should enable input & radix' };
      // 2) Bytes 锁 exact + align=1，切回整型恢复 align=2
      selType.value = 'bytes'; selType.dispatchEvent(new Event('change'));
      if (!selScan.disabled || selScan.value !== 'exact' || !selAlign.disabled || selAlign.value !== '1') {
        return { ok: false, detail: 'bytes lock failed' };
      }
      selType.value = 'i32'; selType.dispatchEvent(new Event('change'));
      if (selScan.disabled || selAlign.disabled || selAlign.value !== '2') {
        return { ok: false, detail: 'align not restored after bytes: ' + selAlign.value };
      }
      selAlign.value = '4';
      // 3) 非法输入发起搜索不冲掉 S.undo
      valInput.value = '100'; document.querySelector('#btnFirst').click();
      valInput.value = '90'; document.querySelector('#btnFirst').click();
      if (!T.getState().S.hasUndo) return { ok: false, detail: 'expected undo after 2nd scan' };
      valInput.value = ''; document.querySelector('#btnFirst').click(); // 非法空输入
      if (!T.getState().S.hasUndo || T.getState().S.cond.text !== '90') {
        return { ok: false, detail: 'invalid scan clobbered state/undo' };
      }
      valInput.value = '100';
      return { ok: true };
    })()`);
    check('PF15 F-705 搜索状态机联动（非精确禁输入/Bytes 锁对齐并还原/非法输入不冲 undo）', rPF15.ok, rPF15.detail);

    // =====================================================================
    // 四、尺寸、布局、触摸热区与层级约束（Headless getBoundingClientRect + 多视口）
    // =====================================================================

    await reload();
    await enterGameDirectly();

    // PF16：无 .pbody 类名冲突
    const rPF16 = await ev(`(()=>{
      const hasPbodyInPanel = !!document.querySelector('#panel .pbody');
      const pwrap = document.querySelector('#panel .pwrap');
      const pb = pwrap ? parseFloat(getComputedStyle(pwrap).paddingBottom) : -1;
      return { ok: !hasPbodyInPanel && pb === 0, detail: 'hasPbody=' + hasPbodyInPanel + ' pwrap.paddingBottom=' + pb };
    })()`);
    check('PF16 面板无 .pbody 类名冲突（.pwrap 底部 padding 为 0，不吃 Patcher 的 90px）', rPF16.ok, rPF16.detail);

    // PF17：竖屏桌面外壳（390×844）面板左右各留 8px、top=78、max-height 约束、不盖 HUD
    const rPF17 = await ev(`(()=>{
      const vp = document.querySelector('.viewport').getBoundingClientRect();
      const hud = document.querySelector('.hud').getBoundingClientRect();
      const pnl = document.querySelector('#panel').getBoundingClientRect();
      const leftGap = Math.round(pnl.left - vp.left);
      const rightGap = Math.round(vp.right - pnl.right);
      const topGap = Math.round(pnl.top - vp.top);
      const maxH = vp.height - 78 - 76;
      const cs = getComputedStyle(document.querySelector('#panel'));
      // 展开键盘后再测一次不超出 viewport
      document.querySelector('#valInput').click();
      const pnlOpen = document.querySelector('#panel').getBoundingClientRect();
      const okBtn = document.querySelector('#kpKeys [data-k=ok]').getBoundingClientRect();
      document.querySelector('#kpCancel').click();
      const ok = leftGap === 8 && rightGap === 8 && topGap === 78
        && pnl.height <= maxH + 1 && pnlOpen.height <= maxH + 1
        && pnl.top >= hud.bottom - 2
        && okBtn.bottom <= pnlOpen.bottom + 1 && pnlOpen.bottom <= vp.bottom + 1;
      return { ok, detail: 'L=' + leftGap + ' R=' + rightGap + ' T=' + topGap + ' H=' + Math.round(pnlOpen.height) + '/' + Math.round(maxH) + ' hudB=' + Math.round(hud.bottom) + ' pnlT=' + Math.round(pnl.top) + ' csMaxH=' + cs.maxHeight };
    })()`);
    check('PF17 竖屏面板左右各留 8px、top=78、max-height 约束且不盖 HUD、开键盘不越界', rPF17.ok, rPF17.detail);

    // PF20：键盘标题栏长标题防 3 行换行（竖屏）+ 防 40px 按钮被压扁（横屏）
    const rPF20 = await ev(`(()=>{
      document.querySelector('#valInput').click();
      document.querySelector('#kpTitle').textContent = '改 12 字节 @ 0x5234A8C8（原 5A 00 00 00 FF FF FF FF 01 02 03 04）';
      const tP = document.querySelector('#kpTitle').getBoundingClientRect();
      const cP = document.querySelector('#kpCancel').getBoundingClientRect();
      const vP = document.querySelector('#kpVal').getBoundingClientRect();
      const sameRowPortrait = Math.abs((tP.top + tP.height / 2) - (cP.top + cP.height / 2)) <= 6;
      const valBelowPortrait = vP.top >= cP.bottom - 2;
      const cancelWPortrait = Math.round(cP.width);

      // 切横屏
      document.querySelector('#btnRotate').click();
      const headL = document.querySelector('#keypad .head');
      const csHeadL = getComputedStyle(headL);
      const tL = document.querySelector('#kpTitle').getBoundingClientRect();
      const cL = document.querySelector('#kpCancel').getBoundingClientRect();
      const vL = document.querySelector('#kpVal').getBoundingClientRect();
      const singleRowLandscape = csHeadL.flexWrap === 'nowrap'
        && Math.abs((tL.top + tL.height / 2) - (cL.top + cL.height / 2)) <= 6
        && Math.abs((vL.top + vL.height / 2) - (cL.top + cL.height / 2)) <= 6;
      const cancelWLandscape = Math.round(cL.width);

      document.querySelector('#btnRotate').click();
      document.querySelector('#kpCancel').click();
      const ok = sameRowPortrait && valBelowPortrait && cancelWPortrait >= 40
        && singleRowLandscape && cancelWLandscape >= 40;
      return { ok, detail: 'P(sameRow=' + sameRowPortrait + ',valBelow=' + valBelowPortrait + ',cW=' + cancelWPortrait + ') L(singleRow=' + singleRowLandscape + ',cW=' + cancelWLandscape + ')' };
    })()`);
    check('PF20 键盘超长标题防 3 行换行（竖屏 2 行、横屏单行且关闭键严格保持 ≥40px）', rPF20.ok, rPF20.detail);

    // PF21：触摸热区下限（竖屏 + 横屏）
    const rPF21 = await ev(`(()=>{
      // 准备搜索结果 + 地址表条目 + hex 视图以量取各控件尺寸
      document.querySelector('#valInput').value = '100';
      document.querySelector('#btnFirst').click();
      const rrowAdd = document.querySelector('.rrow .add').getBoundingClientRect();
      const iconBtn = document.querySelector('#btnClose').getBoundingClientRect();
      const tabBtn = document.querySelector('.tabs button').getBoundingClientRect();
      const smallBtn = document.querySelector('#btnRadix').getBoundingClientRect();
      document.querySelector('#valInput').click();
      const kpKeyP = document.querySelector('#kpKeys button').getBoundingClientRect();
      document.querySelector('#kpCancel').click();

      document.querySelector('.rrow .add').click();
      const freezeLbl = document.querySelector('.arow .l2 label').getBoundingClientRect();
      document.querySelector('.tabs button[data-tab=mem]').click();
      const hexByte = document.querySelector('.hexline .hb').getBoundingClientRect();

      document.querySelector('#btnClose').click();
      const ballR = document.querySelector('#ball').getBoundingClientRect();
      document.querySelector('#ball').click();
      document.querySelector('.tabs button[data-tab=search]').click();

      // 横屏键盘按键热区
      document.querySelector('#btnRotate').click();
      document.querySelector('#valInput').click();
      const kpKeyL = document.querySelector('#kpKeys button').getBoundingClientRect();
      document.querySelector('#kpCancel').click();
      document.querySelector('#btnRotate').click();

      const checks = [
        ['ball', ballR.width >= 44 && ballR.height >= 44, ballR.width + 'x' + ballR.height],
        ['iconbtn', iconBtn.width >= 40 && iconBtn.height >= 40, iconBtn.width + 'x' + iconBtn.height],
        ['tab', tabBtn.height >= 40, tabBtn.height],
        ['rrow.add', rrowAdd.width >= 36 && rrowAdd.height >= 36, rrowAdd.width + 'x' + rrowAdd.height],
        ['btn.small', smallBtn.height >= 34, smallBtn.height],
        ['freezeLabel', freezeLbl.height >= 40, freezeLbl.height],
        ['hexByte', hexByte.width >= 34 && hexByte.height >= 30, hexByte.width + 'x' + hexByte.height],
        ['kpKeyPortrait', kpKeyP.height >= 34, kpKeyP.height],
        ['kpKeyLandscape', kpKeyL.height >= 38, kpKeyL.height],
      ];
      const bad = checks.filter(c => !c[1]).map(c => c[0] + '=' + c[2]);
      return { ok: bad.length === 0, detail: bad.join(', ') };
    })()`);
    check('PF21 触摸热区下限全部达标（悬浮球≥44 / 图标键≥40 / tab≥40 / 冻结标签≥40 / 横屏键盘≥38）', rPF21.ok, rPF21.detail);

    // PF22：z-index 层级全序不变量
    const rPF22 = await ev(`(()=>{
      const z = sel => parseInt(getComputedStyle(document.querySelector(sel)).zIndex, 10);
      const hud = z('.hud');
      const freeze = z('#freezeChip');
      const shop = z('.shop');
      const ball = z('#ball');
      const panel = z('#panel');
      const backdrop = z('#backdrop');
      const probe = z('#probeSheet');
      const undo = z('#undoChip');
      const toast = z('#toast');
      // 测穿透态下的球 z-index
      document.querySelector('#btnEye').click();
      const ballPass = parseInt(getComputedStyle(document.querySelector('#ball')).zIndex, 10);
      document.querySelector('#ball').click();
      const ok = hud < freeze && freeze < shop && shop < ball && ball < panel
        && panel < ballPass && ballPass < backdrop && backdrop < probe
        && probe < undo && undo < toast;
      return { ok, detail: [hud, freeze, shop, ball, panel, ballPass, backdrop, probe, undo, toast].join('<') };
    })()`);
    check('PF22 z-index 层级全序（hud < freeze < shop < ball < panel < 穿透球 < backdrop < probe < undo < toast）', rPF22.ok, rPF22.detail);

    // PF23：冻结角标 / 撤销 chip / hint / hud / actions 在竖屏和横屏下均互不遮挡
    await ev(`(()=>{
      document.querySelector('.tabs button[data-tab=addr]').click();
      if (!document.querySelector('[data-f="0"]').checked) document.querySelector('[data-f="0"]').click();
      // 制造一条 lastWrite 令 undoChip 展示
      document.querySelector('.arow .val').click();
      window.__ce2apkTest.kpPress('1'); window.__ce2apkTest.kpPress('2'); window.__ce2apkTest.kpPress('3');
      window.__ce2apkTest.kpPress('ok');
      document.querySelector('#btnClose').click();
    })()`);
    await sleep(420); // 等 300ms 定时器显示 freezeChip
    const rPF23 = await ev(`(()=>{
      const overlap = (a, b) => !(a.right <= b.left || b.right <= a.left || a.bottom <= b.top || b.bottom <= a.top);
      const checkLayout = label => {
        const fEl = document.querySelector('#freezeChip');
        const uEl = document.querySelector('#undoChip');
        if (!fEl.classList.contains('show') || !uEl.classList.contains('show')) {
          return label + ' chip not visible: freeze=' + fEl.classList.contains('show') + ' undo=' + uEl.classList.contains('show');
        }
        const fr = fEl.getBoundingClientRect();
        const un = uEl.getBoundingClientRect();
        const hi = document.querySelector('#hint').getBoundingClientRect();
        const hu = document.querySelector('.hud').getBoundingClientRect();
        const ac = document.querySelector('.actions').getBoundingClientRect();
        if (overlap(fr, hi)) return label + ' freeze overlaps hint';
        if (overlap(fr, hu)) return label + ' freeze overlaps hud';
        if (overlap(fr, un)) return label + ' freeze overlaps undo';
        if (overlap(un, ac)) return label + ' undo overlaps actions';
        return null;
      };
      const e1 = checkLayout('portrait');
      if (e1) return { ok: false, detail: e1 };
      document.querySelector('#btnRotate').click();
      const e2 = checkLayout('landscape');
      document.querySelector('#btnRotate').click();
      if (e2) return { ok: false, detail: e2 };
      return { ok: true };
    })()`);
    check('PF23 竖屏与横屏下冻结角标不遮 hint/hud，且与撤销 chip、底部按钮零重叠', rPF23.ok, rPF23.detail);

    // PF18 + PF19 + PF24：多视口（移动媒体查询竖屏 390×844 / 横屏 844×390 / 窄横屏 460×320 / autoOrient）
    // 1) 844×390 桌面横屏 + 460×320 窄横屏（min(480px, 100%-16) + 确定键不裁切 + max-height:none）
    const rPF19a = await ev(`(()=>{
      document.querySelector('#ball').click();
      document.querySelector('.tabs button[data-tab=search]').click();
      document.querySelector('#btnRotate').click();
      const phoneR = document.querySelector('.phone').getBoundingClientRect();
      const pnlClosed = document.querySelector('#panel').getBoundingClientRect();
      document.querySelector('#valInput').click();
      const pnlOpen = document.querySelector('#panel').getBoundingClientRect();
      const kpR = document.querySelector('#keypad').getBoundingClientRect();
      const kpCs = getComputedStyle(document.querySelector('#keypad'));
      const okR = document.querySelector('#kpKeys [data-k=ok]').getBoundingClientRect();
      const ok = Math.round(pnlClosed.width) === 300
        && Math.round(phoneR.right - pnlClosed.right) === 8
        && Math.round(pnlOpen.width) === 480
        && Math.round(kpR.width) === 220
        && kpCs.maxHeight === 'none'
        && okR.right <= pnlOpen.right + 1 && okR.bottom <= pnlOpen.bottom + 1;
      document.querySelector('#kpCancel').click();
      document.querySelector('#btnRotate').click();
      return { ok, detail: 'closedW=' + Math.round(pnlClosed.width) + ' openW=' + Math.round(pnlOpen.width) + ' kpW=' + Math.round(kpR.width) + ' kpMaxH=' + kpCs.maxHeight + ' okB=' + Math.round(okR.bottom) + '/' + Math.round(pnlOpen.bottom) };
    })()`);
    // 切移动窄横屏视口 460×375 测 min(480px, 100%-16) 生效且确定键完全不裁切
    await send('Emulation.setDeviceMetricsOverride', { width: 460, height: 375, deviceScaleFactor: 2, mobile: true });
    await reload();
    await enterGameDirectly();
    const rPF19b = await ev(`(()=>{
      const isLand = document.querySelector('.phone').classList.contains('landscape');
      document.querySelector('#valInput').click();
      const vp = document.querySelector('.viewport').getBoundingClientRect();
      const pnl = document.querySelector('#panel').getBoundingClientRect();
      const okBtn = document.querySelector('#kpKeys [data-k=ok]').getBoundingClientRect();
      const ok = isLand && Math.round(pnl.width) === Math.round(vp.width - 16)
        && pnl.left >= vp.left + 7
        && okBtn.right <= vp.right + 1 && okBtn.bottom <= vp.bottom + 1;
      return { ok, detail: 'isLand=' + isLand + ' pnlW=' + Math.round(pnl.width) + '/' + Math.round(vp.width - 16) + ' okB=' + Math.round(okBtn.bottom) + '/' + Math.round(vp.bottom) };
    })()`);
    // 超矮横屏 460×320：.kp-inline 允许滚动且滚到底后确定键完全可见
    await send('Emulation.setDeviceMetricsOverride', { width: 460, height: 320, deviceScaleFactor: 2, mobile: true });
    await reload();
    await enterGameDirectly();
    const rPF19c = await ev(`(()=>{
      document.querySelector('#valInput').click();
      const kp = document.querySelector('#keypad');
      kp.scrollTop = kp.scrollHeight;
      const kpR = kp.getBoundingClientRect();
      const okBtn = document.querySelector('#kpKeys [data-k=ok]').getBoundingClientRect();
      const ov = getComputedStyle(kp).overflowY;
      const ok = (ov === 'auto' || ov === 'scroll') && okBtn.bottom <= kpR.bottom + 1;
      return { ok, detail: 'ov=' + ov + ' okB=' + Math.round(okBtn.bottom) + '/' + Math.round(kpR.bottom) };
    })()`);
    check('PF19 横屏面板/键盘宽度上限 min(480px, 100%-16)、kp-inline max-height:none、窄横屏确定键不裁切',
          rPF19a.ok && rPF19b.ok && rPF19c.ok,
          [rPF19a.ok ? '' : '844x390:' + rPF19a.detail, rPF19b.ok ? '' : '460x375:' + rPF19b.detail, rPF19c.ok ? '' : '460x320:' + rPF19c.detail].filter(Boolean).join(' | '));

    // PF18：移动端竖屏媒体查询（390×844 mobile）面板 top=74px 不被顶回 8px 盖 HUD
    await send('Emulation.setDeviceMetricsOverride', { width: 390, height: 844, deviceScaleFactor: 2, mobile: true });
    await reload();
    await enterGameDirectly();
    const rPF18 = await ev(`(()=>{
      const isLand = document.querySelector('.phone').classList.contains('landscape');
      const vp = document.querySelector('.viewport').getBoundingClientRect();
      const hud = document.querySelector('.hud').getBoundingClientRect();
      const pnl = document.querySelector('#panel').getBoundingClientRect();
      const ok = !isLand && Math.round(pnl.top - vp.top) === 74 && Math.round(pnl.left - vp.left) === 8
        && Math.round(vp.right - pnl.right) === 8 && pnl.top >= hud.bottom - 2;
      return { ok, detail: 'isLand=' + isLand + ' pnlTop=' + Math.round(pnl.top - vp.top) + ' hudB=' + Math.round(hud.bottom) };
    })()`);
    check('PF18 移动竖屏媒体查询（≤960px）面板保持 top=74px 不被顶回 8px 盖住 HUD', rPF18.ok, rPF18.detail);

    // PF24：autoOrient 与 #btnRotate 手动旋转不打架
    await send('Emulation.setDeviceMetricsOverride', { width: 667, height: 375, deviceScaleFactor: 2, mobile: true });
    await reload();
    await enterGameDirectly();
    const rPF24 = await ev(`(()=>{
      const ph = document.querySelector('.phone');
      const autoLand = ph.classList.contains('landscape');
      document.querySelector('#btnRotate').click(); // 手动切回竖屏
      const afterManual = ph.classList.contains('landscape');
      window.dispatchEvent(new Event('resize'));    // 模拟再次 resize
      const afterResize = ph.classList.contains('landscape');
      return { ok: autoLand && !afterManual && !afterResize && window.__manualOrient === true,
               detail: 'autoLand=' + autoLand + ' afterManual=' + afterManual + ' afterResize=' + afterResize };
    })()`);
    check('PF24 手机横屏自动切 .landscape，手动旋转后 resize 不会被 autoOrient 打回', rPF24.ok, rPF24.detail);

    // 恢复桌面视口
    await send('Emulation.clearDeviceMetricsOverride');
    await reload();
    await enterGameDirectly();

    // =====================================================================
    // 五、边界写入、冻结、探针、撤销、穿透与商店状态机不串
    // =====================================================================

    // PF25：i8 / i16 / i32 全类型边界写入（min/max 成功读回；min-1/max+1 拒绝且不破坏原值与相邻字节）
    const rPF25 = await ev(`(()=>{
      const T = window.__ce2apkTest;
      const addr = T.BASE + (T.SLOTS - 20) * 4;
      const origW = T.readVal(addr, 'i32');
      const origNext = T.readVal(addr + 4, 'i32');
      const press = str => { for (const ch of str) T.kpPress(ch === '-' ? 'neg' : ch); };
      for (const t of ['i8', 'i16', 'i32']) {
        T.writeVal(addr, 'i32', 0);
        T.writeVal(addr + 4, 'i32', 0x12345678);
        // 加入地址表
        document.querySelector('.tabs button[data-tab=addr]').click();
        while (document.querySelector('.arow [data-r]')) document.querySelector('.arow [data-r]').click();
        document.querySelector('.tabs button[data-tab=search]').click();
        const selType = document.querySelector('#selType');
        selType.value = t; selType.dispatchEvent(new Event('change'));
        if (T.getState().radix !== 'dec') document.querySelector('#btnRadix').click();
        document.querySelector('#valInput').value = '0';
        document.querySelector('#btnFirst').click();
        const addBtn = document.querySelector('.rrow .add[data-addr="' + addr + '"]');
        if (!addBtn) { T.writeVal(addr, 'i32', origW); T.writeVal(addr + 4, 'i32', origNext); return { ok: false, detail: 'cannot add ' + t }; }
        addBtn.click();

        const mn = T.typeMin(t), mx = T.typeMax(t);
        // 合法极值写入：min 和 max 必须成功并精确读回
        for (const v of [mn, mx]) {
          document.querySelector('.arow .val').click();
          T.kpPress('clr'); press(String(v)); T.kpPress('ok');
          if (T.readVal(addr, t) !== v || T.readVal(addr + 4, 'i32') !== 0x12345678) {
            T.writeVal(addr, 'i32', origW); T.writeVal(addr + 4, 'i32', origNext);
            return { ok: false, detail: t + ' boundary ' + v + ' read=' + T.readVal(addr, t) };
          }
        }
        // 越界极值：min-1 和 max+1 必须拒绝且值保持 mx
        for (const bad of [mn - 1, mx + 1]) {
          document.querySelector('.arow .val').click();
          T.kpPress('clr'); press(String(bad)); T.kpPress('ok');
          const stillOpen = document.querySelector('#keypad').classList.contains('on');
          T.hideKeypad();
          if (!stillOpen || T.readVal(addr, t) !== mx || T.readVal(addr + 4, 'i32') !== 0x12345678) {
            T.writeVal(addr, 'i32', origW); T.writeVal(addr + 4, 'i32', origNext);
            return { ok: false, detail: t + ' out-of-range ' + bad + ' not rejected' };
          }
        }
      }
      T.writeVal(addr, 'i32', origW);
      T.writeVal(addr + 4, 'i32', origNext);
      return { ok: true };
    })()`);
    check('PF25 i8/i16/i32 边界值（min/max）精确写入读回，min-1/max+1 严格拦截且不写穿相邻字', rPF25.ok, rPF25.detail);

    // PF26：冻结状态机不串（冻结抵抗游戏修改 + 冻结中改值同步更新 freezeVal + 还原自动解冻）
    await reload();
    await enterGameDirectly();
    await ev(`(()=>{
      document.querySelector('#valInput').value = '100';
      document.querySelector('#btnFirst').click();
      document.querySelector('.rrow .add[data-addr="' + window.__ce2apkTest.GOLD + '"]').click();
      // 开启冻结（此时 GOLD = 100）
      document.querySelector('[data-f="0"]').click();
    })()`);
    // 游戏花钱 -10 → 等 220ms 应被冻结回写为 100
    await click('[data-act=spend]');
    await sleep(220);
    const goldAfterFrozenSpend = await ev(`window.__ce2apkTest.readVal(window.__ce2apkTest.GOLD, 'i32')`);
    // 冻结中手动改成 250 → 等 220ms 应保持 250（freezeVal 同步更新，不被旧值 100 写回）
    await ev(`(()=>{
      document.querySelector('.arow .val').click();
      for (const k of ['2','5','0','ok']) window.__ce2apkTest.kpPress(k);
    })()`);
    await sleep(220);
    const goldAfterFrozenEdit = await ev(`window.__ce2apkTest.readVal(window.__ce2apkTest.GOLD, 'i32')`);
    // 点「还原」→ 自动解除冻结并恢复为 100，再花钱 -10 应真的变 90（不再被冻结回写）
    await click('[data-u="0"]');
    await sleep(160);
    const afterRestoreState = await ev(`({ val: window.__ce2apkTest.readVal(window.__ce2apkTest.GOLD, 'i32'), frozen: window.__ce2apkTest.getState().addrEntries[0].frozen })`);
    await click('[data-act=spend]');
    await sleep(200);
    const goldAfterUnfrozenSpend = await ev(`window.__ce2apkTest.readVal(window.__ce2apkTest.GOLD, 'i32')`);
    check('PF26 冻结状态机不串（冻结回写 / 冻结中改值同步更新 freezeVal / 还原自动解冻）',
          goldAfterFrozenSpend === 100 && goldAfterFrozenEdit === 250
          && afterRestoreState.val === 100 && afterRestoreState.frozen === false
          && goldAfterUnfrozenSpend === 90,
          `frozenSpend=${goldAfterFrozenSpend} frozenEdit=${goldAfterFrozenEdit} restore=${JSON.stringify(afterRestoreState)} afterSpend=${goldAfterUnfrozenSpend}`);

    // PF27：探针 × 冻结 × clamp 状态机不串
    await reload();
    await enterGameDirectly();
    const rPF27 = await ev(`(async ()=>{
      const T = window.__ce2apkTest;
      document.querySelector('#valInput').value = '100';
      document.querySelector('#btnFirst').click();
      document.querySelector('.rrow .add[data-addr="' + T.HP + '"]').click();
      document.querySelector('.tabs button[data-tab=search]').click();
      document.querySelector('.rrow .add[data-addr="' + T.GOLD + '"]').click();
      // 此时 addrEntries[0]=HP, [1]=GOLD
      // 1) 冻结 HP 后探针 → 冻结优先，隐藏 prFollow
      document.querySelector('[data-f="0"]').click();
      document.querySelector('[data-p="0"]').click();
      const vFrozen = document.querySelector('#prVerdict').innerText;
      const followFrozen = getComputedStyle(document.querySelector('#prFollow')).display;
      document.querySelector('#prClose').click();
      if (!vFrozen.includes('冻结') || followFrozen !== 'none') {
        return { ok: false, detail: 'frozen probe wrong: ' + vFrozen.slice(0, 40) + ' follow=' + followFrozen };
      }
      // 2) 解冻 HP，受伤到 90 后再探针 → 报 clamp 上限 100（MAXHP）而非 90，显示 prFollow，点击后切回搜索并搜出结果
      document.querySelector('[data-f="0"]').click();
      document.querySelector('[data-act=hurt]').click(); // HP 100 -> 90
      document.querySelector('[data-p="0"]').click();
      const vHp = document.querySelector('#prVerdict').innerText;
      const followHp = getComputedStyle(document.querySelector('#prFollow')).display;
      if (!vHp.includes('100') || vHp.includes('上限 = 90') || followHp === 'none') {
        return { ok: false, detail: 'hp probe wrong: ' + vHp.slice(0, 60) + ' follow=' + followHp };
      }
      document.querySelector('#prFollow').click();
      const onSearchTab = document.querySelector('#pane-search').classList.contains('on');
      const followedVal = document.querySelector('#valInput').value;
      const followedHits = T.getState().S.candLen;
      if (!onSearchTab || followedVal !== '100' || followedHits <= 0) {
        return { ok: false, detail: 'prFollow failed: tab=' + onSearchTab + ' val=' + followedVal + ' hits=' + followedHits };
      }
      // 3) 稳定条目（GOLD）探针 → 报稳定且隐藏 prFollow
      document.querySelector('.tabs button[data-tab=addr]').click();
      document.querySelector('[data-p="1"]').click();
      const vGold = document.querySelector('#prVerdict').innerText;
      const followGold = getComputedStyle(document.querySelector('#prFollow')).display;
      document.querySelector('#prClose').click();
      if (!vGold.includes('稳定') || followGold !== 'none') {
        return { ok: false, detail: 'gold probe wrong: ' + vGold.slice(0, 40) + ' follow=' + followGold };
      }
      return { ok: true };
    })()`);
    check('PF27 探针 × 冻结 × clamp 状态机不串（冻结优先 / HP 上限取 MAXHP 且可跟搜 / 稳定项隐藏跟搜）', rPF27.ok, rPF27.detail);

    // PF28：editByte 不污染地址表条目的 orig（R3 修复）且 undoChip 精确撤销单字节
    const rPF28 = await ev(`(()=>{
      const T = window.__ce2apkTest;
      // 把 GOLD 设成 0x00000164 (= 356)，低字节是 0x64
      T.writeVal(T.GOLD, 'i32', 356);
      document.querySelector('.tabs button[data-tab=addr]').click();
      while (document.querySelector('.arow [data-r]')) document.querySelector('.arow [data-r]').click();
      document.querySelector('.tabs button[data-tab=search]').click();
      document.querySelector('#valInput').value = '356';
      document.querySelector('#btnFirst').click();
      document.querySelector('.rrow .add[data-addr="' + T.GOLD + '"]').click();

      // 用 editByte 把低字节从 0x64 改成 0x00 → 整条值变 256，但 orig 必须是 356（而非单字节 0x64=100）
      T.editByte(T.GOLD);
      T.kpPress('0'); T.kpPress('0'); T.kpPress('ok');
      const afterEdit = T.readVal(T.GOLD, 'i32');
      const origSaved = T.getState().addrEntries[0].orig;
      if (afterEdit !== 256 || origSaved !== 356) {
        return { ok: false, detail: 'afterEdit=' + afterEdit + ' origSaved=' + origSaved + ' (expect 256 / 356)' };
      }
      // 点 undoChip 撤销单字节 → 回到 356
      document.querySelector('#undoChip').click();
      const afterUndo = T.readVal(T.GOLD, 'i32');
      if (afterUndo !== 356) return { ok: false, detail: 'afterUndo=' + afterUndo };
      return { ok: true };
    })()`);
    check('PF28 editByte 修改地址表首字节不以单字节值污染 orig（保留整条原值且 undoChip 精确恢复）', rPF28.ok, rPF28.detail);

    // PF29：穿透态 × 冻结角标 × 悬浮球不死锁、穿透退出键不半缩进
    await reload();
    await enterGameDirectly();
    await ev(`(()=>{
      const T = window.__ce2apkTest;
      document.querySelector('#valInput').value = '100';
      document.querySelector('#btnFirst').click();
      document.querySelector('.rrow .add[data-addr="' + T.GOLD + '"]').click();
      document.querySelector('[data-f="0"]').click(); // 冻结
      document.querySelector('#btnClose').click();     // 收起面板让 freezeChip 显示
    })()`);
    await sleep(420);
    // 打开面板再切穿透态，等 2.1s 验证穿透退出球不半缩进，然后强行让 freezeChip 显示并点击验证自动 exitPassThrough
    await ev(`(()=>{
      document.querySelector('#ball').click();
      document.querySelector('#btnEye').click();
    })()`);
    await sleep(2100); // 超过 1.8s sinkNow 阈值
    const rPF29 = await ev(`(()=>{
      const gameR = document.querySelector('.game').getBoundingClientRect();
      const ballR = document.querySelector('#ball').getBoundingClientRect();
      const notSunk = ballR.right <= gameR.right - 2 && ballR.left >= gameR.left + 2;
      const isPassBefore = document.querySelector('#panel').style.pointerEvents === 'none';
      // 模拟穿透态下点 freezeChip（即使当时隐藏也验证其点击处理能安全 exitPassThrough）
      document.querySelector('#freezeChip').click();
      const isPassAfter = document.querySelector('#panel').style.pointerEvents === 'none';
      const panelVisible = !document.querySelector('#panel').classList.contains('hidden');
      const onAddrTab = document.querySelector('#pane-addr').classList.contains('on');
      const ballReset = document.querySelector('#ball').style.zIndex === '';
      return { ok: notSunk && isPassBefore && !isPassAfter && panelVisible && onAddrTab && ballReset,
               detail: 'notSunk=' + notSunk + ' passBefore=' + isPassBefore + ' passAfter=' + isPassAfter + ' panelVis=' + panelVisible + ' addrTab=' + onAddrTab };
    })()`);
    check('PF29 穿透态退出球 2s 后不半缩进，且穿透态点冻结角标自动 exitPassThrough 不死锁', rPF29.ok, rPF29.detail);

    // PF30：hex 视图一行 4 字节竖屏不横向溢出 + 改商店字节同步刷新商店与 HUD
    const rPF30 = await ev(`(()=>{
      const T = window.__ce2apkTest;
      document.querySelector('.tabs button[data-tab=mem]').click();
      document.querySelector('#hexAddr').value = T.hex(T.SHOP_BASE).slice(2);
      document.querySelector('#btnHexGo').click();
      const hexView = document.querySelector('#hexView');
      const noOverflow = hexView.scrollWidth <= hexView.clientWidth + 2;
      const bytesPerLine = document.querySelector('.hexline').querySelectorAll('.hb').length;
      // 改第 1 件商品 itemId: 01 -> 04（龙鳞甲），price: 0A -> 01（1 金币）
      T.editByte(T.SHOP_BASE);
      T.kpPress('0'); T.kpPress('4'); T.kpPress('ok');
      T.editByte(T.SHOP_BASE + 2);
      T.kpPress('0'); T.kpPress('1'); T.kpPress('ok');
      document.querySelector('#btnClose').click();
      document.querySelector('[data-act=shop]').click();
      const shopText = document.querySelector('#shopRows').innerText;
      const synced = shopText.includes('龙鳞甲') && shopText.includes('1 金币');
      document.querySelector('#shopClose').click();
      return { ok: noOverflow && bytesPerLine === 4 && synced,
               detail: 'scrollW=' + hexView.scrollWidth + '/' + hexView.clientWidth + ' bpl=' + bytesPerLine + ' synced=' + synced };
    })()`);
    check('PF30 hex 视图每行 4 字节在 390px 竖屏无横向溢出，改商店字节同步刷新商店与 HUD', rPF30.ok, rPF30.detail);

    console.log(`\n属性测试：${pass} 通过 / ${fail} 失败`);
    if (fail) {
      console.log('\n失败项：\n' + failures.map(f => ' - ' + f).join('\n'));
      await cleanup();
      process.exit(1);
    }
    await cleanup();
  } catch (err) {
    console.error('运行异常：', err);
    await cleanup();
    process.exit(1);
  }
}

main();
