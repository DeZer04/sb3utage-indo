// The character creator's core (docs/modstudio/js/charcore.js) on made-up data, no game files:
//   node tools/modstudio/test_charcore.mjs [--py path/to/sb3umod.py]      --py: the Python reference checks the package too
import { mkdtempSync, writeFileSync, readFileSync, mkdirSync, rmSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import os from 'node:os';
import path from 'node:path';
import { Arc, Member, TYPES } from '../../docs/modstudio/js/arc.js';
import { MapGame } from '../../docs/modstudio/js/game.js';
import { buildTex, encodeMips, texRGBA, FMT } from '../../docs/modstudio/js/tex.js';
import { put16, put32, putf32, latin1, sha1Hex } from '../../docs/modstudio/js/bin.js';
import { unzipSync, zipSync, strFromU8, strToU8 } from '../../docs/modstudio/vendor/fflate-0.8.2/fflate.esm.js';
import { readPackage, applyPackages, uiTag, nameTag, longNames, IDS_LETTERS, NAME_LETTERS, ID_RE, CHAR_ID_RE, ROSTER_PATH } from '../../docs/modstudio/js/sb3umod.js';
import { splitCharacters, PARAM_TYPE, SIZES } from '../../docs/modstudio/js/roster.js';
import { verifyPackage, answerOf } from '../../docs/modstudio/js/verify.js';
import { newDraft, giveIds, shortIds, nameLetters, slug, readBase, strengthOf, colourParts, clothMask, paintPart, makePictures, checkDraft, buildCharacter, ownWork, readDraft, COLOUR } from '../../docs/modstudio/js/charcore.js';
import { pixelText, warrior, crest } from './pixelart.mjs';

const args = process.argv.slice(2), py = args.includes('--py') ? args[args.indexOf('--py') + 1] : null;
let fails = 0, checks = 0;
const ok = (c, what) => { checks++; if (!c) { fails++; console.log('FAIL', what); } };
const eq = (a, b, what) => ok(JSON.stringify(a) === JSON.stringify(b), `${what}: ${JSON.stringify(a)} != ${JSON.stringify(b)}`);
const rnd = (n, seed) => { const o = new Uint8Array(n); let x = seed * 2654435761 >>> 0; for (let i = 0; i < n; i++) { x = (x * 1103515245 + 12345) >>> 0; o[i] = x >>> 24; } return o; };

// ------------------------------------------------------------------------------------------------ a made-up disc
const W = 64, H = 64, pic = new Uint8Array(W * H * 4);
for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) pic.set(x >= 32 && y < 32 ? [170, 110, 74, 255] : [40, 40, 44, 255], (y * W + x) * 4);     // a hand at the upper right, dark cloth
const tex = name => buildTex({ name, fmt: FMT.CMPR, width: W, height: H, mips: 3, data: encodeMips(pic, W, H, FMT.CMPR, 3) });
const M = 'model\\game\\pl023\\', D = 'nativeWii/rom/player/pl023/';
const rmd = Uint8Array.from([0, 0x44, 0x4d, 0x52, ...rnd(5000, 1)]);
const arc = ms => new Arc(7, ms.map(([n, t, d]) => new Member(n, t, 2, { data: d }))).build();
/** an XFS v8 file with one object of number fields */
function xfs(fields) {
  const names = fields.map(([n]) => latin1(n)), cls = 4, props = cls + 8, strings = props + 0x38 * fields.length;
  const def = strings + names.reduce((n, s) => n + s.length + 1, 0), at = 0x10 + def, d = new Uint8Array(at + 8 + 8 * fields.length);
  d.set([0, 0x53, 0x46, 0x58]); put16(d, 4, 8); put32(d, 8, 1); put32(d, 12, def); put32(d, 0x10, cls);
  put32(d, 0x10 + cls, 0x0b52347d); put16(d, 0x10 + cls + 4, fields.length << 1);
  let s = strings;
  fields.forEach(([, type], i) => { const p = 0x10 + props + 0x38 * i; put32(d, p, s); d[p + 4] = type; put16(d, p + 6, 4 << 1); d.set(names[i], 0x10 + s); s += names[i].length + 1; });
  put16(d, at, 0x8000); put32(d, at + 4, 4 + 8 * fields.length);
  fields.forEach(([, type, v], i) => { put32(d, at + 8 + 8 * i, 1); (type === 12 ? putf32 : put32)(d, at + 12 + 8 * i, v); });
  return d;
}
const param = xfs([['mAtkAttr', 6, 2], ['mDefaultHp', 6, 25000], ['mAttackPower', 12, 270], ['mDefensePower', 12, 200]]);
const weapon = v => { const d = new Uint8Array(22); d.set([0, 0x44, 0x50, 0x57]); put16(d, 0x0a, v); return d; };
const disc = new Map([
  [D + 'pl023_model_2p.arc', arc([[M + 'pl023_body_2p_BM', TYPES.TEX, tex('pl023_body_2p_BM')], [M + 'pl023_body_2p_MM', TYPES.TEX, tex('pl023_body_2p_MM')],
    [M + 'pl023_coat_2p_BM', TYPES.TEX, tex('pl023_coat_2p_BM')], [M + 'pl023_2p', TYPES.RMD, rmd]])],
  ['nativeWii/rom/jpn/result/pl023.arc', arc([['actorParam\\pl023\\pl023', PARAM_TYPE, param]])],
  ['nativeWii/rom/game.arc', arc([52, 152, 303, 403, 504, 104, 403].map((v, k) => [`misc\\weapon_data\\wp000_0${k}`, 0x7c067b17, weapon(v)]))],
]);
const game = new MapGame(async p => disc.get(p) || null, [...disc.keys()]);

