// Extra characters in the Mod Studio (sb3umod spec draft 3) on synthetic ARCs, no game data:
//   node tools/modstudio/test_roster.mjs [--py path/to/sb3umod.py] [--keep DIR]
// 1. a character package (a copy of the base's costume-2 model with `from`, ui.arc, portrait.arc) built by the studio's
//    writer passes the JS port of modpkg.check_manifest and the TEX-size rule (spec rule 5);
// 2. applied in JS: the copy is the base's file plus the edit, the base's enemy copy is untouched, roster.toml is the
//    reference's text, the Riivolution zip leaves the character out;
// 3. the manifest rules refuse what the Python reference refuses (test_character_checks);
// 4. a package opened again gives the character back (names, art, copies at working paths);
// 5. with the draft-3 Python reference (default D:\basara_wt\roster\tools\sb3umod\sb3umod.py, or --py / SB3UMOD_PY):
//    `verify --orig` accepts the package and `apply --manifest` gives the same members and roster.toml as the JS apply.
import { mkdtempSync, writeFileSync, readFileSync, mkdirSync, existsSync, rmSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import os from 'node:os';
import path from 'node:path';
import { Arc, Member, TYPES } from '../../docs/modstudio/js/arc.js';
import { MapGame } from '../../docs/modstudio/js/game.js';
import { parseTex } from '../../docs/modstudio/js/tex.js';
import { sha1Hex } from '../../docs/modstudio/js/bin.js';
import { unzipSync, strFromU8 } from '../../docs/modstudio/vendor/fflate-0.8.2/fflate.esm.js';
import { buildPackage, readPackage, applyPackages, checkManifest, riivolutionZip, uiTag, rosterToml, FORMAT_VERSION, ROSTER_PATH, ROSTER_GROUPS, SELECT_ARC_PATH, ELEMENT7_ARC_PATH } from '../../docs/modstudio/js/sb3umod.js';
import { newCharacter, aliasCharacter, workDir, packageParts, checkCharacterArt, splitCharacters, characterSources,
  diamondMask, portraitTemplate, nameTemplate, faceTemplate, gridPreview, portraitPreview, BASES, selectArcs } from '../../docs/modstudio/js/roster.js';

const args = process.argv.slice(2), opt = k => { const i = args.indexOf(k); return i >= 0 ? args[i + 1] : null; };
let fails = 0, checks = 0;
const ok = (c, what) => { checks++; if (!c) { fails++; console.log('FAIL', what); } };
const eq = (a, b, what) => ok(JSON.stringify(a) === JSON.stringify(b), `${what}: ${JSON.stringify(a)} != ${JSON.stringify(b)}`);
const rnd = (n, seed) => { const o = new Uint8Array(n); let x = seed * 2654435761 >>> 0; for (let i = 0; i < n; i++) { x = (x * 1103515245 + 12345) >>> 0; o[i] = x >>> 24; } return o; };
const arc = ms => new Arc(7, ms.map(([n, t, d]) => new Member(n, t, 2, { data: d }))).build();

// ------------------------------------------------------------------------------------------------ a synthetic disc
const P = 'nativeWii/rom/player/pl016/';
const rmd = Uint8Array.from([0, 0x44, 0x4d, 0x52, ...rnd(3000, 1)]), tex = rnd(2000, 2), wep = rnd(1500, 3);
const disc = new Map([
  [P + 'pl016_model_2p.arc', arc([['model\\pl016\\pl016_2p_BM', TYPES.TEX, tex], ['model\\pl016\\pl016_2p', TYPES.RMD, rmd]])],
  [P + 'pl016_model.arc', arc([['model\\pl016\\pl016_BM', TYPES.TEX, rnd(2000, 4)], ['model\\pl016\\pl016', TYPES.RMD, rnd(3000, 5)]])],
  [P + 'pl016_wep00_2p.arc', arc([['model\\wp016\\wp016_00_2p', TYPES.RMD, wep]])],
  [P + 'pl016_ev_face_2p.arc', arc([['model\\pl016\\ev_face_2p', TYPES.RMD, rnd(800, 6)]])],
  [P + 'pl016_def.arc', arc([['motion\\pl016\\pl016', TYPES.LMT, rnd(900, 7)]])],
  // an enemy ARC with the same member as the costume-2 model: a character's copy must never touch it
  ['nativeWii/rom/enemy/m016.arc', arc([['model\\pl016\\pl016_2p', TYPES.RMD, rmd]])],
  ['nativeWii/rom/jpn/result/pl016.arc', arc([['id\\texture\\jpn\\name\\name_016_ID_HQ', TYPES.TEX, rnd(500, 8)]])],
]);
const game = new MapGame(async p => disc.get(p) || null, [...disc.keys()]);

// ------------------------------------------------------------------------------------------------ 0. tag, sources, aliases
eq(await uiTag('roster-test', 'fuma_sayap'), 'bfd1e7f852', 'ui tag = the Python reference\'s');
eq(BASES.length, 30, '30 bases');
eq(characterSources(game, 16, 1).map(s => s.rel), ['rom/player/pl016/pl016_model_2p.arc', 'rom/player/pl016/pl016_wep00_2p.arc',
  'rom/player/pl016/pl016_ev_face_2p.arc', 'rom/jpn/result/pl016.arc'], 'costume-2 sources');
eq(characterSources(game, 16, 0).map(s => s.rel)[0], 'rom/player/pl016/pl016_model.arc', 'costume-1 sources');
const ch = newCharacter('k1', 16);
Object.assign(ch, { id: 'azai', unlock: 'with_base', group: 'b4s', element: 'light', stats: { hp: 30000, attack: 260, defense: 200.5 } });
Object.assign(ch.names, { en: 'Azai Nagamasa', id: 'Azai Nagamasa', ja: '浅井長政' });
aliasCharacter(game, ch);
const W = workDir('k1') + 'rom/player/pl016/pl016_model_2p.arc';
ok(game.has(W) && !game.onDisc(W), 'a working copy reads as the base\'s file but is not on the disc');
ok((await game.read(W)) === disc.get(P + 'pl016_model_2p.arc'), 'the working copy reads the base\'s original');
eq(game.list(workDir('k1') + 'rom/player/pl016').map(e => e.name), ['pl016_ev_face_2p.arc', 'pl016_model_2p.arc', 'pl016_wep00_2p.arc'], 'list() sees the copies');
eq(Object.keys(await game.heads([W])), [W], 'heads() of a copy');

// ------------------------------------------------------------------------------------------------ art
const img = (w, h, f) => { const rgba = new Uint8Array(w * h * 4); for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) rgba.set(f(x, y), (y * w + x) * 4); return { rgba, w, h }; };
const face = img(72, 72, (x, y) => [x * 3, y * 3, 200, 255]);
face.rgba = diamondMask(face.rgba);
ok(face.rgba[3] === 0 && face.rgba[(36 * 72 + 36) * 4 + 3] === 255, 'diamond mask: corners clear, centre kept');
ch.art.face = face;
ch.art.cg = img(512, 512, (x, y) => [x / 2, y / 2, 128, (x + y) % 3 ? 255 : 128]);
ch.art.name = img(512, 64, x => [255, 255, 255, x > 96 && x < 416 ? 255 : 0]);

