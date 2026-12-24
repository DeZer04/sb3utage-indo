// Mods with changed effects as packages: built, checked by the verifier, applied to the original files and compared;
// broken ones must be found.
//   node tools/modstudio/test_fx_mod.mjs <JP files root> [out.sb3umod]      out: the good package is kept there
import { readFileSync, writeFileSync } from 'node:fs';
import { Arc, Member, TYPES } from '../../docs/modstudio/js/arc.js';
import { equalBytes, put32 } from '../../docs/modstudio/js/bin.js';
import { buildPackage, applyPackages } from '../../docs/modstudio/js/sb3umod.js';
import { unzipSync, strFromU8 } from '../../docs/modstudio/vendor/fflate-0.8.2/fflate.esm.js';
import { parseWrapper } from '../../docs/modstudio/js/rmd.js';
import { readLmt, writeLmt, eventsFor } from '../../docs/modstudio/js/lmtdoc.js';
import { verifyPackage } from '../../docs/modstudio/js/verify.js';
import { folderGame } from './verify_mod.mjs';
import * as fx from '../../docs/modstudio/js/fx.js';

const [root, out] = process.argv.slice(2);
if (!root) { console.error('node tools/modstudio/test_fx_mod.mjs GAME_FILES_DIR [out.sb3umod]'); process.exit(2); }
const game = folderGame(root, true), texturesOf = d => parseWrapper(d).texPaths;
let bad = 0, n = 0;
const ok = (c, t) => { n++; if (!c) bad++; console.log((c ? 'ok   ' : 'FAIL ') + t); };
const D = 'nativeWii/rom/player/pl000/pl000_def.arc', I = 'nativeWii/rom/player/pl000/pl000_id.arc';
const arcOf = async p => Arc.parse(await game.read(p));
const meta = { id: 'uji-efek', name: 'Uji Efek', version: '1.0', author: 'uji', description: 'Uji', bases: { any: true, tested: ['jp'] } };
/** Date Masamune: every effect green, combo 1 with Tachibana's effects, effect 010 swapped for another one of Fuma */
async function good() {
  const arcs = [await arcOf(D), await arcOf(I)], src = await arcOf('nativeWii/rom/player/pl016/pl016_def.arc'), dst = { pl: 'pl000', arcs };
  for (const a of arcs) for (const m of a.members) if (m.type === TYPES.EFL) m.setData(fx.recolourEfl(m.data, { tint: [40, 220, 90], white: true }));
  const lm = arcs[0].get('motion\\pl000\\pl000', TYPES.LMT), doc = readLmt(lm.data), sd = readLmt(src.get('motion\\pl016\\pl016', TYPES.LMT).data);
  const m = { ...doc.slots[100] }; m.groups = eventsFor(m, m.frames, 'flags');
  const r = fx.carryEffects(m, { pl: 'pl016', arc: src, motion: sd.slots[100] }, dst, { texturesOf });
  doc.slots[100] = r.motion; lm.setData(writeLmt(doc));
  const fuma = await arcOf('nativeWii/rom/player/pl008/pl008_def.arc'), e = fuma.members.find(x => x.type === TYPES.EFL && fx.assetsFor(x.data, fuma, texturesOf).length) || fuma.members.find(x => x.type === TYPES.EFL);
  const mine = arcs[0].members.find(x => x.type === TYPES.EFL && x.short === 'pl000_100');
  for (const a of arcs) { fx.insertFx(a, fx.assetsFor(e.data, fuma, texturesOf)); a.get(mine.name, TYPES.EFL).setData(fx.fitGroups(e.data, [1, 2, 4])); }
  return arcs;
}
for (const d of ['enemy', 'player/pl000']) for (const e of game.list('nativeWii/rom/' + d)) if (!e.dir) game.sizes.set(`nativeWii/rom/${d}/${e.name}`, -1);      // where copies are looked for
const pack = async (arcs, copies = false) => (await buildPackage({ meta, edits: new Map([[D, arcs[0]], [I, arcs[1]]]), game, copies })).bytes;
const codes = async bytes => { const r = await verifyPackage(bytes, game); return { v: r.verdict, crash: r.findings.filter(f => f.level === 'crash').map(f => f.code), all: r.findings.map(f => `${f.level} ${f.code} ${f.text}`) }; };

