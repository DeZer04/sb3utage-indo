// The Efek panel and the effect / pack parts of the Gerakan panel in a headless browser (cdp.mjs):
//   node tools/modstudio/serve.mjs 8790 <JP files root>  (another terminal)
//   node tools/modstudio/fx_ui_test.mjs <shots dir> [port] [part: fx | anim | mod | phone]
import { mkdirSync } from 'node:fs';
import path from 'node:path';
import { openBrowser } from './cdp.mjs';

const [out, port = '8790', part = 'fx'] = process.argv.slice(2);
mkdirSync(out, { recursive: true });
const b = await openBrowser({ width: part === 'phone' ? 390 : 1280, height: part === 'phone' ? 844 : 860 });
let fails = 0;
const t0 = Date.now(), ok = (c, what) => { console.log((c ? 'ok   ' : 'FAIL ') + what + ` [${((Date.now() - t0) / 1000).toFixed(0)}s]`); if (!c) fails++; };
const shot = async n => { await quiet(); if (/anim|phone/.test(n)) await b.run(async () => { const V = window.__studio && window.__studio.S.viewer; if (V) { V.setActive(true); await new Promise(r => setTimeout(r, 400)); V.setActive(false); } }); await b.shot(path.join(out, `${n}.png`)); };
const idle = () => b.until(() => document.getElementById('busy').hidden);
const hist = () => b.run(() => window.__studio.hist.state.undo.map(e => e.label));
const state = () => b.run(() => { const S = window.__studio.S; return { edits: [...S.edits.keys()].map(p => p.split('/').pop()).sort(), notes: [...S.notes].flatMap(([p, n]) => [...n].map(([k, v]) => `${p.split('/').pop()} ${k.split('\\').pop()} ${v}`)) }; });
/** a member of an edited ARC against the game's: {twin: def = id, same: = original, n: members} */
const member = (pl, name, type) => b.run(async (pl, name, type) => {
  const S = window.__studio.S, { Arc } = await import('/modstudio/js/arc.js'), { equalBytes } = await import('/modstudio/js/bin.js');
  const dir = `nativeWii/rom/player/${pl}/${pl}`, [d, i] = [dir + '_def.arc', dir + '_id.arc'].map(p => S.edits.get(p));
  const o = Arc.parse(await S.game.read(dir + '_def.arc')).get(name, type), a = d && d.get(name, type), c = i && i.get(name, type);
  return { twin: !!a && !!c && equalBytes(a.data, c.data), same: !!a && !!o && equalBytes(a.data, o.data), n: d ? d.members.length : 0 };
}, pl, name, type);
const EFL = 0x6d5ae854, MEF = 0x052cce4e;
const quiet = () => b.run(() => { document.getElementById("toasts").replaceChildren(); });
const click = sel => b.run(s => { const e = document.querySelector(s); if (!e) throw new Error('no ' + s); e.click(); }, sel);
const set = (sel, v) => b.run((s, v) => { const e = document.querySelector(s); if (!e) throw new Error('no ' + s); if (e.type === 'checkbox') e.checked = v; else e.value = v; e.dispatchEvent(new Event('input', { bubbles: true })); e.dispatchEvent(new Event('change', { bubbles: true })); }, sel, v);

