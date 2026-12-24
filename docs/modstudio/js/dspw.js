// The game's streamed sounds: DSPW (voice lines, music, cutscene tracks; Nintendo DSP-ADPCM, 4 bits a sample) and STRQ,
// the tables in the ARCs that name them. Reads, decodes and encodes; every header field is written by the rule that all
// 12,894 files of the original disc keep (tools/modstudio/check_suara.mjs rebuilds them and compares).
//
// DSPW, big endian: 00 "DSPW" · 04 1 · 08 file size · 0C 20h · 10/14 loop start / last looped sample (0/0 = no loop) ·
//   18 channels · 1C samples; then per channel a block of ceil16(60h + data): the standard DSP header (samples, nibbles,
//   rate, loop flag, nibble addresses, 8 predictor pairs, first frame byte, the decoder's state at the loop start) and
//   the frames: 8 bytes = 1 header byte (predictor << 4 | shift) + 14 samples of 4 bits.
// STRQ (rSoundStreamRequest, bytes "QRTS"): 08 number of streams · 0C number of requests · 20 offset of the streams
//   (40 bytes each): name offset, file size, samples, channels, loop start, loop end, the two loop byte offsets, rate, 0.
import { be16, be32, s16, put16, put32, cstr } from './bin.js';

export const STRQ_TYPE = 0x167dbbff;
export const FRAME = 14;
const HEAD = 0x20, CH_HEAD = 0x60;
const clamp16 = v => (v > 32767 ? 32767 : v < -32768 ? -32768 : v);
const ceil16 = n => (n + 15) & ~15;
/** nibble address of a sample (each frame of 16 nibbles starts with 2 of header) */
export const nibble = s => Math.floor(s / FRAME) * 16 + 2 + (s % FRAME);
export const nibbleCount = n => Math.floor(n / FRAME) * 16 + (n % FRAME ? (n % FRAME) + 2 : 0);
const blockSize = n => ceil16(CH_HEAD + Math.ceil(nibbleCount(n) / 2));
export const dspwSize = (samples, channels) => HEAD + channels * blockSize(samples);

export const isDspw = b => !!b && b.length >= HEAD + CH_HEAD && be32(b, 0) === 0x44535057;

/** what the first 80h bytes say: {size, samples, rate, channels, loop: {start, end}|null, seconds} or null */
export function dspwInfo(b) {
  if (!isDspw(b)) return null;
  const end = be32(b, 0x14), samples = be32(b, 0x1c), rate = be32(b, HEAD + 8);
  return { size: be32(b, 8), samples, rate, channels: be32(b, 0x18), loop: be16(b, HEAD + 12) ? { start: be32(b, 0x10), end } : null, seconds: rate ? samples / rate : 0 };
}

/** {info, channels: [{coef, data (its frames), ...the header's fields}]} · throws when the file can't be read at all */
export function readDspw(b) {
  const info = dspwInfo(b);
  if (!info) throw new Error('Bukan file suara game (DSPW).');
  if (info.channels < 1 || info.channels > 2) throw new Error(`Jumlah kanal ${info.channels} tidak dikenal game.`);
  if (!info.samples || info.samples > 0x7fffff00 || b.length < dspwSize(info.samples, info.channels)) throw new Error('File suara terpotong: isinya lebih pendek dari yang tertulis di awal file.');
  const block = blockSize(info.samples), channels = [];
  for (let c = 0; c < info.channels; c++) {
    const o = HEAD + c * block, coef = new Int32Array(16);
    for (let i = 0; i < 16; i++) coef[i] = s16(b, o + 0x1c + i * 2);
    channels.push({ at: o, samples: be32(b, o), nibbles: be32(b, o + 4), rate: be32(b, o + 8), loop: be16(b, o + 12), fmt: be16(b, o + 14),
      ls: be32(b, o + 16), le: be32(b, o + 20), ca: be32(b, o + 24), coef, gain: be16(b, o + 60), ps: be16(b, o + 62), y1: s16(b, o + 64), y2: s16(b, o + 66),
      lps: be16(b, o + 68), ly1: s16(b, o + 70), ly2: s16(b, o + 72), data: b.subarray(o + CH_HEAD, o + CH_HEAD + Math.ceil(nibbleCount(info.samples) / 2)) });
  }
  return { info, channels };
}

