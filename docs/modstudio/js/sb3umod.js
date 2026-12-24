// .sb3umod v1 (docs/sb3umod-spec.md) in the browser: build a package from the studio's edited ARCs against the
// player's original JP files (member ops, VCDIFF payloads, SHA-1s, copies of shared members), apply a package with
// the spec's merge, and zip a Riivolution folder for Dolphin. Same rules as tools/sb3umod/modpkg.py.
import { zipSync, unzipSync, strToU8, strFromU8 } from '../vendor/fflate-0.8.2/fflate.esm.js';
import { Arc, Member, TYPES } from './arc.js';
import { sha1Hex, sha256Hex, equalBytes, hex8 } from './bin.js';
import { vcdiffEncode, vcdiffDecode } from './vcdiff.js';
import { isTableRow } from './sounds.js';
import { isSoundPath } from './soundlist.js';

export const ID_RE = /^[a-z0-9_-]{1,40}$/;
const MTIME = new Date(Date.UTC(2026, 0, 1));

/** Where byte-identical copies of player members live (tools: a disc-wide index; here the folders that hold them). */
export function copyCandidates(game) {
  const out = [];
  for (const p of game.sizes.keys()) {
    if (!p.endsWith('.arc')) continue;
    if (p.startsWith('nativeWii/rom/enemy/') || p.startsWith('nativeWii/rom/demo/') || p.startsWith('nativeWii/rom/player/')) out.push(p);
  }
  return out.sort();
}

/**
 * Where a sound file holds the same bytes as the game's own: at(i) = the place in `orig` of the 16 bytes `data` has at
 * i, or -1; share = how much of `data` is found (silence left out): 0 for a new recording.
 */
export function sameSound(orig, data) {
  let bits = 12;
  while (1 << bits < orig.length >> 2) bits++;
  const table = new Int32Array(1 << bits).fill(-1);
  const hash = (b, i) => {
    let h = 0, any = 0;
    for (let k = 0; k < 16; k += 4) { const v = b[i + k] | b[i + k + 1] << 8 | b[i + k + 2] << 16 | b[i + k + 3] << 24; any |= v; h = Math.imul(h ^ v, 0x9e3779b1); h ^= h >>> 15; }
    return any ? h >>> (32 - bits) : -1;
  };
  for (let i = 0; i + 16 <= orig.length; i += 8) { const h = hash(orig, i); if (h >= 0) table[h] = i; }
  const at = i => {
    if (i % 8 || i + 16 > data.length) return -1;
    if (i + 16 <= orig.length && equalBytes(orig.subarray(i, i + 16), data.subarray(i, i + 16))) return i;
    const h = hash(data, i), p = h < 0 ? -1 : table[h];
    return p >= 0 && equalBytes(orig.subarray(p, p + 16), data.subarray(i, i + 16)) ? p : -1;
  };
  let n = 0, same = 0;
  for (let i = 0; i + 16 <= data.length; i += 8) if (hash(data, i) >= 0) { n++; if (at(i) >= 0) same++; }
  return { at, share: n ? same / n : 0 };
}

/**
 * edits: Map(disc path -> Arc as the modder wants it). whole: Map(disc path -> bytes) of files that are replaced as they
 * are (sounds). meta: {id, name, version, author, description, ...}.
 * heads: the ARC tables to look for copies in (or a function that reads them; only asked for when there is something to find).
 * Returns {bytes, manifest, copies}. The game must be the original JP disc (the payloads are diffs against it).
 */
