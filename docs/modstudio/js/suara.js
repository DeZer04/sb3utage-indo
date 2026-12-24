// The "Suara" panel of the Karakter view: the voice lines of the character that is open, all songs, and the cutscene
// tracks. Listen to the game's own, bring in a file or record one, trim it, match the volume, set the loop of a song,
// hear the result next to the original, and put it into the mod. Decoding and encoding happen in sound-worker.js;
// sounds.js keeps S.sounds and the song lists in step. Nothing of sound/ is read before the panel is opened.
import { dspwInfo, dspwSize } from './dspw.js';
import { SOUND, MUSIC_DIR, EVENT_DIR, VOICE_GROUPS, MUSIC_GROUPS, EVENT_GROUPS, voiceDirs, nameSound } from './soundlist.js';
import { soundBytes } from './sounds.js';
import { esc, icon } from './shell.js';

const $ = id => document.getElementById(id);
const nf = (v, d = 1) => v.toLocaleString('id-ID', { minimumFractionDigits: d, maximumFractionDigits: d });
/** 3,7 dtk · 4:57 */
export const time = s => (s < 60 ? nf(s, 1) + ' dtk' : `${Math.floor(Math.round(s) / 60)}:${String(Math.round(s) % 60).padStart(2, '0')}`);
const size = n => (n < 1e6 ? Math.max(1, Math.round(n / 1024)) + ' KB' : nf(n / 1048576) + ' MB');
const LIBRARY_MAX = 64 << 20, MAX_SECONDS = 900, LONGEST = 297;                    // the longest song of the game: 4:57
const clamp = (v, a, b) => Math.max(a, Math.min(b, v));

