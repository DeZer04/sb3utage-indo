// VCDIFF (RFC 3284) encoder for .sb3umod payloads: no secondary compression, no application header, the default
// code table, VCD_SOURCE windows over the whole original member, per-window Adler-32 (xdelta3's bit 4). Greedy LZ77
// with one step of lazy matching over source + target-so-far (hash chains on 4-byte prefixes), the same algorithm as
// tools/sb3umod/vcdiff.py encode(). Decodable by docs/patcher/patcher-core.js, the app's Vcdiff.java and
// xdelta3 -d. The decoder is the patcher's own.
import { ByteWriter } from './bin.js';
export { vcdiffDecode } from '../../patcher/patcher-core.js';

const WINDOW = 1 << 22, MIN_MATCH = 4, HASH_BITS = 16, HMASK = (1 << HASH_BITS) - 1;

function adler32(b, start, len) {
  let a = 1, s = 0;
  for (let i = start, end = start + len; i < end;) {
    const e = Math.min(end, i + 3800);
    for (; i < e; i++) { a += b[i]; s += a; }
    a %= 65521; s %= 65521;
  }
  return ((s << 16) | a) >>> 0;
}

const vlen = v => { let n = 1; while (v >= 128) { v = Math.floor(v / 128); n++; } return n; };
const hash4 = (b, i) => (Math.imul((b[i] << 24) | (b[i + 1] << 16) | (b[i + 2] << 8) | b[i + 3], 0x9E3779B1) >>> (32 - HASH_BITS)) & HMASK;

function encodeWindow(source, tgt, out, chain, near) {
  const S = source.length, n = S + tgt.length;
  const buf = new Uint8Array(n);
  buf.set(source); buf.set(tgt, S);
  const head = new Int32Array(1 << HASH_BITS).fill(-1), prev = new Int32Array(n).fill(-1);
  const insert = i => { if (i + MIN_MATCH <= n) { const h = hash4(buf, i); prev[i] = head[h]; head[h] = i; } };
  for (let i = 0; i < S; i++) insert(i);
  let bestLen = 0, bestAddr = 0;
  const longest = pos => {
    bestLen = 0; bestAddr = 0;
    if (pos + MIN_MATCH > n) return;
    if (near) {                                       // a place the caller knows: taken when it holds
      const c = near(pos - S);
      if (c >= 0) { const lim = Math.min(n - pos, S - c); let k = 0; while (k < lim && buf[c + k] === buf[pos + k]) k++; if (k >= 16) { bestLen = k; bestAddr = c; return; } }
    }
    let cand = head[hash4(buf, pos)], tries = chain;
    const limit = n - pos;
    while (cand >= 0 && tries-- > 0) {
      if (buf[cand] === buf[pos] && buf[cand + 1] === buf[pos + 1] && buf[cand + 2] === buf[pos + 2] && buf[cand + 3] === buf[pos + 3]) {
        // a copy never crosses from the source segment into the target (xdelta3 refuses that: "size too large")
        const lim = cand < S ? Math.min(limit, S - cand) : limit;
        let k = MIN_MATCH;
        while (k < lim && buf[cand + k] === buf[pos + k]) k++;
        if (k > bestLen) { bestLen = k; bestAddr = cand; if (k >= 258 || k === lim) break; }
      }
      cand = prev[cand];
    }
  };
  const worth = (len, a, here) => len >= MIN_MATCH && len > 1 + Math.min(vlen(a), vlen(here - a)) + (len <= 18 ? 0 : vlen(len));
  const data = new ByteWriter(Math.max(1024, tgt.length >> 2)), inst = new ByteWriter(), addr = new ByteWriter();
  let pendStart = -1, pendLen = 0;
  const flush = () => {
    if (!pendLen) return;
    if (pendLen <= 17) inst.u8(1 + pendLen); else { inst.u8(1); inst.varint(pendLen); }
    data.bytes(buf.subarray(pendStart, pendStart + pendLen));
    pendLen = 0; pendStart = -1;
  };
  const addByte = p => { if (!pendLen) pendStart = p; pendLen++; };
  const copy = (len, a, here) => {
    flush();
    const self = a, rel = here - a, mode = vlen(self) <= vlen(rel) ? 0 : 1;
    if (len >= 4 && len <= 18) inst.u8(19 + mode * 16 + (len - 3)); else { inst.u8(19 + mode * 16); inst.varint(len); }
    addr.varint(mode ? rel : self);
  };
  let pos = S;
  while (pos < n) {
    longest(pos);
    let len = bestLen, a = bestAddr;
    if (worth(len, a, pos)) {
      if (pos + 1 < n) {
        longest(pos + 1);
        if (bestLen > len + 1 && worth(bestLen, bestAddr, pos + 1)) { insert(pos); addByte(pos); pos++; len = bestLen; a = bestAddr; }
      }
      copy(len, a, pos);
      for (let i = pos; i < pos + len; i++) insert(i);
      pos += len;
    } else { insert(pos); addByte(pos); pos++; }
  }
  flush();
  const d = data.result(), ins = inst.result(), ad = addr.result();
  const body = new ByteWriter(d.length + ins.length + ad.length + 32);
  body.varint(tgt.length); body.u8(0); body.varint(d.length); body.varint(ins.length); body.varint(ad.length);
  const sum = adler32(tgt, 0, tgt.length);
  body.u8(sum >>> 24); body.u8((sum >>> 16) & 255); body.u8((sum >>> 8) & 255); body.u8(sum & 255);
  body.bytes(d); body.bytes(ins); body.bytes(ad);
  const b = body.result();
  if (S) { out.u8(1 | 4); out.varint(S); out.varint(0); } else out.u8(4);
  out.varint(b.length); out.bytes(b);
}

/** How many bytes of the result a VCDIFF writes itself (its data sections); the rest comes from the source. */
export function vcdiffOwnBytes(d) {
  let p = 5, n = 0;
  const num = () => { let v = 0, c; do { c = d[p++]; v = v * 128 + (c & 127); } while (c & 128); return v; };
  if (d[4] & 4) { const skip = num(); p += skip; }
  while (p < d.length) {
    if (d[p++] & 1) { num(); num(); }
    const len = num(), end = p + len;
    num(); p++;
    n += num(); p = end;
  }
  return n;
}
/**
 * VCDIFF of `target` against `source` (Uint8Arrays). `chain`: hash chain depth (speed vs size). `near(i)`: a place in
 * the source that may hold what the target has at i, or -1 (big files of noise-like data, where a short chain misses it).
 */
export function vcdiffEncode(source, target, chain = 24, near = null) {
  const out = new ByteWriter(Math.max(1024, target.length >> 1));
  out.bytes([0xD6, 0xC3, 0xC4, 0x00, 0x00]);
  for (let w = 0; w < target.length; w += WINDOW) encodeWindow(source, target.subarray(w, Math.min(target.length, w + WINDOW)), out, chain, near && (i => near(w + i)));
  return out.result();
}
