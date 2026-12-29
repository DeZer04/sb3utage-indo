// glTF 2.0 (.glb) for the Mod Studio, written for it (no third-party code):
//   exportGlb(model, opts)  a model (rmd.js parseRmd) as a skinned glTF: one mesh with a primitive per draw
//                           (object x material), the skeleton with the game's joint names and inverse binds, skin
//                           weights from NodeMix, materials with their colour texture as an embedded PNG;
//                           opts.animation (animgltf.js bakeMotion) adds the motion as one glTF animation;
//   readGlb(bytes)          a .glb (or .gltf with embedded data URIs) -> {json, bin, images};
//   gltfPrimitives(gltf)    every primitive in the file's rest pose: positions / normals / UVs / colours / indices
//                           (counter-clockwise), skin joints as node names, the parent joint of rigid ones, material.
// Units: the game works in centimetres, glTF in metres. Export scales by 0.01 (a 180 cm character is 1.8 m in
// Blender) and marks the file (asset.extras.sb3u.unit = 100); import scales by 100 unless told otherwise.
// Axes: both are Y-up with the character facing +Z, so nothing is rotated.
import { zlibSync, unzlibSync, strToU8, strFromU8 } from '../vendor/fflate-0.8.2/fflate.esm.js';
import { colourStage } from './gx.js';

const UNIT = 0.01;           // game cm -> glTF m