// one tint for everything: smoke that is only nearly grey takes it like grey does; a real colour keeps its strength
{ const op = { tint: [40, 220, 90], white: true }, map = (...c) => fx.mapColour([...c, 255], op), sat = c => 1 - Math.min(c[0], c[1], c[2]) / Math.max(c[0], c[1], c[2]);
  ok([[124, 124, 124], [128, 145, 151], [51, 57, 60], [150, 140, 130], [35, 29, 19], [63, 53, 33]].every(c => { const r = map(...c); return r[1] === Math.max(...r.slice(0, 3)) && sat(r) > 0.6; }), 'tint: grey smoke and brown dust');
  const c = fx.mapColour([35, 29, 19, 255], { tint: [40, 220, 90] }); ok(Math.max(...[35, 29, 19].map((v, i) => Math.abs(v - c[i]))) <= 2, 'tint without white: dust keeps its colour');
  let jump = 0; for (let i = 0, was = null; i <= 100; i++) { const r = map(150, 150 - i, 150 - i); if (was) jump = Math.max(jump, ...r.map((v, k) => Math.abs(v - was[k]))); was = r; }
  ok(jump <= 12, 'tint: no jump from grey to coloured: ' + jump); }
{ const a = await arcOf(D), d = n => a.members.find(m => m.type === TYPES.EFL && m.short === n).data, r = [fx.sizeReach(d('pl000_120'), 4), fx.sizeReach(d('pl000_120'), 1), fx.sizeReach(d('pl000_110'), 1)]; ok(r.join() === 'none,some,all', 'what a size reaches: ' + r); }
const arcs = await good(), bytes = await pack(arcs, true), res = await codes(bytes);
ok(res.v !== 'crash', `a good effects mod passes (${res.v}): ${res.all.slice(0, 3).join(' | ')}`);
if (out) writeFileSync(out, bytes);
const zf = unzipSync(bytes), man = JSON.parse(strFromU8(zf['mod.json'])), done = await applyPackages(game, [{ manifest: man, files: zf }]);
for (const [p, a] of [[D, arcs[0]], [I, arcs[1]]]) { const g = Arc.parse(done.files.get(p)); ok(g.members.length === a.members.length && a.members.every((m, i) => g.members[i].key === m.key && equalBytes(g.members[i].data, m.data)), p.split('/').pop() + ' applied: same members, same order'); }
// the same character as an opponent (enemy/m001.arc): everything along, in the game's order
const E = 'nativeWii/rom/enemy/m001.arc', en = done.files.has(E) && Arc.parse(done.files.get(E));
if (en) {
  const shared = new Set((await arcOf('nativeWii/rom/battle.arc')).members.map(m => m.name)), miss = fx.checkFx('pl000', en, shared, { orig: await arcOf(E), motions: [{ doc: readLmt(en.get('motion\\pl000\\pl000', TYPES.LMT).data) }] });
  ok(!miss.length, 'the opponent has everything ' + miss.slice(0, 3).join('; '));
  const added = en.members.filter(m => !shared.has(m.name) && /_x0/.test(m.name)).length, eco = en.members.findIndex(m => m.name === 'effect\\xls\\efl_PL000');
  ok(added > 0 && en.members.every((m, i) => !/_x0/.test(m.name) || i < eco), `${added} new effects stand before the list`);
} else ok(false, 'the opponent file is in the package');
console.log('     files in the package: ' + man.files.map(f => f.path.replace('nativeWii/rom/', '') + ':' + f.members.length).join(' '));

const broken = async (what, code, edit) => { const a = [await arcOf(D), await arcOf(I)]; for (const x of a) edit(x); const r = await codes(await pack(a)); ok(r.crash.includes(code), `${what} is found (${code}): ${r.all.slice(0, 2).join(' | ')}`); };
const efl = a => a.members.find(m => m.type === TYPES.EFL);
const later = [
  broken('an element pointing outside', 'EFEK_RUSAK', a => { const m = efl(a), d = m.data.slice(); put32(d, 0x24, 0x00FFFFF0); m.setData(d); }),
  broken('a cut effect', 'EFEK_RUSAK', a => { const m = efl(a); m.setData(m.data.slice(0, 0x100)); }),
  broken('a listed effect that is not there', 'EFEK_PUTUS', a => { const m = fx.ecoOf(a, 'pl000'), l = fx.readEco(m.data); l.push({ kind: 1, path: 'effect\\efl\\pl\\pl000\\pl000_nope' }); m.setData(fx.writeEco(m.data, l)); }),
  broken('a call to an empty slot', 'EFEK_PUTUS', a => { const m = fx.mefOf(a, 'pl000'), l = fx.readMef(m.data); l[4] = { raw: fx.editRec(l[4], { coll: 10, slot: 63 }) }; m.setData(fx.writeMef(m.data, l)); }),
  broken('too many effects', 'EFEK_PUTUS', a => { const m = fx.ecoOf(a, 'pl000'), l = fx.readEco(m.data); while (l.length < 66) l.push({ kind: 1, path: l[0].path }); m.setData(fx.writeEco(m.data, l)); }),
  broken('a motion naming a call that is not there', 'EFEK_PUTUS', a => { const m = a.get('motion\\pl000\\pl000', TYPES.LMT); if (!m) return; const d = readLmt(m.data); d.slots[100] = fx.setEffectEvents(d.slots[100], [{ frame: 5, len: 1, rec: 900 }]); m.setData(writeLmt(d)); }),
  broken('another character\'s picture left behind', 'EFEK_PUTUS', a => { const m = efl(a), d = m.data.slice(), s = 'effect\\tex\\'; const t = String.fromCharCode(...d); const i = t.indexOf(s); d.set([...'zz99'].map(c => c.charCodeAt(0)), i + s.length); m.setData(d); }),
];
await Promise.all(later);
console.log(`${n - bad} of ${n} OK`);
process.exit(bad ? 1 : 0);
