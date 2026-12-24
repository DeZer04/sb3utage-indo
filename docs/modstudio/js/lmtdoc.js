// LMT v56 motion lists (Sengoku Basara 3 Utage, Wii, big-endian) as a document: every byte read into a structure and
// written back (the same bytes for an unchanged file), key buffers decoded and encoded, and the motion edits of the
// Gerakan tab (copy + retarget, speed, trim, loop frame, key edits). Pure functions: browser and Node.
//
// File layout (as the game's files are written; tools/modstudio/test_lmtdoc.mjs checks every LMT of the disc):
//   0x00 "\0TML", u16 version (56), u16 slot count n, u32 motion offset[n] (0 = empty slot), zero pad to 16
//   motion headers, 0x150 each, in slot order:
//     +0x00 u32 track table offset  +0x04 u32 track count  +0x08 u32 frames
//     +0x0C u32 loop frame: 0 = loops from the start, k = loops from frame k, 0xFFFFFFFF = plays once and holds
//     +0x10 f32 end position[4]: the root position (joint 255) at the last frame, w 0 (unquantised; the game takes
//           the root motion across the loop seam from it)
//     +0x20 f32 end rotation[4]: quaternion, (0, 0, 0, 1) in every player file
//     +0x30 4 event groups of 0x48: u16 remap[32], u32 event count, u32 event offset
//   then per motion, in slot order: its track table (0x24 per track), each track's key buffer followed by its extremes,
//   then its four event lists. No padding between them.
// Track (0x24): u8 joint (255 = the character's root), u8 joint type (0), u8 usage, u8 buffer type, f32 weight (1),
//   u32 buffer size, u32 buffer offset, f32 ref[4], u32 extremes offset (0 = none).
//   usage: 0 local rotation, 1 local position, 2 local scale, 3 root rotation, 4 root position (root motion), 5 root scale
//   buffer types: 1 vec3 constant (ref), 2 quat constant (ref), 3 vec3 f32 + u32 frames, 4 vec3 u16 + u16 frames,
//     5 vec3 u8 + u8 frames, 6 quat 4 x 14 bit (/4096) + 8 bit frames (one u64), 7 quat 4 x 7 bit + 4 bit frames (u32)
//   Types 4, 5, 7 scale by the extremes (f32 range[4], f32 min[4]) with codes biased by 8, as the game decodes them
//   (main.dol 0x806CCFC8 / 0x806CD844 / 0x806CFA70): value = min + range * (c - 8) / span, span 65520 / 240 / 112,
//   so c = 8 is the minimum and c = span + 8 the maximum (the game's files use exactly 8..span + 8). Type 7 converts
//   c - 8 UNSIGNED: a code below 8 is read as ~4.3e9 and the joint spins. See QUANT.
//   Every key stores the frames to the next key; the last key 0; together they make frames - 1.
//   ref: the first key unquantised (w of a vector: 1 for positions, 0 for scales).
// Events: run-length (u32 bits, u32 frames), the runs add up to the motion's frames. A rising bit fires once.
//   group 0: game state flags (attack windows, cancels ...); group 1: bits 0-27 flags (weapon trails ...), bits 28-31
//   spawn the character's effect (MEF) record remap[bit]; group 2: a few flags; group 3: sounds, bit k plays the
//   character's sound remap[k]. Remap values are numbers in the character's own tables.
// A few files point a track at an earlier motion's identical buffer while their own copy stays in place (alias).
import { be16, be32, f32 } from './bin.js';

const HDR = 0x150, TRACK = 0x24;
export const USAGE = { ROT: 0, POS: 1, SCALE: 2, ROOT_ROT: 3, ROOT_POS: 4, ROOT_SCALE: 5 };
export const ROOT_JOINT = 255;
export const NO_LOOP = 0xFFFFFFFF;
export const isRot = usage => usage === 0 || usage === 3;
const F = new DataView(new ArrayBuffer(4));
const bits32 = v => { F.setFloat32(0, v); return F.getUint32(0); };

