// Character effects: the files behind them, read and written byte-exact (no page code here; the "Efek" panel is effects.js).
//
//   motion event (LMT group 1, a bit that switches on with remap[bit] != 0)
//     -> MEF record remap[bit]   effect\mef\plNNN: which effect, which element groups, joint, offset, angle, size
//       -> ECO slot              effect\xls\efl_PLNNN: slot number -> path of the effect (kind 1 = EFL, 2 = E2D)
//         -> EFL                 effect\efl\pl\plNNN\plNNN_xxx: the elements (sprites, streaks, models, lights)
// Slots no MEF record names are started by the game's code. Every one of these members lies in plNNN_def.arc AND, byte for
// byte the same, in plNNN_id.arc: an edit writes both. Textures, atlas tables (EAN) and models are in the same ARC or in
// battle.arc, before the effect that uses them.
import { be16, be32, f32, put16, put32, putf32, cstr, latin1, concat, equalBytes, hex8 } from './bin.js';
import { Member, TYPES } from './arc.js';
import { eventFrames, eventRuns, eventEdges, cloneMotion } from './lmtdoc.js';

const { EFL, ECO, MEF, EAN, E2D, TEX, PLT, RMD } = TYPES;
export const FX_FIRST_BIT = 24;             // group 1: bits 24-31 start effects when their remap is not 0
const TEXTURED = new Set([0, 1, 2, 6, 12, 15, 20, 23]);
const KIND = { 0: 'Kepingan', 1: 'Garis cahaya', 2: 'Lingkaran di tanah', 4: 'Cahaya', 5: 'Model 3D', 6: 'Jejak senjata', 8: 'Model berputar',
  9: 'Cahaya', 10: 'Lampu', 12: 'Jejak tebasan', 14: 'Model 3D', 15: 'Kepingan', 20: 'Pita', 23: 'Kepingan' };
export const kindName = t => KIND[t] || 'Lapisan ' + t;
/** what a call's size does to these groups: 'none' = only trails drawn along the weapon, which are as long as the weapon (seen in the game) */
export function sizeReach(d, mask = 0xFFFFFFFF) {
  const els = readEfl(d).els.filter(e => (e.mask & mask) >>> 0), trails = els.filter(e => e.type === 6).length;
  return !trails ? 'all' : trails === els.length ? 'none' : 'some';
}
export const ECO_MAX = 64;                  // the game shows none of a character's effects when its list is longer

// ------------------------------------------------------------------------------------------------ EFL
const ASSET = /(?:effect|model|ui|stage)\\[\x20-\x7e]{3,90}/g;
const strings = d => { let s = ''; for (let i = 0; i < d.length; i += 8192) s += String.fromCharCode(...d.subarray(i, i + 8192)); return s; };

/** {version, size, count, els}: offsets in els are absolute (in the file) */
export function readEfl(d) {
  if (d.length < 0x20 || d[0] || d[1] !== 0x4C || d[2] !== 0x46 || d[3] !== 0x45) throw new Error('bukan file efek (EFL)');
  const size = be32(d, 8), count = be32(d, 12);
  if (0x20 + size > d.length) throw new Error('EFL terpotong');
  if (16 * count > size) throw new Error('EFL: tabel elemen melewati akhir file');
  const offs = new Set([size]), rows = [];
  for (let k = 0; k < count; k++) {
    const r = [0, 1, 2, 3].map(j => be32(d, 0x20 + 16 * k + 4 * j));
    for (const w of r) { if ((w & 0xFFFFFF) > size) throw new Error(`EFL elemen ${k}: menunjuk ke luar file`); offs.add(w & 0xFFFFFF); }
    rows.push(r);
  }
  const order = [...offs].sort((a, b) => a - b), next = new Map(order.map((o, i) => [o, order[i + 1] ?? size]));
  const els = rows.map((r, k) => {
    const co = r[0] & 0xFFFFFF, bo = r[1] & 0xFFFFFF, type = r[1] >>> 24;
    const e = { k, type, com: 0x20 + co, comSize: next.get(co) - co, body: 0x20 + bo, bodySize: next.get(bo) - bo };
    if (e.comSize < 0x50 || e.bodySize < 0x50) throw new Error(`EFL elemen ${k}: data terlalu pendek`);
    const b = e.body;
    e.mask = be32(d, e.com);
    e.pos = [f32(d, e.com + 0x30), f32(d, e.com + 0x34), f32(d, e.com + 0x38)];
    e.blend = d[b + 0x12] >> 4;
    e.sub = e.blend === 9 || e.blend === 13;               // subtracts its colour from the picture
    e.size = f32(d, b + 0x20);
    e.colours = colourOffsets(d, e);
    const txt = strings(d.subarray(b, b + e.bodySize)).match(ASSET) || [];
    e.assets = txt;
    e.tex = txt.find(s => s.startsWith('effect\\tex\\')) || null;
    e.ean = txt.find(s => s.startsWith('effect\\ean\\')) || null;
    e.model = txt.find(s => !/^effect\\(tex|ean)\\/.test(s)) || null;
    e.cell = TEXTURED.has(type) ? { group: d[b + 0x52], first: be16(d, b + 0x54), range: be16(d, b + 0x56) } : null;
    return e;
  });
  return { size, count, els };
}

