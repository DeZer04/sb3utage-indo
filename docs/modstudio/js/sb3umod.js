// .sb3umod (docs/sb3umod-spec.md, draft 3) in the browser: build a package from the studio's edited ARCs against the
// player's original JP files (member ops, VCDIFF payloads, SHA-1s, copies of shared members), apply a package with
// the spec's merge, and zip a Riivolution folder for Dolphin. Same rules as tools/sb3umod/modpkg.py.
// Draft 3 (format_version 2): extra playable characters (`characters`, their files below nativeWii/roster/<mod>/<char>/)
// and copies of disc files at new paths (`from`), merged into nativeWii/roster/roster.toml for the runtime.
import { zipSync, unzipSync, strToU8, strFromU8 } from '../vendor/fflate-0.8.2/fflate.esm.js';
import { Arc, Member, TYPES } from './arc.js';
import { sha1Hex, sha256Hex, equalBytes, hex8 } from './bin.js';
import { vcdiffEncode, vcdiffDecode, vcdiffOwnBytes } from './vcdiff.js';
import { isTableRow } from './sounds.js';
import { isSoundPath } from './soundlist.js';
import { assetsFor } from './fx.js';
import { parseWrapper } from './rmd.js';

/**
 * May a mod change the 3D model of another mod's character (a skin)? The one switch for it. true: a skin carries its
 * difference from the character (format_version 4). false: textures only, whole, as apps of format 2 read them, and a
 * changed model is refused at the export. Reading a format 4 package doesn't depend on it.
 */
export const MODEL_SKINS = { on: true };

export const ID_RE = /^[a-z0-9_-]{1,40}$/;
export const FORMAT_VERSION = 5;                 // 2 (draft 3): `from` on files and `characters`; 3: `former_ids`; 4: `patch` in a skin; 5: `copy` in an add
export const CHAR_ID_RE = /^[a-z0-9_]{1,24}$/;
export const BASE_COUNT = 30;                    // the game's generals, pl000..pl029
export const ROSTER_DIR = 'nativeWii/roster/';
export const ROSTER_PATH = 'nativeWii/roster/roster.toml';
export const SELECT_ARC_PATH = 'nativeWii/roster/select.arc';
export const ELEMENT7_ARC_PATH = 'nativeWii/roster/element7.arc';
// A character's own element on the select screen's status panel (the game's six, and quake = 揺, element 7, B4S's 7th
// with its own icon (element7.arc below) and its own proc in battle (the runtime's utage_element7.cpp); the base's
// when absent). Same list as tools/sb3umod/modpkg.py ROSTER_ELEMENTS (the runtime's element ids 1..7 in this order).
export const ROSTER_ELEMENTS = ['fire', 'lightning', 'dark', 'light', 'ice', 'wind', 'quake'];
// The select screen's page groups after page 0 (the game's own generals), in page order: [id, title]. A character's
// `group` names one; without one it is 'mod'. Same list as tools/sb3umod/modpkg.py ROSTER_GROUPS (and the runtime's).
export const ROSTER_BASE_TITLE = 'Basara 3 Utage';
export const ROSTER_GROUPS = [['b4s', 'Basara 4 Sumeragi'], ['b2h', 'Basara 2 Heroes'], ['yd', 'Sanada Yukimura-den'],
  ['npc', 'Utage NPC Generals'], ['mod', 'Mods']];
// nativeWii/roster/select.arc, the page title canvas the runtime draws into: modpkg.SELECT_ARC_B64, the same bytes
// in every applier (sha1 a99ef745b15faa9d33ea27571ba6b1bb2063dede).
export const SELECT_ARC_B64 = 'AENSQQAHAAFyb3N0ZXJcc2VsZWN0XHRpdGxlAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAJB9d'
  + '6wAAAOMACAoCAAAAWHja7c09SgQxGAbgb1bsRDzClmtn4QFstrWQAadSUFIIKwszWbC08woewjMas1FEZKxsnyfk78ubJIZ1HxEv'
  + 'tS9jxt2YpvdSF123jJNYjNttrruh9tW+WtrZjwuPbexqe/vKzOduvnOvdb6IP/Tr4axm9ucHpZTnlu3a/7H4vHf462UAAAAAAAAA'
  + 'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAACYc9ynp7wb07S6vD6/Om21oylt'
  + '0n2+zQ95k/7z+Af+PB4b';
const selectArc = () => Uint8Array.from(atob(SELECT_ARC_B64), ch => ch.charCodeAt(0));
// nativeWii/roster/element7.arc: element 7's (quake, 揺) icon, one member roster\element7\icon (rTexture 128x128 laid
// out like the game's element atlas common_008, the icon in cell 0; owner-approved 2026-12-20): modpkg.ELEMENT7_ARC_B64,
// the same bytes in every applier (sha1 16fc49f466cc3867ddf86d6dae965779fe55072e). The runtime puts it on the element
// panes while element 7 shows.
export const ELEMENT7_ARC_B64 = 'AENSQQAHAAFyb3N0ZXJcZWxlbWVudDdcaWNvbgAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAJB9d6wAA'
  + 'BKAABAoCAAAAWHja7dnBa9tWAAZweaI4l23Jf5AsYUluHhvsmikuTcwYoWQstwXJGp69NpBm0GOaWJu8auCDDj740KRWiMEq8cEHHXSw'
  + 'izV0UIYHOTSHwOxNAQeU4kIHOSx7T7KytY3pxugY9PsJ50nW05Pa8L2n98IsXV1kGOZb8hllLsGvird+P6d7d0aZYeaN1ZWVNXKwRD5T'
  + '5BM5p+cif7nghv+TfLNe6de5vN4XF/UKpJxhBli8uhQjdeh59vz8fD2ou77kn1xn6PGV51r+DwzTW47EGJkLjmP+dwuMqs0wSlJP1z1t'
  + '2vQMvWiF/6mqtuBfZXrlhCLMMEXXcMz9raFBd5C5GLkDAwCvTOy5VNOMBgmWOZrgWmWUWY4Ujw1H1WoVkt35ulfNFDSFL1p5gWyb5r42'
  + 'RPfULD26ZCPfalOm5+/zpNamuun/zPrXZw29YC2TrldPkJYVlbRc0Kp3615wvuiGzxb0Hgyjp2nvMcwY5Gm06bD/edm/DOD1NcMUrKDU'
  + 'M/0y0S/TZBR2tqJ5wagEWSX58lNazSh8mN+XbWH2Sa+wTY54M+6lFKH08Gm5l1O43U6VzfOO1pMPLHPizO6mbNGRejl30hZt0b+a3KW4'
  + 'EbRhi5WGSkpHaibVDXpmK2o6hhM8CX1KNavwejq4H+mLrODVSc/0y0S/TM/gFw/Qz/mgMsz5oPIi4cFev1Q4P7P3dxsK1xSflr2Uyh9F'
  + 'ad53H9KjA6spduccySbnjqIk55J7jR79uTlSuBnjeZ7mfa9D3iI2W1KpQVs3JyqderzAhzl/oRRoP1DNhDkfVAIg/383/2pYZmmp+lkv'
  + 'bHSvHUYVoTbhj+dkJCcJlwsb7lyv3CtXWYM1J2yxmzqK1pN7nV7uzG6TkZ2O745Gk16P19i9zl5nt1HpdFOOVGMP3DPbkSod0kLOjLcn'
  + 'H7n1OG2b9BCSJ3sp2lP0cvQ9wZZK23lBEaoZWp/m3ZHq8fxHtDTGFQ75B/gH+U88Ow8oWH7Os4oQvPcrfDAPUDfDeUGVpWlvkyyT8Zzk'
  + 'udSosc1kS1Lo7Hx7t9HaCUZzmtVwVLfpqM4243aSvMXHa+O0nzBYe4f2DJVOq9nSmmKNbT9wFTvZkx+59Fq/hSTZpOass/NkuBlvZ357'
  + '73AozPnBDwarcHq6W6k06FPu/Vz6xSDzgou8J56dB4TzAoDXXmTwapg8G6zz0bW/fDboF0bJfqhoKYLM3fuV1Pnup4/dU33uyfV2qzz/'
  + 'zhg/plqGc/h9d7/5jTFh5Gqy++PJiMLJY2qJ1tdI76HwpyP1k+aJ99jIyWMyp00qHJ1L+O8cwr1jw/FOuw9qbOm+/m7xjj5vnpLZvlfT'
  + 'C5bpbQ3RvwFU08a+Ni3PVu/ms3QNcLn/Zxr2/XCdLxLBLxjgVb4/KMKVT+ne8Avngt6jaAW9h+nR3mO5v9749uMYE6zmlxOmv7q/wBSP'
  + 'gwSHPRJdzb+8ZQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAID/hbcWxdtrX6+Kt6Y++eyD69P+'
  + 'd2+KX4k3xJtrH37+pbBy8180/gdgt/Hw';
