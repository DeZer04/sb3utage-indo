// Dolphin custom-texture names (VideoCommon TextureInfo), as tools/u_rehash_textures.py / utage modmap compute them:
//   tex1_<w>x<h>[_m]_<xxh64 of level 0, whole blocks>[_<xxh64 of the palette entries used, min..max index>]_<fmt>.png
// _m: Dolphin counts the levels from the sampler state at draw time (a mip min filter and max LOD > 0), not from the
// TEX0 header: a texture drawn by a model material whose layer filters with mips gets _m, the 2D layouts (menus,
// HUD: id	exture\...) never do although many of their TEX0 carry mips (checked against Dolphin's own dump of the
// Sin-Nohara pack: tools/modstudio/test_dolphin_pack.mjs). A palette texture's name may use '$' for "any palette".
// Custom mip levels: <name>_mip1.png .. _mipN.png, each exactly half the one before. XXH64 with BigInt.
import { parseTex, levelSize, parsePlt } from './tex.js';
import { parseRmd } from './rmd.js';
export { parsePlt };

const M = (1n << 64n) - 1n;
const P1 = 0x9E3779B185EBCA87n, P2 = 0xC2B2AE3D27D4EB4Fn, P3 = 0x165667B19E3779F9n, P4 = 0x85EBCA77C2B2AE63n, P5 = 0x27D4EB2F165667C5n;
const rotl = (x, r) => ((x << r) | (x >> (64n - r))) & M;
const round = (acc, v) => (rotl((acc + v * P2) & M, 31n) * P1) & M;
const merge = (acc, v) => (((acc ^ round(0n, v)) * P1) + P4) & M;

export function xxh64(data, seed = 0n) {
  const n = data.length, dv = new DataView(data.buffer, data.byteOffset, data.byteLength);
  const u64 = o => (BigInt(dv.getUint32(o + 4, true)) << 32n) | BigInt(dv.getUint32(o, true));
  let i = 0, h;
  if (n >= 32) {
    let v1 = (seed + P1 + P2) & M, v2 = (seed + P2) & M, v3 = seed, v4 = (seed - P1) & M;
    const end = n - (n % 32);
    for (; i < end; i += 32) {
      v1 = round(v1, u64(i)); v2 = round(v2, u64(i + 8)); v3 = round(v3, u64(i + 16)); v4 = round(v4, u64(i + 24));
    }
    h = (rotl(v1, 1n) + rotl(v2, 7n) + rotl(v3, 12n) + rotl(v4, 18n)) & M;
    h = merge(h, v1); h = merge(h, v2); h = merge(h, v3); h = merge(h, v4);
  } else h = (seed + P5) & M;
  h = (h + BigInt(n)) & M;
  for (; i + 8 <= n; i += 8) { h ^= round(0n, u64(i)); h = (rotl(h, 27n) * P1 + P4) & M; }
  if (i + 4 <= n) { h ^= (BigInt(dv.getUint32(i, true)) * P1) & M; h = (rotl(h, 23n) * P2 + P3) & M; i += 4; }
  for (; i < n; i++) { h ^= (BigInt(data[i]) * P5) & M; h = (rotl(h, 11n) * P1) & M; }
  h ^= h >> 33n; h = (h * P2) & M; h ^= h >> 29n; h = (h * P3) & M; h ^= h >> 32n;
  return h;
}
const hex16 = v => v.toString(16).padStart(16, '0');

/**
 * The Dolphin name (without .png) of a TEX member, with its PLT member (palette formats) or null.
 * mipmapped: is it sampled with mips (mipSampling()); undefined = the TEX0 header's mip count decides (older rule).
 */
