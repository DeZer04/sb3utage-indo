// Mod Studio: open the game, browse characters / costumes / weapons, view in 3D, recolour or replace textures, swap
// weapon sets; the Peta, Semua Tekstur, Menu and Cutscene views; every change goes into the mod (undo / redo) and the
// Mod view exports it. Everything is read from the player's own files.
import { Arc, TYPES, Member } from './arc.js';
import { parseTex, decodeLevel, retexture, buildTex, encodeMips, levelSize, texRGBA, retexturePalette, recolourPalette } from './tex.js';
import { parseRmd } from './rmd.js';
import { listMotions, readMotion } from './lmt.js';
import { Viewer } from './viewer.js';
import { DiscGame, HandleGame, ListGame } from './game.js';
import { recolour, rasterUV, dilate, uvIslands, uvTris, colourMask, rgbaToPngBlob, fileToRgba, thumbCanvas } from './paint.js';
import { weaponSlots, planSwap, weaponPlan } from './weapons.js';
import { equalBytes } from './bin.js';
import { initLivePreview } from './livepreview.js';
import { readPatchHeader, readTranslationPatch } from './basepatch.js';
import { initAllTex } from './alltex.js';
import { initMapView } from './stage.js';
import { splitPart, splitIslands } from './mdl0edit.js';
import { motionLabel, motionOptions } from './motions.js';
import { initShell, registerView, go, currentView, busy, busyText, toast, toastErr, clearToasts, status, store, kv, loadIcons, setSheet, openDialog, esc, icon, toggleDrawer } from './shell.js';
import { createHistory, renderChangeList, renderHistory, changeRows, cloneArc } from './history.js';
import { SKILL_TITLE, skillPaths, skillModels, skillName, skillMotions, follow } from './skillmodels.js';
import { initModWizard } from './modwizard.js';
import { initMenuView } from './menu.js';
import { initCutsceneView } from './cutscene.js';
import { initModel3D } from './model3d.js';
import { initAnim } from './anim.js';
import { initEffects } from './effects.js';
import { initSounds } from './sounds.js';
import { initSuara } from './suara.js';
import { initRosterView } from './rosterwiz.js';
import { initMaker } from './charwiz.js';
import { BASES, workDir, characterSources, aliasCharacter } from './roster.js';

const $ = id => document.getElementById(id);
const CHARS = ['Date Masamune', 'Sanada Yukimura', 'Ishida Mitsunari', 'Tokugawa Ieyasu', 'Saika Magoichi', 'Kuroda Kanbei',
  'Maeda Keiji', 'Tsuruhime', 'Fuma Kotaro', 'Chosokabe Motochika', 'Otani Yoshitsugu', 'Shimazu Yoshihiro', 'Oichi',
  'Mori Motonari', 'Honda Tadakatsu', 'Oda Nobunaga', 'Tachibana Muneshige', 'Kobayakawa Hideaki', 'Mogami Yoshiaki',
  'Tenkai', 'Uesugi Kenshin', 'Kasuga', 'Sarutobi Sasuke', 'Katakura Kojuro', 'Matsu', 'Maeda Toshiie', 'Hojo Ujimasa',
  'Takeda Shingen', 'Matsunaga Hisahide', 'Otomo Sorin'];
const PHONE = matchMedia('(max-width: 820px)');
const SMALL_GPU = matchMedia('(pointer: coarse)').matches || (navigator.deviceMemory && navigator.deviceMemory <= 4);
const MAX_VIEW = SMALL_GPU ? 512 : 1024;
const short = n => n.split('\\').pop();

const S = {
  game: null, edits: new Map(), notes: new Map(), heads: new Map(), hd: new Map(), sounds: new Map(), char: null, view: null, tex: null,
  motions: [], basePatch: null, baseHeader: null, viewer: null,
  charDir: null,          // the open character's player folder (an extra character's working copies: roster.js)
};
S.charName = pl => CHARS[+pl.slice(2)] || pl;
// an edited texture (member name, rgba, w, h) goes to every view that shows it (Peta, Menu ...)
const texListeners = [];
S.addTextureListener = f => texListeners.push(f);
S.onTextureEdited = (...a) => { for (const f of texListeners) { try { f(...a); } catch (e) { console.warn(e); } } };

// ------------------------------------------------------------------------------------------------ helpers
const nextFrame = () => new Promise(r => requestAnimationFrame(() => setTimeout(r, 0)));
function log(t) { const l = $('modLog'); if (l) { l.textContent += t + '\n'; l.scrollTop = l.scrollHeight; } }
function download(bytes, name, type = 'application/octet-stream') {
  const blob = bytes instanceof Blob ? bytes : new Blob([bytes], { type });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url; a.download = name; document.body.appendChild(a); a.click(); a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 30000);
}

/** the ARC as the modder has it now (edited copy, else the game's) */
async function getArc(path) {
  if (S.edits.has(path)) return S.edits.get(path);
  const d = await S.game.read(path);
  if (!d) throw new Error('File tidak ada di game: ' + path);
  return Arc.parse(d);
}
async function heads(paths) {
  const need = paths.filter(p => !S.heads.has(p) && S.game.has(p));
  if (need.length) { const t = await S.game.heads(need); for (const [p, rows] of Object.entries(t)) S.heads.set(p, rows); }
  return paths.filter(p => S.heads.has(p));
}
/** put member data into the edited copy of an ARC (the copy is made on first edit); one undo step unless inside one */
async function setMember(path, name, type, data, note) {
  await record(note || `${short(name)}: dikembalikan`, async () => {
    let arc = S.edits.get(path);
    if (!arc) { arc = Arc.parse(await S.game.read(path)); S.edits.set(path, arc); }
    const m = arc.get(name, type), was = cloneArc(arc);
    if (!m) throw new Error('Member tidak ditemukan: ' + name);
    m.setData(data);
    const n = S.notes.get(path) || new Map();
    n.set(name + ':' + type, note);
    S.notes.set(path, n);
    for (const p of [...follow(S, path, was, note), path]) await pruneEdits(p);
  });
  renderEdits();
}
/** drop members / files that are back to the original */
async function pruneEdits(path) {
  const arc = S.edits.get(path);
  if (!arc) return;
  const orig = Arc.parse(await S.game.read(path));
  const n = S.notes.get(path) || new Map();
  let changed = arc.members.length !== orig.members.length;
  for (const m of arc.members) {
    const o = orig.get(m.name, m.type);
    if (o && (m.raw === o.raw || equalBytes(m.data, o.data))) n.delete(m.name + ':' + m.type);
    else changed = true;
  }
  if (!changed) { S.edits.delete(path); S.notes.delete(path); }
}
/** ARCs to work on before anything goes into the mod: [{path, orig, was, arc}] (arc = a copy that may be changed freely) */
async function openDraft(paths) {
  const out = [];
  for (const path of paths) {
    const was = await getArc(path);
    out.push({ path, orig: Arc.parse(await S.game.read(path)), was, arc: cloneArc(was) });
  }
  return out;
}
/** a draft into the mod as one undo step. note(member, isNew, path) -> the line under "Perubahan" */
async function saveDraft(files, label, note) {
  await record(label, async () => {
    for (const { path, orig, was, arc } of files) {
      const n = S.notes.get(path) || new Map(), keys = new Set(arc.members.map(m => m.key));
      for (const m of arc.members) {
        const w = was.get(m.name, m.type);
        if (w && ((w.raw && w.raw === m.raw) || equalBytes(w.data, m.data))) continue;
        n.set(m.name + ':' + m.type, note(m, !orig.get(m.name, m.type), path) || 'diubah');
      }
      for (const w of was.members) if (!keys.has(w.key)) n.delete(w.name + ':' + w.type);
      S.edits.set(path, arc); S.notes.set(path, n);
      await pruneEdits(path);
    }
  });
  renderEdits();
}
/** the current bytes of a member by its resource path, from any edited ARC first (MT shares resources by path) */
async function findMember(name, type, prefer) {
  for (const p of [prefer, ...S.edits.keys()]) {
    if (!p) continue;
    const a = S.edits.get(p) || (p === prefer ? await getArc(p) : null);
    const m = a && a.get(name, type);
    if (m) return { path: p, member: m };
  }
  if (S.char) {
    const dir = S.charDir || `nativeWii/rom/player/${S.char}/`;
    const paths = await heads(S.game.list(dir).filter(e => !e.dir && e.name.endsWith('.arc')).map(e => dir + e.name));
    for (const p of paths) if (S.heads.get(p).some(([n, t]) => n === name && t === type)) return { path: p, member: (await getArc(p)).get(name, type) };
  }
  return null;
}

