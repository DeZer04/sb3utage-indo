// The character creator's logic ("Buat Karakter", beta), without the DOM: the page (charwiz.js) and the command line tool
// (tools/modstudio/charcreator.mjs) use the same code. Version 1: a character made from one of the game's generals. It
// plays with the general's own moves and brings its own name, colours, pictures and strength.
//
//  - A DRAFT is a plain object (newDraft): what the player chose. It can be kept in the browser and continued later.
//  - readBase() reads what the pages need from the player's own disc; buildCharacter() makes the .sb3umod; checkDraft()
//    and checkBuilt() say in plain words what is missing or not right.
//  - The package holds only differences to the game's files and the player's own pictures; ownWork() proves it.
//  - An own 3D model or weapon from Blender (.glb) goes in through charmodel.js, which also knows the limits.
//
// What the engine does with it (read in runtime/src/hle/utage_roster.cpp; seen in the released 1.0.9 on 26 Dec 2026):
//  - own_names: the battle files come from the character's folder for its own player only, so it may stand beside its
//    general. The textures keep the general's names (a new name would need the whole member in the package, which is the
//    game's data): a second player who plays the general in the same costume in the same battle shares them. The weapon
//    files name their pieces alike in both costumes: the general in the same battle, whoever leads him, holds the
//    character's weapon (seen).
//  - weapon_attack counts in battle. `stats` (health, defense) are only shown on the select page: a record of its own
//    (actorParam\<name tag>\<name tag>) must NOT be added alone. The engine looks for own names without the type, and
//    the general's hit and command tables have the same name: they would be asked for under the new one and not be there.
import { strToU8, strFromU8 } from '../vendor/fflate-0.8.2/fflate.esm.js';
import { Arc, TYPES, TYPE_NAMES } from './arc.js';
import { parseTex, texRGBA, retexture } from './tex.js';
import { recolour, rgb2hsv } from './paint.js';
import { be16, equalBytes } from './bin.js';
import { parseXfs } from './xfs.js';
import { parseRmd } from './rmd.js';
import { loadSimplifier } from './m3dlight.js';
import { readOwnModel, checkOwnModel, sharedWith, putModel, putScene, putWeapon, gamePictures } from './charmodel.js';
import { buildPackage, readPackage, applyPackages, longNames, NAME_LETTERS, IDS_LETTERS, CHAR_ID_RE, ID_RE, characterDir, uiTag } from './sb3umod.js';
import { readMoves, samePlain, canMix, writeMoveset, parseMoveset, MOVES, BUTTONS, SKILLS, goesOn } from './moves.js';
import { effectFile, dressEffects, onlyColours, anyFx, readFx } from './charfx.js';
import { BASES, SIZES, PARAM_TYPE, newCharacter, aliasCharacter, workDir, packageParts, selectArcs, checkCharacterArt, diamondMask, blank, blit } from './roster.js';

export const DRAFT_VERSION = 1;
export const APP_MIN = '1.0.9';                    // the first game version with extra characters
/** the generals a character can be made from: only what was looked at in a battle, with colours, own body and own weapon (the owner decides on more); the first is the one a new draft starts with */
export const FIRST_BASES = [23, 2, 7, 19, 22, 28];
/** name plates with two rows (128x64); every other general's has one (128x32), kept at the top of the same picture */
export const TWO_ROW_PLATES = [5, 11, 13, 16];
/** the partners the game itself gives a general who chose none (its table at 0x808744E8): those are known to work */
export const ALLIES = [0, 1, 2, 3, 8, 10, 14, 16, 21, 22, 23, 24, 25];
export const WEAPONS = 7;                          // weapon files of a general: plNNN_wep00 .. 06
const pl = b => 'pl' + String(b).padStart(3, '0');

/**
 * The owner's answers (26 Dec 2026), each one a switch: another answer changes a field or a sentence, not the pages.
 * askSource: the maker says where his pictures and model come from and that he may use them, else nothing is saved. Asked only
 *   when something of his own is in the character (`ownThings`), not for the general in other colours.
 * tellUnchecked: a saved character is called a player's own that SB3Utage has not checked.
 * gameShape: what is said when a "own" model is mostly the game's shape again (from this share of its points on): 'stop', 'warn'
 * or null for nothing.
 */
export const RULES = { askSource: true, tellUnchecked: true, gameShape: 'warn', gameShapeFrom: 0.3 };
/** is anything in the draft the maker brought himself? A photo of the general that the page took is not */
export const ownThings = d => !!(d.model || d.weapon.own || d.art.kamon || d.art.face || (d.art.cg && !d.photo));

