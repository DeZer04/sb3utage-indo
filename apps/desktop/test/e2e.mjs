// End-to-end test of the Windows app (Playwright's Electron driver), with the modder's real path through the app:
//   node test/e2e.mjs <game folder (holds nativeWii/)> <shots dir> [--app <exe> | --app dev] [--disc <RVZ/ISO>]
//        [--old <exe of the version before>] [--web <dir>] [--parts base,disc,jurus,efek,model,suara,format,rekam,paket,lagi,live,lama,karakter]
// Default app: dist/win-unpacked/SB3Utage Mod Studio.exe (npm run dist) if built; "dev": electron . (npm run sync).
//   base   start page -> "Pilih folder" -> Karakter, open a model -> export its first texture as PNG and the model as
//          .glb -> Peta st005:m005 -> Semua Tekstur, Menu, Cutscene
//   disc   (with --disc) "Pilih file RVZ/ISO", open a model from the disc; its sounds: lists, listening, a song replaced
//   jurus  Model jurus: Matsu's list, the hawk in another colour, a box in the boar's place, saved, opened again, changed once
//          more, saved; with --web (the packages of tools/modstudio/skill_packages.mjs) the same contents as the web studio's
//   karakter  Buat Karakter (only in a bundle with it, sync-web.mjs without --no-maker): name, crest, strength, skill, saved
//          with the Windows dialog, still there after a restart
//   efek   Efek (one effect, then all of them recoloured), Gerakan (a whole set of motions of another character),
//          the wizard's Periksa, the .sb3umod saved
//   model  Ringankan, Edit bentuk, Kuas bobot, each with real strokes on the 3D view, the .sb3umod saved
//   suara  the Suara tab: the three lists, listening, a voice line (MP3) and a song (M4A, looped) replaced, undo and redo,
//          the wizard's Periksa, .sb3umod and Riivolution saved, the package opened again, "Kembalikan asli"
//   format every kind of sound file the panel names, made with ffmpeg (on the PATH), and a broken one
//   rekam  Rekam with Chromium's fake microphone; refused by Windows' switch (stand-in); all that the page may not ask for
//   paket  "Buka .sb3umod" with the package of model (or efek), Kirim ke Library (saved, the portal's page asked for),
//          the guide, Periksa mod (verify.html) with and without the game, links, a cancelled leave question
//   lagi   "Buka lagi" after a restart (needs a part before it that opened the folder)
//   lama   (with --old) a profile made with the version before: theme, "Buka lagi", texture index, SB3Utage.exe, its package
//   live   Tes di game with a stand-in for the game's launcher (fake-launcher.cs): the bridge and the panel only
// Every saved .sb3umod is checked with tools/modstudio/verify_mod.mjs against the game folder.
// The real Windows dialogs (folder picker, Open, Save As) are answered by answer-dialog.ps1; the exports are saved in
// <shots dir>/downloads/<part>. The app runs with a profile of its own in <shots dir>/profile, and without a network:
// its proxy is a dead port, and any request to one is a failure. Nothing is opened in the browser: the addresses are
// recorded. Needs PLAYWRIGHT_CORE (playwright-core's index.js).
import { createRequire } from 'node:module';
import { execFile, execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, readFileSync, readdirSync, statSync, rmSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url)), APPDIR = path.resolve(HERE, '..');
const VERIFY = path.resolve(APPDIR, '../../tools/modstudio/verify_mod.mjs'), FFLATE = new URL('../../../docs/modstudio/vendor/fflate-0.8.2/fflate.esm.js', import.meta.url);
const args = process.argv.slice(2), flag = k => { const i = args.indexOf(k); return i >= 0 ? args.splice(i, 2)[1] : null; };
const exeArg = flag('--app'), discArg = flag('--disc'), disc = discArg && path.resolve(discArg);         // a Windows path: the dialog takes no "/"
const old = flag('--old') || '', web = flag('--web') || '';
const parts = (flag('--parts') || `base,${disc ? 'disc,' : ''}jurus,efek,model,suara,format,rekam,paket,lagi,live${old ? ',lama' : ''}`).split(',');
const [gameDir, shots] = args.map(a => path.resolve(a));
if (!gameDir || !shots) { console.error('usage: node test/e2e.mjs <game folder> <shots dir> [--app <exe> | --app dev] [--disc <file>] [--old <exe>] [--parts ...]'); process.exit(2); }
const require = createRequire(import.meta.url);
const { _electron } = require(process.env.PLAYWRIGHT_CORE);
const PORTAL = 'https://basaraserver.ai.id/kreator/kirim';

const unpacked = path.join(APPDIR, 'dist', 'win-unpacked', 'SB3Utage Mod Studio.exe');
const exe = exeArg === 'dev' ? null : exeArg || (existsSync(unpacked) ? unpacked : null);
const profile = path.join(shots, 'profile');
rmSync(profile, { recursive: true, force: true });
mkdirSync(profile, { recursive: true });

let downloads, app, mainPid, page, fail = 0;
const errors = [];
const shot = async name => { await page.waitForTimeout(500); await page.screenshot({ path: path.join(shots, name + '.png') }); console.log('shot', name); };
const idle = async (ms = 300000) => { await page.waitForTimeout(150); await page.waitForFunction(() => document.getElementById('busy').hidden, null, { timeout: ms }); };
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
const must = (c, what) => { if (!c) throw new Error(what); console.log('    ' + what); };
const text = sel => page.evaluate(s => { const e = document.querySelector(s); return e ? e.textContent.replace(/\s+/g, ' ').trim() : ''; }, sel);
const set = (sel, v) => page.evaluate(([s, v]) => { const e = document.querySelector(s); if (e.type === 'checkbox') e.checked = v; else e.value = v; for (const t of ['input', 'change']) e.dispatchEvent(new Event(t, { bubbles: true })); }, [sel, v]);
const edits = () => page.evaluate(() => [...window.__studio.S.edits.keys()].map(p => p.split('/').pop()).sort().join());
const steps = () => page.evaluate(() => window.__studio.hist.state.undo.map(e => e.label));
const opened = () => app.evaluate(() => globalThis.__opened.splice(0));          // what the app asked the browser to open
const asked = () => app.evaluate(() => globalThis.__asked.splice(0));            // the leave questions

