// Repaints an extra character with its skin kit in headless Chromium:
//   node tools/modstudio/skin_ui.mjs <shots dir> KIT.sb3umod [texture name part, default body00_BM] [OLD.sb3umod]
// OLD: a skin made for the id the kit's character had before (former_ids): it opens on the kit and is exported for the new id.
// Needs tools/modstudio/serve.mjs on PORT (default 8765) with the JP files root, PLAYWRIGHT_CORE and CHROME as ui_test.mjs.
// Steps: open the game, open the kit in the Mod view, turn the texture's hue in Semua Tekstur, export, then a fresh page:
// the skin alone is refused with a hint, on top of the kit it opens as one change. The mod goes to <shots dir>/skin_ui.sb3umod.
import { createRequire } from 'node:module';
import { mkdirSync } from 'node:fs';
import path from 'node:path';

const [shots, kit, part = 'body00_BM', old] = process.argv.slice(2);
const { chromium } = createRequire(import.meta.url)(process.env.PLAYWRIGHT_CORE);
mkdirSync(shots, { recursive: true });
const browser = await chromium.launch({ executablePath: process.env.CHROME, headless: true, args: ['--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist'] });
const errors = [];
let bad = 0;
const ok = (c, what) => { if (!c) bad++; console.log(c ? 'ok  ' : 'FAIL', what); };
const ctx = await browser.newContext({ viewport: { width: 1280, height: 900 }, acceptDownloads: true });
let page;
const idle = () => page.waitForFunction(() => document.getElementById('busy').hidden, null, { timeout: 240000 });
const shot = async name => { await page.waitForTimeout(400); await page.screenshot({ path: path.join(shots, name + '.png') }); };
const said = () => page.evaluate(() => [...document.querySelectorAll('.toast')].map(t => t.textContent).join(' | '));
async function start() {
  page = await ctx.newPage();
  page.on('console', m => { if (m.type() === 'error' && !/skin kit|404/.test(m.text())) errors.push(m.text()); });   // the refusal below is said there too
  page.on('response', r => { if (r.status() >= 400 && !/nativeWii\/roster\//.test(r.url())) errors.push(`${r.status()} ${r.url()}`); });
  page.on('pageerror', e => errors.push('[pageerror] ' + e.message));
  page.on('dialog', d => d.accept());
  await page.goto(`http://localhost:${process.env.PORT || 8765}/modstudio/`);
  await page.evaluate(async () => {
    const { MapGame } = await import('/modstudio/js/game.js');
    const list = await (await fetch('/__game/list.json')).json();
    const get = async u => { const r = await fetch(u); return r.ok ? new Uint8Array(await r.arrayBuffer()) : null; };
    const g = new MapGame(p => get('/__game/' + p), list.map(x => x[0]), p => get('/__game/head/' + p));
    g.kind = 'folder'; g.known = 'Folder uji (JP asli)';
    await window.__studio.openGame(async () => g, 'test');
  });
  await idle();
}
const openPackage = async file => { await page.click('#navMod'); await page.setInputFiles('#openPkg', file); await page.waitForTimeout(300); await idle(); };

await start();
await openPackage(kit);
const cards = await page.evaluate(() => document.querySelectorAll('.at-card').length);
ok(cards > 0 && await page.evaluate(() => document.getElementById('atFolder').value.startsWith('roster/')), `the kit's textures are listed: ${cards} (${await said()})`);
await shot('s1_kit');
await page.fill('#atSearch', part);
await page.waitForTimeout(600);
await page.click('.at-card');
await idle();
await page.evaluate(() => { const h = document.getElementById('atHue'); h.value = 120; h.dispatchEvent(new Event('input', { bubbles: true })); });
await page.waitForTimeout(300);
await page.click('#atApply');
await idle();
await shot('s2_hue');
ok(await page.evaluate(() => window.__studio.S.edits.size) === 1, 'one file changed');
await page.click('#navMod');
await page.click('#modView .step[data-step="info"]');
for (const [k, v] of Object.entries({ id: 'azai-ui-red', name: 'Azai hijau (uji)', version: '1.0', author: 'uji' })) await page.fill(`#modView [name="${k}"]`, v);
await page.click('#modView .step[data-step="check"]');
await page.click('#checkBtn');
await idle();
await shot('s3_check');
console.log('     ', await page.evaluate(() => document.getElementById('checkReport').textContent.replace(/\s+/g, ' ').slice(0, 600)));
await page.click('#modView .step[data-step="export"]');
const [dl] = await Promise.all([page.waitForEvent('download', { timeout: 120000 }), page.click('#exportBtn')]);
const out = path.join(shots, 'skin_ui.sb3umod');
await dl.saveAs(out);
await idle();
ok(true, 'exported ' + dl.suggestedFilename());
await page.close();

await start();
await openPackage(out);
ok(/skin kit/.test(await said()) && await page.evaluate(() => window.__studio.S.edits.size) === 0, 'the skin without its kit: ' + await said());
await openPackage(kit);
await openPackage(out);
ok(await page.evaluate(() => window.__studio.S.edits.size) === 1, 'on top of the kit it opens as one change');
await shot('s4_again');
if (old) {
  await page.close();
  await start();
  await openPackage(old);
  ok(/skin kit/.test(await said()) && await page.evaluate(() => window.__studio.S.edits.size) === 0, 'the old skin without the kit: ' + await said());
  await openPackage(kit);
  await openPackage(old);
  const where = await page.evaluate(() => [...window.__studio.S.edits.keys()].join());
  ok(where.startsWith('nativeWii/roster/') && where.split(',').length === 1, 'the old skin on the kit of the new id: ' + where);
  await shot('s5_old');
}
ok(!errors.length, 'no page errors ' + errors.slice(0, 4).join(' | '));
await browser.close();
process.exit(bad ? 1 : 0);