/** one channel of readDspw() as Int16Array */
export function decodeChannel(c, samples = c.samples) {
  const out = new Int16Array(samples), d = c.data, coef = c.coef;
  let y1 = c.y1, y2 = c.y2;
  for (let f = 0, n = 0; n < samples; f += 8) {
    const p = d[f], k = (p >> 4 & 7) * 2, s = 1 << (p & 15), a = coef[k], b = coef[k + 1];
    for (let i = 0; i < FRAME && n < samples; i++, n++) {
      const v = d[f + 1 + (i >> 1)];
      let q = i & 1 ? v & 15 : v >> 4;
      if (q > 7) q -= 16;
      const y = clamp16((q * s * 2048 + 1024 + a * y1 + b * y2) >> 11);
      y2 = y1; y1 = out[n] = y;
    }
  }
  return out;
}
export const decodeDspw = b => { const d = readDspw(b); return { ...d.info, pcm: d.channels.map(c => decodeChannel(c)) }; };

/**
 * Eight predictor pairs for a sound: the best pair of many frames (least squares), grouped into eight by splitting and
 * averaging. The pairs go into the header; each frame picks the one that fits it best.
 */
export function predictors(pcm) {
  const frames = Math.floor(pcm.length / FRAME), step = Math.max(1, Math.floor(frames / 24000)), V = [];
  for (let f = 1; f < frames; f += step) {
    let r00 = 0, r01 = 0, r11 = 0, p0 = 0, p1 = 0, e = 0;
    for (let i = f * FRAME, n = i + FRAME; i < n; i++) {
      const x = pcm[i], a = pcm[i - 1], b = pcm[i - 2];
      r00 += a * a; r01 += a * b; r11 += b * b; p0 += x * a; p1 += x * b; e += x * x;
    }
    if (e >= FRAME * 100) V.push([r00 / e, r01 / e, r11 / e, p0 / e, p1 / e]);      // near silence says nothing
  }
  const out = new Int32Array(16);
  if (!V.length) return out;
  const solve = (s, w) => {
    const g = 1e-4 * (s[0] + s[2]) + 1e-9 * w, A = s[0] + g, C = s[2] + g, det = A * C - s[1] * s[1];
    return det > 0 ? [(s[3] * C - s[4] * s[1]) / det, (s[4] * A - s[3] * s[1]) / det] : [0, 0];
  };
  const sum = [0, 0, 0, 0, 0];
  for (const s of V) for (let i = 0; i < 5; i++) sum[i] += s[i];
  let C = [solve(sum, V.length)];
  while (C.length < 8) {
    C = C.flatMap(([a, b]) => [[a * 1.02 + 0.01, b * 1.02 - 0.01], [a * 0.98 - 0.01, b * 0.98 + 0.01]]);
    for (let round = 0; round < 12; round++) {
      const S = C.map(() => [0, 0, 0, 0, 0, 0]);
      for (const s of V) {
        let best = 0, m = Infinity;
        for (let i = 0; i < C.length; i++) {
          const a = C[i][0], b = C[i][1], e = a * a * s[0] + 2 * a * b * s[1] + b * b * s[2] - 2 * (a * s[3] + b * s[4]);
          if (e < m) { m = e; best = i; }
        }
        const t = S[best];
        t[0] += s[0]; t[1] += s[1]; t[2] += s[2]; t[3] += s[3]; t[4] += s[4]; t[5]++;
      }
      C = S.map((s, i) => (s[5] ? solve(s, s[5]) : C[i]));
    }
  }
  C.flat().forEach((x, i) => { out[i] = Math.max(-16383, Math.min(16383, Math.round(x * 2048))); });
  return out;
}

