// GX material state of an MDL0 material: TEV stages (shader), TEV registers and konst colours, alpha compare, blend
// and z mode, texture coordinate generators, light channels, texture SRTs. Turned into a GLSL fragment shader for the
// viewer (tevFragment) and evaluated on the CPU for the texture sweep (evalTev).
//   ResMat v11: +0x14 u8 texgens, chans, tev stages, ind; +0x18 cull; +0x28 shader; +0x2C/0x30 layers; +0x3C display
//   lists (BP 0x61 / XF 0x10 commands); +0x1B0 TexSrt[8] (scale s,t, rotation, translation s,t); +0x3F0 ResChan[2]
//   (flags, material colour, ambient colour, colour control, alpha control). Layer +0x10: texmap id.
import { be16, be32, s32, f32 } from './bin.js';

function commands(d, p, end, regs, xf) {
  let mask = 0xFFFFFF;
  while (p < end) {
    if (d[p] === 0x61) {
      const reg = d[p + 1], val = (d[p + 2] << 16) | (d[p + 3] << 8) | d[p + 4];
      if (reg === 0xFE) mask = val;
      else {
        regs.push([reg, val, mask]);
        mask = 0xFFFFFF;
      }
      p += 5;
    } else if (d[p] === 0x10) {
      const n = be16(d, p + 1) + 1, addr = be16(d, p + 3);
      for (let k = 0; k < n; k++) xf.set(addr + k, be32(d, p + 5 + 4 * k));
      p += 5 + 4 * n;
    } else p++;
  }
}

const s11 = v => ((v & 0x7FF) << 21) >> 21;

/** -> the material's GX state, or null when the material has no shader */
export function parseGX(d, mo) {
  const size = be32(d, mo), nTev = d[mo + 0x16], nTexgen = d[mo + 0x14];
  const so = mo + s32(d, mo + 0x28);
  if (so === mo || !nTev) return null;
  const bp = [], xf = new Map();
  commands(d, mo + s32(d, mo + 0x3C), mo + size, bp, xf);
  commands(d, so + 0x20, so + be32(d, so), bp, xf);
  const R = new Map();
  const reg = [[0, 0, 0, 1], [0, 0, 0, 1], [0, 0, 0, 1], [0, 0, 0, 1]], konst = [[1, 1, 1, 1], [1, 1, 1, 1], [1, 1, 1, 1], [1, 1, 1, 1]];
  for (const [r, v, m] of bp) {
    const old = R.get(r) || 0, val = (old & ~m) | (v & m);
    R.set(r, val);
    if (r >= 0xE0 && r <= 0xE7) {
      const n = (r - 0xE0) >> 1, k = (val >> 23) & 1, t = k ? konst : reg, sc = x => (k ? (x & 0xFF) : s11(x)) / 255;
      if (!(r & 1)) { t[n][0] = sc(val); t[n][3] = sc(val >> 12); } else { t[n][2] = sc(val); t[n][1] = sc(val >> 12); }
    }
  }
  const g = k => R.get(k) || 0;
  const stages = [];
  for (let i = 0; i < nTev; i++) {
    const c = g(0xC0 + 2 * i), a = g(0xC1 + 2 * i), o = (g(0x28 + (i >> 1)) >> (12 * (i & 1))) & 0xFFF, ks = g(0xF6 + (i >> 1));
    stages.push({
      color: { d: c & 15, c: (c >> 4) & 15, b: (c >> 8) & 15, a: (c >> 12) & 15, bias: (c >> 16) & 3, sub: (c >> 18) & 1, clamp: (c >> 19) & 1, scale: (c >> 20) & 3, dest: (c >> 22) & 3 },
      alpha: { d: (a >> 4) & 7, c: (a >> 7) & 7, b: (a >> 10) & 7, a: (a >> 13) & 7, bias: (a >> 16) & 3, sub: (a >> 18) & 1, clamp: (a >> 19) & 1, scale: (a >> 20) & 3, dest: (a >> 22) & 3 },
      map: o & 7, coord: (o >> 3) & 7, tex: (o >> 6) & 1, chan: (o >> 7) & 7,
      kc: (ks >> (i & 1 ? 14 : 4)) & 31, ka: (ks >> (i & 1 ? 19 : 9)) & 31,
    });
  }
  const ac = g(0xF3), bl = g(0x41), zm = g(0x40);
  const texgens = [];
  for (let i = 0; i < nTexgen; i++) {
    const v = xf.get(0x1040 + i) || 0;
    texgens.push({ src: (v >> 7) & 31, type: (v >> 4) & 7, proj: (v >> 1) & 1 });
  }
  const chans = [0, 1].map(k => {
    const o = mo + 0x3F0 + 0x14 * k;
    const col = q => [d[q] / 255, d[q + 1] / 255, d[q + 2] / 255, d[q + 3] / 255];
    return { mat: col(o + 4), amb: col(o + 8), ctrlC: be32(d, o + 12), ctrlA: be32(d, o + 16) };
  });
  const srt = [];
  for (let k = 0; k < 8; k++) { const o = mo + 0x1B0 + 0x14 * k; srt.push([f32(d, o), f32(d, o + 4), f32(d, o + 8), f32(d, o + 12), f32(d, o + 16)]); }
  return {
    stages, reg, konst, texgens, chans, srt,
    alphaCmp: { ref0: (ac & 255) / 255, ref1: ((ac >> 8) & 255) / 255, comp0: (ac >> 16) & 7, comp1: (ac >> 19) & 7, op: (ac >> 22) & 3, set: R.has(0xF3) },
    blend: { enable: bl & 1, dst: (bl >> 5) & 7, src: (bl >> 8) & 7, sub: (bl >> 11) & 1, set: R.has(0x41) },
    zmode: { enable: zm & 1, func: (zm >> 1) & 7, update: (zm >> 4) & 1, set: R.has(0x40) },
  };
}

