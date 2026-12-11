// Round trips of the Mod Studio VCDIFF encoder (docs/modstudio/js/vcdiff.js):
//   node tools/modstudio/test_vcdiff.mjs [ORIG.arc MOD.arc ...pairs]
// Synthetic cases always; with ARC pairs also every changed member (original -> modified). Each payload is decoded
// by the web patcher's decoder (patcher-core.js), by tools/sb3umod/vcdiff.py and, when found, by xdelta3 -d.
import { readFileSync, writeFileSync, mkdtempSync, rmSync, existsSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import path from 'node:path';
import os from 'node:os';
import { fileURLToPath } from 'node:url';
import { vcdiffEncode, vcdiffDecode } from '../../docs/modstudio/js/vcdiff.js';
import { Arc } from '../../docs/modstudio/js/arc.js';

const XDELTA = process.env.SB3UMOD_XDELTA || 'F:/basara_work/tools/xdelta_dl/xdelta3-3.1.0-x86_64.exe';
const HERE = path.dirname(fileURLToPath(import.meta.url));
const PYREF = path.join(HERE, '..', 'sb3umod');
const tmp = mkdtempSync(path.join(os.tmpdir(), 'vcd-'));
let fails = 0, n = 0;

function rnd(len, seed) {
  let x = seed >>> 0 || 1;
  const b = new Uint8Array(len);
  for (let i = 0; i < len; i++) { x ^= x << 13; x ^= x >>> 17; x ^= x << 5; b[i] = x & 255; }
  return b;
}
const cat = (...a) => { const o = new Uint8Array(a.reduce((s, x) => s + x.length, 0)); let p = 0; for (const x of a) { o.set(x, p); p += x.length; } return o; };
const same = (a, b) => a.length === b.length && a.every((v, i) => v === b[i]);

function check(name, src, dst) {
  n++;
  const t0 = Date.now(), enc = vcdiffEncode(src, dst), ms = Date.now() - t0;
  const errs = [];
  try { if (!same(vcdiffDecode(src, enc, dst.length), dst)) errs.push('patcher-core differs'); } catch (e) { errs.push('patcher-core: ' + e.message); }
  const s = path.join(tmp, 's'), p = path.join(tmp, 'p'), o = path.join(tmp, 'o');
  writeFileSync(s, src); writeFileSync(p, enc);
  try {
    execFileSync('python', ['-I', '-c', `import sys; sys.path.insert(0, sys.argv[1]); import vcdiff
s = open(sys.argv[2], 'rb').read(); p = open(sys.argv[3], 'rb').read()
open(sys.argv[4], 'wb').write(vcdiff.decode(s, p, int(sys.argv[5])))`, PYREF, s, p, o, String(dst.length)]);
    if (!same(new Uint8Array(readFileSync(o)), dst)) errs.push('vcdiff.py differs');
  } catch (e) { errs.push('vcdiff.py: ' + String(e.stderr || e.message).trim().split('\n').pop()); }
  if (existsSync(XDELTA) && dst.length) {           // xdelta3 -d refuses to write an empty file
    try {
      rmSync(o, { force: true });
      execFileSync(XDELTA, ['-d', '-f', '-s', s, p, o]);
      if (!same(new Uint8Array(readFileSync(o)), dst)) errs.push('xdelta3 differs');
    } catch (e) { errs.push('xdelta3: ' + String(e.stderr || e.message).trim()); }
  }
  if (errs.length) fails++;
  console.log(`${errs.length ? 'FAIL' : 'ok  '} ${name}: ${src.length} -> ${dst.length} B, vcdiff ${enc.length} B, ${ms} ms${errs.length ? ' ' + errs.join('; ') : ''}`);
}

const base = rnd(200000, 7);
check('empty source', new Uint8Array(0), rnd(5000, 3));
check('identical', base, base);
check('empty target', base, new Uint8Array(0));
check('insert', base, cat(base.subarray(0, 50000), rnd(300, 9), base.subarray(50000)));
check('rotate', base, cat(base.subarray(120000), base.subarray(0, 120000)));
check('repeats', new Uint8Array(0), cat(...Array(2000).fill(Uint8Array.from([1, 2, 3]))));
check('zeros', base, new Uint8Array(300000));
check('random', rnd(30000, 11), rnd(40000, 12));
check('multi-window', rnd(100000, 5), cat(rnd(3 << 20, 6), rnd(100000, 5), rnd(1 << 20, 8)));

const pairs = process.argv.slice(2);
for (let i = 0; i + 1 < pairs.length; i += 2) {
  const a = Arc.parse(new Uint8Array(readFileSync(pairs[i]))), b = Arc.parse(new Uint8Array(readFileSync(pairs[i + 1])));
  for (const m of b.members) {
    const o = a.get(m.name, m.type);
    if (!o || same(o.data, m.data)) continue;
    check(path.basename(pairs[i + 1]) + ' ' + m.short, o.data, m.data);
  }
}
rmSync(tmp, { recursive: true, force: true });
console.log(`${n} cases, ${fails ? fails + ' FAIL' : 'all OK'}`);
process.exit(fails ? 1 : 0);
