// Undo / redo for every change that goes into the mod. A change is recorded around the action that makes it
// (record(label, fn)): the edited ARCs, their notes, the HD pictures and the replaced sounds are snapshotted before and after. Snapshots
// clone the member lists, not the bytes (a member's data is replaced, never written in place), so they are cheap.
// The "Perubahan" list shows what the mod holds now, per file and member, each with its own revert.
import { Arc, Member } from './arc.js';
import { esc, icon } from './shell.js';
import { isTableRow } from './sounds.js';
import { soundLine, kindOf } from './soundlist.js';

export const cloneArc = a => new Arc(a.version, a.members.map(m => Object.assign(Object.create(Member.prototype), m)));
const MAX = 120;

export function createHistory(S, { onRestore, onChange }) {
  const H = { undo: [], redo: [], depth: 0, version: 0 };
  const snap = () => ({
    edits: new Map([...S.edits].map(([p, a]) => [p, cloneArc(a)])),
    notes: new Map([...S.notes].map(([p, n]) => [p, new Map(n)])),
    hd: new Map(S.hd), sounds: new Map(S.sounds),
  });
  const restore = s => {
    S.edits = new Map([...s.edits].map(([p, a]) => [p, cloneArc(a)]));
    S.notes = new Map([...s.notes].map(([p, n]) => [p, new Map(n)]));
    S.hd = new Map(s.hd); S.sounds = new Map(s.sounds);
  };
  /** the paths whose content differs between two snapshots */
  function diff(a, b) {
    const out = new Set();
    for (const p of new Set([...a.edits.keys(), ...b.edits.keys()])) {
      const x = a.edits.get(p), y = b.edits.get(p);
      if (!x || !y || x.members.length !== y.members.length || x.members.some((m, i) => { const n = y.members[i]; return m.name !== n.name || m.type !== n.type || m.raw !== n.raw || m._data !== n._data; })) out.add(p);
    }
    for (const k of new Set([...a.hd.keys(), ...b.hd.keys()])) if (a.hd.get(k) !== b.hd.get(k)) out.add(k.split('|')[0]);
    for (const k of new Set([...a.sounds.keys(), ...b.sounds.keys()])) if (a.sounds.get(k) !== b.sounds.get(k)) out.add(k);
    return out;
  }

  /** run fn as one undoable step (nested calls join the outer step) */
  async function record(label, fn) {
    if (H.depth++) { try { return await fn(); } finally { H.depth--; } }
    const before = snap();
    try { return await fn(); } finally {
      H.depth--;
      const after = snap(), paths = diff(before, after);
      if (paths.size) {
        H.undo.push({ label, before, after, paths, t: new Date() });
        if (H.undo.length > MAX) H.undo.shift();
        H.redo.length = 0; H.version++;
        onChange && onChange();
      }
    }
  }
  async function undo() {
    const e = H.undo.pop();
    if (!e) return null;
    restore(e.before); H.redo.push(e); H.version++;
    await onRestore(e.paths, 'undo', e);
    onChange && onChange();
    return e;
  }
  async function redo() {
    const e = H.redo.pop();
    if (!e) return null;
    restore(e.after); H.undo.push(e); H.version++;
    await onRestore(e.paths, 'redo', e);
    onChange && onChange();
    return e;
  }
  /** jump so that `n` steps are applied */
  async function goto(n) {
    const paths = new Set();
    while (H.undo.length > n) { const e = H.undo.pop(); H.redo.push(e); e.paths.forEach(p => paths.add(p)); restore(e.before); }
    while (H.undo.length < n && H.redo.length) { const e = H.redo.pop(); H.undo.push(e); e.paths.forEach(p => paths.add(p)); restore(e.after); }
    H.version++;
    await onRestore(paths, 'goto');
    onChange && onChange();
  }
  return { record, undo, redo, goto, state: H, get canUndo() { return H.undo.length > 0; }, get canRedo() { return H.redo.length > 0; } };
}

