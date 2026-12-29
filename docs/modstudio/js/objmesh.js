// A part of a model (an MDL0 object of mdl0doc.js) as an indexed mesh and back: what "Ringankan", "Edit bentuk" and
// "Kuas bobot" work on. Every vertex keeps the numbers of its position / normal / colour / UV in the model's arrays and
// its matrix id, so whatever an edit leaves alone is written back exactly.
//   const E = new MeshEdit(doc); const m = E.mesh(k);   // the k-th object
//   m.index = ...            fewer triangles, or E.move(m, v, xyz, nrm) / E.setMatrix(m, v, id) per vertex
//   E.touch(m); E.finish()   the arrays and display lists of the touched parts are written into the document
//   E.finish({ keep: true })   the same, but every number that needn't change stays in its place: a skin carries only the
//                              difference (docs/sb3umod-spec.md "What a skin carries"). Moves and weights only.
// Writing: an array used only by touched parts is rebuilt (equal and unused entries go), one that an untouched part
// also uses only grows; triangles go out in batches of at most 10 matrices as triangle strips, like the game's files
// (a strip corner costs a third of a triangle list's). Numbers 255 / 65535 are never used as an index: the GPU skips
// such a vertex.
import { be16, be32, s16, s32, f32, put16, put32, putf32 } from './bin.js';
import { ARRAYS } from './mdl0doc.js';
import { vtxLayout, boneTable, readMix } from './mdl0build.js';
import { readColor } from './rmd.js';

const MAX_SLOTS = 10;
const SEC_OF = a => (a === 'pos' ? 'Vertices' : a === 'nrm' ? 'Normals' : a.startsWith('clr') ? 'Colors' : 'UVs');
const FIELD = { pos: 0x48, nrm: 0x4A, clr0: 0x4C, clr1: 0x4E, uv0: 0x50, uv1: 0x52, uv2: 0x54, uv3: 0x56, uv4: 0x58, uv5: 0x5A, uv6: 0x5C, uv7: 0x5E };
const FIELDS = { Vertices: ['pos'], Normals: ['nrm'], Colors: ['clr0', 'clr1'], UVs: ['uv0', 'uv1', 'uv2', 'uv3', 'uv4', 'uv5', 'uv6', 'uv7'] };
const SIZE = [1, 1, 2, 2, 4];
const xf = (m, x, y, z) => [m[0] * x + m[1] * y + m[2] * z + m[3], m[4] * x + m[5] * y + m[6] * z + m[7], m[8] * x + m[9] * y + m[10] * z + m[11]];
const xfn = (m, x, y, z) => { const a = m[0] * x + m[1] * y + m[2] * z, b = m[4] * x + m[5] * y + m[6] * z, c = m[8] * x + m[9] * y + m[10] * z, l = Math.hypot(a, b, c) || 1; return [a / l, b / l, c / l]; };

/** rows of `w` whole numbers -> a running number per different row (open addressing: large models, no strings) */
export class RowSet {
  constructor(w, expect = 1024) { this.w = w; this.n = 0; let c = 1024; while (c < expect * 2) c *= 2; this.rows = new Int32Array(w * (c >> 1)); this.tab = new Int32Array(c).fill(-1); }
  hash(r, o) { let h = 0x811c9dc5; for (let i = 0; i < this.w; i++) { h = Math.imul(h ^ r[o + i], 0x01000193); h ^= h >>> 15; } return h >>> 0; }
  /** the number of row r[o ..], added when new */
  add(r, o = 0) {
    const w = this.w;
    if (this.n * 2 >= this.tab.length) {
      this.tab = new Int32Array(this.tab.length * 2).fill(-1);
      const g = new Int32Array(w * (this.tab.length >> 1)); g.set(this.rows.subarray(0, this.n * w)); this.rows = g;
      for (let k = 0, m = this.tab.length - 1; k < this.n; k++) { let i = this.hash(g, k * w) & m; while (this.tab[i] >= 0) i = (i + 1) & m; this.tab[i] = k; }
    }
    const m = this.tab.length - 1;
    for (let i = this.hash(r, o) & m; ; i = (i + 1) & m) {
      const k = this.tab[i];
      if (k < 0) { this.tab[i] = this.n; this.rows.set(r.length === w ? r : r.subarray(o, o + w), this.n * w); return this.n++; }
      let same = true;
      for (let j = 0; j < w; j++) if (this.rows[k * w + j] !== r[o + j]) { same = false; break; }
      if (same) return k;
    }
  }
}

// ------------------------------------------------------------------------------------------------ arrays
const arrOf = (doc, sec, i) => (i < 0 ? null : doc.arrays[sec].find(a => be32(a.head, 0x10) === i) || null);
/** {type, frac, comps, stride, count} of a vertex array (colours: stride and count only) */
export function arrayFormat(sec, a) {
  if (sec === 'Colors') return { stride: a.head[0x1C], count: be16(a.head, 0x1E), comps: 0, type: be32(a.head, 0x18), frac: 0 };
  const comp = be32(a.head, 0x14), comps = sec === 'Vertices' ? (comp ? 3 : 2) : sec === 'Normals' ? (comp ? 9 : 3) : comp ? 2 : 1;
  return { type: be32(a.head, 0x18), frac: a.head[0x1C], stride: a.head[0x1D], count: be16(a.head, 0x1E), comps };
}
function readRow(d, p, f, out, o) {
  for (let k = 0; k < f.comps; k++) {
    const q = p + k * SIZE[f.type];
    out[o + k] = f.type === 4 ? f32(d, q) : (f.type === 0 ? d[q] : f.type === 1 ? (d[q] << 24) >> 24 : f.type === 2 ? be16(d, q) : s16(d, q)) / (1 << f.frac);
  }
}
/** every row as floats */
export function arrayFloats(sec, a) {
  const f = arrayFormat(sec, a), out = new Float32Array(f.count * f.comps);
  for (let i = 0; i < f.count; i++) readRow(a.data, i * f.stride, f, out, i * f.comps);
  return out;
}
const RANGE = [[0, 255], [-128, 127], [0, 65535], [-32768, 32767]];
const fits = (v, f) => { if (f.type === 4) return true; const q = Math.round(v * (1 << f.frac)); return q >= RANGE[f.type][0] && q <= RANGE[f.type][1]; };
function writeValue(d, p, v, f) {
  if (f.type === 4) { putf32(d, p, v); return; }
  const q = Math.max(RANGE[f.type][0], Math.min(RANGE[f.type][1], Math.round(v * (1 << f.frac))));
  if (f.type < 2) d[p] = q & 255; else put16(d, p, q & 0xFFFF);
}

