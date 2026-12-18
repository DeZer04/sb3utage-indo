// "Tes di game" (only in the Windows app, which gives window.SB3ULive: apps/desktop/live.js): the mod as it is now,
// unsaved, in SB3Utage for PC on the same computer, kept up to date while the modder works.
//   - Textures travel as a Dolphin-named texture pack (as the wizard's "Paket tekstur HD"): every edited texture is
//     written under the name of the game's own texture a moment after the edit, and the game reloads its packs at once.
//     Their ARC members stay the game's, so the names keep matching what the game loads.
//   - Everything else (models, motions, weapons, new textures) goes as a .sb3umod of the mod's files, built like the
//     export (copies included). "Terapkan" sends it: the launcher merges it as Play merges mods and the game swaps the
//     files at a quiet moment; they show the next time the game loads them (a stage started again).
// The game runs with a profile of its own and a copy of the player's saves; their own saves and settings stay as they are.
import { Arc, TYPES } from './arc.js';
import { parseTex } from './tex.js';
import { dolphinName, mipSampling, mipChain } from './dolphin.js';
import { rgbaToPngBlob } from './paint.js';
import { buildPackage, copyCandidates } from './sb3umod.js';
import { readTranslationPatch } from './basepatch.js';
import { equalBytes } from './bin.js';
import { esc, icon, store, toast, toastErr } from './shell.js';

const TICK_MS = 600;
const STATE_TEXT = {
  starting: 'Menyiapkan game…', building: 'Menggabungkan mod ke game…', running: 'Game berjalan',
  applying: 'Menggabungkan perubahan…', waiting: 'Menunggu game selesai loading…', ended: 'Game ditutup', failed: 'Gagal',
};

const CSS = `
.live-chip[data-on="1"] { border-color: var(--ok, #2e7d32); }
.live-chip .dot { width: 8px; height: 8px; border-radius: 50%; background: var(--muted); flex: none; }
.live-chip[data-on="1"] .dot { background: var(--ok, #2e7d32); }
.live-panel { position: fixed; right: var(--sp-3); bottom: calc(var(--status-h) + var(--sp-3)); width: min(420px, calc(100vw - 2 * var(--sp-3)));
  max-height: calc(100dvh - var(--appbar-h) - var(--status-h) - 2 * var(--sp-3)); overflow: auto; z-index: var(--z-drawer); box-shadow: var(--shadow-2); }
.live-panel header { display: flex; align-items: center; gap: var(--sp-2); }
.live-panel header h2 { font-size: var(--fs-lg); margin: 0; flex: 1; }
.live-panel .live-state { display: flex; gap: var(--sp-2); align-items: center; font-weight: 600; }
.live-panel .live-exe { overflow-wrap: anywhere; }
.live-panel .live-log { margin: 0; padding-left: 1.2em; display: grid; gap: 2px; }
.live-panel .live-log:empty { display: none; }
.live-panel .btn.pending { box-shadow: 0 0 0 2px var(--gold); }
`;