// ------------------------------------------------------------------------------------------------ the draft
export const COLOUR = { on: false, hue: 0, sat: 1, val: 1, keepSkin: true };
export const STEPS_OF = { weak: 0.85, normal: 1, strong: 1.15 };
export function newDraft(key, base = FIRST_BASES[0]) {
  return { v: DRAFT_VERSION, key, base, costume: 1, modId: '', charId: '', version: '1.0', author: '', name: '', nameJa: '', army: '',
    colours: {},                                   // part -> COLOUR
    model: null,                                   // an own 3D model: {file, glb (its bytes), mode: 'all' | 'add', bright}
    weapon: { colour: null, own: null, sheath: false },   // COLOUR; {file, glb, bright}; keep the scabbard beside an own weapon
    ally: -1,                                      // one of ALLIES, -1 = nobody comes along
    fx: null,                                      // the colour of his effects (charfx.js readFx), null = as in the game
    moves: null,                                   // his skills on other buttons (moves.js plainMoves), null = as the general's
    art: { cg: null, face: null, kamon: null },    // {rgba, w, h}
    photo: false,                                  // the big picture is the page's photo of the model
    faceBox: { x: 176, y: 56, s: 160 },            // the head in the big picture
    strength: { health: 'normal', attack: 'normal', defense: 'normal' }, expert: null, ownNames: true, source: '', mine: false, step: 'base', saved: 0,
    renamed: false };                              // got short ids after a package with long ones was made
}
/** a name as an id: latin letters and digits; '' when nothing is left (a Japanese name) */
export const slug = s => s.normalize('NFKD').replace(/[\u0300-\u036f]/g, '').toLowerCase().replace(/[^a-z0-9]+/g, '_').replace(/^_+|_+$/g, '').slice(0, 20).replace(/_+$/, '');
/** the words of a slug that fit into n letters; a first word that is longer is cut */
const fit = (s, n) => { while (s.length > n && s.includes('_')) s = s.slice(0, s.lastIndexOf('_')); return s.slice(0, Math.max(1, n)); };
/**
 * ids made once: they name the character's save record, so a later change of the name leaves them alone. Both are in the name of
 * every file the game loads for him, so they stay short whatever he is called: IDS_LETTERS together.
 */
export function giveIds(d, random = () => Math.floor(Math.random() * 36 ** 4)) {
  if (d.modId && d.charId) return d;
  const s = slug(d.name) || 'karakter';
  d.modId = d.modId || `${fit(s, Math.min(10, IDS_LETTERS - 5 - (d.charId.length || 6))).replace(/_/g, '-')}-${(random() % 36 ** 4).toString(36).padStart(4, '0')}`;
  d.charId = d.charId || fit(s, Math.min(6, IDS_LETTERS - d.modId.length));
  return d;
}
/** other, short ids for a character from before they were kept short. For the game he is a new one: his level starts again */
export function shortIds(d, random) { d.modId = d.charId = ''; d.renamed = true; return giveIds(d, random); }
/** letters of the longest name the game gets for the draft's files (sb3umod.js longNames), told before they are made */
export function nameLetters(d) {
  const on = c => !!(c && c.on), files = ['portrait.arc'];
  if (d.ownNames) {
    if (d.model || Object.values(d.colours).some(on)) files.push(modelPath(d));
    if (d.model) files.push(playerFile(d, 'ev_face'));             // ev_hand has as many
    if (d.weapon.own || on(d.weapon.colour)) files.push(weaponPath(d, 0));
    if (d.fx && anyFx(d.fx)) files.push(effectFile(d.base));
  }
  return `${characterDir(d.modId, d.charId)}/`.length + Math.max(...files.map(f => f.length)) - 'nativeWii/'.length - '.arc'.length;
}

// ------------------------------------------------------------------------------------------------ what the disc says
/** the general's level-1 values, from the player's own disc */
export async function readBase(game, base) {
  const at = `nativeWii/rom/jpn/result/${pl(base)}.arc`, d = await game.read(at);
  if (!d) throw new Error(`File game tidak ditemukan: ${at}`);
  const m = Arc.parse(d).get(`actorParam\\${pl(base)}\\${pl(base)}`, PARAM_TYPE);
  if (!m) throw new Error(`Data ${BASES[base].name} tidak ditemukan.`);
  const r = parseXfs(m.data, { strict: false }).root;
  const g = await game.read('nativeWii/rom/game.arc'), weapons = [];
  if (g) {
    const a = Arc.parse(g);
    for (let k = 0; k < 7; k++) { const w = a.members.find(x => x.name === `misc\\weapon_data\\wp000_0${k}`); if (w) weapons.push(be16(w.data, 0x0a)); }
  }
  return { base, hp: r.mDefaultHp, attack: r.mAttackPower, defense: r.mDefensePower, element: r.mAtkAttr, weapons };
}
/** the lowest and highest value of the 30 generals (Utage's level 1): outside of it only in the expert view */
export const USUAL = { hp: [19000, 35000], attack: [130, 400], defense: [50, 260] };

/**
 * The player's choice as numbers. Attack goes into the weapons (weapon_attack), which counts in battle: general + weapon
 * becomes `factor` times as strong. Health and defense go into `stats`.
 */
export function strengthOf(info, d) {
  const f = k => STEPS_OF[d.strength[k]] || 1, e = d.expert || {};
  const hp = Math.round(e.hp || info.hp * f('health')), defense = Math.round(e.defense ?? info.defense * f('defense')), fa = e.attack ? e.attack / info.attack : f('attack');
  const weapon_attack = info.weapons.length === 7 && fa !== 1 ? info.weapons.map(w => Math.max(0, Math.min(9999, Math.round((info.attack + w) * fa - info.attack)))) : null;
  const own = hp !== info.hp || defense !== info.defense;
  return { stats: own ? { hp, attack: info.attack, defense } : null, weapon_attack };
}