// ------------------------------------------------------------------------------------------------ PNG (RGBA8)
const CRC = (() => { const t = new Uint32Array(256); for (let n = 0; n < 256; n++) { let c = n; for (let k = 0; k < 8; k++) c = c & 1 ? 0xEDB88320 ^ (c >>> 1) : c >>> 1; t[n] = c >>> 0; } return t; })();
const crc32 = (b, s = 0, e = b.length) => { let c = 0xFFFFFFFF; for (let i = s; i < e; i++) c = CRC[(c ^ b[i]) & 255] ^ (c >>> 8); return (c ^ 0xFFFFFFFF) >>> 0; };
const u32be = (b, o, v) => { b[o] = v >>> 24; b[o + 1] = v >>> 16; b[o + 2] = v >>> 8; b[o + 3] = v; };
/** RGBA8 -> PNG bytes (filter 0, zlib level 6) */
export function encodePng(rgba, w, h) {
  const raw = new Uint8Array((w * 4 + 1) * h);
  for (let y = 0; y < h; y++) raw.set(rgba.subarray(y * w * 4, (y + 1) * w * 4), y * (w * 4 + 1) + 1);
  const idat = zlibSync(raw, { level: 6 });
  const chunk = (type, data) => { const c = new Uint8Array(12 + data.length); u32be(c, 0, data.length); c.set(strToU8(type), 4); c.set(data, 8); u32be(c, 8 + data.length, crc32(c, 4, 8 + data.length)); return c; };
  const ihdr = new Uint8Array(13); u32be(ihdr, 0, w); u32be(ihdr, 4, h); ihdr[8] = 8; ihdr[9] = 6;
  const parts = [new Uint8Array([137, 80, 78, 71, 13, 10, 26, 10]), chunk('IHDR', ihdr), chunk('IDAT', idat), chunk('IEND', new Uint8Array(0))];
  const out = new Uint8Array(parts.reduce((n, p) => n + p.length, 0));
  let o = 0; for (const p of parts) { out.set(p, o); o += p.length; }
  return out;
}
/** PNG (8-bit grey / grey+alpha / RGB / RGBA / palette, not interlaced) -> {rgba, w, h}; for Node (browsers decode natively) */
export function decodePng(b) {
  const be = o => ((b[o] << 24) | (b[o + 1] << 16) | (b[o + 2] << 8) | b[o + 3]) >>> 0;
  let p = 8, w = 0, h = 0, depth = 0, ct = 0, inter = 0, pal = null, trns = null;
  const idat = [];
  while (p < b.length) {
    const n = be(p), type = strFromU8(b.subarray(p + 4, p + 8)), d = b.subarray(p + 8, p + 8 + n);
    if (type === 'IHDR') { w = be(p + 8); h = be(p + 12); depth = d[8]; ct = d[9]; inter = d[12]; }
    else if (type === 'PLTE') pal = d; else if (type === 'tRNS') trns = d; else if (type === 'IDAT') idat.push(d); else if (type === 'IEND') break;
    p += 12 + n;
  }
  if (depth !== 8 || inter) throw new Error('PNG ini tidak didukung (harus 8-bit, tanpa interlace)');
  const ch = { 0: 1, 2: 3, 3: 1, 4: 2, 6: 4 }[ct], bpp = ch, stride = w * bpp;
  const z = new Uint8Array(idat.reduce((n, x) => n + x.length, 0)); let o = 0; for (const x of idat) { z.set(x, o); o += x.length; }
  const raw = unzlibSync(z), px = new Uint8Array(stride * h);
  for (let y = 0; y < h; y++) {
    const f = raw[y * (stride + 1)], src = raw.subarray(y * (stride + 1) + 1, (y + 1) * (stride + 1)), row = px.subarray(y * stride, (y + 1) * stride), up = y ? px.subarray((y - 1) * stride, y * stride) : null;
    for (let i = 0; i < stride; i++) {
      const a = i >= bpp ? row[i - bpp] : 0, c = up ? up[i] : 0, cc = up && i >= bpp ? up[i - bpp] : 0;
      let v = src[i];
      if (f === 1) v += a; else if (f === 2) v += c; else if (f === 3) v += (a + c) >> 1;
      else if (f === 4) { const pp = a + c - cc, pa = Math.abs(pp - a), pb = Math.abs(pp - c), pc = Math.abs(pp - cc); v += pa <= pb && pa <= pc ? a : pb <= pc ? c : cc; }
      row[i] = v;
    }
  }
  const rgba = new Uint8Array(w * h * 4);
  for (let i = 0; i < w * h; i++) {
    let r, g, bl, al = 255;
    if (ct === 0) { r = g = bl = px[i]; } else if (ct === 4) { r = g = bl = px[2 * i]; al = px[2 * i + 1]; }
    else if (ct === 2) { r = px[3 * i]; g = px[3 * i + 1]; bl = px[3 * i + 2]; } else if (ct === 6) { r = px[4 * i]; g = px[4 * i + 1]; bl = px[4 * i + 2]; al = px[4 * i + 3]; }
    else { const k = px[i]; r = pal[3 * k]; g = pal[3 * k + 1]; bl = pal[3 * k + 2]; al = trns && k < trns.length ? trns[k] : 255; }
    rgba.set([r, g, bl, al], 4 * i);
  }
  return { rgba, w, h };
}

// ------------------------------------------------------------------------------------------------ export
/**
 * the layer of a material that carries the colour (as mdl0build.js colourLayer: the stage gx.js colourStage finds, the
 * _BM of the METAL / ALPHA materials and not their _MM shine mask), else a _BM / _MM, else the first
 */
export function colourLayerOf(mat) {
  const st = colourStage(mat.gx);
  if (st >= 0) { const L = mat.layers.find(l => l.map === mat.gx.stages[st].map); if (L) return L; }
  return mat.layers.find(l => /_BM\d*$/i.test(l.tex)) || mat.layers.find(l => /_MM\d*$/i.test(l.tex)) || mat.layers[0] || null;
}
const m34to44 = m => [m[0], m[4], m[8], 0, m[1], m[5], m[9], 0, m[2], m[6], m[10], 0, m[3], m[7], m[11], 1];   // row 3x4 -> column-major 4x4
function inv34(m) {
  const [a, b, c, d, e, f, g, h, i, j, k, l] = m;
  const A = f * k - g * j, B = -(e * k - g * i), C = e * j - f * i, det = a * A + b * B + c * C;
  if (Math.abs(det) < 1e-12) return [1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0];
  const r = 1 / det;
  const R = [A * r, -(b * k - c * j) * r, (b * g - c * f) * r, 0, B * r, (a * k - c * i) * r, -(a * g - c * e) * r, 0, C * r, -(a * j - b * i) * r, (a * f - b * e) * r, 0];
  R[3] = -(R[0] * d + R[1] * h + R[2] * l); R[7] = -(R[4] * d + R[5] * h + R[6] * l); R[11] = -(R[8] * d + R[9] * h + R[10] * l);
  return R;
}
const mul34 = (a, b) => [0, 1, 2].flatMap(r => [0, 1, 2, 3].map(c => a[4 * r] * b[c] + a[4 * r + 1] * b[4 + c] + a[4 * r + 2] * b[8 + c] + (c === 3 ? a[4 * r + 3] : 0)));
const scaleT = m => { const o = m.slice(); o[3] *= UNIT; o[7] *= UNIT; o[11] *= UNIT; return o; };

