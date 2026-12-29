// Extra playable characters ("Karakter Baru", sb3umod spec draft 3): the logic the Karakter Baru view and the Mod
// wizard share, without the DOM (node tests run it).
//  - A character plays with a BASE character's moveset (ids 0..29) and brings its own model (riding the base's
//    costume-2 files), weapons, select-grid face, portrait, name card and progress.
//  - While the modder works, the character's copies of its base's files live in the studio at working paths
//    nativeWii/roster/@/<key>/<path below nativeWii> (the game object reads them as the base's ORIGINAL file; S.edits
//    holds the edited ones). The mod id is known only at export: packageParts() moves them to
//    nativeWii/roster/<mod id>/<char id>/... with `from`, and adds ui.arc (the 72x72 face) and portrait.arc
//    (512x512 portrait + 512x64 name card) whose TEX members are named roster\<tag>\face|cg|name.
//  - The select screen draws the portrait in nine pieces of a 512x512 texture laid out like the game's
//    charasele_01_NNN (rom/jpn/common/pl_face/plNNN.arc) and the name card like charasele_02_NNN: the geometry
//    below is the layout charasele_hanyo's panes (Chara_cg_l_*, Name_l, Chara00..30).
import { Arc, Member, TYPES } from './arc.js';
import { buildTex, encodeLevel, FMT, parseTex, texRGBA } from './tex.js';
import { uiTag, namesId, characterDir, CHAR_ID_RE, BASE_COUNT, ROSTER_DIR } from './sb3umod.js';

/** The 30 bases: name and a short note on the moveset (weapon, style). Notes are proposals (STRINGS.md). */
export const BASES = [
  ['Date Masamune', 'six swords, fast, lightning', 'enam pedang, cepat, petir'],
  ['Sanada Yukimura', 'two spears, fire, rushes in', 'dua tombak, api, menerjang'],
  ['Ishida Mitsunari', 'one sword (iai), very fast', 'satu pedang (iai), sangat cepat'],
  ['Tokugawa Ieyasu', 'fists, close range', 'tinju, jarak dekat'],
  ['Saika Magoichi', 'guns, long range', 'senapan, jarak jauh'],
  ['Kuroda Kanbei', 'iron ball on a chain, heavy', 'bola besi berantai, berat'],
  ['Maeda Keiji', 'huge sword (nodachi), wide sweeps', 'pedang besar (nodachi), sapuan lebar'],
  ['Tsuruhime', 'bow, long range', 'busur, jarak jauh'],
  ['Fuma Kotaro', 'ninja blades, teleports', 'pisau ninja, teleport'],
  ['Chosokabe Motochika', 'anchor spear, heavy, fire', 'tombak jangkar, berat, api'],
  ['Otani Yoshitsugu', 'floating orbs, magic, range', 'bola sihir melayang, jarak jauh'],
  ['Shimazu Yoshihiro', 'giant sword, slow and strong', 'pedang raksasa, lambat dan kuat'],
  ['Oichi', 'dark hands, magic', 'tangan kegelapan, sihir'],
  ['Mori Motonari', 'ring blade, light', 'pisau cincin, cahaya'],
  ['Honda Tadakatsu', 'drill spear, flies', 'tombak bor, terbang'],
  ['Oda Nobunaga', 'sword and gun', 'pedang dan senapan'],
  ['Tachibana Muneshige', 'sword, lightning', 'pedang, petir'],
  ['Kobayakawa Hideaki', 'big pot, heavy', 'panci besar, berat'],
  ['Mogami Yoshiaki', 'thin sword, nimble', 'pedang tipis, lincah'],
  ['Tenkai', 'two sickles', 'dua sabit'],
  ['Uesugi Kenshin', 'one sword (iai), ice', 'satu pedang (iai), es'],
  ['Kasuga', 'kunai, ninja, fast', 'kunai, ninja, cepat'],
  ['Sarutobi Sasuke', 'two big shuriken, ninja', 'dua shuriken besar, ninja'],
  ['Katakura Kojuro', 'one sword', 'satu pedang'],
  ['Matsu', 'naginata, bow, animals', 'naginata, busur, hewan'],
  ['Maeda Toshiie', 'trident spear', 'tombak trisula'],
  ['Hojo Ujimasa', 'spear', 'tombak'],
  ['Takeda Shingen', 'big war axe, heavy', 'kapak perang besar, berat'],
  ['Matsunaga Hisahide', 'sword, explosions', 'pedang, ledakan'],
  ['Otomo Sorin', 'cross weapon, summons Zabiel', 'senjata salib, memanggil Zabiel'],
].map(([name, en, id], i) => ({ id: i, pl: 'pl' + String(i).padStart(3, '0'), name, noteEn: en, note: id }));

