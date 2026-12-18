// Motions to and from glTF (.glb) for Blender: the Gerakan panel exports the shown motion on the model's skeleton
// (gltf.js exportGlb with an animation) and imports a .glb animation into the motion slot.
//   bakeMotion(model, poser, motion)  every record-driven bone's local translation / rotation on every frame (game cm),
//                                     from the same posing the 3D view uses (lmt.js Poser) -> exportGlb opts.animation
//   importMotion(gltf, model, poser, template, opts)  a glTF animation -> an LMT motion (lmtdoc.js), matched by bone
//                                     name; root motion and events from the slot's motion (stretched to the new length)
// The glTF clock is seconds; the game plays motions at 60 frames per second. Blender: bones keep the game names,
// 1 unit = 1 m = 100 game cm (gltf.js), Y up, the character faces +Z.
import { mul, invert } from './lmt.js';
import { encodeTrack, reduceKeys, setLength, nlerp, NO_LOOP, USAGE, ROOT_JOINT } from './lmtdoc.js';
import { accessor, gltfUnit } from './gltf.js';

export const FPS = 60;

/** rotation (xyzw) of a column-major matrix, its columns normalised first */
export function quatOfMatrix(m) {
  const sx = Math.hypot(m[0], m[1], m[2]) || 1, sy = Math.hypot(m[4], m[5], m[6]) || 1, sz = Math.hypot(m[8], m[9], m[10]) || 1;
  const a = [m[0] / sx, m[1] / sx, m[2] / sx, m[4] / sy, m[5] / sy, m[6] / sy, m[8] / sz, m[9] / sz, m[10] / sz];
  // a[c * 3 + r] = R[r][c]
  const r00 = a[0], r10 = a[1], r20 = a[2], r01 = a[3], r11 = a[4], r21 = a[5], r02 = a[6], r12 = a[7], r22 = a[8];
  const tr = r00 + r11 + r22;
  let x, y, z, w;
  if (tr > 0) { const s = Math.sqrt(tr + 1) * 2; w = 0.25 * s; x = (r21 - r12) / s; y = (r02 - r20) / s; z = (r10 - r01) / s; }
  else if (r00 > r11 && r00 > r22) { const s = Math.sqrt(1 + r00 - r11 - r22) * 2; w = (r21 - r12) / s; x = 0.25 * s; y = (r01 + r10) / s; z = (r02 + r20) / s; }
  else if (r11 > r22) { const s = Math.sqrt(1 + r11 - r00 - r22) * 2; w = (r02 - r20) / s; x = (r01 + r10) / s; y = 0.25 * s; z = (r12 + r21) / s; }
  else { const s = Math.sqrt(1 + r22 - r00 - r11) * 2; w = (r10 - r01) / s; x = (r02 + r20) / s; y = (r12 + r21) / s; z = 0.25 * s; }
  const l = Math.hypot(x, y, z, w) || 1;
  return [x / l, y / l, z / l, w / l];
}
const scaleOf = m => [Math.hypot(m[0], m[1], m[2]), Math.hypot(m[4], m[5], m[6]), Math.hypot(m[8], m[9], m[10])];

/** the local matrix of every bone at a frame (column-major, game cm) from the Poser's world matrices */
function locals(model, world) {
  return model.bones.map((b, i) => (b.parent >= 0 ? mul(invert(world[b.parent]), world[i]) : world[i]));
}

/**
 * The motion on the model as glTF TRS per bone and frame: {frames, fps, bones: [{node, t: Float32Array(3n), r: Float32Array(4n)}],
 * rest: Map(node -> {t, r, s})}. Only bones a joint record drives move; t in game cm (exportGlb scales to metres).
 */
export function bakeMotion(model, poser, motion, { fps = FPS } = {}) {
  const moving = model.bones.map((_, i) => i).filter(i => poser.recOfBone[i] >= 0);
  const frames = Math.max(1, motion.frames), out = moving.map(node => ({ node, t: new Float32Array(frames * 3), r: new Float32Array(frames * 4) }));
  const prev = out.map(() => null);
  for (let f = 0; f < frames; f++) {
    const L = locals(model, poser.pose(motion, f));
    out.forEach((o, k) => {
      const m = L[o.node], p = prev[k];
      let q = quatOfMatrix(m);
      // the same hemisphere as the frame before: glTF players interpolate componentwise
      if (p && p[0] * q[0] + p[1] * q[1] + p[2] * q[2] + p[3] * q[3] < 0) q = q.map(c => -c);
      prev[k] = q;
      o.t.set([m[12], m[13], m[14]], f * 3); o.r.set(q, f * 4);
    });
  }
  const restL = locals(model, poser.bind), rest = new Map();
  for (const node of moving) { const m = restL[node]; rest.set(node, { t: [m[12], m[13], m[14]], r: quatOfMatrix(m), s: scaleOf(m) }); }
  return { frames, fps, bones: out, rest };
}

