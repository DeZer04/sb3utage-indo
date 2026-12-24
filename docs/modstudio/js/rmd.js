// MT rModel ("\0DMR" v56) around a Nintendo MDL0 v11: what the viewer and the editors need.
//   DMR: +0x0C texture count, +0x18/+0x1C joint/node counts, +0x30 joint number -> table, +0x130 joint records
//   (u8 joint, u8 parent record, u8 symmetric, u8 record, u16 node, u16 matrix id, f32 radius, length, offset xyz),
//   +0x134 local / +0x138 inverse-bind matrices (4x4, row vectors), +0x140 node table, +0x148 texture path table
//   (count x {u32 0, u32 offset of a zero-terminated ARC path}), +0x154/+0x15C BRRES offset/size.
//   MDL0: bones (bind = model-space 3x4), matrix ids (bones and NodeMix envelopes), materials and their texture
//   layers, objects (vertex arrays + GX display lists with matrix loads), DrawOpa/DrawXlu (material per object).
import { be16, be32, s32, s16, f32, cstr, latin1, put32 } from './bin.js';
import { parseGX } from './gx.js';

const SECTIONS = ['Defs', 'Bones', 'Vertices', 'Normals', 'Colors', 'UVs', 'FurVec', 'FurPos', 'Materials', 'Shaders',
  'Objects', 'Textures', 'Palettes', 'UserData'];

function resDict(d, o) {
  const n = be32(d, o + 4), out = [];
  for (let i = 1; i <= n; i++) {
    const e = o + 8 + i * 16;
    out.push({ name: cstr(d, o + s32(d, e + 8)), off: o + s32(d, e + 12) });
  }
  return out;
}

/** The DMR wrapper alone (cheap): texture paths, joints, BRRES range. */
export function parseWrapper(d) {
  if (d[1] !== 0x44 || d[2] !== 0x4D || d[3] !== 0x52) throw new Error('not an RMD (DMR) member');
  const w = { version: be32(d, 4), texCount: be32(d, 0x0C), joints: be32(d, 0x18), nodes: be32(d, 0x1C) };
  const tab = be32(d, 0x148);
  w.texTable = tab;
  w.texPaths = [];
  for (let i = 0; i < w.texCount; i++) w.texPaths.push(cstr(d, be32(d, tab + 8 * i + 4)));
  w.bres = be32(d, 0x154); w.bresSize = be32(d, 0x15C);
  const rec = be32(d, 0x130), loc = be32(d, 0x134);
  w.records = [];
  for (let i = 0; i < w.joints; i++) {
    const o = rec + 0x1C * i, l = loc + 0x40 * i, local = new Float32Array(16);
    for (let k = 0; k < 16; k++) local[k] = f32(d, l + 4 * k);
    w.records.push({ joint: d[o], parent: d[o + 1], sym: d[o + 2], index: d[o + 3], node: be16(d, o + 4), mtx: be16(d, o + 6),
      offset: [f32(d, o + 16), f32(d, o + 20), f32(d, o + 24)], local });
  }
  return w;
}

/** Rewrite the texture path table (+0x148): same count; the strings are rebuilt in place when they fit, else the
 *  table + strings move to the end of the member (32-aligned) and +0x148 is repointed. */
export function setTexPaths(d, paths) {
  const w = parseWrapper(d);
  if (paths.length !== w.texCount) throw new Error('texture count differs');
  const enc = paths.map(p => latin1(p));
  const need = 8 * paths.length + enc.reduce((n, s) => n + ((s.length + 4) & ~3), 0);
  // the current block: table + strings up to the BRRES (or the next header block)
  const start = w.texTable;
  let have = 0;
  for (const off of [w.bres, be32(d, 0x14C), be32(d, 0x150)]) if (off > start && (!have || off - start < have)) have = off - start;
  let out, at;
  if (need <= have) { out = new Uint8Array(d); at = start; out.fill(0, start, start + have); }
  else {
    const base = (d.length + 31) & ~31;
    out = new Uint8Array(base + ((need + 31) & ~31)); out.set(d); at = base; put32(out, 0x148, at);
  }
  let s = at + 8 * paths.length;
  enc.forEach((b, i) => {
    put32(out, at + 8 * i, 0); put32(out, at + 8 * i + 4, s);
    out.set(b, s); s += (b.length + 4) & ~3;
  });
  return out;
}

