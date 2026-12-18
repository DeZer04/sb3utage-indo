// The Gerakan (motion) panel in headless Chromium: timing preview + apply, a pose key, a whole-motion offset, a swap
// from another character, undo / redo, revert, then the Mod wizard's .sb3umod, opened again ("Buka paket"): the LMT
// members must come back byte for byte. Screenshots of each step, phone width check.
//   node tools/modstudio/anim_test.mjs <shots dir> [port] [--keep DIR]
// Needs serve.mjs with a game root holding at least rom/player/pl008 and pl000, PLAYWRIGHT_CORE and CHROME (ui_test.mjs).
import { createRequire } from 'node:module';
import { mkdirSync, writeFileSync, readFileSync } from 'node:fs';
import path from 'node:path';

const args = process.argv.slice(2);
const keep = args.includes('--keep') ? args[args.indexOf('--keep') + 1] : null;
const [out, port = '8766'] = args.filter((a, i) => !a.startsWith('--') && args[i - 1] !== '--keep');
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
const openGame = async p => p.evaluate(async () => {
  const { MapGame } = await import('/modstudio/js/game.js');
  const list = await (await fetch('/__game/list.json')).json();
  const get = async u => { const r = await fetch(u); return r.ok ? new Uint8Array(await r.arrayBuffer()) : null; };
  const g = new MapGame(p => get('/__game/' + p), list.map(x => x[0]), p => get('/__game/head/' + p));
  g.kind = 'folder'; g.known = 'Folder uji (JP asli)';
  await window.__studio.openGame(async () => g, 'test');
});
await openGame(page);
await idle();
const openModel = async (pl, file, rmd) => {
  await page.evaluate(async ([pl, file, rmd]) => { window.__studio.S.char = pl; await window.__studio.openModel(`nativeWii/rom/player/${pl}/${file}`, rmd); }, [pl, file, rmd]);
  await idle(); await page.waitForTimeout(800);
};
const pickMotion = async (set, idx) => {
  await page.evaluate(([set, idx]) => {
    const S = window.__studio.S, k = S.motions.findIndex(m => m.name.endsWith('\\' + set));
    const s = document.getElementById('motionSel'); s.value = k + ':' + idx; s.dispatchEvent(new Event('change'));
  }, [set, idx]);
  await page.waitForTimeout(700);
};
const state = () => page.evaluate(() => {
  const S = window.__studio.S, A = S.anim.state, m = A.doc && A.doc.slots[A.idx];
  return { frames: m && m.frames, loop: m && m.loop, tracks: m && m.tracks.length, edits: [...S.edits.keys()], hist: window.__studio.hist.state.undo.map(e => e.label),
    notes: [...S.notes].map(([p, n]) => [p, [...n.values()]]), viewFrames: S.viewer.motion && S.viewer.motion.frames };
});
const lmtBytes = (p, name) => page.evaluate(async ([p, name]) => {
  const S = window.__studio.S, a = S.edits.get(p);
  const m = a && a.members.find(x => x.name === name && x.type === 0x76820d81);
  if (!m) return null;
  const d = new Uint8Array(await crypto.subtle.digest('SHA-1', m.data));
  return Array.from(d, x => x.toString(16).padStart(2, '0')).join('') + ':' + m.data.length;
}, [p, name]);