// ------------------------------------------------------------------------------------------------ the pieces
eq(['Kaze Rin', 'Ōtani  no. 2!', '風', 'a'.repeat(50)].map(slug), ['kaze_rin', 'otani_no_2', '', 'a'.repeat(20)], 'names as ids');
const d = Object.assign(newDraft('t'), { name: 'Kaze Rin', author: 'Tes', army: 'Kaze' });
giveIds(d, () => 1234567);
eq([d.modId, d.charId], ['kaze-rin-qglj', 'kaze'], 'ids from the name');
d.name = 'Kaze Ren'; giveIds(d);
eq([d.modId, d.charId], ['kaze-rin-qglj', 'kaze'], 'a new name keeps the ids (and with them the save record)');
eq(await readBase(game, 23), { base: 23, hp: 25000, attack: 270, defense: 200, element: 2, weapons: [52, 152, 303, 403, 504, 104, 403] }, 'the general\'s values from the disc');
const info = await readBase(game, 23);
eq(strengthOf(info, d), { stats: null, weapon_attack: null }, 'all normal: nothing of its own');
d.strength = { health: 'strong', attack: 'strong', defense: 'weak' };
const s = strengthOf(info, d);
eq(s.stats, { hp: 28750, attack: 270, defense: 170 }, 'health and defense');
ok(s.weapon_attack.every((v, k) => Math.abs((270 + v) / (270 + info.weapons[k]) - 1.15) < 0.005), 'attack: general + weapon 15% stronger with every weapon');
ok(strengthOf({ ...info, attack: 400 }, { ...d, strength: { ...d.strength, attack: 'weak' } }).weapon_attack.every(v => v >= 0), 'a weak attack never goes below 0');
const model = Arc.parse(disc.get(D + 'pl023_model_2p.arc'));
eq([...colourParts(model, 23)], [['body', [M + 'pl023_body_2p_BM']], ['coat', [M + 'pl023_coat_2p_BM']]], 'colour pictures by part');
const mask = clothMask(pic, W, H);
eq([mask[8 * W + 48], mask[48 * W + 48], mask[8 * W + 8]], [0, 255, 255], 'the hand is skin, the rest cloth');
const painted = paintPart(pic, W, H, { ...COLOUR, hue: 190, sat: 1.1, val: 2.6 }), px = (a, x, y) => [...a.subarray((y * W + x) * 4, (y * W + x) * 4 + 3)];
eq(px(painted, 48, 8), [170, 110, 74], 'the hand keeps its colour');
ok(px(painted, 8, 48)[2] > px(painted, 8, 48)[0] + 20, 'the cloth is blue now');
ok(Math.max(...paintPart(new Uint8Array([255, 255, 255, 255, 230, 230, 230, 255]), 2, 1, { ...COLOUR, val: 3, keepSkin: false }).subarray(4, 7)) < 250, 'bright cloth keeps its detail');

