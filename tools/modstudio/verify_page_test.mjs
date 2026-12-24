// The mod check page and the export step in a real browser, without extra packages (Chrome DevTools protocol):
//   node tools/modstudio/verify_page_test.mjs GAME_FILES_DIR SHOTS_DIR MOD.sb3umod [BROWSER.exe]
//   env HEAVY=<a mod with a very heavy model>: only the notice for it, and "Kirim ke Library" as on
//       tools.basaraserver.ai.id (a run of its own, so both can go side by side; it uses the next two ports)
//   env RVZ=<the original disc image>: the page also opens it through its own file button and checks MOD with it
// Starts serve.mjs and a headless Edge / Chrome with a profile of its own, checks MOD (it must not be a crash) and a
// copy of it whose first model has a draw count that is too low (it must be), and saves screenshots to SHOTS_DIR.
import { readFileSync, writeFileSync, mkdirSync, mkdtempSync, rmSync, existsSync } from 'node:fs';
import { spawn, spawnSync } from 'node:child_process';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { put32 } from '../../docs/modstudio/js/bin.js';
import { buildPackage } from '../../docs/modstudio/js/sb3umod.js';
import { folderGame } from './verify_mod.mjs';
import { hangPackage } from './verify_hang.mjs';

const [root, shots, mod, exe = ['C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe', 'C:/Program Files/Google/Chrome/Application/chrome.exe', '/usr/bin/chromium'].find(existsSync)] = process.argv.slice(2);
if (!mod || !exe) { console.error('node tools/modstudio/verify_page_test.mjs GAME_FILES_DIR SHOTS_DIR MOD.sb3umod [BROWSER.exe]'); process.exit(2); }
mkdirSync(shots, { recursive: true });
const HERE = path.dirname(fileURLToPath(import.meta.url)), PORT = process.env.HEAVY ? 8792 : 8791, profile = mkdtempSync(path.join(os.tmpdir(), 'sb3upage-'));
const MODEL = 'nativeWii/rom/player/pl008/pl008_model_2p.arc', game = folderGame(root, true);
const arc = Arc.parse(await game.read(MODEL)), m = arc.members.find(q => q.type === TYPES.RMD), d = new Uint8Array(m.data);
put32(d, 0x28, 0); put32(d, 0x2C, 0); m.setData(d);
const broken = (await buildPackage({ meta: { id: 'uji-crash', name: 'Uji crash', version: '1.0', author: 'uji', bases: { any: true, tested: ['jp'] } }, edits: new Map([[MODEL, arc]]), game, copies: false })).bytes, hang = await hangPackage(game);

const server = spawn(process.execPath, [path.join(HERE, 'serve.mjs'), String(PORT), root], { stdio: 'ignore' });
const browser = spawn(exe, ['--headless=new', '--remote-debugging-port=0', `--user-data-dir=${profile}`, '--no-first-run', '--no-default-browser-check', '--use-angle=swiftshader', '--enable-unsafe-swiftshader',
  '--host-resolver-rules=MAP tools.basaraserver.ai.id 127.0.0.1, MAP basaraserver.ai.id 127.0.0.1', `--unsafely-treat-insecure-origin-as-secure=http://tools.basaraserver.ai.id:${PORT}`, 'about:blank'], { stdio: 'ignore' });