// where a layer with two colours (inner and outer, or both ends) keeps the second pair; the other types have angles there
const SECOND = { 1: 0x138, 4: 0x58, 6: 0x138, 12: 0x138, 14: 0x58, 15: 0x140 };
/** absolute offsets of the RGBA words of one element: its pair, the second pair, the keys of its colour track */
function colourOffsets(d, e) {
  const b = e.body, out = e.type === 9 ? [b + 0x50, b + 0x54] : [b + 0x48, b + 0x4C], two = SECOND[e.type];
  if (two && two + 8 <= e.bodySize) out.push(b + two, b + two + 4);
  const t = e.type === 10 ? be16(d, b + 0x46) : [0, 1, 2, 5, 6, 8, 20, 23].includes(e.type) ? be16(d, b + 0x42) : 0;
  if (t >= 0x50 && t + 4 <= e.bodySize) {
    const n = d[b + t];
    let ok = n > 0 && t + 4 + 12 * n <= e.bodySize;
    for (let i = 0, last = 0; ok && i < n; i++) { const f = be32(d, b + t + 4 + 12 * i); ok = f >= last && f < 100000; last = f; }
    if (ok) for (let i = 0; i < n; i++) out.push(b + t + 8 + 12 * i, b + t + 12 + 12 * i);
  }
  return out;
}
export const colourAt = (d, o) => [d[o], d[o + 1], d[o + 2], d[o + 3]];

/** give the elements in `want` (Set of k) their own copy of a block that others share. part: 0 = common, 1 = body */
function splitBlocks(d, want, part) {
  const E = readEfl(d), at = e => (part ? e.body : e.com), len = e => (part ? e.bodySize : e.comSize);
  const outside = new Set(E.els.filter(e => !want.has(e.k)).map(at)), moved = new Map(), add = [];
  let end = 0x20 + E.size;
  const table = [];
  for (const e of E.els) {
    if (!want.has(e.k) || !outside.has(at(e))) continue;
    if (!moved.has(at(e))) {
      const pad = -len(e) & 15, blk = new Uint8Array(len(e) + pad);
      blk.set(d.subarray(at(e), at(e) + len(e)));
      moved.set(at(e), end); add.push(blk); end += blk.length;
    }
    table.push([e.k, moved.get(at(e))]);
  }
  if (!table.length) return d.slice();
  const out = concat([d.subarray(0, 0x20 + E.size), ...add]);
  put32(out, 8, end - 0x20);
  for (const [k, o] of table) { const a = 0x20 + 16 * k + 4 * part; put32(out, a, ((out[a] << 24) | (o - 0x20)) >>> 0); }
  return out;
}

