// Giving a part of a model its own texture (MDL0 v11 inside an MT rModel), by appending, never moving:
//   - the part's material is cloned (new name, index = material count; shader shared), the clone's colour layer is
//     renamed to the new texture; the part's DrawOpa/DrawXlu entries point at the clone;
//   - the Materials and Textures dictionaries are rebuilt (NW4R patricia trees) and appended; every Textures entry
//     lists the clone's layers too, so NW4R binds all of its textures;
//   - optionally the part's UVs are stretched to fill 0..1 (only when no other part uses that UV array);
//   - the rModel's texture path table (+0x0C count, +0x148) gets the new ARC path.
// The new TEX member itself is made by the caller (tex.js buildTex, TEX0 name = the new layer name). Everything new,
// the path table included, goes at the end of the BRRES, which stays the rModel's last block.
import { be16, be32, s32, s16, f32, cstr, put16, put32, latin1 } from './bin.js';
import { parseWrapper } from './rmd.js';
import * as RMD from './rmd.js';

const NAMES = ['Defs', 'Bones', 'Vertices', 'Normals', 'Colors', 'UVs', 'FurVec', 'FurPos', 'Materials', 'Shaders',
  'Objects', 'Textures', 'Palettes', 'UserData'];

// ------------------------------------------------------------------------------------------------ ResDic
const bitOf = (name, b) => { const ci = b >> 3; return ci < name.length ? (name[ci] >> (b & 7)) & 1 : 0; };
/** names: Uint8Array[] -> entries [bit, left, right] for 0..n (0 = root), as NW4R builds them */
export function dictTree(names) {
  const ent = [[0xFFFF, 0, 0]], keys = [new Uint8Array(0)];
  names.forEach((nm, idx) => {
    const i = idx + 1;
    let prev = 0, cur = ent[0][1];
    while (ent[prev][0] > ent[cur][0]) { prev = cur; cur = bitOf(nm, ent[cur][0]) ? ent[cur][2] : ent[cur][1]; }
    const other = keys[cur], L = Math.max(nm.length, other.length);
    let diff = -1;
    for (let b = L * 8 - 1; b >= 0; b--) if (bitOf(nm, b) !== bitOf(other, b)) { diff = b; break; }
    if (diff < 0) throw new Error('duplicate dictionary name');
    prev = 0; cur = ent[0][1];
    let right = false;
    while (ent[prev][0] > ent[cur][0] && ent[cur][0] > diff) { prev = cur; right = !!bitOf(nm, ent[cur][0]); cur = right ? ent[cur][2] : ent[cur][1]; }
    const nw = [diff, 0, 0];
    if (bitOf(nm, diff)) { nw[1] = cur; nw[2] = i; } else { nw[1] = i; nw[2] = cur; }
    ent.push(nw); keys.push(nm);
    if (prev === 0) ent[0][1] = i; else if (right) ent[prev][2] = i; else ent[prev][1] = i;
  });
  return ent;
}
function dictBytes(at, nameAbs, dataAbs, tree) {
  const n = nameAbs.length, out = new Uint8Array(8 + 16 * (n + 1));
  put32(out, 0, out.length); put32(out, 4, n);
  tree.forEach(([bit, l, r], i) => {
    const o = 8 + 16 * i;
    put16(out, o, bit); put16(out, o + 4, l); put16(out, o + 6, r);
    if (i) { put32(out, o + 8, (nameAbs[i - 1] - at) >>> 0); put32(out, o + 12, (dataAbs[i - 1] - at) >>> 0); }
  });
  return out;
}
function readDict(d, o) {
  const n = be32(d, o + 4), out = [];
  for (let i = 1; i <= n; i++) { const e = o + 8 + 16 * i; out.push({ name: cstr(d, o + s32(d, e + 8)), nameAbs: o + s32(d, e + 8), data: o + s32(d, e + 12) }); }
  return out;
}

