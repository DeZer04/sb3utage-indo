// The "Gerakan" panel of the Karakter view: edit the motion picked in the 3D toolbar. Three tools, each previewed live
// in the 3D view and put into the mod as one undo step (the LMT member is rewritten by lmtdoc.js):
//   Ganti gerak  - give this motion slot another motion (this character's or another one's, retargeted to this
//                  skeleton; bones that don't fit are listed and dropped), with the source's or the slot's events; the
//                  effects of another character's motion can come along (fx.js copies them into this character's files)
//   Paket gerak  - the same for a whole group (running, jumping, combo...) in one step: slot numbers mean the same thing
//                  for every character (motions.js)
//   Efek         - the effects this motion starts: when, which one, size and place, add and remove
//   Waktu        - speed, trim, loop frame (the loop seam is measured)
//   Pose         - rotate / move a bone on this frame, over the whole motion or a frame range (keys)
// The LMT stays the same size class as the game's; every other motion of the file keeps its bytes' meaning.
import * as THREE from 'three';
import { Arc, TYPES } from './arc.js';
import { parseRmd } from './rmd.js';
import { listMotions, Poser } from './lmt.js';
import { motionLabel, motionSetLabel, motionName, motionTitle, motionOptions, isBattle, PACKS, QUICK } from './motions.js';
import { effectEvents, setEffectEvents, carryEffects, importCall, addRecord, editRec, dropUnused, readMef, mefOf, ownColl, sizeReach } from './fx.js';
import { fxPaths, texturesOf, sizeNote } from './effects.js';
import {
  readLmt, writeLmt, cloneMotion, sameMotion, decodeTrack, sampleKeys, motionForView, retime, setLength, trim, setLoop,
  loopSeam, setKey, removeKey, offsetTrack, qmul, qeuler, retarget, eventsFor, eventEdges, skeletonFrom, checkMotion,
  findTrack, isRot, NO_LOOP, USAGE,
} from './lmtdoc.js';
import { exportGlb, readGlb } from './gltf.js';
import { bakeMotion, importMotion, gltfAnimations } from './animgltf.js';
import { texRGBA } from './tex.js';
import { esc, icon } from './shell.js';

const $ = id => document.getElementById(id);
const short = n => n.split('\\').pop();
// the shared body (joints 0-21 on every player character); sides from the bind pose
export const BODY = { 0: 'pinggul (akar badan)', 1: 'perut', 2: 'dada', 3: 'leher', 4: 'kepala', 5: 'bahu', 6: 'lengan atas', 7: 'lengan bawah',
  8: 'tangan', 9: 'bahu', 10: 'lengan atas', 11: 'lengan bawah', 12: 'tangan', 13: 'panggul', 14: 'paha', 15: 'betis', 16: 'kaki',
  17: 'paha', 18: 'betis', 19: 'kaki' };
export const SIDED = new Set([5, 6, 7, 8, 9, 10, 11, 12, 14, 15, 16, 17, 18, 19]);

