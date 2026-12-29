// "Buat Karakter": an own 3D model and an own weapon from Blender (.glb) for a new character. No browser code here; the
// page (charwiz.js), the command line tool and the tests run the same thing on top of the Model 3D panel's builder
// (mdl0build.js addMesh / cloneMaterial, m3dmesh.js encodeTexture, m3dlight.js Lighten).
//
//  - The model stands on the general's own skeleton: bones, their order and the parts the game shows and hides stay as
//    they are, only what is drawn changes. A bone the general doesn't have is replaced by the nearest one he has.
//  - The game draws head and hands of a fighter as parts of their own: in scenes it hides them and shows a close-up head
//    and hands from two other files. So the own model is cut by its bones into body, head and two hands, and the same
//    head and hands go into those two files (they don't move their fingers or their face there).
//  - The files keep the general's names and hold differences to them (charcore.js explains why).
// What the game does with it is read in its files and in the engine; nobody has seen it in the game yet.
import { Member, TYPES } from './arc.js';
import { buildTex, encodeLevel, texRGBA } from './tex.js';
import { parseRmd } from './rmd.js';
import { readModel, writeModel } from './mdl0doc.js';
import { addMesh, addTexturePath, boneTable, cloneMaterial, computeNormals, hideObject, matIndex, objIndex, readDraws, refObjectFor, removeObject, vtxLayout } from './mdl0build.js';
import { encodeTexture, partBone } from './m3dmesh.js';
import { readGlb, gltfPrimitives, gltfImage, gltfUnit, nodeWorld } from './gltf.js';
import { Lighten } from './m3dlight.js';

/**
 * Every limit and where it comes from. "disc" = counted on the player files of the game (54 fighter models, 492 weapon
 * models, 25 Dec 2026); "format" = what the file format or the Wii's graphics chip can hold; "ours" = our own choice.
 */
export const LIMITS = {
  file: 64 << 20,            // ours: the .glb itself, kept in the browser with the draft
  most: 60000,               // ours: triangles that are still taken (and made fewer here); more takes minutes in a browser
  vertices: 65535,           // format: a part's points are counted with 16 bits
  influences: 3,             // the project's own characters (ev_build.py maxInf); the game's own models use up to 4
  model: {
    triangles: 9400,         // disc: the biggest fighter has 9,437 (pl027); our Azai has 8,113 and ran on phones
    mixes: 500,              // disc: the most bone blends + bones of a fighter is 527 (pl019 costume 2); each is worked out in every frame
    side: 1024,              // format: the graphics chip's largest picture
    pictures: 1024 << 10,    // disc: the pictures of a fighter's model file take up to 904 KB
    draws: 20,               // disc: the most parts x materials of a fighter
    looks: 11,               // disc: the most materials of a fighter; each is drawn on its own, which is what slow phones wait for
  },
  weapon: {
    triangles: 2900,         // disc: the biggest weapon model has 2,926 (pl029)
    mixes: 0,
    side: 512,               // disc: no weapon picture is bigger
    pictures: 326 << 10,     // disc: the pictures of a weapon file take up to 326 KB
    draws: 7,                // disc
    looks: 7,                // disc: no weapon has more draws
  },
  // everything a fighter brings into battle may take 11,500 KB (heap_size.py, from runs with two players). The generals take
  // 3,939 to 4,366 KB. The heaviest own model tried (9,398 triangles, 441 matrices, 680 KB of pictures) adds 717 KB, one with all the
  // pictures allowed about 1,060 KB: this limit can't be reached here
};

const short = n => n.split('\\').pop();
const num = n => Math.round(n).toLocaleString('id-ID');
const list = (a, n = 5) => a.slice(0, n).join(', ') + (a.length > n ? ', …' : '');
const note = (level, code, id, en) => ({ level, code, id, en });
const REAL = /_j\d+$/;                              // a bone of the skeleton (not a part's node, not the root)

// ------------------------------------------------------------------------------------------------ reading the file
/**
 * a .glb's bytes -> {prims, images: Map(number -> {rgba, w, h, name} | null), unread: [names], unit (to cm), joints: Map(bone
 * name -> [x, y, z] cm)}. decode(bytes, mime) -> {rgba, w, h}: the browser's or Node's picture reader.
 */
