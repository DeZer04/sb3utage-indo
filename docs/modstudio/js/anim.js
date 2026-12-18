// The "Gerakan" panel of the Karakter view: edit the motion picked in the 3D toolbar. Three tools, each previewed live
// in the 3D view and put into the mod as one undo step (the LMT member is rewritten by lmtdoc.js):
//   Ganti gerak  - give this motion slot another motion (this character's or another one's, retargeted to this
//                  skeleton; bones that don't fit are listed and dropped), with the source's or the slot's events
//   Waktu        - speed, trim, loop frame (the loop seam is measured)
//   Pose         - rotate / move a bone on this frame, over the whole motion or a frame range (keys)
// The LMT stays the same size class as the game's; every other motion of the file keeps its bytes' meaning.
import * as THREE from 'three';
import { Arc, TYPES } from './arc.js';
import { parseRmd } from './rmd.js';
import { listMotions, Poser } from './lmt.js';
import { motionLabel, motionSetLabel } from './motions.js';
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
const BODY = { 0: 'pinggul (akar badan)', 1: 'perut', 2: 'dada', 3: 'leher', 4: 'kepala', 5: 'bahu', 6: 'lengan atas', 7: 'lengan bawah',
  8: 'tangan', 9: 'bahu', 10: 'lengan atas', 11: 'lengan bawah', 12: 'tangan', 13: 'panggul', 14: 'paha', 15: 'betis', 16: 'kaki',
  17: 'paha', 18: 'betis', 19: 'kaki' };
const SIDED = new Set([5, 6, 7, 8, 9, 10, 11, 12, 14, 15, 16, 17, 18, 19]);

