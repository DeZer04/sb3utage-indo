// Texture / material sweep over every model the Mod Studio can show (nothing written):
//   node tools/modstudio/test_textures.mjs <files root> [--lib DIR] [--verbose]
// For all 30 characters: model, model_2p, wepNN(_2p), def (default weapons), ev_face/ev_hand(_2p). Per RMD:
//   unresolved     a material layer's texture has no TEX member (RMD path table -> this ARC, else the character's ARCs)
//   tex0-name      the TEX0 inside is named differently from the layer (NW4R binds by that name)
//   format         a texture the decoder can't read (palette formats need their PLT)
//   no-tev         a material without a readable TEV setup (drawn by the fallback approximation)
//   unbound        a TEV stage samples a texmap no layer provides (the stage would read white)
//   texgen         a texture coordinate source the viewer doesn't generate (only UV0 and the normal: sphere map)
//   black          the material's TEV gives (near) black with front light and the mean texel colours of its UVs
//   discard        the alpha test throws the material away at its mean alpha
//   winding        the triangles face away from their vertex normals (culling would show the inside)
// --lib: the studio's js/ folder to test (default docs/modstudio/js), e.g. an older checkout for before/after numbers.
import { readFileSync, readdirSync } from 'node:fs';
import path from 'node:path';
import { pathToFileURL, fileURLToPath } from 'node:url';

const args = process.argv.slice(2), opt = k => { const i = args.indexOf(k); return i >= 0 ? args[i + 1] : null; };
const root = args[0], verbose = args.includes('--verbose');
const lib = path.resolve(opt('--lib') || path.join(path.dirname(fileURLToPath(import.meta.url)), '..', '..', 'docs', 'modstudio', 'js'));
const imp = f => import(pathToFileURL(path.join(lib, f)).href);
const { Arc, TYPES } = await imp('arc.js');
const { parseRmd } = await imp('rmd.js');
const { parseTex, decodeLevel, FMT_NAME } = await imp('tex.js');
let evalTev = null, weaponPlan = null;
try { ({ weaponPlan } = await imp('weapons.js')); } catch { /* older studio */ }
try { ({ evalTev } = await imp('gx.js')); } catch { /* an older studio without gx.js */ }

const pdir = path.join(root, 'nativeWii', 'rom', 'player');
const short = n => n.split('\\').pop();
const KINDS = ['unresolved', 'tex0-name', 'format', 'no-tev', 'unbound', 'texgen', 'black', 'discard', 'winding', 'empty', 'motion', 'weapon'];
const INFO = ['texgen-pos', 'dark', 'cutout', 'weapon-rig'];          // explained, not failures
const total = Object.fromEntries(KINDS.map(k => [k, 0])), perChar = {};
let nRmd = 0, nMat = 0, nTex = 0;

function meanTexel(img, w, h, geo) {
  if (!geo.uv) return [0.5, 0.5, 0.5, 1];
  const s = [0, 0, 0, 0];
  let n = 0;
  for (let i = 0; i < geo.uv.length; i += 2) {
    const x = Math.min(w - 1, Math.floor((((geo.uv[i] % 1) + 1) % 1) * w)), y = Math.min(h - 1, Math.floor((((geo.uv[i + 1] % 1) + 1) % 1) * h));
    const p = (y * w + x) * 4;
    for (let k = 0; k < 4; k++) s[k] += img[p + k];
    n++;
  }
  return s.map(v => v / n / 255);
}
function meanAll(img) { const s = [0, 0, 0, 0]; for (let i = 0; i < img.length; i += 4) for (let k = 0; k < 4; k++) s[k] += img[i + k]; return s.map(v => v / (img.length / 4) / 255); }

