// Which generals can a player make his character from? Makes, for a general and a costume, the characters of the page and puts
// each through the check of players' characters (check_player.mjs, without its search of the whole disc):
//   colours   every part, the weapon, the effects in another colour; the skills on other buttons where they can be mixed; own pictures
//   body      an own body, an own weapon (test shapes drawn by ownmodel.mjs) and own pictures
// and counts what the general has for the page: parts to colour, weapon files, effects, single skills.
//   node tools/modstudio/check_bases.mjs <extracted disc>/files [--bases 0-29] [--costumes 0,1] [--out DIR (keeps the packages)] [--json]
// Offline only: how a character looks in the game is another matter, and the page offers a general only after that was seen.
import { writeFileSync, mkdirSync, existsSync } from 'node:fs';
import path from 'node:path';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { parseRmd } from '../../docs/modstudio/js/rmd.js';
import { decodePng } from '../../docs/modstudio/js/gltf.js';
import { BASES } from '../../docs/modstudio/js/roster.js';
import { newDraft, buildCharacter, readOwn, originals, colourParts, modelPath, modelMember, weaponPath, weaponPictures, COLOUR, WEAPONS } from '../../docs/modstudio/js/charcore.js';
import { FX_COLOUR, FX_GROUPS, effectsOf } from '../../docs/modstudio/js/charfx.js';
import { canMix, MOVES } from '../../docs/modstudio/js/moves.js';
import { discOf, checkPlayer } from './check_player.mjs';
import { doll, mallet } from './ownmodel.mjs';
import { pixelText, warrior, crest } from './pixelart.mjs';

const args = process.argv.slice(2), root = args[0], opt = (k, v) => { const i = args.indexOf(k); return i < 0 ? v : args[i + 1]; }, json = args.includes('--json');
if (!root || !existsSync(path.join(root, 'nativeWii', 'rom'))) { console.error('node check_bases.mjs <extracted disc>/files [--bases 0-29] [--costumes 0,1] [--out DIR] [--json]'); process.exit(2); }
const range = t => t.split(',').flatMap(x => { const [a, b] = x.split('-').map(Number); return Array.from({ length: (b ?? a) - a + 1 }, (_, i) => a + i); });
const { game } = discOf(root), decode = async b => decodePng(b), out = opt('--out', null), on = hue => ({ ...COLOUR, on: true, hue, val: 1.3 }), rows = [];
if (out) mkdirSync(out, { recursive: true });
const art = { cg: warrior(), face: null, kamon: crest() };

