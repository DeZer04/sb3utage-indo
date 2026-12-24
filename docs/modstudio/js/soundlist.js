// Where the game keeps its streamed sounds and what they are, in words a modder knows. Three kinds:
//   voice  sound/stream/voice/<group>/data   3hNNN = the lines of character plNNN (Otomo Sorin, pl029, speaks from 3h041),
//          3sNNN = his extra lines, otomo/3hNNN_004* = as a partner, tenka/3hNNN_ten_* = in Tenka mode
//   music  sound/stream/bgm/data   ·   event  sound/stream/event/data (one mixed track per cutscene)
// The numbers of voice lines mean the same for every character: found by looking which ARCs name them.
export const SOUND = 'nativeWii/sound/stream/';
export const isSoundPath = p => /^nativeWii\/sound\/.+\.dspw$/i.test(p);
export const MUSIC_DIR = SOUND + 'bgm/data', EVENT_DIR = SOUND + 'event/data';
const leafOf = p => p.split('/').pop().replace(/\.dspw$/i, '');
export const kindOf = p => (p.startsWith(MUSIC_DIR + '/') ? 'music' : p.startsWith(EVENT_DIR + '/') ? 'event' : p.startsWith(SOUND + 'voice/') ? 'voice' : 'other');
/** the tables of the songs: these ARCs name every song that can play */
export const MUSIC_TABLES = ['nativeWii/rom/jpn/basara.arc', 'nativeWii/rom/jpn/gallery/music.arc'];

const mainGroup = pl => '3h' + (pl === 'pl029' ? '041' : pl.slice(2));
/** the folders that hold a character's voice: [{dir, take: name => bool}] */
export function voiceDirs(pl) {
  const g = mainGroup(pl), v = SOUND + 'voice/';
  return [{ dir: `${v}${g}/data`, take: () => true }, { dir: `${v}3s${pl.slice(2)}/data`, take: () => true },
    { dir: v + 'otomo/data', take: n => n.startsWith(g + '_') }, { dir: v + 'tenka/data', take: n => n.startsWith(g + '_') }];
}
/** the character a voice file belongs to ('pl001'), or null (soldiers, narrator, officers of the enemy) */
export function voiceOwner(path) {
  const m = /^3([hs])(\d{3})(?:_|$)/.exec(leafOf(path)), n = m && (m[1] === 'h' && m[2] === '041' ? 29 : +m[2]);
  return !m || n > 29 || (m[1] === 'h' && m[2] === '029') ? null : 'pl' + String(n).padStart(3, '0');
}

export const VOICE_GROUPS = ['Pertarungan', 'Pilih karakter', 'Mode Tenka', 'Jadi rekan', 'Percakapan', 'Cerita tambahan', 'Mungkin tidak dipakai game'];
export const MUSIC_GROUPS = ['Tema karakter', 'Menu', 'Stage', 'Lagu tema', 'Cutscene', 'Lainnya'];
export const EVENT_GROUPS = ['Cerita karakter', 'Misi cerita', 'Pertemuan', 'Adegan di stage', 'Lainnya'];

