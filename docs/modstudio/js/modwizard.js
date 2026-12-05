// The Mod view: a short wizard. 1 Info (id, name, version, author, licence, tested bases, a preview picture taken from
// the 3D views) -> 2 Perubahan (what the mod holds, revert per change, how textures travel) -> 3 Periksa (the package
// is built and applied again to the player's game, like the app does) -> 4 Ekspor (.sb3umod, Riivolution zip for
// Dolphin, Dolphin HD texture pack). Also opens an existing .sb3umod into the studio.
import { Arc, TYPES } from './arc.js';
import { buildPackage, readPackage, applyPackages, riivolutionZip, ID_RE } from './sb3umod.js';
import { readTranslationPatch } from './basepatch.js';
import { rgbaToPngBlob } from './paint.js';
import { dolphinName, mipSampling, mipChain } from './dolphin.js';
import { parseTex } from './tex.js';
import { equalBytes } from './bin.js';
import { zipSync } from '../vendor/fflate-0.8.2/fflate.esm.js';
import { esc, icon, store, toast, toastErr } from './shell.js';
import { changeRows } from './history.js';

const $ = id => document.getElementById(id);
const STEPS = ['info', 'changes', 'check', 'export'];
const PREVIEW_W = 640, PREVIEW_H = 360, PREVIEW_MAX = 512 * 1024;

