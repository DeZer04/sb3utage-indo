// The Model 3D panel in headless Chromium: export .glb, import accessories (rigid hat with the gizmo values, skinned
// cape), replace a weapon mesh, hide / show a part, undo / redo, then the Mod wizard's .sb3umod and Riivolution zip.
//   node tools/modstudio/m3d_test.mjs <shots dir> <assets dir (make_test_glb.mjs)> [port] [--keep DIR]
// --keep DIR saves the downloads (glb, sb3umod, riivolution zips) there. Needs serve.mjs with the game root,
// PLAYWRIGHT_CORE and CHROME (see ui_test.mjs).
import { createRequire } from 'node:module';
import { mkdirSync, writeFileSync, readFileSync } from 'node:fs';
import path from 'node:path';

const args = process.argv.slice(2);
const keep = args.includes('--keep') ? args[args.indexOf('--keep') + 1] : null;
const [out, assets, port = '8766'] = args.filter((a, i) => !a.startsWith('--') && args[i - 1] !== '--keep');
const require = createRequire(import.meta.url);
const { chromium } = require(process.env.PLAYWRIGHT_CORE);
mkdirSync(out, { recursive: true });
if (keep) mkdirSync(keep, { recursive: true });
const browser = await chromium.launch({ executablePath: process.env.CHROME, headless: true, args: ['--use-angle=swiftshader', '--enable-unsafe-swiftshader'] });
const errors = [];
let fails = 0;
const ok = (c, what) => { console.log((c ? 'ok   ' : 'FAIL ') + what); if (!c) fails++; };
const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 }, deviceScaleFactor: 1, acceptDownloads: true });
const page = await ctx.newPage();
page.on('console', m => { if (m.type() === 'error' && !/Failed to load resource/.test(m.text())) { errors.push(m.text()); console.log('[console.error]', m.text()); } });
page.on('pageerror', e => { errors.push('[pageerror] ' + e.message); console.log('[pageerror]', e.message); });
page.on('dialog', d => d.accept());
await page.goto(`http://localhost:${port}/modstudio/`);
await page.waitForFunction(() => document.querySelector('#icons svg'));
const idle = () => page.waitForFunction(() => document.getElementById('busy').hidden, null, { timeout: 600000 });
const shot = async name => { await page.waitForTimeout(500); await page.screenshot({ path: path.join(out, name + '.png') }); console.log('shot', name); };
const save = async (dl, name) => { const p = await dl.path(); if (keep) writeFileSync(path.join(keep, name || dl.suggestedFilename()), readFileSync(p)); return readFileSync(p); };
await page.evaluate(async () => {
  const { MapGame } = await import('/modstudio/js/game.js');
  const list = await (await fetch('/__game/list.json')).json();
  const get = async u => { const r = await fetch(u); return r.ok ? new Uint8Array(await r.arrayBuffer()) : null; };
  const g = new MapGame(p => get('/__game/' + p), list.map(x => x[0]), p => get('/__game/head/' + p));
  g.kind = 'folder'; g.known = 'Folder uji (JP asli)';
  await window.__studio.openGame(async () => g, 'test');
});
await idle();
const openModel = async (pl, file, rmd) => {
  await page.evaluate(async ([pl, file, rmd]) => { window.__studio.S.char = pl; await window.__studio.openModel(`nativeWii/rom/player/${pl}/${file}`, rmd); }, [pl, file, rmd]);
  await idle(); await page.waitForTimeout(800);
};
await openModel('pl008', 'pl008_model_2p.arc', 'model\\game\\pl008\\pl008_2p');
await page.click('#paneRight .tab[data-tab="m3d"]');
ok(await page.isVisible('#tab-m3d'), 'Model 3D tab opens');
ok(await page.locator('#m3dParts .m3d-part').count() === 4, 'parts list shows the 4 objects of pl008_2p');
ok((await page.textContent('#m3dBudget')).includes('Segitiga'), 'budget meters shown');
await shot('m01-panel');

// ---- export .glb
const [dl] = await Promise.all([page.waitForEvent('download'), page.click('#m3dExport')]);
const glb = await save(dl);
ok(dl.suggestedFilename() === 'pl008_2p.glb' && glb.length > 200000 && new DataView(glb.buffer, glb.byteOffset).getUint32(0, true) === 0x46546C67, `export .glb (${glb.length} B)`);