// ------------------------------------------------------------------------------------------------ read / write
/** bytes -> {magic, version, slots: [motion | null]} */
export function readLmt(d) {
  if (!(d[1] === 0x54 && d[2] === 0x4D && d[3] === 0x4C)) throw new Error('not an LMT');
  const n = be16(d, 6), slots = new Array(n).fill(null);
  const doc = { magic: d.slice(0, 4), version: be16(d, 4), slots };
  const byOff = new Map();               // buffer / extremes offset -> [track, 'buf' | 'ext'] (for aliases)
  const order = [];
  for (let i = 0; i < n; i++) { const o = be32(d, 8 + 4 * i); if (o) order.push([i, o]); }
  for (const [i, o] of order) {
    const m = { frames: be32(d, o + 8), loop: be32(d, o + 12), end: [], groups: [], tracks: [] };
    for (let k = 0; k < 8; k++) m.end.push(f32(d, o + 16 + 4 * k));
    for (let g = 0; g < 4; g++) {
      const go = o + 0x30 + g * 0x48, remap = [];
      for (let k = 0; k < 32; k++) remap.push(be16(d, go + 2 * k));
      const ec = be32(d, go + 0x40), eo = be32(d, go + 0x44), events = [];
      for (let k = 0; k < ec; k++) events.push([be32(d, eo + 8 * k), be32(d, eo + 8 * k + 4)]);
      m.groups.push({ remap, events, off: eo });
    }
    const toff = be32(d, o), tc = be32(d, o + 4);
    let pos = toff + tc * TRACK;
    for (let t = 0; t < tc; t++) {
      const a = toff + t * TRACK;
      const tr = { joint: d[a], jtype: d[a + 1], usage: d[a + 2], type: d[a + 3], weight: f32(d, a + 4),
        ref: [f32(d, a + 16), f32(d, a + 20), f32(d, a + 24), f32(d, a + 28)], buf: null, ext: null, alias: null };
      const size = be32(d, a + 8), off = be32(d, a + 12), ext = be32(d, a + 32);
      if (size) {
        if (off !== pos) {               // points at an earlier identical copy; its own copy is still at pos
          const to = byOff.get(off);
          if (!to || to[1] !== 'buf') throw new Error(`LMT motion ${i} track ${t}: buffer at ${off.toString(16)} not understood`);
          tr.alias = { buf: to[0] };
        }
        tr.buf = d.slice(pos, pos + size);
        if (!tr.alias) byOff.set(pos, [tr, 'buf']);
        pos += size;
      } else if (off) throw new Error(`LMT motion ${i} track ${t}: offset without size`);
      if (ext) {
        if (ext !== pos) {
          const to = byOff.get(ext);
          if (!to || to[1] !== 'ext') throw new Error(`LMT motion ${i} track ${t}: extremes at ${ext.toString(16)} not understood`);
          (tr.alias || (tr.alias = {})).ext = to[0];
        }
        tr.ext = d.slice(pos, pos + 32);
        if (!(tr.alias && tr.alias.ext)) byOff.set(pos, [tr, 'ext']);
        pos += 32;
      }
      m.tracks.push(tr);
    }
    for (const g of m.groups) {
      if (g.events.length && g.off !== pos) throw new Error(`LMT motion ${i}: events at ${g.off.toString(16)}, expected ${pos.toString(16)}`);
      pos += g.events.length * 8;
      delete g.off;
    }
    m.endsAt = pos;
    slots[i] = m;
  }
  // the regions must follow each other: header, motion headers, then each motion's data
  let pos = order.length ? (8 + 4 * n + 15) & ~15 : 8 + 4 * n;
  for (const [i, o] of order) { if (o !== pos) throw new Error(`LMT motion ${i}: header not in order`); pos += HDR; }
  for (const [i, o] of order) {
    const m = slots[i];
    if (be32(d, o) !== pos) throw new Error(`LMT motion ${i}: track table not in order`);
    pos = m.endsAt; delete m.endsAt;
  }
  if (pos !== d.length) throw new Error(`LMT: ${d.length - pos} bytes after the last motion`);
  return doc;
}

/** {magic, version, slots} -> bytes, in the game's layout */
export function writeLmt(doc) {
  const n = doc.slots.length, used = doc.slots.map((m, i) => [m, i]).filter(([m]) => m);
  let size = used.length ? (8 + 4 * n + 15) & ~15 : 8 + 4 * n;
  const hdrAt = size;
  size += used.length * HDR;
  for (const [m] of used) {
    size += m.tracks.length * TRACK;
    for (const t of m.tracks) size += (t.buf ? t.buf.length : 0) + (t.ext ? 32 : 0);
    for (const g of m.groups) size += g.events.length * 8;
  }
  const out = new Uint8Array(size), v = new DataView(out.buffer);
  out.set(doc.magic || [0, 0x54, 0x4D, 0x4C]);
  v.setUint16(4, doc.version || 56); v.setUint16(6, n);
  const at = new Map();                    // track -> {buf, ext} written offsets
  let pos = hdrAt + used.length * HDR;
  used.forEach(([m, i], k) => {
    const o = hdrAt + k * HDR;
    v.setUint32(8 + 4 * i, o);
    v.setUint32(o, pos); v.setUint32(o + 4, m.tracks.length); v.setUint32(o + 8, m.frames); v.setUint32(o + 12, m.loop >>> 0);
    for (let j = 0; j < 8; j++) v.setFloat32(o + 16 + 4 * j, m.end[j]);
    const toff = pos;
    pos += m.tracks.length * TRACK;
    m.tracks.forEach((t, j) => {
      const a = toff + j * TRACK, w = {};
      out[a] = t.joint; out[a + 1] = t.jtype || 0; out[a + 2] = t.usage; out[a + 3] = t.type;
      v.setFloat32(a + 4, t.weight === undefined ? 1 : t.weight);
      for (let c = 0; c < 4; c++) v.setFloat32(a + 16 + 4 * c, t.ref[c]);
      if (t.buf && t.buf.length) {
        out.set(t.buf, pos); w.buf = pos;
        const al = t.alias && t.alias.buf && at.get(t.alias.buf);
        v.setUint32(a + 8, t.buf.length); v.setUint32(a + 12, al ? al.buf : pos);
        pos += t.buf.length;
      }
      if (t.ext) {
        out.set(t.ext, pos); w.ext = pos;
        const al = t.alias && t.alias.ext && at.get(t.alias.ext);
        v.setUint32(a + 32, al ? al.ext : pos);
        pos += 32;
      }
      at.set(t, w);
    });
    m.groups.forEach((g, j) => {
      const go = o + 0x30 + j * 0x48;
      for (let c = 0; c < 32; c++) v.setUint16(go + 2 * c, g.remap[c] || 0);
      v.setUint32(go + 0x40, g.events.length); v.setUint32(go + 0x44, g.events.length ? pos : 0);
      for (const [b, r] of g.events) { v.setUint32(pos, b >>> 0); v.setUint32(pos + 4, r); pos += 8; }
    });
  });
  return out;
}

/** a motion's own copy: tracks and groups new objects (buffers are never written in place, they may be shared) */
export function cloneMotion(m) {
  return { frames: m.frames, loop: m.loop, end: m.end.slice(),
    groups: m.groups.map(g => ({ remap: g.remap.slice(), events: g.events.map(e => e.slice()) })),
    tracks: m.tracks.map(t => ({ ...t, ref: t.ref.slice(), alias: null })) };
}