export const SIZES = { face: [72, 72], cg: [512, 512], name: [512, 64], army: [128, 32], kamon: [256, 256],
  cp_name_pl: [128, 64], cp_face_msg: [128, 64], cp_face: [128, 128], name128: [128, 64], cp_name_army: [256, 128], evp: [128, 256] };
// portrait.arc's optional pictures: the army label and crest, the battle dialog's name plate and face, the HUD face, and
// the name on the duel's opening banner (evp)
const PORTRAIT_EXTRA = ['army', 'kamon', 'cp_name_pl', 'cp_face_msg', 'cp_face', 'name128', 'cp_name_army', 'evp'];
/** nine-piece portrait: the texture's columns and rows (Chara_cg_*_l|m|r, *_u|m|l UVs); visible = 36..476 x 36..426 */
export const CG_COLS = [36, 68, 444, 476], CG_ROWS = [36, 76, 326, 426];
/** the name card's visible window in its 512x64 texture (Name_l UV), and where it sits over the portrait window */
export const NAME_WIN = [96, 0, 416, 64], NAME_AT = [60, 243];
/** the select grid (charasele_hanyo Chara00..30): cell centre (x, y) and the vanilla atlas UV (u, v) of each cell */
export const GRID = [
  [-60, -163, 288, 72], [0, -163, 72, 144], [60, -163, 0, 144], [-30, -136, 432, 72], [30, -136, 144, 72],
  [-60, -109, 216, 72], [0, -109, 360, 144], [60, -109, 72, 72], [-30, -82, 72, 288], [30, -82, 288, 144],
  [-60, -55, 144, 144], [0, -55, 0, 288], [60, -55, 216, 144], [-30, -28, 72, 216], [30, -28, 144, 216],
  [0, -1, 144, 288], [-30, 26, 144, 0], [30, 26, 216, 0], [-60, 53, 72, 0], [0, 53, 432, 0], [60, 53, 0, 0],
  [-30, 80, 360, 0], [30, 80, 0, 72], [-60, 107, 432, 216], [0, 107, 288, 0], [60, 107, 432, 144],
  [-30, 134, 216, 216], [30, 134, 0, 216], [-60, 161, 288, 216], [0, 161, 360, 72], [60, 161, 360, 216],
];
export const RANDOM_CELL = 15;
/** where the select art of the player's own disc lives (templates and previews only; never in a package) */
export const ATLAS = { path: 'nativeWii/rom/jpn/select/c_common.arc', member: 'id\\texture\\jpn\\charasele_00\\charasele_00_003_ID_HQ' };
export const plFacePath = base => `nativeWii/rom/jpn/common/pl_face/pl${String(base).padStart(3, '0')}.arc`;
export const cgMember = base => `id\\texture\\jpn\\charasele_01\\charasele_01_${String(base).padStart(3, '0')}_ID_HQ`;
export const nameMember = base => `id\\texture\\jpn\\charasele_02\\charasele_02_${String(base).padStart(3, '0')}_ID_HQ`;
/** the atlas tile of a base's face (slot == id) */
export const faceUV = base => [(base % 7) * 72, Math.floor(base / 7) * 72];

// ------------------------------------------------------------------------------------------------ working paths
export const WORK_ROOT = ROSTER_DIR + '@/';
export const workDir = key => WORK_ROOT + key + '/';
export const isWorkPath = p => p.startsWith(WORK_ROOT);
/** the character key of a working path (or null) */
export const workKey = p => (isWorkPath(p) ? p.slice(WORK_ROOT.length).split('/')[0] : null);

/**
 * The base's files a character can copy, as paths below nativeWii/ with the group they show in:
 * model, weapons, closeup (cutscene close-ups), player (the base's other costume files), menu (per-id menu files).
 * Costume 1 (the default) = the base's _2p files; costume 0 = the costume-1 model, weapons and close-ups.
 */
