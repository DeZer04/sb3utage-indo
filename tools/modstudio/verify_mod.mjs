// Checks a .sb3umod package for data that would crash the game (the same verifier as docs/modstudio/verify.html):
//   node tools/modstudio/verify_mod.mjs [GAME_FILES_DIR] mod.sb3umod [--json] [--timeout SECONDS]
// Without the game only the package's own structure is checked (at best a risk when it changes the game's files).
// GAME_FILES_DIR: the original Japanese disc's files/ folder (Dolphin: Extract Entire Disc), holding nativeWii/.
// Exit code: 0 no known crash cause found, 1 risk (play it first), 2 crash finding, 3 the check could not run.
import { readFileSync, existsSync, readdirSync, statSync, openSync, readSync, closeSync } from 'node:fs';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { MapGame } from '../../docs/modstudio/js/game.js';
import { runVerify } from '../../docs/modstudio/js/verify-run.js';
import { reportText } from '../../docs/modstudio/js/verify.js';

/** an extracted disc folder as the verifier's game (files are only listed when a folder is asked for) */
export function folderGame(root, original = null) {
  const at = p => path.join(root, ...p.split('/'));
  const g = new MapGame(async p => (existsSync(at(p)) && statSync(at(p)).isFile() ? new Uint8Array(readFileSync(at(p))) : null), [],
    async p => {                                    // only an ARC's table, not the whole file
      if (!existsSync(at(p))) return null;
      const fd = openSync(at(p), 'r');
      try {
        const h = new Uint8Array(8);
        if (readSync(fd, h, 0, 8, 0) < 8) return null;
        const t = new Uint8Array(8 + 80 * ((h[6] << 8) | h[7]));
        readSync(fd, t, 0, t.length, 0);
        return t;
      } finally { closeSync(fd); }
    });
  g.original = original;                            // a folder can't prove that it is the original disc
  g.list = dir => (existsSync(at(dir)) ? readdirSync(at(dir), { withFileTypes: true }).map(e => ({ name: e.name, dir: e.isDirectory() })) : []);
  return g;
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const args = process.argv.slice(2), json = args.includes('--json'), i = args.indexOf('--timeout');
  const timeout = i >= 0 ? 1000 * +args[i + 1] : 60000;
  const names = args.filter((a, k) => !a.startsWith('--') && !(i >= 0 && k === i + 1)), file = names.pop(), root = names.pop();
  if (!file || !(timeout > 0)) { console.error('node tools/modstudio/verify_mod.mjs [GAME_FILES_DIR] mod.sb3umod [--json] [--timeout SECONDS]'); process.exit(3); }
  if (root && !existsSync(path.join(root, 'nativeWii'))) { console.error(`${root}: no nativeWii/ here (choose the files/ folder of the extracted disc)`); process.exit(3); }
  try {
    const r = await runVerify(new Uint8Array(readFileSync(file)), root ? folderGame(root) : null, { timeout });
    console.log(json ? JSON.stringify(r, null, 1) : reportText(r));
    process.exitCode = { ok: 0, risk: 1, crash: 2 }[r.verdict];
  } catch (e) { console.error(e.message); process.exitCode = 3; }
}
