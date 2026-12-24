// Runs the verifier's member and ARC rules (docs/modstudio/js/verify.js) over the original disc: a rule that finds
// something in the game's own files is wrong. Works in slices, so one run stays short; run it again to go on.
//   node tools/modstudio/calibrate_verify.mjs GAME_FILES_DIR STATE.json [--part I/N] [--seconds 50] [--show CODE]
// GAME_FILES_DIR holds nativeWii/. STATE.json keeps the position, the counts and the first examples of every finding.
import { readFileSync, writeFileSync, existsSync, readdirSync } from 'node:fs';
import { createHash } from 'node:crypto';
import path from 'node:path';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { checkMember, checkArc, typeName } from '../../docs/modstudio/js/verify.js';

const [root, stateFile, ...rest] = process.argv.slice(2);
if (!root || !stateFile) { console.error('node calibrate_verify.mjs GAME_FILES_DIR STATE.json [--part I/N] [--seconds 50]'); process.exit(2); }
const opt = k => { const i = rest.indexOf('--' + k); return i >= 0 ? rest[i + 1] : null; };
const [part, parts] = (opt('part') || '1/1').split('/').map(Number), seconds = +(opt('seconds') || 50);
let st = existsSync(stateFile) ? JSON.parse(readFileSync(stateFile, 'utf8')) : null;
if (!st) {
  const list = [], walk = (dir, pre) => { for (const e of readdirSync(path.join(root, dir), { withFileTypes: true })) { if (e.isDirectory()) { if (!/^(sound|movie)$/.test(e.name)) walk(dir + '/' + e.name); } else if (/\.arc$/i.test(e.name)) list.push(dir + '/' + e.name); } };
  walk('nativeWii');
  st = { arcs: list.sort().filter((_, i) => i % parts === part - 1), at: 0, seen: {}, members: {}, unique: {}, unread: {}, found: {}, slow: [] };
}
const show = opt('show');
if (show) { console.log(JSON.stringify(st.found[show], null, 1)); process.exit(0); }
const t0 = Date.now(), shared = new Set(Arc.parse(new Uint8Array(readFileSync(path.join(root, 'nativeWii/rom/battle.arc')))).members.map(m => m.name));
while (st.at < st.arcs.length && Date.now() - t0 < seconds * 1000) {
  const p = st.arcs[st.at++], where = p.replace('nativeWii/rom/', '');
  const put = m => (level, code, text, w) => {
    const f = st.found[level + ' ' + code] || (st.found[level + ' ' + code] = { n: 0, ex: [] });
    f.n++; if (f.ex.length < 12) f.ex.push(`${where} ${w || m}: ${text}`);
  };
  let arc;
  try { arc = Arc.parse(new Uint8Array(readFileSync(path.join(root, p)))); } catch (e) { put('')('crash', 'ARC', e.message); continue; }
  const info = new Map();
  for (const m of arc.members) {
    const t = typeName(m.type);
    st.members[t] = (st.members[t] || 0) + 1;
    let d;
    try { d = m.data; } catch (e) { put(m.name)('crash', 'ARC', e.message); continue; }
    const h = createHash('sha1').update(d).digest('hex').slice(0, 14) + t;
    if (h in st.seen) { if (m.type === TYPES.RMD) info.set(m.key, { info: { texPaths: st.seen[h] } }); continue; }
    const a = Date.now(), r = checkMember(m.type, d, null, (l, c, x) => { if (c !== 'TAK_DIPERIKSA') put(m.name)(l, c, x); });
    if (Date.now() - a > 1500) st.slow.push(`${where} ${m.name} ${t} ${d.length} B ${Date.now() - a} ms`);
    st.seen[h] = m.type === TYPES.RMD && r.info ? r.info.texPaths : 1;
    st.unique[t] = (st.unique[t] || 0) + 1;
    if (!r.read) st.unread[t] = (st.unread[t] || 0) + 1;
    info.set(m.key, r);
  }
  // without an original to compare: the game's models often take textures from another ARC, so that rule only runs on mods
  checkArc(arc, null, info, 0, (l, c, x, w) => { if (c !== 'TEKSTUR_HILANG') put('')(l, c, x, w); }, shared);
}
writeFileSync(stateFile, JSON.stringify(st));
const sum = o => Object.values(o).reduce((a, b) => a + b, 0);
console.log(`part ${part}/${parts}: ${st.at}/${st.arcs.length} ARC, ${sum(st.members)} members, ${sum(st.unique)} different, ${sum(st.unread)} without a reader (${((Date.now() - t0) / 1000).toFixed(0)} s)`);
for (const [k, f] of Object.entries(st.found).sort()) console.log(`  ${k}: ${f.n}\n      ${f.ex.slice(0, 3).map(s => s.slice(0, 230)).join('\n      ')}`);
if (st.slow.length) console.log('  slow: ' + st.slow.slice(-3).join(' | '));
process.exit(st.at < st.arcs.length ? 3 : 0);
