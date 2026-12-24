// Effects core (docs/modstudio/js/fx.js) against the whole game:
//   node tools/modstudio/test_fx.mjs <JP files root> [part/of]
// 1. every EFL / ECO / MEF / EAN of the player packs parses; ECO and MEF write back to a list that reads the same;
//    checkFx finds nothing wrong with the untouched game
// 2. recolouring touches colour words only (alpha kept), one element at a time leaves the others alone, twice the opposite
//    hue comes back, masks: off and on again
// 3. effect events: taken out and put back give the same motion
// 4. every character's effects brought to another character pass the same checks, and dropUnused gives the game's files back
import { readFileSync, existsSync } from 'fs';
import path from 'path';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { equalBytes } from '../../docs/modstudio/js/bin.js';
import { parseWrapper } from '../../docs/modstudio/js/rmd.js';
import { readLmt, writeLmt, sameMotion, retarget, eventsFor, eventEdges } from '../../docs/modstudio/js/lmtdoc.js';
import * as fx from '../../docs/modstudio/js/fx.js';

const root = process.argv[2], [part, of] = (process.argv[3] || '0/1').split('/').map(Number);
if (!root) { console.error('usage: node test_fx.mjs <JP files root> [part/of]'); process.exit(2); }
let bad = 0, n = 0;
const ok = (c, t) => { n++; if (!c) { bad++; if (bad < 40) console.log('FAIL', t); } };
const P = (pl, s) => path.join(root, `nativeWii/rom/player/${pl}/${pl}_${s}.arc`);
const load = p => Arc.parse(new Uint8Array(readFileSync(p)));
const all = Array.from({ length: 30 }, (_, i) => 'pl' + String(i).padStart(3, '0')).filter(pl => existsSync(P(pl, 'def')));
const mine = all.filter((_, i) => i % of === part);
const battle = new Set(load(path.join(root, 'nativeWii/rom/battle.arc')).members.map(m => m.name));
const texturesOf = d => parseWrapper(d).texPaths || parseWrapper(d).textures || [];
const count = { efl: 0, el: 0, colour: 0, calls: 0, carried: 0, events: 0 };

