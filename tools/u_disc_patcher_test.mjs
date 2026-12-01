// Runs the disc patcher's engine (docs/patcher/disc/engine.js, the same code the browser runs) in Node on a real
// game file and .patch, with helper threads like the browser's pool, and compares the result with the patch's
// reference (size + SHA-1). The SHA-1 is computed twice: Node's crypto and the engine's own Sha1 (the one the page
// uses for the final validation), so that one is checked too.
//   node tools/u_disc_patcher_test.mjs GAME.rvz|iso PATCH.patch [OUT.iso|-] [--threads N]
import { closeSync, openSync, readSync, fstatSync, writeSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';
import { Worker, isMainThread, parentPort, workerData } from 'node:worker_threads';
import os from 'node:os';
import path from 'node:path';

const here = path.dirname(fileURLToPath(import.meta.url));
const disc = path.join(here, '..', 'docs', 'patcher', 'disc');
const require = createRequire(import.meta.url);
const WiiPatch = require(path.join(disc, 'engine.js'));
const fzstd = require(path.join(disc, 'vendor', 'fzstd.js'));
const fflate = require(path.join(disc, 'vendor', 'fflate.js'));
const COMMON_KEY = 'ebe42a225e8593e448d9c5457381aaf7';

function reader(file) {
  const fd = openSync(file, 'r');
  const read = (off, n) => {
    const b = new Uint8Array(n);
    let got = 0;
    while (got < n) { const k = readSync(fd, b, got, n - got, off + got); if (k <= 0) break; got += k; }
    return got < n ? b.subarray(0, got) : b;
  };
  return { read, size: fstatSync(fd).size, close: () => closeSync(fd) };
}
const zstd = u8 => fzstd.decompress(u8);

if (!isMainThread) {
  // helper: builds whole groups (game data, hash tree, AES) like docs/patcher/disc/pool.js
  const g = reader(workerData.game);
  const game = WiiPatch.openGame(g.read, zstd, null, workerData.titleKey);
  const aes = await WiiPatch.subtleAes(game.parts[game.parts.length - 1].key);
  parentPort.on('message', async job => {
    const res = await WiiPatch.doGroup(job, game, aes);
    parentPort.postMessage({ id: job.id, out: res.out, data: job.data }, [res.out.buffer, job.data.buffer]);
  });
  parentPort.postMessage({ ready: true });
} else {
  const args = process.argv.slice(2);
  const ti = args.indexOf('--threads');
  const threads = ti >= 0 ? +args.splice(ti, 2)[1] : Math.max(1, Math.min(8, os.cpus().length - 1));
  const [gamePath, patchPath, outPath] = args;
  if (!patchPath) { console.error('usage: node tools/u_disc_patcher_test.mjs GAME PATCH [OUT.iso|-] [--threads N]'); process.exit(2); }
  const t0 = Date.now();
  const g = reader(gamePath), p = reader(patchPath);
  const patch = WiiPatch.parsePatch(p.read);
  const m = patch.man;
  console.log(`patch: ${m.name || ''} v${m.version}${m.from ? ' (from v' + m.from + ')' : ''} game ${m.game || '-'} format ${m.format || 2}` +
    ` · ${Object.keys(m.xdelta || {}).length} xdelta, ${Object.keys(m.whole || {}).length} whole · expects ${m.iso[0]} ${m.iso[1]}`);
  const game = WiiPatch.openGame(g.read, zstd, WiiPatch.parseKey(COMMON_KEY));
  const info = WiiPatch.discInfo(game);
  console.log(`game: ${info.id} rev ${info.rev} ${info.rvz ? 'RVZ' : 'ISO'} tmd ${info.tmd}`);
  const titleKey = game instanceof WiiPatch.ISO ? game.parts[0].key : undefined;
  const workers = [];
  for (let i = 0; i < threads; i++) {
    const w = new Worker(fileURLToPath(import.meta.url), { workerData: { game: gamePath, titleKey } });
    const calls = new Map();
    let seq = 0;
    const ready = new Promise(res => w.once('message', res));
    w.on('message', d => { if (d.id !== undefined) { calls.get(d.id)(d); calls.delete(d.id); } });
    w.on('error', e => { console.error('helper failed:', e); process.exit(1); });
    workers.push({ w, ready, exec: job => new Promise(res => { const id = seq++; calls.set(id, res); w.postMessage({ ...job, id }, [job.data.buffer, job.parts.buffer]); }) });
  }
  await Promise.all(workers.map(x => x.ready));
  const out = outPath && outPath !== '-' ? openSync(outPath, 'w') : null;
  const h = createHash('sha1'), own = new WiiPatch.Sha1();
  let size = 0, last = 0;
  try {
    await WiiPatch.run({
      game, rvzRead: g.read, zstd, patch,
      take: WiiPatch.payloadReader(p.read, patch.dataOffset, p.size, fflate.Unzlib),
      aes: WiiPatch.subtleAes, pool: workers,
      write: async u8 => { h.update(u8); own.update(u8); size += u8.length; if (out) writeSync(out, u8); },
      progress: f => { if (Date.now() - last > 15000) { last = Date.now(); console.log(`  ${(f * 100).toFixed(0)}%`); } },
      log: () => {},
    });
  } catch (e) {
    console.log('FAILED:', e.message);
    process.exit(1);
  } finally {
    workers.forEach(x => x.w.terminate());
    if (out) closeSync(out);
  }
  const sha = h.digest('hex'), ownSha = own.hex();
  const ok = size === m.iso[0] && sha === m.iso[1] && ownSha === sha;
  console.log(`result: ${size} bytes sha1 ${sha} (engine Sha1 ${ownSha === sha ? 'same' : 'DIFFERENT: ' + ownSha}) ` +
    `in ${((Date.now() - t0) / 1000).toFixed(0)} s, ${threads} helper(s): ${ok ? 'IDENTICAL to the reference' : 'MISMATCH'}`);
  process.exit(ok ? 0 : 1);
}