// ---- rigid hat: the parent joint is found, the gizmo values move it, then into the mod
await page.setInputFiles('#m3dFile', path.join(assets, 'kasa_hat.glb'));
await idle(); await page.waitForTimeout(600);
ok(await page.isVisible('#m3dImport'), 'import panel shows after choosing a .glb');
ok(await page.$eval('#m3dJoint', s => s.options[s.selectedIndex].text) === 'body_j004', 'rigid hat: joint body_j004 taken from its parent node');
ok(await page.$eval('#m3dAttach', s => s.value) === 'rigid', 'no skin in the file -> rigid');
ok((await page.textContent('#m3dWarn')).trim() === '', 'no warnings for the hat');
await page.fill('#m3dPy', '2'); await page.fill('#m3dRx', '-8');
await page.dispatchEvent('#m3dPy', 'input'); await page.dispatchEvent('#m3dRx', 'input');
await shot('m02-hat-preview');
await page.click('#m3dApply');
await idle(); await page.waitForTimeout(900);
const after = await page.evaluate(() => { const S = window.__studio.S; return { objs: S.view.model.objects.map(o => o.name), edits: [...S.edits.keys()], hist: window.__studio.hist.state.undo.map(e => e.label), tex: S.view.refs.map(r => r.name) }; });
ok(after.objs.some(o => /kasa/.test(o)), 'hat object in the model after apply: ' + after.objs.join(', '));
ok(after.tex.some(t => /_m3d\d_BM$/.test(t)), 'new texture bound to the model: ' + after.tex.join(', '));
ok(after.hist.length === 1 && /Aksesori kasa_hat\.glb/.test(after.hist[0]), 'one undo step: ' + after.hist.join(' | '));
await shot('m03-hat-applied');

// ---- skinned cape
await page.setInputFiles('#m3dFile', path.join(assets, 'cape.glb'));
await idle(); await page.waitForTimeout(600);
ok(await page.$eval('#m3dAttach', s => s.value) === 'skin', 'cape: skinned import selected');
await page.check('#m3dDouble');
await shot('m04-cape-preview');
await page.click('#m3dApply');
await idle(); await page.waitForTimeout(900);
const r2 = await page.textContent('#m3dResult');
ok(/batch/.test(r2) && /envelope baru/.test(r2), 'cape applied: ' + r2.trim());
// play a motion to see both follow
await page.evaluate(() => { const s = document.getElementById('motionSel'); const o = [...s.options].find(x => x.value && /:5$/.test(x.value)) || s.options[2]; if (o) { s.value = o.value; s.dispatchEvent(new Event('change')); } });
await page.waitForTimeout(1500);
await shot('m05-hat-cape-motion');

// ---- undo / redo through the shell
await page.keyboard.press('Control+z'); await idle(); await page.waitForTimeout(700);
let objs = await page.evaluate(() => window.__studio.S.view.model.objects.map(o => o.name));
ok(!objs.some(o => /cape/.test(o)) && objs.some(o => /kasa/.test(o)), 'undo removes the cape, keeps the hat');
await page.keyboard.press('Control+y'); await idle(); await page.waitForTimeout(700);
objs = await page.evaluate(() => window.__studio.S.view.model.objects.map(o => o.name));
ok(objs.some(o => /cape/.test(o)), 'redo brings the cape back');

// ---- hide and show a part (the face, polygon1), via the parts list
await page.locator('#m3dParts .m3d-part', { hasText: 'polygon1' }).locator('[data-act=vis]').click();
await idle(); await page.waitForTimeout(700);
ok(await page.locator('#m3dParts .m3d-part.off', { hasText: 'polygon1' }).count() === 1, 'polygon1 hidden');
await page.locator('#m3dParts .m3d-part', { hasText: 'polygon1' }).locator('[data-act=vis]').click();
await idle(); await page.waitForTimeout(700);
ok(await page.locator('#m3dParts .m3d-part.off').count() === 0, 'polygon1 shown again (draws from the original)');

// ---- weapon: replace every part of wp008_00_2P with the blade
await openModel('pl008', 'pl008_wep00_2p.arc', 'model\\game\\pl008\\wp008_00_2P');
await page.click('#paneRight .tab[data-tab="m3d"]');
await page.setInputFiles('#m3dFile', path.join(assets, 'blade.glb'));
await idle(); await page.waitForTimeout(600);
await page.selectOption('#m3dMode', 'replace');
await page.selectOption('#m3dReplaceObj', '*');
await page.dispatchEvent('#m3dMode', 'change');
await shot('m06-blade-preview');
await page.click('#m3dApply');
await idle(); await page.waitForTimeout(900);
objs = await page.evaluate(() => window.__studio.S.view.model.objects.map(o => o.name));
ok(objs.length === 1 && /blade/.test(objs[0]), 'weapon parts replaced by the blade: ' + objs.join(', '));
await shot('m07-blade-applied');

