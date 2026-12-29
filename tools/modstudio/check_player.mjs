// The check of a character made by a player (the page "Buat Karakter"), before it is shared: one command, three answers.
//   node tools/modstudio/check_player.mjs [--game <extracted disc>/files] PKG.sb3umod [..] [--quick] [--json]
//   exit code 0 = right, 1 = a fault, 2 = something could not be checked. 2 never counts as right.
// --game: the original Japanese disc. Without it only the package itself is looked at, so the answer is a fault or "could not be
// checked". --quick leaves out the search of the whole disc for pieces of the game under another name (answer 2 then, too).
//
// What it asks (the gate's proposal for players' characters, its rules in brackets):
//   entry    only the words, files and sizes the page writes; one character; not one of the project's ids, no former_ids  (1)
//   studio   the studio's own check finds nothing above a note                                                          (2)
//   built    it can be installed; the general's skeleton bone by bone, effects only in other colours or from another
//            general of the player's disc, skills only as the page writes them, own pictures only under the maker's tag  (4)
//   game     no piece of the game under another name, looked for in the character's files and on the whole disc         (5)
//   shape    an own model or weapon is not mostly the game's own shape: may be used, not shared (owner's answer D11 b)  (6)
// It names the character's tags: the library must refuse a tag that another character already has.
// Not asked here: the library's checker (validate.py), memory in battle (heap_size.py), and how it looks in the game.
import { readFileSync, existsSync, readdirSync } from 'node:fs';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { sha1Hex } from '../../docs/modstudio/js/bin.js';
import { parseTex } from '../../docs/modstudio/js/tex.js';
import { parseRmd } from '../../docs/modstudio/js/rmd.js';
import { strFromU8 } from '../../docs/modstudio/vendor/fflate-0.8.2/fflate.esm.js';
import { readPackage, applyPackages, uiTag, nameTag, inLang } from '../../docs/modstudio/js/sb3umod.js';
import { checkCharacterArt } from '../../docs/modstudio/js/roster.js';
import { runVerify } from '../../docs/modstudio/js/verify-run.js';
import { checkBuilt, RULES } from '../../docs/modstudio/js/charcore.js';
import { parseMoveset } from '../../docs/modstudio/js/moves.js';
import { sharedWith, LIMITS } from '../../docs/modstudio/js/charmodel.js';
import { folderGame } from './verify_mod.mjs';

/** ids of the project's own characters: they go through the full gate */
const OURS = /^(azai|hanbei|katsuie|ashikaga)(-|_|$)/;
const TOP = new Set(['format', 'format_version', 'game', 'id', 'name', 'version', 'author', 'description', 'license', 'bases', 'app_min', 'characters', 'requires', 'conflicts', 'files']);
const CHAR = new Set(['id', 'base', 'costume', 'names', 'voice', 'unlock', 'group', 'own_names', 'stats', 'weapon_attack']);
const FILE = { arc: new Set(['path', 'kind', 'from', 'orig_size', 'members']), file: new Set(['path', 'kind', 'op', 'dst_size', 'dst_sha1', 'payload', 'lang']) };
/** the heaviest package the page can make holds two bodies' worth of pictures and seven weapons: about 6 MB; one file about 3 MB unpacked */
export const MOST = { package: 12 << 20, payload: 6 << 20, all: 40 << 20 };
const OWN_PICTURE = /_([0-9a-f]{6})\d+_BM$/, pl = b => 'pl' + String(b).padStart(3, '0');
const kb = n => Math.round(n / 1024).toLocaleString('en') + ' KB', few = (l, n = 4) => l.slice(0, n).join(', ') + (l.length > n ? `, and ${l.length - n} more` : '');

const shareOf = (parts, model) => sharedWith({ prims: parts.map(p => ({ pos: p.geometry.pos })), unit: 1 }, model);
/** the shapes somebody made or altered: not the general's parts that stayed where they are (the body under a hat, the scabbard) */
export function ownShapes(now, was) {
  const had = new Map(was.objects.map(o => [o.name, o]));
  return now.objects.filter(o => { const w = had.get(o.name); return !(w && shareOf([o], { objects: [w] }) >= 0.99); });
}

