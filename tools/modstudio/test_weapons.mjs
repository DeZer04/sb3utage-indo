// Weapon swap checks (docs/modstudio/js/weapons.js) over every character on the player's own disc (nothing written
// unless an output package is named):
//   node tools/modstudio/test_weapons.mjs <files root> [out.sb3umod: pl008 set 3 -> slot 0, costume 1]
// For every set A -> slot B of each costume: either a clear refusal (different model count), or a slot ARC whose
// RMDs all parse and whose texture paths all name a TEX member in the slot ARC.
import { readFileSync, readdirSync, writeFileSync, existsSync } from 'node:fs';
import path from 'node:path';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { parseRmd, parseWrapper } from '../../docs/modstudio/js/rmd.js';
import { planSwap } from '../../docs/modstudio/js/weapons.js';
import { MapGame } from '../../docs/modstudio/js/game.js';
import { buildPackage } from '../../docs/modstudio/js/sb3umod.js';

const [root, out] = process.argv.slice(2);
const pdir = path.join(root, 'nativeWii', 'rom', 'player');
const arc = p => Arc.parse(new Uint8Array(readFileSync(p)));
let ok = 0, refused = 0, bad = 0, warn = 0;
for (const pl of readdirSync(pdir).sort()) {
  const def = path.join(pdir, pl, pl + '_def.arc');
  const defArc = existsSync(def) ? arc(def) : null;
  for (const c of ['', '_2p']) {
    const slots = [0, 1, 2, 3, 4, 5, 6].map(k => path.join(pdir, pl, `${pl}_wep0${k}${c}.arc`)).filter(existsSync);
    for (const s of slots) for (const d of slots) {
      if (s === d) continue;
      const plan = planSwap({ pl, srcArc: arc(s), dstArc: arc(d), srcPath: s, dstPath: d, defArc });
      if (plan.errors.length) { refused++; continue; }
      warn += plan.warnings.length;
      const names = new Set(plan.arc.members.filter(m => m.type === TYPES.TEX).map(m => m.name));
      let fine = true;
      for (const m of plan.arc.members.filter(x => x.type === TYPES.RMD)) {
        try { parseRmd(m.data); } catch (e) { fine = false; console.log('RMD', pl, s, d, m.name, e.message); }
        for (const p of parseWrapper(m.data).texPaths) if (!names.has(p)) { fine = false; console.log('missing', path.basename(d), m.short, p); }
      }
      if (fine) ok++; else bad++;
    }
  }
}
console.log(`swaps: ${ok} OK, ${refused} refused (model count), ${bad} BAD; ${warn} warnings`);
if (out) {
  const walk = (dir, pre, acc) => { for (const e of readdirSync(dir, { withFileTypes: true })) { if (e.isDirectory()) { if (!/^(sound|movie)$/.test(e.name)) walk(path.join(dir, e.name), pre + e.name + '/', acc); } else acc.push(pre + e.name); } return acc; };
  const game = new MapGame(async p => { const f = path.join(root, ...p.split('/')); return existsSync(f) ? new Uint8Array(readFileSync(f)) : null; },
    walk(path.join(root, 'nativeWii', 'rom'), 'nativeWii/rom/', []));
  const P = n => `nativeWii/rom/player/pl008/pl008_${n}.arc`;
  const plan = planSwap({ pl: 'pl008', srcArc: Arc.parse(await game.read(P('wep03'))), dstArc: Arc.parse(await game.read(P('wep00'))),
    srcPath: P('wep03'), dstPath: P('wep00'), defArc: Arc.parse(await game.read(P('def'))) });
  const pkg = await buildPackage({ meta: { id: 'kotaro-wep3-slot0', name: 'Kotaro: senjata 3 di slot 0 (uji)', version: '1.0', author: 'uji', description: '' },
    edits: new Map([[P('wep00'), plan.arc]]), game });
  writeFileSync(out, pkg.bytes);
  console.log(`${out}: ${pkg.bytes.length} B, ${pkg.manifest.files.map(f => f.path.split('/').pop() + ' ' + f.members.map(m => m.op + ' ' + m.member.split('\\').pop()).join(', ')).join(' | ')}`);
}
process.exit(bad ? 1 : 0);