export function initAnim(ctx) {
  const { S, busy, getArc, heads, setMember, record, renderEdits, toast, toastErr, afterEditToast, setPlaying, charName, download } = ctx;
  const A = { k: -1, idx: -1, doc: null, orig: new Map(), preview: null, joint: -1, skel: new Map(), srcMotion: null, pose: null };

  // ---------------------------------------------------------------------------------------------- the motion in view
  const cur = () => (A.doc && A.idx >= 0 ? A.doc.slots[A.idx] : null);
  const mo = () => S.motions[A.k];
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
    const fx = eventEdges(m.groups[1], m.frames).filter(([, b]) => b >= 28).length;
    return `${n(0) + n(2)} tanda game · ${fx} efek · ${n(3)} suara`;
  }

  function render() {
    const box = $('animInfo'), m = cur();
    $('animBody').hidden = !m;
    if (!m) {
      box.innerHTML = `<p class="muted small">${S.view ? 'Pilih gerakan di bilah bawah tampilan 3D (bukan "Pose diam").' : 'Buka model karakter dulu, lalu pilih gerakannya.'}</p>`;
      return;
    }
    const f = mo(), set = motionSetLabel(short(f.name), S.char || '');
    const seam = loopSeam(m);
    box.innerHTML = `<div class="anim-head"><b>${esc(set)} · Gerak #${A.idx}</b>` +
      `<span class="xs muted">${esc(f.path.split('/').pop())} · ${m.frames} frame (${(m.frames / 60).toFixed(2)} dtk) · ${esc(fmtLoop(m))} · ${m.tracks.length} track</span>` +
      `<span class="xs muted">${esc(eventSummary(m))}${seam ? ` · sambungan loop ${seam.rot.toFixed(1)}°` : ''}</span></div>` +
      `<div class="row" id="animEdited"></div>`;
    origDoc(f.path, f.name).then(o => {
      const el = $('animEdited');
      if (!el || cur() !== m) return;
      const om = o && o.slots[A.idx];
      if (om && !sameMotion(om, m)) {
        el.innerHTML = `<span class="chip ok">diubah</span><button class="btn ghost sm" type="button">${icon('rotate-ccw')}Kembalikan gerak ini</button>`;
        el.querySelector('button').onclick = () => commit(cloneMotion(om), `Gerak #${A.idx} dikembalikan`, null);
      } else el.innerHTML = '';
    });
    renderTiming(); renderPose(); renderSwapTarget(); frameChanged();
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
  async function commit(m, label, note) {
    const f = mo();
    if (!f) return;
    const errs = checkMotion(m, targetSkeleton()).filter(p => p.level === 'err');
    if (errs.length) { toastErr(new Error(errs.map(e => e.text).join('; ')), 'Gerak ini akan merusak game'); return; }
    const done = busy('Menulis gerakan…');
    try {
      const arc = await getArc(f.path), mem = arc.get(f.name, TYPES.LMT), doc = readLmt(mem.data);
      doc.slots[A.idx] = m;
      const bytes = writeLmt(doc);
      // what is written reads back the same (and every other motion with it)
      const back = readLmt(bytes);
      if (!sameMotion(back.slots[A.idx], m) || doc.slots.some((x, i) => i !== A.idx && !sameMotion(x, back.slots[i]))) throw new Error('LMT tidak terbaca kembali sama');
      const key = f.name + ':' + TYPES.LMT, old = (S.notes.get(f.path) || new Map()).get(key);
      await record(label, () => setMember(f.path, f.name, TYPES.LMT, bytes, composeNote(old, A.idx, note)));
      f.data = (await getArc(f.path)).get(f.name, TYPES.LMT).data;
      A.doc = readLmt(f.data); A.preview = null; A.pose = null;
      relabel();
      show(cur());
      resetPoseInputs();
      render();
      afterEditToast(label);
    } catch (e) { toastErr(e, 'Gerakan tidak bisa disimpan'); } finally { done(); }
  }
  /** "Gerak #5: kecepatan 150%, potong 3-40; Gerak #7: ..." */
  function composeNote(old, idx, text) {
    const parts = (old && old !== 'diubah' ? old.split('; ') : []).filter(Boolean), tag = `Gerak #${idx}: `;
    const i = parts.findIndex(p => p.startsWith(tag));
    if (text === null) { if (i >= 0) parts.splice(i, 1); }
    else if (i >= 0) parts[i] = (parts[i] + ', ' + text).slice(0, 300);
    else parts.push(tag + text);
    return parts.join('; ') || 'diubah';
  }
  function relabel() {
    const sel = $('motionSel'), o = [...sel.options].find(x => x.value === A.k + ':' + A.idx), m = cur();
    if (o && m) o.textContent = motionLabel(short(mo().name), S.char || '', { index: A.idx, frames: m.frames, loop: m.loop });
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
    await fillSwapSets();
  }
  async function fillSwapSets() {
    const pl = $('animSrcChar').value, sel = $('animSrcSet');
    if (!pl) return;
    A.srcSets = await motionSets(pl);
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
    const pl = $('animSrcChar').value;
    sel.innerHTML = listMotions(d).map(m => `<option value="${m.index}">${esc(motionLabel(short(s.name), pl, m))}</option>`).join('');
    const want = String(A.idx);
    if ([...sel.options].some(o => o.value === want)) sel.value = want;
    $('animSrcEvents').value = pl === S.char ? 'source' : 'flags';
  }
  function renderSwapTarget() {
    const m = cur();
    $('animSwapTarget').textContent = m ? `Slot ini: Gerak #${A.idx} · ${m.frames} f · ${fmtLoop(m)}` : '';
  }

  async function buildSwap() {
    const s = A.srcSets && A.srcSets[+$('animSrcSet').value], idx = +$('animSrcMotion').value, pl = $('animSrcChar').value;
    if (!s || !cur()) return null;
    const src = readLmt(s.data).slots[idx];
    if (!src) throw new Error('gerak sumber kosong');
    const dst = targetSkeleton(), from = await skeletonOf(pl);
    const ev = $('animSrcEvents').value;
    let { motion, report } = retarget(src, pl === S.char ? dst : from, dst, { events: ev, target: cur() });
    if ($('animFitLen').checked && motion.frames !== cur().frames) {
      const before = motion.frames;
      motion = setLength(motion, cur().frames);
      report.notes.push(`panjang disamakan dengan slot: ${before} → ${motion.frames} frame`);
    }
    if (ev === 'target') motion.groups = eventsFor(src, motion.frames, 'target', cur());
    // the loop: a looping slot stays looping
    if (cur().loop !== NO_LOOP && motion.loop === NO_LOOP) { motion.loop = 0; report.notes.push('slot ini berulang: gerak baru dibuat berulang dari frame 0'); }
    return { motion, report, label: `${pl === S.char ? '' : charName(pl) + ' '}${motionSetLabel(short(s.name), pl).split(' · ')[0]} #${idx}`, pl, idx, set: s };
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
    S.viewer.setMarker && S.viewer.setMarker(boneOfJoint(A.joint));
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
  $('animSrcChar').onchange = () => fillSwapSets().catch(toastErr);
  $('animSrcSet').onchange = () => fillSwapMotions().catch(toastErr);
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
    try {
      const r = await buildSwap();
      if (!r) return;
      await commit(r.motion, `Gerak #${A.idx} diganti: ${r.label}`, `diganti ${r.label}`);
      $('animSwapReport').innerHTML = renderReport(r.report, r.motion);
    } catch (e) { toastErr(e, 'Gerak sumber tidak bisa dipakai'); }
  };
  for (const id of ['animSpeed', 'animTrimA', 'animTrimB', 'animLoopAt']) $(id).addEventListener('input', previewTiming);
  $('animLoopMode').onchange = () => { $('animLoopAt').disabled = $('animLoopMode').value === 'once'; previewTiming(); };
  $('animTrimFromA').onclick = () => { $('animTrimA').value = frameNow(); previewTiming(); };
  $('animTrimFromB').onclick = () => { $('animTrimB').value = frameNow(); previewTiming(); };
  $('animTimeApply').onclick = () => {
    const { motion, text } = buildTiming();
    if (!text) { toast('Tidak ada yang diubah.'); return; }
    commit(motion, `Gerak #${A.idx}: ${text}`, text);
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
    commit(motion, `Gerak #${A.idx}: ${text}`, text);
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
    commit(out, `Gerak #${A.idx}: key frame ${f} ${jointLabel(A.joint).split(' · ')[0]} dihapus`, `key ${f} dihapus`);
  };
  $('frameSlider').addEventListener('input', frameChanged);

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
      await commit(r.motion, `Gerak #${A.idx} dari ${name}`, `animasi ${name}`);
      $('animGlbImport').hidden = true; A.glb = null;
    } catch (e) { toastErr(e, 'Animasi tidak bisa dipakai'); }
  };

  return {
    motionSelected, refresh, pick,
    enter: async () => { render(); frameChanged(); try { await fillSwapChars(); } catch (e) { console.warn(e); } },
    leave: () => { if (A.preview || A.pose) cancelPreview(); S.viewer.setMarker && S.viewer.setMarker(-1); },
    frameChanged, state: A,
  };
}
