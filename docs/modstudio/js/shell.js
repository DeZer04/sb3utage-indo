// The studio's app shell: views and navigation, the status bar (progress and errors), toasts, the (i) tips, the help
// sheet and keyboard shortcuts, light/dark theme, the Perubahan drawer, phone bottom sheets, and a small key-value store
// in IndexedDB (the last game file / folder handle, so the studio can offer "Buka lagi").
const $ = id => document.getElementById(id);
export const esc = s => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
export const icon = (name, cls = 'i') => `<svg class="${cls}" aria-hidden="true"><use href="#${name}"/></svg>`;
export const REDUCED_MOTION = matchMedia('(prefers-reduced-motion: reduce)');

const VIEWS = ['chars', 'map', 'alltex', 'menu', 'cut', 'mod', 'roster', 'maker'];
const shell = { views: new Map(), current: 'start', hasGame: () => false, onUndo: null, onRedo: null };

// ------------------------------------------------------------------------------------------------ icons
export async function loadIcons() {
  try {
    const r = await fetch(new URL('../vendor/lucide-0.460.0/sprite.svg', import.meta.url));
    $('icons').innerHTML = await r.text();
  } catch { /* the labels still say everything */ }
}

// ------------------------------------------------------------------------------------------------ views
/** hooks: { enter(), leave(), needsGame = true } */
export function registerView(name, hooks) { shell.views.set(name, { needsGame: true, ...hooks }); }
export function currentView() { return shell.current; }
export async function go(name, { quiet = false } = {}) {
  let h = shell.views.get(name) || {};
  if (name !== 'start' && h.needsGame !== false && !shell.hasGame()) { if (!quiet) toast('Buka file game dulu.', { tag: 'need-game' }); name = 'start'; h = shell.views.get(name) || {}; }
  if (name === shell.current && name !== 'start') { if (h.enter) await h.enter(); return; }
  const prev = shell.views.get(shell.current);
  if (prev && prev.leave) prev.leave();
  shell.current = name;
  document.querySelectorAll('main > .view').forEach(v => { v.hidden = v.dataset.view !== name; });
  document.querySelectorAll('.nav[data-view]').forEach(b => { if (b.dataset.view === name) b.setAttribute('aria-current', 'page'); else b.removeAttribute('aria-current'); });
  document.body.dataset.view = name;
  if (h.enter) await h.enter();
}
export function setHasGame(f) { shell.hasGame = f; }

// ------------------------------------------------------------------------------------------------ status, busy, toasts
let busyN = 0;
/** a blocking task: the status bar shows it, the views are veiled; returns done() */
export function busy(text) {
  busyN++;
  $('busy').hidden = false; $('veil').hidden = false;
  busyText(text);
  return () => { if (--busyN <= 0) { busyN = 0; $('busy').hidden = true; $('veil').hidden = true; $('startProgress').hidden = true; } };
}
export function busyText(t) {
  $('busyText').textContent = t; $('veilText').textContent = t;
  if (shell.current === 'start') { $('startProgress').hidden = false; $('startProgressText').textContent = t; }
}
export function status(text, kind = '') { const m = $('sbMsg'); m.textContent = text; m.className = 'sb-msg ' + kind; m.title = text; }

/** toast(text, { kind: '' | 'err', action: { label, run }, ms }) */
export function toast(text, { kind = '', action = null, ms = kind === 'err' ? 9000 : 4500, tag = '' } = {}) {
  for (const old of $('toasts').children) if (old.dataset.text === text) old.remove();     // no doubles
  const t = document.createElement('div');
  t.dataset.text = text; t.dataset.tag = tag;
  t.className = 'toast ' + kind;
  t.setAttribute('role', kind === 'err' ? 'alert' : 'status');
  t.innerHTML = `${icon(kind === 'err' ? 'triangle-alert' : 'circle-check')}<span class="grow"></span>`;
  t.querySelector('.grow').textContent = text;
  if (action) {
    const b = document.createElement('button');
    b.type = 'button'; b.textContent = action.label;
    b.onclick = () => { t.remove(); action.run(); };
    t.appendChild(b);
  }
  const x = document.createElement('button');
  x.type = 'button'; x.setAttribute('aria-label', 'Tutup'); x.innerHTML = icon('x');
  x.onclick = () => t.remove();
  t.appendChild(x);
  $('toasts').appendChild(t);
  while ($('toasts').children.length > 3) $('toasts').firstChild.remove();
  setTimeout(() => t.remove(), ms);
  if (kind === 'err') status(text, 'err');
}
/** drop the toasts of one kind (e.g. "open a game first" once a game is open) */
export function clearToasts(tag) { for (const t of [...$('toasts').children]) if (t.dataset.tag === tag) t.remove(); }
export const toastErr = (e, prefix = '') => { const m = (prefix ? prefix + ': ' : '') + (e && e.message ? e.message : String(e)); console.error(e); toast(m, { kind: 'err' }); };