const STEP = 2048;                          // frames between two yields
/** encode one channel; a generator that yields the share done (0..1) and returns {coef, data} */
export function* encodeChannel(pcm, coef = predictors(pcm)) {
  const frames = Math.ceil(pcm.length / FRAME), data = new Uint8Array(frames * 8), q = new Int8Array(FRAME), best = new Int8Array(FRAME);
  let y1 = 0, y2 = 0;
  for (let f = 0; f < frames; f++) {
    if (f && f % STEP === 0) yield f / frames;
    const at = f * FRAME, n = Math.min(FRAME, pcm.length - at);
    let m = Infinity, bk = 0, bs = 0, b1 = 0, b2 = 0;
    for (let k = 0; k < 8; k++) {
      const a = coef[k * 2], b = coef[k * 2 + 1];
      // the smallest shift that can hold this frame's error with this pair, and its neighbours
      let top = 0, p = y1, r = y2;
      for (let i = 0; i < n; i++) { const x = pcm[at + i], d = Math.abs(x - ((a * p + b * r) >> 11)); if (d > top) top = d; r = p; p = x; }
      let s0 = 0;
      while (s0 < 12 && top > 7.5 * (1 << s0)) s0++;
      for (let s = Math.max(0, s0 - 1), last = Math.min(12, s0 + 1); s <= last; s++) {
        const g = 2048 << s;
        let e = 0;
        p = y1; r = y2;
        for (let i = 0; i < FRAME; i++) {
          const w = a * p + b * r;
          let v = 0;
          if (i < n) { v = Math.round((pcm[at + i] * 2048 - w) / g); v = v > 7 ? 7 : v < -8 ? -8 : v; }
          const y = clamp16((v * g + 1024 + w) >> 11);
          if (i < n) { const d = pcm[at + i] - y; e += d * d; }
          q[i] = v; r = p; p = y;
          if (e >= m) break;
        }
        if (e < m) { m = e; bk = k; bs = s; b1 = p; b2 = r; best.set(q); }
      }
    }
    data[f * 8] = bk << 4 | bs;
    for (let i = 0; i < 7; i++) data[f * 8 + 1 + i] = (best[i * 2] & 15) << 4 | best[i * 2 + 1] & 15;
    y1 = b1; y2 = b2;
  }
  return { coef, data };
}

/** a whole file from encoded channels. loop: {start, end} (end = the last sample that is played) or null */
export function writeDspw({ samples, rate, loop = null, channels }) {
  if (loop && !(loop.start >= 0 && loop.end > loop.start && loop.end < samples)) throw new Error('Titik ulang di luar suara.');
  const block = blockSize(samples), size = HEAD + channels.length * block, b = new Uint8Array(size), bytes = Math.ceil(nibbleCount(samples) / 2);
  put32(b, 0, 0x44535057); put32(b, 4, 1); put32(b, 8, size); put32(b, 12, HEAD);
  if (loop) { put32(b, 0x10, loop.start); put32(b, 0x14, loop.end); }
  put32(b, 0x18, channels.length); put32(b, 0x1c, samples);
  channels.forEach(({ coef, data }, c) => {
    const o = HEAD + c * block;
    put32(b, o, samples); put32(b, o + 4, nibbleCount(samples)); put32(b, o + 8, rate);
    put16(b, o + 12, loop ? 1 : 0);
    put32(b, o + 16, loop ? nibble(loop.start) : 2); put32(b, o + 20, nibble(loop ? loop.end : samples - 1)); put32(b, o + 24, 2);
    for (let i = 0; i < 16; i++) put16(b, o + 0x1c + i * 2, coef[i] & 0xffff);
    put16(b, o + 62, data[0]);
    if (loop) {                                  // the decoder's state when it jumps back: that frame's header, the two samples before
      const f = Math.floor(loop.start / FRAME), before = decodeChannel({ coef, data, y1: 0, y2: 0 }, loop.start);
      put16(b, o + 68, data[f * 8]);
      put16(b, o + 70, (loop.start > 0 ? before[loop.start - 1] : 0) & 0xffff);
      put16(b, o + 72, (loop.start > 1 ? before[loop.start - 2] : 0) & 0xffff);
    }
    b.set(data.subarray(0, bytes), o + CH_HEAD);
  });
  return b;
}

/** encode sound; a generator that yields the share done and returns the file. pcm: one Int16Array per channel */
export function* encodeSteps({ pcm, rate, loop = null }) {
  const samples = pcm[0].length, channels = [];
  if (!samples) throw new Error('Suara kosong.');
  for (let c = 0; c < pcm.length; c++) {
    if (c && pcm[c].every((v, i) => v === pcm[0][i])) { channels.push(channels[0]); continue; }      // mono in both channels
    const g = encodeChannel(pcm[c]);
    let r = g.next();
    while (!r.done) { yield (c + r.value) / pcm.length; r = g.next(); }
    channels.push(r.value);
  }
  return writeDspw({ samples, rate, loop, channels });
}
export function encodeDspw(o) { const g = encodeSteps(o); let r = g.next(); while (!r.done) r = g.next(); return r.value; }

/**
 * Does the file keep the rules of the originals? Returns [{level: 'crash'|'risk', code, text}] (Indonesian, plain).
 * `crash` = the game would read outside the file or decode with a wrong state.
 */