// ------------------------------------------------------------------------------------------------ import
/** a sampler's value at time t: LINEAR (slerp-like nlerp for rotations), STEP, CUBICSPLINE (its values, linear) */
function sampler(g, s, n, rot) {
  const times = accessor(g, s.input), raw = accessor(g, s.output), cubic = s.interpolation === 'CUBICSPLINE';
  const val = i => { const o = cubic ? (i * 3 + 1) * n : i * n; return Array.from(raw.subarray(o, o + n)); };
  return t => {
    if (t <= times[0]) return val(0);
    const last = times.length - 1;
    if (t >= times[last]) return val(last);
    let i = 0;
    while (i + 1 < times.length && times[i + 1] < t) i++;
    if (s.interpolation === 'STEP') return val(i);
    const u = (t - times[i]) / ((times[i + 1] - times[i]) || 1), a = val(i), b = val(i + 1);
    return rot ? nlerp(a, b, u) : a.map((v, k) => v + u * (b[k] - v));
  };
}

function trsMatrix(t, r, s) {
  const [x, y, z, w] = r, [sx, sy, sz] = s;
  return [(1 - 2 * (y * y + z * z)) * sx, 2 * (x * y + z * w) * sx, 2 * (x * z - y * w) * sx, 0,
    2 * (x * y - z * w) * sy, (1 - 2 * (x * x + z * z)) * sy, 2 * (y * z + x * w) * sy, 0,
    2 * (x * z + y * w) * sz, 2 * (y * z - x * w) * sz, (1 - 2 * (x * x + y * y)) * sz, 0, t[0], t[1], t[2], 1];
}
function nodeTRS(n) {
  if (n.matrix) { const m = n.matrix; return { t: [m[12], m[13], m[14]], r: quatOfMatrix(m), s: scaleOf(m) }; }
  return { t: n.translation || [0, 0, 0], r: n.rotation || [0, 0, 0, 1], s: n.scale || [1, 1, 1] };
}

/** the animations of a glTF file: [{index, name, seconds, frames, channels}] */
export function gltfAnimations(g, fps = FPS) {
  return (g.json.animations || []).map((a, index) => {
    let end = 0;
    for (const c of a.channels) { const s = a.samplers[c.sampler], acc = g.json.accessors[s.input]; end = Math.max(end, acc.max ? acc.max[0] : Math.max(...accessor(g, s.input))); }
    return { index, name: a.name || 'Animasi ' + (index + 1), seconds: end, frames: Math.max(2, Math.round(end * fps) + 1), channels: a.channels.length };
  });
}

/**
 * A glTF animation as an LMT motion for this model's skeleton. template = the slot's motion (lmtdoc form): its root
 * motion (joint 255) and events are stretched to the new length when keepRoot / keepEvents. Joints are matched by the
 * name of their MDL0 bone. Returns {motion, report: {frames, rot, pos, missing: [names], extra: [names]}}.
 */