// ------------------------------------------------------------------------------------------------ colours
const PART_NAMES = { body: 'body', coat: 'coat', hair: 'hair', face: 'face', cloth: 'coat', cape: 'coat', armor: 'body' };
/** the pictures of a model file by part: Map(part -> [member names]); `_BM` = the colour picture */
export function colourParts(arc, base) {
  const out = new Map(), re = new RegExp(`^${pl(base)}_(.+?)(_2p)?_BM$`, 'i');
  for (const m of arc.members) {
    if (m.type !== TYPES.TEX) continue;
    const hit = re.exec(m.name.split('\\').pop());
    if (!hit) continue;
    const word = hit[1].toLowerCase().split('_')[0].replace(/\d+$/, ''), part = PART_NAMES[word] || word;
    out.set(part, [...(out.get(part) || []), m.name]);
  }
  return out;
}
/** 255 = cloth, 0 = skin: skin is told by its colour in blocks of 8x8, so single brown threads don't count */
export function clothMask(rgba, w, h, B = 8) {
  const bw = Math.ceil(w / B), bh = Math.ceil(h / B), votes = new Uint16Array(bw * bh);
  for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
    const o = (y * w + x) * 4, [H, S, V] = rgb2hsv(rgba[o], rgba[o + 1], rgba[o + 2]);
    if (H >= 8 && H <= 33 && S >= 0.28 && S <= 0.75 && V >= 0.34) votes[Math.floor(y / B) * bw + Math.floor(x / B)]++;
  }
  const skin = new Uint8Array(bw * bh);
  for (let i = 0; i < skin.length; i++) skin[i] = votes[i] > B * B * 0.55 ? 1 : 0;
  // a block with fewer than two skin neighbours is a patch of leather or metal, not a hand
  const keep = new Uint8Array(skin.length);
  for (let y = 0; y < bh; y++) for (let x = 0; x < bw; x++) {
    if (!skin[y * bw + x]) continue;
    let n = 0;
    for (const [dx, dy] of [[1, 0], [-1, 0], [0, 1], [0, -1]]) { const X = x + dx, Y = y + dy; if (X >= 0 && Y >= 0 && X < bw && Y < bh && skin[Y * bw + X]) n++; }
    if (n >= 2) keep[y * bw + x] = 1;
  }
  const mask = new Uint8Array(w * h).fill(255);
  for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
    const X = Math.floor(x / B), Y = Math.floor(y / B);
    let s = 0;
    for (let j = -1; j <= 1 && !s; j++) for (let i = -1; i <= 1; i++) if (Y + j >= 0 && X + i >= 0 && Y + j < bh && X + i < bw && keep[(Y + j) * bw + X + i]) { s = 1; break; }
    if (s) mask[y * w + x] = 0;
  }
  return mask;
}
/** a mask with soft edges (the mean of a square around each pixel) */
function soften(mask, w, h, r = 4) {
  const pass = (src, n, lines, step, line) => {
    const out = new Uint8Array(src.length);
    for (let l = 0; l < lines; l++) {
      let sum = 0, cnt = 0;
      for (let i = 0; i < Math.min(r, n); i++) { sum += src[l * line + i * step]; cnt++; }
      for (let i = 0; i < n; i++) {
        if (i + r < n) { sum += src[l * line + (i + r) * step]; cnt++; }
        if (i - r - 1 >= 0) { sum -= src[l * line + (i - r - 1) * step]; cnt--; }
        out[l * line + i * step] = Math.round(sum / cnt);
      }
    }
    return out;
  };
  return pass(pass(mask, w, h, 1, w), h, w, w, 1);
}
/** one picture in the chosen colour (the page's preview and the package use the same). Light raises the dark parts more
 *  than the bright ones (v * k / (1 + v * (k - 1))), so nothing burns out. */
export function paintPart(rgba, w, h, c) {
  const src = new Uint8Array(rgba), k = Math.max(0.1, c.val);
  for (let i = 0; i < src.length; i += 4) {
    const v = Math.max(src[i], src[i + 1], src[i + 2]) / 255, f = k > 1 ? k / (1 + v * (k - 1)) : k;
    for (let q = 0; q < 3; q++) src[i + q] = Math.min(255, Math.round(src[i + q] * f));
  }
  const cloth = recolour(src, null, { colorize: true, colorHue: c.hue, sat: c.sat, val: 1 });
  if (!c.keepSkin) return cloth;
  const mask = soften(clothMask(rgba, w, h), w, h), out = new Uint8Array(rgba);
  for (let i = 0; i < mask.length; i++) { const t = mask[i] / 255; if (t) for (let q = 0; q < 3; q++) out[i * 4 + q] = Math.round(rgba[i * 4 + q] * (1 - t) + cloth[i * 4 + q] * t); }
  return out;
}
const two = d => (d.costume ? '_2p' : '');
const playerFile = (d, s) => `rom/player/${pl(d.base)}/${pl(d.base)}_${s}${two(d)}.arc`;
const inner = (d, s = '') => `model\\game\\${pl(d.base)}\\${pl(d.base)}${s}${two(d)}`;
export const modelPath = d => playerFile(d, 'model');
export const weaponPath = (d, k) => playerFile(d, `wep0${k}`);
export const modelMember = d => inner(d);
/** the weapon's colour pictures in one weapon file */
export const weaponPictures = arc => arc.members.filter(m => m.type === TYPES.TEX && /_BM\d*$/i.test(m.name));
/**
 * A weapon that is worn on the body's own bones, or an arm of its own, and lies in no hand: 3's gauntlets, 10's litter, 12's shadow
 * arms, 29's machine. An own weapon has no place there [seen with 3: it flies beside him].
 */
