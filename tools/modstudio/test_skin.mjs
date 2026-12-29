// A skin for another mod's extra character (docs/sb3umod-spec.md "Skins"), on synthetic ARCs, no game data:
//   node tools/modstudio/test_skin.mjs
// and with a real skin kit (tools/sb3umod/skinkit.py), one texture turned to another hue, written as a mod:
//   node tools/modstudio/test_skin.mjs KIT.sb3umod MEMBER OUT.sb3umod
// and on the packages of tools/sb3umod/skin_cases.py (skins that carry only their difference, what every applier makes of them):
//   node tools/modstudio/test_skin.mjs --cases DIR
import { readFileSync, writeFileSync, existsSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { Arc, Member, TYPES } from '../../docs/modstudio/js/arc.js';
import { MapGame } from '../../docs/modstudio/js/game.js';
import { MODEL_SKINS, buildPackage, readPackage, applyPackages, checkManifest, skinBase, repaint, nameTag } from '../../docs/modstudio/js/sb3umod.js';
import { verifyPackage } from '../../docs/modstudio/js/verify.js';
import { vcdiffEncode } from '../../docs/modstudio/js/vcdiff.js';
import { texRGBA, retextureKeep } from '../../docs/modstudio/js/tex.js';
import { equalBytes } from '../../docs/modstudio/js/bin.js';

let bad = 0, n = 0;
const ok = (c, what) => { n++; if (!c) bad++; console.log(c ? 'ok  ' : 'FAIL', what); };
const rnd = (len, seed) => { const o = new Uint8Array(len); let x = seed; for (let i = 0; i < len; i++) { x = (x * 1103515245 + 12345) >>> 0; o[i] = x >>> 24; } return o; };
const arc = ms => new Arc(7, ms.map(([name, type, d]) => new Member(name, type, 2, { data: d }))).build();
const refuses = async (f, text, what) => { try { await f(); ok(false, what); } catch (e) { ok(e.message.includes(text), `${what}: ${e.message}`); } };
/** what the Mod page does with a kit */
const openKit = (game, p) => { for (const f of p.manifest.files) game.add(f.path, new Arc(7, f.members.map(m => new Member(m.member, parseInt(m.type, 16), m.flags, { data: p.files[m.payload] }))).build()); };
const meta = { id: 'azai-red', name: 'Azai merah', version: '1.0', author: 'uji', bases: { any: true, tested: [] } };

const [kitFile, member, out] = process.argv.slice(2);
if (kitFile === '--cases') {
  const file = p => (existsSync(p) ? new Uint8Array(readFileSync(p)) : null), disc = () => new MapGame(async p => file(`${member}/game/${p}`), []);
  const load = async name => readPackage(file(`${member}/${name}.sb3umod`)), sorted = l => [...l].sort().join();
  // the reasons are the app's words in cases.txt; here only who is told to update
  const says = [['needs an update from its maker', 'skin ini perlu diperbarui'], ['Update Azai azai first', 'perbarui azai'], ['is for another version of', 'untuk versi lainnya']];
  for (const line of readFileSync(member + '/cases.txt', 'utf8').trim().split('\n')) {
    const [order, want, ...rest] = line.split('='), said = rest.join('='), [kept, off, , members] = want.split(' | '), patch = order.startsWith('patch|');
    const res = await applyPackages(disc(), await Promise.all(order.split('|')[1].split(' ').map(load)), async p => (patch ? file(`${member}/patch/${p}`) : null), patch ? 't@1' : 'jp');
    const h = createHash('sha1');
    for (const p of [...res.files.keys()].sort()) if (/pl016\.arc$|ui\.arc$/.test(p)) for (const m of Arc.parse(res.files.get(p)).members) h.update(`${m.name}:${m.type.toString(16).padStart(8, '0')}:${m.flags}:`).update(m.data);
    const why = res.refused.map(r => r[1]).join(' '), told = says.find(([en]) => said.includes(en));
    ok(sorted(res.kept) === sorted(kept.split(',')) && sorted(res.refused.map(r => r[0])) === off && h.digest('hex').slice(0, 10) === members && (!told || why.includes(told[1])), order + (why ? `: ${why}` : ''));
  }
  for (let i = 0; existsSync(`${member}/bad${i}.sb3umod`); i++) await refuses(() => load('bad' + i), i ? 'made_for' : 'harus 4', 'bad' + i);
} else if (!kitFile) {
  const dir = 'nativeWii/roster/azai/azai/', path = dir + 'rom/player/pl016/pl016_model.arc';
  const game = new MapGame(async () => null, []);
  const own = arc([['model\\a_BM', TYPES.TEX, rnd(900, 1)], ['model\\a_EM', TYPES.TEX, rnd(500, 2)]]);
  await refuses(() => buildPackage({ meta: { ...meta, requires: ['azai'] }, edits: new Map([[path, Arc.parse(own)]]), game }), 'skin kit', 'without the kit');
  game.add(path, own);
  ok(game.has(path) && !game.onDisc(path) && (await game.heads([path]))[path].length === 2, 'the kit\'s file is in the game, not on the disc');
  const edit = Arc.parse(own), red = rnd(900, 3);
  edit.members[0].setData(red);
  await refuses(() => buildPackage({ meta, edits: new Map([[path, edit]]), game }), 'harus salinan', 'without requires');
  const pkg = await buildPackage({ meta: { ...meta, requires: ['azai'] }, edits: new Map([[path, edit]]), game });
  ok(pkg.manifest.format_version === 4 && pkg.manifest.files[0].members[0].op === 'patch' && pkg.manifest.files.length === 1 && pkg.manifest.files[0].members.length === 1 && !('orig_size' in pkg.manifest.files[0]), 'only the changed texture is in the mod');
  // the switch off: textures travel whole (format 2), a changed model is refused
  MODEL_SKINS.on = false;
  const flat = await buildPackage({ meta: { ...meta, requires: ['azai'] }, edits: new Map([[path, edit]]), game });
  ok(flat.manifest.format_version === 2 && flat.manifest.files[0].members[0].op === 'add', 'switched off: a texture skin of format 2');
  const body = Arc.parse(arc([['model\\a', TYPES.RMD, rnd(700, 4)]])), bpath = path.replace('_model', '_body'), bent = Arc.parse(body.build());
  game.add(bpath, body.build()); bent.members[0].setData(rnd(700, 6));
  await refuses(() => buildPackage({ meta: { ...meta, requires: ['azai'] }, edits: new Map([[bpath, bent]]), game }), 'hanya boleh mengubah tekstur', 'switched off: a changed model');
  MODEL_SKINS.on = true;
  ok((await buildPackage({ meta: { ...meta, requires: ['azai'] }, edits: new Map([[bpath, bent]]), game })).manifest.format_version === 4, 'switched on: it goes as a difference');
  const read = await readPackage(pkg.bytes), base = await skinBase(game, read.manifest);
  // the real character's package holds more than the kit
  const whole = arc([['model\\a_BM', TYPES.TEX, rnd(900, 1)], ['model\\a', TYPES.RMD, rnd(700, 4)], ['model\\a_EM', TYPES.TEX, rnd(500, 2)]]);
  const full = { manifest: { ...base[0].manifest, files: [{ ...base[0].manifest.files[0], dst_size: whole.length }] }, files: { 'payload/0.bin': whole } };
  full.manifest.files[0].dst_sha1 = (await import('node:crypto')).createHash('sha1').update(whole).digest('hex');
  const disc = new MapGame(async () => null, []), res = await applyPackages(disc, [full, read]), made = Arc.parse(res.files.get(path));
  ok(!res.refused.length && made.members.length === 3 && equalBytes(made.members[0].data, red) && equalBytes(made.members[1].data, rnd(700, 4)), 'on the character: its texture is the new one, the rest its own');
  ok((await applyPackages(disc, [read])).refused[0][1].includes('butuh mod azai'), 'refused without the character');
  ok((await applyPackages(disc, [{ ...full, manifest: { ...full.manifest, files: [] } }, read])).refused[0][1].includes('versi lainnya'), 'refused on a character that lacks the file');
  const v = await verifyPackage(pkg.bytes, game);
  ok(!v.findings.some(f => f.code === 'DITOLAK' || f.code === 'TIDAK_ADA'), 'the checker puts it on the kit: ' + (v.findings.map(f => f.code).join(' ') || '-'));
  for (const [change, said] of [[m => { m.requires = []; }, 'bukan milik karakter mod ini'], [m => { m.files[0].orig_size = 1; }, 'orig_size'], [m => { m.format_version = 3; }, 'harus 4'], [m => { m.made_for = { other: '1' }; }, 'made_for'], [m => { m.files[0].members[0].op = 'replace'; }, 'op add']]) {
    const m = JSON.parse(JSON.stringify(read.manifest));
    change(m);
    ok(checkManifest(m).some(e => e.includes(said)), 'refused: ' + said);
  }
  // the character gets a new id (former_ids): the skins made for the old one stay on it (test_sb3umod.py test_former_ids)
  const cid = { characters: [{ id: 'azai', base: 16, names: { en: 'Azai' }, own_names: true }] };
  const as = id => (id === 'azai' ? { ...full, manifest: { ...full.manifest, ...cid } } : { ...full, manifest: { ...full.manifest, ...cid, id, former_ids: ['azai'], files: full.manifest.files.map(f => ({ ...f, path: f.path.replace('/azai/', `/${id}/`) })) } });
  const moved = path.replace('/azai/', '/nagamasa/'), blue = { ...read, manifest: { ...read.manifest, id: 'azai-blue' }, files: {} }, d2 = rnd(900, 5);
  const bp = read.manifest.files[0].members[0].payload;
  blue.files[bp] = vcdiffEncode(rnd(900, 1), d2);
  blue.manifest.files = [{ ...read.manifest.files[0], members: [{ ...read.manifest.files[0].members[0], dst_sha1: (await import('node:crypto')).createHash('sha1').update(d2).digest('hex') }] }];
  const run = async (...ps) => { const r = await applyPackages(disc, ps); return { kept: r.kept.join(), off: r.refused.map(x => x[0]).join(), at: [path, moved].filter(p => r.files.has(p)).join(), tex: p => Arc.parse(r.files.get(p)).members[0].data, toml: new TextDecoder().decode(r.files.get('nativeWii/roster/roster.toml')) }; };
  const a = await run(as('azai'), read), b = await run(as('azai'), read, as('nagamasa')), c = await run(as('nagamasa'), as('azai'), read);
  ok(a.kept === 'azai,azai-red' && equalBytes(a.tex(path), red), 'the old id and its skin');
  ok(b.kept === 'nagamasa,azai-red' && b.off === 'azai' && b.at === moved && equalBytes(b.tex(moved), red), 'the new id on top: the skin is on it, the old package off');
  ok(c.kept === 'azai,azai-red' && c.off === 'nagamasa' && c.at === path && equalBytes(c.tex(path), red), 'back to the old one');
  const tag = await nameTag('azai', 'azai');
  ok(a.toml.includes(`name_tag = "${tag}"`) && b.toml.includes(`name_tag = "${tag}"`), 'the names stay: ' + tag);
  ok(equalBytes((await run(read, blue, as('nagamasa'))).tex(moved), d2) && equalBytes((await run(blue, as('nagamasa'), read)).tex(moved), red), 'two skins keep their order');
  const plain = { manifest: { ...read.manifest, id: 'plain', files: [] }, files: {} };
  ok((await run(as('nagamasa'), plain)).off === 'plain', 'a former id is nothing for a mod that is no skin');
  ok(repaint(read.manifest, { azai: 'nagamasa' }).files[0].path === moved && repaint(read.manifest, {}) === read.manifest, 'an old skin opened on the new kit');
  for (const [change, said] of [[m => { m.former_ids = []; }, '1 sampai 4'], [m => { m.former_ids = ['nagamasa']; }, '1 sampai 4'], [m => { m.requires = ['azai']; }, 'id lama'], [m => { m.format_version = 2; }, 'harus 3'], [m => { delete m.characters; }, 'hanya untuk mod']]) {
    const m = { format: 'sb3umod', game: 'S3HJ08', name: 'N', version: '1', author: 'x', ...JSON.parse(JSON.stringify(as('nagamasa').manifest)), format_version: 3 };
    change(m);
    ok(checkManifest(m).some(e => e.includes(said)), 'refused: ' + said);
  }
} else {
  const p = await readPackage(new Uint8Array(readFileSync(kitFile))), game = new MapGame(async () => null, []);
  ok(p.manifest.skin_kit === true, `the kit opens: ${p.manifest.id} ${p.manifest.version}, ${p.manifest.files.length} files`);
  openKit(game, p);
  const edits = new Map();
  for (const f of p.manifest.files) {
    const a = Arc.parse(await game.read(f.path)), m = a.get(member, TYPES.TEX);
    if (!m) continue;
    const t = texRGBA(m.data), px = new Uint8Array(t.rgba);
    for (let i = 0; i < px.length; i += 4) { const g = (px[i] * 3 + px[i + 1] * 6 + px[i + 2]) / 10; px[i] = Math.min(255, g * 1.6); px[i + 1] = g * 0.35; px[i + 2] = g * 0.35; }
    m.setData(retextureKeep(m.data, px, t.w, t.h));
    edits.set(f.path, a);
  }
  ok(edits.size, `${member} is in ${edits.size} file(s)`);
  const own = p.manifest.requires[0];
  const pkg = await buildPackage({ meta: { ...meta, id: own + '-red', requires: [own], app_min: '1.0.9' }, edits, game });
  const read = await readPackage(pkg.bytes), res = await applyPackages(game, [...await skinBase(game, read.manifest), read]);
  ok(!res.refused.length, 'the mod goes onto the kit');
  const v = await verifyPackage(pkg.bytes, game);
  ok(v.verdict === 'ok', `the checker: ${v.verdict} ${v.findings.map(f => f.code).join(' ')}`);
  writeFileSync(out, pkg.bytes);
  console.log(`${out}: ${pkg.bytes.length} bytes, ${pkg.manifest.files.map(f => f.members.map(m => m.member).join()).join(' ')}`);
}
console.log(`${n - bad}/${n} ok`);
process.exit(bad ? 1 : 0);