// ---- colours
export function rgb2hsl(r, g, b) {
  r /= 255; g /= 255; b /= 255;
  const hi = Math.max(r, g, b), lo = Math.min(r, g, b), l = (hi + lo) / 2, c = hi - lo;
  if (!c) return [0, 0, l];
  const s = c / (1 - Math.abs(2 * l - 1));
  const h = hi === r ? ((g - b) / c + 6) % 6 : hi === g ? (b - r) / c + 2 : (r - g) / c + 4;
  return [h * 60, Math.min(1, s), l];
}
export function hsl2rgb(h, s, l) {
  h = ((h % 360) + 360) % 360; s = Math.max(0, Math.min(1, s)); l = Math.max(0, Math.min(1, l));
  const c = (1 - Math.abs(2 * l - 1)) * s, x = c * (1 - Math.abs(((h / 60) % 2) - 1)), m = l - c / 2;
  const [r, g, b] = h < 60 ? [c, x, 0] : h < 120 ? [x, c, 0] : h < 180 ? [0, c, x] : h < 240 ? [0, x, c] : h < 300 ? [x, 0, c] : [c, 0, x];
  return [r, g, b].map(v => Math.round((v + m) * 255));
}
/**
 * op: {hue: degrees, sat: 1, light: 1, alpha: 1} or with tint: [r, g, b] (every coloured layer gets this hue; its own light /
 * dark stays) and white: true (white and grey layers too). A subtracting layer takes its colour OUT of the picture, so it gets
 * the opposite hue of the tint.
 */
export function mapColour([r, g, b, a], op, sub = false) {
  let [h, s, l] = rgb2hsl(r, g, b);
  const grey = s < 0.06 || l > 0.985 || l < 0.004;
  let keep = 0;                                             // how much of the old colour stays
  if (op.tint) {
    const [th, ts, tl] = rgb2hsl(...op.tint), chroma = (Math.max(r, g, b) - Math.min(r, g, b)) / 255, ramp = (from, to) => Math.max(0, Math.min(1, (chroma - from) / (to - from)));
    if (!grey || op.white) {
      // Dust is a dull brown that the stage's own (often blue) light falls on: a weak tint would come out in another hue. So
      // what has little colour of its own takes the tint's strength, or stays as it is when white and grey are to be left alone.
      const own = grey ? 0 : op.white ? ramp(0.1, 0.4) : 1;
      if (!op.white) keep = 1 - ramp(0.06, 0.16);
      h = sub ? th + 180 : th;
      if (!sub && ts > 0.05) l *= own + (1 - own) * (0.35 + 0.65 * Math.min(tl, 0.6));   // white has no room for a colour: down to it
      s = ts < 0.05 ? 0 : (1 - own) * ts + own * Math.max(0.15, s * ts);
    }
  } else if (!grey) h += op.hue || 0;
  if (!grey || op.tint) s *= op.sat ?? 1;
  l *= op.light ?? 1;
  const was = [r, g, b], o = hsl2rgb(h, s, l).map((v, i) => Math.round(v + (Math.min(255, was[i] * (op.light ?? 1)) - v) * keep));
  return [...o, sub ? a : Math.max(0, Math.min(255, Math.round(a * (op.alpha ?? 1))))];
}
export const isNeutral = op => !op.tint && !(op.hue % 360) && (op.sat ?? 1) === 1 && (op.light ?? 1) === 1 && (op.alpha ?? 1) === 1;

/** the EFL with mapColour() on every colour word; only: Set of element numbers (null = all) */
export function recolourEfl(d, op, only = null) {
  if (isNeutral(op)) return d.slice();
  const out = only ? splitBlocks(d, only, 1) : d.slice(), seen = new Set();
  for (const e of readEfl(out).els) {
    if (only && !only.has(e.k)) continue;
    for (const o of e.colours) {
      if (seen.has(o)) continue;                            // a body block shared by several elements: once
      seen.add(o);
      out.set(mapColour(colourAt(d === out ? d : out, o), op, e.sub), o);
    }
  }
  return out;
}
/** every colour of some elements set outright (both pairs and the colour track) */
export function setLayerColour(d, only, rgb) {
  const out = splitBlocks(d, only, 1), seen = new Set();
  for (const e of readEfl(out).els) {
    if (!only.has(e.k)) continue;
    e.colours.forEach(o => {
      if (seen.has(o)) return;
      seen.add(o);
      out.set(rgb, o);
    });
  }
  return out;
}

