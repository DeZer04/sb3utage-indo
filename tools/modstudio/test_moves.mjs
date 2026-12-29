// The mixed skills of the character creator (docs/modstudio/js/moves.js): what is written, read back and refused, and what the
// released engine would do with it: a small copy of its rules (LoadMoveset, InstallRows, PackForAction in utage_roster.cpp
// 1.0.9) runs over the written file and says which skill starts, with which motion pack, for every press.
//   node tools/modstudio/test_moves.mjs [--game <extracted disc>/files]    with the disc: also builds and checks a package
import { BASES } from '../../docs/modstudio/js/roster.js';
import { readFileSync, existsSync, statSync, readdirSync } from 'node:fs';
import path from 'node:path';
import { MOVES, SKILLS, BUTTONS, MOST, plainMoves, readMoves, samePlain, writeMoveset, parseMoveset, movesInWords, goesOn, canMix, canCombo, mayLie, offers } from '../../docs/modstudio/js/moves.js';

let n = 0, bad = 0;
const ok = (c, what) => { n++; if (!c) { bad++; console.log('FAIL ' + what); } };
const eq = (a, b, what) => ok(JSON.stringify(a) === JSON.stringify(b), `${what}\n   is     ${JSON.stringify(a)}\n   wanted ${JSON.stringify(b)}`);

/** the file as the engine's TOML reader sees it (only the forms used here): {default_ally, row: [], state: []} */
function toml(text) {
  const doc = { row: [], state: [] }; let at = doc;
  for (const l of text.split('\n')) {
    if (!l.trim() || l.startsWith('#')) continue;
    const h = /^\[\[([\w.]+)\]\]$/.exec(l);
    if (h) {
      const p = h[1].split('.'); let list = doc[p[0]], o;
      if (p.length === 1) list.push(o = {});
      else { let up = list[list.length - 1]; for (const k of p.slice(1, -1)) up = up[k][up[k].length - 1]; const k = p[p.length - 1]; (up[k] = up[k] || []).push(o = {}); }
      at = o; continue;
    }
    const m = /^(\w+) = (.+)$/.exec(l);
    if (!m) throw new Error('not TOML: ' + l);
    if (m[1] in at) throw new Error('twice: ' + l);
    at[m[1]] = JSON.parse(m[2].replace(/0x[0-9A-F]+/g, x => String(parseInt(x, 16))));
  }
  return doc;
}
/** the game's own reading of a command row (0x80046758: how far the skill is learned, -1 = not yet) */
function learned(r, level) {
  if (!r.cond) return 0;
  const [a, b, c] = r.lv; let n = -1;
  if (a <= level) n = 1;
  if (b >= a && b <= level) n = 2;
  if (c >= a && c >= b && c <= level) n = 3;
  return n;
}
/** the general's own tree, then the file's rows in order (InstallRows: the last row of a button stays) */
function treeOf(base, doc) {
  const g = MOVES[base], tree = new Map(SKILLS.map(k => [BUTTONS[k].row, { cond: -1, lv: g.lv[k], e: [[g.action[k], 0, BUTTONS[k].cmd], ...((g.more || {})[k] || []).map(([a, l, c]) => [a, l, c || BUTTONS[k].cmd])] }]));
  tree.set(0, { cond: g.square || 0, lv: [0, 0, 0], e: Array.from({ length: g.chain }, (_, i) => [i, 0, 8]) });
  for (const r of doc.row) if (r.button >= 0 && r.button <= 6 && r.button !== 5) tree.set(r.button, { cond: r.cond ?? -1, lv: r.lv, e: r.entries });
  return tree;
}
/**
 * Presses one after the other -> [{action, pack}] as the engine starts them, null = nothing happens (pack: the tree button whose
 * motions play). press: a skill's name or 'square'. The walk is the game's (0x8004650C): \u25A1 stays in the row that runs.
 * lost: the skill's motion has cleared the place in the row before the next press (0x804B36A4), as about half of them do.
 */