// ------------------------------------------------------------------------------------------------ MDL0
function readArray(d, o, kind) {
  const dataOff = o + s32(d, o + 8), index = be32(d, o + 0x10);
  if (kind === 'clr') {
    const comp = be32(d, o + 0x14), fmt = be32(d, o + 0x18), stride = d[o + 0x1C], count = be16(d, o + 0x1E);
    return { index, comp, fmt, stride, count, dataOff };
  }
  const comp = be32(d, o + 0x14), type = be32(d, o + 0x18), frac = d[o + 0x1C], stride = d[o + 0x1D], count = be16(d, o + 0x1E);
  const n = kind === 'pos' ? (comp ? 3 : 2) : kind === 'nrm' ? (comp ? 9 : 3) : (comp ? 2 : 1);
  const out = new Float32Array(count * n), scale = 1 / (1 << frac);
  for (let i = 0; i < count; i++) {
    let p = dataOff + i * stride;
    for (let k = 0; k < n; k++) {
      let v;
      switch (type) {
        case 0: v = d[p]; p += 1; break;
        case 1: v = (d[p] << 24) >> 24; p += 1; break;
        case 2: v = be16(d, p); p += 2; break;
        case 3: v = s16(d, p); p += 2; break;
        default: v = f32(d, p); p += 4;
      }
      out[i * n + k] = type === 4 ? v : v * scale;
    }
  }
  return { index, n, count, data: out };
}

export function readColor(d, a, i, out, o) {
  let p = a.dataOff + i * a.stride, r, g, b, al = 255;
  switch (a.fmt) {
    case 0: { const v = be16(d, p); r = (v >> 11) * 255 / 31; g = ((v >> 5) & 63) * 255 / 63; b = (v & 31) * 255 / 31; break; }
    case 1: case 2: r = d[p]; g = d[p + 1]; b = d[p + 2]; break;
    case 3: { const v = be16(d, p); r = (v >> 12) * 17; g = ((v >> 8) & 15) * 17; b = ((v >> 4) & 15) * 17; al = (v & 15) * 17; break; }
    case 4: { const v = (d[p] << 16) | (d[p + 1] << 8) | d[p + 2]; r = (v >> 18) * 255 / 63; g = ((v >> 12) & 63) * 255 / 63; b = ((v >> 6) & 63) * 255 / 63; al = (v & 63) * 255 / 63; break; }
    default: r = d[p]; g = d[p + 1]; b = d[p + 2]; al = d[p + 3];
  }
  out[o] = r / 255; out[o + 1] = g / 255; out[o + 2] = b / 255; out[o + 3] = al / 255;
}

function vcdRegs(d, ob) {
  const size2 = be32(d, ob + 0x1C);
  let p = ob + 0x18 + s32(d, ob + 0x20);
  const end = p + size2, regs = {};
  while (p < end) {
    if (d[p] === 0x08) { regs[d[p + 1]] = be32(d, p + 2); p += 6; }
    else if (d[p] === 0x10) { p += 5 + 4 * (be16(d, p + 1) + 1); }
    else p++;
  }
  return regs;
}

