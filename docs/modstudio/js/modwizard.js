// The Mod view: a short wizard. 1 Info (id, name, version, author, licence, tested bases, a preview picture taken from
// the 3D views) -> 2 Perubahan (what the mod holds, revert per change, how textures travel) -> 3 Periksa (the package
// is built and applied again to the player's game, like the app does) -> 4 Ekspor (.sb3umod, Riivolution zip for
// Dolphin, Dolphin HD texture pack). Also opens an existing .sb3umod into the studio.
import { Arc, Member, TYPES } from './arc.js';
import { buildPackage, readPackage, applyPackages, riivolutionZip, skinBase, repaint, longNames, IDS_LETTERS, ID_RE, ROSTER_DIR } from './sb3umod.js';
import { readTranslationPatch } from './basepatch.js';
import { rgbaToPngBlob } from './paint.js';
import { dolphinName, mipSampling, mipChain } from './dolphin.js';
import { parseTex } from './tex.js';
import { equalBytes } from './bin.js';
import { repairArcMotions } from './lmtdoc.js';
import { zipSync } from '../vendor/fflate-0.8.2/fflate.esm.js';
import { esc, icon, store, toast, toastErr } from './shell.js';
import { changeRows } from './history.js';
import { runVerify } from './verify-run.js';
import { answerOf, heavyModels } from './verify.js';
import { isSoundPath } from './soundlist.js';
import { dspwInfo } from './dspw.js';
import { soundBytes } from './sounds.js';
import { packageParts, checkCharacterArt, splitCharacters, isWorkPath, workDir, BASES } from './roster.js';
import { characterDir } from './sb3umod.js';
import { oldCopies, matchCopies } from './skillmodels.js';

const $ = id => document.getElementById(id);
const STEPS = ['info', 'changes', 'check', 'export'];
const PREVIEW_W = 640, PREVIEW_H = 360, PREVIEW_MAX = 512 * 1024, LIBRARY_MAX = 64 << 20;
const mb = n => (n / 1048576).toLocaleString('id-ID', { maximumFractionDigits: 1 }) + ' MB';

