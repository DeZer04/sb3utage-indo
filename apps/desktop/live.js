// "Tes di game": the studio's unsaved mod in SB3Utage for PC, kept up to date while the modder works.
//
// The game side is SB3UtageLauncher.exe --live <session> (pc-launcher LiveSession, beside SB3Utage.exe), which runs the
// game with a profile of its own (the player's settings and a copy of their saves; never their data folder) and the
// mod merged the way Play merges mods. This module only makes the session folder and writes the studio's state into
// it; nothing else on the disk is written, and nothing listens on the network:
//   %TEMP%\SB3Utage-Mod-Studio-live\<session>\
//     session.json      protocol 1, the profile folder, copy_saves, lang
//     requests\         <n>.sb3umod (the mod's files now) or <n>.none (no files), stop     -> the launcher
//     textures\         the live texture pack (Dolphin names), first of the game's packs
//     live\cmd\s<n>.cmd "op=textures": the game indexes the pack again (runtime live_preview.cpp); "op=reload": the
//                       game makes its battle again, which loads the swapped files ("Muat ulang karakter")
//     launcher.json, live\status.txt                                                  <- read twice a second
// The profile is %LOCALAPPDATA%\SB3Utage Mod Studio\live-profile (kept: its shader cache makes the next start quick).
// A session ends when the game is closed, on Hentikan, or when the app quits; its folder is deleted then, and stale
// ones (a crash) at the next start.
'use strict';
const { app, dialog, ipcMain, shell } = require('electron');
const fs = require('node:fs');
const fsp = fs.promises;
const path = require('node:path');
const os = require('node:os');
const { spawn, execFileSync } = require('node:child_process');

const NAME_RE = /^tex1_\d{1,4}x\d{1,4}(?:_m)?_[0-9a-f]{16}(?:_(?:[0-9a-f]{16}|\$))?_\d{1,2}(?:_mip\d{1,2})?\.png$/;
const MAX_PACKAGE = 512 * 1024 * 1024, MAX_PNG = 64 * 1024 * 1024, MAX_FILES = 4000;
const ORIGIN = 'sb3ums://app/modstudio/';
const root = () => path.join(os.tmpdir(), 'SB3Utage-Mod-Studio-live');
const profileDir = () => path.join(process.env.LOCALAPPDATA || app.getPath('userData'), 'SB3Utage Mod Studio', 'live-profile');
const settingsFile = () => path.join(app.getPath('userData'), 'live.json');

let getWin = () => null;
let S = null;            // the session: {dir, pid, child, seq, ended, code, last, error, stopping}
let quitting = false;
const supportCache = new Map();

function readSettings() { try { return JSON.parse(fs.readFileSync(settingsFile(), 'utf8')); } catch { return {}; } }
function writeSettings(s) { fs.mkdirSync(path.dirname(settingsFile()), { recursive: true }); fs.writeFileSync(settingsFile(), JSON.stringify(s, null, 1)); }

/** whether the program holds `text` as a UTF-16 string (the runtime's L"BASARA_LIVE_DIR": it has the live preview) */
async function exeHas(file, text) {
  const needle = Buffer.from(text + '\0', 'utf16le');
  const fh = await fsp.open(file, 'r');
  try {
    const buf = Buffer.alloc(8 * 1024 * 1024);
    let pos = 0, keep = 0;
    for (;;) {
      const { bytesRead } = await fh.read(buf, keep, buf.length - keep, pos);
      if (!bytesRead) return false;
      const end = keep + bytesRead;
      if (buf.subarray(0, end).indexOf(needle) >= 0) return true;
      pos += bytesRead;
      keep = Math.min(needle.length - 1, end);
      buf.copy(buf, 0, end - keep, end);
    }
  } finally { await fh.close(); }
}

async function describe(exe) {
  const out = { exe: exe || '', launcher: '', supported: false, why: '', running: !!(S && !S.ended), profile: profileDir() };
  if (!exe) { out.why = 'Pilih SB3Utage.exe (SB3Utage untuk PC) dulu.'; return out; }
  if (!fs.existsSync(exe)) { out.why = 'SB3Utage.exe tidak ditemukan lagi. Pilih ulang.'; return out; }
  const launcher = path.join(path.dirname(exe), 'SB3UtageLauncher.exe');
  if (!fs.existsSync(launcher)) { out.why = 'SB3UtageLauncher.exe tidak ada di folder SB3Utage.exe.'; return out; }
  out.launcher = launcher;
  const st = fs.statSync(exe), key = `${exe}|${st.size}|${st.mtimeMs}`;
  // the answer is kept in live.json for this exe (size and time), so the ~370 MB program is read once, not at each start
  const saved = readSettings();
  if (!supportCache.has(key) && saved.checked === key) supportCache.set(key, !!saved.supported);
  if (!supportCache.has(key)) {
    supportCache.set(key, await exeHas(exe, 'BASARA_LIVE_DIR').catch(() => false));
    writeSettings({ ...readSettings(), checked: key, supported: supportCache.get(key) });
  }
  out.supported = supportCache.get(key);
  if (!out.supported) out.why = 'SB3Utage ini belum punya pratinjau langsung untuk Mod Studio (butuh SB3Utage untuk PC 1.0.9 atau lebih baru).';
  return out;
}