export async function readOwnModel(bytes, decode) {
  if (bytes.length > LIMITS.file) throw new Error(`File ini terlalu besar. Paling banyak ${LIMITS.file >> 20} MB.`);
  let g;
  try { g = readGlb(bytes); } catch { throw new Error('File ini bukan model .glb. Di Blender pilih File, Export, glTF 2.0 (.glb).'); }
  const prims = gltfPrimitives(g).filter(p => p.index.length >= 3), unit = gltfUnit(g), { world } = nodeWorld(g), joints = new Map(), images = new Map(), unread = [];
  for (const s of g.json.skins || []) for (const n of s.joints) { const m = world[n]; joints.set(g.json.nodes[n].name || 'joint' + n, [m[12] * unit, m[13] * unit, m[14] * unit]); }
  for (const p of prims) {
    const t = p.material ? p.material.texture : -1;
    if (!(t >= 0) || images.has(t)) continue;
    try { const im = gltfImage(g, t), px = await decode(im.bytes, im.mime); images.set(t, { rgba: px.rgba, w: px.w, h: px.h, name: im.name }); } catch { images.set(t, null); unread.push(p.material.name); }
  }
  return { prims, images, unread, unit, joints };
}
const trisOf = own => own.prims.reduce((n, p) => n + p.index.length / 3, 0);
function boxOf(own) {
  const lo = [1e9, 1e9, 1e9], hi = [-1e9, -1e9, -1e9];
  for (const p of own.prims) for (let i = 0; i < p.pos.length; i++) { const v = p.pos[i] * own.unit; if (v < lo[i % 3]) lo[i % 3] = v; if (v > hi[i % 3]) hi[i % 3] = v; }
  return { lo, hi };
}
function boxOfModel(model) {
  const lo = [1e9, 1e9, 1e9], hi = [-1e9, -1e9, -1e9];
  for (const o of model.objects) { const p = o.geometry.pos; for (let i = 0; i < p.length; i++) { if (p[i] < lo[i % 3]) lo[i % 3] = p[i]; if (p[i] > hi[i % 3]) hi[i % 3] = p[i]; } }
  return { lo, hi };
}
/** the bone a part without weights hangs on in Blender, or null */
const hangsOn = (p, names) => [p.parentJoint, ...(p.ancestors || [])].find(n => n && names.has(n)) || null;

/** the share (0..1) of the file's points that lie exactly on a point of the game's model: a changed copy, not an own shape */
export function sharedWith(own, model) {
  const cell = 0.5, grid = new Map(), key = (x, y, z) => `${x},${y},${z}`, at = v => Math.floor(v / cell);
  for (const o of model.objects) { const p = o.geometry.pos; for (let i = 0; i < p.length; i += 3) { const k = key(at(p[i]), at(p[i + 1]), at(p[i + 2])), l = grid.get(k); if (l) l.push(i, o); else grid.set(k, [i, o]); } }
  let same = 0, all = 0;
  const near = (x, y, z) => {
    for (const X of new Set([at(x - 0.02), at(x + 0.02)])) for (const Y of new Set([at(y - 0.02), at(y + 0.02)])) for (const Z of new Set([at(z - 0.02), at(z + 0.02)])) {
      const l = grid.get(key(X, Y, Z));
      if (l) for (let i = 0; i < l.length; i += 2) { const p = l[i + 1].geometry.pos, q = l[i]; if (Math.abs(p[q] - x) < 0.02 && Math.abs(p[q + 1] - y) < 0.02 && Math.abs(p[q + 2] - z) < 0.02) return true; }
    }
    return false;
  };
  for (const p of own.prims) for (let i = 0; i < p.pos.length; i += 3) { all++; if (near(p.pos[i] * own.unit, p.pos[i + 1] * own.unit, p.pos[i + 2] * own.unit)) same++; }
  return all ? same / all : 0;
}

/**
 * What is wrong or odd with an own model or weapon, in plain words: [{level: 'stop' | 'warn' | 'info', code, id, en}].
 * model: the general's (parseRmd). kind: 'model' | 'weapon'. mode: 'all' (instead of the general's body) | 'add' (on top of it).
 */