// ------------------------------------------------------------------------------------------------ history (undo / redo)
const hist = createHistory(S, { onRestore: afterRestore, onChange: () => renderEdits() });
const record = (label, fn) => hist.record(label, fn);
async function afterRestore(paths, how, e) {
  markEdited();
  const done = busy('Memperbarui tampilan…');
  try {
    if (S.view && (paths.has(S.view.path) || S.view.refs.some(r => paths.has(r.path)))) {
      const sel = S.tex && S.tex.ref.name;
      if (!await refreshShapes()) {
        await openModel(S.view.path, S.view.rmd, { keepTab: true });
        const r = sel && S.view.refs.find(x => x.name === sel && x.path);
        if (r) await selectTex(r);
      }
    }
    if (S.allTex.refresh) await S.allTex.refresh(paths);
    if (S.mapView.refresh) await S.mapView.refresh(paths);
    if (S.menuView && S.menuView.refresh) await S.menuView.refresh(paths);
    if (S.anim) await S.anim.refresh(paths);
    if (S.fx) await S.fx.refresh(paths);
    if (S.suara) await S.suara.refresh(paths);
  } catch (err) { toastErr(err); } finally { done(); }
  if (e) toast(`${how === 'undo' ? 'Diurungkan' : 'Diulangi'}: ${e.label}`);
}
async function undo() { if (!hist.canUndo) { toast('Tidak ada yang bisa diurungkan.'); return; } await hist.undo(); }
async function redo() { if (!hist.canRedo) { toast('Tidak ada yang bisa diulangi.'); return; } await hist.redo(); }
/** revert one member (row) or a whole file (row null) to the original */
async function revertChange(path, row) {
  if (S.sounds.has(path)) { await S.sound.revert(path); await afterRestore(new Set([path])); toast('Suara asli dikembalikan.'); return; }
  const label = row ? `Kembalikan ${short(row.name)}` : `Kembalikan ${path.split('/').pop()}`;
  await record(label, async () => {
    if (!row) {
      S.edits.delete(path); S.notes.delete(path);
      for (const k of [...S.hd.keys()]) if (k.startsWith(path + '|')) S.hd.delete(k);
      await S.sound.resync();
      return;
    }
    S.hd.delete(path + '|' + row.name);
    const arc = S.edits.get(path);
    if (!arc) return;
    const orig = Arc.parse(await S.game.read(path)), o = orig.get(row.name, row.type), i = arc.find(row.name, row.type), was = cloneArc(arc);
    if (o && i >= 0) arc.members[i].setData(o.data);
    else if (!o && i >= 0) arc.members.splice(i, 1);           // added by the studio: removed
    const n = S.notes.get(path);
    if (n) n.delete(row.key);
    for (const p of [...follow(S, path, was, 'dikembalikan'), path]) await pruneEdits(p);
  });
  await afterRestore(new Set([path]));
  toast(label + '.');
}

// ------------------------------------------------------------------------------------------------ opening the game
async function openGame(make, label, handle = null) {
  const done = busy('Membaca ' + label + '…');
  $('startMsg').textContent = '';
  try {
    const g = await make();
    if (g.disc && g.disc.id && !/^S3HJ08/.test(g.disc.id)) throw new Error(`Ini game ${g.disc.id}, bukan Sengoku BASARA 3 Utage (S3HJ08).`);
    if (!g.has('nativeWii/rom/player/pl000/pl000_model.arc')) throw new Error('File karakter tidak ditemukan (rom/player). Pastikan ini Sengoku BASARA 3 Utage.');
    S.game = g;
    if (S.roster) for (const ch of S.roster.chars) aliasCharacter(g, ch);     // extra characters' working copies
    clearToasts('need-game');
    if (handle) kv.set('lastHandle', { handle, name: handle.name, kind: handle.kind });
    const name = g.known || (g.kind === 'disc' ? g.disc.id : 'folder');
    $('gameLabel').textContent = name; $('gameChip').title = 'Game yang dibuka: ' + name + (label ? ` (${label})` : '');
    $('gameChip').classList.add('ok');
    if (!S.viewer) initViewer();
    renderChars();
    placeCharPane();
    await go('chars');
    status(`Game dibuka: ${name}.`);
    if (g.original === false) toast(`Game ini "${g.known || 'bukan dump asli'}". Ekspor paket butuh dump asli Jepang (RVZ/ISO asli).`, { kind: 'err' });
  } catch (e) {
    $('startMsg').textContent = e.message || String(e); $('startMsg').className = 'msg err';
    console.error(e);
  } finally { done(); }
}

const fsa = { file: typeof window.showOpenFilePicker === 'function', dir: typeof window.showDirectoryPicker === 'function' };
async function openFileHandle(h) { const f = await h.getFile(); return openGame(() => DiscGame.open(f), f.name, h); }
$('pickDisc').onchange = e => { const f = e.target.files[0]; if (f) openGame(() => DiscGame.open(f), f.name); e.target.value = ''; };
$('pickDisc').parentElement.addEventListener('click', async e => {
  if (!fsa.file) return;      // the plain <input type=file> (phones, Firefox)
  e.preventDefault();
  let hs;
  try { hs = await window.showOpenFilePicker({ id: 'sb3u-disc', types: [{ description: 'Disc Wii', accept: { 'application/octet-stream': ['.rvz', '.iso', '.wia'] } }] }); } catch { return; }
  openFileHandle(hs[0]);
});
// inside an app the start page doesn't talk about browsers
const inApp = /\bElectron\//.test(navigator.userAgent) ? 'Windows' : '';
if (inApp) { $('startWhere').textContent = `Beta · aplikasi ${inApp}, berjalan tanpa internet`; $('startBrowser').hidden = true; }
$('pickFolder').onclick = async () => {
  if (fsa.dir) {
    let h;
    try { h = await window.showDirectoryPicker({ id: 'sb3u-files', mode: 'read' }); } catch { return; }
    openGame(() => HandleGame.open(h), h.name, h);
  } else $('pickFolderList').click();
};
$('pickFolderList').onchange = e => { const fs = e.target.files; if (fs && fs.length) openGame(async () => ListGame.open(fs), 'folder'); };
// drag and drop: a disc file anywhere on the start page, or a folder (Chrome / Edge)
(function initDrop() {
  const z = $('dropZone');
  const over = on => z.classList.toggle('over', on);
  for (const t of [z, $('start')]) {
    t.addEventListener('dragover', e => { e.preventDefault(); over(true); });
    t.addEventListener('dragleave', e => { if (!z.contains(e.relatedTarget)) over(false); });
    t.addEventListener('drop', async e => {
      e.preventDefault(); over(false);
      const it = e.dataTransfer.items && e.dataTransfer.items[0];
      if (it && it.getAsFileSystemHandle) {
        const h = await it.getAsFileSystemHandle();
        if (h && h.kind === 'directory') return openGame(() => HandleGame.open(h), h.name, h);
        if (h && h.kind === 'file') return openFileHandle(h);
      }
      const f = e.dataTransfer.files[0];
      if (f && f.size > 1e6) openGame(() => DiscGame.open(f), f.name);
      else { $('startMsg').textContent = 'Seret file RVZ/ISO, atau pakai tombol "Pilih folder" untuk folder.'; $('startMsg').className = 'msg err'; }
    });
  }
})();
// the last file / folder: "Buka lagi" (the browser asks for permission again on the click)
kv.get('lastHandle').then(last => {
  if (!last || !last.handle || typeof last.handle.queryPermission !== 'function') return;
  $('reopenName').textContent = last.name;
  $('reopenBtn').hidden = false;
  $('reopenBtn').onclick = async () => {
    try {
      let p = await last.handle.queryPermission({ mode: 'read' });
      if (p !== 'granted') p = await last.handle.requestPermission({ mode: 'read' });
      if (p !== 'granted') return;
      if (last.handle.kind === 'directory') openGame(() => HandleGame.open(last.handle), last.name, last.handle);
      else openFileHandle(last.handle);
    } catch (e) { $('startMsg').textContent = 'Tidak bisa dibuka lagi: ' + e.message; $('startMsg').className = 'msg err'; }
  };
});

// ------------------------------------------------------------------------------------------------ base (JP / JP + patch)
/** files of the chosen translation base (Map path -> bytes; only those the patch changes), cached per path */
const baseCache = new Map();
S.baseFiles = async paths => {
  const out = new Map();
  if (!S.basePatch) return out;
  const need = paths.filter(p => !baseCache.has(p));
  if (need.length) { const m = await readTranslationPatch(S.basePatch, need, S.game, (i, n) => busyText(`Membaca patch terjemahan… ${i}/${n}`)); for (const p of need) baseCache.set(p, m.get(p) || null); }
  for (const p of paths) if (baseCache.get(p)) out.set(p, baseCache.get(p));
  return out;
};
function baseChanged() {
  baseCache.clear();
  const usePatch = document.querySelector('input[name=base][value=patch]').checked && S.basePatchFile;
  S.basePatch = usePatch ? S.basePatchFile : null;
  S.baseHeader = usePatch ? S.basePatchHeader : null;
  $('baseLabel').textContent = S.baseHeader ? `JP + ${S.baseHeader.id} ${S.baseHeader.version}` : 'JP asli';
  $('basePatchLabel').textContent = S.basePatchFile ? `${S.basePatchFile.name}${S.basePatchHeader ? ` (${S.basePatchHeader.name || S.basePatchHeader.id} ${S.basePatchHeader.version})` : ''}` : 'Belum ada file .patch.';
  if (S.wizard) S.wizard.renderBases();
  if (S.menuView && S.menuView.baseChanged) S.menuView.baseChanged();
}
$('baseChip').onclick = () => openDialog('baseDlg');
$('basePatch').onchange = async e => {
  const f = e.target.files[0];
  if (!f) return;
  try {
    S.basePatchHeader = await readPatchHeader(f);
    if (S.basePatchHeader.game !== 'S3HJ08') throw new Error('Patch ini bukan untuk S3HJ08.');
    S.basePatchFile = f;
    document.querySelector('input[name=base][value=patch]').checked = true;
    toast(`Base: JP + ${S.basePatchHeader.name || S.basePatchHeader.id} ${S.basePatchHeader.version}.`);
  } catch (err) { toastErr(err); S.basePatchFile = null; S.basePatchHeader = null; }
  baseChanged();
};
document.querySelectorAll('input[name=base]').forEach(r => { r.onchange = baseChanged; });

