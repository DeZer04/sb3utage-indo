// The check of players' characters (check_player.mjs): right ones pass, damaged and altered ones don't, and what could not be
// looked at never counts as right.
//   node tools/modstudio/test_check_player.mjs <extracted disc files/ root>      reads generals 0, 1 and 23; writes a temporary folder
import { readFileSync, writeFileSync, mkdtempSync, rmSync, existsSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { tmpdir } from 'node:os';
import { fileURLToPath } from 'node:url';
import path from 'node:path';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { parseRmd } from '../../docs/modstudio/js/rmd.js';
import { texRGBA } from '../../docs/modstudio/js/tex.js';
import { exportGlb, decodePng } from '../../docs/modstudio/js/gltf.js';
import { sha1Hex } from '../../docs/modstudio/js/bin.js';
import { unzipSync, zipSync, strFromU8, strToU8 } from '../../docs/modstudio/vendor/fflate-0.8.2/fflate.esm.js';
import { newDraft, buildCharacter, COLOUR } from '../../docs/modstudio/js/charcore.js';
import { FX_COLOUR } from '../../docs/modstudio/js/charfx.js';
import { checkPlayer, discOf, worst, MOST } from './check_player.mjs';
import { doll, mallet } from './ownmodel.mjs';
import { pixelText, warrior, crest } from './pixelart.mjs';

const root = process.argv[2];
if (!root || !existsSync(path.join(root, 'nativeWii', 'rom'))) { console.log('node test_check_player.mjs <extracted disc files/ root>'); process.exit(2); }
let n = 0, bad = 0;
const ok = (c, what) => { n++; if (!c) { bad++; console.log('FAIL ' + what); } };
const { game, discArcs } = discOf(root), D = 'nativeWii/rom/player/pl023/';
// the search needs only a few files here; the whole disc is the tool's own business
const few = async () => (await discArcs()).filter(p => /\/player\/pl0(00|01|23)\//.test(p));
const decode = async b => decodePng(b), file = (glb, more = {}) => ({ file: 'tes.glb', bright: false, glb, ...more });
const make = async o => (await buildCharacter(game, Object.assign(newDraft('t'), { name: 'Boneka', author: 'Rin', army: 'Kayu', modId: 'boneka-ab12', charId: 'boneka', art: { cg: warrior(), face: null, kamon: crest() }, source: 'Gambar sendiri', mine: true }, o), { text: pixelText, decode })).bytes;
const ask = (bytes, o = {}) => checkPlayer(bytes, game, { discArcs: few, ...o }), says = r => r.lines.filter(l => l.state !== 'ok').map(l => `${l.rule}: ${l.text}`).join(' | ');
const right = async (what, bytes) => { const r = await ask(bytes); ok(r.result === 0, `${what}: ${says(r)}`); return r; };
const wrong = async (what, bytes, re, rule) => { const r = await ask(bytes); ok(r.result === 1 && r.lines.some(l => l.state === 'fault' && (!rule || l.rule === rule) && re.test(l.text)), `${what}: ${r.result} ${says(r)}`); };
/** a package with something changed by hand */
const alter = (bytes, f) => { const z = { ...unzipSync(bytes) }, m = JSON.parse(strFromU8(z['mod.json'])); f(m, z); z['mod.json'] = strToU8(JSON.stringify(m)); return zipSync(z); };
const on = (hue, more) => ({ ...COLOUR, on: true, hue, ...more }), was = Arc.parse(await game.read(D + 'pl023_model_2p.arc')), general = parseRmd(was.get('model\\game\\pl023\\pl023_2p', TYPES.RMD).data);

// ---- what the page makes
const plain = await make({ nameJa: 'RIN', colours: { body: on(190, { val: 2.4 }) } }), r = await right('colours, a Japanese name', plain);
ok(r.tags && /^r[0-9a-z]{4}$/.test(r.tags.name) && /^[0-9a-f]{10}$/.test(r.tags.picture) && r.tags.record === 'boneka-ab12/boneka', 'its tags are named: ' + JSON.stringify(r.tags));
const full = await make({ model: file(doll(general), { mode: 'all' }), weapon: { colour: null, own: file(mallet()), sheath: true }, ally: 0,
  moves: { skills: { b: ['ab', 'lb'], bb: ['bb'], lb: ['lb'], ab: ['b'] }, chain: 4, finish: 'bb' }, fx: { all: { ...FX_COLOUR, on: true, hue: 0 }, from: { skill: 1 } } });
await right('own model, own weapon with the scabbard, a partner, mixed skills, another general\'s effects', full);
await right('an own hat on top of his body', await make({ model: file(doll(general), { mode: 'add' }) }));

// ---- what could not be looked at is never right
const without = await checkPlayer(plain, null);
ok(without.result === 2, 'without the disc: ' + says(without));
ok((await ask(plain, { quick: true })).result === 2, 'without the search of the disc');
const other = Object.create(game); other.read = async p => { const b = await game.read(p); if (p !== D + 'pl023_model_2p.arc') return b; const a = Arc.parse(b), t = a.members.find(x => x.type === TYPES.TEX && /body/.test(x.name)), d = t.data.slice(); d[d.length - 1] ^= 1; t.setData(d); return a.build(); };
const elsewhere = await checkPlayer(plain, other, { discArcs: few });
ok(elsewhere.result === 2 && /another one/.test(says(elsewhere)), 'another disc than the package was made from: ' + says(elsewhere));
ok((await checkPlayer(plain, Object.assign(Object.create(game), { read: async () => null }), { discArcs: few })).result === 2, 'an empty game folder');
ok(worst([0, 2]) === 2 && worst([2, 1]) === 1 && worst([0, 0]) === 0 && worst([]) === 2, 'several at once: the worst counts, nothing at all is not right');

// ---- the entry
const azai = m => { for (const f of m.files) f.path = f.path.replace(`/${m.id}/`, '/azai/'); m.id = 'azai'; };
await wrong('no package', new Uint8Array(500), /zip/, 'entry');
await wrong('one of the project\'s ids', alter(plain, azai), /project's own/, 'entry');
await wrong('former ids', alter(plain, m => { m.former_ids = ['someone']; m.format_version = 3; }), /save record/, 'entry');
await wrong('an unknown word', alter(plain, m => { m.textures_base = 'jp'; }), /textures_base/, 'entry');
await wrong('an unknown word in the character', alter(plain, m => { m.characters[0].element = 'fire'; }), /element/, 'entry');
await wrong('without own names', alter(plain, m => { delete m.characters[0].own_names; }), /own_names/, 'entry');
await wrong('it shuts another mod out', alter(plain, m => { m.conflicts = ['full-id']; }), /shuts none out/, 'entry');
await wrong('two characters', alter(plain, m => { m.characters.push({ ...m.characters[0], id: 'dua' }); }), /./, 'entry');
await wrong('a file nothing uses', alter(plain, (m, z) => { z['readme.bin'] = new Uint8Array(10); }), /nothing uses/, 'entry');
await wrong('too big', alter(plain, (m, z) => { const b = new Uint8Array(MOST.package + 10); for (let i = 0; i < b.length; i += 65536) crypto.getRandomValues(b.subarray(i, Math.min(b.length, i + 65536))); z['x.bin'] = b; }), /at most/, 'entry');
await wrong('a file of the general himself', alter(plain, m => { const f = m.files.find(x => x.from); f.path = f.from; delete f.from; }), /doesn't write this file/, 'entry');
await wrong('another file of the character', alter(plain, m => { const f = m.files.find(x => x.from); f.path = f.path.replace('_model_2p', '_id'); f.from = f.from.replace('_model_2p', '_id'); }), /doesn't write this file/, 'entry');
await wrong('from another general', alter(plain, m => { m.files.find(x => x.from).from = 'nativeWii/rom/player/pl000/pl000_model_2p.arc'; }), /not made as the page/, 'entry');
await wrong('something is taken away', alter(plain, m => { const f = m.files.find(x => x.from), t = was.members.find(x => x.type === TYPES.TEX); f.members.push({ member: t.name + 'x', type: '241f5deb', op: 'remove', src_size: 1, src_sha1: '0'.repeat(40) }); }), /takes/, 'entry');
await wrong('a piece that changes nothing', alter(plain, m => { const o = m.files.find(x => x.from).members.find(y => y.op === 'patch'); o.dst_sha1 = o.src_sha1; o.dst_size = o.src_size; }), /changes nothing/, 'entry');
await wrong('a piece of something else than effects', alter(full, m => { m.files.find(x => x.path.endsWith('_def.arc')).members.find(o => o.copy).copy.path = D + 'pl023_model.arc'; }), /only effects/, 'entry');
const toml = (b, f) => { const z0 = alter(b, () => {}); return alter(z0, (m, z) => { const x = m.files.find(y => y.path.endsWith('moveset.toml')), d = strToU8(f(strFromU8(z[x.payload]))); z[x.payload] = d; x.dst_size = d.length; }); };
await wrong('a moveset with more in it', toml(full, t => t + '\n[item]\nname = "x"\n'), /not what the page writes/, 'entry');
await wrong('another number in the moveset', toml(full, t => t.replace('lv = [0, 10, 0]', 'lv = [0, 0, 0]')), /not what the page writes/, 'entry');

// ---- the pieces
await wrong('a damaged difference', alter(plain, (m, z) => { const k = Object.keys(z).find(x => x.endsWith('.vcdiff')), b = z[k].slice(); b[b.length >> 1] ^= 255; z[k] = b; }), /./);
/** a new picture put into the character's model file */
const smuggle = async (bytes, data, name) => { const sha = await sha1Hex(data); return alter(bytes, (m, z) => { z['payload/90.bin'] = data; m.files.find(x => x.path.endsWith('_model_2p.arc')).members.push({ member: name, type: '241f5deb', op: 'add', flags: 2, dst_size: data.length, dst_sha1: sha, payload: 'payload/90.bin' }); }); };
const tag = r.tags.picture.slice(0, 6), foreign = Arc.parse(await game.read('nativeWii/rom/player/pl000/pl000_model.arc')).members.find(x => x.type === TYPES.TEX).data;
await wrong('a picture of another general under an own name', await smuggle(plain, foreign, `model\\game\\pl023\\pl023_2p_${tag}7_BM`), /under another name: .*pl000/, 'game');
await wrong('a picture under somebody else\'s tag', await smuggle(plain, foreign, 'model\\game\\pl023\\pl023_2p_00000a7_BM'), /tag/, 'entry');
await wrong('a picture without a tag', await smuggle(plain, foreign, 'model\\game\\pl023\\pl023_new_BM'), /only own pictures/, 'entry');
const texs = new Map(was.members.filter(x => x.type === TYPES.TEX).map(x => { const p = texRGBA(x.data); return [x.name.split('\\').pop(), { rgba: p.rgba, w: p.w, h: p.h }]; }));
await wrong('the general\'s body called an own model', await make({ model: file(exportGlb(general, { name: 'pl023', textures: texs }), { mode: 'all' }) }), /own shape/, 'shape');

// ---- the command
const tmp = mkdtempSync(path.join(tmpdir(), 'sb3u-player-')), tool = fileURLToPath(new URL('./check_player.mjs', import.meta.url)), p1 = path.join(tmp, 'a.sb3umod'), p2 = path.join(tmp, 'b.sb3umod');
const run = (...a) => { try { return [0, execFileSync(process.execPath, [tool, ...a], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] })]; } catch (e) { return [e.status, e.stdout]; } };
writeFileSync(p1, plain); writeFileSync(p2, alter(plain, azai));
const answers = [run('--game', root, p1), run(p1), run('--game', root, '--quick', p2), run(path.join(tmp, 'none.sb3umod')), run()];
ok(answers.map(a => a[0]).join() === '0,2,1,2,2', 'the exit codes: ' + answers.map(a => a[0]).join());
ok(/PLAYER'S CHARACTER a\.sb3umod: RIGHT/.test(answers[0][1]) && /COULD NOT BE CHECKED/.test(answers[1][1]) && /FAULT/.test(answers[2][1]), 'and the last line says it');
rmSync(tmp, { recursive: true, force: true });
console.log(`${n - bad}/${n} right`);
process.exit(bad ? 1 : 0);