class Growing {
  constructor(d) { this.b = new Uint8Array(d.length + 65536); this.b.set(d); this.n = d.length; }
  align(a = 32) { this.n = (this.n + a - 1) & ~(a - 1); this.ensure(0); }
  ensure(k) { if (this.n + k > this.b.length) { const nb = new Uint8Array((this.n + k) * 2); nb.set(this.b.subarray(0, this.n)); this.b = nb; } }
  put(bytes) { this.ensure(bytes.length); const at = this.n; this.b.set(bytes, at); this.n += bytes.length; return at; }
  /** NW4R string: u32 length + chars + 0, 4-aligned; returns the address of the chars */
  str(s) { const c = latin1(s); const blk = new Uint8Array((4 + c.length + 1 + 3) & ~3); put32(blk, 0, c.length); blk.set(c, 4); return this.put(blk) + 4; }
  result() { return this.b.slice(0, this.n); }
}

/** what a model offers for a split: [{object, material, draws, layers, uvShared}] */
export function splitTargets(model) {
  return model.objects.map(o => {
    const draws = model.draws.filter(d => d.obj === o.index);
    const mats = [...new Set(draws.map(d => d.mat))].map(i => model.materials.find(m => m.index === i));
    return { object: o.index, name: o.name, tris: o.tris, materials: mats.map(m => m.name), draws: draws.length };
  });
}

/**
 * rmd: the RMD member bytes. objIndex: the part (MDL0 object index). layerTex: the texture name of the layer to give
 * its own texture (e.g. 'pl008_2p_body_MM'). newTex: the new texture's short name; newPath: its ARC member path.
 * fillUV: stretch the part's UVs to 0..1. Returns {data, uvBox: [u0, v0, u1, v1] (the old UV range), material}.
 */
