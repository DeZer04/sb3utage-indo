// Cross-checks the browser .sb3umod code (docs/modstudio/js/sb3umod.js) with the Python reference:
//   node tools/modstudio/test_sb3umod.mjs <JP files root> <mod dir> <disc dir> <out.sb3umod> [expected manifest.json pkg]
//   env BASE=<translation root>: members of the modified ARCs equal to the translation's go back to the JP original
//   first (the studio edits the JP files; a build tool's output may carry the translation's members)
// 1. builds a package in JS from the modified ARCs in <mod dir> (mapped to <disc dir>), copies included, and writes it;
// 2. `python -I tools/sb3umod/sb3umod.py verify --orig` must accept it;
// 3. applies it in JS onto the JP base and compares every member with the Python reference's expected manifest
//    (made by `sb3umod.py apply --manifest` from the given Python-built package), when given.
import { readFileSync, writeFileSync, readdirSync, existsSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { Arc } from '../../docs/modstudio/js/arc.js';
import { MapGame } from '../../docs/modstudio/js/game.js';
import { buildPackage, readPackage, applyPackages } from '../../docs/modstudio/js/sb3umod.js';
import { sha1Hex } from '../../docs/modstudio/js/bin.js';

const [root, modDir, discDir, out, expectedManifest, pyPkg] = process.argv.slice(2);
const HERE = path.dirname(fileURLToPath(import.meta.url));
const walk = (dir, pre, acc) => { for (const e of readdirSync(dir, { withFileTypes: true })) { if (e.isDirectory()) { if (!/^(sound|movie)$/.test(e.name)) walk(path.join(dir, e.name), pre + e.name + '/', acc); } else acc.push(pre + e.name); } return acc; };
const paths = walk(path.join(root, 'nativeWii', 'rom'), 'nativeWii/rom/', []);
const game = new MapGame(async p => { const f = path.join(root, ...p.split('/')); return existsSync(f) ? new Uint8Array(readFileSync(f)) : null; }, paths);
const edits = new Map();
for (const f of readdirSync(modDir).filter(x => x.endsWith('.arc'))) {
  const a = Arc.parse(new Uint8Array(readFileSync(path.join(modDir, f)))), p = discDir + '/' + f;
  const bp = process.env.BASE && path.join(process.env.BASE, ...p.split('/'));
  if (bp && existsSync(bp)) {
    const b = Arc.parse(new Uint8Array(readFileSync(bp))), o = Arc.parse(await game.read(p));
    a.members.forEach((m, i) => {
      const bm = b.get(m.name, m.type), om = o.get(m.name, m.type);
      if (bm && om && bm.size === m.size && bm.data.every((v, k) => v === m.data[k])) a.members[i] = om;
    });
  }
  edits.set(p, a);
}
let t0 = Date.now();
const meta = { id: 'js-test', name: 'JS test', version: '1.0', author: 'test', description: '' };
const pkg = await buildPackage({ meta, edits, game, log: () => {} });
writeFileSync(out, pkg.bytes);
console.log(`built ${out}: ${pkg.bytes.length} B, ${pkg.manifest.files.length} files, copies ${pkg.copies.join(', ') || 'none'} (${Date.now() - t0} ms)`);
let fails = 0;
try {
  console.log(execFileSync('python', ['-I', path.join(HERE, '..', 'sb3umod', 'sb3umod.py'), 'verify', '--orig', root, out]).toString().trim());
} catch (e) { fails++; console.log('FAIL python verify:', String(e.stdout || e.message)); }
if (expectedManifest) {
  const exp = JSON.parse(readFileSync(expectedManifest, 'utf8'));
  for (const [label, file] of [['JS package', out], ['Python package', pyPkg]]) {
    if (!file) continue;
    t0 = Date.now();
    const p = await readPackage(new Uint8Array(readFileSync(file)));
    const { files, refused } = await applyPackages(game, [p]);
    if (refused.length) { fails++; console.log('FAIL refused', refused); continue; }
    let bad = 0, members = 0;
    for (const [fp, e] of Object.entries(exp.files)) {
      const d = files.get(fp);
      if (!d) { bad++; console.log('  missing', fp); continue; }
      const a = Arc.parse(d);
      if (a.members.length !== e.members.length) { bad++; console.log('  member count', fp); continue; }
      for (let i = 0; i < a.members.length; i++) {
        const m = a.members[i], x = e.members[i];
        members++;
        if (m.name !== x.member || m.size !== x.size || m.flags !== x.flags || await sha1Hex(m.data) !== x.sha1) { bad++; console.log('  differs', fp, m.name); }
      }
    }
    if (files.size !== Object.keys(exp.files).length) { bad++; console.log('  file count', files.size, Object.keys(exp.files).length); }
    console.log(`${label} applied in JS: ${files.size} files, ${members} members ${bad ? bad + ' DIFFER' : 'identical to the Python reference'} (${Date.now() - t0} ms)`);
    fails += bad ? 1 : 0;
  }
}
process.exit(fails ? 1 : 0);
