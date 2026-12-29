// The three tools of the Model 3D panel that change the shape of the open model itself, each a small mode that takes the
// panel over until it is closed:
//   Ringankan   - fewer triangles (m3dlight.js), previewed while the slider moves, with the size before and after
//   Edit bentuk - brushes that pull, smooth, swell and shrink the surface, and delete triangles (sculpt.js)
//   Kuas bobot  - how much a bone moves the surface, painted while a motion or a pose shows the result (weights.js)
// They work on the parts' own vertices (objmesh.js), and what they write goes into the mod as one undo step, also into
// the same model in other files of the mod (a stage's own copy). The 3D view keeps its camera, motion and weapons.
import * as THREE from 'three';
import { TYPES, Arc } from './arc.js';
import { equalBytes } from './bin.js';
import { geometryOf } from './objmesh.js';
import { readModel } from './mdl0doc.js';
import { Lighten, loadSimplifier, heavyFrom, cornersOf, cornersMany } from './m3dlight.js';
import { Sculpt } from './sculpt.js';
import { WeightPaint, rounded, STEP } from './weights.js';
import { BODY, SIDED } from './anim.js';
import { ROSTER_DIR } from './sb3umod.js';
import { ownerOf } from './skillmodels.js';
import { isWorkPath } from './roster.js';
import { BrushInput, BrushRing, Marks, rayAt, sides } from './brush.js';
import { esc, icon } from './shell.js';

const $ = id => document.getElementById(id);
const short = n => n.split('\\').pop();
const num = n => Math.round(n).toLocaleString('id-ID');
const kb = n => num(Math.ceil(n / 1024));