// ------------------------------------------------------------------------------------------------ checks before the export
const codes = (x, l) => checkDraft(x, info).filter(n => !l || n.level === l).map(n => n.code);
eq(codes(newDraft('e'), 'stop'), ['NAME', 'AUTHOR', 'PICTURE'], 'an empty draft: what is missing');
ok(codes(newDraft('e')).includes('SAME_LOOK'), 'no colour changed: said');
ok(codes({ ...d, name: 'x'.repeat(41) }, 'stop').includes('NAME_LONG'), 'a name over 40 letters');
ok(codes({ ...d, expert: { hp: 200000 } }, 'stop').includes('STATS_RANGE'), 'a value the game refuses');
ok(codes({ ...d, expert: { hp: 60000 } }, 'warn').includes('STATS_UNUSUAL') && !codes({ ...d, expert: { hp: 60000 } }, 'stop').includes('STATS_RANGE'), 'a value no general has');
ok(codes(d, 'warn').includes('STATS_SHOWN_ONLY'), 'health and defense are only shown: said');
{
  const w = { colour: { ...COLOUR, on: true }, own: null, sheath: false }, l = x => codes(Object.assign(newDraft('w'), x)).filter(c => /^SAME_(COSTUME|WEAPON)$/.test(c));
  eq([l({}), l({ weapon: w }), l({ weapon: w, ownNames: false })], [['SAME_COSTUME'], ['SAME_COSTUME', 'SAME_WEAPON'], []], 'a changed weapon can end up with the general in the same battle: said');
}
{ // a skill that goes on, with another one after it or at the end of the square combo: the notes say what is lost (Masamune's first)
  const with_ = m => ({ ...newDraft('m', 0), moves: { skills: { b: ['b'], bb: ['bb'], lb: ['lb'], ab: ['ab'] }, chain: 8, finish: null, ...m } }), cut = m => codes(with_(m)).includes('MOVES_CUT');
  eq([cut({ skills: { b: ['b', 'bb'], bb: ['bb'], lb: ['lb'], ab: ['ab'] } }), cut({ finish: 'b' }), cut({ skills: { b: ['bb', 'b'], bb: ['b'], lb: ['lb'], ab: ['ab'] } }), cut({ skills: { b: ['bb'], bb: ['b'], lb: ['lb'], ab: ['ab'] } }), cut({ finish: 'bb' })], [true, true, true, false, false], 'a skill that goes on');
  const three = (b, m) => codes({ ...with_(m), base: b }).includes('MOVES_STAY'), other = { skills: { b: ['b'], bb: ['lb'], lb: ['lb'], ab: ['ab'] } };
  eq([three(3, other), three(3, {}), three(0, other)], [true, false, false], 'a skill that stays on its button is said, once anything is mixed');
}
ok(checkDraft(newDraft('e'), info).every(n => n.id && n.en && !/\b(TEX|ARC|RMD|hash|patch|JSON)\b/i.test(n.id + n.en)), 'plain words only');
// own things in it: where they come from, and that they may be used
ok(!codes(newDraft('e'), 'stop').some(c => ['SOURCE', 'MINE'].includes(c)) && !codes({ ...newDraft('e'), photo: true, art: { cg: warrior(), face: null, kamon: null } }).includes('SOURCE'), 'nothing of his own, or only the page\'s photo: nobody is asked for a source');
eq([{ art: { cg: warrior(), face: null, kamon: null } }, { art: { cg: null, face: null, kamon: crest() } }, { model: { file: 'a.glb' } }, { weapon: { colour: null, own: { file: 'b.glb' } } }].map(x => codes({ ...newDraft('e'), ...x }, 'stop').filter(c => ['SOURCE', 'MINE'].includes(c)).length), [2, 2, 2, 2], 'an own picture, crest, model or weapon: asked');
d.source = 'Gambar sendiri'; d.mine = true;
let err = null;
try { await buildCharacter(game, d, { text: pixelText }); } catch (e) { err = e; }
ok(err && /Gambar besar/.test(err.message), 'no package while something is missing');