for (const base of range(opt('--bases', '0-29'))) for (const costume of range(opt('--costumes', '0,1'))) {
  const row = { base, name: BASES[base].name, costume: costume + 1, faults: [], notes: [] }, id = `uji-b${base}-${costume}`, rel = p => 'nativeWii/' + p;
  const draft = (k, o) => Object.assign(newDraft('t', base), { costume, name: 'Uji Basis', author: 'Uji', modId: `${id}${k}`, charId: 'uji', art, source: 'Bentuk uji', mine: true }, o);
  try {
    const d0 = draft('a', {}), body = await game.read(rel(modelPath(d0)));
    if (!body || !Arc.parse(body).get(modelMember(d0), TYPES.RMD)) { row.none = true; rows.push(row); if (!json) console.log(`-     ${String(base).padStart(2)} ${row.name}: has no costume ${row.costume}`); continue; }
    const arc = Arc.parse(body), parts = [...colourParts(arc, base)], E = await effectsOf(game, base), model = parseRmd(arc.get(modelMember(d0), TYPES.RMD).data);
    row.parts = parts.map(([p, n]) => `${p} ${n.length}`).join(', ');
    row.triangles = model.objects.reduce((n, o) => n + o.tris, 0); row.bones = model.bones.length;
    row.weapons = 0; for (let k = 0; k < WEAPONS; k++) { const b = await game.read(rel(weaponPath(d0, k))); if (b && Arc.parse(b).members.some(m => m.type === TYPES.RMD)) row.weapons++; }
    const wep = await game.read(rel(weaponPath(d0, 0))); row.weaponColour = !!wep && weaponPictures(Arc.parse(wep)).length > 0;
    row.effects = FX_GROUPS.map(g => E.calls[g].length).join('/'); row.trail = E.list.some(e => e.trail); row.mix = canMix(base);
    const colours = draft('a', { colours: Object.fromEntries(parts.map(([p], i) => [p, on(200 + 40 * i)])), weapon: { colour: on(100), own: null, sheath: false }, fx: { all: { ...FX_COLOUR, on: true, hue: 120 } },
      moves: canMix(base) ? { skills: { b: ['lb', 'ab'], bb: ['ab'], lb: ['b'], ab: ['bb'] }, chain: Math.min(4, MOVES[base].chain), finish: 'b' } : null });
    // the test weapon as long as his own, the test body on his bones
    const orig = await originals(game, d0), long = m => { const at = [0, 1, 2].map(k => { let lo = 1e9, hi = -1e9; for (const o of m.objects) for (let i = k; i < o.geometry.pos.length; i += 3) { lo = Math.min(lo, o.geometry.pos[i]); hi = Math.max(hi, o.geometry.pos[i]); } return hi - lo; }); return Math.max(...at); };
    const mine = draft('b', orig.weapon ? { weapon: { colour: null, own: { file: 'palu.glb', bright: false, glb: mallet({ size: Math.max(1, long(orig.weapon) * 0.8 / 105) }) }, sheath: false } } : {});
    if (!orig.weapon) row.notes.push('his weapon is in his model file or worn: no own one');
    try { mine.model = { file: 'boneka.glb', mode: 'all', bright: false, glb: doll(orig.model) }; } catch (e) { row.notes.push(`no own body tried: the test shape needs another skeleton (${e.message})`); }
    for (const [what, d] of [['colours', colours], ['body', mine]]) {
      if (what === 'body' && !mine.model && !orig.weapon) continue;
      try {
        const own = await readOwn(game, d, decode), stop = own.notes.filter(n => n.level === 'stop');
        if (stop.length) { row.faults.push(`${what}: ${stop.map(n => n.code + ' ' + n.en).join('; ')}`); continue; }
        row.notes.push(...own.notes.filter(n => n.level === 'warn').map(n => `${what}: ${n.code}`));
        const r = await buildCharacter(game, d, { text: pixelText, decode }), v = await checkPlayer(r.bytes, game, { quick: true });
        row[what] = { kb: Math.round(r.bytes.length / 1024), files: r.manifest.files.length, changed: r.changed.length };
        if (out) writeFileSync(path.join(out, `${id}${what[0]}.sb3umod`), r.bytes);
        for (const l of v.lines) if (l.state !== 'ok' && l.rule !== 'game') row.faults.push(`${what}: ${l.rule}: ${l.text}`);
      } catch (e) { row.faults.push(`${what}: ${e.message}`); }
    }
  } catch (e) { row.faults.push(e.message); }
  rows.push(row);
  if (!json) console.log(`${row.faults.length ? 'FAULT' : 'ok   '} ${String(base).padStart(2)} ${row.name}, costume ${row.costume}: colours ${row.parts}; ${row.weapons} weapon files${row.weaponColour ? '' : ' (no colour)'}; effects ${row.effects}; skills ${row.mix ? 'can be mixed' : '-'}${row.colours ? `; ${row.colours.kb} KB` : ''}${row.body ? `, own body ${row.body.kb} KB` : ''}${[...row.faults, ...new Set(row.notes)].map(x => '\n        ' + x.slice(0, 300)).join('')}`);
}
if (json) console.log(JSON.stringify(rows));
else console.log(`${rows.filter(r => !r.none && !r.faults.length).length}/${rows.filter(r => !r.none).length} without a fault, ${rows.filter(r => r.none).length} don't exist`);
process.exitCode = rows.some(r => r.faults.length) ? 1 : 0;
