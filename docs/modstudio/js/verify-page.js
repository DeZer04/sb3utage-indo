// The mod check page (verify.html). One step: a .sb3umod goes in and its structure is checked at once, without the game;
// the answer is one sentence. What a mod changes in the game's files needs those files: when a mod does, the page offers
// the player's own game as a second, optional step and checks the same mods again with it. A game that the browser may
// still read from the last visit is used without asking. The check itself: verify-run.js / verify.js.
import { DiscGame, HandleGame, ListGame } from './game.js';
import { esc, icon, kv, loadIcons } from './shell.js';
import { runVerify } from './verify-run.js';
import { answerOf, reportText } from './verify.js';

const $ = id => document.getElementById(id);
const S = { game: null, opening: 0, mods: [], busy: false };        // mods: {f, box, res, deep: checked with the game}
const say = (t, err = false) => { $('msg').textContent = t; $('msg').className = 'msg' + (err ? ' err' : ''); };
const HINT = $('gText').textContent;

// ------------------------------------------------------------------------------------------------ the mods
function addMods(files) {
  const list = [...files].filter(f => /\.(sb3umod|zip)$/i.test(f.name));
  if (!list.length) { say('Itu bukan file .sb3umod.', true); return; }
  say('');
  for (const f of list) {
    const box = document.createElement('article');
    box.className = 'result wait';
    box.innerHTML = `<h2>${icon('package')}<span>${esc(f.name)}</span></h2><div class="progress"><div class="bar"></div>Memeriksa…</div>`;
    $('results').prepend(box);
    S.mods.push({ f, box, res: null, deep: false });
  }
  next();
}
$('pickMod').onchange = e => { addMods(e.target.files); e.target.value = ''; };

/** the next check that is due: new mods first (structure only when no game is open), then the open ones with the game */
async function next() {
  if (S.busy) return;
  const m = S.mods.find(q => !q.res) || (S.game && S.mods.find(q => !q.deep && q.res.needGame));
  $('gameBox').hidden = !!S.game || !S.mods.some(q => q.res && q.res.needGame);
  if (!m) return;
  S.busy = true;
  const game = S.game;
  if (m.res) m.box.insertAdjacentHTML('beforeend', '<div class="progress"><div class="bar"></div>Membandingkan dengan game…</div>');
  try {
    m.res = await runVerify(new Uint8Array(await m.f.arrayBuffer()), game);
    m.deep = !!game;
    show(m);
  } catch (e) {
    m.res = m.res || { needGame: false }; m.deep = true;
    m.box.className = 'result wait';
    m.box.innerHTML = `<h2>${icon('circle-x')}<span>${esc(m.f.name)} tidak bisa diperiksa: ${esc(e.message || e)}</span></h2>`;
  }
  S.busy = false;
  next();
}
const ICON = { crash: 'circle-x', risk: 'triangle-alert', ok: 'circle-check' };
function show({ box, res, f }) {
  const a = answerOf(res), text = reportText(res);
  box.className = 'result ' + a.level;
  box.innerHTML = `<h2>${icon(ICON[a.level])}<span><b>${esc(a.title)}.</b> ${esc(a.text)}</span></h2>
    ${a.list.length ? `<ul class="todo">${a.list.map(q => `<li><b>${esc(q.what)}</b> ${esc(q.todo)}</li>`).join('')}${a.more ? `<li>Dan ${a.more} hal lain, lihat rincian.</li>` : ''}</ul>` : ''}
    <p class="who">${esc(res.name || f.name)} ${esc(res.version)}</p>
    <div class="row"><button class="btn quiet sm" type="button" data-copy>Salin laporan</button></div>
    <details><summary>Rincian teknis</summary><pre>${esc(text)}</pre></details>`;
  const b = box.querySelector('[data-copy]');
  b.onclick = async () => {
    try { await navigator.clipboard.writeText(text); b.textContent = 'Disalin'; setTimeout(() => { b.textContent = 'Salin laporan'; }, 2500); } catch {
      const d = box.querySelector('details');       // no clipboard here: the text, selected, to copy by hand
      d.open = true;
      getSelection().selectAllChildren(d.querySelector('pre'));
      say('Teks laporan sudah dipilih: tekan Ctrl+C.');
    }
  };
}

