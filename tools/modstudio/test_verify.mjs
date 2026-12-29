// The mod data verifier against broken mods: every mutation of a real member must be found, an untouched rewrite must
// not be. Needs the extracted original disc (nothing of it is written anywhere):
//   node tools/modstudio/test_verify.mjs GAME_FILES_DIR [MOD.sb3umod ...]      the mods named must give no crash finding
import { readFileSync, writeFileSync, mkdtempSync, rmSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { zipSync, unzipSync, strToU8, strFromU8 } from '../../docs/modstudio/vendor/fflate-0.8.2/fflate.esm.js';
import { Arc, Member, TYPES } from '../../docs/modstudio/js/arc.js';
import { be16, be32, put16, put32, putf32, sha1Hex, hex8 } from '../../docs/modstudio/js/bin.js';
import { buildPackage, FORMAT_VERSION } from '../../docs/modstudio/js/sb3umod.js';
import { readModel, writeModel } from '../../docs/modstudio/js/mdl0doc.js';
import { readDraws, writeDraws, addMesh, removeObject } from '../../docs/modstudio/js/mdl0build.js';
import { readLmt, writeLmt } from '../../docs/modstudio/js/lmtdoc.js';
import { encodePng } from '../../docs/modstudio/js/gltf.js';
import { LSP_TYPE } from '../../docs/modstudio/js/lsp.js';
import { MSG_T } from '../../docs/modstudio/js/captions.js';
import { MCL_TYPE } from '../../docs/modstudio/js/mcl.js';
import { isXfs } from '../../docs/modstudio/js/xfs.js';
import { isLds } from '../../docs/modstudio/js/lds.js';
import { runVerify } from '../../docs/modstudio/js/verify-run.js';
import { verifyPackage, reportText, answerOf, guard, heavyModels } from '../../docs/modstudio/js/verify.js';
import { folderGame } from './verify_mod.mjs';
import { hangPackage } from './verify_hang.mjs';

const [root, ...mods] = process.argv.slice(2);
if (!root) { console.error('node tools/modstudio/test_verify.mjs GAME_FILES_DIR [MOD.sb3umod ...]'); process.exit(2); }
const game = folderGame(root, true);
const PL = 'nativeWii/rom/player/pl008/';
const MODEL = PL + 'pl008_model_2p.arc', DEF = PL + 'pl008_def.arc', BATTLE = 'nativeWii/rom/battle.arc', EVI = 'nativeWii/rom/demo/evm/evm001_00.arc';
let bad = 0, n = 0;
const ok = (name, good, more = '') => { n++; if (!good) bad++; console.log(`${good ? 'ok  ' : 'FAIL'} ${name}${more ? '  ' + more : ''}`); };
const arcOf = async p => Arc.parse(await game.read(p));
const meta = { id: 'uji', name: 'Uji', version: '1.0', author: 'uji', bases: { any: true, tested: ['jp'] } };
/** a package of one changed ARC (edit gets the ARC; returns nothing) */
async function pack(p, edit, extra = {}) {
  const arc = await arcOf(p);
  await edit(arc);
  return (await buildPackage({ meta, edits: new Map([[p, arc]]), game, copies: false, extra })).bytes;
}
const list = r => r.findings.map(f => f.level + ':' + f.code).join(' ') || '-';
/** the package must give a finding of this level and code */
async function finds(name, bytes, level, code) {
  const r = await verifyPackage(bytes, game);
  ok(name, r.findings.some(f => f.level === level && f.code === code) && (level === 'info' || r.verdict === level || r.verdict === 'crash'), `${r.verdict}: ${list(r)}`.slice(0, 150));
  return r;
}
const member = (a, type, k = 0) => a.members.filter(m => m.type === type)[k];
const copy = m => new Uint8Array(m.data);
/** where the parts of a model's MDL0 are, for hitting one field: section dictionaries by name */
function mdl0(d) {
  let m = be32(d, 0x154);
  while (be32(d, m) !== 0x4D444C30) m += 4;
  const names = ['Defs', 'Bones', 'Vertices', 'Normals', 'Colors', 'UVs', 'FurVec', 'FurPos', 'Materials', 'Shaders', 'Objects'], S = {};
  names.forEach((nm, i) => { const o = be32(d, m + 16 + 4 * i); S[nm] = []; if (o) for (let k = 1, c = be32(d, m + o + 4); k <= c; k++) S[nm].push(m + o + (be32(d, m + o + 8 + 16 * k + 12) | 0)); });
  return S;
}
const rmdMut = (name, fn, level, code) => pack(MODEL, a => { const m = member(a, TYPES.RMD), d = copy(m); m.setData(fn(d, mdl0(d)) || d); }).then(b => finds('RMD ' + name, b, level, code));
const lmtMut = (name, fn, level, code) => pack(DEF, a => { const m = member(a, TYPES.LMT), r = fn(copy(m), m); m.setData(r); }).then(b => finds('LMT ' + name, b, level, code));

// ---- nothing broken: a rewritten model, motion list and one changed texel give no crash finding
{
  const r = await verifyPackage(await pack(MODEL, a => { const m = member(a, TYPES.TEX), d = copy(m); d[0x200] ^= 1; m.setData(d); }), game);
  ok('a changed texture alone: ok', r.verdict === 'ok' && r.checked.members === 1, list(r));
  const g = guard(new Uint8Array([1, 2, 3]));
  let hit = 0;
  for (const f of [() => g[3], () => g[-1], () => g[NaN], () => g.subarray(1, 4), () => g.slice(5)]) try { f(); } catch { hit++; }
  ok('reads outside the data throw', hit === 5 && g[2] === 3 && g.length === 3 && g.subarray(1).length === 2 && be16(g, 1) === 0x203);
}
// ---- models
await rmdMut('draw count below the real draws', d => put32(d, 0x28, be32(d, 0x28) - 1), 'crash', 'RMD_JUMLAH_GAMBAR');
await rmdMut('material count too low', d => put32(d, 8, be32(d, 8) - 1), 'crash', 'RMD_JUMLAH_MATERIAL');
await rmdMut('node count wrong', d => put32(d, 0x1C, be32(d, 0x1C) + 1), 'crash', 'RMD_JUMLAH_NODE');
await rmdMut('vertex numbers past the array', (d, S) => { const o = S.Vertices[0]; put16(d, o + 0x1E, be16(d, o + 0x1E) >> 1); }, 'crash', 'RMD_INDEKS');
await rmdMut('UV numbers past the array', (d, S) => { const o = S.UVs[0]; put16(d, o + 0x1E, be16(d, o + 0x1E) >> 1); }, 'crash', 'RMD_INDEKS');
await rmdMut('broken GPU command', (d, S) => { const o = S.Objects[0]; d[o + 0x24 + be32(d, o + 0x2C)] = 0x77; }, 'crash', 'RMD_RUSAK');
await rmdMut('truncated', d => d.slice(0, d.length - 0x4000), 'crash', 'RMD_LUAR');
await rmdMut('cut to half', d => d.slice(0, d.length >> 1), 'crash', 'RMD_LUAR');
await rmdMut('NaN in a node', (d, S) => putf32(d, S.Bones[2] + 0x38, NaN), 'crash', 'RMD_NAN');
await rmdMut('node parents in a circle', (d, S) => { const o = S.Bones[1]; put32(d, o + 0x5C, (S.Bones[2] - o) >>> 0); put32(d, S.Bones[2] + 0x5C, (o - S.Bones[2]) >>> 0); }, 'crash', 'RMD_NODE_PUTAR');
await rmdMut('joint parents in a circle', d => { const t = be32(d, 0x130); d[t + 0x1C + 1] = 2; d[t + 0x38 + 1] = 1; }, 'crash', 'RMD_TULANG_PUTAR');
await rmdMut('a joint taken away', d => { d[0x30 + 5] = 0xFF; }, 'risk', 'RMD_TULANG_HILANG');
await rmdMut('a draw of a material that is not there', (d) => { const doc = readModel(d), w = readDraws(doc); w[0].mat = 200; writeDraws(doc, w); return writeModel(doc); }, 'crash', 'RMD_GAMBAR');
await rmdMut('more texture layers than the GPU has', (d, S) => put32(d, S.Materials[0] + 0x2C, 40), 'crash', 'RMD_RUSAK');
await rmdMut('a huge texture count', d => put32(d, 0x0C, 0x7FFFFFFF), 'crash', 'RMD_LUAR');
// Model 3D's own code: with a part added or removed the header's draw counts follow; a mod made before that (the header
// still says the original's counts) must be found
const tri = { pos: new Float32Array([0, 100, 0, 10, 100, 0, 0, 110, 0]), nrm: new Float32Array([0, 0, 1, 0, 0, 1, 0, 0, 1]), uv: new Float32Array([0, 0, 1, 0, 0, 1]), index: new Uint32Array([0, 1, 2]), bone: 1 };
const added = d => { const doc = readModel(d); addMesh(doc, tri, { material: 0, name: 'baru' }); return writeModel(doc); };
await rmdMut('a part added by an older Model 3D', d => { const b = added(d); put32(b, 0x28, be32(d, 0x28)); put32(b, 0x2C, be32(d, 0x2C)); return b; }, 'crash', 'RMD_JUMLAH_GAMBAR');
for (const [name, fn, more] of [['added', added, 1], ['removed', d => { const doc = readModel(d); removeObject(doc, 0); return writeModel(doc); }, -1]]) {
  let was = 0, now = 0;
  const r = await verifyPackage(await pack(MODEL, a => { const m = member(a, TYPES.RMD), d = copy(m), b = fn(d); was = be32(d, 0x28) + be32(d, 0x2C); now = be32(b, 0x28) + be32(b, 0x2C); m.setData(b); }), game);
  ok(`RMD a part ${name} with Model 3D: the counts follow, no crash`, now === was + more && r.verdict !== 'crash' && !r.findings.some(f => f.code === 'RMD_JUMLAH_GAMBAR'), `${was} -> ${now} ${r.verdict}: ${list(r)}`.slice(0, 150));
}
await pack(MODEL, a => { const m = member(a, TYPES.RMD), doc = readModel(m.data); doc.texPaths[0] = 'model\\game\\pl008\\tidak_ada'; m.setData(writeModel(doc)); }).then(b => finds('RMD a texture nobody has', b, 'risk', 'TEKSTUR_HILANG'));
await pack(MODEL, a => { const m = member(a, TYPES.RMD); m.setData(copy(member(a, TYPES.TEX))); }).then(b => finds('RMD replaced by a texture', b, 'crash', 'JENIS'));
// ---- textures
await pack(MODEL, a => { const m = member(a, TYPES.TEX); m.setData(copy(m).slice(0, m.size >> 1)); }).then(b => finds('TEX cut to half', b, 'crash', 'TEX_RUSAK'));
await pack(MODEL, a => { const m = member(a, TYPES.TEX), d = copy(m); let t = 0x20; while (be32(d, t) !== 0x54455830) t += 4; put16(d, t + 0x1C, 1024); put16(d, t + 0x1E, 1024); m.setData(d); }).then(b => finds('TEX with less picture than its size says', b, 'crash', 'TEX_TERPOTONG'));
await pack(MODEL, a => { const m = member(a, TYPES.TEX), d = copy(m); let t = 0x20; while (be32(d, t) !== 0x54455830) t += 4; put16(d, t + 0x1C, 2048); m.setData(d); }).then(b => finds('TEX wider than the GPU can read', b, 'crash', 'TEX_UKURAN'));
await pack(MODEL, a => { const m = member(a, TYPES.TEX); a.members.splice(a.members.indexOf(m), 1); }).then(b => finds('TEX taken out of the ARC', b, 'risk', 'DIHAPUS'));
// ---- motions
await lmtMut('truncated', d => d.slice(0, d.length - 0x3000), 'crash', 'LMT_LUAR');
await lmtMut('NaN in a key', d => { const l = readLmt(d), i = l.slots.findIndex(Boolean); l.slots[i].tracks[0].ref[0] = NaN; return writeLmt(l); }, 'crash', 'LMT_NAN');
await lmtMut('keys end before the motion does', d => { const l = readLmt(d), i = l.slots.findIndex(m => m && m.tracks.some(t => t.type > 2)); l.slots[i].frames += 30; return writeLmt(l); }, 'crash', 'LMT_PENDEK');
await lmtMut('a motion emptied', d => { const l = readLmt(d), i = l.slots.findIndex(Boolean); l.slots[i] = null; return writeLmt(l); }, 'risk', 'LMT_KOSONG');
await lmtMut('a shorter list', d => { const l = readLmt(d); l.slots.length -= 3; return writeLmt(l); }, 'crash', 'LMT_SLOT');
await lmtMut('loop behind the end', d => { const l = readLmt(d), m = l.slots.find(Boolean); m.loop = m.frames + 5; return writeLmt(l); }, 'crash', 'LMT_FRAME');
await lmtMut('other file version', d => { put16(d, 4, 67); return d; }, 'crash', 'LMT_VERSI');
// ---- parameters, layouts, scenes, text (from files that hold them)
const find = (a, test) => a.members.find(m => test(m));
{
  const ev = await arcOf(EVI), bt = await arcOf(BATTLE);
  const one = async (name, p, a, test, fn, code) => { const m = find(a, test); if (!m) { ok(name, false, 'no such member in ' + p); return; } await pack(p, q => { const t = q.get(m.name, m.type); t.setData(fn(copy(t))); }).then(b => finds(name, b, 'crash', code)); };
  await one('XFS truncated', EVI, ev, m => isXfs(m.data), d => d.slice(0, d.length - 9), 'XFS_RUSAK');
  await one('LDS cut off', EVI, ev, m => isLds(m.data), d => d.slice(0, d.length >> 2), 'LDS_RUSAK');
  await one('MCL cut off', BATTLE, bt, m => m.type === MCL_TYPE, d => d.slice(0, d.length >> 1), 'MCL_RUSAK');
  await one('LSP cut off', BATTLE, bt, m => m.type === LSP_TYPE, d => d.slice(0, 0x60), 'LSP_RUSAK');
  await one('MSG without ends', BATTLE.replace('battle', 'battleQuest'), await arcOf(BATTLE.replace('battle', 'battleQuest')), m => m.type === MSG_T, d => { const c = be32(d, 12); for (let i = 0; i < c; i++) { const o = be32(d, 16 + 8 * i), l = be32(d, 20 + 8 * i); if (l) put16(d, 16 + 8 * c + 2 * (o + l - 1), 1); } return d; }, 'MSG_AKHIR');
  await pack(BATTLE, a => { const m = member(a, TYPES.E2D), d = copy(m); d[d.length - 1] ^= 1; m.setData(d); }).then(b => finds('E2D (no reader) is reported', b, 'risk', 'TAK_DIPERIKSA'));

  // ---- a hang
  const hang = await hangPackage(game);
  const t = Date.now(), r = await runVerify(hang, game, { timeout: 3000 });
  ok('a hang becomes a finding', r.verdict === 'crash' && !r.complete && r.findings.some(f => f.code === 'MACET' && f.where.includes('evm001_00.arc')) && !!r.sha256, `${((Date.now() - t) / 1000).toFixed(1)} s, ${list(r)}`);
}
// ---- the package itself
{
  const good = await pack(MODEL, a => { const m = member(a, TYPES.TEX), d = copy(m); d[0x200] ^= 1; m.setData(d); });
  const edit = fn => { const z = unzipSync(good), man = JSON.parse(strFromU8(z['mod.json'])); fn(z, man); z['mod.json'] = strToU8(JSON.stringify(man)); return zipSync(z); };
  await finds('package cut off', good.slice(0, good.length - 40), 'crash', 'PAKET');
  await finds('mod.json without an id', edit((z, m) => { delete m.id; }), 'crash', 'MANIFEST');
  await finds('payload damaged', edit((z, m) => { const k = m.files[0].members[0].payload; z[k] = z[k].slice(); z[k][z[k].length - 8] ^= 0x55; }), 'crash', 'PATCH_RUSAK');
  await finds('another result than promised', edit((z, m) => { m.files[0].members[0].dst_sha1 = '0'.repeat(40); }), 'crash', 'HASIL_BEDA');
  await finds('made from a patched disc', edit((z, m) => { m.files[0].members[0].src_sha1 = '0'.repeat(40); }), 'crash', 'BEDA_ASLI');
  await finds('a file the disc does not have', edit((z, m) => { m.files[0].path = PL + 'pl008_xx.arc'; }), 'crash', 'TIDAK_ADA');
  await finds('the same member twice', edit((z, m) => { m.files[0].members.push({ ...m.files[0].members[0] }); }), 'crash', 'GANDA');
  await finds('a result of 100 MB', edit((z, m) => { m.files[0].members[0].dst_size = 100 << 20; }), 'crash', 'UKURAN');
  // the package's format: every one we know is read, a later one is refused as what it is and not as damaged
  for (const v of [1, 2, 3, 4]) { const r = await verifyPackage(edit((z, m) => { m.format_version = v; }), game); ok(`format ${v} is read`, r.verdict === 'ok', list(r)); }
  { const r = await verifyPackage(edit((z, m) => { m.format_version = FORMAT_VERSION + 1; m.files[0].members[0] = { member: 'x', op: 'later' }; }), game), a = answerOf(r);
    ok('a later format is refused, with one clear sentence', r.verdict === 'crash' && r.findings.length === 1 && r.findings[0].code === 'FORMAT_BARU' && a.list.length === 1 && /format yang lebih baru/.test(a.list[0].what) && !/rusak/.test(a.text + a.list[0].what), list(r)); }
  // an extra character: its new file starts as a copy (`from`) of its general's, and is measured against that one
  const chara = from => edit((z, m) => { m.format_version = 2; m.characters = [{ id: 'uji', base: 8, names: { en: 'Uji' }, voice: 'base' }]; Object.assign(m.files[0], { from, path: 'nativeWii/roster/uji/uji/rom/player/pl008/pl008_model_2p.arc' }); });
  { const r = await verifyPackage(chara(MODEL), game); ok("an extra character's copied file is measured against its general's", r.verdict === 'ok', list(r)); }
  await finds("an extra character's copy of a file the disc does not have", chara(PL + 'pl008_xx.arc'), 'crash', 'TIDAK_ADA');
  await finds('unsafe file name', edit(z => { z['../x.txt'] = strToU8('x'); }), 'crash', 'PAKET_JALUR');
  const long = 'model\\' + 'a'.repeat(70), tex = copy(member(await arcOf(MODEL), TYPES.TEX));
  const half = await sha1Hex(tex.slice(0, tex.length >> 1)), sha = await sha1Hex(tex), added = name => edit((z, m) => { z['payload/0009.bin'] = tex; m.files[0].members.push({ member: name, type: hex8(TYPES.TEX), flags: 2, op: 'add', dst_size: tex.length, dst_sha1: sha, payload: 'payload/0009.bin' }); });
  await finds('a name of 76 letters', added(long), 'crash', 'NAMA_PANJANG');
  // whole files
  const broken = Arc.parse(await game.read(MODEL)).build(), whole = async d => zipSync({ 'mod.json': strToU8(JSON.stringify({ format: 'sb3umod', format_version: 1, game: 'S3HJ08', ...meta, files: [{ path: MODEL, kind: 'file', op: 'replace', src_size: (await game.read(MODEL)).length, src_sha1: await sha1Hex(await game.read(MODEL)), dst_size: d.length, dst_sha1: await sha1Hex(d), payload: 'payload/1.bin' }] })), 'payload/1.bin': d });
  await finds('a whole ARC cut off', await whole(broken.slice(0, broken.length - 5000)), 'crash', 'ARC_RUSAK');
  const twice = Arc.parse(broken); twice.members.push(new Member(twice.members[0].name, twice.members[0].type, 2, { data: twice.members[0].data }));
  await finds('a whole ARC with a member twice', await whole(twice.build()), 'crash', 'GANDA');
  // texture packs
  const png = encodePng(new Uint8Array(64 * 64 * 4).fill(200), 64, 64), nm = 'textures/tex1_64x64_0123456789abcdef_14.png';
  const tp = d => zipSync({ 'mod.json': strToU8(JSON.stringify({ format: 'sb3umod', format_version: 1, game: 'S3HJ08', ...meta, files: [] })), [nm]: d });
  const fine = await verifyPackage(tp(png), game);
  ok('a sound PNG: ok', fine.verdict === 'ok' && fine.checked.textures === 1, list(fine));
  await finds('PNG cut off', tp(png.slice(0, png.length - 20)), 'risk', 'GAMBAR_RUSAK');
  const crc = png.slice(); crc[60] ^= 1; await finds('PNG with a wrong CRC', tp(crc), 'risk', 'GAMBAR_RUSAK');
  // without the game: the structure alone, and one plain sentence
  const says = async (name, bytes, g, title, more = () => true) => { const r = await verifyPackage(bytes, g), a = answerOf(r); ok(name, a.title === title && a.list.length <= 4 && more(r, a), `${a.title}. ${a.text} ${a.list.map(q => q.what).join(' ')}`.slice(0, 170)); };
  await says('no game: a sound mod still has to be compared', good, null, 'Perlu dicek', (r, a) => r.needGame && r.verdict === 'risk' && !a.list.length);
  await says('no game: a texture pack needs none', tp(png), null, 'Aman', r => !r.needGame);
  const hurt = good.slice(); hurt[good.length >> 1] ^= 0xFF;
  await says('no game: a damaged download', hurt, null, 'Perlu dicek', r => r.verdict === 'crash');
  await says('no game: a damaged diff', edit((z, m) => { const k = m.files[0].members[0].payload; z[k] = z[k].slice(0, z[k].length >> 1); }), null, 'Perlu dicek', r => r.findings.some(f => f.code === 'PATCH_RUSAK'));
  await says('no game: a broken texture the mod adds', edit((z, m) => { const d = tex.slice(0, tex.length >> 1); z['payload/0009.bin'] = d; m.files[0].members.push({ member: 'model\\baru', type: hex8(TYPES.TEX), flags: 2, op: 'add', dst_size: d.length, dst_sha1: half, payload: 'payload/0009.bin' }); }), null, 'Akan crash');
  await says('with the game: a sound mod', good, game, 'Aman');
  const notPatched = Object.assign(Object.create(game), { original: false, known: 'ISO Full Patch Indo v1.4.1' });
  let refused = ''; try { await verifyPackage(good, notPatched); } catch (e) { refused = e.message; }
  ok('a patched disc is refused', /dump asli/.test(refused));
}
// ---- models with far more polygons than the original ones, from mod.json alone (the same rule as the mod library's)
{
  const m = (member, src_size, dst_size, type = '58a15856') => ({ member, type, op: 'patch', src_size, dst_size }), arc = (...members) => ({ files: [{ path: 'nativeWii/rom/a.arc', kind: 'arc', members }, { path: 'nativeWii/rom/b.bin', kind: 'file', op: 'add' }] });
  const got = (...x) => heavyModels(arc(...x)).map(q => `${q.model} ${q.times} ${q.ratio}`).join('; ');
  ok('heavy models: which and how much', got(m('model\\pl\\pl024', 100000, 650000), m('w', 20000, 400000), m('pl024', 100000, 500000)) === 'w 20 0.1; pl024 6.5 0.3');
  ok('heavy models: twice the size, a small one, a texture, a new one are fine', got(m('a', 400000, 1100000), m('b', 1000, 100000), m('c', 1000, 900000, '241f5deb'), { ...m('d', 0, 900000), op: 'add', src_size: undefined }) === '');
}
// ---- real mods, through the worker and the command
for (const f of mods) {
  const r = await runVerify(new Uint8Array(readFileSync(f)), game);
  ok(path.basename(f) + ': no crash finding', r.verdict !== 'crash' && r.complete, `${r.verdict}: ${list(r)}`.slice(0, 220));
  ok('  its report names the package', reportText(r).includes(r.sha256) && !/pasti aman/i.test(reportText(r)));
}
{
  const dir = mkdtempSync(path.join(os.tmpdir(), 'sb3uverify-')), cli = path.join(path.dirname(fileURLToPath(import.meta.url)), 'verify_mod.mjs');
  try {
    const run = b => { const f = path.join(dir, 'x.sb3umod'); writeFileSync(f, b); return spawnSync(process.execPath, [cli, root, f, '--json'], { encoding: 'utf8' }); };
    const a = run(await pack(MODEL, q => { const m = member(q, TYPES.TEX), d = copy(m); d[0x200] ^= 1; m.setData(d); })), b = run(await pack(MODEL, q => { const m = member(q, TYPES.RMD), d = copy(m); put32(d, 0x28, 0); m.setData(d); }));
    ok('command: exit 0 / 2 and JSON', a.status === 0 && b.status === 2 && JSON.parse(b.stdout).verdict === 'crash', `${a.status} ${b.status} ${a.stderr}${b.stderr}`.trim());
  } finally { rmSync(dir, { recursive: true, force: true }); }
}
console.log(`${n - bad}/${n} ok`);
process.exit(bad ? 1 : 0);
