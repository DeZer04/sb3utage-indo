/* Mod Studio disc reader (classic Web Worker): the player's own RVZ (Dolphin) or Wii ISO, read on demand with the
 * ISO patcher's engine (../../patcher/disc/engine.js: RVZ groups + zstd, ISO AES), nothing written anywhere.
 *   {type:'open', id, file, key}      -> {type:'opened', id, disc: {id, rev, tmd, rvz}, files: [[path, size], ...]}
 *   {type:'read', id, path}           -> {type:'data', id, bytes}            (a whole file below files/)
 *   {type:'peek', id, paths, n}      -> {type:'peeked', id, bytes: {path: the first n bytes}}
 *   {type:'heads', id, paths}         -> {type:'heads', id, tables: {path: [[name, type, size], ...]}} (ARC tables)
 * An ISO is decrypted one 32 KiB cluster at a time (not 2 MiB groups), so scattered small reads stay cheap. */
importScripts('../../patcher/disc/engine.js', '../../patcher/disc/vendor/fzstd.js');

const COMMON_KEY = 'ebe42a225e8593e448d9c5457381aaf7';   // Wii common key, as the ISO patcher and Dolphin build it in
let game = null, part = null, fst = null;

function be32(b, o) { return ((b[o] << 24) | (b[o + 1] << 16) | (b[o + 2] << 8) | b[o + 3]) >>> 0; }

function clusterReader(iso) {
  const cache = new Map(), CL = 0x8000, CD = 0x7C00;
  const cluster = c => {
    let d = cache.get(c);
    if (d) return d;
    const raw = iso.read(iso.base + c * CL, CL);
    if (raw.length < CL) throw new Error('ISO terpotong: file game tidak lengkap.');
    d = new Uint8Array(CD);
    WiiPatch.cbcDec(iso.dk, raw.subarray(0x3D0, 0x3E0), raw, 0x400, CD, d, 0);
    if (cache.size >= 256) cache.delete(cache.keys().next().value);
    cache.set(c, d);
    return d;
  };
  return (off, n) => {
    const out = new Uint8Array(n);
    let o = 0;
    while (n > 0) {
      const c = Math.floor(off / CD), s = off - c * CD, k = Math.min(n, CD - s);
      out.set(cluster(c).subarray(s, s + k), o);
      o += k; off += k; n -= k;
    }
    return out;
  };
}

function open(file, key) {
  const fr = new FileReaderSync();
  const read = (off, n) => new Uint8Array(fr.readAsArrayBuffer(file.slice(off, off + n)));
  game = WiiPatch.openGame(read, u8 => fzstd.decompress(u8), WiiPatch.parseKey(key || COMMON_KEY));
  const info = WiiPatch.discInfo(game);
  if (game instanceof WiiPatch.ISO) part = clusterReader(game);
  else { const gi = game.parts.length - 1; part = (o, n) => game.readPart(gi, o, n); }
  const boot = part(0, 0x440);
  const fstOff = be32(boot, 0x424) * 4, fstSize = be32(boot, 0x428) * 4;
  const f = part(fstOff, fstSize), n = be32(f, 8), names = 12 * n, files = [];
  const nm = i => { const no = (f[12 * i + 1] << 16) | (f[12 * i + 2] << 8) | f[12 * i + 3]; let e = names + no; while (f[e]) e++; return String.fromCharCode(...f.subarray(names + no, e)); };
  (function walk(i, end, path) {
    while (i < end) {
      if (f[12 * i]) { const next = be32(f, 12 * i + 8); if (next <= i || next > n) throw new Error('Struktur FST tidak dikenal.'); walk(i + 1, next, path + nm(i) + '/'); i = next; }
      else { files.push([path + nm(i), be32(f, 12 * i + 4) * 4, be32(f, 12 * i + 8)]); i++; }
    }
  })(1, n, '');
  fst = new Map(files.map(([p, off, size]) => [p, { off, size }]));
  return { disc: info, files: files.map(([p, , size]) => [p, size]) };
}

function readFile(path) {
  const e = fst && fst.get(path);
  if (!e) return null;
  return part(e.off, e.size);
}

function heads(paths) {
  const tables = {};
  for (const p of paths) {
    const e = fst.get(p);
    if (!e || e.size < 8) continue;
    const h = part(e.off, 8);
    if (h[0] !== 0 || h[1] !== 0x43 || h[2] !== 0x52 || h[3] !== 0x41) continue;
    const cnt = (h[6] << 8) | h[7], t = part(e.off + 8, cnt * 80), rows = [];
    for (let i = 0; i < cnt; i++) {
      const o = i * 80;
      let end = o; while (end < o + 64 && t[end]) end++;
      rows.push([String.fromCharCode(...t.subarray(o, end)), be32(t, o + 64), be32(t, o + 72) >>> 3]);
    }
    tables[p] = rows;
  }
  return tables;
}

self.onmessage = e => {
  const d = e.data;
  try {
    if (d.type === 'open') self.postMessage(Object.assign({ type: 'opened', id: d.id }, open(d.file, d.key)));
    else if (d.type === 'read') {
      const bytes = readFile(d.path);
      self.postMessage({ type: 'data', id: d.id, bytes }, bytes ? [bytes.buffer] : []);
    } else if (d.type === 'peek') {
      const bytes = {};
      for (const p of d.paths) { const f = fst.get(p); if (f) bytes[p] = part(f.off, Math.min(d.n, f.size)); }
      self.postMessage({ type: 'peeked', id: d.id, bytes });
    } else if (d.type === 'heads') self.postMessage({ type: 'heads', id: d.id, tables: heads(d.paths) });
  } catch (err) {
    self.postMessage({ type: 'error', id: d.id, message: String(err && err.message || err) });
  }
};