// ---- element groups (what a MEF record's mask picks; 0 = never drawn)
export function setMasks(d, masks) {
  const cur = readEfl(d), want = new Map([...masks].filter(([k, m]) => (cur.els[k].mask >>> 0) !== (m >>> 0)));
  let out = d.slice();
  // one split per target value: elements that keep sharing a block must get the same mask
  for (const m of new Set([...want.values()].map(v => v >>> 0))) {
    const ks = new Set([...want].filter(([, v]) => v >>> 0 === m).map(([k]) => k));
    out = splitBlocks(out, ks, 0);
    for (const e of readEfl(out).els) if (ks.has(e.k)) put32(out, e.com, m);
  }
  return out;
}
export const layersOff = d => readEfl(d).els.filter(e => !e.mask).map(e => e.k);
/** the element groups of an effect that can be drawn: [bit] */
export function groupBits(d) {
  let m = 0;
  for (const e of readEfl(d).els) if (e.mask !== 0xFFFFFFFF) m |= e.mask;
  return [...Array(32).keys()].filter(b => (m >>> b) & 1);
}

/**
 * An effect made ready to stand in for another: the calls that started the old one (masks) must find something in the new one.
 * callMasks: masks of the old effect's calls and elements; pick: 0 = keep the groups (a group the new effect lacks shows its
 * first group), else only this group of the source, for every call.
 */
export function fitGroups(src, callMasks, pick = 0) {
  let used = 0, has = 0;
  for (const m of callMasks) if ((m >>> 0) !== 0xFFFFFFFF) used |= m;
  const els = readEfl(src).els;
  for (const e of els) if (e.mask !== 0xFFFFFFFF) has |= e.mask;
  used >>>= 0; has >>>= 0;
  const masks = new Map();
  if (pick) { for (const e of els) masks.set(e.k, e.mask & pick ? (used || e.mask) >>> 0 : 0); return setMasks(src, masks); }
  const missing = (used & ~has) >>> 0;
  if (!missing || !has) return src.slice();
  const first = (has & -has) >>> 0;
  for (const e of els) if (e.mask !== 0xFFFFFFFF && e.mask & first) masks.set(e.k, (e.mask | missing) >>> 0);
  return setMasks(src, masks);
}

// ------------------------------------------------------------------------------------------------ ECO, MEF, EAN
/** [{kind, path}] by slot number (kind 0 = empty) */
export function readEco(d) {
  if (d.length < 0x14 || d[0] || d[1] !== 0x4F || d[2] !== 0x43 || d[3] !== 0x45) throw new Error('bukan daftar efek (ECO)');
  const n = be16(d, 6), sb = be32(d, 0x10), out = [];
  if (0x14 + 8 * n > d.length || sb > d.length) throw new Error('ECO terpotong');
  for (let i = 0; i < n; i++) {
    const kind = be32(d, 0x14 + 8 * i), o = be32(d, 0x18 + 8 * i);
    if (kind && sb + o >= d.length) throw new Error(`ECO slot ${i}: nama di luar file`);
    out.push(kind ? { kind, path: cstr(d, sb + o) } : { kind: 0, path: null });
  }
  return out;
}
export function writeEco(head, list) {
  const parts = [], tab = new Uint8Array(8 * list.length);
  let at = 0;
  list.forEach((e, i) => {
    put32(tab, 8 * i, e.kind); put32(tab, 8 * i + 4, e.kind ? at : 0xFFFFFFFF);
    if (e.kind) { const s = concat([latin1(e.path), new Uint8Array(1)]); parts.push(s); at += s.length; }
  });
  const h = head.slice(0, 0x14);
  put16(h, 6, list.length); put32(h, 0x10, 0x14 + tab.length);
  return concat([h, tab, ...parts]);
}

