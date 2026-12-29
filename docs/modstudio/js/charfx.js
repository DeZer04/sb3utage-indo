// The effects of a made character: another colour for the light, slashes and fire of his moves. No DOM. The reading and colouring is
// the effect page's (fx.js); here they are sorted by what the player does (square combo, skills, unique skill, Basara), because
// one effect serves several moves. The result is the character's own plNNN_def.arc under the general's names: only the
// differences to the file on the player's disc go into the package.
//
// Another general's effects can stand in for his (`from`): his calls then start the other's effect files, which come from the
// player's own disc (format 5 `copy`), so they keep the colours of the game.
//
// What stays the game's: sparks and dust that every character shares (effect collection 0, battle.arc).
import { Arc, TYPES } from './arc.js';
import { equalBytes, hex8 } from './bin.js';
import { readLmt } from './lmtdoc.js';
import { parseWrapper } from './rmd.js';
import { readEfl, readEco, readMef, writeMef, ecoOf, mefOf, ownColl, effectEvents, recolourEfl, hsl2rgb, importCall, checkFx } from './fx.js';

const pl = b => 'pl' + String(b).padStart(3, '0');
export const effectFile = base => `rom/player/${pl(base)}/${pl(base)}_def.arc`;
/** what the player does, in the page's order; an effect belongs to where the most motions start it */
const TRAIL = 15;                                   // the kind of an effect's element that is drawn behind a moving weapon
export const FX_GROUPS = ['square', 'skill', 'ougi', 'basara'];
const groupOf = (short, p) => {
  if (short === p) return 'square';
  const s = short.startsWith(p + '_') ? short.slice(p.length + 1) : '';
  return /^(b|bb|lb|ab)$/.test(s) ? 'skill' : /^zab/.test(s) ? 'ougi' : s === 'basara' ? 'basara' : null;
};
const kept = new WeakMap();                         // game -> Map(base -> effects), the disc doesn't change
/**
 * the general's effects: {list: [{slot, path, group (null = started by the game's code or by none of the moves), uses, trail}], calls: {group: [MEF record]} in the order of the moves}
 * trail: the band of light behind the weapon. The game's code starts it, in every move; the first blows of most generals show
 * nothing else (seen in the game with general 23), so it goes with the square combo.
 */
export function effectsOf(game, base) {
  if (!kept.has(game)) kept.set(game, new Map());
  const m = kept.get(game);
  if (!m.has(base)) m.set(base, (async () => {
    const p = pl(base), at = s => `nativeWii/rom/player/${p}/${p}${s}.arc`, bytes = await game.read(at('_def'));
    if (!bytes) throw new Error('File game tidak ditemukan: ' + at('_def'));
    const def = Arc.parse(bytes), eco = readEco(ecoOf(def, p).data), recs = readMef(mefOf(def, p).data), own = ownColl(p);
    const votes = eco.map(() => ({ square: 0, skill: 0, ougi: 0, basara: 0 })), calls = { square: [], skill: [], ougi: [], basara: [] }, sets = [];
    const slots = (i, hop = 0) => { const r = recs[i]; return !r || hop > 6 ? [] : [...(r.coll === own ? [r.slot] : []), ...r.next.flatMap(([, x]) => slots(x, hop + 1))]; };
    const seen = new Set();
    for (const s of ['', '_def', '_zab1', '_zab2']) {
      const b = s === '_def' ? null : await game.read(at(s)), arc = s === '_def' ? def : b && Arc.parse(b);
      if (arc) for (const x of arc.members) {
        const g = x.type === TYPES.LMT && !seen.has(x.name) ? groupOf(x.name.split('\\').pop().toLowerCase(), p) : null;
        if (!g) continue;
        seen.add(x.name);
        let doc; try { doc = readLmt(x.data); } catch { continue; }
        for (const mo of doc.slots) if (mo) for (const k of new Set(effectEvents(mo).flatMap(e => slots(e.rec)))) if (votes[k]) votes[k][g]++;
        sets.push([x.name.split('\\').pop().toLowerCase(), g, doc]);
      }
    }
    sets.sort((a, b) => (a[0] < b[0] ? -1 : 1));
    for (const [, g, doc] of sets) for (const mo of doc.slots) if (mo) for (const e of effectEvents(mo)) { const r = recs[e.rec]; if (r && r.coll === own && eco[r.slot] && eco[r.slot].kind === 1 && !calls[g].includes(e.rec)) calls[g].push(e.rec); }
    const list = eco.map((e, slot) => {
      if (e.kind !== 1 || !def.get(e.path, TYPES.EFL)) return null;
      const v = votes[slot], best = FX_GROUPS.reduce((a, g) => (v[g] > v[a] ? g : a), FX_GROUPS[0]);
      const trail = slot === 0 && !v[best] && readEfl(def.get(e.path, TYPES.EFL).data).els.some(x => x.type === TRAIL);
      return { slot, path: e.path, group: v[best] ? best : trail ? 'square' : null, uses: v, trail };
    }).filter(Boolean);
    return { list, calls };
  })().catch(e => { m.delete(base); throw e; }));
  return m.get(base);
}