for (const pl of mine) {
  const def = load(P(pl, 'def')), id = load(P(pl, 'id'));
  const eco = fx.ecoOf(def, pl), mef = fx.mefOf(def, pl);
  ok(eco && mef, pl + ' lists');
  const list = fx.readEco(eco.data), recs = fx.readMef(mef.data);
  ok(JSON.stringify(fx.readEco(fx.writeEco(eco.data, list))) === JSON.stringify(list), pl + ' ECO');
  ok(equalBytes(fx.writeMef(mef.data, recs), mef.data), pl + ' MEF bytes');
  recs.forEach(r => ok(equalBytes(fx.editRec(r, { coll: r.coll, slot: r.slot, joint: r.joint, mask: r.mask, offset: r.offset, angle: r.angle, scale: r.scale }), r.raw), pl + ' MEF record ' + r.i));
  count.calls += recs.length;
  ok(!fx.checkFx(pl, def, battle, { orig: def }).length, pl + ' check: ' + fx.checkFx(pl, def, battle, { orig: def }).slice(0, 3));
  for (const m of def.members.filter(m => m.type === TYPES.EAN)) ok(fx.readEan(m.data).every(g => g.frames.length), m.name);
  for (const m of def.members.filter(m => m.type === TYPES.EFL)) {
    const d = m.data, E = fx.readEfl(d);
    count.efl++; count.el += E.count;
    ok(equalBytes(id.get(m.name, m.type)?.data || [], d), m.name + ' twin');
    const cols = new Set();
    for (const e of E.els) for (const o of e.colours) for (let i = 0; i < 4; i++) cols.add(o + i);
    count.colour += cols.size / 4;
    const r = fx.recolourEfl(d, { hue: 120 });
    let outside = 0, alpha = 0;
    for (let i = 0; i < d.length; i++) if (d[i] !== r[i]) { if (!cols.has(i)) outside++; }
    for (const e of E.els) for (const o of e.colours) if (d[o + 3] !== r[o + 3]) alpha++;
    ok(r.length === d.length && !outside && !alpha, m.name + ' recolour');
    const back = fx.recolourEfl(r, { hue: -120 });
    let far = 0;
    for (const o of cols) far = Math.max(far, Math.abs(d[o] - back[o]));
    ok(far <= 4, `${m.name} hue there and back: ${far}`);
    // one element alone
    const k = E.count >> 1, one = fx.recolourEfl(d, { tint: [0, 255, 0], white: true }, new Set([k])), A = fx.readEfl(one);
    ok(A.count === E.count && A.els.every((e, i) => i === k || e.colours.every((o, j) => equalBytes(one.subarray(o, o + 4), d.subarray(E.els[i].colours[j], E.els[i].colours[j] + 4)))), m.name + ' one layer');
    ok(A.els.every((e, i) => e.mask === E.els[i].mask && e.type === E.els[i].type && e.tex === E.els[i].tex && e.bodySize >= E.els[i].bodySize), m.name + ' one layer, rest');
    // off / on
    const off = fx.setMasks(d, new Map([[k, 0]])), O = fx.readEfl(off);
    ok(O.els.every((e, i) => e.mask === (i === k ? 0 : E.els[i].mask) && equalBytes(off.subarray(e.com + 4, e.com + 0x210), d.subarray(E.els[i].com + 4, E.els[i].com + 0x210))), m.name + ' layer off');
    const on = fx.readEfl(fx.setMasks(off, new Map([[k, E.els[k].mask]])));
    ok(on.els.every((e, i) => e.mask === E.els[i].mask), m.name + ' layer on');
    const allOff = fx.setMasks(d, new Map(E.els.map(e => [e.k, 0])));
    ok(allOff.length === d.length && fx.readEfl(allOff).els.every(e => !e.mask), m.name + ' all off');
  }
  // events of every motion
  const lm = def.get(`motion\\${pl}\\${pl}`, TYPES.LMT), doc = readLmt(lm.data);
  doc.slots.forEach((m, i) => {
    if (!m) return;
    const ev = fx.effectEvents(m);
    count.events += ev.length;
    const sorted = x => JSON.stringify(fx.effectEvents(x).map(e => [e.frame, e.rec, e.len]).sort((a, b) => a[0] - b[0] || a[1] - b[1]));
    if (ev.length) { const b = fx.setEffectEvents(m, ev); ok(sorted(b) === sorted(m), `${pl} #${i} events`); }
    // the bits that are not effects stay
    const none = fx.setEffectEvents(m, []), keep = x => JSON.stringify(eventEdges(x.groups[1], x.frames).filter(([, b]) => !m.groups[1].remap[b] || b < 24));
    ok(!fx.effectEvents(none).length && keep(none) === keep(m), `${pl} #${i} without effects`);
    const f = eventsFor(m, m.frames, 'flags');
    ok(!fx.effectEvents({ ...m, groups: f }).length, `${pl} #${i} flags only`);
  });
  // this character's whole move list brought to the next one, then dropped again
  const to = all[(all.indexOf(pl) + 1) % all.length], files = ['def', 'id'].map(s => ({ arc: load(P(to, s)), orig: load(P(to, s)) }));
  const dst = { pl: to, arcs: files.map(f => f.arc) }, report = [], tdoc = readLmt(files[0].arc.get(`motion\\${to}\\${to}`, TYPES.LMT).data), memo = new Map();
  let full = 0, last = null;
  for (const slot of [100, 101, 102, 103, 104, 140, 142, 150, 151, 152]) {
    const m = doc.slots[slot], t = tdoc.slots[100];
    if (!m || !fx.effectEvents(m).length) continue;
    try {
      const r = fx.carryEffects({ ...t, frames: m.frames, tracks: [], groups: eventsFor(m, m.frames, 'flags') }, { pl, arc: def, motion: m }, dst, { texturesOf, report });
      count.carried += r.count; last = r.motion;
      const a = fx.effectEvents(m), b = fx.effectEvents(r.motion), dr = fx.readMef(fx.mefOf(dst.arcs[0], to).data);
      ok(b.every(e => dr[e.rec]), `${pl}->${to} #${slot} records`);
      for (const e of b) { const s = dr[e.rec]; if (s.coll) ok(s.coll === fx.ownColl(to) && fx.readEco(fx.ecoOf(dst.arcs[0], to).data)[s.slot].kind === 1, `${pl}->${to} #${slot} slot`); }
      ok(b.length <= a.length, `${pl}->${to} #${slot} count`);
    } catch (e) { if (/penuh|6 efek/.test(e.message)) full++; else ok(false, `${pl}->${to} #${slot}: ${e.message}`); }
  }
  for (const f of files) {
    const c = fx.checkFx(to, f.arc, battle, { orig: f.orig });
    ok(!c.length, `${pl}->${to} check: ${c.slice(0, 3)}`);
    const again = Arc.parse(f.arc.build(1));
    ok(again.members.length === f.arc.members.length, `${pl}->${to} ARC`);
    const order = f.arc.members, firstFx = t => order.findIndex(m => m.type === t), eco1 = firstFx(TYPES.ECO);
    ok(order.every((m, i) => f.orig.get(m.name, m.type) || i < eco1), `${pl}->${to} order`);
  }
  ok(equalBytes(fx.mefOf(files[0].arc, to).data, fx.mefOf(files[1].arc, to).data) && equalBytes(fx.ecoOf(files[0].arc, to).data, fx.ecoOf(files[1].arc, to).data), `${pl}->${to} twins`);
  const grown = files[0].arc.members.length - files[0].orig.members.length;
  if (last && grown) { const keepDoc = { slots: [last] }; fx.dropUnused(to, files, [keepDoc]); ok(files[0].arc.members.length > files[0].orig.members.length, `${pl}->${to} kept while used`); }
  fx.dropUnused(to, files, []);
  for (const f of files) ok(f.arc.members.length === f.orig.members.length && f.arc.members.every((m, i) => m.key === f.orig.members[i].key && equalBytes(m.data, f.orig.members[i].data)), `${pl}->${to} dropped`);
  console.log(`${pl} -> ${to}: ${grown} members added, ${full} full, ${[...new Set(report)].slice(0, 3).join(' | ') || 'no notes'}`);
}
console.log(`${n - bad} of ${n} checks OK`, JSON.stringify(count));
process.exit(bad ? 1 : 0);