// ------------------------------------------------------------------------------------------------ display list -> mesh
/**
 * {k, name, attrs: [vertex attributes, no matrix ones], texBase: Map(texmtxN -> 0 | 30), multi, single (matrix id),
 *  nv, mtx Int32Array, at: {attr: Int32Array of array numbers}, index Uint32Array (counter-clockwise, no empty
 *  triangles), texLoads}; corner(p, v): called per corner of the list, its place in the bytes and its vertex
 */
export function readMesh(doc, k, corner = null) {
  const o = doc.objects[k], lay = vtxLayout(o), d = o.prim, multi = lay.some(([n]) => n === 'pnmtx');
  const attrs = lay.filter(([n]) => !n.includes('mtx')).map(([n]) => n), texs = lay.filter(([n]) => n.startsWith('texmtx')).map(([n]) => n);
  const vsz = lay.reduce((n, [, s]) => n + s, 0), nA = attrs.length, single = s32(o.head, 0x08), corners = be32(o.head, 0x40);
  if (texs.length && !multi) throw new Error(`Bagian ${o.name} memakai susunan titik yang belum didukung.`);
  const rows = new RowSet(nA + 1, Math.max(256, corners >> 1)), row = new Int32Array(nA + 1), slot = new Int32Array(MAX_SLOTS).fill(multi ? -1 : single);
  const at = attrs.map(a => lay.findIndex(([n]) => n === a)), off = []; lay.reduce((p, [, s], i) => { off[i] = p; return p + s; }, 0);
  const pn = lay.findIndex(([n]) => n === 'pnmtx'), tx = texs.map(t => lay.findIndex(([n]) => n === t)), texBase = new Map();
  const wide = at.map(i => lay[i][1] === 2), aOff = at.map(i => off[i]);
  let index = new Uint32Array(Math.max(3, corners * 3)), n = 0, texLoads = false, run = new Int32Array(256);
  const tri = (a, b, c) => { if (a === b || b === c || a === c) return; if (n + 3 > index.length) { const g = new Uint32Array(index.length * 2); g.set(index); index = g; } index[n++] = a; index[n++] = b; index[n++] = c; };
  for (let p = 0; p < d.length;) {
    const op = d[p];
    if (op === 0) { p++; continue; }
    if (op === 0x20 || op === 0x28 || op === 0x30) {
      const id = be16(d, p + 1), a = be16(d, p + 3) & 0xFFF;
      if (op === 0x20) slot[a / 12] = id; else if (op === 0x30) texLoads = true;
      p += 5; continue;
    }
    if (op !== 0x90 && op !== 0x98 && op !== 0xA0) throw new Error(`Bagian ${o.name}: perintah gambar ${op.toString(16)} belum didukung.`);
    const cnt = be16(d, p + 1); p += 3;
    if (run.length < cnt) run = new Int32Array(cnt);
    for (let i = 0; i < cnt; i++, p += vsz) {
      for (let j = 0; j < nA; j++) row[j] = wide[j] ? be16(d, p + aOff[j]) : d[p + aOff[j]];
      row[nA] = multi ? slot[d[p + off[pn]] / 3] : single;
      for (let j = 0; j < tx.length; j++) {
        const b = d[p + off[tx[j]]] - d[p + off[pn]], was = texBase.get(texs[j]);
        if ((b !== 0 && b !== 30) || (was !== undefined && was !== b)) throw new Error(`Bagian ${o.name} memakai matriks tekstur yang belum didukung.`);
        texBase.set(texs[j], b);
      }
      run[i] = rows.add(row);
      if (corner) corner(p, run[i]);
    }
    // GX front faces wind clockwise: counter-clockwise here, as rmd.js
    if (op === 0x90) for (let i = 0; i + 2 < cnt; i += 3) tri(run[i], run[i + 2], run[i + 1]);
    else if (op === 0x98) for (let i = 0; i + 2 < cnt; i++) { if (i & 1) tri(run[i], run[i + 1], run[i + 2]); else tri(run[i], run[i + 2], run[i + 1]); }
    else for (let i = 1; i + 1 < cnt; i++) tri(run[0], run[i + 1], run[i]);
  }
  const nv = rows.n, m = { k, name: o.name, attrs, texBase, texLoads, multi, single, nv, mtx: new Int32Array(nv), at: {}, index: index.slice(0, n) };
  m.read = m.index;                                        // the list still holds these triangles
  attrs.forEach((a, j) => { const x = new Int32Array(nv); for (let v = 0; v < nv; v++) x[v] = rows.rows[v * (nA + 1) + j]; m.at[a] = x; });
  for (let v = 0; v < nv; v++) m.mtx[v] = rows.rows[v * (nA + 1) + nA];
  return m;
}

// ------------------------------------------------------------------------------------------------ mesh -> display list
/**
 * the triangles in batches of at most 10 matrices: [{slots, tris: [triangle numbers]}]. Triangles with the same
 * matrices stay together; a batch takes the group that adds the fewest new matrices until none fits.
 */
