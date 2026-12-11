// Soldiers on the "Peta" view in headless Chromium: one close shot per soldier model (checks their textures).
//   node tools/modstudio/soldier_shots.mjs <shots dir> [port] [stNNN:mNNN ...]
// Needs PLAYWRIGHT_CORE and CHROME like map_test.mjs, and serve.mjs running with a game root.
import { createRequire } from 'node:module';
import { mkdirSync } from 'node:fs';
import path from 'node:path';

const [out, port = '8766', ...specs] = process.argv.slice(2);
const require = createRequire(import.meta.url);
const { chromium } = require(process.env.PLAYWRIGHT_CORE);
mkdirSync(out, { recursive: true });
const browser = await chromium.launch({ executablePath: process.env.CHROME, headless: true, args: ['--use-angle=swiftshader', '--enable-unsafe-swiftshader'] });
const page = await (await browser.newContext({ viewport: { width: 1100, height: 700 } })).newPage();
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
for (const spec of specs.length ? specs : ['st001:m001']) {
  const [st, m] = spec.split(':');
  await page.selectOption('#mapStage', st);
  await page.selectOption('#mapMission', m || '');
  await page.click('#mapLoad');
  await idle();
  console.log(spec, await page.textContent('#mapStats'));
  // the soldier models (near models only), each with how many of its materials have a texture
  const groups = await page.evaluate(() => {
    const v = window.__studio.S.mapView.state.viewer, seen = new Map();
    v.statics.forEach((s, i) => {
      if (s.kind !== 'soldier' || !s.mesh.userData.info || s.mesh.userData.info.far) return;
      const name = s.mesh.userData.info.rmd;
      const mats = [].concat(s.mesh.material || []);
      const textured = mats.filter(mt => mt.uniforms ? Object.values(mt.uniforms).some(u => u && u.value && u.value.isTexture) : !!mt.map).length;
      if (!seen.has(name)) seen.set(name, { i, name, mats: mats.length, textured });
    });
    return [...seen.values()];
  });
  for (const g of groups) {
    console.log(`  ${g.name}: ${g.textured}/${g.mats} materials with a texture`);
    await page.evaluate(i => {
      const v = window.__studio.S.mapView.state.viewer, s = v.statics[i];
      let c = s.center;
      if (s.mesh.isInstancedMesh) {   // the first soldier of the group, not the middle of the whole group
        const m = new s.mesh.matrix.constructor(); s.mesh.getMatrixAt(0, m);
        c = { x: m.elements[12], y: m.elements[13], z: m.elements[14] };
      }
      v.camera.position.set(c.x, c.y + 260, c.z + 650); v.yaw = 0; v.pitch = -0.3; v.cull();
    }, g.i);
    await page.waitForTimeout(900);
    await page.screenshot({ path: path.join(out, `${st}-${m}-${g.name.split('\\').pop()}.png`) });
  }
}
console.log('errors:', errors.length ? errors.join('\n') : 'none');
await browser.close();
