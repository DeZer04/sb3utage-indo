// The character creator's own models and weapons (docs/modstudio/js/charmodel.js) on the player files of a disc:
//   node tools/modstudio/test_charmodel.mjs <extracted disc files/ root>
// The own shapes are drawn by ownmodel.mjs; of the disc only general 23 is read, nothing is written.
import { readFileSync, existsSync, statSync, readdirSync } from 'node:fs';
import path from 'node:path';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { parseRmd } from '../../docs/modstudio/js/rmd.js';
import { MapGame } from '../../docs/modstudio/js/game.js';
import { exportGlb, decodePng } from '../../docs/modstudio/js/gltf.js';
import { texRGBA } from '../../docs/modstudio/js/tex.js';
import { loadSimplifier } from '../../docs/modstudio/js/m3dlight.js';
import { unzipSync, zipSync, strFromU8, strToU8 } from '../../docs/modstudio/vendor/fflate-0.8.2/fflate.esm.js';
import { readPackage, applyPackages } from '../../docs/modstudio/js/sb3umod.js';
import { sha1Hex } from '../../docs/modstudio/js/bin.js';
import { verifyPackage } from '../../docs/modstudio/js/verify.js';
import { newDraft, readDraft, buildCharacter, checkDraft, readOwn, originals, ownWork, ALLIES, COLOUR } from '../../docs/modstudio/js/charcore.js';
import { LIMITS, readOwnModel, checkOwnModel, sharedWith, moveBetween, zoneNodes } from '../../docs/modstudio/js/charmodel.js';
import { doll, mallet } from './ownmodel.mjs';
import { glb, texture } from './glbkit.mjs';
import { pixelText, warrior, crest } from './pixelart.mjs';

