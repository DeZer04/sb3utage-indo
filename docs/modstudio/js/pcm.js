// Sound editing on plain samples (no Web Audio, so it runs in the worker and in Node): resampling, channel mixing,
// loudness, trimming, volume with a limiter, the fixed length of voice lines, and the loop of a song.
// Source samples are Float32Array channels (-1..1); what goes to the encoder is Int16Array.

const db = x => 20 * Math.log10(Math.max(x, 1e-6));
export const CEILING = 0.97;                 // -0.26 dB: ADPCM may overshoot a little
export const LOOP_TAIL = 2048;               // samples kept after the loop end (the originals never end right on it)

/** windowed-sinc resampling of one channel (Kaiser window, 24 zero crossings a side) */
export function resample(x, from, to) {
  if (from === to) return x;
  const n = Math.max(1, Math.round(x.length * to / from)), out = new Float32Array(n), cut = Math.min(1, to / from) * 0.97, Z = 24, half = Z / cut;
  const RES = 512, I0 = v => { let s = 1, t = 1; for (let k = 1; k < 30; k++) { t *= (v / (2 * k)) ** 2; s += t; } return s; }, beta = 8.6;
  const T = new Float32Array(Z * RES + 2);
  for (let i = 0; i < T.length; i++) {
    const t = i / RES, w = t >= Z ? 0 : I0(beta * Math.sqrt(1 - (t / Z) ** 2)) / I0(beta);
    T[i] = (i ? Math.sin(Math.PI * t) / (Math.PI * t) : 1) * w;
  }
  for (let i = 0; i < n; i++) {
    const c = i * from / to, a = Math.max(0, Math.ceil(c - half)), b = Math.min(x.length - 1, Math.floor(c + half));
    let s = 0;
    for (let k = a; k <= b; k++) { const p = Math.abs(k - c) * cut * RES, j = p | 0; s += x[k] * (T[j] + (T[j + 1] - T[j]) * (p - j)); }
    out[i] = s * cut;
  }
  return out;
}

/** source channels to 1 or 2 channels */
export function mix(ch, want) {
  if (ch.length === want) return ch;
  const n = ch[0].length;
  if (ch.length === 1) return [ch[0], ch[0]];
  let [L, R] = ch;
  if (ch.length > 2) {                       // surround: the other channels at half volume into both sides (not the bass one)
    const more = ch.filter((_, c) => c > 1 && !(c === 3 && ch.length > 5)), add = x => { const o = Float32Array.from(x); for (const m of more) for (let i = 0; i < n; i++) o[i] += m[i] / 2; return o; };
    L = add(L); R = add(R);
  }
  if (want === 2) return [L, R];
  const m = new Float32Array(n);
  for (let i = 0; i < n; i++) m[i] = (L[i] + R[i]) / 2;
  return [m];
}

/** {peak, loud} in dB. loud = the level of the parts that sound (50 ms blocks, quiet ones left out) */
export function loudness(ch, rate, from = 0, to = ch[0].length, scale = 1) {
  const B = Math.max(1, Math.round(rate / 20)), E = [];
  let peak = 0;
  for (let a = from; a < to; a += B) {
    const b = Math.min(to, a + B);
    let e = 0;
    for (const x of ch) for (let i = a; i < b; i++) { const v = x[i], w = v < 0 ? -v : v; e += v * v; if (w > peak) peak = w; }
    E.push(e / ((b - a) * ch.length));
  }
  const top = Math.max(0, ...chunkMax(E)), on = E.filter(e => e > top / 1000);              // within 30 dB of the loudest block
  const mean = on.length && top > 0 ? on.reduce((s, e) => s + e, 0) / on.length : 0;
  return { peak: db(peak * scale), loud: db(Math.sqrt(mean) * scale) };
}
const chunkMax = a => { const out = []; for (let i = 0; i < a.length; i += 4096) out.push(Math.max(...a.slice(i, i + 4096))); return out; };
export const loudness16 = (pcm, rate) => loudness(pcm, rate, 0, pcm[0].length, 1 / 32768);