// ------------------------------------------------------------------------------------------------ the package
d.art.cg = warrior(); d.art.kamon = crest();
d.colours = { body: { ...COLOUR, on: true, hue: 190, sat: 1.1, val: 2.6 }, coat: { ...COLOUR, on: false } };
const pics = makePictures(d, pixelText);
ok(Object.entries(pics).every(([k, p]) => p.w === SIZES[k][0] && p.h === SIZES[k][1] && p.rgba.length === p.w * p.h * 4), 'every picture has the size the game wants');
eq(Object.keys(pics).sort(), ['army', 'cg', 'cp_face', 'cp_face_msg', 'cp_name_pl', 'evp', 'face', 'kamon', 'name', 'name128'], 'which pictures');
const built = await buildCharacter(game, d, { text: pixelText }), c = built.manifest.characters[0], dir = `nativeWii/roster/${d.modId}/${c.id}/`;
eq(c, { id: 'kaze', base: 23, costume: 1, names: { en: 'Kaze Ren', id: 'Kaze Ren' }, voice: 'base', unlock: 'always', group: 'mod', stats: { hp: 28750, attack: 270, defense: 170 }, own_names: true, weapon_attack: s.weapon_attack }, 'the character\'s entry');
ok(/Gambar sendiri/.test(built.manifest.description), 'the source stands in the package, for the reviewer');
eq(built.manifest.files.map(f => [f.path.slice(dir.length), f.from || null]), [['portrait.arc', null], ['rom/player/pl023/pl023_model_2p.arc', D + 'pl023_model_2p.arc'], ['ui.arc', null]], 'its files');
eq(built.changed, [M + 'pl023_body_2p_BM TEX'], 'only the chosen part changed');
const zf = unzipSync(built.bytes), whole = Object.values(zf);
ok(!whole.some(b => Buffer.from(b).includes(Buffer.from(rmd.subarray(100, 400)))), 'the general\'s model is not in the package');
ok(!strFromU8(zf['mod.json']).includes('actorParam'), 'no stats record of its own: alone it would take the general\'s hit table away (charcore.js)');
eq(game.list('nativeWii/roster'), [], 'no working copy is left behind');
const v = await verifyPackage(built.bytes, game);
eq([v.verdict, v.findings.filter(f => f.level !== 'info').map(f => f.code)], ['ok', []], 'the moderator\'s check: fine');
const pkg = await readPackage(built.bytes), res = await applyPackages(game, [pkg]), toml = strFromU8(res.files.get(ROSTER_PATH));
ok(toml.includes(`name_tag = "${await nameTag(d.modId, c.id)}"`) && toml.includes(`weapon_attack = [${s.weapon_attack.join(', ')}]`) && toml.includes('stats = [28750, 270.0, 170.0]'), 'what the game reads');
ok(await sha1Hex(Arc.parse(res.files.get(dir + 'rom/player/pl023/pl023_model_2p.arc')).get(M + 'pl023_2p', TYPES.RMD).data) === await sha1Hex(rmd), 'the model itself is the general\'s');
const back = (await splitCharacters(pkg.manifest, res.files)).characters[0];
eq([back.own_names, back.weapon_attack], [true, s.weapon_attack], 'opened again: nothing is lost');
ok(await uiTag('a-1', 'x') !== await uiTag('a-2', 'x'), 'two characters from one general: two save records');