const element7Arc = () => Uint8Array.from(atob(ELEMENT7_ARC_B64), ch => ch.charCodeAt(0));
const TYPE_RE = /^[0-9a-f]{8}$/, SHA1_RE = /^[0-9a-f]{40}$/;
const MTIME = new Date(Date.UTC(2026, 0, 1));

// a file the disc itself has (not a character's working copy); a game opened without a list of its files (the
// checker's folder reader) only knows by reading
const present = async (game, path) => !!((game.has && game.has(path)) || await game.read(path));
const onDisc = async (game, path) => (game.aliases && game.aliases.has(path) ? false : present(game, path));
/** An extra character's folder on the disc: its files mirror its base's paths below it. */
export const characterDir = (modId, charId) => `nativeWii/roster/${modId}/${charId}`;
/**
 * The game keeps the name of a file it loads in 64 bytes, copied without a look at its length (0x80729A84), and counts the file's
 * users right behind it (0x80725FCC). With 65 or 66 letters the count is wrong and the file is never let go; from 67 on counting
 * changes the name itself, the game looks for a file that isn't there and the loading screen never ends.
 */
export const NAME_LETTERS = 63, NAME_BREAKS = 67;
/** So many letters may a mod's id and its character's have together: then no file of a general is too long (rom/player/plNNN/plNNN_ev_face_2p). */
export const IDS_LETTERS = 21;
/** Is this file of a character's folder loaded by its own path? The others are laid over the general's file and keep its short name. */
function byOwnPath(c, rel) {
  const pl = 'pl' + String(c.base).padStart(3, '0');
  return /^(ui|portrait|rom\/demo\/evp\/evp\d{3}_\d\d|rom\/jpn\/brief\/id_brief_b\w*)\.arc$/i.test(rel)
    || new RegExp(`^rom/(tenka/waza_${pl}|[^/]+/(tenka/(tenka|waza_name)_${pl}|pause/waza_${pl}|result/${pl}))\\.arc$`, 'i').test(rel)      // two players on one general
    || (c.own_names === true && new RegExp(`^rom/(player/${pl}/.+|jpn/msg/m\\d+_${pl}|[^/]+/id/msg_m\\d+_${pl})\\.arc$`, 'i').test(rel));
}
/** The files of a mod's extra characters whose name is too long for the game: [{path, letters}], the longest first. */
export function longNames(man, paths = (man.files || []).map(f => f.path)) {
  const out = [];
  for (const c of man.characters || []) {
    const dir = characterDir(man.id, c.id) + '/';
    for (const path of paths) {
      const letters = path.length - 'nativeWii/'.length - '.arc'.length;       // the game's name: roster\<mod>\<character>\rom\...
      if (letters > NAME_LETTERS && path.startsWith(dir) && byOwnPath(c, path.slice(dir.length))) out.push({ path, letters });
    }
  }
  return out.sort((a, b) => b.letters - a.letters);
}
/** The mod whose extra character's file this is, when that mod is in `requires` (a skin); null for any other file. */
export function skinOwner(man, path) {
  const p = path.split('/');
  return path.startsWith(ROSTER_DIR) && p.length >= 5 && p[2] !== man.id && (man.requires || []).includes(p[2]) ? p[2] : null;
}
/** The mod id the resource names of a mod's characters are made from: the oldest one it had (`former_ids`), so they never change. */
export const namesId = man => (man.former_ids || [man.id])[0];
/** A skin with the characters of other mods under the ids they have now: `names` {old: new}; the same manifest when none is in it. */
export function repaint(man, names) {
  const owners = (man.files || []).map(f => skinOwner(man, f.path || '')), own = o => o && Object.hasOwn(names, o) && !man.requires.includes(names[o]);
  if (!owners.some(own)) return man;
  const now = x => (owners.includes(x) && own(x) ? names[x] : x);
  return { ...man, requires: man.requires.map(now), ...(man.made_for ? { made_for: Object.fromEntries(Object.entries(man.made_for).map(([k, v]) => [now(k), v])) } : {}),
    files: man.files.map((f, i) => (own(owners[i]) ? { ...f, path: ROSTER_DIR + names[owners[i]] + f.path.slice(ROSTER_DIR.length + owners[i].length) } : f)) };
}
/** The mods whose characters a skin changes, as packages to merge it onto: their files as `game` has them (a skin kit). */
export async function skinBase(game, man) {
  const out = new Map();
  for (const f of man.files || []) {
    const id = skinOwner(man, f.path || ''), data = id && await game.read(f.path);
    if (!id) continue;
    if (!out.has(id)) out.set(id, { manifest: { id, name: id, version: '', files: [] }, files: {} });
    if (!data) continue;
    const pkg = out.get(id), payload = `payload/${pkg.manifest.files.length}.bin`;
    pkg.files[payload] = data;
    pkg.manifest.files.push({ path: f.path, kind: 'file', op: 'add', dst_size: data.length, dst_sha1: await sha1Hex(data), payload });
  }
  return [...out.values()];
}
/** The member names of a character's ui.arc / portrait.arc: roster\<tag>\face, \cg, \name (unique across mods). */
export async function uiTag(modId, charId) { return (await sha1Hex(strToU8(`${modId}/${charId}`))).slice(0, 10); }
/** A character's own resource-name token (`own_names`): 'r' + 4 base-36 digits of its ui tag (modpkg.name_tag). */
export async function nameTag(modId, charId) {
  const s = (parseInt(await uiTag(modId, charId), 16) % 36 ** 4).toString(36).padStart(4, '0');
  return 'r' + (s[0] === 'p' ? 'q' + s.slice(1) : s);
}

