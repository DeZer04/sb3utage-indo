// The models that only a skill brings: Matsu's animals, Keiji's monkey, Motochika's net. They lie in the skill archives
// (plNNN_ab, _b, _bb, _lb and the three secret arts _zab0.._zab2), and most of them once more, byte for byte the same,
// in plNNN.arc (which the game loads first) and in rom/enemy/mNNN.arc. The list opens the skill archive's; the copies
// follow on export and in "Tes di game" like those of a body (sb3umod.js), and in the open mod (follow() below).
import { ROSTER_DIR } from './sb3umod.js';
import { TYPES } from './arc.js';
import { equalBytes } from './bin.js';
import { parseRmd } from './rmd.js';

export const SKILL_TITLE = 'Model jurus (binatang, benda)';
const PACKS = ['_zab0', '_zab1', '_zab2', '_ab', '_b', '_bb', '_lb'];
const short = n => n.split('\\').pop();

/** what they are, named after a look at each one (the wolf stands among the weapons, where it always was) */
const NAMES = {
  wp003_07: 'Tombak bor', wp006_13: 'Monyet', wp006_14: 'Cawan merah', wp009_07: 'Jaring', wp009_08: 'Jaring berduri', wp014_09: 'Drone kecil',
  wp017_19: 'Dango hijau', wp017_20: 'Dango putih', wp017_21: 'Dango merah muda', wp017_22: 'Perahu kayu',
  wp024_07: 'Beruang', wp024_08: 'Serigala', wp024_09: 'Elang', wp024_10: 'Babi hutan', wp024_11: 'Anak babi hutan', wp024_12: 'Tikus tanah berhelm', wp024_13: 'Tikus tanah', wp024_14: 'Tikus tanah berpita',
  wp025_07: 'Elang', wp026_09: 'Pilar es', wp029_08: 'Boneka mekanik',
};
export const skillName = rmd => NAMES[short(rmd)] || '';

/** the skill archives of a character, in the order of the list */
export const skillPaths = pl => PACKS.map(x => `nativeWii/rom/player/${pl}/${pl}${x}.arc`);

/** rows: Map(path -> [[name, type]]); taken: names the list offers already. [[path, name]], each model once, only the character's own */
export function skillModels(pl, rows, taken) {
  const seen = new Set(taken), out = [];
  for (const p of skillPaths(pl)) for (const [name, type] of rows.get(p) || []) {
    if (type !== TYPES.RMD || seen.has(name) || !short(name).startsWith('wp' + pl.slice(2) + '_')) continue;
    seen.add(name); out.push([p, name]);
  }
  return out;
}

/**
 * The motions of a skill model lie beside it: motion\plNNN\wpNNN_KK or wpNNN_KK_<archive>. The piglet has none of its own
 * and the boar's skeleton: it moves with the boar's. Never the character's own motions, which would tear it apart.
 */
export function skillMotions(arc, rmd) {
  const own = short(rmd), of = n => arc.members.filter(m => m.type === TYPES.LMT && new RegExp(`^${n}(_[a-z]+\\d*)?$`).test(short(m.name)));
  const found = of(own);
  return found.length || own !== 'wp024_11' ? found : of('wp024_10');
}

/** whose file it is: '' for the game's own, mod and character for an extra character's (nativeWii/roster/) */
export const ownerOf = p => (p.startsWith(ROSTER_DIR) ? p.split('/').slice(2, 4).join('/') : '');

/**
 * A change in one file of the mod, carried to its other files that held the very same thing until now: without this, an
 * opened package keeps the old model in the copies (the character as an opponent, plNNN.arc). A copy the modder changed on
 * its own stays, and an extra character's files (nativeWii/roster/) stay apart from its base's and from another one's. was: the archive before the change (history.js cloneArc). Only models, pictures and palettes. Returns the paths it wrote.
 */