function play(base, text, press, presses, { before = 1, level = 99, lost = false } = {}) {
  const doc = text ? toml(text) : { row: [], state: [] }, tree = treeOf(base, doc), out = [];
  const list = Array.isArray(press) ? press : Array(presses).fill(press);
  let at = 0, depth = -1, pack = before, was = -1;
  for (const name of list) {
    const cmd = name === 'square' ? 8 : BUTTONS[name].cmd; let b = name === 'square' ? (depth < 0 ? 0 : at) : BUTTONS[name].row;
    let r = tree.get(b), k = b === at ? depth + 1 : 0;
    if (!r.e[k]) { k = 0; if (cmd === 8) { b = 0; r = tree.get(0); } }
    const n = learned(r, level);
    if (n < 0 || r.e[k][1] > n || !(r.e[k][2] & cmd)) { out.push(null); continue; }
    at = b; depth = k; if (name !== 'square') pack = b;                 // 0x804B00E0: the pressed button, not for square
    let act = r.e[k][0];
    for (let guard = 0; guard < 3; guard++) {
      const st = doc.state.find(s => s.action === act);
      if (!st) break;
      const on = st.phase[0].on.find(o => !o.prev || o.prev.includes(was));   // GateOpen: the first way that is open
      if (on.pack) { const f = doc.row.find(x => x.entries.length && x.entries[0][0] === on.action && x.button >= 0 && x.button < 6); if (f) pack = f.button; }
      act = on.action;
    }
    out.push({ action: act, pack: act < MOVES[base].chain ? 'body' : pack }); was = act;
    if (lost && act >= MOVES[base].chain) { at = 0; depth = -1; }
  }
  return out;
}

