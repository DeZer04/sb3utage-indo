// The "Efek" panel of the Karakter view: every effect of the character (slashes, fire, light, dust...) with the motions that
// use it. Recolour one or all of them, one layer alone, size, switch off, or put another effect in its place, this
// character's or another one's. The files are read and written by fx.js; pictures are drawn by fxpaint.js (a still, near
// enough to choose by; "Tes di game" shows the real thing). Everything goes into plNNN_def.arc and plNNN_id.arc alike.
import { TYPES, Arc } from './arc.js';
import { equalBytes } from './bin.js';
import { parseWrapper } from './rmd.js';
import { readLmt } from './lmtdoc.js';
import { motionName, motionSetLabel } from './motions.js';
import {
  readEfl, readEco, readMef, writeMef, ecoOf, mefOf, ownColl, effectEvents, recolourEfl, setLayerColour, setMasks, groupBits, fitGroups, isNeutral,
  assetsFor, insertFx, dropUnused, editRec, kindName, importCall, addRecord, sizeReach,
} from './fx.js';
import { createPainter, layersOf, mainColours } from './fxpaint.js';
import { esc, icon } from './shell.js';

const $ = id => document.getElementById(id);
const short = n => n.split('\\').pop();
const BATTLE = 'nativeWii/rom/battle.arc';
const dirOf = pl => `nativeWii/rom/player/${pl}/`;
export const fxPaths = pl => [`${dirOf(pl)}${pl}_def.arc`, `${dirOf(pl)}${pl}_id.arc`];
export const texturesOf = d => { try { return parseWrapper(d).texPaths; } catch { return []; } };
const hex = c => '#' + c.slice(0, 3).map(v => Math.max(0, Math.min(255, Math.round(v))).toString(16).padStart(2, '0')).join('');
const unhex = s => [1, 3, 5].map(i => parseInt(s.slice(i, i + 2), 16));
/** the honest note next to a size field ('' = the size changes everything) */
export const sizeNote = reach => (reach === 'all' ? '' : `<p class="xs muted">${reach === 'none' ? 'Ini jejak senjata: panjangnya mengikuti senjata, jadi ukurannya tidak bisa diubah.' : 'Jejak senjata tetap sepanjang senjatanya. Yang berubah ukurannya hanya bagian lain.'}</p>`);
const NEUTRAL = () => ({ mode: 'hue', hue: 0, tint: '#3a7bff', white: false, sat: 100, light: 100, alpha: 100 });

