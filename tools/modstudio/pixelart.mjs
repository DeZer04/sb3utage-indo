// Pictures drawn without a browser, for the character tool and its test: letters of 5x7 dots, filled shapes, a crest and a
// plain warrior. Everything here was drawn for this file; nothing comes from a game or a font.
import { blank } from '../../docs/modstudio/js/roster.js';

const G = {
  A: '01110 10001 10001 11111 10001 10001 10001', B: '11110 10001 10001 11110 10001 10001 11110', C: '01111 10000 10000 10000 10000 10000 01111',
  D: '11110 10001 10001 10001 10001 10001 11110', E: '11111 10000 10000 11110 10000 10000 11111', F: '11111 10000 10000 11110 10000 10000 10000',
  G: '01111 10000 10000 10111 10001 10001 01111', H: '10001 10001 10001 11111 10001 10001 10001', I: '01110 00100 00100 00100 00100 00100 01110',
  J: '00111 00010 00010 00010 00010 10010 01100', K: '10001 10010 10100 11000 10100 10010 10001', L: '10000 10000 10000 10000 10000 10000 11111',
  M: '10001 11011 10101 10101 10001 10001 10001', N: '10001 11001 10101 10101 10011 10001 10001', O: '01110 10001 10001 10001 10001 10001 01110',
  P: '11110 10001 10001 11110 10000 10000 10000', Q: '01110 10001 10001 10001 10101 10010 01101', R: '11110 10001 10001 11110 10100 10010 10001',
  S: '01111 10000 10000 01110 00001 00001 11110', T: '11111 00100 00100 00100 00100 00100 00100', U: '10001 10001 10001 10001 10001 10001 01110',
  V: '10001 10001 10001 10001 01010 01010 00100', W: '10001 10001 10001 10101 10101 11011 10001', X: '10001 01010 00100 00100 00100 01010 10001',
  Y: '10001 01010 00100 00100 00100 00100 00100', Z: '11111 00001 00010 00100 01000 10000 11111',
  0: '01110 10011 10011 10101 11001 11001 01110', 1: '00100 01100 00100 00100 00100 00100 01110', 2: '01110 10001 00001 00110 01000 10000 11111',
  3: '11110 00001 00001 01110 00001 00001 11110', 4: '00010 00110 01010 10010 11111 00010 00010', 5: '11111 10000 11110 00001 00001 10001 01110',
  6: '01110 10000 10000 11110 10001 10001 01110', 7: '11111 00001 00010 00100 00100 01000 01000', 8: '01110 10001 10001 01110 10001 10001 01110',
  9: '01110 10001 10001 01111 00001 00001 01110', '-': '00000 00000 00000 01110 00000 00000 00000', '?': '01110 10001 00001 00110 00100 00000 00100',
};
/** a name in the middle of a w x h picture, as large as fits, with a dark edge */
export function pixelText(s, w, h, { colour = [255, 255, 255], edge = [20, 18, 26], vertical = false } = {}) {
  const chars = [...s.toUpperCase().normalize('NFKD')].filter(c => c === ' ' || G[c] || /\S/.test(c)), n = Math.max(1, chars.length);
  const cols = vertical ? 5 : 6 * n - 1, rows = vertical ? 8 * n - 1 : 7;
  const k = Math.max(1, Math.min((w - 2) / cols, (h - 2) / rows)), img = blank(w, h), ox = (w - cols * k) / 2, oy = (h - rows * k) / 2;
  const on = (x, y) => {
    const X = Math.floor((x - ox) / k), Y = Math.floor((y - oy) / k);
    if (X < 0 || Y < 0 || X >= cols || Y >= rows) return false;
    const i = vertical ? Math.floor(Y / 8) : Math.floor(X / 6), c = chars[i];
    if (!c || c === ' ') return false;
    const row = (G[c] || G['?']).split(' ')[vertical ? Y % 8 : Y];
    return !!row && row[vertical ? X : X % 6] === '1';
  };
  for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
    let a = 0, e = false;
    for (let j = 0; j < 4; j++) for (let i = 0; i < 4; i++) if (on(x + (i + 0.5) / 4, y + (j + 0.5) / 4)) a++;
    if (a < 16) for (let j = -2; j <= 2 && !e; j++) for (let i = -2; i <= 2; i++) if (i * i + j * j <= 5 && on(x + 0.5 + i, y + 0.5 + j)) { e = true; break; }
    if (!a && !e) continue;
    const t = a / 16;
    img.rgba.set([0, 1, 2].map(c => Math.round(colour[c] * t + edge[c] * (1 - t))).concat(a === 16 || e ? 255 : Math.round(t * 255)), (y * w + x) * 4);
  }
  return img;
}
/** a filled shape (points in pixels), smooth edges */
export function shape(img, pts, [r, g, b], a = 1) {
  const ys = pts.map(p => p[1]), xs = pts.map(p => p[0]);
  for (let y = Math.max(0, Math.floor(Math.min(...ys))); y < Math.min(img.h, Math.ceil(Math.max(...ys))); y++) for (let x = Math.max(0, Math.floor(Math.min(...xs))); x < Math.min(img.w, Math.ceil(Math.max(...xs))); x++) {
    let n = 0;
    for (let j = 0; j < 3; j++) for (let i = 0; i < 3; i++) {
      const X = x + (i + 0.5) / 3, Y = y + (j + 0.5) / 3;
      let inside = false;
      for (let p = 0, q = pts.length - 1; p < pts.length; q = p++) {
        const [x1, y1] = pts[p], [x2, y2] = pts[q];
        if (y1 > Y !== y2 > Y && X < ((x2 - x1) * (Y - y1)) / (y2 - y1) + x1) inside = !inside;
      }
      if (inside) n++;
    }
    if (!n) continue;
    const o = (y * img.w + x) * 4, s = (n / 9) * a, d = img.rgba[o + 3] / 255, t = s + d * (1 - s);
    [r, g, b].forEach((v, c) => { img.rgba[o + c] = Math.round((v * s + img.rgba[o + c] * d * (1 - s)) / t); });
    img.rgba[o + 3] = Math.round(t * 255);
  }
  return img;
}
const ring = (cx, cy, rx, ry = rx, n = 40, turn = 0) => Array.from({ length: n }, (_, i) => [cx + rx * Math.cos(turn + (2 * Math.PI * i) / n), cy + ry * Math.sin(turn + (2 * Math.PI * i) / n)]);
/** a white crest on nothing, 256x256: a ring with six blades */
export function crest() {
  const img = blank(256, 256), W = [255, 255, 255];
  shape(img, ring(128, 128, 118), W);
  for (let i = 0; i < img.rgba.length; i += 4) { const x = (i / 4) % 256 - 127.5, y = Math.floor(i / 1024) - 127.5; if (Math.hypot(x, y) < 104) img.rgba[i + 3] = 0; }
  for (let k = 0; k < 6; k++) {
    const a = (k * Math.PI) / 3 - Math.PI / 2, at = (r, t) => [128 + r * Math.cos(a + t), 128 + r * Math.sin(a + t)];
    shape(img, [at(94, 0), at(52, 0.32), at(22, 0), at(52, -0.32)], W);
  }
  return shape(img, ring(128, 128, 14), W);
}
/** a masked warrior on nothing, 512x512 (the page shows x 36 to 476, y 36 to 426), in the colours a (cloth) and b (sash) */
export function warrior(a = [38, 120, 128], b = [214, 150, 52]) {
  const img = blank(512, 512), dark = c => c.map(v => Math.round(v * 0.55)), light = c => c.map(v => Math.min(255, Math.round(v * 1.3 + 18)));
  shape(img, [[92, 512], [120, 330], [176, 236], [336, 236], [392, 330], [420, 512]], dark(a));          // cloak
  shape(img, [[164, 512], [178, 252], [256, 226], [334, 252], [348, 512]], a);                            // coat
  shape(img, [[256, 232], [206, 250], [240, 420], [256, 512]], light(a)); shape(img, [[256, 232], [306, 250], [272, 420], [256, 512]], dark(a));
  shape(img, [[150, 262], [200, 236], [196, 300], [128, 330]], light(a)); shape(img, [[362, 262], [312, 236], [316, 300], [384, 330]], a);   // shoulders
  shape(img, [[166, 396], [346, 384], [350, 424], [164, 438]], b); shape(img, [[196, 428], [226, 426], [206, 512], [170, 512]], dark(b));    // sash
  shape(img, ring(256, 140, 62, 76), [226, 188, 158]);                                                     // head
  shape(img, [[190, 150], [184, 96], [214, 58], [256, 46], [300, 58], [328, 96], [322, 150], [304, 112], [256, 100], [208, 112]], [34, 30, 40]);   // hair
  shape(img, [[196, 156], [256, 166], [316, 156], [308, 206], [256, 226], [204, 206]], dark(a));           // mask
  shape(img, [[212, 138], [242, 144], [240, 150], [214, 146]], [30, 24, 28]); shape(img, [[300, 138], [270, 144], [272, 150], [298, 146]], [30, 24, 28]);   // eyes
  shape(img, [[196, 98], [316, 98], [318, 114], [194, 114]], b); shape(img, [[314, 100], [372, 84], [366, 104], [316, 112]], b);   // headband
  shape(img, [[404, 60], [416, 66], [318, 470], [306, 466]], [196, 204, 214]); shape(img, [[344, 300], [376, 310], [372, 322], [340, 312]], b);  // sword
  return img;
}
