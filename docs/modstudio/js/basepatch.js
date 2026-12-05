// The translation's files for a Dolphin test: reads a launcher .patch (SB3UPAT1, tools/u_make_patch.py) and rebuilds
// only the files a mod touches, from the player's own original game (like docs/patcher/patcher-core.js applyPatch,
// but skipping every other payload without reading it into memory).
//   per file: u16 out path ("S3HJ08/nativeWii/..." or "Textures/..."), u16 disc path ("files/nativeWii/..."),
//   u8 kind (0 VCDIFF against the original, 1 whole), u32 src size, 20 src sha1, u32 dst size, 20 dst sha1,
//   u32 payload size + zlib payload
import { inflateZlib, sha1Hex, hex } from './bin.js';
import { vcdiffDecode } from './vcdiff.js';

class Reader {
  constructor(blob) { this.blob = blob; this.pos = 0; this.buf = new Uint8Array(0); this.at = 0; }
  async need(n) {
    if (this.buf.length - this.at >= n) return;
    const keep = this.buf.subarray(this.at), want = Math.max(n - keep.length, 1 << 20);
    const chunk = new Uint8Array(await this.blob.slice(this.pos, this.pos + want).arrayBuffer());
    this.pos += chunk.length;
    const m = new Uint8Array(keep.length + chunk.length);
    m.set(keep); m.set(chunk, keep.length);
    this.buf = m; this.at = 0;
    if (this.buf.length < n) throw new Error('File .patch terpotong.');
  }
  async bytes(n) { await this.need(n); const b = this.buf.slice(this.at, this.at + n); this.at += n; return b; }
  async skip(n) {
    const inBuf = this.buf.length - this.at;
    if (n <= inBuf) { this.at += n; return; }
    this.pos += n - inBuf; this.buf = new Uint8Array(0); this.at = 0;
  }
  async u8() { return (await this.bytes(1))[0]; }
  async u16() { const b = await this.bytes(2); return (b[0] << 8) | b[1]; }
  async u32() { const b = await this.bytes(4); return ((b[0] << 24) >>> 0) + (b[1] << 16) + (b[2] << 8) + b[3]; }
  async text(n) { return new TextDecoder().decode(await this.bytes(n)); }
}

/** the patch's header: {format, game, id, name, version, files, ...} */
export async function readPatchHeader(blob) {
  const r = new Reader(blob);
  if (await r.text(8) !== 'SB3UPAT1') throw new Error('Ini bukan file .patch SB3Utage.');
  return JSON.parse(await r.text(await r.u32()));
}

/** -> Map(disc path 'nativeWii/...' -> bytes) for the `needed` paths the patch changes */
export async function readTranslationPatch(blob, needed, game, onProgress) {
  const r = new Reader(blob);
  if (await r.text(8) !== 'SB3UPAT1') throw new Error('Ini bukan file .patch SB3Utage.');
  const header = JSON.parse(await r.text(await r.u32()));
  if (header.game !== 'S3HJ08') throw new Error('Patch ini bukan untuk S3HJ08.');
  if (!(header.format >= 1 && header.format <= 2)) throw new Error('Pakai patch lengkap (bukan patch update kecil).');
  const want = new Set(needed.map(p => 'S3HJ08/' + p)), out = new Map();
  for (let i = 0; i < header.files && out.size < want.size; i++) {
    const o = await r.text(await r.u16()), disc = await r.text(await r.u16());
    const kind = await r.u8(), srcSize = await r.u32(), srcSha = hex(await r.bytes(20));
    const dstSize = await r.u32(), dstSha = hex(await r.bytes(20)), n = await r.u32();
    if (!want.has(o)) { await r.skip(n); if (onProgress && i % 200 === 0) onProgress(i, header.files); continue; }
    const payload = inflateZlib(await r.bytes(n));
    let res = payload;
    if (kind === 0) {
      const src = await game.read(disc.replace(/^files\//, ''));
      if (!src || src.length !== srcSize || await sha1Hex(src) !== srcSha) throw new Error('File game berbeda dari disc asli: ' + disc);
      res = vcdiffDecode(src, payload, dstSize);
    }
    if (res.length !== dstSize || await sha1Hex(res) !== dstSha) throw new Error('Hasil patch tidak cocok: ' + o);
    out.set(o.slice('S3HJ08/'.length), res);
  }
  return out;
}
