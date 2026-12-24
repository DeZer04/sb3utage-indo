// An RMD's model as an editable document, and the writer that lays it out again (the foundation of 3D import).
//   readModel(rmd)  -> doc: the DMR wrapper head + the BRRES/MDL0 split into its blocks (defs byte code, bones, vertex
//                      arrays, materials, shaders, objects, texture links), every offset turned into a reference;
//   writeModel(doc) -> RMD bytes: the blocks laid out the way the game's files are (NW4R / BrawlBox order: root, MDL0
//                      header + info + matrix table, dictionaries, texture links, defs, bones, materials, shaders,
//                      objects, vertices, normals, colours, UVs, then the sorted string table), every offset written
//                      again. An unedited document writes the same bytes as the disc (tools/modstudio/test_mdl0doc.mjs).
// Block rules (all relative to the BRRES start, which stays 32-aligned in the RMD): a material's display list starts
// 32-aligned (padding after its layers), an object is its 0x68 header + matrix id list, then the setup and primitive
// display lists 32-aligned; shaders, objects and arrays start 32-aligned. The wrapper keeps everything before the
// BRRES; its texture path table (+0x148) is rebuilt in place when it fits, else the BRRES moves down (+0x154).
import { be16, be32, s32, s16, f32, cstr, latin1, put16, put32, putf32 } from './bin.js';
import { dictTree } from './mdl0edit.js';

export const SECTIONS = ['Defs', 'Bones', 'Vertices', 'Normals', 'Colors', 'UVs', 'FurVec', 'FurPos', 'Materials', 'Shaders',
  'Objects', 'Textures', 'Palettes', 'UserData'];
export const ARRAYS = ['Vertices', 'Normals', 'Colors', 'UVs'];
const LAYER = 0x34;

const al = (v, a) => (v + a - 1) & ~(a - 1);
function readDict(d, o) {
  const n = be32(d, o + 4), out = [];
  for (let i = 1; i <= n; i++) { const e = o + 8 + 16 * i; out.push({ name: cstr(d, o + s32(d, e + 8)), off: o + s32(d, e + 12) }); }
  return out;
}
/** length of a Defs byte-code stream (up to and with the end op 1) */
function defLength(d, p) {
  const s = p;
  for (;;) {
    const op = d[p];
    if (op === 1) return p + 1 - s;
    if (op === 2 || op === 5 || op === 6) p += 5;
    else if (op === 3) p += 4 + 6 * d[p + 3];
    else if (op === 4) p += 8;
    else throw new Error(`Defs: op ${op} di ${p.toString(16)}`);
  }
}

