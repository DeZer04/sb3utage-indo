// 2D layout (LSP, "\0PSL") reader checks (docs/modstudio/js/lsp.js) on the player's own files:
//   node tools/modstudio/test_lsp.mjs <JP files root>
// Every layout of every ARC under rom/jpn (and the HUD of a mission ARC) parses: the first pane is SysRoot, every
// parent chain ends (parents may come after their children), rectangles and texture windows are sane, every pane has a name; and the texture a
// pane names is a TEX member of the layout's own ARC (or of another ARC: counted).
import { readFileSync, readdirSync, statSync, existsSync } from 'node:fs';
import path from 'node:path';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { parseLsp, isLsp, LSP_TYPE } from '../../docs/modstudio/js/lsp.js';

const [root] = process.argv.slice(2);
const rom = path.join(root, 'nativeWii', 'rom');
const files = [];
(function walk(d) { for (const e of readdirSync(d)) { const p = path.join(d, e); if (statSync(p).isDirectory()) walk(p); else if (e.endsWith('.arc')) files.push(p); } })(path.join(rom, 'jpn'));
if (existsSync(path.join(rom, 'stage', 'st001', 'm001.arc'))) files.push(path.join(rom, 'stage', 'st001', 'm001.arc'));
let n = 0, panes = 0, fails = 0, texRefs = 0, texLocal = 0;
const kinds = new Map(), seen = new Set(), texByName = new Set();
const ok = (c, what) => { if (!c) { fails++; if (fails < 20) console.log('FAIL', what); } return c; };
const arcs = [];
for (const f of files) { try { arcs.push([f, Arc.parse(new Uint8Array(readFileSync(f)))]); } catch { /* not an ARC */ } }
for (const [, a] of arcs) for (const m of a.members) if (m.type === TYPES.TEX) texByName.add(m.name);
for (const [f, a] of arcs) for (const m of a.members) {
  if (m.type !== LSP_TYPE || seen.has(m.name)) continue;
  seen.add(m.name);
  const d = m.data;
  if (!ok(isLsp(d), `${m.name}: magic`)) continue;
  n++;
  try {
    const L = parseLsp(d);
    ok(L.panes[0] && L.panes[0].name === 'SysRoot', `${m.name}: first pane SysRoot`);
    for (const p of L.panes) {
      panes++;
      kinds.set(p.kind, (kinds.get(p.kind) || 0) + 1);
      let k = p.parent, hops = 0;
      while (k >= 0 && hops < 64) { k = L.panes[k].parent; hops++; }
      ok(p.parent < L.panes.length && hops < 64, `${m.name} ${p.name}: parent chain`);
      ok(p.name.length > 0, `${m.name} pane ${p.index}: name`);
      ok(p.rect.every(v => Math.abs(v) < 4096), `${m.name} ${p.name}: rect ${p.rect}`);   // x0 > x1: drawn mirrored
      if (p.texture) {
        texRefs++;
        if (a.get(p.texture, TYPES.TEX)) texLocal++;
        else ok(texByName.has(p.texture), `${m.name} ${p.name}: texture ${p.texture} nowhere in rom/jpn`);
        ok(p.uv.every(v => v >= -4096 && v <= 4096), `${m.name} ${p.name}: uv ${p.uv}`);
      }
    }
  } catch (e) { ok(false, `${path.basename(f)} ${m.name}: ${e.message}`); }
}
console.log(`${n} layouts, ${panes} panes, kinds ${JSON.stringify(Object.fromEntries(kinds))}`);
console.log(`texture references: ${texRefs}, in the layout's own ARC: ${texLocal}`);
console.log(fails ? `${fails} FAILED` : 'all ok');
process.exit(fails ? 1 : 0);