export function checkOwnModel(own, model, { kind = 'model', mode = 'all' } = {}) {
  const out = [], L = LIMITS[kind], tris = trisOf(own), what = kind === 'weapon' ? ['senjatamu', 'your weapon'] : ['modelmu', 'your model'];
  if (!tris) return [note('stop', 'NO_SHAPE', 'File ini tidak berisi bentuk 3D.', 'There is no 3D shape in this file.')];
  if (tris > LIMITS.most) out.push(note('stop', 'TOO_MANY', `Bentuk ${what[0]} terlalu rumit: ${num(tris)} segitiga. Kurangi dulu di Blender (Decimate) sampai di bawah ${num(LIMITS.most)}.`, `${num(tris)} triangles are too many. Bring them below ${num(LIMITS.most)} in Blender (Decimate) first.`));
  else if (tris > L.triangles) out.push(note('info', 'LIGHTER', `Bentuk ${what[0]} punya ${num(tris)} segitiga. Game paling banyak memakai sekitar ${num(L.triangles)}, jadi bentuknya disederhanakan otomatis.`, `${num(tris)} triangles are made fewer (about ${num(L.triangles)}), the most the game itself uses.`));
  // size
  const a = boxOf(own), b = boxOfModel(model), span = x => Math.max(...[0, 1, 2].map(k => x.hi[k] - x.lo[k])), size = span(a), ref = span(b);
  if (mode === 'add' ? size > 400 || size < 1 : size > 2.5 * ref || size < 0.4 * ref) out.push(note('stop', 'SIZE', `Ukuran ${what[0]} tidak pas: ${num(size)} cm. Yang asli ${num(ref)} cm. Perbaiki ukurannya di Blender.${kind === 'model' && mode === 'all' && size < ref ? ' Kalau ini hanya topi atau jubah, pilih "Tambahkan ke badan asal".' : ''}`, `The size is wrong: ${num(size)} cm, the original has ${num(ref)} cm. Fix it in Blender.${kind === 'model' && mode === 'all' && size < ref ? ' If this is only a hat or a cape, choose "Add it to the general\'s body".' : ''}`));
  else if (mode === 'all' && (size > 1.4 * ref || size < 0.7 * ref)) out.push(note('warn', 'SIZE_ODD', `Ukuran ${what[0]} ${num(size)} cm, yang asli ${num(ref)} cm. Lihat dulu apakah sudah pas.`, `${num(size)} cm; the original has ${num(ref)} cm. Look whether that is right.`));
  if (kind === 'model') {
    const names = new Set(model.bones.map(x => x.name)), unknown = new Map(), loose = [];
    let weight = 0, foreign = 0, free = 0, points = 0;
    for (const p of own.prims) {
      const nv = p.pos.length / 3; points += nv;
      if (!p.joints) { if (!hangsOn(p, names)) { free += nv; loose.push(p.name); } continue; }
      let bare = 0;
      for (let v = 0; v < nv; v++) {
        let s = 0;
        for (let k = 0; k < 4; k++) { const w = p.weights[4 * v + k]; if (!(w > 0.001)) continue; s += w; const n = p.joints[p.jointIdx[4 * v + k]]; if (!names.has(n)) { foreign += w; unknown.set(n, (unknown.get(n) || 0) + w); } }
        weight += s; if (!s) bare++;
      }
      free += bare; if (bare > nv * 0.02) loose.push(p.name);
    }
    if (mode === 'all' && free > points * 0.5) out.push(note('stop', 'NO_BONES', 'Modelmu belum dipasang ke rangka, jadi tidak bisa bergerak. Di Blender, pasang modelmu ke rangka dari file karakter asal, lalu simpan lagi.', 'Your model isn\'t tied to the skeleton, so it can\'t move. Tie it to the skeleton of the general\'s file in Blender and save it again.'));
    else if (loose.length) out.push(note('warn', 'LOOSE', `Ada bagian yang belum dipasang ke rangka: ${list(loose)}. Bagian itu ikut tulang yang paling dekat.`, `Parts that aren't tied to the skeleton: ${list(loose)}. They follow the nearest bone.`));
    const odd = [...unknown].sort((x, y) => y[1] - x[1]).map(x => x[0]);
    if (foreign > weight * 0.5) out.push(note('stop', 'OTHER_BONES', 'Modelmu memakai rangka lain. Di Blender, pakai rangka dari file karakter asal.', 'Your model uses another skeleton. Use the one of the general\'s file in Blender.'));
    else if (odd.length) out.push(note('warn', 'UNKNOWN_BONES', `Tulang ini tidak ada di game: ${list(odd)}. Bagiannya ikut tulang yang paling dekat.`, `The game doesn't have these bones: ${list(odd)}. Their parts follow the nearest bone.`));
    // a bone that was moved in Blender turns the shape around another place in the game
    const moved = model.bones.filter(x => REAL.test(x.name) && own.joints.has(x.name)).map(x => { const q = own.joints.get(x.name); return [x.name, Math.hypot(q[0] - x.bind[3], q[1] - x.bind[7], q[2] - x.bind[11])]; }).filter(x => x[1] > 3).sort((x, y) => y[1] - x[1]);
    if (moved.length && foreign <= weight * 0.5) out.push(note('warn', 'MOVED_BONES', `Rangkanya berubah dari aslinya: ${list(moved.map(x => `${x[0]} ${num(x[1])} cm`), 4)}. Di game, bentuknya bisa rusak saat bergerak.`, `The skeleton isn't the original's any more: ${list(moved.map(x => `${x[0]} ${num(x[1])} cm`), 4)}. The shape may break when it moves.`));
  }
  // pictures
  const looks = new Set(own.prims.map(p => { const m = p.material; return m && m.texture >= 0 ? `${m.texture}|${m.alphaMode !== 'OPAQUE'}|${m.doubleSided}` : 'plain|' + (!m || m.doubleSided); })).size;
  if (looks > L.looks) out.push(note('warn', 'MANY_PICTURES', `Ada ${looks} gambar di ${what[0]}. Di game paling banyak ${L.looks}, jadi HP lambat bisa tersendat. Gabungkan beberapa gambar di Blender.`, `There are ${looks} pictures on ${what[1]}. The game uses ${L.looks} at most, so slow phones may stutter. Join some of them in Blender.`));
  const plain = [...new Set(own.prims.filter(p => !p.material || !(p.material.texture >= 0)).map(p => p.name))], noUV = [...new Set(own.prims.filter(p => !p.uv && p.material && p.material.texture >= 0).map(p => p.name))];
  if (own.unread.length) out.push(note('warn', 'BAD_PICTURE', `Gambar ini tidak bisa dibaca: ${list(own.unread)}. Pakai PNG atau JPG.`, `These pictures can't be read: ${list(own.unread)}. Use PNG or JPG.`));
  if (plain.length) out.push(note('warn', 'NO_PICTURE', `Bagian ini tidak punya gambar, jadi warnanya polos: ${list(plain)}.`, `These parts have no picture and get one plain colour: ${list(plain)}.`));
  if (noUV.length) out.push(note('warn', 'NO_UV', `Gambar belum dipasang di bagian ini: ${list(noUV)}. Di Blender, pilih bagiannya, tekan U, lalu Smart UV Project.`, `The picture isn't laid on these parts: ${list(noUV)}. In Blender select them, press U, then Smart UV Project.`));
  return out;
}

