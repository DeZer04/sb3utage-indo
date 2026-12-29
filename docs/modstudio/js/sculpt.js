// "Edit bentuk": brushes on the open model's own vertices, in its rest pose. Vertices at one place (texture and normal
// seams, parts that touch) are one point here and always move together, so nothing tears. No browser code: the panel
// (m3dtools.js) and tools/modstudio/test_sculpt.mjs run the same thing.
//   const s = new Sculpt(rmd); s.begin(); s.puff(hit, {r, amount}); const bytes = s.bytes();
// Normals turn with the surface around them (the game's own shading stays where nothing moved), positions go back into
// the space their matrix needs, and leave the number format only when they no longer fit (objmesh.js).
import { readModel, writeModel } from './mdl0doc.js';
import { readDraws, objIndex, hideObject, growBounds } from './mdl0build.js';
import { MeshEdit, weld } from './objmesh.js';

/** strongest in the middle, 0 at the rim */
const falloff = d2 => (d2 >= 1 ? 0 : (1 - d2) * (1 - d2));

/** triangles of several parts over shared points: what brushes and rays need. ks = the drawn parts */
export class Surface {
  constructor(E, ks) {
    this.E = E; this.ks = ks; this.meshes = ks.map(k => E.model(E.mesh(k)));
    const w = weld(E, this.meshes), n = this.n = w.n;
    this.of = w.of; this.P = w.pos; this.P0 = w.pos.slice();
    const nt = this.meshes.reduce((a, m) => a + m.index.length / 3, 0), T = this.tri = new Uint32Array(3 * nt);
    this.part = new Uint16Array(nt); this.at = new Uint32Array(nt); this.nt = nt; this.alive = new Uint8Array(nt).fill(1);
    let t = 0;
    this.meshes.forEach((m, k) => { for (let i = 0; i < m.index.length; i += 3, t++) { this.part[t] = k; this.at[t] = i; for (let c = 0; c < 3; c++) T[3 * t + c] = w.of[k][m.index[i + c]]; } });
    // the triangles around every point, and its vertices
    this.triAt = this.lists(n, 3 * nt, i => T[i], i => i);                 // corner numbers
    const total = this.meshes.reduce((a, m) => a + m.nv, 0), vk = new Uint16Array(total), vi = new Uint32Array(total), vp = new Uint32Array(total);
    let q = 0;
    this.meshes.forEach((m, k) => { for (let v = 0; v < m.nv; v++, q++) { vk[q] = k; vi[q] = v; vp[q] = w.of[k][v]; } });
    this.vertAt = this.lists(n, total, i => vp[i], i => i); this.vk = vk; this.vi = vi;
    // neighbours (without doubles), and the points on an open edge
    const lo = [1e9, 1e9, 1e9], hi = [-1e9, -1e9, -1e9];
    for (let i = 0; i < 3 * n; i++) { lo[i % 3] = Math.min(lo[i % 3], this.P[i]); hi[i % 3] = Math.max(hi[i % 3], this.P[i]); }
    this.lo = lo; this.hi = hi; this.size = n ? Math.max(...[0, 1, 2].map(c => hi[c] - lo[c])) : 1;
    this.topology();
  }
  /** lists per point as one array: {start, item} */
  lists(n, count, key, item) {
    const start = new Uint32Array(n + 1), out = new Uint32Array(count);
    for (let i = 0; i < count; i++) start[key(i) + 1]++;
    for (let i = 0; i < n; i++) start[i + 1] += start[i];
    const at = start.slice(0, n);
    for (let i = 0; i < count; i++) out[at[key(i)]++] = item(i);
    return { start, item: out };
  }
  topology() {
    const T = this.tri, seen = new Map(), key = (a, b) => (a < b ? a * 4194304 + b : b * 4194304 + a);
    for (let t = 0; t < this.nt; t++) if (this.alive[t]) for (let c = 0; c < 3; c++) { const a = T[3 * t + c], b = T[3 * t + (c + 1) % 3]; if (a !== b) seen.set(key(a, b), (seen.get(key(a, b)) || 0) + 1); }
    const A = new Uint32Array(2 * seen.size), B = new Uint32Array(2 * seen.size), rim = this.rim = new Uint8Array(this.n), open = new Uint8Array(2 * seen.size);
    let i = 0;
    for (const [k, c] of seen) { const a = Math.floor(k / 4194304), b = k % 4194304; A[i] = a; B[i] = b; open[i++] = c === 1; A[i] = b; B[i] = a; open[i++] = c === 1; if (c === 1) rim[a] = rim[b] = 1; }
    this.near = this.lists(this.n, A.length, j => A[j], j => B[j]);
    this.nearOpen = this.lists(this.n, A.length, j => A[j], j => open[j]).item;
  }
  /** the first triangle a ray meets: {t, tri, p, n} or null. pos: the points where they are now; seen(part, front) = whether that side is drawn */
  ray(o, d, pos = this.P, seen = null) {
    const T = this.tri;
    let best = Infinity, hit = -1;
    for (let t = 0; t < this.nt; t++) {
      if (!this.alive[t]) continue;
      const a = 3 * T[3 * t], b = 3 * T[3 * t + 1], c = 3 * T[3 * t + 2];
      const ax = pos[a], ay = pos[a + 1], az = pos[a + 2], ux = pos[b] - ax, uy = pos[b + 1] - ay, uz = pos[b + 2] - az, vx = pos[c] - ax, vy = pos[c + 1] - ay, vz = pos[c + 2] - az;
      const px = d[1] * vz - d[2] * vy, py = d[2] * vx - d[0] * vz, pz = d[0] * vy - d[1] * vx, det = ux * px + uy * py + uz * pz;
      if (det > -1e-12 && det < 1e-12) continue;
      if (seen && !seen(this.part[t], det > 0)) continue;
      const inv = 1 / det, sx = o[0] - ax, sy = o[1] - ay, sz = o[2] - az, u = (sx * px + sy * py + sz * pz) * inv;
      if (u < 0 || u > 1) continue;
      const qx = sy * uz - sz * uy, qy = sz * ux - sx * uz, qz = sx * uy - sy * ux, v = (d[0] * qx + d[1] * qy + d[2] * qz) * inv;
      if (v < 0 || u + v > 1) continue;
      const k = (vx * qx + vy * qy + vz * qz) * inv;
      if (k > 1e-6 && k < best) { best = k; hit = t; }
    }
    if (hit < 0) return null;
    const n = this.faceNormal(hit, pos), side = n[0] * d[0] + n[1] * d[1] + n[2] * d[2] > 0 ? -1 : 1;
    return { t: best, tri: hit, p: [0, 1, 2].map(c => o[c] + d[c] * best), n: n.map(x => x * side) };
  }
  /** 2 x area x direction of a triangle, or its direction (unit) */
  cross(t, pos, out) {
    const T = this.tri, a = 3 * T[3 * t], b = 3 * T[3 * t + 1], c = 3 * T[3 * t + 2];
    const ux = pos[b] - pos[a], uy = pos[b + 1] - pos[a + 1], uz = pos[b + 2] - pos[a + 2], vx = pos[c] - pos[a], vy = pos[c + 1] - pos[a + 1], vz = pos[c + 2] - pos[a + 2];
    out[0] = uy * vz - uz * vy; out[1] = uz * vx - ux * vz; out[2] = ux * vy - uy * vx; return out;
  }
  faceNormal(t, pos = this.P) { const n = this.cross(t, pos, [0, 0, 0]), l = Math.hypot(...n) || 1; return n.map(x => x / l); }
  /** the points within r of c: [[point, weight]]; facing: only those whose surface looks the same way as this normal */
  around(c, r, facing = null, pos = this.P) {
    const out = [], r2 = r * r, x = [0, 0, 0];
    for (let i = 0; i < this.n; i++) {
      const dx = pos[3 * i] - c[0], dy = pos[3 * i + 1] - c[1], dz = pos[3 * i + 2] - c[2], d2 = dx * dx + dy * dy + dz * dz;
      if (d2 >= r2) continue;
      if (facing) { this.pointNormal(i, facing, x, pos); if (!(x[0] * facing[0] + x[1] * facing[1] + x[2] * facing[2] > 0)) continue; }
      out.push([i, falloff(d2 / r2)]);
    }
    return out;
  }
  /** the direction of the surface at a point, from the triangles that look like `like` (a sheet has two sides at one place) */
  pointNormal(i, like, out, pos = this.P) {
    const { start, item } = this.triAt, x = [0, 0, 0];
    out[0] = out[1] = out[2] = 0;
    for (let q = start[i]; q < start[i + 1]; q++) {
      const t = item[q] / 3 | 0;
      if (!this.alive[t]) continue;
      this.cross(t, pos, x);
      if (x[0] * like[0] + x[1] * like[1] + x[2] * like[2] > 0) { out[0] += x[0]; out[1] += x[1]; out[2] += x[2]; }
    }
    const l = Math.hypot(out[0], out[1], out[2]);
    if (l > 0) { out[0] /= l; out[1] /= l; out[2] /= l; }
    return out;
  }
}
const flip = v => [-v[0], v[1], v[2]];

