// Golden outputs for the native app's JVM tests, made by the web studio's own modules (docs/modstudio/js) from the
// player's game files (read-only):
//   node apps/android-native/golden/make_golden.mjs <files root holding nativeWii/> [suite ...]
// Writes apps/android-native/core/src/test/resources/golden/<suite>.tsv: one case per line, "case \t sha256 \t json"
// (the JSON only for detail cases). The Kotlin tests build the same JSON from their own port and compare.
import { readFileSync, writeFileSync, mkdirSync, readdirSync, existsSync, statSync, openSync, readSync, closeSync } from 'node:fs';
import { createHash } from 'node:crypto';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { register } from 'node:module';

const here = path.dirname(fileURLToPath(import.meta.url));
// the studio's view modules import 'three' (an import map in the page) and read matchMedia at load
register(pathToFileURL(path.join(here, 'three-resolve.mjs')).href);
globalThis.matchMedia ??= () => ({ matches: false, addEventListener() {}, removeEventListener() {} });
const JS = path.resolve(here, '../../../docs/modstudio/js');
const OUT = path.resolve(here, '../core/src/test/resources/golden');
const imp = m => import(new URL('file:///' + path.join(JS, m).replace(/\\/g, '/')).href);

const { Arc, TYPES } = await imp('arc.js');
const { zlibSync, zipSync, unzipSync, strFromU8 } = await import(new URL('file:///' + path.resolve(JS, '../vendor/fflate-0.8.2/fflate.esm.js').replace(/\\/g, '/')).href);

const [root, ...only] = process.argv.slice(2);
if (!root || !existsSync(path.join(root, 'nativeWii'))) { console.error('usage: node make_golden.mjs <files root> [suite ...]'); process.exit(2); }
const R = p => new Uint8Array(readFileSync(path.join(root, p)));
const sha = u8 => createHash('sha256').update(u8 instanceof Uint8Array ? u8 : new Uint8Array(u8.buffer, u8.byteOffset, u8.byteLength)).digest('hex');
const shaS = s => createHash('sha256').update(s, 'utf8').digest('hex');
/** typed array -> sha256 of its bytes (little-endian, as the Kotlin LE helpers write them) */
const th = a => (a == null ? null : sha(new Uint8Array(a.buffer, a.byteOffset, a.byteLength)));
const ls = dir => readdirSync(path.join(root, dir)).sort();

// deterministic synthetic inputs (xorshift32; the Kotlin test has the same generator)
function synth(kind, n, seed = 2463534242) {
  const out = new Uint8Array(n);
  let x = seed >>> 0;
  const next = () => { x ^= x << 13; x >>>= 0; x ^= x >>> 17; x ^= x << 5; x >>>= 0; return x; };
  for (let i = 0; i < n; i++) {
    const r = next();
    if (kind === 'random') out[i] = r & 255;
    else if (kind === 'text') out[i] = 97 + (r % 7);                 // small alphabet: many matches
    else if (kind === 'runs') out[i] = (i >> 9) & 3 ? (r & 3) : 0;    // long runs of zeros + noise
    else out[i] = 0;
  }
  return out;
}
const SYNTH = [['zero', 0], ['zero', 1], ['zero', 100], ['random', 1000], ['text', 70000], ['runs', 200000], ['random', 70000], ['zero', 300000], ['text', 5]];

class Suite {
  constructor(name) { this.name = name; this.lines = []; this.n = 0; }
  add(id, obj, detail = false) {
    const s = JSON.stringify(obj);
    this.lines.push(`${id}\t${shaS(s)}\t${detail ? s : ''}`); this.n++;
  }
  write() { mkdirSync(OUT, { recursive: true }); writeFileSync(path.join(OUT, this.name + '.tsv'), this.lines.join('\n') + '\n'); console.log(`${this.name}: ${this.n} cases`); }
}

const PLS = ['pl008', 'pl000'];
const charArcs = pl => ls(`nativeWii/rom/player/${pl}`).filter(f => f.endsWith('.arc')).map(f => `nativeWii/rom/player/${pl}/${f}`);