export function makeBatches(index, mtx, multi, max = MAX_SLOTS) {
  const nt = index.length / 3;
  if (!multi) return nt ? [{ slots: [], tris: Uint32Array.from({ length: nt }, (_, i) => i) }] : [];
  const sets = new RowSet(3, 256), gOf = new Int32Array(nt), r = new Int32Array(3);
  for (let t = 0; t < nt; t++) {
    const s = [mtx[index[3 * t]], mtx[index[3 * t + 1]], mtx[index[3 * t + 2]]].sort((a, b) => a - b), u = s.filter((v, i) => !i || v !== s[i - 1]);
    r[0] = u[0]; r[1] = u[1] ?? -1; r[2] = u[2] ?? -1;
    gOf[t] = sets.add(r);
  }
  const groups = Array.from({ length: sets.n }, (_, g) => ({ m: [...sets.rows.subarray(3 * g, 3 * g + 3)].filter(x => x >= 0), tris: [], done: false }));
  for (let t = 0; t < nt; t++) groups[gOf[t]].tris.push(t);
  const byMtx = new Map();
  groups.forEach((g, i) => { for (const m of g.m) { if (!byMtx.has(m)) byMtx.set(m, []); byMtx.get(m).push(i); } });
  const order = groups.map((_, i) => i).sort((a, b) => groups[b].tris.length - groups[a].tris.length), out = [];
  let left = groups.length, head = 0;
  while (left) {
    while (groups[order[head]].done) head++;
    const b = { slots: [], tris: [] }, have = new Set();
    const take = i => { const g = groups[i]; g.done = true; left--; for (const m of g.m) if (!have.has(m)) { have.add(m); b.slots.push(m); } for (const t of g.tris) b.tris.push(t); };
    take(order[head]);
    for (;;) {
      let best = -1, bn = 9, bt = -1;
      const seen = new Set();
      for (const m of b.slots) for (const i of byMtx.get(m)) {
        if (groups[i].done || seen.has(i)) continue;
        seen.add(i);
        const add = groups[i].m.reduce((n, x) => n + (have.has(x) ? 0 : 1), 0);
        if (b.slots.length + add <= max && (add < bn || (add === bn && groups[i].tris.length > bt))) { best = i; bn = add; bt = groups[i].tris.length; }
      }
      if (best < 0) for (let h = head; h < order.length; h++) { const g = groups[order[h]]; if (!g.done && b.slots.length + g.m.length <= max) { best = order[h]; break; } }
      if (best < 0) break;
      take(best);
    }
    out.push(b);
  }
  return out;
}
/** triangles (numbers into index) -> strips of vertex numbers in GX order (clockwise first) + the ones left alone */
export function makeStrips(index, tris) {
  const n = tris.length, edge = new Map(), used = new Uint8Array(n), next = new Int32Array(3 * n).fill(-1), strips = [], alone = [];
  // GX order: (a, c, b); the directed edges of a triangle, and the neighbour that runs the same edge the other way
  const V = new Uint32Array(3 * n);
  for (let i = 0; i < n; i++) { const t = 3 * tris[i]; V[3 * i] = index[t]; V[3 * i + 1] = index[t + 2]; V[3 * i + 2] = index[t + 1]; }
  const key = (a, b) => a * 4194304 + b;
  for (let i = 0; i < n; i++) for (let e = 0; e < 3; e++) edge.set(key(V[3 * i + e], V[3 * i + (e + 1) % 3]), 3 * i + e);
  for (let i = 0; i < n; i++) for (let e = 0; e < 3; e++) { const o = edge.get(key(V[3 * i + (e + 1) % 3], V[3 * i + e])); if (o !== undefined && (o / 3 | 0) !== i) next[3 * i + e] = o; }
  const deg = i => { let d = 0; for (let e = 0; e < 3; e++) { const o = next[3 * i + e]; if (o >= 0 && !used[o / 3 | 0]) d++; } return d; };
  const stamp = new Int32Array(n).fill(-1);
  let mark = 0;
  /**
   * the strip that starts with triangle i and leaves it over its edge e. A strip's even triangles are (s0, s1, s2), its
   * odd ones (s1, s0, s2): an odd triangle entered over its edge q goes on over q + 2, an even one over q + 1.
   */
  const walk = (i, e, keep) => {
    mark++;
    const out = [V[3 * i + (e + 2) % 3], V[3 * i + e], V[3 * i + (e + 1) % 3]], list = [i];
    stamp[i] = mark;
    for (let h = 3 * i + e, odd = true; ; odd = !odd) {
      const o = next[h], t = o / 3 | 0, q = o % 3;
      if (o < 0 || used[t] || stamp[t] === mark) break;
      stamp[t] = mark; list.push(t); out.push(V[3 * t + (q + 2) % 3]);
      h = 3 * t + (q + (odd ? 2 : 1)) % 3;
    }
    if (keep) for (const t of list) used[t] = 1;
    return { out, n: list.length };
  };
  // start where the fewest neighbours are left
  const buckets = [[], [], [], []];
  for (let i = n - 1; i >= 0; i--) buckets[deg(i)].push(i);
  for (;;) {
    let i = -1;
    for (let d = 0; d < 4 && i < 0; d++) while (buckets[d].length) { const t = buckets[d].pop(); if (used[t]) continue; const now = deg(t); if (now < d) { buckets[now].push(t); d = -1; break; } i = t; break; }
    if (i < 0) break;
    let best = null, be = 0;
    for (let e = 0; e < 3; e++) { const w = walk(i, e, false); if (!best || w.n > best.n) { best = w; be = e; } }
    if (best.n < 2) { used[i] = 1; alone.push(V[3 * i], V[3 * i + 1], V[3 * i + 2]); continue; }
    strips.push(walk(i, be, true).out);
  }
  return { strips, alone };
}

