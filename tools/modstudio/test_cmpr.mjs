// CMPR encoder quality on a picture (not game data): PSNR of docs/modstudio/js/tex.js encodeCMPR against the source,
// next to a reference encoding (e.g. F:\utage\tools\gxtex.py's simple min/max encoder) of the same picture:
//   python -c "...": write <img>.rgba (raw RGBA) and optionally <img>.ref.cmpr, then
//   node tools/modstudio/test_cmpr.mjs <img.rgba> <width> <height> [ref.cmpr]
import { readFileSync } from 'node:fs';
import { encodeCMPR, decodeLevel } from '../../docs/modstudio/js/tex.js';

const [rawPath, w, h, refPath] = process.argv.slice(2);
const W = +w, H = +h, src = new Uint8Array(readFileSync(rawPath));
function psnr(a, b) {
  let se = 0, n = 0;
  for (let i = 0; i < a.length; i += 4) {
    if (a[i + 3] < 128) continue;
    for (let k = 0; k < 3; k++) { const d = a[i + k] - b[i + k]; se += d * d; n++; }
  }
  return 10 * Math.log10(255 * 255 / (se / n));
}
let t0 = Date.now();
const mine = encodeCMPR(src, W, H);
const ms = Date.now() - t0;
console.log(`studio encoder: PSNR ${psnr(src, decodeLevel(mine, 14, W, H, 0)).toFixed(2)} dB, ${ms} ms for ${W}x${H}`);
if (refPath) console.log(`reference:      PSNR ${psnr(src, decodeLevel(new Uint8Array(readFileSync(refPath)), 14, W, H, 0)).toFixed(2)} dB`);