/**
 * The TEV stage that puts the colour texture into the output, or -1: a stage that samples a texture by its UVs (a
 * texgen from TEX0..7, not a sphere map) in its colour combiner, lit (texture x light) first. A mask is skipped: a texture whose result the next
 * stage reading it only keeps multiplied by another texture, like the _MM of the game's METAL / ALPHA materials
 * (stage 0 _MM x light, stage 1 sphere map x that, stage 2 + _BM x light: the colour is _BM, _MM shapes the shine).
 */
export function colourStage(gx) {
  if (!gx) return -1;
  const S = gx.stages, ZERO = 15, TEX = 8;
  const byUV = st => { const tg = gx.texgens[st.coord]; return st.tex && (!tg || (tg.src >= 5 && tg.src <= 12)); };   // TEX0..7
  const usesTex = c => [c.a, c.b, c.c, c.d].includes(TEX);
  const lit = c => [c.a, c.b, c.c, c.d].some(x => x === 10 || x === 11);
  const mask = i => {
    const r = 2 * S[i].color.dest;                   // the colour input of the register the stage writes (cprev 0, c0 2 ...)
    for (let j = i + 1; j < S.length; j++) {
      const c = S[j].color, f = [c.a, c.b, c.c];
      if (!f.includes(r) && c.d !== r) { if (c.dest === S[i].color.dest) return true; continue; }   // overwritten unread
      return c.d !== r && c.a === ZERO && S[j].tex && ((c.b === r && c.c === TEX) || (c.b === TEX && c.c === r));
    }
    return false;
  };
  const cand = S.map((st, i) => i).filter(i => byUV(S[i]) && usesTex(S[i].color) && !mask(i));
  const k = cand.find(i => lit(S[i].color));
  return k !== undefined ? k : cand.length ? cand[0] : -1;
}

