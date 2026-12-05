// Texture categories and "tekstur baru" in headless Chromium (playwright-core):
//   node tools/modstudio/newtex_test.mjs <shots dir> [port]
// Categories of the "Semua tekstur" page; then on Kotaro costume 2: the body part gets its own texture (split),
// is recoloured alone, its UV guide is saved, the texture is resized; the package is exported.
import { createRequire } from 'node:module';
import { mkdirSync, writeFileSync } from 'node:fs';
import path from 'node:path';

const [out, port = '8766'] = process.argv.slice(2);
const require = createRequire(import.meta.url);
const { chromium } = require(process.env.PLAYWRIGHT_CORE);
mkdirSync(out, { recursive: true });
const browser = await chromium.launch({ executablePath: process.env.CHROME, headless: true, args: ['--use-angle=swiftshader', '--enable-unsafe-swiftshader'] });
const page = await (await browser.newContext({ viewport: { width: 1366, height: 820 }, acceptDownloads: true })).newPage();
const errors = [];
page.on('console', m => { if (m.type() === 'error') errors.push(m.text()); });
page.on('pageerror', e => errors.push(e.message));
page.on('dialog', d => d.accept());
const idle = () => page.waitForFunction(() => document.getElementById('busy').hidden, null, { timeout: 900000 });
const shot = async n => { await page.waitForTimeout(600); await page.screenshot({ path: path.join(out, n + '.png') }); console.log('shot', n); };
await page.goto(`http://localhost:${port}/modstudio/`);
await page.evaluate(async () => {
  const { MapGame } = await import('/modstudio/js/game.js');
  const list = await (await fetch('/__game/list.json')).json();
  const get = async u => { const r = await fetch(u); return r.ok ? new Uint8Array(await r.arrayBuffer()) : null; };
  const g = new MapGame(p => get('/__game/' + p), list.map(x => x[0]), p => get('/__game/head/' + p));
  await window.__studio.openGame(async () => g, 'test');
});
await idle();
// categories
await page.click('#allTexBtn');
await idle();
const cats = await page.$$eval('#atCat option', os => os.map(o => o.textContent));
console.log('categories:', cats.join(' | '));
await page.selectOption('#atCat', { label: cats.find(c => c.startsWith('Lambang')) });
await shot('nt-01-category-lambang');
await page.selectOption('#atCat', { label: cats.find(c => c.startsWith('Karakter')) });
await page.selectOption('#atGroup', 'pl008');
await shot('nt-02-category-karakter-pl008');
await page.click('#navChars');
// split Kotaro costume 2's body into its own texture
await page.click('.char[data-pl="pl008"] > button');
await page.waitForSelector('.models button[data-path$="pl008_model_2p.arc"]');
await page.click('.models button[data-path$="pl008_model_2p.arc"]');
await idle();
await page.selectOption('#wepSel', '');
await page.evaluate(() => { const v = window.__studio.S.viewer; v.playing = false; v.setMotion(null); });
await page.click('.tex-item:has-text("pl008_2p_body_MM")');
await idle();
await page.selectOption('#regionSel', 'mat');
const box = await page.locator('#canvas').boundingBox();
await page.mouse.click(box.x + box.width * 0.5, box.y + box.height * 0.45);
await page.waitForTimeout(300);
console.log('picked:', await page.textContent('#regionInfo'));
await page.selectOption('#splitSize', '512');
await page.click('#splitBtn');
await idle();
console.log('split:', await page.textContent('#splitInfo'));
await shot('nt-03-split');
// recolour only the new texture (the part)
await page.selectOption('#regionSel', 'all');
await page.check('#colorize');
await page.fill('#hue', '-150'); await page.dispatchEvent('#hue', 'input');
await page.fill('#sat', '180'); await page.dispatchEvent('#sat', 'input');
await page.click('#applyBtn');
await idle();
await shot('nt-04-split-recoloured');
const [uv] = await Promise.all([page.waitForEvent('download'), page.click('#uvGuideBtn')]);
await uv.saveAs(path.join(out, 'nt-uv-guide.png'));
// resize: the new texture to 1024
const sizes = await page.$$eval('#resSel option', os => os.map(o => o.value));
await page.selectOption('#resSel', sizes[sizes.length - 1]);
console.log('resize info:', await page.textContent('#resInfo'));
await page.click('#resApply');
await idle();
console.log('texture now:', await page.textContent('#texInfo'));
// export
await page.click('#navMod');
await page.fill('input[name=id]', 'kotaro-k2-badan-hijau'); await page.fill('input[name=name]', 'Kotaro K2 badan hijau (uji)'); await page.fill('input[name=author]', 'uji');
await page.click('.step[data-step="changes"]');
await page.selectOption('#texMode', 'a');
await page.click('.step[data-step="export"]');
const [dl] = await Promise.all([page.waitForEvent('download', { timeout: 900000 }), page.click('#exportBtn')]);
await dl.saveAs(path.join(out, 'kotaro-k2-badan-hijau.sb3umod'));
await idle();
writeFileSync(path.join(out, 'log.txt'), await page.textContent('#modLog'));
await shot('nt-05-mod-tab');
console.log(errors.length ? 'errors:\n' + errors.join('\n') : 'no console errors');
await browser.close();
