// Repair motions written by Mod Studio up to 1.0.3-beta (lmtdoc.js QUANT): their type 4/5/7 key codes start at 0,
// the game reads codes from 8 (type 7 below 8 = the joint spins, the body flips; 4/5 are slightly off). Each such
// track is read the way the old Mod Studio meant it and written again as the game reads it; everything else keeps
// its bytes. The game's own tracks never have a code below 8, so a repaired file is not repaired twice.
//   node tools/modstudio/lmt_repair.mjs check <file or folder> ... [--disc <extracted disc files/ root>]
//   node tools/modstudio/lmt_repair.mjs fix <in> <out> [--disc <files root>] [--version <new package version>]
// <in>: a .sb3umod package, an .arc, an .lmt, or a folder (every .arc / .lmt below it; the other files copied).
// A package's "patch" members are diffs against the original disc: give --disc (the folder holding nativeWii/) to
// check or fix those. A fixed package keeps its manifest except the repaired members' payloads (and --version).
import { readFileSync, writeFileSync, readdirSync, statSync, mkdirSync, existsSync, copyFileSync } from 'node:fs';
import { createHash } from 'node:crypto';
import path from 'node:path';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { readLmt, legacyCoded, repairLmt, repairArcMotions } from '../../docs/modstudio/js/lmtdoc.js';
import { vcdiffEncode, vcdiffDecode } from '../../docs/modstudio/js/vcdiff.js';
import { zipSync, unzipSync, strToU8, strFromU8 } from '../../docs/modstudio/vendor/fflate-0.8.2/fflate.esm.js';

const argv = process.argv.slice(2);
const opt = k => { const i = argv.indexOf(k); return i >= 0 ? argv[i + 1] : null; };
const pos = argv.filter((a, i) => !a.startsWith('--') && !['--disc', '--version'].includes(argv[i - 1]));
const [cmd, ...rest] = pos;
const disc = opt('--disc'), newVersion = opt('--version');
if (!['check', 'fix'].includes(cmd) || !rest.length || (cmd === 'fix' && rest.length !== 2)) {
  console.error('usage: node lmt_repair.mjs check <file|folder>... [--disc <files root>]\n       node lmt_repair.mjs fix <in> <out> [--disc <files root>] [--version <v>]');
  process.exit(2);
}
const sha1 = d => createHash('sha1').update(d).digest('hex');
const MTIME = new Date(Date.UTC(2026, 0, 1));
const LMT = TYPES.LMT;
let found = 0;        // members / files with old tracks
const say = s => console.log(s);

/** what repairLmt would do to an LMT, without writing: {tracks, motions} of old-coded tracks */
function scanLmt(d) {
  const doc = readLmt(d);
  let tracks = 0, motions = 0;
  for (const m of doc.slots) { if (!m) continue; const n = m.tracks.filter(legacyCoded).length; if (n) { tracks += n; motions++; } }
  return { tracks, motions };
}
function reportLmt(tag, r) { if (r.tracks) { found++; say(`  ${tag}: ${r.motions} gerak, ${r.tracks} track ditulis Mod Studio lama`); } }

/** an ARC's bytes -> {bytes (null if unchanged), fixed: [...]} */
function fixArc(d, tag) {
  const arc = Arc.parse(d), fixed = repairArcMotions(arc, LMT);
  for (const f of fixed) reportLmt(`${tag} ${f.member.name}`, f);
  return { bytes: fixed.length ? arc.build() : null, fixed };
}
function checkArc(d, tag) {
  const arc = Arc.parse(d);
  for (const m of arc.members) if (m.type === LMT) { try { reportLmt(`${tag} ${m.name}`, scanLmt(m.data)); } catch { /* not readable as LMT v56 */ } }
}

const discFile = p => {
  if (!disc) return null;
  const f = path.join(disc, ...p.split('/'));
  return existsSync(f) ? new Uint8Array(readFileSync(f)) : null;
};
const origArcs = new Map();
function origMember(p, name, type) {
  if (!origArcs.has(p)) { const d = discFile(p); origArcs.set(p, d ? Arc.parse(d) : null); }
  const a = origArcs.get(p), m = a && a.get(name, type);
  return m ? m.data : null;
}

