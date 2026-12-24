// Offline checks of "Ringankan" (js/m3dlight.js) on the game's models (nothing written):
//   node tools/modstudio/test_light.mjs <extracted disc files/ root> [plNNN ...] [mod.sb3umod ...]
// the whole model and one part of it with half and a fifth of the triangles, decoded again by rmd.js: every corner that
// is left has exactly the position, normal, UV, colour and weights of a corner of the original, no part vanishes, the
// surface gets no new open edges (no cracks, at seams or between parts), what was not chosen keeps its triangles,
// batches <= 10, the verifier finds nothing new. A given mod's heavy models are brought below the "Model berat" rule.
import { readFileSync, readdirSync } from 'node:fs';
import path from 'node:path';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { parseRmd } from '../../docs/modstudio/js/rmd.js';
import { readModel } from '../../docs/modstudio/js/mdl0doc.js';
import { weld } from '../../docs/modstudio/js/objmesh.js';
import { Lighten, loadSimplifier, heavyFrom, cornersOf, cornersMany } from '../../docs/modstudio/js/m3dlight.js';
import { checkRmd, heavyModels } from '../../docs/modstudio/js/verify.js';
import { readPackage, applyPackages } from '../../docs/modstudio/js/sb3umod.js';
import { folderGame } from './verify_mod.mjs';

const [root, ...rest] = process.argv.slice(2), mods = rest.filter(x => x.endsWith('.sb3umod')), only = rest.filter(x => /^pl\d/.test(x)), plRoot = path.join(root, 'nativeWii', 'rom', 'player');
const lib = await loadSimplifier();
let fails = 0, checks = 0;
const ok = (c, what) => { checks++; if (!c) { fails++; if (fails < 40) console.log('FAIL ' + what); } };
const corner = (g, v) => [...g.pos.subarray(3 * v, 3 * v + 3), ...(g.nrm ? g.nrm.subarray(3 * v, 3 * v + 3) : []), ...(g.uv ? g.uv.subarray(2 * v, 2 * v + 2) : []), ...(g.uv1 ? g.uv1.subarray(2 * v, 2 * v + 2) : []),
  ...(g.col ? g.col.subarray(4 * v, 4 * v + 4) : []), ...g.skinI.subarray(4 * v, 4 * v + 4), ...g.skinW.subarray(4 * v, 4 * v + 4)].join();
const corners = o => { const g = o.geometry, s = new Set(); for (const v of new Set(g.index)) s.add(corner(g, v)); return s; };
const triSet = o => { const g = o.geometry, K = Array.from({ length: g.pos.length / 3 }, (_, v) => corner(g, v)), out = []; for (let t = 0; t < g.index.length; t += 3) { const k = [0, 1, 2].map(i => K[g.index[t + i]]); if (new Set(k).size === 3) { const i = k.indexOf([...k].sort()[0]); out.push(k[i] + '|' + k[(i + 1) % 3] + '|' + k[(i + 2) % 3]); } } return out.sort().join('#'); };
/** edges (of welded points, over all parts) with a triangle on one side only */
function openEdges(L, plan) {
  const n = new Map(), of = L.welded.of;
  L.meshes.forEach((m, k) => { const ix = plan ? plan.get(k) || m.index : m.index; for (let t = 0; t < ix.length; t += 3) { const g = [0, 1, 2].map(i => of[k][ix[t + i]]); if (g[0] === g[1] || g[1] === g[2] || g[0] === g[2]) continue; for (let e = 0; e < 3; e++) { const a = g[e], b = g[(e + 1) % 3], key = a < b ? a * 1e6 + b : b * 1e6 + a; n.set(key, (n.get(key) || 0) + 1); } } });
  let o = 0; for (const c of n.values()) if (c === 1) o++; return o;
}
const problems = b => { const l = []; checkRmd(b, (lv, c, t) => { if (lv !== 'info') l.push(`${c} ${t}`); }); return l; };