// voice files that no table of the game names (868 of 12,408), so nothing seems to play them
const UNLISTED = {
  '3h000': '000 004 005 008 010 011 012 013 055 058 059 060 062 074 080 083 095 101 102 103 122 123 141 142 143 144 146 287 288 291 292 293 331 541g 556g 558g 635g 761g',
  '3h001': '000_ed 004 005 008 010 011 012 013 022 050 058 060 061 071 074 080 082 083 101 103 291 292 293 297 310 541g 558g',
  '3h002': '000 005 008 010 011 012 013 020_ed_up 058 070 074 075 080 261 292 316 338 613g 614g 615g 684g 685g',
  '3h003': '000 004 005 010 011 012 013 020 050 051 056 080 101 103 122 125 126 147 150g 151g 331 334 340 352 556g',
  '3h004': '000 004 005 008 010 011 012 013 053 054 057 058 070 074 080 083 091 093 101 102 103 122 123 125 143 152g 556g 737g',
  '3h005': '000 004 005 010 011 012 013 020 052 058 059 071 092 102 124 143 338 556g 558g',
  '3h006': '000 004 005 008 010 011 012 013 020 058 059 060 061 074 075 080 083 091 101 102 103 122 123 124 143 144 146 234 281 287 291 292 293 299 300 301 305 309 310 316 317 318 325 326',
  '3h007': '000 004 005 008 010 011 012 013 020 050 058 059 060 062 070 074 076 082 102 142 260 556g 558g',
  '3h008': '074 075 080 119 570g',
  '3h009': '000 004 005 008 010 011 012_ed 013_ed 020 053 054 059 060 061 062 071 074 103 144 158g 260 611g',
  '3h010': '000 004 005 010 011 012 013 092 093 103 261 300 301 333 342 344 349 613g 614g 733g',
  '3h011': '000 004 005 008 010 011 012 013 071 080 082 103 122 124 126 143 261 337',
  '3h012': '000_ed 004_ed 005_ed 008_ed 010_ed 011_ed 012_ed 013_ed 074_ed 080_ed 337_ed 344_ed 345_ed',
  '3h013': '000 004 005 008 010_ed 011 012_ed 013 018 074 080 082 102_ed 144 260 556g 558g',
  '3h014': '000 004 005 010 011 012 013 074 119 124 126 127 151g 570g',
  '3h015': '000 004 005 008 010 011 012_v1 013 050 058 074 082 261',
  '3h016': '004 010 011 050 052 057g 059 070g 074g 080g 101 103 142 143 144 154g 233 242 254_ed 261 299 300 301 349_ed 354_ed 536g',
  '3h017': '004 008g 010 011 020 050 060 070g 072g 080g 082g 099 103 156g 287 292 293 356',
  '3h018': '004 008g 010 011 058 060 070g 077g 080g 082g 100 102 103 141 144 232 260',
  '3h019': '008g 010 011 050 051 052 059 060_ed 074g 080g 082g 091 102_ed 103 245 260 287 290 292 293_ed 338_ed 339 =VC10_008_ed',
  '3h020': '004 008g 058 060 070g 072g 080g 260 315 316 317 321 323 325 326 327 335_ed 355 613g 614g',
  '3h021': '004 008g 050 070g 074g 083g 097 101 103 313 314 324 325 334 339 801g',
  '3h022': '004 008g 010 011 020 058 062 074g 078g 101 102 103 144 291 299 300 301 308 309 310 318 336 556g 802g',
  '3h023': '004 008g 010 011 020 052 053 054 060 070g 074g 101 103 143 144 294 299 300',
  '3h024': '004 008g 050 051 057g 059 070g 074g 080g 082g 101 102 103 142 143 144 291 292 293 310 317 318 334 335_v1 =VC14_008_chohatsu',
  '3h025': '004 008g 053 058 059 074g 080g 082g 095 101 102 103 142 143 144 291 292 293 350 613g 614g',
  '3h026': '004 008g 055 058 059 060 062 070g 072g 074g 080g 096 100 142 143 144 301 334',
  '3h027': '008g 058g 059g 070g 082g 260g 802g',
  '3h028': '008g 059g 060g 074g 080g 260g 501g',
  '3h037': '004',
  '3h038': '004 233 334',
  '3h039': '004',
  '3h040': '004',
  '3h041': '004 038 058g 059g 060g 070g 082g 129g 130g 501ag 556g 558g',
  '3h042': '004',
  '3h043': '004 800_1g 800_2g 800_3g 800g 801_1g 801g',
  '3h044': '500g 501g 502g 506g 507g 508g 525g 526g 527g 528g 529g 530g 531g 532g 533g 534g 535g 536g 537g 538g 539g 540g 541g 542g 543g 544g 547_vg 548_vg 549_vg',
  '3h050': '051 059 061 063 066_up 067 069 084 117_up 162_up 169 174 203 205 339 340 350 352 357_up 358 362_up 365 366_up 378_up 379 382_up 393 396 408 409 410 414 418 420 421 430 434 435 436 442 825g 840g 877g 878g 879g',
  '3h051': '036 038 042 048 087 095_up 098_up 109_up 137 138 357 359 364 367 368_up 814g 840g 844g 849g 850g',
  '3h052': '040 041 142_up 143 333 370_v1 371_v1 372_v1 373_v1 376 377 378 379 380 381 388 389 390 391 394 395 396 397 398 399 400 848g =3n052_852g =3n052_853g =3n052_854g =3n052_855g',
  '3h053': '041 080_up 095 096 100 101 102 107 341 342 873g 874g 892g 902g 903g 904g 905g 906g 907g 908g 909g 910g 911g 912g 916g 917g 918g 919g 920g 921g 922g 923g 924g 925g 926g 927g 931g 932g 933g 934g 935g 936g 937g 938g',
  '3h054': '004 056 060 103 122 123 126 128_up 138 330 837g',
  '3h055': '004_up 101 103 123 124 126 137 138',
  '3h056': '004_up 062_up 101_up 122_up 123_up 126_up',
  '3h057': '004 126',
  '3h058': '004 101 869g 874g',
  '3s000': '014 275 421',
  '3s001': '048',
  '3s002': '343 346',
  '3s003': '035 051 052 297 370',
  '3s004': '256 276_v1',
  '3s005': '053 236 470',
  '3s006': '013 014 022 027 129 551',
  '3s007': '189 385_ed 421',
  '3s009': '136 137 178 413',
  '3s010': '095 125',
  '3s012': '188_ed 197_ed',
  '3s013': '008',
  '3s014': '191',
  '3s015': '009',
  '3s022': '009g 011g 165g',
  '3s023': '005g 006g 007g 008g 009g 010g 011g 012g',
  '3s028': '001g 104g 106g 108g 110g 169g 208g',
};
const unlisted = new Map();
const isUnlisted = (folder, leaf) => {
  if (!unlisted.has(folder)) unlisted.set(folder, new Set((UNLISTED[folder] || '').split(' ').filter(Boolean).map(s => (s[0] === '=' ? s.slice(1) : `${folder}_${s}`))));
  return unlisted.get(folder).has(leaf);
};

