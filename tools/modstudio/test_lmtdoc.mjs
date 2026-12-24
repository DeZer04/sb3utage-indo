// LMT writer round trip and motion edits (docs/modstudio/js/lmtdoc.js) over the game's files (nothing written):
//   node tools/modstudio/test_lmtdoc.mjs <extracted disc files/ root> [plNNN ...] [--all] [--rom [subdir]] [--edits]
// 1. Every LMT member of the chosen ARCs (plNNN folders; --all every character; --rom every ARC under rom/ or rom/subdir):
//    writeLmt(readLmt(d)) must give the same bytes.
// 2. Every key buffer: decode -> encode (same type) -> decode stays within the type's step, keys on the same frames.
// 3. --edits: per LMT, one motion retimed / trimmed / keyed / copied, the file rewritten: the other motions read back
//    the same (sameMotion), the edited one passes checkMotion, and lengths, loops and events add up.
import { readFileSync, readdirSync, statSync, existsSync } from 'node:fs';
import path from 'node:path';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { listMotions, readMotion } from '../../docs/modstudio/js/lmt.js';
import {
  readLmt, writeLmt, decodeTrack, encodeTrack, sameMotion, retime, trim, setLoop, setKey, offsetTrack, qeuler, checkMotion,
  isRot, loopSeam, retarget, NO_LOOP, sampleKeys, legacyCoded, QUANT,
} from '../../docs/modstudio/js/lmtdoc.js';

const args = process.argv.slice(2);
const all = args.includes('--all'), rom = args.includes('--rom'), edits = args.includes('--edits');
const [root, ...rest] = args.filter((a, i) => !a.startsWith('--') && args[i - 1] !== '--rom');
const plRoot = path.join(root, 'nativeWii', 'rom', 'player');
const files = [];
const walk = p => { for (const e of readdirSync(p).sort()) { const q = path.join(p, e); if (statSync(q).isDirectory()) walk(q); else if (e.endsWith('.arc')) files.push(q); } };
const romSub = rom && args[args.indexOf('--rom') + 1] && !args[args.indexOf('--rom') + 1].startsWith('--') ? args[args.indexOf('--rom') + 1] : '';
if (rom) walk(path.join(root, 'nativeWii', 'rom', ...romSub.split('/').filter(Boolean)));
else for (const pl of all ? readdirSync(plRoot).sort() : rest.length ? rest : ['pl008']) walk(path.join(plRoot, pl));

