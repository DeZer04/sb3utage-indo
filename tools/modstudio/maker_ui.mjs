// Drives "Buat Karakter" (js/charwiz.js) in headless Chromium: the switch, the eight steps, own model and weapon, leaving and going on, saving.
//   node tools/modstudio/maker_ui.mjs <shots dir> [part]   writes screenshots and the made packages there
// Three parts that need nothing from each other, so they can run side by side: 1 the steps, leaving and going on, saving;
// 2 own model and weapon; 3 every general to start from, and changing from one to another. Without a part: all, one after the other.
// Needs tools/modstudio/serve.mjs on PORT (default 8765) with the JP files root, PLAYWRIGHT_CORE and CHROME as ui_test.mjs.
import { createRequire } from 'node:module';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { encodePng } from '../../docs/modstudio/js/gltf.js';
import { crest, warrior } from './pixelart.mjs';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { parseRmd } from '../../docs/modstudio/js/rmd.js';
import { readPackage } from '../../docs/modstudio/js/sb3umod.js';
import { parseMoveset } from '../../docs/modstudio/js/moves.js';
import { doll, mallet } from './ownmodel.mjs';

const [shots, part = ''] = process.argv.slice(2), require = createRequire(import.meta.url), { chromium } = require(process.env.PLAYWRIGHT_CORE);
mkdirSync(shots, { recursive: true });
const browser = await chromium.launch({ executablePath: process.env.CHROME, headless: true, timeout: 600000,
  args: ['--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist', '--js-flags=--max-old-space-size=900'] });
let fails = 0, checks = 0;
const ok = (c, what) => { checks++; if (!c) { fails++; console.log('FAIL', what); } }, errors = [];
const ctx = await browser.newContext({ viewport: { width: 1280, height: 900 }, deviceScaleFactor: 1, acceptDownloads: true }), page = await ctx.newPage();
page.on('console', m => { if (m.type() === 'error' && !/^Failed to load resource/.test(m.text())) errors.push(m.text()); });      // loads: below, with their address
// the data check asks whether the character's own new file is on the disc already: it must not be
page.on('response', r => { if (r.status() >= 400 && !(r.status() === 404 && r.url().includes('/__game/nativeWii/roster/'))) errors.push(`[http ${r.status()}] ${r.url()}`); });
page.on('pageerror', e => errors.push('[pageerror] ' + e.message));
page.on('dialog', d => d.accept());
// without a graphics card the 3D view takes the whole computer: here it draws five pictures a second, enough to look at
await page.addInitScript(() => { const raf = window.requestAnimationFrame.bind(window); window.requestAnimationFrame = f => { setTimeout(() => raf(f), 190); return 0; }; });
page.setDefaultTimeout(300000);                    // a busy computer reads the game folder slowly
const T0 = Date.now(), shot = async n => { await page.waitForTimeout(400); await page.screenshot({ path: path.join(shots, n + '.png') }); console.log('shot', n, Math.round((Date.now() - T0) / 1000) + ' s'); };
const idle = () => page.waitForFunction(() => document.getElementById('busy').hidden, null, { timeout: 120000 });
const start = async () => {
  await page.goto(`http://localhost:${process.env.PORT || 8765}/modstudio/`);
  await page.evaluate(async () => {
    const { MapGame } = await import('/modstudio/js/game.js');
    const list = await (await fetch('/__game/list.json')).json(), get = async u => { const r = await fetch(u); return r.ok ? new Uint8Array(await r.arrayBuffer()) : null; };
    const g = new MapGame(p => get('/__game/' + p), list.map(x => x[0]), p => get('/__game/head/' + p));
    g.kind = 'folder'; g.known = 'Folder uji (JP asli)';
    await window.__studio.openGame(async () => g, 'test');
  });
  await idle();
};
const step = async k => { await page.click(`#makerView .step[data-mstep="${k}"]`); await idle(); }, text = s => page.textContent(s), hidden = s => page.evaluate(q => document.querySelector(q).hidden, s);

