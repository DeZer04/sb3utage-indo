# SB3Utage

An unofficial port of *Sengoku Basara 3 Utage* (Wii, NTSC-J, `S3HJ08`) to Android (arm64), with an Indonesian translation, by DeZer04.

**Website:** <https://dezer04.github.io/sb3utage-indo/> (downloads, the translation patches, and patchers for Dolphin and the Wii: an ISO patcher and a Riivolution one).

[![Dukung di Saweria](https://img.shields.io/badge/%E2%98%95%20Saweria-Dukung%20DeZer04-f2a31a?style=for-the-badge)](https://saweria.co/deozz)

**☕ Suka project ini? Dukung pengembangannya di [Saweria](https://saweria.co/deozz).** Tekstur Indonesia buatan Sin-Nohara: [saweria.co/SinNohara](https://saweria.co/SinNohara).

> [!IMPORTANT]
> This is DeZer04's project. Another Utage 3 project exists and is not related to this one. Official builds come only from this repository and its website; the app is named **SB3Utage** (SB3 UTAGE:INDO up to 1.0.6.1) with the package id `io.github.dezer04.sb3utage`.

The game's PowerPC code is recompiled to C++ ahead of time on a PC and built into a native app, together with a runtime that stands in for the Wii's system software and a GX renderer on Vulkan. Nothing is emulated on the phone.

> [!NOTE]
> This repository contains no game assets and no game code. You need a dump of your own legally acquired disc.
>
> This is an unofficial fan project, not affiliated with or endorsed by Capcom. Sengoku Basara, its characters and its logo belong to Capcom.

### Ringkasan (Bahasa Indonesia)

**SB3Utage** (sampai 1.0.6.1 bernama SB3 UTAGE:INDO) adalah port tidak resmi *Sengoku Basara 3 Utage* (Wii, Jepang, `S3HJ08`) untuk Android (arm64). Kode game dikompilasi ulang menjadi aplikasi native, jadi tidak ada emulator yang berjalan di HP.

- **Project resmi DeZer04.** Ada project Utage 3 lain yang tidak terkait. Unduh hanya dari repository ini atau situsnya: <https://dezer04.github.io/sb3utage-indo/>.
- **Kebutuhan:** Android 10 ke atas (arm64) dan dump disc milikmu sendiri (`.iso` atau `.rvz`, `S3HJ08`). Vulkan disarankan.
- **Main di Dolphin (PC/Android) atau Wii:** pakai [patcher ISO di browser](https://dezer04.github.io/sb3utage-indo/patcher/) atau aplikasi Android [Basara Indo Patcher](https://github.com/DeZer04/sengoku-basara-2-heroes-id/releases/tag/app-v1.1.1) untuk membuat ISO berbahasa Indonesia dari game milikmu (ISO/RVZ), dicocokkan dengan SHA-1 rilis. Atau [patcher folder Riivolution](https://dezer04.github.io/sb3utage-indo/patcher/riivolution.html) (Dolphin PC, game Jepang tetap utuh).
- **Unduh** APK hanya dari halaman [Releases](../../releases) repository ini.
- **Terjemahan Indonesia** teks game: di tab **Patch** layar awal aplikasi, pilih **Full Patch Indo**, **Full Indo + Tekstur Sin-Nohara** (Full Patch dengan mod tekstur buatan Sin-Nohara, sejak 1.0.4), atau **Deskripsi Only** lalu **Pasang**. Untuk bahasa Inggris ada **Full English Patch** (sejak Desember 2026). Semuanya bisa diunduh langsung di aplikasi (daftar [`patches.json`](patches.json)); file `.patch` lain dipasang dari folder Download atau `SB3Utage/Patch`. Ganti ke Jepang asli kapan saja tanpa pasang ulang (Pengaturan > Sistem > Patch Terjemahan). Sejak 1.0.7, update patch cukup mengunduh file yang berubah.
- **Pengaturan** ada di menu dalam game (tombol Back atau ikon roda gigi), dalam bahasa Inggris dan Indonesia.
- **Pengguna GPU PowerVR** (misalnya OPPO A54, Helio P35 / PowerVR GE8320): sejak 1.0.7 ultimate dan Mode Basara tidak lagi berkilau kuning. Beberapa efek masih bisa berkedip oranye atau biru sesaat di battle: nyalakan Kurangi Efek di Pengaturan › Performa untuk menghilangkannya. Pakai preset Low atau render 0.5x–0.75x dengan Batas FPS 30, dan setelah update tunggu Shaders 100% sebelum main.
- **Dukung pengembangan:** [saweria.co/deozz](https://saweria.co/deozz) (DeZer04). Untuk pembuat tekstur: [saweria.co/SinNohara](https://saweria.co/SinNohara).
- **Ada masalah?** Pengaturan > Sistem > **Kirim Log ke Telegram** (tombol yang sama juga ada di pesan error), lalu kirim ke [t.me/deoexp](https://t.me/deoexp). Atau **Bagikan Log**, lalu lampirkan zip-nya di [GitHub issue](../../issues) baru (lihat [Reporting a problem](#reporting-a-problem)).

**Contents:** [Status](#status) · [Features](#features) · [Getting started](#getting-started) · [Saves](#saves) · [Reporting a problem](#reporting-a-problem) · [Patch catalog](#patch-catalog-patchesjson) · [Building](#building) · [Credits](#credits) · [License](#license)

## Status

**Current release: [1.0.8.1](../../releases)** (December 2026). The game plays on Android from boot through the menus, Story, Free Battle and Unification (Penyatuan Negeri), with sound, saving and loading. What changed in each version is on the [Releases](../../releases) page and in the app under **What's New**.

Known limits:

- The first start after installing or updating builds the game's shaders in the background (a few minutes, a counter in the corner shows how far); some effects can appear a moment late until it finishes. PowerVR phones build them on a Preparing shaders screen before playing.
- Busy battles can drop below 30 FPS on slower phones: the game's own code is the limit there. The presets, FPS Limit and GX Thread help. On Xiaomi phones (HyperOS) the system can hold the CPU at a low clock in battles.
- **PowerVR GPUs** (for example the OPPO A54, Helio P35 with PowerVR GE8320): since 1.0.7 ultimates and Basara mode no longer flash yellow. Some effects can still flicker orange or blue for a moment in battle; Reduce Effects (Settings > Performance) removes them. These phones are CPU-bound: use the Low preset or a 0.5x-0.75x render resolution with FPS Limit 30, and after an update let Shaders reach 100% before playing (until then the game can stutter and a line of dialogue can repeat).
- The Wii HOME Menu is not available (its button is hidden).

### Tested phones

Results from our own phone and from testers' logs. "Version" is the build it was last tested on.

| Phone | Chip / GPU | Android | Battles | Version |
|---|---|---|---|---|
| Poco X6 5G | Snapdragon 7s Gen 2 / Adreno 710 | 16 | 55–60 fps at 1.5x render resolution in menus and battles; 46–53 in busy battles with 2x Camera Distance and Widescreen 3D | 1.0.7 |
| Poco X7 Pro | Dimensity 8400 Ultra / Mali-G720 MC7 | 16 | 47 fps median at 2x render resolution over a 28-minute session, lowest 10-second average 29 (a profiling build, slower than the release) | 1.0.0 |
| Infinix GT 10 Pro (X6739) | Dimensity 8050 / Mali-G77 MC9 | 14 | 50–58 fps median at 1.5x render resolution | 0.5.x |
| Infinix X6882 | Helio G99 / Mali-G57 MC2 | | 25–36 fps in busy battles with GX Thread | 0.5.x |
| Infinix X668C | Unisoc T616 / Mali-G57 MP1 | 12 | About 30 fps at 360p–480p render resolution with the 30 FPS Lock, 10–15 fps at 720p; the GPU is the limit (the CPU stays under 20 ms a frame), and Sin-Nohara's larger textures cost more than Full Patch Indo | 1.0.4 |
| OPPO A54 | Helio P35 / PowerVR GE8320 | 11 | 25–30 fps median with the 30 FPS Lock at 0.75x render resolution, 16–20 fps in the busiest moments, game speed holding 1.0x; the CPU is the limit. OpenGL ES ran at 1–5 fps, so it stays on Vulkan | 1.0.5 |

Your phone is not here, or runs differently? Send a Share Log (see [Reporting a problem](#reporting-a-problem)), working or not: these reports are what fills this list.

## Features

| Area | What it has |
|---|---|
| **In-game menu** | Every setting is in the game's menu (Back, or the gear): a Quick tab with what you change most, then Display, Graphics, Performance, Controls, Save Data, Cheats, Texture Mods and Saves & System, rarely needed settings under Advanced. English and Indonesian. |
| **Save states** | Save State (Experimental) in the game's menu: 5 slots, Save and Load side by side, a name per slot. |
| **Performance** | Presets (Extreme Low, Low, Default, Medium, High), **Game Speed** (110–200%), Frameskip (Off, 1-4), FPS Limit (60, 50, 45, 40, 30, 20, 15), Cutscene 60 FPS, V-Sync, Dynamic Resolution, GX Thread, Thermal Control, Sustained Performance, Disable Fog, Reduce Effects (Experimental), Upload Memory. A device profile picks the settings on first start. |
| **Shaders** | No waiting screen: shaders build in the background on the phone's small cores while you play, are kept on the phone (translated shaders and the driver's own cache) and load only when a scene needs them. PowerVR phones build them on a Preparing shaders screen first, one at a time. |
| **Graphics** | Renderer (Auto, Vulkan, WebGPU 1.2, OpenGL ES (Experimental)), Render and Display Resolution, upscalers, Texture Detail, Graphics Compatibility for GPUs whose drivers break the models, custom GPU drivers. |
| **Display** | Screen Orientation (landscape, portrait with the controls below the picture, auto-rotate), Aspect Ratio (4:3, 16:9, Fill Screen with Widescreen 3D and Proportional HUD (Experimental)), Screen Colours (brightness, contrast, saturation, gamma) and Smooth Edges (FXAA), Camera Distance for a wider battle view, Top-Down Camera (Experimental), Lock Target (Experimental), Performance Overlay (Bar or Minimal, chosen items, frame-time graph). |
| **Controls** | On-screen Classic Controller with one icon per move, a layout editor and opacity (down to 0%: invisible but working), touch camera and its sensitivity, LOCK, zoom and Switch Character buttons, Button Symbols (Default, PlayStation 3, Xbox), Swap ○ and ×, Touch Skin (your own pictures); gamepads in the Classic Controller layout with remappable buttons. |
| **Textures** | Texture mods (.png or .dds, Dolphin names) in their own folders, ticked and ordered in the Textures tab; Texture Size (Full, 2x, 1x) to shrink large mod textures on phones with little RAM; texture dumping (also per session), Save On-Screen Textures, Reload Textures, Import Mod (.zip), texture key reports, HD Textures. |
| **Extras** | Built-in recorder (the game's picture and sound, without the touch buttons, to Movies/SB3Utage); subtitles under battle cutscenes with a translation patch that has them; cheats (Infinite HP, Infinite Basara, Infinite Sengoku Boost, Money, Unlock All), More Cheats (ready-made versions of popular Wii codes) and Gecko Codes (Experimental, codes that change the game's data). |
| **Launcher** | Start screen with the game's disc, Play and Saweria support, and Patch, Game and About tabs; portrait or landscape. Start Game Directly skips it, still offering app and patch updates first. Translation patches download in the app, and a patch update fetches only the files that changed. |
| **Tools** | Save backup and import, Start New Save, Share Log, Send Log to Telegram (also on error messages), Device Info, Testing Options (env.txt), Reset and Clear, What's New, Credits. |

## Getting started

**Requirements:** Android 10 or newer, arm64. Vulkan is recommended; OpenGL ES is available as an experimental renderer.

1. Install the APK from this repository's [latest release](../../releases). Do not use APKs from anywhere else.
2. Open the app and allow file access when asked (the logs, saves and texture mods live in `SB3Utage/` (an older `SB3UtageINDO/` moves there by itself) on the phone).
3. Pick your own dump of the game (`.iso`, `.rvz`, `.wbfs` or `.nkit.iso`, Wii NTSC-J `S3HJ08`). Unpack it once (about 4 GB) or play it straight from the file; after that the app opens on its start screen: the game's disc, Play, and the Patch, Game and About tabs.
4. The first start chooses settings for your phone and builds the shaders in the background. Change any setting from the game's menu (Back, or the gear).

**Indonesian translation:** the game's own text (dialogue, menus) comes as a `.patch` file (only the differences from the original disc: about 265 MB for Full Patch Indo, 322 MB with Sin-Nohara's textures). In the **Patch** tab of the start screen choose **Full Patch Indo**, **Full Indo + Sin-Nohara Textures** or **Deskripsi Only** and **Install**: the patch is built from your own dump, whether the app reads the ISO/RVZ or unpacked it, into `SB3Utage/Riivolution/<patch>`; your game file is not changed. Each patch keeps its own folder, so switching between Indonesian and the original Japanese is instant, in the Patch tab or in Settings > System > **Translation Patch** (after Restart). When a newer version of an installed patch comes out, 1.0.7 and later download only the files that changed (about 89 MB from Full Patch Indo 1.3 to 1.3.2). A Riivolution package copied by hand into `SB3Utage/Riivolution` (its `riivolution` and `S3HJ08` folders) shows up there too.

**English translation:** **Full English Patch** in the same Patch tab: the whole game in English (menus, story, battle text, descriptions, subtitled movies, cutscene captions and English textures, with the menu textures by Sin-Nohara, used with permission), about 274 MB.

**Updates:** new versions are posted on [Releases](../../releases), and the app offers them itself. Installing a new version over the old one keeps your save and settings.

**Dolphin or a Wii:** the [ISO patcher](https://dezer04.github.io/sb3utage-indo/patcher/) in a browser, or the Android app [Basara Indo Patcher](https://github.com/DeZer04/sengoku-basara-2-heroes-id/releases/tag/app-v1.1.1), makes an Indonesian ISO from your own dump (ISO or RVZ) and checks it against the release's SHA-1. The ISO patches are the `disc-v*`, `disc-desc-v*` and (English) `disc-en-v*` [releases](../../releases). For Dolphin on a PC, the [Riivolution patcher](https://dezer04.github.io/sb3utage-indo/patcher/riivolution.html) makes a folder instead and leaves the Japanese game untouched.

## Saves

The save lives in the app's own storage. In **Settings > Save Data**:

- **Back Up** writes `sb3utage-save-DATE.zip` to `SB3Utage/Saves`. Copy it to a PC or cloud drive to keep it safe.
- **Import** replaces the save on the phone. It accepts:
  - a `.zip` made by Back Up,
  - a bare `save_h.bin`,
  - a `data.bin` copied to SD from a Wii (Data Management) or exported by Dolphin (Export Wii Save).
- **Undo Last Import** brings back the save from before the last import. An automatic backup is kept in `SB3Utage/Saves/Auto` before every import.

## Reporting a problem

In the app, Settings > System > **Send Log to Telegram** (the same button is also on error messages) opens Telegram with the newest log and your device info, ready to send to [deoexp](https://t.me/deoexp). Or **Share Log** puts the logs of the runs you pick (the crashed one first) and your device info in one zip: attach it, with what you were doing, to a new [GitHub issue](../../issues).

The logs are also on the phone, one folder per game start: `SB3Utage/Logs/<date and time>/`.

## Patch catalog (`patches.json`)

The app reads [`patches.json`](patches.json) from this repository's `main` branch to offer translation patches for download and to show "update available" when a newer version is listed:

```json
{
  "patches": [
    {
      "id": "desc",
      "version": "1.0",
      "url": "https://github.com/DeZer04/sb3utage-indo/releases/download/v1.0.0/SB3U-INDO-Desc-v1.0.patch",
      "size": 205958,
      "sha256": "c71a19dcce85cd79a8c0404ca870e5dbcec233e5ca691b934915c2188fd0cfc4"
    }
  ]
}
```

`id` is `full`, `full-sn` or `desc` (the app names and describes these itself), or a new id with its own `name` and `description`. Patches that carry textures (header format 2, `tools/u_patch_add_textures.py`) go in a second list, `"patches2"`, which only 1.0.4 and later read, so older apps don't offer a download they can't install. To release a patch, upload the `.patch` (made with `tools/u_make_patch.py`, checked with `tools/u_check_patch.py`) to a release and raise `version`, `url`, `size` and `sha256` here. An entry can also list `updates` (`from`, `url`, `size`, `sha256`): small `.patch` files (header format 3, made with `tools/u_patch_update.py`) that hold only what changed since the version in `from`; 1.0.7 and later download the one that matches the installed version instead of the whole patch. App updates come from the releases themselves (pre-releases included): the APK asset must end in `-android-arm64.apk`, and the release's version must be higher than the installed one.

## Building

For developers. Requires Windows with Git Bash and Python 3, .NET 8, llvm-mingw in `third_party/llvm-mingw` (Windows build) and Android NDK 28.2 (fetched by `tools/setup-android.ps1`).

The Utage runtime sources are generated: `tools/u_port.sh` checks out the Sengoku Basara 2 Heroes runtime this port started from, moves its hooks to Utage's addresses (`tools/u_remap.py`, `tools/u_dataremap.py`) and applies the Utage changes in `tools/u_manual.py`. Change `tools/u_manual.py`, never `runtime/src` by hand.

```powershell
# Copy main.dol from your disc to assets/utage/sys/main.dol, then:
tools\setup-android.ps1               # toolchain and dependencies (third_party/)
sh tools/u_port.sh                    # runtime/src for Utage
tools\u-translate.ps1                 # PowerPC -> C++ (generated/); -ShardsOnly after adding a native override
tools\b-win.ps1 -Mode configure       # once
tools\b-win.ps1 -Mode build           # Windows build, for testing on a PC
tools\b-android.ps1 -Mode configure -Ndk <NDK 28.2>   # once
tools\b-android.ps1 -Mode build -Ndk <NDK 28.2>       # libmain.so
tools\b-android.ps1 -Mode stage -Ndk <NDK 28.2>
cd app
gradle assembleRelease "-PbasaraVersionName=1.0.0" "-PbasaraVersionCode=56" "-PbasaraSigning=<signing.properties>"
# In PowerShell quote each -P...=x.y.z, or the version splits.
```

Release builds use profile-guided optimization with ThinLTO (`tools\b-pgo.ps1`): record a profile with an instrumented build while playing busy battles, then build with it.

| Path | Contents |
|---|---|
| `app/` | Android app (Gradle module): launcher, in-game menu, settings, touch controls |
| `runtime/` | Host runtime and Wii SDK HLE (OS, GX, AX, NAND/DVD, VI), performance overlay; `runtime/src` is generated by `tools/u_port.sh` |
| `aurora/` | GX renderer on WebGPU (Dawn), native Vulkan and OpenGL ES |
| `translator/` | PowerPC-to-C++ translator (C#/.NET 8) |
| `config/utage/` | Game configuration: `recomp.yml`, `MAP.txt` |
| `assets/` | `utage/sys/main.dol` (yours, not in git) and `pipeline/`, the bundled shader list |
| `tools/` | Build, run and analysis scripts (`u_*` for Utage) |

## Credits

This project is a modified version of the *Sengoku Basara 2 Heroes* port by xu@shiinobu, itself a modified version of NSMB-Wii-Multiplayer-Recompilation, which is built on WiiCompiled. It was changed from November 2026 to run *Sengoku Basara 3 Utage*.

- **DeZer04**: the Sengoku Basara 3 Utage port and the Indonesian translation. Support it on [Saweria](https://saweria.co/deozz).
- **xu@shiinobu**: the Sengoku Basara 2 Heroes port this one is built on.
- **hikki@datfooldive**: the menu and touch button design.
- **Sin-Nohara**: the Indonesian texture mod ("Mod TL Indo Basara 3 Utage WII") in the Full Indo + Sin-Nohara Textures patch, fitted to Full Patch Indo's files by `tools/u_rehash_textures.py`; what the images show is unchanged, those over 2x their texture are scaled down to 2x and all are recompressed. Support them on [Saweria](https://saweria.co/SinNohara).
- **[NSMB-Wii-Multiplayer-Recompilation](https://github.com/WitherBlitz/NSMB-Wii-Multiplayer-Recompilation)** by WitherBlitz: the Android app and the runtime the ports started from.
- **[WiiCompiled](https://github.com/patchzyy/Wiicompiled)** by patchzyy and contributors: the static recompiler and runtime underneath it.
- **[Jude (@YlPorts)](https://github.com/YlPorts)**: the Android draw-count and Mali GPU changes.
- **[KartPad](https://github.com/chrissotraidis/kartpad)**: WiiCompiled on Android, whose approach and game-file import steps the ports follow.
- **[aurora](https://github.com/encounter/aurora)** by Luke Street: the GX rendering and windowing backend.
- **[Dawn](https://dawn.googlesource.com/dawn)**: Google's WebGPU implementation, used by aurora.
- **[Dolphin Emulator](https://github.com/dolphin-emu/dolphin)**: the reference for Wii hardware behavior and renderer techniques, the free DSP coefficient ROM and the default WiiConnect24 tree in the runtime, the RVZ format the app reads, and the Wii save (`data.bin`) format.
- **The NSMBW reverse-engineering community**: RootCubed's [NSMBW symbols](https://github.com/RootCubed/nsmbw-symbols), the NSMBW decompilation and the NSMBW address maps, where the function maps started.
- **[game-icons.net](https://game-icons.net)** by Lorc, Delapouite and contributors (CC BY 3.0): the touch control icons.
- **[Roboto](https://fonts.google.com/specimen/Roboto)** by Google (Apache 2.0): the performance overlay's font.
- **[DriftDroid](https://github.com/dorPXP/driftdroid)** and **[Galaxy-Android](https://github.com/OpenPort-Labs/Galaxy-Android)**: other Wii-to-Android ports, read for reference.
- Coded with Claude (Anthropic).

Bundled third-party components and their licenses are listed in [`THIRD-PARTY-NOTICES.md`](THIRD-PARTY-NOTICES.md).

## License

GPLv3, see [`LICENSE`](LICENSE) and [`THIRD-PARTY-NOTICES.md`](THIRD-PARTY-NOTICES.md). APKs are published only on this repository's [Releases](../../releases) page; the source of each APK is this repository at that release's tag. The app carries the same `LICENSE` and notices (Settings > System > Source Code & License).

This program comes with ABSOLUTELY NO WARRANTY. It is free software: you may redistribute and change it under the terms of the GNU General Public License, version 3.
