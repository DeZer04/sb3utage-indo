// The mod data verifier: does a .sb3umod hold anything that would crash the game? One core for the browser (verify.html,
// the export step) and Node (tools/modstudio/verify_mod.mjs). Call it through verify-run.js, which puts it in a worker
// with a time limit, so data that makes a reader loop for ever becomes a finding too.
//   verifyPackage(bytes, game, {onProgress, onFinding}) -> {sha256, id, name, version, author, verdict, findings,
//     checked: {files, members, byType, textures}, unknown: [type names], complete, needGame}
//     game null = the structure alone: the zip, mod.json, the diffs' own form, new members and pictures; what is
//     changed against the game stays open then (needGame, finding BUTUH_GAME)
//   answerOf(result) -> the plain answer: {level, title, text, list: [{what, todo}], more}
//   findings: [{level, code, where, text, also}]      also = how many more copies hold the same problem
//   verdict: 'crash' = at least one finding of that level, 'risk', or 'ok'. 'ok' means that no known cause was found;
//   it never means that the mod is proven safe.
// Levels:
//   crash  a rule that every original file keeps and whose break makes the game read or write outside its data, hands
//          the GPU a broken command list, or leaves a reader without an end; also a package that can't be applied
//   risk   unusual against the original, or not checkable: must be played before it is approved
//   info   good to know, no doubt attached
// The rules were run over every ARC of the original disc (tools/modstudio/calibrate_verify.mjs): none of them gives a
// crash finding there. The payloads are diffs against the original members, so a check always needs the original game.
import { unzipSync, unzlibSync, strFromU8 } from '../vendor/fflate-0.8.2/fflate.esm.js';
import { Arc, TYPES, TYPE_NAMES } from './arc.js';
import { sha1Hex, sha256Hex, equalBytes, hex8 } from './bin.js';
import { isDspw, dspwInfo, checkDspw, decodeDspw, readStrq, strqValues, streamName, streamPath, STRQ_TYPE } from './dspw.js';
import { MUSIC_TABLES } from './soundlist.js';
import { loudness16 } from './pcm.js';
import { checkManifest, applyPackages, skinBase, discPiece, longNames, NAME_LETTERS, NAME_BREAKS, IDS_LETTERS, FORMAT_VERSION, ROSTER_DIR } from './sb3umod.js';
import { vcdiffDecode } from './vcdiff.js';
import { readLmt, decodeTrack } from './lmtdoc.js';
import { parseTex, parsePlt, levelSize, FMT_NAME } from './tex.js';
import { isXfs, parseXfs, xfsObjects } from './xfs.js';
import { parseLds } from './lds.js';
import { parseLsp, LSP_TYPE } from './lsp.js';
import { parseMcl, MCL_TYPE } from './mcl.js';
import { parseMsg, parseFnt, MSG_T, FNT_T } from './captions.js';
import { readEfl, readEco, readMef, readEan, ecoOf, mefOf, checkFx } from './fx.js';
import { parseMoveset } from './moves.js';

export const NAMES = { ...TYPE_NAMES, [LSP_TYPE]: 'LSP', [MCL_TYPE]: 'MCL', [MSG_T]: 'MSG', [FNT_T]: 'FNT' };
/** the resource types of the original disc (the first 8 digits of a member's identity); another one has no loader */
const GAME_TYPES = new Set(('241f5deb 619cf7e7 58a15856 6d5ae854 76820d81 10c460e6 2ea515bf 1bcc4966 19db4587 62a68441 7e33a16c ' +
  '1d609ffb 5e0ef076 4c0db839 167dbbff 5b9071cf 2d12e086 342366f0 3b5a0da5 340ad7f6 73850d05 60dd1b16 276de8b7 32ebc8d5 ' +
  '1b58d96e 39c52040 76042fd2 006f4d08 2be3a5ba 4e397417 51fc779f 3cd26cfd 62ed419a 6450a37a 714ec77c 50d9caaf 42ea212f ' +
  '015d1b6b 052cce4e 255926ef 25fa21cb 0b52347d 280c9cb7 6812d2ec 6246e90d 3d2e1661 38f66fc3 1d3a0e3c 1e1e93bb 4323d83a ' +
  '34338e9a 468c2f93 30fc745f 7c067b17 02833703 398bd2c5 3cfbe7d5 494ce020 404ba9f4 0315e81f 7dc513ba 6005e229 23dbf8ce ' +
  '4cd902bc 314acb2a 4a1d2f4c 75e854b1 0a0e48d4 3934a1ba 140f4d20 0ecd7df4 232e228c 2b40ae8f 1da0352d 5b99f299 0d49baae ' +
  '4115dff1 0c103faa 1accc2dd 4ce8577b 603e58d5').split(' ').map(x => parseInt(x, 16)));
export const LIMITS = { member: 64 << 20, zip: 512 << 20, texture: 1024, packSide: 8192, packBytes: 512 << 20 };

const x = v => '0x' + (v >>> 0).toString(16).toUpperCase();
const mb = n => (n / 1048576).toFixed(n < 10485760 ? 2 : 1) + ' MB';
const num = n => n.toLocaleString('id-ID');
export const typeName = t => NAMES[t >>> 0] || hex8(t);

// ------------------------------------------------------------------------------------------------ bounded reading
/** a read outside the data: the studio's readers would take it as 0, the game reads whatever lies behind it */
export class Outside extends Error {
  constructor(at, len, size, what = '') {
    super(`${what ? what + ' ' : ''}menunjuk ke luar data (posisi ${Number.isFinite(at) ? x(at) : at}${len > 1 ? ' + ' + num(len) + ' byte' : ''}, datanya hanya ${x(size)})`);
    this.outside = true;
  }
}
/** the bytes as the studio's readers want them, but an index or a range outside them throws */
export function guard(d) {
  const n = d.length;
  const cut = name => (a = 0, b = n) => { if (!(a >= 0 && a <= n && b >= a && b <= n)) throw new Outside(a, b - a, n); return d[name](a, b); };
  const own = Object.assign(Object.create(null), { length: n, subarray: cut('subarray'), slice: cut('slice') });
  return new Proxy(d, {
    get(t, k) {
      if (typeof k === 'string') {
        const c = k.charCodeAt(0);
        if ((c >= 48 && c <= 57) || c === 45 || k === 'NaN' || k === 'Infinity') { const i = +k; if (!(i >= 0 && i < n)) throw new Outside(i, 1, n); return t[i]; }
        if (k in own) return own[k];
      }
      const v = Reflect.get(t, k, t);
      return typeof v === 'function' ? v.bind(t) : v;
    },
  });
}
class Reader {
  constructor(d) { this.d = d; this.n = d.length; this.v = new DataView(d.buffer, d.byteOffset, d.length); }
  need(o, len, what) { if (!(o >= 0 && len >= 0 && o + len <= this.n)) throw new Outside(o, len, this.n, what); }
  u8(o, w) { this.need(o, 1, w); return this.d[o]; }
  u16(o, w) { this.need(o, 2, w); return this.v.getUint16(o); }
  s16(o, w) { this.need(o, 2, w); return this.v.getInt16(o); }
  u32(o, w) { this.need(o, 4, w); return this.v.getUint32(o); }
  s32(o, w) { this.need(o, 4, w); return this.v.getInt32(o); }
  f32(o, w) { this.need(o, 4, w); return this.v.getFloat32(o); }
  str(o, w) {
    this.need(o, 1, w);
    let e = o; while (e < this.n && this.d[e]) e++;
    if (e >= this.n) throw new Error(`${w}: teks tanpa akhir`);
    return String.fromCharCode(...this.d.subarray(o, Math.min(e, o + 256)));
  }
  /** a float that must be a number: the count of the ones that aren't */
  bad(o, n, w) { this.need(o, 4 * n, w); let k = 0; for (let i = 0; i < n; i++) if (!Number.isFinite(this.v.getFloat32(o + 4 * i))) k++; return k; }
}
const why = e => (e && e.message) || String(e);

// ------------------------------------------------------------------------------------------------ RMD (models)
const SECTIONS = ['Defs', 'Bones', 'Vertices', 'Normals', 'Colors', 'UVs', 'FurVec', 'FurPos', 'Materials', 'Shaders', 'Objects', 'Textures', 'Palettes', 'UserData'];
const PRIM = { 0x80: 4, 0x90: 3, 0x98: 3, 0xA0: 3, 0xA8: 2, 0xB0: 2, 0xB8: 1 };       // GX primitives -> fewest vertices
const CSIZE = [2, 3, 4, 2, 3, 4], NSIZE = [1, 1, 2, 2, 4];

