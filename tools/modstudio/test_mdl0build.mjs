// Offline checks of the 3D edits (js/mdl0build.js) on the game's models (nothing written unless --out DIR):
//   node tools/modstudio/test_mdl0build.mjs <extracted disc files/ root> [--out DIR]
// 1. a rigid box on a head joint of every Kostum 1 / 2 model: the new object decodes (rmd.js) to the same model-space
//    positions (quantisation only), every old object is unchanged, the box follows its joint only;
// 2. a skinned tube across two joints (envelopes): decoded skin weights match the input (to 1/100), batches <= 10;
// 3. hide / remove a part: draws and indices stay consistent, the rest decodes the same;
// 4. a material clone without env map: 2 TEV stages, colour texture x light.
import { readFileSync, writeFileSync, mkdirSync, readdirSync } from 'node:fs';
import path from 'node:path';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { parseRmd } from '../../docs/modstudio/js/rmd.js';
import { readModel, writeModel } from '../../docs/modstudio/js/mdl0doc.js';
import { addMesh, cloneMaterial, boneTable, hideObject, removeObject, readDraws, colourLayer, vertexColourLit } from '../../docs/modstudio/js/mdl0build.js';

const args = process.argv.slice(2);
const root = args[0], out = args.includes('--out') ? args[args.indexOf('--out') + 1] : null;
const plRoot = path.join(root, 'nativeWii', 'rom', 'player');
let fails = 0, checks = 0;
const ok = (c, what) => { checks++; if (!c) { fails++; console.log('FAIL ' + what); } };

export function box(cx, cy, cz, sx, sy, sz) {
  const P = [], N = [], U = [], I = [];
  const faces = [[[1, 0, 0], [0, 1, 0], [0, 0, 1]], [[-1, 0, 0], [0, 1, 0], [0, 0, -1]], [[0, 1, 0], [0, 0, 1], [1, 0, 0]],
    [[0, -1, 0], [0, 0, -1], [1, 0, 0]], [[0, 0, 1], [1, 0, 0], [0, 1, 0]], [[0, 0, -1], [-1, 0, 0], [0, 1, 0]]];
  for (const [n, u, v] of faces) {
    const b = P.length / 3;
    for (const [a, c] of [[-1, -1], [1, -1], [1, 1], [-1, 1]]) {
      P.push(cx + (n[0] + a * u[0] + c * v[0]) * sx, cy + (n[1] + a * u[1] + c * v[1]) * sy, cz + (n[2] + a * u[2] + c * v[2]) * sz);
      N.push(...n); U.push((a + 1) / 2, (1 - c) / 2);
    }
    // counter-clockwise seen from outside (n = u x v)
    I.push(b, b + 1, b + 2, b, b + 2, b + 3);
  }
  return { pos: new Float32Array(P), nrm: new Float32Array(N), uv: new Float32Array(U), index: new Uint32Array(I) };
}
function tube(a, b, r, seg = 8, rings = 6) {
  const P = [], N = [], U = [], I = [], t = [];
  for (let i = 0; i <= rings; i++) {
    const f = i / rings, c = [0, 1, 2].map(k => a[k] + (b[k] - a[k]) * f);
    for (let s = 0; s < seg; s++) {
      const ang = 2 * Math.PI * s / seg, nx = Math.cos(ang), nz = Math.sin(ang);
      P.push(c[0] + nx * r, c[1], c[2] + nz * r); N.push(nx, 0, nz); U.push(s / seg, f); t.push(f);
    }
  }
  for (let i = 0; i < rings; i++) for (let s = 0; s < seg; s++) {
    const p = i * seg + s, q = i * seg + (s + 1) % seg;
    I.push(p, q + seg, q, p, p + seg, q + seg);
  }
  return { pos: new Float32Array(P), nrm: new Float32Array(N), uv: new Float32Array(U), index: new Uint32Array(I), t };
}
const headBone = bones => {
  const cands = bones.filter(b => /^(body|head|kubi|face)_j/i.test(b.name));
  return (cands.length ? cands : bones).reduce((m, b) => (b.bind[7] > m.bind[7] ? b : m));
};
function sameObjects(a, b, skip = new Set()) {
  for (const o of a.objects) {
    if (skip.has(o.name)) continue;
    const q = b.objects.find(x => x.name === o.name);
    if (!q) return 'missing ' + o.name;
    for (const k of ['pos', 'nrm', 'uv', 'skinI', 'skinW', 'index']) {
      const x = o.geometry[k], y = q.geometry[k];
      if (!x !== !y || (x && (x.length !== y.length || x.some((v, j) => v !== y[j])))) return o.name + ' ' + k;
    }
  }
  return null;
}