/** a package: check (write = false) or repair its LMT members -> new package bytes or null */
function doPackage(bytes, write) {
  const zf = unzipSync(bytes);
  if (!zf['mod.json']) throw new Error('not a .sb3umod (no mod.json)');
  const man = JSON.parse(strFromU8(zf['mod.json']));
  say(`paket ${man.id} ${man.version} (${man.name})`);
  const newPayloads = new Map(), memo = new Map();
  let n = Object.keys(zf).filter(k => k.startsWith('payload/')).length, changed = 0, skipped = 0;
  const payloadName = ext => { let nm; do { nm = `payload/${String(++n).padStart(4, '0')}${ext}`; } while (zf[nm] || newPayloads.has(nm)); return nm; };
  for (const f of man.files) {
    const isArc = f.kind === 'arc';
    const ops = isArc ? f.members : f.path.endsWith('.arc') ? [f] : [];
    for (const o of ops) {
      if (o.op === 'remove' || (isArc && parseInt(o.type, 16) !== LMT)) continue;
      const tag = isArc ? `${f.path} ${o.member}` : f.path;
      // only a patch needs the original (its payload is a diff against it)
      // (format 2, roster characters: a file under nativeWii/roster/ names the disc file it was made from)
      const from = f.from || f.path;
      const src = o.op !== 'patch' ? null : isArc ? origMember(from, o.member, parseInt(o.type, 16)) : discFile(from);
      if (o.op === 'patch' && (!src || sha1(src) !== o.src_sha1)) {
        skipped++;
        say(`  ${tag}: ${o.op} dari disc asli, ${disc ? 'file disc ini berbeda / tidak ada' : 'tidak diperiksa (beri --disc)'}`);
        continue;
      }
      const key = o.payload + ':' + (o.src_sha1 || '');
      if (memo.has(key)) { const m = memo.get(key); if (m) { Object.assign(o, m); changed++; } continue; }
      const pl = zf[o.payload];
      if (!pl) throw new Error(`${tag}: payload ${o.payload} missing`);
      const data = o.op === 'patch' ? vcdiffDecode(src, pl, o.dst_size) : pl;
      if (data.length !== o.dst_size || sha1(data) !== o.dst_sha1) throw new Error(`${tag}: payload does not give dst_sha1`);
      let out = null;
      if (isArc) {
        let r; try { r = repairLmt(data); } catch { memo.set(key, null); continue; }
        reportLmt(tag, r);
        out = r.bytes;
      } else out = fixArc(data, tag).bytes;
      if (!out || !write) { memo.set(key, null); continue; }
      let pd, nm;
      if (o.op === 'patch') {
        pd = vcdiffEncode(src, out);
        const back = vcdiffDecode(src, pd, out.length);
        if (back.length !== out.length || sha1(back) !== sha1(out)) throw new Error(`${tag}: VCDIFF round trip failed`);
        nm = payloadName('.vcdiff');
      } else { pd = out; nm = payloadName('.bin'); }
      newPayloads.set(nm, pd);
      const upd = { payload: nm, dst_size: out.length, dst_sha1: sha1(out) };
      memo.set(key, upd); Object.assign(o, upd); changed++;
    }
  }
  if (skipped) say(`  ${skipped} member tidak diperiksa`);
  if (!write || !changed) return null;
  if (newVersion) man.version = newVersion;
  // payloads still named by an op stay; the replaced ones go
  const used = new Set();
  for (const f of man.files) for (const o of f.kind === 'arc' ? f.members : [f]) if (o.payload) used.add(o.payload);
  const z = { 'mod.json': [strToU8(JSON.stringify(man, null, 1)), { level: 6, mtime: MTIME }] };
  for (const [k, v] of Object.entries(zf).sort(([a], [b]) => (a < b ? -1 : 1))) {
    if (k === 'mod.json') continue;
    if (k.startsWith('payload/')) { if (used.has(k)) z[k] = [v, { level: 6, mtime: MTIME }]; }
    else z[k] = [v, { level: 0, mtime: MTIME }];
  }
  for (const [k, v] of [...newPayloads].sort()) if (used.has(k)) z[k] = [v, { level: 6, mtime: MTIME }];
  say(`  ${changed} member diperbaiki` + (newVersion ? `, versi ${newVersion}` : ' (naikkan versinya: --version, agar app pemain memperbarui)'));
  return zipSync(z);
}

function doFile(file, out) {
  const d = new Uint8Array(readFileSync(file)), ext = path.extname(file).toLowerCase(), write = !!out;
  let res = null;
  if (ext === '.sb3umod' || ext === '.zip') res = doPackage(d, write);
  else if (ext === '.arc') { if (write) res = fixArc(d, file).bytes; else checkArc(d, file); }
  else if (ext === '.lmt') { if (write) { const r = repairLmt(d); reportLmt(file, r); res = r.bytes; } else reportLmt(file, scanLmt(d)); }
  else if (write) { mkdirSync(path.dirname(out), { recursive: true }); copyFileSync(file, out); return; }
  else return;
  if (write) { mkdirSync(path.dirname(out), { recursive: true }); writeFileSync(out, res || d); }
}
function walk(p, out) {
  if (statSync(p).isDirectory()) { for (const e of readdirSync(p).sort()) walk(path.join(p, e), out && path.join(out, e)); }
  else doFile(p, out);
}

if (cmd === 'check') for (const p of rest) walk(p, null);
else {
  const [inp, out] = rest;
  if (path.resolve(inp) === path.resolve(out)) throw new Error('out must differ from in');
  walk(inp, out);
}
say(found ? `${found} file/member berisi gerak Mod Studio lama` + (cmd === 'fix' ? ' (diperbaiki)' : ': jalankan "fix"') : 'tidak ada gerak Mod Studio lama');
process.exit(0);