export class Sculpt {
  constructor(rmd) {
    this.rmd = rmd;
    const doc = readModel(rmd), drawn = new Set(readDraws(doc).map(d => d.obj));
    this.E = new MeshEdit(doc);
    this.ks = doc.objects.map((_, k) => k).filter(k => drawn.has(objIndex(doc.objects[k])));
    const S = this.S = new Surface(this.E, this.ks);
    this.N0 = S.meshes.map(m => m.N.slice()); this.V0 = S.meshes.map(m => m.P.slice());
    this.sel = new Uint8Array(S.nt);
    this.moved = new Uint8Array(S.n); this.turned = new Uint8Array(S.n);
    this.changed = new Set();                    // the points moved since begin()
    this.groups();
  }
  /** the vertices of one point that share a normal are one smooth surface there: one group, one turn */
  groups() {
    const S = this.S, of = S.meshes.map(m => new Int32Array(m.nv)), first = [];
    let n = 0;
    for (let p = 0; p < S.n; p++) {
      const here = [];
      for (let q = S.vertAt.start[p]; q < S.vertAt.start[p + 1]; q++) {
        const e = S.vertAt.item[q], k = S.vk[e], v = S.vi[e], N = this.N0[k], x = N[3 * v], y = N[3 * v + 1], z = N[3 * v + 2];
        let g = here.find(h => h[1] * x + h[2] * y + h[3] * z > 0.995);
        if (!g) { g = [n++, x, y, z]; here.push(g); first.push(p); }
        of[k][v] = g[0];
      }
    }
    this.gOf = of; this.gN = n; this.gPoint = Uint32Array.from(first);
    const T = S.nt, corner = i => { const t = i / 3 | 0, k = S.part[t]; return of[k][S.meshes[k].index[S.at[t] + i % 3]]; };
    this.gTri = S.lists(n, 3 * T, corner, i => i / 3 | 0);
    this.gAt = S.lists(S.n, n, g => this.gPoint[g], g => g);
  }