/** one RMD member. add(level, code, text); returns what the comparison with the original and the ARC need */
export function checkRmd(d, add) {
  const r = new Reader(d), R = { ok: true, joints: new Set(), parts: new Set(), texPaths: [], tris: 0, verts: 0, draws: 0, nodes: 0 };
  const part = (label, fn) => {
    try { return fn(); } catch (e) { R.ok = false; add('crash', e.outside ? 'RMD_LUAR' : 'RMD_RUSAK', `Model rusak (${label}): ${why(e)}.`); return undefined; }
  };
  if (d.length < 0x160 || d[0] || d[1] !== 0x44 || d[2] !== 0x4D || d[3] !== 0x52) { R.ok = false; add('crash', 'RMD_RUSAK', 'Isinya bukan model RMD.'); return R; }
  const H = o => r.u32(o);
  const ver = H(4);
  if (ver !== 0x38) add('crash', 'RMD_VERSI', `Versi model ${x(ver)}, game memakai 0x38.`);
  const nMat = H(8), nTex = H(0x0C), nPart = H(0x10), nJoint = H(0x18), nNode = H(0x1C), cOpa = H(0x28), cXlu = H(0x2C);
  R.nodes = nNode;

  part('daftar tekstur', () => {
    const t = H(0x148);
    r.need(t, 8 * nTex, 'daftar tekstur');
    for (let i = 0; i < nTex; i++) R.texPaths.push(r.str(H(t + 8 * i + 4), 'nama tekstur ' + i));
  });
  part('tulang', () => {
    const rec = H(0x130), loc = H(0x134), inv = H(0x138);
    if (nJoint > 254) add('crash', 'RMD_TULANG', `${nJoint} tulang; nomor tulang hanya sampai 254.`);
    r.need(rec, 0x1C * nJoint, 'tabel tulang'); r.need(loc, 0x40 * nJoint, 'matriks tulang'); r.need(inv, 0x40 * nJoint, 'matriks tulang');
    for (let j = 0; j < 256; j++) { const k = d[0x30 + j]; if (k !== 0xFF) { if (k >= nJoint) add('crash', 'RMD_TULANG', `Tulang ${j} memakai data nomor ${k}, padahal hanya ada ${nJoint}.`); else R.joints.add(j); } }
    let nan = r.bad(loc, 16 * nJoint) + r.bad(inv, 16 * nJoint);
    for (let i = 0; i < nJoint; i++) {
      const o = rec + 0x1C * i, parent = d[o + 1], node = r.u16(o + 4);
      nan += r.bad(o + 8, 5);
      if (parent !== 0xFF && parent >= nJoint) add('crash', 'RMD_TULANG', `Induk tulang ${d[o]} (nomor ${parent}) tidak ada.`);
      if (d[o + 2] !== 0xFF && d[o + 2] >= nJoint) add('crash', 'RMD_TULANG', `Pasangan tulang ${d[o]} (nomor ${d[o + 2]}) tidak ada.`);
      if (node !== 0xFFFF && node >= nNode) add('crash', 'RMD_TULANG', `Tulang ${d[o]} memakai node ${node}, padahal hanya ada ${nNode}.`);
      let k = i, steps = 0;
      while (k !== 0xFF && k < nJoint && steps <= nJoint) { k = d[rec + 0x1C * k + 1]; steps++; }
      if (steps > nJoint) { add('crash', 'RMD_TULANG_PUTAR', `Induk tulang ${d[o]} berputar tanpa akhir.`); break; }
    }
    if (nan) add('crash', 'RMD_NAN', `${nan} angka tulang bukan angka yang sah (NaN atau tak hingga).`);
  });

  // ---- the Nintendo model inside
  const M = part('blok BRRES', () => {
    const bres = H(0x154), size = H(0x15C);
    r.need(bres, size, 'blok BRRES'); r.need(bres, 0x10, 'blok BRRES');
    if (bres & 31) add('crash', 'RMD_SEJAJAR', 'Blok model tidak sejajar 32 byte.');
    if (r.u32(bres) !== 0x62726573) throw new Error('tanda "bres" tidak ada');
    for (let i = bres; i + 4 <= d.length; i += 4) if (r.u32(i) === 0x4D444C30) return i;
    throw new Error('MDL0 tidak ada');
  });
  if (M === undefined) return R;
  const S = {};
  const dict = o => {
    r.need(o, 8, 'daftar isi');
    const n = r.u32(o + 4), out = [];
    r.need(o + 8, 16 * (n + 1), 'daftar isi');
    for (let i = 1; i <= n; i++) { const e = o + 8 + 16 * i, off = o + r.s32(e + 12); r.need(off, 4, 'isi daftar'); out.push({ name: r.str(o + r.s32(e + 8), 'nama'), off }); }
    return out;
  };
  if (!part('daftar isi', () => {
    if (r.u32(M + 8) !== 11) throw new Error(`MDL0 versi ${r.u32(M + 8)}, game memakai 11`);
    SECTIONS.forEach((nm, i) => { const o = r.s32(M + 16 + 4 * i); S[nm] = o ? dict(M + o) : []; });
    return true;
  })) return R;
  const info = M + 0x4C;
  let nMtx = 0, mtx = null;
  if (!part('tabel matriks', () => {
    const t = info + r.s32(info + 0x24);
    nMtx = r.u32(t); r.need(t + 4, 4 * nMtx, 'tabel matriks');
    mtx = new Int32Array(nMtx);
    for (let i = 0; i < nMtx; i++) { mtx[i] = r.s32(t + 4 + 4 * i); if (mtx[i] >= S.Bones.length) add('crash', 'RMD_MATRIKS', `Matriks ${i} memakai node ${mtx[i]}, padahal hanya ada ${S.Bones.length}.`); }
    return true;
  })) return R;
  if (nNode !== S.Bones.length) add('crash', 'RMD_JUMLAH_NODE', `Header menulis ${nNode} node, modelnya berisi ${S.Bones.length}.`);

  part('node', () => {
    const at = new Set(S.Bones.map(b => b.off)), seen = new Set();
    let nan = 0;
    for (const { name, off } of S.Bones) {
      r.need(off, 0xD0, 'node ' + name);
      const ix = r.u32(off + 0x0C), mt = r.u32(off + 0x10);
      if (ix >= S.Bones.length || seen.has(ix)) add('crash', 'RMD_NODE', `Nomor node ${name} (${ix}) salah atau ganda.`);
      seen.add(ix);
      if (mt >= nMtx) add('crash', 'RMD_MATRIKS', `Node ${name} memakai matriks ${mt}, padahal hanya ada ${nMtx}.`);
      for (const f of [0x5C, 0x60, 0x64, 0x68]) { const k = r.s32(off + f); if (k && !at.has(off + k)) add('crash', 'RMD_NODE', `Sambungan node ${name} menunjuk ke tempat yang bukan node.`); }
      nan += r.bad(off + 0x20, 9) + r.bad(off + 0x40, 7) + r.bad(off + 0x70, 24);
      let p = off, steps = 0;
      while (p && steps <= S.Bones.length) { const k = r.s32(p + 0x5C, 'induk node'); p = k ? p + k : 0; steps++; }
      if (steps > S.Bones.length) { add('crash', 'RMD_NODE_PUTAR', `Induk node ${name} berputar tanpa akhir.`); break; }
    }
    if (nan) add('crash', 'RMD_NAN', `${nan} angka node bukan angka yang sah (NaN atau tak hingga).`);
  });

  // ---- vertex arrays
  const arrays = {};
  for (const [key, sec] of [['pos', 'Vertices'], ['nrm', 'Normals'], ['clr', 'Colors'], ['uv', 'UVs']]) {
    arrays[key] = new Map();
    for (const { name, off } of S[sec]) part('titik ' + name, () => {
      r.need(off, 0x20, 'kepala');
      const size = r.u32(off), at = off + r.s32(off + 8), index = r.u32(off + 0x10), comp = r.u32(off + 0x14), type = r.u32(off + 0x18);
      let stride, count, item;
      if (key === 'clr') { stride = d[off + 0x1C]; count = r.u16(off + 0x1E); item = CSIZE[type]; }
      else { stride = d[off + 0x1D]; count = r.u16(off + 0x1E); item = NSIZE[type] * (key === 'pos' ? (comp ? 3 : 2) : key === 'nrm' ? (comp ? 9 : 3) : (comp ? 2 : 1)); if (d[off + 0x1C] > 31) add('crash', 'RMD_TITIK', `Skala ${name} salah (${d[off + 0x1C]}).`); }
      if (!item) throw new Error('jenis data ' + type + ' tidak dikenal');
      if (key === 'nrm' && comp === 2) item = stride;
      if (stride < item) throw new Error(`jarak antar titik ${stride} byte, isinya ${item} byte`);
      r.need(at, stride * count, `${num(count)} titik`);
      if (at + stride * count > off + size) throw new Error(`${num(count)} titik tidak muat di bloknya`);
      if (arrays[key].has(index)) add('crash', 'RMD_TITIK', `Nomor data titik ${index} dipakai dua kali (${name}).`);
      arrays[key].set(index, { name, count });
      if (key !== 'clr' && type === 4) {
        let nan = 0;
        for (let i = 0; i < count; i++) nan += r.bad(at + i * stride, item / 4);
        if (nan) add('risk', 'RMD_NAN_TITIK', `${name}: ${num(nan)} angka titik bukan angka yang sah (NaN atau tak hingga); bentuknya bisa melar ke mana-mana.`);
      }
    });
  }

  // ---- materials
  const texNames = new Set(S.Textures.map(t => t.name)), shaderAt = new Set(S.Shaders.map(s => s.off)), matSeen = new Set();
  R.layers = [];
  for (const { name, off } of S.Materials) part('material ' + name, () => {
    r.need(off, 0x418, 'kepala');
    const size = r.u32(off), ix = r.u32(off + 0x0C), nl = r.u32(off + 0x2C), dl = off + r.s32(off + 0x3C), sh = off + r.s32(off + 0x28);
    r.need(off, size, 'isi'); r.need(dl, 0x180, 'perintah GPU');
    if (ix >= S.Materials.length || matSeen.has(ix)) add('crash', 'RMD_MATERIAL', `Nomor material ${name} (${ix}) salah atau ganda.`);
    matSeen.add(ix);
    if (dl & 31) add('crash', 'RMD_SEJAJAR', `Perintah GPU material ${name} tidak sejajar 32 byte.`);
    if (!shaderAt.has(sh)) add('crash', 'RMD_SHADER', `Material ${name} tidak punya shader.`);
    if (nl > 8) throw new Error(`${nl} lapis tekstur, paling banyak 8`);
    for (let k = 0; k < nl; k++) {
      const L = off + r.s32(off + 0x30) + 0x34 * k;
      r.need(L, 0x34, 'lapis tekstur');
      const tn = r.str(L + r.s32(L), 'nama tekstur'), map = r.u32(L + 0x10);
      R.layers.push(tn);
      if (map > 7) add('crash', 'RMD_MATERIAL', `Material ${name} memakai slot tekstur ${map}, paling banyak 7.`);
      if (!texNames.has(tn)) add('risk', 'RMD_TEKSTUR_LEPAS', `Material ${name} memakai tekstur ${tn} yang tidak ada di daftar tekstur modelnya.`);
    }
    walkGX(r, dl, dl + 0x180, null, 'material ' + name);
  });
  for (const { name, off } of S.Shaders) part('shader ' + name, () => r.need(off, r.u32(off), 'isi'));

  // ---- node and draw lists
  const lists = Object.fromEntries(S.Defs.map(e => [e.name, e.off])), draws = [];
  for (const { name, off } of S.Defs) part('daftar ' + name, () => {
    let p = off;
    for (;;) {
      const op = r.u8(p, 'daftar ' + name);
      if (op === 1) break;
      if (op === 2) { const b = r.u16(p + 1), m = r.u16(p + 3); if (b >= S.Bones.length || m >= nMtx) throw new Error(`node ${b} atau matriks ${m} tidak ada`); p += 5; }
      else if (op === 3) {
        const id = r.u16(p + 1), n = r.u8(p + 3); let sum = 0;
        r.need(p + 4, 6 * n, 'bobot');
        if (id >= nMtx) throw new Error(`matriks ${id} tidak ada (hanya ${nMtx})`);
        for (let k = 0; k < n; k++) { const m = r.u16(p + 4 + 6 * k), w = r.f32(p + 6 + 6 * k); if (m >= nMtx || mtx[m] < 0) throw new Error(`campuran tulang memakai matriks ${m} yang bukan node`); if (!Number.isFinite(w)) throw new Error('bobot tulang bukan angka yang sah'); sum += w; }
        if (Math.abs(sum - 1) > 0.05) R.weights = (R.weights || 0) + 1;
        p += 4 + 6 * n;
      } else if (op === 4) { draws.push({ xlu: name === 'DrawXlu', mat: r.u16(p + 1), obj: r.u16(p + 3), bone: r.u16(p + 5) }); r.need(p, 8, 'gambar'); p += 8; }
      else if (op === 5 || op === 6) { if (r.u16(p + 1) >= nMtx) throw new Error(`matriks ${r.u16(p + 1)} tidak ada`); r.need(p, 5, 'node'); p += 5; }
      else throw new Error(`perintah ${op} tidak dikenal`);
    }
  });
  if (R.weights) add('risk', 'RMD_BOBOT', `${R.weights} campuran bobot tulang tidak berjumlah 1; bentuknya bisa rusak saat bergerak.`);
  R.draws = draws.length;
  const opa = draws.filter(q => !q.xlu).length, xlu = draws.length - opa;
  draws.forEach((q, k) => { if (q.mat >= S.Materials.length || q.obj >= S.Objects.length || q.bone >= S.Bones.length) add('crash', 'RMD_GAMBAR', `Gambar ke-${k + 1} memakai material ${q.mat}/${S.Materials.length}, objek ${q.obj}/${S.Objects.length}, node ${q.bone}/${S.Bones.length}: salah satunya tidak ada.`); });
  // nDraw::ScnMdlAccess allocates (+0x28 + +0x2C) * 8 + 1 bytes and a body fade copies every draw entry into them
  if (cOpa + cXlu < draws.length) add('crash', 'RMD_JUMLAH_GAMBAR', `Header menyediakan tempat untuk ${cOpa + cXlu} gambar, modelnya punya ${draws.length}. Game menulis melewati memorinya saat model memudar (mati, menghilang, kamera dekat) dan bisa crash.`);
  else if ((!cOpa && opa) || (!cXlu && xlu)) add('risk', 'RMD_JUMLAH_GAMBAR', `Header menulis ${cOpa} gambar padat + ${cXlu} tembus pandang, modelnya ${opa} + ${xlu}. Sebagian bisa tidak tergambar saat model memudar.`);
  else if (cOpa !== opa || cXlu !== xlu) add('info', 'RMD_JUMLAH_GAMBAR', `Header menyediakan tempat untuk ${cOpa + cXlu} gambar, modelnya hanya punya ${draws.length}. Hanya boros memori, tidak berbahaya.`);
  if (nMat !== S.Materials.length) add(nMat < S.Materials.length ? 'crash' : 'risk', 'RMD_JUMLAH_MATERIAL', `Header menulis ${nMat} material, modelnya punya ${S.Materials.length}.`);

  part('bagian model', () => {
    const nt = H(0x140), pt = H(0x13C), ids = new Map();
    r.need(nt, 4 * nNode, 'tabel node'); r.need(pt, 0x10 * nPart, 'tabel bagian');
    for (let k = 0; k < nPart; k++) {
      const id = r.u32(pt + 16 * k), node = r.u32(pt + 16 * k + 4);
      if (ids.has(id)) add('crash', 'RMD_BAGIAN', `Bagian ${id} tercatat dua kali.`);
      ids.set(id, k); R.parts.add(id);
      if (node >= nNode) add('crash', 'RMD_BAGIAN', `Bagian ${id} memakai node ${node}, padahal hanya ada ${nNode}.`);
    }
    for (let i = 0; i < nNode; i++) { const v = r.u32(nt + 4 * i); if (v !== 0xFFFFFFFF && (v & 0xFFFF) === 0xFFFF && !ids.has(v >>> 16)) add('crash', 'RMD_BAGIAN', `Node ${i} masuk bagian ${v >>> 16} yang tidak tercatat.`); }
  });

  // ---- objects: the GPU lists
  const objSeen = new Set();
  for (const { name, off } of S.Objects) part('objek ' + name, () => {
    r.need(off, 0x68, 'kepala');
    const ix = r.u32(off + 0x3C), single = r.s32(off + 0x08);
    if (ix >= S.Objects.length || objSeen.has(ix)) add('crash', 'RMD_OBJEK', `Nomor objek ${name} (${ix}) salah atau ganda.`);
    objSeen.add(ix);
    if (single >= nMtx) throw new Error(`matriks ${single} tidak ada (hanya ${nMtx})`);
    const ml = off + r.s32(off + 0x64), nm = r.u32(ml, 'daftar matriks');
    r.need(ml + 4, 2 * nm, 'daftar matriks');
    for (let k = 0; k < nm; k++) if (r.u16(ml + 4 + 2 * k) >= nMtx) throw new Error(`daftar matriks memuat nomor ${r.u16(ml + 4 + 2 * k)}, hanya ada ${nMtx}`);
    const sBuf = r.u32(off + 0x18), sUse = r.u32(off + 0x1C), sAt = off + 0x18 + r.s32(off + 0x20);
    const pBuf = r.u32(off + 0x24), pUse = r.u32(off + 0x28), pAt = off + 0x24 + r.s32(off + 0x2C);
    r.need(sAt, sBuf, 'persiapan GPU'); r.need(pAt, pBuf, 'perintah GPU');
    if (sUse > sBuf || pUse > pBuf) throw new Error('perintah GPU lebih panjang dari tempatnya');
    if ((sAt | pAt | sBuf | pBuf | sUse | pUse) & 31) throw new Error('perintah GPU tidak sejajar 32 byte');
    const cp = {};
    walkGX(r, sAt, sAt + sUse, cp, 'persiapan');
    const lo = cp[0x50] || 0, hi = cp[0x60] || 0, lay = [];
    if (lo !== r.u32(off + 0x0C) || hi !== r.u32(off + 0x10)) throw new Error('susunan titik di header berbeda dari perintah GPU');
    const array = (map, id, what, cnt) => { const a = map.get(id); if (!a) throw new Error(`${what} nomor ${id} tidak ada`); return a.count; };
    if (lo & 1) lay.push(['m', 1, 0]);
    for (let t = 0; t < 8; t++) if ((lo >> (1 + t)) & 1) lay.push(['t', 1, 0]);
    for (const [key, sh, at, map, what] of [['pos', 9, 0x48, arrays.pos, 'posisi'], ['nrm', 11, 0x4A, arrays.nrm, 'normal'], ['clr0', 13, 0x4C, arrays.clr, 'warna'], ['clr1', 15, 0x4E, arrays.clr, 'warna']]) {
      const t = (lo >> sh) & 3;
      if (t === 1) throw new Error('titik ditulis langsung (tidak dipakai game)');
      if (t) lay.push([key, t - 1, array(map, r.s16(off + at), what), what]);
    }
    for (let t = 0; t < 8; t++) {
      const ty = (hi >> (2 * t)) & 3;
      if (ty === 1) throw new Error('UV ditulis langsung (tidak dipakai game)');
      if (ty) lay.push(['uv' + t, ty - 1, array(arrays.uv, r.s16(off + 0x50 + 2 * t), 'UV'), 'UV']);
    }
    if (!lay.some(l => l[0] === 'pos')) throw new Error('tidak punya posisi titik');
    if (!(lo & 1) && single < 0) throw new Error('tidak punya matriks');
    const vsz = lay.reduce((s, l) => s + l[1], 0), over = new Map(), slots = new Set();
    let p = pAt, verts = 0, tris = 0, badSlot = 0, badLoad = 0, freeSlot = 0;
    const end = pAt + pUse;
    while (p < end) {
      const op = d[p++];
      if (op === 0) continue;
      if (op === 0x20 || op === 0x28 || op === 0x30 || op === 0x38) {
        const id = r.u16(p, 'matriks'), addr = r.u16(p + 2, 'matriks') & 0xFFF; p += 4;
        if (id >= nMtx) badLoad++;
        if (op === 0x20) { if (addr % 12 || addr / 12 > 9) badSlot++; else slots.add(addr / 12); }
        continue;
      }
      const kind = op & 0xF8;
      if (!(kind in PRIM)) throw new Error(`perintah GPU ${x(op)} tidak dikenal`);
      const n = r.u16(p, 'bentuk'); p += 2;
      if (p + n * vsz > end) throw new Error(`bentuk dengan ${num(n)} titik terpotong`);
      if (n < PRIM[kind]) R.thin = (R.thin || 0) + 1;
      verts += n; tris += kind === 0x90 ? n / 3 : kind === 0x80 ? n / 2 : kind === 0x98 || kind === 0xA0 ? Math.max(0, n - 2) : 0;
      for (let k = 0; k < n; k++) for (let a = 0; a < lay.length; a++) {
        const L = lay[a], v = L[1] === 1 ? d[p] : (d[p] << 8) | d[p + 1];
        p += L[1];
        if (L[0] === 'm') { if (v % 3 || v > 27) badSlot++; else if (!slots.has(v / 3)) freeSlot++; }
        else if (L[0] !== 't' && v >= L[2]) { const q = over.get(L[0]) || { what: L[3], n: 0, max: 0, count: L[2] }; q.n++; q.max = Math.max(q.max, v); over.set(L[0], q); }
      }
    }
    for (const q of over.values()) add('crash', 'RMD_INDEKS', `Objek ${name}: ${num(q.n)} titik memakai ${q.what} nomor sampai ${num(q.max)}, padahal hanya ada ${num(q.count)}.`);
    if (badLoad) add('crash', 'RMD_MATRIKS', `Objek ${name}: ${num(badLoad)} kali memuat matriks yang tidak ada (hanya ${nMtx}).`);
    if (badSlot) add('crash', 'RMD_SLOT', `Objek ${name}: ${num(badSlot)} titik memakai slot matriks yang tidak ada.`);
    if (freeSlot) add('risk', 'RMD_SLOT', `Objek ${name}: ${num(freeSlot)} titik memakai slot matriks yang belum diisi; bentuknya bisa rusak.`);
    // more than there are does no harm (a mod played like that works)
    if (r.u32(off + 0x40) !== verts) add(r.u32(off + 0x40) > verts ? 'info' : 'risk', 'RMD_HITUNG', `Objek ${name}: header menulis ${num(r.u32(off + 0x40))} titik, isinya ${num(verts)}.`);
    R.verts += verts; R.tris += tris;
  });
  if (R.thin) add('risk', 'RMD_BENTUK', `${num(R.thin)} bentuk punya titik terlalu sedikit.`);
  R.textures = [...texNames];
  return R;
}
/** the GX commands of a set-up list: register loads and nothing else; cp collects the CP registers */
function walkGX(r, p, end, cp, what) {
  while (p < end) {
    const op = r.u8(p);
    if (op === 0) p++;
    else if (op === 0x08) { if (cp) cp[r.u8(p + 1)] = r.u32(p + 2); p += 6; }
    else if (op === 0x10) p += 5 + 4 * ((r.u16(p + 1) & 0xF) + 1);
    else if (op === 0x61) p += 5;
    else throw new Error(`${what}: perintah GPU ${x(op)} tidak dikenal`);
    if (p > end) throw new Error(`${what}: perintah GPU terpotong`);
  }
}