// ------------------------------------------------------------------------------------------------ pictures and materials
const mean = (a, b) => { let d = 0; for (let i = 0; i < a.length; i += 4) d += Math.abs(a[i] - b[i]) + Math.abs(a[i + 1] - b[i + 1]) + Math.abs(a[i + 2] - b[i + 2]); return d / (a.length / 4 * 3); };
const srgb = v => Math.round(255 * Math.min(1, v <= 0.0031308 ? 12.92 * v : 1.055 * Math.max(0, v) ** (1 / 2.4) - 0.055));
/**
 * The file's materials as few as the game needs: {looks: [{tex: null | {name, bytes}, game: null | picture name, alpha, double}],
 * of(prim) -> look number, uvOf(prim) -> [u, v] | null (a plain colour's place), smaller: true when a picture was made smaller}.
 * base: Map(picture name -> {rgba, w, h}) of the general's own pictures: one that comes back unchanged is not packed again.
 */
async function looksOf(own, base, prefix, L) {
  const looks = [], byKey = new Map(), of = new Map(), uvOf = new Map(), plain = [], sizes = [];
  for (const p of own.prims) {
    const m = p.material, img = m && m.texture >= 0 ? own.images.get(m.texture) : null, name = img ? img.name.replace(/\.(png|jpe?g)$/i, '').replace(/\.\d{3}$/, '') : '', alpha = !!m && m.alphaMode !== 'OPAQUE' && !!img, double = !m || m.doubleSided;
    let key;
    if (img) {
      key = `${m.texture}|${alpha}|${double}`;
      if (!byKey.has(key)) {
        const b = base.get(name), same = b && b.w === img.w && b.h === img.h && mean(b.rgba, img.rgba) < 3;
        byKey.set(key, looks.length); looks.push({ img, game: same ? name : null, dark: !!b, alpha, double, image: m.texture, tex: null });
      }
    } else {
      const c = (m ? m.colour : [0.8, 0.8, 0.8]).slice(0, 3).map(srgb), id = c.join();
      let k = plain.findIndex(x => x.join() === id);
      if (k < 0) { k = Math.min(63, plain.length); if (plain.length < 64) plain.push(c); }
      uvOf.set(p, [(k % 8 + 0.5) / 8, (Math.floor(k / 8) + 0.5) / 8]);
      key = 'plain|' + double;
      if (!byKey.has(key)) { byKey.set(key, looks.length); looks.push({ img: null, game: null, dark: false, alpha: false, double, image: 'plain', tex: null }); }
    }
    of.set(p, byKey.get(key));
  }
  // every different picture once, the biggest made smaller until all fit
  const pics = new Map(); let smaller = false;
  for (const k of looks) if (k.img && !k.game && !pics.has(k.image)) { pics.set(k.image, null); sizes.push({ image: k.image, img: k.img, alpha: looks.some(x => x.image === k.image && x.alpha), side: Math.min(L.side, Math.max(k.img.w, k.img.h)) }); }
  const cost = s => { const f = Math.min(1, s.side / Math.max(s.img.w, s.img.h)); return s.img.w * f * s.img.h * f * 0.5 * 4 / 3; };
  while (sizes.reduce((n, s) => n + cost(s), 0) > L.pictures) { const s = sizes.reduce((x, y) => (cost(y) > cost(x) ? y : x)); if (s.side <= 64) break; s.side >>= 1; smaller = true; }
  let n = 0;
  const pack = (t, mips) => { const name = `${prefix}${n++}_BM`; return { name, bytes: buildTex({ name, fmt: 14, width: t.w, height: t.h, mips, data: t.data }) }; };
  for (const s of sizes) { const t = await encodeTexture(s.img, s.side, s.alpha); pics.set(s.image, pack(t, t.mips)); }
  if (plain.length) {
    const rgba = new Uint8Array(64 * 64 * 4);
    for (let y = 0; y < 64; y++) for (let x = 0; x < 64; x++) rgba.set([...(plain[(y >> 3) * 8 + (x >> 3)] || plain[0]), 255], (y * 64 + x) * 4);
    pics.set('plain', pack({ w: 64, h: 64, data: encodeLevel(rgba, 64, 64, 14) }, 1));
  }
  for (const k of looks) if (!k.game) k.tex = pics.get(k.image);
  return { looks, of, uvOf, smaller };
}
/** a picture as a member next to the model's others */
function addTexture(arc, doc, dir, tex) {
  const path = dir + tex.name;
  addTexturePath(doc, path);
  if (arc.get(path, TYPES.TEX)) return;
  let at = -1;
  for (const q of doc.texPaths) { const i = arc.find(q, TYPES.TEX); if (i > at) at = i; }
  arc.members.splice(at >= 0 ? at + 1 : arc.members.length, 0, new Member(path, TYPES.TEX, 2, { data: tex.bytes }));
}
/** the general's part whose material and vertex format the own parts follow: the biggest one */
function pattern(doc) {
  const draws = readDraws(doc), size = o => (o.head[0x44] << 24 | o.head[0x45] << 16 | o.head[0x46] << 8 | o.head[0x47]) >>> 0;
  const drawn = doc.objects.filter(o => draws.some(d => d.obj === objIndex(o)));
  const big = (drawn.length ? drawn : doc.objects).reduce((a, o) => (size(o) > size(a) ? o : a)), d = draws.find(x => x.obj === objIndex(big));
  const mat = Math.max(0, doc.materials.findIndex(m => d && matIndex(m) === d.mat)), multi = doc.objects.some(o => vtxLayout(o).some(([n]) => n === 'pnmtx'));
  // noted before the general's parts go: which of them shows how a mesh of this material is written
  const like = doc.materials.map((m, i) => { const ref = doc.objects[refObjectFor(doc, draws, i, null, multi)]; return { ref, refDrawn: draws.some(x => x.obj === objIndex(ref) && x.mat === matIndex(m)) }; });
  return { mat, like: mi => like[mi] || like[mat] };
}
/** share: a file whose pictures come from the model's file (as the game's own scene hands do): named, not packed again */
function material(arc, doc, dir, look, pat, bright, share = false) {
  if (look.game) {
    // the general's own picture, unchanged: the material that shows it, or his picture on a plain one (scene files don't have it)
    const own = doc.materials.findIndex(m => m.layers.some(l => l.tex === look.game));
    if (own >= 0 && !look.alpha) return own;
    addTexturePath(doc, dir + look.game);
    return cloneMaterial(doc, pat.mat, { name: 'own_' + look.game.slice(0, 40), tex: look.game, noEnv: true, bright2x: true, alphaTest: look.alpha, cull: look.double ? 0 : 2 });
  }
  if (share) addTexturePath(doc, dir + look.tex.name); else addTexture(arc, doc, dir, look.tex);
  return cloneMaterial(doc, pat.mat, { name: 'own_' + look.tex.name, tex: look.tex.name, noEnv: true, bright2x: bright || look.dark, alphaTest: look.alpha, cull: look.double ? 0 : 2 });
}