// ------------------------------------------------------------------------------------------------ the game (optional)
async function openGame(make, label, handle = null) {
  const turn = ++S.opening;
  $('gText').textContent = `Membuka ${label}…`;
  say('');
  try {
    const g = await make();
    if (turn !== S.opening) { if (g.close) g.close(); return; }
    if (!g.has('nativeWii/rom/player/pl000/pl000_model.arc') || (g.disc && g.disc.id && !/^S3HJ08/.test(g.disc.id))) throw new Error('Itu bukan Sengoku BASARA 3 Utage.');
    if (g.original === false) throw new Error('Game itu sudah dipatch. Pilih yang asli Jepang.');
    S.game = g;
    if (handle) kv.set('lastHandle', { handle, name: handle.name, kind: handle.kind });
    next();
  } catch (e) {
    if (turn !== S.opening) return;
    $('gText').textContent = HINT;
    say(e.message || String(e), true);
  }
}
const fsa = { file: typeof window.showOpenFilePicker === 'function', dir: typeof window.showDirectoryPicker === 'function' };
async function openHandle(h) {
  if (h.kind === 'directory') return openGame(() => HandleGame.open(h), h.name, h);
  const f = await h.getFile();
  return openGame(() => DiscGame.open(f), f.name, h);
}
$('pickDisc').onchange = e => { const f = e.target.files[0]; if (f) openGame(() => DiscGame.open(f), f.name); e.target.value = ''; };
$('discLabel').addEventListener('click', async e => {
  if (!fsa.file) return;                               // the plain file button (phones, Firefox)
  e.preventDefault();
  let hs;
  try { hs = await window.showOpenFilePicker({ id: 'sb3u-disc', types: [{ description: 'Disc Wii', accept: { 'application/octet-stream': ['.rvz', '.iso', '.wia'] } }] }); } catch { return; }
  openHandle(hs[0]);
});
$('pickFolder').onclick = async () => {
  if (!fsa.dir) { $('pickFolderList').click(); return; }
  let h;
  try { h = await window.showDirectoryPicker({ id: 'sb3u-files', mode: 'read' }); } catch { return; }
  openHandle(h);
};
$('pickFolderList').onchange = e => { const fs = e.target.files; if (fs && fs.length) openGame(async () => ListGame.open(fs), 'folder'); };
// the game of the last visit (the studio's too): opened by itself when the browser still allows it, else one button
kv.get('lastHandle').then(async last => {
  if (!last || !last.handle || typeof last.handle.queryPermission !== 'function') return;
  const allowed = async ask => (await last.handle[ask]({ mode: 'read' })) === 'granted';
  try { if (await allowed('queryPermission')) { await openHandle(last.handle); if (S.game) return; } } catch { /* moved or deleted */ }
  say('');
  $('reopenName').textContent = last.name;
  $('reopenBtn').hidden = false;
  $('discLabel').classList.replace('primary', 'ghost');
  $('reopenBtn').onclick = async () => { try { if (await allowed('requestPermission')) await openHandle(last.handle); } catch (e) { say('Tidak bisa dibuka: ' + e.message, true); } };
});

// ------------------------------------------------------------------------------------------------ drag and drop
for (const t of ['dragover', 'dragleave', 'drop']) document.addEventListener(t, async e => {
  e.preventDefault();
  $('modBox').classList.toggle('over', t === 'dragover');
  if (t !== 'drop') return;
  const files = [...e.dataTransfer.files], it = e.dataTransfer.items && e.dataTransfer.items[0];
  if (files.some(f => /\.sb3umod$/i.test(f.name))) { addMods(files); return; }
  const h = it && it.getAsFileSystemHandle ? await it.getAsFileSystemHandle() : null;
  if (h && (h.kind === 'directory' || /\.(rvz|iso|wia)$/i.test(h.name))) { openHandle(h); return; }
  if (files[0] && /\.(rvz|iso|wia)$/i.test(files[0].name)) openGame(() => DiscGame.open(files[0]), files[0].name);
  else addMods(files);
});
loadIcons();
// the browser test hands the page its game and mods (tools/modstudio/verify_page_test.mjs)
window.__verify = { setGame(g) { S.game = g; next(); }, addMods };
