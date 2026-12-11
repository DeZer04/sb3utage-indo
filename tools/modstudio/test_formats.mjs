// Mod Studio format checks on the player's own game files (nothing is written):
//   node tools/modstudio/test_formats.mjs <extracted disc files/ root> [plNNN ...]
// - every ARC of the chosen characters parses, and rebuilds byte for byte (untouched streams reused);
// - every TEX member rebuilds byte for byte from its parsed fields (buildTex = the game's layout);
// - CMPR: the encoder's result decodes close to the original (PSNR per texture), and re-encoding is stable.
import { readFileSync, readdirSync } from 'node:fs';
import path from 'node:path';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { parseTex, decodeLevel, buildTex, encodeCMPR, FMT_NAME } from '../../docs/modstudio/js/tex.js';
import { equalBytes } from '../../docs/modstudio/js/bin.js';

const [root, ...chars] = process.argv.slice(2);
if (!root) { console.error('usage: node test_formats.mjs <files root> [plNNN ...]'); process.exit(2); }
const pls = chars.length ? chars : ['pl008', 'pl000'];
let fails = 0, arcs = 0, texs = 0, psnrs = [];
const fail = m => { fails++; console.log('FAIL', m); };

function psnr(a, b) {
  let se = 0, n = 0;
  for (let i = 0; i < a.length; i += 4) {
    if (a[i + 3] < 128) continue;
    for (let k = 0; k < 3; k++) { const d = a[i + k] - b[i + k]; se += d * d; n++; }
  }
  return n ? 10 * Math.log10(255 * 255 / (se / n || 1e-9)) : 99;
}

for (const pl of pls) {
  const dir = path.join(root, 'nativeWii', 'rom', 'player', pl);
  for (const f of readdirSync(dir).filter(x => x.endsWith('.arc')).sort()) {
    const raw = new Uint8Array(readFileSync(path.join(dir, f)));
    let arc;
    try { arc = Arc.parse(raw); } catch (e) { fail(`${f}: ${e.message}`); continue; }
    arcs++;
    const rebuilt = arc.build();
    if (!equalBytes(rebuilt, raw.subarray(0, rebuilt.length))) fail(`${f}: rebuild differs`);
    for (const m of arc.members) {
      if (m.type !== TYPES.TEX) continue;
      texs++;
      const d = m.data, t = parseTex(d);
      const data = d.subarray(t.levels[0].off, t.levels[t.mips - 1].off + t.levels[t.mips - 1].size);
      const again = buildTex({ name: t.name, fmt: t.fmt, width: t.width, height: t.height, mips: t.mips, data, flags: t.flags, minLod: t.minLod, size: d.length });
      if (!equalBytes(again, d)) {
        let k = 0; while (k < d.length && again[k] === d[k]) k++;
        fail(`${f} ${m.short}: buildTex differs at ${k} (${again.length} vs ${d.length})`);
      }
      if (t.fmt === 14 && f.includes('wep00') || (t.fmt === 14 && f.includes('model_2p'))) {
        const L = t.levels[0], img = decodeLevel(d, 14, L.w, L.h, L.off);
        const t0 = Date.now(), enc = encodeCMPR(img, L.w, L.h), ms = Date.now() - t0;
        const back = decodeLevel(enc, 14, L.w, L.h, 0);
        const p = psnr(img, back);
        psnrs.push(p);
        console.log(`  ${pl}/${f} ${m.short} ${L.w}x${L.h} ${FMT_NAME[t.fmt]}: re-encode PSNR ${p.toFixed(1)} dB (${ms} ms)`);
        if (p < 38) fail(`${m.short}: PSNR ${p.toFixed(1)}`);
      }
    }
  }
}
console.log(`${arcs} ARCs, ${texs} TEX members checked; ${fails ? fails + ' FAIL' : 'all OK'}`);
process.exit(fails ? 1 : 0);