const files = [];
for (const pl of readdirSync(plRoot).sort()) for (const f of [`${pl}_model.arc`, `${pl}_model_2p.arc`]) { try { readFileSync(path.join(plRoot, pl, f), { flag: 'r' }); files.push([pl, f]); } catch { /* single costume */ } }
let built = 0;
for (const [pl, f] of files) {
  const arc = Arc.parse(new Uint8Array(readFileSync(path.join(plRoot, pl, f))));
  const rm = arc.members.find(m => m.type === TYPES.RMD && !/^wp/.test(m.short));
  if (!rm) continue;
  const orig = parseRmd(rm.data);
  if (orig.wrapper.joints < 10) continue;
  // ---- 1. rigid box on the head + 4. material clone without env
  const doc = readModel(rm.data), bones = boneTable(doc), hb = headBone(bones);
  const draws = readDraws(doc);
  const mi = doc.materials.findIndex(m => draws.some(d => d.mat === be32i(m.raw, 0x0C)));
  const colour = doc.materials[mi].layers[colourLayer(doc, mi)].tex;
  const cm = cloneMaterial(doc, mi, { name: 'acc_test', tex: colour, noEnv: true });
  ok(doc.materials[cm].raw[0x16] === 2, `${f}: clone has 2 TEV stages`);
  // every drawn material: the colour layer is the _BM when the material has one (not the _MM shine mask), and a clone
  // without env map names its texture map in the slot of the coordinate its stage samples (ResTev +0x10, by texcoord:
  // the game scales that coordinate by that map's size; a wrong slot = the Kasuga bunny suit sampled at UV / 2)
  const dm = readModel(rm.data), dr2 = readDraws(dm);
  dm.materials.slice().forEach((m2, i2) => {
    if (!dr2.some(d => d.mat === be32i(m2.raw, 0x0C)) || !m2.layers.length || m2.shader < 0) return;
    const cl = colourLayer(dm, i2);
    if (m2.layers.some(L => /_BM\d*$/i.test(L.tex))) ok(/_BM\d*$/i.test(m2.layers[cl].tex), `${f} ${m2.name}: colour layer ${m2.layers[cl].tex} is a _BM`);
    const c2 = cloneMaterial(dm, i2, { name: m2.name + '_t', tex: m2.layers[cl].tex, noEnv: true }), sh = dm.shaders[dm.materials[c2].shader].raw;
    let o28 = -1;
    for (let p = 0x20; p + 5 <= sh.length; p++) if (sh[p] === 0x61 && sh[p + 1] === 0x28) { o28 = (sh[p + 2] << 16) | (sh[p + 3] << 8) | sh[p + 4]; break; }
    const map = o28 & 7, coord = (o28 >> 3) & 7, want = Array.from({ length: 8 }, (_, k) => (k === coord ? map : 0xFF));
    ok(o28 >= 0 && want.every((v, k) => sh[0x10 + k] === v), `${f} ${m2.name}: clone texcoord ${coord} -> map ${map} (${[...sh.slice(0x10, 0x18)]})`);
  });
  const hx = hb.bind[3], hy = hb.bind[7], hz = hb.bind[11];
  const bx = box(hx, hy + 22, hz, 9, 4, 9);
  const rep = addMesh(doc, { ...bx, bone: hb.i }, { name: 'hat_test', material: cm, cloneOf: mi });
  // ---- 2. skinned tube from the head bone down to its parent
  const par = bones[hb.parent >= 0 ? hb.parent : 0];
  const tb = tube([par.bind[3] + 14, par.bind[7], par.bind[11]], [hx + 14, hy, hz], 2.5);
  const J = new Uint16Array(tb.t.length * 4), W = new Float32Array(tb.t.length * 4);
  tb.t.forEach((t, v) => { J[4 * v] = par.i; J[4 * v + 1] = hb.i; W[4 * v] = 1 - t; W[4 * v + 1] = t; });
  const rep2 = addMesh(doc, { ...tb, joints: J, weights: W }, { name: 'tube_test', material: cm, cloneOf: mi });
  ok(rep2.slotsMax <= 10, `${f}: tube batches use <= 10 matrices (${rep2.slotsMax})`);
  const bytes = writeModel(doc), back = parseRmd(bytes);
  ok(!sameObjects(orig, back), `${f}: old objects unchanged (${sameObjects(orig, back)})`);
  const hat = back.objects.find(o => o.name === 'hat_test');
  ok(hat && hat.tris === 12, `${f}: hat has 12 triangles`);
  // a material lit by the vertex colour gets white vertex colours for a mesh without any (the box has none)
  if (hat) ok(!vertexColourLit(doc, cm) || (hat.geometry.col && hat.geometry.col.every(v => v === 1)), `${f}: hat has white vertex colours (${doc.materials[cm].name} lit by vertex colour)`);
  if (hat) {
    // every input corner is found among the decoded positions (quantisation <= 1/128 cm), all on the head bone
    const g = hat.geometry;
    let worst = 0;
    for (let i = 0; i < bx.pos.length; i += 3) {
      let best = 1e9;
      for (let j = 0; j < g.pos.length; j += 3) best = Math.min(best, Math.hypot(g.pos[j] - bx.pos[i], g.pos[j + 1] - bx.pos[i + 1], g.pos[j + 2] - bx.pos[i + 2]));
      worst = Math.max(worst, best);
    }
    const hbIndex = back.bones.findIndex(b => b.name === hb.name);
    ok(worst < 0.05, `${f}: hat positions back within 0.05 (${worst.toFixed(4)})`);
    ok([...Array(g.skinI.length / 4).keys()].every(v => g.skinI[4 * v] === hbIndex && g.skinW[4 * v] === 1), `${f}: hat on ${hb.name} only`);
    // winding: decoded faces (three.js order) face outwards like the input
    let out = 0;
    for (let t = 0; t < g.index.length; t += 3) {
      const [a, b, c] = [g.index[t], g.index[t + 1], g.index[t + 2]].map(v => [g.pos[3 * v], g.pos[3 * v + 1], g.pos[3 * v + 2]]);
      const n = cross(sub(b, a), sub(c, a)), ctr = [(a[0] + b[0] + c[0]) / 3 - hx, (a[1] + b[1] + c[1]) / 3 - hy - 22, (a[2] + b[2] + c[2]) / 3 - hz];
      if (dot(n, ctr) > 0) out++;
    }
    ok(out === 12, `${f}: hat faces wound outwards (${out}/12)`);
  }
  const tube2 = back.objects.find(o => o.name === 'tube_test');
  if (tube2) {
    const g = tube2.geometry, pi = back.bones.findIndex(b => b.name === par.name), hi = back.bones.findIndex(b => b.name === hb.name);
    let worst = 0;
    for (let v = 0; v < g.pos.length / 3; v++) {
      // find the input vertex
      let best = -1, bd = 1e9;
      for (let u = 0; u < tb.t.length; u++) { const d = Math.hypot(g.pos[3 * v] - tb.pos[3 * u], g.pos[3 * v + 1] - tb.pos[3 * u + 1], g.pos[3 * v + 2] - tb.pos[3 * u + 2]); if (d < bd) { bd = d; best = u; } }
      const want = new Map([[pi, 1 - tb.t[best]], [hi, tb.t[best]]]);
      for (let k = 0; k < 4; k++) if (g.skinW[4 * v + k] > 0) worst = Math.max(worst, Math.abs(g.skinW[4 * v + k] - (want.get(g.skinI[4 * v + k]) || 0)));
    }
    ok(worst <= 0.006, `${f}: tube weights back to 1/100 (${worst.toFixed(4)})`);
  } else ok(false, `${f}: tube decoded`);
  // ---- 3. hide and remove the hat again
  const d2 = readModel(bytes);
  const hk = d2.objects.findIndex(o => o.name === 'hat_test');
  hideObject(d2, hk);
  const hid = parseRmd(writeModel(d2));
  ok(!hid.draws.some(d => d.obj === hid.objects.find(o => o.name === 'hat_test').index), `${f}: hidden hat has no draw`);
  removeObject(d2, hk);
  const rem = parseRmd(writeModel(d2));
  ok(!rem.objects.some(o => o.name === 'hat_test') && !sameObjects(back, rem, new Set(['hat_test'])), `${f}: hat removed, the rest the same`);
  ok(rem.draws.every(d => rem.objects.some(o => o.index === d.obj)) && rem.objects.every((o, i) => o.index === i), `${f}: draws / indices consistent after remove`);
  if (out && built < 4) { mkdirSync(out, { recursive: true }); writeFileSync(path.join(out, rm.short + '_test.rmd'), bytes); built++; }
  if (pl === 'pl008') console.log(`${f}: head ${hb.name}; hat ${rep.tris} tris; tube ${rep2.tris} tris, ${rep2.batches} batches, ${rep2.envelopesNew} new envelopes, numViewMtx ${rep2.numViewMtx}; ${bytes.length - rm.data.length} bytes more`);
}
function be32i(b, o) { return ((b[o] << 24) | (b[o + 1] << 16) | (b[o + 2] << 8) | b[o + 3]) >>> 0; }
function sub(a, b) { return [a[0] - b[0], a[1] - b[1], a[2] - b[2]]; }
function cross(a, b) { return [a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]]; }
function dot(a, b) { return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]; }
console.log(`${checks} checks, ${fails} failed`);
process.exit(fails ? 1 : 0);
