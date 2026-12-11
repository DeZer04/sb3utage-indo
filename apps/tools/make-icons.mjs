// Renders the site's icon (assets/icon.svg: 宴 between two gold bars on Basara crimson) into the wrappers' app icons:
//   node apps/tools/make-icons.mjs <web dir made by apps/sync-web.mjs>
// Needs PLAYWRIGHT_CORE (playwright-core's index.js) and CHROME (a Chromium). The glyph is drawn with the site's own
// Shippori Mincho B1 subset (assets/fonts/shippori-b1-800-utage.woff2), so the icon does not depend on system fonts.
// Writes apps/desktop/build/icon.png + icon.ico and the Android launcher icons (legacy + adaptive foreground).
// The outputs are committed; run this again only when the site's icon changes.
import { createRequire } from 'node:module';
import { readFileSync, writeFileSync, mkdirSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const APPS = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const web = process.argv[2];
if (!web) { console.error('usage: node apps/tools/make-icons.mjs <web dir>'); process.exit(2); }
const svg = readFileSync(path.join(web, 'assets/icon.svg'), 'utf8');
const font = readFileSync(path.join(web, 'assets/fonts/shippori-b1-800-utage.woff2')).toString('base64');
const inner = svg.replace(/^<svg[^>]*>/, '').replace(/<\/svg>\s*$/, '');
const BG = (svg.match(/<rect width="64" height="64"[^>]*fill="(#[0-9a-f]+)"/i) || [])[1] || '#b3202a';
const marks = inner.replace(/<rect width="64" height="64"[^>]*\/>/, '');           // the bars and the glyph

const require = createRequire(import.meta.url);
const { chromium } = require(process.env.PLAYWRIGHT_CORE);
const browser = await chromium.launch({ executablePath: process.env.CHROME, headless: true });
const page = await browser.newPage();
const css = `@font-face { font-family: "Shippori Mincho B1"; font-weight: 100 900; src: url(data:font/woff2;base64,${font}) format("woff2"); }
  html, body { margin: 0; background: transparent; }`;
/** render an SVG body (viewBox 0 0 vb vb) to a size x size PNG */
async function png(body, vb, size) {
  await page.setViewportSize({ width: size, height: size });
  await page.setContent(`<!doctype html><style>${css}</style><svg xmlns="http://www.w3.org/2000/svg" width="${size}" height="${size}" viewBox="0 0 ${vb} ${vb}" style="display:block">${body}</svg>`);
  await page.evaluate(() => document.fonts.ready);
  return page.screenshot({ omitBackground: true, clip: { x: 0, y: 0, width: size, height: size } });
}
const full = s => png(inner, 64, s);
// adaptive icon foreground: 108 dp canvas, the 64-unit design in the 66 dp safe zone (the background is a colour)
const fore = s => png(`<g transform="translate(21 21) scale(${66 / 64})">${marks}</g>`, 108, s);

const save = (rel, buf) => { const f = path.join(APPS, rel); mkdirSync(path.dirname(f), { recursive: true }); writeFileSync(f, buf); console.log(rel, buf.length); };

// Windows: icon.png (512) for electron-builder, icon.ico (PNG entries, 16..256)
save('desktop/build/icon.png', await full(512));
const sizes = [16, 24, 32, 48, 64, 128, 256], pngs = [];
for (const s of sizes) pngs.push(await full(s));
const head = Buffer.alloc(6 + 16 * sizes.length);
head.writeUInt16LE(0, 0); head.writeUInt16LE(1, 2); head.writeUInt16LE(sizes.length, 4);
let off = head.length;
sizes.forEach((s, i) => {
  const e = 6 + 16 * i;
  head[e] = s & 255; head[e + 1] = s & 255; head[e + 2] = 0; head[e + 3] = 0;
  head.writeUInt16LE(1, e + 4); head.writeUInt16LE(32, e + 6);
  head.writeUInt32LE(pngs[i].length, e + 8); head.writeUInt32LE(off, e + 12);
  off += pngs[i].length;
});
save('desktop/build/icon.ico', Buffer.concat([head, ...pngs]));

// Android: legacy launcher icons (48 dp) and the adaptive foreground (108 dp) per density
const RES = 'android-native/app/src/main/res';
for (const [d, k] of [['mdpi', 1], ['hdpi', 1.5], ['xhdpi', 2], ['xxhdpi', 3], ['xxxhdpi', 4]]) {
  save(`${RES}/mipmap-${d}/ic_launcher.png`, await full(Math.round(48 * k)));
  save(`${RES}/mipmap-${d}/ic_launcher_foreground.png`, await fore(Math.round(108 * k)));
}
save(`${RES}/values/ic_launcher_background.xml`, Buffer.from(`<?xml version="1.0" encoding="utf-8"?>\n<resources>\n    <color name="ic_launcher_background">${BG}</color>\n</resources>\n`));
await browser.close();
