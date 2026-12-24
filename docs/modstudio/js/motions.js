// Names for the player motion sets and motions. LMT files carry no names: the set comes from the file name
// (plNNN = battle, _uma = on horseback, ...). In the battle set the slot numbers mean the same thing for all 30
// characters (measured over the whole disc: length, travel, hip height, pose at start and end), so the common ones get a
// name; the rest stay "Gerak #n" / "Serangan #n" with their length and whether they loop.
const SETS = [
  [/^pl\d{3}$/, 'Pertempuran'], [/_uma$/, 'Berkuda'], [/_pl$/, 'Layar karakter'], [/_basara$/, 'Serangan Basara'],
  [/_enemy$/, 'Sebagai musuh'], [/_friend$/, 'Sebagai sekutu'], [/_id$/, 'Adegan khusus'], [/^pldamage/, 'Terkena serangan'],
  [/_b$/, 'Jurus (b)'], [/_bb$/, 'Jurus (bb)'], [/_lb$/, 'Jurus (lb)'], [/_ab$/, 'Jurus (ab)'],
];
// certain names: set -> {index: name}
const KNOWN = { battle: {
  0: 'Siaga', 5: 'Lari', 6: 'Lari cepat', 7: 'Berhenti lari', 10: 'Lompat', 11: 'Di udara', 12: 'Mendarat', 13: 'Di udara (jatuh)',
  15: 'Tangkis', 16: 'Tangkis: kena serangan', 17: 'Tangkis: terdorong', 18: 'Tangkis: selesai',
  19: 'Langkah maju', 20: 'Langkah mundur', 21: 'Langkah ke kanan', 22: 'Langkah ke kiri',
  30: 'Kena pukul 1', 31: 'Kena pukul 2', 32: 'Jatuh telentang', 33: 'Terbaring telentang', 34: 'Bangun dari telentang',
  35: 'Roboh tengkurap', 36: 'Terbaring tengkurap', 37: 'Bangun dari tengkurap', 38: 'Berlutut', 39: 'Bangun dari berlutut', 40: 'Salto pulih di udara',
  50: 'Kalah', 51: 'Ejekan', 80: 'Adu senjata', 81: 'Adu senjata 2', 82: 'Adu senjata: selesai',
  100: 'Kombo 1', 101: 'Kombo 2', 102: 'Kombo 3', 103: 'Kombo 4', 104: 'Kombo 5', 105: 'Kombo 6', 106: 'Kombo 7', 107: 'Kombo 8',
  130: 'Serangan udara 1', 131: 'Serangan udara 2', 132: 'Serangan udara 3',
  140: 'Serangan turun: mulai', 141: 'Serangan turun: jatuh', 142: 'Serangan turun: mendarat',
} };
const GROUPS = [
  ['Gerak dasar', i => i < 15 || i === 51], ['Bertahan dan menghindar', i => i < 30], ['Terkena serangan', i => i <= 50],
  ['Serangan', i => i >= 100 && i < 200], ['Lainnya', () => true],
];
/** sets of battle slots that are replaced together */
export const PACKS = [
  ['idle', 'Siaga', [0]], ['run', 'Lari (3 gerak)', [5, 6, 7]], ['jump', 'Lompat (4 gerak)', [10, 11, 12, 13]],
  ['guard', 'Tangkis (4 gerak)', [15, 16, 17, 18]], ['step', 'Langkah menghindar (4 gerak)', [19, 20, 21, 22]], ['taunt', 'Ejekan', [51]],
  ['base', 'Semua gerak dasar (17 gerak)', [0, 5, 6, 7, 10, 11, 12, 13, 15, 16, 17, 18, 19, 20, 21, 22, 51]],
  ['combo', 'Kombo (8 gerak)', [100, 101, 102, 103, 104, 105, 106, 107]],
];
/** the slots people look for first, as buttons */
export const QUICK = [0, 5, 6, 7, 10, 12, 15, 19, 51, 100];

export const isBattle = (file, pl) => file === pl;
export function motionSetLabel(file, pl) {
  const s = SETS.find(([re]) => re.test(file));
  return s ? `${s[1]} · ${file}` : file;
}
/** "Siaga", "Serangan #110" or "Gerak #64" */
export function motionName(file, pl, index) {
  if (!isBattle(file, pl)) return `Gerak #${index}`;
  return KNOWN.battle[index] || (index >= 100 && index < 200 ? `Serangan #${index}` : `Gerak #${index}`);
}
/** the name with the slot number when it has a name of its own: "Lari (#5)" */
export function motionTitle(file, pl, index) {
  const n = motionName(file, pl, index);
  return n.includes('#') ? n : `${n} (#${index})`;
}
/** the heading a motion stands under in lists */
export function motionGroup(file, pl, index) {
  return isBattle(file, pl) ? GROUPS.find(([, f]) => f(index))[0] : null;
}
/** "Siaga (#0) · 80 f · berulang" or "Gerak #12 · 31 f" */
export function motionLabel(file, pl, m) {
  const loop = m.loop === 0 ? ' · berulang' : m.loop !== 0xFFFFFFFF && m.loop < m.frames ? ` · berulang dari ${m.loop}` : '';
  return `${motionTitle(file, pl, m.index)} · ${m.frames} f${loop}`;
}
/** <optgroup>s of one set: the battle set by kind of motion, the others under their own name. row(m) = value */
export function motionOptions(file, pl, motions, value, esc) {
  const by = new Map(), set = motionSetLabel(file, pl);
  for (const m of motions) {
    const g = motionGroup(file, pl, m.index), k = g || set;
    if (!by.has(k)) by.set(k, []);
    by.get(k).push(`<option value="${value(m)}">${esc(motionLabel(file, pl, m))}</option>`);
  }
  const order = [...by.keys()].sort((a, b) => GROUPS.findIndex(([n]) => n === a) - GROUPS.findIndex(([n]) => n === b));
  return order.map(k => `<optgroup label="${esc(k)}">${by.get(k).join('')}</optgroup>`).join('');
}