const worn = model => model.bones.some(b => /^(body|arm)_j/.test(b.name));
/** the general's model and the first weapon's (parseRmd), to measure an own one against. weapon null: it can't be replaced */
export async function originals(game, d) {
  const model = Arc.parse(await game.read('nativeWii/' + modelPath(d))).get(modelMember(d), TYPES.RMD), wep = await game.read('nativeWii/' + weaponPath(d, 0));
  const w = wep && Arc.parse(wep).members.find(m => m.type === TYPES.RMD);       // six generals (20, 21, 24 to 27) have none there: theirs is in the model file
  const weapon = w ? parseRmd(w.data) : null;
  return { model: parseRmd(model.data), weapon: weapon && !worn(weapon) ? weapon : null };
}
/**
 * The own model and weapon of a draft, read and looked at: {model, weapon (charmodel.js readOwnModel), notes}. A file that can't
 * be read is a 'stop' note. decode(bytes, mime) -> {rgba, w, h}.
 */
export async function readOwn(game, d, decode) {
  const out = { model: null, weapon: null, notes: [] };
  if (!d.model && !d.weapon.own) return out;
  const orig = await originals(game, d);
  for (const [k, x] of [['model', d.model], ['weapon', d.weapon.own]]) {
    if (!x) continue;
    if (!orig[k]) { out.notes.push({ ...note('stop', 'NO_WEAPON', 'Senjata karakter asal ini belum bisa diganti.', 'This general\'s weapon can\'t be replaced yet (it is in his model file, or it is worn and not held in a hand).'), of: k }); continue; }
    try {
      const own = await readOwnModel(x.glb, decode), notes = checkOwnModel(own, orig[k], { kind: k, mode: k === 'model' ? x.mode : 'all' });
      if (RULES.gameShape && !notes.some(n => n.level === 'stop') && sharedWith(own, orig[k]) >= RULES.gameShapeFrom) notes.push(note(RULES.gameShape, 'GAME_SHAPE', `Bentuk ${k === 'model' ? 'modelnya' : 'senjatanya'} masih banyak yang sama dengan aslinya di game. Pakai untuk dirimu sendiri, jangan dibagikan.`, `Much of the ${k}'s shape is still the game's own. Keep it to yourself, don't share it.`));
      out[k] = own; out.notes.push(...notes.map(n => ({ ...n, of: k })));
    } catch (e) { out.notes.push({ ...note('stop', 'UNREADABLE', e.message, e.message), of: k }); }
  }
  if (out.model && d.model.mode === 'all' && !out.notes.some(n => n.of === 'model' && n.level === 'stop')) out.notes.push({ ...note('info', 'FACE_STILL', 'Di adegan cerita, wajah dan jari modelmu tidak bergerak.', 'In story scenes your model\'s face and fingers don\'t move.'), of: 'model' });
  return out;
}
/** one weapon file in the character's look: the colour, then the own weapon */
export async function dressWeapon(a, d, own, o) {
  const c = d.weapon.colour;
  if (c && c.on && !(own.weapon && !d.weapon.sheath)) for (const m of weaponPictures(a)) { const p = texRGBA(m.data); m.setData(retexture(m.data, paintPart(p.rgba, p.w, p.h, { ...c, keepSkin: false }), p.w, p.h)); }
  return own.weapon ? putWeapon(a, own.weapon, { ...o, bright: d.weapon.own.bright, sheath: d.weapon.sheath }) : null;
}
/** the character's changed files: Map(working path -> Arc) */
export async function paintedFiles(game, d, ch, { log = () => {}, own = {}, tag = 'own' } = {}) {
  const out = new Map(), path = workDir(ch.key) + modelPath(d), bytes = await game.read(path), open = async rel => { const b = await game.read(workDir(ch.key) + rel); return b ? Arc.parse(b) : null; };
  if (!bytes) throw new Error('Model karakter asal tidak ditemukan.');
  const arc = Arc.parse(bytes), pictures = own.model ? gamePictures(arc) : null, lib = own.model || own.weapon ? await loadSimplifier() : null;
  const o = { mode: d.model && d.model.mode, bright: d.model && d.model.bright, tag, lib, pictures }, put = own.model ? await putModel(arc, modelMember(d), own.model, o) : null;
  let changed = !!put;
  // colours are for what is still the general's: on a body of the player's own nothing is
  if (!put || o.mode === 'add' || put.looks.looks.some(l => l.game)) for (const [part, names] of colourParts(arc, d.base)) {
    const c = d.colours[part];
    if (!c || !c.on) continue;
    for (const n of names) {
      log(n.split('\\').pop());
      const m = arc.get(n, TYPES.TEX), pic = texRGBA(m.data);
      m.setData(retexture(m.data, paintPart(pic.rgba, pic.w, pic.h, c), pic.w, pic.h)); changed = true;
    }
  }
  // unchanged: left out, the engine then takes the general's (MapFor finds nothing); the library refuses a file that changes nothing
  if (changed) out.set(path, arc);
  if (own.model) {
    log('model');
    out.put = put;
    // the close-up head and hands of the scenes
    for (const [rel, parts] of [[playerFile(d, 'ev_face'), [['head', '_face']]], [playerFile(d, 'ev_hand'), [['left', '_handl'], ['right', '_handr']]]]) {
      const a = await open(rel);
      if (!a) continue;
      let n = 0;
      for (const [zone, s] of parts) if (a.get(inner(d, s), TYPES.RMD)) n += putScene(a, inner(d, s), zone, put, o);
      if (n || d.model.mode === 'all') out.set(workDir(ch.key) + rel, a);
    }
  }
  const c = d.weapon.colour;
  if (own.weapon || (c && c.on)) for (let k = 0; k < WEAPONS; k++) {
    const a = await open(weaponPath(d, k));
    if (!a) continue;
    log('senjata ' + (k + 1));
    await dressWeapon(a, d, own, { tag, lib });
    out.set(workDir(ch.key) + weaponPath(d, k), a);
  }
  if (d.fx && anyFx(d.fx)) {
    log('efek');
    const a = await open(effectFile(d.base)), joints = new Set(parseRmd(arc.get(modelMember(d), TYPES.RMD).data).wrapper.records.map(r => r.joint));
    if (a && (await dressEffects(game, d.base, a, d.fx, { hasJoint: j => joints.has(j) })).changed.length) out.set(workDir(ch.key) + effectFile(d.base), a);
  }
  // a file in which nothing came out different (a weapon without a colour picture): left out as well, for the same reason
  for (const [p, a] of [...out]) {
    const o = Arc.parse(await game.read(p));
    if (o.members.length === a.members.length && a.members.every((m, i) => m.key === o.members[i].key && equalBytes(m.data, o.members[i].data))) out.delete(p);
  }
  return out;
}

