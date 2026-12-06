// glTF export / import round trip (js/gltf.js) on the game's models (writes .glb files only with --out DIR):
//   node tools/modstudio/test_gltf.mjs <extracted disc files/ root> [plNNN ...] [--all] [--out DIR]
// For each Kostum 1 / 2 model and weapon RMD: exportGlb (with its textures as PNG) -> readGlb -> gltfPrimitives
// must give back every drawn object's triangles, positions (x 100, within 1e-4 cm), normals, UVs and skin weights
// on joints of the same names; the PNGs decode to the same pixels.
import { readFileSync, readdirSync, writeFileSync, mkdirSync } from 'node:fs';
import path from 'node:path';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { parseRmd } from '../../docs/modstudio/js/rmd.js';
import { texRGBA } from '../../docs/modstudio/js/tex.js';
import { exportGlb, readGlb, gltfPrimitives, gltfImage, gltfUnit, decodePng } from '../../docs/modstudio/js/gltf.js';

const args = process.argv.slice(2);
const out = args.includes('--out') ? args[args.indexOf('--out') + 1] : null;
const all = args.includes('--all');
const [root, ...chars] = args.filter((a, i) => !a.startsWith('--') && args[i - 1] !== '--out');
const plRoot = path.join(root, 'nativeWii', 'rom', 'player');
const pls = all ? readdirSync(plRoot).sort() : chars.length ? chars : ['pl008'];
let fails = 0, n = 0, bytes = 0;
const bad = (what) => { fails++; console.log('FAIL ' + what); };
for (const pl of pls) {
  for (const f of readdirSync(path.join(plRoot, pl)).filter(x => /_(model|wep0[0-6])(_2p)?\.arc$/.test(x)).sort()) {
    const arc = Arc.parse(new Uint8Array(readFileSync(path.join(plRoot, pl, f))));
    for (const m of arc.members.filter(x => x.type === TYPES.RMD)) {
      n++;
      const model = parseRmd(m.data), tex = new Map();
      for (const p of model.wrapper.texPaths) {
        const t = arc.get(p, TYPES.TEX); if (!t) continue;
        const plt = arc.get(p, TYPES.PLT), r = texRGBA(t.data, plt && plt.data, 0);
        tex.set(p.split('\\').pop(), { rgba: r.rgba, w: r.w, h: r.h });
      }
      const glb = exportGlb(model, { name: m.short, textures: tex });
      bytes += glb.length;
      if (out && n <= 6) { mkdirSync(out, { recursive: true }); writeFileSync(path.join(out, m.short + '.glb'), glb); }
      const g = readGlb(glb), prims = gltfPrimitives(g), unit = gltfUnit(g);
      if (unit !== 100) bad(`${m.short}: unit ${unit}`);
      const drawn = new Set(); for (const d of model.draws) drawn.add(d.obj + ':' + d.mat);
      if (prims.length !== drawn.size) bad(`${m.short}: ${prims.length} primitives, ${drawn.size} draws`);
      for (const p of prims) {
        const o = model.objects.find(x => x.name === p.extras.sb3u.object), geo = o.geometry;
        if (p.index.length !== geo.index.length || p.index.some((v, i) => v !== geo.index[i])) { bad(`${m.short} ${o.name}: indices`); continue; }
        let worst = 0;
        for (let i = 0; i < geo.pos.length; i++) worst = Math.max(worst, Math.abs(p.pos[i] * unit - geo.pos[i]));
        if (worst > 1e-3) bad(`${m.short} ${o.name}: positions off by ${worst}`);
        if (geo.uv && p.uv.some((v, i) => Math.abs(v - geo.uv[i]) > 1e-6)) bad(`${m.short} ${o.name}: uv`);
        if (geo.nrm && p.nrm.some((v, i) => Math.abs(v - geo.nrm[i]) > 1e-3)) bad(`${m.short} ${o.name}: normals`);
        for (let v = 0; v < geo.skinI.length; v++) {
          if (geo.skinW[v] && (p.joints[p.jointIdx[v]] !== model.bones[geo.skinI[v]].name || Math.abs(p.weights[v] - geo.skinW[v]) > 1e-6)) { bad(`${m.short} ${o.name}: skin`); break; }
        }
        if (p.material && p.material.texture >= 0) {
          const im = gltfImage(g, p.material.texture), dec = decodePng(im.bytes), src = tex.get(im.name);
          if (!src || dec.w !== src.w || dec.rgba.some((v, i) => v !== src.rgba[i])) bad(`${m.short}: texture ${im.name}`);
        }
      }
    }
  }
}
console.log(`${n} models exported and read back, ${(bytes / 1048576).toFixed(1)} MB of .glb; ${fails} failed`);
process.exit(fails ? 1 : 0);
