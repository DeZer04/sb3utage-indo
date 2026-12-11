// Copies the Mod Studio web app into a wrapper's bundle (the Windows and Android apps run it offline):
//   node apps/sync-web.mjs <out dir>
// The out dir mirrors docs/, so every relative link of the studio still resolves:
//   modstudio/**                    docs/modstudio, as is
//   patcher/disc/engine.js, vendor  the ISO patcher's disc engine and zstd decoder (js/disc-worker.js imports them)
//   patcher/patcher-core.js         the launcher .patch reader and VCDIFF decoder (js/vcdiff.js re-exports it)
//   assets/**                       site.css, site.js, icon.svg and fonts/ (index.html and panduan.html link ../assets/)
// The site files come from this worktree's docs/assets when it has the site's icon, otherwise from the first git ref
// of SITE_REF, indo/main, origin/main, main that has docs/assets/icon.svg (the live site's branch).
// The out dir is emptied first; it is a build output (ignored by git).
import { cpSync, existsSync, mkdirSync, rmSync, writeFileSync, readdirSync, statSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const DOCS = path.join(ROOT, 'docs');
const out = process.argv[2] && path.resolve(process.argv[2]);
if (!out) { console.error('usage: node apps/sync-web.mjs <out dir>'); process.exit(2); }

const git = (...a) => execFileSync('git', a, { cwd: ROOT, encoding: 'buffer', stdio: ['ignore', 'pipe', 'ignore'] });
rmSync(out, { recursive: true, force: true });
mkdirSync(out, { recursive: true });

cpSync(path.join(DOCS, 'modstudio'), path.join(out, 'modstudio'), { recursive: true });
for (const f of ['patcher-core.js', 'disc/engine.js', 'disc/vendor/fzstd.js', 'disc/vendor/LICENSE-fzstd.txt']) {
  mkdirSync(path.dirname(path.join(out, 'patcher', f)), { recursive: true });
  cpSync(path.join(DOCS, 'patcher', f), path.join(out, 'patcher', f));
}

let assetsFrom;
if (existsSync(path.join(DOCS, 'assets/icon.svg'))) {
  cpSync(path.join(DOCS, 'assets'), path.join(out, 'assets'), { recursive: true, filter: s => !/\.(jpe?g)$/i.test(s) });
  assetsFrom = 'docs/assets';
} else {
  const refs = [process.env.SITE_REF, 'indo/main', 'origin/main', 'main'].filter(Boolean);
  const ref = refs.find(r => { try { git('cat-file', '-e', `${r}:docs/assets/icon.svg`); return true; } catch { return false; } });
  if (!ref) { console.error('No site assets: docs/assets/icon.svg is in neither the worktree nor ' + refs.join(', ')); process.exit(1); }
  const files = git('ls-tree', '-r', '--name-only', ref, 'docs/assets').toString().split('\n').filter(f => f && !/\.(jpe?g)$/i.test(f));
  for (const f of files) {
    const dst = path.join(out, f.slice('docs/'.length));
    mkdirSync(path.dirname(dst), { recursive: true });
    writeFileSync(dst, git('show', `${ref}:${f}`));
  }
  assetsFrom = `${ref}:docs/assets`;
}

let commit = 'unknown';
try { commit = git('rev-parse', '--short', 'HEAD').toString().trim(); } catch { /* not a git checkout */ }
writeFileSync(path.join(out, 'bundle.json'), JSON.stringify({ commit, assets: assetsFrom, built: new Date().toISOString() }, null, 1));

let n = 0, bytes = 0;
const count = d => { for (const e of readdirSync(d)) { const p = path.join(d, e), s = statSync(p); if (s.isDirectory()) count(p); else { n++; bytes += s.size; } } };
count(out);
console.log(`sync-web: ${n} files, ${(bytes / 1048576).toFixed(1)} MiB -> ${out} (studio ${commit}, assets from ${assetsFrom})`);
