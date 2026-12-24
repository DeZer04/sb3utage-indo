// Offline checks of "Kuas bobot" (js/weights.js) on the game's models (nothing written):
//   node tools/modstudio/test_weights.mjs <extracted disc files/ root> [plNNN ...]
// strokes with Tambah, Kurangi, Haluskan (with and without the mirror) on every character's body, then the written model
// is decoded by rmd.js: triangles, UVs, colours and the shape at rest are the old ones, points no brush reached keep
// their weights bit for bit, painted ones have what the brush left, at most 4 bones that add up to 1, batches <= 10, the
// verifier finds nothing new, parts it did not touch keep their bytes; every bone of a blend is computed before the
// blends and the matrix count covers them all; cancel; a model painted again and again does not collect unused blends.
import { readFileSync, readdirSync } from 'node:fs';
import path from 'node:path';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { parseRmd } from '../../docs/modstudio/js/rmd.js';
import { readModel } from '../../docs/modstudio/js/mdl0doc.js';
import { readMix, vtxLayout } from '../../docs/modstudio/js/mdl0build.js';
import { WeightPaint, rounded, STEP } from '../../docs/modstudio/js/weights.js';
import { checkRmd } from '../../docs/modstudio/js/verify.js';
import { be16, be32, equalBytes } from '../../docs/modstudio/js/bin.js';

const [root, ...only] = process.argv.slice(2), plRoot = path.join(root, 'nativeWii', 'rom', 'player');
let fails = 0, checks = 0;
const ok = (c, what) => { checks++; if (!c) { fails++; if (fails < 40) console.log('FAIL ' + what); } };
const problems = b => { const l = []; checkRmd(b, (lv, c, t) => { if (lv !== 'info') l.push(`${c} ${t}`); }); return l; };
const turn = k => [0, 1, 2].map(j => [0, 1, 2].map(i => k[(i + j) % 3]).join('|')).sort()[0];
/** the most matrices any batch of a part loads, read from its drawing commands */
function slots(o) {
  const d = o.prim, size = vtxLayout(o).reduce((n, [, s]) => n + s, 0);
  let most = 0, now = new Set(), drew = false;
  for (let p = 0; p < d.length;) {
    if (d[p] === 0) { p++; continue; }
    if (d[p] === 0x20) { if (drew) { now = new Set(); drew = false; } now.add((be16(d, p + 3) & 0xFFF) / 12); most = Math.max(most, now.size, Math.max(...now) + 1); }
    if (d[p] >= 0x80) { drew = true; p += 3 + be16(d, p + 1) * size; } else p += 5;
  }
  return most;
}
const near = x => Math.round(x * 8);
/** the corners of an object: what is not position / weight, the place (coarse), and the weights */
function read(o) {
  const g = o.geometry, n = g.pos.length / 3, look = [], place = [], w = [];
  for (let v = 0; v < n; v++) {
    look.push([...(g.uv ? g.uv.subarray(2 * v, 2 * v + 2) : []), ...(g.uv1 ? g.uv1.subarray(2 * v, 2 * v + 2) : []), ...(g.col ? g.col.subarray(4 * v, 4 * v + 4) : [])].join());
    place.push([...g.pos.subarray(3 * v, 3 * v + 3)]);
    const l = []; for (let k = 0; k < 4; k++) if (g.skinW[4 * v + k] > 0) l.push([g.skinI[4 * v + k], g.skinW[4 * v + k]]);
    w.push(l.sort((a, b) => a[0] - b[0]));
  }
  return { g, look, place, w };
}
const count = l => { const m = new Map(); for (const x of l) m.set(x, (m.get(x) || 0) + 1); return m; };
const sameBag = (a, b) => a.size === b.size && [...a].every(([k, n]) => b.get(k) === n);