export const MEF_REC = 0x70;
/** one record of a MEF: words 0 collection, 1 slot, 9 joint, 10 groups, 12-14 offset (cm), 16-18 angle (degrees), 20 size, 22-27 further records */
export function readMef(d) {
  if (d.length < 0x10 || d[0] || d[1] !== 0x46 || d[2] !== 0x45 || d[3] !== 0x4D) throw new Error('bukan tabel panggilan efek (MEF)');
  const n = be16(d, 6);
  if (0x10 + MEF_REC * n > d.length) throw new Error('MEF terpotong');
  return Array.from({ length: n }, (_, i) => mefRec(d.slice(0x10 + MEF_REC * i, 0x10 + MEF_REC * (i + 1)), i));
}
function mefRec(raw, i) {
  const v3 = w => [f32(raw, 4 * w), f32(raw, 4 * w + 4), f32(raw, 4 * w + 8)];
  return { i, raw, coll: be32(raw, 0), slot: be32(raw, 4), joint: be32(raw, 36), mask: be32(raw, 40), offset: v3(12), angle: v3(16), scale: f32(raw, 80),
    next: [22, 24, 26].map(w => [be32(raw, 4 * w), be32(raw, 4 * w + 4)]).filter(([t, x]) => t !== 0xFFFFFFFF && x !== 0xFFFFFFFF) };
}
/** a record's bytes with some fields changed */
export function editRec(rec, { coll, slot, joint, mask, offset, angle, scale } = {}) {
  const r = rec.raw.slice();
  if (coll !== undefined) put32(r, 0, coll);
  if (slot !== undefined) put32(r, 4, slot);
  if (joint !== undefined) put32(r, 36, joint);
  if (mask !== undefined) put32(r, 40, mask);
  if (offset) offset.forEach((v, i) => putf32(r, 48 + 4 * i, v));
  if (angle) angle.forEach((v, i) => putf32(r, 64 + 4 * i, v));
  if (scale !== undefined) putf32(r, 80, scale);
  return r;
}
export function writeMef(head, recs) {
  const h = head.slice(0, 0x10);
  put16(h, 6, recs.length);
  return concat([h, ...recs.map(r => r.raw || r)]);
}
/** atlas tables: [{frames: [[x, y, w, h]]}] */
export function readEan(d) {
  if (d.length < 0x10 || d[0] || d[1] !== 0x4E || d[2] !== 0x41 || d[3] !== 0x45) throw new Error('bukan tabel gambar (EAN)');
  const n = be32(d, 12), out = [];
  for (let g = 0; g < n; g++) {
    const o = 0x10 + 0x20 * g, at = 0x10 + be32(d, o), c = be16(d, o + 4), frames = [];
    for (let i = 0; i < c && at + 8 * i + 8 <= d.length; i++) frames.push([0, 2, 4, 6].map(j => be16(d, at + 8 * i + j)));
    out.push({ frames });
  }
  return out;
}

// ------------------------------------------------------------------------------------------------ a character's effects
export const ownColl = pl => 10 + +pl.slice(2);
export const effectName = path => 'Efek ' + (path.split('\\').pop().replace(/^pl\d+_/, '') || path);
const isEco = (m, pl) => m.type === ECO && m.name.toLowerCase() === 'effect\\xls\\efl_' + pl;
const isMef = (m, pl) => m.type === MEF && m.name.toLowerCase() === 'effect\\mef\\' + pl;
export const ecoOf = (arc, pl) => arc.members.find(m => isEco(m, pl)) || null;
export const mefOf = (arc, pl) => arc.members.find(m => isMef(m, pl)) || null;