// ------------------------------------------------------------------------------------------------ characters
function renderChars() {
  const list = $('charList');
  list.innerHTML = '';
  let n = 0;
  CHARS.forEach((name, i) => {
    const pl = 'pl' + String(i).padStart(3, '0');
    if (!S.game.has(`nativeWii/rom/player/${pl}/${pl}_model.arc`)) return;
    const div = document.createElement('div');
    div.className = 'char'; div.dataset.pl = pl; div.dataset.name = name.toLowerCase();
    div.innerHTML = `<button type="button" aria-expanded="false"><span class="id">${pl.slice(2)}</span><span>${esc(name)}</span></button><div class="models" hidden></div>`;
    div.firstChild.onclick = () => toggleChar(pl, div);
    list.appendChild(div);
    n++;
  });
  // extra characters (Karakter Baru) on top: their copies of the base's model, weapon and close-up files
  for (const ch of S.roster ? [...S.roster.chars].reverse() : []) {
    const b = BASES[ch.base], div = document.createElement('div'), name = S.rosterView.label(ch);
    div.className = 'char roster'; div.dataset.pl = b.pl; div.dataset.key = ch.key; div.dataset.name = (name + ' ' + ch.id + ' ' + b.name).toLowerCase();
    div.innerHTML = `<button type="button" aria-expanded="false"><span class="id">+</span><span>${esc(name)} <span class="muted xs">· dasar ${esc(b.name)}</span></span></button><div class="models" hidden></div>`;
    div.firstChild.onclick = () => toggleChar(b.pl, div, { key: ch.key });
    list.prepend(div);
  }
  $('charCount').textContent = n;
}
$('charFilter').addEventListener('input', () => {
  const q = $('charFilter').value.trim().toLowerCase();
  document.querySelectorAll('#charList .char').forEach(d => { d.hidden = !!q && !d.dataset.name.includes(q) && !d.dataset.pl.includes(q); });
});

async function toggleChar(pl, div, { key = null } = {}) {
  const box = div.querySelector('.models'), btn = div.querySelector('button');
  if (!box.hidden) { box.hidden = true; div.classList.remove('open'); btn.setAttribute('aria-expanded', 'false'); return; }
  div.classList.add('open'); btn.setAttribute('aria-expanded', 'true');
  box.hidden = false;
  box.innerHTML = '<span class="muted small">Membaca…</span>';
  S.char = pl;
  if (S.fx) S.fx.charChanged().catch(e => console.warn(e));
  if (S.suara) S.suara.charChanged();
  const ch = key && S.roster.chars.find(c => c.key === key);
  const dir = ch ? workDir(key) + `rom/player/${pl}/` : `nativeWii/rom/player/${pl}/`, f = n => dir + pl + n;
  S.charDir = dir;
  const groups = ch ? [['Model', 'model'], ['Senjata', 'weapons'], ['Close-up cutscene', 'closeup'], ['File kostum lain', 'player']].map(([t, g]) =>
    [t, characterSources(S.game, ch.base, ch.costume).filter(s => s.group === g).map(s => workDir(key) + s.rel)]) : [
    ['Kostum 1', [f('_model.arc')]], ['Kostum 2', [f('_model_2p.arc')]],
    ['Senjata kostum 1', [0, 1, 2, 3, 4, 5, 6].map(k => f(`_wep0${k}.arc`))],
    ['Senjata kostum 2', [0, 1, 2, 3, 4, 5, 6].map(k => f(`_wep0${k}_2p.arc`))],
    ['Senjata bawaan', [f('_def.arc')]],
    ['Close-up cutscene', [f('_ev_face.arc'), f('_ev_hand.arc'), f('_ev_face_2p.arc'), f('_ev_hand_2p.arc')]],
    [SKILL_TITLE, skillPaths(pl)],
  ];
  try {
    await heads(groups.flatMap(g => g[1]));
  } catch (e) { box.innerHTML = `<span class="msg err">${esc(e.message)}</span>`; return; }
  box.innerHTML = '';
  const offered = new Set();
  for (const [title, paths] of groups) {
    const items = title === SKILL_TITLE ? skillModels(pl, S.heads, offered) : [];
    if (title !== SKILL_TITLE) for (const p of paths) for (const [name, type] of S.heads.get(p) || []) if (type === TYPES.RMD) { items.push([p, name]); offered.add(name); }
    if (!items.length) continue;
    const h = document.createElement('div');
    h.className = 'grp'; h.textContent = title;
    box.appendChild(h);
    for (const [p, name] of items) {
      const b = document.createElement('button');
      b.type = 'button'; b.dataset.path = p; b.dataset.rmd = name;
      const file = p.split('/').pop().replace(pl, '').replace('.arc', '').replace(/^_/, '');
      const plain = skillName(name);
      b.innerHTML = `<span>${plain ? `${esc(plain)} <span class="muted xs">${esc(short(name))}</span>` : esc(short(name))}</span><span class="muted xs">${esc(file)}</span>`;
      b.onclick = () => openModel(p, name);
      box.appendChild(b);
    }
  }
  markEdited();
  refreshWeaponTab();
}

function markEdited() {
  document.querySelectorAll('.models button[data-path]').forEach(b => {
    b.classList.toggle('on', !!S.view && S.view.path === b.dataset.path && S.view.rmd === b.dataset.rmd);
    const e = b.querySelector('.e');
    if (S.edits.has(b.dataset.path) && !e) b.firstChild.insertAdjacentHTML('beforeend', ' <span class="e" title="diubah" aria-label="diubah">●</span>');
    if (!S.edits.has(b.dataset.path) && e) e.remove();
  });
}

// ------------------------------------------------------------------------------------------------ viewer
function setPlaying(on) {
  S.viewer.playing = on;
  $('playBtn').innerHTML = icon(on ? 'pause' : 'play');
  $('playBtn').setAttribute('aria-label', (on ? 'Jeda' : 'Putar') + ' (Spasi)');
}
function initViewer() {
  S.viewer = new Viewer($('canvas'));
  S.viewer.onFrame = f => { $('frameSlider').value = Math.floor(f); };
  $('playBtn').onclick = () => setPlaying(!S.viewer.playing);
  $('frameSlider').oninput = e => { setPlaying(false); S.viewer.poseAt(+e.target.value); };
  $('bonesChk').onchange = e => S.viewer.setBones(e.target.checked);
  $('debugSel').onchange = e => S.viewer.setDebug(+e.target.value);
  $('fitBtn').onclick = () => S.viewer.fit();
  $('motionSel').onchange = () => selectMotion($('motionSel').value);
  $('wepSel').onchange = () => showWeapons($('wepSel').value);
  // a click (not a drag) on the model picks a region for the recolour
  let down = null;
  $('canvas').addEventListener('pointerdown', e => { down = [e.clientX, e.clientY, Date.now()]; });
  $('canvas').addEventListener('pointerup', e => {
    if (!down) return;
    const [x, y, t] = down; down = null;
    if (Math.hypot(e.clientX - x, e.clientY - y) < 6 && Date.now() - t < 500) {
      if (S.m3d && S.m3d.pick(e.clientX, e.clientY)) return;                    // a tool of the Model 3D panel is open
      if (!$('tab-anim').hidden && S.anim) S.anim.pick(e.clientX, e.clientY);    // the Gerakan panel picks joints
      else onPick(e.clientX, e.clientY);
    }
  });
}

/** the character a player file belongs to is the open one: its pictures, motions, sounds. (Another list may have been unfolded since.) */
function charOf(path) {
  const at = /^(.+\/rom\/player\/(pl\d{3})\/)/.exec(path);
  if (!at) return;
  S.charDir = at[1];
  if (S.char === at[2]) return;
  S.char = at[2];
  if (S.fx) S.fx.charChanged().catch(e => console.warn(e));
  if (S.suara) S.suara.charChanged();
}

async function openModel(path, rmdName, { keepTab = false } = {}) {
  const done = busy('Membuka ' + short(rmdName) + '…');
  try {
    charOf(path);
    const arc = await getArc(path);
    const m = arc.get(rmdName, TYPES.RMD);
    const model = parseRmd(m.data);
    const { refs, texMap } = await modelTextures(path, rmdName, model);
    S.view = { path, rmd: rmdName, model, refs, stamp: await textureStamp(refs) };
    S.viewer.setModel(model, texMap);
    await loadWeaponChoices(path, model);
    $('viewMsg').hidden = true;
    $('modelLabel').textContent = short(rmdName);
    $('modelLabel').title = `${short(rmdName)} · ${path.split('/').pop()}`;
    S.tex = null; $('texEdit').hidden = true;
    renderTexList();
    await loadMotions(model);
    markEdited();
    if (S.m3d) S.m3d.modelOpened();
    if (PHONE.matches && !keepTab) { showTab('tex'); setSheet('half'); }
  } catch (e) {
    console.error(e);
    $('viewMsg').hidden = false; $('viewMsg').querySelector('span').textContent = 'Gagal membuka model: ' + e.message;
  } finally { done(); }
}

