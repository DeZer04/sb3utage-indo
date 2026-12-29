// A change follows to the open mod's other files that held the same thing (skillmodels.js follow), and never between a character of the game and an
// extra one, or between two extra ones: node tools/modstudio/test_follow.mjs
import assert from 'node:assert';
import { follow } from '../../docs/modstudio/js/skillmodels.js';
import { Arc, Member, TYPES } from '../../docs/modstudio/js/arc.js';

const arc = (...m) => Object.assign(Object.create(Arc.prototype), { members: m.map(([name, type, ...b]) => new Member(name, type, 2, { data: new Uint8Array(b) })) });
const P = ['nativeWii/rom/player/pl000/pl000.arc', 'nativeWii/rom/enemy/m000.arc', 'nativeWii/rom/player/pl000/pl000_wep00.arc', 'nativeWii/roster/azai/azai/rom/player/pl016/pl016.arc',
  'nativeWii/roster/azai/azai/rom/player/pl016/pl016_model.arc', 'nativeWii/roster/azai/lain/rom/player/pl016/pl016.arc', 'nativeWii/roster/hanbei/azai/rom/player/pl016/pl016.arc'];
const change = (at, own = {}) => {
  const S = { edits: new Map(P.map((p, i) => [p, arc(['m', TYPES.RMD, own[i] || 7, 1], ['t', TYPES.TEX, 5])])), notes: new Map() };
  const was = arc(['m', TYPES.RMD, 7, 1], ['t', TYPES.TEX, 5]), a = S.edits.get(P[at]);
  a.members[0].setData(new Uint8Array([9, 9]));
  a.members.push(new Member('baru', TYPES.TEX, 2, { data: new Uint8Array([4]) }));
  return { S, to: [...follow(S, P[at], was, 'ganti')].map(p => P.indexOf(p)).sort() };
};
assert.deepEqual(change(0).to, [1, 2]);
assert.deepEqual(change(0, { 1: 8 }).to, [2]);                                  // that one was changed on its own
assert.deepEqual(change(3).to, [4]);
assert.deepEqual(change(5).to, []);
const { S } = change(0);
assert.deepEqual(P.map(p => S.edits.get(p).members.length), [3, 3, 3, 2, 2, 2, 2]);   // the new picture came along
assert.equal(S.notes.get(P[1]).get('m:' + TYPES.RMD), 'ganti');
console.log('test_follow: ok');
