// A small static server for trying the Mod Studio locally (ES modules need http, and a JS MIME type):
//   node tools/modstudio/serve.mjs [port] [game files root]
// Serves docs/ at /  ->  http://localhost:8765/modstudio/
// With a game root (the folder holding nativeWii/, read-only) also /__game/list.json and /__game/<path>, used by the
// UI test (tools/modstudio/ui_test.mjs) to open the game without a file dialog.
import http from 'node:http';
import { createReadStream, statSync, readdirSync, openSync, readSync, closeSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const [port = '8765', gameRoot] = process.argv.slice(2);
const DOCS = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..', 'docs');
const MIME = { '.html': 'text/html; charset=utf-8', '.js': 'text/javascript; charset=utf-8', '.mjs': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8', '.json': 'application/json', '.png': 'image/png', '.jpg': 'image/jpeg', '.svg': 'image/svg+xml',
  '.md': 'text/plain; charset=utf-8', '.txt': 'text/plain; charset=utf-8' };
let list = null;

function send(res, file) {
  let st;
  try { st = statSync(file); } catch { res.writeHead(404); res.end('not found'); return; }
  if (st.isDirectory()) { send(res, path.join(file, 'index.html')); return; }
  res.writeHead(200, { 'content-type': MIME[path.extname(file).toLowerCase()] || 'application/octet-stream', 'content-length': st.size, 'cache-control': 'no-store' });
  createReadStream(file).pipe(res);
}

http.createServer((req, res) => {
  const u = decodeURIComponent(new URL(req.url, 'http://x').pathname);
  if (gameRoot && u === '/__game/list.json') {
    if (!list) {
      list = [];
      const walk = (d, pre) => { for (const e of readdirSync(d, { withFileTypes: true })) { if (e.isDirectory()) walk(path.join(d, e.name), pre + e.name + '/'); else list.push([pre + e.name, statSync(path.join(d, e.name)).size]); } };
      walk(path.join(gameRoot, 'nativeWii', 'rom'), 'nativeWii/rom/');
    }
    res.writeHead(200, { 'content-type': 'application/json' }); res.end(JSON.stringify(list)); return;
  }
  if (gameRoot && u.startsWith('/__game/head/')) {           // the ARC header + entry table only
    const rel = u.slice(13);
    if (rel.split('/').includes('..')) { res.writeHead(400); res.end(); return; }
    let fd;
    try { fd = openSync(path.join(gameRoot, ...rel.split('/')), 'r'); } catch { res.writeHead(404); res.end(); return; }
    const h = Buffer.alloc(8);
    readSync(fd, h, 0, 8, 0);
    const n = h[0] === 0 && h[1] === 0x43 ? 8 + h.readUInt16BE(6) * 80 : 8;
    const b = Buffer.alloc(n);
    readSync(fd, b, 0, n, 0);
    closeSync(fd);
    res.writeHead(200, { 'content-type': 'application/octet-stream' }); res.end(b); return;
  }
  if (gameRoot && u.startsWith('/__game/')) {
    const rel = u.slice(8);
    if (rel.split('/').includes('..')) { res.writeHead(400); res.end(); return; }
    send(res, path.join(gameRoot, ...rel.split('/'))); return;
  }
  const f = path.join(DOCS, ...u.split('/').filter(p => p && p !== '..'));
  send(res, f);
}).listen(+port, '127.0.0.1', () => console.log(`Mod Studio: http://localhost:${port}/modstudio/`));
