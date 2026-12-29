// The parts of a 3D import that need no browser: merging a glTF import into one mesh in model space, encoding its
// texture, and applying it to a model document (new texture path + TEX member, material clone, replace, addMesh).
// Used by the Model 3D panel (model3d.js) and by tools/modstudio/model3d_mod.mjs, so both build the same bytes.
import { Member, TYPES } from './arc.js';
import { encodeLevel, downsample, buildTex } from './tex.js';
import { boneTable, readDraws, addMesh, cloneMaterial, removeObject, addTexturePath, objIndex, matIndex, vtxLayout, refObjectFor } from './mdl0build.js';

const short = n => n.split('\\').pop();

/**
 * Whether a file holds a whole body for this model and not an accessory: as tall as the model (a body without its head
 * reaches about 0.9), and skinned to half of the joints the model's own meshes move with. unit = the file's unit in cm;
 * least = how tall it must be, 0.7 for "could be one".
 */
export function wholeBody(model, prims, unit, least = 0.95) {
  if (model.objects.length < 2) return false;
  const span = (list, u) => { let lo = 1e9, hi = -1e9; for (const p of list) for (let i = 1; i < p.length; i += 3) { const y = p[i] * u; if (y < lo) lo = y; if (y > hi) hi = y; } return hi - lo; };
  if (span(prims.map(p => p.pos), unit) < least * span(model.objects.map(o => o.geometry.pos), 1)) return false;
  const own = new Set(), used = new Set();
  for (const o of model.objects) { const g = o.geometry; for (let i = 0; i < g.skinI.length; i++) if (g.skinW[i] > 0) own.add(model.bones[g.skinI[i]].name); }
  for (const p of prims) if (p.joints) for (let i = 0; i < p.jointIdx.length; i++) if (p.weights[i] > 0) used.add(p.joints[p.jointIdx[i]]);
  let n = 0; for (const j of used) if (own.has(j)) n++;
  return own.size > 0 && n >= 0.5 * own.size;
}

/** all primitives of an import as one mesh in model space (cm, the gizmo transform T baked in) */
export function mergeImport(imp, unit, T, skin) {
  let nv = 0, ni = 0;
  for (const p of imp.prims) { nv += p.pos.length / 3; ni += p.index.length; }
  const pos = new Float32Array(nv * 3), nrm = new Float32Array(nv * 3), uv = new Float32Array(nv * 2), index = new Uint32Array(ni);
  const hasUV = imp.prims.some(p => p.uv), hasCol = imp.prims.every(p => p.col);
  const col = hasCol ? new Float32Array(nv * 4) : null;
  const jointNames = skin && imp.prims.some(p => p.joints) ? [] : null, jointIdx = jointNames ? new Uint16Array(nv * 4) : null, weights = jointNames ? new Float32Array(nv * 4) : null;
  const e = T || [1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1];
  // normals: the inverse transpose of T's 3x3 (uniform scale: T itself, renormalised)
  let vo = 0, io = 0;
  for (const p of imp.prims) {
    const n = p.pos.length / 3;
    const nr = p.nrm || computeN(p.pos, p.index);
    for (let v = 0; v < n; v++) {
      const x = p.pos[3 * v] * unit, y = p.pos[3 * v + 1] * unit, z = p.pos[3 * v + 2] * unit;
      pos.set([e[0] * x + e[4] * y + e[8] * z + e[12], e[1] * x + e[5] * y + e[9] * z + e[13], e[2] * x + e[6] * y + e[10] * z + e[14]], 3 * (vo + v));
      const a = nr[3 * v], b = nr[3 * v + 1], c = nr[3 * v + 2];
      const q = [e[0] * a + e[4] * b + e[8] * c, e[1] * a + e[5] * b + e[9] * c, e[2] * a + e[6] * b + e[10] * c], l = Math.hypot(...q) || 1;
      nrm.set([q[0] / l, q[1] / l, q[2] / l], 3 * (vo + v));
      if (p.uv) uv.set(p.uv.subarray(2 * v, 2 * v + 2), 2 * (vo + v));
      if (col) col.set(p.col.subarray(4 * v, 4 * v + 4), 4 * (vo + v));
      if (jointNames) {
        for (let k = 0; k < 4; k++) {
          const w = p.joints ? p.weights[4 * v + k] : (k ? 0 : 1);
          const nm = p.joints ? p.joints[p.jointIdx[4 * v + k]] : (p.parentJoint || (p.ancestors || [])[0] || null);
          let j = nm === null ? 0 : jointNames.indexOf(nm);
          if (nm !== null && j < 0) { jointNames.push(nm); j = jointNames.length - 1; }
          jointIdx[4 * (vo + v) + k] = Math.max(0, j); weights[4 * (vo + v) + k] = w;
        }
      }
    }
    for (let t = 0; t < p.index.length; t++) index[io + t] = p.index[t] + vo;
    vo += n; io += p.index.length;
  }
  // a mirroring T (negative determinant) flips the winding
  const det = e[0] * (e[5] * e[10] - e[9] * e[6]) - e[4] * (e[1] * e[10] - e[9] * e[2]) + e[8] * (e[1] * e[6] - e[5] * e[2]);
  if (det < 0) for (let t = 0; t < index.length; t += 3) { const s = index[t + 1]; index[t + 1] = index[t + 2]; index[t + 2] = s; }
  return { pos, nrm, uv: hasUV ? uv : null, col, index, jointNames, jointIdx, weights };
}
function computeN(pos, index) {
  const n = new Float32Array(pos.length);
  for (let t = 0; t < index.length; t += 3) {
    const [a, b, c] = [index[t], index[t + 1], index[t + 2]];
    const u = [pos[3 * b] - pos[3 * a], pos[3 * b + 1] - pos[3 * a + 1], pos[3 * b + 2] - pos[3 * a + 2]], w = [pos[3 * c] - pos[3 * a], pos[3 * c + 1] - pos[3 * a + 1], pos[3 * c + 2] - pos[3 * a + 2]];
    const x = u[1] * w[2] - u[2] * w[1], y = u[2] * w[0] - u[0] * w[2], z = u[0] * w[1] - u[1] * w[0];
    for (const v of [a, b, c]) { n[3 * v] += x; n[3 * v + 1] += y; n[3 * v + 2] += z; }
  }
  for (let i = 0; i < n.length; i += 3) { const l = Math.hypot(n[i], n[i + 1], n[i + 2]) || 1; n[i] /= l; n[i + 1] /= l; n[i + 2] /= l; }
  return n;
}
/**
 * an image -> a power-of-two CMPR texture (longest side `size`), mips that keep the alpha coverage of level 0 (thin
 * cut-outs do not vanish in the distance: the Fuma wings lesson), as {data, w, h, mips, rgba}
 */
