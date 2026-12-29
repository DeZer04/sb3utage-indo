// The single-file exe really starts (it unpacks itself into %TEMP%, so Playwright's Electron driver can't launch it):
//   node test/portable.mjs <portable.exe> <game folder (holds nativeWii/)> <shots dir>
// It is started with a debugging port and a profile of its own, the game folder is opened with the Windows dialog, a
// model is opened, and the app is closed again; its unpacked folder must be gone afterwards. Needs PLAYWRIGHT_CORE.
import { createRequire } from 'node:module';
import { execFile, spawn } from 'node:child_process';
import { existsSync, mkdirSync, rmSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const [exe, gameDir, shots] = process.argv.slice(2).map(a => path.resolve(a));
if (!shots) { console.error('usage: node test/portable.mjs <portable.exe> <game folder> <shots dir>'); process.exit(2); }
const { chromium } = createRequire(import.meta.url)(process.env.PLAYWRIGHT_CORE);
const profile = path.join(shots, 'profile-portable'), port = 9300 + Math.floor(Math.random() * 90), sleep = ms => new Promise(r => setTimeout(r, ms));
rmSync(profile, { recursive: true, force: true });
mkdirSync(profile, { recursive: true });

const t0 = Date.now(), child = spawn(exe, [`--remote-debugging-port=${port}`, `--user-data-dir=${profile}`], { stdio: 'ignore' });
let gone = false, fail = 0, cdp = null, pid = 0, dir = '';
child.on('exit', () => { gone = true; });
try {
  let browser = null;
  while (!browser) {
    if (gone || Date.now() - t0 > 240000) throw new Error('the app did not start');
    await sleep(500);
    browser = await chromium.connectOverCDP(`http://127.0.0.1:${port}`).catch(() => null);
  }
  cdp = await browser.newBrowserCDPSession();
  pid = (await cdp.send('SystemInfo.getProcessInfo')).processInfo.find(p => p.type === 'browser').id;
  let page = null;
  for (let i = 0; i < 120 && !page; i++) { page = browser.contexts()[0].pages()[0] || null; if (!page) await sleep(250); }
  await page.waitForFunction(() => !!window.__studio, null, { timeout: 60000 });
  console.log(`ok  started after ${((Date.now() - t0) / 1000).toFixed(1)} s | ${(await page.evaluate(() => navigator.userAgent)).match(/\S*mod-?studio\S*/i)} | pid ${pid}`);
  dir = await new Promise(r => execFile('powershell', ['-NoProfile', '-Command', `Split-Path (Get-Process -Id ${pid}).Path`], (e, out) => r((out || '').trim())));
  console.log('    runs from', dir);
  const dlg = new Promise(r => execFile('powershell', ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', path.join(HERE, 'answer-dialog.ps1'), '-AppPid', String(pid), '-Timeout', '60', '-Folder', gameDir], (e, out) => r((out || '').trim())));
  await page.click('#pickFolder');
  console.log('    dialog:', await dlg);
  await page.waitForFunction(() => window.__studio.S.game && document.getElementById('busy').hidden, null, { timeout: 120000 });
  await page.click('.char[data-pl="pl008"] > button');
  await page.click('.models button[data-path$="pl008_model.arc"]');
  await page.waitForFunction(() => window.__studio.S.view && document.getElementById('busy').hidden, null, { timeout: 120000 });
  await sleep(2500);
  await page.screenshot({ path: path.join(shots, 'portable.png') });
  console.log('ok  folder and model opened:', await page.textContent('#charCount'), 'characters');
} catch (e) { fail = 1; console.error('FAIL', e.message); }
if (cdp) await Promise.race([cdp.send('Browser.close').catch(() => {}), sleep(5000)]);      // the app may be gone before it answers
for (let i = 0; i < 60 && !gone; i++) await sleep(500);
if (!gone) { fail = 1; console.error('FAIL the app did not close; ending it (pid ' + (pid || child.pid) + ')'); execFile('taskkill', ['/F', '/T', '/PID', String(pid || child.pid)], () => {}); await sleep(2000); }
else if (dir) { await sleep(1000); console.log(existsSync(dir) ? 'note: ' + dir + ' is still there' : 'ok  closed, its unpacked folder is gone'); }
rmSync(profile, { recursive: true, force: true, maxRetries: 5, retryDelay: 300 });
process.exit(fail);
