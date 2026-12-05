// MT TEX members ("\0XET" + a one-texture BRRES with a TEX0) and GX texture formats: decode every format the
// models use, encode CMPR (a DXT1 encoder: principal axis + least-squares refinement, 3-colour mode for cut-out
// alpha) and the plain formats, and write a TEX member byte-compatible with the game's own layout.
import { be16, be32, f32, put16, put32, putf32, cstr, latin1 } from './bin.js';

export const FMT = { I4: 0, I8: 1, IA4: 2, IA8: 3, RGB565: 4, RGB5A3: 5, RGBA8: 6, C4: 8, C8: 9, C14X2: 10, CMPR: 14 };
export const FMT_NAME = Object.fromEntries(Object.entries(FMT).map(([k, v]) => [v, k]));
// block width, block height, bits per pixel
const BLOCK = { 0: [8, 8, 4], 1: [8, 4, 8], 2: [8, 4, 8], 3: [4, 4, 16], 4: [4, 4, 16], 5: [4, 4, 16], 6: [4, 4, 32],
  8: [8, 8, 4], 9: [8, 4, 8], 10: [4, 4, 16], 14: [8, 8, 4] };

export function levelSize(fmt, w, h) {
  const [bw, bh, bpp] = BLOCK[fmt];
  return Math.ceil(w / bw) * Math.ceil(h / bh) * bw * bh * bpp / 8;
}

/** TEX member -> {fmt, width, height, mips, levels: [{w, h, off, size}], name, tex0, flags} */
export function parseTex(d) {
  if (d[1] !== 0x58 || d[2] !== 0x45 || d[3] !== 0x54) throw new Error('not a TEX member');
  let t = -1;
  for (let i = 0x20; i + 4 <= d.length; i += 4) if (d[i] === 0x54 && d[i + 1] === 0x45 && d[i + 2] === 0x58 && d[i + 3] === 0x30) { t = i; break; }
  if (t < 0) throw new Error('TEX0 not found');
  const dataOff = t + be32(d, t + 0x10), width = be16(d, t + 0x1C), height = be16(d, t + 0x1E);
  const fmt = be32(d, t + 0x20), mips = be32(d, t + 0x24);
  if (!BLOCK[fmt]) throw new Error('GX format ' + fmt);
  const levels = [];
  let off = dataOff, w = width, h = height;
  for (let i = 0; i < mips; i++) {
    const size = levelSize(fmt, w, h);
    levels.push({ w, h, off, size });
    off += size; w = Math.max(1, w >> 1); h = Math.max(1, h >> 1);
  }
  return { fmt, width, height, mips, levels, tex0: t, flags: be32(d, t + 0x18), name: cstr(d, t + be32(d, t + 0x14)),
    minLod: f32(d, t + 0x28), maxLod: f32(d, t + 0x2C) };
}

// ------------------------------------------------------------------------------------------------ decode
const x5 = v => (v << 3) | (v >> 2), x6 = v => (v << 2) | (v >> 4), x4 = v => v * 17, x3 = v => (v << 5) | (v << 2) | (v >> 1);
function c565(v, out, o) { out[o] = x5(v >> 11); out[o + 1] = x6((v >> 5) & 63); out[o + 2] = x5(v & 31); out[o + 3] = 255; }
function c5a3(v, out, o) {
  if (v & 0x8000) { out[o] = x5((v >> 10) & 31); out[o + 1] = x5((v >> 5) & 31); out[o + 2] = x5(v & 31); out[o + 3] = 255; }
  else { out[o] = x4((v >> 8) & 15); out[o + 1] = x4((v >> 4) & 15); out[o + 2] = x4(v & 15); out[o + 3] = x3((v >> 12) & 7); }
}
const blend38 = (a, b) => (a * 3 + b * 5) >> 3;      // Dolphin's CMPR interpolation (hardware 3/8, 5/8)