// ------------------------------------------------------------------------------------------------ the edit
export class MeshEdit {
  constructor(doc) {
    this.doc = doc; this.meshes = []; this.touched = new Set();
    this.bones = boneTable(doc);
    this.boneOfMtx = new Map(this.bones.map(b => [b.mtx, b]));
    this.mix = readMix(doc);
    this.env = new Map(this.mix.ops.filter(o => o.op === 3).map(o => [o.mtx, o.w]));
    this.floats = new Map();
  }
  mesh(k) { return this.meshes[k] || (this.meshes[k] = readMesh(this.doc, k)); }
  array(m, a) { return arrOf(this.doc, SEC_OF(a), s16(this.doc.objects[m.k].head, FIELD[a])); }
  values(m, a) { const A = this.array(m, a); if (!A) return null; if (!this.floats.has(A)) this.floats.set(A, arrayFloats(SEC_OF(a), A)); return this.floats.get(A); }
  /** the bone whose own space the matrix's vertices are stored in, or null (an envelope: model space) */
  boneSpace(id) { return this.env.has(id) ? null : this.boneOfMtx.get(id) || null; }
  /** [[document bone index, weight]] of a matrix, the strongest first */
  weights(id) {
    const w = this.env.get(id);
    if (!w) { const b = this.boneOfMtx.get(id); return [[b ? b.i : 0, 1]]; }
    const l = w.map(([m, x]) => [(this.boneOfMtx.get(m) || { i: 0 }).i, x]).sort((a, b) => b[1] - a[1]), s = l.reduce((n, x) => n + x[1], 0) || 1;
    return l.map(([b, x]) => [b, x / s]);
  }
  /** model-space positions and normals of a mesh (bind pose) */
  model(m) {
    if (m.P) return m;
    const pa = this.values(m, 'pos'), na = m.at.nrm ? this.values(m, 'nrm') : null, pf = arrayFormat('Vertices', this.array(m, 'pos')), nf = na ? arrayFormat('Normals', this.array(m, 'nrm')) : null;
    if (nf && nf.comps !== 3) throw new Error(`Bagian ${m.name} memakai normal yang belum didukung.`);
    m.P = new Float32Array(3 * m.nv); m.N = new Float32Array(3 * m.nv);
    for (let v = 0; v < m.nv; v++) {
      const i = pf.comps * m.at.pos[v], b = this.boneSpace(m.mtx[v]);
      let p = [pa[i], pa[i + 1], pf.comps > 2 ? pa[i + 2] : 0], n = [0, 0, 1];
      if (na) { const j = 3 * m.at.nrm[v]; n = [na[j], na[j + 1], na[j + 2]]; }
      if (b) { p = xf(b.bind, ...p); if (na) n = xfn(b.bind, ...n); }
      m.P.set(p, 3 * v); m.N.set(n, 3 * v);
    }
    return m;
  }
  touch(m) { this.touched.add(m); }
  /** a vertex gets a new model-space position and / or normal (null = as it was) */
  move(m, v, p, n) {
    this.model(m); this.touch(m);
    if (p) { if (!m.newP) m.newP = new Uint8Array(m.nv); m.newP[v] = 1; m.P.set(p, 3 * v); }
    if (n && m.at.nrm) { if (!m.newN) m.newN = new Uint8Array(m.nv); m.newN[v] = 1; m.N.set(n, 3 * v); }
  }
  /** a vertex goes to another matrix: its position and normal move to that matrix's space when it differs */
  setMatrix(m, v, id) {
    if (m.mtx[v] === id) return;
    if (!m.multi) throw new Error(`Bagian ${m.name} hanya bisa ikut satu tulang.`);
    this.model(m); this.touch(m);
    if (this.boneSpace(m.mtx[v]) !== this.boneSpace(id)) this.move(m, v, m.P.slice(3 * v, 3 * v + 3), m.N.slice(3 * v, 3 * v + 3));
    m.mtx[v] = id;
  }

