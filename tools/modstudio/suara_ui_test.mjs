// The Suara panel in a headless browser (cdp.mjs), muted:
//   node tools/modstudio/serve.mjs 8791 <JP files root>  (another terminal)
//   node tools/modstudio/suara_ui_test.mjs <shots dir> [port] [part] [file]
// parts: list | voice (dark) | music | mic (light) | phone (390 px, dark) | small (360 px, light) | folder (a folder handle, as "Pilih folder"
//        gives it) | rvz FILE.rvz | formats DIR (sound files made with ffmpeg, see the end of this file)
// The new sounds are made in the page (tones). Nothing of the game is saved.
import { mkdirSync, readdirSync } from 'node:fs';
import path from 'node:path';
import { openBrowser } from './cdp.mjs';

const [out, port = '8791', part = 'list', file = ''] = process.argv.slice(2);
mkdirSync(out, { recursive: true });
const phone = part === 'phone' ? [390, 844] : part === 'small' ? [360, 740] : null;
const args = ['--mute-audio', '--use-fake-device-for-media-stream', ...(part === 'mic' ? [] : ['--use-fake-ui-for-media-stream'])];
const b = await openBrowser({ width: phone ? phone[0] : 1280, height: phone ? phone[1] : 860, args, seconds: 110 });
let fails = 0;
const t0 = Date.now(), ok = (c, what) => { console.log((c ? 'ok   ' : 'FAIL ') + what + ` [${((Date.now() - t0) / 1000).toFixed(0)}s]`); if (!c) fails++; };
const quiet = () => b.run(() => { document.getElementById('toasts').replaceChildren(); });
const shot = async (n, keep = false) => { if (!keep) await quiet(); await b.shot(path.join(out, `${n}.png`)); };
const idle = () => b.until(() => document.getElementById('busy').hidden, 60000);
const click = sel => b.run(s => { const e = document.querySelector(s); if (!e) throw new Error('no ' + s); e.click(); }, sel);
const set = (sel, v) => b.run((s, v) => { const e = document.querySelector(s); if (!e) throw new Error('no ' + s); if (e.type === 'checkbox') e.checked = v; else e.value = v; e.dispatchEvent(new Event('input', { bubbles: true })); e.dispatchEvent(new Event('change', { bubbles: true })); }, sel, v);
const text = sel => b.run(s => (document.querySelector(s) || {}).textContent || '', sel);
const wide = () => b.run(() => ({ page: document.documentElement.scrollWidth - innerWidth, pane: document.getElementById('tab-suara').scrollWidth - document.getElementById('tab-suara').clientWidth, tabs: document.querySelector('#paneRight .tabs').scrollWidth - document.querySelector('#paneRight .tabs').clientWidth }));
const fits = async what => { const w = await wide(); ok(w.page <= 1 && w.pane <= 1 && w.tabs <= 1, `${what}: nothing sticks out ${JSON.stringify(w)}`); };
/** a tone as a WAV file into the file input: seconds, rate, channels, level, silence before it */
const bring = (secs, { rate = 44100, ch = 1, level = 0.3, lead = 0, hz = 330, name = 'nada.wav' } = {}) => b.run((secs, rate, ch, level, lead, hz, name) => {
  const n = Math.round((secs + lead) * rate), d = new DataView(new ArrayBuffer(44 + n * ch * 2)), s = (o, t) => { for (let i = 0; i < t.length; i++) d.setUint8(o + i, t.charCodeAt(i)); };
  s(0, 'RIFF'); d.setUint32(4, 36 + n * ch * 2, true); s(8, 'WAVEfmt '); d.setUint32(16, 16, true); d.setUint16(20, 1, true); d.setUint16(22, ch, true); d.setUint32(24, rate, true); d.setUint32(28, rate * ch * 2, true); d.setUint16(32, ch * 2, true); d.setUint16(34, 16, true); s(36, 'data'); d.setUint32(40, n * ch * 2, true);
  for (let i = 0; i < n; i++) for (let c = 0; c < ch; c++) { const t = i / rate - lead; d.setInt16(44 + (i * ch + c) * 2, t < 0 ? 0 : 32767 * level * (0.55 + 0.45 * Math.sin(t * 7)) * Math.sin(2 * Math.PI * hz * (c + 1) * t), true); }
  const dt = new DataTransfer(), i = document.getElementById('sndFile'); dt.items.add(new File([d.buffer], name, { type: 'audio/wav' })); i.files = dt.files; i.dispatchEvent(new Event('change'));
}, secs, rate, ch, level, lead, hz, name);
const ready = () => b.until(() => { const e = window.__studio.S.suara.open; return e && e.src && e.out && document.getElementById('sndHints'); }, 30000);
const openSound = async p => { await b.run(p => window.__studio.S.suara.openSound('nativeWii/sound/stream/' + p + '.dspw'), p); await b.until(() => { const e = window.__studio.S.suara.open; return e && e.orig && document.getElementById('sndPick'); }, 30000); };
const inMod = () => b.run(() => { const S = window.__studio.S; return { sounds: [...S.sounds].map(([p, s]) => `${p.split('/').pop()} ${s.data.length} ${s.note}`), edits: [...S.edits.keys()].map(p => p.split('/').pop()).sort(), undo: window.__studio.hist.state.undo.map(e => e.label) }; });
const apply = async () => { await click('#sndApply'); await b.until(() => { const e = window.__studio.S.suara.open; return !e.encoding; }, 60000); await idle(); };
const tab = async () => { await b.run(() => window.__studio.showTab('suara')); await b.until(() => document.querySelectorAll('.snd-row').length > 0 || /Pilih karakter|tidak ada|tidak punya/.test(document.getElementById('sndList').textContent), 30000); };
const lengths = () => b.until(() => { const l = [...document.querySelectorAll('.snd-row [data-len]')]; return l.length && l.every(x => x.textContent); }, 40000).catch(async e => { throw new Error('lengths missing: ' + await b.run(() => document.querySelectorAll('.snd-row').length + ' rows, ' + document.getElementById('sndList').textContent.slice(0, 300))); });
const VOICE = 'voice/3h001/data/3h001_001', SONG = 'bgm/data/bgm_bs001_sanada';

