// The "Karakter Baru" view: extra playable characters (sb3umod spec draft 3) in five steps.
//  1 Dasar: the base character (whose moveset, voice and effects it plays with), the costume slot its model rides,
//    its id, names (EN/ID/JA), unlock rule and select page group (the game it comes from).
//  2 Model: its copies of the base's model, weapon and close-up files, opened in the Karakter view's Model 3D panel
//    (glTF export / import, hide parts) and Tekstur tab like any model; a check that the skeleton kept its joints.
//  3 Gambar pilih: the select-grid face (72x72 diamond), the portrait (512x512, nine pieces) and the name card
//    (512x64), imported from PNGs or the card made from text, with templates drawn from the player's own disc and a
//    preview as the select screen shows them.
//  4 Menu (optional): the base's per-id menu textures (HUD name, message face, result screen) replaced in copies.
//  5 Ekspor: what is missing, then the Mod view packs the mod (its id names the character's folder and ui tag).
// The character's files live at working paths (roster.js) until the Mod view exports them.
import { Arc, TYPES } from './arc.js';
import { parseTex, texRGBA, retexture, retexturePalette } from './tex.js';
import { parseRmd } from './rmd.js';
import { fileToRgba, rgbaToPngBlob } from './paint.js';
import { esc, icon, store, toast, toastErr } from './shell.js';
import { BASES, SIZES, ATLAS, plFacePath, cgMember, nameMember, faceUV, workDir, workKey, isWorkPath, newCharacter, aliasCharacter,
  characterSources, characterProblems, diamondMask, portraitTemplate, nameTemplate, faceTemplate, gridPreview, portraitPreview,
  arcPicture, blit, blank } from './roster.js';
import { CHAR_ID_RE } from './sb3umod.js';

const $ = id => document.getElementById(id);
const short = n => n.split('\\').pop();
const STEPS = ['base', 'model', 'art', 'menu', 'export'];
const GROUPS = { model: 'Model', weapons: 'Senjata', closeup: 'Close-up cutscene', player: 'File kostum lain', menu: 'File menu' };
const PROBLEM = {
  id: 'ID karakter: huruf kecil, angka dan _ (maks. 24), misal "azai".',
  'id-dup': 'ID karakter sudah dipakai karakter lain di mod ini.',
  base: 'Pilih karakter dasar.',
  'name-en': 'Isi nama Inggris (wajib).',
  'name-long': 'Nama maks. 40 karakter.',
  face: 'Wajah grid (72×72) belum ada.',
  'portrait-half': 'Potret dan kartu nama harus ada keduanya (atau tidak keduanya).',
};
// the per-id menu textures by member folder: what they are in the game
const MENU_KIND = [
  [/\\cp_name_pl\\/, 'Nama di HUD pertempuran'], [/\\cp_face_msg\\/, 'Wajah di kotak pesan'], [/\\name\\name_/, 'Nama di layar hasil'],
  [/\\charasele_01\\/, 'Potret (layar hasil)'], [/\\charasele_02\\/, 'Kartu nama (layar hasil)'], [/\\wep\\wep_/, 'Gambar senjata (layar hasil)'],
  [/\\kamon\\/, 'Lambang (kamon)'], [/\\army\\/, 'Lambang pasukan'], [/\\cp_nakama\\/, 'Ikon teman'],
];

