// "Pisahkan bagian ke tekstur sendiri" checks (docs/modstudio/js/mdl0edit.js), on the player's own files:
//   node tools/modstudio/test_split.mjs <JP files root> [out.sb3umod]
// Splits parts of several models into their own textures and checks the result: it parses; the part draws with the
// new material; every name of the Materials and Textures dictionaries is found by the NW4R tree search; every
// texture path of the rModel names a TEX member of the ARC (with the added one); the new TEX0 name is unique.
// With out.sb3umod: a package (Kotaro's body objects on their own textures, costume 1 and 2) for the cross checks.
import { readFileSync, readdirSync, writeFileSync, existsSync } from 'node:fs';
import path from 'node:path';
import { Arc, Member, TYPES } from '../../docs/modstudio/js/arc.js';
import { parseRmd, parseWrapper } from '../../docs/modstudio/js/rmd.js';
import { splitPart } from '../../docs/modstudio/js/mdl0edit.js';
import { readModel, writeModel } from '../../docs/modstudio/js/mdl0doc.js';
import { parseTex, texRGBA, encodeMips, buildTex } from '../../docs/modstudio/js/tex.js';
import { be16, be32, s32, cstr, latin1 } from '../../docs/modstudio/js/bin.js';
import { MapGame } from '../../docs/modstudio/js/game.js';
import { buildPackage } from '../../docs/modstudio/js/sb3umod.js';
import { checkMember } from '../../docs/modstudio/js/verify.js';

const [root, out] = process.argv.slice(2);
const P = (pl, f) => path.join(root, 'nativeWii', 'rom', 'player', pl, `${pl}_${f}.arc`);
let fails = 0;
const ok = (c, what) => { if (!c) { fails++; console.log('FAIL', what); } return c; };

function lookup(d, o, name) {        // NW4R ResDic search
  const nm = latin1(name), bit = (b) => { const ci = b >> 3; return ci < nm.length ? (nm[ci] >> (b & 7)) & 1 : 0; };
  const e = i => o + 8 + 16 * i;
  let prev = 0, cur = be16(d, e(0) + 4);
  while (be16(d, e(prev)) > be16(d, e(cur))) { prev = cur; cur = bit(be16(d, e(cur))) ? be16(d, e(cur) + 6) : be16(d, e(cur) + 4); }
  return cur && cstr(d, o + s32(d, e(cur) + 8)) === name;
}
function dictsOk(d) {
  const w = parseWrapper(d);
  let m = -1;
  for (let i = w.bres; i < d.length; i += 4) if (d[i] === 0x4D && d[i + 1] === 0x44 && d[i + 2] === 0x4C && d[i + 3] === 0x30) { m = i; break; }
  for (const k of [8, 11]) {
    const o = m + s32(d, m + 16 + 4 * k), n = be32(d, o + 4);
    for (let i = 1; i <= n; i++) { const name = cstr(d, o + s32(d, o + 8 + 16 * i + 8)); if (!lookup(d, o, name)) return `${name} not found by the tree`; }
  }
  return w.bres + w.bresSize === d.length ? null : 'BRRES not last';
}

function split(arc, rmdName, objIndex, layerTex, size, fill) {
  const m = arc.get(rmdName, TYPES.RMD), before = parseRmd(m.data), before0 = m.data;
  const newTex = `${layerTex}_p${objIndex}`, dir = rmdName.slice(0, rmdName.lastIndexOf('\\') + 1), newPath = dir + newTex;
  const r = splitPart(m.data, { objIndex, layerTex, newTex, newPath, fillUV: fill });
  const after = parseRmd(r.data);
  ok(after.materials.length === before.materials.length + 1, `${rmdName}: one more material`);
  ok(after.draws.filter(x => x.obj === objIndex).every(x => x.mat === r.materialIndex), `${rmdName}: the part draws with the clone`);
  ok(after.wrapper.texPaths.at(-1) === newPath && after.textures.includes(newTex), `${rmdName}: new texture path and name`);
  const found = []; checkMember(TYPES.RMD, r.data, before0, (level, code) => { if (level !== 'info') found.push(code); });
  ok(!found.length, `${rmdName}: the studio's check finds ${found}`);
  const err = dictsOk(r.data), whole = writeModel(readModel(r.data));
  ok([8, 0x28, 0x2C].every(at => be32(r.data, at) === be32(whole, at)), `${rmdName}: the header counts its materials and draws`);
  ok(!err, `${rmdName}: dictionaries ${err}`);
  // the new TEX member: the old texture (its UV box stretched to the new size when fill)
  const srcTex = arc.get(dir + layerTex, TYPES.TEX), src = texRGBA(srcTex.data);
  const [u0, v0, u1, v1] = fill ? r.uvBox : [0, 0, 1, 1];
  const img = new Uint8Array(size * size * 4);
  for (let y = 0; y < size; y++) for (let x = 0; x < size; x++) {
    const u = u0 + (x + 0.5) / size * (u1 - u0), v = v0 + (y + 0.5) / size * (v1 - v0);
    const sx = Math.min(src.w - 1, Math.max(0, Math.floor((((u % 1) + 1) % 1) * src.w))), sy = Math.min(src.h - 1, Math.max(0, Math.floor((((v % 1) + 1) % 1) * src.h)));
    img.set(src.rgba.subarray((sy * src.w + sx) * 4, (sy * src.w + sx) * 4 + 4), (y * size + x) * 4);
  }
  const t = parseTex(srcTex.data), mips = Math.min(t.mips, 1 + Math.log2(size));
  const tex = buildTex({ name: newTex, fmt: 14, width: size, height: size, mips, data: encodeMips(img, size, size, 14, mips) });
  m.setData(r.data);
  const i = arc.find(dir + layerTex, TYPES.TEX);
  arc.members.splice(i + 1, 0, new Member(newPath, TYPES.TEX, 2, { data: tex }));
  const texNames = new Set(arc.members.filter(x => x.type === TYPES.TEX).map(x => x.name));
  for (const p of after.wrapper.texPaths) ok(texNames.has(p), `${rmdName}: path ${p} in the ARC`);
  const tex0 = arc.members.filter(x => x.type === TYPES.TEX).map(x => parseTex(x.data).name);
  ok(tex0.filter(n => n === newTex).length === 1, `${rmdName}: TEX0 name ${newTex} unique`);
  console.log(`${rmdName} part ${objIndex} (${before.objects.find(o => o.index === objIndex).name}) -> ${newTex} ${size}x${size}${fill ? ', UVs stretched from ' + r.uvBox.map(v => v.toFixed(3)).join(',') : ''}: ` +
    `${after.materials.length} materials, RMD ${m.data.length - 0} B`);
  return arc;
}