// ------------------------------------------------------------------------------------------------ tips
let tipBox = null, tipFor = null;
function showTip(el) {
  hideTip();
  tipBox = document.createElement('div');
  tipBox.className = 'tipbox'; tipBox.setAttribute('role', 'tooltip'); tipBox.id = 'tipbox';
  tipBox.textContent = el.dataset.tip;
  document.body.appendChild(tipBox);
  const r = el.getBoundingClientRect(), b = tipBox.getBoundingClientRect();
  let x = Math.min(window.innerWidth - b.width - 12, Math.max(12, r.left + r.width / 2 - b.width / 2));
  let y = r.bottom + 8;
  if (y + b.height > window.innerHeight - 8) y = r.top - b.height - 8;
  tipBox.style.left = x + 'px'; tipBox.style.top = y + 'px';
  el.setAttribute('aria-expanded', 'true'); el.setAttribute('aria-describedby', 'tipbox');
  tipFor = el;
}
function hideTip() { if (tipBox) tipBox.remove(); tipBox = null; if (tipFor) { tipFor.setAttribute('aria-expanded', 'false'); tipFor.removeAttribute('aria-describedby'); } tipFor = null; }
function initTips() {
  const label = el => { if (!el.getAttribute('aria-label')) el.setAttribute('aria-label', 'Info: ' + el.dataset.tip); };
  document.querySelectorAll('.tip[data-tip]').forEach(label);
  document.addEventListener('mouseover', e => { const t = e.target.closest('.tip[data-tip]'); if (t && t !== tipFor) showTip(t); else if (!t && tipFor && e.pointerType !== 'touch') hideTip(); });
  document.addEventListener('focusin', e => { const t = e.target.closest('.tip[data-tip]'); if (t) showTip(t); else hideTip(); });
  document.addEventListener('click', e => {
    const t = e.target.closest('.tip[data-tip]');
    if (t) { e.preventDefault(); e.stopPropagation(); if (tipFor === t) hideTip(); else showTip(t); } else hideTip();
  }, true);
  window.addEventListener('scroll', hideTip, true);
  new MutationObserver(ms => { for (const m of ms) for (const n of m.addedNodes) if (n.querySelectorAll) n.querySelectorAll('.tip[data-tip]').forEach(label); })
    .observe(document.body, { childList: true, subtree: true });
}

// ------------------------------------------------------------------------------------------------ theme
const THEMES = [['', 'monitor', 'Tema: ikuti sistem'], ['light', 'sun', 'Tema: terang'], ['dark', 'moon', 'Tema: gelap']];
function applyTheme(t) {
  if (t) document.documentElement.dataset.theme = t; else delete document.documentElement.dataset.theme;
  const k = THEMES.find(x => x[0] === t) || THEMES[0];
  $('themeBtn').innerHTML = icon(k[1]);
  $('themeBtn').setAttribute('aria-label', k[2] + ' (klik untuk mengganti)');
  $('themeBtn').title = k[2];
}

// ------------------------------------------------------------------------------------------------ store
export const store = {
  get(k, d) { try { const v = localStorage.getItem('sb3ums.' + k); return v === null ? d : JSON.parse(v); } catch { return d; } },
  set(k, v) { try { localStorage.setItem('sb3ums.' + k, JSON.stringify(v)); } catch { /* private mode */ } },
};
function idb() {
  return new Promise((res, rej) => {
    const r = indexedDB.open('sb3ums-kv', 1);
    r.onupgradeneeded = () => r.result.createObjectStore('kv');
    r.onsuccess = () => res(r.result); r.onerror = () => rej(r.error);
  });
}
export const kv = {
  async get(k) { try { const db = await idb(); return await new Promise(res => { const q = db.transaction('kv').objectStore('kv').get(k); q.onsuccess = () => res(q.result); q.onerror = () => res(undefined); }); } catch { return undefined; } },
  async set(k, v) { try { const db = await idb(); await new Promise(res => { const t = db.transaction('kv', 'readwrite'); t.objectStore('kv').put(v, k); t.oncomplete = res; t.onerror = res; }); } catch { /* no IndexedDB */ } },
  async del(k) { try { const db = await idb(); await new Promise(res => { const t = db.transaction('kv', 'readwrite'); t.objectStore('kv').delete(k); t.oncomplete = res; t.onerror = res; }); } catch { /* no IndexedDB */ } },
};