export function splitPart(rmd, { objIndex, layerTex, newTex, newPath, fillUV = false }) {
  const w = parseWrapper(rmd);
  if (w.texPaths.includes(newPath)) throw new Error('jalur tekstur sudah ada: ' + newPath);
  const bres = w.bres;
  if (w.bres + w.bresSize !== rmd.length) throw new Error('BRRES bukan blok terakhir rModel ini');
  let m = -1;
  for (let i = bres; i + 4 <= rmd.length; i += 4) if (rmd[i] === 0x4D && rmd[i + 1] === 0x44 && rmd[i + 2] === 0x4C && rmd[i + 3] === 0x30) { m = i; break; }
  if (m < 0 || be32(rmd, m + 8) !== 11) throw new Error('MDL0 v11 tidak ditemukan');
  const sec = k => m + s32(rmd, m + 16 + 4 * NAMES.indexOf(k));
  const mats = readDict(rmd, sec('Materials')), texs = readDict(rmd, sec('Textures')), objs = readDict(rmd, sec('Objects'));
  const defs = readDict(rmd, sec('Defs'));
  // the part's draws and material
  const draws = [];
  for (const nm of ['DrawOpa', 'DrawXlu']) {
    const e = defs.find(x => x.name === nm);
    if (!e) continue;
    for (let p = e.data; rmd[p] === 4; p += 8) if (be16(rmd, p + 3) === objIndex) draws.push(p);
  }
  if (!draws.length) throw new Error('bagian ini tidak digambar (tidak ada di DrawOpa/DrawXlu)');
  const matIdx = be16(rmd, draws[0] + 1);
  const src = mats.find(x => be32(rmd, x.data + 0x0C) === matIdx);
  const mo = src.data, msize = be32(rmd, mo), nl = be32(rmd, mo + 0x2C), lrel = s32(rmd, mo + 0x30);
  let target = -1;
  for (let k = 0; k < nl; k++) { const L = mo + lrel + 0x34 * k; if (cstr(rmd, L + s32(rmd, L)) === layerTex) target = k; }
  if (target < 0) throw new Error(`material ${src.name} tidak memakai tekstur ${layerTex}`);
  if (texs.some(t => t.name === newTex)) throw new Error('nama tekstur sudah dipakai di model: ' + newTex);
  const g = new Growing(rmd);
  g.align(32);
  if (mo & 31) g.put(new Uint8Array(mo & 31));                           // its GPU commands stay 32-aligned, as in the original
  // 1. the clone of the material
  const newIdx = mats.length, newName = `${src.name}_${newTex}`.slice(0, 60);
  const at = g.put(rmd.slice(mo, mo + msize));
  const b = g.b;
  put32(b, at + 4, (m - at) >>> 0);
  put32(b, at + 0x0C, newIdx);
  put32(b, at + 0x28, ((mo + s32(rmd, mo + 0x28)) - at) >>> 0);
  for (const off of [0x34, 0x38]) { const r = s32(rmd, mo + off); if (r) put32(b, at + off, ((mo + r) - at) >>> 0); }
  const strName = g.str(newName), strTex = g.str(newTex);
  const bb = g.b;
  put32(bb, at + 8, (strName - at) >>> 0);
  for (let k = 0; k < nl; k++) {
    const Lo = mo + lrel + 0x34 * k, Ln = at + lrel + 0x34 * k;
    put32(bb, Ln, ((k === target ? strTex : Lo + s32(rmd, Lo)) - Ln) >>> 0);
    const pr = s32(rmd, Lo + 4);
    if (pr) put32(bb, Ln + 4, ((Lo + pr) - Ln) >>> 0);
  }
  // 2. Materials dictionary with the clone
  g.align(4);
  const mNames = mats.map(x => x.name).concat([newName]);
  const mTree = dictTree(mNames.map(latin1));
  const mDictAt = g.n;
  g.put(dictBytes(mDictAt, mats.map(x => x.nameAbs).concat([strName]), mats.map(x => x.data).concat([at]), mTree));
  // 3. Textures: every entry also lists the clone's layers (but the renamed one), plus the new texture
  const layersOf = name => {
    const out = [];
    for (let k = 0; k < nl; k++) { if (k === target) continue; const Lo = mo + lrel + 0x34 * k; if (cstr(rmd, Lo + s32(rmd, Lo)) === name) out.push(at + lrel + 0x34 * k); }
    return out;
  };
  const tBlocks = [];
  for (const t of texs) {
    const c = be32(rmd, t.data), refs = [];
    for (let k = 0; k < c; k++) refs.push([t.data + s32(rmd, t.data + 4 + 8 * k), t.data + s32(rmd, t.data + 8 + 8 * k)]);
    for (const L of layersOf(t.name)) refs.push([at, L]);
    tBlocks.push(refs);
  }
  tBlocks.push([[at, at + lrel + 0x34 * target]]);
  const tData = tBlocks.map(refs => {
    g.align(4);
    const blk = new Uint8Array(4 + 8 * refs.length), base = g.n;
    put32(blk, 0, refs.length);
    refs.forEach(([ma, la], k) => { put32(blk, 4 + 8 * k, (ma - base) >>> 0); put32(blk, 8 + 8 * k, (la - base) >>> 0); });
    return g.put(blk);
  });
  g.align(4);
  const tNames = texs.map(x => x.name).concat([newTex]);
  const tDictAt = g.n;
  g.put(dictBytes(tDictAt, texs.map(x => x.nameAbs).concat([strTex]), tData, dictTree(tNames.map(latin1))));
  const out = g.b;
  put32(out, m + 16 + 4 * NAMES.indexOf('Materials'), (mDictAt - m) >>> 0);
  put32(out, m + 16 + 4 * NAMES.indexOf('Textures'), (tDictAt - m) >>> 0);
  for (const p of draws) put16(out, p + 1, newIdx);
  // 4. the part's UVs to 0..1
  let uvBox = null;
  const ob = objs.find(x => be32(rmd, x.data + 0x3C) === objIndex).data, uvId = s16(rmd, ob + 0x50);
  const uvs = readDict(rmd, sec('UVs'));
  const ua = uvs.find(x => be32(rmd, x.data + 0x10) === uvId);
  if (ua) {
    const o = ua.data, doff = o + s32(rmd, o + 8), type = be32(rmd, o + 0x18), frac = rmd[o + 0x1C], stride = rmd[o + 0x1D], cnt = be16(rmd, o + 0x1E);
    const comps = be32(rmd, o + 0x14) ? 2 : 1;
    const read = (i, k) => { const p = doff + i * stride + k * [1, 1, 2, 2, 4][type]; const v = [rmd[p], (rmd[p] << 24) >> 24, be16(rmd, p), s16(rmd, p), 0][type]; return type === 4 ? f32(rmd, p) : v / (1 << frac); };
    let u0 = 1e9, v0 = 1e9, u1 = -1e9, v1 = -1e9;
    for (let i = 0; i < cnt; i++) { const u = read(i, 0), v = comps > 1 ? read(i, 1) : 0; u0 = Math.min(u0, u); u1 = Math.max(u1, u); v0 = Math.min(v0, v); v1 = Math.max(v1, v); }
    uvBox = [u0, v0, u1, v1];
    if (fillUV) {
      const shared = objs.some(x => x.data !== ob && s16(rmd, x.data + 0x50) === uvId);
      if (shared) throw new Error('UV bagian ini dipakai bagian lain: tidak bisa direntangkan (pakai tanpa merentangkan UV)');
      if (type === 4 || (type === 3 && frac > 14) || (type === 2 && frac > 15) || type < 2) throw new Error('format UV ini tidak cukup presisi untuk direntangkan');
      const W = u1 - u0 || 1, H = v1 - v0 || 1;
      for (let i = 0; i < cnt; i++) for (let k = 0; k < comps; k++) {
        const p = doff + i * stride + k * 2, v = read(i, k), n = k ? (v - v0) / H : (v - u0) / W;
        put16(out, p, Math.round(n * (1 << frac)) & 0xFFFF);
      }
    }
  }
  // 5. the texture path table (inside the grown BRRES, so the BRRES stays the rModel's last block), then the sizes
  const paths = w.texPaths.concat([newPath]);
  const enc = paths.map(latin1);
  g.align(32);
  const tabAt = g.n;
  const tab = new Uint8Array(8 * paths.length + enc.reduce((n, s) => n + ((s.length + 4) & ~3), 0));
  let sp = 8 * paths.length;
  enc.forEach((s, i) => { put32(tab, 8 * i + 4, tabAt + sp); tab.set(s, sp); sp += (s.length + 4) & ~3; });
  g.put(tab);
  g.align(32);
  const res = g.result(), end = res.length;
  put32(res, m + 4, end - m);
  put32(res, bres + 8, end - bres);
  put32(res, 0x15C, end - bres);
  put32(res, 0x08, mNames.length);                                     // the wrapper counts the materials: the game makes room by it
  put32(res, 0x0C, paths.length);
  put32(res, 0x148, tabAt);
  return { data: res, uvBox, material: newName, materialIndex: newIdx };
}