/**
 * model: parseRmd() result. opts: {name, textures: Map(texture name -> {rgba, w, h}), hidden: Set(object index)}.
 * Returns the .glb bytes.
 */
export function exportGlb(model, opts = {}) {
  const name = opts.name || 'model';
  const bin = [], views = [], accessors = [];
  let binLen = 0;
  const addView = (bytes, target) => {
    const pad = (4 - (binLen % 4)) % 4; if (pad) { bin.push(new Uint8Array(pad)); binLen += pad; }
    views.push({ buffer: 0, byteOffset: binLen, byteLength: bytes.byteLength, ...(target ? { target } : {}) });
    bin.push(new Uint8Array(bytes.buffer, bytes.byteOffset, bytes.byteLength)); binLen += bytes.byteLength;
    return views.length - 1;
  };
  const addAcc = (arr, type, ctype, target, extra = {}) => {
    const n = { SCALAR: 1, VEC2: 2, VEC3: 3, VEC4: 4, MAT4: 16 }[type];
    accessors.push({ bufferView: addView(arr, target), componentType: ctype, count: arr.length / n, type, ...extra });
    return accessors.length - 1;
  };
  // skeleton: node i = bone i (local matrix), inverse binds
  const nodes = model.bones.map(b => ({ name: b.name }));
  const roots = [];
  const anim = opts.animation || null;
  model.bones.forEach((b, i) => {
    const local = b.parent >= 0 ? mul34(inv34(model.bones[b.parent].bind), b.bind) : b.bind.slice();
    const rest = anim && anim.rest.get(i);
    if (rest) {          // an animated node has TRS (glTF: no matrix on a node an animation targets)
      nodes[i].translation = rest.t.map(v => v * UNIT); nodes[i].rotation = rest.r;
      if (rest.s.some(v => Math.abs(v - 1) > 1e-4)) nodes[i].scale = rest.s;
    } else nodes[i].matrix = m34to44(scaleT(local));
    if (b.parent >= 0) (nodes[b.parent].children || (nodes[b.parent].children = [])).push(i); else roots.push(i);
  });
  const ibm = new Float32Array(16 * model.bones.length);
  model.bones.forEach((b, i) => ibm.set(m34to44(scaleT(inv34(b.bind))), 16 * i));
  const ibmAcc = addAcc(ibm, 'MAT4', 5126);
  // materials and their colour textures
  const images = [], textures = [], materials = [], matOf = new Map(), imgOf = new Map();
  const texIndex = tname => {
    if (imgOf.has(tname)) return imgOf.get(tname);
    const t = opts.textures && opts.textures.get(tname);
    if (!t) return -1;
    images.push({ name: tname, mimeType: 'image/png', bufferView: addView(encodePng(t.rgba, t.w, t.h)) });
    textures.push({ source: images.length - 1, sampler: 0, name: tname });
    imgOf.set(tname, textures.length - 1);
    return textures.length - 1;
  };
  const material = (mat, xlu) => {
    const key = mat.index + (xlu ? 'x' : '');
    if (matOf.has(key)) return matOf.get(key);
    const L = colourLayerOf(mat), ti = L ? texIndex(L.tex) : -1;
    const ac = mat.gx && mat.gx.alphaCmp, test = ac && ac.set && !(ac.comp0 === 7 && ac.comp1 === 7);
    const m = { name: mat.name, pbrMetallicRoughness: { baseColorFactor: [1, 1, 1, 1], metallicFactor: 0, roughnessFactor: 1, ...(ti >= 0 ? { baseColorTexture: { index: ti } } : {}) },
      doubleSided: mat.cull === 0, extras: { sb3u: { material: mat.name, colourTexture: L ? L.tex : null } } };
    if (xlu || mat.xlu || (mat.gx && mat.gx.blend && mat.gx.blend.enable)) m.alphaMode = 'BLEND'; else if (test) { m.alphaMode = 'MASK'; m.alphaCutoff = 0.5; }
    materials.push(m); matOf.set(key, materials.length - 1);
    return materials.length - 1;
  };
  // one primitive per draw
  const prims = [];
  const draws = model.draws.length ? model.draws : model.objects.map(o => ({ mat: model.materials[0] ? model.materials[0].index : 0, obj: o.index, xlu: false }));
  const done = new Set();
  for (const d of draws) {
    const o = model.objects.find(x => x.index === d.obj), mat = model.materials.find(x => x.index === d.mat);
    if (!o || !mat || done.has(o.index + ':' + mat.index) || (opts.hidden && opts.hidden.has(o.index))) continue;
    done.add(o.index + ':' + mat.index);
    const g = o.geometry, nv = g.pos.length / 3;
    const pos = new Float32Array(nv * 3); for (let i = 0; i < pos.length; i++) pos[i] = g.pos[i] * UNIT;
    const lo = [1e9, 1e9, 1e9], hi = [-1e9, -1e9, -1e9];
    for (let i = 0; i < pos.length; i++) { lo[i % 3] = Math.min(lo[i % 3], pos[i]); hi[i % 3] = Math.max(hi[i % 3], pos[i]); }
    const attributes = { POSITION: addAcc(pos, 'VEC3', 5126, 34962, { min: lo, max: hi }) };
    if (g.nrm) attributes.NORMAL = addAcc(new Float32Array(g.nrm), 'VEC3', 5126, 34962);
    if (g.uv) attributes.TEXCOORD_0 = addAcc(new Float32Array(g.uv), 'VEC2', 5126, 34962);
    if (g.uv1) attributes.TEXCOORD_1 = addAcc(new Float32Array(g.uv1), 'VEC2', 5126, 34962);
    if (g.col) attributes.COLOR_0 = addAcc(new Float32Array(g.col), 'VEC4', 5126, 34962);
    attributes.JOINTS_0 = addAcc(new Uint16Array(g.skinI), 'VEC4', 5123, 34962);
    attributes.WEIGHTS_0 = addAcc(new Float32Array(g.skinW), 'VEC4', 5126, 34962);
    const idx = nv > 65535 ? new Uint32Array(g.index) : new Uint16Array(g.index);
    prims.push({ attributes, indices: addAcc(idx, 'SCALAR', nv > 65535 ? 5125 : 5123, 34963), material: material(mat, d.xlu), mode: 4,
      extras: { sb3u: { object: o.name, objectIndex: o.index } } });
  }
  const meshNode = nodes.length;
  nodes.push({ name, mesh: 0, skin: 0 });
  let animations;
  if (anim) {
    const times = Float32Array.from({ length: anim.frames }, (_, f) => f / anim.fps);
    const input = addAcc(times, 'SCALAR', 5126, undefined, { min: [0], max: [times[times.length - 1]] });
    const samplers = [], channels = [];
    for (const b of anim.bones) {
      const t = Float32Array.from(b.t, v => v * UNIT);
      samplers.push({ input, output: addAcc(t, 'VEC3', 5126), interpolation: 'LINEAR' });
      channels.push({ sampler: samplers.length - 1, target: { node: b.node, path: 'translation' } });
      samplers.push({ input, output: addAcc(b.r, 'VEC4', 5126), interpolation: 'LINEAR' });
      channels.push({ sampler: samplers.length - 1, target: { node: b.node, path: 'rotation' } });
    }
    animations = [{ name: anim.name || 'motion', samplers, channels, extras: { sb3u: { fps: anim.fps, frames: anim.frames, ...(anim.extras || {}) } } }];
  }
  const json = {
    asset: { version: '2.0', generator: 'SB3Utage Mod Studio', extras: { sb3u: { unit: 1 / UNIT, model: name, note: 'Sengoku BASARA 3 Utage model; joints keep the game names' } } },
    scene: 0, scenes: [{ name, nodes: [...roots, meshNode] }], nodes,
    meshes: [{ name, primitives: prims }], skins: [{ name: name + '_skeleton', joints: model.bones.map((_, i) => i), inverseBindMatrices: ibmAcc, ...(roots.length === 1 ? { skeleton: roots[0] } : {}) }],
    ...(animations ? { animations } : {}),
    accessors, bufferViews: views, buffers: [{ byteLength: 0 }],
    ...(materials.length ? { materials } : {}), ...(textures.length ? { textures, images, samplers: [{ magFilter: 9729, minFilter: 9987, wrapS: 10497, wrapT: 10497 }] } : {}),
  };
  const binPad = (4 - (binLen % 4)) % 4;
  json.buffers[0].byteLength = binLen + binPad;
  const js = strToU8(JSON.stringify(json)), jsPad = (4 - (js.length % 4)) % 4;
  const total = 12 + 8 + js.length + jsPad + 8 + binLen + binPad;
  const out = new Uint8Array(total), dv = new DataView(out.buffer);
  dv.setUint32(0, 0x46546C67, true); dv.setUint32(4, 2, true); dv.setUint32(8, total, true);
  dv.setUint32(12, js.length + jsPad, true); dv.setUint32(16, 0x4E4F534A, true);
  out.set(js, 20); out.fill(0x20, 20 + js.length, 20 + js.length + jsPad);
  let o = 20 + js.length + jsPad;
  dv.setUint32(o, binLen + binPad, true); dv.setUint32(o + 4, 0x004E4942, true); o += 8;
  for (const b of bin) { out.set(b, o); o += b.length; }
  return out;
}

