// "Semua Tekstur" in headless Chromium: index, browse, edit a UI, a stage and an effect texture, export both ways.
//   node tools/modstudio/alltex_test.mjs <shots dir> [port] [--rvz FILE]
// Needs tools/modstudio/serve.mjs with the game root on the port (default 8766), PLAYWRIGHT_CORE, CHROME.
import { createRequire } from 'node:module';
import { mkdirSync, writeFileSync } from 'node:fs';
import path from 'node:path';

const args = process.argv.slice(2), opt = k => { const i = args.indexOf(k); return i >= 0 ? args[i + 1] : null; };
const [out, port = '8766'] = args;
const require = createRequire(import.meta.url);
const { chromium } = require(process.env.PLAYWRIGHT_CORE);
mkdirSync(out, { recursive: true });
const browser = await chromium.launch({ executablePath: process.env.CHROME, headless: true,
  args: ['--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist'] });
const errors = [];
async function newPage(viewport) {
  const page = await (await browser.newContext({ viewport, acceptDownloads: true })).newPage();
  page.on('console', m => { if (m.type() === 'error') errors.push(m.text()); });
  page.on('pageerror', e => errors.push(e.message));
  page.on('dialog', d => d.accept());
  await page.goto(`http://localhost:${port}/modstudio/`);
  return page;
}
const idle = p => p.waitForFunction(() => document.getElementById('busy').hidden, null, { timeout: 900000 });
const shot = async (p, n) => { await p.waitForTimeout(500); await p.screenshot({ path: path.join(out, n + '.png') }); console.log('shot', n); };
async function openFolder(p) {
  await p.evaluate(async () => {
    const { MapGame } = await import('/modstudio/js/game.js');
    const list = await (await fetch('/__game/list.json')).json();
    const get = async u => { const r = await fetch(u); return r.ok ? new Uint8Array(await r.arrayBuffer()) : null; };
    const g = new MapGame(p => get('/__game/' + p), list.map(x => x[0]), p => get('/__game/head/' + p));
    g.kind = 'folder'; g.known = 'Folder uji (JP asli)';
    await window.__studio.openGame(async () => g, 'test');
  });
  await idle(p);
}
async function editOne(p, search, folder, hue, label) {
  if (folder !== null) await p.selectOption('#atFolder', folder);
  await p.fill('#atSearch', search);
  await p.waitForTimeout(600);
  await p.click('.at-card >> nth=0');
  await idle(p);
  await p.fill('#atHue', String(hue)); await p.dispatchEvent('#atHue', 'input');
  await p.fill('#atSat', '160'); await p.dispatchEvent('#atSat', 'input');
  await p.waitForTimeout(400);
  await shot(p, label + '-preview');
  await p.click('#atApply');
  await idle(p);
  return p.textContent('#atName');
}

const page = await newPage({ width: 1366, height: 820 });
await openFolder(page);
let t0 = Date.now();
await page.click('#allTexBtn');
await idle(page);
console.log('index:', await page.textContent('#atCount'), `(${((Date.now() - t0) / 1000).toFixed(0)} s)`);
await page.waitForTimeout(1500);
await shot(page, 'at-01-index');
const ui = await editOne(page, 'title', 'rom/jpn', 120, 'at-02-ui');
const stage = await editOne(page, '', 'rom/stage', -90, 'at-03-stage');
const eff = await editOne(page, '', 'rom/effect', 60, 'at-04-effect');
console.log('edited:', ui, stage, eff);
// export: (a) replace in the game files, (b) HD pack, and the plain Dolphin zip
await page.click('#navMod');
await page.fill('input[name=id]', 'tekstur-uji'); await page.fill('input[name=name]', 'Tekstur uji'); await page.fill('input[name=author]', 'uji');
for (const [mode, file] of [['a', 'tekstur-uji-a.sb3umod'], ['b', 'tekstur-uji-b.sb3umod']]) {
  await page.click('.step[data-step="changes"]');
  await page.selectOption('#texMode', mode);
  await page.click('.step[data-step="export"]');
  const [dl] = await Promise.all([page.waitForEvent('download', { timeout: 900000 }), page.click('#exportBtn')]);
  await dl.saveAs(path.join(out, file));
  await idle(page);
  console.log('saved', file);
}
const [dz] = await Promise.all([page.waitForEvent('download', { timeout: 900000 }), page.click('#dolphinTexBtn')]);
await dz.saveAs(path.join(out, 'S3HJ08-tekstur.zip'));
await idle(page);
writeFileSync(path.join(out, 'log.txt'), await page.textContent('#modLog'));
await shot(page, 'at-05-mod-tab');
// phone width
const p2 = await newPage({ width: 412, height: 860 });
await openFolder(p2);
await p2.click('#allTexBtn2');
await idle(p2);
await p2.waitForTimeout(1500);
await shot(p2, 'at-06-phone');
await p2.click('.at-card >> nth=2');
await idle(p2);
await p2.screenshot({ path: path.join(out, 'at-07-phone-full.png'), fullPage: true });
if (opt('--rvz')) {
  const p3 = await newPage({ width: 1366, height: 820 });
  t0 = Date.now();
  await p3.setInputFiles('#pickDisc', opt('--rvz'));
  await idle(p3);
  await p3.click('#allTexBtn');
  await idle(p3);
  console.log('RVZ index:', await p3.textContent('#atCount'), `(${((Date.now() - t0) / 1000).toFixed(0)} s)`);
  await p3.reload();
  t0 = Date.now();
  await p3.setInputFiles('#pickDisc', opt('--rvz'));
  await idle(p3);
  await p3.click('#allTexBtn');
  await idle(p3);
  console.log('RVZ index again:', await p3.textContent('#atCount'), `(${((Date.now() - t0) / 1000).toFixed(0)} s)`);
}
console.log(errors.length ? 'errors:\n' + errors.slice(0, 20).join('\n') : 'no console errors');
await browser.close();
