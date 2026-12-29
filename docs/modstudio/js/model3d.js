// The "Model 3D" panel of the Karakter view: export the open model as .glb (for Blender), hide / remove / replace its
// parts, and import a .glb as a new accessory (rigid on a joint, with a move / rotate / scale gizmo, or skinned by the
// file's joint names) or as the new mesh of a part. Every change is one undo step and goes into the mod like the
// texture edits (mdl0doc.js reads and writes the model, mdl0build.js edits it, gltf.js reads / writes glTF).
import * as THREE from 'three';
import { TransformControls } from '../vendor/three-0.170.0/TransformControls.js';
import { Arc, TYPES } from './arc.js';
import { parseRmd } from './rmd.js';
import { texRGBA } from './tex.js';
import { readModel, writeModel } from './mdl0doc.js';
import { readDraws, writeDraws, hideObject, removeObject, objIndex, matIndex } from './mdl0build.js';
import { mergeImport, encodeTexture, applyImport, wholeBody } from './m3dmesh.js';
import { exportGlb, readGlb, gltfPrimitives, gltfImage, gltfUnit } from './gltf.js';
import { fileToRgba } from './paint.js';
import { initTools } from './m3dtools.js';
import { heavyFrom } from './m3dlight.js';
import { esc, icon } from './shell.js';
import { cloneArc } from './history.js';
import { follow } from './skillmodels.js';

const $ = id => document.getElementById(id);
const short = n => n.split('\\').pop();
const LIMIT_VERTS = 65535;

