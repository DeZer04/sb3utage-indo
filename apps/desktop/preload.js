// The desktop app's bridges for the studio page: window.SB3ULive ("Tes di game", live.js) and window.SB3UApp ("Kirim ke
// Library", main.js). Only these calls cross to the main process; every path is made or chosen there.
'use strict';
const { contextBridge, ipcRenderer } = require('electron');

contextBridge.exposeInMainWorld('SB3ULive', {
  version: 1,
  /** {exe, launcher, supported, why, running, profile} */
  config: () => ipcRenderer.invoke('live:config'),
  /** the Windows file dialog for SB3Utage.exe; the same answer as config(), or null when cancelled */
  pickGame: () => ipcRenderer.invoke('live:pick'),
  /** starts the game: {package: Uint8Array|null, textures: {name: Uint8Array}, copySaves: bool} */
  start: opts => ipcRenderer.invoke('live:start', opts),
  /** the live texture pack: PNGs to write and names to remove; the game reloads them at once */
  textures: (files, removed) => ipcRenderer.invoke('live:textures', files, removed),
  /** the mod's files as they are now (.sb3umod bytes, or null for none): swapped into the game at a quiet moment.
   *  Answers the request's name, which the launcher's status shows as "request" once it takes it. */
  apply: bytes => ipcRenderer.invoke('live:apply', bytes),
  /** "Muat ulang karakter": the game makes its battle again from its start, loading the swapped files */
  reload: () => ipcRenderer.invoke('live:reload'),
  stop: () => ipcRenderer.invoke('live:stop'),
  status: () => ipcRenderer.invoke('live:status'),
  onStatus: cb => {
    const f = (_, s) => cb(s);
    ipcRenderer.on('live:status', f);
    return () => ipcRenderer.removeListener('live:status', f);
  },
});

contextBridge.exposeInMainWorld('SB3UApp', {
  /** the Windows save dialog for the package, then the portal's "Kirim mod" page in the browser: the file's path, or null */
  library: (bytes, name) => ipcRenderer.invoke('app:library', bytes, name),
  /** the file saved last by library() in the Explorer, to drag it onto the portal's page */
  showSaved: () => ipcRenderer.invoke('app:showSaved'),
});
