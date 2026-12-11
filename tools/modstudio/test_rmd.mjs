// Parses every RMD of the chosen characters with docs/modstudio/js/rmd.js and prints a summary (nothing written):
//   node tools/modstudio/test_rmd.mjs <extracted disc files/ root> [plNNN ...] [--all]
// Fails on a parse error, a vertex index outside its array, NaN geometry, or a skin weight sum far from 1.
import { readFileSync, readdirSync } from 'node:fs';
import path from 'node:path';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { parseRmd, parseWrapper, setTexPaths } from '../../docs/modstudio/js/rmd.js';

const args = process.argv.slice(2), all = args.includes('--all');
const [root, ...chars] = args.filter(a => a !== '--all');
const plRoot = path.join(root, 'nativeWii', 'rom', 'player');
const pls = all ? readdirSync(plRoot).sort() : chars.length ? chars : ['pl008'];
let fails = 0, n = 0;
for (const pl of pls) {
  const dir = path.join(plRoot, pl);
  for (const f of readdirSync(dir).filter(x => /_(model|wep|ev_)/.test(x) || x === pl + '_def.arc').sort()) {
    const arc = Arc.parse(new Uint8Array(readFileSync(path.join(dir, f))));
    for (const m of arc.members) {
      if (m.type !== TYPES.RMD) continue;
      n++;
      try {
        const t0 = Date.now(), r = parseRmd(m.data), ms = Date.now() - t0;
        let tris = 0, bad = 0, min = [1e9, 1e9, 1e9], max = [-1e9, -1e9, -1e9];
        for (const o of r.objects) {
          tris += o.tris;
          const g = o.geometry;
          for (let i = 0; i < g.pos.length; i++) { if (!Number.isFinite(g.pos[i])) bad++; const k = i % 3; if (g.pos[i] < min[k]) min[k] = g.pos[i]; if (g.pos[i] > max[k]) max[k] = g.pos[i]; }
          for (let i = 0; i < g.skinW.length; i += 4) { const s = g.skinW[i] + g.skinW[i + 1] + g.skinW[i + 2] + g.skinW[i + 3]; if (Math.abs(s - 1) > 1e-3) bad++; }
        }
        // the texture path table rewrites to the same bytes
        const w = parseWrapper(m.data), again = setTexPaths(m.data, w.texPaths);
        if (again.length !== m.data.length || again.some((v, i) => v !== m.data[i])) { bad++; console.log('   setTexPaths changed the member'); }
        if (bad) fails++;
        if (!all || bad) console.log(`${pl}/${f} ${m.short}: ${r.bones.length} bones, ${r.wrapper.joints} joints, ${r.materials.length} mats, ` +
          `${r.objects.length} objs, ${tris} tris, ${r.blends.size} envelopes, draws ${r.draws.length}, tex [${r.textures.join(' ')}], ` +
          `paths [${r.wrapper.texPaths.map(p => p.split('\\').pop()).join(' ')}], bbox ${min.map(v => v.toFixed(0))}..${max.map(v => v.toFixed(0))}, ${ms} ms${bad ? ' BAD ' + bad : ''}`);
      } catch (e) {
        fails++;
        console.log(`FAIL ${pl}/${f} ${m.name}: ${e.stack}`);
      }
    }
  }
}
console.log(`${n} RMDs, ${fails ? fails + ' FAIL' : 'all OK'}`);
process.exit(fails ? 1 : 0);
