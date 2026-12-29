// "Semua Tekstur": every texture of the disc (menus, stages, effects, enemies, demos, characters ...), browsed by
// folder, searched by name, thumbnails decoded only while visible, and edited with the same tools as the character
// textures: PNG out/in, recolour, revert. An edit of the same size goes into the ARC member (mode "ganti di file
// game"); every edit is also kept as an image for the Dolphin HD texture pack (mode "paket tekstur HD").
import { Arc, TYPES } from './arc.js';
import { texRGBA, retextureKeep, retexturePalette, recolourPalette, FMT_NAME } from './tex.js';
import { buildIndex, withAdded, folderOf, CATEGORIES, categoryOf, groupOf } from './texindex.js';
import { dolphinName } from './dolphin.js';
import { recolour, colourMask, rgbaToPngBlob, fileToRgba } from './paint.js';
import { sha1Hex } from './bin.js';

const $ = id => document.getElementById(id);
const esc = s => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;');
const PAGE = 120;

export function initAllTex(ctx) {
  const { S, busy, busyText, getArc, setMember, pruneEdits, renderEdits, download, log, record, toast, toastErr, afterEditToast, registerView, go } = ctx;
  const A = { index: null, rows: [], shown: 0, cur: null, arcCache: new Map(), queue: [], working: false };
  S.hd = S.hd || new Map();

  async function arcOf(path) {
    if (S.edits.has(path)) return S.edits.get(path);
    let a = A.arcCache.get(path);
    if (a) { A.arcCache.delete(path); A.arcCache.set(path, a); return a; }
    a = Arc.parse(await S.game.read(path));
    A.arcCache.set(path, a);
    while (A.arcCache.size > 6) A.arcCache.delete(A.arcCache.keys().next().value);
    return a;
  }

  async function open() {
    if (A.index) return;
    const done = busy('Mengindeks semua tekstur di disc…');
    try {
      A.index = await withAdded(await buildIndex(S.game, (i, n) => busyText(`Mengindeks tabel ARC… ${i}/${n}`)), S.game);
      // categories (what the texture is) and their groups, once per index
      A.cat = new Uint8Array(A.index.count);
      A.catCount = new Map();
      for (let i = 0; i < A.index.count; i++) {
        const c = CATEGORIES.findIndex(x => x[0] === categoryOf(A.index.names[A.index.rows[i * 4 + 1]]));
        A.cat[i] = c;
        A.catCount.set(c, (A.catCount.get(c) || 0) + 1);
      }
      $('atCat').innerHTML = `<option value="">Semua kategori</option>` + CATEGORIES.map((c, k) => A.catCount.get(k) ?
        `<option value="${k}">${esc(c[1])} (${A.catCount.get(k).toLocaleString('id-ID')})</option>` : '').join('');
      const folders = new Map();
      for (let i = 0; i < A.index.count; i++) { const f = folderOf(A.index.arcs[A.index.rows[i * 4]]); folders.set(f, (folders.get(f) || 0) + 1); }
      $('atFolder').innerHTML = `<option value="">Semua folder (${A.index.count.toLocaleString('id-ID')})</option>` +
        [...folders].sort((a, b) => b[1] - a[1]).map(([f, n]) => `<option value="${esc(f)}">${esc(f)} (${n.toLocaleString('id-ID')})</option>`).join('');
      $('atCount').textContent = `${A.index.count.toLocaleString('id-ID')} tekstur di ${A.index.arcs.length.toLocaleString('id-ID')} ARC` + (A.index.cached ? ' (indeks tersimpan)' : '');
      filter();
    } catch (e) { toastErr(e, 'Gagal mengindeks'); } finally { done(); }
  }
  function close() { go('chars'); }

  function filter() {
    const q = $('atSearch').value.trim().toLowerCase(), folder = $('atFolder').value, size = $('atSize').value;
    const cat = $('atCat').value === '' ? -1 : +$('atCat').value, group = $('atGroup').value;
    const ix = A.index, out = [], groups = new Map(), unique = $('atUnique').checked, seen = new Set();
    for (let i = 0; i < ix.count; i++) {
      if (cat >= 0 && A.cat[i] !== cat) continue;
      const arc = ix.arcs[ix.rows[i * 4]], name = ix.names[ix.rows[i * 4 + 1]], sz = ix.rows[i * 4 + 2];
      if (cat >= 0) { const gname = groupOf(name); groups.set(gname, (groups.get(gname) || 0) + 1); if (group && gname !== group) continue; }
      if (folder && folderOf(arc) !== folder) continue;
      if (size === 's' && sz > 8192) continue;
      if (size === 'm' && (sz <= 8192 || sz > 131072)) continue;
      if (size === 'l' && sz <= 131072) continue;
      if (size === 'e' && !S.hd.has(arc + '|' + name)) continue;
      if (q && !name.toLowerCase().includes(q) && !arc.toLowerCase().includes(q)) continue;
      if (unique) { if (seen.has(name)) continue; seen.add(name); }    // one card per texture name (copies listed in its details)
      out.push(i);
    }
    A.rows = out; A.shown = 0;
    // the groups of the chosen category (kept when the group list is what changed)
    if (A.groupCat !== cat) {
      A.groupCat = cat;
      $('atGroup').innerHTML = '<option value="">Semua kelompok</option>' + [...groups].sort((a, b) => b[1] - a[1]).slice(0, 400)
        .map(([gname, n]) => `<option value="${esc(gname)}">${esc(gname)} (${n})</option>`).join('');
      $('atGroup').hidden = cat < 0;
    }
    $('atGrid').innerHTML = '';
    $('atShown').textContent = `${out.length.toLocaleString('id-ID')} cocok`;
    more();
  }

  const io = new IntersectionObserver(es => {
    for (const e of es) if (e.isIntersecting) { io.unobserve(e.target); A.queue.push(e.target); }
    pump();
  }, { rootMargin: '200px' });

  function more() {
    const ix = A.index, grid = $('atGrid'), end = Math.min(A.rows.length, A.shown + PAGE);
    for (let k = A.shown; k < end; k++) {
      const i = A.rows[k], arc = ix.arcs[ix.rows[i * 4]], name = ix.names[ix.rows[i * 4 + 1]];
      const b = document.createElement('button');
      b.type = 'button'; b.className = 'at-card' + (S.hd.has(arc + '|' + name) ? ' edited' : '') + (A.cur && A.cur.i === i ? ' on' : '');
      b.dataset.i = i;
      b.innerHTML = `<canvas width="96" height="96"></canvas><span class="n">${esc(name.split('\\').pop())}</span><span class="a">${esc(arc.slice(10))}</span>`;
      b.onclick = () => select(i);
      grid.appendChild(b);
      io.observe(b);
    }
    A.shown = end;
    $('atMore').hidden = A.shown >= A.rows.length;
  }

  async function pump() {
    if (A.working) return;
    A.working = true;
    try {
      while (A.queue.length) {
        const el = A.queue.shift();
        if (!el.isConnected) continue;
        const i = +el.dataset.i, ix = A.index, arc = ix.arcs[ix.rows[i * 4]], name = ix.names[ix.rows[i * 4 + 1]];
        try {
          const a = await arcOf(arc), m = a.get(name, TYPES.TEX), p = a.get(name, TYPES.PLT);
          const t0 = texRGBA(m.data, p && p.data);
          let lv = 0;
          for (let k = 0; k < t0.tex.levels.length; k++) if (Math.max(t0.tex.levels[k].w, t0.tex.levels[k].h) >= 96) lv = k;
          const t = lv ? texRGBA(m.data, p && p.data, lv) : t0;
          drawThumb(el.querySelector('canvas'), S.hd.get(arc + '|' + name) || t);
          el.title = `${t0.tex.width}×${t0.tex.height} ${FMT_NAME[t0.tex.fmt]}`;
        } catch (e) { el.classList.add('bad'); }
        await new Promise(r => setTimeout(r, 0));
      }
    } finally { A.working = false; }
  }

  function drawThumb(c, { rgba, w, h }) {
    const tmp = document.createElement('canvas');
    tmp.width = w; tmp.height = h;
    tmp.getContext('2d').putImageData(new ImageData(new Uint8ClampedArray(rgba.buffer.slice(rgba.byteOffset, rgba.byteOffset + rgba.length)), w, h), 0, 0);
    const g = c.getContext('2d'), k = Math.min(c.width / w, c.height / h);
    g.clearRect(0, 0, c.width, c.height);
    g.drawImage(tmp, (c.width - w * k) / 2, (c.height - h * k) / 2, w * k, h * k);
  }

  // ---------------------------------------------------------------------------------------------- detail / edit
  async function select(i) {
    const ix = A.index, arc = ix.arcs[ix.rows[i * 4]], name = ix.names[ix.rows[i * 4 + 1]];
    const done = busy('Membaca tekstur…');
    try {
      const a = await arcOf(arc), m = a.get(name, TYPES.TEX), p = a.get(name, TYPES.PLT);
      const orig = Arc.parse(await S.game.read(arc)), om = orig.get(name, TYPES.TEX), op = orig.get(name, TYPES.PLT);
      const base = texRGBA(om.data, op && op.data);
      const hd = S.hd.get(arc + '|' + name);
      const cur = hd ? { rgba: hd.rgba, w: hd.w, h: hd.h } : texRGBA(m.data, p && p.data);
      A.cur = { i, arc, name, tex: base.tex, plt: op ? op.data : null, origData: om.data, base, img: cur, work: null, pick: null };
      $('atDetail').hidden = false;
      document.querySelectorAll('.at-card.on').forEach(c => c.classList.remove('on'));
      const card = document.querySelector(`.at-card[data-i="${i}"]`);
      if (card) card.classList.add('on');
      $('atName').textContent = name.split('\\').pop();
      const t = base.tex;
      $('atInfo').innerHTML = `${t.width}×${t.height} · ${FMT_NAME[t.fmt]}${op ? ' + palet' : ''} · ${t.mips} mip<br><span class="mono">${esc(arc)}</span><br>` +
        `<span class="mono small">Dolphin: ${esc(dolphinName(om.data, op && op.data))}.png</span>` + (hd ? `<br><b>Diubah</b>: ${hd.w}×${hd.h}${hd.w !== t.width || hd.h !== t.height ? ' (HD: hanya paket tekstur HD)' : ''}` : '');
      const copies = [];
      for (let k = 0; k < ix.count; k++) if (ix.names[ix.rows[k * 4 + 1]] === name && ix.arcs[ix.rows[k * 4]] !== arc) copies.push(ix.arcs[ix.rows[k * 4]]);
      $('atCopies').innerHTML = copies.length ? `Nama yang sama di ${copies.length} ARC lain: ` + copies.slice(0, 12).map(esc).join(', ') + (copies.length > 12 ? ' …' : '') +
        ' <button id="atCheckCopies" type="button" class="linkish">Periksa isi</button>' : 'Tidak ada ARC lain dengan nama ini.';
      if (copies.length) $('atCheckCopies').onclick = () => checkCopies(name, copies, om.data);
      resetSliders();
      show(cur);
    } catch (e) { toastErr(e, 'Gagal membaca tekstur'); } finally { done(); }
  }

  async function checkCopies(name, copies, data) {
    const done = busy('Membandingkan salinan…');
    try {
      const want = await sha1Hex(data), same = [];
      for (const p of copies) { const m = Arc.parse(await S.game.read(p)).get(name, TYPES.TEX); if (m && await sha1Hex(m.data) === want) same.push(p); }
      $('atCopies').innerHTML = `Salinan identik (ikut diubah saat ekspor "ganti di file game"): ${same.length ? same.map(esc).join(', ') : 'tidak ada'}.` +
        (copies.length - same.length ? ` ${copies.length - same.length} ARC lain punya tekstur bernama sama tapi isinya beda.` : '');
    } finally { done(); }
  }

  function show({ rgba, w, h }) {
    const c = $('atCanvas'), z = $('atZoom').value;
    c.width = w; c.height = h;
    c.getContext('2d').putImageData(new ImageData(new Uint8ClampedArray(rgba.buffer.slice(rgba.byteOffset, rgba.byteOffset + rgba.length)), w, h), 0, 0);
    c.style.width = z === 'fit' ? '' : (w * +z) + 'px';
    c.classList.toggle('fit', z === 'fit');
  }

  function resetSliders() {
    for (const [id, v] of [['atHue', 0], ['atSat', 100], ['atVal', 100]]) $(id).value = v;
    $('atColorize').checked = false;
    if (A.cur) A.cur.pick = null;
    $('atPickInfo').textContent = 'Seluruh tekstur (klik gambar untuk memilih warna yang mirip saja).';
  }

  function preview() {
    const C = A.cur;
    if (!C) return;
    const mask = C.pick ? colourMask(C.img.rgba, C.img.w, C.img.h, C.pick, +$('atTol').value) : null;
    C.work = { rgba: recolour(C.img.rgba, mask, { hue: +$('atHue').value, sat: $('atSat').value / 100, val: $('atVal').value / 100,
      colorize: $('atColorize').checked, colorHue: ((+$('atHue').value % 360) + 360) % 360 }), w: C.img.w, h: C.img.h };
    show(C.work);
  }

  async function commit(img, note, opts = {}) {
    const C = A.cur, t = C.tex, done = busy('Menyandikan tekstur…');
    const label = `${C.name.split('\\').pop()}: ${note}`;
    try {
      const key = C.arc + '|' + C.name, same = img.w === t.width && img.h === t.height;
      await record(label, async () => {
        S.hd.set(key, { path: C.arc, member: C.name, rgba: img.rgba, w: img.w, h: img.h, origW: t.width, origH: t.height, note, inMember: same });
        if (same && C.plt && opts.palette) {
          // a palette texture recoloured as a whole: the palette colours change exactly
          await setMember(C.arc, C.name, TYPES.PLT, opts.palette, `${C.name.split('\\').pop()} (palet): ${note}`);
        } else if (same && C.plt) {
          // another picture for a palette texture: a new palette of the same size, the pixels re-indexed (format kept)
          await new Promise(r => setTimeout(r, 0));
          const r = retexturePalette(C.origData, C.plt, img.rgba, img.w, img.h);
          await setMember(C.arc, C.name, TYPES.TEX, r.tex, `${C.name.split('\\').pop()}: ${note}`);
          await setMember(C.arc, C.name, TYPES.PLT, r.plt, `${C.name.split('\\').pop()} (palet): ${note}`);
        } else if (same) {
          await new Promise(r => setTimeout(r, 0));
          const data = retextureKeep(C.origData, img.rgba, img.w, img.h, C.plt);
          await setMember(C.arc, C.name, TYPES.TEX, data, `${C.name.split('\\').pop()}: ${note}`);
        } else {
          // HD only: the member stays the original (mode a leaves it out)
          const a = S.edits.get(C.arc);
          if (a) { const o = Arc.parse(await S.game.read(C.arc)).get(C.name, TYPES.TEX); await setMember(C.arc, C.name, TYPES.TEX, o.data, ''); await pruneEdits(C.arc); }
        }
      });
      A.arcCache.delete(C.arc);
      renderEdits();
      if (S.onTextureEdited) S.onTextureEdited(C.name, img.rgba, img.w, img.h);
      C.img = img; C.work = null;
      const card = document.querySelector(`.at-card[data-i="${C.i}"]`);
      if (card) { card.classList.add('edited'); drawThumb(card.querySelector('canvas'), img); }
      await select(C.i);
      log(`Tekstur ${C.name.split('\\').pop()}: ${note}${same ? '' : ' (HD ' + img.w + '×' + img.h + ': hanya paket tekstur HD)'}`);
      afterEditToast(label + (same ? '' : ' (HD)'));
    } catch (e) { toastErr(e, 'Gagal'); } finally { done(); }
  }

  // ---------------------------------------------------------------------------------------------- wiring
  registerView('alltex', { enter: open });
  $('atBack').onclick = close;
  $('atClose').onclick = () => { $('atDetail').hidden = true; document.querySelectorAll('.at-card.on').forEach(c => c.classList.remove('on')); };
  let t;
  $('atSearch').addEventListener('input', () => { clearTimeout(t); t = setTimeout(filter, 250); });
  $('atFolder').onchange = filter;
  $('atCat').onchange = () => { $('atGroup').value = ''; filter(); };
  $('atGroup').onchange = filter;
  $('atUnique').onchange = filter;
  $('atSize').onchange = filter;
  $('atMore').onclick = more;
  $('atZoom').onchange = () => A.cur && show(A.cur.work || A.cur.img);
  for (const id of ['atHue', 'atSat', 'atVal', 'atTol']) $(id).addEventListener('input', preview);
  $('atColorize').onchange = preview;
  $('atCanvas').addEventListener('click', e => {
    const C = A.cur;
    if (!C) return;
    const r = e.target.getBoundingClientRect(), x = Math.floor((e.clientX - r.left) / r.width * C.img.w), y = Math.floor((e.clientY - r.top) / r.height * C.img.h);
    const o = (Math.min(C.img.h - 1, y) * C.img.w + Math.min(C.img.w - 1, x)) * 4;
    C.pick = [C.img.rgba[o], C.img.rgba[o + 1], C.img.rgba[o + 2]];
    $('atPickInfo').textContent = `Warna mirip rgb(${C.pick.join(', ')}) saja.`;
    preview();
  });
  $('atApply').onclick = async () => {
    const C = A.cur;
    if (!C || !C.work) return;
    const note = `warna: hue ${$('atHue').value}°, sat ${$('atSat').value}%, terang ${$('atVal').value}%`;
    // the whole of a palette texture: recolour its palette (exact); a picked colour: the pixels, a new palette
    const params = { hue: +$('atHue').value, sat: $('atSat').value / 100, val: $('atVal').value / 100, colorize: $('atColorize').checked, colorHue: ((+$('atHue').value % 360) + 360) % 360 };
    const curPlt = C.plt && (await arcOf(C.arc)).get(C.name, TYPES.PLT);          // the palette as it is now (earlier edits kept)
    if (C.plt && !C.pick) commit(C.work, note + ' (palet)', { palette: recolourPalette(curPlt ? curPlt.data : C.plt, im => recolour(im, null, params)) });
    else commit(C.work, note);
  };
  $('atReset').onclick = () => { resetSliders(); if (A.cur) { A.cur.work = null; show(A.cur.img); } };
  $('atExport').onclick = async () => { const C = A.cur; if (C) download(await rgbaToPngBlob((C.work || C.img).rgba, C.img.w, C.img.h), C.name.split('\\').pop() + '.png', 'image/png'); };
  $('atImport').onchange = async e => {
    const f = e.target.files[0];
    e.target.value = '';
    const C = A.cur;
    if (!f || !C) return;
    let img = await fileToRgba(f);
    const t = C.tex;
    if (img.w !== t.width || img.h !== t.height) {
      const k = img.w / t.width;
      if (!(Math.abs(img.h / t.height - k) < 0.01 && k >= 1 && k <= 8 && confirm(`Gambar ${img.w}×${img.h} (${k.toFixed(2).replace(/\.00$/, '')}× tekstur ${t.width}×${t.height}).\n` +
        'OK = simpan sebagai tekstur HD (hanya paket tekstur HD: Dolphin & SB3Utage, bukan Wii asli).\nBatal = ubah ke ukuran asli.'))) img = await fileToRgba(f, t.width, t.height);
    }
    await commit({ rgba: img.rgba, w: img.w, h: img.h }, `impor ${f.name} (${img.w}×${img.h})`);
  };
  $('atRevert').onclick = async () => {
    const C = A.cur;
    if (!C) return;
    await record(`${C.name.split('\\').pop()}: dikembalikan`, async () => {
      S.hd.delete(C.arc + '|' + C.name);
      if (S.edits.has(C.arc)) { await setMember(C.arc, C.name, TYPES.TEX, C.origData, ''); await pruneEdits(C.arc); }
    });
    A.arcCache.delete(C.arc);
    renderEdits();
    await select(C.i);
  };
  /** open the page on one texture (by its short or full name), preferring the copy in ARC `arcHint`: the Peta view's "Edit" */
  async function focus(texName, arcHint) {
    await go('alltex');
    $('atCat').value = ''; $('atGroup').value = ''; $('atFolder').value = ''; $('atSize').value = '';
    $('atSearch').value = texName;
    filter();
    const ix = A.index, want = texName.toLowerCase();
    const hits = A.rows.filter(i => ix.names[ix.rows[i * 4 + 1]].toLowerCase().split('\\').pop() === want);
    const norm = p => String(p || '').replace(/\\/g, '/').toLowerCase();
    const k = hits.find(i => arcHint && norm(ix.arcs[ix.rows[i * 4]]).endsWith(norm(arcHint).replace(/^.*?rom\//, 'rom/'))) ?? hits[0] ?? A.rows[0];
    if (k !== undefined) await select(k);
  }
  /** after undo / redo: the open texture and the cards of the changed ARCs show the current state */
  async function refresh(paths) {
    for (const p of paths) A.arcCache.delete(p);
    if (!A.index) return;
    document.querySelectorAll('.at-card').forEach(c => {
      const i = +c.dataset.i, arc = A.index.arcs[A.index.rows[i * 4]], name = A.index.names[A.index.rows[i * 4 + 1]];
      if (!paths.has(arc)) return;
      c.classList.toggle('edited', S.hd.has(arc + '|' + name));
      A.queue.push(c);
    });
    pump();
    if (A.cur && paths.has(A.cur.arc) && !$('atDetail').hidden) await select(A.cur.i);
  }
  /** a skin kit's textures are in the game now: the page on them, `path` = one of its files */
  async function kitOpened(path) {
    A.index = null; A.cur = null; A.arcCache.clear();
    await go('alltex');
    await open();
    $('atCat').value = ''; $('atGroup').value = ''; $('atSize').value = ''; $('atSearch').value = '';
    $('atFolder').value = folderOf(path);
    filter();
  }
  return { open, close, focus, refresh, kitOpened, state: A };
}
