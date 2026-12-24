// Edits on an MDL0 document (mdl0doc.js): new meshes (rigid on a joint or skinned to the skeleton), material clones,
// hiding / removing / replacing parts, new texture paths. Everything here works on the document; writeModel() lays
// it out. Rules learnt from the Fuma wings (Dolphin-proven, D:\basara_scratch\battle_subs\fuma_wings):
//   - a draw batch loads at most 10 matrices: position at XF 12*s (cmd 0x20), normal at 0x400 + 9*s (0x28), texture
//     at 0x78 + 12*s (0x30); a vertex then carries PNMTXIDX 3*s and texture matrix indices 30 + 3*s;
//   - a vertex on a bone's own matrix is stored in that bone's space (inverse bind), on an envelope in model space;
//   - envelopes are NodeMix op 3 (matrix id, [bone matrix id, weight]); every bone in one needs an op 5 (its matrix
//     id -> bone); new matrix ids go at the end of the matrix table (-1 = envelope) and numViewMtx covers them;
//   - GX front faces wind clockwise: a glTF / three.js triangle (a, b, c) is written (a, c, b);
//   - single-matrix objects (weapons) have no matrix indices: their vertices are in that bone's space.
import { be16, be32, s32, s16, f32, put16, put32, putf32, latin1 } from './bin.js';
import { layerOff, ARRAYS } from './mdl0doc.js';
import { parseGX, colourStage } from './gx.js';

const MAX_SLOTS = 10;
const m34 = (r, o) => { const m = new Float64Array(12); for (let k = 0; k < 12; k++) m[k] = f32(r, o + 4 * k); return m; };
const xf = (m, x, y, z) => [m[0] * x + m[1] * y + m[2] * z + m[3], m[4] * x + m[5] * y + m[6] * z + m[7], m[8] * x + m[9] * y + m[10] * z + m[11]];
const xfn = (m, x, y, z) => { const a = m[0] * x + m[1] * y + m[2] * z, b = m[4] * x + m[5] * y + m[6] * z, c = m[8] * x + m[9] * y + m[10] * z, l = Math.hypot(a, b, c) || 1; return [a / l, b / l, c / l]; };

// ------------------------------------------------------------------------------------------------ reading helpers
/** bones: [{name, i (document order), index (MDL0 index), mtx (matrix id), parent (document order), bind, inv}] */
export function boneTable(doc) {
  return doc.bones.map((b, i) => ({ name: b.name, i, index: be32(b.raw, 0x0C), mtx: be32(b.raw, 0x10), flags: be32(b.raw, 0x14),
    parent: b.parent, bind: m34(b.raw, 0x70), inv: m34(b.raw, 0xA0) }));
}
const defIndex = (doc, name) => doc.defs.findIndex(x => x.name === name);
/** NodeMix: {ops: [{op: 5, mtx, bone} | {op: 3, mtx, w: [[mtx, weight]]}]} */
export function readMix(doc) {
  const i = defIndex(doc, 'NodeMix'), ops = [];
  if (i < 0) return { ops };
  const d = doc.defs[i].data;
  for (let p = 0; d[p] !== 1;) {
    if (d[p] === 5) { ops.push({ op: 5, mtx: be16(d, p + 1), bone: be16(d, p + 3) }); p += 5; }
    else if (d[p] === 3) {
      const n = d[p + 3], w = [];
      for (let k = 0; k < n; k++) w.push([be16(d, p + 4 + 6 * k), f32(d, p + 6 + 6 * k)]);
      ops.push({ op: 3, mtx: be16(d, p + 1), w }); p += 4 + 6 * n;
    } else throw new Error('NodeMix op ' + d[p]);
  }
  return { ops };
}
export function writeMix(doc, mix) {
  let n = 1;
  for (const o of mix.ops) n += o.op === 5 ? 5 : 4 + 6 * o.w.length;
  const d = new Uint8Array(n);
  let p = 0;
  for (const o of mix.ops) {
    if (o.op === 5) { d[p] = 5; put16(d, p + 1, o.mtx); put16(d, p + 3, o.bone); p += 5; continue; }
    d[p] = 3; put16(d, p + 1, o.mtx); d[p + 3] = o.w.length;
    o.w.forEach(([m, w], k) => { put16(d, p + 4 + 6 * k, m); putf32(d, p + 6 + 6 * k, w); });
    p += 4 + 6 * o.w.length;
  }
  d[p] = 1;
  setDef(doc, 'NodeMix', d);
}
/**
 * The envelopes (blends of bones) of a model, looked up by what they blend. w: [[bone matrix, weight]] sorted by the
 * matrix, summing to 1. idFor() gives the matrix number of one, new when the model has none like it: in a place of
 * `free` (numbers nothing uses any more) or at the end. Bones a new one needs are computed before every envelope.
 */