// ------------------------------------------------------------------------------------------------ GLSL
const KC = ['1.0', '0.875', '0.75', '0.625', '0.5', '0.375', '0.25', '0.125'];
function kcol(sel) {
  if (sel < 8) return `vec3(${KC[sel]})`;
  if (sel >= 12 && sel <= 15) return `k${sel - 12}.rgb`;
  if (sel >= 16) { const c = 'rgba'[(sel - 16) >> 2]; return `vec3(k${(sel - 16) & 3}.${c})`; }
  return 'vec3(1.0)';
}
function kalpha(sel) {
  if (sel < 8) return KC[sel];
  if (sel >= 16) return `k${(sel - 16) & 3}.${'rgba'[(sel - 16) >> 2]}`;
  return '1.0';
}
const CIN = ['cprev', 'vec3(aprev)', 'c0', 'vec3(a0)', 'c1', 'vec3(a1)', 'c2', 'vec3(a2)', 'tex.rgb', 'vec3(tex.a)', 'ras.rgb', 'vec3(ras.a)', 'vec3(1.0)', 'vec3(0.5)', 'kc', 'vec3(0.0)'];
const AIN = ['aprev', 'a0', 'a1', 'a2', 'tex.a', 'ras.a', 'ka', '0.0'];
const CDEST = ['cprev', 'c0', 'c1', 'c2'], ADEST = ['aprev', 'a0', 'a1', 'a2'];
const SCALE = ['1.0', '2.0', '4.0', '0.5'], BIAS = ['0.0', '0.5', '-0.5', '0.0'];
const CMP = ['false', 'A < R', 'A == R', 'A <= R', 'A > R', 'A != R', 'A >= R', 'true'];
const f = v => (Number.isInteger(v) ? v.toFixed(1) : String(+v.toFixed(5)));
const vec4 = c => `vec4(${c.map(f).join(', ')})`;

/** GLSL body computing `vec4 tevOut` from samplers tMap0..7, texcoords coord(i), `rasColor` and the material state */
export function tevFragment(gx) {
  const L = [];
  const r = gx.reg, k = gx.konst;
  L.push(`vec3 cprev = ${vec4(r[0])}.rgb; float aprev = ${f(r[0][3])};`);
  for (let i = 1; i < 4; i++) L.push(`vec3 c${i - 1} = ${vec4(r[i])}.rgb; float a${i - 1} = ${f(r[i][3])};`);
  for (let i = 0; i < 4; i++) L.push(`vec4 k${i} = ${vec4(k[i])};`);
  L.push('vec4 tex; vec4 ras; vec3 kc; float ka;');
  gx.stages.forEach((s, i) => {
    L.push(`// stage ${i}`);
    L.push(s.tex ? `tex = texture2D(tMap${s.map}, texcoord${s.coord});` : 'tex = vec4(1.0);');
    L.push(`ras = ${s.chan === 0 ? 'ras0' : s.chan === 1 ? 'ras1' : 'vec4(0.0)'};`);
    L.push(`kc = ${kcol(s.kc)}; ka = ${kalpha(s.ka)};`);
    const c = s.color, a = s.alpha;
    const cl = (x, on) => (on ? `clamp(${x}, 0.0, 1.0)` : `clamp(${x}, -4.0, 4.0)`);
    const sat = x => `clamp(${x}, 0.0, 1.0)`;
    const cexpr = `(${CIN[c.d]} ${c.sub ? '-' : '+'} mix(${sat(CIN[c.a])}, ${sat(CIN[c.b])}, ${sat(CIN[c.c])}) + vec3(${BIAS[c.bias]})) * ${SCALE[c.scale]}`;
    const aexpr = `(${AIN[a.d]} ${a.sub ? '-' : '+'} mix(${sat(AIN[a.a])}, ${sat(AIN[a.b])}, ${sat(AIN[a.c])}) + ${BIAS[a.bias]}) * ${SCALE[a.scale]}`;
    L.push(`{ vec3 _c = ${cl(cexpr, c.clamp)}; float _a = ${cl(aexpr, a.clamp)}; ${CDEST[c.dest]} = _c; ${ADEST[a.dest]} = _a; }`);
  });
  L.push('vec4 tevOut = vec4(cprev, aprev);');
  const ac = gx.alphaCmp;
  if (ac.set && !(ac.comp0 === 7 && ac.comp1 === 7)) {
    const one = (comp, ref) => CMP[comp].replace(/A/g, 'tevOut.a').replace(/R/g, f(ref));
    const op = ['&&', '||', '!=', '=='][ac.op];
    L.push(`if (!((${one(ac.comp0, ac.ref0)}) ${op} (${one(ac.comp1, ac.ref1)}))) discard;`);
  }
  return L.join('\n  ');
}

