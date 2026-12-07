# SB3Utage Mod Studio for Windows

The web Mod Studio (`docs/modstudio`) as a Windows app that works offline: an Electron window (Chromium), so the
File System Access API, WebGL, workers and IndexedDB behave exactly as in Chrome or Edge, with no bridge code.

## Build

Needs Node 20+. Keep the big caches off C: if it is full:

```sh
cd apps/desktop
export npm_config_cache='F:\npm-cache' ELECTRON_CACHE='F:\electron-cache' ELECTRON_BUILDER_CACHE='F:\electron-builder-cache'
npm install
npm start          # copies the studio into web/ (../sync-web.mjs), then runs it
npm run dist       # dist/SB3Utage-Mod-Studio-<version>-portable.exe and -win-x64.zip
```

`npm run sync` (part of both) copies `docs/modstudio` plus the few site files it links (`docs/patcher/patcher-core.js`,
`docs/patcher/disc/`, `docs/assets/`) into `web/`. When this branch has no site icon and fonts in `docs/assets`, they
come from the live site's branch (`SITE_REF`, default `indo/main`). `web/`, `dist/` and `node_modules/` are not in git.

The version is `package.json` `version`; the icon is `build/icon.ico` / `icon.png`, rendered from the site's
`assets/icon.svg` by `../tools/make-icons.mjs`. The exe is not code-signed (SmartScreen may warn on first start).

## How it works (`main.js`)

- The files are served from the app over `sb3ums://app/` (a standard, secure scheme): ES modules, workers and storage
  work as on https, and the origin never changes, so the theme, the texture index and "Buka lagi" survive restarts.
- Opening the game: Chromium's own `showDirectoryPicker()` / `showOpenFilePicker()` open the Windows dialogs (folder
  from Dolphin's Extract Entire Disc, or an RVZ/ISO).
- Saving: every export (`.sb3umod`, Riivolution zip, PNG, `.glb`, HD texture zip) is a normal download; the app asks
  where to save with the Windows Save As dialog and remembers the last folder.
- Links outside the studio open in the default browser (the home page and patchers on the live site).
- Unsaved edits: the studio's leave warning becomes a "Tinggalkan / Batal" dialog.
- Keys: F11 full screen, Ctrl + / - / 0 zoom, Alt+Left back (from the guide), F12 developer tools.

## Test

`node test/e2e.mjs <game folder> <shots dir> [--app dev|<exe>] [--disc <RVZ/ISO>]` drives the built app (or the dev
app) with Playwright's Electron driver: the real Windows dialogs are answered by `test/answer-dialog.ps1` (only the
app's own dialogs, by window messages). It opens the folder, a model in Karakter, exports a PNG and a `.glb` through
Save As, loads Peta st005:m005, and with `--disc` opens the RVZ and a model from it. Needs `PLAYWRIGHT_CORE`.
