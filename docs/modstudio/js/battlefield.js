// The battlefield's people: where a mission puts its soldiers and officers, and which models they are.
//   mission ARC (rom/stage/stNNN/mNNN.arc): XFS 3cd26cfd enemy groups (mppEmGroupData[]: mEmId, mEmNum, mPos, mAngY
//     (radians), mPosOfs[10] (local offsets, x = sideways), mArmyType, mWeaponType, mCostumeNo, mPosSet) and XFS
//     2be3a5ba battalions (mppBattalionData[]: mPos, mAngY, mDataArray.mpArray[] = the same enemy entries, spawned at
//     the battalion's position).
//   enemy ARC (rom/enemy/mNNN.arc, same NNN): the models: model\game\armyAAA_<name>\emEEVV_AAA (EE = mEmId, VV = look
//     variant, AAA = army; ...Lod1 = far model), weapons we\weEEWW, officers plNNN\plNNN, motions motion\emEE\emEE.
//   mEmId >= 100 are officers (no rule found yet from the id to the plNNN of the ARC: shown as a stand-in).
import * as THREE from 'three';
import { TYPES } from './arc.js';
import { parseXfs, xfsObjects } from './xfs.js';
import { Poser, listMotions, readMotion, mul, invert, from34 } from './lmt.js';
import { weaponPlan } from './weapons.js';

export const XFS_GROUPS = 0x3cd26cfd, XFS_BATTALIONS = 0x2be3a5ba;
const ARMY = ['sekutu', 'sekutu', 'musuh'];

/** -> [{emId, num, pos, angY, ofs, army, weapon, costume, from, obj}] */
export function missionSpawns(missionArc) {
  const out = [];
  const add = (o, pos, angY, from, ring) => {
    if (!o || !('mEmId' in o)) return;
    const ofs = (o.mPosOfs || []).filter(v => Array.isArray(v));
    out.push({ emId: o.mEmId, num: Math.max(1, Math.min(o.mEmNum || 1, 40)), pos, angY, ofs: ofs.some(v => v[0] || v[2]) ? ofs : null,
      army: o.mArmyType, weapon: o.mWeaponType, costume: o.mCostumeNo, from, ring, obj: o });
  };
  for (const m of missionArc.members) {
    if (m.type === XFS_GROUPS) {
      const { root } = parseXfs(m.data);
      for (const g of root.mppEmGroupData || []) if (g && g.mPosSet && (g.mPos[0] || g.mPos[2])) add(g, g.mPos, g.mAngY, 'kelompok', 0);
    } else if (m.type === XFS_BATTALIONS) {
      const { root } = parseXfs(m.data);
      for (const b of root.mppBattalionData || []) {
        if (!b || !b.mPosSet || !(b.mPos[0] || b.mPos[2])) continue;
        let k = 0;
        for (const e of xfsObjects(b.mDataArray)) if ('mEmId' in e) add(e, e.mPosSet && (e.mPos[0] || e.mPos[2]) ? e.mPos : b.mPos, e.mPosSet ? e.mAngY : b.mAngY, `pasukan ${b.mBattalionNo}`, ++k);
      }
    }
  }
  return out;
}

/** the soldier models of an enemy ARC: Map(emId -> [{member, lod}]) and the officers [member] */
export function enemyModels(enemyArc) {
  const byId = new Map(), officers = [], weapons = new Map(), motions = new Map();
  for (const m of enemyArc.members) {
    if (m.type === TYPES.LMT) { const e = /^em(\d\d)$/.exec(m.short); if (e) motions.set(+e[1], m); continue; }
    if (m.type !== TYPES.RMD) continue;
    const s = m.short, e = /^em(\d\d)(\d\d)_(\d{3})(Lod1)?$/i.exec(s);
    if (e) {
      const id = +e[1];
      if (!byId.has(id)) byId.set(id, []);
      const list = byId.get(id), key = e[1] + e[2];
      let v = list.find(x => x.key === key);
      if (!v) { v = { key, member: null, lod: null }; list.push(v); }
      if (e[4]) v.lod = m; else v.member = m;
    } else if (/^pl\d{3}$/.test(s)) officers.push(m);
    else if (/^we\d{4}$/.test(s)) weapons.set(s, m);
  }
  for (const list of byId.values()) list.sort((a, b) => a.key.localeCompare(b.key));
  return { byId, officers, weapons, motions };
}

