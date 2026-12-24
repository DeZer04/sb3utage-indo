// The sound code against every streamed sound of the original disc (read only, nothing is written):
//   node tools/modstudio/check_suara.mjs GAME_FILES_DIR files  [part/parts]     every .dspw taken apart and put together
//        again must be the same file, byte for byte (header rules, sizes, loop state), and pass the verifier's rules
//   node tools/modstudio/check_suara.mjs GAME_FILES_DIR tables [part/parts]     every STRQ table must already hold the
//        numbers patchStrq() would write for the files it names
import { readFileSync, readdirSync, existsSync, openSync, readSync, closeSync } from 'node:fs';
import path from 'node:path';
import { readDspw, writeDspw, checkDspw, dspwInfo, readStrq, patchStrq, streamPath, STRQ_TYPE } from '../../docs/modstudio/js/dspw.js';
import { Arc } from '../../docs/modstudio/js/arc.js';
import { equalBytes, be32 } from '../../docs/modstudio/js/bin.js';

const [root, what, share = '1/1'] = process.argv.slice(2);
if (!root || !['files', 'tables'].includes(what)) { console.error('node tools/modstudio/check_suara.mjs GAME_FILES_DIR files|tables [part/parts]'); process.exit(2); }
const [part, parts] = share.split('/').map(Number), nat = path.join(root, 'nativeWii');
const walk = (d, end, out = []) => { for (const e of readdirSync(d, { withFileTypes: true })) { const p = path.join(d, e.name); if (e.isDirectory()) walk(p, end, out); else if (e.name.endsWith(end)) out.push(p); } return out; };
const mine = l => l.sort().filter((_, i) => i % parts === part - 1);
const fails = [], t0 = Date.now(), fail = (...a) => { fails.push(a); if (fails.length < 12) console.log('FAIL', ...a); };
let n = 0, loops = 0, rows = 0;
if (what === 'files') {
  for (const p of mine(walk(path.join(nat, 'sound'), '.dspw'))) {
    const b = new Uint8Array(readFileSync(p)), d = readDspw(b);
    if (!equalBytes(writeDspw({ ...d.info, channels: d.channels }), b)) fail(p, 'the rebuilt file differs');
    const bad = checkDspw(b);
    if (bad.length) fail(p, JSON.stringify(bad));
    n++; if (d.info.loop) loops++;
  }
  console.log(`${n} files, ${loops} looped: ${fails.length ? fails.length + ' FAILED' : 'all identical'} (${Date.now() - t0} ms)`);
} else {
  const infos = new Map(), buf = Buffer.alloc(0x80);
  const infoOf = name => {
    if (!infos.has(name)) {
      const f = path.join(root, streamPath(name));
      if (!existsSync(f)) infos.set(name, null);
      else { const fd = openSync(f, 'r'); readSync(fd, buf, 0, 0x80, 0); closeSync(fd); infos.set(name, dspwInfo(new Uint8Array(buf))); }
    }
    return infos.get(name);
  };
  for (const p of mine(walk(path.join(nat, 'rom'), '.arc'))) {
    const fd = openSync(p, 'r'), h = Buffer.alloc(8);
    readSync(fd, h, 0, 8, 0);
    const t = Buffer.alloc(80 * h.readUInt16BE(6)); readSync(fd, t, 0, t.length, 8); closeSync(fd);
    let has = false;
    for (let o = 0; o < t.length; o += 80) if (be32(t, o + 64) === STRQ_TYPE) has = true;
    if (!has) continue;
    for (const m of Arc.parse(new Uint8Array(readFileSync(p))).members) {
      if (m.type !== STRQ_TYPE) continue;
      n++;
      const rq = readStrq(m.data);
      for (const r of rq) {
        const i = infoOf(r.name);
        rows++;
        if (!i) fail(p, r.name, 'no such file');
        else if (patchStrq(m.data, r.name, i) !== m.data) fail(p, m.name, r.name, JSON.stringify(r.values), JSON.stringify(i));
      }
    }
  }
  console.log(`${n} tables, ${rows} rows: ${fails.length ? fails.length + ' FAILED' : 'all as patchStrq() writes them'} (${Date.now() - t0} ms)`);
}
process.exitCode = fails.length ? 1 : 0;