/** the open model's textures as they are now, as numbers: the same list later = no texture changed */
async function textureStamp(refs) {
  const sum = d => { let h = 0x811c9dc5; for (let i = 0; i < d.length; i++) h = Math.imul(h ^ d[i], 0x01000193); return h; };
  const arcs = new Map(), out = [];
  for (const r of refs) {
    if (r.path && !arcs.has(r.path)) arcs.set(r.path, await getArc(r.path));
    for (const type of [TYPES.TEX, TYPES.PLT]) { const m = r.path && arcs.get(r.path).get(r.full, type); out.push(m ? sum(m.raw || m._data) : 0); }
  }
  return out;
}
/**
 * The open model changed only in the shape of its parts (Ringankan, Edit bentuk, Kuas bobot): shown without opening it
 * again, so the camera, the motion and the weapons stay. false = it changed more than that: openModel() is needed.
 */
async function refreshShapes() {
  const v = S.view, m = (await getArc(v.path)).get(v.rmd, TYPES.RMD), now = await textureStamp(v.refs);
  if (!m || !v.stamp || now.length !== v.stamp.length || now.some((x, i) => x !== v.stamp[i])) return false;
  const model = parseRmd(m.data);
  if (!S.viewer.updateModel(model)) return false;
  v.model = model;
  if (S.tex) { S.tex.islands.clear(); S.tex.pickMesh = null; }
  markEdited();
  if (S.m3d) S.m3d.modelOpened();
  return true;
}

/** every texture a model's materials name, resolved like the game does (by path, this ARC first) and decoded */
async function modelTextures(path, rmdName, model) {
  const refs = [];
  const names = new Set([...model.textures, ...model.materials.flatMap(x => x.layers.map(l => l.tex))]);
  for (const nm of names) {
    const full = model.wrapper.texPaths.find(p => short(p) === nm) || rmdName.slice(0, rmdName.lastIndexOf('\\') + 1) + nm;
    const found = await findMember(full, TYPES.TEX, path);
    refs.push({ name: nm, full, path: found ? found.path : null });
  }
  const texMap = new Map();
  for (const r of refs) {
    if (!r.path) continue;
    const t = await viewTexture(r);
    if (t) { texMap.set(r.name, t); r.info = t.info; }
  }
  return { refs, texMap };
}

// ------------------------------------------------------------------------------------------------ weapons in hand
async function loadWeaponChoices(path, model) {
  const sel = $('wepSel');
  sel.innerHTML = '<option value="">Tanpa senjata</option>';
  sel.disabled = true;
  $('wepInfo').textContent = '';
  if (!S.char || !/_model(_2p)?\.arc$/.test(path) || !model.bones.some(b => /^wep_j\d+$/i.test(b.name))) return;
  const pl = S.char, c2 = path.endsWith('_model_2p.arc'), dir = S.charDir || `nativeWii/rom/player/${pl}/`;
  await heads([0, 1, 2, 3, 4, 5, 6].map(k => `${dir}${pl}_wep0${k}${c2 ? '_2p' : ''}.arc`).concat([path]));
  const hasWeapons = p => (S.heads.get(p) || []).some(([n, t]) => t === TYPES.RMD && /^wp/i.test(short(n)));
  // single-costume characters keep their weapons in the model ARC itself
  if (hasWeapons(path)) sel.insertAdjacentHTML('beforeend', `<option value="${path}">Senjata di file model</option>`);
  for (let k = 0; k <= 6; k++) {
    const p = `${dir}${pl}_wep0${k}${c2 ? '_2p' : ''}.arc`;
    if (S.game.has(p) && hasWeapons(p)) sel.insertAdjacentHTML('beforeend', `<option value="${p}">Senjata set ${k}</option>`);
  }
  if (S.game.has(dir + pl + '_def.arc')) sel.insertAdjacentHTML('beforeend', `<option value="${dir}${pl}_def.arc">Senjata bawaan (def)</option>`);
  sel.disabled = false;
  // set 0 when there is one; the model ARC's own weapons for the single-costume characters
  const set = [...sel.options].find(o => /_wep0\d/.test(o.value));
  sel.value = set ? set.value : sel.options[1] ? sel.options[1].value : '';
  await showWeapons(sel.value);
}

async function showWeapons(arcPath) {
  S.viewer.removeAttachments();
  $('wepInfo').textContent = '';
  if (!arcPath || !S.view) return;
  const arc = await getArc(arcPath);
  const models = [];
  for (const m of arc.members.filter(x => x.type === TYPES.RMD)) {
    if (arcPath.endsWith('_def.arc') && !/^wp\d{3}_2\d/.test(m.short)) continue;   // the default weapons wpNNN_2x
    if (!/^wp/i.test(m.short)) continue;                                              // the body itself
    const model = parseRmd(m.data);
    models.push({ name: m.short, model, rmd: m.name });
  }
  const { plan, skipped } = weaponPlan(S.view.model, models);
  const loaded = new Map();
  for (const p of plan) {
    if (!loaded.has(p.rmd)) loaded.set(p.rmd, (await modelTextures(arcPath, p.rmd, p.model)).texMap);
    S.viewer.addAttachment(p.model, loaded.get(p.rmd), p.attach, p.name);
  }
  S.weaponPlan = { plan, skipped };
  const byModel = new Map();
  for (const p of plan) byModel.set(p.name, [...(byModel.get(p.name) || []), p.where]);
  $('wepInfo').textContent = [...byModel].map(([n, w]) => `${n} → ${w.join(', ')}`).concat(skipped.map(x => `${x.name}: ${x.why}`)).join(' · ');
}

/** a texture for the 3D view: level 0, or a smaller mip on phones */
async function viewTexture(ref) {
  const arc = await getArc(ref.path), m = arc.get(ref.full, TYPES.TEX);
  if (!m) return null;
  const t = parseTex(m.data), p = arc.get(ref.full, TYPES.PLT);
  let k = 0;
  while (k + 1 < t.levels.length && Math.max(t.levels[k].w, t.levels[k].h) > MAX_VIEW && t.levels[k + 1].size) k++;
  const r = texRGBA(m.data, p && p.data, k);          // palette textures with their PLT
  return { rgba: r.rgba, w: r.w, h: r.h, info: t };
}

// ------------------------------------------------------------------------------------------------ motions
async function loadMotions(model) {
  const sel = $('motionSel');
  sel.innerHTML = '<option value="">Pose diam</option>';
  S.motions = [];
  S.viewer.setMotion(null); setPlaying(false);
  const rooted = model.wrapper.joints >= 10 && model.wrapper.records.some(r => r.joint === 0 && r.parent === 0xFF);
  const enemy = !!S.view && S.view.path.includes('/rom/enemy/');
  // a soldier from rom/enemy: its motions are in the same ARC (motion emEE, emdamage)
  const em = enemy && /^em(\d\d)\d\d_/.exec(short(S.view.rmd));
  if (em && rooted) {
    const arc = await getArc(S.view.path);
    for (const m of arc.members) if (m.type === TYPES.LMT && (m.short === 'em' + em[1] || /^emdamage/.test(m.short))) S.motions.push({ path: S.view.path, name: m.name, data: m.data });
    sel.disabled = !S.motions.length;
    let first = null;
    S.motions.forEach((mo, k) => {
      const g = document.createElement('optgroup');
      g.label = /^emdamage/.test(short(mo.name)) ? `Terkena serangan · ${short(mo.name)}` : `Prajurit · ${short(mo.name)}`;
      for (const m of listMotions(mo.data)) { const o = document.createElement('option'); o.value = k + ':' + m.index; o.textContent = motionLabel(short(mo.name), short(mo.name), m); g.appendChild(o); if (!first) first = o.value; }
      sel.appendChild(g);
    });
    if (first) { sel.value = first; selectMotion(first); }
    return;
  }
  // a model of a skill (skillmodels.js): the motions beside it, never the character's
  if (S.char && S.view && skillPaths(S.char).includes(S.view.path)) {
    for (const m of skillMotions(await getArc(S.view.path), S.view.rmd)) S.motions.push({ path: S.view.path, name: m.name, data: m.data });
    sel.disabled = !S.motions.length;
    S.motions.forEach((mo, k) => {
      const g = document.createElement('optgroup');
      g.label = short(mo.name);
      for (const m of listMotions(mo.data)) { const o = document.createElement('option'); o.value = k + ':' + m.index; o.textContent = `Gerakan ${m.index}`; g.appendChild(o); }
      sel.appendChild(g);
    });
    return;
  }
  if (!S.char || !rooted || enemy) { sel.disabled = true; return; }
  sel.disabled = false;
  const pl = S.char, dir = `nativeWii/rom/player/${pl}/`;
  const files = await heads([dir + pl + '_def.arc', dir + pl + '.arc', dir + pl + '_id.arc']);
  const seen = new Set();
  for (const p of files) for (const [name, type] of S.heads.get(p)) {
    if (type !== TYPES.LMT || seen.has(name) || !(short(name).startsWith(pl) || /^pldamage/.test(short(name)))) continue;
    seen.add(name);
    S.motions.push({ path: p, name });
  }
  // the battle set (plNNN, its motion 0 is the standing idle) first, then plNNN_pl (character screens), the rest
  const rank = n => (short(n) === pl ? 0 : short(n).endsWith('_pl') ? 1 : /^pldamage/.test(short(n)) ? 3 : 2);
  S.motions.sort((a, b) => rank(a.name) - rank(b.name));
  let first = null;
  for (let k = 0; k < S.motions.length; k++) {
    const mo = S.motions[k], arc = await getArc(mo.path), d = arc.get(mo.name, TYPES.LMT).data;
    mo.data = d;
    const list = listMotions(d);
    sel.insertAdjacentHTML('beforeend', motionOptions(short(mo.name), pl, list, m => k + ':' + m.index, esc));
    if (!first && list.length) first = k + ':' + list[0].index;
  }
  if (first) { sel.value = first; selectMotion(first); }
}