/** the same motion data, field by field (aliases and the buffers' bytes compared, not their places) */
export function sameMotion(a, b) {
  if (!a || !b) return a === b;
  if (a.frames !== b.frames || (a.loop >>> 0) !== (b.loop >>> 0) || a.end.some((x, k) => bits32(x) !== bits32(b.end[k]))) return false;
  if (a.tracks.length !== b.tracks.length || JSON.stringify(a.groups) !== JSON.stringify(b.groups)) return false;
  const eq = (x, y) => (!x && !y) || (x && y && x.length === y.length && x.every((v, k) => v === y[k]));
  return a.tracks.every((t, k) => { const u = b.tracks[k]; return t.joint === u.joint && t.usage === u.usage && t.type === u.type &&
    bits32(t.weight) === bits32(u.weight) && t.ref.every((x, c) => bits32(x) === bits32(u.ref[c])) && eq(t.buf, u.buf) && eq(t.ext, u.ext); });
}

// ------------------------------------------------------------------------------------------------ key buffers
const extOf = t => { const v = new DataView(t.ext.buffer, t.ext.byteOffset, 32); return Array.from({ length: 8 }, (_, k) => v.getFloat32(4 * k)); };

/**
 * The quantised buffer types as Utage decodes them (main.dol, read 2026-12-19; constants in .sdata2 at r2 0x808FC1C0):
 *   4: u16 codes, 0x806CCFC8: (c - 8) converted SIGNED (magic 0x808FEDB0), / 65520.0 (0x808FEDB8)
 *   5: u8 codes,  0x806CD844: (c - 8) converted SIGNED, / 240.0 (0x808FEDBC)
 *   7: 7-bit,     0x806CFA70: (c - 8) converted UNSIGNED (magic 0x808FEDA8), / 112.0 (0x808FEDD4)
 *   then value = min + range * that (fmadds; range at extremes +0x00, min at +0x10).
 * The game's own files use codes BIAS .. span + BIAS only (every LMT of the disc). B4S's v67 files use the same bias.
 * Mod Studio up to 1.0.3-beta read and wrote c / top instead (`legacy` below): its own round trips looked right,
 * but in the game a written type-7 code below 8 spins the joint, and every 4/5/7 value is slightly off.
 */
export const QBIAS = 8;
export const QUANT = { 4: { span: 65520, top: 0xFFFF }, 5: { span: 240, top: 0xFF }, 7: { span: 112, top: 0x7F } };

/** the codes of a type 4/5/7 key: [[c per component]] */
export function trackCodes(t) {
  const d = t.buf, out = [];
  if (!QUANT[t.type] || !d) return out;
  for (let p = 0; p < d.length;) {
    if (t.type === 4) { out.push([be16(d, p), be16(d, p + 2), be16(d, p + 4)]); p += 8; }
    else if (t.type === 5) { out.push([d[p], d[p + 1], d[p + 2]]); p += 4; }
    else { const x = be32(d, p); out.push([(x >>> 21) & 0x7F, (x >>> 14) & 0x7F, (x >>> 7) & 0x7F, x & 0x7F]); p += 4; }
  }
  return out;
}

/** the game's value of code c (type 7's unsigned conversion included) */
function dequant(type, c, min, range) {
  const q = c - QBIAS;
  return min + range * (type === 7 ? q >>> 0 : q) / QUANT[type].span;
}

/**
 * a track's keys: [[frame, [values]]] (quaternions xyzw, vectors xyz), as the game reads them.
 * legacy: read types 4/5/7 the way Mod Studio up to 1.0.3-beta wrote them (c / 65535, 255, 127), for repairTrack.
 */
export function decodeTrack(t, { legacy = false } = {}) {
  if (t.type === 1) return [[0, t.ref.slice(0, 3)]];
  if (t.type === 2) return [[0, t.ref.slice(0, 4)]];
  const d = t.buf, out = [], end = d.length, ext = t.ext ? extOf(t) : null;
  const val = (c, k) => (legacy ? ext[4 + k] + ext[k] * c / QUANT[t.type].top : dequant(t.type, c, ext[4 + k], ext[k]));
  let f = 0, p = 0;
  const step = (v, dur) => { out.push([f, v]); f += dur; };
  while (p < end) {
    if (t.type === 3) { step([f32(d, p), f32(d, p + 4), f32(d, p + 8)], be32(d, p + 12)); p += 16; }
    else if (t.type === 4) { step([0, 1, 2].map(k => val(be16(d, p + 2 * k), k)), be16(d, p + 6)); p += 8; }
    else if (t.type === 5) { step([0, 1, 2].map(k => val(d[p + k], k)), d[p + 3]); p += 4; }
    else if (t.type === 6) {
      const hi = be32(d, p), lo = be32(d, p + 4);
      const c = [(hi >>> 10) & 0x3FFF, ((hi & 0x3FF) << 4) | (lo >>> 28), (lo >>> 14) & 0x3FFF, lo & 0x3FFF];
      step(c.map(x => (x & 0x2000 ? x - 0x4000 : x) / 4096), hi >>> 24); p += 8;
    } else if (t.type === 7) {
      const x = be32(d, p);
      step([21, 14, 7, 0].map((s, k) => val((x >>> s) & 0x7F, k)), x >>> 28); p += 4;
    } else throw new Error('LMT buffer type ' + t.type);
  }
  return out;
}

/** how many key frames a buffer type can skip at most (the duration field) */
export const MAX_GAP = { 3: 0xFFFFFFFF, 4: 0xFFFF, 5: 0xFF, 6: 0xFF, 7: 0xF };

/**
 * keys [[frame, values]] -> {buf, ext} of buffer type 3..7, the exact inverse of decodeTrack: no renormalising, no
 * gap splitting (every gap must fit the type). Types 4/5/7 use the given extremes (32 bytes: f32 range[4], min[4])
 * or ones made from the keys, and write c = 8 + round((v - min) / range * span), clamped to 8..span + 8.
 */