/** One mip level -> RGBA8 (w*h*4). `pal`: Uint16Array of palette entries (C4/C8) with its GX palette format. */
export function decodeLevel(d, fmt, w, h, off, pal = null, palFmt = 0) {
  const out = new Uint8Array(w * h * 4);
  const [bw, bh] = BLOCK[fmt];
  const bx = Math.ceil(w / bw), by = Math.ceil(h / bh);
  let p = off;
  const put = (x, y, r, g, b, a) => { if (x < w && y < h) { const o = (y * w + x) * 4; out[o] = r; out[o + 1] = g; out[o + 2] = b; out[o + 3] = a; } };
  const tmp = new Uint8Array(4), pals = [new Uint8Array(4), new Uint8Array(4), new Uint8Array(4), new Uint8Array(4)];
  for (let ty = 0; ty < by; ty++) for (let tx = 0; tx < bx; tx++) {
    const X = tx * bw, Y = ty * bh;
    if (fmt === 14) {
      for (let s = 0; s < 4; s++) {
        const c0 = be16(d, p), c1 = be16(d, p + 2);
        c565(c0, pals[0], 0); c565(c1, pals[1], 0);
        if (c0 > c1) {
          for (let k = 0; k < 3; k++) { pals[2][k] = blend38(pals[1][k], pals[0][k]); pals[3][k] = blend38(pals[0][k], pals[1][k]); }
          pals[2][3] = pals[3][3] = 255;
        } else {
          for (let k = 0; k < 3; k++) pals[2][k] = pals[3][k] = (pals[0][k] + pals[1][k]) >> 1;
          pals[2][3] = 255; pals[3][3] = 0;
        }
        const sx = X + (s & 1) * 4, sy = Y + (s >> 1) * 4;
        for (let r = 0; r < 4; r++) {
          const bits = d[p + 4 + r];
          for (let c = 0; c < 4; c++) { const q = pals[(bits >> (6 - 2 * c)) & 3]; put(sx + c, sy + r, q[0], q[1], q[2], q[3]); }
        }
        p += 8;
      }
      continue;
    }
    if (fmt === 6) {
      for (let i = 0; i < 16; i++) {
        const x = X + (i & 3), y = Y + (i >> 2);
        put(x, y, d[p + 2 * i + 1], d[p + 32 + 2 * i], d[p + 32 + 2 * i + 1], d[p + 2 * i]);
      }
      p += 64;
      continue;
    }
    for (let y = 0; y < bh; y++) for (let x = 0; x < bw; x++) {
      let v;
      switch (fmt) {
        case 0: case 8: { const b = d[p + ((y * bw + x) >> 1)]; v = x & 1 ? b & 15 : b >> 4; break; }
        case 1: case 2: case 9: v = d[p + y * bw + x]; break;
        default: v = be16(d, p + 2 * (y * bw + x));
      }
      switch (fmt) {
        case 0: put(X + x, Y + y, v * 17, v * 17, v * 17, v * 17); break;
        case 1: put(X + x, Y + y, v, v, v, v); break;
        case 2: put(X + x, Y + y, (v & 15) * 17, (v & 15) * 17, (v & 15) * 17, (v >> 4) * 17); break;
        case 3: put(X + x, Y + y, v & 255, v & 255, v & 255, v >> 8); break;
        case 4: c565(v, tmp, 0); put(X + x, Y + y, tmp[0], tmp[1], tmp[2], 255); break;
        case 5: c5a3(v, tmp, 0); put(X + x, Y + y, tmp[0], tmp[1], tmp[2], tmp[3]); break;
        default: {                                     // C4 / C8 / C14X2
          const e = pal ? pal[Math.min(v & 0x3fff, pal.length - 1)] : v;
          if (palFmt === 0) put(X + x, Y + y, e & 255, e & 255, e & 255, e >> 8);
          else if (palFmt === 1) { c565(e, tmp, 0); put(X + x, Y + y, tmp[0], tmp[1], tmp[2], 255); }
          else { c5a3(e, tmp, 0); put(X + x, Y + y, tmp[0], tmp[1], tmp[2], tmp[3]); }
        }
      }
    }
    p += bw * bh * BLOCK[fmt][2] / 8;
  }
  return out;
}

// ------------------------------------------------------------------------------------------------ mips
/** 2x2 box filter (alpha-weighted colour so cut-out edges do not darken). */
export function downsample(rgba, w, h) {
  const nw = Math.max(1, w >> 1), nh = Math.max(1, h >> 1), out = new Uint8Array(nw * nh * 4);
  for (let y = 0; y < nh; y++) for (let x = 0; x < nw; x++) {
    let r = 0, g = 0, b = 0, a = 0, n = 0;
    for (let dy = 0; dy < 2; dy++) for (let dx = 0; dx < 2; dx++) {
      const sx = Math.min(w - 1, 2 * x + dx), sy = Math.min(h - 1, 2 * y + dy), o = (sy * w + sx) * 4, al = rgba[o + 3] + 1;
      r += rgba[o] * al; g += rgba[o + 1] * al; b += rgba[o + 2] * al; a += rgba[o + 3]; n += al;
    }
    const o = (y * nw + x) * 4;
    out[o] = Math.round(r / n); out[o + 1] = Math.round(g / n); out[o + 2] = Math.round(b / n); out[o + 3] = Math.round(a / 4);
  }
  return out;
}

