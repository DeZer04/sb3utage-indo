// The HD texture pack export in headless Chromium: a model texture (mips, sampled with a mip filter) and a menu
// palette texture edited, then a .sb3umod with "Paket tekstur HD":
//   - textures/ names follow Dolphin: _m for the model texture, none for the menu texture; _mip1.._mipN halves;
//   - the palette texture stays C8 with its PLT rewritten (an exact palette recolour);
//   - mod.json carries textures_base and, for a menu texture named for JP only, bases.any = false;
//   - the same game texture edited in two ARCs is reported as shared (one file); with a translation .patch as base
//     and "both", the names of both bases are written and textures_base lists both.
//   node tools/modstudio/hdpack_test.mjs <out dir> [port] [translation .patch]
import { createRequire } from 'node:module';
import { mkdirSync, readFileSync } from 'node:fs';
import path from 'node:path';
import { unzipSync, strFromU8 } from '../../docs/modstudio/vendor/fflate-0.8.2/fflate.esm.js';

const [out, port = '8766', patchFile] = process.argv.slice(2);
const require = createRequire(import.meta.url);
const { chromium } = require(process.env.PLAYWRIGHT_CORE);
mkdirSync(out, { recursive: true });
let fails = 0;
const ok = (c, what) => { console.log((c ? 'ok   ' : 'FAIL ') + what); if (!c) fails++; };
const browser = await chromium.launch({ executablePath: process.env.CHROME, headless: true, args: ['--use-angle=swiftshader', '--enable-unsafe-swiftshader'] });
const page = await (await browser.newContext({ viewport: { width: 1366, height: 820 }, acceptDownloads: true })).newPage();
const errors = [];
page.on('pageerror', e => errors.push(e.message));
page.on('dialog', d => d.accept());
const idle = () => page.waitForFunction(() => document.getElementById('busy').hidden, null, { timeout: 900000 });
await page.goto(`http://localhost:${port}/modstudio/`);
await page.waitForFunction(() => document.querySelector('#icons svg'));
await page.evaluate(async () => {
  const { MapGame } = await import('/modstudio/js/game.js');
  const list = await (await fetch('/__game/list.json')).json();
  const get = async u => { const r = await fetch(u); return r.ok ? new Uint8Array(await r.arrayBuffer()) : null; };
  await window.__studio.openGame(async () => new MapGame(p => get('/__game/' + p), list.map(x => x[0]), p => get('/__game/head/' + p)), 'test');
});
await idle();
// 1. a model texture with mips: Kotaro's body, recoloured
await page.click('.char[data-pl="pl008"] > button');
await page.waitForSelector('.char[data-pl="pl008"] .models button');
await page.click('.models button[data-path$="pl008_model.arc"]');
await idle();
await page.click('.tex-item:has-text("pl008_body_BM")');
await idle();
await page.fill('#hue', '90'); await page.dispatchEvent('#hue', 'input');
await page.waitForTimeout(400);
await page.click('#applyBtn'); await idle();
// 2. a menu palette texture (C8), recoloured as a whole in Semua Tekstur
await page.click('#allTexBtn'); await idle();
await page.evaluate(() => window.__studio.S.allTex.focus('common_018_ID_HQ', 'nativeWii/rom/jpn/brief/mode_quest.arc'));
await idle(); await page.waitForTimeout(600);
await page.fill('#atHue', '150'); await page.dispatchEvent('#atHue', 'input');
await page.waitForTimeout(300);
await page.click('#atApply'); await idle();
const pal = await page.evaluate(async () => {
  const { TYPES } = await import('/modstudio/js/arc.js');
  const { parseTex } = await import('/modstudio/js/tex.js');
  const S = window.__studio.S, a = S.edits.get('nativeWii/rom/jpn/brief/mode_quest.arc');
  if (!a) return null;
  const t = a.members.find(m => m.type === TYPES.TEX && m.name.endsWith('common_018_ID_HQ'));
  const notes = [...(S.notes.get('nativeWii/rom/jpn/brief/mode_quest.arc') || new Map()).keys()];
  return { fmt: parseTex(t.data).fmt, pltNoted: notes.some(k => k.endsWith(':' + TYPES.PLT)), texNoted: notes.some(k => k.endsWith(':' + TYPES.TEX)) };
});
ok(pal && pal.fmt === 9 && pal.pltNoted && !pal.texNoted, `palette texture stays C8, only its PLT changes ${JSON.stringify(pal)}`);
// 3. the same game texture "edited" in a second ARC (the copy in another menu ARC): reported as shared
await page.evaluate(async () => {
  const S = window.__studio.S, k = [...S.hd.keys()].find(x => x.endsWith('common_018_ID_HQ'));
  const h = S.hd.get(k), other = S.allTex.state.index;
  let path2 = null;
  for (let i = 0; i < other.count && !path2; i++) if (other.names[other.rows[i * 4 + 1]] === h.member && other.arcs[other.rows[i * 4]] !== h.path) path2 = other.arcs[other.rows[i * 4]];
  if (path2) S.hd.set(path2 + '|' + h.member, { ...h, path: path2 });
  window.__second = path2;
});
async function exportPkg(name) {
  await page.click('#navMod');
  await page.click('.step[data-step="info"]');
  await page.fill('input[name=id]', 'hd-uji'); await page.fill('input[name=name]', 'HD uji'); await page.fill('input[name=author]', 'uji'); await page.fill('input[name=version]', '1.0');
  await page.click('.step[data-step="changes"]');
  await page.selectOption('#texMode', 'b');
  await page.click('.step[data-step="export"]');
  const [dl] = await Promise.all([page.waitForEvent('download', { timeout: 900000 }), page.click('#exportBtn')]);
  const p = path.join(out, name);
  await dl.saveAs(p);
  await idle();
  const z = unzipSync(new Uint8Array(readFileSync(p)));
  return { man: JSON.parse(strFromU8(z['mod.json'])), names: Object.keys(z).filter(n => n.startsWith('textures/')).map(n => n.slice(9)), log: await page.textContent('#modLog'), warn: await page.textContent('#hdWarn') };
}
const A = await exportPkg('hd-jp.sb3umod');
const body = A.names.filter(n => /^tex1_1024x512_m_[0-9a-f]{16}_14\.png$/.test(n));
ok(body.length === 1, `model texture named with _m: ${body[0]}`);
const mips = A.names.filter(n => body[0] && n.startsWith(body[0].slice(0, -4) + '_mip'));
ok(mips.length >= 3, `its mip levels exported: ${mips.length} (_mip1 ..)`);
const ui = A.names.filter(n => /^tex1_64x64_[0-9a-f]{16}_[0-9a-f]{16}_9\.png$/.test(n));
ok(ui.length === 1, `menu palette texture without _m: ${ui[0]}`);
ok(JSON.stringify(A.man.textures_base) === '["jp"]', `textures_base ${JSON.stringify(A.man.textures_base)}`);
ok(A.man.bases.any === false && A.man.bases.tested.includes('jp'), `bases.any false for a JP-named menu texture ${JSON.stringify(A.man.bases)}`);
const second = await page.evaluate(() => window.__second);
ok(!second || /sama/.test(A.log + A.warn), `shared texture reported${second ? ' (' + second.split('/').pop() + ')' : ' (no second copy found)'}`);
if (patchFile) {
  await page.click('#baseChip');
  await page.setInputFiles('#basePatch', patchFile);
  await page.waitForTimeout(1500);
  await page.keyboard.press('Escape');
  await page.click('#navMod'); await page.click('.step[data-step="changes"]');
  await page.selectOption('#hdBase', 'both');
  const B = await exportPkg('hd-both.sb3umod');
  ok(B.man.textures_base.length === 2 && B.man.textures_base[0] === 'jp', `both bases: textures_base ${JSON.stringify(B.man.textures_base)}`);
  ok(B.names.filter(n => /_9\.png$/.test(n) && n.startsWith('tex1_64x64_')).length >= 1, `menu texture names for both bases: ${B.names.filter(n => n.startsWith('tex1_64x64_')).join(' ')}`);
  console.log('warnings:', B.warn.replace(/\s+/g, ' ').slice(0, 300));
}
console.log(errors.length ? 'page errors: ' + errors.slice(0, 3).join(' | ') : 'no page errors');
console.log(fails ? `${fails} FAILED` : 'all ok');
await browser.close();
process.exit(fails || errors.length ? 1 : 0);