function selectMotion(v) {
  if (!v) { S.viewer.setMotion(null); $('frameSlider').max = 1; if (S.anim) S.anim.motionSelected(-1, -1); return; }
  const [k, idx] = v.split(':').map(Number), mo = S.motions[k];
  const m = listMotions(mo.data).find(x => x.index === idx);
  const motion = readMotion(mo.data, m);
  S.viewer.setMotion(motion);
  $('frameSlider').max = Math.max(1, motion.frames - 1); $('frameSlider').value = 0;
  setPlaying(!matchMedia('(prefers-reduced-motion: reduce)').matches);
  if (S.anim) S.anim.motionSelected(k, idx);
}

// ------------------------------------------------------------------------------------------------ textures
function renderTexList() {
  const box = $('texList');
  box.innerHTML = '';
  if (!S.view) return;
  for (const r of S.view.refs) {
    const b = document.createElement('button');
    b.type = 'button'; b.className = 'tex-item' + (S.tex && S.tex.ref === r ? ' on' : '');
    const t = S.viewer.textures.get(r.name);
    if (t) b.appendChild(thumbCanvas(t.image.data, t.image.width, t.image.height));
    const edited = r.path && S.notes.get(r.path) && S.notes.get(r.path).has(r.full + ':' + TYPES.TEX);
    b.insertAdjacentHTML('beforeend', `<span>${esc(r.name)}${edited ? ' <span class="e" aria-label="diubah">●</span>' : ''}</span>` +
      (r.path ? '' : '<span class="muted">tidak ditemukan</span>'));
    b.disabled = !r.path;
    b.onclick = () => selectTex(r);
    box.appendChild(b);
  }
}

const FMT = ['I4', 'I8', 'IA4', 'IA8', 'RGB565', 'RGB5A3', 'RGBA8', '', 'C4', 'C8', 'C14X2', '', '', '', 'CMPR'];
async function selectTex(ref) {
  const done = busy('Membaca tekstur…');
  try {
    const arc = await getArc(ref.path), m = arc.get(ref.full, TYPES.TEX), t = parseTex(m.data), L = t.levels[0], p = arc.get(ref.full, TYPES.PLT);
    const orig = texRGBA(m.data, p && p.data).rgba;
    S.tex = { ref, member: m, info: t, w: L.w, h: L.h, orig, islands: new Set(), pickMesh: null, pickColour: null, mask: null };
    $('texEdit').hidden = false;
    $('texName').textContent = ref.name;
    $('texInfo').textContent = `${L.w}×${L.h} ${FMT[t.fmt]} · ${t.mips} mip · ${ref.path.split('/').pop()}`;
    resetSliders();
    regionChanged();
    fillSizes();
    renderTexList();
    S.viewer.highlight(meshesUsing(ref.name));
    setTimeout(() => S.viewer.highlight(null), 900);
  } catch (e) { toastErr(e, 'Gagal membaca tekstur'); } finally { done(); }
}

function meshesUsing(name) { return S.viewer.meshes.filter(m => m.userData.layers.some(l => l.tex === name)); }

function resetSliders() {
  for (const [id, v] of [['hue', 0], ['sat', 100], ['val', 100]]) $(id).value = v;
  $('colorize').checked = false;
  updateOutputs();
}
function updateOutputs() {
  $('hueOut').textContent = $('hue').value + '°'; $('satOut').textContent = $('sat').value + '%';
  $('valOut').textContent = $('val').value + '%'; $('tolOut').textContent = $('tol').value + '°';
}

function regionChanged() {
  const mode = $('regionSel').value, T = S.tex;
  $('tolRow').hidden = mode !== 'colour';
  const hint = $('pickHint');
  hint.hidden = mode === 'all' || !T || $('tab-tex').hidden;
  hint.textContent = { mat: 'Klik bagian model', island: 'Klik bagian model (klik lagi untuk melepas)', colour: 'Klik warna di model' }[mode] || '';
  $('splitBtn').innerHTML = icon('scissors') + (mode === 'island' ? 'Pisahkan pulau UV' : 'Pisahkan bagian');
  if (T) { T.islands.clear(); T.pickMesh = null; T.pickColour = null; }
  updateMask();
}

/** the region mask of the selected texture (null = whole texture) */
function updateMask() {
  const T = S.tex;
  if (!T) return;
  const mode = $('regionSel').value, w = T.w, h = T.h;
  let mask = null, info = 'Seluruh tekstur.';
  const meshes = meshesUsing(T.ref.name);
  if (mode === 'mat') {
    if (T.pickMesh) {
      mask = dilate(rasterUV(new Uint8Array(w * h), w, h, uvTris(T.pickMesh.userData.object.geometry)), w, h, 2);
      info = 'Material: ' + T.pickMesh.userData.material.name;
    } else { mask = new Uint8Array(w * h); info = 'Belum ada bagian yang dipilih.'; }
  } else if (mode === 'island') {
    mask = new Uint8Array(w * h);
    let n = 0;
    for (const m of meshes) {
      const g = m.userData.object.geometry;
      if (!g.uv) continue;
      const ids = m.userData.islands || (m.userData.islands = uvIslands(g.index, g.uvi));
      const mine = new Set([...T.islands].filter(k => k.startsWith(m.uuid + ':')).map(k => +k.split(':')[1]));
      if (mine.size) { rasterUV(mask, w, h, uvTris(g, ids, mine)); n += mine.size; }
    }
    mask = dilate(mask, w, h, 2);
    info = n ? `${n} pulau UV dipilih.` : 'Belum ada pulau yang dipilih.';
  } else if (mode === 'colour') {
    if (T.pickColour) {
      const used = new Uint8Array(w * h);
      for (const m of meshes) if (m.userData.object.geometry.uv) rasterUV(used, w, h, uvTris(m.userData.object.geometry));
      mask = dilate(colourMask(T.orig, w, h, T.pickColour, +$('tol').value, dilate(used, w, h, 2)), w, h, 1);
      info = `Warna rgb(${T.pickColour.join(', ')}).`;
    } else { mask = new Uint8Array(w * h); info = 'Belum ada warna yang dipilih.'; }
  }
  T.mask = mask;
  $('regionInfo').textContent = info;
  preview();
}

let previewQueued = false;
function preview() {
  if (previewQueued) return;
  previewQueued = true;
  requestAnimationFrame(() => {
    previewQueued = false;
    const T = S.tex;
    if (!T) return;
    T.work = recolour(T.orig, T.mask, params());
    showWork(T.work, T.w, T.h);
  });
}
function params() {
  return { hue: +$('hue').value, sat: $('sat').value / 100, val: $('val').value / 100, colorize: $('colorize').checked, colorHue: ((+$('hue').value % 360) + 360) % 360 };
}
/** show RGBA at the view's texture size (downscaled on phones) */
function showWork(rgba, w, h) {
  let img = rgba, cw = w, ch = h;
  while (Math.max(cw, ch) > MAX_VIEW) {
    const nw = cw >> 1, nh = ch >> 1, out = new Uint8Array(nw * nh * 4);
    for (let y = 0; y < nh; y++) for (let x = 0; x < nw; x++) for (let k = 0; k < 4; k++) {
      const o = (2 * y * cw + 2 * x) * 4 + k;
      out[(y * nw + x) * 4 + k] = (img[o] + img[o + 4] + img[o + cw * 4] + img[o + cw * 4 + 4] + 2) >> 2;
    }
    img = out; cw = nw; ch = nh;
  }
  S.viewer.updateTexture(S.tex.ref.name, img, cw, ch);
}

for (const id of ['hue', 'sat', 'val']) $(id).addEventListener('input', () => { updateOutputs(); preview(); });
$('colorize').onchange = preview;
$('tol').addEventListener('input', () => { updateOutputs(); updateMask(); });
$('regionSel').onchange = regionChanged;
$('resetBtn').onclick = () => { resetSliders(); if (S.tex) { S.tex.islands.clear(); S.tex.pickMesh = null; S.tex.pickColour = null; updateMask(); } };