// ------------------------------------------------------------------------------------------------ CMPR encoder
const q5 = v => Math.min(31, Math.max(0, Math.round(v * 31 / 255)));
const q6 = v => Math.min(63, Math.max(0, Math.round(v * 63 / 255)));
const pack565 = (r, g, b) => (q5(r) << 11) | (q6(g) << 5) | q5(b);

/** Palette (4 x rgb, ints) of two 565 endpoints as the decoder above builds it. */
function palette(c0, c1, pal) {
  pal[0] = x5(c0 >> 11); pal[1] = x6((c0 >> 5) & 63); pal[2] = x5(c0 & 31);
  pal[3] = x5(c1 >> 11); pal[4] = x6((c1 >> 5) & 63); pal[5] = x5(c1 & 31);
  if (c0 > c1) for (let k = 0; k < 3; k++) { pal[6 + k] = blend38(pal[3 + k], pal[k]); pal[9 + k] = blend38(pal[k], pal[3 + k]); }
  else for (let k = 0; k < 3; k++) pal[6 + k] = pal[9 + k] = (pal[k] + pal[3 + k]) >> 1;
}

const PAL = new Int32Array(12), IDX = new Uint8Array(16);
/** Indices + squared error of block px (16 x rgba) for endpoints c0, c1 (4 colours when c0 > c1). */
function fit(px, c0, c1, trans, idx) {
  palette(c0, c1, PAL);
  const four = c0 > c1;
  let err = 0;
  for (let i = 0; i < 16; i++) {
    const o = i * 4;
    if (trans && px[o + 3] < 128) { idx[i] = 3; continue; }
    let best = 0, be = 1e9;
    for (let k = 0; k < (four ? 4 : 3); k++) {
      const dr = px[o] - PAL[3 * k], dg = px[o + 1] - PAL[3 * k + 1], db = px[o + 2] - PAL[3 * k + 2];
      const e = dr * dr * 2 + dg * dg * 4 + db * db;          // a little perceptual weighting
      if (e < be) { be = e; best = k; }
    }
    idx[i] = best; err += be;
  }
  return err;
}

/** Least-squares endpoints for fixed indices (weights of c0 per index for 4- and 3-colour modes). */
const W4 = [1, 0, 5 / 8, 3 / 8], W3 = [1, 0, 0.5, 0];
function refine(px, idx, four, trans) {
  const W = four ? W4 : W3;
  let aa = 0, ab = 0, bb = 0;
  const ax = [0, 0, 0], bx = [0, 0, 0];
  for (let i = 0; i < 16; i++) {
    if (trans && px[i * 4 + 3] < 128) continue;
    if (!four && idx[i] === 3) continue;
    const a = W[idx[i]], b = 1 - a;
    aa += a * a; ab += a * b; bb += b * b;
    for (let k = 0; k < 3; k++) { ax[k] += a * px[i * 4 + k]; bx[k] += b * px[i * 4 + k]; }
  }
  const det = aa * bb - ab * ab;
  if (Math.abs(det) < 1e-6) return null;
  const e0 = [0, 0, 0], e1 = [0, 0, 0];
  for (let k = 0; k < 3; k++) { e0[k] = (ax[k] * bb - bx[k] * ab) / det; e1[k] = (bx[k] * aa - ax[k] * ab) / det; }
  return [pack565(e0[0], e0[1], e0[2]), pack565(e1[0], e1[1], e1[2])];
}

