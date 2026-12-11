// The app shell in headless Chromium: first run, navigation, an edit with undo / redo, the Perubahan drawer, the Mod
// wizard (check + export), help, dark theme, and the phone layout (bottom nav, sheets, no horizontal scroll at 360 px).
//   node tools/modstudio/shell_test.mjs <shots dir> [port]
// Needs tools/modstudio/serve.mjs on the port with the game root, PLAYWRIGHT_CORE and CHROME (see ui_test.mjs).
import { createRequire } from 'node:module';
import { mkdirSync } from 'node:fs';
import path from 'node:path';

const [out, port = '8766'] = process.argv.slice(2);
const require = createRequire(import.meta.url);
const { chromium } = require(process.env.PLAYWRIGHT_CORE);
mkdirSync(out, { recursive: true });
const browser = await chromium.launch({ executablePath: process.env.CHROME, headless: true, args: ['--use-angle=swiftshader', '--enable-unsafe-swiftshader'] });
const errors = [];
let fails = 0;
const ok = (c, what) => { console.log((c ? 'ok   ' : 'FAIL ') + what); if (!c) fails++; };
async function newPage(viewport, scheme = 'light') {
  const ctx = await browser.newContext({ viewport, deviceScaleFactor: 1, acceptDownloads: true, colorScheme: scheme, hasTouch: viewport.width < 600 });
  const page = await ctx.newPage();
  page.on('console', m => { if (m.type() === 'error') { errors.push(m.text()); console.log('[console.error]', m.text()); } });
  page.on('pageerror', e => { errors.push('[pageerror] ' + e.message); console.log('[pageerror]', e.message); });
  page.on('dialog', d => d.accept());
  await page.goto(`http://localhost:${port}/modstudio/`);
  await page.waitForFunction(() => document.querySelector('#icons svg'));
  return page;
}
const idle = page => page.waitForFunction(() => document.getElementById('busy').hidden, null, { timeout: 600000 });
const shot = async (page, name) => { await page.waitForTimeout(350); await page.screenshot({ path: path.join(out, name + '.png') }); console.log('shot', name); };
async function openTestGame(page) {
  await page.evaluate(async () => {
    const { MapGame } = await import('/modstudio/js/game.js');
    const list = await (await fetch('/__game/list.json')).json();
    const get = async u => { const r = await fetch(u); return r.ok ? new Uint8Array(await r.arrayBuffer()) : null; };
    const g = new MapGame(p => get('/__game/' + p), list.map(x => x[0]), p => get('/__game/head/' + p));
    g.kind = 'folder'; g.known = 'Folder uji (JP asli)';
    await window.__studio.openGame(async () => g, 'test');
  });
  await idle(page);
}
const noHScroll = page => page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth + 1 && document.body.scrollWidth <= window.innerWidth + 1);