export function initLivePreview({ S, histVersion, busy, busyText }) {
  const bridge = window.SB3ULive;
  if (!bridge || bridge.version !== 1) return null;
  const L = {
    cfg: null, status: null, running: false, starting: false, lastV: -1,
    written: new Map(),     // S.hd key -> {h, files: [png names]} as the game has them
    names: new Map(),       // S.hd key -> [{name, mips}] (the game's texture: never changes)
    orig: new Map(),        // path -> Arc of the JP file
    base: new Map(),        // path -> Arc of the translation patch's file, or null
    appliedSig: null, pendingSig: false, syncing: false, applying: false, lastReloads: -1, lastApplied: 0, log: [],
  };

  // ---------------------------------------------------------------------------------------------- the UI
  const style = document.createElement('style');
  style.textContent = CSS;
  document.head.appendChild(style);
  const chip = document.createElement('button');
  chip.type = 'button'; chip.className = 'chip live-chip'; chip.id = 'liveChip';
  chip.title = 'Tes di game: mod yang sedang dibuat langsung di SB3Utage untuk PC';
  chip.setAttribute('aria-controls', 'livePanel'); chip.setAttribute('aria-expanded', 'false');
  chip.innerHTML = `<span class="dot" aria-hidden="true"></span>${icon('play')}<span>Tes di game</span>`;
  const ctx = document.querySelector('.appbar .ctx');
  ctx.insertBefore(chip, document.getElementById('themeBtn'));

  const panel = document.createElement('aside');
  panel.id = 'livePanel'; panel.className = 'card live-panel'; panel.hidden = true;
  panel.setAttribute('aria-labelledby', 'liveTitle');
  panel.innerHTML = `
    <header><h2 id="liveTitle">Tes di game</h2><button class="iconbtn" type="button" id="liveClose" aria-label="Tutup">${icon('x')}</button></header>
    <div class="live-state" role="status" id="liveState"></div>
    <div class="small muted" id="liveMsg"></div>
    <div class="small live-exe"><span class="muted">SB3Utage untuk PC:</span> <span id="liveExe" class="mono xs">belum dipilih</span>
      <button class="btn ghost sm" type="button" id="livePick">${icon('folder-open')}Pilih SB3Utage.exe…</button></div>
    <label class="chk small"><input type="checkbox" id="liveSaves"> Pakai salinan save-ku (save asli tidak diubah)</label>
    <label class="chk small"><input type="checkbox" id="liveTex"> Kirim tekstur langsung ke game</label>
    <div class="row">
      <button class="btn primary sm" type="button" id="liveStart">${icon('play')}Mulai game</button>
      <button class="btn quiet sm" type="button" id="liveApply" disabled>${icon('refresh-cw')}Terapkan model &amp; gerakan</button>
      <button class="btn danger sm" type="button" id="liveStop" disabled>${icon('square')}Hentikan</button>
    </div>
    <p class="xs muted">Tekstur tampil di game 1–2 detik setelah diubah. Model, gerakan, senjata dan file lain: tekan
      <b>Terapkan</b>, lalu kembali ke pilih karakter (atau judul) dan masuk stage lagi: game memuat file itu lagi.
      <i>Coba lagi</i> dan <i>kembali ke persiapan</i> masih memakai model lama. Game memakai profil sendiri; save dan
      pengaturan aslimu tidak diubah.</p>
    <ol class="live-log xs" id="liveLog" aria-label="Riwayat"></ol>`;
  document.body.appendChild(panel);
  const $ = id => document.getElementById(id);
  $('liveSaves').checked = store.get('liveSaves', true);
  $('liveTex').checked = store.get('liveTex', true);
  $('liveSaves').onchange = () => store.set('liveSaves', $('liveSaves').checked);
  $('liveTex').onchange = () => { store.set('liveTex', $('liveTex').checked); if ($('liveTex').checked) syncTextures(); };

  const show = on => {
    panel.hidden = !on; chip.setAttribute('aria-expanded', String(on));
    if (on) refreshConfig();
  };
  chip.onclick = () => show(panel.hidden);
  $('liveClose').onclick = () => show(false);
  $('livePick').onclick = async () => { try { const c = await bridge.pickGame(); if (c) { L.cfg = c; render(); } } catch (e) { toastErr(e); } };
  $('liveStart').onclick = () => start().catch(e => { L.starting = false; render(); note(e.message, 'err'); toastErr(e); });
  $('liveApply').onclick = () => applyFiles().catch(e => { L.applying = false; render(); note(e.message, 'err'); toastErr(e); });
  $('liveStop').onclick = () => bridge.stop().catch(e => toastErr(e));

  function note(text, kind = '') {
    L.log.unshift({ text, kind, t: new Date() });
    L.log.length = Math.min(L.log.length, 8);
    $('liveLog').innerHTML = L.log.map(x => `<li class="${x.kind}">${x.t.toTimeString().slice(0, 8)} ${esc(x.text)}</li>`).join('');
  }

  async function refreshConfig() {
    try { L.cfg = await bridge.config(); } catch (e) { L.cfg = { why: e.message }; }
    render();
  }

  function render() {
    const c = L.cfg || {}, st = L.status || {}, la = st.launcher || {}, game = st.game || null;
    $('liveExe').textContent = c.exe || 'belum dipilih';
    $('liveExe').title = c.exe || '';
    let state, msg = '';
    if (L.starting) state = 'Menyiapkan…';
    else if (L.running) {
      state = STATE_TEXT[la.state] || 'Menyiapkan game…';
      if (la.state === 'running' && !game) state = 'Game sedang dimulai…';
      if (la.message) msg = la.message;
      if (la.base && la.base !== 'jp' && !S.basePatch) msg = (msg ? msg + ' ' : '') + `Game memakai patch ${la.patch || la.base}: tekstur yang juga diubah patch (nama, menu) hanya cocok bila patch itu dipilih sebagai base di studio (kanan atas).`;
    } else state = c.supported ? 'Siap' : 'Belum siap';
    if (!L.running && !L.starting && c.why) msg = c.why;
    $('liveState').innerHTML = `${icon(L.running ? 'circle-check' : c.supported ? 'play' : 'triangle-alert')}<span>${esc(state)}</span>`;
    $('liveMsg').textContent = msg;
    $('liveMsg').className = 'small ' + (la.state === 'failed' || (!L.running && c.why) ? 'err' : 'muted');
    $('liveStart').disabled = L.running || L.starting || !c.supported || !S.game;
    $('liveStart').title = !S.game ? 'Buka file game dulu.' : '';
    $('liveStop').disabled = !L.running || st.stopping;
    $('liveApply').disabled = !L.running || L.applying || la.state === 'applying' || !S.game;
    $('liveApply').classList.toggle('pending', L.running && L.pendingSig);
    $('livePick').disabled = L.running;
    chip.dataset.on = L.running ? '1' : '0';
  }

  // ---------------------------------------------------------------------------------------------- textures
  async function origArc(path) {
    if (!L.orig.has(path)) L.orig.set(path, Arc.parse(await S.game.read(path)));
    return L.orig.get(path);
  }
  /** the game's textures an edit replaces: the JP one, and the translation patch's when it differs */
  async function namesFor(key, h) {
    if (L.names.has(key)) return L.names.get(key);
    const out = [];
    if (!h.added) {
      const jp = await origArc(h.path), tex = jp.get(h.member, TYPES.TEX);
      if (tex) {
        const plt = jp.get(h.member, TYPES.PLT), mm = mipSampling(jp, h.member, h.path);
        out.push({ name: dolphinName(tex.data, plt && plt.data, { mipmapped: mm }), mips: parseTex(tex.data).mips });
        if (S.basePatch) {
          if (!L.base.has(h.path)) {
            const files = await readTranslationPatch(S.basePatch, [h.path], S.game);
            L.base.set(h.path, files.get(h.path) ? Arc.parse(files.get(h.path)) : null);
          }
          const b = L.base.get(h.path), bt = b && b.get(h.member, TYPES.TEX);
          if (bt) {
            const bp = b.get(h.member, TYPES.PLT), n = dolphinName(bt.data, bp && bp.data, { mipmapped: mm });
            if (n !== out[0].name) out.push({ name: n, mips: parseTex(bt.data).mips });
          }
        }
      }
    }
    L.names.set(key, out);
    return out;
  }
  const png = async (rgba, w, h) => new Uint8Array(await (await rgbaToPngBlob(rgba, w, h)).arrayBuffer());
  async function texFiles(h, names) {
    const files = {};
    for (const { name, mips } of names) {
      files[name + '.png'] = await png(h.rgba, h.w, h.h);
      if (mips > 1) for (const [k, lv] of mipChain(h.rgba, h.w, h.h, mips).entries()) files[`${name}_mip${k + 1}.png`] = await png(lv.rgba, lv.w, lv.h);
    }
    return files;
  }
  /** the edited textures that changed since the last sync: {files, removed, count} */
  async function textureDelta() {
    const files = {}, removed = [];
    let count = 0;
    for (const [key, h] of S.hd) {
      const was = L.written.get(key);
      if (was && was.h === h) continue;
      const names = await namesFor(key, h);
      const f = names.length ? await texFiles(h, names) : {};
      for (const n of (was ? was.files : [])) if (!(n in f)) removed.push(n);
      Object.assign(files, f);
      L.written.set(key, { h, files: Object.keys(f) });
      if (names.length) count++;
    }
    for (const [key, was] of [...L.written]) {
      if (S.hd.has(key)) continue;
      removed.push(...was.files);
      L.written.delete(key);
      count++;
    }
    return { files, removed: [...new Set(removed)].filter(n => !(n in files)), count };
  }
  async function syncTextures() {
    if (!L.running || L.syncing || !$('liveTex').checked || !S.game) return;
    L.syncing = true;
    try {
      const d = await textureDelta();
      if (Object.keys(d.files).length || d.removed.length) {
        await bridge.textures(d.files, d.removed);
        note(`${d.count} tekstur dikirim ke game.`);
      }
    } catch (e) { note('Tekstur gagal dikirim: ' + e.message, 'err'); } finally { L.syncing = false; }
  }

  // ---------------------------------------------------------------------------------------------- files (models, motions ...)
  const ids = new WeakMap();
  let nextId = 1;
  const idOf = o => { if (!o) return 0; let v = ids.get(o); if (!v) { v = nextId++; ids.set(o, v); } return v; };
  /** what the game would get as files: texture members of edited textures stay the game's (they travel as PNGs) */
  const viaPng = (path, m) => (m.type === TYPES.TEX || m.type === TYPES.PLT) && S.hd.has(path + '|' + m.name) && !S.hd.get(path + '|' + m.name).added;
  function fileSig() {
    const parts = [];
    for (const path of [...S.edits.keys()].sort()) {
      const arc = S.edits.get(path);
      parts.push(path + '#' + arc.members.length);
      for (const m of arc.members) parts.push(m.name + ':' + m.type + ':' + (viaPng(path, m) ? 'png' : idOf(m.raw || m._data)));
    }
    return parts.join('\n');
  }
  async function liveEdits() {
    const edits = new Map();
    for (const [path, arc] of S.edits) {
      const orig = await origArc(path);
      const members = arc.members.map(m => (viaPng(path, m) && orig.get(m.name, m.type)) || m);
      const same = members.length === orig.members.length && members.every(m => { const o = orig.get(m.name, m.type); return o && (o === m || equalBytes(o.data, m.data)); });
      if (!same) edits.set(path, new Arc(arc.version, members));
    }
    return edits;
  }
  async function heads() {
    const paths = copyCandidates(S.game), need = paths.filter(p => !S.heads.has(p));
    if (need.length) {
      const t = await S.game.heads(need, (i, n) => busyText(`Mencari salinan member di ARC lain… ${i}/${n}`));
      for (const [p, rows] of Object.entries(t)) S.heads.set(p, rows);
    }
    return Object.fromEntries(paths.filter(p => S.heads.has(p)).map(p => [p, S.heads.get(p)]));
  }
  /** the .sb3umod of the mod's files now, or null when it changes no file */
  async function livePackage() {
    const edits = await liveEdits();
    if (!edits.size) return null;
    if (S.game.original === false) throw new Error(`Game yang dibuka "${S.game.known || 'bukan dump asli'}": model dan gerakan butuh dump asli Jepang (RVZ/ISO yang belum dipatch). Tekstur tetap terkirim.`);
    const meta = { id: 'mod-studio-live', name: 'Tes di game (Mod Studio)', version: String(Date.now()), author: 'Mod Studio', description: '', bases: { any: true, tested: [] } };
    const pkg = await buildPackage({ meta, edits, game: S.game, log: t => busyText(t), heads: await heads() });
    return pkg.bytes;
  }
  async function applyFiles() {
    if (!L.running || L.applying) return;
    L.applying = true; render();
    const done = busy('Menyiapkan file mod untuk game…');
    try {
      const sig = fileSig(), bytes = await livePackage();
      await bridge.apply(bytes);
      L.appliedSig = sig; L.pendingSig = false;
      note(bytes ? `File mod dikirim (${(bytes.length / 1024).toFixed(0)} KB): game menggabungkannya.` : 'Tidak ada file yang diubah: file game dikembalikan.');
    } finally { done(); L.applying = false; render(); }
  }

  // ---------------------------------------------------------------------------------------------- start / status
  async function start() {
    if (!S.game) throw new Error('Buka file game dulu.');
    L.starting = true; render();
    const done = busy('Menyiapkan Tes di game…');
    try {
      L.written.clear();
      const sig = fileSig();
      let bytes = null;
      try { bytes = await livePackage(); } catch (e) { note(e.message, 'warn'); }
      busyText('Menyiapkan tekstur…');
      const d = $('liveTex').checked ? await textureDelta() : { files: {}, count: 0 };
      L.status = await bridge.start({ package: bytes, textures: d.files, copySaves: $('liveSaves').checked });
      L.running = true; L.appliedSig = sig; L.pendingSig = false; L.lastReloads = -1; L.lastApplied = 0;
      note(`Game dimulai${bytes ? ' dengan file mod' : ''}${d.count ? `, ${d.count} tekstur` : ''}.`);
      toast('SB3Utage untuk PC sedang dimulai dengan mod-mu.');
    } finally { done(); L.starting = false; render(); }
  }

  function onStatus(s) {
    const prev = L.status || {};
    L.status = s;
    const la = s.launcher || {}, pla = prev.launcher || {}, game = s.game || {};
    if (s.ended && L.running) {
      L.running = false;
      L.written.clear();
      note(la.state === 'failed' ? 'Gagal: ' + (la.message || s.error || 'lihat launcher.log') : 'Game ditutup. Folder sementara sudah dihapus.', la.state === 'failed' ? 'err' : '');
    }
    if (la.message && la.message !== pla.message) note(la.message, 'warn');
    if ((la.applied || 0) > L.lastApplied) {
      L.lastApplied = la.applied;
      if ((la.files || []).length) note(`${la.files.length} file diperbarui di game: kembali ke pilih karakter (atau judul) lalu masuk stage lagi untuk melihatnya.`, 'ok');
      for (const f of la.failed || []) note('Tidak bisa diganti saat bermain: ' + f + ' (mulai ulang game).', 'err');
    }
    if (la.result === 'same' && pla.result !== 'same') note('File game sudah sama dengan mod.');
    const reloads = +game.texture_reloads || 0;
    if (reloads > L.lastReloads && L.lastReloads >= 0) note('Game memuat ulang tekstur.', 'ok');
    L.lastReloads = reloads;
    if (game.last_error && game.last_error !== (prev.game || {}).last_error) note('Game: ' + game.last_error, 'err');
    render();
  }
  bridge.onStatus(onStatus);

  setInterval(() => {
    if (!L.running || !S.game) return;
    const v = histVersion();
    if (v !== L.lastV) { L.lastV = v; L.pendingSig = fileSig() !== L.appliedSig; render(); }
    syncTextures();
  }, TICK_MS);

  bridge.status().then(s => { if (s && s.running) { L.running = true; onStatus(s); } }).catch(() => {});
  refreshConfig();
  return { state: L, start, applyFiles, syncTextures, show };
}
