// An own character and an own weapon for the character creator's tests and pictures, drawn here from nothing: a wooden
// training doll in a blue coat, and a big mallet. Of the player's disc only the bones' names and places are read.
//   node tools/modstudio/ownmodel.mjs <extracted disc files/ root> <out dir> [base]     writes doll.glb, doll_fine.glb, mallet.glb
// doll.glb hangs on the general's skeleton as a model from Blender does; doll_fine.glb is the same with far too many triangles.
import { readFileSync, writeFileSync, mkdirSync } from 'node:fs';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { parseRmd } from '../../docs/modstudio/js/rmd.js';
import { glb, texture } from './glbkit.mjs';

const M = 0.01, mix = (a, b, t) => a.map((v, i) => v + (b[i] - v) * t);
class Mesh {
  constructor(name, material, joints) { Object.assign(this, { name, material, all: joints, pos: [], nrm: [], uv: [], index: [], joints: [], weights: [] }); }
  point(p, n, uv, w) {
    const l = Math.hypot(...n) || 1;
    this.pos.push(...p.map(v => v * M)); this.nrm.push(...n.map(v => v / l)); this.uv.push(...uv);
    for (let k = 0; k < 4; k++) { this.joints.push(w[k] ? this.all.indexOf(w[k][0]) : 0); this.weights.push(w[k] ? w[k][1] : 0); }
    return this.pos.length / 3 - 1;
  }
  /** rings {c: centre, u, v: half axes, w: [[bone, weight]], t: 0..1 down the picture} joined by a skin; ends closed */
  loft(rings, sides, [u0, v0, u1, v1], caps = true) {
    const at = rings.map((r, i) => Array.from({ length: sides + 1 }, (_, s) => {
      const a = 2 * Math.PI * s / sides, c = Math.cos(a), d = Math.sin(a), off = [0, 1, 2].map(k => r.u[k] * c + r.v[k] * d);
      const p = rings[Math.max(0, i - 1)], q = rings[Math.min(rings.length - 1, i + 1)], grow = Math.hypot(...p.u) - Math.hypot(...q.u), along = q.c.map((x, k) => x - p.c[k]), l = Math.hypot(...along) || 1;
      const nu = Math.hypot(...r.u) || 1, nv = Math.hypot(...r.v) || 1, n = [0, 1, 2].map(k => r.u[k] / (nu * nu) * c + r.v[k] / (nv * nv) * d), nl = Math.hypot(...n) || 1;
      return this.point(r.c.map((x, k) => x + off[k]), n.map((x, k) => x / nl + along[k] / l * grow / l), [u0 + (u1 - u0) * s / sides, v0 + (v1 - v0) * r.t], r.w);
    }));
    const flip = (() => { const a = rings[0], b = rings[rings.length - 1], z = b.c.map((x, k) => x - a.c[k]), c = [a.u[1] * a.v[2] - a.u[2] * a.v[1], a.u[2] * a.v[0] - a.u[0] * a.v[2], a.u[0] * a.v[1] - a.u[1] * a.v[0]]; return c[0] * z[0] + c[1] * z[1] + c[2] * z[2] < 0; })();
    const tri = (a, b, c) => this.index.push(...(flip ? [a, c, b] : [a, b, c]));
    for (let i = 0; i + 1 < rings.length; i++) for (let s = 0; s < sides; s++) { const a = at[i][s], b = at[i][s + 1], c = at[i + 1][s], d = at[i + 1][s + 1]; tri(a, b, d); tri(a, d, c); }
    if (caps) for (const [i, up] of [[0, -1], [rings.length - 1, 1]]) {
      const r = rings[i], q = rings[i ? i - 1 : 1], n = r.c.map((x, k) => x - q.c[k]), m = this.point(r.c, n, [(u0 + u1) / 2, v0 + (v1 - v0) * r.t], r.w);
      const e = Array.from({ length: sides + 1 }, (_, s) => { const a = 2 * Math.PI * s / sides; return this.point(r.c.map((x, k) => x + r.u[k] * Math.cos(a) + r.v[k] * Math.sin(a)), n, [u0 + (u1 - u0) * s / sides, v0 + (v1 - v0) * r.t], r.w); });
      for (let s = 0; s < sides; s++) if (up > 0) tri(m, e[s], e[s + 1]); else tri(m, e[s + 1], e[s]);
    }
  }
}

