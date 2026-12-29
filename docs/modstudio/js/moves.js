// The moves of a made character ("Jurus"): which of the general's own skills lies on which button, a second and third skill
// when the button is pressed again, how long the square combo is and which skill ends it. No DOM. It comes out as the
// character's moveset.toml, which holds numbers only, no data of the game.
//
// How it works in the engine (runtime/src/hle/utage_roster.cpp of 1.0.9):
//  - Without `base_slots` the general's own code runs for every action the file has no [[state]] for: a skill keeps its hits,
//    motions, effects, voice and levels.
//  - A skill's motions lie in a pack of their own, and the game takes the pack of the BUTTON that was pressed. So a skill can't
//    simply be put on another button's row. A step in between does it: a small [[state]] on an action number the general doesn't
//    use, which goes on to the skill one frame later with `pack = true` (PackForAction: the pack of the first row in this file
//    that starts with the skill's action).
//  - Pressed again: the game keeps the place in a button's row only until an event in the skill's motion clears it (group 0, bit
//    12: 0x804B36A4), and in about half of the skills that comes before the next press is taken [seen: the first skill came again
//    and again]. So a button with more than one skill has a one-step row, and the step looks at the action before it
//    (`prev`): after the first skill it goes on to the second, after anything else it starts with the first.
//  - So every skill's own row is written first, the character's rows after them. The game gets the last row of a button
//    (InstallRows), the pack is found in the first one. The levels stay the button's own: the general's code asks by button.
import { BASES } from './roster.js';

/** the buttons of the four skills, by the game's own short names: the row and the tree button have the same number */
export const BUTTONS = {
  b: { row: 1, cmd: 0x10, name: '\u25B3' },
  bb: { row: 2, cmd: 0x4000, name: 'L1 + \u25B3' },
  lb: { row: 3, cmd: 0x800, name: 'Stik + \u25B3' },
  ab: { row: 4, cmd: 0x200, name: '\u25A1 + \u25B3' },
};
export const SKILLS = Object.keys(BUTTONS);
/**
 * What the general's class has, read from the disc's own command rows: the action and the levels of each skill, how many square
 * blows his normal stance has, action numbers his class leaves empty, `more` = the steps that follow a skill in its row
 * ([action, level of the skill it needs, command]: 8 = \u25A1 pressed after it, 0 = the skill's own button pressed again), `square` = the
 * square row's own condition where it isn't 0, `stay` = skills that can only lie alone on their own button: 3's \u25B3 is a charge, and
 * when the button is let go his class goes on with the second step of the \u25B3 row by itself (0x80369A34), whatever lies there [seen:
 * from another button the blow at the end was another skill], `combo: false` = the square combo stays the general's: 17 and 29 put a
 * row of their own there while they fight (0x80421248, 0x8048EA9C) [seen: an own one was gone]. Five are missing. The class of four changes the skills' rows itself while he
 * fights and would undo a mix: 6 (his \u25A1 on the stick), 8, 14 and 15 (their stances). 12 keeps \u25B3, L1 + \u25B3 and the stick + \u25B3 from
 * the rows (0x803D44FC): her shadows do those skills while she walks on [seen: two mixed buttons did nothing, the third left her standing].
 */
