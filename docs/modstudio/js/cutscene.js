// The "Cutscene" view: a scene of rom/demo/ev*/*.arc played back from its own data.
//   the scene's scheduler (SDL demo\evX\name\name, lds.js): MotionCamera (mpCameraList = the MCL, mCut + mFrame per
//   scene frame), the actors (objects with "Char ID" = player number + 1 and "Char TYPE": 1 body, 2 close-up face,
//   3 / 4 close-up hands, 5 weapons; mpMotionList = the LMT of the cut, mMotion.mMotionNo, mMotion.mFrame, Draw),
//   props (mpModel + motions), lights, captions (IdCaption.mMsgId) ...
//   the camera list (MCL, mcl.js): eye, target, rotation and field of view baked per frame, per cut.
// Actors use the player's own models (plNNN_model, plNNN_ev_face, plNNN_ev_hand) posed on the CPU every frame with
// the cut's motion (root translation included); the camera follows the cuts (2.35:1 letterbox). A stage can be
// loaded behind them (the scene's positions are the stage's world coordinates).
import * as THREE from 'three';
import { Arc, TYPES } from './arc.js';
import { parseRmd } from './rmd.js';
import { texRGBA } from './tex.js';
import { listMotions, readMotion, sampleKeys, Poser, mul } from './lmt.js';
import { parseLds } from './lds.js';
import { parseMcl, cameraAt, MCL_TYPE } from './mcl.js';
import { MapViewer } from './mapviewer.js';
import { esc, icon } from './shell.js';
import { captionSet, drawCaption } from './captions.js';

const $ = id => document.getElementById(id);
const short = n => n.split('\\').pop();
const SDL = 0x4c0db839;
const PART = { 1: 'badan', 2: 'wajah close-up', 3: 'tangan kiri', 4: 'tangan kanan', 5: 'senjata' };

/** a property's value at a scene frame: step for flags / ids / resources, linear for numbers and vectors */
export function propAt(prop, f) {
  const ks = prop && prop.keys;
  if (!ks || !ks.length) return undefined;
  let i = 0;
  while (i + 1 < ks.length && ks[i + 1].frame <= f) i++;
  const a = ks[i], b = ks[i + 1];
  if (!b || a.interp === 0 || typeof a.value !== 'number' && !Array.isArray(a.value) || f <= a.frame) return a.value;
  const t = Math.min(1, (f - a.frame) / Math.max(1, b.frame - a.frame));
  return Array.isArray(a.value) ? a.value.map((v, k) => v + (b.value[k] - v) * t) : a.value + (b.value - a.value) * t;
}
const shown = v => v === undefined || ((v >>> 24) & 1) === 1;

