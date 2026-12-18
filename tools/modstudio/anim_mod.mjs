// Build a motion mod from a recipe with the studio's own modules (the same code the Gerakan panel runs), for
// reproducible test mods and the in-game proofs:
//   node tools/modstudio/anim_mod.mjs <extracted disc files/ root> <recipe.json> <out dir> [--python]
// recipe: {id, name, version, author, description?, edits: [{arc, lmt, slot, ops: [op ...]}]}
//   arc  "nativeWii/rom/player/pl008/pl008_id.arc", lmt "motion\\pl008\\pl008_id", slot = motion number
//   ops, applied in order:
//     {op: "speed", value: 1.5}                       {op: "length", frames: 90}
//     {op: "trim", a: 3, b: 40}                       {op: "loop", frame: 0 | null (plays once)}
//     {op: "rotate", joint: 6, deg: [x, y, z], frame: 10}                       one key (local XYZ degrees)
//     {op: "rotate", joint: 6, deg: [x, y, z], range: [a, b] | "all", fade: 4}  every key in the range
//     {op: "move", joint: 0, by: [x, y, z], range: "all"}                       position (cm), like rotate
//     {op: "copy", arc, lmt, slot, char?: "pl000", events?: "source" | "flags" | "target" | "none", fit?: true}
// Writes <id>.sb3umod, <id>-riivolution.zip and riiv/ (the zip unpacked: a Riivolution root for Dolphin or the PC
// build's [paths] overlay_roots). Checks on the way: every motion of every edited LMT reads back the same after the
// package is built, read and applied (export -> import), and copies of the LMT elsewhere on the disc get the same op.
import { readFileSync, writeFileSync, mkdirSync, existsSync, readdirSync, rmSync, openSync, readSync, closeSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { MapGame } from '../../docs/modstudio/js/game.js';
import { parseRmd } from '../../docs/modstudio/js/rmd.js';
import { Poser } from '../../docs/modstudio/js/lmt.js';
import {
  readLmt, writeLmt, sameMotion, retime, setLength, trim, setLoop, setKey, offsetTrack, qeuler, qmul, decodeTrack, sampleKeys,
  findTrack, retarget, skeletonFrom, checkMotion, loopSeam, USAGE, NO_LOOP,
} from '../../docs/modstudio/js/lmtdoc.js';
import { buildPackage, readPackage, applyPackages, riivolutionZip, riivolutionXml } from '../../docs/modstudio/js/sb3umod.js';
import { sha1Hex } from '../../docs/modstudio/js/bin.js';

const args = process.argv.slice(2), python = args.includes('--python');
const [root, recipeFile, out] = args.filter(a => !a.startsWith('--'));
const HERE = path.dirname(fileURLToPath(import.meta.url));
const R = JSON.parse(readFileSync(recipeFile, 'utf8'));
mkdirSync(out, { recursive: true });
const walk = (dir, pre, acc) => { for (const e of readdirSync(dir, { withFileTypes: true })) { if (e.isDirectory()) { if (!/^(sound|movie)$/.test(e.name)) walk(path.join(dir, e.name), pre + e.name + '/', acc); } else acc.push(pre + e.name); } return acc; };
// the ARC header + entry table only, for the copy search (heads of every player / enemy / demo ARC)
const head = async p => {
  const f = path.join(root, ...p.split('/'));
  if (!existsSync(f)) return null;
  const fd = openSync(f, 'r'), h = Buffer.alloc(8);
  try {
    readSync(fd, h, 0, 8, 0);
    const n = h.readUInt16BE(6), b = Buffer.alloc(8 + 80 * n);
    readSync(fd, b, 0, b.length, 0);
    return new Uint8Array(b);
  } finally { closeSync(fd); }
};
const game = new MapGame(async p => { const f = path.join(root, ...p.split('/')); return existsSync(f) ? new Uint8Array(readFileSync(f)) : null; }, walk(path.join(root, 'nativeWii', 'rom'), 'nativeWii/rom/', []), head);

const skels = new Map();
async function skeleton(pl) {
  if (skels.has(pl)) return skels.get(pl);
  const a = Arc.parse(await game.read(`nativeWii/rom/player/${pl}/${pl}_model.arc`));
  const model = parseRmd((a.members.find(m => m.type === TYPES.RMD && m.short === pl) || a.members.find(m => m.type === TYPES.RMD)).data);
  const P = new Poser(model), sk = skeletonFrom(model.wrapper.records, model.bones, P.restQ, P.restLocal);
  sk.poser = P;
  skels.set(pl, sk);
  return sk;
}
const plOf = p => /\/(pl\d{3})\//.exec(p)[1];

const edits = new Map(), log = [], expect = new Map();
for (const e of R.edits) {
  let arc = edits.get(e.arc);
  if (!arc) { arc = Arc.parse(await game.read(e.arc)); edits.set(e.arc, arc); }
  const mem = arc.get(e.lmt, TYPES.LMT);
  if (!mem) throw new Error(`${e.arc}: no LMT ${e.lmt}`);
  const doc = readLmt(mem.data), sk = await skeleton(plOf(e.arc));
  let m = doc.slots[e.slot];
  if (!m) throw new Error(`${e.lmt}: slot ${e.slot} is empty`);
  const what = [];
  for (const o of e.ops) {
    const range = o.range === 'all' ? { a: 0, b: m.frames - 1, fade: 0 } : o.range ? { a: o.range[0], b: o.range[1], fade: o.fade || 0 } : null;
    const rest = (j, usage) => { const P = sk.poser, ri = P.byJoint.get(j); if (ri === undefined) return null; return usage === USAGE.ROT ? Array.from(P.restQ[ri]) : Array.from(P.restLocal[ri].slice(12, 15)); };
    if (o.op === 'speed') m = retime(m, o.value);
    else if (o.op === 'length') m = setLength(m, o.frames);
    else if (o.op === 'trim') m = trim(m, o.a, o.b);
    else if (o.op === 'loop') m = setLoop(m, o.frame === null ? NO_LOOP : o.frame);
    else if (o.op === 'rotate') {
      const d = qeuler(...o.deg), r0 = rest(o.joint, USAGE.ROT);
      if (range) m = offsetTrack(m, o.joint, USAGE.ROT, d, { ...range, rest: r0 });
      else { const t = findTrack(m, o.joint, USAGE.ROT), keys = t ? decodeTrack(t) : [[0, r0]]; m = setKey(m, o.joint, USAGE.ROT, o.frame, qmul(sampleKeys(keys, o.frame, true), d), { rest: r0 }); }
    } else if (o.op === 'move') {
      const r0 = rest(o.joint, USAGE.POS);
      if (range) m = offsetTrack(m, o.joint, USAGE.POS, o.by, { ...range, rest: r0 });
      else { const t = findTrack(m, o.joint, USAGE.POS), keys = t ? decodeTrack(t) : [[0, r0]]; m = setKey(m, o.joint, USAGE.POS, o.frame, sampleKeys(keys, o.frame, false).map((c, k) => c + o.by[k]), { rest: r0 }); }
    } else if (o.op === 'copy') {
      const sa = edits.get(o.arc) || Arc.parse(await game.read(o.arc)), src = readLmt(sa.get(o.lmt, TYPES.LMT).data).slots[o.slot];
      const from = await skeleton(o.char || plOf(o.arc));
      const r = retarget(src, from, sk, { events: o.events || (plOf(o.arc) === plOf(e.arc) ? 'source' : 'flags'), target: m });
      what.push(`copy kept ${r.report.kept}, dropped ${r.report.dropped.length}${r.report.dropped.length ? ' (' + r.report.dropped.map(x => x.name).join(' ') + ')' : ''}, adjusted ${r.report.adjusted.length}, scale ${r.report.scale.toFixed(3)}${r.report.notes.length ? ' | ' + r.report.notes.join(' | ') : ''}`);
      m = o.fit ? setLength(r.motion, m.frames) : r.motion;
    } else throw new Error('unknown op ' + o.op);
  }
  const probs = checkMotion(m, sk);
  if (probs.some(p => p.level === 'err')) throw new Error(`${e.lmt} #${e.slot}: ${probs.map(p => p.text).join('; ')}`);
  const before = doc.slots[e.slot];
  doc.slots[e.slot] = m;
  const bytes = writeLmt(doc);
  mem.setData(bytes);
  const seam = loopSeam(m);
  log.push(`${e.arc.split('/').pop()} ${e.lmt.split('\\').pop()} #${e.slot}: ${before.frames} -> ${m.frames} frames, loop ${m.loop === NO_LOOP ? 'once' : m.loop}, ${m.tracks.length} tracks${seam ? `, loop seam ${seam.rot.toFixed(1)} deg` : ''}, ${mem.size} B${what.length ? ' | ' + what.join(' | ') : ''}${probs.length ? ' | ' + probs.map(p => p.text).join('; ') : ''}`);
  expect.set(e.arc + '|' + e.lmt, bytes);
}
console.log(log.join('\n'));

const meta = { id: R.id, name: R.name, version: R.version || '1.0', author: R.author || 'studio', description: R.description || '' };
const pkg = await buildPackage({ meta, edits, game, log: () => {} });
const pkgFile = path.join(out, R.id + '.sb3umod');
writeFileSync(pkgFile, pkg.bytes);
console.log(`${pkgFile}: ${pkg.bytes.length} B, ${pkg.manifest.files.length} files${pkg.copies.length ? ', copies: ' + pkg.copies.join(', ') : ''}`);
// export -> import: the package applied on the disc gives every edited LMT member back byte for byte (and its copies)
const res = await applyPackages(game, [await readPackage(pkg.bytes)]);
if (res.refused.length) throw new Error('package refused: ' + res.refused.map(r => r.join(': ')).join('; '));
let checked = 0;
for (const [key, bytes] of expect) {
  const [p, lmt] = key.split('|'), d = res.files.get(p), got = d && Arc.parse(d).get(lmt, TYPES.LMT);
  if (!got || await sha1Hex(got.data) !== await sha1Hex(bytes)) throw new Error(`after apply: ${p} ${lmt} differs`);
  const a = readLmt(bytes), b = readLmt(got.data);
  if (a.slots.some((x, i) => !sameMotion(x, b.slots[i]))) throw new Error('motions differ after apply');
  checked++;
  for (const c of pkg.copies.filter(c => c.endsWith(' ' + lmt))) {
    const cp = c.split(' ')[0], cd = res.files.get(cp), cm = cd && Arc.parse(cd).get(lmt, TYPES.LMT);
    if (!cm || await sha1Hex(cm.data) !== await sha1Hex(bytes)) throw new Error(`copy ${cp} ${lmt} differs`);
    checked++;
  }
}
console.log(`export -> import: ${checked} LMT members identical after apply (${res.files.size} files)`);
writeFileSync(path.join(out, R.id + '-riivolution.zip'), riivolutionZip(res.files, res.create));
const RV = path.join(out, 'riiv');
rmSync(RV, { recursive: true, force: true });
mkdirSync(path.join(RV, 'riivolution'), { recursive: true });
writeFileSync(path.join(RV, 'riivolution', 'zz_sb3umods.xml'), riivolutionXml(res.create));
for (const [p, d] of res.files) { const f = path.join(RV, 'sb3umods', ...p.slice('nativeWii/'.length).split('/')); mkdirSync(path.dirname(f), { recursive: true }); writeFileSync(f, d); }
console.log(`riivolution: ${res.files.size} files -> ${RV}`);
if (python) {
  const py = path.join(HERE, '..', 'sb3umod', 'sb3umod.py');
  console.log(execFileSync('python', ['-I', py, 'verify', '--orig', root, pkgFile]).toString().trim());
}