/** CPU evaluation of the TEV for the sweep: sample(map, coord) -> [r,g,b,a], ras0 -> [r,g,b,a] */
export function evalTev(gx, sample, ras0 = [1, 1, 1, 0]) {
  const R = { cprev: gx.reg[0].slice(0, 3), aprev: gx.reg[0][3] };
  for (let i = 1; i < 4; i++) { R['c' + (i - 1)] = gx.reg[i].slice(0, 3); R['a' + (i - 1)] = gx.reg[i][3]; }
  const sat = v => Math.min(1, Math.max(0, v)), KV = [1, 0.875, 0.75, 0.625, 0.5, 0.375, 0.25, 0.125];
  for (const s of gx.stages) {
    const tex = s.tex ? sample(s.map, s.coord) : [1, 1, 1, 1], ras = s.chan === 0 ? ras0 : [0, 0, 0, 0];
    const kc = s.kc < 8 ? [KV[s.kc], KV[s.kc], KV[s.kc]] : s.kc <= 15 ? gx.konst[s.kc - 12].slice(0, 3) : Array(3).fill(gx.konst[(s.kc - 16) & 3][(s.kc - 16) >> 2]);
    const ka = s.ka < 8 ? KV[s.ka] : s.ka >= 16 ? gx.konst[(s.ka - 16) & 3][(s.ka - 16) >> 2] : 1;
    const cin = j => [R.cprev, [R.aprev, R.aprev, R.aprev], R.c0, [R.a0, R.a0, R.a0], R.c1, [R.a1, R.a1, R.a1], R.c2, [R.a2, R.a2, R.a2],
      tex.slice(0, 3), [tex[3], tex[3], tex[3]], ras.slice(0, 3), [ras[3], ras[3], ras[3]], [1, 1, 1], [0.5, 0.5, 0.5], kc, [0, 0, 0]][j];
    const ain = j => [R.aprev, R.a0, R.a1, R.a2, tex[3], ras[3], ka, 0][j];
    const c = s.color, a = s.alpha, sc = [1, 2, 4, 0.5], bi = [0, 0.5, -0.5, 0];
    const outc = [0, 1, 2].map(q => {
      const m = sat(cin(c.a)[q]) * (1 - sat(cin(c.c)[q])) + sat(cin(c.b)[q]) * sat(cin(c.c)[q]);
      const v = (cin(c.d)[q] + (c.sub ? -m : m) + bi[c.bias]) * sc[c.scale];
      return c.clamp ? sat(v) : Math.max(-4, Math.min(4, v));
    });
    const m = sat(ain(a.a)) * (1 - sat(ain(a.c))) + sat(ain(a.b)) * sat(ain(a.c));
    let va = (ain(a.d) + (a.sub ? -m : m) + bi[a.bias]) * sc[a.scale];
    va = a.clamp ? sat(va) : Math.max(-4, Math.min(4, va));
    R[['cprev', 'c0', 'c1', 'c2'][c.dest]] = outc;
    R[['aprev', 'a0', 'a1', 'a2'][a.dest]] = va;
  }
  return [...R.cprev, R.aprev];
}