export function quantizeKeys(type, keys, { ext = null } = {}) {
  const Q = QUANT[type], n = keys[0][1].length;
  let range = null, min = null;
  if (Q) {
    if (!ext) {
      const lo = Array(4).fill(0), hi = Array(4).fill(0);
      for (let k = 0; k < n; k++) { lo[k] = Math.min(...keys.map(([, v]) => v[k])); hi[k] = Math.max(...keys.map(([, v]) => v[k])); }
      ext = new Uint8Array(32);
      const ev = new DataView(ext.buffer);
      for (let k = 0; k < 4; k++) { ev.setFloat32(4 * k, hi[k] - lo[k]); ev.setFloat32(16 + 4 * k, lo[k]); }
    }
    // the stored (f32) extremes are what the game decodes with
    const ev = new DataView(ext.buffer, ext.byteOffset, 32);
    range = [0, 1, 2, 3].map(k => ev.getFloat32(4 * k)); min = [0, 1, 2, 3].map(k => ev.getFloat32(16 + 4 * k));
  }
  // (types 3 and 6 are not scaled: a given ext, which a few of the game's type-6 tracks have, is returned as it is)
  const q = (v, k) => QBIAS + (range[k] > 0 ? Math.max(0, Math.min(Q.span, Math.round((v - min[k]) / range[k] * Q.span))) : 0);
  const size = { 3: 16, 4: 8, 5: 4, 6: 8, 7: 4 }[type];
  if (!size) throw new Error('LMT buffer type ' + type);
  const buf = new Uint8Array(size * keys.length), bv = new DataView(buf.buffer);
  keys.forEach(([f, v], i) => {
    const p = i * size, d = i + 1 < keys.length ? keys[i + 1][0] - f : 0;
    if (!(d >= 0 && d <= MAX_GAP[type])) throw new Error(`LMT type ${type}: ${d} frames between keys`);
    if (type === 3) { bv.setFloat32(p, v[0]); bv.setFloat32(p + 4, v[1]); bv.setFloat32(p + 8, v[2]); bv.setUint32(p + 12, d); }
    else if (type === 4) { for (let k = 0; k < 3; k++) bv.setUint16(p + 2 * k, q(v[k], k)); bv.setUint16(p + 6, d); }
    else if (type === 5) { for (let k = 0; k < 3; k++) buf[p + k] = q(v[k], k); buf[p + 3] = d; }
    else if (type === 6) {
      const c = v.map(x => Math.max(-8192, Math.min(8191, Math.round(x * 4096))) & 0x3FFF);
      bv.setUint32(p, ((d << 24) | (c[0] << 10) | (c[1] >>> 4)) >>> 0);
      bv.setUint32(p + 4, (((c[1] & 0xF) << 28) | (c[2] << 14) | c[3]) >>> 0);
    } else {
      const c = v.map((x, k) => q(x, k));
      bv.setUint32(p, ((d << 28) | (c[0] << 21) | (c[1] << 14) | (c[2] << 7) | c[3]) >>> 0);
    }
  });
  return { buf, ext };
}

/** quaternion keys: same hemisphere as the previous key, unit length */
function tidyQuats(keys) {
  let prev = null;
  return keys.map(([f, q]) => {
    let l = Math.hypot(...q) || 1, r = q.map(c => c / l);
    if (prev && prev[0] * r[0] + prev[1] * r[1] + prev[2] * r[2] + prev[3] * r[3] < 0) r = r.map(c => -c);
    prev = r;
    return [f, r];
  });
}

/** keys no further apart than the type allows (interpolated keys in between) */
function splitGaps(keys, max, quat) {
  const out = [keys[0]];
  for (let i = 1; i < keys.length; i++) {
    const [f1, v1] = keys[i];
    let [f0, v0] = out[out.length - 1];
    while (f1 - f0 > max) {
      const f = f0 + max, v = lerpVal(v0, v1, (f - f0) / (f1 - f0), quat);
      out.push([f, v]); f0 = f; v0 = v;
    }
    out.push(keys[i]);
  }
  return out;
}

/**
 * keys [[frame, values]] (frames ascending, the first 0, the last frames - 1) -> {type, buf, ext, ref}.
 * type: the wanted buffer type; constant keys become 1 / 2. refW: w of a vector ref (1 position, 0 scale).
 */
export function encodeTrack(usage, keys, { type = null, refW = 1 } = {}) {
  const quat = isRot(usage);
  if (quat) keys = tidyQuats(keys);
  const n = quat ? 4 : 3, same = keys.every(([, v]) => v.every((c, k) => Math.abs(c - keys[0][1][k]) < (quat ? 1e-6 : 1e-5)));
  if (keys.length === 1 || same) {
    const v = keys[0][1];
    return quat ? { type: 2, buf: null, ext: null, ref: v.slice(0, 4) } : { type: 1, buf: null, ext: null, ref: [v[0], v[1], v[2], refW] };
  }
  if (!type || type === 1 || type === 2) type = quat ? 6 : 4;
  if (quat && ![6, 7].includes(type)) type = 6;
  if (!quat && ![3, 4, 5].includes(type)) type = 4;
  keys = splitGaps(keys, MAX_GAP[type], quat);
  const first = keys[0][1], ref = quat ? first.slice(0, 4) : [first[0], first[1], first[2], refW];
  const { buf, ext } = quantizeKeys(type, keys.map(([f, v]) => [f, v.slice(0, n)]));
  return { type, buf, ext, ref };
}

// ------------------------------------------------------------------------------------------------ old motions
/**
 * A type 4/5/7 track written by Mod Studio up to 1.0.3-beta: it has a code below 8 (its encoder put every
 * component's minimum at 0). The game's own files never do (they start at 8), so this also tells which motions
 * of a package need repairTrack.
 */
export const legacyCoded = t => !!QUANT[t.type] && !!t.buf && trackCodes(t).some(c => c.some(x => x < QBIAS));

/** a legacyCoded track with the values the old encoder meant, written as the game reads them (same type, frames) */
export function repairTrack(t) {
  if (!legacyCoded(t)) return t;
  const { buf, ext } = quantizeKeys(t.type, decodeTrack(t, { legacy: true }));
  return { ...t, ref: t.ref.slice(), buf, ext, alias: null };
}

/**
 * Every legacyCoded track of an LMT re-quantised (see repairTrack); the rest keeps its bytes.
 * -> {bytes (null when nothing needed it), tracks, motions}
 */