function onPick(x, y) {
  const mode = $('regionSel').value;
  if (!S.view) return;
  const hit = S.viewer.pick(x, y);
  if (!hit) return;
  const mesh = hit.mesh, layers = mesh.userData.layers;
  let T = S.tex;
  if (!T || !layers.some(l => l.tex === T.ref.name)) {
    // the part uses another texture: select its colour texture first
    const nm = mesh.userData.baseTex || (layers[0] && layers[0].tex);
    const r = S.view.refs.find(q => q.name === nm && q.path);
    if (r) selectTex(r).then(() => { if ($('regionSel').value !== 'all') onPick(x, y); });
    return;
  }
  if (mode === 'all') return;
  if (mode === 'mat') T.pickMesh = mesh;
  else if (mode === 'island') {
    const g = mesh.userData.object.geometry;
    const ids = mesh.userData.islands || (mesh.userData.islands = uvIslands(g.index, g.uvi));
    const k = mesh.uuid + ':' + ids[hit.faceIndex];
    if (T.islands.has(k)) T.islands.delete(k); else T.islands.add(k);
    T.pickMesh = mesh;
  } else if (mode === 'colour' && hit.uv) {
    const u = ((hit.uv.x % 1) + 1) % 1, v = ((hit.uv.y % 1) + 1) % 1;
    const px = Math.min(T.w - 1, Math.floor(u * T.w)), py = Math.min(T.h - 1, Math.floor(v * T.h)), o = (py * T.w + px) * 4;
    T.pickColour = [T.orig[o], T.orig[o + 1], T.orig[o + 2]];
  }
  updateMask();
}

$('applyBtn').onclick = async () => {
  const T = S.tex;
  if (!T || !T.work) return;
  const note = `warna: hue ${$('hue').value}°, sat ${$('sat').value}%, terang ${$('val').value}%`;
  // a palette texture recoloured as a whole: its palette colours change, exactly (no re-quantising)
  const pal = [8, 9, 10].includes(T.info.fmt) && $('regionSel').value === 'all' && (await getArc(T.ref.path)).get(T.ref.full, TYPES.PLT);
  if (pal) await commitTexture(T.work, T.w, T.h, note + ' (palet)', { palette: recolourPalette(pal.data, img => recolour(img, null, params())) });
  else await commitTexture(T.work, T.w, T.h, note);
  resetSliders();
};

function afterEditToast(what) {
  toast(`${what} · masuk ke mod.`, { action: { label: 'Lihat', run: () => toggleDrawer(true) } });
}

/**
 * Put a new picture into the selected texture (and keep it for the HD pack). Palette textures (C4 / C8 / C14X2) keep
 * their format: opts.palette = new PLT bytes only (an exact recolour), else a new palette of the same size for the
 * picture and the levels re-indexed to it (the PLT member is written with the TEX). Others: retexture() (CMPR ...).
 */
async function commitTexture(rgba, w, h, note, opts = {}) {
  const T = S.tex, done = busy('Menyandikan tekstur (CMPR + mip)…');
  try {
    await nextFrame();
    await record(`${T.ref.name}: ${note}`, async () => {
      const arcNow = await getArc(T.ref.path), pltM = arcNow.get(T.ref.full, TYPES.PLT);
      const onLevel = (i, n) => busyText(`Menyandikan mip ${i + 1}/${n}…`);
      const o = Arc.parse(await S.game.read(T.ref.path)).get(T.ref.full, TYPES.TEX), ot = parseTex((o || T.member).data);   // an added texture has no original
      if ([8, 9, 10].includes(T.info.fmt) && pltM) {
        const r = opts.palette ? { tex: null, plt: opts.palette } : retexturePalette(T.member.data, pltM.data, rgba, w, h, onLevel);
        if (r.tex) await setMember(T.ref.path, T.ref.full, TYPES.TEX, r.tex, `${T.ref.name}: ${note}`);
        await setMember(T.ref.path, T.ref.full, TYPES.PLT, r.plt, `${T.ref.name} (palet): ${note}`);
        const a2 = await getArc(T.ref.path), shown = texRGBA(a2.get(T.ref.full, TYPES.TEX).data, r.plt);
        S.hd.set(T.ref.path + '|' + T.ref.full, { path: T.ref.path, member: T.ref.full, rgba: opts.palette ? shown.rgba : rgba, w: opts.palette ? shown.w : w, h: opts.palette ? shown.h : h, origW: ot.width, origH: ot.height, note, inMember: true });
      } else {
        const data = retexture(T.member.data, rgba, w, h, onLevel);
        S.hd.set(T.ref.path + '|' + T.ref.full, { path: T.ref.path, member: T.ref.full, rgba, w, h, origW: ot.width, origH: ot.height, note, inMember: true });
        await setMember(T.ref.path, T.ref.full, TYPES.TEX, data, `${T.ref.name}: ${note}`);
      }
    });
    if (S.onTextureEdited) S.onTextureEdited(T.ref.full, rgba, w, h);
    const arc = await getArc(T.ref.path);
    T.member = arc.get(T.ref.full, TYPES.TEX);
    T.info = parseTex(T.member.data);
    const L = T.info.levels[0];
    const pNow = arc.get(T.ref.full, TYPES.PLT);
    T.orig = texRGBA(T.member.data, pNow && pNow.data).rgba;
    T.w = L.w; T.h = L.h; T.work = null;
    showWork(T.orig, T.w, T.h);
    T.mask = T.mask && T.mask.length === w * h ? T.mask : null;
    renderTexList(); markEdited();
    $('texInfo').textContent = $('texInfo').textContent.replace(/^\d+×\d+/, `${L.w}×${L.h}`);
    afterEditToast(`${T.ref.name}: ${note}`);
  } catch (e) { toastErr(e, 'Gagal'); } finally { done(); }
}

$('texExport').onclick = async () => {
  const T = S.tex;
  if (!T) return;
  download(await rgbaToPngBlob(T.work || T.orig, T.w, T.h), T.ref.name + '.png', 'image/png');
  toast(T.ref.name + '.png diunduh.');
};
$('texImport').onchange = async e => {
  const f = e.target.files[0];
  e.target.value = '';
  const T = S.tex;
  if (!f || !T) return;
  try {
    let img = await fileToRgba(f);
    const pow2 = v => v >= 8 && v <= 1024 && (v & (v - 1)) === 0;
    if (img.w !== T.w || img.h !== T.h) {
      if (pow2(img.w) && pow2(img.h) && confirm(`Gambar ${img.w}×${img.h}, tekstur asli ${T.w}×${T.h}. Pakai ukuran baru?\n(Batal = diubah ke ${T.w}×${T.h})`)) { /* keep */ }
      else img = await fileToRgba(f, T.w, T.h);
    }
    await commitTexture(img.rgba, img.w, img.h, `impor ${f.name} (${img.w}×${img.h})`);
  } catch (err) { toastErr(err, 'Gambar tidak bisa dibaca'); }
};
$('texRevert').onclick = async () => {
  const T = S.tex;
  if (!T) return;
  const orig = Arc.parse(await S.game.read(T.ref.path)).get(T.ref.full, TYPES.TEX);
  if (!orig) return;
  await record(`${T.ref.name}: dikembalikan`, async () => {
    S.hd.delete(T.ref.path + '|' + T.ref.full);
    await setMember(T.ref.path, T.ref.full, TYPES.TEX, orig.data, '');
    await pruneEdits(T.ref.path);
  });
  renderEdits();
  await selectTex(T.ref);
  showWork(S.tex.orig, S.tex.w, S.tex.h);
  markEdited();
  toast(`${T.ref.name} dikembalikan.`);
};

// ------------------------------------------------------------------------------------------------ size and new textures
/** bytes of a texture with its mips (CMPR unless another format is kept) */
function texBytes(fmt, w, h, mips) { let n = 0; for (let i = 0; i < mips; i++) n += levelSize(fmt, Math.max(1, w >> i), Math.max(1, h >> i)); return n; }
function fillSizes() {
  const T = S.tex, sel = $('resSel');
  if (!T) return;
  const ratio = T.info.width / T.info.height, opts = [];
  // GX textures are at most 1024 x 1024: larger is impossible on a real Wii
  for (let w = 32; w <= 1024; w *= 2) { const h = Math.round(w / ratio); if (h >= 8 && h <= 1024 && (h & (h - 1)) === 0) opts.push([w, h]); }
  sel.innerHTML = opts.map(([w, h]) => `<option value="${w}x${h}"${w === T.w && h === T.h ? ' selected' : ''}>${w}×${h}</option>`).join('');
  sizeInfo();
}
function sizeInfo() {
  const T = S.tex;
  if (!T) return;
  const [w, h] = $('resSel').value.split('x').map(Number), fmt = [8, 9, 10].includes(T.info.fmt) ? 14 : T.info.fmt;
  const mips = Math.max(1, Math.min(T.info.mips, 1 + Math.floor(Math.log2(Math.min(w, h)))));
  const now = texBytes(T.info.fmt, T.info.width, T.info.height, T.info.mips), then = texBytes(fmt, w, h, mips);
  let total = 0;
  for (const r of S.view.refs) if (r.info) total += r.info.levels.reduce((n, L) => n + L.size, 0);
  total += then - now;
  $('resInfo').textContent = `${(then / 1024).toFixed(0)} KB dengan mip (sekarang ${(now / 1024).toFixed(0)} KB); semua tekstur model ini ±${(total / 1048576).toFixed(2)} MB.` +
    (then > now ? ' Wii asli punya memori terbatas: tekstur besar bisa membuat game kehabisan memori di stage ramai. Uji di Wii asli bila bisa.' : '');
}
$('resSel').onchange = sizeInfo;
$('resApply').onclick = async () => {
  const T = S.tex;
  if (!T) return;
  const [w, h] = $('resSel').value.split('x').map(Number);
  if (w === T.w && h === T.h) return;
  const c = document.createElement('canvas'), src = document.createElement('canvas');
  src.width = T.w; src.height = T.h;
  src.getContext('2d').putImageData(new ImageData(new Uint8ClampedArray(T.orig), T.w, T.h), 0, 0);
  c.width = w; c.height = h;
  const g = c.getContext('2d', { willReadFrequently: true });
  g.imageSmoothingQuality = 'high';
  g.drawImage(src, 0, 0, w, h);
  const d = g.getImageData(0, 0, w, h).data;
  await commitTexture(new Uint8Array(d.buffer), w, h, `ukuran ${T.w}×${T.h} → ${w}×${h}`);
  fillSizes();
};