/** effect events of one motion: [{frame, bit, rec, len}] */
export function effectEvents(m) {
  const g = m.groups[1], per = eventFrames(g, m.frames);
  return eventEdges(g, m.frames).filter(([, b]) => b >= FX_FIRST_BIT && g.remap[b]).map(([frame, bit]) => {
    let len = 1;
    while (frame + len < m.frames && (per[frame + len] >>> bit) & 1) len++;
    return { frame, bit, rec: g.remap[bit], len };
  });
}
/** the motion with these effect events instead of its own; throws when one motion would need too many different calls at once */
export function setEffectEvents(m, events) {
  const out = cloneMotion(m), g = out.groups[1], per = eventFrames(g, m.frames), mine = new Set();
  for (let b = FX_FIRST_BIT; b < 32; b++) if (g.remap[b]) mine.add(b);
  let ever = 0, clear = 0;
  for (const b of mine) clear |= 1 << b;
  per.forEach((v, i) => { per[i] = (v & ~clear) >>> 0; ever |= per[i]; });
  const remap = g.remap.map((v, b) => (mine.has(b) ? 0 : v)), use = Array(32).fill(null);   // bit -> [event]
  const order = [31, 30, 29, 28, 27, 26].filter(b => !((ever >>> b) & 1) && !remap[b]);
  const fits = (list, e) => list.every(o => e.frame > o.frame + o.len || e.frame + e.len < o.frame);
  // events that keep their bit first, then the new ones
  for (const e of [...events].sort((a, b) => (b.bit !== undefined) - (a.bit !== undefined) || a.frame - b.frame)) {
    e.frame = Math.max(0, Math.min(m.frames - 1, Math.round(e.frame)));
    e.len = Math.max(1, Math.min(e.len || 1, m.frames - e.frame));
    const same = b => use[b] && use[b][0].rec === e.rec && fits(use[b], e);
    let bit = e.bit !== undefined && (!use[e.bit] || same(e.bit)) && !((ever >>> e.bit) & 1) ? e.bit : -1;
    if (bit < 0) bit = order.find(same) ?? -1;
    if (bit < 0) bit = order.find(b => !use[b]) ?? -1;
    if (bit < 0) throw new Error('gerak ini sudah memakai semua tempat efek (6 efek berbeda); hapus atau ganti salah satu dulu');
    (use[bit] = use[bit] || []).push(e); remap[bit] = e.rec;
    for (let f = e.frame; f < e.frame + e.len; f++) per[f] = (per[f] | (1 << bit)) >>> 0;
  }
  g.remap = remap; g.events = eventRuns(per);
  return out;
}

/** members a set of effect files needs from its own ARC: textures with palettes, atlas tables, models and their textures */
export function assetsFor(eflData, arc, texturesOf) {
  const out = [], seen = new Set();
  const add = name => {
    for (const m of arc.members) {
      if (m.name !== name || seen.has(m.key) || ![TEX, PLT, EAN, RMD].includes(m.type)) continue;
      seen.add(m.key);
      if (m.type === RMD && texturesOf) for (const t of texturesOf(m.data)) add(t);
      out.push(m);
    }
  };
  for (const e of readEfl(eflData).els) for (const a of e.assets) add(a);
  return out;
}

/** put new members where the game expects them: assets before the first effect, effects before the list (ECO) */
export function insertFx(arc, list) {
  const added = [];
  for (const m of list) {
    const old = arc.get(m.name, m.type);
    if (old) { if (!equalBytes(old.data, m.data)) throw new Error(`"${m.name}" sudah ada dengan isi lain`); continue; }
    const effect = m.type === EFL || m.type === E2D;
    let at = arc.members.findIndex(x => (effect ? x.type === ECO || x.type === MEF : [EFL, E2D, ECO, MEF].includes(x.type)));
    if (at < 0) at = arc.members.length;
    const c = new Member(m.name, m.type, m.flags, m.raw ? { raw: m.raw, size: m.size } : { data: m.data });
    arc.members.splice(at, 0, c); added.push(c);
  }
  return added;
}

/**
 * Bring one effect call (MEF record) of another character here. dst: {pl, arcs: [def, id]} (edited copies), src: {pl, arc}.
 * Returns the number of the record to use, or 0 when the call can't come along (a full-screen E2D picture); report gets notes.
 */