  // ---------------------------------------------------------------------------------------------- write
  finish({ keep = false } = {}) {
    const doc = this.doc, T = [...this.touched];
    if (!T.length || (keep && this.keepPlaces(T))) return;
    // vertices nobody uses go
    for (const m of T) {
      const map = new Int32Array(m.nv).fill(-1), idx = new Uint32Array(m.index.length);
      let n = 0;
      for (let i = 0; i < idx.length; i++) { const v = m.index[i]; if (map[v] < 0) map[v] = n++; idx[i] = map[v]; }
      const pick = (a, w) => { if (!a) return a; const o = new a.constructor(n * w); for (let v = 0; v < m.nv; v++) if (map[v] >= 0) for (let q = 0; q < w; q++) o[map[v] * w + q] = a[v * w + q]; return o; };
      m.index = idx; m.mtx = pick(m.mtx, 1); m.P = pick(m.P, 3); m.N = pick(m.N, 3); m.newP = pick(m.newP, 1); m.newN = pick(m.newN, 1);
      for (const a of m.attrs) m.at[a] = pick(m.at[a], 1);
      m.nv = n;
    }
    for (const sec of ARRAYS) this.writeArrays(sec, T);
    for (const m of T) this.writeList(m);
    // totals of the model
    let v = 0, f = 0;
    for (const o of doc.objects) { v += be32(o.head, 0x40); f += be32(o.head, 0x44); }
    doc.info = doc.info.slice(); put32(doc.info, 0x10, v); put32(doc.info, 0x14, f);
    this.touched.clear(); this.floats.clear();
  }
  /**
   * The touched parts with every number left where it was: a moved vertex's new row goes into its old place, or after the
   * last row when something else still needs the old one; a batch changes only when one of its vertices follows another
   * matrix. False, and nothing written, when that can't be: triangles went, a value needs another number format, or a
   * one-byte number would have to grow.
   */
  keepPlaces(T) {
    const doc = this.doc, kinds = [['Vertices', 'pos', 'newP', 'P', xf], ['Normals', 'nrm', 'newN', 'N', xfn]], arrays = new Map(), at = new Map();
    if (T.some(m => m.index !== m.read)) return false;
    for (const m of T) at.set(m, { ...m.at });
    // 1. the arrays
    for (const [sec, a, flag, src, turn] of kinds) for (const m0 of T) {
      const A = m0[flag] && this.array(m0, a);
      if (!A || arrays.has(A)) continue;
      const f = arrayFormat(sec, A), id = be32(A.head, 0x10), users = [];
      if (sec === 'Normals' && f.comps !== 3) return false;
      doc.objects.forEach((o, k) => { if (s16(o.head, FIELD[a]) === id && vtxLayout(o).some(([n]) => n === a)) users.push(this.mesh(k)); });
      const old = new Uint8Array(f.count), asked = new Map(), rowOf = new Map(), extra = [];     // asked: row -> its new values
      const jobs = [];
      for (const m of users) for (let v = 0; v < m.nv; v++) {
        const r = m.at[a][v];
        if (!m[flag] || !m[flag][v]) { old[r] = 1; continue; }
        const b = this.boneSpace(m.mtx[v]), x = m[src].subarray(3 * v, 3 * v + 3), p = b ? turn(b.inv, x[0], x[1], x[2]) : [x[0], x[1], x[2]];
        if ((f.comps < 3 && p[2]) || !p.every(q => fits(q, f))) return false;
        const row = new Uint8Array(f.stride);
        for (let c = 0; c < f.comps; c++) writeValue(row, c * SIZE[f.type], p[c], f);
        const key = row.join();
        jobs.push([m, v, r, key, row]);
        if (!asked.has(r)) asked.set(r, new Set());
        asked.get(r).add(key);
      }
      const data = A.data.slice();
      for (const [m, v, r, key, row] of jobs) {
        let to = r;
        if (row.every((x, i) => x === A.data[r * f.stride + i])) old[r] = 1;                       // it came back to where it was
        else if (!old[r] && asked.get(r).size === 1) data.set(row, r * f.stride);
        else { if (!rowOf.has(key)) { rowOf.set(key, f.count + extra.length); extra.push(row); } to = rowOf.get(key); }
        if (!at.has(m)) at.set(m, { ...m.at });
        if (at.get(m)[a] === m.at[a]) at.get(m)[a] = m.at[a].slice();
        at.get(m)[a][v] = to;
        const wide = vtxLayout(doc.objects[m.k]).find(([n]) => n === a)[1] === 2;
        if (to >= (wide ? 65535 : 255)) return false;
      }
      arrays.set(A, { sec, f, data, extra });
    }
    // 2. the display lists
    const lists = new Map();
    for (const m of T) lists.set(m, this.keepList(m, at.get(m)));
    // 3. into the document
    for (const [A, { sec, f, data, extra }] of arrays) {
      const n = f.count + extra.length, head = A.head = A.head.slice();
      A.data = new Uint8Array(Math.max(data.length, (n * f.stride + 31) & ~31));
      A.data.set(data); extra.forEach((x, i) => A.data.set(x, (f.count + i) * f.stride));
      put16(head, 0x1E, n);
      this.box(sec, A, f, n);
    }
    let v = 0, t = 0;
    for (const m of T) {
      const o = doc.objects[m.k], w = lists.get(m), head = o.head = o.head.slice();
      o.prim = w.prim;
      if (m.multi) o.mtx = [...new Set(m.mtx)].sort((a, b) => a - b);
      put32(head, 0x24, w.prim.length); put32(head, 0x28, w.prim.length);
      if (w.count) { put32(head, 0x40, w.count[0]); put32(head, 0x44, w.count[1]); }
      m.at = at.get(m);
    }
    for (const o of doc.objects) { v += be32(o.head, 0x40); t += be32(o.head, 0x44); }
    doc.info = doc.info.slice(); put32(doc.info, 0x10, v); put32(doc.info, 0x14, t);
    this.touched.clear(); this.floats.clear();
    return true;
  }
  /** the display list of m with the array numbers `at` and the matrices m.mtx, otherwise as it is: {prim, count: [corners, triangles] when a batch was made anew} */
  keepList(m, at) {
    const o = this.doc.objects[m.k], d = o.prim, lay = vtxLayout(o), off = new Map(), vOf = new Map();
    let vsz = 0;
    for (const [n, s] of lay) { off.set(n, [vsz, s]); vsz += s; }
    const was = readMesh(this.doc, m.k, (p, v) => vOf.set(p, v)), pn = off.get('pnmtx'), out = [], now = new Array(MAX_SLOTS).fill(-1);
    // batches: the matrix loads, then what is drawn with them
    const batches = [];
    let b = null;
    for (let p = 0; p < d.length;) {
      const op = d[p];
      if (op === 0) { p++; continue; }
      if (op === 0x20 || op === 0x28 || op === 0x30) { if (!b || b.draws.length) batches.push(b = { loads: [], draws: [] }); b.loads.push(d.slice(p, p + 5)); p += 5; continue; }
      if (!b) batches.push(b = { loads: [], draws: [] });
      const n = be16(d, p + 1), D = { op, n, at: p + 3, bytes: d.slice(p, p + 3 + n * vsz) };
      b.draws.push(D); p += D.bytes.length;
    }
    const slotOf = L => { const a = be16(L, 3) & 0xFFF; return L[0] === 0x20 ? a / 12 : L[0] === 0x28 ? (a - 0x400) / 9 : (a - 0x78) / 12; };
    const loadsOf = (id, s) => [...(m.texLoads ? [[0x30, 0xB000 | (0x78 + 12 * s)]] : []), [0x20, 0xB000 | (12 * s)], [0x28, 0x8000 | (0x400 + 9 * s)]]
      .map(([op, a]) => { const L = new Uint8Array(5); L[0] = op; put16(L, 1, id); put16(L, 3, a); return L; });
    const load = L => { out.push(L); if (L[0] === 0x20) now[slotOf(L)] = be16(L, 1); };
    const setCorner = (B, p, v, s) => {
      if (pn) { B[p + pn[0]] = 3 * s; for (const [t, base] of m.texBase) B[p + off.get(t)[0]] = base + 3 * s; }
      for (const a of m.attrs) { const [q, w] = off.get(a), x = at[a][v]; if (w === 2) { B[p + q] = x >> 8; B[p + q + 1] = x; } else B[p + q] = x; }
    };
    let anew = false;
    for (const { loads, draws } of batches) {
      const corners = [];
      for (const D of draws) for (let i = 0; i < D.n; i++) corners.push([D, 3 + i * vsz, vOf.get(D.at + i * vsz)]);
      if (!m.multi) { loads.forEach(load); for (const [D, p, v] of corners) setCorner(D.bytes, p, v, 0); for (const D of draws) out.push(D.bytes); continue; }
      // the matrix each slot has to hold: as it was where a vertex keeps its matrix, then room for the new ones
      const holds = new Array(MAX_SLOTS).fill(-1), waiting = new Set(), loaded = new Set(loads.map(slotOf));
      for (const [D, p, v] of corners) { const s = D.bytes[p + pn[0]] / 3; if (m.mtx[v] === was.mtx[v]) holds[s] = m.mtx[v]; }
      for (const [, , v] of corners) if (!holds.includes(m.mtx[v])) waiting.add(m.mtx[v]);
      const free = [...holds.keys()].filter(s => holds[s] < 0).sort((x, y) => loaded.has(y) - loaded.has(x) || x - y);
      if (waiting.size > free.length) {                      // more than 10 matrices: this batch's triangles in new batches
        const tri = [], put = (x, y, z) => { if (x !== y && y !== z && x !== z) tri.push(x, y, z); };
        for (const D of draws) {
          const r = Array.from({ length: D.n }, (_, i) => vOf.get(D.at + i * vsz));
          if (D.op === 0x90) for (let i = 0; i + 2 < r.length; i += 3) put(r[i], r[i + 2], r[i + 1]);
          else if (D.op === 0x98) for (let i = 0; i + 2 < r.length; i++) { if (i & 1) put(r[i], r[i + 1], r[i + 2]); else put(r[i], r[i + 2], r[i + 1]); }
          else for (let i = 1; i + 1 < r.length; i++) put(r[0], r[i + 1], r[i]);
        }
        const index = Uint32Array.from(tri);
        for (const nb of makeBatches(index, m.mtx, true)) {
          const L = nb.slots.map((id, s) => loadsOf(id, s)), { strips, alone } = makeStrips(index, nb.tris);
          for (let k = 0; k < (L[0] || []).length; k++) for (const l of L) load(l[k]);
          const draw = (op, vs) => { const B = new Uint8Array(3 + vs.length * vsz); B[0] = op; put16(B, 1, vs.length); vs.forEach((v, i) => setCorner(B, 3 + i * vsz, v, nb.slots.indexOf(m.mtx[v]))); out.push(B); };
          for (const s of strips) for (let i = 0; i < s.length - 2; i += 65532) draw(0x98, s.slice(i, i + 65534));
          for (let i = 0; i < alone.length; i += 65535) draw(0x90, alone.slice(i, i + 65535));
        }
        anew = true;
        continue;
      }
      for (const id of waiting) holds[free.shift()] = id;
      for (const L of loads) { const id = holds[slotOf(L)]; if (id >= 0 && id !== be16(L, 1)) put16(L, 1, id); load(L); }
      const more = [];
      holds.forEach((id, s) => { if (id >= 0 && now[s] !== id) more.push(loadsOf(id, s)); });
      for (let k = 0; k < (more[0] || []).length; k++) for (const l of more) load(l[k]);
      const keepSlot = (D, p, v) => (m.mtx[v] === was.mtx[v] ? D.bytes[p + pn[0]] / 3 : holds.indexOf(m.mtx[v]));
      for (const [D, p, v] of corners) setCorner(D.bytes, p, v, keepSlot(D, p, v));
      for (const D of draws) out.push(D.bytes);
    }
    const len = out.reduce((n, x) => n + x.length, 0), prim = new Uint8Array(Math.max(32, d.length === ((len + 31) & ~31) ? d.length : (len + 31) & ~31));
    let p = 0, corners = 0, tris = 0;
    for (const x of out) { prim.set(x, p); p += x.length; if (x[0] >= 0x80) { const n = be16(x, 1); corners += n; tris += x[0] === 0x90 ? n / 3 : n - 2; } }
    return { prim, count: anew ? [corners, tris] : null };
  }
  /** the box of an array's values in its head */
  box(sec, A, f, n) {
    if (A.head.length < 0x40 || !n || !f.comps || f.comps > 3) return;
    const F = arrayFloats(sec, A);
    for (let k = 0; k < f.comps; k++) { let lo = Infinity, hi = -Infinity; for (let i = k; i < F.length; i += f.comps) { if (F[i] < lo) lo = F[i]; if (F[i] > hi) hi = F[i]; } putf32(A.head, 0x20 + 4 * k, lo); putf32(A.head, 0x20 + 4 * f.comps + 4 * k, hi); }
  }
  /** the arrays of one kind that touched parts use: rebuilt when only touched parts use them, else only added to */
  writeArrays(sec, T) {
    const doc = this.doc, mine = new Map(), seen = new Set(T.map(m => m.k)), flag = sec === 'Vertices' ? 'newP' : sec === 'Normals' ? 'newN' : null;
    for (const m of T) for (const a of FIELDS[sec]) if (m.at[a]) { const A = this.array(m, a); if (!A) throw new Error(`Bagian ${m.name}: data titik tidak ada.`); if (!mine.has(A)) mine.set(A, []); mine.get(A).push([m, a]); }
    for (const [A, uses] of mine) {
      const id = be32(A.head, 0x10), shared = doc.objects.some((o, k) => !seen.has(k) && FIELDS[sec].some(a => s16(o.head, FIELD[a]) === id && vtxLayout(o).some(([n]) => n === a)));
      const edited = flag && uses.some(([m]) => m[flag] && m[flag].includes(1));
      if (shared && !edited) continue;                       // another part needs every number as it is
      const f = arrayFormat(sec, A), out = { ...f };
      // positions / normals in the space of their matrix
      const local = (m, v) => { const src = flag === 'newP' ? m.P : m.N, b = this.boneSpace(m.mtx[v]), x = src[3 * v], y = src[3 * v + 1], z = src[3 * v + 2]; return b ? (flag === 'newP' ? xf(b.inv, x, y, z) : xfn(b.inv, x, y, z)) : [x, y, z]; };
      if (edited) {
        // a value outside the array's number range, or a flat 2D position: floats keep the old values exactly
        const bad = uses.some(([m]) => { const w = m[flag]; if (!w) return false; for (let v = 0; v < m.nv; v++) if (w[v]) { const p = local(m, v); if ((f.comps < 3 && p[2]) || !p.every(x => fits(x, f))) return true; } return false; });
        if (bad) Object.assign(out, { type: 4, frac: 0, comps: Math.max(3, f.comps), stride: 4 * Math.max(3, f.comps) });
      }
      const same = out.type === f.type && out.stride === f.stride;
      if (shared && !same) { this.ownArray(sec, A, uses); }    // the untouched part keeps the old array and its format
      const rows = new RowSet(Math.ceil(out.stride / 4), f.count), word = new Int32Array(rows.w), buf = new Uint8Array(4 * rows.w), tmp = new Float32Array(9);
      const put = () => { for (let i = 0; i < word.length; i++) word[i] = (buf[4 * i] << 24) | (buf[4 * i + 1] << 16) | (buf[4 * i + 2] << 8) | buf[4 * i + 3]; return rows.add(word); };
      const oldRow = i => {
        buf.fill(0);
        if (i >= f.count) throw new Error('titik di luar datanya');
        if (same) buf.set(A.data.subarray(i * f.stride, i * f.stride + f.stride));
        else { tmp.fill(0); readRow(A.data, i * f.stride, f, tmp, 0); for (let k = 0; k < out.comps; k++) writeValue(buf, k * SIZE[out.type], tmp[k], out); }
      };
      const keepAll = shared && same, extra = [], known = new Map();
      if (keepAll) for (let i = 0; i < f.count; i++) { oldRow(i); const r = put(); if (!known.has(r)) known.set(r, i); }
      for (const [m, a] of uses) {
        const w = flag && m[flag], idx = m.at[a], res = new Int32Array(m.nv);
        for (let v = 0; v < m.nv; v++) {
          if (w && w[v]) { buf.fill(0); const p = local(m, v); for (let k = 0; k < out.comps; k++) writeValue(buf, k * SIZE[out.type], p[k], out); }
          else if (keepAll) { res[v] = idx[v]; continue; }
          else oldRow(idx[v]);
          const r = put();
          if (keepAll) { if (!known.has(r)) { known.set(r, f.count + extra.length); extra.push(buf.slice(0, out.stride)); } res[v] = known.get(r); } else res[v] = r;
        }
        m.at[a] = res;
      }
      if (!keepAll && !rows.n) { oldRow(0); put(); }           // a part without triangles keeps one entry
      const n = keepAll ? f.count + extra.length : rows.n;
      if (n > 65535) throw new Error('Terlalu banyak titik: paling banyak 65.535 per bagian.');
      const B = this.array(uses[0][0], uses[0][1]), data = new Uint8Array(((n * out.stride) + 31) & ~31);
      if (keepAll) { data.set(A.data.subarray(0, f.count * f.stride)); extra.forEach((x, i) => data.set(x, (f.count + i) * f.stride)); }
      else for (let i = 0; i < n; i++) for (let b = 0; b < out.stride; b++) data[i * out.stride + b] = rows.rows[i * rows.w + (b >> 2)] >>> (24 - 8 * (b & 3));
      const head = B.head = B.head.slice();
      B.data = data;
      put16(head, 0x1E, n);
      if (sec !== 'Colors') { put32(head, 0x18, out.type); head[0x1C] = out.frac; head[0x1D] = out.stride; if (sec === 'Vertices') put32(head, 0x14, 1); }
      this.box(sec, B, out, n);
      if (sec === 'Vertices' && !same) for (const [m] of uses) m.posFormat = out;
      if (sec === 'Normals' && !same) for (const [m] of uses) m.nrmFormat = out;
    }
  }
  /** a copy of array A for the touched parts alone */
  ownArray(sec, A, uses) {
    const list = this.doc.arrays[sec], id = Math.max(...list.map(a => be32(a.head, 0x10))) + 1, head = A.head.slice(), names = new Set(list.map(a => a.name));
    put32(head, 0x10, id);
    let name = A.name + '_e';
    for (let i = 2; names.has(name); i++) name = A.name + '_e' + i;
    list.push({ ...A, name, head });
    for (const [m, a] of uses) { const o = this.doc.objects[m.k]; o.head = o.head.slice(); put16(o.head, FIELD[a], id); }
  }
  writeList(m) {
    const doc = this.doc, o = doc.objects[m.k], attrs = [], head = o.head = o.head.slice(), setup = o.setup = o.setup.slice();
    // number sizes: one byte while they stay below 255
    const wide = {};
    let lo = be32(head, 0x0C), hi = be32(head, 0x10);
    const SH = { pos: 9, nrm: 11, clr0: 13, clr1: 15 };
    for (const a of m.attrs) {
      let top = 0;
      for (const i of m.at[a]) if (i > top) top = i;
      wide[a] = top > 254;
      const t = wide[a] ? 3 : 2;
      if (a in SH) lo = ((lo & ~(3 << SH[a])) | (t << SH[a])) >>> 0; else { const s = 2 * +a.slice(2); hi = ((hi & ~(3 << s)) | (t << s)) >>> 0; }
    }
    if (setup.length < 0x32 || setup[0x0A] !== 0x08 || setup[0x0B] !== 0x50 || setup[0x10] !== 0x08 || setup[0x11] !== 0x60 || setup[0x20] !== 0x08 || setup[0x21] !== 0x70) throw new Error(`Bagian ${m.name}: susunan gambarnya belum didukung.`);
    put32(head, 0x0C, lo); put32(head, 0x10, hi); put32(setup, 0x0C, lo); put32(setup, 0x12, hi);
    let vat = be32(setup, 0x22) >>> 0;
    const set = (sh, bits, x) => { vat = ((vat & ~(((1 << bits) - 1) << sh)) | (x << sh)) >>> 0; };
    if (m.posFormat) { set(0, 1, 1); set(1, 3, m.posFormat.type); set(4, 5, m.posFormat.frac); }
    if (m.nrmFormat) set(10, 3, m.nrmFormat.type);
    put32(setup, 0x22, vat);
    // the vertex bytes: matrix numbers first, then the attribute numbers
    const texs = [...m.texBase], nm = (m.multi ? 1 : 0) + texs.length, vsz = nm + m.attrs.reduce((n, a) => n + (wide[a] ? 2 : 1), 0);
    const batches = makeBatches(m.index, m.mtx, m.multi), parts = [], slotOf = new Map();
    let corners = 0, tris = 0, slotsMax = 0;
    const emit = (op, vs) => {
      for (let at = 0, step = op === 0x90 ? 65535 : vs.length; at < vs.length; at += step) {
        const n = Math.min(step, vs.length - at), B = new Uint8Array(3 + n * vsz);
        B[0] = op; put16(B, 1, n);
        for (let i = 0, p = 3; i < n; i++) {
          const v = vs[at + i];
          if (m.multi) { const s = 3 * slotOf.get(m.mtx[v]); B[p++] = s; for (const [, base] of texs) B[p++] = base + s; }
          for (const a of m.attrs) { const x = m.at[a][v]; if (wide[a]) B[p++] = x >> 8; B[p++] = x; }
        }
        parts.push(B); corners += n; tris += op === 0x90 ? n / 3 : n - 2;
      }
    };
    for (const b of batches) {
      slotOf.clear(); b.slots.forEach((id, s) => slotOf.set(id, s)); slotsMax = Math.max(slotsMax, b.slots.length);
      if (m.multi) {
        const loads = [];
        if (m.texLoads) b.slots.forEach((id, s) => loads.push([0x30, id, 0xB000 | (0x78 + 12 * s)]));
        b.slots.forEach((id, s) => loads.push([0x20, id, 0xB000 | (12 * s)]));
        b.slots.forEach((id, s) => loads.push([0x28, id, 0x8000 | (0x400 + 9 * s)]));
        const L = new Uint8Array(5 * loads.length);
        loads.forEach(([op, id, a], i) => { L[5 * i] = op; put16(L, 5 * i + 1, id); put16(L, 5 * i + 3, a); });
        parts.push(L);
      }
      const { strips, alone } = makeStrips(m.index, b.tris);
      for (const s of strips) for (let i = 0; i < s.length - 2; i += 65532) emit(0x98, s.slice(i, i + 65534));   // an even step keeps the winding
      if (alone.length) emit(0x90, alone);
    }
    const len = parts.reduce((n, x) => n + x.length, 0), prim = new Uint8Array(Math.max(32, (len + 31) & ~31));
    let p = 0;
    for (const x of parts) { prim.set(x, p); p += x.length; }
    o.prim = prim;
    o.mtx = m.multi ? [...new Set(m.mtx)].sort((a, b) => a - b) : [];
    put32(head, 0x24, prim.length); put32(head, 0x28, prim.length); put32(head, 0x40, corners); put32(head, 0x44, tris);
    m.stats = { batches: batches.length, slotsMax, corners, tris, bytes: prim.length };
  }
}

