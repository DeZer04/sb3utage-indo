// LMT key codecs against the game (docs/modstudio/js/lmtdoc.js), over every LMT of the disc (read-only, one ARC at
// a time):
//   node tools/modstudio/test_lmtcodec.mjs <extracted disc files/ root> [rom subdir, e.g. player/pl008]
// 1. Byte-exact: every key buffer decoded (decodeTrack) and quantised again (quantizeKeys with the track's own
//    extremes) gives the same bytes; the LMT rebuilt from those buffers equals the file.
// 2. Values: decodeTrack equals a transliteration of the game's decoders (main.dol 0x806CCFC8 / 0x806CD844 /
//    0x806CFA70, single-precision steps as the game does them) within f32 rounding; ref (the first key unquantised)
//    is matched by the game's rule (c - 8) / span, and not by Mod Studio's old c / top.
// 3. Regression: every quantised track encoded again with fresh extremes (quantizeKeys / encodeTrack) has no code
//    below 8 or above span + 8 and decodes in the game within half a step (+ f32) of what was encoded.
// 4. Old motions: the old encoder's output (simulated on the disc's keys) is legacyCoded, no game track is, and
//    repairTrack gives game codes within a step of the values the old encoder meant.
// 5. How far the old decoder was from the game on the disc's tracks (what an edit in 1.0.2/1.0.3-beta carried over).
import { readFileSync, readdirSync, statSync } from 'node:fs';
import { createHash } from 'node:crypto';
import path from 'node:path';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { readMotion, listMotions } from '../../docs/modstudio/js/lmt.js';
import {
  readLmt, writeLmt, decodeTrack, encodeTrack, quantizeKeys, trackCodes, legacyCoded, repairTrack, repairLmt, isRot,
  QUANT, QBIAS,
} from '../../docs/modstudio/js/lmtdoc.js';

const [root, sub = ''] = process.argv.slice(2);
if (!root) { console.error('usage: node test_lmtcodec.mjs <disc files root> [rom subdir]'); process.exit(2); }
const files = [];
const walk = p => { for (const e of readdirSync(p).sort()) { const q = path.join(p, e); if (statSync(q).isDirectory()) walk(q); else if (e.endsWith('.arc')) files.push(q); } };
walk(path.join(root, 'nativeWii', 'rom', ...sub.split('/').filter(Boolean)));

const fr = Math.fround;
const extF = t => { const v = new DataView(t.ext.buffer, t.ext.byteOffset, 32); return [0, 1, 2, 3, 4, 5, 6, 7].map(k => v.getFloat32(4 * k)); };
/** the game's decode of one code (main.dol): int -> double via the 0x43300000 magic (type 7 unsigned), fsubs, fdivs, fmadds */
function gameValue(type, c, min, range) {
  const i = type === 7 ? (c - 8) >>> 0 : c - 8;          // addi -8; type 7 stores it without xoris (unsigned)
  const q = fr(fr(i) / fr(QUANT[type].span));           // fsubs (exact int -> single), fdivs
  return fr(q * range + min);                           // fmadds (product exact in double, one rounding to single)
}
function gameDecode(t) {
  const e = extF(t);
  return trackCodes(t).map(c => c.map((x, k) => gameValue(t.type, x, e[4 + k], e[k])));
}
/** Mod Studio's encoder up to 1.0.3-beta (c / top over the full code range), to make old-style tracks */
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
const same = (a, b) => (!a && !b) || (a && b && a.length === b.length && a.every((v, k) => v === b[k]));
const angDeg = (a, b) => { const n = q => { const l = Math.hypot(...q) || 1; return q.map(c => c / l); }; a = n(a); b = n(b); return 2 * Math.acos(Math.min(1, Math.abs(a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3]))) * 180 / Math.PI; };