export async function buildPackage({ meta, edits, whole = new Map(), game, copies = true, log = () => {}, heads = null, extra = {} }) {
  const files = new Map(), payloads = new Map(), byContent = new Map();
  let n = 0;
  const putPayload = async (src, dst, op, near = null) => {
    const k = (src ? await sha1Hex(src) : '') + ':' + await sha1Hex(dst) + ':' + op;
    if (byContent.has(k)) return byContent.get(k);
    n++;
    let name, data;
    if (op === 'patch') {
      data = near ? vcdiffEncode(src, dst, 4, near) : vcdiffEncode(src, dst);
      if (!equalBytes(vcdiffDecode(src, data, dst.length), dst)) throw new Error('VCDIFF round trip failed');
      name = `payload/${String(n).padStart(4, '0')}.vcdiff`;
    } else { data = dst; name = `payload/${String(n).padStart(4, '0')}.bin`; }
    payloads.set(name, data); byContent.set(k, name);
    return name;
  };
  const memberOps = [];                             // members that may have copies in other ARCs
  for (const path of [...edits.keys()].sort()) {
    const mod = edits.get(path);
    log('Membandingkan ' + path.split('/').pop() + '…');
    const od = await game.read(path);
    if (!od) throw new Error('File asli tidak ada di game: ' + path);
    const oa = Arc.parse(od), ops = [];
    let prev = null;
    for (const m of mod.members) {
      const om = oa.get(m.name, m.type), th = hex8(m.type);
      if (om && equalBytes(om.data, m.data)) { prev = m; continue; }
      if (om) {
        const o = { member: m.name, type: th, flags: m.flags, op: 'patch', src_size: om.size, src_sha1: await sha1Hex(om.data),
          dst_size: m.size, dst_sha1: await sha1Hex(m.data), payload: await putPayload(om.data, m.data, 'patch') };
        ops.push(o); if (!isTableRow(path, m.type)) memberOps.push({ path, o, flags: om.flags });
      } else {
        const o = { member: m.name, type: th, flags: m.flags, op: 'add', dst_size: m.size, dst_sha1: await sha1Hex(m.data),
          payload: await putPayload(null, m.data, 'add') };
        if (prev) o.after = prev.name + ':' + hex8(prev.type);
        ops.push(o);
      }
      prev = m;
    }
    const keys = new Set(mod.members.map(m => m.key));
    for (const om of oa.members) {
      if (keys.has(om.key)) continue;
      const o = { member: om.name, type: hex8(om.type), op: 'remove', src_size: om.size, src_sha1: await sha1Hex(om.data) };
      ops.push(o); memberOps.push({ path, o, flags: om.flags });
    }
    if (ops.length) files.set(path, { path, kind: 'arc', orig_size: od.length, members: ops });
  }
  for (const [path, data] of [...whole].sort((a, b) => (a[0] < b[0] ? -1 : 1))) {
    log('Menambahkan ' + path.split('/').pop() + '…');
    const od = await game.read(path);
    if (od && equalBytes(od, data)) continue;
    const dst = { dst_size: data.length, dst_sha1: await sha1Hex(data) };
    if (!od) { files.set(path, { path, kind: 'file', op: 'add', ...dst, payload: await putPayload(null, data, 'add') }); continue; }
    // the game's own sound with something changed travels as a diff; anything new as a whole file
    const twin = sameSound(od, data), op = twin.share > 0.05 ? 'patch' : 'replace';
    files.set(path, { path, kind: 'file', op, orig_size: od.length, src_size: od.length, src_sha1: await sha1Hex(od), ...dst, payload: await putPayload(op === 'patch' ? od : null, data, op, twin.at) });
  }
  const found = [], lists = [];
  if (copies && memberOps.length) {
    log('Mencari salinan member di ARC lain…');
    const tables = typeof heads === 'function' ? await heads() : heads || await game.heads(copyCandidates(game), (i, k) => log(`Mencari salinan member… ${i}/${k}`));
    for (const { path, o, flags } of memberOps) {
      const type = parseInt(o.type, 16);
      for (const [other, rows] of Object.entries(tables)) {
        if (other === path || edits.has(other)) continue;
        if (!rows.some(([nm, t, size]) => nm === o.member && t === type && size === o.src_size)) continue;
        const om = Arc.parse(await game.read(other)).get(o.member, type);
        if (!om || await sha1Hex(om.data) !== o.src_sha1) continue;
        let f = files.get(other);
        if (!f) { f = { path: other, kind: 'arc', orig_size: game.sizes.get(other) > 0 ? game.sizes.get(other) : (await game.read(other)).length, members: [] }; files.set(other, f); }
        if (f.members.some(x => x.member === o.member && x.type === o.type)) continue;
        const c = { ...o };
        if (c.op !== 'remove') c.flags = c.flags !== flags ? c.flags : om.flags;
        f.members.push(c);
        found.push(other + ' ' + o.member);
        if (type === TYPES.ECO && o.op === 'patch') lists.push([path, other, o.member]);
        // a model patched here may name textures the mod ADDS next to it: the copy's ARC gets those members too
        if (o.type === '58a15856' && o.op === 'patch') {
          for (const x of (files.get(path).members || []).filter(y => y.op === 'add' && y.type === '241f5deb')) {
            if (!f.members.some(y => y.member === x.member && y.type === x.type)) { f.members.push({ ...x }); found.push(other + ' + ' + x.member); }
          }
        }
      }
    }
  }
  // a list of effects patched here may name effects the mod ADDS next to it: the copy's ARC (the character as an
  // opponent) gets those too, pictures before its first effect and effects before the list, as the game has them
  for (const [path, other, list] of lists) {
    const f = files.get(other), arc = Arc.parse(await game.read(other)), names = arc.members.map(m => ({ key: m.key, type: m.type }));
    for (const x of (files.get(path).members || []).filter(y => y.op === 'add' && /^effect\\/i.test(y.member))) {
      const type = parseInt(x.type, 16), key = x.member + ':' + x.type;
      if (names.some(m => m.key === key) || f.members.some(y => y.member === x.member && y.type === x.type)) continue;
      const at = names.findIndex(m => (type === TYPES.EFL || type === TYPES.E2D ? m.key === list + ':' + hex8(TYPES.ECO) : [TYPES.EFL, TYPES.E2D, TYPES.ECO, TYPES.MEF].includes(m.type)));
      const c = { ...x };
      if (at > 0) c.after = names[at - 1].key; else delete c.after;
      names.splice(at < 0 ? names.length : at, 0, { key, type });
      f.members.push(c); found.push(other + ' + ' + x.member);
    }
  }
  const manifest = { format: 'sb3umod', format_version: 1, game: 'S3HJ08', ...meta, requires: meta.requires || [],
    conflicts: meta.conflicts || [], files: [...files.keys()].sort().map(p => files.get(p)) };
  const errs = checkManifest(manifest, new Set([...payloads.keys(), ...Object.keys(extra)]));
  if (errs.length) throw new Error('mod.json: ' + errs.join('; '));
  const z = { 'mod.json': [strToU8(JSON.stringify(manifest, null, 1)), { level: 6, mtime: MTIME }] };
  // sound hardly gets smaller, and a silent song would look like a zip bomb to the library: big ones are stored
  for (const [k, v] of [...payloads].sort()) z[k] = [v, { level: k.endsWith('.bin') && v.length > 1 << 20 ? 0 : 6, mtime: MTIME }];
  for (const [k, v] of Object.entries(extra).sort()) z[k] = [v, { level: 0, mtime: MTIME }];   // PNGs are compressed
  return { bytes: zipSync(z), manifest, copies: found };
}