function encodeBlock(px, out, o) {
  let trans = false, opaque = 0;
  for (let i = 0; i < 16; i++) if (px[i * 4 + 3] < 128) trans = true; else opaque++;
  let c0 = 0, c1 = 0, idx = IDX;
  const best = new Uint8Array(16);
  if (opaque === 0) {
    c0 = 0; c1 = 0; best.fill(3);
  } else {
    // principal axis of the opaque colours
    let mr = 0, mg = 0, mb = 0;
    for (let i = 0; i < 16; i++) if (!(trans && px[i * 4 + 3] < 128)) { mr += px[i * 4]; mg += px[i * 4 + 1]; mb += px[i * 4 + 2]; }
    mr /= opaque; mg /= opaque; mb /= opaque;
    let crr = 0, crg = 0, crb = 0, cgg = 0, cgb = 0, cbb = 0;
    for (let i = 0; i < 16; i++) {
      if (trans && px[i * 4 + 3] < 128) continue;
      const r = px[i * 4] - mr, g = px[i * 4 + 1] - mg, b = px[i * 4 + 2] - mb;
      crr += r * r; crg += r * g; crb += r * b; cgg += g * g; cgb += g * b; cbb += b * b;
    }
    let vr = 0.9, vg = 1, vb = 0.7;
    for (let it = 0; it < 6; it++) {
      const nr = crr * vr + crg * vg + crb * vb, ng = crg * vr + cgg * vg + cgb * vb, nb = crb * vr + cgb * vg + cbb * vb;
      const len = Math.hypot(nr, ng, nb);
      if (len < 1e-9) break;
      vr = nr / len; vg = ng / len; vb = nb / len;
    }
    let lo = 1e9, hi = -1e9;
    for (let i = 0; i < 16; i++) {
      if (trans && px[i * 4 + 3] < 128) continue;
      const t = (px[i * 4] - mr) * vr + (px[i * 4 + 1] - mg) * vg + (px[i * 4 + 2] - mb) * vb;
      if (t < lo) lo = t; if (t > hi) hi = t;
    }
    let a = pack565(mr + vr * hi, mg + vg * hi, mb + vb * hi), b = pack565(mr + vr * lo, mg + vg * lo, mb + vb * lo);
    let bestErr = 1e18;
    const tryPair = (p, q, wantFour) => {
      if (wantFour) { if (p === q) return; if (p < q) [p, q] = [q, p]; } else if (p > q) [p, q] = [q, p];
      const e = fit(px, p, q, trans, idx);
      if (e < bestErr) { bestErr = e; c0 = p; c1 = q; best.set(idx); }
    };
    const modes = trans ? [false] : [true, false];
    for (const four of modes) {
      tryPair(a, b, four);
      for (let it = 0; it < 2; it++) {          // least squares on the best indices so far
        const r = refine(px, best, four, trans);
        if (!r) break;
        tryPair(r[0], r[1], four);
      }
    }
  }
  out[o] = c0 >> 8; out[o + 1] = c0 & 255; out[o + 2] = c1 >> 8; out[o + 3] = c1 & 255;
  for (let r = 0; r < 4; r++) out[o + 4 + r] = (best[r * 4] << 6) | (best[r * 4 + 1] << 4) | (best[r * 4 + 2] << 2) | best[r * 4 + 3];
}

/** RGBA (w*h*4) -> CMPR level bytes */
export function encodeCMPR(rgba, w, h) {
  const bx = Math.ceil(w / 8), by = Math.ceil(h / 8), out = new Uint8Array(bx * by * 32), px = new Uint8Array(64);
  let o = 0;
  for (let ty = 0; ty < by; ty++) for (let tx = 0; tx < bx; tx++) for (let s = 0; s < 4; s++) {
    const sx = tx * 8 + (s & 1) * 4, sy = ty * 8 + (s >> 1) * 4;
    for (let i = 0; i < 16; i++) {
      const x = Math.min(w - 1, sx + (i & 3)), y = Math.min(h - 1, sy + (i >> 2)), p = (y * w + x) * 4;
      px[i * 4] = rgba[p]; px[i * 4 + 1] = rgba[p + 1]; px[i * 4 + 2] = rgba[p + 2]; px[i * 4 + 3] = rgba[p + 3];
    }
    encodeBlock(px, out, o); o += 8;
  }
  return out;
}