export function dolphinName(texData, pltData = null, { mipmapped } = {}) {
  const t = parseTex(texData), L = t.levels[0];
  const data = texData.subarray(L.off, L.off + levelSize(t.fmt, t.width, t.height));
  const m = t.mips > 1 && (mipmapped === undefined ? true : !!mipmapped);
  let name = `tex1_${t.width}x${t.height}${m ? '_m' : ''}_${hex16(xxh64(data))}`;
  if ([8, 9, 10].includes(t.fmt) && pltData) {
    const pl = parsePlt(pltData);
    let lo = 1 << 16, hi = -1;
    if (t.fmt === 8) for (const b of data) { const a = b >> 4, c = b & 15; lo = Math.min(lo, a, c); hi = Math.max(hi, a, c); }
    else if (t.fmt === 9) for (const b of data) { if (b < lo) lo = b; if (b > hi) hi = b; }
    else for (let i = 0; i < data.length; i += 2) { const v = ((data[i] << 8) | data[i + 1]) & 0x3FFF; if (v < lo) lo = v; if (v > hi) hi = v; }
    const pal = pltData.subarray(pl.dataOff, pl.dataOff + 2 * Math.max(pl.count, hi + 1));
    name += `_${hex16(xxh64(pal.subarray(2 * lo, 2 * (hi + 1))))}`;
  }
  return `${name}_${t.fmt}`;
}

export const NAME_RE = /^tex1_(\d+)x(\d+)(_m)?_([0-9a-f]{16})(?:_([0-9a-f]{16}|\$))?_(\d+)(?:_mip\d+)?\.png$/;

const BS = String.fromCharCode(92);
const MIP_FILTERS = new Set([2, 3, 4, 5]);       // GX_NEAR_MIP_NEAR .. GX_LIN_MIP_LIN
const usage = new WeakMap();
/**
 * Is a texture sampled with mips in the game: true / false when a model material of its ARC names it (its layer's
 * min filter), false for the 2D layouts' textures (id\texture\..., ARCs under rom/jpn without models), and the TEX0
 * header's mip count otherwise (no user found: a shared texture used from another ARC).
 */
export function mipSampling(arc, member, arcPath = '') {
  let map = usage.get(arc);
  if (!map) {
    map = new Map();
    for (const m of arc.members) {
      if (m.type !== 0x58a15856) continue;
      let model;
      try { model = parseRmd(m.data); } catch { continue; }
      for (const mat of model.materials) for (const L of mat.layers) {
        const full = model.wrapper.texPaths.find(p => p.split(BS).pop() === L.tex) || L.tex;
        const k = full.split(BS).pop();
        map.set(k, (map.get(k) || false) || MIP_FILTERS.has(L.minFilter));
      }
    }
    usage.set(arc, map);
  }
  const k = member.split(BS).pop();
  if (map.has(k)) return map.get(k);
  if (/^id\\texture\\/i.test(member) || /\/rom\/jpn\//.test(arcPath)) return false;
  return undefined;
}

/** half-size levels of an HD picture for Dolphin's _mipN files: exact halves, alpha-weighted 2x2 box filter */
export function mipChain(rgba, w, h, levels) {
  const out = [];
  let img = rgba, cw = w, ch = h;
  for (let k = 1; k < levels && (cw > 1 || ch > 1); k++) {
    const nw = Math.max(1, cw >> 1), nh = Math.max(1, ch >> 1), o = new Uint8Array(nw * nh * 4);
    for (let y = 0; y < nh; y++) for (let x = 0; x < nw; x++) {
      let r = 0, g = 0, b = 0, a = 0, n = 0;
      for (let dy = 0; dy < 2; dy++) for (let dx = 0; dx < 2; dx++) {
        const sx = Math.min(cw - 1, 2 * x + dx), sy = Math.min(ch - 1, 2 * y + dy), p = (sy * cw + sx) * 4, al = img[p + 3];
        r += img[p] * al; g += img[p + 1] * al; b += img[p + 2] * al; a += al; n++;
      }
      const q = (y * nw + x) * 4;
      if (a) { o[q] = Math.round(r / a); o[q + 1] = Math.round(g / a); o[q + 2] = Math.round(b / a); }
      o[q + 3] = Math.round(a / n);
    }
    out.push({ rgba: o, w: nw, h: nh });
    img = o; cw = nw; ch = nh;
  }
  return out;
}
