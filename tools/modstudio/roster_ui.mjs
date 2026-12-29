// Drives Karakter Baru in headless Chromium and saves screenshots (no game data is written anywhere but <shots dir>):
//   node tools/modstudio/roster_ui.mjs <shots dir> [base id, default 16]
// Needs tools/modstudio/serve.mjs on PORT (default 8765) with the JP files root, PLAYWRIGHT_CORE and CHROME as ui_test.mjs.
// Steps: open the game, add a character on the base, fill id and names, open its model copy in Karakter (Model 3D tab),
// import a face / portrait (made here), make the name card from text, check the package in the Mod view, export it
// (the .sb3umod goes to <shots dir>/roster_ui.sb3umod for a `sb3umod.py verify --orig`).
import { createRequire } from 'node:module';
import { mkdirSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { encodePng } from '../../docs/modstudio/js/gltf.js';

const [shots, baseArg = '16'] = process.argv.slice(2);
const require = createRequire(import.meta.url);
const { chromium } = require(process.env.PLAYWRIGHT_CORE);
mkdirSync(shots, { recursive: true });
const URL0 = `http://localhost:${process.env.PORT || 8765}/modstudio/`;
const browser = await chromium.launch({ executablePath: process.env.CHROME, headless: true,
  args: ['--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist', '--js-flags=--max-old-space-size=900'] });
const errors = [];
const ctx = await browser.newContext({ viewport: { width: 1280, height: 900 }, deviceScaleFactor: 1, acceptDownloads: true });
const page = await ctx.newPage();
page.on('console', m => { if (m.type() === 'error') errors.push(`[${m.type()}] ${m.text()}`); });
page.on('pageerror', e => errors.push('[pageerror] ' + e.message));
page.on('dialog', d => d.accept());
page.on('response', r => { if (r.status() >= 400) errors.push(`[http ${r.status()}] ${r.url()}`); });
const shot = async name => { await page.waitForTimeout(300); await page.screenshot({ path: path.join(shots, name + '.png') }); console.log('shot', name); };
const idle = () => page.waitForFunction(() => document.getElementById('busy').hidden, null, { timeout: 180000 });

// pictures to import (made here, not from the game)
const pic = (w, h, f) => { const rgba = new Uint8Array(w * h * 4); for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) rgba.set(f(x, y), (y * w + x) * 4); return encodePng(rgba, w, h); };
const facePng = path.join(shots, 'in_face.png'), cgPng = path.join(shots, 'in_cg.png');
writeFileSync(facePng, pic(144, 144, (x, y) => [40 + x, 30, 60 + y, 255]));
writeFileSync(cgPng, pic(512, 512, (x, y) => { const d = Math.hypot(x - 256, y - 250); return d < 170 ? [150, 20, 30, 255] : d < 180 ? [255, 255, 255, 255] : [0, 0, 0, 0]; }));

await page.addInitScript(() => localStorage.setItem('sb3ums.beta.roster', 'true'));     // the view isn't in the menu by itself
await page.goto(URL0);
await page.evaluate(async () => {
  const { MapGame } = await import('/modstudio/js/game.js');
  const list = await (await fetch('/__game/list.json')).json();
  const get = async u => { const r = await fetch(u); return r.ok ? new Uint8Array(await r.arrayBuffer()) : null; };
  const g = new MapGame(p => get('/__game/' + p), list.map(x => x[0]), p => get('/__game/head/' + p));
  g.kind = 'folder'; g.known = 'Folder uji (JP asli)';
  await window.__studio.openGame(async () => g, 'test');
});
await idle();
await page.click('#navRoster');
await idle();
await shot('r1_empty');
await page.click('#rsFirst');
await idle();
await page.fill('#rsId', 'azai');
await page.fill('#rsNameEn', 'Azai Nagamasa');
await page.fill('#rsNameJa', '浅井長政');
await page.check(`#rsBases input[value="${baseArg}"]`, { force: true });
await idle();
await shot('r2_base');
await page.click('#rosterView .step[data-rstep="model"]');
await idle();
await shot('r3_model');
await page.click('#rsFiles .rs-group button');
await idle();
await page.waitForTimeout(1500);
await shot('r4_model_in_karakter');
const label = await page.textContent('#modelLabel');
console.log('model open in Karakter:', label, '| path', await page.evaluate(() => window.__studio.S.view && window.__studio.S.view.path));
await page.click('#navRoster');
await idle();
await page.click('#rosterView .step[data-rstep="art"]');
await idle();
await page.setInputFiles('#rsFaceFile', facePng);
await idle();
await page.setInputFiles('#rsCgFile', cgPng);
await idle();
await page.click('#rsNameMake');
await idle();
await shot('r5_art');
await page.locator('#rsCgPrev').screenshot({ path: path.join(shots, 'r5_portrait_preview.png') });
await page.locator('#rsGridPrev').screenshot({ path: path.join(shots, 'r5_grid_preview.png') });
await page.click('#rosterView .step[data-rstep="menu"]');
await idle();
await page.waitForTimeout(800);
await shot('r6_menu');
console.log('menu rows:', await page.locator('#rsMenu .edit-row').count(), '| toasts:', (await page.textContent('#toasts')).slice(0, 300));
await page.click('#rosterView .step[data-rstep="export"]');
await idle();
await shot('r7_export');
// the Mod view: info, check, export
await page.evaluate(() => { const f = document.getElementById('metaForm'); f.elements.id.value = 'azai-mod'; f.elements.name.value = 'Azai'; f.elements.version.value = '1.0'; f.elements.author.value = 'test'; f.dispatchEvent(new Event('input')); });
await page.click('#rsToMod');
await idle();
await page.click('#checkBtn');
await idle();
await shot('r8_check');
console.log('check:', (await page.textContent('#checkReport')).slice(0, 400));
await page.click('.step[data-step="export"]');
const [dl] = await Promise.all([page.waitForEvent('download', { timeout: 180000 }), page.click('#exportBtn')]);
await dl.saveAs(path.join(shots, 'roster_ui.sb3umod'));
console.log('exported', dl.suggestedFilename());
// ids so long that the game can't hold the names of the files: refused with the reason, and nothing is saved
await page.evaluate(() => { const f = document.getElementById('metaForm'); f.elements.id.value = 'm'.repeat(40); f.dispatchEvent(new Event('input')); window.__studio.S.roster.chars[0].id = 'c'.repeat(10); });
await page.click('.step[data-step="check"]'); await page.click('#checkBtn'); await idle(); await page.waitForTimeout(500);
const said = await page.evaluate(() => document.getElementById('toasts').textContent + document.getElementById('checkReport').textContent);
console.log(/paling banyak 21 huruf/.test(said) ? 'ok   too long ids are refused' : 'FAIL too long ids: ' + said.slice(0, 300));
await shot('r8b_long');
await page.evaluate(() => { const f = document.getElementById('metaForm'); f.elements.id.value = 'azai-mod'; f.dispatchEvent(new Event('input')); window.__studio.S.roster.chars[0].id = 'azai'; });
// phone layout of the art step
await page.setViewportSize({ width: 390, height: 844 });
await page.click('#navRoster2');
await idle();
await page.click('#rosterView .step[data-rstep="art"]');
await idle();
await shot('r9_phone_art');
console.log(errors.length ? 'ERRORS:\n' + errors.join('\n') : 'no console errors');
await browser.close();
