// Drives the Mod Studio in headless Chromium (playwright-core) and saves screenshots:
//   node tools/modstudio/ui_test.mjs <shots dir> [--rvz FILE] [--steps a,b,c]
// Needs: tools/modstudio/serve.mjs running on :8765 with the game root (for /__game/), PLAYWRIGHT_CORE = path of
// playwright-core's index.js, CHROME = a Chromium/Chrome executable.
import { createRequire } from 'node:module';
import { mkdirSync, writeFileSync } from 'node:fs';
import path from 'node:path';

const args = process.argv.slice(2);
const shots = args[0];
const opt = k => { const i = args.indexOf(k); return i >= 0 ? args[i + 1] : null; };
const steps = (opt('--steps') || 'start,folder,model,recolour,island,phone,export,weapon').split(',');
const require = createRequire(import.meta.url);
const { chromium } = require(process.env.PLAYWRIGHT_CORE);
mkdirSync(shots, { recursive: true });
const URL0 = `http://localhost:${process.env.PORT || 8765}/modstudio/`;
const browser = await chromium.launch({ executablePath: process.env.CHROME, headless: true,
  args: ['--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist'] });
const errors = [];
async function newPage(viewport) {
  const ctx = await browser.newContext({ viewport, deviceScaleFactor: 1, acceptDownloads: true });
  const page = await ctx.newPage();
  page.on('console', m => { if (m.type() === 'error' || m.type() === 'warning') errors.push(`[${m.type()}] ${m.text()}`); });
  page.on('pageerror', e => errors.push('[pageerror] ' + e.message));
  page.on('dialog', d => d.accept());
  await page.goto(URL0);
  return page;
}
const shot = async (page, name) => { await page.waitForTimeout(400); await page.screenshot({ path: path.join(shots, name + '.png') }); console.log('shot', name); };
async function openTestGame(page) {
  await page.evaluate(async () => {
    const { MapGame } = await import('/modstudio/js/game.js');
    const list = await (await fetch('/__game/list.json')).json();
    const get = async u => { const r = await fetch(u); return r.ok ? new Uint8Array(await r.arrayBuffer()) : null; };
    const g = new MapGame(p => get('/__game/' + p), list.map(x => x[0]), p => get('/__game/head/' + p));
    g.kind = 'folder'; g.known = 'Folder uji (JP asli)';
    await window.__studio.openGame(async () => g, 'test');
  });
}
const waitIdle = page => page.waitForFunction(() => document.getElementById('busy').hidden, null, { timeout: 120000 });

