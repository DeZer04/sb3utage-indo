// `copy` in an add (format 5: a piece of the player's own disc under another name): the studio's builder, applier and
// check page on a made-up disc, and beside the Python reference.   node tools/modstudio/test_copy.mjs [--py sb3umod.py]
import { mkdtempSync, writeFileSync, readFileSync, mkdirSync, rmSync, readdirSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import os from 'node:os';
import path from 'node:path';
import { Arc, Member } from '../../docs/modstudio/js/arc.js';
import { MapGame } from '../../docs/modstudio/js/game.js';
import { sha1Hex } from '../../docs/modstudio/js/bin.js';
import { zipSync, unzipSync, strToU8, strFromU8 } from '../../docs/modstudio/vendor/fflate-0.8.2/fflate.esm.js';
import { buildPackage, readPackage, applyPackages, checkManifest, FORMAT_VERSION } from '../../docs/modstudio/js/sb3umod.js';
import { verifyPackage } from '../../docs/modstudio/js/verify.js';

const args = process.argv.slice(2), py = args.includes('--py') ? args[args.indexOf('--py') + 1] : '';
let fails = 0, checks = 0;
const ok = (c, what) => { checks++; if (!c) { fails++; console.log('FAIL', what); } };
const eq = (a, b, what) => ok(JSON.stringify(a) === JSON.stringify(b), `${what}: ${JSON.stringify(a)} != ${JSON.stringify(b)}`);
const bytes = (n, k) => { const b = new Uint8Array(n); let x = k; for (let i = 0; i < n; i++) { x = (x * 1103515245 + 12345) >>> 0; b[i] = x >>> 16; } return b; };
const T = 0x0b52347d, H = '0b52347d', A = 'nativeWii/rom/a.arc', B = 'nativeWii/rom/b.arc';
const arc = (...l) => new Arc(7, l.map(([n, d]) => new Member(n, T, 2, { data: d }))).build();
const one = bytes(900, 1), two = bytes(1200, 2), three = bytes(700, 3), mine = bytes(300, 9);
const disc = new Map([[A, arc(['x\\one', one], ['x\\two', two])], [B, arc(['x\\three', three])]]);
const gameOf = d => { const g = new MapGame(async p => d.get(p) || null, [...d.keys()]); g.original = true; return g; };
const game = gameOf(disc), meta = { id: 'copy-test', name: 'Copy', version: '1.0', author: 'Test' };

// ---- built: a member that says where it comes from is named, not carried
const edited = Arc.parse(disc.get(A)), piece = new Member('y\\three', T, 2, { data: three });
piece.disc = { path: B, member: 'x\\three', type: H };
edited.members.push(piece, new Member('y\\mine', T, 2, { data: mine }));
const built = await buildPackage({ meta, edits: new Map([[A, edited]]), game, copies: false }), man = built.manifest, op = man.files[0].members[0];
eq([man.format_version, op.copy, 'payload' in op, op.dst_size], [5, piece.disc, false, 700], 'the piece is named');
ok(!Object.values(unzipSync(built.bytes)).some(b => Buffer.from(b).includes(Buffer.from(three.subarray(0, 64)))), 'and its bytes are not in the package');
eq(FORMAT_VERSION, 5, 'the newest format this studio knows');
const pkg = await readPackage(built.bytes), done = await applyPackages(game, [pkg]), out = Arc.parse(done.files.get(A));
eq(done.refused, [], 'it applies');
eq(out.members.map(m => m.name), ['x\\one', 'x\\two', 'y\\three', 'y\\mine'], 'the members and their order');
eq(await sha1Hex(out.get('y\\three', T).data), await sha1Hex(three), 'the piece comes from the disc');
{ const v = await verifyPackage(built.bytes, game); eq([v.verdict, v.findings.filter(f => f.level === 'crash')], [v.verdict === 'crash' ? 'not crash' : v.verdict, []], 'the check page reads it'); }
ok((await verifyPackage(built.bytes, null)).needGame, 'without a game the check page asks for one');
piece.disc = { ...piece.disc, member: 'x\\none' };
let err = null; try { await buildPackage({ meta, edits: new Map([[A, edited]]), game, copies: false }); } catch (e) { err = e; }
ok(err && /berbeda/.test(err.message), 'a wrong place is not written');
// a package without a copy keeps its old number, so older apps take it
const plain = Arc.parse(disc.get(A)); plain.members.push(new Member('y\\mine', T, 2, { data: mine }));
eq((await buildPackage({ meta, edits: new Map([[A, plain]]), game, copies: false })).manifest.format_version, 1, 'no copy: the format stays');

// ---- another disc: the whole mod is refused, never half applied
const other = new Map([...disc, [B, arc(['x\\three', bytes(700, 4)])]]), gone = new Map([...disc].filter(([p]) => p !== B));
for (const [d, what] of [[other, 'differs'], [gone, 'is missing']]) {
  const r = await applyPackages(gameOf(d), [pkg]), v = await verifyPackage(built.bytes, gameOf(d));
  ok(r.refused.length === 1 && /tidak ada di disc, atau berbeda/.test(r.refused[0][1]) && !r.files.has(A), `the piece ${what}: refused`);
  eq([v.verdict, v.findings.some(f => f.code === 'SALINAN_BEDA')], ['crash', true], `the piece ${what}: the check page says it`);
}

// ---- the manifest's rules, each beside the reference
const wrong = {
  'copy with a payload': m => { m.files[0].members[0].payload = 'payload/' + Object.keys(unzipSync(built.bytes)).find(k => k.startsWith('payload/')).slice(8); },
  'copy of a changed member': m => { Object.assign(m.files[0].members[0], { op: 'replace', src_size: 1, src_sha1: '0'.repeat(40) }); },
  'an older format number': m => { m.format_version = 4; },
  'a key too many': m => { m.files[0].members[0].copy.flags = 2; },
  'a key too few': m => { delete m.files[0].members[0].copy.type; },
  'a path outside the game': m => { m.files[0].members[0].copy.path = '../secret.arc'; },
  'a path of another mod': m => { m.files[0].members[0].copy.path = 'nativeWii/roster/a/b/ui.arc'; },
  'a name too long': m => { m.files[0].members[0].copy.member = 'n'.repeat(64); },
  'a name with other letters': m => { m.files[0].members[0].copy.member = '風'; },
  'a type in capitals': m => { m.files[0].members[0].copy.type = '0B52347D'; },
  'no size': m => { delete m.files[0].members[0].dst_size; },
  'copy in a whole file': m => { m.files.push({ path: 'nativeWii/rom/new.bin', kind: 'file', op: 'add', dst_size: 3, dst_sha1: '0'.repeat(40), copy: { path: A, member: 'x\\one', type: H } }); },
};
const zf = unzipSync(built.bytes), remade = f => { const m = structuredClone(man); f(m); return zipSync({ ...zf, 'mod.json': strToU8(JSON.stringify(m)) }); };
const names = new Set(Object.keys(zf));
eq(checkManifest(man, names), [], 'the package itself is well formed');
for (const [what, f] of Object.entries(wrong)) { const m = structuredClone(man); f(m); ok(checkManifest(m, names).length > 0, `refused: ${what}`); }

if (py) {
  const tmp = mkdtempSync(path.join(os.tmpdir(), 'sb3u-copy-')), root = path.join(tmp, 'disc');
  for (const [p, b] of disc) { const f = path.join(root, ...p.split('/')); mkdirSync(path.dirname(f), { recursive: true }); writeFileSync(f, b); }
  const run = (...a) => { try { return [0, execFileSync('python', ['-I', '-X', 'utf8', py, ...a], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] })]; } catch (e) { return [e.status, (e.stdout || '') + (e.stderr || '')]; } };
  const file = (n, b) => { const f = path.join(tmp, n); writeFileSync(f, b); return f; };
  const good = run('verify', '--orig', root, file('good.sb3umod', built.bytes));
  ok(good[0] === 0 && /OK \(checked/.test(good[1]), 'the Python reference accepts it: ' + good[1].slice(-200));
  for (const [what, f] of Object.entries(wrong)) ok(run('verify', '--orig', root, file('bad.sb3umod', remade(f)))[0] !== 0, `the reference refuses too: ${what}`);
  // the same bytes out of both appliers
  const made = path.join(tmp, 'out'), r = run('apply', '--orig', root, '--out', made, path.join(tmp, 'good.sb3umod'));
  const find = d => readdirSync(d, { withFileTypes: true }).flatMap(e => (e.isDirectory() ? find(path.join(d, e.name)) : [path.join(d, e.name)]));
  const got = r[0] === 0 ? find(made).filter(f => f.endsWith('a.arc')) : [];
  ok(got.length === 1 && Buffer.from(done.files.get(A)).equals(readFileSync(got[0])), 'both appliers write the same file: ' + r[1].slice(-300));
  rmSync(tmp, { recursive: true, force: true });
}
console.log(`${checks - fails}/${checks} checks passed`);
process.exit(fails ? 1 : 0);
