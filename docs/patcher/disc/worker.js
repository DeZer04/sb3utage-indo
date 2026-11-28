/* Web Worker of the ISO patcher (docs/patcher/index.html):
 *  - 'ident': what the chosen game file is (disc ID, TMD content hash) from a few reads;
 *  - 'start': runs the patch engine on the user's RVZ or ISO and the .patch file, posting the ISO in chunks to the
 *    page (which writes them to a file or a streaming download). Files are read synchronously (FileReaderSync),
 *    zstd / zlib are decoded with fzstd / fflate (vendor/), AES runs on WebCrypto. The groups are built by helper
 *    workers (pool.js, one per core) when the browser allows workers inside workers, else here. The page
 *    acknowledges every chunk once written, so no more than ~48 MB is ever waiting in memory (phones);
 *  - 'verify': SHA-1 of a saved ISO, read back (the final validation).
 * Same engine and protocol as the Basara 2 Heroes Wii patcher (github_repo/wii/worker.js). */
importScripts('engine.js', 'vendor/fzstd.js', 'vendor/fflate.js');

const LIMIT = 48 << 20;
let pending = 0, waiters = [];
const fail = err => self.postMessage({ type: 'error', message: err && err.user ? err.message : 'Kesalahan tak terduga: ' + (err && err.message || err) });
self.onmessage = e => {
  const d = e.data;
  if (d.type === 'ack') {
    pending -= d.n;
    if (pending <= LIMIT) { const w = waiters; waiters = []; w.forEach(f => f()); }
  } else if (d.type === 'start') start(d.game, d.patch, d.threads, d.key).catch(fail);
  else if (d.type === 'ident') { try { ident(d.game, d.key); } catch (err) { fail(err); } }
  else if (d.type === 'verify') { try { verify(d.file); } catch (err) { fail(err); } }
};

function userError(msg) { const e = new Error(msg); e.user = true; return e; }
const fileReader = (fr, f) => (off, n) => new Uint8Array(fr.readAsArrayBuffer(f.slice(off, off + n)));

function ident(gameFile, key) {
  const fr = new FileReaderSync();
  const game = WiiPatch.openGame(fileReader(fr, gameFile), u8 => fzstd.decompress(u8), WiiPatch.parseKey(key));
  self.postMessage(Object.assign({ type: 'ident' }, WiiPatch.discInfo(game)));
}

function verify(file) {
  const fr = new FileReaderSync(), h = new WiiPatch.Sha1(), size = file.size, step = 16 << 20;
  let last = 0;
  for (let o = 0; o < size; o += step) {
    h.update(new Uint8Array(fr.readAsArrayBuffer(file.slice(o, Math.min(size, o + step)))));
    const now = Date.now();
    if (now - last > 200) { last = now; self.postMessage({ type: 'progress', f: (o + step) / size }); }
  }
  self.postMessage({ type: 'verified', size, sha1: h.hex() });
}

// k helper workers, each with its own reader of the game; [] when nested workers are unavailable or fail to start
async function startPool(gameFile, k, titleKey) {
  if (typeof Worker !== 'function' || !(k > 0)) return [];
  const pool = [];
  for (let i = 0; i < k; i++) {
    let w;
    try { w = new Worker('pool.js'); } catch (_) { break; }
    const calls = new Map(); let seq = 0, onReady;
    const ready = new Promise((res, rej) => { onReady = { res, rej }; });
    const failAll = err => { onReady.rej(err); calls.forEach(c => c.rej(err)); calls.clear(); };
    w.onmessage = e => {
      const d = e.data;
      if (d.type === 'ready') onReady.res();
      else if (d.type === 'error' && d.id === undefined) failAll(d.user ? userError(d.message) : new Error(d.message));
      else {
        const c = calls.get(d.id); calls.delete(d.id);
        if (!c) return;
        if (d.type === 'error') c.rej(d.user ? userError(d.message) : new Error(d.message)); else c.res(d);
      }
    };
    w.onerror = e => { e.preventDefault && e.preventDefault(); failAll(new Error('Worker bantu berhenti' + (e.message ? ': ' + e.message : ''))); };
    w.postMessage({ type: 'init', game: gameFile, titleKey });
    pool.push({ w, ready, exec: job => new Promise((res, rej) => {
      const id = seq++; calls.set(id, { res, rej });
      w.postMessage({ type: 'job', id, job }, [job.data.buffer, job.parts.buffer]);
    }) });
  }
  try {
    await Promise.race([Promise.all(pool.map(p => p.ready)), new Promise((_, rej) => setTimeout(() => rej(new Error('timeout')), 15000))]);
    return pool;
  } catch (err) {
    pool.forEach(p => p.w.terminate());
    if (err && err.user) throw err;               // the game file itself is unusable: same answer without the pool
    return [];
  }
}

async function start(gameFile, patchFile, threads, key) {
  const fr = new FileReaderSync();
  const readP = fileReader(fr, patchFile), zstd = u8 => fzstd.decompress(u8);
  const patch = WiiPatch.parsePatch(readP);
  self.postMessage({ type: 'info', version: patch.man.version, size: patch.man.iso[0] });
  const game = WiiPatch.openGame(fileReader(fr, gameFile), zstd, WiiPatch.parseKey(key));
  const pool = await startPool(gameFile, threads, game instanceof WiiPatch.ISO ? game.parts[0].key : undefined);
  self.postMessage({ type: 'threads', n: pool.length || 1 });
  try {
    const res = await WiiPatch.run({
      game,
      rvzRead: fileReader(fr, gameFile),
      zstd,
      patch,
      take: WiiPatch.payloadReader(readP, patch.dataOffset, patchFile.size, fflate.Unzlib),
      aes: WiiPatch.subtleAes,
      pool,
      write: async u8 => {
        const buf = u8.byteOffset === 0 && u8.byteLength === u8.buffer.byteLength ? u8 : u8.slice();
        pending += buf.length;
        self.postMessage({ type: 'chunk', bytes: buf }, [buf.buffer]);
        if (pending > LIMIT) await new Promise(r => waiters.push(r));
      },
      progress: f => self.postMessage({ type: 'progress', f }),
      log: s => self.postMessage({ type: 'stage', text: s }),
    });
    self.postMessage({ type: 'done', size: res.size });
  } finally {
    pool.forEach(p => p.w.terminate());
  }
}
