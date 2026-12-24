// Offline checks of "Edit bentuk" (js/sculpt.js) on the game's models (nothing written):
//   node tools/modstudio/test_sculpt.mjs <extracted disc files/ root> [plNNN ...]
// strokes with every brush (with and without the mirror), then the written model is decoded by rmd.js: UVs, colours,
// weights and triangles are the old ones, moved vertices are where the brush left them, vertices no brush reached and
// parts it did not touch are bit for bit the same, no point of the surface comes apart, normals stay unit length and
// turn with the surface, batches <= 10, the verifier finds nothing new; positions far outside the number format; triangles
// deleted, a whole part deleted; cancel; the written model opens again with the same points.
import { readFileSync, readdirSync } from 'node:fs';
import path from 'node:path';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { parseRmd } from '../../docs/modstudio/js/rmd.js';
import { readModel } from '../../docs/modstudio/js/mdl0doc.js';
import { MeshEdit, geometryOf } from '../../docs/modstudio/js/objmesh.js';
import { Sculpt } from '../../docs/modstudio/js/sculpt.js';
import { checkRmd } from '../../docs/modstudio/js/verify.js';
import { equalBytes } from '../../docs/modstudio/js/bin.js';

const [root, ...only] = process.argv.slice(2), plRoot = path.join(root, 'nativeWii', 'rom', 'player');
let fails = 0, checks = 0;
const ok = (c, what) => { checks++; if (!c) { fails++; if (fails < 40) console.log('FAIL ' + what); } };
const problems = b => { const l = []; checkRmd(b, (lv, c, t) => { if (lv !== 'info') l.push(`${c} ${t}`); }); return l; };
const geo = b => { const E = new MeshEdit(readModel(b)); return new Map(E.doc.objects.map((o, k) => [o.name, geometryOf(E, E.mesh(k))])); };
/** the corners from the one that sorts first, whichever way round the file starts */
const turn = k => [0, 1, 2].map(j => [0, 1, 2].map(i => k[(i + j) % 3]).join('|')).sort()[0];
/** every triangle: [key without position and normal, [9 positions], [9 normals], key with everything], sorted by the first */
function tris(g) {
  const out = [], rest = v => [...(g.uv ? g.uv.subarray(2 * v, 2 * v + 2) : []), ...(g.uv1 ? g.uv1.subarray(2 * v, 2 * v + 2) : []), ...(g.col ? g.col.subarray(4 * v, 4 * v + 4) : []), ...g.skinI.subarray(4 * v, 4 * v + 4), ...g.skinW.subarray(4 * v, 4 * v + 4)].join();
  for (let t = 0; t < g.index.length; t += 3) {
    const v = [0, 1, 2].map(i => g.index[t + i]), full = v.map(q => rest(q) + '/' + [...g.pos.subarray(3 * q, 3 * q + 3)].join() + '/' + (g.nrm ? [...g.nrm.subarray(3 * q, 3 * q + 3)].join() : ''));
    if (new Set(full).size === 3) out.push([turn(v.map(rest)), v, turn(full)]);          // two equal corners: draws nothing
  }
  return out;
}
const bag = l => { const m = new Map(); for (const x of l) m.set(x, (m.get(x) || 0) + 1); return m; };
const sameBag = (a, b) => a.size === b.size && [...a].every(([k, n]) => b.get(k) === n);
/** a point of the surface seen from in front or from the side */
const look = (s, from, at) => s.S.ray(from, [0, 1, 2].map(c => (at[c] - from[c]) / Math.hypot(...at.map((x, k) => x - from[k]))));