export function repairLmt(d) {
  const doc = readLmt(d);
  let tracks = 0, motions = 0;
  for (const m of doc.slots) {
    if (!m) continue;
    let n = 0;
    m.tracks = m.tracks.map(t => { const r = repairTrack(t); if (r !== t) n++; return r; });
    if (n) { tracks += n; motions++; }
  }
  if (!tracks) return { bytes: null, tracks: 0, motions: 0 };
  // a track that shared a repaired track's buffer (alias to the replaced object) is written pointing at its own copy
  const bytes = writeLmt(doc);
  readLmt(bytes);
  return { bytes, tracks, motions };
}

/** repairLmt on every LMT member (type lmtType, arc.js TYPES.LMT) of an ARC, in place: [{member, tracks, motions}] */
export function repairArcMotions(arc, lmtType) {
  const out = [];
  for (const m of arc.members) {
    if (m.type !== lmtType) continue;
    let r;
    try { r = repairLmt(m.data); } catch { continue; }          // not an LMT this code reads: left alone
    if (r.bytes) { m.setData(r.bytes); out.push({ member: m, tracks: r.tracks, motions: r.motions }); }
  }
  return out;
}

// ------------------------------------------------------------------------------------------------ sampling
export function nlerp(a, b, t) {
  const s = a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3] < 0 ? -1 : 1;
  const q = [0, 1, 2, 3].map(k => a[k] + t * (s * b[k] - a[k]));
  const l = Math.hypot(...q) || 1;
  return q.map(v => v / l);
}
const lerpVal = (a, b, t, quat) => (quat ? nlerp(a, b, t) : a.map((v, k) => v + t * (b[k] - v)));

/** the value at a (fractional) frame: linear between keys, as the game plays them */
export function sampleKeys(keys, fr, quat) {
  if (keys.length === 1 || fr <= keys[0][0]) return keys[0][1].slice();
  for (let i = 0; i + 1 < keys.length; i++) {
    const [f0, v0] = keys[i], [f1, v1] = keys[i + 1];
    if (fr <= f1) return lerpVal(v0, v1, f1 > f0 ? (fr - f0) / (f1 - f0) : 0, quat);
  }
  return keys[keys.length - 1][1].slice();
}

const angle = (a, b) => 2 * Math.acos(Math.min(1, Math.abs(a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3])));
/** keys dropped where the line between their neighbours reproduces them (rad for rotations, units for vectors) */
export function reduceKeys(keys, quat, tol = quat ? 0.0015 : 0.02) {
  if (keys.length <= 2) return keys;
  const out = [keys[0]];
  let a = 0;
  for (let i = 1; i < keys.length - 1; i++) {
    const [fa, va] = keys[a], [fb, vb] = keys[i + 1];
    let ok = true;
    for (let j = a + 1; j <= i && ok; j++) {
      const v = lerpVal(va, vb, (keys[j][0] - fa) / (fb - fa), quat);
      ok = quat ? angle(v, keys[j][1]) <= tol : Math.max(...v.map((c, k) => Math.abs(c - keys[j][1][k]))) <= tol;
    }
    if (!ok) { out.push(keys[i]); a = i; }
  }
  out.push(keys[keys.length - 1]);
  return out;
}

/** the motion as the 3D view plays it: {frames, loop, tracks: [{joint, usage, keys}]} */
export function motionForView(m, index = 0) {
  return { index, frames: m.frames, loop: m.loop,
    tracks: m.tracks.map(t => { try { return { joint: t.joint, usage: t.usage, type: t.type, keys: decodeTrack(t) }; } catch { return null; } }).filter(Boolean) };
}

// ------------------------------------------------------------------------------------------------ events
/** per-frame bits of an event group */
export function eventFrames(g, frames) {
  const out = new Uint32Array(frames);
  let f = 0;
  for (const [b, r] of g.events) for (let k = 0; k < r && f < frames; k++) out[f++] = b;
  for (let last = f ? out[f - 1] : 0; f < frames; f++) out[f] = last;
  return out;
}
export function eventRuns(per) {
  const out = [];
  for (const b of per) { if (out.length && out[out.length - 1][0] === b) out[out.length - 1][1]++; else out.push([b, 1]); }
  return out;
}
/** frames where a bit switches on: [[frame, bit]] */
export function eventEdges(g, frames) {
  const per = eventFrames(g, frames), out = [];
  let prev = 0;
  per.forEach((b, f) => { const up = (b & ~prev) >>> 0; for (let k = 0; k < 32; k++) if (up & (1 << k)) out.push([f, k]); prev = b; });
  return out;
}

// ------------------------------------------------------------------------------------------------ edits
/** rebuild every animated track and event list on a new frame grid: newFrame -> oldFrame (fractional) */
function resample(m, frames, oldAt, { keepType = false } = {}) {
  const out = cloneMotion(m);
  out.frames = frames;
  out.tracks = m.tracks.map(t => {
    if (t.type === 1 || t.type === 2) return { ...t, ref: t.ref.slice(), alias: null };
    const quat = isRot(t.usage), keys = decodeTrack(t), ks = [];
    for (let f = 0; f < frames; f++) ks.push([f, sampleKeys(keys, oldAt(f), quat)]);
    const enc = encodeTrack(t.usage, reduceKeys(ks, quat), { type: keepType ? t.type : null, refW: t.ref[3] });
    return { ...t, ...enc, alias: null };
  });
  // events: a new frame takes the bits of every old frame it covers (short pulses survive a speed-up)
  const oldFrames = m.frames;
  out.groups = m.groups.map(g => {
    const per = eventFrames(g, oldFrames), nw = new Uint32Array(frames);
    for (let f = 0; f < frames; f++) {
      const a = Math.max(0, Math.min(oldFrames - 1, Math.round(oldAt(f)))), b = f + 1 < frames ? Math.max(a, Math.round(oldAt(f + 1)) - 1) : a;
      let bits = 0;
      for (let o = a; o <= Math.min(b, oldFrames - 1); o++) bits |= per[o];
      nw[f] = bits >>> 0;
    }
    return { remap: g.remap.slice(), events: eventRuns(nw) };
  });
  return out;
}