const suites = {
  // fflate zlibSync / zipSync on synthetic data and on game members
  zlib() {
    const s = new Suite('zlib');
    for (const [k, n] of SYNTH) for (const lv of [6, 1, 0, 9]) {
      const z = zlibSync(synth(k, n), { level: lv });
      s.add(`synth:${k}:${n}:${lv}`, { len: z.length, sha: sha(z) }, true);
    }
    const p = 'nativeWii/rom/player/pl008/pl008_model.arc', arc = Arc.parse(R(p));
    for (const m of arc.members) for (const lv of [6, 1]) {
      const z = zlibSync(m.data, { level: lv });
      s.add(`member:${p}:${m.key}:${lv}`, { len: z.length, sha: sha(z) }, true);
    }
    const files = {};
    for (const [k, n] of SYNTH.slice(0, 6)) files[`d/${k}${n}.bin`] = [synth(k, n), { level: n % 2 ? 1 : 6, mtime: new Date(Date.UTC(2026, 0, 1)) }];
    files['stored.png'] = [synth('random', 3000), { level: 0, mtime: new Date(Date.UTC(2026, 0, 1)) }];
    const z = zipSync(files);
    s.add('zip:synth', { len: z.length, sha: sha(z), tz: new Date(Date.UTC(2026, 0, 1)).getTimezoneOffset() }, true);
    s.write();
  },
  // ARC parse, members, untouched rebuild, full re-deflate rebuild
  arc() {
    const s = new Suite('arc');
    const paths = [...PLS.flatMap(charArcs), 'nativeWii/rom/stage/st001/m001.arc', 'nativeWii/rom/jpn/init_wii.arc', 'nativeWii/rom/battle.arc'];
    for (const p of paths) {
      const raw = R(p), arc = Arc.parse(raw);
      const members = arc.members.map(m => [m.name, m.type, m.flags, m.size, m.raw.length, sha(m.data)]);
      const same = arc.build();
      for (const m of arc.members) m.setData(m.data);
      const again = arc.build();
      s.add(p, { version: arc.version, members, rebuild: sha(same), rebuildEqual: sha(same) === sha(raw.subarray(0, same.length)), redeflate: sha(again), redeflateLen: again.length },
        p.endsWith('pl008_wep00.arc'));
    }
    s.write();
  },
  // TEX: parse, decode every level, rebuild; encoders / retexture / palettes on the first textures of each ARC
  tex() {
    const s = new Suite('tex');
    for (const [p, heavy] of TEX_ARCS) {
      const arc = Arc.parse(R(p));
      let k = 0;
      for (const m of arc.members) {
        if (m.type !== TYPES.TEX) continue;
        const d = m.data, t = parseTex(d), plt = arc.get(m.name, TYPES.PLT), pd = plt ? plt.data : null;
        const out = { fmt: t.fmt, width: t.width, height: t.height, mips: t.mips, levels: t.levels.map(L => [L.w, L.h, L.off, L.size]),
          tex0: t.tex0, flags: t.flags, name: t.name, minLod: t.minLod, maxLod: t.maxLod,
          rgba: t.levels.map((L, i) => sha(texRGBA(d, pd, i).rgba)) };
        const data = d.subarray(t.levels[0].off, t.levels[t.mips - 1].off + t.levels[t.mips - 1].size);
        const again = buildTex({ name: t.name, fmt: t.fmt, width: t.width, height: t.height, mips: t.mips, data, flags: t.flags, minLod: t.minLod, size: d.length });
        out.rebuild = sha(again); out.rebuildSame = out.rebuild === sha(d);
        if (k++ < heavy) {
          const { rgba, w, h } = texRGBA(d, pd, 0);
          out.cmpr = sha(encodeCMPR(rgba, w, h));
          out.enc = [0, 1, 2, 3, 4, 5, 6].map(f => sha(encodeLevel(rgba, w, h, f)));
          out.down = sha(downsample(rgba, w, h));
          if (w >= 8 && h >= 8) {
            out.retex = sha(retexture(d, rgba, w, h));
            out.retexHalf = sha(retexture(d, downsample(rgba, w, h), w >> 1, h >> 1));
          }
          out.mips = sha(encodeMips(rgba, w, h, 14, 3));
          if (pd && [8, 9, 10].includes(t.fmt)) {
            const pl = parsePlt(pd), pi = paletteImage(pd);
            out.plt = { fmt: pl.fmt, count: pl.count, dataOff: pl.dataOff, entries: sha(new Uint16Array(pl.entries)) };
            out.keep = sha(retextureKeep(d, rgba, w, h, pd));
            const r = retexturePalette(d, pd, rgba, w, h);
            out.repal = [sha(r.tex), sha(r.plt)];
            out.median = sha(medianCut(rgba, 16));
            out.recol = sha(recolourPalette(pd, (im, n) => { const o = im.slice(); for (let i = 0; i < n; i += 2) { o[i * 4] = im[i * 4 + 1]; o[i * 4 + 1] = im[i * 4 + 2]; o[i * 4 + 2] = im[i * 4]; } return o; }));
            out.entries = Array.from({ length: pl.count }, (_, i) => paletteEntry(pi.rgba[i * 4], pi.rgba[i * 4 + 1], pi.rgba[i * 4 + 2], 255 - pi.rgba[i * 4 + 3], pl.fmt));
            out.withEntries = sha(withPaletteEntries(pd, out.entries));
            out.entries = sha(new Uint16Array(out.entries));
          }
        }
        s.add(`${p}|${m.name}`, out, k === 1);
      }
    }
    s.write();
  },
  // RMD: wrapper, bones, envelopes, materials (+ GX state, TEV GLSL, CPU TEV), geometry, draws; setTexPaths
  rmd() {
    const s = new Suite('rmd');
    const sample = (map, coord) => [((map * 37 + coord * 11) % 100) / 100, 0.5, 0.25, 0.75];
    const evalTry = gx => { try { return evalTev(gx, sample); } catch (e) { return 'error'; } };
    let first = true;
    for (const p of RMD_ARCS) {
      const arc = Arc.parse(R(p));
      for (const m of arc.members) {
        if (m.type !== TYPES.RMD) continue;
        let out;
        try {
          const r = parseRmd(m.data), w = r.wrapper;
          out = {
            wrapper: [w.version, w.texCount, w.joints, w.nodes, w.texTable, w.texPaths, w.bres, w.bresSize,
              w.records.map(x => [x.joint, x.parent, x.sym, x.index, x.node, x.mtx, Array.from(x.offset), th(x.local)])],
            bones: r.bones.map(b => [b.name, b.off, b.index, b.mtx, b.flags, Array.from(b.scale), Array.from(b.rot), Array.from(b.trans), th(b.bind), b.parent]),
            mtxToBone: th(r.mtxToBone), blends: [...r.blends].map(([id, ws]) => [id, ws]),
            materials: r.materials.map(x => [x.name, x.index, x.xlu, x.cull, x.layers, x.gx, x.gx ? shaS(tevFragment(x.gx)) : null, x.gx ? evalTry(x.gx) : null]),
            objects: r.objects.map(o => [o.name, o.index, o.single, o.tris, ...['pos', 'nrm', 'uv', 'uv1', 'col', 'skinI', 'skinW', 'index', 'uvi'].map(k => th(o.geometry[k]))]),
            draws: r.draws.map(x => [x.mat, x.obj, x.bone, x.prio, x.xlu]), textures: r.textures, numViewMtx: r.numViewMtx,
            setTexSame: sha(setTexPaths(m.data, w.texPaths)) === sha(m.data), setTexMoved: sha(setTexPaths(m.data, w.texPaths.map(q => q + '_x'))),
          };
        } catch (e) { out = { error: e.message }; }
        s.add(`${p}|${m.name}`, out, first);
        first = false;
      }
    }
    s.write();
  },
  // LMT: motion lists, decoded tracks, and the pose of the character's model at a few frames
  lmt() {
    const s = new Suite('lmt');
    let first = true;
    for (const pl of ['pl008', 'pl000']) {
      const model = parseRmd(Arc.parse(R(`nativeWii/rom/player/${pl}/${pl}_model.arc`)).members.find(m => m.type === TYPES.RMD).data);
      const poser = new Poser(model);
      s.add(`${pl}|rest`, { bind: th(Float64Array.from(poser.bind.flatMap(m => [...m]))), restQ: th(Float64Array.from(poser.restQ.flat())),
        localBind: th(Float64Array.from(poser.localBind.flatMap(m => [...m]))) }, true);
      for (const f of [`${pl}.arc`, `${pl}_def.arc`, `${pl}_id.arc`]) {
        const p = `nativeWii/rom/player/${pl}/${f}`;
        if (!existsSync(path.join(root, p))) continue;
        const arc = Arc.parse(R(p));
        for (const m of arc.members) {
          if (m.type !== TYPES.LMT) continue;
          const list = listMotions(m.data);
          const base = m.name.split('\\').pop();
          s.add(`${p}|${m.name}|list`, { list: list.map(x => [x.index, x.off, x.tracks, x.frames, x.loop]), set: motionSetLabel(base, pl),
            labels: list.map(x => motionLabel(base, pl, x)) }, first);
          list.slice(0, 12).forEach((ref, k) => {
            const mo = readMotion(m.data, ref);
            const tracks = mo.tracks.map(t => [t.joint, t.jtype, t.usage, t.type, t.weight, t.size, t.off, t.ref, t.ext, shaS(JSON.stringify(t.keys))]);
            const frames = [0, 1.5, ref.frames / 2, ref.frames + 3];
            const poses = frames.map(fr => th(Float64Array.from(poser.pose(mo, fr, { root: k % 2 === 1 }).flatMap(x => [...x]))));
            s.add(`${p}|${m.name}|${ref.index}`, { index: mo.index, frames: mo.frames, loop: mo.loop, tracks, poses }, first && k === 0);
          });
          first = false;
        }
      }
    }
    s.write();
  },
  // XFS + LDS of every stage ARC; LDS, MCL and captions of a sample of cutscenes
  sched() {
    const xfs = new Suite('xfs'), lds = new Suite('lds'), mcl = new Suite('mcl'), cap = new Suite('captions');
    const xj = v => (v instanceof Uint8Array ? 'bytes:' + Buffer.from(v).toString('hex') : Array.isArray(v) ? v.map(xj)
      : v && typeof v === 'object' && v.$class !== undefined ? Object.fromEntries(Object.entries(v).map(([k, x]) => [k, xj(x)])) : v);
    const ldsJson = L => L.objects.map(o => [o.name, o.hash, o.kind, [...o.props].map(([k, p]) => [k, p.type, p.keys.map(x => [x.frame, x.interp, x.value])])]);
    const stageArcs = ls('nativeWii/rom/stage').filter(d => !d.includes('.')).flatMap(d => ls(`nativeWii/rom/stage/${d}`).filter(f => f.endsWith('.arc')).map(f => `nativeWii/rom/stage/${d}/${f}`));
    const demoArcs = ['evi', 'evm', 'evp', 'evr', 'evs', 'evt'].flatMap(g => ls(`nativeWii/rom/demo/${g}`).filter(f => f.endsWith('.arc')).filter((_, i) => i % 9 === 0).map(f => `nativeWii/rom/demo/${g}/${f}`));
    let fx = true, fl = true, fm = true, fc = true;
    for (const p of [...stageArcs, ...demoArcs]) {
      const arc = Arc.parse(R(p));
      for (const m of arc.members) {
        let d; try { d = m.data; } catch { continue; }
        if (isXfs(d) && p.includes('/stage/')) {
          let out;
          try {
            const r = parseXfs(d), sch = xfsSchema(d);
            out = { version: sch.version, dataAt: sch.dataAt, classes: sch.classes.map(c => [c.hash, c.props.map(q => [q.name, q.type, q.attr, q.size])]),
              tree: shaS(JSON.stringify(xj(r.root))), objects: [...xfsObjects(r.root)].map(o => [o.$class, o.$id]) };
            if (fx && JSON.stringify(xj(r.root)).length < 4000) { out.treeJson = xj(r.root); }
          } catch (e) {
            let loose = null;
            try { const r = parseXfs(d, { strict: false }); loose = { warnings: r.warnings, tree: shaS(JSON.stringify(xj(r.root))) }; } catch (e2) { loose = { error: e2.message }; }
            out = { error: e.message, loose };
          }
          xfs.add(`${p}|${m.name}|${m.type >>> 0}`, out, fx && !!out.treeJson); if (out.treeJson) fx = false;
        }
        if (m.type === 0x4c0db839 && isLds(d)) {
          let out;
          try { const L = parseLds(d); out = { objects: shaS(JSON.stringify(ldsJson(L))), names: L.objects.map(o => o.name),
            light: ldsFirst(L, 'scr_InfiniteLight', 'mDir') ?? null, fog: ldsFirst(L, 'obj_keyLight', 'mColor') ?? null };
            if (fl && JSON.stringify(ldsJson(L)).length < 6000) out.json = ldsJson(L);
          } catch (e) { out = { error: e.message }; }
          lds.add(`${p}|${m.name}`, out, fl && !!out.json); if (out.json) fl = false;
        }
        if (m.type === MCL_TYPE && isMcl(d)) {
          let out;
          try {
            const cs = parseMcl(d);
            out = cs.map(c => [c.frames, c.aspect, th(c.eye), th(c.target), th(c.quat), th(c.fov),
              [0, 0.5, c.frames / 3, c.frames - 1.25, c.frames + 2].map(f => { const a = cameraAt(c, f); return [a.eye, a.target, a.quat, a.fov]; })]);
          } catch (e) { out = { error: e.message }; }
          mcl.add(`${p}|${m.name}`, out, fm); fm = false;
        }
        if (m.name === CAP && m.type === MSG_T) {
          const f = arc.get(CAP, FNT_T);
          const S = parseMsg(d), F = f ? parseFnt(f.data) : null;
          cap.add(`${p}|msg`, { strings: S.map(x => (x ? shaS(JSON.stringify(x)) : null)), font: F && [F.height, shaS(JSON.stringify(F.glyphs))] }, fc);
          fc = false;
        }
      }
    }
    for (const s of [xfs, lds, mcl, cap]) s.write();
  },
  // LSP layouts: every layout of the menu ARCs (first ARC per name) + the battle HUD
  lsp() {
    const s = new Suite('lsp');
    const all = [];
    (function walk(d) { for (const e of ls(d)) { const p = `${d}/${e}`; if (!e.includes('.')) walk(p); else if (e.endsWith('.arc')) all.push(p); } })('nativeWii/rom/jpn');
    const files = [...all, 'nativeWii/rom/stage/st001/m001.arc'];
    const seen = new Set();
    let first = true;
    for (const p of files) {
      let arc; try { arc = Arc.parse(R(p)); } catch { continue; }
      for (const m of arc.members) {
        if (m.type !== LSP_TYPE || seen.has(m.name)) continue;
        seen.add(m.name);
        let out;
        try {
          const L = parseLsp(m.data), cache = new Map();
          out = { version: L.version, anims: L.anims, panes: L.panes.map(q => [q.index, q.pos, q.rot, q.scale, q.visible, q.parent, q.id, q.kind, q.flags, q.rect, q.uv, q.colors, q.name, q.texture]),
            mats: th(Float64Array.from(L.panes.flatMap((_, i) => paneMatrix(L.panes, i, cache)))), shown: L.panes.map((_, i) => paneShown(L.panes, i)) };
        } catch (e) { out = { error: e.message }; }
        s.add(`${p}|${m.name}`, out, first); first = false;
      }
    }
    s.write();
  },
  // Dolphin names, mip sampling and HD mip chains; XXH64 on synthetic data
  dolphin() {
    const s = new Suite('dolphin');
    for (let n = 0; n < 80; n += 3) s.add(`xxh:${n}`, { h: xxh64(synth('random', n, 77 + n)).toString(16).padStart(16, '0') }, n === 0);
    for (const [p] of TEX_ARCS) {
      const arc = Arc.parse(R(p));
      let k = 0;
      for (const m of arc.members) {
        if (m.type !== TYPES.TEX) continue;
        const plt = arc.get(m.name, TYPES.PLT), pd = plt ? plt.data : null;
        const out = { name: dolphinName(m.data, pd), flat: dolphinName(m.data, pd, { mipmapped: false }), mip: mipSampling(arc, m.name, '/' + p) ?? null };
        if (k++ < 2) { const r = texRGBA(m.data, pd); out.chain = mipChain(r.rgba, r.w, r.h, 4).map(L => [L.w, L.h, sha(L.rgba)]); }
        s.add(`${p}|${m.name}`, out, k === 1);
      }
    }
    s.write();
  },
  // VCDIFF encode (and the patcher's decoder) on members and synthetic edits
  vcdiff() {
    const s = new Suite('vcdiff');
    const mutate = (src, seed) => {
      const a = Array.from(src); let x = seed;
      for (let i = 0; i < a.length; i += 997) a[i] ^= 0x55;
      a.splice(a.length >> 1, 0, ...synth('text', 100, seed));
      a.splice(a.length >> 2, Math.min(50, a.length >> 3));
      return new Uint8Array(a);
    };
    const cases = [];
    const arc = Arc.parse(R('nativeWii/rom/player/pl008/pl008_model.arc'));
    arc.members.slice(0, 6).forEach((m, i) => cases.push([`member:${m.key}`, m.data, mutate(m.data, 11 + i)]));
    cases.push(['empty-source', new Uint8Array(0), synth('text', 5000, 5)]);
    cases.push(['same', synth('random', 3000, 9), synth('random', 3000, 9)]);
    const big = synth('runs', 9 << 20, 3);
    cases.push(['multiwindow', big.subarray(0, 5 << 20), mutate(big.subarray(0, 1 << 20), 4).length ? new Uint8Array([...mutate(big.subarray(0, 1 << 20), 4), ...big.subarray(1 << 20)]) : big]);
    for (const [id, src, dst] of cases) {
      const v = vcdiffEncode(src, dst), back = vcdiffDecode(src, v, dst.length);
      s.add(`${id}`, { len: v.length, sha: sha(v), ok: sha(back) === sha(dst), dst: sha(dst) }, true);
    }
    s.write();
  },
  // weapon swaps and weapon placement on the body
  weapons() {
    const s = new Suite('weapons');
    for (const pl of ['pl008', 'pl000', 'pl020', 'pl004']) {
      const P = n => `nativeWii/rom/player/${pl}/${pl}_${n}.arc`, A = n => Arc.parse(R(P(n)));
      const defArc = A('def');
      for (const [a, b] of [['wep00', 'wep01'], ['wep01', 'wep00'], ['wep02_2p', 'wep05'], ['wep06', 'wep03_2p']]) {
        if (!existsSync(path.join(root, P(a))) || !existsSync(path.join(root, P(b)))) continue;
        const r = planSwap({ pl, srcArc: A(a), dstArc: A(b), srcPath: P(a), dstPath: P(b), defArc });
        s.add(`${pl}|${a}|${b}`, { arc: r.arc ? sha(r.arc.build()) : null, mapping: r.mapping, warnings: r.warnings, errors: r.errors }, pl === 'pl008' && a === 'wep00');
      }
      const body = parseRmd(A('model').members.find(m => m.type === TYPES.RMD).data);
      for (const w of ['wep00', 'def']) {
        const models = A(w).members.filter(m => m.type === TYPES.RMD).map(m => ({ name: m.name, model: parseRmd(m.data) }));
        const r = weaponPlan(body, models);
        s.add(`${pl}|plan|${w}`, { plan: r.plan.map(x => [x.name, x.attach, x.where]), skipped: r.skipped.map(x => [x.name, x.why]) }, false);
      }
    }
    s.write();
  },
  // texture index, categories and groups over a few folders
  texindex() {
    const s = new Suite('texindex');
    const paths = [];
    for (const dir of ['nativeWii/rom/player/pl008', 'nativeWii/rom/stage/st001', 'nativeWii/rom/jpn/common', 'nativeWii/rom/enemy']) {
      if (!existsSync(path.join(root, dir))) continue;
      for (const f of ls(dir)) if (f.endsWith('.arc')) paths.push(`${dir}/${f}`);
    }
    const tables = {};
    for (const p of paths) { const a = Arc.parse(R(p)); tables[p] = a.members.map(m => [m.name, m.type, m.size]); }
    const arcs = [], names = [], nameId = new Map(), rows = [];
    for (const p of [...paths].sort()) {
      const t = tables[p]; const plts = new Set(t.filter(([, ty]) => ty === 0x619cf7e7).map(([n]) => n)); let ai = -1;
      for (const [n, ty, size] of t) { if (ty !== 0x241f5deb) continue; if (ai < 0) { ai = arcs.length; arcs.push(p); } let ni = nameId.get(n); if (ni === undefined) { ni = names.length; names.push(n); nameId.set(n, ni); } rows.push(ai, ni, size, plts.has(n) ? 1 : 0); }
    }
    s.add('index', { paths, arcs, names: shaS(JSON.stringify(names)), rows: th(Uint32Array.from(rows)), count: rows.length / 4 }, false);
    s.add('categories', { cats: shaS(JSON.stringify(names.map(n => [categoryOf(n), groupOf(n)]))), sample: names.slice(0, 40).map(n => [n, categoryOf(n), groupOf(n)]) }, true);
    s.add('folders', paths.concat(['nativeWii/rom/battle.arc', 'nativeWii/sound/x.brsar', 'nativeWii']).map(folderOf), true);
    s.write();
  },
  // the app's edit -> export path, as studio.js / modwizard.js do it: a character texture recoloured as a whole
  // (commitTexture), a weapon set swapped into another slot (wepApply), the package made with the copies of shared
  // members (makePackage, texture mode a), applied again, the Riivolution zip; the HD pack's names and pictures
  studioflow: async () => {
    const s = new Suite('studioflow');
    const all = [];
    (function walk(d) { for (const e of ls(d)) { const p = `${d}/${e}`; if (statSync(path.join(root, p)).isDirectory()) walk(p); else all.push(p); } })('nativeWii/rom');
    const headReader = async p => {
      const fd = openSync(path.join(root, p), 'r');
      try {
        const h = Buffer.alloc(8); readSync(fd, h, 0, 8, 0);
        const n = (h[6] << 8) | h[7], t = Buffer.alloc(8 + n * 80); readSync(fd, t, 0, t.length, 0);
        return new Uint8Array(t.buffer, t.byteOffset, t.length);
      } finally { closeSync(fd); }
    };
    const game = new MapGame(async p => (existsSync(path.join(root, p)) ? R(p) : null), all, headReader);
    const S = { edits: new Map(), notes: new Map(), hd: new Map() };
    const getArc = p => S.edits.get(p) || Arc.parse(R(p));
    const pruneEdits = p => {
      const arc = S.edits.get(p); if (!arc) return;
      const orig = Arc.parse(R(p)), n = S.notes.get(p) || new Map();
      let changed = arc.members.length !== orig.members.length;
      for (const m of arc.members) { const o = orig.get(m.name, m.type); if (o && (m.raw === o.raw || Buffer.compare(Buffer.from(m.data), Buffer.from(o.data)) === 0)) n.delete(m.name + ':' + m.type); else changed = true; }
      if (!changed) { S.edits.delete(p); S.notes.delete(p); }
    };
    const setMember = (p, name, type, data, note) => {
      let arc = S.edits.get(p);
      if (!arc) { arc = Arc.parse(R(p)); S.edits.set(p, arc); }
      arc.get(name, type).setData(data);
      const n = S.notes.get(p) || new Map(); n.set(name + ':' + type, note); S.notes.set(p, n);
      pruneEdits(p);
    };
    // 1. Karakter > Tekstur > Ubah warna (Seluruh tekstur), hue 40, sat 120 %, terang 90 %
    const mp = 'nativeWii/rom/player/pl000/pl000_model.arc', marc = getArc(mp);
    const tm = marc.members.find(m => m.type === TYPES.TEX && ![8, 9, 10].includes(parseTex(m.data).fmt));
    const short = tm.name.slice(tm.name.lastIndexOf(String.fromCharCode(92)) + 1), info = parseTex(tm.data), L = info.levels[0];
    const orig = texRGBA(tm.data, null).rgba;
    const params = { hue: 40, sat: 120 / 100, val: 90 / 100, colorize: false, colorHue: 40 };
    const work = recolour(orig, null, params), note = 'warna: hue 40°, sat 120%, terang 90%';
    const data = retexture(tm.data, work, L.w, L.h);
    S.hd.set(mp + '|' + tm.name, { path: mp, member: tm.name, rgba: work, w: L.w, h: L.h, origW: info.width, origH: info.height, note, inMember: true });
    setMember(mp, tm.name, TYPES.TEX, data, `${short}: ${note}`);
    // 2. Senjata: set wep00 into slot wep01 (pl008)
    const P = n => `nativeWii/rom/player/pl008/pl008_${n}.arc`, src = P('wep00'), dst = P('wep01');
    const plan = planSwap({ pl: 'pl008', srcArc: getArc(src), dstArc: Arc.parse(R(dst)), srcPath: src, dstPath: dst, defArc: getArc(P('def')) });
    S.edits.set(dst, plan.arc);
    const n = new Map();
    for (const m of plan.arc.members) n.set(m.name + ':' + m.type, `tukar senjata: ${src.split('/').pop()} → ${dst.split('/').pop()}`);
    S.notes.set(dst, n);
    pruneEdits(dst);
    // 3. Mod: Info, Periksa (texture mode a), Ekspor
    const meta = { id: 'studio-flow', name: 'Studio flow', version: '1.0', author: 'test', description: 'uji', app_min: '1.0.8.1', bases: { any: true, tested: ['jp'] } };
    meta.license = 'CC BY 4.0';
    const paths = copyCandidates(game);
    const t = await game.heads(paths);
    const heads = Object.fromEntries(paths.filter(p => t[p]).map(p => [p, t[p]]));
    const built = await buildPackage({ meta, edits: S.edits, game, heads, extra: {}, log: () => {} });
    const check = await applyPackages(game, [await readPackage(built.bytes)]);
    const notes = [...S.notes].map(([p, m]) => [p, [...m]]);
    s.add('package', { texture: [mp, tm.name], notes, bytes: sha(built.bytes), len: built.bytes.length, manifest: built.manifest, copies: built.copies,
      applied: [...check.files].map(([p, d]) => [p, sha(d)]), refused: check.refused, riiv: sha(riivolutionZip(check.files, check.create)) }, true);
    // 4. the HD pack for the JP disc (names + pictures; the PNG bytes come from the browser's encoder)
    const hd = [];
    for (const h of S.hd.values()) {
      const jp = Arc.parse(R(h.path)), m = jp.get(h.member, TYPES.TEX), pl = jp.get(h.member, TYPES.PLT);
      const name = dolphinName(m.data, pl && pl.data, { mipmapped: mipSampling(jp, h.member, h.path) }), mips = parseTex(m.data).mips;
      hd.push([name, h.w, h.h, sha(h.rgba), mips > 1 ? mipChain(h.rgba, h.w, h.h, mips).map(x => [x.w, x.h, sha(x.rgba)]) : []]);
    }
    s.add('hd', hd, true);
    s.write();
  },
  // .sb3umod: build (copies, adds, removes, payload dedup), read, re-apply, Riivolution zip; precheck rules
  sb3umod: async () => {
    const s = new Suite('sb3umod');
    const all = [];
    (function walk(d) { for (const e of ls(d)) { const p = `${d}/${e}`; if (!e.includes('.')) walk(p); else all.push(p); } })('nativeWii/rom/player');
    for (const extraDir of ['nativeWii/rom/enemy', 'nativeWii/rom/demo/evp']) for (const f of ls(extraDir)) if (f.endsWith('.arc')) all.push(`${extraDir}/${f}`);
    const game = new MapGame(async p => (existsSync(path.join(root, p)) ? R(p) : null), all);
    const candidates = copyCandidates(game).filter(p => /\/(pl008|pl000|pl020)\/|enemy\/m00[1-3]\.arc|evp\/evp00[0-8]/.test(p));
    const heads = {};
    for (const p of candidates) { const a = Arc.parse(R(p)); heads[p] = a.members.map(m => [m.name, m.type, m.size]); }
    const edits = new Map();
    const mp = 'nativeWii/rom/player/pl008/pl008_model.arc', model = Arc.parse(R(mp));
    const tex = model.members.find(m => m.type === TYPES.TEX), r = texRGBA(tex.data);
    const inv = r.rgba.slice(); for (let i = 0; i < inv.length; i += 4) { inv[i] = 255 - inv[i]; inv[i + 1] = 255 - inv[i + 1]; }
    tex.setData(retexture(tex.data, inv, r.w, r.h));
    const rmd = model.members.find(m => m.type === TYPES.RMD), w = parseWrapper(rmd.data);
    const newTex = w.texPaths[0] + '_golden';
    rmd.setData(setTexPaths(rmd.data, [newTex, ...w.texPaths.slice(1)]));
    model.members.push(new Member(newTex, TYPES.TEX, tex.flags, { data: tex.data }));
    edits.set(mp, model);
    const wp = 'nativeWii/rom/player/pl008/pl008_wep01.arc', wep = Arc.parse(R(wp));
    wep.members.pop();
    edits.set(wp, wep);
    const meta = { id: 'golden-test', name: 'Golden test', version: '1.0', author: 'test', description: 'uji ñ ✓', license: 'CC BY 4.0', app_min: '1.0.8.1', bases: { any: true, tested: ['jp'] } };
    const extra = { 'preview.jpg': synth('random', 2000, 21), 'textures/tex1_64x64_0123456789abcdef_14.png': synth('random', 500, 22) };
    const built = await buildPackage({ meta, edits, game, heads, extra, log: () => {} });
    const pkg = await readPackage(built.bytes);
    const applied = await applyPackages(game, [pkg]);
    const files = [...applied.files].map(([p, d]) => [p, sha(d)]);
    s.add('build', { candidates, bytes: sha(built.bytes), len: built.bytes.length, manifest: built.manifest, copies: built.copies,
      read: pkg.sha256, applied: { files, create: applied.create, refused: applied.refused, kept: applied.kept },
      riiv: sha(riivolutionZip(applied.files, applied.create)), tz: new Date(Date.UTC(2026, 0, 1)).getTimezoneOffset() }, true);
    const P = (id, o = {}) => ({ manifest: { id, name: 'Mod ' + id, ...o } });
    const scen = [
      [[P('a'), P('b', { conflicts: ['a'] }), P('c', { requires: ['a'] }), P('d', { requires: ['zz'] })], 'jp'],
      [[P('x', { bases: { any: false, tested: ['id@1.4.1'] } }), P('y', { requires: ['x'] }), P('z', { conflicts: ['q'] }), P('q')], 'id@1.4.1'],
      [[P('x', { bases: { any: false, tested: ['id'] } }), P('y', { requires: ['w'] }), P('w')], 'jp'],
    ];
    scen.forEach(([pk, base], i) => s.add(`precheck:${i}`, precheck(pk, base), true));
    s.write();
  },
  // paint.js: UV islands, UV triangles, raster masks, dilate, colour masks, HSV recolour (pixels and palettes)
  paint() {
    const s = new Suite('paint');
    const params = [{ hue: 120, sat: 1.2, val: 0.9 }, { colorize: true, colorHue: 200, sat: 1.0 }, { hue: -45, sat: 0.5, val: 1.3 }];
    for (const pl of ['pl008', 'pl020']) {
      const p = `nativeWii/rom/player/${pl}/${pl}_model.arc`, arc = Arc.parse(R(p));
      const model = parseRmd(arc.members.find(m => m.type === TYPES.RMD).data);
      const tex = arc.members.find(m => m.type === TYPES.TEX), r = texRGBA(tex.data);
      model.objects.forEach((o, k) => {
        const g = o.geometry;
        if (!g.uv) return;
        const ids = uvIslands(g.index, g.uvi), tris = uvTris(g);
        const mask = rasterUV(new Uint8Array(r.w * r.h), r.w, r.h, tris), dil = dilate(mask, r.w, r.h, 2);
        const some = new Set([...new Set(ids)].slice(0, 2)), part = rasterUV(new Uint8Array(r.w * r.h), r.w, r.h, uvTris(g, ids, some));
        const out = { ids: th(ids), tris: th(tris), mask: sha(mask), dil: sha(dil), part: sha(part), islands: new Set(ids).size };
        if (k < 3) {
          const c = (Math.floor(r.h / 2) * r.w + Math.floor(r.w / 2)) * 4, col = [r.rgba[c], r.rgba[c + 1], r.rgba[c + 2]];
          out.colour = sha(colourMask(r.rgba, r.w, r.h, col, 18, dil));
          out.colourAll = sha(colourMask(r.rgba, r.w, r.h, [128, 128, 128], 30));
          const half = dil.map(v => (v ? 128 : 0));
          out.recol = params.map(q => [sha(recolour(r.rgba, dil, q)), sha(recolour(r.rgba, half, q)), sha(recolour(r.rgba, null, q))]);
        }
        s.add(`${p}|${o.name}`, out, k === 0 && pl === 'pl008');
      });
    }
    const q = Arc.parse(R('nativeWii/rom/battleQuest.arc'));
    let n = 0;
    for (const m of q.members) {
      if (m.type !== TYPES.TEX || n >= 10) continue;
      const plt = q.get(m.name, TYPES.PLT);
      if (!plt) continue;
      n++;
      s.add(`plt|${m.name}`, params.map(pr => sha(recolourPalette(plt.data, im => recolour(im, null, pr)))), n === 1);
    }
    s.write();
  },
  // the translation .patch as a base: header + the files a feature needs (needs SB3U_PATCH, a full SB3UPAT1 patch)
  basepatch: async () => {
    const pp = process.env.SB3U_PATCH || 'D:/basara_scratch/release_patches/SB3U-INDO-Full-v1.3.2.patch';
    if (!existsSync(pp)) { console.log('basepatch: no patch at ' + pp + ', skipped'); return; }
    const s = new Suite('basepatch');
    const all = [];
    (function walk(d) { for (const e of ls(d)) { const p = `${d}/${e}`; if (!e.includes('.')) walk(p); else all.push(p); } })('nativeWii/rom/jpn');
    const game = new MapGame(async p => (existsSync(path.join(root, p)) ? R(p) : null), [...all, 'nativeWii/rom/battle.arc']);
    const blob = await openAsBlob(pp);
    const h = await readPatchHeader(blob);
    s.add('header', { file: path.basename(pp), format: h.format, game: h.game, id: h.id, version: h.version, files: h.files }, true);
    const needed = ['nativeWii/rom/battle.arc', 'nativeWii/rom/jpn/init_wii.arc', 'nativeWii/rom/jpn/common/common.arc', 'nativeWii/rom/jpn/pause/pause.arc', 'nativeWii/rom/no/such.arc'];
    const got = await readTranslationPatch(blob, needed, game);
    s.add('files', { needed, got: [...got].map(([p, d]) => [p, d.length, sha(d)]) }, true);
    s.write();
  },
  // the MDL0 document: read, write unedited (same bytes as the disc), write with every block moved (spread)
  mdl0doc() {
    const s = new Suite('mdl0doc');
    const files = [...charArcs('pl008').filter(p => /_(model|wep|ev_)|_(def|id)\.arc$/.test(p)), 'nativeWii/rom/player/pl000/pl000_model.arc',
      'nativeWii/rom/player/pl020/pl020_model_2p.arc', 'nativeWii/rom/enemy/m001.arc', 'nativeWii/rom/stage/st001/st001.arc'];
    let first = true;
    for (const p of files) {
      const arc = Arc.parse(R(p));
      for (const m of arc.members) {
        if (m.type !== TYPES.RMD) continue;
        let out;
        try {
          const doc = readModel(m.data), w = writeModel(doc), sp = writeModel(doc, { spread: 8 });
          out = { same: sha(w) === sha(m.data), w: sha(w), spread: sha(sp), order: doc.order, texPaths: doc.texPaths, mtx: doc.mtx.length,
            counts: [doc.defs.length, doc.bones.length, ...ARRAYS.map(k => doc.arrays[k].length), doc.materials.length, doc.shaders.length, doc.shaderNames.length,
              doc.objects.length, doc.textures.length, doc.palettes.length],
            links: doc.textures.map(t => [t.name, t.refs]) };
        } catch (e) { out = { error: e.message }; }
        s.add(`${p}|${m.name}`, out, first); first = false;
      }
    }
    s.write();
  },
  // the 3D edits: rigid box on the head + skinned tube (envelopes) + material clone without env map, hide, remove
  mdl0build() {
    const s = new Suite('mdl0build');
    for (const [pl, f] of [['pl008', 'model'], ['pl008', 'model_2p'], ['pl000', 'model'], ['pl012', 'model'], ['pl020', 'model'], ['pl008', 'wep00']]) {
      const p = `nativeWii/rom/player/${pl}/${pl}_${f}.arc`, arc = Arc.parse(R(p));
      const rm = arc.members.find(m => m.type === TYPES.RMD && (f.startsWith('wep') || !/^wp/.test(m.short)));
      let out;
      try {
        const doc = readModel(rm.data), bones = boneTable(doc), hb = headBone(bones), draws = readDraws(doc);
        const mi = doc.materials.findIndex(m => draws.some(d => d.mat === ((m.raw[12] << 24 | m.raw[13] << 16 | m.raw[14] << 8 | m.raw[15]) >>> 0)));
        const cl = colourLayer(doc, mi), colour = doc.materials[mi].layers[cl].tex;
        const cm = cloneMaterial(doc, mi, { name: 'acc_test', tex: colour, noEnv: true });
        const cm2 = cloneMaterial(doc, mi, { alphaTest: true, cull: 0 });
        const hx = hb.bind[3], hy = hb.bind[7], hz = hb.bind[11];
        const bx = box(hx, hy + 22, hz, 9, 4, 9);
        const rep = addMesh(doc, { ...bx, bone: hb.i }, { name: 'hat_test', material: cm, cloneOf: mi });
        const par = bones[hb.parent >= 0 ? hb.parent : 0];
        const tb = tube([par.bind[3] + 14, par.bind[7], par.bind[11]], [hx + 14, hy, hz], 2.5);
        const J = new Uint16Array(tb.t.length * 4), W = new Float32Array(tb.t.length * 4);
        tb.t.forEach((t, v) => { J[4 * v] = par.i; J[4 * v + 1] = hb.i; W[4 * v] = 1 - t; W[4 * v + 1] = t; });
        const rep2 = addMesh(doc, { ...tb, joints: J, weights: W }, { name: 'tube_test', material: cm2, cloneOf: mi, doubleSided: true, maxInfluences: 2 });
        const nb = box(hx, hy, hz + 10, 3, 3, 3); delete nb.nrm;
        const rep3 = addMesh(doc, { ...nb, bone: hb.i }, { name: 'nonrm', material: mi });
        const bytes = writeModel(doc);
        const d2 = readModel(bytes), hk = d2.objects.findIndex(o => o.name === 'hat_test');
        hideObject(d2, hk); const hidden = writeModel(d2);
        removeObject(d2, hk); const removed = writeModel(d2);
        const rr = r => [r.object, r.name, r.tris, r.verts, r.batches, r.slotsMax, r.envelopesNew, r.numViewMtx, r.warnings, r.single, r.rigidBone];
        out = { head: hb.name, mi, cl, cm, cm2, reports: [rr(rep), rr(rep2), rr(rep3)], bytes: sha(bytes), hidden: sha(hidden), removed: sha(removed),
          draws: readDraws(d2).map(d => [d.list, d.mat, d.obj, d.bone, d.prio]), mix: readMix(d2).ops.length,
          texLinks: d2.textures.map(t => [t.name, t.refs]), objDraws: objectDraws(d2, 0).length,
          env: envTexgens(d2, mi), layout: vtxLayout(d2.objects[0]), normals: th(computeNormals(nb.pos, nb.index)) };
      } catch (e) { out = { error: e.message }; }
      s.add(`${p}|${rm.name}`, out, pl === 'pl008' && f === 'model');
    }
    s.write();
  },
  // split a part onto its own texture (with / without UV stretch) and split UV islands into a new object
  mdl0edit() {
    const s = new Suite('mdl0edit');
    for (const [pl, f, objPick] of [['pl008', 'model', 0], ['pl008', 'model_2p', 0], ['pl000', 'model', 1], ['pl012', 'model', 0], ['pl008', 'wep00', 0]]) {
      const p = `nativeWii/rom/player/${pl}/${pl}_${f}.arc`, arc = Arc.parse(R(p));
      const rm = arc.members.find(m => m.type === TYPES.RMD), model = parseRmd(rm.data);
      const targets = splitTargets(model);
      const o = model.objects.filter(x => x.geometry.uv && model.draws.some(d => d.obj === x.index))[objPick];
      const draw = model.draws.find(d => d.obj === o.index), mat = model.materials.find(m => m.index === draw.mat);
      const layerTex = mat.layers[0].tex, dir = rm.name.slice(0, rm.name.lastIndexOf('\\') + 1);
      const res = {};
      for (const fill of [false, true]) {
        const newTex = `${layerTex}_p${o.index}`;
        try { const r = splitPart(rm.data, { objIndex: o.index, layerTex, newTex, newPath: dir + newTex, fillUV: fill }); res['part' + fill] = [sha(r.data), r.uvBox, r.material, r.materialIndex]; }
        catch (e) { res['part' + fill] = e.message; }
      }
      const g = o.geometry, ids = uvIslands(g.index, g.uvi), size = new Map();
      for (const id of ids) size.set(id, (size.get(id) || 0) + 1);
      const pick = [...size].sort((a, b) => b[1] - a[1]).slice(0, 2).map(x => x[0]);
      const tris = []; for (let t = 0; t < ids.length; t++) if (pick.includes(ids[t])) tris.push(t);
      const newTex = `${layerTex}_i${o.index}`.slice(0, 40);
      try { const r = splitIslands(rm.data, { objIndex: o.index, tris, layerTex, newTex, newPath: dir + newTex }); res.islands = [sha(r.data), r.uvBox, r.material, r.materialIndex, r.object, r.objectIndex, r.moved, r.kept]; }
      catch (e) { res.islands = e.message; }
      s.add(`${p}|${rm.name}|${o.index}`, { targets: targets.map(t => [t.object, t.name, t.tris, t.materials, t.draws]), tris: tris.length, ...res }, pl === 'pl008' && f === 'model');
    }
    s.write();
  },
  // glTF export of models (textures as PNG), read back, primitives; PNG decode of real PNGs; the JS test .glb files
  gltf() {
    const s = new Suite('gltf');
    let first = true;
    for (const [pl, f] of [['pl008', 'model'], ['pl008', 'model_2p'], ['pl008', 'wep00'], ['pl000', 'model'], ['pl020', 'def']]) {
      const p = `nativeWii/rom/player/${pl}/${pl}_${f}.arc`, arc = Arc.parse(R(p));
      for (const m of arc.members.filter(x => x.type === TYPES.RMD).slice(0, 2)) {
        const model = parseRmd(m.data), tex = new Map();
        for (const q of model.wrapper.texPaths) { const t = arc.get(q, TYPES.TEX); if (!t) continue; const plt = arc.get(q, TYPES.PLT), r = texRGBA(t.data, plt && plt.data, 0); tex.set(q.split('\\').pop(), { rgba: r.rgba, w: r.w, h: r.h }); }
        const hidden = new Set(model.objects.length > 2 ? [model.objects[1].index] : []);
        const glb = exportGlb(model, { name: m.short, textures: tex, hidden });
        const g = readGlb(glb), prims = gltfPrimitives(g);
        s.add(`model|${p}|${m.name}`, { glb: sha(glb), len: glb.length, unit: gltfUnit(g), prims: primJson(prims), img: (g.json.images || []).map((_, i) => { const im = gltfImage(g, i); return [im.name, im.mime, sha(decodePng(im.bytes).rgba)]; }) }, first);
        first = false;
      }
    }
    for (const png of ['apps/android-native/app/src/main/res/mipmap-xxxhdpi/ic_launcher.png', 'apps/android-native/app/src/main/res/mipmap-mdpi/ic_launcher_foreground.png']) {
      const b = new Uint8Array(readFileSync(path.resolve(here, '../../..', png))), d = decodePng(b);
      s.add(`png|${png}`, { w: d.w, h: d.h, rgba: sha(d.rgba), again: sha(encodePng(d.rgba, d.w, d.h)) }, true);
    }
    for (const f of readdirSync(GLB_DIR).filter(x => x.endsWith('.glb')).sort()) {
      const g = readGlb(new Uint8Array(readFileSync(path.join(GLB_DIR, f))));
      s.add(`glb|${f}`, { unit: gltfUnit(g), prims: primJson(gltfPrimitives(g)) }, true);
    }
    s.write();
  },
  // the Menu view: the layout list and order, the default, draw commands, picking, dummies
  menu: async () => {
    const s = new Suite('menu');
    const { parseLsp, paneMatrix, paneShown } = await imp('lsp.js');
    const list = menuData();
    const first = [L => /\\title\\title$/.test(L.name), L => /\/pause\.arc$/.test(L.arc)].map(f => list.findIndex(f)).find(i => i >= 0) ?? 0;
    s.add('list', { n: list.length, order: shaS(JSON.stringify(list.map(L => [L.arc, L.name, L.group]))), first, head: list.slice(0, 30).map(L => [L.arc, L.name, L.group]) }, true);
    const isDummy = p => /(^|\\)dummy[^\\]*$/i.test(p.texture);
    for (const k of [first, ...list.map((_, i) => i).filter(i => i % 7 === 0)].slice(0, 12)) {
      const L = list[k], arc = Arc.parse(R(L.arc)), lsp = parseLsp(arc.get(L.name, 0x60dd1b16).data);
      for (const showDummy of [false, true]) {
        const cache = new Map(), panes = lsp.panes, draws = [];
        for (const p of panes) {
          if (!paneShown(panes, p.index) || (!showDummy && isDummy(p))) continue;
          const m = paneMatrix(panes, p.index, cache);
          const fx = Math.sign(p.rect[2] - p.rect[0] || 1) * Math.sign(p.uv[2] - p.uv[0] || 1), fy = Math.sign(p.rect[3] - p.rect[1] || 1) * Math.sign(p.uv[3] - p.uv[1] || 1);
          const x0 = Math.min(p.rect[0], p.rect[2]), y0 = Math.min(p.rect[1], p.rect[3]), w = Math.abs(p.rect[2] - p.rect[0]), h = Math.abs(p.rect[3] - p.rect[1]);
          const alpha = p.colors.reduce((n, c) => n + c[3], 0) / 4 / 255;
          const white = p.colors.every(c => c[0] === 255 && c[1] === 255 && c[2] === 255);
          const top = p.colors[0].map((v, q) => (v + p.colors[1][q]) / 2), bot = p.colors[2].map((v, q) => (v + p.colors[3][q]) / 2);
          draws.push({ index: p.index, m, fx, fy, x0, y0, w, h, alpha, kind: p.kind, texture: p.texture, tinted: !white, top, bot });
        }
        const quads = draws.filter(q => q.kind !== 4 && q.w && q.h);
        const pick = (sx, sy) => {
          for (let q = quads.length - 1; q >= 0; q--) {
            const Q = quads[q], [a, b, c, d, e, f] = Q.m, det = a * d - b * c;
            if (!det) continue;
            const lx = (d * (sx - e) - c * (sy - f)) / det, ly = (-b * (sx - e) + a * (sy - f)) / det;
            if (lx >= Q.x0 && lx <= Q.x0 + Q.w && ly >= Q.y0 && ly <= Q.y0 + Q.h) return Q.index;
          }
          return -1;
        };
        const picks = [];
        for (let y = 0; y < 480; y += 40) for (let x = 0; x < 854; x += 61) picks.push(pick(x - 107, y));
        s.add(`${L.arc}|${L.name}|${showDummy}`, { draws: shaS(JSON.stringify(draws.map(q => [q.index, q.m, q.fx, q.fy, q.x0, q.y0, q.w, q.h, q.alpha, q.kind, q.texture, q.tinted, q.top, q.bot]))),
          n: draws.length, textures: [...new Set(lsp.panes.map(p => p.texture).filter(Boolean))], picks }, k === first && !showDummy);
      }
    }
    s.write();
  },
  // the Cutscene view: scene list, actors, cuts, length, and frames (poses, camera, lights, caption ids)
  cutscene: async () => {
    const s = new Suite('cutscene');
    const { propAt } = await imp('cutscene.js');
    const { parseMcl, cameraAt, MCL_TYPE } = await imp('mcl.js');
    const { parseLds } = await imp('lds.js');
    const { listMotions, readMotion, sampleKeys, Poser, mul } = await imp('lmt.js');
    const scenes = [];
    for (const e of lsDirFirst('nativeWii/rom/demo/')) { if (!e.dir) continue; for (const f of lsDirFirst(`nativeWii/rom/demo/${e.name}/`)) if (!f.dir && f.name.endsWith('.arc')) scenes.push({ path: `nativeWii/rom/demo/${e.name}/${f.name}`, group: e.name, name: f.name.replace('.arc', '') }); }
    s.add('list', { n: scenes.length, order: shaS(JSON.stringify(scenes.map(x => [x.path, x.group, x.name]))) }, true);
    const shown = v => v === undefined || ((v >>> 24) & 1) === 1;
    const pick = ['evp000_00', ...['evi', 'evm', 'evr', 'evs', 'evt'].map(g => (scenes.find(x => x.group === g) || {}).name), 'evp008_01', 'evs015_018_01'].filter(Boolean);
    for (const nm of pick) {
      const sc = scenes.find(x => x.name === nm); if (!sc) continue;
      const arc = Arc.parse(R(sc.path));
      const sdlM = arc.members.filter(m => m.type === 0x4c0db839 && !/demo\\cmn\\/.test(m.name)).sort((a, b) => b.size - a.size)[0];
      if (!sdlM) { s.add(sc.path, { error: 'no sdl' }); continue; }
      const lds = parseLds(sdlM.data), camObj = lds.objects.find(o => o.props.has('mpCameraList'));
      let cuts = [];
      const camRes = camObj && camObj.props.get('mpCameraList').keys[0] && camObj.props.get('mpCameraList').keys[0].value;
      if (camRes && camRes.path) { const m = arc.get(camRes.path, MCL_TYPE); if (m) cuts = parseMcl(m.data); }
      let total = 1;
      for (const o of lds.objects) for (const p of o.props.values()) for (const k of p.keys) total = Math.max(total, k.frame + 1);
      if (camObj && cuts.length) { const cutP = camObj.props.get('mCut'), last = cutP && cutP.keys[cutP.keys.length - 1]; if (last && cuts[last.value]) total = Math.max(total, last.frame + cuts[last.value].frames); }
      const actors = [], lmtCache = new Map(), arcs = new Map();
      const getArc = p => (p === sc.path ? arc : (arcs.has(p) ? arcs.get(p) : (arcs.set(p, existsSync(path.join(root, p)) ? Arc.parse(R(p)) : null), arcs.get(p))));
      const motionOf = (p, idx) => { const key = p + '#' + idx; if (lmtCache.has(key)) return lmtCache.get(key); const m = arc.get(p, TYPES.LMT), lm = m && listMotions(m.data).find(x => x.index === idx); const mo = lm ? readMotion(m.data, lm) : null; lmtCache.set(key, mo); return mo; };
      for (const o of lds.objects) {
        const id = propAt(o.props.get('Char ID'), 0), type = propAt(o.props.get('Char TYPE'), 0), modelRes = propAt(o.props.get('mpModel'), 0);
        let p = null, rmd = null;
        if (id !== undefined && type >= 1 && type <= 4) {
          const pl = 'pl' + String(id - 1).padStart(3, '0'), dir = `nativeWii/rom/player/${pl}/`;
          p = dir + pl + (type === 1 ? '_model.arc' : type === 2 ? '_ev_face.arc' : '_ev_hand.arc');
          rmd = type === 1 ? `model\\game\\${pl}\\${pl}` : type === 2 ? `model\\game\\${pl}\\${pl}_face` : `model\\game\\${pl}\\${pl}_hand${type === 3 ? 'l' : 'r'}`;
        } else if (modelRes && modelRes.path) { p = sc.path; rmd = modelRes.path; }
        if (!p || !existsSync(path.join(root, p))) continue;
        const a = getArc(p), mem = a && a.get(rmd, TYPES.RMD);
        if (!mem) continue;
        const pool = [a, arc];
        if (id !== undefined) { const bp = `nativeWii/rom/player/pl${String(id - 1).padStart(3, '0')}/pl${String(id - 1).padStart(3, '0')}_model.arc`; if (existsSync(path.join(root, bp)) && bp !== p) pool.push(getArc(bp)); }
        const model = parseRmd(mem.data), tex = [];
        for (const tn of new Set(model.materials.flatMap(x => x.layers.map(l => l.tex)))) {
          const full = model.wrapper.texPaths.find(q => q.split('\\').pop() === tn) || rmd.slice(0, rmd.lastIndexOf('\\') + 1) + tn;
          const src = pool.find(x => x.get(full, TYPES.TEX));
          if (src) tex.push([tn, full, pool.indexOf(src)]);
        }
        actors.push({ obj: o, name: o.name, model, poser: new Poser(model), path: p, rmd, type, id, tex,
          pos: model.objects.map(ob => Float32Array.from(ob.geometry.pos)), nrm: model.objects.map(ob => ob.geometry.nrm && Float32Array.from(ob.geometry.nrm)) });
      }
      const kl = lds.objects.find(o => o.name === 'obj_keyLight'), bl = lds.objects.find(o => o.name === 'obj_backLight'), al = lds.objects.find(o => o.name === 'obj_AmbientLight');
      const caption = lds.objects.find(o => o.props.has('mMsgId'));
      // CutsceneViewer.pose without the meshes
      const pose = (actor, motion, frame, follow) => {
        const P = actor.poser, world = P.pose(motion, frame, { follow });
        const rt = motion.tracks.find(t => t.joint === 255 && t.usage === 4);
        const T = rt ? sampleKeys(rt.keys, frame, false) : [0, 0, 0];
        const rootM = Float64Array.from([1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, T[0], T[1], T[2], 1]);
        if (!actor.free) {
          const recs = new Set(P.recs.map(r => r.node)), bones = actor.model.bones, under = new Array(bones.length).fill(false);
          for (let i = 0; i < bones.length; i++) for (let k = i, g = 0; k >= 0 && g < 64; k = bones[k].parent, g++) if (recs.has(k)) { under[i] = true; break; }
          actor.free = bones.map((b, i) => !under[i]);
          const j0 = P.recs.find(r => r.joint === 0);
          actor.j0 = j0 ? j0.node : -1;
        }
        let off = actor.bodyOff || null;
        if (actor.j0 >= 0 && world[actor.j0] && !follow) { const w = world[actor.j0], b = P.bind[actor.j0]; off = [w[12] - b[12], w[13] - b[13], w[14] - b[14]]; }
        actor.off = off;
        const skin = world.map((w, i) => { if (!w) return null; let m = mul(w, P.invBind[i]); if (off && actor.free[i]) m = Float64Array.from([1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, off[0], off[1], off[2], 1]); return mul(rootM, m); });
        actor.world = world;
        actor.model.objects.forEach((ob, oi) => {
          const g = ob.geometry, out = actor.pos[oi], on = actor.nrm[oi], nv = g.pos.length / 3;
          for (let v = 0; v < nv; v++) {
            const x = g.pos[v * 3], y = g.pos[v * 3 + 1], z = g.pos[v * 3 + 2];
            let ax = 0, ay = 0, az = 0, nx = 0, ny = 0, nz = 0, ws = 0;
            for (let k = 0; k < 4; k++) {
              const w = g.skinW[v * 4 + k], M = w > 0 && skin[g.skinI[v * 4 + k]];
              if (!M) continue;
              ws += w; ax += w * (M[0] * x + M[4] * y + M[8] * z + M[12]); ay += w * (M[1] * x + M[5] * y + M[9] * z + M[13]); az += w * (M[2] * x + M[6] * y + M[10] * z + M[14]);
              if (g.nrm) { const a = g.nrm[v * 3], b = g.nrm[v * 3 + 1], c = g.nrm[v * 3 + 2]; nx += w * (M[0] * a + M[4] * b + M[8] * c); ny += w * (M[1] * a + M[5] * b + M[9] * c); nz += w * (M[2] * a + M[6] * b + M[10] * c); }
            }
            if (!ws) continue;
            out[v * 3] = ax / ws; out[v * 3 + 1] = ay / ws; out[v * 3 + 2] = az / ws;
            if (g.nrm) { const l = Math.hypot(nx, ny, nz) || 1; on[v * 3] = nx / l; on[v * 3 + 1] = ny / l; on[v * 3 + 2] = nz / l; }
          }
        });
      };
      const frames = [];
      for (const f of [0, 30.5, 90, total - 1]) {
        const af = [];
        for (const A of actors) {
          const o = A.obj, res = propAt(o.props.get('mpMotionList'), f), no = propAt(o.props.get('mMotion.mMotionNo'), f), mf = propAt(o.props.get('mMotion.mFrame'), f);
          const vis = shown(propAt(o.props.get('Draw'), f));
          const mo = res && res.path ? motionOf(res.path, no || 0) : null;
          if (!vis || !mo) { af.push([false]); continue; }
          let follow = null;
          if (A.type >= 2) {
            const body = actors.find(B => B.type === 1 && B.id === A.id && B.world);
            if (body) {
              follow = new Map();
              const byName = new Map(body.model.bones.map((b, i) => [b.name, i]));
              A.model.bones.forEach((b, i) => { const k = byName.get(b.name); if (k !== undefined && b.name !== 'null' && body.world[k]) follow.set(i, body.world[k]); });
              if (!follow.size) follow = null;
              A.bodyOff = body.off;
            }
          }
          pose(A, mo, Math.min(mo.frames - 1, Math.max(0, mf || 0)), follow);
          af.push([true, res.path, no || 0, A.off, shaS(JSON.stringify(A.pos.map(p => th(p)))), shaS(JSON.stringify(A.nrm.map(p => th(p))))]);
        }
        let cam = null;
        if (camObj && cuts.length) { const c = propAt(camObj.props.get('mCut'), f), cf = propAt(camObj.props.get('mFrame'), f), cut = cuts[c || 0]; if (cut) { const a = cameraAt(cut, cf || 0); cam = [c || 0, a.eye, a.target, a.quat, a.fov]; } }
        let light = null;
        if (kl) {
          const d = propAt(kl.props.get('mDir'), f), sc2 = propAt(kl.props.get('mColorScale'), f) || [1, 1, 1];
          const b = bl && propAt(bl.props.get('mDir'), f), bs = (bl && propAt(bl.props.get('mColorScale'), f)) || [0.6, 0.6, 0.6];
          const as = (al && propAt(al.props.get('mColorScale'), f)) || [0.7, 0.7, 0.7];
          if (d) light = { obj: { key: { dir: d, color: [0.62 * sc2[0], 0.6 * sc2[1], 0.56 * sc2[2]] }, back: { dir: b || [0, 0.3, 1], color: [0.32 * bs[0], 0.36 * bs[1], 0.42 * bs[2]] }, ambient: [0.5 * as[0], 0.5 * as[1], 0.52 * as[2]] } };
        }
        frames.push([f, af, cam, light, caption ? (propAt(caption.props.get('mMsgId'), f) ?? null) : null]);
      }
      s.add(sc.path, { total, cuts: cuts.length, cam: camObj ? camObj.name : null, actors: actors.map(A => [A.name, A.path, A.rmd, A.type ?? null, A.id ?? null, A.tex]),
        lights: [kl, bl, al].map(o => (o ? o.name : null)), caption: caption ? caption.name : null, frames }, nm === 'evp000_00');
    }
    s.write();
  },
  // the character viewer (viewer.js): every draw's material as the studio builds it (the GLSL text of tevMaterial /
  // simpleMaterial and its blend / depth / cull state, texture wraps, render order) and fit() of the camera
  viewer: async () => {
    const s = new Suite('viewer');
    const THREE = await import('three');
    const { Viewer } = await imp('viewer.js');
    const shared = { keyDir: { value: 0 }, keyColor: { value: 0 }, fillDir: { value: 0 }, fillColor: { value: 0 }, ambient: { value: 0 }, rimColor: { value: 0 },
      ambOverride: { value: 0 }, fogColor: { value: 0 }, fogRange: { value: 0 } };
    const fake = { uniformsShared: shared, debugUniform: { value: 0 }, textures: new Map() };
    const blank = { isBlank: true };
    const WRAP = [THREE.ClampToEdgeWrapping, THREE.RepeatWrapping, THREE.MirroredRepeatWrapping];
    const role = name => { const m = /_([BMEA])M\d*$/i.exec(name); return m ? { B: 'base', M: 'mask', E: 'env', A: 'alpha' }[m[1].toUpperCase()] : 'base'; };
    const files = [...charArcs('pl008').filter(p => /_(model|wep0[0-2]|ev_face)(_2p)?\.arc$|_def\.arc$/.test(p)), 'nativeWii/rom/player/pl000/pl000_model.arc',
      'nativeWii/rom/player/pl020/pl020_model.arc', 'nativeWii/rom/player/pl012/pl012_model_2p.arc', 'nativeWii/rom/stage/st001/st001.arc', 'nativeWii/rom/enemy/m001.arc'];
    let first = true;
    for (const p of files) {
      const arc = Arc.parse(R(p));
      for (const m of arc.members.filter(x => x.type === TYPES.RMD)) {
        const model = parseRmd(m.data);
        const draws = model.draws.length ? model.draws : model.objects.map((o, i) => ({ mat: 0, obj: i, xlu: false }));
        const out = [];
        for (const dr of draws) {
          const o = model.objects.find(x => x.index === dr.obj), mat = model.materials.find(x => x.index === dr.mat);
          if (!o || !mat) continue;
          const layers = mat.layers.map(L => ({ ...L, role: role(L.tex) }));
          const tev = mat.gx && Viewer.prototype.tevMaterial.call(fake, mat, dr, layers, blank, new Map());
          const material = tev || Viewer.prototype.simpleMaterial.call(fake, mat, dr, layers, blank, new Map());
          const u = material.uniforms;
          out.push([dr.obj, dr.mat, !!tev, shaS(material.fragmentShader), material.side, material.transparent, material.blending, material.blendSrc, material.blendDst,
            material.blendEquation, material.depthTest, material.depthWrite, material.depthFunc, (dr.xlu || material.transparent ? 1000 : 0) + (dr.prio || 0),
            layers.map(L => [L.tex, L.role, L.map, WRAP[L.wrapS] ?? THREE.RepeatWrapping, WRAP[L.wrapT] ?? THREE.RepeatWrapping]),
            tev ? null : [u.has.value.toArray(), u.hasAlpha.value, u.alphaCut.value]]);
          if (first && tev) { s.add(`frag|${p}|${m.name}|${dr.obj}|${dr.mat}`, { frag: material.fragmentShader }, true); first = false; }
        }
        // fit(): a stand-in viewer with the model's meshes (bind pose), the studio's own camera code
        const cam = new THREE.PerspectiveCamera(30, 1, 1, 5000);
        const meshes = draws.map(dr => model.objects.find(x => x.index === dr.obj)).filter(Boolean).map(o => { const g = new THREE.BufferGeometry(); g.setAttribute('position', new THREE.BufferAttribute(o.geometry.pos, 3)); return { geometry: g }; });
        const fv = { meshes, motion: null, model, camera: cam, controls: { target: new THREE.Vector3(), update() {} }, floor: { visible: false, position: new THREE.Vector3() } };
        Viewer.prototype.fit.call(fv);
        const fit = [cam.position.toArray(), fv.controls.target.toArray(), cam.near, cam.far, fv.floor.visible, fv.floor.position.y];
        s.add(`${p}|${m.name}`, { draws: out, fit }, false);
      }
    }
    s.write();
  },
  // the map viewer's camera, culling, gimmick clock and lights (mapviewer.js methods on a stand-in viewer)
  mapview: async () => {
    const s = new Suite('mapview');
    const THREE = await import('three');
    const { MapViewer } = await imp('mapviewer.js');
    const P = MapViewer.prototype;
    const r6 = a => Array.from(a, v => Math.round(v * 1e6) / 1e6);
    const mk = () => { const camera = new THREE.PerspectiveCamera(55, 1.5, 20, 400000); return { camera, yaw: 0, pitch: -0.25, speed: 2000, statics: [], lods: [], drawDist: 60000, lodDist: 9000, cull() {}, nudge: P.nudge }; };
    const viewOf = v => { const c = v.camera; c.rotation.order = 'YXZ'; c.rotation.y = v.yaw; c.rotation.x = v.pitch; c.rotation.z = 0; c.updateMatrixWorld(); return r6(c.matrixWorldInverse.elements); };
    for (const [st, mission] of [['st001', 'm001'], ['st005', 'm005'], ['st020', 'm020']]) {
      const S = await mapScene(st, mission, true);
      // the map models' bounding sphere centres, as statics of kind 'map'
      const arc = Arc.parse(R(`nativeWii/rom/stage/${st}/${st}.arc`));
      const statics = [];
      for (const m of arc.members.filter(x => x.type === TYPES.RMD)) {
        const model = parseRmd(m.data);
        for (const o of model.objects) { const g = new THREE.BufferGeometry(); g.setAttribute('position', new THREE.BufferAttribute(o.geometry.pos, 3)); g.computeBoundingSphere(); statics.push({ kind: 'map', center: g.boundingSphere.center.clone(), radius: g.boundingSphere.radius, mesh: { userData: {} } }); }
      }
      const v = mk(); v.statics = statics;
      P.home.call(v);
      const home = [r6(v.camera.position.toArray()), v.yaw, v.pitch, viewOf(v)];
      const out = { home, centres: shaS(JSON.stringify(statics.map(x => [r6(x.center.toArray()), Math.round(x.radius * 1e6) / 1e6]))) };
      if (S.start) {
        const w = mk(); w.statics = [];
        P.toStart.call(w, S.start);
        out.start = [r6(w.camera.position.toArray()), w.yaw, w.pitch, viewOf(w)];
        P.move.call(w, 300, -40, 1200); out.moved = r6(w.camera.position.toArray());
        P.lookAt.call(w, new THREE.Vector3(S.start.pos[0][0], S.start.pos[0][1], S.start.pos[0][2]), 900);
        out.lookAt = [r6(w.camera.position.toArray()), r6([w.yaw, w.pitch])];
      }
      // lights: the scene's lighting into the uniforms, then into view space
      if (S.lighting) {
        const U = { keyColor: { value: new THREE.Color(0.5, 0.49, 0.47) }, fillColor: { value: new THREE.Color(0.12, 0.13, 0.16) }, ambOverride: { value: new THREE.Vector4() },
          fogColor: { value: new THREE.Vector4() }, fogRange: { value: new THREE.Vector2(0, 1) },
          keyDir: { value: new THREE.Vector3(-0.45, 0.6, 0.66).normalize() }, fillDir: { value: new THREE.Vector3(0.7, 0.1, 0.3).normalize() } };   // as Viewer's constructor
        const O = { keyColor: { value: U.keyColor.value.clone() }, fillColor: { value: U.fillColor.value.clone() }, ambOverride: { value: new THREE.Vector4() },
          keyDir: { value: new THREE.Vector3() }, fillDir: { value: new THREE.Vector3() } };                                                         // as MapViewer's
        const L = { uniformsShared: U, objUniforms: O, scene: { background: new THREE.Color(0x9db3c6) }, camera: v.camera };
        P.setLighting.call(L, S.lighting);
        v.camera.updateMatrixWorld();
        P.updateLightDirs.call(L);
        const vec = x => r6(x.toArray());
        out.lights = { U: [vec(U.keyColor.value), vec(U.fillColor.value), vec(U.ambOverride.value), vec(U.fogColor.value), vec(U.fogRange.value), vec(U.keyDir.value), vec(U.fillDir.value)],
          O: [vec(O.keyColor.value), vec(O.fillColor.value), vec(O.ambOverride.value), vec(O.keyDir.value), vec(O.fillDir.value)], bg: vec(L.scene.background) };
      }
      s.add(`${st}|${mission}`, out, true);
    }
    // cull(): LOD split by distance (9000) and the draw distance, from a camera path over a grid of placements
    const C = mk();
    const centres = [], mats = [];
    for (let i = 0; i < 40; i++) { const p = new THREE.Vector3(10000 + (i % 8) * 2500, 100 * i, 12000 + Math.floor(i / 8) * 4000); centres.push(p); mats.push(new THREE.Matrix4().makeTranslation(p.x, p.y, p.z)); }
    const fakeMesh = () => ({ userData: {}, count: 0, setMatrixAt() {}, instanceMatrix: {} });
    const L1 = { near: [fakeMesh()], far: [fakeMesh()], mats, centres, sig: '' };
    const statics = centres.slice(0, 12).map((c, i) => ({ kind: ['prop', 'soldier', 'map', 'sky'][i % 4], center: c, radius: 300 + 50 * i, mesh: { userData: { hidden: i === 5 }, visible: true } }));
    statics.push({ kind: 'prop', center: centres[0], radius: 1, mesh: L1.near[0] }, { kind: 'prop', center: centres[0], radius: 1, mesh: L1.far[0] });
    C.lods = [L1]; C.statics = statics; C.drawDist = 20000; C.cull = P.cull;
    const path = [];
    for (let k = 0; k < 6; k++) {
      C.camera.position.set(9000 + k * 4000, 2000, 10000 + k * 3000);
      P.cull.call(C);
      path.push([L1.near[0].userData.instIndex, L1.far[0].userData.instIndex, statics.map(x => x.mesh.visible)]);
    }
    s.add('cull', path, true);
    // the gimmick clock: animate()'s frame rule (loops back to the loop frame)
    const clock = [];
    for (const [frames, loop] of [[120, 0], [120, 30], [90, 0xFFFFFFFF], [45, undefined]]) {
      const A = { f: 0, frames, loop, meshes: [], motion: { tracks: [] } };
      const seq = [];
      for (let k = 0; k < 40; k++) { const dt = 0.016 + (k % 5) * 0.011; A.f += dt * 60; if (A.f >= A.frames) A.f = A.loop !== undefined && A.loop < A.frames && A.loop !== 0xFFFFFFFF ? A.loop + (A.f - A.frames) % Math.max(1, A.frames - A.loop) : A.f % A.frames; seq.push(A.f); }
      clock.push(shaS(JSON.stringify(seq)));
    }
    s.add('clock', clock, true);
    // placed meshes: InstancedMesh.computeBoundingSphere and Raycaster hits (instance, face, distance, point) per side
    {
      let seed = 7; const rnd = () => (seed = (seed * 16807) % 2147483647) / 2147483647;
      const pos = new Float32Array(180); for (let i = 0; i < 180; i++) pos[i] = (rnd() - 0.5) * 400;
      const geo = new THREE.BufferGeometry(); geo.setAttribute('position', new THREE.BufferAttribute(pos, 3));
      geo.setIndex(new THREE.BufferAttribute(Uint32Array.from({ length: 60 }, (_, i) => i), 1));
      const mats = [];
      for (let k = 0; k < 5; k++) {
        const t = new THREE.Vector3((rnd() - 0.5) * 3000, rnd() * 500, (rnd() - 0.5) * 3000);
        const ax = new THREE.Vector3(rnd() - 0.5, rnd() - 0.5, rnd() - 0.5).normalize(), q = new THREE.Quaternion().setFromAxisAngle(ax, rnd() * 6);
        const sc = new THREE.Vector3((0.5 + rnd()) * (k === 3 ? -1 : 1), 0.5 + rnd(), 0.5 + rnd());
        mats.push(new THREE.Matrix4().compose(t, q, sc));
      }
      const rays = [];
      for (let r = 0; r < 30; r++) {
        const o = new THREE.Vector3((rnd() - 0.5) * 6000, 200 + rnd() * 3000, (rnd() - 0.5) * 6000);
        const m = mats[r % 5], tg = new THREE.Vector3().setFromMatrixPosition(m).add(new THREE.Vector3((rnd() - 0.5) * 300, (rnd() - 0.5) * 300, (rnd() - 0.5) * 300));
        rays.push([o, tg.sub(o).normalize()]);
      }
      const out = [];
      for (const side of [THREE.FrontSide, THREE.BackSide, THREE.DoubleSide]) {
        const mesh = new THREE.InstancedMesh(geo, new THREE.MeshBasicMaterial({ side }), 5);
        mats.forEach((m, i) => mesh.setMatrixAt(i, m));
        mesh.computeBoundingSphere(); mesh.updateMatrixWorld();
        const hits = rays.map(([o, d]) => { const h = new THREE.Raycaster(o, d).intersectObject(mesh, false)[0]; return h ? [h.instanceId, h.faceIndex, Math.round(h.distance * 1e3) / 1e3, h.point.toArray().map(v => Math.round(v * 1e3) / 1e3)] : null; });
        out.push({ sphere: [r6(mesh.boundingSphere.center.toArray()), Math.round(mesh.boundingSphere.radius * 1e6) / 1e6], hits });
      }
      s.add('ray', out, true);
    }
    s.write();
  },
  // the Peta scene of a few stages / missions, phone and desktop
  map: async () => {
    const s = new Suite('map');
    for (const [st, ms] of [['st001', 'm001'], ['st005', null], ['st012', null], ['st020', null], ['st003', '']]) {
      const missions = ls(`nativeWii/rom/stage/${st}`).filter(x => /^m\d{3}\.arc$/.test(x)).map(x => x.slice(0, 4));
      const mission = ms === null ? missions[0] || '' : ms;
      for (const touch of [true, false]) s.add(`${st}|${mission}|${touch}`, await mapScene(st, mission, touch), st === 'st001' && touch);
    }
    s.write();
  },
  // a 3D import applied to a model: merge, texture encode, applyImport (add / replace / skin), the RMD written
  m3dmesh: async () => {
    const s = new Suite('m3dmesh');
    const T = [1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1], Tm = [0.9, 0, 0, 0, 0, 0.9, 0, 0, 0, 0, -0.9, 0, 3, -2, 1, 1];
    const jobs = [
      ['kasa_hat.glb', 'pl008_model_2p.arc', { skin: false, joint: 'body_j004', texture: true, alphaTest: true, noEnv: true }],
      ['cape.glb', 'pl008_model_2p.arc', { skin: true, texture: true, doubleSided: true, maxInf: 3, mirror: true }],
      ['blade.glb', 'pl008_wep00_2p.arc', { skin: false, joint: 'auto', replace: '*', texture: false }],
    ];
    for (const [glbName, arcName, o] of jobs) {
      const p = `nativeWii/rom/player/pl008/${arcName}`, arc = Arc.parse(R(p)), rm = arc.members.find(m => m.type === TYPES.RMD);
      const g = readGlb(new Uint8Array(readFileSync(path.join(GLB_DIR, glbName)))), prims = gltfPrimitives(g);
      const mesh = mergeImport({ prims }, gltfUnit(g), o.mirror ? Tm : T, o.skin);
      let tex = null;
      if (o.texture) { const im = prims.find(q => q.material && q.material.texture >= 0); const img = decodePng(gltfImage(g, im.material.texture).bytes); tex = await encodeTexture(img, 128, !!o.alphaTest); }
      const doc = readModel(rm.data);
      const baseMat = doc.materials[0].name;
      let out;
      try {
        const r = applyImport(doc, arc, rm.name, { mesh, skin: o.skin, joint: o.joint, baseMat, tex, noEnv: o.noEnv, alphaTest: o.alphaTest, doubleSided: o.doubleSided, maxInf: o.maxInf, replace: o.replace, name: glbName.replace('.glb', '') });
        const rep = r.report;
        out = { mesh: [th(mesh.pos), th(mesh.nrm), th(mesh.uv), th(mesh.col), th(mesh.index), mesh.jointNames, th(mesh.jointIdx), th(mesh.weights)],
          tex: tex && [tex.w, tex.h, tex.mips, sha(tex.data)], texName: r.texName, texPath: r.texPath,
          report: [rep.object, rep.name, rep.tris, rep.verts, rep.batches, rep.slotsMax, rep.envelopesNew, rep.numViewMtx, rep.warnings, rep.single, rep.rigidBone],
          rmd: sha(writeModel(doc)), arc: arc.members.map(m => m.name) };
      } catch (e) { out = { error: e.message }; }
      s.add(`${glbName}|${arcName}`, out, true);
    }
    s.write();
  },
  // LMT as a document: written back byte for byte, and the repair of motions with the codes Mod Studio up to 1.0.3-beta wrote
  lmtdoc() {
    const s = new Suite('lmtdoc');
    for (const p of ['nativeWii/rom/player/pl008/pl008.arc', 'nativeWii/rom/player/pl008/pl008_def.arc', 'nativeWii/rom/player/pl000/pl000.arc', 'nativeWii/rom/battle.arc', 'nativeWii/rom/demo/evs/evs015_018_01.arc']) {
      const arc = Arc.parse(R(p));
      for (const m of arc.members) {
        if (m.type !== TYPES.LMT) continue;
        const doc = readLmt(m.data), out = writeLmt(doc), r0 = repairLmt(m.data), old = oldCodes(m.data, doc), r = old && repairLmt(old);
        s.add(`${p}|${m.name}`, { same: sha(out) === sha(m.data), motions: doc.slots.map(q => (q ? [q.frames, q.loop, q.tracks.length, q.groups.map(g => g.events.length)] : null)),
          clean: [r0.tracks, r0.motions], repair: r && [r.tracks, r.motions, r.bytes && sha(r.bytes)] });
      }
    }
    s.write();
  },
  // effects: the readers and the check of a character's effects
  fx() {
    const s = new Suite('fx');
    const shared = new Set(Arc.parse(R('nativeWii/rom/battle.arc')).members.map(m => m.name));
    for (const pl of ['pl000', 'pl008', 'pl020', 'pl024']) {
      const p = `nativeWii/rom/player/${pl}/${pl}_def.arc`, arc = Arc.parse(R(p));
      const eco = readEco(ecoOf(arc, pl).data), mef = readMef(mefOf(arc, pl).data), motions = arc.members.filter(m => m.type === TYPES.LMT).map(m => ({ doc: readLmt(m.data), before: null }));
      const broken = Arc.parse(R(p)); broken.members.splice(broken.members.findIndex(m => m.type === TYPES.EFL), 1);
      const te = broken.members.filter(m => m.type === TYPES.TEX && m.name.startsWith('effect')); if (te.length) broken.members.splice(broken.members.indexOf(te[0]), 1);
      s.add(p, { eco: eco.map(e => [e.kind, e.path]), mef: mef.map(r => [r.coll, r.slot, r.joint, r.mask, r.next]),
        efl: arc.members.filter(m => m.type === TYPES.EFL).map(m => { const E = readEfl(m.data); return [m.name, E.size, E.els.map(e => [e.type, e.com, e.comSize, e.body, e.bodySize, e.mask, e.assets, e.tex, e.ean, e.model])]; }),
        ean: arc.members.filter(m => m.type === TYPES.EAN).map(m => readEan(m.data).map(g => g.frames.length)),
        events: motions.map(q => q.doc.slots.map(m => (m ? effectEvents(m).map(e => [e.frame, e.bit, e.rec, e.len]) : null))),
        check: checkFx(pl, arc, shared, { motions, orig: arc }), checkNoOrig: checkFx(pl, arc, shared, { motions }), broken: checkFx(pl, broken, shared, { orig: arc }) }, pl === 'pl008');
    }
    s.write();
  },
  // the Efek panel: every change of one effect, and its picture as the list of pieces that are drawn
  fxedit() {
    const s = new Suite('fxedit'), battle = Arc.parse(R('nativeWii/rom/battle.arc'));
    const ops = [{ hue: 120 }, { hue: -95, sat: 1.5, light: 0.8, alpha: 0.5 }, { tint: [255, 59, 48] }, { tint: [58, 123, 255], white: true }, { tint: [128, 128, 128], white: true, light: 1.4 }, { hue: 0 }];
    const r4 = v => Math.round(v * 1e4) / 1e4;
    // a canvas that writes down what is drawn on it
    const canvas = (w = 0, h = 0) => {
      const cv = { width: w, height: h, im: null, out: [] };
      let st = {}, keep = [];
      const g = { canvas: cv, save() { keep.push(st); st = {}; }, restore() { st = keep.pop(); }, translate(x, y) { st.x = x; st.y = y; }, rotate(a) { st.a = a; }, createRadialGradient: () => ({ stops: [], addColorStop(p, c) { this.stops.push(c); } }),
        createImageData: (W, H) => ({ width: W, height: H, data: new Uint8ClampedArray(W * H * 4) }), putImageData(im) { cv.im = im; }, note(kind, w, h) { cv.out.push([kind, r4(st.x), r4(st.y), r4(w), r4(h), r4(st.a || 0), r4(g.globalAlpha), g.globalCompositeOperation]); },
        drawImage(c, x, y, w, h) { g.note([c.width, c.height, sha(new Uint8Array(c.im.data.buffer))], w, h); }, fillRect(x, y, w, h) { if (st.x !== undefined) g.note(g.fillStyle.stops[0].match(/[\d.]+/g).map(Number), w, h); } };
      cv.getContext = () => g;
      return cv;
    };
    globalThis.document ??= { createElement: () => canvas() };
    for (const pl of ['pl000', 'pl008', 'pl015', 'pl024']) {
      const p = `nativeWii/rom/player/${pl}/${pl}_def.arc`, arc = Arc.parse(R(p));
      for (const m of arc.members.filter(q => q.type === TYPES.EFL)) {
        const d = m.data, L = layersOf(d), last = L[L.length - 1].els, g = groupBits(d), calls = [1, 6, 0xFFFFFFFF, 0x80000000], paint = mask => { const c = canvas(520, 300); createPainter(() => [arc, battle]).paint(c, d, { mask }); return c.out; };
        s.add(`${p}|${m.name}`, { ops: ops.map(o => sha(recolourEfl(d, o))), one: sha(recolourEfl(d, ops[0], last)), layers: L.map(l => [l.type, l.tex, l.model, l.rgba, l.sub, l.off, [...l.els]]), main: mainColours(d), bits: g, reach: [sizeReach(d), sizeReach(d, 1)],
          layer: sha(setLayerColour(d, last, [10, 200, 90])), off: sha(setMasks(d, new Map(readEfl(d).els.map(e => [e.k, 0])))), hide: sha(setMasks(d, new Map([...last].map(k => [k, 0])))),
          fit: [sha(fitGroups(d, calls)), sha(fitGroups(d, calls, g.length ? (1 << g[g.length - 1]) >>> 0 : 1))], assets: assetsFor(d, arc, texturesOf).map(q => q.key), paint: paint(0xFFFFFFFF), group: g.length > 1 ? paint((1 << g[0]) >>> 0) : null }, m === arc.members.find(q => q.type === TYPES.EFL));
      }
    }
    s.write();
  },
  // the Efek panel's steps on a character's two files: another character's effect in place of one, sizes, an own effect, back again
  fxpanel: async () => {
    const s = new Suite('fxpanel');
    for (const [pl, from] of [['pl000', 'pl008'], ['pl008', 'pl015'], ['pl024', 'pl000']]) {
      const paths = [...fxPaths(pl), ...fxPaths(from), `nativeWii/rom/player/${pl}/${pl}.arc`, `nativeWii/rom/player/${from}/${from}.arc`];
      const S = { edits: new Map(), heads: new Map(), game: new MapGame(async q => (existsSync(path.join(root, q)) ? R(q) : null), paths) }, getArc = async q => S.edits.get(q) || Arc.parse(R(q));
      const heads = async ps => { for (const q of ps) if (!S.heads.has(q)) S.heads.set(q, Arc.parse(R(q)).members.map(m => [m.name, m.type, m.size])); return ps; };
      const fx = initEffects({ S, getArc, heads, charName: q => CHARS[+q.slice(2)] }), sorted = l => [...l].sort((a, b) => (b.uses.length > 0) - (a.uses.length > 0) || (a.uses.length && b.uses.length ? a.uses[0].idx - b.uses[0].idx : a.slot - b.slot));
      const list = async q => sorted((await fx.readChar(q, { uses: true })).list), row = e => [e.slot, e.path, e.name, e.isNew, e.changed, sha(e.data), e.recs.map(r => r.i), e.uses.map(u => [u.file, u.idx, u.frame, u.mask])];
      const own = ownColl(pl), B = fxPaths(from).map(q => Arc.parse(R(q)))[0], state = async () => ({ list: (await list(pl)).map(row), arcs: fxPaths(pl).map(q => { const a = S.edits.get(q); return a ? sha(a.build()) : null; }) });
      const step = async fn => {
        const files = fxPaths(pl).map(q => ({ path: q, orig: Arc.parse(R(q)), arc: S.edits.get(q) || Arc.parse(R(q)) })), C = await fx.readChar(pl, { uses: true });
        await fn(files, C, sorted(C.list));
        for (const f of files) { if (f.arc.members.length === f.orig.members.length && f.arc.members.every(m => { const o = f.orig.get(m.name, m.type); return o && equalBytes(o.data, m.data); })) S.edits.delete(f.path); else S.edits.set(f.path, f.arc); }
        out.push(await state());
      };
      const setEfl = (files, q, data) => files.forEach(f => f.arc.get(q, TYPES.EFL).setData(data));
      const swap = (files, e, x, src, pick, op) => {
        const data = recolourEfl(fitGroups(x.data, [...e.recs.map(r => r.mask), ...readEfl(e.data).els.map(q => q.mask)], pick), op), need = src ? assetsFor(x.data, src, texturesOf) : [];
        for (const f of files) insertFx(f.arc, need);
        setEfl(files, e.path, data); dropUnused(pl, files, []);
      };
      const first = await state(), theirs = await list(from), out = [first, theirs.map(row)];
      const withFile = theirs.find(e => assetsFor(e.data, B, texturesOf).length > 2 && e.uses.length) || theirs[0];
      await step((f, C, l) => swap(f, l[0], withFile, B, 0, { hue: 40 }));
      await step((f, C, l) => { for (const q of f) { const m = mefOf(q.arc, pl); m.setData(writeMef(m.data, readMef(m.data).map(r => (r.coll === own && r.slot === l[1].slot ? { raw: editRec(r, { scale: r.scale * (1.3 / (l[1].recs[0].scale || 1)) }) } : r)))); } });
      await step((f, C, l) => swap(f, l[0], l[2], null, 0, {}));
      await step((f, C, l) => { for (const q of f) { const e = l[0], m = q.arc.get(e.path, TYPES.EFL), mm = mefOf(q.arc, pl), om = readMef(mefOf(q.orig, pl).data); m.setData(q.orig.get(e.path, TYPES.EFL).data); mm.setData(writeMef(mm.data, readMef(mm.data).map(r => (r.coll === own && r.slot === e.slot && om[r.i] ? om[r.i] : r)))); } dropUnused(pl, f, []); });
      s.add(`${pl}|${from}|${withFile.slot}`, out, pl === 'pl024');
    }
    s.write();
  },
  // a character's list of effects changed and two effect files added next to it: the copies of the list (the character as
  // an opponent) get the new files too, each at its place in the ARC
  fxcopy: async () => {
    const s = new Suite('fxcopy'), p = 'nativeWii/rom/player/pl000/pl000_def.arc', arc = Arc.parse(R(p));
    const eco = ecoOf(arc, 'pl000'), efl = arc.members.find(m => m.type === TYPES.EFL), i = arc.members.indexOf(efl);
    const list = eco.data.slice(); list[list.length - 1] ^= 1; eco.setData(list);
    arc.members.splice(i, 0, new Member('effect\\img\\zz_uji_BM', TYPES.TEX, efl.flags, { data: new Uint8Array(200).fill(7) }));
    arc.members.splice(arc.members.indexOf(eco), 0, new Member('effect\\efl\\zz_uji', TYPES.EFL, efl.flags, { data: efl.data.slice() }));
    const cand = [...ls('nativeWii/rom/enemy').filter(e => e.endsWith('.arc')).slice(0, 40).map(e => 'nativeWii/rom/enemy/' + e), ...ls('nativeWii/rom/player/pl000').filter(e => e.endsWith('.arc')).map(e => 'nativeWii/rom/player/pl000/' + e)];
    const game = new MapGame(async q => (existsSync(path.join(root, q)) ? R(q) : null), cand);
    const heads = Object.fromEntries(Object.entries(await game.heads(cand)));
    const meta = { id: 'efek-uji', name: 'Efek uji', version: '1.0', author: 'uji', description: '', bases: { any: true, tested: ['jp'] } };
    const built = await buildPackage({ meta, edits: new Map([[p, arc]]), game, heads, extra: {}, log: () => {} });
    const done = await applyPackages(game, [await readPackage(built.bytes)]);
    s.add('package', { candidates: cand, copies: built.copies, manifest: built.manifest, bytes: sha(built.bytes), files: [...done.files].map(([q, d]) => [q, sha(d)]), refused: done.refused }, true);
    // another character's effect with models of its own in place of one that the character as an opponent has too
    const src = Arc.parse(R('nativeWii/rom/player/pl015/pl015_def.arc')), x = src.get('effect\\efl\\pl\\pl015\\pl015_300', TYPES.EFL), a2 = Arc.parse(R(p));
    insertFx(a2, assetsFor(x.data, src, texturesOf)); a2.get('effect\\efl\\pl\\pl000\\pl000_000', TYPES.EFL).setData(x.data.slice());
    const b2 = await buildPackage({ meta, edits: new Map([[p, a2]]), game, heads, extra: {}, log: () => {} }), d2 = await applyPackages(game, [await readPackage(b2.bytes)]);
    s.add('swap', { candidates: cand, copies: b2.copies, manifest: b2.manifest, bytes: sha(b2.bytes), files: [...d2.files].map(([q, d]) => [q, sha(d)]), refused: d2.refused }, true);
    s.write();
  },
  // "Ringankan" and what it stands on: indexed meshes written back, welding, the simplifier's choice, the bytes
  light: async () => {
    const s = new Suite('light'), lib = await loadSimplifier();
    const P = n => `nativeWii/rom/player/${n.slice(0, 5)}/${n}.arc`;
    let first = true;
    for (const p of [P('pl008_model_2p'), P('pl000_model'), P('pl020_model'), P('pl008_wep00'), 'nativeWii/rom/enemy/m001.arc']) {
      const arc = Arc.parse(R(p));
      for (const m of arc.members.filter(q => q.type === TYPES.RMD).slice(0, 3)) {
        const id = `${p}|${m.name}`;
        let out;
        try {
          const L = new Lighten(m.data, lib), all = L.meshes.map((_, k) => k), w = weld(L.E, L.meshes);
          out = { tris: L.triangles(), drawn: L.drawn, corners: cornersOf(L.doc), weld: [w.n, th(w.pos), w.of.map(th)],
            meshes: L.meshes.map(q => { const g = geometryOf(L.E, q); return [q.name, q.nv, th(Uint32Array.from(q.index)), th(Int32Array.from(q.mtx)), q.attrs, th(g.pos), th(g.nrm), th(g.uv), th(g.uv1), th(g.col), th(Uint32Array.from(g.skinI)), th(g.skinW)]; }),
            set: (t => [th(t.pos), th(t.attr), sha(t.lock), th(Uint32Array.from(t.index)), t.weights.map(Math.fround)])(L.set(all)) };
          const same = L.bytes(L.plan(all, 1)); out.same = [same.length, L.corners, sha(same)];
          out.plans = [];
          for (const [ks, keep] of [[all, 0.6], [all, 0.25], [all, 0.05], [[0], 0.4]]) {
            const pl = L.plan(ks, keep), b = L.bytes(pl, all.length > 2 ? [1] : []);
            out.plans.push([keep, [...pl].map(([k, ix]) => [k, ix.length / 3, th(Uint32Array.from(ix))]), b.length, L.corners, sha(b)]);
          }
          const fit = await L.fitBelow(all, Math.round(same.length * 0.7));
          out.fit = fit && [fit.keep, fit.bytes.length, sha(fit.bytes)];
          out.heavy = heavyFrom(m.data.length);
        } catch (e) { out = { error: e.message }; }
        s.add(id, out, first); first = false;
      }
    }
    // vertices moved and put on other matrices (what "Edit bentuk" and "Kuas bobot" write)
    const p = P('pl008_model_2p'), m = Arc.parse(R(p)).members.find(q => q.type === TYPES.RMD);
    const doc = readModel(m.data), E = new MeshEdit(doc), moved = [];
    doc.objects.forEach((o, k) => {
      const q = E.mesh(k); if (q.multi === false && k > 2) return;
      E.model(q);
      const ids = [...new Set(q.mtx)];
      for (let v = 0; v < q.nv; v += 7) { E.move(q, v, [q.P[3 * v] + 1.5, q.P[3 * v + 1] * (k ? 1 : 400), q.P[3 * v + 2] - 0.25], v % 14 ? null : [0, 1, 0]); if (q.multi) E.setMatrix(q, v, ids[(v / 7) % ids.length]); moved.push(v); }
    });
    E.finish();
    const b = writeModel(doc);
    s.add('edit', { moved: moved.length, len: b.length, sha: sha(b) }, true);
    s.write();
  },
  // the Model 3D panel and Ringankan as they are used: a part hidden, a hat from a .glb moved / turned / scaled onto the
  // body, a part replaced by a skinned mesh, fewer triangles, then the package and its check (model3d.js + m3dtools.js)
  m3dflow: async () => {
    const s = new Suite('m3dflow'), THREE = await import('three'), lib = await loadSimplifier();
    const zero = { px: 0, py: 0, pz: 0, rx: 0, ry: 0, rz: 0, s: 100 };
    const centre = (prims, u) => {
      const lo = [1e9, 1e9, 1e9], hi = [-1e9, -1e9, -1e9];
      for (const p of prims) for (let i = 0; i < p.pos.length; i++) { const v = p.pos[i] * u; lo[i % 3] = Math.min(lo[i % 3], v); hi[i % 3] = Math.max(hi[i % 3], v); }
      return [0, 1, 2].map(k => (lo[k] + hi[k]) / 2);
    };
    // currentT() of model3d.js, with the fields as applyInputs() sets them
    const matrix = (prims, u, f) => {
      const c = centre(prims, u), h = new THREE.Object3D(), r = THREE.MathUtils.degToRad, o = new THREE.Vector3(...c);
      h.position.set(o.x + f.px, o.y + f.py, o.z + f.pz); h.rotation.set(r(f.rx), r(f.ry), r(f.rz));
      const k = Math.max(1, f.s) / 100; h.scale.set(k, k, k);
      return new THREE.Matrix4().makeTranslation(h.position.x, h.position.y, h.position.z)
        .multiply(new THREE.Matrix4().makeRotationFromEuler(h.rotation))
        .multiply(new THREE.Matrix4().makeScale(h.scale.x, h.scale.y, h.scale.z))
        .multiply(new THREE.Matrix4().makeTranslation(-o.x, -o.y, -o.z)).elements;
    };
    const glb = n => { const g = readGlb(new Uint8Array(readFileSync(path.join(GLB_DIR, n)))); return { prims: gltfPrimitives(g), u: gltfUnit(g), g }; };
    const hat = glb('kasa_hat.glb'), cape = glb('cape.glb');
    const moved = { px: 3, py: -2.5, pz: 1, rx: 10, ry: -35, rz: 5, s: 90 };
    s.add('transform', [zero, moved, { px: 0.5, py: 0, pz: -12, rx: 90, ry: 180, rz: -45, s: 250 }].map(f => { const T = matrix(hat.prims, hat.u, f); return [f, T, th(mergeImport(hat, hat.u, T, false).pos)]; }), true);
    // the edits, each written into the model and read again as the studio does it
    const p = 'nativeWii/rom/player/pl008/pl008_model_2p.arc', arc = Arc.parse(R(p)), rm = arc.members.find(m => m.type === TYPES.RMD), steps = [];
    const edit = fn => { const doc = readModel(rm.data), r = fn(doc); rm.setData(writeModel(doc)); steps.push([sha(rm.data), rm.data.length]); return r; };
    const image = async (im, size, alpha) => { const q = im.prims.find(x => x.material && x.material.texture >= 0); return q ? encodeTexture(decodePng(gltfImage(im.g, q.material.texture).bytes), size, alpha) : null; };
    const names = readModel(rm.data).objects.map(o => o.name), mats = readModel(rm.data).materials.map(m => m.name);
    edit(doc => hideObject(doc, 1));
    const hatTex = await image(hat, 128, true), capeTex = await image(cape, 256, false);
    const r1 = edit(doc => applyImport(doc, arc, rm.name, { mesh: mergeImport(hat, hat.u, matrix(hat.prims, hat.u, moved), false), skin: false, joint: 'body_j004', baseMat: mats[0], tex: hatTex,
      noEnv: true, alphaTest: true, doubleSided: false, maxInf: 4, replace: null, name: 'm3d_kasa_hat' }));
    const r2 = edit(doc => applyImport(doc, arc, rm.name, { mesh: mergeImport(cape, cape.u, matrix(cape.prims, cape.u, zero), true), skin: true, joint: 'body_j004', baseMat: mats[0], tex: capeTex,
      noEnv: true, alphaTest: false, doubleSided: true, maxInf: 3, replace: names[2], name: (names[2] + '_m3d').slice(0, 40) }));
    const L = new Lighten(rm.data, lib), ks = L.meshes.map((_, k) => k).filter(k => L.drawn[k]), drop = L.meshes.map((_, k) => k).filter(k => !L.drawn[k]);
    const t0 = L.triangles(), plan = L.plan(ks, 0.7), light = L.bytes(plan, drop);
    let t1 = 0; L.meshes.forEach((m, k) => { if (!drop.includes(k)) t1 += (plan.get(k) || m.index).length / 3; });
    rm.setData(light); steps.push([sha(light), light.length]);
    const line = r => [r.report.name, r.report.tris, r.report.batches, r.report.slotsMax, r.report.envelopesNew, r.report.warnings, r.texName, r.texPath];
    s.add('edits', { names, mats, steps, hat: line(r1), cape: line(r2), light: [t0, t1], members: arc.members.map(m => [m.name, m.type, sha(m.data)]) }, true);
    // the package, applied again, and its check
    const all = [];
    (function walk(d) { for (const e of ls(d)) { const q = `${d}/${e}`; if (statSync(path.join(root, q)).isDirectory()) walk(q); else all.push(q); } })('nativeWii/rom');
    const game = new MapGame(async q => (existsSync(path.join(root, q)) ? R(q) : null), all);
    const meta = { id: 'model-tiga', name: 'Model tiga', version: '1.0', author: 'uji', description: 'uji', app_min: '1.0.8.1', bases: { any: true, tested: ['jp'] } };
    const cand = copyCandidates(game), t = await game.heads(cand), heads = Object.fromEntries(cand.filter(q => t[q]).map(q => [q, t[q]]));
    const built = await buildPackage({ meta, edits: new Map([[p, arc]]), game, heads, extra: {}, log: () => {} });
    const check = await applyPackages(game, [await readPackage(built.bytes)]), v = await verifyPackage(built.bytes, game), a = answerOf(v);
    s.add('package', { bytes: sha(built.bytes), len: built.bytes.length, copies: built.copies, files: [...check.files].map(([q, d]) => [q, sha(d)]), refused: check.refused,
      verdict: v.verdict, findings: v.findings.map(f => [f.level, f.code, f.where, f.text]), answer: [a.level, a.title, a.text], heavy: heavyModels(built.manifest).map(m => [m.model, m.times, m.ratio]) }, true);
    s.write();
  },
  // the models of the skills (skillmodels.js): the lists of all 30 characters with names and motions, what a change carries
  // to the mod's other files, and whole mods: Matsu's hawk and boar, the package opened and changed again, a part's own
  // texture, a revert, and a character file that the mod changes for another reason too
  skillflow: async () => {
    const s = new Suite('skillflow'), BS = String.fromCharCode(92), sh = n => n.slice(n.lastIndexOf(BS) + 1);
    const all = [];
    (function walk(d) { for (const e of ls(d)) { const q = `${d}/${e}`; if (statSync(path.join(root, q)).isDirectory()) walk(q); else all.push(q); } })('nativeWii/rom');
    const game = new MapGame(async q => (existsSync(path.join(root, q)) ? R(q) : null), all);
    const rowsOf = q => (existsSync(path.join(root, q)) ? Arc.parse(R(q)).members.map(m => [m.name, m.type, m.size]) : []);
    for (let i = 0; i < 30; i++) {
      const pl = 'pl' + String(i).padStart(3, '0'), f = n => `nativeWii/rom/player/${pl}/${pl}${n}.arc`, taken = new Set(), rows = new Map(skillPaths(pl).map(q => [q, rowsOf(q)]));
      const named = [];                                    // of the models in the other groups, those with a plain name
      for (const q of ['_model', '_model_2p', ...[0, 1, 2, 3, 4, 5, 6].flatMap(k => ['_wep0' + k, `_wep0${k}_2p`]), '_def', '_ev_face', '_ev_hand', '_ev_face_2p', '_ev_hand_2p'].map(f))
        for (const [n, t] of rowsOf(q)) if (t === TYPES.RMD) { taken.add(n); if (skillName(n)) named.push([q, n, skillName(n)]); }
      s.add('list|' + pl, { title: SKILL_TITLE, named, models: skillModels(pl, rows, taken).map(([q, n]) => [q, n, skillName(n), skillMotions(Arc.parse(R(q)), n).map(m => [m.name, listMotions(m.data).map(x => x.index)])]) }, true);
    }
    // the studio's state and the edits of studio.js / model3d.js
    const start = () => ({ edits: new Map(), notes: new Map(), hd: new Map() });
    const prune = (S, p) => {
      const arc = S.edits.get(p); if (!arc) return;
      const orig = Arc.parse(R(p)), n = S.notes.get(p) || new Map(); let changed = arc.members.length !== orig.members.length;
      for (const m of arc.members) { const o = orig.get(m.name, m.type); if (o && equalBytes(m.data, o.data)) n.delete(m.name + ':' + m.type); else changed = true; }
      if (!changed) { S.edits.delete(p); S.notes.delete(p); }
    };
    const own = (S, p) => { if (!S.edits.has(p)) S.edits.set(p, Arc.parse(R(p))); return S.edits.get(p); };
    const note = (S, p, k, t) => { const n = S.notes.get(p) || new Map(); n.set(k, t); S.notes.set(p, n); };
    const setMember = (S, p, name, type, data, t) => {
      const arc = own(S, p), was = cloneArc(arc); arc.get(name, type).setData(data); note(S, p, name + ':' + type, t);
      for (const q of [...follow(S, p, was, t), p]) prune(S, q);
    };
    const recolourTex = (S, p, name, deg) => {
      const m = (S.edits.get(p) || Arc.parse(R(p))).get(name, TYPES.TEX), t = parseTex(m.data), L = t.levels[0]; if ([8, 9, 10].includes(t.fmt)) throw new Error('palette');
      const work = recolour(texRGBA(m.data, null).rgba, null, { hue: deg, sat: 1, val: 1, colorize: false, colorHue: ((deg % 360) + 360) % 360 });
      setMember(S, p, name, TYPES.TEX, retexture(m.data, work, L.w, L.h), `${sh(name)}: warna: hue ${deg}°, sat 100%, terang 100%`);
    };
    const hide = (S, p, rmd, k) => {
      const arc = own(S, p), m = arc.get(rmd, TYPES.RMD), doc = readModel(m.data), was = cloneArc(arc), t = doc.objects[k].name + ' disembunyikan';
      hideObject(doc, k); m.setData(writeModel(doc)); const key = rmd + ':' + TYPES.RMD, old = (S.notes.get(p) || new Map()).get(key); note(S, p, key, (old ? old + '; ' : '') + t); follow(S, p, was, t);
    };
    const split = (S, p, rmd, tex, size) => {              // Pisahkan bagian: the first part that uses the texture
      const arc = own(S, p), rm = arc.get(rmd, TYPES.RMD), dir = rmd.slice(0, rmd.lastIndexOf(BS) + 1), M = parseRmd(rm.data), short = sh(tex);
      const d = M.draws.find(x => M.materials.find(y => y.index === x.mat).layers.some(l => l.tex === short)), o = M.objects.find(x => x.index === d.obj);
      let k = o.index, newTex; do { newTex = `${short}_p${k++}`; } while (arc.get(dir + newTex, TYPES.TEX) || newTex.length > 40);
      const r = splitPart(rm.data, { objIndex: o.index, layerTex: short, newTex, newPath: dir + newTex, fillUV: false });
      const T = parseTex(arc.get(tex, TYPES.TEX).data), L = T.levels[0], from = texRGBA(arc.get(tex, TYPES.TEX).data, null).rgba, h = Math.max(8, Math.round(size * L.h / L.w)), img = new Uint8Array(size * h * 4);
      for (let y = 0; y < h; y++) for (let x = 0; x < size; x++) { const sx = Math.min(L.w - 1, Math.floor((x + 0.5) / size * L.w)), sy = Math.min(L.h - 1, Math.floor((y + 0.5) / h * L.h)); img.set(from.subarray((sy * L.w + sx) * 4, (sy * L.w + sx) * 4 + 4), (y * size + x) * 4); }
      const mips = Math.max(1, Math.min(T.mips, 1 + Math.floor(Math.log2(Math.min(size, h))))), was = cloneArc(arc);
      rm.setData(r.data); const at = arc.find(tex, TYPES.TEX);
      arc.members.splice(at >= 0 ? at + 1 : arc.members.length, 0, new Member(dir + newTex, TYPES.TEX, 2, { data: buildTex({ name: newTex, fmt: 14, width: size, height: h, mips, data: encodeMips(img, size, h, 14, mips) }) }));
      note(S, p, rmd + ':' + TYPES.RMD, `${o.name}: material ${r.material}`); note(S, p, dir + newTex + ':' + TYPES.TEX, `tekstur baru ${newTex} ${size}×${h}`);
      follow(S, p, was, `${o.name}: material ${r.material}`);
    };
    const revert = (S, p, name, type) => {
      const arc = S.edits.get(p), was = cloneArc(arc); arc.get(name, type).setData(Arc.parse(R(p)).get(name, type).data); S.notes.get(p).delete(name + ':' + type);
      for (const q of [...follow(S, p, was, 'dikembalikan'), p]) prune(S, q);
    };
    const cand = copyCandidates(game), t = await game.heads(cand), heads = Object.fromEntries(cand.filter(q => t[q]).map(q => [q, t[q]]));
    const make = async (S, id, version) => {
      const built = await buildPackage({ meta: { id, name: 'Jurus uji', version, author: 'uji', description: 'uji', app_min: '1.0.8.1', bases: { any: true, tested: ['jp'] } }, edits: S.edits, game, heads, extra: {}, log: () => {} });
      const check = await applyPackages(game, [await readPackage(built.bytes)]), v = await verifyPackage(built.bytes, game);
      s.add(`mod|${id}|${version}`, { notes: [...S.notes].map(([p, m]) => [p, [...m]]), bytes: sha(built.bytes), len: built.bytes.length, manifest: built.manifest, copies: built.copies,
        files: [...check.files].map(([q, d]) => [q, sha(d)]), refused: check.refused, verdict: v.verdict, findings: v.findings.map(f => [f.level, f.code, f.where, f.text]) }, true);
      return built.bytes;
    };
    const open = async bytes => {
      const p = await readPackage(bytes), res = await applyPackages(game, [p]), S = start(), from = `dari paket ${p.manifest.id} ${p.manifest.version}`;
      for (const [q, b] of res.files) { S.edits.set(q, Arc.parse(b)); S.notes.set(q, new Map(((p.manifest.files.find(x => x.path === q) || {}).members || []).map(m => [m.member + ':' + parseInt(m.type, 16), from]))); prune(S, q); }
      return S;
    };
    const P = n => `nativeWii/rom/player/pl024/pl024${n}.arc`, HAWK = ['model', 'game', 'pl024', 'wp024_09'].join(BS), BOAR = HAWK.replace('_09', '_10'), BEAR = HAWK.replace('_09', '_07');
    let S = start();
    recolourTex(S, P('_ab'), HAWK + '_BM', 120); hide(S, P('_b'), BOAR, 0);
    S = await open(await make(S, 'jurus-uji', '1.1'));
    recolourTex(S, P('_ab'), HAWK + '_BM', -60); revert(S, P('_b'), BOAR, TYPES.RMD);
    S = await open(await make(S, 'jurus-uji', '1.2'));
    split(S, P('_ab'), HAWK, HAWK + '_BM', 128);
    await make(S, 'jurus-uji', '1.3');
    revert(S, P('_ab'), HAWK + '_BM', TYPES.TEX);
    await make(S, 'jurus-uji', '1.4');
    S = start();
    { const m = Arc.parse(R(P(''))).members.find(x => x.type === TYPES.LMT && sh(x.name) === 'pl024_ab'), d = m.data.slice(); d[d.length - 1] ^= 1; setMember(S, P(''), m.name, TYPES.LMT, d, 'gerak'); }
    recolourTex(S, P('_zab0'), BEAR + '_BM', 90); recolourTex(S, P('_ab'), HAWK + '_BM', 45);
    await make(S, 'jurus-gerak', '1.0');
    s.write();
  },
  // the mod check: every member of some of the game's ARCs, the same members broken in many small ways, whole ARCs,
  // whole packages with and without the game
  verify: async () => {
    const s = new Suite('verify');
    const D = 'nativeWii/rom/player/pl008/', B = 'nativeWii/rom/battle.arc', EV = 'nativeWii/rom/demo/evm/evm001_00.arc';
    const shared = new Set(Arc.parse(R(B)).members.map(m => m.name));
    const run = (type, d, o) => { const l = []; checkMember(type, d, o, (lv, c, t) => l.push([lv, c, t])); return l; };
    for (const p of [D + 'pl008_model_2p.arc', D + 'pl008_def.arc', D + 'pl008_wep00.arc', D + 'pl008.arc', B, 'nativeWii/rom/battleQuest.arc', EV, 'nativeWii/rom/stage/st001/m001.arc', 'nativeWii/rom/jpn/init_wii.arc']) {
      const arc = Arc.parse(R(p)), info = new Map(), out = [];
      for (const m of arc.members) { const l = []; info.set(m.key, checkMember(m.type, m.data, m.data, (lv, c, t) => l.push([lv, c, t]))); if (l.length) out.push([m.name, l]); }
      const whole = []; checkArc(arc, arc, info, 0, (...x) => whole.push(x.slice(0, 4)), shared);
      const less = Arc.parse(R(p)); less.members.splice(1, 1); const lost = []; checkArc(less, arc, info, 0, (...x) => lost.push(x.slice(0, 4)), shared);
      s.add(`arc|${p}`, { members: arc.members.length, out, whole, lost });
    }
    // broken on purpose, by a recipe both sides know (fuzz)
    const jobs = [[D + 'pl008_model_2p.arc', TYPES.RMD, 0, 160], [D + 'pl008_wep00.arc', TYPES.RMD, 0, 60], [D + 'pl008_model_2p.arc', TYPES.TEX, 0, 60], [D + 'pl008_def.arc', TYPES.LMT, 0, 80],
      [D + 'pl008_def.arc', TYPES.EFL, 0, 60], [D + 'pl008_def.arc', TYPES.ECO, 0, 40], [D + 'pl008_def.arc', TYPES.MEF, 0, 40], [D + 'pl008_def.arc', TYPES.EAN, 0, 40], ['nativeWii/rom/battleQuest.arc', TYPES.PLT, 0, 40],
      ['nativeWii/rom/battleQuest.arc', MSG_T, 0, 60], ['nativeWii/rom/battleQuest.arc', FNT_T, 0, 30], [B, MCL_TYPE, 0, 60], [B, LSP_TYPE, 0, 60], [EV, 0x4c0db839, 0, 80], [EV, -1, 0, 80]];
    for (const [p, type, k, n] of jobs) {
      const arc = Arc.parse(R(p)), m = arc.members.filter(q => (type === -1 ? isXfs(q.data) : q.type === type))[k];
      if (!m) { console.log('verify: no member of type ' + (type >>> 0).toString(16) + ' in ' + p); continue; }
      const rows = [];
      for (let seed = 1; seed <= n; seed++) { const d = fuzz(m.data, seed), l = run(m.type, d, seed % 3 ? m.data : null); rows.push([l.map(x => x[0][0] + ':' + x[1]).join(' '), shaS(JSON.stringify(l)).slice(0, 12)]); }
      s.add(`fuzz|${p}|${m.name}|${m.type >>> 0}|${n}`, rows, true);
    }
    // pictures of a texture pack
    const png = encodePng(new Uint8Array(64 * 64 * 4).fill(200), 64, 64), pics = [['textures/tex1_64x64_0123456789abcdef_14.png', png], ['textures/tex1_32x64_0123456789abcdef_14.png', png], ['textures/tex1_24x24_0123456789abcdef_14.png', png], ['textures/x.png', png]];
    for (let seed = 1; seed <= 40; seed++) pics.push([seed % 5 ? 'textures/tex1_64x64_0123456789abcdef_14.png' : 'textures/tex1_64x64_0123456789abcdef_14.dds', fuzz(seed % 5 ? png : dds(64, 64), seed)]);
    pics.push(['textures/tex1_64x64_0123456789abcdef_14.dds', dds(64, 64)], ['textures/tex1_64x64_0123456789abcdef_14.dds', dds(9000, 16)], ['textures/tex1_64x64_0123456789abcdef_14.dds', dds(64, 64).slice(0, 900)]);
    s.add('pictures', pics.map(([n, d]) => { const l = []; const mem = checkPicture(n, d, (lv, c, t) => l.push([lv, c, t])); return [mem, l]; }), true);
    // whole packages: the same bytes on both sides (buildPackage is checked by "sb3umod")
    const game = new MapGame(async p => (existsSync(path.join(root, p)) ? R(p) : null), []);
    game.original = true;
    game.list = dir => readdirSync(path.join(root, dir), { withFileTypes: true }).map(e => ({ name: e.name, dir: e.isDirectory() }));
    const meta = { id: 'uji', name: 'Uji', version: '1.0', author: 'uji', bases: { any: true, tested: ['jp'] } };
    for (const [name, make] of PACKS(D, B, EV)) {
      const { bytes, noGame } = await make({ buildPackage, game, meta, R, Arc, TYPES });
      const r = await verifyPackage(bytes, noGame ? null : game), a = answerOf(r);
      s.add('package|' + name, { result: r, answer: a, heavy: heavyModels(manifestOf(bytes)), report: reportText(r, new Date(Date.UTC(2026, 11, 24, 1, 2))) }, true);
    }
    s.write();
  },
  // streamed sounds: the codec on made up sounds and on the game's own files, broken headers, the song lists
  suara() {
    const s = new Suite('suara');
    for (const [id, o] of SOUNDS()) {
      const pcm = o.kinds.map((k, c) => wave(k, o.n, o.seed + c)); if (o.same) pcm.push(pcm[0]);
      const b = encodeDspw({ pcm, rate: o.rate, loop: o.loop }), d = decodeDspw(b);
      s.add('enc|' + id, { len: b.length, sha: sha(b), info: dspwInfo(b), coef: [...readDspw(b).channels[0].coef], pcm: d.pcm.map(th), check: checkDspw(b) }, true);
    }
    // a header changed in one place each: what the check says
    const make = loop => encodeDspw({ pcm: [wave('song', 9000, 3), wave('song', 9000, 4)], rate: 32000, loop });
    const base = [make({ start: 2999, end: 8000 }), make(null), encodeDspw({ pcm: [wave('song', 100, 9)], rate: 28000 })];
    base.forEach((b0, k) => {
      const rows = [];
      for (let at = 0; at < 0x80; at += 2) for (const v of [0, 1, 0x7fff, 0xffff]) { const d = b0.slice(); d[at] = v >> 8; d[at + 1] = v & 255; const l = checkDspw(d); rows.push([at, v, shaS(JSON.stringify(l)).slice(0, 10), l.map(x => x.code).join(' ')]); }
      s.add('broken|' + k, rows);
      s.add('cut|' + k, [0, 10, 0x7f, 0x80, 0x90, b0.length - 1].map(n => checkDspw(b0.subarray(0, n))), true);
    });
    for (const p of SOUND_FILES) { const b = R(p), d = decodeDspw(b); s.add('game|' + p, { info: dspwInfo(b), pcm: d.pcm.map(th), check: checkDspw(b), level: loudness16(d.pcm, d.rate), peaks: th(peaks(d.pcm)) }, true); }
    const other = { size: 123456, samples: 9000, channels: 2, rate: 32000, loop: { start: 100, end: 8999 } };
    for (const p of MUSIC_TABLES) for (const m of Arc.parse(R(p)).members) if (m.type === STRQ_TYPE) {
      const rows = readStrq(m.data), n = rows[rows.length >> 1].name;
      s.add(`strq|${p}|${m.name}`, { rows: rows.map(r => [r.at, r.name, r.values]), patched: sha(patchStrq(m.data, n.toUpperCase(), other)), none: patchStrq(m.data, 'sound\\x', other), same: patchStrq(patchStrq(m.data, n, other), n, { ...other }) !== m.data });
    }
    // names, groups and owners of every sound of the disc
    const charName = pl => CHARS[+pl.slice(2)] || pl, dirs = [MUSIC_DIR, EVENT_DIR, ...ls(SOUND + 'voice').map(d => SOUND + 'voice/' + d + '/data')];
    for (const d of dirs) if (existsSync(path.join(root, d))) { const l = ls(d).filter(f => /\.dspw$/i.test(f)); s.add('names|' + d, l.map(f => [f, nameSound(d + '/' + f, charName), soundLine(d + '/' + f, charName)])); }
    s.add('dirs', Array.from({ length: 30 }, (_, i) => 'pl' + String(i).padStart(3, '0')).map(pl => voiceDirs(pl).map(v => [v.dir, ['3h041_004.dspw', '3h001_004.dspw', '3h029_ten_1.dspw'].map(v.take)])), true);
    s.write();
  },
  // sound editing on samples: every step of it, bit for bit
  suaraedit() {
    const s = new Suite('suaraedit');
    for (const [from, to, n] of [[44100, 32000, 30000], [48000, 28000, 20001], [22050, 32000, 9999], [8000, 28000, 3000], [32000, 32000, 500], [44100, 28000, 5], [96000, 32000, 1]]) s.add(`resample|${from}|${to}|${n}`, th(resample(wave32('song', n, 5), from, to)));
    const six = [1, 2, 3, 4, 5, 6].map(k => wave32('song', 4000, k));
    for (const k of [1, 2, 3, 4, 5, 6]) for (const w of [1, 2]) s.add(`mix|${k}|${w}`, mix(six.slice(0, k), w).map(th));
    const two = [wave32('speech', 90000, 7), wave32('speech', 90000, 8)], quiet = [new Float32Array(70000)], late = [Float32Array.from({ length: 70000 }, (_, i) => (i > 30000 && i < 40000 ? wave32('song', 1, i)[0] : 0))];
    for (const [id, ch] of [['two', two], ['quiet', quiet], ['late', late], ['one', [two[1]]]]) s.add('measure|' + id, { loud: loudness(ch, 28000), part: loudness(ch, 28000, 1234, 60000), range: soundRange(ch, 28000), peaks: th(peaks(ch, 600)), few: th(peaks(ch.map(x => x.subarray(0, 100)), 600)) }, true);
    for (const [id, o] of EDITS()) {
      const src = o.kinds.map((k, c) => wave32(k, o.n, o.seed + c)); if (o.same) src.push(src[0]);
      const r = render(src, o.rate, o.p);
      s.add('render|' + id, { pcm: r.pcm.map(th), loop: r.loop, info: r.info }, true);
    }
    s.write();
  },
  // mods with replaced sounds: the packages (byte for byte), the song lists, what the check says, the change list
  suarapaket: async () => {
    const s = new Suite('suarapaket');
    const game = new MapGame(async p => (existsSync(path.join(root, p)) ? R(p) : null), [...MUSIC_TABLES, ...SOUND_FILES]);
    game.original = true;
    game.list = dir => readdirSync(path.join(root, dir), { withFileTypes: true }).map(e => ({ name: e.name, dir: e.isDirectory() }));
    const meta = { id: 'uji-suara', name: 'Uji Suara', version: '1.0', author: 'uji', description: 'Uji', bases: { any: true, tested: ['jp'] } };
    const studio = () => {
      const S = { game, edits: new Map(), notes: new Map(), sounds: new Map(), hd: new Map(), charName: pl => CHARS[+pl.slice(2)] || pl };
      const getArc = async p => S.edits.get(p) || Arc.parse(R(p));
      const setMember = async (p, name, type, data, note) => {
        const arc = await getArc(p), orig = Arc.parse(R(p)); arc.get(name, type).setData(data);
        if (!S.notes.has(p)) S.notes.set(p, new Map()); S.notes.get(p).set(name + ':' + type, note);
        for (const m of arc.members) if (equalBytes(m.data, orig.get(m.name, m.type).data)) S.notes.get(p).delete(m.name + ':' + m.type);
        if (arc.members.every(m => equalBytes(m.data, orig.get(m.name, m.type).data))) { S.edits.delete(p); S.notes.delete(p); } else S.edits.set(p, arc);
      };
      return { S, sounds: initSounds({ S, getArc, setMember, record: (_, f) => f(), charName: S.charName }) };
    };
    for (const [id, change, noGame] of SOUND_MODS(R)) {
      const w = studio(); await change(w);
      const pkg = await buildPackage({ meta, edits: w.S.edits, whole: new Map([...w.S.sounds].map(([p, x]) => [p, x.data])), game, copies: true, heads: {} });
      const bytes = pkg.bytes, v = await verifyPackage(bytes, noGame ? null : game), a = answerOf(v);
      let applied = null;
      if (id === 'good') { const r = await applyPackages(game, [await readPackage(bytes)]); applied = [[...r.files].map(([p, d]) => [p, sha(d)]), r.create, sha(riivolutionZip(r.files, r.create))]; }
      s.add(id, { len: pkg.bytes.length, sha: sha(pkg.bytes), manifest: pkg.manifest, rows: changeRows(w.S), size: soundBytes(w.S), result: v, answer: a, report: reportText(v, new Date(Date.UTC(2026, 11, 24, 1, 2))), applied }, true);
    }
    s.write();
  },
};
// ------------------------------------------------------------------------------------------------ sounds (the Kotlin test has the same)
/** made up sounds as whole numbers, so both sides start from the same samples */
function wave(kind, n, seed = 1) {
  let x = (seed * 2654435761) >>> 0 || 1; const next = () => { x ^= x << 13; x >>>= 0; x ^= x >>> 17; x ^= x << 5; x >>>= 0; return x; };
  return Int16Array.from({ length: n }, (_, i) => {
    const r = next();
    if (kind === 'noise') return (r & 0x7fff) - 16384;
    if (kind === 'square') return Math.floor(i / 50) % 2 ? 32767 : -32768;
    if (kind === 'silent') return 0;
    if (kind === 'speech') { const e = Math.max(0, Math.sin(i / 1500 + seed)); return Math.round(e * (9000 * Math.sin(i / 32) + 6000 * Math.sin(i / 6.2) + 3000 * Math.sin(i / 2.35)) + (r % 200) - 100); }
    return Math.round(11000 * Math.sin(i / (9 + seed)) + 5000 * Math.sin(i / 3.3) * Math.sin(i / 4000) + (r % 64));       // song
  });
}
const wave32 = (kind, n, seed) => Float32Array.from(wave(kind, n, seed), v => v / 32768);
const SOUNDS = () => {
  const out = [];
  for (const k of ['song', 'speech', 'noise', 'square', 'silent']) out.push([`${k}|30011`, { kinds: [k], n: 30011, seed: 2, rate: 28000 }]);
  for (let n = 1; n <= 30; n++) out.push([`short|${n}`, { kinds: ['song'], n, seed: n, rate: 28000 }]);
  for (const start of [0, 1, 2, 13, 14, 15, 27, 9999]) for (const end of [39999, 37950]) out.push([`loop|${start}|${end}`, { kinds: ['song', 'speech'], n: 40000, seed: 5, rate: 32000, loop: { start, end } }]);
  out.push(['same', { kinds: ['song'], same: true, n: 20000, seed: 6, rate: 32000, loop: { start: 400, end: 19000 } }], ['long', { kinds: ['speech'], n: 700000, seed: 3, rate: 32000 }]);
  return out;
};
const EDITS = () => {
  const n = 100000, song = { kinds: ['song', 'speech'], n, seed: 4, rate: 32000 }, line = { kinds: ['speech'], n, seed: 2, rate: 28000 }, both = { kinds: ['song'], same: true, n, seed: 9, rate: 32000 };
  return [
    ['as it is', { ...song, p: {} }], ['part', { ...line, p: { start: 1000, end: 11000 } }], ['longer', { ...line, p: { start: 0, end: 30000, length: 60000 } }], ['cut', { ...line, p: { start: 5000, end: 90000, length: 30000 } }],
    ['louder', { ...line, p: { gain: 14.5 } }], ['louder song', { ...song, p: { gain: 20 } }], ['no limit', { ...song, p: { gain: 20, limit: false } }], ['softer', { ...song, p: { gain: -6.5 } }],
    ['loop', { ...song, p: { start: 0, end: 90000, loopFrom: 30000, smooth: true } }], ['loop, hard', { ...song, p: { start: 700, end: 90000, loopFrom: 30000 } }], ['loop from the start', { ...song, p: { start: 500, end: 60000, loopFrom: 0, smooth: true } }],
    ['loop near the start', { ...song, p: { start: 500, end: 60000, loopFrom: 520, smooth: true, gain: 12 } }], ['loud loop', { ...song, p: { start: 0, end: 90000, loopFrom: 30000, smooth: true, gain: 14 } }], ['loud loop from 0', { ...both, p: { loopFrom: 0, gain: 9, smooth: true } }],
    ['fixed', { ...song, p: { length: 80000, loop: { start: 5000, end: 50000 }, smooth: true } }], ['fixed, short part', { ...song, p: { end: 30000, length: 80000, loop: { start: 5000, end: 50000 }, smooth: true, gain: 8 } }],
    ['short loop', { ...song, p: { start: 0, end: 4000, loopFrom: 3000, smooth: true, gain: 10 } }], ['tiny', { ...line, p: { start: 50, end: 150, gain: 18 } }], ['tiny loop', { ...song, p: { start: 50, end: 150, loopFrom: 60, gain: 18, smooth: true } }],
    ['both', { ...both, p: { gain: 3, start: 10, end: 70000 } }], ['silent', { ...line, kinds: ['silent'], p: { gain: 24, length: 5000 } }], ['square', { ...song, kinds: ['square', 'noise'], p: { gain: 1, loopFrom: 40000 } }],
  ];
};
const SOUND_MODS = R => {
  const info = p => dspwInfo(R(p)), v0 = info(V), s0 = info(M), c0 = info(C);
  const fixed = (i, n, k) => { const r = render(i.channels > 1 ? [wave32(k, n, 1), wave32(k, n, 2)] : [wave32(k, n, 1)], i.rate, { length: i.samples, loop: i.loop }); return encodeDspw({ pcm: r.pcm, rate: i.rate, loop: r.loop }); };
  const voice = fixed(v0, 20000, 'speech'), track = fixed(c0, 90000, 'song');
  const song = (() => { const r = render([wave32('song', 300000, 3), wave32('song', 300000, 4)], s0.rate, { start: 0, loopFrom: 90005, smooth: true }); return encodeDspw({ pcm: r.pcm, rate: s0.rate, loop: r.loop }); })();
  const two = async w => { await w.sounds.put(M, song, 'lagu baru'); await w.sounds.put(V, voice, 'suara baru'); };
  const swap = (w, p, data) => w.S.sounds.set(p, { ...w.S.sounds.get(p), data });
  const broken = change => async w => { await two(w); return change(w); };
  const own = R(M), o = readDspw(own), flat = (n, v) => new Int16Array(n).fill(v);
  return [
    ['good', async w => { await w.sounds.put(V, voice, 'suara baru'); await w.sounds.put(C, track, ''); await w.sounds.put(M, song, 'lagu baru'); }],
    ['put back', async w => { await two(w); await w.sounds.revert(M); await w.sounds.put(V, R(V), ''); await w.sounds.put(C, track, 'trek'); }],
    ['resync', async w => { await two(w); w.S.edits.delete(MUSIC_TABLES[0]); w.S.notes.delete(MUSIC_TABLES[0]); await w.sounds.resync(); }],
    ['own song, other loop', async w => { await w.sounds.put(M, writeDspw({ ...o.info, loop: { start: o.info.loop.start + 32000, end: o.info.loop.end }, channels: o.channels }), 'titik ulang'); }],
    ['own song, cut', async w => { await w.sounds.put(M, writeDspw({ samples: 81000 * 14, rate: o.info.rate, channels: o.channels.map(q => ({ coef: q.coef, data: q.data.slice(8 * 9000, 8 * 90000) })) }), ''); }],
    ['silent', async w => { await w.sounds.put(ONCE, encodeDspw({ pcm: [flat(4e6, 0), flat(4e6, 0)], rate: 32000 }), ''); }],
    ['clipped', async w => { const x = wave('square', v0.samples, 1); await w.sounds.put(V, encodeDspw({ pcm: [x], rate: v0.rate }), ''); }],
    ['no lists', broken(w => { w.S.edits.clear(); w.S.notes.clear(); })], ['one list', broken(w => { w.S.edits.delete(MUSIC_TABLES[1]); w.S.notes.delete(MUSIC_TABLES[1]); })], ['lists alone', broken(w => { w.S.sounds.delete(M); })],
    ['other length', broken(w => swap(w, V, encodeDspw({ pcm: [flat(9000, 500)], rate: v0.rate })))], ['other rate', broken(w => swap(w, V, encodeDspw({ pcm: [wave('song', v0.samples, 1)], rate: 44100 })))],
    ['stereo line', broken(w => { const x = decodeDspw(voice).pcm[0]; swap(w, V, encodeDspw({ pcm: [x, x], rate: v0.rate })); })], ['not a sound', broken(w => swap(w, V, Uint8Array.from({ length: 5000 }, (_, i) => (i * 7919) & 255)))],
    ['cut file', broken(w => swap(w, M, song.slice(0, song.length >> 1)))], ['loop past the end', broken(w => { const d = song.slice(); d.set([0, 0x89, 0x54, 0x40], 0x14); swap(w, M, d); })], ['loop state', broken(w => { const d = song.slice(); d[0x67] ^= 255; swap(w, M, d); })],
    ['broken list', broken(w => { const m = w.S.edits.get(MUSIC_TABLES[0]).members.find(x => x.type === STRQ_TYPE), d = m.data.slice(); d.set([0, 1, 0x5f, 0x90], 8); m.setData(d); })],
    ['no game', two, true],
  ];
};
// motions as Mod Studio up to 1.0.3-beta wrote them: some codes below 8 (the Kotlin test does the same to the same bytes)
function oldCodes(src, doc) {
  const d = src.slice(), n = be16(d, 6);
  let hit = 0;
  for (let i = 0; i < n; i++) {
    const o = be32(d, 8 + 4 * i);
    if (!o || !doc.slots[i]) continue;
    const t = be32(d, o), tc = be32(d, o + 4);
    for (let k = 0; k < tc; k += 2) {
      const a = t + 0x24 * k, type = d[a + 3], size = be32(d, a + 8), off = be32(d, a + 12);
      if (!size) continue;
      if (type === 4) { d[off] = 0; d[off + 1] = k % 8; hit++; } else if (type === 5) { d[off] = k % 8; hit++; } else if (type === 7) { d[off] &= 0xF0; d[off + 1] = (d[off + 1] & 0x1F) | 0x40; hit++; }
    }
  }
  return hit ? d : null;
}
/** a member broken by a recipe of its seed: numbers written over parts of it, or its end cut off */
function fuzz(src, seed) {
  let d = src.slice(), x = (seed * 2654435761) >>> 0;
  const next = () => { x ^= x << 13; x >>>= 0; x ^= x >>> 17; x ^= x << 5; x >>>= 0; return x; };
  const n = 1 + next() % 3, VAL = [0, 0xFFFFFFFF, 0x7FFFFFFF, 0x7FC00000, 1, 0x100, d.length, d.length - 4];
  const wide = seed % 2 ? d.length : Math.min(d.length, 0x400);
  for (let i = 0; i < n; i++) {
    const kind = next() % 5, at = next() % wide;
    if (kind === 0) d[at] = next() & 255;
    else if (kind === 1 || kind === 2) { const o = at & ~3; if (o + 4 <= d.length) put32(d, o, VAL[next() % 8]); }
    else if (kind === 3) { const o = at & ~1; if (o + 2 <= d.length) put16(d, o, next() & 0xFFFF); }
    else if (i === 0 && seed % 4 === 0) d = d.slice(0, 16 + next() % d.length);
    else { const o = at & ~3; if (o + 4 <= d.length) put32(d, o, next() % 64); }
  }
  // a texture with millions of sizes only makes the web's reader slow; its count is left as it was
  for (let i = 0; i + 40 <= Math.min(d.length, 0x100); i += 4) if (be32(d, i) === 0x54455830 && be32(d, i + 0x24) > 64) put32(d, i + 0x24, 3);
  return d;
}
/** a DXT1 picture without its pixels' sense */
function dds(w, h) {
  const d = new Uint8Array(128 + Math.ceil(w / 4) * Math.ceil(h / 4) * 8), v = new DataView(d.buffer);
  d.set([0x44, 0x44, 0x53, 0x20]); v.setUint32(4, 124, true); v.setUint32(12, h, true); v.setUint32(16, w, true); v.setUint32(28, 1, true); v.setUint32(76, 32, true); d.set([0x44, 0x58, 0x54, 0x31], 84);
  return d;
}
const manifestOf = b => { try { return JSON.parse(strFromU8(unzipSync(b)['mod.json'])); } catch { return {}; } };
/** the packages of "verify": [name, make]; the Kotlin test builds the same ones */
const PACKS = (D, B, EV) => {
  const one = (p, edit, more = {}) => async ({ buildPackage, game, meta, R, Arc }) => {
    const arc = Arc.parse(R(p)); edit(arc);
    let { bytes } = await buildPackage({ meta, edits: new Map([[p, arc]]), game, copies: false, extra: {} });
    if (more.bytes) bytes = more.bytes(bytes);
    return { bytes, noGame: more.noGame };
  };
  const M = D + 'pl008_model_2p.arc', first = (a, t) => a.members.find(m => m.type === t);
  const texel = a => { const m = first(a, TYPES.TEX), d = m.data.slice(); d[0x200] ^= 1; m.setData(d); };
  const rmd = fn => a => { const m = first(a, TYPES.RMD); m.setData(fn(m.data.slice())); };
  const lmt = fn => a => { const m = first(a, TYPES.LMT); m.setData(fn(m.data.slice())); };
  return [
    ['texel', one(M, texel)], ['texel, no game', one(M, texel, { noGame: true })],
    ['cut off', one(M, texel, { bytes: b => b.slice(0, b.length - 40) })],
    ['damaged', one(M, texel, { bytes: b => { const c = b.slice(); c[b.length >> 1] ^= 0xFF; return c; } })],
    ['draw count', one(M, rmd(d => { put32(d, 0x28, be32(d, 0x28) - 1); return d; }))],
    ['model cut', one(M, rmd(d => d.slice(0, d.length - 0x4000)))],
    ['joint gone', one(M, rmd(d => { d[0x30 + 5] = 0xFF; return d; }))],
    ['texture gone', one(M, a => { a.members.splice(a.members.findIndex(m => m.type === TYPES.TEX), 1); })],
    ['model twice as big', one(M, a => { const m = first(a, TYPES.RMD), d = new Uint8Array(m.data.length * 4 + 200000); d.set(m.data); m.setData(d); })],
    ['motion cut', one(D + 'pl008_def.arc', lmt(d => d.slice(0, d.length - 0x3000)))],
    ['motion emptied', one(D + 'pl008_def.arc', lmt(d => { const l = readLmt(d); l.slots[l.slots.findIndex(Boolean)] = null; return writeLmt(l); }))],
    ['effect gone', one(D + 'pl008_def.arc', a => { a.members.splice(a.members.findIndex(m => m.type === TYPES.EFL), 1); const m = first(a, TYPES.ECO), d = m.data.slice(); d[0x13] = d[0x13]; m.setData(Uint8Array.from([...d, 0])); })],
    ['added member', one(M, a => { const m = first(a, TYPES.TEX); a.members.push(new Member('model\\baru', TYPES.TEX, m.flags, { data: m.data.slice(0, m.data.length >> 1) })); a.members.push(new Member('aneh/nama', 0x12345678, m.flags, { data: new Uint8Array(20).fill(7) })); })],
    ['xfs cut', one(EV, a => { const m = a.members.find(q => isXfs(q.data)); m.setData(m.data.slice(0, m.data.length - 9)); })],
  ];
};
// the Peta scene: stage.js load() without the viewer (its own steps, the studio's functions), phone and desktop budgets
async function mapScene(stageId, mission, touch) {
  const { parseTss, gimmickMotion, parseMissionStart } = await imp('stage.js');
  const { missionSpawns, enemyModels, spawnMatrices, modelFor, armyName, posedModel, weaponFor, armedModel } = await imp('battlefield.js');
  const { parseLds, ldsFirst } = await imp('lds.js');
  const THREE = await import('three');
  const dir = `nativeWii/rom/stage/${stageId}/`;
  const missions = ls(dir).filter(x => /^m\d{3}\.arc$/.test(x)).map(x => x.slice(0, 4));
  const has = p => existsSync(path.join(root, p));
  const arcAt = p => (has(p) ? Arc.parse(R(p)) : null);
  const names = [mission ? `${mission}.arc` : null, `${stageId}.arc`, ...missions.filter(m => m !== mission).map(m => m + '.arc')].filter(Boolean);
  const arcs = [];
  for (const n of names) { const a = arcAt(dir + n); if (a) arcs.push({ path: dir + n, arc: a }); }
  const findMember = (name, type) => { for (const a of arcs) { const m = a.arc.get(name, type); if (m) return { ...a, m }; } return null; };
  const rmdByShort = new Map();
  for (const a of arcs) for (const m of a.arc.members) if (m.type === TYPES.RMD && !rmdByShort.has(m.short)) rmdByShort.set(m.short, { ...a, m });
  const maxTex = touch ? 256 : 512;
  const texturesOf = (model, rmdName) => {
    const out = [];
    for (const nm of new Set(model.materials.flatMap(x => x.layers.map(l => l.tex)))) {
      const full = model.wrapper.texPaths.find(p => p.split('\\').pop() === nm) || rmdName.slice(0, rmdName.lastIndexOf('\\') + 1) + nm;
      const f = findMember(full, TYPES.TEX);
      if (!f) continue;
      try {
        const t = parseTex(f.m.data);
        let L = t.levels[0];
        for (const lv of t.levels) if (Math.max(L.w, L.h) > maxTex && lv.size) L = lv;
        const p = [8, 9, 10].includes(t.fmt) ? f.arc.get(full, TYPES.PLT) : null;
        out.push([nm, full, f.path, L.w, L.h, L.off, t.fmt, !!p]);
      } catch { continue; }
    }
    return out;
  };
  const geo = model => shaS(JSON.stringify(model.objects.map(o => [o.name, o.index, th(o.geometry.pos), th(o.geometry.nrm)]))) + ':' + model.materials.map(m => m.index).join(',') + ':' + model.draws.map(d => `${d.mat}/${d.obj}`).join(',');
  const S = { arcs: null, maps: [], skies: [], props: [], soldiers: [], officers: null, textures: [] };
  const st = arcs.find(a => a.path.endsWith(`${stageId}.arc`));
  for (const m of st.arc.members.filter(x => x.type === TYPES.RMD)) { const model = parseRmd(m.data); S.maps.push([m.short, model.objects.length]); if (S.textures.length < 1) S.textures.push(texturesOf(model, m.name)); }
  const ma = mission ? arcs.find(a => a.path.endsWith(mission + '.arc')) : null;
  if (ma) for (const m of ma.arc.members) if (m.type === TYPES.RMD && /sky/i.test(m.short)) S.skies.push(m.short);
  const placed = new Map();
  if (ma) for (const m of ma.arc.members.filter(x => x.type === 0x015d1b6b)) for (const p of parseTss(m.data)) {
    if (/^(null|ar|em)$/i.test(p.name) || /_LOD[1-9]$/i.test(p.name)) continue;
    if (!placed.has(p.name)) placed.set(p.name, []);
    placed.get(p.name).push(p);
  }
  let missing = 0, moving = 0, lodded = 0;
  const lmts = [];
  for (const a of arcs) for (const m of a.arc.members) if (m.type === TYPES.LMT && /^stage\\/.test(m.name)) lmts.push(m);
  for (const [name, list] of placed) {
    const r = rmdByShort.get(name);
    if (!r) { missing += list.length; continue; }
    const model = parseRmd(r.m.data);
    const mats = list.map(p => new THREE.Matrix4().compose(new THREE.Vector3(...p.pos), new THREE.Quaternion(...p.quat), new THREE.Vector3(...p.scale)));
    const lod = rmdByShort.get(name + '_LOD1');
    const anim = /-e-/.test(name) ? gimmickMotion(name, model, lmts) : null;
    if (anim) moving += list.length; else if (lod) lodded += list.length;
    S.props.push([name, r.m.name, r.path, list.length, th(Float64Array.from(mats.flatMap(m => m.elements))), anim ? [anim.lmt, anim.index, anim.motion.frames, anim.motion.tracks.length] : null, lod && !anim ? lod.m.name : null]);
    if (S.textures.length < 2) S.textures.push(texturesOf(model, r.m.name));
  }
  let noModel = 0, capped = 0, spawnsJson = null;
  const ep = mission ? `nativeWii/rom/enemy/${mission}.arc` : null;
  if (ma && ep && has(ep)) {
    const ea = arcAt(ep), spawns = missionSpawns(ma.arc), models = enemyModels(ea);
    spawnsJson = shaS(JSON.stringify(spawns.map(sp => [sp.emId, sp.num, sp.pos, +(sp.angY || 0), sp.ofs, sp.army ?? null, sp.weapon ?? null, sp.costume ?? null, sp.from, sp.ring, armyName(sp.army)])));
    S.models = [[...models.byId].map(([k, l]) => [k, l.map(v => [v.key, v.member && v.member.name, v.lod && v.lod.name])]), models.officers.map(m => m.name), [...models.weapons.keys()], [...models.motions.keys()]];
    arcs.push({ path: ep, arc: ea });
    const armies = new Set();
    for (const m of ea.members) { const k = m.type === TYPES.RMD && /model\\game\\army(\d{3})_/i.exec(m.name); if (k && +k[1] < 100) armies.add(k[1].slice(1)); }
    for (const nn of armies) { const ap = `nativeWii/rom/enemy/a${nn}.arc`; if (!has(ap)) continue; const aa = arcAt(ap); if (aa) arcs.push({ path: ap, arc: aa }); }
    const groups = new Map(), offs = [];
    let budget = touch ? 150 : 2000;
    spawns.forEach((sp, i) => {
      const mats = spawnMatrices(sp);
      if (sp.emId >= 100) { for (const m of mats) offs.push({ m, sp }); return; }
      const mem = modelFor(models, sp, i, touch);
      if (!mem) { noModel += sp.num; return; }
      const take = Math.min(mats.length, budget);
      capped += mats.length - take; budget -= take;
      if (!take) return;
      const wep = weaponFor(models, sp), key = mem.name + '|' + (wep ? wep.name : '');
      if (!groups.has(key)) groups.set(key, { mem, wep, mats: [], spawns: [] });
      const g = groups.get(key);
      for (const m of mats.slice(0, take)) { g.mats.push(m); g.spawns.push(sp); }
    });
    for (const g of groups.values()) {
      const lmt = models.motions.get(g.spawns[0].emId);
      const build = mem => {
        let model = posedModel(parseRmd(mem.data), lmt && lmt.data);
        if (g.wep) { try { model = armedModel(model, [{ name: g.wep.short, model: parseRmd(g.wep.data), rmd: g.wep.name }]); } catch (e) { /* as the studio: weapon off */ } }
        return model;
      };
      const model = build(g.mem);
      const farMem = !touch && (models.byId.get(g.spawns[0].emId) || []).map(x => x.member === g.mem && x.lod).find(Boolean);
      S.soldiers.push([g.mem.name, g.wep ? g.wep.name : null, g.mats.length, th(Float64Array.from(g.mats.flatMap(m => m.elements))), g.spawns.map(sp => sp.emId).join(','),
        farMem ? farMem.name : null, geo(model), farMem ? geo(build(farMem)) : null, model.wrapper.texPaths]);
      if (S.textures.length < 3) S.textures.push(texturesOf(model, g.mem.name));
    }
    if (offs.length) S.officers = [offs.length, th(Float64Array.from(offs.flatMap(o => o.m.elements))), offs.map(o => o.sp.emId).join(',')];
  }
  let lighting = null;
  const sdl = ma && ma.arc.members.find(m => m.type === 0x4c0db839 && /sdl\\mission$/.test(m.name));
  if (sdl) {
    try {
      const L = parseLds(sdl.data), f = (o, p) => ldsFirst(L, o, p);
      const fogObj = L.objects.find(o => /^BasaraFog/.test(o.name) && !/_g\d$/.test(o.name));
      const fp = p => fogObj && fogObj.props.get(p) && fogObj.props.get(p).keys[0] && fogObj.props.get(p).keys[0].value;
      lighting = {
        scene: (f('scr_InfiniteLight', 'mDir') && { dir: f('scr_InfiniteLight', 'mDir'), color: f('scr_InfiniteLight', 'mColor'), ambient: f('scr_AmbientLight', 'mColor') || [0.5, 0.5, 0.5] }) || null,
        obj: (f('obj_keyLight', 'mDir') && { key: { dir: f('obj_keyLight', 'mDir'), color: f('obj_keyLight', 'mColor') }, back: { dir: f('obj_backLight', 'mDir') || [0, 0, 1], color: f('obj_backLight', 'mColor') || [0, 0, 0] }, ambient: f('obj_AmbientLight', 'mColor') || [0.5, 0.5, 0.5] }) || null,
        fog: (fogObj && fp('mRevColor') && { color: fp('mRevColor'), start: fp('mRevStart') || 0, end: fp('mRevEnd') || 100000, name: fogObj.name }) || null,
      };
    } catch (e) { lighting = null; }
  }
  let start = null;
  if (ma) for (const m of ma.arc.members) if (m.type === 0x19db4587 && !start) start = parseMissionStart(m.data);
  S.arcs = arcs.map(a => a.path);
  return { ...S, missions, missing, moving, lodded, noModel, capped, spawns: spawnsJson, lighting, start };
}

