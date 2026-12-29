// A small glTF writer for the studio's test files: meshes with a picture each, joints and weights, as Blender writes them.
import { encodePng } from '../../docs/modstudio/js/gltf.js';

/**
 * a glTF builder: meshes {name, pos, nrm, uv?, index, joints?, weights?, material?}, nodes, skins; textures = its materials: a
 * picture {name, rgba, w, h, alpha?, double?} or, without rgba, a plain colour {name, colour: [r, g, b, 1]}
 */
export function glb({ nodes, meshes, skins = [], textures = [] }) {
  const bin = [], views = [], accessors = [];
  let len = 0;
  const view = (b, target) => { const pad = (4 - len % 4) % 4; if (pad) { bin.push(new Uint8Array(pad)); len += pad; } views.push({ buffer: 0, byteOffset: len, byteLength: b.byteLength, ...(target ? { target } : {}) }); bin.push(new Uint8Array(b.buffer, b.byteOffset, b.byteLength)); len += b.byteLength; return views.length - 1; };
  const acc = (a, type, ct, target, extra = {}) => { const n = { SCALAR: 1, VEC2: 2, VEC3: 3, VEC4: 4, MAT4: 16 }[type]; accessors.push({ bufferView: view(a, target), componentType: ct, count: a.length / n, type, ...extra }); return accessors.length - 1; };
  const pics = textures.filter(t => t.rgba), images = pics.map(t => ({ name: t.name, mimeType: 'image/png', bufferView: view(encodePng(t.rgba, t.w, t.h)) }));
  const json = { asset: { version: '2.0', generator: 'make_test_glb (SB3Utage Mod Studio tests)' }, scene: 0, scenes: [{ nodes: nodes.map((n, i) => i).filter(i => !nodes.some(p => (p.children || []).includes(i))) }], nodes,
    meshes: meshes.map(m => {
      const lo = [1e9, 1e9, 1e9], hi = [-1e9, -1e9, -1e9];
      for (let i = 0; i < m.pos.length; i++) { lo[i % 3] = Math.min(lo[i % 3], m.pos[i]); hi[i % 3] = Math.max(hi[i % 3], m.pos[i]); }
      const attributes = { POSITION: acc(new Float32Array(m.pos), 'VEC3', 5126, 34962, { min: lo, max: hi }), NORMAL: acc(new Float32Array(m.nrm), 'VEC3', 5126, 34962) };
      if (m.uv) attributes.TEXCOORD_0 = acc(new Float32Array(m.uv), 'VEC2', 5126, 34962);
      if (m.joints) { attributes.JOINTS_0 = acc(new Uint8Array(m.joints), 'VEC4', 5121, 34962); attributes.WEIGHTS_0 = acc(new Float32Array(m.weights), 'VEC4', 5126, 34962); }
      return { name: m.name, primitives: [{ attributes, indices: m.pos.length / 3 > 65535 ? acc(new Uint32Array(m.index), 'SCALAR', 5125, 34963) : acc(new Uint16Array(m.index), 'SCALAR', 5123, 34963), material: m.material ?? 0 }] };
    }),
    materials: textures.length ? textures.map(t => ({ name: t.name, pbrMetallicRoughness: { ...(t.rgba ? { baseColorTexture: { index: pics.indexOf(t) } } : { baseColorFactor: t.colour }), metallicFactor: 0, roughnessFactor: 1 }, ...(t.alpha ? { alphaMode: 'MASK' } : {}), ...(t.double ? { doubleSided: true } : {}) })) : [{ name: 'plain' }],
    ...(pics.length ? { textures: pics.map((t, i) => ({ source: i, sampler: 0 })), images, samplers: [{ magFilter: 9729, minFilter: 9987 }] } : {}),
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
export function texture(w, h, f) { const rgba = new Uint8Array(w * h * 4); for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) rgba.set(f(x / w, y / h), 4 * (y * w + x)); return { rgba, w, h }; }
