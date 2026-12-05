// The "Peta" view in headless Chromium: load stages, fly to spots, pick a surface, jump to its texture.
//   node tools/modstudio/map_test.mjs <shots dir> [port] [stNNN:mNNN[:x,y,z,yawDeg,pitchDeg] ...]
import { createRequire } from 'node:module';
import { mkdirSync } from 'node:fs';
import path from 'node:path';

const [out, port = '8766', ...specs] = process.argv.slice(2);
const require = createRequire(import.meta.url);
const { chromium } = require(process.env.PLAYWRIGHT_CORE);
mkdirSync(out, { recursive: true });
const browser = await chromium.launch({ executablePath: process.env.CHROME, headless: true, args: ['--use-angle=swiftshader', '--enable-unsafe-swiftshader'] });
const page = await (await browser.newContext({ viewport: { width: 1366, height: 820 } })).newPage();
const errors = [];
page.on('console', m => { if (m.type() === 'error') errors.push(m.text()); });
page.on('pageerror', e => errors.push(e.message));
const idle = () => page.waitForFunction(() => document.getElementById('busy').hidden, null, { timeout: 900000 });
await page.goto(`http://localhost:${port}/modstudio/`);
await page.evaluate(async () => {
  const { MapGame } = await import('/modstudio/js/game.js');
  const list = await (await fetch('/__game/list.json')).json();
  const get = async u => { const r = await fetch(u); return r.ok ? new Uint8Array(await r.arrayBuffer()) : null; };
  await window.__studio.openGame(async () => new MapGame(p => get('/__game/' + p), list.map(x => x[0]), p => get('/__game/head/' + p)), 'test');
});
await idle();
await page.click('#mapBtn');
const list = specs.length ? specs : ['st001:m001', 'st005:m005', 'st012:m012', 'st020:m020'];
for (const spec of list) {
  const [st, m, cam] = spec.split(':');
  await page.selectOption('#mapStage', st);
  await page.selectOption('#mapMission', m || '');
  const t0 = Date.now();
  await page.click('#mapLoad');
  await idle();
  console.log(spec, await page.textContent('#mapStats'), `(${((Date.now() - t0) / 1000).toFixed(1)} s)`);
  await page.waitForTimeout(1500);
  // the view opens behind player 1 at the mission's start, like the game's first frame
  await page.screenshot({ path: path.join(out, `map-${st}-${m || 'map'}-start.png`) });
  await page.click('#mapHome');
  await page.waitForTimeout(800);
  await page.screenshot({ path: path.join(out, `map-${st}-${m || 'map'}-over.png`) });
  if (cam) {
    const [x, y, z, yaw, pitch] = cam.split(',').map(Number);
    await page.evaluate(([x, y, z, yaw, pitch]) => { const v = window.__studio.S.mapView.state.viewer; v.camera.position.set(x, y, z); v.yaw = yaw * Math.PI / 180; v.pitch = pitch * Math.PI / 180; v.cull(); }, [x, y, z, yaw, pitch]);
  } else {
    // down near the ground, in the middle of the props: the first prop's position
    await page.evaluate(() => {
      const v = window.__studio.S.mapView.state.viewer, p = v.statics.find(s => s.kind === 'prop');
      if (p) { v.camera.position.set(p.center.x, p.center.y + 900, p.center.z + 2500); v.yaw = 0; v.pitch = -0.2; v.cull(); }
    });
  }
  await page.waitForTimeout(1200);
  await page.screenshot({ path: path.join(out, `map-${st}-${m || 'map'}-ground.png`) });
  // pick the middle of the view
  const box = await page.locator('#mapCanvas').boundingBox();
  await page.mouse.click(box.x + box.width / 2, box.y + box.height * 0.6);
  await page.waitForTimeout(300);
  console.log('  picked:', (await page.textContent('#mapInfo')).replace(/\s+/g, ' ').slice(0, 200));
}
// "Edit" a texture from the last pick: the Semua Tekstur page opens on it
const btn = await page.$('#mapInfo [data-tex]');
if (btn) {
  await btn.click();
  await idle();
  await page.waitForTimeout(800);
  console.log('jumped to texture:', await page.textContent('#atName'));
  await page.screenshot({ path: path.join(out, 'map-edit-jump.png') });
}
console.log(errors.length ? 'errors:\n' + errors.slice(0, 10).join('\n') : 'no console errors');
await browser.close();