const Y = new THREE.Vector3(0, 1, 0);
/** world matrices of a spawn's soldiers: the group's own offsets (rotated by its angle), else a small formation */
export function spawnMatrices(sp) {
  const q = new THREE.Quaternion().setFromAxisAngle(Y, sp.angY || 0), out = [];
  const base = new THREE.Vector3(sp.pos[0], sp.pos[1], sp.pos[2]);
  for (let i = 0; i < sp.num; i++) {
    let off;
    if (sp.ofs && sp.ofs[i]) off = new THREE.Vector3(sp.ofs[i][0], sp.ofs[i][1], sp.ofs[i][2]).applyQuaternion(q);
    else if (i === 0 && !sp.ring) off = new THREE.Vector3();
    else { const k = i + (sp.ring || 0) * 3, a = k * 2.39996, r = 140 * Math.sqrt(k); off = new THREE.Vector3(Math.cos(a) * r, 0, Math.sin(a) * r); }
    out.push(new THREE.Matrix4().compose(base.clone().add(off), q, new THREE.Vector3(1, 1, 1)));
  }
  return out;
}

/** the model of a spawn: a look variant picked by the spawn's place in the list (stable), the far model on phones */
export function modelFor(models, sp, i, lowRes) {
  const list = models.byId.get(sp.emId);
  if (!list || !list.length) return null;
  const v = list[i % list.length];
  return (lowRes && v.lod) || v.member || v.lod;
}
export const armyName = t => ARMY[t] || 'pasukan ' + t;

/**
 * The model in a motion's first frame (its idle stance), skinned on the CPU, so that hundreds of soldiers can be drawn
 * as instances of one static mesh instead of standing in their bind (T) pose. Models without a root joint stay as is.
 */
export function posedModel(model, lmtData, motionIndex = 0) {
  if (!lmtData || !model.wrapper.records.some(r => r.joint === 0 && r.parent === 0xFF)) return model;
  const list = listMotions(lmtData), m0 = list.find(m => m.index === motionIndex) || list[0];
  if (!m0) return model;
  const poser = new Poser(model), world = poser.pose(readMotion(lmtData, m0), 0);
  const skin = world.map((w, i) => (w ? mul(w, poser.invBind[i]) : null));
  const objects = model.objects.map(o => {
    const g = o.geometry, nv = g.pos.length / 3, pos = new Float32Array(g.pos.length), nrm = g.nrm ? new Float32Array(g.nrm.length) : null;
    for (let v = 0; v < nv; v++) {
      const x = g.pos[v * 3], y = g.pos[v * 3 + 1], z = g.pos[v * 3 + 2];
      let ax = 0, ay = 0, az = 0, nx = 0, ny = 0, nz = 0, ws = 0;
      for (let k = 0; k < 4; k++) {
        const w = g.skinW[v * 4 + k], M = w > 0 && skin[g.skinI[v * 4 + k]];
        if (!M) continue;
        ws += w;
        ax += w * (M[0] * x + M[4] * y + M[8] * z + M[12]); ay += w * (M[1] * x + M[5] * y + M[9] * z + M[13]); az += w * (M[2] * x + M[6] * y + M[10] * z + M[14]);
        if (nrm) { const a = g.nrm[v * 3], b = g.nrm[v * 3 + 1], c = g.nrm[v * 3 + 2]; nx += w * (M[0] * a + M[4] * b + M[8] * c); ny += w * (M[1] * a + M[5] * b + M[9] * c); nz += w * (M[2] * a + M[6] * b + M[10] * c); }
      }
      if (!ws) { ax = x; ay = y; az = z; ws = 1; if (nrm) { nx = g.nrm[v * 3]; ny = g.nrm[v * 3 + 1]; nz = g.nrm[v * 3 + 2]; } }
      pos[v * 3] = ax / ws; pos[v * 3 + 1] = ay / ws; pos[v * 3 + 2] = az / ws;
      if (nrm) { const l = Math.hypot(nx, ny, nz) || 1; nrm[v * 3] = nx / l; nrm[v * 3 + 1] = ny / l; nrm[v * 3 + 2] = nz / l; }
    }
    return { ...o, geometry: { ...g, pos, nrm: nrm || g.nrm } };
  });
  return { ...model, objects, posedWorld: world };
}