// ------------------------------------------------------------------------------------------------ dialogs, drawer, sheets
export function openDialog(id) { const d = $(id); if (!d.open) d.showModal(); }
function initDialogs() {
  document.querySelectorAll('dialog.dlg').forEach(d => {
    d.querySelectorAll('[data-close]').forEach(b => { b.onclick = () => d.close(); });
    d.addEventListener('click', e => { if (e.target === d) d.close(); });
  });
  $('helpBtn').onclick = () => openDialog('helpDlg');
}
export function toggleDrawer(open) {
  const p = $('changesPanel'), on = open === undefined ? p.hidden : open;
  p.hidden = !on;
  $('changesBtn').setAttribute('aria-expanded', String(on));
  if (on) p.querySelector('header .iconbtn:last-child').focus();
}
function initSheet() {
  const pane = $('paneRight'), sizes = ['peek', 'half', 'full'];
  $('sheetHandle').onclick = () => { pane.dataset.size = sizes[(sizes.indexOf(pane.dataset.size) + 1) % 3]; };
  // drag the handle up / down
  let y0 = null, s0 = null;
  $('sheetHandle').addEventListener('pointerdown', e => { y0 = e.clientY; s0 = pane.dataset.size; $('sheetHandle').setPointerCapture(e.pointerId); });
  $('sheetHandle').addEventListener('pointerup', e => {
    if (y0 === null) return;
    const dy = e.clientY - y0; y0 = null;
    if (Math.abs(dy) < 24) return;
    const i = sizes.indexOf(s0) + (dy < 0 ? 1 : -1);
    pane.dataset.size = sizes[Math.max(0, Math.min(2, i))];
    e.preventDefault();
  });
}
export function setSheet(size) { if ($('paneRight')) $('paneRight').dataset.size = size; }

// ------------------------------------------------------------------------------------------------ keys
function initKeys() {
  document.addEventListener('keydown', e => {
    const typing = /^(INPUT|TEXTAREA|SELECT)$/.test(e.target.tagName) && !['checkbox', 'radio', 'range'].includes(e.target.type);
    if ((e.ctrlKey || e.metaKey) && !e.altKey) {
      const k = e.key.toLowerCase();
      if (k === 'z' && !typing) { e.preventDefault(); if (e.shiftKey) shell.onRedo && shell.onRedo(); else shell.onUndo && shell.onUndo(); return; }
      if (k === 'y' && !typing) { e.preventDefault(); shell.onRedo && shell.onRedo(); return; }
    }
    if (e.altKey && /^[1-7]$/.test(e.key)) { e.preventDefault(); go(VIEWS[+e.key - 1]); return; }
    if (typing) return;
    if (e.key === '?') { e.preventDefault(); openDialog('helpDlg'); return; }
    if (e.key === 'Escape') { hideTip(); if (!$('changesPanel').hidden) toggleDrawer(false); return; }
    if (e.key === '/') {
      const s = shell.current === 'alltex' ? $('atSearch') : shell.current === 'chars' ? $('charFilter') : null;
      if (s) { e.preventDefault(); s.focus(); }
      return;
    }
    const h = shell.views.get(shell.current);
    if (h && h.key && !e.ctrlKey && !e.metaKey && !e.altKey) h.key(e);
  });
}

// ------------------------------------------------------------------------------------------------ init
export function initShell({ onUndo, onRedo, hasGame }) {
  shell.onUndo = onUndo; shell.onRedo = onRedo; if (hasGame) shell.hasGame = hasGame;
  applyTheme(store.get('theme', ''));
  $('themeBtn').onclick = () => {
    const cur = store.get('theme', ''), next = THEMES[(THEMES.findIndex(x => x[0] === cur) + 1) % THEMES.length][0];
    store.set('theme', next); applyTheme(next);
  };
  document.querySelectorAll('.nav[data-view]').forEach(b => { b.addEventListener('click', () => go(b.dataset.view)); });
  document.querySelectorAll('[data-undo]').forEach(b => { b.addEventListener('click', () => shell.onUndo && shell.onUndo()); });
  document.querySelectorAll('[data-redo]').forEach(b => { b.addEventListener('click', () => shell.onRedo && shell.onRedo()); });
  $('changesBtn').onclick = () => toggleDrawer();
  $('changesClose').onclick = () => toggleDrawer(false);
  initTips(); initDialogs(); initSheet(); initKeys();
  // popovers close on a click elsewhere (the 3D toolbar's options stay inline on wide screens)
  document.addEventListener('click', e => document.querySelectorAll('details.pop[open]').forEach(d => {
    if (!d.contains(e.target) && !(d.classList.contains('tb-more') && !matchMedia('(max-width: 820px)').matches)) d.open = false;
  }));
  window.addEventListener('error', e => { if (e.message && !/ResizeObserver/.test(e.message)) status('Galat: ' + e.message, 'err'); });
  window.addEventListener('unhandledrejection', e => { const m = e.reason && e.reason.message ? e.reason.message : String(e.reason); status('Galat: ' + m, 'err'); });
  document.querySelectorAll('main > .view').forEach(v => { v.hidden = v.dataset.view !== 'start'; });
  document.body.dataset.view = 'start';
}