export function initModWizard(ctx) {
  const { S, busy, busyText, download, record, refreshAfterPackage } = ctx;
  const W = { step: 'info', preview: null, checked: null };
  const form = $('metaForm');
  const log = t => { const l = $('modLog'); l.textContent += t + '\n'; l.scrollTop = l.scrollHeight; };

  // ---------------------------------------------------------------------------------------------- steps
  function show(step) {
    W.step = step;
    document.querySelectorAll('.wstep').forEach(s => { s.hidden = s.dataset.step !== step; });
    document.querySelectorAll('.step').forEach(b => {
      if (b.dataset.step === step) b.setAttribute('aria-current', 'step'); else b.removeAttribute('aria-current');
      b.classList.toggle('done', STEPS.indexOf(b.dataset.step) < STEPS.indexOf(step));
    });
    const i = STEPS.indexOf(step);
    $('wizBack').disabled = i === 0;
    $('wizNext').hidden = i === STEPS.length - 1;
    if (step === 'info' && !W.preview && !W.autoTried) { W.autoTried = true; autoPreview(); }
    summaries();
  }
  document.querySelectorAll('.step').forEach(b => { b.onclick = () => show(b.dataset.step); });
  $('wizBack').onclick = () => show(STEPS[Math.max(0, STEPS.indexOf(W.step) - 1)]);
  $('wizNext').onclick = () => {
    if (W.step === 'info') { try { readMeta(); } catch (e) { toast(e.message, { kind: 'err' }); return; } }
    show(STEPS[Math.min(STEPS.length - 1, STEPS.indexOf(W.step) + 1)]);
  };

  function summaries() {
    const m = Object.fromEntries(new FormData(form));
    $('stepInfoSum').textContent = m.name ? `${m.name} ${m.version || ''}` : 'nama, versi, gambar';
    const files = changeRows(S);
    $('stepChangesSum').textContent = files.length ? `${files.length} file, ${files.reduce((n, f) => n + f.rows.length, 0)} perubahan` : 'belum ada';
    $('stepCheckSum').textContent = W.checked && W.checked.stamp === stamp() ? 'lolos' : 'belum';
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
  const stamp = () => JSON.stringify([ctx.histVersion(), $('texMode').value, $('hdBase').value, $('hdMips').checked, Object.fromEntries(new FormData(form)), store.get('tested'), $('basesOnly').checked, W.preview && W.preview.length, S.basePatch && S.basePatch.name]);

  /**
   * The HD texture pack of every edited texture, named the way Dolphin names the texture of the base it is played on.
   * opts.both: names for JP and for the chosen translation base (two copies where they differ); opts.mips: _mipN
   * levels (exact halves) when the game's texture has mips. -> {files: {'<name>.png': bytes}, report}
   * report: {tags (the bases the names were computed for), differ [{member, jp, base}], shared [names two edits share
   * with the same picture], conflicts [names two edits with different pictures would both write], ui (UI textures)}
   */
  async function hdTextures({ both = $('hdBase').value === 'both', mips = $('hdMips').checked } = {}) {
    const files = {}, byPath = new Map(), report = { tags: [], differ: [], shared: [], conflicts: [], ui: 0, mipFiles: 0 };
    for (const h of S.hd.values()) byPath.set(h.path, [...(byPath.get(h.path) || []), h]);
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
    const mode = $('texMode').value;
    if (!S.edits.size && !(mode === 'b' && S.hd.size)) throw new Error('Belum ada perubahan untuk diekspor.');
    if (S.game.original === false) throw new Error(`Game yang dibuka "${S.game.known || 'bukan dump asli'}". Paket .sb3umod berisi selisih dari disc ASLI: buka dump asli Jepang (RVZ/ISO yang belum dipatch).`);
    const meta = readMeta();
    $('modLog').textContent = '';
    let edits = S.edits;
    const extra = {}, notes = [];
    if (mode === 'b') {
      // texture edits travel as the Dolphin pack: their members go back to the original in the ARC ops
      edits = new Map();
      for (const [p, arc] of S.edits) {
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
    const pkg = await buildPackage({ meta, edits, game: S.game, log: t => busyText(t), heads: await copyHeads(edits), extra });
    busyText('Memeriksa paket (diterapkan ulang ke game)…');
    const check = await applyPackages(S.game, [await readPackage(pkg.bytes)]);
    if (check.refused.length) throw new Error('Paket gagal diperiksa: ' + check.refused[0][1]);
    W.checked = { pkg, check, notes, stamp: st };
    return W.checked;
  }
  function reportHtml(r) {
    const m = r.pkg.manifest;
    return [`<div class="k">${icon('circle-check')} Lolos: paket diterapkan ulang ke game-mu tanpa masalah.</div>`,
      `<div><b>${esc(m.name)}</b> ${esc(m.version)} · <span class="mono">${esc(m.id)}</span> · ${m.files.length} file · ${(r.pkg.bytes.length / 1024).toFixed(0)} KB${W.preview ? ' · preview.jpg' : ''}</div>`,
      `<div class="muted">Base: ${m.bases.any ? 'semua' : 'hanya ' + esc(m.bases.tested.join(', '))} · diuji: ${esc(m.bases.tested.join(', ') || '-')}</div>`,
      ...m.files.map(f => `<div class="mono xs">${esc(f.path.replace('nativeWii/rom/', ''))} · ${f.kind === 'arc' ? (f.members || []).length + ' member' : f.op}</div>`),
      ...r.pkg.copies.map(c => `<div class="xs muted">+ salinan: ${esc(c)}</div>`),
      ...r.notes.map(n => `<div class="w">${esc(n)}</div>`)].join('');
  }
  $('checkBtn').onclick = async () => {
    const done = busy('Membuat dan memeriksa paket…');
    try {
      const r = await makePackage();
      $('checkReport').innerHTML = reportHtml(r);
      toast('Paket lolos pemeriksaan.', { action: { label: 'Ekspor', run: () => show('export') } });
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
      download(r.pkg.bytes, `${r.pkg.manifest.id}-${r.pkg.manifest.version}.sb3umod`);
      toast(`${r.pkg.manifest.id}-${r.pkg.manifest.version}.sb3umod diunduh.`);
    } catch (e) { log('Gagal: ' + e.message); toastErr(e); } finally { done(); summaries(); }
  };

  $('riivBtn').onclick = async () => {
    const done = busy('Membuat zip Riivolution…');
    try {
      const { pkg } = await makePackage();
      let base = async () => null;
      if (S.basePatch) {
        const needed = pkg.manifest.files.map(f => f.path);
        busyText('Membaca patch terjemahan…');
        const files = await readTranslationPatch(S.basePatch, needed, S.game, (i, n) => busyText(`Membaca patch terjemahan… ${i}/${n}`));
        log(`Patch terjemahan: ${files.size} dari ${needed.length} file ikut dari patch.`);
        base = async p => files.get(p) || null;
      }
      busyText('Menggabungkan…');
      const res = await applyPackages(S.game, [await readPackage(pkg.bytes)], base);
      if (res.refused.length) throw new Error(res.refused[0][1]);
      download(riivolutionZip(res.files, res.create), `sb3umods-${pkg.manifest.id}-riivolution.zip`, 'application/zip');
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

  $('openPkg').onchange = async e => {
    const f = e.target.files[0];
    e.target.value = '';
    if (!f) return;
    const done = busy('Membuka paket…');
    try {
      const p = await readPackage(new Uint8Array(await f.arrayBuffer()));
      const res = await applyPackages(S.game, [p]);
      if (res.refused.length) throw new Error(res.refused[0][1]);
      await record(`Buka paket ${p.manifest.id} ${p.manifest.version}`, async () => {
        for (const [path, bytes] of res.files) {
          S.edits.set(path, Arc.parse(bytes));
          const n = new Map();
          const fe = p.manifest.files.find(x => x.path === path);
          for (const m of (fe && fe.members) || []) n.set(m.member + ':' + parseInt(m.type, 16), `dari paket ${p.manifest.id} ${p.manifest.version}`);
          S.notes.set(path, n);
          await ctx.pruneEdits(path);
        }
      });
      for (const k of ['id', 'name', 'version', 'author', 'description', 'license']) if (form.elements[k]) form.elements[k].value = p.manifest[k] || '';
      store.set('meta', Object.fromEntries(new FormData(form)));
      if (p.manifest.bases && p.manifest.bases.tested) { store.set('tested', p.manifest.bases.tested); store.set('testedExtra', p.manifest.bases.tested.filter(t => t !== 'jp')); store.set('basesOnly', p.manifest.bases.any === false); renderBases(); }
      if (p.files && p.files['preview.jpg']) await setPreview(new Blob([p.files['preview.jpg']], { type: 'image/jpeg' }), 'dari paket');
      log(`Paket ${p.manifest.name} ${p.manifest.version} dibuka: ${res.files.size} file.`);
      toast(`Paket ${p.manifest.name} ${p.manifest.version} dibuka: ${res.files.size} file.`);
      await refreshAfterPackage();
    } catch (err) { toastErr(err, 'Paket tidak bisa dibuka'); } finally { done(); summaries(); }
  };

  $('texMode').onchange = summaries;
  $('hdBase').onchange = summaries;
  $('hdMips').onchange = summaries;
  show('info');
  return { show, summaries, renderBases, enter: () => { summaries(); if (W.step === 'info' && !W.preview) autoPreview(); }, state: W };
}