// ------------------------------------------------------------------------------------------------ pictures
/** the square `box` {x, y, s} of a picture, scaled to n x n (averaged) */
export function cropTo(img, { x, y, s }, n) {
  const out = blank(n, n), k = s / n, sub = Math.max(1, Math.min(8, Math.ceil(k)));
  for (let j = 0; j < n; j++) for (let i = 0; i < n; i++) {
    let r = 0, g = 0, b = 0, a = 0;
    for (let v = 0; v < sub; v++) for (let u = 0; u < sub; u++) {
      const X = Math.floor(x + (i + (u + 0.5) / sub) * k), Y = Math.floor(y + (j + (v + 0.5) / sub) * k);
      if (X < 0 || Y < 0 || X >= img.w || Y >= img.h) continue;
      const o = (Y * img.w + X) * 4, A = img.rgba[o + 3];
      r += img.rgba[o] * A; g += img.rgba[o + 1] * A; b += img.rgba[o + 2] * A; a += A;
    }
    if (!a) continue;
    out.rgba.set([Math.round(r / a), Math.round(g / a), Math.round(b / a), Math.round(a / (sub * sub))], (j * n + i) * 4);
  }
  return out;
}
/** a plain backdrop for the small face: the select page's faces have no holes */
function backdrop(n, hue) {
  const img = blank(n, n);
  for (let y = 0; y < n; y++) for (let x = 0; x < n; x++) {
    const t = y / n, f = (hue % 360) / 360, k = i => 0.5 + 0.5 * Math.cos(2 * Math.PI * (f - i / 3)), v = 120 - 70 * t;
    img.rgba.set([Math.round(v * (0.4 + 0.6 * k(0))), Math.round(v * (0.4 + 0.6 * k(1))), Math.round(v * (0.4 + 0.6 * k(2))), 255], (y * n + x) * 4);
  }
  return img;
}
export const mainHue = d => { const c = Object.values(d.colours).find(x => x && x.on); return c ? c.hue : 210; };
/**
 * Every picture the game shows for the character, from the player's few: the big picture, a crest and the names.
 * text(string, w, h, {colour, edge, vertical}) -> {rgba, w, h}: a drawn name (a canvas in the browser, pixelart.mjs in Node).
 */
export function makePictures(d, text) {
  const cg = d.art.cg;
  if (!cg) return { cg: null, name: null, face: d.art.face };
  const n = d.name.trim(), box = d.faceBox, wide = { x: box.x - box.s * 0.25, y: box.y - box.s * 0.1, s: box.s * 1.5 };
  const place = (w, h, img, x, y) => blit(blank(w, h), img, 0, 0, img.w, img.h, x, y);
  let face = d.art.face;
  if (!face) { face = backdrop(72, mainHue(d)); blit(face, cropTo(cg, box, 72), 0, 0, 72, 72, 0, 0); face.rgba = diamondMask(face.rgba); }
  const art = { cg, face,
    name: place(512, 64, text(n, 304, 52), 104, 6),
    name128: place(128, 64, text(n, 124, 28), 2, 18),
    cp_name_pl: place(128, 64, text(n, 124, 22), 2, 1),      // the screens draw the upper row (rows 0 to about 24)
    cp_face_msg: place(128, 64, cropTo(cg, wide, 64), 32, 0),
    cp_face: cropTo(cg, wide, 128),
    evp: place(128, 256, text(n, 60, 248, { vertical: true }), 2, 4) };   // the duel's opening: the name in the left half
  if (d.army.trim()) art.army = place(128, 32, text(d.army.trim(), 122, 26), 3, 3);
  if (d.art.kamon) art.kamon = d.art.kamon;
  return art;
}