// ------------------------------------------------------------------------------------------------ UV-island splits
const isLoad = op => op === 0x20 || op === 0x28 || op === 0x30 || op === 0x38;
/** GX display list of triangles: [[v0, v1, v2] vertex byte arrays] -> bytes (0x90 primitives, at most 21845 each) */
function triDL(chunks) {
  const parts = [];
  for (const c of chunks) {
    if (c.load) { parts.push(c.load); continue; }
    for (let i = 0; i < c.tris.length; i += 21845) {
      const part = c.tris.slice(i, i + 21845), vsz = part[0][0].length, b = new Uint8Array(3 + part.length * 3 * vsz);
      b[0] = 0x90; put16(b, 1, part.length * 3);
      let o = 3;
      for (const t of part) for (const v of t) { b.set(v, o); o += vsz; }
      parts.push(b);
    }
  }
  const n = parts.reduce((s, x) => s + x.length, 0), out = new Uint8Array((n + 31) & ~31);
  let o = 0;
  for (const x of parts) { out.set(x, o); o += x.length; }
  return out;
}

/**
 * Like splitPart, but only some triangles of the part move: those `tris` (indices in display-list order, as
 * parseRmd emits them) become a new MDL0 object drawn with the material clone; the rest of the part keeps its
 * material. The new object copies the part's header, matrix list and setup list, and gets its own triangle list;
 * the part's list is rewritten without those triangles (in place when it fits, else appended); a draw entry for the
 * new object follows the part's in DrawOpa/DrawXlu; the Objects dictionary is rebuilt.
 */
