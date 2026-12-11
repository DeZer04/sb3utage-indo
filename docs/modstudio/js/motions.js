// Names for the player motion sets and motions. LMT files carry no names: the set comes from the file name
// (plNNN = battle, _uma = on horseback, ...), a motion is "Gerak #n" with its length and whether it loops,
// and the few whose role is certain get a name.
const SETS = [
  [/^pl\d{3}$/, 'Pertempuran'], [/_uma$/, 'Berkuda'], [/_pl$/, 'Layar karakter'], [/_basara$/, 'Serangan Basara'],
  [/_enemy$/, 'Sebagai musuh'], [/_friend$/, 'Sebagai sekutu'], [/_id$/, 'Adegan khusus'], [/^pldamage/, 'Terkena serangan'],
  [/_b$/, 'Jurus (b)'], [/_bb$/, 'Jurus (bb)'], [/_lb$/, 'Jurus (lb)'], [/_ab$/, 'Jurus (ab)'],
];
// certain names: set -> {index: name}
const KNOWN = { battle: { 0: 'Siaga' } };

export function motionSetLabel(file, pl) {
  const s = SETS.find(([re]) => re.test(file));
  return s ? `${s[1]} · ${file}` : file;
}

/** "Siaga · 80 f · berulang" or "Gerak #12 · 31 f" */
export function motionLabel(file, pl, m) {
  const set = file === pl ? 'battle' : file;
  const name = (KNOWN[set] && KNOWN[set][m.index]) || `Gerak #${m.index}`;
  const loop = m.loop === 0 ? ' · berulang' : m.loop !== 0xFFFFFFFF && m.loop < m.frames ? ` · berulang dari ${m.loop}` : '';
  return `${name} · ${m.frames} f${loop}`;
}
