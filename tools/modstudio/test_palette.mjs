// Palette texture edits (docs/modstudio/js/tex.js) and the HD mip chain (dolphin.js) on the player's own files:
//   node tools/modstudio/test_palette.mjs <JP files root>
// For palette textures (C4 / C8) of the menus: a palette round-trips exactly through paletteEntry; an exact
// recolour (recolourPalette) changes only the PLT and decodes to the recoloured picture (within the palette format's
// precision); a new picture (retexturePalette) keeps the format, the palette size and the member layout, and the
// original picture put back decodes close to itself. mipChain: exact halves down to the texture's mip count.
import { readFileSync, readdirSync } from 'node:fs';
import path from 'node:path';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { parseTex, texRGBA, parsePlt, paletteImage, paletteEntry, recolourPalette, retexturePalette, withPaletteEntries } from '../../docs/modstudio/js/tex.js';
import { recolour } from '../../docs/modstudio/js/paint.js';
import { mipChain } from '../../docs/modstudio/js/dolphin.js';

const [root] = process.argv.slice(2);
let fails = 0, n = 0;
const ok = (c, what) => { if (!c) { fails++; if (fails < 20) console.log('FAIL', what); } return c; };
const psnr = (a, b) => { let e = 0; for (let i = 0; i < a.length; i++) { if (i % 4 === 3 && a[i] === 0 && b[i] === 0) continue; const d = a[i] - b[i]; e += d * d; } const mse = e / a.length; return mse ? 10 * Math.log10(255 * 255 / mse) : 99; };
const dir = path.join(root, 'nativeWii', 'rom', 'jpn');
const arcs = [];
(function walk(d) { for (const e of readdirSync(d, { withFileTypes: true })) { const p = path.join(d, e.name); if (e.isDirectory()) walk(p); else if (e.name.endsWith('.arc')) arcs.push(p); } })(dir);
const params = { hue: 120, sat: 1.2, val: 0.9, colorize: false, colorHue: 120 };
for (const f of arcs.slice(0, 60)) {
  const a = Arc.parse(new Uint8Array(readFileSync(f)));
  for (const m of a.members) {
    if (m.type !== TYPES.TEX || n >= 24) continue;
    const t = parseTex(m.data);
    if (![8, 9].includes(t.fmt)) continue;
    const p = a.get(m.name, TYPES.PLT);
    if (!p) continue;
    n++;
    const tag = `${path.basename(f)} ${m.name.split('\\').pop()} (C${t.fmt === 8 ? 4 : 8}, ${t.width}x${t.height})`;
    // the palette round-trips through paletteEntry
    // an identity recolour gives the same PLT bytes; every entry re-encodes to the same colour
    ok(recolourPalette(p.data, im => im.slice()).every((v, i) => v === p.data[i]), `${tag}: identity recolour keeps the PLT`);
    const pi = paletteImage(p.data), pl = parsePlt(p.data);
    let same = true;
    for (let i = 0; i < pl.count && same; i++) { const e = paletteEntry(pi.rgba[i * 4], pi.rgba[i * 4 + 1], pi.rgba[i * 4 + 2], pi.rgba[i * 4 + 3], pl.fmt), q = paletteImage(withPaletteEntries(p.data, [...pl.entries].map((x, k) => (k === i ? e : x)))).rgba; same = [0, 1, 2, 3].every(c => Math.abs(q[i * 4 + c] - pi.rgba[i * 4 + c]) <= 1); }
    ok(same, `${tag}: palette entries re-encode to the same colours (format ${pl.fmt})`);
    // exact recolour: only the PLT, the picture recoloured
    const orig = texRGBA(m.data, p.data), plt2 = recolourPalette(p.data, im => recolour(im, null, params));
    ok(plt2.length === p.data.length, `${tag}: recoloured PLT keeps its size`);
    const got = texRGBA(m.data, plt2).rgba, want = recolour(orig.rgba, null, params);
    ok(psnr(got, want) > 26, `${tag}: recolour PSNR ${psnr(got, want).toFixed(1)} dB`);
    // a new picture: format, palette size and layout kept
    const r = retexturePalette(m.data, p.data, orig.rgba, orig.w, orig.h), t2 = parseTex(r.tex);
    ok(t2.fmt === t.fmt && t2.mips === t.mips && r.tex.length === m.data.length && r.plt.length === p.data.length, `${tag}: format / size kept`);
    const back = texRGBA(r.tex, r.plt).rgba;
    ok(psnr(back, orig.rgba) > 24, `${tag}: re-quantised PSNR ${psnr(back, orig.rgba).toFixed(1)} dB`);
  }
}
ok(n >= 8, `palette textures found: ${n}`);
// the HD mip chain
const img = new Uint8Array(256 * 128 * 4).map((_, i) => (i * 37) & 255);
const chain = mipChain(img, 256, 128, 6);
ok(chain.length === 5 && chain.every((L, k) => L.w === 256 >> (k + 1) && L.h === 128 >> (k + 1)), 'mip chain: exact halves');
const clear = new Uint8Array(4 * 4 * 4); clear.set([255, 0, 0, 255], 0);   // one red opaque pixel, the rest transparent black
ok(mipChain(clear, 4, 4, 2)[0].rgba[0] === 255, 'mip chain: alpha-weighted (no dark fringe)');
console.log(`${n} palette textures checked`);
console.log(fails ? `${fails} FAILED` : 'all ok');
process.exit(fails ? 1 : 0);