// the Menu view's data: menu.js listLayouts (heads of every rom/jpn ARC) + draw() as draw commands + pick
function menuData() {
  const arcs = [];
  (function walk(d) { for (const e of lsDirFirst(d)) { const p = `${d}${e.name}`; if (e.dir) walk(p + '/'); else if (e.name.endsWith('.arc')) arcs.push(p); } })('nativeWii/rom/jpn/');
  if (existsSync(path.join(root, 'nativeWii/rom/stage/st001/m001.arc'))) arcs.push('nativeWii/rom/stage/st001/m001.arc');
  const out = [], seen = new Set();
  for (const p of arcs) {
    const d = R(p); if (d[0] !== 0 || d[1] !== 0x43) continue;
    for (const m of Arc.parse(d).members) {
      if ((m.type >>> 0) !== 0x60dd1b16 || seen.has(m.name)) continue;
      seen.add(m.name);
      out.push({ arc: p, name: m.name, group: m.name.split('\\').slice(2, -1).join('/') || 'lain' });
    }
  }
  out.sort((a, b) => a.group.localeCompare(b.group) || a.name.localeCompare(b.name));
  return out;
}
/** game.js list(): names of a folder, directories flagged, sorted with localeCompare */
function lsDirFirst(dir) {
  return readdirSync(path.join(root, dir), { withFileTypes: true }).map(e => ({ name: e.name, dir: e.isDirectory() })).sort((a, b) => a.name.localeCompare(b.name));
}

