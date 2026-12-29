// The character creator without a browser (docs/modstudio/js/charcore.js): one general of the player's own disc -> a new
// character with its own name, colours, pictures and strength as an unsigned .sb3umod. Reads the disc folder, never writes it.
//   node tools/modstudio/charcreator.mjs --game <extracted disc>/files --out char.sb3umod --name "Kaze Rin" --author Me
//     [--base 23] [--costume 2] [--army "KAZE"] [--ja 名前] [--colour body=190,1.1,2.4] [--colour coat=32,1.2,2.2]   hue 0..360, colour, light
//     [--picture 512x512.png] [--face 72x72.png] [--crest 256x256.png] [--face-at x,y,size]   without them: a drawn warrior and crest
//     [--model own.glb] [--model-add]  an own 3D model on the general's skeleton: instead of his body, or on top of it (PNG pictures)
//     [--weapon own.glb] [--weapon-colour hue,colour,light] [--sheath]    an own weapon for all seven; the weapons' colour
//     [--bright]                       show the own model's and weapon's pictures twice as bright
//     [--source "where they come from"] [--mine]   needed with an own picture, crest, model or weapon: --mine = you may use them
//     [--ally N]                       the partner who comes along (a general's number)
//     [--skill bb=ab] [--skill lb=b,ab]   the general's skills (b bb lb ab) on other buttons; two or three different ones = pressed again and again
//     [--combo 4] [--combo 4,lb]       how many blows the square combo has, and the skill that ends it
//     [--effect all=200] [--effect skill=0,1.2,1]   hue, colour, light of the effects: all square skill ougi basara; =off as in the game;
//                                      skill=pl5: the effects of general 5 there, in the game's colours
//     [--health weak|normal|strong] [--attack ..] [--defense ..]
//     [--mod-id id] [--char-id id]     the ids name the character's save record: keep them for a new version; 21 letters together
//     [--simple]                       without own names: laid over the general's files, never beside him in one battle
//     [--sheet dir]                    the pictures as PNG, to look at
import { readFileSync, writeFileSync, existsSync, statSync, mkdirSync, readdirSync } from 'node:fs';
import path from 'node:path';
import { MapGame } from '../../docs/modstudio/js/game.js';
import { sha256Hex } from '../../docs/modstudio/js/bin.js';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { texRGBA } from '../../docs/modstudio/js/tex.js';
import { encodePng, decodePng } from '../../docs/modstudio/js/gltf.js';
import { BASES, SIZES } from '../../docs/modstudio/js/roster.js';
import { newDraft, buildCharacter, colourParts, makePictures, strengthOf, COLOUR, ALLIES } from '../../docs/modstudio/js/charcore.js';
import { canMix, canCombo, plainMoves, readMoves, movesInWords, MOVES, SKILLS } from '../../docs/modstudio/js/moves.js';
import { FX_COLOUR, FX_GROUPS, fxColour } from '../../docs/modstudio/js/charfx.js';
import { pixelText, warrior, crest } from './pixelart.mjs';

const args = process.argv.slice(2);
const all = k => args.flatMap((a, i) => (a === '--' + k ? [args[i + 1]] : [])), opt = (k, d = '') => all(k).pop() ?? d, flag = k => args.includes('--' + k);
const stop = m => { console.error(m); process.exit(2); };
const root = opt('game'), out = opt('out');
if (!root || !out) stop('Usage: node tools/modstudio/charcreator.mjs --game <extracted disc>/files --out <name>.sb3umod --name <name> --author <you>');
if (!existsSync(path.join(root, 'nativeWii', 'rom'))) stop(`${root}: no nativeWii/rom here`);
const at = p => path.join(root, ...p.split('/'));

const d = newDraft('cli', +opt('base', '23'));
if (!BASES[d.base]) stop('--base: 0 to 29');
Object.assign(d, { costume: +opt('costume', '2') - 1, name: opt('name'), nameJa: opt('ja'), army: opt('army'), author: opt('author'), modId: opt('mod-id'), charId: opt('char-id'),
  version: opt('version', '1.0'), ownNames: !flag('simple') });