class CutsceneViewer extends MapViewer {
  constructor(canvas) {
    super(canvas);
    this.camera.near = 5; this.camera.updateProjectionMatrix();
    this.scene.background = new THREE.Color(0x1b1d22);
    const grid = new THREE.GridHelper(20000, 40, 0x555a66, 0x34373f);
    this.scene.add(grid);
    this.grid = grid;
    this.follow = true;           // the scene's camera, else the fly camera
    this.letterbox = 2.35;
  }
  /** re-skin an actor's meshes for a motion frame; root: the motion's own translation of the whole model */
  pose(actor, motion, frame, follow = null) {
    const P = actor.poser, world = P.pose(motion, frame, { follow });
    const rt = motion.tracks.find(t => t.joint === 255 && t.usage === 4);
    const T = rt ? sampleKeys(rt.keys, frame, false) : [0, 0, 0];
    const root = Float64Array.from([1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, T[0], T[1], T[2], 1]);
    // bones above the animated joints (the model's root, its part bones) stay in the bind pose near the origin, while
    // joint 0 carries the actor to its place in the world: they move by joint 0's offset
    if (!actor.free) {
      const recs = new Set(P.recs.map(r => r.node)), bones = actor.model.bones, under = new Array(bones.length).fill(false);
      for (let i = 0; i < bones.length; i++) for (let k = i, g = 0; k >= 0 && g < 64; k = bones[k].parent, g++) if (recs.has(k)) { under[i] = true; break; }
      actor.free = bones.map((b, i) => !under[i]);
      const j0 = P.recs.find(r => r.joint === 0);
      actor.j0 = j0 ? j0.node : -1;
    }
    let off = actor.bodyOff || null;           // close-up parts: the body's offset
    if (actor.j0 >= 0 && world[actor.j0] && !follow) {
      const w = world[actor.j0], b = P.bind[actor.j0];
      off = [w[12] - b[12], w[13] - b[13], w[14] - b[14]];
    }
    actor.off = off;
    const skin = world.map((w, i) => {
      if (!w) return null;
      let m = mul(w, P.invBind[i]);
      if (off && actor.free[i]) m = Float64Array.from([1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, off[0], off[1], off[2], 1]);
      return mul(root, m);
    });
    actor.world = world;
    for (const mesh of actor.meshes) {
      const g = mesh.userData.object.geometry, P = mesh.geometry.attributes.position, N = mesh.geometry.attributes.normal, out = P.array, on = N.array, nv = g.pos.length / 3;
      for (let v = 0; v < nv; v++) {
        const x = g.pos[v * 3], y = g.pos[v * 3 + 1], z = g.pos[v * 3 + 2];
        let ax = 0, ay = 0, az = 0, nx = 0, ny = 0, nz = 0, ws = 0;
        for (let k = 0; k < 4; k++) {
          const w = g.skinW[v * 4 + k], M = w > 0 && skin[g.skinI[v * 4 + k]];
          if (!M) continue;
          ws += w; ax += w * (M[0] * x + M[4] * y + M[8] * z + M[12]); ay += w * (M[1] * x + M[5] * y + M[9] * z + M[13]); az += w * (M[2] * x + M[6] * y + M[10] * z + M[14]);
          if (g.nrm) { const a = g.nrm[v * 3], b = g.nrm[v * 3 + 1], c = g.nrm[v * 3 + 2]; nx += w * (M[0] * a + M[4] * b + M[8] * c); ny += w * (M[1] * a + M[5] * b + M[9] * c); nz += w * (M[2] * a + M[6] * b + M[10] * c); }
        }
        if (!ws) continue;
        out[v * 3] = ax / ws; out[v * 3 + 1] = ay / ws; out[v * 3 + 2] = az / ws;
        if (g.nrm) { const l = Math.hypot(nx, ny, nz) || 1; on[v * 3] = nx / l; on[v * 3 + 1] = ny / l; on[v * 3 + 2] = nz / l; }
      }
      P.needsUpdate = true; N.needsUpdate = true;
      mesh.geometry.computeBoundingSphere();
    }
  }
  setShot(cam) {
    const c = this.camera;
    c.position.set(cam.eye[0], cam.eye[1], cam.eye[2]);
    c.up.set(0, 1, 0);
    c.lookAt(cam.target[0], cam.target[1], cam.target[2]);
    if (Math.abs(c.fov - cam.fov) > 0.01) { c.fov = cam.fov; c.updateProjectionMatrix(); }
    const e = new THREE.Euler().setFromQuaternion(c.quaternion, 'YXZ');
    this.yaw = e.y; this.pitch = e.x;          // the fly camera continues from here when "follow" is off
  }
  tick() {
    const dt = Math.min(0.1, this.clock.getDelta());
    if (this.onTick) this.onTick(dt);
    if (!this.follow) {
      const k = this.keys, sp = this.speed * dt * (k.has('shift') ? 4 : 1);
      if (k.size) this.move((k.has('d') ? sp : 0) - (k.has('a') ? sp : 0), (k.has('e') ? sp : 0) - (k.has('q') ? sp : 0), (k.has('w') ? sp : 0) - (k.has('s') ? sp : 0));
      const c = this.camera;
      c.rotation.order = 'YXZ'; c.rotation.y = this.yaw; c.rotation.x = this.pitch; c.rotation.z = 0;
    }
    if (this.lightsWorld) { this.camera.updateMatrixWorld(); this.updateLightDirs(); }
    // the 2.35:1 band of the scene's camera, letterboxed
    const r = this.renderer, size = r.getSize(new THREE.Vector2()), W = size.x, H = size.y;
    let vh = H, vy = 0;
    if (this.follow && this.letterbox && W / H < this.letterbox) { vh = Math.round(W / this.letterbox); vy = Math.round((H - vh) / 2); }
    const aspect = W / vh;
    if (Math.abs(this.camera.aspect - aspect) > 1e-3) { this.camera.aspect = aspect; this.camera.updateProjectionMatrix(); }
    r.setScissorTest(true);
    r.setViewport(0, 0, W, H); r.setScissor(0, 0, W, H); r.setClearColor(0x000000, 1); r.clear();
    r.setViewport(0, vy, W, vh); r.setScissor(0, vy, W, vh);
    r.render(this.scene, this.camera);
    r.setScissorTest(false);
  }
}

