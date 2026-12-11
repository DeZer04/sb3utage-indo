// The "Menu" view: the game's 2D layouts (LSP) drawn like the game draws them, on an 854 x 480 (16:9) or 640 x 480
// (4:3) screen, with the textures of their ARC (or of the translation patch, when one is chosen as the base). Pick a
// layout by name, click a pane: its texture window, size and colours; "Edit tekstur" opens the texture in Semua
// Tekstur, and the edit shows here at once.
import { Arc, TYPES } from './arc.js';
import { texRGBA } from './tex.js';
import { parseLsp, paneMatrix, paneShown, PANE_KINDS, LSP_TYPE } from './lsp.js';
import { readTranslationPatch } from './basepatch.js';
import { esc, icon } from './shell.js';

const $ = id => document.getElementById(id);
const short = n => n.split('\\').pop();

export function initMenuView(ctx) {
  const { S, busy, busyText, registerView, getArc, toast, toastErr } = ctx;
  const V = { list: null, cur: null, tex: new Map(), sel: -1, aspect: '16:9', showFrames: false, showDummy: false, translated: true, patchCache: new Map() };
  /** a placeholder the game replaces at run time (portraits, names, numbers): texture dummy_* */
  const isDummy = p => /(^|\\)dummy[^\\]*$/i.test(p.texture);

  $('menuView').innerHTML = `
  <div class="vbar">
    <select id="menuPick" aria-label="Layout menu"><option value="">Memuat daftar…</option></select>
    <input id="menuSearch" type="search" placeholder="Cari layout…" aria-label="Cari layout">
    <select id="menuAspect" aria-label="Layar"><option value="16:9">16:9 (854×480)</option><option value="4:3">4:3 (640×480)</option></select>
    <label class="chk small"><input id="menuFrames" type="checkbox"> Bingkai pane</label>
    <label class="chk small"><input id="menuDummy" type="checkbox"> Tampilkan placeholder <button class="tip" type="button" data-tip="Bagian bertekstur dummy (potret, nama, angka) yang diganti game saat berjalan. Disembunyikan supaya layar mirip game."></button></label>
    <label class="chk small" id="menuTrRow" hidden><input id="menuTr" type="checkbox" checked> Terjemahan <button class="tip" type="button" data-tip="Tampilkan tekstur dari patch terjemahan (base di kanan atas). Edit tetap dibuat dari disc Jepang; tekstur yang kamu ubah menggantikan keduanya."></button></label>
    <span id="menuStats" class="count muted xs"></span>
  </div>
  <div class="map-body menu-body">
    <div class="menu-stage"><canvas id="menuCanvas" aria-label="Layout menu: klik sebuah bagian untuk melihat teksturnya"></canvas></div>
    <aside id="menuInfo" class="side sheet" aria-label="Pane"></aside>
  </div>`;

  // ---------------------------------------------------------------------------------------------- the layouts
  async function listLayouts() {
    const arcs = [];
    const walk = dir => { for (const e of S.game.list(dir)) { if (e.dir) walk(dir + e.name + '/'); else if (e.name.endsWith('.arc')) arcs.push(dir + e.name); } };
    walk('nativeWii/rom/jpn/');
    // the battle HUD: a mission ARC carries it (the first stage's)
    if (S.game.has('nativeWii/rom/stage/st001/m001.arc')) arcs.push('nativeWii/rom/stage/st001/m001.arc');
    busyText(`Mencari layout di ${arcs.length} ARC…`);
    const need = arcs.filter(p => !S.heads.has(p));
    if (need.length) { const t = await S.game.heads(need, (i, n) => busyText(`Mencari layout… ${i}/${n}`)); for (const [p, rows] of Object.entries(t)) S.heads.set(p, rows); }
    const out = [], seen = new Set();
    for (const p of arcs) for (const [name, type] of S.heads.get(p) || []) {
      if (type !== LSP_TYPE || seen.has(name)) continue;
      seen.add(name);
      out.push({ arc: p, name, group: name.split('\\').slice(2, -1).join('/') || 'lain' });
    }
    out.sort((a, b) => a.group.localeCompare(b.group) || a.name.localeCompare(b.name));
    return out;
  }
  function fillPicker() {
    const q = $('menuSearch').value.trim().toLowerCase(), groups = new Map();
    for (const [i, L] of V.list.entries()) {
      if (q && !L.name.toLowerCase().includes(q) && !L.arc.toLowerCase().includes(q)) continue;
      if (!groups.has(L.group)) groups.set(L.group, []);
      groups.get(L.group).push(i);
    }
    $('menuPick').innerHTML = '<option value="">Pilih layout…</option>' + [...groups].map(([g, ids]) => `<optgroup label="${esc(g)}">` +
      ids.map(i => `<option value="${i}">${esc(short(V.list[i].name))} · ${esc(V.list[i].arc.split('/').pop())}</option>`).join('') + '</optgroup>').join('');
    if (V.cur) $('menuPick').value = String(V.cur.i);
  }

  async function enter() {
    $('menuTrRow').hidden = !S.basePatch;
    if (V.list) { draw(); return; }
    const done = busy('Mencari layout menu…');
    try {
      V.list = await listLayouts();
      fillPicker();
      $('menuStats').textContent = `${V.list.length} layout`;
      const first = [L => /\\title\\title$/.test(L.name), L => /\/pause\.arc$/.test(L.arc)].map(f => V.list.findIndex(f)).find(i => i >= 0) ?? 0;
      if (first >= 0) { $('menuPick').value = String(first); await open(first); }
    } catch (e) { toastErr(e, 'Gagal mencari layout'); } finally { done(); }
  }

  /** the ARC a layout's textures come from: the edited copy, else the translation's, else the game's */
  async function arcFor(path) {
    if (S.edits.has(path)) return { arc: S.edits.get(path), from: 'mod' };
    if (S.basePatch && V.translated) {
      if (!V.patchCache.has(path)) {
        const m = await readTranslationPatch(S.basePatch, [path], S.game, (i, n) => busyText(`Membaca patch terjemahan… ${i}/${n}`));
        V.patchCache.set(path, m.get(path) ? Arc.parse(m.get(path)) : null);
      }
      const t = V.patchCache.get(path);
      if (t) return { arc: t, from: 'terjemahan' };
    }
    return { arc: await getArc(path), from: 'JP' };
  }

  async function open(i) {
    const L = V.list[i];
    const done = busy('Membuka ' + short(L.name) + '…');
    try {
      const { arc, from } = await arcFor(L.arc), m = arc.get(L.name, LSP_TYPE) || (await getArc(L.arc)).get(L.name, LSP_TYPE);
      const lsp = parseLsp(m.data);
      V.cur = { i, L, lsp, from, arc };
      V.sel = -1;
      await loadTextures();
      draw(); info();
      $('menuStats').textContent = `${lsp.panes.length} pane, ${V.tex.size} tekstur, ${lsp.anims} animasi (diam) · tekstur: ${from}`;
    } catch (e) { toastErr(e, 'Layout tidak bisa dibuka'); } finally { done(); }
  }

  async function loadTextures() {
    V.tex = new Map();
    const C = V.cur, paths = [...new Set(C.lsp.panes.map(p => p.texture).filter(Boolean))];
    for (const tp of paths) {
      let a = C.arc, m = a.get(tp, TYPES.TEX), arcPath = C.L.arc;
      if (!m && S.allTex && S.allTex.state.index) {
        // another ARC with that texture (the texture index of Semua Tekstur, when built)
        const ix = S.allTex.state.index;
        for (let k = 0; k < ix.count && !m; k++) if (ix.names[ix.rows[k * 4 + 1]] === tp) { arcPath = ix.arcs[ix.rows[k * 4]]; a = (await arcFor(arcPath)).arc; m = a.get(tp, TYPES.TEX); }
      }
      if (!m) continue;
      try {
        const p = a.get(tp, TYPES.PLT), t = texRGBA(m.data, p && p.data), c = document.createElement('canvas');
        c.width = t.w; c.height = t.h;
        c.getContext('2d').putImageData(new ImageData(new Uint8ClampedArray(t.rgba.buffer.slice(t.rgba.byteOffset, t.rgba.byteOffset + t.rgba.length)), t.w, t.h), 0, 0);
        V.tex.set(tp, { canvas: c, w: t.w, h: t.h, arc: arcPath });
      } catch (e) { console.warn('menu texture', tp, e); }
    }
  }

  // ---------------------------------------------------------------------------------------------- drawing
  const SW = () => (V.aspect === '16:9' ? 854 : 640), OX = () => (V.aspect === '16:9' ? 107 : 0);
  const rgba = c => `rgba(${c[0]},${c[1]},${c[2]},${(c[3] / 255).toFixed(3)})`;
  const white = cs => cs.every(c => c[0] === 255 && c[1] === 255 && c[2] === 255);
  function tinted(t, p) {
    const [u0, v0, u1, v1] = p.uv, w = Math.max(1, Math.abs(u1 - u0)), h = Math.max(1, Math.abs(v1 - v0));
    const c = document.createElement('canvas');
    c.width = w; c.height = h;
    const g = c.getContext('2d');
    g.drawImage(t.canvas, Math.min(u0, u1), Math.min(v0, v1), w, h, 0, 0, w, h);
    if (!white(p.colors)) {
      // the corner colours as a top-to-bottom gradient, multiplied, the texture's alpha kept
      const grd = g.createLinearGradient(0, 0, 0, h), top = p.colors[0].map((v, k) => (v + p.colors[1][k]) / 2), bot = p.colors[2].map((v, k) => (v + p.colors[3][k]) / 2);
      grd.addColorStop(0, rgba([...top.slice(0, 3), 255])); grd.addColorStop(1, rgba([...bot.slice(0, 3), 255]));
      g.globalCompositeOperation = 'multiply'; g.fillStyle = grd; g.fillRect(0, 0, w, h);
      g.globalCompositeOperation = 'destination-in'; g.drawImage(t.canvas, Math.min(u0, u1), Math.min(v0, v1), w, h, 0, 0, w, h);
    }
    return c;
  }
  function draw() {
    const cv = $('menuCanvas'), C = V.cur;
    if (!cv || !C) return;
    const box = cv.parentElement.getBoundingClientRect(), W = SW(), H = 480, dpr = Math.min(2, window.devicePixelRatio || 1);
    const k = Math.max(0.1, Math.min(box.width / W, box.height / H));
    cv.width = Math.round(W * k * dpr); cv.height = Math.round(H * k * dpr);
    cv.style.width = Math.round(W * k) + 'px'; cv.style.height = Math.round(H * k) + 'px';
    V.view = { k: k * dpr, ox: OX() };
    const g = cv.getContext('2d');
    g.setTransform(1, 0, 0, 1, 0, 0);
    g.fillStyle = '#000'; g.fillRect(0, 0, cv.width, cv.height);
    const cache = new Map(), panes = C.lsp.panes, s = V.view.k;
    V.quads = [];
    for (const p of panes) {
      if (!paneShown(panes, p.index) || (!V.showDummy && isDummy(p))) continue;
      const m = paneMatrix(panes, p.index, cache);
      g.setTransform(m[0] * s, m[1] * s, m[2] * s, m[3] * s, (m[4] + V.view.ox) * s, m[5] * s);
      // mirrored rectangles or texture windows draw flipped
      const fx = Math.sign(p.rect[2] - p.rect[0] || 1) * Math.sign(p.uv[2] - p.uv[0] || 1), fy = Math.sign(p.rect[3] - p.rect[1] || 1) * Math.sign(p.uv[3] - p.uv[1] || 1);
      const x0 = Math.min(p.rect[0], p.rect[2]), y0 = Math.min(p.rect[1], p.rect[3]), w = Math.abs(p.rect[2] - p.rect[0]), h = Math.abs(p.rect[3] - p.rect[1]);
      const alpha = p.colors.reduce((n, c) => n + c[3], 0) / 4 / 255;
      if (p.kind === 0 || p.kind === 1) {
        const grd = g.createLinearGradient(0, y0, 0, y0 + h);
        grd.addColorStop(0, rgba(p.colors[0])); grd.addColorStop(1, rgba(p.colors[2]));
        g.fillStyle = grd; g.fillRect(x0, y0, w, h);
      } else if ((p.kind === 2 || p.kind === 3) && p.texture) {
        const t = V.tex.get(p.texture);
        if (t) {
          g.globalAlpha = alpha;
          if (fx < 0 || fy < 0) { g.save(); g.translate(x0 + w / 2, y0 + h / 2); g.scale(fx, fy); g.drawImage(tinted(t, p), -w / 2, -h / 2, w, h); g.restore(); }
          else g.drawImage(tinted(t, p), x0, y0, w, h);
          g.globalAlpha = 1;
        }
        else { g.strokeStyle = 'rgba(255,90,98,.7)'; g.lineWidth = 1 / s; g.strokeRect(x0, y0, w, h); }
      }
      if (p.kind !== 4 && w && h) V.quads.push({ i: p.index, m, rect: [x0, y0, x0 + w, y0 + h] });
      if (V.showFrames && p.kind !== 4) { g.strokeStyle = 'rgba(230,180,80,.55)'; g.lineWidth = 1 / s; g.strokeRect(x0, y0, w, h); }
      if (p.index === V.sel) { g.strokeStyle = '#ffd34d'; g.lineWidth = 2.5 / s; g.strokeRect(x0, y0, w, h); }
    }
    g.setTransform(1, 0, 0, 1, 0, 0);
    if (V.aspect === '16:9') { g.strokeStyle = 'rgba(255,255,255,.18)'; g.setLineDash([6, 6]); g.strokeRect(107 * s, 0, 640 * s, 480 * s); g.setLineDash([]); }
  }

  // ---------------------------------------------------------------------------------------------- picking + info
  function pick(ev) {
    const cv = $('menuCanvas'), r = cv.getBoundingClientRect(), dpr = cv.width / r.width;
    const sx = (ev.clientX - r.left) * dpr / V.view.k - V.view.ox, sy = (ev.clientY - r.top) * dpr / V.view.k;
    for (let k = V.quads.length - 1; k >= 0; k--) {
      const q = V.quads[k], [a, b, c, d, e, f] = q.m, det = a * d - b * c;
      if (!det) continue;
      const lx = (d * (sx - e) - c * (sy - f)) / det, ly = (-b * (sx - e) + a * (sy - f)) / det;
      const [x0, y0, x1, y1] = q.rect;
      if (lx >= Math.min(x0, x1) && lx <= Math.max(x0, x1) && ly >= Math.min(y0, y1) && ly <= Math.max(y0, y1)) { select(q.i); return; }
    }
    select(-1);
  }
  function select(i) { V.sel = i; draw(); info(); }
  function info() {
    const C = V.cur, box = $('menuInfo');
    if (!C) { box.innerHTML = ''; return; }
    const p = C.lsp.panes[V.sel];
    let html = '';
    if (p) {
      const t = p.texture && V.tex.get(p.texture);
      html += `<div class="side-head"><b>${esc(p.name)}</b><button class="iconbtn" type="button" id="menuSelClose" aria-label="Lepas pilihan">${icon('x')}</button></div>
        <span class="xs muted">${esc(PANE_KINDS[p.kind] || 'jenis ' + p.kind)} · ${p.rect[2] - p.rect[0]}×${p.rect[3] - p.rect[1]} px · posisi ${p.pos.map(v => Math.round(v)).join(', ')}${p.rot ? ` · putar ${Math.round(p.rot)}°` : ''}${p.scale[0] !== 1 || p.scale[1] !== 1 ? ` · skala ${p.scale.map(v => v.toFixed(2)).join('×')}` : ''}</span>`;
      if (p.texture) {
        html += `<span class="xs mono">${esc(p.texture)}</span><span class="xs muted">jendela tekstur ${p.uv.join(', ')}${t ? ` dari ${t.w}×${t.h}` : ' (tekstur tidak ditemukan)'}</span>`;
        if (t) html += `<canvas id="menuTexThumb" class="menu-thumb" aria-label="Tekstur dengan jendela pane"></canvas>
          <div class="row"><button id="menuEditTex" class="btn primary sm" type="button">${icon('palette')}Edit tekstur</button></div>`;
      }
      html += `<span class="xs">Warna sudut: ${p.colors.map(c => `<span class="swatch" style="background:${rgba(c)}" title="${c.join(', ')}"></span>`).join('')}</span>`;
    } else html += `<div class="side-head"><b>${esc(short(C.L.name))}</b></div><span class="xs muted mono">${esc(C.L.arc)}</span>
      <p class="small muted">Klik sebuah bagian di layar untuk melihat teksturnya, atau pilih dari daftar.</p>`;
    // the pane tree
    const depth = i => { let n = 0; for (let k = C.lsp.panes[i].parent; k >= 0 && n < 32; k = C.lsp.panes[k].parent) n++; return n; };
    html += '<b class="small">Pane</b><ol class="pane-tree">' + C.lsp.panes.map(q => `<li><button type="button" data-pane="${q.index}" class="${q.index === V.sel ? 'on' : ''}${paneShown(C.lsp.panes, q.index) ? '' : ' off'}" style="padding-left:${6 + depth(q.index) * 12}px">${esc(q.name || '-')}<span class="muted"> ${q.kind === 4 ? '' : q.texture ? '▣' : '■'}</span></button></li>`).join('') + '</ol>';
    box.innerHTML = html;
    box.querySelectorAll('[data-pane]').forEach(b => { b.onclick = () => select(+b.dataset.pane); });
    if ($('menuSelClose')) $('menuSelClose').onclick = () => select(-1);
    if (p && $('menuTexThumb')) {
      const t = V.tex.get(p.texture), c = $('menuTexThumb'), k = Math.min(1, 280 / t.w);
      c.width = t.w * k; c.height = t.h * k;
      const g = c.getContext('2d');
      g.drawImage(t.canvas, 0, 0, c.width, c.height);
      g.strokeStyle = '#ffd34d'; g.lineWidth = 2;
      g.strokeRect(Math.min(p.uv[0], p.uv[2]) * k, Math.min(p.uv[1], p.uv[3]) * k, Math.abs(p.uv[2] - p.uv[0]) * k, Math.abs(p.uv[3] - p.uv[1]) * k);
      $('menuEditTex').onclick = () => S.allTex.focus(short(p.texture), t.arc);
    }
  }

  // ---------------------------------------------------------------------------------------------- wiring
  $('menuPick').onchange = () => { if ($('menuPick').value !== '') open(+$('menuPick').value); };
  let st;
  $('menuSearch').addEventListener('input', () => { clearTimeout(st); st = setTimeout(fillPicker, 200); });
  $('menuAspect').onchange = () => { V.aspect = $('menuAspect').value; draw(); };
  $('menuFrames').onchange = () => { V.showFrames = $('menuFrames').checked; draw(); };
  $('menuDummy').onchange = () => { V.showDummy = $('menuDummy').checked; draw(); };
  $('menuTr').onchange = () => { V.translated = $('menuTr').checked; if (V.cur) open(V.cur.i); };
  $('menuCanvas').addEventListener('click', pick);
  new ResizeObserver(() => draw()).observe($('menuCanvas').parentElement);
  registerView('menu', { enter });
  /** an edited texture: redraw when this layout uses it */
  S.addTextureListener(async member => { if (V.cur && V.cur.lsp.panes.some(p => p.texture === member)) { await reload(); } });
  async function reload() { if (!V.cur) return; const { arc, from } = await arcFor(V.cur.L.arc); V.cur.arc = arc; V.cur.from = from; await loadTextures(); draw(); info(); }
  return {
    state: V,
    refresh: async paths => { if (V.cur && [...paths].some(p => p === V.cur.L.arc || [...V.tex.values()].some(t => t.arc === p))) await reload(); },
    baseChanged: () => { V.patchCache.clear(); $('menuTrRow').hidden = !S.basePatch; if (V.cur) open(V.cur.i); },
  };
}
