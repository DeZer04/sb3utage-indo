// Cutscene captions: the game's caption message set drawn with its own font atlas, so Japanese and the translation
// (which brings its own glyphs) both show as the game shows them. Formats as the translation tooling reads them
// (F:\utage\tools\mtmsg.py; the caption set as tools/build_captions.py builds it into rom/battle.arc):
//   MSG "\0GSM" (10c460e6): u32 ?, u32 total u16 units, u32 count, count x (u32 offset, u32 length) in u16 units,
//       then the u16 body; a string = glyph indices ended by 0xFFFF. 0xFFFE new line; 0xD000-0xDFFF references to the
//       "_r" set; >= 0xF000 control codes, some with u16 arguments.
//   FNT "\0TNF" (1d609ffb): u32 ?, u32 count, u32 height, u32 size, 12 bytes, then count x (u8 page, u8 slot, u16 x,
//       u16 y, u16 width): where each glyph sits in its atlas page <set>_NN_ID_HQ (TEX + PLT).
// IdCaption.mMsgId (the scene scheduler) picks the string per frame; -1 = none.
import { be16, be32 } from './bin.js';
import { texRGBA } from './tex.js';

export const CAP = 'msg\\caption\\jpn\\caption', MSG_T = 0x10C460E6, FNT_T = 0x1D609FFB;
const TEX_T = 0x241F5DEB, PLT_T = 0x619CF7E7;
const CTRL_ARGS = { 0xFC0D: 1, 0xFC0E: 2, 0xFC0F: 1, 0xFC16: 1, 0xFC17: 3, 0xFED2: 2, 0xFF92: 1, 0xFFFA: 1, 0xFFFB: 1, 0xFF90: 1 };

export function parseMsg(d) {
  if (!(d[1] === 0x47 && d[2] === 0x53 && d[3] === 0x4D)) throw new Error('bukan MSG');
  const total = be32(d, 8), cnt = be32(d, 12), base = 16 + 8 * cnt, out = [];
  for (let i = 0; i < cnt; i++) {
    const off = be32(d, 16 + 8 * i), len = be32(d, 20 + 8 * i);
    if (!len || off + len > total) { out.push(null); continue; }
    const s = [];
    for (let k = 0; k < len - 1; k++) s.push(be16(d, base + 2 * (off + k)));
    out.push(s);
  }
  return out;
}
export function parseFnt(d) {
  if (!(d[1] === 0x54 && d[2] === 0x4E && d[3] === 0x46)) throw new Error('bukan FNT');
  const cnt = be32(d, 8), height = be32(d, 12), glyphs = [];
  for (let i = 0; i < cnt; i++) { const o = 0x20 + 8 * i; glyphs.push({ page: d[o], x: be16(d, o + 2), y: be16(d, o + 4), w: be16(d, o + 6) }); }
  return { height, glyphs };
}

/** the caption set of an ARC (null when it has none): {strings, fnt, pages: [canvas]} */
export function captionSet(arc) {
  const m = arc && arc.get(CAP, MSG_T), f = arc && arc.get(CAP, FNT_T);
  if (!m || !f) return null;
  const fnt = parseFnt(f.data), pages = [];
  const n = 1 + Math.max(0, ...fnt.glyphs.map(g => g.page));
  for (let p = 0; p < n; p++) {
    const name = `${CAP}_${String(p).padStart(2, '0')}_ID_HQ`, t = arc.get(name, TEX_T), pl = arc.get(name, PLT_T);
    if (!t) { pages.push(null); continue; }
    const r = texRGBA(t.data, pl && pl.data), c = document.createElement('canvas');
    c.width = r.w; c.height = r.h;
    c.getContext('2d').putImageData(new ImageData(new Uint8ClampedArray(r.rgba.buffer.slice(r.rgba.byteOffset, r.rgba.byteOffset + r.rgba.length)), r.w, r.h), 0, 0);
    pages.push(c);
  }
  return { strings: parseMsg(m.data), fnt, pages };
}

/** one caption drawn into a canvas (white glyphs with a dark outline), or null */
export function drawCaption(set, id, scale = 1) {
  const s = set && set.strings[id];
  if (!s) return null;
  const lines = [[]];
  for (let i = 0; i < s.length; i++) {
    const v = s[i];
    if (v === 0xFFFE) { lines.push([]); continue; }
    if (v === 0xFF90 && i + 1 < s.length) { scale *= s[i + 1] / 100; i++; continue; }   // text scale (percent)
    if (v >= 0xF000) { i += CTRL_ARGS[v] || 0; continue; }
    if (v >= 0xD000 && v <= 0xDFFF) continue;              // a reference into the "_r" set: not shown
    const g = set.fnt.glyphs[v];
    if (g) lines[lines.length - 1].push(g);
  }
  const H = set.fnt.height, gap = 2, width = Math.max(1, ...lines.map(l => l.reduce((n, g) => n + g.w, 0)));
  const c = document.createElement('canvas');
  c.width = Math.ceil((width + 8) * scale); c.height = Math.ceil((lines.length * (H + gap) + 8) * scale);
  const ctx = c.getContext('2d');
  ctx.scale(scale, scale);
  ctx.shadowColor = 'rgba(0,0,0,.95)'; ctx.shadowBlur = 3;
  lines.forEach((l, k) => {
    let x = 4 + (width - l.reduce((n, g) => n + g.w, 0)) / 2;
    const y = 4 + k * (H + gap);
    for (const g of l) { const page = set.pages[g.page]; if (page) ctx.drawImage(page, g.x, g.y, g.w, H, x, y, g.w, H); x += g.w; }
  });
  return c;
}