/** the weapon model of a soldier: weEEWW (WW = the weapon type), else weEE00, else any weEExx */
export function weaponFor(models, sp) {
  const ee = String(sp.emId).padStart(2, '0'), want = `we${ee}${String(sp.weapon || 0).padStart(2, '0')}`;
  if (models.weapons.has(want)) return models.weapons.get(want);
  if (models.weapons.has(`we${ee}00`)) return models.weapons.get(`we${ee}00`);
  for (const [k, m] of models.weapons) if (k.startsWith('we' + ee)) return m;
  return null;
}

/**
 * A posed body with its weapon(s) in hand, as one static model: each weapon (weapons.js weaponPlan) follows the posed
 * world matrix of the body joint it hangs on, like the character view's attachments. Weapon materials / objects get
 * indices after the body's; the texture path tables are joined.
 */
export function armedModel(body, weapons) {
  if (!body.posedWorld || !weapons.length) return body;
  const W = body.posedWorld;
  let { plan } = weaponPlan(body, weapons);
  if (!plan.length) {
    // soldiers (sotai_jNN bones, no wep_j): a shield ("tate") on the left hand, anything else on the right
    const hand = re => body.bones.findIndex(x => re.test(x.name));
    const right = hand(/^sotai_j10_s06$/), left = hand(/^sotai_j06_s10$/);
    plan = weapons.map(w => ({ ...w, attach: w.model.bones.some(x => /tate/i.test(x.name)) ? left : right })).filter(p => p.attach >= 0);
  }
  if (!plan.length) return body;
  const out = { ...body, materials: [...body.materials], objects: [...body.objects], draws: [...body.draws],
    wrapper: { ...body.wrapper, texPaths: [...body.wrapper.texPaths] } };
  let mBase = Math.max(0, ...body.materials.map(m => m.index)) + 1, oBase = Math.max(0, ...body.objects.map(o => o.index)) + 1;
  const byName = new Map(body.bones.map((b, i) => [b.name, i]));
  for (const p of plan) {
    const wm = p.model, inv = wm.bones.map(b => invert(from34(b.bind)));
    for (const t of wm.wrapper.texPaths) if (!out.wrapper.texPaths.includes(t)) out.wrapper.texPaths.push(t);
    for (const m of wm.materials) out.materials.push({ ...m, index: m.index + mBase });
    for (const o of wm.objects) {
      const g = o.geometry, nv = g.pos.length / 3, pos = new Float32Array(g.pos.length), nrm = g.nrm ? new Float32Array(g.nrm.length) : null;
      for (let v = 0; v < nv; v++) {
        // rigid weapons ride on the attach joint; joints named like the body's follow those bones
        const bi = g.skinI[v * 4], follow = p.attach < 0 ? byName.get((wm.bones[bi] || {}).name) : undefined;
        const M = p.attach >= 0 ? W[p.attach] : follow !== undefined ? mul(W[follow], inv[bi]) : null;
        const x = g.pos[v * 3], y = g.pos[v * 3 + 1], z = g.pos[v * 3 + 2];
        if (!M) { pos[v * 3] = x; pos[v * 3 + 1] = y; pos[v * 3 + 2] = z; if (nrm) nrm.set(g.nrm.subarray(v * 3, v * 3 + 3), v * 3); continue; }
        pos[v * 3] = M[0] * x + M[4] * y + M[8] * z + M[12]; pos[v * 3 + 1] = M[1] * x + M[5] * y + M[9] * z + M[13]; pos[v * 3 + 2] = M[2] * x + M[6] * y + M[10] * z + M[14];
        if (nrm) { const a = g.nrm[v * 3], b = g.nrm[v * 3 + 1], c = g.nrm[v * 3 + 2]; const nx = M[0] * a + M[4] * b + M[8] * c, ny = M[1] * a + M[5] * b + M[9] * c, nz = M[2] * a + M[6] * b + M[10] * c, l = Math.hypot(nx, ny, nz) || 1; nrm[v * 3] = nx / l; nrm[v * 3 + 1] = ny / l; nrm[v * 3 + 2] = nz / l; }
      }
      out.objects.push({ ...o, index: o.index + oBase, geometry: { ...g, pos, nrm: nrm || g.nrm } });
    }
    for (const d of (wm.draws.length ? wm.draws : wm.objects.map(o => ({ mat: 0, obj: o.index, xlu: false })))) out.draws.push({ ...d, mat: d.mat + mBase, obj: d.obj + oBase });
    mBase += Math.max(0, ...wm.materials.map(m => m.index)) + 1; oBase += Math.max(0, ...wm.objects.map(o => o.index)) + 1;
  }
  return out;
}