// a package with a whole file of the game, and one with a damaged difference, are found
const bad = structuredClone(pkg.manifest), stolen = { ...pkg.files, 'payload/9.bin': rmd };
bad.files.find(f => f.from).members.push({ member: M + 'rxxxx_2p', type: '58a15856', op: 'add', payload: 'payload/9.bin' });
eq((await ownWork(game, bad, stolen)).map(b => b.member), [M + 'rxxxx_2p'], 'a game model under a new name is found');
const z2 = { ...zf }, diff = Object.keys(z2).find(k => k.endsWith('.vcdiff')); z2[diff] = z2[diff].slice(); z2[diff][z2[diff].length >> 1] ^= 255;
ok((await verifyPackage(zipSync(z2), game)).verdict === 'crash', 'a damaged difference is found');
const z3 = { ...zf, 'mod.json': strToU8(strFromU8(zf['mod.json']).replace('"own_names": true', '"own_names": "yes"').replace(/"weapon_attack": \[/, '"weapon_attack": [70000,')) };
err = null; try { await readPackage(zipSync(z3)); } catch (e) { err = e; }
ok(err && /own_names/.test(err.message) && /weapon_attack/.test(err.message), 'wrong values in the entry are refused');
const simple = await buildCharacter(game, { ...d, ownNames: false }, { text: pixelText });
ok(!('own_names' in simple.manifest.characters[0]), 'the simple form has no own names');

// a Japanese name: the name pictures once more for players with the Japanese game (`lang`)
ok(!('lang' in pkg.manifest.files.find(f => f.path === dir + 'portrait.arc')), 'without a Japanese name one list for everybody');
const jaBuilt = await buildCharacter(game, { ...d, nameJa: 'RIN' }, { text: pixelText }), jaPkg = await readPackage(jaBuilt.bytes), jaFile = jaPkg.manifest.files.find(f => f.path === dir + 'portrait.arc');
const playsAs = async lang => (await applyPackages(game, [jaPkg], undefined, 'jp', { lang })).files.get(dir + 'portrait.arc'), hex = async b => await sha1Hex(b);
eq([Object.keys(jaFile.lang), await hex(await playsAs('')), await hex(await playsAs('en')), await hex(await playsAs('ja'))], [['ja'], jaFile.dst_sha1, jaFile.dst_sha1, jaFile.lang.ja.dst_sha1], 'who gets which name');
{
  const [a, b] = [jaPkg.files[jaFile.payload], jaPkg.files[jaFile.lang.ja.payload]].map(x => Arc.parse(x)), diff = a.members.filter(m => !m.data.every((v, i) => v === b.get(m.name, m.type).data[i])).map(m => m.name.split('\\').pop());
  eq(diff.sort(), ['cp_name_pl', 'evp', 'name', 'name128'], 'only the pictures with the name in them differ');
}
eq((await verifyPackage(jaBuilt.bytes, game)).verdict, 'ok', 'the moderator\'s check knows it');
const z4 = { ...unzipSync(jaBuilt.bytes) }, m4 = JSON.parse(strFromU8(z4['mod.json'])); m4.files.find(f => f.lang).lang.ja.payload = 'payload/99.bin'; z4['mod.json'] = strToU8(JSON.stringify(m4));
err = null; try { await readPackage(zipSync(z4)); } catch (e) { err = e; }
ok(err && /\(ja\)/.test(err.message), 'a list without its file is refused');

// ------------------------------------------------------------------------------------------------ names the game can hold
// the game keeps 64 bytes for a file's name: roster\<mod>\<character>\rom\player\plNNN\...
for (const name of ['A', 'Sasuke Uchiha', 'Kamen Rider Zi-O Heisei', 'Ōtani no. 2!', '風', 'x'.repeat(40), 'a b c d e f g h i j k l m', 'Marie-Antoinette', '  --  ', 'Zoro']) for (const x of [0, 7, 36 ** 4 - 1]) {
  const n = giveIds(Object.assign(newDraft('n'), { name }), () => x);
  ok(n.modId.length + n.charId.length <= IDS_LETTERS && ID_RE.test(n.modId) && CHAR_ID_RE.test(n.charId), `short ids for "${name}": ${n.modId} ${n.charId}`);
  Object.assign(n, { model: {}, colours: { body: { on: true } }, weapon: { own: {} }, fx: null });
  for (const costume of [0, 1]) ok(nameLetters({ ...n, costume }) <= NAME_LETTERS, `"${name}" fits with every file`);
}
eq(giveIds(Object.assign(newDraft('n'), { name: 'Sasuke Uchiha', modId: 'sasuke-uchiha-1' }), () => 0).charId, 'sasuke', 'an id that is given leaves what is left to the other');
const old = Object.assign(readDraft(structuredClone(d)), { name: 'Sasuke Uchiha', modId: 'sasuke-uchiha-2mp4', charId: 'sasuke_uchiha' }), idNotes = x => checkDraft(x).filter(n => /^ID/.test(n.code)).map(n => [n.level, n.code]);
eq([nameLetters(old), idNotes(old)], [71, [['stop', 'ID_LONG']]], 'a character from before is refused');
err = null; try { await buildCharacter(game, old, { text: pixelText }); } catch (e) { err = e; }
ok(err && err.notes && err.notes.some(n => n.code === 'ID_LONG'), 'and not saved either');
eq(idNotes({ ...old, modId: 'sasuke-uchiha', charId: 'uchiha_2' }), [], '21 letters are taken, and nothing is said');
eq(nameLetters({ ...old, ownNames: false }) <= NAME_LETTERS, true, 'laid over the general\'s files: their names are the game\'s');
shortIds(old, () => 7);
eq([old.name, old.modId, old.charId, idNotes(old)], ['Sasuke Uchiha', 'sasuke-0007', 'sasuke', [['warn', 'ID_NEW']]], 'the button: short ids, the same name, and what to do with the old one');
const again = await buildCharacter(game, old, { text: pixelText });
eq([longNames(again.manifest), again.manifest.name, readDraft(structuredClone(old)).renamed], [[], 'Sasuke Uchiha', true], 'then it is saved');
// a finished package with long ids, as the page made it before: the check tells it
const longer = (from, mod, char) => { const z = { ...unzipSync(from) }, m = JSON.parse(strFromU8(z['mod.json'])), a = `nativeWii/roster/${m.id}/${m.characters[0].id}/`; for (const x of m.files) x.path = x.path.replace(a, `nativeWii/roster/${mod}/${char}/`);
  m.id = mod; m.characters[0].id = char; z['mod.json'] = strToU8(JSON.stringify(m)); return zipSync(z); };
for (const [n, level] of [[24, null], [25, 'risk'], [26, 'risk'], [27, 'crash'], [31, 'crash']]) {       // costume 2: 40 + n letters
  const v = await verifyPackage(longer(again.bytes, 'm'.repeat(n - 4), 'abcd'), game), hit = v.findings.filter(f => f.code === 'JALUR_PANJANG');
  eq(hit.map(f => f.level), level ? [level] : [], `the check: ids of ${n} letters`);
  if (level === 'crash') ok(/macet di loading/.test(answerOf(v).list[0].what), 'in plain words');
}
const man = (own, rel) => longNames({ id: 'm'.repeat(30), characters: [{ id: 'c'.repeat(10), base: 2, own_names: own }], files: [{ path: `nativeWii/roster/${'m'.repeat(30)}/${'c'.repeat(10)}/${rel}` }] }).length;
eq([man(true, 'rom/player/pl002/pl002_model.arc'), man(false, 'rom/player/pl002/pl002_model.arc'), man(true, 'rom/jpn/tenka/tenka_finish_tex_002.arc'), man(false, 'rom/jpn/tenka/waza_name_pl002.arc'), man(false, 'rom/jpn/brief/id_brief_b002.arc'),
  man(false, 'rom/demo/evp/evp002_10.arc'), man(true, 'rom/jpn/msg/m013_pl002.arc'), man(true, 'moveset.toml')], [1, 0, 0, 1, 1, 1, 1, 0], 'which files the game asks for by their own path');

// ------------------------------------------------------------------------------------------------ drafts
const kept = readDraft(structuredClone({ ...d, step: 'colour' }));
eq([kept.name, kept.step, kept.modId, kept.art.cg.w, kept.colours.body.hue], ['Kaze Ren', 'colour', 'kaze-rin-qglj', 512, 190], 'a kept draft goes on where it was');
eq([readDraft(null), readDraft({ v: 99, base: 23 }), readDraft({ v: 1, base: 77 })], [null, null, null], 'a draft of a newer studio or a damaged one is not opened');
ok(readDraft({ v: 1, base: 23, art: { cg: { rgba: new Uint8Array(8), w: 512, h: 512 } } }).art.cg === null, 'a damaged picture is left out');

if (py) {
  const tmp = mkdtempSync(path.join(os.tmpdir(), 'sb3u-char-')), root = path.join(tmp, 'disc');
  for (const [p, b] of disc) { const f = path.join(root, ...p.split('/')); mkdirSync(path.dirname(f), { recursive: true }); writeFileSync(f, b); }
  const f = path.join(tmp, 'c.sb3umod'); writeFileSync(f, built.bytes);
  try { ok(/OK \(checked/.test(execFileSync('python', ['-I', '-X', 'utf8', py, 'verify', '--orig', root, f], { encoding: 'utf8' })), 'the Python reference accepts it'); }
  catch (e) { ok(false, 'the Python reference: ' + (e.stdout || e.message)); }
  // the reference takes the Japanese list on the original disc
  const g = path.join(tmp, 'ja.sb3umod'), o = path.join(tmp, 'out'); writeFileSync(g, jaBuilt.bytes);
  try {
    execFileSync('python', ['-I', '-X', 'utf8', py, 'apply', '--orig', root, '--out', o, '--layout', 'files', g], { encoding: 'utf8' });
    eq(await hex(new Uint8Array(readFileSync(path.join(o, ...(dir + 'portrait.arc').split('/'))))), jaFile.lang.ja.dst_sha1, 'the Python reference puts the Japanese name in on the Japanese disc');
  } catch (e) { ok(false, 'the Python reference, Japanese name: ' + (e.stderr || e.message)); }
  rmSync(tmp, { recursive: true, force: true });
}
console.log(`${checks - fails}/${checks} checks passed`);
process.exit(fails ? 1 : 0);
