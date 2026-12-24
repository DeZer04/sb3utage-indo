// "Ringankan": fewer triangles for a model or one part of it, from its own vertices (meshoptimizer's simplifier only
// picks which ones stay), so positions, normals, UVs, colours and bone weights of what stays are exactly as they were.
// The smaller file also comes from writing the part the way the game's models are (objmesh.js: triangle strips, equal
// numbers once), which alone takes about 40 % off a model imported from Blender. No browser code here: the panel
// (m3dtools.js) and tools/modstudio/test_light.mjs run the same thing.
import { be32 } from './bin.js';
import { readModel, writeModel } from './mdl0doc.js';
import { readDraws, objIndex, removeObject } from './mdl0build.js';
import { MeshEdit, weld, arrayFormat } from './objmesh.js';

let lib = null;
/** meshoptimizer, fetched on first use (a file of the studio, no network elsewhere) */
export async function loadSimplifier() {
  if (!lib) {
    const m = (await import('../vendor/meshoptimizer-1.3.0/meshopt_simplifier.js')).MeshoptSimplifier;
    if (!m.supported) throw new Error('Peramban ini belum mendukung WebAssembly, yang dipakai untuk meringankan model.');
    await m.ready;
    lib = m;
  }
  return lib;
}

/** the size from which the studio and the mod library call a model heavy (verify.js heavyModels): its first byte too many */
export const heavyFrom = original => Math.max(3 * original, original + 150000);

/** the corners the game draws; the check of a mod (verify.js RMD_BERAT) asks for care above twice the original's */
export const cornersOf = doc => be32(doc.info, 0x10);
export const cornersMany = (now, original) => now > 2 * original && now - original > 6000;

// how much a change of these counts against a change of the shape (1 / weight per distance)
const W_NORMAL = 0.35, W_UV = 0.6, W_SKIN = 0.35;

/** a number per different colour of a colour array (files from Blender repeat the same white for every vertex) */
function colourNumbers(a) {
  const f = arrayFormat('Colors', a), seen = new Map(), out = new Int32Array(f.count);
  for (let i = 0; i < f.count; i++) { let h = 0; for (let b = 0; b < f.stride; b++) h = h * 256 + a.data[i * f.stride + b]; if (!seen.has(h)) seen.set(h, seen.size); out[i] = seen.get(h); }
  return out;
}

export class Lighten {
  /** rmd: the model's bytes; simplifier: loadSimplifier()'s */
  constructor(rmd, simplifier) {
    this.rmd = rmd; this.lib = simplifier;
    this.doc = readModel(rmd);
    this.E = new MeshEdit(this.doc);
    this.meshes = this.doc.objects.map((_, k) => this.E.mesh(k));
    const drawn = new Set(readDraws(this.doc).map(d => d.obj));
    this.drawn = this.doc.objects.map(o => drawn.has(objIndex(o)));
    this.sets = new Map();
  }
  triangles(k = -1) { return this.meshes.reduce((n, m, i) => n + (k < 0 || k === i ? m.index.length / 3 : 0), 0); }