/** play at `speed` (1.5 = 50% faster): the frame count changes, events and the loop frame follow */
export function retime(m, speed) {
  if (!(speed > 0)) throw new Error('kecepatan harus > 0');
  if (m.frames < 2) return cloneMotion(m);           // a one-frame pose has no speed
  const frames = Math.max(2, Math.round((m.frames - 1) / speed) + 1);
  return setLength(m, frames);
}
/** stretch / squeeze to exactly `frames` frames */
export function setLength(m, frames) {
  frames = Math.round(frames);
  if (frames === m.frames || m.frames < 2) return cloneMotion(m);
  if (frames < 2 || frames > 0xFFFF) throw new Error('jumlah frame harus 2..65535');
  const r = (m.frames - 1) / (frames - 1);
  const out = resample(m, frames, f => f * r);
  if (m.loop !== NO_LOOP && m.loop > 0) out.loop = Math.min(frames - 1, Math.round(m.loop / r));
  return out;
}

/** keep frames a..b (inclusive) */
export function trim(m, a, b) {
  a = Math.round(a); b = Math.round(b);
  if (a < 0 || b >= m.frames || b - a < 1) throw new Error(`potongan harus di dalam 0..${m.frames - 1} dan minimal 2 frame`);
  const out = resample(m, b - a + 1, f => f + a);
  if (m.loop !== NO_LOOP) out.loop = m.loop >= a && m.loop <= b ? m.loop - a : 0;
  // the end position follows the root's new last frame (when it was the root's last frame before)
  const root = m.tracks.find(t => t.joint === ROOT_JOINT && t.usage === USAGE.ROOT_POS);
  if (root) {
    const keys = decodeTrack(root), last = sampleKeys(keys, m.frames - 1, false);
    if ([0, 1, 2].every(k => Math.abs(last[k] - m.end[k]) < 2)) {
      const nb = sampleKeys(keys, b, false);
      for (let k = 0; k < 3; k++) out.end[k] = m.end[k] + (nb[k] - last[k]);
    }
  }
  return out;
}

/** the loop frame: 0..frames-1, or NO_LOOP */
export function setLoop(m, loop) {
  const out = cloneMotion(m);
  if (loop === null || loop === undefined || loop < 0 || loop === NO_LOOP) out.loop = NO_LOOP;
  else { if (loop >= m.frames) throw new Error(`frame loop harus < ${m.frames}`); out.loop = Math.round(loop); }
  return out;
}

/**
 * How well the loop closes: the largest joint rotation jump (degrees) and root-less position jump between the last
 * frame and the loop frame. null for a motion that plays once.
 */
export function loopSeam(m) {
  if (m.loop === NO_LOOP || m.loop >= m.frames) return null;
  let rot = 0, pos = 0, joint = -1;
  for (const t of m.tracks) {
    if (t.type === 1 || t.type === 2 || t.joint === ROOT_JOINT) continue;
    const keys = decodeTrack(t), a = sampleKeys(keys, m.frames - 1, isRot(t.usage)), b = sampleKeys(keys, m.loop, isRot(t.usage));
    if (isRot(t.usage)) { const x = angle(a, b) * 180 / Math.PI; if (x > rot) { rot = x; joint = t.joint; } }
    else pos = Math.max(pos, Math.hypot(a[0] - b[0], a[1] - b[1], a[2] - b[2]));
  }
  return { rot, pos, joint };
}

/** the track of joint/usage (or null) */
export const findTrack = (m, joint, usage) => m.tracks.find(t => t.joint === joint && t.usage === usage) || null;

/**
 * Change one joint's track: fn(keys, frames) -> new keys ([[frame, values]], frames 0..frames-1). A missing track is
 * made from `rest` (the joint's rest value: quaternion or vector). Returns the new motion.
 */
export function editTrack(m, joint, usage, fn, { rest = null, refW = usage === USAGE.SCALE ? 0 : 1 } = {}) {
  const out = cloneMotion(m), i = out.tracks.findIndex(t => t.joint === joint && t.usage === usage);
  const quat = isRot(usage);
  let keys;
  if (i >= 0) keys = decodeTrack(out.tracks[i]);
  else {
    if (!rest) throw new Error(`tulang ${joint} tidak punya track ini`);
    keys = [[0, rest.slice(0, quat ? 4 : 3)]];
  }
  let nk = fn(keys.map(([f, v]) => [f, v.slice()]), m.frames);
  nk = nk.filter(([f]) => f >= 0 && f <= m.frames - 1).sort((a, b) => a[0] - b[0]);
  const ded = [];
  for (const k of nk) { if (ded.length && ded[ded.length - 1][0] === k[0]) ded[ded.length - 1] = k; else ded.push(k); }
  if (!ded.length) throw new Error('track tanpa key');
  if (ded[0][0] !== 0) ded.unshift([0, sampleKeys(ded, 0, quat)]);
  const last = ded[ded.length - 1];
  if (ded.length > 1 && last[0] !== m.frames - 1) ded.push([m.frames - 1, last[1].slice()]);
  const old = i >= 0 ? out.tracks[i] : null;
  const enc = encodeTrack(usage, ded, { type: old && (old.type === 6 || old.type === 4 || old.type === 3) ? old.type : null, refW: old ? old.ref[3] : refW });
  const t = { joint, jtype: 0, usage, weight: 1, ...(old || {}), ...enc, alias: null };
  if (i >= 0) out.tracks[i] = t; else out.tracks.push(t);
  return out;
}