export function importCall(dst, src, recIdx, { texturesOf, report = [], memo = new Map(), hasJoint = () => true, tint = null } = {}) {
  const key = src.pl + ':' + recIdx;
  if (memo.has(key)) return memo.get(key);
  const rec = readMef(mefOf(src.arc, src.pl).data)[recIdx];
  if (!rec) { report.push(`panggilan efek #${recIdx} tidak ada di ${src.pl}`); return 0; }
  memo.set(key, 0);                                         // a chain that comes back to itself stops here
  const ch = {};
  if (rec.coll === ownColl(src.pl)) {
    const ent = readEco(ecoOf(src.arc, src.pl).data)[rec.slot];
    if (!ent || ent.kind !== 1) { report.push(ent && ent.kind === 2 ? `gambar layar penuh ${ent.path.split('\\').pop()} tidak ikut` : `slot efek ${rec.slot} kosong`); return 0; }
    ch.coll = ownColl(dst.pl); ch.slot = importEffect(dst, src, ent.path, { texturesOf, tint });
  } else if (rec.coll !== 0) { report.push('panggilan khusus kode game tidak ikut'); return 0; }
  if (rec.joint !== 0xFFFFFFFF && !hasJoint(rec.joint)) { ch.joint = rec.joint > 21 ? 8 : 0xFFFFFFFF; report.push(`titik tempel tulang ${rec.joint} tidak ada di sini: dipasang di tangan kanan`); }
  const raw = editRec(rec, ch);
  for (const w of [22, 24, 26]) {
    const t = be32(raw, 4 * w), x = be32(raw, 4 * w + 4);
    if (t === 0xFFFFFFFF || x === 0xFFFFFFFF) continue;
    const n = importCall(dst, src, x, { texturesOf, report, memo, hasJoint, tint });
    if (n) put32(raw, 4 * w + 4, n); else { put32(raw, 4 * w, 0xFFFFFFFF); put32(raw, 4 * w + 4, 0xFFFFFFFF); }
  }
  const n = addRecord(dst, raw);
  memo.set(key, n);
  return n;
}
/** append a MEF record (or find the same one, never number 0: 0 means "no effect" in a motion) */
export function addRecord(dst, raw) {
  const have = readMef(mefOf(dst.arcs[0], dst.pl).data), same = have.findIndex((r, i) => i > 0 && equalBytes(r.raw, raw));
  if (same > 0) return same;
  for (const a of dst.arcs) { const m = mefOf(a, dst.pl), list = readMef(m.data); m.setData(writeMef(m.data, [...list, { raw }])); }
  return have.length;
}
/** another character's effect file under this character's name, in its list; returns the slot */
export function importEffect(dst, src, path, { texturesOf, tint = null } = {}) {
  const leaf = path.split('\\').pop().replace(/^pl/, '').replace(/_/g, '');            // pl016_003 -> 016003
  const name = `effect\\efl\\pl\\${dst.pl}\\${dst.pl}_x${leaf}`;
  const list = readEco(ecoOf(dst.arcs[0], dst.pl).data);
  let slot = list.findIndex(e => e.kind === 1 && e.path === name);
  if (slot >= 0) return slot;
  const sm = src.arc.get(path, EFL);
  if (!sm) throw new Error('efek sumber tidak ada: ' + path);
  slot = list.length;
  if (slot >= ECO_MAX) { slot = list.map(e => e.kind).lastIndexOf(0); if (slot < 0) throw new Error('daftar efek karakter ini penuh (64)'); }
  const need = assetsFor(sm.data, src.arc, texturesOf), data = tint ? recolourEfl(sm.data, tint) : sm.data;
  for (const a of dst.arcs) {
    insertFx(a, need);
    insertFx(a, [new Member(name, EFL, sm.flags, { data })]);
    const em = ecoOf(a, dst.pl), l = readEco(em.data);
    l[slot] = { kind: 1, path: name };
    em.setData(writeEco(em.data, l));
  }
  return slot;
}
/** a motion of another character with its effects: every call brought along */
export function carryEffects(m, src, dst, opts = {}) {
  const report = opts.report || [], memo = new Map(), ev = [];
  for (const e of effectEvents(src.motion)) {
    const rec = importCall(dst, src, e.rec, { ...opts, report, memo });
    if (rec) ev.push({ frame: Math.round(e.frame * (m.frames - 1) / Math.max(1, src.motion.frames - 1)), len: e.len, bit: e.bit, rec });
  }
  return { motion: setEffectEvents(m, ev), count: ev.length, report };
}