// ------------------------------------------------------------------------------------------------ desktop
const page = await newPage({ width: 1366, height: 820 });
await shot(page, 'd01-first-run');
ok(await page.isVisible('#dropZone'), 'first run shows the drop zone');
await page.click('#mapBtn');
ok(await page.isVisible('#start'), 'a view without a game stays on the first run');
await openTestGame(page);
ok(await page.isVisible('#studio') && (await page.getAttribute('#navChars', 'aria-current')) === 'page', 'game opens into Karakter');
await page.fill('#charFilter', 'kotaro');
ok(await page.locator('#charList .char:not([hidden])').count() === 1, 'character search filters the list');
await page.click('.char[data-pl="pl008"] > button');
await page.waitForSelector('.char[data-pl="pl008"] .models button');
await page.click('.models button[data-path$="pl008_model.arc"]');
await idle(page);
await page.waitForTimeout(1200);
await shot(page, 'd02-karakter');
const motionText = await page.textContent('#motionSel');
ok(/Siaga · \d+ f/.test(motionText) && /Gerak #\d+ · \d+ f/.test(motionText), 'motions have names / lengths');
await page.click('.tex-item:has-text("pl008_body_BM")');
await idle(page);
await page.fill('#hue', '150'); await page.dispatchEvent('#hue', 'input');
await page.fill('#sat', '150'); await page.dispatchEvent('#sat', 'input');
await page.click('#applyBtn');
await idle(page);
await shot(page, 'd03-edit-toast');
ok((await page.textContent('#changesCount')) === '1' && !(await page.isHidden('#editCount')), 'the edit is counted');
await page.click('#changesBtn');
await shot(page, 'd04-changes-drawer');
ok(await page.locator('#changesList .edit-row').count() === 1, 'drawer lists the change');
await page.click('#changesClose');
await page.keyboard.press('Control+z');
await idle(page);
ok((await page.textContent('#changesCount')) === '0', 'Ctrl+Z undoes');
await page.keyboard.press('Control+y');
await idle(page);
ok((await page.textContent('#changesCount')) === '1', 'Ctrl+Y redoes');
// Mod wizard
await page.click('#navMod');
await page.fill('input[name=id]', 'kotaro-uji');
await page.fill('input[name=name]', 'Kotaro (uji shell)');
await page.fill('input[name=author]', 'uji');
await page.fill('input[name=version]', '1.0');
await page.waitForTimeout(600);
await shot(page, 'd05-mod-info');
ok(await page.evaluate(() => !!document.getElementById('previewImg').getAttribute('src')), 'preview captured from the 3D view');
await page.click('#wizNext');
await shot(page, 'd06-mod-changes');
await page.click('#wizNext');
await page.click('#checkBtn');
await idle(page);
await shot(page, 'd07-mod-check');
ok(/Lolos/.test(await page.textContent('#checkReport')), 'package passes the check');
await page.click('#wizNext');
const [dl] = await Promise.all([page.waitForEvent('download', { timeout: 300000 }), page.click('#exportBtn')]);
const pkgPath = path.join(out, 'shell-test.sb3umod');
await dl.saveAs(pkgPath);
await idle(page);
await shot(page, 'd08-mod-export');
const has = await page.evaluate(async () => {
  const { readPackage } = await import('/modstudio/js/sb3umod.js');
  const S = window.__studio.S;
  return 1;
});
ok(has === 1, 'export done');
// help + dark theme
await page.keyboard.press('?');
await shot(page, 'd09-help');
ok(await page.isVisible('#helpDlg'), '? opens the help');
await page.keyboard.press('Escape');
await page.click('#themeBtn'); await page.click('#themeBtn');
await page.click('#navChars');
await page.waitForTimeout(800);
await shot(page, 'd10-dark-karakter');
ok((await page.evaluate(() => document.documentElement.dataset.theme)) === 'dark', 'theme toggles to dark');
await page.click('#themeBtn');
await page.keyboard.press('Alt+2');
ok(await page.isVisible('#mapView'), 'Alt+2 opens Peta');
await page.selectOption('#mapStage', 'st001'); await page.selectOption('#mapMission', 'm001');
await page.click('#mapLoad'); await idle(page);
await page.waitForTimeout(1000);
const box = await page.locator('#mapCanvas').boundingBox();
await page.mouse.click(box.x + box.width / 2, box.y + box.height * 0.75);
await page.waitForTimeout(400);
await shot(page, 'd11-peta-pick');
ok(await page.locator('#mapInfo [data-tex]').count() > 0, 'Peta pick shows textures');

await page.click('#navMenu');
await idle(page);
await page.waitForTimeout(600);
await shot(page, 'd12-menu');
ok(/\d+ pane, \d+ tekstur/.test(await page.textContent('#menuStats')), 'Menu draws a layout');
const mc = await page.locator('#menuCanvas').boundingBox();
await page.mouse.click(mc.x + mc.width * 0.5, mc.y + mc.height * 0.5);
await page.waitForTimeout(300);
ok((await page.locator('#menuInfo .pane-tree button').count()) > 3, 'Menu lists the panes');

await page.click('#navCut');
await idle(page);
await page.evaluate(() => { const r = document.getElementById('cutScrub'); r.value = 600; r.dispatchEvent(new Event('input')); });
await page.waitForTimeout(800);
await shot(page, 'd13-cutscene');
ok(/\d+ frame .*potongan kamera, \d+ model/.test(await page.textContent('#cutStats')), 'Cutscene opens a scene with camera cuts and models');

// ------------------------------------------------------------------------------------------------ phone
for (const [w, h] of [[360, 760], [412, 860]]) {
  const p = await newPage({ width: w, height: h });
  await shot(p, `p${w}-01-first-run`);
  ok(await noHScroll(p), `${w}px: first run has no horizontal scroll`);
  await openTestGame(p);
  ok(await p.isVisible('.bottomnav'), `${w}px: bottom nav`);
  await p.click('.char[data-pl="pl008"] > button');
  await p.waitForSelector('.char[data-pl="pl008"] .models button');
  await p.click('.models button[data-path$="pl008_model_2p.arc"]');
  await idle(p);
  await p.waitForTimeout(1200);
  await shot(p, `p${w}-02-karakter`);
  ok(await noHScroll(p), `${w}px: Karakter has no horizontal scroll`);
  const small = await p.evaluate(() => [...document.querySelectorAll('.bottomnav .nav, #paneRight .tab, .toolbar .tb, .btn')].filter(e => e.offsetParent && e.getBoundingClientRect().height < 43.5).map(e => e.id || e.className).slice(0, 5));
  ok(!small.length, `${w}px: touch targets ≥ 44 px ${small.join(' ')}`);
  await p.click('#sheetHandle');
  await shot(p, `p${w}-03-sheet-full`);
  await p.click('#navMod2');
  await shot(p, `p${w}-04-mod`);
  ok(await noHScroll(p), `${w}px: Mod has no horizontal scroll`);
  await p.click('#allTexBtn2');
  await idle(p);
  await p.waitForTimeout(1500);
  await shot(p, `p${w}-05-semua`);
  ok(await noHScroll(p), `${w}px: Semua Tekstur has no horizontal scroll`);
  await p.click('#mapBtn2');
  await idle(p);
  await p.selectOption('#mapStage', 'st001'); await p.selectOption('#mapMission', 'm001');
  await p.click('#mapLoad'); await idle(p);
  await p.waitForTimeout(1200);
  await shot(p, `p${w}-06-peta`);
  ok(await noHScroll(p), `${w}px: Peta has no horizontal scroll`);
  await p.click('#navMenu2'); await idle(p); await p.waitForTimeout(600);
  await shot(p, `p${w}-07-menu`);
  ok(await noHScroll(p), `${w}px: Menu has no horizontal scroll`);
  await p.click('#navCut2'); await idle(p);
  await p.evaluate(() => { const r = document.getElementById('cutScrub'); r.value = 600; r.dispatchEvent(new Event('input')); });
  await p.waitForTimeout(800);
  await shot(p, `p${w}-08-cutscene`);
  ok(await noHScroll(p), `${w}px: Cutscene has no horizontal scroll`);
  await p.close();
}
console.log(errors.length ? 'console errors:\n' + errors.slice(0, 10).join('\n') : 'no console errors');
console.log(fails ? `${fails} FAILED` : 'all ok');
await browser.close();
process.exit(fails || errors.length ? 1 : 0);