export async function encodeTexture(img, size, alphaTest) {
  const pot = v => { let p = 8; while (p * 2 <= v && p < 1024) p *= 2; return p; };
  const k = size / Math.max(img.w, img.h);
  const w = Math.min(1024, pot(Math.max(8, Math.round(img.w * Math.min(1, k)) || 8))), h = Math.min(1024, pot(Math.max(8, Math.round(img.h * Math.min(1, k)) || 8)));
  let rgba = img.rgba;
  if (w !== img.w || h !== img.h) rgba = resize(img.rgba, img.w, img.h, w, h);
  const mips = Math.max(1, Math.min(6, 1 + Math.floor(Math.log2(Math.min(w, h) / 8))));
  const cover = a => { let n = 0; for (let i = 3; i < a.length; i += 4) if (a[i] >= 128) n++; return n / (a.length / 4); };
  const c0 = cover(rgba), parts = [];
  let cur = rgba, cw = w, ch = h;
  for (let i = 0; i < mips; i++) {
    if (i) {
      cur = downsample(cur, cw, ch); cw = Math.max(1, cw >> 1); ch = Math.max(1, ch >> 1);
      if (alphaTest && c0 > 0 && c0 < 1) {
        // the alpha threshold that keeps the same share of opaque texels
        const al = []; for (let q = 3; q < cur.length; q += 4) al.push(cur[q]);
        al.sort((a, b) => b - a);
        const t = Math.max(1, Math.min(254, al[Math.min(al.length - 1, Math.max(0, Math.round(c0 * al.length) - 1))]));
        for (let q = 3; q < cur.length; q += 4) cur[q] = cur[q] >= t ? 255 : 0;
      }
    }
    parts.push(encodeLevel(cur, cw, ch, 14));
  }
  const n = parts.reduce((s, p) => s + p.length, 0), data = new Uint8Array(n);
  let o = 0; for (const p of parts) { data.set(p, o); o += p.length; }
  return { data, w, h, mips, rgba };
}
function resize(src, sw, sh, w, h) {
  if (typeof document !== 'undefined') {
    const a = document.createElement('canvas'); a.width = sw; a.height = sh;
    a.getContext('2d').putImageData(new ImageData(new Uint8ClampedArray(src), sw, sh), 0, 0);
    const b = document.createElement('canvas'); b.width = w; b.height = h;
    const g = b.getContext('2d', { willReadFrequently: true }); g.imageSmoothingQuality = 'high'; g.drawImage(a, 0, 0, w, h);
    return new Uint8Array(g.getImageData(0, 0, w, h).data.buffer);
  }
  // Node: nearest neighbour (tests only)
  const out = new Uint8Array(w * h * 4);
  for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) { const sx = Math.floor(x * sw / w), sy = Math.floor(y * sh / h); out.set(src.subarray((sy * sw + sx) * 4, (sy * sw + sx) * 4 + 4), (y * w + x) * 4); }
  return out;
}