/** what a changed model lost against the original one */
function compareRmd(a, o, add) {
  if (!a.ok || !o.ok) return;
  const gone = [...o.joints].filter(j => !a.joints.has(j)), parts = [...o.parts].filter(p => !a.parts.has(p));
  if (gone.length) add('risk', 'RMD_TULANG_HILANG', `${gone.length} tulang model asli tidak ada lagi (${gone.slice(0, 12).join(', ')}${gone.length > 12 ? ', …' : ''}). Gerakan, senjata, atau efek yang menempel di sana bisa membuat game crash.`);
  if (parts.length) add('risk', 'RMD_BAGIAN_HILANG', `${parts.length} bagian model asli tidak ada lagi (${parts.slice(0, 12).join(', ')}). Game memakainya untuk menyembunyikan atau menampilkan bagian tubuh dan senjata.`);
  if (a.verts > 2 * o.verts && a.verts - o.verts > 6000) add('risk', 'RMD_BERAT', `Model punya ${num(a.verts)} titik, aslinya ${num(o.verts)}. Game bisa melambat atau kehabisan memori gambar.`);
}

// ------------------------------------------------------------------------------------------------ TEX, PLT
export function checkTex(d, add) {
  let t;
  try { t = parseTex(guard(d)); } catch (e) { add('crash', 'TEX_RUSAK', `Tekstur rusak: ${why(e)}.`); return null; }
  if (!t.width || !t.height || t.width > LIMITS.texture || t.height > LIMITS.texture) { add('crash', 'TEX_UKURAN', `Ukuran ${t.width}x${t.height}; Wii hanya bisa sampai 1024x1024.`); return t; }
  const most = 1 + Math.floor(Math.log2(Math.max(t.width, t.height)));
  if (t.mips < 1 || t.mips > most) add('crash', 'TEX_MIP', `${t.mips} tingkat ukuran, tekstur ${t.width}x${t.height} paling banyak ${most}.`);
  else {
    const last = t.levels[t.levels.length - 1];
    if (last.off + last.size > d.length) add('crash', 'TEX_TERPOTONG', `Gambar ${t.width}x${t.height} ${FMT_NAME[t.fmt]} butuh ${num(last.off + last.size)} byte, datanya hanya ${num(d.length)}.`);
    const pow = n => (n & (n - 1)) === 0;
    if (t.mips > 1 && !(pow(t.width) && pow(t.height))) add('risk', 'TEX_UKURAN', `Tekstur ${t.width}x${t.height} punya tingkat ukuran, tapi sisinya bukan kelipatan dua (64, 128, 256, …).`);
  }
  return t;
}
export function checkPlt(d, add) {
  try {
    const p = parsePlt(guard(d));
    if (p.fmt > 2) add('crash', 'PLT_RUSAK', `Jenis palet ${p.fmt} tidak dikenal.`);
    if (!p.count) add('crash', 'PLT_RUSAK', 'Palet kosong.');
    return p;
  } catch (e) { add('crash', 'PLT_RUSAK', `Palet rusak: ${why(e)}.`); return null; }
}
/** the largest palette entry a texture's pixels name (C4 / C8 / C14X2) */
function topIndex(d, t) {
  const L = t.levels[0], end = Math.min(d.length, L.off + levelSize(t.fmt, L.w, L.h));
  let hi = 0;
  if (t.fmt === 8) for (let i = L.off; i < end; i++) { const b = d[i], a = Math.max(b >> 4, b & 15); if (a > hi) hi = a; }
  else if (t.fmt === 9) for (let i = L.off; i < end; i++) { if (d[i] > hi) hi = d[i]; }
  else for (let i = L.off; i + 1 < end; i += 2) { const v = ((d[i] << 8) | d[i + 1]) & 0x3FFF; if (v > hi) hi = v; }
  return hi;
}

