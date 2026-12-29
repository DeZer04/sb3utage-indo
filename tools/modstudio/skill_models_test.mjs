// "Model jurus" in the character's list (js/skillmodels.js) in a headless browser (cdp.mjs), and that a change to one of
// these models reaches every copy of it: on export, in "Tes di game", in an opened package, and in a file that the mod
// changes for another reason too.
//   node tools/modstudio/serve.mjs 8791 <JP files root>          (another terminal)
//   node tools/modstudio/skill_models_test.mjs <out dir> [port]  writes pictures and matsu-uji.sb3umod there
import { mkdirSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { openBrowser } from './cdp.mjs';
import { encodePng } from '../../docs/modstudio/js/gltf.js';

const [out, port = '8791'] = process.argv.slice(2);
mkdirSync(out, { recursive: true });
const WANT = { pl003: 1, pl006: 2, pl009: 2, pl014: 1, pl017: 4, pl024: 7, pl025: 1, pl026: 1, pl029: 1 }, OWN_MOTION = ['wp024_07', 'wp024_09', 'wp024_10', 'wp024_11', 'wp024_12', 'wp024_13', 'wp024_14', 'wp003_07', 'wp006_13', 'wp009_07', 'wp014_09', 'wp017_20'];
const HAWK = 'model\\game\\pl024\\wp024_09', BOAR = 'model\\game\\pl024\\wp024_10', P = 'nativeWii/rom/player/pl024/pl024', RMD = 0x58a15856, TEX = 0x241f5deb;

/** a ball for the boar's place (metres, Y up), with a picture of its own */
function ball() {
  const pos = [], nrm = [], uv = [], ix = [], n = 16, m = 10;
  for (let i = 0; i <= m; i++) for (let k = 0; k <= n; k++) { const a = Math.PI * i / m, b = 2 * Math.PI * k / n, v = [Math.sin(a) * Math.cos(b), Math.cos(a), Math.sin(a) * Math.sin(b)]; pos.push(v[0] * 0.4, v[1] * 0.4 + 0.5, v[2] * 0.7); nrm.push(...v); uv.push(k / n, i / m); }
  for (let i = 0; i < m; i++) for (let k = 0; k < n; k++) { const a = i * (n + 1) + k, b = a + n + 1; ix.push(a, a + 1, b, a + 1, b + 1, b); }
  const rgba = new Uint8Array(64 * 64 * 4); for (let y = 0; y < 64; y++) for (let x = 0; x < 64; x++) rgba.set((x >> 3) + (y >> 3) & 1 ? [230, 60, 40, 255] : [250, 220, 90, 255], (y * 64 + x) * 4);
  const parts = [new Float32Array(pos), new Float32Array(nrm), new Float32Array(uv), new Uint16Array(ix), encodePng(rgba, 64, 64)], views = [], bufs = []; let at = 0;
  for (const p of parts) { const b = Buffer.from(p.buffer, p.byteOffset, p.byteLength), pad = (4 - b.length % 4) % 4; views.push({ buffer: 0, byteOffset: at, byteLength: b.length }); bufs.push(b, Buffer.alloc(pad)); at += b.length + pad; }
  const c = pos.length / 3, js = { asset: { version: '2.0' }, scene: 0, scenes: [{ nodes: [0] }], nodes: [{ mesh: 0, name: 'bola' }], buffers: [{ byteLength: at }], bufferViews: views,
    accessors: [{ bufferView: 0, componentType: 5126, count: c, type: 'VEC3', min: [-0.4, 0.1, -0.7], max: [0.4, 0.9, 0.7] }, { bufferView: 1, componentType: 5126, count: c, type: 'VEC3' }, { bufferView: 2, componentType: 5126, count: c, type: 'VEC2' }, { bufferView: 3, componentType: 5123, count: ix.length, type: 'SCALAR' }],
    images: [{ bufferView: 4, mimeType: 'image/png', name: 'bola' }], textures: [{ source: 0 }], materials: [{ name: 'bola', pbrMetallicRoughness: { baseColorTexture: { index: 0 } } }], meshes: [{ name: 'bola', primitives: [{ attributes: { POSITION: 0, NORMAL: 1, TEXCOORD_0: 2 }, indices: 3, material: 0 }] }] };
  let j = Buffer.from(JSON.stringify(js)); j = Buffer.concat([j, Buffer.alloc((4 - j.length % 4) % 4, 32)]); const bin = Buffer.concat(bufs), h = Buffer.alloc(20), g = Buffer.alloc(8);
  h.writeUInt32LE(0x46546C67, 0); h.writeUInt32LE(2, 4); h.writeUInt32LE(28 + j.length + bin.length, 8); h.writeUInt32LE(j.length, 12); h.writeUInt32LE(0x4E4F534A, 16); g.writeUInt32LE(bin.length, 0); g.writeUInt32LE(0x004E4942, 4);
  return Buffer.concat([h, j, g, bin]);
}
writeFileSync(path.join(out, 'bola.glb'), ball());

const b = await openBrowser({ width: 1440, height: 1000, seconds: 420 });
let fails = 0;
const t0 = Date.now(), ok = (c, what) => { console.log((c ? 'ok   ' : 'FAIL ') + what + ` [${((Date.now() - t0) / 1000).toFixed(0)}s]`); if (!c) fails++; };
const idle = async () => { await b.sleep(150); await b.until(() => document.getElementById('busy').hidden, 90000); };
const click = sel => b.run(s => { const e = document.querySelector(s); if (!e) throw new Error('no ' + s); e.click(); }, sel);
const set = (sel, v) => b.run((s, v) => { const e = document.querySelector(s); if (!e) throw new Error('no ' + s); e.value = v; e.dispatchEvent(new Event('input', { bubbles: true })); e.dispatchEvent(new Event('change', { bubbles: true })); }, sel, v);
const still = () => b.run(async () => { const V = window.__studio.S.viewer; V.playing = false; V.setActive(true); await new Promise(r => setTimeout(r, 500)); V.setActive(false); });
const shot = async n => { await b.run(() => document.getElementById('toasts').replaceChildren()); await still(); await b.shot(path.join(out, n + '.png')); };
const open = async (p, rmd) => { await b.run(async (p, rmd) => { window.__studio.S.char = /pl\d{3}/.exec(p)[0]; await window.__studio.openModel(p, rmd); }, p, rmd); await idle(); };
/** what a package does to the game: {path: {member: first letters of the result's SHA-1}} for one model and its picture */
const result = (which, names) => b.run(async (which, names) => {
  const { readPackage, applyPackages } = await import('/modstudio/js/sb3umod.js'), { Arc } = await import('/modstudio/js/arc.js'), { sha1Hex } = await import('/modstudio/js/bin.js');
  const S = window.__studio.S, src = which === 'live' ? window.__live : new Uint8Array(await window.__saved.arrayBuffer()), res = await applyPackages(S.game, [await readPackage(src)]), o = {};
  if (res.refused.length) throw new Error(res.refused[0][1]);
  for (const p of S.game.sizes.keys()) {
    if (!/\/pl024\/pl024[^/]*\.arc$|\/pl025\/pl025[^/]*\.arc$|enemy\/m015\.arc$/.test(p)) continue;
    const orig = Arc.parse(await S.game.read(p)), now = res.files.has(p) ? Arc.parse(res.files.get(p)) : orig;
    for (const m of now.members) if (names.some(n => m.name === n || m.name.startsWith(n + '_') && m.type === 0x241f5deb)) { const w = orig.get(m.name, m.type), h = (await sha1Hex(m.data)).slice(0, 8), k = m.name.split('\\').pop() + (m.type === 0x58a15856 ? '' : ' (gambar)'); (o[k] = o[k] || {})[p.split('/').pop()] = h + (w ? (await sha1Hex(w.data)).slice(0, 8) === h ? ' ASLI' : '' : ' baru'); }
  }
  return o;
}, which, names);
const same = (o, what, n) => { const v = Object.values(o || {}); ok(v.length === n && new Set(v).size === 1 && !/ASLI/.test(v[0]), `${what}: ${JSON.stringify(o)}`); };
let version = 1;
const exportMod = async () => { await b.run(() => window.__studio.go('mod')); for (const [k, v] of Object.entries({ id: 'matsu-uji', name: 'Binatang Matsu (uji)', author: 'uji', version: '1.' + version++, description: 'Elang ganti warna, babi hutan diganti bola' })) await set(`#metaForm [name=${k}]`, v); await click('.step[data-step=export]'); await b.sleep(200); await click('#exportBtn'); await b.sleep(400); await idle(); await b.sleep(300); };
const recolour = async deg => { await b.run(() => window.__studio.showTab('tex')); await b.run(async () => { const S = window.__studio.S; await window.__studio.selectTex(S.view.refs[0]); }); await idle(); await set('#hue', deg); await b.sleep(400); await click('#applyBtn'); await b.sleep(300); await idle(); };

try {
  // the launcher's side of "Tes di game", as far as the page sees it: it keeps what it is given
  await b.cdp('Page.addScriptToEvaluateOnNewDocument', { source: `window.SB3ULive = { version: 1, config: async () => ({ supported: true, exe: 'uji', why: '' }), pickGame: async () => null, start: async o => { window.__live = o.package; return { state: 'running' }; }, stop: async () => {}, apply: async x => { window.__live = x; return true; }, textures: async () => {}, status: async () => ({}), onStatus: () => {} };` });
  await b.go(`http://localhost:${port}/modstudio/`);
  await b.until(() => window.__studio && document.querySelector('#icons svg'));
  await b.run(() => { window.__saved = null; const o = URL.createObjectURL.bind(URL); URL.createObjectURL = x => { if (x instanceof Blob) window.__saved = x; return o(x); }; HTMLAnchorElement.prototype.click = function () {}; window.confirm = () => true; });
  await b.run(async () => {
    const { MapGame } = await import('/modstudio/js/game.js'), list = await (await fetch('/__game/list.json')).json();
    const get = async u => { const r = await fetch(u); return r.ok ? new Uint8Array(await r.arrayBuffer()) : null; };
    const g = new MapGame(p => get('/__game/' + p), list.map(x => x[0]), p => get('/__game/head/' + p));
    g.kind = 'folder'; g.known = 'Folder uji (JP asli)';
    await window.__studio.openGame(async () => g, 'test');
  });
  await idle();

  // ---- the list
  const lists = await b.run(async () => {
    const o = {};
    for (const d of document.querySelectorAll('#charList .char')) {
      const pl = d.dataset.pl.length === 3 ? 'pl' + d.dataset.pl : d.dataset.pl;
      await window.__studio.toggleChar(pl, d);
      const g = [...d.querySelectorAll('.grp')].find(x => /^Model jurus/.test(x.textContent)), rows = [];
      for (let e = g && g.nextElementSibling; e && e.tagName === 'BUTTON'; e = e.nextElementSibling) rows.push([e.textContent.trim(), e.dataset.path, e.dataset.rmd]);
      const all = [...d.querySelectorAll('button[data-rmd]')].map(e => e.dataset.rmd + '|' + e.dataset.path);
      o[pl] = { rows, twice: all.length - new Set(all).size, title: g ? g.textContent : '' };
      await window.__studio.toggleChar(pl, d);
    }
    return o;
  });
  const got = Object.fromEntries(Object.entries(lists).filter(([, v]) => v.rows.length).map(([k, v]) => [k, v.rows.length]));
  ok(JSON.stringify(got) === JSON.stringify(WANT), `the group stands with ${Object.keys(got).length} of ${Object.keys(lists).length} characters, ${Object.values(got).reduce((a, x) => a + x, 0)} models`);
  ok(Object.values(lists).every(v => !v.twice), 'nothing is offered twice');
  for (const v of Object.values(lists)) for (const r of v.rows) if (/^wp\d/.test(r[0])) ok(false, 'no plain name: ' + r[0]);

  // ---- every one opens, moves with its own motions or none, and has its pictures
  const before = b.errors.length, seen = [];
  for (const v of Object.values(lists)) for (const [, p, rmd] of v.rows) {
    await open(p, rmd);
    const x = await b.run(() => { const S = window.__studio.S; return { rmd: S.view && S.view.rmd, tris: S.view ? S.view.model.objects.reduce((n, o) => n + o.tris, 0) : 0, lost: S.view ? S.view.refs.filter(r => !r.path).map(r => r.name) : [], motions: S.motions.map(m => m.name.split('\\').pop()), sel: document.getElementById('motionSel').disabled, msg: document.getElementById('viewMsg').hidden }; });
    const s = rmd.split('\\').pop(), wants = OWN_MOTION.includes(s);
    if (x.rmd !== rmd || !x.tris || x.lost.length || x.sel === wants || x.motions.some(n => !n.startsWith('w'))) ok(false, `${s}: ${JSON.stringify(x)}`); else seen.push(s + (x.motions.length ? ' (' + x.motions.join(', ') + ')' : ''));
  }
  ok(seen.length === 20 && b.errors.length === before, `opened with their pictures: ${seen.join(', ')}`);
  // another character's list unfolded since: a model keeps its own character's pictures and motions
  const later = await b.run(async () => {
    const S = window.__studio.S, row = n => document.querySelector(`#charList .char[data-pl$="${n}"]`), o = [];
    for (const n of ['017', '000']) if (row(n).querySelector('.models').hidden) await window.__studio.toggleChar('pl' + n, row(n));
    for (const [p, m] of [['pl017_model', 'pl017'], [[...row('017').querySelectorAll('button[data-rmd]')].find(e => e.dataset.rmd.endsWith('wp017_20')).dataset.path.split('/').pop().slice(0, -4), 'wp017_20']]) {
      await window.__studio.openModel(`nativeWii/rom/player/pl017/${p}.arc`, 'model\\game\\pl017\\' + m);
      o.push([S.char, S.view.refs.filter(r => !r.path).length, S.motions.length > 0 && S.motions.every(x => x.path.includes('/pl017/'))]);
    }
    for (const n of ['017', '000']) await window.__studio.toggleChar('pl' + n, row(n));
    return o;
  });
  ok(later.every(([c, lost, own]) => c === 'pl017' && !lost && own), 'with two lists unfolded, a model stays its own character\'s: ' + JSON.stringify(later));
  await open(P + '_b.arc', BOAR); await b.run(() => { const s = document.getElementById('motionSel'); s.value = s.options[1].value; s.dispatchEvent(new Event('change')); });
  await b.run(() => { window.__studio.S.viewer.playing = false; window.__studio.S.viewer.poseAt(6); }); await b.sleep(300);
  await b.run(async () => { const d = [...document.querySelectorAll('#charList .char')].find(x => /024$/.test(x.dataset.pl)); await window.__studio.toggleChar('pl024', d); d.scrollIntoView({ block: 'start' }); });
  await shot('daftar_matsu');

  // ---- the hawk in another colour, a ball in the boar's place
  await open(P + '_ab.arc', HAWK); await recolour(120); await shot('elang_warna');
  await open(P + '_b.arc', BOAR); await b.run(() => window.__studio.showTab('m3d')); await b.pick('#m3dFile', path.resolve(out, 'bola.glb')); await b.sleep(500); await idle();
  await set('#m3dMode', 'replace'); await b.sleep(200); await click('#m3dApply'); await b.sleep(400); await idle(); await shot('babi_diganti');
  ok(await b.run(() => window.__studio.S.edits.size) === 2, 'two files changed by hand: ' + (await b.run(() => [...window.__studio.S.edits.keys()].map(x => x.split('/').pop()))).join(', '));
  await exportMod();
  const r1 = await result('saved', [HAWK, BOAR]); writeFileSync(path.join(out, 'matsu-uji.sb3umod'), Buffer.from(await b.run(async () => { const a = new Uint8Array(await window.__saved.arrayBuffer()); let s = ''; for (let i = 0; i < a.length; i += 8192) s += String.fromCharCode(...a.subarray(i, i + 8192)); return btoa(s); }), 'base64'));
  same(r1['wp024_09_BM (gambar)'], 'exported, the hawk\'s picture in every file that has it (Toshiie\'s hawk has one of its own)', 3); same(r1.wp024_10, 'exported, the new boar', 2);
  const fresh = Object.entries(r1).filter(([k]) => /wp024_10_.*m3d|_m3d/.test(k)); ok(fresh.length === 1 && Object.keys(fresh[0][1]).length === 2, 'its new picture beside it in both: ' + JSON.stringify(fresh));
  await click('#checkBtn'); await b.sleep(300); await idle(); const said = await b.run(() => document.getElementById('checkReport').textContent.replace(/\s+/g, ' ').trim().slice(0, 260)); ok(/^Aman\./.test(said), 'the studio\'s own check: ' + said);

  // ---- the same package opened again and changed once more: all of its files follow
  await b.run(async () => { const f = new File([window.__saved], 'x.sb3umod'), t = new DataTransfer(); t.items.add(f); const e = document.getElementById('openPkg'); e.files = t.files; e.dispatchEvent(new Event('change')); }); await b.sleep(500); await idle();
  await open(P + '_ab.arc', HAWK); await recolour(-60);
  const inMod = await b.run(n => [...window.__studio.S.edits].filter(([, a]) => a.members.some(m => m.name === n)).length, HAWK + '_BM'); ok(inMod === 3, `the opened package holds the hawk's picture in ${inMod} files`);
  await exportMod(); const r2 = await result('saved', [HAWK, BOAR]);
  same(r2['wp024_09_BM (gambar)'], 'changed again, every copy', 3); ok(Object.values(r2['wp024_09_BM (gambar)'])[0] !== Object.values(r1['wp024_09_BM (gambar)'])[0], 'and it is the new colour'); same(r2.wp024_10, 'the boar stays as it was made', 2);
  const steps = await b.run(() => window.__studio.hist.state.undo.length); await b.run(() => window.__studio.hist.undo()); await idle();
  ok(steps - 1 === await b.run(() => window.__studio.hist.state.undo.length) && await b.run(async n => { const { equalBytes } = await import('/modstudio/js/bin.js'), v = [...window.__studio.S.edits].map(([, a]) => a.members.find(m => m.name === n)).filter(Boolean).map(m => m.data); return v.length === 3 && v.every(x => equalBytes(x, v[0])); }, HAWK + '_BM'), 'one undo step takes all copies back');

  // ---- "Tes di game" sends pictures beside the files, by their content; a model goes with the files, into every copy too
  await b.run(() => window.__studio.S.live.show(true)); await b.sleep(400);
  await b.run(() => { const e = document.getElementById('liveStart'); if (!e || e.disabled) throw new Error('the live panel is not ready'); e.click(); });
  await b.until(() => !!window.__live, 60000); await idle();
  const r3 = await result('live', [BOAR]); same(r3.wp024_10, '"Tes di game" sends the new boar into every copy', 2); ok(r3.wp024_10 && r3.wp024_10['pl024.arc'] === r2.wp024_10['pl024.arc'], 'the same one as the export');
  await b.run(() => window.__studio.S.live.show(false));

  // ---- plNNN.arc, which the game loads first, is in the mod for another reason (a motion)
  await b.run(async p => { const { Arc } = await import('/modstudio/js/arc.js'), S = window.__studio.S; S.edits.clear(); S.notes.clear(); S.hd.clear(); const a = Arc.parse(await S.game.read(p)), m = a.members.find(x => x.name.endsWith('\\pl024_ab') && x.type === 0x76820d81), d = m.data.slice(); d[d.length - 1] ^= 1; m.setData(d); S.edits.set(p, a); S.notes.set(p, new Map()); }, P + '.arc');
  await open(P + '_zab0.arc', 'model\\game\\pl024\\wp024_07'); await recolour(90); await open(P + '_ab.arc', HAWK); await recolour(45);
  await exportMod(); const r4 = await result('saved', [HAWK, 'model\\game\\pl024\\wp024_07']);
  same(r4['wp024_09_BM (gambar)'], 'with a motion changed in pl024.arc, the hawk still reaches it', 3); same(r4['wp024_07_BM (gambar)'], 'the bear', 2);
} catch (e) { ok(false, e.stack || String(e)); }
if (b.errors.length) ok(false, 'errors in the page: ' + b.errors.slice(0, 5).join(' | '));
console.log(fails ? `${fails} FAILED` : 'ALL OK'); b.close(); process.exit(fails ? 1 : 0);