const [root] = process.argv.slice(2);
if (!root) { console.log('node test_charmodel.mjs <extracted disc files/ root>'); process.exit(2); }
let fails = 0, checks = 0;
const ok = (c, what) => { checks++; if (!c) { fails++; console.log('FAIL', what); } };
const eq = (a, b, what) => ok(JSON.stringify(a) === JSON.stringify(b), `${what}: ${JSON.stringify(a)} != ${JSON.stringify(b)}`);
const at = p => path.join(root, p.replace(/^nativeWii\//, 'nativeWii/')), paths = readdirSync(path.join(root, 'nativeWii/rom/player/pl023')).map(n => 'nativeWii/rom/player/pl023/' + n).concat(['nativeWii/rom/jpn/result/pl023.arc', 'nativeWii/rom/game.arc']);
const game = new MapGame(async p => (existsSync(at(p)) && statSync(at(p)).isFile() ? new Uint8Array(readFileSync(at(p))) : null), paths);
const decode = async b => decodePng(b), short = n => n.split('\\').pop(), D = 'nativeWii/rom/player/pl023/';
const draft = o => Object.assign(newDraft('t'), { name: 'Boneka', author: 'Tes', army: 'Kayu', modId: 'boneka-test', charId: 'boneka' }, { art: { cg: warrior(), face: null, kamon: crest() }, source: 'Tes', mine: true }, o);
const file = (bytes, more = {}) => ({ file: 'tes.glb', bright: false, glb: bytes, ...more });
/** a draft as the game gets it: {built, files(rel) -> Arc, verdict, own, notes} */
async function made(o) {
  const d = draft(o), own = await readOwn(game, d, decode), built = await buildCharacter(game, d, { text: pixelText, decode }), pkg = await readPackage(built.bytes), res = await applyPackages(game, [pkg]), dir = `nativeWii/roster/${d.modId}/${d.charId}/`;
  const v = await verifyPackage(built.bytes, game);
  return { d, own, built, pkg, notes: own.notes, codes: own.notes.map(n => n.code), has: r => res.files.has(dir + r), arc: r => Arc.parse(res.files.get(dir + r)), raw: r => res.files.get(dir + r), bad: v.findings.filter(f => f.level !== 'info').map(f => f.code), stolen: await ownWork(game, pkg.manifest, pkg.files), zip: unzipSync(built.bytes) };
}
const rmdOf = (arc, name) => parseRmd(arc.members.find(m => m.type === TYPES.RMD && short(m.name) === name).data), ownTris = m => m.objects.filter(o => /^own_/.test(o.name)).reduce((n, o) => n + o.tris, 0), tris = m => m.objects.reduce((n, o) => n + o.tris, 0);
const zoneTris = (m, z) => m.objects.filter(o => o.name.startsWith('own_' + z)).reduce((n, o) => n + o.tris, 0), bones = m => JSON.stringify(m.bones.map(b => [b.name, b.parent, [...b.bind]]));

const orig = await originals(game, draft({ model: file(new Uint8Array(1), { mode: 'all' }), weapon: { colour: null, own: file(new Uint8Array(1)), sheath: false } }));
const was = Arc.parse(await game.read(D + 'pl023_model_2p.arc')), general = parseRmd(was.get('model\\game\\pl023\\pl023_2p', TYPES.RMD).data);
const dollGlb = doll(general), malletGlb = mallet();

// ------------------------------------------------------------------------------------------------ the whole body
const a = await made({ model: file(dollGlb, { mode: 'all' }), weapon: { colour: null, own: file(malletGlb), sheath: false }, ally: 0 });
eq([a.bad, a.stolen, a.notes.filter(n => n.level === 'stop')], [[], [], []], 'an own body: the check page finds nothing, nothing of the game is in the package');
const m = rmdOf(a.arc('rom/player/pl023/pl023_model_2p.arc'), 'pl023_2p');
ok(m.objects.length && m.objects.every(o => /^own_/.test(o.name)), 'nothing of the general\'s body is left');
eq(bones(m), bones(general), 'the skeleton is the general\'s, bone by bone');
const nodes = zoneNodes(general), nodeOf = z => [...new Set(m.draws.filter(d => (m.objects[d.obj] || m.objects.find(o => o.index === d.obj) || { name: '' }).name.startsWith('own_' + z)).map(d => m.bones[d.bone].name))];
eq(['body', 'head', 'right', 'left'].map(nodeOf), ['body', 'head', 'right', 'left'].map(z => [nodes[z]]), 'head and hands hang where the game hides and shows them');
eq(new Set(Object.values(nodes)).size, 4, 'and those are four places');
ok(ownTris(m) === tris(m) && ownTris(m) > 3000 && m.draws.length <= LIMITS.model.draws && m.wrapper.joints === general.wrapper.joints, 'sizes within the game\'s');
// the same place in the game as in Blender: a point of the hat, 100 units a metre
const top = Math.max(...m.objects.flatMap(o => { const l = []; for (let i = 1; i < o.geometry.pos.length; i += 3) l.push(o.geometry.pos[i]); return [Math.max(...l)]; })), glbTop = Math.max(...a.own.model.prims.flatMap(p => { let t = -1e9; for (let i = 1; i < p.pos.length; i += 3) t = Math.max(t, p.pos[i]); return [t]; })) * a.own.model.unit;
ok(Math.abs(top - glbTop) < 0.5, `as tall as in the file: ${top.toFixed(1)} and ${glbTop.toFixed(1)} cm`);
ok(m.objects.every(o => { const w = o.geometry.skinW; for (let v = 0; v < w.length; v += 4) if (Math.abs(w[v] + w[v + 1] + w[v + 2] + w[v + 3] - 1) > 0.01) return false; return true; }), 'every point hangs on its bones completely');

const k = await made({ modId: 'kayu-test', colours: { body: { ...COLOUR, on: true, hue: 200, val: 2 } }, model: file(dollGlb, { mode: 'all' }), weapon: { colour: { ...COLOUR, on: true, hue: 200, val: 2 }, own: file(malletGlb), sheath: false } });
ok(!k.built.changed.some(x => /pl023_(body|coat)_2p_BM TEX|wp023_\d\d_BM TEX/.test(x)), 'colours chosen before for the general\'s clothes and swords are not packed with an own body and weapon');

// the story scenes: head and hands of the same body
const face = a.arc('rom/player/pl023/pl023_ev_face_2p.arc'), hand = a.arc('rom/player/pl023/pl023_ev_hand_2p.arc');
const scene = [rmdOf(face, 'pl023_face_2p'), rmdOf(hand, 'pl023_handr_2p'), rmdOf(hand, 'pl023_handl_2p')];
eq(scene.map(tris), ['head', 'right', 'left'].map(z => zoneTris(m, z)), 'the scene files hold exactly the body\'s head and hands');
const pictureNames = a.arc('rom/player/pl023/pl023_model_2p.arc').members.filter(x => x.type === TYPES.TEX && /_BM$/.test(x.name)).map(x => x.name);
ok([face, hand].every(f => !f.members.some(x => x.type === TYPES.TEX && /_2p_[0-9a-f]{6}\d+_BM$/.test(x.name))), 'their pictures come from the model file and are not packed again');
ok(scene.every(s => s.materials.length), 'and their materials are there');
ok(pictureNames.some(n => /_2p_[0-9a-f]{6}0_BM$/.test(n)), 'the own picture is in the model file');

// ------------------------------------------------------------------------------------------------ the weapon
const set = Arc.parse(await game.read(D + 'pl023_wep00_2p.arc')).members.filter(x => x.type === TYPES.RMD).map(x => parseRmd(x.data)), first = set[0].objects[0];
const move = moveBetween(first, set[1].objects[0]);
ok(move && move.off < 0.1 && !move.mirror, 'the left hand\'s sword is the right hand\'s in another place');
ok(moveBetween(first, general.objects[0]) === null, 'a different shape is not taken for the weapon');
let files = 0;
for (let k = 0; k < 7; k++) {
  const w = a.arc(`rom/player/pl023/pl023_wep0${k}_2p.arc`), before = Arc.parse(await game.read(`${D}pl023_wep0${k}_2p.arc`)), models = w.members.filter(x => x.type === TYPES.RMD).map(x => parseRmd(x.data)), old = before.members.filter(x => x.type === TYPES.RMD).map(x => parseRmd(x.data));
  if (models.every((x, i) => bones(x) === bones(old[i])) && models.slice(0, 2).every(x => ownTris(x) > 100 && ownTris(x) === tris(x)) && ownTris(models[0]) <= LIMITS.weapon.triangles) files++;
}
eq(files, 7, 'all seven weapon files hold the own weapon in both hands');
const s = await made({ modId: 'sarung-test', weapon: { colour: { ...COLOUR, on: true, hue: 0, sat: 1.4, val: 1.2 }, own: file(malletGlb), sheath: true } }), worn = s.arc('rom/player/pl023/pl023_wep00_2p.arc').members.filter(x => x.type === TYPES.RMD).map(x => parseRmd(x.data))[2];
ok(worn.objects.some(o => /^own_/.test(o.name)) && worn.objects.filter(o => !/^own_/.test(o.name)).map(o => o.tris).join() === String(set[2].objects[0].tris), 'the scabbard stays when it is wanted, with the own handles in it');
const bare = a.arc('rom/player/pl023/pl023_wep00_2p.arc').members.filter(x => x.type === TYPES.RMD).map(x => parseRmd(x.data))[2];
ok(bare.objects.every(o => /^own_/.test(o.name)), 'and goes when it is not');
eq([s.bad, s.stolen, s.has('rom/player/pl023/pl023_model_2p.arc'), s.has('rom/player/pl023/pl023_ev_hand_2p.arc')], [[], [], false, false], 'only a weapon: the body is not touched');
const c = await made({ modId: 'warna-test', weapon: { colour: { ...COLOUR, on: true, hue: 0, sat: 1.4, val: 1.2 }, own: null, sheath: false } });
eq([c.bad, c.stolen, [...new Set(c.pkg.manifest.files.filter(f => /_wep/.test(f.path)).flatMap(f => (f.members || []).map(x => x.type)))].length], [[], [], 1], 'a colour for the weapons changes pictures only');

// ------------------------------------------------------------------------------------------------ the partner
eq(new TextDecoder().decode(a.raw('moveset.toml')).split('\n').filter(l => l && !l.startsWith('#')), ['default_ally = 0'], 'the partner');
ok(!s.has('moveset.toml'), 'no partner: no file');
eq([readDraft({ ...draft(), ally: 99 }).ally, readDraft({ ...draft(), ally: ALLIES[3] }).ally], [-1, ALLIES[3]], 'only partners the game itself gives');

// ------------------------------------------------------------------------------------------------ the check page still sees what is wrong
/** package `a` with one thing changed: fn(manifest, files) */
const spoilt = async fn => { const z = { ...a.zip }, m = JSON.parse(strFromU8(z['mod.json'])); await fn(m, z); z['mod.json'] = strToU8(JSON.stringify(m)); return (await verifyPackage(zipSync(z), game)).findings.filter(x => x.level !== 'info').map(x => x.code); };
const whole = async (m, z, name, text) => { const x = m.files.find(y => y.path.endsWith(name)), b = strToU8(text); z[x.payload] = b; x.dst_size = b.length; x.dst_sha1 = await sha1Hex(b); };
eq(await spoilt(() => {}), [], 'unchanged: nothing');
eq(await spoilt((m, z) => whole(m, z, 'moveset.toml', 'default_ally = 0\n[[move]]\nid = 3\n')), ['TAK_DIPERIKSA'], 'a moveset with more in it than the partner is not called checked');
eq(await spoilt((m, z) => whole(m, z, 'moveset.toml', 'default_ally = 200\n')), ['TAK_DIPERIKSA'], 'nor one with a partner there isn\'t');
ok((await spoilt(m => { const x = m.files.find(y => y.path.endsWith('_model_2p.arc')); x.members = x.members.filter(y => !/_BM$/.test(y.member)); })).includes('TEKSTUR_HILANG'), 'a picture that is in neither file is missed');

// ------------------------------------------------------------------------------------------------ too many triangles, a part on top
const f = await made({ modId: 'halus-test', model: file(doll(general, { fine: 4 }), { mode: 'all' }) }), fm = rmdOf(f.arc('rom/player/pl023/pl023_model_2p.arc'), 'pl023_2p');
ok(f.codes.includes('LIGHTER') && tris(fm) <= LIMITS.model.triangles && tris(fm) > LIMITS.model.triangles * 0.9, `far too many triangles are made fewer: ${tris(fm)}`);
eq([f.bad, tris(rmdOf(f.arc('rom/player/pl023/pl023_ev_face_2p.arc'), 'pl023_face_2p')) === zoneTris(fm, 'head')], [[], true], 'also for the scenes');
const head = general.bones.find(b => b.name === 'body_j004').bind, ring = Array.from({ length: 16 }, (_, i) => 2 * Math.PI * i / 16), pos = [0, head[7] + 40, head[11], ...ring.flatMap(t => [30 * Math.cos(t), head[7] + 22, head[11] + 30 * Math.sin(t)])].map(v => v / 100);
const hat = (joint, k = 1) => glb({ nodes: [{ name: joint, translation: [0, 0, 0], children: [1] }, { name: 'topi', mesh: 0 }], meshes: [{ name: 'topi', pos: pos.map(v => v * k), nrm: pos.map((_, i) => +(i % 3 === 1)), uv: pos.filter((_, i) => i % 3 < 2), index: ring.flatMap((_, i) => [0, 1 + (i + 1) % 16, 1 + i]), material: 0 }], textures: [{ name: 'jerami', ...texture(64, 64, u => [200, 170, 90 + 60 * u, 255]) }] });
const h = await made({ modId: 'topi-test', model: file(hat('body_j004'), { mode: 'add' }) }), hm = rmdOf(h.arc('rom/player/pl023/pl023_model_2p.arc'), 'pl023_2p');
eq([h.bad, h.stolen, tris(hm) - ownTris(hm), ownTris(hm)], [[], [], tris(general), 16], 'a hat on top: the general\'s body stays whole');
ok(hm.objects.find(o => /^own_/.test(o.name)).name.startsWith('own_head') && !h.has('rom/player/pl023/pl023_ev_hand_2p.arc') && h.has('rom/player/pl023/pl023_ev_face_2p.arc'), 'it belongs to the head: also on it in the scenes, the hands\' file is left alone');

// ------------------------------------------------------------------------------------------------ the general's own .glb, given back
const texs = new Map(was.members.filter(x => x.type === TYPES.TEX).map(x => { const p = texRGBA(x.data); return [short(x.name), { rgba: p.rgba, w: p.w, h: p.h }]; })), same = exportGlb(general, { name: 'pl023', textures: texs });
const g = await made({ modId: 'sama-test', model: file(same, { mode: 'all' }) });
ok(g.codes.includes('GAME_SHAPE'), 'the general\'s own shape is recognised');
ok(!g.pkg.manifest.files.some(x => (x.members || []).some(y => /_2p_[0-9a-f]{6}\d+_BM$/.test(y.member))), 'his pictures are not packed as own ones');
ok(!a.codes.includes('GAME_SHAPE') && sharedWith(a.own.model, general) < 0.02, 'an own shape is not');

ok([a, s, c, k, f, h, g].every(x => x.pkg.manifest.files.every(y => (y.members || [y]).every(z => !z.src_sha1 || z.src_sha1 !== z.dst_sha1))), 'nothing in any of the packages changes nothing (the library refuses that)');

// ------------------------------------------------------------------------------------------------ files that don't fit
const parsed = b => readOwnModel(b, decode), codes = (own, o) => checkOwnModel(own, general, o).filter(n => n.level !== 'info').map(n => n.code), change = async (b, fn) => { const x = await parsed(b); fn(x); return codes(x); };
eq(await change(dollGlb, x => { for (const p of x.prims) p.joints = null; }), ['NO_BONES', 'NO_PICTURE'], 'not tied to the skeleton');
eq(await change(dollGlb, x => { for (const p of x.prims) p.joints = p.joints.map(n => 'mixamorig_' + n); x.joints = new Map([...x.joints].map(([n, v]) => ['mixamorig_' + n, v])); }), ['OTHER_BONES', 'NO_PICTURE'], 'another skeleton');
eq((await change(dollGlb, x => { const p = x.prims[0]; p.joints = p.joints.map(n => (n === 'body_j000' || n === 'body_j001' ? 'ekor_1' : n)); })).slice(0, 1), ['UNKNOWN_BONES'], 'one bone too many');
eq((await change(dollGlb, x => { x.joints.get('body_j007')[1] += 9; })).slice(0, 1), ['MOVED_BONES'], 'a bone was moved');
eq((await change(dollGlb, x => { x.unit = 1; })).slice(0, 1), ['SIZE'], 'a hundred times too small');
eq((await change(dollGlb, x => { x.unit = 70; })).includes('SIZE_ODD') || (await change(dollGlb, x => { x.unit = 62; })).includes('SIZE_ODD'), true, 'a dwarf: only said');
eq((await change(dollGlb, x => { x.prims[0].uv = null; })).includes('NO_UV'), true, 'a picture that isn\'t laid on');
eq((await change(dollGlb, x => { const p = x.prims[0]; for (let i = 0; i < 14; i++) x.prims.push({ ...p, material: { ...p.material, texture: 50 + i } }); })).includes('MANY_PICTURES'), true, 'more pictures than slow phones like');
eq(await change(dollGlb, x => { x.prims = []; }), ['NO_SHAPE'], 'nothing in it');
eq((await change(dollGlb, x => { x.prims[0].index = new Uint32Array(3 * (LIMITS.most + 1)); })).slice(0, 1), ['TOO_MANY'], 'more than a browser can make fewer');
ok(/topi/.test(checkOwnModel(await parsed(hat('body_j004')), general, { mode: 'all' }).find(n => n.code === 'SIZE').id), 'a hat instead of the body: says what to choose');
const bad = await readOwnModel(dollGlb, async () => { throw new Error('no'); });
ok(codes(bad).includes('BAD_PICTURE'), 'a picture that can\'t be read');
const junk = await readOwn(game, draft({ model: file(new Uint8Array(500).fill(7), { mode: 'all' }) }), decode);
eq(junk.notes.map(n => [n.level, n.code, n.of]), [['stop', 'UNREADABLE', 'model']], 'not a model at all');
ok(checkDraft(draft({ model: file(new Uint8Array(500), { mode: 'all' }) }), null, junk.notes).some(n => n.level === 'stop'), 'and then nothing is saved');
let err = null; try { await buildCharacter(game, draft({ model: file(new Uint8Array(500), { mode: 'all' }) }), { text: pixelText, decode }); } catch (e) { err = e; }
ok(err && /\.glb/.test(err.message), 'not even past the page');
const all = [...a.notes, ...f.notes, ...g.notes, ...h.notes, ...junk.notes, ...checkOwnModel(bad, general, {})];
ok(all.every(n => n.id && n.en && !/\b(TEX|ARC|RMD|mesh|vertex|hash|patch|JSON|joint)\b/i.test(n.id)), 'plain words only');

// ------------------------------------------------------------------------------------------------ the draft
const kept = readDraft({ ...draft(), model: { file: 'a.glb', bright: true, mode: 'add', kept: true }, weapon: { colour: null, own: file(malletGlb), sheath: true } });
eq([kept.model.kept, kept.model.glb, kept.model.mode, kept.weapon.own.glb.length, kept.weapon.sheath], [true, null, 'add', malletGlb.length, true], 'a file kept apart, and one inside the draft');
eq([readDraft({ ...draft(), model: { file: 'a.glb' } }).model, readDraft({ ...draft(), model: undefined, weapon: undefined }).weapon.own], [null, null], 'no file: no model');
const twice = await buildCharacter(game, a.d, { text: pixelText, decode });
ok(Buffer.compare(Buffer.from(twice.manifest.files.map(x => (x.members || []).map(y => JSON.stringify(y)).join()).join()), Buffer.from(a.built.manifest.files.map(x => (x.members || []).map(y => JSON.stringify(y)).join()).join())) === 0, 'made twice: the same content');
await loadSimplifier();
// six generals keep their weapon in the model file: an own one is refused with a sentence, an own body alone is taken
if (existsSync(at('nativeWii/rom/player/pl020/pl020_model.arc'))) {
  const d20 = o => Object.assign(newDraft('t', 20), { costume: 0, name: 'Boneka', author: 'Tes', modId: 'boneka-test', charId: 'boneka' }, { art: { cg: warrior(), face: null, kamon: null }, source: 'Tes', mine: true }, o);
  const kenshin = (await originals(game, d20({}))).model, w = await readOwn(game, d20({ weapon: { colour: null, own: file(malletGlb), sheath: false } }), decode), b = await readOwn(game, d20({ model: file(doll(kenshin), { mode: 'all' }) }), decode);
  eq([w.weapon, w.notes.map(n => n.level + ' ' + n.code)], [null, ['stop NO_WEAPON']], 'no own weapon for a general whose weapon is in his model file');
  const not = []; for (let b = 0; b < 30; b++) if (!(await originals(game, { ...newDraft('t', b), costume: 0 })).weapon) not.push(b);
  eq(not, [3, 10, 12, 20, 21, 24, 25, 26, 27, 29], 'whose weapon can\'t be replaced: in the model file, or worn and not held');
  ok(b.model && !b.notes.some(n => n.level === 'stop'), 'an own body for him is taken');
} else console.log('general 20 is not here: 2 checks left out');
console.log(`${checks - fails}/${checks} checks passed`);
process.exit(fails ? 1 : 0);