/** -> {result: 0 | 1 | 2, lines: [{rule, state: 'ok' | 'fault' | 'open', text}], tags, id} */
export async function checkPlayer(bytes, game, { quick = false, discArcs = null, log = () => {} } = {}) {
  const lines = [], add = (rule, state, text) => lines.push({ rule, state, text }), fault = (r, t) => add(r, 'fault', t), open = (r, t) => add(r, 'open', t);
  const out = tags => { const has = s => lines.some(l => l.state === s); return { result: has('fault') ? 1 : has('open') ? 2 : 0, lines, tags: tags || null, id: pkg ? pkg.manifest.id : '' }; };
  let pkg = null;
  if (bytes.length > MOST.package) { fault('entry', `the package has ${kb(bytes.length)}, at most ${kb(MOST.package)}`); return out(); }
  try { pkg = await readPackage(bytes); } catch (e) { fault('entry', e.message); return out(); }
  const m = pkg.manifest, faults = () => lines.filter(l => l.state === 'fault').length;

  // ---- the entry: everything here can be said without the game
  for (const k of Object.keys(m)) if (!TOP.has(k)) fault('entry', k === 'former_ids' ? '"former_ids" would claim another character\'s save record' : `mod.json: "${k}" is not from the page`);
  if (OURS.test(m.id)) fault('entry', `"${m.id}" is one of the project's own characters: the full gate is for it`);
  if ((m.requires || []).length || (m.conflicts || []).length) fault('entry', 'a character of the page needs no other mod and shuts none out');
  const ch = (m.characters || [])[0];
  if (!ch || m.characters.length !== 1) { fault('entry', `${(m.characters || []).length} characters, the page makes one`); return out(); }
  for (const k of Object.keys(ch)) if (!CHAR.has(k)) fault('entry', `the character's entry: "${k}" is not from the page`);
  if (!Number.isInteger(ch.base) || ch.base < 0 || ch.base > 29) { fault('entry', `base ${ch.base}`); return out(); }
  if (ch.unlock !== 'always' || ch.group !== 'mod' || (ch.voice || 'base') !== 'base') fault('entry', `unlock ${ch.unlock}, group ${ch.group}, voice ${ch.voice}: not as the page writes them`);
  if (ch.own_names !== true) fault('entry', 'without "own_names" the character lies over the general\'s own files');
  const copies = (m.files || []).some(f => (f.members || []).some(o => o.copy)), dir = `nativeWii/roster/${m.id}/${ch.id}/`, P = pl(ch.base), body = `rom/player/${P}/${P}`;
  if (m.format_version !== (copies ? 5 : 2)) fault('entry', `format ${m.format_version}, wanted ${copies ? 5 : 2}`);
  if (!/^\d+(\.\d+){1,3}$/.test(String(m.app_min || ''))) fault('entry', 'no "app_min"');
  if (/\btest|\btes\b|TODO|never publish/i.test(`${m.name} ${m.description}`)) add('entry', 'ok', 'note: a word like "test" stands in the name or the text; look at it');
  const tag = await uiTag(m.id, ch.id), tags = { name: ch.own_names ? await nameTag(m.id, ch.id) : null, picture: tag, record: `${m.id}/${ch.id}` };
  const used = new Set(['mod.json', 'preview.jpg']), suffix = new RegExp(`^${body}_(model|ev_face|ev_hand|wep0[0-6])(_2p)?\\.arc$`), def = body + '_def.arc';
  for (const f of m.files) {
    const rel = f.path.startsWith(dir) ? f.path.slice(dir.length) : null, plain = ['ui.arc', 'portrait.arc', 'moveset.toml'].includes(rel);
    if (rel === null || !(plain || suffix.test(rel) || rel === def)) { fault('entry', `${f.path}: the page doesn't write this file`); continue; }
    if (f.kind !== (plain ? 'file' : 'arc') || (plain ? f.op !== 'add' : f.from !== 'nativeWii/' + rel)) { fault('entry', `${rel}: not made as the page does`); continue; }
    for (const k of Object.keys(f)) if (!(FILE[f.kind].has(k) && (k !== 'lang' || rel === 'portrait.arc'))) fault('entry', `${rel}: "${k}" is not from the page`);
    if (f.lang && Object.keys(f.lang).join() !== 'ja') fault('entry', `${rel}: a list for ${Object.keys(f.lang).join(', ')}; the page writes one for ja only`);
    for (const o of [...(f.members || [f]), ...Object.values(f.lang || {})]) {
      if (o.payload) { used.add(o.payload); if ((pkg.files[o.payload] || []).length > MOST.payload || o.dst_size > MOST.payload) fault('entry', `${rel}: a piece of ${kb(o.dst_size)}, at most ${kb(MOST.payload)}`); }
      if (o.copy && (rel !== def || !/^nativeWii\/rom\/player\/(pl0[0-2]\d)\/\1_def\.arc$/.test(o.copy.path))) fault('entry', `${rel}: ${o.member} comes from ${o.copy.path}; only effects of another general may`);
      if (o.op === 'patch' && o.src_sha1 === o.dst_sha1) fault('entry', `${rel}: ${o.member} is as in the game; the library refuses a piece that changes nothing`);
      if (o.op === 'remove') fault('entry', `${rel}: takes ${o.member} away`);
      if (o.op === 'replace') fault('entry', `${rel}: ${o.member} as a whole instead of a difference`);
      if (o.op === 'add' && !o.copy && f.kind === 'arc') {
        const t = OWN_PICTURE.exec(o.member);
        if (o.type !== '241f5deb' || !t) fault('entry', `${rel}: a new piece ${o.member} (${o.type}); only own pictures are new`);
        else if (t[1] !== tag.slice(0, 6)) fault('entry', `${rel}: ${o.member} doesn't bear this character's tag ${tag.slice(0, 6)}`);
        else try { const x = parseTex(pkg.files[o.payload]), side = /_wep/.test(rel) ? LIMITS.weapon.side : LIMITS.model.side; if (Math.max(x.width, x.height) > side) fault('entry', `${rel}: a picture of ${x.width} x ${x.height}, at most ${side}`); } catch (e) { fault('entry', `${rel}: ${o.member}: ${e.message}`); }
      }
    }
  }
  const spare = Object.keys(pkg.files).filter(n => !used.has(n));
  if (spare.length) fault('entry', `files that nothing uses: ${few(spare)}`);
  const all = Object.values(pkg.files).reduce((n, b) => n + b.length, 0);
  if (all > MOST.all) fault('entry', `${kb(all)} unpacked, at most ${kb(MOST.all)}`);
  for (const e of await checkCharacterArt(m, pkg.files)) fault('entry', e);
  const toml = m.files.find(f => f.path === dir + 'moveset.toml');
  if (toml && !parseMoveset(strFromU8(pkg.files[toml.payload]), ch.base)) fault('entry', 'moveset.toml: not what the page writes');
  if (!faults()) add('entry', 'ok', `${m.files.length} files, ${kb(bytes.length)}; from general ${ch.base}, costume ${(ch.costume || 0) + 1}`);

  if (faults()) return out(tags);                   // not from the page as it is: the rest would only say so again

  // ---- with the original disc
  if (!game) { open('studio, built, game, shape', 'needs the original disc (--game)'); return out(tags); }
  // a disc that isn't the one the package was made from can't answer anything
  for (const f of m.files) if (f.from) {
    const b = await game.read(f.from);
    if (!b) { open('disc', `${f.from} is not in the game folder`); continue; }
    const arc = Arc.parse(b);
    for (const o of f.members) if (o.src_sha1) { const x = arc.get(o.member, parseInt(o.type, 16)); if (!x || await sha1Hex(x.data) !== o.src_sha1) { open('disc', `${f.from}: ${o.member} is another one than the package was made from`); break; } }
    for (const o of f.members) if (o.copy && !await game.read(o.copy.path)) { open('disc', `${o.copy.path} is not in the game folder`); break; }
  }
  if (lines.some(l => l.rule === 'disc')) return out(tags);
  log('the studio\'s check');
  try {
    const v = await runVerify(bytes, game), bad = v.findings.filter(f => f.level !== 'info');
    if (!v.complete || v.needGame) open('studio', 'the studio\'s check did not come to its end');
    else if (bad.length) fault('studio', few(bad.map(f => `${f.code} ${f.member || f.file || ''}`.trim())));
    else add('studio', 'ok', 'nothing found');
  } catch (e) { open('studio', e.message); }
  log('installing it');
  let built = null;
  try { built = await checkBuilt(game, bytes); add('built', 'ok', `changes ${built.changed.length} pieces of the general's files`); } catch (e) { fault('built', e.message); }
  if (m.files.some(f => f.lang)) { const r = await applyPackages(game, [pkg], undefined, 'jp', { lang: 'ja' }); if (r.refused.length) fault('built', 'for players with the Japanese game: ' + r.refused[0][1]); }

  // ---- no piece of the game under another name
  const mine = [];
  for (const f of m.files) for (const l of ['', ...Object.keys(f.lang || {})]) {
    const g = inLang(f, l), name = f.path.slice(dir.length) + (l && ` (${l})`);
    if (f.kind === 'file') { try { for (const x of Arc.parse(pkg.files[g.payload]).members) mine.push([`${name}: ${x.name}`, x.type, x.data]); } catch { /* moveset.toml */ } }
    else for (const o of g.members) if (o.payload && o.op === 'add') mine.push([`${name}: ${o.member}`, parseInt(o.type, 16), pkg.files[o.payload]]);
  }
  const want = mine.filter(x => x[2].length >= 64);
  if (quick || !discArcs) open('game', quick ? 'the search of the whole disc was left out (--quick)' : 'no list of the disc\'s files');
  else {
    log(`looking for ${want.length} new pieces on the disc`);
    const sizes = new Map(); for (const x of want) { const k = x[1] + ':' + x[2].length; sizes.set(k, [...(sizes.get(k) || []), x]); }
    let n = 0, read = 0; const found = [];
    for (const p of await discArcs()) {
      n++;
      const head = await game.reader3(p);
      if (!head) continue;
      if (!head.some(([, t, size]) => sizes.has(t + ':' + size))) continue;
      read++;
      for (const x of Arc.parse(await game.read(p)).members) for (const w of sizes.get(x.type + ':' + x.size) || []) if (w[2].every((v, i) => v === x.data[i])) found.push(`${w[0]} = ${p} ${x.name}`);
    }
    if (!n) open('game', 'no files of the disc to look in');
    else if (found.length) fault('game', `the game's own under another name: ${few([...new Set(found)])}`);
    else add('game', 'ok', `none of the ${want.length} new pieces is on the disc (${n} files, ${read} opened)`);
  }

  // ---- an own shape
  if (built) {
    let own = 0, bad = 0;
    for (const f of m.files) if (f.kind === 'arc' && !f.path.endsWith('_def.arc')) {
      const was = Arc.parse(await game.read(f.from)), now = Arc.parse(built.files.get(f.path));
      for (const x of now.members) if (x.type === TYPES.RMD) {
        const o = was.get(x.name, x.type);
        if (!o || (o.data.length === x.data.length && o.data.every((v, i) => v === x.data[i]))) continue;
        const a = parseRmd(o.data), parts = ownShapes(parseRmd(x.data), a);
        if (!parts.length) continue;
        own++;
        const share = shareOf(parts, a);
        if (share >= RULES.gameShapeFrom) { bad++; fault('shape', `${x.name.split('\\').pop()}: ${Math.round(share * 100)}% of its new points are the game's own shape. It may be used, not shared`); }
      }
    }
    if (!bad) add('shape', 'ok', own ? `${own} own shapes, none is mostly the game's` : 'the general\'s own shapes, no new ones');
  }
  return out(tags);
}