// ------------------------------------------------------------------------------------------------ checks in plain words
const note = (level, code, id, en) => ({ level, code, id, en });
/** what is missing or odd in the draft: [{level: 'stop' | 'warn' | 'info', code, id, en}]. own: readOwn()'s notes */
export function checkDraft(d, info = null, own = []) {
  const out = [], len = [...d.name.trim()].length;
  if (!len) out.push(note('stop', 'NAME', 'Nama karakter belum diisi.', 'The character has no name yet.'));
  if (len > 40) out.push(note('stop', 'NAME_LONG', 'Nama terlalu panjang. Paling banyak 40 huruf.', 'The name is too long. 40 letters at most.'));
  else if (len > 18) out.push(note('warn', 'NAME_SMALL', 'Nama ini panjang, jadi hurufnya akan kecil di dalam game.', 'This name is long, so its letters will be small in the game.'));
  if (!d.author.trim()) out.push(note('stop', 'AUTHOR', 'Nama pembuat belum diisi.', 'The maker\'s name is missing.'));
  if (d.modId && !ID_RE.test(d.modId) || d.charId && !CHAR_ID_RE.test(d.charId)) out.push(note('stop', 'ID', 'Kode karakter tidak bisa dipakai. Pakai huruf kecil dan angka.', 'The character\'s code can\'t be used. Use small letters and digits.'));
  else if (d.modId && d.charId && nameLetters(d) > NAME_LETTERS) out.push(note('stop', 'ID_LONG', 'Kode karakter ini, yang dibuat dari namanya, terlalu panjang. Game bisa macet di loading. Tekan Pendekkan kode. Namanya tetap, tapi levelnya di game mulai dari awal.', 'This character\'s code, made from the name, is too long. The game can hang on the loading screen. Press Shorten code. The name stays, but the level in the game starts over.'));
  if (d.renamed) out.push(note('warn', 'ID_NEW', 'Kode karakter ini sudah dipendekkan. Hapus versi lamanya dari aplikasi sebelum memasang yang baru.', 'This character\'s code was shortened. Remove the old version from the app before you install the new one.'));
  if (!d.art.cg) out.push(note('stop', 'PICTURE', 'Gambar besar belum ada.', 'The big picture is missing.'));
  else if (d.art.cg.w !== 512 || d.art.cg.h !== 512) out.push(note('stop', 'PICTURE_SIZE', 'Gambar besar harus 512 x 512.', 'The big picture must be 512 x 512.'));
  if (RULES.askSource && ownThings(d) && !d.source.trim()) out.push(note('stop', 'SOURCE', 'Tulis dulu dari mana gambar dan modelnya.', 'Say where the pictures and the model come from.'));
  if (RULES.askSource && ownThings(d) && !d.mine) out.push(note('stop', 'MINE', 'Pastikan dulu gambar dan modelnya boleh kamu pakai.', 'Confirm that you may use the pictures and the model.'));
  if (!d.army.trim()) out.push(note('info', 'ARMY', 'Nama pasukan kosong. Game menampilkan pasukan karakter asalnya.', 'No army name. The game shows the general\'s army.'));
  if (!d.art.kamon) out.push(note('info', 'CREST', 'Lambang kosong. Game menampilkan lambang karakter asalnya.', 'No crest. The game shows the general\'s crest.'));
  out.push(...own);
  if (d.fx && anyFx(d.fx)) out.push(note('info', 'FX_SHARED', 'Percikan dan debu yang dipakai semua karakter warnanya tetap.', 'Sparks and dust that every character shares keep their colour.'));
  if (!d.model && !Object.values(d.colours).some(c => c && c.on)) out.push(note('warn', 'SAME_LOOK', `Warna belum diubah. Di pertempuran karakter ini tampak sama dengan ${BASES[d.base].name}.`, `No colour was changed. In battle this character looks like ${BASES[d.base].name}.`));
  if (info) {
    const s = strengthOf(info, d);
    if (s.stats) out.push(note('warn', 'STATS_SHOWN_ONLY', 'Kesehatan dan pertahanan baru tampil di layar pilih. Di pertempuran nilainya masih milik karakter asalnya. Serangan sudah berlaku.', 'Health and defence are only shown on the select page for now. In battle the general\'s values still count. Attack does count.'));
    const e = d.expert || {};
    if ((e.hp && (e.hp < 1000 || e.hp > 99999)) || (e.attack && e.attack > 2000) || (e.defense && (e.defense < 0 || e.defense > 2000))) out.push(note('stop', 'STATS_RANGE', 'Angka kekuatan di luar batas game.', 'A strength value is outside the game\'s limits.'));
    else if (Object.entries(USUAL).some(([k, [a, b]]) => e[k] && (e[k] < a || e[k] > b))) out.push(note('warn', 'STATS_UNUSUAL', 'Ada angka yang di luar kebiasaan karakter asli. Permainan bisa terlalu mudah atau terlalu sulit.', 'A value is outside what the original generals have. The game may get too easy or too hard.'));
  }
  if (d.moves && canMix(d.base) && !samePlain(d.moves, d.base)) {
    const late = SKILLS.filter(k => MOVES[d.base].lv[k][0] > 1).map(k => [BUTTONS[k].name, MOVES[d.base].lv[k][0]]);
    if (late.length) out.push(note('info', 'MOVES_LEVEL', `Tombol jurus terbuka seperti di karakter asalnya: ${late.map(([n, l]) => `${n} di level ${l}`).join(', ')}.`, `The skill buttons open as the general's do: ${late.map(([n, l]) => `${n} at level ${l}`).join(', ')}.`));
    const cut = goesOn(d.base).filter(k => d.moves.finish === k || SKILLS.some(b => d.moves.skills[b].length > 1 && d.moves.skills[b].includes(k))).map(k => BUTTONS[k].name);
    if (cut.length) out.push(note('info', 'MOVES_CUT', `Jurus ${cut.join(', ')} biasanya punya lanjutan. Lanjutannya hanya keluar kalau jurus itu sendirian di satu tombol.`, `The skill ${cut.join(', ')} usually goes on. That part only comes when the skill lies alone on a button.`));
    for (const k of MOVES[d.base].stay || []) out.push(note('info', 'MOVES_STAY', `Jurus ${BUTTONS[k].name} karakter ini ditahan dulu, baru dilepas. Jadi jurus itu hanya bisa sendirian di tombolnya sendiri.`, `This general's skill ${BUTTONS[k].name} is held and then let go, so it can only lie alone on its own button.`));
    out.push(note('info', 'MOVES_LIST', 'Daftar jurus di menu jeda masih menampilkan susunan karakter asalnya.', 'The skill list in the pause menu still shows the general\'s own order.'));
  }
  if (d.ownNames) out.push(note('info', 'SAME_COSTUME', `Kalau pemain 2 memakai ${BASES[d.base].name} dengan kostum ${d.costume + 1}, ${d.model ? 'tampilan' : 'warna'} keduanya bisa tertukar.`, `If player 2 plays ${BASES[d.base].name} in costume ${d.costume + 1}, the two can get each other's ${d.model ? 'look' : 'colours'}.`));
  // seen in the game (26 Dec 2026): the weapon files name their pieces alike in both costumes, and a battle keeps one piece of a name
  if (d.ownNames && (d.weapon.own || (d.weapon.colour && d.weapon.colour.on))) out.push(note('info', 'SAME_WEAPON', `Kalau ${BASES[d.base].name} yang asli ada di pertempuran yang sama, senjata keduanya bisa tertukar.`, `If ${BASES[d.base].name} himself is in the same battle, the two can get each other's weapon.`));
  return out;
}
/** whole members of the game inside the package: none may be there. [{path, member}] */
export async function ownWork(game, manifest, files) {
  const bad = [], disc = new Map();
  for (const f of manifest.files) {
    const from = f.from || (await game.read(f.path) ? f.path : null);
    if (!from || !f.members) continue;
    if (!disc.has(from)) disc.set(from, Arc.parse(await game.read(from)).members);
    for (const o of f.members) {
      if (!o.payload || o.op === 'patch') continue;
      const p = files[o.payload];
      if (disc.get(from).some(m => m.size === p.length && m.data.every((b, i) => b === p[i]))) bad.push({ path: f.path, member: o.member });
    }
  }
  return bad;
}
/** a picture of the player's own model or weapon in a file of the general: <model>_<six digits of the character's tag><number>_BM */
const OWN_PICTURE = /_[0-9a-f]{6}\d+_BM$/;
/** what the game moves, shows and hides a model by: its bones and parts */
const skeleton = rmd => { const m = parseRmd(rmd); return JSON.stringify([m.wrapper.records.map(r => [r.joint, r.parent, r.node]), m.bones.map(b => [b.name, b.parent, [...b.bind]])]); };
/** the finished package, put on the player's disc once: throws when it can't be installed. -> notes */
export async function checkBuilt(game, bytes) {
  const pkg = await readPackage(bytes), art = await checkCharacterArt(pkg.manifest, pkg.files);
  if (art.length) throw new Error(art.join('; '));
  const res = await applyPackages(game, [pkg]);
  if (res.refused.length) throw new Error(res.refused[0][1]);
  const bad = await ownWork(game, pkg.manifest, pkg.files);
  if (bad.length) throw new Error(`Paket berisi data asli game: ${bad.map(b => b.member).join(', ')}`);
  // colours that were really changed, read back from the merged files
  const changed = [], c = pkg.manifest.characters[0], dir = `nativeWii/roster/${pkg.manifest.id}/${c.id}/`;
  for (const [path, data] of res.files) {
    if (path === dir + 'moveset.toml') { const t = parseMoveset(strFromU8(data), c.base); if (!t) throw new Error('moveset.toml: isinya tidak dikenal'); if (!samePlain(t.moves, c.base)) changed.push('moveset.toml'); continue; }
    if (!path.startsWith(dir + 'rom/')) continue;
    const now = Arc.parse(data), was = Arc.parse(await game.read('nativeWii/' + path.slice(dir.length)));
    if (was.members.some(o => !now.get(o.name, o.type))) throw new Error(`${path}: ada isi yang hilang`);
    const entry = pkg.manifest.files.find(f => f.path === path), copied = new Set(((entry && entry.members) || []).filter(o => o.copy).map(o => o.member + ':' + o.type));
    for (const m of now.members) {
      const o = was.get(m.name, m.type);
      if (!o && copied.has(m.key)) { changed.push(`${m.name} ${TYPE_NAMES[m.type] || ''}`.trim()); continue; }      // from the player's own disc
      if (!o && m.type === TYPES.TEX && OWN_PICTURE.test(m.name)) { changed.push(`${m.name} TEX`); continue; }
      if (!o) throw new Error(`${m.name}: tidak ada di file aslinya`);
      if (o.size === m.size && o.data.every((b, i) => b === m.data[i])) continue;
      if (m.type === TYPES.RMD && skeleton(m.data) !== skeleton(o.data)) throw new Error(`${m.name}: rangkanya berubah`);
      if (m.type === TYPES.EFL && !onlyColours(m.data, o.data)) throw new Error(`${m.name}: selain warnanya ada yang berubah`);
      const a = m.type === TYPES.TEX ? parseTex(m.data) : null, b = a && parseTex(o.data);
      if (a && (a.width !== b.width || a.height !== b.height || a.fmt !== b.fmt || a.mips !== b.mips)) throw new Error(`${m.name}: bentuk gambar berubah`);
      changed.push(`${m.name} ${TYPE_NAMES[m.type] || ''}`.trim());
    }
  }
  return { pkg, files: res.files, changed };
}

