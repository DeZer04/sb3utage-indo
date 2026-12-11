// Compares disc_host_test's listing of an image with Dolphin's "Extract Entire Disc" folder (DATA with sys/ and
// files/): every file of the partition must be there with the same size, and every hashed file must have the same
// SHA-256; the folder must hold no file the image lacks.
//   node compare_extracted.mjs <list.tsv> <extracted DATA folder>
import { readFileSync, readdirSync, statSync, createReadStream } from 'node:fs';
import { createHash } from 'node:crypto';
import path from 'node:path';

const [listFile, data] = process.argv.slice(2);
const lines = readFileSync(listFile, 'utf8').split(/\r?\n/).filter(Boolean);
const meta = Object.fromEntries(lines.filter(l => l.startsWith('#')).map(l => l.slice(1).split('\t')));
const rows = lines.filter(l => !l.startsWith('#')).map(l => { const [p, size, sha] = l.split('\t'); return { p, size: +size, sha }; });
const sha256 = f => new Promise((res, rej) => { const h = createHash('sha256'); createReadStream(f).on('data', d => h.update(d)).on('end', () => res(h.digest('hex'))).on('error', rej); });
let fails = 0, hashed = 0, bytes = 0;
const fail = m => { fails++; if (fails <= 30) console.log('FAIL', m); };
for (const r of rows) {
  const f = path.join(data, ...r.p.split('/'));
  let st;
  try { st = statSync(f); } catch { fail(`${r.p}: not in the folder`); continue; }
  if (st.size !== r.size) { fail(`${r.p}: size ${r.size} in the image, ${st.size} in the folder`); continue; }
  if (r.sha !== '-') { hashed++; bytes += r.size; const h = await sha256(f); if (h !== r.sha) fail(`${r.p}: sha256 differs`); }
}
const inImage = new Set(rows.map(r => r.p));
const walk = (dir, pre) => { for (const e of readdirSync(dir, { withFileTypes: true })) { const p = pre + e.name; if (e.isDirectory()) walk(path.join(dir, e.name), p + '/'); else if (!inImage.has(p)) fail(`${p}: in the folder, not in the image`); } };
walk(path.join(data, 'files'), 'files/');
walk(path.join(data, 'sys'), 'sys/');
console.log(`${meta.id} rev ${meta.rev} tmd ${meta.tmd} (${meta.format}): ${rows.length} files listed, ${hashed} hashed (${(bytes / 1048576).toFixed(0)} MiB); ${fails ? fails + ' FAILED' : 'all identical'}`);
process.exit(fails ? 1 : 0);
