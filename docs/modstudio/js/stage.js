// "Peta": a battle stage with its props where the game puts them.
//   rom/stage/stNNN/stNNN.arc  the map model (world space, cm) + its textures, collision, fog/light schedulers
//   rom/stage/stNNN/mNNN.arc   one mission on that map: props, camps (jinti), gates, sky models, enemy layouts ...
//   TSS (type 015d1b6b, "\0TSS" v3): u16 version, u16 count, then count x 0x60:
//     +0x04 name[32] (an RMD of the stage folder by its last path part), +0x24 position xyz, +0x34 rotation quaternion
//     xyzw, +0x44 scale xyz, +0x54 u32 (draw distance?), +0x58 u32 index, +0x5C u32 kind
//   Names 'null', 'ar', 'em' are markers (areas, enemy spawns) without a model.
//   XFS 19db4587 (mission settings, "\0SFX" v8, values as u32 count + count values in property order) holds mPlInitPos
//   (vec4 x2: player 1 and 2) and mPlAngY (float x2, degrees, facing (sin a, 0, cos a)); found in all 69 missions.
import * as THREE from 'three';
import { Arc, TYPES } from './arc.js';
import { parseRmd } from './rmd.js';
import { parseTex, decodeLevel, parsePlt } from './tex.js';
import { be16, be32, f32, cstr } from './bin.js';
import { MapViewer } from './mapviewer.js';
import { parseLds, ldsFirst } from './lds.js';
import { listMotions, readMotion } from './lmt.js';
import { missionSpawns, enemyModels, spawnMatrices, modelFor, armyName, posedModel, weaponFor, armedModel } from './battlefield.js';

const $ = id => document.getElementById(id);
const esc = s => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;');
const short = n => n.split('\\').pop();
const TSS = 0x015d1b6b, XFS_MISSION = 0x19db4587, SDL = 0x4c0db839;
const TOUCH = matchMedia('(pointer: coarse)').matches || (navigator.deviceMemory && navigator.deviceMemory <= 4);

/** placements of a TSS member: [{name, pos, quat, scale, kind}] */
export function parseTss(d) {
  if (d[1] !== 0x54 || d[2] !== 0x53 || d[3] !== 0x53) throw new Error('not a TSS');
  const n = be16(d, 6), out = [];
  for (let i = 0; i < n; i++) {
    const e = 8 + 0x60 * i;
    if (e + 0x60 > d.length) break;
    out.push({ name: cstr(d.subarray(e + 4, e + 36), 0), pos: [f32(d, e + 0x24), f32(d, e + 0x28), f32(d, e + 0x2C)],
      quat: [f32(d, e + 0x34), f32(d, e + 0x38), f32(d, e + 0x3C), f32(d, e + 0x40)], scale: [f32(d, e + 0x44), f32(d, e + 0x48), f32(d, e + 0x4C)],
      kind: be32(d, e + 0x5C) });
  }
  return out;
}

/**
 * The motion of a moving gimmick model (stNNN-e-NAME): the LMT named stNNN-m-NAME, or a common one named like it
 * (gate), or the mission's stage motion (stNNN_MMM); its first looping motion longer than 2 frames, else motion 0.
 * Only motions whose joints are all the model's own. -> {motion, lmt} or null
 */
export function gimmickMotion(name, model, lmts) {
  const joints = new Set(model.wrapper.records.map(r => r.joint));
  if (!joints.size) return null;
  const base = name.replace(/^.*?-e-/, '').replace(/\d+$/, '');
  const order = [l => l.short === name.replace('-e-', '-m-'), l => base && l.short === base, l => /^st\d{3}_\d{3}$/.test(l.short)];
  for (const test of order) for (const l of lmts.filter(test)) {
    const list = listMotions(l.data);
    const pick = list.find(m => m.loop !== 0xFFFFFFFF && m.frames > 2) || list[0];
    if (!pick) continue;
    const motion = readMotion(l.data, pick);
    if (motion.tracks.every(t => t.joint === 255 || joints.has(t.joint))) return { motion, lmt: l.name, index: pick.index };
  }
  return null;
}

/**
 * The players' start of a mission settings XFS: {pos: [[x,y,z], ...], angY: [deg, ...]} or null.
 * Not a full XFS reader: the first "n vec4 (w = 0) then n angles" run of its data block, which is mPlInitPos + mPlAngY
 * in every mission of the game (checked on all 69).
 */