// ------------------------------------------------------------------------------------------------ 1. build
const edited = Arc.parse(disc.get(P + 'pl016_model_2p.arc'));
const rmd2 = Uint8Array.from([...rmd.subarray(0, 1000), ...new TextEncoder().encode('AZAI'.repeat(50)), ...rmd.subarray(1000)]);
edited.get('model\\pl016\\pl016_2p', TYPES.RMD).setData(rmd2);
edited.members.push(new Member('model\\pl016\\pl016_2p_AZ', TYPES.TEX, 2, { data: rnd(1200, 9) }));
const plainEdit = Arc.parse(disc.get(P + 'pl016_def.arc'));          // an ordinary edit next to the character
plainEdit.members[0].setData(rnd(950, 10));
const edits = new Map([[W, edited], [P + 'pl016_def.arc', plainEdit]]);
const meta = { id: 'azai-mod', name: 'Azai', version: '1.0', author: 'test', description: '', bases: { any: true, tested: ['jp'] } };
const parts = await packageParts({ modId: meta.id, characters: [ch], edits, game });
const pkg = await buildPackage({ meta, edits: parts.edits, game, sources: parts.sources, newFiles: parts.newFiles, characters: parts.characters, heads: null, log: () => {} });
const man = pkg.manifest, byPath = Object.fromEntries(man.files.map(f => [f.path, f]));
const CP = 'nativeWii/roster/azai-mod/azai/rom/player/pl016/pl016_model_2p.arc';
eq(man.format_version, 2, 'format_version 2');
eq(Object.keys(byPath).sort(), [P + 'pl016_def.arc', 'nativeWii/roster/azai-mod/azai/portrait.arc', CP, 'nativeWii/roster/azai-mod/azai/ui.arc'].sort(), 'package files (no enemy copy for the character)');
eq(byPath[CP].from, P + 'pl016_model_2p.arc', 'from');
eq(byPath[CP].orig_size, disc.get(P + 'pl016_model_2p.arc').length, 'orig_size = the from file\'s');
eq(byPath[CP].members.map(m => [m.member, m.op]), [['model\\pl016\\pl016_2p', 'patch'], ['model\\pl016\\pl016_2p_AZ', 'add']], 'copy ops');
eq(byPath['nativeWii/roster/azai-mod/azai/ui.arc'].op, 'add', 'ui.arc is an added file');
eq(man.characters, [{ id: 'azai', base: 16, costume: 1, names: { en: 'Azai Nagamasa', id: 'Azai Nagamasa', ja: '浅井長政' }, voice: 'base', unlock: 'with_base', group: 'b4s', element: 'light', stats: { hp: 30000, attack: 260, defense: 200.5 } }], 'characters');
const read = await readPackage(pkg.bytes);
eq(checkManifest(read.manifest, new Set(Object.keys(read.files))), [], 'the JS port of check_manifest accepts it');
eq(await checkCharacterArt(read.manifest, read.files), [], 'select art sizes (rule 5)');
const tag = await uiTag('azai-mod', 'azai'), ui = Arc.parse(read.files[byPath['nativeWii/roster/azai-mod/azai/ui.arc'].payload]);
eq(ui.members.map(m => m.name), [`roster\\${tag}\\face`], 'ui.arc member');
const t0 = parseTex(ui.members[0].data);
eq([t0.width, t0.height, t0.fmt, t0.name], [72, 72, 5, `${tag}_face`], 'face TEX: 72x72 RGB5A3, named like uitex.py');
// a copy nobody changed still keeps one op (the reference's no-op patch)
const unchanged = await buildPackage({ meta: { ...meta, id: 'unch' }, edits: new Map([['nativeWii/roster/unch/c/rom/player/pl016/pl016_wep00_2p.arc', Arc.parse(disc.get(P + 'pl016_wep00_2p.arc'))]]),
  game, sources: new Map([['nativeWii/roster/unch/c/rom/player/pl016/pl016_wep00_2p.arc', P + 'pl016_wep00_2p.arc']]),
  newFiles: await selectArcsFor('unch', 'c'), characters: [{ id: 'c', base: 16, costume: 1, names: { en: 'C' }, voice: 'base', unlock: 'always' }] });