export function characterSources(game, base, costume = 1) {
  const pl = 'pl' + String(base).padStart(3, '0'), nnn = pl.slice(2), dir = `rom/player/${pl}/`, out = [];
  const group = n => (/_model(_2p)?\.arc$/.test(n) ? 'model' : /_wep\d\d(_2p)?\.arc$/.test(n) ? 'weapons' : /_ev_(face|hand)(_2p)?\.arc$/.test(n) ? 'closeup' : 'player');
  for (const e of game.list('nativeWii/' + dir)) {
    if (e.dir || !e.name.endsWith('.arc')) continue;
    const two = /_2p\.arc$/.test(e.name);
    if (costume === 1 ? two : !two && /_(model|wep\d\d|ev_face|ev_hand)\.arc$/.test(e.name)) out.push({ rel: dir + e.name, group: group(e.name) });
  }
  for (const rel of [`rom/jpn/result/${pl}.arc`, `rom/jpn/id/friend_${nnn}.arc`, `rom/jpn/pause/friend_${nnn}.arc`,
    `rom/jpn/common/pl_face/${pl}.arc`, `rom/quest/id/idPackPl${nnn}.arc`]) if (game.onDisc('nativeWii/' + rel)) out.push({ rel, group: 'menu' });
  const order = { model: 0, weapons: 1, closeup: 2, player: 3, menu: 4 };
  return out.sort((a, b) => order[a.group] - order[b.group] || a.rel.localeCompare(b.rel));
}

/** the game reads a character's working copies as its base's original files */
export function aliasCharacter(game, ch) {
  game.dropAliases(workDir(ch.key));
  const list = characterSources(game, ch.base, ch.costume);
  for (const s of list) game.alias(workDir(ch.key) + s.rel, 'nativeWii/' + s.rel);
  return list;
}

/** a new character's state */
export function newCharacter(key, base = 0) {
  return { key, id: '', base, costume: 1, names: { en: '', id: '', ja: '' }, unlock: 'always', group: 'mod', element: '', stats: null,
    own_names: false, weapon_attack: null, hide_weapon_slots: null,      // spec draft 4; the character creator sets them (charcore.js)
    art: { face: null, cg: null, name: null, army: null, kamon: null, cp_name_pl: null, cp_face_msg: null, cp_face: null, name128: null, cp_name_army: null, evp: null, param: null } };
}

/** problems of a character's own fields (empty = fine); the package checks repeat them */
export function characterProblems(ch, all = []) {
  const p = [];
  if (!CHAR_ID_RE.test(ch.id || '')) p.push('id');
  else if (all.some(o => o !== ch && o.id === ch.id)) p.push('id-dup');
  if (!(Number.isInteger(ch.base) && ch.base >= 0 && ch.base < BASE_COUNT)) p.push('base');
  if (!(ch.names.en || '').trim()) p.push('name-en');
  if (Object.values(ch.names).some(v => [...(v || '')].length > 40)) p.push('name-long');
  if (!ch.art.face) p.push('face');
  if (!!ch.art.cg !== !!ch.art.name) p.push('portrait-half');
  return p;
}

// ------------------------------------------------------------------------------------------------ select art
/** the grid face's diamond, as the game's own faces in the atlas: 72 wide, 64 tall (rows 4..68), transparent corners
 *  (the cells overlap); a soft 1 px edge */
export const DIAMOND = { cx: 35.5, cy: 36, rx: 36, ry: 32 };
export function diamondMask(rgba, w = 72, h = 72) {
  const out = rgba.slice(), { cx, cy, rx, ry } = DIAMOND;
  for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
    const d = Math.abs(x - cx) / rx + Math.abs(y - cy) / ry, k = Math.max(0, Math.min(1, (1 - d) * ry + 0.5));
    out[(y * w + x) * 4 + 3] = Math.round(out[(y * w + x) * 4 + 3] * k);
  }
  return out;
}
/** the diamond's outline, pixel by pixel */
function diamondOutline(img, ox, oy, colour, grow = 0, thick = 1) {
  const { cx, cy } = DIAMOND, rx = DIAMOND.rx + grow, ry = DIAMOND.ry + grow;
  for (let i = 0; i <= rx * 2; i++) {
    const t = i / (rx * 2), x = cx - rx + i, dy = ry * (1 - Math.abs(2 * t - 1));
    for (const y of [cy - dy, cy + dy]) fill(img, Math.round(ox + x), Math.round(oy + y), thick, thick, colour);
  }
}

