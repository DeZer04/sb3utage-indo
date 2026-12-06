// Test accessories as .glb, the way a creator would bring them from Blender (metres, Y-up, facing +Z):
//   node tools/modstudio/make_test_glb.mjs <extracted disc files/ root> <out dir>
//   kasa_hat.glb   a straw kasa with its own texture, a child of the joint node "body_j004" (rigid import)
//   cape.glb       a cape behind Fuma Kotaro's back, skinned to body_j002 / body_j001 / body_j014 / body_j017
//   blade.glb      a long straight blade + guard + grip along +Z (a weapon replacement)
// Only joint names and their bind positions are read from the player's disc (pl008_model_2p); the meshes and the
// textures are generated here.
import { readFileSync, writeFileSync, mkdirSync } from 'node:fs';
import path from 'node:path';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { parseRmd } from '../../docs/modstudio/js/rmd.js';
import { encodePng } from '../../docs/modstudio/js/gltf.js';

const [root, out] = process.argv.slice(2);
mkdirSync(out, { recursive: true });
const model = parseRmd(Arc.parse(new Uint8Array(readFileSync(path.join(root, 'nativeWii/rom/player/pl008/pl008_model_2p.arc')))).members.find(m => m.type === TYPES.RMD).data);
const bindPos = name => { const b = model.bones.find(x => x.name === name); return [b.bind[3], b.bind[7], b.bind[11]]; };
const M = 0.01;

/** a glTF builder: meshes {name, pos, nrm, uv, index, joints?, weights?}, a texture per mesh, nodes */
function glb({ nodes, meshes, skins = [], textures = [] }) {
  const bin = [], views = [], accessors = [];
  let len = 0;
  const view = (b, target) => { const pad = (4 - len % 4) % 4; if (pad) { bin.push(new Uint8Array(pad)); len += pad; } views.push({ buffer: 0, byteOffset: len, byteLength: b.byteLength, ...(target ? { target } : {}) }); bin.push(new Uint8Array(b.buffer, b.byteOffset, b.byteLength)); len += b.byteLength; return views.length - 1; };
  const acc = (a, type, ct, target, extra = {}) => { const n = { SCALAR: 1, VEC2: 2, VEC3: 3, VEC4: 4, MAT4: 16 }[type]; accessors.push({ bufferView: view(a, target), componentType: ct, count: a.length / n, type, ...extra }); return accessors.length - 1; };
  const images = textures.map(t => ({ name: t.name, mimeType: 'image/png', bufferView: view(encodePng(t.rgba, t.w, t.h)) }));
  const json = { asset: { version: '2.0', generator: 'make_test_glb (SB3Utage Mod Studio tests)' }, scene: 0, scenes: [{ nodes: nodes.map((n, i) => i).filter(i => !nodes.some(p => (p.children || []).includes(i))) }], nodes,
    meshes: meshes.map(m => {
      const lo = [1e9, 1e9, 1e9], hi = [-1e9, -1e9, -1e9];
      for (let i = 0; i < m.pos.length; i++) { lo[i % 3] = Math.min(lo[i % 3], m.pos[i]); hi[i % 3] = Math.max(hi[i % 3], m.pos[i]); }
      const attributes = { POSITION: acc(new Float32Array(m.pos), 'VEC3', 5126, 34962, { min: lo, max: hi }), NORMAL: acc(new Float32Array(m.nrm), 'VEC3', 5126, 34962), TEXCOORD_0: acc(new Float32Array(m.uv), 'VEC2', 5126, 34962) };
      if (m.joints) { attributes.JOINTS_0 = acc(new Uint8Array(m.joints), 'VEC4', 5121, 34962); attributes.WEIGHTS_0 = acc(new Float32Array(m.weights), 'VEC4', 5126, 34962); }
      return { name: m.name, primitives: [{ attributes, indices: acc(new Uint16Array(m.index), 'SCALAR', 5123, 34963), material: m.material ?? 0 }] };
    }),
    materials: textures.length ? textures.map((t, i) => ({ name: t.name, pbrMetallicRoughness: { baseColorTexture: { index: i }, metallicFactor: 0, roughnessFactor: 1 }, ...(t.alpha ? { alphaMode: 'MASK' } : {}), ...(t.double ? { doubleSided: true } : {}) })) : [{ name: 'plain' }],
    ...(textures.length ? { textures: textures.map((t, i) => ({ source: i, sampler: 0 })), images, samplers: [{ magFilter: 9729, minFilter: 9987 }] } : {}),
    accessors, bufferViews: views, buffers: [{ byteLength: 0 }] };
  if (skins.length) json.skins = skins.map(s => ({ joints: s.joints, inverseBindMatrices: acc(new Float32Array(s.ibm), 'MAT4', 5126) }));
  const pad = (4 - len % 4) % 4; json.buffers[0].byteLength = len + pad;
  const js = new TextEncoder().encode(JSON.stringify(json)), jp = (4 - js.length % 4) % 4;
  const total = 12 + 8 + js.length + jp + 8 + len + pad, b = new Uint8Array(total), dv = new DataView(b.buffer);
  dv.setUint32(0, 0x46546C67, true); dv.setUint32(4, 2, true); dv.setUint32(8, total, true); dv.setUint32(12, js.length + jp, true); dv.setUint32(16, 0x4E4F534A, true);
  b.set(js, 20); b.fill(32, 20 + js.length, 20 + js.length + jp);
  let o = 20 + js.length + jp; dv.setUint32(o, len + pad, true); dv.setUint32(o + 4, 0x004E4942, true); o += 8;
  for (const x of bin) { b.set(x, o); o += x.length; }
  return b;
}
function texture(w, h, f) { const rgba = new Uint8Array(w * h * 4); for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) rgba.set(f(x / w, y / h), 4 * (y * w + x)); return { rgba, w, h }; }