eq(unchanged.manifest.files.find(f => f.from).members.map(m => m.op), ['patch'], 'an unchanged copy keeps one no-op patch');
async function selectArcsFor(mod, id) {
  const t = await uiTag(mod, id), a = selectArcs(t, { face });
  return new Map([[`nativeWii/roster/${mod}/${id}/ui.arc`, a['ui.arc']]]);
}

// ------------------------------------------------------------------------------------------------ 2. apply
const res = await applyPackages(game, [read]);
eq(res.refused, [], 'applies');
ok(res.create && !res.createDisc, 'create for the roster files only');
const merged = Arc.parse(res.files.get(CP));
ok(merged.get('model\\pl016\\pl016_2p', TYPES.RMD).data.every((v, i) => v === rmd2[i]), 'the copy carries the edit');
ok(merged.get('model\\pl016\\pl016_2p_BM', TYPES.TEX).raw.length > 0, 'the copy keeps the base\'s other members');
ok(!res.files.has('nativeWii/rom/enemy/m016.arc') && !res.files.has(P + 'pl016_model_2p.arc'), 'the base and its enemy copy untouched');
const toml = strFromU8(res.files.get(ROSTER_PATH));
const expectToml = ['# Extra playable characters of the active mods (written by the mod applier; docs/sb3umod-spec.md).', 'format = 1',
  'base_title = "Basara 3 Utage"', '', ...ROSTER_GROUPS.flatMap(([g, t]) => ['[[group]]', `id = "${g}"`, `title = "${t}"`, '']),
  '[[character]]', 'key = "azai-mod/azai"', 'mod_version = "1.0"', 'base = 16', 'costume = 1', 'name_en = "Azai Nagamasa"',
  'name_id = "Azai Nagamasa"', 'name_ja = "浅井長政"', 'unlock = "with_base"', 'group = "b4s"', 'element = "light"', 'stats = [30000, 260.0, 200.5]', `ui_tag = "${tag}"`, 'dir = "/nativeWii/roster/azai-mod/azai"',
  'files = ["portrait.arc", "rom/player/pl016/pl016_model_2p.arc", "ui.arc"]', '', ''].join('\n');
