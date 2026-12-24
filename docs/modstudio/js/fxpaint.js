// A still picture of an effect (EFL) on a 2D canvas: every layer's atlas cell in its own colours, at its place, seen from the
// front. An approximation for choosing and recolouring (no movement, no 3D models), not the game's own drawing.
import { readEfl, readEan, colourAt } from './fx.js';
import { f32 } from './bin.js';
import { TYPES } from './arc.js';
import { texRGBA } from './tex.js';

const TEXTURED = new Set([0, 1, 2, 6, 12, 15, 20, 23]);
const avg = (d, e) => { const a = colourAt(d, e.colours[0]), b = colourAt(d, e.colours[1]); return a.map((v, i) => (v + b[i]) / 2); };

/** arcs(): the ARCs to look in, first the character's own, then the shared one */
export function createPainter(arcs) {
  const tex = new Map(), ean = new Map(), tint = new Map();
  const find = (name, type) => { for (const a of arcs()) { const m = a.get(name, type); if (m) return { m, a }; } return null; };
  function texture(name) {
    const f = name && find(name, TYPES.TEX);
    if (!f) return null;
    const c = tex.get(name);
    if (c && c.of === f.m.data) return c;
    let t = null;
    try { const p = f.a.get(name, TYPES.PLT), r = texRGBA(f.m.data, p && p.data, 0); t = { of: f.m.data, rgba: r.rgba, w: r.w, h: r.h, fmt: r.tex.fmt }; } catch { t = { of: f.m.data, rgba: null }; }
    tex.set(name, t);
    for (const k of [...tint.keys()]) if (k.startsWith(name + '|')) tint.delete(k);
    return t;
  }
  function cell(name, c) {
    const f = name && find(name, TYPES.EAN);
    if (!f || !c) return null;
    if (!ean.has(name)) { try { ean.set(name, readEan(f.m.data)); } catch { ean.set(name, []); } }
    const g = ean.get(name)[c.group];
    return g && g.frames[Math.min(g.frames.length - 1, c.first + (c.range >> 1))] || null;
  }
  /** the atlas cell with a colour multiplied in, as a small canvas */
  function sprite(e, col) {
    const t = texture(e.tex);
    if (!t || !t.rgba) return null;
    const [x, y, w, h] = cell(e.ean, e.cell) || [0, 0, t.w, t.h];
    if (!w || !h || x + w > t.w || y + h > t.h) return null;
    const key = `${e.tex}|${x},${y},${w},${h}|${col.map(v => v >> 2)}|${e.sub}`;
    if (tint.has(key)) return tint.get(key);
    const step = Math.max(1, Math.ceil(Math.max(w, h) / 96)), W = Math.max(1, (w / step) | 0), H = Math.max(1, (h / step) | 0);
    const cv = document.createElement('canvas'), g = cv.getContext('2d');
    cv.width = W; cv.height = H;
    const im = g.createImageData(W, H), o = im.data;
    for (let j = 0; j < H; j++) for (let i = 0; i < W; i++) {
      const s = ((y + j * step) * t.w + x + i * step) * 4, q = (j * W + i) * 4, r = t.rgba;
      if (e.sub) {                                      // takes its colour away: shown as black by that amount
        o[q + 3] = Math.max(r[s] * col[0], r[s + 1] * col[1], r[s + 2] * col[2]) / 255;
      } else { o[q] = r[s] * col[0] / 255; o[q + 1] = r[s + 1] * col[1] / 255; o[q + 2] = r[s + 2] * col[2] / 255; o[q + 3] = r[s + 3] * col[3] / 255; }
    }
    g.putImageData(im, 0, 0);
    const out = { cv, w, h };
    tint.set(key, out);
    if (tint.size > 4000) tint.clear();
    return out;
  }

  /** mask: only the element groups of one call; only: Set of element numbers; bright: faint ones (dust) are lit up */
  function paint(canvas, d, { mask = 0xFFFFFFFF, only = null, bright = false } = {}) {
    let g = canvas.getContext('2d');
    const top = g, CW = canvas.width, CH = canvas.height;
    g.globalCompositeOperation = 'source-over'; g.globalAlpha = 1;
    const bg = g.createRadialGradient(CW / 2, CH * 0.55, 0, CW / 2, CH * 0.55, Math.max(CW, CH) * 0.7);
    bg.addColorStop(0, '#2a2d38'); bg.addColorStop(1, '#101218');
    g.fillStyle = bg; g.fillRect(0, 0, CW, CH);
    let E;
    try { E = readEfl(d); } catch { return 0; }
    const items = [];
    for (const e of E.els) {
      if (!e.mask || !(e.mask & mask) || (only && !only.has(e.k))) continue;
      const col = avg(d, e), b = e.body, it = { e, col, x: e.pos[0], y: e.pos[1], a: 0 };
      if (TEXTURED.has(e.type)) {
        it.sp = sprite(e, col);
        const s = Math.min(40, Math.abs(e.size) || 1) + Math.abs(f32(d, b + 0x24)) / 2;
        if (it.sp) { it.w = it.sp.w * s; it.h = it.sp.h * s; }
        if (e.type === 1 && d[b + 0x130] === 4 && e.bodySize >= 0x1B4) {
          const len = Math.abs(f32(d, b + 0x1A8)), wide = Math.abs(f32(d, b + 0x140));
          it.a = -f32(d, b + 0x180); it.h = len || 60; it.w = Math.min(it.h, wide || it.h / 8);
          it.x += Math.sin(it.a) * it.h / 2; it.y += Math.cos(it.a) * it.h / 2;
        }
        if (e.type === 2) it.h *= 0.4;
      } else {
        const r = e.type === 10 ? Math.min(400, f32(d, b + 0x50)) * 0.4 : 70 * Math.min(6, Math.abs(e.size) || 1);
        it.glow = true; it.w = it.h = r * 2; if (e.type !== 5 && e.type !== 8 && e.type !== 14) it.weak = 0.35;
      }
      if (![it.x, it.y, it.w, it.h, it.a].every(Number.isFinite) || !it.w || !it.h) continue;
      items.push(it);
    }
    if (!items.length) return 0;
    // the picture's frame: where most of the layers are (a few giants would shrink the rest to dots)
    const ext = (get, half) => { const v = items.map(i => [get(i) - half(i) / 2, get(i) + half(i) / 2]); const lo = v.map(q => q[0]).sort((p, q) => p - q), hi = v.map(q => q[1]).sort((p, q) => p - q);
      return [lo[(lo.length * 0.12) | 0], hi[Math.min(hi.length - 1, (hi.length * 0.88) | 0)]]; };
    const [x0, x1] = ext(i => i.x, i => Math.min(i.w, 500)), [y0, y1] = ext(i => i.y, i => Math.min(i.h, 500));
    const z = Math.min(CW / Math.max(30, x1 - x0), CH / Math.max(30, y1 - y0)) * 0.86, cx = (x0 + x1) / 2, cy = (y0 + y1) / 2;
    const rank = i => (i.e.sub ? 0 : i.e.blend === 1 ? 1 : 2);
    items.sort((p, q) => rank(p) - rank(q) || q.w * q.h - p.w * p.h);
    const many = Math.min(1, 14 / items.length);
    if (bright) { const c = document.createElement('canvas'); c.width = CW; c.height = CH; g = c.getContext('2d', { willReadFrequently: true }); }
    for (const i of items) {
      g.save();
      g.globalCompositeOperation = i.e.sub || i.e.blend === 1 ? 'source-over' : 'lighter';
      g.globalAlpha = Math.max(0.12, many) * (i.weak || 1);
      g.translate(CW / 2 + (i.x - cx) * z, CH / 2 - (i.y - cy) * z);
      if (i.a) g.rotate(i.a);
      const w = Math.max(2, i.w * z), h = Math.max(2, i.h * z);
      if (i.sp) g.drawImage(i.sp.cv, -w / 2, -h / 2, w, h);
      else if (i.glow) {
        const [r, gg, b, a] = i.col.map(Math.round), q = g.createRadialGradient(0, 0, 0, 0, 0, w / 2);
        q.addColorStop(0, `rgba(${r},${gg},${b},${(a / 255 * 0.8).toFixed(2)})`); q.addColorStop(1, `rgba(${r},${gg},${b},0)`);
        g.fillStyle = q; g.fillRect(-w / 2, -h / 2, w, h);
      }
      g.restore();
    }
    if (bright) {
      const im = g.getImageData(0, 0, CW, CH), p = im.data, lum = [];
      for (let i = 0; i < p.length; i += 16) { const v = Math.max(p[i], p[i + 1], p[i + 2]) * p[i + 3] / 255; if (v > 1) lum.push(v); }
      const hi = lum.sort((a, b) => a - b)[(lum.length * 0.97) | 0] || 255, k = Math.min(8, Math.max(1, 190 / hi));
      if (k > 1) { const ka = Math.min(k, 6); for (let i = 0; i < p.length; i += 4) { const a = p[i + 3]; if (!a) continue; const na = Math.min(255, a * ka), c = k * a / na; p[i + 3] = na; for (let j = 0; j < 3; j++) p[i + j] = Math.min(255, p[i + j] * c); } g.putImageData(im, 0, 0); }
      top.drawImage(g.canvas, 0, 0);
    }
    return items.length;
  }
  return { paint, texture };
}