const B = 23, g = MOVES[B], mix = (skills, chain = g.chain, finish = null) => ({ skills: { ...plainMoves(B).skills, ...skills }, chain, finish });
const skill = k => ({ action: g.action[k], pack: BUTTONS[k].row });
eq(writeMoveset(B, null), null, 'nothing mixed: no file');
eq(writeMoveset(B, plainMoves(B)), null, 'the general\'s own order: no file');
eq(writeMoveset(B, null, 0), '# Date Masamune\ndefault_ally = 0\n', 'only a partner: as before');
ok(samePlain(null, B) && !samePlain(mix({ b: ['bb'] }), B), 'same as the general or not');
// every general: every single skill on every button, alone and as a second press; the square combo with every end
for (const B of Object.keys(MOVES).map(Number)) {
  const g = MOVES[B], who = BASES[B].name, mix = (skills, chain = g.chain, finish = null) => ({ skills: { ...plainMoves(B).skills, ...skills }, chain, finish });
  const skill = k => ({ action: g.action[k], pack: BUTTONS[k].row }), same = (a, b, what) => { if (JSON.stringify(a) !== JSON.stringify(b)) ok(false, `${who}, ${what}: ${JSON.stringify(a)}, wanted ${JSON.stringify(b)}`); };
  const own = k => ((g.more || {})[k] || []).map(e => ({ action: e[0], pack: BUTTONS[k].row })), then = (k, on) => ((g.more || {})[k] || []).map(e => (e[2] ? 'square' : on));   // what follows a skill, and the presses for it
  let all = 0;
  const never = (m, k, what) => { if (JSON.stringify(readMoves(m, B)) !== JSON.stringify(plainMoves(B)) || writeMoveset(B, m)) ok(false, `${who}, ${what}: written although it can't work`); all++; };
  for (const k of SKILLS) for (const a of SKILLS) for (const c of [null, ...SKILLS]) {
    const list = c ? [a, c] : [a];
    if (!list.every((x, i) => mayLie(B, x, k, list.slice(0, i)))) { never(mix({ [k]: list }), k, `${k} = ${list}`); continue; }
    const t = writeMoveset(B, mix({ [k]: list })), last = list[list.length - 1];
    for (const lost of [false, true]) if (!c && lost && own(a).length) same(play(B, t, k, 1, { lost }), [skill(a)], `${k} = ${list}`);
      else if (!own(a).length || c) same(play(B, t, k, 2 * list.length + 1, { lost }), [...list, ...list, a].map(skill), `${k} = ${list}, again and again, place ${lost ? 'lost' : 'kept'}`);
    if (c) same(play(B, t, [k, 'square', k], 0), [skill(a), { action: 0, pack: 'body' }, skill(a)], `${k} = ${list}: \u25A1 between them`);
    for (const o of SKILLS) if (o !== k) same(play(B, t, o, 1), [skill(o)], `${k} = ${list}: ${o} changed too`);
    // what follows a skill that lies alone comes along, with that skill's own motions
    const after = c ? [] : own(last);
    if (after.length) same(play(B, t, [k, ...then(last, k), k]), [skill(a), ...after, skill(a)], `${k} = ${list}, then what follows`);
    if (t) { const doc = toml(t); if (!doc.state.every(s => g.free.includes(s.action))) ok(false, `${who}: a step on a used number`); same(parseMoveset(t, B), { base: B, moves: readMoves(mix({ [k]: list }), B), ally: -1 }, `${k} = ${list} read back`); }
    all++;
  }
  // a skill at its own place is the general's own, on every level, also in a file that changes other buttons
  const other = writeMoveset(B, mix({ b: ['bb'] }));
  for (const level of [1, 5, 10, 20, 30, 45, 60]) for (const k of ['bb', 'lb', 'ab']) same(play(B, other, [k, ...then(k, k), k], 0, { level }), play(B, null, [k, ...then(k, k), k], 0, { level }), `${k} at level ${level}`);
  for (let len = 1; len <= g.chain; len++) for (const f of [null, ...SKILLS]) {
    if (!canCombo(B)) { const m = mix({}, len, f); if (len !== g.chain || f) never(m, null, `square: ${len} blows, then ${f}`); else all++; continue; }
    if (f && !mayLie(B, f, null)) { if (len === g.chain) never(mix({}, len, f), null, `square, then ${f}`); else { eq(readMoves(mix({}, len, f), B).finish, null, `${who}: square ${len}, then ${f}`); all++; } continue; }
    const t = writeMoveset(B, mix({}, len, f)), blows = Array.from({ length: len }, (_, i) => ({ action: i, pack: 'body' }));
    same(play(B, t, 'square', len + (f ? 2 : 1)), [...blows, ...(f ? [skill(f)] : []), blows[0]], `square: ${len} blows, then ${f}`);
    if (t) same(parseMoveset(t, B), { base: B, moves: readMoves(mix({}, len, f), B), ally: -1 }, `square ${len} ${f} read back`);
    all++;
  }
  eq(all, 80 + 5 * g.chain, `${who}: every skill on every button, one or two after each other, and every square combo`);
}
const swap = mix({ b: ['bb'], bb: ['b'], lb: ['ab'], ab: ['lb'] });
eq(SKILLS.map(k => play(B, writeMoveset(B, swap), k, 1)[0]), [skill('bb'), skill('b'), skill('ab'), skill('lb')], 'all four in other places');
eq(play(B, writeMoveset(B, mix({}, 3)), 'square', 4).map(x => x.action), [0, 1, 2, 0], 'a shorter square combo');
// 3's charge: its own class goes on with the second step of its own row when the button is let go, so nothing else may lie there
eq([MOVES[3].stay, Object.values(MOVES).filter(m => m.stay).length], [['b'], 1], 'one general has a skill that stays');
eq([['b', 'b'], ['b', 'bb'], ['bb', 'b'], ['bb', 'b', ['b']], ['b', 'b', ['bb']], ['bb', 'b', ['lb']], ['b', null]].map(a => mayLie(3, ...a)), [true, false, true, false, false, true, false], '3: where his charge may lie');
eq(Object.keys(MOVES).filter(b => !canCombo(+b)), ['17', '29'], 'two generals put a square row of their own while they fight');
eq(readMoves({ skills: { b: ['bb'] }, chain: 3, finish: 'lb' }, 17), { skills: { b: ['bb'], bb: ['bb'], lb: ['lb'], ab: ['ab'] }, chain: 6, finish: null }, '17: his skills yes, his square combo no');
eq([offers(3, 'b', ['b']), offers(3, 'b', ['bb']), offers(3, 'lb', ['lb', 'ab']), offers(3, null)], [[SKILLS], [SKILLS, ['lb', 'ab']], [['bb', 'lb', 'ab'], ['bb', 'ab'], ['bb']], [['bb', 'lb', 'ab']]], '3: what the page offers');
eq([offers(23, 'b', ['b']), offers(23, 'b', ['b', 'bb', 'lb']), offers(23, null)], [[SKILLS, ['bb', 'lb', 'ab']], [SKILLS, ['bb', 'lb', 'ab'], ['lb', 'ab']], [SKILLS]], '23: every skill everywhere, once on a button');
eq([goesOn(0), goesOn(3), goesOn(23), goesOn(14)], [['b'], ['b', 'lb'], [], []], 'whose skills go on');
// what the class keeps: no `base_slots`, no action of the general replaced, levels by button, the steps' numbers are free ones
for (const m of [swap, mix({ b: ['lb', 'ab', 'bb'] }, 2, 'bb')]) {
  const t = writeMoveset(B, m, 3), doc = toml(t);
  ok(!/base_slots|route|slot_native/.test(t), 'the general\'s own code stays');
  ok(doc.state.every(s => g.free.includes(s.action) && s.phase.length === 1 && s.phase[0].attack === false && s.phase[0].on.every((o, i, l) => !!o.prev === (i < l.length - 1))), 'a step is an action number the general does not use');
  ok(doc.row.every(r => r.row === 0 || SKILLS.some(k => BUTTONS[k].row === r.row && JSON.stringify(g.lv[k]) === JSON.stringify(r.lv))), 'the levels of a button stay');
  ok(doc.row.every(r => r.entries.length <= 14 && r.entries.every(e => e[1] === 0)), 'the rows fit the game\'s');
  eq(doc.default_ally, 3, 'the partner beside the skills');
  eq(parseMoveset(t, B), { base: B, moves: readMoves(m, B), ally: 3 }, 'read back');
}
// read back, and refused when a single line differs
{ // the most there can be: every button with three skills, and an end of its own: numbers enough, and the file stays short
  const l = { b: ['bb', 'lb', 'ab'], bb: ['b', 'lb', 'ab'], lb: ['ab', 'bb', 'b'], ab: ['lb', 'b', 'bb'] };
  for (const b of Object.keys(MOVES).map(Number)) {
    const three = Object.fromEntries(SKILLS.map(k => [k, l[k].every((x, i) => mayLie(b, x, k, l[k].slice(0, i))) ? l[k] : [k]])), m = { skills: three, chain: 1, finish: canCombo(b) ? 'bb' : null }, t = writeMoveset(b, canCombo(b) ? m : { ...m, chain: MOVES[b].chain }, 29), doc = toml(t);
    ok(t.length < 4000 && doc.state.every(s => s.action > 0) && new Set(doc.state.map(s => s.action)).size === doc.state.length && parseMoveset(t, b), `${BASES[b].name}: everything mixed`);
    for (const k of SKILLS) for (const lost of [false, true]) if (three[k].length > 1) eq(play(b, t, k, 7, { lost }), [...three[k], ...three[k], three[k][0]].map(x => ({ action: MOVES[b].action[x], pack: BUTTONS[x].row })), `${BASES[b].name}: three skills on ${k}`);
  }
  eq(readMoves(mix({ b: ['lb', 'lb'], bb: ['bb', 'b', 'bb'] }), B), plainMoves(B), 'a skill twice on a button: not written');
}
const good = writeMoveset(B, mix({ b: ['lb', 'ab'] }, 4, 'bb'), 0), no = 14;   // 14: a general whose skills can't be mixed
for (const [what, t] of [['an action', good.replace('action = 58', 'action = 45')], ['a level', good.replace('lv = [0, 10, 0]', 'lv = [0, 0, 0]')], ['a line more', good + 'base_slots = "all"\n'], ['a key more', good.replace('pack = true', 'pack = true\nchain = 3')], ['another action before it', good.replace('prev = [18]', 'prev = [15]')],
  ['a wrong button', good.replace('0x4000', '0x8000')], ['no steps', good.slice(0, good.indexOf('[[state]]'))], ['a partner there isn\'t', good.replace('default_ally = 0', 'default_ally = 88')], ['a comment', good.replace('# jurus', '# jurus!')], ['another file', '[[state]]\naction = 0\n']]) eq(parseMoveset(t, B), null, `refused: ${what}`);