export class Envelopes {
  constructor(doc, bones = boneTable(doc)) {
    this.doc = doc; this.bones = bones; this.mix = readMix(doc); this.made = 0; this.free = [];
    this.byKey = new Map();
    for (const o of this.mix.ops) if (o.op === 3) this.byKey.set(this.key(o.w.slice().sort((a, b) => a[0] - b[0])), o.mtx);
    this.op5 = new Set(this.mix.ops.filter(o => o.op === 5).map(o => o.mtx));
  }
  key(w) { return w.map(([m, x]) => `${m}:${x.toFixed(3)}`).join('|'); }
  find(w) { return this.byKey.get(this.key(w)); }
  idFor(w) {
    const key = this.key(w);
    let id = this.byKey.get(key);
    if (id !== undefined) { const f = this.free.indexOf(id); if (f >= 0) this.free.splice(f, 1); return id; }
    const { doc, mix } = this;
    if (this.free.length) {
      id = this.free.shift();
      const o = mix.ops.find(x => x.op === 3 && x.mtx === id);
      for (const [k, v] of this.byKey) if (v === id) this.byKey.delete(k);
      o.w = w;
    } else { id = doc.mtx.length; doc.mtx.push(-1); mix.ops.push({ op: 3, mtx: id, w }); }
    this.byKey.set(key, id); this.made++;
    for (const [m] of w) if (!this.op5.has(m)) {
      const at = mix.ops.findIndex(o => o.op === 3);
      mix.ops.splice(at < 0 ? mix.ops.length : at, 0, { op: 5, mtx: m, bone: this.bones.find(x => x.mtx === m).index });
      this.op5.add(m);
    }
    return id;
  }
  /** into the document, with room for matrix numbers up to `top` */
  save(top = -1) { if (this.made) writeMix(this.doc, this.mix); if (top >= be32(this.doc.info, 0x1C)) put32(this.doc.info, 0x1C, this.doc.mtx.length); }
}
function setDef(doc, name, data) {
  const i = defIndex(doc, name);
  if (i >= 0) doc.defs[i].data = data;
  else doc.defs.push({ name, data });
}
/** draws: [{list: 'DrawOpa' | 'DrawXlu', mat, obj, bone, prio}] in list order */
export function readDraws(doc) {
  const out = [];
  for (const list of ['DrawOpa', 'DrawXlu']) {
    const i = defIndex(doc, list);
    if (i < 0) continue;
    const d = doc.defs[i].data;
    for (let p = 0; d[p] === 4; p += 8) out.push({ list, mat: be16(d, p + 1), obj: be16(d, p + 3), bone: be16(d, p + 5), prio: d[p + 7] });
  }
  return out;
}
export function writeDraws(doc, draws) {
  for (const list of ['DrawOpa', 'DrawXlu']) {
    const ds = draws.filter(x => x.list === list), i = defIndex(doc, list);
    if (!ds.length) { if (i >= 0) { doc.defs.splice(i, 1); if (doc.order.Defs) doc.order.Defs = null; } continue; }
    const d = new Uint8Array(8 * ds.length + 1);
    ds.forEach((x, k) => { d[8 * k] = 4; put16(d, 8 * k + 1, x.mat); put16(d, 8 * k + 3, x.obj); put16(d, 8 * k + 5, x.bone); d[8 * k + 7] = x.prio; });
    d[d.length - 1] = 1;
    setDef(doc, list, d);
  }
}
const objIndex = o => be32(o.head, 0x3C);
const matIndex = m => be32(m.raw, 0x0C);
const arrIndex = a => be32(a.head, 0x10);
/** the vertex attribute layout of an object's display list: [[name, size]] (CP VCD order) */
export function vtxLayout(o) {
  const lo = be32(o.head, 0x0C), hi = be32(o.head, 0x10), out = [];
  if (lo & 1) out.push(['pnmtx', 1]);
  for (let t = 0; t < 8; t++) if ((lo >> (1 + t)) & 1) out.push(['texmtx' + t, 1]);
  for (const [nm, sh] of [['pos', 9], ['nrm', 11], ['clr0', 13], ['clr1', 15]]) { const t = (lo >> sh) & 3; if (t) out.push([nm, t === 3 ? 2 : 1]); }
  for (let t = 0; t < 8; t++) { const ty = (hi >> (2 * t)) & 3; if (ty) out.push(['uv' + t, ty === 3 ? 2 : 1]); }
  return out;
}

// ------------------------------------------------------------------------------------------------ texture links, counts
/** the Textures / Palettes dictionaries from the materials' layers (the game's files have exactly these) */
export function relinkTextures(doc) {
  const T = new Map(), P = new Map();
  doc.materials.forEach((mt, i) => mt.layers.forEach((L, k) => {
    if (!T.has(L.tex)) T.set(L.tex, []);
    T.get(L.tex).push([i, k]);
    if (L.pal) { if (!P.has(L.pal)) P.set(L.pal, []); P.get(L.pal).push([i, k]); }
  }));
  const sorted = m => [...m.keys()].sort((a, b) => (a < b ? -1 : a > b ? 1 : 0)).map(name => ({ name, refs: m.get(name) }));
  doc.textures = sorted(T); doc.palettes = sorted(P);
}
/** MDL0 info vertex / face totals from the objects */
function recount(doc) {
  let v = 0, f = 0;
  for (const o of doc.objects) { v += be32(o.head, 0x40); f += be32(o.head, 0x44); }
  put32(doc.info, 0x10, v); put32(doc.info, 0x14, f);
}
/** grow the MDL0 info box and the DMR bounds (+0x160 sphere, +0x170 / +0x180 box) to hold model-space points */
export function growBounds(doc, min, max) {
  const I = doc.info;
  const lo = [0, 1, 2].map(k => Math.min(f32(I, 0x28 + 4 * k), min[k])), hi = [0, 1, 2].map(k => Math.max(f32(I, 0x34 + 4 * k), max[k]));
  lo.forEach((v, k) => putf32(I, 0x28 + 4 * k, v)); hi.forEach((v, k) => putf32(I, 0x34 + 4 * k, v));
  const H = doc.head = doc.head.slice();
  const blo = [0, 1, 2].map(k => Math.min(f32(H, 0x170 + 4 * k), min[k])), bhi = [0, 1, 2].map(k => Math.max(f32(H, 0x180 + 4 * k), max[k]));
  const c = [0, 1, 2].map(k => (blo[k] + bhi[k]) / 2), r = Math.hypot(...[0, 1, 2].map(k => bhi[k] - blo[k])) / 2;
  if (r > f32(H, 0x16C) || [0, 1, 2].some(k => blo[k] < f32(H, 0x170 + 4 * k) || bhi[k] > f32(H, 0x180 + 4 * k))) {
    c.forEach((v, k) => putf32(H, 0x160 + 4 * k, v)); putf32(H, 0x16C, Math.max(r, f32(H, 0x16C)));
    blo.forEach((v, k) => putf32(H, 0x170 + 4 * k, v)); bhi.forEach((v, k) => putf32(H, 0x180 + 4 * k, v));
  }
}