// test meshes (tools/modstudio/test_mdl0build.mjs)
function box(cx, cy, cz, sx, sy, sz) {
  const P = [], N = [], U = [], I = [];
  const faces = [[[1, 0, 0], [0, 1, 0], [0, 0, 1]], [[-1, 0, 0], [0, 1, 0], [0, 0, -1]], [[0, 1, 0], [0, 0, 1], [1, 0, 0]],
    [[0, -1, 0], [0, 0, -1], [1, 0, 0]], [[0, 0, 1], [1, 0, 0], [0, 1, 0]], [[0, 0, -1], [-1, 0, 0], [0, 1, 0]]];
  for (const [n, u, v] of faces) {
    const b = P.length / 3;
    for (const [a, c] of [[-1, -1], [1, -1], [1, 1], [-1, 1]]) {
      P.push(cx + (n[0] + a * u[0] + c * v[0]) * sx, cy + (n[1] + a * u[1] + c * v[1]) * sy, cz + (n[2] + a * u[2] + c * v[2]) * sz);
      N.push(...n); U.push((a + 1) / 2, (1 - c) / 2);
    }
    I.push(b, b + 1, b + 2, b, b + 2, b + 3);
  }
  return { pos: new Float32Array(P), nrm: new Float32Array(N), uv: new Float32Array(U), index: new Uint32Array(I) };
}
function tube(a, b, r, seg = 8, rings = 6) {
  const P = [], N = [], U = [], I = [], t = [];
  for (let i = 0; i <= rings; i++) {
    const f = i / rings, c = [0, 1, 2].map(k => a[k] + (b[k] - a[k]) * f);
    for (let s = 0; s < seg; s++) {
      const ang = 2 * Math.PI * s / seg, nx = Math.cos(ang), nz = Math.sin(ang);
      P.push(c[0] + nx * r, c[1], c[2] + nz * r); N.push(nx, 0, nz); U.push(s / seg, f); t.push(f);
    }
  }
  for (let i = 0; i < rings; i++) for (let s = 0; s < seg; s++) {
    const p = i * seg + s, q = i * seg + (s + 1) % seg;
    I.push(p, q + seg, q, p, p + seg, q + seg);
  }
  return { pos: new Float32Array(P), nrm: new Float32Array(N), uv: new Float32Array(U), index: new Uint32Array(I), t };
}
const headBone = bones => {
  const cands = bones.filter(b => /^(body|head|kubi|face)_j/i.test(b.name));
  return (cands.length ? cands : bones).reduce((m, b) => (b.bind[7] > m.bind[7] ? b : m));
};
const primJson = prims => prims.map(p => [p.node, p.mesh, p.prim, p.name, p.extras, p.material, th(p.pos), th(p.nrm), th(p.uv), th(p.col), th(p.index), p.joints, th(p.jointIdx), th(p.weights), p.parentJoint, p.ancestors]);
const GLB_DIR = path.resolve(here, '../core/src/test/resources/glb');
const { boneTable, readDraws, readMix, addMesh, cloneMaterial, colourLayer, hideObject, removeObject, objectDraws, envTexgens, vtxLayout, computeNormals } = await imp('mdl0build.js');
const { splitTargets, splitPart, splitIslands } = await imp('mdl0edit.js');
const { exportGlb, readGlb, gltfPrimitives, gltfImage, gltfUnit, decodePng, encodePng } = await imp('gltf.js');
const { mergeImport, encodeTexture, applyImport } = await imp('m3dmesh.js');
const { readModel, writeModel, ARRAYS } = await imp('mdl0doc.js');
const { readLmt, writeLmt, repairLmt } = await imp('lmtdoc.js');
const { readEfl, readEco, readMef, readEan, ecoOf, mefOf, effectEvents, checkFx, recolourEfl, setLayerColour, setMasks, groupBits, fitGroups, sizeReach, assetsFor, insertFx, dropUnused, editRec, writeMef, ownColl } = await imp('fx.js');
const { createPainter, layersOf, mainColours } = await imp('fxpaint.js');
const { initEffects, texturesOf, fxPaths } = await imp('effects.js');
const { MeshEdit, weld, geometryOf } = await imp('objmesh.js');
const { Lighten, loadSimplifier, heavyFrom, cornersOf } = await imp('m3dlight.js');
const { checkMember, checkArc, checkPicture, verifyPackage, answerOf, heavyModels, reportText } = await imp('verify.js');
const { be16, be32, put16, put32 } = await imp('bin.js');
const { openAsBlob } = await import('node:fs');
const { readPatchHeader, readTranslationPatch } = await imp('basepatch.js');
const { uvIslands, uvTris, rasterUV, dilate, colourMask, recolour } = await imp('paint.js');
const { xxh64, dolphinName, mipSampling, mipChain } = await imp('dolphin.js');
const { vcdiffEncode, vcdiffDecode } = await imp('vcdiff.js');
const { planSwap, weaponPlan } = await imp('weapons.js');
const { categoryOf, groupOf, folderOf } = await imp('texindex.js');
const { dspwInfo, readDspw, writeDspw, encodeDspw, decodeDspw, checkDspw, readStrq, patchStrq, STRQ_TYPE } = await imp('dspw.js');
const { resample, mix, loudness, loudness16, soundRange, peaks, render } = await imp('pcm.js');
const { SOUND, MUSIC_DIR, EVENT_DIR, MUSIC_TABLES, voiceDirs, nameSound, soundLine } = await imp('soundlist.js');
const { initSounds, soundBytes } = await imp('sounds.js');
const { changeRows, cloneArc } = await imp('history.js');
const { SKILL_TITLE, skillPaths, skillModels, skillName, skillMotions, follow } = await imp('skillmodels.js');
const V = SOUND + 'voice/3h001/data/3h001_001.dspw', M = SOUND + 'bgm/data/bgm_bs001_sanada.dspw', C = SOUND + 'event/data/evp000_00.dspw', ONCE = SOUND + 'bgm/data/bgm_etc005_over.dspw';
const SOUND_FILES = [V, M, C, ONCE];
const { equalBytes } = await imp('bin.js');
const CHARS = [.../const CHARS = \[([\s\S]*?)\];/.exec(readFileSync(path.join(JS, 'studio.js'), 'utf8'))[1].matchAll(/'([^']+)'/g)].map(m => m[1]);
const { buildPackage, readPackage, applyPackages, precheck, riivolutionZip, copyCandidates } = await imp('sb3umod.js');
const { MapGame } = await imp('game.js');
const { Member } = await imp('arc.js');
const { parseWrapper } = await imp('rmd.js');
const { parseXfs, xfsSchema, isXfs, xfsObjects } = await imp('xfs.js');
const { parseLds, isLds, ldsFirst } = await imp('lds.js');
const { parseMcl, isMcl, MCL_TYPE, cameraAt } = await imp('mcl.js');
const { parseLsp, LSP_TYPE, paneMatrix, paneShown } = await imp('lsp.js');
const { parseMsg, parseFnt, CAP, MSG_T, FNT_T } = await imp('captions.js');
const { listMotions, readMotion, Poser } = await imp('lmt.js');
const { motionSetLabel, motionLabel } = await imp('motions.js');
const RMD_ARCS = [...charArcs('pl008').filter(p => /_(model|wep|ev_)|_def\.arc$/.test(p)), 'nativeWii/rom/player/pl000/pl000_model.arc',
  'nativeWii/rom/player/pl020/pl020_model.arc', 'nativeWii/rom/stage/st001/st001.arc', 'nativeWii/rom/enemy/m001.arc', 'nativeWii/rom/battle.arc'];