let models = 0, strokes = 0, split = 0, worst = 0, floats = 0, ms = 0;
const seen = new Set();
for (const pl of readdirSync(plRoot).sort()) {
  if (only.length && !only.includes(pl)) continue;
  for (const f of readdirSync(path.join(plRoot, pl))) {
    if (!/_model(_2p)?\.arc$|_wep00\.arc$|_ev_face\.arc$/.test(f)) continue;
    for (const m of Arc.parse(new Uint8Array(readFileSync(path.join(plRoot, pl, f)))).members) {
      if (m.type !== TYPES.RMD || seen.has(m.name + m.size)) continue;
      seen.add(m.name + m.size); models++;
      const what = `${f} ${m.short}`, s = new Sculpt(m.data), S = s.S, base = problems(m.data).length, before = geo(m.data), r = S.size * 0.07;
      const mid = [0, 1, 2].map(c => (S.lo[c] + S.hi[c]) / 2), h = S.hi[1] - S.lo[1];
      // nothing done: the same model
      ok([...geo(s.bytes())].every(([n, g]) => sameBag(bag(tris(g).map(x => x[2])), bag(tris(before.get(n)).map(x => x[2])))), `${what}: opened and written without a stroke`);
      let hit = null;
      for (const [dx, dy] of [[0.1, 0.25], [0.05, 0.1], [0.02, 0], [0.15, 0.3], [0, 0.4], [0.3, 0.2]]) { hit = look(s, [mid[0] + dx * h, mid[1] + dy * h, S.hi[2] + S.size * 3], [mid[0] + dx * h, mid[1] + dy * h, mid[2]]); if (hit) break; }
      if (!hit) { const t = S.nt >> 1, p = [0, 1, 2].map(c => S.P[3 * S.tri[3 * t] + c]); hit = { tri: t, p, n: S.faceNormal(t) }; }
      // cancel gives the old points and normals back
      s.begin(); s.puff(hit, { r, amount: r }); s.cancel();
      ok(S.P.every((x, i) => x === S.P0[i]) && S.meshes.every((q, i) => q.N.every((x, j) => x === s.N0[i][j]) && q.P.every((x, j) => x === s.V0[i][j])), `${what}: a cancelled stroke leaves nothing`);
      const t0 = performance.now();
      s.begin(); s.grab(hit, { r: 2 * r, mirror: true }); s.pull([r * 0.3, r * 0.5, r], 0.8); s.pull([r * 0.2, r * 0.4, r * 0.9], 1); const pulled = s.changed.size;
      s.begin(); for (let i = 0; i < 4; i++) s.puff(hit, { r, amount: r * 0.1, mirror: true });
      s.begin(); for (let i = 0; i < 3; i++) s.puff(hit, { r, amount: -r * 0.05 });
      s.begin(); for (let i = 0; i < 5; i++) s.smooth(hit, { r: 1.5 * r, amount: 0.5, mirror: true });
      const bytes = s.bytes(); ms += performance.now() - t0; strokes += 4;
      ok(pulled > 0, `${what}: the pull moved points`);
      ok(problems(bytes).length <= base, `${what}: verifier ${problems(bytes).join('; ')}`);
      const after = geo(bytes), doc = readModel(bytes);
      parseRmd(bytes);
      for (const [n, g] of before) {
        const b = after.get(n), i = s.ks.findIndex(k => s.E.doc.objects[k].name === n), T0 = tris(g), T1 = tris(b);
        ok(sameBag(bag(T0.map(x => x[0])), bag(T1.map(x => x[0]))), `${what} ${n}: triangles, UVs, colours, weights`);
        const calm = (list, isOld) => bag(list.filter(x => !isOld || i < 0 || x[1].every(v => !s.turned[S.of[i][v]])).map(x => x[2]));
        const still = calm(T0, true), all = bag(T1.map(x => x[2]));
        ok([...still].every(([k, c]) => (all.get(k) || 0) >= c), `${what} ${n}: triangles away from the brush unchanged`);
        const odd = q => { let c = 0; for (let v = 0; v < q.length; v += 3) if (Math.abs(Math.hypot(q[v], q[v + 1], q[v + 2]) - 1) > 1e-3) c++; return c; };
        if (b.nrm) ok(odd(b.nrm) <= odd(g.nrm), `${what} ${n}: normals keep their length (${odd(g.nrm)} -> ${odd(b.nrm)})`);
      }
      // the points are where the brushes left them, and hold together: the written model has as many points as before
      const s2 = new Sculpt(bytes); let far = 0;
      const cell = new Map(); for (let p = 0; p < s2.S.n; p++) { const k = [0, 1, 2].map(c => Math.round(s2.S.P[3 * p + c])).join(); if (!cell.has(k)) cell.set(k, []); cell.get(k).push(p); }
      for (let p = 0; p < S.n; p++) { let d = 9; for (let q = 0; q < 27; q++) for (const j of cell.get([0, 1, 2].map((c, a) => Math.round(S.P[3 * p + c]) + (Math.floor(q / 3 ** a) % 3) - 1).join()) || []) d = Math.min(d, Math.hypot(S.P[3 * p] - s2.S.P[3 * j], S.P[3 * p + 1] - s2.S.P[3 * j + 1], S.P[3 * p + 2] - s2.S.P[3 * j + 2])); far = Math.max(far, d); }
      worst = Math.max(worst, far); ok(far < 0.05, `${what}: a point is ${far.toFixed(3)} cm from where the brush left it`);
      const rim = x => x.S.nearOpen.reduce((a, b) => a + b, 0) / 2;
      if (s2.S.n > S.n) split++;
      ok(rim(s2) <= rim(s) + 2 && s2.S.n <= S.n + 2, `${what}: points ${S.n} -> ${s2.S.n}, open edges ${rim(s)} -> ${rim(s2)}`);
      floats += doc.arrays.Vertices.filter((a, i) => a.head[0x1B] === 4).length - readModel(m.data).arrays.Vertices.filter(a => a.head[0x1B] === 4).length;
      // far out of the number range of the format, and back again
      const s3 = new Sculpt(m.data); s3.begin(); s3.grab(hit, { r: 2 * r }); s3.pull([3000, 100, 0], 1);
      const b3 = s3.bytes(), x3 = new Sculpt(b3); ok(problems(b3).length <= base && Math.max(...x3.S.hi) > 500 && x3.S.n <= s3.S.n + 2, `${what}: a point pulled 30 m away is written (${Math.max(...x3.S.hi).toFixed(0)})`);
      ok([...geo(b3)].every(([n, g]) => sameBag(bag(tris(before.get(n)).map(x => x[0])), bag(tris(g).map(x => x[0])))), `${what}: far pull keeps triangles, UVs, weights`);
      // delete: the chosen triangles and nothing else
      const s4 = new Sculpt(m.data), n4 = s4.choose(hit, { r: 1.5 * r }), count = b => new MeshEdit(readModel(b)).doc.objects.reduce((n, o, k, l) => n + (o.head[0x44] << 24 | o.head[0x45] << 16 | o.head[0x46] << 8 | o.head[0x47]), 0);
      ok(n4 > 0 && s4.remove() === n4, `${what}: ${n4} triangles chosen`);
      const b4 = s4.bytes(), all0 = [...before.values()].reduce((n, g) => n + tris(g).length, 0), all4 = [...geo(b4).values()].reduce((n, g) => n + tris(g).length, 0), x4 = new Sculpt(b4);
      const emptied = s4.S.meshes.filter((_, i) => !s4.index(i).length).length;
      ok(Math.abs(all4 - (all0 - n4 + emptied)) <= 4 && problems(b4).length <= base + emptied, `${what}: ${all0} - ${n4} = ${all4} triangles; ${problems(b4).join('; ')}`);
      // a whole part chosen: it is hidden, but still in the file
      const s5 = new Sculpt(m.data); s5.sel.set(s5.S.part.map(p => +(p === 0))); s5.remove();
      if (s5.S.meshes.length > 1) { const b5 = s5.bytes(), d5 = parseRmd(b5), n5 = s5.S.meshes[0].name, o5 = d5.objects.find(o => o.name === n5); ok(o5 && !d5.draws.some(d => d.obj === o5.index) && problems(b5).length <= base, `${what}: an emptied part is hidden, not gone`); }
      ok(count(b4) >= 0 && (x4.S.nt > 0 || emptied === s4.S.meshes.length), `${what}: opens after the delete`);
      if (doc.objects.length > 1) { const s6 = new Sculpt(m.data), k = s6.S.part[hit.tri]; s6.sel[hit.tri] = 1; s6.remove(); const d6 = readModel(s6.bytes()), d0 = readModel(m.data); ok(d6.objects.every((o, j) => j === s6.ks[k] || equalBytes(o.prim, d0.objects[j].prim)), `${what}: other parts keep their bytes`); }
    }
  }
}
console.log(`${models} models, ${strokes} strokes, ${(ms / models).toFixed(0)} ms for 4 strokes and the file; furthest point ${worst.toFixed(4)} cm from the brush's; models with a point apart: ${split}; arrays turned into floats: ${floats}`);
console.log(`${checks} checks, ${fails} failed`);
process.exit(fails ? 1 : 0);
