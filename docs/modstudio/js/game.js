// The player's own game, read on demand: an RVZ / Wii ISO (disc-worker.js) or an extracted folder (File System
// Access API directory, or a webkitdirectory file list). Paths are disc paths below files/: 'nativeWii/rom/...'.
// Nothing is uploaded or written; files are cached in memory up to a small budget.
import { Arc } from './arc.js';

export const ORIGINAL_TMD = 'f426aa79058a402be679306b6cfe7baa880dcc71';    // TMD content hash of the JP disc
const KNOWN = {
  'f426aa79058a402be679306b6cfe7baa880dcc71': 'Dump asli S3HJ08 (Jepang)',
  '9c4c8eada940bfee464a05e106a20fca60287a68': 'ISO Deskripsi Only v1.0',
  '6032f39bec3d7d361b82cd257435e1be1068b42f': 'ISO Full Patch Indo v1.3',
  '092e919e4f70cea17712398c2ebb80e90a2be9be': 'ISO Full Patch Indo v1.3.1',
  'ed9d6bf6e44bd784dca201e29283bdccef14a0a1': 'ISO Full Patch Indo v1.3.2',
  '968e31819dc27d25a7d1f03fddcf4c77960e3769': 'ISO Full Patch Indo v1.4.1',
  'ba67b0ef43a21a4b257c11a74646356744ae1981': 'ISO English Patch v0.1 (beta)',
  'c91ef26e17e12cd124c0c698c98ce91bcb0bf691': 'ISO English Patch v1.0',
  '605c3538ca66518fb7bf96c51fbd7043aad9ae1b': 'ISO English Patch v1.0.1',
};

class Cache {
  constructor(limit = 48 << 20) { this.limit = limit; this.map = new Map(); this.bytes = 0; }
  get(k) { const v = this.map.get(k); if (v) { this.map.delete(k); this.map.set(k, v); } return v; }
  set(k, v) {
    if (this.map.has(k)) { this.bytes -= this.map.get(k).length; this.map.delete(k); }
    this.map.set(k, v); this.bytes += v.length;
    while (this.bytes > this.limit && this.map.size > 1) { const [k0, v0] = this.map.entries().next().value; this.map.delete(k0); this.bytes -= v0.length; }
  }
}

const SOUND_DIR = /^nativeWii\/sound\//;
async function peekFiles(paths, n, fileOf) {
  const out = {};
  for (let i = 0; i < paths.length; i += 16) {
    await Promise.all(paths.slice(i, i + 16).map(async p => { const f = await fileOf(p); if (f) out[p] = new Uint8Array(await f.slice(0, n).arrayBuffer()); }));
  }
  return out;
}

class BaseGame {
  constructor() { this.cache = new Cache(); this.sizes = new Map(); this.aliases = new Map(); this.added = new Map(); }
  /** a file the disc doesn't have, given as bytes: another mod's character, from its skin kit */
  add(path, bytes) { this.added.set(path, bytes); }
  /** sb3umod draft 3 copies: a path the disc doesn't have that reads as another disc file (an extra character's
   *  copy of its base's file, nativeWii/roster/...). has/read/list/heads see it; onDisc() and sizes don't. */
  alias(path, from) { this.aliases.set(path, from); }
  dropAliases(prefix) { for (const p of [...this.aliases.keys()]) if (p.startsWith(prefix)) this.aliases.delete(p); }
  source(path) { return this.aliases.get(path) || path; }
  onDisc(path) { return this.sizes.has(path); }
  /** names in a directory: [{name, dir: bool}] */
  list(dir) {
    const pre = dir.replace(/\/?$/, '/'), seen = new Map();
    for (const p of [...this.sizes.keys(), ...this.aliases.keys(), ...this.added.keys()]) {
      if (!p.startsWith(pre)) continue;
      const rest = p.slice(pre.length), i = rest.indexOf('/');
      const name = i < 0 ? rest : rest.slice(0, i);
      if (!seen.has(name)) seen.set(name, i >= 0);
    }
    return [...seen].map(([name, isDir]) => ({ name, dir: isDir })).sort((a, b) => a.name.localeCompare(b.name));
  }
  has(path) { return this.sizes.has(path) || this.aliases.has(path) || this.added.has(path); }
  async read(path) {
    if (this.added.has(path)) return this.added.get(path);
    path = this.source(path);
    let v = this.cache.get(path);
    if (v) return v;
    v = await this.readRaw(path);
    if (v && !SOUND_DIR.test(path)) this.cache.set(path, v);      // songs of 10 MB would push every ARC out
    return v;
  }
  /** makes the files of a sound folder known to list() (a folder on the disk is only read when it is needed) */
  async indexDir() { }
  /** the first n bytes of many files: {path: Uint8Array} (files that are missing are left out) */
  async peek(paths, n) {
    const out = {};
    for (const p of paths) { const d = await this.read(p); if (d) out[p] = d.subarray(0, n); }
    return out;
  }
  /** ARC entry tables of many files: {path: [[name, type, size]]} */
  async heads(paths, onProgress) {
    const out = await this.diskHeads(paths.filter(p => !this.added.has(p)), onProgress);
    for (const p of paths) if (this.added.has(p)) out[p] = Arc.parse(this.added.get(p)).members.map(m => [m.name, m.type, m.size]);
    return out;
  }
  async diskHeads(paths, onProgress) {
    const out = {};
    let i = 0;
    for (const p of paths) {
      const t = await this.head(this.source(p));
      if (t) out[p] = t;
      if (onProgress && ++i % 25 === 0) onProgress(i, paths.length);
    }
    return out;
  }
}