/** set (insert or replace) the key at `frame` of joint/usage to `value` */
export function setKey(m, joint, usage, frame, value, opts = {}) {
  frame = Math.round(frame);
  return editTrack(m, joint, usage, (keys, frames) => {
    // a constant track gets keys at both ends so the change stays on this frame
    if (keys.length === 1 && frames > 1) keys = [[0, keys[0][1]], [frames - 1, keys[0][1].slice()]];
    const at = keys.findIndex(([f]) => f === frame);
    if (at >= 0) keys[at] = [frame, value.slice()];
    else keys.push([frame, value.slice()]);
    return keys;
  }, opts);
}

/** drop the key at `frame` (not the first or last one) */
export function removeKey(m, joint, usage, frame) {
  return editTrack(m, joint, usage, keys => {
    if (frame <= 0 || frame >= m.frames - 1) throw new Error('key pertama dan terakhir tidak bisa dihapus');
    return keys.filter(([f]) => f !== frame);
  });
}

// quaternion helpers (xyzw)
export const qmul = (a, b) => [
  a[3] * b[0] + a[0] * b[3] + a[1] * b[2] - a[2] * b[1],
  a[3] * b[1] - a[0] * b[2] + a[1] * b[3] + a[2] * b[0],
  a[3] * b[2] + a[0] * b[1] - a[1] * b[0] + a[2] * b[3],
  a[3] * b[3] - a[0] * b[0] - a[1] * b[1] - a[2] * b[2]];
export const qinv = q => [-q[0], -q[1], -q[2], q[3]];
/** XYZ euler degrees (applied x, then y, then z) -> quaternion */
export function qeuler(x, y, z) {
  const r = Math.PI / 360, [cx, sx, cy, sy, cz, sz] = [Math.cos(x * r), Math.sin(x * r), Math.cos(y * r), Math.sin(y * r), Math.cos(z * r), Math.sin(z * r)];
  return qmul(qmul([0, 0, sz, cz], [0, sy, 0, cy]), [sx, 0, 0, cx]);
}

/** offset every key of a joint by a local rotation (quaternion) or a vector, over frames a..b (with `fade` frames in/out) */
export function offsetTrack(m, joint, usage, delta, { a = 0, b = m.frames - 1, fade = 0, rest = null } = {}) {
  const quat = isRot(usage);
  return editTrack(m, joint, usage, (keys, frames) => {
    // keys at the range ends (and fade ends) so the change stays inside
    const marks = [a, b, a - fade, b + fade].filter(f => f > 0 && f < frames - 1);
    for (const f of marks) if (!keys.some(k => k[0] === f)) keys.push([f, sampleKeys(keys.sort((x, y) => x[0] - y[0]), f, quat)]);
    if (keys.length === 1 && frames > 1) keys.push([frames - 1, keys[0][1].slice()]);
    keys.sort((x, y) => x[0] - y[0]);
    return keys.map(([f, v]) => {
      let w = f >= a && f <= b ? 1 : fade > 0 && f < a && f >= a - fade ? 1 - (a - f) / fade : fade > 0 && f > b && f <= b + fade ? 1 - (f - b) / fade : 0;
      if (!w) return [f, v];
      if (quat) { const d = nlerp([0, 0, 0, 1], delta, w); return [f, qmul(v, d)]; }
      return [f, v.map((c, k) => c + w * delta[k])];
    });
  }, { rest });
}

// ------------------------------------------------------------------------------------------------ copy / retarget
/**
 * A skeleton for retargeting, from an RMD's joint records: Map(joint -> {name, kind, parent, restQ, restT}).
 * kind = the name before "_j" (body, supp, hair, wep ...): joints 0-21 are the same body on every player character.
 */
export function skeletonFrom(records, bones, restQ, restLocal) {
  const out = new Map();
  records.forEach((r, i) => {
    const name = bones[r.node] ? bones[r.node].name : 'j' + r.joint;
    out.set(r.joint, { name, kind: name.replace(/_j\d+$/i, '').toLowerCase(), parent: r.parent === 0xFF ? ROOT_JOINT : records[r.parent] ? records[r.parent].joint : ROOT_JOINT,
      restQ: Array.from(restQ[i]), restT: [restLocal[i][12], restLocal[i][13], restLocal[i][14]] });
  });
  return out;
}

/**
 * Copy a motion onto another character's skeleton. Tracks of joints both skeletons have (same joint number, same
 * kind of bone, same parent) are kept; rotations are carried over relative to the rest pose when the rests differ,
 * positions scaled by the bone lengths, root motion by the hip height. The rest are dropped and reported.
 * events: 'source' (all groups of the source), 'target' (the target's, stretched to the new length; needs `target`),
 * 'flags' (source groups 0-2 without effect spawns, no sounds) or 'none'.
 * Returns {motion, report: {kept, dropped: [{joint, name, why}], moved: [...], scaled, maxRestDiff, notes}}.
 */
