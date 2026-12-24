# SB3Utage Mod Studio for Windows

The web Mod Studio (`docs/modstudio`) as a Windows app that works offline: an Electron window (Chromium), so the
File System Access API, WebGL, workers and IndexedDB behave exactly as in Chrome or Edge, with no bridge code.

## Build

Needs Node 20+. Keep the big caches off C: if it is full:

```sh
cd apps/desktop
export npm_config_cache='F:\npm-cache' electron_config_cache='F:\electron-cache' ELECTRON_BUILDER_CACHE='F:\electron-builder-cache'
npm ci
npm start          # copies the studio into web/ (../sync-web.mjs), then runs it
npm run dist       # dist/SB3Utage-Mod-Studio-<version>-portable.exe and -win-x64.zip
```

`npm run sync` (part of both) copies `docs/modstudio` plus the few site files it links (`docs/patcher/patcher-core.js`,
`docs/patcher/disc/`, `docs/assets/`) into `web/`. When this branch has no site icon and fonts in `docs/assets`, they
come from the live site's branch (`SITE_REF`, default `indo/main`). It also does what the build of
tools.basaraserver.ai.id does with the same folder: that site's look (`apps/theme`, a copy of its theme.css and fonts)
goes after the studio's stylesheets, and links to pages outside the bundle become full addresses. It fails when a file
that a page or a script names is missing. `web/`, `dist/` and `node_modules/` are not in git.

The version is `package.json` `version`; the icon is `build/icon.ico` / `icon.png`, rendered from the site's
`assets/icon.svg` by `../tools/make-icons.mjs`. The exe is not code-signed (SmartScreen may warn on first start).

## How it works (`main.js`)

- The files are served from the app over `sb3ums://app/` (a standard, secure scheme): ES modules, workers and storage
  work as on https, and the origin never changes, so the theme, the texture index and "Buka lagi" survive restarts.
- Opening the game: Chromium's own `showDirectoryPicker()` / `showOpenFilePicker()` open the Windows dialogs (folder
  from Dolphin's Extract Entire Disc, or an RVZ/ISO).
- Saving: every export (`.sb3umod`, Riivolution zip, PNG, `.glb`, HD texture zip) is a normal download; the app asks
  where to save with the Windows Save As dialog and remembers the last folder.
- Links outside the studio open in the default browser (basaraserver.ai.id, the patchers on the GitHub site).
- Kirim ke Library: the creator portal takes a mod straight from the studio only on tools.basaraserver.ai.id, with the
  maker's login of that browser. The app saves the .sb3umod (Save As) and opens the portal's "Kirim mod" page in the
  default browser, where the maker picks the file (`window.SB3UApp` in `preload.js`). The app itself sends nothing.
- Tes di game (`live.js`, `window.SB3ULive`): the mod in SB3Utage for PC 1.0.9 or newer while it is edited.
- Rekam (tab Suara) uses the microphone. `allowed()` answers every permission the page asks for (Electron grants all of
  them when nobody answers): sound from the microphone for the app's own page, reading the game file or folder that was
  picked, and copying text. The camera, the screen, notifications, writing files and the rest are refused. When Windows'
  own switch (Settings > Privacy > Microphone > desktop apps) is off, the page says the microphone isn't allowed.
  Sound files are decoded by Chromium; the exe's `ffmpeg.dll` has MP3 and AAC (M4A) as well.
- Unsaved edits: the studio's leave warning becomes a "Tinggalkan / Batal" dialog.
- Keys: F11 full screen, Ctrl + / - / 0 zoom, Alt+Left back (from the guide), F12 developer tools.

## Test

`node test/e2e.mjs <game folder> <shots dir> [--app dev|<exe>] [--disc <RVZ/ISO>]` drives the built app (or the dev
app) with Playwright's Electron driver: the real Windows dialogs are answered by `test/answer-dialog.ps1` (only the
app's own dialogs, by window messages). The game folder is the one that holds `nativeWii/`. `--parts` picks what runs
(default: all, a few minutes): `base` (folder, model, PNG and `.glb` through Save As, Peta, Semua Tekstur, Menu, Cutscene),
`disc` (the RVZ and its sounds, with `--disc`), `efek` (Efek, Gerakan), `model` (Ringankan, Edit bentuk, Kuas bobot),
`suara` (listening, a voice line and a song replaced, undo, export, opened again), `format` (every kind of sound file,
made with `ffmpeg` from the PATH), `rekam` (Chromium's fake microphone, and what the page may not ask for), `paket` (Buka
.sb3umod, Kirim ke Library without sending, guide, links, Periksa mod), `lagi` ("Buka lagi" after a restart), `live`
(Tes di game against a stand-in launcher, `test/fake-launcher.cs`; no game is started) and `lama` (with `--old <exe of
the version before>`: its profile and package in this version). The app is muted. Every exported `.sb3umod` is checked with `tools/modstudio/verify_mod.mjs`.
The app runs with a profile of its own and a dead proxy: a request to the network is a failure. Needs `PLAYWRIGHT_CORE`.

`node test/portable.mjs <portable.exe> <game folder> <shots dir>` starts the single-file exe and opens a model in it.

`node test/live_e2e.mjs` does Tes di game with the real SB3Utage for PC.
