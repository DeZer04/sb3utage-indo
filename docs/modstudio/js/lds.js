// MT Framework scheduler ("\0LDS", SDL in the game's folders, version 0x13): keyframed properties of named objects
// (lights, fog, sky, filters, effects) over the frames of a stage / mission / cutscene.
//   0x00 "\0LDS", u16 version, u16 record count, u32 hash, u32 ?, u32 0, u32 string table (names are offsets from
//        its "Root"), then from 0x18 records of 24 bytes:
//   object:   u8 kind (1 root, 2 object), ..., +8 u32 name, +12 u32 DTI hash
//   property: u8 kind, u8 XFS type, u16 key count, u32 owner record, u32 name, u32 0, u32 keys offset, u32 values offset
//             a key = u32 (frame << 8 | interpolation: 0 step, 3 linear ...); values by type (f32 / u32 4, colour and
//             vector 16 = 4 floats, float2 8; a resource (type 0x80) = offset from Root of u32 type hash + path)
//   kinds 4 and 5 open / close groups (a sub-object such as mFront of a filter): its properties name the group.
import { be16, be32, f32, cstr } from './bin.js';

const SIZE = { 3: 4, 6: 4, 10: 4, 12: 4, 15: 16, 20: 16, 21: 16, 22: 16, 34: 8, 0x80: 4, 0x18: 4, 2: 4, 1: 4 };

export function isLds(d) { return d.length > 0x30 && d[0] === 0 && d[1] === 0x4C && d[2] === 0x44 && d[3] === 0x53; }

/** -> {objects: [{name, hash, props: Map(name -> {type, keys: [{frame, interp, value}]})}]} */
export function parseLds(d) {
  if (!isLds(d)) throw new Error('not an LDS');
  const n = be16(d, 6), ptr = be32(d, 0x14);
  let base = ptr;
  for (let k = 0; k < 16; k++) if (d[ptr + k] === 0x52 && d[ptr + k + 1] === 0x6F && d[ptr + k + 2] === 0x6F && d[ptr + k + 3] === 0x74) { base = ptr + k; break; }
  const name = o => cstr(d, base + o);
  const objects = [], byRec = new Map();
  let group = null;
  for (let i = 0; i < n; i++) {
    const r = 0x18 + 24 * i, kind = d[r];
    if (kind === 1 || kind === 2) {
      const o = { name: name(be32(d, r + 8)), hash: be32(d, r + 12), kind, props: new Map() };
      objects.push(o); byRec.set(i, o); group = null;
      continue;
    }
    if (kind === 5) { group = name(be32(d, r + 8)); byRec.set(i, { group }); continue; }
    if (kind === 4) { group = null; continue; }
    const type = d[r + 1], cnt = be16(d, r + 2), own = be32(d, r + 4), pn = name(be32(d, r + 8)), ko = be32(d, r + 16), vo = be32(d, r + 20);
    let owner = byRec.get(own), prefix = '';
    if (owner && owner.group !== undefined) { prefix = owner.group + '.'; owner = objects[objects.length - 1]; }
    if (!owner) owner = objects[objects.length - 1];
    if (!owner) continue;
    const sz = SIZE[type] || 4, keys = [];
    for (let k = 0; k < cnt; k++) {
      const p = vo + k * sz;
      if (p + sz > d.length) break;
      let value;
      if (type === 12) value = f32(d, p);
      else if (type === 10) value = be32(d, p) | 0;
      else if (sz === 16 || sz === 8) { value = []; for (let q = 0; q < sz; q += 4) value.push(f32(d, p + q)); }
      else if (type === 0x80) { const v = be32(d, p); value = v && base + v + 4 < d.length ? { type: be32(d, base + v), path: cstr(d, base + v + 4) } : null; }   // a resource: type hash + path
      else value = be32(d, p);
      const kv = be32(d, ko + 4 * k);
      keys.push({ frame: kv >>> 8, interp: kv & 0xFF, value });
    }
    owner.props.set(prefix + pn, { type, keys });
  }
  return { objects };
}

/** the value of object.prop at frame 0 (its first key) */
export function ldsFirst(lds, objName, prop) {
  const o = lds.objects.find(x => x.name === objName);
  const p = o && o.props.get(prop);
  return p && p.keys.length ? p.keys[0].value : undefined;
}