const page = await newPage({ width: 1366, height: 820 });
if (steps.includes('start')) await shot(page, '01-start');
if (steps.includes('folder')) {
  await openTestGame(page);
  await waitIdle(page);
  await page.click('.char[data-pl="pl008"] > button');
  await page.waitForSelector('.char[data-pl="pl008"] .models button');
  await shot(page, '02-characters');
}
if (steps.includes('model')) {
  await page.click('.models button[data-path$="pl008_model_2p.arc"]');
  await waitIdle(page);
  await page.waitForTimeout(1500);
  await shot(page, '03-model-costume2');
  await page.click('.models button[data-path$="pl008_model.arc"]');
  await waitIdle(page);
  await page.check('#bonesChk');
  await page.waitForTimeout(1200);
  await shot(page, '04-model-costume1-bones');
  await page.uncheck('#bonesChk');
}
if (steps.includes('recolour')) {
  await page.click('.tex-item:has-text("pl008_body_BM")');
  await waitIdle(page);
  await page.fill('#hue', '150');
  await page.dispatchEvent('#hue', 'input');
  await page.fill('#sat', '140');
  await page.dispatchEvent('#sat', 'input');
  await page.waitForTimeout(800);
  await shot(page, '05-recolour-preview');
  await page.click('#applyBtn');
  await waitIdle(page);
  await shot(page, '06-recolour-applied');
}
if (steps.includes('island')) {
  await page.selectOption('#regionSel', 'island');
  const box = await page.locator('#canvas').boundingBox();
  await page.mouse.click(box.x + box.width * 0.5, box.y + box.height * 0.42);
  await page.waitForTimeout(300);
  await page.mouse.click(box.x + box.width * 0.47, box.y + box.height * 0.62);
  await page.check('#colorize');
  await page.fill('#hue', '-150');
  await page.dispatchEvent('#hue', 'input');
  await page.fill('#sat', '200');
  await page.dispatchEvent('#sat', 'input');
  await page.waitForTimeout(800);
  await shot(page, '07-island-recolour');
  await page.click('#applyBtn');
  await waitIdle(page);
  await page.click('#resetBtn');
}
if (steps.includes('export')) {
  await page.click('#navMod');
  await page.click('.step[data-step="info"]');
  await page.fill('input[name=id]', 'kotaro-hijau');
  await page.fill('input[name=name]', 'Kotaro Hijau (uji)');
  await page.fill('input[name=author]', 'uji');
  await page.fill('input[name=version]', '1.0');
  await page.click('.step[data-step="export"]');
  const [dl] = await Promise.all([page.waitForEvent('download', { timeout: 300000 }), page.click('#exportBtn')]);
  const out = path.join(shots, 'test-export.sb3umod');
  await dl.saveAs(out);
  console.log('downloaded', out);
  await waitIdle(page);
  await shot(page, '08-mod-tab');
  const [dl2] = await Promise.all([page.waitForEvent('download', { timeout: 300000 }), page.click('#riivBtn')]);
  await dl2.saveAs(path.join(shots, 'test-riivolution.zip'));
  await waitIdle(page);
}
if (steps.includes('weapon')) {
  await page.click('#navChars');
  await page.click('.tab[data-tab="wep"]');
  await page.selectOption('#wepSrc', { index: 3 });
  await page.selectOption('#wepDst', { index: 0 });
  await page.click('#wepPreview');
  await page.waitForTimeout(500);
  await page.click('#wepApply');
  await waitIdle(page);
  await page.waitForTimeout(800);
  await shot(page, '09-weapon-swap');
}
if (steps.includes('openpkg') && opt('--pkg')) {
  // a package made elsewhere (tools/sb3umod), opened in the studio and shown in 3D
  await page.click('#navMod');
  await page.setInputFiles('#openPkg', opt('--pkg'));
  await waitIdle(page);
  await page.click('#navChars');
  await page.click('.models button[data-path$="pl008_model_2p.arc"]');
  await waitIdle(page);
  await page.waitForTimeout(1500);
  await shot(page, '14-package-opened');
}
if (steps.includes('import') && opt('--png')) {
  // import a picture of another (power-of-two) size into a texture: 1024x1024 into the 1024x512 body texture
  await page.click('.models button[data-path$="pl008_model_2p.arc"]');
  await waitIdle(page);
  await page.click('.tab[data-tab="tex"]');
  await page.click('.tex-item:has-text("pl008_2p_body_MM")');
  await waitIdle(page);
  await page.setInputFiles('#texImport', opt('--png'));
  await waitIdle(page);
  await page.waitForTimeout(1200);
  console.log('texture info after import:', await page.textContent('#texInfo'));
  await shot(page, '15-png-imported');
}
if (steps.includes('phone')) {
  const p2 = await newPage({ width: 412, height: 860 });
  await shot(p2, '10-phone-start');
  await openTestGame(p2);
  await waitIdle(p2);
  await p2.click('.char[data-pl="pl000"] > button');
  await p2.waitForSelector('.char[data-pl="pl000"] .models button');
  await p2.click('.models button[data-path$="pl000_model.arc"]');
  await waitIdle(p2);
  await p2.waitForTimeout(1500);
  await shot(p2, '11-phone-model');
  await p2.screenshot({ path: path.join(shots, '12-phone-full.png'), fullPage: true });
}
if (opt('--rvz')) {
  const p3 = await newPage({ width: 1366, height: 820 });
  await p3.setInputFiles('#pickDisc', opt('--rvz'));
  await waitIdle(p3);
  await p3.click('.char[data-pl="pl004"] > button');
  await p3.waitForSelector('.char[data-pl="pl004"] .models button');
  await p3.click('.models button[data-path$="pl004_model_2p.arc"]');
  await waitIdle(p3);
  await p3.waitForTimeout(1500);
  await shot(p3, '13-rvz-model');
}
writeFileSync(path.join(shots, 'console.txt'), errors.join('\n'));
console.log(errors.length ? `${errors.length} console errors/warnings:\n` + errors.slice(0, 20).join('\n') : 'no console errors');
await browser.close();
