# Mod Studio: third-party code

The Mod Studio (this folder, GPL-3.0 with the rest of the repository) ships no game data: every model, texture and
motion is read at runtime from the player's own disc image or extracted folder, in their browser.

| Component | Version | Licence | Where | Used for |
|---|---|---|---|---|
| three.js | r170 (0.170.0, npm) | MIT | `vendor/three-0.170.0/three.module.min.js`, licence in `LICENSE.txt` | WebGL rendering |
| three.js OrbitControls | r170 (`examples/jsm/controls/OrbitControls.js`) | MIT (three.js) | `vendor/three-0.170.0/OrbitControls.js` | orbit camera |
| three.js TransformControls | r170 (`examples/jsm/controls/TransformControls.js`) | MIT (three.js) | `vendor/three-0.170.0/TransformControls.js` | move / rotate / scale gizmo of the Model 3D import |
| fflate | 0.8.2 (npm, `esm/browser.js`) | MIT | `vendor/fflate-0.8.2/fflate.esm.js`, licence in `LICENSE.txt` | zlib for ARC members, zip for `.sb3umod` and Riivolution exports |
| meshoptimizer (the simplifier only) | 1.3.0 (npm, `meshopt_simplifier.js`, WebAssembly inside) | MIT | `vendor/meshoptimizer-1.3.0/meshopt_simplifier.js`, licence in `LICENSE.md` | which triangles stay in "Ringankan" (loaded when that tool is opened) |
| fzstd | as vendored by the ISO patcher | MIT | `../patcher/disc/vendor/fzstd.js` (shared, not copied) | Zstandard groups of RVZ files |
| SB3Utage disc engine | this repository | GPL-3.0 | `../patcher/disc/engine.js` (shared) | RVZ / Wii ISO reading |
| Lucide icons | 0.460.0 (npm `lucide-static`, a subset of `icons/*.svg`) | ISC (portions MIT, Feather) | `vendor/lucide-0.460.0/sprite.svg` (the SVG paths as `<symbol>`s, nothing else changed), licence in `LICENSE` | the studio's icons |
| IBM Plex Sans / Mono, Shippori Mincho B1 | Google Fonts subsets (Latin, Latin Extended; 宴 alone for the banner) | SIL OFL 1.1 | served by the site: `../assets/fonts/*.woff2`, licences `../assets/fonts/OFL-*.txt` | page text |

The files under `vendor/` are unmodified copies of the npm packages named above (`three@0.170.0`,
`fflate@0.8.2`, `meshoptimizer@1.3.0`; the Lucide sprite is the listed SVGs of `lucide-static@0.460.0` wrapped as symbols), pinned by version;
nothing is fetched from a CDN at runtime (the fonts come from the site too).

Written for the studio (no third-party code): the CMPR (GX DXT1) encoder and the GX texture decoders (`js/tex.js`;
gctex, GPL-2.0-or-later, was a reference for the format only), the VCDIFF encoder (`js/vcdiff.js`, RFC 3284), the
MT ARC / rModel / MDL0 / LMT readers (`js/arc.js`, `js/rmd.js`, `js/lmt.js`), the MDL0 writer and 3D edits
(`js/mdl0doc.js`, `js/mdl0build.js`, `js/m3dmesh.js`, `js/objmesh.js`, `js/m3dlight.js`, `js/sculpt.js`, `js/weights.js`; the NW4R display-list rules were checked against the
doldecomp/ogws decompilation as a reference, no code taken), the glTF 2.0 / PNG writer and reader (`js/gltf.js`).
The sound code (`js/dspw.js`: DSP-ADPCM decoder and encoder, the game's DSPW and STRQ files; `js/pcm.js`: resampling, limiter, loop) was written for
the studio from the game's own files; audio files are decoded by the browser.
The VCDIFF decoder is the web patcher's (`../patcher/patcher-core.js`).
