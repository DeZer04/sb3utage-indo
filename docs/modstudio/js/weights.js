// "Kuas bobot": how much each bone moves the surface, painted on the open model. No browser code: the panel
// (m3dtools.js) and tools/modstudio/test_weights.mjs run the same thing.
//   const p = new WeightPaint(rmd); p.begin(); p.add(hit, {bone, r, amount}); const bytes = p.bytes();
// Weights belong to the points of the surface (seams and touching parts share them), always add up to 1, and a painted
// point keeps at most 4 bones, in the steps of 1/20 the game's own blends use. A vertex that then follows one bone is
// stored in that bone's space, one that follows several in the model's, as the game needs (objmesh.js setMatrix).
import { readModel, writeModel } from './mdl0doc.js';
import { readDraws, objIndex, Envelopes } from './mdl0build.js';
import { MeshEdit } from './objmesh.js';
import { Surface } from './sculpt.js';
import { parseWrapper } from './rmd.js';

export const MOST = 4, STEP = 20;
const flip = v => [-v[0], v[1], v[2]];

/** weights as the file will hold them: at most 4 bones, whole twentieths, together exactly 1: [[bone, twentieths]] */
export function rounded(list) {
  const top = list.filter(x => x[1] > 1e-4).sort((a, b) => b[1] - a[1] || a[0] - b[0]).slice(0, MOST), sum = top.reduce((n, x) => n + x[1], 0);
  if (!top.length) return [];
  const q = top.map(([b, w]) => { const e = w / sum * STEP; return [b, Math.floor(e), e - Math.floor(e)]; });
  let left = STEP - q.reduce((n, x) => n + x[1], 0);
  for (const x of q.slice().sort((a, b) => b[2] - a[2])) { if (!left) break; x[1]++; left--; }   // the largest remainders get what is missing
  return q.filter(x => x[1] > 0).map(x => [x[0], x[1]]);
}

export class WeightPaint {
  constructor(rmd) {
    this.rmd = rmd;
    const doc = readModel(rmd), drawn = new Set(readDraws(doc).map(d => d.obj)), E = this.E = new MeshEdit(doc);
    this.ks = doc.objects.map((_, k) => k).filter(k => drawn.has(objIndex(doc.objects[k])));
    const S = this.S = new Surface(E, this.ks), nb = this.nb = E.bones.length;
    this.stiff = S.meshes.map(m => !m.multi);           // a part on one matrix: all of it follows one bone
    this.W = new Float32Array(S.n * nb);
    this.fixed = new Uint8Array(S.n);
    for (let p = 0; p < S.n; p++) {
      let got = false;
      this.fixed[p] = 1;
      for (let q = S.vertAt.start[p]; q < S.vertAt.start[p + 1]; q++) {
        const e = S.vertAt.item[q], k = S.vk[e];
        if (!this.stiff[k]) this.fixed[p] = 0;
        if (!got || !this.stiff[k]) { this.W.fill(0, p * nb, p * nb + nb); for (const [b, w] of E.weights(S.meshes[k].mtx[S.vi[e]])) this.W[p * nb + b] += w; got = true; }
      }
    }
    this.painted = new Uint8Array(S.n);
    this.changed = new Map();                            // point -> its weights at begin()
    // the bones to choose from: the ones the game moves, and the ones that hold something
    const nodes = new Set(parseWrapper(rmd).records.map(r => r.node)), holds = new Uint8Array(nb);
    for (let i = 0; i < this.W.length; i++) if (this.W[i]) holds[i % nb] = 1;
    this.bones = E.bones.filter(b => holds[b.i] || nodes.has(b.index)).map(b => ({ i: b.i, index: b.index, name: b.name, holds: !!holds[b.i], x: b.bind[3] }));
    this.pair = this.pairs();
  }
  /** the same bone on the other side (itself in the middle, -1 = there is none) */
  pairs() {
    const B = this.E.bones, kind = n => n.replace(/_?[a-z]?\d+$/i, ''), pos = b => [b.bind[3], b.bind[7], b.bind[11]], can = new Set(this.bones.map(b => b.i));
    return B.map(b => {
      const [x, y, z] = pos(b);
      let best = -1, bd = 0.6;
      for (const c of B) {
        if (!can.has(c.i)) continue;
        const p = pos(c), d = Math.hypot(p[0] + x, p[1] - y, p[2] - z) + (kind(c.name) === kind(b.name) ? 0 : 0.3) + (c.i === b.i ? 0 : 0.05);
        if (d < bd) { bd = d; best = c.i; }
      }
      return best;
    });
  }
  /** the weights of a point: [[bone, weight]], the strongest first */
  of(p) { const o = p * this.nb, l = []; for (let b = 0; b < this.nb; b++) if (this.W[o + b] > 1e-4) l.push([b, this.W[o + b]]); return l.sort((a, b) => b[1] - a[1]); }

