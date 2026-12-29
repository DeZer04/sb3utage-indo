// Offline checks of edits that leave every other number of a model in its place (MeshEdit.finish({ keep: true }), what a
// skin's difference is made of: docs/sb3umod-spec.md "What a skin carries"), on the game's models (nothing written):
//   node tools/modstudio/test_keep.mjs <extracted disc files/ root> [plNNN ... | FILE.arc ...]
// each model gets a sculpted spot and a painted spot, written both ways: rmd.js must decode the same triangles with the
// same positions, normals, UVs, colours and weights, checkRmd finds nothing new, and the difference from the model is
// what it says.
import { readFileSync, readdirSync } from 'node:fs';
import path from 'node:path';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { parseRmd } from '../../docs/modstudio/js/rmd.js';
import { readModel, writeModel } from '../../docs/modstudio/js/mdl0doc.js';
import { Sculpt } from '../../docs/modstudio/js/sculpt.js';
import { WeightPaint } from '../../docs/modstudio/js/weights.js';
import { checkRmd } from '../../docs/modstudio/js/verify.js';
import { equalBytes } from '../../docs/modstudio/js/bin.js';
import { vcdiffEncode, vcdiffDecode, vcdiffOwnBytes } from '../../docs/modstudio/js/vcdiff.js';

const [root, ...only] = process.argv.slice(2), plRoot = path.join(root, 'nativeWii', 'rom', 'player'), arcs = only.filter(x => x.endsWith('.arc'));
let fails = 0, checks = 0;
const ok = (c, what) => { checks++; if (!c) { fails++; if (fails < 40) console.log('FAIL ' + what); } };
// (the order of equal weights follows the blend's own list: sorted by bone here)
const weights = (g, v) => [0, 1, 2, 3].map(i => [g.skinI[4 * v + i], g.skinW[4 * v + i]]).filter(x => x[1]).sort((a, b) => a[0] - b[0]).flat();
/** the triangles of a decoded part as sorted keys, empty ones left out (test_objmesh.mjs) */
function triangles(o) {
  const g = o.geometry, part = (a, n, v) => (a ? [...a.subarray(n * v, n * v + n)] : []);
  const key = v => [part(g.pos, 3, v), part(g.nrm, 3, v), part(g.uv, 2, v), part(g.uv1, 2, v), part(g.col, 4, v), weights(g, v)].join('/');
  const K = Array.from({ length: g.pos.length / 3 }, (_, v) => key(v)), out = [];
  for (let t = 0; t < g.index.length; t += 3) {
    const k = [K[g.index[t]], K[g.index[t + 1]], K[g.index[t + 2]]];
    if (k[0] === k[1] || k[1] === k[2] || k[0] === k[2]) continue;
    const i = k[0] <= k[1] && k[0] <= k[2] ? 0 : k[1] <= k[2] ? 1 : 2;
    out.push(k[i] + '|' + k[(i + 1) % 3] + '|' + k[(i + 2) % 3]);
  }
  return out.sort();
}
const same = (a, b) => a.length === b.length && a.every((x, i) => x === b[i]);
const faults = bytes => { const l = []; checkRmd(bytes, (lv, c, t) => { if (lv !== 'info') l.push(`${c} ${t}`); }); return l; };
/** a hit on the surface, `h` of the way up */
function spot(S, h) {
  const y = S.lo[1] + h * (S.hi[1] - S.lo[1]);
  let t = 0;
  while (t < S.nt - 1 && S.P[3 * S.tri[3 * t] + 1] < y) t++;
  return { tri: t, p: [0, 1, 2].map(c => S.P[3 * S.tri[3 * t] + c]), n: S.faceNormal(t) };
}

const files = arcs.length ? arcs : readdirSync(plRoot).sort().filter(pl => !only.length || only.includes(pl))
  .flatMap(pl => readdirSync(path.join(plRoot, pl)).filter(f => f.endsWith('.arc')).map(f => path.join(plRoot, pl, f)));
const seen = new Set(), sum = { shape: [0, 0, 0], weights: [0, 0, 0] };
let models = 0, whole = 0, bigger = 0;
for (const f of files) for (const m of Arc.parse(new Uint8Array(readFileSync(f))).members) {
  if (m.type !== TYPES.RMD || seen.has(m.name + m.size)) continue;
  seen.add(m.name + m.size); models++;
  const base = m.data, what = `${path.basename(f)} ${m.short}`, before = faults(base).length, h = 0.2 + (models * 0.37) % 0.7, exact = equalBytes(writeModel(readModel(base)), base);
  const edits = [];
  try {
    const s = new Sculpt(base), size = Math.hypot(...[0, 1, 2].map(k => s.S.hi[k] - s.S.lo[k]));
    s.begin(); s.puff(spot(s.S, h), { r: size * 0.08, amount: size * 0.01, mirror: models % 2 === 1 });
    edits.push(['shape', o => s.bytes(o)]);
    const w = new WeightPaint(base);
    if (w.bones.length > 1 && w.S.meshes.some(x => x.multi)) {
      w.begin(); w.add(spot(w.S, h), { bone: w.bones[models % w.bones.length].i, r: size * 0.1, amount: 0.6 });
      edits.push(['weights', o => w.bytes(o)]);
    }
  } catch (e) { ok(/belum didukung/.test(e.message), `${what}: ${e.message}`); continue; }
  for (const [kind, bytes] of edits) {
    const a = bytes(), b = bytes({ keep: true }), A = parseRmd(a), B = parseRmd(b);
    ok(A.objects.length === B.objects.length && A.objects.every(o => same(triangles(o), triangles(B.objects.find(x => x.name === o.name)))), `${what} ${kind}: decodes the same as the rebuilt one`);
    ok(faults(b).length <= before, `${what} ${kind}: checkRmd ${faults(b).join('; ')}`);
    const da = vcdiffEncode(base, a), db = vcdiffEncode(base, b), own = vcdiffOwnBytes(db);
    ok(equalBytes(vcdiffDecode(base, db, b.length), b), `${what} ${kind}: the difference gives it back`);
    ok(own <= db.length, `${what} ${kind}: ${own} bytes of its own in ${db.length}`);
    sum[kind][0] += vcdiffOwnBytes(da); sum[kind][1] += own; sum[kind][2] += b.length; whole++;
    if (db.length > da.length) { bigger++; if (exact) console.log(`note ${what} ${kind}: ${da.length} rebuilt, ${db.length} kept`); }
  }
}
const kb = n => (n / 1024).toFixed(0) + ' KB', line = k => `${k} ${kb(sum[k][0])} -> ${kb(sum[k][1])} of ${kb(sum[k][2])}`;
console.log(`${models} models, ${whole} edits; bytes the difference writes itself, rebuilt -> kept: ${line('shape')}, ${line('weights')}; ${bigger} bigger when kept`);
console.log(`${checks} checks, ${fails} failed`);
process.exit(fails ? 1 : 0);
