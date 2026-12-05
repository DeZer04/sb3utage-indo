// MT Framework XFS ("\0SFX" on Wii, big-endian, version 8): a class schema followed by one object tree.
//   0x00 "\0SFX", u16 version, u16 flags, u32 class count, u32 definition size (data at 0x10 + it)
//   0x10 u32[class count] class offsets (from 0x10); a class: u32 DTI hash, u16 property count << 1, u16 0, then
//        per property 0x38 bytes: u32 name offset (from 0x10), u8 type, u8 attributes, u16 value size << 1, 48 bytes
//   data: an object = u16 (0x8000 | class index), u16 object id, u32 size (from this field on), then every property of its
//        class in order as u32 count + count values (value size from the schema; classes nest as objects; strings
//        are NUL-terminated; type 0x80 is a resource: u8 2, type name, path). A name can repeat in a class (mGenerate x12): the values then collect in an array.
import { be16, be32, f32, cstr } from './bin.js';

export const XFS_TYPES = {
  1: 'class', 2: 'classref', 3: 'bool', 4: 'u8', 5: 'u16', 6: 'u32', 7: 'u64', 8: 's8', 9: 's16', 10: 's32', 11: 's64',
  12: 'f32', 13: 'f64', 14: 'string', 15: 'color', 16: 'point', 17: 'size', 18: 'rect', 19: 'matrix', 20: 'vector3',
  21: 'vector4', 22: 'quaternion', 32: 'cstring', 34: 'float2', 35: 'float3', 36: 'float4', 45: 'sphere', 47: 'aabb',
  54: 'range', 55: 'rangef', 64: 'vector2',
};

export function isXfs(d) { return d.length > 16 && d[0] === 0 && d[1] === 0x53 && d[2] === 0x46 && d[3] === 0x58; }

/** the schema only: [{hash, props: [{name, type, attr, size}]}] */
export function xfsSchema(d) {
  if (!isXfs(d)) throw new Error('not an XFS');
  const n = be32(d, 8), classes = [];
  for (let i = 0; i < n; i++) {
    const c = 0x10 + be32(d, 0x10 + 4 * i), cnt = be16(d, c + 4) >> 1, props = [];
    for (let k = 0; k < cnt; k++) {
      const p = c + 8 + 0x38 * k;
      props.push({ name: cstr(d, 0x10 + be32(d, p)), type: d[p + 4], attr: d[p + 5], size: be16(d, p + 6) >> 1 });
    }
    classes.push({ hash: be32(d, c), props });
  }
  return { version: be16(d, 4), classes, dataAt: 0x10 + be32(d, 12) };
}

function value(d, p, type, size) {
  switch (type) {
    case 3: case 4: return [d[p], 1];
    case 8: return [(d[p] << 24) >> 24, 1];
    case 5: return [be16(d, p), 2];
    case 9: return [(be16(d, p) << 16) >> 16, 2];
    case 6: return [be32(d, p), 4];
    case 10: return [be32(d, p) | 0, 4];
    case 12: return [f32(d, p), 4];
    case 14: case 32: { let e = p; while (e < d.length && d[e]) e++; return [cstr(d, p), e - p + 1]; }
    case 15: return [[d[p], d[p + 1], d[p + 2], d[p + 3]], 4];
    case 0x80: {          // a resource: u8 kind (2), type name, path (NUL-terminated); "null" + "" when unset
      if (!d[p]) return [null, 1];
      let e = p + 1;
      while (d[e]) e++;
      let e2 = e + 1;
      while (d[e2]) e2++;
      const type = cstr(d, p + 1), path = cstr(d, e + 1);
      return [type === 'null' ? null : { type, path }, e2 + 1 - p];
    }
    default:
      // vectors, matrices, shapes: floats; anything else: the raw bytes
      if ([16, 17, 18, 19, 20, 21, 22, 34, 35, 36, 45, 47, 55, 64].includes(type) && size % 4 === 0) {
        const v = []; for (let k = 0; k < size; k += 4) v.push(f32(d, p + k)); return [v, size];
      }
      return [d.slice(p, p + size), size];
  }
}

/**
 * The object tree: plain objects {$class: hash, $id, <property>: value | [values]}. Arrays (count != 1, or a property
 * that is an array in the schema) stay arrays. opts.strict: throw when an object's size does not match its fields.
 */
export function parseXfs(d, { strict = true } = {}) {
  const schema = xfsSchema(d), cls = schema.classes, warnings = [];
  function object(p) {
    const head = be16(d, p);
    if (!(head & 0x8000)) return [null, 4];
    const c = cls[head & 0x7FFF];
    if (!c) throw new Error('XFS: class ' + (head & 0x7FFF) + ' tidak ada');
    const size = be32(d, p + 4), start = p + 8;
    const o = { $class: c.hash, $id: be16(d, p + 2) };
    let q = start;
    for (const pr of c.props) {
      const n = be32(d, q); q += 4;
      if (n > 1e6) throw new Error(`XFS: ${pr.name}: ${n} nilai`);
      const vals = [];
      for (let k = 0; k < n; k++) {
        if (pr.type === 1 || pr.type === 2) { const [v, len] = object(q); vals.push(v); q += len; }
        else { const [v, len] = value(d, q, pr.type, pr.size); vals.push(v); q += len; }
      }
      const v = n === 1 && !(pr.attr & 0x20) ? vals[0] : vals;
      if (pr.name in o) { if (!o[pr.name] || !o[pr.name].$multi) o[pr.name] = Object.assign([o[pr.name]], { $multi: true }); o[pr.name].push(v); }
      else o[pr.name] = v;
    }
    if (q !== p + 4 + size) {
      const m = `XFS: objek kelas ${c.hash.toString(16)} ${q - p - 4} byte, tabel ${size}`;
      if (strict) throw new Error(m);
      warnings.push(m);
    }
    return [o, 4 + size];
  }
  const [root] = object(schema.dataAt);
  return { root, schema, warnings };
}

/** every object of the tree (depth first) */
export function* xfsObjects(o) {
  if (!o || typeof o !== 'object') return;
  if (o.$class !== undefined) yield o;
  for (const [k, v] of Object.entries(o)) {
    if (k[0] === '$') continue;
    if (Array.isArray(v)) { for (const x of v) if (x && typeof x === 'object' && !(x instanceof Uint8Array)) yield* xfsObjects(x); }
    else if (v && typeof v === 'object' && v.$class !== undefined) yield* xfsObjects(v);
  }
}