const cases = [['pl008', 'model_2p', 'model\\game\\pl008\\pl008_2p', 'pl008_2p_body_MM', 1024, false],
  ['pl000', 'model', 'model\\game\\pl000\\pl000', 'pl000_jacket_BM', 512, false],
  ['pl003', 'model', 'model\\game\\pl003\\pl003', null, 512, true]];
for (const [pl, f, rmd, tex, size, fill] of cases) {
  const arc = Arc.parse(new Uint8Array(readFileSync(P(pl, f))));
  const model = parseRmd(arc.get(rmd, TYPES.RMD).data);
  // a part whose material uses the texture (the first such object), or for the UV fill an object with its own UVs
  let objIndex = null, layer = tex;
  for (const o of model.objects) {
    const d = model.draws.find(x => x.obj === o.index);
    if (!d) continue;
    const mat = model.materials.find(x => x.index === d.mat);
    if (tex && mat.layers.some(L => L.tex === tex)) { objIndex = o.index; break; }
    if (!tex) {
      const ownUV = model.objects.every(x => x === o || x.uvId !== o.uvId);
      layer = mat.layers[0].tex;
      try { splitPart(arc.get(rmd, TYPES.RMD).data, { objIndex: o.index, layerTex: layer, newTex: 'probe', newPath: 'probe', fillUV: true }); objIndex = o.index; break; } catch { /* shared UVs */ }
    }
  }
  if (!ok(objIndex !== null, `${pl}: a part to split`)) continue;
  split(arc, rmd, objIndex, layer, size, fill);
}
if (out) {
  // costume 2's body object on its own 1024x1024 texture, and costume 1's (a story enemy keeps a copy of it)
  const arc = Arc.parse(new Uint8Array(readFileSync(P('pl008', 'model_2p'))));
  split(arc, 'model\\game\\pl008\\pl008_2p', 0, 'pl008_2p_body_MM', 1024, false);
  const arc1 = Arc.parse(new Uint8Array(readFileSync(P('pl008', 'model'))));
  split(arc1, 'model\\game\\pl008\\pl008', 0, 'pl008_body_BM', 512, false);
  const walk = (dir, pre, acc) => { for (const e of readdirSync(dir, { withFileTypes: true })) { if (e.isDirectory()) { if (!/^(sound|movie)$/.test(e.name)) walk(path.join(dir, e.name), pre + e.name + '/', acc); } else acc.push(pre + e.name); } return acc; };
  const game = new MapGame(async p => { const f = path.join(root, ...p.split('/')); return existsSync(f) ? new Uint8Array(readFileSync(f)) : null; }, walk(path.join(root, 'nativeWii', 'rom'), 'nativeWii/rom/', []));
  const pkg = await buildPackage({ meta: { id: 'kotaro-k2-tekstur-sendiri', name: 'Kotaro K2: badan bertekstur sendiri (uji)', version: '1.0', author: 'uji', description: '' },
    edits: new Map([['nativeWii/rom/player/pl008/pl008_model_2p.arc', arc], ['nativeWii/rom/player/pl008/pl008_model.arc', arc1]]), game });
  writeFileSync(out, pkg.bytes);
  console.log(`${out}: ${pkg.bytes.length} B; ${pkg.manifest.files.map(f => f.path.split('/').pop() + ': ' + f.members.map(x => x.op + ' ' + x.member.split('\\').pop()).join(', ')).join(' | ')}`);
}
console.log(fails ? `${fails} FAIL` : 'all OK');
process.exit(fails ? 1 : 0);
