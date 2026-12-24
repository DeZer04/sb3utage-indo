// SB3Utage Mod Studio for Windows: the web studio (docs/modstudio, copied into web/ by ../sync-web.mjs at build time)
// in an Electron window, fully offline.
// - The files are served from the app over a private scheme, sb3ums://app/ (standard + secure: ES modules, workers,
//   IndexedDB and the File System Access API behave as on https). The origin never changes, so the theme, the
//   texture index cache and "Buka lagi" (the last folder / disc handle) survive restarts.
// - Opening the game and saving need no bridge: Chromium's own showDirectoryPicker / showOpenFilePicker open the
//   Windows dialogs, and every download (a.download of a blob: URL) asks where to save with the Windows save dialog.
// - Links outside the studio open in the default browser (basaraserver.ai.id, the patchers, GitHub, Telegram).
// - Unsaved edits: the studio's beforeunload guard becomes a Yes/No dialog (Electron would otherwise block silently).
// - Tes di game (live.js, preload.js): window.SB3ULive plays the mod in SB3Utage for PC while the modder edits it.
// - Kirim ke Library (preload.js: window.SB3UApp): the creator portal takes a mod straight from the studio only on
//   tools.basaraserver.ai.id, where the maker is logged in. Here the mod is saved with the Windows save dialog, then the
//   portal's "Kirim mod" page opens in the default browser; nothing is sent by the app.
// - Rekam (tab Suara) uses the microphone: the app's own page gets sound, nothing else of a computer (see allowed()).
'use strict';
const { app, BrowserWindow, Menu, dialog, ipcMain, protocol, shell, session, systemPreferences } = require('electron');
const fs = require('node:fs');
const path = require('node:path');
const live = require('./live');

const SCHEME = 'sb3ums', ORIGIN = `${SCHEME}://app`, START = `${ORIGIN}/modstudio/`;
const HOME = 'https://basaraserver.ai.id/', MAIN = 'https://dezer04.github.io/sb3utage-indo/', KIRIM = HOME + 'kreator/kirim';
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
    return rel.startsWith('modstudio/') ? null : rel ? MAIN + rel : HOME;      // sync-web.mjs makes these full addresses already
  }
  return /^(https?:|mailto:|tg:)/i.test(url) ? url : '';
}

/** What a page may ask Chromium for (Electron says yes to everything when nobody answers): only the app's own pages, and only
 *  - the microphone, for Rekam: never the camera; with Windows' own microphone switch off the page hears "not allowed" and
 *    says what to do, instead of recording silence
 *  - reading the game file or folder the user has picked ("Buka lagi" after a restart); never writing to it
 *  - putting text on the clipboard ("Salin laporan"); never reading it */
function allowed(permission, url, d) {
  if (!(url || '').startsWith(ORIGIN + '/')) return false;
  if (permission === 'media') {
    const kinds = d.mediaTypes || [d.mediaType];
    return d.isMainFrame && kinds.length > 0 && kinds.every(k => k === 'audio') && systemPreferences.getMediaAccessStatus('microphone') !== 'denied';
  }
  if (permission === 'fileSystem') return d.fileAccessType !== 'writable';          // the checks name only the origin
  return permission === 'clipboard-sanitized-write';
}

let saveDir = null;
let mainWin = null;

/** "Kirim ke Library": save the package, then open the portal's page; the file's path, or null when cancelled */
let sentFile = '';
function initLibrary() {
  const handle = (ch, fn) => ipcMain.handle(ch, (e, ...a) => {
    if (!((e.senderFrame && e.senderFrame.url) || '').startsWith(START)) throw new Error('not the studio');
    return fn(...a);
  });
  handle('app:library', async (bytes, name) => {
    if (!ArrayBuffer.isView(bytes) || typeof name !== 'string' || !name.endsWith('.sb3umod')) throw new Error('Paket tidak sah.');
    name = name.replace(/[<>:"/\\|?*\x00-\x1f]/g, '_');       // the version is free text
    const r = await dialog.showSaveDialog(mainWin, { title: 'Simpan ' + name, defaultPath: path.join(saveDir || app.getPath('downloads'), name),
      filters: [{ name: 'Mod SB3Utage', extensions: ['sb3umod'] }] });
    if (r.canceled || !r.filePath) return null;
    await fs.promises.writeFile(r.filePath, bytes);
    saveDir = path.dirname(r.filePath);
    sentFile = r.filePath;
    await shell.openExternal(KIRIM).catch(() => {});      // the page has a link as well
    return r.filePath;
  });
  handle('app:showSaved', () => { if (sentFile) shell.showItemInFolder(sentFile); });
}

function createWindow() {
  const icon = path.join(__dirname, 'build', 'icon.png');
  const win = new BrowserWindow({
    width: 1400, height: 880, minWidth: 360, minHeight: 480,
    title: 'SB3Utage Mod Studio',
    icon: fs.existsSync(icon) ? icon : undefined,
    backgroundColor: '#0c0a0b',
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
  initLibrary();
  Menu.setApplicationMenu(null);
  session.defaultSession.setPermissionRequestHandler((wc, permission, answer, d) => answer(allowed(permission, d.requestingUrl, d)));
  session.defaultSession.setPermissionCheckHandler((wc, permission, origin, d) => allowed(permission, d.requestingUrl || origin, d));
  session.defaultSession.on('will-download', (e, item) => {
    const name = item.getFilename();
    item.setSaveDialogOptions({ title: 'Simpan ' + name, defaultPath: path.join(saveDir || app.getPath('downloads'), name) });
    item.once('done', (_, state) => { if (state === 'completed') saveDir = path.dirname(item.getSavePath()); });
  });
  createWindow();
  app.on('activate', () => { if (!BrowserWindow.getAllWindows().length) createWindow(); });
});
app.on('window-all-closed', () => app.quit());