for (const k of ['health', 'attack', 'defense']) if (opt(k)) { if (!['weak', 'normal', 'strong'].includes(opt(k))) stop(`--${k}: weak, normal or strong`); d.strength[k] = opt(k); }
for (const c of all('colour')) {
  const m = /^(\w+)=([\d.]+)(?:,([\d.]+))?(?:,([\d.]+))?$/.exec(c || '');
  if (!m) stop('--colour part=hue,colour,light');
  d.colours[m[1]] = { ...COLOUR, on: true, hue: +m[2] % 360, sat: +(m[3] || 1), val: +(m[4] || 1), keepSkin: true };
}
const glb = k => (opt(k) ? { file: path.basename(opt(k)), glb: new Uint8Array(readFileSync(opt(k))), bright: flag('bright') } : null);
d.model = glb('model');
if (d.model) d.model.mode = flag('model-add') ? 'add' : 'all';
d.weapon.own = glb('weapon'); d.weapon.sheath = flag('sheath');
if (opt('weapon-colour')) { const [h, c = 1, l = 1] = opt('weapon-colour').split(',').map(Number); d.weapon.colour = { ...COLOUR, on: true, hue: h % 360, sat: c, val: l, keepSkin: false }; }
if (opt('ally')) { d.ally = +opt('ally'); if (!ALLIES.includes(d.ally) || d.ally === d.base) stop(`--ally: one of ${ALLIES.filter(a => a !== d.base).map(a => `${a} (${BASES[a].name})`).join(', ')}`); }
if (all('skill').length || opt('combo')) {
  if (!canMix(d.base)) stop(`--skill, --combo: not for ${BASES[d.base].name} yet`);
  const m = plainMoves(d.base);
  for (const x of all('skill')) { const [k, v = ''] = (x || '').split('='); if (!SKILLS.includes(k)) stop('--skill: b, bb, lb or ab = one to three of them'); m.skills[k] = v.split(','); }
  if (opt('combo') && !canCombo(d.base)) stop(`--combo: not for ${BASES[d.base].name}, he changes his own while he fights`);
  if (opt('combo')) { const [n, f] = opt('combo').split(','); m.chain = +n; m.finish = f || null; }
  if (JSON.stringify(readMoves(m, d.base)) !== JSON.stringify(m)) stop(`--skill: b, bb, lb or ab = one to three of them; --combo: 1 to ${MOVES[d.base].chain}, then one of them`);
  d.moves = m;
}
for (const x of all('effect')) {
  const m = /^(all|square|skill|ougi|basara)=(?:(off)|pl(\d+)|([\d.]+)(?:,([\d.]+))?(?:,([\d.]+))?)$/.exec(x || '');
  if (!m || (m[3] && (m[1] === 'all' || !BASES[+m[3]]))) stop('--effect all|square|skill|ougi|basara = hue,colour,light or off or plN (not for all)');
  d.fx = d.fx || {};
  if (m[3]) d.fx.from = { ...d.fx.from, [m[1]]: +m[3] };
  else d.fx[m[1]] = { ...FX_COLOUR, on: !m[2], hue: +(m[4] || 0) % 360, sat: +(m[5] || 1), val: +(m[6] || 1) };
}
const decode = (b, mime) => { if (mime !== 'image/png') throw new Error('PNG only here'); return decodePng(b); };
const png = (k, part) => {
  if (!opt(k)) return null;
  const p = decodePng(new Uint8Array(readFileSync(opt(k)))), [w, h] = SIZES[part];
  if (p.w !== w || p.h !== h) stop(`--${k}: ${p.w}x${p.h}, must be ${w}x${h}`);
  return { rgba: p.rgba, w, h };
};
const rgb = (hue, v) => [0, 1, 2].map(i => Math.round(v * (0.35 + 0.65 * (0.5 + 0.5 * Math.cos(2 * Math.PI * (hue / 360 - i / 3))))));
const hues = Object.values(d.colours).map(c => c.hue);
d.art.cg = png('picture', 'cg') || warrior(rgb(hues[0] ?? 185, 150), rgb(hues[1] ?? 35, 225));
d.art.face = png('face', 'face'); d.art.kamon = png('crest', 'kamon') || crest();
// what this tool draws itself needs no answer
const brought = ['picture', 'face', 'crest', 'model', 'weapon'].some(k => opt(k));
d.source = opt('source', brought ? '' : 'tools/modstudio/pixelart.mjs'); d.mine = flag('mine') || !brought;
if (opt('face-at')) { const [x, y, s] = opt('face-at').split(',').map(Number); d.faceBox = { x, y, s }; }