/** RGBA -> one level of a plain GX format (I4 I8 IA4 IA8 RGB565 RGB5A3 RGBA8 CMPR). */
export function encodeLevel(rgba, w, h, fmt) {
  if (fmt === 14) return encodeCMPR(rgba, w, h);
  const [bw, bh, bpp] = BLOCK[fmt];
  const bx = Math.ceil(w / bw), by = Math.ceil(h / bh), out = new Uint8Array(levelSize(fmt, w, h));
  let p = 0;
  const px = (x, y) => (Math.min(h - 1, y) * w + Math.min(w - 1, x)) * 4;
  const luma = o => Math.round((rgba[o] * 299 + rgba[o + 1] * 587 + rgba[o + 2] * 114) / 1000);
  for (let ty = 0; ty < by; ty++) for (let tx = 0; tx < bx; tx++) {
    const X = tx * bw, Y = ty * bh;
    if (fmt === 6) {
      for (let i = 0; i < 16; i++) {
        const o = px(X + (i & 3), Y + (i >> 2));
        out[p + 2 * i] = rgba[o + 3]; out[p + 2 * i + 1] = rgba[o]; out[p + 32 + 2 * i] = rgba[o + 1]; out[p + 33 + 2 * i] = rgba[o + 2];
      }
      p += 64; continue;
    }
    for (let y = 0; y < bh; y++) for (let x = 0; x < bw; x++) {
      const o = px(X + x, Y + y), i = y * bw + x;
      const r = rgba[o], g = rgba[o + 1], b = rgba[o + 2], a = rgba[o + 3];
      switch (fmt) {
        case 0: { const v = luma(o) >> 4; out[p + (i >> 1)] |= i & 1 ? v : v << 4; break; }
        case 1: out[p + i] = luma(o); break;
        case 2: out[p + i] = ((a >> 4) << 4) | (luma(o) >> 4); break;
        case 3: put16(out, p + 2 * i, (a << 8) | luma(o)); break;
        case 4: put16(out, p + 2 * i, (q5(r) << 11) | (q6(g) << 5) | q5(b)); break;
        case 5: put16(out, p + 2 * i, a >= 0xE0 ? 0x8000 | ((r >> 3) << 10) | ((g >> 3) << 5) | (b >> 3)
          : ((a >> 5) << 12) | ((r >> 4) << 8) | ((g >> 4) << 4) | (b >> 4)); break;
        default: throw new Error('encode ' + FMT_NAME[fmt] + ' not supported');
      }
    }
    p += bw * bh * bpp / 8;
  }
  return out;
}

/** RGBA level 0 -> every mip level of `fmt`, concatenated; level k is the 2x2 box filter of level k-1. */
export function encodeMips(rgba, w, h, fmt, mips, onLevel) {
  const parts = [];
  let img = rgba, cw = w, ch = h;
  for (let i = 0; i < mips; i++) {
    if (i) { img = downsample(img, cw, ch); cw = Math.max(1, cw >> 1); ch = Math.max(1, ch >> 1); }
    parts.push(encodeLevel(img, cw, ch, fmt));
    if (onLevel) onLevel(i, mips);
  }
  let n = 0;
  for (const q of parts) n += q.length;
  const out = new Uint8Array(n);
  let o = 0;
  for (const q of parts) { out.set(q, o); o += q.length; }
  return out;
}

// ------------------------------------------------------------------------------------------------ writing
/** Highest set bit of a name compared with the empty string: the NW4R dictionary bit of a one-entry dict. */
function dictBit(name) {
  const L = name.length, c = name.charCodeAt(L - 1);
  return (L - 1) * 8 + (31 - Math.clz32(c));
}

/** A TEX member in the game's layout: XET header, BRRES with root -> Textures(NW4R) -> name -> TEX0, strings,
 *  padded to 32 bytes. `data` = all mip levels. `flags` / `minLod` from the original (0 on the disc). */