export function checkManifest(man, names) {
  const err = [];
  if (man.format !== 'sb3umod') err.push('format');
  if (!(man.format_version >= 1)) err.push('format_version');
  else if (man.format_version > 1) err.push('format_version ' + man.format_version + ' lebih baru dari studio ini');
  if (man.game !== 'S3HJ08') err.push('game');
  if (!ID_RE.test(man.id || '')) err.push('id harus [a-z0-9_-]{1,40}');
  for (const k of ['name', 'version', 'author']) if (!man[k]) err.push(k + ' kosong');
  // a package may be only a texture pack (textures/...): files is then empty
  if (!Array.isArray(man.files) || (!man.files.length && !(names && [...names].some(n => n.startsWith('textures/'))))) err.push('files kosong');
  for (const f of man.files || []) {
    if (!/^nativeWii\//.test(f.path || '') || f.path.split('/').some(p => !p || p === '.' || p === '..')) err.push('path ' + f.path);
    const ops = f.kind === 'arc' ? f.members || [] : [f];
    for (const o of ops) {
      if (!['patch', 'replace', 'add', 'remove'].includes(o.op)) err.push('op ' + o.op);
      if (o.op !== 'remove' && o.op !== undefined && names && !names.has(o.payload)) err.push('payload ' + o.payload);
    }
  }
  return err;
}

/** Unzip a package: {manifest, files: {name: Uint8Array}, sha256} */
export async function readPackage(bytes) {
  let files;
  try { files = unzipSync(bytes); } catch (e) { throw new Error('Bukan paket .sb3umod (zip rusak).'); }
  if (!files['mod.json']) throw new Error('Bukan paket .sb3umod (mod.json tidak ada).');
  const manifest = JSON.parse(strFromU8(files['mod.json']));
  const errs = checkManifest(manifest, new Set(Object.keys(files)));
  if (errs.length) throw new Error('mod.json: ' + errs.join('; '));
  return { manifest, files, sha256: await sha256Hex(bytes) };
}

/**
 * The rules weighed before merging (as tools/sb3umod precheck and the app's ModLayer): {id: reason} of the mods
 * that stay off. Base tag 'jp' or 'id@version'; conflicts from the top of the order down (the higher one stays on);
 * requires: kept and lower in the order, until nothing changes. `packages` lowest priority first.
 */
export function precheck(packages, baseTag = 'jp', already = {}) {
  const refused = { ...already }, baseId = baseTag.split('@')[0];
  for (const { manifest: m } of packages) {
    if (refused[m.id]) continue;
    const b = m.bases || {};
    if (b.any === false && !(b.tested || []).includes(baseTag) && !(b.tested || []).includes(baseId)) refused[m.id] = 'hanya untuk: ' + (b.tested || []).join(', ');
  }
  const kept = [];
  for (let i = packages.length - 1; i >= 0; i--) {
    const m = packages[i].manifest;
    if (refused[m.id]) continue;
    const clash = kept.find(k => (m.conflicts || []).includes(k.manifest.id) || (k.manifest.conflicts || []).includes(m.id));
    if (clash) refused[m.id] = 'tidak bisa aktif bersama ' + clash.manifest.name; else kept.unshift(packages[i]);
  }
  for (let again = true; again;) {
    again = false;
    for (let i = 0; i < kept.length && !again; i++) {
      for (const need of kept[i].manifest.requires || []) {
        const at = kept.findIndex(k => k.manifest.id === need);
        if (at >= 0 && at < i) continue;
        refused[kept[i].manifest.id] = at < 0 ? `butuh mod ${need} aktif` : `butuh ${need} di bawahnya dalam urutan`;
        kept.splice(i, 1); again = true; break;
      }
    }
  }
  return refused;
}

/** Where a member the base lacks goes: after `after`, else after its neighbour in the original, else last/first. */
function insertAt(arc, orig, o) {
  if (o.after) { const k = arc.members.findIndex(m => m.key === o.after); if (k >= 0) return k + 1; }
  const i = o.op === 'add' || !orig ? -1 : orig.find(o.name, o.type);
  for (let j = i - 1; j >= 0; j--) { const k = arc.find(orig.members[j].name, orig.members[j].type); if (k >= 0) return k + 1; }
  return o.op === 'add' || i < 0 ? arc.members.length : 0;
}

/**
 * The spec's merge of packages (lowest priority first) onto a base: `base(path)` gives the base file (the
 * translation patch's file, or null for the disc's), the originals come from `game` (the JP disc).
 * Returns {files: Map(path -> bytes), refused: [[id, reason]], create, kept: [ids]}.
 */
export async function applyPackages(game, packages, base = async () => null, baseTag = 'jp') {
  const failed = {};
  let refused, active;
  for (;;) {
    refused = precheck(packages, baseTag, failed);
    active = [];
    let again = false;
    for (const pkg of packages) {
      if (refused[pkg.manifest.id]) continue;
      try { active.push({ pkg, ops: await resolveOps(game, pkg) }); }
      catch (e) { failed[pkg.manifest.id] = e.message; again = true; break; }
    }
    if (!again) break;
  }
  const paths = [...new Set(active.flatMap(a => [...a.ops.keys()]))].sort(), files = new Map();
  let create = false;
  for (const path of paths) {
    const fromBase = await base(path), od = await game.read(path);
    let current = fromBase || od, arc = null, orig = null;
    for (const a of active) {
      const e = a.ops.get(path);
      if (!e) continue;
      if (e.kind === 'file') { current = e.data; arc = null; if (!od && !fromBase) create = true; continue; }
      if (!arc) arc = Arc.parse(current);
      if (!orig) orig = Arc.parse(od);
      for (const o of e.ops) {
        const i = arc.find(o.name, o.type);
        if (o.op === 'remove') { if (i >= 0) arc.members.splice(i, 1); }
        else if (i >= 0) arc.members[i].setData(o.data, o.flags);
        else arc.members.splice(insertAt(arc, orig, o), 0, new Member(o.name, o.type, o.flags, { data: o.data }));
      }
    }
    files.set(path, arc ? arc.build() : current);
  }
  return { files, create, refused: Object.entries(refused), kept: active.map(a => a.pkg.manifest.id) };
}

async function resolveOps(game, { manifest, files: zf }) {
  const out = new Map(), arcs = new Map();
  const result = async (o, src, what) => {
    if (o.op !== 'add') {
      if (!src) throw new Error(what + ': tidak ada di disc asli');
      if (src.length !== o.src_size || await sha1Hex(src) !== o.src_sha1) throw new Error(what + ': berbeda dari disc asli');
    }
    if (o.op === 'remove') return null;
    const pl = zf[o.payload];
    if (!pl) throw new Error(what + ': payload ' + o.payload + ' tidak ada');
    const res = o.op === 'patch' ? vcdiffDecode(src, pl, o.dst_size) : pl;
    if (res.length !== o.dst_size || await sha1Hex(res) !== o.dst_sha1) throw new Error(what + ': hasil tidak cocok');
    return res;
  };
  for (const f of manifest.files) {
    const od = await game.read(f.path), name = f.path.split('/').pop();
    if (Number.isInteger(f.orig_size) && f.orig_size >= 0 && (!od || od.length !== f.orig_size)) throw new Error(name + ': bukan file disc asli (ukuran berbeda)');
    if (f.kind === 'file') { out.set(f.path, { kind: 'file', data: await result(f, f.op === 'add' ? null : od, name) }); continue; }
    if (!od) throw new Error(name + ': tidak ada di disc asli');
    let oa = arcs.get(f.path);
    if (!oa) { oa = Arc.parse(od); arcs.set(f.path, oa); }
    const ops = [];
    for (const m of f.members) {
      const type = parseInt(m.type, 16), om = oa.get(m.member, type);
      ops.push({ op: m.op, name: m.member, type, flags: m.flags || 0, after: m.after,
        data: await result(m, om ? om.data : null, name + ' ' + m.member) });
    }
    out.set(f.path, { kind: 'arc', ops });
  }
  return out;
}

/** The layer's XML, the same text as tools/sb3umod and the app write (create only when a mod adds a file). */
export function riivolutionXml(create = false) {
  return `<wiidisc version="1" root="">
  <id game="S3H" disc="0" version="0" />
  <options>
    <section name="Sengoku Basara 3 Utage (Mods)">
      <option name="Mods" default="1">
        <choice name="Aktif">
          <patch id="sb3umods" />
        </choice>
      </option>
    </section>
  </options>
  <patch id="sb3umods">
    <folder external="/sb3umods" disc="/nativeWii" create="${create ? 'true' : 'false'}" recursive="true" />
  </patch>
</wiidisc>
`;
}

/** A zip to extract into Dolphin's Load/Riivolution/: riivolution/zz_sb3umods.xml + sb3umods/<below nativeWii>. */
export function riivolutionZip(files, create = false) {
  const z = { 'riivolution/zz_sb3umods.xml': [strToU8(riivolutionXml(create)), { level: 6, mtime: MTIME }] };
  for (const [p, d] of files) z['sb3umods/' + p.slice('nativeWii/'.length)] = [d, { level: isSoundPath(p) ? 0 : 1, mtime: MTIME }];
  return zipSync(z);
}
