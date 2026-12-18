// Motion -> .glb -> motion round trip (docs/modstudio/js/animgltf.js + gltf.js), nothing written unless --out:
//   node tools/modstudio/test_animgltf.mjs <extracted disc files/ root> [plNNN ...] [--out DIR]
// For a few motions of each character's battle set: bake on the costume-1 model, export a .glb with the animation,
// read it back, import it into the same slot (root motion and events from the slot) and pose both on every frame:
// every bone's position must agree within 0.2 cm, the frame count, loop and events must come back. --out keeps the
// .glb files (for a look in Blender).
import { readFileSync, writeFileSync, mkdirSync } from 'node:fs';
import path from 'node:path';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { parseRmd } from '../../docs/modstudio/js/rmd.js';
import { Poser } from '../../docs/modstudio/js/lmt.js';
import { readLmt, writeLmt, motionForView, checkMotion, sameMotion } from '../../docs/modstudio/js/lmtdoc.js';
import { exportGlb, readGlb } from '../../docs/modstudio/js/gltf.js';
import { bakeMotion, importMotion, gltfAnimations, quatOfMatrix } from '../../docs/modstudio/js/animgltf.js';
import { mul, invert, compose } from '../../docs/modstudio/js/lmt.js';

/**
 * The same motion the way Blender may write it: every bone's frame turned by its own constant rotation (import
 * "Bone Dir"), the skeleton under an "Armature" node with its own transform, every frame keyed, metres, .gltf with a
 * data URI. Returns readGlb's shape ({json, buffers}).
 */
function blenderish(model, poser, view, seed = 7) {
  let r = seed;
  const rnd = () => { r = (r * 1103515245 + 12345) % 2147483648; return r / 2147483648 - 0.5; };
  const unitQ = q => { const l = Math.hypot(...q); return q.map(c => c / l); };
  const C = model.bones.map(() => compose([0, 0, 0], unitQ([rnd(), rnd(), rnd(), 1.5 + rnd()]), [1, 1, 1]));
  const G = compose([0.1, 0, -0.05], unitQ([0, Math.sin(0.26), 0, Math.cos(0.26)]), [1, 1, 1]);
  const toM = w => { const m = Array.from(w); m[12] /= 100; m[13] /= 100; m[14] /= 100; return m; };
  const frames = view.frames, worlds = [];
  for (let f = -1; f < frames; f++) worlds.push((f < 0 ? poser.bind : poser.pose(view, f)).map((w, i) => mul(mul(G, toM(w)), C[i])));
  const local = (W, i) => { const p = model.bones[i].parent; return mul(invert(p >= 0 ? W[p] : G), W[i]); };
  const nodes = [{ name: 'Armature', translation: [0.1, 0, -0.05], rotation: [0, Math.sin(0.26), 0, Math.cos(0.26)], children: [] }];
  model.bones.forEach((b, i) => {
    const L = local(worlds[0], i);
    nodes.push({ name: b.name, translation: [L[12], L[13], L[14]], rotation: quatOfMatrix(L) });
    (b.parent >= 0 ? (nodes[b.parent + 1].children || (nodes[b.parent + 1].children = [])) : nodes[0].children).push(i + 1);
  });
  const chunks = [], accessors = [], views = [];
  let len = 0;
  const add = (arr, type) => {
    views.push({ buffer: 0, byteOffset: len, byteLength: arr.byteLength }); chunks.push(new Uint8Array(arr.buffer)); len += arr.byteLength;
    accessors.push({ bufferView: views.length - 1, componentType: 5126, count: arr.length / { SCALAR: 1, VEC3: 3, VEC4: 4 }[type], type });
    return accessors.length - 1;
  };
  const times = Float32Array.from({ length: frames }, (_, f) => f / 60), input = add(times, 'SCALAR');
  accessors[input].min = [0]; accessors[input].max = [times[frames - 1]];
  const samplers = [], channels = [];
  model.bones.forEach((b, i) => {
    const t = new Float32Array(frames * 3), q = new Float32Array(frames * 4);
    let prev = null;
    for (let f = 0; f < frames; f++) {
      const L = local(worlds[f + 1], i);
      let qq = quatOfMatrix(L);
      if (prev && prev[0] * qq[0] + prev[1] * qq[1] + prev[2] * qq[2] + prev[3] * qq[3] < 0) qq = qq.map(c => -c);
      prev = qq;
      t.set([L[12], L[13], L[14]], f * 3); q.set(qq, f * 4);
    }
    samplers.push({ input, output: add(t, 'VEC3'), interpolation: 'LINEAR' }); channels.push({ sampler: samplers.length - 1, target: { node: i + 1, path: 'translation' } });
    samplers.push({ input, output: add(q, 'VEC4'), interpolation: 'LINEAR' }); channels.push({ sampler: samplers.length - 1, target: { node: i + 1, path: 'rotation' } });
  });
  const bin = new Uint8Array(len);
  let o = 0; for (const c of chunks) { bin.set(c, o); o += c.length; }
  const json = { asset: { version: '2.0', generator: 'Khronos glTF Blender I/O (test double)' }, scene: 0, scenes: [{ nodes: [0] }], nodes,
    animations: [{ name: 'ArmatureAction', samplers, channels }], accessors, bufferViews: views, buffers: [{ byteLength: len, uri: 'data:application/octet-stream;base64,' + Buffer.from(bin).toString('base64') }] };
  return readGlb(new TextEncoder().encode(JSON.stringify(json)));
}