  begin() { this.changed.clear(); }
  cancel() { const l = [...this.changed]; for (const [p, w] of l) this.W.set(w, p * this.nb); this.changed.clear(); return l.map(x => x[0]); }
  /** the points under the brush (hit.p at rest), then under its mirror image: fn(point, weight, bone) */
  each(hit, r, bone, mirror, fn) {
    const S = this.S, far = p => Math.hypot(...[0, 1, 2].map(k => S.P[3 * p + k] - hit.p[k])), done = [];
    let near = S.around(hit.p, r);
    if (!near.length) near = [[[0, 1, 2].map(k => S.tri[3 * hit.tri + k]).sort((a, b) => far(a) - far(b))[0], 1]];
    const go = (l, b) => { for (const [p, w] of l) { if (this.fixed[p]) continue; if (!this.changed.has(p)) this.changed.set(p, this.W.slice(p * this.nb, (p + 1) * this.nb)); this.painted[p] = 1; fn(p, w, b); done.push(p); } };
    const other = mirror ? this.pair[bone] ?? -1 : -1;
    if (mirror && other >= 0) {
      const b = S.around(flip(hit.p), r);
      // a middle bone: both halves are one spot, painted once with the stronger of the two
      if (other === bone) { const m = new Map(near); for (const [p, w] of b) m.set(p, Math.max(w, m.get(p) || 0)); go([...m], bone); } else { go(near, bone); go(b, other); }
    } else go(near, bone);
    return done;
  }
  /** more of a bone: amount 0..1 of the way to all of it */
  add(hit, { bone, r, amount, mirror = false }) {
    const { W, nb } = this;
    return this.each(hit, r, bone, mirror, (p, w, b) => { const o = p * nb, now = W[o + b], to = now + (1 - now) * Math.min(1, amount * w), k = now < 1 ? (1 - to) / (1 - now) : 0; for (let i = 0; i < nb; i++) W[o + i] *= k; W[o + b] = to; });
  }
  /** less of a bone; the others take it over, and where there is no other the ones next to the point, or its parent */
  take(hit, { bone, r, amount, mirror = false }) {
    const { W, nb } = this;
    return this.each(hit, r, bone, mirror, (p, w, b) => {
      const o = p * nb, now = W[o + b], to = now * (1 - Math.min(1, amount * w)), rest = 1 - now;
      if (!now) return;
      if (rest > 0.02) { const k = (1 - to) / rest; for (let i = 0; i < nb; i++) W[o + i] *= k; W[o + b] = to < 0.01 ? 0 : to; if (to < 0.01) this.normal(p); return; }
      const give = this.around(p); give[b] = 0;
      let sum = give.reduce((x, y) => x + y, 0);
      if (sum < 0.01) { const up = this.E.bones[b].parent, can = up !== undefined && up >= 0 && this.bones.some(x => x.i === up); if (!can) return; give.fill(0); give[up] = sum = 1; }
      for (let i = 0; i < nb; i++) W[o + i] = give[i] / sum * (1 - to);
      W[o + b] = to;
    });
  }
  /** every bone's share towards that of the points around */
  smooth(hit, { r, amount, mirror = false }) {
    const { W, nb } = this, next = [];
    const l = this.each(hit, r, 0, false, (p, w) => next.push([p, w]));
    if (mirror) l.push(...this.each({ ...hit, p: flip(hit.p) }, r, 0, false, (p, w) => next.push([p, w])));
    const mean = next.map(([p]) => this.around(p));
    next.forEach(([p, w], j) => { const f = Math.min(1, amount * w), m = mean[j], o = p * nb; for (let i = 0; i < nb; i++) W[o + i] += (m[i] - W[o + i]) * f; this.normal(p); });
    return l;
  }
  /** the mean weights of the points next to p (its own when it stands alone) */
  around(p) {
    const { W, nb, S } = this, out = new Float32Array(nb), a = S.near.start[p], z = S.near.start[p + 1];
    if (a === z) return W.slice(p * nb, p * nb + nb);
    for (let q = a; q < z; q++) { const o = S.near.item[q] * nb; for (let i = 0; i < nb; i++) out[i] += W[o + i]; }
    for (let i = 0; i < nb; i++) out[i] /= z - a;
    return out;
  }
  normal(p) { const { W, nb } = this, o = p * nb; let s = 0; for (let i = 0; i < nb; i++) s += W[o + i]; if (s > 0) for (let i = 0; i < nb; i++) W[o + i] /= s; }