export function buildTex({ name, fmt, width, height, mips, data, flags = 0, minLod = 0, size = 0 }) {
  const folder = 'Textures(NW4R)';
  const strLen = s => (4 + s.length + 1 + 3) & ~3;
  const tex0Size = 0x40 + data.length;
  const strings = 0xE0 + data.length;
  const end = strings + strLen(folder) + strLen(name);
  // the disc's padding after the strings varies (12..124 bytes, 32-byte multiple); a re-encode of the same size
  // keeps the original's, a new size gets the most common one
  const total = size || ((end + 0x1c + 31) & ~31);
  if (total < end || total % 32) throw new Error('TEX size ' + total);
  const d = new Uint8Array(total);
  d.set([0, 0x58, 0x45, 0x54]); put32(d, 4, 0x87); put32(d, 8, 0x20);
  d.set(latin1('bres'), 0x20); d.set([0xFE, 0xFF, 0, 0], 0x24); put32(d, 0x28, total - 0x20); put16(d, 0x2C, 0x10); put16(d, 0x2E, 2);
  d.set(latin1('root'), 0x30); put32(d, 0x34, 0x58);
  const dict = (at, nameAbs, dataAbs, bit) => {
    put32(d, at, 0x28); put32(d, at + 4, 1);
    put16(d, at + 8, 0xFFFF); put16(d, at + 12, 1);
    put16(d, at + 24, bit); put16(d, at + 28, 0); put16(d, at + 30, 1);
    put32(d, at + 32, nameAbs - at); put32(d, at + 36, dataAbs - at);
  };
  const folderStr = strings + 4, nameStr = strings + strLen(folder) + 4;
  dict(0x38, folderStr, 0x60, dictBit(folder));
  dict(0x60, nameStr, 0xA0, dictBit(name));
  const t = 0xA0;
  d.set(latin1('TEX0'), t); put32(d, t + 4, tex0Size); put32(d, t + 8, 3); put32(d, t + 12, (0x20 - t) >>> 0);
  put32(d, t + 0x10, 0x40); put32(d, t + 0x14, nameStr - t); put32(d, t + 0x18, flags);
  put16(d, t + 0x1C, width); put16(d, t + 0x1E, height); put32(d, t + 0x20, fmt); put32(d, t + 0x24, mips);
  putf32(d, t + 0x28, minLod); putf32(d, t + 0x2C, mips - 1);
  d.set(data, 0xE0);
  put32(d, strings, folder.length); d.set(latin1(folder), strings + 4);
  put32(d, nameStr - 4, name.length); d.set(latin1(name), nameStr);
  return d;
}

/** Re-encode a TEX member from RGBA level 0 (any power-of-two size up to 1024). Keeps format, name and mip count
 *  (fewer when the new size has fewer levels). */
export function retexture(orig, rgba, w, h, onLevel) {
  const t = parseTex(orig);
  const fmt = t.fmt === 8 || t.fmt === 9 || t.fmt === 10 ? FMT.CMPR : t.fmt;
  const maxMips = 1 + Math.floor(Math.log2(Math.min(w, h)));
  const mips = Math.max(1, Math.min(t.mips, maxMips));
  const data = encodeMips(rgba, w, h, fmt, mips, onLevel);
  const same = w === t.width && h === t.height && mips === t.mips && fmt === t.fmt;
  return buildTex({ name: t.name, fmt, width: w, height: h, mips, data, flags: t.flags, minLod: t.minLod, size: same ? orig.length : 0 });
}


// ------------------------------------------------------------------------------------------------ palettes
/** PLT member ("\0TLP" + BRRES with a PLT0) -> {fmt (0 IA8, 1 RGB565, 2 RGB5A3), count, dataOff, entries} */
export function parsePlt(d) {
  let p = -1;
  for (let i = 0; i + 4 <= d.length; i += 4) if (d[i] === 0x50 && d[i + 1] === 0x4C && d[i + 2] === 0x54 && d[i + 3] === 0x30) { p = i; break; }
  if (p < 0) throw new Error('PLT0 not found');
  const dataOff = p + be32(d, p + 0x10), fmt = be32(d, p + 0x18), count = be16(d, p + 0x1C);
  const entries = new Uint16Array(count);
  for (let i = 0; i < count; i++) entries[i] = be16(d, dataOff + 2 * i);
  return { fmt, count, dataOff, entries, plt0: p };
}

/** RGBA of one level of a TEX member (with its PLT member for C4 / C8 / C14X2) */
export function texRGBA(texData, pltData = null, level = 0) {
  const t = parseTex(texData), L = t.levels[Math.min(level, t.levels.length - 1)];
  const pl = [8, 9, 10].includes(t.fmt) && pltData ? parsePlt(pltData) : null;
  return { rgba: decodeLevel(texData, t.fmt, L.w, L.h, L.off, pl && pl.entries, pl ? pl.fmt : 0), w: L.w, h: L.h, tex: t, plt: pl };
}

/** palette entries -> RGBA (n x 4) */
function paletteRGBA(entries, palFmt) {
  const out = new Uint8Array(entries.length * 4), tmp = new Uint8Array(4);
  entries.forEach((e, i) => {
    if (palFmt === 0) out.set([e & 255, e & 255, e & 255, e >> 8], i * 4);
    else if (palFmt === 1) { c565(e, tmp, 0); out.set(tmp, i * 4); }
    else { c5a3(e, tmp, 0); out.set(tmp, i * 4); }
  });
  return out;
}