// a choice is a colour like the other pages': {on, hue 0..360, sat, val}; white = the white and grey parts too
export const FX_COLOUR = { on: false, hue: 200, sat: 1, val: 1, white: true };
/** a stored choice -> a whole one: {all, square, skill, ougi, basara}, each a colour or null (= like `all`); from: {square: N, ..} = general N's effects there */
export function readFx(o) {
  const n = (v, lo, hi, def) => (Number.isFinite(v) ? Math.max(lo, Math.min(hi, v)) : def), src = o && typeof o === 'object' ? o : {}, out = {};
  for (const g of ['all', ...FX_GROUPS]) { const c = src[g]; out[g] = c && typeof c === 'object' ? { on: !!c.on, hue: ((n(c.hue, -3600, 3600, 0) % 360) + 360) % 360, sat: n(c.sat, 0, 2, 1), val: n(c.val, 0.2, 2, 1), white: c.white !== false } : null; }
  out.from = {};
  for (const g of FX_GROUPS) { const b = (src.from || {})[g]; if (Number.isInteger(b) && b >= 0 && b < 30) out.from[g] = b; }
  return out;
}
/** the colour one group gets, or null = as in the game */
export const fxColour = (fx, group) => { const f = readFx(fx); if (group && f.from[group] !== undefined) return null; const own = group && f[group], c = own || f.all; return c && c.on ? c : null; };
export const anyFx = fx => { const f = readFx(fx); return Object.keys(f.from).length > 0 || ['all', ...FX_GROUPS].some(g => f[g] && f[g].on); };
/** the page's preview and the package use the same */
export const paintEffect = (data, c) => (c ? recolourEfl(data, { tint: hsl2rgb(c.hue, 1, 0.5), white: c.white, sat: c.sat, light: c.val }) : data);
export const FX_MORE = 512 * 1024;                  // other generals' effects may add this much to the file in memory
/**
 * The chosen effects in a character's plNNN_def.arc: other generals' first, then the colours. hasJoint(number): is it in
 * the character's skeleton. -> {changed: [names], added: bytes}
 */
export async function dressEffects(game, base, arc, fx, { hasJoint = () => true } = {}) {
  const f = readFx(fx), p = pl(base), E = await effectsOf(game, base), out = { changed: [], added: 0 }, before = new Set(arc.members);
  for (const g of FX_GROUPS) {
    const from = f.from[g];
    if (from === undefined) continue;
    const O = await effectsOf(game, from);
    if (from === base || !E.calls[g].length || !O.calls[g].length) { delete f.from[g]; continue; }      // nothing to put there: his own, in their colour
    const at = 'nativeWii/' + effectFile(from), src = { pl: pl(from), arc: Arc.parse(await game.read(at)) };
    const dst = { pl: p, arcs: [arc] }, memo = new Map(), opts = { memo, hasJoint, texturesOf: d => { try { return parseWrapper(d).texPaths; } catch { return []; } } };
    // the first call of his moves gets the other's first, and so on; the numbers of his calls stay, so his motions are not touched
    const put = E.calls[g].map((rec, i) => [rec, importCall(dst, src, O.calls[g][i % O.calls[g].length], opts)]).filter(([, n]) => n);
    const mef = mefOf(arc, p), list = readMef(mef.data);
    for (const [rec, n] of put) list[rec] = { raw: list[n].raw };
    mef.setData(writeMef(mef.data, list));
    for (const m of arc.members) {
      if (before.has(m) || m.disc) continue;
      const o = src.arc.get(m.name, m.type) || src.arc.members.find(x => x.type === m.type && m.type === TYPES.EFL && equalBytes(x.data, m.data));
      if (!o || !equalBytes(o.data, m.data)) throw new Error(`${m.name}: tidak ada di file aslinya`);
      m.disc = { path: at, member: o.name, type: hex8(o.type) }; out.added += m.size; out.changed.push(m.name);
    }
  }
  if (out.added > FX_MORE) throw new Error('Efek dari karakter lain terlalu besar. Kurangi bagian yang diganti.');
  if (out.added) {
    const b = await game.read('nativeWii/rom/battle.arc'), orig = Arc.parse(await game.read('nativeWii/' + effectFile(base)));
    const bad = b ? checkFx(p, arc, new Set(Arc.parse(b).members.map(m => m.name)), { orig }) : [];
    if (bad.length) throw new Error('Efek dari karakter lain tidak bisa dipakai: ' + bad[0]);
  }
  for (const e of E.list) {
    // another general's blows don't bring his trail: this one stays, in the colour of all effects
    const c = fxColour(f, e.trail && f.from.square !== undefined ? null : e.group), m = c && arc.get(e.path, TYPES.EFL);
    if (!m) continue;
    const d = paintEffect(m.data, c);
    if (!equalBytes(d, m.data)) { m.setData(d); out.changed.push(e.path); }
  }
  return out;
}
/** is `now` the effect `was` with other colours and nothing else (size, layers, pictures, times)? */
export function onlyColours(now, was) {
  if (now.length !== was.length) return false;
  let a, b;
  try { a = readEfl(now); b = readEfl(was); } catch { return false; }
  const at = x => x.els.map(e => e.colours.join()).join(';');
  if (at(a) !== at(b)) return false;
  const free = new Uint8Array(now.length);
  for (const e of b.els) for (const o of e.colours) free.fill(1, o, o + 4);
  return now.every((v, i) => v === was[i] || free[i]);
}
