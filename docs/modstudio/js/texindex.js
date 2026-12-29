// Every texture of the disc, from the ARC entry tables only (no member is read): an index of TEX members (+ whether a
// PLT of the same name is there), cached in IndexedDB per disc (TMD hash) so the second visit is instant.
//   index = { arcs: [path], rows: Uint32Array [arc, name id, size, flags] x n, names: [member name] }
const DB = 'sb3u-modstudio', STORE = 'texindex', VERSION = 1;
const TEX = 0x241f5deb, PLT = 0x619cf7e7;

function idb() {
  return new Promise((res, rej) => {
    let r;
    try { r = indexedDB.open(DB, VERSION); } catch (e) { rej(e); return; }
    r.onupgradeneeded = () => r.result.createObjectStore(STORE);
    r.onsuccess = () => res(r.result);
    r.onerror = () => rej(r.error);
  });
}
async function cacheGet(key) {
  try {
    const db = await idb();
    return await new Promise(res => { const q = db.transaction(STORE).objectStore(STORE).get(key); q.onsuccess = () => res(q.result || null); q.onerror = () => res(null); });
  } catch { return null; }
}
async function cachePut(key, val) {
  try {
    const db = await idb();
    await new Promise(res => { const t = db.transaction(STORE, 'readwrite'); t.objectStore(STORE).put(val, key); t.oncomplete = res; t.onerror = res; });
  } catch { /* private mode: no cache */ }
}

export function indexKey(game) {
  const n = game.sizes.size;
  return game.disc && game.disc.tmd ? `v1:${game.disc.tmd}` : `v1:${game.kind}:${game.label}:${n}`;
}

/** {arcs, names, rows, count} built from the ARC tables; onProgress(done, total) */
export async function buildIndex(game, onProgress, { useCache = true } = {}) {
  const key = indexKey(game);
  if (useCache) {
    const c = await cacheGet(key);
    if (c && c.rows) return { ...c, rows: new Uint32Array(c.rows), cached: true };
  }
  const paths = [...game.sizes.keys()].filter(p => p.endsWith('.arc') && !/^nativeWii\/(sound|movie)\//.test(p)).sort();
  const tables = await game.heads(paths, onProgress);
  const arcs = [], names = [], nameId = new Map(), rows = [];
  for (const p of paths) {
    const t = tables[p];
    if (!t) continue;
    const plts = new Set(t.filter(([, ty]) => ty === PLT).map(([n]) => n));
    let ai = -1;
    for (const [n, ty, size] of t) {
      if (ty !== TEX) continue;
      if (ai < 0) { ai = arcs.length; arcs.push(p); }
      let ni = nameId.get(n);
      if (ni === undefined) { ni = names.length; names.push(n); nameId.set(n, ni); }
      rows.push(ai, ni, size, plts.has(n) ? 1 : 0);
    }
  }
  const out = { arcs, names, rows: Uint32Array.from(rows), count: rows.length / 4 };
  await cachePut(key, { arcs, names, rows: out.rows.buffer.slice(0), count: out.count });
  return out;
}

/** the textures of the files a skin kit added to the game, behind the disc's own (never cached) */
export async function withAdded(index, game) {
  const paths = [...game.added.keys()].sort(), tables = await game.heads(paths);
  if (!paths.length) return index;
  const arcs = [...index.arcs], names = [...index.names], rows = [];
  for (const p of paths) {
    const ai = arcs.push(p) - 1, plts = new Set(tables[p].filter(([, ty]) => ty === PLT).map(([n]) => n));
    for (const [n, ty, size] of tables[p]) if (ty === TEX) rows.push(ai, names.push(n) - 1, size, plts.has(n) ? 1 : 0);
  }
  const all = new Uint32Array(index.rows.length + rows.length);
  all.set(index.rows); all.set(rows, index.rows.length);
  return { ...index, arcs, names, rows: all, count: all.length / 4 };
}

/** top folder of a disc path for browsing: rom/jpn, rom/stage, ..., rom (files right in rom/) */
export function folderOf(path) {
  const p = path.split('/');
  if (p[1] === 'rom') return p.length > 3 ? 'rom/' + p[2] : 'rom';
  if (p[1] === 'roster') return p.slice(1, 4).join('/');               // roster/<mod>/<character>
  return p[1] || path;
}

// ------------------------------------------------------------------------------------------------ categories
// What a texture is, from its resource path (the member name the game loads it by), not from the ARC it sits in:
// the same flag or face picture is copied into many ARCs. Checked in order; the first that matches wins.
// (member names use backslashes; the patterns below run on the name with '/' instead)
const RULES = [
  ['karakter', 'Karakter & senjata', /^model\/game\/(pl\d|wp\d)/i],
  ['prajurit', 'Prajurit & senjata musuh', /^model\/game\/(army|we\d|em\d)/i],
  ['objek', 'Objek, item & kuda', /^model\/game\//i],
  ['lambang', 'Lambang & bendera', /\/kamon\/|^stage\/common\/flag\//i],
  ['stage', 'Stage, peta & latar menu', /^stage\//i],
  ['efek', 'Efek', /^effect\//i],
  ['dialog', 'Teks cerita & dialog', /^msg\//i],
  ['cutscene', 'Teks cutscene', /^id\/texture\/jpn\/(evp|evm|evt|evi|cd)(\/|\d)/i],
  ['huruf', 'Huruf & nama (cp_)', /^id\/texture\/jpn\/cp_/i],
  ['menu', 'Menu & antarmuka', /^id\//i],
  ['lain', 'Lainnya', /./],
];
export const CATEGORIES = RULES.map(([k, label, re]) => [k, label, n => re.test(n.split(String.fromCharCode(92)).join('/'))]);
export function categoryOf(name) { return CATEGORIES.find(c => c[2](name))[0]; }
/** a finer group inside the category: the folder the texture lives in (kamon, cockpit, army000_date, st012 ...) */
export function groupOf(name) {
  const p = name.split(String.fromCharCode(92));
  if (p[0] === 'msg' && p.length > 1) return p[1].replace(/_\d+$/, '');
  return p.length > 1 ? p[p.length - 2] : p[0];
}