const texturesOf = d => { try { return parseWrapper(d).texPaths; } catch { return []; } };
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
 * Returns {bytes, manifest, copies, carries: of a skin, [{path, member, op, payload, own, size}]: `own` bytes are the skin's, the rest the
 * character's}. The game must be the original JP disc (the payloads are diffs against it).
 */
export async function buildPackage({ meta, edits, whole = new Map(), game, copies = true, log = () => {}, heads = null, extra = {},
  sources = null, newFiles = null, characters = null, langs = null }) {
  // draft 3: sources = {new disc path: the disc path it copies} (an extra character's copy of its base's file);
  // newFiles = {disc path: bytes} of files the disc doesn't have (a character's ui.arc / portrait.arc);
  // langs = {disc path of a new file: {ja: bytes}}: the file as it is for players of that language
  const src = new Map(sources instanceof Map ? sources : Object.entries(sources || {}));
  const added = new Map(newFiles instanceof Map ? newFiles : Object.entries(newFiles || {}));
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
  const carries = [];                               // a skin: what it brings itself of each member it changes
  const memberOps = [];                             // members that may have copies in other ARCs
  const pieces = new Map();                         // the disc files that `copy` names
  for (const path of [...edits.keys()].sort()) {
    const mod = edits.get(path), from = src.get(path) || path;
    log('Membandingkan ' + path.split('/').pop() + '…');
    if (from !== path && await onDisc(game, path)) throw new Error(`${path}: salinan (from ${from}) tidak boleh menimpa file yang ada di disc`);
    if (from === path && skinOwner(meta, path)) {
      // a skin: only its difference from the character's own members (spec "What a skin carries")
      const kit = await game.read(path);
      if (!kit) throw new Error(`${path.split('/').pop()}: buka dulu skin kit karakternya.`);
      const own = Arc.parse(kit), ops = [];
      let prev = null;
      for (const m of mod.members) {
        const om = own.get(m.name, m.type);
        if (!om || !equalBytes(om.data, m.data)) {
          if (!MODEL_SKINS.on && m.type !== TYPES.TEX) throw new Error(`${m.name.split('\\').pop()}: skin hanya boleh mengubah tekstur karakter, bukan modelnya.`);
          const diff = om && MODEL_SKINS.on;
          const o = { member: m.name, type: hex8(m.type), flags: m.flags, op: diff ? 'patch' : 'add', ...(diff ? { src_size: om.size, src_sha1: await sha1Hex(om.data) } : {}),
            dst_size: m.size, dst_sha1: await sha1Hex(m.data), payload: await putPayload(diff ? om.data : null, m.data, diff ? 'patch' : 'add') };
          if (!om && prev) o.after = prev.key;
          ops.push(o);
          const again = carries.some(c => c.payload === o.payload);                 // the same member in another file: one payload
          carries.push({ path, member: m.name, op: o.op, payload: o.payload, own: again ? 0 : diff ? vcdiffOwnBytes(payloads.get(o.payload)) : m.size, size: again ? 0 : m.size });
        }
        prev = m;
      }
      if (own.members.some(m => !mod.get(m.name, m.type))) throw new Error(`${path.split('/').pop()}: skin tidak bisa menghapus isi karakter.`);
      if (ops.length) files.set(path, { path, kind: 'arc', members: ops });
      continue;
    }
    if (from === path && path.startsWith(ROSTER_DIR)) throw new Error(`${path}: file karakter baru harus salinan (from) file disc`);
    const od = await game.read(from);
    if (!od) throw new Error('File asli tidak ada di game: ' + from);
    const oa = Arc.parse(od), ops = [];
    let prev = null;
    for (const m of mod.members) {
      const om = oa.get(m.name, m.type), th = hex8(m.type);
      if (om && equalBytes(om.data, m.data)) { prev = m; continue; }
      if (om) {
        const o = { member: m.name, type: th, flags: m.flags, op: 'patch', src_size: om.size, src_sha1: await sha1Hex(om.data),
          dst_size: m.size, dst_sha1: await sha1Hex(m.data), payload: await putPayload(om.data, m.data, 'patch') };
        ops.push(o);
        if (from === path && !isTableRow(path, m.type)) memberOps.push({ path, o, flags: om.flags });  // a character's copy never changes the enemy copies of its base
      } else {
        const o = { member: m.name, type: th, flags: m.flags, op: 'add', dst_size: m.size, dst_sha1: await sha1Hex(m.data) };
        if (m.disc) {                                // a piece of the disc, named and not carried
          const d = await discPiece(game, m.disc, pieces);
          if (!d || !equalBytes(d, m.data)) throw new Error(`${m.name}: ${m.disc.path} ${m.disc.member} di disc berbeda`);
          o.copy = { path: m.disc.path, member: m.disc.member, type: m.disc.type };
        } else o.payload = await putPayload(null, m.data, 'add');
        if (prev) o.after = prev.name + ':' + hex8(prev.type);
        ops.push(o);
      }
      prev = m;
    }
    const keys = new Set(mod.members.map(m => m.key));
    for (const om of oa.members) {
      if (keys.has(om.key)) continue;
      const o = { member: om.name, type: hex8(om.type), op: 'remove', src_size: om.size, src_sha1: await sha1Hex(om.data) };
      ops.push(o);
      if (from === path) memberOps.push({ path, o, flags: om.flags });
    }
    if (from !== path && !ops.length && oa.members.length) {
      // an unchanged copy: one op keeps the file (a no-op patch of its first member), as the Python reference
      const m0 = oa.members[0], sh = await sha1Hex(m0.data);
      ops.push({ member: m0.name, type: hex8(m0.type), flags: m0.flags, op: 'patch', src_size: m0.size, src_sha1: sh,
        dst_size: m0.size, dst_sha1: sh, payload: await putPayload(m0.data, m0.data, 'patch') });
    }
    if (ops.length) files.set(path, from !== path ? { path, kind: 'arc', orig_size: od.length, members: ops, from }
      : { path, kind: 'arc', orig_size: od.length, members: ops });
  }
  for (const path of [...added.keys()].sort()) {
    const data = added.get(path);
    if (await onDisc(game, path)) throw new Error(`${path}: file baru tidak boleh menimpa file yang ada di disc`);
    files.set(path, { path, kind: 'file', op: 'add', dst_size: data.length, dst_sha1: await sha1Hex(data), payload: await putPayload(null, data, 'add') });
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
  const found = [], fx = new Map();                 // fx: copies that got a changed effect or list of effects
  if (copies && memberOps.length) {
    log('Mencari salinan member di ARC lain…');
    const tables = typeof heads === 'function' ? await heads() : heads || await game.heads(copyCandidates(game), (i, k) => log(`Mencari salinan member… ${i}/${k}`));
    for (const { path, o, flags } of memberOps) {
      const type = parseInt(o.type, 16);
      for (const [other, rows] of Object.entries(tables)) {
        if (other === path) continue;
        if (!rows.some(([nm, t, size]) => nm === o.member && t === type && size === o.src_size)) continue;
        const om = Arc.parse(await game.read(other)).get(o.member, type);
        if (!om || await sha1Hex(om.data) !== o.src_sha1) continue;
        // a file the mod changes for another reason gets the copy too, unless this very member was changed there on its own
        const mine = edits.has(other) && edits.get(other).get(o.member, type);
        if (edits.has(other) && (!mine || !equalBytes(mine.data, om.data))) continue;
        let f = files.get(other);
        if (!f) { f = { path: other, kind: 'arc', orig_size: game.sizes.get(other) > 0 ? game.sizes.get(other) : (await game.read(other)).length, members: [] }; files.set(other, f); }
        if (f.members.some(x => x.member === o.member && x.type === o.type)) continue;
        const c = { ...o };
        if (c.op !== 'remove') c.flags = c.flags !== flags ? c.flags : om.flags;
        f.members.push(c);
        found.push(other + ' ' + o.member);
        if ((type === TYPES.ECO || type === TYPES.EFL) && o.op === 'patch') {
          const k = path + '|' + other, c = fx.get(k) || { path, other, list: null, effects: [] };
          if (type === TYPES.ECO) c.list = o.member; else c.effects.push(o.member);
          fx.set(k, c);
        }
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
  // opponent) gets those too, pictures before its first effect and effects before the list, as the game has them. The same
  // for the pictures and models ADDED for an effect (another character's in its place): without them the opponent crashes
  for (const { path, other, list, effects } of fx.values()) {
    const mod = edits.get(path), f = files.get(other), adds = (files.get(path).members || []).filter(y => y.op === 'add'), need = new Set();
    const listed = y => list && /^effect\\/i.test(y.member), key = y => y.member + ':' + y.type;
    for (const n of [...effects, ...adds.filter(y => listed(y) && y.type === hex8(TYPES.EFL)).map(y => y.member)]) {
      try { for (const m of assetsFor(mod.get(n, TYPES.EFL).data, mod, texturesOf)) need.add(m.key); } catch { /* unreadable: the check of the mod says so */ }
    }
    const give = adds.filter(y => listed(y) || need.has(key(y)));
    if (!give.length) continue;
    const arc = Arc.parse(await game.read(other)), names = arc.members.map(m => ({ key: m.key, type: m.type }));
    for (const x of give) {
      const type = parseInt(x.type, 16), key = x.member + ':' + x.type;
      if (names.some(m => m.key === key) || f.members.some(y => y.member === x.member && y.type === x.type)) continue;
      const at = names.findIndex(m => (type === TYPES.EFL || type === TYPES.E2D ? m.key === list + ':' + hex8(TYPES.ECO) : [TYPES.EFL, TYPES.E2D, TYPES.ECO, TYPES.MEF].includes(m.type)));
      const c = { ...x };
      if (at > 0) c.after = names[at - 1].key; else delete c.after;
      names.splice(at < 0 ? names.length : at, 0, { key, type });
      f.members.push(c); found.push(other + ' + ' + x.member);
    }
  }
  const draft3 = !!(characters && characters.length) || [...files.values()].some(f => f.from || skinOwner(meta, f.path));
  const manifest = { format: 'sb3umod', format_version: [...files.values()].some(f => (f.members || []).some(o => o.copy)) ? 5 : carries.some(c => c.op === 'patch') ? 4 : meta.former_ids ? 3 : draft3 ? 2 : 1, game: 'S3HJ08', ...meta };
  if (characters && characters.length) manifest.characters = characters;
  Object.assign(manifest, { requires: meta.requires || [], conflicts: meta.conflicts || [], files: [...files.keys()].sort().map(p => files.get(p)) });
  for (const [path, own] of Object.entries(langs || {})) {
    const f = files.get(path);
    if (!f || f.op !== 'add') throw new Error(`${path}: not a new file of this package`);
    f.lang = {};
    for (const [l, data] of Object.entries(own)) f.lang[l] = { op: 'add', dst_size: data.length, dst_sha1: await sha1Hex(data), payload: await putPayload(null, data, 'add') };
  }
  const errs = checkManifest(manifest, new Set([...payloads.keys(), ...Object.keys(extra)]));
  if (errs.length) throw new Error('mod.json: ' + errs.join('; '));
  const z = { 'mod.json': [strToU8(JSON.stringify(manifest, null, 1)), { level: 6, mtime: MTIME }] };
  // sound hardly gets smaller, and a silent song would look like a zip bomb to the library: big ones are stored
  for (const [k, v] of [...payloads].sort()) z[k] = [v, { level: k.endsWith('.bin') && v.length > 1 << 20 ? 0 : 6, mtime: MTIME }];
  for (const [k, v] of Object.entries(extra).sort()) z[k] = [v, { level: 0, mtime: MTIME }];   // PNGs are compressed
  return { bytes: zipSync(z), manifest, copies: found, carries };
}

/** the languages a file entry may have a list of its own for (`lang`), and the entry as it plays in one of them */
export const LANGS = ['id', 'en', 'ja'];
export function inLang(f, lang) {
  if (!LANGS.includes(lang) || !f.lang || !f.lang[lang]) return f;
  const { lang: _, ...rest } = f;
  return { ...rest, ...f.lang[lang] };
}
/** Structural errors of a manifest (empty = well formed): the rules of tools/sb3umod/modpkg.py check_manifest. */
export function checkManifest(man, names) {
  const err = [];
  if (man.format !== 'sb3umod') err.push('format');
  const fv = man.format_version;
  if (!(Number.isInteger(fv) && fv >= 1)) err.push('format_version');
  else if (fv > FORMAT_VERSION) err.push('format_version ' + fv + ' lebih baru dari studio ini');
  if (man.game !== 'S3HJ08') err.push('game');
  if (!ID_RE.test(man.id || '')) err.push('id harus [a-z0-9_-]{1,40}');
  for (const k of ['name', 'version', 'author']) if (!man[k] || typeof man[k] !== 'string') err.push(k + ' kosong');
  for (const k of ['requires', 'conflicts']) if (!Array.isArray(man[k] || []) || !(man[k] || []).every(x => typeof x === 'string')) err.push(k + ' harus daftar id');
  // a package may be only a texture pack (textures/...): files is then empty
  if (!Array.isArray(man.files) || (!man.files.length && !(names && [...names].some(n => n.startsWith('textures/'))))) { err.push('files kosong'); return err; }
  const seen = new Set();
  for (const f of man.files) {
    const path = f.path || '', where = 'file ' + path;
    if (!discPathOk(path)) err.push('path ' + f.path);
    if ('from' in f) {
      if (!discPathOk(f.from) || f.from === path) err.push(`${where}: from harus path disc lain di bawah nativeWii/`);
      if (!path.startsWith(ROSTER_DIR)) err.push(`${where}: file dengan from harus di bawah ${ROSTER_DIR}`);
    }
    if (path === ROSTER_PATH) err.push(`${where}: file ini ditulis oleh penerap mod, bukan oleh paket`);
    if (seen.has(path)) err.push(`${where}: tercantum dua kali`);
    seen.add(path);
    if (f.kind === 'arc') {
      if (!Array.isArray(f.members) || !f.members.length) { err.push(`${where}: members kosong`); continue; }
      const keys = new Set();
      for (const m of f.members) {
        for (const e of checkOp(m, true, names)) err.push(`${where}: ${e}`);
        const k = m.member + ':' + m.type;
        if (keys.has(k)) err.push(`${where}: member ${k} tercantum dua kali`);
        keys.add(k);
      }
    } else if (f.kind === 'file') for (const e of checkOp(f, false, names)) err.push(`${where}: ${e}`);
    else err.push(`${where}: kind harus "arc" atau "file"`);
    if ('lang' in f) {
      const own = f.lang;
      if (!own || typeof own !== 'object' || Array.isArray(own) || !LANGS.every(l => !(l in own) || (own[l] && typeof own[l] === 'object'))) { err.push(`${where}: lang harus {bahasa: isi}`); continue; }
      for (const l of LANGS) if (l in own) {
        if (f.kind === 'arc' && !Array.isArray(own[l].members)) { err.push(`${where} (${l}): members kosong`); continue; }
        for (const m of f.kind === 'arc' ? own[l].members : [own[l]]) for (const e of checkOp(m, f.kind === 'arc', names)) err.push(`${where} (${l}): ${e}`);
      }
    }
  }
  const skins = Array.isArray(man.requires) ? man.files.filter(f => skinOwner(man, String(f.path || ''))) : [];
  for (const f of skins) {
    const where = 'file ' + f.path;
    if (f.kind !== 'arc' || !f.path.endsWith('.arc')) err.push(`${where}: skin hanya boleh mengubah file ARC karakter`);
    else if ((f.members || []).some(m => m.op !== 'add' && m.op !== 'patch')) err.push(`${where}: member skin harus op add atau patch`);
    else if (Number.isInteger(fv) && fv < 4 && (f.members || []).some(m => m.op === 'patch')) err.push('format_version harus 4 bila skin berisi patch');
    if ('from' in f || 'orig_size' in f) err.push(`${where}: skin tanpa from dan orig_size`);
    seen.delete(f.path);
  }
  err.push(...checkCharacters(man, seen));
  if ((man.characters || skins.length || man.files.some(f => 'from' in f)) && Number.isInteger(fv) && fv < 2) err.push('format_version harus 2 bila ada characters, from atau skin');
  if (Number.isInteger(fv) && fv < 5 && man.files.some(f => [f, ...Object.values(f.lang && typeof f.lang === 'object' ? f.lang : {})].some(x => x && Array.isArray(x.members) && x.members.some(m => m && 'copy' in m)))) err.push('format_version harus 5 bila ada copy');
  if ('made_for' in man) {
    const made = man.made_for;
    if (!made || typeof made !== 'object' || Array.isArray(made) || Object.entries(made).some(([k, v]) => !(man.requires || []).includes(k) || typeof v !== 'string' || !v || v.length > 40)) err.push('made_for harus {id di requires: versi}');
  }
  if ('former_ids' in man) {
    const ids = man.former_ids;
    if (!Array.isArray(ids) || !ids.length || ids.length > 4 || new Set(ids).size !== ids.length || ids.some(x => typeof x !== 'string' || !ID_RE.test(x) || x === man.id)) err.push('former_ids harus daftar 1 sampai 4 id lain');
    else if (ids.some(x => [man.requires, man.conflicts].some(l => Array.isArray(l) && l.includes(x)))) err.push('id lama tidak boleh ada di requires atau conflicts');
    if (!(man.characters || []).length) err.push('former_ids hanya untuk mod dengan characters');
    if (Number.isInteger(fv) && fv < 3) err.push('format_version harus 3 bila ada former_ids');
  }
  return err;
}

const discPathOk = p => typeof p === 'string' && p.startsWith('nativeWii/') && !p.includes('\\') && !p.split('/').some(x => !x || x === '.' || x === '..');
const latin1Len = s => [...s].length;

/** `copy` of an add: the member of the player's own disc that it is, instead of a payload (format 5) */
function checkCopy(o, member) {
  const c = o.copy, err = [];
  if (!member || o.op !== 'add') return ['copy: hanya untuk add ke dalam ARC'];
  if ('payload' in o) return ['copy: menggantikan payload, tidak bersama payload'];
  if (!c || typeof c !== 'object' || Array.isArray(c) || Object.keys(c).sort().join() !== 'member,path,type') return ['copy harus {path, member, type}'];
  if (!discPathOk(c.path) || c.path.startsWith(ROSTER_DIR)) err.push('copy: path harus path disc di bawah nativeWii/');
  if (typeof c.member !== 'string' || !c.member || latin1Len(c.member) >= 64 || /[^\u0000-\u00ff]/.test(c.member)) err.push('copy: nama member kosong atau terlalu panjang');
  if (typeof c.type !== 'string' || !TYPE_RE.test(c.type)) err.push('copy: type harus 8 digit hex huruf kecil');
  return err;
}
/** the piece of the player's disc that a `copy` names: its bytes, or null when the disc has no such thing. arcs: a cache */
export async function discPiece(game, c, arcs = new Map()) {
  let a = arcs.get(c.path);
  if (a === undefined) { const d = await onDisc(game, c.path) ? await game.read(c.path) : null; a = d ? Arc.parse(d) : null; arcs.set(c.path, a); }
  const m = a && a.get(c.member, parseInt(c.type, 16));
  return m ? m.data : null;
}

function checkOp(o, member, names) {
  const err = [], op = o.op;
  if (!(member ? ['patch', 'replace', 'add', 'remove'] : ['patch', 'replace', 'add']).includes(op)) return ['op ' + op];
  if (member) {
    if (typeof o.member !== 'string' || !o.member || latin1Len(o.member) >= 64) err.push('nama member kosong atau terlalu panjang');
    if (typeof o.type !== 'string' || !TYPE_RE.test(o.type)) err.push('type harus 8 digit hex huruf kecil');
    if (op !== 'remove' && !(Number.isInteger(o.flags) && o.flags >= 0 && o.flags <= 7)) err.push('flags harus 0..7');
  }
  if (['patch', 'replace', 'remove'].includes(op) && !(Number.isInteger(o.src_size) && SHA1_RE.test(String(o.src_sha1 || '')))) err.push(op + ': src_size/src_sha1 kosong');
  if (['patch', 'replace', 'add'].includes(op)) {
    if (!(Number.isInteger(o.dst_size) && SHA1_RE.test(String(o.dst_sha1 || '')))) err.push(op + ': dst_size/dst_sha1 kosong');
    const pl = o.payload;
    if ('copy' in o) err.push(...checkCopy(o, member));
    else if (typeof pl !== 'string' || !pl.startsWith('payload/')) err.push(op + ': payload kosong');
    else if (names && !names.has(pl)) err.push('payload ' + pl);
    else if (op === 'patch' && !pl.endsWith('.vcdiff')) err.push('patch: payload harus .vcdiff');
  }
  if (op === 'add' && member && 'after' in o && typeof o.after !== 'string') err.push('add: after harus "member:type"');
  return err;
}

/** draft 3 `characters`: extra playable characters, each on a base character's moveset (spec rules 2-4). */
function checkCharacters(man, paths) {
  const chars = man.characters === undefined || man.characters === null ? [] : man.characters;
  if (!Array.isArray(chars)) return ['characters harus daftar'];
  const err = [], modId = typeof man.id === 'string' ? man.id : '?', ids = new Set();
  for (const c of chars) {
    const cid = c && typeof c === 'object' ? c.id : undefined, where = `karakter ${JSON.stringify(cid === undefined ? null : cid)}`;
    if (typeof cid !== 'string' || !CHAR_ID_RE.test(cid)) { err.push(`${where}: id harus [a-z0-9_]{1,24}`); continue; }
    if (ids.has(cid)) err.push(`${where}: tercantum dua kali`);
    ids.add(cid);
    if (!(Number.isInteger(c.base) && c.base >= 0 && c.base < BASE_COUNT)) err.push(`${where}: base harus id karakter 0..${BASE_COUNT - 1}`);
    if (![0, 1].includes(c.costume === undefined ? 1 : c.costume)) err.push(`${where}: costume harus 0 (file kostum 1 karakter dasar) atau 1 (kostum 2, _2p)`);
    const names = c.names;
    if (!names || typeof names !== 'object' || typeof names.en !== 'string' || !names.en.trim()) err.push(`${where}: names.en kosong`);
    else if (Object.values(names).some(v => typeof v !== 'string' || [...v].length > 40)) err.push(`${where}: setiap nama berupa teks maks. 40 karakter`);
    if ((c.voice === undefined ? 'base' : c.voice) !== 'base') err.push(`${where}: voice harus "base" (suara sendiri belum didukung)`);
    if (!['always', 'with_base'].includes(c.unlock === undefined ? 'always' : c.unlock)) err.push(`${where}: unlock harus "always" atau "with_base"`);
    if (!ROSTER_GROUPS.some(([g]) => g === (c.group === undefined ? 'mod' : c.group))) err.push(`${where}: group harus salah satu dari ${ROSTER_GROUPS.map(([g]) => g).join(', ')}`);
    if (c.element !== undefined && !ROSTER_ELEMENTS.includes(c.element)) err.push(`${where}: element harus salah satu dari ${ROSTER_ELEMENTS.join(', ')}`);
    const st = c.stats, num = v => typeof v === 'number' && Number.isFinite(v);
    if (st !== undefined && !(st && typeof st === 'object' && Object.keys(st).sort().join() === 'attack,defense,hp' &&
        Object.values(st).every(num) && st.hp >= 1000 && st.hp <= 99999 && st.attack >= 0 && st.attack <= 2000 &&
        st.defense >= 0 && st.defense <= 2000)) err.push(`${where}: stats harus {"hp": 1000..99999, "attack": 0..2000, "defense": 0..2000}`);
    if (c.own_names !== undefined && typeof c.own_names !== 'boolean') err.push(`${where}: own_names harus true atau false`);
    const hide = c.hide_weapon_slots === undefined ? [] : c.hide_weapon_slots, wa = c.weapon_attack;
    if (!Array.isArray(hide) || hide.some(k => !Number.isInteger(k) || k < 0 || k >= 12)) err.push(`${where}: hide_weapon_slots harus daftar slot senjata 0..11`);
    if (wa !== undefined && wa !== null && !(Array.isArray(wa) && wa.length >= 1 && wa.length <= 7 && wa.every(v => Number.isInteger(v) && v >= -1 && v <= 9999))) err.push(`${where}: weapon_attack harus daftar paling banyak 7 angka (-1..9999)`);
    const prefix = characterDir(modId, cid) + '/', own = [...paths].filter(p => p.startsWith(prefix));
    if (!own.length) err.push(`${where}: tidak ada file di ${prefix}`);
    const base = Number.isInteger(c.base) ? c.base : -1, tag = '/pl' + String(base).padStart(3, '0');
    for (const p of own) {
      const rel = p.slice(prefix.length);
      if (rel === 'ui.arc' || rel === 'portrait.arc' || rel === 'moveset.toml') continue;    // moveset.toml: its own moves
      if (!rel.startsWith('rom/')) err.push(`${where}: ${p}: harus ui.arc, portrait.arc, moveset.toml atau salinan path disc (rom/...) di foldernya`);
      else if (rel.startsWith('rom/player/') && !rel.includes(tag)) err.push(`${where}: ${p}: file pemain harus milik karakter dasarnya (pl${String(base).padStart(3, '0')})`);
    }
  }
  for (const p of paths) if (p.startsWith(ROSTER_DIR) && ![...ids].some(i => p.startsWith(characterDir(modId, i) + '/'))) err.push(`file ${p}: di bawah ${ROSTER_DIR} tapi bukan milik karakter mod ini`);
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
export function precheck(packages, baseTag = 'jp', already = {}) { return weigh(packages, baseTag, already).refused; }

/**
 * Skins made for a former id of a character that is on (that id's own package being off): they paint the character
 * under its present id. A mod that is nothing but such a skin comes right above the character when it is below. A
 * former id stands for nothing else in `requires` (modpkg._follow).
 */
function follow(kept) {
  const at = new Map(kept.map((p, i) => [p.manifest.id, i])), names = {}, out = [], above = new Map();
  for (const { manifest: m } of kept) for (const old of m.former_ids || []) if (!at.has(old)) names[old] = m.id;
  kept.forEach((p, i) => {
    const manifest = repaint(p.manifest, names), owners = [...new Set((manifest.files || []).map(f => skinOwner(manifest, f.path || '')))];
    if (manifest !== p.manifest && owners.length === 1 && at.get(owners[0]) > i) above.set(owners[0], [...(above.get(owners[0]) || []), { ...p, manifest }]);
    else out.push(manifest === p.manifest ? p : { ...p, manifest });
    out.push(...(above.get(p.manifest.id) || []));
  });
  return out;
}

/** precheck's answer, and `kept`: the packages that stay on in the order they are merged (follow). */
function weigh(packages, baseTag, already) {
  const refused = { ...already }, baseId = baseTag.split('@')[0];
  for (const { manifest: m } of packages) {
    if (refused[m.id]) continue;
    const b = m.bases || {};
    if (b.any === false && !(b.tested || []).includes(baseTag) && !(b.tested || []).includes(baseId)) refused[m.id] = 'hanya untuk: ' + (b.tested || []).join(', ');
  }
  let kept = [];
  const ids = m => [m.id, ...(m.former_ids || [])];
  for (let i = packages.length - 1; i >= 0; i--) {
    const m = packages[i].manifest;
    if (refused[m.id]) continue;
    const clash = kept.find(k => (m.conflicts || []).includes(k.manifest.id) || (k.manifest.conflicts || []).includes(m.id) || ids(m).some(x => ids(k.manifest).includes(x)));
    if (clash) refused[m.id] = 'tidak bisa aktif bersama ' + clash.manifest.name; else kept.unshift(packages[i]);
  }
  kept = follow(kept);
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
  return { refused, kept };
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
export async function applyPackages(game, packages, base = async () => null, baseTag = 'jp', { lang = '' } = {}) {
  const failed = {};
  let refused, active, kept;
  for (;;) {
    ({ refused, kept } = weigh(packages, baseTag, failed));
    active = [];
    let again = false;
    for (const pkg of kept) {
      try { active.push({ pkg, ops: await resolveOps(game, pkg, active, lang) }); }
      catch (e) { failed[pkg.manifest.id] = e.message; again = true; break; }
    }
    if (!again) break;
  }
  const paths = [...new Set(active.flatMap(a => [...a.ops.keys()]))].sort(), files = new Map();
  let create = false, createDisc = false;
  for (const path of paths) {
    // draft 3: a copy starts from its source as the base has it (a translation's version of the base character's
    // file); its ops were checked against the source's original
    const from = (active.map(a => a.ops.get(path)).find(e => e && e.from) || {}).from || path;
    const fromBase = await base(from), od = await present(game, from) ? await game.read(from) : null;
    if (from !== path) create = true;
    let current = fromBase || od, arc = null, orig = null;
    for (const a of active) {
      const e = a.ops.get(path);
      if (!e) continue;
      if (e.kind === 'file') { current = e.data; arc = null; if (!od && !fromBase) { create = true; if (!path.startsWith(ROSTER_DIR)) createDisc = true; } continue; }
      if (!arc) arc = Arc.parse(current);
      if (!orig && od) orig = Arc.parse(od);
      for (const o of e.ops) {
        const i = arc.find(o.name, o.type);
        if (o.op === 'remove') { if (i >= 0) arc.members.splice(i, 1); }
        else if (i >= 0) arc.members[i].setData(o.data, o.flags);
        else arc.members.splice(insertAt(arc, orig, o), 0, new Member(o.name, o.type, o.flags, { data: o.data }));
      }
    }
    files.set(path, arc ? arc.build() : current);
  }
  const roster = await rosterToml(active.map(a => a.pkg.manifest));
  if (roster) { files.set(ROSTER_PATH, roster); files.set(SELECT_ARC_PATH, selectArc()); files.set(ELEMENT7_ARC_PATH, element7Arc()); create = true; }
  // createDisc: a file the disc lacks outside nativeWii/roster/ (what a Riivolution export needs to know)
  return { files, create, createDisc, refused: Object.entries(refused), kept: active.map(a => a.pkg.manifest.id),
    characters: active.flatMap(a => (a.pkg.manifest.characters || []).map(c => ({ ...c, mod: a.pkg.manifest.id }))) };
}

/** a TOML float as Python's repr(float(v)) writes it (modpkg._toml_num): 330 -> 330.0 */
const tomlFloat = v => (Number.isInteger(v) ? v.toFixed(1) : String(v));
const tomlStr = v => '"' + String(v).replace(/\\/g, '\\\\').replace(/"/g, '\\"') + '"';

/**
 * The runtime's list of extra characters (nativeWii/roster/roster.toml) from the applied mods' manifests, lowest
 * priority first: the select pages' groups ([[group]], page order), then one [[character]] each, in that order (the
 * order of the extra slots within a group). null when no mod has one.
 * Byte for byte the text of tools/sb3umod/modpkg.py roster_toml.
 */
export async function rosterToml(manifests) {
  const out = ['# Extra playable characters of the active mods (written by the mod applier; docs/sb3umod-spec.md).', 'format = 1',
    `base_title = ${tomlStr(ROSTER_BASE_TITLE)}`, ''];
  for (const [g, title] of ROSTER_GROUPS) out.push('[[group]]', `id = ${tomlStr(g)}`, `title = ${tomlStr(title)}`, '');
  let n = 0;
  for (const m of manifests) {
    const paths = (m.files || []).map(f => f.path);
    for (const c of m.characters || []) {
      const prefix = characterDir(m.id, c.id) + '/', names = c.names || {};
      const files = paths.filter(x => x.startsWith(prefix)).map(x => x.slice(prefix.length)).sort();
      out.push('[[character]]', `key = ${tomlStr(m.id + '/' + c.id)}`, `mod_version = ${tomlStr(m.version)}`,
        `base = ${Math.trunc(c.base)}`, `costume = ${Math.trunc(c.costume === undefined ? 1 : c.costume)}`,
        `name_en = ${tomlStr(names.en || '')}`, `name_id = ${tomlStr(names.id !== undefined ? names.id : names.en || '')}`,
        `name_ja = ${tomlStr(names.ja || '')}`, `unlock = ${tomlStr(c.unlock || 'always')}`, `group = ${tomlStr(c.group || 'mod')}`,
        ...(c.element ? [`element = ${tomlStr(c.element)}`] : []),
        ...(c.stats ? [`stats = [${Math.trunc(c.stats.hp)}, ${tomlFloat(c.stats.attack)}, ${tomlFloat(c.stats.defense)}]`] : []),
        `ui_tag = ${tomlStr(await uiTag(namesId(m), c.id))}`,
        ...(c.own_names ? [`name_tag = ${tomlStr(await nameTag(namesId(m), c.id))}`] : []),
        ...((c.hide_weapon_slots || []).length ? [`hide_weapon_slots = [${c.hide_weapon_slots.join(', ')}]`] : []),
        ...((c.weapon_attack || []).length ? [`weapon_attack = [${c.weapon_attack.join(', ')}]`] : []), `dir = ${tomlStr('/' + prefix.slice(0, -1))}`,
        'files = [' + files.map(tomlStr).join(', ') + ']', '');
      n++;
    }
  }
  return n ? strToU8(out.join('\n') + '\n') : null;
}

/** The members of a character's ARC as its own package makes them from the original disc: what a skin's patch is measured against. */
async function ownMembers(game, path, made) {
  let arc = null;
  try { arc = Arc.parse(made.kind === 'file' ? made.data : await game.read(made.from || path)); } catch { /* no ARC: the skin doesn't fit */ }
  return (name, type) => {
    const o = made.kind === 'arc' && made.ops.find(x => x.name === name && x.type === type), m = !o && arc && arc.get(name, type);
    return o ? o.data : m ? m.data : null;
  };
}
/** Why a skin's difference doesn't fit the character that is on, and which of the two is the older one. */
function otherVersion(man, char) {
  const made = (man.made_for || {})[char.id];
  if (!made || !char.version || made === char.version) return `berbeda di mod ${char.id} (skin ini untuk versi lainnya)`;
  return `dibuat untuk ${char.id} ${made}, dan berbeda di versi ${char.version}: ` + (olderVersion(char.version, made) ? `perbarui ${char.id}` : 'skin ini perlu diperbarui');
}
/** '1.9' is older than '1.10': numeric parts compared as numbers, the rest as text (modpkg.version_key) */
function olderVersion(a, b) {
  const key = v => v.split(/[.\-+]/), A = key(a), B = key(b);
  for (let i = 0; i < Math.min(A.length, B.length); i++) {
    if (A[i] === B[i]) continue;
    const x = /^\d+$/.test(A[i]), y = /^\d+$/.test(B[i]);
    if (x && y) { if (+A[i] !== +B[i]) return +A[i] < +B[i]; } else return x !== y ? x : A[i] < B[i];
  }
  return A.length < B.length;
}

async function resolveOps(game, { manifest, files: zf }, below = [], lang = '') {
  const out = new Map(), arcs = new Map();
  const result = async (o, src, what) => {
    if ('copy' in o) {                               // a piece of the disc itself
      const c = o.copy, d = await discPiece(game, c, arcs);
      if (!d || d.length !== o.dst_size || await sha1Hex(d) !== o.dst_sha1) throw new Error(`${what}: ${c.path} ${c.member}:${c.type} tidak ada di disc, atau berbeda dari disc asli`);
      return d;
    }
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
  for (const whole of manifest.files) {
    const f = inLang(whole, lang), from = f.from || f.path, name = f.path.split('/').pop(), owner = skinOwner(manifest, f.path);
    if (owner) {                                     // a skin: members into an ARC of a character lower in the order
      const char = below.find(a => a.pkg.manifest.id === owner && a.ops.has(f.path));
      if (!char) throw new Error(`${name}: tidak ada di mod ${owner} (skin ini untuk versi lainnya)`);
      const ops = [], own = f.members.some(m => m.op === 'patch') ? await ownMembers(game, f.path, char.ops.get(f.path)) : null;
      for (const m of f.members) {
        const type = parseInt(m.type, 16), src = m.op === 'patch' ? own(m.member, type) : null;
        if (m.op === 'patch' && (!src || src.length !== m.src_size || await sha1Hex(src) !== m.src_sha1)) throw new Error(`${name} ${m.member}: ${otherVersion(manifest, char.pkg.manifest)}`);
        ops.push({ op: 'add', name: m.member, type, flags: m.flags || 0, after: m.after, data: await result(m, src, name + ' ' + m.member) });
      }
      out.set(f.path, { kind: 'arc', ops });
      continue;
    }
    if (f.from && await onDisc(game, f.path)) throw new Error(name + ': salinan (from) tidak boleh menimpa file yang ada di disc');
    const od = f.kind === 'file' && f.op === 'add' && !await onDisc(game, from) ? null : await game.read(from);
    if (Number.isInteger(f.orig_size) && f.orig_size >= 0 && (!od || od.length !== f.orig_size)) throw new Error(name + ': bukan file disc asli (ukuran berbeda)');
    if (f.kind === 'file') { out.set(f.path, { kind: 'file', data: await result(f, f.op === 'add' ? null : od, name) }); continue; }
    if (!od) throw new Error(name + ': tidak ada di disc asli');
    let oa = arcs.get(from);
    if (!oa) { oa = Arc.parse(od); arcs.set(from, oa); }
    const ops = [];
    for (const m of f.members) {
      const type = parseInt(m.type, 16), om = oa.get(m.member, type);
      ops.push({ op: m.op, name: m.member, type, flags: m.flags || 0, after: m.after,
        data: await result(m, om ? om.data : null, name + ' ' + m.member) });
    }
    out.set(f.path, f.from ? { kind: 'arc', ops, from: f.from } : { kind: 'arc', ops });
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

/** A zip to extract into Dolphin's Load/Riivolution/: riivolution/zz_sb3umods.xml + sb3umods/<below nativeWii>.
 *  Extra characters (nativeWii/roster/, roster.toml) are left out: only SB3Utage's runtime can show them. */
export function riivolutionZip(files, create = false) {
  const z = { 'riivolution/zz_sb3umods.xml': [strToU8(riivolutionXml(create)), { level: 6, mtime: MTIME }] };
  for (const [p, d] of files) if (!p.startsWith(ROSTER_DIR)) z['sb3umods/' + p.slice('nativeWii/'.length)] = [d, { level: isSoundPath(p) ? 0 : 1, mtime: MTIME }];
  return zipSync(z);
}
