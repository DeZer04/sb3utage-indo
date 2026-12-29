// oldCopies / matchCopies (js/skillmodels.js) without a browser, on real packages: which opponent and cutscene models are another version than the played
// one, and that one press makes them the same with every picture:  node tools/modstudio/test_old_copies.mjs <JP files root> <mod.sb3umod>:<how many differ> ..
import { readFileSync } from 'node:fs';
import { oldCopies, matchCopies } from '../../docs/modstudio/js/skillmodels.js';
import { readPackage, applyPackages, buildPackage } from '../../docs/modstudio/js/sb3umod.js';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { MapGame } from '../../docs/modstudio/js/game.js';
import { equalBytes } from '../../docs/modstudio/js/bin.js';
import { parseRmd } from '../../docs/modstudio/js/rmd.js';

const [root, ...mods] = process.argv.slice(2), rd = p => { try { return new Uint8Array(readFileSync(p)); } catch { return null; } };
let fails = 0;
const ok = (c, what) => { console.log((c ? 'ok   ' : 'FAIL ') + what); if (!c) fails++; };
for (const arg of mods) {
  const i = arg.lastIndexOf(':'), want = +arg.slice(i + 1), name = arg.slice(0, i).split('/').pop(), pkg = await readPackage(rd(arg.slice(0, i))), m = pkg.manifest;
  const list = oldCopies(m), short = l => l.map(c => `${c.member.split('\\').pop()} in ${c.to.map(p => p.split('rom/')[1]).join(', ')}`).join(' | ') || 'none';
  ok(list.length === want, `${name}: ${short(list)}`);
  if (!list.length) continue;
  const game = new MapGame(async p => rd(root + '/' + p), m.files.map(f => f.path)), files = (await applyPackages(game, [pkg])).files;
  const S = { edits: new Map([...files].filter(([p]) => p.endsWith('.arc')).map(([p, b]) => [p, Arc.parse(b)])), notes: new Map() }, whole = new Map([...files].filter(([p]) => !p.endsWith('.arc')));
  const touched = new Set(list.flatMap(c => matchCopies(S, c, m)));
  let models = 0, pictures = 0, bad = 0;
  for (const c of list) for (const p of c.to) {
    const a = S.edits.get(p), b = S.edits.get(c.from), x = a.get(c.member, TYPES.RMD), y = b.get(c.member, TYPES.RMD);
    models++; if (!equalBytes(x.data, y.data)) bad++;
    for (const t of parseRmd(y.data).wrapper.texPaths) for (const k of [TYPES.TEX, TYPES.PLT]) { const u = b.get(t, k), v = a.get(t, k); if (u) { pictures++; if (!v || !equalBytes(u.data, v.data)) bad++; } }
  }
  ok(!bad, `${name}: ${models} models and ${pictures} pictures and palettes are the played ones`);
  const others = [...files].filter(([p, b]) => p.endsWith('.arc') && !touched.has(p) && !equalBytes(Arc.parse(b).build(), S.edits.get(p).build()));
  ok(!others.length && [...touched].every(p => /\/(enemy|demo)\//.test(p)), `${name}: only ${touched.size} opponent and cutscene file(s) changed`);
  const out = await buildPackage({ meta: { id: m.id, name: m.name, version: '9.9', author: m.author, description: '', bases: m.bases, app_min: m.app_min }, edits: S.edits, whole, game, copies: false });
  ok(!oldCopies(out.manifest).length && !(await applyPackages(game, [await readPackage(out.bytes)])).refused.length, `${name}: exported and read again, none left`);
}
console.log(fails ? `${fails} FAILED` : 'ALL OK'); process.exit(fails ? 1 : 0);
