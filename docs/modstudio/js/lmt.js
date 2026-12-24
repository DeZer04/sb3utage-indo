// LMT v56 motions (Sengoku Basara 3 Utage, Wii, big-endian) and posing an RMD skeleton with them.
//   header "\0TML" u16 version u16 count, u32 motion offsets[count] (0 = none)
//   motion: u32 track table, u32 track count, u32 frames, u32 loop frame, ...
//   track (0x24): u8 joint, u8 joint type, u8 usage (0 rotation, 1 position, 2 scale, 4 root position),
//                 u8 buffer type, f32 weight, u32 buffer size, u32 buffer offset, f32 ref[4], u32 extremes offset
//   buffers: 1 vec3 constant (ref), 2 quat constant (ref), 3 vec3 f32 + u32 frames, 4 vec3 u16 + u16 frames,
//            5 vec3 u8 + u8 frames, 6 quat 4 x 14 bit + 8 bit frames (u64), 7 quat 4 x 7 bit + 4 bit frames (u32)
//   types 4/5/7: min + range * (c - 8) / span, as the game reads them (lmtdoc.js QUANT)
import { be16, be32, f32 } from './bin.js';
import { QBIAS, QUANT } from './lmtdoc.js';

/** the game's value of code c of a type 4/5/7 key (type 7 converts c - 8 unsigned: below 8 the joint spins, as in the game) */
const deq = (type, ext, k, c) => ext[4 + k] + ext[k] * (type === 7 ? (c - QBIAS) >>> 0 : c - QBIAS) / QUANT[type].span;

export function listMotions(d) {
  if (!(d[1] === 0x54 && d[2] === 0x4D && d[3] === 0x4C)) throw new Error('not an LMT');
  const n = be16(d, 6), out = [];
  for (let i = 0; i < n; i++) {
    const o = be32(d, 8 + 4 * i);
    if (o) out.push({ index: i, off: o, tracks: be32(d, o + 4), frames: be32(d, o + 8), loop: be32(d, o + 12) });
  }
  return out;
}

function vecKeys(d, t) {
  if (t.type === 1) return [[0, t.ref.slice(0, 3)]];
  const out = [];
  let f = 0, p = t.off;
  const end = t.off + t.size;
  const ext = t.ext ? Array.from({ length: 8 }, (_, k) => f32(d, t.ext + 4 * k)) : null;
  while (p < end) {
    if (t.type === 3) { out.push([f, [f32(d, p), f32(d, p + 4), f32(d, p + 8)]]); f += be32(d, p + 12); p += 16; }
    else if (t.type === 4) {
      out.push([f, [0, 1, 2].map(k => deq(4, ext, k, be16(d, p + 2 * k)))]); f += be16(d, p + 6); p += 8;
    } else if (t.type === 5) {
      out.push([f, [0, 1, 2].map(k => deq(5, ext, k, d[p + k]))]); f += d[p + 3]; p += 4;
    } else throw new Error('LMT vector buffer type ' + t.type);
  }
  return out;
}

function quatKeys(d, t) {
  if (t.type === 2) return [[0, t.ref.slice(0, 4)]];
  const out = [];
  let f = 0, p = t.off;
  const end = t.off + t.size;
  if (t.type === 6) {
    while (p < end) {
      const hi = be32(d, p), lo = be32(d, p + 4);
      // 64 bits: [8 frames][14 x][14 y][14 z][14 w]
      const big = (BigInt(hi) << 32n) | BigInt(lo);
      const c = [42n, 28n, 14n, 0n].map(s => { const v = Number((big >> s) & 0x3FFFn); return (v & 0x2000 ? v - 0x4000 : v) / 4096; });
      out.push([f, c]); f += hi >>> 24; p += 8;
    }
  } else if (t.type === 7) {
    const ext = Array.from({ length: 8 }, (_, k) => f32(d, t.ext + 4 * k));
    while (p < end) {
      const v = be32(d, p);
      out.push([f, [21, 14, 7, 0].map((s, k) => deq(7, ext, k, (v >>> s) & 0x7F))]);
      f += v >>> 28; p += 4;
    }
  } else throw new Error('LMT rotation buffer type ' + t.type);
  return out;
}

/** Decoded motion: {frames, loop, tracks: [{joint, usage, keys: [[frame, values]]}]} */
export function readMotion(d, m) {
  const tracks = [];
  const toff = be32(d, m.off);
  for (let i = 0; i < m.tracks; i++) {
    const o = toff + 0x24 * i;
    const t = { joint: d[o], jtype: d[o + 1], usage: d[o + 2], type: d[o + 3], weight: f32(d, o + 4), size: be32(d, o + 8),
      off: be32(d, o + 12), ref: [f32(d, o + 16), f32(d, o + 20), f32(d, o + 24), f32(d, o + 28)], ext: be32(d, o + 32) };
    try {
      t.keys = t.usage === 0 || t.usage === 3 ? quatKeys(d, t) : vecKeys(d, t);
      tracks.push(t);
    } catch (e) { /* an unknown buffer type: the joint keeps its rest pose */ }
  }
  return { index: m.index, frames: m.frames, loop: m.loop, tracks };
}