// ------------------------------------------------------------------------------------------------ for the 3D view
/** a mesh in the form rmd.js gives the viewer (model space, up to 4 influences), vertex for vertex as in `m` */
export function geometryOf(E, m) {
  E.model(m);
  const n = m.nv, g = { pos: m.P.slice(), nrm: m.at.nrm ? m.N.slice() : null, uv: null, uv1: null, col: null, skinI: new Uint16Array(4 * n), skinW: new Float32Array(4 * n), index: m.index, uvi: m.at.uv0 || new Int32Array(n).fill(-1) };
  for (const [a, k] of [['uv0', 'uv'], ['uv1', 'uv1']]) if (m.at[a]) {
    const val = E.values(m, a), c = arrayFormat('UVs', E.array(m, a)).comps, o = g[k] = new Float32Array(2 * n);
    for (let v = 0; v < n; v++) { o[2 * v] = val[c * m.at[a][v]]; o[2 * v + 1] = c > 1 ? val[c * m.at[a][v] + 1] : 0; }
  }
  if (m.at.clr0) {
    const A = E.array(m, 'clr0'), f = arrayFormat('Colors', A);
    g.col = new Float32Array(4 * n);
    for (let v = 0; v < n; v++) readColor(A.data, { dataOff: 0, stride: f.stride, fmt: f.type }, m.at.clr0[v], g.col, 4 * v);
  }
  const boneIx = E.bones.map(b => b.index), memo = new Map();
  for (let v = 0; v < n; v++) {
    let w = memo.get(m.mtx[v]);
    if (!w) {
      const l = E.weights(m.mtx[v]).slice(0, 4), s = l.reduce((x, y) => x + y[1], 0) || 1;
      memo.set(m.mtx[v], w = l.map(([b, x]) => [boneIx[b], x / s]));
    }
    for (let q = 0; q < w.length; q++) { g.skinI[4 * v + q] = w[q][0]; g.skinW[4 * v + q] = w[q][1]; }
  }
  return g;
}
/**
 * vertices at the same place (within eps, across all given meshes) as groups: {of: [Int32Array per mesh], n, pos}.
 * Seams of the UVs or normals, and parts that touch, are one point of the surface.
 */