/** model: parseRmd() of the general (bones only). fine: how many times more rings and sides */
export function doll(model, { fine = 1 } = {}) {
  const bone = n => { const b = model.bones.find(x => x.name === n); if (!b) throw new Error('no bone ' + n); return [b.bind[3], b.bind[7], b.bind[11]]; };
  const J = model.bones.map(b => b.name), sides = 12 * fine, X = [1, 0, 0], Z = [0, 0, 1], sc = (v, k) => v.map(x => x * k);
  const cloth = new Mesh('mantel', 0, J), wood = new Mesh('kayu', 0, J), belt = new Mesh('sabuk', 1, J);
  const [hip, chest, neck, head] = ['body_j000', 'body_j002', 'body_j003', 'body_j004'].map(bone);
  const more = rings => rings.flatMap((r, i) => { const n = rings[i + 1]; if (!n) return [r]; return Array.from({ length: fine * 2 }, (_, k) => { const t = k / (fine * 2), w = new Map(r.w.map(([b, x]) => [b, x * (1 - t)])); for (const [b, x] of n.w) w.set(b, (w.get(b) || 0) + x * t); return { c: mix(r.c, n.c, t), u: mix(r.u, n.u, t), v: mix(r.v, n.v, t), t: r.t + (n.t - r.t) * t, w: [...w].filter(x => x[1] > 0).sort((a, b) => b[1] - a[1]).slice(0, 4) }; }); });
  const ring = (c, rx, rz, t, w) => ({ c, u: sc(X, rx), v: sc(Z, rz), t, w });
  // the body from the neck to the hips, then the coat's skirt down to the shins
  cloth.loft(more([ring([0, neck[1] - 1, neck[2]], 6, 6, 0, [['body_j003', 0.5], ['body_j002', 0.5]]), ring([0, neck[1] - 6, chest[2]], 17, 10, 0.1, [['body_j002', 1]]), ring([0, chest[1] + 4, chest[2]], 18, 12, 0.25, [['body_j002', 1]]),
    ring([0, hip[1] + 6, hip[2]], 13, 10, 0.45, [['body_j001', 1]]), ring([0, hip[1] - 6, hip[2]], 17, 13, 0.55, [['body_j013', 1]]), ring([0, hip[1] - 30, hip[2]], 22, 17, 0.75, [['body_j013', 0.6], ['body_j014', 0.2], ['body_j017', 0.2]]),
    ring([0, 48, hip[2]], 25, 20, 1, [['body_j013', 0.5], ['body_j014', 0.25], ['body_j017', 0.25]])]), sides * 2, [0, 0, 0.5, 1]);
  belt.loft(more([ring([0, hip[1] + 9, hip[2]], 14, 11, 0, [['body_j001', 1]]), ring([0, hip[1] + 3, hip[2]], 14.5, 11.5, 1, [['body_j001', 0.5], ['body_j013', 0.5]])]), sides * 2, [0, 0, 1, 1]);
  for (const [s, up, lo, hand, leg, shin, foot] of [[-1, 'body_j006', 'body_j007', 'body_j008', 'body_j014', 'body_j015', 'body_j016'], [1, 'body_j010', 'body_j011', 'body_j012', 'body_j017', 'body_j018', 'body_j019']]) {
    const a = bone(up), b = bone(lo), c = bone(hand), Y = [0, 1, 0], arm = (p, r, t, w) => ({ c: p, u: sc(Y, r), v: sc(Z, r), t, w });
    cloth.loft(more([arm([a[0] - s * 3, a[1], a[2]], 8, 0, [['body_j002', 0.5], [up, 0.5]]), arm(mix(a, b, 0.3), 7.5, 0.3, [[up, 1]]), arm(b, 7, 0.6, [[up, 0.5], [lo, 0.5]]), arm(mix(b, c, 0.75), 10, 1, [[lo, 1]])]), sides, [0.5, 0, 0.75, 1]);
    const w = (p, r, t, q) => ({ c: p, u: sc(Y, r), v: sc(Z, r), t, w: q }), tip = [c[0] + s * 17, c[1], c[2]];
    wood.loft(more([w(mix(b, c, 0.6), 4, 0, [[lo, 1]]), w(c, 3.6, 0.3, [[lo, 0.5], [hand, 0.5]]), w(mix(c, tip, 0.25), 5, 0.5, [[hand, 1]]), w(mix(c, tip, 0.8), 5, 0.8, [[hand, 1]]), w(tip, 2, 1, [[hand, 1]])]), sides, [0.75, 0.5, 1, 1]);
    const k = bone(shin), f = bone(foot);
    wood.loft(more([ring(bone(leg), 9, 9, 0, [[leg, 1]]), ring(k, 6.5, 6.5, 0.5, [[leg, 0.5], [shin, 0.5]]), ring(mix(k, f, 0.5), 6.5, 7, 0.7, [[shin, 1]]), ring(f, 4.5, 5, 0.9, [[shin, 0.5], [foot, 0.5]]), ring([f[0], 1, f[2] + 4], 5, 11, 1, [[foot, 1]])]), sides, [0.75, 0.5, 1, 1]);
  }
  wood.loft(more([ring([0, neck[1] - 4, neck[2]], 4.5, 4.5, 0, [['body_j003', 1]]), ring(head, 4.5, 4.5, 1, [['body_j003', 0.5], ['body_j004', 0.5]])]), sides, [0.75, 0.5, 1, 0.6], false);
  // an egg with a drawn face, and a straw hat
  const c = [0, head[1] + 12, head[2] + 1], egg = Array.from({ length: 9 }, (_, i) => { const a = Math.PI * i / 8, r = Math.sin(a); return ring([0, c[1] + 13 * Math.cos(a), c[2]], Math.max(0.05, 9.5 * r), Math.max(0.05, 10.5 * r), i / 8, [['body_j004', 1]]); });
  wood.loft(more(egg), sides * 2, [0.5, 0, 1, 0.5], false);
  wood.loft(more([ring([0, c[1] + 19, c[2]], 1, 1, 0, [['body_j004', 1]]), ring([0, c[1] + 10, c[2]], 16, 16, 0.6, [['body_j004', 1]]), ring([0, c[1] + 5, c[2]], 25, 25, 1, [['body_j004', 1]]), ring([0, c[1] + 6.5, c[2]], 22, 22, 0.9, [['body_j004', 1]]), ring([0, c[1] + 11, c[2]], 9, 9, 0.7, [['body_j004', 1]])]), sides * 2, [0.5, 0.52, 0.74, 0.98], false);
  const skinned = [cloth, wood, belt].map(x => ({ ...x, skinned: true })), parent = model.bones.map(b => b.parent);
  // the bones as Blender writes them: each at its place relative to the one above
  const nodes = model.bones.map((b, i) => { const p = parent[i] >= 0 ? model.bones[parent[i]].bind : null, rel = [3, 7, 11].map(k => (b.bind[k] - (p ? p[k] : 0)) * M), kids = model.bones.map((x, k) => (x.parent === i ? k : -1)).filter(k => k >= 0); return { name: b.name, translation: rel, ...(kids.length ? { children: kids } : {}) }; });
  skinned.forEach((m, i) => nodes.push({ name: m.name, mesh: i, skin: 0 }));
  const ibm = model.bones.flatMap(b => [1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, -b.bind[3] * M, -b.bind[7] * M, -b.bind[11] * M, 1]);
  return glb({ nodes, meshes: skinned, skins: [{ joints: model.bones.map((_, i) => i), ibm }], textures: [{ name: 'boneka', ...dollPicture() }, { name: 'sabuk', colour: [0.6, 0.06, 0.05, 1] }] });
}
/** 512 x 512: left half the coat's body; right half: sleeves, face, hat, wood */
function dollPicture() {
  const grain = (u, v) => 0.86 + 0.1 * Math.sin(v * 90 + 5 * Math.sin(u * 13)) + 0.04 * Math.sin(v * 310), rgb = (c, k) => [...c.map(x => Math.max(0, Math.min(255, Math.round(x * k)))), 255];
  return texture(512, 512, (u, v) => {
    if (u < 0.5) {                                                                        // the coat: waves at the hem, a white seam in front
      const s = u * 2, front = Math.abs(s - 0.25) < 0.012, hem = v > 0.92, wave = v > 0.8 && Math.sin((v - 0.8) * 60 + 2 * Math.sin(s * 40)) > 0.6;
      return front || hem ? rgb([225, 215, 190], 1) : wave ? rgb([120, 170, 205], 1) : rgb([38, 78, 128], 0.9 + 0.1 * Math.sin(s * 180));
    }
    if (u < 0.75 && v >= 0.52) { const r = (v - 0.52) / 0.46; return rgb([205, 172, 100], (r > 0.86 ? 0.6 : 0.8) + 0.2 * Math.sin((u - 0.5) * 400) * Math.sin(v * 200)); }
    if (v < 0.5) {
      // the head's picture runs around it: the face is where the angle points to the front (a quarter of the way)
      const s = (u - 0.5) * 2, t = v * 2, x = (s - 0.25) * 2 * Math.PI * 10, y = (0.5 - t) * 26;
      const eye = Math.hypot((Math.abs(x) - 3.6) / 1.5, (y - 1) / 0.8) < 1, brow = Math.abs(x) > 1.6 && Math.abs(x) < 6 && Math.abs(y - 3.4 - 0.25 * Math.abs(x)) < 0.55, mouth = Math.abs(x) < 2.4 && Math.abs(y + 5) < 0.4;
      if (eye || brow || mouth) return [46, 28, 20, 255];
      if (Math.abs(x) < 0.9 && Math.abs(y + 1.4) < 1.6) return rgb([176, 128, 80], 1);
    }
    return rgb([208, 158, 104], grain(u, v));
  });
}