for (const pl of readdirSync(pdir).sort()) {
  const dir = path.join(pdir, pl);
  const files = readdirSync(dir).filter(f => /_(model|wep|ev_)|_def\.arc$/.test(f)).sort();
  const arcs = {};
  const getArc = f => arcs[f] || (arcs[f] = Arc.parse(new Uint8Array(readFileSync(path.join(dir, f)))));
  const all = readdirSync(dir).filter(f => f.endsWith('.arc'));
  const pc = perChar[pl] = Object.fromEntries(KINDS.map(k => [k, 0]));
  const note = (kind, what) => { pc[kind] = (pc[kind] || 0) + 1; total[kind] = (total[kind] || 0) + 1; if (verbose) console.log(`  ${kind.padEnd(10)} ${pl} ${what}`); };
  const texCache = new Map();
  for (const f of files) {
    const arc = getArc(f);
    for (const m of arc.members.filter(x => x.type === TYPES.RMD)) {
      nRmd++;
      const r = parseRmd(m.data), where = `${f} ${m.short}`;
      // a rig the studio plays body motions on must have the body's root joint (the close-up face/hand rigs don't:
      // a battle motion would throw them out of view)
      const hasRoot = r.wrapper.records.some(x => x.joint === 0 && x.parent === 0xFF);
      if (/_ev_/.test(f) && hasRoot) note('motion', `${where}: close-up rig with a root joint`);
      if (!r.objects.some(o => o.tris > 0)) note('empty', `${where}: no triangles`);
      // winding: counter-clockwise faces should agree with the vertex normals
      let agree = 0, oppose = 0;
      for (const o of r.objects) {
        const g = o.geometry, P = g.pos, N = g.nrm;
        if (!N) continue;
        for (let t = 0; t < g.index.length; t += 3) {
          const [i, j, k] = [g.index[t], g.index[t + 1], g.index[t + 2]];
          const ux = P[j * 3] - P[i * 3], uy = P[j * 3 + 1] - P[i * 3 + 1], uz = P[j * 3 + 2] - P[i * 3 + 2];
          const vx = P[k * 3] - P[i * 3], vy = P[k * 3 + 1] - P[i * 3 + 1], vz = P[k * 3 + 2] - P[i * 3 + 2];
          const dot = (uy * vz - uz * vy) * (N[i * 3] + N[j * 3] + N[k * 3]) + (uz * vx - ux * vz) * (N[i * 3 + 1] + N[j * 3 + 1] + N[k * 3 + 1]) + (ux * vy - uy * vx) * (N[i * 3 + 2] + N[j * 3 + 2] + N[k * 3 + 2]);
          if (dot > 0) agree++; else if (dot < 0) oppose++;
        }
      }
      if (oppose > agree) note('winding', `${where}: ${oppose} of ${agree + oppose} triangles face away from their normals`);
      // textures by name
      const texOf = new Map();
      for (const nm of new Set(r.materials.flatMap(x => x.layers.map(l => l.tex)))) {
        nTex++;
        const full = r.wrapper.texPaths.find(p => short(p) === nm) || m.name.slice(0, m.name.lastIndexOf('\\') + 1) + nm;
        let tm = arc.get(full, TYPES.TEX);
        if (!tm) for (const g of all) { const a2 = getArc(g); if ((tm = a2.get(full, TYPES.TEX))) break; }
        if (!tm) { note('unresolved', `${where}: ${full}`); continue; }
        let info = texCache.get(full);
        if (!info) {
          try {
            const t = parseTex(tm.data), L = t.levels[0];
            info = { t, img: decodeLevel(tm.data, t.fmt, L.w, L.h, L.off), w: L.w, h: L.h };
            if ([8, 9, 10].includes(t.fmt)) note('format', `${where}: ${nm} is ${FMT_NAME[t.fmt]} (palette)`);
          } catch (e) { note('format', `${where}: ${nm}: ${e.message}`); info = null; }
          texCache.set(full, info);
        }
        if (info && info.t.name !== nm) note('tex0-name', `${where}: layer ${nm}, TEX0 ${info.t.name}`);
        if (info) texOf.set(nm, info);
      }
      // materials as drawn
      for (const dr of r.draws) {
        const mat = r.materials.find(x => x.index === dr.mat), o = r.objects.find(x => x.index === dr.obj);
        if (!mat || !o) continue;
        nMat++;
        const mw = `${where} ${mat.name}/${o.name}`;
        if (!mat.gx || !evalTev) { note('no-tev', mw); continue; }
        const gx = mat.gx;
        for (const s of gx.stages) {
          if (!s.tex) continue;
          if (!mat.layers.some(L => L.map === s.map)) note('unbound', `${mw}: stage samples texmap ${s.map}, layers ${mat.layers.map(L => L.tex + '@' + L.map).join(' ')}`);
          const src = (gx.texgens[s.coord] || { src: 5 }).src;
          if (src === 0) note('texgen-pos', `${mw}: texcoord ${s.coord} from the position (approximated)`);
          else if (![1, 3, 4, 5, 6].includes(src)) note('texgen', `${mw}: texcoord ${s.coord} from source ${src}`);
        }
        // evaluate the TEV at up to 256 vertices: their UV texels, vertex colour and the light channel as the viewer
        // lights it (ambient register + a front light of 0.5), so cut-outs and vertex alpha count per sample
        const g = o.geometry, nv = g.pos.length / 3, step = Math.max(1, Math.floor(nv / 256));
        const ch = gx.chans[0];
        let pass = 0, n = 0, lum = 0, rawLum = 0, rawAlphaOk = 0, vcLum = 0;
        const texel = (info, v, uv) => {
          const x = Math.min(info.w - 1, Math.floor((((uv[v * 2] % 1) + 1) % 1) * info.w));
          const y = Math.min(info.h - 1, Math.floor((((uv[v * 2 + 1] % 1) + 1) % 1) * info.h));
          const q = (y * info.w + x) * 4;
          return [info.img[q] / 255, info.img[q + 1] / 255, info.img[q + 2] / 255, info.img[q + 3] / 255];
        };
        for (let v = 0; v < nv; v += step) {
          const vc = g.col ? Array.from(g.col.slice(v * 4, v * 4 + 4)) : [1, 1, 1, 1];
          vcLum += ch.ctrlC & 1 ? 0.299 * vc[0] + 0.587 * vc[1] + 0.114 * vc[2] : 1;
          const matC = ch.mat.slice(), ambC = ch.amb.slice();
          if (ch.ctrlC & 1) matC.splice(0, 3, ...vc.slice(0, 3));
          if (ch.ctrlA & 1) matC[3] = vc[3];
          if (ch.ctrlC & 64) ambC.splice(0, 3, ...vc.slice(0, 3));
          if (ch.ctrlA & 64) ambC[3] = vc[3];
          const lit = (x, l) => Math.min(1, x + l);
          const ras = [0, 1, 2].map(k => (ch.ctrlC & 2 ? lit(ambC[k], 0.5) * matC[k] : matC[k]));
          ras.push(ch.ctrlA & 2 ? lit(ambC[3], 0) * matC[3] : matC[3]);
          let first = null, alphaOk = false;
          const sample = (map, coord) => {
            const Lr = mat.layers.find(x => x.map === map), info = Lr && texOf.get(Lr.tex);
            if (!info) return [1, 1, 1, 1];
            const src = (gx.texgens[coord] || { src: 5 }).src;
            const uv = src === 6 ? g.uv1 || g.uv : g.uv;
            const t = (src === 5 || src === 6) && uv ? texel(info, v, uv) : meanAll(info.img);
            const tl = 0.299 * t[0] + 0.587 * t[1] + 0.114 * t[2];
            if (!first || tl < 0.299 * first[0] + 0.587 * first[1] + 0.114 * first[2]) first = t;   // the darkest texture
            if (t[3] >= 0.5) alphaOk = true;
            return t;
          };
          const out = evalTev(gx, sample, ras);
          if (first) rawLum += 0.299 * first[0] + 0.587 * first[1] + 0.114 * first[2];
          // the same with the most light the alpha channel can give and opaque vertices: a part hidden even then is
          // hidden by its own data (texture / vertex alpha), as in the game
          const best = evalTev(gx, sample, [ras[0], ras[1], ras[2], 1]);
          const acb = gx.alphaCmp, cmpb = (c, a, ref) => [false, a < ref, a === ref, a <= ref, a > ref, a !== ref, a >= ref, true][c];
          const okb = !acb.set || (acb.comp0 === 7 && acb.comp1 === 7) ||
            [(x, y) => x && y, (x, y) => x || y, (x, y) => x !== y, (x, y) => x === y][acb.op](cmpb(acb.comp0, best[3], acb.ref0), cmpb(acb.comp1, best[3], acb.ref1));
          if (okb) rawAlphaOk++;
          n++;
          const ac = gx.alphaCmp;
          let ok = true;
          if (ac.set && !(ac.comp0 === 7 && ac.comp1 === 7)) {
            const cmp = (c, a, ref) => [false, a < ref, a === ref, a <= ref, a > ref, a !== ref, a >= ref, true][c];
            const p0 = cmp(ac.comp0, out[3], ac.ref0), p1 = cmp(ac.comp1, out[3], ac.ref1);
            ok = [p0 && p1, p0 || p1, p0 !== p1, p0 === p1][ac.op];
          }
          if (ok) { pass++; lum += 0.299 * out[0] + 0.587 * out[1] + 0.114 * out[2]; }
        }
        // dark or hidden by the material's own data (as in the game) is not a failure: a dark texture stays dark, a
        // part whose textures are transparent at all its UVs is a cut-out the game doesn't show either
        if (n && pass / n < 0.02) {
          if (rawAlphaOk / n < 0.02) note('cutout', `${mw}: transparent in its own textures at all ${n} sampled vertices`);
          else note('discard', `${mw}: the alpha test passes at ${pass} of ${n} sampled vertices`);
        } else if (pass && lum / pass < 0.03 && !gx.blend.enable) {
          if (vcLum / n < 0.15) note('dark', `${mw}: dark vertex colours (${(vcLum / n).toFixed(3)}), output ${(lum / pass).toFixed(3)}`);
          else if (rawLum / n < 0.08) note('dark', `${mw}: dark texture (${(rawLum / n).toFixed(3)}), output ${(lum / pass).toFixed(3)}`);
          else note('black', `${mw}: mean TEV output brightness ${(lum / pass).toFixed(3)} from texels ${(rawLum / n).toFixed(3)}`);
        }
      }
    }
  }
  // weapons in hand: set 0 of each costume on its body
  if (weaponPlan) for (const [bodyF, c2] of [[pl + '_model.arc', ''], [pl + '_model_2p.arc', '_2p']]) {
    const bodyA = all.includes(bodyF) ? getArc(bodyF) : null;
    const bm = bodyA && bodyA.members.find(x => x.type === TYPES.RMD && /^pl\d{3}(_2p)?$/.test(x.short));
    if (!bm) continue;
    const isWep = x => x.type === TYPES.RMD && /^wp/i.test(x.short);
    // set 0, or (single-costume characters) the weapons kept in the model ARC itself, as the studio offers them
    let wf = `${pl}_wep00${c2}.arc`;
    if (!all.includes(wf) || !getArc(wf).members.some(isWep)) wf = bodyF;
    const body = parseRmd(bm.data);
    const wj = body.bones.filter(b => /^wep_j\d+$/i.test(b.name)).length;
    const models = getArc(wf).members.filter(isWep).map(x => ({ name: x.short, model: parseRmd(x.data), rmd: x.name }));
    const { plan, skipped } = weaponPlan(body, models);
    for (const p of plan) if (p.attach >= 0 && !(p.attach < body.bones.length)) note('weapon', `${wf} ${p.name}: attach bone out of range`);
    const attached = new Set(plan.map(p => p.name));
    for (const x of skipped) {
      if (/rig sendiri/.test(x.why)) note('weapon-rig', `${wf} ${x.name}: own rig (${x.model.wrapper.joints} joints), not attached`);
      else note('weapon', `${wf} ${x.name}: ${x.why} (body weapon joints ${wj})`);
    }
    if (!attached.size && !skipped.length) note('weapon', `${wf}: no weapon models`);
    if (verbose) console.log(`  weapons   ${pl} ${wf}: ${plan.map(p => p.name + '>' + p.where).join(' ')}`);
  }
  const bad = KINDS.filter(k => pc[k]).map(k => `${k} ${pc[k]}`).join(', ');
  const info = INFO.filter(k => pc[k]).map(k => `${k} ${pc[k]}`).join(', ');
  console.log(`${pl}: ${bad || 'OK'}${info ? ' (explained: ' + info + ')' : ''}`);
}
console.log(`\n${nRmd} RMDs, ${nMat} drawn materials, ${nTex} texture slots`);
console.log('failures: ' + KINDS.map(k => `${k} ${total[k] || 0}`).join(', '));
console.log('explained: ' + INFO.map(k => `${k} ${total[k] || 0}`).join(', ') + ' (texgen-pos: drawn with an approximate planar mapping; dark: the texture itself is dark there; cutout: transparent in its own textures, hidden in the game too; weapon-rig: a weapon with its own animated rig, shown on its own, not in the hand)');
