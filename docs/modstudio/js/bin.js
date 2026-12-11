// Byte helpers shared by the Mod Studio modules (browser and Node).
import { zlibSync, unzlibSync } from '../vendor/fflate-0.8.2/fflate.esm.js';

export const be16 = (b, o) => (b[o] << 8) | b[o + 1];
export const be32 = (b, o) => ((b[o] << 24) | (b[o + 1] << 16) | (b[o + 2] << 8) | b[o + 3]) >>> 0;
export const s32 = (b, o) => (b[o] << 24) | (b[o + 1] << 16) | (b[o + 2] << 8) | b[o + 3];
export const s16 = (b, o) => (be16(b, o) << 16) >> 16;
const F = new DataView(new ArrayBuffer(4));
export function f32(b, o) { F.setUint32(0, be32(b, o)); return F.getFloat32(0); }
export function put16(b, o, v) { b[o] = v >>> 8; b[o + 1] = v; }
export function put32(b, o, v) { b[o] = v >>> 24; b[o + 1] = v >>> 16; b[o + 2] = v >>> 8; b[o + 3] = v; }
export function putf32(b, o, v) { F.setFloat32(0, v); put32(b, o, F.getUint32(0)); }

/** zero-terminated latin-1 string at o */
export function cstr(b, o) { let e = o; while (e < b.length && b[e]) e++; return String.fromCharCode(...b.subarray(o, e)); }
export const latin1 = s => Uint8Array.from(s, c => c.charCodeAt(0) & 0xff);
export const hex = u8 => Array.from(u8, x => x.toString(16).padStart(2, '0')).join('');
export const hex8 = v => (v >>> 0).toString(16).padStart(8, '0');

export function concat(parts) {
  let n = 0;
  for (const p of parts) n += p.length;
  const out = new Uint8Array(n);
  let o = 0;
  for (const p of parts) { out.set(p, o); o += p.length; }
  return out;
}

export function equalBytes(a, b) {
  if (a === b) return true;
  if (!a || !b || a.length !== b.length) return false;
  for (let i = 0; i < a.length; i++) if (a[i] !== b[i]) return false;
  return true;
}

export async function sha1Hex(u8) { return hex(new Uint8Array(await crypto.subtle.digest('SHA-1', u8))); }
export async function sha256Hex(u8) { return hex(new Uint8Array(await crypto.subtle.digest('SHA-256', u8))); }

export const inflateZlib = u8 => unzlibSync(u8);
export const deflateZlib = (u8, level = 6) => zlibSync(u8, { level });

/** Growable byte buffer for writers. */
export class ByteWriter {
  constructor(n = 1024) { this.b = new Uint8Array(n); this.n = 0; }
  need(k) {
    if (this.n + k <= this.b.length) return;
    let m = this.b.length * 2;
    while (m < this.n + k) m *= 2;
    const nb = new Uint8Array(m); nb.set(this.b.subarray(0, this.n)); this.b = nb;
  }
  u8(v) { this.need(1); this.b[this.n++] = v; }
  bytes(u8) { this.need(u8.length); this.b.set(u8, this.n); this.n += u8.length; }
  varint(v) {            // RFC 3284 base-128, most significant group first
    const tmp = [v & 0x7f];
    v = Math.floor(v / 128);
    while (v > 0) { tmp.push(0x80 | (v & 0x7f)); v = Math.floor(v / 128); }
    for (let i = tmp.length - 1; i >= 0; i--) this.u8(tmp[i]);
  }
  result() { return this.b.slice(0, this.n); }
}
