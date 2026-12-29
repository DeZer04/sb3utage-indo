// "Model lawan berbeda" in the mod's check step (js/skillmodels.js oldCopies / matchCopies): a package whose opponent or cutscene files hold another version
// of a model than the played one says so, one press makes them the same, one undo step takes it back. In a headless browser (cdp.mjs), no pictures:
//   node tools/modstudio/serve.mjs 8791 <JP files root>          (another terminal)
//   node tools/modstudio/old_copies_test.mjs <port> <mod.sb3umod>:<models that differ, 0 = none> ..
import { readFileSync } from 'node:fs';
import { openBrowser } from './cdp.mjs';

const [port, ...mods] = process.argv.slice(2);
let fails = 0;
const ok = (c, what) => { console.log((c ? 'ok   ' : 'FAIL ') + what); if (!c) fails++; };
for (const arg of mods) {
  const i = arg.lastIndexOf(':'), file = arg.slice(0, i), want = +arg.slice(i + 1), name = file.split('/').pop();
  const b = await openBrowser({ width: 1440, height: 1000, seconds: 135 }), idle = async () => { await b.sleep(250); await b.until(() => document.getElementById('busy').hidden, 110000); };
  try {
    await b.go(`http://localhost:${port}/modstudio/`);
    await b.until(() => window.__studio && document.querySelector('#icons svg'));
    await b.run(async () => {
      const { MapGame } = await import('/modstudio/js/game.js'), list = await (await fetch('/__game/list.json')).json(), get = async u => { const r = await fetch(u); return r.ok ? new Uint8Array(await r.arrayBuffer()) : null; };
      const g = new MapGame(p => get('/__game/' + p), list.map(x => x[0]), p => get('/__game/head/' + p));
      g.kind = 'folder'; g.known = 'Folder uji (JP asli)'; g.original = true;
      await window.__studio.openGame(async () => g, 'test');
    });
    await idle();
    const data = readFileSync(file).toString('base64');
    for (let at = 0; at < data.length; at += 4e6) await b.run(s => { window.__b = (window.__b || '') + s; }, data.slice(at, at + 4e6));
    await b.run(() => { const s = atob(window.__b), a = new Uint8Array(s.length); for (let k = 0; k < s.length; k++) a[k] = s.charCodeAt(k); const t = new DataTransfer(); t.items.add(new File([a], 'x.sb3umod')); const e = document.getElementById('openPkg'); e.files = t.files; e.dispatchEvent(new Event('change')); });
    await b.sleep(600); await idle();
    const check = async () => { await b.run(() => document.getElementById('checkBtn').click()); await b.sleep(400); await idle(); return b.run(() => ({ rows: [...document.querySelectorAll('#checkReport [data-samakan]')].map(x => x.closest('.row').querySelector('.grow').textContent), first: document.getElementById('checkReport').textContent.slice(0, 60) })); };
    let r = await check();
    ok(r.rows.length === want, `${name}: ${r.rows.length} models differ (${r.rows.join(' | ') || 'none'}); "${r.first}"`);
    const steps = await b.run(() => window.__studio.hist.state.undo.length), state = () => b.run(async () => { const { sha1Hex } = await import('/modstudio/js/bin.js'), o = {}; for (const [p, a] of window.__studio.S.edits) if (/enemy|demo|_model\.arc/.test(p)) o[p] = await sha1Hex(new Uint8Array(a.members.flatMap(m => [...m.data.slice(0, 4000), m.data.length & 255]))); return JSON.stringify(o); }), before = want && await state();
    for (let k = 0; k < want; k++) { await b.run(() => document.querySelector('#checkReport [data-samakan]').click()); await b.sleep(600); await idle(); await b.sleep(400); await idle(); }
    if (want) {
      r = await check();
      ok(!r.rows.length, `${name}: after ${want} press(es) none is left; "${r.first}"`);
      const same = await b.run(async () => {
        const { equalBytes } = await import('/modstudio/js/bin.js'), { parseRmd } = await import('/modstudio/js/rmd.js'), { TYPES } = await import('/modstudio/js/arc.js'), E = window.__studio.S.edits, P = [...E].find(([p]) => /player\/.*_model\.arc$/.test(p))[1]; let models = 0, pictures = 0, bad = 0;
        for (const [p, a] of E) if (/\/(enemy|demo)\//.test(p)) for (const m of a.members) { const q = m.type === TYPES.RMD && P.get(m.name, m.type); if (!q) continue; models++; if (!equalBytes(q.data, m.data)) bad++; for (const t of parseRmd(m.data).wrapper.texPaths) for (const y of [TYPES.TEX, TYPES.PLT]) { const u = P.get(t, y), v = a.get(t, y); if (!u) continue; pictures++; if (!v || !equalBytes(u.data, v.data)) bad++; } }
        return { models, pictures, bad };
      });
      ok(!same.bad, `${name}: byte for byte the played ones: ${JSON.stringify(same)}`);
      ok(await b.run(() => window.__studio.hist.state.undo.length) === steps + want, `${name}: ${want} undo step(s)`);
      for (let k = 0; k < want; k++) { await b.run(() => window.__studio.hist.undo()); await idle(); }
      ok(await state() === before, `${name}: undone, everything as before`);
    }
    ok(!b.errors.length, `${name}: no errors in the page ${b.errors.slice(0, 3).join(' | ')}`);
  } catch (e) { ok(false, `${name}: ${e.stack || e}`); }
  b.close();
}
console.log(fails ? `${fails} FAILED` : 'ALL OK'); process.exit(fails ? 1 : 0);