// ------------------------------------------------------------------------------------------------ read
export function readModel(rmd) {
  const d = rmd;
  if (d[1] !== 0x44 || d[2] !== 0x4D || d[3] !== 0x52) throw new Error('bukan RMD (DMR)');
  const bres = be32(d, 0x154), bresSize = be32(d, 0x15C);
  if (bres + bresSize !== d.length) throw new Error('BRRES bukan blok terakhir RMD ini (model sudah diubah alat lain?)');
  if (bres & 31) throw new Error('BRRES tidak sejajar 32 byte');
  const texCount = be32(d, 0x0C), texTable = be32(d, 0x148), texPaths = [];
  for (let i = 0; i < texCount; i++) texPaths.push(cstr(d, be32(d, texTable + 8 * i + 4)));
  const B = bres;
  if (cstr(d, B).slice(0, 4) !== 'bres') throw new Error('BRRES tidak ditemukan');
  const root = B + be16(d, B + 12);
  const folders = readDict(d, root + 8);
  if (folders.length !== 1 || folders[0].name !== '3DModels(NW4R)') throw new Error('BRRES: folder tak dikenal');
  const models = readDict(d, folders[0].off);
  if (models.length !== 1) throw new Error('BRRES: lebih dari satu model');
  const m = models[0].off;
  if (cstr(d, m).slice(0, 4) !== 'MDL0' || be32(d, m + 8) !== 11) throw new Error('bukan MDL0 v11');
  const doc = {
    head: d.slice(0, bres), texPaths, texTable,
    bresHead: d.slice(B, B + 16), folder: folders[0].name, name: models[0].name, mdl0Name: cstr(d, m + be32(d, m + 0x48)),
    header: d.slice(m, m + 0x4C), info: d.slice(m + 0x4C, m + 0x8C), mtx: [],
    defs: [], bones: [], arrays: { Vertices: [], Normals: [], Colors: [], UVs: [] }, materials: [], shaders: [], shaderNames: [],
    objects: [], textures: [], palettes: [], order: {},
  };
  const info = m + 0x4C, tab = info + s32(d, info + 0x24);
  for (let i = 0, n = be32(d, tab); i < n; i++) doc.mtx.push(s32(d, tab + 4 + 4 * i));
  const secs = {};
  SECTIONS.forEach((nm, i) => { const r = s32(d, m + 16 + 4 * i); if (r > 0) secs[nm] = readDict(d, m + r); });
  for (const nm of ['FurVec', 'FurPos', 'UserData']) if (secs[nm] && secs[nm].length) throw new Error('MDL0 ' + nm + ' belum didukung');
  const posOf = new Map();          // block start -> [section, index] for the layout order
  // defs
  for (const { name, off } of secs.Defs || []) { doc.defs.push({ name, data: d.slice(off, off + defLength(d, off)) }); posOf.set(off, ['Defs', doc.defs.length - 1]); }
  // bones
  const boneAt = new Map();
  (secs.Bones || []).forEach(({ off }, i) => boneAt.set(off, i));
  const rel = (o, f) => { const r = s32(d, o + f); return r ? o + r : 0; };
  (secs.Bones || []).forEach(({ name, off }, i) => {
    const size = be32(d, off);
    if (rel(off, 0x6C)) throw new Error('bone ' + name + ': user data belum didukung');
    const link = f => { const t = rel(off, f); if (!t) return -1; if (!boneAt.has(t)) throw new Error('bone ' + name + ': tautan rusak'); return boneAt.get(t); };
    doc.bones.push({ name, raw: d.slice(off, off + size), parent: link(0x5C), child: link(0x60), next: link(0x64), prev: link(0x68) });
    posOf.set(off, ['Bones', i]);
  });
  // vertex arrays
  for (const k of ARRAYS) (secs[k] || []).forEach(({ name, off }, i) => {
    const size = be32(d, off), dataOff = s32(d, off + 8);
    doc.arrays[k].push({ name, head: d.slice(off, off + dataOff), data: d.slice(off + dataOff, off + size) });
    posOf.set(off, [k, i]);
  });
  // shaders: dictionary entries may share one block
  const shaderAt = new Map();
  for (const { name, off } of secs.Shaders || []) {
    if (!shaderAt.has(off)) { shaderAt.set(off, doc.shaders.length); doc.shaders.push({ raw: d.slice(off, off + be32(d, off)) }); posOf.set(off, ['Shaders', doc.shaders.length - 1]); }
    doc.shaderNames.push({ name, block: shaderAt.get(off) });
  }
  // materials
  const layerAt = new Map();
  (secs.Materials || []).forEach(({ name, off }, i) => {
    const size = be32(d, off), nl = be32(d, off + 0x2C), lo = s32(d, off + 0x30), dl = s32(d, off + 0x3C);
    for (const f of [0x34, 0x38]) if (s32(d, off + f)) throw new Error('material ' + name + ': fur / user data belum didukung');
    const sh = rel(off, 0x28);
    if (sh && !shaderAt.has(sh)) throw new Error('material ' + name + ': shader tidak ditemukan');
    const end = nl ? lo + LAYER * nl : 0x418;      // no layers: +0x30 is 0, the layer table would start at 0x418
    if (dl < end || dl + 0x180 !== size) throw new Error('material ' + name + ': tata letak tak dikenal');
    for (let p = off + end; p < off + dl; p++) if (d[p]) throw new Error('material ' + name + ': data di antara layer dan display list');
    const layers = [];
    for (let k = 0; k < nl; k++) {
      const L = off + lo + LAYER * k;
      layerAt.set(L, [i, k]);
      const pn = rel(L, 4);
      layers.push({ tex: cstr(d, rel(L, 0)), pal: pn ? cstr(d, pn) : null });
    }
    doc.materials.push({ name, raw: d.slice(off, off + end), dl: d.slice(off + dl, off + size), shader: sh ? shaderAt.get(sh) : -1, layers });
    posOf.set(off, ['Materials', i]);
  });
  const matAt = new Map((secs.Materials || []).map(({ off }, i) => [off, i]));
  // objects
  (secs.Objects || []).forEach(({ name, off }, i) => {
    const size = be32(d, off), ml = rel(off, 0x64);
    if (ml !== off + 0x68) throw new Error('objek ' + name + ': tata letak tak dikenal');
    const mtx = [];
    for (let k = 0, n = be32(d, ml); k < n; k++) mtx.push(be16(d, ml + 4 + 2 * k));
    const sAt = off + 0x18 + s32(d, off + 0x20), pAt = off + 0x24 + s32(d, off + 0x2C);
    const sBuf = be32(d, off + 0x18), pBuf = be32(d, off + 0x24);
    if (pAt + pBuf !== off + size || sAt + sBuf > pAt) throw new Error('objek ' + name + ': tata letak tak dikenal');
    doc.objects.push({ name, head: d.slice(off, off + 0x68), mtx, setup: d.slice(sAt, sAt + sBuf), prim: d.slice(pAt, pAt + pBuf) });
    posOf.set(off, ['Objects', i]);
  });
  // texture / palette links: name -> [[material, layer]]
  for (const [k, list] of [['Textures', doc.textures], ['Palettes', doc.palettes]]) for (const { name, off } of secs[k] || []) {
    const refs = [];
    for (let j = 0, n = be32(d, off); j < n; j++) {
      const mo = off + s32(d, off + 4 + 8 * j), lo = off + s32(d, off + 8 + 8 * j), L = layerAt.get(lo);
      if (!matAt.has(mo) || !L || L[0] !== matAt.get(mo)) throw new Error(k + ' ' + name + ': tautan material rusak');
      refs.push(L);
    }
    list.push({ name, refs });
  }
  // the layout order of each kind of block (normally the dictionary order)
  for (const [off, [k, i]] of [...posOf].sort((a, b) => a[0] - b[0])) (doc.order[k] || (doc.order[k] = [])).push(i);
  return doc;
}