// ------------------------------------------------------------------------------------------------ the body
const ZONES = [['head', 'body_j004'], ['right', 'body_j008'], ['left', 'body_j012']];
/** the node a part hangs on by what the game hides together (the names end in the part's number: 000 body, 001 head, 002 right, 003 left hand) */
export function zoneNodes(model) {
  const drawn = [...new Set(model.draws.map(d => d.bone))].map(i => model.bones[i]).filter(Boolean), find = re => (drawn.find(b => re.test(b.name)) || {}).name;
  const body = find(/^(body|model)_p000/) || (drawn[0] || model.bones[0]).name;
  return { body, head: find(/^(face|head|model)_p001/) || body, right: find(/^(hand[lr]|model)_p002/) || body, left: find(/^(handl|model)_p003/) || body };
}
/** bone name -> 'head' | 'right' | 'left' | 'body' by the bones above it */
function zoneOfBones(model) {
  const roots = new Map(ZONES.map(([z, b]) => [b, z])), out = new Map();
  model.bones.forEach(b => { let z = 'body'; for (let x = b; x; x = x.parent >= 0 ? model.bones[x.parent] : null) if (roots.has(x.name)) { z = roots.get(x.name); break; } out.set(b.name, z); });
  return out;
}
/** weights as the game has them: few bones, in steps of q, together 1 */
function stepped(inf, most, q) {
  let l = inf.filter(x => x[1] > 0.001).sort((a, b) => b[1] - a[1]).slice(0, most);
  if (!l.length) return l;
  const s = l.reduce((n, x) => n + x[1], 0), top = l[0][0];
  l = l.map(([b, w]) => [b, Math.round(w / s / q)]).filter(x => x[1] > 0);
  if (!l.length) return [[top, 1]];
  l[0][1] += Math.round(1 / q) - l.reduce((n, x) => n + x[1], 0);
  return l.map(([b, w]) => [b, w * q]);
}
/** the file's points as one list in the game's centimetres with their bones by name: weights in steps, few enough blends */
function pointsOf(own, model, most) {
  const names = new Map(model.bones.map(b => [b.name, b])), real = model.bones.filter(b => REAL.test(b.name) && !/^wep_/.test(b.name)), pts = new Map();
  const nearest = (x, y, z) => { let best = real[0], d0 = 1e18; for (const b of real) { const d = (b.bind[3] - x) ** 2 + (b.bind[7] - y) ** 2 + (b.bind[11] - z) ** 2; if (d < d0) { d0 = d; best = b; } } return best.name; };
  for (const p of own.prims) {
    const nv = p.pos.length / 3, u = own.unit, on = p.joints ? null : hangsOn(p, names), l = new Array(nv);
    for (let v = 0; v < nv; v++) {
      const sum = new Map(), near = () => nearest(p.pos[3 * v] * u, p.pos[3 * v + 1] * u, p.pos[3 * v + 2] * u);
      if (p.joints) for (let k = 0; k < 4; k++) { const w = p.weights[4 * v + k]; if (!(w > 0.001)) continue; let n = p.joints[p.jointIdx[4 * v + k]]; if (!names.has(n)) n = near(); sum.set(n, (sum.get(n) || 0) + w); }
      if (!sum.size) sum.set(on || near(), 1);
      l[v] = [...sum];
    }
    pts.set(p, l);
  }
  for (const [n, q] of [[LIMITS.influences, 0.05], [3, 0.1], [3, 0.2], [2, 0.1], [2, 0.25], [2, 0.5]]) {
    const out = new Map([...pts].map(([p, l]) => [p, l.map(x => stepped(x, n, q))])), blends = new Set();
    for (const l of out.values()) for (const x of l) if (x.length > 1) blends.add(x.map(([b, w]) => b + w.toFixed(2)).sort().join());
    if (blends.size + model.bones.length <= most || q === 0.5) return out;
  }
  return pts;
}
/** triangles of `prims` by (zone, look) as meshes for addMesh: Map(key -> {zone, look, pos, nrm, uv, index, joints, weights}) */
function cut(own, looks, inf, boneNo, zoneOf) {
  const parts = new Map();
  for (const p of own.prims) {
    const l = inf.get(p), nrm = p.nrm || computeNormals(p.pos, p.index), look = looks.of.get(p), at = looks.uvOf.get(p), u = own.unit;
    const zones = l.map(x => { const s = { body: 0, head: 0, right: 0, left: 0 }; for (const [b, w] of x) s[zoneOf.get(b) || 'body'] += w; return s; });
    for (let t = 0; t < p.index.length; t += 3) {
      const v3 = [p.index[t], p.index[t + 1], p.index[t + 2]];
      if (v3[0] === v3[1] || v3[1] === v3[2] || v3[0] === v3[2]) continue;
      let zone = 'body', most = -1;
      for (const z of ['body', 'head', 'right', 'left']) { const s = zones[v3[0]][z] + zones[v3[1]][z] + zones[v3[2]][z]; if (s > most + 1e-6) { most = s; zone = z; } }
      const key = zone + look;
      let q = parts.get(key);
      if (!q) { q = { zone, look, pos: [], nrm: [], uv: [], index: [], joints: [], weights: [], seen: new Map() }; parts.set(key, q); }
      let from = q.seen.get(p);
      if (!from) { from = new Map(); q.seen.set(p, from); }
      for (const v of v3) {
        let n = from.get(v);
        if (n === undefined) {
          n = q.pos.length / 3; from.set(v, n);
          q.pos.push(p.pos[3 * v] * u, p.pos[3 * v + 1] * u, p.pos[3 * v + 2] * u); q.nrm.push(nrm[3 * v], nrm[3 * v + 1], nrm[3 * v + 2]);
          q.uv.push(...(at || (p.uv ? [p.uv[2 * v], p.uv[2 * v + 1]] : [0, 0])));
          for (let k = 0; k < 4; k++) { const x = l[v][k]; q.joints.push(x ? boneNo(x[0]) : 0); q.weights.push(x ? x[1] : 0); }
        }
        q.index.push(n);
      }
    }
  }
  return [...parts.values()].map(q => ({ zone: q.zone, look: q.look, pos: new Float32Array(q.pos), nrm: new Float32Array(q.nrm), uv: new Float32Array(q.uv), index: new Uint32Array(q.index), joints: new Uint16Array(q.joints), weights: new Float32Array(q.weights) }));
}
/** a finished model written the compact way, with at most `goal` triangles in the parts called own_* */
function lighten(bytes, lib, goal) {
  const L = new Lighten(bytes, lib), ks = L.meshes.map((m, k) => k).filter(k => L.drawn[k] && /^own_/.test(L.meshes[k].name)), n = ks.reduce((s, k) => s + L.triangles(k), 0);
  return { bytes: L.bytes(n > goal ? L.plan(ks, goal / n) : new Map()), before: n };
}
/** the general's own colour pictures by their short name */
export function gamePictures(arc) {
  const out = new Map();
  for (const m of arc.members) if (m.type === TYPES.TEX && /_BM\d*$/i.test(m.name)) { const t = texRGBA(m.data); out.set(short(m.name), { rgba: t.rgba, w: t.w, h: t.h }); }
  return out;
}