  begin() { this.start = this.S.P.slice(); this.changed.clear(); }
  /** back to where begin() was */
  cancel() { const l = [...this.changed]; this.S.P.set(this.start); this.apply(l); this.changed.clear(); return l; }
  /**
   * the move of every point near the hit, and of its mirror image: fn(point, weight, mirrored). A brush smaller than
   * the triangle it is on takes the nearest corner: on a coarse blade it still does something.
   */
  each(hit, r, facing, mirror, fn, pos = this.S.P) {
    const S = this.S, c = hit.p, a = S.around(c, r, facing, pos), far = p => Math.hypot(...[0, 1, 2].map(k => pos[3 * p + k] - c[k]));
    if (!a.length) a.push([[0, 1, 2].map(k => S.tri[3 * hit.tri + k]).sort((x, y) => far(x) - far(y))[0], 1]);
    if (!mirror) { for (const [i, w] of a) fn(i, w, false); return a.map(x => x[0]); }
    const b = S.around(flip(c), r, facing && flip(facing), pos), sum = new Map(a);
    for (const [i, w] of b) sum.set(i, (sum.get(i) || 0) + w);
    const scale = i => 1 / Math.max(1, sum.get(i));                      // both sides reach a point: together at most one full step
    for (const [i, w] of a) fn(i, w * scale(i), false);
    for (const [i, w] of b) fn(i, w * scale(i), true);
    return [...sum.keys()];
  }