export function weld(E, meshes, eps = 0.02) {
  const of = [], pos = [], cells = new Map(), c = 4 * eps, key = (x, y, z) => (x + 32768) * 4294967296 + (y + 32768) * 65536 + (z + 32768);
  let n = 0;
  for (const m of meshes) {
    E.model(m);
    const g = new Int32Array(m.nv);
    for (let v = 0; v < m.nv; v++) {
      const x = m.P[3 * v], y = m.P[3 * v + 1], z = m.P[3 * v + 2], lo = [x, y, z].map(a => Math.floor((a - eps) / c)), hi = [x, y, z].map(a => Math.floor((a + eps) / c));
      let r = -1;
      for (let i = lo[0]; i <= hi[0] && r < 0; i++) for (let j = lo[1]; j <= hi[1] && r < 0; j++) for (let k = lo[2]; k <= hi[2] && r < 0; k++) {
        for (const q of cells.get(key(i, j, k)) || []) if (Math.abs(pos[3 * q] - x) <= eps && Math.abs(pos[3 * q + 1] - y) <= eps && Math.abs(pos[3 * q + 2] - z) <= eps) { r = q; break; }
      }
      if (r < 0) { r = n++; pos.push(x, y, z); const h = key(Math.floor(x / c), Math.floor(y / c), Math.floor(z / c)); const l = cells.get(h); if (l) l.push(r); else cells.set(h, [r]); }
      g[v] = r;
    }
    of.push(g);
  }
  return { of, n, pos: Float32Array.from(pos) };
}
