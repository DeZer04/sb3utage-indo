// SB3Utage Mod Studio for Windows: the web studio (docs/modstudio, copied into web/ by ../sync-web.mjs at build time)
// in an Electron window, fully offline.
// - The files are served from the app over a private scheme, sb3ums://app/ (standard + secure: ES modules, workers,
//   IndexedDB and the File System Access API behave as on https). The origin never changes, so the theme, the
//   texture index cache and "Buka lagi" (the last folder / disc handle) survive restarts.
// - Opening the game and saving need no bridge: Chromium's own showDirectoryPicker / showOpenFilePicker open the
//   Windows dialogs, and every download (a.download of a blob: URL) asks where to save with the Windows save dialog.
// - Links outside the studio open in the default browser: the site's other pages (home, patchers) on the live site,
//   anything else (GitHub, Telegram) as is.
// - Unsaved edits: the studio's beforeunload guard becomes a Yes/No dialog (Electron would otherwise block silently).
// - Tes di game (live.js, preload.js): the app's one bridge, window.SB3ULive, plays the mod in SB3Utage for PC while
//   the modder edits it.
'use strict';
const { app, BrowserWindow, Menu, dialog, nativeTheme, protocol, shell, session } = require('electron');
const fs = require('node:fs');
const path = require('node:path');
const live = require('./live');

const SCHEME = 'sb3ums', ORIGIN = `${SCHEME}://app`, START = `${ORIGIN}/modstudio/`;
const LIVE = 'https://dezer04.github.io/sb3utage-indo/';
const WEB = path.join(__dirname, 'web');
const MIME = {
  '.html': 'text/html; charset=utf-8', '.js': 'text/javascript; charset=utf-8', '.mjs': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8', '.json': 'application/json', '.svg': 'image/svg+xml', '.png': 'image/png',
  '.jpg': 'image/jpeg', '.webp': 'image/webp', '.woff2': 'font/woff2', '.wasm': 'application/wasm',
  '.md': 'text/plain; charset=utf-8', '.txt': 'text/plain; charset=utf-8',
};

protocol.registerSchemesAsPrivileged([{
  scheme: SCHEME,
  privileges: { standard: true, secure: true, supportFetchAPI: true, corsEnabled: true, stream: true, codeCache: true },
}]);

async function serve(req) {
  const u = new URL(req.url);
  const parts = decodeURIComponent(u.pathname).split('/').filter(p => p && p !== '.' && p !== '..');
  let file = path.join(WEB, ...parts);
  try {
    let st = await fs.promises.stat(file);
    if (st.isDirectory()) {
      if (!u.pathname.endsWith('/')) return new Response(null, { status: 301, headers: { location: u.pathname + '/' } });
      file = path.join(file, 'index.html');
      st = await fs.promises.stat(file);
    }
    const body = await fs.promises.readFile(file);
    return new Response(body, { headers: { 'content-type': MIME[path.extname(file).toLowerCase()] || 'application/octet-stream', 'cache-control': 'no-cache' } });
  } catch {
    return new Response('Tidak ada: ' + u.pathname, { status: 404, headers: { 'content-type': 'text/plain; charset=utf-8' } });
  }
}

/** null: the app shows it; '': ignore; else the URL to open in the default browser */
function outside(url) {
  if (url.startsWith(ORIGIN + '/')) {
    const rel = url.slice(ORIGIN.length + 1);
    return rel.startsWith('modstudio/') ? null : LIVE + rel;
  }
  return /^(https?:|mailto:|tg:)/i.test(url) ? url : '';
}

let saveDir = null;
let mainWin = null;
function createWindow() {
  const icon = path.join(__dirname, 'build', 'icon.png');
  const win = new BrowserWindow({
    width: 1400, height: 880, minWidth: 360, minHeight: 480,
    title: 'SB3Utage Mod Studio',
    icon: fs.existsSync(icon) ? icon : undefined,
    backgroundColor: nativeTheme.shouldUseDarkColors ? '#111215' : '#f6f5f3',
    show: false,
    webPreferences: { contextIsolation: true, nodeIntegration: false, sandbox: true, spellcheck: false, preload: path.join(__dirname, 'preload.js') },
  });
  win.once('ready-to-show', () => win.show());
  win.on('page-title-updated', e => e.preventDefault());

  const wc = win.webContents;
  wc.on('will-navigate', (e, url) => {
    const ext = outside(url);
    if (ext === null) return;
    e.preventDefault();
    if (ext) shell.openExternal(ext);
  });
  wc.setWindowOpenHandler(({ url }) => {
    const ext = outside(url);
    if (ext === null) wc.loadURL(url); else if (ext) shell.openExternal(ext);
    return { action: 'deny' };
  });
  wc.on('will-prevent-unload', e => {
    const r = dialog.showMessageBoxSync(win, {
      type: 'warning', buttons: ['Tinggalkan', 'Batal'], defaultId: 1, cancelId: 1, noLink: true,
      title: 'SB3Utage Mod Studio', message: 'Perubahan mod belum diekspor.',
      detail: 'Kalau ditinggalkan, perubahan yang belum diekspor ke paket akan hilang.',
    });
    if (r === 0) e.preventDefault();
  });
  wc.on('before-input-event', (e, k) => {
    if (k.type !== 'keyDown') return;
    const ctrl = k.control || k.meta;
    if (k.key === 'F11') { win.setFullScreen(!win.isFullScreen()); e.preventDefault(); }
    else if (k.key === 'F12' || (ctrl && k.shift && k.key.toLowerCase() === 'i')) { wc.toggleDevTools(); e.preventDefault(); }
    else if (ctrl && !k.shift && (k.key === '=' || k.key === '+')) { wc.setZoomLevel(wc.getZoomLevel() + 0.5); e.preventDefault(); }
    else if (ctrl && !k.shift && k.key === '-') { wc.setZoomLevel(wc.getZoomLevel() - 0.5); e.preventDefault(); }
    else if (ctrl && !k.shift && k.key === '0') { wc.setZoomLevel(0); e.preventDefault(); }
    else if (k.alt && k.key === 'ArrowLeft' && wc.navigationHistory.canGoBack()) { wc.navigationHistory.goBack(); e.preventDefault(); }
  });
  win.loadURL(START);
  mainWin = win;
  return win;
}

app.whenReady().then(() => {
  protocol.handle(SCHEME, serve);
  live.init(() => mainWin);
  Menu.setApplicationMenu(null);
  session.defaultSession.on('will-download', (e, item) => {
    const name = item.getFilename();
    item.setSaveDialogOptions({ title: 'Simpan ' + name, defaultPath: path.join(saveDir || app.getPath('downloads'), name) });
    item.once('done', (_, state) => { if (state === 'completed') saveDir = path.dirname(item.getSavePath()); });
  });
  createWindow();
  app.on('activate', () => { if (!BrowserWindow.getAllWindows().length) createWindow(); });
});
app.on('window-all-closed', () => app.quit());