  /** the points a pull takes along, fixed at the start of the stroke */
  grab(hit, { r, mirror = false }) { const a = []; this.each(hit, r, null, mirror, (i, w, m) => a.push([i, w, m])); this.held = a; }
  /** pull them by d (from where they were at begin()); amount 1 = the middle follows fully */
  pull(d, amount = 1) {
    const P = this.S.P, S0 = this.start, l = new Set(), at = [];
    for (const [i] of this.held) if (!l.has(i)) { l.add(i); at.push(i); for (let c = 0; c < 3; c++) P[3 * i + c] = S0[3 * i + c]; }
    for (const [i, w, m] of this.held) { P[3 * i] += (m ? -d[0] : d[0]) * w * amount; P[3 * i + 1] += d[1] * w * amount; P[3 * i + 2] += d[2] * w * amount; }
    return this.apply(at);
  }
  /**
   * out along the surface (amount in cm; negative = in). The way is the mean direction of the surface around each point,
   * so layers that lie on each other (a coat and what is under it) move alike and do not come through one another.
   */
  puff(hit, { r, amount, mirror = false }) {
    const S = this.S, from = S.P.slice(), ways = [null, null];
    const way = m => {
      if (ways[+m]) return ways[+m];
      const c = m ? flip(hit.p) : hit.p, like = m ? flip(hit.n) : hit.n, near = S.around(c, 1.3 * r, like, from), step = Math.max(1, near.length / 160), seeds = [];
      for (let q = 0; q < near.length; q += step) { const i = near[q | 0][0]; seeds.push([from[3 * i], from[3 * i + 1], from[3 * i + 2], ...S.pointNormal(i, like, [0, 0, 0], from)]); }
      return ways[+m] = { seeds, like };
    };
    const l = this.each(hit, r, hit.n, mirror, (i, w, m) => {
      const { seeds, like } = way(m), x = from[3 * i], y = from[3 * i + 1], z = from[3 * i + 2], q2 = 4 / (r * r);
      let a = 0, b = 0, c = 0;
      for (const s of seeds) { const k = Math.exp(-q2 * ((x - s[0]) ** 2 + (y - s[1]) ** 2 + (z - s[2]) ** 2)); a += k * s[3]; b += k * s[4]; c += k * s[5]; }
      const d = Math.hypot(a, b, c), n = d > 1e-9 ? [a / d, b / d, c / d] : like;
      for (let k = 0; k < 3; k++) S.P[3 * i + k] += n[k] * w * amount;
    }, from);
    return this.apply(l);
  }
  /** towards the middle of the neighbours; an open edge only along itself */
  smooth(hit, { r, amount, mirror = false }) {
    const S = this.S, from = S.P.slice(), { start, item } = S.near, open = S.nearOpen;
    const l = this.each(hit, r, null, mirror, (i, w) => {
      let x = 0, y = 0, z = 0, n = 0;
      for (let q = start[i]; q < start[i + 1]; q++) { if (S.rim[i] && !open[q]) continue; const j = 3 * item[q]; x += from[j]; y += from[j + 1]; z += from[j + 2]; n++; }
      if (!n || (S.rim[i] && n < 2)) return;
      const f = Math.min(1, amount) * w;
      S.P[3 * i] += (x / n - from[3 * i]) * f; S.P[3 * i + 1] += (y / n - from[3 * i + 1]) * f; S.P[3 * i + 2] += (z / n - from[3 * i + 2]) * f;
    }, from);
    return this.apply(l);
  }