let models = 0, strokes = 0, painted = 0, made = 0, ms = 0, worst = 0, stiff = 0, unpaired = 0, paired = 0, batch = 0;
const seen = new Set();
for (const pl of readdirSync(plRoot).sort()) {
  if (only.length && !only.includes(pl)) continue;
  for (const f of readdirSync(path.join(plRoot, pl))) {
    if (!/_model(_2p)?\.arc$|_ev_face\.arc$/.test(f)) continue;
    for (const m of Arc.parse(new Uint8Array(readFileSync(path.join(plRoot, pl, f)))).members) {
      if (m.type !== TYPES.RMD || !m.short.startsWith('pl') || seen.has(m.name + m.size)) continue;
      seen.add(m.name + m.size);
      const what = `${f} ${m.short}`, p = new WeightPaint(m.data), S = p.S, base = problems(m.data).length, orig = parseRmd(m.data);
      if (p.stiff.every(Boolean)) { stiff++; continue; }
      models++;
      for (const b of p.bones.filter(x => /^body_j/.test(x.name))) { if (p.pair[b.i] < 0) unpaired++; else paired++; }
ok(p.bones.every(b => !/^body_j/.test(b.name) || p.pair[b.i] < 0 || p.pair[p.pair[b.i]] === b.i), `${what}: pairs of body bones go both ways`);
      const holds = p.bones.filter(b => b.holds), bone = (holds.find(b => b.name === 'body_j006') || holds[0]).i, B = p.E.bones[bone];
      // the point nearest to the bone, and the brush there
      const at = i => { let best = -1, d = Infinity; for (let q = 0; q < S.n; q++) { if (p.fixed[q]) continue; const x = Math.hypot(S.P[3 * q] - p.E.bones[i].bind[3], S.P[3 * q + 1] - p.E.bones[i].bind[7], S.P[3 * q + 2] - p.E.bones[i].bind[11]); if (x < d) { d = x; best = q; } } return { p: [...S.P.subarray(3 * best, 3 * best + 3)], tri: S.triAt.item[S.triAt.start[best]] / 3 | 0, n: [0, 0, 1] }; };
      const hit = at(bone), r = S.size * 0.06, first = p.W.slice();
      ok([...count(S.meshes.map(q => q.name))].length === S.meshes.length, `${what}: part names`);
      p.begin(); p.add(hit, { bone, r, amount: 0.7, mirror: true }); p.smooth(hit, { r, amount: 1, mirror: true }); p.cancel();
      ok(p.W.every((x, i) => x === first[i]), `${what}: a cancelled stroke leaves nothing`);
      p.painted.fill(0);
      const t0 = performance.now();
      const other = holds[(holds.findIndex(b => b.i === bone) + 5) % holds.length].i;
      p.begin(); for (let k = 0; k < 4; k++) p.add(hit, { bone, r, amount: 0.3, mirror: true });
      p.begin(); p.add(at(other), { bone, r, amount: 0.5 }); p.add(at(other), { bone, r: r / 3, amount: 1 });
      p.begin(); for (let k = 0; k < 3; k++) p.take(hit, { bone, r: 1.3 * r, amount: 0.5, mirror: true }); p.take(at(other), { bone: other, r, amount: 1 });
      p.begin(); for (let k = 0; k < 4; k++) p.smooth(hit, { r: 1.6 * r, amount: 0.6, mirror: true });
      const bytes = p.bytes(); ms += performance.now() - t0; strokes += 4;
      let off = 0;
      for (let q = 0; q < S.n; q++) { let s = 0; for (let b = 0; b < p.nb; b++) { const x = p.W[q * p.nb + b]; if (x < 0 || x > 1.0001) off++; s += x; } if (Math.abs(s - 1) > 2e-3) off++; }
      ok(!off, `${what}: ${off} points whose weights do not add up`);
      ok(problems(bytes).length <= base, `${what}: verifier ${problems(bytes).join('; ')}`);
      const back = parseRmd(bytes), doc = readModel(bytes), index = i => p.E.bones[i].index;
      for (const o of orig.objects) {
        const b = back.objects.find(x => x.name === o.name), A = read(o), Z = read(b), i = S.meshes.findIndex(x => x.name === o.name);
        const tri = (R, key) => { const l = []; for (let t = 0; t < R.g.index.length; t += 3) { const v = [0, 1, 2].map(c => R.g.index[t + c]), full = v.map(q => R.look[q] + R.place[q].map(near)); if (new Set(full).size === 3) l.push(key(v)); } return l; };
        ok(sameBag(count(tri(A, v => turn(v.map(q => A.look[q])))), count(tri(Z, v => turn(v.map(q => Z.look[q]))))), `${what} ${o.name}: triangles, UVs, colours`);
        if (i < 0) continue;
        // every corner of the written part: at a point of the old one, with the weights the brush left there
        const cells = new Map(), M = S.meshes[i];
        for (let v = 0; v < M.nv; v++) { const k = [0, 1, 2].map(c => Math.round(M.P[3 * v + c])).join(); if (!cells.has(k)) cells.set(k, []); cells.get(k).push(v); }
        let lost = 0, wrong = 0, calm = 0, sum = 0;
        for (let v = 0; v < Z.place.length; v++) {
          const P = Z.place[v]; let best = [9, -1];
          const w = Z.w[v];
          sum = Math.max(sum, Math.abs(w.reduce((x, q) => x + q[1], 0) - 1));
          let fine = false;
          for (let c = 0; c < 27; c++) for (const q of cells.get(P.map((x, a) => Math.round(x) + (Math.floor(c / 3 ** a) % 3) - 1).join()) || []) {
            const d = Math.hypot(M.P[3 * q] - P[0], M.P[3 * q + 1] - P[1], M.P[3 * q + 2] - P[2]);
            if (d < best[0]) best = [d, q];
            if (d > 0.05 || fine) continue;
            const pt = S.of[i][q];
            const want = p.painted[pt] && !p.stiff[i] ? rounded(p.of(pt)).map(([x, n]) => [index(x), n / STEP]) : (() => { const l = p.E.weights(M.mtx[q]).slice(0, 4), s = l.reduce((x, y) => x + y[1], 0); return l.map(([x, y]) => [index(x), y / s]); })();
            const l = want.sort((x, y) => x[0] - y[0]);
            fine = l.length === w.length && l.every((x, z) => x[0] === w[z][0] && Math.abs(x[1] - w[z][1]) < 1e-3);
          }
          worst = Math.max(worst, best[0]);
          if (best[0] > 0.03) lost++; else if (!fine) wrong++; else calm++;
        }
        ok(!lost, `${what} ${o.name}: ${lost} corners moved at rest`); ok(!wrong, `${what} ${o.name}: ${wrong} of ${wrong + calm} corners with other weights than painted`); ok(sum < 1e-3, `${what} ${o.name}: weights add up to 1`);
        const k0 = readModel(m.data).objects.findIndex(x => x.name === o.name), touched = S.of[i].some(q => p.painted[q]);
        if (!touched) ok(equalBytes(readModel(m.data).objects[k0].prim, doc.objects[k0].prim), `${what} ${o.name}: not touched, not rewritten`);
      }
      const mix = d => readMix(d).ops.filter(o => o.op === 3), many = mix(doc).filter(o => o.w.length > 4).length;
      ok(many <= mix(readModel(m.data)).filter(o => o.w.length > 4).length, `${what}: no new blend of more than 4 bones`);
      ok(mix(doc).every(o => Math.abs(o.w.reduce((a, x) => a + x[1], 0) - 1) < 2e-2 && o.mtx < doc.mtx.length), `${what}: blends are whole`);
      const ops = readMix(doc).ops, firstMix = ops.findIndex(o => o.op === 3), early = new Set(ops.slice(0, firstMix).filter(o => o.op === 5).map(o => o.mtx));
      ok(ops.every(o => o.op !== 3 || o.w.every(([b]) => early.has(b))), `${what}: bones computed before the blends that use them`);
      ok(be32(doc.info, 0x1C) > Math.max(...ops.filter(o => o.op === 3).map(o => o.mtx)), `${what}: ${be32(doc.info, 0x1C)} matrices are announced`);
      const most = Math.max(...doc.objects.map(slots)); batch = Math.max(batch, most); ok(most <= 10, `${what}: ${most} matrices in a batch`);
      painted += p.painted.reduce((a, b) => a + b, 0); made += doc.mtx.length - readModel(m.data).mtx.length;
      // painted again from the written file: unused blends are used up first
      let again = bytes; const n1 = doc.mtx.length;
      for (let k = 0; k < 3; k++) { const q = new WeightPaint(again); q.begin(); q.smooth(hit, { r: 1.6 * r, amount: 0.5 }); again = q.bytes(); }
      ok(readModel(again).mtx.length <= n1 + 60 && problems(again).length <= base, `${what}: ${n1} -> ${readModel(again).mtx.length} matrices after three more strokes`);
    }
  }
}
console.log(`${models} bodies (${stiff} stiff ones left out), ${strokes} strokes, ${painted} points painted, ${(made / models).toFixed(0)} new blends per model, ${(ms / models).toFixed(0)} ms for 4 strokes and the file; at rest nothing moved more than ${worst.toFixed(4)} cm; at most ${batch} matrices in a batch; body bones with a mirror partner ${paired}, without ${unpaired}`);
console.log(`${checks} checks, ${fails} failed`);
process.exit(fails ? 1 : 0);