/** where the sound starts and ends (quiet = 40 dB below its peak), with a little air around it */
export function soundRange(ch, rate) {
  const n = ch[0].length;
  let peak = 0;
  for (const x of ch) for (let i = 0; i < n; i++) { const v = Math.abs(x[i]); if (v > peak) peak = v; }
  const t = Math.max(peak / 100, 0.002), loud = i => ch.some(x => Math.abs(x[i]) > t);
  let a = 0, b = n - 1;
  while (a < n && !loud(a)) a++;
  if (a === n) return { start: 0, end: n };
  while (b > a && !loud(b)) b--;
  return { start: Math.max(0, a - Math.round(rate * 0.03)), end: Math.min(n, b + 1 + Math.round(rate * 0.08)) };
}

/** highest and lowest value per column, for the drawing: Float32Array [lo, hi, lo, hi, ...] */
export function peaks(ch, cols = 600) {
  const n = ch[0].length, out = new Float32Array(cols * 2);
  for (let c = 0; c < cols; c++) {
    const a = Math.floor(c * n / cols), b = Math.max(a + 1, Math.floor((c + 1) * n / cols));
    let lo = 1, hi = -1;
    for (const x of ch) for (let i = a; i < b && i < n; i++) { const v = x[i]; if (v < lo) lo = v; if (v > hi) hi = v; }
    out[c * 2] = lo > hi ? 0 : lo; out[c * 2 + 1] = lo > hi ? 0 : hi;
  }
  return out;
}

/**
 * The volume of every sample when `gain` would go over the ceiling: turned down smoothly a few ms before a peak and
 * back up after it. Both channels move together; `loop` keeps the volume equal on both sides of the jump.
 * Returns {g: Float32Array, most: the largest cut in dB} or null when nothing goes over.
 */
function limiter(ch, gain, rate, loop) {
  const n = ch[0].length, W = Math.max(8, Math.round(rate * 0.006));
  let over = false;
  const need = new Float32Array(n).fill(1);
  for (const x of ch) for (let i = 0; i < n; i++) { const v = Math.abs(x[i] * gain); if (v > CEILING) { over = true; const r = CEILING / v; if (r < need[i]) need[i] = r; } }
  if (!over) return null;
  const rel = 1 - Math.exp(-1 / (rate * 0.08));
  // the least over the window ahead (monotone queue), then back up slowly, then a box average of the same width
  const hold = new Float32Array(n + W), q = new Int32Array(n + W);
  let h = 0, t = 0;
  for (let i = 0; i < n + W; i++) {
    const v = i < n ? need[i] : 1;
    while (t > h && (q[t - 1] < n ? need[q[t - 1]] : 1) >= v) t--;
    q[t++] = i;
    while (q[h] < i - W) h++;
    hold[i] = q[h] < n ? need[q[h]] : 1;                    // least of need[i-W .. i]
  }
  // hold[i + W] is the least of need[i .. i + W]
  const env = new Float32Array(n);
  let e = 1;
  for (let i = 0; i < n; i++) { const v = hold[i + W]; e = v < e ? v : e + (v - e) * rel; if (e > v) e = v; env[i] = e; }
  const g = new Float32Array(n);
  let s = 0;
  for (let i = 0; i < n; i++) { s += env[i]; if (i >= W) s -= env[i - W]; g[i] = Math.min(s / Math.min(i + 1, W), need[i]); }
  if (loop) {                                               // meet at the same volume on both sides of the jump
    const a = loop.start, b = loop.end + 1, R = Math.min(Math.round(rate * 0.05), b - a >> 1), m = Math.min(g[Math.max(0, a - 1)], g[a], g[b - 1]);
    for (let k = 0; k < R; k++) { const w = k / R, top = m + (1 - m) * w; g[b - 1 - k] = Math.min(g[b - 1 - k], top); if (a + k < b) g[a + k] = Math.min(g[a + k], top); if (a - 1 - k >= 0) g[a - 1 - k] = Math.min(g[a - 1 - k], top); }
  }
  let least = 1;
  for (let i = 0; i < n; i++) if (g[i] < least) least = g[i];
  return { g, most: -db(least) };
}