/**
 * The own model into the general's model file. arc: that file (changed); rmdName: the model in it; o: {mode, bright, tag
 * (a word for the picture names), lib (loadSimplifier())}. -> {triangles, before, smaller, looks, pictures}
 */
export async function putModel(arc, rmdName, own, { mode = 'all', bright = false, tag = 'own', lib, pictures = gamePictures(arc) }) {
  const member = arc.get(rmdName, TYPES.RMD), model = parseRmd(member.data), doc = readModel(member.data), dir = rmdName.slice(0, rmdName.lastIndexOf('\\') + 1), L = LIMITS.model;
  const looks = await looksOf(own, pictures, `${short(rmdName)}_${tag}`, L), bones = new Map(boneTable(doc).map(b => [b.name, b.i])), nodes = zoneNodes(model), node = n => model.bones.findIndex(b => b.name === n);
  const parts = cut(own, looks, pointsOf(own, model, L.mixes), n => bones.get(n) ?? 0, zoneOfBones(model)), pat = pattern(doc);
  for (const p of parts) if (p.pos.length / 3 > LIMITS.vertices) throw new Error(`Satu bagian modelmu punya ${num(p.pos.length / 3)} titik. Paling banyak ${num(LIMITS.vertices)}. Kurangi di Blender (Decimate).`);
  const kept = mode === 'all' ? 0 : model.objects.reduce((n, o) => n + o.tris, 0);
  if (mode === 'all') while (doc.objects.length) removeObject(doc, 0);
  const mats = new Map();
  for (const p of parts) {
    if (!mats.has(p.look)) mats.set(p.look, material(arc, doc, dir, looks.looks[p.look], pat, bright));
    addMesh(doc, p, { name: `own_${p.zone}${p.look}`, material: mats.get(p.look), cloneOf: pat.mat, maxInfluences: 4, visBone: node(nodes[p.zone]), ...pat.like(mats.get(p.look)) });
  }
  const r = lighten(writeModel(doc), lib, Math.max(1000, L.triangles - kept));
  member.setData(r.bytes);
  const now = parseRmd(r.bytes);
  return { model: now, triangles: now.objects.reduce((n, o) => n + (/^own_/.test(o.name) ? o.tris : 0), 0), before: r.before, smaller: looks.smaller, draws: now.draws.length, looks, tag, bright, nodes };
}