// ---- the Mod wizard: check, .sb3umod, Riivolution zip
await page.evaluate(() => window.__studio.go('mod'));
await page.waitForTimeout(500);
await page.fill('#metaForm [name=id]', 'm3d-test').catch(() => {});
await page.fill('#metaForm [name=name]', 'Model 3D test').catch(() => {});
await page.fill('#metaForm [name=version]', '1.0').catch(() => {});
await page.fill('#metaForm [name=author]', 'studio-test').catch(() => {});
for (let i = 0; i < 3; i++) { await page.click('#wizNext'); await page.waitForTimeout(300); }
await idle();
await shot('m08-wizard-export');
const [d1] = await Promise.all([page.waitForEvent('download', { timeout: 600000 }), page.click('#exportBtn')]);
await idle();
const pkg = await save(d1);
ok(pkg.length > 1000 && pkg[0] === 0x50 && pkg[1] === 0x4B, `.sb3umod exported (${pkg.length} B)`);
const [d2] = await Promise.all([page.waitForEvent('download', { timeout: 600000 }), page.click('#riivBtn')]);
await idle();
const zip = await save(d2);
ok(zip.length > 1000, `Riivolution zip (${zip.length} B)`);
const log = await page.textContent('#modLog');
console.log(log.split('\n').filter(l => /salinan|copies|file/.test(l)).slice(0, 12).join('\n'));

// ---- phone: the Model 3D tab in the bottom sheet, no horizontal scroll at 360 px
const phone = await (await browser.newContext({ viewport: { width: 360, height: 760 }, deviceScaleFactor: 1, hasTouch: true })).newPage();
phone.on('pageerror', e => { errors.push('[pageerror phone] ' + e.message); });
await phone.goto(`http://localhost:${port}/modstudio/`);
await phone.waitForFunction(() => document.querySelector('#icons svg'));
await phone.evaluate(async () => {
  const { MapGame } = await import('/modstudio/js/game.js');
  const list = await (await fetch('/__game/list.json')).json();
  const get = async u => { const r = await fetch(u); return r.ok ? new Uint8Array(await r.arrayBuffer()) : null; };
  const g = new MapGame(p => get('/__game/' + p), list.map(x => x[0]), p => get('/__game/head/' + p));
  g.kind = 'folder'; await window.__studio.openGame(async () => g, 'test');
  window.__studio.S.char = 'pl008'; await window.__studio.openModel('nativeWii/rom/player/pl008/pl008_model_2p.arc', 'model\\game\\pl008\\pl008_2p');
});
await phone.waitForFunction(() => document.getElementById('busy').hidden, null, { timeout: 600000 });
await phone.click('#paneRight .tab[data-tab="m3d"]');
await phone.evaluate(() => { document.getElementById('paneRight').dataset.size = 'full'; });
await phone.setInputFiles('#m3dFile', path.join(assets, 'kasa_hat.glb'));
await phone.waitForFunction(() => document.getElementById('busy').hidden, null, { timeout: 600000 });
await phone.waitForTimeout(700);
await phone.screenshot({ path: path.join(out, 'm09-phone-model3d.png') });
ok(await phone.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth + 1 && document.body.scrollWidth <= window.innerWidth + 1), '360px: Model 3D tab has no horizontal scroll');
// the shell's rule: buttons and icon buttons are touch targets of 44 px (the 22 px info tips are exempt)
const small = await phone.evaluate(() => [...document.querySelectorAll('#tab-m3d .btn, #tab-m3d .iconbtn, #tab-m3d select')].filter(e => e.offsetParent && e.getBoundingClientRect().height < 43.5).map(e => e.id || e.className || e.textContent.trim().slice(0, 20)));
ok(!small.length, '360px: Model 3D touch targets >= 44 px' + (small.length ? ': ' + small.join(', ') : ''));

ok(!errors.length, 'no console errors' + (errors.length ? ': ' + errors.slice(0, 3).join(' | ') : ''));
await browser.close();
console.log(fails ? `${fails} FAILED` : 'all ok');
process.exit(fails ? 1 : 0);
