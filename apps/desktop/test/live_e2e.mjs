// End-to-end test of "Tes di game" (live.js + livepreview.js + SB3UtageLauncher --live + the game), on a PC that can
// run SB3Utage for PC:
//   node test/live_e2e.mjs <SB3Utage.exe or WiiCompiled.exe> <RVZ/ISO (original JP)> <out dir> [--app <exe> | --app dev]
//        [--keys <console.log of an earlier run that drew pl021>] [--package <.sb3umod to open as the mod's files>]
//        [--reload]
// Steps: the exe is remembered as live.json would be after "Pilih SB3Utage.exe" -> the RVZ opened with the Windows
// dialog -> Matsunaga (pl028, the character select's first cursor) -> his body texture coloured -> Tes di game: Mulai
// game -> the PNGs the studio wrote are checked against the game's own texture names (--keys) -> the game is driven to
// a battle as Matsunaga (vpad.txt) -> a second colour shows live -> [--package: opened, Terapkan, the game swaps the
// files] or [--reload (with --package: opened first): Muat ulang karakter sends the files and the battle starts again
// with them] -> Hentikan: the session folder goes.
// Game frames: <out>/frames (BASARA_STATE_SHOTS, every 2 s); app shots: <out>/*.png. Needs PLAYWRIGHT_CORE.
import { createRequire } from 'node:module';
import { execFile } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url)), APPDIR = path.resolve(HERE, '..');
const args = process.argv.slice(2), flag = k => { const i = args.indexOf(k); return i >= 0 ? args.splice(i, 2)[1] : null; };
const exeArg = flag('--app'), keysLog = flag('--keys'), pkgFile = flag('--package');
const reloadRun = args.includes('--reload');
if (reloadRun) args.splice(args.indexOf('--reload'), 1);
const [gameExe, disc, out] = args;
if (!gameExe || !disc || !out) { console.error('usage: node test/live_e2e.mjs <SB3Utage.exe> <RVZ/ISO> <out dir> [--app ...] [--keys log] [--package file]'); process.exit(2); }
const require = createRequire(import.meta.url);
const { _electron } = require(process.env.PLAYWRIGHT_CORE);
const frames = path.join(out, 'frames');
fs.rmSync(out, { recursive: true, force: true });
fs.mkdirSync(frames, { recursive: true });
const LIVE_ROOT = path.join(os.tmpdir(), 'SB3Utage-Mod-Studio-live');

const env = { ...process.env, BASARA_STATE_SHOTS: frames, BASARA_STATE_SHOT_EVERY: '2', SDL_WINDOW_ACTIVATE_WHEN_SHOWN: '0' };
const unpacked = path.join(APPDIR, 'dist', 'win-unpacked', 'SB3Utage Mod Studio.exe');
const exe = exeArg === 'dev' || !exeArg && !fs.existsSync(unpacked) ? null : exeArg || unpacked;
const app = await _electron.launch(exe ? { executablePath: exe, env } : { executablePath: require('electron'), args: [APPDIR], env });
const mainPid = await app.evaluate(() => process.pid);
const userData = await app.evaluate(({ app: a }) => a.getPath('userData'));
fs.mkdirSync(userData, { recursive: true });
fs.writeFileSync(path.join(userData, 'live.json'), JSON.stringify({ exe: gameExe }, null, 1));
console.log('app:', exe || 'electron (dev)', 'main pid', mainPid, 'userData', userData);
const page = await app.firstWindow();
const errors = [];
page.on('console', m => { if (m.type() === 'error') errors.push(m.text()); });
page.on('pageerror', e => errors.push('[pageerror] ' + e.message));
const shot = async name => { await page.waitForTimeout(400); await page.screenshot({ path: path.join(out, name + '.png') }); console.log('shot', name); };
const idle = (ms = 300000) => page.waitForFunction(() => document.getElementById('busy').hidden, null, { timeout: ms });
const answer = (...a) => new Promise(res => execFile('powershell', ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', path.join(HERE, 'answer-dialog.ps1'),
  '-AppPid', String(mainPid), '-Timeout', '60', ...a], (err, o) => res(((o || '') + (err ? ' ' + err.message : '')).trim())));
