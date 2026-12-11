// Close-ups of characters' faces (and a few weapons) in the Mod Studio, headless (playwright-core):
//   node tools/modstudio/face_shots.mjs <out dir> [port] [plNNN:file:rmd ...]
// Needs tools/modstudio/serve.mjs running with the game root on the port (default 8766), PLAYWRIGHT_CORE, CHROME.
import { createRequire } from 'node:module';
import { mkdirSync } from 'node:fs';
import path from 'node:path';

const [out, port = '8766', ...wanted] = process.argv.slice(2);
const require = createRequire(import.meta.url);
const { chromium } = require(process.env.PLAYWRIGHT_CORE);
mkdirSync(out, { recursive: true });
const DEFAULT = ['pl000:model', 'pl001:model', 'pl012:model', 'pl008:model', 'pl008:model_2p', 'pl020:model', 'pl019:model',
  'pl000:model_2p', 'pl004:model', 'pl021:model', 'pl000:wep00:wp000_00', 'pl001:wep02:wp001_04', 'pl012:ev_face'];
const list = wanted.length ? wanted : DEFAULT;
const browser = await chromium.launch({ executablePath: process.env.CHROME, headless: true,
  args: ['--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist'] });
const page = await (await browser.newContext({ viewport: { width: 1280, height: 800 } })).newPage();
const errors = [];
page.on('console', m => { if (m.type() === 'error') errors.push(m.text()); });
page.on('pageerror', e => errors.push(e.message));
await page.goto(`http://localhost:${port}/modstudio/`);
await page.evaluate(async () => {
  const { MapGame } = await import('/modstudio/js/game.js');
  const list = await (await fetch('/__game/list.json')).json();
  const get = async u => { const r = await fetch(u); return r.ok ? new Uint8Array(await r.arrayBuffer()) : null; };
  const g = new MapGame(p => get('/__game/' + p), list.map(x => x[0]), p => get('/__game/head/' + p));
  await window.__studio.openGame(async () => g, 'test');
});
for (const spec of list) {
  const [pl, file, rmd, pose] = spec.split(':');      // pose: 'idle' = the battle idle at frame 10 (weapons in hand)
  const p = `nativeWii/rom/player/${pl}/${pl}_${file}.arc`;
  const name = await page.evaluate(async ([pl, p, rmd, pose]) => {
    const st = window.__studio;
    st.S.char = pl;
    const { Arc, TYPES } = await import('/modstudio/js/arc.js');
    const arc = Arc.parse(await st.S.game.read(p));
    const m = arc.members.find(x => x.type === TYPES.RMD && (!rmd || x.name.endsWith('\\' + rmd)));
    await st.openModel(p, m.name);
    const v = st.S.viewer;
    v.playing = false;
    if (pose) v.poseAt(10); else v.setMotion(null);
    return m.name;
  }, [pl, p, rmd || '', pose || '']);
  await page.waitForTimeout(500);
  // full figure, then the head: the top 14 % of the model's height, from the front
  await page.evaluate(() => window.__studio.S.viewer.fit());
  await page.waitForTimeout(300);
  await page.screenshot({ path: path.join(out, `${pl}_${file}${rmd ? '_' + rmd : ''}${pose ? '_' + pose : ''}_full.png`), clip: { x: 250, y: 56, width: 690, height: 744 } });
  const isBody = await page.evaluate(() => {
    const v = window.__studio.S.viewer, T = v.constructor;
    let min = [1e9, 1e9, 1e9], max = [-1e9, -1e9, -1e9];
    for (const m of v.meshes) { m.geometry.computeBoundingBox(); const b = m.geometry.boundingBox; ['x', 'y', 'z'].forEach((k, i) => { min[i] = Math.min(min[i], b.min[k]); max[i] = Math.max(max[i], b.max[k]); }); }
    const h = max[1] - min[1];
    if (h < 60) return false;
    const y = max[1] - h * 0.07;
    v.controls.target.set(0, y, 0);
    v.camera.position.set(0, y, 70);
    v.camera.near = 1; v.camera.updateProjectionMatrix();
    v.controls.update();
    return true;
  });
  if (isBody && !pose) {
    await page.waitForTimeout(300);
    await page.screenshot({ path: path.join(out, `${pl}_${file}${pose ? '_' + pose : ''}_face.png`), clip: { x: 250, y: 56, width: 690, height: 700 } });
  }
  console.log('shot', spec, name);
}
console.log(errors.length ? 'errors:\n' + errors.join('\n') : 'no console errors');
await browser.close();