// ------------------------------------------------------------------------------------------------ the package
/**
 * draft -> {bytes, manifest, info, notes, changed}. `text` draws names (makePictures), `decode` reads the pictures of an own
 * model (readOwn). Throws a plain sentence when the draft has a 'stop'.
 */
export async function buildCharacter(game, d, { text, decode, log = () => {}, random } = {}) {
  const info = await readBase(game, d.base), own = await readOwn(game, d, decode), notes = checkDraft(d, info, own.notes), stop = notes.filter(n => n.level === 'stop');
  if (stop.length) throw Object.assign(new Error(stop.map(n => n.id).join(' ')), { notes });
  giveIds(d, random);
  const ch = newCharacter('cc_' + (d.key || 'x'), d.base), s = strengthOf(info, d);
  Object.assign(ch, { id: d.charId, costume: d.costume, unlock: 'always', group: 'mod', own_names: !!d.ownNames, stats: s.stats, weapon_attack: s.weapon_attack });
  Object.assign(ch.names, { en: d.name.trim(), id: d.name.trim(), ja: d.nameJa.trim() });
  Object.assign(ch.art, makePictures(d, text));
  aliasCharacter(game, ch);
  if (d.fx && anyFx(d.fx)) game.alias(workDir(ch.key) + effectFile(d.base), 'nativeWii/' + effectFile(d.base));
  try {
    const edits = await paintedFiles(game, d, ch, { log, own, tag: (await uiTag(d.modId, d.charId)).slice(0, 6) });
    const parts = await packageParts({ modId: d.modId, characters: [ch], edits, game });
    // the partner and the mixed skills (moves.js); a file with only the partner in it changes nothing else (read in LoadMoveset)
    const moveset = writeMoveset(d.base, d.moves, ALLIES.includes(d.ally) && d.ally !== d.base ? d.ally : -1);
    if (moveset) parts.newFiles.set(`${characterDir(d.modId, d.charId)}/moveset.toml`, strToU8(moveset));
    // players with the Japanese game get the Japanese name in the pictures too
    const ja = d.nameJa.trim(), portrait = `${characterDir(d.modId, d.charId)}/portrait.arc`, langs = {};
    if (ja && ja !== d.name.trim() && parts.newFiles.has(portrait)) langs[portrait] = { ja: selectArcs(await uiTag(d.modId, d.charId), makePictures({ ...d, name: ja }, text))['portrait.arc'] };
    const meta = { id: d.modId, name: d.name.trim(), version: d.version, author: d.author.trim(),
      description: [`Dibuat dengan Utage Mod Studio dari ${BASES[d.base].name}.`, d.source.trim()].filter(Boolean).join('\n'),
      bases: { any: true, tested: [] }, app_min: APP_MIN };
    const pkg = await buildPackage({ meta, edits: parts.edits, game, copies: false, sources: parts.sources, newFiles: parts.newFiles, characters: parts.characters, langs });
    const long = longNames(pkg.manifest)[0];
    if (long) throw new Error(`Kode karakter terlalu panjang: ${long.path.split('/').pop()} (${long.letters} huruf, paling banyak ${NAME_LETTERS}).`);
    const built = await checkBuilt(game, pkg.bytes);
    return { bytes: pkg.bytes, manifest: pkg.manifest, info, notes, changed: built.changed, files: built.files, put: edits.put || null };
  } finally { game.dropAliases(workDir(ch.key)); }
}