const { parseRmd, setTexPaths } = await imp('rmd.js');
const { tevFragment, evalTev } = await imp('gx.js');
const TEX_ARCS = [
  ...charArcs('pl008').map(p => [p, 4]), ['nativeWii/rom/player/pl000/pl000_model.arc', 2],
  ['nativeWii/rom/battle.arc', 6], ['nativeWii/rom/enemy/m001.arc', 3], ['nativeWii/rom/demo/evs/evs015_018_01.arc', 3],
  ['nativeWii/rom/battleQuest.arc', 12], ['nativeWii/rom/jpn/init_wii.arc', 4],
];
const { parseTex, texRGBA, buildTex, encodeCMPR, encodeLevel, downsample, retexture, encodeMips, parsePlt, paletteImage, retextureKeep,
  retexturePalette, medianCut, recolourPalette, paletteEntry, withPaletteEntries } = await imp('tex.js');

// the character creator's cases have a file of their own
Object.assign(suites, await (await import('./maker_golden.mjs')).default({ Suite, imp, R, root, sha, shaS }));

for (const [name, fn] of Object.entries(suites)) {
  if (only.length && !only.includes(name)) continue;
  const t0 = Date.now();
  await fn();
  console.log(`  ${((Date.now() - t0) / 1000).toFixed(1)} s`);
}