  /** the weights of these points into the shapes the 3D view shows: shapes[i] = geometryOf() of S.meshes[i] */
  show(points, shapes) {
    const { S, E } = this;
    for (const p of points) {
      const l = rounded(this.of(p));
      for (let q = S.vertAt.start[p]; q < S.vertAt.start[p + 1]; q++) {
        const e = S.vertAt.item[q], k = S.vk[e], v = S.vi[e];
        if (this.stiff[k]) continue;
        for (let i = 0; i < 4; i++) { shapes[k].skinI[4 * v + i] = l[i] ? E.bones[l[i][0]].index : 0; shapes[k].skinW[4 * v + i] = l[i] ? l[i][1] / STEP : 0; }
      }
    }
  }

  /** the model with everything painted so far; keep: what isn't changed stays in its place (MeshEdit.finish) */
  bytes({ keep = false } = {}) {
    const S = this.S, doc = readModel(this.rmd), E = new MeshEdit(doc), env = new Envelopes(doc, E.bones), late = [], used = new Set(), memo = new Map();
    doc.objects.forEach((_, k) => E.mesh(k));
    S.meshes.forEach((m, i) => {
      if (this.stiff[i]) return;
      const x = E.mesh(this.ks[i]);
      for (let v = 0; v < m.nv; v++) {
        const p = S.of[i][v];
        if (!this.painted[p]) continue;
        const l = rounded(this.of(p)), key = l.map(q => q.join(':')).sort().join();
        let id = memo.get(key);
        if (id === undefined) {
          const w = l.map(([b, n]) => [E.bones[b].mtx, n / STEP]).sort((a, b) => a[0] - b[0]);
          id = l.length === 1 ? w[0][0] : env.find(w) ?? -1;
          if (id < 0) { late.push([key, w, []]); id = -late.length; }
          memo.set(key, id);
        }
        if (id < 0) late[-id - 1][2].push([x, v]); else if (x.mtx[v] !== id) E.setMatrix(x, v, id);
      }
    });
    // blends nothing uses any more make room for the new ones
    const waiting = new Map();
    for (const [, , l] of late) for (const [x, v] of l) { if (!waiting.has(x)) waiting.set(x, new Set()); waiting.get(x).add(v); }
    for (const x of E.meshes) if (x) { const w = waiting.get(x); for (let v = 0; v < x.nv; v++) if (!w || !w.has(v)) used.add(x.mtx[v]); }
    // vertices that wait still sit on their old matrix while they are converted: only then may its number be used again
    const put = [];
    for (const [, w, l] of late) for (const [x, v] of l) { E.model(x); put.push([x, v, w, x.P.slice(3 * v, 3 * v + 3), x.N.slice(3 * v, 3 * v + 3), E.boneSpace(x.mtx[v])]); }
    env.free = env.mix.ops.filter(o => o.op === 3 && !used.has(o.mtx)).map(o => o.mtx);
    for (const [x, v, w, P, N, was] of put) {
      const id = env.idFor(w);
      E.env.set(id, w);
      E.touch(x); x.mtx[v] = id;
      if (was) E.move(x, v, P, N);                        // from a bone's space to the model's
    }
    if (put.length || E.touched.size) env.save(Math.max(...E.meshes.map(x => x.mtx.reduce((a, b) => Math.max(a, b), -1))));
    E.finish({ keep });
    return writeModel(doc);
  }
}
