// The verifier's worker (module worker in the browser, worker_threads in Node; started by verify-run.js): checks one
// package and asks the page or the tool for the game's files, which it reads from the player's own disc.
//   -> {t: 'ready'}   <- {t: 'start', bytes, game: {original, known} | null}   -> {t: 'call', id, method, args} <- {t: 'answer', id, value | error}
//   -> {t: 'at', where}, {t: 'head', result}, {t: 'finding', f}, {t: 'done', result} | {t: 'fail', message}
import { verifyPackage } from './verify.js';

const node = typeof WorkerGlobalScope === 'undefined';
const port = node ? (await import('node:worker_threads')).parentPort : self;
const calls = new Map();
let seq = 0;
const call = (method, ...args) => new Promise((ok, no) => { const id = ++seq; calls.set(id, { ok, no }); port.postMessage({ t: 'call', id, method, args }); });

/** the opened game, by messages */
class RemoteGame {
  constructor(o) { this.original = o.original; this.known = o.known; this.kept = null; }
  async read(p) {                                     // the last file is kept: an ARC is read twice in a row
    if (this.kept && this.kept[0] === p) return this.kept[1];
    const v = await call('read', p);
    this.kept = [p, v];
    return v;
  }
  list(dir) { return call('list', dir); }
  heads(paths) { return call('heads', paths); }
}

async function start(m) {
  try {
    const result = await verifyPackage(m.bytes, m.game ? new RemoteGame(m.game) : null, {
      onProgress: where => port.postMessage({ t: 'at', where }),
      onStart: r => port.postMessage({ t: 'head', result: { sha256: r.sha256, id: r.id, name: r.name, version: r.version, author: r.author, checked: r.checked } }),
      onFinding: f => port.postMessage({ t: 'finding', f }),
    });
    port.postMessage({ t: 'done', result });
  } catch (e) { port.postMessage({ t: 'fail', message: (e && e.message) || String(e) }); }
}
function got(m) {
  if (m.t === 'start') start(m);
  else if (m.t === 'answer') { const c = calls.get(m.id); calls.delete(m.id); if (m.error !== undefined) c.no(new Error(m.error)); else c.ok(m.value); }
}
if (node) port.on('message', got); else port.onmessage = e => got(e.data);
port.postMessage({ t: 'ready' });