function nlerp(a, b, t) {
  const s = a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3] < 0 ? -1 : 1;
  const q = [0, 1, 2, 3].map(k => a[k] + t * (s * b[k] - a[k]));
  const l = Math.hypot(...q) || 1;
  return q.map(v => v / l);
}

export function sampleKeys(keys, fr, quat) {
  if (keys.length === 1 || fr <= keys[0][0]) return keys[0][1];
  for (let i = 0; i + 1 < keys.length; i++) {
    const [f0, v0] = keys[i], [f1, v1] = keys[i + 1];
    if (fr <= f1) {
      const t = f1 > f0 ? (fr - f0) / (f1 - f0) : 0;
      return quat ? nlerp(v0, v1, t) : v0.map((v, k) => v + t * (v1[k] - v));
    }
  }
  return keys[keys.length - 1][1];
}

// ------------------------------------------------------------------------------------------------ posing
// Column-vector 4x4 matrices as Float64Array(16), column-major (three.js layout).
export function mul(a, b) {
  const o = new Float64Array(16);
  for (let c = 0; c < 4; c++) for (let r = 0; r < 4; r++) {
    let s = 0;
    for (let k = 0; k < 4; k++) s += a[k * 4 + r] * b[c * 4 + k];
    o[c * 4 + r] = s;
  }
  return o;
}
export function compose(t, q, s) {
  const [x, y, z, w] = q, o = new Float64Array(16);
  const x2 = x + x, y2 = y + y, z2 = z + z, xx = x * x2, xy = x * y2, xz = x * z2, yy = y * y2, yz = y * z2, zz = z * z2;
  const wx = w * x2, wy = w * y2, wz = w * z2;
  o[0] = (1 - (yy + zz)) * s[0]; o[1] = (xy + wz) * s[0]; o[2] = (xz - wy) * s[0];
  o[4] = (xy - wz) * s[1]; o[5] = (1 - (xx + zz)) * s[1]; o[6] = (yz + wx) * s[1];
  o[8] = (xz + wy) * s[2]; o[9] = (yz - wx) * s[2]; o[10] = (1 - (xx + yy)) * s[2];
  o[12] = t[0]; o[13] = t[1]; o[14] = t[2]; o[15] = 1;
  return o;
}
/** MDL0 3x4 (row-major, column vectors) -> column-major 4x4 */
export function from34(m) {
  return Float64Array.from([m[0], m[4], m[8], 0, m[1], m[5], m[9], 0, m[2], m[6], m[10], 0, m[3], m[7], m[11], 1]);
}
/** DMR local 4x4 (row vectors, row-major, translation in the last row) -> column-major column-vector = same numbers */
export const fromRowVec = l => Float64Array.from(l);

export function invert(m) {
  const [a00, a01, a02, a03, a10, a11, a12, a13, a20, a21, a22, a23, a30, a31, a32, a33] = m;
  const b00 = a00 * a11 - a01 * a10, b01 = a00 * a12 - a02 * a10, b02 = a00 * a13 - a03 * a10, b03 = a01 * a12 - a02 * a11;
  const b04 = a01 * a13 - a03 * a11, b05 = a02 * a13 - a03 * a12, b06 = a20 * a31 - a21 * a30, b07 = a20 * a32 - a22 * a30;
  const b08 = a20 * a33 - a23 * a30, b09 = a21 * a32 - a22 * a31, b10 = a21 * a33 - a23 * a31, b11 = a22 * a33 - a23 * a32;
  let det = b00 * b11 - b01 * b10 + b02 * b09 + b03 * b08 - b04 * b07 + b05 * b06;
  if (!det) return Float64Array.from([1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1]);
  det = 1 / det;
  return Float64Array.from([
    (a11 * b11 - a12 * b10 + a13 * b09) * det, (a02 * b10 - a01 * b11 - a03 * b09) * det, (a31 * b05 - a32 * b04 + a33 * b03) * det, (a22 * b04 - a21 * b05 - a23 * b03) * det,
    (a12 * b08 - a10 * b11 - a13 * b07) * det, (a00 * b11 - a02 * b08 + a03 * b07) * det, (a32 * b02 - a30 * b05 - a33 * b01) * det, (a20 * b05 - a22 * b02 + a23 * b01) * det,
    (a10 * b10 - a11 * b08 + a13 * b06) * det, (a01 * b08 - a00 * b10 - a03 * b06) * det, (a30 * b04 - a31 * b02 + a33 * b00) * det, (a21 * b02 - a20 * b04 - a23 * b00) * det,
    (a11 * b07 - a10 * b09 - a12 * b06) * det, (a00 * b09 - a01 * b07 + a02 * b06) * det, (a31 * b01 - a30 * b03 - a32 * b00) * det, (a20 * b03 - a21 * b01 + a22 * b00) * det]);
}