const S = {
  arcs: 0, lmtMembers: 0, lmts: 0, motions: 0, tracks: 0, byType: {},
  exactLmt: 0, exactMotions: 0, exactTracks: 0, keyedTracks: 0,
  gameValueWorst: 0, refFitGame: 0, refFitOld: 0, refTracks: 0, refCloserGame: 0, refCloserOld: 0,
  fresh: 0, freshBelow8: 0, freshAboveTop: 0, freshWorstSteps: 0, enc: 0, encBelow8: 0, encWorstSteps: 0,
  legacyFalsePos: 0, oldMade: 0, oldDetected: 0, repaired: 0, repairWorstSteps: 0, repairBelow8: 0, repairLmtFiles: 0,
  oldDecodeDeg7: [], oldDecodeRel: { 4: 0, 5: 0, 7: 0 }, oldDecodeCm: { 4: 0, 5: 0 },
};
const fails = [];
const fail = s => { if (fails.length < 60) fails.push(s); };
const seen = new Set();
for (const file of files) {
  let arc;
  try { arc = Arc.parse(new Uint8Array(readFileSync(file))); } catch { continue; }
  S.arcs++;
  for (const mem of arc.members) {
    if (mem.type !== TYPES.LMT) continue;
    S.lmtMembers++;
    const d = mem.data, h = createHash('sha1').update(d).digest('hex');
    if (seen.has(h)) continue;
    seen.add(h); S.lmts++;
    const tag = path.relative(root, file).replace(/\\/g, '/') + ' ' + mem.short;
    let doc;
    try { doc = readLmt(d); } catch (e) { fail(`${tag}: read ${e.message}`); continue; }
    // the viewer's reader decodes the same values
    const lm = listMotions(d);
    doc.slots.forEach((m, i) => {
      if (!m) return;
      S.motions++;
      const view = readMotion(d, lm.find(x => x.index === i));
      let motionExact = true;
      m.tracks.forEach((t, k) => {
        S.tracks++; S.byType[t.type] = (S.byType[t.type] || 0) + 1;
        if (t.type === 1 || t.type === 2) return;
        S.keyedTracks++;
        const keys = decodeTrack(t), vk = view.tracks[k] && view.tracks[k].keys;
        if (!vk || vk.length !== keys.length || vk.some(([f, v], j) => f !== keys[j][0] || v.some((c, c2) => c !== keys[j][1][c2]))) fail(`${tag} m${i} t${k}: lmt.js decodes differently`);
        // 1. byte-exact
        const q = quantizeKeys(t.type, keys, { ext: t.ext });
        if (same(q.buf, t.buf) && same(q.ext, t.ext)) S.exactTracks++;
        else { motionExact = false; fail(`${tag} m${i} t${k} type ${t.type}: re-quantised bytes differ`); }
        t.buf = q.buf.slice(); if (t.ext) t.ext = q.ext.slice();
        if (!QUANT[t.type]) return;
        const Q = QUANT[t.type], e = extF(t), n = t.type === 7 ? 4 : 3, codes = trackCodes(t);
        // 2. values: the game's arithmetic
        const g = gameDecode(t);
        g.forEach((v, j) => v.forEach((x, c) => {
          const tol = 2.4e-7 * (Math.abs(e[4 + c]) + Math.abs(e[c])) + 1e-30;
          S.gameValueWorst = Math.max(S.gameValueWorst, Math.abs(x - keys[j][1][c]) / tol);
        }));
        // ref = the first key unquantised: which rule puts the first key within half a step of it
        if (e.slice(0, n).some(r => r > 0)) {
          S.refTracks++;
          let okG = true, okO = true, eG = 0, eO = 0;
          for (let c = 0; c < n; c++) {
            const r = e[c]; if (!(r > 0)) continue;
            const dG = Math.abs(keys[0][1][c] - t.ref[c]), dO = Math.abs(e[4 + c] + r * codes[0][c] / Q.top - t.ref[c]);
            if (dG > 0.5 * r / Q.span + 1e-6 * (Math.abs(t.ref[c]) + r)) okG = false;
            if (dO > 0.5 * r / Q.top + 1e-6 * (Math.abs(t.ref[c]) + r)) okO = false;
            eG += dG / r; eO += dO / r;
          }
          if (okG) S.refFitGame++; if (okO) S.refFitOld++;
          if (eG < eO) S.refCloserGame++; else if (eO < eG) S.refCloserOld++;
        }
        if (legacyCoded(t)) { S.legacyFalsePos++; fail(`${tag} m${i} t${k}: a game track counted as old Mod Studio`); }
        // 3. fresh extremes (what an edit writes): codes 8..span+8, the game reads back within half a step
        const fq = quantizeKeys(t.type, keys), ft = { ...t, ...fq };
        S.fresh++;
        const fc = trackCodes(ft), fg = gameDecode(ft), fe = extF(ft);
        if (fc.some(c => c.some(x => x < QBIAS))) S.freshBelow8++;
        if (fc.some(c => c.some(x => x > Q.span + QBIAS))) S.freshAboveTop++;
        fg.forEach((v, j) => v.forEach((x, c) => {
          const step = fe[c] / Q.span, err = Math.abs(x - keys[j][1][c]) - 2.4e-7 * (Math.abs(fe[4 + c]) + fe[c]);
          if (step > 0) S.freshWorstSteps = Math.max(S.freshWorstSteps, err / step);
          else if (err > 1e-6) fail(`${tag} m${i} t${k}: constant component off by ${err}`);
        }));
        // encodeTrack (renormalised quaternions, same type kept when it can be)
        const et = encodeTrack(t.usage, keys, { type: t.type, refW: t.ref[3] });
        if (QUANT[et.type]) {
          S.enc++;
          const ec = trackCodes(et), eg = gameDecode(et), ee = extF(et);
          if (ec.some(c => c.some(x => x < QBIAS || x > QUANT[et.type].span + QBIAS))) S.encBelow8++;
          if (eg.length !== keys.length) fail(`${tag} m${i} t${k}: encodeTrack made ${eg.length} keys of ${keys.length}`);
          else eg.forEach((v, j) => {
            // encodeTrack stores unit quaternions in one hemisphere: compare with the input made the same way
            let want = keys[j][1];
            if (isRot(t.usage)) { const l = Math.hypot(...want) || 1, s = want.reduce((a, x, c) => a + x * v[c], 0) < 0 ? -1 : 1; want = want.map(x => s * x / l); }
            v.forEach((x, c) => { const st = ee[c] / QUANT[et.type].span; if (st > 0) S.encWorstSteps = Math.max(S.encWorstSteps, (Math.abs(x - want[c]) - 2.4e-7 * (Math.abs(ee[4 + c]) + ee[c])) / st); });
          });
        }
        // 4. old motions: what the old encoder wrote from these keys is detected and repaired
        const ot = { ...t, ...oldEncode(t.type, keys) };
        S.oldMade++;
        if (legacyCoded(ot)) S.oldDetected++; else fail(`${tag} m${i} t${k}: old-style track not detected`);
        const meant = decodeTrack(ot, { legacy: true }), rt = repairTrack(ot);
        if (rt === ot) { fail(`${tag} m${i} t${k}: not repaired`); return; }
        S.repaired++;
        const rc = trackCodes(rt), rg = gameDecode(rt), re = extF(rt);
        if (rc.some(c => c.some(x => x < QBIAS || x > Q.span + QBIAS))) S.repairBelow8++;
        rg.forEach((v, j) => v.forEach((x, c) => { const st = re[c] / Q.span; if (st > 0) S.repairWorstSteps = Math.max(S.repairWorstSteps, (Math.abs(x - meant[j][1][c]) - 2.4e-7 * (Math.abs(re[4 + c]) + re[c])) / st); }));
        // 5. the old decoder against the game on this track
        const old = decodeTrack(t, { legacy: true });
        old.forEach(([, v], j) => {
          if (t.type === 7) S.oldDecodeDeg7.push(angDeg(v, keys[j][1]));
          else S.oldDecodeCm[t.type] = Math.max(S.oldDecodeCm[t.type], ...v.map((x, c) => Math.abs(x - keys[j][1][c])));
          v.forEach((x, c) => { if (e[c] > 0) S.oldDecodeRel[t.type] = Math.max(S.oldDecodeRel[t.type], Math.abs(x - keys[j][1][c]) / e[c]); });
        });
      });
      if (motionExact) S.exactMotions++;
    });
    const out = writeLmt(doc);
    if (same(out, d)) S.exactLmt++; else fail(`${tag}: LMT rebuilt from re-quantised buffers differs`);
    // repairLmt leaves a game file alone
    if (repairLmt(d).bytes) { S.repairLmtFiles++; fail(`${tag}: repairLmt changed a game file`); }
  }
}
const d7 = S.oldDecodeDeg7.sort((a, b) => a - b), pct = p => (d7.length ? d7[Math.min(d7.length - 1, Math.floor(p * d7.length))] : 0);
console.log(`ARCs ${S.arcs}, LMT members ${S.lmtMembers}, distinct LMTs ${S.lmts}, motions ${S.motions}, tracks ${S.tracks} (by type ${JSON.stringify(S.byType)})`);
console.log(`1. byte-exact decode -> quantise: LMTs ${S.exactLmt}/${S.lmts}, motions ${S.exactMotions}/${S.motions}, keyed tracks ${S.exactTracks}/${S.keyedTracks}`);
console.log(`2. values vs the game's arithmetic: worst ${S.gameValueWorst.toFixed(3)} x f32 rounding; ref = first key by the game's rule ${S.refFitGame}/${S.refTracks}, by the old rule ${S.refFitOld}/${S.refTracks}; closer to ref: game rule ${S.refCloserGame}, old rule ${S.refCloserOld}`);
console.log(`3. fresh extremes: ${S.fresh} tracks, codes < 8: ${S.freshBelow8}, > span+8: ${S.freshAboveTop}, worst ${S.freshWorstSteps.toFixed(4)} steps; encodeTrack: ${S.enc} tracks, codes outside 8..span+8: ${S.encBelow8}, worst ${S.encWorstSteps.toFixed(4)} steps`);
console.log(`4. old motions: game tracks counted as old ${S.legacyFalsePos}; old-style tracks detected ${S.oldDetected}/${S.oldMade}, repaired ${S.repaired}, codes outside 8..span+8 after repair ${S.repairBelow8}, worst ${S.repairWorstSteps.toFixed(4)} steps; repairLmt changed ${S.repairLmtFiles} game files`);
console.log(`5. old decoder vs game: type 7 median ${pct(0.5).toFixed(2)} deg, p99 ${pct(0.99).toFixed(2)} deg, max ${pct(1).toFixed(2)} deg; worst share of a track's range ${JSON.stringify(Object.fromEntries(Object.entries(S.oldDecodeRel).map(([k, v]) => [k, +v.toFixed(4)])))}; positions worst ${JSON.stringify(Object.fromEntries(Object.entries(S.oldDecodeCm).map(([k, v]) => [k, +v.toFixed(3)])))} units`);
for (const f of fails) console.log('  FAIL ' + f);
const ok = !fails.length && S.exactLmt === S.lmts && S.freshBelow8 === 0 && S.freshAboveTop === 0 && S.encBelow8 === 0 && S.repairBelow8 === 0 && S.freshWorstSteps <= 0.5001 && S.repairWorstSteps <= 1.0001;
console.log(ok ? 'OK' : 'FAILED');
process.exit(ok ? 0 : 1);