// ------------------------------------------------------------------------------------------------ the session folder
const inSession = (...p) => path.join(S.dir, ...p);
const seq = () => String(++S.seq).padStart(6, '0');

/** written beside and renamed: the launcher and the game never see half a file */
function writeWhole(file, bytes) {
  const tmp = file + '.part';
  fs.writeFileSync(tmp, bytes);
  fs.renameSync(tmp, file);
}

function writeTextures(files, removed, reload) {
  const names = Object.keys(files || {});
  if (names.length > MAX_FILES || (removed || []).length > MAX_FILES) throw new Error('Terlalu banyak tekstur sekaligus.');
  for (const n of [...names, ...(removed || [])]) if (typeof n !== 'string' || !NAME_RE.test(n)) throw new Error('Nama tekstur tidak sah: ' + n);
  for (const n of names) {
    const b = files[n];
    if (!ArrayBuffer.isView(b) || b.byteLength > MAX_PNG) throw new Error('Tekstur tidak sah: ' + n);
    writeWhole(inSession('textures', n), b);
  }
  for (const n of removed || []) fs.rmSync(inSession('textures', n), { force: true });
  if (reload && (names.length || (removed || []).length)) writeWhole(inSession('live', 'cmd', 's' + seq() + '.cmd'), 'op=textures\n');
}

/** the request's name (launcher.json shows it as "request" once the launcher takes it) */
function writeRequest(bytes) {
  const name = seq();
  if (bytes == null) { fs.writeFileSync(inSession('requests', name + '.none'), ''); return name; }
  if (!ArrayBuffer.isView(bytes) || bytes.byteLength > MAX_PACKAGE) throw new Error('Paket tidak sah.');
  writeWhole(inSession('requests', name + '.sb3umod'), bytes);
  return name;
}

/** "Muat ulang karakter": the game makes its battle again, which loads the swapped files (runtime live_preview.cpp) */
function writeReload() {
  writeWhole(inSession('live', 'cmd', 's' + seq() + '.cmd'), 'op=reload\n');
}

function readKv(file) {
  const out = {};
  try { for (const line of fs.readFileSync(file, 'utf8').split(/\r?\n/)) { const i = line.indexOf('='); if (i > 0) out[line.slice(0, i)] = line.slice(i + 1); } } catch { return null; }
  return out;
}
function readJson(file) { try { return JSON.parse(fs.readFileSync(file, 'utf8')); } catch { return null; } }

function snapshot() {
  if (!S) return { running: false, ended: false };
  return { running: !S.ended, ended: S.ended, code: S.code, error: S.error || '', stopping: !!S.stopping,
    launcher: S.last && S.last.launcher, game: S.last && S.last.game };
}
let lastSent = '';
function send() {
  const s = snapshot(), text = JSON.stringify(s), w = getWin();
  if (text === lastSent || !w || w.isDestroyed()) return;
  lastSent = text;
  w.webContents.send('live:status', s);
}
function poll() {
  if (!S || S.ended) return;
  S.last = { launcher: readJson(inSession('launcher.json')) || (S.last && S.last.launcher), game: readKv(inSession('live', 'status.txt')) || (S.last && S.last.game) };
  send();
}

function removeDir(dir, tries = 10) {
  try { fs.rmSync(dir, { recursive: true, force: true }); } catch { if (tries > 0) setTimeout(() => removeDir(dir, tries - 1), 1000); }
}

function ended(code) {
  if (!S || S.ended) return;
  poll();
  S.ended = true; S.code = code;
  clearInterval(S.timer);
  const fin = readJson(inSession('launcher.json'));
  if (fin) S.last = { ...(S.last || {}), launcher: fin };
  send();
  removeDir(S.dir);
}

function killTree(pid) {
  try { execFileSync('taskkill', ['/PID', String(pid), '/T', '/F'], { stdio: 'ignore', windowsHide: true }); } catch { /* gone already */ }
}

function alive(pid) { try { process.kill(pid, 0); return true; } catch (e) { return e.code === 'EPERM'; } }