const step = async (name, f) => { const t0 = Date.now(); await f(); console.log(`ok  ${name} (${((Date.now() - t0) / 1000).toFixed(1)} s)`); };
const sleep = ms => new Promise(r => setTimeout(r, ms));
// the game's file-driven pad (virtual_remote.cpp: generated/b/vpad.txt beside the program), Classic buttons in hex
const vpad = path.join(path.dirname(gameExe), 'generated', 'b', 'vpad.txt');
// (the game has the file open for a moment every 15 ms: a write or delete that meets it is tried again)
async function retry(f) { for (let k = 0; ; k++) { try { return f(); } catch (e) { if (k > 40) throw e; await sleep(5); } } }
async function press(hex, times = 1, hold = 90, gap = 450) {
  for (let i = 0; i < times; i++) {
    await retry(() => fs.writeFileSync(vpad, 'CL=' + hex)); await sleep(hold);
    await retry(() => fs.rmSync(vpad, { force: true })); await sleep(gap);
  }
}
const A = '0010', DOWN = '4000';
const liveState = () => page.evaluate(() => { const L = window.__studio.S.live.state; const s = L.status || {}; return { running: L.running, launcher: s.launcher || null, game: s.game || null, log: L.log.map(x => x.text) }; });
const session = () => { const d = fs.readdirSync(LIVE_ROOT).map(n => path.join(LIVE_ROOT, n)).filter(p => fs.statSync(p).isDirectory()); return d.sort((a, b) => fs.statSync(b).mtimeMs - fs.statSync(a).mtimeMs)[0]; };
async function recolour(hue) {
  await page.click('.tab[data-tab="tex"]');
  const body = page.locator('.tex-item:has-text("_BM")');
  await ((await body.count()) ? body.first() : page.locator('.tex-item').first()).click();
  await idle();
  await page.evaluate(h => {
    const c = document.getElementById('colorize'); c.checked = true; c.dispatchEvent(new Event('change', { bubbles: true }));
    for (const [id, v] of [['hue', h], ['sat', 100]]) { const e = document.getElementById(id); e.value = String(v); e.dispatchEvent(new Event('input', { bubbles: true })); }
  }, hue);
  await page.click('#applyBtn');
  await idle();
}