export function initModel3D(ctx) {
  const { S, busy, busyText, getArc, record, renderEdits, markEdited, openModel, toast, toastErr, download, afterEditToast } = ctx;
  const M = { imp: null, preview: null, gizmo: null, helper: null, base: null };
  const tools = initTools(ctx);

  // ---------------------------------------------------------------------------------------------- model opened
  function modelOpened() {
    clearPreview();
    const v = S.view;
    if (!v) return;
    renderParts(); renderBudget(); fillSelects();
    if (M.imp) { analyse(); buildPreview(); }
    tools.modelOpened();
  }
  /** a model of the mod that the studio and the mod library call heavy: said here, with the way out */
  async function renderHeavy(size) {
    const v = S.view, box = $('m3dHeavy');
    box.hidden = true;
    const orig = size ? (await tools.original()).size : 0;
    if (S.view !== v || !orig || size < heavyFrom(orig)) return;
    box.hidden = false;
    box.innerHTML = `${icon('triangle-alert')}<span class="grow"><b>Model berat:</b> ${(size / orig).toFixed(1).replace('.', ',')} kali ukuran aslinya. Di HP dengan RAM kecil bisa lambat.</span><button class="btn quiet sm" type="button">Ringankan</button>`;
    box.querySelector('button').onclick = () => tools.openTool('light');
  }

  function renderBudget(extra = null) {
    const v = S.view, box = $('m3dBudget');
    if (!v) { box.innerHTML = ''; return; }
    const m = v.model;
    let tris = 0, verts = 0;
    for (const o of m.objects) { tris += o.tris; verts += o.geometry.pos.length / 3; }
    const arc = S.edits.get(v.path), cur = arc ? arc.get(v.rmd, TYPES.RMD) : null;
    const size = cur ? cur.size : null;
    renderHeavy(size).catch(e => console.warn(e));
    const add = extra ? ` <span class="m3d-plus">+${extra.tris} segitiga</span>` : '';
    const meter = (label, val, max, unit, warnAt) => {
      const pct = Math.min(100, Math.round(val / max * 100));
      return `<div class="m3d-meter${val > warnAt ? ' warn' : ''}"><span>${label}</span><b>${val.toLocaleString('id-ID')}${unit}</b><i style="--p:${pct}%"></i></div>`;
    };
    box.innerHTML = meter('Segitiga', tris + (extra ? extra.tris : 0), 20000, '', 14000) + add +
      meter('Titik (unik)', verts + (extra ? extra.verts : 0), 30000, '', 22000) +
      `<div class="m3d-meter"><span>Matriks per batch</span><b>≤ 10</b><i style="--p:100%"></i></div>` +
      (size !== null ? meter('Ukuran model (KB)', Math.round(size / 1024), 1024, ' KB', 700) : `<div class="m3d-meter"><span>Ukuran model</span><b>asli</b></div>`);
  }

  // ---------------------------------------------------------------------------------------------- export .glb
  $('m3dExport').onclick = async () => {
    const v = S.view;
    if (!v) { toast('Buka modelnya dulu.'); return; }
    const done = busy('Menyiapkan .glb…');
    try {
      const tex = new Map();
      for (const r of v.refs) {
        if (!r.path) continue;
        const a = await getArc(r.path), t = a.get(r.full, TYPES.TEX); if (!t) continue;
        const p = a.get(r.full, TYPES.PLT), img = texRGBA(t.data, p && p.data, 0);
        tex.set(r.name, { rgba: img.rgba, w: img.w, h: img.h });
      }
      const glb = exportGlb(v.model, { name: short(v.rmd), textures: tex });
      download(glb, short(v.rmd) + '.glb', 'model/gltf-binary');
      toast(`${short(v.rmd)}.glb diunduh (${(glb.length / 1048576).toFixed(1)} MB). Buka di Blender: File › Import › glTF 2.0.`);
    } catch (e) { toastErr(e, 'Ekspor .glb gagal'); } finally { done(); }
  };

  // ---------------------------------------------------------------------------------------------- parts
  function renderParts() {
    const v = S.view, box = $('m3dParts');
    box.innerHTML = '';
    const draws = v.model.draws, matName = i => (v.model.materials.find(m => m.index === i) || {}).name || '?';
    for (const o of v.model.objects) {
      const ds = draws.filter(d => d.obj === o.index), hidden = !ds.length;
      const row = document.createElement('div');
      row.className = 'm3d-part' + (hidden ? ' off' : '');
      row.innerHTML = `<span class="grow"><b>${esc(o.name)}</b><br><span class="xs muted">${o.tris.toLocaleString('id-ID')} segitiga · ${esc(ds.map(d => matName(d.mat)).join(', ') || 'disembunyikan')}</span></span>` +
        `<button class="iconbtn" type="button" data-act="vis" aria-label="${hidden ? 'Tampilkan' : 'Sembunyikan'} ${esc(o.name)}" title="${hidden ? 'Tampilkan lagi' : 'Sembunyikan (geometri tetap ada)'}">${icon(hidden ? 'eye' : 'eye')}</button>` +
        `<button class="iconbtn" type="button" data-act="rep" aria-label="Ganti ${esc(o.name)} dengan .glb" title="Ganti dengan mesh dari .glb">${icon('upload')}</button>` +
        `<button class="iconbtn" type="button" data-act="del" aria-label="Hapus ${esc(o.name)}" title="Hapus dari model">${icon('trash-2')}</button>`;
      row.querySelector('[data-act=vis]').onclick = () => (hidden ? showPart(o) : editModel(`Sembunyikan ${o.name}`, `${o.name} disembunyikan`, doc => hideObject(doc, docObject(doc, o.name))));
      row.querySelector('[data-act=del]').onclick = () => { if (confirm(`Hapus ${o.name} dari model? (Bisa diurungkan.)`)) editModel(`Hapus ${o.name}`, `${o.name} dihapus`, doc => removeObject(doc, docObject(doc, o.name))); };
      row.querySelector('[data-act=rep]').onclick = () => { $('m3dMode').value = 'replace'; fillSelects(); $('m3dReplaceObj').value = o.name; modeChanged(); M.part = true; $('m3dFile').click(); };
      box.appendChild(row);
    }
  }
  const docObject = (doc, name) => { const k = doc.objects.findIndex(o => o.name === name); if (k < 0) throw new Error('bagian tidak ditemukan: ' + name); return k; };
  /** a hidden part gets the draw entries it has in the game's original model back */
  async function showPart(o) {
    const v = S.view, orig = parseRmd(Arc.parse(await S.game.read(v.path)).get(v.rmd, TYPES.RMD).data);
    const oo = orig.objects.find(x => x.name === o.name);
    const od = oo ? orig.draws.filter(d => d.obj === oo.index) : [];
    if (!od.length) { toast('Bagian ini tidak ada di model asli: tidak ada yang bisa ditampilkan.'); return; }
    await editModel(`Tampilkan ${o.name}`, `${o.name} ditampilkan lagi`, doc => {
      const draws = readDraws(doc), k = docObject(doc, o.name);
      for (const d of od) {
        const mname = orig.materials.find(m => m.index === d.mat).name, mi = doc.materials.findIndex(m => m.name === mname);
        if (mi < 0) throw new Error('material ' + mname + ' tidak ada lagi');
        draws.push({ list: d.xlu ? 'DrawXlu' : 'DrawOpa', mat: matIndex(doc.materials[mi]), obj: objIndex(doc.objects[k]), bone: d.bone, prio: d.prio });
      }
      writeDraws(doc, draws);
    });
  }

  /** run fn(doc, arc) on the open model as one undo step; the RMD (and members fn adds) go into the edited ARC */
  async function editModel(label, note, fn) {
    const v = S.view, done = busy('Mengubah model…');
    let report = null;
    try {
      await record(label, async () => {
        let arc = S.edits.get(v.path);
        if (!arc) { arc = Arc.parse(await S.game.read(v.path)); S.edits.set(v.path, arc); }
        const m = arc.get(v.rmd, TYPES.RMD), doc = readModel(m.data), was = cloneArc(arc);
        report = await fn(doc, arc);
        m.setData(writeModel(doc));
        const n = S.notes.get(v.path) || new Map();
        n.set(v.rmd + ':' + TYPES.RMD, (n.get(v.rmd + ':' + TYPES.RMD) ? n.get(v.rmd + ':' + TYPES.RMD) + '; ' : '') + note);
        S.notes.set(v.path, n);
        follow(S, v.path, was, note);
      });
      renderEdits(); markEdited();
      await openModel(v.path, v.rmd, { keepTab: true });
      afterEditToast(note);
    } catch (e) { toastErr(e, 'Model tidak bisa diubah'); } finally { done(); }
    return report;
  }

  // ---------------------------------------------------------------------------------------------- import
  $('m3dFile').addEventListener('cancel', () => { M.part = false; });
  $('m3dFile').onchange = async e => {
    const f = e.target.files[0], part = M.part;          // part: asked for from the list of parts
    e.target.value = ''; M.part = false;
    if (!f) return;
    if (!S.view) { toast('Buka model tujuannya dulu (karakter atau senjata), lalu impor .glb.'); return; }
    const done = busy('Membaca ' + f.name + '…');
    try {
      const g = readGlb(new Uint8Array(await f.arrayBuffer()));
      const prims = gltfPrimitives(g);
      if (!prims.length) throw new Error('Tidak ada mesh segitiga di file ini.');
      const images = new Map();
      for (const p of prims) if (p.material && p.material.texture >= 0 && !images.has(p.material.texture)) {
        const im = gltfImage(g, p.material.texture);
        try { images.set(p.material.texture, { ...(await fileToRgba(new Blob([im.bytes], { type: im.mime }))), name: im.name }); } catch { /* unreadable image: no texture */ }
      }
      M.imp = { file: f.name, g, prims, unit: gltfUnit(g), images, part, T: new THREE.Matrix4() };
      $('m3dUnit').value = String(M.imp.unit);
      $('m3dImport').hidden = false;
      fillSelects(true);
      analyse(); buildPreview();
      $('m3dImport').scrollIntoView({ block: 'nearest', behavior: 'smooth' });
    } catch (err) { toastErr(err, 'File .glb tidak bisa dibaca'); } finally { done(); }
  };

  function fillSelects(fresh = false) {
    const v = S.view;
    if (!v) return;
    const m = v.model, imp = M.imp;
    // joints: the model's bones (weapons: their own)
    const js = $('m3dJoint'), keep = js.value;
    js.innerHTML = m.bones.map((b, i) => `<option value="${i}">${esc(b.name)}</option>`).join('');
    if (fresh && imp) js.value = String(guessJoint());
    else if ([...js.options].some(o => o.value === keep)) js.value = keep;
    const mats = $('m3dMat'), mk = mats.value;
    const drawn = new Set(m.draws.map(d => d.mat));
    mats.innerHTML = m.materials.filter(x => drawn.has(x.index)).map(x => `<option value="${esc(x.name)}">${esc(x.name)}</option>`).join('');
    if ([...mats.options].some(o => o.value === mk)) mats.value = mk;
    const ro = $('m3dReplaceObj'), rk = ro.value;
    ro.innerHTML = m.objects.map(o => `<option value="${esc(o.name)}">${esc(o.name)} (${o.tris} segitiga)</option>`).join('') + (m.objects.length > 1 ? '<option value="*">Semua bagian</option>' : '');
    if ([...ro.options].some(o => o.value === rk)) ro.value = rk;
    const skinned = imp && imp.prims.some(p => p.joints);
    $('m3dAttach').querySelector('[value=skin]').disabled = !skinned;
    if (fresh) $('m3dAttach').value = skinned && m.wrapper.joints > 1 && !isSingleModel() ? 'skin' : 'rigid';
    // a whole body laid over the character's own looks broken: it takes the place of every part
    if (imp) { const is = least => skinned && !isSingleModel() && wholeBody(m, imp.prims, imp.unit, least); imp.body = is(); imp.tall = imp.body || is(0.7); }
    if (fresh && imp.body && !imp.part) { $('m3dMode').value = 'replace'; ro.value = '*'; }
    else if (fresh && !imp.part && ro.value === '*') $('m3dMode').value = 'add';
    modeChanged();
  }
  const isSingleModel = () => S.view && !S.view.model.objects.some(o => o.single < 0);
  /** the joint for a rigid import: the bone it was parented to in Blender, else the bone nearest its centre */
  function guessJoint() {
    const m = S.view.model, imp = M.imp;
    for (const p of imp.prims) for (const a of [p.parentJoint, ...(p.ancestors || [])]) { const k = a ? m.bones.findIndex(b => b.name === a) : -1; if (k >= 0) return k; }
    const c = centre(imp);
    let best = 0, bd = 1e18;
    m.bones.forEach((b, i) => { const d = (b.bind[3] - c[0]) ** 2 + (b.bind[7] - c[1]) ** 2 + (b.bind[11] - c[2]) ** 2; if (d < bd) { bd = d; best = i; } });
    return best;
  }
  function centre(imp) {
    const lo = [1e9, 1e9, 1e9], hi = [-1e9, -1e9, -1e9], u = +$('m3dUnit').value || imp.unit;
    for (const p of imp.prims) for (let i = 0; i < p.pos.length; i++) { const v = p.pos[i] * u; lo[i % 3] = Math.min(lo[i % 3], v); hi[i % 3] = Math.max(hi[i % 3], v); }
    return [0, 1, 2].map(k => (lo[k] + hi[k]) / 2).concat([Math.max(...[0, 1, 2].map(k => hi[k] - lo[k]))]);
  }

  function modeChanged() {
    const rep = $('m3dMode').value === 'replace';
    $('m3dReplaceRow').hidden = !rep;
    const skin = $('m3dAttach').value === 'skin';
    $('m3dJointRow').hidden = skin;
    $('m3dInfRow').hidden = !skin;
    if (rep && S.view) {
      // replacing: the part's own material by default
      const name = $('m3dReplaceObj').value, m = S.view.model, o = m.objects.find(x => x.name === (name === '*' ? m.objects[0].name : name));
      const d = o && m.draws.find(x => x.obj === o.index), mt = d && m.materials.find(x => x.index === d.mat);
      if (mt && [...$('m3dMat').options].some(x => x.value === mt.name)) $('m3dMat').value = mt.name;
      // and the bone it is drawn with (weapons: the bone the blade sits on)
      if (o) { const g = o.geometry; const b = g.skinI.length ? g.skinI[0] : 0; if (g.skinW[0] === 1) $('m3dJoint').value = String(b); }
    }
  }
  for (const id of ['m3dMode', 'm3dReplaceObj', 'm3dAttach']) $(id).addEventListener('change', () => { modeChanged(); analyse(); buildPreview(); });
  for (const id of ['m3dJoint', 'm3dInf', 'm3dUnit']) $(id).addEventListener('change', () => { analyse(); buildPreview(); });

  /** warnings in Indonesian: scale, influences, unknown joints, UVs, size */
  function analyse() {
    const imp = M.imp, v = S.view, out = [];
    if (!imp || !v) return;
    const u = +$('m3dUnit').value || imp.unit, [, , , size] = centre(imp);
    let verts = 0, tris = 0, noUV = 0, noN = 0, over = 0;
    const unknown = new Set(), names = new Set(v.model.bones.map(b => b.name)), maxInf = +$('m3dInf').value;
    for (const p of imp.prims) {
      verts += p.pos.length / 3; tris += p.index.length / 3;
      if (!p.uv) noUV++; if (!p.nrm) noN++;
      if (p.joints && $('m3dAttach').value === 'skin') {
        for (const j of p.joints) if (!names.has(j)) unknown.add(j);
        for (let i = 0; i < p.weights.length; i += 4) { let k = 0; for (let q = 0; q < 4; q++) if (p.weights[i + q] > 0.001) k++; if (k > maxInf) over++; }
      }
    }
    if (size > 400) out.push(['e', `Ukurannya ${Math.round(size)} cm: terlalu besar untuk aksesori. Di Blender 1 unit = 1 meter = 100 cm game; mungkin skalanya salah (coba ubah "Satuan file").`]);
    else if (size < 1) out.push(['e', `Ukurannya hanya ${size.toFixed(2)} cm: terlalu kecil. Mungkin file memakai satuan cm: pilih "Satuan file" = 1.`]);
    if (unknown.size) out.push(['w', `Tulang tidak dikenal model ini: ${[...unknown].slice(0, 6).join(', ')}${unknown.size > 6 ? '…' : ''}. Titiknya dipasang ke tulang terdekat yang dikenal. Pakai nama tulang dari .glb hasil ekspor studio.`]);
    if (imp.tall && $('m3dMode').value !== 'replace') out.push(['w', 'File ini berisi badan utuh. Sebagai aksesori, badan itu menumpuk di atas karakter aslinya. Pilih "Ganti bagian…", lalu "Semua bagian".']);
    else if (imp.body && $('m3dReplaceObj').value === '*') out.push(['i', 'File ini berisi badan utuh, jadi semua bagian karakter diganti dengannya. Mau menumpuknya sebagai aksesori? Pilih "Aksesori baru".']);
    if (over) out.push(['w', `${over.toLocaleString('id-ID')} titik punya lebih dari ${maxInf} pengaruh tulang: yang terkecil dibuang, sisanya dinormalkan.`]);
    if (noUV) out.push(['w', `${noUV} mesh tanpa UV: teksturnya akan tampil satu warna. Buat UV di Blender (U › Smart UV Project).`]);
    if (noN) out.push(['i', 'Normal tidak ada: dihitung otomatis.']);
    if (verts > LIMIT_VERTS) out.push(['e', `${verts.toLocaleString('id-ID')} titik: lebih dari ${LIMIT_VERTS.toLocaleString('id-ID')} per objek tidak bisa. Kurangi (Decimate di Blender).`]);
    else if (tris > 6000) out.push(['w', `${tris.toLocaleString('id-ID')} segitiga: berat untuk Wii (seluruh karakter ±6.000–10.000). Setelah masuk, kurangi dengan Ringankan.`]);
    if ($('m3dAttach').value === 'skin' && isSingleModel()) out.push(['w', 'Model ini (senjata) hanya punya satu matriks: semua titik ikut satu tulang.']);
    $('m3dFileInfo').innerHTML = `<b>${esc(imp.file)}</b> · ${imp.prims.length} mesh · ${verts.toLocaleString('id-ID')} titik · ${tris.toLocaleString('id-ID')} segitiga · ±${Math.round(size)} cm` +
      (imp.prims.some(p => p.joints) ? ' · punya skin' : '') + (imp.prims.some(p => p.parentJoint || (p.ancestors || []).length) ? ` · anak dari ${esc(imp.prims.map(p => p.parentJoint || (p.ancestors || [])[0]).find(Boolean))}` : '');
    $('m3dWarn').innerHTML = out.map(([k, t]) => `<li class="${k}">${esc(t)}</li>`).join('');
    $('m3dApply').disabled = out.some(([k]) => k === 'e');
    renderBudget({ tris, verts });
  }

  // ---------------------------------------------------------------------------------------------- preview + gizmo
  function clearPreview() {
    const V = S.viewer;
    if (M.gizmo) { M.gizmo.detach(); V.scene.remove(M.gizmo.getHelper()); M.gizmo.dispose(); M.gizmo = null; }
    if (M.helper) { V.scene.remove(M.helper); M.helper = null; }
    if (V) for (const m of V.meshes || []) m.visible = true;
    if (M.preview) { for (const m of M.preview) { V.group.remove(m); m.geometry.dispose(); if (m.material.map) m.material.map.dispose(); m.material.dispose(); } M.preview = null; }
  }
  /** the import as skinned meshes on the viewer's skeleton (rigid: every vertex on the chosen joint), so it follows the motion */
  function buildPreview() {
    const V = S.viewer, imp = M.imp;
    clearPreview();
    if (!imp || !S.view || !V.skeleton) return;
    const u = +$('m3dUnit').value || imp.unit, skin = $('m3dAttach').value === 'skin', joint = +$('m3dJoint').value || 0;
    const names = new Map(S.view.model.bones.map((b, i) => [b.name, i]));
    M.preview = [];
    for (const p of imp.prims) {
      const nv = p.pos.length / 3, geo = new THREE.BufferGeometry();
      const pos = new Float32Array(nv * 3); for (let i = 0; i < pos.length; i++) pos[i] = p.pos[i] * u;
      geo.userData.base = pos;
      geo.setAttribute('position', new THREE.BufferAttribute(pos.slice(), 3));
      if (p.uv) geo.setAttribute('uv', new THREE.BufferAttribute(p.uv, 2));
      geo.setIndex(new THREE.BufferAttribute(p.index, 1));
      const si = new Uint16Array(nv * 4), sw = new Float32Array(nv * 4);
      for (let v = 0; v < nv; v++) {
        if (skin && p.joints) for (let k = 0; k < 4; k++) { const j = names.get(p.joints[p.jointIdx[4 * v + k]]); si[4 * v + k] = j === undefined ? nearestBone(pos, v) : j; sw[4 * v + k] = p.weights[4 * v + k]; }
        else { si[4 * v] = joint; sw[4 * v] = 1; }
      }
      geo.setAttribute('skinIndex', new THREE.Uint16BufferAttribute(si, 4));
      geo.setAttribute('skinWeight', new THREE.BufferAttribute(sw, 4));
      let map = null;
      const img = p.material && imp.images.get(p.material.texture);
      if (img) { map = new THREE.DataTexture(img.rgba, img.w, img.h, THREE.RGBAFormat); map.flipY = false; map.wrapS = map.wrapT = THREE.RepeatWrapping; map.needsUpdate = true; }
      const mat = new THREE.MeshBasicMaterial({ map, color: map ? 0xffffff : 0xb08d57, side: $('m3dDouble').checked ? THREE.DoubleSide : THREE.FrontSide, alphaTest: $('m3dAlpha').checked ? 0.5 : 0 });
      const mesh = new THREE.SkinnedMesh(geo, mat);
      mesh.bind(V.skeleton, new THREE.Matrix4());
      mesh.frustumCulled = false; mesh.renderOrder = 5;
      V.group.add(mesh); M.preview.push(mesh);
    }
    // what it replaces is not in the way
    if ($('m3dMode').value === 'replace') { const t = $('m3dReplaceObj').value; for (const m of V.meshes) m.visible = t !== '*' && m.userData.object.name !== t; }
    // the gizmo moves a helper at the import's centre; its transform is baked into the vertices
    const c = centre(imp);
    M.helper = new THREE.Object3D();
    M.helper.position.set(c[0], c[1], c[2]);
    M.helper.userData.origin = M.helper.position.clone();
    V.scene.add(M.helper);
    applyInputs(false);
    M.gizmo = new TransformControls(V.camera, V.renderer.domElement);
    M.gizmo.setMode(M.gizmoMode || 'translate');
    M.gizmo.setSize(0.8);
    M.gizmo.attach(M.helper);
    M.gizmo.addEventListener('dragging-changed', e => { V.controls.enabled = !e.value; });
    M.gizmo.addEventListener('objectChange', () => { bake(); syncInputs(); });
    V.scene.add(M.gizmo.getHelper());
    bake();
  }
  function nearestBone(pos, v) {
    const m = S.view.model;
    let best = 0, bd = 1e18;
    m.bones.forEach((b, i) => { const d = (b.bind[3] - pos[3 * v]) ** 2 + (b.bind[7] - pos[3 * v + 1]) ** 2 + (b.bind[11] - pos[3 * v + 2]) ** 2; if (d < bd) { bd = d; best = i; } });
    return best;
  }
  /** T (model space): about the import's original centre, then moved */
  function currentT() {
    const h = M.helper, o = h.userData.origin;
    return new THREE.Matrix4().makeTranslation(h.position.x, h.position.y, h.position.z)
      .multiply(new THREE.Matrix4().makeRotationFromEuler(h.rotation))
      .multiply(new THREE.Matrix4().makeScale(h.scale.x, h.scale.y, h.scale.z))
      .multiply(new THREE.Matrix4().makeTranslation(-o.x, -o.y, -o.z));
  }
  function bake() {
    if (!M.preview) return;
    const T = currentT(), e = T.elements;
    for (const m of M.preview) {
      const base = m.geometry.userData.base, a = m.geometry.attributes.position;
      for (let i = 0; i < base.length; i += 3) {
        const x = base[i], y = base[i + 1], z = base[i + 2];
        a.array[i] = e[0] * x + e[4] * y + e[8] * z + e[12]; a.array[i + 1] = e[1] * x + e[5] * y + e[9] * z + e[13]; a.array[i + 2] = e[2] * x + e[6] * y + e[10] * z + e[14];
      }
      a.needsUpdate = true;
    }
  }
  const IN = ['m3dPx', 'm3dPy', 'm3dPz', 'm3dRx', 'm3dRy', 'm3dRz', 'm3dS'];
  function syncInputs() {
    const h = M.helper, o = h.userData.origin, d = THREE.MathUtils.radToDeg;
    $('m3dPx').value = (h.position.x - o.x).toFixed(1); $('m3dPy').value = (h.position.y - o.y).toFixed(1); $('m3dPz').value = (h.position.z - o.z).toFixed(1);
    $('m3dRx').value = d(h.rotation.x).toFixed(0); $('m3dRy').value = d(h.rotation.y).toFixed(0); $('m3dRz').value = d(h.rotation.z).toFixed(0);
    $('m3dS').value = Math.round(h.scale.x * 100);
  }
  function applyInputs(doBake = true) {
    const h = M.helper;
    if (!h) return;
    const o = h.userData.origin, r = THREE.MathUtils.degToRad, n = id => +$(id).value || 0;
    h.position.set(o.x + n('m3dPx'), o.y + n('m3dPy'), o.z + n('m3dPz'));
    h.rotation.set(r(n('m3dRx')), r(n('m3dRy')), r(n('m3dRz')));
    const s = Math.max(1, +$('m3dS').value || 100) / 100; h.scale.set(s, s, s);
    if (doBake) bake();
  }
  for (const id of IN) $(id).addEventListener('input', () => applyInputs());
  document.querySelectorAll('[data-gizmo]').forEach(b => {
    b.onclick = () => {
      M.gizmoMode = b.dataset.gizmo;
      document.querySelectorAll('[data-gizmo]').forEach(x => x.setAttribute('aria-pressed', String(x === b)));
      if (M.gizmo) M.gizmo.setMode(M.gizmoMode);
    };
  });
  $('m3dReset').onclick = () => { for (const id of IN) $(id).value = id === 'm3dS' ? 100 : 0; applyInputs(); };
  for (const id of ['m3dDouble', 'm3dAlpha']) $(id).addEventListener('change', () => { if (M.preview) for (const m of M.preview) { m.material.side = $('m3dDouble').checked ? THREE.DoubleSide : THREE.FrontSide; m.material.alphaTest = $('m3dAlpha').checked ? 0.5 : 0; m.material.needsUpdate = true; } });
  $('m3dCancel').onclick = () => { clearPreview(); M.imp = null; $('m3dImport').hidden = true; renderBudget(); };

  // ---------------------------------------------------------------------------------------------- apply
  $('m3dApply').onclick = async () => {
    const v = S.view, imp = M.imp;
    if (!v || !imp) return;
    const u = +$('m3dUnit').value || imp.unit, T = currentT().elements;
    const rep = $('m3dMode').value === 'replace', target = $('m3dReplaceObj').value, skin = $('m3dAttach').value === 'skin';
    const baseName = $('m3dMat').value, texChoice = $('m3dTex').value, size = +$('m3dTexSize').value;
    const opts = { noEnv: $('m3dNoEnv').checked, alphaTest: $('m3dAlpha').checked, doubleSided: $('m3dDouble').checked, maxInf: +$('m3dInf').value };
    // the mesh in model space (the gizmo baked in), joints by name
    const mesh = mergeImport(imp, u, T, skin);
    const label = rep ? `Ganti ${target === '*' ? 'semua bagian' : target} dengan ${imp.file}` : `Aksesori ${imp.file}`;
    const done = busy('Menambahkan mesh…');
    try {
      // a new texture from the file's image (or a PNG), encoded like the other studio textures
      let texRgba = null;
      if (texChoice === 'glb') { const im = imp.prims.map(p => p.material && imp.images.get(p.material.texture)).find(Boolean); if (im) texRgba = im; }
      else if (texChoice === 'png' && M.png) texRgba = M.png;
      let texBlock = null;
      if (texRgba) { busyText('Menyandikan tekstur (CMPR + mip)…'); texBlock = await encodeTexture(texRgba, size, opts.alphaTest); }
      const report = await editModel(label, rep ? `${target === '*' ? 'semua bagian' : target} diganti mesh ${imp.file}` : `aksesori ${imp.file}`, async (doc, arc) => {
        const name = (rep && target !== '*' ? target + '_m3d' : 'm3d_' + imp.file.replace(/\.(glb|gltf)$/i, '')).replace(/[^\w-]/g, '_').slice(0, 40);
        const r = applyImport(doc, arc, v.rmd, { mesh, skin, joint: v.model.bones[+$('m3dJoint').value].name, baseMat: baseName, tex: texBlock,
          noEnv: opts.noEnv, alphaTest: opts.alphaTest, doubleSided: opts.doubleSided, maxInf: opts.maxInf, replace: rep ? target : null, name });
        if (r.texName) {
          const n = S.notes.get(v.path) || new Map(); n.set(r.texPath + ':' + TYPES.TEX, `tekstur baru ${r.texName} ${texBlock.w}×${texBlock.h}`); S.notes.set(v.path, n);
          S.hd.set(v.path + '|' + r.texPath, { path: v.path, member: r.texPath, rgba: texBlock.rgba, w: texBlock.w, h: texBlock.h, origW: texBlock.w, origH: texBlock.h, note: 'tekstur baru (3D)', added: true });
        }
        return r.report;
      });
      if (report) {
        $('m3dResult').textContent = `${report.name}: ${report.tris} segitiga, ${report.batches} batch (maks ${report.slotsMax} matriks), ${report.envelopesNew} envelope baru` + (report.warnings.length ? ' · ' + report.warnings.join(' ') : '');
        clearPreview(); M.imp = null; $('m3dImport').hidden = true; renderBudget();
      }
    } catch (e) { toastErr(e, 'Mesh tidak bisa ditambahkan'); } finally { done(); }
  };
  $('m3dPng').onchange = async e => {
    const f = e.target.files[0]; e.target.value = '';
    if (!f) return;
    try { M.png = await fileToRgba(f); $('m3dTex').value = 'png'; toast(`Tekstur ${f.name} (${M.png.w}×${M.png.h}) dipakai untuk mesh ini.`); } catch (err) { toastErr(err, 'Gambar tidak bisa dibaca'); }
  };

  return { modelOpened, openTool: tools.openTool, leave: tools.leave, pick: tools.pick, tools: tools.state, state: M };
}