export const MOVES = {
  0: { chain: 8, action: { b: 23, bb: 31, lb: 20, ab: 30 }, lv: { b: [0, 0, 0], bb: [10, 25, 35], lb: [0, 0, 0], ab: [5, 0, 0] }, free: [58, 57, 56, 55, 54], more: { b: [[24, 2, 0x8], [25, 2, 0x8], [26, 2, 0x8], [27, 2, 0x8], [28, 2, 0x8]] } },
  1: { chain: 8, action: { b: 26, bb: 15, lb: 14, ab: 16 }, lv: { b: [0, 0, 0], bb: [10, 0, 0], lb: [0, 0, 0], ab: [5, 25, 0] }, free: [58, 57, 56, 55, 54], square: -1 },
  2: { chain: 8, action: { b: 11, bb: 12, lb: 10, ab: 13 }, lv: { b: [0, 0, 0], bb: [15, 0, 0], lb: [0, 0, 0], ab: [5, 25, 50] }, free: [58, 57, 56, 55, 54] },
  3: { chain: 8, action: { b: 24, bb: 21, lb: 22, ab: 20 }, lv: { b: [0, 25, 55], bb: [15, 30, 45], lb: [0, 0, 0], ab: [5, 20, 35] }, free: [58, 57, 56, 55, 54, 53, 52], more: { b: [[28, 0, 0]], lb: [[23, 0, 0x8]] }, stay: ['b'] },
  4: { chain: 8, action: { b: 10, bb: 12, lb: 11, ab: 13 }, lv: { b: [0, 10, 45], bb: [15, 40, 55], lb: [0, 25, 45], ab: [5, 30, 55] }, free: [58, 57, 56, 55, 54], square: -1 },
  5: { chain: 8, action: { b: 20, bb: 23, lb: 21, ab: 22 }, lv: { b: [0, 0, 0], bb: [10, 25, 40], lb: [0, 0, 0], ab: [5, 0, 0] }, free: [58, 57, 56, 55, 54] },
  7: { chain: 6, action: { b: 20, bb: 23, lb: 21, ab: 22 }, lv: { b: [0, 0, 0], bb: [10, 0, 0], lb: [0, 0, 0], ab: [5, 0, 0] }, free: [58, 57, 56, 55, 54] },
  9: { chain: 8, action: { b: 21, bb: 20, lb: 13, ab: 14 }, lv: { b: [0, 15, 25], bb: [10, 0, 0], lb: [0, 0, 0], ab: [5, 30, 40] }, free: [58, 57, 56, 55, 54, 53, 52], more: { b: [[22, 2, 0], [23, 3, 0]] } },
  10: { chain: 8, action: { b: 21, bb: 22, lb: 20, ab: 23 }, lv: { b: [0, 0, 0], bb: [10, 0, 0], lb: [0, 0, 0], ab: [5, 0, 0] }, free: [58, 57, 56, 55, 54] },
  11: { chain: 8, action: { b: 25, bb: 26, lb: 20, ab: 27 }, lv: { b: [0, 0, 0], bb: [10, 0, 0], lb: [0, 0, 0], ab: [5, 0, 0] }, free: [58, 57, 56, 55, 54], more: { lb: [[21, 0, 0x8], [22, 0, 0x8], [23, 0, 0x8]] } },
  13: { chain: 8, action: { b: 11, bb: 21, lb: 10, ab: 20 }, lv: { b: [0, 15, 35], bb: [10, 0, 0], lb: [0, 0, 0], ab: [5, 25, 45] }, free: [58, 57, 56, 55, 54] },
  16: { chain: 8, action: { b: 10, bb: 25, lb: 15, ab: 30 }, lv: { b: [0, 0, 0], bb: [10, 0, 0], lb: [0, 0, 0], ab: [5, 0, 0] }, free: [58, 57, 56, 55, 54] },
  17: { chain: 6, combo: false, action: { b: 20, bb: 27, lb: 22, ab: 25 }, lv: { b: [0, 0, 0], bb: [10, 0, 0], lb: [0, 0, 0], ab: [5, 15, 30] }, free: [58, 57, 56, 44, 43] },
  18: { chain: 8, action: { b: 27, bb: 20, lb: 22, ab: 25 }, lv: { b: [0, 0, 0], bb: [10, 0, 0], lb: [0, 0, 0], ab: [5, 25, 40] }, free: [58, 57, 56, 55, 54] },
  19: { chain: 8, action: { b: 25, bb: 15, lb: 20, ab: 23 }, lv: { b: [0, 15, 35], bb: [10, 25, 60], lb: [0, 0, 0], ab: [5, 0, 0] }, free: [58, 57, 56, 55, 54] },
  20: { chain: 8, action: { b: 35, bb: 20, lb: 25, ab: 30 }, lv: { b: [0, 15, 40], bb: [10, 30, 45], lb: [0, 25, 55], ab: [5, 0, 0] }, free: [58, 57, 56, 55, 54, 53, 52], more: { lb: [[26, 2, 0], [27, 3, 0]] } },
  21: { chain: 8, action: { b: 15, bb: 27, lb: 20, ab: 25 }, lv: { b: [0, 15, 40], bb: [10, 35, 60], lb: [0, 25, 50], ab: [5, 30, 55] }, free: [58, 57, 56, 55, 54] },
  22: { chain: 8, action: { b: 20, bb: 22, lb: 25, ab: 28 }, lv: { b: [0, 0, 0], bb: [10, 0, 0], lb: [0, 15, 35], ab: [5, 25, 45] }, free: [58, 57, 56, 55, 54], more: { lb: [[26, 2, 0x8], [27, 3, 0x8]] } },
  23: { chain: 8, action: { b: 15, bb: 30, lb: 18, ab: 20 }, lv: { b: [0, 10, 0], bb: [10, 25, 0], lb: [0, 5, 0], ab: [5, 15, 0] }, free: [58, 57, 56, 55, 54] },
  24: { chain: 8, action: { b: 20, bb: 35, lb: 25, ab: 30 }, lv: { b: [0, 5, 35], bb: [10, 15, 40], lb: [0, 20, 30], ab: [5, 10, 50] }, free: [58, 57, 56, 55, 54, 53, 52], more: { lb: [[26, 2, 0], [27, 3, 0]] } },
  25: { chain: 8, action: { b: 22, bb: 20, lb: 25, ab: 30 }, lv: { b: [0, 0, 0], bb: [10, 35, 55], lb: [0, 15, 0], ab: [5, 30, 50] }, free: [58, 57, 56, 55, 54] },
  26: { chain: 6, action: { b: 20, bb: 35, lb: 25, ab: 30 }, lv: { b: [0, 15, 40], bb: [10, 25, 35], lb: [0, 0, 0], ab: [5, 0, 0] }, free: [58, 57, 56, 55, 54, 53, 52], more: { lb: [[26, 0, 0], [27, 0, 0]] } },
  27: { chain: 8, action: { b: 20, bb: 27, lb: 22, ab: 25 }, lv: { b: [0, 25, 0], bb: [10, 40, 0], lb: [0, 30, 0], ab: [5, 35, 0] }, free: [58, 57, 56, 55, 54] },
  28: { chain: 8, action: { b: 20, bb: 27, lb: 22, ab: 25 }, lv: { b: [0, 15, 0], bb: [10, 0, 0], lb: [0, 0, 0], ab: [5, 25, 40] }, free: [58, 57, 56, 55, 54] },
  29: { chain: 6, combo: false, action: { b: 20, bb: 27, lb: 22, ab: 25 }, lv: { b: [0, 0, 0], bb: [10, 0, 0], lb: [0, 25, 45], ab: [5, 0, 0] }, free: [58, 57, 56, 55, 54] },
};
export const MOST = 3;                             // skills one after the other on one button
export const canMix = base => !!MOVES[base];
/** can the square combo have another length and end? */
export const canCombo = base => canMix(base) && MOVES[base].combo !== false;
/** may skill x lie on button k after the skills `before` (k null: at the end of the square combo)? Each comes once: pressing on starts the row again */
export const mayLie = (base, x, k, before = []) => { const s = (MOVES[base] && MOVES[base].stay) || []; return !before.includes(x) && !before.some(y => s.includes(y)) && (!s.includes(x) || (x === k && !before.length)); };
/** what can be chosen for button k (null: the end of the square combo) with the skills `list` on it: one list for each press, the next empty one included */
export const offers = (base, k, list = []) => {
  const n = k ? Math.min(MOST, list.length + 1) : 1;
  return Array.from({ length: n }, (_, i) => SKILLS.filter(x => mayLie(base, x, k, list.slice(0, i)))).filter(l => l.length);
};
/** the general's own moves: nothing is mixed */
export const plainMoves = base => ({ skills: Object.fromEntries(SKILLS.map(k => [k, [k]])), chain: MOVES[base] ? MOVES[base].chain : 0, finish: null });
/** a stored or typed choice -> a whole one that can be written; what can't be is the general's own again */
export function readMoves(m, base) {
  const p = plainMoves(base), g = MOVES[base], o = m && typeof m === 'object' ? m : {}, s = o.skills || {};
  if (!g) return p;
  for (const k of SKILLS) if (Array.isArray(s[k]) && s[k].length >= 1 && s[k].length <= MOST && s[k].every((x, i) => SKILLS.includes(x) && mayLie(base, x, k, s[k].slice(0, i)))) p.skills[k] = [...s[k]];
  if (g.combo === false) return p;
  if (Number.isInteger(o.chain) && o.chain >= 1 && o.chain <= g.chain) p.chain = o.chain;
  if (SKILLS.includes(o.finish) && mayLie(base, o.finish, null)) p.finish = o.finish;
  return p;
}
export const samePlain = (m, base) => JSON.stringify(readMoves(m, base)) === JSON.stringify(plainMoves(base));