/**
 * The finished sound from a source. p:
 *   start, end   the part that is used, in samples of the source (end not included)
 *   gain (dB), limit (unless false: never over the ceiling)
 *   length       samples of the result (silence is added, or the end is cut with a short fade); null = as long as the part
 *   loopFrom     the source sample a song jumps back to at the end of the part; null = no loop
 *   loop         instead: fixed loop points {start, end} in the result (a file that must keep the original's)
 *   smooth       blend the seam of the loop
 * Returns {pcm: [Int16Array], loop: {start, end}|null, info: {samples, seconds, cut, padded, limited (dB), clipped, peak, loud}}
 */
export function render(src, rate, p) {
  const n0 = src[0].length, start = Math.max(0, Math.min(n0 - 1, Math.round(p.start || 0))), end = Math.max(start + 1, Math.min(n0, Math.round(p.end ?? n0)));
  const len = end - start, gain = 10 ** ((p.gain || 0) / 20), ms = t => Math.round(rate * t / 1000);
  let loop = p.loop || null;
  if (!loop && Number.isFinite(p.loopFrom) && len > 2) loop = { start: Math.max(0, Math.min(len - 2, Math.round(p.loopFrom) - start)), end: len - 1 };
  const L = p.length || (loop ? len + LOOP_TAIL : len), body = Math.min(len, L);
  const info = { cut: p.length ? len - body : 0, padded: p.length ? L - body : 0, limited: 0, clipped: 0 };
  const same = src.length > 1 && src[0] === src[1], fade = (x, a, n, up) => { for (let k = 0; k < n; k++) x[a + k] *= up ? (k + 1) / (n + 1) : (n - k) / (n + 1); };
  const ch = (same ? src.slice(0, 1) : src).map(x => {
    const o = new Float32Array(L);
    o.set(x.subarray(start, start + body));
    if (start > 0) fade(o, 0, Math.min(ms(4), body >> 2), true);
    const f = Math.min(info.cut ? ms(40) : end < n0 || info.padded ? ms(8) : 0, body >> 1);
    if (!loop || loop.end > body) fade(o, body - f, f, false);
    if (loop) {
      const at = loop.end + 1, F = p.smooth ? Math.min(ms(40), loop.start, (at - loop.start) >> 1) : 0;
      // the last moment turns into what comes right before the loop start, so the jump lands in the same sound
      if (F > 32) for (let k = 0; k < F; k++) { const w = (k + 1) / F * Math.PI / 2; o[at - F + k] = o[at - F + k] * Math.cos(w) + o[loop.start - F + k] * Math.sin(w); }
      else if (p.smooth) { const k = Math.min(ms(10), (at - loop.start) >> 1); fade(o, at - k, k, false); }
      // after the loop end the song goes on as it does after the jump: never heard, but nothing is cut off there
      for (let i = at; i < L; i++) o[i] = o[loop.start + (i - at) % (at - loop.start)];
    }
    return o;
  });
  const lim = p.limit === false ? null : limiter(ch, gain, rate, loop);
  if (lim) info.limited = lim.most;
  const pcm = ch.map(x => {
    const o = new Int16Array(L);
    for (let i = 0; i < L; i++) {
      const v = Math.round(x[i] * gain * (lim ? lim.g[i] : 1) * 32768);
      if (v > 32767 || v < -32768) info.clipped++;
      o[i] = v > 32767 ? 32767 : v < -32768 ? -32768 : v;
    }
    return o;
  });
  if (same) pcm.push(pcm[0]);
  Object.assign(info, { samples: L, seconds: L / rate }, loudness16(pcm, rate));
  return { pcm, loop, info };
}
