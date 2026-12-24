// Old motions (written by Mod Studio up to 1.0.3-beta) in a package are found and repaired, by the CLI
// (tools/modstudio/lmt_repair.mjs) and by the studio's "Buka paket" step (lmtdoc.repairArcMotions), the same way:
//   node tools/modstudio/test_lmtrepair.mjs <extracted disc files/ root> <scratch dir> [plNNN]
// 1. A package like an old Mod Studio would write: one motion of the character's motion list with every type 4/5/7
//    track encoded the old way (c / top, codes from 0), built with sb3umod.buildPackage against the disc.
// 2. lmt_repair check finds it; fix writes a package with no old codes that the Python reference verifies.
// 3. The fixed package applied (sb3umod.applyPackages) = the old package applied + repairArcMotions (the studio's
//    import step); the repaired motion reads back within half a step of what the old encoder meant; every other
//    motion keeps its bytes; repairing again changes nothing.
// 4. An edit made now (retime, pose key) of the repaired motion has no code below 8.
import { readFileSync, writeFileSync, readdirSync, existsSync, mkdirSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { MapGame } from '../../docs/modstudio/js/game.js';
import { buildPackage, readPackage, applyPackages } from '../../docs/modstudio/js/sb3umod.js';
import {
  readLmt, writeLmt, decodeTrack, trackCodes, legacyCoded, repairLmt, repairArcMotions, sameMotion, retime, setKey, qeuler,
  QUANT, QBIAS, checkMotion,
} from '../../docs/modstudio/js/lmtdoc.js';

const [root, scratch, pl = 'pl008'] = process.argv.slice(2);
if (!root || !scratch) { console.error('usage: node test_lmtrepair.mjs <disc files root> <scratch dir> [plNNN]'); process.exit(2); }
const HERE = path.dirname(fileURLToPath(import.meta.url));
mkdirSync(scratch, { recursive: true });
const arcPath = `nativeWii/rom/player/${pl}/${pl}.arc`;
const game = new MapGame(async p => { const f = path.join(root, ...p.split('/')); return existsSync(f) ? new Uint8Array(readFileSync(f)) : null; }, [arcPath]);
const fails = [];
const check = (ok, what) => { console.log((ok ? 'ok   ' : 'FAIL ') + what); if (!ok) fails.push(what); };

// 1. the old encoder (lmtdoc up to 1.0.3-beta) on one motion
function oldEncode(type, keys) {
  const n = type === 7 ? 4 : 3, ext = new Uint8Array(32), ev = new DataView(ext.buffer), top = QUANT[type].top;
  for (let k = 0; k < 4; k++) {
    const lo = k < n ? Math.min(...keys.map(([, v]) => v[k])) : 0, hi = k < n ? Math.max(...keys.map(([, v]) => v[k])) : 0;
    ev.setFloat32(4 * k, hi - lo); ev.setFloat32(16 + 4 * k, lo);
  }
  const r = k => ev.getFloat32(4 * k), m = k => ev.getFloat32(16 + 4 * k);
  const q = (v, k) => (r(k) > 0 ? Math.max(0, Math.min(top, Math.round((v - m(k)) / r(k) * top))) : 0);
  const size = { 4: 8, 5: 4, 7: 4 }[type], buf = new Uint8Array(size * keys.length), bv = new DataView(buf.buffer);
  keys.forEach(([f, v], i) => {
    const p = i * size, d = i + 1 < keys.length ? keys[i + 1][0] - f : 0;
    if (type === 4) { for (let k = 0; k < 3; k++) bv.setUint16(p + 2 * k, q(v[k], k)); bv.setUint16(p + 6, d); }
    else if (type === 5) { for (let k = 0; k < 3; k++) buf[p + k] = q(v[k], k); buf[p + 3] = d; }
    else { const c = v.map((x, k) => q(x, k)); bv.setUint32(p, ((d << 28) | (c[0] << 21) | (c[1] << 14) | (c[2] << 7) | c[3]) >>> 0); }
  });
  return { buf, ext };
}
const orig = Arc.parse(await game.read(arcPath));
const mem = orig.members.find(m => m.type === TYPES.LMT && /\\pl\d+$/.test(m.name)) || orig.members.find(m => m.type === TYPES.LMT);
const doc = readLmt(mem.data), idx = doc.slots.findIndex(m => m && m.tracks.some(t => QUANT[t.type]) && m.frames > 8);
const meant = new Map();
doc.slots[idx].tracks = doc.slots[idx].tracks.map((t, k) => {
  if (!QUANT[t.type]) return t;
  const keys = decodeTrack(t), o = { ...t, ...oldEncode(t.type, keys), alias: null };
  meant.set(k, decodeTrack(o, { legacy: true }));
  return o;
});
const oldBytes = writeLmt(doc), edited = Arc.parse(await game.read(arcPath));
edited.get(mem.name, TYPES.LMT).setData(oldBytes);
const pkg = await buildPackage({ meta: { id: 'lmtfix-test', name: 'LMT fix test', version: '1.0', author: 'test', description: '' }, edits: new Map([[arcPath, edited]]), game, copies: false });
const oldPkg = path.join(scratch, 'lmtfix-test-old.sb3umod'), fixedPkg = path.join(scratch, 'lmtfix-test-fixed.sb3umod');
writeFileSync(oldPkg, pkg.bytes);
console.log(`old-style package: ${mem.name} motion #${idx}, ${meant.size} tracks written the old way (${pkg.bytes.length} B)`);

// 2. the CLI
const cli = (...a) => execFileSync(process.execPath, [path.join(HERE, 'lmt_repair.mjs'), ...a, '--disc', root]).toString();
const c1 = cli('check', oldPkg);
check(/1 file\/member berisi gerak Mod Studio lama/.test(c1) && c1.includes(`1 gerak, ${meant.size} track`), 'check finds the old motion: ' + c1.trim().split('\n').slice(-2).join(' | '));
cli('fix', oldPkg, fixedPkg, '--version', '1.1');
const c2 = cli('check', fixedPkg);
check(/tidak ada gerak Mod Studio lama/.test(c2), 'the fixed package has no old codes');
try {
  const v = execFileSync('python', ['-I', path.join(HERE, '..', 'sb3umod', 'sb3umod.py'), 'verify', '--orig', root, fixedPkg]).toString().trim();
  check(true, 'python sb3umod verify: ' + v.split('\n').pop());
} catch (e) { check(false, 'python sb3umod verify: ' + String(e.stdout || e.message).trim()); }

// 3. the studio's import step gives the same member, the values the old encoder meant
const fixedApplied = await applyPackages(game, [await readPackage(new Uint8Array(readFileSync(fixedPkg)))]);
const oldApplied = await applyPackages(game, [await readPackage(new Uint8Array(readFileSync(oldPkg)))]);
const viaCli = Arc.parse(fixedApplied.files.get(arcPath)).get(mem.name, TYPES.LMT).data;
const studioArc = Arc.parse(oldApplied.files.get(arcPath)), fixed = repairArcMotions(studioArc, TYPES.LMT);
const viaStudio = studioArc.get(mem.name, TYPES.LMT).data;
check(fixed.length === 1 && fixed[0].tracks === meant.size && fixed[0].motions === 1, `import step repaired ${fixed.map(f => `${f.member.short}: ${f.motions} motion, ${f.tracks} tracks`).join(', ')}`);
check(viaCli.length === viaStudio.length && viaCli.every((v, k) => v === viaStudio[k]), 'CLI fix and the import step give the same bytes');
check(Arc.parse(fixedApplied.files.get(arcPath)).members.filter(m => m.name !== mem.name).every(m => { const o = orig.get(m.name, m.type); return o && o.data.every((v, k) => v === m.data[k]); }), 'the other members of the ARC are the game\'s');
const rd = readLmt(viaStudio), od = readLmt(mem.data);
check(rd.slots.every((m, i) => i === idx || sameMotion(m, od.slots[i])), 'every other motion keeps its bytes');
let worst = 0, below = 0;
rd.slots[idx].tracks.forEach((t, k) => {
  if (!meant.has(k)) return;
  if (trackCodes(t).some(c => c.some(x => x < QBIAS || x > QUANT[t.type].span + QBIAS))) below++;
  const ev = new DataView(t.ext.buffer, t.ext.byteOffset, 32), got = decodeTrack(t), want = meant.get(k);
  got.forEach(([, v], j) => v.forEach((x, c) => { const st = ev.getFloat32(4 * c) / QUANT[t.type].span; if (st > 0) worst = Math.max(worst, (Math.abs(x - want[j][1][c]) - 1e-6 * Math.abs(x)) / st); }));
});
check(below === 0 && worst <= 0.5001, `repaired tracks: codes outside 8..span+8 ${below}, worst ${worst.toFixed(4)} steps from what the old encoder meant`);
check(repairLmt(viaStudio).bytes === null, 'repairing again changes nothing');

// 4. edits now
const m = rd.slots[idx];
for (const [what, e] of [['retime 1.3', retime(m, 1.3)], ['pose key', setKey(m, 1, 0, 3, qeuler(15, 0, 0), { rest: [0, 0, 0, 1] })]]) {
  const bad = e.tracks.filter(legacyCoded).length, errs = checkMotion(e).filter(p => p.level === 'err');
  check(!bad && !errs.length, `${what}: tracks with a code below 8 ${bad}, checkMotion errors ${errs.length}`);
}
console.log(fails.length ? `FAILED (${fails.length})` : 'OK');
process.exit(fails.length ? 1 : 0);