/** add an ARC texture path to the wrapper's table (texture binding: path -> TEX member -> its TEX0 name = layer name) */
export function addTexturePath(doc, path) { if (!doc.texPaths.includes(path)) doc.texPaths = doc.texPaths.concat([path]); }

// ------------------------------------------------------------------------------------------------ materials
// stage 0: texture x light; stage 1: x (1 + light alpha), then x2 as the game's own last stage (METAL / ALPHA / skin
// materials: (_BM x light + shine) x (1 + light alpha) x 2) for its half-bright textures, or x1 (bright2x: false) for a
// texture exposed for a plain viewer. x2 is the default for new textures too: the studio exports the game's _BM as the
// part's texture, and a repaint of it at x1 came out about half as bright as the parts around it (the Kasuga headband)
const BASIC_TEV = { c0: 0x08f8af, c1: 0x18f0b0, c1x1: 0x08f0b0, a0: 0x08ffc0, a1: 0x081ff0 };
/**
 * Clone material `src` (document index). opts: name; layer: the layer index that gets `tex` (a texture name);
 * noEnv: the clone's TEV becomes "colour texture x light" (no sphere-map chrome, no mask), x2 as the game's materials
 * (default) or x1 with bright2x: false; alphaTest: alpha >= 128 passes (late Z); cull: 0 none / 2 back.
 * Returns the new material's document index.
 */
export function cloneMaterial(doc, src, opts = {}) {
  const s = doc.materials[src];
  if (!s) throw new Error('material tidak ada');
  const name = uniqueName(opts.name || s.name + '_acc', doc.materials.map(m => m.name));
  const raw = s.raw.slice(), dl = s.dl.slice();
  put32(raw, 0x0C, Math.max(-1, ...doc.materials.map(matIndex)) + 1);
  const layers = s.layers.map(L => ({ ...L }));
  const colour = opts.layer ?? colourLayer(doc, src);
  if (opts.tex) layers[colour] = { tex: opts.tex, pal: null };
  let shader = s.shader;
  if (opts.noEnv) {
    const gx = parseGX(materialBytes(doc, src), 0);
    const map = be32(raw, layerOff(s) + 0x34 * colour + 0x10);
    const st = gx && gx.stages.find(x => x.tex && x.map === map);
    const coord = st ? st.coord : 0;
    const sh = doc.shaders[s.shader].raw.slice();
    basicShader(sh, map, coord, opts.bright2x !== false);
    put32(sh, 0x08, doc.shaders.length);
    doc.shaders.push({ raw: sh });
    shader = doc.shaders.length - 1;
    doc.shaderNames.push({ name, block: shader });
    raw[0x16] = 2;
  }
  if (opts.alphaTest) { setBP(dl, 0xF3, 0x3E0080); raw[0x1C] = 0; }
  if (opts.cull !== undefined) put32(raw, 0x18, opts.cull);
  doc.materials.push({ name, raw, dl, shader, layers });
  relinkTextures(doc);
  return doc.materials.length - 1;
}
/**
 * the layer that carries the colour: the texture of the TEV stage that adds it to the output (gx.js colourStage: the
 * _BM of the game's METAL / ALPHA materials, not the _MM that only masks the sphere map), else a _BM / _MM, else 0
 */
export function colourLayer(doc, mi) {
  const mt = doc.materials[mi], gx = parseGX(materialBytes(doc, mi), 0);
  const lo = layerOff(mt), mapOf = k => be32(mt.raw, lo + 0x34 * k + 0x10);
  const st = colourStage(gx);
  if (st >= 0) { const k = mt.layers.findIndex((_, i) => mapOf(i) === gx.stages[st].map); if (k >= 0) return k; }
  const k = mt.layers.findIndex(L => /_BM\d*$/i.test(L.tex));
  return k >= 0 ? k : Math.max(0, mt.layers.findIndex(L => /_MM\d*$/i.test(L.tex)));
}
/** the material's bytes as one block (raw + DL right after, as parseGX expects: DL at +0x3C) with its shader at +0x28 */
function materialBytes(doc, mi) {
  const mt = doc.materials[mi], dlAt = (mt.raw.length + 31) & ~31, sh = mt.shader >= 0 ? doc.shaders[mt.shader].raw : null;
  const b = new Uint8Array(dlAt + mt.dl.length + (sh ? sh.length : 0));
  b.set(mt.raw); b.set(mt.dl, dlAt);
  put32(b, 0, dlAt + mt.dl.length); put32(b, 0x3C, dlAt);
  if (sh) { b.set(sh, dlAt + mt.dl.length); put32(b, 0x28, dlAt + mt.dl.length); } else put32(b, 0x28, 0);
  return b;
}
/**
 * rewrite a shader block (0x200) to two stages: stage 0 = texture (map, coord) x light channel 0, stage 1 = x2.
 * +0x10 is the texture map of each texture coordinate (ResTev texCoordToTexMapID, 0xFF = unused): the game sets the
 * coordinate's scale (GX SU_SSIZE / SU_TSIZE) from that map's size. Its slot is the coordinate's, not the stage's: a
 * coordinate left at 0xFF keeps the scale of whatever was drawn before, and the texture is sampled at UV x (that
 * size / its own size), the Kasuga bunny suit bug (D:\basara_scratch\modtool\kasuga_bunny).
 */