const hex = n => '0x' + n.toString(16).toUpperCase();
// entries: [action, level of the skill it needs, command]. cond: only the square row's is written, a skill's is the engine's own -1
const row = (n, lv, entries, cond = 0) => `[[row]]\nrow = ${n}\nbutton = ${n}\n${n ? '' : `cond = ${cond}\n`}lv = [${lv.join(', ')}]\nentries = [${entries.map(([a, l, c]) => `[${a}, ${l}, ${hex(c)}]`).join(', ')}]\n`;
// how far a button's skill can be learned (1 to 3): a step after a skill may not ask for more on its new button, or it never comes
const most = ([a, b, c]) => (c >= a && c >= b ? 3 : b >= a ? 2 : 1);
const moreOf = (g, k, on) => ((g.more && g.more[k]) || []).map(([a, l, c]) => [a, Math.min(l, most(g.lv[on])), c || BUTTONS[on].cmd]);   // on: the button it lies on
/** the skills that go on when \u25A1 or their button is pressed after them, as long as they lie alone on a button */
export const goesOn = base => (MOVES[base] && MOVES[base].more ? Object.keys(MOVES[base].more) : []);
/** the character's moveset.toml, or null when there is nothing to say (the game then plays the general as he is) */
export function writeMoveset(base, moves, ally = -1) {
  const out = [], g = MOVES[base], m = readMoves(moves, base);
  if (ally >= 0) out.push(`# ${BASES[ally].name}\ndefault_ally = ${ally}\n`);
  if (g && !samePlain(m, base)) {
    // a step: name -> its action number and where it goes on to ([the action before it, or null = whatever it was], the next action)
    const steps = new Map(), to = (name, ways) => { if (!steps.has(name)) steps.set(name, { action: g.free[steps.size], ways }); return steps.get(name).action; };
    const step = (k, a = g.action[k]) => to(k, [[null, a]]), again = l => to(l.join(' '), [...l.slice(1).map((x, i) => [g.action[l[i]], g.action[x]]), [null, g.action[l[0]]]]);
    const rows = [], packs = [];
    // what follows skill x on button k. Pressing k would take k's motions, so a follow-up of k's own press needs a step too, and
    // a row that starts with it, to find its motions by (that row lies before x's own one, so the game never gets it)
    const after = (x, k) => moreOf(g, x, k).map(([a, l, c], i) => {
      if (x === k || c === 8) return [a, l, c];
      const n = `${x}${i + 2}`;
      if (!steps.has(n)) packs.push(row(BUTTONS[x].row, g.lv[x], [[a, 0, BUTTONS[x].cmd]]));
      return [step(n, a), l, c];
    });
    // a skill alone on another button brings along what follows it on \u25A1 or its own button
    for (const k of SKILLS) {
      const l = m.skills[k];
      if (l.length === 1 && l[0] === k) continue;
      rows.push(row(BUTTONS[k].row, g.lv[k], l.length > 1 ? [[again(l), 0, BUTTONS[k].cmd]] : [[step(l[0]), 0, BUTTONS[k].cmd], ...after(l[0], k)]));
    }
    if (m.chain !== g.chain || m.finish) {
      const blows = Array.from({ length: m.chain }, (_, i) => [i, 0, 8]);
      if (m.finish) blows.push([step(m.finish), 0, 8]);
      rows.push(row(0, [0, 0, 0], blows, g.square || 0));
    }
    out.push(`# ${BASES[base].name}\n` + [...packs, ...SKILLS.map(k => row(BUTTONS[k].row, g.lv[k], [[g.action[k], 0, BUTTONS[k].cmd], ...moreOf(g, k, k)]))].join('\n'));
    out.push('# jurus\n' + rows.join('\n'));
    for (const [k, s] of steps) out.push(`[[state]]\naction = ${s.action}\nname = "${k}"\n[[state.phase]]\nmotion = [0, 0]\nattack = false\n` +
      s.ways.map(([was, a]) => `[[state.phase.on]]\nwhen = "frame"\n${was === null ? '' : `prev = [${was}]\n`}action = ${a}\npack = true\n`).join(''));
  }
  return out.length ? out.join('\n') : null;
}