  /** the chosen parts as one mesh for the simplifier: parts that touch keep the same edge between them */
  set(ks) {
    const id = ks.join();
    if (this.sets.has(id)) return this.sets.get(id);
    const E = this.E, all = this.meshes, w = this.welded || (this.welded = weld(E, all));
    const nv = ks.reduce((n, k) => n + all[k].nv, 0), ni = ks.reduce((n, k) => n + all[k].index.length, 0);
    const pos = new Float32Array(3 * nv), attr = new Float32Array(8 * nv), lock = new Uint8Array(nv), index = new Uint32Array(ni), from = new Int32Array(nv), base = new Map();
    let v0 = 0, i0 = 0;
    const lo = [1e9, 1e9, 1e9], hi = [-1e9, -1e9, -1e9];
    const inside = new Set(ks), outside = new Uint8Array(w.n);
    all.forEach((m, k) => { if (!inside.has(k)) for (let v = 0; v < m.nv; v++) outside[w.of[k][v]] = 1; });
    // one group, two different UVs / parts / matrices: a seam, which may only be followed, never crossed
    const seen = new Map(), seam = new Uint8Array(w.n), centre = new Map();
    for (const k of ks) {
      const m = E.model(all[k]), uv = m.at.uv0 ? E.values(m, 'uv0') : null, col = m.at.clr0 ? colourNumbers(E.array(m, 'clr0')) : null;
      base.set(k, v0);
      for (let v = 0; v < m.nv; v++) {
        const g = w.of[k][v], o = v0 + v, u = uv ? [uv[2 * m.at.uv0[v]], uv[2 * m.at.uv0[v] + 1]] : [0, 0];
        for (let c = 0; c < 3; c++) { const x = w.pos[3 * g + c]; pos[3 * o + c] = x; if (x < lo[c]) lo[c] = x; if (x > hi[c]) hi[c] = x; attr[8 * o + c] = m.N[3 * v + c]; }
        attr[8 * o + 3] = u[0]; attr[8 * o + 4] = u[1];
        // where the vertex's bones pull it: a joint's bend is not flattened although it is straight in the bind pose
        let c = centre.get(m.mtx[v]);
        if (!c) { c = [0, 0, 0]; for (const [b, x] of E.weights(m.mtx[v])) { const B = E.bones[b].bind; c[0] += x * B[3]; c[1] += x * B[7]; c[2] += x * B[11]; } centre.set(m.mtx[v], c); }
        attr[8 * o + 5] = c[0]; attr[8 * o + 6] = c[1]; attr[8 * o + 7] = c[2];
        from[o] = k;
        if (outside[g]) lock[o] = 1;
        const was = seen.get(g);
        const c4 = col ? col[m.at.clr0[v]] : -1;
        if (!was) seen.set(g, [k, u[0], u[1], m.mtx[v], c4]);
        else if (was[0] !== k || Math.abs(was[1] - u[0]) > 1e-3 || Math.abs(was[2] - u[1]) > 1e-3 || was[3] !== m.mtx[v] || was[4] !== c4) seam[g] = 1;
      }
      for (let i = 0; i < m.index.length; i++) index[i0 + i] = m.index[i] + v0;
      v0 += m.nv; i0 += m.index.length;
    }
    for (const k of ks) for (let v = 0, o = base.get(k); v < all[k].nv; v++) if (!lock[o + v] && seam[w.of[k][v]]) lock[o + v] = 2;
    const size = Math.max(1e-3, ...[0, 1, 2].map(c => hi[c] - lo[c]));
    const s = { ks, pos, attr, lock, index, from, base, weights: [W_NORMAL, W_NORMAL, W_NORMAL, W_UV, W_UV, W_SKIN / size, W_SKIN / size, W_SKIN / size] };
    this.sets.set(id, s);
    return s;
  }

  /**
   * ks: the parts (numbers); keep: 0..1 of their triangles. -> Map(part -> index), what the part's mesh draws then.
   * A part never vanishes: one that would lose its last triangle stays as it is.
   */
  plan(ks, keep) {
    const out = new Map(ks.map(k => [k, this.meshes[k].index]));
    if (keep >= 1 || !ks.length) return out;
    const s = this.set(ks), want = 3 * Math.max(1, Math.round(keep * s.index.length / 3));
    if (want >= s.index.length) return out;
    const [res] = this.lib.simplifyWithAttributes(s.index, s.pos, 3, s.attr, 8, s.weights, s.lock, want, 1, ['Permissive', 'RegularizeLight']);
    const per = new Map(ks.map(k => [k, []]));
    for (let i = 0; i < res.length; i += 3) {
      const k = s.from[res[i]];
      if (s.from[res[i + 1]] !== k || s.from[res[i + 2]] !== k) continue;    // cannot happen: a seam between parts is never crossed
      const b = s.base.get(k); per.get(k).push(res[i] - b, res[i + 1] - b, res[i + 2] - b);
    }
    for (const [k, l] of per) if (l.length) out.set(k, Uint32Array.from(l));
    return out;
  }

  /** the model's bytes with a plan (and without the parts of `drop`); every part is written the compact way */
  bytes(plan, drop = []) {
    const doc = readModel(this.rmd), E = new MeshEdit(doc);
    doc.objects.forEach((_, k) => { const m = E.mesh(k), p = plan.get(k); if (p) m.index = p; E.touch(m); });
    E.finish();
    for (const k of [...drop].sort((a, b) => b - a)) removeObject(doc, k);
    this.corners = cornersOf(doc);
    return writeModel(doc);
  }
  /**
   * the most triangles (in steps of 1 %) with which the model stays below `limit` bytes: {keep, plan, bytes}, or null
   * when even the smallest step is too big. tick(i) is awaited before every try (the page can draw)
   */
  async fitBelow(ks, limit, drop = [], least = 0.05, tick = null) {
    let i = 0;
    const at = async keep => { if (tick) await tick(++i); const plan = this.plan(ks, keep), bytes = this.bytes(plan, drop); return { keep, plan, bytes }; };
    let best = await at(1);
    if (best.bytes.length < limit) return best;
    let lo = Math.round(least * 100), hi = 100;
    best = await at(least);
    if (best.bytes.length >= limit) return null;
    while (hi - lo > 1) { const mid = (lo + hi) >> 1, r = await at(mid / 100); if (r.bytes.length < limit) { lo = mid; best = r; } else hi = mid; }
    return best;
  }
}