const STEP = { 3: 1e-4, 4: 1 / 65520, 5: 1 / 240, 6: 1 / 4096, 7: 1 / 112 };
let lmts = 0, same = 0, motions = 0, tracks = 0, codecOk = 0, codecBad = 0, editOk = 0, editBad = 0, aliasFiles = 0;
const fails = [];
const seen = new Set();
for (const file of files) {
  let arc;
  try { arc = Arc.parse(new Uint8Array(readFileSync(file))); } catch { continue; }
  for (const mem of arc.members) {
    if (mem.type !== TYPES.LMT) continue;
    const d = mem.data, tag = path.basename(file) + ' ' + mem.short;
    lmts++;
    let doc;
    try { doc = readLmt(d); } catch (e) { fails.push(tag + ': read ' + e.message); continue; }
    const out = writeLmt(doc);
    let diff = out.length === d.length ? -1 : Math.min(out.length, d.length);
    if (diff < 0) for (let i = 0; i < d.length; i++) if (out[i] !== d[i]) { diff = i; break; }
    if (diff < 0) same++; else fails.push(`${tag}: write differs at 0x${diff.toString(16)} (${out.length} vs ${d.length})`);
    if (doc.slots.some(m => m && m.tracks.some(t => t.alias))) aliasFiles++;
    // the old reader (lmt.js, the 3D view) and this one agree
    const key = mem.name + ':' + d.length;
    if (seen.has(key)) continue;          // the same member in another ARC: codec / edit checks once
    seen.add(key);
    for (const lm of listMotions(d)) {
      const old = readMotion(d, lm), m = doc.slots[lm.index];
      motions++;
      if (old.tracks.length !== m.tracks.length) fails.push(`${tag} m${lm.index}: lmt.js ${old.tracks.length} tracks, lmtdoc ${m.tracks.length}`);
      m.tracks.forEach((t, k) => {
        tracks++;
        const keys = decodeTrack(t), o = old.tracks[k];
        if (o && (o.keys.length !== keys.length || o.keys.some(([f, v], j) => f !== keys[j][0] || v.some((c, c2) => Math.abs(c - keys[j][1][c2]) > 1e-6))))
          fails.push(`${tag} m${lm.index} t${k}: decode differs from lmt.js`);
        if (t.type === 1 || t.type === 2) return;
        if (keys[keys.length - 1][0] !== m.frames - 1) fails.push(`${tag} m${lm.index} t${k}: keys end at ${keys[keys.length - 1][0]}, frames ${m.frames}`);
        const enc = encodeTrack(t.usage, keys, { type: t.type, refW: t.ref[3] });
        if (enc.type !== t.type && !(enc.type <= 2)) { codecBad++; fails.push(`${tag} m${lm.index} t${k}: type ${t.type} -> ${enc.type}`); return; }
        const back = decodeTrack({ ...t, ...enc });
        // the game's codes (8 .. span + 8) in what is written
        if (legacyCoded({ ...t, ...enc })) { codecBad++; fails.push(`${tag} m${lm.index} t${k}: re-encoded with a code below 8`); return; }
        // one quantisation step per component (extremes: range / steps), two for renormalised quaternions
        const QMAX = { 4: QUANT[4].span, 5: QUANT[5].span, 7: QUANT[7].span }, ev = t.ext && new DataView(t.ext.buffer, t.ext.byteOffset, 32);
        // plus the f32 precision of the stored minimum (cutscene positions in world space: 52210 cm with a 0.05 range)
        const ulp = c2 => (ev ? Math.abs(ev.getFloat32(16 + 4 * c2)) * 4.8e-7 : 0);
        const tol = c2 => (ev ? ev.getFloat32(4 * c2) / QMAX[t.type] * 1.01 : STEP[t.type] * 2) + ulp(c2) + 1e-5;
        let ok = back.length >= keys.length || enc.type <= 2;
        // every original key frame is still a key, with its value within one step
        for (const [f, v] of keys) {
          const w = sampleKeys(back, f, isRot(t.usage));
          if (isRot(t.usage)) {
            // rotations compared as unit quaternions (the game normalises a decoded key): angle within the steps
            const n = q => { const l = Math.hypot(...q) || 1; return q.map(c => c / l); }, a = n(v), b = n(w);
            const ang = 2 * Math.acos(Math.min(1, Math.abs(a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3])));
            if (ang > 2 * (tol(0) + tol(1) + tol(2) + tol(3)) / Math.hypot(...v)) { ok = false; break; }
          } else if (v.some((c, c2) => Math.abs(c - w[c2]) > tol(c2))) { ok = false; break; }
        }
        if (ok) codecOk++; else { codecBad++; if (codecBad < 10) fails.push(`${tag} m${lm.index} t${k}: codec type ${t.type} off`); }
      });
    }
    if (!edits) continue;
    // edits: the first motion with tracks
    const idx = doc.slots.findIndex(m => m && m.tracks.length && m.frames > 4);
    if (idx < 0) continue;
    const m = doc.slots[idx];
    const tries = [
      ['retime 1.5', () => retime(m, 1.5)], ['retime 0.5', () => retime(m, 0.5)],
      ['trim', () => trim(m, 1, m.frames - 2)], ['loop', () => setLoop(m, m.frames > 3 ? 2 : 0)],
      ['setKey', () => { const t = m.tracks.find(x => x.usage === 0) || { joint: 0 }; return setKey(m, t.joint, 0, Math.floor(m.frames / 2), qeuler(20, 0, 0), { rest: [0, 0, 0, 1] }); }],
      ['offset', () => { const t = m.tracks.find(x => x.usage === 0) || { joint: 0 }; return offsetTrack(m, t.joint, 0, qeuler(0, 15, 0), { a: 1, b: m.frames - 2, fade: 2, rest: [0, 0, 0, 1] }); }],
      ['copy', () => retarget(m, null, null, { events: 'flags' }).motion],
    ];
    for (const [what, fn] of tries) {
      let e;
      try { e = fn(); } catch (err) { editBad++; fails.push(`${tag} m${idx} ${what}: ${err.message}`); continue; }
      const probs = checkMotion(e).filter(p => p.level === 'err');
      const nd = { ...doc, slots: doc.slots.map((x, i) => (i === idx ? e : x)) };
      let back;
      try { back = readLmt(writeLmt(nd)); } catch (err) { editBad++; fails.push(`${tag} m${idx} ${what}: reread ${err.message}`); continue; }
      const others = doc.slots.every((x, i) => i === idx || sameMotion(x, back.slots[i]));
      const mine = sameMotion(e, back.slots[idx]);
      let extra = '';
      if (what.startsWith('retime')) {
        const sp = what === 'retime 1.5' ? 1.5 : 0.5, want = Math.max(2, Math.round((m.frames - 1) / sp) + 1);
        if (e.frames !== want) extra = ` frames ${e.frames} != ${want}`;
        if (m.loop !== NO_LOOP && e.loop !== NO_LOOP && e.loop >= e.frames) extra += ' loop past end';
        // every event bit that rises in the original still rises
        for (let g = 0; g < 4; g++) {
          const rise = grp => { const per = []; let f = 0; for (const [b, r] of grp.events) for (let k = 0; k < r; k++) per[f++] = b; let prev = 0, bits = 0; for (const b of per) { bits |= (b & ~prev); prev = b; } return bits >>> 0; };
          if (rise(m.groups[g]) & ~rise(e.groups[g])) extra += ` g${g} lost an event`;
        }
      }
      if (!probs.length && others && mine && !extra) editOk++;
      else { editBad++; fails.push(`${tag} m${idx} ${what}: ${probs.map(p => p.text).join('; ')}${others ? '' : ' other motions changed'}${mine ? '' : ' reread differs'}${extra}`); }
    }
    const seam = loopSeam(m);
    if (seam && process.env.SEAM) console.log(`${tag} m${idx}: loop seam ${seam.rot.toFixed(2)} deg`);
  }
}
console.log(`LMT members: ${lmts}, written back identical: ${same} (${aliasFiles} with shared buffers)`);
console.log(`motions: ${motions}, tracks: ${tracks}, codec re-encode ok: ${codecOk}, off: ${codecBad}`);
if (edits) console.log(`edits ok: ${editOk}, failed: ${editBad}`);
for (const f of fails.slice(0, 40)) console.log('  FAIL ' + f);
if (fails.length > 40) console.log(`  ... ${fails.length - 40} more`);
process.exit(fails.length ? 1 : 0);