/** attribute layout of a polygon: [{name, size}] in GX order */
function layout(regs) {
  const lo = regs[0x50] || 0, hi = regs[0x60] || 0, out = [];
  if (lo & 1) out.push(['pnmtx', 1]);
  for (let t = 0; t < 8; t++) if ((lo >> (1 + t)) & 1) out.push(['texmtx' + t, 1]);
  const size = { 2: 1, 3: 2 };
  for (const [nm, sh] of [['pos', 9], ['nrm', 11], ['clr0', 13], ['clr1', 15]]) {
    const t = (lo >> sh) & 3;
    if (t === 1) throw new Error('direct ' + nm + ' attributes are not supported');
    if (t) out.push([nm, size[t]]);
  }
  for (let t = 0; t < 8; t++) {
    const ty = (hi >> (2 * t)) & 3;
    if (ty === 1) throw new Error('direct uv attributes are not supported');
    if (ty) out.push(['uv' + t, size[ty]]);
  }
  return out;
}

/** bytes per vertex in an object's display list (its attribute index sizes, from the CP VCD registers) */
export function vertexSize(d, ob) { return layout(vcdRegs(d, ob)).reduce((n, [, sz]) => n + sz, 0); }

const mat3x4 = (d, o) => { const m = new Float32Array(12); for (let k = 0; k < 12; k++) m[k] = f32(d, o + 4 * k); return m; };
const xf = (m, x, y, z) => [m[0] * x + m[1] * y + m[2] * z + m[3], m[4] * x + m[5] * y + m[6] * z + m[7], m[8] * x + m[9] * y + m[10] * z + m[11]];
const xfn = (m, x, y, z) => { const a = m[0] * x + m[1] * y + m[2] * z, b = m[4] * x + m[5] * y + m[6] * z, c = m[8] * x + m[9] * y + m[10] * z, l = Math.hypot(a, b, c) || 1; return [a / l, b / l, c / l]; };