/** a mallet along +Z like the general's sword: grip around the hand, head far out */
/** size: 1 = 105 cm long, held at the origin */
export function mallet({ size = 1 } = {}) {
  const m = new Mesh('palu', 0, ['x']), Y = [0, 1, 0], X = [1, 0, 0], Z = [0, 0, 1], w = [['x', 1]], s = (v, k) => v.map(x => x * k), r = (z, a, t) => ({ c: [0, 0, z], u: s(X, a), v: s(Y, a), t, w }), h = (y, a, t) => ({ c: [0, y, 72], u: s(X, a), v: s(Z, a), t, w });
  m.loft([r(-24, 1.4, 0), r(-22, 1.9, 0.05), r(0, 1.5, 0.3), r(40, 1.5, 0.7), r(72, 1.6, 1)], 12, [0, 0, 0.3, 1]);
  m.loft([h(-19, 8, 0), h(-17, 9.5, 0.06), h(-12, 9, 0.1), h(0, 8.4, 0.5), h(12, 9, 0.9), h(17, 9.5, 0.94), h(19, 8, 1)], 16, [0.3, 0, 1, 1]);
  m.pos = m.pos.map(v => v * size);
  const pic = texture(256, 256, (u, v) => { const k = 0.85 + 0.15 * Math.sin((u < 0.3 ? u * 120 : v * 70) + 3 * Math.sin(u * 20)); return (u >= 0.3 && (v < 0.1 || v > 0.9)) ? [205, 160, 62, 255] : u < 0.3 && v < 0.5 ? [120, 32, 34, 255] : [Math.round(150 * k), Math.round(98 * k), Math.round(58 * k), 255]; });
  return glb({ nodes: [{ name: 'palu', mesh: 0 }], meshes: [{ name: 'palu', material: 0, pos: m.pos, nrm: m.nrm, uv: m.uv, index: m.index }], textures: [{ name: 'palu_kayu', ...pic }] });
}

if (process.argv[1] && import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href) {
  const [root, out, base = '23'] = process.argv.slice(2);
  if (!root || !out) { console.error('Usage: node tools/modstudio/ownmodel.mjs <extracted disc files/ root> <out dir> [base]'); process.exit(2); }
  const pl = 'pl' + base.padStart(3, '0'), model = parseRmd(Arc.parse(new Uint8Array(readFileSync(path.join(root, `nativeWii/rom/player/${pl}/${pl}_model_2p.arc`)))).get(`model\\game\\${pl}\\${pl}_2p`, TYPES.RMD).data);
  mkdirSync(out, { recursive: true });
  for (const [n, b] of [['doll.glb', doll(model)], ['doll_fine.glb', doll(model, { fine: 4 })], ['mallet.glb', mallet()]]) { writeFileSync(path.join(out, n), b); console.log(`${path.join(out, n)}: ${b.length} bytes`); }
}