/** RGBA -> one level of C4 / C8 / C14X2, every pixel the nearest colour of the EXISTING palette (the PLT is kept) */
export function encodeIndexedLevel(rgba, w, h, fmt, entries, palFmt) {
  const pal = paletteRGBA(entries, palFmt), n = Math.min(entries.length, fmt === 8 ? 16 : fmt === 9 ? 256 : 16384);
  const [bw, bh, bpp] = BLOCK[fmt], out = new Uint8Array(levelSize(fmt, w, h));
  const cache = new Map();
  const nearest = (r, g, b, a) => {
    const k = (r << 24 | g << 16 | b << 8 | a) >>> 0;
    let best = cache.get(k);
    if (best !== undefined) return best;
    let be = 1e18; best = 0;
    for (let i = 0; i < n; i++) {
      const dr = r - pal[i * 4], dg = g - pal[i * 4 + 1], db = b - pal[i * 4 + 2], da = a - pal[i * 4 + 3];
      const e = 2 * dr * dr + 4 * dg * dg + db * db + 3 * da * da;
      if (e < be) { be = e; best = i; if (!e) break; }
    }
    if (cache.size < 65536) cache.set(k, best);
    return best;
  };
  let p = 0;
  for (let ty = 0; ty < Math.ceil(h / bh); ty++) for (let tx = 0; tx < Math.ceil(w / bw); tx++) {
    for (let y = 0; y < bh; y++) for (let x = 0; x < bw; x++) {
      const sx = Math.min(w - 1, tx * bw + x), sy = Math.min(h - 1, ty * bh + y), o = (sy * w + sx) * 4, i = y * bw + x;
      const v = nearest(rgba[o], rgba[o + 1], rgba[o + 2], rgba[o + 3]);
      if (fmt === 8) out[p + (i >> 1)] |= i & 1 ? v : v << 4;
      else if (fmt === 9) out[p + i] = v;
      else put16(out, p + 2 * i, v);
    }
    p += bw * bh * bpp / 8;
  }
  return out;
}

/**
 * Re-encode a TEX member keeping its format; a palette texture keeps its palette (PLT unchanged, pixels
 * re-quantised to it). Same size: the original's padding; other sizes as retexture().
 */
export function retextureKeep(orig, rgba, w, h, pltData = null, onLevel) {
  const t = parseTex(orig);
  if (![8, 9, 10].includes(t.fmt)) return retexture(orig, rgba, w, h, onLevel);
  if (!pltData) throw new Error('palette texture without its PLT');
  const pl = parsePlt(pltData);
  const maxMips = 1 + Math.floor(Math.log2(Math.min(w, h)));
  const mips = Math.max(1, Math.min(t.mips, maxMips));
  const parts = [];
  let img = rgba, cw = w, ch = h;
  for (let i = 0; i < mips; i++) {
    if (i) { img = downsample(img, cw, ch); cw = Math.max(1, cw >> 1); ch = Math.max(1, ch >> 1); }
    parts.push(encodeIndexedLevel(img, cw, ch, t.fmt, pl.entries, pl.fmt));
    if (onLevel) onLevel(i, mips);
  }
  const data = new Uint8Array(parts.reduce((a, q) => a + q.length, 0));
  let o = 0;
  for (const q of parts) { data.set(q, o); o += q.length; }
  const same = w === t.width && h === t.height && mips === t.mips;
  return buildTex({ name: t.name, fmt: t.fmt, width: w, height: h, mips, data, flags: t.flags, minLod: t.minLod, size: same ? orig.length : 0 });
}