eq(toml, expectToml, 'roster.toml = modpkg.roster_toml');
eq(res.characters.map(c => c.mod + '/' + c.id), ['azai-mod/azai'], 'characters of the applied mods');
eq(await sha1Hex(res.files.get(SELECT_ARC_PATH)), 'a99ef745b15faa9d33ea27571ba6b1bb2063dede', 'select.arc = modpkg.SELECT_ARC');
eq(await sha1Hex(res.files.get(ELEMENT7_ARC_PATH)), '16fc49f466cc3867ddf86d6dae965779fe55072e', 'element7.arc = modpkg.ELEMENT7_ARC');
eq(Arc.parse(res.files.get(ELEMENT7_ARC_PATH)).members.map(m => [m.name, m.type, m.flags]), [['roster\\element7\\icon', TYPES.TEX, 2]], 'element7.arc: the icon member');
const riiv = unzipSync(riivolutionZip(res.files, res.createDisc));
eq(Object.keys(riiv).sort(), ['riivolution/zz_sb3umods.xml', 'sb3umods/rom/player/pl016/pl016_def.arc'], 'Riivolution zip leaves the character out');
ok(strFromU8(riiv['riivolution/zz_sb3umods.xml']).includes('create="false"'), 'Riivolution: create="false"');

// ------------------------------------------------------------------------------------------------ 3. the reference's refusals
const op = { member: 'm', type: '241f5deb', flags: 2, op: 'patch', src_size: 1, src_sha1: '0'.repeat(40), dst_size: 1, dst_sha1: '0'.repeat(40), payload: 'payload/0001.vcdiff' };
const good = { format: 'sb3umod', format_version: 2, game: 'S3HJ08', id: 'azai-mod', name: 'A', version: '1', author: 'x',
  characters: [{ id: 'azai', base: 16, costume: 1, names: { en: 'Azai' } }], files: [
    { path: 'nativeWii/roster/azai-mod/azai/rom/player/pl016/pl016_model_2p.arc', kind: 'arc', from: 'nativeWii/rom/player/pl016/pl016_model_2p.arc', orig_size: 1, members: [op] },
    { path: 'nativeWii/roster/azai-mod/azai/ui.arc', kind: 'file', op: 'add', dst_size: 1, dst_sha1: '0'.repeat(40), payload: 'payload/0002.bin' }] };