/**
 * The own head (zone 'head') or a hand into a scene file, taken from the finished model, so both fit together. The scene file's
 * skeleton has fewer body bones: a missing one is replaced by the bone above it. mode 'all': instead of what is there.
 */
export function putScene(arc, rmdName, zone, put, { mode = 'all', lib }) {
  const member = arc.get(rmdName, TYPES.RMD), doc = readModel(member.data), dir = rmdName.slice(0, rmdName.lastIndexOf('\\') + 1), table = boneTable(doc), bones = new Map(table.map(b => [b.name, b.i])), { model, looks } = put;
  const first = table.find(b => REAL.test(b.name)), up = i => { for (let b = model.bones[i]; b; b = b.parent >= 0 ? model.bones[b.parent] : null) if (REAL.test(b.name) && bones.has(b.name)) return bones.get(b.name); return first.i; };
  const mine = model.objects.filter(o => o.name.startsWith('own_' + zone)), d0 = readDraws(doc)[0], pat = pattern(doc);
  if (mode === 'all') {
    if (!mine.length) { while (readDraws(doc).length) hideObject(doc, doc.objects.findIndex(o => objIndex(o) === readDraws(doc)[0].obj)); member.setData(writeModel(doc)); return 0; }
    while (doc.objects.length) removeObject(doc, 0);
  } else if (!mine.length) return 0;
  const mats = new Map();
  for (const o of mine) {
    const g = o.geometry, n = +/\d+$/.exec(o.name)[0], joints = new Uint16Array(g.skinI.length);
    for (let i = 0; i < joints.length; i++) joints[i] = up(g.skinI[i]);
    // two bones that became one: their weights together
    const weights = new Float32Array(g.skinW);
    for (let v = 0; v < weights.length; v += 4) for (let a = 0; a < 4; a++) for (let b = a + 1; b < 4; b++) if (weights[v + b] && joints[v + a] === joints[v + b]) { weights[v + a] += weights[v + b]; weights[v + b] = 0; }
    if (!mats.has(n)) mats.set(n, material(arc, doc, dir, looks.looks[n], pat, put.bright, true));
    const mi = mats.get(n);
    addMesh(doc, { pos: g.pos, nrm: g.nrm, uv: g.uv, index: Uint32Array.from(g.index), joints, weights }, { name: o.name, material: mi, cloneOf: pat.mat, maxInfluences: 4, visBone: d0 ? d0.bone : undefined, ...pat.like(mi) });
  }
  member.setData(lighten(writeModel(doc), lib, LIMITS.model.triangles).bytes);
  return mine.length;
}

// ------------------------------------------------------------------------------------------------ the weapon
/**
 * The move that brings part `a` of a model onto part `b` of the same shape: {R (3x3 rows), t, mirror, off (cm)}, or null when
 * the shapes differ. The points may come in another order: two far points are tried on every place at the same distances.
 */