// ------------------------------------------------------------------------------------------------ import
/** .glb or .gltf (with data: URIs) -> {json, buffers: [Uint8Array]} */
export function readGlb(bytes) {
  const dv = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  let json, bin = null;
  if (!bytes.length) throw new Error('File ini kosong (0 byte). Unduh atau salin ulang filenya.');
  if (bytes.length >= 12 && dv.getUint32(0, true) === 0x46546C67) {
    if (dv.getUint32(4, true) !== 2) throw new Error('glTF ini bukan versi 2.0');
    let p = 12;
    while (p + 8 <= bytes.length) {
      const len = dv.getUint32(p, true), type = dv.getUint32(p + 4, true), d = bytes.subarray(p + 8, p + 8 + len);
      if (type === 0x4E4F534A) json = JSON.parse(strFromU8(d)); else if (type === 0x004E4942) bin = d;
      p += 8 + len;
    }
  } else try { json = JSON.parse(strFromU8(bytes)); } catch { json = null; }
  if (!json || !json.asset || !/^2\./.test(json.asset.version || '')) throw new Error('Bukan file glTF 2.0.');
  const buffers = (json.buffers || []).map((b, i) => {
    if (b.uri === undefined) { if (i === 0 && bin) return bin; throw new Error('buffer glTF tidak ada'); }
    const m = /^data:[^;]*;base64,(.*)$/.exec(b.uri);
    if (!m) throw new Error('glTF dengan file .bin terpisah: ekspor dari Blender sebagai "glTF Binary (.glb)".');
    const s = atob(m[1]), u = new Uint8Array(s.length); for (let k = 0; k < s.length; k++) u[k] = s.charCodeAt(k);
    return u;
  });
  return { json, buffers };
}
const NCOMP = { SCALAR: 1, VEC2: 2, VEC3: 3, VEC4: 4, MAT4: 16 };
/** an accessor as a Float32Array (normalized integers scaled to 0..1 / -1..1) or the integers (ints = true) */
export function accessor(g, i, ints = false) {
  const a = g.json.accessors[i];
  if (a.sparse) throw new Error('accessor glTF "sparse" belum didukung (matikan Shape Keys / kompresi di Blender)');
  const n = NCOMP[a.type], count = a.count, out = ints ? new Uint32Array(count * n) : new Float32Array(count * n);
  if (a.bufferView === undefined) return out;
  const v = g.json.bufferViews[a.bufferView], buf = g.buffers[v.buffer];
  const size = { 5120: 1, 5121: 1, 5122: 2, 5123: 2, 5125: 4, 5126: 4 }[a.componentType];
  const stride = v.byteStride || size * n, base = (v.byteOffset || 0) + (a.byteOffset || 0);
  const dv = new DataView(buf.buffer, buf.byteOffset, buf.byteLength);
  for (let e = 0; e < count; e++) for (let k = 0; k < n; k++) {
    const o = base + e * stride + k * size;
    let x;
    switch (a.componentType) {
      case 5120: x = dv.getInt8(o); if (a.normalized && !ints) x = Math.max(x / 127, -1); break;
      case 5121: x = dv.getUint8(o); if (a.normalized && !ints) x /= 255; break;
      case 5122: x = dv.getInt16(o, true); if (a.normalized && !ints) x = Math.max(x / 32767, -1); break;
      case 5123: x = dv.getUint16(o, true); if (a.normalized && !ints) x /= 65535; break;
      case 5125: x = dv.getUint32(o, true); break;
      default: x = dv.getFloat32(o, true);
    }
    out[e * n + k] = x;
  }
  return out;
}
const I44 = [1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1];
function mul44(a, b) { const o = new Array(16).fill(0); for (let c = 0; c < 4; c++) for (let r = 0; r < 4; r++) for (let k = 0; k < 4; k++) o[c * 4 + r] += a[k * 4 + r] * b[c * 4 + k]; return o; }
function trs(n) {
  if (n.matrix) return n.matrix.slice();
  const [x, y, z, w] = n.rotation || [0, 0, 0, 1], [sx, sy, sz] = n.scale || [1, 1, 1], [tx, ty, tz] = n.translation || [0, 0, 0];
  return [(1 - 2 * (y * y + z * z)) * sx, 2 * (x * y + z * w) * sx, 2 * (x * z - y * w) * sx, 0,
    2 * (x * y - z * w) * sy, (1 - 2 * (x * x + z * z)) * sy, 2 * (y * z + x * w) * sy, 0,
    2 * (x * z + y * w) * sz, 2 * (y * z - x * w) * sz, (1 - 2 * (x * x + y * y)) * sz, 0, tx, ty, tz, 1];
}
const tp = (m, x, y, z) => [m[0] * x + m[4] * y + m[8] * z + m[12], m[1] * x + m[5] * y + m[9] * z + m[13], m[2] * x + m[6] * y + m[10] * z + m[14]];
const tn = (m, x, y, z) => { const a = m[0] * x + m[4] * y + m[8] * z, b = m[1] * x + m[5] * y + m[9] * z, c = m[2] * x + m[6] * y + m[10] * z, l = Math.hypot(a, b, c) || 1; return [a / l, b / l, c / l]; };
/** world (rest) matrices of all nodes and each node's parent */
export function nodeWorld(g) {
  const nodes = g.json.nodes || [], parent = new Array(nodes.length).fill(-1), world = new Array(nodes.length);
  nodes.forEach((n, i) => (n.children || []).forEach(c => { parent[c] = i; }));
  const get = i => { if (world[i]) return world[i]; world[i] = parent[i] >= 0 ? mul44(get(parent[i]), trs(nodes[i])) : trs(nodes[i]); return world[i]; };
  nodes.forEach((_, i) => get(i));
  return { world, parent };
}
function inv44(m) {
  // affine inverse (rotation-scale 3x3 + translation)
  const a = [m[0], m[4], m[8], m[12], m[1], m[5], m[9], m[13], m[2], m[6], m[10], m[14]], r = inv34(a);
  return [r[0], r[4], r[8], 0, r[1], r[5], r[9], 0, r[2], r[6], r[10], 0, r[3], r[7], r[11], 1];
}

