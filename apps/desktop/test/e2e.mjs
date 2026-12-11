// End-to-end test of the Windows app (Playwright's Electron driver), with the player's real path through the app:
//   node test/e2e.mjs <game folder (holds nativeWii/)> <shots dir> [--app <exe> | --app dev] [--disc <RVZ/ISO>]
// Default app: dist/win-unpacked/SB3Utage Mod Studio.exe (npm run dist) if built; "dev": electron . (npm run sync).
// Steps: start page -> "Pilih folder" -> Karakter, open a model -> export its first texture as PNG and the model as
// .glb -> Peta st005:m005 [-> "Pilih file RVZ/ISO" with --disc, open a model from the disc]. The real Windows dialogs (folder picker, Save As) are answered by answer-dialog.ps1;
// the exports are saved in <shots dir>/downloads. Needs PLAYWRIGHT_CORE (playwright-core's index.js).
import { createRequire } from 'node:module';
import { execFile } from 'node:child_process';
import { existsSync, mkdirSync, readFileSync, readdirSync, statSync, rmSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url)), APPDIR = path.resolve(HERE, '..');
const args = process.argv.slice(2), flag = k => { const i = args.indexOf(k); return i >= 0 ? args.splice(i, 2)[1] : null; };
const exeArg = flag('--app'), disc = flag('--disc');
const [gameDir, shots] = args;
if (!gameDir || !shots) { console.error('usage: node test/e2e.mjs <game folder> <shots dir> [--app <exe> | --app dev] [--disc <file>]'); process.exit(2); }
const require = createRequire(import.meta.url);
const { _electron } = require(process.env.PLAYWRIGHT_CORE);
const downloads = path.join(shots, 'downloads');
rmSync(downloads, { recursive: true, force: true });
mkdirSync(downloads, { recursive: true });

const unpacked = path.join(APPDIR, 'dist', 'win-unpacked', 'SB3Utage Mod Studio.exe');
const exe = exeArg === 'dev' ? null : exeArg || (existsSync(unpacked) ? unpacked : null);
const app = await _electron.launch(exe ? { executablePath: exe } : { executablePath: require('electron'), args: [APPDIR] });
const mainPid = await app.evaluate(() => process.pid);       // the main process (it owns the Windows dialogs)
console.log('app:', exe || 'electron (dev)', 'main pid', mainPid);
const page = await app.firstWindow();
const errors = [];
page.on('console', m => { if (m.type() === 'error') errors.push(m.text()); });
page.on('pageerror', e => errors.push('[pageerror] ' + e.message));
const shot = async name => { await page.waitForTimeout(500); await page.screenshot({ path: path.join(shots, name + '.png') }); console.log('shot', name); };
const idle = (ms = 300000) => page.waitForFunction(() => document.getElementById('busy').hidden, null, { timeout: ms });
const waitFile = async (re, ms = 60000) => {
  for (const t0 = Date.now(); Date.now() - t0 < ms; await page.waitForTimeout(250)) {
    const f = readdirSync(downloads).find(n => re.test(n) && !n.endsWith('.crdownload'));
    if (f && statSync(path.join(downloads, f)).size > 0) return path.join(downloads, f);
  }
  throw new Error('no download ' + re);
};
/** run answer-dialog.ps1 (it waits up to 60 s for the app's next dialog; a busy PC can be slow): its output */
const answer = (...a) => new Promise(res => execFile('powershell', ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', path.join(HERE, 'answer-dialog.ps1'),
  '-AppPid', String(mainPid), '-Timeout', '60', ...a], (err, out) => res(((out || '') + (err ? ' ' + err.message : '')).trim())));
const step = async (name, f) => { const t0 = Date.now(); await f(); console.log(`ok  ${name} (${((Date.now() - t0) / 1000).toFixed(1)} s)`); };

let fail = 0;
try {
  await page.waitForFunction(() => !!window.__studio, null, { timeout: 30000 });
  await page.setViewportSize({ width: 1400, height: 860 }).catch(() => {});
  await shot('desktop-01-start');

  await step('open folder with the Windows dialog', async () => {
    const dlg = answer('-Folder', gameDir);
    await page.click('#pickFolder');
    console.log('    dialog:', await dlg);
    await page.waitForFunction(() => window.__studio.S.game, null, { timeout: 120000 });
    await idle();
    const kind = await page.evaluate(() => window.__studio.S.game.kind);
    if (kind !== 'folder') throw new Error('opened a ' + kind + ', not the folder');
    console.log('    game:', await page.textContent('#gameLabel'), '| chars:', await page.textContent('#charCount'));
  });
  await page.click('.char[data-pl="pl008"] > button');
  await page.waitForSelector('.char[data-pl="pl008"] .models button');
  await shot('desktop-02-characters');

  await step('Karakter: open a model', async () => {
    await page.click('.models button[data-path$="pl008_model.arc"]');
    await idle();
    await page.waitForTimeout(1500);
  });
  await shot('desktop-03-model');

  await step('export a texture as PNG', async () => {
    await page.click('.tex-item >> nth=0');
    await idle();
    const dlg = answer('-SaveIn', downloads);
    await page.click('#texExport');
    console.log('    dialog:', await dlg);
    const f = await waitFile(/\.png$/i);
    const b = readFileSync(f);
    if (b.readUInt32BE(0) !== 0x89504e47) throw new Error('not a PNG: ' + f);
    console.log('    saved', path.basename(f), b.length, 'bytes');
  });
  await shot('desktop-04-texture');

  await step('Model 3D: export .glb', async () => {
    await page.click('.tab[data-tab="m3d"]');
    await page.waitForTimeout(500);
    const dlg = answer('-SaveIn', downloads);
    await page.click('#m3dExport');
    console.log('    dialog:', await dlg);
    await idle();
    const f = await waitFile(/\.glb$/i);
    const b = readFileSync(f);
    if (b.toString('latin1', 0, 4) !== 'glTF') throw new Error('not a glb: ' + f);
    console.log('    saved', path.basename(f), b.length, 'bytes');
  });
  await shot('desktop-05-model3d');

  await step('Peta st005:m005', async () => {
    await page.click('#mapBtn');
    await page.selectOption('#mapStage', 'st005');
    await page.selectOption('#mapMission', 'm005');
    await page.click('#mapLoad');
    await idle(900000);
    await page.waitForTimeout(2000);
    console.log('    ', (await page.textContent('#mapStats')).replace(/\s+/g, ' ').trim());
  });
  await shot('desktop-06-peta-st005-m005');

  if (disc) await step('open the disc image with the Windows file dialog', async () => {
    await page.evaluate(() => window.__studio.go('start'));
    const dlg = answer('-Folder', disc);
    await page.click('label:has(#pickDisc)');
    console.log('    dialog:', await dlg);
    await page.waitForFunction(() => window.__studio.S.game && window.__studio.S.game.kind === 'disc', null, { timeout: 120000 });
    await idle();
    console.log('    game:', await page.textContent('#gameLabel'));
    await page.click('.char[data-pl="pl001"] > button');
    await page.click('.char[data-pl="pl001"] .models button[data-path$="pl001_model.arc"]');
    await idle();
    await page.waitForTimeout(1500);
  });
  if (disc) await shot('desktop-07-disc-model');
} catch (e) {
  fail = 1;
  console.error('FAIL', e.message);
  await page.screenshot({ path: path.join(shots, 'desktop-fail.png') }).catch(() => {});
}
console.log('page errors:', errors.length ? errors : 'none');
await app.close();
process.exit(fail);
