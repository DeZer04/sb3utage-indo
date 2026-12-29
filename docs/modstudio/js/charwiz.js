// The "Buat Karakter" page (beta; the switch in the help hides it): a new character from one of the game's generals, in eight steps. The
// logic is charcore.js; this file is the page. The work is kept in the browser after every change (kv 'maker.drafts'),
// so the player can leave at any step and go on later.
//  1 Karakter asal, 2 Nama, 3 Tampilan (own model from Blender, colours; the model beside it), 4 Senjata, 5 Gambar,
//  6 Kekuatan (and the partner), 7 Jurus (skills on other buttons, effects), 8 Periksa & simpan
// Every sentence here is a draft until the owner has approved it (TEKS.md of the character creator).
import { Arc, TYPES } from './arc.js';
import { texRGBA } from './tex.js';
import { parseRmd } from './rmd.js';
import { listMotions, readMotion } from './lmt.js';
import { Viewer } from './viewer.js';
import { fileToRgba } from './paint.js';
import { exportGlb } from './gltf.js';
import { loadSimplifier } from './m3dlight.js';
import { weaponPlan } from './weapons.js';
import { putModel } from './charmodel.js';
import { esc, icon, kv, store, toast, toastErr } from './shell.js';
import { BASES, ATLAS, arcPicture, faceUV, blank, blit, gridPreview, portraitPreview } from './roster.js';
import { runVerify } from './verify-run.js';
import { BUTTONS, SKILLS, MOVES, MOST, canMix, canCombo, offers, plainMoves, samePlain } from './moves.js';
import { FX_GROUPS, effectFile, effectsOf, readFx, fxColour, anyFx, paintEffect, dressEffects } from './charfx.js';
import { createPainter } from './fxpaint.js';
import { answerOf } from './verify.js';
import { RULES, ownThings, FIRST_BASES, ALLIES, COLOUR, newDraft, readDraft, giveIds, shortIds, readBase, strengthOf, colourParts, modelPath, modelMember, weaponPath, dressWeapon, readOwn, paintPart, makePictures, checkDraft, buildCharacter } from './charcore.js';

const $ = id => document.getElementById(id);
const short = n => n.split('\\').pop();
const KEY = 'maker.drafts', SWITCH = 'beta.maker';
const STEPS = [['base', 'Karakter asal'], ['name', 'Nama'], ['colour', 'Tampilan'], ['weapon', 'Senjata'], ['picture', 'Gambar'], ['strength', 'Kekuatan'], ['moves', 'Jurus'], ['check', 'Simpan']];
const PARTS = { body: 'Baju', coat: 'Jubah', hair: 'Rambut' };
const PARTS_OF = { '23_1': { coat: 'Bawahan' } };       // <general>_<costume>: where the game's own word doesn't fit what it is
const partName = (d, p) => (PARTS_OF[`${d.base}_${d.costume}`] || {})[p] || PARTS[p] || 'Bagian lain';
const FX_NAMES = { square: 'Serangan biasa', skill: 'Jurus', ougi: 'Serangan khusus', basara: 'Serangan Basara' };
const skillName = k => `Jurus ${BUTTONS[k].name}`;
const STRENGTHS = [['health', 'Kesehatan', 'hp'], ['attack', 'Serangan', 'attack'], ['defense', 'Pertahanan', 'defense']];

/** a name drawn with the browser's own letters (charcore.js makePictures) */
function drawText(s, w, h, { vertical = false } = {}) {
  const c = document.createElement('canvas'), g = c.getContext('2d', { willReadFrequently: true }), fam = '"Yu Mincho", "Hiragino Mincho ProN", "Noto Serif JP", Georgia, serif';
  c.width = w; c.height = h;
  const chars = [...s], font = px => { g.font = `700 ${px}px ${fam}`; };
  g.textAlign = 'center'; g.textBaseline = 'middle'; g.lineJoin = 'round'; g.strokeStyle = '#14121a'; g.fillStyle = '#ffffff';
  const put = (t, x, y, px) => { g.lineWidth = Math.max(2, px / 6); g.strokeText(t, x, y); g.fillText(t, x, y); };
  if (vertical) {
    const step = Math.min(h / Math.max(1, chars.length), w * 0.9), px = Math.floor(step * 0.86);
    font(px);
    chars.forEach((ch, i) => put(ch, w / 2, (h - step * chars.length) / 2 + step * (i + 0.5), px));
  } else {
    let px = Math.floor(h * 0.78);
    font(px);
    const wide = g.measureText(s).width;
    if (wide > w - 8) { px = Math.max(8, Math.floor(px * (w - 8) / wide)); font(px); }
    put(s, w / 2, h / 2 + 1, px);
  }
  return { rgba: new Uint8Array(g.getImageData(0, 0, w, h).data), w, h };
}
/** a picture of any size, whole and not stretched, into the part of the big picture that the game shows */
async function bigPicture(source, sw, sh) {
  const c = document.createElement('canvas'), g = c.getContext('2d', { willReadFrequently: true }), k = Math.min(440 / sw, 390 / sh);
  c.width = c.height = 512; g.imageSmoothingQuality = 'high';
  g.drawImage(source, 256 - sw * k / 2, 426 - sh * k, sw * k, sh * k);
  return { rgba: new Uint8Array(g.getImageData(0, 0, 512, 512).data), w: 512, h: 512 };
}
/** the pictures inside a .glb, read by the browser */
const decode = async (bytes, mime) => { const p = await fileToRgba(new Blob([bytes], { type: mime })); return { rgba: new Uint8Array(p.rgba), w: p.w, h: p.h }; };
const toHex = c => { const h = c.hue / 60, s = Math.min(1, c.sat / 2), f = n => { const k = (n + h) % 6; return Math.round(255 * (1 - s * Math.max(0, Math.min(k, 4 - k, 1)))); }; return '#' + [5, 3, 1].map(n => f(n).toString(16).padStart(2, '0')).join(''); };
const fromHex = x => { const [r, g, b] = [1, 3, 5].map(i => parseInt(x.slice(i, i + 2), 16) / 255), mx = Math.max(r, g, b), d = mx - Math.min(r, g, b); const h = !d ? 0 : mx === r ? ((g - b) / d + 6) % 6 : mx === g ? (b - r) / d + 2 : (r - g) / d + 4; return { hue: Math.round(h * 60), sat: +(mx ? 2 * d / mx : 0).toFixed(2) }; };