export function initTools(ctx) {
  const { S, busy, busyText, getArc, record, renderEdits, refreshShapes, openModel, setSheet, toast, toastErr, afterEditToast } = ctx;
  const T = { on: null, tools: {}, writing: false };

  // ---------------------------------------------------------------------------------------------- the open model
  const bytesNow = async () => { const v = S.view; return (await getArc(v.path)).get(v.rmd, TYPES.RMD).data; };
  /** {size, corners} of the game's own model; size 0 = a model the mod added */
  async function original(path = S.view.path, rmd = S.view.rmd) {
    const d = S.game.has(path) && await S.game.read(path), m = d && Arc.parse(d).get(rmd, TYPES.RMD);
    return m ? { size: m.size, corners: cornersOf(readModel(m.data)) } : { size: 0, corners: 0 };
  }
  /**
   * new bytes of the open model into the mod, one undo step. Other files of the mod that hold the very same model (the
   * second costume's file, a stage's copy) get it too. The game's own copies follow when the mod is exported.
   */
  async function putModel(label, note, bytes) {
    const v = S.view;
    await record(label, async () => {
      const was = await bytesNow(), paths = [v.path];
      for (const [p, a] of S.edits) { const m = p !== v.path && ownerOf(p) === ownerOf(v.path) && a.get(v.rmd, TYPES.RMD); if (m && equalBytes(m.data, was)) paths.push(p); }
      for (const p of paths) {
        if (!S.edits.has(p)) S.edits.set(p, Arc.parse(await S.game.read(p)));
        S.edits.get(p).get(v.rmd, TYPES.RMD).setData(bytes);
        const n = S.notes.get(p) || new Map(), key = v.rmd + ':' + TYPES.RMD, old = n.get(key);
        if (!old || !old.split('; ').includes(note)) n.set(key, old ? old + '; ' + note : note);
        S.notes.set(p, n);
      }
    });
    renderEdits();
  }
  /** show what the mod holds now */
  async function refresh() { if (!await refreshShapes()) await openModel(S.view.path, S.view.rmd, { keepTab: true }); }

  // ---------------------------------------------------------------------------------------------- open / close a tool
  async function openTool(name) {
    if (!S.view) { toast('Buka modelnya dulu (karakter atau senjata).'); return; }
    if (T.on) await leave();
    const done = busy('Menyiapkan…');
    try {
      await new Promise(r => setTimeout(r, 30));                         // the busy line is drawn first
      await T.tools[name].open();
      T.on = name;
      $('tab-m3d').classList.add('tooling');
      document.querySelectorAll('.m3d-toolpane').forEach(p => { p.hidden = p.dataset.pane !== name; });
      $('tab-m3d').scrollTop = 0;
      setSheet('half');
    } catch (e) { toastErr(e, 'Alat ini tidak bisa dibuka'); await refresh(); } finally { done(); }
  }
  /** back to the panel; what is not in the mod yet is dropped */
  async function leave() {
    if (!T.on) return;
    const t = T.tools[T.on];
    T.on = null;
    $('tab-m3d').classList.remove('tooling');
    document.querySelectorAll('.m3d-toolpane').forEach(p => { p.hidden = true; });
    try { await t.close(); } catch (e) { toastErr(e); }
  }
  /** the panel was drawn again (another model, undo): the tool starts again on what is there now */
  async function modelOpened() {
    if (!T.on || T.writing) return;
    try { await T.tools[T.on].open(true); } catch (e) { toastErr(e); await leave(); }
  }
  document.querySelectorAll('.m3d-tool').forEach(b => { b.onclick = () => openTool(b.dataset.tool); });
  document.querySelectorAll('.m3d-toolpane [data-close]').forEach(b => { b.onclick = () => leave(); });

  /** the part under a point of the 3D view, or null */
  const partAt = (x, y) => { const h = S.viewer.pick(x, y); return h ? h.mesh.userData.object.name : null; };
  let flashT = 0;
  /** the named part lights up for a moment */
  function flash(name) {
    clearTimeout(flashT);
    S.viewer.highlight(S.viewer.meshes.filter(m => m.userData.object.name === name));
    flashT = setTimeout(() => S.viewer.highlight(null), 700);
  }
  const pick = (x, y) => { if (!T.on) return false; const t = T.tools[T.on]; if (t.pick) t.pick(x, y); return true; };

  // ============================================================================================== Ringankan
  const L = { li: null, base: null, plan: null, bytes: null, limit: 0, was: 0, timer: 0 };
  const light = T.tools.light = {
    async open(again = false) {
      const data = await bytesNow(), lib = await loadSimplifier();
      const keep = again ? $('lightPart').value : '*';
      L.li = new Lighten(data, lib);
      L.was = data.length;
      L.orig = await original();
      L.limit = L.orig.size ? heavyFrom(L.orig.size) : 0;
      L.shapes = new Map(L.li.meshes.map((m, k) => [m.name, geometryOf(L.li.E, m)]));
      S.viewer.setShapes(L.shapes);
      const names = L.li.meshes.map(m => m.name);
      $('lightPart').innerHTML = '<option value="*">Semua bagian</option>' + names.map((n, k) => `<option value="${esc(n)}">${esc(n)} (${num(L.li.triangles(k))} segitiga${L.li.drawn[k] ? '' : ', disembunyikan'})</option>`).join('');
      $('lightPart').value = keep === '*' || names.includes(keep) ? keep : '*';
      const hidden = L.li.drawn.reduce((n, d, k) => n + (d ? 0 : L.li.triangles(k)), 0);
      $('lightDropRow').hidden = !hidden || !L.li.drawn.some(Boolean);
      $('lightDropN').textContent = num(hidden);
      $('lightDrop').checked = false;
      $('lightKeep').value = 100; $('lightLines').checked = false;
      show();
    },
    close() {
      clearTimeout(L.timer);
      for (const m of S.viewer.meshes) m.material.wireframe = false;
      L.li = L.plan = L.bytes = L.shapes = null;
      if (S.view) S.viewer.setShapes(new Map(S.view.model.objects.map(o => [o.name, o.geometry])));
    },
    pick(x, y) {
      const n = partAt(x, y);
      if (!n) return;
      $('lightPart').value = $('lightPart').value === n ? '*' : n;       // a second tap: all of them again
      if ($('lightPart').value === n) flash(n);
      show();
    },
  };
  /** the parts the slider is about */
  const chosen = () => { const v = $('lightPart').value, all = L.li.meshes.map((_, k) => k); return v === '*' ? all.filter(k => L.li.drawn[k]) : all.filter(k => L.li.meshes[k].name === v); };
  const dropped = () => ($('lightDrop').checked && !$('lightDropRow').hidden ? L.li.meshes.map((_, k) => k).filter(k => !L.li.drawn[k]) : []);
  /** the shapes of a plan in the 3D view (null = as the model is now) */
  function drawPlan(plan) {
    const g = new Map();
    for (const [n, s] of L.shapes) { const k = L.li.meshes.findIndex(m => m.name === n), index = plan && plan.get(k); g.set(n, index ? { ...s, index } : s); }
    S.viewer.setShapes(g);
  }
  function show() {
    if (!L.li) return;
    const keep = +$('lightKeep').value;
    $('lightKeepOut').textContent = keep + '%';
    L.plan = L.li.plan(chosen(), keep / 100);
    drawPlan(L.plan);
    L.bytes = null;
    numbers();
    clearTimeout(L.timer);
    L.timer = setTimeout(measure, 160);
  }
  /** the size is the real one: the model is written as it would go into the mod */
  function measure() { if (!L.li) return; try { L.bytes = L.li.bytes(L.plan, dropped()); } catch (e) { toastErr(e); return; } numbers(); }
  function numbers() {
    const all = L.li.triangles(), drop = dropped();
    let now = 0;
    L.li.meshes.forEach((m, k) => { if (!drop.includes(k)) now += (L.plan.get(k) || m.index).length / 3; });
    const n = L.bytes && L.bytes.length;
    const box = (label, a, b, unit, part) => `<div class="m3d-meter"><span>${label}</span><b>${a} → ${b}${unit}</b><i style="--p:${Math.max(2, Math.round(100 * Math.min(1, part)))}%"></i></div>`;
    $('lightNumbers').innerHTML = box('Segitiga', num(all), num(now), '', now / Math.max(1, all)) + box('Ukuran model', kb(L.was), n ? kb(n) : '…', ' KB', n ? n / L.was : 1);
    const st = $('lightState'), over = L.limit && n && n >= L.limit;
    if (n) {
      st.className = 'm3d-state ' + (over ? 'w' : 'k');
      st.innerHTML = !L.limit ? 'Model ini tidak ada di game asli, jadi tidak ada ukuran pembandingnya.'
        : over ? `${icon('triangle-alert')}<span><b>Masih berat.</b> Kurangi ${kb(n - L.limit + 1)} KB lagi supaya tanda "Model berat" hilang.</span>`
          : L.was >= L.limit ? `${icon('circle-check')}<span><b>Tanda "Model berat" hilang.</b>${cornersMany(L.li.corners, L.orig.corners) ? ' Titiknya masih lebih dari 2 kali aslinya. Makin sedikit, makin ringan di HP.' : ''}</span>`
            : `${icon('circle-check')}<span>Model ini tidak termasuk berat.</span>`;
    }
    $('lightFit').hidden = !(L.limit && L.was >= L.limit);
    $('lightApply').disabled = !n || (n >= L.was && now === all);
  }
  $('lightKeep').addEventListener('input', show);
  $('lightPart').addEventListener('change', () => { if ($('lightPart').value !== '*') flash($('lightPart').value); show(); });
  $('lightDrop').addEventListener('change', show);
  $('lightLines').addEventListener('change', () => { for (const m of S.viewer.meshes) m.material.wireframe = $('lightLines').checked; });
  // held down: the model as it is now, to compare
  const hold = on => { if (L.li) drawPlan(on ? null : L.plan); };
  for (const [ev, on] of [['pointerdown', true], ['pointerup', false], ['pointerleave', false], ['pointercancel', false]]) $('lightHold').addEventListener(ev, () => hold(on));
  $('lightHold').addEventListener('keydown', e => { if ((e.key === ' ' || e.key === 'Enter') && !e.repeat) { e.preventDefault(); e.stopPropagation(); hold(true); } });
  $('lightHold').addEventListener('keyup', () => hold(false));
  $('lightHold').addEventListener('contextmenu', e => e.preventDefault());

  $('lightFit').onclick = async () => {
    const done = busy('Mencari ukuran yang pas…');
    try {
      // a little below the limit, so a small edit afterwards does not bring the sign back
      const r = await L.li.fitBelow(chosen(), Math.floor(L.limit * 0.98), dropped(), 0.05, async i => { busyText(`Mencari ukuran yang pas… ${i}`); await new Promise(f => setTimeout(f, 0)); });
      if (!r) { toast('Bagian ini saja belum cukup. Pilih "Semua bagian", atau buang bagian yang disembunyikan.', { kind: 'err' }); return; }
      $('lightKeep').value = Math.floor(100 * r.keep);
      show();
    } catch (e) { toastErr(e); } finally { done(); }
  };
  $('lightApply').onclick = async () => {
    const done = busy('Meringankan model…');
    try {
      clearTimeout(L.timer);
      if (!L.bytes) measure();
      const bytes = L.bytes, t0 = L.li.triangles();
      let t1 = 0;
      const drop = dropped();
      L.li.meshes.forEach((m, k) => { if (!drop.includes(k)) t1 += (L.plan.get(k) || m.index).length / 3; });
      const note = t1 === t0 ? `dirapikan (${kb(L.was)} → ${kb(bytes.length)} KB)` : `diringankan (${num(t0)} → ${num(t1)} segitiga)`;
      await leave();
      await putModel(`Ringankan ${short(S.view.rmd)}`, note, bytes);
      await refresh();
      afterEditToast(`${short(S.view.rmd)} ${note}`);
    } catch (e) { toastErr(e, 'Model tidak bisa diringankan'); } finally { done(); }
  };

  // ============================================================================================== brushes
  // Edit bentuk works on the model at rest: the motion waits, the weapons are put away, and both come back afterwards.
  const B = { input: null, ring: null, marks: null, rest: null, size: 30, tool: null };
  const flipX = v => [-v[0], v[1], v[2]];
  function brushes() {
    if (B.input) return;
    B.ring = new BrushRing(S.viewer); B.marks = new Marks(S.viewer);
    const now = () => T.on && T.tools[T.on].brush;
    B.input = new BrushInput(S.viewer, {
      on: () => !!now() && now().on(), hit: (x, y) => now().hit(x, y), start: (h, x, y) => now().start(h, x, y), frame: (x, y, dt) => now() && now().frame(x, y, dt),
      end: () => now() && now().end(), cancel: () => now() && now().cancel(), hover: (x, y) => { if (x === null || !now()) B.ring.show(null); else { const h = now().hit(x, y); ringAt(h, now().radius(), now().mirror()); } },
    });
  }
  function ringAt(h, r, mirror) { B.ring.show(h && (mirror ? [h, { p: flipX(h.p), n: flipX(h.n) }] : [h]), r); }
  const TOOLBAR = ['motionSel', 'playBtn', 'frameSlider', 'wepSel'];
  /** hold: the model at rest, without weapons (twice is fine) */
  function atRest() {
    const V = S.viewer;
    if (!B.rest) B.rest = { off: TOOLBAR.map(id => $(id).disabled) };
    if (V.motion) { Object.assign(B.rest, { motion: V.motion, frame: V.frame, playing: V.playing }); V.playing = false; V.setMotion(null); }
    for (const id of TOOLBAR) $(id).disabled = true;
    document.body.classList.add('at-rest');
    weapons(false);
  }
  const weapons = on => { for (const A of S.viewer.attachments || []) for (const m of A.meshes) m.visible = on; };
  function moving() {
    const V = S.viewer, r = B.rest;
    if (!r) return;
    B.rest = null;
    document.body.classList.remove('at-rest');
    TOOLBAR.forEach((id, i) => { $(id).disabled = r.off[i]; });
    weapons(true);
    if (r.motion && !V.motion) { V.setMotion(r.motion); V.poseAt(r.frame); V.playing = r.playing; }
  }
  /** one finger draws, two turn and zoom */
  function fingers(on) { S.viewer.controls.touches.TWO = on ? THREE.TOUCH.DOLLY_ROTATE : THREE.TOUCH.DOLLY_PAN; }
  /** writes go one after the other, in the order of the strokes */
  let queue = Promise.resolve();
  /** another mod's character (a skin): what isn't edited stays in its place, so the mod carries only the difference */
  const skin = () => ({ keep: S.view.path.startsWith(ROSTER_DIR) && !isWorkPath(S.view.path) });
  function commit(label, note, bytes) {
    T.writing = true;
    queue = queue.then(() => putModel(label, note, bytes)).catch(e => toastErr(e, 'Perubahan tidak masuk ke mod')).finally(() => { T.writing = false; });
    return queue;
  }
  /** the brush's reach in cm from the slider: finer steps for small brushes */
  const reach = (id, size) => Math.max(size * 0.004, size * 0.25 * (+$(id).value / 100) ** 1.8);
  const cm = r => (r < 10 ? r.toFixed(1).replace('.', ',') : Math.round(r)) + ' cm';
  /** points of the brush's way since the last frame: a quick stroke leaves no gaps */
  function way(from, to, px) { const d = Math.hypot(to[0] - from[0], to[1] - from[1]), n = Math.max(1, Math.min(6, Math.ceil(d / Math.max(4, px)))); return Array.from({ length: n }, (_, i) => [from[0] + (to[0] - from[0]) * (i + 1) / n, from[1] + (to[1] - from[1]) * (i + 1) / n]); }
  /** how many pixels r cm are at a point of the model */
  function pixels(p, r) { const V = S.viewer, d = V.camera.position.distanceTo(new THREE.Vector3().fromArray(p)); return r * V.canvas.clientHeight / (2 * d * Math.tan(THREE.MathUtils.degToRad(V.camera.fov / 2))); }

  // ============================================================================================== Edit bentuk
  const E = { s: null, kind: 'pull', power: { pull: 100, smooth: 50, puff: 40, sink: 40 }, plane: null, last: null, on: true };
  const HINT = {
    camera: 'Geser untuk memutar, cubit atau roda untuk zoom.',
    pull: 'Tekan model, lalu geser untuk menariknya.',
    smooth: 'Usap bagian yang kasar atau berlekuk.',
    puff: 'Tekan atau usap untuk menggembungkan.',
    sink: 'Tekan atau usap untuk mengempiskan.',
    cut: 'Usap segitiga yang mau dibuang, lalu ketuk Hapus.',
  };
  const BRUSH = { pull: 'Tarik', smooth: 'Haluskan', puff: 'Kembungkan', sink: 'Kempiskan' };
  const radius = () => reach('sculptSize', E.s.S.size), mirrored = () => $('sculptMirror').checked;
  T.tools.sculpt = {
    async open() {
      brushes();
      E.s = new Sculpt(await bytesNow());
      if (!E.s.S.nt) throw new Error('Tidak ada bagian yang terlihat di model ini.');
      atRest(); fingers(true);
      const names = E.s.S.meshes.map(m => m.name);
      E.seen = sides(S.viewer, names);
      E.shapes = new Map(E.s.S.meshes.map(m => { const g = geometryOf(E.s.E, m); g.pos = m.P; if (g.nrm) g.nrm = m.N; return [m.name, g]; }));   // the brush's own numbers are what is drawn
      S.viewer.setShapes(E.shapes);
      B.marks.show(null); sculptPanel();
    },
    async close() { await queue; B.ring.show(null); B.marks.show(null); fingers(false); moving(); E.s = E.shapes = null; if (S.view) await refresh(); },
    brush: {
      on: () => !!E.s && E.kind !== 'camera',
      radius, mirror: mirrored,
      hit: (x, y) => E.s.S.ray(...rayAt(S.viewer, x, y), E.s.S.P, E.seen),
      start(hit, x, y) {
        const s = E.s; s.begin(); E.last = [x, y]; E.n = 0;
        if (E.kind === 'pull') { s.grab(hit, { r: radius(), mirror: mirrored() }); E.plane = { p: hit.p, n: S.viewer.camera.getWorldDirection(new THREE.Vector3()).toArray(), hit }; ringAt(hit, radius(), mirrored()); }
        if (E.kind === 'cut') { E.n += s.choose(hit, { r: radius(), on: E.on, mirror: mirrored() }); drawMarks(); }
      },
      frame(x, y, dt) {
        const s = E.s, r = radius(), m = mirrored(), power = (E.power[E.kind] || 0) / 100;
        if (E.kind === 'pull') {
          if (E.last[0] === x && E.last[1] === y) return;
          E.last = [x, y];
          const [o, d] = rayAt(S.viewer, x, y), { p, n } = E.plane, k = dot(n, d), t = ((p[0] - o[0]) * n[0] + (p[1] - o[1]) * n[1] + (p[2] - o[2]) * n[2]) / k, to = [0, 1, 2].map(c => (o[c] + d[c] * t - p[c]) * power);
          sculpted(s.pull(to));
          ringAt({ p: p.map((v, c) => v + to[c]), n: E.plane.hit.n }, r, m);
          return;
        }
        const steps = way(E.last, [x, y], 0.3 * (E.px || 30)); E.last = [x, y];
        const changed = new Set();
        let at = null;
        for (const [a, b] of steps) {
          const h = this.hit(a, b); if (!h) continue;
          at = h;
          const f = Math.max(dt, 0.016) / steps.length;
          let l = [];
          if (E.kind === 'cut') { E.n += s.choose(h, { r, on: E.on, mirror: m }); continue; }
          if (E.kind === 'smooth') l = s.smooth(h, { r, amount: power * f * 14, mirror: m });
          else l = s.puff(h, { r, amount: (E.kind === 'puff' ? 1 : -1) * power * f * r * 0.9, mirror: m });
          l.forEach(i => changed.add(i));
        }
        if (at) { E.px = pixels(at.p, r); ringAt(at, r, m); }
        if (E.kind === 'cut') { if (at) drawMarks(); } else sculpted(changed);
      },
      end() {
        const s = E.s;
        if (matchMedia('(pointer: coarse)').matches) B.ring.show(null);
        if (E.kind === 'cut') { cutPanel(); return; }
        if (!s.changed.size) return;
        s.changed.clear();
        commit(`${BRUSH[E.kind]}: ${short(S.view.rmd)}`, 'bentuknya diedit', s.bytes(skin()));
      },
      cancel() { sculpted(E.s.cancel()); B.ring.show(null); if (E.kind === 'cut') { drawMarks(); cutPanel(); } },
    },
  };
  const dot = (a, b) => a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
  function sculpted(points) {
    const s = E.s.S, names = new Set();
    for (const i of points) for (let q = s.vertAt.start[i]; q < s.vertAt.start[i + 1]; q++) names.add(s.meshes[s.vk[s.vertAt.item[q]]].name);
    if (names.size) S.viewer.touchShapes(names);
  }
  function drawMarks() {
    const s = E.s, out = new Float32Array(9 * s.chosen);
    let k = 0;
    for (let t = 0; t < s.S.nt; t++) if (s.sel[t]) for (let c = 0; c < 3; c++, k += 3) out.set(s.S.P.subarray(3 * s.S.tri[3 * t + c], 3 * s.S.tri[3 * t + c] + 3), k);
    B.marks.show(out);
  }
  function sculptPanel() {
    document.querySelectorAll('[data-brush]').forEach(b => b.setAttribute('aria-pressed', String(b.dataset.brush === E.kind)));
    $('sculptHint').textContent = HINT[E.kind];
    $('sculptSizeRow').hidden = E.kind === 'camera';
    $('sculptPowerRow').hidden = !(E.kind in E.power);
    $('sculptMirrorRow').hidden = E.kind === 'camera';
    if (E.kind in E.power) $('sculptPower').value = E.power[E.kind];
    $('sculptSizeOut').textContent = cm(radius()); $('sculptPowerOut').textContent = $('sculptPower').value + '%';
    $('sculptCut').hidden = E.kind !== 'cut';
    if (E.kind !== 'cut') { E.s.clear(); B.marks.show(null); } else cutPanel();
  }
  function cutPanel() {
    const n = E.s.chosen;
    $('cutGo').disabled = $('cutGrow').disabled = $('cutNone').disabled = !n;
    $('cutGoN').textContent = n ? `Hapus ${num(n)} segitiga` : 'Hapus pilihan';
    $('cutAdd').setAttribute('aria-pressed', String(E.on)); $('cutLess').setAttribute('aria-pressed', String(!E.on));
  }
  document.querySelectorAll('[data-brush]').forEach(b => { b.onclick = () => { E.kind = b.dataset.brush; sculptPanel(); B.ring.show(null); }; });
  $('sculptSize').addEventListener('input', () => { $('sculptSizeOut').textContent = cm(radius()); });
  $('sculptPower').addEventListener('input', () => { E.power[E.kind] = +$('sculptPower').value; $('sculptPowerOut').textContent = $('sculptPower').value + '%'; });
  $('cutAdd').onclick = () => { E.on = true; cutPanel(); };
  $('cutLess').onclick = () => { E.on = false; cutPanel(); };
  $('cutNone').onclick = () => { E.s.clear(); drawMarks(); cutPanel(); };
  $('cutGrow').onclick = () => { E.s.grow(); drawMarks(); cutPanel(); };
  $('cutGo').onclick = async () => {
    const s = E.s, n = s.remove();
    if (!n) return;
    S.viewer.setShapes(new Map(s.S.meshes.map((m, i) => { const g = { ...E.shapes.get(m.name), index: s.index(i) }; E.shapes.set(m.name, g); return [m.name, g]; })));
    drawMarks(); cutPanel();
    await commit(`Hapus ${num(n)} segitiga: ${short(S.view.rmd)}`, 'segitiganya dihapus sebagian', s.bytes());
    toast(`${num(n)} segitiga dihapus.`);
  };

  // ============================================================================================== Kuas bobot
  // The motion in the toolbar goes on (it waits while the brush is down); what the brush reaches is measured on the
  // model at rest, so two legs that touch in a pose are still two legs.
  const K = { p: null, kind: 'add', bone: -1, name: '', power: { add: 50, take: 50, smooth: 60 }, shapes: null, heat: null, pos: null, stamp: null };
  const WHINT = {
    camera: 'Geser untuk memutar, cubit atau roda untuk zoom.',
    pick: 'Ketuk model untuk memilih tulang yang paling kuat di titik itu.',
    add: 'Usap: bagian itu makin ikut tulang ini.',
    take: 'Usap: bagian itu makin lepas dari tulang ini.',
    smooth: 'Usap lipatan yang patah supaya bobotnya merata.',
  };
  const WBRUSH = { add: 'Tambah', take: 'Kurangi', smooth: 'Haluskan' };
  /** "Lengan atas kanan · body_j006" */
  function boneTitle(b) {
    const m = /^(body|supp)_j0*(\d+)$/.exec(b.name), nice = m && BODY[+m[2]];
    if (!nice) return b.name;
    return `${nice[0].toUpperCase()}${nice.slice(1)}${SIDED.has(+m[2]) ? (b.x < 0 ? ' kanan' : ' kiri') : ''} · ${b.name}`;   // the model faces +z: its right hand is at -x
  }
  const wRadius = () => reach('wgSize', K.p.S.size), wMirror = () => $('wgMirror').checked;
  T.tools.weights = {
    async open() {
      brushes();
      const p = new WeightPaint(await bytesNow());
      if (p.stiff.every(Boolean)) throw new Error('model ini kaku. Semua titiknya ikut satu tulang, jadi tidak ada bobot yang bisa dicat.');
      K.p = p; K.stamp = null;
      K.seen = sides(S.viewer, p.S.meshes.map(m => m.name));
      K.shapes = p.S.meshes.map(m => geometryOf(p.E, m));
      S.viewer.setShapes(new Map(p.S.meshes.map((m, i) => [m.name, K.shapes[i]])));
      K.heat = p.S.meshes.map(m => new Float32Array(m.nv));
      weapons(false); fingers(true);
      const body = p.bones.filter(b => boneTitle(b) !== b.name), rest = p.bones.filter(b => !body.includes(b)), opt = b => `<option value="${b.i}">${esc(boneTitle(b))}${b.holds ? '' : ' (kosong)'}</option>`;
      $('wgBone').innerHTML = (body.length ? `<optgroup label="Badan">${body.map(opt).join('')}</optgroup>` : '') + (rest.length ? `<optgroup label="Kain, rambut, dan lainnya">${rest.map(opt).join('')}</optgroup>` : '');
      const was = p.bones.find(b => b.name === K.name) || p.bones.find(b => b.holds && b.name === 'body_j006') || p.bones.find(b => b.holds);
      setBone(was.i); weightPanel();
    },
    async close() { await queue; B.ring.show(null); fingers(false); S.viewer.setHeat(null); S.viewer.setMarker(-1); weapons(true); K.p = K.shapes = K.heat = null; if (S.view) await refresh(); },
    brush: {
      on: () => !!K.p && K.kind !== 'camera',
      radius: () => (K.kind === 'pick' ? wRadius() / 4 : wRadius()), mirror: () => K.kind !== 'pick' && wMirror() && !S.viewer.motion,   // the other ring only where both sides stand alike
      /** where the ray meets the model as it stands now, and the same spot on the model at rest */
      hit(x, y) {
        const s = K.p.S, [o, d] = rayAt(S.viewer, x, y), h = s.ray(o, d, posed(), K.seen);
        if (!h) return null;
        const c = [0, 1, 2].map(i => s.tri[3 * h.tri + i]), pos = K.pos, a = [0, 1, 2].map(i => pos.subarray(3 * c[i], 3 * c[i] + 3)), area = (q, u, v) => Math.hypot(...cross(sub(u, q), sub(v, q)));
        const w = [area(h.p, a[1], a[2]), area(h.p, a[2], a[0]), area(h.p, a[0], a[1])], sum = w[0] + w[1] + w[2] || 1;
        h.rest = { ...h, p: [0, 1, 2].map(k => c.reduce((n, q, i) => n + s.P[3 * q + k] * w[i] / sum, 0)) };
        return h;
      },
      start(h, x, y) {
        K.last = [x, y]; K.p.begin(); K.play = S.viewer.playing; S.viewer.playing = false;
        if (K.kind === 'pick') choose(h);
      },
      frame(x, y, dt) {
        if (K.kind === 'pick') return;
        const p = K.p, r = wRadius(), changed = new Set(), steps = way(K.last, [x, y], 0.3 * (K.px || 30));
        K.last = [x, y];
        let at = null;
        for (const [a, b] of steps) {
          const h = this.hit(a, b); if (!h) continue;
          at = h;
          const amount = 1 - (1 - 0.95 * K.power[K.kind] / 100) ** (6 * Math.max(dt, 0.016) / steps.length), o = { bone: K.bone, r, amount, mirror: wMirror() };
          (K.kind === 'add' ? p.add(h.rest, o) : K.kind === 'take' ? p.take(h.rest, o) : p.smooth(h.rest, o)).forEach(i => changed.add(i));
        }
        if (at) { K.px = pixels(at.p, r); ringAt(at, r, this.mirror()); }
        showWeights(changed);
      },
      end() {
        S.viewer.playing = K.play;
        if (matchMedia('(pointer: coarse)').matches) B.ring.show(null);
        const p = K.p;
        if (K.kind === 'pick' || !p.changed.size) return;
        p.changed.clear();
        commit(`Bobot ${WBRUSH[K.kind].toLowerCase()}${K.kind === 'smooth' ? '' : ' ' + K.name}: ${short(S.view.rmd)}`, 'bobot tulangnya dicat', p.bytes(skin()));
      },
      cancel() { S.viewer.playing = K.play; showWeights(K.p.cancel()); B.ring.show(null); },
    },
  };
  const sub = (a, b) => [a[0] - b[0], a[1] - b[1], a[2] - b[2]], cross = (a, b) => [a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]];
  /** the points where the shown pose puts them */
  function posed() {
    const V = S.viewer, s = K.p.S;
    if (K.stamp === V.world && K.pos) return K.pos;
    if (!K.pos || K.pos.length !== s.P.length) K.pos = new Float32Array(s.P.length);
    K.stamp = V.world;
    const M = V.world.map((w, i) => new THREE.Matrix4().fromArray(w).multiply(V.skeleton.boneInverses[i]).elements);
    for (let p = 0; p < s.n; p++) {
      const e = s.vertAt.item[s.vertAt.start[p]], g = K.shapes[s.vk[e]], v = 4 * s.vi[e], x = s.P[3 * p], y = s.P[3 * p + 1], z = s.P[3 * p + 2];
      let a = 0, b = 0, c = 0;
      for (let i = 0; i < 4; i++) { const w = g.skinW[v + i]; if (!w) continue; const m = M[g.skinI[v + i]]; a += w * (m[0] * x + m[4] * y + m[8] * z + m[12]); b += w * (m[1] * x + m[5] * y + m[9] * z + m[13]); c += w * (m[2] * x + m[6] * y + m[10] * z + m[14]); }
      K.pos[3 * p] = a; K.pos[3 * p + 1] = b; K.pos[3 * p + 2] = c;
    }
    return K.pos;
  }
  /** new weights of these points in the 3D view: the pose and the colours follow */
  function showWeights(points) {
    const p = K.p, s = p.S, names = new Set();
    p.show(points, K.shapes); K.stamp = null;
    for (const i of points) for (let q = s.vertAt.start[i]; q < s.vertAt.start[i + 1]; q++) { const e = s.vertAt.item[q], k = s.vk[e]; names.add(s.meshes[k].name); K.heat[k][s.vi[e]] = p.stiff[k] ? 0 : p.W[i * p.nb + K.bone]; }
    if (names.size) { S.viewer.touchShapes(names, ['skinIndex', 'skinWeight']); heat(); }
  }
  function heat() { S.viewer.setHeat($('wgHeat').checked ? new Map(K.p.S.meshes.map((m, i) => [m.name, K.heat[i]])) : null); }
  function setBone(i) {
    const p = K.p, s = p.S, b = p.bones.find(x => x.i === i);
    K.bone = i; K.name = b.name; $('wgBone').value = String(i);
    s.meshes.forEach((m, k) => { for (let v = 0; v < m.nv; v++) K.heat[k][v] = p.stiff[k] ? 0 : p.W[s.of[k][v] * p.nb + i]; });
    heat(); S.viewer.setMarker(b.index, 0.5);
  }
  /** the strongest bone where the model was tapped, and what else moves that spot */
  function choose(h) {
    const p = K.p, s = p.S, part = s.part[h.tri];
    if (p.stiff[part]) { $('wgInfo').textContent = `Bagian ${s.meshes[part].name} kaku: semuanya ikut satu tulang, jadi tidak bisa dicat.`; return; }
    const c = [0, 1, 2].map(i => s.tri[3 * h.tri + i]).sort((a, b) => dist(a, h.rest.p) - dist(b, h.rest.p))[0], l = rounded(p.of(c));
    setBone(l[0][0]);
    $('wgInfo').textContent = 'Titik ini: ' + l.map(([b, n]) => `${boneTitle(p.bones.find(x => x.i === b)).split(' · ')[0]} ${n * 100 / STEP}%`).join(', ');
  }
  const dist = (q, a) => { const P = K.p.S.P; return (P[3 * q] - a[0]) ** 2 + (P[3 * q + 1] - a[1]) ** 2 + (P[3 * q + 2] - a[2]) ** 2; };
  function weightPanel() {
    document.querySelectorAll('[data-wbrush]').forEach(b => b.setAttribute('aria-pressed', String(b.dataset.wbrush === K.kind)));
    $('wgInfo').textContent = K.kind in K.power && wMirror() && !(K.p.pair[K.bone] >= 0) ? 'Tulang ini tidak punya pasangan di sisi lain, jadi Cermin tidak berlaku.' : WHINT[K.kind];
    const paints = K.kind in K.power;
    $('wgSizeRow').hidden = $('wgPowerRow').hidden = $('wgMirrorRow').hidden = !paints;
    if (paints) $('wgPower').value = K.power[K.kind];
    $('wgSizeOut').textContent = cm(wRadius()); $('wgPowerOut').textContent = $('wgPower').value + '%';
  }
  document.querySelectorAll('[data-wbrush]').forEach(b => { b.onclick = () => { K.kind = b.dataset.wbrush; weightPanel(); B.ring.show(null); }; });
  $('wgBone').addEventListener('change', () => { setBone(+$('wgBone').value); weightPanel(); });
  $('wgMirror').addEventListener('change', weightPanel);
  $('wgSize').addEventListener('input', () => { $('wgSizeOut').textContent = cm(wRadius()); });
  $('wgPower').addEventListener('input', () => { K.power[K.kind] = +$('wgPower').value; $('wgPowerOut').textContent = $('wgPower').value + '%'; });
  $('wgHeat').addEventListener('change', heat);

  return { openTool, leave, modelOpened, pick, original, state: { T, L, B, E, K } };
}