// ---------------------------------------------------------------------------------------------- kasa hat (rigid)
{
  const P = [], N = [], U = [], I = [];
  const seg = 32, R = 0.24, H = 0.13, lip = 0.012;
  // top cone: apex at (0, H, 0), brim ring at radius R, y 0 (local to the head joint: lifted below)
  for (let s = 0; s <= seg; s++) {
    const a = 2 * Math.PI * s / seg, c = Math.cos(a), sn = Math.sin(a), ny = R / Math.hypot(R, H), nr = H / Math.hypot(R, H);
    P.push(0, H, 0, R * c, 0, R * sn); N.push(nr * c * 0.2, 1, nr * sn * 0.2, nr * c, ny, nr * sn);
    U.push(0.5, 0.5, 0.5 + 0.48 * c, 0.5 + 0.48 * sn);
  }
  for (let s = 0; s < seg; s++) { const a = 2 * s, b = 2 * (s + 1); I.push(a, b + 1, a + 1); }        // counter-clockwise from above / outside
  // underside (seen from below)
  const base = P.length / 3;
  for (let s = 0; s <= seg; s++) { const a = 2 * Math.PI * s / seg, c = Math.cos(a), sn = Math.sin(a); P.push(0, H * 0.55, 0, R * c, -lip, R * sn); N.push(0, -1, 0, 0, -1, 0); U.push(0.5, 0.5, 0.5 + 0.3 * c, 0.5 + 0.3 * sn); }
  for (let s = 0; s < seg; s++) { const a = base + 2 * s, b = base + 2 * (s + 1); I.push(a, a + 1, b + 1); }
  // the hat sits on the head: the joint is at the neck top (body_j004, 162 cm); the brim at +11 cm
  const local = P.map((v, i) => (i % 3 === 1 ? v + 0.11 : v));
  const tex = texture(256, 256, (u, v) => {
    const dx = u - 0.5, dy = v - 0.5, r = Math.hypot(dx, dy), a = Math.atan2(dy, dx);
    if (r > 0.36 && r < 0.40) return [150, 24, 28, 255];                                     // red band
    const ring = 0.5 + 0.5 * Math.sin(r * 160), spoke = 0.5 + 0.5 * Math.sin(a * 48);
    const k = 0.75 + 0.25 * ring * spoke;
    return [Math.round(196 * k), Math.round(160 * k), Math.round(92 * k), 255];
  });
  const head = bindPos('body_j004');
  const nodes = [{ name: 'body_j004', translation: head.map(v => v * M), children: [1] }, { name: 'kasa', mesh: 0, translation: [0, 0, 0] }];
  writeFileSync(path.join(out, 'kasa_hat.glb'), glb({ nodes, meshes: [{ name: 'kasa', pos: local, nrm: N, uv: U, index: I }], textures: [{ name: 'kasa_straw', ...tex }] }));
}