/** one TEX member in the game's layout (Mod Studio's writer), RGB5A3 (soft edges), one level */
export function selectTex(name, rgba, w, h) {
  return buildTex({ name, fmt: FMT.RGB5A3, width: w, height: h, mips: 1, data: encodeLevel(rgba, w, h, FMT.RGB5A3) });
}
export const PARAM_TYPE = 0x0b52347d;  // rPlParam (game.arc's actorParam\plNNN\plNNN): a record kept as it came
function artArc(tag, parts, param) {
  const members = parts.map(([part, img]) => {
    const [w, h] = SIZES[part];
    if (!img || img.w !== w || img.h !== h) throw new Error(`${part}: ${img ? img.w + '×' + img.h : '-'}, harus ${w}×${h}`);
    return new Member(`roster\\${tag}\\${part}`, TYPES.TEX, 2, { data: selectTex(`${tag}_${part}`, img.rgba, w, h) });
  });
  if (param) members.push(new Member(`roster\\${tag}\\param`, PARAM_TYPE, 2, { data: param }));
  return new Arc(7, members).build();
}
/** {'ui.arc': bytes, 'portrait.arc': bytes|undefined} of a character's art ({face, cg, name}: {rgba, w, h}) */
export function selectArcs(tag, art) {
  const out = { 'ui.arc': artArc(tag, [['face', art.face]]) };
  // portrait.arc: the portrait and the name card, and optionally the army label above the name and the crest behind it
  if (art.cg && art.name) out['portrait.arc'] = artArc(tag, [['cg', art.cg], ['name', art.name], ...PORTRAIT_EXTRA.filter(p => art[p]).map(p => [p, art[p]])], art.param);
  return out;
}

/** spec rule 5: ui.arc holds exactly roster\<tag>\face (TEX 72x72), portrait.arc roster\<tag>\cg (512x512) and \name
 *  (512x64), optionally \army (128x32) and \kamon (256x256). `files`: {zip name: bytes} of the package. -> errors */
export async function checkCharacterArt(manifest, files) {
  const err = [];
  for (const c of manifest.characters || []) {
    const dir = characterDir(manifest.id, c.id) + '/', tag = await uiTag(namesId(manifest), c.id);
    for (const [file, need, required, may] of [['ui.arc', ['face'], true, []], ['portrait.arc', ['cg', 'name'], false, [...PORTRAIT_EXTRA, 'param']]]) {
      const f = (manifest.files || []).find(x => x.path === dir + file), where = `karakter ${c.id}: ${file}`;
      if (!f) { if (required) err.push(`${where} tidak ada`); continue; }
      if (f.kind !== 'file' || f.op !== 'add') { err.push(`${where}: harus kind "file", op "add"`); continue; }
      for (const [lang, own] of [['', f], ...Object.entries(f.lang || {})]) {
        const data = files[own.payload];
        let arc;
        try { arc = Arc.parse(data); } catch (e) { err.push(`${where}${lang && ` (${lang})`}: bukan ARC (${e.message})`); continue; }
        const names = arc.members.map(m => m.name).sort(), exp = need.map(p => `roster\\${tag}\\${p}`).sort();
        const want = [...need, ...may.filter(p => names.includes(`roster\\${tag}\\${p}`))];
        if (!exp.every(n => names.includes(n)) || names.length !== want.length) {
          err.push(`${where}: member harus ${exp.join(', ')}${may.length ? ` (boleh juga ${may.map(p => `roster\\${tag}\\${p}`).join(', ')})` : ''} (ada ${names.join(', ') || 'tidak ada'})`); continue;
        }
        for (const part of want) {
          if (part === 'param') {  // its own rPlParam record (element, stats): an XFS v8 file
            const m = arc.get(`roster\\${tag}\\param`, PARAM_TYPE);
            if (!m || m.data.length < 8 || m.data[1] !== 0x53 || m.data[2] !== 0x46 || m.data[3] !== 0x58) err.push(`${where}: param bukan rPlParam (XFS, type 0b52347d)`);
            continue;
          }
          const m = arc.get(`roster\\${tag}\\${part}`, TYPES.TEX), [w, h] = SIZES[part];
          if (!m) { err.push(`${where}: ${part} bukan TEX`); continue; }
          try { const t = parseTex(m.data); if (t.width !== w || t.height !== h) err.push(`${where}: ${part} ${t.width}×${t.height}, harus ${w}×${h}`); }
          catch (e) { err.push(`${where}: ${part}: ${e.message}`); }
        }
      }
    }
  }
  return err;
}