try {
  await b.cdp('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: ['music', 'small', 'mic'].includes(part) ? 'light' : 'dark' }] });
  if (phone) await b.size(...phone, true);
  await b.go(`http://localhost:${port}/modstudio/`);
  await b.until(() => window.__studio && document.querySelector('#icons svg'));
  if (part === 'rvz') {
    await b.pick('#pickDisc', path.resolve(file));
    await b.until(() => !!window.__studio.S.game, 90000);
  } else if (part === 'folder') {
    // a real folder handle: the browser's own private file system holds a few files of the game, as on a disk
    await b.run(async () => {
      const rootDir = await navigator.storage.getDirectory(), put = async p => {
        let h = rootDir; const parts = p.split('/'), name = parts.pop();
        for (const q of parts) h = await h.getDirectoryHandle(q, { create: true });
        const w = await (await h.getFileHandle(name, { create: true })).createWritable(); await w.write(await (await fetch('/__game/' + p)).arrayBuffer()); await w.close();
      };
      for (const p of ['rom/player/pl000/pl000_model.arc', 'rom/player/pl001/pl001_model.arc', 'rom/jpn/basara.arc', 'rom/jpn/gallery/music.arc', ...['001', '002', '510g'].map(n => `sound/stream/voice/3h001/data/3h001_${n}.dspw`), 'sound/stream/voice/3s001/data/3s001_011.dspw', 'sound/stream/bgm/data/bgm_bs001_sanada.dspw']) await put('nativeWii/' + p);
      const { HandleGame } = await import('/modstudio/js/game.js');
      await window.__studio.openGame(() => HandleGame.open(rootDir), 'folder');
    });
  } else await b.run(async () => {
    const { MapGame } = await import('/modstudio/js/game.js'), [rom, snd] = await Promise.all(['list', 'sound'].map(async n => (await fetch(`/__game/${n}.json`)).json()));
    const get = async u => { const r = await fetch(u); return r.ok ? new Uint8Array(await r.arrayBuffer()) : null; };
    const g = new MapGame(p => get('/__game/' + p), [...rom, ...snd].map(x => x[0]), p => get('/__game/head/' + p));
    g.peekReader = async (paths, n) => Object.fromEntries((await Promise.all(paths.map(async p => [p, await get(`/__game/peek/${n}/${p}`)]))).filter(x => x[1]));
    g.kind = 'folder'; g.known = 'Folder uji (JP asli)';
    await window.__studio.openGame(async () => g, 'test');
  });
  await idle();
  await b.run(() => { const V = window.__studio.S.viewer; V.playing = false; V.setActive(false); });
  ok(true, 'game open');
  await b.run(() => window.__studio.setSheet && window.__studio.setSheet('full'));
  if (phone) await b.run(() => { document.getElementById('paneRight').dataset.size = 'full'; });

  if (part === 'list') {
    await tab(); ok(/Pilih karakter/.test(await text('#sndList')), 'no character yet: says so'); await fits('empty');
    await b.run(() => { window.__studio.S.char = 'pl001'; window.__studio.S.suara.charChanged(); }); await b.until(() => document.querySelectorAll('.snd-row').length > 300); await lengths();
    ok(await b.run(() => document.querySelectorAll('.snd-row').length) === 339, 'Sanada: 339 lines, all with a length'); await fits('voices'); await shot('list_1_voice');
    await set('#sndQ', '001'); ok(await b.run(() => [...document.querySelectorAll('.snd-row')].filter(r => !r.hidden).length) < 10 && /dari 339/.test(await text('#sndCount')), 'search: ' + await text('#sndCount'));
    await set('#sndQ', ''); await set('#sndGroup', 'Mode Tenka'); ok(/^Sanada Yukimura · 35 dari 339/.test(await text('#sndCount')), 'one group: ' + await text('#sndCount')); await set('#sndGroup', '');
    await click('[data-kind=music]'); await b.until(() => document.querySelectorAll('.snd-row').length === 129); await lengths(); ok(true, '129 songs with lengths'); await fits('songs'); await shot('list_2_music');
    await click('.snd-row [data-snd]'); await b.until(() => document.querySelector('.snd-row [data-snd]').dataset.state === 'on', 20000); ok(true, 'a song plays'); await shot('list_3_play');
    await click('.snd-row [data-snd]'); ok(await b.run(() => document.querySelector('.snd-row [data-snd]').dataset.state === ''), 'and stops');
    await click('[data-kind=event]'); await b.until(() => document.querySelectorAll('.snd-row').length === 357); await lengths(); ok(true, '357 cutscene tracks with lengths'); await fits('cutscenes');
    await set('#sndGroup', '@mine'); ok(/dari 357/.test(await text('#sndCount')) && /Cerita Sanada/.test(await b.run(() => [...document.querySelectorAll('.snd-row')].find(r => !r.hidden).textContent)), 'the story of the open character: ' + await text('#sndCount')); await shot('list_4_event');
    ok((await inMod()).undo.length === 0, 'listening changes nothing');
  }
  if (part === 'voice') {
    await b.run(() => { window.__studio.S.char = 'pl001'; }); await tab(); await b.until(() => document.querySelectorAll('.snd-row').length > 300);
    await click('.snd-row .snd-open'); await b.until(() => document.getElementById('sndPick')); await b.until(() => window.__studio.S.suara.open.orig); await shot('voice_1_open'); await fits('one sound');
    ok(/Pertarungan 001/.test(await text('.snd-title')), 'opens: ' + await text('.snd-title'));
    await bring(1.2, { lead: 0.5, level: 0.05, name: 'teriakanku.wav' }); await ready(); await b.sleep(400); await ready();
    let e = await b.run(() => { const e = window.__studio.S.suara.open; return { p: e.p, i: e.out.info, l: e.orig.loud, s: e.src.samples, n: e.info.samples, r: e.src.rate }; });
    ok(e.r === 28000 && Math.abs(e.p.start / 28000 - 0.47) < 0.03, `silence before it is trimmed: starts at ${(e.p.start / 28000).toFixed(2)} s`);
    ok(Math.abs(e.i.loud - e.l) < 1.5 && e.p.gain > 3, `the volume follows the original by itself: ${e.i.loud.toFixed(1)} / ${e.l.toFixed(1)} dB, gain ${e.p.gain}`);
    ok(e.i.samples === e.n && e.i.padded > 0 && /hening ditambahkan/.test(await text('#sndHints')), 'the length stays: ' + await text('#sndHints')); await fits('editing'); await shot('voice_2_edit');
    await click('#sndWork [data-snd=result]'); await b.until(() => document.querySelector('#sndWork [data-snd=result]').dataset.state === 'on'); ok(true, 'the result plays'); await shot('voice_3_play');
    await click('#sndWork [data-snd=orig]'); await b.until(() => document.querySelector('#sndWork [data-snd=orig]').dataset.state === 'on'); ok(await b.run(() => document.querySelector('[data-snd=result]').dataset.state === ''), 'the original next, the other one stops');
    await apply(); let m = await inMod();
    ok(m.sounds.length === 1 && /3h001_001.dspw 40432 teriakanku\.wav/.test(m.sounds[0]) && !m.edits.length, 'in the mod, same size as the original: ' + m.sounds); ok(/Suara Sanada Yukimura: Pertarungan 001/.test(m.undo.at(-1)), 'undo step: ' + m.undo.at(-1)); await shot('voice_4_in', true);
    ok(/Di mod: teriakanku/.test(await text('#sndModNote')), 'the panel says it: ' + await text('#sndModNote'));
    await click('#sndEdit [data-snd=mod]'); await b.until(() => document.querySelector('[data-snd=mod]').dataset.state === 'on'); ok(true, 'the encoded sound plays');
    // longer than the original
    await click('#sndOther'); await bring(9, { level: 0.9, name: 'panjang.wav' }); await ready(); await b.sleep(400); await ready(); ok(/terakhir dipotong/.test(await text('#sndHints')), 'longer: ' + await text('#sndHints'));
    await set('#sndGain', 20); await ready(); ok(/ditekan/.test(await text('#sndHints')) && await b.run(() => window.__studio.S.suara.open.out.info.clipped === 0), 'too loud: held back, ' + await text('#sndHints')); await shot('voice_5_long');
    // the mark for the start is dragged
    const box = await b.run(() => { const r = document.getElementById('sndCanvas').getBoundingClientRect(); return { x: r.x, y: r.y, w: r.width }; });
    await b.mouse('Moved', box.x + 2, box.y + 10); await b.mouse('Pressed', box.x + 2, box.y + 10); await b.mouse('Moved', box.x + box.w * 0.2, box.y + 10); await b.mouse('Moved', box.x + box.w * 0.4, box.y + 10); await b.mouse('Released', box.x + box.w * 0.4, box.y + 10); await ready();
    ok(Math.abs(await b.run(() => { const e = window.__studio.S.suara.open; return e.p.start / e.src.samples; }) - 0.4) < 0.02, 'the start mark can be dragged');
    await click('#sndBack'); ok(await b.run(() => { const r = document.querySelector('.snd-row'); return !r.querySelector('.chip').hidden && !document.getElementById('sndBrowse').hidden; }), 'the list marks it'); ok(/di mod: 1 suara/.test(await text('#sndCount')), await text('#sndCount'));
    await set('#sndGroup', '@new'); ok(await b.run(() => [...document.querySelectorAll('.snd-row')].filter(r => !r.hidden).length) === 1, 'filter "Yang diganti"'); await shot('voice_6_list');
    await b.run(() => window.__studio.hist.undo()); await idle(); await b.sleep(300); m = await inMod(); ok(!m.sounds.length && await b.run(() => document.querySelector('.snd-row .chip').hidden), 'undo takes it out, list too');
    await b.run(() => window.__studio.hist.redo()); await idle(); m = await inMod(); ok(m.sounds.length === 1, 'redo brings it back');
    await click('#changesBtn, [data-drawer], #changesToggle').catch(() => {}); ok(/Suara Sanada Yukimura: Pertarungan 001/.test(await text('#changesList')) && /teriakanku/.test(await text('#changesList')), 'the change list: ' + (await text('#changesList')).trim());
    await click('#changesList [data-all]'); await idle(); await b.sleep(300); m = await inMod(); ok(!m.sounds.length, '"Kembalikan asli" in the change list puts it back');
  }
  if (part === 'music') {
    await tab(); await openSound(SONG); await bring(24, { ch: 2, level: 0.4, name: 'laguku.wav' }); await ready(); await b.sleep(400); await ready(); await fits('a song'); await shot('music_1');
    ok(await b.run(() => document.getElementById('sndLoop').checked && window.__studio.S.suara.open.out.loop.start === 0), 'loops from the start by itself');
    await set('#sndFrom', 5.5); await ready(); await set('#sndEnd', 20); await ready();
    let o = await b.run(() => { const e = window.__studio.S.suara.open, o = e.out; return { l: o.loop, n: o.pcm[0].length, r: o.rate }; }); ok(o.l.start === 176000 && o.l.end === 639999 && o.n === 642048, 'loop 5,5 to 20 s: ' + JSON.stringify(o));
    await click('[data-snd=seam]'); await b.until(() => document.querySelector('[data-snd=seam]').dataset.state === 'on'); await b.sleep(1200); await shot('music_2_seam'); await b.until(() => document.querySelector('[data-snd=seam]').dataset.state === '', 9000); ok(true, 'the seam plays and stops by itself');
    await click('#sndApply'); await b.sleep(150); ok(await b.run(() => !document.getElementById('sndProg').hidden), 'progress is shown'); await shot('music_3_progress'); await click('#sndCancel'); await b.until(() => !window.__studio.S.suara.open.encoding, 9000);
    let m = await inMod(); ok(!m.sounds.length, 'cancelled: nothing in the mod');
    await apply(); m = await inMod(); ok(m.sounds.length === 1 && m.edits.join() === 'basara.arc,music.arc' && m.undo.length === 1, 'the song and both lists in one step: ' + JSON.stringify(m));
    ok((await text('#changesCount')) === '1' && !/basara\.arc/.test(await text('#changesList')), 'the change list shows the song alone');
    // the wizard: check, export, the package again
    await b.run(() => { const f = document.getElementById('metaForm'); for (const [k, v] of Object.entries({ id: 'uji-suara', name: 'Uji Suara', version: '1.0', author: 'uji' })) f.elements[k].value = v; window.__dl = []; const c = URL.createObjectURL; URL.createObjectURL = x => { if (x instanceof Blob) window.__dl.push(x); return c(x); }; HTMLAnchorElement.prototype.click = function () { }; });
    await b.run(() => window.__studio.go('mod')); await click('#checkBtn'); await b.sleep(500); await idle(); ok(/Aman/.test(await text('#checkReport')) && /Suara: 1 file/.test(await text('#checkReport')), 'Periksa: ' + (await text('#checkReport')).slice(0, 120)); await b.run(() => document.querySelector('.step[data-step=check], [data-goto=check]')?.click()); await b.sleep(300); await shot('music_4_check');
    await click('#exportBtn'); await b.sleep(300); await idle(); await click('#riivBtn'); await b.sleep(300); await idle();
    const dl = await b.run(async () => { const { unzipSync } = await import('/modstudio/vendor/fflate-0.8.2/fflate.esm.js'); const l = []; for (const x of window.__dl) l.push(Object.keys(unzipSync(new Uint8Array(await x.arrayBuffer())))); return l; });
    ok(dl.length === 2 && dl[0].some(n => /payload\/\d+\.bin/.test(n)) && dl[1].includes('sb3umods/sound/stream/bgm/data/bgm_bs001_sanada.dspw') && dl[1].includes('sb3umods/rom/jpn/basara.arc'), 'exported .sb3umod and Riivolution: ' + JSON.stringify(dl));
    if (file) { const s = await b.run(async () => { const u = new Uint8Array(await window.__dl[0].arrayBuffer()); let t = ''; for (let i = 0; i < u.length; i += 32768) t += String.fromCharCode(...u.subarray(i, i + 32768)); return btoa(t); }); (await import('node:fs')).writeFileSync(file, Buffer.from(s, 'base64')); }
    while (await b.run(() => window.__studio.hist.canUndo)) { await b.run(() => window.__studio.hist.undo()); await idle(); }
    m = await inMod(); ok(!m.sounds.length && !m.edits.length, 'undo: song and lists are the original again');
    await b.run(() => { const dt = new DataTransfer(), i = document.getElementById('openPkg'); dt.items.add(new File([window.__dl[0]], 'uji.sb3umod')); i.files = dt.files; i.dispatchEvent(new Event('change')); }); await b.sleep(500); await idle();
    m = await inMod(); ok(m.sounds.length === 1 && /dari paket uji-suara 1\.0/.test(m.sounds[0]) && m.edits.length === 2, 'opened again: ' + JSON.stringify(m));
    await b.run(() => window.__studio.go('chars')); await b.run(() => window.__studio.showTab('suara')); await openSound(SONG); ok(/dari paket uji-suara/.test(await text('#sndModNote')), 'and listed in the panel'); await click('#sndRevert'); await b.sleep(300); await idle(); m = await inMod(); ok(!m.sounds.length && !m.edits.length, '"Kembalikan asli": song and lists back');
    // a package of someone else that forgot the song lists: they follow by themselves
    await b.run(async () => { const { unzipSync, zipSync } = await import('/modstudio/vendor/fflate-0.8.2/fflate.esm.js'), z = unzipSync(new Uint8Array(await window.__dl[0].arrayBuffer())), m = JSON.parse(new TextDecoder().decode(z['mod.json'])); m.files = m.files.filter(f => f.kind === 'file'); z['mod.json'] = new TextEncoder().encode(JSON.stringify(m)); for (const k of Object.keys(z)) if (k.endsWith('.vcdiff')) delete z[k]; const dt = new DataTransfer(), i = document.getElementById('openPkg'); dt.items.add(new File([zipSync(z)], 'lain.sb3umod')); i.files = dt.files; i.dispatchEvent(new Event('change')); }); await b.sleep(500); await idle();
    m = await inMod(); ok(m.sounds.length === 1 && m.edits.join() === 'basara.arc,music.arc', 'a package without the song lists gets them: ' + JSON.stringify(m)); await click('#sndRevert'); await b.sleep(300); await idle();
    // the original's length and loop
    await bring(8, { ch: 2, name: 'pendek.wav' }); await ready(); await set('#sndSame', true); await ready(); await apply(); m = await inMod(); ok(m.sounds.length === 1 && !m.edits.length, 'same length as the original: no list changes'); await shot('music_5_same');
  }
  if (part === 'mic') {
    await tab(); await openSound(VOICE);
    const origin = `http://localhost:${port}`;
    await b.browser('Browser.setPermission', { permission: { name: 'microphone' }, setting: 'denied', origin }); await click('#sndRec'); await b.until(() => /tidak diizinkan/.test(document.getElementById('sndPickMsg').textContent), 8000); ok(true, 'refused: ' + await text('#sndPickMsg')); await fits('refused'); await shot('mic_1_refused');
    await b.browser('Browser.setPermission', { permission: { name: 'microphone' }, setting: 'granted', origin }); await click('#sndRec'); await b.until(() => /Merekam/.test(document.getElementById('sndPickMsg').textContent), 8000); await b.sleep(2200); await shot('mic_2_rec'); ok(/Merekam… 2,\d dtk/.test(await text('#sndPickMsg')), 'records: ' + await text('#sndPickMsg'));
    await click('#sndRec'); await ready(); await b.sleep(400); await ready(); const s = await b.run(() => { const e = window.__studio.S.suara.open; return { n: e.src.name, s: e.src.samples / e.src.rate, i: e.out.info }; }); ok(s.s > 1.5 && s.i.loud > -45, 'the recording is there: ' + JSON.stringify(s)); await shot('mic_3_edit');
    await apply(); ok(/rekaman mikrofon/.test((await inMod()).sounds[0] || ''), 'and goes into the mod');
    await click('#sndOther'); await click('#sndRec'); await b.until(() => /Merekam/.test(document.getElementById('sndPickMsg').textContent), 8000); await b.run(() => window.__studio.showTab('tex')); await b.sleep(300); ok(await b.run(() => !window.__studio.S.suara.open.rec), 'leaving the panel stops the microphone');
    await b.run(() => window.__studio.showTab('suara')); await b.sleep(200); ok(/Rekam$/.test(await text('#sndRec')) && /dihentikan/.test(await text('#sndPickMsg')), 'and back again the button starts a new one: ' + await text('#sndPickMsg'));
    await click('#sndRec'); await b.until(() => /Merekam/.test(document.getElementById('sndPickMsg').textContent), 8000); await b.run(() => window.__studio.go('map')); await b.sleep(400); ok(await b.run(() => !window.__studio.S.suara.open.rec), 'another view stops it too');
  }
  if (phone) {
    await b.run(() => { window.__studio.S.char = 'pl001'; }); await tab(); await lengths(); await fits('list'); await shot(part + '_1_list');
    await openSound(VOICE); await fits('one sound'); await shot(part + '_2_open'); await bring(4, { name: 'suaraku_yang_namanya_panjang_sekali_banget.wav' }); await ready(); await b.sleep(500); await ready(); await fits('editing'); await shot(part + '_3_edit');
    const box = await b.run(() => { document.getElementById('sndCanvas').scrollIntoView({ block: 'center' }); const r = document.getElementById('sndCanvas').getBoundingClientRect(); return { x: r.x, y: r.y, w: r.width }; });
    await b.touch('Start', [[box.x + 6, box.y + 12]]); await b.touch('Move', [[box.x + 40, box.y + 12]]); await b.touch('Move', [[box.x + box.w * 0.3, box.y + 12]]); await b.touch('End'); await ready(); const p = await b.run(() => { const e = window.__studio.S.suara.open; return e.p.start / e.src.samples; }); ok(Math.abs(p - 0.3) < 0.04, 'the mark follows a finger: ' + p.toFixed(2));
    await click('#sndBack'); await click('[data-kind=music]'); await b.until(() => document.querySelectorAll('.snd-row').length === 129); await fits('songs'); await openSound(SONG); await bring(12, { ch: 2, name: 'laguku.wav' }); await ready(); await b.sleep(500); await ready(); await fits('a song'); await shot(part + '_4_song'); await b.run(() => { const t = document.getElementById('tab-suara'); t.scrollTop = t.scrollHeight; }); await b.sleep(200); await shot(part + '_5_song_end');
    await b.run(() => { const s = [...document.querySelectorAll('#sndRoot button, #sndRoot input:not([type=file]), #sndRoot select')].filter(e => e.offsetParent && e.type !== 'checkbox' && !e.classList.contains('tip')).map(e => [e.id || e.textContent.trim(), Math.round(e.getBoundingClientRect().height)]).filter(x => x[1] < 32); window.__low = s; }); ok(!(await b.run(() => window.__low.length)), 'nothing is too small to tap: ' + JSON.stringify(await b.run(() => window.__low)));
  }
  if (part === 'rvz' || part === 'folder') {
    ok(await b.run(k => { const S = window.__studio.S; return k === 'rvz' ? S.game.original === true : S.game.kind === 'folder' && !S.game.has('nativeWii/sound/stream/voice/3h001/data/3h001_001.dspw'); }, part), part === 'rvz' ? 'the original disc' : 'sound/ is not read when the folder is opened');
    await b.run(() => { window.__studio.S.char = 'pl001'; }); let t = Date.now(); await tab(); await lengths(); ok(true, `voice list with lengths in ${Date.now() - t} ms: ${await text('#sndCount')}`);
    if (part === 'folder') ok(await b.run(() => document.querySelectorAll('.snd-row').length) === 4, 'the lines of the folder');
    t = Date.now(); await click('[data-kind=music]'); await b.until(n => document.querySelectorAll('.snd-row').length === n, 20000, part === 'rvz' ? 129 : 1); await lengths(); ok(true, `song list with lengths in ${Date.now() - t} ms`); await shot(part + '_1');
    await click('.snd-row [data-snd]'); await b.until(() => document.querySelector('.snd-row [data-snd]').dataset.state === 'on', 20000); ok(true, 'the original plays');
    await openSound(SONG); await bring(6, { ch: 2 }); await ready(); await apply(); const m = await inMod(); ok(m.sounds.length === 1 && m.edits.join() === 'basara.arc,music.arc', 'replaced: ' + JSON.stringify(m)); await shot(part + '_2');
    if (part === 'folder') await b.run(async () => { const r = await navigator.storage.getDirectory(); await r.removeEntry('nativeWii', { recursive: true }); });
  }
  if (part === 'formats') {
    await tab();
    for (const f of readdirSync(file).filter(x => !x.startsWith('.')).sort()) {
      await openSound(VOICE); await b.pick('#sndFile', path.resolve(file, f)); await b.sleep(300); await b.until(() => { const e = window.__studio.S.suara.open; return !e.loading; }, 20000);
      const r = await b.run(() => { const e = window.__studio.S.suara.open; return e.src ? { s: e.src.samples / e.src.rate } : { m: document.getElementById('sndPickMsg').textContent }; });
      ok(/^bad/.test(f) ? !!r.m : r.s > 1.8 && r.s < 2.3, f + ': ' + JSON.stringify(r));
    }
  }
  const errors = b.errors.filter(x => part !== 'formats' || !/tidak bisa dibaca sebagai suara/.test(x));
  ok(errors.length === 0, 'no errors in the console ' + errors.slice(0, 3).join(' | '));
} catch (e) { fails++; console.log('FAIL', e.message); try { await shot('error', true); } catch { /* gone */ } if (b.errors.length) console.log(b.errors.slice(0, 5).join('\n')); } finally { b.close(); }
console.log(fails ? `${fails} FAILED` : 'all passed');
process.exit(fails ? 1 : 0);
// formats DIR: for f in mp3 ogg wav m4a flac opus; do ffmpeg -f lavfi -i "sine=frequency=440:duration=2" DIR/tone.$f; done; echo x > DIR/bad.mp3