// ------------------------------------------------------------------------------------------------ LMT (motions)
/** one LMT member; returns {slots: [used?]} */
export function checkLmt(d, add) {
  const r = new Reader(d), used = [];
  const per = new Map(), note = (level, code, what, i, extra) => {   // the same problem in many motions: one line
    const k = code + what, q = per.get(k) || { level, code, what, at: new Set(), n: 0, extra }; q.at.add(i); q.n++; per.set(k, q);
  };
  const flush = () => { for (const q of per.values()) { const l = [...q.at]; add(q.level, q.code, `Gerakan ${l.slice(0, 8).join(', ')}${l.length > 8 ? ` dan ${l.length - 8} lainnya` : ''}: ${q.what}${q.extra ? ` (${q.extra})` : ''}.`); } };
  if (d.length < 8 || d[0] || d[1] !== 0x54 || d[2] !== 0x4D || d[3] !== 0x4C) { add('crash', 'LMT_RUSAK', 'Isinya bukan daftar gerakan LMT.'); return null; }
  if (r.u16(4) !== 56) add('crash', 'LMT_VERSI', `Versi gerakan ${r.u16(4)}, game memakai 56.`);
  const n = r.u16(6);
  try { r.need(8, 4 * n, 'tabel gerakan'); } catch (e) { add('crash', 'LMT_LUAR', `Daftar gerakan rusak: ${why(e)}.`); return null; }
  // read by the offsets, as the game does: another tool may lay the parts out in another order
  const floats = (o, k) => Array.from({ length: k }, (_, c) => r.f32(o + 4 * c));
  const motion = o => {
    r.need(o, 0x150, 'kepala');
    const t = r.u32(o), tc = r.u32(o + 4), m = { frames: r.u32(o + 8), loop: r.s32(o + 12), end: floats(o + 16, 8), tracks: [], groups: [] };
    r.need(t, 0x24 * tc, 'tabel tulang');
    for (let k = 0; k < tc; k++) {
      const a = t + 0x24 * k, size = r.u32(a + 8), off = r.u32(a + 12), ext = r.u32(a + 32), q = { joint: d[a], usage: d[a + 2], type: d[a + 3], weight: r.f32(a + 4), ref: floats(a + 16, 4), buf: null, ext: null };
      if (size) { r.need(off, size, 'kunci tulang ' + q.joint); q.buf = d.subarray(off, off + size); }
      if (ext) { r.need(ext, 32, 'batas tulang ' + q.joint); q.ext = d.subarray(ext, ext + 32); }
      if (q.type < 1 || q.type > 7) throw new Error(`jenis kunci ${q.type} tidak dikenal (tulang ${q.joint})`);
      if (!q.ext && (q.type === 4 || q.type === 5 || q.type === 7)) throw new Error(`tulang ${q.joint} tidak punya data batas`);
      if (!q.buf && q.type > 2) throw new Error(`tulang ${q.joint} tidak punya kunci`);
      m.tracks.push(q);
    }
    for (let g = 0; g < 4; g++) {
      const go = o + 0x30 + 0x48 * g, c = r.u32(go + 0x40), at = r.u32(go + 0x44), events = [];
      if (c) r.need(at, 8 * c, 'kejadian grup ' + g);
      for (let k = 0; k < c; k++) events.push([r.u32(at + 8 * k), r.u32(at + 8 * k + 4)]);
      m.groups.push({ events });
    }
    return m;
  };
  let most = 0, broken = false;
  for (let i = 0; i < n; i++) {
    const o = r.u32(8 + 4 * i);
    used.push(o !== 0);
    if (!o) continue;
    let m;
    try { m = motion(o); } catch (e) { broken = true; note('crash', e.outside ? 'LMT_LUAR' : 'LMT_RUSAK', why(e), i); continue; }
    if (!(m.frames >= 1 && m.frames <= 0xFFFF)) { note('crash', 'LMT_FRAME', `panjangnya ${m.frames} frame`, i); continue; }
    if (m.loop >= m.frames) note('crash', 'LMT_FRAME', 'titik ulangnya di luar gerakan', i);      // negative = no loop (-1, once -17)
    most = Math.max(most, m.tracks.length);
    if (m.end.some(v => !Number.isFinite(v))) note('crash', 'LMT_NAN', 'posisi akhirnya bukan angka yang sah (NaN)', i);
    const seen = new Set();
    for (const t of m.tracks) {
      const k = t.joint + ':' + t.usage;
      if (seen.has(k)) note('risk', 'LMT_GANDA', 'satu tulang punya dua data yang sama', i, 'tulang ' + t.joint);
      seen.add(k);
      if (t.usage > 5) note('crash', 'LMT_RUSAK', `jenis data tulang ${t.usage} tidak dikenal`, i);
      if (!Number.isFinite(t.weight) || t.ref.some(v => !Number.isFinite(v))) { note('crash', 'LMT_NAN', 'angka tulangnya bukan angka yang sah (NaN)', i, 'tulang ' + t.joint); continue; }
      if (t.type === 1 || t.type === 2) continue;
      let keys;
      try { keys = decodeTrack({ ...t, buf: guard(t.buf) }); } catch (e) { note('crash', 'LMT_KUNCI', e.outside ? 'kunci tulangnya terpotong' : `kunci tulangnya rusak: ${why(e)}`, i, 'tulang ' + t.joint); continue; }
      if (keys.some(q => q[1].some(v => !Number.isFinite(v)))) note('crash', 'LMT_NAN', 'angka tulangnya bukan angka yang sah (NaN)', i, 'tulang ' + t.joint);
      const last = keys[keys.length - 1][0];
      // the game walks the keys by their durations: too short a run walks on behind the track's data
      if (last < m.frames - 1) note('crash', 'LMT_PENDEK', 'data tulangnya habis sebelum gerakan selesai', i, `tulang ${t.joint}: frame ${last} dari ${m.frames - 1}`);
      else if (last > m.frames - 1) note('risk', 'LMT_PANJANG', 'data tulangnya lebih panjang dari gerakannya', i, `tulang ${t.joint}: frame ${last} dari ${m.frames - 1}`);
    }
    m.groups.forEach((g, q) => {
      if (!g.events.length) return;
      const sum = g.events.reduce((s, e) => s + e[1], 0);
      if (sum < m.frames) note('crash', 'LMT_KEJADIAN', `daftar kejadiannya (grup ${q}) habis sebelum gerakan selesai`, i, `${sum} dari ${m.frames} frame`);
      else if (sum > m.frames) note('risk', 'LMT_KEJADIAN', `daftar kejadiannya (grup ${q}) lebih panjang dari gerakannya`, i, `${sum} dari ${m.frames} frame`);
    });
  }
  if (!broken) try { readLmt(guard(d)); } catch { add('info', 'LMT_SUSUNAN', 'Urutan isi file gerakan berbeda dari buatan game (dibuat alat lain); isinya sudah diperiksa satu per satu.'); }
  flush();
  return { slots: used, tracks: most };
}
function compareLmt(a, o, add) {
  if (!a || !o) return;
  // the disc: at most 54 in fights, 171 in cutscenes
  if (a.tracks > Math.max(64, o.tracks || 0)) add('risk', 'LMT_TULANG', `Ada gerakan dengan ${a.tracks} data tulang, di file aslinya paling banyak ${o.tracks}.`);
  if (a.slots.length < o.slots.length) add('crash', 'LMT_SLOT', `Daftar gerakan hanya ${a.slots.length} slot, aslinya ${o.slots.length}. Game membaca di luar tabel saat memakai gerakan yang hilang.`);
  const gone = o.slots.map((u, i) => (u && i < a.slots.length && !a.slots[i] ? i : -1)).filter(i => i >= 0);
  if (gone.length) add('risk', 'LMT_KOSONG', `${gone.length} gerakan yang ada di game asli sekarang kosong (slot ${gone.slice(0, 12).join(', ')}${gone.length > 12 ? ', …' : ''}). Game bisa crash saat memainkannya.`);
}

// ------------------------------------------------------------------------------------------------ parameters, layouts, scenes, text
function checkXfs(d, add) {
  try {
    const p = parseXfs(guard(d), { strict: true });
    let nan = 0;
    const paths = new Map();
    for (const o of xfsObjects(p.root)) for (const [k, v] of Object.entries(o)) {
      if (k[0] === '$') continue;
      const deep = q => { if (typeof q === 'number') { if (!Number.isFinite(q)) nan++; } else if (Array.isArray(q)) q.forEach(deep); else if (q && q.path && q.type) paths.set(q.path, q.type); };
      deep(v);
    }
    return { schema: p.schema, paths, nan };
  } catch (e) { add('crash', 'XFS_RUSAK', `Data pengaturan rusak: ${why(e)}.`); return null; }
}
const schemaKey = s => s.classes.map(c => hex8(c.hash) + ':' + c.props.map(p => `${p.name},${p.type},${p.size}`).join(';')).join('|');
function compareXfs(a, o, add) {
  if (!a || !o) return;
  if (a.schema.version !== o.schema.version) add('crash', 'XFS_SKEMA', `Versi data pengaturan ${a.schema.version}, aslinya ${o.schema.version}.`);
  else if (schemaKey(a.schema) !== schemaKey(o.schema)) add('risk', 'XFS_SKEMA', 'Susunan kolom data pengaturan berbeda dari aslinya; game bisa salah membacanya.');
  // a few of the game's own files hold one such number
  if (a.nan > o.nan) add('risk', 'XFS_NAN', `${a.nan} angka pengaturan bukan angka yang sah (NaN atau tak hingga), di file aslinya ${o.nan}.`);
  a.fresh = [...a.paths.keys()].filter(p => !o.paths.has(p));
}
function checkLsp(d, add) {
  try {
    const l = parseLsp(guard(d)), n = l.panes.length;
    let nan = 0;
    l.panes.forEach((p, i) => {
      nan += [...p.pos, p.rot, ...p.scale].filter(v => !Number.isFinite(v)).length;
      let k = p.parent, s = 0;
      while (k >= 0 && s <= n) { k = l.panes[k].parent; s++; }
      if (s > n) add('crash', 'LSP_PUTAR', `Induk pane ${p.name || i} berputar tanpa akhir.`);
      const raw = new DataView(d.buffer, d.byteOffset + 0x10 + 176 * i + 0x38, 4).getInt32(0);
      if (raw >= n) add('crash', 'LSP_RUSAK', `Induk pane ${p.name || i} (nomor ${raw}) tidak ada.`);
    });
    if (nan) add('crash', 'LSP_NAN', `${nan} angka letak menu bukan angka yang sah (NaN).`);
    return l;
  } catch (e) { add('crash', 'LSP_RUSAK', `Tata letak menu rusak: ${why(e)}.`); return null; }
}
function compareLsp(a, o, add) {
  if (!a || !o) return;
  if (a.version !== o.version) add('crash', 'LSP_VERSI', `Versi tata letak ${a.version}, aslinya ${o.version}.`);
  if (a.panes.length < o.panes.length) add('risk', 'LSP_HILANG', `Tata letak punya ${a.panes.length} pane, aslinya ${o.panes.length}. Kode menu memakai pane menurut nomornya.`);
  if (a.anims < o.anims) add('risk', 'LSP_HILANG', `Tata letak punya ${a.anims} animasi, aslinya ${o.anims}.`);
}
function checkLds(d, add) {
  try {
    const s = parseLds(guard(d));
    let nan = 0;
    for (const o of s.objects) for (const p of o.props.values()) for (const k of p.keys) for (const v of [].concat(k.value)) if (typeof v === 'number' && !Number.isFinite(v)) nan++;
    if (nan) add('crash', 'LDS_NAN', `${nan} angka jadwal adegan bukan angka yang sah (NaN).`);
    return s;
  } catch (e) { add('crash', 'LDS_RUSAK', `Jadwal adegan rusak: ${why(e)}.`); return null; }
}
function checkMcl(d, add) {
  try {
    const cuts = parseMcl(guard(d));
    let nan = 0;
    for (const c of cuts) for (const a of [c.eye, c.target, c.quat, c.fov]) for (const v of a) if (!Number.isFinite(v)) nan++;
    if (nan) add('crash', 'MCL_NAN', `${nan} angka kamera bukan angka yang sah (NaN).`);
    return cuts;
  } catch (e) { add('crash', 'MCL_RUSAK', `Daftar kamera rusak: ${why(e)}.`); return null; }
}
function checkMsg(d, add) {
  try {
    const s = parseMsg(guard(d)), r = new Reader(d), total = r.u32(8), cnt = s.length, base = 16 + 8 * cnt;
    let out = 0, open = 0;
    for (let i = 0; i < cnt; i++) {
      const off = r.u32(16 + 8 * i), len = r.u32(20 + 8 * i);
      if (!len) continue;
      if (off + len > total || base + 2 * (off + len) > d.length) { out++; continue; }
      if (r.u16(base + 2 * (off + len - 1)) !== 0xFFFF) open++;
    }
    if (out) add('crash', 'MSG_LUAR', `${num(out)} teks menunjuk ke luar data.`);
    if (open) add('crash', 'MSG_AKHIR', `${num(open)} teks tidak punya tanda akhir; game terus membaca data di belakangnya.`);
    return { count: cnt };
  } catch (e) { add('crash', 'MSG_RUSAK', `Teks rusak: ${why(e)}.`); return null; }
}
function checkFnt(d, add) {
  try { return { count: parseFnt(guard(d)).glyphs.length }; } catch (e) { add('crash', 'FNT_RUSAK', `Daftar huruf rusak: ${why(e)}.`); return null; }
}
const fewer = (what, code) => (a, o, add) => { if (a && o && a.count < o.count) add('risk', code, `${num(a.count)} ${what}, aslinya ${num(o.count)}. Game bisa meminta yang sudah tidak ada.`); };

// effects (fx.js): elements, the list of a character's effects, the calls, the atlas tables
function checkEfl(d, add) {
  try {
    const E = readEfl(guard(d));
    const odd = E.els.filter(e => ![...e.pos, e.size].every(Number.isFinite)).length;
    if (odd) add('crash', 'EFEK_ANGKA', `${num(odd)} lapisan efek punya letak atau ukuran yang bukan angka.`);
    return { count: E.count };
  } catch (e) { add('crash', 'EFEK_RUSAK', `Efek rusak: ${why(e)}.`); return null; }
}
const reader = (fn, code, what) => (d, add) => { try { return { count: fn(guard(d)).length }; } catch (e) { add('crash', code, `${what} rusak: ${why(e)}.`); return null; } };
const checkEco = reader(readEco, 'DAFTAR_EFEK', 'Daftar efek'), checkMef = reader(readMef, 'PANGGILAN_EFEK', 'Tabel panggilan efek'), checkEan = reader(readEan, 'GAMBAR_EFEK', 'Tabel gambar efek');