function basicShader(sh, map, coord, x2 = true) {
  const out = new Uint8Array(sh.length);
  out.set(sh.subarray(0, 0x20));
  out[0x0C] = 2;
  out.fill(0xFF, 0x10, 0x18); out[0x10 + coord] = map;
  // keep the swap tables (the writes before BP 0x27), then one stage pair
  let p = 0x20, q = 0x20;
  while (p < sh.length && !(sh[p] === 0x61 && sh[p + 1] === 0x27)) {
    if (sh[p] === 0x61) { out.set(sh.subarray(p, p + 5), q); q += 5; p += 5; } else p++;
  }
  const bp = (r, v) => { out[q] = 0x61; out[q + 1] = r; out[q + 2] = v >> 16; out[q + 3] = v >> 8; out[q + 4] = v; q += 5; };
  bp(0x27, 0xFFFFFF);
  bp(0xFE, 0xFFFFF0); bp(0xF6, 0);
  bp(0x28, (0x03F << 12) | (0 << 7) | (1 << 6) | (coord << 3) | map);
  bp(0xC0, BASIC_TEV.c0); bp(0xC2, x2 ? BASIC_TEV.c1 : BASIC_TEV.c1x1); bp(0xC1, BASIC_TEV.a0); bp(0xC3, BASIC_TEV.a1);
  bp(0x10, 0); bp(0x11, 0);
  sh.set(out);
}
/** set a BP register in a material display list (the first write of it; a masked write gets the full mask) */
function setBP(dl, reg, val) {
  for (let p = 0; p + 5 <= dl.length;) {
    if (dl[p] === 0x61 && dl[p + 1] === reg) { dl[p + 2] = val >> 16; dl[p + 3] = val >> 8; dl[p + 4] = val; return; }
    p += dl[p] === 0x61 ? 5 : dl[p] === 0x10 ? 5 + 4 * (be16(dl, p + 1) + 1) : 1;
  }
  throw new Error('register BP ' + reg.toString(16) + ' tidak ada di material');
}
function uniqueName(base, taken) {
  let n = base.slice(0, 48), k = 1;
  while (taken.includes(n)) n = `${base.slice(0, 44)}_${k++}`;
  return n;
}

// ------------------------------------------------------------------------------------------------ meshes
/**
 * Add a mesh as a new object. mesh: {pos Float32Array (model space, bind pose), nrm?, uv?, col? (RGBA 0..1),
 * index Uint32Array (triangles, counter-clockwise front as glTF / three.js), and either bone (rigid: a document bone
 * index) or joints Uint16Array + weights Float32Array (4 per vertex, document bone indices)}.
 * opts: {name, material (document index), maxInfluences (1..4, default 4), doubleSided, visBone (MDL0 bone index of
 * the draw entry; default: the largest drawn object's), refObject (object whose vertex format to follow)}.
 * Returns a report {object, tris, verts, batches, slotsMax, envelopesNew, numViewMtx, warnings}.
 */