export function importMotion(g, model, poser, template, { anim = 0, fps = FPS, keepRoot = true, keepEvents = true, unit = gltfUnit(g) } = {}) {
  const A = (g.json.animations || [])[anim];
  if (!A) throw new Error('File .glb ini tidak punya animasi.');
  const nodes = g.json.nodes || [], parent = new Array(nodes.length).fill(-1);
  nodes.forEach((n, i) => (n.children || []).forEach(c => { parent[c] = i; }));
  const byName = new Map(nodes.map((n, i) => [n.name, i]));
  const ch = nodes.map(() => ({}));
  for (const c of A.channels) {
    if (c.target.node === undefined || !['translation', 'rotation', 'scale'].includes(c.target.path)) continue;
    const s = A.samplers[c.sampler], n = c.target.path === 'rotation' ? 4 : 3;
    ch[c.target.node][c.target.path] = sampler(g, s, n, c.target.path === 'rotation');
  }
  const info = gltfAnimations(g, fps)[anim], frames = info.frames;
  const recs = poser.recs, bones = model.bones, report = { frames, rot: 0, pos: 0, missing: [], extra: [] };
  // the glTF node of each record's bone, and of the bone its local is taken against (record parent, else MDL0 parent)
  const nodeOf = b => (b >= 0 && bones[b] ? byName.get(bones[b].name) : undefined);
  const plan = recs.map(r => {
    const self = nodeOf(r.node);
    const pb = r.parent !== 0xFF && recs[r.parent] ? recs[r.parent].node : r.node < bones.length ? bones[r.node].parent : -1;
    return { r, self, par: pb >= 0 ? nodeOf(pb) : null, hasParent: pb >= 0 };
  });
  for (const p of plan) if (p.self === undefined) report.missing.push(bones[p.r.node] ? bones[p.r.node].name : 'joint ' + p.r.joint);
  const used = new Set(plan.map(p => p.self));
  nodes.forEach((n, i) => { if ((ch[i].rotation || ch[i].translation) && !used.has(i) && n.name) report.extra.push(n.name); });
  const rot = plan.map(() => []), pos = plan.map(() => []);
  // glTF world matrices at time t (null = the file's rest pose)
  const worldAt = t => {
    const world = new Array(nodes.length);
    const get = i => {
      if (world[i]) return world[i];
      const base = nodeTRS(nodes[i]), c = t === null ? {} : ch[i];
      const m = trsMatrix(c.translation ? c.translation(t) : base.t, c.rotation ? c.rotation(t) : base.r, c.scale ? c.scale(t) : base.s);
      world[i] = parent[i] >= 0 ? mul(get(parent[i]), m) : m;
      return world[i];
    };
    return get;
  };
  // Blender may turn bones in their rest pose (import "Bone Dir") and puts the skeleton under its armature object:
  // the armature's transform comes off on the left, and every matched node gets the constant correction (on the
  // right) that maps its rest world in the file onto the game's bind (in metres), so the motion is read relative to
  // the game's own bone frames.
  const rootBone = bones.findIndex(b => b.parent < 0), rootNode = rootBone >= 0 ? byName.get(bones[rootBone].name) : undefined;
  const arm = rootNode !== undefined ? parent[rootNode] : -1;
  const strip = get => { if (arm < 0) return get; const ia = invert(get(arm)); return i => mul(ia, get(i)); };
  const rest = strip(worldAt(null)), corr = new Map();
  const fix = i => {
    if (corr.has(i)) return corr.get(i);
    const b = bones.findIndex(x => x.name === nodes[i].name);
    let c = null;
    if (b >= 0) {
      const g = Array.from(poser.bind[b]);
      g[12] /= unit; g[13] /= unit; g[14] /= unit;
      c = mul(invert(rest(i)), g);
    }
    corr.set(i, c);
    return c;
  };
  for (let f = 0; f < frames; f++) {
    const get = strip(worldAt(f / fps)), W = i => { const c = fix(i); return c ? mul(get(i), c) : get(i); };
    plan.forEach((p, k) => {
      if (p.self === undefined) return;
      if (p.hasParent && p.par === undefined) return;
      const w = W(p.self), local = p.par !== null && p.par !== undefined ? mul(invert(W(p.par)), w) : w;
      rot[k].push([f, quatOfMatrix(local)]);
      pos[k].push([f, [local[12] * unit, local[13] * unit, local[14] * unit]]);
    });
  }
  // tracks: a rotation for every matched joint; a position where the template has one or the bone moves from its rest
  const tmpl = template ? setLength(template, frames) : null;
  const tracks = [];
  plan.forEach((p, k) => {
    if (!rot[k].length) return;
    const j = p.r.joint, ri = recs.indexOf(p.r), restT = [poser.restLocal[ri][12], poser.restLocal[ri][13], poser.restLocal[ri][14]];
    const er = encodeTrack(USAGE.ROT, reduceKeys(rot[k], true, 0.0005));
    tracks.push({ joint: j, jtype: 0, usage: USAGE.ROT, weight: 1, ...er, alias: null });
    report.rot++;
    const had = template && template.tracks.some(x => x.joint === j && x.usage === USAGE.POS);
    const moves = pos[k].some(([, v]) => Math.hypot(v[0] - restT[0], v[1] - restT[1], v[2] - restT[2]) > 0.05);
    if (had || moves) {
      const ep = encodeTrack(USAGE.POS, reduceKeys(pos[k], false, 0.01), { refW: 1 });
      tracks.push({ joint: j, jtype: 0, usage: USAGE.POS, weight: 1, ...ep, alias: null });
      report.pos++;
    }
  });
  const motion = { frames, loop: 0, end: [0, 0, 0, 0, 0, 0, 0, 1], groups: [], tracks };
  if (tmpl) {
    motion.loop = template.loop === NO_LOOP ? NO_LOOP : Math.min(tmpl.loop, frames - 1);
    if (keepRoot) { for (const t of tmpl.tracks) if (t.joint === ROOT_JOINT) tracks.push({ ...t, ref: t.ref.slice(), alias: null }); motion.end = tmpl.end.slice(); }
    motion.groups = keepEvents ? tmpl.groups : tmpl.groups.map(() => ({ remap: Array(32).fill(0), events: [[0, frames]] }));
  } else motion.groups = [0, 1, 2, 3].map(() => ({ remap: Array(32).fill(0), events: [[0, frames]] }));
  return { motion, report };
}