const P8 = 'nativeWii/rom/player/pl008/', ID = 'motion\\pl008\\pl008_id', BATTLE = 'motion\\pl008\\pl008';
await openModel('pl008', 'pl008_model.arc', 'model\\game\\pl008\\pl008');
await pickMotion('pl008_id', 0);
await page.click('#paneRight .tab[data-tab="anim"]');
await page.waitForTimeout(800);
ok(await page.isVisible('#tab-anim'), 'Gerakan tab opens');
ok(/Gerak #0/.test(await page.textContent('#animInfo')) && /201 frame/.test(await page.textContent('#animInfo')), 'info shows the motion: ' + (await page.textContent('#animInfo')).replace(/\s+/g, ' ').slice(0, 140));
ok(await page.locator('#animSrcChar option').count() >= 2, 'source characters listed');
await shot('a01-panel');

// ---- timing: 50% slower, preview then apply
await page.fill('#animSpeed', '50'); await page.dispatchEvent('#animSpeed', 'input');
await page.waitForTimeout(500);
let s = await state();
ok(s.viewFrames === 401 && s.frames === 201, `speed 50% preview: the view plays 401 frames, the mod still 201 (${s.viewFrames}/${s.frames})`);
ok(/201 → 401/.test(await page.textContent('#animTimeMsg')), 'timing message: ' + (await page.textContent('#animTimeMsg')));
await shot('a02-speed-preview');
await page.click('#animTimeApply'); await idle(); await page.waitForTimeout(600);
s = await state();
ok(s.frames === 401 && s.edits.includes(P8 + 'pl008_id.arc'), 'speed applied: 401 frames, pl008_id.arc in the mod');
ok(s.hist.length === 1 && /kecepatan 50%/.test(s.hist[0]), 'one undo step: ' + s.hist.join(' | '));
ok(JSON.stringify(s.notes).includes('Gerak #0: kecepatan 50%'), 'Perubahan note: ' + JSON.stringify(s.notes));

// ---- pose: a key on the head at frame 100, then the right arm over the whole motion
await page.evaluate(() => { const S = window.__studio.S; S.viewer.playing = false; S.viewer.poseAt(100); document.getElementById('frameSlider').value = 100; document.getElementById('frameSlider').dispatchEvent(new Event('input')); });
await page.selectOption('#animJoint', '4');
await page.fill('#animRy', '60'); await page.dispatchEvent('#animRy', 'input');
await page.waitForTimeout(400);
ok(/frame 100/.test(await page.textContent('#animPoseMsg')), 'pose preview: ' + (await page.textContent('#animPoseMsg')));
await shot('a03-head-key-preview');
await page.click('#animPoseApply'); await idle(); await page.waitForTimeout(600);
const keys = await page.$$eval('#animKeys [data-f]', b => b.map(x => +x.dataset.f));
ok(keys.includes(100), 'key 100 in the head key list (' + keys.length + ' keys)');
await page.selectOption('#animJoint', '6');
await page.selectOption('#animPoseMode', 'all'); await page.dispatchEvent('#animPoseMode', 'change');
await page.fill('#animRz', '-70'); await page.dispatchEvent('#animRz', 'input');
await page.waitForTimeout(400);
await shot('a04-arm-all-preview');
await page.click('#animPoseApply'); await idle(); await page.waitForTimeout(600);
s = await state();
ok(s.hist.length === 3, 'three undo steps: ' + s.hist.join(' | '));
await shot('a05-arm-applied');
// joint picking by a click in the 3D view (the marker follows)
const picked = await page.evaluate(() => {
  const S = window.__studio.S, P = S.viewer.poser, node = P.recs[P.byJoint.get(19)].node, w = S.viewer.world[node];
  const r = S.viewer.canvas.getBoundingClientRect();
  const v = { x: w[12], y: w[13], z: w[14] };
  const T = S.viewer.camera; T.updateMatrixWorld();
  const e = T.matrixWorldInverse.elements, pm = T.projectionMatrix.elements;
  const vx = e[0] * v.x + e[4] * v.y + e[8] * v.z + e[12], vy = e[1] * v.x + e[5] * v.y + e[9] * v.z + e[13], vz = e[2] * v.x + e[6] * v.y + e[10] * v.z + e[14];
  const cx = pm[0] * vx + pm[8] * vz, cy = pm[5] * vy + pm[9] * vz, cw = -vz;
  return [r.left + (cx / cw + 1) / 2 * r.width, r.top + (1 - cy / cw) / 2 * r.height];
});
await page.mouse.click(picked[0], picked[1]);
await page.waitForTimeout(400);
ok(await page.$eval('#animJoint', s => s.value) === '19', 'a click on a joint in the 3D view picks it (' + await page.$eval('#animJoint', s => s.value) + ')');

// ---- undo / redo
await page.keyboard.press('Control+z'); await idle(); await page.waitForTimeout(600);
s = await state();
ok(s.hist.length === 2 && s.frames === 401, 'undo: the arm offset is gone, 2 steps left');
await page.keyboard.press('Control+y'); await idle(); await page.waitForTimeout(600);
s = await state();
ok(s.hist.length === 3, 'redo: the arm offset is back');
const idSha = await lmtBytes(P8 + 'pl008_id.arc', ID);

// ---- swap: the battle idle (pl008 #0) gets Date Masamune's battle idle (pl000 #0), retargeted
await pickMotion('pl008', 0);
await page.waitForTimeout(500);
await page.selectOption('#animSrcChar', 'pl000'); await page.waitForTimeout(800); await idle();
ok(/Pertempuran/.test(await page.$eval('#animSrcSet', s => s.options[s.selectedIndex].text)), 'source set: the battle set of pl000');
await page.selectOption('#animSrcMotion', '0');
ok(await page.$eval('#animSrcEvents', s => s.value) === 'flags', 'another character: events default to flags only');
await page.click('#animSwapPreview'); await idle(); await page.waitForTimeout(800);
const rep = await page.textContent('#animSwapReport');
ok(/track cocok/.test(rep), 'swap report: ' + rep.replace(/\s+/g, ' ').slice(0, 300));
await shot('a06-swap-preview');
await page.click('#animSwapApply'); await idle(); await page.waitForTimeout(800);
s = await state();
ok(s.edits.some(p => p.endsWith('pl008_def.arc')) && /diganti/.test(s.hist[s.hist.length - 1]), 'swap applied to pl008_def.arc: ' + s.hist[s.hist.length - 1]);
await shot('a07-swap-applied');
const defSha = await lmtBytes(P8 + 'pl008_def.arc', BATTLE);

// ---- revert one motion: pl008 #0 back to the game's, then redo it
ok(await page.isVisible('#animEdited button'), '"Kembalikan gerak ini" shown for the edited motion');
await page.click('#animEdited button'); await idle(); await page.waitForTimeout(600);
s = await state();
ok(!s.edits.some(p => p.endsWith('pl008_def.arc')), 'revert: pl008_def.arc is no longer in the mod (back to the original)');
await page.keyboard.press('Control+z'); await idle(); await page.waitForTimeout(600);
ok(await lmtBytes(P8 + 'pl008_def.arc', BATTLE) === defSha, 'undo of the revert brings the same bytes back');

// ---- Blender: export pl008_id #0 (edited, 401 frames) as .glb with its animation, import it into the battle set's #5
await pickMotion('pl008_id', 0);
const [dg] = await Promise.all([page.waitForEvent('download', { timeout: 600000 }), page.click('#animGlbExport')]);
await idle();
const glb = await save(dg);
const glbJson = JSON.parse(new TextDecoder().decode(glb.subarray(20, 20 + new DataView(glb.buffer, glb.byteOffset).getUint32(12, true))));
ok(dg.suggestedFilename().endsWith('_pl008_id_0.glb') && glbJson.animations && glbJson.animations[0].extras.sb3u.frames === 401,
  `.glb exported with the motion: ${dg.suggestedFilename()} (${(glb.length / 1024).toFixed(0)} KB, ${glbJson.animations[0].channels.length} channels)`);
const glbFile = path.join(out, 'pl008_id_0.glb');
writeFileSync(glbFile, glb);
await pickMotion('pl008', 5);
await page.setInputFiles('#animGlbFile', glbFile);
await idle(); await page.waitForTimeout(700);
ok(await page.isVisible('#animGlbImport') && /401 frame/.test(await page.textContent('#animGlbReport')), 'glb import preview: ' + (await page.textContent('#animGlbReport')).replace(/\s+/g, ' ').slice(0, 160));
await shot('a075-glb-import-preview');
await page.click('#animGlbApply'); await idle(); await page.waitForTimeout(700);
s = await state();
ok(s.frames === 401 && /dari pl008_id_0\.glb/.test(s.hist[s.hist.length - 1]), `glb applied to pl008 #5: ${s.frames} frames, "${s.hist[s.hist.length - 1]}"`);
const defSha2 = await lmtBytes(P8 + 'pl008_def.arc', BATTLE);

// ---- the Mod wizard: .sb3umod, then open it again
await page.evaluate(() => window.__studio.go('mod'));
await page.waitForTimeout(500);
await page.fill('#metaForm [name=id]', 'anim-test').catch(() => {});
await page.fill('#metaForm [name=name]', 'Gerakan test').catch(() => {});
await page.fill('#metaForm [name=version]', '1.0').catch(() => {});
await page.fill('#metaForm [name=author]', 'studio-test').catch(() => {});
for (let i = 0; i < 3; i++) { await page.click('#wizNext'); await page.waitForTimeout(300); }
await idle();
await shot('a08-wizard-export');
const [d1] = await Promise.all([page.waitForEvent('download', { timeout: 600000 }), page.click('#exportBtn')]);
await idle();
const pkg = await save(d1);
ok(pkg.length > 1000 && pkg[0] === 0x50 && pkg[1] === 0x4B, `.sb3umod exported (${pkg.length} B)`);
// a fresh studio: open the game, open the package
const page2 = await ctx.newPage();
page2.on('pageerror', e => { errors.push('[pageerror 2] ' + e.message); console.log('[pageerror 2]', e.message); });
page2.on('dialog', d => d.accept());
await page2.goto(`http://localhost:${port}/modstudio/`);
await page2.waitForFunction(() => document.querySelector('#icons svg'));
await openGame(page2);
await page2.waitForFunction(() => document.getElementById('busy').hidden, null, { timeout: 600000 });
const pkgFile = path.join(out, 'anim-test.sb3umod');
writeFileSync(pkgFile, pkg);
await page2.evaluate(() => window.__studio.go('mod'));
await page2.setInputFiles('#openPkg', pkgFile);
await page2.waitForFunction(() => document.getElementById('busy').hidden && window.__studio.S.edits.size > 0, null, { timeout: 600000 });
const back = await page2.evaluate(async ([a, b, ID, BATTLE]) => {
  const S = window.__studio.S, sha = async m => Array.from(new Uint8Array(await crypto.subtle.digest('SHA-1', m.data)), x => x.toString(16).padStart(2, '0')).join('') + ':' + m.data.length;
  const ga = S.edits.get(a), gb = S.edits.get(b);
  return [ga && await sha(ga.members.find(x => x.name === ID && x.type === 0x76820d81)), gb && await sha(gb.members.find(x => x.name === BATTLE && x.type === 0x76820d81))];
}, [P8 + 'pl008_id.arc', P8 + 'pl008_def.arc', ID, BATTLE]);
ok(back[0] === idSha, `package opened again: pl008_id LMT identical (${back[0]})`);
ok(back[1] === defSha2, `package opened again: pl008_def LMT identical (${back[1]})`);
// the reopened motion plays in the panel with its new length
await page2.evaluate(async () => { const S = window.__studio.S; S.char = 'pl008'; await window.__studio.go('chars'); await window.__studio.openModel('nativeWii/rom/player/pl008/pl008_model.arc', 'model\\game\\pl008\\pl008'); });
await page2.waitForFunction(() => document.getElementById('busy').hidden, null, { timeout: 600000 });
const f2 = await page2.evaluate(() => { const S = window.__studio.S, k = S.motions.findIndex(m => m.name.endsWith('\\pl008_id')); const s = document.getElementById('motionSel'); s.value = k + ':0'; s.dispatchEvent(new Event('change')); return S.viewer.motion.frames; });
ok(f2 === 401, 'reopened mod: pl008_id #0 plays 401 frames');

// ---- phone: the Gerakan tab in the bottom sheet, no horizontal scroll at 360 px
const phone = await (await browser.newContext({ viewport: { width: 360, height: 760 }, deviceScaleFactor: 1, hasTouch: true })).newPage();
phone.on('pageerror', e => { errors.push('[pageerror phone] ' + e.message); });
await phone.goto(`http://localhost:${port}/modstudio/`);
await phone.waitForFunction(() => document.querySelector('#icons svg'));
await openGame(phone);
await phone.evaluate(async () => { window.__studio.S.char = 'pl008'; await window.__studio.openModel('nativeWii/rom/player/pl008/pl008_model.arc', 'model\\game\\pl008\\pl008'); });
await phone.waitForFunction(() => document.getElementById('busy').hidden, null, { timeout: 600000 });
await phone.click('#paneRight .tab[data-tab="anim"]');
await phone.evaluate(() => { document.getElementById('paneRight').dataset.size = 'full'; });
await phone.waitForTimeout(700);
await phone.screenshot({ path: path.join(out, 'a09-phone-anim.png') });
ok(await phone.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth + 1 && document.body.scrollWidth <= window.innerWidth + 1), '360px: Gerakan tab has no horizontal scroll');
const small = await phone.evaluate(() => [...document.querySelectorAll('#tab-anim .btn, #tab-anim select')].filter(e => e.offsetParent && e.getBoundingClientRect().height < 43.5).map(e => e.id || e.className || e.textContent.trim().slice(0, 20)));
ok(!small.length, '360px: Gerakan touch targets >= 44 px' + (small.length ? ': ' + small.join(', ') : ''));

ok(!errors.length, 'no console errors' + (errors.length ? ': ' + errors.slice(0, 3).join(' | ') : ''));
await browser.close();
console.log(fails ? `${fails} FAILED` : 'all ok');
process.exit(fails ? 1 : 0);