export function addMesh(doc, mesh, opts = {}) {
  const bones = boneTable(doc), warnings = [];
  const draws = readDraws(doc);
  const mi = opts.material;
  if (!doc.materials[mi]) throw new Error('material tidak ada');
  // the object whose vertex format (matrix indices) to follow: one drawn with this material (or its source)
  // a character model draws with per-vertex matrices; a model whose objects all sit on one matrix (weapons) does too
  // (opts.ref: an object record taken before its parts were removed, e.g. when every part is replaced)
  const multi = opts.ref ? vtxLayout(opts.ref).some(([n]) => n === 'pnmtx') : doc.objects.some(o => vtxLayout(o).some(([n]) => n === 'pnmtx'));
  const ref = opts.ref || doc.objects[opts.refObject ?? refObjectFor(doc, draws, mi, opts.cloneOf, multi)];
  if (!ref) throw new Error('model tanpa objek acuan');
  const single = !multi;
  // texture matrix indices for the texcoords the material generates from the normal (sphere maps): as the game's objects
  // (an object drawn with this material, or with the one it was cloned from, shows exactly which: UV-scroll
  // materials use one on a UV texcoord too)
  const refDrawn = opts.refDrawn ?? draws.some(x => x.obj === objIndex(ref) && [mi, opts.cloneOf].some(i => i !== undefined && i !== null && doc.materials[i] && x.mat === matIndex(doc.materials[i])));
  const texmtx = !multi ? [] : refDrawn ? vtxLayout(ref).filter(([n]) => n.startsWith('texmtx')).map(([n]) => +n.slice(6)) : envTexgens(doc, mi);
  // ---- triangles (optionally both sides) and per-vertex matrix sets
  let index = mesh.index, nv = mesh.pos.length / 3;
  const nrm0 = mesh.nrm || computeNormals(mesh.pos, index);
  let pos = mesh.pos, nrm = nrm0, uv = mesh.uv || null, col = mesh.col || null, joints = mesh.joints, weights = mesh.weights;
  // a material lit from the vertex colour (the game's hair: light channel 0 material colour = vertex) gets white ones
  // when the mesh has none: a vertex without colour reads whatever the GPU last had (Dolphin: white, the Wii: undefined)
  if (!col && vertexColourLit(doc, mi)) col = new Float32Array(nv * 4).fill(1);
  if (opts.doubleSided) {
    const dup = (a, n, neg) => { const o = new Float32Array(a.length * 2); o.set(a); for (let i = 0; i < a.length; i++) o[a.length + i] = neg ? -a[i] : a[i]; return o; };
    pos = dup(pos); nrm = dup(nrm, 3, true); if (uv) uv = dup(uv); if (col) col = dup(col);
    if (joints) { const j = new Uint16Array(joints.length * 2); j.set(joints); j.set(joints, joints.length); joints = j; weights = dup(weights); }
    const idx = new Uint32Array(index.length * 2);
    idx.set(index);
    for (let t = 0; t < index.length; t += 3) { idx[index.length + t] = index[t] + nv; idx[index.length + t + 1] = index[t + 2] + nv; idx[index.length + t + 2] = index[t + 1] + nv; }
    index = idx; nv *= 2;
  }
  // ---- the matrix of every vertex: a bone's own matrix, or an envelope (existing or new)
  const maxInf = Math.max(1, Math.min(4, opts.maxInfluences || 4));
  const env = new Envelopes(doc, bones), mix = env.mix;
  const vMtx = new Int32Array(nv);
  let rigidBone = -1;
  if (single) {
    rigidBone = mesh.bone ?? (joints ? joints[0] : bones.findIndex(b => b.mtx === s32(ref.head, 0x08)));
    vMtx.fill(bones[rigidBone] ? bones[rigidBone].mtx : s32(ref.head, 0x08));
    if (joints && new Set(Array.from({ length: nv }, (_, v) => joints[4 * v])).size > 1) warnings.push('Objek ini hanya bisa ikut satu tulang: semua titik dipasang ke ' + bones[rigidBone].name + '.');
  } else for (let v = 0; v < nv; v++) {
    let inf;
    if (joints) {
      inf = [];
      for (let k = 0; k < 4; k++) if (weights[4 * v + k] > 0.001) inf.push([joints[4 * v + k], weights[4 * v + k]]);
      inf.sort((a, b) => b[1] - a[1]);
      if (inf.length > maxInf) inf = inf.slice(0, maxInf);
      if (!inf.length) inf = [[mesh.bone ?? 0, 1]];
    } else inf = [[mesh.bone ?? 0, 1]];
    // weights to 1/100, summing to 1 (the game's envelopes use steps like 0.05)
    const sum = inf.reduce((s, x) => s + x[1], 0);
    let q = inf.map(([b, w]) => [b, Math.round(w / sum * 100)]).filter(x => x[1] > 0);
    if (!q.length) q = [[inf[0][0], 100]];
    const tot = q.reduce((s, x) => s + x[1], 0);
    q[0][1] += 100 - tot;
    if (q.length === 1) { vMtx[v] = bones[q[0][0]].mtx; continue; }
    vMtx[v] = env.idFor(q.map(([b, x]) => [bones[b].mtx, x / 100]).sort((a, b) => a[0] - b[0]));
  }
  const envNew = env.made;
  if (envNew) writeMix(doc, mix);
  // ---- positions / normals in the space of their matrix
  const isEnv = new Set(mix.ops.filter(o => o.op === 3).map(o => o.mtx));
  const boneOfMtx = new Map(bones.map(b => [b.mtx, b]));
  const P = new Float32Array(nv * 3), N = new Float32Array(nv * 3);
  const min = [1e9, 1e9, 1e9], max = [-1e9, -1e9, -1e9];
  for (let v = 0; v < nv; v++) {
    let p = [pos[3 * v], pos[3 * v + 1], pos[3 * v + 2]], n = [nrm[3 * v], nrm[3 * v + 1], nrm[3 * v + 2]];
    for (let k = 0; k < 3; k++) { min[k] = Math.min(min[k], p[k]); max[k] = Math.max(max[k], p[k]); }
    if (!isEnv.has(vMtx[v])) { const b = boneOfMtx.get(vMtx[v]); if (b) { p = xf(b.inv, ...p); n = xfn(b.inv, ...n); } }
    P.set(p, 3 * v); N.set(n, 3 * v);
  }
  // ---- batches of at most 10 matrices (greedy over triangles sorted by their first matrix)
  const tris = [];
  for (let t = 0; t < index.length; t += 3) tris.push([index[t], index[t + 1], index[t + 2]]);
  tris.sort((a, b) => vMtx[a[0]] - vMtx[b[0]]);
  const batches = [];
  let cur = null;
  for (const tri of tris) {
    const ms = new Set(tri.map(v => vMtx[v]));
    if (!cur || [...ms].filter(m => !cur.slots.includes(m)).length + cur.slots.length > MAX_SLOTS) { cur = { slots: [], tris: [] }; batches.push(cur); }
    for (const m of ms) if (!cur.slots.includes(m)) cur.slots.push(m);
    cur.tris.push(tri);
  }
  if (single) batches.forEach(b => { b.slots = [vMtx[0]]; });
  // ---- vertex arrays
  if (nv > 65535) throw new Error(`terlalu banyak titik (${nv}); maksimal 65535 per objek`);
  const name = uniqueName(opts.name || 'acc', doc.objects.map(o => o.name));
  const arrName = `${name}__${doc.materials[mi].name}`;
  const posA = newArray(doc, 'Vertices', arrName, P, 3, { minmax: true, forceFrac: null });
  const nrmA = newArray(doc, 'Normals', arrName, N, 3, { normal: true });
  // glTF and GX both put UV (0, 0) at the top-left texel: no flip
  const uvA = uv ? newArray(doc, 'UVs', `#${doc.arrays.UVs.length}`, uv, 2, { minmax: true }) : null;
  const clrA = col ? newColorArray(doc, arrName, col) : null;
  if (!uv) warnings.push('Model tidak punya UV: tekstur akan tampil satu warna.');
  // ---- display list
  const hasPn = !single, nTex = texmtx.length;
  const attrs = [];
  if (hasPn) attrs.push('pnmtx');
  for (const t of texmtx) attrs.push('texmtx' + t);
  attrs.push('pos', 'nrm');
  if (clrA) attrs.push('clr0');
  if (uvA) attrs.push('uv0');
  const vsz = attrs.reduce((n, a) => n + (a.includes('mtx') ? 1 : 2), 0);
  const parts = [];
  let nVtx = 0, nTri = 0, slotsMax = 0;
  for (const b of batches) {
    slotsMax = Math.max(slotsMax, b.slots.length);
    if (hasPn) {
      const loads = [];
      if (nTex) b.slots.forEach((m, s) => loads.push([0x30, m, 0xB000 | (0x78 + 12 * s)]));
      b.slots.forEach((m, s) => loads.push([0x20, m, 0xB000 | (12 * s)]));
      b.slots.forEach((m, s) => loads.push([0x28, m, 0x8000 | (0x400 + 9 * s)]));
      const L = new Uint8Array(5 * loads.length);
      loads.forEach(([op, m, a], k) => { L[5 * k] = op; put16(L, 5 * k + 1, m); put16(L, 5 * k + 3, a); });
      parts.push(L);
    }
    for (let i = 0; i < b.tris.length; i += 21000) {
      const chunk = b.tris.slice(i, i + 21000), B = new Uint8Array(3 + chunk.length * 3 * vsz);
      B[0] = 0x90; put16(B, 1, chunk.length * 3);
      let o = 3;
      for (const t of chunk) for (const v of [t[0], t[2], t[1]]) {     // glTF (a, b, c) -> GX clockwise (a, c, b)
        const s = hasPn ? b.slots.indexOf(vMtx[v]) : 0;
        for (const at of attrs) {
          if (at === 'pnmtx') B[o++] = 3 * s;
          else if (at.startsWith('texmtx')) B[o++] = 30 + 3 * s;
          else { put16(B, o, v); o += 2; }
        }
      }
      parts.push(B); nVtx += chunk.length * 3; nTri += chunk.length;
    }
  }
  const dlLen = parts.reduce((n, x) => n + x.length, 0), prim = new Uint8Array((dlLen + 31) & ~31);
  let o = 0;
  for (const x of parts) { prim.set(x, o); o += x.length; }
  // ---- the object: header, matrix list, setup display list
  const vcdLo = (hasPn ? 1 : 0) | texmtx.reduce((v, t) => v | (1 << (1 + t)), 0) | (3 << 9) | (3 << 11) | (clrA ? 3 << 13 : 0);
  const vcdHi = uvA ? 3 : 0;
  const xfSpec = (clrA ? 1 : 0) | (1 << 2) | ((uvA ? 1 : 0) << 4);
  const flags = (hasPn ? 1 : 0) | texmtx.reduce((v, t) => v | (1 << (1 + t)), 0) | (1 << 9) | (1 << 10) | (clrA ? 1 << 11 : 0) | (uvA ? 1 << 13 : 0);
  const head = ref.head.slice();
  put32(head, 0x08, single ? vMtx[0] >>> 0 : 0xFFFFFFFF);
  put32(head, 0x0C, vcdLo); put32(head, 0x10, vcdHi); put32(head, 0x14, xfSpec); put32(head, 0x30, flags);
  put32(head, 0x3C, Math.max(-1, ...doc.objects.map(objIndex)) + 1);
  put32(head, 0x24, prim.length); put32(head, 0x28, prim.length);   // primitive list buffer and size
  put32(head, 0x40, nVtx); put32(head, 0x44, nTri);
  put16(head, 0x48, arrIndex(posA)); put16(head, 0x4A, arrIndex(nrmA)); put16(head, 0x4C, clrA ? arrIndex(clrA) : 0xFFFF); put16(head, 0x4E, 0xFFFF);
  put16(head, 0x50, uvA ? arrIndex(uvA) : 0xFFFF);
  for (let k = 0x52; k < 0x64; k += 2) put16(head, k, 0xFFFF);
  const setup = setupDL(ref.setup, vcdLo, vcdHi, xfSpec, { posFrac: posA.frac, uvFmt: uvA ? uvA.type : 3, uvFrac: uvA ? uvA.frac : 0, colour: !!clrA });
  const mtxList = single ? [] : [...new Set(batches.flatMap(b => b.slots))].sort((a, b) => a - b);
  doc.objects.push({ name, head, mtx: mtxList, setup, prim });
  const newObj = doc.objects.length - 1;
  // ---- draw entry, matrices, totals, bounds
  const mat = doc.materials[mi], xlu = (be32(mat.raw, 0x10) & 0x80000000) !== 0;
  const visBone = opts.visBone ?? defaultVisBone(doc, draws);
  draws.push({ list: xlu ? 'DrawXlu' : 'DrawOpa', mat: matIndex(mat), obj: objIndex(doc.objects[newObj]), bone: visBone, prio: 0 });
  writeDraws(doc, draws);
  const maxId = Math.max(...batches.flatMap(b => b.slots));
  if (maxId >= be32(doc.info, 0x1C)) put32(doc.info, 0x1C, doc.mtx.length);
  recount(doc);
  growBounds(doc, min, max);
  return { object: newObj, name, tris: nTri, verts: nv, batches: batches.length, slotsMax, envelopesNew: envNew, numViewMtx: be32(doc.info, 0x1C), warnings, single, rigidBone };
}
function refObjectFor(doc, draws, mi, cloneOf, multi) {
  const fits = o => vtxLayout(o).some(([n]) => n === 'pnmtx') === multi;
  const want = [mi, cloneOf].filter(x => x !== undefined && x !== null).map(i => matIndex(doc.materials[i]));
  for (const w of want) for (const d of draws.filter(x => x.mat === w)) {
    const k = doc.objects.findIndex(o => objIndex(o) === d.obj && fits(o));
    if (k >= 0) return k;
  }
  // the largest object of the same kind
  let best = -1;
  doc.objects.forEach((o, i) => { if (fits(o) && (best < 0 || be32(o.head, 0x44) > be32(doc.objects[best].head, 0x44))) best = i; });
  return Math.max(0, best);
}
/** whether a material's light channel 0 takes its material colour or alpha from the vertex colour */
export function vertexColourLit(doc, mi) {
  const gx = parseGX(materialBytes(doc, mi), 0), ch = gx && gx.chans[0];
  return !!ch && ((ch.ctrlC & 1) !== 0 || (ch.ctrlA & 1) !== 0);
}
/** the texgens of a material that come from the normal (sphere maps): they need a texture matrix index per vertex */
export function envTexgens(doc, mi) {
  const gx = parseGX(materialBytes(doc, mi), 0);
  if (!gx) return [];
  return gx.texgens.map((t, i) => (t.src === 1 || t.src === 3 || t.src === 4 ? i : -1)).filter(i => i >= 0);
}
function defaultVisBone(doc, draws) {
  let best = null;
  for (const d of draws) { const o = doc.objects.find(x => objIndex(x) === d.obj); if (o && (!best || be32(o.head, 0x44) > best.f)) best = { f: be32(o.head, 0x44), bone: d.bone }; }
  return best ? best.bone : 0;
}
export function computeNormals(pos, index) {
  const n = new Float32Array(pos.length);
  for (let t = 0; t < index.length; t += 3) {
    const [a, b, c] = [index[t], index[t + 1], index[t + 2]];
    const ux = pos[3 * b] - pos[3 * a], uy = pos[3 * b + 1] - pos[3 * a + 1], uz = pos[3 * b + 2] - pos[3 * a + 2];
    const vx = pos[3 * c] - pos[3 * a], vy = pos[3 * c + 1] - pos[3 * a + 1], vz = pos[3 * c + 2] - pos[3 * a + 2];
    const nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx;
    for (const v of [a, b, c]) { n[3 * v] += nx; n[3 * v + 1] += ny; n[3 * v + 2] += nz; }
  }
  for (let i = 0; i < n.length; i += 3) { const l = Math.hypot(n[i], n[i + 1], n[i + 2]) || 1; n[i] /= l; n[i + 1] /= l; n[i + 2] /= l; }
  return n;
}