// only the folders the tool needs are listed; a file is read when it is asked for
const paths = [...new Set([d.base, ...Object.values((d.fx && d.fx.from) || {})])].map(b => `rom/player/pl${String(b).padStart(3, '0')}`).concat([ 'rom/jpn/result', 'rom/jpn/id', 'rom/jpn/pause', 'rom/jpn/common/pl_face', 'rom/quest/id'])
  .flatMap(p => (existsSync(at('nativeWii/' + p)) ? readdirSync(at('nativeWii/' + p)).filter(n => n.endsWith('.arc')).map(n => `nativeWii/${p}/${n}`) : []));
const game = new MapGame(async p => (existsSync(at(p)) && statSync(at(p)).isFile() ? new Uint8Array(readFileSync(at(p))) : null), paths);

const known = colourParts(Arc.parse(await game.read(`nativeWii/rom/player/pl${String(d.base).padStart(3, '0')}/pl${String(d.base).padStart(3, '0')}_model${d.costume ? '_2p' : ''}.arc`)), d.base);
for (const p of Object.keys(d.colours)) if (!known.has(p)) stop(`--colour ${p}: this general has ${[...known.keys()].join(', ')}`);
let r;
try { r = await buildCharacter(game, d, { text: pixelText, decode }); } catch (e) { stop(e.message); }
mkdirSync(path.dirname(path.resolve(out)), { recursive: true });
writeFileSync(out, r.bytes);
console.log(`${path.resolve(out)}\n  ${r.bytes.length} bytes, sha256 ${await sha256Hex(r.bytes)}`);
console.log(`  ${d.modId}/${d.charId}: "${d.name}" from ${BASES[d.base].name}, costume ${d.costume + 1}, ${d.ownNames ? 'own names' : 'laid over'}`);
const s = strengthOf(r.info, d);
console.log(`  general: health ${r.info.hp}, attack ${r.info.attack}, defense ${r.info.defense}; shown: ${s.stats ? JSON.stringify(s.stats) : 'the same'}; weapons ${r.info.weapons.join(' ')} -> ${s.weapon_attack ? s.weapon_attack.join(' ') : 'the same'}`);
if (r.put) console.log(`  own model: ${r.put.triangles} triangles (the file has ${r.put.before}), ${r.put.draws} drawn parts, ${r.put.looks.looks.filter(l => l.tex).length} pictures${r.put.smaller ? ', made smaller' : ''}`);
if (d.ally >= 0) console.log(`  partner: ${BASES[d.ally].name}`);
if (d.fx) console.log(`  effects: ${FX_GROUPS.map(g => { const c = fxColour(d.fx, g), o = (d.fx.from || {})[g]; return `${g} ${o !== undefined ? 'of ' + BASES[o].name : c ? c.hue : 'as in the game'}`; }).join(', ')}`);
if (d.moves) console.log(`  moves: ${movesInWords(d.moves, d.base).join('; ') || 'the same'}`);
console.log(`  changed game members (differences only): ${r.changed.length ? r.changed.join(', ') : 'none'}`);
for (const n of r.notes) console.log(`  ${n.level.toUpperCase()} ${n.code}: ${n.en}`);

if (opt('sheet')) {
  mkdirSync(opt('sheet'), { recursive: true });
  for (const [k, p] of Object.entries(makePictures(d, pixelText))) if (p) writeFileSync(path.join(opt('sheet'), k + '.png'), encodePng(p.rgba, p.w, p.h));
  for (const [p, data] of r.files) if (p.includes('/rom/player/')) for (const m of Arc.parse(data).members) {
    if (m.type !== TYPES.TEX || !m.name.endsWith('_BM')) continue;
    const t = texRGBA(m.data);
    writeFileSync(path.join(opt('sheet'), m.name.split('\\').pop() + '.png'), encodePng(t.rgba, t.w, t.h));
  }
}