eq(parseMoveset(good, 5), null, 'refused: written for another general');
eq(parseMoveset('# Date Masamune\ndefault_ally = 0\n', 5), { base: 5, moves: readMoves(null, 5), ally: 0 }, 'only a partner, any general');
// odd choices: what can't be written is the general's own again
eq(readMoves({ skills: { b: ['zab'], bb: [], lb: ['b', 'b', 'b', 'b'], ab: 'b' }, chain: 99, finish: 'x' }, B), plainMoves(B), 'an odd choice is put right');
eq(BASES.map((b, i) => i).filter(b => !canMix(b)), [6, 8, 12, 14, 15], 'four generals change their rows themselves, one doesn\'t use hers');
eq(readMoves(mix({ b: ['bb'] }), no), plainMoves(no), 'a general without mixing');
eq(writeMoveset(no, mix({ b: ['bb'] })), null, 'nothing is written for him');
eq(movesInWords(mix({ b: ['lb', 'ab'] }, 4, 'bb'), B), ['b: lb then ab', 'square: 4 blows then bb'], 'in words');
ok(MOST === 3 && Object.values(MOVES).every(m => m.free.length === (Object.values(m.more || {}).flat().some(e => !e[2]) ? 7 : 5) && new Set(m.free).size === m.free.length && m.free.every(a => a < 59 && !(a >= 45 && a <= 50) && !Object.values(m.action).includes(a) && a >= 11)), 'the free numbers are allowed ones');