eq(checkManifest(good), [], 'the reference\'s good manifest');
const bad = JSON.parse(JSON.stringify(good));
bad.format_version = 1; bad.characters[0].base = 30;
bad.files[0].path = 'nativeWii/roster/azai-mod/azai/rom/player/pl023/pl023_model_2p.arc';
bad.files.push({ ...bad.files[1], path: 'nativeWii/roster/azai-mod/other/ui.arc' });
const errs = checkManifest(bad);
ok(errs.some(e => e.includes('format_version harus 2')), 'refuses format_version 1 with characters');
ok(errs.some(e => e.includes('base harus')), 'refuses base 30');
ok(errs.some(e => e.includes('bukan milik karakter')), 'refuses files no character owns');
ok(errs.some(e => e.includes('file pemain harus milik')), 'refuses another base\'s player file');
const bad2 = JSON.parse(JSON.stringify(good));
bad2.characters[0] = { id: 'Bad Id', base: 1, names: {} };
bad2.files[0].path = 'nativeWii/rom/x.arc';
bad2.files.push({ ...good.files[1], path: ROSTER_PATH });
const errs2 = checkManifest(bad2);
ok(errs2.some(e => e.includes('id harus [a-z0-9_]')), 'refuses a bad character id');
ok(errs2.some(e => e.includes('file dengan from harus')), 'refuses from outside nativeWii/roster/');
ok(errs2.some(e => e.includes('ditulis oleh penerap')), 'refuses a packaged roster.toml');
const bad3 = JSON.parse(JSON.stringify(good));
Object.assign(bad3.characters[0], { names: { en: 'x'.repeat(41) }, voice: 'own', unlock: 'never', costume: 2, group: 'basara4', element: 'holy', stats: { hp: 300, attack: 1 } });
const errs3 = checkManifest(bad3);
for (const k of ['maks. 40', 'voice harus', 'unlock harus', 'costume harus', 'group harus', 'element harus', 'stats harus']) ok(errs3.some(e => e.includes(k)), 'refuses ' + k);
eq(checkManifest({ ...good, format_version: FORMAT_VERSION + 1 }).some(e => e.includes('lebih baru')), true, 'refuses a later format_version');
{ // element 7 (揺, quake): a valid element, written to roster.toml as modpkg writes it
  const quake = JSON.parse(JSON.stringify(good));
  quake.characters[0].element = 'quake';
  eq(checkManifest(quake), [], 'takes element quake');
  ok(strFromU8(await rosterToml([quake])).includes('element = "quake"'), 'roster.toml: element = "quake"');
}
const badArt = { ...read, files: { ...read.files } };
badArt.files[byPath['nativeWii/roster/azai-mod/azai/ui.arc'].payload] = new Arc(7, [new Member(`roster\\${tag}\\face`, TYPES.TEX, 2, { data: selectArcsFaceTex(64) })]).build();
ok((await checkCharacterArt(read.manifest, badArt.files)).some(e => e.includes('64×64, harus 72×72')), 'rule 5 refuses a 64x64 face');
{ // the optional army label and crest ride in portrait.arc
  const pic = (w, h) => ({ rgba: new Uint8Array(w * h * 4).fill(255), w, h });
  const arcs = selectArcs(tag, { face: pic(72, 72), cg: pic(512, 512), name: pic(512, 64), army: pic(128, 32), kamon: pic(256, 256) });
  eq(Arc.parse(arcs['portrait.arc']).members.map(m => m.name), ['cg', 'name', 'army', 'kamon'].map(p => `roster\\${tag}\\${p}`), 'portrait.arc with army + kamon');
  const pf = read.manifest.files.find(f => f.path.endsWith('/portrait.arc'));
  ok(pf, 'the package has a portrait.arc');
  if (pf) eq(await checkCharacterArt(read.manifest, { ...read.files, [pf.payload]: arcs['portrait.arc'] }), [], 'rule 5 takes army + kamon');
}
function selectArcsFaceTex(n) { const a = Arc.parse(selectArcs(tag, { face: { rgba: new Uint8Array(n * n * 4), w: 72, h: 72 } })['ui.arc']); return rebuildSize(a.members[0].data, n); }
function rebuildSize(d, n) { const t = parseTex(d), o = d.slice(); o[t.tex0 + 0x1C] = 0; o[t.tex0 + 0x1D] = n; o[t.tex0 + 0x1E] = 0; o[t.tex0 + 0x1F] = n; return o; }