export function splitIslands(rmd, { objIndex, tris, layerTex, newTex, newPath }) {
  if (!tris || !tris.length) throw new Error('belum ada pulau yang dipilih');
  const { vertexSize } = RMD;
  const first = splitPart(rmd, { objIndex, layerTex, newTex, newPath, fillUV: false });
  const d0 = first.data, w = parseWrapper(d0), bres = w.bres;
  let m = -1;
  for (let i = bres; i + 4 <= d0.length; i += 4) if (d0[i] === 0x4D && d0[i + 1] === 0x44 && d0[i + 2] === 0x4C && d0[i + 3] === 0x30) { m = i; break; }
  const sec = k => m + s32(d0, m + 16 + 4 * NAMES.indexOf(k));
  const objs = readDict(d0, sec('Objects')), defsAt = sec('Defs'), defs = readDict(d0, defsAt);
  const src = objs.find(x => be32(d0, x.data + 0x3C) === objIndex);
  if (!src) throw new Error('bagian tidak ditemukan');
  const ob = src.data;
  // the part's own draws go back to its old material; the clone is for the new object only
  let oldMat = -1, drawList = null, drawAt = -1, bone = 0, prio = 0;
  for (const nm of ['DrawOpa', 'DrawXlu']) {
    const e = defs.find(x => x.name === nm);
    if (!e) continue;
    for (let p = e.data; d0[p] === 4; p += 8) {
      if (be16(d0, p + 3) !== objIndex) continue;
      if (oldMat < 0) { oldMat = be16(rmd, p + 1); drawList = e; drawAt = p; bone = be16(d0, p + 5); prio = d0[p + 7]; }
      put16(d0, p + 1, be16(rmd, p + 1));
    }
  }
  if (!drawList) throw new Error('bagian ini tidak digambar');
  // walk the part's triangle list
  const vsz = vertexSize(d0, ob), want = new Set(tris);
  let p = ob + 0x24 + s32(d0, ob + 0x2C);
  const end = p + be32(d0, ob + 0x28), keep = [], mine = [];
  let t = 0, nKeep = 0, nMine = 0;
  while (p < end) {
    const op = d0[p];
    if (op === 0) { p++; continue; }
    if (isLoad(op)) { const c = { load: d0.slice(p, p + 5) }; keep.push(c); mine.push(c); p += 5; continue; }
    if (op !== 0x90 && op !== 0x98 && op !== 0xA0) throw new Error('display list op ' + op.toString(16));
    const n = be16(d0, p + 1), v0 = p + 3, vert = k => d0.slice(v0 + k * vsz, v0 + (k + 1) * vsz);
    const ks = [], ms = [];
    const add = (a, b, c) => { const tri = [vert(a), vert(b), vert(c)]; if (want.has(t++)) ms.push(tri); else ks.push(tri); };
    if (op === 0x90) for (let k = 0; k + 2 < n; k += 3) add(k, k + 1, k + 2);
    else if (op === 0x98) for (let k = 0; k + 2 < n; k++) { if (k & 1) add(k, k + 2, k + 1); else add(k, k + 1, k + 2); }
    else for (let k = 1; k + 1 < n; k++) add(0, k, k + 1);
    if (ks.length) keep.push({ tris: ks });
    if (ms.length) mine.push({ tris: ms });
    nKeep += ks.length; nMine += ms.length;
    p = v0 + n * vsz;
  }
  if (!nMine) throw new Error('segitiga pulau tidak ditemukan di bagian ini');
  const keepDL = triDL(keep), mineDL = triDL(mine);
  const g = new Growing(d0);
  // 1. the part's list without the islands: in place when it fits
  const sOff = ob + 0x24 + s32(d0, ob + 0x2C), sBuf = be32(d0, ob + 0x24);
  let keepAt = sOff;
  if (keepDL.length <= sBuf) { g.b.set(keepDL, sOff); g.b.fill(0, sOff + keepDL.length, sOff + sBuf); }
  else { g.align(32); keepAt = g.put(keepDL); put32(g.b, ob + 0x24, keepDL.length); put32(g.b, ob + 0x2C, (keepAt - (ob + 0x24)) >>> 0); }
  put32(g.b, ob + 0x28, keepDL.length);
  put32(g.b, ob + 0x40, nKeep * 3); put32(g.b, ob + 0x44, nKeep);
  // 2. the new object: header + matrix list + setup list copied, then its own triangle list
  const pDL = ob + 0x18 + s32(d0, ob + 0x20), pBuf = be32(d0, ob + 0x18), headLen = pDL + pBuf - ob;
  g.align(32);
  const nob = g.put(d0.slice(ob, ob + headLen));
  g.align(32);
  const mineAt = g.put(mineDL);
  const newIdx = objs.length, newName = `${src.name}_${newTex}`.slice(0, 60);
  const strName = g.str(newName);
  const b = g.b;
  put32(b, nob, mineAt + mineDL.length - nob);
  put32(b, nob + 4, (m - nob) >>> 0);
  put32(b, nob + 0x24, mineDL.length); put32(b, nob + 0x28, mineDL.length); put32(b, nob + 0x2C, (mineAt - (nob + 0x24)) >>> 0);
  put32(b, nob + 0x38, (strName - nob) >>> 0);
  put32(b, nob + 0x3C, newIdx);
  put32(b, nob + 0x40, nMine * 3); put32(b, nob + 0x44, nMine);
  // 3. the draw list with an entry for the new object right after the part's
  const listStart = drawList.data;
  let q = listStart;
  while (d0[q] === 4) q += 8;
  const oldList = d0.slice(listStart, q), ins = drawAt - listStart + 8, entry = new Uint8Array(8);
  entry[0] = 4; put16(entry, 1, first.materialIndex); put16(entry, 3, newIdx); put16(entry, 5, bone); entry[7] = prio;
  const list = new Uint8Array(oldList.length + 8 + 1);
  list.set(oldList.subarray(0, ins)); list.set(entry, ins); list.set(oldList.subarray(ins), ins + 8); list[list.length - 1] = 1;
  g.align(4);
  const listAt = g.put(list);
  const di = defs.indexOf(drawList) + 1;
  put32(g.b, defsAt + 8 + 16 * di + 12, (listAt - defsAt) >>> 0);
  // 4. the Objects dictionary with the new object
  g.align(4);
  const oNames = objs.map(x => x.name).concat([newName]);
  const oDictAt = g.n;
  g.put(dictBytes(oDictAt, objs.map(x => x.nameAbs).concat([strName]), objs.map(x => x.data).concat([nob]), dictTree(oNames.map(latin1))));
  g.align(32);
  const res = g.result(), e = res.length;
  put32(res, m + 16 + 4 * NAMES.indexOf('Objects'), (oDictAt - m) >>> 0);
  put32(res, m + 4, e - m);
  put32(res, bres + 8, e - bres);
  put32(res, 0x15C, e - bres);
  put32(res, drawList.name === 'DrawXlu' ? 0x2C : 0x28, (list.length - 1) / 8);        // and the solid / see-through draws
  return { data: res, uvBox: first.uvBox, material: first.material, materialIndex: first.materialIndex, object: newName, objectIndex: newIdx, moved: nMine, kept: nKeep };
}