const root = process.argv.includes('--game') ? process.argv[process.argv.indexOf('--game') + 1] : null;
if (root) {
  // the table against the game's own command rows (the program's table of 30 pointers at 0x808AB848, rows of 0x4C bytes)
  const dol = readFileSync(path.join(root, '..', 'sys', 'main.dol')), w = o => dol.readUInt32BE(o);
  const off = a => { for (let i = 0; i < 18; i++) { const at = w(0x48 + 4 * i), n = w(0x90 + 4 * i); if (n && a >= at && a < at + n) return w(4 * i) + a - at; } throw new Error('not in main.dol: ' + a.toString(16)); };
  const word = a => w(off(a)), int = a => word(a) | 0;
  const rowsOf = b => { const f = word(0x808AB848 + 4 * b), t = ((word(f) & 0xffff) * 65536 + (((word(f + 4) & 0xffff) ^ 0x8000) - 0x8000)) >>> 0;
    return [0, 1, 2, 3, 4].map(r => { const a = t + 0x4C * r, e = []; for (let k = 0; k < 15; k++) { const x = word(a + 0x10 + 4 * k); if (x >>> 24 === 0xff) break; e.push([x >>> 24, (x >> 16) & 255, x & 0xffff]); } return { cond: int(a), lv: [4, 8, 12].map(o => int(a + o)), e }; }); };
  for (const [b, g] of Object.entries(MOVES)) {
    const R = rowsOf(+b), want = [{ cond: g.square || 0, lv: [0, 0, 0], e: Array.from({ length: g.chain }, (_, i) => [i, 0, 8]) },
      ...SKILLS.map(k => ({ cond: -1, lv: g.lv[k], e: [[g.action[k], 0, BUTTONS[k].cmd], ...((g.more || {})[k] || []).map(([a, l, c]) => [a, l, c || BUTTONS[k].cmd])] }))];
    if (+b === 23) R[0].e.length = 8;                                   // his row holds the three blows of his other stance too
    eq(R, want, `${BASES[b].name}: the numbers are the game's`);
    ok(g.free.every(a => !R.some(r => r.e.some(e => e[0] === a))), `${BASES[b].name}: the empty numbers are in no row`);
  }
  const { MapGame } = await import('../../docs/modstudio/js/game.js'), { newDraft, buildCharacter, checkBuilt, COLOUR, readDraft } = await import('../../docs/modstudio/js/charcore.js');
  const { verifyPackage } = await import('../../docs/modstudio/js/verify.js'), { pixelText, warrior } = await import('./pixelart.mjs'), { readPackage } = await import('../../docs/modstudio/js/sb3umod.js');
  const at = p => path.join(root, ...p.split('/')), paths = ['rom/player/pl023', 'rom/jpn/result', 'rom/jpn/id', 'rom/jpn/pause', 'rom/jpn/common/pl_face', 'rom/quest/id'].flatMap(p => (existsSync(at('nativeWii/' + p)) ? readdirSync(at('nativeWii/' + p)).filter(f => f.endsWith('.arc')).map(f => `nativeWii/${p}/${f}`) : []));
  const game = new MapGame(async p => (existsSync(at(p)) && statSync(at(p)).isFile() ? new Uint8Array(readFileSync(at(p))) : null), paths);
  const d = Object.assign(newDraft('mv', B), { name: 'Uji Jurus', author: 'Uji', modId: 'uji-jurus', charId: 'uji', source: 'uji', mine: true, ally: 0, moves: mix({ b: ['lb', 'ab'] }, 4, 'bb') });
  d.colours.body = { ...COLOUR, on: true, hue: 190, sat: 1.1, val: 2 };
  d.art.cg = warrior([60, 120, 130], [200, 180, 80]);
  const r = await buildCharacter(game, d, { text: pixelText });
  ok(r.changed.includes('moveset.toml'), 'the package names the skills as changed');
  const pkg = await readPackage(r.bytes), f = pkg.manifest.files.find(x => x.path.endsWith('/moveset.toml'));
  eq(new TextDecoder().decode(pkg.files[f.payload || f.add]) === good, true, 'the package holds the file');
  ok(r.notes.some(x => x.code === 'MOVES_LEVEL') && r.notes.some(x => x.code === 'MOVES_LIST'), 'the notes say what stays');
  const v = await verifyPackage(r.bytes, game);
  eq(v.findings.filter(x => x.level !== 'info').map(x => x.code), [], 'the studio\'s check has read every line');
  eq(readDraft(JSON.parse(JSON.stringify({ ...d, art: {} }))).moves, d.moves, 'a kept draft brings the skills back');
}
console.log(`${n - bad}/${n} right`); process.exit(bad ? 1 : 0);