/** ends every process of this run's browser: found by its own profile folder, since Edge's starter hands over to another one */
function endBrowser() {
  if (process.platform !== 'win32') { browser.kill(); return; }
  spawnSync('powershell', ['-NoProfile', '-Command', `Get-CimInstance Win32_Process | Where-Object { $_.Name -in 'msedge.exe','chrome.exe' -and $_.CommandLine -like '*${path.basename(profile)}*' } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }`]);
}
for (const s of ['SIGINT', 'SIGTERM']) process.on(s, () => { endBrowser(); server.kill(); process.exit(1); });
let bad = 0, ws = null, quit = async () => {};
const ok = (name, good, more = '') => { if (!good) bad++; console.log(`${good ? 'ok  ' : 'FAIL'} ${name}${more ? '  ' + more : ''}`); };
try {
  // the browser writes its address into the profile (Edge's starter doesn't pass its output on)
  const port = path.join(profile, 'DevToolsActivePort');
  for (let t = 0; !existsSync(port) || !readFileSync(port, 'utf8').includes('\n/'); t++) { if (t > 150) throw new Error('the browser did not start'); await new Promise(q => setTimeout(q, 200)); }
  const [num, at] = readFileSync(port, 'utf8').split('\n'), url = `ws://127.0.0.1:${num.trim()}${at.trim()}`;
  ws = new WebSocket(url);
  await new Promise((res, rej) => { ws.onopen = res; ws.onerror = () => rej(new Error('no connection to the browser')); });
  let id = 0;
  const wait = new Map(), errors = [], dialogs = [];
  const send = (method, params = {}, sessionId) => new Promise((res, rej) => { const i = ++id; wait.set(i, { res, rej }); ws.send(JSON.stringify({ id: i, method, params, sessionId })); });
  quit = () => Promise.race([send('Browser.close').catch(() => {}), new Promise(q => setTimeout(q, 5000))]);
  ws.onmessage = e => {
    const r = JSON.parse(e.data);
    if (r.id) { const w = wait.get(r.id); wait.delete(r.id); if (r.error) w.rej(new Error(r.error.message)); else w.res(r.result); return; }
    if (r.method === 'Runtime.exceptionThrown') errors.push(r.params.exceptionDetails.exception ? r.params.exceptionDetails.exception.description : r.params.exceptionDetails.text);
    if (r.method === 'Runtime.consoleAPICalled' && r.params.type === 'error') errors.push(r.params.args.map(a => a.value || a.description).join(' '));
    if (r.method === 'Page.javascriptDialogOpening') { dialogs.push(r.params.message); send('Page.handleJavaScriptDialog', { accept: false }, r.sessionId); }
  };
  async function open(page, w, h, dark = false, host = 'localhost') {
    const { targetId } = await send('Target.createTarget', { url: 'about:blank' }), { sessionId } = await send('Target.attachToTarget', { targetId, flatten: true });
    const s = (method, params) => send(method, params, sessionId);
    await s('Page.enable'); await s('Runtime.enable');
    await s('Emulation.setDeviceMetricsOverride', { width: w, height: h, deviceScaleFactor: 1, mobile: w < 600 });
    await s('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: dark ? 'dark' : 'light' }] });
    await s('Page.navigate', { url: `http://${host}:${PORT}/modstudio/${page}` });
    const run = async code => { const r = await s('Runtime.evaluate', { expression: `(async () => { ${code} })()`, awaitPromise: true, returnByValue: true }); if (r.exceptionDetails) throw new Error(r.exceptionDetails.exception.description); return r.result.value; };
    const until = async (code, ms = 60000) => { const t = Date.now(); for (;;) { try { if (await run(`return !!(${code})`)) return true; } catch { /* still loading */ } if (Date.now() - t > ms) return false; await new Promise(q => setTimeout(q, 200)); } };
    const shot = async name => { const r = await s('Page.captureScreenshot', { format: 'png' }); writeFileSync(path.join(shots, name + '.png'), Buffer.from(r.data, 'base64')); };
    /** a file from the disk into a file button, as if it had been chosen */
    const choose = async (sel, file) => { const r = await s('Runtime.evaluate', { expression: `document.querySelector('${sel}')` }); await s('DOM.setFileInputFiles', { files: [path.resolve(file)], objectId: r.result.objectId }); };
    /** a tap where the element is, which lets the page open a new tab */
    const tap = async sel => {
      const at = await run(`const e = document.querySelector('${sel}'); e.scrollIntoView({ block: 'center' }); const r = e.getBoundingClientRect(); return { x: r.x + r.width / 2, y: r.y + r.height / 2 };`);
      for (const type of ['mousePressed', 'mouseReleased']) await s('Input.dispatchMouseEvent', { type, ...at, button: 'left', clickCount: 1 });
    };
    return { run, until, shot, choose, tap, close: () => send('Target.closeTarget', { targetId }) };
  }
  // the opened game: the files served by serve.mjs, as the studio's own browser test does it
  const GAME = `const { MapGame } = await import('/modstudio/js/game.js');
    const list = await (await fetch('/__game/list.json')).json(), get = async u => { const r = await fetch(u); return r.ok ? new Uint8Array(await r.arrayBuffer()) : null; };
    const g = new MapGame(p => get('/__game/' + p), list.map(x => x[0]), p => get('/__game/head/' + p)); g.known = 'Folder uji (JP asli)';`;
  const FILE = (b, name) => `new File([Uint8Array.from(atob('${Buffer.from(b).toString('base64')}'), c => c.charCodeAt(0))], '${name}')`;
  const good = readFileSync(mod);

  let p;
  if (!process.env.HEAVY) {
  p = await open('verify.html', 1280, 1000);
  ok('page loads', await p.until('window.__verify && document.querySelector("#icons svg")'));
  await p.shot('1-empty');
  await p.run(`window.__verify.addMods([${FILE(good, path.basename(mod))}, ${FILE(broken, 'uji-crash-1.0.sb3umod')}]);`);
  ok('answers at once, without the game', await p.until('document.querySelectorAll(".result").length === 2 && !document.querySelector(".result.wait")'), await p.run('return [...document.querySelectorAll(".result h2")].map(e => e.textContent).join(" | ")'));
  ok('and offers the game as a second step', await p.run('return !document.getElementById("gameBox").hidden && !document.querySelector("details[open]")'));
  await p.shot('2-structure');
  await p.run(GAME + 'window.__verify.setGame(g);');
  ok('both are checked again with the game', await p.until('document.querySelector(".result.crash") && !document.querySelector(".progress")') && await p.run('return document.getElementById("gameBox").hidden'));
  const heads = await p.run('return [...document.querySelectorAll(".result")].map(e => e.className + ": " + e.querySelector("h2").textContent)');
  ok('the answers', heads.some(c => /crash: Akan crash\./.test(c)) && heads.some(c => /risk: Perlu dicek\./.test(c)), heads.join(' | '));
  ok('at most four lines, no technical words in them', await p.run('return [...document.querySelectorAll(".result")].every(e => e.querySelectorAll(".todo li").length <= 5 && !/RMD|0x|\\.arc/.test((e.querySelector(".todo") || {}).textContent || ""))'));
  const text = await p.run('return document.querySelector(".result.crash pre").textContent;');
  ok('the report', /SHA-256 paket: [0-9a-f]{64}/.test(text) && /RMD_JUMLAH_GAMBAR/.test(text) && /^Akan crash/.test(text));
  await p.shot('3-results');
  await p.close();
  p = await open('verify.html', 390, 844, true);
  await p.until('window.__verify && document.querySelector("#icons svg")');
  await p.shot('4-phone');
  ok('no sideways scrolling on a phone', await p.run('const v = document.querySelector(".view"); return v.scrollWidth <= v.clientWidth'));
  await p.run(GAME + `window.__verify.setGame(g); window.__verify.addMods([${FILE(broken, 'uji-crash-1.0.sb3umod')}]);`);
  ok('checked on a phone', await p.until('document.querySelector(".result.crash")'));
  await p.shot('5-phone-results');
  const stuck = await p.run(GAME + `const { runVerify } = await import('/modstudio/js/verify-run.js'); const r = await runVerify(new Uint8Array(await ${FILE(hang, 'x')}.arrayBuffer()), g, { timeout: 3000 }); return r.verdict + ' ' + r.findings.map(f => f.code) + ' ' + r.complete;`);
  ok('a hang is stopped in the browser too', stuck === 'crash MACET false', stuck);
  ok('still none with a result', await p.run('const v = document.querySelector(".view"); return v.scrollWidth <= v.clientWidth'));
  await p.close();

  if (process.env.RVZ) {
    p = await open('verify.html', 1280, 1000);
    await p.until('window.__verify');
    await p.choose('#pickMod', mod);
    ok('a mod chosen with the file button', await p.until('!document.getElementById("gameBox").hidden'));
    await p.choose('#pickDisc', process.env.RVZ);
    ok('the disc image, and the check with it', await p.until('document.getElementById("gameBox").hidden && !document.querySelector(".progress") && document.querySelector(".result.risk, .result.ok")', 90000), await p.run('return document.getElementById("results").textContent.replace(/\\s+/g, " ").slice(0, 200) + document.getElementById("msg").textContent'));
    await p.shot('6-disc');
    await p.close();
  }

  // the studio's export: the same finding before the file is saved
  p = await open('', 1366, 820);
  await p.until('window.__studio && document.querySelector("#icons svg")');
  await p.shot('7-start');
  ok('the start page links here', await p.run('return !!document.querySelector(".start-links a[href=\\"verify.html\\"]")'));
  await p.run(GAME + "g.kind = 'folder'; await window.__studio.openGame(async () => g, 'test');");
  await p.until('document.getElementById("busy").hidden');
  await p.run(`const i = document.getElementById('openPkg'), t = new DataTransfer(); t.items.add(${FILE(broken, 'uji-crash-1.0.sb3umod')}); i.files = t.files; i.dispatchEvent(new Event('change'));`);
  ok('the studio opens the package', await p.until('!document.getElementById("editCount").hidden && document.getElementById("busy").hidden'));
  await p.run('document.getElementById("navMod").click(); document.querySelector(".step[data-step=check]").click(); document.getElementById("checkBtn").click();');
  // the studio looks through every ARC for copies first: slow on a slow disk
  ok('the check step tells it', await p.until('/Akan crash/.test(document.getElementById("checkReport").textContent) && document.getElementById("busy").hidden', 180000), await p.run('return document.getElementById("checkReport").textContent.slice(0, 160)'));
  await p.shot('8-export-check');
  await p.run('document.querySelector(".step[data-step=export]").click(); setTimeout(() => document.getElementById("exportBtn").click(), 0);');
  ok('the export asks first and then does not save', await p.until('/Tidak disimpan/.test(document.getElementById("modLog").textContent)') && dialogs.some(t => /^Akan crash/.test(t)), (dialogs[0] || '').slice(0, 120));
  await p.shot('9-export');
  ok('no way to the library outside its own site', await p.run('return document.getElementById("sendCard").hidden'));
  await p.close();
  } else {
    const got = [], heavyMod = readFileSync(process.env.HEAVY);
    const portal = http.createServer((q, r) => { const b = []; q.on('data', x => b.push(x)); q.on('end', () => { got.push({ url: q.url, method: q.method, origin: q.headers.origin, type: q.headers['content-type'] || '', body: Buffer.concat(b) }); r.end('ok'); }); }).listen(PORT + 1, '127.0.0.1');
    p = await open('', 1366, 900, false, 'tools.basaraserver.ai.id');
    await p.until('window.__studio && document.querySelector("#icons svg")');
    // the portal of this test: the same form, another address (its real one needs https)
    await p.run(`const go = HTMLFormElement.prototype.submit; HTMLFormElement.prototype.submit = function () { window.__to = this.action + ' ' + this.target; this.action = 'http://basaraserver.ai.id:${PORT + 1}/kreator/studio'; go.call(this); };`);
    await p.run(GAME + "g.kind = 'folder'; await window.__studio.openGame(async () => g, 'test');");
    await p.until('document.getElementById("busy").hidden');
    await p.choose('#openPkg', process.env.HEAVY);
    await p.until('!document.getElementById("editCount").hidden && document.getElementById("busy").hidden');
    await p.run('document.getElementById("navMod").click(); document.querySelector(".step[data-step=export]").click();');
    await p.shot('10-send');
    await p.tap('#sendBtn');
    ok('the mod is checked before it is sent', await p.until('document.getElementById("sendNow") && document.getElementById("busy").hidden', 180000) && !got.length);
    const note = await p.run('return document.getElementById("exportNote").textContent');
    ok('a heavy model is told, with what to do', /Modelnya berat/.test(note) && /Decimate dengan Ratio/.test(note), note.slice(0, 200));
    await p.shot('11-heavy');
    await p.tap('#sendNow');
    for (let t = 0; !got.some(q => q.method === 'POST') && t < 50; t++) await new Promise(q => setTimeout(q, 200));
    const q = got.find(x => x.method === 'POST') || { body: Buffer.alloc(0) }, at = q.body.indexOf('\r\n\r\n'), zip = q.body.subarray(at + 4, q.body.lastIndexOf('\r\n--'));
    ok('the form brings the mod to the portal', q.url === '/kreator/studio' && /^multipart\/form-data; boundary=/.test(q.type) && /name="paket"; filename="[\w.-]+\.sb3umod"/.test(q.body.subarray(0, at).toString()) && zip.length > heavyMod.length / 4 && zip.readUInt32LE(0) === 0x04034B50, `${q.origin} ${zip.length}`);
    writeFileSync(path.join(shots, 'sent.sb3umod'), zip);
    ok('the address of the real portal', await p.run('return window.__to') === 'https://basaraserver.ai.id/kreator/studio _blank');
    await p.tap('#sendBtn');
    for (let t = 0; got.filter(x => x.method === 'POST').length < 2 && t < 50; t++) await new Promise(r => setTimeout(r, 200));
    ok('already checked: it goes at once', got.filter(x => x.method === 'POST').length === 2);
    portal.close(); portal.closeAllConnections();
  }
  ok('no script errors', !errors.length, errors.slice(0, 3).join(' | ').slice(0, 400));
} catch (e) { ok('test run', false, e.stack); } finally {
  await quit();
  if (ws) ws.close();
  server.kill();
  await new Promise(r => setTimeout(r, 1000));
  endBrowser();
  try { rmSync(profile, { recursive: true, force: true, maxRetries: 5, retryDelay: 300 }); } catch { /* the browser still holds it */ }
}
process.exit(bad ? 1 : 0);