/** every ARC of an extracted disc, and a reader of their tables only */
export function discOf(root) {
  const game = folderGame(root);
  game.reader3 = async p => { const h = await game.heads([p]); return h[p] || null; };
  let list = null;
  const walk = d => readdirSync(path.join(root, ...d.split('/')), { withFileTypes: true }).flatMap(e => (e.isDirectory() ? walk(`${d}/${e.name}`) : /\.arc$/i.test(e.name) ? [`${d}/${e.name}`] : []));
  return { game, discArcs: async () => (list = list || walk('nativeWii/rom')) };
}
export const WORDS = ['RIGHT', 'FAULT', 'COULD NOT BE CHECKED'];
/** the answer for several packages: a fault first, then what is open */
export const worst = l => (l.includes(1) ? 1 : l.includes(2) || !l.length ? 2 : 0);

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const args = process.argv.slice(2), i = args.indexOf('--game'), root = i >= 0 ? args[i + 1] : null, json = args.includes('--json'), quick = args.includes('--quick');
  const files = args.filter((a, k) => !a.startsWith('--') && !(i >= 0 && k === i + 1));
  if (!files.length) { console.error('node tools/modstudio/check_player.mjs [--game <extracted disc>/files] PKG.sb3umod [..] [--quick] [--json]'); process.exit(2); }
  if (root && !existsSync(path.join(root, 'nativeWii', 'rom'))) { console.error(`${root}: no nativeWii/rom here`); process.exit(2); }
  const disc = root ? discOf(root) : { game: null, discArcs: null }, results = [], answers = [], names = new Map();
  for (const f of files) {
    let r;
    try { r = await checkPlayer(new Uint8Array(readFileSync(f)), disc.game, { quick, discArcs: disc.discArcs, log: json ? undefined : t => process.stderr.write(`  ${t} ..\n`) }); }
    catch (e) { r = { result: 2, lines: [{ rule: 'check', state: 'open', text: e.stack || e.message }], tags: null, id: '' }; }
    // two in one call: their tags against each other
    for (const t of r.tags ? [r.tags.name, r.tags.picture] : []) if (t) { if (names.has(t) && names.get(t) !== r.tags.record) { r.lines.push({ rule: 'tag', state: 'fault', text: `the tag ${t} is ${names.get(t)}'s too` }); r.result = 1; } names.set(t, r.tags.record); }
    results.push(r.result); answers.push({ file: f, ...r });
    if (json) continue;
    console.log(path.basename(f));
    for (const l of r.lines) console.log(`  ${{ ok: 'ok   ', fault: 'FAULT', open: 'OPEN ' }[l.state]} ${l.rule}: ${l.text}`);
    if (r.tags) console.log(`  tags: name ${r.tags.name || '-'}, picture ${r.tags.picture}, save record ${r.tags.record} (no other character may have one of these)`);
    console.log(`PLAYER'S CHARACTER ${path.basename(f)}: ${WORDS[r.result]}`);
  }
  if (json) console.log(JSON.stringify(answers, null, 1));
  process.exitCode = worst(results);
}
