// Weapon swap within a character: put weapon set A's models and textures into set B's slot
// (rom/player/plNNN/plNNN_wepBB[_2p].arc). The slot keeps its own member names, so the game finds what it expects:
//   - RMD i of the slot gets RMD i of set A, its texture path table (+0x148) rewritten to the slot's texture paths;
//   - the slot's textures get set A's textures by role (_BM colour, _MM mask, _EM sphere map); a role the slot lacks
//     is added under the slot's prefix; shared textures (e.g. plNNN_EM) keep their path and are added when missing;
//   - the TEX0 inside keeps its own name, which is what the MDL0 material layers bind to.
// Checks: same number of models; joint counts; weapon motions (LMT motion\plNNN\wpNNN_xx in plNNN_def.arc).
import { Arc, Member, TYPES } from './arc.js';
import { parseWrapper, setTexPaths } from './rmd.js';

const short = p => p.split('\\').pop();
const roleOf = n => { const m = /_([A-Za-z]{2})$/.exec(n); return m ? m[1].toUpperCase() : n; };
const twoP = n => /_2p(_|$)/i.test(n);

/** the weapon set files of a character; `dir` = its player folder (an extra character's working copies) */
export function weaponSlots(game, pl, dir = null) {
  const out = [];
  for (let s = 0; s <= 6; s++) for (const c of [1, 2]) {
    const p = `${dir || `nativeWii/rom/player/${pl}/`}${pl}_wep${String(s).padStart(2, '0')}${c === 2 ? '_2p' : ''}.arc`;
    if (game.has(p)) out.push({ set: s, costume: c, path: p });
  }
  return out;
}

/** -> {arc, mapping: [[from, to]], warnings: [], errors: []}; srcArc / dstArc: Arc (current versions) */
export function planSwap({ pl, srcArc, dstArc, srcPath, dstPath, defArc = null }) {
  const errors = [], warnings = [], mapping = [];
  const sR = srcArc.members.filter(m => m.type === TYPES.RMD), dR = dstArc.members.filter(m => m.type === TYPES.RMD);
  if (!sR.length || !dR.length) errors.push('Tidak ada model senjata di salah satu file.');
  if (sR.length !== dR.length) errors.push(`Jumlah model berbeda: sumber ${sR.length}, slot tujuan ${dR.length}. Game mencari ${dR.map(m => m.short).join(', ')}.`);
  if (errors.length) return { errors, warnings, mapping, arc: null };
  const out = new Arc(dstArc.version, dstArc.members.map(m => new Member(m.name, m.type, m.flags, m.raw ? { raw: m.raw, size: m.size } : { data: m.data })));
  const dir = sR[0].name.slice(0, sR[0].name.lastIndexOf('\\') + 1);
  const owned = name => /^wp\d{3}_/i.test(short(name));
  // textures: the slot's own, by role (and 2p-ness)
  const dTex = dstArc.members.filter(m => m.type === TYPES.TEX && owned(m.name));
  const sTexNames = new Set();
  for (const r of sR) for (const p of parseWrapper(r.data).texPaths) sTexNames.add(p);
  const pathMap = new Map();
  const dPrefix = short(dR[0].name);
  for (const p of sTexNames) {
    const sm = srcArc.get(p, TYPES.TEX);
    if (!sm) { warnings.push(`Tekstur ${short(p)} tidak ada di ${srcPath.split('/').pop()}; jalurnya dibiarkan.`); continue; }
    if (!owned(p)) {                                 // shared (plNNN_EM ...): same path, added when missing
      pathMap.set(p, p);
      if (!out.get(p, TYPES.TEX)) { out.members.push(new Member(p, TYPES.TEX, sm.flags, { data: sm.data })); mapping.push([short(p), short(p) + ' (ditambah)']); }
      continue;
    }
    const role = roleOf(short(p));
    let target = dTex.find(t => roleOf(short(t.name)) === role && twoP(t.name) === twoP(p) && ![...pathMap.values()].includes(t.name))
      || dTex.find(t => roleOf(short(t.name)) === role && ![...pathMap.values()].includes(t.name));
    const to = target ? target.name : dir + dPrefix + '_' + role;
    pathMap.set(p, to);
    const i = out.find(to, TYPES.TEX);
    if (i >= 0) out.members[i].setData(sm.data, sm.flags);
    else { out.members.push(new Member(to, TYPES.TEX, sm.flags, { data: sm.data })); }
    mapping.push([short(p), short(to) + (i >= 0 ? '' : ' (baru)')]);
  }
  // models
  sR.forEach((s, k) => {
    const d = dR[k], sw = parseWrapper(s.data), dw = parseWrapper(d.data);
    const paths = sw.texPaths.map(p => pathMap.get(p) || p);
    out.members[out.find(d.name, TYPES.RMD)].setData(setTexPaths(s.data, paths), s.flags);
    mapping.push([s.short, d.short]);
    if (sw.joints !== dw.joints) warnings.push(`${s.short} punya ${sw.joints} joint, ${d.short} di slot ini ${dw.joints}: bagian yang digerakkan game bisa berbeda.`);
    if (defArc) {
      const has = n => defArc.members.some(m => m.type === TYPES.LMT && short(m.name) === n);
      if (has(s.short) && !has(d.short)) warnings.push(`${s.short} punya animasi sendiri (motion ${s.short}); slot ${d.short} tidak, jadi bagian bergeraknya akan diam.`);
      if (!has(s.short) && has(d.short)) warnings.push(`Slot ${d.short} memainkan animasi ${d.short}; joint ${s.short} mungkin tidak cocok dengannya.`);
    }
  });
  // textures of the slot that nothing references any more stay (harmless); report them
  const used = new Set(pathMap.values());
  for (const t of dTex) if (!used.has(t.name)) warnings.push(`Tekstur slot ${t.short} tidak dipakai lagi (dibiarkan).`);
  return { arc: out, mapping, warnings, errors };
}