/** sessions a crash left behind: their launcher is gone */
function cleanStale() {
  let dirs = [];
  try { dirs = fs.readdirSync(root()); } catch { return; }
  for (const d of dirs) {
    const dir = path.join(root(), d), j = readJson(path.join(dir, 'launcher.json'));
    if (S && S.dir === dir) continue;
    if (j && j.launcher_pid && alive(j.launcher_pid) && j.state !== 'ended' && j.state !== 'failed') continue;
    removeDir(dir, 2);
  }
}

// ------------------------------------------------------------------------------------------------ the calls
async function start(opts) {
  if (S && !S.ended) throw new Error('Game pratinjau sudah berjalan.');
  const cfg = await describe(readSettings().exe);
  if (!cfg.supported) throw new Error(cfg.why);
  opts = opts || {};
  const dir = path.join(root(), 's' + Date.now().toString(36) + '-' + process.pid);
  S = { dir, seq: 0, ended: false, code: null, last: null, error: '', stopping: false };
  for (const d of ['requests', 'textures', path.join('live', 'cmd')]) fs.mkdirSync(path.join(dir, d), { recursive: true });
  fs.writeFileSync(path.join(dir, 'session.json'), JSON.stringify({ protocol: 1, profile: profileDir(), copy_saves: opts.copySaves !== false, lang: 'id', studio: app.getVersion() }, null, 1));
  writeTextures(opts.textures || {}, [], false);
  if (opts.package) writeRequest(opts.package);
  const child = spawn(cfg.launcher, ['--live', dir, '--live-parent', String(process.pid)], { cwd: path.dirname(cfg.launcher), stdio: 'ignore', windowsHide: true });
  S.child = child; S.pid = child.pid;
  const mine = S;
  child.on('exit', code => { if (S === mine) ended(code); });
  child.on('error', err => { if (S === mine) { S.error = 'SB3UtageLauncher.exe tidak bisa dijalankan: ' + err.message; ended(-1); } });
  S.timer = setInterval(poll, 500);
  poll();
  return snapshot();
}

function stop() {
  if (!S || S.ended) return snapshot();
  S.stopping = true;
  try { fs.writeFileSync(inSession('requests', 'stop'), ''); } catch { /* the launcher's folder is gone: it ends anyway */ }
  const mine = S;
  setTimeout(() => { if (!mine.ended && mine.pid) killTree(mine.pid); }, 8000);
  send();
  return snapshot();
}

function fromStudio(e) {
  const url = (e.senderFrame && e.senderFrame.url) || '';
  if (!url.startsWith(ORIGIN)) throw new Error('not the studio');
}

function init(getWindow) {
  getWin = getWindow;
  const handle = (ch, fn) => ipcMain.handle(ch, async (e, ...a) => { fromStudio(e); return fn(...a); });
  handle('live:config', () => describe(readSettings().exe));
  handle('live:pick', async () => {
    const w = getWin();
    const r = await dialog.showOpenDialog(w, { title: 'Pilih SB3Utage.exe', properties: ['openFile'], defaultPath: readSettings().exe || undefined,
      filters: [{ name: 'SB3Utage untuk PC', extensions: ['exe'] }] });
    if (r.canceled || !r.filePaths.length) return null;
    writeSettings({ ...readSettings(), exe: r.filePaths[0] });
    return describe(r.filePaths[0]);
  });
  handle('live:start', opts => start(opts));
  handle('live:textures', (files, removed) => {
    if (!S || S.ended) throw new Error('Game pratinjau tidak berjalan.');
    writeTextures(files, removed, true);
    return true;
  });
  handle('live:apply', bytes => {
    if (!S || S.ended) throw new Error('Game pratinjau tidak berjalan.');
    return writeRequest(bytes);
  });
  handle('live:reload', () => {
    if (!S || S.ended) throw new Error('Game pratinjau tidak berjalan.');
    writeReload();
    return true;
  });
  handle('live:stop', () => stop());
  handle('live:status', () => { poll(); return snapshot(); });
  handle('live:openProfile', () => shell.openPath(profileDir()));

  app.on('before-quit', e => {
    if (quitting || !S || S.ended) return;
    e.preventDefault();
    quitting = true;
    stop();
    const mine = S, t0 = Date.now();
    const wait = setInterval(() => {
      if (mine.ended || Date.now() - t0 > 6000) {
        clearInterval(wait);
        if (!mine.ended && mine.pid) { killTree(mine.pid); ended(-1); }
        app.quit();
      }
    }, 200);
  });
  setTimeout(cleanStale, 3000);
}

module.exports = { init };