export function follow(S, path, was, note) {
  const now = S.edits.get(path), done = new Set(), kinds = [TYPES.RMD, TYPES.TEX, TYPES.PLT];
  if (!now || !was) return done;
  const changed = [], added = [];
  for (const m of now.members) {
    if (!kinds.includes(m.type)) continue;
    const w = was.get(m.name, m.type);
    if (!w) added.push(m); else if (!equalBytes(w.data, m.data)) changed.push([m, w]);
  }
  for (const [other, arc] of S.edits) {
    if (other === path || ownerOf(other) !== ownerOf(path)) continue;
    let models = false;
    const n = S.notes.get(other) || new Map();
    for (const [m, w] of changed) {
      const x = arc.get(m.name, m.type);
      if (!x || !equalBytes(x.data, w.data)) continue;
      x.setData(m.data);
      n.set(m.name + ':' + m.type, note); done.add(other);
      if (m.type === TYPES.RMD) models = true;
    }
    if (models) for (const m of added) {                 // pictures that came with the model
      if (arc.get(m.name, m.type)) continue;
      const i = now.members.indexOf(m), at = i > 0 ? arc.find(now.members[i - 1].name, now.members[i - 1].type) : -1;
      arc.members.splice(at >= 0 ? at + 1 : arc.members.length, 0, Object.assign(Object.create(Object.getPrototypeOf(m)), m));
      n.set(m.name + ':' + m.type, note);
    }
    if (done.has(other)) S.notes.set(other, n);
  }
  return done;
}

/**
 * Models that the game holds once more for the character as an opponent or in a cutscene, and of which the mod carries another version there than
 * the one that is played. follow() leaves such a copy alone (it may be on purpose), and so it stays behind for good in a package
 * that had two versions once. m: the manifest. [{ member, from: the played one's file, to: [files with another version] }]
 */
export function oldCopies(m) {
  const at = new Map();
  for (const f of m.files) if (f.kind === 'arc' && !f.from && !ownerOf(f.path)) for (const o of f.members || []) {
    if (o.type !== '58a15856' || o.op !== 'patch') continue;
    const k = o.member + '|' + o.src_sha1;
    if (!at.has(k)) at.set(k, []);
    at.get(k).push([f.path, o.dst_sha1]);
  }
  const out = [];
  for (const [k, l] of at) {
    const mine = l.filter(([p]) => /\/rom\/player\//.test(p));
    if (new Set(mine.map(x => x[1])).size !== 1) continue;                     // none, or a version for each costume: nobody can say which
    const to = l.filter(([p, h]) => /\/rom\/(enemy|demo)\//.test(p) && h !== mine[0][1]).map(x => x[0]);
    if (to.length) out.push({ member: k.split('|')[0], from: (mine.find(([p]) => /_model\.arc$/.test(p)) || mine[0])[0], to });
  }
  return out;
}

/** the played model of `c` (oldCopies) into its other files, with every picture and palette it uses; pictures the mod had added there for the old one go */
export function matchCopies(S, c, m) {
  const src = S.edits.get(c.from), model = src && src.get(c.member, TYPES.RMD), done = [];
  if (!model) return done;
  const uses = a => new Set(a.members.filter(x => x.type === TYPES.RMD).flatMap(x => parseRmd(x.data).wrapper.texPaths)), mine = new Set(parseRmd(model.data).wrapper.texPaths);
  const copy = x => Object.assign(Object.create(Object.getPrototypeOf(x)), x);
  for (const p of c.to) {
    const a = S.edits.get(p), old = a && a.get(c.member, TYPES.RMD);
    if (!old) continue;
    const before = uses(a), n = S.notes.get(p) || new Map(), note = 'disamakan dengan yang dimainkan';
    old.setData(model.data); n.set(c.member + ':' + TYPES.RMD, note);
    for (const x of src.members) {
      if (![TYPES.TEX, TYPES.PLT].includes(x.type) || !mine.has(x.name)) continue;
      const y = a.get(x.name, x.type);
      if (y && equalBytes(y.data, x.data)) continue;
      if (y) y.setData(x.data);
      else { let i = -1; a.members.forEach((q, k) => { if (q.type === TYPES.TEX) i = k; }); a.members.splice(i + 1, 0, copy(x)); }
      n.set(x.name + ':' + x.type, note);
    }
    const now = uses(a), added = new Set(((m.files.find(f => f.path === p) || {}).members || []).filter(o => o.op === 'add').map(o => o.member));
    a.members = a.members.filter(x => !(added.has(x.name) && before.has(x.name) && !now.has(x.name)));
    S.notes.set(p, n); done.push(p);
  }
  return done;
}