/**
 * Which weapon models of a set go where on the character. The body has weapon joints wep_j050, wep_j051, ... at the
 * hands; a model with bones named like body bones (scabbards: saya_j024 ...) follows those bones; a rigid model (no
 * joints of its own) hangs from the weapon joints: one rigid model -> every weapon joint (Masamune's six swords),
 * several -> joint k gets model k (repeating). Models with their own animated joints (Oichi's arms, Sorin's
 * figure ...) are driven by their own weapon motions in the game and are not attached here.
 */
export function weaponPlan(body, models) {
  const joints = body.bones.map((b, i) => [b.name, i]).filter(([n]) => /^wep_j\d+$/i.test(n))
    .sort((a, b) => a[0].localeCompare(b[0]));
  const plan = [], skipped = [];
  const rigid = [], rigs = [];
  for (const m of models) {
    // joints that are the character's own (same number and bone name, never the root joint 0): a scabbard on the
    // body; a model with its own root joint is a separate rig (its weapon motion moves it)
    const recs = m.model.wrapper.records, bodyJoint = new Map(body.wrapper.records.map(r => [r.joint, body.bones[r.node] && body.bones[r.node].name]));
    const named = recs.length && recs.every(r => r.joint !== 0 && bodyJoint.get(r.joint) === (m.model.bones[r.node] || {}).name);
    if (named) plan.push({ ...m, attach: -1, where: 'tulang ' + recs.map(r => m.model.bones[r.node].name).join(', ') });
    else if (m.model.wrapper.joints > 12) skipped.push({ ...m, why: 'punya rig sendiri (digerakkan motion senjatanya di game)' });
    else if (m.model.wrapper.joints > 0) rigs.push(m);
    else rigid.push(m);
  }
  if (rigid.length && joints.length) {
    joints.forEach(([n, bi], k) => {
      const m = rigid.length === 1 ? rigid[0] : rigid[k % rigid.length];
      plan.push({ ...m, attach: bi, where: n });
    });
  } else for (const m of rigid) skipped.push({ ...m, why: 'tidak ada joint senjata (wep_j05x) di badan' });
  // small rigs of their own (spears, anchors, chains): held at the first weapon joint in their rest pose; the game
  // also moves their joints with a weapon motion, which the studio doesn't play
  rigs.forEach((m, k) => {
    if (joints.length) plan.push({ ...m, attach: joints[k % joints.length][1], where: joints[k % joints.length][0] + ' (rig, pose diam)' });
    else skipped.push({ ...m, why: 'rig sendiri, tidak ada joint senjata di badan' });
  });
  return { plan, skipped };
}

