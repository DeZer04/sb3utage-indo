// Checks the posing math of docs/modstudio/js/lmt.js on a character (nothing written):
//   node tools/modstudio/test_pose.mjs <files root> [plNNN]
// 1. DMR joint records at rest (no motion) reproduce the MDL0 bind matrices of their bones.
// 2. Motion tracks decode, and a motion's rotations are close to the rest rotations for most joints (the quaternion
//    convention is right), comparing q and its conjugate.
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { parseRmd } from '../../docs/modstudio/js/rmd.js';
import { listMotions, readMotion, Poser, mul, compose } from '../../docs/modstudio/js/lmt.js';

const [root, pl = 'pl008'] = process.argv.slice(2);
const dir = path.join(root, 'nativeWii', 'rom', 'player', pl);
const model = parseRmd(Arc.parse(new Uint8Array(readFileSync(path.join(dir, pl + '_model.arc')))).members.find(m => m.type === TYPES.RMD).data);
const poser = new Poser(model);
const empty = { tracks: [] };
const rest = poser.pose(empty, 0);
let worst = 0;
model.bones.forEach((b, i) => {
  const a = rest[i], c = poser.bind[i];
  let e = 0;
  for (let k = 0; k < 16; k++) e = Math.max(e, Math.abs(a[k] - c[k]));
  if (poser.recOfBone[i] >= 0) worst = Math.max(worst, e);
});
console.log(`rest pose from joint records vs MDL0 bind: max abs diff ${worst.toExponential(2)} over ${poser.recs.length} records`);
const def = Arc.parse(new Uint8Array(readFileSync(path.join(dir, pl + '_def.arc'))));
const lmt = def.members.find(m => m.type === TYPES.LMT && m.name.endsWith('\\' + pl));
const ms = listMotions(lmt.data);
console.log(`${lmt.name}: ${ms.length} motions`);
let sameSign = 0, conj = 0;
for (const m of ms.slice(0, 20)) {
  const mo = readMotion(lmt.data, m);
  for (const t of mo.tracks) {
    if (t.usage !== 0) continue;
    const ri = poser.byJoint.get(t.joint);
    if (ri === undefined) continue;
    const q = t.keys[0][1], r = poser.restQ[ri];
    const dot = Math.abs(q[0] * r[0] + q[1] * r[1] + q[2] * r[2] + q[3] * r[3]);
    const dotc = Math.abs(-q[0] * r[0] - q[1] * r[1] - q[2] * r[2] + q[3] * r[3]);
    if (dot > dotc + 1e-6) sameSign++; else if (dotc > dot + 1e-6) conj++;
  }
}
console.log(`rotation tracks closer to rest as q: ${sameSign}, as conjugate: ${conj}`);
const mo = readMotion(lmt.data, ms[0]);
const w = poser.pose(mo, 10);
const head = model.bones.findIndex(b => /head/i.test(b.name));
console.log(`motion ${ms[0].index}: ${mo.tracks.length} tracks, ${mo.frames} frames; bone ${model.bones[head >= 0 ? head : 0].name} at frame 10: ` +
  `${Array.from(w[head >= 0 ? head : 0].slice(12, 15), v => v.toFixed(1))}`);
process.exit(worst < 1e-2 && !conj ? 0 : 1);