// ------------------------------------------------------------------------------------------------ write
/** opts.spread: extra bytes before every block (a test of the offsets; the result is still a valid model) */
export function writeModel(doc, opts = {}) {
  const spread = opts.spread || 0;
  // the string table: every name, sorted, once
  const names = new Set([doc.folder, doc.name, doc.mdl0Name]);
  const dicts = sectionDicts(doc);
  for (const ents of Object.values(dicts)) for (const e of ents) names.add(e.name);
  for (const b of doc.bones) names.add(b.name);
  for (const k of ARRAYS) for (const a of doc.arrays[k]) names.add(a.name);
  for (const mt of doc.materials) { names.add(mt.name); for (const L of mt.layers) { names.add(L.tex); if (L.pal) names.add(L.pal); } }
  for (const o of doc.objects) names.add(o.name);
  const strings = [...names].sort((a, b) => (a < b ? -1 : a > b ? 1 : 0));

  // ---- layout (offsets relative to the BRRES start)
  let p = 0;
  const at = n => { p += spread; const a = p; p += n; return a; };
  const A = { bres: 0 };
  // the root block follows the 16-byte file header (NW4R's ResFile keeps it inline: +0x0C is the header size, not
  // an offset), and the MDL0 info follows the MDL0 header; neither moves with opts.spread
  A.root = 16; p = 16 + 8 + 2 * 0x28;
  p = al(p, 32);
  A.mdl0 = at(0x4C); A.info = A.mdl0 + 0x4C; p += 0x40; A.mtx = at(4 + 4 * doc.mtx.length);   // the info follows the header
  A.dict = {};
  for (const k of SECTIONS) if (dicts[k]) A.dict[k] = at(8 + 16 * (dicts[k].length + 1));
  A.tex = doc.textures.map(t => at(4 + 8 * t.refs.length));
  A.pal = doc.palettes.map(t => at(4 + 8 * t.refs.length));
  const order = k => doc.order[k] && doc.order[k].length === countOf(doc, k) ? doc.order[k].concat(range(doc.order[k].length, countOf(doc, k))) : range(0, countOf(doc, k));
  A.defs = [];
  for (const i of order('Defs')) A.defs[i] = at(doc.defs[i].data.length);
  p = al(p, 4);
  A.bones = [];
  for (const i of order('Bones')) A.bones[i] = at(doc.bones[i].raw.length);
  A.mats = []; A.matDL = [];
  for (const i of order('Materials')) {
    const mt = doc.materials[i];
    p += spread;
    const s = p, dl = al(s + mt.raw.length, 32);
    A.mats[i] = s; A.matDL[i] = dl - s; p = dl + mt.dl.length;
  }
  A.shaders = [];
  for (const i of order('Shaders')) { p = al(p, 32); A.shaders[i] = at(doc.shaders[i].raw.length); }
  A.objs = []; A.objSetup = []; A.objPrim = [];
  for (const i of order('Objects')) {
    const o = doc.objects[i];
    p = al(p + spread, 32);
    const s = p, sAt = al(s + 0x68 + 4 + 2 * o.mtx.length, 32), pAt = al(sAt + o.setup.length, 32);
    A.objs[i] = s; A.objSetup[i] = sAt - s; A.objPrim[i] = pAt - s; p = pAt + o.prim.length;
  }
  A.arr = {};
  for (const k of ARRAYS) { A.arr[k] = []; for (const i of order(k)) { p = al(p + spread, 32); const a = doc.arrays[k][i]; A.arr[k][i] = p; p += a.head.length + a.data.length; } }
  A.str = new Map(); A.strStart = p;
  for (const s of strings) { const c = latin1(s); A.str.set(s, p + 4); p += al(4 + c.length + 1, 4); }
  const size = al(p, opts.endAlign || 128);       // the game's BRRES ends 128-aligned
  const b = new Uint8Array(size);

  // ---- fill
  const S = s => { const v = A.str.get(s); if (v === undefined) throw new Error('string ' + s); return v; };
  const rel32 = (o, f, target) => put32(b, o + f, (target - o) >>> 0);
  b.set(doc.bresHead, 0); put32(b, 8, size); put16(b, 12, A.root);
  // root: "root", size, folder dictionary -> model dictionary -> MDL0
  b.set(latin1('root'), A.root); put32(b, A.root + 4, 8 + 2 * 0x28);
  const d1 = A.root + 8, d2 = d1 + 0x28;
  b.set(dictBytes(d1, [S(doc.folder)], [d2], [doc.folder]), d1);
  b.set(dictBytes(d2, [S(doc.name)], [A.mdl0], [doc.name]), d2);
  // MDL0 header, info, matrix table
  const M = A.mdl0;
  b.set(doc.header, M);
  put32(b, M + 4, A.strStart - M);   // MDL0 size: up to the string table, which belongs to the BRRES
  put32(b, M + 12, (0 - M) >>> 0);
  for (let i = 0; i < SECTIONS.length; i++) put32(b, M + 16 + 4 * i, dicts[SECTIONS[i]] ? (A.dict[SECTIONS[i]] - M) >>> 0 : 0);
  rel32(M, 0x48, S(doc.mdl0Name));
  b.set(doc.info, A.info);
  put32(b, A.info + 4, (M - A.info) >>> 0);
  put32(b, A.info + 0x24, A.mtx - A.info);
  put32(b, A.mtx, doc.mtx.length);
  doc.mtx.forEach((v, i) => put32(b, A.mtx + 4 + 4 * i, v >>> 0));
  // dictionaries
  for (const k of SECTIONS) {
    const ents = dicts[k];
    if (!ents) continue;
    const target = { Defs: i => A.defs[i], Bones: i => A.bones[i], Vertices: i => A.arr.Vertices[i], Normals: i => A.arr.Normals[i],
      Colors: i => A.arr.Colors[i], UVs: i => A.arr.UVs[i], Materials: i => A.mats[i], Shaders: i => A.shaders[i], Objects: i => A.objs[i],
      Textures: i => A.tex[i], Palettes: i => A.pal[i] }[k];
    b.set(dictBytes(A.dict[k], ents.map(e => S(e.name)), ents.map(e => target(e.ref)), ents.map(e => e.name)), A.dict[k]);
  }
  // texture / palette links
  const layerAbs = ([mi, k]) => A.mats[mi] + layerOff(doc.materials[mi]) + LAYER * k;
  for (const [list, offs] of [[doc.textures, A.tex], [doc.palettes, A.pal]]) list.forEach((t, i) => {
    const o = offs[i];
    put32(b, o, t.refs.length);
    t.refs.forEach((r, j) => { rel32(o, 4 + 8 * j, A.mats[r[0]]); rel32(o, 8 + 8 * j, layerAbs(r)); });
  });
  // defs
  doc.defs.forEach((x, i) => b.set(x.data, A.defs[i]));
  // bones
  doc.bones.forEach((bn, i) => {
    const o = A.bones[i];
    b.set(bn.raw, o);
    rel32(o, 4, M); rel32(o, 8, S(bn.name));
    const link = (f, j) => put32(b, o + f, j >= 0 ? (A.bones[j] - o) >>> 0 : 0);
    link(0x5C, bn.parent); link(0x60, bn.child); link(0x64, bn.next); link(0x68, bn.prev);
  });
  // materials
  doc.materials.forEach((mt, i) => {
    const o = A.mats[i];
    b.set(mt.raw, o); b.set(mt.dl, o + A.matDL[i]);
    put32(b, o, A.matDL[i] + mt.dl.length);
    rel32(o, 4, M); rel32(o, 8, S(mt.name));
    put32(b, o + 0x28, mt.shader >= 0 ? (A.shaders[mt.shader] - o) >>> 0 : 0);
    put32(b, o + 0x2C, mt.layers.length);
    put32(b, o + 0x3C, A.matDL[i]);
    const lo = layerOff(mt);
    mt.layers.forEach((L, k) => { const q = o + lo + LAYER * k; rel32(q, 0, S(L.tex)); put32(b, q + 4, L.pal ? (S(L.pal) - q) >>> 0 : 0); });
  });
  // shaders
  doc.shaders.forEach((sh, i) => { b.set(sh.raw, A.shaders[i]); rel32(A.shaders[i], 4, M); });
  // objects
  doc.objects.forEach((ob, i) => {
    const o = A.objs[i];
    b.set(ob.head, o);
    put32(b, o, A.objPrim[i] + ob.prim.length);
    rel32(o, 4, M);
    put32(b, o + 0x18, ob.setup.length); put32(b, o + 0x20, A.objSetup[i] - 0x18);
    put32(b, o + 0x24, ob.prim.length); put32(b, o + 0x2C, A.objPrim[i] - 0x24);
    rel32(o, 0x38, S(ob.name));
    put32(b, o + 0x64, 0x68);
    put32(b, o + 0x68, ob.mtx.length);
    ob.mtx.forEach((v, k) => put16(b, o + 0x6C + 2 * k, v));
    b.set(ob.setup, o + A.objSetup[i]); b.set(ob.prim, o + A.objPrim[i]);
  });
  // vertex arrays
  for (const k of ARRAYS) doc.arrays[k].forEach((a, i) => {
    const o = A.arr[k][i];
    b.set(a.head, o); b.set(a.data, o + a.head.length);
    put32(b, o, a.head.length + a.data.length);
    rel32(o, 4, M); put32(b, o + 8, a.head.length); rel32(o, 0xC, S(a.name));
  });
  // strings
  for (const s of strings) { const c = latin1(s), o = A.str.get(s); put32(b, o - 4, c.length); b.set(c, o); }

  // ---- the wrapper: texture path table, counts, BRRES offset / size
  let head = doc.head;
  const tableNeed = 8 * doc.texPaths.length + doc.texPaths.reduce((n, s) => n + ((s.length + 4) & ~3), 0);
  const samePaths = head.length > 0x160 && be32(head, 0x0C) === doc.texPaths.length && doc.texPaths.every((s, i) => cstr(head, be32(head, doc.texTable + 8 * i + 4)) === s);
  if (!samePaths) {
    const start = doc.texTable < head.length ? doc.texTable : head.length;
    let tabAt = start;
    if (start + tableNeed > head.length) {
      const nh = new Uint8Array(al(start + tableNeed, 32)); nh.set(head.subarray(0, Math.min(head.length, nh.length))); head = nh;
    } else head = head.slice();
    head.fill(0, tabAt, head.length);
    let sp = tabAt + 8 * doc.texPaths.length;
    doc.texPaths.forEach((s, i) => { put32(head, tabAt + 8 * i, 0); put32(head, tabAt + 8 * i + 4, sp); head.set(latin1(s), sp); sp += (s.length + 4) & ~3; });
    put32(head, 0x0C, doc.texPaths.length); put32(head, 0x148, tabAt);
  }
  const bresAt = al(head.length, 32), out = new Uint8Array(bresAt + size);
  out.set(head); out.set(b, bresAt);
  put32(out, 0x154, bresAt); put32(out, 0x15C, size);
  put32(out, 0x08, doc.materials.length);
  // how many solid and see-through draws there are: the game makes room for that many when the model fades, and writes
  // all of them (in every one of the disc's models the two counts are exactly these)
  for (const [at, list] of [[0x28, 'DrawOpa'], [0x2C, 'DrawXlu']]) {
    const d = (doc.defs.find(x => x.name === list) || { data: [1] }).data;
    let n = 0;
    while (d[8 * n] === 4) n++;
    put32(out, at, n);
  }
  return out;
}