export function initModWizard(ctx) {
  const { S, busy, busyText, download, record, refreshAfterPackage } = ctx;
  const W = { step: 'info', preview: null, checked: null };
  const form = $('metaForm');
  const log = t => { const l = $('modLog'); l.textContent += t + '\n'; l.scrollTop = l.scrollHeight; };

  // ---------------------------------------------------------------------------------------------- steps
  function show(step) {
    W.step = step;
    document.querySelectorAll('#modView .wstep').forEach(s => { s.hidden = s.dataset.step !== step; });
    document.querySelectorAll('#modView .step').forEach(b => {
      if (b.dataset.step === step) b.setAttribute('aria-current', 'step'); else b.removeAttribute('aria-current');
      b.classList.toggle('done', STEPS.indexOf(b.dataset.step) < STEPS.indexOf(step));
    });
    const i = STEPS.indexOf(step);
    $('wizBack').disabled = i === 0;
    $('wizNext').hidden = i === STEPS.length - 1;
    if (step === 'info' && !W.preview && !W.autoTried) { W.autoTried = true; autoPreview(); }
    summaries();
  }
  document.querySelectorAll('#modView .step').forEach(b => { b.onclick = () => show(b.dataset.step); });
  $('wizBack').onclick = () => show(STEPS[Math.max(0, STEPS.indexOf(W.step) - 1)]);
  $('wizNext').onclick = () => {
    if (W.step === 'info') { try { readMeta(); } catch (e) { toast(e.message, { kind: 'err' }); return; } }
    show(STEPS[Math.min(STEPS.length - 1, STEPS.indexOf(W.step) + 1)]);
  };

  function summaries() {
    const m = Object.fromEntries(new FormData(form));
    $('stepInfoSum').textContent = m.name ? `${m.name} ${m.version || ''}` : 'nama, versi, gambar';
    const files = changeRows(S), nChars = S.roster ? S.roster.chars.length : 0;
    $('stepChangesSum').textContent = (files.length ? `${files.length} file, ${files.reduce((n, f) => n + Math.max(1, f.rows.length), 0)} perubahan` : nChars ? '' : 'belum ada') +
      (nChars ? `${files.length ? ', ' : ''}${nChars} karakter baru` : '');
    $('stepCheckSum').textContent = W.checked && W.checked.stamp === stamp() ? (W.checked.verify ? answerOf(W.checked.verify).title.toLowerCase() : 'lolos') : 'belum';
  }

  // ---------------------------------------------------------------------------------------------- meta + bases
  for (const [k, v] of Object.entries(store.get('meta', {}))) if (form.elements[k] && v) form.elements[k].value = v;
  form.addEventListener('input', () => { store.set('meta', Object.fromEntries(new FormData(form))); summaries(); });
  function baseTags() {
    const tags = [['jp', 'JP asli']];
    if (S.baseHeader) tags.push([`${S.baseHeader.id}@${S.baseHeader.version}`, `${S.baseHeader.name || S.baseHeader.id} ${S.baseHeader.version}`]);
    for (const t of store.get('testedExtra', [])) if (!tags.some(x => x[0] === t)) tags.push([t, t]);
    return tags;
  }
  function renderBases() {
    const on = new Set(store.get('tested', ['jp']));
    $('baseTested').innerHTML = baseTags().map(([t, label]) => `<label class="chk"><input type="checkbox" value="${esc(t)}"${on.has(t) ? ' checked' : ''}> ${esc(label)} <span class="mono xs muted">${esc(t)}</span></label>`).join('');
    $('baseTested').querySelectorAll('input').forEach(c => { c.onchange = () => store.set('tested', [...$('baseTested').querySelectorAll('input:checked')].map(x => x.value)); });
    $('basesOnly').checked = store.get('basesOnly', false);
    const both = $('hdBase').querySelector('[value=both]');
    both.disabled = !S.basePatch;
    if (!S.basePatch && $('hdBase').value === 'both') $('hdBase').value = 'chosen';
  }
  $('basesOnly').onchange = () => store.set('basesOnly', $('basesOnly').checked);
  renderBases();

  function readMeta() {
    const m = Object.fromEntries(new FormData(form));
    for (const k of Object.keys(m)) m[k] = String(m[k]).trim();
    if (!ID_RE.test(m.id)) throw new Error('ID hanya huruf kecil, angka, - dan _ (maks. 40), misal "masamune-merah".');
    if (!m.name || !m.version || !m.author) throw new Error('Isi nama, versi dan pembuat mod.');
    const tested = [...$('baseTested').querySelectorAll('input:checked')].map(x => x.value);
    if ($('basesOnly').checked && !tested.length) throw new Error('Centang minimal satu base yang sudah diuji, atau matikan "Hanya boleh dimainkan di base yang dicentang".');
    const meta = { id: m.id, name: m.name, version: m.version, author: m.author, description: m.description || '',
      app_min: '1.0.8.1', bases: { any: !$('basesOnly').checked, tested } };
    if (m.license) meta.license = m.license;
    return meta;
  }

  // ---------------------------------------------------------------------------------------------- preview picture
  async function toJpeg(src) {
    const img = new Image();
    img.src = src;
    await img.decode();
    const c = document.createElement('canvas');
    c.width = PREVIEW_W; c.height = PREVIEW_H;
    const g = c.getContext('2d');
    // the stage's backdrop behind a transparent 3D view
    const grd = g.createRadialGradient(PREVIEW_W / 2, PREVIEW_H * 0.35, 10, PREVIEW_W / 2, PREVIEW_H * 0.35, PREVIEW_W * 0.6);
    grd.addColorStop(0, '#3a2a20'); grd.addColorStop(1, '#1c1714');
    g.fillStyle = grd; g.fillRect(0, 0, PREVIEW_W, PREVIEW_H);
    const s = Math.max(PREVIEW_W / img.width, PREVIEW_H / img.height), w = img.width * s, h = img.height * s;
    g.drawImage(img, (PREVIEW_W - w) / 2, (PREVIEW_H - h) / 2, w, h);
    for (let q = 0.88; q > 0.3; q -= 0.12) {
      const b = await new Promise(r => c.toBlob(r, 'image/jpeg', q));
      if (b.size <= PREVIEW_MAX) return b;
    }
    throw new Error('Gambar pratinjau terlalu besar.');
  }
  async function setPreview(blob, from) {
    W.preview = blob ? new Uint8Array(await blob.arrayBuffer()) : null;
    if ($('previewImg').src.startsWith('blob:')) URL.revokeObjectURL($('previewImg').src);
    $('previewImg').src = blob ? URL.createObjectURL(blob) : '';
    $('previewInfo').textContent = blob ? `${PREVIEW_W}×${PREVIEW_H} JPG, ${(blob.size / 1024).toFixed(0)} KB, ${from}. Ikut sebagai preview.jpg.` : 'Belum ada gambar.';
  }
  async function capture(which) {
    const src = which === 'map' ? ctx.captureMap() : ctx.captureChar();
    if (!src) { toast(which === 'map' ? 'Muat peta dulu di bagian Peta.' : 'Buka model dulu di bagian Karakter.'); return false; }
    await setPreview(await toJpeg(src), which === 'map' ? 'dari Peta' : 'dari Karakter');
    return true;
  }
  async function autoPreview() { try { if (!(ctx.captureChar() && await capture('char'))) if (ctx.captureMap()) await capture('map'); } catch { /* optional */ } }
  $('prevFromChar').onclick = () => capture('char').catch(e => toastErr(e));
  $('prevFromMap').onclick = () => capture('map').catch(e => toastErr(e));
  $('prevClear').onclick = () => setPreview(null);
  $('prevFile').onchange = async e => {
    const f = e.target.files[0]; e.target.value = '';
    if (!f) return;
    try { const url = URL.createObjectURL(f); await setPreview(await toJpeg(url), f.name); URL.revokeObjectURL(url); } catch (err) { toastErr(err, 'Gambar tidak bisa dibaca'); }
  };

  // ---------------------------------------------------------------------------------------------- package
  const stamp = () => JSON.stringify([ctx.histVersion(), S.rosterView ? S.rosterView.version() : 0, $('texMode').value, $('hdBase').value, $('hdMips').checked, Object.fromEntries(new FormData(form)), store.get('tested'), $('basesOnly').checked, W.preview && W.preview.length, S.basePatch && S.basePatch.name]);

  /**
   * The HD texture pack of every edited texture, named the way Dolphin names the texture of the base it is played on.
   * opts.both: names for JP and for the chosen translation base (two copies where they differ); opts.mips: _mipN
   * levels (exact halves) when the game's texture has mips. -> {files: {'<name>.png': bytes}, report}
   * report: {tags (the bases the names were computed for), differ [{member, jp, base}], shared [names two edits share
   * with the same picture], conflicts [names two edits with different pictures would both write], ui (UI textures)}
   */
  async function hdTextures({ both = $('hdBase').value === 'both', mips = $('hdMips').checked } = {}) {
    const files = {}, byPath = new Map(), report = { tags: [], differ: [], shared: [], conflicts: [], ui: 0, mipFiles: 0 };
    // an extra character's textures stay in its files: a Dolphin name would be its base's texture too
    for (const h of S.hd.values()) if (!isWorkPath(h.path)) byPath.set(h.path, [...(byPath.get(h.path) || []), h]);
    let base = new Map();
    const baseTag = S.baseHeader ? `${S.baseHeader.id}@${S.baseHeader.version}` : null;
    if (S.basePatch) {
      busyText('Membaca patch terjemahan (nama tekstur HD mengikuti teksturnya)…');
      base = await readTranslationPatch(S.basePatch, [...byPath.keys()], S.game, (i, n) => busyText(`Membaca patch terjemahan… ${i}/${n}`));
    }
    report.tags = !S.basePatch ? ['jp'] : both ? ['jp', baseTag] : [baseTag];
    const owner = new Map();       // name -> {h, sig}
    const nameOf = (a, member, path) => {
      const m = a.get(member, TYPES.TEX), p = a.get(member, TYPES.PLT);
      return m ? { name: dolphinName(m.data, p && p.data, { mipmapped: mipSampling(a, member, path) }), mips: parseTex(m.data).mips } : null;
    };
    for (const [path, list] of byPath) {
      const jp = Arc.parse(await S.game.read(path)), patched = base.get(path) ? Arc.parse(base.get(path)) : null;
      for (const h of list) {
        if (/^id\\texture\\/i.test(h.member) || /\/rom\/jpn\//.test(path)) report.ui++;
        const nj = nameOf(jp, h.member, path), nb = patched ? nameOf(patched, h.member, path) : nj;
        if (!nj && !nb) continue;
        if (S.basePatch && nj && nb && nj.name !== nb.name) report.differ.push({ member: h.member, jp: nj.name, base: nb.name });
        const targets = !S.basePatch ? [nj] : both ? [nj, nb] : [nb || nj];
        const sig = `${h.w}x${h.h}:${h.rgba.length}:${h.rgba[0]}${h.rgba[h.rgba.length >> 1]}${h.rgba[h.rgba.length - 1]}`;
        for (const t of targets) {
          if (!t) continue;
          const prev = owner.get(t.name);
          if (prev && prev.h !== h) {
            // the same game texture (same data and palette) edited twice: one file for both
            const same = prev.sig === sig && prev.h.rgba.every((v, k) => v === h.rgba[k]);
            (same ? report.shared : report.conflicts).push({ name: t.name, a: `${prev.h.path.split('/').pop()} ${prev.h.member.split('\\').pop()}`, b: `${path.split('/').pop()} ${h.member.split('\\').pop()}` });
            if (same) continue;
          }
          owner.set(t.name, { h, sig });
          files[t.name + '.png'] = new Uint8Array(await (await rgbaToPngBlob(h.rgba, h.w, h.h)).arrayBuffer());
          if (mips && t.mips > 1) {
            for (const L of mipChain(h.rgba, h.w, h.h, t.mips).map((L, k) => ({ ...L, k: k + 1 }))) { files[`${t.name}_mip${L.k}.png`] = new Uint8Array(await (await rgbaToPngBlob(L.rgba, L.w, L.h)).arrayBuffer()); report.mipFiles++; }
          }
        }
      }
    }
    return { files, report };
  }
  /** the warnings of an HD pack's report, for the wizard */
  function hdWarnings(r) {
    const out = [];
    if (r.differ.length && $('hdBase').value !== 'both') out.push(`${r.differ.length} tekstur berbeda antara JP dan ${S.baseHeader ? S.baseHeader.id + ' ' + S.baseHeader.version : 'patch'} (patch mengubahnya): namanya dihitung untuk base terjemahan saja, jadi paket ini hanya cocok di base itu. Pilih "JP dan base terjemahan" supaya cocok di keduanya.`);
    if (!S.basePatch && r.ui) out.push(`${r.ui} tekstur menu/HUD: namanya dihitung untuk disc Jepang. Patch terjemahan mengubah sebagian besar tekstur menu, jadi di base terjemahan nama ini tidak cocok. Pilih .patch-nya (base, kanan atas) untuk memeriksa dan mengekspor untuk keduanya.`);
    for (const c of r.conflicts) out.push(`${c.a} dan ${c.b} adalah tekstur game yang sama (${c.name}) dengan gambar berbeda: hanya yang terakhir dipakai.`);
    for (const c of r.shared) out.push(`${c.a} dan ${c.b} adalah tekstur game yang sama: satu file untuk keduanya.`);
    return [...new Set(out)];         // one line per pair (a pack for two bases meets a pair twice)
  }
  async function copyHeads(edits) {
    const { copyCandidates } = await import('./sb3umod.js');
    const paths = copyCandidates(S.game);
    // textures edited outside the characters: every ARC the texture index lists with the same member name
    const ix = S.allTex && S.allTex.state.index;
    if (ix) {
      const want = new Set();
      for (const a of edits.values()) for (const m of a.members) if (m.type === TYPES.TEX) want.add(m.name);
      for (let i = 0; i < ix.count; i++) if (want.has(ix.names[ix.rows[i * 4 + 1]])) paths.push(ix.arcs[ix.rows[i * 4]]);
    }
    const need = paths.filter(p => !S.heads.has(p));
    if (need.length) {
      const t = await S.game.heads(need, (i, n) => busyText(`Mencari salinan member di ARC lain… ${i}/${n}`));
      for (const [p, rows] of Object.entries(t)) S.heads.set(p, rows);
    }
    return Object.fromEntries(paths.filter(p => S.heads.has(p)).map(p => [p, S.heads.get(p)]));
  }

  async function makePackage() {
    const st = stamp();
    if (W.checked && W.checked.stamp === st) return W.checked;
    const mode = $('texMode').value, chars = S.roster ? S.roster.chars : [];
    if (!S.edits.size && !S.sounds.size && !(mode === 'b' && S.hd.size) && !chars.length) throw new Error('Belum ada perubahan untuk diekspor.');
    const blocking = chars.length ? S.rosterView.blocking() : [];
    if (blocking.length) throw new Error('Karakter baru belum lengkap: ' + blocking.join(' '));
    if (S.game.original === false) throw new Error(`Game yang dibuka "${S.game.known || 'bukan dump asli'}". Paket .sb3umod berisi selisih dari disc ASLI: buka dump asli Jepang (RVZ/ISO yang belum dipatch).`);
    const meta = readMeta();
    $('modLog').textContent = '';
    let edits = S.edits;
    const extra = {}, notes = [];
    // files of another mod's character (its skin kit is open): the mod needs that one
    const skins = [...new Set([...edits.keys()].filter(p => p.startsWith(ROSTER_DIR) && !isWorkPath(p)).map(p => p.split('/')[2]))];
    if (skins.length) {
      if (skins.includes(meta.id)) throw new Error(`ID mod harus beda dari karakternya (${meta.id}), misal "${meta.id}-merah".`);
      Object.assign(meta, { requires: skins, app_min: '1.0.9' });
      const made = Object.entries(W.madeFor || {}).filter(([id]) => skins.includes(id));     // the version of the character it is made with
      if (made.length) meta.made_for = Object.fromEntries(made);
      notes.push(`Skin untuk ${skins.join(', ')}: pemain harus punya dan menyalakan mod karakternya. Hanya SB3Utage (Android/PC).`);
    }
    if (mode === 'b') {
      // texture edits travel as the Dolphin pack: their members go back to the original in the ARC ops
      edits = new Map();
      for (const [p, arc] of S.edits) {
        if (p.startsWith(ROSTER_DIR)) { edits.set(p, arc); continue; }          // an extra character's files keep their textures
        const copy = new Arc(arc.version, arc.members.map(m => m));
        const orig = Arc.parse(await S.game.read(p));
        copy.members = copy.members.map(m => (S.hd.has(p + '|' + m.name) && m.type === TYPES.TEX ? orig.get(m.name, m.type) || m : m));
        if (copy.members.some(m => { const o = orig.get(m.name, m.type); return !o || !equalBytes(o.data, m.data); }) || copy.members.length !== orig.members.length) edits.set(p, copy);
      }
      const hd = await hdTextures();
      for (const [n, b] of Object.entries(hd.files)) extra['textures/' + n] = b;
      notes.push(`Paket tekstur HD: ${Object.keys(hd.files).length} PNG (${hd.report.mipFiles} level mip), nama untuk base ${hd.report.tags.join(' + ')}`);
      for (const w of hdWarnings(hd.report)) notes.push(w);
      // the base(s) the names fit: recorded, and the mod limited to them when a texture differs between bases
      meta.textures_base = hd.report.tags;
      const limited = (hd.report.differ.length && $('hdBase').value !== 'both') || (!S.basePatch && hd.report.ui);
      if (limited) { meta.bases.any = false; meta.bases.tested = [...new Set([...hd.report.tags, ...meta.bases.tested.filter(t => hd.report.tags.includes(t))])]; notes.push(`bases.any = false: hanya untuk ${meta.bases.tested.join(', ')}.`); }
      W.hdReport = hd.report;
      $('hdWarn').innerHTML = hdWarnings(hd.report).map(w => `<div class="w">${esc(w)}</div>`).join('') || '<div class="k">Nama tekstur HD cocok dengan base yang dipilih.</div>';
    } else {
      const hdOnly = [...S.hd.values()].filter(h => !h.inMember).length;     // larger pictures kept only for the HD pack
      if (hdOnly) notes.push(`${hdOnly} tekstur ukuran HD tidak ikut (pilih "Paket tekstur HD" di langkah Perubahan).`);
    }
    if (W.preview) extra['preview.jpg'] = W.preview;
    // extra characters: their working copies go below nativeWii/roster/<mod id>/<char id>/ with `from`, plus ui.arc
    // and portrait.arc (spec draft 3)
    let parts = null;
    if (chars.length) {
      // the characters of an opened package that had another id before keep their names
      if (W.former && W.former.id === meta.id) meta.former_ids = W.former.ids;
      parts = await packageParts({ modId: meta.id, former: meta.former_ids, characters: chars, edits, game: S.game });
      edits = parts.edits;
      if (longNames({ id: meta.id, characters: parts.characters }, [...edits.keys(), ...parts.newFiles.keys()]).length) throw new Error(`Kode terlalu panjang, jadi game bisa macet di loading. ID mod dan ID karakter bersama-sama paling banyak ${IDS_LETTERS} huruf. Pendekkan salah satunya. Kalau mod ini sudah dipakai orang, level karakternya mulai dari awal.`);
      for (const c of chars) notes.push(`Karakter baru ${S.rosterView.label(c)}: dasar ${BASES[c.base].name}, kostum ${c.costume ? 2 : 1}. Hanya SB3Utage (Android/PC); Wii dan Dolphin tidak menampilkannya.`);
    }
    const pkg = await buildPackage({ meta, edits, whole: new Map([...S.sounds].map(([p, s]) => [p, s.data])), game: S.game, log: t => busyText(t), heads: () => copyHeads(edits), extra,
      sources: parts && parts.sources, newFiles: parts && parts.newFiles, characters: parts && parts.characters });
    if (pkg.carries.some(c => c.op === 'patch')) {
      const sum = k => pkg.carries.reduce((n, c) => n + c[k], 0), kb = n => `${Math.max(1, Math.round(n / 1024))} KB`;
      notes.push(`Skin ini hanya membawa selisihnya: ${kb(sum('own'))} dari ${kb(sum('size'))}. Sisanya diambil dari karakter yang terpasang.`);
    }
    if (S.sounds.size) notes.push(`Suara: ${S.sounds.size} file, ${mb(soundBytes(S))}.`);
    if (pkg.bytes.length > LIBRARY_MAX) notes.push(`Mod ini ${mb(pkg.bytes.length)}. Mod Library menerima paling besar ${LIBRARY_MAX >> 20} MB: kurangi atau perpendek lagunya kalau mau dikirim ke sana.`);
    busyText('Memeriksa paket (diterapkan ulang ke game)…');
    const read = await readPackage(pkg.bytes);
    const artErr = parts ? await checkCharacterArt(read.manifest, read.files) : [];
    if (artErr.length) throw new Error('Paket gagal diperiksa: ' + artErr.join('; '));
    const check = await applyPackages(S.game, [...await skinBase(S.game, read.manifest), read]);
    if (check.refused.length) throw new Error('Paket gagal diperiksa: ' + check.refused[0][1]);
    // the same data check a moderator runs (verify.html): what would crash the game is told before the mod is saved
    let verify = null;
    try { verify = await runVerify(pkg.bytes, S.game, { onProgress: () => busyText('Memeriksa isi mod…') }); } catch (e) { notes.push('Data mod belum diperiksa: ' + e.message); }
    W.checked = { pkg, check, notes, verify, stamp: st };
    return W.checked;
  }
  /** only a mod that will crash the game stops the export with a question; true = save */
  function crashSeen(r) {
    const a = r.verify && answerOf(r.verify);
    if (!a || a.level !== 'crash') return true;
    return confirm(`${a.title}. ${a.text}\n\n${a.list.map(q => `- ${q.what} ${q.todo}`).join('\n')}\n\nTetap simpan?`);
  }
  /** models with far more polygons than the original ones: which, how much, and how to make them lighter ('' = none) */
  function heavyHtml(r) {
    const list = heavyModels(r.pkg.manifest), n = x => String(x).replace('.', ',');
    if (!list.length) return '';
    return `<div class="w">${icon('triangle-alert')} <b>Modelnya berat.</b> Poligonnya jauh lebih banyak dari aslinya. HP dengan RAM kecil bisa lambat, atau game tertutup sendiri. Mod tetap bisa dibagikan, dan pemain melihat tanda "Model berat".</div>`
      + `<div class="report">${list.slice(0, 6).map(m => { const p = openable(m); return `<div class="row"><span class="grow"><b class="mono">${esc(m.model)}</b> ${n(m.times)} kali ukuran aslinya.</span>${p ? `<button class="btn quiet sm" type="button" data-lighten="${esc(p)}" data-model="${esc(m.member)}">Ringankan</button>` : ''}</div>`; }).join('')}</div>`
      + `<details><summary class="muted">Cara lain, di Blender</summary><div class="report">${list.slice(0, 6).map(m => `<div><b class="mono">${esc(m.model)}</b>: tambahkan modifier Decimate dengan Ratio sekitar ${n(m.ratio)}, lalu impor lagi.</div>`).join('')}`
      + '<div>Kurangi dulu bagian yang jarang terlihat: sisi dalam baju, bagian bawah kaki, dan lekuk kecil yang sudah ada di tekstur.</div></div></details>';
  }
  /** the opponent (or a cutscene) wears another version of a model than the player: said, with a button that makes them the same ('' = none) */
  function copiesHtml(r) {
    const list = oldCopies(r.pkg.manifest), files = c => c.to.map(p => p.replace('nativeWii/rom/', '')).join(', ');
    if (!list.length) return '';
    return `<div class="w">${icon('triangle-alert')} <b>Model lawan berbeda.</b> Saat menjadi lawan atau di cutscene, karaktermu memakai model lain daripada yang dimainkan. Kalau tidak disengaja, samakan di sini.</div>`
      + `<div class="report">${list.map((c, i) => `<div class="row"><span class="grow"><b class="mono">${esc(c.member.split('\\').pop())}</b> di ${esc(files(c))}</span><button class="btn quiet sm" type="button" data-samakan="${i}">Samakan</button></div>`).join('')}</div>`;
  }
  /** the file of the mod to open a heavy model from: the character's own before a stage's copy */
  const openable = m => m.paths.filter(p => S.edits.has(p)).sort((a, b) => (/\/player\//.test(b) - /\/player\//.test(a)) || (/_model\.arc$/.test(b) - /_model\.arc$/.test(a)))[0];
  for (const id of ['exportNote', 'checkReport']) $(id).addEventListener('click', e => {
    const b = e.target.closest('[data-lighten]');
    if (b) ctx.lighten(b.dataset.lighten, b.dataset.model).catch(err => toastErr(err));
    const s = e.target.closest('[data-samakan]');
    if (s && W.checked) samakan(W.checked.pkg.manifest, +s.dataset.samakan).catch(err => toastErr(err));
  });
  async function samakan(m, i) {
    const c = oldCopies(m)[i];
    if (!c) return;
    await record(`${c.member.split('\\').pop()}: lawan disamakan`, async () => { matchCopies(S, c, m); });
    await refreshAfterPackage();
    $('checkBtn').click();
  }
  /** the data check in one sentence; everything else stays folded */
  function reportHtml(r) {
    const m = r.pkg.manifest, a = r.verify && answerOf(r.verify), cls = a ? { crash: 'e', risk: 'w', ok: 'k' }[a.level] : 'k';
    return [`<div class="${cls}">${icon(cls === 'k' ? 'circle-check' : 'triangle-alert')} ${a ? `<b>${esc(a.title)}.</b> ${esc(a.text)}` : 'Paket bisa dipasang.'}</div>`, heavyHtml(r), copiesHtml(r),
      '<details><summary class="muted">Rincian</summary><div class="report">',
      ...(a ? a.list.map(q => `<div><b>${esc(q.what)}</b> ${esc(q.todo)}</div>`) : []),
      ...r.notes.map(n => `<div class="w">${esc(n)}</div>`),
      `<div><b>${esc(m.name)}</b> ${esc(m.version)} · <span class="mono">${esc(m.id)}</span> · ${m.files.length} file · ${(r.pkg.bytes.length / 1024).toFixed(0)} KB${W.preview ? ' · preview.jpg' : ''}</div>`,
      `<div class="muted">Base: ${m.bases.any ? 'semua' : 'hanya ' + esc(m.bases.tested.join(', '))} · diuji: ${esc(m.bases.tested.join(', ') || '-')}</div>`,
      ...(m.characters || []).map(c => `<div>${icon('user-plus')} Karakter baru <b>${esc(c.names.en)}</b> <span class="mono xs">${esc(m.id + '/' + c.id)}</span> · dasar ${esc(BASES[c.base].name)} · kostum ${c.costume ? 2 : 1} · <b>hanya SB3Utage (Android/PC)</b></div>`),
      ...m.files.map(f => `<div class="mono xs">${esc(f.path.replace('nativeWii/rom/', '').replace('nativeWii/', ''))} · ${f.kind === 'arc' ? (f.members || []).length + ' member' : f.op}${f.from ? ' · salinan ' + esc(f.from.split('/').pop()) : ''}</div>`),
      ...r.pkg.copies.map(c => `<div class="xs muted">+ salinan: ${esc(c)}</div>`),
      ...(r.verify ? r.verify.findings.map(f => `<div class="mono xs">${esc(f.where ? f.where + ': ' : '')}${esc(f.text)}</div>`) : []), '</div></details>'].join('');
  }
  $('checkBtn').onclick = async () => {
    const done = busy('Membuat dan memeriksa paket…');
    try {
      const r = await makePackage();
      $('checkReport').innerHTML = reportHtml(r);
      const a = r.verify && answerOf(r.verify), next = { action: { label: 'Ekspor', run: () => show('export') } };
      toast(a ? `${a.title}. ${a.text}` : 'Paket lolos pemeriksaan.', a && a.level === 'crash' ? { kind: 'err' } : next);
    } catch (e) { $('checkReport').innerHTML = `<div class="e">${icon('triangle-alert')} ${esc(e.message)}</div>`; toastErr(e); } finally { done(); summaries(); }
  };

  $('exportBtn').onclick = async () => {
    const done = busy('Membuat paket…');
    try {
      const r = await makePackage();
      for (const n of r.notes) log(n);
      log(`Paket: ${r.pkg.manifest.files.length} file, ${(r.pkg.bytes.length / 1024).toFixed(0)} KB.`);
      for (const c of r.pkg.copies) log('  + salinan: ' + c);
      log('Diperiksa: paket diterapkan ulang ke game-mu tanpa masalah.');
      if (r.verify) { const a = answerOf(r.verify); log(`${a.title}: ${a.text}`); }
      $('exportNote').innerHTML = heavyHtml(r) + copiesHtml(r);
      if (!crashSeen(r)) { log('Tidak disimpan.'); return; }
      download(r.pkg.bytes, `${r.pkg.manifest.id}-${r.pkg.manifest.version}.sb3umod`);
      toast(`${r.pkg.manifest.id}-${r.pkg.manifest.version}.sb3umod diunduh.`);
    } catch (e) { log('Gagal: ' + e.message); toastErr(e); } finally { done(); summaries(); }
  };

  // On tools.basaraserver.ai.id the mod goes straight to the library's portal (/kreator/studio), which shows it once more
  // and asks before it is sent: a plain form in a new tab, with the maker's login there. Elsewhere the portal refuses it.
  // The Windows app (window.SB3UApp, apps/desktop/preload.js) saves the file and opens the portal's page in the browser.
  const LIBRARY = 'https://basaraserver.ai.id/kreator', app = window.SB3UApp;
  $('sendCard').hidden = !app && location.hostname !== 'tools.basaraserver.ai.id';
  if (app) $('sendCard').querySelector('p').textContent = 'Mod baru, atau versi baru dari mod yang sudah ada: nomor versinya naik sendiri. File mod disimpan dulu, lalu halaman Kirim mod terbuka di browser.';
  async function saveForLibrary(r) {
    const file = await app.library(r.pkg.bytes, `${r.pkg.manifest.id}-${r.pkg.manifest.version}.sb3umod`);
    if (!file) { toast('Tidak disimpan.'); return; }
    $('exportNote').innerHTML = `<div class="k">${icon('circle-check')} File disimpan: <span class="mono">${esc(file)}</span></div>
      <div>Lanjutkan di browser: masuk ke halaman Kreator, buka <b>Kirim mod</b>, lalu pilih file itu atau seret ke sana.</div>${heavyHtml(r)}
      <div class="row"><button id="sentShow" class="btn quiet sm" type="button">${icon('folder-open')}Tampilkan file</button>
        <a class="btn quiet sm" href="${LIBRARY}/kirim" target="_blank">${icon('package')}Buka halaman Kirim mod</a></div>`;
    $('sentShow').onclick = () => app.showSaved().catch(toastErr);
    toast('Lanjutkan di browser: halaman Kirim mod.');
  }
  function sendToLibrary(r) {
    const form = document.createElement('form'), input = document.createElement('input'), files = new DataTransfer();
    files.items.add(new File([r.pkg.bytes], `${r.pkg.manifest.id}-${r.pkg.manifest.version}.sb3umod`, { type: 'application/octet-stream' }));
    Object.assign(form, { method: 'post', action: LIBRARY + '/studio', enctype: 'multipart/form-data', target: '_blank', hidden: true });
    Object.assign(input, { type: 'file', name: 'paket' });
    input.files = files.files;
    form.append(input);
    document.body.append(form);
    form.submit();
    form.remove();
    toast('Lanjutkan di tab Kreator.');
  }
  $('sendBtn').onclick = async () => {
    const ready = W.checked && W.checked.stamp === stamp(), done = busy('Menyiapkan mod…');
    try {
      const r = await makePackage(), a = r.verify && answerOf(r.verify), crash = a && a.level === 'crash', big = r.pkg.bytes.length > LIBRARY_MAX;
      if (app && !crash && !big) { busyText('Menyimpan file mod…'); await saveForLibrary(r); return; }
      if (ready && !crash && !big) { sendToLibrary(r); return; }
      // a browser opens a new tab only right after a tap: checking took a while, so there is a button for it
      $('exportNote').innerHTML = (big ? `<div class="e">${icon('triangle-alert')} Mod ini ${(r.pkg.bytes.length / 1048576).toFixed(0)} MB. Library Mod menerima paling besar 64 MB.</div>`
        : crash ? `<div class="e">${icon('triangle-alert')} <b>${esc(a.title)}.</b> ${esc(a.text)} Perbaiki dulu sebelum dikirim.</div><div class="report">${a.list.map(q => `<div><b>${esc(q.what)}</b> ${esc(q.todo)}</div>`).join('')}</div>`
          : `<div class="k">${icon('circle-check')} Mod siap dikirim.</div>`) + heavyHtml(r)
        + (big || crash ? '' : `<div class="row"><button id="sendNow" class="btn primary" type="button">${icon('package')}Lanjut ke halaman Kreator</button></div>`);
      if ($('sendNow')) { $('sendNow').onclick = () => sendToLibrary(r); $('sendNow').focus(); }
    } catch (e) { log('Gagal: ' + e.message); toastErr(e); } finally { done(); summaries(); }
  };

  $('riivBtn').onclick = async () => {
    const done = busy('Membuat zip Riivolution…');
    try {
      const { pkg } = await makePackage();
      let base = async () => null;
      if (S.basePatch) {
        const needed = [...new Set(pkg.manifest.files.flatMap(f => (f.from ? [f.path, f.from] : [f.path])))];
        busyText('Membaca patch terjemahan…');
        const files = await readTranslationPatch(S.basePatch, needed, S.game, (i, n) => busyText(`Membaca patch terjemahan… ${i}/${n}`));
        log(`Patch terjemahan: ${files.size} dari ${needed.length} file ikut dari patch.`);
        base = async p => files.get(p) || null;
      }
      busyText('Menggabungkan…');
      const res = await applyPackages(S.game, [await readPackage(pkg.bytes)], base);
      if (res.refused.length) throw new Error(res.refused[0][1]);
      download(riivolutionZip(res.files, res.createDisc), `sb3umods-${pkg.manifest.id}-riivolution.zip`, 'application/zip');
      if ((pkg.manifest.characters || []).length) log(`Karakter baru (${pkg.manifest.characters.length}) tidak ikut di zip Riivolution: hanya SB3Utage (Android/PC) yang bisa menampilkannya.`);
      log(`Zip Riivolution: ${res.files.size} file. Ekstrak ke folder Load/Riivolution Dolphin (gabung dengan yang sudah ada), ` +
        'lalu klik kanan game → Start with Riivolution Patches → aktifkan "Mods". Mulai game dari awal (jangan load state).');
      toast('Zip Riivolution diunduh.');
    } catch (e) { log('Gagal: ' + e.message); toastErr(e); } finally { done(); }
  };

  $('dolphinTexBtn').onclick = async () => {
    if (!S.hd.size) { toast('Belum ada tekstur yang diubah.'); return; }
    const done = busy('Membuat paket tekstur Dolphin…');
    try {
      const { files, report } = await hdTextures(), z = {};
      for (const w of hdWarnings(report)) log('Peringatan: ' + w);
      for (const [n, b] of Object.entries(files)) z['S3HJ08/' + n] = [b, { level: 0 }];
      download(zipSync(z), 'S3HJ08-tekstur.zip', 'application/zip');
      log(`Zip tekstur Dolphin: ${Object.keys(files).length} PNG. Ekstrak ke folder Load/Textures Dolphin (jadi Load/Textures/S3HJ08/...), ` +
        'aktifkan Graphics → Advanced → Load Custom Textures.' + (S.basePatch ? '' : ' Nama mengikuti disc Jepang asli: tekstur yang diterjemahkan patch tidak cocok bila kamu main dengan patch (pilih base di kanan atas).'));
      toast('Zip tekstur Dolphin diunduh.');
    } catch (e) { toastErr(e); } finally { done(); }
  };

  // the kit of an extra character (tools/sb3umod/skinkit.py): its own textures become "originals" beside the disc's
  async function openKit(p) {
    let n = 0, owner = '';
    for (const f of p.manifest.files) {
      owner = f.path.split('/')[2];
      S.game.add(f.path, new Arc(7, f.members.map(m => new Member(m.member, parseInt(m.type, 16), m.flags, { data: p.files[m.payload] }))).build());
      S.heads.delete(f.path);
      n += f.members.length;
    }
    W.madeFor = { ...W.madeFor, [p.manifest.requires[0]]: p.manifest.version };
    for (const old of p.manifest.skin_kit_former || []) W.renamed = { ...W.renamed, [old]: p.manifest.requires[0] };
    await S.allTex.kitOpened(p.manifest.files[0].path);
    log(`Skin kit ${p.manifest.name} ${p.manifest.version} dibuka: ${n} tekstur di ${p.manifest.files.length} file.`);
    toast(`${p.manifest.name} dibuka: ${n} tekstur. Ubah gambarnya, lalu ekspor sebagai mod baru.`);
  }

  $('openPkg').onchange = async e => {
    const f = e.target.files[0];
    e.target.value = '';
    if (!f) return;
    const done = busy('Membuka paket…');
    try {
      const p = await readPackage(new Uint8Array(await f.arrayBuffer()));
      if (p.manifest.skin_kit) { await openKit(p); return; }
      if ((p.manifest.characters || []).some(c => c.own_names) || p.manifest.files.some(x => x.path.endsWith('/moveset.toml')))
        throw new Error('Karakter di paket ini punya jurus dan nama file sendiri; Karakter Baru belum bisa membukanya. Untuk mengubah tampilannya, buka skin kit karakternya.'
          + (longNames(p.manifest).length ? ' Kode karakternya juga terlalu panjang, jadi game bisa macet di loading. Kalau dibuat di Buat Karakter, buka di sana, tekan Pendekkan kode, lalu simpan lagi.' : ''));
      p.manifest = repaint(p.manifest, W.renamed || {});          // a skin from before the character had this id
      const lower = await skinBase(S.game, p.manifest), res = await applyPackages(S.game, [...lower, p]);
      if (res.refused.length) throw new Error(lower.length ? `Skin ini untuk karakter "${lower[0].manifest.id}". Buka dulu skin kit karakternya, lalu skin ini.` : res.refused[0][1]);
      // extra characters back into Karakter Baru, their copies at working paths
      let files = res.files;
      const pkgPath = new Map();
      if ((p.manifest.characters || []).length) {
        const split = await splitCharacters(p.manifest, res.files, () => S.rosterView.nextKey());
        S.rosterView.adopt(split.characters);
        W.former = p.manifest.former_ids ? { id: p.manifest.id, ids: p.manifest.former_ids } : null;
        for (const ch of split.characters) for (const w of split.work.keys()) if (w.startsWith(workDir(ch.key))) pkgPath.set(w, characterDir(p.manifest.id, ch.id) + '/' + w.slice(workDir(ch.key).length));
        files = new Map([...split.rest, ...split.work]);
      }
      // motions written by Mod Studio up to 1.0.3-beta (key codes the game reads differently: joints spin) are
      // re-quantised to the game's codes here, so the package exported again is fixed
      const fixedMotions = [];
      await record(`Buka paket ${p.manifest.id} ${p.manifest.version}`, async () => {
        for (const [path, bytes] of files) {
          if (isSoundPath(path)) {
            const info = dspwInfo(bytes);
            if (!info) throw new Error(path.split('/').pop() + ' di paket ini bukan file suara game.');
            const orig = await S.game.read(path);
            if (orig && equalBytes(orig, bytes)) S.sounds.delete(path);
            else S.sounds.set(path, { data: bytes, info, note: `dari paket ${p.manifest.id} ${p.manifest.version}` });
            continue;
          }
          const arc = Arc.parse(bytes), fixed = repairArcMotions(arc, TYPES.LMT);
          S.edits.set(path, arc);
          const n = new Map();
          const fe = p.manifest.files.find(x => x.path === (pkgPath.get(path) || path));
          for (const m of (fe && fe.members) || []) n.set(m.member + ':' + parseInt(m.type, 16), `dari paket ${p.manifest.id} ${p.manifest.version}`);
          for (const f of fixed) {
            const k = f.member.name + ':' + f.member.type;
            n.set(k, (n.get(k) || 'diubah') + `; ${f.motions} gerak diperbaiki (kode Mod Studio lama)`);
            fixedMotions.push(`${f.member.short} (${f.motions} gerak)`);
          }
          S.notes.set(path, n);
          await ctx.pruneEdits(path);
        }
        await S.sound.resync();                            // a package that replaces a song but forgot the song lists
      });
      if (fixedMotions.length) log(`Gerakan dari Mod Studio lama diperbaiki (kode key disesuaikan dengan cara game membacanya): ${fixedMotions.join(', ')}. ` +
        'Ekspor paket ini lagi dengan versi lebih tinggi. Gerak yang dulu dipercepat, dipotong, atau diubah posenya bisa sedikit meleset; untuk hasil tepat, Kembalikan gerak itu lalu ulangi perubahannya.');
      for (const k of ['id', 'name', 'version', 'author', 'description', 'license']) if (form.elements[k]) form.elements[k].value = p.manifest[k] || '';
      store.set('meta', Object.fromEntries(new FormData(form)));
      if (p.manifest.bases && p.manifest.bases.tested) { store.set('tested', p.manifest.bases.tested); store.set('testedExtra', p.manifest.bases.tested.filter(t => t !== 'jp')); store.set('basesOnly', p.manifest.bases.any === false); renderBases(); }
      if (p.files && p.files['preview.jpg']) await setPreview(new Blob([p.files['preview.jpg']], { type: 'image/jpeg' }), 'dari paket');
      const nc = (p.manifest.characters || []).length, cs = nc ? `, ${nc} karakter baru` : '';
      log(`Paket ${p.manifest.name} ${p.manifest.version} dibuka: ${files.size} file${cs}.`);
      toast(`Paket ${p.manifest.name} ${p.manifest.version} dibuka: ${files.size} file${cs}.` + (fixedMotions.length ? ` Gerakan dari Mod Studio lama diperbaiki (${fixedMotions.length} file); ekspor lagi.` : ''));
      await refreshAfterPackage();
    } catch (err) { toastErr(err, 'Paket tidak bisa dibuka'); } finally { done(); summaries(); }
  };

  $('texMode').onchange = summaries;
  $('hdBase').onchange = summaries;
  $('hdMips').onchange = summaries;
  show('info');
  return { show, summaries, renderBases, enter: () => { summaries(); if (W.step === 'info' && !W.preview) autoPreview(); }, state: W };
}