export function initSuara({ S, sounds, toast, toastErr, afterEditToast, charName }) {
  const U = { kind: 'voice', q: '', group: '', list: [], infos: new Map(), game: null, shown: false, run: 0, top: 0 };
  let E = null;                                       // the sound that is open: see open()
  const now = path => S.sounds.get(path);

  // ---------------------------------------------------------------------------------------------- the worker
  const W = { w: null, seq: 0, calls: new Map() };
  function call(msg, move = [], onProgress = null) {
    if (!W.w) {
      W.w = new Worker(new URL('./sound-worker.js', import.meta.url), { type: 'module' });
      W.w.onmessage = ({ data: d }) => {
        const c = W.calls.get(d.id);
        if (!c) return;
        if (d.progress !== undefined) { c.onProgress && c.onProgress(d.progress); return; }
        W.calls.delete(d.id);
        if (d.error) c.rej(new Error(d.error)); else c.res(d);
      };
      W.w.onerror = e => { for (const c of W.calls.values()) c.rej(new Error('Pengolah suara berhenti: ' + (e.message || 'tidak diketahui'))); W.calls.clear(); W.w.terminate(); W.w = null; };
    }
    return new Promise((res, rej) => { const id = ++W.seq; W.calls.set(id, { res, rej, onProgress }); W.w.postMessage({ id, ...msg }, move); });
  }

  // ---------------------------------------------------------------------------------------------- playing (one at a time)
  const P = { ctx: null, node: null, id: null, raf: 0 };
  function quiet() {
    if (P.node) { P.node.onended = null; try { P.node.stop(); } catch { /* not started */ } P.node.disconnect(); }
    P.node = null; P.id = null; P.want = null; cancelAnimationFrame(P.raf);
    paintPlay();
    if (E) draw();
  }
  /** snd: {pcm: [Int16Array], rate, loop}; from / until in samples; loop: keep going round */
  function play(id, snd, { from = 0, seconds = 0, loop = false } = {}) {
    quiet();
    const c = P.ctx, n = snd.pcm[0].length, b = c.createBuffer(snd.pcm.length, n, snd.rate);
    snd.pcm.forEach((x, k) => { const d = b.getChannelData(k); for (let i = 0; i < n; i++) d[i] = x[i] / 32768; });
    const s = c.createBufferSource();
    s.buffer = b;
    if (loop && snd.loop) { s.loop = true; s.loopStart = snd.loop.start / snd.rate; s.loopEnd = (snd.loop.end + 1) / snd.rate; }
    s.connect(c.destination);
    s.onended = () => { if (P.node === s) quiet(); };
    s.start(0, from / snd.rate);
    if (seconds) s.stop(c.currentTime + seconds);
    Object.assign(P, { node: s, id, t0: c.currentTime, from, rate: snd.rate, loop: s.loop ? snd.loop : null, n });
    paintPlay();
    const tick = () => { if (P.node !== s) return; if (E && E.src && (id === 'result' || id === 'seam')) draw(); P.raf = requestAnimationFrame(tick); };
    tick();
  }
  /** where the playing sound is, in samples */
  function place() {
    if (!P.node) return -1;
    let t = P.from + (P.ctx.currentTime - P.t0) * P.rate;
    if (P.loop && t > P.loop.end) t = P.loop.start + (t - P.loop.start) % (P.loop.end + 1 - P.loop.start);
    return Math.min(t, P.n);
  }
  /** a play button was pressed: stops when it is this one, else gets the sound and plays it */
  async function toggle(id, get, opt = {}) {
    if (P.id === id || P.want === id) { quiet(); return; }
    quiet();
    if (!P.ctx) P.ctx = new (window.AudioContext || window.webkitAudioContext)();
    P.ctx.resume();                                       // inside the click, or iOS stays silent
    P.want = id; paintPlay();
    try {
      const snd = await get();
      if (P.want === id && snd) { P.want = null; play(id, snd, typeof opt === 'function' ? opt(snd) : opt); }
    } catch (e) { P.want = null; paintPlay(); toastErr(e, 'Suara tidak bisa diputar'); }
  }
  function paintPlay() {
    for (const b of $('sndRoot').querySelectorAll('[data-snd]')) {
      const on = b.dataset.snd === P.id, wait = b.dataset.snd === P.want;
      if (b.dataset.state === (on ? 'on' : wait ? 'wait' : '')) continue;
      b.dataset.state = on ? 'on' : wait ? 'wait' : '';
      b.querySelector('svg').outerHTML = icon(on ? 'square' : wait ? 'loader-circle' : 'play');
      b.setAttribute('aria-pressed', String(on));
    }
  }
  const decode = async bytes => call({ type: 'decode', bytes });
  const gameSound = async path => { const b = await S.game.read(path); if (!b) throw new Error('File suara tidak ada di game.'); return decode(b); };

  // ---------------------------------------------------------------------------------------------- the list
  const KINDS = [['voice', 'Suara karakter'], ['music', 'Musik'], ['event', 'Cutscene']];
  function shell() {
    $('sndRoot').innerHTML = `
<div id="sndBrowse" class="snd-root">
  <p class="xs muted">Dengarkan suara game, lalu ganti dengan file atau rekamanmu sendiri. <button class="tip" type="button" data-tip="Belum bisa di sini, menyusul: bunyi efek dan teriakan pendek saat menyerang, suara karakter yang lebih panjang dari aslinya, dan suara tambahan baru."></button></p>
  <div class="seg row" role="group" aria-label="Jenis suara">${KINDS.map(([k, t]) => `<button type="button" class="btn ghost sm" data-kind="${k}" aria-pressed="${k === U.kind}">${t}</button>`).join('')}</div>
  <div class="snd-find"><input id="sndQ" type="search" placeholder="Cari nama atau nomor…" aria-label="Cari suara"><select id="sndGroup" aria-label="Kelompok suara"></select></div>
  <p class="xs muted" id="sndCount" aria-live="polite"></p>
  <div id="sndList" class="snd-list"></div>
</div>
<div id="sndEdit" class="snd-root" hidden></div>`;
    $('sndRoot').querySelectorAll('[data-kind]').forEach(b => { b.onclick = () => { if (U.kind === b.dataset.kind) return; U.kind = b.dataset.kind; U.group = ''; U.q = $('sndQ').value = ''; load().catch(toastErr); }; });
    $('sndQ').oninput = () => { U.q = $('sndQ').value; filter(); };
    $('sndGroup').onchange = () => { U.group = $('sndGroup').value; filter(); };
    $('sndList').onclick = e => {
      const row = e.target.closest('.snd-row');
      if (!row) return;
      const it = U.list[+row.dataset.i];
      if (e.target.closest('[data-snd]')) toggle('row:' + it.path, () => (now(it.path) ? decode(now(it.path).data) : gameSound(it.path)));
      else open(it.path);
    };
  }
  /** the paths of the group that is shown */
  async function paths() {
    const names = async (dir, take = () => true) => { await S.game.indexDir(dir); return S.game.list(dir).filter(f => !f.dir && /\.dspw$/i.test(f.name) && take(f.name)).map(f => dir + '/' + f.name); };
    if (U.kind === 'music') return names(MUSIC_DIR);
    if (U.kind === 'event') return names(EVENT_DIR);
    return S.char ? (await Promise.all(voiceDirs(S.char).map(v => names(v.dir, v.take)))).flat() : [];
  }
  async function load() {
    if (!$('sndRoot').firstElementChild) shell();
    if (U.game !== S.game) { U.game = S.game; U.infos.clear(); }
    const run = ++U.run, order = { voice: VOICE_GROUPS, music: MUSIC_GROUPS, event: EVENT_GROUPS }[U.kind];
    $('sndRoot').querySelectorAll('[data-kind]').forEach(b => b.setAttribute('aria-pressed', String(b.dataset.kind === U.kind)));
    U.list = [];
    if (!S.game || (U.kind === 'voice' && !S.char)) { $('sndGroup').hidden = true; $('sndCount').textContent = ''; $('sndList').innerHTML = `<p class="small muted">${S.game ? 'Pilih karakter dulu, nanti suaranya tampil di sini. Musik dan cutscene bisa langsung dibuka.' : 'Buka file game dulu.'}</p>`; return; }
    $('sndCount').textContent = 'Membaca daftar suara…';
    const list = (await paths()).map(path => ({ path, ...nameSound(path, charName) }));
    if (run !== U.run) return;
    list.forEach((it, i) => { it.rank = order.indexOf(it.group) * 1e5 + i; });
    U.list = list.sort((a, b) => a.rank - b.rank);
    const groups = order.filter(g => list.some(it => it.group === g)), mine = U.kind === 'event' && S.char && list.some(it => it.pl === S.char);
    $('sndGroup').hidden = !list.length;
    $('sndGroup').innerHTML = '<option value="">Semua</option>' + (mine ? `<option value="@mine">Cerita ${esc(charName(S.char))}</option>` : '') + groups.map(g => `<option>${esc(g)}</option>`).join('') + '<option value="@new">Yang diganti</option>';
    $('sndGroup').value = [...$('sndGroup').options].some(o => o.value === U.group) ? U.group : (U.group = '');
    let last = '';
    $('sndList').innerHTML = !list.length ? `<p class="small muted">${U.kind === 'voice' && (await hasSound()) ? `${esc(charName(S.char))} tidak punya suara bicara di game ini.` : 'Folder <b>sound</b> tidak ada di folder game yang dibuka. Buka file RVZ/ISO, atau ekstrak lagi seluruh isi disc.'}</p>`
      : U.list.map((it, i) => {
        const h = it.group === last ? '' : `<h4 data-g="${esc(it.group)}">${esc(it.group)}</h4>`;
        last = it.group;
        return `${h}<div class="snd-row" data-i="${i}"><button class="iconbtn" type="button" data-snd="row:${esc(it.path)}" aria-label="Putar ${esc(it.title)}" aria-pressed="false">${icon('play')}</button>` +
          `<button class="snd-open" type="button"><b>${esc(it.title)}</b><span class="xs muted"><span class="mono">${esc(it.file)}</span><span data-len></span></span></button><span class="chip ok" hidden>diganti</span></div>`;
      }).join('');
    marks(); filter(); paintPlay();
    lengths(run).catch(e => console.warn(e));
  }
  const hasSound = async () => { await S.game.indexDir(MUSIC_DIR); return S.game.list(MUSIC_DIR).length > 0; };
  const rowOf = i => $('sndList').querySelector(`[data-i="${i}"]`);
  /** the lengths come from the first bytes of each file, a few at a time */
  const showLen = (it, i) => { const f = now(it.path)?.info || U.infos.get(it.path), r = f && rowOf(i); if (r) r.querySelector('[data-len]').textContent = ' · ' + time(f.seconds); };
  async function lengths(run) {
    const need = U.list.map((it, i) => [it, i]).filter(([it]) => !U.infos.has(it.path));
    for (let k = 0; k < need.length; k += 48) {
      const part = need.slice(k, k + 48), heads = await S.game.peek(part.map(([it]) => it.path), 0x80);
      if (run !== U.run) return;
      for (const [it, i] of part) { const f = dspwInfo(heads[it.path]); if (f) { U.infos.set(it.path, f); showLen(it, i); } }
    }
  }
  /** which sounds are replaced, and how long they are now */
  function marks() {
    U.list.forEach((it, i) => { const c = rowOf(i)?.querySelector('.chip'); if (c) c.hidden = !now(it.path); showLen(it, i); });
  }
  function filter() {
    const q = U.q.trim().toLowerCase(), g = U.group, seen = new Set();
    let n = 0;
    U.list.forEach((it, i) => {
      // "001" means the line, not the character's own number in every file name
      const on = (!q || (it.title + ' ' + (/_|\D\d|\d\D/.test(q) ? it.file : it.file.replace(/^3[hs]\d{3}_/, ''))).toLowerCase().includes(q)) && (!g || (g === '@new' ? !!now(it.path) : g === '@mine' ? it.pl === S.char : it.group === g));
      const r = rowOf(i);
      if (r) r.hidden = !on;
      if (on) { n++; seen.add(it.group); }
    });
    $('sndList').querySelectorAll('h4').forEach(h => { h.hidden = !seen.has(h.dataset.g); });
    const all = S.sounds.size, b = soundBytes(S);
    $('sndCount').innerHTML = !U.list.length ? '' : `${U.kind === 'voice' ? esc(charName(S.char)) + ' · ' : ''}${n === U.list.length ? n : `${n} dari ${U.list.length}`} ${{ voice: 'suara', music: 'lagu', event: 'trek' }[U.kind]}` + (all ? ` · di mod: ${all} suara, ${size(b)}` : '') +
      (b > LIBRARY_MAX * 0.85 ? `<br><b class="w">Batas Mod Library ${LIBRARY_MAX >> 20} MB. ${b > LIBRARY_MAX ? 'Mod ini sudah terlalu besar untuk dikirim: kurangi atau perpendek lagunya.' : 'Sudah hampir penuh.'}</b>` : '');
  }

  // ---------------------------------------------------------------------------------------------- one sound
  async function open(path) {
    quiet();
    U.top = $('tab-suara').scrollTop;
    const e = E = { path, ...nameSound(path, charName), info: null, orig: null, src: null, p: null, out: null, run: 0, encoding: false, rec: null };
    $('sndBrowse').hidden = true; $('sndEdit').hidden = false; $('tab-suara').scrollTop = 0;
    $('sndEdit').innerHTML = '<p class="small muted">Membaca suara…</p>';
    try {
      const b = await S.game.read(path);
      if (E !== e) return;
      if (!b) throw new Error('File suara tidak ada di game.');
      e.info = dspwInfo(b);
      if (!e.info) throw new Error('File suara ini rusak di folder game-mu, jadi tidak bisa dibuka.');
      editor();
      e.orig = await decode(b);
      if (E === e) state();
    } catch (err) { if (E === e) { toastErr(err); close(); } }
  }
  function close() {
    quiet(); stopRec(true);
    if (W.w) W.w.postMessage({ type: 'drop' });
    E = null;
    $('sndEdit').hidden = true; $('sndEdit').innerHTML = ''; $('sndBrowse').hidden = false;
    marks(); filter();
    $('tab-suara').scrollTop = U.top;
  }
  const fixed = () => E.kind !== 'music' || E.p.same;
  /** what the worker is asked to make */
  const params = () => ({ start: E.p.start, end: E.p.end, gain: E.p.gain, smooth: E.p.smooth, length: fixed() ? E.info.samples : null, loop: fixed() ? E.info.loop : null, loopFrom: !fixed() && E.p.loopOn ? E.p.from : null });

  const btn = (id, text, cls = 'quiet') => `<button class="btn ${cls} sm" type="button" data-snd="${id}" aria-pressed="false">${icon('play')}${text}</button>`;
  function editor() {
    const i = E.info, music = E.kind === 'music';
    $('sndEdit').innerHTML = `
<div class="row"><button class="btn ghost sm" type="button" id="sndBack">${icon('chevron-left')}Daftar suara</button></div>
<div class="snd-title"><h3>${esc(E.title)}</h3><p class="xs muted">${music ? 'Musik' : E.kind === 'event' ? 'Cutscene' : esc(E.owner ? charName(E.owner) : 'Suara')} · <span class="mono">${esc(E.file)}</span> · ${time(i.seconds)} · ${i.channels > 1 ? 'stereo' : 'mono'}${i.loop ? ` · berulang dari ${time(i.loop.start / i.rate)}` : ''}</p></div>
${E.group === VOICE_GROUPS[6] ? '<p class="small w">Tidak ada bagian game yang kami temukan memakai suara ini, jadi penggantinya mungkin tidak pernah terdengar.</p>' : ''}
<div class="row" id="sndTop"><span id="sndOrig">${btn('orig', 'Dengar aslinya')}</span><span id="sndInMod" class="row" hidden>${btn('mod', 'Dengar di mod')}<button class="btn ghost sm" type="button" id="sndRevert">${icon('rotate-ccw')}Kembalikan asli</button></span></div>
<p class="xs muted" id="sndModNote" hidden></p>
<section class="m3d-sec" aria-labelledby="sndNewT">
  <h3 id="sndNewT">Suara baru</h3>
  <div id="sndPick">
    <div class="snd-drop" id="sndDrop"><div class="row"><label class="btn quiet sm file">${icon('upload')}Pilih file<input id="sndFile" type="file" accept="audio/*,.mp3,.ogg,.oga,.opus,.wav,.m4a,.aac,.flac"></label>
      <button class="btn quiet sm" type="button" id="sndRec">${icon('mic')}Rekam</button></div><span class="xs muted">atau seret file ke sini: MP3, OGG, WAV, M4A, FLAC</span></div>
    <p class="small" id="sndPickMsg" role="status"></p>
    <p class="xs muted">${music ? 'Panjang lagu bebas, titik ulangnya bisa diatur.' : `Panjangnya tetap ${time(i.seconds)}: yang lebih pendek ditambah hening, yang lebih panjang dipotong.`}</p>
    <p class="xs muted">Pakai suara dan lagu buatanmu sendiri, atau yang sudah diizinkan pemiliknya. Lagu dan suara orang lain tanpa izin tidak diterima di Mod Library.</p>
  </div>
  <div id="sndWork" hidden></div>
</section>`;
    $('sndBack').onclick = close;
    $('sndRevert').onclick = async () => { try { quiet(); await sounds.revert(E.path); toast('Suara asli dikembalikan.'); state(); } catch (e) { toastErr(e); } };
    $('sndFile').onchange = e => { const f = e.target.files[0]; e.target.value = ''; if (f) bring(f); };
    $('sndRec').onclick = () => (E.rec ? stopRec() : startRec());
    state();
  }
  /** the lines that say what the mod holds now */
  function state() {
    if (!E || !$('sndInMod')) return;
    const m = now(E.path);
    $('sndInMod').hidden = !m; $('sndOrig').hidden = !!E.src;            // while editing, the original's button is next to the result's
    $('sndTop').hidden = !m && !!E.src;
    $('sndModNote').hidden = !m;
    if (m) $('sndModNote').innerHTML = `<b>Di mod:</b> ${esc(m.note || 'suara baru')} · ${size(m.data.length)}`;
    paintPlay();
  }
  const say = (text, cls = '') => { const m = $('sndPickMsg'); if (m) { m.textContent = text; m.className = 'small ' + cls; } };

  // ---------------------------------------------------------------------------------------------- bringing a sound in
  /** seconds of a file without decoding it (0 = the browser can't tell) */
  const howLong = file => new Promise(res => {
    const a = new Audio(), url = URL.createObjectURL(file), end = v => { clearTimeout(t); URL.revokeObjectURL(url); a.removeAttribute('src'); res(v); }, t = setTimeout(() => end(0), 4000);
    a.preload = 'metadata'; a.onloadedmetadata = () => end(Number.isFinite(a.duration) ? a.duration : 0); a.onerror = () => end(0); a.src = url;
  });
  async function bring(file, mic = false) {
    const e = E;
    if (!e || !e.info || e.loading) return;
    quiet(); e.loading = true;
    say('Membaca suara…');
    try {
      if (file.size > 200e6) throw new Error('File ini terlalu besar. Potong dulu, atau simpan sebagai MP3.');
      const secs = mic ? 0 : await howLong(file);
      if (secs > MAX_SECONDS) throw new Error(`File ini ${time(secs)}, terlalu panjang. Potong dulu sampai di bawah ${MAX_SECONDS / 60} menit.`);
      const rate = e.info.rate, raw = await file.arrayBuffer(), Off = window.OfflineAudioContext || window.webkitOfflineAudioContext;
      let ctx, buf;
      try { ctx = new Off(1, 1, rate); } catch { ctx = new Off(1, 1, 48000); }       // old browsers want at least 44.1 kHz
      try { buf = await ctx.decodeAudioData(raw); } catch { throw new Error(mic ? 'Rekaman ini tidak bisa dibaca. Coba rekam lagi.' : 'File ini tidak bisa dibaca sebagai suara. Coba simpan sebagai MP3 atau WAV.'); }
      if (E !== e) return;
      const ch = Array.from({ length: buf.numberOfChannels }, (_, c) => buf.getChannelData(c).slice());
      const from = buf.sampleRate;
      buf = null;
      const src = await call({ type: 'source', ch, from, rate, channels: e.info.channels }, ch.map(x => x.buffer));
      if (E !== e) return;
      const talk = mic || e.kind === 'voice', trim = talk && src.range.end - src.range.start < src.samples;
      e.src = { ...src, name: file.name || 'rekaman', trimmed: trim };
      e.p = { start: trim ? src.range.start : 0, end: trim ? src.range.end : src.samples, gain: 0, smooth: true, same: false, loopOn: !!e.info.loop, from: trim ? src.range.start : 0 };
      if (!e.orig) e.orig = await decode(await S.game.read(e.path));
      if (E !== e) return;
      work();
      await match(true);
    } catch (err) { if (E === e) { say(err.message, 'e'); console.warn(err); } } finally { e.loading = false; }
  }
  async function startRec() {
    const e = E;
    if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia || typeof MediaRecorder !== 'function') { say('Browser ini tidak bisa merekam. Rekam dengan aplikasi lain, lalu pilih filenya.', 'e'); return; }
    quiet(); say('Izinkan mikrofon di jendela kecil dari browser…');
    let stream;
    try { stream = await navigator.mediaDevices.getUserMedia({ audio: { echoCancellation: false, noiseSuppression: true, autoGainControl: true } }); } catch (err) {
      say(err.name === 'NotFoundError' ? 'Mikrofon tidak ditemukan. Colokkan mikrofon, atau pilih file suara.'
        : err.name === 'NotReadableError' ? 'Mikrofon sedang dipakai aplikasi lain. Tutup aplikasi itu, lalu coba lagi.'
          : 'Mikrofon tidak diizinkan. Kalau mau merekam, izinkan mikrofon untuk situs ini di pengaturan browser, lalu tekan Rekam lagi. Atau pilih file suara.', 'e');
      return;
    }
    if (E !== e) { stream.getTracks().forEach(t => t.stop()); return; }
    const rec = new MediaRecorder(stream), parts = [], t0 = performance.now(), max = e.kind === 'music' ? 600 : Math.max(20, e.info.seconds * 3);
    e.rec = { rec, stream, drop: false };
    rec.ondataavailable = x => { if (x.data.size) parts.push(x.data); };
    rec.onstop = () => {
      clearInterval(timer); stream.getTracks().forEach(t => t.stop());
      const drop = e.rec && e.rec.drop;
      e.rec = null;
      if (E !== e) return;
      $('sndRec').innerHTML = icon('mic') + 'Rekam';
      if (drop) { say('Rekaman dihentikan. Tekan Rekam untuk mengulang.'); return; }
      const blob = new Blob(parts, { type: rec.mimeType });
      if (blob.size) { blob.name = 'rekaman mikrofon'; bring(blob, true); } else say('Rekamannya kosong. Coba lagi.', 'e');
    };
    rec.start();
    $('sndRec').innerHTML = icon('square') + 'Selesai';
    const tick = () => { const s = (performance.now() - t0) / 1000; say(`Merekam… ${time(s)}${e.kind === 'music' ? '' : ` (aslinya ${time(e.info.seconds)})`}`); if (s > max) stopRec(); }, timer = setInterval(tick, 100);
    tick();
  }
  function stopRec(drop = false) {
    const r = E && E.rec;
    if (!r) return;
    r.drop = drop;
    if (r.rec.state !== 'inactive') r.rec.stop(); else r.stream.getTracks().forEach(t => t.stop());
  }

  // ---------------------------------------------------------------------------------------------- editing it
  const secs = s => +(s / E.src.rate).toFixed(3);
  function work() {
    const music = E.kind === 'music';
    $('sndPick').hidden = true;
    const w = $('sndWork');
    w.hidden = false;
    w.innerHTML = `
<div class="snd-src"><span class="grow small"><b>${esc(E.src.name)}</b> <span class="muted">${time(E.src.samples / E.src.rate)}</span></span><button class="btn ghost sm" type="button" id="sndOther">Ganti file</button></div>
<div class="snd-wave"><canvas id="sndCanvas" height="104" role="img" aria-label="Gambar suara baru dengan titik mulai dan akhir"></canvas></div>
<div class="row">${btn('result', 'Dengar hasil')}${btn('orig', 'Aslinya', 'ghost')}${music ? `<span id="sndSeamBtn">${btn('seam', 'Sambungan ulang', 'ghost')}</span>` : ''}</div>
<div class="m3d-grid"><label>Mulai (detik) <input id="sndStart" type="number" min="0" step="0.01" inputmode="decimal"></label><label>Akhir (detik) <input id="sndEnd" type="number" min="0" step="0.01" inputmode="decimal"></label></div>
<div class="row"><button class="btn ghost sm" type="button" id="sndTrim">${icon('scissors')}Buang hening</button></div>
<label>Volume <output id="sndGainOut"></output><input id="sndGain" type="range" min="-24" max="24" step="0.5"></label>
<div class="row"><button class="btn ghost sm" type="button" id="sndMatch">${icon('volume-2')}Samakan volume dengan aslinya</button></div>
${music ? `<div class="snd-loop"><label class="chk"><input id="sndLoop" type="checkbox"> Lagu berulang terus <button class="tip" type="button" data-tip="Lagu diputar dari Mulai sampai Akhir, lalu lompat ke titik Ulang dari dan main lagi sampai Akhir, terus begitu. Tekan Sambungan ulang untuk mendengar lompatannya."></button></label>
  <div id="sndLoopBox" class="m3d-grid"><label>Ulang dari (detik) <input id="sndFrom" type="number" min="0" step="0.01" inputmode="decimal"></label></div>
  <label class="chk" id="sndSmoothRow"><input id="sndSmooth" type="checkbox"> Haluskan sambungan ulang</label>
  <label class="chk"><input id="sndSame" type="checkbox"> Panjang dan titik ulang sama dengan lagu asli <button class="tip" type="button" data-tip="Dua mod yang masing-masing mengubah panjang lagu tidak bisa dipakai bersamaan: daftar lagunya saling menimpa. Dengan panjang yang sama, mod ini aman dipakai bareng mod musik lain."></button></label></div>` : ''}
<div id="sndHints" class="small snd-hints" aria-live="polite"></div>
<div class="row"><button class="btn primary sm" type="button" id="sndApply">${icon('check')}Pakai di mod</button><span class="xs muted" id="sndSize"></span></div>
<div id="sndProg" class="progress" hidden><progress max="1" value="0" aria-label="Kemajuan"></progress><div class="row"><span class="xs" id="sndProgT">Menyimpan suara…</span><button class="btn ghost sm" type="button" id="sndCancel">Batal</button></div></div>`;
    const num = (id, set) => { $(id).onchange = () => { const v = parseFloat($(id).value); if (Number.isFinite(v)) set(Math.round(v * E.src.rate)); changed(); }; };
    num('sndStart', v => { E.p.start = clamp(v, 0, E.p.end - 100); });
    num('sndEnd', v => { E.p.end = clamp(v, E.p.start + 100, E.src.samples); });
    if (music) {
      num('sndFrom', v => { E.p.from = v; });
      $('sndLoop').onchange = () => { E.p.loopOn = $('sndLoop').checked; changed(); };
      $('sndSmooth').onchange = () => { E.p.smooth = $('sndSmooth').checked; changed(); };
      $('sndSame').onchange = () => { E.p.same = $('sndSame').checked; changed(); };
    }
    $('sndGain').oninput = () => { E.p.gain = +$('sndGain').value; changed(); };
    $('sndMatch').onclick = () => match();
    $('sndTrim').onclick = () => { E.p.start = E.src.range.start; E.p.end = E.src.range.end; changed(); };
    $('sndOther').onclick = () => { quiet(); E.src = null; E.out = null; w.hidden = true; w.innerHTML = ''; $('sndPick').hidden = false; say(''); state(); };
    $('sndApply').onclick = apply;
    $('sndCancel').onclick = () => W.w && W.w.postMessage({ type: 'cancel' });
    drag($('sndCanvas'));
    state(); changed();
  }
  /** a setting changed: the fields, the drawing, and a new result a moment later */
  function changed() {
    const { p, src } = E;
    if (P.id === 'result' || P.id === 'seam') quiet();
    p.from = clamp(p.from, p.start, Math.max(p.start, p.end - 100));
    $('sndStart').value = secs(p.start); $('sndEnd').value = secs(p.end);
    $('sndGain').value = p.gain; $('sndGainOut').textContent = (p.gain > 0 ? '+' : '') + nf(p.gain) + ' dB';
    if (E.kind === 'music') {
      $('sndFrom').value = secs(p.from); $('sndLoop').checked = p.same ? !!E.info.loop : p.loopOn; $('sndLoop').disabled = p.same; $('sndSmooth').checked = p.smooth; $('sndSame').checked = p.same;
      $('sndLoopBox').hidden = $('sndSmoothRow').hidden = p.same || !p.loopOn; $('sndSeamBtn').hidden = p.same ? !E.info.loop : !p.loopOn;
    }
    $('sndSize').textContent = `± ${size(dspwSize(fixed() ? E.info.samples : p.end - p.start, E.info.channels))} di mod`;
    E.out = null; draw();
    clearTimeout(E.timer);
    E.timer = setTimeout(() => { if (E && E.src === src) result().catch(e => toastErr(e)); }, 250);
  }
  /** the finished sound for the settings as they are */
  async function result() {
    const e = E;
    clearTimeout(e.timer);
    if (e.out) return e.out;
    const run = ++e.run, r = await call({ type: 'render', p: params() });
    if (E !== e || !e.src) return null;
    if (run !== e.run) return e.out || result();
    e.out = { ...r, rate: e.src.rate };
    hints();
    return e.out;
  }
  function hints() {
    const o = E.out, i = o.info, l = [], music = E.kind === 'music', rate = E.src.rate;
    if (E.src.trimmed && E.p.start === E.src.range.start && E.p.end === E.src.range.end) l.push(['', 'Hening di awal dan akhir sudah dibuang.']);
    if (i.cut) l.push(['w', `Lebih panjang dari aslinya: ${time(i.cut / rate)} terakhir dipotong. Geser Mulai kalau mau bagian lain.`]);
    if (i.padded > rate / 20) l.push(['', `Lebih pendek dari aslinya: ${time(i.padded / rate)} hening ditambahkan di akhir.`]);
    if (i.limited > 6) l.push(['w', `Volumenya terlalu tinggi: bagian keras ditekan ${nf(i.limited, 0)} dB supaya tidak pecah. Turunkan sedikit kalau terdengar aneh.`]);
    if (i.loud < -50) l.push(['w', 'Hampir tidak ada suara di bagian ini.']);
    else if (E.orig && E.orig.loud > -60 && Math.abs(i.loud - E.orig.loud) > 6) l.push(['w', `Jauh lebih ${i.loud > E.orig.loud ? 'keras' : 'pelan'} dari aslinya. Tekan Samakan volume.`]);
    if (music && o.loop && (o.loop.end - o.loop.start) / rate < 8.5) l.push(['w', `Bagian yang diulang hanya ${time((o.loop.end - o.loop.start) / rate)}. Lagu asli mengulang paling pendek setengah menit, yang sependek ini belum dicoba.`]);
    if (music && !E.p.same && i.seconds > LONGEST + 1) l.push(['w', `Lebih panjang dari lagu terpanjang di game (${time(LONGEST)}). Belum dicoba, jadi tes dulu di game.`]);
    $('sndHints').innerHTML = l.map(([c, t]) => `<div class="${c}">${esc(t)}</div>`).join('');
  }
  /** the volume that makes the used part as loud as the original */
  async function match(quietly = false) {
    const e = E;
    if (!e.orig) return;
    const s = await call({ type: 'level', start: e.p.start, end: Math.min(e.p.end, e.p.start + (fixed() ? e.info.samples : 1 / 0)) });
    if (E !== e || !e.src) return;
    if (e.orig.loud < -60 || s.loud < -80) { if (!quietly) toast(s.loud < -80 ? 'Bagian ini hening.' : 'Suara aslinya hampir hening, jadi tidak bisa disamakan.'); return; }
    e.p.gain = clamp(Math.round((e.orig.loud - s.loud) * 2) / 2, -24, 24);
    changed();
  }

  // ---------------------------------------------------------------------------------------------- the drawing
  let colours = null;
  new MutationObserver(() => { colours = null; if (E && E.src) draw(); }).observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme'] });
  function draw() {
    const c = $('sndCanvas');
    if (!c || !E || !E.src) return;
    const box = c.parentElement.clientWidth, dpr = Math.min(3, window.devicePixelRatio || 1), H = 104;
    if (c.width !== Math.round(box * dpr)) { c.width = Math.round(box * dpr); c.height = Math.round(H * dpr); c.style.height = H + 'px'; }
    if (!colours) { const s = getComputedStyle(c), v = n => s.getPropertyValue(n).trim(); colours = { new: v('--crimson'), old: v('--muted'), line: v('--line-strong') || v('--line'), loop: v('--gold'), bg: v('--surface-2'), ink: v('--ink') }; }
    const g = c.getContext('2d'), { p, src } = E, N = src.samples, x = s => s / N * box, mid = H / 2, amp = mid - 12, gain = 10 ** (p.gain / 20), K = colours;
    g.setTransform(dpr, 0, 0, dpr, 0, 0); g.clearRect(0, 0, box, H);
    const last = fixed() ? Math.min(p.end, p.start + E.info.samples) : p.end;
    const bars = (pk, a, b, scale, colour, alpha) => { const n = pk.length / 2, w = (b - a) / n; g.fillStyle = colour; g.globalAlpha = alpha; for (let i = 0; i < n; i++) { const hi = Math.min(1, pk[i * 2 + 1] * scale), lo = Math.max(-1, pk[i * 2] * scale); g.fillRect(a + i * w, mid - hi * amp, Math.max(0.6, w), Math.max(1, (hi - lo) * amp)); } g.globalAlpha = 1; };
    // the original behind, where it would play
    if (fixed() && E.orig) bars(E.orig.peaks, x(p.start), x(p.start + E.info.samples), 1, K.old, 0.35);
    bars(src.peaks, 0, box, gain, K.new, 0.85);
    g.fillStyle = K.bg; g.globalAlpha = 0.78; g.fillRect(0, 0, x(p.start), H); g.fillRect(x(last), 0, box - x(last), H); g.globalAlpha = 1;
    g.strokeStyle = K.line; g.beginPath(); g.moveTo(0, mid); g.lineTo(box, mid); g.stroke();
    const mark = (s, colour, top) => { const q = clamp(x(s), 1, box - 1); g.fillStyle = colour; g.fillRect(q - 1, 0, 2, H); g.beginPath(); const y = top ? 0 : H, d = top ? 1 : -1; g.moveTo(q - 7, y); g.lineTo(q + 7, y); g.lineTo(q, y + d * 11); g.fill(); };
    mark(p.start, K.ink, true); mark(p.end, K.ink, true);
    if (E.kind === 'music' && !p.same && p.loopOn) mark(p.from, K.loop, false);
    if (P.id === 'result' || P.id === 'seam') { g.fillStyle = K.ink; g.fillRect(x(p.start + place()) - 0.5, 0, 1.5, H); }
  }
  /** the marks can be dragged; a click elsewhere plays from there */
  function drag(c) {
    let on = null, moved = false, x0 = 0;
    const at = e => { const r = c.getBoundingClientRect(); return { x: e.clientX - r.left, y: e.clientY - r.top, w: r.width }; };
    c.onpointerdown = e => {
      const { x, y, w } = at(e), { p, src } = E, X = s => s / src.samples * w, near = e.pointerType === 'touch' ? 26 : 12;
      const hs = [['start', p.start], ['end', p.end], ...(E.kind === 'music' && !p.same && p.loopOn ? [['from', p.from]] : [])].map(([k, s]) => [k, Math.abs(X(s) - x) + ((k === 'from') === (y > c.clientHeight / 2) ? 0 : 6)]).sort((a, b) => a[1] - b[1]);
      on = hs[0][1] < near ? hs[0][0] : null; moved = false; x0 = x;
      c.setPointerCapture(e.pointerId);
    };
    c.onpointermove = e => {
      const { x, w } = at(e);
      if (!e.buttons || Math.abs(x - x0) < 3 && !moved) return;
      moved = true;
      if (!on) return;
      const s = clamp(Math.round(x / w * E.src.samples), 0, E.src.samples), p = E.p;
      if (on === 'start') p.start = Math.min(s, p.end - 100); else if (on === 'end') p.end = Math.max(s, p.start + 100); else p.from = s;
      changed();
    };
    c.onpointerup = e => {
      const { x, w } = at(e);
      if (moved || on) { on = null; return; }
      const s = Math.round(x / w * E.src.samples) - E.p.start;
      quiet();
      if (s >= 0) toggle('result', result, o => ({ from: Math.min(s, o.pcm[0].length - 1), loop: true }));
    };
  }
  new ResizeObserver(() => { if (E && E.src) draw(); }).observe($('sndRoot'));

  // ---------------------------------------------------------------------------------------------- into the mod
  async function apply() {
    const e = E;
    if (e.encoding) return;
    quiet(); e.encoding = true;
    $('sndApply').disabled = true; $('sndProg').hidden = false;
    const bar = $('sndProg').querySelector('progress'), { p, src } = e, lp = !fixed() && p.loopOn, own = params(), used = (p.end - p.start) / src.rate, back = (p.from - p.start) / src.rate;
    $('sndOther').disabled = true;
    try {
      const r = await call({ type: 'encode', p: own }, [], v => { bar.value = v; });
      if (r.cancelled || E !== e) { if (E === e) toast('Dibatalkan. Suara di mod tidak berubah.'); return; }
      const note = `${src.name} · ${time(lp ? used : r.info.seconds)}${lp ? `, berulang dari ${back < 0.05 ? 'awal' : time(back)}` : ''}`;
      const inMod = await sounds.put(e.path, r.bytes, note);
      e.done = r.snr;
      if (inMod) afterEditToast(sounds.line(e.path)); else toast('Hasilnya sama persis dengan aslinya, jadi tidak ada yang berubah.');
      if (soundBytes(S) > LIBRARY_MAX) toast(`Suara di mod ini sudah ${size(soundBytes(S))}. Batas Mod Library ${LIBRARY_MAX >> 20} MB, jadi mod ini belum bisa dikirim ke sana.`, { kind: 'err' });
      state();
    } catch (err) { toastErr(err, 'Suara tidak bisa disimpan'); } finally {
      e.encoding = false;
      if (E === e && $('sndApply')) { $('sndApply').disabled = $('sndOther').disabled = false; $('sndProg').hidden = true; bar.value = 0; }
    }
  }

  // ---------------------------------------------------------------------------------------------- the panel's buttons and life
  $('sndRoot').addEventListener('click', ev => {
    const b = ev.target.closest('#sndEdit [data-snd]');
    if (!b || !E) return;
    const id = b.dataset.snd;
    if (id === 'orig') toggle('orig', async () => E.orig || (E.orig = await gameSound(E.path)), { loop: true });
    if (id === 'mod') toggle('mod', () => decode(now(E.path).data), { loop: true });
    if (id === 'result') toggle('result', result, { loop: true });
    if (id === 'seam') toggle('seam', result, o => { const from = Math.max(0, o.loop.end - 3 * o.rate); return { from, seconds: (o.loop.end - from) / o.rate + 3, loop: true }; });
  });
  for (const t of ['dragover', 'dragleave', 'drop']) {
    $('tab-suara').addEventListener(t, ev => {
      ev.preventDefault();
      const d = $('sndDrop'), can = E && !E.src && d;
      if (can) d.classList.toggle('over', t === 'dragover');
      if (t === 'drop' && E && !E.encoding && ev.dataTransfer.files[0]) { if (E.src) $('sndOther').click(); bring(ev.dataTransfer.files[0]); }
    });
  }
  const visible = () => U.shown && !$('tab-suara').hidden;
  return {
    enter() { U.shown = true; if (E && U.game !== S.game) close(); if (!E) load().catch(e => toastErr(e)); },
    leave() { if (!U.shown) return; U.shown = false; quiet(); stopRec(true); },
    /** another view is shown: no sound and no microphone behind it */
    quiet() { quiet(); stopRec(true); },
    charChanged() { if (E && E.kind === 'voice' && !E.src) close(); if (visible() && !E && U.kind !== 'music') load().catch(e => toastErr(e)); },
    /** after undo, redo, a revert or an opened package */
    refresh(changed) {
      if (![...changed].some(p => p.startsWith(SOUND))) return;
      if (E) state(); else if (visible()) { marks(); filter(); }
    },
    state: U, get open() { return E; }, openSound: open,
  };
}
