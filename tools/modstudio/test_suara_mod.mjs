// Mods with replaced sounds as packages: built, checked by the verifier and by the Python reference, applied to the
// original files and compared; broken ones must be found. The new sounds are made here (tones), none come from the game.
//   node tools/modstudio/test_suara_mod.mjs GAME_FILES_DIR [out.sb3umod]      out: the good package is kept there
import { readFileSync, writeFileSync, mkdtempSync, rmSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { Arc } from '../../docs/modstudio/js/arc.js';
import { equalBytes, put32, sha1Hex } from '../../docs/modstudio/js/bin.js';
import { buildPackage, applyPackages, readPackage, riivolutionZip, sameSound } from '../../docs/modstudio/js/sb3umod.js';
import { unzipSync, zipSync, strFromU8, strToU8 } from '../../docs/modstudio/vendor/fflate-0.8.2/fflate.esm.js';
import { verifyPackage, answerOf } from '../../docs/modstudio/js/verify.js';
import { initSounds, isTableRow } from '../../docs/modstudio/js/sounds.js';
import { SOUND, MUSIC_TABLES } from '../../docs/modstudio/js/soundlist.js';
import { encodeDspw, decodeDspw, dspwInfo, readStrq, strqValues, streamName, STRQ_TYPE, writeDspw, readDspw } from '../../docs/modstudio/js/dspw.js';
import { render } from '../../docs/modstudio/js/pcm.js';
import { folderGame } from './verify_mod.mjs';

const [root, out] = process.argv.slice(2);
if (!root) { console.error('node tools/modstudio/test_suara_mod.mjs GAME_FILES_DIR [out.sb3umod]'); process.exit(2); }
const HERE = path.dirname(fileURLToPath(import.meta.url)), game = folderGame(root, true);
let bad = 0, n = 0;
const ok = (c, t, more = '') => { n++; if (!c) bad++; console.log((c ? 'ok   ' : 'FAIL ') + t + (more !== '' ? '  ' + more : '')); };
const meta = { id: 'uji-suara', name: 'Uji Suara', version: '1.0', author: 'uji', description: 'Uji', bases: { any: true, tested: ['jp'] } };
const VOICE = SOUND + 'voice/3h001/data/3h001_001.dspw', SONG = SOUND + 'bgm/data/bgm_bs001_sanada.dspw', EVENT = SOUND + 'event/data/evp000_00.dspw', ONCE = SOUND + 'bgm/data/bgm_etc005_over.dspw';
const tone = (secs, rate, hz, a = 0.4) => Float32Array.from({ length: Math.round(secs * rate) }, (_, i) => a * Math.sin(2 * Math.PI * hz * i / rate) * (0.6 + 0.4 * Math.sin(i / rate * 9)));

/** the studio's state without a page: edits, sounds, and the same setMember */
function studio() {
  const S = { game: Object.assign(game, { has: () => true }), edits: new Map(), notes: new Map(), sounds: new Map() };
  const getArc = async p => S.edits.get(p) || Arc.parse(await game.read(p));
  const setMember = async (p, name, type, data) => {
    const arc = await getArc(p), orig = Arc.parse(await game.read(p));
    arc.get(name, type).setData(data);
    if (arc.members.every(m => equalBytes(m.data, orig.get(m.name, m.type).data))) S.edits.delete(p); else S.edits.set(p, arc);
  };
  return { S, sounds: initSounds({ S, getArc, setMember, record: (_, f) => f(), charName: p => p }) };
}
const make = async ({ S }, more = {}) => buildPackage({ meta, edits: S.edits, whole: new Map([...S.sounds].map(([p, s]) => [p, s.data])), game, copies: false, ...more });
const rowOf = (arc, p) => { const v = []; for (const m of arc.members) if (m.type === STRQ_TYPE) for (const r of readStrq(m.data)) if (r.name.toLowerCase() === streamName(p).toLowerCase()) v.push(r.values.join()); return v; };
const zlen = (p, f) => unzipSync(p.bytes)[f.payload].length;
const infoOf = async p => dspwInfo(await game.read(p));

// ------------------------------------------------------------------ a good mod
const A = studio(), v0 = await infoOf(VOICE), s0 = await infoOf(SONG), e0 = await infoOf(EVENT);
const fixed = (i, secs, hz) => { const r = render(i.channels > 1 ? [tone(secs, i.rate, hz), tone(secs, i.rate, hz * 1.5)] : [tone(secs, i.rate, hz)], i.rate, { length: i.samples, loop: i.loop }); return encodeDspw({ pcm: r.pcm, rate: i.rate, loop: r.loop }); };
const voice = fixed(v0, 0.8, 330), event = fixed(e0, 5, 440);
const song = (() => { const r = render([tone(20, s0.rate, 262), tone(20, s0.rate, 392)], s0.rate, { start: 0, loopFrom: 4 * s0.rate + 5, smooth: true }); return encodeDspw({ pcm: r.pcm, rate: s0.rate, loop: r.loop }); })();
await A.sounds.put(VOICE, voice, 'suara baru'); ok(A.S.edits.size === 0, 'a voice line of the same length changes no table');
await A.sounds.put(EVENT, event, 'trek baru'); ok(A.S.edits.size === 0, 'a cutscene track of the same length changes no table');
await A.sounds.put(SONG, song, 'lagu baru');
ok([...A.S.edits.keys()].sort().join() === [...MUSIC_TABLES].sort().join(), 'a song of another length changes both song lists', [...A.S.edits.keys()].join(', '));
const pkg = await make(A), files = Object.fromEntries(pkg.manifest.files.map(f => [f.path, f]));
ok([VOICE, EVENT, SONG].every(p => files[p] && files[p].kind === 'file' && files[p].op === 'replace' && /\.bin$/.test(files[p].payload)), 'new sounds go in as whole files');
ok(MUSIC_TABLES.every(p => files[p] && files[p].kind === 'arc' && files[p].members.every(m => m.op === 'patch' && isTableRow(p, parseInt(m.type, 16)))) && pkg.copies.length === 0, 'the lists go in as patches of one member each');
const z = unzipSync(pkg.bytes);
ok(equalBytes(z[files[SONG].payload], song) && Object.keys(z).filter(k => k.endsWith('.vcdiff')).every(k => z[k].length < 2000), 'the payload is the new file, the list patches are tiny', `${(pkg.bytes.length / 1024).toFixed(0)} KB`);
for (const p of [VOICE, EVENT, SONG]) { const o = await game.read(p); ok(sameSound(o, z[files[p].payload]).share < 0.01, `none of the original audio is in ${p.split('/').pop()}`); }
const r = await verifyPackage(pkg.bytes, game), a = answerOf(r);
ok(r.verdict === 'ok' && a.title === 'Aman', 'the verifier calls it "Aman"', r.findings.map(f => `${f.level} ${f.code}`).join(', '));
const res = await applyPackages(game, [await readPackage(pkg.bytes)]);
ok(!res.refused.length && !res.create && equalBytes(res.files.get(SONG), song) && equalBytes(res.files.get(VOICE), voice), 'applied: the new files are there');
for (const p of MUSIC_TABLES) { const arc = Arc.parse(res.files.get(p)); ok(rowOf(arc, SONG).join('|') === strqValues(dspwInfo(song)).join(), `${p.split('/').pop()} says what the new song is`, rowOf(arc, SONG).join('|')); }
const same = Arc.parse(await game.read(MUSIC_TABLES[0])), now = Arc.parse(res.files.get(MUSIC_TABLES[0]));
ok(now.members.every(m => { const o = same.get(m.name, m.type); return m.type === STRQ_TYPE ? m.data.length === o.data.length && m.data.filter((x, i) => x !== o.data[i]).length <= 28 : equalBytes(m.data, o.data); }), 'nothing else in the list or its ARC changed');
const rz = unzipSync(riivolutionZip(res.files, res.create));
ok(equalBytes(rz['sb3umods/' + SONG.slice(10)], song) && rz['sb3umods/rom/jpn/basara.arc'] && /recursive="true"/.test(strFromU8(rz['riivolution/zz_sb3umods.xml'])), 'the Riivolution zip holds the song and the list');
if (out) writeFileSync(out, pkg.bytes);
const tmp = mkdtempSync(path.join(os.tmpdir(), 'suara-'));
try {
  const f = path.join(tmp, 'a.sb3umod'); writeFileSync(f, pkg.bytes);
  let text = ''; try { text = execFileSync('python', ['-I', path.join(HERE, '..', 'sb3umod', 'sb3umod.py'), 'verify', '--orig', root, f]).toString().trim(); } catch (e) { text = 'FAIL ' + e.stdout + e.stderr; }
  ok(!/FAIL/.test(text), 'the Python reference accepts it', text.split('\n').pop());
} finally { rmSync(tmp, { recursive: true, force: true }); }

// ------------------------------------------------------------------ opened again, and put back
{
  const B = studio();                                     // as "Buka paket" does it
  for (const [p, d] of res.files) if (p.endsWith('.dspw')) B.S.sounds.set(p, { data: d, info: dspwInfo(d), note: '' }); else B.S.edits.set(p, Arc.parse(d));
  const again = await make(B);
  ok(await sha1Hex(again.bytes) === await sha1Hex(pkg.bytes), 'opened and exported again: the same package, byte for byte');
  await B.sounds.revert(SONG); ok(B.S.edits.size === 0 && B.S.sounds.size === 2, 'the original song back: both lists are the original again');
  await B.sounds.put(SONG, song, ''); B.S.edits.delete(MUSIC_TABLES[0]); await B.sounds.resync();
  ok(rowOf(B.S.edits.get(MUSIC_TABLES[0]), SONG).join('|') === strqValues(dspwInfo(song)).join(), 'a list that was put back by itself gets the song again');
  ok(!(await B.sounds.put(SONG, (await game.read(SONG)).slice(), '')) && !B.S.sounds.has(SONG) && B.S.edits.size === 0, 'putting in the original itself is no change');
}

// ------------------------------------------------------------------ the original with a changed loop travels as a diff
{
  const C = studio(), o = readDspw(await game.read(SONG)), start = o.info.loop.start + 32000;
  const moved = writeDspw({ ...o.info, loop: { start, end: o.info.loop.end }, channels: o.channels });
  await C.sounds.put(SONG, moved, '');
  const p = await make(C), f = p.manifest.files.find(x => x.path === SONG);
  ok(f.op === 'patch' && p.bytes.length < 20000 && (await verifyPackage(p.bytes, game)).verdict === 'ok', 'the game\'s own song with another loop: a small diff, no audio', `${p.bytes.length} B`);
  // cut out of the middle of the game's song, as another tool may do it: still a diff, with next to none of it inside
  const c = o.channels.map(q => ({ coef: q.coef, data: q.data.slice(8 * 9000, 8 * 90000) })), part = writeDspw({ samples: 81000 * 14, rate: o.info.rate, channels: c });
  C.S.sounds.clear(); C.S.edits.clear(); await C.sounds.put(SONG, part, '');
  const p2 = await make(C), f2 = p2.manifest.files.find(x => x.path === SONG), v = zlen(p2, f2);
  ok(f2.op === 'patch' && v < part.length / 50, 'a cut of the game\'s own song travels as a diff too', `${v} of ${part.length} B`);
}

// ------------------------------------------------------------------ sizes
{
  const D = studio(), quiet = encodeDspw({ pcm: [new Int16Array(4e6), new Int16Array(4e6)], rate: 32000 });
  await D.sounds.put(ONCE, quiet, '');
  const p = await make(D), zs = p.bytes;
  let worst = 0; for (let i = zs.length - 22, q = 0; i > 0; i--) if (zs[i] === 0x50 && zs[i + 1] === 0x4b && zs[i + 2] === 5 && zs[i + 3] === 6) { const le = o => zs[o] | zs[o + 1] << 8 | zs[o + 2] << 16 | zs[o + 3] << 24; q = le(i + 16); while (le(q) === 0x02014b50) { if (le(q + 24) > 1 << 20) worst = Math.max(worst, le(q + 24) / le(q + 20)); q += 46 + (zs[q + 28] | zs[q + 29] << 8) + (zs[q + 30] | zs[q + 31] << 8); } break; }
  const v = await verifyPackage(p.bytes, game);
  ok(worst > 0 && worst < 200, 'a silent song is not packed like a zip bomb', worst.toFixed(1) + 'x'); ok(v.verdict === 'ok' && v.findings.some(f => f.code === 'SUARA_HENING'), 'silence is told as advice only');
  const loud = encodeDspw({ pcm: [0, 1].map(() => Int16Array.from({ length: s0.samples }, (_, i) => (Math.floor(i / 90) % 2 ? 32767 : -32768))), rate: s0.rate, loop: s0.loop }), E = studio();
  await E.sounds.put(SONG, loud, ''); const q = await verifyPackage((await make(E)).bytes, game);
  ok(q.verdict === 'ok' && q.findings.some(f => f.code === 'SUARA_PECAH' && f.level === 'info') && E.S.edits.size === 0, 'a clipped song is told as advice; the original length and loop need no list');
}

// ------------------------------------------------------------------ broken ones
const broken = async (name, change, code, level) => {
  const S = studio(); await S.sounds.put(SONG, song, ''); await S.sounds.put(VOICE, voice, '');
  await change(S);
  const v = await verifyPackage((await make(S)).bytes, game), f = v.findings.find(x => x.code === code);
  ok(f && f.level === level && v.verdict === level, name, f ? f.text : v.findings.map(x => x.code + ' ' + x.text).join(' | ') || 'nothing found');
  if (f && level !== 'info') ok(/Suara/.test(answerOf(v).list.map(q => q.todo).join()), '  ... and what to do is told', answerOf(v).list.map(q => `${q.what} ${q.todo}`).join(' '));
};
const swap = (S, p, d) => S.S.sounds.set(p, { ...S.S.sounds.get(p), data: d });
await broken('a song without its lists', S => { S.S.edits.clear(); }, 'SUARA_TABEL', 'risk');
await broken('one list forgotten', S => { S.S.edits.delete(MUSIC_TABLES[1]); }, 'SUARA_TABEL', 'risk');
await broken('a list changed without the song', S => { S.S.sounds.delete(SONG); }, 'SUARA_TABEL', 'risk');
await broken('a voice line of another length', S => swap(S, VOICE, encodeDspw({ pcm: [new Int16Array(9000).fill(500)], rate: v0.rate })), 'SUARA_TABEL', 'risk');
await broken('a voice line with another rate', S => swap(S, VOICE, encodeDspw({ pcm: [Int16Array.from({ length: v0.samples }, (_, i) => 3000 * Math.sin(i / 9))], rate: 44100 })), 'SUARA_BEDA', 'risk');
await broken('a stereo voice line', S => { const x = decodeDspw(voice).pcm[0]; swap(S, VOICE, encodeDspw({ pcm: [x, x], rate: v0.rate })); }, 'SUARA_BEDA', 'risk');
await broken('an MP3 renamed to .dspw', S => swap(S, VOICE, Uint8Array.from({ length: 5000 }, (_, i) => (i * 7919) & 255)), 'SUARA_RUSAK', 'crash');
await broken('a cut file', S => swap(S, SONG, song.slice(0, song.length >> 1)), 'SUARA_RUSAK', 'crash');
await broken('a loop past the end', S => { const d = song.slice(); put32(d, 0x14, 9e6); swap(S, SONG, d); }, 'SUARA_ULANG', 'crash');
await broken('a wrong loop state', S => { const d = song.slice(); d[0x67] ^= 255; swap(S, SONG, d); }, 'SUARA_SAMBUNGAN', 'risk');
await broken('a broken list', async S => { const m = S.S.edits.get(MUSIC_TABLES[0]).members.find(x => x.type === STRQ_TYPE), d = m.data.slice(); put32(d, 8, 90000); m.setData(d); }, 'TABEL_SUARA', 'crash');
{                                                          // without the game: the sound's own form is still checked
  const v = await verifyPackage(pkg.bytes, null), zz = unzipSync(pkg.bytes); ok(v.verdict === 'risk' && v.needGame && !v.findings.some(f => /^SUARA/.test(f.code)), 'without the game: only "not compared"');
  const man = JSON.parse(strFromU8(zz['mod.json'])), f = man.files.find(x => x.path === VOICE), d = zz[f.payload].slice(0, 200); zz[f.payload] = d; f.dst_size = 200; f.dst_sha1 = await sha1Hex(d); zz['mod.json'] = strToU8(JSON.stringify(man));
  ok((await verifyPackage(zipSync(zz), null)).findings.some(x => x.code === 'SUARA_RUSAK'), 'and a cut sound is found');
}
console.log(bad ? `${bad} of ${n} FAILED` : `all ${n} passed`);
process.exitCode = bad ? 1 : 0;
