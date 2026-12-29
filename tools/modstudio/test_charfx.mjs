// The effects of a made character (docs/modstudio/js/charfx.js): sorted by move, coloured, taken from another general.
//   node tools/modstudio/test_charfx.mjs <extracted disc>/files [--py path/to/sb3umod.py]     --py: the reference applies them too
import { readFileSync, writeFileSync, existsSync, statSync, mkdtempSync, rmSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { MapGame } from '../../docs/modstudio/js/game.js';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { equalBytes, hex8 } from '../../docs/modstudio/js/bin.js';
import { readEfl, readEco, readMef, ecoOf, mefOf, colourAt, rgb2hsl, setMasks } from '../../docs/modstudio/js/fx.js';
import { effectsOf, effectFile, paintEffect, onlyColours, fxColour, anyFx, readFx, dressEffects, FX_COLOUR, FX_GROUPS } from '../../docs/modstudio/js/charfx.js';
import { newDraft, buildCharacter, checkBuilt, readDraft } from '../../docs/modstudio/js/charcore.js';
import { readPackage } from '../../docs/modstudio/js/sb3umod.js';
import { verifyPackage } from '../../docs/modstudio/js/verify.js';
import { warrior, pixelText } from './pixelart.mjs';

const root = process.argv[2], py = process.argv.includes('--py') ? process.argv[process.argv.indexOf('--py') + 1] : null;
let n = 0, bad = 0;
const ok = (c, what) => { n++; if (!c) { bad++; console.log('FAIL ' + what); } }, eq = (a, b, what) => ok(JSON.stringify(a) === JSON.stringify(b), `${what}\n   is     ${JSON.stringify(a)}\n   wanted ${JSON.stringify(b)}`);
const at = p => path.join(root, ...p.split('/')), pl = b => 'pl' + String(b).padStart(3, '0');
const { readdirSync } = await import('node:fs');
const paths = ['rom/player/pl023', 'rom/player/pl005', 'rom/jpn/result', 'rom/jpn/id', 'rom/jpn/pause', 'rom/jpn/common/pl_face', 'rom/quest/id'].flatMap(p => (existsSync(at('nativeWii/' + p)) ? readdirSync(at('nativeWii/' + p)).filter(f => f.endsWith('.arc')).map(f => `nativeWii/${p}/${f}`) : []));
const game = new MapGame(async p => (existsSync(at(p)) && statSync(at(p)).isFile() ? new Uint8Array(readFileSync(at(p))) : null), paths);
const defOf = async b => Arc.parse(await game.read('nativeWii/' + effectFile(b)));
const B = 23, E = await effectsOf(game, B), by = k => E.list.find(e => e.path.endsWith('_' + k));

// sorted by what starts them
eq(['100', '901', '902', '400', '903', '600', '900', '905'].map(k => by(k).group), ['square', 'skill', 'skill', 'skill', 'ougi', 'ougi', 'basara', 'basara'], 'each effect belongs to the moves that start it most');
eq([by('000').group, by('000').trail, by('100').trail], ['square', true, false], 'the weapon\'s trail goes with the square combo: his first blows show nothing else');
eq(by('006').group, null, 'an effect the game\'s code starts is in no group');
eq(FX_GROUPS.map(g => E.calls[g].length), [8, 25, 22, 3], 'the calls of each kind of move');
ok(E === await effectsOf(game, B), 'read once');
// colours
const c = { ...FX_COLOUR, on: true, hue: 0 }, def = await defOf(B);
let words = 0, off = 0;
for (const e of E.list) {
  const was = def.get(e.path, TYPES.EFL).data, now = paintEffect(was, c), a = readEfl(was), b = readEfl(now);
  ok(onlyColours(now, was) && now.length === was.length, e.path + ': only colours');
  b.els.forEach((x, i) => { if (x.sub) return; for (const o of x.colours) { const [h, s, l] = rgb2hsl(...colourAt(now, o)); if (s < 0.1 || l < 0.05) continue; words++; if (Math.min(h, 360 - h) > 6) off++; } });
  ok(b.els.every((x, i) => x.mask === a.els[i].mask && x.tex === a.els[i].tex && x.size === a.els[i].size), e.path + ': same layers');
}
ok(words > 300 && off < words * 0.02, `the light is red now (${off} of ${words} colours are not)`);
const w0 = def.get(by('100').path, TYPES.EFL).data, spoilt = w0.slice(); spoilt[0x24] ^= 1;
ok(!onlyColours(spoilt, w0) && !onlyColours(w0.subarray(0, w0.length - 16), w0) && !onlyColours(setMasks(w0, new Map([[0, 0]])), w0) && onlyColours(w0, w0), 'any other change is seen');
// the choice
const f = readFx({ all: { on: true, hue: 370, sat: 9, val: 0 }, skill: { on: false, hue: 5 }, from: { ougi: 5, basara: 99, x: 1 } });
eq([f.all, f.from], [{ on: true, hue: 10, sat: 2, val: 0.2, white: true }, { ougi: 5 }], 'an odd choice is put right');
eq([fxColour(f, 'square').hue, fxColour(f, 'skill'), fxColour(f, 'ougi'), fxColour(f, null).hue], [10, null, null, 10], 'all, but off for one, and another general\'s stays as it is');
ok(!anyFx(null) && !anyFx({ all: { on: false } }) && anyFx({ from: { skill: 5 } }) && anyFx(f), 'anything chosen?');
// another general's
{
  const a = await defOf(B), o = await defOf(B), r = await dressEffects(game, B, a, { all: c, from: { skill: 5 } }), mef = readMef(mefOf(a, 'pl023').data), before = readMef(mefOf(o, 'pl023').data), eco = readEco(ecoOf(a, 'pl023').data);
  ok(r.added > 100000 && r.added < 512 * 1024, `added ${r.added} bytes`);
  ok(a.members.every(m => o.get(m.name, m.type) || (m.disc && m.disc.path.includes('pl005'))), 'what is new names its place on the disc');
  ok(E.calls.skill.every(i => mef[i].coll === 33 && eco[mef[i].slot].path.includes('_x005')), 'every call of the skills starts the other general\'s');
  ok(before.every((x, i) => E.calls.skill.includes(i) || equalBytes(x.raw, mef[i].raw)), 'every other call is as it was');
  ok(equalBytes(a.get(by('901').path, TYPES.EFL).data, o.get(by('901').path, TYPES.EFL).data) && !equalBytes(a.get(by('100').path, TYPES.EFL).data, w0), 'the colour goes to the rest only');
  const same = await defOf(B);
  eq((await dressEffects(game, B, same, { from: { skill: B } })).changed, [], 'his own in place of his own: nothing');
}
// the package
const d = Object.assign(newDraft('fx', B), { name: 'Uji Efek', author: 'Uji', modId: 'uji-efek', charId: 'uji', source: 'uji', mine: true });
d.art.cg = warrior([60, 120, 130], [200, 180, 80]);
const tmp = mkdtempSync(path.join(tmpdir(), 'cfx'));
for (const [what, fx, fmt] of [['colours', { all: c }, null], ['another\'s and colours', { all: c, from: { skill: 5 } }, 5]]) {
  const r = await buildCharacter(game, { ...d, fx }, { text: pixelText }), pkg = await readPackage(r.bytes), p = r.manifest.files.find(x => x.path.endsWith('pl023_def.arc'));
  ok(r.bytes.length < 60000 && p.from === 'nativeWii/' + effectFile(B) && p.members.every(o => o.op === 'patch' || o.copy), `${what}: only differences and names of the disc (${r.bytes.length} bytes)`);
  ok(fmt ? r.manifest.format_version === fmt : r.manifest.format_version < 5, `${what}: format ${r.manifest.format_version}`);
  const v = await verifyPackage(r.bytes, game);
  eq(v.findings.filter(x => x.level !== 'info').map(x => x.code + ' ' + x.text), [], `${what}: the studio's check finds nothing`);
  eq((await checkBuilt(game, r.bytes)).changed.length, r.changed.length, `${what}: read back`);
  if (py) {
    const file = path.join(tmp, 'a.sb3umod'), out = path.join(tmp, 'o' + (fmt || 0)); writeFileSync(file, r.bytes);
    execFileSync('python', ['-I', '-X', 'utf8', py, 'apply', '--orig', root, '--layout', 'riivolution', '--out', out, file], { stdio: 'pipe' });
    const find = dir => readdirSync(dir, { recursive: true }).map(String).find(x => x.endsWith('pl023_def.arc'));
    const a = Arc.parse(new Uint8Array(readFileSync(path.join(out, find(out))))), b = Arc.parse(r.files.get(p.path));
    ok(a.members.length === b.members.length && a.members.every((m, i) => m.key === b.members[i].key && equalBytes(m.data, b.members[i].data)), `${what}: the reference makes the same file`);
  }
}
rmSync(tmp, { recursive: true, force: true });
eq(readDraft(JSON.parse(JSON.stringify({ ...d, art: {}, fx: { all: c, from: { skill: 5 } } }))).fx, readFx({ all: c, from: { skill: 5 } }), 'a kept draft brings the effects back');
console.log(`${n - bad}/${n} right`); process.exit(bad ? 1 : 0);