// ------------------------------------------------------------------------------------------------ 4. open again
const split = await splitCharacters(read.manifest, res.files, i => 'r' + i);
eq(split.characters.map(c => [c.key, c.id, c.base, c.costume, c.unlock, c.group, c.names.ja]), [['r0', 'azai', 16, 1, 'with_base', 'b4s', '浅井長政']], 'characters back');
eq(split.characters.map(c => [c.element, c.stats]), [['light', { hp: 30000, attack: 260, defense: 200.5 }]], 'element and stats back');
eq([...split.work.keys()], [workDir('r0') + 'rom/player/pl016/pl016_model_2p.arc'], 'copies back at working paths');
eq([...split.rest.keys()], [P + 'pl016_def.arc'], 'the rest untouched, roster.toml dropped');
const back = split.characters[0].art;
ok(back.face && back.face.w === 72 && back.cg.w === 512 && back.name.h === 64, 'art decoded');
// RGB5A3 keeps 5 bits per channel when opaque
ok(Math.abs(back.face.rgba[(36 * 72 + 36) * 4] - face.rgba[(36 * 72 + 36) * 4]) <= 8, 'face colours survive (RGB5A3)');
// a second build from the opened state gives the same manifest
aliasCharacter(game, split.characters[0]);
const p2 = await packageParts({ modId: meta.id, characters: split.characters, edits: new Map([...split.work].map(([p, b]) => [p, Arc.parse(b)]).concat([[P + 'pl016_def.arc', plainEdit]])), game });
const pkg2 = await buildPackage({ meta, edits: p2.edits, game, sources: p2.sources, newFiles: p2.newFiles, characters: p2.characters, log: () => {} });
eq(pkg2.manifest.files.map(f => [f.path, f.from || '', (f.members || []).map(m => m.dst_sha1).join()]).filter(x => !x[0].endsWith('.arc') || x[1]),
  man.files.map(f => [f.path, f.from || '', (f.members || []).map(m => m.dst_sha1).join()]).filter(x => !x[0].endsWith('.arc') || x[1]), 'rebuilt copies identical');

// ------------------------------------------------------------------------------------------------ templates / previews (sizes)
eq([portraitTemplate(null).w, portraitTemplate(null).h, nameTemplate(null).w, faceTemplate(null, 16).w], [512, 512, 512, 72], 'template sizes');
eq([gridPreview(face).w, gridPreview(face).h, portraitPreview(ch.art.cg, ch.art.name).w, portraitPreview(ch.art.cg, ch.art.name).h], [192, 400, 440, 390], 'preview sizes');

// ------------------------------------------------------------------------------------------------ 5. the Python reference
const py = opt('--py') || process.env.SB3UMOD_PY || 'D:/basara_wt/roster/tools/sb3umod/sb3umod.py';
if (existsSync(py)) {
  const tmp = opt('--keep') || mkdtempSync(path.join(os.tmpdir(), 'sb3u-roster-'));
  mkdirSync(tmp, { recursive: true });
  const root = path.join(tmp, 'orig');
  for (const [p, d] of disc) { const f = path.join(root, ...p.split('/')); mkdirSync(path.dirname(f), { recursive: true }); writeFileSync(f, d); }
  const pk = path.join(tmp, 'azai.sb3umod');
  writeFileSync(pk, pkg.bytes);
  try {
    const v = execFileSync('python', ['-I', py, 'verify', '--orig', root, pk]).toString().trim();
    ok(/OK/.test(v), 'python verify: ' + v);
    console.log(v);
    const out = path.join(tmp, 'layer'), mf = path.join(tmp, 'layer.json');
    execFileSync('python', ['-I', py, 'apply', '--orig', root, '--out', out, '--manifest', mf, pk]);
    const exp = JSON.parse(readFileSync(mf, 'utf8'));
    eq(Object.keys(exp.files).sort(), [...res.files.keys()].sort(), 'python apply: same files');
    for (const [fp, e] of Object.entries(exp.files)) {
      const d = res.files.get(fp);
      if (!e.members) { eq(await sha1Hex(d), e.sha1, 'python apply: ' + fp); continue; }
      const a = Arc.parse(d);
      eq(await Promise.all(a.members.map(async m => [m.name, m.flags, m.size, await sha1Hex(m.data)])), e.members.map(m => [m.member, m.flags, m.size, m.sha1]), 'python apply: members of ' + fp);
    }
  } catch (e) { fails++; console.log('FAIL python reference:', String(e.stdout || e.message)); }
  if (!opt('--keep')) rmSync(tmp, { recursive: true, force: true });
} else console.log('(python reference not found: ' + py + '; skipped)');

console.log(`${checks - fails}/${checks} checks passed`);
process.exit(fails ? 1 : 0);