async function openFolder() {
  const dlg = answer('-Folder', gameDir);
  await page.click('#pickFolder');
  console.log('    dialog:', await dlg);
  await page.waitForFunction(() => window.__studio.S.game, null, { timeout: 120000 });
  await idle();
  const kind = await page.evaluate(() => window.__studio.S.game.kind);
  if (kind !== 'folder') throw new Error('opened a ' + kind + ', not the folder');
  console.log('    game:', await page.textContent('#gameLabel'), '| chars:', await page.textContent('#charCount'));
}
async function openChar(pl) {
  await page.click('#navChars');
  if (!(await page.isVisible(`.char[data-pl="${pl}"] .models`))) await page.click(`.char[data-pl="${pl}"] > button`);
  await page.click(`.models button[data-path$="/${pl}_model.arc"]`);
  await idle();
  await page.waitForTimeout(1500);
}
const tab = async n => { await page.click(`.tab[data-tab="${n}"]`); await page.waitForTimeout(400); await idle(); };
/** the wizard: the mod's data, then "Ekspor .sb3umod" with the Save As dialog; the file, checked by verify_mod.mjs */
async function exportMod(id, name) {
  await page.click('#navMod');
  await page.click('.step[data-step="info"]');
  for (const [k, v] of Object.entries({ id, name, version: '1.0', author: 'uji' })) await page.fill(`#metaForm [name=${k}]`, v);
  await page.click('.step[data-step="check"]');
  await page.click('#checkBtn');
  await idle();
  console.log('    Periksa:', (await text('#checkReport')).slice(0, 170));
  if (!/^Aman/.test(await text('#checkReport'))) throw new Error('Periksa is not "Aman"');
  await shot(`${id}-periksa`);
  await page.click('.step[data-step="export"]');
  const dlg = answer('-SaveIn', downloads);
  await page.click('#exportBtn');
  console.log('    dialog:', await dlg);
  await idle();
  return checked(await waitFile(new RegExp(`^${id}-1\\.0\\.sb3umod$`)));
}
function checked(file) {
  let out = '', code = 0;
  try { out = execFileSync(process.execPath, [VERIFY, gameDir, file], { encoding: 'utf8' }); } catch (e) { out = (e.stdout || '') + (e.stderr || ''); code = e.status; }
  console.log(`    verify_mod.mjs: exit ${code}, ${path.basename(file)} ${statSync(file).size} bytes | ${out.split(/\r?\n/).filter(Boolean).slice(0, 4).join(' | ').slice(0, 300)}`);
  if (code !== 0) throw new Error('verify_mod.mjs: ' + out.slice(0, 600));
  return file;
}
/** the wizard's export with given data; onto the web's package of the same steps, when it is there */
async function saveAs(meta, twin) {
  await page.click('#navMod'); await page.click('.step[data-step="info"]');
  for (const [k, v] of Object.entries(meta)) await page.fill(`#metaForm [name=${k}]`, v);
  await page.click('.step[data-step="export"]');
  const dlg = answer('-SaveIn', downloads); await page.click('#exportBtn'); console.log('    dialog:', await dlg); await idle();
  const f = checked(await waitFile(new RegExp(`^${meta.id}-${meta.version.replace('.', '\\.')}\\.sb3umod$`)));
  if (web) {                                         // all but the photo of the 3D view, which another graphics card draws a little differently
    const { unzipSync } = await import(FFLATE.href), [a, b] = [f, path.join(web, twin)].map(x => { const z = unzipSync(new Uint8Array(readFileSync(x))); delete z['preview.jpg']; return z; }), names = Object.keys(b);
    must(Object.keys(a).join() === names.join() && names.every(n => Buffer.from(a[n]).equals(Buffer.from(b[n]))), `${path.basename(f)} holds what ${twin} of the web studio holds, byte for byte: ${names.join(', ')}`);
  }
  return f;
}
/** a place in the 3D view (0..1), a stroke there with the mouse, and a joint's place */
const at = (x, y) => page.evaluate(([x, y]) => { const r = document.getElementById('canvas').getBoundingClientRect(); return [r.left + r.width * x, r.top + r.height * y]; }, [x, y]);
const joint = name => page.evaluate(name => { const S = window.__studio.S, V = S.viewer, w = V.world[S.view.model.bones.findIndex(b => b.name === name)], p = V.camera.position.clone().set(w[12], w[13], w[14]).project(V.camera), r = V.canvas.getBoundingClientRect(); return [r.left + (p.x + 1) / 2 * r.width, r.top + (1 - p.y) / 2 * r.height]; }, name);
async function stroke([x, y], [x2, y2], hold = 0) {
  await page.mouse.move(x, y); await page.mouse.down(); await page.waitForTimeout(100);
  for (let i = 1; i <= 6; i++) { await page.mouse.move(x + (x2 - x) * i / 6, y + (y2 - y) * i / 6); await page.waitForTimeout(60); }
  await page.waitForTimeout(hold); await page.mouse.up(); await page.waitForTimeout(500);
}
// the Suara tab
const VOICE = 'nativeWii/sound/stream/voice/3h001/data/3h001_', SONG = 'nativeWii/sound/stream/bgm/data/bgm_bs001_sanada.dspw';
const sndBtn = id => `#sndRoot [data-snd="${id}"]`;
const plays = id => page.waitForFunction(id => document.querySelector(`#sndRoot [data-snd="${id}"]`)?.dataset.state === 'on', id, { timeout: 30000 });
const rows = async n => { await page.waitForFunction(n => { const l = [...document.querySelectorAll('.snd-row [data-len]')]; return l.length === n && l.every(x => x.textContent); }, n, { timeout: 120000 }); };
const ready = async () => { await page.waitForFunction(() => { const e = window.__studio.S.suara.open; return e && !e.loading && e.src && e.out && document.getElementById('sndHints'); }, null, { timeout: 60000 }); await page.waitForTimeout(400); await page.waitForFunction(() => !!window.__studio.S.suara.open.out, null, { timeout: 60000 }); };
const openRow = async p => { await page.click(`.snd-row:has([data-snd="row:${p}"]) .snd-open`); await page.waitForFunction(() => { const e = window.__studio.S.suara.open; return e && e.orig && document.getElementById('sndPick'); }, null, { timeout: 30000 }); };
const applySound = async () => { await page.click('#sndApply'); await page.waitForTimeout(100); await page.waitForFunction(() => !window.__studio.S.suara.open.encoding, null, { timeout: 120000 }); await idle(); };
const sounds = () => page.evaluate(() => [...window.__studio.S.sounds].map(([p, s]) => `${p.split('/').pop()} ${s.data.length} (${s.note})`));
/** the pitch of each channel of a sound in the mod, as the game's own format decodes (up-crossings of zero in its middle) */
const pitch = p => page.evaluate(async p => { const { decodeDspw } = await import('/modstudio/js/dspw.js'), d = decodeDspw(window.__studio.S.sounds.get(p).data); return d.pcm.map(x => { const a = Math.floor(x.length * 0.2), b = Math.min(x.length, a + d.rate / 2); let n = 0; for (let i = a + 1; i < b; i++) if (x[i - 1] < 0 && x[i] >= 0) n++; return Math.round(n / (b - a) * d.rate); }); }, p);
const near = (a, b) => a.length === b.length && a.every((x, i) => Math.abs(x - b[i]) <= 12);
/** a sound file made with ffmpeg: tone('x.mp3', '-f lavfi -i sine=...') */
function tone(name, args) {
  const f = path.join(shots, 'sounds', name);
  mkdirSync(path.dirname(f), { recursive: true });
  execFileSync('ffmpeg', ['-v', 'error', '-y', ...args.split(' '), f]);
  return f;
}
const STEREO = '-f lavfi -i sine=frequency=330:duration=24 -f lavfi -i sine=frequency=660:duration=24 -filter_complex [0:a][1:a]join=inputs=2:channel_layout=stereo -ar 44100';
const zipNames = async f => { const { unzipSync } = await import(FFLATE.href); return Object.keys(unzipSync(new Uint8Array(readFileSync(f)))); };
const modFiles = () => new Set(['sound/stream/bgm/data/bgm_bs001_sanada.dspw', 'sound/stream/voice/3h001/data/3h001_001.dspw', 'rom/jpn/basara.arc', 'rom/jpn/gallery/music.arc'].map(p => 'sb3umods/' + p));
const undoAll = async () => { while (await page.isEnabled('#undoBtn')) { await page.click('#undoBtn'); await idle(); } };

const tris = () => page.evaluate(() => window.__studio.S.view.model.objects.reduce((n, o) => n + o.tris, 0));