const isLdsData = d => d.length > 0x30 && d[0] === 0 && d[1] === 0x4C && d[2] === 0x44 && d[3] === 0x53;
// ------------------------------------------------------------------------------------------------ sounds
/** the lists of streamed sounds (STRQ) in an ARC; what they say about a file is compared in checkTables() */
function checkStrq(d, add) {
  try { return { rows: readStrq(guard(d)) }; } catch (e) { add('crash', 'TABEL_SUARA', `Daftar suara rusak: ${why(e).replace(/\.$/, '')}.`); return null; }
}
function compareStrq(a, o, add) {
  if (!a || !o) return;
  const names = new Set(a.rows.map(r => r.name.toLowerCase())), gone = o.rows.filter(r => !names.has(r.name.toLowerCase()));
  if (gone.length) add('risk', 'SUARA_TABEL', `Daftar suara kehilangan ${gone.length} suara asli (${gone[0].name}).`);
}
/** one streamed sound file (.dspw). orig: the game's own, or null. Returns dspwInfo() of it */
export function checkSound(data, orig, add) {
  const bad = checkDspw(data);
  for (const f of bad) add(f.level, f.code, `File suara: ${f.text.replace(/\.$/, '')}.`);
  if (bad.some(f => f.level === 'crash')) return null;
  const info = dspwInfo(data), o = orig && dspwInfo(orig);
  if (o && (o.rate !== info.rate || o.channels !== info.channels)) add('risk', 'SUARA_BEDA', `Suaranya ${info.rate} Hz ${info.channels} kanal, aslinya ${o.rate} Hz ${o.channels} kanal.`);
  const level = b => { const d = decodeDspw(b); let clip = 0; for (const x of d.pcm) for (let i = 2; i < x.length; i++) if (Math.abs(x[i]) > 32700 && Math.abs(x[i - 1]) > 32700 && Math.abs(x[i - 2]) > 32700) clip++; return { ...loudness16(d.pcm, d.rate), clip: clip / d.samples }; };
  const l = level(data);
  if (l.peak < -60) { if (!orig || level(orig).peak >= -60) add('info', 'SUARA_HENING', 'Suara ini hening. Kalau bukan sengaja, pilih filenya lagi di tab Suara.'); }
  else if (l.clip > 0.001 && (!orig || level(orig).clip < l.clip)) add('info', 'SUARA_PECAH', 'Suara ini pecah di bagian yang keras. Turunkan volumenya di tab Suara, atau pakai rekaman yang lebih pelan.');
  return info;
}