export function retarget(src, srcSkel, dstSkel, { events = 'flags', target = null } = {}) {
  const out = cloneMotion(src), report = { kept: 0, dropped: [], adjusted: [], scale: 1, maxRestDiff: 0, notes: [] };
  const hipS = srcSkel && srcSkel.get(0), hipD = dstSkel && dstSkel.get(0);
  const lenS = hipS ? Math.hypot(...hipS.restT) : 0, lenD = hipD ? Math.hypot(...hipD.restT) : 0;
  report.scale = lenS > 1 && lenD > 1 ? lenD / lenS : 1;
  const tracks = [];
  for (const t of src.tracks) {
    if (t.joint === ROOT_JOINT) {
      if (t.usage === USAGE.ROOT_POS && Math.abs(report.scale - 1) > 1e-3) {
        const keys = decodeTrack(t).map(([f, v]) => [f, v.map(c => c * report.scale)]);
        tracks.push({ ...t, ...encodeTrack(t.usage, keys, { type: t.type === 1 ? null : t.type === 5 ? 4 : t.type, refW: t.ref[3] }), alias: null });
      } else tracks.push({ ...t, ref: t.ref.slice(), alias: null });
      report.kept++;
      continue;
    }
    const s = srcSkel ? srcSkel.get(t.joint) : null, d = dstSkel ? dstSkel.get(t.joint) : null;
    if (!d) { report.dropped.push({ joint: t.joint, name: s ? s.name : '?', why: 'tidak ada di kerangka tujuan' }); continue; }
    if (s && (s.kind !== d.kind || s.parent !== d.parent)) {
      report.dropped.push({ joint: t.joint, name: s.name, why: 'beda tulang', to: d.name }); continue;
    }
    let nt = { ...t, ref: t.ref.slice(), alias: null };
    if (s && isRot(t.usage)) {
      const diff = angle(s.restQ, d.restQ) * 180 / Math.PI;
      report.maxRestDiff = Math.max(report.maxRestDiff, diff);
      if (diff > 0.5) {
        // the source's change from its rest, put on the target's rest (local frame)
        const keys = decodeTrack(t).map(([f, q]) => [f, qmul(d.restQ, qmul(qinv(s.restQ), q))]);
        nt = { ...nt, ...encodeTrack(t.usage, keys, { type: t.type === 7 ? 6 : t.type }) };
        report.adjusted.push({ joint: t.joint, name: d.name, why: `rest berbeda ${diff.toFixed(1)}°` });
      }
    } else if (s && t.usage === USAGE.POS) {
      const ls = Math.hypot(...s.restT), ld = Math.hypot(...d.restT);
      const k = ls > 0.01 && ld > 0.01 ? ld / ls : 1;
      if (Math.abs(k - 1) > 0.01) {
        const keys = decodeTrack(t).map(([f, v]) => [f, v.map(c => c * k)]);
        nt = { ...nt, ...encodeTrack(t.usage, keys, { type: t.type === 1 ? null : t.type === 5 ? 4 : t.type, refW: t.ref[3] }) };
        report.adjusted.push({ joint: t.joint, name: d.name, why: `posisi ×${k.toFixed(2)}` });
      }
    }
    tracks.push(nt);
    report.kept++;
  }
  out.tracks = tracks;
  if (Math.abs(report.scale - 1) > 1e-3) for (let k = 0; k < 3; k++) out.end[k] = src.end[k] * report.scale;
  if (dstSkel) {
    const driven = new Set(tracks.map(t => t.joint));
    const missing = [...dstSkel.keys()].filter(j => j !== ROOT_JOINT && !driven.has(j) && (srcSkel ? !srcSkel.has(j) : true));
    if (missing.length) report.notes.push(`${missing.length} tulang tujuan tanpa gerak (diam di pose awal): ` + missing.map(j => dstSkel.get(j).name).join(', '));
  }
  out.groups = eventsFor(src, out.frames, events, target);
  return { motion: out, report };
}

/** event groups for a copied motion (see retarget) */
export function eventsFor(src, frames, how, target) {
  const empty = () => ({ remap: Array(32).fill(0), events: [[0, frames]] });
  if (how === 'source') return src.groups.map(g => ({ remap: g.remap.slice(), events: g.events.map(e => e.slice()) }));
  if (how === 'target' && target) return setLength({ ...cloneMotion(target), tracks: [] }, frames).groups;
  if (how === 'flags') {
    return src.groups.map((g, i) => {
      if (i === 3) return empty();
      if (i !== 1) return { remap: g.remap.slice(), events: g.events.map(e => e.slice()) };
      // group 1 without the bits that start effects: 24-31 with a remap (it names the SOURCE character's effect records;
      // the same bit without one is a plain mark and stays), 28-31 always
      let drop = 0xF0000000;
      g.remap.forEach((v, k) => { if (v && k >= 24) drop |= 1 << k; });
      const per = eventFrames(g, frames).map(b => (b & ~drop) >>> 0);
      return { remap: g.remap.map((v, k) => ((drop >>> k) & 1 ? 0 : v)), events: eventRuns(per) };
    });
  }
  return [empty(), empty(), empty(), empty()];
}

// ------------------------------------------------------------------------------------------------ checks
/**
 * What would break the game: [{level: 'err' | 'warn', text}]. skel: Map(joint -> ...) of the character that plays it.
 */
export function checkMotion(m, skel = null) {
  const out = [], err = t => out.push({ level: 'err', text: t }), warn = t => out.push({ level: 'warn', text: t });
  if (!(m.frames >= 1 && m.frames <= 0xFFFF)) err(`jumlah frame ${m.frames} tidak sah`);
  if (m.loop !== NO_LOOP && !(m.loop >= 0 && m.loop < m.frames)) err(`frame loop ${m.loop} di luar 0..${m.frames - 1}`);
  if (m.tracks.length > 64) warn(`${m.tracks.length} track (game asli paling banyak 54)`);
  const seen = new Set();
  for (const t of m.tracks) {
    const k = t.joint + ':' + t.usage;
    if (seen.has(k)) err(`tulang ${t.joint} punya dua track yang sama`);
    seen.add(k);
    if (skel && t.joint !== ROOT_JOINT && !skel.has(t.joint)) warn(`tulang ${t.joint} tidak ada di model`);
    if (t.type === 1 || t.type === 2) continue;
    if (legacyCoded(t)) err(`track tulang ${t.joint}: kode gerak Mod Studio lama (di bawah 8), di game tulang ini ${t.type === 7 ? 'berputar' : 'bergeser'}; buka paketnya lagi di Mod Studio ini agar diperbaiki`);
    try {
      const keys = decodeTrack(t), lastF = keys[keys.length - 1][0];
      if (lastF !== m.frames - 1) err(`track tulang ${t.joint}: key sampai frame ${lastF}, gerak ${m.frames} frame`);
    } catch (e) { err(`track tulang ${t.joint}: ${e.message}`); }
  }
  m.groups.forEach((g, i) => {
    const sum = g.events.reduce((s, e) => s + e[1], 0);
    if (sum !== m.frames) err(`event grup ${i}: ${sum} frame, gerak ${m.frames} frame`);
  });
  return out;
}