export function initMaker(ctx) {
  const { S, busy, busyText, download, registerView, go } = ctx;
  const M = { list: null, rest: [], d: null, info: null, look: null, viewer: null, atlas: null, built: null, timer: 0, paint: 0, wet: new Set(), own: { model: null, weapon: null, notes: [] }, turn: 0, opening: 0 };

  // ---------------------------------------------------------------------------------------------- the beta switch
  const on = () => store.get(SWITCH, true) !== false;
  function showSwitch() {
    for (const id of ['navMaker', 'navMaker2']) $(id).hidden = !on();
    $('betaMaker').checked = on();
  }
  $('betaMaker').onchange = () => { store.set(SWITCH, $('betaMaker').checked); showSwitch(); };
  showSwitch();

  $('makerView').innerHTML = `
  <div class="wiz mk">
    <div class="row"><h1 id="makerTitle" class="grow" style="font-size: var(--fs-xl)">Buat Karakter <span class="beta-tag">Beta</span></h1>
      <button id="mkHomeBtn" class="btn ghost sm" type="button">${icon('arrow-left')}Semua karakterku</button></div>
    <section id="mkHome" class="wstep">
      <p class="small">Buat karakter baru dari karakter yang sudah ada di game. Gerakannya sama. Nama, warna, gambar, dan kekuatannya pilihanmu.</p>
      <div id="mkList" class="rs-files"></div>
      <div><button id="mkNew" class="btn primary" type="button">${icon('user-plus')}Buat karakter baru</button></div>
    </section>
    <div id="mkWork" hidden>
      <ol class="wsteps mk-steps" aria-label="Langkah">${STEPS.map(([k, t]) => `<li><button class="step" type="button" data-mstep="${k}"><b>${esc(t)}</b><span id="mkSum_${k}">-</span></button></li>`).join('')}</ol>
      <div class="mk-cols">
        <div class="mk-stage"><canvas id="mkCanvas" aria-label="Model karakter"></canvas><span id="mkStageMsg" class="xs"></span></div>
        <div class="mk-form">
          <section class="wstep" data-mstep="base">
            <h2>Pilih karakter asal</h2>
            <p class="small">Karakter barumu bergerak dan menyerang seperti karakter ini.</p>
            <div id="mkBases" class="rs-bases" role="radiogroup" aria-label="Karakter asal"></div>
            <p class="xs muted">Karakter lain menyusul setelah dicoba di game.</p>
          </section>
          <section class="wstep" data-mstep="name" hidden>
            <h2>Siapa namanya?</h2>
            <label class="field"><span class="lbl">Nama karakter</span><input id="mkName" maxlength="40" autocomplete="off"></label>
            <label class="field"><span class="lbl">Nama pasukan (boleh kosong)</span><input id="mkArmy" maxlength="16" autocomplete="off"></label>
            <label class="field"><span class="lbl">Nama Jepang (boleh kosong)</span><input id="mkJa" maxlength="40" autocomplete="off"></label>
            <label class="field"><span class="lbl">Nama pembuat</span><input id="mkAuthor" maxlength="64" autocomplete="off"></label>
          </section>
          <section class="wstep" data-mstep="colour" hidden>
            <h2>Atur tampilannya</h2>
            <fieldset class="box"><legend>Bentuk badan</legend>
              <div class="mk-choice" role="radiogroup" aria-label="Bentuk badan"><label class="chk"><input type="radio" name="mkShape" value="game"> Pakai badan karakter asal</label>
                <label class="chk"><input type="radio" name="mkShape" value="own"> Pakai model 3D buatanku</label></div>
              <div id="mkModelBox" class="rs-files" hidden>
                <p class="small">Buat modelnya di Blender dengan rangka karakter asal. Rangkanya ada di file ini:</p>
                <div class="row"><button id="mkModelGet" class="btn quiet sm" type="button">${icon('download')}Unduh karakter asal (.glb)</button>
                  <label class="btn quiet sm file">${icon('upload')}Pilih modelku (.glb)<input id="mkModelFile" type="file" accept=".glb,model/gltf-binary,application/octet-stream"></label></div>
                <div id="mkModelSet" class="rs-files" hidden>
                  <div class="edit-row"><span class="grow"><b id="mkModelName"></b><br><span id="mkModelInfo" class="xs muted"></span></span><button id="mkModelDel" class="iconbtn" type="button" aria-label="Hapus model ini">${icon('trash-2')}</button></div>
                  <div class="mk-choice" role="radiogroup" aria-label="Cara memakai model"><label class="chk"><input type="radio" name="mkMode" value="all"> Ganti seluruh badan</label>
                    <label class="chk"><input type="radio" name="mkMode" value="add"> Tambahkan ke badan asal (topi, jubah, dan lain-lain)</label></div>
                  <label class="chk"><input id="mkModelBright" type="checkbox"> Cerahkan gambar modelnya</label></div>
                <div id="mkModelNotes" class="report" aria-live="polite"></div></div></fieldset>
            <div id="mkColourBox"><div id="mkColours" class="rs-files"></div>
              <p class="small muted">Warna kulit tidak ikut berubah.</p></div>
          </section>
          <section class="wstep" data-mstep="weapon" hidden>
            <h2>Atur senjatanya</h2>
            <p class="small">Berlaku untuk ketujuh senjatanya. Kekuatan tiap senjata tetap berbeda.</p>
            <div id="mkWeaponColour" class="rs-files"></div>
            <fieldset class="box"><legend>Bentuk senjata</legend>
              <div class="mk-choice" role="radiogroup" aria-label="Bentuk senjata"><label class="chk"><input type="radio" name="mkWShape" value="game"> Pakai senjata karakter asal</label>
                <label class="chk"><input type="radio" name="mkWShape" value="own"> Pakai senjata 3D buatanku</label></div>
              <div id="mkWeaponBox" class="rs-files" hidden>
                <p class="small">Buat senjatanya di tempat dan arah yang sama dengan senjata asal ini:</p>
                <div class="row"><button id="mkWeaponGet" class="btn quiet sm" type="button">${icon('download')}Unduh senjata asal (.glb)</button>
                  <label class="btn quiet sm file">${icon('upload')}Pilih senjataku (.glb)<input id="mkWeaponFile" type="file" accept=".glb,model/gltf-binary,application/octet-stream"></label></div>
                <div id="mkWeaponSet" class="rs-files" hidden>
                  <div class="edit-row"><span class="grow"><b id="mkWeaponName"></b><br><span id="mkWeaponInfo" class="xs muted"></span></span><button id="mkWeaponDel" class="iconbtn" type="button" aria-label="Hapus senjata ini">${icon('trash-2')}</button></div>
                  <label class="chk"><input id="mkWeaponBright" type="checkbox"> Cerahkan gambar senjatanya</label>
                  <label class="chk"><input id="mkSheath" type="checkbox"> Tetap pakai sarung pedang karakter asal</label></div>
                <div id="mkWeaponNotes" class="report" aria-live="polite"></div></div></fieldset>
          </section>
          <section class="wstep" data-mstep="picture" hidden>
            <h2>Gambar karakter</h2>
            <div class="row"><label class="btn quiet sm file">${icon('image-up')}Pilih gambar<input id="mkCg" type="file" accept="image/*"></label>
              <button id="mkPhoto" class="btn quiet sm" type="button">${icon('image')}Pakai foto model</button></div>
            <p class="xs muted">Paling bagus: gambar PNG dengan latar kosong, seluruh badan atau setengah badan.</p>
            <fieldset class="box"><legend>Letak wajah</legend>
              <label class="field"><span class="lbl">Kiri / kanan</span><input id="mkFx" type="range" min="0" max="440" step="2"></label>
              <label class="field"><span class="lbl">Atas / bawah</span><input id="mkFy" type="range" min="0" max="400" step="2"></label>
              <label class="field"><span class="lbl">Besar</span><input id="mkFs" type="range" min="60" max="400" step="2"></label></fieldset>
            <div class="row"><label class="btn quiet sm file">${icon('image-up')}Pilih lambang (boleh kosong)<input id="mkCrest" type="file" accept="image/*"></label>
              <button id="mkCrestDel" class="btn ghost sm" type="button">${icon('trash-2')}Hapus lambang</button></div>
            <fieldset id="mkSourceBox" class="box" hidden><legend>Dari mana gambar dan modelnya?</legend><input id="mkSource" maxlength="200" autocomplete="off" aria-label="Dari mana gambar dan modelnya?">
              <label class="chk"><input id="mkMine" type="checkbox"> Gambar dan modelnya buatanku, atau aku punya izin untuk memakainya.</label></fieldset>
            <h3 class="small">Seperti ini di game</h3>
            <div class="rs-preview"><canvas id="mkGrid" class="px" aria-label="Layar pilih karakter"></canvas><canvas id="mkBig" aria-label="Gambar besar"></canvas><canvas id="mkBust" aria-label="Wajah saat bertarung"></canvas></div>
          </section>
          <section class="wstep" data-mstep="strength" hidden>
            <h2>Seberapa kuat?</h2>
            <div id="mkStrength" class="rs-files"></div>
            <label class="field"><span class="lbl">Teman yang ikut bertarung</span><select id="mkAlly"></select></label>
            <details id="mkExpert"><summary class="small">Isi angka sendiri</summary><div class="rs-files">${STRENGTHS.map(([, t, k]) => `<label class="field"><span class="lbl">${t}</span><input id="mkX_${k}" type="number" min="0" max="99999" step="1"></label>`).join('')}</div></details>
          </section>
          <section class="wstep" data-mstep="moves" hidden>
            <div id="mkMovesBox" class="rs-files">
              <h2>Atur jurusnya</h2>
              <p class="small">Pilih jurus untuk tiap tombol. Jurus kedua keluar kalau tombolnya ditekan lagi.</p>
              <div id="mkMoves" class="rs-files"></div>
              <div><button id="mkMovesPlain" class="btn ghost sm" type="button">${icon('rotate-ccw')}Kembalikan jurus asli</button></div></div>
            <h2>Atur efeknya</h2>
            <p class="small">Warna untuk cahaya, tebasan, dan ledakan dari serangannya.</p>
            <div id="mkFxShow" class="fx-list"></div>
            <div id="mkFxAll" class="rs-files"></div>
            <details id="mkFxMore"><summary class="small">Atur per serangan</summary><div id="mkFxParts" class="rs-files"></div></details>
          </section>
          <section class="wstep" data-mstep="check" hidden>
            <h2>Periksa & simpan</h2>
            <div id="mkNotes" class="report" aria-live="polite"></div>
            <div><button id="mkSave" class="btn primary" type="button">${icon('download')}Simpan karakter</button></div>
            <div id="mkDone" class="report" aria-live="polite"></div>
          </section>
          <div class="wiz-nav"><button id="mkBack" class="btn ghost" type="button">${icon('arrow-left')}Kembali</button>
            <button id="mkNext" class="btn primary" type="button">Lanjut${icon('arrow-right')}</button></div>
        </div>
      </div>
    </div>
  </div>`;

  // ---------------------------------------------------------------------------------------------- drafts
  let loading = null;                              // read once: a second reading would drop what was added after the first
  const load = () => loading || (loading = (async () => {
    const all = await kv.get(KEY), list = [], rest = [];
    for (const o of Array.isArray(all) ? all : []) { const d = readDraft(o); if (d) list.push(d); else rest.push(o); }
    M.list = list; M.rest = rest;                  // rest: what this version can't read (made by a newer studio): not shown, not lost
  })().catch(e => { loading = null; throw e; }));
  // an own .glb can be 60 MB: it lies apart and is written once, not with every letter that is typed
  const apart = (d, k) => `maker.file.${d.key}.${k}`, files = d => [['model', d.model], ['weapon', d.weapon.own]];
  const light = d => { const l = m => { if (!m || !m.kept) return m; const { glb, ...rest } = m; return rest; }; return { ...d, model: l(d.model), weapon: { ...d.weapon, own: l(d.weapon.own) } }; };
  async function keep() {
    clearTimeout(M.timer); M.timer = 0;
    if (!M.list) return;
    const d = M.d, now = Date.now(), old = [];
    if (d) {
      d.saved = now;
      for (const [k, m] of files(d)) {
        if (!m) old.push(k);
        else if (m.glb && !m.kept) { await kv.set(apart(d, k), m.glb); m.kept = ((await kv.get(apart(d, k))) || []).length === m.glb.length; }
      }
    }
    await kv.set(KEY, [...M.list.map(light), ...M.rest]);
    for (const k of old) if (!files(d).find(f => f[0] === k)[1]) await kv.del(apart(d, k));      // nothing new was chosen meanwhile
    // the store says nothing when it fails (private window, no space left): look whether the work is really there
    if (d && d === M.d && !M.told && !(await kv.get(KEY) || []).some(o => o.key === d.key && o.saved >= now)) { M.told = true; toast('Pekerjaanmu tidak bisa disimpan di browser ini. Simpan karaktermu sebelum menutup halaman.'); }
  }
  /** something changed: shown now, kept a moment later; a finished file is no longer the draft's */
  function changed() {
    M.built = null; $('mkDone').innerHTML = '';
    clearTimeout(M.timer); M.timer = setTimeout(() => keep().catch(toastErr), 500);
    sums();
  }
  function home() {
    M.d = null;
    if (M.viewer) M.viewer.setActive(false);
    $('mkHome').hidden = false; $('mkWork').hidden = true; $('mkHomeBtn').hidden = true;
    $('mkList').innerHTML = M.list.map((d, i) => `<div class="edit-row"><span class="grow"><b>${esc(d.name || 'Belum bernama')}</b><br><span class="xs muted">dari ${esc(BASES[d.base].name)}${d.saved ? ' · ' + esc(new Date(d.saved).toLocaleString('id-ID', { dateStyle: 'medium', timeStyle: 'short' })) : ''}</span></span>` +
      `<button class="btn quiet sm" type="button" data-open="${i}">Lanjutkan</button><button class="iconbtn" type="button" data-del="${i}" aria-label="Hapus ${esc(d.name || 'karakter ini')}">${icon('trash-2')}</button></div>`).join('');
  }
  $('mkHomeBtn').onclick = () => keep().then(home).catch(toastErr);
  $('mkNew').onclick = async () => {
    const b = $('mkNew'); b.disabled = true;       // on a busy computer the kept characters are still being read: one press, one character
    try { await load(); } catch (e) { toastErr(e); return; } finally { b.disabled = false; }
    const d = newDraft('m' + Date.now().toString(36)); d.author = (store.get('meta', {}).author || '').trim(); M.list.push(d); open(d).catch(toastErr);
  };
  $('mkList').onclick = async e => {
    const o = e.target.closest('[data-open]'), x = e.target.closest('[data-del]');
    if (o) await open(M.list[+o.dataset.open]).catch(toastErr);
    if (x) {
      const d = M.list[+x.dataset.del];
      if (!confirm(`Hapus "${d.name || 'karakter ini'}"? Tidak bisa dikembalikan.`)) return;
      M.list.splice(+x.dataset.del, 1); await keep();
      for (const [k] of files(d)) await kv.del(apart(d, k));
      home();
    }
  };
  async function open(d) {
    M.d = d; M.built = null; M.put = null; M.wantModel = M.wantWeapon = false; M.own = { model: null, weapon: null, notes: [] };
    $('mkHome').hidden = true; $('mkWork').hidden = false; $('mkHomeBtn').hidden = false; $('mkDone').innerHTML = '';
    $('mkName').value = d.name; $('mkArmy').value = d.army; $('mkJa').value = d.nameJa; $('mkAuthor').value = d.author;
    $('mkFx').value = d.faceBox.x; $('mkFy').value = d.faceBox.y; $('mkFs').value = d.faceBox.s;
    $('mkSource').value = d.source; $('mkMine').checked = !!d.mine;
    const done = busy('Membuka karakter…');
    try {
      for (const [k, m] of files(d)) {
        if (!m || m.glb) continue;
        m.glb = await kv.get(apart(d, k)) || null;
        if (!m.glb) { if (k === 'model') d.model = null; else d.weapon.own = null; toast(`File ${m.file} tidak ada lagi di browser ini. Pilih lagi filenya.`); }
      }
      await loadBase();
    } finally { done(); }
    show(STEPS.some(([k]) => k === d.step) ? d.step : 'base');
  }

  // ---------------------------------------------------------------------------------------------- the general: values, model, pictures
  async function loadBase() {
    const d = M.d, mine = ++M.opening, base = d.base, pl = BASES[base].pl, path = 'nativeWii/' + modelPath(d);
    const info = await readBase(S.game, base), bytes = await S.game.read(path);
    const def = await S.game.read(`nativeWii/rom/player/${pl}/${pl}_def.arc`), lmt = def && Arc.parse(def).get(`motion\\${pl}\\${pl}`, TYPES.LMT), idle = lmt && listMotions(lmt.data).find(x => x.index === 0);
    const own = await readOwn(S.game, d, decode);
    if (mine !== M.opening || d !== M.d) return;    // another one was chosen meanwhile (arrow keys): nothing of two generals may mix
    M.info = info; M.bytes = bytes; M.idle = idle ? readMotion(lmt.data, idle) : null; M.own = own;
    await showModel(true);
  }
  const picturesOf = arc => new Map(arc.members.filter(m => m.type === TYPES.TEX).map(m => { const p = texRGBA(m.data); return [short(m.name), { rgba: p.rgba, w: p.w, h: p.h }]; }));
  /** the player's own .glb files, read once until they change */
  async function readFiles() { M.own = await readOwn(S.game, M.d, decode); }
  const stopped = k => M.own.notes.some(n => n.of === k && n.level === 'stop');
  /** the character on the stage: the general's body, or the own model exactly as it goes into the file */
  async function showModel(fit = false) {
    const d = M.d, turn = ++M.turn, arc = Arc.parse(M.bytes), game = picturesOf(arc);
    M.look = { parts: [...colourParts(arc, d.base)].filter(([p]) => p !== 'face').map(([p, names]) => [p, names.map(short)]), pics: game };
    let put = null;
    if (M.own.model && !stopped('model')) {
      try { put = await putModel(arc, modelMember(d), M.own.model, { mode: d.model.mode, bright: d.model.bright, tag: 'aaaaaa', lib: await loadSimplifier() }); }
      catch (e) { M.own.notes.push({ level: 'stop', code: 'UNFIT', id: e.message, en: e.message, of: 'model' }); }
    }
    if (turn !== M.turn || d !== M.d) return;               // something newer is on its way
    M.put = put;
    if (!M.viewer) M.viewer = new Viewer($('mkCanvas'));
    M.viewer.setActive(true);
    try {
      const was = [M.viewer.camera.position.clone(), M.viewer.controls.target.clone()];
      M.viewer.setModel(parseRmd(arc.get(modelMember(d), TYPES.RMD).data), new Map([...picturesOf(arc)].map(([k, p]) => [k, { ...p }])));
      if (M.idle) { M.viewer.setMotion(M.idle); M.viewer.fit(); }
      if (fit) { back(1.12); M.wide = false; }
      if (!fit) { M.viewer.camera.position.copy(was[0]); M.viewer.controls.target.copy(was[1]); }
      $('mkStageMsg').textContent = '';
    } catch (e) { console.warn(e); $('mkStageMsg').textContent = 'Model tidak bisa ditampilkan.'; }
    M.wet.clear(); paintAll();
    if (d.step === 'weapon') await showWeapon();
  }
  /** the camera a little further away: what is held in front of the body needs room */
  const back = f => { const c = M.viewer.camera.position, t = M.viewer.controls.target; c.sub(t).multiplyScalar(f).add(t); M.viewer.controls.update(); };
  /** the first weapon in the character's hands */
  async function showWeapon() {
    const d = M.d, turn = M.turn, bytes = await S.game.read('nativeWii/' + weaponPath(d, 0));
    if (!bytes) return;
    const arc = Arc.parse(bytes), own = { weapon: M.own.weapon && !stopped('weapon') ? M.own.weapon : null };
    try { M.wput = await dressWeapon(arc, d, own, { tag: 'aaaaaa', lib: own.weapon ? await loadSimplifier() : null }); } catch (e) { console.warn(e); M.own.notes.push({ level: 'stop', code: 'UNFIT', id: e.message, en: e.message, of: 'weapon' }); return; }
    if (turn !== M.turn || d !== M.d || d.step !== 'weapon') return;
    const pics = picturesOf(arc), models = arc.members.filter(m => m.type === TYPES.RMD).map(m => ({ name: short(m.name), model: parseRmd(m.data) }));
    M.viewer.removeAttachments();
    const { plan } = weaponPlan(M.viewer.model, models), stiff = plan.filter(p => !p.model.wrapper.joints);
    for (const p of stiff.length ? stiff : plan) M.viewer.addAttachment(p.model, pics, p.attach, p.name);      // 22's shuriken only come with joints of their own: better at rest than not there
  }
  /** the changes of the last moment on the model; also before a photo is taken of it */
  function dry() { clearTimeout(M.paint); for (const p of M.wet) paintAll(p); M.wet.clear(); }
  /** the chosen colours on the model */
  function paintAll(only = null) {
    for (const [part, names] of M.look.parts) {
      if (only && only !== part) continue;
      const c = M.d.colours[part];
      for (const n of names) { const p = M.look.pics.get(n); if (p) M.viewer.updateTexture(n, c && c.on ? paintPart(p.rgba, p.w, p.h, c) : new Uint8Array(p.rgba), p.w, p.h); }
    }
  }

  // ---------------------------------------------------------------------------------------------- steps
  function sums() {
    const d = M.d;
    if (!d) return;
    const n = Object.values(d.colours).filter(c => c.on).length, stops = checkDraft(d, M.info, M.own.notes).filter(x => x.level === 'stop').length;
    const t = { base: BASES[d.base].name, name: d.name || 'belum diisi', colour: d.model ? (d.model.mode === 'add' ? 'badan + modelku' : 'model sendiri') : n ? `${n} bagian` : 'belum diubah', weapon: d.weapon.own ? 'senjata sendiri' : d.weapon.colour && d.weapon.colour.on ? 'diwarnai' : 'asli', picture: d.art.cg ? 'sudah ada' : 'belum ada',
      moves: (n => n.length ? n.join(' dan ') + ' diubah' : 'asli')([...(d.moves && !samePlain(d.moves, d.base) ? ['jurus'] : []), ...(d.fx && anyFx(d.fx) ? ['efek'] : [])]), strength: d.expert ? 'angka sendiri' : Object.values(d.strength).every(v => v === 'normal') ? 'sama' : 'diubah', check: stops ? `${stops} belum lengkap` : 'siap' };
    for (const [k] of STEPS) $('mkSum_' + k).textContent = t[k];
  }
  function show(step) {
    const d = M.d;
    if (d.step !== step) { d.step = step; changed(); }
    document.querySelectorAll('#makerView .wstep[data-mstep]').forEach(x => { x.hidden = x.dataset.mstep !== step; });
    const at = STEPS.findIndex(([k]) => k === step);
    document.querySelectorAll('#makerView .step').forEach((b, i) => { if (i === at) b.setAttribute('aria-current', 'step'); else b.removeAttribute('aria-current'); b.classList.toggle('done', i < at); });
    $('mkBack').disabled = !at; $('mkNext').hidden = at === STEPS.length - 1;
    const wide = step === 'weapon';
    if (step !== 'moves') stand();
    if (M.viewer) { M.viewer.removeAttachments(); if (wide !== !!M.wide) { back(wide ? 1.3 : 1 / 1.3); M.wide = wide; } }
    sums();
    ({ base: showBases, name: () => {}, colour: showLook, weapon: showArms, picture: () => showPictures().catch(toastErr), strength: showStrength, moves: showMoves, check: showCheck })[step]();
  }
  document.querySelectorAll('#makerView .step').forEach(b => { b.onclick = () => show(b.dataset.mstep); });
  const move = k => show(STEPS[Math.max(0, Math.min(STEPS.length - 1, STEPS.findIndex(([x]) => x === M.d.step) + k))][0]);
  $('mkBack').onclick = () => move(-1);
  $('mkNext').onclick = () => move(1);

  const put = (cv, img) => { cv.width = img.w; cv.height = img.h; cv.getContext('2d').putImageData(new ImageData(new Uint8ClampedArray(img.rgba), img.w, img.h), 0, 0); };
  async function atlas() {
    if (!M.atlas) try { M.atlas = S.game.has(ATLAS.path) ? arcPicture(await S.game.read(ATLAS.path), ATLAS.member) : null; } catch (e) { console.warn(e); }
    return M.atlas;
  }
  async function showBases() {
    $('mkBases').innerHTML = FIRST_BASES.map(b => `<label class="rs-base"><input type="radio" name="mkBase" value="${b}"${b === M.d.base ? ' checked' : ''}><canvas width="72" height="72" aria-hidden="true"></canvas><span><b>${esc(BASES[b].name)}</b><br><span class="xs muted">${esc(BASES[b].note)}</span></span></label>`).join('');
    $('mkBases').querySelectorAll('input').forEach(r => {
      r.onchange = async () => {
        M.d.base = +r.value; M.d.colours = {}; M.d.moves = null; M.d.fx = null; if (M.d.ally === M.d.base) M.d.ally = -1;
        if (M.d.photo && !(M.d.model && M.d.model.mode === 'all')) { M.d.art.cg = M.d.art.face = null; M.d.photo = false; }      // it shows the general before
        changed(); const done = busy('Membuka karakter…'); try { await loadBase(); } catch (e) { toastErr(e); } finally { done(); } };
    });
    const a = await atlas();
    if (a) $('mkBases').querySelectorAll('canvas').forEach((cv, i) => { const t = blank(72, 72), [u, v] = faceUV(FIRST_BASES[i]); blit(t, a, u, v, 72, 72, 0, 0); put(cv, t); });
  }
  for (const [id, k] of [['mkName', 'name'], ['mkArmy', 'army'], ['mkJa', 'nameJa'], ['mkAuthor', 'author'], ['mkSource', 'source']]) $(id).oninput = () => { M.d[k] = $(id).value; changed(); };
  $('mkMine').onchange = () => { M.d.mine = $('mkMine').checked; changed(); };

  /** one colour choice: a box with a switch, a colour and a light slider */
  const colourBox = (key, name, c, [lo, hi] = [0.4, 5]) => `<fieldset class="box" data-part="${esc(key)}"><legend><label class="chk"><input type="checkbox" class="mk-on"${c.on ? ' checked' : ''}> ${esc(name)}</label></legend>
        <div class="row"><input type="color" class="mk-col" value="${/^#[0-9a-f]{6}$/i.test(c.hex || '') ? c.hex : toHex(c)}" aria-label="Warna ${esc(name)}">
        <label class="field grow"><span class="lbl">Gelap / terang</span><input type="range" class="mk-val" min="${lo}" max="${hi}" step="0.1" value="${c.val}"></label></div></fieldset>`;
  /** tell(colour) whenever something in the box changes; touching colour or light switches it on */
  function onColour(f, tell) {
    const q = s => f.querySelector(s), set = turnOn => { if (turnOn) q('.mk-on').checked = true; tell({ ...COLOUR, ...fromHex(q('.mk-col').value), hex: q('.mk-col').value, val: +q('.mk-val').value, on: q('.mk-on').checked }); };
    q('.mk-on').onchange = () => set(false); q('.mk-col').oninput = () => set(true); q('.mk-val').oninput = () => set(true);
  }
  function showColours() {
    const d = M.d;
    $('mkColours').innerHTML = M.look.parts.map(([p]) => colourBox(p, partName(d, p), d.colours[p] || { ...COLOUR, hue: 210, sat: 1.2, val: 2 })).join('');
    $('mkColours').querySelectorAll('fieldset').forEach(f => onColour(f, c => {
      d.colours[f.dataset.part] = c;
      M.wet.add(f.dataset.part);                    // every part changed since the last look, not only the latest one
      clearTimeout(M.paint); M.paint = setTimeout(dry, 80);
      changed();
    }));
  }
  const noteList = l => l.map(n => `<div class="${{ stop: 'e', warn: 'w', info: 'muted' }[n.level]}">${icon(n.level === 'info' ? 'info' : 'triangle-alert')} ${esc(n.id)}</div>`).join('');
  const triangles = n => `${Math.round(n).toLocaleString('id-ID')} segitiga`;
  function showLook() {
    const d = M.d, own = !!d.model;
    M.wantModel = M.wantModel && !own;
    document.querySelectorAll('input[name=mkShape]').forEach(r => { r.checked = r.value === (own || M.wantModel ? 'own' : 'game'); });
    $('mkModelBox').hidden = !own && !M.wantModel; $('mkModelSet').hidden = !own;
    $('mkModelNotes').innerHTML = noteList(M.own.notes.filter(n => n.of === 'model'));
    if (own) {
      $('mkModelName').textContent = d.model.file; $('mkModelInfo').textContent = M.put ? triangles(M.put.triangles) + ' di game' : '';
      document.querySelectorAll('input[name=mkMode]').forEach(r => { r.checked = r.value === d.model.mode; });
      $('mkModelBright').checked = d.model.bright;
    }
    // the general's colours are only there while something of him is
    $('mkColourBox').hidden = own && d.model.mode === 'all' && !(M.put && M.put.looks.looks.some(l => l.game));
    showColours();
  }
  function showArms() {
    const d = M.d, w = d.weapon, own = !!w.own;
    M.wantWeapon = M.wantWeapon && !own;
    $('mkWeaponColour').hidden = own && !w.sheath;       // nothing of the general's is left to colour
    $('mkWeaponColour').innerHTML = own && !w.sheath ? '' : colourBox('weapon', 'Warna senjata', w.colour || { ...COLOUR, hue: 0, sat: 1.2, val: 1.4 });
    const f = $('mkWeaponColour').querySelector('fieldset');
    if (f) onColour(f, c => { w.colour = { ...c, keepSkin: false }; changed(); clearTimeout(M.arms); M.arms = setTimeout(() => showWeapon().catch(toastErr), 200); });
    document.querySelectorAll('input[name=mkWShape]').forEach(r => { r.checked = r.value === (own || M.wantWeapon ? 'own' : 'game'); });
    $('mkWeaponBox').hidden = !own && !M.wantWeapon; $('mkWeaponSet').hidden = !own;
    $('mkWeaponNotes').innerHTML = noteList(M.own.notes.filter(n => n.of === 'weapon'));
    if (own) { $('mkWeaponName').textContent = w.own.file; $('mkWeaponBright').checked = w.own.bright; $('mkSheath').checked = w.sheath; }
    showWeapon().then(() => { $('mkWeaponInfo').textContent = own && M.wput ? triangles(M.wput.triangles) + ' di game' : ''; }).catch(toastErr);
  }
  /** a file, or how it is used, has changed: read what is new, build, show */
  async function remake(read = false) {
    const done = busy('Menyiapkan model…');
    try { if (read) await readFiles(); await showModel(); changed(); if (M.d.step === 'colour') showLook(); else if (M.d.step === 'weapon') showArms(); } catch (e) { toastErr(e); } finally { done(); }
  }
  const take = async (e, put) => {
    const f = e.target.files[0]; e.target.value = '';
    if (!f) return;
    try { put({ file: f.name, glb: new Uint8Array(await f.arrayBuffer()), bright: false }); await remake(true); } catch (err) { toastErr(err, 'File tidak bisa dibuka'); }
  };
  $('mkModelFile').onchange = e => take(e, m => { M.d.model = { ...m, mode: 'all' }; });
  $('mkWeaponFile').onchange = e => take(e, m => { M.d.weapon.own = m; });
  $('mkModelDel').onclick = () => { M.d.model = null; M.wantModel = true; remake(true); };
  $('mkWeaponDel').onclick = () => { M.d.weapon.own = null; M.wantWeapon = true; remake(true); };
  document.querySelectorAll('input[name=mkShape]').forEach(r => { r.onchange = () => { M.wantModel = r.value === 'own'; if (r.value === 'game' && M.d.model) { if (confirm('Hapus modelmu dari karakter ini?')) { M.d.model = null; remake(true); return; } } showLook(); }; });
  document.querySelectorAll('input[name=mkWShape]').forEach(r => { r.onchange = () => { M.wantWeapon = r.value === 'own'; if (r.value === 'game' && M.d.weapon.own) { if (confirm('Hapus senjatamu dari karakter ini?')) { M.d.weapon.own = null; remake(true); return; } } showArms(); }; });
  document.querySelectorAll('input[name=mkMode]').forEach(r => { r.onchange = () => { M.d.model.mode = r.value; remake(true); }; });
  $('mkModelBright').onchange = () => { M.d.model.bright = $('mkModelBright').checked; remake(); };
  $('mkWeaponBright').onchange = () => { M.d.weapon.own.bright = $('mkWeaponBright').checked; changed(); showArms(); };
  $('mkSheath').onchange = () => { M.d.weapon.sheath = $('mkSheath').checked; changed(); showArms(); };
  /** the general's body or first weapon for Blender, from the player's own disc */
  async function forBlender(path, member, file) {
    const done = busy('Menyiapkan file…');
    try {
      const arc = Arc.parse(await S.game.read('nativeWii/' + path)), m = member ? arc.get(member, TYPES.RMD) : arc.members.find(x => x.type === TYPES.RMD);
      download(exportGlb(parseRmd(m.data), { name: short(m.name), textures: picturesOf(arc) }), file, 'model/gltf-binary');
    } catch (e) { toastErr(e); } finally { done(); }
  }
  const latin = d => BASES[d.base].name.toLowerCase().replace(/[^a-z]+/g, '-');
  $('mkModelGet').onclick = () => forBlender(modelPath(M.d), modelMember(M.d), `${latin(M.d)}.glb`);
  $('mkWeaponGet').onclick = () => forBlender(weaponPath(M.d, 0), null, `${latin(M.d)}-senjata.glb`);

  async function showPictures() {
    $('mkSourceBox').hidden = !RULES.askSource || !ownThings(M.d);
    const d = M.d, p = makePictures(d, drawText);
    put($('mkGrid'), gridPreview(p.face, await atlas()));
    put($('mkBig'), portraitPreview(p.cg, p.name));
    put($('mkBust'), p.cp_face || blank(128, 128));
    for (const id of ['mkFx', 'mkFy', 'mkFs']) $(id).disabled = !d.art.cg;
    $('mkCrestDel').hidden = !d.art.kamon;
  }
  const pictureDone = async () => { changed(); await showPictures(); };
  $('mkCg').onchange = async e => {
    const f = e.target.files[0]; e.target.value = '';
    if (!f) return;
    try { const b = await createImageBitmap(f); M.d.art.cg = await bigPicture(b, b.width, b.height); M.d.art.face = null; M.d.photo = false; await pictureDone(); } catch (err) { toastErr(err, 'Gambar tidak bisa dibuka'); }
  };
  $('mkCrest').onchange = async e => {
    const f = e.target.files[0]; e.target.value = '';
    if (!f) return;
    try { const i = await fileToRgba(f, 256, 256); M.d.art.kamon = { rgba: new Uint8Array(i.rgba), w: 256, h: 256 }; await pictureDone(); } catch (err) { toastErr(err, 'Gambar tidak bisa dibuka'); }
  };
  $('mkCrestDel').onclick = () => { M.d.art.kamon = null; pictureDone().catch(toastErr); };
  for (const [id, k] of [['mkFx', 'x'], ['mkFy', 'y'], ['mkFs', 's']]) $(id).oninput = () => { M.d.faceBox[k] = +$(id).value; pictureDone().catch(toastErr); };
  /** the model as it stands on the page, without the ground, cut to its edges */
  $('mkPhoto').onclick = async () => {
    const v = M.viewer, cv = $('mkCanvas'), floor = v.floor.visible;
    try {
      dry(); v.floor.visible = false; v.renderer.render(v.scene, v.camera);
      const c = document.createElement('canvas'); c.width = cv.width; c.height = cv.height;
      const g = c.getContext('2d', { willReadFrequently: true }); g.drawImage(cv, 0, 0);
      const px = g.getImageData(0, 0, c.width, c.height).data;
      let x0 = c.width, y0 = c.height, x1 = -1, y1 = -1;
      for (let y = 0; y < c.height; y++) for (let x = 0; x < c.width; x++) if (px[(y * c.width + x) * 4 + 3] > 24) { x0 = Math.min(x0, x); x1 = Math.max(x1, x); y0 = Math.min(y0, y); y1 = Math.max(y1, y); }
      if (x1 < 0) throw new Error('Model belum tampil.');
      const cut = document.createElement('canvas'); cut.width = x1 - x0 + 1; cut.height = y1 - y0 + 1;
      cut.getContext('2d').drawImage(c, -x0, -y0);
      M.d.art.cg = await bigPicture(cut, cut.width, cut.height); M.d.art.face = null; M.d.photo = true;
      // the head: the top part of the figure
      const k = Math.min(440 / cut.width, 390 / cut.height), s = Math.max(60, Math.round(cut.height * k * 0.24));
      M.d.faceBox = { x: Math.round(256 - s / 2), y: Math.round(426 - cut.height * k - s * 0.1), s };
      $('mkFx').value = M.d.faceBox.x; $('mkFy').value = M.d.faceBox.y; $('mkFs').value = s;
      await pictureDone();
    } catch (e) { toastErr(e); } finally { v.floor.visible = floor; }
  };

  function showStrength() {
    const d = M.d, s = strengthOf(M.info, { ...d, expert: null });
    const now = { health: s.stats ? s.stats.hp : M.info.hp, defense: s.stats ? s.stats.defense : M.info.defense, attack: null };
    $('mkStrength').innerHTML = STRENGTHS.map(([k, t]) => `<fieldset class="box"><legend>${t}</legend><div class="row" role="radiogroup" aria-label="${t}">${[['weak', 'Lemah'], ['normal', 'Biasa'], ['strong', 'Kuat']]
      .map(([v, l]) => `<label class="chk"><input type="radio" name="mkS_${k}" value="${v}"${d.strength[k] === v ? ' checked' : ''}> ${l}${d.strength[k] === v && now[k] !== null ? ` <span class="xs muted">${now[k].toLocaleString('id-ID')}</span>` : ''}</label>`).join('')}</div></fieldset>`).join('');
    $('mkStrength').querySelectorAll('input').forEach(r => { r.onchange = () => { d.strength[r.name.slice(4)] = r.value; d.expert = null; changed(); showStrength(); }; });
    for (const [, , k] of STRENGTHS) { $('mkX_' + k).value = d.expert && d.expert[k] ? d.expert[k] : ''; $('mkX_' + k).placeholder = String(M.info[k]); }
    if (d.expert) $('mkExpert').open = true;
    $('mkAlly').innerHTML = [[-1, 'Tidak ada'], ...ALLIES.filter(a => a !== d.base).map(a => [a, BASES[a].name])].map(([v, t]) => `<option value="${v}"${v === d.ally ? ' selected' : ''}>${esc(t)}</option>`).join('');
  }
  $('mkAlly').onchange = () => { M.d.ally = +$('mkAlly').value; changed(); };
  for (const [, , k] of STRENGTHS) $('mkX_' + k).oninput = () => {
    const e = {};
    for (const [, , q] of STRENGTHS) { const v = $('mkX_' + q).value.trim(); if (v !== '' && Number.isFinite(+v)) e[q] = Math.round(+v); }
    M.d.expert = Object.keys(e).length ? e : null; changed();
  };

  // ---------------------------------------------------------------------------------------------- skills and effects
  /** the character stands still again */
  function stand() { M.skill = null; if (M.viewer && M.viewer.playing) { M.viewer.playing = false; if (M.idle) M.viewer.setMotion(M.idle); } }
  /** one skill, again and again, on the stage: the first motion of its file that is more than a step into it */
  async function playSkill(k) {
    const d = M.d, pl = BASES[d.base].pl, turn = M.skill = {}, bytes = await S.game.read(`nativeWii/rom/player/${pl}/${pl}_${k}.arc`), lmt = bytes && Arc.parse(bytes).get(`motion\\${pl}\\${pl}_${k}`, TYPES.LMT);
    if (!lmt || turn !== M.skill || d !== M.d) return;
    const list = listMotions(lmt.data), m = list.find(x => x.frames >= 60) || list[0];
    if (!m) return;
    M.viewer.setMotion(readMotion(lmt.data, m)); M.viewer.playing = true;
  }
  const options = (list, now) => list.map(([v, t]) => `<option value="${v}"${v === now ? ' selected' : ''}>${esc(t)}</option>`).join('');
  function showMoves() {
    const d = M.d, mix = canMix(d.base), m = d.moves || plainMoves(d.base), none = ['', 'Tidak ada'], named = l => l.map(k => [k, skillName(k)]);
    $('mkMovesBox').hidden = !mix;
    if (mix) {
      $('mkMoves').innerHTML = SKILLS.map(k => { const l = m.skills[k]; return `<fieldset class="box"><legend>Tombol ${esc(BUTTONS[k].name)}</legend><div class="row">
        ${offers(d.base, k, l).map((can, i) => `<label class="field grow"><span class="lbl">${i ? 'Ditekan lagi' : 'Ditekan'}</span><select data-skill="${k}" data-at="${i}">${options(i ? [none, ...named(can)] : named(can), l[i] || '')}</select></label>`).join('')}</div></fieldset>`; }).join('') + (!canCombo(d.base) ? '' :
        `<fieldset class="box"><legend>Combo \u25A1</legend><div class="row"><label class="field grow"><span class="lbl">Jumlah pukulan</span><select id="mkChain">${options(Array.from({ length: MOVES[d.base].chain }, (_, i) => [i + 1, String(i + 1)]), m.chain)}</select></label>
        <label class="field grow"><span class="lbl">Setelah pukulan terakhir</span><select id="mkFinish">${options([none, ...named(offers(d.base, null)[0])], m.finish || '')}</select></label></div></fieldset>`);
      const put = (n, show) => { d.moves = samePlain(n, d.base) ? null : n; changed(); showMoves(); if (show) playSkill(show).catch(e => console.warn(e)); };
      $('mkMoves').querySelectorAll('[data-skill]').forEach(s => { s.onchange = () => {
        const n = structuredClone(m), l = n.skills[s.dataset.skill], i = +s.dataset.at;
        if (s.value) l[i] = s.value; else l.length = i;                // nothing here: nothing after it either
        l.splice(0, l.length, ...new Set(l));                          // each skill once on a button
        l.length = Math.min(l.length, offers(d.base, s.dataset.skill, l).length);   // a skill that lies alone
        put(n, s.value); document.querySelector(`#mkMoves [data-skill="${s.dataset.skill}"][data-at="${i}"]`).focus();
      }; });
      if (canCombo(d.base)) $('mkChain').onchange = () => { put({ ...m, chain: +$('mkChain').value }); $('mkChain').focus(); };
      if (canCombo(d.base)) $('mkFinish').onchange = () => { const v = $('mkFinish').value || null; put({ ...m, finish: v }, v); $('mkFinish').focus(); };
      $('mkMovesPlain').disabled = !d.moves;
    }
    showFx();
  }
  $('mkMovesPlain').onclick = () => { M.d.moves = null; stand(); changed(); showMoves(); };

  const FX_LIGHT = [0.2, 2];
  function showFx() {
    const d = M.d, f = readFx(d.fx);
    const put = () => { d.fx = anyFx(f) || FX_GROUPS.some(g => f[g]) || f.all ? f : null; changed(); clearTimeout(M.fxTimer); M.fxTimer = setTimeout(() => drawFx().catch(e => console.warn(e)), 120); };
    $('mkFxAll').innerHTML = colourBox('all', 'Warna semua efek', f.all || { ...COLOUR, hue: 0, sat: 1.4, val: 1 }, FX_LIGHT);
    onColour($('mkFxAll').querySelector('fieldset'), c => { f.all = { ...c, white: true }; put(); });
    const others = BASES.map((b, i) => [i, b.name]).filter(([i]) => i !== d.base && S.game.has('nativeWii/' + effectFile(i)));
    const is = g => (f.from[g] !== undefined ? 'g' + f.from[g] : !f[g] ? 'all' : f[g].on ? 'own' : 'game');
    $('mkFxParts').innerHTML = FX_GROUPS.map(g => `<fieldset class="box" data-part="${g}"><legend>${FX_NAMES[g]}</legend><label class="field"><span class="lbl">Efek</span><select data-fx="${g}">
      ${options([['all', 'Sama dengan warna semua efek'], ['game', 'Warna asli'], ['own', 'Warna sendiri']], is(g))}<optgroup label="Efek dari karakter lain">${options(others.map(([i, t]) => ['g' + i, t]), is(g))}</optgroup></select></label>
      ${is(g) === 'own' ? `<div class="row"><input type="color" class="mk-col" value="${toHex(f[g])}" aria-label="Warna ${FX_NAMES[g]}"><label class="field grow"><span class="lbl">Gelap / terang</span><input type="range" class="mk-val" min="${FX_LIGHT[0]}" max="${FX_LIGHT[1]}" step="0.1" value="${f[g].val}"></label></div>` : ''}</fieldset>`).join('');
    $('mkFxParts').querySelectorAll('fieldset').forEach(b => {
      const g = b.dataset.part, s = b.querySelector('select'), col = b.querySelector('.mk-col'), val = b.querySelector('.mk-val');
      s.onchange = async () => {
        const v = s.value, was = { from: f.from[g], c: f[g] };
        delete f.from[g]; f[g] = v === 'all' ? null : { ...COLOUR, hue: 210, sat: 1.4, ...(f[g] || {}), white: true, on: v === 'own' };
        if (v[0] === 'g' && v !== 'game') { f[g] = null; f.from[g] = +v.slice(1); }
        if (f.from[g] !== undefined) {                                // does it fit into this character? Tried before it is taken
          const done = busy('Menyiapkan efek…');
          let bad = null;
          try {
            const arc = Arc.parse(await S.game.read('nativeWii/' + effectFile(d.base))), r = await dressEffects(S.game, d.base, arc, { from: f.from });
            if (!r.added) bad = `${BASES[f.from[g]].name} tidak punya efek untuk bagian ini.`;
          } catch (e) { bad = e.message; } finally { done(); }
          if (bad) { toast(bad); delete f.from[g]; f[g] = was.c; if (was.from !== undefined) f.from[g] = was.from; }
        }
        if (d !== M.d) return;
        put(); if (d.step === 'moves') { showFx(); document.querySelector(`#mkFxParts [data-fx="${g}"]`).focus(); }
      };
      if (col) col.oninput = val.oninput = () => { f[g] = { ...COLOUR, ...fromHex(col.value), val: +val.value, white: true, on: true }; put(); };
    });
    if (FX_GROUPS.some(g => is(g) !== 'all')) $('mkFxMore').open = true;
    $('mkFxShow').innerHTML = FX_GROUPS.map(g => `<figure class="mk-fx"><canvas width="200" height="150" data-fx="${g}" role="img" aria-label="${FX_NAMES[g]}"></canvas><figcaption class="xs muted">${FX_NAMES[g]}</figcaption></figure>`).join('');
    drawFx().catch(e => console.warn(e));
  }
  /** what stands for a kind of attack: of its most used effects the one with the most to see */
  async function lookOf(base, g) {
    const k = `${base}.${g}`, m = M.fxLooks || (M.fxLooks = new Map());
    if (!m.has(k)) m.set(k, (async () => {
      const at = b => S.game.read('nativeWii/' + b), def = Arc.parse(await at(effectFile(base))), shared = await at('rom/battle.arc'), arcs = [def, ...(shared ? [Arc.parse(shared)] : [])];
      const l = (await effectsOf(S.game, base)).list.filter(e => e.group === g).sort((a, b) => b.uses[g] - a.uses[g]).slice(0, 6), P = createPainter(() => arcs), c = document.createElement('canvas');
      c.width = 40; c.height = 30;
      let best = null, most = 0;
      for (const e of l) { const data = def.get(e.path, TYPES.EFL).data, n = P.paint(c, data); if (n > most) { most = n; best = data; } }
      return best && { data: best, P };
    })());
    return m.get(k);
  }
  /** the four small pictures: each kind of attack as it is chosen */
  async function drawFx() {
    const d = M.d, f = readFx(d.fx);
    for (const g of FX_GROUPS) {
      const from = f.from[g], look = await lookOf(from === undefined ? d.base : from, g), cv = document.querySelector(`#mkFxShow [data-fx="${g}"]`);
      if (d !== M.d || !cv) return;
      if (look) look.P.paint(cv, paintEffect(look.data, fxColour(f, g)), { bright: true });
    }
  }

  // ---------------------------------------------------------------------------------------------- check and save
  function showCheck() {
    const notes = checkDraft(M.d, M.info, M.own.notes), stop = notes.some(n => n.level === 'stop');
    $('mkNotes').innerHTML = (stop ? '' : `<div class="k">${icon('circle-check')} Karakter siap disimpan.</div>`) + notes.map(n => noteList([n]) + (n.code === 'ID_LONG' ? '<div><button class="btn sm" type="button" data-short>Pendekkan kode</button></div>' : '')).join('');
    $('mkSave').disabled = stop;
  }
  $('mkNotes').onclick = e => {
    if (!e.target.closest('[data-short]')) return;
    shortIds(M.d); changed(); showCheck(); $('mkSave').focus();
    toast(`Kode baru: ${M.d.modId}`);
  };
  $('mkSave').onclick = async () => {
    const d = M.d, done = busy('Membuat karakter…');
    try {
      giveIds(d);
      const r = await buildCharacter(S.game, d, { text: drawText, decode, log: n => busyText('Menyiapkan ' + n + '…') });
      busyText('Memeriksa karakter…');
      // the verdict, not answerOf's level: a file that can't be installed is only 'risk' there
      const v = await runVerify(r.bytes, S.game);
      if (v.verdict === 'crash') { const a = answerOf(v); throw new Error(`${a.title}. ${a.text}`); }
      const name = `${d.modId}-${d.version}.sb3umod`;
      M.built = { ...r, name, verify: v };
      download(r.bytes, name);
      await keep();
      $('mkDone').innerHTML = `<div class="k">${icon('circle-check')} Tersimpan: <b>${esc(name)}</b> (${Math.max(1, Math.round(r.bytes.length / 1024)).toLocaleString('id-ID')} KB)</div><div class="w">Karakter ini belum dicoba di dalam game.${RULES.tellUnchecked ? ' Karakter ini buatan pemain dan belum diperiksa oleh SB3Utage.' : ''}</div>
        <p class="small">Mau membagikannya? Kirim ke Mod Library. Di sana karaktermu diperiksa dulu sebelum bisa dipakai orang lain.</p>
        <p class="small">Untuk sekarang jangan dipakai saat bermain berdua lewat internet.</p>`;
    } catch (e) { toastErr(e); } finally { done(); }
  };

  registerView('maker', {
    enter: async () => {
      if (!on()) { await go('chars'); return; }
      await load();
      if (M.d) { if (M.viewer) M.viewer.setActive(true); show(M.d.step); } else home();
    },
    leave: () => { if (M.viewer) M.viewer.setActive(false); if (M.timer) keep().catch(toastErr); },
  });
  return { state: M };
}
