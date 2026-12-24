// A headless Edge / Chrome driven over the DevTools protocol, without any package: env BROWSER = the exe (default: Edge).
import { spawn, execFileSync } from 'node:child_process';
import { mkdtempSync, writeFileSync, rmSync } from 'node:fs';
import os from 'node:os';
import path from 'node:path';

const sleep = ms => new Promise(r => setTimeout(r, ms));
export async function openBrowser({ width = 1280, height = 800, seconds = 85, args = [] } = {}) {
  const exe = process.env.BROWSER || 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe', dir = mkdtempSync(path.join(os.tmpdir(), 'cdp-'));
  const port = 9400 + Math.floor(Math.random() * 500);
  spawn(exe, ['--headless=new', '--no-first-run', '--hide-scrollbars', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', `--remote-debugging-port=${port}`, `--user-data-dir=${dir}`, ...args, 'about:blank'], { stdio: 'ignore' });
  let v = null;
  for (let i = 0; i < 80 && !v; i++) { await sleep(200); try { v = await (await fetch(`http://127.0.0.1:${port}/json/version`)).json(); } catch { /* not up yet */ } }
  if (!v) throw new Error('browser did not start');
  const conn = async url => {
    const ws = new WebSocket(url), wait = new Map(), on = [];
    await new Promise(r => { ws.onopen = r; });
    let n = 0;
    ws.onmessage = e => { const m = JSON.parse(e.data); if (m.id) { wait.get(m.id)(m); wait.delete(m.id); } else for (const f of on) f(m); };
    return { send: (method, params = {}) => new Promise((r, j) => { wait.set(++n, m => (m.error ? j(new Error(method + ': ' + m.error.message)) : r(m.result))); ws.send(JSON.stringify({ id: n, method, params })); }), on: f => on.push(f) };
  };
  const B = await conn(v.webSocketDebuggerUrl), pid = (await B.send('SystemInfo.getProcessInfo')).processInfo.find(p => p.type === 'browser').id;
  const close = () => {
    try { if (process.platform === 'win32') execFileSync('taskkill', ['/F', '/T', '/PID', String(pid)], { stdio: 'ignore' }); else process.kill(pid); } catch { /* gone already */ }
    for (let i = 0; i < 5; i++) { try { rmSync(dir, { recursive: true, force: true, maxRetries: 5, retryDelay: 200 }); break; } catch { /* still held */ } }
  };
  setTimeout(() => { console.log('FAIL out of time'); close(); process.exit(1); }, seconds * 1000).unref();
  const t = await (await fetch(`http://127.0.0.1:${port}/json/new?about:blank`, { method: 'PUT' })).json(), P = await conn(t.webSocketDebuggerUrl), errors = [];
  P.on(m => {
    if (m.method === 'Runtime.exceptionThrown') errors.push((m.params.exceptionDetails.exception || {}).description || m.params.exceptionDetails.text);
    if (m.method === 'Runtime.consoleAPICalled' && ['error', 'warning'].includes(m.params.type)) { const s = m.params.args.map(a => a.value || a.description).join(' '); if (!/THREE\.|GPU stall|WebGL/.test(s)) errors.push(s); }
  });
  await P.send('Page.enable'); await P.send('Runtime.enable');
  const size = (w, h, mobile = false) => P.send('Emulation.setDeviceMetricsOverride', { width: w, height: h, deviceScaleFactor: 1, mobile });
  await size(width, height);
  /** run a function in the page with JSON arguments; its (awaited) value comes back */
  const run = async (fn, ...args) => {
    const r = await P.send('Runtime.evaluate', { expression: `(${fn})(...${JSON.stringify(args)})`, awaitPromise: true, returnByValue: true, userGesture: true });
    if (r.exceptionDetails) throw new Error((r.exceptionDetails.exception || {}).description || r.exceptionDetails.text);
    return r.result.value;
  };
  const until = async (fn, ms = 40000, ...args) => { const t0 = Date.now(); for (;;) { if (await run(fn, ...args)) return; if (Date.now() - t0 > ms) throw new Error('waited too long for ' + fn); await sleep(120); } };
  const shot = async file => { const s = await P.send('Page.captureScreenshot', { format: 'png' }); writeFileSync(file, Buffer.from(s.data, 'base64')); };
  /** real input: mouse('Pressed' | 'Moved' | 'Released', x, y), touch('Start' | 'Move' | 'End', [[x, y], ...]) */
  let down = false;
  const mouse = (type, x, y) => { if (type !== 'Moved') down = type === 'Pressed'; return P.send('Input.dispatchMouseEvent', { type: 'mouse' + type, x, y, button: type === 'Moved' && !down ? 'none' : 'left', buttons: down ? 1 : 0, clickCount: type === 'Moved' ? 0 : 1 }); };
  const touch = (type, pts = []) => P.send('Input.dispatchTouchEvent', { type: 'touch' + type, touchPoints: pts.map(([x, y], id) => ({ x, y, id })) });
  /** put files of this computer into a file input */
  const pick = async (sel, ...files) => { const { root } = await P.send('DOM.getDocument'), { nodeId } = await P.send('DOM.querySelector', { nodeId: root.nodeId, selector: sel }); await P.send('DOM.setFileInputFiles', { nodeId, files }); };
  return { mouse, touch, pick, cdp: P.send, browser: B.send, go: async url => { await P.send('Page.navigate', { url }); await sleep(600); }, run, until, shot, size, sleep, errors, close };
}
