// MDL0 writer round trip (js/mdl0doc.js) over the game's models (nothing written):
//   node tools/modstudio/test_mdl0doc.mjs <extracted disc files/ root> [plNNN ...] [--all] [--spread N] [--enemy]
// For every RMD of the chosen characters' ARCs (model, model_2p, wep*, ev_*, def / id weapons): readModel ->
// writeModel must give the same bytes; with --spread N (extra bytes before every block, so every offset moves) the
// result must decode (rmd.js) to the same bones, materials, draws and geometry. Prints counts; fails on any miss.
import { readFileSync, readdirSync, existsSync } from 'node:fs';
import path from 'node:path';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { parseRmd } from '../../docs/modstudio/js/rmd.js';
import { readModel, writeModel } from '../../docs/modstudio/js/mdl0doc.js';

const args = process.argv.slice(2);
const opt = k => { const i = args.indexOf(k); return i >= 0 ? args[i + 1] : null; };
const all = args.includes('--all'), spread = +(opt('--spread') || 0), enemy = args.includes('--enemy');
const [root, ...rest] = args.filter((a, i) => !a.startsWith('--') && args[i - 1] !== '--spread');
const plRoot = path.join(root, 'nativeWii', 'rom', 'player');
const pls = all ? readdirSync(plRoot).sort() : rest.length ? rest : ['pl008'];

function sameModel(a, b) {
  const why = [];
  if (a.bones.length !== b.bones.length) why.push('bones');
  a.bones.forEach((x, i) => { const y = b.bones[i]; if (!y || x.name !== y.name || x.parent !== y.parent || x.bind.some((v, k) => v !== y.bind[k])) why.push('bone ' + x.name); });
  if (JSON.stringify(a.draws) !== JSON.stringify(b.draws)) why.push('draws');
  if (a.numViewMtx !== b.numViewMtx || a.mtxToBone.join() !== b.mtxToBone.join()) why.push('matrices');
  if (JSON.stringify([...a.blends]) !== JSON.stringify([...b.blends])) why.push('blends');
  if (JSON.stringify(a.materials.map(m => [m.name, m.index, m.xlu, m.cull, m.layers, m.gx])) !== JSON.stringify(b.materials.map(m => [m.name, m.index, m.xlu, m.cull, m.layers, m.gx]))) why.push('materials');
  if (a.textures.join() !== b.textures.join()) why.push('textures');
  if (a.wrapper.texPaths.join() !== b.wrapper.texPaths.join()) why.push('texPaths');
  a.objects.forEach((o, i) => {
    const q = b.objects[i];
    if (!q || o.name !== q.name || o.tris !== q.tris) { why.push('object ' + o.name); return; }
    for (const k of ['pos', 'nrm', 'uv', 'uv1', 'col', 'skinI', 'skinW', 'index']) {
      const x = o.geometry[k], y = q.geometry[k];
      if (!x !== !y || (x && (x.length !== y.length || x.some((v, j) => v !== y[j])))) { why.push(`object ${o.name} ${k}`); break; }
    }
  });
  return why;
}

let n = 0, same = 0, decodedSame = 0, fails = 0;
const files = [];
for (const pl of pls) {
  const dir = path.join(plRoot, pl);
  for (const f of readdirSync(dir).filter(x => /_(model|wep|ev_)/.test(x) || x === pl + '_def.arc' || x === pl + '_id.arc').sort()) files.push(path.join(dir, f));
}
if (enemy) { const ed = path.join(root, 'nativeWii', 'rom', 'enemy'); if (existsSync(ed)) for (const f of readdirSync(ed).filter(x => /^m\d+\.arc$/.test(x)).sort()) files.push(path.join(ed, f)); }
for (const file of files) {
  const arc = Arc.parse(new Uint8Array(readFileSync(file)));
  for (const m of arc.members) {
    if (m.type !== TYPES.RMD) continue;
    n++;
    const tag = path.basename(file) + ' ' + m.short;
    try {
      const doc = readModel(m.data), out = writeModel(doc, { spread });
      let firstDiff = -1;
      if (out.length === m.data.length) { for (let i = 0; i < out.length; i++) if (out[i] !== m.data[i]) { firstDiff = i; break; } }
      const identical = out.length === m.data.length && firstDiff < 0;
      if (identical) { same++; decodedSame++; continue; }
      const why = sameModel(parseRmd(m.data), parseRmd(out));
      if (!why.length) decodedSame++;
      if (!spread || why.length) {
        console.log(`${why.length ? 'FAIL' : 'diff'} ${tag}: ${m.data.length} -> ${out.length}${firstDiff >= 0 ? ' first diff @0x' + firstDiff.toString(16) : ''}${why.length ? ' decode: ' + why.slice(0, 6).join(', ') : ''}`);
        if (why.length || !spread) fails++;
      }
    } catch (e) { fails++; console.log(`FAIL ${tag}: ${e.stack.split('\n').slice(0, 3).join(' | ')}`); }
  }
}
console.log(`${n} models: ${same} byte-identical, ${decodedSame} decode the same${spread ? ` (spread ${spread})` : ''}; ${fails} failed`);
process.exit(fails ? 1 : 0);