/** Parse the whole model. Geometry is decoded to model space (bind pose) with up to 4 skin influences. */
export function parseRmd(d) {
  const w = parseWrapper(d);
  let m = -1;
  for (let i = w.bres; i < d.length - 4; i += 4) if (d[i] === 0x4D && d[i + 1] === 0x44 && d[i + 2] === 0x4C && d[i + 3] === 0x30) { m = i; break; }
  if (m < 0) throw new Error('MDL0 not found');
  const secs = {};
  SECTIONS.forEach((nm, i) => { const r = s32(d, m + 16 + 4 * i); if (r > 0) secs[nm] = resDict(d, m + r); });
  const info = m + 0x4C, numViewMtx = be32(d, info + 0x1C);
  const tab = info + s32(d, info + 0x24), nMtx = be32(d, tab);
  const mtxToBone = new Int32Array(nMtx);
  for (let i = 0; i < nMtx; i++) mtxToBone[i] = s32(d, tab + 4 + 4 * i);

  // bones
  const bones = [];
  const boneAt = new Map();
  for (const { name, off } of secs.Bones || []) {
    const b = { name, off, index: be32(d, off + 0x0C), mtx: be32(d, off + 0x10), flags: be32(d, off + 0x14),
      scale: [f32(d, off + 0x20), f32(d, off + 0x24), f32(d, off + 0x28)],
      rot: [f32(d, off + 0x2C), f32(d, off + 0x30), f32(d, off + 0x34)],
      trans: [f32(d, off + 0x38), f32(d, off + 0x3C), f32(d, off + 0x40)],
      bind: mat3x4(d, off + 0x70), parentOff: s32(d, off + 0x5C) ? off + s32(d, off + 0x5C) : 0 };
    bones.push(b); boneAt.set(off, b);
  }
  bones.sort((a, b) => a.index - b.index);
  for (const b of bones) b.parent = b.parentOff ? boneAt.get(b.parentOff).index : -1;
  const boneOfMtx = id => (id < nMtx && mtxToBone[id] >= 0 ? mtxToBone[id] : -1);

  // NodeMix: envelopes (matrix id -> [[bone index, weight]])
  const blends = new Map();
  const defs = Object.fromEntries((secs.Defs || []).map(e => [e.name, e.off]));
  if (defs.NodeMix !== undefined) {
    let p = defs.NodeMix;
    for (;;) {
      const op = d[p++];
      if (op === 1) break;
      if (op === 5) { p += 4; continue; }
      if (op !== 3) throw new Error('NodeMix op ' + op);
      const id = be16(d, p), n = d[p + 2]; p += 3;
      const ws = [];
      for (let k = 0; k < n; k++) { ws.push([boneOfMtx(be16(d, p)), f32(d, p + 2)]); p += 6; }
      blends.set(id, ws);
    }
  }
  const draws = [];
  for (const [nm, xlu] of [['DrawOpa', false], ['DrawXlu', true]]) {
    if (defs[nm] === undefined) continue;
    let p = defs[nm];
    while (d[p] === 4) { draws.push({ mat: be16(d, p + 1), obj: be16(d, p + 3), bone: be16(d, p + 5), prio: d[p + 7], xlu }); p += 8; }
  }

  // materials
  const materials = [];
  for (const { name, off } of secs.Materials || []) {
    const nl = be32(d, off + 0x2C), lo = off + s32(d, off + 0x30), layers = [];
    for (let k = 0; k < nl; k++) {
      const L = lo + 0x34 * k;
      layers.push({ tex: cstr(d, L + s32(d, L)), map: be32(d, L + 0x10), wrapS: be32(d, L + 0x18), wrapT: be32(d, L + 0x1C),
        minFilter: be32(d, L + 0x20), magFilter: be32(d, L + 0x24) });
    }
    let gx = null;
    try { gx = parseGX(d, off); } catch (e) { gx = null; }
    materials.push({ name, index: be32(d, off + 0x0C), xlu: (be32(d, off + 0x10) & 0x80000000) !== 0,
      cull: be32(d, off + 0x18), layers, gx });
  }
  materials.sort((a, b) => a.index - b.index);

  // vertex arrays by their index field
  const arrays = kind => {
    const out = new Map();
    for (const { off } of secs[{ pos: 'Vertices', nrm: 'Normals', clr: 'Colors', uv: 'UVs' }[kind]] || []) {
      const a = readArray(d, off, kind); out.set(a.index, a);
    }
    return out;
  };
  const P = arrays('pos'), N = arrays('nrm'), C = arrays('clr'), U = arrays('uv');

  const objects = [];
  for (const { name, off: ob } of secs.Objects || []) {
    const o = { name, index: be32(d, ob + 0x3C), single: s32(d, ob + 0x08) };
    const lay = layout(vcdRegs(d, ob));
    const vsz = lay.reduce((n, [, s]) => n + s, 0);
    const pa = P.get(s16(d, ob + 0x48)), na = N.get(s16(d, ob + 0x4A)), ca = C.get(s16(d, ob + 0x4C)), ua = U.get(s16(d, ob + 0x50)), ub = U.get(s16(d, ob + 0x52));
    const has = nm => lay.some(([n]) => n === nm);
    const psz2 = be32(d, ob + 0x28);
    let p = ob + 0x24 + s32(d, ob + 0x2C);
    const end = p + psz2, slot = new Int32Array(10).fill(o.single), corners = [];
    const tri = [];
    while (p < end) {
      const op = d[p++];
      if (op === 0) continue;
      if (op === 0x20 || op === 0x28 || op === 0x30 || op === 0x38) {
        const idx = be16(d, p), addr = be16(d, p + 2); p += 4;
        if (op === 0x20) slot[Math.floor((addr & 0xFFF) / 12)] = idx;
        continue;
      }
      if (op !== 0x90 && op !== 0x98 && op !== 0xA0) throw new Error(`${name}: display list op ${op.toString(16)}`);
      const n = be16(d, p); p += 2;
      const pts = [];
      for (let k = 0; k < n; k++) {
        const a = {};
        let q = p;
        for (const [nm, s] of lay) { a[nm] = s === 1 ? d[q] : be16(d, q); q += s; }
        p += vsz;
        a.mtx = 'pnmtx' in a ? slot[a.pnmtx / 3] : o.single;
        pts.push(a);
      }
      // GX front faces wind clockwise; emitted counter-clockwise here (three.js / GL front faces), so the vertex
      // normals and the faces agree and back-face culling removes the real back faces
      if (op === 0x90) for (let k = 0; k + 2 < n; k += 3) tri.push(pts[k], pts[k + 2], pts[k + 1]);
      else if (op === 0x98) for (let k = 0; k + 2 < n; k++) { if (k & 1) tri.push(pts[k], pts[k + 1], pts[k + 2]); else tri.push(pts[k], pts[k + 2], pts[k + 1]); }
      else for (let k = 1; k + 1 < n; k++) tri.push(pts[0], pts[k + 1], pts[k]);
    }
    // unique vertices
    const keyOf = a => `${a.pos},${a.nrm},${a.clr0},${a.uv0},${a.uv1},${a.mtx}`;
    const map = new Map(), verts = [], index = new Uint32Array(tri.length);
    tri.forEach((a, i) => { const k = keyOf(a); let v = map.get(k); if (v === undefined) { v = verts.length; map.set(k, v); verts.push(a); } index[i] = v; });
    const nv = verts.length;
    const pos = new Float32Array(nv * 3), nrm = has('nrm') && na ? new Float32Array(nv * 3) : null;
    const uv = has('uv0') && ua ? new Float32Array(nv * 2) : null, uv1 = has('uv1') && ub ? new Float32Array(nv * 2) : null, col = has('clr0') && ca ? new Float32Array(nv * 4) : null;
    const skinI = new Uint16Array(nv * 4), skinW = new Float32Array(nv * 4), uvi = new Int32Array(nv).fill(-1);
    verts.forEach((a, i) => {
      const env = blends.get(a.mtx), bone = env ? -1 : boneOfMtx(a.mtx);
      let x = pa.data[a.pos * pa.n], y = pa.data[a.pos * pa.n + 1], z = pa.n > 2 ? pa.data[a.pos * pa.n + 2] : 0;
      let nx = 0, ny = 0, nz = 1;
      if (nrm) { nx = na.data[a.nrm * na.n]; ny = na.data[a.nrm * na.n + 1]; nz = na.data[a.nrm * na.n + 2]; }
      if (!env && bone >= 0) {                       // rigid: stored in the bone's space
        const B = bones[bone].bind;
        [x, y, z] = xf(B, x, y, z);
        if (nrm) [nx, ny, nz] = xfn(B, nx, ny, nz);
      }
      pos.set([x, y, z], i * 3);
      if (nrm) nrm.set([nx, ny, nz], i * 3);
      if (uv) { uv[i * 2] = ua.data[a.uv0 * ua.n]; uv[i * 2 + 1] = ua.n > 1 ? ua.data[a.uv0 * ua.n + 1] : 0; uvi[i] = a.uv0; }
      if (uv1) { uv1[i * 2] = ub.data[a.uv1 * ub.n]; uv1[i * 2 + 1] = ub.n > 1 ? ub.data[a.uv1 * ub.n + 1] : 0; }
      if (col) readColor(d, ca, a.clr0, col, i * 4);
      if (env) {
        const ws = env.filter(([b]) => b >= 0).sort((p0, p1) => p1[1] - p0[1]).slice(0, 4);
        const sum = ws.reduce((s, [, wt]) => s + wt, 0) || 1;
        ws.forEach(([b, wt], k) => { skinI[i * 4 + k] = b; skinW[i * 4 + k] = wt / sum; });
      } else { skinI[i * 4] = Math.max(0, bone); skinW[i * 4] = 1; }
    });
    o.geometry = { pos, nrm, uv, uv1, col, skinI, skinW, index, uvi };
    o.tris = tri.length / 3;
    objects.push(o);
  }
  objects.sort((a, b) => a.index - b.index);
  const textures = (secs.Textures || []).map(e => e.name);
  return { wrapper: w, bones, mtxToBone, blends, materials, objects, draws, textures, numViewMtx };
}