function quatOf(m) {          // rotation part of a column-major matrix (unit scale assumed)
  const m00 = m[0], m11 = m[5], m22 = m[10], tr = m00 + m11 + m22;
  let x, y, z, w;
  if (tr > 0) { const s = 0.5 / Math.sqrt(tr + 1); w = 0.25 / s; x = (m[6] - m[9]) * s; y = (m[8] - m[2]) * s; z = (m[1] - m[4]) * s; }
  else if (m00 > m11 && m00 > m22) { const s = 2 * Math.sqrt(1 + m00 - m11 - m22); w = (m[6] - m[9]) / s; x = 0.25 * s; y = (m[4] + m[1]) / s; z = (m[8] + m[2]) / s; }
  else if (m11 > m22) { const s = 2 * Math.sqrt(1 + m11 - m00 - m22); w = (m[8] - m[2]) / s; x = (m[4] + m[1]) / s; y = 0.25 * s; z = (m[9] + m[6]) / s; }
  else { const s = 2 * Math.sqrt(1 + m22 - m00 - m11); w = (m[1] - m[4]) / s; x = (m[8] + m[2]) / s; y = (m[9] + m[6]) / s; z = 0.25 * s; }
  return [x, y, z, w];
}

/**
 * A poser for one parsed RMD: world matrices (column-major 4x4, model space) of every MDL0 bone, at rest or in a motion
 * frame. Bones driven by a DMR joint record follow the record hierarchy; the others keep their bind offset from the
 * MDL0 parent.
 */
export class Poser {
  constructor(model) {
    this.model = model;
    const bones = model.bones;
    this.bind = bones.map(b => from34(b.bind));
    this.invBind = this.bind.map(invert);
    this.localBind = bones.map((b, i) => (b.parent >= 0 ? mul(this.invBind[b.parent], this.bind[i]) : this.bind[i]));
    this.recs = model.wrapper.records;
    this.recOfBone = new Int32Array(bones.length).fill(-1);
    this.recs.forEach((r, i) => { if (r.node < bones.length) this.recOfBone[r.node] = i; });
    this.byJoint = new Map(this.recs.map((r, i) => [r.joint, i]));
    this.restLocal = this.recs.map(r => fromRowVec(r.local));
    this.restQ = this.restLocal.map(quatOf);
  }
  /** world matrices of the bones; `motion` from readMotion() or null for the rest pose (= MDL0 bind) */
  pose(motion, frame, { root = false, follow = null } = {}) {
    const bones = this.model.bones, n = bones.length;
    if (!motion) return this.bind;
    const tr = new Map();
    for (const t of motion.tracks) {
      if (t.usage === 4 && !root) continue;
      const ri = this.byJoint.get(t.joint);
      if (ri === undefined) continue;
      let e = tr.get(ri);
      if (!e) tr.set(ri, (e = {}));
      if (t.usage === 0) {
        // unit length: a key of the 7-bit type decodes slightly off it, and the game plays it normalised
        const q = sampleKeys(t.keys, frame, true), l = Math.hypot(q[0], q[1], q[2], q[3]) || 1;
        e.q = [q[0] / l, q[1] / l, q[2] / l, q[3] / l];
      }
      else if (t.usage === 1 || t.usage === 4) e.t = sampleKeys(t.keys, frame, false);
      else if (t.usage === 2) e.s = sampleKeys(t.keys, frame, false);
    }
    const recWorld = new Array(this.recs.length).fill(null);
    const world = new Array(n).fill(null);
    const boneWorld = i => {
      if (world[i]) return world[i];
      if (follow && follow.has(i)) return (world[i] = follow.get(i));   // a bone that rides on another model's (close-up parts)
      const ri = this.recOfBone[i];
      if (ri >= 0) world[i] = recW(ri);
      else world[i] = bones[i].parent >= 0 ? mul(boneWorld(bones[i].parent), this.localBind[i]) : this.bind[i];
      return world[i];
    };
    const recW = ri => {
      if (recWorld[ri]) return recWorld[ri];
      if (follow && follow.has(this.recs[ri].node)) return (recWorld[ri] = follow.get(this.recs[ri].node));
      const r = this.recs[ri], e = tr.get(ri) || {}, rl = this.restLocal[ri];
      const local = e.q || e.t || e.s
        ? compose(e.t || [rl[12], rl[13], rl[14]], e.q || this.restQ[ri], e.s || [1, 1, 1])
        : rl;
      let parent;
      if (r.parent !== 0xFF && r.parent < this.recs.length) parent = recW(r.parent);
      else {
        const b = this.recs[ri].node < n ? bones[this.recs[ri].node].parent : -1;
        parent = b >= 0 ? boneWorld(b) : null;
      }
      recWorld[ri] = parent ? mul(parent, local) : local;
      return recWorld[ri];
    };
    for (let i = 0; i < n; i++) boneWorld(i);
    return world;
  }
}
