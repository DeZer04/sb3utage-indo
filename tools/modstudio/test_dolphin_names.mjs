// Checks the studio's Dolphin texture names (docs/modstudio/js/dolphin.js) against a released texture pack:
//   node tools/modstudio/test_dolphin_names.mjs <JP files root> <patch with Textures/ (SB3UPAT1 format 2)>
// Every PNG of the pack (Textures/tex1_...png) was named after a texture of the patched game. The game files of the
// same patch are rebuilt one at a time from the JP disc (nothing kept, nothing written), every TEX member whose
// size and format a pack PNG names is hashed, and every pack name must be among them.
import { openAsBlob, readFileSync, readdirSync, existsSync } from 'node:fs';
import path from 'node:path';
import { unzlibSync } from '../../docs/modstudio/vendor/fflate-0.8.2/fflate.esm.js';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { parseTex } from '../../docs/modstudio/js/tex.js';
import { dolphinName, NAME_RE } from '../../docs/modstudio/js/dolphin.js';
import { vcdiffDecode } from '../../docs/patcher/patcher-core.js';

const [root, patchPath] = process.argv.slice(2);
const blob = await openAsBlob(patchPath);
let pos = 0, buf = new Uint8Array(0), at = 0;
async function need(n) {
  if (buf.length - at >= n) return;
  const keep = buf.subarray(at), chunk = new Uint8Array(await blob.slice(pos, pos + Math.max(n, 8 << 20)).arrayBuffer());
  pos += chunk.length;
  const m = new Uint8Array(keep.length + chunk.length); m.set(keep); m.set(chunk, keep.length); buf = m; at = 0;
}
const bytes = async n => { await need(n); const b = buf.slice(at, at + n); at += n; return b; };
const skip = async n => { const inBuf = buf.length - at; if (n <= inBuf) { at += n; return; } pos += n - inBuf; buf = new Uint8Array(0); at = 0; };
const u16 = async () => { const b = await bytes(2); return (b[0] << 8) | b[1]; };
const u32 = async () => { const b = await bytes(4); return ((b[0] << 24) >>> 0) + (b[1] << 16) + (b[2] << 8) + b[3]; };
const text = async n => new TextDecoder().decode(await bytes(n));

if (await text(8) !== 'SB3UPAT1') throw new Error('not SB3UPAT1');
const header = JSON.parse(await text(await u32()));
// pass 1: the pack's names and the archive entries (payload offsets) of the patch
const pack = new Set(), wanted = new Set(), entries = [];
for (let i = 0; i < header.files; i++) {
  const o = await text(await u16()), disc = await text(await u16());
  const kind = (await bytes(1))[0], srcSize = await u32(); await bytes(20);
  const dstSize = await u32(); await bytes(20);
  const n = await u32(), payloadAt = pos - (buf.length - at);
  await skip(n);
  if (o.startsWith('Textures/')) {
    const f = o.split('/').pop(), m = NAME_RE.exec(f);
    if (!m) continue;
    pack.add(f.replace(/_mip\d+\.png$/, '.png').replace(/\.png$/, ''));
    wanted.add(`${m[1]}x${m[2]}:${m[6]}`);
  } else if (o.endsWith('.arc')) entries.push({ o, disc, kind, dstSize, payloadAt, n });
}
console.log(`pack: ${pack.size} names, ${wanted.size} size/format pairs; patch: ${entries.length} archives`);
const found = new Set();
let hashed = 0, arcsDone = 0;
const t0 = Date.now();
function scan(arcBytes) {
  let a;
  try { a = Arc.parse(arcBytes); } catch { return; }
  for (const m of a.members) {
    if (m.type !== TYPES.TEX) continue;
    let t;
    try { t = parseTex(m.data); } catch { continue; }
    if (!wanted.has(`${t.width}x${t.height}:${t.fmt}`)) continue;
    const plt = a.get(m.name, 0x619cf7e7);
    const nm = dolphinName(m.data, plt ? plt.data : null);
    hashed++;
    found.add(nm);
    if (nm.includes('_$_') === false && [8, 9, 10].includes(t.fmt)) found.add(nm.replace(/_([0-9a-f]{16})_(\d+)$/, '_$_$2'));
  }
  arcsDone++;
}
const patched = new Set();
for (const e of entries) {
  const payload = unzlibSync(new Uint8Array(await blob.slice(e.payloadAt, e.payloadAt + e.n).arrayBuffer()));
  const rel = e.o.slice('S3HJ08/'.length);
  patched.add(rel);
  let d = payload;
  if (e.kind === 0) d = vcdiffDecode(new Uint8Array(readFileSync(path.join(root, ...e.disc.slice('files/'.length).split('/')))), payload, e.dstSize);
  scan(d);
}
const walk = (dir, pre, acc) => { for (const x of readdirSync(dir, { withFileTypes: true })) { if (x.isDirectory()) { if (!/^(sound|movie)$/.test(x.name)) walk(path.join(dir, x.name), pre + x.name + '/', acc); } else if (x.name.endsWith('.arc')) acc.push(pre + x.name); } return acc; };
for (const rel of walk(path.join(root, 'nativeWii'), 'nativeWii/', [])) if (!patched.has(rel)) scan(new Uint8Array(readFileSync(path.join(root, ...rel.split('/')))));
const missing = [...pack].filter(n => !found.has(n));
console.log(`${arcsDone} archives scanned, ${hashed} textures hashed (${((Date.now() - t0) / 1000).toFixed(0)} s)`);
console.log(`pack names matched: ${pack.size - missing.length} / ${pack.size}`);
for (const n of missing.slice(0, 20)) console.log('  missing', n);
process.exit(missing.length ? 1 : 0);