export function checkDspw(b) {
  const out = [], bad = (code, text, level = 'crash') => out.push({ level, code, text });
  let d;
  try { d = readDspw(b); } catch (e) { bad('SUARA_RUSAK', e.message); return out; }
  const { info, channels } = d, { samples, loop } = info;
  if (info.size !== b.length || b.length !== dspwSize(samples, info.channels)) bad('SUARA_UKURAN', `ukuran file ${b.length} B tidak cocok dengan isinya (seharusnya ${dspwSize(samples, info.channels)} B)`);
  if (be32(b, 4) !== 1 || be32(b, 12) !== HEAD) bad('SUARA_KEPALA', 'awal file tidak seperti buatan game');
  if (!loop && (be32(b, 0x10) || be32(b, 0x14))) bad('SUARA_ULANG', 'awal file menyebut titik ulang, tapi suaranya tidak ditandai berulang');
  channels.forEach((c, i) => {
    const w = info.channels > 1 ? `kanal ${i + 1}: ` : '';
    if (c.samples !== samples || c.nibbles !== nibbleCount(samples)) bad('SUARA_PANJANG', w + 'panjang di awal kanal tidak cocok');
    if (c.rate !== info.rate || c.rate < 4000 || c.rate > 48000) bad('SUARA_RATE', w + `kecepatan sampel ${c.rate} Hz tidak bisa dipakai`);
    if (c.ca !== 2 || c.gain || c.fmt || c.y1 || c.y2 || c.ps !== c.data[0]) bad('SUARA_KEPALA', w + 'keterangan ADPCM tidak seperti buatan game', 'risk');
    if (!!c.loop !== !!loop) bad('SUARA_ULANG', w + 'tanda ulang berbeda antar kanal');
    else if (loop) {
      if (!(loop.end > loop.start && loop.end < samples)) { if (!i) bad('SUARA_ULANG', 'titik ulang di luar suara'); return; }
      const f = Math.floor(loop.start / FRAME), pre = decodeChannel(c, loop.start);
      if (c.ls !== nibble(loop.start) || c.le !== nibble(loop.end)) bad('SUARA_ULANG', w + 'alamat titik ulang salah');
      else if (c.lps !== c.data[f * 8] || c.ly1 !== (pre[loop.start - 1] || 0) || c.ly2 !== (pre[loop.start - 2] || 0)) bad('SUARA_SAMBUNGAN', w + 'keterangan sambungan ulang salah: terdengar bunyi "tek" saat lagu berulang', 'risk');
    } else if (c.le !== nibble(samples - 1)) bad('SUARA_PANJANG', w + 'alamat akhir suara salah');
  });
  return out;
}

// ------------------------------------------------------------------------------------------------ STRQ
const S_ROW = 40;
const loopByte = s => Math.floor(s / FRAME) * 8 + (s % FRAME >= 2 ? 8 : 0);
/** the numbers a table holds about a file: [size, samples, channels, loop start, loop end, its bytes A and B, rate] */
export function strqValues(info) {
  const l = info.loop;
  return [info.size, info.samples, info.channels, l ? l.start : 0, l ? l.end : 0, l ? loopByte(l.start) : 0, l ? loopByte(l.end) : 0, info.rate];
}
export const isStrq = b => !!b && b.length >= 0x3c && be32(b, 0) === 0x51525453 && be32(b, 4) === 0x1a;
/** the streams of a table: [{at, name ('sound\\stream\\...', no extension), values}] */
export function readStrq(b) {
  if (!isStrq(b)) throw new Error('Tabel suara tidak dikenal.');
  const n = be32(b, 8), at = be32(b, 0x20), out = [];
  if (at + n * S_ROW > b.length) throw new Error('Tabel suara terpotong.');
  for (let i = 0; i < n; i++) {
    const o = at + i * S_ROW, no = be32(b, o);
    if (no >= b.length) throw new Error('Tabel suara: nama di luar file.');
    out.push({ at: o, name: cstr(b, no), values: Array.from({ length: 8 }, (_, k) => be32(b, o + 4 + k * 4)) });
  }
  return out;
}
/** disc path <-> the name a table uses */
export const streamName = path => path.replace(/^nativeWii\//i, '').replace(/\.dspw$/i, '').replace(/\//g, '\\');
export const streamPath = name => 'nativeWii/' + name.replace(/\\/g, '/') + '.dspw';
/** the table with a stream's numbers set to those of `info`; null when it does not name the stream, the same array when nothing changes */
export function patchStrq(b, name, info) {
  const rows = readStrq(b).filter(r => r.name.toLowerCase() === name.toLowerCase()), v = strqValues(info);
  if (!rows.length) return null;
  if (rows.every(r => r.values.every((x, i) => x === v[i]))) return b;
  const out = b.slice();
  for (const r of rows) v.forEach((x, i) => put32(out, r.at + 4 + i * 4, x));
  return out;
}