const args = process.argv.slice(2), out = args.includes('--out') ? args[args.indexOf('--out') + 1] : null;
const [root, ...pls0] = args.filter((a, i) => !a.startsWith('--') && args[i - 1] !== '--out');
const pls = pls0.length ? pls0 : ['pl008', 'pl000'];
if (out) mkdirSync(out, { recursive: true });
let fails = 0, n = 0;
for (const pl of pls) {
  const dir = path.join(root, 'nativeWii', 'rom', 'player', pl);
  const ma = Arc.parse(new Uint8Array(readFileSync(path.join(dir, pl + '_model.arc'))));
  const model = parseRmd((ma.members.find(m => m.type === TYPES.RMD && m.short === pl)).data), poser = new Poser(model);
  const doc = readLmt(Arc.parse(new Uint8Array(readFileSync(path.join(dir, pl + '_def.arc')))).get(`motion\\${pl}\\${pl}`, TYPES.LMT).data);
  const slots = doc.slots.map((m, i) => (m && m.frames > 1 ? i : -1)).filter(i => i >= 0).slice(0, 6);
  for (const idx of slots) {
    const m = doc.slots[idx], view = motionForView(m, idx);
    const baked = bakeMotion(model, poser, view);
    const glb = exportGlb(model, { name: `${pl}_${idx}`, animation: { ...baked, name: `${pl} #${idx}` } });
    if (out) writeFileSync(path.join(out, `${pl}_m${idx}.glb`), glb);
    const g = readGlb(glb);
    const anims = gltfAnimations(g);
    const animated = new Set(g.json.animations[0].channels.map(c => c.target.node));
    const badNode = g.json.nodes.some((nd, i) => animated.has(i) && nd.matrix);
    const { motion, report } = importMotion(g, model, poser, m);
    const probs = checkMotion(motion).filter(p => p.level === 'err');
    // pose both on every frame
    let worst = 0, at = '';
    const back = motionForView(motion, idx);
    for (let f = 0; f < m.frames; f++) {
      const a = poser.pose(view, f), b = poser.pose(back, f);
      for (let i = 0; i < a.length; i++) {
        const d = Math.hypot(a[i][12] - b[i][12], a[i][13] - b[i][13], a[i][14] - b[i][14]);
        if (d > worst) { worst = d; at = `${model.bones[i].name} f${f}`; }
      }
    }
    // the same motion through a Blender-like file (turned bone frames, an armature node): the same result
    let worstB = 0;
    if (idx === slots[0] || idx === slots[2]) {
      const mb = importMotion(blenderish(model, poser, view), model, poser, m, { unit: 100 }).motion, vb = motionForView(mb, idx);
      for (let f = 0; f < m.frames; f++) {
        const a = poser.pose(view, f), b = poser.pose(vb, f);
        for (let i = 0; i < a.length; i++) worstB = Math.max(worstB, Math.hypot(a[i][12] - b[i][12], a[i][13] - b[i][13], a[i][14] - b[i][14]));
      }
    }
    const nd = { ...doc, slots: doc.slots.map((x, i) => (i === idx ? motion : x)) };
    const reread = readLmt(writeLmt(nd));
    const okAll = !badNode && anims.length === 1 && anims[0].frames === m.frames && motion.frames === m.frames && motion.loop === m.loop &&
      JSON.stringify(motion.groups) === JSON.stringify(m.groups) && !probs.length && worst < 0.2 && worstB < 0.2 && !report.missing.length && sameMotion(reread.slots[idx], motion);
    n++;
    if (!okAll) fails++;
    console.log(`${okAll ? 'ok  ' : 'FAIL'} ${pl} #${idx}: ${m.frames} f, glb ${(glb.length / 1024).toFixed(0)} KB, ${report.rot} rot + ${report.pos} pos tracks` +
      `, worst bone ${worst.toFixed(3)} cm (${at})${worstB ? `, Blender-like file ${worstB.toFixed(3)} cm` : ''}${report.missing.length ? ', missing ' + report.missing.join(' ') : ''}${probs.length ? ', ' + probs.map(p => p.text).join('; ') : ''}${badNode ? ', animated node with a matrix' : ''}`);
  }
}
console.log(`${n - fails}/${n} motions round-tripped through .glb`);
process.exit(fails ? 1 : 0);
