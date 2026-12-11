// MT Framework 2D layouts ("\0PSL", type 60dd1b16, version 0x21): the menus and the HUD.
//   0x00 "\0PSL", u32 version, u32 1, u16 pane count, u16 animation count
//   0x10 panes, 176 bytes each, in drawing order (a parent may come after its children):
//     +0x00 f32 x, y, z, w (position from the parent's origin, y down)   +0x10 f32 rotation x, y, z (degrees), w
//     +0x20 f32 scale x, y, z, w   +0x30 u32 visible   +0x38 s32 parent (-1 = none)   +0x50 u32 id
//     +0x54 u32 kind: 0 colour rectangle, 1 colour shape, 2 picture, 3 picture (vertex colours), 4 null (a group),
//           5 mask   +0x60 u32 draw flags
//     +0x74 s32 rectangle x0, y0, x1, y1 (pixels around the origin; x0 > x1 or y0 > y1 = mirrored)   +0x84 s32 texture window u0, v0, u1, v1 (texels)
//     +0x94 u8[4][4] corner colours RGBA (top left, top right, bottom left, bottom right)
//   then the animations (keyframes, not read here), then per pane two length-prefixed strings (u32 length with the
//   NUL, chars): its name and its texture (an ARC path, empty when none), first "SysRoot".
import { be16, be32, f32 } from './bin.js';

export const PANE_KINDS = ['persegi warna', 'bentuk warna', 'gambar', 'gambar (warna sudut)', 'grup', 'masker'];
export const LSP_TYPE = 0x60dd1b16;

export function isLsp(d) { return d.length > 0x20 && d[0] === 0 && d[1] === 0x50 && d[2] === 0x53 && d[3] === 0x4C; }

export function parseLsp(d) {
  if (!isLsp(d)) throw new Error('bukan layout LSP');
  const n = be16(d, 12), anims = be16(d, 14), panes = [];
  if (0x10 + 176 * n > d.length) throw new Error('LSP terpotong');
  const s32 = o => be32(d, o) | 0;
  for (let i = 0; i < n; i++) {
    const r = 0x10 + 176 * i;
    const col = k => [d[r + 0x94 + 4 * k], d[r + 0x95 + 4 * k], d[r + 0x96 + 4 * k], d[r + 0x97 + 4 * k]];
    panes.push({
      index: i, pos: [f32(d, r), f32(d, r + 4)], rot: f32(d, r + 0x18), scale: [f32(d, r + 0x20), f32(d, r + 0x24)],
      visible: be32(d, r + 0x30) !== 0, parent: s32(r + 0x38), id: be32(d, r + 0x50), kind: be32(d, r + 0x54), flags: be32(d, r + 0x60),
      rect: [s32(r + 0x74), s32(r + 0x78), s32(r + 0x7C), s32(r + 0x80)], uv: [s32(r + 0x84), s32(r + 0x88), s32(r + 0x8C), s32(r + 0x90)],
      colors: [col(0), col(1), col(2), col(3)], name: '', texture: '',
    });
  }
  // the strings: from "SysRoot", two per pane
  let p = -1;
  for (let o = 0x10 + 176 * n; o + 12 <= d.length; o++) {
    if (d[o] === 0 && d[o + 1] === 0 && d[o + 2] === 0 && d[o + 3] === 8 && d[o + 4] === 0x53 && d[o + 5] === 0x79 && d[o + 6] === 0x73 && d[o + 7] === 0x52) { p = o; break; }
  }
  if (p < 0) throw new Error('LSP: nama pane tidak ditemukan');
  const str = () => { const l = be32(d, p); let s = ''; for (let k = 0; k < l - 1; k++) s += String.fromCharCode(d[p + 4 + k]); p += 4 + l; return s; };
  for (const pane of panes) { pane.name = str(); pane.texture = str(); }
  for (const pane of panes) if (pane.parent >= n || pane.parent === pane.index) pane.parent = -1;
  return { version: be32(d, 4), panes, anims };
}

/** a pane's 2D matrix [a, b, c, d, e, f] (canvas setTransform order) from the root, with its parents' */
export function paneMatrix(panes, i, cache = new Map()) {
  if (cache.has(i)) return cache.get(i);
  const p = panes[i], r = (p.rot || 0) * Math.PI / 180, c = Math.cos(r), s = Math.sin(r);
  const local = [c * p.scale[0], s * p.scale[0], -s * p.scale[1], c * p.scale[1], p.pos[0], p.pos[1]];
  const m = p.parent >= 0 && p.parent !== i ? mul(paneMatrix(panes, p.parent, cache), local) : local;
  cache.set(i, m);
  return m;
}
export function mul(A, B) {
  return [A[0] * B[0] + A[2] * B[1], A[1] * B[0] + A[3] * B[1], A[0] * B[2] + A[2] * B[3], A[1] * B[2] + A[3] * B[3],
    A[0] * B[4] + A[2] * B[5] + A[4], A[1] * B[4] + A[3] * B[5] + A[5]];
}
/** is a pane shown: its own flag and every parent's */
export function paneShown(panes, i) {
  for (let k = i, guard = 0; k >= 0 && guard < 64; k = panes[k].parent, guard++) if (!panes[k].visible) return false;
  return true;
}