/** member rows of the current edits: [{path, file, rows: [{key, name, type, note}], sound}] (sound: a whole file, named in words) */
export function changeRows(S) {
  const out = [], songs = [...S.sounds.keys()].some(p => kindOf(p) === 'music');
  for (const p of [...S.edits.keys()].sort()) {
    const notes = S.notes.get(p) || new Map(), rows = [];
    for (const [key, note] of notes) {
      const i = key.lastIndexOf(':'), type = +key.slice(i + 1);
      if (songs && isTableRow(p, type)) continue;         // follows a replaced song, goes with it
      rows.push({ key, name: key.slice(0, i), type, note: note || 'diubah' });
    }
    if (notes.size && !rows.length) continue;
    out.push({ path: p, file: S.fileLabel ? S.fileLabel(p) : p.split('/').pop(), rows });
  }
  for (const [p, s] of [...S.sounds].sort((a, b) => (a[0] < b[0] ? -1 : 1))) out.push({ path: p, file: soundLine(p, S.charName), rows: [], sound: s.note || 'diganti' });
  // pictures kept only for the HD pack (their member is unchanged)
  for (const h of S.hd.values()) {
    if (S.edits.has(h.path) && (S.notes.get(h.path) || new Map()).has(h.member + ':' + 0x241f5deb)) continue;
    let f = out.find(x => x.path === h.path);
    if (!f) { f = { path: h.path, file: S.fileLabel ? S.fileLabel(h.path) : h.path.split('/').pop(), rows: [], hdOnly: true }; out.push(f); }
    f.rows.push({ key: h.member + ':' + 0x241f5deb, name: h.member, type: 0x241f5deb, note: `HD ${h.w}×${h.h}: ${h.note || ''}`, hd: true });
  }
  return out;
}

/** draw the change list into `box`; revert(path, row|null) does the work */
export function renderChangeList(box, S, revert) {
  const files = changeRows(S);
  if (!files.length) { box.innerHTML = `<p class="muted small">Belum ada perubahan. Edit tekstur, warna, senjata atau suara: semuanya masuk ke sini.</p>`; return 0; }
  box.innerHTML = '';
  let n = 0;
  for (const f of files) {
    const el = document.createElement('section');
    el.className = 'edit-file';
    el.innerHTML = `<header><b>${esc(f.file)}</b><button class="btn ghost sm" type="button" data-all>${icon('rotate-ccw')}${f.sound ? 'Kembalikan asli' : 'Kembalikan file'}</button></header>`;
    el.querySelector('[data-all]').onclick = () => revert(f.path, null);
    for (const r of f.rows) {
      const row = document.createElement('div');
      row.className = 'edit-row';
      row.innerHTML = `<span class="grow"><b>${esc(r.name.split('\\').pop())}</b><br><span class="mono">${esc(r.note)}</span></span>` +
        `<button class="iconbtn" type="button" aria-label="Kembalikan ${esc(r.name.split('\\').pop())}" title="Kembalikan">${icon('rotate-ccw')}</button>`;
      row.querySelector('button').onclick = () => revert(f.path, r);
      el.appendChild(row);
      n++;
    }
    if (!f.rows.length) el.insertAdjacentHTML('beforeend', `<div class="edit-row"><span class="mono">${esc(f.sound || 'diubah')}</span></div>`);
    box.appendChild(el);
  }
  return n;
}

export function renderHistory(list, hist) {
  const H = hist.state, items = [];
  const fmt = t => t.toLocaleTimeString('id-ID', { hour: '2-digit', minute: '2-digit' });
  H.redo.slice().reverse().forEach((e, i) => items.push({ e, n: H.undo.length + H.redo.length - i, future: true }));
  H.undo.slice().reverse().forEach((e, i) => items.push({ e, n: H.undo.length - i, now: i === 0 }));
  list.innerHTML = items.map(({ e, n, future, now }) => `<li class="${future ? 'future' : ''}${now ? ' now' : ''}"><button type="button" data-n="${n}"><time>${fmt(e.t)}</time><span>${esc(e.label)}</span></button></li>`).join('') +
    `<li class="${H.undo.length ? '' : 'now'}"><button type="button" data-n="0"><time>·</time><span>Awal (game asli)</span></button></li>`;
  list.querySelectorAll('button[data-n]').forEach(b => { b.onclick = () => hist.goto(+b.dataset.n); });
}