/** a new vertex array (s16, fraction bits chosen for the range; normals s16 / 14) appended to a section */
function newArray(doc, sec, name, data, comps, { minmax = false, normal = false } = {}) {
  const n = data.length / comps;
  let maxAbs = 0, allPos = true;
  for (const v of data) { maxAbs = Math.max(maxAbs, Math.abs(v)); if (v < 0) allPos = false; }
  let type = 3, frac;
  if (normal) frac = 14;
  else if (sec === 'UVs' && allPos && maxAbs < 1.99) { type = 2; frac = 15; }
  else { frac = 0; while (frac < 15 && maxAbs * (1 << (frac + 1)) <= 32767) frac++; }
  const stride = 2 * comps, raw = new Uint8Array(((n * stride) + 31) & ~31), sc = 1 << frac;
  for (let i = 0; i < data.length; i++) {
    let q = Math.round(data[i] * sc);
    if (type === 2) q = Math.max(0, Math.min(65535, q)); else q = Math.max(-32768, Math.min(32767, q));
    put16(raw, 2 * i, q & 0xFFFF);
  }
  const hlen = normal ? 0x20 : 0x40, head = new Uint8Array(hlen);
  const idx = Math.max(-1, ...doc.arrays[sec].map(arrIndex)) + 1;
  put32(head, 0x10, idx); put32(head, 0x14, normal ? 0 : 1); put32(head, 0x18, type);
  head[0x1C] = frac; head[0x1D] = stride; put16(head, 0x1E, n);
  if (minmax) {
    for (let k = 0; k < comps; k++) {
      let lo = 1e9, hi = -1e9;
      for (let i = k; i < data.length; i += comps) { lo = Math.min(lo, data[i]); hi = Math.max(hi, data[i]); }
      putf32(head, 0x20 + 4 * k, lo); putf32(head, 0x20 + 4 * comps + 4 * k, hi);
    }
  }
  const a = { name: uniqueName(name, doc.arrays[sec].map(x => x.name)), head, data: raw, type, frac };
  doc.arrays[sec].push(a);
  return a;
}
function newColorArray(doc, name, col) {
  const n = col.length / 4, raw = new Uint8Array((4 * n + 31) & ~31);
  for (let i = 0; i < col.length; i++) raw[i] = Math.max(0, Math.min(255, Math.round(col[i] * 255)));
  const head = new Uint8Array(0x20);
  put32(head, 0x10, Math.max(-1, ...doc.arrays.Colors.map(arrIndex)) + 1); put32(head, 0x14, 1); put32(head, 0x18, 5);
  head[0x1C] = 4; put16(head, 0x1E, n);
  const a = { name: uniqueName(name, doc.arrays.Colors.map(x => x.name)), head, data: raw };
  doc.arrays.Colors.push(a);
  return a;
}
/**
 * The object setup display list, laid out as the game's (NW4R ResPrePrimDL): 10 NOPs, CP VCD lo (+0x0A), CP VCD hi
 * (+0x10), XF 0x1008 (+0x16), one NOP, then CP VAT A / B / C at +0x20 / +0x26 / +0x2C, then the array base / stride
 * slots NW4R fills at load. The fixed offsets matter: when a shape's vertex descriptor (header +0x0C..+0x17) equals
 * the previous shape's, NW4R runs this list from byte 32 (ResShp::CallPrePrimitiveDisplayList), so VAT A must start
 * exactly there. The reference object's list is copied and only the values are patched.
 */