export class DiscGame extends BaseGame {
  static async open(file, key) {
    const g = new DiscGame();
    g.kind = 'disc'; g.label = file.name;
    g.worker = new Worker(new URL('./disc-worker.js', import.meta.url));
    g.seq = 0; g.calls = new Map();
    g.worker.onmessage = e => {
      const d = e.data, c = g.calls.get(d.id);
      if (!c) return;
      g.calls.delete(d.id);
      if (d.type === 'error') c.rej(new Error(d.message)); else c.res(d);
    };
    g.worker.onerror = e => { for (const c of g.calls.values()) c.rej(new Error('Worker berhenti: ' + (e.message || ''))); g.calls.clear(); };
    const r = await g.call({ type: 'open', file, key });
    g.disc = r.disc;
    for (const [p, s] of r.files) g.sizes.set(p, s);
    g.known = KNOWN[r.disc.tmd] || null;
    g.original = r.disc.tmd === ORIGINAL_TMD;
    return g;
  }
  call(msg) {
    return new Promise((res, rej) => { const id = ++this.seq; this.calls.set(id, { res, rej }); this.worker.postMessage(Object.assign({ id }, msg)); });
  }
  async readRaw(path) { return this.onDisc(path) ? (await this.call({ type: 'read', path })).bytes : null; }
  async diskHeads(paths, onProgress) {
    const out = {};
    for (let i = 0; i < paths.length; i += 100) {
      const part = paths.slice(i, i + 100), t = (await this.call({ type: 'heads', paths: part.map(p => this.source(p)) })).tables;
      for (const p of part) if (t[this.source(p)]) out[p] = t[this.source(p)];
      if (onProgress) onProgress(Math.min(paths.length, i + 100), paths.length);
    }
    return out;
  }
  async peek(paths, n) { return (await this.call({ type: 'peek', paths, n })).bytes; }
  close() { this.worker.terminate(); }
}

function parseHead(h, t) {
  if (h[0] !== 0 || h[1] !== 0x43 || h[2] !== 0x52 || h[3] !== 0x41) return null;
  const cnt = (h[6] << 8) | h[7], rows = [];
  for (let i = 0; i < cnt; i++) {
    const o = i * 80;
    let e = o; while (e < o + 64 && t[e]) e++;
    const be = k => ((t[o + k] << 24) | (t[o + k + 1] << 16) | (t[o + k + 2] << 8) | t[o + k + 3]) >>> 0;
    rows.push([String.fromCharCode(...t.subarray(o, e)), be(64), be(72) >>> 3]);
  }
  return rows;
}

