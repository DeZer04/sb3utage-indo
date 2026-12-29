# SB3Utage Mod Studio, native Android: plan and progress

The web Mod Studio (`docs/modstudio`, live at https://tools.basaraserver.ai.id/modstudio/) rebuilt as a native
Android app: Kotlin + Jetpack Compose (Material 3), OpenGL ES 3.0, the format code in pure Kotlin (tested on the PC
against the JS), the SB3Utage app's C++ disc reader through JNI. Owner's decisions: native, not a WebView; the WebView
APK (`apps/android`) is dropped. applicationId `io.github.dezer04.sb3umodstudio`, minSdk 26, targetSdk 35. UI strings are
the web studio's Indonesian wording.

**Stages (owner, 2026-12-24: stay native, follow the web step by step)**:
1. 1.0.0-beta (12-07): Shell, Start, Karakter (viewer, textures, weapon swap), Semua Tekstur, the Mod wizard, Perubahan +
   history, base dialog, guide.
2. 1.1.0-beta (12-24, stage 1): the core brought up to the web of 12-24 (commit d89754b4), Model 3D (M1-M9),
   Ringankan (L1), the mod check (D5) and Kirim ke Library (D10).
3. 1.2.0-beta: the **Suara** tab (voices, music, cutscene tracks: listen, replace, record, trim, volume,
   loop), asked for by the owner before the other stages; the core follows the web's 2888cb7f.
4. **1.3.0-beta (this version)**: the **Efek** tab (colours, layers, sizes, off, another character's effect in place of one), asked for
   by the owner before Gerakan. 1.2.1 and 1.2.2 were fixes of the .glb import. Since 12-27 also the web's "Model jurus" group and
   changes that reach every copy of a model (versionCode 131; 130 was a test APK).
5. Next: **Gerakan**; then **Edit bentuk + Kuas bobot**; then **Peta, Menu, Cutscene**.

The app hides what it does not have and says it once (start page and help): "Menyusul di aplikasi ini: Gerakan, Edit
bentuk, Kuas bobot, dan tekstur yang terlihat di Peta, Menu dan Cutscene. Semuanya sudah ada di Mod Studio versi web.",
with a button to the web studio.

This file is how the next session continues: keep the status columns, "Next" and "Known gaps" current.

Status legend: `-` not started · `wip` started · `ok` done and tested · `ok*` done, untested on a device

## Build and test

```sh
# PC, Git Bash. RAM is tight: one Gradle build at a time, --no-daemon.
export JAVA_HOME=F:/basara_work/tools/jdk/jdk-21.0.13+9 GRADLE_USER_HOME=F:/gradle-home ANDROID_HOME=F:/android-sdk
cd apps/android-native
F:/gradle/gradle-8.10.2/bin/gradle --no-daemon :core:test          # JVM golden tests (needs the game files)
F:/gradle/gradle-8.10.2/bin/gradle --no-daemon :app:recordPaparazziDebug  # screenshot tests -> app/src/test/snapshots/images
F:/gradle/gradle-8.10.2/bin/gradle --no-daemon :app:assembleRelease # APK (signing: F:/basara_work/app/keystore/keystore.properties)
#   -> app/build/outputs/apk/release/app-release.apk; release copies go to <repo>/out/ (ignored by git) as
#   SB3Utage-Mod-Studio-<version>-android.apk (never ending in -android-arm64.apk: the game app's updater keys on it)
# golden outputs from the web studio's JS (re-run when the JS or the chosen cases change):
node golden/make_golden.mjs F:/utage/extracted/DATA/files [suite ...]
# the packages of the web studio for SkillModelsTest.sameAsTheBrowser (tools/modstudio/serve.mjs has to run; Chrome):
node ../../tools/modstudio/skill_packages.mjs <dir>  # then the core tests with -Dsb3u.webmods=<dir>
# the simplifier for the PC tests of Ringankan (the same C++ as the app's libsb3ums_mesh.so; llvm-mingw of U3Wii-Android):
sh disc/src/test/host/build_mesh_dll.sh      # -> disc/build/host/sb3ums_mesh.dll; without it LightTest / Model3dTest are skipped
```

- `local.properties` (not in git) holds `sdk.dir=F\:/android-sdk`. NDK 28.2.13676358 and CMake 3.22.1 are installed
  there (sdkmanager, 2026-12-06). Both `:disc` and `:app` pin `ndkVersion` to it (without it the app can't strip the
  native libs and ships 9 MB of debug info).
- glslang (`F:/tools/glslang/16.7.0/bin/glslang.exe`, override with `GLSLANG`): ViewerTest compiles the viewer's
  shaders; `shadersEveryCharacterModel` writes `core/build/glslang-characters.txt`.
- Screenshot tests: `ScreensTest` (Pixel 5, 393 dp), `NarrowScreensTest` (Nexus 5, 360 dp) and `LongScreensTest` (long
  panels in one picture), light + dark, state filled by hand (no game, no GL).
- Game files for tests: `F:/utage/extracted/DATA/files` (holds `nativeWii/`; override with `SB3U_FILES`), RVZ
  `F:/utage/original/Sengoku Basara 3 - Utage (Japan).rvz`. Tests that need them are skipped when they are missing.
- Golden tests: `golden/make_golden.mjs` runs the web studio's own modules (`docs/modstudio/js`) on chosen game files
  and writes `core/src/test/resources/golden/<suite>.tsv`, one case per line: `case \t sha256 \t json`. The JSON is a
  summary the JS and the Kotlin build the same way (big arrays as sha256 of their little-endian bytes); the Kotlin
  test builds its own JSON (`Json.stringify`, JS number formatting) and compares the hash, then the text to show
  where it differs. The JSON column is left empty for sweep cases to keep the files small.
- Exactness rules for ports (so results match the JS bit for bit): doubles in the same operation order; `JsMath.hypot`
  (V8's algorithm, not `Math.hypot`); `StrictMath` for log/sin/cos; stable sorts with the same comparator; Float32Array
  stores = `toFloat()` of the double result; zlib/zip output through `Fflate` (a port of fflate's deflate), never
  `java.util.zip.Deflater`.

## Modules

| Module | What | Status |
|---|---|---|
| `:core` | pure Kotlin formats + JVM golden tests | ok (36 suites, 3259 cases; Peta / Menu / Cutscene data ported for the later updates) |
| `:disc` | JNI over `runtime/disc/disc_extract.{h,cpp}` (U3Wii-Android dev/1.0.8 copy) + zstd; `DiscImage` (open fd, TMD hash, list, read); `DiscGame` (core `Game` over it); `meshopt/`: meshoptimizer 1.3's simplifier as libsb3ums_mesh.so | ok* (builds for arm64-v8a + armeabi-v7a; the same reader TU checked on the PC against the extracted folder, see M2; no device test) |
| `:core` `studio/` | the studio's state and edits without UI (studio.js S, history.js, alltex.js, modwizard.js logic): `Studio` (edits, notes, HD pictures, undo/redo, change rows, base files), `Chars` (characters, model groups, open model + textures, weapons in hand, motions, draw list), `CharTex` (selection, region masks, recolour, commit, revert, sizes, split, UV guide, weapon swap), `AllTex` (index + cache file, filters, detail, commits), `Model3d` (Model 3D panel), `LightTool` (Ringankan), `ModPackage` (meta checks, HD pack, make + mod check, Riivolution, Dolphin zip, open .sb3umod with motion repair) | ok (JVM: studioflow and m3dflow goldens = web output byte for byte) |
| `:render` | GLES 3.0 character viewer (`ModelRenderer`, `ModelView`); map / cutscene / menu viewers deferred | ok* (character viewer; every shader it can build for rom/player compiles with glslang; never run on a device) |
| `:core` sounds | `Dspw` (DSP-ADPCM files, STRQ song lists), `Pcm` (resampling, mixing, loudness, limiter, loop seam), `SoundList` (names, groups), `studio/Sounds` (the mod's sounds, song lists in step), `studio/SoundPanel` (the panel's list, filter, settings, hints), `Samples` (samples in mapped files, sound that comes in pieces), `WavIn` | ok (bit-equal with the web, see "Suara") |
| `:app` | Compose UI (phone-first), `StudioViewModel` (one worker thread over `:core` studio), SAF pickers / saves, open-with / share of .sb3umod, `SafFolderGame`, prefs, screenshot tests (Paparazzi); `sound/`: `Suara` (the panel at work, a thread of its own), `SoundPlayer` (AudioTrack), `SoundFiles` (MediaExtractor / MediaCodec), `SoundRecorder` (AudioRecord), `SoundKeep` | ok* (1.2.0-beta scope; no report from a device yet) |

## M2 disc reader on the PC (2026-12-06)
- `disc/src/test/host/build_host_test.sh` builds `disc_host_test.exe` with U3Wii-Android's llvm-mingw: the same
  translation unit as the JNI wrapper (disc_extract.cpp included) + the zstd copy. It lists the game partition and
  hashes files; `compare_extracted.mjs` checks the list, sizes and SHA-256s against Dolphin's extracted folder.
- Result on `F:/utage/original/Sengoku Basara 3 - Utage (Japan).rvz`: S3HJ08 rev 0, TMD content hash
  f426aa79058a402be679306b6cfe7baa880dcc71 (= game.js ORIGINAL_TMD, "Dump asli S3HJ08"), 19585 files listed and read in
  33 s; every file (sys/ and files/, 3788 MiB) has the same size and SHA-256 as the extracted folder, and the folder has
  no file the image lacks.
- Android game sources: `DiscGame` (:disc) and `SafFolderGame` (:app) implement the core `Game` (heads, reads,
  listing, dump identification, `validate()` with the studio's messages). Untested on a device.

## M1 :core formats (port, golden test)

| Format / function | JS source | Kotlin | Golden suite | Status |
|---|---|---|---|---|
| byte helpers, ByteWriter | bin.js | Bin.kt | (used everywhere) | ok |
| JS numbers / JSON.stringify / Math.hypot | (V8) | Js.kt | (every suite) | ok |
| fflate deflate, zlibSync, zipSync, unzip | vendor/fflate | Fflate.kt | zlib (49) | ok |
| ARC read / build | arc.js | Arc.kt | arc (67) | ok |
| TEX decode (all GX fmts), PLT, CMPR/plain encode, mips, buildTex, retexture*, palettes, median cut | tex.js | Tex.kt | tex (208) | ok |
| GX material state, TEV GLSL, CPU TEV | gx.js | Gx.kt | rmd | ok |
| RMD (DMR + MDL0 read), setTexPaths | rmd.js | Rmd.kt | rmd (116) | ok |
| LMT motions, Poser, motion labels | lmt.js, motions.js | Lmt.kt | lmt (210) | ok |
| XFS | xfs.js | Xfs.kt | xfs (750) | ok |
| LDS / SDL | lds.js | Sched.kt | lds (858) | ok |
| LSP layouts, pane matrices / visibility | lsp.js | Sched.kt | lsp (54) | ok |
| MCL cameras, cameraAt | mcl.js | Sched.kt | mcl (59) | ok |
| captions MSG / FNT, caption layout (drawCaption minus canvas) | captions.js | Sched.kt | captions (47) | ok |
| Dolphin names (XXH64), mipSampling, mipChain | dolphin.js | Dolphin.kt | dolphin (235) | ok |
| VCDIFF encode / decode | vcdiff.js, patcher-core.js | Vcdiff.kt | vcdiff (9, multi-window) | ok |
| .sb3umod build / read / precheck / apply, Riivolution xml + zip | sb3umod.js | Sb3umod.kt | sb3umod (4: full package byte-identical) | ok |
| texture index (from ARC heads), categories / groups / folders | texindex.js | Weapons.kt (TexIndex) | texindex (3) | ok |
| weapon swap plan, weaponPlan, weaponSlots | weapons.js | Weapons.kt | weapons (24) | ok |
| MDL0 document (read / write, spread), NW4R dictTree | mdl0doc.js, mdl0edit.js dictTree | Mdl0Doc.kt | mdl0doc (95) | ok |
| MDL0 builder (addMesh, cloneMaterial, hide/remove, colourLayer, envelopes) | mdl0build.js | Mdl0Build.kt | mdl0build (6) | ok |
| split part / split UV islands | mdl0edit.js | Mdl0Edit.kt | mdl0edit (5) | ok |
| import path (mergeImport, encodeTexture, applyImport) | m3dmesh.js | M3dMesh.kt | m3dmesh (3) | ok |
| LMT document (read / write, old Mod Studio key codes repaired) | lmtdoc.js, lmtrepair.js | LmtDoc.kt | lmtdoc (45) | ok (the Gerakan panel's edits are not ported yet) |
| effects: EFL / ECO / MEF / EAN readers, the check of a character's effects | fx.js | Fx.kt | fx (4), fxcopy (2: new effect files, and the models and pictures of a swapped effect, carried into the copies) | ok |
| effects changed: colours, layers, element groups, sizes, another effect in place of one with its pictures, unused files dropped | fx.js | FxEdit.kt | fxedit (76: every effect of 4 characters) | ok (new calls for motions, importCall / setEffectEvents, come with Gerakan) |
| an effect's still picture: what is drawn where, layers, main colours | fxpaint.js | FxPaint.kt (drawn by `:app` fx/FxCanvas.kt) | fxedit | ok ("bright", for single calls, comes with Gerakan) |
| Efek panel's logic: a character's effects with their motions, every step into both files | effects.js | studio/Effects.kt | fxpanel (3 characters, 4 steps each) | ok |
| indexed meshes, Ringankan (weld, simplify, heavy limits) | objmesh.js, m3dlight.js, vendor/meshoptimizer | ObjMesh.kt, M3dLight.kt, `:disc` libsb3ums_mesh | light (12) | ok (same triangles and bytes as the web's WASM) |
| the mod check (members, ARCs, pictures, packages, answers) | verify.js, guard.js | Verify.kt, Guard.kt | verify (39: every member of 9 ARCs, 950 broken members, whole packages) | ok |
| streamed sounds: DSPW read / encode / check, STRQ tables, names and groups | dspw.js, soundlist.js | Dspw.kt, SoundList.kt | suara (145: made-up sounds, every start of broken headers, the game's own files, the names of all 12,408 voice files + music + cutscenes) | ok |
| sound editing: resampling, mixing, loudness, trimming, limiter, loop seam | pcm.js | Pcm.kt | suaraedit (45) | ok |
| sounds in packages, song lists, the check's sound rules | sounds.js, sb3umod.js, verify.js, history.js | studio/Sounds.kt, Sb3umod.kt, Verify.kt | suarapaket (19 whole mods, good and broken: package bytes, findings, answers) + `verify_mod.mjs` on a package made here | ok |
| Model 3D panel's logic + Ringankan as used, package, check | model3d.js, m3dtools.js | studio/Model3d.kt, studio/LightTool.kt | m3dflow (3) + `verify_mod.mjs` on the package | ok |
| glTF export / import, PNG encode / decode | gltf.js | Gltf.kt | gltf (12) | ok |
| recolour, UV islands, UV tris, raster masks, dilate, colour masks | paint.js | Paint.kt | paint (19) | ok |
| base patch (SB3UPAT1 reader) | basepatch.js | Basepatch.kt | basepatch (2, Full v1.3.2 .patch) | ok |
| game file access (cache, heads, list, dump table), FolderGame | game.js | Game.kt | (sb3umod) | ok (SAF folder + DiscImage sources: app, M4) |
| Peta data: TSS, gimmick motions, start, spawns, enemy models, posed / armed soldiers, aNN army textures, lights, the scene load() | stage.js, battlefield.js | MapData.kt | map (10) | ok |
| Menu data (layout list, draw commands, pick) and Cutscene data (scenes, actors, cuts, frames, CPU poses) | menu.js, cutscene.js | SceneData.kt | menu (19), cutscene (9) | ok |
| String.prototype.localeCompare for the game's names | (ICU) | SceneData.kt JsCollator | menu, cutscene | ok |

## Feature inventory (web studio; what the app has: everything not marked "next" or "later")

IDs follow the inventory made from index.html, studio.js, panduan.html and the view modules (2026-12-06).

### 0. Shell (all views)
| ID | Feature (web wording) | Status |
|---|---|---|
| S1 | App bar "SB3Utage Mod Studio" + "Beta" tag | ok* |
| S2 | Section nav: Karakter · Peta · Semua Tekstur ("Tekstur" in bottom nav) · Menu · Cutscene · Mod, badge = edited files; without a game every view falls back to start ("Buka file game dulu.") | ok* (Karakter · Tekstur · Mod; Peta/Menu/Cutscene hidden, deferred) |
| S3 | Game chip ("Belum ada game" / known dump name) | ok* (game name in the site menu, with "Buka game lain" back to the start page; the chip is too wide for a phone bar) |
| S4 | Base chip "JP asli" / "JP + <id> <version>" → base dialog | ok* |
| S5 | Theme: ikuti sistem / terang / gelap (stored) | ok* |
| S6 | Help dialog "Bantuan & pintasan" | ok* |
| S7 | Site links: Panduan, Beranda, Patcher ISO, Patcher Riivolution, Lapor masalah (t.me/deoexp), GitHub Issues | ok* (site menu) |
| S8 | Status bar: busy text, "Galat: …", undo/redo, "Perubahan [n]" (drawer) | ok* |
| S9 | Toasts (max 3, 4.5 s / errors 9 s, action "Lihat"/"Ekspor") | ok* |
| S10 | (i) tips | ok* (tap) |
| S11 | Phone layout: bottom sheet for the side panel (the native app is phone-first: this is the main layout) | ok* (3D view + panel with peek / half / full) |
| S12 | Errors as "Galat: <msg>" | ok* |
| S13 | Keyboard shortcuts for hardware keyboards (Ctrl+Z/Y, Alt+1..6, Space, F, WASD/QE in Peta, /) | ok* (Ctrl+Z/Y, Ctrl+Shift+Z, Alt+1..3 only; the help lists just these) |

### 1. Start page / first run
| ID | Feature | Status |
|---|---|---|
| A1 | Hero text ("Beta · aplikasi Android, berjalan tanpa internet", lead, guide link) | ok* |
| A2 | Open RVZ / ISO (/WBFS/NKit via the app's reader) from a SAF Uri, read in place | ok* (DiscGame over a SAF fd) |
| A3 | Open an extracted folder (SAF tree; nativeWii/, files/nativeWii, DATA/files/nativeWii) | ok* (SafFolderGame) |
| A5 | "Buka lagi: <name>" (persisted Uri permission) | ok* |
| A6 | Progress "Membaca <file>…" | ok* |
| A7 | Validation messages (not S3HJ08, no rom/player, no nativeWii, truncated ISO) | ok* |
| A8 | Dump identification by TMD (JP original / Full Patch Indo versions / desc-only / English) + "Ekspor paket butuh dump asli Jepang" | ok* |
| A9 | Beta notes and cards, "File game tidak diunggah ke mana pun" | ok* |

### 2. Karakter
| ID | Feature | Status |
|---|---|---|
| K1 | 30 characters, search "Cari karakter…" | ok* |
| K2 | Model groups: Kostum 1/2, Senjata kostum 1/2, Senjata bawaan, Close-up cutscene; "●" edited | ok* |
| K3 | Open model (RMD + TEX/PLT resolved: this ARC, edited ARCs, character ARCs) | ok* (core: ok) |
| V1 | 3D viewer: orbit / zoom / pan, "Pusatkan kamera", floor shadow | ok* |
| V2 | Motions "Gerakan" grouped by set (motionSetLabel), "Pose diam", enemy soldier sets; play/pause, frame slider | ok* (player sets; enemy sets only matter for Peta) |
| V3 | "Senjata di tangan" (weaponPlan on wep_j05x) | ok* |
| V4 | Debug: Lengkap / Tanpa cahaya / Tekstur saja / Normal; "Tulang" | ok* |
| V5 | Picking a part selects its texture; highlight meshes of a texture | ok* |
| V6 | Texture size limit 512 (≤4 GB RAM) / 1024 | ok* |
| T1-T2 | Texture list + header "WxH FMT · N mip · file.arc" | ok* |
| T3 | Ekspor PNG (SAF save) | ok* |
| T4 | Impor PNG (size confirm, resize) | ok* |
| T5 | Kembalikan | ok* |
| T6 | Ubah warna: Seluruh / Material / Pulau UV / Warna mirip; Hue, Warnai satu hue, Saturasi, Kecerahan, Toleransi; live preview; palette rules | ok* (core: ok, golden studioflow) |
| T7 | Ukuran & tekstur baru (resize 32–1024, size info + Wii memory warning) | ok* |
| T8 | Pisahkan bagian / pulau UV (new `<tex>_p<k>` TEX + cloned material) | ok* (core Mdl0Edit golden) |
| T9 | Panduan UV (PNG) | ok* |
| W1 | Senjata tab: Kostum, Ambil dari set, Pasang di slot, Cek, Tukar (planSwap), errors / warnings | ok* (core: ok, golden studioflow) |
| M1 | Model 3D budget meters, "Model berat" | ok* (core: ok) |
| M2 | Ekspor .glb (bones, weights, embedded PNG, 0.01 scale) | ok* (core: gltf golden) |
| M3 | Bagian model: hide / show / replace / delete; a tap on the model marks the part | ok* (core: ok) |
| M4-M6 | Impor .glb: analyse warnings, Jadikan, Pasang, Tulang, influences, Satuan file | ok* (core: ok) |
| M7 | Posisi: Geser / Putar / Skala, Reset, number fields with steps | ok* (one finger on the 3D view with "Seret di tampilan 3D" instead of the web's gizmo handles) |
| M8 | Material: Salin dari, Tekstur (glb / material / PNG), size, env map, alpha test, Dua sisi | ok* (core: ok) |
| M9 | Tambahkan ke mod / Batal, result line | ok* (core: golden m3dflow) |
| L1 | Ringankan: slider, Cari yang pas, per part, wireframe, hold to compare, drop hidden parts | ok* (core: golden light, m3dflow) |
| L2 | Edit bentuk | later |
| L3 | Kuas bobot | later |
| Q1 | Suara tab: Suara karakter / Musik / Cutscene, search ("001" = the line), group menu with "Cerita <char>" and "Yang diganti", lengths, "diganti", count and size line, 64 MB warning | ok* (core: ok) |
| Q2 | Play / stop the game's own, the mod's, the result, the original, "Sambungan ulang"; one at a time | ok* (audio focus, headphones pulled out and leaving the tab / app stop it) |
| Q3 | Pilih file (MP3, OGG, WAV, M4A, FLAC, up to 200 MB / 15 min) | ok* (WAV by our own reader, the rest by the phone's codecs) |
| Q4 | Rekam: permission asked at the first press, refusal explained (with "Buka setelan izin" when Android no longer asks) | ok* (AudioRecord; stops with the tab / the app) |
| Q5 | The drawing with the marks Mulai / Akhir / Ulang dari, number fields, Buang hening, Volume, Samakan volume, loop, Haluskan, "sama dengan lagu asli", hints, size | ok* (core: ok) |
| Q6 | Pakai di mod (progress, Batal), Kembalikan asli, undo / redo, rows in Perubahan | ok* (core: tested) |
| G* | Gerakan (ganti gerak, sepaket, waktu, pose, .glb) | next |
| E1 | Efek tab: a character's effects (own menu, starts with the one that is open), picture, motions, "diubah" | ok* (core: ok) |
| E2 | Warna: Geser warna / Satu warna (8 colours, "Warna lain", white too), Jenuh / Terang / Pekat; the pictures follow; "Pakai untuk semua efek" | ok* (core: ok) |
| E3 | One effect: big picture, Lihat kelompok, Pakai warna ini, Matikan / Nyalakan lagi, Kembalikan asli, Ukuran | ok* (core: ok) |
| E4 | Per lapisan: colour, tampil | ok* (core: ok) |
| E5 | Ganti dengan efek lain (any character, one group of it) | ok* (core: ok) |
| E6 | Its own textures open in Tekstur, "← Karakter" comes back | ok* |

### 3. Semua Tekstur
| ID | Feature | Status |
|---|---|---|
| X1 | Disc-wide index from ARC tables (cached per disc) | ok* (cache file per TMD in filesDir/texindex) |
| X2-X7 | Search, Kategori, Kelompok, Folder, Ukuran, "Satu per nama" | ok* |
| X8 | Grid with lazy thumbnails, pages of 120 | ok* |
| X9 | Detail: size/format/mips, ARC, Dolphin name, zoom Pas/1×/2×/4× | ok* |
| X10 | Copies: "Periksa isi" (SHA-1) | ok* |
| X11 | Ekspor / Impor PNG (HD question) / Kembalikan | ok* |
| X12 | Ubah warna (whole / similar colour by tapping the picture) | ok* |
| X13 | Commit rules (same size → member; other size → HD only) | ok* |
| X14 | Deep link from Peta / Menu / Cutscene ("Edit <tex>") + "← Karakter" | ok* (from Karakter: "Buka di Semua Tekstur", "← Karakter"); Peta/Menu/Cutscene deferred |

### 4. Peta
| ID | Feature | Status |
|---|---|---|
| P1 | Stage + mission select, Muat, Start pemain, Atas peta | later |
| P2 | Opsi: Langit, Objek, Prajurit & perwira, Cahaya & kabut, Kerangka, Jarak pandang, Laju terbang | later |
| P3 | Map RMDs, props (TSS, all missions), gimmick motions, sky | later |
| P4 | Soldiers / officers (XFS battalions, rom/enemy mNNN + aNN textures), LOD1, caps (150 on touch) | later |
| P5 | SDL lights and fog | later |
| P6 | Touch fly controls (one finger look, two-finger pinch/slide) | later |
| P7 | HUD stats + position | later |
| P8 | Tap info panel (model, ARC, material, soldier detail, Edit <tex>, Buka di Karakter) | later |
| P9 | Summary panel (legend, lists, fly to) | later |
| P10 | Live texture updates; snapshot for the mod preview | later |

### 5. Menu
| ID | Feature | Status |
|---|---|---|
| U1 | LSP list (rom/jpn/**, battle HUD in st001/m001), search, default title/pause | later |
| U2 | Layar 16:9 / 4:3 (safe area), Bingkai pane, Tampilkan placeholder, Terjemahan (with a base) | later |
| U3 | 2D render of panes (rect/shape/picture/corner colours/mask) | later |
| U4 | Tap a pane: info, texture window, Edit tekstur, Warna sudut, Lepas pilihan, pane tree | later |

### 6. Cutscene
| ID | Feature | Status |
|---|---|---|
| C1 | Scene list rom/demo/<group>, default evp000_00 | later |
| C2 | Latar (stage), Kamera adegan / free camera | later |
| C3 | Playback: letterbox 2.35, actors posed, lights from obj_*, timeline with cut marks | later |
| C4 | Captions from the game font atlas (base patch: translated set from rom/battle.arc), fallback "Teks adegan #id" | later |
| C5 | Info panel, tap an actor → Edit <tex> / Buka di Karakter | later |

### 7. Mod wizard
| ID | Feature | Status |
|---|---|---|
| D1 | Steps Info / Perubahan / Periksa / Ekspor, Kembali / Lanjut | ok* |
| D2 | Info fields (ID, Nama, Versi, Pembuat, Deskripsi, Lisensi; stored), "Sudah diuji di", "Hanya boleh dimainkan di base yang dicentang", validation | ok* |
| D3 | Gambar pratinjau (Dari Karakter / Dari Peta / Pilih gambar / Hapus; 640×360 JPEG ≤512 KB) | ok* (Dari Karakter = the last picture of the 3D view, taken when leaving Karakter; Pilih gambar; Hapus; no Dari Peta) |
| D4 | Perubahan step: list + texMode (a: ganti di file game / b: paket HD), HD names (base / JP + base), mips, hdWarnings | ok* |
| D5 | Periksa: build + re-apply + the web's check for what crashes the game; "Model berat" with Ringankan and the Blender advice; Rincian | ok* (core: golden verify) |
| D6 | Ekspor .sb3umod (`<id>-<version>.sb3umod`) | ok* (core: golden) |
| D7 | Zip Riivolution (`sb3umods-<id>-riivolution.zip`) | ok* (core: golden) |
| D8 | Zip tekstur Dolphin (`S3HJ08-tekstur.zip`, `_mipN`) | ok* (PNG names/pixels golden; PNG bytes differ from the browser's encoder) |
| D9 | Buka .sb3umod (apply as one undo step, fill the form); also from a share / "open with" intent | ok* (also VIEW / SEND intents) |
| D10 | Kirim ke Library: the package into Download/SB3Utage Mod Studio, then basaraserver.ai.id/kreator/kirim in the browser | ok* (the file is chosen there by hand: a browser can't be handed a file; Android 8-9 asks where to save) |
| D11 | Export asks first when the mod will crash the game | ok* |
| D12 | "Periksa mod (.sb3umod)" page for someone else's mod (verify.html) | later (open the mod with "Buka .sb3umod", then Periksa) |

### 8. Perubahan + history
| ID | Feature | Status |
|---|---|---|
| H1 | Drawer: Sekarang di mod (per file, per member, notes, Kembalikan / Kembalikan file), HD rows | ok* |
| H2 | Undo / redo (120 steps, labels, toasts), Riwayat with goto | ok* (core: tested) |
| H3 | pruneEdits (back to original bytes → dropped) | ok* (core: tested) |
| H4 | Leaving with edits asks first (Back) — native: also keep edits across process death (new) | ok* (asks before leaving; edits are NOT kept across process death yet) |

### 9. Base dialog
| ID | Feature | Status |
|---|---|---|
| B1 | JP asli / JP + patch terjemahan, Pilih .patch (SB3UPAT1 reader, errors) | ok* |
| B2 | Base used by Menu, captions, HD names, Riivolution, tested tags | ok* (HD names, Riivolution, tested tags; Menu/captions deferred) |

### 10. Guide
| ID | Feature | Status |
|---|---|---|
| G1 | Help dialog (workflow text, shortcuts, links) | ok* |
| G2 | Panduan (panduan.html content, native screen) | ok* (opens the web panduan) |

### Persistence (native equivalents)
| Web | Native | Status |
|---|---|---|
| localStorage sb3ums.theme / meta / tested / testedExtra / basesOnly | SharedPreferences "sb3ums" (Prefs.kt) | ok* |
| IndexedDB lastHandle | persisted SAF Uri permission (+ the base .patch Uri) | ok* |
| IndexedDB texindex | cache file in filesDir/texindex keyed by TMD (TexIndexCache) | ok* |

## Suara (1.2.0-beta)
How it is built, and what was measured:
- **Same bytes as the web.** The encoder, the limiter, the loop seam, the song lists and the packages are compared with
  today's JS from the samples on (suites suara, suaraedit, suarapaket). What comes before differs by nature: every phone
  and every browser decodes an MP3 a little differently. The resampler works its weights out once per place between two
  samples instead of for every sample (`exact = true` is the web's formula, golden-tested; the quick one is within 1.2e-7).
- **Kotlin is fast enough**, no C++: 100 s of stereo from 44.1 kHz on this PC: bring in 1.1 s, render 0.4 s, encode 0.5 s
  (two threads, one for each channel); the web needs 5.5 s for the same in Edge. 5 minutes: 10.4 s for everything.
- **Memory.** Samples are mapped files (`SampleStore`, in filesDir/suara/sampel), never on the Java heap; decoding,
  resampling, rendering and encoding work in pieces. SoundPanelTest runs 5 minutes of stereo through all of it in a
  program of its own with a 64 MB heap (57 MB used at the most, by the 11 MB result and garbage). The files get real space
  first (posix_fallocate): writing to a mapped file on a full disk would end the app. Replaced sounds are files too
  (`SoundKeep`, emptied at the start), because every undo step keeps its version.
- **Threads.** `Suara` decodes, renders and encodes on a thread of its own; only the finished file goes to the studio's
  worker, as one undo step. Progress and "Batal" work through the `step` callback that every long loop calls.
- **sound/ is read late.** A disc knows its list anyway; `SafFolderGame.soundFiles` lists one folder of sound/ when it is
  wanted, the lengths come from the first 80h bytes, 48 files at a time.
- **Playing** is an AudioTrack fed by a thread, so a loop goes round on its sample. AUDIOFOCUS_LOSS(_TRANSIENT),
  ACTION_AUDIO_BECOMING_NOISY, another tab or section, and onStop all stop it; the screen stays on while something plays,
  records or is being encoded.
- **Recording** is an AudioRecord (48, 44.1 or 16 kHz mono, the phone's noise suppressor and gain control when it has
  them). All-zero samples = Android's microphone switch is off, which gets words of its own.
- Different from the web on purpose: the panel opens a sound at full height; one refusal text for "ask again" and one for
  the phone's settings; a typed number counts when a button is pressed; 5 tabs with the icon over the word.

## Release checklist (1.2.0-beta)
- [x] golden files made again from the web of 12-24 with Suara (2888cb7f); JVM tests: 61 tests (60 pass, 1 skipped:
  BasepatchTest, the Full v1.3.2 .patch is not on this PC), 36 golden suites / 3259 cases compared, 0 failed
- [x] a package with a song and a voice line made here (SoundPanelTest.webCheckerSaysSafe): `verify_mod.mjs` "Aman" with the
  same findings, `sb3umod.py verify --orig` OK, the library's `validate.py` without errors or holds (one warning: no
  preview.jpg)
- [x] 70 screenshot tests, 140 PNGs: light + dark, 393 and 360 dp, long ones for the two sound editors
- [x] signed release APK in `<repo>/out/` with SHA256SUMS (values in the session log); no game data, no keys inside; no call
  that Android 8 lacks (every platform method in the DEX compared with the SDK's api-versions.xml)
- [x] no adb / emulator (phones are used by other sessions)
- [ ] first run on a phone (see "Next": the short manual test)

## Notes, decisions, known gaps
- 2026-12-06: `apps/android` (WebView APK) removed, then `docs/modstudio/js/host.js` and its studio.js hooks (owner's
  decision). The golden script resolves 'three' like the page's import map (golden/three-resolve.mjs) to import the
  view modules in Node.
- Disc reader: copied from U3Wii-Android `dev/1.0.8` (54064d9). Another agent optimises it on `perf/rvz-read`; re-copy
  when that merges.
- 2026-12-07: owner's decision "native beta, smaller scope" replaces "full parity before release": 1.0.0-beta ships
  Shell, Start, Karakter, Semua Tekstur, Mod, Perubahan, base dialog, guide; Peta / Menu / Cutscene / Model 3D are
  deferred (not dropped) and the app says so (start page, help).
- App structure: `StudioViewModel` runs every studio operation on ONE worker thread (core `Studio` is single-threaded
  like the JS) and fills `UiState` (Compose state); screens only read `UiState` and call `StudioActions`, so the
  screenshot tests fill the state by hand. The GL view (`ModelView`) is made once by the view model and moved between
  compositions; GL work is queued inside `ModelRenderer` so it survives the view being detached, and a failing shader /
  GL task is skipped and shown as a toast ("Galat tampilan 3D: ...") instead of crashing the GL thread.
- Additions over the web studio (phone needs): "Buka game lain" in the site menu (the web reloads the page), a confirm
  before another game replaces unexported edits, Back closes dialogs / goes to Karakter / asks before leaving with edits.
- 2026-12-24: Ringankan uses meshoptimizer 1.3's C++ (`disc/src/main/cpp/meshopt`, unchanged) instead of the web's WASM
  build of the same version; `sb3ums_mesh` is a library of its own, so the PC tests load the same code as a DLL.
- 2026-12-24: the mod check reads every member under `Guard.strict` (a ThreadLocal): the parsers, which answer 0 for reads
  behind the end like the JS, throw `Outside` with the web's words instead. HotSpot drops exception messages after many
  throws, so the tests run with -XX:-OmitStackTraceInFastThrow (Android keeps them).
- 2026-12-24: "tekstur ukuran HD tidak ikut" no longer counts textures a Model 3D import ADDED (they are in the package);
  the web still counts them (modwizard.js, worth the same fix there).
- 2026-12-24: Kirim ke Library writes to Download/SB3Utage Mod Studio through MediaStore (Android 10+, no permission) and
  opens the site; the portal's /kreator/studio takes posts from the web studio only, so the file is picked by hand there.

- 2026-12-26: Efek keeps its own character (a menu in the tab, because the list of characters is another tab here); after a change
  the colour controls go back to rest, so the picture shows what the mod holds (the web keeps "Satu warna" on). Colours come
  from presets or three strips and a code: Android has no colour field. The painter keeps at most 24 MB of textures.

- 2026-12-27: Model jurus (studio/SkillModels.kt = js/skillmodels.js): a model belongs to the character its file lies with
  (Chars.charOf), whichever list is open; a skill's model stands still until a motion is picked. Studio.follow carries a change to
  the mod's other files that held the very same member; Studio.owner is the border (the game's own files, each extra character).
- 2026-12-27: Pisahkan bagian left the material count (+0x08) and, for UV islands, the draw count (+0x28 / +0x2C) of the
  rModel's header at the old numbers, and the copied material's GPU commands off their 32-byte line, on the web and here, up
  to 1.2.0-beta: the mod check says "crash". Fixed in both.

### Known gaps (1.3.0-beta)
- Buat Karakter and packages with an extra character (format_version above 1): the web and Windows only.
- Not in the app: Gerakan, Edit bentuk, Kuas bobot, Peta, Menu, Cutscene, the "Periksa mod" page for a file
  (verify.html), and Tes di game (Windows app only).
- Suara: as on the web not yet: sound effects and short shouts (other formats), voice lines longer than the original, new
  extra sounds. Codecs, microphone, audio focus and Bluetooth delay are only known from the documentation (no device test).
- An encoding that runs while Android ends the app in the background is lost (no foreground service).
- Nothing has been reported from a device yet: GL viewer, SAF folder walk, JNI disc reader and simplifier on Android, pickers, intents,
  MediaStore.
- Edits are not kept across process death (Android may kill the app in the background); Back asks before leaving.
- Hardware keyboard: only Ctrl+Z / Ctrl+Y / Ctrl+Shift+Z / Alt+1..3 (no Space / F / slash like the web).
- D8: the Dolphin zip's PNG bytes come from the core encoder, not the browser's (names and pixels are the same).
- Texture mode b (HD pack inside the .sb3umod) and palette textures are not in the studioflow golden (their parts are
  golden-tested in the tex / dolphin / sb3umod suites).
- R8 / minify is off; turn it on only together with a device test.
- The intent filter takes VIEW / SEND of any application/octet-stream or zip (content Uris carry no extension); a
  file that is not a package shows "Paket tidak bisa dibuka".

## Next
1. First run on a phone (the owner or a tester; no adb needed), the short manual test in this order:
   1. Install, open: the start page shows (light / dark follows the phone); the theme button cycles; the status bar
      icons stay readable in both themes.
   2. "Pilih file RVZ/ISO" -> the JP RVZ: "Membaca ..." then Karakter with 30 characters, the app bar menu names
      "Dump asli S3HJ08 (Jepang)". Failure here = the JNI disc reader on Android (DiscImage.open / nRead) or the SAF fd.
   3. Date Masamune -> Kostum 1 -> pl000: the 3D model shows with textures, it plays "Siaga", drag rotates, pinch
      zooms, double tap centres. A black / missing view, or a toast "Galat tampilan 3D", = GL (shader, bone texture,
      EGL config): send the toast text and logcat tag SB3UMS-GL.
   4. Tekstur tab: Ubah warna, move Hue: the model changes live; Terapkan -> toast "... masuk ke mod", Perubahan [1].
   5. Senjata tab: Cek then Tukar (set 0 -> slot 1): the weapon shows, Perubahan lists the ARC.
   6. Tekstur (bottom nav): the index builds ("Mengindeks ..."), thumbnails appear while scrolling; open one, Ekspor
      PNG saves through the system picker.
   7. Mod: fill Info, Lanjut to Periksa -> "Aman."; Ekspor .sb3umod saves; install it in the SB3Utage app (1.0.8.1+)
      and check the recolour / swap in game. Also Zip Riivolution in Dolphin.
   8. Open the saved .sb3umod from a file manager / Telegram ("Buka dengan"): it opens into the studio.
   9. "Pilih folder" with an extracted game folder (files/ or DATA/files): same as 2.
   10. Back with edits asks; kill and reopen: "Buka lagi" opens the same game.
   11. Karakter > Model 3D: hide a part (eye), undo; "Pilih file .glb" with a small hat: it shows on the model, "Seret di
       tampilan 3D" moves it with one finger, "Tambahkan ke mod" puts it in. Tekstur of the hat visible = the preview's GL.
   12. Ringankan: the slider changes the model within a moment, "Lihat garis segitiga", "Tahan: sebelum", Terapkan.
   13. Mod > Periksa, then Ekspor > "Kirim ke Library": the file is in Download/SB3Utage Mod Studio, the browser opens the
       makers' page, its file button finds the file. (Don't press send for a test mod.)
   14. Suara: open Date Masamune, tab Suara: the list with lengths appears within a few seconds (longer the first time from a
       folder); play and stop a line; Musik: play a song, let the phone's screen alone for a minute (it stays on), pull out the
       headphones (it stops), press Home (it stops).
   15. Open a voice line, Rekam: Android asks for the microphone; speak, Selesai: the drawing shows the words, "Dengar hasil"
       and "Aslinya" are about as loud. Refuse the permission once on purpose: the text says what to do.
   16. Musik: pick an MP3 of 3 to 5 minutes: how long "Membaca suara…" and "Menyimpan suara…" take; drag "Ulang dari",
       "Sambungan ulang"; Pakai di mod; Batal once in between.
   17. Export, install in the SB3Utage app, hear the voice line and the song (with its loop) in a stage.
   18. Efek: the pictures appear within a few seconds and while scrolling; Satu warna, pick green, "Pakai untuk semua efek"; open
       one effect, move Geser (how fast does the picture follow?), swap it for one of another character; export, see it in a stage.
   19. Karakter > Matsu > Model jurus: the hawk and the boar open with their pictures, stand still, move with "Gerakan N";
       recolour the hawk, export, open the package again, recolour once more: Perubahan shows it in every file that has the hawk;
       see it in a stage as Matsu, and with Matsu as an opponent.
2. After the device run: fix what it finds; R8 if the size matters.
3. Later stages, in the owner's order (2026-12-24):
   1. **Gerakan**: LmtDoc.kt, Fx.kt and FxEdit.kt read and write already; to port: motionedit.js, animgltf.js, the rest of
      fx.js (setEffectEvents, importCall, addRecord, importEffect, carryEffects), callsOf / paintCall of effects.js and the panel.
   2. **Edit bentuk + Kuas bobot**: ObjMesh.kt (MeshEdit) is ported and golden-tested; to port: the brushes (sculpt,
      weights) and one-finger painting in ModelView.
   3. **Peta** (P*: MapViewer over core gl/MapBuild + MapCamera, touch fly controls, panels, "Dari Peta"), **Menu** (U*:
      MenuCanvas over SceneData.drawList), **Cutscene** (C*: CutscenePlayer over SceneData.frame + captions).
   Also open: keeping edits across process death (Studio.edits / notes / hd saved to filesDir).

## Session log
- 2026-12-27 (session 9, branch release/modstudio-1.3.0 from 0b8a34fd): 1.3.0-beta as it is to be released, versionCode 131. The
  models of the skills (SkillModels, from the web's skillmodels.js) with their own motions; a change reaches every copy of a
  model (Sb3umod, Studio.follow), never across the game's and an extra character's; the 3D view and the weapon list follow the
  character of the opened file when two lists are unfolded. Pisahkan bagian: counts and alignment (web too). New suite
  skillflow (35 cases, five packages through open / change / save); SkillModelsTest.sameAsTheBrowser makes the web's own
  packages (tools/modstudio/skill_packages.mjs) again: five of five byte for byte. Not run on a device.
  Tests: core 70 (BasepatchTest needs the translation), app 86 (EfekFlowTest skipped without the game files), 0 failed.
  Built on the laptop, packed and signed here (:app:packageRelease): 8917929 bytes,
  sha256 5305f3fe7ff6918d7a45918516d061f5fc01564b046264e7a0cd8cf9cc7c3034, the same certificate as before.
- 2026-12-26 (session 8, branch feature/modstudio-efek from b0041a14): the Efek tab. FxEdit, FxPaint and studio/Effects in the
  core, FxCanvas and Efek (controller) and EfekPanel in `:app`; new suites fxedit and fxpanel, fxcopy has a second case.
  EfekFlowTest plays through the panel with the real game files (needs `sb3u.files`, skipped without them). Found by the check of
  a whole mod (FxEditTest.webCheckerAgrees): an effect that the character as an opponent has too (enemy/mNNN.arc) went into that
  copy WITHOUT the models and pictures added for it, on the web as well: the mod check said "crash". Changed in sb3umod.js and
  Sb3umod.kt; `tools/sb3umod/modpkg.py` (command line only) still lacks it. Not run on a device.
  Tests: core 65 (1 skipped: BasepatchTest, needs the translation), app 84, 0 failed. Signed release APK, versionCode 130,
  8917929 bytes, sha256 bf2f157e40123a5191e8b3e9adbdb7f94d663f37eb8af79b62c2ea453c639d1b, the same certificate as before.
- 2026-12-24 (session 6): the Suara tab. The core of the web's 2888cb7f in Kotlin (Dspw, Pcm, SoundList, Sounds,
  SoundPanel, Samples, WavIn), new suites suara, suaraedit, suarapaket; the panel, player, recorder and decoders in `:app`.
  Found from the screenshots and the review: marks at the very ends could not be seen, the search hint broke into two
  lines, the "getting it" icon was missing, headings shared a key, opening a second game while lengths were read showed
  "disc closed". Changed for 1.1.0-beta too: the Perubahan step counted 0 for files without rows. Signed release APK:
  `<repo>/out/SB3Utage-Mod-Studio-1.2.0-beta-android.apk`, versionCode 120, 8819613 bytes, sha256
  6e2d2b3fe74905e9fa3b9f151b19c7718cf4b50ee386febbb7a1b7683a8ff063, the same certificate as before (11950a29...ee637f), new
  permission RECORD_AUDIO. Not run on a device.
- 2026-12-24 (session 5, branch feature/modstudio-native from d89754b4): stage 1. The core brought up to the web of today
  (draw counts at RMD +0x28/+0x2C, texture sizes, motion repair in "Buka paket", effects in the copies, bases fields,
  package checks); goldens renewed, new suites lmtdoc, fx, fxcopy, light, verify, m3dflow; Model 3D, Ringankan, the mod
  check, Kirim ke Library; motions grouped by kind; 48 dp controls. Signed release APK:
  `<repo>/out/SB3Utage-Mod-Studio-1.1.0-beta-android.apk`, versionCode 110, 8672089 bytes, sha256
  2091f62fb4fb0b108a75c535c1a3e32999d42cc97ce5d9c5d040fb28f9426919, APK Signature Scheme v2, the same certificate as 1.0.0-beta
  (11950a29...ee637f), arm64-v8a + armeabi-v7a (libsb3ums_disc.so, libsb3ums_mesh.so, 16 KB pages, zipalign -P 16 OK),
  no game data inside. Not run on a device: no emulator image on this PC, phones not touched.
- 2026-12-07 (session 4, after session 3 was stopped by mistake at 08:43): session 3's work (core studio/, the app's
  screens, StudioFlowTest + golden, Paparazzi, every-character glslang check) built and tested green, then committed in
  pieces. Fixed from the screenshots: the app bar on 360 dp (two-line title), the Mod badge shifting its label, the
  detail picture tiny in "Pas" zoom, step labels clipped ("2."), fields side by side not aligned. Fixed from review:
  confirm dialogs ran "cancel" on a tap outside (a PNG import was committed resized), recolour previews dropped the
  last slider value, thumbnails decoded after scrolling away, PNG export on the main thread, the old model left in the
  view after opening another game, a GL error crashing the GL thread (now a toast), system bar icons ignoring the
  app's theme, no way back to the start page ("Buka game lain"), help listing shortcuts that don't exist, the app not
  stripping native libs (+9 MB). Narrow (360 dp) screenshot set added. Signed release APK built: `D:/basara_scratch/modtool/native/SB3Utage-Mod-Studio-1.0.0-beta-android.apk`, versionCode 100 / 1.0.0-beta,
  7983272 bytes, sha256 316844634c9e2a976502f5517b93246b1cd1e0ee1e8e3f9b330d6827b615dea2, APK Signature Scheme v2,
  cert CN=DeZer04, OU=SBH2HEROES-INDO, O=DeZer04, C=ID (SHA-256 11950a29...ee637f), arm64-v8a + armeabi-v7a
  (libsb3ums_disc.so stripped, 16 KB pages, zipalign -P 16 OK).
- 2026-12-07 (session 3): owner decision "native beta, smaller scope". core studio/ (Studio, Chars, CharTex, AllTex,
  ModPackage), studioflow golden, the Compose app (StudioViewModel, screens, Prefs, Pictures, icons), Paparazzi tests,
  every-character glslang check. Stopped before committing.
- 2026-12-06 (session 2): owner decisions applied (host.js removed with its studio.js hooks, the Electron check kept and
  checked headless; versionName 1.0.0-beta; the leftover apps/android build folder deleted; ABIs arm64-v8a +
  armeabi-v7a). M1 finished: mdl0build, mdl0edit, gltf, m3dmesh, map data, menu and cutscene data. M2 on the PC: the
  reader built for the host reads the JP RVZ identical to the extracted folder (all 19585 files); DiscGame and
  SafFolderGame written, the debug APK builds; no device test (adb not used).
- 2026-12-06 (session 1): M0 done (skeleton builds a debug APK with the native disc lib); M1 formats ported and
  golden-tested: zlib/zip, ARC, TEX/PLT, GX, RMD, LMT/Poser, XFS, LDS, LSP, MCL, captions, Dolphin, VCDIFF, .sb3umod,
  texindex, weapons, paint, basepatch, MDL0 document. Not yet: mdl0build, mdl0edit, m3dmesh, gltf, stage/battlefield.