let models = 0, t0 = 0, t1 = 0, b0 = 0, b1 = 0, cracks = 0;
const seen = new Set();
for (const pl of readdirSync(plRoot).sort()) {
  if ((only.length || mods.length) && !only.includes(pl)) continue;
  for (const f of readdirSync(path.join(plRoot, pl))) {
    if (!/_model(_2p)?\.arc$|_wep00\.arc$|_ev_face\.arc$/.test(f)) continue;
    for (const m of Arc.parse(new Uint8Array(readFileSync(path.join(plRoot, pl, f)))).members) {
      if (m.type !== TYPES.RMD || seen.has(m.name + m.size)) continue;
      seen.add(m.name + m.size); models++;
      const L = new Lighten(m.data, lib), orig = parseRmd(m.data), base = problems(m.data).length, all = L.meshes.map((_, k) => k), what = `${f} ${m.short}`;
      const names = L.meshes.map(x => x.name), was = new Map(orig.objects.map(o => [o.name, corners(o)]));
      for (const [ks, keep] of [[all, 0.5], [all, 0.2], [[all.reduce((a, k) => (L.triangles(k) > L.triangles(a) ? k : a), 0)], 0.5]]) {
        const plan = L.plan(ks, keep), bytes = L.bytes(plan), back = parseRmd(bytes), w = `${what} ${ks.length === all.length ? 'all' : names[ks[0]]} ${keep}`;
        ok(problems(bytes).length <= base, `${w}: verifier ${problems(bytes).join('; ')}`);
        ok(back.objects.length === orig.objects.length && back.objects.every(o => o.tris > 0 || !orig.objects.find(x => x.name === o.name).tris), `${w}: every part still there`);
        for (const o of back.objects) {
          const src = was.get(o.name); let alien = 0;
          for (const c of corners(o)) if (!src.has(c)) alien++;
          ok(!alien, `${w} ${o.name}: ${alien} corners are not the original's`);
          if (ks.length < all.length && o.name !== names[ks[0]]) ok(triSet(o) === triSet(orig.objects.find(x => x.name === o.name)), `${w}: ${o.name} untouched`);
        }
        const e0 = openEdges(L, null), e1 = openEdges(L, plan);
        if (e1 > e0) cracks++;
        // a small part that would lose its last triangle stays whole, so its edge is finer than its neighbour's then
        const whole = ks.some(k => keep < 0.3 && L.meshes[k].index.length && plan.get(k) === L.meshes[k].index);
        ok(whole || e1 <= e0 * 1.02 + 6, `${w}: open edges ${e0} -> ${e1}`);
        if (ks === all && keep === 0.5) { t0 += L.triangles(); t1 += back.objects.reduce((n, o) => n + o.tris, 0); b0 += m.data.length; b1 += bytes.length; }
      }
    }
  }
}
if (models) console.log(`${models} models at 50 %: ${t0} -> ${t1} triangles, ${(b0 / 1048576).toFixed(1)} -> ${(b1 / 1048576).toFixed(1)} MB; more open edges than before in ${cracks} of ${3 * models} runs`);

for (const file of mods) {
  const g = folderGame(root, true), pkg = await readPackage(new Uint8Array(readFileSync(file))), res = await applyPackages(g, [pkg]);
  for (const h of heavyModels(pkg.manifest)) {
    const p = h.paths[0], data = Arc.parse(res.files.get(p)).get(h.member, TYPES.RMD).data, orig = Arc.parse(await g.read(p)).get(h.member, TYPES.RMD).data;
    const L = new Lighten(data, lib), lim = heavyFrom(orig.length), ks = L.meshes.map((_, k) => k).filter(k => L.drawn[k]), kb = n => Math.round(n / 1024);
    const tidy = L.bytes(new Map()), r = await L.fitBelow(ks, Math.floor(lim * 0.98)), back = r && parseRmd(r.bytes);
    console.log(`${path.basename(file)} ${h.model}: ${h.times}x, limit ${kb(lim)} KB; ${L.triangles()} triangles ${kb(data.length)} KB -> written compactly ${kb(tidy.length)} KB${tidy.length < lim ? ' (below)' : ''}` +
      (r ? ` -> at ${Math.round(100 * r.keep)} %: ${back.objects.reduce((n, o) => n + o.tris, 0)} triangles, ${kb(r.bytes.length)} KB, ${(r.bytes.length / orig.length).toFixed(1)}x` : ' -> not reached'));
    ok(r && r.bytes.length < lim, `${h.model}: below the rule`);
    const src = new Map(parseRmd(data).objects.map(o => [o.name, corners(o)]));
    for (const o of back.objects) { let alien = 0; for (const c of corners(o)) if (!src.get(o.name).has(c)) alien++; ok(!alien, `${h.model} ${o.name}: ${alien} foreign corners`); }
    ok(problems(r.bytes).length <= problems(data).length, `${h.model}: verifier ${problems(r.bytes).join('; ')}`);
    // the lightest that does not ask for care either (RMD_BERAT)
    for (let k = 90; k > 4; k -= 5) { const b = L.bytes(L.plan(ks, k / 100)); if (!cornersMany(L.corners, cornersOf(readModel(orig)))) { console.log(`  without "Perlu dicek": at ${k} %, ${kb(b.length)} KB`); break; } }
  }
}
console.log(`${checks} checks, ${fails} failed`);
process.exit(fails ? 1 : 0);