  /** the points in `l` moved: their vertices follow, and the normals there and next to them turn. -> changed points */
  apply(l) {
    const S = this.S, E = this.E, touched = new Set(l), P = S.P, a = [0, 0, 0], b = [0, 0, 0], x = [0, 0, 0];
    for (const i of l) {
      this.changed.add(i); this.moved[i] = 1;
      const dx = P[3 * i] - S.P0[3 * i], dy = P[3 * i + 1] - S.P0[3 * i + 1], dz = P[3 * i + 2] - S.P0[3 * i + 2];
      for (let q = S.vertAt.start[i]; q < S.vertAt.start[i + 1]; q++) { const e = S.vertAt.item[q], k = S.vk[e], v = 3 * S.vi[e], m = S.meshes[k].P, o = this.V0[k]; m[v] = o[v] + dx; m[v + 1] = o[v + 1] + dy; m[v + 2] = o[v + 2] + dz; }
      for (let q = S.near.start[i]; q < S.near.start[i + 1]; q++) touched.add(S.near.item[q]);
    }
    for (const i of touched) {
      this.turned[i] = 1;
      const turn = new Map();
      for (let q = this.gAt.start[i]; q < this.gAt.start[i + 1]; q++) {
        const g = this.gAt.item[q];
        a.fill(0); b.fill(0);
        for (let z = this.gTri.start[g]; z < this.gTri.start[g + 1]; z++) {
          const t = this.gTri.item[z];
          if (!S.alive[t]) continue;
          S.cross(t, S.P0, x); a[0] += x[0]; a[1] += x[1]; a[2] += x[2];
          S.cross(t, P, x); b[0] += x[0]; b[1] += x[1]; b[2] += x[2];
        }
        turn.set(g, rotation(a, b));
      }
      for (let q = S.vertAt.start[i]; q < S.vertAt.start[i + 1]; q++) {
        const e = S.vertAt.item[q], k = S.vk[e], v = S.vi[e], R = turn.get(this.gOf[k][v]), o = this.N0[k], N = S.meshes[k].N, u = o[3 * v], w = o[3 * v + 1], z = o[3 * v + 2];
        if (!R) { N[3 * v] = u; N[3 * v + 1] = w; N[3 * v + 2] = z; continue; }
        N[3 * v] = R[0] * u + R[1] * w + R[2] * z; N[3 * v + 1] = R[3] * u + R[4] * w + R[5] * z; N[3 * v + 2] = R[6] * u + R[7] * w + R[8] * z;
      }
    }
    return [...touched];
  }

  // ---------------------------------------------------------------------------------------------- delete
  /** the triangles under the brush are chosen (on) or let go; only the side of the surface that was touched */
  choose(hit, { r, on = true, mirror = false }) {
    const S = this.S, x = [0, 0, 0], r2 = r * r;
    let n = 0;
    for (const [c, f] of mirror ? [[hit.p, hit.n], [flip(hit.p), flip(hit.n)]] : [[hit.p, hit.n]]) for (let t = 0; t < S.nt; t++) {
      if (!S.alive[t] || this.sel[t] === +on) continue;
      const T = S.tri; let near = false;
      const m = [0, 0, 0];
      for (let q = 0; q < 3; q++) for (let k = 0; k < 3; k++) m[k] += S.P[3 * T[3 * t + q] + k] / 3;
      near = (m[0] - c[0]) ** 2 + (m[1] - c[1]) ** 2 + (m[2] - c[2]) ** 2 < r2 || t === hit.tri && c === hit.p;
      if (!near) continue;
      S.cross(t, S.P, x);
      if (x[0] * f[0] + x[1] * f[1] + x[2] * f[2] <= 0 && t !== hit.tri) continue;
      this.sel[t] = +on; n++;
    }
    return n;
  }
  get chosen() { let n = 0; for (let t = 0; t < this.S.nt; t++) n += this.sel[t]; return n; }
  /** everything that hangs together with what is chosen */
  grow() {
    const S = this.S, on = new Uint8Array(S.n), todo = [];
    const add = p => { if (!on[p]) { on[p] = 1; todo.push(p); } };
    for (let t = 0; t < S.nt; t++) if (this.sel[t]) for (let c = 0; c < 3; c++) add(S.tri[3 * t + c]);
    while (todo.length) { const p = todo.pop(); for (let q = S.near.start[p]; q < S.near.start[p + 1]; q++) add(S.near.item[q]); }
    for (let t = 0; t < S.nt; t++) if (S.alive[t] && on[S.tri[3 * t]]) this.sel[t] = 1;
  }
  clear() { this.sel.fill(0); }
  /** the chosen triangles go -> how many */
  remove() {
    const S = this.S;
    let n = 0;
    for (let t = 0; t < S.nt; t++) if (this.sel[t] && S.alive[t]) { S.alive[t] = 0; n++; }
    this.clear(); S.topology();
    return n;
  }
  /** the triangles that are left of part i (a number in S.meshes) */
  index(i) { const S = this.S, m = S.meshes[i], out = []; for (let t = 0; t < S.nt; t++) if (S.alive[t] && S.part[t] === i) out.push(m.index[S.at[t]], m.index[S.at[t] + 1], m.index[S.at[t] + 2]); return Uint32Array.from(out); }

