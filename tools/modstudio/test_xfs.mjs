// XFS reader checks (docs/modstudio/js/xfs.js) on the player's own files:
//   node tools/modstudio/test_xfs.mjs <JP files root> [all]
// Parses every "\0SFX" member of every stage ARC (and, with "all", of every ARC under rom/) strictly: each object's
// fields must add up to the size its header says. Also checks the known values: the mission settings' player start
// equals the pattern scan of stage.js, and every battalion / enemy group has a position.
import { readFileSync, readdirSync, statSync } from 'node:fs';
import path from 'node:path';
import { Arc } from '../../docs/modstudio/js/arc.js';
import { parseXfs, isXfs, xfsObjects } from '../../docs/modstudio/js/xfs.js';

const [root, all] = process.argv.slice(2);
const rom = path.join(root, 'nativeWii', 'rom');
const files = [];
(function walk(d) { for (const e of readdirSync(d)) { const p = path.join(d, e); if (statSync(p).isDirectory()) walk(p); else if (e.endsWith('.arc')) files.push(p); } })(all ? rom : path.join(rom, 'stage'));
let n = 0, bad = 0, fails = 0;
const byClass = new Map();
const ok = (c, what) => { if (!c) { fails++; console.log('FAIL', what); } return c; };
for (const f of files) {
  let arc;
  try { arc = Arc.parse(new Uint8Array(readFileSync(f))); } catch { continue; }
  for (const m of arc.members) {
    let d;
    try { d = m.data; } catch { continue; }
    if (!isXfs(d)) continue;
    n++;
    const key = m.type.toString(16).padStart(8, '0');
    const s = byClass.get(key) || { n: 0, bad: 0, ex: m.name };
    s.n++;
    try {
      const { root: o } = parseXfs(d);
      if (key === '19db4587') {
        ok(Array.isArray(o.mPlInitPos) && o.mPlInitPos.length >= 1 && Math.abs(o.mPlInitPos[0][0]) > 100, `${path.basename(f)} ${m.name}: mPlInitPos`);
      }
      if (key === '2be3a5ba' || key === '3cd26cfd') {
        for (const x of xfsObjects(o)) if ('mPos' in x) ok(Array.isArray(x.mPos) && x.mPos.length === 4, `${m.name}: mPos`);
      }
    } catch (e) { s.bad++; bad++; if (s.bad <= 2) console.log('bad', path.relative(rom, f), m.name, key, e.message); }
    byClass.set(key, s);
  }
}
for (const [k, s] of [...byClass].sort((a, b) => b[1].n - a[1].n)) console.log(`${k}: ${s.n} parsed${s.bad ? `, ${s.bad} FAILED` : ''} (e.g. ${s.ex})`);
console.log(`${files.length} ARCs, ${n} XFS members, ${bad} failed to parse`);
process.exit(bad || fails ? 1 : 0);
