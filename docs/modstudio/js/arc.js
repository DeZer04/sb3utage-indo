// MT Framework ARC v7 (Wii, big-endian), member level: the same rules as tools/sb3umod/mtarc.py.
//   header "\0CRA" u16 version u16 count; entry name[64] u32 type u32 stored size u32 (size << 3 | flags) u32 offset
// Members keep their stored stream until their data is replaced; a rebuilt ARC has no padding.
import { be16, be32, cstr, inflateZlib, deflateZlib, put32, put16, latin1, hex8 } from './bin.js';

export const TYPES = {
  RMD: 0x58a15856, TEX: 0x241f5deb, PLT: 0x619cf7e7, LMT: 0x76820d81, EFL: 0x6d5ae854, MEF: 0x052cce4e,
  XFS: 0x006f4d08, ARCS: 0x73850d05, ECO: 0x76042fd2, EAN: 0x4e397417, E2D: 0x276de8b7,
};
export const TYPE_NAMES = Object.fromEntries(Object.entries(TYPES).map(([k, v]) => [v, k]));

export class Member {
  constructor(name, type, flags, { data = null, raw = null, size = null } = {}) {
    this.name = name; this.type = type >>> 0; this.flags = flags;
    this.raw = raw; this._data = data;
    this.size = data ? data.length : size;
  }
  get key() { return this.name + ':' + hex8(this.type); }
  get data() {
    if (!this._data) this._data = inflateMember(this.raw, this.size, this.name);
    return this._data;
  }
  setData(data, flags) { this._data = data; this.size = data.length; this.raw = null; if (flags !== undefined) this.flags = flags; }
  get short() { return this.name.split('\\').pop(); }
}

export function inflateMember(raw, size, name = '?') {
  const zl = raw.length >= 2 && raw[0] === 0x78 && ((raw[0] << 8) | raw[1]) % 31 === 0;
  if (raw.length === size && !zl) return raw;
  let d;
  try { d = inflateZlib(raw); } catch (e) {
    if (raw.length === size) return raw;
    throw new Error('ARC member ' + name + ': stream is not zlib');
  }
  if (d.length !== size) throw new Error(`ARC member ${name}: ${d.length} bytes inflated, table says ${size}`);
  return d;
}

export class Arc {
  constructor(version = 7, members = []) { this.version = version; this.members = members; }
  static parse(d) {
    if (d.length < 8 || d[0] !== 0 || d[1] !== 0x43 || d[2] !== 0x52 || d[3] !== 0x41) throw new Error('not an MT ARC');
    const ver = be16(d, 4), cnt = be16(d, 6), ms = [];
    for (let i = 0; i < cnt; i++) {
      const o = 8 + i * 80;
      const name = cstr(d.subarray(o, o + 64), 0);
      const type = be32(d, o + 64), cs = be32(d, o + 68), ds = be32(d, o + 72), off = be32(d, o + 76);
      if (off + cs > d.length) throw new Error('ARC member ' + name + ': past the end of the file');
      ms.push(new Member(name, type, ds & 7, { raw: d.subarray(off, off + cs), size: ds >>> 3 }));
    }
    return new Arc(ver, ms);
  }
  find(name, type) { return this.members.findIndex(m => m.name === name && m.type === type >>> 0); }
  get(name, type) { const i = this.find(name, type); return i >= 0 ? this.members[i] : null; }
  byKey(key) { return this.members.find(m => m.key === key) || null; }
  build(level = 6) {
    const cnt = this.members.length, streams = this.members.map(m => m.raw || deflateZlib(m.data, level));
    let total = 8 + cnt * 80;
    for (const s of streams) total += s.length;
    const out = new Uint8Array(total);
    out.set([0, 0x43, 0x52, 0x41]); put16(out, 4, this.version); put16(out, 6, cnt);
    let off = 8 + cnt * 80;
    this.members.forEach((m, i) => {
      const o = 8 + i * 80, nm = latin1(m.name);
      if (nm.length >= 64) throw new Error('member name too long: ' + m.name);
      out.set(nm, o);
      put32(out, o + 64, m.type); put32(out, o + 68, streams[i].length);
      put32(out, o + 72, ((m.size << 3) | (m.flags & 7)) >>> 0); put32(out, o + 76, off);
      out.set(streams[i], off); off += streams[i].length;
    });
    return out;
  }
}
