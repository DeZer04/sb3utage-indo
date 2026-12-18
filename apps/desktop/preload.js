// The desktop app's one bridge: "Tes di game" (live.js) for the studio page, as window.SB3ULive. Only these calls cross
// to the main process; every path is made there, inside the live session's folder.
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
  /** the mod's files as they are now (.sb3umod bytes, or null for none): swapped into the game at a quiet moment */
  apply: bytes => ipcRenderer.invoke('live:apply', bytes),
  stop: () => ipcRenderer.invoke('live:stop'),
  status: () => ipcRenderer.invoke('live:status'),
  onStatus: cb => {
    const f = (_, s) => cb(s);
    ipcRenderer.on('live:status', f);
    return () => ipcRenderer.removeListener('live:status', f);
  },
});
