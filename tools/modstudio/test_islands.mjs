// "Pisahkan pulau UV" checks (docs/modstudio/js/mdl0edit.js splitIslands), on the player's own files:
//   node tools/modstudio/test_islands.mjs <JP files root>
// Moves some UV islands of a part into a new MDL0 object with its own material and texture, then checks: the model
// parses; one more object; the triangles are conserved (moved + kept = before) and the moved ones are exactly the
// picked islands (same positions / UVs); the new object is drawn with the new material, the part keeps its old one;
// the Objects / Materials / Textures dictionaries find every name by the NW4R tree search.
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { parseRmd, parseWrapper } from '../../docs/modstudio/js/rmd.js';
import { splitIslands } from '../../docs/modstudio/js/mdl0edit.js';
import { uvIslands } from '../../docs/modstudio/js/paint.js';
import { be16, be32, s32, cstr, latin1 } from '../../docs/modstudio/js/bin.js';
import { checkMember } from '../../docs/modstudio/js/verify.js';

const [root] = process.argv.slice(2);
let fails = 0;
const ok = (c, what) => { if (!c) { fails++; console.log('FAIL', what); } return c; };
const NAMES = ['Defs', 'Bones', 'Vertices', 'Normals', 'Colors', 'UVs', 'FurVec', 'FurPos', 'Materials', 'Shaders', 'Objects', 'Textures', 'Palettes', 'UserData'];

function lookup(d, o, name) {        // NW4R ResDic search
  const nm = latin1(name), bit = b => { const ci = b >> 3; return ci < nm.length ? (nm[ci] >> (b & 7)) & 1 : 0; };
  const e = i => o + 8 + 16 * i;
  let prev = 0, cur = be16(d, e(0) + 4);
  while (be16(d, e(prev)) > be16(d, e(cur))) { prev = cur; cur = bit(be16(d, e(cur))) ? be16(d, e(cur) + 6) : be16(d, e(cur) + 4); }
  return cur && cstr(d, o + s32(d, e(cur) + 8)) === name;
}
function dictsOk(d, names) {
  const w = parseWrapper(d);
  let m = -1;
  for (let i = w.bres; i + 4 <= d.length; i += 4) if (d[i] === 0x4D && d[i + 1] === 0x44 && d[i + 2] === 0x4C && d[i + 3] === 0x30) { m = i; break; }
  for (const k of ['Objects', 'Materials', 'Textures']) {
    const o = m + s32(d, m + 16 + 4 * NAMES.indexOf(k)), n = be32(d, o + 4);
    for (let i = 1; i <= n; i++) { const nm = cstr(d, o + s32(d, o + 8 + 16 * i + 8)); if (!lookup(d, o, nm)) return `${k}: ${nm}`; }
  }
  for (const nm of names) if (!d.includes) return null;
  return null;
}
const triKey = (g, t) => [0, 1, 2].map(k => { const v = g.index[t * 3 + k]; return `${g.pos[v * 3].toFixed(2)},${g.pos[v * 3 + 1].toFixed(2)},${g.pos[v * 3 + 2].toFixed(2)}/${g.uv ? g.uv[v * 2].toFixed(4) + ',' + g.uv[v * 2 + 1].toFixed(4) : ''}`; }).sort().join('|');

const cases = [['pl008', 'model', 0], ['pl008', 'model_2p', 0], ['pl000', 'model', 1], ['pl012', 'model', 0]];
for (const [pl, f, objPick] of cases) {
  const file = path.join(root, 'nativeWii', 'rom', 'player', pl, `${pl}_${f}.arc`);
  const arc = Arc.parse(new Uint8Array(readFileSync(file)));
  const rm = arc.members.find(m => m.type === TYPES.RMD), model = parseRmd(rm.data);
  const o = model.objects.filter(x => x.geometry.uv && model.draws.some(d => d.obj === x.index))[objPick];
  const g = o.geometry, ids = uvIslands(g.index, g.uvi);
  // the two biggest islands
  const size = new Map();
  for (const id of ids) size.set(id, (size.get(id) || 0) + 1);
  const pick = [...size].sort((a, b) => b[1] - a[1]).slice(0, 2).map(x => x[0]);
  const tris = [];
  for (let t = 0; t < ids.length; t++) if (pick.includes(ids[t])) tris.push(t);
  const draw = model.draws.find(d => d.obj === o.index), mat = model.materials.find(m => m.index === draw.mat);
  const layerTex = mat.layers[0].tex, newTex = `${layerTex}_i${o.index}`.slice(0, 40);
  const dir = rm.name.slice(0, rm.name.lastIndexOf('\\') + 1);
  let r;
  try { r = splitIslands(rm.data, { objIndex: o.index, tris, layerTex, newTex, newPath: dir + newTex }); } catch (e) { ok(false, `${pl}_${f}: ${e.message}`); continue; }
  const m2 = parseRmd(r.data);
  const tag = `${pl}_${f} ${o.name} (${tris.length}/${o.tris} tris in ${pick.length} islands)`;
  ok(m2.objects.length === model.objects.length + 1, tag + ': one more object');
  const o1 = m2.objects.find(x => x.index === o.index), o2 = m2.objects.find(x => x.index === r.objectIndex);
  ok(o2 && o2.tris === tris.length && o1.tris === o.tris - tris.length, tag + `: triangles conserved (${o1 && o1.tris} + ${o2 && o2.tris})`);
  if (o2) {
    const want = tris.map(t => triKey(g, t)).sort(), got = Array.from({ length: o2.tris }, (_, t) => triKey(o2.geometry, t)).sort();
    ok(want.length === got.length && want.every((k, i) => k === got[i]), tag + ': the moved triangles are the picked islands');
  }
  const d1 = m2.draws.filter(d => d.obj === o.index), d2 = m2.draws.filter(d => d.obj === r.objectIndex);
  ok(d1.every(d => d.mat === draw.mat), tag + ': the part keeps its material');
  ok(d2.length === 1 && d2[0].mat === r.materialIndex && d2[0].xlu === draw.xlu, tag + ': the new object draws with the clone');
  const nm = m2.materials.find(m => m.index === r.materialIndex);
  ok(nm && nm.layers.some(l => l.tex === newTex), tag + ': the clone samples the new texture');
  const found = []; checkMember(TYPES.RMD, r.data, rm.data, (level, code) => { if (level !== 'info') found.push(code); });
  ok(!found.length, tag + `: the studio's check finds ${found}`);
  const bad = dictsOk(r.data, []);
  ok(be32(r.data, 8) === m2.materials.length && [[0x28, false], [0x2C, true]].every(([at, xlu]) => be32(r.data, at) === m2.draws.filter(d => !!d.xlu === xlu).length), tag + ': the header counts its materials and draws');
  ok(!bad, tag + ': dictionaries ' + (bad || 'ok'));
  ok(parseWrapper(r.data).texPaths.includes(dir + newTex), tag + ': texture path added');
  console.log('checked', tag, `→ ${r.object} (material ${r.material}), ${rm.data.length} → ${r.data.length} bytes`);
}
console.log(fails ? `${fails} FAILED` : 'all ok');
process.exit(fails ? 1 : 0);