if (!part || part === '1') {
await start();
ok(!await hidden('#navMaker') && !await hidden('#navMaker2'), 'the page is offered to everybody');
ok(await hidden('#navRoster') && await hidden('#navRoster2'), 'Karakter Baru is not');
await page.click('#helpBtn'); await page.uncheck('#betaMaker'); ok(await hidden('#navMaker') && await hidden('#navMaker2'), 'the switch hides it');
await page.check('#betaMaker'); await shot('0_switch'); await page.click('#helpDlg [data-close]');
ok(!await hidden('#navMaker'), 'and shows it again');
// the kept characters are read from the browser's store: on a busy computer that takes a while, and the button is there before it
await page.evaluate(async () => { const { kv } = await import('/modstudio/js/shell.js'), get = kv.get; kv.get = async k => { if (k === 'maker.drafts') await new Promise(r => setTimeout(r, 1500)); return get.call(kv, k); }; });
await page.click('#navMaker'); await page.evaluate(() => { const b = document.getElementById('mkNew'); b.click(); b.click(); });
await page.waitForTimeout(2000); await idle(); const kept = await page.evaluate(() => (window.__studio.S.maker.state.list || []).length);
ok(kept === 1 && !await hidden('#mkWork'), `pressed twice before the list is there: one new character, and it opens (${kept} in the list)`);
if (await hidden('#mkWork')) { await page.click('#mkNew'); await idle(); }
await shot('1_base');
ok((await text('#mkBases')).includes('Katakura Kojuro'), 'the general to start from');
await step('check');
ok(await page.isDisabled('#mkSave') && /Nama karakter belum diisi/.test(await text('#mkNotes')), 'nothing can be saved yet, and it says why');
await step('name');
await page.fill('#mkName', 'Kaze Rin'); await page.fill('#mkArmy', '風軍'); await page.fill('#mkJa', '風鈴'); await page.fill('#mkAuthor', 'Tes');
await shot('2_name');
await step('colour');
const set = (part, sel, v) => page.evaluate(([p, s, x]) => { const e = document.querySelector(`#mkColours [data-part="${p}"] ${s}`); e.value = x; e.dispatchEvent(new Event('input')); }, [part, sel, v]);
await set('body', '.mk-col', '#2a8f9d'); await set('body', '.mk-val', '2.6'); await set('coat', '.mk-col', '#c98a2e'); await set('coat', '.mk-val', '2.4');
await page.waitForTimeout(1500); await shot('3_colour');
/** the model's colour on the page, in a small square at the chest and one at the lower clothes: [r, g, b] each */
const seen = () => page.evaluate(() => { const v = window.__studio.S.maker.state.viewer, c = document.createElement('canvas'), s = document.getElementById('mkCanvas'), g = c.getContext('2d'); v.renderer.render(v.scene, v.camera); c.width = s.width; c.height = s.height; g.drawImage(s, 0, 0);
  return [[0.5, 0.3], [0.5, 0.72]].map(([x, y]) => { const d = g.getImageData(c.width * x - 25, c.height * y - 15, 50, 30).data, a = [0, 0, 0]; for (let i = 0; i < d.length; i += 4) for (let k = 0; k < 3; k++) a[k] += d[i + k] / 1500; return a.map(Math.round); }); });
const [chest, lower] = await seen();
ok(chest[2] > chest[0] * 1.5 && lower[0] > lower[2] * 1.5, `both colours are on the model, changed one right after the other: ${chest} / ${lower}`);
await step('picture');
await page.click('#mkPhoto'); await page.waitForTimeout(600);
ok(await hidden('#mkSourceBox'), 'a photo of the general: nobody is asked where it comes from');
writeFileSync(path.join(shots, 'in_crest.png'), encodePng(crest().rgba, 256, 256));
await page.setInputFiles('#mkCrest', path.join(shots, 'in_crest.png')); await page.waitForTimeout(500);
ok(!await hidden('#mkSourceBox'), 'a crest of his own: the page asks where it comes from');
await step('check'); ok(await page.isDisabled('#mkSave') && /dari mana gambar/.test(await text('#mkNotes')), 'and nothing is saved without an answer');
await step('picture'); await page.fill('#mkSource', 'Gambar sendiri'); await page.check('#mkMine');
await page.evaluate(() => document.querySelector('#mkGrid').scrollIntoView({ block: 'center' }));
await shot('4_picture');
await step('strength');
await page.check('input[name="mkS_attack"][value="strong"]'); await shot('5_strength');
// skills on other buttons, effects in other colours and from another general
const choose = async (sel, v) => { await page.selectOption(sel, v); await idle(); }, sum = () => text('#mkSum_moves'), made = () => page.evaluate(() => { const d = window.__studio.S.maker.state.d; return { moves: d.moves, fx: d.fx, playing: window.__studio.S.maker.state.viewer.playing }; });
const fxPicture = g => page.evaluate(k => { const c = document.querySelector(`#mkFxShow [data-fx="${k}"]`), d = c.getContext('2d').getImageData(0, 0, c.width, c.height).data, s = [0, 0, 0]; let n = 1; for (let i = 0; i < d.length; i += 4) if (Math.max(d[i], d[i + 1], d[i + 2]) > 90) { n++; for (let j = 0; j < 3; j++) s[j] += d[i + j]; } return s.map(v => Math.round(v / n)); }, g);
await step('moves'); await page.waitForTimeout(1500); await shot('5b_moves');
ok(await sum() === 'asli' && await page.isDisabled('#mkMovesPlain'), 'nothing is changed at first');
const before = await fxPicture('skill');
await choose('[data-skill="b"][data-at="0"]', 'ab'); await choose('[data-skill="b"][data-at="1"]', 'lb'); await choose('#mkChain', '4'); await choose('#mkFinish', 'bb'); await page.waitForTimeout(900);
let made1 = await made();
ok(JSON.stringify(made1.moves.skills.b) === '["ab","lb"]' && made1.moves.chain === 4 && made1.moves.finish === 'bb' && await sum() === 'jurus diubah', 'the skills as they were chosen: ' + JSON.stringify(made1.moves));
ok(made1.playing, 'the chosen skill is shown on the model'); await shot('5c_skill');
await choose('[data-skill="b"][data-at="2"]', 'b'); await choose('[data-skill="b"][data-at="1"]', '');
ok(JSON.stringify((await made()).moves.skills.b) === '["ab"]', 'without a second skill there is no third');
await choose('[data-skill="b"][data-at="1"]', 'lb');
await page.evaluate(() => { const e = document.querySelector('#mkFxAll .mk-col'); e.value = '#22cc44'; e.dispatchEvent(new Event('input')); }); await page.waitForTimeout(900);
const green = await fxPicture('skill');
ok(green[1] > green[0] * 1.3 && green[1] > green[2] * 1.3 && !(before[1] > before[0] * 1.3 && before[1] > before[2] * 1.3), `the effects are green in the picture: ${before} -> ${green}`);
await page.evaluate(() => { document.querySelector('#mkFxMore').open = true; });
await choose('select[data-fx="square"]', 'g1'); await choose('select[data-fx="basara"]', 'game'); await choose('select[data-fx="ougi"]', 'own'); await page.waitForTimeout(900);
made1 = await made();
ok(made1.fx.from.square === 1 && made1.fx.basara.on === false && made1.fx.ougi.on && made1.fx.all.on, 'each kind of attack for itself: ' + JSON.stringify(made1.fx));
ok(await page.$eval('#mkFxParts [data-part="square"]', f => !f.querySelector('.mk-col')), 'another general\'s effects keep their colours');
await page.evaluate(() => document.querySelector('#mkFxShow').scrollIntoView({ block: 'start' })); await shot('5d_effects');
ok(await sum() === 'jurus dan efek diubah', 'the step says what was changed: ' + await sum());
await step('strength'); ok(!(await made()).playing, 'on the other steps the character stands still');

// leave, close the studio, go on; a draft of a newer studio lies beside it
await page.click('#navChars'); await page.waitForTimeout(700);
const drafts = add => page.evaluate(async a => { const { kv } = await import('/modstudio/js/shell.js'), l = await kv.get('maker.drafts') || []; if (a) await kv.set('maker.drafts', [...l, { v: 99, key: 'newer', base: 23 }]); return l.map(d => d.key); }, add);
await drafts(true);
await start();
await page.click('#navMaker'); await page.waitForSelector('#mkList [data-open]'); await idle();
ok(/Kaze Rin/.test(await text('#mkList')), 'the character is still there after the studio was closed');
await shot('6_list');
await page.click('#mkList [data-open]'); await idle();
ok(await page.getAttribute('#makerView .step[data-mstep="strength"]', 'aria-current') === 'step', 'it goes on at the step it was left at');
ok(await page.isChecked('input[name="mkS_attack"][value="strong"]'), 'with what was chosen');
await step('check');
ok(!await page.isDisabled('#mkSave'), 'everything is there: it can be saved');
// a character from before the ids were kept short: refused, with a button; his name stays
ok(!await page.$('#mkNotes [data-short]'), 'nothing about a code that is short enough');
await page.evaluate(() => Object.assign(window.__studio.S.maker.state.d, { modId: 'kaze-rin-hayate-2mp4', charId: 'kaze_rin_hayate' }));
await step('name'); await step('check');
ok(await page.isDisabled('#mkSave') && /terlalu panjang/.test(await text('#mkNotes')), 'long ids of an older page are refused');
await page.evaluate(() => document.querySelector('#mkNotes').scrollIntoView({ block: 'center' })); await shot('7a_long');
await page.click('#mkNotes [data-short]');
ok(!await page.isDisabled('#mkSave') && !/terlalu panjang/.test(await text('#mkNotes')) && /Hapus versi lamanya/.test(await text('#mkNotes')), 'the button makes them short, and it says what to do with the old one');
ok((await page.evaluate(() => window.__studio.S.maker.state.d.name)) === 'Kaze Rin', 'the name stays'); await shot('7b_short');
await shot('7_check');
const [dl] = await Promise.all([page.waitForEvent('download', { timeout: 120000 }), page.click('#mkSave')]);
await dl.saveAs(path.join(shots, 'maker_ui.sb3umod')); await idle();
ok(/^kaze-rin-[0-9a-z]{4}-1\.0\.sb3umod$/.test(dl.suggestedFilename()), 'its file name: ' + dl.suggestedFilename());
{
  const pk = await readPackage(new Uint8Array(readFileSync(path.join(shots, 'maker_ui.sb3umod')))), f = pk.manifest.files.find(x => x.path.endsWith('/moveset.toml'));
  const mv = f && parseMoveset(new TextDecoder().decode(pk.files[f.payload]), 23);
  ok(mv && JSON.stringify(mv.moves.skills.b) === '["ab","lb"]' && mv.moves.chain === 4 && mv.moves.finish === 'bb', 'the skills are in the package');
  ok(pk.manifest.files.some(x => x.path.endsWith('/pl023_def.arc')), 'and so are the effects');
}
ok(/Tersimpan/.test(await text('#mkDone')) && /belum dicoba/.test(await text('#mkDone')), 'saved, and says that nobody has tried it');
ok(/belum diperiksa oleh SB3Utage/.test(await text('#mkDone')) && /Kirim ke Mod Library/.test(await text('#mkDone')) && /jangan dipakai saat bermain berdua/.test(await text('#mkDone')), 'not checked by the project, how to share it, not for co-op yet');
await shot('8_saved');
await step('name'); await page.fill('#mkName', 'Kaze Ren'); await step('check');
const [again] = await Promise.all([page.waitForEvent('download', { timeout: 120000 }), page.click('#mkSave')]);
ok(again.suggestedFilename() === dl.suggestedFilename(), 'a new name keeps the id');
await page.setViewportSize({ width: 390, height: 800 }); await step('colour'); await shot('9_phone');
ok(await page.evaluate(() => document.documentElement.scrollWidth <= 391), 'no sideways scrolling on a phone');
ok(await page.evaluate(() => new Set([...document.querySelectorAll('.bottomnav .nav')].filter(b => !b.hidden).map(b => Math.round(b.getBoundingClientRect().top))).size === 1), 'the phone menu stays in one row');
ok(await page.evaluate(() => [...document.querySelectorAll('#makerView .step b')].every(b => b.scrollWidth <= b.clientWidth + 1 && b.getBoundingClientRect().right <= b.closest('.step').getBoundingClientRect().right)), 'the names of the steps fit on a phone');
await step('picture'); await shot('10_phone_picture'); await step('moves'); await page.waitForTimeout(600); await page.evaluate(() => document.querySelector('#mkMoves').scrollIntoView({ block: 'start' })); await shot('10_phone_moves');
const cut = await page.evaluate(() => [...document.querySelectorAll('#mkMoves select')].filter(s => {
  const c = getComputedStyle(s), g = document.createElement('canvas').getContext('2d'); g.font = `${c.fontWeight} ${c.fontSize} ${c.fontFamily}`;
  return g.measureText(s.selectedOptions[0].textContent.trim()).width + parseFloat(c.paddingLeft) + parseFloat(c.paddingRight) + 18 > s.clientWidth;   // 18: the arrow
}).map(s => `${s.dataset.skill || s.id} ${s.clientWidth}px: ${s.selectedOptions[0].textContent}`));
ok(cut.length === 0, 'a skill\'s name is cut off on a phone: ' + cut.join(', '));
ok(await page.evaluate(() => document.documentElement.scrollWidth <= 391), 'no sideways scrolling with the skills'); await step('colour');
await page.setViewportSize({ width: 1280, height: 900 });
await page.click('#mkHomeBtn'); await page.click('#mkList [data-del]'); await page.waitForTimeout(300);
ok(!/Kaze/.test(await text('#mkList')), 'a character can be deleted');
ok((await drafts(false)).join() === 'newer', 'and a draft this studio cannot read is still kept');
}

