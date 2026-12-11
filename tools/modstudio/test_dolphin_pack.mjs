// Dolphin texture names checked against Dolphin itself: the original Sin-Nohara pack is Dolphin's own runtime dump
// of the game (its file names are what Dolphin computed while playing). Every name of the pack must be rebuilt
// exactly from the JP disc's TEX / PLT members with docs/modstudio/js/dolphin.js, including the _m rule
// (mipSampling: the 2D layouts' textures carry mips in TEX0 but are drawn without, so no _m).
//   node tools/modstudio/test_dolphin_pack.mjs <JP files root> <pack dir, e.g. "F:/utage/Mod TL Indo ... V.1.0/S3HJ08">
// Read-only. Reports how many names the older rule (TEX0 mips > 1 -> _m) would have got right.
import { readFileSync, readdirSync } from 'node:fs';
import path from 'node:path';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { parseTex } from '../../docs/modstudio/js/tex.js';
import { dolphinName, mipSampling, NAME_RE } from '../../docs/modstudio/js/dolphin.js';

const [root, packDir] = process.argv.slice(2);
const pack = new Set(), wanted = new Set();
(function walk(d) { for (const x of readdirSync(d, { withFileTypes: true })) { const p = path.join(d, x.name); if (x.isDirectory()) walk(p); else { const m = NAME_RE.exec(x.name); if (m && !/_mip\d+\.png$/.test(x.name)) { pack.add(x.name.slice(0, -4)); wanted.add(`${m[1]}x${m[2]}:${m[6]}`); } } } })(packDir);
const files = [];
(function walk(d) { for (const x of readdirSync(d, { withFileTypes: true })) { const p = path.join(d, x.name); if (x.isDirectory()) { if (!/^(sound|movie)$/.test(x.name)) walk(p); } else if (x.name.endsWith('.arc')) files.push(p); } })(path.join(root, 'nativeWii'));
const now = new Set(), old = new Set();
let withMips = 0;
for (const f of files) {
  let a;
  try { a = Arc.parse(new Uint8Array(readFileSync(f))); } catch { continue; }
  const rel = path.relative(root, f).replace(/\\/g, '/');
  for (const m of a.members) {
    if (m.type !== TYPES.TEX) continue;
    let t;
    try { t = parseTex(m.data); } catch { continue; }
    if (!wanted.has(`${t.width}x${t.height}:${t.fmt}`)) continue;
    const p = a.get(m.name, TYPES.PLT), pd = p ? p.data : null;
    const nm = dolphinName(m.data, pd, { mipmapped: mipSampling(a, m.name, rel) });
    now.add(nm); old.add(dolphinName(m.data, pd));
    if (pack.has(nm) && t.mips > 1) withMips++;
  }
}
const hit = [...pack].filter(n => now.has(n)), oldHit = [...pack].filter(n => old.has(n));
const miss = [...pack].filter(n => !now.has(n));
console.log(`${files.length} ARCs; pack ${pack.size} names; rebuilt exactly: ${hit.length} (older TEX0-mips rule: ${oldHit.length}); ${withMips} of the hits have mips in TEX0 and no _m`);
for (const n of miss) console.log('  not rebuilt:', n);
// one runtime-only texture is allowed (an 8x8 the game makes while running, not a disc file)
const ok = miss.length <= 1;
console.log(ok ? 'all ok' : 'FAILED');
process.exit(ok ? 0 : 1);
