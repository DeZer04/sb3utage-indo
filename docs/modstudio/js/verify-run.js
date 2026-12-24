// Runs the mod data verifier (verify.js) in a worker with a time limit, in the browser and in Node:
//   runVerify(bytes, game | null, {timeout, onProgress}) -> the result of verifyPackage()
// When the check stops moving for `timeout` ms (not counting the time the game's files are being read), the worker is
// ended and the place it was at becomes a crash finding: the game would most likely hang on that data as well.
import { sortFindings, verdictOf } from './verify.js';

const isNode = typeof window === 'undefined' && typeof process !== 'undefined' && !!process.versions && !!process.versions.node;

async function makeWorker(onMessage, onError) {
  const url = new URL('./verify-worker.js', import.meta.url);
  if (isNode) {
    const { Worker: NodeWorker } = await import('node:worker_threads');
    const w = new NodeWorker(url);
    w.on('message', onMessage); w.on('error', e => onError(e)); w.on('exit', c => { if (c) onError(new Error('berhenti (' + c + ')')); });
    return w;
  }
  const w = new Worker(url, { type: 'module' });
  w.onmessage = e => onMessage(e.data);
  w.onerror = e => { e.preventDefault(); onError(new Error(e.message || 'pemeriksa tidak bisa dijalankan')); };
  return w;
}

export function runVerify(bytes, game, { timeout = 60000, onProgress = () => {} } = {}) {
  return new Promise((resolve, reject) => {
    let worker = null, at = '', started = false, over = false, reading = 0, still = 0, last = Date.now();
    const seen = new Map();                             // finding -> its latest state (the counts of copies grow)
    let head = { sha256: '', id: '', name: '', version: '', author: '', checked: { files: 0, members: 0, byType: {}, textures: 0 } };
    const end = () => { over = true; clearInterval(timer); if (worker) worker.terminate(); };
    const partial = (code, text) => {
      const f = { level: 'crash', code, where: at, text, also: 0 }, list = [...seen.values(), f];
      return { ...head, findings: sortFindings(list), verdict: verdictOf(list), unknown: [], complete: false, needGame: false };
    };
    // counted in steps of at most a second: a sleeping PC or a tab in the background doesn't use up the limit
    const timer = setInterval(() => {
      const now = Date.now(), step = Math.min(now - last, 1000);
      last = now;
      if (over || !started || reading) return;
      still += step;
      if (still < timeout) return;
      end();
      resolve(partial('MACET', `Pemeriksaan macet di data ini (lebih dari ${Math.round(timeout / 1000)} detik tanpa kemajuan). Game kemungkinan ikut macet saat memuatnya.`));
    }, Math.min(500, Math.max(50, timeout / 4)));
    const answer = async m => {
      reading++;
      const r = { t: 'answer', id: m.id };
      try {
        if (!['read', 'list', 'heads'].includes(m.method)) throw new Error('permintaan ' + m.method);
        const total = m.method === 'heads' ? m.args[0].length : 0;
        r.value = await game[m.method](...m.args, ...(total ? [(i, n) => onProgress(`${at} ${i}/${n}`)] : []));
      } catch (e) { r.error = (e && e.message) || String(e); }
      reading--; still = 0;
      if (!over) worker.postMessage(r);
    };
    const got = m => {
      if (over) return;
      still = 0;
      if (m.t === 'ready') { started = true; worker.postMessage({ t: 'start', bytes, game: game ? { original: game.original, known: game.known } : null }); }
      else if (m.t === 'call') answer(m);
      else if (m.t === 'at') { at = m.where; onProgress(m.where); }
      else if (m.t === 'head') head = m.result;
      else if (m.t === 'finding') seen.set([m.f.level, m.f.code, m.f.text, m.f.where].join('\n'), m.f);
      else if (m.t === 'done') { end(); resolve(m.result); }
      else if (m.t === 'fail') { end(); reject(new Error(m.message)); }
    };
    makeWorker(got, e => {
      if (over) return;
      end();
      // stopped in the middle of a member: out of memory or the engine gave up
      if (started && at) resolve(partial('BERHENTI', `Pemeriksaan berhenti di data ini (${e.message}). Datanya mungkin meminta memori jauh lebih besar dari yang wajar.`));
      else reject(e);
    }).then(w => { worker = w; if (over) w.terminate(); }, e => { end(); reject(e); });
  });
}