export function moveBetween(a, b) {
  const sub = (x, y) => [x[0] - y[0], x[1] - y[1], x[2] - y[2]], len = x => Math.hypot(x[0], x[1], x[2]), dot = (x, y) => x[0] * y[0] + x[1] * y[1] + x[2] * y[2], cross = (x, y) => [x[1] * y[2] - x[2] * y[1], x[2] * y[0] - x[0] * y[2], x[0] * y[1] - x[1] * y[0]];
  const points = o => { const g = o.geometry.pos, m = new Map(); for (let i = 0; i < g.length; i += 3) m.set([g[i], g[i + 1], g[i + 2]].map(v => Math.round(v * 50)).join(), [g[i], g[i + 1], g[i + 2]]); return [...m.values()]; };
  const P = points(a), Q = points(b), n = P.length;
  if (n < 4 || Math.abs(n - Q.length) > n * 0.05) return null;
  const middle = l => [0, 1, 2].map(k => l.reduce((s, p) => s + p[k], 0) / l.length), p0 = middle(P), q0 = middle(Q), near = 0.3;
  const p1 = P.reduce((x, p) => (len(sub(p, p0)) > len(sub(x, p0)) ? p : x)), e = sub(p1, p0), p2 = P.reduce((x, p) => (len(cross(e, sub(p, p0))) > len(cross(e, sub(x, p0))) ? p : x)), f = sub(p2, p0);
  if (len(cross(e, f)) < 1) return null;
  const frame = (x0, y0) => { const l = len(x0), x = x0.map(v => v / l), z0 = cross(x, y0), k = len(z0) || 1, z = z0.map(v => v / k); return [x, cross(z, x), z]; }, F = frame(e, f);
  let best = null;
  for (const q1 of Q) {
    const g = sub(q1, q0);
    if (Math.abs(len(g) - len(e)) > near) continue;
    for (const q2 of Q) {
      const h = sub(q2, q0);
      if (Math.abs(len(h) - len(f)) > near || Math.abs(len(sub(q2, q1)) - len(sub(p2, p1))) > near) continue;
      const G = frame(g, h);
      for (const mirror of [false, true]) {
        const z = mirror ? -1 : 1, R = [0, 1, 2].map(r => [0, 1, 2].map(c => F[0][c] * G[0][r] + F[1][c] * G[1][r] + z * F[2][c] * G[2][r])), t = [0, 1, 2].map(r => q0[r] - dot(R[r], p0));
        let off = 0;
        for (const p of P) { const x = [dot(R[0], p) + t[0], dot(R[1], p) + t[1], dot(R[2], p) + t[2]]; let d = 1e9; for (const q of Q) d = Math.min(d, (q[0] - x[0]) ** 2 + (q[1] - x[1]) ** 2 + (q[2] - x[2]) ** 2); off = Math.max(off, Math.sqrt(d)); if (off > (best ? best.off : 1)) break; }
        // a blade is nearly as wide as thick: a mirrored fit must be clearly better than a turned one
        if (off < (best ? best.off * (mirror && !best.mirror ? 0.5 : 1) : 1)) best = { R, t, mirror, off };
      }
    }
  }
  return best;
}
const moved = (part, m) => {
  if (!m) return part;
  const go = (a, T) => { const o = new Float32Array(a.length); for (let i = 0; i < a.length; i += 3) for (let r = 0; r < 3; r++) o[i + r] = m.R[r][0] * a[i] + m.R[r][1] * a[i + 1] + m.R[r][2] * a[i + 2] + T[r]; return o; };
  const index = part.index.slice();
  if (m.mirror) for (let t = 0; t < index.length; t += 3) { const s = index[t + 1]; index[t + 1] = index[t + 2]; index[t + 2] = s; }
  return { ...part, pos: go(part.pos, m.t), nrm: go(part.nrm, [0, 0, 0]), index };
};
/**
 * The own weapon into one weapon file of the general. The first model is the one in his right hand; the file's other models
 * hold the same shape elsewhere (left hand, worn on the body): the own one goes to exactly those places. sheath: keep what
 * else is worn there (the scabbard). -> {places: how many times it was put, left: model names that stay as they are}
 */
export async function putWeapon(arc, own, { bright = false, tag = 'own', lib, sheath = false }) {
  const rmds = arc.members.filter(m => m.type === TYPES.RMD), L = LIMITS.weapon, pictures = gamePictures(arc), left = [];
  const first = parseRmd(rmds[0].data), lead = first.objects[0], dir = rmds[0].name.slice(0, rmds[0].name.lastIndexOf('\\') + 1), looks = await looksOf(own, pictures, `${short(rmds[0].name)}_${tag}`, L);
  const inf = new Map(own.prims.map(p => [p, Array.from({ length: p.pos.length / 3 }, () => [['', 1]])])), parts = cut(own, looks, inf, () => 0, new Map());
  let places = 0, triangles = 0;
  for (const member of rmds) {
    const model = parseRmd(member.data), spots = model.objects.map(o => [o, member === rmds[0] ? (o === model.objects[0] ? { R: [[1, 0, 0], [0, 1, 0], [0, 0, 1]], t: [0, 0, 0], mirror: false } : null) : moveBetween(lead, o)]).filter(x => x[1]);
    if (!spots.length) { left.push(short(member.name)); continue; }
    const doc = readModel(member.data), draws = readDraws(doc), pat = pattern(doc), table = boneTable(doc), worn = model.objects.length > first.objects.length;
    const homes = spots.map(([o, m]) => { const k = doc.objects.findIndex(x => x.name === o.name), d = draws.find(x => x.obj === objIndex(doc.objects[k])); return { m, node: d ? d.bone : undefined, bone: table.find(b => b.name === partBone(doc, table, doc.objects[k])).i }; });
    // what isn't the weapon itself stays only as far as it is wanted
    const keep = new Set(worn && sheath ? model.objects.filter(o => !spots.some(s => s[0] === o)).map(o => o.name) : []);
    for (let k = doc.objects.length - 1; k >= 0; k--) if (!keep.has(doc.objects[k].name)) removeObject(doc, k);
    const mats = new Map();
    homes.forEach((h, i) => parts.forEach(p => {
      if (!mats.has(p.look)) mats.set(p.look, material(arc, doc, dir, looks.looks[p.look], pat, bright));
      const q = moved(p, h.m);
      addMesh(doc, { pos: q.pos, nrm: q.nrm, uv: q.uv, index: q.index, bone: h.bone }, { name: `own_w${i}_${p.look}`, material: mats.get(p.look), cloneOf: pat.mat, visBone: h.node, ...pat.like(mats.get(p.look)) });
    }));
    const r = lighten(writeModel(doc), lib, L.triangles * homes.length);
    member.setData(r.bytes); places += homes.length; triangles = Math.max(triangles, parseRmd(r.bytes).objects.reduce((n, o) => n + (/^own_/.test(o.name) ? o.tris : 0), 0) / homes.length);
  }
  return { places, left, triangles, smaller: looks.smaller };
}