/**
 * A moveset.toml of this page, read back: {base, moves, ally}. Null when anything in it is not what writeMoveset writes, so the
 * check pages may call a file right only when every line of it is known. base: the general the character is made from.
 */
export function parseMoveset(text, base) {
  if (typeof text !== 'string' || text.length > 4000) return null;
  const ally = /(?:^|\n)default_ally = (\d{1,3})\n/.exec(text), a = ally ? +ally[1] : -1, g = MOVES[base];
  if (a > 29) return null;
  const tries = [plainMoves(base)];
  if (g && text.includes('[[row]]')) {
    const of = new Map(SKILLS.map(k => [g.action[k], [k]])), m = plainMoves(base);
    for (const s of text.matchAll(/\[\[state\]\]\naction = (\d+)\nname = "([\w ]+)"\n/g)) if (s[2].split(' ').every(x => SKILLS.includes(x))) of.set(+s[1], s[2].split(' '));
    const at = text.indexOf('# jurus\n');
    for (const r of (at < 0 ? '' : text.slice(at)).matchAll(/\[\[row\]\]\nrow = (\d)\n[^[]*lv = \[[^\]]*\]\nentries = \[(.*)\]\n/g)) {
      const acts = [...r[2].matchAll(/\[(\d+), \d+, 0x[0-9A-F]+\]/g)].map(x => +x[1]), k = SKILLS.find(x => BUTTONS[x].row === +r[1]);
      if (k) m.skills[k] = acts.filter(x => of.has(x)).flatMap(x => of.get(x));   // the steps after a skill are no skills
      else { m.finish = acts.length && of.has(acts[acts.length - 1]) ? of.get(acts[acts.length - 1])[0] : null; m.chain = acts.length - (m.finish ? 1 : 0); }
    }
    tries.push(m);
  }
  for (const m of tries) if (writeMoveset(base, m, a) === text) return { base, moves: readMoves(m, base), ally: a };
  return null;
}
/** the choice in words, for the tools: ["L1 + tri: ab, then b", ..] */
export function movesInWords(m, base) {
  const p = readMoves(m, base), g = MOVES[base], out = [];
  for (const k of SKILLS) if (p.skills[k].length > 1 || p.skills[k][0] !== k) out.push(`${k}: ${p.skills[k].join(' then ')}`);
  if (g && (p.chain !== g.chain || p.finish)) out.push(`square: ${p.chain} blows${p.finish ? ' then ' + p.finish : ''}`);
  return out;
}
