// The tools of the Model 3D panel (Ringankan, Edit bentuk, Kuas bobot) in a headless browser (cdp.mjs):
//   node tools/modstudio/serve.mjs 8790 <JP files root>  (another terminal)
//   node tools/modstudio/shape_ui_test.mjs <shots dir> <port> <light | heavy | sculpt | weights> <width, 1440 or 390> [mod.sb3umod for heavy]
// heavy opens the given mod with "Buka paket", follows its "Modelnya berat" to the tool and exports the lighter mod.
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { openBrowser } from './cdp.mjs';

const [out, port = '8790', part = 'light', width = '1440', mod = ''] = process.argv.slice(2), W = +width, phone = W < 820;
mkdirSync(out, { recursive: true });
const b = await openBrowser({ width: W, height: phone ? 844 : 900, seconds: 110 });
let fails = 0;
const t0 = Date.now(), ok = (c, what) => { console.log((c ? 'ok   ' : 'FAIL ') + what + ` [${((Date.now() - t0) / 1000).toFixed(0)}s]`); if (!c) fails++; };
const idle = async () => { await b.sleep(120); await b.until(() => document.getElementById('busy').hidden, 60000); };
const draw = () => b.run(async () => { const V = window.__studio.S.viewer; V.setActive(true); await new Promise(r => setTimeout(r, 500)); V.setActive(false); });
const shot = async n => { await b.run(() => { document.getElementById('toasts').replaceChildren(); }); await draw(); await b.shot(path.join(out, `${part}_${W}_${n}.png`)); };
const click = sel => b.run(s => { const e = document.querySelector(s); if (!e) throw new Error('no ' + s); e.click(); }, sel);
const set = (sel, v) => b.run((s, v) => { const e = document.querySelector(s); if (!e) throw new Error('no ' + s); if (e.type === 'checkbox') e.checked = v; else e.value = v; e.dispatchEvent(new Event('input', { bubbles: true })); e.dispatchEvent(new Event('change', { bubbles: true })); }, sel, v);
const text = sel => b.run(s => document.querySelector(s).textContent.replace(/\s+/g, ' ').trim(), sel);
const hist = () => b.run(() => window.__studio.hist.state.undo.map(e => e.label));
const undo = async () => { await b.run(() => window.__studio.hist.undo()); await idle(); };
const tris = () => b.run(() => window.__studio.S.view.model.objects.reduce((n, o) => n + o.tris, 0));
const camera = () => b.run(() => window.__studio.S.viewer.camera.position.toArray().map(x => +x.toFixed(2)).join());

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
  const open = async pl => {
    await b.run(async pl => { window.__studio.S.char = pl; await window.__studio.openModel(`nativeWii/rom/player/${pl}/${pl}_model.arc`, `model\\game\\${pl}\\${pl}`); }, pl);
    await b.run(() => { const V = window.__studio.S.viewer; V.playing = false; V.setActive(false); }); await idle();
  };
  const tab = async () => { await b.run(() => window.__studio.showTab('m3d')); await b.sleep(200); };

  if (part === 'light') {
    await open('pl000'); await tab(); await shot('0_panel');
    ok(await b.run(() => document.documentElement.scrollWidth <= innerWidth + 1), 'no sideways scrolling');
    const t = await tris(), cam = await camera();
    await click('[data-tool=light]'); await b.until(() => !document.querySelector('[data-pane=light]').hidden); await idle(); await b.sleep(500);
    ok(/tidak termasuk berat/.test(await text('#lightState')) && await b.run(() => document.getElementById('lightFit').hidden), 'the game\'s own model is not heavy: ' + await text('#lightNumbers'));
    ok(await b.run(() => getComputedStyle(document.getElementById('m3dBudget')).display === 'none'), 'the tool has the panel to itself');
    await set('#lightKeep', 40); await b.sleep(900); await shot('1_40'); await set('#lightLines', true); await shot('2_lines');
    const shown = await b.run(() => window.__studio.S.viewer.meshes.reduce((n, m) => n + m.geometry.index.count / 3, 0));
    ok(shown < 0.45 * t && shown > 0.3 * t, `the 3D view shows ${shown} of ${t} triangles`);
    await set('#lightLines', false);
    // one part, by a tap on the model
    const box = await b.run(() => { const r = document.getElementById('canvas').getBoundingClientRect(); return [r.left + r.width / 2, r.top + r.height * 0.45]; });
    await b.mouse('Pressed', ...box); await b.mouse('Released', ...box); await b.sleep(500);
    const picked = await b.run(() => document.getElementById('lightPart').value); ok(picked !== '*', 'a tap picks the part ' + picked);
    ok(await b.run(n => { const L = window.__studio.S.m3d.tools.L; return [...L.plan].every(([k, i]) => L.li.meshes[k].name === n || i === L.li.meshes[k].index); }, picked), 'only that part gets lighter');
    await set('#lightPart', '*'); await b.sleep(400);
    await click('#lightApply'); await b.sleep(300); await idle(); await b.sleep(300);
    ok(Math.abs(await tris() - shown) < 2 && (await hist()).length === 1, `in the mod: ${await tris()} triangles, one undo step "${(await hist())[0]}"`);
    ok(await camera() === cam, 'the camera stayed');
    ok(await b.run(() => document.querySelector('[data-pane=light]').hidden && !document.getElementById('tab-m3d').classList.contains('tooling')), 'the tool is closed');
    await undo(); ok(await tris() === t && !(await b.run(() => window.__studio.S.edits.size)), 'undo gives every triangle back');
    ok(await camera() === cam, 'the camera stayed after undo');
    // cancel leaves nothing
    await click('[data-tool=light]'); await b.sleep(300); await idle(); await set('#lightKeep', 20); await b.sleep(400); await click('[data-pane=light] [data-close]'); await b.sleep(300);
    ok(await b.run(() => window.__studio.S.viewer.meshes.reduce((n, m) => n + m.geometry.index.count / 3, 0)) === t && !(await hist()).length, 'closing without Terapkan changes nothing');
  }

  const openPkg = async b64 => { await b.run(async s => { const u = Uint8Array.from(atob(s), c => c.charCodeAt(0)), d = new DataTransfer(), i = document.getElementById('openPkg'); d.items.add(new File([u], 'x.sb3umod')); i.files = d.files; i.dispatchEvent(new Event('change')); }, b64); await b.sleep(300); await idle(); };
  // the file the page would download is kept in the page
  await b.run(() => { window.__saved = null; const o = URL.createObjectURL.bind(URL); URL.createObjectURL = x => { if (x instanceof Blob) window.__saved = x; return o(x); }; HTMLAnchorElement.prototype.click = function () { if (!this.download) HTMLElement.prototype.click.call(this); }; });
  const saved = async file => { const b64 = await b.run(async () => { const u = new Uint8Array(await window.__saved.arrayBuffer()); let s = ''; for (let i = 0; i < u.length; i += 32768) s += String.fromCharCode(...u.subarray(i, i + 32768)); return btoa(s); }); writeFileSync(path.join(out, file), Buffer.from(b64, 'base64')); console.log('saved', path.join(out, file)); return b64; };
  const exportMod = async () => { await b.run(() => window.__studio.go('mod')); await click('.step[data-step=export]'); await b.sleep(200); await click('#exportBtn'); await b.sleep(400); await idle(); await b.sleep(300); };
  const setMeta = v => b.run(v => { const f = document.getElementById('metaForm'); for (const [k, x] of Object.entries(v)) { f.elements[k].value = x; f.elements[k].dispatchEvent(new Event('input', { bubbles: true })); } }, v);
  /** a mod made here: exported, checked by the studio, given back, opened again: the model is the same */
  const roundTrip = async name => {
    const now = () => b.run(() => { const S = window.__studio.S; let h = 0; for (const x of S.edits.get(S.view.path).get(S.view.rmd, 0x58A15856).data) h = Math.imul(h ^ x, 16777619); return h; });
    const was = await now(); await setMeta({ id: name, name, version: '1.0', author: 'uji' }); await exportMod();
    const b64 = await saved(name + '.sb3umod'), said = await text('#modLog'); ok(/Aman/.test(said), 'exported: ' + said.slice(-90));
    while ((await hist()).length) await undo();
    ok(!(await b.run(() => window.__studio.S.edits.size)), 'everything undone'); await openPkg(b64);
    ok(await now() === was, 'opened again with Buka paket: the same model');
  };

  if (part === 'heavy') {
    const bytes = readFileSync(mod).toString('base64'), name = path.basename(mod, '.sb3umod');
    await openPkg(bytes); await exportMod();
    const said = await text('#exportNote'); ok(/Modelnya berat/.test(said), said.slice(0, 260));
    await b.run(() => document.getElementById('exportNote').scrollIntoView({ block: 'center' })); await b.shot(path.join(out, `${name}_${W}_0_warning.png`));
    let left = await b.run(() => document.querySelectorAll('[data-lighten]').length);
    for (let i = 0; left && i < 3; i++) {
      const model = await b.run(() => { const e = document.querySelector('[data-lighten]'); const m = e.dataset.model.split('\\').pop(); e.click(); return m; });
      await b.sleep(500); await b.until(() => !document.querySelector('[data-pane=light]').hidden, 60000); await idle();
      await b.run(() => { const V = window.__studio.S.viewer; V.playing = false; }); await b.sleep(500);
      const was = await text('#lightNumbers'); ok(/Masih berat/.test(await text('#lightState')) || /^Tanda/.test(await text('#lightState')), `${model}: ${was} ${await text('#lightState')}`);
      await draw(); await b.shot(path.join(out, `${name}_${W}_${i + 1}_${model}_before.png`));
      await click('#lightFit'); await b.sleep(300); await idle(); await b.sleep(700);
      ok(/^Tanda/.test(await text('#lightState')), `${model}: ${await text('#lightKeepOut')} ${await text('#lightNumbers')} ${await text('#lightState')}`);
      await draw(); await b.shot(path.join(out, `${name}_${W}_${i + 1}_${model}_after.png`));
      await click('#lightApply'); await b.sleep(300); await idle(); await b.sleep(300);
      await b.run(() => window.__studio.go('mod')); await b.run(() => { const V = document.getElementById('metaForm').elements.version; V.value = V.value + '1'; V.dispatchEvent(new Event('input', { bubbles: true })); });
      await click('#exportBtn'); await b.sleep(400); await idle(); await b.sleep(300);
      left = await b.run(() => document.querySelectorAll('[data-lighten]').length);
    }
    ok(!left, 'exported again: no heavy model left');
    const b64 = await saved(`${name}_ringan.sb3umod`);
    await openPkg(b64); ok(await b.run(() => window.__studio.S.edits.size > 0), 'the lighter mod opens again with Buka paket');
  }
  /** where a point (parts of the view) is on the screen, and a stroke there with a finger or the mouse */
  const at = (x, y) => b.run((x, y) => { const r = document.getElementById('canvas').getBoundingClientRect(); return [r.left + r.width * x, r.top + r.height * y]; }, x, y);
  const down = async p => (phone ? b.touch('Start', [p]) : b.mouse('Pressed', ...p)), move = async p => (phone ? b.touch('Move', [p]) : b.mouse('Moved', ...p)), up = async p => (phone ? b.touch('End') : b.mouse('Released', ...p));
  const stroke = async (from, to, hold = 0) => { await down(from); await b.sleep(80); for (let i = 1; i <= 6; i++) { await move([from[0] + (to[0] - from[0]) * i / 6, from[1] + (to[1] - from[1]) * i / 6]); await b.sleep(70); } await b.sleep(hold); await up(to); await b.sleep(400); };

  if (part === 'sculpt') {
    await open('pl000'); await tab();
    const V = f => b.run(f), t = await tris(), motion = await b.run(() => window.__studio.S.viewer.motion && window.__studio.S.viewer.frame);
    await b.run(() => { const V = window.__studio.S.viewer; V.setActive(true); V.playing = false; });
    await click('[data-tool=sculpt]'); await b.until(() => !document.querySelector('[data-pane=sculpt]').hidden); await idle(); await b.sleep(400);
    ok(motion !== null && await V(() => !window.__studio.S.viewer.motion && !document.getElementById('motionSel').offsetParent), 'the model is at rest while it is edited');
    ok(await V(() => document.getElementById('sculptCut').offsetParent === null && document.getElementById('sculptPowerRow').offsetParent !== null), 'only the controls of the brush are shown');
    ok(await b.run(() => document.documentElement.scrollWidth <= innerWidth + 1), 'no sideways scrolling');
    const pos = () => b.run(() => { const s = window.__studio.S.m3d.tools.E.s.S; let d = 0, n = 0, l = 0, r = 0; for (let i = 0; i < s.n; i++) { const x = Math.hypot(s.P[3 * i] - s.P0[3 * i], s.P[3 * i + 1] - s.P0[3 * i + 1], s.P[3 * i + 2] - s.P0[3 * i + 2]); if (x > 1e-4) { n++; if (s.P0[3 * i] < -1) l++; if (s.P0[3 * i] > 1) r++; } d = Math.max(d, x); } return { n, d: +d.toFixed(2), l, r }; });
    const c = await at(0.5, 0.42), cam = await camera();
    // Tarik, with the mirror
    await set('#sculptSize', 45); await set('#sculptMirror', true);
    const arm = await at(0.72, 0.25);
    await stroke(arm, [arm[0] + (phone ? 30 : 60), arm[1] - 20]);
    let q = await pos(); ok(q.n > 5 && q.d > 2 && Math.abs(q.l - q.r) <= 0.15 * q.n, `Tarik moved ${q.n} points up to ${q.d} cm, left ${q.l} and right ${q.r}`);
    ok(await camera() === cam, 'the camera stood still during the stroke'); let u = await hist(); ok(u.length === 1 && /Tarik/.test(u[0]), 'one stroke, one undo step: ' + u);
    await shot('1_pull'); await b.run(() => window.__studio.S.viewer.setActive(true));
    // Kembungkan held, Kempiskan, Haluskan
    await click('[data-brush=puff]'); await set('#sculptMirror', false); await stroke(c, [c[0] + 4, c[1] + 4], 500); await shot('2_puff'); await b.run(() => window.__studio.S.viewer.setActive(true));
    await click('[data-brush=sink]'); await stroke([c[0], c[1] + 30], [c[0] + 10, c[1] + 40], 200);
    await click('[data-brush=smooth]'); await stroke([c[0] - 6, c[1] - 6], [c[0] + 12, c[1] + 12], 300);
    u = await hist(); ok(u.length === 4, 'four strokes, four steps: ' + u.join(' | '));
    q = await pos(); await undo(); await b.sleep(300); ok((await hist()).length === 3 && await V(() => !document.querySelector('[data-pane=sculpt]').hidden && !!window.__studio.S.m3d.tools.E.s && !window.__studio.S.viewer.motion), 'undo of one stroke: the tool stays open, still at rest');
    ok(await camera() === cam, 'the camera stayed');
    // beside the model the same finger turns the camera
    const side = await at(0.04, 0.1); await stroke(side, [side[0] + 60, side[1] + 10]); ok(await camera() !== cam && (await hist()).length === 3, 'a drag beside the model turns the camera and edits nothing');
    if (phone) {
      const cam2 = await camera(), n = (await hist()).length, p = await at(0.5, 0.45);
      await b.touch('Start', [p]); await b.sleep(120); await b.touch('Start', [p, [p[0] + 60, p[1]]]); await b.sleep(80);
      for (let i = 1; i < 6; i++) { await b.touch('Move', [[p[0] - 6 * i, p[1] + 5 * i], [p[0] + 60 + 6 * i, p[1] + 5 * i]]); await b.sleep(60); }
      await b.touch('End'); await b.sleep(500);
      ok(await camera() !== cam2 && (await hist()).length === n, 'two fingers on the model move the camera, the started stroke is taken back');
    }
    await click('#fitBtn'); await b.sleep(300);
    // Hapus
    await click('[data-brush=cut]'); await b.sleep(150); await set('#sculptSize', 25); await stroke(c, [c[0] + 25, c[1] + 25]);
    const label = await text('#cutGo'); ok(/Hapus \d+ segitiga/.test(label), 'chosen: ' + label); await shot('3_cut'); await b.run(() => window.__studio.S.viewer.setActive(true));
    await click('#cutGo'); await b.sleep(500); await idle(); u = await hist(); ok(/Hapus \d+ segitiga/.test(u[u.length - 1]), 'step: ' + u[u.length - 1]); await shot('4_hole');
    await click('[data-pane=sculpt] [data-close]'); await b.sleep(400); await idle();
    ok(await tris() === t - +label.replace(/\D/g, ''), `the model has ${await tris()} of ${t} triangles`);
    ok(await V(() => { const V = window.__studio.S.viewer; return !!V.motion && !document.getElementById('motionSel').disabled && !!document.getElementById('motionSel').offsetParent && V.attachments.every(A => A.meshes.every(m => m.visible)); }), 'closed: motion and weapons are back');
    await shot('5_moving');
    await roundTrip('uji-bentuk');
  }
  if (part === 'weights') {
    await open('pl000'); await tab();
    await b.run(() => { const V = window.__studio.S.viewer; V.setActive(true); V.playing = true; });
    await click('[data-tool=weights]'); await b.until(() => !document.querySelector('[data-pane=weights]').hidden); await idle(); await b.sleep(500);
    ok(await b.run(() => { const V = window.__studio.S.viewer; return !!V.motion && V.playing && !!document.getElementById('motionSel').offsetParent; }), 'the motion goes on');
    ok(/^Lengan atas kanan/.test(await b.run(() => document.getElementById('wgBone').selectedOptions[0].textContent)), 'a bone is chosen: ' + await b.run(() => document.getElementById('wgBone').selectedOptions[0].textContent));
    ok(await b.run(() => document.documentElement.scrollWidth <= innerWidth + 1), 'no sideways scrolling');
    // stand still, to know where things are
    await b.run(() => { const V = window.__studio.S.viewer; V.playing = false; V.poseAt(0); }); await b.sleep(200);
    const boneAt = i => b.run(i => { const S = window.__studio.S, V = S.viewer, w = V.world[S.view.model.bones.findIndex(b => b.name === i)], p = V.marker.position.clone().set(w[12], w[13], w[14]).project(V.camera), r = V.canvas.getBoundingClientRect(); return [r.left + (p.x + 1) / 2 * r.width, r.top + (1 - p.y) / 2 * r.height]; }, i);
    const held = name => b.run(name => { const K = window.__studio.S.m3d.tools.K, i = K.p.bones.find(b => b.name === name).i; let s = 0, most = 0; for (let q = 0; q < K.p.S.n; q++) { let c = 0; for (let j = 0; j < K.p.nb; j++) c += K.p.W[q * K.p.nb + j] > 1e-4; s += K.p.W[q * K.p.nb + i]; most = Math.max(most, c); } return +s.toFixed(1); }, name);
    await shot('1_heat'); await b.run(() => window.__studio.S.viewer.setActive(true));
    // Pilih tulang: the knee of the front leg
    await click('[data-wbrush=pick]'); const knee = await boneAt('body_j014'); await stroke([knee[0], knee[1] + (phone ? 25 : 60)], [knee[0], knee[1] + (phone ? 25 : 60)]);
    const chosen = await b.run(() => window.__studio.S.m3d.tools.K.name), info = await text('#wgInfo'); ok(/^Titik ini: .*%/.test(info), `tapped: ${chosen}; ${info}`);
    // Tambah on the chest for the upper arm: the painted cloth follows the arm
    await b.run(() => { const e = document.getElementById('wgBone'), o = [...e.options].find(x => /body_j006/.test(x.textContent)); e.value = o.value; e.dispatchEvent(new Event('change')); });
    await click('[data-wbrush=add]'); await set('#wgSize', phone ? 50 : 40);
    const cam = await camera(), w0 = await held('body_j006'), chest = await boneAt('body_j002');
    await stroke([chest[0], chest[1] + 10], [chest[0] + 8, chest[1] + (phone ? 20 : 40)], 300);
    const w1 = await held('body_j006'); ok(w1 > w0 + 3, `Tambah: the upper arm holds ${w0} -> ${w1} points`);
    ok(await camera() === cam, 'the camera stood still'); await shot('2_add'); await b.run(() => window.__studio.S.viewer.setActive(true));
    await click('[data-wbrush=take]'); await stroke([chest[0], chest[1] + 10], [chest[0] + 8, chest[1] + (phone ? 20 : 40)], 200); const w2 = await held('body_j006'); ok(w2 < w1, `Kurangi: ${w1} -> ${w2}`);
    await click('[data-wbrush=smooth]'); await stroke([chest[0], chest[1] + 10], [chest[0] + 8, chest[1] + (phone ? 20 : 40)], 300);
    let u = await hist(); ok(u.length === 3 && /Bobot tambah body_j006/.test(u[0]) && /Bobot haluskan/.test(u[2]), 'three strokes, three steps: ' + u.join(' | '));
    await set('#wgMirror', true); await click('[data-wbrush=add]'); const l0 = await held('body_j010'), r0 = await held('body_j006'); await b.run(() => { const V = window.__studio.S.viewer; V.setMotion(null); }); await b.sleep(200);
    const sh = await boneAt('body_j006'); await stroke([sh[0] + (phone ? 6 : 14), sh[1]], [sh[0] + (phone ? 10 : 24), sh[1] + 5], 300);
    const l1 = await held('body_j010'), r1 = await held('body_j006'); ok(r1 > r0 && Math.abs((l1 - l0) - (r1 - r0)) < 0.12 * (r1 - r0) + 0.5, `Cermin: right ${r0} -> ${r1}, left ${l0} -> ${l1}`);
    await shot('3_mirror'); await b.run(() => window.__studio.S.viewer.setActive(true));
    ok(await b.run(() => { const p = window.__studio.S.m3d.tools.K.p; for (let q = 0; q < p.S.n; q++) { let s = 0; for (let j = 0; j < p.nb; j++) s += p.W[q * p.nb + j]; if (Math.abs(s - 1) > 2e-3) return false; } return true; }), 'every point adds up to 100%');
    await undo(); await b.sleep(300); ok((await hist()).length === 3 && await b.run(() => !document.querySelector('[data-pane=weights]').hidden && window.__studio.S.m3d.tools.K.name === 'body_j006'), 'undo: the tool stays open on the same bone');
    ok(Math.abs(await held('body_j010') - l0) < 3, 'undo gives the weights back');
    await set('#wgHeat', false); ok(await b.run(() => window.__studio.S.viewer.meshes.every(m => !m.userData.look)), 'the colours can be switched off'); await set('#wgHeat', true);
    await click('[data-pane=weights] [data-close]'); await b.sleep(400); await idle();
    ok(await b.run(() => { const V = window.__studio.S.viewer; return V.meshes.every(m => !m.userData.look) && V.attachments.every(A => A.meshes.every(m => m.visible)) && !(V.marker && V.marker.visible); }), 'closed: textures and weapons are back');
    await b.run(() => { const s = document.getElementById('motionSel'); s.dispatchEvent(new Event('change')); window.__studio.S.viewer.playing = false; window.__studio.S.viewer.poseAt(0); }); await shot('4_after');
    ok(await b.run(() => !window.__studio.S.viewer.marker.visible), 'another motion does not bring the bone mark back');
    // a stiff model says so
    await b.run(async () => { await window.__studio.openModel('nativeWii/rom/player/pl000/pl000_wep00.arc', 'model\\game\\pl000\\wp000_00'); }); await idle(); await tab(); await click('[data-tool=weights]'); await b.sleep(400); await idle();
    ok(/kaku/.test(await b.run(() => document.getElementById('toasts').textContent)) && await b.run(() => document.querySelector('[data-pane=weights]').hidden), 'a weapon on one bone: ' + await b.run(() => document.getElementById('toasts').textContent.trim()));
    await open('pl000'); await tab(); b.errors.length = 0;
    await roundTrip('uji-bobot');
  }
  ok(!b.errors.length, 'no errors in the console ' + b.errors.slice(0, 3).join(' | ').slice(0, 400));
} catch (e) { fails++; console.log('FAIL ' + (e.stack || e)); await b.shot(path.join(out, `${part}_${W}_fail.png`)).catch(() => {}); } finally { b.close(); }
console.log(fails ? `${fails} failed` : 'all passed');
process.exit(fails ? 1 : 0);