if (!part || part === '2') {
// ---- an own body and an own weapon, drawn by ownmodel.mjs on the general's skeleton; the rest of the draft is there already
await start();
await page.evaluate(async cg => {
  const { kv, store } = await import('/modstudio/js/shell.js'), { newDraft } = await import('/modstudio/js/charcore.js');
  store.set('beta.maker', true);
  await kv.set('maker.drafts', [{ ...newDraft('two'), name: 'Kaze Ren', author: 'Tes', source: 'Gambar sendiri', mine: true, art: { cg: { rgba: Uint8Array.from(atob(cg), c => c.charCodeAt(0)), w: 512, h: 512 }, face: null, kamon: null } }]);
}, Buffer.from(warrior().rgba).toString('base64'));
await start(); await page.click('#navMaker'); await page.waitForSelector('#mkList [data-open]'); await page.click('#mkList [data-open]'); await idle();
const disc = async f => new Uint8Array(await (await fetch(`http://localhost:${process.env.PORT || 8765}/__game/nativeWii/rom/player/pl023/${f}`)).arrayBuffer());
const general = parseRmd(Arc.parse(await disc('pl023_model_2p.arc')).get('model\\game\\pl023\\pl023_2p', TYPES.RMD).data), put = (n, b) => { const f = path.join(shots, n); writeFileSync(f, b); return f; };
const dollFile = put('in_doll.glb', doll(general)), fineFile = put('in_doll_fine.glb', doll(general, { fine: 4 })), malletFile = put('in_mallet.glb', mallet()), junkFile = put('in_junk.glb', new Uint8Array(900).fill(9));
const wipe = async () => { await page.waitForTimeout(700); await idle(); }, radio = (n, v) => page.check(`input[name="${n}"][value="${v}"]`);
await step('colour'); await radio('mkShape', 'own');
const [orig] = await Promise.all([page.waitForEvent('download'), page.click('#mkModelGet')]);
ok(/^katakura-kojuro\.glb$/.test(orig.suggestedFilename()), 'the general for Blender: ' + orig.suggestedFilename()); await wipe();
await page.setInputFiles('#mkModelFile', junkFile); await wipe(); await shot('11_junk');
ok(/bukan model \.glb/.test(await text('#mkModelNotes')), 'a wrong file: said beside it');
await page.setInputFiles('#mkModelFile', fineFile); await wipe();
ok(/disederhanakan otomatis/.test(await text('#mkModelNotes')) && /^9\.\d{3} segitiga/.test(await text('#mkModelInfo')), 'too many triangles: ' + await text('#mkModelInfo'));
await page.setInputFiles('#mkModelFile', dollFile); await wipe(); await shot('12_doll');
ok(await hidden('#mkColourBox') && !/bukan model/.test(await text('#mkModelNotes')), 'the general\'s colours are gone with his body');
await radio('mkMode', 'add'); await wipe(); ok(!await hidden('#mkColourBox'), 'on top of his body they are back'); await radio('mkMode', 'all'); await wipe();
await step('weapon'); await wipe(); await shot('13_weapon');
await radio('mkWShape', 'own'); await page.setInputFiles('#mkWeaponFile', malletFile); await wipe(); await shot('14_mallet');
ok(await page.evaluate(() => (window.__studio.S.maker.state.viewer.attachments || []).length) >= 2, 'the own weapon is in both hands');
await page.check('#mkSheath'); await wipe();
await step('strength'); await page.selectOption('#mkAlly', '0'); await shot('15_strength');
ok((await page.$$eval('#mkAlly option', l => l.map(o => o.textContent))).length === 13, 'the partners, without the general himself');
await page.waitForTimeout(900);
await start(); await page.click('#navMaker'); await page.waitForSelector('#mkList [data-open]'); await page.click('#mkList [data-open]'); await idle(); await step('colour');
ok(await text('#mkModelName') === 'in_doll.glb' && /3\.168 segitiga/.test(await text('#mkModelInfo')), 'model, weapon and partner are there after the studio was closed');
ok(await page.evaluate(async () => { const { kv } = await import('/modstudio/js/shell.js'); return (await kv.get('maker.drafts')).filter(d => d.v === 1).every(d => !d.model.glb && !d.weapon.own.glb); }), 'the files lie apart from the list');
await step('check'); await shot('16_check'); ok(!await page.isDisabled('#mkSave'), 'it can be saved');
const [own] = await Promise.all([page.waitForEvent('download', { timeout: 120000 }), page.click('#mkSave')]);
await own.saveAs(path.join(shots, 'maker_own.sb3umod')); await idle();
const names = (await readPackage(new Uint8Array(readFileSync(path.join(shots, 'maker_own.sb3umod'))))).manifest.files.map(f => f.path.split('/').pop()).sort();
ok(names.filter(n => /_wep0\d_2p\.arc$/.test(n)).length === 7 && ['moveset.toml', 'pl023_ev_face_2p.arc', 'pl023_ev_hand_2p.arc', 'pl023_model_2p.arc'].every(n => names.includes(n)), 'everything is in the package: ' + names.join(' '));
await page.setViewportSize({ width: 390, height: 800 }); await step('weapon'); await wipe(); await shot('17_phone_weapon'); await step('colour'); await wipe(); await shot('18_phone_model');
ok(await page.evaluate(() => document.documentElement.scrollWidth <= 391), 'no sideways scrolling with an own model');
await page.click('#mkModelDel'); await wipe(); await radio('mkShape', 'game'); await wipe();
ok(await page.evaluate(async () => { const { kv } = await import('/modstudio/js/shell.js'); const d = (await kv.get('maker.drafts')).find(x => x.v === 1); return !d.model && !await kv.get(`maker.file.${d.key}.model`) && !!await kv.get(`maker.file.${d.key}.weapon`); }), 'a deleted model is gone, the weapon stays');

}
if (!part || part === '3') {
// ---- every general a character can start from, and going from one to another
await start();
const BASES = await page.evaluate(async () => { const { BASES } = await import('/modstudio/js/roster.js'), { FIRST_BASES } = await import('/modstudio/js/charcore.js'); return FIRST_BASES.map(b => ({ id: b, name: BASES[b].name, pl: BASES[b].pl })); });
await page.click('#navMaker'); await page.waitForTimeout(600); await page.click('#mkNew'); await idle();
ok(await page.$$eval('#mkBases input', l => l.map(r => +r.value)).then(l => l.join() === BASES.map(b => b.id).join()) && await page.isChecked(`#mkBases input[value="${BASES[0].id}"]`), 'the generals to start from: ' + BASES.map(b => b.name).join(', '));
await page.waitForFunction(() => window.__studio.S.maker.state.atlas); await page.waitForTimeout(300);
ok(await page.$$eval('#mkBases canvas', l => new Set(l.map(c => c.toDataURL())).size) === BASES.length, 'each with his own face'); await shot('20_bases');
const state = () => page.evaluate(async () => { const { Arc, TYPES } = await import('/modstudio/js/arc.js'), M = window.__studio.S.maker.state, d = M.d; return { base: d.base, info: M.info.base, body: Arc.parse(M.bytes).members.filter(m => m.type === TYPES.RMD).map(m => m.name).join(' '), cg: !!d.art.cg, photo: d.photo, colours: Object.keys(d.colours).length, moves: d.moves, fx: d.fx }; });
const right = (s, b) => s.base === b.id && s.info === b.id && s.body.includes(b.pl), pick = async b => { await step('base'); await page.check(`#mkBases input[value="${b.id}"]`); await idle(); };
const tint = hex => page.evaluate(x => document.querySelectorAll('#mkColours .mk-col').forEach(e => { e.value = x; e.dispatchEvent(new Event('input')); }), hex);
await step('name'); await page.fill('#mkName', 'Kaze Rin'); await page.fill('#mkAuthor', 'Tes');
await step('colour'); await tint('#2a8f9d'); await step('picture'); await page.click('#mkPhoto'); await page.waitForTimeout(500); let s = await state();
ok(s.cg && s.photo && s.colours > 0, 'colours and a photo of the first general');
await pick(BASES[1]); s = await state();
ok(right(s, BASES[1]) && !s.cg && !s.photo && !s.colours && !s.moves && !s.fx, 'another general: the photo and the colours of the one before are gone: ' + JSON.stringify(s));
// chosen one after the other without waiting, as with the arrow keys; the store answers slowest for the first
await page.evaluate(async ids => { const g = window.__studio.S.game, read = g.read; let n = 0; g.read = async p => { const wait = Math.max(0, 900 - 60 * n++); await new Promise(r => setTimeout(r, wait)); return read.call(g, p); };
  for (const i of ids) { const r = document.querySelector(`#mkBases input[value="${i}"]`); r.checked = true; r.dispatchEvent(new Event('change')); await new Promise(f => setTimeout(f, 40)); } window.__read = () => { g.read = read; }; }, [BASES[2].id, BASES[3].id, BASES[4].id, BASES[3].id]);
await page.waitForTimeout(2500); await idle(); await page.waitForTimeout(500); await page.evaluate(() => window.__read()); s = await state();
ok(right(s, BASES[3]), 'chosen quickly one after the other: only the last one counts: ' + JSON.stringify(s));
for (const b of BASES.slice(1)) {
  await pick(b); ok(right(await state(), b), b.name + ' is there');
  await step('colour'); ok(await page.$$eval('#mkColours fieldset', l => l.length) > 0, b.name + ': something to colour'); await tint('#2a8f9d'); await page.waitForTimeout(700); await shot(`21_${b.pl}_colour`);
  await step('weapon'); await page.waitForTimeout(900); ok(await page.evaluate(() => (window.__studio.S.maker.state.viewer.attachments || []).length) > 0, b.name + ': his weapon is shown'); await shot(`22_${b.pl}_weapon`);
  await step('picture'); await page.click('#mkPhoto'); await page.waitForTimeout(500); await shot(`23_${b.pl}_picture`);
  await step('moves'); await page.waitForTimeout(600); await page.selectOption('[data-skill="b"][data-at="0"]', 'ab'); await idle(); await page.selectOption('[data-skill="b"][data-at="1"]', 'lb'); await idle();
  await page.evaluate(() => { const e = document.querySelector('#mkFxAll .mk-col'); e.value = '#22cc44'; e.dispatchEvent(new Event('input')); }); await page.waitForTimeout(500);
  await step('strength'); ok(await page.$$eval('#mkAlly option', (l, i) => !l.some(o => o.value === String(i)), b.id), b.name + ' is not his own partner');
  await step('check'); ok(!await page.isDisabled('#mkSave'), b.name + ': it can be saved: ' + (await page.isDisabled('#mkSave') ? await text('#mkNotes') : ''));
  const [f] = await Promise.all([page.waitForEvent('download', { timeout: 120000 }), page.click('#mkSave')]), to = path.join(shots, `base_${b.pl}.sb3umod`); await f.saveAs(to); await idle();
  const pk = await readPackage(new Uint8Array(readFileSync(to))), files = pk.manifest.files.map(x => x.path.split('/').pop()), at = pk.manifest.files.find(x => x.path.endsWith('/moveset.toml')), mv = at && parseMoveset(new TextDecoder().decode(pk.files[at.payload]), b.id);
  ok(files.includes(`${b.pl}_model_2p.arc`) && files.includes(`${b.pl}_def.arc`) && files.every(n => !/^pl\d{3}_/.test(n) || n.startsWith(b.pl)), b.name + ': only his files are in the package: ' + files.join(' '));
  ok(mv && JSON.stringify(mv.moves.skills.b) === '["ab","lb"]', b.name + ': his skills on another button');
}
}
ok(!errors.length, 'no errors in the browser: ' + errors.slice(0, 5).join(' | '));
await browser.close();
console.log(`${checks - fails}/${checks} checks passed`);
process.exit(fails ? 1 : 0);