/** A folder from showDirectoryPicker(): the folder holding nativeWii/, nativeWii itself, or DATA (files/nativeWii). */
export class HandleGame extends BaseGame {
  static async open(handle) {
    const g = new HandleGame();
    g.kind = 'folder'; g.label = handle.name;
    let root = handle;
    const child = async (h, n) => { try { return await h.getDirectoryHandle(n); } catch { return null; } };
    let nat = await child(root, 'nativeWii');
    if (!nat && handle.name === 'nativeWii') nat = handle;
    if (!nat) { const f = await child(root, 'files'); if (f) nat = await child(f, 'nativeWii'); }
    if (!nat) { const dd = await child(root, 'DATA'); const f = dd && await child(dd, 'files'); if (f) nat = await child(f, 'nativeWii'); }
    if (!nat) throw new Error('Folder ini tidak berisi nativeWii/. Pilih folder "files" hasil Extract Entire Disc dari Dolphin.');
    g.nat = nat;
    // index rom/ alone (sound/ has 13,000 files: indexDir() reads a folder of it when it is opened)
    const rom = await child(nat, 'rom');
    if (!rom) throw new Error('nativeWii/rom tidak ditemukan.');
    g.handles = new Map();
    const walk = async (h, pre) => {
      for await (const [name, e] of h.entries()) {
        if (e.kind === 'directory') await walk(e, pre + name + '/');
        else { g.sizes.set(pre + name, -1); g.handles.set(pre + name, e); }
      }
    };
    await walk(rom, 'nativeWii/rom/');
    g.disc = { id: 'S3HJ08' };
    g.original = null;              // unknown for a folder
    return g;
  }
  /** sound/ is indexed one folder at a time, when something in it is wanted */
  indexDir(dir) {
    if (!this.dirs) this.dirs = new Map();
    if (!this.dirs.has(dir)) this.dirs.set(dir, (async () => {
      let h = this.nat;
      try { for (const part of dir.split('/').slice(1)) h = await h.getDirectoryHandle(part); } catch { return; }     // not in this folder
      for await (const [name, e] of h.entries()) if (e.kind === 'file') { const p = dir + '/' + name; if (!this.sizes.has(p)) this.sizes.set(p, -1); this.handles.set(p, e); }
    })());
    return this.dirs.get(dir);
  }
  async handleOf(path) {
    if (!this.handles.has(path) && SOUND_DIR.test(path)) await this.indexDir(path.slice(0, path.lastIndexOf('/')));
    return this.handles.get(path);
  }
  async peek(paths, n) { return peekFiles(paths, n, async p => { const h = await this.handleOf(p); return h && h.getFile(); }); }
  async readRaw(path) {
    const h = await this.handleOf(path);
    return h ? new Uint8Array(await (await h.getFile()).arrayBuffer()) : null;
  }
  async head(path) {
    const h = this.handles.get(path);
    if (!h) return null;
    const f = await h.getFile();
    const head = new Uint8Array(await f.slice(0, 8).arrayBuffer());
    if (head.length < 8) return null;
    const cnt = (head[6] << 8) | head[7];
    return parseHead(head, new Uint8Array(await f.slice(8, 8 + cnt * 80).arrayBuffer()));
  }
}

/** <input webkitdirectory> file list (browsers without showDirectoryPicker). */
export class ListGame extends BaseGame {
  static open(files) {
    const g = new ListGame();
    g.kind = 'folder'; g.files = new Map();
    for (const f of files) {
      const rel = (f.webkitRelativePath || f.name).replace(/\\/g, '/');
      const i = rel.indexOf('nativeWii/');
      if (i < 0) continue;
      const p = rel.slice(i);
      g.files.set(p, f); g.sizes.set(p, f.size);
    }
    if (!g.files.size) throw new Error('Tidak ada nativeWii/ di folder ini. Pilih folder "files" hasil Extract Entire Disc.');
    g.label = 'folder'; g.disc = { id: 'S3HJ08' }; g.original = null;
    return g;
  }
  async readRaw(path) { const f = this.files.get(path); return f ? new Uint8Array(await f.arrayBuffer()) : null; }
  async peek(paths, n) { return peekFiles(paths, n, async p => this.files.get(p)); }
  async head(path) {
    const f = this.files.get(path);
    if (!f) return null;
    const head = new Uint8Array(await f.slice(0, 8).arrayBuffer());
    const cnt = (head[6] << 8) | head[7];
    return parseHead(head, new Uint8Array(await f.slice(8, 8 + cnt * 80).arrayBuffer()));
  }
}

/** Node / test helper: a game from a map of path -> async reader */
export class MapGame extends BaseGame {
  constructor(reader, paths, headReader = null) {
    super(); this.reader = reader; this.headReader = headReader;
    for (const p of paths) this.sizes.set(p, -1);
    this.kind = 'test'; this.disc = { id: 'S3HJ08' }; this.original = true;
  }
  readRaw(path) { return this.reader(path); }
  peek(paths, n) { return this.peekReader ? this.peekReader(paths, n) : super.peek(paths, n); }
  async head(path) {
    const d = this.headReader ? await this.headReader(path) : await this.read(path);
    if (!d) return null;
    const cnt = (d[6] << 8) | d[7];
    return parseHead(d.subarray(0, 8), d.subarray(8, 8 + cnt * 80));
  }
}
