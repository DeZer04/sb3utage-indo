// Offline checks of the mesh editing core (js/objmesh.js) on the game's models (nothing written):
//   node tools/modstudio/test_objmesh.mjs <extracted disc files/ root> [plNNN ...]
// every part of every model of the characters' folders is read as an indexed mesh and written again (new triangle
// strips, new batches, rebuilt arrays): rmd.js must decode the same triangles with the same positions, normals, UVs,
// colours and weights, bit for bit; batches <= 10 matrices; writeModel's result reads back; other parts keep their bytes.
import { readFileSync, readdirSync } from 'node:fs';
import path from 'node:path';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { parseRmd } from '../../docs/modstudio/js/rmd.js';
import { readModel, writeModel } from '../../docs/modstudio/js/mdl0doc.js';
import { MeshEdit } from '../../docs/modstudio/js/objmesh.js';
import { checkRmd } from '../../docs/modstudio/js/verify.js';
import { equalBytes } from '../../docs/modstudio/js/bin.js';

const [root, ...only] = process.argv.slice(2), plRoot = path.join(root, 'nativeWii', 'rom', 'player');
let fails = 0, checks = 0;
const ok = (c, what) => { checks++; if (!c) { fails++; if (fails < 40) console.log('FAIL ' + what); } };
/** the triangles of a decoded part as sorted keys (first corner = the smallest), empty ones left out */
export function triangles(o) {
  const g = o.geometry, key = v => [...g.pos.subarray(3 * v, 3 * v + 3), ...(g.nrm ? g.nrm.subarray(3 * v, 3 * v + 3) : []), ...(g.uv ? g.uv.subarray(2 * v, 2 * v + 2) : []), ...(g.uv1 ? g.uv1.subarray(2 * v, 2 * v + 2) : []),
    ...(g.col ? g.col.subarray(4 * v, 4 * v + 4) : []), ...g.skinI.subarray(4 * v, 4 * v + 4), ...g.skinW.subarray(4 * v, 4 * v + 4)].join();
  const K = Array.from({ length: g.pos.length / 3 }, (_, v) => key(v)), out = [];
  for (let t = 0; t < g.index.length; t += 3) {
    const [a, b, c] = [g.index[t], g.index[t + 1], g.index[t + 2]];
    if (K[a] === K[b] || K[b] === K[c] || K[a] === K[c]) continue;       // no area: such a triangle draws nothing
    const k = [K[a], K[b], K[c]], i = k[0] <= k[1] && k[0] <= k[2] ? 0 : k[1] <= k[2] ? 1 : 2;
    out.push(k[i] + '|' + k[(i + 1) % 3] + '|' + k[(i + 2) % 3]);
  }
  return out.sort();
}
const same = (a, b) => a.length === b.length && a.every((x, i) => x === b[i]);

let models = 0, parts = 0, was = 0, now = 0, prim0 = 0, prim1 = 0, ms = 0;
const seen = new Set();
for (const pl of readdirSync(plRoot).sort()) {
  if (only.length && !only.includes(pl)) continue;
  for (const f of readdirSync(path.join(plRoot, pl))) {
    if (!f.endsWith('.arc')) continue;
    const arc = Arc.parse(new Uint8Array(readFileSync(path.join(plRoot, pl, f))));
    for (const m of arc.members) {
      if (m.type !== TYPES.RMD || seen.has(m.name + m.size)) continue;
      seen.add(m.name + m.size); models++;
      const what = `${f} ${m.short}`, orig = parseRmd(m.data), doc = readModel(m.data), E = new MeshEdit(doc), t0 = performance.now();
      // the matrix list of the game's own parts is what readMesh finds
      doc.objects.forEach((o, k) => { const x = E.mesh(k), ids = x.multi ? [...new Set(x.mtx)].sort((a, b) => a - b) : []; ok(same([...o.mtx], ids), `${what} ${o.name}: matrix list`); prim0 += o.prim.length; });
      doc.objects.forEach((o, k) => E.touch(E.mesh(k)));
      E.finish();
      const bytes = writeModel(doc); ms += performance.now() - t0;
      const back = parseRmd(bytes), errs = [];
      was += m.data.length; now += bytes.length;
      checkRmd(bytes, (l, c, t) => { if (l !== 'info') errs.push(`${c} ${t}`); });
      const base = []; checkRmd(m.data, (l, c, t) => { if (l !== 'info') base.push(`${c} ${t}`); });
      ok(errs.length <= base.length, `${what}: checkRmd ${errs.join('; ')}`);
      orig.objects.forEach(o => { const b = back.objects.find(x => x.name === o.name); parts++; ok(b && same(triangles(o), triangles(b)), `${what} ${o.name}: decodes the same`); });
      doc.objects.forEach((o, k) => { const s = E.mesh(k).stats; prim1 += o.prim.length; ok(s.slotsMax <= 10, `${what} ${o.name}: ${s.slotsMax} matrices in a batch`); });
      // one part alone: the others keep their display lists byte for byte
      if (doc.objects.length > 1) {
        const d2 = readModel(m.data), E2 = new MeshEdit(d2), before = d2.objects.map(o => o.prim), k = models % d2.objects.length;
        E2.touch(E2.mesh(k)); E2.finish();
        ok(d2.objects.every((o, i) => i === k || equalBytes(o.prim, before[i])), `${what}: other parts' display lists unchanged`);
        const b2 = parseRmd(writeModel(d2));
        ok(orig.objects.every(o => same(triangles(o), triangles(b2.objects.find(x => x.name === o.name)))), `${what}: one part written, all decode the same`);
      }
    }
  }
}
console.log(`${models} models, ${parts} parts: ${(was / 1048576).toFixed(1)} MB -> ${(now / 1048576).toFixed(1)} MB, display lists ${(prim0 / 1048576).toFixed(1)} -> ${(prim1 / 1048576).toFixed(1)} MB, ${(ms / models).toFixed(0)} ms per model`);
console.log(`${checks} checks, ${fails} failed`);
process.exit(fails ? 1 : 0);