/**
 * Every triangle primitive of the default scene in the file's rest pose, in glTF units (metres):
 * [{node, mesh, name, material: {name, texture (image index), alphaMode, doubleSided, extras}, pos, nrm, uv, col,
 *   index (CCW triangles), joints: [node names] with jointIdx / weights (4 per vertex) when skinned,
 *   parentJoint: the nearest ancestor node that is a joint of some skin, ancestors: every ancestor node's name, nearest
 *   first (a rigid mesh parented to a bone in Blender is a child of that bone's node)}]
 */
export function gltfPrimitives(g) {
  const J = g.json, { world, parent } = nodeWorld(g), out = [];
  const jointNodes = new Set((J.skins || []).flatMap(s => s.joints));
  const sceneNodes = new Set();
  const walk = i => { sceneNodes.add(i); for (const c of (J.nodes[i].children || [])) walk(c); };
  for (const r of ((J.scenes || [])[J.scene || 0] || { nodes: (J.nodes || []).map((_, i) => i).filter(i => parent[i] < 0) }).nodes) walk(r);
  (J.nodes || []).forEach((n, ni) => {
    if (n.mesh === undefined || !sceneNodes.has(ni)) return;
    const mesh = J.meshes[n.mesh], skin = n.skin !== undefined ? J.skins[n.skin] : null;
    let pj = parent[ni]; while (pj >= 0 && !jointNodes.has(pj)) pj = parent[pj];
    const ancestors = []; for (let a = parent[ni]; a >= 0; a = parent[a]) if (J.nodes[a].name) ancestors.push(J.nodes[a].name);
    let jointMats = null;
    if (skin) {
      const ibm = skin.inverseBindMatrices !== undefined ? accessor(g, skin.inverseBindMatrices) : null;
      jointMats = skin.joints.map((jn, k) => mul44(world[jn], ibm ? Array.from(ibm.subarray(16 * k, 16 * k + 16)) : I44));
    }
    mesh.primitives.forEach((p, pi) => {
      if ((p.mode ?? 4) !== 4) return;                         // triangles only (no lines / points / strips)
      if (p.targets && p.targets.length) { /* shape keys: the base shape is used */ }
      const A = p.attributes;
      if (A.POSITION === undefined) return;
      const P = accessor(g, A.POSITION), nv = P.length / 3;
      const N = A.NORMAL !== undefined ? accessor(g, A.NORMAL) : null;
      const UV = A.TEXCOORD_0 !== undefined ? accessor(g, A.TEXCOORD_0) : null;
      let C = A.COLOR_0 !== undefined ? accessor(g, A.COLOR_0) : null;
      if (C && C.length === nv * 3) { const c4 = new Float32Array(nv * 4); for (let v = 0; v < nv; v++) { c4.set(C.subarray(3 * v, 3 * v + 3), 4 * v); c4[4 * v + 3] = 1; } C = c4; }
      const idx = p.indices !== undefined ? accessor(g, p.indices, true) : Uint32Array.from({ length: nv }, (_, i) => i);
      const pos = new Float32Array(nv * 3), nrm = N ? new Float32Array(nv * 3) : null;
      let jIdx = null, jW = null;
      if (skin && A.JOINTS_0 !== undefined && A.WEIGHTS_0 !== undefined) {
        jIdx = accessor(g, A.JOINTS_0, true); jW = accessor(g, A.WEIGHTS_0);
        for (let v = 0; v < nv; v++) {
          // rest pose: sum of (joint world x inverse bind) weighted
          let x = 0, y = 0, z = 0, nx = 0, ny = 0, nz = 0, ws = 0;
          for (let k = 0; k < 4; k++) {
            const w = jW[4 * v + k]; if (!w) continue;
            const M = jointMats[jIdx[4 * v + k]];
            const q = tp(M, P[3 * v], P[3 * v + 1], P[3 * v + 2]); x += w * q[0]; y += w * q[1]; z += w * q[2]; ws += w;
            if (N) { const r = tn(M, N[3 * v], N[3 * v + 1], N[3 * v + 2]); nx += w * r[0]; ny += w * r[1]; nz += w * r[2]; }
          }
          if (!ws) { const q = tp(world[ni], P[3 * v], P[3 * v + 1], P[3 * v + 2]); x = q[0]; y = q[1]; z = q[2]; ws = 1; }
          pos.set([x / ws, y / ws, z / ws], 3 * v);
          if (N) { const l = Math.hypot(nx, ny, nz) || 1; nrm.set([nx / l, ny / l, nz / l], 3 * v); }
        }
      } else {
        const M = world[ni];
        for (let v = 0; v < nv; v++) { pos.set(tp(M, P[3 * v], P[3 * v + 1], P[3 * v + 2]), 3 * v); if (N) nrm.set(tn(M, N[3 * v], N[3 * v + 1], N[3 * v + 2]), 3 * v); }
      }
      // a negative-scale node flips the winding
      const W = world[ni], det = W[0] * (W[5] * W[10] - W[9] * W[6]) - W[4] * (W[1] * W[10] - W[9] * W[2]) + W[8] * (W[1] * W[6] - W[5] * W[2]);
      const index = new Uint32Array(idx);
      if (det < 0 && !skin) for (let t = 0; t < index.length; t += 3) { const s = index[t + 1]; index[t + 1] = index[t + 2]; index[t + 2] = s; }
      const mat = p.material !== undefined ? J.materials[p.material] : null;
      const bct = mat && mat.pbrMetallicRoughness && mat.pbrMetallicRoughness.baseColorTexture;
      out.push({ node: ni, mesh: n.mesh, prim: pi, name: (mesh.primitives.length > 1 ? `${mesh.name || n.name || 'mesh'}_${pi}` : (mesh.name || n.name || 'mesh')),
        extras: p.extras || null,
        material: mat ? { name: mat.name || 'material', texture: bct ? J.textures[bct.index].source : -1, texCoord: bct ? bct.texCoord || 0 : 0, alphaMode: mat.alphaMode || 'OPAQUE', doubleSided: !!mat.doubleSided,
          colour: (mat.pbrMetallicRoughness && mat.pbrMetallicRoughness.baseColorFactor) || [1, 1, 1, 1], extras: mat.extras || null } : null,
        pos, nrm, uv: UV, col: C, index, joints: skin ? skin.joints.map(j => J.nodes[j].name || 'joint' + j) : null, jointIdx: jIdx, weights: jW,
        parentJoint: pj >= 0 ? (J.nodes[pj].name || null) : null, ancestors });
    });
  });
  return out;
}
/** an embedded image's bytes and MIME type */
export function gltfImage(g, i) {
  const im = g.json.images[i];
  if (im.bufferView !== undefined) { const v = g.json.bufferViews[im.bufferView], b = g.buffers[v.buffer]; return { bytes: b.subarray(v.byteOffset || 0, (v.byteOffset || 0) + v.byteLength), mime: im.mimeType || 'image/png', name: im.name || 'image' + i }; }
  const m = /^data:([^;]*);base64,(.*)$/.exec(im.uri || '');
  if (!m) throw new Error('gambar glTF berupa file terpisah: ekspor sebagai .glb');
  const s = atob(m[2]), u = new Uint8Array(s.length); for (let k = 0; k < s.length; k++) u[k] = s.charCodeAt(k);
  return { bytes: u, mime: m[1], name: im.name || 'image' + i };
}
/** the file's unit to centimetres: 100 for metres (glTF's own and Blender's); the studio's own exports say so */
export function gltfUnit(g) { const e = g.json.asset && g.json.asset.extras && g.json.asset.extras.sb3u; return e && e.unit ? e.unit : 100; }