let fail = 0, dir = null;
try {
  await page.waitForFunction(() => !!window.__studio, null, { timeout: 30000 });
  await page.setViewportSize({ width: 1400, height: 860 }).catch(() => {});

  await step('open the RVZ with the Windows dialog', async () => {
    const dlg = answer('-Folder', disc);
    await page.click('label:has(#pickDisc)');
    console.log('    dialog:', await dlg);
    await page.waitForFunction(() => window.__studio.S.game && window.__studio.S.game.kind === 'disc', null, { timeout: 180000 });
    await idle();
    console.log('    game:', await page.textContent('#gameLabel'), '| original:', await page.evaluate(() => window.__studio.S.game.original));
  });
  await step('Matsunaga + his body coloured', async () => {
    await page.click('.char[data-pl="pl028"] > button');
    await page.click('.char[data-pl="pl028"] .models button[data-path$="pl028_model.arc"]');
    await idle();
    await recolour(300);
    console.log('    edited:', await page.evaluate(() => [...window.__studio.S.hd.keys()].join(', ')));
  });
  await shot('live-01-recolour');

  await step('Tes di game: panel and config', async () => {
    await page.click('#liveChip');
    await page.waitForFunction(() => !document.getElementById('liveStart').disabled, null, { timeout: 60000 });
    console.log('    exe:', await page.textContent('#liveExe'), '| state:', (await page.textContent('#liveState')).trim());
  });
  await shot('live-02-panel');

  await step('Mulai game: launcher + game, the textures written', async () => {
    await page.click('#liveStart');
    await page.waitForFunction(() => { const L = window.__studio.S.live.state; return L.running && L.status && L.status.game && +L.status.game.frames > 0; }, null, { timeout: 180000 });
    dir = session();
    const pngs = fs.readdirSync(path.join(dir, 'textures')).filter(n => n.endsWith('.png'));
    console.log('    session', dir, '|', pngs.length, 'PNG:', pngs.slice(0, 4).join(' '));
    if (!pngs.length) throw new Error('no texture written');
    if (keysLog) {
      const keys = new Set([...fs.readFileSync(keysLog, 'utf8').matchAll(/texture key (tex1_\S+?)\.(?:dds|png)\s/g)].map(m => m[1]));
      // the game's key has no "_m" (aurora reads it and leaves it out of the key, as Dolphin does); a texture that run
      // never drew can't be checked, so this only reports
      const base = pngs.filter(n => !/_mip\d+\.png$/.test(n)).map(n => n.replace(/\.png$/, '').replace(/^(tex1_\d+x\d+)_m_/, '$1_'));
      const hit = base.filter(n => keys.has(n));
      console.log(`    names the game reported (${keys.size} keys): ${hit.length}/${base.length} match`, base.filter(n => !keys.has(n)).join(' '));
    }
    console.log('    status:', JSON.stringify((await liveState()).launcher));
  });
  await shot('live-03-running');

  await step('game: to a battle as Matsunaga', async () => {
    await sleep(25000); await press(A); await sleep(12000);       // strap, title
    await press(A); await sleep(5000);                             // main menu
    await press(DOWN, 4); await press(A); await sleep(8000);       // Jiyuu Kassen -> character select (Matsunaga first)
    await press(A); await sleep(8000); await press(A); await sleep(8000); await press(A); await sleep(8000);  // him, difficulty, stage
    await press(A); await sleep(6000); await press(A); await sleep(35000);                                     // sortie, yes
  });
  await step('a second colour shows live in the battle', async () => {
    const before = +(await liveState()).game.texture_reloads;
    await recolour(120);
    await page.waitForFunction(b => { const g = window.__studio.S.live.state.status.game; return g && +g.texture_reloads > b; }, before, { timeout: 30000 });
    await sleep(3000);
    console.log('    texture reloads', before, '->', (await liveState()).game.texture_reloads);
  });
  await shot('live-04-second-recolour');

  if (pkgFile && !reloadRun) await step('model: a package opened, Terapkan, the game swaps the files', async () => {
    await page.evaluate(() => window.__studio.go('mod'));
    await page.setInputFiles('#openPkg', pkgFile);
    await idle();
    await page.click('#liveChip').catch(() => {});
    if (await page.isHidden('#livePanel')) await page.click('#liveChip');
    const applied = (await liveState()).launcher.applied || 0;
    await page.click('#liveApply');
    await idle();
    await page.waitForFunction(a => { const l = window.__studio.S.live.state.status.launcher; return l && (l.applied > a || (l.message && l.state === 'running')); }, applied, { timeout: 120000 });
    const s = await liveState();
    console.log('    launcher:', s.launcher.state, s.launcher.result, 'files', JSON.stringify(s.launcher.files), 'failed', JSON.stringify(s.launcher.failed), s.launcher.message || '');
    if (!(s.launcher.files || []).length) throw new Error('no file swapped');
  });
  if (pkgFile && !reloadRun) await shot('live-05-model');

  // --reload: "Muat ulang karakter", one click: the package's files are sent first (as Terapkan), then the game starts
  // the battle again and loads them from the disc
  if (reloadRun) await step('Muat ulang karakter: the files sent, the battle started again with them', async () => {
    if (pkgFile) {
      await page.evaluate(() => window.__studio.go('mod'));
      await page.setInputFiles('#openPkg', pkgFile);
      await idle();
    }
    if (await page.isHidden('#livePanel')) await page.click('#liveChip');
    // the menus are slower on some runs: A again until the game's status shows a mission (pressing A in a battle attacks)
    for (let k = 0; k < 8 && !/aMission/.test(((await liveState()).game || {}).areas || ''); k++) { await press(A); await sleep(8000); }
    await page.waitForFunction(() => { const b = document.getElementById('liveReload'); return b && !b.hidden && !b.disabled; }, null, { timeout: 60000 });
    await shot('live-05-reload-button');
    const g0 = (await liveState()).game;
    console.log('    before: areas', g0.areas, '| files_shown', g0.files_shown, '| reload', g0.reload);
    await page.click('#liveReload');
    await page.waitForFunction(() => { const g = window.__studio.S.live.state.status.game; return g && (g.reload === 'running' || g.reload === 'refused'); }, null, { timeout: 180000 });
    const l = (await liveState()).launcher;
    console.log('    launcher:', l.state, l.result, 'files', JSON.stringify(l.files), 'failed', JSON.stringify(l.failed));
    await page.waitForFunction(() => { const g = window.__studio.S.live.state.status.game; return g && (g.reload === 'done' || g.reload === 'refused'); }, null, { timeout: 180000 });
    const s = await liveState();
    console.log('    after: reload', s.game.reload, '|', s.game.reload_detail, '| files_shown', s.game.files_shown, '| log:', JSON.stringify(s.log.slice(0, 5)));
    if (s.game.reload !== 'done') throw new Error('reload ' + s.game.reload + ': ' + s.game.reload_detail);
    if (pkgFile && !(l.files || []).length) throw new Error('no file swapped before the reload');
  });
  if (reloadRun) await shot('live-06-reloaded');

  await step('Hentikan: the game ends, the session folder goes', async () => {
    await page.click('#liveStop');
    await page.waitForFunction(() => !window.__studio.S.live.state.running, null, { timeout: 60000 });
    for (let i = 0; i < 20 && fs.existsSync(dir); i++) await sleep(500);
    console.log('    session folder', fs.existsSync(dir) ? 'STILL THERE' : 'removed', '| log:', JSON.stringify((await liveState()).log.slice(0, 6)));
    if (fs.existsSync(dir)) throw new Error('session folder left');
  });
  await shot('live-06-stopped');
  // no unsaved-changes question at the close
  await page.evaluate(() => { window.__studio.S.edits.clear(); window.__studio.S.hd.clear(); });
} catch (e) {
  fail = 1;
  console.error('FAIL', e.message);
  await page.evaluate(() => { window.__studio.S.edits.clear(); window.__studio.S.hd.clear(); }).catch(() => {});
  await page.screenshot({ path: path.join(out, 'live-fail.png') }).catch(() => {});
  try { console.error('live state:', JSON.stringify(await liveState())); } catch { /* the page is gone */ }
}
console.log('page errors:', errors.length ? errors : 'none');
await app.close();
process.exit(fail);