export function initRosterView(ctx) {
  const { S, busy, busyText, getArc, heads, record, renderEdits, markEdited, pruneEdits, download, registerView, go, openCharacterFile, refreshChars } = ctx;
  const R = { chars: [], cur: null, step: 'base', next: 1, version: 0, atlas: undefined, baseArt: new Map() };
  S.roster = R;
  const cur = () => R.chars.find(c => c.key === R.cur) || null;
  // not released yet: in the menu only when an opened package has a character, or with localStorage sb3ums.beta.roster = true
  const showNav = () => { for (const id of ['navRoster', 'navRoster2']) $(id).hidden = !(R.chars.length || store.get('beta.roster', false) === true); };
  showNav();
  const changed = () => { R.version++; showNav(); if (S.wizard) S.wizard.summaries(); };
  const baseName = b => (BASES[b] ? BASES[b].name : '?');
  const label = ch => (ch.names.en || ch.names.id || ch.id || 'Karakter baru');

  $('rosterView').innerHTML = `
  <div class="wiz rs">
    <div class="row"><h1 id="rosterTitle" class="grow" style="font-size: var(--fs-xl)">Karakter Baru</h1>
      <select id="rsPick" aria-label="Karakter baru di mod ini"></select>
      <button id="rsAdd" class="btn quiet sm" type="button">${icon('user-plus')}Tambah</button>
      <button id="rsDel" class="btn ghost sm" type="button">${icon('trash-2')}Hapus</button></div>
    <p class="muted small">Karakter tambahan bermain dengan gerakan, suara dan efek <b>karakter dasarnya</b>, tapi punya model, senjata, wajah, potret, nama dan progres sendiri. Hanya untuk <b>SB3Utage (Android/PC)</b>: Wii dan Dolphin tidak bisa menampilkannya. <a href="panduan.html">Panduan</a></p>
    <div id="rsEmpty" class="empty" hidden>${icon('user-plus', 'i xl')}<h2>Belum ada karakter baru</h2>
      <p class="small">Mulai dari karakter dasar yang gerakannya paling cocok.</p>
      <button id="rsFirst" class="btn primary" type="button">${icon('user-plus')}Buat karakter baru</button></div>
    <div id="rsBody">
      <ol class="wsteps five" aria-label="Langkah">
        <li><button class="step" type="button" data-rstep="base"><b>Dasar</b><span id="rsSumBase">-</span></button></li>
        <li><button class="step" type="button" data-rstep="model"><b>Model</b><span id="rsSumModel">-</span></button></li>
        <li><button class="step" type="button" data-rstep="art"><b>Gambar pilih</b><span id="rsSumArt">-</span></button></li>
        <li><button class="step" type="button" data-rstep="menu"><b>Menu</b><span id="rsSumMenu">opsional</span></button></li>
        <li><button class="step" type="button" data-rstep="export"><b>Ekspor</b><span id="rsSumExport">-</span></button></li>
      </ol>

      <section class="wstep" data-rstep="base">
        <div class="row2">
          <label class="field"><span class="lbl">ID karakter <button class="tip" type="button" data-tip="Nama unik di mod ini untuk mesin: huruf kecil, angka dan _. Contoh: azai. Jangan diganti setelah dirilis (progres pemain tersimpan dengan nama ini)."></button></span><input id="rsId" pattern="[a-z0-9_]{1,24}" placeholder="azai" autocomplete="off"></label>
          <label class="field"><span class="lbl">Kostum yang dipakai <button class="tip" type="button" data-tip="Model karakter baru menumpang di slot kostum karakter dasar. Kostum 2 disarankan: namanya tidak dipakai musuh di mode cerita."></button></span>
            <select id="rsCostume"><option value="1">Kostum 2 (disarankan)</option><option value="0">Kostum 1</option></select></label>
        </div>
        <div class="row2">
          <label class="field"><span class="lbl">Nama (Inggris, wajib)</span><input id="rsNameEn" maxlength="40" placeholder="Azai Nagamasa" autocomplete="off"></label>
          <label class="field"><span class="lbl">Nama (Indonesia)</span><input id="rsNameId" maxlength="40" placeholder="sama dengan Inggris bila kosong" autocomplete="off"></label>
        </div>
        <div class="row2">
          <label class="field"><span class="lbl">Nama (Jepang)</span><input id="rsNameJa" maxlength="40" placeholder="浅井長政" autocomplete="off"></label>
          <label class="field"><span class="lbl">Bisa dipilih <button class="tip" type="button" data-tip="Selalu: langsung ada di halaman karakter baru. Bersama karakter dasar: baru bisa dipilih setelah karakter dasarnya terbuka di save pemain."></button></span>
            <select id="rsUnlock"><option value="always">Selalu</option><option value="with_base">Bila karakter dasarnya sudah terbuka</option></select></label>
        </div>
        <div class="row2">
          <label class="field"><span class="lbl">Halaman di layar pilih karakter <button class="tip" type="button" data-tip="Halaman 1 = karakter asli Utage. Karakter baru dikelompokkan per game asalnya, tiap grup mulai di halaman baru (R1/L1 untuk ganti halaman)."></button></span>
            <select id="rsGroup"><option value="b4s">Basara 4 Sumeragi</option><option value="b2h">Basara 2 Heroes</option><option value="yd">Sanada Yukimura-den</option><option value="npc">NPC Utage</option><option value="mod">Mod lainnya</option></select></label>
          <label class="field"><span class="lbl">Elemen <button class="tip" type="button" data-tip="Ikon elemen di panel status layar pilih karakter dan header daftar medan perang. Kosong = elemen karakter dasar."></button></span>
            <select id="rsElement"><option value="">Sama dengan karakter dasar</option><option value="fire">炎 Api</option><option value="lightning">雷 Petir</option><option value="dark">闇 Gelap</option><option value="light">光 Cahaya</option><option value="ice">氷 Es</option><option value="wind">風 Angin</option><option value="quake">揺 Gempa</option></select></label>
        </div>
        <div class="row2">
          <label class="field"><span class="lbl">Status Lv 1 (体力 / 攻撃力 / 防御力) <button class="tip" type="button" data-tip="Nilai level 1 skala Utage (contoh Tachibana Muneshige 32000 / 350 / 220). Kosong semua = status karakter dasar. Level lebih tinggi dan perlengkapan dihitung seperti biasa."></button></span>
            <span class="rs-stats"><input id="rsHp" type="number" min="1000" max="99999" step="1" placeholder="体力" aria-label="体力 (HP) level 1">
            <input id="rsAtk" type="number" min="0" max="2000" step="1" placeholder="攻撃力" aria-label="攻撃力 (serangan)">
            <input id="rsDef" type="number" min="0" max="2000" step="1" placeholder="防御力" aria-label="防御力 (pertahanan)"></span></label>
        </div>
        <p id="rsBaseMsg" class="msg small" role="status"></p>
        <fieldset class="box"><legend>Karakter dasar <button class="tip" type="button" data-tip="Gerakan, serangan, suara, efek dan AI karakter baru adalah milik karakter dasar. Karakter baru dan karakter dasarnya tidak bisa dipakai bersamaan dalam satu pertempuran."></button></legend>
          <input id="rsBaseFilter" type="search" placeholder="Cari karakter dasar…" aria-label="Cari karakter dasar">
          <div id="rsBases" class="rs-bases" role="radiogroup" aria-label="Karakter dasar"></div>
        </fieldset>
      </section>

      <section class="wstep" data-rstep="model" hidden>
        <p class="small">Model karakter baru adalah salinan model <b id="rsModelBase"></b> (kostum <span id="rsModelSlot"></span>). Buka di bagian Karakter, lalu di panel <b>Model 3D</b>:</p>
        <ol class="small rs-howto">
          <li><b>Ekspor .glb</b> model ini, buka di Blender. Tulangnya memakai nama asli game.</li>
          <li>Pasangkan mesh barumu ke kerangka itu (Armature, weight paint). Jangan menambah tulang: tulang baru tidak ikut gerakan.</li>
          <li><b>Impor .glb</b>: "Ganti bagian" untuk badan, atau "Aksesori baru" dengan Skinning. Sembunyikan bagian model dasar yang tidak dipakai.</li>
          <li>Warna dan gambar di tab <b>Tekstur</b>. Senjata: buka model senjata di bawah dengan cara yang sama.</li>
        </ol>
        <div id="rsFiles" class="rs-files"></div>
        <div id="rsJoints" class="report" aria-live="polite"></div>
      </section>

      <section class="wstep" data-rstep="art" hidden>
        <div class="cards rs-art">
          <section class="card"><h3>${icon('diamond')}Wajah grid <span class="xs muted">72×72</span></h3>
            <canvas id="rsFace" class="rs-pic px" width="72" height="72" aria-label="Wajah grid"></canvas>
            <label class="chk small"><input id="rsDiamond" type="checkbox" checked> Potong jadi belah ketupat <button class="tip" type="button" data-tip="Sel grid berbentuk belah ketupat dan saling menumpuk: sudut gambar harus transparan."></button></label>
            <div class="row"><label class="btn quiet sm file">${icon('image-up')}Impor PNG<input id="rsFaceFile" type="file" accept="image/png,image/*"></label>
              <button id="rsFaceTpl" class="btn ghost sm" type="button">${icon('download')}Template</button>
              <button id="rsFaceDel" class="btn ghost sm" type="button" aria-label="Hapus wajah">${icon('trash-2')}</button></div></section>
          <section class="card"><h3>${icon('image')}Potret <span class="xs muted">512×512</span></h3>
            <canvas id="rsCg" class="rs-pic" width="512" height="512" aria-label="Potret"></canvas>
            <p class="xs muted">Game memotongnya jadi sembilan bagian: yang tampil hanya kotak 440×390 di tengah. Lihat template.</p>
            <div class="row"><label class="btn quiet sm file">${icon('image-up')}Impor PNG<input id="rsCgFile" type="file" accept="image/png,image/*"></label>
              <button id="rsCgTpl" class="btn ghost sm" type="button">${icon('download')}Template</button>
              <button id="rsCgDel" class="btn ghost sm" type="button" aria-label="Hapus potret">${icon('trash-2')}</button></div></section>
          <section class="card"><h3>${icon('type')}Kartu nama <span class="xs muted">512×64</span></h3>
            <canvas id="rsName" class="rs-pic" width="512" height="64" aria-label="Kartu nama"></canvas>
            <p class="xs muted">Yang tampil hanya bagian tengah 320 px (x 96 sampai 416).</p>
            <div class="row"><label class="btn quiet sm file">${icon('image-up')}Impor PNG<input id="rsNameFile" type="file" accept="image/png,image/*"></label>
              <button id="rsNameTpl" class="btn ghost sm" type="button">${icon('download')}Template</button>
              <button id="rsNameDel" class="btn ghost sm" type="button" aria-label="Hapus kartu nama">${icon('trash-2')}</button></div>
            <div class="row"><input id="rsNameText" placeholder="Teks kartu nama" aria-label="Teks kartu nama" maxlength="40">
              <input id="rsNameColor" type="color" value="#ffffff" aria-label="Warna teks"><button id="rsNameMake" class="btn quiet sm" type="button">Buat dari teks</button></div></section>
          <section class="card"><h3>${icon('type')}Label pasukan <span class="xs muted">128×32</span></h3>
            <canvas id="rsArmy" class="rs-pic" width="128" height="32" aria-label="Label pasukan"></canvas>
            <p class="xs muted">Di atas nama (mis. 浅井軍). Kosong: label karakter dasar.</p>
            <div class="row"><label class="btn quiet sm file">${icon('image-up')}Impor PNG<input id="rsArmyFile" type="file" accept="image/png,image/*"></label>
              <button id="rsArmyDel" class="btn ghost sm" type="button" aria-label="Hapus label pasukan">${icon('trash-2')}</button></div>
            <div class="row"><input id="rsArmyText" placeholder="浅井軍" aria-label="Teks label pasukan" maxlength="8"><button id="rsArmyMake" class="btn quiet sm" type="button">Buat dari teks</button></div></section>
          <section class="card"><h3>${icon('image')}Lambang (kamon) <span class="xs muted">256×256</span></h3>
            <canvas id="rsKamon" class="rs-pic" width="256" height="256" aria-label="Lambang"></canvas>
            <p class="xs muted">Putih di atas latar transparan, tampil di belakang nama. Kosong: lambang karakter dasar.</p>
            <div class="row"><label class="btn quiet sm file">${icon('image-up')}Impor PNG<input id="rsKamonFile" type="file" accept="image/png,image/*"></label>
              <button id="rsKamonDel" class="btn ghost sm" type="button" aria-label="Hapus lambang">${icon('trash-2')}</button></div></section>
        </div>
        <fieldset class="box"><legend>Seperti di game <button class="tip" type="button" data-tip="Halaman karakter baru di layar pilih karakter (R/L membalik halaman): wajah di sel pertama dengan kursor, lalu potret dan kartu nama saat kursor di atasnya."></button></legend>
          <div class="rs-preview"><canvas id="rsGridPrev" class="px" aria-label="Pratinjau grid"></canvas><canvas id="rsCgPrev" aria-label="Pratinjau potret"></canvas></div>
        </fieldset>
      </section>

      <section class="wstep" data-rstep="menu" hidden>
        <p class="small">Opsional: tekstur menu milik karakter dasar (nama di HUD, wajah di kotak pesan, layar hasil) diganti di salinan milik karakter baru. Yang tidak diganti tetap milik karakter dasar.</p>
        <p class="xs muted">Belum diuji di game: tekstur yang sudah dimuat lebih dulu (mis. potret yang dimuat di layar judul) bisa tetap tampil milik karakter dasar.</p>
        <div id="rsMenu" class="rs-menu"></div>
      </section>

      <section class="wstep" data-rstep="export" hidden>
        <div id="rsCheck" class="report"></div>
        <p class="small">Paket dibuat di bagian <b>Mod</b> bersama perubahan lain: ID mod menjadi nama folder karakter (<span class="mono" id="rsDirNote"></span>).</p>
        <div class="row"><button id="rsToMod" class="btn primary" type="button">${icon('package')}Periksa &amp; ekspor di Mod</button></div>
        <ul class="small muted rs-notes">
          <li>Zip Riivolution (Dolphin/Wii) tidak membawa karakter baru; paket .sb3umod membawanya untuk SB3Utage.</li>
          <li>Tes di game (Windows): model karakter ini dikirim sebagai kostum karakter dasarnya. Pilih karakter dasar dengan kostum itu. Layar pilih karakter baru belum bisa dites langsung: ekspor paketnya dan pasang di SB3Utage PC.</li>
        </ul>
      </section>

      <div class="wiz-nav"><button id="rsBack" class="btn ghost" type="button">${icon('arrow-left')}Kembali</button>
        <button id="rsNext" class="btn primary" type="button">Lanjut${icon('arrow-right')}</button></div>
    </div>
  </div>`;

  // ---------------------------------------------------------------------------------------------- characters
  function renderPick() {
    $('rsPick').innerHTML = R.chars.map(c => `<option value="${esc(c.key)}">${esc(label(c))} · ${esc(baseName(c.base))}</option>`).join('');
    $('rsPick').value = R.cur || '';
    $('rsPick').hidden = $('rsDel').hidden = $('rsAdd').hidden = !R.chars.length;
    $('rsEmpty').hidden = !!R.chars.length;
    $('rsBody').hidden = !R.chars.length;
  }
  function add() {
    const ch = newCharacter('k' + R.next++, 16);
    R.chars.push(ch); R.cur = ch.key;
    aliasCharacter(S.game, ch);
    renderPick(); changed(); refreshChars(); show('base'); fillBase();
    $('rsId').focus();
  }
  $('rsAdd').onclick = add;
  $('rsFirst').onclick = add;
  $('rsPick').onchange = () => { R.cur = $('rsPick').value; fillBase(); show(R.step); };
  /** the edits at a character's working paths */
  const ownEdits = ch => [...S.edits.keys()].filter(p => workKey(p) === ch.key);
  async function dropEdits(ch, label) {
    const paths = ownEdits(ch);
    if (!paths.length) return;
    await record(label, async () => { for (const p of paths) { S.edits.delete(p); S.notes.delete(p); } });
    renderEdits(); markEdited();
  }
  $('rsDel').onclick = async () => {
    const ch = cur();
    if (!ch) return;
    const n = ownEdits(ch).length;
    if (!confirm(`Hapus karakter baru "${label(ch)}"?` + (n ? `\n${n} file yang sudah diubah ikut dibuang.` : ''))) return;
    await dropEdits(ch, `Hapus karakter baru ${label(ch)}`);
    S.game.dropAliases(workDir(ch.key));
    R.chars = R.chars.filter(c => c !== ch);
    R.cur = R.chars.length ? R.chars[R.chars.length - 1].key : null;
    renderPick(); changed(); refreshChars();
    if (R.cur) { fillBase(); show(R.step); }
  };

  // ---------------------------------------------------------------------------------------------- steps
  function show(step) {
    R.step = step;
    document.querySelectorAll('#rosterView .wstep').forEach(s => { s.hidden = s.dataset.rstep !== step; });
    document.querySelectorAll('#rosterView .step').forEach(b => {
      if (b.dataset.rstep === step) b.setAttribute('aria-current', 'step'); else b.removeAttribute('aria-current');
      b.classList.toggle('done', STEPS.indexOf(b.dataset.rstep) < STEPS.indexOf(step));
    });
    $('rsBack').disabled = step === STEPS[0];
    $('rsNext').hidden = step === STEPS[STEPS.length - 1];
    summaries();
    if (!cur()) return;
    if (step === 'model') renderModel().catch(toastErr);
    if (step === 'art') renderArt().catch(toastErr);
    if (step === 'menu') renderMenu().catch(toastErr);
    if (step === 'export') renderExport();
  }
  document.querySelectorAll('#rosterView .step').forEach(b => { b.onclick = () => show(b.dataset.rstep); });
  $('rsBack').onclick = () => show(STEPS[Math.max(0, STEPS.indexOf(R.step) - 1)]);
  $('rsNext').onclick = () => show(STEPS[Math.min(STEPS.length - 1, STEPS.indexOf(R.step) + 1)]);
  function summaries() {
    const ch = cur();
    if (!ch) return;
    $('rsSumBase').textContent = `${ch.id || '?'} · ${baseName(ch.base)}`;
    const n = ownEdits(ch).length;
    $('rsSumModel').textContent = n ? `${n} file diubah` : 'belum diubah';
    $('rsSumArt').textContent = [ch.art.face && 'wajah', ch.art.cg && 'potret', ch.art.name && 'nama', ch.art.army && 'label pasukan', ch.art.kamon && 'lambang'].filter(Boolean).join(', ') || 'belum ada';
    const p = characterProblems(ch, R.chars);
    $('rsSumExport').textContent = p.length ? `${p.length} belum lengkap` : 'siap';
  }

  // ---------------------------------------------------------------------------------------------- 1 base
  async function atlas() {
    if (R.atlas === undefined) {
      try { R.atlas = S.game.has(ATLAS.path) ? arcPicture(await S.game.read(ATLAS.path), ATLAS.member) : null; } catch (e) { console.warn(e); R.atlas = null; }
    }
    return R.atlas;
  }
  const toCanvas = (cv, img, w = img.w, h = img.h) => {
    cv.width = w; cv.height = h;
    const g = cv.getContext('2d');
    g.clearRect(0, 0, w, h);
    if (img) g.putImageData(new ImageData(new Uint8ClampedArray(img.rgba), img.w, img.h), 0, 0);
  };
  async function renderBases() {
    const box = $('rsBases'), a = await atlas();
    box.innerHTML = BASES.map(b => `<label class="rs-base" data-q="${esc((b.name + ' ' + b.pl + ' ' + b.note).toLowerCase())}"><input type="radio" name="rsBase" value="${b.id}">` +
      `<canvas width="72" height="72" aria-hidden="true"></canvas><span><b>${String(b.id).padStart(2, '0')} ${esc(b.name)}</b><br><span class="xs muted">${esc(b.note)}</span></span></label>`).join('');
    if (a) box.querySelectorAll('canvas').forEach((cv, i) => { const t = blank(72, 72); const [u, v] = faceUV(i); blit(t, a, u, v, 72, 72, 0, 0); toCanvas(cv, t); });
    box.querySelectorAll('input').forEach(r => { r.onchange = () => setBase(+r.value); });
    fillBase();
  }
  function fillBase() {
    const ch = cur();
    if (!ch) return;
    $('rsId').value = ch.id; $('rsNameEn').value = ch.names.en; $('rsNameId').value = ch.names.id; $('rsNameJa').value = ch.names.ja;
    $('rsCostume').value = String(ch.costume); $('rsUnlock').value = ch.unlock; $('rsGroup').value = ch.group || 'mod';
    $('rsElement').value = ch.element || '';
    $('rsHp').value = ch.stats ? String(ch.stats.hp) : ''; $('rsAtk').value = ch.stats ? String(ch.stats.attack) : ''; $('rsDef').value = ch.stats ? String(ch.stats.defense) : '';
    const r = document.querySelector(`input[name=rsBase][value="${ch.base}"]`);
    if (r) r.checked = true;
    baseMsg();
  }
  function baseMsg() {
    const ch = cur(), p = characterProblems(ch, R.chars).filter(k => ['id', 'id-dup', 'name-en', 'name-long'].includes(k));
    $('rsBaseMsg').textContent = p.map(k => PROBLEM[k]).join(' ');
    $('rsBaseMsg').className = 'msg small' + (p.length ? ' err' : '');
    summaries();
  }
  for (const [id, set] of [['rsId', (c, v) => { c.id = v.trim(); }], ['rsNameEn', (c, v) => { c.names.en = v; }], ['rsNameId', (c, v) => { c.names.id = v; }],
    ['rsNameJa', (c, v) => { c.names.ja = v; }]]) {
    $(id).addEventListener('input', () => { const ch = cur(); if (!ch) return; set(ch, $(id).value); baseMsg(); renderPick(); changed(); refreshChars(); });
  }
  $('rsUnlock').onchange = () => { const ch = cur(); if (ch) { ch.unlock = $('rsUnlock').value; changed(); } };
  $('rsGroup').onchange = () => { const ch = cur(); if (ch) { ch.group = $('rsGroup').value; changed(); } };
  $('rsElement').onchange = () => { const ch = cur(); if (ch) { ch.element = $('rsElement').value; changed(); } };
  // the three stats go together: all three filled and in range, or none (the base's)
  const statsInput = () => {
    const ch = cur(); if (!ch) return;
    const v = ['rsHp', 'rsAtk', 'rsDef'].map(id => $(id).value.trim());
    const n = v.map(Number), all = v.every(x => x !== ''), ok = all && n[0] >= 1000 && n[0] <= 99999 && n[1] >= 0 && n[1] <= 2000 && n[2] >= 0 && n[2] <= 2000;
    ch.stats = ok ? { hp: Math.trunc(n[0]), attack: n[1], defense: n[2] } : null;
    changed();
  };
  for (const id of ['rsHp', 'rsAtk', 'rsDef']) $(id).oninput = statsInput;
  /** a new base or costume: other files, so the character's edits go */
  async function rebase(ch, base, costume) {
    const n = ownEdits(ch).length;
    if (n && !confirm(`Ganti ${base !== ch.base ? 'karakter dasar' : 'kostum'}? ${n} file karakter ini yang sudah diubah (model, senjata, menu) dibuang.`)) { fillBase(); return; }
    await dropEdits(ch, `Karakter baru ${label(ch)}: ${base !== ch.base ? 'dasar ' + baseName(base) : 'kostum ' + (costume ? 2 : 1)}`);
    ch.base = base; ch.costume = costume;
    aliasCharacter(S.game, ch);
    R.baseArt.clear();
    renderPick(); changed(); refreshChars(); fillBase();
  }
  const setBase = b => { const ch = cur(); if (ch && b !== ch.base) rebase(ch, b, ch.costume).catch(toastErr); };
  $('rsCostume').onchange = () => { const ch = cur(); if (ch && +$('rsCostume').value !== ch.costume) rebase(ch, ch.base, +$('rsCostume').value).catch(toastErr); };
  $('rsBaseFilter').addEventListener('input', () => {
    const q = $('rsBaseFilter').value.trim().toLowerCase();
    document.querySelectorAll('#rsBases .rs-base').forEach(l => { l.hidden = !!q && !l.dataset.q.includes(q); });
  });

  // ---------------------------------------------------------------------------------------------- 2 model
  async function renderModel() {
    const ch = cur(), box = $('rsFiles');
    $('rsModelBase').textContent = baseName(ch.base);
    $('rsModelSlot').textContent = ch.costume ? '2' : '1';
    const list = characterSources(S.game, ch.base, ch.costume).filter(s => s.group !== 'menu');
    const paths = list.map(s => workDir(ch.key) + s.rel);
    await heads(paths);
    box.innerHTML = '';
    for (const g of ['model', 'weapons', 'closeup', 'player']) {
      const items = list.filter(s => s.group === g);
      if (!items.length) continue;
      const sec = document.createElement('section');
      sec.className = 'rs-group';
      sec.innerHTML = `<h3 class="small">${esc(GROUPS[g])}</h3>`;
      for (const s of items) {
        const p = workDir(ch.key) + s.rel, rmds = (S.heads.get(p) || []).filter(([, t]) => t === TYPES.RMD).map(([n]) => n);
        const row = document.createElement('div');
        row.className = 'edit-row';
        row.innerHTML = `<span class="grow"><b>${esc(s.rel.split('/').pop())}</b>${S.edits.has(p) ? ' <span class="e" title="diubah">●</span>' : ''}<br><span class="xs muted">${rmds.length ? rmds.map(short).map(esc).join(', ') : 'tanpa model'}</span></span>`;
        for (const r of rmds.slice(0, 4)) {
          const b = document.createElement('button');
          b.type = 'button'; b.className = 'btn quiet sm'; b.innerHTML = `${icon('box')}${esc(short(r))}`;
          b.title = 'Buka di Karakter › Model 3D';
          b.onclick = () => openCharacterFile(ch, p, r);
          row.appendChild(b);
        }
        sec.appendChild(row);
      }
      box.appendChild(sec);
    }
    await jointCheck(ch);
  }
  /** spec rule 6: a model keeps its base's joint names and count (the base's motions drive them) */
  async function jointCheck(ch) {
    const out = [];
    for (const p of ownEdits(ch)) {
      if (workKey(p) !== ch.key || !/\/rom\/player\//.test(p)) continue;
      const orig = Arc.parse(await S.game.read(p)), now = S.edits.get(p);
      for (const m of now.members.filter(x => x.type === TYPES.RMD)) {
        const o = orig.get(m.name, m.type);
        if (!o || o.data === m.data) continue;
        try {
          const a = parseRmd(o.data).bones.map(b => b.name), b = parseRmd(m.data).bones.map(x => x.name);
          const added = b.filter(n => !a.includes(n)), gone = a.filter(n => !b.includes(n));
          if (added.length) out.push(['w', `${short(m.name)}: ${added.length} tulang baru (${added.slice(0, 4).join(', ')}): tulang baru tidak ikut gerakan karakter dasar.`]);
          if (gone.length) out.push(['w', `${short(m.name)}: ${gone.length} tulang hilang (${gone.slice(0, 4).join(', ')}).`]);
          if (!added.length && !gone.length) out.push(['k', `${short(m.name)}: kerangka sama dengan karakter dasar (${b.length} tulang).`]);
        } catch (e) { out.push(['w', `${short(m.name)}: ${e.message}`]); }
      }
    }
    $('rsJoints').innerHTML = out.map(([k, t]) => `<div class="${k}">${esc(t)}</div>`).join('') ||
      '<div class="muted">Model belum diubah: karakter ini masih memakai tampilan kostum karakter dasar.</div>';
  }

  // ---------------------------------------------------------------------------------------------- 3 select art
  async function baseArt(base) {
    if (!R.baseArt.has(base)) {
      const p = plFacePath(base);
      let cg = null, name = null;
      try { if (S.game.has(p)) { const d = await S.game.read(p); cg = arcPicture(d, cgMember(base)); name = arcPicture(d, nameMember(base)); } } catch (e) { console.warn(e); }
      R.baseArt.set(base, { cg, name });
    }
    return R.baseArt.get(base);
  }
  async function renderArt() {
    const ch = cur(), a = ch.art;
    toCanvas($('rsFace'), a.face || blank(72, 72));
    toCanvas($('rsCg'), a.cg || blank(512, 512));
    toCanvas($('rsName'), a.name || blank(512, 64));
    toCanvas($('rsArmy'), a.army || blank(128, 32));
    toCanvas($('rsKamon'), a.kamon || blank(256, 256));
    if (!$('rsNameText').value) $('rsNameText').value = (ch.names.id || ch.names.en || '').toUpperCase();
    const at = await atlas();
    toCanvas($('rsGridPrev'), gridPreview(a.face, at));
    toCanvas($('rsCgPrev'), portraitPreview(a.cg, a.name));
    summaries();
  }
  async function importArt(part, file) {
    const ch = cur(), [w, h] = SIZES[part];
    let img = await fileToRgba(file, w, h);
    if (img.srcW * h !== img.srcH * w) toast(`Gambar ${img.srcW}×${img.srcH} direntangkan ke ${w}×${h}. Pakai template supaya pas.`);
    if (part === 'face' && $('rsDiamond').checked) img = { ...img, rgba: diamondMask(img.rgba, w, h) };
    ch.art[part] = { rgba: img.rgba, w, h };
    changed(); await renderArt();
  }
  for (const [part, cap] of [['face', 'Face'], ['cg', 'Cg'], ['name', 'Name']]) {
    $('rs' + cap + 'File').onchange = async e => { const f = e.target.files[0]; e.target.value = ''; if (f) await importArt(part, f).catch(err => toastErr(err, 'Gambar tidak bisa dibaca')); };
    $('rs' + cap + 'Del').onclick = async () => { cur().art[part] = null; changed(); await renderArt(); };
    $('rs' + cap + 'Tpl').onclick = async () => {
      const ch = cur(), done = busy('Membuat template dari game-mu…');
      try {
        const art = await baseArt(ch.base);
        const t = part === 'face' ? faceTemplate(await atlas(), ch.base) : part === 'cg' ? portraitTemplate(art.cg) : nameTemplate(art.name);
        download(await rgbaToPngBlob(t.rgba, t.w, t.h), `template_${part}_${BASES[ch.base].pl}.png`, 'image/png');
        toast('Template diunduh: gambar karakter dasar dari game-mu sebagai panduan. Jangan dibagikan.');
      } catch (e) { toastErr(e); } finally { done(); }
    };
  }
  // the army label and the crest (optional, no template: they show the base's when left empty)
  for (const [part, cap] of [['army', 'Army'], ['kamon', 'Kamon']]) {
    $('rs' + cap + 'File').onchange = async e => { const f = e.target.files[0]; e.target.value = ''; if (f) await importArt(part, f).catch(err => toastErr(err, 'Gambar tidak bisa dibaca')); };
    $('rs' + cap + 'Del').onclick = async () => { cur().art[part] = null; changed(); await renderArt(); };
  }
  /** an army label from text, like the game's (white brush-style text with a dark outline, 128x32) */
  $('rsArmyMake').onclick = async () => {
    const text = $('rsArmyText').value.trim(), ch = cur();
    if (!text || !ch) return;
    const c = document.createElement('canvas');
    c.width = 128; c.height = 32;
    const g = c.getContext('2d'), fam = '"Yu Mincho", "Hiragino Mincho ProN", "Noto Serif JP", "MS Mincho", serif';
    let px = 24;
    g.font = `700 ${px}px ${fam}`;
    const wid = g.measureText(text).width;
    if (wid > 120) { px = Math.max(10, Math.floor(px * 120 / wid)); g.font = `700 ${px}px ${fam}`; }
    g.textAlign = 'center'; g.textBaseline = 'middle'; g.lineJoin = 'round';
    g.lineWidth = 5; g.strokeStyle = '#1e1a22'; g.strokeText(text, 64, 17);
    g.fillStyle = '#ffffff'; g.fillText(text, 64, 17);
    ch.art.army = { rgba: new Uint8Array(g.getImageData(0, 0, 128, 32).data.buffer.slice(0)), w: 128, h: 32 };
    changed(); await renderArt();
  };
  $('rsDiamond').onchange = () => { const ch = cur(); if (ch && ch.art.face && $('rsDiamond').checked) { ch.art.face = { ...ch.art.face, rgba: diamondMask(ch.art.face.rgba) }; changed(); renderArt(); } };
  /** a simple name card from text: centred in the visible 320 px, white with a dark outline (like the game's) */
  function nameCard(text, color) {
    const c = document.createElement('canvas');
    c.width = 512; c.height = 64;
    const g = c.getContext('2d'), fam = '"Noto Sans JP", "Yu Gothic", "Meiryo", "Segoe UI", sans-serif';
    let px = 44;
    g.font = `900 ${px}px ${fam}`;
    const wid = g.measureText(text).width;
    if (wid > 300) { px = Math.max(14, Math.floor(px * 300 / wid)); g.font = `900 ${px}px ${fam}`; }
    g.textAlign = 'center'; g.textBaseline = 'middle'; g.lineJoin = 'round';
    g.lineWidth = Math.max(3, px / 7); g.strokeStyle = 'rgba(0,0,0,0.9)'; g.strokeText(text, 256, 33);
    g.fillStyle = color; g.fillText(text, 256, 33);
    const d = g.getImageData(0, 0, 512, 64).data;
    return { rgba: new Uint8Array(d.buffer.slice(0)), w: 512, h: 64 };
  }
  $('rsNameMake').onclick = async () => {
    const t = $('rsNameText').value.trim();
    if (!t) { toast('Isi teks kartu nama dulu.'); return; }
    cur().art.name = nameCard(t, $('rsNameColor').value);
    changed(); await renderArt();
  };

  // ---------------------------------------------------------------------------------------------- 4 menu
  async function renderMenu() {
    const ch = cur(), box = $('rsMenu');
    const files = characterSources(S.game, ch.base, ch.costume).filter(s => s.group === 'menu').map(s => workDir(ch.key) + s.rel);
    await heads(files);
    const byMember = new Map();
    for (const p of files) for (const [n, t] of S.heads.get(p) || []) if (t === TYPES.TEX) byMember.set(n, [...(byMember.get(n) || []), p]);
    if (!byMember.size) { box.innerHTML = '<p class="muted small">Karakter dasar ini tidak punya file menu sendiri.</p>'; return; }
    box.innerHTML = '';
    for (const [member, paths] of byMember) {
      const kind = (MENU_KIND.find(([re]) => re.test(member)) || [null, short(member)])[1];
      const a = await getArc(paths[0]), tm = a.get(member, TYPES.TEX), pm = a.get(member, TYPES.PLT), info = parseTex(tm.data);
      const edited = paths.some(p => S.edits.has(p) && (S.notes.get(p) || new Map()).has(member + ':' + TYPES.TEX));
      const row = document.createElement('div');
      row.className = 'edit-row rs-mrow';
      row.innerHTML = `<canvas class="rs-thumb" aria-hidden="true"></canvas><span class="grow"><b>${esc(kind)}</b>${edited ? ' <span class="e" title="diubah">●</span>' : ''}<br>` +
        `<span class="xs muted mono">${esc(short(member))} · ${info.width}×${info.height} · ${paths.length} file</span></span>`;
      const pic = texRGBA(tm.data, pm && pm.data);
      toCanvas(row.querySelector('canvas'), { rgba: pic.rgba, w: pic.w, h: pic.h });
      const imp = document.createElement('label');
      imp.className = 'btn quiet sm file'; imp.innerHTML = `${icon('image-up')}Impor PNG<input type="file" accept="image/png,image/*">`;
      imp.querySelector('input').onchange = async e => {
        const f = e.target.files[0]; e.target.value = '';
        if (!f) return;
        try { const img = await fileToRgba(f, info.width, info.height); await setMenuTexture(ch, member, paths, img, `impor ${f.name}`); } catch (err) { toastErr(err, 'Gambar tidak bisa dibaca'); }
      };
      row.appendChild(imp);
      const from = /\\charasele_01\\/.test(member) ? ['cg', 'Dari potret'] : /\\charasele_02\\/.test(member) ? ['name', 'Dari kartu nama'] : null;
      if (from) {
        const b = document.createElement('button');
        b.type = 'button'; b.className = 'btn ghost sm'; b.textContent = from[1];
        b.onclick = async () => {
          const art = ch.art[from[0]];
          if (!art) { toast('Buat dulu di langkah Gambar pilih.'); return; }
          if (art.w !== info.width || art.h !== info.height) { toast(`Ukuran berbeda (${art.w}×${art.h} vs ${info.width}×${info.height}).`); return; }
          await setMenuTexture(ch, member, paths, art, from[1].toLowerCase()).catch(toastErr);
        };
        row.appendChild(b);
      }
      if (edited) {
        const b = document.createElement('button');
        b.type = 'button'; b.className = 'iconbtn'; b.title = 'Kembalikan'; b.setAttribute('aria-label', 'Kembalikan ' + kind); b.innerHTML = icon('rotate-ccw');
        b.onclick = () => revertMenuTexture(ch, member, paths).catch(toastErr);
        row.appendChild(b);
      }
      box.appendChild(row);
    }
  }
  /** one picture into every copy that holds the texture: palette textures keep their format (a new palette) */
  async function setMenuTexture(ch, member, paths, img, note) {
    const done = busy('Menyandikan tekstur…');
    try {
      await record(`Karakter baru ${label(ch)}: ${short(member)} (${note})`, async () => {
        for (const p of paths) {
          let arc = S.edits.get(p);
          if (!arc) { arc = Arc.parse(await S.game.read(p)); S.edits.set(p, arc); }
          const t = arc.get(member, TYPES.TEX), pl = arc.get(member, TYPES.PLT), n = S.notes.get(p) || new Map();
          if ([8, 9, 10].includes(parseTex(t.data).fmt) && pl) {
            const r = retexturePalette(t.data, pl.data, img.rgba, img.w, img.h);
            t.setData(r.tex); pl.setData(r.plt);
            n.set(member + ':' + TYPES.PLT, note);
          } else t.setData(retexture(t.data, img.rgba, img.w, img.h));
          n.set(member + ':' + TYPES.TEX, note);
          S.notes.set(p, n);
          await pruneEdits(p);
        }
      });
      renderEdits(); markEdited(); changed();
      await renderMenu();
      toast(`${short(member)} diganti di ${paths.length} file karakter ini.`);
    } finally { done(); }
  }
  async function revertMenuTexture(ch, member, paths) {
    await record(`Karakter baru ${label(ch)}: ${short(member)} dikembalikan`, async () => {
      for (const p of paths) {
        const arc = S.edits.get(p);
        if (!arc) continue;
        const o = Arc.parse(await S.game.read(p)), n = S.notes.get(p) || new Map();
        for (const type of [TYPES.TEX, TYPES.PLT]) { const m = arc.get(member, type), om = o.get(member, type); if (m && om) m.setData(om.data); n.delete(member + ':' + type); }
        await pruneEdits(p);
      }
    });
    renderEdits(); markEdited(); changed();
    await renderMenu();
  }

  // ---------------------------------------------------------------------------------------------- 5 export
  /** blocking problems of every character, as text (the Mod view refuses to pack with them) */
  function blocking() {
    const out = [];
    for (const ch of R.chars) for (const k of characterProblems(ch, R.chars)) out.push(`${label(ch)}: ${PROBLEM[k]}`);
    return out;
  }
  function renderExport() {
    const ch = cur(), p = characterProblems(ch, R.chars), modId = (store.get('meta', {}).id || '').trim() || '<id-mod>';
    const lines = p.map(k => `<div class="e">${icon('triangle-alert')} ${esc(PROBLEM[k])}</div>`);
    if (!ownEdits(ch).length) lines.push(`<div class="w">Model, senjata dan menu belum diubah: karakter ini tampil seperti kostum ${ch.costume ? 2 : 1} ${esc(baseName(ch.base))}.</div>`);
    if (!ch.art.cg) lines.push('<div class="w">Tanpa potret: layar pilih menampilkan potret karakter dasar.</div>');
    if (!p.length) lines.unshift(`<div class="k">${icon('circle-check')} ${esc(label(ch))} siap dipaketkan: dasar ${esc(baseName(ch.base))}, kostum ${ch.costume ? 2 : 1}, ${ownEdits(ch).length} file salinan.</div>`);
    $('rsCheck').innerHTML = lines.join('');
    $('rsDirNote').textContent = `nativeWii/roster/${modId}/${ch.id || '<id>'}/`;
  }
  $('rsToMod').onclick = async () => { await go('mod'); if (S.wizard) S.wizard.show('check'); };

  // ---------------------------------------------------------------------------------------------- a package opened in the Mod view
  /** characters of an opened package: added after the ones already here, with their copies' working paths */
  function adopt(list) {
    for (const ch of list) { R.chars.push(ch); aliasCharacter(S.game, ch); R.next = Math.max(R.next, +ch.key.slice(1) + 1 || R.next); }
    if (list.length) R.cur = list[0].key;
    renderPick(); changed(); refreshChars();
    if (R.cur) fillBase();
  }

  registerView('roster', {
    enter: async () => {
      renderPick();
      if (!$('rsBases').children.length) await renderBases();
      if (cur()) { fillBase(); show(R.step); }
    },
  });
  /** a working path's label for the change lists */
  const fileLabel = p => { const ch = R.chars.find(c => c.key === workKey(p)); return ch ? `${label(ch)} (baru) · ${p.split('/').pop()}` : p.split('/').pop(); };
  return { state: R, blocking, adopt, fileLabel, isWorkPath, version: () => R.version, nextKey: () => 'k' + R.next++, label, baseName };
}