/** the layers people think in: elements of the same kind, picture and colours together */
export function layersOf(d) {
  const by = new Map();
  for (const e of readEfl(d).els) {
    const c = colourAt(d, e.colours[0]), key = [e.type, e.tex || e.model, e.cell ? `${e.cell.group}.${e.cell.first}` : '', c.join(), e.sub, e.mask ? 1 : 0].join('|');
    let l = by.get(key);
    if (!l) by.set(key, l = { type: e.type, tex: e.tex, model: e.model, rgba: c, sub: e.sub, off: !e.mask, els: new Set() });
    l.els.add(e.k);
  }
  return [...by.values()].sort((a, b) => b.els.size - a.els.size);
}
/** the colours that stand for an effect: the strongest few of its layers */
export function mainColours(d, n = 4) {
  const w = new Map();
  for (const e of readEfl(d).els) {
    if (!e.mask || e.sub) continue;
    const c = avg(d, e), hi = Math.max(...c.slice(0, 3)), lo = Math.min(...c.slice(0, 3));
    const k = c.slice(0, 3).map(v => Math.min(255, Math.round(v / 32) * 32)).join();
    w.set(k, (w.get(k) || 0) + (hi - lo) / 255 * 3 + hi / 510);
  }
  return [...w].sort((a, b) => b[1] - a[1]).slice(0, n).map(([k]) => k.split(',').map(Number));
}