// ---------------------------------------------------------------------------------------------- cape (skinned)
{
  const J = ['body_j002', 'body_j001', 'body_j014', 'body_j017'], jp = J.map(bindPos);
  const P = [], N = [], U = [], I = [], JI = [], W = [];
  const cols = 12, rows = 14, top = 146, bottom = 62;
  for (let r = 0; r <= rows; r++) for (let c = 0; c <= cols; c++) {
    const v = r / rows, u = c / cols, y = top + (bottom - top) * v, half = 16 + 14 * v, x = (u - 0.5) * 2 * half;
    const z = -11 - 6 * v - 3 * Math.cos((u - 0.5) * Math.PI) * (0.3 + v);                  // behind the back, flaring
    P.push(x * M, y * M, z * M); N.push(0, 0, -1); U.push(u, v);
    // weights: chest at the top, the waist in the middle, the thigh on each side at the bottom
    let w = [0, 0, 0, 0];
    if (y > 130) w = [1, 0, 0, 0];
    else if (y > 100) { const t = (130 - y) / 30; w = [1 - t, t, 0, 0]; }
    else { const t = Math.min(1, (100 - y) / 30), side = x < 0 ? 2 : 3; w = [0, 1 - t * 0.7, 0, 0]; w[side] = t * 0.7; }
    JI.push(...w.map((x, k) => (x ? k : 0))); W.push(...w);
  }
  for (let r = 0; r < rows; r++) for (let c = 0; c < cols; c++) {
    const a = r * (cols + 1) + c, b = a + 1, d = a + cols + 1, e = d + 1;
    I.push(a, d, b, b, d, e);                                                                // facing -Z (outwards, behind him)
  }
  const tex = texture(128, 256, (u, v) => { const edge = u < 0.04 || u > 0.96 || v > 0.95; const k = 0.85 + 0.15 * Math.sin(v * 60); return edge ? [210, 170, 60, 255] : [Math.round(70 * k), Math.round(18 * k), Math.round(24 * k), 255]; });
  // an armature root holding the joints (as Blender writes it), then the skinned mesh
  const nodes = J.map((n, i) => ({ name: n, translation: jp[i].map(v => v * M) }));
  nodes.push({ name: 'cape', mesh: 0, skin: 0 }, { name: 'Armature', children: [0, 1, 2, 3, 4] });
  const ibm = []; for (const p of jp) ibm.push(1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, -p[0] * M, -p[1] * M, -p[2] * M, 1);
  writeFileSync(path.join(out, 'cape.glb'), glb({ nodes, meshes: [{ name: 'cape', pos: P, nrm: N, uv: U, index: I, joints: JI, weights: W }], skins: [{ joints: [0, 1, 2, 3], ibm }], textures: [{ name: 'cape_cloth', double: true, ...tex }] }));
}

// ---------------------------------------------------------------------------------------------- blade (weapon)
{
  const P = [], N = [], U = [], I = [];
  const quad = (a, b, c, d, n, uv) => { const k = P.length / 3; P.push(...a, ...b, ...c, ...d); for (let i = 0; i < 4; i++) N.push(...n); U.push(...uv); I.push(k, k + 1, k + 2, k, k + 2, k + 3); };
  const box = (x0, x1, y0, y1, z0, z1, v0, v1) => {
    quad([x1, y0, z0], [x1, y1, z0], [x1, y1, z1], [x1, y0, z1], [1, 0, 0], [0, v0, 0.5, v0, 0.5, v1, 0, v1]);
    quad([x0, y0, z1], [x0, y1, z1], [x0, y1, z0], [x0, y0, z0], [-1, 0, 0], [0, v1, 0.5, v1, 0.5, v0, 0, v0]);
    quad([x0, y1, z0], [x0, y1, z1], [x1, y1, z1], [x1, y1, z0], [0, 1, 0], [0.5, v0, 1, v0, 1, v1, 0.5, v1]);
    quad([x0, y0, z1], [x0, y0, z0], [x1, y0, z0], [x1, y0, z1], [0, -1, 0], [0.5, v1, 1, v1, 1, v0, 0.5, v0]);
    quad([x0, y0, z1], [x1, y0, z1], [x1, y1, z1], [x0, y1, z1], [0, 0, 1], [0, v1, 1, v1, 1, v1, 0, v1]);
    quad([x1, y0, z0], [x0, y0, z0], [x0, y1, z0], [x1, y1, z0], [0, 0, -1], [0, v0, 1, v0, 1, v0, 0, v0]);
  };
  box(-0.006, 0.006, -0.03, 0.03, -0.17, -0.02, 0.85, 1.0);      // grip
  box(-0.03, 0.03, -0.06, 0.06, -0.02, 0.0, 0.75, 0.85);         // guard
  box(-0.004, 0.004, -0.022, 0.022, 0.0, 0.62, 0.0, 0.75);       // blade
  const tex = texture(64, 256, (u, v) => v > 0.85 ? [40, 30, 26, 255] : v > 0.75 ? [190, 150, 40, 255] : [Math.round(200 + 40 * u), 210, 225, 255]);
  writeFileSync(path.join(out, 'blade.glb'), glb({ nodes: [{ name: 'blade', mesh: 0 }], meshes: [{ name: 'blade', pos: P, nrm: N, uv: U, index: I }], textures: [{ name: 'blade_steel', ...tex }] }));
}
console.log('wrote kasa_hat.glb, cape.glb, blade.glb to', out);