  /** the model with everything done so far; keep: what isn't changed stays in its place (MeshEdit.finish) */
  bytes({ keep = false } = {}) {
    const S = this.S, doc = readModel(this.rmd), E = new MeshEdit(doc), hide = [], lo = [1e9, 1e9, 1e9], hi = [-1e9, -1e9, -1e9];
    let grown = false;
    S.meshes.forEach((m, i) => {
      const k = this.ks[i], x = E.mesh(k), index = this.index(i);
      if (index.length !== m.index.length) {
        E.touch(x);
        // a part whose last triangle goes is hidden, with one triangle left in it: the game still finds the part
        if (index.length) x.index = index; else { x.index = x.index.slice(0, 3); hide.push(k); }
      }
      for (let v = 0; v < m.nv; v++) {
        const p = S.of[i][v], P = m.P.subarray(3 * v, 3 * v + 3), N = m.N.subarray(3 * v, 3 * v + 3), O = this.V0[i], M = this.N0[i];
        const mv = this.moved[p] && (P[0] !== O[3 * v] || P[1] !== O[3 * v + 1] || P[2] !== O[3 * v + 2]), tn = this.turned[p] && (N[0] !== M[3 * v] || N[1] !== M[3 * v + 1] || N[2] !== M[3 * v + 2]);
        if (mv) { grown = true; for (let c = 0; c < 3; c++) { lo[c] = Math.min(lo[c], P[c]); hi[c] = Math.max(hi[c], P[c]); } }
        if (mv || tn) E.move(x, v, mv ? P : null, tn ? N : null);
      }
    });
    E.finish({ keep });
    if (grown) growBounds(doc, lo, hi);
    for (const k of hide) hideObject(doc, k);
    return writeModel(doc);
  }
}
/** the turn that takes direction a to direction b (3 x 3), or null when there is none to tell */
function rotation(a, b) {
  const la = Math.hypot(...a), lb = Math.hypot(...b);
  if (la < 1e-9 || lb < 1e-9) return null;
  const u = a.map(x => x / la), v = b.map(x => x / lb), c = u[0] * v[0] + u[1] * v[1] + u[2] * v[2];
  if (c > 0.9999999) return null;
  if (c < -0.99999) return [-1, 0, 0, 0, -1, 0, 0, 0, -1];
  const x = u[1] * v[2] - u[2] * v[1], y = u[2] * v[0] - u[0] * v[2], z = u[0] * v[1] - u[1] * v[0], h = 1 / (1 + c);
  return [c + h * x * x, h * x * y - z, h * x * z + y, h * x * y + z, c + h * y * y, h * y * z - x, h * x * z - y, h * y * z + x, c + h * z * z];
}