function setupDL(refSetup, vcdLo, vcdHi, xfSpec, { posFrac, uvFmt, uvFrac, colour }) {
  const ok = refSetup.length >= 0x32 && refSetup[0x0A] === 0x08 && refSetup[0x0B] === 0x50 && refSetup[0x10] === 0x08 && refSetup[0x11] === 0x60 &&
    refSetup[0x16] === 0x10 && be16(refSetup, 0x19) === 0x1008 && refSetup[0x20] === 0x08 && refSetup[0x21] === 0x70 && refSetup[0x26] === 0x08 && refSetup[0x27] === 0x80 && refSetup[0x2C] === 0x08 && refSetup[0x2D] === 0x90;
  if (!ok) throw new Error('setup display list objek acuan tak dikenal');
  const out = refSetup.slice();
  let a = be32(out, 0x22) >>> 0;
  const set = (v, sh, bits, x) => ((v & ~(((1 << bits) - 1) << sh)) | ((x & ((1 << bits) - 1)) << sh)) >>> 0;
  a = set(a, 0, 1, 1); a = set(a, 1, 3, 3); a = set(a, 4, 5, posFrac);      // pos xyz, s16, fraction
  a = set(a, 9, 1, 0); a = set(a, 10, 3, 3);                               // normals xyz, s16 (fraction 14)
  if (colour) { a = set(a, 13, 1, 1); a = set(a, 14, 3, 5); }              // colour 0 RGBA8
  a = set(a, 21, 1, 1); a = set(a, 22, 3, uvFmt); a = set(a, 25, 5, uvFrac); // texcoord 0 st
  a = set(a, 30, 1, 1);                                                    // byte dequantisation
  put32(out, 0x0C, vcdLo); put32(out, 0x12, vcdHi); put32(out, 0x1B, xfSpec); put32(out, 0x22, a);
  return out;
}
export { setupDL as _setupDL };