// ------------------------------------------------------------------------------------------------ palette edits
/** one RGBA colour -> a palette entry of the PLT format (0 IA8, 1 RGB565, 2 RGB5A3) */
export function paletteEntry(r, g, b, a, palFmt) {
  const q = (v, bits) => Math.round(v * ((1 << bits) - 1) / 255);      // exact for the decoder's expanded values
  if (palFmt === 0) return ((a & 255) << 8) | Math.round(0.299 * r + 0.587 * g + 0.114 * b);
  if (palFmt === 1) return (q(r, 5) << 11) | (q(g, 6) << 5) | q(b, 5);
  // RGB5A3: the opaque 5:5:5 form or the 3:4:4:4 form, whichever decodes closer (an original entry comes back as is)
  const cands = [(q(a, 3) << 12) | (q(r, 4) << 8) | (q(g, 4) << 4) | q(b, 4)];
  if (a >= 224) cands.unshift(0x8000 | (q(r, 5) << 10) | (q(g, 5) << 5) | q(b, 5));
  let best = cands[0], be = Infinity;
  const t = new Uint8Array(4);
  for (const c of cands) { c5a3(c, t, 0); const e = (t[0] - r) ** 2 + (t[1] - g) ** 2 + (t[2] - b) ** 2 + (t[3] - a) ** 2; if (e < be) { be = e; best = c; } }
  return best;
}
/** a PLT member with other entries (same count and format: the rest of the member untouched) */
export function withPaletteEntries(pltData, entries) {
  const pl = parsePlt(pltData), out = pltData.slice();
  for (let i = 0; i < pl.count; i++) put16(out, pl.dataOff + 2 * i, entries[Math.min(i, entries.length - 1)] & 0xFFFF);
  return out;
}
/** the palette as an n x 1 RGBA picture, and back: an exact recolour edits these colours, not the pixels */
export function paletteImage(pltData) { const pl = parsePlt(pltData); return { rgba: paletteRGBA(pl.entries, pl.fmt), count: pl.count, fmt: pl.fmt }; }
export function recolourPalette(pltData, recolourFn) {
  const { rgba, count, fmt } = paletteImage(pltData), out = recolourFn(rgba, count, 1), entries = new Uint16Array(count), old = parsePlt(pltData).entries;
  for (let i = 0; i < count; i++) {
    const same = out[i * 4] === rgba[i * 4] && out[i * 4 + 1] === rgba[i * 4 + 1] && out[i * 4 + 2] === rgba[i * 4 + 2] && out[i * 4 + 3] === rgba[i * 4 + 3];
    entries[i] = same ? old[i] : paletteEntry(out[i * 4], out[i * 4 + 1], out[i * 4 + 2], out[i * 4 + 3], fmt);   // untouched colours keep their entry
  }
  return withPaletteEntries(pltData, entries);
}

/** median cut: at most n colours for an RGBA picture -> Uint8Array(n * 4) */
export function medianCut(rgba, n) {
  const px = [];
  const step = Math.max(1, Math.floor(rgba.length / 4 / 65536));         // at most ~64k samples
  for (let i = 0; i < rgba.length; i += 4 * step) px.push([rgba[i], rgba[i + 1], rgba[i + 2], rgba[i + 3]]);
  let boxes = [px];
  while (boxes.length < n) {
    let bi = -1, bc = 0, br = -1;
    boxes.forEach((b, i) => {
      if (b.length < 2) return;
      for (let c = 0; c < 4; c++) { let lo = 255, hi = 0; for (const p of b) { if (p[c] < lo) lo = p[c]; if (p[c] > hi) hi = p[c]; } if (hi - lo > br) { br = hi - lo; bi = i; bc = c; } }
    });
    if (bi < 0 || br <= 0) break;
    const b = boxes[bi].sort((p, q) => p[bc] - q[bc]), mid = b.length >> 1;
    boxes.splice(bi, 1, b.slice(0, mid), b.slice(mid));
  }
  const out = new Uint8Array(n * 4);
  boxes.forEach((b, i) => { const s = [0, 0, 0, 0]; for (const p of b) for (let c = 0; c < 4; c++) s[c] += p[c]; for (let c = 0; c < 4; c++) out[i * 4 + c] = Math.round(s[c] / Math.max(1, b.length)); });
  for (let i = boxes.length; i < n; i++) out.set(out.subarray((boxes.length - 1) * 4, boxes.length * 4), i * 4);
  return out;
}

/**
 * A palette texture with a new picture, its format kept: a new palette of the same size (median cut of the picture)
 * and every level re-indexed to it. -> {tex, plt} (both members' new bytes)
 */
export function retexturePalette(orig, pltData, rgba, w, h, onLevel) {
  const t = parseTex(orig), pl = parsePlt(pltData);
  if (![8, 9, 10].includes(t.fmt)) throw new Error('not a palette texture');
  const n = Math.min(pl.count, t.fmt === 8 ? 16 : t.fmt === 9 ? 256 : 16384);
  const cols = medianCut(rgba, n), entries = new Uint16Array(pl.count);
  for (let i = 0; i < pl.count; i++) { const k = Math.min(i, n - 1) * 4; entries[i] = paletteEntry(cols[k], cols[k + 1], cols[k + 2], cols[k + 3], pl.fmt); }
  const plt = withPaletteEntries(pltData, entries);
  const tex = retextureKeep(orig, rgba, w, h, plt, onLevel);
  return { tex, plt };
}