function voiceName(path) {
  const leaf = leafOf(path), folder = path.split('/').slice(-3)[0], m = /^3([hs])\d{3}_(\d{3})(.*)$/.exec(leaf), n = m ? +m[2] : -1;
  const more = m && m[3] && m[3] !== 'g' ? ' ' + m[3].replace(/^_/, '').replace(/_/g, ' ') : '';
  let group, word;
  if (folder === 'otomo') { group = word = 'Jadi rekan'; }
  else if (folder === 'tenka' || (n >= 600 && n <= 699 && m[1] === 'h')) { group = word = 'Mode Tenka'; }
  else if (m && m[1] === 's') { group = 'Cerita tambahan'; word = 'Cerita'; }
  else if ((n >= 1 && n <= 3) || n === 10 || n === 11 || n === 20 || n === 23 || (n >= 400 && n <= 403) || (n >= 510 && n <= 513) || n === 520) { group = word = 'Pertarungan'; }
  else if (n >= 500 && n <= 509) { group = word = 'Pilih karakter'; }           // jpn/title.arc: said when the character is picked
  else { group = word = 'Percakapan'; }
  if (isUnlisted(folder, leaf)) group = 'Mungkin tidak dipakai game';
  return { title: m ? `${word} ${m[2]}${more}` : leaf.replace(/^\w+?_(ten)_/, '').replace(/_/g, ' '), group };
}