/** [reader, comparison] of a member, or null when the studio can't read its type */
function rulesOf(type, d) {
  switch (type >>> 0) {
    case TYPES.RMD: return [checkRmd, compareRmd];
    case TYPES.TEX: return [checkTex, null];
    case TYPES.PLT: return [checkPlt, null];
    case TYPES.LMT: return [checkLmt, compareLmt];
    case LSP_TYPE: return [checkLsp, compareLsp];
    case MCL_TYPE: return [checkMcl, null];
    case MSG_T: return [checkMsg, fewer('teks', 'MSG_HILANG')];
    case FNT_T: return [checkFnt, fewer('huruf', 'FNT_HILANG')];
    case TYPES.EFL: return [checkEfl, null];
    case TYPES.ECO: return [checkEco, fewer('efek', 'EFEK_HILANG')];
    case TYPES.MEF: return [checkMef, fewer('panggilan efek', 'EFEK_HILANG')];
    case TYPES.EAN: return [checkEan, fewer('kelompok gambar', 'EFEK_HILANG')];
    case STRQ_TYPE: return [checkStrq, compareStrq];
    default:
  }
  if (isXfs(d)) return [checkXfs, compareXfs];
  if (isLdsData(d)) return [checkLds, null];
  return null;
}
const quiet = () => {};
/** the names of the pictures in the model file that belongs to a scene file (plNNN_ev_face / _ev_hand) of the same character */
function modelPictures(files, path) {
  const m = /^(.*\/pl\d{3})_ev_(?:face|hand)(_2p)?\.arc$/.exec(path), d = m && files.get(`${m[1]}_model${m[2] || ''}.arc`);
  try { return new Set(d ? Arc.parse(d).members.filter(x => x.type === TYPES.TEX).map(x => x.name) : []); } catch { return new Set(); }
}
/** the general the character is made from whose folder holds `path` */
const baseOf = (man, path) => { const c = (man.characters || []).find(x => path.startsWith(`${ROSTER_DIR}${man.id}/${x.id}/`)); return c ? c.base : -1; };
const textOf = d => Array.from(d, c => String.fromCharCode(c)).join('');
/** a moveset file that only names the partner who comes along: default_ally = 0..108 (the game's list of partners) */
const onlyPartner = d => { const l = textOf(d).split(/\r?\n/).filter(x => x.trim() && !/^\s*#/.test(x)); const m = l.length === 1 && /^\s*default_ally\s*=\s*(\d{1,3})\s*$/.exec(l[0]); return !!m && +m[1] < 109; };
const magicOf = d => Array.from(d.subarray(0, 4), c => (c > 32 && c < 127 ? String.fromCharCode(c) : c ? '?' : '')).join('') || '-';

/**
 * One member by its data. orig: the original member's data, or null (an added one).
 * add(level, code, text). Returns {info, read: was there a reader}.
 */
export function checkMember(type, data, orig, add) {
  if (!data.length) { add('crash', 'KOSONG', 'Isinya kosong (0 byte).'); return { read: true }; }
  // the kind of data must stay what the game's loader for this type expects
  if (orig && orig.length >= 4 && !equalBytes(data.subarray(0, 4), orig.subarray(0, 4)) && orig[0] === 0 && orig[1] > 32) {
    add('crash', 'JENIS', `Isinya berjenis ${magicOf(data)}, aslinya ${magicOf(orig)}.`);
    return { read: true };
  }
  const rules = rulesOf(type, data);
  if (!rules) {
    if (orig && orig[0] === 0 && orig[1] > 32 && data.length >= 6 && !equalBytes(data.subarray(4, 6), orig.subarray(4, 6))) add('crash', 'VERSI', 'Versi isinya berbeda dari aslinya.');
    const big = orig ? `${num(data.length)} byte, aslinya ${num(orig.length)}` : `${num(data.length)} byte, member baru`;
    add('risk', 'TAK_DIPERIKSA', `Isinya tidak bisa diperiksa: belum ada pembaca untuk jenis ini (${big}).`);
    return { read: false };
  }
  const info = rules[0](data, add);
  if (orig && rules[1]) rules[1](info, rules[0](orig, quiet), add);
  return { read: true, info };
}

// ------------------------------------------------------------------------------------------------ an ARC as a whole
const short = p => p.replace(/^nativeWii\/(rom\/)?/, '');
const label = m => `${m.name} (${typeName(m.type)})`;
/**
 * The merged ARC against the original one. info: Map(key -> checkMember's info) of the changed members.
 * folder: the unpacked size of the largest original ARC in the same folder (0 = unknown).
 * shared: names of battle.arc, where effects find what their own ARC lacks (null = unknown, effects not checked).
 * own: a file of an extra character, as the set of the pictures in his model file: his scene hands and head take them from there, as
 * the game's own hands take the general's. Its battle files don't share the game's heap: together they may take 11,500 KB, a general of
 * the disc takes 3,939 to 4,366 KB (heap_size.py of the project), so one file may well be a few hundred KB bigger.
 */
export function checkArc(arc, orig, info, folder, add, shared = null, own = null) {
  const seen = new Set();
  let total = 0;
  for (const m of arc.members) {
    if (m.name.length >= 64) add('crash', 'NAMA_PANJANG', `Nama ${m.name.length} huruf, paling banyak 63.`, label(m));
    if (!m.name) add('crash', 'NAMA_KOSONG', 'Ada member tanpa nama.');
    // eslint-disable-next-line no-control-regex
    if (/[^\x20-\x7e]/.test(m.name) || m.name.includes('/')) add('risk', 'NAMA_ANEH', 'Nama memakai huruf yang tidak dipakai game (garis pemisahnya harus \\).', label(m));
    if (seen.has(m.key)) add('crash', 'GANDA', 'Ada dua member dengan nama dan jenis yang sama.', label(m));
    seen.add(m.key);
    total += m.size;
  }
  if (arc.members.length > 0xFFFF) add('crash', 'TERLALU_BANYAK', `${arc.members.length} member, paling banyak 65535.`);
  for (const m of orig ? orig.members : []) if (!seen.has(m.key)) add('risk', 'DIHAPUS', 'Member asli dihapus. Game crash bila masih memintanya.', label(m));
  const first = orig ? orig.members.reduce((s, m) => s + m.size, 0) : 0;
  if (orig && total > first) {
    const most = own ? first + (2 << 20) : Math.max(first, folder || 0);
    if (own ? total > most : total > 1.1 * most) add('risk', 'BESAR', `Setelah dibuka ${mb(total)}, aslinya ${mb(first)}, ${own ? 'paling banyak' : 'yang terbesar di folder ini'} ${mb(most)}. Memori game bisa habis.`);
    else if (total > 1.25 * first) add('info', 'BESAR', `Setelah dibuka ${mb(total)}, aslinya ${mb(first)} (${own ? 'paling banyak' : 'yang terbesar di folder ini'} ${mb(most)}).`);
  }
  // a character's effects: every one in the list there, every call and motion naming one that exists, pictures along
  const lists = shared ? arc.members.filter(m => m.type === TYPES.ECO && /^effect\\xls\\efl_pl\d{3}$/i.test(m.name)) : [];
  if (lists.length && arc.members.some(m => info.has(m.key) && [TYPES.EFL, TYPES.ECO, TYPES.MEF, TYPES.LMT].includes(m.type))) for (const l of lists) {
    const pl = l.name.slice(-5).toLowerCase(), motions = [];
    if (!ecoOf(arc, pl) || !mefOf(arc, pl)) continue;
    try {
      if (orig) for (const m of arc.members) if (m.type === TYPES.LMT && info.has(m.key) && new RegExp(`(pl|wp)${pl.slice(2)}(?!\\d)`, 'i').test(m.name)) { const o = orig && orig.get(m.name, m.type); motions.push({ doc: readLmt(m.data), before: o && readLmt(o.data) }); }
      for (const t of checkFx(pl, arc, shared, { motions, orig })) add('crash', 'EFEK_PUTUS', `Efek: ${t}.`, label(l));
    } catch { /* a broken member has its own finding */ }
  }
  // textures: what a changed model names, and what a changed texture needs
  const has = (name, type) => seen.has(name + ':' + hex8(type));
  for (const m of arc.members) {
    const c = info.get(m.key);
    if (!c || !c.info) continue;
    if (m.type === TYPES.RMD) {
      const om = orig && orig.get(m.name, m.type);
      const old = new Set(om ? checkRmd(om.data, quiet).texPaths : []);
      for (const p of c.info.texPaths) {
        if (has(p, TYPES.TEX) || (own && own.has(p))) continue;
        if (old.has(p) && !(orig.get(p, TYPES.TEX))) continue;            // the original model also takes it from another ARC
        add('risk', 'TEKSTUR_HILANG', `Tekstur ${p} dipakai model ini, tapi tidak ada di file yang sama.`, label(m));
      }
    } else if (c.info.fresh) {
      for (const p of c.info.fresh) if (!arc.members.some(q => q.name === p)) add('risk', 'SUMBER_HILANG', `Pengaturan ini sekarang meminta ${p}, yang tidak ada di file yang sama.`, label(m));
    } else if (m.type === TYPES.TEX && [8, 9, 10].includes(c.info.fmt)) {
      const pl = arc.get(m.name, TYPES.PLT);
      if (!pl) { if (!orig || !orig.get(m.name, m.type) || orig.get(m.name, TYPES.PLT)) add('crash', 'PALET_HILANG', `Tekstur ${FMT_NAME[c.info.fmt]} tanpa palet (PLT) dengan nama yang sama.`, label(m)); continue; }
      let n = 0;
      try { n = parsePlt(guard(pl.data)).count; } catch { continue; }
      const top = c.info.levels.length ? topIndex(m.data, c.info) : 0;
      if (top >= n) add('risk', 'PALET_KURANG', `Gambarnya memakai warna nomor ${top}, paletnya hanya ${n} warna.`, label(m));
    }
  }
}

// ------------------------------------------------------------------------------------------------ Dolphin texture packs
let CRC = null;
function crc32(d, a, b) {
  if (!CRC) { CRC = new Uint32Array(256); for (let i = 0; i < 256; i++) { let c = i; for (let k = 0; k < 8; k++) c = c & 1 ? 0xEDB88320 ^ (c >>> 1) : c >>> 1; CRC[i] = c >>> 0; } }
  let c = 0xFFFFFFFF;
  for (let i = a; i < b; i++) c = CRC[(c ^ d[i]) & 255] ^ (c >>> 8);
  return (c ^ 0xFFFFFFFF) >>> 0;
}
/** a picture of textures/: its size in memory (0 when broken) */
export function checkPicture(name, d, add) {
  const r = new Reader(d), side = (w, h) => {
    if (!w || !h) { add('crash', 'GAMBAR_UKURAN', `Ukuran gambar ${w}x${h}.`); return false; }
    if (w > 16384 || h > 16384) { add('crash', 'GAMBAR_UKURAN', `Gambar ${w}x${h} lebih besar dari yang bisa dipakai kartu grafis.`); return false; }
    if (w > LIMITS.packSide || h > LIMITS.packSide) add('risk', 'GAMBAR_UKURAN', `Gambar ${w}x${h} terlalu besar untuk banyak HP.`);
    return true;
  };
  const m = /tex1_(\d+)x(\d+)_.*?(?:_mip(\d+))?\.(png|dds)$/i.exec(name);
  if (!m) add('info', 'GAMBAR_NAMA', 'Nama gambar bukan nama tekstur Dolphin; gambar ini tidak akan dipakai.');
  try {
    if (/\.dds$/i.test(name)) {
      if (r.u32(0) !== 0x44445320) throw new Error('tanda DDS tidak ada');
      const le = o => { r.need(o, 4, 'kepala DDS'); return r.v.getUint32(o, true); };
      if (le(4) !== 124 || le(76) !== 32) throw new Error('kepala DDS salah');
      const h = le(12), w = le(16), four = le(84), mips = Math.max(1, le(28));
      if (!side(w, h)) return 0;
      if (mips > 15) throw new Error(`${mips} tingkat ukuran`);
      const block = { 0x31545844: 8, 0x33545844: 16, 0x35545844: 16, 0x30315844: 16 }[four], bits = le(88);
      if (!block && !bits) throw new Error('jenis gambar DDS tidak dikenal');
      let need = 128 + (four === 0x30315844 ? 20 : 0), a = w, b = h, mem = 0;
      for (let i = 0; i < mips; i++) { mem += block ? Math.ceil(a / 4) * Math.ceil(b / 4) * block : Math.ceil(a * bits / 8) * b; a = Math.max(1, a >> 1); b = Math.max(1, b >> 1); }
      need += mem;
      if (need > d.length) throw new Error(`terpotong: butuh ${num(need)} byte, ada ${num(d.length)}`);
      return mem;
    }
    if (r.u32(0) !== 0x89504E47 || r.u32(4) !== 0x0D0A1A0A) throw new Error('bukan PNG');
    let p = 8, W = 0, H = 0, depth = 0, ct = 0, lace = 0, done = false, first = true;
    const idat = [];
    while (p < d.length && !done) {
      const n = r.u32(p, 'potongan'), type = strFromU8(d.subarray(p + 4, p + 8), true);
      r.need(p, 12 + n, 'potongan ' + type);
      if (crc32(d, p + 4, p + 8 + n) !== r.u32(p + 8 + n)) throw new Error(`isi potongan ${type} rusak (CRC tidak cocok)`);
      if (first && type !== 'IHDR') throw new Error('tidak diawali IHDR');
      first = false;
      if (type === 'IHDR') { W = r.u32(p + 8); H = r.u32(p + 12); depth = d[p + 16]; ct = d[p + 17]; lace = d[p + 20]; if (!side(W, H)) return 0; }
      else if (type === 'IDAT') idat.push(d.subarray(p + 8, p + 8 + n));
      else if (type === 'IEND') done = true;
      p += 12 + n;
    }
    if (!done) throw new Error('terpotong (akhir gambar tidak ada)');
    const ch = { 0: 1, 2: 3, 3: 1, 4: 2, 6: 4 }[ct];
    if (!ch || ![1, 2, 4, 8, 16].includes(depth)) throw new Error('jenis warna tidak dikenal');
    const z = new Uint8Array(idat.reduce((s, q) => s + q.length, 0)); let o = 0; for (const q of idat) { z.set(q, o); o += q.length; }
    let raw;
    try { raw = unzlibSync(z); } catch { throw new Error('isi gambar tidak bisa dibuka'); }
    if (!lace && raw.length < (Math.ceil(W * ch * depth / 8) + 1) * H) throw new Error('isi gambar lebih sedikit dari ukurannya');
    if (m) {
      const k = m[3] ? +m[3] : 0, w0 = Math.max(1, +m[1] >> k), h0 = Math.max(1, +m[2] >> k);
      if (W * h0 !== H * w0) add('risk', 'GAMBAR_BENTUK', `Gambar ${W}x${H}, teksturnya ${m[1]}x${m[2]}: bentuknya berbeda.`);
      else if (W % w0) add('info', 'GAMBAR_BENTUK', `Gambar ${W}x${H} bukan kelipatan bulat tekstur ${m[1]}x${m[2]}.`);
    }
    return W * H * 4;
  } catch (e) { add('risk', 'GAMBAR_RUSAK', `Gambar rusak: ${why(e)}. Tekstur ini tidak akan tampil.`); return 0; }
}

// ------------------------------------------------------------------------------------------------ the package
/** the package itself is broken: the app refuses it, so nothing reaches the game */
const PACKAGE = /^(PAKET|PAKET_JALUR|FORMAT_BARU|MANIFEST|PATCH_RUSAK|HASIL_BEDA|SALINAN_BEDA|DITOLAK|BEDA_ASLI|TIDAK_ADA)$/;
/** what a finding means and what to do about it, without technical words: [codes, what, todo] */
const PLAIN = [
  [/^BEDA_ASLI$/, 'Mod dibuat dari game yang sudah dipatch.', 'Buat ulang dari game asli Jepang.', 'crash'],
  [/^BEDA_ASLI$/, 'File game yang kamu buka bukan yang asli.', 'Pilih RVZ/ISO asli Jepang, lalu periksa lagi.', 'risk'],
  [/^BUTUH_GAME$/, 'Isi mod belum dibandingkan dengan game.', 'Pilih file game untuk cek lengkap.'],
  [/^FORMAT_BARU$/, 'File mod ini memakai format yang lebih baru dari pemeriksa ini.', 'Perbarui Mod Studio, lalu periksa lagi. Filenya sendiri belum tentu salah.'],
  [/^JALUR_PANJANG$/, 'Kode mod dan karakternya terlalu panjang. Game bisa macet di loading.', 'Pendekkan ID mod dan ID karakternya (berdua paling banyak 21 huruf), lalu ekspor lagi. Levelnya di game mulai dari awal.', 'crash'],
  [/^JALUR_PANJANG$/, 'Kode mod dan karakternya terlalu panjang, jadi sebagian filenya tidak pernah dilepas dari memori.', 'Kalau mod ini belum dibagikan, pendekkan ID mod dan ID karakternya.'],
  [PACKAGE, 'File mod rusak atau tidak lengkap.', 'Ekspor ulang dari Mod Studio, lalu kirim lagi.'],
  [/^RMD_JUMLAH_GAMBAR$/, 'Model punya bagian tambahan yang tidak muat di memori game.', 'Mod ini dibuat dengan Mod Studio lama. Buat ulang aksesorinya di Mod Studio terbaru, lalu ekspor lagi.', 'crash'],
  [/^RMD_(TULANG|BAGIAN)_HILANG$/, 'Ada tulang atau bagian model asli yang hilang.', 'Coba serangan, ganti senjata, dan cutscene karakter ini.'],
  [/^(RMD_BERAT|BESAR)$/, 'Poligon modelnya jauh lebih banyak dari aslinya, jadi memberatkan HP dengan RAM kecil.', 'Kurangi dengan Ringankan di Mod Studio (tab Model 3D), atau coba di misi yang ramai.'],
  [/^(TEKSTUR_HILANG|SUMBER_HILANG|RMD_TEKSTUR_LEPAS)$/, 'Ada tekstur atau file yang diminta mod, tapi tidak ikut di dalamnya.', 'Tambahkan filenya, atau lihat hasilnya di game.'],
  [/^RMD_/, 'Model 3D-nya rusak.', 'Impor ulang modelnya, atau kembalikan ke model asli.', 'crash'],
  [/^RMD_/, 'Model 3D-nya tidak biasa.', 'Lihat bentuknya di game saat bergerak.'],
  [/^(TEX_|PLT_|PALET_)/, 'Ada tekstur yang rusak atau salah ukuran.', 'Impor ulang gambarnya, paling besar 1024x1024.'],
  [/^GAMBAR_MEMORI$/, 'Gambar HD-nya terlalu banyak untuk sebagian HP.', 'Kecilkan ukuran gambarnya.'],
  [/^GAMBAR_/, 'Ada gambar HD yang rusak atau salah ukuran.', 'Simpan ulang gambarnya sebagai PNG.'],
  [/^LMT_KOSONG$/, 'Ada gerakan asli yang jadi kosong.', 'Coba semua serangan karakter ini.'],
  [/^LMT_/, 'Ada gerakan yang rusak.', 'Impor ulang gerakannya, atau kembalikan ke yang asli.', 'crash'],
  [/^LMT_/, 'Ada gerakan yang tidak biasa.', 'Coba gerakan yang diubah di game.'],
  [/^(MSG_|FNT_)/, 'Ada teks yang rusak atau hilang.', 'Kembalikan teksnya ke yang asli, lalu ubah lagi.'],
  [/^(LSP_|LDS_|MCL_|XFS_)/, 'Ada pengaturan, menu, atau adegan yang rusak.', 'Kembalikan bagian itu ke yang asli, lalu ubah lagi.', 'crash'],
  [/^(LSP_|LDS_|MCL_|XFS_)/, 'Ada pengaturan, menu, atau adegan yang tidak biasa.', 'Buka bagian itu di game.'],
  [/^(MACET|BERHENTI)$/, 'Ada data yang membuat pemeriksaan macet; game kemungkinan ikut macet.', 'Kembalikan bagian itu ke yang asli.'],
  [/^(SUARA_\w+|TABEL_SUARA)$/, 'Ada file suara yang rusak.', 'Ganti lagi suaranya di tab Suara Mod Studio, lalu ekspor lagi.', 'crash'],
  [/^SUARA_TABEL$/, 'Panjang suaranya tidak cocok dengan daftar suara di game.', 'Ganti lagi suaranya di tab Suara Mod Studio, lalu ekspor lagi: daftarnya ikut disesuaikan.'],
  [/^SUARA_BEDA$/, 'Suara penggantinya memakai format yang berbeda dari aslinya.', 'Ganti lagi suaranya di tab Suara Mod Studio, lalu ekspor lagi.'],
  [/^SUARA_SAMBUNGAN$/, 'Sambungan ulang lagunya salah: terdengar bunyi "tek" setiap lagu berulang.', 'Ganti lagi lagunya di tab Suara Mod Studio, lalu ekspor lagi.'],
  [/^SUARA_/, 'Ada suara yang tidak biasa.', 'Dengarkan suaranya di game.'],
  [/^TAK_DIPERIKSA$/, 'Ada isi yang belum bisa dibaca pemeriksa ini.', 'Mainkan bagian yang diubah.'],
  [/^DIHAPUS$/, 'Mod menghapus file asli game.', 'Mainkan bagian yang diubah.'],
  [/./, 'Ada file yang susunannya salah.', 'Ekspor ulang dari Mod Studio, lalu kirim lagi.', 'crash'],
  [/./, 'Ada file yang tidak biasa.', 'Mainkan bagian yang diubah.'],
];
/**
 * The 3D models of a package that are far bigger than the original ones, from its mod.json alone:
 * [{model, times, ratio, member, paths}], the heaviest first. The mod library's rule (server/modlib/validate.py,
 * heavy()); ratio is what Decimate needs to get back to about twice the original, paths the files that hold it.
 */
export function heavyModels(manifest) {
  const out = new Map();
  for (const f of manifest.files || []) {
    for (const m of f.kind === 'arc' ? f.members || [] : []) {
      if (String(m.type).toLowerCase() !== '58a15856' || !(m.src_size > 0) || !(m.dst_size >= 3 * m.src_size) || m.dst_size - m.src_size < 150000) continue;
      const model = String(m.member).split('\\').pop(), times = Math.round(10 * m.dst_size / m.src_size) / 10, was = out.get(model);
      if (!was) out.set(model, { times, member: m.member, paths: [f.path] });
      else { was.paths.push(f.path); was.times = Math.max(was.times, times); }
    }
  }
  return [...out].map(([model, { times, member, paths }]) => ({ model, times, ratio: Math.max(0.05, Math.floor(40 / times) / 20), member, paths })).sort((a, b) => b.times - a.times);
}
export const TITLE = { crash: 'Akan crash', risk: 'Perlu dicek', ok: 'Aman' };
/** the result in one sentence, and at most four plain lines of what is wrong and what to do */
export function answerOf(res) {
  const heavy = res.findings.filter(f => f.level !== 'info'), hard = heavy.filter(f => f.level === 'crash');
  const real = hard.filter(f => !PACKAGE.test(f.code)), codes = new Set(heavy.map(f => f.code));
  const level = real.length ? 'crash' : heavy.length ? 'risk' : 'ok';
  const text = real.length ? 'Ada data rusak yang bisa menghentikan game.'
    : hard.length ? (codes.has('FORMAT_BARU') ? 'File mod ini belum bisa diperiksa di sini.' : 'File mod ini tidak bisa dipasang.')
      : codes.size === 1 && codes.has('BUTUH_GAME') ? 'Filenya utuh, tapi isinya baru bisa dicek penuh dengan file game.'
        : codes.has('BEDA_ASLI') ? 'File game yang dipakai bukan yang asli, jadi belum semua bisa dicek.'
          : heavy.length ? 'Tidak ada yang pasti membuat crash, tapi coba dulu di game.' : 'Tidak ditemukan penyebab crash yang dikenal.';
  const list = [];
  for (const f of hard.length ? hard : heavy) {
    if (f.code === 'BUTUH_GAME' && codes.size === 1) continue;        // the sentence says it already
    const [, what, todo] = PLAIN.find(([re, , , l]) => re.test(f.code) && (!l || l === f.level));
    if (!list.some(q => q.what === what)) list.push({ what, todo });
  }
  return { level, title: TITLE[level], text, list: list.slice(0, 4), more: Math.max(0, list.length - 4) };
}
const RANK = { crash: 0, risk: 1, info: 2 };
export function verdictOf(findings) { return findings.some(f => f.level === 'crash') ? 'crash' : findings.some(f => f.level === 'risk') ? 'risk' : 'ok'; }
export function sortFindings(list) { return [...list].sort((a, b) => RANK[a.level] - RANK[b.level]); }

/** the zip's own table: total unpacked size and unsafe names, before anything is unpacked */
function zipTable(b) {
  const le16 = o => b[o] | (b[o + 1] << 8), le32 = o => (b[o] | (b[o + 1] << 8) | (b[o + 2] << 16) | (b[o + 3] << 24)) >>> 0;
  let e = b.length - 22;
  while (e >= 0 && le32(e) !== 0x06054B50) e--;
  if (e < 0) return null;
  let p = le32(e + 16), total = 0; const names = [], crc = new Map();
  for (let i = 0; i < le16(e + 10) && p + 46 <= b.length && le32(p) === 0x02014B50; i++) {
    const n = le16(p + 28);
    const name = strFromU8(b.subarray(p + 46, p + 46 + n));
    names.push(name); crc.set(name, le32(p + 16)); total += le32(p + 24);
    p += 46 + n + le16(p + 30) + le16(p + 32);
  }
  return { total, names, crc };
}

export async function verifyPackage(bytes, game, { onProgress = quiet, onFinding = quiet, onStart = quiet } = {}) {
  if (game && game.original === false) throw new Error(`Game yang dibuka "${game.known || 'bukan dump asli'}". Pemeriksaan butuh dump asli Jepang (RVZ/ISO yang belum dipatch).`);
  const findings = [], byKey = new Map(), checked = { files: 0, members: 0, byType: {}, textures: 0 }, unknown = new Set();
  const put = (level, code, text, where = '', group = where) => {
    const k = [level, code, text, group].join('\n'), f = byKey.get(k);
    if (f) { if (f.where !== where) f.also++; onFinding(f); return; }
    const n = { level, code, where, text, also: 0 };
    byKey.set(k, n); findings.push(n); onFinding(n);
  };
  const res = { sha256: await sha256Hex(bytes), id: '', name: '', version: '', author: '', verdict: 'crash', findings, checked, unknown: [], complete: true, needGame: false };
  const finish = () => { res.findings = sortFindings(findings); res.verdict = verdictOf(findings); res.unknown = [...unknown].sort(); return res; };
  onStart(res);

  // ---- the zip and mod.json
  onProgress('Membuka paket');
  const table = zipTable(bytes);
  if (!table) { put('crash', 'PAKET', 'Ini bukan paket .sb3umod (zip rusak atau terpotong).'); return finish(); }
  if (table.total > LIMITS.zip) { put('crash', 'PAKET', `Isi paket ${mb(table.total)} setelah dibuka, paling banyak ${mb(LIMITS.zip)}.`); return finish(); }
  for (const n of table.names) if (/^[/\\]|^[a-z]:|\\|(^|\/)\.\.(\/|$)/i.test(n)) put('crash', 'PAKET_JALUR', `Nama file di dalam paket tidak aman: ${n}`);
  let zf, man;
  try { zf = unzipSync(bytes); } catch { put('crash', 'PAKET', 'Paket tidak bisa dibuka (zip rusak).'); return finish(); }
  for (const [n, c] of table.crc) if (zf[n] && crc32(zf[n], 0, zf[n].length) !== c) { put('crash', 'PAKET', `Isi ${n} rusak (CRC tidak cocok).`); return finish(); }
  try { man = JSON.parse(strFromU8(zf['mod.json'] || new Uint8Array(0))); } catch { put('crash', 'PAKET', 'mod.json tidak ada atau rusak.'); return finish(); }
  if (!man || typeof man !== 'object') { put('crash', 'PAKET', 'mod.json kosong.'); return finish(); }
  for (const k of ['id', 'name', 'version', 'author']) res[k] = String(man[k] === undefined ? '' : man[k]).slice(0, 200);
  onStart(res);
  let errs;
  // a format this studio doesn't know: said as it is, and nothing else is judged by rules that may be old
  if (Number.isInteger(man.format_version) && man.format_version > FORMAT_VERSION) {
    put('crash', 'FORMAT_BARU', `Paket ini memakai format ${man.format_version}. Pemeriksa ini mengenal format 1 sampai ${FORMAT_VERSION}.`);
    return finish();
  }
  try { errs = checkManifest(man, new Set(Object.keys(zf))); } catch (e) { errs = [why(e)]; }
  errs = errs.filter(e => !/: (member .* tercantum dua kali|nama member kosong atau terlalu panjang)$/.test(e));      // said below, member by member
  const blank = errs.filter(e => /^(name|version|author) kosong$/.test(e));           // the data can still be checked
  for (const e of errs.slice(0, 20)) put(blank.includes(e) ? 'risk' : 'crash', 'MANIFEST', `mod.json: ${e}.`);
  if (errs.length > blank.length) return finish();
  // the game's own room for a file's name; 64 letters end on a byte that is 0 anyway
  const long = longNames(man).filter(n => n.letters > NAME_LETTERS + 1), most = long[0];
  if (most) put(most.letters >= NAME_BREAKS ? 'crash' : 'risk', 'JALUR_PANJANG', `Nama ${long.length} file terlalu panjang untuk game: sampai ${most.letters} huruf, paling banyak ${NAME_LETTERS}. ID mod dan ID karakter bersama-sama paling banyak ${IDS_LETTERS} huruf.`, short(most.path));
  if ((man.requires || []).length) put('info', 'BUTUH_MOD', `Butuh mod lain (${man.requires.join(', ')}). Yang diperiksa hanya mod ini sendiri.`);

  // ---- every op against the original disc (without a game: what the package itself shows)
  const form = o => {                              // a diff's own form: decoded onto an empty original of the right size
    if (!(Number.isInteger(o.src_size) && o.src_size >= 0 && o.src_size <= LIMITS.member)) return 'ukuran asalnya salah';
    try { vcdiffDecode(new Uint8Array(o.src_size), zf[o.payload], o.dst_size); } catch (e) { if (!/window checksum/.test(why(e))) return why(e); }
    return '';
  };
  const cache = new Map();                         // content -> [findings, info]: copies of a member are checked once
  const arcs = new Map(), changed = new Map(), soundsIn = new Map();
  let failed = false;
  const pieces = new Map();                        // the disc files that `copy` names
  const op = async (o, src, where) => {
    if (!(Number.isInteger(o.dst_size) && o.dst_size >= 0) && o.op !== 'remove') { put('crash', 'MANIFEST', 'Ukuran hasil di mod.json salah.', where); return null; }
    if (!game && o.op !== 'add') {
      res.needGame = true;
      if (o.op === 'remove') return { data: null };
    } else if (o.op !== 'add') {
      if (!src) { put('crash', 'TIDAK_ADA', 'Yang diubah mod ini tidak ada di disc asli.', where); return null; }
      if (src.length !== o.src_size || await sha1Hex(src) !== o.src_sha1) {
        if (game.original) put('crash', 'BEDA_ASLI', 'Mod dibuat dari file yang bukan disc asli Jepang; aplikasi akan menolaknya.', where);
        else put('risk', 'BEDA_ASLI', 'File di game yang kamu buka berbeda dari yang dipakai pembuat mod. Buka disc asli (RVZ/ISO) untuk memastikan; bagian ini belum diperiksa.', where);
        return null;
      }
    }
    if (o.op === 'remove') return { data: null };
    if (o.copy) {                                  // a piece of the player's disc under another name
      if (!game) { res.needGame = true; return { data: null }; }
      const c = o.copy, d = await discPiece(game, c, pieces);
      if (d && d.length === o.dst_size && await sha1Hex(d) === o.dst_sha1) return { data: d, disc: true };
      if (game.original) put('crash', 'SALINAN_BEDA', `Mod ini memakai bagian game ${short(c.path)} › ${c.member}, tapi di disc asli tidak ada atau berbeda; aplikasi akan menolaknya.`, where);
      else put('risk', 'BEDA_ASLI', 'File di game yang kamu buka berbeda dari yang dipakai pembuat mod. Buka disc asli (RVZ/ISO) untuk memastikan; bagian ini belum diperiksa.', where);
      return null;
    }
    if (o.dst_size > LIMITS.member) { put('crash', 'UKURAN', `Hasilnya ${mb(o.dst_size)}, terlalu besar untuk memori Wii.`, where); return null; }
    if (!game && o.op === 'patch') { const e = form(o); if (e) put('crash', 'PATCH_RUSAK', `Data selisihnya rusak: ${e}`, where); return e ? null : { data: null }; }
    let data;
    try { data = o.op === 'patch' ? vcdiffDecode(src, zf[o.payload], o.dst_size) : zf[o.payload]; } catch (e) { put('crash', 'PATCH_RUSAK', `Data selisihnya rusak: ${why(e)}`, where); return null; }
    if (data.length !== o.dst_size || await sha1Hex(data) !== o.dst_sha1) { put('crash', 'HASIL_BEDA', 'Hasilnya tidak cocok dengan yang tertulis di mod.json (paket rusak).', where); return null; }
    return { data };
  };
  const look = async (type, name, data, src, where) => {
    const key = `${typeName(type)}:${name}:${await sha1Hex(data)}:${src ? await sha1Hex(src) : ''}`;
    let c = cache.get(key);
    if (!c) {
      const list = [];
      const r = checkMember(type, data, src, (level, code, text) => list.push([level, code, text]));
      c = { list, info: r };
      cache.set(key, c);
      if (!r.read) unknown.add(typeName(type));
    }
    for (const [l, k, t] of c.list) put(l, k, t, where, name);
    checked.members++; checked.byType[typeName(type)] = (checked.byType[typeName(type)] || 0) + 1;
    return c.info;
  };
  for (const f of man.files) {
    // an extra character's copy of its general's file (`from`): measured against the file it is made from
    const where = short(f.path), od = game ? await game.read(f.from || f.path) : null;
    checked.files++;
    onProgress(where);
    if (game && Number.isInteger(f.orig_size) && f.orig_size >= 0 && (!od || od.length !== f.orig_size)) {
      if (!od) put('crash', 'TIDAK_ADA', 'File ini tidak ada di disc asli.', where);
      else if (game.original) put('crash', 'BEDA_ASLI', 'Ukuran file ini di disc asli berbeda; aplikasi akan menolak mod ini.', where);
      else put('risk', 'BEDA_ASLI', 'File di game yang kamu buka berbeda dari disc asli. Buka disc asli (RVZ/ISO) untuk memastikan; file ini belum diperiksa.', where);
      failed = true; continue;
    }
    if (f.kind === 'arc') {
      if (!od && game) { put('crash', 'TIDAK_ADA', 'File ini tidak ada di disc asli.', where); failed = true; continue; }
      let oa = new Arc();
      if (od) try { oa = Arc.parse(od); } catch (e) { put('crash', 'ARC_RUSAK', `File aslinya bukan ARC yang bisa dibaca: ${why(e)}`, where); failed = true; continue; }
      arcs.set(f.path, oa);
      const info = new Map(), once = new Set();
      changed.set(f.path, info);
      for (const o of f.members || []) {
        const type = parseInt(o.type, 16), w = `${where} › ${o.member} (${typeName(type)})`;
        onProgress(w);
        if (typeof o.member !== 'string' || !/^[0-9a-f]{8}$/i.test(o.type || '')) { put('crash', 'MANIFEST', 'Nama atau jenis member di mod.json salah.', w); failed = true; continue; }
        if (o.member.length >= 64) { put('crash', 'NAMA_PANJANG', `Nama ${o.member.length} huruf, paling banyak 63.`, w); failed = true; continue; }
        const k = o.member + ':' + hex8(type);
        if (once.has(k)) put('crash', 'GANDA', 'Mod mengubah member ini dua kali di file yang sama.', w);
        once.add(k);
        const om = oa.get(o.member, type), r = await op(o, om && om.data, w);
        if (!r) { failed = true; continue; }
        if (!r.data) continue;
        if (!GAME_TYPES.has(type) && !om) put('risk', 'JENIS_ASING', 'Jenis ini tidak dipakai di game mana pun di disc asli; game mungkin tidak bisa memuatnya.', w);
        // a piece of the disc is the game's own work: measured against itself
        info.set(k, await look(type, o.member, r.data, r.disc ? r.data : om && om.data, w));
      }
    } else {
      const r = await op(f, f.op === 'add' ? null : od, where);
      if (!r) { failed = true; continue; }
      if (!r.data && !(game || f.op === 'remove')) continue;
      if (!r.data) { put('risk', 'DIHAPUS', 'File asli dihapus. Game crash bila masih memintanya.', where); continue; }
      if (/\.arc$/i.test(f.path)) {
        // a whole ARC: every member that differs from the original one's
        let na, oa = null;
        try { na = Arc.parse(r.data); if (od) oa = Arc.parse(od); } catch (e) { put('crash', 'ARC_RUSAK', `File ARC rusak: ${why(e)}`, where); continue; }
        const info = new Map();
        arcs.set(f.path, oa); changed.set(f.path, info);
        for (const m of na.members) {
          const w = `${where} › ${label(m)}`, om = oa && oa.get(m.name, m.type);
          let data;
          onProgress(w);
          try { data = m.data; } catch (e) { put('crash', 'ARC_RUSAK', `Isi member tidak bisa dibuka: ${why(e)}`, w); continue; }
          if (om && equalBytes(om.data, data)) continue;
          info.set(m.key, await look(m.type, m.name, data, om && om.data, w));
        }
      } else {
        const ext = (/\.([^./]+)$/.exec(f.path) || [, ''])[1].toLowerCase();
        if (ext === 'dspw' || isDspw(r.data)) {
          soundsIn.set(f.path, { info: checkSound(r.data, od, (l, c, t) => put(l, c, t, where)), orig: od && dspwInfo(od) });
          checked.members++; checked.byType.suara = (checked.byType.suara || 0) + 1;
          continue;
        }
        // a character's file with its partner and its mixed skills, every line as the character creator writes it; any other moveset has no reader here
        if (/\/moveset\.toml$/.test(f.path) && f.path.startsWith(ROSTER_DIR) && (onlyPartner(r.data) || parseMoveset(textOf(r.data), baseOf(man, f.path)))) { checked.members++; checked.byType.toml = (checked.byType.toml || 0) + 1; continue; }
        if (ext === 'tex') await look(TYPES.TEX, where, r.data, od, where);
        else await look(0, where, r.data, od, where);
        unknown.delete('00000000');
        if (ext !== 'tex') unknown.add('.' + ext);
      }
    }
  }

  // ---- sounds against the lists that name them: size, length, rate and loop points must be those of the file
  const said = v => `${num(v[1])} sampel, ${num(v[0])} byte${v[4] ? `, ulang ${num(v[3])}-${num(v[4])}` : ''}`;
  const differs = (row, info) => row.values.some((v, i) => v !== strqValues(info)[i]);
  /** the changed rows of a merged ARC against the files they name */
  async function checkTables(arc, oa, path, where) {
    for (const m of arc.members) {
      const om = oa && oa.get(m.name, m.type);
      if (m.type !== STRQ_TYPE || (om && equalBytes(om.data, m.data))) continue;
      let rows, before = new Map();
      try { rows = readStrq(m.data); if (om) before = new Map(readStrq(om.data).map(r => [r.name.toLowerCase(), r.values.join()])); } catch { continue; }       // has its own finding
      for (const r of rows) {
        const p = streamPath(r.name);
        if (before.get(r.name.toLowerCase()) === r.values.join() || soundsIn.has(p)) continue;                  // a replaced file is looked at below
        const d = await game.read(p), info = d && dspwInfo(d);
        if (!info) put('risk', 'SUARA_TABEL', `Daftar suara menyebut ${r.name}, yang tidak ada di game.`, `${where} › ${m.name}`);
        else if (differs(r, info)) put('risk', 'SUARA_TABEL', `Daftar suara menulis ${said(r.values)} untuk ${r.name}, filenya ${said(strqValues(info))}.`, `${where} › ${m.name}`);
      }
    }
  }
  /** a replaced file against the lists: the two song lists, and for the rest the original file (all lists agree with it) */
  async function checkSoundLists(files) {
    for (const [path, { info, orig }] of soundsIn) {
      if (!info) continue;
      const where = short(path), name = streamName(path).toLowerCase();
      if (!/\/stream\/bgm\//.test(path)) {
        if (orig && strqValues(orig).join() !== strqValues(info).join()) put('risk', 'SUARA_TABEL', `Panjangnya berbeda dari aslinya (${said(strqValues(info))}; aslinya ${said(strqValues(orig))}). Daftar suara di file game lain masih memakai panjang asli.`, where);
        continue;
      }
      for (const p of MUSIC_TABLES) {
        const d = files.get(p) || await game.read(p);
        if (!d) continue;
        for (const m of Arc.parse(d).members) {
          if (m.type !== STRQ_TYPE) continue;
          let rows = [];
          try { rows = readStrq(m.data); } catch { /* has its own finding */ }
          for (const r of rows) if (r.name.toLowerCase() === name && differs(r, info)) put('risk', 'SUARA_TABEL', `Lagunya ${said(strqValues(info))}, tapi daftar lagu di ${short(p)} menulis ${said(r.values)}.`, where);
        }
      }
    }
  }

  // ---- the merged files, as the app builds them
  if (res.needGame) put('risk', 'BUTUH_GAME', 'Isi yang diubah belum dibandingkan dengan game asli; baru susunan paketnya yang diperiksa.');
  if (game && !failed && man.files.length) {
    onProgress('Menggabungkan dengan file asli');
    let out = null;
    try {
      const lower = await skinBase(game, man);          // a skin goes onto the character it changes
      out = await applyPackages(game, [...lower, { manifest: { ...man, requires: lower.map(p => p.manifest.id), conflicts: [], bases: {} }, files: zf }]);
      if (out.refused.length) { put('crash', 'DITOLAK', `Mod ditolak saat dipasang: ${out.refused[0][1]}.`); out = null; }
    } catch (e) { put('crash', 'DITOLAK', `Mod tidak bisa dipasang: ${why(e)}.`); }
    if (out) await checkSoundLists(out.files);
    const largest = new Map();
    let shared = null;
    for (const [path, data] of out ? out.files : []) {
      if (!/\.arc$/i.test(path) || !changed.has(path)) continue;
      const where = short(path);
      onProgress(where);
      let arc;
      try { arc = Arc.parse(data); for (const m of arc.members) if (m.data.length !== m.size) throw new Error(m.name); } catch (e) { put('crash', 'ARC_RUSAK', `File hasil gabungan rusak: ${why(e)}`, where); continue; }
      const dir = path.slice(0, path.lastIndexOf('/')), oa = arcs.get(path);
      const grown = oa && arc.members.reduce((s, m) => s + m.size, 0) > oa.members.reduce((s, m) => s + m.size, 0);
      if (grown && !largest.has(dir)) {
        const list = (await game.list(dir)).filter(e => !e.dir && /\.arc$/i.test(e.name)).map(e => dir + '/' + e.name);
        const heads = await game.heads(list, (i, n) => onProgress(`Ukuran file di ${short(dir)}: ${i}/${n}`));
        largest.set(dir, Math.max(0, ...Object.values(heads).map(rows => rows.reduce((s, q) => s + q[2], 0))));
      }
      if (!shared && arc.members.some(m => m.type === TYPES.ECO)) { const p = 'nativeWii/rom/battle.arc', h = await game.heads([p]); if (h[p]) shared = new Set(h[p].map(r => r[0])); }
      await checkTables(arc, oa, path, where);
      checkArc(arc, oa, changed.get(path), largest.get(dir) || 0, (l, c, t, m) => put(l, c, t, m ? `${where} › ${m}` : where, m || where), shared, path.startsWith(ROSTER_DIR) ? modelPictures(out.files, path) : null);
    }
  }

  // ---- the texture pack and the rest
  let mem = 0;
  const names = Object.keys(zf);
  for (const n of names) {
    if (n.endsWith('/') || n === 'mod.json' || n.startsWith('payload/')) continue;
    if (n.startsWith('textures/')) { onProgress(n); mem += checkPicture(n, zf[n], (l, c, t) => put(l, c, t, n)); checked.textures++; } else if (n === 'preview.jpg') {
      if (!(zf[n][0] === 0xFF && zf[n][1] === 0xD8)) put('info', 'PREVIEW', 'preview.jpg bukan gambar JPEG.', n);
    } else put('info', 'FILE_LAIN', 'File ini tidak dipakai aplikasi.', n);
  }
  if (mem > LIMITS.packBytes) put('risk', 'GAMBAR_MEMORI', `Semua gambar tekstur butuh ${mb(mem)} memori bila terpakai bersamaan; HP bisa kehabisan memori.`);
  onProgress('Selesai');
  return finish();
}

// ------------------------------------------------------------------------------------------------ the report
/** the result as text, for the review notes of the mod portal */
export function reportText(res, when = new Date()) {
  const v = answerOf(res), L = [], word = { crash: 'CRASH', risk: 'RISIKO', info: 'INFO' };
  L.push(`${v.title}: ${v.text}`);
  for (const q of v.list) L.push(`- ${q.what} ${q.todo}`);
  if (v.more) L.push(`- dan ${v.more} hal lain di bawah.`);
  L.push('');
  L.push(`Mod: ${res.name || '-'} (${res.id || '-'}) ${res.version || ''}`.trim());
  L.push(`SHA-256 paket: ${res.sha256}`);
  const c = res.checked;
  L.push(`Diperiksa: ${c.files} file, ${c.members} member${Object.keys(c.byType).length ? ' (' + Object.entries(c.byType).map(([k, n]) => `${k} ${n}`).join(', ') + ')' : ''}${c.textures ? `, ${c.textures} gambar tekstur` : ''}.`);
  if (res.unknown.length) L.push(`Tidak bisa dibaca isinya: ${res.unknown.join(', ')}.`);
  if (!res.complete) L.push('Pemeriksaan BERHENTI sebelum selesai.');
  if (res.findings.length) L.push('', 'Rincian teknis:');
  for (const f of res.findings) L.push(`[${word[f.level]}] ${f.where ? f.where + ': ' : ''}${f.text}${f.also ? ` (juga di ${f.also} salinan lain)` : ''} {${f.code}}`);
  L.push('');
  L.push(`Verifier Mod Studio, ${when.toISOString().slice(0, 16).replace('T', ' ')} UTC`);
  return L.join('\n');
}