/** a TEX member (with its PLT for palette textures) of an ARC as {rgba, w, h}, or null */
export function arcPicture(arcBytes, member) {
  const a = Arc.parse(arcBytes), t = a.get(member, TYPES.TEX), p = a.get(member, TYPES.PLT);
  if (!t) return null;
  const r = texRGBA(t.data, p && p.data);
  return { rgba: r.rgba, w: r.w, h: r.h };
}

// ------------------------------------------------------------------------------------------------ pictures (RGBA)
export const blank = (w, h) => ({ rgba: new Uint8Array(w * h * 4), w, h });
/** src (x, y, w, h) over dst at (dx, dy), alpha blended */
export function blit(dst, src, sx, sy, w, h, dx, dy, alpha = 1) {
  for (let y = 0; y < h; y++) {
    const ty = dy + y, fy = sy + y;
    if (ty < 0 || ty >= dst.h || fy < 0 || fy >= src.h) continue;
    for (let x = 0; x < w; x++) {
      const tx = dx + x, fx = sx + x;
      if (tx < 0 || tx >= dst.w || fx < 0 || fx >= src.w) continue;
      const s = (fy * src.w + fx) * 4, d = (ty * dst.w + tx) * 4, a = src.rgba[s + 3] / 255 * alpha;
      if (a <= 0) continue;
      const da = dst.rgba[d + 3] / 255, oa = a + da * (1 - a);
      for (let c = 0; c < 3; c++) dst.rgba[d + c] = Math.round((src.rgba[s + c] * a + dst.rgba[d + c] * da * (1 - a)) / oa);
      dst.rgba[d + 3] = Math.round(oa * 255);
    }
  }
  return dst;
}
function fill(img, x0, y0, w, h, [r, g, b, a]) {
  for (let y = Math.max(0, y0); y < Math.min(img.h, y0 + h); y++) for (let x = Math.max(0, x0); x < Math.min(img.w, x0 + w); x++) {
    const o = (y * img.w + x) * 4; img.rgba[o] = r; img.rgba[o + 1] = g; img.rgba[o + 2] = b; img.rgba[o + 3] = a;
  }
}
const hline = (img, x0, x1, y, c, dash = 0) => { for (let x = x0; x <= x1; x++) if (!dash || ((x / dash) | 0) % 2 === 0) fill(img, x, y, 1, 1, c); };
const vline = (img, x, y0, y1, c, dash = 0) => { for (let y = y0; y <= y1; y++) if (!dash || ((y / dash) | 0) % 2 === 0) fill(img, x, y, 1, 1, c); };
function dimOutside(img, x0, y0, x1, y1) {
  for (let y = 0; y < img.h; y++) for (let x = 0; x < img.w; x++) {
    if (x >= x0 && x < x1 && y >= y0 && y < y1) continue;
    const o = (y * img.w + x) * 4;
    img.rgba[o] = img.rgba[o] >> 2; img.rgba[o + 1] = img.rgba[o + 1] >> 2; img.rgba[o + 2] = img.rgba[o + 2] >> 2;
    img.rgba[o + 3] = Math.max(img.rgba[o + 3], 160);
  }
}
const GUIDE = [255, 0, 200, 255], NAMEBOX = [0, 220, 255, 255];

/**
 * The portrait template (512x512): the base's own portrait from the player's disc (or empty), outside the visible
 * window darkened, the nine pieces outlined (the game slides them in separately: keep the picture continuous
 * across the lines) and the place of the name card dashed.
 */