export function initAnim(ctx) {
  const { S, busy, getArc, heads, openDraft, saveDraft, fx, toast, toastErr, afterEditToast, setPlaying, charName, download } = ctx;
  const A = { k: -1, idx: -1, doc: null, orig: new Map(), preview: null, joint: -1, skel: new Map(), srcMotion: null, pose: null };

  // ---------------------------------------------------------------------------------------------- the motion in view
  const cur = () => (A.doc && A.idx >= 0 ? A.doc.slots[A.idx] : null);
  const mo = () => S.motions[A.k];
  /** "Lari (#5)" for a slot of the motion file in view */
  const nameOf = (idx, f = mo()) => motionTitle(short(f.name), S.char || '', idx);
  /** effects can be edited: a player character's own motion file */
  const canFx = (f = mo()) => !!f && !!S.char && f.path.includes(`/player/${S.char}/`) && S.game.has(fxPaths(S.char)[0]);
  async function origDoc(path, name) {
    const key = path + '|' + name;
    if (!A.orig.has(key)) {
      const d = await S.game.read(path), m = d && Arc.parse(d).get(name, TYPES.LMT);
      A.orig.set(key, m ? readLmt(m.data) : null);
    }
    return A.orig.get(key);
  }

  /** the toolbar picked motion k:idx (k -1 = none) */
  async function motionSelected(k, idx) {
    A.k = k; A.idx = idx; A.preview = null; A.srcMotion = null; A.pose = null;
    A.doc = null;
    if (k >= 0 && S.motions[k] && S.motions[k].data) {
      try { A.doc = readLmt(S.motions[k].data); } catch (e) { A.doc = null; console.warn(e); }
    }
    resetPoseInputs();
    render();
  }

  function targetSkeleton() {
    if (!S.view || !S.viewer.poser) return null;
    const P = S.viewer.poser, m = S.view.model;
    return skeletonFrom(m.wrapper.records, m.bones, P.restQ, P.restLocal);
  }
  /** joint -> label, "Lengan atas kanan · body_j006" */
  function jointLabel(j, skel = targetSkeleton()) {
    if (j === 255) return 'akar (gerak pindah)';
    const s = skel && skel.get(j), raw = s ? s.name : 'tulang ' + j;
    let nice = s && /^(body|supp)$/.test(s.kind) ? BODY[j] : null;
    if (nice && SIDED.has(j) && S.viewer.poser) {
      const P = S.viewer.poser, ri = P.byJoint.get(j), node = ri !== undefined ? P.recs[ri].node : -1;
      const x = node >= 0 && P.bind[node] ? P.bind[node][12] : 0;
      nice += x < 0 ? ' kanan' : ' kiri';      // the model faces +z: its right hand is at -x
    }
    return nice ? `${nice[0].toUpperCase()}${nice.slice(1)} · ${raw}` : raw;
  }

  const fmtLoop = m => (m.loop === NO_LOOP ? 'main sekali' : m.loop === 0 ? 'berulang' : `berulang dari frame ${m.loop}`);
  function eventSummary(m) {
    const n = g => eventEdges(m.groups[g], m.frames).length;
    return `${n(0) + n(2)} tanda game · ${effectEvents(m).length} efek · ${n(3)} suara`;
  }

  function render() {
    const box = $('animInfo'), m = cur();
    renderQuick();
    $('animBody').hidden = !m;
    if (!m) {
      box.innerHTML = `<p class="muted small">${S.view ? 'Pilih gerakan di bilah bawah tampilan 3D (bukan "Pose diam").' : 'Buka model karakter dulu, lalu pilih gerakannya.'}</p>`;
      return;
    }
    const f = mo(), set = motionSetLabel(short(f.name), S.char || '');
    const seam = loopSeam(m);
    box.innerHTML = `<div class="anim-head"><b>${esc(nameOf(A.idx))} · ${esc(set)}</b>` +
      `<span class="xs muted">${esc(f.path.split('/').pop())} · ${m.frames} frame (${(m.frames / 60).toFixed(2)} dtk) · ${esc(fmtLoop(m))} · ${m.tracks.length} track</span>` +
      `<span class="xs muted">${esc(eventSummary(m))}${seam ? ` · sambungan loop ${seam.rot.toFixed(1)}°` : ''}</span></div>` +
      `<div class="row" id="animEdited"></div>`;
    origDoc(f.path, f.name).then(o => {
      const el = $('animEdited');
      if (!el || cur() !== m) return;
      const om = o && o.slots[A.idx];
      if (om && !sameMotion(om, m)) {
        el.innerHTML = `<span class="chip ok">diubah</span><button class="btn ghost sm" type="button">${icon('rotate-ccw')}Kembalikan gerak ini</button>`;
        el.querySelector('button').onclick = () => commit(cloneMotion(om), `${nameOf(A.idx)} dikembalikan`, null, { effects: canFx() });
      } else el.innerHTML = '';
    });
    renderTiming(); renderPose(); renderSwapTarget(); frameChanged(); renderFx();
  }

  // ---------------------------------------------------------------------------------------------- preview / commit
  function show(m, { keepFrame = true } = {}) {
    const f = Math.min(keepFrame ? Math.floor(S.viewer.frame || 0) : 0, m.frames - 1);
    S.viewer.setMotion(motionForView(m, A.idx));
    S.viewer.poseAt(f);
    $('frameSlider').max = Math.max(1, m.frames - 1); $('frameSlider').value = f;
  }
  function cancelPreview() {
    A.preview = null; A.pose = null;
    const m = cur();
    if (m) show(m);
    resetPoseInputs();
    $('animSwapReport').innerHTML = ''; $('animTimeMsg').textContent = '';
  }

  /** the edited motion into slot idx of the LMT member, one undo step; note null = this motion back to the game's */
  const commit = (m, label, note, opts = {}) => commitMany([{ idx: A.idx, m, note }], label, opts);
  /**
   * Motions into the LMT member f (default: the one in view), one undo step. list: [{idx, m, note}]; effects: the character's
   * effect files are open too, and build(files) may give the list then (it can add effects to them).
   */
  async function commitMany(list, label, { f = mo(), effects = false, build = null } = {}) {
    if (!f) return false;
    const done = busy('Menulis gerakan…');
    try {
      const files = await openDraft([...new Set([f.path, ...(effects ? fxPaths(S.char) : [])])]);
      if (build) list = await build(files);
      if (!list.length) return false;
      const errs = list.flatMap(({ m }) => checkMotion(m, targetSkeleton())).filter(p => p.level === 'err');
      if (errs.length) { toastErr(new Error(errs.map(e => e.text).join('; ')), 'Gerak ini akan merusak game'); return false; }
      const mem = files.find(x => x.path === f.path).arc.get(f.name, TYPES.LMT), doc = readLmt(mem.data), hit = new Set(list.map(x => x.idx));
      for (const { idx, m } of list) doc.slots[idx] = m;
      const bytes = writeLmt(doc);
      // what is written reads back the same (and every other motion with it)
      const back = readLmt(bytes);
      if (list.some(({ idx, m }) => !sameMotion(back.slots[idx], m)) || doc.slots.some((x, i) => !hit.has(i) && !sameMotion(x, back.slots[i]))) throw new Error('LMT tidak terbaca kembali sama');
      mem.setData(bytes);
      if (effects) dropUnused(S.char, files.filter(x => fxPaths(S.char).includes(x.path)), fx.editedDocs(files));
      let text = (S.notes.get(f.path) || new Map()).get(f.name + ':' + TYPES.LMT);
      for (const { idx, note } of list) text = composeNote(text, nameOf(idx, f), note);
      await saveDraft(files, label, (m, isNew) => (m.type === TYPES.LMT ? text : m.type === TYPES.EFL ? (isNew ? 'efek baru' : 'efek diubah') : m.type === TYPES.MEF ? 'panggilan efek' : m.type === TYPES.ECO ? 'daftar efek' : 'gambar untuk efek'));
      f.data = (await getArc(f.path)).get(f.name, TYPES.LMT).data;
      if (f === mo()) A.doc = readLmt(f.data);
      A.preview = null; A.pose = null;
      for (const i of hit) relabel(S.motions.indexOf(f), i);
      if (cur()) show(cur());
      resetPoseInputs();
      render();
      afterEditToast(label);
      return true;
    } catch (e) { toastErr(e, 'Gerakan tidak bisa disimpan'); return false; } finally { done(); }
  }
  /** "Lari (#5): kecepatan 150%, potong 3-40; Gerak #64: ..." */
  function composeNote(old, name, text) {
    const parts = (old && old !== 'diubah' ? old.split('; ') : []).filter(Boolean), tag = name + ': ';
    const i = parts.findIndex(p => p.startsWith(tag));
    if (text === null) { if (i >= 0) parts.splice(i, 1); }
    else if (i >= 0) parts[i] = (parts[i] + ', ' + text).slice(0, 300);
    else parts.push(tag + text);
    return parts.join('; ') || 'diubah';
  }
  function relabel(k = A.k, idx = A.idx) {
    const sel = $('motionSel'), o = [...sel.options].find(x => x.value === k + ':' + idx), f = S.motions[k];
    const m = f && listMotions(f.data).find(x => x.index === idx);
    if (o && m) o.textContent = motionLabel(short(f.name), S.char || '', m);
  }

  /** undo / redo touched these paths: re-read the motions they hold */
  async function refresh(paths) {
    let hit = false;
    for (const f of S.motions) {
      if (!paths.has(f.path)) continue;
      f.data = (await getArc(f.path)).get(f.name, TYPES.LMT).data;
      hit = true;
    }
    if (!hit || A.k < 0) return;
    A.doc = readLmt(mo().data); A.preview = null; A.pose = null;
    relabel();
    if (cur()) show(cur());
    render();
  }

  // ---------------------------------------------------------------------------------------------- swap / retarget
  async function charsWithMotions() {
    const out = [];
    for (let i = 0; i < 30; i++) {
      const pl = 'pl' + String(i).padStart(3, '0');
      if (S.game.has(`nativeWii/rom/player/${pl}/${pl}_def.arc`)) out.push(pl);
    }
    return out;
  }
  /** the motion sets of a character: [{path, name}] (battle first) */
  async function motionSets(pl) {
    const dir = `nativeWii/rom/player/${pl}/`, files = await heads([dir + pl + '_def.arc', dir + pl + '.arc', dir + pl + '_id.arc']);
    const seen = new Set(), out = [];
    for (const p of files) for (const [name, type] of S.heads.get(p)) {
      if (type !== TYPES.LMT || seen.has(name) || !(short(name).startsWith(pl) || /^pldamage/.test(short(name)))) continue;
      seen.add(name); out.push({ path: p, name });
    }
    const rank = n => (short(n) === pl ? 0 : short(n).endsWith('_pl') ? 1 : /^pldamage/.test(short(n)) ? 3 : 2);
    return out.sort((a, b) => rank(a.name) - rank(b.name));
  }
  async function skeletonOf(pl) {
    if (A.skel.has(pl)) return A.skel.get(pl);
    const p = `nativeWii/rom/player/${pl}/${pl}_model.arc`, arc = await getArc(p);
    const mem = arc.members.find(m => m.type === TYPES.RMD && m.short === pl) || arc.members.find(m => m.type === TYPES.RMD);
    const model = parseRmd(mem.data), P = new Poser(model);
    const sk = skeletonFrom(model.wrapper.records, model.bones, P.restQ, P.restLocal);
    A.skel.set(pl, sk);
    return sk;
  }

  async function fillSwapChars() {
    const sel = $('animSrcChar'), keep = sel.value || S.char;
    const pls = await charsWithMotions();
    sel.innerHTML = pls.map(pl => `<option value="${pl}">${esc(pl.slice(2))} · ${esc(charName(pl))}${pl === S.char ? ' (karakter ini)' : ''}</option>`).join('');
    sel.value = pls.includes(keep) ? keep : S.char;
    const pk = $('animPackChar'), was = pk.value;
    pk.innerHTML = pls.filter(pl => pl !== S.char).map(pl => `<option value="${pl}">${esc(pl.slice(2))} · ${esc(charName(pl))}</option>`).join('');
    if (was && was !== S.char) pk.value = was;
    await fillSwapSets();
  }
  /** the lists fill one after the other; a swap waits for them (A.fill), and a newer choice wins */
  const fill = fn => { const p = (A.fill || Promise.resolve()).catch(() => {}).then(fn); A.fill = p; return p; };
  async function fillSwapSets() {
    const pl = $('animSrcChar').value, sel = $('animSrcSet');
    if (!pl) return;
    A.srcSets = await motionSets(pl); A.srcPl = pl;
    sel.innerHTML = A.srcSets.map((s, i) => `<option value="${i}">${esc(motionSetLabel(short(s.name), pl))}</option>`).join('');
    // the same set as the slot's when the source has it (pl008_b -> pl000_b)
    const mine = mo() ? short(mo().name).replace(S.char || '', '') : '';
    const same = A.srcSets.findIndex(s => short(s.name).replace(pl, '') === mine);
    sel.value = String(same >= 0 ? same : 0);
    await fillSwapMotions();
  }
  async function fillSwapMotions() {
    const s = A.srcSets && A.srcSets[+$('animSrcSet').value], sel = $('animSrcMotion');
    if (!s) { sel.innerHTML = ''; return; }
    const d = (await getArc(s.path)).get(s.name, TYPES.LMT).data;
    s.data = d;
    const pl = A.srcPl;
    sel.innerHTML = motionOptions(short(s.name), pl, listMotions(d), m => m.index, esc);
    const want = String(A.idx);
    if ([...sel.options].some(o => o.value === want)) sel.value = want;
    const own = pl === S.char;
    for (const o of $('animSrcEvents').options) if (o.value === 'carry') o.hidden = o.disabled = own || !canFx(); else if (o.value === 'source') o.hidden = o.disabled = !own;
    $('animSrcEvents').value = own ? 'source' : canFx() ? 'carry' : 'flags';
  }
  function renderSwapTarget() {
    const m = cur();
    $('animSwapTarget').textContent = m ? `Yang diganti: ${nameOf(A.idx)} · ${m.frames} f · ${fmtLoop(m)}` : '';
  }

  async function buildSwap() {
    if (A.fill) await A.fill;
    const s = A.srcSets && A.srcSets[+$('animSrcSet').value], idx = +$('animSrcMotion').value, pl = A.srcPl;
    if (!s || !cur()) return null;
    const src = readLmt(s.data).slots[idx];
    if (!src) throw new Error('gerak sumber kosong');
    const dst = targetSkeleton(), from = await skeletonOf(pl);
    const ev = $('animSrcEvents').value;
    let { motion, report } = retarget(src, pl === S.char ? dst : from, dst, { events: ev === 'carry' ? 'flags' : ev, target: cur() });
    if ($('animFitLen').checked && motion.frames !== cur().frames) {
      const before = motion.frames;
      motion = setLength(motion, cur().frames);
      report.notes.push(`panjang disamakan dengan slot: ${before} → ${motion.frames} frame`);
    }
    if (ev === 'target') motion.groups = eventsFor(src, motion.frames, 'target', cur());
    // the loop: a looping slot stays looping
    if (cur().loop !== NO_LOOP && motion.loop === NO_LOOP) { motion.loop = 0; report.notes.push('slot ini berulang: gerak baru dibuat berulang dari frame 0'); }
    const nm = isBattle(short(s.name), pl) ? motionTitle(short(s.name), pl, idx) : `${motionSetLabel(short(s.name), pl).split(' · ')[0]} #${idx}`;
    const brings = ev === 'carry' ? effectEvents(src).length : 0;
    if (brings) report.notes.push(`${brings} efek ikut dibawa ke file karakter ini`);
    return { motion, report, label: `${nm}${pl === S.char ? '' : ' ' + charName(pl)}`, pl, idx, set: s, src, brings };
  }
  function renderReport(r, out) {
    const rows = [];
    rows.push(`<div class="k">${r.kept} track cocok${Math.abs(r.scale - 1) > 1e-3 ? ` · gerak pindah ×${r.scale.toFixed(2)} (tinggi pinggul)` : ''}</div>`);
    for (const x of r.adjusted.slice(0, 12)) rows.push(`<div class="w">${esc(jointLabel(x.joint))}: ${esc(x.why)}</div>`);
    // dropped tracks, one entry per bone, grouped by the reason
    const byWhy = new Map();
    for (const x of r.dropped) {
      const g = byWhy.get(x.why) || new Map();
      g.set(x.joint, x.to ? `${x.name} → ${x.to}` : x.name);
      byWhy.set(x.why, g);
    }
    for (const [why, g] of byWhy) rows.push(`<div class="e">Dibuang, ${esc(why)} (${g.size} tulang): ${esc([...g.values()].join(', '))}</div>`);
    for (const n of r.notes) rows.push(`<div class="w">${esc(n)}</div>`);
    for (const p of checkMotion(out, targetSkeleton())) rows.push(`<div class="${p.level === 'err' ? 'e' : 'w'}">${esc(p.text)}</div>`);
    return rows.join('');
  }

  // ---------------------------------------------------------------------------------------------- effects of a motion
  const fxDraft = files => ({ pl: S.char, arcs: fxPaths(S.char).map(p => files.find(x => x.path === p).arc) });
  const jointHere = () => { const sk = targetSkeleton(); return j => !sk || j === 255 || sk.has(j); };
  /** motion m with the effects the source motion starts, copied into the open files */
  async function bring(files, pl, src, m, notes = []) {
    const report = [], arc = await getArc(fxPaths(pl)[0]);
    const r = carryEffects(m, { pl, arc, motion: src }, fxDraft(files), { texturesOf, report, hasJoint: jointHere() });
    notes.push(...new Set(report));
    return r.motion;
  }
  /** slot buttons for the motions people look for first */
  function renderQuick() {
    const box = $('animQuick'), k = S.motions.findIndex(f => isBattle(short(f.name), S.char || ''));
    box.hidden = k < 0;
    if (k < 0) return;
    const have = new Set([...$('motionSel').options].map(o => o.value));
    box.innerHTML = QUICK.filter(i => have.has(k + ':' + i)).map(i => `<button type="button" class="chip" data-v="${k}:${i}" aria-pressed="${A.k === k && A.idx === i}">${esc(motionName(S.char, S.char, i))}</button>`).join('');
    box.onclick = e => { const v = e.target.dataset.v; if (!v) return; $('motionSel').value = v; $('motionSel').dispatchEvent(new Event('change')); };
  }
  async function renderFx() {
    const sec = $('animFxSec'), m = cur();
    sec.hidden = !m || !canFx();
    if (sec.hidden) return;
    let C;
    try { C = await fx.readChar(S.char, { names: true }); } catch (e) { sec.hidden = true; console.warn(e); return; }
    if (cur() !== m) return;
    A.fx = C;
    const ev = effectEvents(m), calls = fx.callsOf(C), box = $('animFx');
    const options = rec => { const r = C.recs[rec], on = c => r && c.common === (r.coll === 0) && c.slot === r.slot && c.mask === r.mask;
      return (calls.some(on) ? '' : `<option value="${rec}" selected>${esc(fx.callLabel(C, rec))}</option>`) + calls.map(c => `<option value="${on(c) ? rec : c.rec}"${on(c) ? ' selected' : ''}>${esc(c.label)}</option>`).join(''); };
    box.innerHTML = ev.map((e, i) => { const r = C.recs[e.rec], f = r && r.coll === ownColl(C.pl) && C.bySlot.get(r.slot), reach = f ? sizeReach(f.data, r.mask) : 'all'; return `<div class="fx-ev" data-i="${i}"><canvas width="96" height="72" aria-hidden="true"></canvas><div>` +
      `<select aria-label="Efek ${i + 1}" data-f="rec">${options(e.rec)}</select>` +
      `<span class="row"><label>Frame <input type="number" min="0" max="${m.frames - 1}" value="${e.frame}" data-f="frame" inputmode="numeric"></label><button type="button" class="btn ghost sm" data-f="now">Frame ini</button><button type="button" class="btn ghost sm" data-f="del" aria-label="Hapus efek ${i + 1}">${icon('trash-2')}</button></span>` +
      (r ? `<details><summary class="xs muted">Ukuran dan letak</summary><div class="m3d-grid"><label>Ukuran % <input type="number" min="5" max="500" step="10" value="${Math.round(r.scale * 100)}" data-g="s"${reach === 'none' ? ' disabled' : ''}></label><label>Kiri/kanan <input type="number" step="5" value="${+r.offset[0].toFixed(1)}" data-g="0"></label><label>Tinggi <input type="number" step="5" value="${+r.offset[1].toFixed(1)}" data-g="1"></label><label>Depan <input type="number" step="5" value="${+r.offset[2].toFixed(1)}" data-g="2"></label></div>${sizeNote(reach)}<button type="button" class="btn quiet sm" data-f="place">Terapkan</button></details>` : '') + `</div></div>`; }).join('')
      || '<p class="xs muted">Gerak ini tidak memunculkan efek.</p>';
    box.querySelectorAll('.fx-ev').forEach(row => {
      const e = ev[+row.dataset.i], q = k => row.querySelector(`[data-f="${k}"]`), label = () => fx.callLabel(C, e.rec);
      fx.paintCall(row.querySelector('canvas'), C, e.rec).catch(x => console.warn(x));
      const others = ev.filter(x => x !== e);
      q('rec').onchange = () => { const rec = +q('rec').value; saveFx([...others, { ...e, rec, bit: undefined }], `efek frame ${e.frame}: ${fx.callLabel(C, rec)}`); };
      q('frame').onchange = () => saveFx([...others, { ...e, frame: +q('frame').value || 0 }], `${label()} di frame ${q('frame').value}`);
      q('now').onclick = () => saveFx([...others, { ...e, frame: frameNow() }], `${label()} di frame ${frameNow()}`);
      q('del').onclick = () => saveFx(others, `${label()} dihapus`);
      if (q('place')) q('place').onclick = () => {
        const v = g => +row.querySelector(`[data-g="${g}"]`).value, s = v('s') / 100;
        if (!(s >= 0.05 && s <= 5)) { toast('Isi ukuran 5 sampai 500%.'); return; }
        saveFx(null, `${label()}: ukuran ${Math.round(s * 100)}%`, dst => {
          const raw = editRec(readMef(mefOf(dst.arcs[0], S.char).data)[e.rec], { scale: s, offset: [v('0'), v('1'), v('2')] });
          return [...others, { ...e, rec: addRecord(dst, raw), bit: undefined }];
        });
      };
    });
    await fillFxAdd();
  }
  async function saveFx(ev, text, make = null) {
    const m = cur(), idx = A.idx;
    await commitMany(null, `${nameOf(idx)}: ${text}`, { effects: true, build: async files => [{ idx, m: setEffectEvents(m, make ? await make(fxDraft(files)) : ev), note: text }] });
  }
  async function fillFxAdd() {
    const sel = $('animFxChar');
    if (!sel.options.length || sel.dataset.own !== S.char) { sel.innerHTML = fx.charOptions(S.char); sel.dataset.own = S.char; }
    const pl = sel.value, C = A.fxAdd = pl === S.char ? A.fx : await fx.readChar(pl, { names: true }), keep = $('animFxCall').value;
    $('animFxCall').innerHTML = fx.callsOf(C).filter(c => pl === S.char || !c.common).map(c => `<option value="${c.rec}">${esc(c.label)}</option>`).join('');
    if ([...$('animFxCall').options].some(o => o.value === keep)) $('animFxCall').value = keep;
    paintAdd();
  }
  const paintAdd = () => { const c = +$('animFxCall').value; if (c && A.fxAdd) fx.paintCall($('animFxPic'), A.fxAdd, c).catch(e => console.warn(e)); };
  async function addFx() {
    const C = A.fxAdd, rec = +$('animFxCall').value, m = cur(), at = frameNow();
    if (!C || !rec || !m) return;
    const what = `${fx.callLabel(C, rec)}${C.pl === S.char ? '' : ' ' + charName(C.pl)}`;
    await saveFx(null, `+ ${what} di frame ${at}`, dst => {
      const notes = [], r = C.pl === S.char ? rec : importCall(dst, { pl: C.pl, arc: C.def }, rec, { texturesOf, report: notes, hasJoint: jointHere() });
      if (notes.length) toast([...new Set(notes)].join('; '));
      if (!r) throw new Error('efek ini tidak bisa dibawa ke karakter lain');
      return [...effectEvents(m), { frame: at, len: 1, rec: r }];
    });
  }

  // ---------------------------------------------------------------------------------------------- a group of motions at once
  async function applyPack() {
    const f = S.motions.find(x => isBattle(short(x.name), S.char || '')), pl = $('animPackChar').value, [, name, slots] = PACKS.find(p => p[0] === $('animPack').value);
    if (!f || pl === S.char) { toast('Pilih karakter lain sebagai sumbernya.'); return; }
    const done = busy('Menyiapkan gerak…');
    try {
      const set = (await motionSets(pl)).find(s => isBattle(short(s.name), pl)), src = readLmt((await getArc(set.path)).get(set.name, TYPES.LMT).data);
      const own = readLmt(f.data), from = await skeletonOf(pl), dst = targetSkeleton(), withFx = $('animPackFx').checked && canFx(f), notes = [];
      let bones = 0;
      const ok = await commitMany(null, `${name} dari ${charName(pl)}`, { f, effects: canFx(f), build: async files => {
        const out = [];
        for (const idx of slots) {
          if (!src.slots[idx] || !own.slots[idx]) continue;
          const r = retarget(src.slots[idx], from, dst, { events: 'flags', target: own.slots[idx] });
          bones = Math.max(bones, new Set(r.report.dropped.map(x => x.joint)).size);
          let m = r.motion;
          if (own.slots[idx].loop !== NO_LOOP && m.loop === NO_LOOP) m.loop = 0;
          if (withFx) m = await bring(files, pl, src.slots[idx], m, notes);
          out.push({ idx, m, note: `diganti ${charName(pl)}` });
        }
        return out;
      } });
      if (ok) $('animPackMsg').textContent = `${name} sekarang dari ${charName(pl)}.${bones ? ` Gerak khusus ${bones} tulang rambut/kain milik ${charName(pl)} tidak ikut.` : ''}${notes.length ? ' ' + [...new Set(notes)].join('; ') + '.' : ''}`;
    } catch (e) { toastErr(e, 'Paket gerak tidak bisa dipakai'); } finally { done(); }
  }

  // ---------------------------------------------------------------------------------------------- timing
  function renderTiming() {
    const m = cur();
    if (!m) return;
    $('animSpeed').value = 100;
    $('animTrimA').value = 0; $('animTrimA').max = m.frames - 2;
    $('animTrimB').value = m.frames - 1; $('animTrimB').max = m.frames - 1;
    $('animLoopMode').value = m.loop === NO_LOOP ? 'once' : 'loop';
    $('animLoopAt').value = m.loop === NO_LOOP ? 0 : m.loop; $('animLoopAt').max = m.frames - 1;
    $('animLoopAt').disabled = m.loop === NO_LOOP;
    $('animTimeMsg').textContent = '';
  }
  /** the timing inputs applied to the committed motion -> {motion, text} */
  function buildTiming() {
    const m = cur(), what = [];
    let out = m;
    const a = Math.max(0, Math.min(m.frames - 2, Math.round(+$('animTrimA').value || 0)));
    const b = Math.max(a + 1, Math.min(m.frames - 1, Math.round(+$('animTrimB').value)));
    if (a !== 0 || b !== m.frames - 1) { out = trim(out, a, b); what.push(`potong ${a}–${b}`); }
    const once = $('animLoopMode').value === 'once', at = Math.round(+$('animLoopAt').value || 0);
    const want = once ? NO_LOOP : at >= a && at <= b ? at - a : 0;
    if ((out.loop >>> 0) !== (want >>> 0)) { out = setLoop(out, want); what.push(once ? 'main sekali' : `loop dari frame ${want}`); }
    const sp = +$('animSpeed').value / 100;
    if (sp > 0 && Math.abs(sp - 1) > 1e-3) { out = retime(out, sp); what.push(`kecepatan ${Math.round(sp * 100)}%`); }
    return { motion: out, text: what.join(', ') };
  }
  function previewTiming() {
    try {
      const { motion, text } = buildTiming();
      if (!text) { cancelPreview(); return; }
      A.preview = motion;
      show(motion);
      const seam = loopSeam(motion), s0 = loopSeam(cur());
      $('animTimeMsg').innerHTML = `${cur().frames} → <b>${motion.frames}</b> frame · ${esc(fmtLoop(motion))}` +
        (seam ? ` · sambungan loop <span class="${seam.rot > Math.max(8, (s0 ? s0.rot : 0) + 4) ? 'w' : ''}">${seam.rot.toFixed(1)}°</span>${s0 ? ` (asli ${s0.rot.toFixed(1)}°)` : ''}` : '');
      setPlaying(true);
    } catch (e) { $('animTimeMsg').textContent = e.message; }
  }

  // ---------------------------------------------------------------------------------------------- pose / keys
  function jointsOfModel() {
    const sk = targetSkeleton();
    return sk ? [...sk.keys()].sort((a, b) => a - b) : [];
  }
  function renderPose() {
    const sel = $('animJoint'), m = cur();
    const js = jointsOfModel();
    const keep = A.joint >= 0 ? A.joint : js.includes(8) ? 8 : js[0];
    const sk = targetSkeleton();
    sel.innerHTML = js.map(j => `<option value="${j}">${esc(jointLabel(j, sk))}${m && findTrack(m, j, USAGE.ROT) ? '' : ' (diam)'}</option>`).join('');
    sel.value = String(keep);
    A.joint = +sel.value;
    if (!$('tab-anim').hidden) S.viewer.setMarker(boneOfJoint(A.joint));   // a motion picked with another panel open: the mark is not ours
    renderKeys();
  }
  const boneOfJoint = j => { const P = S.viewer.poser; if (!P) return -1; const ri = P.byJoint.get(j); return ri === undefined ? -1 : P.recs[ri].node; };
  function restOf(j, usage) {
    const P = S.viewer.poser, ri = P && P.byJoint.get(j);
    if (ri === undefined) return null;
    if (isRot(usage)) return Array.from(P.restQ[ri]);
    const l = P.restLocal[ri];
    return [l[12], l[13], l[14]];
  }
  function renderKeys() {
    const m = A.preview || cur(), box = $('animKeys');
    if (!m) { box.innerHTML = ''; return; }
    const t = findTrack(m, A.joint, USAGE.ROT), p = findTrack(m, A.joint, USAGE.POS);
    const frames = new Set();
    for (const tr of [t, p]) if (tr && tr.type !== 1 && tr.type !== 2) for (const [f] of decodeTrack(tr)) frames.add(f);
    const list = [...frames].sort((a, b) => a - b);
    box.innerHTML = list.length ? list.slice(0, 120).map(f => `<button type="button" class="chip" data-f="${f}">${f}</button>`).join('') + (list.length > 120 ? ' …' : '')
      : '<span class="xs muted">Tulang ini tidak bergerak di gerak ini (satu nilai tetap).</span>';
    box.querySelectorAll('[data-f]').forEach(b => { b.onclick = () => { setPlaying(false); S.viewer.poseAt(+b.dataset.f); $('frameSlider').value = b.dataset.f; frameChanged(); }; });
  }
  function resetPoseInputs() {
    for (const id of ['animRx', 'animRy', 'animRz', 'animPx', 'animPy', 'animPz']) $(id).value = 0;
    A.pose = null;
  }
  function frameNow() { return Math.round(S.viewer.frame || 0); }
  function frameChanged() {
    $('animFrame').textContent = cur() ? `frame ${frameNow()} / ${cur().frames - 1}` : '';
    if (A.pose) previewPose();
  }
  /** the pose inputs applied to the committed motion -> {motion, text} */
  function buildPose() {
    const m = cur(), j = A.joint, f = frameNow(), mode = $('animPoseMode').value;
    const r = ['animRx', 'animRy', 'animRz'].map(id => +$(id).value || 0), p = ['animPx', 'animPy', 'animPz'].map(id => +$(id).value || 0);
    let out = m;
    const what = [];
    const range = mode === 'key' ? null : mode === 'all' ? { a: 0, b: m.frames - 1, fade: 0 } :
      { a: Math.max(0, Math.round(+$('animRangeA').value || 0)), b: Math.min(m.frames - 1, Math.round(+$('animRangeB').value || 0)), fade: Math.max(0, Math.round(+$('animFade').value || 0)) };
    if (r.some(v => v)) {
      const d = qeuler(...r), rest = restOf(j, USAGE.ROT);
      if (!range) {
        const t = findTrack(m, j, USAGE.ROT), keys = t ? decodeTrack(t) : [[0, rest]];
        out = setKey(out, j, USAGE.ROT, f, qmul(sampleKeys(keys, f, true), d), { rest });
      } else out = offsetTrack(out, j, USAGE.ROT, d, { ...range, rest });
      what.push(`putar ${r.map(v => v.toFixed(0)).join('/')}°`);
    }
    if (p.some(v => v)) {
      const rest = restOf(j, USAGE.POS);
      if (!range) {
        const t = findTrack(m, j, USAGE.POS), keys = t ? decodeTrack(t) : [[0, rest]];
        out = setKey(out, j, USAGE.POS, f, sampleKeys(keys, f, false).map((c, k) => c + p[k]), { rest });
      } else out = offsetTrack(out, j, USAGE.POS, p, { ...range, rest });
      what.push(`geser ${p.map(v => v.toFixed(1)).join('/')}`);
    }
    const where = !range ? `frame ${f}` : mode === 'all' ? 'semua frame' : `frame ${range.a}–${range.b}${range.fade ? ` (transisi ${range.fade})` : ''}`;
    return { motion: out, text: what.length ? `${jointLabel(j).split(' · ')[0]} ${what.join(' + ')} di ${where}` : '' };
  }
  function previewPose() {
    if (!cur()) return;
    try {
      const { motion, text } = buildPose();
      A.pose = text ? motion : null;
      setPlaying(false);
      const f = frameNow();
      S.viewer.setMotion(motionForView(text ? motion : cur(), A.idx));
      S.viewer.poseAt(f);
      $('animPoseMsg').textContent = text;
    } catch (e) { $('animPoseMsg').textContent = e.message; }
  }

  /** a click in the 3D view while this panel is open: the joint nearest to it on screen */
  function pick(x, y) {
    const v = S.viewer, P = v.poser;
    if (!P || !v.world) return false;
    const r = v.canvas.getBoundingClientRect(), p = new THREE.Vector3();
    let best = -1, bd = 28;
    for (const [j] of P.byJoint) {
      const node = boneOfJoint(j), w = v.world[node];
      if (!w) continue;
      p.set(w[12], w[13], w[14]).project(v.camera);
      if (p.z > 1) continue;
      const sx = r.left + (p.x + 1) / 2 * r.width, sy = r.top + (1 - p.y) / 2 * r.height, d = Math.hypot(sx - x, sy - y);
      if (d < bd) { bd = d; best = j; }
    }
    if (best < 0) return false;
    A.joint = best; $('animJoint').value = String(best);
    S.viewer.setMarker && S.viewer.setMarker(boneOfJoint(best));
    resetPoseInputs(); renderKeys(); previewPose();
    return true;
  }

  // ---------------------------------------------------------------------------------------------- wiring
  $('animSrcChar').onchange = () => fill(fillSwapSets).catch(toastErr);
  $('animSrcSet').onchange = () => fill(fillSwapMotions).catch(toastErr);
  $('animSwapPreview').onclick = async () => {
    try {
      const r = await buildSwap();
      if (!r) return;
      A.preview = r.motion; A.swap = r;
      show(r.motion, { keepFrame: false }); setPlaying(true);
      $('animSwapReport').innerHTML = `<div><b>Pratinjau:</b> ${esc(r.label)} · ${r.motion.frames} f · ${esc(fmtLoop(r.motion))} · ${esc(eventSummary(r.motion))}</div>` + renderReport(r.report, r.motion);
    } catch (e) { toastErr(e, 'Gerak sumber tidak bisa dipakai'); }
  };
  $('animSwapApply').onclick = async () => {
    const done = busy('Menyiapkan gerak…');
    try {
      const r = await buildSwap();
      if (!r) return;
      const idx = A.idx, title = `${nameOf(idx)} diganti: ${r.label}`, note = `diganti ${r.label}`;
      const ok = r.brings ? await commitMany(null, title, { effects: true, build: async files => [{ idx, m: await bring(files, r.pl, r.src, r.motion, r.report.notes), note }] })
        : await commit(r.motion, title, note, { effects: canFx() });
      if (ok) $('animSwapReport').innerHTML = renderReport(r.report, cur());
    } catch (e) { toastErr(e, 'Gerak sumber tidak bisa dipakai'); } finally { done(); }
  };
  for (const id of ['animSpeed', 'animTrimA', 'animTrimB', 'animLoopAt']) $(id).addEventListener('input', previewTiming);
  $('animLoopMode').onchange = () => { $('animLoopAt').disabled = $('animLoopMode').value === 'once'; previewTiming(); };
  $('animTrimFromA').onclick = () => { $('animTrimA').value = frameNow(); previewTiming(); };
  $('animTrimFromB').onclick = () => { $('animTrimB').value = frameNow(); previewTiming(); };
  $('animTimeApply').onclick = () => {
    const { motion, text } = buildTiming();
    if (!text) { toast('Tidak ada yang diubah.'); return; }
    commit(motion, `${nameOf(A.idx)}: ${text}`, text);
  };
  $('animTimeReset').onclick = () => { renderTiming(); cancelPreview(); };
  $('animJoint').onchange = () => { A.joint = +$('animJoint').value; S.viewer.setMarker && S.viewer.setMarker(boneOfJoint(A.joint)); resetPoseInputs(); renderKeys(); previewPose(); };
  for (const id of ['animRx', 'animRy', 'animRz', 'animPx', 'animPy', 'animPz', 'animRangeA', 'animRangeB', 'animFade']) $(id).addEventListener('input', previewPose);
  $('animPoseMode').onchange = () => {
    const mode = $('animPoseMode').value, m = cur();
    $('animRangeRow').hidden = mode !== 'range';
    if (mode === 'range' && m && !+$('animRangeB').value) { $('animRangeA').value = frameNow(); $('animRangeB').value = Math.min(m.frames - 1, frameNow() + 10); }
    previewPose();
  };
  $('animPoseApply').onclick = () => {
    const { motion, text } = buildPose();
    if (!text) { toast('Geser angkanya dulu (putar / geser).'); return; }
    commit(motion, `${nameOf(A.idx)}: ${text}`, text);
  };
  $('animPoseReset').onclick = () => { resetPoseInputs(); cancelPreview(); };
  $('animKeyDel').onclick = () => {
    const m = cur(), f = frameNow();
    if (!m) return;
    const has = tr => tr && tr.type !== 1 && tr.type !== 2 && decodeTrack(tr).some(([k]) => k === f);
    let out = m;
    try {
      if (has(findTrack(m, A.joint, USAGE.ROT))) out = removeKey(out, A.joint, USAGE.ROT, f);
      if (has(findTrack(m, A.joint, USAGE.POS))) out = removeKey(out, A.joint, USAGE.POS, f);
    } catch (e) { toastErr(e); return; }
    if (out === m) { toast(`Tidak ada key di frame ${f} untuk tulang ini.`); return; }
    commit(out, `${nameOf(A.idx)}: key frame ${f} ${jointLabel(A.joint).split(' · ')[0]} dihapus`, `key ${f} dihapus`);
  };
  $('frameSlider').addEventListener('input', frameChanged);
  $('animFxChar').onchange = () => fillFxAdd().catch(e => toastErr(e));
  $('animFxCall').onchange = paintAdd;
  $('animFxAdd').onclick = addFx;
  $('animPack').innerHTML = PACKS.map(([id, n]) => `<option value="${id}">${esc(n)}</option>`).join('');
  $('animPackGo').onclick = applyPack;

  // ---------------------------------------------------------------------------------------------- Blender (.glb)
  $('animGlbExport').onclick = async () => {
    const m = A.preview || cur(), v = S.view;
    if (!m || !v) { toast('Pilih gerakannya dulu.'); return; }
    const done = busy('Menyiapkan .glb dengan animasi…');
    try {
      const tex = new Map();
      for (const r of v.refs) {
        if (!r.path) continue;
        const a = await getArc(r.path), t = a.get(r.full, TYPES.TEX); if (!t) continue;
        const p = a.get(r.full, TYPES.PLT), img = texRGBA(t.data, p && p.data, 0);
        tex.set(r.name, { rgba: img.rgba, w: img.w, h: img.h });
      }
      const set = short(mo().name), baked = bakeMotion(v.model, S.viewer.poser, motionForView(m, A.idx));
      const name = `${short(v.rmd)}_${set}_${A.idx}`;
      const glb = exportGlb(v.model, { name: short(v.rmd), textures: tex, animation: { ...baked, name, extras: { set, slot: A.idx, loop: m.loop } } });
      download(glb, name + '.glb', 'model/gltf-binary');
      toast(`${name}.glb diunduh (${(glb.length / 1048576).toFixed(1)} MB, ${m.frames} frame). Blender: File › Import › glTF 2.0.`);
    } catch (e) { toastErr(e, 'Ekspor .glb gagal'); } finally { done(); }
  };
  $('animGlbFile').onchange = async e => {
    const f = e.target.files[0];
    e.target.value = '';
    if (!f) return;
    if (!cur()) { toast('Pilih gerak slot tujuannya dulu, lalu impor .glb.'); return; }
    try {
      const g = readGlb(new Uint8Array(await f.arrayBuffer())), anims = gltfAnimations(g);
      if (!anims.length) throw new Error('File ini tidak punya animasi. Di Blender: Export › glTF 2.0, centang Animation.');
      A.glb = { g, file: f.name };
      $('animGlbAnim').innerHTML = anims.map(a => `<option value="${a.index}">${esc(a.name)} · ${a.frames} f (${a.seconds.toFixed(2)} dtk)</option>`).join('');
      $('animGlbInfo').textContent = `${f.name}: ${anims.length} animasi, ${(g.json.nodes || []).length} node.`;
      $('animGlbImport').hidden = false; $('animGlbReport').innerHTML = '';
      previewGlb();
    } catch (err) { toastErr(err, 'File .glb tidak bisa dibaca'); }
  };
  const buildGlb = () => importMotion(A.glb.g, S.view.model, S.viewer.poser, cur(),
    { anim: +$('animGlbAnim').value, keepRoot: $('animGlbRoot').checked, keepEvents: $('animGlbEvents').checked });
  function glbReport(r) {
    const rows = [`<div class="k">${r.report.frames} frame · ${r.report.rot} track putar · ${r.report.pos} track posisi</div>`];
    if (r.report.missing.length) rows.push(`<div class="w">Tulang model yang tidak ada di file (diam): ${esc(r.report.missing.join(', '))}</div>`);
    if (r.report.extra.length) rows.push(`<div class="w">Tulang di file yang tidak ada di model (diabaikan): ${esc(r.report.extra.slice(0, 20).join(', '))}${r.report.extra.length > 20 ? ' …' : ''}</div>`);
    for (const p of checkMotion(r.motion, targetSkeleton())) rows.push(`<div class="${p.level === 'err' ? 'e' : 'w'}">${esc(p.text)}</div>`);
    return rows.join('');
  }
  function previewGlb() {
    if (!A.glb || !cur()) return;
    try {
      const r = buildGlb();
      A.preview = r.motion;
      show(r.motion, { keepFrame: false }); setPlaying(true);
      $('animGlbReport').innerHTML = glbReport(r);
    } catch (e) { $('animGlbReport').innerHTML = `<div class="e">${esc(e.message)}</div>`; }
  }
  $('animGlbPreview').onclick = previewGlb;
  $('animGlbAnim').onchange = previewGlb;
  $('animGlbRoot').onchange = previewGlb;
  $('animGlbEvents').onchange = previewGlb;
  $('animGlbCancel').onclick = () => { A.glb = null; $('animGlbImport').hidden = true; cancelPreview(); };
  $('animGlbApply').onclick = async () => {
    if (!A.glb) return;
    try {
      const r = buildGlb(), name = A.glb.file;
      await commit(r.motion, `${nameOf(A.idx)} dari ${name}`, `animasi ${name}`);
      $('animGlbImport').hidden = true; A.glb = null;
    } catch (e) { toastErr(e, 'Animasi tidak bisa dipakai'); }
  };

  return {
    motionSelected, refresh, pick,
    enter: async () => { render(); frameChanged(); try { await fill(fillSwapChars); } catch (e) { console.warn(e); } },
    leave: () => { if (A.preview || A.pose) cancelPreview(); S.viewer.setMarker && S.viewer.setMarker(-1); },
    frameChanged, state: A,
  };
}