const range = (a, b) => { const r = []; for (let i = a; i < b; i++) r.push(i); return r; };
function countOf(doc, k) {
  if (k === 'Defs') return doc.defs.length;
  if (k === 'Bones') return doc.bones.length;
  if (k === 'Materials') return doc.materials.length;
  if (k === 'Shaders') return doc.shaders.length;
  if (k === 'Objects') return doc.objects.length;
  return doc.arrays[k].length;
}
/** a material's layer table offset (+0x30) */
export const layerOff = mt => s32(mt.raw, 0x30);
/** [{name, ref}] per section, in dictionary order */
function sectionDicts(doc) {
  const D = {};
  const put = (k, list) => { if (list.length) D[k] = list; };
  put('Defs', doc.defs.map((x, i) => ({ name: x.name, ref: i })));
  put('Bones', doc.bones.map((x, i) => ({ name: x.name, ref: i })));
  for (const k of ARRAYS) put(k, doc.arrays[k].map((x, i) => ({ name: x.name, ref: i })));
  put('Materials', doc.materials.map((x, i) => ({ name: x.name, ref: i })));
  put('Shaders', doc.shaderNames.map(x => ({ name: x.name, ref: x.block })));
  put('Objects', doc.objects.map((x, i) => ({ name: x.name, ref: i })));
  put('Textures', doc.textures.map((x, i) => ({ name: x.name, ref: i })));
  put('Palettes', doc.palettes.map((x, i) => ({ name: x.name, ref: i })));
  return D;
}
function dictBytes(at, nameAbs, dataAbs, names) {
  const tree = dictTree(names.map(latin1)), n = names.length, out = new Uint8Array(8 + 16 * (n + 1));
  put32(out, 0, out.length); put32(out, 4, n);
  tree.forEach(([bit, l, r], i) => {
    const o = 8 + 16 * i;
    put16(out, o, bit); put16(out, o + 4, l); put16(out, o + 6, r);
    if (i) { put32(out, o + 8, (nameAbs[i - 1] - at) >>> 0); put32(out, o + 12, (dataAbs[i - 1] - at) >>> 0); }
  });
  return out;
}