export function portraitTemplate(cg) {
  const img = blank(512, 512);
  if (cg) blit(img, cg, 0, 0, 512, 512, 0, 0);
  dimOutside(img, CG_COLS[0], CG_ROWS[0], CG_COLS[3], CG_ROWS[3]);
  for (const x of CG_COLS) vline(img, x === CG_COLS[3] ? x - 1 : x, CG_ROWS[0], CG_ROWS[3] - 1, GUIDE);
  for (const y of CG_ROWS) hline(img, CG_COLS[0], CG_COLS[3] - 1, y === CG_ROWS[3] ? y - 1 : y, GUIDE);
  const nx = CG_COLS[0] + NAME_AT[0], ny = CG_ROWS[0] + NAME_AT[1], nw = NAME_WIN[2] - NAME_WIN[0], nh = NAME_WIN[3] - NAME_WIN[1];
  hline(img, nx, nx + nw - 1, ny, NAMEBOX, 4); hline(img, nx, nx + nw - 1, ny + nh - 1, NAMEBOX, 4);
  vline(img, nx, ny, ny + nh - 1, NAMEBOX, 4); vline(img, nx + nw - 1, ny, ny + nh - 1, NAMEBOX, 4);
  return img;
}
/** the name card template (512x64): the base's own card, outside the visible 320 px darkened */
export function nameTemplate(name) {
  const img = blank(512, 64);
  if (name) blit(img, name, 0, 0, 512, 64, 0, 0);
  dimOutside(img, NAME_WIN[0], NAME_WIN[1], NAME_WIN[2], NAME_WIN[3]);
  vline(img, NAME_WIN[0], 0, 63, NAMEBOX); vline(img, NAME_WIN[2] - 1, 0, 63, NAMEBOX);
  return img;
}
/** the face template (72x72): the base's own face from the grid atlas, with the diamond outlined */
export function faceTemplate(atlas, base) {
  const img = blank(72, 72);
  if (atlas) { const [u, v] = faceUV(base); blit(img, atlas, u, v, 72, 72, 0, 0); }
  diamondOutline(img, 0, 0, GUIDE);
  return img;
}

/**
 * The select grid as the game shows a mod page: the character's face in cell `cell` (page 1 starts at cell 0),
 * the random cell and the other cells with the game's "?" tile (from the atlas when given), the cursor frame on it.
 * -> {rgba, w, h} (192 x 400, the layout's pixels)
 */
export function gridPreview(face, atlas = null, cell = 0) {
  const W = 192, H = 400, img = blank(W, H), ox = W / 2 - 36, oy = H / 2 - 36;
  const q = atlas ? { img: atlas, u: GRID[RANDOM_CELL][2], v: GRID[RANDOM_CELL][3] } : null;
  GRID.forEach(([x, y], c) => {
    if (c === cell && face) blit(img, face, 0, 0, 72, 72, ox + x, oy + y);
    else if (q) blit(img, q.img, q.u, q.v, 72, 72, ox + x, oy + y, c === RANDOM_CELL ? 1 : 0.7);
    else { const t = diamondMask(new Uint8Array(72 * 72 * 4).fill(90), 72, 72); blit(img, { rgba: t, w: 72, h: 72 }, 0, 0, 72, 72, ox + x, oy + y, 0.6); }
  });
  // cursor: a gold diamond around the cell
  const [cx, cy] = GRID[cell];
  diamondOutline(img, ox + cx, oy + cy, [255, 196, 40, 255], 2, 2);
  return img;
}
/** the big portrait as the select screen shows it: the visible 440x390 window with the name card over it */
export function portraitPreview(cg, name) {
  const w = CG_COLS[3] - CG_COLS[0], h = CG_ROWS[3] - CG_ROWS[0], img = blank(w, h);
  if (cg) blit(img, cg, CG_COLS[0], CG_ROWS[0], w, h, 0, 0);
  if (name) blit(img, name, NAME_WIN[0], NAME_WIN[1], NAME_WIN[2] - NAME_WIN[0], NAME_WIN[3] - NAME_WIN[1], NAME_AT[0], NAME_AT[1]);
  return img;
}

// ------------------------------------------------------------------------------------------------ export / import
/**
 * The parts of a package for the characters: edits at working paths go to nativeWii/roster/<mod>/<char>/... with
 * `from` (the base's disc file), plus each character's ui.arc / portrait.arc and its manifest entry.
 * -> {edits: Map (all edits, characters' moved), sources: Map(path -> from), newFiles: Map(path -> bytes), characters}
 */