/**
 * Drop what nothing uses any more: records and slots past the game's own when no edited motion names them, then effect files the
 * list no longer has, then their assets. arcs: [{arc, orig}] of def and id; motions: LmtDocs of the character that were edited.
 */
export function dropUnused(pl, arcs, motions) {
  const [first] = arcs, m0 = readMef(mefOf(first.orig, pl).data).length;
  const used = motions.some(d => d.slots.some(m => m && effectEvents(m).some(e => e.rec >= m0)));
  for (const { arc, orig } of arcs) {
    if (!used) {
      const m = mefOf(arc, pl), o = mefOf(orig, pl), list = readMef(m.data);
      if (list.length > m0) m.setData(list.slice(0, m0).every((r, i) => equalBytes(r.raw, readMef(o.data)[i].raw)) ? o.data : writeMef(m.data, list.slice(0, m0)));
      const e = ecoOf(arc, pl), eo = ecoOf(orig, pl);
      if (!equalBytes(e.data, eo.data)) e.setData(eo.data);
    }
    const listed = new Set(readEco(ecoOf(arc, pl).data).filter(e => e.kind === 1).map(e => e.path));
    arc.members = arc.members.filter(m => orig.get(m.name, m.type) || m.type !== EFL || listed.has(m.name));
    const need = new Set();
    for (const m of arc.members) if (m.type === EFL) for (const e of readEfl(m.data).els) for (const a of e.assets) need.add(a);
    const models = arc.members.filter(m => m.type === RMD && need.has(m.name)).map(m => strings(m.data));
    arc.members = arc.members.filter(m => orig.get(m.name, m.type) || ![TEX, PLT, EAN, RMD].includes(m.type) || !/^effect\\/.test(m.name) || need.has(m.name) || models.some(s => s.includes(m.name)));
  }
}

/** what would break the game in this character's effects: [text]. shared: names in battle.arc */
export function checkFx(pl, arc, shared, { motions = [], orig = null } = {}) {
  const bad = [], eco = ecoOf(arc, pl), mef = mefOf(arc, pl), names = new Set(arc.members.map(m => m.name));
  if (!eco || !mef) return bad;
  const list = readEco(eco.data), recs = readMef(mef.data);
  if (list.length > ECO_MAX) bad.push(`daftar efek ${list.length} slot, paling banyak ${ECO_MAX}`);
  list.forEach((e, i) => { if (e.kind === 1 && !arc.get(e.path, EFL)) bad.push(`slot ${i}: efek ${e.path.split('\\').pop()} tidak ada di file`); });
  const old = orig && mefOf(orig, pl) ? readMef(mefOf(orig, pl).data) : [];                    // the game itself has one such call (pl008)
  recs.forEach(r => {
    if (orig && r.coll === ownColl(pl) && !(list[r.slot] && list[r.slot].kind) && !(old[r.i] && equalBytes(old[r.i].raw, r.raw))) bad.push(`panggilan ${r.i}: slot ${r.slot} kosong`);
    for (const [, x] of r.next) if (x >= recs.length && x < 0x10000) bad.push(`panggilan ${r.i}: lanjutannya (${x}) tidak ada`);
  });
  for (const m of arc.members) {
    if (m.type !== EFL) continue;
    const o = orig && orig.get(m.name, EFL);
    if (o && equalBytes(o.data, m.data)) continue;
    for (const e of readEfl(m.data).els) for (const a of e.assets) if (!names.has(a) && !shared.has(a)) bad.push(`${m.short}: ${a.split('\\').pop()} tidak ikut`);
  }
  for (const { doc, before } of motions) doc.slots.forEach((m, i) => {
    if (!m) return;
    const old = before && before.slots[i] ? new Set(effectEvents(before.slots[i]).map(e => e.rec)) : new Set();
    for (const e of effectEvents(m)) if (e.rec >= recs.length && !old.has(e.rec)) bad.push(`gerak #${i}: panggilan efek ${e.rec} tidak ada`);
  });
  return [...new Set(bad)];
}
export const fxKey = m => m.name + ':' + hex8(m.type);