try {
  await b.go(`http://localhost:${port}/modstudio/`);
  await b.until(() => window.__studio && document.querySelector('#icons svg'));
  await b.run(async () => {
    const { MapGame } = await import('/modstudio/js/game.js'), list = await (await fetch('/__game/list.json')).json();
    const get = async u => { const r = await fetch(u); return r.ok ? new Uint8Array(await r.arrayBuffer()) : null; };
    const g = new MapGame(p => get('/__game/' + p), list.map(x => x[0]), p => get('/__game/head/' + p));
    g.kind = 'folder'; g.known = 'Folder uji (JP asli)';
    await window.__studio.openGame(async () => g, 'test');
  });
  await idle();
  const open = async pl => { await b.run(async pl => { window.__studio.S.char = pl; await window.__studio.openModel(`nativeWii/rom/player/${pl}/${pl}_model.arc`, `model\\game\\${pl}\\${pl}`).catch(async () => { const S = window.__studio.S, { Arc } = await import('/modstudio/js/arc.js'); const a = Arc.parse(await S.game.read(`nativeWii/rom/player/${pl}/${pl}_model.arc`)); await window.__studio.openModel(`nativeWii/rom/player/${pl}/${pl}_model.arc`, a.members.find(m => m.type === 0x58a15856).name); }); }, pl); await idle(); };
  await open('pl000');
  await b.run(() => { const V = window.__studio.S.viewer; V.playing = false; V.setActive(false); });     // 3D drawn by the CPU here: only for the pictures
  ok(true, 'game and character open');
  const tab = async n => { await b.run(n => window.__studio.showTab(n), n); await b.sleep(400); await idle(); };

  if (part === 'fx' || part === 'phone') {
    await tab('fx'); await b.sleep(2500);
    ok(await b.run(() => document.querySelectorAll('.fx-card').length) === 29, 'pl000: 29 effects');
    ok(await b.run(() => { const c = [...document.querySelectorAll('.fx-card canvas')]; return c.filter(x => { const d = x.getContext('2d').getImageData(0, 0, x.width, x.height).data; let hi = 0; for (let i = 0; i < d.length; i += 4) hi = Math.max(hi, d[i], d[i + 1], d[i + 2]); return hi > 90; }).length; }) >= 20, 'most cards show a picture');
    await shot(part + '_1_list');
    ok(await b.run(() => document.documentElement.scrollWidth <= innerWidth + 1), 'no sideways scrolling');
  }
  if (part === 'fx') {
    const name = await b.run(() => window.__studio.S.fx.state.C.list.find(e => e.uses.length && e.recs.length).path);
    await b.run(p => { const F = window.__studio.S.fx.state, e = F.C.list.find(x => x.path === p); document.querySelector(`.fx-card[data-slot="${e.slot}"]`).click(); }, name);
    await set('#fxHue', 120); await b.sleep(500); await shot('fx_2_hue');
    await click('#fxApply'); await b.sleep(300); await idle(); await b.sleep(500);
    let s = await state(), m = await member('pl000', name, EFL);
    ok(m.twin && !m.same && s.edits.join() === 'pl000_def.arc,pl000_id.arc', 'recolour is in _def and _id alike');
    ok(s.notes.some(x => /warna digeser 120°/.test(x)), 'note: ' + s.notes[0]);
    await set('#fxSize', 150); await click('#fxSizeGo'); await b.sleep(300); await idle();
    m = await member('pl000', 'effect\\mef\\pl000', MEF); ok(m.twin && !m.same, 'size is in the call table, both files');
    await b.run(() => { document.querySelector('#fxLayers').open = true; }); await b.sleep(400);
    await set('.fx-layers input[type=color]', '#00ff00'); await b.sleep(300); await idle(); await b.sleep(500); await shot('fx_3_layer');
    await click('#fxOff'); await b.sleep(300); await idle(); await b.sleep(400);
    ok(await b.run(() => window.__studio.S.fx.state.sel && document.querySelector('#fxOff').textContent.includes('Nyalakan')), 'switched off');
    await shot('fx_4_off');
    await click('#fxOff'); await b.sleep(300); await idle();
    await click('#fxBack'); await b.sleep(300); await idle(); await b.sleep(300);
    s = await state(); ok(!s.edits.length, 'given back: nothing changed any more ' + s.edits);
    // another character's effect in its place
    await b.run(() => { document.querySelector('#fxSwap').open = true; }); await b.sleep(600);
    await set('#fxSrcChar', 'pl016'); await b.sleep(2500); await shot('fx_5_swap');
    await click('#fxSwapGo'); await b.sleep(400); await idle(); await b.sleep(400);
    m = await member('pl000', name, EFL); ok(m.twin && !m.same, 'swapped with another character');
    await click('#fxBack'); await b.sleep(300); await idle(); s = await state(); ok(!s.edits.length, 'swap given back, nothing left over ' + s.edits);
    // all of them
    await b.run(() => document.querySelector('.fx-card.on').click());
    await click('[data-mode=tint]'); await set('#fxTint', '#35d06a'); await set('#fxWhite', true); await b.sleep(2500); await shot('fx_6_all');
    await click('#fxApplyAll'); await b.sleep(400); await idle(); await b.sleep(800);
    s = await state(); ok(s.notes.filter(x => /pl000_def/.test(x)).length === 29, 'all 29 effects recoloured');
    await shot('fx_7_after');
    const u = await hist(); ok(u.length >= 6 && /Semua efek/.test(u[u.length - 1]), 'undo list: ' + u[u.length - 1]);
    await b.run(() => window.__studio.hist.undo()); await b.sleep(600); await idle(); s = await state(); ok(!s.edits.length, 'one undo takes it all back');
  }
  if (part === 'anim') {
    await tab('anim'); await b.sleep(900);
    ok(/Siaga/.test(await b.run(() => document.getElementById('animInfo').textContent)), 'opens on the idle motion');
    await shot('anim_1');
    await b.run(() => [...document.querySelectorAll('#animQuick .chip')].find(c => c.textContent === 'Lari').click()); await b.sleep(900);
    ok(/Lari \(#5\)/.test(await b.run(() => document.getElementById('animInfo').textContent)), 'quick button picks the run');
    await set('#animSrcChar', 'pl016'); await b.until(() => /Lari/.test((document.getElementById('animSrcMotion').selectedOptions[0] || {}).textContent) && document.getElementById('animSrcEvents').value === 'carry');
    ok(await b.run(() => document.getElementById('animSrcMotion').selectedOptions[0].textContent.startsWith('Lari (#5)') && document.getElementById('animSrcEvents').value === 'carry'), 'the same motion of the source is proposed');
    await click('#animSwapApply'); await b.sleep(400); await idle(); await b.sleep(700);
    let s = await state(); ok(s.notes.some(x => /Lari \(#5\): diganti Lari \(#5\)/.test(x)), 'note: ' + s.notes.join(' | '));
    await shot('anim_2_run');
    // an attack with its effects
    const slot = await b.run(async () => { const S = window.__studio.S, { Arc } = await import('/modstudio/js/arc.js'), { readLmt } = await import('/modstudio/js/lmtdoc.js'), fx = await import('/modstudio/js/fx.js');
      const a = Arc.parse(await S.game.read('nativeWii/rom/player/pl016/pl016_def.arc')), d = readLmt(a.members.find(m => m.name === 'motion\\pl016\\pl016').data), r = fx.readMef(fx.mefOf(a, 'pl016').data), own = readLmt(S.motions[0].data);
      return d.slots.findIndex((m, i) => i >= 100 && m && own.slots[i] && fx.effectEvents(m).some(e => r[e.rec].coll === 26)); });
    await b.run(i => { const q = document.getElementById('motionSel'); q.value = '0:' + i; q.dispatchEvent(new Event('change')); }, slot); await b.sleep(800);
    await set('#animSrcChar', 'pl016'); await b.sleep(1200); await click('#animSwapApply'); await b.sleep(500); await idle(); await b.sleep(900);
    s = await state(); ok(s.edits.join() === 'pl000_def.arc,pl000_id.arc' && s.notes.some(x => /efek baru/.test(x)), `#${slot} brings its effects: ` + s.notes.filter(x => /def/.test(x)).join(' | ').slice(0, 300));
    ok(await b.run(() => document.querySelectorAll('#animFx .fx-ev').length) > 0, 'its effects are listed');
    await b.run(() => document.getElementById('animFxSec').scrollIntoView({ block: 'start' })); await b.sleep(500); await shot('anim_3_attack');
    const n0 = await b.run(() => document.querySelectorAll('#animFx .fx-ev').length);
    await b.run(() => { document.querySelector('#animFxSec > details').open = true; window.__studio.S.viewer.playing = false; window.__studio.S.viewer.poseAt(9); document.getElementById('frameSlider').value = 9; });
    await set('#animFxChar', 'pl008'); await b.sleep(900); await click('#animFxAdd'); await b.sleep(500); await idle(); await b.sleep(700);
    ok(await b.run(() => document.querySelectorAll('#animFx .fx-ev').length) === n0 + 1, 'an effect added'); await shot('anim_4_add');
    ok(await b.run(async () => { const S = window.__studio.S, fx = await import('/modstudio/js/fx.js'), { Arc } = await import('/modstudio/js/arc.js'), p = 'nativeWii/rom/player/pl000/pl000_def.arc'; const sh = new Set(Arc.parse(await S.game.read('nativeWii/rom/battle.arc')).members.map(m => m.name));
      const c = fx.checkFx('pl000', S.edits.get(p), sh, { orig: Arc.parse(await S.game.read(p)) }); if (c.length) console.warn(c.join('; ')); return !c.length; }), 'nothing missing in the files');
    await b.run(() => document.querySelector('#animEdited button').click()); await b.sleep(400); await idle(); await b.sleep(400);
    s = await state(); ok(s.edits.join() === 'pl000_def.arc' && !s.notes.some(x => /efek/.test(x)), 'motion given back, its effects gone: ' + s.notes.join(' | '));
    await set('#animPack', 'run'); await set('#animPackChar', 'pl005'); await click('#animPackGo'); await b.sleep(400); await idle(); await b.sleep(600);
    s = await state(); ok(/Lari \(#5\).*Lari cepat \(#6\).*Berhenti lari \(#7\)/.test(s.notes.join()), 'pack: ' + s.notes.join(' | ').slice(0, 300));
    const u = await hist(); ok(/Lari \(3 gerak\) dari/.test(u[u.length - 1]), 'one undo step: ' + u[u.length - 1]);
    await b.run(() => document.getElementById('tab-anim').scrollTo ? document.getElementById('animPackTitle').scrollIntoView({ block: 'start' }) : 0); await b.sleep(300); await shot('anim_5_pack');
    while ((await hist()).length) { await b.run(() => window.__studio.hist.undo()); await b.sleep(250); await idle(); }
    s = await state(); ok(!s.edits.length, 'everything undone');
  }
  if (part === 'mod') {
    // a mod of effects through the wizard: the check, the package, opened again
    await tab('fx'); await b.sleep(900); await click('[data-mode=tint]'); await set('#fxTint', '#35d06a'); await click('#fxApplyAll'); await b.sleep(400); await idle();
    await tab('anim'); await b.sleep(900); await set('#animPack', 'run'); await set('#animPackChar', 'pl005'); await click('#animPackGo'); await b.sleep(400); await idle(); await b.sleep(500);
    const before = await state();
    await b.run(async () => { const { go } = await import('/modstudio/js/shell.js'); await go('mod'); }); await b.sleep(500);
    await b.run(() => { const f = document.getElementById('metaForm').elements, v = { id: 'uji-efek', name: 'Uji Efek', version: '1.0', author: 'uji' }; for (const [k, x] of Object.entries(v)) { f[k].value = x; f[k].dispatchEvent(new Event('input', { bubbles: true })); f[k].dispatchEvent(new Event('change', { bubbles: true })); } });
    await click('.step[data-step=changes]'); await b.sleep(400); await shot('mod_1_changes');
    await click('.step[data-step=check]'); await click('#checkBtn'); await b.sleep(800); await b.until(() => document.getElementById('busy').hidden, 60000); await b.sleep(300);
    await b.run(() => document.querySelectorAll('#checkReport details').forEach(d => { d.open = true; }));
    const rep = await b.run(() => document.getElementById('checkReport').textContent.replace(/\s+/g, ' ')); await shot('mod_2_check');
    ok(/^ ?Aman/.test(rep) && /enemy\/m001\.arc/.test(rep), 'the check: ' + rep.slice(0, 260));
    await b.run(async () => { const S = window.__studio.S, { buildPackage } = await import('/modstudio/js/sb3umod.js'); const r = await buildPackage({ meta: { id: 'uji-efek', name: 'Uji Efek', version: '1.0', author: 'uji', bases: { any: true, tested: ['jp'] } }, edits: S.edits, game: S.game }); window.__pkg = new File([r.bytes], 'uji.sb3umod'); while (window.__studio.hist.state.undo.length) await window.__studio.hist.undo(); });
    ok(!(await state()).edits.length, 'undone before opening the package');
    await b.run(() => document.getElementById('openPkg').onchange({ target: { files: [window.__pkg], value: '' } })); await b.sleep(400); await idle();
    const after = await state(); ok(before.edits.every(e => after.edits.includes(e)), 'package opened again: ' + after.edits.join());
    await b.run(async () => { const { go } = await import('/modstudio/js/shell.js'); await go('chars'); }).catch(() => {}); await tab('fx'); await b.sleep(900);
    ok(/29 diubah/.test(await b.run(() => document.getElementById('fxCount').textContent)), 'the Efek panel knows them: ' + await b.run(() => document.getElementById('fxCount').textContent));
    await click('.fx-card[data-slot="13"]'); await b.sleep(500);
    const one = await b.run(() => [document.getElementById('fxDetail').textContent, !!document.getElementById('fxSize')]); await shot('mod_3_size'); ok(/Jejak senjata tetap sepanjang/.test(one[0]) && one[1], 'the size field says what it leaves alone');
  }
  if (part === 'phone') {
    await b.run(() => document.querySelector('.fx-card').click()); await b.sleep(900); await shot('phone_2_one');
    await tab('anim'); await b.sleep(900); await shot('phone_3_anim');
    await b.run(() => { const q = document.getElementById('motionSel'), o = [...q.options].find(x => /#110\)|#110/.test(x.textContent)); q.value = o.value; q.dispatchEvent(new Event('change')); }); await b.sleep(1500);
    await b.run(() => document.getElementById('animFxSec').scrollIntoView({ block: 'start' })); await b.sleep(400); await shot('phone_4_animfx');
    ok(await b.run(() => document.documentElement.scrollWidth <= innerWidth + 1), 'motion panel: no sideways scrolling');
  }
} catch (e) { ok(false, e.message); await shot(part + '_error'); }
ok(!b.errors.length, 'no page errors ' + b.errors.slice(0, 4).join(' || '));
b.close();
console.log(fails ? `${fails} FAILED` : 'all OK');
process.exit(fails ? 1 : 0);