/** the picked part (Material mode) or the picked UV islands (Pulau UV mode) get a material and a texture of their own */
$('splitBtn').onclick = async () => {
  const T = S.tex, mode = $('regionSel').value;
  if (!T || !T.pickMesh || !['mat', 'island'].includes(mode) || (mode === 'island' && !T.islands.size)) {
    toast('Pilih "Material yang dipilih" atau "Pulau UV", lalu klik bagian di model dulu.'); return;
  }
  const mesh = T.pickMesh, o = mesh.userData.object, size = +$('splitSize').value, fill = $('splitFill').checked;
  const islandIds = mode === 'island' ? [...T.islands].filter(k => k.startsWith(mesh.uuid + ':')).map(k => +k.split(':')[1]) : null;
  if (islandIds && !islandIds.length) { toast('Pulau yang dipilih ada di bagian lain: klik pulau di satu bagian saja.'); return; }
  const done = busy('Membuat tekstur sendiri untuk bagian ini…');
  try {
    const arc = await getArc(S.view.path), rm = arc.get(S.view.rmd, TYPES.RMD);
    const dir = S.view.rmd.slice(0, S.view.rmd.lastIndexOf('\\') + 1);
    let k = o.index, newTex;
    do { newTex = `${T.ref.name}_p${k++}`; } while (arc.get(dir + newTex, TYPES.TEX) || newTex.length > 40);
    let r;
    if (islandIds) {
      // the islands' triangles become a new object of the model, drawn with the new material
      const ids = mesh.userData.islands, g = o.geometry, tris = [];
      for (let t = 0; t < ids.length; t++) if (islandIds.includes(ids[t])) tris.push(g.triIndex ? g.triIndex[t] : t);
      r = splitIslands(rm.data, { objIndex: o.index, tris, layerTex: T.ref.name, newTex, newPath: dir + newTex, fillUV: fill });
    } else r = splitPart(rm.data, { objIndex: o.index, layerTex: T.ref.name, newTex, newPath: dir + newTex, fillUV: fill });
    // its first picture: the old texture (the part's UV box of it when the UVs are stretched)
    const [u0, v0, u1, v1] = fill ? r.uvBox : [0, 0, 1, 1], h = Math.max(8, Math.round(size * (fill ? 1 : T.h / T.w)));
    const img = new Uint8Array(size * h * 4);
    for (let y = 0; y < h; y++) for (let x = 0; x < size; x++) {
      const u = u0 + (x + 0.5) / size * (u1 - u0), v = v0 + (y + 0.5) / h * (v1 - v0);
      const sx = Math.min(T.w - 1, Math.floor((((u % 1) + 1) % 1) * T.w)), sy = Math.min(T.h - 1, Math.floor((((v % 1) + 1) % 1) * T.h));
      img.set(T.orig.subarray((sy * T.w + sx) * 4, (sy * T.w + sx) * 4 + 4), (y * size + x) * 4);
    }
    const mips = Math.max(1, Math.min(T.info.mips, 1 + Math.floor(Math.log2(Math.min(size, h)))));
    const tex = buildTex({ name: newTex, fmt: 14, width: size, height: h, mips, data: encodeMips(img, size, h, 14, mips) });
    const what = islandIds ? `${islandIds.length} pulau UV dari ${o.name}` : o.name;
    await record(`Tekstur sendiri: ${what} → ${newTex}`, async () => {
      // into the edited ARC: the model patched, the texture added after the old one
      let ea = S.edits.get(S.view.path);
      if (!ea) { ea = Arc.parse(await S.game.read(S.view.path)); S.edits.set(S.view.path, ea); }
      const was = cloneArc(ea);
      ea.get(S.view.rmd, TYPES.RMD).setData(r.data);
      const at = ea.find(T.ref.full, TYPES.TEX);
      ea.members.splice(at >= 0 ? at + 1 : ea.members.length, 0, new Member(dir + newTex, TYPES.TEX, 2, { data: tex }));
      const n = S.notes.get(S.view.path) || new Map();
      n.set(S.view.rmd + ':' + TYPES.RMD, `${what}: material ${r.material}`);
      n.set(dir + newTex + ':' + TYPES.TEX, `tekstur baru ${newTex} ${size}×${h}` + (fill ? ' (UV direntangkan)' : ''));
      S.notes.set(S.view.path, n);
      S.hd.set(S.view.path + '|' + dir + newTex, { path: S.view.path, member: dir + newTex, rgba: img, w: size, h, origW: size, origH: h, note: 'tekstur baru', added: true });
      follow(S, S.view.path, was, `${what}: material ${r.material}`);
    });
    renderEdits(); markEdited();
    await openModel(S.view.path, S.view.rmd, { keepTab: true });
    const ref = S.view.refs.find(x => x.name === newTex);
    if (ref) await selectTex(ref);
    $('splitInfo').textContent = `${what} sekarang memakai ${newTex} (${size}×${h}, material ${r.material}). Tekstur baru ikut sebagai member "add"; ` +
      'model yang punya salinan di ARC musuh/demo ikut mendapatkannya saat ekspor.';
    afterEditToast(`${what} → ${newTex}`);
  } catch (e) { toastErr(e, 'Tidak bisa dipisahkan'); } finally { done(); }
};

/** the picked part's UV layout (or every part using this texture) as a PNG, for painting the texture */
$('uvGuideBtn').onclick = async () => {
  const T = S.tex;
  if (!T) return;
  const meshes = T.pickMesh ? [T.pickMesh] : meshesUsing(T.ref.name);
  const c = document.createElement('canvas');
  c.width = T.w; c.height = T.h;
  const g = c.getContext('2d');
  g.strokeStyle = '#ffd34d'; g.lineWidth = Math.max(1, T.w / 512);
  for (const m of meshes) {
    const geo = m.userData.object.geometry;
    if (!geo.uv) continue;
    g.beginPath();
    for (let t = 0; t < geo.index.length; t += 3) {
      for (let k = 0; k <= 3; k++) {
        const v = geo.index[t + (k % 3)], x = (((geo.uv[v * 2] % 1) + 1) % 1) * T.w, y = (((geo.uv[v * 2 + 1] % 1) + 1) % 1) * T.h;
        if (k === 0) g.moveTo(x, y); else g.lineTo(x, y);
      }
    }
    g.stroke();
  }
  download(await new Promise(r => c.toBlob(r, 'image/png')), `${T.ref.name}_uv.png`, 'image/png');
};

// ------------------------------------------------------------------------------------------------ weapon swap
function refreshWeaponTab() {
  if (!S.char) return;
  const c = +$('wepCostume').value, slots = weaponSlots(S.game, S.char, S.charDir).filter(s => s.costume === c);
  for (const id of ['wepSrc', 'wepDst']) {
    const sel = $(id), keep = sel.value;
    sel.innerHTML = slots.map(s => `<option value="${s.path}">Set ${s.set} (${esc(s.path.split('/').pop())})</option>`).join('');
    if ([...sel.options].some(o => o.value === keep)) sel.value = keep;
  }
  if ($('wepSrc').value === $('wepDst').value && $('wepSrc').options.length > 1) $('wepSrc').selectedIndex = 1;
  $('wepReport').innerHTML = `<span class="muted">${esc(S.charName(S.char))}: ${slots.length} slot.</span>`;
}
$('wepCostume').onchange = refreshWeaponTab;
async function wepPlan() {
  const src = $('wepSrc').value, dst = $('wepDst').value;
  if (!src || !dst) return null;
  if (src === dst) { $('wepReport').innerHTML = '<span class="e">Pilih set dan slot yang berbeda.</span>'; return null; }
  const def = `nativeWii/rom/player/${S.char}/${S.char}_def.arc`;
  const dstOrig = Arc.parse(await S.game.read(dst));
  const plan = planSwap({ pl: S.char, srcArc: await getArc(src), dstArc: dstOrig, srcPath: src, dstPath: dst, defArc: S.game.has(def) ? await getArc(def) : null });
  $('wepReport').innerHTML = [
    ...plan.errors.map(e => `<div class="e">${esc(e)}</div>`),
    ...plan.mapping.map(([a, b]) => `<div>${esc(a)} → ${esc(b)}</div>`),
    ...plan.warnings.map(w => `<div class="w">⚠ ${esc(w)}</div>`),
  ].join('') || '<span class="muted">-</span>';
  return plan;
}
$('wepPreview').onclick = () => wepPlan();
$('wepApply').onclick = async () => {
  const plan = await wepPlan();
  if (!plan || !plan.arc) return;
  const dst = $('wepDst').value, src = $('wepSrc').value;
  const label = `Tukar senjata: ${src.split('/').pop()} → ${dst.split('/').pop()}`;
  await record(label, async () => {
    S.edits.set(dst, plan.arc);
    const n = new Map();
    for (const m of plan.arc.members) n.set(m.name + ':' + m.type, `tukar senjata: ${src.split('/').pop()} → ${dst.split('/').pop()}`);
    S.notes.set(dst, n);
    await pruneEdits(dst);
  });
  renderEdits(); markEdited();
  const first = plan.arc.members.find(m => m.type === TYPES.RMD);
  if (first) await openModel(dst, first.name, { keepTab: true });
  afterEditToast(label);
};

