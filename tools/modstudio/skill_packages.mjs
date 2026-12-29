// Packages for the Android app's test of the same steps (apps/android-native: SkillModelsTest.sameAsTheBrowser), made in the
// studio itself, in a headless browser, by its own buttons: Matsu's hawk in another colour and a box in the boar's place;
// that package opened and changed again; opened once more, one change taken back and a part hidden; a part of the hawk with
// a texture of its own; and the bear and the hawk recoloured in a mod that changes pl024.arc for another reason.
//   node tools/modstudio/serve.mjs 8791 <JP files root>             (another terminal)
//   node tools/modstudio/skill_packages.mjs <out dir> [port]        writes kotak.glb and matsu-1..5.sb3umod there
import { mkdirSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { openBrowser } from './cdp.mjs';
import { encodePng } from '../../docs/modstudio/js/gltf.js';

const [out, port = '8791'] = process.argv.slice(2);
mkdirSync(out, { recursive: true });
const HAWK = 'model\\game\\pl024\\wp024_09', BOAR = 'model\\game\\pl024\\wp024_10', BEAR = 'model\\game\\pl024\\wp024_07', P = 'nativeWii/rom/player/pl024/pl024';

/** a box (metres, Y up) with a picture of 256×256, the size the import offers: nothing has to be scaled */
function box() {
  const pos = [], nrm = [], uv = [], ix = [], axes = [[0, 1, 2], [1, 2, 0], [2, 0, 1]];
  for (const [n, a, c] of axes) for (const s of [-1, 1]) {
    const at = pos.length / 3;
    for (const [i, j] of [[-1, -1], [1, -1], [1, 1], [-1, 1]]) { const v = [0, 0, 0], q = [0, 0, 0]; v[n] = s; v[a] = i * s; v[c] = j; q[n] = s; pos.push(v[0] * 0.4, v[1] * 0.4 + 0.5, v[2] * 0.7); nrm.push(...q); uv.push((i + 1) / 2, (j + 1) / 2); }
    ix.push(at, at + 1, at + 2, at, at + 2, at + 3);
  }
  const N = 256, rgba = new Uint8Array(N * N * 4);
  for (let y = 0; y < N; y++) for (let x = 0; x < N; x++) rgba.set((x >> 5) + (y >> 5) & 1 ? [230, 60, 40, 255] : [250, 220, 90, 255], (y * N + x) * 4);
  const parts = [new Float32Array(pos), new Float32Array(nrm), new Float32Array(uv), new Uint16Array(ix), encodePng(rgba, N, N)], bufferViews = [], bufs = []; let at = 0;
  for (const p of parts) { const b = Buffer.from(p.buffer, p.byteOffset, p.byteLength), pad = (4 - b.length % 4) % 4; bufferViews.push({ buffer: 0, byteOffset: at, byteLength: b.length }); bufs.push(b, Buffer.alloc(pad)); at += b.length + pad; }
  const count = pos.length / 3, f = i => ({ bufferView: i, componentType: 5126, count });
  const js = { asset: { version: '2.0' }, scene: 0, scenes: [{ nodes: [0] }], nodes: [{ mesh: 0, name: 'kotak' }], buffers: [{ byteLength: at }], bufferViews,
    accessors: [{ ...f(0), type: 'VEC3', min: [-0.4, 0.1, -0.7], max: [0.4, 0.9, 0.7] }, { ...f(1), type: 'VEC3' }, { ...f(2), type: 'VEC2' }, { bufferView: 3, componentType: 5123, count: ix.length, type: 'SCALAR' }],
    images: [{ bufferView: 4, mimeType: 'image/png', name: 'kotak' }], textures: [{ source: 0 }], materials: [{ name: 'kotak', pbrMetallicRoughness: { baseColorTexture: { index: 0 } } }],
    meshes: [{ name: 'kotak', primitives: [{ attributes: { POSITION: 0, NORMAL: 1, TEXCOORD_0: 2 }, indices: 3, material: 0 }] }] };
  let j = Buffer.from(JSON.stringify(js)); j = Buffer.concat([j, Buffer.alloc((4 - j.length % 4) % 4, 32)]);
  const bin = Buffer.concat(bufs), h = Buffer.alloc(20), g = Buffer.alloc(8);
  [0x46546C67, 2, 28 + j.length + bin.length, j.length, 0x4E4F534A].forEach((v, i) => h.writeUInt32LE(v, 4 * i)); g.writeUInt32LE(bin.length, 0); g.writeUInt32LE(0x004E4942, 4);
  return Buffer.concat([h, j, g, bin]);
}
writeFileSync(path.join(out, 'kotak.glb'), box());

const b = await openBrowser({ width: 1440, height: 1000, seconds: 400 });
const idle = async () => { await b.sleep(200); await b.until(() => document.getElementById('busy').hidden, 200000); };
const click = sel => b.run(s => { const e = document.querySelector(s); if (!e || e.disabled) throw new Error('no ' + s); e.click(); }, sel);
const set = (sel, v) => b.run((s, v) => { const e = document.querySelector(s); if (!e) throw new Error('no ' + s); if (e.type === 'checkbox') e.checked = v; else e.value = v; e.dispatchEvent(new Event('input', { bubbles: true })); e.dispatchEvent(new Event('change', { bubbles: true })); }, sel, v);
const open = async (p, rmd) => { await b.run((p, rmd) => window.__studio.openModel(p, rmd), p, rmd); await idle(); };
const tab = n => b.run(n => window.__studio.showTab(n), n);
const recolour = async deg => { await tab('tex'); await b.run(async () => window.__studio.selectTex(window.__studio.S.view.refs[0])); await idle(); await set('#hue', deg); await b.sleep(400); await click('#applyBtn'); await b.sleep(300); await idle(); };
let version = 0;
const save = async () => {
  await b.run(() => { window.__studio.go('mod'); window.__saved = null; });
  for (const [k, v] of Object.entries({ id: 'matsu-web', name: 'Binatang Matsu (uji)', author: 'uji', version: '1.' + ++version, description: 'Elang ganti warna, babi hutan diganti kotak' })) await set(`#metaForm [name=${k}]`, v);
  await click('.step[data-step=export]'); await b.sleep(200); await click('#exportBtn'); await b.until(() => !!window.__saved, 60000); await idle();
  const data = Buffer.from(await b.run(async () => { const a = new Uint8Array(await window.__saved.arrayBuffer()); let s = ''; for (let i = 0; i < a.length; i += 8192) s += String.fromCharCode(...a.subarray(i, i + 8192)); return btoa(s); }), 'base64');
  writeFileSync(path.join(out, `matsu-${version}.sb3umod`), data); console.log(`matsu-${version}.sb3umod`, data.length); return data.toString('base64');
};
const load = async data => {
  await b.run(async s => { const f = new File([Uint8Array.from(atob(s), c => c.charCodeAt(0))], 'x.sb3umod'), t = new DataTransfer(); t.items.add(f); const e = document.getElementById('openPkg'); e.files = t.files; e.dispatchEvent(new Event('change')); }, data);
  await b.sleep(600); await idle();
};
let bad = 0;
try {
  await b.go(`http://localhost:${port}/modstudio/`); await b.until(() => window.__studio && document.querySelector('#icons svg'));
  await b.run(async () => {
    window.__saved = null; const o = URL.createObjectURL.bind(URL); URL.createObjectURL = x => { if (x instanceof Blob) window.__saved = x; return o(x); }; HTMLAnchorElement.prototype.click = function () {}; window.confirm = () => true;
    const { MapGame } = await import('/modstudio/js/game.js'), list = await (await fetch('/__game/list.json')).json(), get = async u => { const r = await fetch(u); return r.ok ? new Uint8Array(await r.arrayBuffer()) : null; };
    const g = new MapGame(p => get('/__game/' + p), list.map(x => x[0]), p => get('/__game/head/' + p)); g.kind = 'folder'; g.known = 'Folder uji (JP asli)'; await window.__studio.openGame(async () => g, 'test');
  });
  await idle();
  await open(P + '_ab.arc', HAWK); await recolour(120);
  await open(P + '_b.arc', BOAR); await tab('m3d'); await b.pick('#m3dFile', path.resolve(out, 'kotak.glb')); await b.sleep(500); await idle();
  await set('#m3dMode', 'replace'); await b.sleep(300); await click('#m3dApply'); await b.sleep(500); await idle();
  const one = await save();
  await load(one); await open(P + '_ab.arc', HAWK); await recolour(-60); const two = await save();
  await load(two); await b.run(() => window.__studio.go('mod')); await b.sleep(200);
  await b.run(() => { const f = [...document.querySelectorAll('#changesList .edit-file')].find(e => e.querySelector('header b').textContent === 'pl024_ab.arc'), row = [...f.querySelectorAll('.edit-row')].find(e => e.querySelector('b').textContent === 'wp024_09_BM'); row.querySelector('button').click(); });
  await b.sleep(300); await idle();
  await open(P + '_b.arc', BOAR); await tab('m3d'); await b.sleep(200); await click('#tab-m3d [data-act=vis]'); await b.sleep(300); await idle(); await save();
  await load(one); await open(P + '_ab.arc', HAWK); await tab('tex'); await b.run(async () => window.__studio.selectTex(window.__studio.S.view.refs[0])); await idle();
  await set('#regionSel', 'mat'); await b.run(() => { const S = window.__studio.S; S.tex.pickMesh = S.viewer.meshes.find(m => m.userData.material.layers.some(l => l.tex === S.tex.ref.name)); });
  await set('#splitSize', '256'); await set('#splitFill', false); await click('#splitBtn'); await b.sleep(400); await idle(); await save();
  // a mod that holds pl024.arc for a motion (one number of its last key), then the bear and the hawk
  await b.run(async p => { const { Arc } = await import('/modstudio/js/arc.js'), S = window.__studio.S; S.edits.clear(); S.notes.clear(); S.hd.clear(); const a = Arc.parse(await S.game.read(p)), m = a.members.find(x => x.name.endsWith('\\pl024_ab') && x.type === 0x76820d81), d = m.data.slice(); d[d.length - 1] ^= 1; m.setData(d); S.edits.set(p, a); S.notes.set(p, new Map()); }, P + '.arc');
  await set('#regionSel', 'all'); await open(P + '_zab0.arc', BEAR); await recolour(90); await open(P + '_ab.arc', HAWK); await recolour(45); await save();
} catch (e) { bad = 1; console.log('FAIL', e.stack || String(e)); }
if (b.errors.length) { bad = 1; console.log('errors in the page', b.errors.slice(0, 4)); }
b.close(); process.exit(bad);