export async function packageParts({ modId, former, characters, edits, game }) {
  const out = new Map(), sources = new Map(), newFiles = new Map(), list = [];
  const byKey = new Map(characters.map(c => [c.key, c]));
  for (const [path, arc] of edits) {
    const key = workKey(path);
    if (key === null) { out.set(path, arc); continue; }
    const ch = byKey.get(key);
    if (!ch) continue;                               // a removed character's leftovers
    const rel = path.slice(workDir(key).length), to = characterDir(modId, ch.id) + '/' + rel;
    out.set(to, arc); sources.set(to, game.source(path));
  }
  for (const ch of characters) {
    const tag = await uiTag(namesId({ id: modId, former_ids: former }), ch.id), dir = characterDir(modId, ch.id) + '/';
    for (const [n, b] of Object.entries(selectArcs(tag, ch.art))) newFiles.set(dir + n, b);
    const names = { en: ch.names.en.trim() };
    if ((ch.names.id || '').trim()) names.id = ch.names.id.trim();
    if ((ch.names.ja || '').trim()) names.ja = ch.names.ja.trim();
    list.push({ id: ch.id, base: ch.base, costume: ch.costume, names, voice: 'base', unlock: ch.unlock, group: ch.group || 'mod',
      ...(ch.element ? { element: ch.element } : {}), ...(ch.stats ? { stats: { ...ch.stats } } : {}),
      ...(ch.own_names ? { own_names: true } : {}), ...((ch.weapon_attack || []).length ? { weapon_attack: [...ch.weapon_attack] } : {}),
      ...((ch.hide_weapon_slots || []).length ? { hide_weapon_slots: [...ch.hide_weapon_slots] } : {}) });
  }
  return { edits: out, sources, newFiles, characters: list };
}

/**
 * A package's characters back into the studio: from the merged files (applyPackages), each character's state with
 * its art decoded, its copies moved to working paths, the rest untouched. keyOf(i) names the new keys.
 * -> {characters, work: Map(working path -> bytes), rest: Map(path -> bytes)}
 */
export async function splitCharacters(manifest, files, keyOf = i => 'k' + (i + 1)) {
  const chars = [], work = new Map(), rest = new Map(), dirs = [];
  for (const [i, c] of (manifest.characters || []).entries()) {
    const ch = newCharacter(keyOf(i), c.base);
    ch.id = c.id; ch.costume = c.costume === undefined ? 1 : c.costume; ch.unlock = c.unlock || 'always'; ch.group = c.group || 'mod';
    ch.element = c.element || ''; ch.stats = c.stats ? { ...c.stats } : null;
    ch.own_names = c.own_names === true; ch.weapon_attack = c.weapon_attack ? [...c.weapon_attack] : null; ch.hide_weapon_slots = c.hide_weapon_slots ? [...c.hide_weapon_slots] : null;
    Object.assign(ch.names, c.names || {});
    const tag = await uiTag(namesId(manifest), c.id), dir = characterDir(manifest.id, c.id) + '/';
    const ui = files.get(dir + 'ui.arc'), pt = files.get(dir + 'portrait.arc');
    if (ui) ch.art.face = arcPicture(ui, `roster\\${tag}\\face`);
    if (pt) {
      ch.art.cg = arcPicture(pt, `roster\\${tag}\\cg`); ch.art.name = arcPicture(pt, `roster\\${tag}\\name`);
      for (const part of PORTRAIT_EXTRA) ch.art[part] = arcPicture(pt, `roster\\${tag}\\${part}`);
      const param = Arc.parse(pt).get(`roster\\${tag}\\param`, PARAM_TYPE);
      ch.art.param = param ? param.data : null;
    }
    chars.push(ch); dirs.push([dir, ch]);
  }
  for (const [path, bytes] of files) {
    const hit = dirs.find(([d]) => path.startsWith(d));
    if (!hit) { if (!path.startsWith(ROSTER_DIR)) rest.set(path, bytes); continue; }
    const rel = path.slice(hit[0].length);
    if (rel.startsWith('rom/')) work.set(workDir(hit[1].key) + rel, bytes);
  }
  return { characters: chars, work, rest };
}