const PLACE = {
  bs100: 'Nanbu', bs101: 'Utsunomiya', bs102: 'Amago', bs103: 'Otomo Sorin', bs104: 'Anegakoji', bs200: 'Juutekki', bs201: 'Trio Miyoshi', bs202: 'Souku', bs203: 'Babak final',
  etc005: 'Game over', etc006: 'Menang', id000: 'Layar judul dan menu', id001: 'Mode Tenka', id002: 'Yuugi', id003: 'Kessen', id004: 'Stage selesai', id005: 'Briefing 1', id006: 'Briefing 2', id007: 'Briefing 3', id008: 'Briefing 4',
  id009: 'Dream Chance', id010: 'Dream Chance 2', id014: 'Hasil pertarungan',
  st000: 'Kubota', st001: 'Date', st002: 'Kawanakajima', st003: 'Kastil Odawara', st004: 'Kastil Ueda', st005: 'Mikatagahara', st006: 'Osaka musim dingin', st007: 'Desa Saika', st008: 'Itsukushima', st009: 'Nakatomigawa',
  st010: 'Ishigakibaru', st011: 'Mimikawa', st012: 'Kastil Noshima', st013: 'Kanegasaki', st014: 'Honnoji', st015: 'Tedorigawa', st016: 'Ujo', st017: 'Hetsugigawa', st018: 'Kastil Hasedo', st019: 'Osorezan', st021: 'Kastil Kaerikumo',
  st023: 'Garis pertahanan', st024: 'Sekigahara', st030: 'Sekigahara 2', st031: 'Osaka musim panas', st033: 'Osaka musim dingin A', st035: 'Matsunaga', st039: 'Setouchi', st040: 'Souku', st041: 'Yamazaki', st042: 'Kyoto', st043: 'Oshu',
  st044: 'Osaka', st045: 'Takeda', st199: 'Kouro',
};
function musicName(path, charName) {
  const leaf = leafOf(path).replace(/^bgm_/, ''), [code, ...rest] = leaf.split('_'), n = +code.slice(2);
  if (/^theme/.test(leaf)) return { title: 'Lagu tema ' + rest.join(' ').toUpperCase(), group: 'Lagu tema' };
  if (/^ev/.test(leaf)) return { title: 'Musik cutscene ' + leaf, group: 'Cutscene' };
  if (/^bs0/.test(code)) return { title: charName('pl' + code.slice(2)) + (rest.includes('short') ? ' (pendek)' : ''), group: 'Tema karakter' };
  if (/^bs/.test(code)) return { title: PLACE[code] || leaf, group: 'Tema karakter' };
  if (leaf === 'id010_naoejyou') return { title: 'Kastil Naoe', group: 'Menu' };
  if (/^id/.test(code)) return { title: PLACE[code] || leaf, group: 'Menu' };
  if (/^st/.test(code)) return { title: PLACE[code] || (n > 99 && PLACE['st0' + code.slice(3)] ? PLACE['st0' + code.slice(3)] + ' (versi lain)' : leaf), group: 'Stage' };
  return { title: PLACE[code] || leaf, group: 'Lainnya' };
}
function eventName(path, charName) {
  const leaf = leafOf(path), m = /^(ev[a-z]|cd)(\d{3})_?(.*)$/.exec(leaf);
  if (!m) return { title: leaf, group: 'Lainnya' };
  const part = m[3].replace(/_/g, ' ');
  if (m[1] === 'evp') return { title: +m[2] < 30 ? `Cerita ${charName('pl' + m[2])} ${part}` : `Cerita ${m[2]} ${part}`, group: 'Cerita karakter', pl: +m[2] < 30 ? 'pl' + m[2] : null };
  if (m[1] === 'evm') return { title: `Misi ${m[2]} adegan ${part}`, group: 'Misi cerita' };
  if (m[1] === 'evs') return { title: `Pertemuan ${m[2]} ${part}`, group: 'Pertemuan' };
  if (m[1] === 'cd') return { title: `Adegan stage ${m[2]} ${part}`, group: 'Adegan di stage' };
  return { title: leaf, group: 'Lainnya' };
}
/** {title, group, kind, file, owner|null}: a sound in words. charName('pl001') gives a character's name */
export function nameSound(path, charName = pl => pl) {
  const kind = kindOf(path), file = leafOf(path), owner = kind === 'voice' ? voiceOwner(path) : null;
  const n = kind === 'music' ? musicName(path, charName) : kind === 'event' ? eventName(path, charName) : kind === 'voice' ? voiceName(path) : { title: file, group: 'Lainnya' };
  return { pl: null, ...n, kind, file, owner };
}
/** the same in one line, for the list of changes: "Suara Sanada Yukimura: Pertarungan 001" */
export function soundLine(path, charName) {
  const n = nameSound(path, charName);
  return n.kind === 'music' ? 'Musik: ' + n.title : n.kind === 'event' ? 'Cutscene: ' + n.title : n.owner ? `Suara ${charName(n.owner)}: ${n.title}` : 'Suara: ' + n.file;
}