export function parseMissionStart(d) {
  if (d[1] !== 0x53 || d[2] !== 0x46 || d[3] !== 0x58) return null;
  for (let o = be32(d, 12); o + 8 <= d.length; o += 4) {
    const n = be32(d, o);
    if (n < 1 || n > 4 || o + 8 + 20 * n > d.length) continue;
    const pos = [];
    for (let i = 0; i < n; i++) {
      const b = o + 4 + 16 * i, x = f32(d, b), y = f32(d, b + 4), z = f32(d, b + 8);
      if (be32(d, b + 12) !== 0 || !(Math.abs(x) < 2e5 && Math.abs(y) < 5e4 && Math.abs(z) < 2e5) || (Math.abs(x) < 100 && Math.abs(z) < 100)) break;
      pos.push([x, y, z]);
    }
    if (pos.length !== n) continue;
    const q = o + 4 + 16 * n;
    if (be32(d, q) !== n) continue;
    const angY = pos.map((_, i) => f32(d, q + 4 + 4 * i));
    if (angY.every(a => Math.abs(a) <= 720)) return { pos, angY };
  }
  return null;
}

export function initMapView(ctx) {
  const { S, busy, busyText, registerView, go, toast, toastErr, openInChars } = ctx;
  const M = { viewer: null, stage: null };

  function stages() {
    const out = [];
    for (const e of S.game.list('nativeWii/rom/stage')) {
      if (!e.dir || !/^st\d{3}$/.test(e.name)) continue;
      const dir = `nativeWii/rom/stage/${e.name}/`;
      const missions = S.game.list(dir).filter(x => !x.dir && /^m\d{3}\.arc$/.test(x.name)).map(x => x.name.slice(0, 4));
      out.push({ id: e.name, dir, missions });
    }
    return out;
  }

  async function open() {
    if (!M.viewer) {
      M.viewer = new MapViewer($('mapCanvas'));
      M.viewer.onMove = p => { $('mapPos').textContent = `x ${p.x.toFixed(0)} · y ${p.y.toFixed(0)} · z ${p.z.toFixed(0)}`; };
      let down = null;
      $('mapCanvas').addEventListener('pointerdown', e => { down = [e.clientX, e.clientY, Date.now()]; });
      $('mapCanvas').addEventListener('pointerup', e => {
        if (down && Math.hypot(e.clientX - down[0], e.clientY - down[1]) < 5 && Date.now() - down[2] < 400) pick(e.clientX, e.clientY);
        down = null;
      });
      const list = stages();
      $('mapStage').innerHTML = list.map(s => `<option value="${s.id}">${s.id} (${s.missions.join(', ') || 'tanpa misi'})</option>`).join('');
      M.list = list;
      stageChanged();
    }
  }
  function close() { go('chars'); }

  function stageChanged() {
    const s = M.list.find(x => x.id === $('mapStage').value);
    $('mapMission').innerHTML = '<option value="">Peta saja</option>' + s.missions.map(m => `<option value="${m}">Misi ${m}</option>`).join('');
    if (s.missions.length) $('mapMission').value = s.missions[0];
  }

  async function arcAt(path) {
    if (S.edits.has(path)) return S.edits.get(path);
    const d = await S.game.read(path);
    return d ? Arc.parse(d) : null;
  }

  async function load() {
    const s = M.list.find(x => x.id === $('mapStage').value), mission = $('mapMission').value;
    const done = busy('Memuat peta ' + s.id + '…');
    const t0 = Date.now();
    M.timings = [['start', t0]];
    try {
      const v = M.viewer;
      v.clearMap();
      $('mapInfo').innerHTML = '';
      M.sum = { maps: [], props: [], soldiers: [], officers: null };
      // every ARC of the stage folder: the mission first, the map, then the other missions (shared props)
      const names = [mission ? `${mission}.arc` : null, `${s.id}.arc`, ...s.missions.filter(m => m !== mission).map(m => m + '.arc')].filter(Boolean);
      const arcs = [];
      for (const n of names) { const a = await arcAt(s.dir + n); if (a) arcs.push({ path: s.dir + n, arc: a }); }
      const findMember = (name, type) => { for (const a of arcs) { const m = a.arc.get(name, type); if (m) return { ...a, m }; } return null; };
      const rmdByShort = new Map();
      for (const a of arcs) for (const m of a.arc.members) if (m.type === TYPES.RMD && !rmdByShort.has(m.short)) rmdByShort.set(m.short, { ...a, m });
      const maxTex = TOUCH ? 256 : 512;
      M.texArc = new Map();   // texture name -> the ARC it was read from (the "Edit" button opens that copy)
      const texturesOf = (model, rmdName) => {
        const map = new Map();
        for (const nm of new Set(model.materials.flatMap(x => x.layers.map(l => l.tex)))) {
          const full = model.wrapper.texPaths.find(p => short(p) === nm) || rmdName.slice(0, rmdName.lastIndexOf('\\') + 1) + nm;
          let tex = M.viewer.byTexPath.get(full);
          if (!tex) {
            const f = findMember(full, TYPES.TEX);
            if (!f) continue;
            M.texArc.set(nm, f.path);
            try {
              const t = parseTex(f.m.data);
              let L = t.levels[0];
              for (const lv of t.levels) if (Math.max(L.w, L.h) > maxTex && lv.size) L = lv;
              const p = [8, 9, 10].includes(t.fmt) ? f.arc.get(full, TYPES.PLT) : null;
              let pal = null, palFmt = 0;
              if (p) { const pl = parsePlt(p.data); pal = pl.entries; palFmt = pl.fmt; }
              tex = v.texFor(full, { rgba: decodeLevel(f.m.data, t.fmt, L.w, L.h, L.off, pal, palFmt), w: L.w, h: L.h });
            } catch { continue; }
          }
          map.set(nm, tex);
        }
        return map;
      };
      M.timings.push(['arcs', Date.now()]);
      // 1. the map model(s) of stNNN.arc, as they are (world space)
      const st = arcs.find(a => a.path.endsWith(`${s.id}.arc`));
      let tris = 0, models = 0, props = 0;
      for (const m of st.arc.members.filter(x => x.type === TYPES.RMD)) {
        busyText(`Memuat ${m.short}…`);
        const model = parseRmd(m.data);
        v.addModel(model, texturesOf(model, m.name), null, 'map', { rmd: m.name, arc: st.path });
        tris += model.objects.reduce((n, o) => n + o.tris, 0); models++;
        await new Promise(r => setTimeout(r, 0));
      }
      M.timings.push(['map', Date.now()]);
      // 2. the sky models of the mission (several weathers: the first is shown)
      const skies = [];
      const ma = mission ? arcs.find(a => a.path.endsWith(mission + '.arc')) : null;
      if (ma) for (const m of ma.arc.members) if (m.type === TYPES.RMD && /sky/i.test(m.short)) skies.push(m);
      $('mapSky').innerHTML = '<option value="">Tanpa langit</option>' + skies.map((m, i) => `<option value="${i}">${esc(m.short)}</option>`).join('');
      M.skies = skies.map(m => ({ m, path: ma.path, loaded: false }));
      if (skies.length) { $('mapSky').value = '0'; await showSky(0); }
      M.timings.push(['sky', Date.now()]);
      // 3. the mission's props from its TSS lists
      const placed = new Map();
      if (ma) for (const m of ma.arc.members.filter(x => x.type === TSS)) {
        for (const p of parseTss(m.data)) {
          // (st001-m-bridge01lod1..4 are separate bridge pieces, not LODs: only '_LODn' models are, and no TSS lists one)
          if (/^(null|ar|em)$/i.test(p.name) || /_LOD[1-9]$/i.test(p.name)) continue;
          if (!placed.has(p.name)) placed.set(p.name, []);
          placed.get(p.name).push(p);
        }
      }
      let missing = 0, moving = 0, lodded = 0;
      const lmts = [];
      for (const a of arcs) for (const m of a.arc.members) if (m.type === TYPES.LMT && /^stage\\/.test(m.name)) lmts.push(m);
      for (const [name, list] of placed) {
        const r = rmdByShort.get(name);
        if (!r) { missing += list.length; continue; }
        busyText(`Memuat objek ${name} (${list.length})…`);
        const model = parseRmd(r.m.data);
        const mats = list.map(p => new THREE.Matrix4().compose(new THREE.Vector3(...p.pos), new THREE.Quaternion(...p.quat), new THREE.Vector3(...p.scale)));
        const info = { rmd: r.m.name, arc: r.path, count: list.length };
        const lod = rmdByShort.get(name + '_LOD1');
        const anim = /-e-/.test(name) ? gimmickMotion(name, model, lmts) : null;
        if (anim) {
          v.addAnimated(model, texturesOf(model, r.m.name), mats, 'prop', { ...info, detail: `Bergerak: ${esc(short(anim.lmt))} #${anim.index} (${anim.motion.frames} f)` }, anim);
          moving += list.length;
        } else if (lod) {
          const far = parseRmd(lod.m.data);
          v.addModelLod(model, far, texturesOf(model, r.m.name), texturesOf(far, lod.m.name), mats, 'prop', info);
          lodded += list.length;
        } else v.addModel(model, texturesOf(model, r.m.name), mats, 'prop', info);
        props += list.length; models++;
        M.sum.props.push({ name, rmd: r.m.name, arc: r.path, count: list.length, mats, moving: !!anim, lod: !!lod && !anim });
        await new Promise(r2 => setTimeout(r2, 0));
      }
      M.timings.push(['props', Date.now()]);
      // 4. the soldiers and officers at their places (enemy groups, battalions); models from rom/enemy/mNNN.arc
      let soldiers = 0, officers = 0, noModel = 0, capped = 0;
      const ep = mission ? `nativeWii/rom/enemy/${mission}.arc` : null;
      if (ma && $('mapSoldiers').checked && ep && S.game.has(ep)) {
        busyText('Membaca prajurit…');
        const ea = await arcAt(ep), spawns = missionSpawns(ma.arc), models = enemyModels(ea);
        arcs.push({ path: ep, arc: ea });                       // the officers' textures
        // the soldiers' body/face/gear textures are not in mNNN.arc: each army keeps them in rom/enemy/aNN.arc
        // (model\game\army017_hanyou\em0800_017 uses em0000_017_*_BM from a17.arc)
        const armies = new Set();
        for (const m of ea.members) {
          const k = m.type === TYPES.RMD && /model\\game\\army(\d{3})_/i.exec(m.name);
          if (k && +k[1] < 100) armies.add(k[1].slice(1));
        }
        for (const nn of armies) {
          const ap = `nativeWii/rom/enemy/a${nn}.arc`;
          if (!S.game.has(ap)) continue;
          busyText(`Membaca tekstur pasukan a${nn}…`);
          const aa = await arcAt(ap);
          if (aa) arcs.push({ path: ap, arc: aa });
        }
        const groups = new Map(), offs = [];
        let budget = TOUCH ? 150 : 2000;
        spawns.forEach((sp, i) => {
          const mats = spawnMatrices(sp);
          if (sp.emId >= 100) { for (const m of mats) offs.push({ m, sp }); return; }
          const mem = modelFor(models, sp, i, TOUCH);
          if (!mem) { noModel += sp.num; return; }
          const take = Math.min(mats.length, budget);
          capped += mats.length - take; budget -= take;
          if (!take) return;
          const wep = weaponFor(models, sp), key = mem.name + '|' + (wep ? wep.name : '');
          if (!groups.has(key)) groups.set(key, { mem, wep, mats: [], spawns: [] });
          const g = groups.get(key);
          for (const m of mats.slice(0, take)) { g.mats.push(m); g.spawns.push(sp); }
        });
        for (const g of groups.values()) {
          busyText(`Memuat prajurit ${g.mem.short} (${g.mats.length})…`);
          const lmt = models.motions.get(g.spawns[0].emId);
          const build = mem => {
            let model = posedModel(parseRmd(mem.data), lmt && lmt.data);
            if (g.wep) { try { model = armedModel(model, [{ name: g.wep.short, model: parseRmd(g.wep.data), rmd: g.wep.name }]); } catch (e) { console.warn('weapon', g.wep.name, e); } }
            return model;
          };
          const model = build(g.mem);
          // the far model (Lod1) beyond the LOD distance, on desktops (phones use it for everyone)
          const farMem = !TOUCH && (models.byId.get(g.spawns[0].emId) || []).map(x => x.member === g.mem && x.lod).find(Boolean);
          const detail = k => { const sp = g.spawns[k] || g.spawns[0]; return `mEmId ${sp.emId} · ${armyName(sp.army)} · ${esc(sp.from)} · ${sp.num} prajurit`; };
          const sInfo = { rmd: g.mem.name, arc: ep, count: g.mats.length, detailFor: detail,
            actions: openInChars ? [{ label: 'Buka di Karakter (edit tekstur)', run: () => openInChars(ep, g.mem.name) }] : [] };
          if (farMem) { const far = build(farMem); v.addModelLod(model, far, texturesOf(model, g.mem.name), texturesOf(far, farMem.name), g.mats, 'soldier', sInfo); }
          else v.addModel(model, texturesOf(model, g.mem.name), g.mats, 'soldier', sInfo);
          soldiers += g.mats.length;
          M.sum.soldiers.push({ name: g.mem.short, rmd: g.mem.name, arc: ep, count: g.mats.length, mats: g.mats, emId: g.spawns[0].emId });
          await new Promise(r2 => setTimeout(r2, 0));
        }
        if (offs.length) {
          v.addOfficers(offs.map(o => o.m), { rmd: 'Perwira', arc: ep, count: offs.length,
            detailFor: k => { const sp = offs[k] ? offs[k].sp : offs[0].sp; return `mEmId ${sp.emId} · ${armyName(sp.army)} · ${esc(sp.from)}. Model perwira di ARC misi ini: ${models.officers.map(m => esc(m.short)).join(', ') || '-'}.`; },
            actions: openInChars ? models.officers.map(m => ({ label: `Buka ${m.short}`, run: () => openInChars(ep, m.name) })) : [] });
          officers = offs.length;
          M.sum.officers = { count: offs.length, mats: offs.map(o => o.m), models: models.officers.map(m => ({ name: m.short, rmd: m.name })), arc: ep };
        }
        v.setKindVisible('soldier', $('mapSoldiers').checked);
      }
      M.timings.push(['soldiers', Date.now()]);
      // 5. the mission's lights and fog (its scheduler sdl\mission at frame 0)
      M.lighting = null;
      const sdl = ma && ma.arc.members.find(m => m.type === SDL && /sdl\\mission$/.test(m.name));
      if (sdl) {
        try {
          const L = parseLds(sdl.data), f = (o, p) => ldsFirst(L, o, p);
          const fogObj = L.objects.find(o => /^BasaraFog/.test(o.name) && !/_g\d$/.test(o.name));
          const fp = p => fogObj && fogObj.props.get(p) && fogObj.props.get(p).keys[0] && fogObj.props.get(p).keys[0].value;
          M.lighting = {
            scene: f('scr_InfiniteLight', 'mDir') && { dir: f('scr_InfiniteLight', 'mDir'), color: f('scr_InfiniteLight', 'mColor'), ambient: f('scr_AmbientLight', 'mColor') || [0.5, 0.5, 0.5] },
            obj: f('obj_keyLight', 'mDir') && { key: { dir: f('obj_keyLight', 'mDir'), color: f('obj_keyLight', 'mColor') }, back: { dir: f('obj_backLight', 'mDir') || [0, 0, 1], color: f('obj_backLight', 'mColor') || [0, 0, 0] }, ambient: f('obj_AmbientLight', 'mColor') || [0.5, 0.5, 0.5] },
            fog: fogObj && fp('mRevColor') && { color: fp('mRevColor'), start: fp('mRevStart') || 0, end: fp('mRevEnd') || 100000, name: fogObj.name },
          };
        } catch (e) { console.warn('sdl', e); }
      }
      v.setLighting($('mapLights').checked ? M.lighting : null);
      M.timings.push(['lights', Date.now()]);
      // 6. where the players start (mission settings), as markers; the view begins behind player 1
      M.start = null;
      if (ma) for (const m of ma.arc.members) if (m.type === XFS_MISSION && !M.start) M.start = parseMissionStart(m.data);
      if (M.start) { v.addStartMarkers(M.start); v.toStart(M.start); } else v.home();
      $('mapStart').disabled = !M.start;
      v.setKindVisible('prop', $('mapProps').checked);
      $('mapStats').textContent = `${s.id}${mission ? ' / ' + mission : ''}: peta ${tris.toLocaleString('id-ID')} segitiga, ${props} objek dari ${placed.size} model` +
        (missing ? `, ${missing} penanda tanpa model` : '') + (moving ? `, ${moving} bergerak` : '') + (lodded ? `, ${lodded} ber-LOD` : '') +
        (soldiers || officers ? `, ${soldiers} prajurit, ${officers} perwira` : '') +
        (noModel ? ` (${noModel} tanpa model)` : '') + (capped ? ` (${capped} tidak ditampilkan di HP)` : '') +
        `, ${v.byTexPath.size} tekstur (maks ${maxTex}px), ${((Date.now() - t0) / 1000).toFixed(1)} s`;
      M.stage = { s, mission, arcs };
      M.sum.maps = st.arc.members.filter(x => x.type === TYPES.RMD).map(m => ({ name: m.short, rmd: m.name, arc: st.path }));
      summary();
    } catch (e) { toastErr(e, 'Gagal memuat peta'); } finally { done(); }
  }

  async function showSky(i) {
    const v = M.viewer;
    v.setKindVisible('sky', false);
    for (const s of v.statics) if (s.kind === 'sky') s.mesh.userData.hidden = s.mesh.userData.skyIndex !== +i;
    if (i === '' || i === undefined) return;
    const sk = M.skies[+i];
    if (!sk.loaded) {
      const model = parseRmd(sk.m.data), a = await arcAt(sk.path);
      const texs = new Map();
      for (const nm of new Set(model.materials.flatMap(x => x.layers.map(l => l.tex)))) {
        const full = model.wrapper.texPaths.find(p => short(p) === nm);
        const m = full && a.get(full, TYPES.TEX);
        if (!m) continue;
        const t = parseTex(m.data), L = t.levels[0];
        texs.set(nm, v.texFor(full, { rgba: decodeLevel(m.data, t.fmt, L.w, L.h, L.off), w: L.w, h: L.h }));
      }
      const before = v.statics.length;
      v.addModel(model, texs, null, 'sky', { rmd: sk.m.name, arc: sk.path });
      for (const st of v.statics.slice(before)) st.mesh.userData.skyIndex = +i;
      sk.loaded = true;
    }
    v.cull();
  }

  function pick(x, y) {
    const hit = M.viewer.pickAt(x, y);
    const head = t => `<div class="side-head"><b>${t}</b><button class="iconbtn" type="button" id="mapInfoClose" aria-label="Tutup info"><svg class="i" aria-hidden="true"><use href="#x"/></svg></button></div>`;
    if (!hit) { $('mapInfo').innerHTML = head('Tidak ada permukaan di sini.'); $('mapInfoClose').onclick = summary; return; }
    const u = hit.mesh.userData, info = u.info;
    const texOf = name => { const full = [...M.viewer.byTexPath.keys()].find(k => short(k) === name); return full ? M.viewer.byTexPath.get(full) : null; };
    $('mapInfo').innerHTML = head(esc(short(info.rmd)) + (info.count ? ` <span class="muted">(${info.count} di peta)</span>` : '')) +
      `<span class="xs muted">${esc(info.arc)}${u.material.name !== '-' ? ' · material ' + esc(u.material.name) + ' · ' + esc(u.object.name) : ''}</span>` +
      ((info.detailFor || info.detail) ? `<span class="small">${info.detailFor ? info.detailFor(u.instIndex ? u.instIndex[hit.instance || 0] : hit.instance || 0) : info.detail}</span>` : '') +
      `<span class="xs">di x ${hit.point.x.toFixed(0)}, y ${hit.point.y.toFixed(0)}, z ${hit.point.z.toFixed(0)}</span>` +
      (u.layers.length ? '<b class="small">Tekstur</b><div class="map-tex">' + u.layers.map(L => `<button type="button" class="btn quiet sm" data-tex="${esc(L.tex)}" data-arc="${esc(M.texArc && M.texArc.get(L.tex) || info.arc)}" title="Edit ${esc(L.tex)} di Semua Tekstur"><canvas width="28" height="28" aria-hidden="true"></canvas>Edit ${esc(L.tex)}</button>`).join('') + '</div>' : '') +
      ((info.actions || []).length ? '<div class="row">' + info.actions.map((a, k) => `<button type="button" class="btn primary sm" data-act="${k}">${esc(a.label)}</button>`).join('') + '</div>' : '');
    $('mapInfo').querySelectorAll('[data-tex]').forEach(b => {
      b.onclick = () => S.allTex.focus(b.dataset.tex, b.dataset.arc);
      const t = texOf(b.dataset.tex), c = b.querySelector('canvas');
      if (t && t.image && t.image.data) {
        const im = t.image, tmp = document.createElement('canvas');
        tmp.width = im.width; tmp.height = im.height;
        tmp.getContext('2d').putImageData(new ImageData(new Uint8ClampedArray(im.data.buffer.slice(im.data.byteOffset, im.data.byteOffset + im.data.length)), im.width, im.height), 0, 0);
        c.getContext('2d').drawImage(tmp, 0, 0, 28, 28);
      }
    });
    $('mapInfo').querySelectorAll('[data-act]').forEach(b => { b.onclick = () => info.actions[+b.dataset.act].run(); });
    $('mapInfoClose').onclick = summary;
  }

  /** what the loaded stage holds, when nothing is picked: legend, models, props, soldiers, officers, textures */
  function summary() {
    const v = M.viewer, S2 = M.sum, st = M.stage;
    if (!v || !S2 || !st) { $('mapInfo').innerHTML = ''; return; }
    const li = (label, k, extra = '') => `<li><button type="button" class="linkrow" data-focus="${k}">${label}</button>${extra}</li>`;
    const tex = [...v.byTexPath.keys()];
    $('mapInfo').innerHTML = `<details class="map-sum" ${matchMedia('(max-width: 820px)').matches ? '' : 'open'}>
      <summary><b>${esc(st.s.id)}${st.mission ? ' / ' + esc(st.mission) : ''}</b> <span class="xs muted">ringkasan peta</span></summary>
      <div class="stack">
        <div class="legend xs"><span><i class="cone red"></i>Start pemain 1</span><span><i class="cone blue"></i>Start pemain 2</span><span><i class="dot gold"></i>Perwira</span></div>
        <p class="xs muted">Klik sebuah nama untuk terbang ke sana, atau klik langsung di peta.</p>
        <details><summary class="small"><b>Model peta</b> <span class="muted">${S2.maps.length}</span></summary><ul class="sum-list">${S2.maps.map(m => `<li class="xs mono">${esc(m.name)}</li>`).join('')}</ul></details>
        <details ${S2.props.length < 40 ? 'open' : ''}><summary class="small"><b>Objek</b> <span class="muted">${S2.props.length} model, ${S2.props.reduce((n, p) => n + p.count, 0)} buah</span></summary>
          <ul class="sum-list">${S2.props.map((p, k) => li(`${esc(p.name)} <span class="muted">×${p.count}${p.moving ? ' · bergerak' : ''}${p.lod ? ' · LOD' : ''}</span>`, 'p' + k)).join('')}</ul></details>
        ${S2.soldiers.length ? `<details open><summary class="small"><b>Prajurit</b> <span class="muted">${S2.soldiers.reduce((n, p) => n + p.count, 0)}</span></summary>
          <ul class="sum-list">${S2.soldiers.map((p, k) => li(`${esc(p.name)} <span class="muted">mEmId ${p.emId} ×${p.count}</span>`, 's' + k, ` <button type="button" class="linkish xs" data-open="s${k}">buka</button>`)).join('')}</ul></details>` : ''}
        ${S2.officers ? `<details open><summary class="small"><b>Perwira</b> <span class="muted">${S2.officers.count}</span></summary>
          <ul class="sum-list">${S2.officers.mats.map((m, k) => li(`Perwira ${k + 1}`, 'o' + k)).join('')}${S2.officers.models.map((m, k) => `<li class="xs">model di ARC: <button type="button" class="linkish" data-open="m${k}">${esc(m.name)}</button></li>`).join('')}</ul></details>` : ''}
        <details><summary class="small"><b>Tekstur</b> <span class="muted">${tex.length}</span></summary>
          <div class="map-tex">${tex.slice(0, 300).map(t => `<button type="button" class="chip" data-tex="${esc(short(t))}" data-arc="${esc(M.texArc && M.texArc.get(short(t)) || '')}">${esc(short(t))}</button>`).join('')}</div></details>
      </div></details>`;
    const at = m => new THREE.Vector3().setFromMatrixPosition(m);
    $('mapInfo').querySelectorAll('[data-focus]').forEach(b => {
      b.onclick = () => {
        const k = b.dataset.focus, n = +k.slice(1);
        const m = k[0] === 'p' ? S2.props[n].mats[0] : k[0] === 's' ? S2.soldiers[n].mats[0] : S2.officers.mats[n];
        v.lookAt(at(m), k[0] === 'p' ? 2400 : 900);
      };
    });
    $('mapInfo').querySelectorAll('[data-open]').forEach(b => {
      b.onclick = () => {
        const k = b.dataset.open, n = +k.slice(1);
        const x = k[0] === 's' ? S2.soldiers[n] : { rmd: S2.officers.models[n].rmd, arc: S2.officers.arc };
        if (openInChars) openInChars(x.arc, x.rmd);
      };
    });
    $('mapInfo').querySelectorAll('[data-tex]').forEach(b => { b.onclick = () => S.allTex.focus(b.dataset.tex, b.dataset.arc || undefined); });
  }

  /** an edited texture shows on the map at once (keyed by its ARC path) */
  S.addTextureListener((member, rgba, w, h) => {
    if (!M.viewer) return;
    const old = M.viewer.byTexPath.get(member);
    if (!old) return;
    let img = rgba, cw = w, ch = h;
    const max = TOUCH ? 256 : 512;
    while (Math.max(cw, ch) > max) {
      const nw = cw >> 1, nh = ch >> 1, o2 = new Uint8Array(nw * nh * 4);
      for (let y = 0; y < nh; y++) for (let x = 0; x < nw; x++) for (let k = 0; k < 4; k++) o2[(y * nw + x) * 4 + k] = img[(2 * y * cw + 2 * x) * 4 + k];
      img = o2; cw = nw; ch = nh;
    }
    if (old.image.width === cw && old.image.height === ch) { old.image.data = img; old.needsUpdate = true; }
  });

  registerView('map', {
    enter: async () => { await open(); M.viewer.setActive(true); },
    leave: () => { if (M.viewer) M.viewer.setActive(false); },
  });
  $('mapBack').onclick = close;
  $('mapStage').onchange = stageChanged;
  $('mapLoad').onclick = load;
  $('mapSky').onchange = () => showSky($('mapSky').value);
  $('mapProps').onchange = () => M.viewer && M.viewer.setKindVisible('prop', $('mapProps').checked);
  $('mapWire').onchange = () => M.viewer && M.viewer.setWire($('mapWire').checked);
  $('mapLights').onchange = () => M.viewer && M.viewer.setLighting($('mapLights').checked ? M.lighting : null);
  $('mapSoldiers').onchange = () => M.viewer && M.viewer.setKindVisible('soldier', $('mapSoldiers').checked);
  $('mapDist').oninput = () => { if (M.viewer) { M.viewer.drawDist = +$('mapDist').value; M.viewer.cull(); } };
  $('mapSpeed').oninput = () => { if (M.viewer) M.viewer.speed = +$('mapSpeed').value; };
  $('mapHome').onclick = () => M.viewer && M.viewer.home();
  $('mapStart').onclick = () => M.viewer && M.start && M.viewer.toStart(M.start);
  /** after undo / redo: the map's textures from the changed ARCs are read again */
  async function refresh(paths) {
    const v = M.viewer;
    if (!v || !M.texArc) return;
    for (const [full, tx] of v.byTexPath) {
      const arcPath = M.texArc.get(short(full));
      if (!arcPath || !paths.has(arcPath)) continue;
      const a = await arcAt(arcPath), m = a && a.get(full, TYPES.TEX);
      if (!m) continue;
      const t = parseTex(m.data), cap = TOUCH ? 256 : 512;
      let L = t.levels[0];
      for (const lv of t.levels) if (Math.max(L.w, L.h) > cap && lv.size) L = lv;
      const p = [8, 9, 10].includes(t.fmt) ? a.get(full, TYPES.PLT) : null;
      let pal = null, palFmt = 0;
      if (p) { const pl = parsePlt(p.data); pal = pl.entries; palFmt = pl.fmt; }
      const rgba = decodeLevel(m.data, t.fmt, L.w, L.h, L.off, pal, palFmt);
      if (tx.image.width === L.w && tx.image.height === L.h) { tx.image.data = rgba; tx.needsUpdate = true; }
    }
  }
  return { open, close, load, refresh, state: M };
}