export function initEffects(ctx) {
  const { S, busy, getArc, heads, openDraft, saveDraft, toast, toastErr, afterEditToast, charName, go } = ctx;
  const F = { pl: null, C: null, sel: null, form: NEUTRAL(), work: null, swap: null, shown: false, cards: 0 };
  let battle = null;

  // ---------------------------------------------------------------------------------------------- reading a character
  const battleArc = async () => { if (S.edits.has(BATTLE)) return S.edits.get(BATTLE); return battle || (battle = await getArc(BATTLE)); };
  const title = (path, pl) => {
    const leaf = short(path), m = /^pl\d+_x(\d{3})(\w+)$/.exec(leaf);
    return m ? `Efek ${m[2]} dari ${charName('pl' + m[1])}` : 'Efek ' + leaf.replace(new RegExp('^' + pl + '_'), '');
  };
  /** the effects of a character as they are now: {pl, def, recs, list: [{slot, path, name, data, recs, uses, changed}]} */
  async function readChar(pl, { uses = false, names = false } = {}) {
    const [p] = fxPaths(pl), def = await getArc(p), orig = S.edits.has(p) ? Arc.parse(await S.game.read(p)) : null;
    const eco = readEco(ecoOf(def, pl).data), recs = readMef(mefOf(def, pl).data), own = ownColl(pl), list = [];
    const recsBefore = orig ? readMef(mefOf(orig, pl).data) : null;
    eco.forEach((e, slot) => {
      const m = e.kind === 1 && def.get(e.path, TYPES.EFL);
      if (!m) return;
      const mine = recs.filter(r => r.coll === own && r.slot === slot), o = orig && orig.get(e.path, TYPES.EFL);
      list.push({ slot, path: e.path, name: title(e.path, pl), data: m.data, recs: mine, uses: [],
        isNew: !!orig && !o, changed: !!orig && (!o || !equalBytes(o.data, m.data) || mine.some(r => recsBefore[r.i] && !equalBytes(recsBefore[r.i].raw, r.raw))) });
    });
    const C = { pl, def, recs, eco, list, bySlot: new Map(list.map(e => [e.slot, e])) };
    if (uses) await readUses(C);
    if (names) C.names = await callNames(pl);
    return C;
  }
  const namesOf = new Map();
  /** the game's own motions that start an effect, by "slot:mask": [motion names], read once per character */
  function callNames(pl) {
    if (!namesOf.has(pl)) namesOf.set(pl, (async () => {
      const def = Arc.parse(await S.game.read(fxPaths(pl)[0])), recs = readMef(mefOf(def, pl).data), own = ownColl(pl), out = new Map();
      for (const p of await heads([`${dirOf(pl)}${pl}_def.arc`, `${dirOf(pl)}${pl}.arc`])) for (const m of (p.endsWith('_def.arc') ? def : Arc.parse(await S.game.read(p))).members) {
        if (m.type !== TYPES.LMT || !m.short.startsWith(pl)) continue;
        let doc;
        try { doc = readLmt(m.data); } catch { continue; }
        const add = (i, name, hop) => { const r = recs[i]; if (!r || hop > 6) return; if (r.coll === own) { const k = r.slot + ':' + r.mask, l = out.get(k) || []; if (!l.includes(name)) l.push(name); out.set(k, l); } for (const [, x] of r.next) add(x, name, hop + 1); };
        doc.slots.forEach((mo, idx) => { if (mo) for (const e of effectEvents(mo)) add(e.rec, m.short === pl ? motionName(pl, pl, idx) : `${motionSetLabel(m.short, pl).split(' · ')[0]} #${idx}`, 0); });
      }
      return out;
    })().catch(e => { namesOf.delete(pl); throw e; }));
    return namesOf.get(pl);
  }
  /** which motions start which effect (through a record's follow-ups too) */
  async function readUses(C) {
    const files = await heads([`${dirOf(C.pl)}${C.pl}_def.arc`, `${dirOf(C.pl)}${C.pl}.arc`, `${dirOf(C.pl)}${C.pl}_id.arc`]), seen = new Set(), own = ownColl(C.pl);
    const slotsOf = (i, hop = 0) => { const r = C.recs[i]; return !r || hop > 6 ? [] : [...(r.coll === own ? [[r.slot, r.mask]] : []), ...r.next.flatMap(([, x]) => slotsOf(x, hop + 1))]; };
    C.docs = [];
    for (const p of files) {
      if (!S.heads.get(p).some(([n, t]) => t === TYPES.LMT && !seen.has(n))) continue;
      const arc = await getArc(p);
      for (const m of arc.members) {
        if (m.type !== TYPES.LMT || seen.has(m.name) || !m.short.startsWith(C.pl)) continue;
        seen.add(m.name);
        let doc;
        try { doc = readLmt(m.data); } catch { continue; }
        C.docs.push({ path: p, name: m.name, doc });
        doc.slots.forEach((mo, idx) => {
          if (!mo) return;
          for (const e of effectEvents(mo)) for (const [slot, mask] of slotsOf(e.rec)) {
            const f = C.bySlot.get(slot);
            if (f) f.uses.push({ file: m.short, idx, frame: e.frame, mask });
          }
        });
      }
    }
  }
  function usesText(e, pl, max = 3) {
    if (!e.uses.length) return e.recs.length ? 'dipanggil efek lain atau kode game' : 'dijalankan kode game (jurus, Basara, dll.)';
    const by = new Map();
    for (const u of e.uses) { const k = u.file + ':' + u.idx; if (!by.has(k)) by.set(k, u.file === pl ? motionName(u.file, pl, u.idx) : `${motionSetLabel(u.file, pl).split(' · ')[0]} #${u.idx}`); }
    const n = [...by.values()];
    return n.slice(0, max).join(', ') + (n.length > max ? ` +${n.length - max} gerak` : '');
  }

  // ---------------------------------------------------------------------------------------------- pictures
  const painters = new Map();                                  // pl -> painter; its ARCs are looked up again for every picture
  async function painterOf(pl, def = null) {
    const b = await battleArc();
    let p = painters.get(pl);
    if (!p) { const at = { arcs: [] }; p = Object.assign(createPainter(() => at.arcs), { at }); painters.set(pl, p); }
    p.at.arcs = [def || await getArc(fxPaths(pl)[0]), b];
    return p;
  }

  // ---------------------------------------------------------------------------------------------- the panel
  function shell() {
    $('fxRoot').innerHTML = `
<p class="xs muted" id="fxAbout">Semua efek karakter ini: tebasan, api, cahaya, debu. Gambarnya perkiraan dari depan; gerakan aslinya terlihat di game.</p>
<section class="m3d-sec" aria-labelledby="fxColT">
  <h3 id="fxColT">Warna <button class="tip" type="button" data-tip="Geser warna memutar semua warna sama jauh (merah jadi biru, kuning jadi hijau). Satu warna memberi semua lapisan rona yang sama; terang-gelapnya tetap. Putih dan abu-abu tidak berubah kecuali dicentang."></button></h3>
  <div class="row"><span class="seg row" role="group" aria-label="Cara mengubah warna"><button type="button" class="btn ghost sm" data-mode="hue" aria-pressed="true">Geser warna</button><button type="button" class="btn ghost sm" data-mode="tint" aria-pressed="false">Satu warna</button></span></div>
  <label id="fxHueRow">Geser <input id="fxHue" type="range" min="-180" max="180" step="5" value="0" class="fx-hue"></label>
  <div id="fxTintRow" class="row" hidden><label class="fx-pick">Warna <input id="fxTint" type="color" value="#3a7bff"></label><span class="fx-sw" id="fxPresets"></span><label class="chk"><input id="fxWhite" type="checkbox"> Bagian putih ikut</label></div>
  <div class="m3d-grid"><label>Jenuh % <input id="fxSat" type="number" min="0" max="300" step="10" value="100" inputmode="decimal"></label><label>Terang % <input id="fxLight" type="number" min="10" max="300" step="10" value="100" inputmode="decimal"></label><label>Pekat % <input id="fxAlpha" type="number" min="0" max="300" step="10" value="100" inputmode="decimal"></label></div>
  <div class="row"><button id="fxApplyAll" class="btn quiet sm" type="button">${icon('palette')}Pakai untuk semua efek</button><button id="fxColReset" class="btn ghost sm" type="button">Reset</button></div>
</section>
<div id="fxDetail" hidden></div>
<section class="m3d-sec" aria-labelledby="fxListT"><h3 id="fxListT">Efek <span class="muted xs" id="fxCount"></span></h3><div id="fxList" class="fx-list"></div></section>`;
    $('fxPresets').innerHTML = ['#ff3b30', '#ff8a1f', '#ffd21f', '#35d06a', '#2bd4ff', '#3a7bff', '#a04bff', '#ff4fb0'].map(c => `<button type="button" style="--c:${c}" data-c="${c}" aria-label="Warna ${c}"></button>`).join('');
    const read = () => {
      F.form = { ...F.form, hue: +$('fxHue').value, tint: $('fxTint').value, white: $('fxWhite').checked, sat: +$('fxSat').value, light: +$('fxLight').value, alpha: +$('fxAlpha').value };
      preview();
    };
    for (const id of ['fxHue', 'fxTint', 'fxWhite', 'fxSat', 'fxLight', 'fxAlpha']) $(id).addEventListener('input', read);
    $('fxRoot').querySelectorAll('[data-mode]').forEach(b => { b.onclick = () => { F.form.mode = b.dataset.mode; showForm(); read(); }; });
    $('fxPresets').onclick = e => { const c = e.target.dataset.c; if (c) { $('fxTint').value = c; read(); } };
    $('fxColReset').onclick = () => { F.form = { ...NEUTRAL(), mode: F.form.mode }; showForm(); preview(); };
    $('fxApplyAll').onclick = applyAll;
    showForm();
  }
  function showForm() {
    const f = F.form;
    $('fxRoot').querySelectorAll('[data-mode]').forEach(b => b.setAttribute('aria-pressed', String(b.dataset.mode === f.mode)));
    $('fxHueRow').hidden = f.mode !== 'hue'; $('fxTintRow').hidden = f.mode !== 'tint';
    $('fxHue').value = f.hue; $('fxTint').value = f.tint; $('fxWhite').checked = f.white; $('fxSat').value = f.sat; $('fxLight').value = f.light; $('fxAlpha').value = f.alpha;
  }
  const opNow = () => {
    const f = F.form, pc = (v, lo, hi) => Math.max(lo, Math.min(hi, Number.isFinite(v) ? v : 100)) / 100;
    return { ...(f.mode === 'tint' ? { tint: unhex(f.tint), white: f.white } : { hue: f.hue }), sat: pc(f.sat, 0, 300), light: pc(f.light, 10, 300), alpha: pc(f.alpha, 0, 300) };
  };
  const opText = () => {
    const f = F.form, w = [f.mode === 'tint' ? `warna ${f.tint}` : f.hue ? `warna digeser ${f.hue}°` : ''];
    if (f.sat !== 100) w.push(`jenuh ${f.sat}%`); if (f.light !== 100) w.push(`terang ${f.light}%`); if (f.alpha !== 100) w.push(`pekat ${f.alpha}%`);
    return w.filter(Boolean).join(', ');
  };

  async function load(keep = null) {
    const pl = S.char;
    if (!$('fxRoot').firstElementChild) shell();
    if (!pl || !S.game) { $('fxRoot').firstElementChild.textContent = 'Pilih karakter dulu.'; F.C = null; $('fxList').innerHTML = ''; $('fxDetail').hidden = true; return; }
    const run = ++F.cards;
    const C = await readChar(pl, { uses: true });
    if (run !== F.cards) return;
    if (F.pl !== pl) { F.sel = null; F.form = NEUTRAL(); showForm(); }
    F.pl = pl; F.C = C;
    const old = keep ?? (F.sel && F.sel.path);
    F.sel = C.list.find(e => e.path === old) || null;
    $('fxCount').textContent = `${charName(pl)} · ${C.list.length} efek${C.list.some(e => e.changed) ? ` · ${C.list.filter(e => e.changed).length} diubah` : ''}`;
    // effects motions use first, by how often
    C.list.sort((a, b) => (b.uses.length > 0) - (a.uses.length > 0) || (a.uses.length && b.uses.length ? a.uses[0].idx - b.uses[0].idx : a.slot - b.slot));
    $('fxList').innerHTML = C.list.map(e => `<button type="button" class="fx-card${F.sel === e ? ' on' : ''}" data-slot="${e.slot}" aria-pressed="${F.sel === e}">` +
      `<canvas width="112" height="84" aria-hidden="true"></canvas><span class="fx-t"><b>${esc(e.name)}</b>${e.changed ? '<span class="chip ok">diubah</span>' : ''}</span>` +
      `<span class="xs muted">${esc(usesText(e, pl))}</span><span class="fx-dots" aria-hidden="true"></span></button>`).join('');
    $('fxList').querySelectorAll('.fx-card').forEach(b => { b.onclick = () => select(C.bySlot.get(+b.dataset.slot)); });
    detail();
    await cards(run);
  }
  /** the small pictures, a few at a time so the page stays quick */
  async function cards(run) {
    const P = await painterOf(F.pl, F.C.def), op = opNow(), all = !F.sel;
    let t = performance.now();
    for (const e of F.C.list) {
      if (run !== F.cards || !F.shown) return;
      const b = $('fxList').querySelector(`[data-slot="${e.slot}"]`);
      if (!b) continue;
      const d = all && !isNeutral(op) ? recolourEfl(e.data, op) : e.data;
      P.paint(b.querySelector('canvas'), d);
      b.querySelector('.fx-dots').innerHTML = mainColours(d).map(c => `<i style="background:${hex(c)}"></i>`).join('');
      if (performance.now() - t > 40) { await new Promise(r => setTimeout(r, 0)); t = performance.now(); }
    }
  }
  function select(e) {
    F.sel = F.sel === e ? null : e; F.swap = null;
    $('fxList').querySelectorAll('.fx-card').forEach(b => { const on = !!F.sel && +b.dataset.slot === F.sel.slot; b.classList.toggle('on', on); b.setAttribute('aria-pressed', String(on)); });
    detail();
    if (F.sel) $('fxDetail').scrollIntoView({ block: 'nearest' });
    preview();
  }

  // ---------------------------------------------------------------------------------------------- one effect
  const bits = d => groupBits(d);
  function detail() {
    const box = $('fxDetail'), e = F.sel;
    box.hidden = !e;
    if (!e) { box.innerHTML = ''; return; }
    const own = e.recs.length, off = readEfl(e.data).els.every(x => !x.mask), scale = own ? e.recs[0].scale : 1, same = e.recs.every(r => Math.abs(r.scale - scale) < 1e-4);
    const reach = own ? sizeReach(e.data, e.recs.reduce((m, r) => (m | r.mask) >>> 0, 0)) : 'all';
    const gs = bits(e.data), texs = [...new Set(readEfl(e.data).els.map(x => x.tex).filter(Boolean))].filter(t => F.C.def.get(t, TYPES.TEX));
    box.innerHTML = `<section class="m3d-sec fx-one" aria-labelledby="fxOneT">
<div class="fx-head"><h3 id="fxOneT">${esc(e.name)}</h3><span class="xs muted">${esc(usesText(e, F.pl, 8))}</span></div>
<canvas id="fxBig" width="520" height="300" role="img" aria-label="Pratinjau ${esc(e.name)}"></canvas>
${gs.length > 1 ? `<label>Lihat kelompok <select id="fxGroup"><option value="0">Semua (${gs.length})</option>${gs.map(b => `<option value="${(1 << b) >>> 0}">Kelompok ${b + 1}</option>`).join('')}</select></label>` : ''}
<div class="row"><button id="fxApply" class="btn primary sm" type="button">${icon('check')}Pakai warna ini</button><button id="fxOff" class="btn quiet sm" type="button">${icon('eye')}${off ? 'Nyalakan lagi' : 'Matikan efek'}</button>${e.changed ? `<button id="fxBack" class="btn ghost sm" type="button">${icon('rotate-ccw')}Kembalikan</button>` : ''}</div>
${own && reach === 'none' ? sizeNote(reach) : own ? `<div class="m3d-grid"><label>Ukuran % <input id="fxSize" type="number" min="10" max="500" step="10" value="${same ? Math.round(scale * 100) : ''}" placeholder="beda-beda" inputmode="decimal"></label><button id="fxSizeGo" class="btn quiet sm" type="button">Ubah ukuran</button></div>${sizeNote(reach)}` : '<p class="xs muted">Ukuran efek ini diatur kode game, jadi tidak bisa diubah di sini.</p>'}
<details id="fxLayers"><summary>Per lapisan</summary><div class="fx-layers"></div></details>
<details id="fxSwap"><summary>Ganti dengan efek lain</summary><div class="fx-swap"></div></details>
${texs.length ? `<p class="xs muted">Gambar milik karakter ini (warnanya diubah di tekstur): ${texs.map(t => `<button type="button" class="chip" data-tex="${esc(short(t))}">${esc(short(t))}</button>`).join(' ')}</p>` : ''}
</section>`;
    if ($('fxGroup')) $('fxGroup').onchange = preview;
    $('fxApply').onclick = () => { const op = opNow(); if (isNeutral(op)) { toast('Atur warnanya dulu di atas.'); return; } put(e, recolourEfl(e.data, op), `${e.name}: ${opText()}`, opText()); };
    $('fxOff').onclick = () => toggleOff(e, off);
    if ($('fxBack')) $('fxBack').onclick = () => restore(e);
    if ($('fxSizeGo')) $('fxSizeGo').onclick = () => resize(e);
    box.querySelectorAll('[data-tex]').forEach(b => { b.onclick = async () => { await go('alltex'); $('atSearch').value = b.dataset.tex; $('atSearch').dispatchEvent(new Event('input')); }; });
    $('fxLayers').ontoggle = () => { if ($('fxLayers').open) layers(e); };
    $('fxSwap').ontoggle = () => { if ($('fxSwap').open) swapForm(e); else { F.swap = null; preview(); } };
    preview();
  }
  let waiting = 0;
  /** the pictures follow the controls: the open effect, or all cards when none is open */
  function preview() {
    if (waiting || !F.C) return;
    waiting = requestAnimationFrame(async () => {
      waiting = 0;
      if (!F.C || !F.shown) return;
      if (!F.sel) { await cards(++F.cards); return; }
      const cv = $('fxBig');
      if (!cv) return;
      const src = F.swap, d = src ? src.data : F.sel.data, P = await painterOf(src ? src.pl : F.pl, src ? src.def : F.C.def);
      const n = P.paint(cv, recolourEfl(d, opNow()), { mask: src ? src.pick || 0xFFFFFFFF : +($('fxGroup') || {}).value || 0xFFFFFFFF });
      if (!n) { const g = cv.getContext('2d'); g.fillStyle = '#a9adba'; g.font = '16px sans-serif'; g.textAlign = 'center'; g.fillText('Efek ini mati (tidak digambar)', cv.width / 2, cv.height / 2); }
    });
  }
  function layers(e) {
    const box = $('fxLayers').querySelector('.fx-layers'), L = layersOf(e.data);
    box.innerHTML = L.map((l, i) => `<div class="fx-layer"><input type="color" value="${hex(l.rgba)}" data-i="${i}" aria-label="Warna lapisan ${i + 1}"${l.sub ? ' title="Lapisan ini menggelapkan: warnanya dikurangkan dari gambar"' : ''}>` +
      `<span><b>${esc(kindName(l.type))}</b> <span class="xs muted">${esc(l.tex ? short(l.tex) : l.model ? short(l.model) : '')} ×${l.els.size}${l.sub ? ' · menggelapkan' : ''}</span></span>` +
      `<label class="chk"><input type="checkbox" data-on="${i}"${l.off ? '' : ' checked'}> tampil</label></div>`).join('');
    box.querySelectorAll('input[type=color]').forEach(q => { q.onchange = () => { const l = L[+q.dataset.i]; put(e, setLayerColour(e.data, l.els, unhex(q.value)), `${e.name}: warna lapisan ${kindName(l.type)}`, `warna lapisan ${q.value}`); }; });
    box.querySelectorAll('[data-on]').forEach(q => { q.onchange = () => layerOn(e, L[+q.dataset.on], q.checked); });
  }
  /** the game's own masks of an effect (a switched-off layer gets its own back) */
  async function gameMasks(e) {
    const o = Arc.parse(await S.game.read(fxPaths(F.pl)[0])).get(e.path, TYPES.EFL), a = o && readEfl(o.data), n = readEfl(e.data);
    const same = a && a.count === n.count && a.els.every((x, i) => x.type === n.els[i].type);
    let use = 0;
    for (const r of e.recs) if (r.mask !== 0xFFFFFFFF) use |= r.mask;
    return k => (same && a.els[k].mask) || (use >>> 0) || 1;
  }
  async function layerOn(e, l, on) {
    const back = await gameMasks(e);
    await put(e, setMasks(e.data, new Map([...l.els].map(k => [k, on ? back(k) : 0]))), `${e.name}: lapisan ${kindName(l.type)} ${on ? 'tampil' : 'disembunyikan'}`, on ? 'lapisan ditampilkan' : 'lapisan disembunyikan');
  }
  async function toggleOff(e, on) {
    const back = on ? await gameMasks(e) : null, m = new Map(readEfl(e.data).els.map(x => [x.k, on ? back(x.k) : 0]));
    await put(e, setMasks(e.data, m), `${e.name} ${on ? 'dinyalakan' : 'dimatikan'}`, on ? 'dinyalakan lagi' : 'dimatikan');
  }

  // ---------------------------------------------------------------------------------------------- into the mod
  const noteOf = text => (m, isNew) => (m.type === TYPES.EFL ? `${title(m.name, F.pl)}: ${isNew ? 'baru' : text}` : m.type === TYPES.MEF ? `Pengaturan efek: ${text}` : m.type === TYPES.ECO ? 'Daftar efek' : isNew ? 'gambar untuk efek' : text);
  async function change(label, text, fn) {
    const done = busy('Menyimpan efek…');
    try {
      const files = await openDraft(fxPaths(F.pl));
      await fn(files);
      await saveDraft(files, label, noteOf(text));
      await load();
      afterEditToast(label);
      return true;
    } catch (err) { toastErr(err, 'Efek tidak bisa disimpan'); return false; } finally { done(); }
  }
  const setEfl = (files, path, data) => { for (const f of files) { const m = f.arc.get(path, TYPES.EFL); if (m) m.setData(data); } };
  const put = async (e, data, label, text) => {
    const ok = await change(label, text, files => setEfl(files, e.path, data));
    if (ok) { F.form = { ...NEUTRAL(), mode: F.form.mode, tint: F.form.tint }; showForm(); preview(); }
  };
  async function applyAll() {
    const op = opNow();
    if (!F.C) return;
    if (isNeutral(op)) { toast('Atur warnanya dulu.'); return; }
    const text = opText(), n = F.C.list.length;
    F.sel = null;
    const ok = await change(`Semua efek ${charName(F.pl)}: ${text}`, text, files => { for (const e of F.C.list) setEfl(files, e.path, recolourEfl(e.data, op)); });
    if (ok) {
      F.form = { ...NEUTRAL(), mode: F.form.mode, tint: F.form.tint }; showForm(); preview();
      const c = F.C.recs.filter(r => r.coll === 0).length;
      if (c) toast(`${n} efek diubah. Percikan dan debu umum (${c} panggilan) dipakai semua karakter, jadi tetap sama.`);
    }
  }
  async function resize(e) {
    const v = +$('fxSize').value / 100;
    if (!(v >= 0.1 && v <= 5)) { toast('Isi ukuran 10 sampai 500%.'); return; }
    const base = e.recs[0].scale || 1, k = v / base;
    if (Math.abs(k - 1) < 1e-3) { toast('Ukurannya sudah segitu.'); return; }
    const own = ownColl(F.pl);
    await change(`${e.name}: ukuran ${Math.round(v * 100)}%`, `ukuran ${Math.round(v * 100)}%`, files => {
      for (const f of files) { const m = mefOf(f.arc, F.pl); m.setData(writeMef(m.data, readMef(m.data).map(r => (r.coll === own && r.slot === e.slot ? { raw: editRec(r, { scale: r.scale * k }) } : r)))); }
    });
  }
  /** edited motions of the character (they may name records of their own) */
  function editedDocs(files) {
    const out = [];
    for (const [p, arc] of new Map([...S.edits, ...files.map(f => [f.path, f.arc])])) if (p.startsWith(dirOf(F.pl || S.char))) for (const m of arc.members) if (m.type === TYPES.LMT) { try { out.push(readLmt(m.data)); } catch { /* not readable: nothing to keep */ } }
    return out;
  }
  async function restore(e) {
    await change(`${e.name} dikembalikan`, 'dikembalikan', files => {
      const own = ownColl(F.pl);
      for (const f of files) {
        const o = f.orig.get(e.path, TYPES.EFL), m = f.arc.get(e.path, TYPES.EFL);
        if (o && m) m.setData(o.data);
        const mm = mefOf(f.arc, F.pl), om = readMef(mefOf(f.orig, F.pl).data);
        mm.setData(writeMef(mm.data, readMef(mm.data).map(r => (r.coll === own && r.slot === e.slot && om[r.i] ? om[r.i] : r))));
      }
      dropUnused(F.pl, files, editedDocs(files));
    });
  }

  // ---------------------------------------------------------------------------------------------- another effect in its place
  const chars = () => Array.from({ length: 30 }, (_, i) => 'pl' + String(i).padStart(3, '0')).filter(pl => S.game.has(fxPaths(pl)[0]));
  const charOptions = sel => chars().map(pl => `<option value="${pl}"${pl === sel ? ' selected' : ''}>${pl.slice(2)} · ${esc(charName(pl))}${pl === S.char ? ' (karakter ini)' : ''}</option>`).join('');
  async function swapForm(e) {
    const box = $('fxSwap').querySelector('.fx-swap');
    box.innerHTML = `<label>Karakter <select id="fxSrcChar">${charOptions(F.pl)}</select></label><label>Efek <select id="fxSrcFx"></select></label><label id="fxSrcGrpRow">Kelompok <select id="fxSrcGrp"></select></label>
<p class="xs muted">Efek penggantinya muncul setiap kali ${esc(e.name)} dipanggil. Warna di atas ikut dipakai.</p>
<div class="row"><button id="fxSwapGo" class="btn primary sm" type="button">${icon('check')}Ganti</button></div>`;
    const fill = async () => {
      const pl = $('fxSrcChar').value, C = pl === F.pl ? F.C : await readChar(pl, { uses: true });
      F.srcC = C;
      $('fxSrcFx').innerHTML = C.list.filter(x => !(pl === F.pl && x.slot === e.slot)).map(x => `<option value="${x.slot}">${esc(x.name)} · ${esc(usesText(x, pl, 2))}</option>`).join('');
      pick();
    };
    const pick = () => {
      const C = F.srcC, x = C.bySlot.get(+$('fxSrcFx').value);
      if (!x) return;
      const g = bits(x.data);
      $('fxSrcGrpRow').hidden = g.length < 2;
      $('fxSrcGrp').innerHTML = `<option value="0">Semua, sesuai nomornya</option>` + g.map(b => `<option value="${(1 << b) >>> 0}">Hanya kelompok ${b + 1}</option>`).join('');
      F.swap = { pl: C.pl, def: C.def, data: x.data, name: x.name, path: x.path, pick: 0 };
      preview();
    };
    $('fxSrcChar').onchange = fill; $('fxSrcFx').onchange = pick;
    $('fxSrcGrp').onchange = () => { F.swap.pick = +$('fxSrcGrp').value; preview(); };
    $('fxSwapGo').onclick = async () => {
      const s = F.swap, op = opNow();
      if (!s) return;
      const what = `${s.name}${s.pl === F.pl ? '' : ' ' + charName(s.pl)}`;
      const masks = [...e.recs.map(r => r.mask), ...readEfl(e.data).els.map(x => x.mask)], data = recolourEfl(fitGroups(s.data, masks, s.pick), op);
      const need = s.pl === F.pl ? [] : assetsFor(s.data, s.def, texturesOf);
      F.swap = null;
      await change(`${e.name} diganti: ${what}`, `diganti ${what}`, files => { for (const f of files) insertFx(f.arc, need); setEfl(files, e.path, data); dropUnused(F.pl, files, editedDocs(files)); });
    };
    await fill();
  }

  // ---------------------------------------------------------------------------------------------- for the Gerakan panel
  /** the calls (MEF records) of a character as choices: one per effect and group: [{rec, label, slot, mask, common}] */
  function callsOf(C) {
    const own = ownColl(C.pl), seen = new Set(), out = [];
    C.recs.forEach(r => {
      if (!r.i || (r.coll !== own && r.coll !== 0)) return;
      const e = r.coll === own ? C.bySlot.get(r.slot) : null;
      if (r.coll === own && !e) return;
      const k = [r.coll, r.slot, r.mask].join();
      if (seen.has(k)) return;
      seen.add(k); out.push({ rec: r.i, slot: r.slot, mask: r.mask, common: !e, label: callLabel(C, r.i) });
    });
    const twice = new Map();
    for (const c of out) twice.set(c.label, (twice.get(c.label) || 0) + 1);
    for (const c of out) if (twice.get(c.label) > 1 && !c.common) c.label += groupText(c.mask);
    return out.sort((a, b) => a.common - b.common || a.slot - b.slot);
  }
  const groupText = mask => (mask === 0xFFFFFFFF ? '' : ` · kelompok ${[...Array(32).keys()].filter(b => (mask >>> b) & 1).map(b => b + 1).join('+')}`);
  function callLabel(C, i) {
    const r = C.recs[i];
    if (!r) return `Panggilan #${i} (tidak ada)`;
    if (r.coll === 0) return `Efek umum ${r.slot}`;
    const e = C.bySlot.get(r.slot), n = C.names && C.names.get(r.slot + ':' + r.mask);
    if (n && n.length) return `${e ? e.name : 'Slot ' + r.slot} · ${n.slice(0, 2).join(', ')}${n.length > 2 ? ` +${n.length - 2}` : ''}`;
    return `${e ? e.name : 'Slot ' + r.slot}${e && groupBits(e.data).length > 1 && !/ dari /.test(e.name) ? groupText(r.mask) : ''}`;
  }
  /** a picture of one call on a canvas */
  async function paintCall(cv, C, i) {
    const r = C.recs[i], e = r && r.coll === ownColl(C.pl) && C.bySlot.get(r.slot);
    const P = await painterOf(C.pl, C.def);
    if (e) { P.paint(cv, e.data, { mask: r.mask, bright: true }); return; }
    const b = await battleArc(), cmn = b.members.find(m => m.type === TYPES.ECO), ent = cmn && r && r.coll === 0 && readEco(cmn.data)[r.slot], m = ent && ent.kind === 1 && b.get(ent.path, TYPES.EFL);
    if (m) P.paint(cv, m.data, { mask: r.mask, bright: true }); else cv.getContext('2d').clearRect(0, 0, cv.width, cv.height);
  }

  const visible = () => F.shown && !$('tab-fx').hidden;
  return {
    enter: async () => { F.shown = true; const done = F.pl === S.char ? null : busy('Membaca efek…'); try { await load(); } catch (e) { toastErr(e, 'Efek tidak bisa dibaca'); } finally { if (done) done(); } },
    leave: () => { F.shown = false; F.swap = null; },
    charChanged: async () => { if (visible()) { F.sel = null; await load(); } },
    refresh: async paths => { if (visible() && fxPaths(S.char || 'pl000').some(p => paths.has(p))) await load(); },
    readChar, callsOf, callLabel, paintCall, charOptions, editedDocs: files => editedDocs(files), importCall, addRecord, texturesOf, state: F,
  };
}
