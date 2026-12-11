// MT Framework camera list ("\0MCL", type 39c52040): the cuts of a cutscene camera, baked per frame.
//   0x00 "\0MCL", u16 1, u16 0x100, then u32 offsets of the cut records (0 = end of the list)
//   cut record (28 bytes): u32 frames, u32 1, f32 aspect (2.35: cinemascope), u32 offsets of the per-frame arrays:
//     eye position vec3, target position vec3, rotation quaternion xyzw, vertical field of view (degrees)
// Positions are world space (the stage the scene plays on).
import { be16, be32, f32 } from './bin.js';

export const MCL_TYPE = 0x39c52040;
export function isMcl(d) { return d.length > 16 && d[0] === 0 && d[1] === 0x4D && d[2] === 0x43 && d[3] === 0x4C; }

/** -> [{frames, aspect, eye: Float32Array(3n), target: Float32Array(3n), quat: Float32Array(4n), fov: Float32Array(n)}] */
export function parseMcl(d) {
  if (!isMcl(d)) throw new Error('bukan daftar kamera MCL');
  const cuts = [];
  for (let o = 8; o + 4 <= d.length; o += 4) {
    const r = be32(d, o);
    if (!r || r + 28 > d.length) break;
    const n = be32(d, r), aspect = f32(d, r + 8), [pe, pt, pq, pf] = [0, 1, 2, 3].map(k => be32(d, r + 12 + 4 * k));
    if (!n || n > 100000 || pf + 4 * n > d.length) throw new Error('MCL: potongan kamera rusak');
    const arr = (p, k) => { const a = new Float32Array(n * k); for (let i = 0; i < n * k; i++) a[i] = f32(d, p + 4 * i); return a; };
    cuts.push({ frames: n, aspect, eye: arr(pe, 3), target: arr(pt, 3), quat: arr(pq, 4), fov: arr(pf, 1) });
    if (o + 4 >= r) break;           // the table ends where the first record starts
  }
  return cuts;
}

/** a cut's camera at a (fractional) frame: {eye, target, quat, fov}, linear between the baked frames */
export function cameraAt(cut, f) {
  const n = cut.frames, i = Math.max(0, Math.min(n - 1, Math.floor(f))), j = Math.min(n - 1, i + 1), t = Math.max(0, Math.min(1, f - i));
  const lerp = (a, k) => Array.from({ length: k }, (_, c) => a[i * k + c] * (1 - t) + a[j * k + c] * t);
  return { eye: lerp(cut.eye, 3), target: lerp(cut.target, 3), quat: lerp(cut.quat, 4), fov: lerp(cut.fov, 1)[0] };
}