export function initCutsceneView(ctx) {
  const { S, busy, busyText, registerView, getArc, toast, toastErr, openInChars } = ctx;
  const C = { list: null, cur: null, f: 0, playing: false, viewer: null };

  $('cutView').innerHTML = `
  <div class="vbar">
    <select id="cutPick" aria-label="Cutscene"><option value="">Memuat daftar…</option></select>
    <select id="cutStage" aria-label="Latar (stage)"><option value="">Tanpa latar</option></select>
    <label class="chk small"><input id="cutFollow" type="checkbox" checked> Kamera adegan</label>
    <span id="cutStats" class="count muted xs"></span>
  </div>
  <div class="map-body">
    <div class="map-stage"><canvas id="cutCanvas" aria-label="Cutscene 3D. Klik aktor untuk teksturnya."></canvas>
      <div id="cutCaption" class="cut-caption" aria-live="polite"></div>
      <div class="map-hud"><span id="cutPos" class="mono"></span></div>
    </div>
    <aside id="cutInfo" class="side sheet" aria-label="Isi adegan"></aside>
  </div>
  <div class="timeline">
    <button id="cutPlay" class="iconbtn" type="button" aria-label="Putar / jeda (Spasi)">${icon('play')}</button>
    <input id="cutScrub" type="range" min="0" max="1" step="1" value="0" aria-label="Frame adegan">
    <span id="cutFrame" class="mono xs">0 / 0</span>
    <div id="cutMarks" class="cut-marks" aria-hidden="true"></div>
  </div>`;

  async function listScenes() {
    const out = [];
    for (const e of S.game.list('nativeWii/rom/demo/')) {
      if (!e.dir) continue;
      for (const f of S.game.list(`nativeWii/rom/demo/${e.name}/`)) if (!f.dir && f.name.endsWith('.arc')) out.push({ path: `nativeWii/rom/demo/${e.name}/${f.name}`, group: e.name, name: f.name.replace('.arc', '') });
    }
    return out;
  }
  const GROUPS = { evi: 'evi (gambar)', evm: 'evm (misi)', evp: 'evp (cerita karakter)', evr: 'evr', evs: 'evs (pertemuan)', evt: 'evt' };
  async function enter() {
    if (!C.viewer) {
      C.viewer = new CutsceneViewer($('cutCanvas'));
      C.viewer.onTick = dt => { if (C.playing && C.cur) { C.f += dt * 60; if (C.f >= C.cur.total) C.f = 0; frame(C.f); } };
      $('cutCanvas').addEventListener('pointerdown', e => { C.down = [e.clientX, e.clientY]; });
      $('cutCanvas').addEventListener('pointerup', e => { if (C.down && Math.hypot(e.clientX - C.down[0], e.clientY - C.down[1]) < 5) pick(e.clientX, e.clientY); C.down = null; });
    }
    C.viewer.setActive(true);
    if (C.list) return;
    C.list = await listScenes();
    const groups = new Map();
    C.list.forEach((s, i) => { if (!groups.has(s.group)) groups.set(s.group, []); groups.get(s.group).push(i); });
    $('cutPick').innerHTML = '<option value="">Pilih cutscene…</option>' + [...groups].map(([g, ids]) => `<optgroup label="${esc(GROUPS[g] || g)}">` + ids.map(i => `<option value="${i}">${esc(C.list[i].name)}</option>`).join('') + '</optgroup>').join('');
    const stages = S.game.list('nativeWii/rom/stage/').filter(e => e.dir && /^st\d{3}$/.test(e.name)).map(e => e.name);
    $('cutStage').innerHTML = '<option value="">Tanpa latar</option>' + stages.map(s => `<option value="${s}">${s}</option>`).join('');
    $('cutStats').textContent = `${C.list.length} cutscene`;
    const first = C.list.findIndex(s => s.name === 'evp000_00');
    if (first >= 0) { $('cutPick').value = String(first); await open(first); }
  }

  async function open(i) {
    const sc = C.list[i], done = busy('Membuka ' + sc.name + '…');
    try {
      const v = C.viewer;
      v.clearMap();
      C.playing = false; setPlay(false);
      const arc = await getArc(sc.path);
      const sdlM = arc.members.filter(m => m.type === SDL && !/demo\\cmn\\/.test(m.name)).sort((a, b) => b.size - a.size)[0];
      if (!sdlM) throw new Error('adegan ini tidak punya jadwal (SDL)');
      const lds = parseLds(sdlM.data);
      const camObj = lds.objects.find(o => o.props.has('mpCameraList'));
      let cuts = [];
      const camRes = camObj && camObj.props.get('mpCameraList').keys[0] && camObj.props.get('mpCameraList').keys[0].value;
      if (camRes && camRes.path) { const m = arc.get(camRes.path, MCL_TYPE); if (m) cuts = parseMcl(m.data); }
      // the length: the last key of anything
      let total = 1;
      for (const o of lds.objects) for (const p of o.props.values()) for (const k of p.keys) total = Math.max(total, k.frame + 1);
      if (camObj && cuts.length) {
        const cutP = camObj.props.get('mCut'), last = cutP && cutP.keys[cutP.keys.length - 1];
        if (last && cuts[last.value]) total = Math.max(total, last.frame + cuts[last.value].frames);
      }
      // actors and props
      const actors = [], loaded = new Map();
      const lmtCache = new Map();
      const motionOf = (path, idx) => {
        const key = path + '#' + idx;
        if (lmtCache.has(key)) return lmtCache.get(key);
        const m = arc.get(path, TYPES.LMT), lm = m && listMotions(m.data).find(x => x.index === idx);
        const mo = lm ? readMotion(m.data, lm) : null;
        lmtCache.set(key, mo);
        return mo;
      };
      for (const o of lds.objects) {
        const id = propAt(o.props.get('Char ID'), 0), type = propAt(o.props.get('Char TYPE'), 0), modelRes = propAt(o.props.get('mpModel'), 0);
        let path = null, rmd = null;
        if (id !== undefined && type >= 1 && type <= 4) {
          const pl = 'pl' + String(id - 1).padStart(3, '0'), dir = `nativeWii/rom/player/${pl}/`;
          path = dir + pl + (type === 1 ? '_model.arc' : type === 2 ? '_ev_face.arc' : '_ev_hand.arc');
          rmd = type === 1 ? `model\\game\\${pl}\\${pl}` : type === 2 ? `model\\game\\${pl}\\${pl}_face` : `model\\game\\${pl}\\${pl}_hand${type === 3 ? 'l' : 'r'}`;
        } else if (modelRes && modelRes.path) { path = sc.path; rmd = modelRes.path; }
        if (!path || !S.game.has(path)) continue;
        busyText(`Memuat ${short(rmd)}…`);
        const a = path === sc.path ? arc : await getArc(path), mem = a.get(rmd, TYPES.RMD);
        if (!mem) continue;
        // textures: the part's ARC, the scene's, then the character's model ARC (close-up parts share the body's)
        const pool = [a, arc];
        if (id !== undefined) { const bp = `nativeWii/rom/player/pl${String(id - 1).padStart(3, '0')}/pl${String(id - 1).padStart(3, '0')}_model.arc`; if (S.game.has(bp) && bp !== path) pool.push(await getArc(bp)); }
        const model = parseRmd(mem.data);
        const tex = new Map();
        for (const nm of new Set(model.materials.flatMap(x => x.layers.map(l => l.tex)))) {
          const full = model.wrapper.texPaths.find(p => short(p) === nm) || rmd.slice(0, rmd.lastIndexOf('\\') + 1) + nm;
          const src = pool.find(x => x.get(full, TYPES.TEX)), t = src && src.get(full, TYPES.TEX);
          if (!t) continue;
          try { const p = src.get(full, TYPES.PLT), r = texRGBA(t.data, p && p.data); tex.set(nm, v.texFor(full, { rgba: r.rgba, w: r.w, h: r.h })); } catch { /* skip */ }
        }
        const before = v.statics.length;
        const info = { rmd, arc: path, detail: id !== undefined ? `${esc(o.name)} · ${S.charName('pl' + String(id - 1).padStart(3, '0'))} · ${PART[type]}` : esc(o.name),
          actions: openInChars ? [{ label: 'Buka di Karakter (edit tekstur)', run: () => openInChars(path, rmd) }] : [] };
        v.addModel(model, tex, null, 'soldier', info);
        const meshes = v.statics.slice(before).map(s => s.mesh);
        for (const m of meshes) m.frustumCulled = false;
        MapViewer.ownBuffers(meshes);
        actors.push({ obj: o, name: o.name, model, poser: new Poser(model), meshes, path, rmd, type, id });
        loaded.set(o.name, true);
        await new Promise(r => setTimeout(r, 0));
      }
      // lights: the scene's object lights (directions keyed; neutral colours scaled)
      const kl = lds.objects.find(o => o.name === 'obj_keyLight'), bl = lds.objects.find(o => o.name === 'obj_backLight'), al = lds.objects.find(o => o.name === 'obj_AmbientLight');
      C.lights = { kl, bl, al };
      // captions: the translation base brings the timing (its scene scheduler) and the caption set (rom/battle.arc)
      const base = S.baseFiles ? await S.baseFiles([sc.path, 'nativeWii/rom/battle.arc']) : new Map();
      let capLds = lds, capFrom = 'JP';
      if (base.get(sc.path)) {
        try {
          const pa = Arc.parse(base.get(sc.path)), pm = pa.members.filter(m => m.type === SDL && !/demo\\cmn\\/.test(m.name)).sort((a, b) => b.size - a.size)[0];
          if (pm) { capLds = parseLds(pm.data); capFrom = 'terjemahan'; }
        } catch (e) { console.warn('caption sdl', e); }
      }
      let capSet = null;
      try { capSet = (base.get('nativeWii/rom/battle.arc') && captionSet(Arc.parse(base.get('nativeWii/rom/battle.arc')))) || captionSet(arc); } catch (e) { console.warn('caption set', e); }
      C.cur = { sc, arc, lds, camObj, cuts, total, actors, motionOf, caption: capLds.objects.find(o => o.props.has('mMsgId')), capSet, capFrom, capCache: new Map() };
      $('cutScrub').max = total - 1;
      // cut marks on the timeline
      const cutP = camObj && camObj.props.get('mCut');
      $('cutMarks').innerHTML = cutP ? cutP.keys.map(k => `<i style="left:${(100 * k.frame / total).toFixed(2)}%"></i>`).join('') : '';
      C.f = 0; frame(0);
      if (cuts.length) v.follow = $('cutFollow').checked; else { v.follow = false; $('cutFollow').checked = false; }
      if (!cuts.length && actors.length) { const m = actors[0].meshes.find(x => x.visible) || actors[0].meshes[0]; if (m) { m.geometry.computeBoundingSphere(); v.lookAt(m.geometry.boundingSphere.center.clone(), 500); } }
      info();
      const capN = C.cur.caption ? C.cur.caption.props.get('mMsgId').keys.filter(k => k.value >= 0).length : 0;
      $('cutStats').textContent = `${total} frame (${(total / 60).toFixed(1)} s), ${cuts.length} potongan kamera, ${actors.length} model` + (capN ? `, ${capN} teks (${C.cur.capFrom})` : '');
    } catch (e) { toastErr(e, 'Cutscene tidak bisa dibuka'); } finally { done(); }
  }

  function frame(f) {
    const X = C.cur, v = C.viewer;
    if (!X) return;
    $('cutScrub').value = Math.floor(f);
    $('cutFrame').textContent = `${Math.floor(f)} / ${X.total}`;
    for (const A of X.actors) {
      const o = A.obj, res = propAt(o.props.get('mpMotionList'), f), no = propAt(o.props.get('mMotion.mMotionNo'), f), mf = propAt(o.props.get('mMotion.mFrame'), f);
      const vis = shown(propAt(o.props.get('Draw'), f));
      const mo = res && res.path ? X.motionOf(res.path, no || 0) : null;
      for (const m of A.meshes) m.visible = vis && !!mo;
      if (!vis || !mo) continue;
      // close-up face and hands ride on the body's bones of the same name
      let follow = null;
      if (A.type >= 2) {
        const body = X.actors.find(B => B.type === 1 && B.id === A.id && B.world);
        if (body) {
          follow = new Map();
          const byName = new Map(body.model.bones.map((b, i) => [b.name, i]));
          A.model.bones.forEach((b, i) => { const k = byName.get(b.name); if (k !== undefined && b.name !== 'null' && body.world[k]) follow.set(i, body.world[k]); });
          if (!follow.size) follow = null;
          A.bodyOff = body.off;
        }
      }
      v.pose(A, mo, Math.min(mo.frames - 1, Math.max(0, mf || 0)), follow);
    }
    if (X.camObj && X.cuts.length && v.follow) {
      const c = propAt(X.camObj.props.get('mCut'), f), cf = propAt(X.camObj.props.get('mFrame'), f);
      const cut = X.cuts[c || 0];
      if (cut) v.setShot(cameraAt(cut, cf || 0));
    }
    // lights
    const L = C.lights;
    if (L.kl) {
      const d = propAt(L.kl.props.get('mDir'), f), s = propAt(L.kl.props.get('mColorScale'), f) || [1, 1, 1];
      const b = L.bl && propAt(L.bl.props.get('mDir'), f), bs = (L.bl && propAt(L.bl.props.get('mColorScale'), f)) || [0.6, 0.6, 0.6];
      const as = (L.al && propAt(L.al.props.get('mColorScale'), f)) || [0.7, 0.7, 0.7];
      if (d) v.setLighting({ obj: { key: { dir: d, color: [0.62 * s[0], 0.6 * s[1], 0.56 * s[2]] }, back: { dir: b || [0, 0.3, 1], color: [0.32 * bs[0], 0.36 * bs[1], 0.42 * bs[2]] }, ambient: [0.5 * as[0], 0.5 * as[1], 0.52 * as[2]] } });
    }
    const id = X.caption ? propAt(X.caption.props.get('mMsgId'), f) : undefined;
    const box = $('cutCaption');
    if (box.dataset.id !== String(id)) {
      box.dataset.id = String(id);
      box.innerHTML = '';
      if (id !== undefined && id >= 0) {
        let cv = X.capCache.get(id);
        if (cv === undefined) { cv = X.capSet ? drawCaption(X.capSet, id) : null; X.capCache.set(id, cv); }
        if (cv) { cv.className = 'cut-cap-img'; cv.setAttribute('aria-label', `Teks adegan #${id}`); box.appendChild(cv); }
        else box.textContent = `Teks adegan #${id}`;
      }
    }
  }

  function setPlay(on) { C.playing = on; $('cutPlay').innerHTML = icon(on ? 'pause' : 'play'); }
  function info() {
    const X = C.cur;
    if (!X) { $('cutInfo').innerHTML = ''; return; }
    const parts = X.actors.map((A, k) => `<li><button type="button" class="linkrow" data-actor="${k}">${esc(A.name)} <span class="muted">${A.id !== undefined ? esc(S.charName('pl' + String(A.id - 1).padStart(3, '0'))) + ' · ' + PART[A.type] : esc(short(A.rmd))}</span></button> <button type="button" class="linkish xs" data-open="${k}">buka</button></li>`).join('');
    const missing = X.lds.objects.filter(o => o.props.has('Char ID') && !X.actors.some(A => A.obj === o)).map(o => o.name);
    $('cutInfo').innerHTML = `<div class="side-head"><b>${esc(X.sc.name)}</b></div><span class="xs muted mono">${esc(X.sc.path)}</span>
      <p class="xs muted">Kamera dan gerakan dari data adegan; pilih latar (stage) bila tahu tempatnya. Klik aktor di layar untuk teksturnya.</p>
      <b class="small">Model</b><ul class="sum-list">${parts}</ul>
      ${missing.length ? `<p class="xs muted">Belum ditampilkan: ${missing.slice(0, 20).map(esc).join(', ')}${missing.length > 20 ? ' …' : ''} (senjata dan bagian lain).</p>` : ''}
      <b class="small">Objek jadwal</b><p class="xs muted">${X.lds.objects.length} objek: ${esc(X.lds.objects.slice(0, 40).map(o => o.name).filter(Boolean).join(', '))}</p>`;
    $('cutInfo').querySelectorAll('[data-open]').forEach(b => { b.onclick = () => { const A = X.actors[+b.dataset.open]; if (openInChars) openInChars(A.path, A.rmd); }; });
    $('cutInfo').querySelectorAll('[data-actor]').forEach(b => { b.onclick = () => { const A = X.actors[+b.dataset.actor]; C.viewer.highlight && null; A.meshes.forEach(m => { if (m.material.uniforms && m.material.uniforms.highlight) { m.material.uniforms.highlight.value = 1; setTimeout(() => { m.material.uniforms.highlight.value = 0; }, 900); } }); }; });
  }
  function pick(x, y) {
    const v = C.viewer, r = v.canvas.getBoundingClientRect(), p = new THREE.Vector2(((x - r.left) / r.width) * 2 - 1, -((y - r.top) / r.height) * 2 + 1);
    const ray = new THREE.Raycaster();
    ray.setFromCamera(p, v.camera);
    const hit = ray.intersectObjects(v.statics.filter(s => s.mesh.visible && s.kind === 'soldier').map(s => s.mesh), false)[0];
    if (!hit) return;
    const u = hit.object.userData, A = C.cur.actors.find(a => a.meshes.includes(hit.object));
    $('cutInfo').innerHTML = `<div class="side-head"><b>${esc(short(u.info.rmd))}</b><button class="iconbtn" type="button" id="cutInfoClose" aria-label="Tutup">${icon('x')}</button></div>
      <span class="small">${u.info.detail}</span><span class="xs muted">${esc(u.info.arc)} · material ${esc(u.material.name)}</span>
      <b class="small">Tekstur</b><div class="map-tex">${u.layers.map(L => `<button type="button" class="btn quiet sm" data-tex="${esc(L.tex)}">Edit ${esc(L.tex)}</button>`).join('')}</div>
      <div class="row">${(u.info.actions || []).map((a, k) => `<button type="button" class="btn primary sm" data-act="${k}">${esc(a.label)}</button>`).join('')}</div>`;
    $('cutInfo').querySelectorAll('[data-tex]').forEach(b => { b.onclick = () => S.allTex.focus(b.dataset.tex, A && A.path); });
    $('cutInfo').querySelectorAll('[data-act]').forEach(b => { b.onclick = () => u.info.actions[+b.dataset.act].run(); });
    $('cutInfoClose').onclick = info;
  }

  /** the stage's map model behind the scene (only the map; its textures capped) */
  async function loadStage(st) {
    const v = C.viewer;
    for (const s of v.statics.filter(x => x.kind === 'map')) { v.scene.remove(s.mesh); s.mesh.geometry.dispose(); }
    v.statics = v.statics.filter(x => x.kind !== 'map');
    v.grid.visible = !st;
    if (!st) return;
    const done = busy('Memuat latar ' + st + '…');
    try {
      const path = `nativeWii/rom/stage/${st}/${st}.arc`, a = await getArc(path);
      for (const m of a.members.filter(x => x.type === TYPES.RMD)) {
        const model = parseRmd(m.data), tex = new Map();
        for (const nm of new Set(model.materials.flatMap(x => x.layers.map(l => l.tex)))) {
          const full = model.wrapper.texPaths.find(p => short(p) === nm);
          const t = full && a.get(full, TYPES.TEX);
          if (!t) continue;
          try { const p = a.get(full, TYPES.PLT), r = texRGBA(t.data, p && p.data, 0); tex.set(nm, v.texFor(full, { rgba: r.rgba, w: r.w, h: r.h })); } catch { /* skip */ }
        }
        v.addModel(model, tex, null, 'map', { rmd: m.name, arc: path });
      }
    } catch (e) { toastErr(e); } finally { done(); }
  }

  $('cutPick').onchange = () => { if ($('cutPick').value !== '') open(+$('cutPick').value); };
  $('cutStage').onchange = () => loadStage($('cutStage').value);
  $('cutFollow').onchange = () => { C.viewer.follow = $('cutFollow').checked; if (C.cur) frame(C.f); };
  $('cutPlay').onclick = () => setPlay(!C.playing);
  $('cutScrub').oninput = () => { setPlay(false); C.f = +$('cutScrub').value; frame(C.f); };
  registerView('cut', {
    enter,
    leave: () => { if (C.viewer) C.viewer.setActive(false); setPlay(false); },
    key: e => { if (e.key === ' ') { e.preventDefault(); setPlay(!C.playing); } },
  });
  return { state: C };
}