// ------------------------------------------------------------------------------------------------ the changes, everywhere
function renderEdits() {
  const files = changeRows(S), nFiles = files.length, nRows = files.reduce((n, f) => n + Math.max(1, f.rows.length), 0);
  for (const id of ['editCount', 'editCount2']) { $(id).hidden = !nFiles; $(id).textContent = nFiles; }
  $('changesCount').textContent = nRows;
  renderChangeList($('changesList'), S, revertChange);
  renderChangeList($('editList'), S, revertChange);
  renderHistory($('historyList'), hist);
  document.querySelectorAll('[data-undo]').forEach(b => { b.disabled = !hist.canUndo; });
  document.querySelectorAll('[data-redo]').forEach(b => { b.disabled = !hist.canRedo; });
  const H = hist.state;
  $('undoBtn').title = hist.canUndo ? 'Urungkan: ' + H.undo[H.undo.length - 1].label + ' (Ctrl+Z)' : 'Urungkan (Ctrl+Z)';
  $('redoBtn').title = hist.canRedo ? 'Ulangi: ' + H.redo[H.redo.length - 1].label + ' (Ctrl+Y)' : 'Ulangi (Ctrl+Y)';
  if (S.wizard) S.wizard.summaries();
}

// ------------------------------------------------------------------------------------------------ layout
function showTab(name) {
  document.querySelectorAll('#paneRight .tab').forEach(t => { const on = t.dataset.tab === name; t.classList.toggle('on', on); t.setAttribute('aria-selected', String(on)); });
  document.querySelectorAll('#paneRight .tabpane').forEach(p => { p.hidden = p.id !== 'tab-' + name; });
  if (name === 'wep') refreshWeaponTab();
  if (S.anim) { if (name === 'anim') S.anim.enter(); else S.anim.leave(); }
  if (S.fx) { if (name === 'fx') S.fx.enter(); else S.fx.leave(); }
  if (S.suara) { if (name === 'suara') S.suara.enter(); else S.suara.leave(); }
  if (S.m3d && name !== 'm3d') S.m3d.leave();
  $('pickHint').hidden = name !== 'tex' || !S.tex || $('regionSel').value === 'all';
}
document.querySelectorAll('#paneRight .tab').forEach(t => { t.onclick = () => { showTab(t.dataset.tab); if (PHONE.matches && $('paneRight').dataset.size === 'peek') setSheet('half'); }; });
function placeCharPane() {
  const pane = $('paneChars');
  if (PHONE.matches) { const h = pane.querySelector('.pane-head'); if (h) $('tab-chars').appendChild(h); $('tab-chars').appendChild($('charList')); if (!S.view) showTab('chars'); }
  else { pane.appendChild($('tab-chars').querySelector('.pane-head') || document.createElement('span')); pane.appendChild($('charList')); if ($('tab-chars').hidden === false) showTab('tex'); }
}
PHONE.addEventListener('change', placeCharPane);
const placeToolbar = () => { $('tbMore').open = !PHONE.matches; };
PHONE.addEventListener('change', placeToolbar);
placeToolbar();
window.addEventListener('beforeunload', e => { if (S.edits.size || S.hd.size || S.sounds.size || (S.roster && S.roster.chars.length)) { e.preventDefault(); e.returnValue = ''; } });

// ------------------------------------------------------------------------------------------------ views
function placeholder(id, iconName, title, text) {
  $(id).innerHTML = `<div class="empty">${icon(iconName, 'i xl')}<h2>${esc(title)}</h2><p class="small">${esc(text)}</p></div>`;
}
registerView('start', { needsGame: false });
registerView('chars', {
  enter: () => { if (S.viewer) S.viewer.setActive(true); },
  leave: () => { if (S.viewer) S.viewer.setActive(false); if (S.suara) S.suara.quiet(); },
  key: e => {
    if (e.key === ' ' && S.viewer && S.viewer.motion) { e.preventDefault(); setPlaying(!S.viewer.playing); }
    else if (e.key.toLowerCase() === 'f' && S.viewer) S.viewer.fit();
  },
});
registerView('mod', { enter: () => S.wizard && S.wizard.enter() });

initShell({ onUndo: undo, onRedo: redo, hasGame: () => !!S.game });
loadIcons();
// Tes di game (the Windows app only: window.SB3ULive)
S.live = initLivePreview({ S, histVersion: () => hist.state.version, busy, busyText });
S.allTex = initAllTex({ S, busy, busyText, getArc, setMember, pruneEdits, renderEdits, download, log, record, toast, toastErr, afterEditToast, registerView, go });
const openInChars = async (path, rmd) => { await go('chars'); await openModel(path, rmd); };
S.mapView = initMapView({ S, busy, busyText, registerView, go, toast, toastErr, openInChars });
S.menuView = initMenuView({ S, busy, busyText, registerView, getArc, toast, toastErr });
S.cutView = initCutsceneView({ S, busy, busyText, registerView, getArc, toast, toastErr, openInChars });
S.m3d = initModel3D({ S, busy, busyText, getArc, record, renderEdits, markEdited, openModel, refreshShapes, setSheet: size => { if (PHONE.matches) setSheet(size); }, toast, toastErr, download, afterEditToast });
S.fx = initEffects({ S, busy, getArc, heads, openDraft, saveDraft, toast, toastErr, afterEditToast, charName: S.charName, go });
S.sound = initSounds({ S, getArc, setMember, record, charName: S.charName });
S.suara = initSuara({ S, sounds: S.sound, toast, toastErr, afterEditToast, charName: S.charName });
S.anim = initAnim({ S, busy, getArc, heads, openDraft, saveDraft, fx: S.fx, toast, toastErr, afterEditToast, setPlaying, charName: S.charName, download });
// Karakter Baru: extra playable characters on a base's moveset (sb3umod draft 3)
async function openCharacterFile(ch, path, rmd) {
  await go('chars');
  renderChars();
  const div = document.querySelector(`#charList .char.roster[data-key="${ch.key}"]`);
  if (div && div.querySelector('.models').hidden) await toggleChar(BASES[ch.base].pl, div, { key: ch.key });
  await openModel(path, rmd);
  showTab('m3d');
  if (PHONE.matches) setSheet('half');
}
S.rosterView = initRosterView({ S, busy, busyText, getArc, heads, record, renderEdits, markEdited, pruneEdits, download, registerView, go,
  openCharacterFile, refreshChars: () => { if (S.game) { renderChars(); markEdited(); } } });
S.fileLabel = p => S.rosterView.fileLabel(p);
S.maker = initMaker({ S, busy, busyText, download, registerView, go });      // Buat Karakter (beta)
S.wizard = initModWizard({ S, busy, busyText, download, record, pruneEdits, histVersion: () => hist.state.version,
  captureChar: () => (S.view && S.viewer ? S.viewer.snapshot() : null),
  captureMap: () => (S.mapView.state.viewer && S.mapView.state.stage ? S.mapView.state.viewer.snapshot() : null),
  // from "Modelnya berat": that model with Ringankan open
  lighten: async (path, rmd) => {
    const pl = /\/player\/(pl\d{3})\//.exec(path);
    if (pl) S.char = pl[1];
    await openInChars(path, rmd);
    showTab('m3d');
    await S.m3d.openTool('light');
  },
  refreshAfterPackage: async () => { renderEdits(); markEdited(); if (S.view) await openModel(S.view.path, S.view.rmd, { keepTab: true }); } });
for (const [id, view] of [['menuView', 'menu'], ['cutView', 'cut']]) if (!$(id).children.length) {
  registerView(view, {});
  placeholder(id, view === 'menu' ? 'layout-template' : 'clapperboard', view === 'menu' ? 'Menu' : 'Cutscene', 'Segera hadir.');
}
renderEdits();

// test hook (Playwright)
window.__studio = { S, openGame, openModel, selectTex, showTab, toggleChar, go, hist, record, currentView, selectMotion, renderChars };