// ------------------------------------------------------------------------------------------------ hide / remove / replace
/** hide an object: its draw entries go (geometry stays; the change is small and reversible) */
export function hideObject(doc, k) {
  const id = objIndex(doc.objects[k]);
  writeDraws(doc, readDraws(doc).filter(d => d.obj !== id));
}
/**
 * remove an object and the vertex arrays only it uses; the other objects, draws and arrays are renumbered
 * (MDL0 indices stay 0..n-1), and envelopes nobody uses any more stay (harmless).
 */
export function removeObject(doc, k) {
  const ob = doc.objects[k], id = objIndex(ob);
  const draws = readDraws(doc).filter(d => d.obj !== id).map(d => ({ ...d, obj: d.obj > id ? d.obj - 1 : d.obj }));
  doc.objects.splice(k, 1);
  for (const o of doc.objects) if (objIndex(o) > id) { o.head = o.head.slice(); put32(o.head, 0x3C, objIndex(o) - 1); }
  writeDraws(doc, draws);
  if (doc.order.Objects) doc.order.Objects = null;
  // its arrays, when no other object uses them
  const fields = { Vertices: [0x48], Normals: [0x4A], Colors: [0x4C, 0x4E], UVs: [0x50, 0x52, 0x54, 0x56, 0x58, 0x5A, 0x5C, 0x5E] };
  for (const sec of ARRAYS) for (const f of fields[sec]) {
    const ai = s16(ob.head, f);
    if (ai < 0 || doc.objects.some(o => fields[sec].some(g => s16(o.head, g) === ai))) continue;
    const at = doc.arrays[sec].findIndex(a => arrIndex(a) === ai);
    if (at < 0) continue;
    doc.arrays[sec].splice(at, 1);
    for (const a of doc.arrays[sec]) if (arrIndex(a) > ai) { a.head = a.head.slice(); put32(a.head, 0x10, arrIndex(a) - 1); }
    for (const o of doc.objects) for (const g of fields[sec]) { const v = s16(o.head, g); if (v > ai) { o.head = o.head.slice(); put16(o.head, g, v - 1); } }
    if (doc.order[sec]) doc.order[sec] = null;
  }
  recount(doc);
}
/** the draw entries of an object (material, visibility bone, list) */
export function objectDraws(doc, k) { const id = objIndex(doc.objects[k]); return readDraws(doc).filter(d => d.obj === id); }
export { objIndex, matIndex, refObjectFor };