// ------------------------------------------------------------------------------------------------ keeping drafts
/** a stored draft of this or an older form -> a whole draft, or null when it can't be read */
export function readDraft(o) {
  if (!o || typeof o !== 'object' || !Number.isInteger(o.v) || o.v > DRAFT_VERSION || !Number.isInteger(o.base) || !BASES[o.base]) return null;
  const d = { ...newDraft(o.key, o.base), ...o };
  const pic = (p, size) => (p && p.rgba && p.w === size[0] && p.h === size[1] && p.rgba.length === p.w * p.h * 4 ? { rgba: new Uint8Array(p.rgba), w: p.w, h: p.h } : null);
  d.art = { cg: pic((o.art || {}).cg, SIZES.cg), face: pic((o.art || {}).face, SIZES.face), kamon: pic((o.art || {}).kamon, SIZES.kamon) };
  d.strength = { ...newDraft('').strength, ...o.strength };
  // kept: the file itself lies apart in the browser (charwiz.js), it is read when the character is opened
  const file = m => (m && ((m.glb && m.glb.length) || m.kept) ? { file: String(m.file || 'model.glb'), bright: !!m.bright, kept: !!m.kept, glb: m.glb ? new Uint8Array(m.glb) : null } : null), w = o.weapon || {}, m = file(o.model);
  d.model = m ? { ...m, mode: o.model.mode === 'add' ? 'add' : 'all' } : null;
  d.weapon = { colour: w.colour || null, own: file(w.own), sheath: !!w.sheath };
  if (!ALLIES.includes(d.ally)) d.ally = -1;
  d.fx = o.fx ? readFx(o.fx) : null;
  d.moves = o.moves && canMix(d.base) ? readMoves(o.moves, d.base) : null;
  return d;
}