/**
 * Apply an import to a model document `doc` whose RMD member is `rmdName` in ARC `arc` (an Arc; a new TEX member is
 * added to it). p: {mesh (mergeImport result, model space cm), skin, joint (bone name for rigid), baseMat (material
 * name), tex (encodeTexture result or null), noEnv, bright2x (false: x1, default x2 as the game), alphaTest,
 * doubleSided, maxInf, replace (part name, '*' or
 * null), name}. Returns {report, texName, texPath}.
 */
export function applyImport(doc, arc, rmdName, p) {
  const bones = boneTable(doc), byName = new Map(bones.map(b => [b.name, b.i]));
  const dir = rmdName.slice(0, rmdName.lastIndexOf('\\') + 1);
  const baseMat = doc.materials.findIndex(m => m.name === p.baseMat);
  if (baseMat < 0) throw new Error('material dasar tidak ada: ' + p.baseMat);
  let texName = null, texPath = null;
  if (p.tex) {
    const prefix = short(rmdName);
    let k = 0;
    do { texName = `${prefix}_m3d${k++}_BM`; } while (doc.texPaths.some(x => short(x) === texName) || arc.get(dir + texName, TYPES.TEX));
    texPath = dir + texName;
    addTexturePath(doc, texPath);
    const t = buildTex({ name: texName, fmt: 14, width: p.tex.w, height: p.tex.h, mips: p.tex.mips, data: p.tex.data });
    let at = -1;
    for (const q of doc.texPaths) { const i = arc.find(q, TYPES.TEX); if (i > at) at = i; }
    arc.members.splice(at >= 0 ? at + 1 : arc.members.length, 0, new Member(texPath, TYPES.TEX, 2, { data: t }));
  }
  const needClone = texName || p.noEnv || p.alphaTest;
  const mi = needClone ? cloneMaterial(doc, baseMat, { name: `${p.baseMat}_m3d`, tex: texName || undefined, noEnv: !!p.noEnv, bright2x: p.bright2x, alphaTest: !!p.alphaTest }) : baseMat;
  let visBone, ref = null, refDrawn;
  if (p.replace) {
    // the vertex format to follow is taken before the parts go (replacing every part leaves none)
    const draws = readDraws(doc), multi = doc.objects.some(o => vtxLayout(o).some(([n]) => n === 'pnmtx'));
    ref = doc.objects[refObjectFor(doc, draws, baseMat, null, multi)];
    refDrawn = draws.some(x => x.obj === objIndex(ref) && x.mat === matIndex(doc.materials[baseMat]));
    const names = p.replace === '*' ? doc.objects.map(o => o.name) : [p.replace];
    const k0 = doc.objects.findIndex(o => o.name === names[0]);
    if (k0 < 0) throw new Error('bagian tidak ditemukan: ' + names[0]);
    const d0 = readDraws(doc).find(d => d.obj === objIndex(doc.objects[k0]));
    if (d0) visBone = d0.bone;
    // a rigid replacement stays on the bone the part was on (its single matrix, or its first loaded one)
    if (!p.skin && (!p.joint || p.joint === 'auto')) p = { ...p, joint: partBone(doc, bones, doc.objects[k0]) };
    for (const nm of names) removeObject(doc, doc.objects.findIndex(o => o.name === nm));
  }
  const mesh = p.mesh, m = { pos: mesh.pos, nrm: mesh.nrm, uv: mesh.uv, col: mesh.col, index: mesh.index };
  if (p.skin && mesh.jointNames) {
    m.joints = new Uint16Array(mesh.jointIdx.length); m.weights = mesh.weights;
    for (let i = 0; i < m.joints.length; i++) { const j = byName.get(mesh.jointNames[mesh.jointIdx[i]]); m.joints[i] = j === undefined ? nearestBone(bones, mesh.pos, i >> 2) : j; }
  } else {
    if (!byName.has(p.joint)) throw new Error('tulang tidak ada: ' + p.joint);
    m.bone = byName.get(p.joint);
  }
  const report = addMesh(doc, m, { name: p.name, material: mi, cloneOf: baseMat, maxInfluences: p.maxInf || 4, doubleSided: !!p.doubleSided, visBone, ...(ref ? { ref, refDrawn } : {}) });
  return { report, texName, texPath };
}
/** the bone a part is drawn with: its single matrix id, else the first matrix its display list loads */
export function partBone(doc, bones, o) {
  const single = ((o.head[8] << 24) | (o.head[9] << 16) | (o.head[10] << 8) | o.head[11]);
  let id = single >= 0 ? single : -1;
  if (id < 0) for (let q = 0; q + 5 <= o.prim.length; q++) if (o.prim[q] === 0x20) { id = (o.prim[q + 1] << 8) | o.prim[q + 2]; break; }
  const b = bones.find(x => x.mtx === id) || bones[0];
  return b.name;
}
function nearestBone(bones, pos, v) {
  let best = 0, bd = 1e18;
  for (const b of bones) { const d = (b.bind[3] - pos[3 * v]) ** 2 + (b.bind[7] - pos[3 * v + 1]) ** 2 + (b.bind[11] - pos[3 * v + 2]) ** 2; if (d < bd) { bd = d; best = b.i; } }
  return best;
}