/** a folder that looks like SB3Utage for PC: SB3Utage.exe (only the word live.js looks for) and the stand-in launcher */
function fakePc() {
  const pc = path.join(shots, 'fake-pc');
  rmSync(pc, { recursive: true, force: true });
  mkdirSync(pc, { recursive: true });
  execFileSync('C:/Windows/Microsoft.NET/Framework64/v4.0.30319/csc.exe', ['/nologo', '/out:' + path.join(pc, 'SB3UtageLauncher.exe'), path.join(HERE, 'fake-launcher.cs')]);
  writeFileSync(path.join(pc, 'SB3Utage.exe'), Buffer.from('BASARA_LIVE_DIR\0', 'utf16le'));
  return pc;
}

// ---------------------------------------------------------------------------------------------------------------- parts
const PARTS = {
  async base() {
    await shot('base-01-start');
    await step('the start page is the site\'s, in its look, without a network', async () => {
      must(/^Beta · aplikasi Windows, berjalan tanpa internet/.test(await text('#startWhere')) && await page.isHidden('#startBrowser'), 'start: ' + await text('#startWhere'));
      const look = await page.evaluate(async () => { await document.fonts.ready; return [getComputedStyle(document.body).fontFamily.slice(0, 12), getComputedStyle(document.documentElement).getPropertyValue('--bg').trim(), [...document.fonts].filter(f => f.status === 'loaded').map(f => f.family).join()]; });
      must(/Albert Sans/.test(look[2]) && /Outfit/.test(look[2]), 'fonts loaded: ' + look[2] + ' | background ' + look[1]);
      must(await page.evaluate(() => document.querySelectorAll('#icons symbol').length) > 50, 'icons loaded');
    });
    await step('open folder with the Windows dialog', openFolder);
    await page.click('.char[data-pl="pl008"] > button');
    await page.waitForSelector('.char[data-pl="pl008"] .models button');
    await shot('base-02-characters');

    await step('Karakter: open a model', () => openChar('pl008'));
    await shot('base-03-model');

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
    await shot('base-04-texture');

    await step('Model 3D: export .glb', async () => {
      await tab('m3d');
      const dlg = answer('-SaveIn', downloads);
      await page.click('#m3dExport');
      console.log('    dialog:', await dlg);
      await idle();
      const f = await waitFile(/\.glb$/i);
      const b = readFileSync(f);
      if (b.toString('latin1', 0, 4) !== 'glTF') throw new Error('not a glb: ' + f);
      console.log('    saved', path.basename(f), b.length, 'bytes');
    });
    await shot('base-05-model3d');

    await step('Peta st005:m005', async () => {
      await page.click('#mapBtn');
      await page.selectOption('#mapStage', 'st005');
      await page.selectOption('#mapMission', 'm005');
      await page.click('#mapLoad');
      await idle(900000);
      await page.waitForTimeout(2000);
      console.log('    ', await text('#mapStats'));
    });
    await shot('base-06-peta-st005-m005');
    for (const [nav, view] of [['#allTexBtn', 'alltex'], ['#navMenu', 'menu'], ['#navCut', 'cut']]) {
      await step('open ' + view, async () => { await page.click(nav); await page.waitForTimeout(1500); await idle(900000); must(await page.isVisible(`main > [data-view="${view}"]`), 'shown: ' + (await text(`main > [data-view="${view}"]`)).slice(0, 110)); });
      await shot('base-07-' + view);
    }
    await step('the cutscene at a third of its length (frame 0 is black)', async () => {
      await page.evaluate(() => { const s = document.querySelector('#cutView input[type=range]'); s.value = Math.round(s.max / 3); s.dispatchEvent(new Event('input', { bubbles: true })); });
      await page.waitForTimeout(1500);
    });
    await shot('base-08-cutscene');

  },

  async jurus() {
    const recolour = async deg => { await tab('tex'); await page.click('.tex-item >> nth=0'); await idle(); await set('#hue', deg); await page.waitForTimeout(400); await page.click('#applyBtn'); await page.waitForTimeout(300); await idle(); };
    const model = async (arc, name) => { await page.click('#navChars'); await page.click(`.char[data-pl="pl024"] .models button[data-path$="/${arc}.arc"][data-rmd$="${name}"]`); await idle(); await page.waitForTimeout(500); };
    const data = v => ({ id: 'matsu-web', name: 'Binatang Matsu (uji)', author: 'uji', version: v, description: 'Elang ganti warna, babi hutan diganti kotak' });
    await step('open folder with the Windows dialog', openFolder);
    await step('Model jurus of Matsu', async () => {
      await page.click('.char[data-pl="pl024"] > button'); await page.waitForSelector('.char[data-pl="pl024"] .models button');
      const l = await page.evaluate(() => { const g = [...document.querySelectorAll('.char[data-pl="pl024"] .grp')].find(x => /^Model jurus/.test(x.textContent)), o = [g.textContent]; for (let e = g.nextElementSibling; e && e.tagName === 'BUTTON'; e = e.nextElementSibling) o.push(e.textContent.replace(/\s+/g, ' ').trim()); return o; });
      must(l.length === 8, l.join(' | '));
    });
    await step('the hawk in another colour', async () => { await model('pl024_ab', 'wp024_09'); await recolour(120); });
    await shot('jurus-01-elang');
    await step('a box in the boar\'s place', async () => {
      await model('pl024_b', 'wp024_10'); await tab('m3d'); await page.setInputFiles('#m3dFile', path.join(web || HERE, 'kotak.glb')); await page.waitForTimeout(500); await idle();
      await set('#m3dMode', 'replace'); await page.waitForTimeout(300); await page.click('#m3dApply'); await page.waitForTimeout(500); await idle();
    });
    await shot('jurus-02-babi');
    let f;
    await step('saved', async () => { f = await saveAs(data('1.1'), 'matsu-1.sb3umod'); });
    await step('opened again, the hawk changed once more: its copies follow', async () => {
      await page.setInputFiles('#openPkg', f); await page.waitForTimeout(600); await idle(); await model('pl024_ab', 'wp024_09'); await recolour(-60);
      await saveAs(data('1.2'), 'matsu-2.sb3umod');
    });
    await undoAll();
  },

  async karakter() {
    const go = async k => { await page.click(`#makerView .step[data-mstep="${k}"]`); await idle(); };
    await step('open folder with the Windows dialog', openFolder);
    await step('a new character', async () => {
      await page.click('#navMaker'); await idle(); await page.click('#mkNew'); await idle();
      const bases = await page.$$eval('#mkBases input[name="mkBase"]', l => l.map(x => x.value).sort((a, b) => a - b).join());
      must(bases === '2,7,19,22,23,28', 'generals: ' + bases);
      await page.check('#mkBases input[value="22"]', { force: true }); await idle(); await go('name');
      for (const [k, v] of [['#mkName', 'Kaze Rin'], ['#mkArmy', 'Kaze'], ['#mkJa', 'KAZE'], ['#mkAuthor', 'Tes']]) if (await page.$(k)) await page.fill(k, v);
      await go('colour'); await page.waitForTimeout(1500);
    });
    await shot('karakter-01-warna');
    await step('picture, strength and skill', async () => {
      await go('picture'); await page.click('#mkPhoto'); await page.waitForTimeout(600); await go('strength'); await page.check('input[name="mkS_attack"][value="strong"]');
      await go('moves'); await page.waitForTimeout(1500); await page.selectOption('[data-skill="b"][data-at="0"]', 'ab'); await idle();
    });
    await shot('karakter-02-jurus');
    await go('check'); console.log('    ' + await text('#mkNotes'));
    await step('saved with the Windows dialog', async () => {
      const dlg = answer('-SaveIn', downloads); await page.click('#mkSave'); console.log('    dialog:', await dlg); await idle(); await page.waitForFunction(() => /Tersimpan/.test(document.getElementById('mkDone').textContent), null, { timeout: 60000 });
      checked(await waitFile(/^kaze-rin-.*\.sb3umod$/));
    });
    await shot('karakter-03-tersimpan');
    await step('still there after a restart', async () => {
      await page.click('#navChars'); await page.waitForTimeout(800); await app.close(); await launch(exe); await openFolder(); await page.click('#navMaker'); await page.waitForSelector('#mkList [data-open]'); must(/Kaze Rin/.test(await text('#mkList')), 'the list: ' + await text('#mkList'));
    });
  },

  async disc() {
    await step('open the disc image with the Windows file dialog', async () => {
      const dlg = answer('-Folder', disc);
      await page.click('label:has(#pickDisc)');
      console.log('    dialog:', await dlg);
      await page.waitForFunction(() => window.__studio.S.game && window.__studio.S.game.kind === 'disc', null, { timeout: 120000 });
      await idle();
      console.log('    game:', await page.textContent('#gameLabel'));
      await openChar('pl001');
    });
    await shot('disc-01-model');
    await step('Suara from the disc: the lists, listening, a song replaced', async () => {
      await tab('suara');
      await rows(339);
      await page.click('#sndRoot [data-kind=music]');
      await rows(129);
      await page.click(sndBtn('row:' + SONG));
      await plays('row:' + SONG);
      await openRow(SONG);
      await page.setInputFiles('#sndFile', tone('laguku.m4a', STEREO + ' -b:a 192k'));
      await ready();
      await shot('disc-02-suara');
      await applySound();
      must((await sounds()).length === 1 && await edits() === 'basara.arc,music.arc', `339 lines, 129 songs; in the mod: ${await sounds()} + ${await edits()}`);
      const hz = await pitch(SONG);
      must(near(hz, [330, 660]), 'left and right: ' + hz + ' Hz');
    });
    await step('export it', () => exportMod('uji-suara-rvz', 'Uji Suara RVZ'));
  },

  async efek() {
    await step('open folder', openFolder);
    await step('Efek: one effect in another colour, then all of them', async () => {
      await openChar('pl000');
      await tab('fx');
      await page.waitForTimeout(2500);
      const n = await page.locator('.fx-card').count();
      const drawn = await page.evaluate(() => [...document.querySelectorAll('.fx-card canvas')].filter(c => c.getContext('2d').getImageData(0, 0, c.width, c.height).data.some((v, i) => i % 4 < 3 && v > 90)).length);
      must(n === 29 && drawn > 20, `${n} effects, ${drawn} with a picture`);
      await shot('efek-01-list');
      await page.click('.fx-card[data-slot="13"]');
      await set('#fxHue', 120);
      await page.waitForTimeout(600);
      await shot('efek-02-hue');
      await page.click('#fxApply');
      await idle();
      must(await edits() === 'pl000_def.arc,pl000_id.arc', 'recoloured in ' + await edits());
      await page.click('[data-mode=tint]');
      await set('#fxTint', '#35d06a');
      await page.click('#fxApplyAll');
      await idle();
      await page.waitForTimeout(800);
      must(/29 diubah/.test(await text('#fxCount')), 'all: ' + await text('#fxCount'));
      await shot('efek-03-all');
    });
    await step('Gerakan: the run of another character as one set', async () => {
      await tab('anim');
      await page.waitForTimeout(900);
      must(/Siaga/.test(await text('#animInfo')), 'motion: ' + (await text('#animInfo')).slice(0, 80));
      await set('#animPack', 'run');
      await set('#animPackChar', 'pl005');
      await page.click('#animPackGo');
      await idle();
      await page.waitForTimeout(700);
      const u = await steps();
      must(/Lari \(3 gerak\) dari/.test(u[u.length - 1]), 'step: ' + u[u.length - 1]);
      await page.evaluate(() => [...document.querySelectorAll('#animQuick .chip')].find(c => c.textContent === 'Lari').click());
      await page.waitForTimeout(900);
      await page.evaluate(() => document.getElementById('animPackTitle').scrollIntoView({ block: 'center' }));
      await shot('efek-04-gerakan');
    });
    await step('export the .sb3umod', () => exportMod('uji-efek', 'Uji Efek'));
    await shot('efek-05-exported');
  },

  async model() {
    await step('open folder', openFolder);
    await step('Ringankan: fewer triangles', async () => {
      await openChar('pl000');
      await tab('m3d');
      const t = await tris();
      await page.click('[data-tool=light]');
      await page.waitForSelector('[data-pane=light]:not([hidden])');
      await idle();
      await set('#lightKeep', 60);
      await page.waitForTimeout(900);
      await set('#lightLines', true);
      await shot('model-01-ringankan');
      await page.click('#lightApply');
      await idle();
      await page.waitForTimeout(400);
      const u = await tris();
      must(u < 0.65 * t && u > 0.5 * t && (await steps()).length === 1, `${t} -> ${u} triangles, step "${(await steps())[0]}"`);
    });
    await step('Edit bentuk: strokes on the model', async () => {
      await page.click('[data-tool=sculpt]');
      await page.waitForSelector('[data-pane=sculpt]:not([hidden])');
      await idle();
      await set('#sculptSize', 45);
      await set('#sculptMirror', true);
      const arm = await at(0.5, 0.36);
      await stroke(arm, [arm[0] + 50, arm[1] - 30]);
      await page.click('[data-brush=puff]');
      const c = await at(0.5, 0.42);
      await stroke(c, [c[0] + 4, c[1] + 4], 500);
      const u = await steps();
      must(u.length === 3 && /Tarik/.test(u[1]) && /Kembungkan/.test(u[2]), 'steps: ' + u.join(' | '));
      await shot('model-02-bentuk');
      await page.click('[data-pane=sculpt] [data-close]');
      await idle();
    });
    await step('Kuas bobot: paint a bone\'s weight', async () => {
      await page.click('[data-tool=weights]');
      await page.waitForSelector('[data-pane=weights]:not([hidden])');
      await idle();
      await page.evaluate(() => { const V = window.__studio.S.viewer; V.playing = false; V.poseAt(0); const e = document.getElementById('wgBone'), o = [...e.options].find(x => /body_j006/.test(x.textContent)); e.value = o.value; e.dispatchEvent(new Event('change')); });
      await page.waitForTimeout(400);
      await page.click('[data-wbrush=add]');
      const p = await joint('body_j002'), n = (await steps()).length;
      await stroke([p[0], p[1] + 10], [p[0] + 8, p[1] + 40], 300);
      const u = await steps();
      must(u.length === n + 1 && /Bobot tambah body_j006/.test(u[n]), 'step: ' + u[n]);
      await shot('model-03-bobot');
      await page.click('[data-pane=weights] [data-close]');
      await idle();
    });
    await shot('model-04-after');
    await step('export the .sb3umod', () => exportMod('uji-model', 'Uji Model'));
  },

  async suara() {
    await step('open folder', openFolder);
    await step('the lists and listening', async () => {
      await openChar('pl001');
      await tab('suara');
      await rows(339);
      await shot('suara-01-karakter');
      await page.click('#sndRoot [data-kind=event]');
      await rows(357);
      await page.click('#sndRoot [data-kind=music]');
      await rows(129);
      await page.click(sndBtn('row:' + SONG));
      await plays('row:' + SONG);
      const t = await page.evaluate(() => new Promise(r => setTimeout(() => r(document.querySelector('[data-snd^="row:"][data-state=on]') !== null), 1500)));
      must(t, '339 lines, 357 cutscene tracks and 129 songs with their lengths; a song of the game plays');
      await shot('suara-02-musik');
      await page.click(sndBtn('row:' + SONG));
      must((await steps()).length === 0, 'listening changes nothing');
    });
    await step('a voice line from an MP3, picked with the Windows dialog', async () => {
      await page.click('#sndRoot [data-kind=voice]');
      await rows(339);
      await openRow(VOICE + '001.dspw');
      const mp3 = tone('teriakanku.mp3', '-f lavfi -i sine=frequency=500:duration=1.2 -af adelay=500,volume=0.2');
      const dlg = answer('-Folder', mp3);
      await page.click('label:has(#sndFile)');
      console.log('    dialog:', await dlg);
      await ready();
      const e = await page.evaluate(() => { const e = window.__studio.S.suara.open; return { start: e.p.start / e.src.rate, gain: e.p.gain, loud: e.out.info.loud, orig: e.orig.loud, same: e.out.info.samples === e.info.samples }; });
      must(Math.abs(e.start - 0.5) < 0.08 && Math.abs(e.loud - e.orig) < 1.5 && e.same, `silence trimmed (from ${e.start.toFixed(2)} s), as loud as the original (${e.loud.toFixed(1)} / ${e.orig.toFixed(1)} dB), its length kept`);
      await page.click(sndBtn('result'));
      await plays('result');
      await shot('suara-03-suara-baru');
      await applySound();
      const hz = await pitch(VOICE + '001.dspw');
      must((await sounds()).length === 1 && near(hz, [500]), `in the mod: ${await sounds()}, ${hz} Hz`);
      await page.click(sndBtn('mod'));
      await plays('mod');
      await page.click('#sndBack');
    });
    await step('a song from an M4A (AAC), looped', async () => {
      await page.click('#sndRoot [data-kind=music]');
      await rows(129);
      await openRow(SONG);
      await page.setInputFiles('#sndFile', tone('laguku.m4a', STEREO + ' -b:a 192k'));
      await ready();
      await set('#sndFrom', 5.5);
      await ready();
      await set('#sndEnd', 20);
      await ready();
      const l = await page.evaluate(() => { const o = window.__studio.S.suara.open.out; return [o.loop.start / o.rate, (o.loop.end + 1) / o.rate, o.pcm.length]; });
      must(Math.abs(l[0] - 5.5) < 0.01 && Math.abs(l[1] - 20) < 0.01 && l[2] === 2, `stereo, plays to ${l[1]} s, then again from ${l[0]} s`);
      await page.click(sndBtn('seam'));
      await plays('seam');
      await shot('suara-04-musik-ulang');
      await page.waitForFunction(() => document.querySelector('#sndRoot [data-snd=seam]').dataset.state === '', null, { timeout: 15000 });
      await applySound();
      const hz = await pitch(SONG);
      must((await sounds()).length === 2 && await edits() === 'basara.arc,music.arc' && near(hz, [330, 660]), `in the mod: ${(await sounds())[1]}, left and right ${hz} Hz, with ${await edits()}`);
    });
    await step('undo and redo', async () => {
      const n = (await steps()).length;
      await page.click('#undoBtn');
      await idle();
      must((await sounds()).length === 1 && !(await edits()), 'undo: the song and its lists are the game\'s again');
      await page.click('#redoBtn');
      await idle();
      must((await sounds()).length === 2 && await edits() === 'basara.arc,music.arc' && (await steps()).length === n, 'redo: back');
      await page.click('#changesBtn');
      await page.waitForTimeout(300);
      must(/Pertarungan 001/.test(await text('#changesList')) && /laguku\.m4a/.test(await text('#changesList')), 'the change list: ' + (await text('#changesList')).slice(0, 160));
      await shot('suara-05-perubahan');
      await page.click('#changesBtn');
    });
    let pkg = '';
    await step('export the .sb3umod', async () => { pkg = await exportMod('uji-suara', 'Uji Suara'); });
    await shot('suara-06-ekspor');
    await step('Zip Riivolution', async () => {
      const dlg = answer('-SaveIn', downloads);
      await page.click('#riivBtn');
      console.log('    dialog:', await dlg);
      await idle();
      const f = await waitFile(/-riivolution\.zip$/), names = await zipNames(f), want = modFiles();
      must([...want].every(n => names.includes(n)), `saved ${path.basename(f)} ${statSync(f).size} bytes with ${names.filter(n => want.has(n)).join(', ')}`);
    });
    await step('the package opened again', async () => {
      await undoAll();
      must(!(await sounds()).length && !(await edits()), 'all undone');
      await page.click('#navMod');
      const dlg = answer('-Folder', pkg);
      await page.click('label:has(#openPkg)');
      console.log('    dialog:', await dlg);
      await page.waitForFunction(() => window.__studio.S.sounds.size > 0, null, { timeout: 120000 });
      await idle();
      must((await sounds()).length === 2 && await edits() === 'basara.arc,music.arc' && near(await pitch(SONG), [330, 660]), 'opened: ' + (await sounds()).join(', '));
      await page.click('#navChars');
      await tab('suara');
      if (await page.isVisible('#sndBack')) await page.click('#sndBack');
      await page.click('#sndRoot [data-kind=music]');
      await rows(129);
      await openRow(SONG);
      await page.click(sndBtn('mod'));
      await plays('mod');
      await shot('suara-07-dibuka-lagi');
      await page.click('#sndRevert');
      await idle();
      await page.waitForTimeout(300);
      must((await sounds()).length === 1 && !(await edits()), 'Kembalikan asli: the song and its lists are the game\'s');
    });
  },

  async format() {
    await step('open folder', openFolder);
    await openChar('pl001');
    await tab('suara');
    await rows(339);
    await openRow(VOICE + '001.dspw');
    const sine = '-f lavfi -i sine=frequency=440:duration=2';
    for (const [name, a] of [['nada.mp3', ''], ['nada.ogg', ' -c:a libvorbis'], ['nada.opus', ''], ['nada-opus.ogg', ' -c:a libopus'], ['nada.wav', ''], ['nada-24bit.wav', ' -c:a pcm_s24le -ar 96000'], ['nada.m4a', ' -c:a aac'], ['nada.aac', ''], ['nada.flac', ''], ['nada.webm', ' -c:a libopus'], ['nada.mp4', ' -c:a aac']]) {
      await step(name, async () => {
        await page.setInputFiles('#sndFile', tone(name, sine + a));
        await page.waitForTimeout(200);
        await page.waitForFunction(() => !window.__studio.S.suara.open.loading, null, { timeout: 30000 });
        const said = await text('#sndPickMsg');
        if (!(await page.evaluate(() => !!window.__studio.S.suara.open.src))) throw new Error(name + ': ' + said);
        await ready();
        const r = await page.evaluate(() => { const e = window.__studio.S.suara.open, x = e.out.pcm[0], a = Math.floor(e.src.rate / 2), n = Math.floor(e.src.rate / 4); let k = 0; for (let i = a + 1; i < a + n; i++) if (x[i - 1] < 0 && x[i] >= 0) k++; return { s: e.src.samples / e.src.rate, hz: Math.round(k * 4) }; });
        must(Math.abs(r.s - 2) < 0.12 && Math.abs(r.hz - 440) <= 12, `${r.s.toFixed(2)} s, ${r.hz} Hz`);
        await page.click('#sndOther');
      });
    }
    await step('a file that is no sound', async () => {
      const bad = path.join(shots, 'sounds', 'rusak.mp3');
      writeFileSync(bad, 'x');
      await page.setInputFiles('#sndFile', bad);
      await page.waitForFunction(() => /tidak bisa dibaca/.test(document.getElementById('sndPickMsg').textContent), null, { timeout: 30000 });
      must(await page.isVisible('#sndPick'), 'says: ' + await text('#sndPickMsg'));
    });
  },

  async rekam() {
    const win = v => app.evaluate(({ systemPreferences: p }, v) => { if (!globalThis.__mic) globalThis.__mic = p.getMediaAccessStatus.bind(p); const now = globalThis.__mic('microphone'); p.getMediaAccessStatus = v ? () => v : globalThis.__mic; return now; }, v);
    console.log('    Windows says about the microphone:', await win(''));
    await step('open folder', openFolder);
    await openChar('pl001');
    await tab('suara');
    await rows(339);
    await openRow(VOICE + '002.dspw');
    await step('what the page may not ask for', async () => {
      const r = await page.evaluate(async () => {
        const err = async f => { try { const s = await f(); if (s && s.getTracks) s.getTracks().forEach(t => t.stop()); return 'ALLOWED'; } catch (e) { return e.name; } }, G = c => () => navigator.mediaDevices.getUserMedia(c), st = async name => (await navigator.permissions.query({ name })).state;
        return { camera: await err(G({ video: true })), 'camera with sound': await err(G({ audio: true, video: true })), screen: await err(() => navigator.mediaDevices.getDisplayMedia({ video: true })), notifications: await Notification.requestPermission(),
          place: await err(() => new Promise((a, b) => navigator.geolocation.getCurrentPosition(a, e => b({ name: e.code === 1 ? 'denied' : 'error ' + e.code })))), 'reading the clipboard': await err(() => navigator.clipboard.readText()),
          midi: await err(() => navigator.requestMIDIAccess({ sysex: true })), 'camera asked': await st('camera'), 'microphone asked': await st('microphone') };
      });
      must(!Object.values(r).includes('ALLOWED') && r.notifications === 'denied' && r.place === 'denied' && r['camera asked'] === 'denied' && r['microphone asked'] === 'granted', JSON.stringify(r));
    });
    await step('Windows\' switch for the microphone is off (stand-in)', async () => {
      await win('denied');
      await page.click('#sndRec');
      await page.waitForFunction(() => /tidak diizinkan/.test(document.getElementById('sndPickMsg').textContent), null, { timeout: 15000 });
      must(await page.isVisible('#sndPick') && !(await page.evaluate(() => window.__studio.S.suara.open.rec)), 'says: ' + await text('#sndPickMsg'));
      await shot('rekam-01-ditolak');
      await win('');
    });
    await step('Rekam, Selesai, Pakai di mod', async () => {
      await page.click('#sndRec');
      await page.waitForFunction(() => /Merekam/.test(document.getElementById('sndPickMsg').textContent), null, { timeout: 15000 });
      await page.waitForTimeout(2200);
      await shot('rekam-02-merekam');
      const said = await text('#sndPickMsg');
      await page.click('#sndRec');
      await ready();
      const s = await page.evaluate(() => { const e = window.__studio.S.suara.open; return { name: e.src.name, s: e.src.samples / e.src.rate, loud: e.out.info.loud }; });
      must(s.s > 1.5 && s.loud > -45, `${said} -> ${s.name}, ${s.s.toFixed(1)} s, ${s.loud.toFixed(1)} dB`);
      await shot('rekam-03-hasil');
      await applySound();
      must(/rekaman mikrofon/.test((await sounds())[0]), 'in the mod: ' + await sounds());
    });
    await step('another tab stops the microphone', async () => {
      await page.click('#sndOther');
      await page.click('#sndRec');
      await page.waitForFunction(() => /Merekam/.test(document.getElementById('sndPickMsg').textContent), null, { timeout: 15000 });
      await tab('tex');
      must(await page.evaluate(() => !window.__studio.S.suara.open.rec), 'stopped');
    });
    await step('export the .sb3umod', () => exportMod('uji-rekam', 'Uji Rekam'));
  },

  async lagi() {
    await step('"Buka lagi" after a restart: no dialog', async () => {
      await page.waitForSelector('#reopenBtn', { state: 'visible', timeout: 15000 }).catch(() => {});      // read from the store: a moment after the page
      must(await page.isVisible('#reopenBtn'), 'offered: ' + await text('#reopenName'));
      await page.click('#reopenBtn');
      await page.waitForFunction(() => window.__studio.S.game, null, { timeout: 120000 });
      await idle();
      await openChar('pl001');
      await tab('suara');
      await rows(339);
      must(await page.evaluate(() => window.__studio.S.game.kind) === 'folder', 'the folder is open, with its sounds');
    });
  },

  async lama() {
    const pc = fakePc(), game = path.join(pc, 'SB3Utage.exe'), seen = {};
    await app.close();
    rmSync(profile, { recursive: true, force: true, maxRetries: 5, retryDelay: 300 });
    mkdirSync(profile, { recursive: true });
    await launch(old);
    await step('the version before: theme, folder, texture index, SB3Utage.exe, a package', async () => {
      await page.click('#themeBtn');
      seen.theme = await page.evaluate(() => JSON.stringify([document.documentElement.dataset.theme, { ...localStorage }]));
      await openFolder();
      await page.click('#liveChip');
      const dlg = answer('-Folder', game);
      await page.click('#livePick');
      console.log('    dialog:', await dlg);
      await page.waitForFunction(() => document.getElementById('liveState').textContent === 'Siap', null, { timeout: 30000 });
      await page.click('#liveChip');
      let t = Date.now();
      await page.click('#allTexBtn');
      await page.waitForTimeout(1500);
      await idle(900000);
      seen.index = Date.now() - t;
      await openChar('pl000');
      await tab('fx');
      await page.waitForTimeout(2500);
      await page.click('.fx-card[data-slot="13"]');
      await set('#fxHue', 120);
      await page.waitForTimeout(600);
      await page.click('#fxApply');
      await idle();
      seen.pkg = await exportMod('uji-lama', 'Uji Lama');
    });
    await app.evaluate(() => { globalThis.__leave = 0; });
    await app.close();
    await launch(exe);
    await step('this version with that profile', async () => {
      const theme = await page.evaluate(() => JSON.stringify([document.documentElement.dataset.theme, { ...localStorage }]));
      must(JSON.parse(theme)[0] === JSON.parse(seen.theme)[0] && JSON.parse(theme)[0] === 'light' && /uji-lama/.test(theme), 'theme and settings: ' + theme.slice(0, 200));
      await shot('lama-01-start');
      must(await page.isVisible('#reopenBtn'), 'Buka lagi: ' + await text('#reopenName'));
      await page.click('#reopenBtn');
      await page.waitForFunction(() => window.__studio.S.game, null, { timeout: 120000 });
      await idle();
      const t = Date.now();
      await page.click('#allTexBtn');
      await page.waitForTimeout(1500);
      await idle(900000);
      const ms = Date.now() - t;
      must(ms < 6000 && /tekstur di/.test(await text('main > [data-view="alltex"]')), `Semua Tekstur in ${(ms / 1000).toFixed(1)} s (the first time ${(seen.index / 1000).toFixed(1)} s)`);
      await page.click('#liveChip');
      must(await text('#liveState') === 'Siap' && (await text('#livePanel, .live-panel')).includes('SB3Utage.exe'), 'Tes di game still knows SB3Utage.exe: ' + await text('#liveState'));
      await page.click('#liveChip');
      await page.click('#navMod');
      const dlg = answer('-Folder', seen.pkg);
      await page.click('label:has(#openPkg)');
      console.log('    dialog:', await dlg);
      await page.waitForFunction(() => window.__studio.S.edits.size > 0, null, { timeout: 120000 });
      await idle();
      must((await edits()).length > 0, 'its package opens: ' + await edits());
      await openChar('pl001');
      await tab('suara');
      await rows(339);
    });
  },

  async paket() {
    const pkg = [['model', 'uji-model-1.0.sb3umod'], ['efek', 'uji-efek-1.0.sb3umod']].map(p => path.join(shots, 'downloads', ...p)).find(f => existsSync(f));
    if (!pkg) throw new Error('no package: run the part model or efek first');
    await step('open folder', openFolder);
    await step('Buka .sb3umod with the Windows file dialog', async () => {
      await page.click('#navMod');
      const dlg = answer('-Folder', pkg);
      await page.click('label:has(#openPkg)');
      console.log('    dialog:', await dlg);
      await page.waitForFunction(() => window.__studio.S.edits.size > 0, null, { timeout: 120000 });
      await idle();
      must((await edits()).length > 0 && await page.inputValue('#metaForm [name=id]') === path.basename(pkg).replace('-1.0.sb3umod', ''), 'opened: ' + await edits());
    });
    await step('Kirim ke Library: the file saved, the portal\'s page opened, nothing sent', async () => {
      await page.click('.step[data-step="export"]');
      must(await page.isVisible('#sendCard'), 'card: ' + (await text('#sendCard p')));
      const dlg = answer('-SaveIn', downloads);
      await page.click('#sendBtn');
      console.log('    dialog:', await dlg);
      await idle();
      const f = checked(await waitFile(/^uji-.*\.sb3umod$/)), urls = await opened();
      must(urls.length === 1 && urls[0] === PORTAL, 'opened in the browser: ' + urls);
      must((await text('#exportNote')).includes(f), 'note: ' + (await text('#exportNote')).slice(0, 260));
      await page.evaluate(() => document.getElementById('exportNote').scrollIntoView({ block: 'center' }));
      await shot('paket-01-library');
      await page.click('#sentShow');
      const shown = await app.evaluate(() => globalThis.__shown.splice(0));
      must(shown.length === 1 && shown[0] === f, 'Tampilkan file: ' + shown);
      await page.click('#exportNote a');
      must((await opened()).join() === PORTAL, 'the link opens the page again');
    });
    await step('Zip Riivolution', async () => {
      const dlg = answer('-SaveIn', downloads);
      await page.click('#riivBtn');
      console.log('    dialog:', await dlg);
      await idle();
      const f = await waitFile(/-riivolution\.zip$/);
      must(readFileSync(f).toString('latin1', 0, 2) === 'PK', `saved ${path.basename(f)} ${statSync(f).size} bytes`);
    });
    await step('the leave question; the guide', async () => {
      await app.evaluate(() => { globalThis.__leave = 1; });                       // Batal
      await page.click('#siteMenu summary, summary[aria-label^="Menu situs"]');
      await shot('paket-02-menu');
      await page.click('a[href="panduan.html"]:visible', { noWaitAfter: true });
      await page.waitForTimeout(1500);
      must((await asked()).length === 1 && /\/modstudio\/$/.test(page.url()) && (await edits()).length > 0, 'Batal: still in the studio, the mod is there');
      await app.evaluate(() => { globalThis.__leave = 0; });                       // Tinggalkan
      await page.evaluate(() => document.querySelector('nav a[href="panduan.html"]').click());
      await page.waitForURL(/panduan\.html$/);
      await asked();
      must(/Mod Studio/.test(await page.title()) && await page.evaluate(() => document.querySelectorAll('article').length) > 8, 'Tinggalkan: ' + await page.title());
      await shot('paket-03-panduan');
    });
    await step('links of the guide', async () => {
      const links = await page.evaluate(() => [...document.querySelectorAll('a[href]')].map(a => a.href).filter((h, i, l) => !h.startsWith('sb3ums://app/modstudio/') && l.indexOf(h) === i));
      for (const h of links) await page.evaluate(h => { [...document.querySelectorAll('a[href]')].find(a => a.href === h).click(); }, h);
      await page.waitForTimeout(1000);
      const got = await opened();
      must(links.length > 8 && got.length === links.length && got.every(u => /^https:\/\//.test(u)) && /panduan\.html/.test(page.url()), `${got.length} of ${links.length} links go to the browser: ${[...new Set(got.map(u => new URL(u).host))].join(', ')}`);
      await page.evaluate(() => { [...document.querySelectorAll('a')].find(a => /modstudio\/$/.test(a.href)).click(); });
      await page.waitForFunction(() => !!window.__studio, null, { timeout: 30000 });
      must(/\/modstudio\/$/.test(page.url()), 'back in the studio');
    });
    await step('Periksa mod (verify.html), without the game', async () => {
      await page.evaluate(async () => { const { kv } = await import('/modstudio/js/shell.js'); await kv.set('lastHandle', null); });      // as on a first visit
      await page.click('summary[aria-label^="Menu situs"]');
      await page.click('a[href="verify.html"]:visible');
      await page.waitForURL(/verify\.html$/);
      await page.waitForTimeout(500);
      await page.setInputFiles('#pickMod', pkg);
      await page.waitForSelector('.result:not(.wait)', { timeout: 120000 });
      must(await page.locator('.result').count() === 1 && /^Perlu dicek/.test(await text('.result h2')), 'answer: ' + (await text('.result h2')) + ' | ' + (await text('#gameBox')).slice(0, 110));
      await shot('paket-04-periksa');
    });
    await step('Periksa mod with the game: Pilih folder, then by itself on the next visit', async () => {
      const dlg = answer('-Folder', gameDir);
      await page.click('#pickFolder');
      console.log('    dialog:', await dlg);
      await page.waitForSelector('.result.ok', { timeout: 180000 });
      must(/^Aman/.test(await text('.result h2')), 'answer: ' + await text('.result h2'));
      await page.reload();
      await page.waitForTimeout(500);
      await page.setInputFiles('#pickMod', pkg);
      await page.waitForSelector('.result.ok', { timeout: 180000 });
      must(/^Aman/.test(await text('.result h2')), 'the next visit, no dialog: ' + await text('.result h2'));
      const mine = await app.evaluate(({ clipboard }) => clipboard.readText());         // whoever sits here gets it back
      await page.click('.result [data-copy]');
      await page.waitForTimeout(400);
      const clip = await app.evaluate(({ clipboard }) => clipboard.readText());
      await app.evaluate(({ clipboard }, t) => (t ? clipboard.writeText(t) : clipboard.clear()), mine);
      must(/uji-/.test(clip), 'Salin laporan: ' + clip.split('\n')[0].slice(0, 100));
      await shot('paket-05-periksa-game');
    });
  },

  async live() {
    const pc = fakePc(), game = path.join(pc, 'SB3Utage.exe');
    const log = () => (existsSync(path.join(pc, 'fake-launcher.log')) ? readFileSync(path.join(pc, 'fake-launcher.log'), 'utf8').trim().split('\n') : []);
    const live = () => page.evaluate(() => [...document.querySelectorAll('#liveLog li')].map(l => l.textContent));
    await step('open folder and a character', async () => { await openFolder(); await openChar('pl008'); });
    await step('Tes di game: SB3Utage.exe picked with the Windows dialog', async () => {
      await page.click('#liveChip');
      const dlg = answer('-Folder', game);
      await page.click('#livePick');
      console.log('    dialog:', await dlg);
      await page.waitForFunction(() => !document.getElementById('liveStart').disabled, null, { timeout: 30000 });
      must(await text('#liveState') === 'Siap', 'state: ' + await text('#liveState'));
    });
    await step('Mulai game; effects changed: Terapkan, changed again: Muat ulang karakter', async () => {
      await page.click('#liveStart');
      await page.waitForFunction(() => /Game berjalan/.test(document.getElementById('liveState').textContent), null, { timeout: 60000 });
      await page.click('#liveChip');
      await tab('fx');
      await page.waitForTimeout(1500);
      await page.click('[data-mode=tint]');
      await page.click('#fxApplyAll');
      await idle();
      await page.click('#liveChip');
      await page.click('#liveApply');
      await idle();
      await page.waitForFunction(() => /file diperbarui di game/.test(document.getElementById('liveLog').textContent), null, { timeout: 30000 });
      await page.click('#liveChip');
      await page.click('#fxColReset');
      await set('#fxHue', 60);
      await page.click('#fxApplyAll');
      await idle();
      await page.click('#liveChip');
      await page.waitForFunction(() => { const b = document.getElementById('liveReload'); return !b.hidden && !b.disabled; }, null, { timeout: 15000 });
      await shot('live-01-panel');
      await page.click('#liveReload');
      await page.waitForFunction(() => /Karakter dimuat ulang/.test(document.getElementById('liveLog').textContent), null, { timeout: 60000 });
      await shot('live-02-reloaded');
      console.log('    panel:', (await live()).join(' | '));
      must(log().filter(l => /^request \d+\.sb3umod/.test(l)).length === 2 && log().some(l => /^op=reload/.test(l)), 'the launcher got: ' + log().slice(1).join(' | '));
    });
    await step('a texture goes to the game at once', async () => {
      const n = log().length;
      await page.click('#liveChip');
      await tab('tex');
      await page.click('.tex-item >> nth=0');
      await idle();
      await page.evaluate(() => { const h = [...document.querySelectorAll('#tab-tex input[type=range]')].find(e => /hue|rona/i.test(e.id + e.parentElement.textContent)); h.value = 90; h.dispatchEvent(new Event('input', { bubbles: true })); h.dispatchEvent(new Event('change', { bubbles: true })); });
      await page.waitForTimeout(800);
      const b = page.locator('#tab-tex button:visible', { hasText: 'Terapkan' }).first();
      await b.click();
      await idle();
      for (let i = 0; i < 40 && !log().slice(n).some(l => /^op=textures [1-9]/.test(l)); i++) await page.waitForTimeout(500);
      must(log().slice(n).some(l => /^op=textures [1-9]/.test(l)), 'the launcher got: ' + log().slice(n).join(' | '));
    });
    await step('a sound: Terapkan sends it with the mod\'s files', async () => {
      const n = log().length;
      await tab('suara');
      await page.waitForSelector('.snd-row [data-snd]', { timeout: 120000 });                 // the list comes after the character's sound files
      await rows(await page.locator('.snd-row').count());
      const p = VOICE.replaceAll('3h001', '3h008') + (await page.evaluate(() => document.querySelector('.snd-row [data-snd]').dataset.snd)).split('_').slice(1).join('_');
      await openRow(p);
      await page.setInputFiles('#sndFile', tone('tes.mp3', '-f lavfi -i sine=frequency=500:duration=1'));
      await ready();
      await applySound();
      await page.click('#liveChip');
      await page.waitForFunction(() => document.getElementById('liveApply').classList.contains('pending'), null, { timeout: 10000 });
      await page.click('#liveApply');
      await idle();
      for (let i = 0; i < 40 && !log().slice(n).some(l => /^request/.test(l)); i++) await page.waitForTimeout(500);
      await page.waitForTimeout(1200);
      const { unzipSync, strFromU8 } = await import(FFLATE.href), files = JSON.parse(strFromU8(unzipSync(new Uint8Array(readFileSync(path.join(pc, 'last.sb3umod'))))['mod.json'])).files.map(f => f.path);
      must(files.includes(p) && files.some(f => /pl008/.test(f)), `the launcher got: ${log().slice(n).join(' | ')} with ${files.join(', ')}`);
      await shot('live-03-suara');
      await page.click('#liveChip');
    });
    await step('Hentikan', async () => {
      await page.click('#liveChip');
      await page.click('#liveStop');
      await page.waitForFunction(() => document.getElementById('liveStop').disabled && !document.getElementById('liveStart').disabled, null, { timeout: 20000 });
      must(log().includes('stop'), 'ended: ' + (await live())[0]);
    });
  },
};

// ------------------------------------------------------------------------------------------------------------------ run
let part = '', info = null;
/** the app (or another version of it) with the test's own profile: no way to the network, no sound, a fake microphone */
async function launch(program) {
  const opts = ['--user-data-dir=' + profile, '--mute-audio', '--use-fake-device-for-media-stream'];
  app = await _electron.launch(program ? { executablePath: program, args: opts } : { executablePath: require('electron'), args: [APPDIR, ...opts] });
  info = await app.evaluate(async ({ app, dialog, session, shell }, dead) => {
    Object.assign(globalThis, { __opened: [], __asked: [], __shown: [], __net: [], __leave: 0 });
    shell.openExternal = async u => { globalThis.__opened.push(u); };
    shell.showItemInFolder = f => { globalThis.__shown.push(f); };
    dialog.showMessageBoxSync = (w, o) => { globalThis.__asked.push(o.message); return globalThis.__leave; };
    await session.defaultSession.setProxy({ mode: 'fixed_servers', proxyRules: dead });
    session.defaultSession.webRequest.onBeforeRequest((d, cb) => { if (!/^(sb3ums|blob|data|devtools):/.test(d.url)) globalThis.__net.push(d.url); cb({}); });
    return { pid: process.pid, version: app.getVersion(), profile: app.getPath('userData') };
  }, '127.0.0.1:9');
  mainPid = info.pid;       // the main process (it owns the Windows dialogs)
  console.log('app:', program || 'electron (dev)', '| version', info.version, '| main pid', mainPid, '| profile', info.profile);
  if (path.resolve(info.profile) !== profile) throw new Error('the app uses the profile ' + info.profile);
  page = await app.firstWindow();
  page.on('console', m => { if (m.type() === 'error') errors.push(`${part}: ${m.text()}`); });
  page.on('pageerror', e => errors.push(`${part}: [pageerror] ${e.message}`));
  // the leave question belongs to the app (main.js answers it at once): Playwright's own answer may come too late, which is no error
  page.on('dialog', d => d.accept().catch(() => {}));
  await page.waitForFunction(() => !!window.__studio, null, { timeout: 60000 });
  await app.evaluate(({ BrowserWindow }) => { const w = BrowserWindow.getAllWindows()[0]; w.setContentSize(1400, 860); });
}
for (part of parts) {
  if (!PARTS[part]) { console.error('no part ' + part); process.exit(2); }
  console.log(`== ${part}`);
  downloads = path.join(shots, 'downloads', part);
  rmSync(downloads, { recursive: true, force: true });
  mkdirSync(downloads, { recursive: true });
  await launch(exe);
  try {
    await PARTS[part]();
    const net = await app.evaluate(() => globalThis.__net);
    if (net.length) throw new Error('requests to the network: ' + net.slice(0, 5));
    console.log('    no request to the network');
  } catch (e) {
    fail = 1;
    console.error(`FAIL ${part}: ${e.message}`);
    await page.screenshot({ path: path.join(shots, part + '-fail.png') }).catch(() => {});
  }
  await app.evaluate(() => { globalThis.__leave = 0; }).catch(() => {});
  await app.close();
}
rmSync(profile, { recursive: true, force: true, maxRetries: 5, retryDelay: 300 });
console.log('page errors:', errors.length ? errors : 'none');
console.log(fail ? 'FAILED' : 'passed: ' + parts.join(', '));
process.exit(fail);
