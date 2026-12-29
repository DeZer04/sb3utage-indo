// Copies the Mod Studio web app into a wrapper's bundle (the Windows app runs it offline):
//   node apps/sync-web.mjs <out dir> [--no-maker]
// --no-maker: a bundle without "Buat Karakter" (beta): its menu entry and its switch in the help stay hidden.
// The out dir mirrors docs/, so every relative link of the studio still resolves:
//   modstudio/**                    docs/modstudio, as is
//   patcher/disc/engine.js, vendor  the ISO patcher's disc engine and zstd decoder (js/disc-worker.js imports them)
//   patcher/patcher-core.js         the launcher .patch reader and VCDIFF decoder (js/vcdiff.js re-exports it)
//   assets/**                       site.css, site.js, icon.svg and fonts/ (the pages link ../assets/)
//   assets/basara/**                apps/theme: the look of tools.basaraserver.ai.id, put after the studio's stylesheets
// As on that site, links to pages that aren't in the bundle become full addresses: "../" is basaraserver.ai.id, the
// patchers and downloads stay on the GitHub site. Fails when a file that a page or a script names isn't in the bundle.
// The site files come from this worktree's docs/assets when it has the site's icon, otherwise from the first git ref
// of SITE_REF, indo/main, origin/main, main that has docs/assets/icon.svg (the live site's branch).
// The out dir is emptied first; it is a build output (ignored by git).
import { cpSync, existsSync, mkdirSync, readFileSync, rmSync, writeFileSync, readdirSync, statSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const DOCS = path.join(ROOT, 'docs');
const HOME = 'https://basaraserver.ai.id/', MAIN = 'https://dezer04.github.io/sb3utage-indo/';
const out = process.argv[2] && path.resolve(process.argv[2]);
const maker = !process.argv.includes('--no-maker');
if (!out) { console.error('usage: node apps/sync-web.mjs <out dir> [--no-maker]'); process.exit(2); }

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

cpSync(path.join(ROOT, 'apps/theme'), path.join(out, 'assets/basara'), { recursive: true });
for (const f of readdirSync(path.join(out, 'modstudio')).filter(n => n.endsWith('.html'))) {
  const p = path.join(out, 'modstudio', f);
  writeFileSync(p, readFileSync(p, 'utf8')
    .replace(/(href=")\.\.\/([^"]*)"/g, (m, a, to) => (/^(assets|modstudio)\//.test(to) ? m : `${a}${to ? MAIN + to : HOME}"`))
    .replace('</head>', '<link rel="stylesheet" href="../assets/basara/theme.css">\n</head>'));
}

if (!maker) {
  for (const [f, from, to] of [['js/charwiz.js', 'store.get(SWITCH, true) !== false', 'false'], ['index.html', '<label class="chk small"><input id="betaMaker"', '<label class="chk small" style="display:none"><input id="betaMaker"']]) {
    const p = path.join(out, 'modstudio', f), t = readFileSync(p, 'utf8');
    if (t.split(from).length !== 2) { console.error(`--no-maker: "${from}" is not in ${f} once`); process.exit(1); }
    writeFileSync(p, t.replace(from, to));
  }
}

// every file named by a page, a script or a stylesheet (relative addresses in quotes) must be in the bundle
const files = readdirSync(out, { recursive: true, withFileTypes: true }).filter(e => e.isFile()).map(e => path.join(e.parentPath, e.name)), missing = [];
for (const p of files) {
  if (!/\.(html|js|css)$/.test(p) || /[\\/]vendor[\\/]/.test(p)) continue;
  const text = readFileSync(p, 'utf8'), all = re => [...text.matchAll(re)].map(m => m[1]);
  const refs = p.endsWith('.html') ? all(/(?:src|href)="([^"#:?]+)[?#]?[^":]*"/g)
    : p.endsWith('.css') ? all(/url\(['"]?([^'")#:]+)['"]?\)/g)
      : all(/(?:from|import\(|import|importScripts\(|new URL\()\s*['"](\.[^'"]+)['"]/g);
  for (const r of refs) {
    const to = path.resolve(path.dirname(p), r);
    if (!existsSync(to) || (statSync(to).isDirectory() && !existsSync(path.join(to, 'index.html')))) missing.push(`${path.relative(out, p)}: ${r}`);
  }
}
if (missing.length) { console.error('Not in the bundle:\n  ' + missing.join('\n  ')); process.exit(1); }

let commit = 'unknown';
try { commit = git('rev-parse', '--short', 'HEAD').toString().trim(); } catch { /* not a git checkout */ }
writeFileSync(path.join(out, 'bundle.json'), JSON.stringify({ commit, maker, assets: assetsFrom, built: new Date().toISOString() }, null, 1));

let n = 0, bytes = 0;
const count = d => { for (const e of readdirSync(d)) { const p = path.join(d, e), s = statSync(p); if (s.isDirectory()) count(p); else { n++; bytes += s.size; } } };
count(out);
console.log(`sync-web: ${n} files, ${(bytes / 1048576).toFixed(1)} MiB -> ${out} (studio ${commit}, assets from ${assetsFrom}${maker ? '' : ', without Buat Karakter'})`);
