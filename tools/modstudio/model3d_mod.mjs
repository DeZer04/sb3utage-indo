// Build a 3D mod from a recipe with the studio's own modules (the same code the Model 3D panel runs), for
// reproducible test mods and the in-game proofs:
//   node tools/modstudio/model3d_mod.mjs <extracted disc files/ root> <recipe.json> <out dir> [--python]
// recipe: {id, name, version, author, description?, edits: [{arc, rmd, glb, mode: "add"|"replace", replace?: part
//   name or "*", attach: "rigid"|"skin", joint?, material, texture: "glb"|"base", texSize?, noEnv?, bright2x?, alphaTest?,
//   doubleSided?, maxInf?, offset?: [x, y, z] cm, rotate?: [x, y, z] degrees, scale?, name?} | {arc, rmd, hide: part name
//   or [names]} (the panel's eye button: the part's draw entries go, its geometry stays)]}
// Writes <id>.sb3umod, <id>-riivolution.zip and riiv/ (the zip unpacked, for the bot Dolphin). With --python the
// package is also checked and applied by tools/sb3umod (Python) and its ARC members compared with the JS apply.
import { readFileSync, writeFileSync, mkdirSync, existsSync, readdirSync, rmSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { MapGame } from '../../docs/modstudio/js/game.js';
import { readModel, writeModel } from '../../docs/modstudio/js/mdl0doc.js';
import { hideObject } from '../../docs/modstudio/js/mdl0build.js';
import { readGlb, gltfPrimitives, gltfImage, gltfUnit, decodePng } from '../../docs/modstudio/js/gltf.js';
import { mergeImport, encodeTexture, applyImport } from '../../docs/modstudio/js/m3dmesh.js';
import { buildPackage, readPackage, applyPackages, riivolutionZip, riivolutionXml } from '../../docs/modstudio/js/sb3umod.js';
import { sha1Hex } from '../../docs/modstudio/js/bin.js';

const args = process.argv.slice(2), python = args.includes('--python');
const [root, recipeFile, out] = args.filter(a => !a.startsWith('--'));
const HERE = path.dirname(fileURLToPath(import.meta.url));
const R = JSON.parse(readFileSync(recipeFile, 'utf8'));
mkdirSync(out, { recursive: true });
const walk = (dir, pre, acc) => { for (const e of readdirSync(dir, { withFileTypes: true })) { if (e.isDirectory()) { if (!/^(sound|movie)$/.test(e.name)) walk(path.join(dir, e.name), pre + e.name + '/', acc); } else acc.push(pre + e.name); } return acc; };
const game = new MapGame(async p => { const f = path.join(root, ...p.split('/')); return existsSync(f) ? new Uint8Array(readFileSync(f)) : null; }, walk(path.join(root, 'nativeWii', 'rom'), 'nativeWii/rom/', []));

/** column-major 4x4 from offset (cm), rotation (degrees, X then Y then Z as three.js Euler XYZ) and uniform scale, about c */
function transform(e, c) {
  const [ox, oy, oz] = e.offset || [0, 0, 0], [rx, ry, rz] = (e.rotate || [0, 0, 0]).map(v => v * Math.PI / 180), s = e.scale || 1;
  const a = Math.cos(rx), b = Math.sin(rx), cc = Math.cos(ry), d = Math.sin(ry), f = Math.cos(rz), g = Math.sin(rz);
  // R = Rx * Ry * Rz (three.js 'XYZ')
  const m = [cc * f, a * g + b * d * f, b * g - a * d * f, -cc * g, a * f - b * d * g, b * f + a * d * g, d, -b * cc, a * cc].map(v => v * s);
  const t = [c[0] + ox - (m[0] * c[0] + m[3] * c[1] + m[6] * c[2]), c[1] + oy - (m[1] * c[0] + m[4] * c[1] + m[7] * c[2]), c[2] + oz - (m[2] * c[0] + m[5] * c[1] + m[8] * c[2])];
  return [m[0], m[1], m[2], 0, m[3], m[4], m[5], 0, m[6], m[7], m[8], 0, t[0], t[1], t[2], 1];
}

const edits = new Map(), log = [];
for (const e of R.edits) {
  e.rmd = e.rmd.split('/').join('\\');            // member paths may be written with / in the recipe
  if (!edits.has(e.arc)) edits.set(e.arc, Arc.parse(await game.read(e.arc)));
  const arc = edits.get(e.arc), m = arc.get(e.rmd, TYPES.RMD);
  if (!m) throw new Error('RMD tidak ada: ' + e.rmd);
  if (e.hide) {
    const doc = readModel(m.data);
    for (const nm of [].concat(e.hide)) {
      const k = doc.objects.findIndex(o => o.name === nm);
      if (k < 0) throw new Error('bagian tidak ditemukan: ' + nm);
      hideObject(doc, k);
    }
    m.setData(writeModel(doc));
    log.push(`${e.arc.split('/').pop()} ${e.rmd.split('\\').pop()}: hidden ${[].concat(e.hide).join(', ')}`);
    continue;
  }
  const g = readGlb(new Uint8Array(readFileSync(e.glb))), prims = gltfPrimitives(g), unit = e.unit || gltfUnit(g);
  const images = new Map();
  for (const p of prims) if (p.material && p.material.texture >= 0 && !images.has(p.material.texture)) {
    const im = gltfImage(g, p.material.texture);
    if (im.mime === 'image/png') images.set(p.material.texture, { ...decodePng(im.bytes), name: im.name });
  }
  const imp = { file: path.basename(e.glb), prims, unit, images };
  const lo = [1e9, 1e9, 1e9], hi = [-1e9, -1e9, -1e9];
  for (const p of prims) for (let i = 0; i < p.pos.length; i++) { const v = p.pos[i] * unit; lo[i % 3] = Math.min(lo[i % 3], v); hi[i % 3] = Math.max(hi[i % 3], v); }
  const T = transform(e, [0, 1, 2].map(k => (lo[k] + hi[k]) / 2));
  const skin = e.attach === 'skin';
  const mesh = mergeImport(imp, unit, T, skin);
  const img = e.texture === 'glb' ? [...images.values()][0] : null;
  const tex = img ? await encodeTexture(img, e.texSize || 256, !!e.alphaTest) : null;
  const doc = readModel(m.data);
  const joint = e.joint || prims.map(p => p.parentJoint || (p.ancestors || [])[0]).find(Boolean);
  const r = applyImport(doc, arc, e.rmd, { mesh, skin, joint, baseMat: e.material, tex, noEnv: e.noEnv !== false, bright2x: e.bright2x, alphaTest: !!e.alphaTest,
    doubleSided: !!e.doubleSided, maxInf: e.maxInf || 4, replace: e.mode === 'replace' ? (e.replace || '*') : null,
    name: e.name || (e.mode === 'replace' ? 'm3d_replace' : 'm3d_' + imp.file.replace(/\.(glb|gltf)$/i, '')) });
  m.setData(writeModel(doc));
  log.push(`${e.arc.split('/').pop()} ${e.rmd.split('\\').pop()}: ${imp.file} -> ${r.report.name}, ${r.report.tris} tris, ${r.report.batches} batches (max ${r.report.slotsMax} matrices), ${r.report.envelopesNew} new envelopes, numViewMtx ${r.report.numViewMtx}${r.texName ? ', texture ' + r.texName + ' ' + tex.w + 'x' + tex.h : ''}${r.report.warnings.length ? ' | ' + r.report.warnings.join(' ') : ''}`);
}
console.log(log.join('\n'));
const meta = { id: R.id, name: R.name, version: R.version || '1.0', author: R.author || 'studio', description: R.description || '' };
const pkg = await buildPackage({ meta, edits, game, log: () => {} });
const pkgFile = path.join(out, R.id + '.sb3umod');
writeFileSync(pkgFile, pkg.bytes);
console.log(`${pkgFile}: ${pkg.bytes.length} B, ${pkg.manifest.files.length} files${pkg.copies.length ? ', copies: ' + pkg.copies.join(', ') : ''}`);
const res = await applyPackages(game, [await readPackage(pkg.bytes)]);
writeFileSync(path.join(out, R.id + '-riivolution.zip'), riivolutionZip(res.files, res.create));
const RV = path.join(out, 'riiv');
rmSync(RV, { recursive: true, force: true });
mkdirSync(path.join(RV, 'riivolution'), { recursive: true });
writeFileSync(path.join(RV, 'riivolution', 'zz_sb3umods.xml'), riivolutionXml(res.create));
for (const [p, d] of res.files) { const f = path.join(RV, 'sb3umods', ...p.slice('nativeWii/'.length).split('/')); mkdirSync(path.dirname(f), { recursive: true }); writeFileSync(f, d); }
console.log(`riivolution: ${res.files.size} files -> ${RV}`);
if (python) {
  const py = path.join(HERE, '..', 'sb3umod', 'sb3umod.py');
  console.log(execFileSync('python', ['-I', py, 'verify', '--orig', root, pkgFile]).toString().trim());
  const pyOut = path.join(out, 'python_apply');
  rmSync(pyOut, { recursive: true, force: true });
  execFileSync('python', ['-I', py, 'apply', '--orig', root, '--out', pyOut, '--layout', 'files', pkgFile]);
  let same = 0, diff = 0;
  for (const [p, d] of res.files) {
    const f = path.join(pyOut, ...p.split('/')), alt = path.join(pyOut, ...p.slice('nativeWii/'.length).split('/'));
    const pf = existsSync(f) ? f : existsSync(alt) ? alt : null;
    if (!pf) { diff++; console.log('  python output lacks', p); continue; }
    const a = Arc.parse(d), b = Arc.parse(new Uint8Array(readFileSync(pf)));
    if (a.members.length !== b.members.length) { diff++; console.log('  member count differs', p); continue; }
    for (let i = 0; i < a.members.length; i++) {
      const x = a.members[i], y = b.members[i];
      if (x.name !== y.name || x.type !== y.type || await sha1Hex(x.data) !== await sha1Hex(y.data)) { diff++; console.log('  differs', p, x.name); } else same++;
    }
  }
  console.log(`python apply vs JS apply: ${same} members identical, ${diff} different`);
  if (diff) process.exit(1);
}
