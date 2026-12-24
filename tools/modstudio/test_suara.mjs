// The sound code on generated sounds (no game files needed):
//   node tools/modstudio/test_suara.mjs
import { encodeDspw, encodeSteps, decodeDspw, readDspw, dspwInfo, dspwSize, checkDspw, nibble, readStrq, patchStrq, strqValues, streamName, streamPath } from '../../docs/modstudio/js/dspw.js';
import { resample, mix, loudness, soundRange, render, peaks, CEILING, LOOP_TAIL } from '../../docs/modstudio/js/pcm.js';
import { be16, be32, s16, put32, equalBytes } from '../../docs/modstudio/js/bin.js';

let bad = 0, n = 0;
const ok = (c, t, more = '') => { n++; if (!c) bad++; console.log(`${c ? 'ok   ' : 'FAIL '}${t}${more !== '' ? '  ' + more : ''}`); };
const throws = f => { try { f(); return false; } catch { return true; } };
const i16 = x => Int16Array.from(x, v => Math.max(-32768, Math.min(32767, Math.round(v * 32767))));
const gen = (n, f) => Float32Array.from({ length: n }, (_, i) => f(i));
let seed = 7; const rnd = () => (seed = (seed * 16807) % 2147483647) / 2147483647 * 2 - 1;
const sine = (n, hz, rate, a = 0.5) => gen(n, i => a * Math.sin(2 * Math.PI * hz * i / rate));
const snr = (a, b) => { let s = 0, e = 0; for (let i = 0; i < a.length; i++) { s += a[i] * a[i]; e += (a[i] - b[i]) ** 2; } return 10 * Math.log10(s / Math.max(e, 1e-9)); };

// ------------------------------------------------------------------ encode / decode
{
  const R = 28000, N = 30011;
  const sounds = {
    'sine 440': [sine(N, 440, R), 40], 'sweep 50-12000': [gen(N, i => 0.6 * Math.sin(2 * Math.PI * (50 * i / R + 11950 * i * i / (2 * R * N)))), 20],
    'speech-like': [gen(N, i => { const t = i / R, e = Math.max(0, Math.sin(2 * Math.PI * 3 * t)); return e * (0.3 * Math.sin(2 * Math.PI * 140 * t) + 0.2 * Math.sin(2 * Math.PI * 720 * t) + 0.1 * Math.sin(2 * Math.PI * 1900 * t) + 0.02 * rnd()); }), 28],
    'white noise': [gen(N, () => 0.4 * rnd()), 17], 'full scale square': [gen(N, i => (Math.floor(i / 50) % 2 ? 1 : -1)), 15],
  };
  for (const [name, [x, want]] of Object.entries(sounds)) {
    const pcm = i16(x), b = encodeDspw({ pcm: [pcm], rate: R }), d = decodeDspw(b), q = snr(pcm, d.pcm[0]);
    ok(q > want && !checkDspw(b).length && d.rate === R && d.samples === N && b.length === dspwSize(N, 1), `mono, ${name}`, q.toFixed(1) + ' dB');
  }
  const silent = encodeDspw({ pcm: [new Int16Array(5000)], rate: R });
  ok(decodeDspw(silent).pcm[0].every(v => v === 0) && !checkDspw(silent).length, 'silence stays silence');
  const L = i16(sine(N, 300, 32000)), Rr = i16(sine(N, 1200, 32000, 0.2)), st = decodeDspw(encodeDspw({ pcm: [L, Rr], rate: 32000 }));
  ok(st.channels === 2 && snr(L, st.pcm[0]) > 38 && snr(Rr, st.pcm[1]) > 30, 'stereo keeps its sides');
  // every remainder of the last frame
  let good = true;
  for (let k = 1; k <= 60; k++) { const x = i16(sine(k, 900, R)), b = encodeDspw({ pcm: [x], rate: R }); if (checkDspw(b).length || decodeDspw(b).pcm[0].length !== k || b.length % 16) good = false; }
  ok(good, '1 to 60 samples: sizes, addresses and end right');
  const g = encodeSteps({ pcm: [i16(gen(200000, () => 0.3 * rnd()))], rate: R }); let r = g.next(), last = 0, up = true, steps = 0;
  while (!r.done) { if (!(r.value >= last && r.value <= 1)) up = false; last = r.value; steps++; r = g.next(); }
  ok(up && steps > 3, 'progress goes up while encoding', steps + ' steps');
}

// ------------------------------------------------------------------ header and loop
{
  const R = 32000, N = 40000;
  const x = [i16(sine(N, 220, R)), i16(sine(N, 330, R))];
  let good = true, seam = true;
  for (const start of [0, 1, 2, 13, 14, 15, 27, 28, 9999, 20000]) for (const end of [N - 1, N - 2049, 30001]) {
    const b = encodeDspw({ pcm: x, rate: R, loop: { start, end } }), d = readDspw(b);
    if (checkDspw(b).length || be32(b, 0x10) !== start || be32(b, 0x14) !== end) good = false;
    d.channels.forEach(c => {
      const pcm = decodeDspw(b).pcm[d.channels.indexOf(c)], f = Math.floor(start / 14);
      if (c.ls !== nibble(start) || c.le !== nibble(end) || c.lps !== c.data[f * 8] || c.ly1 !== (pcm[start - 1] || 0) || c.ly2 !== (pcm[start - 2] || 0)) good = false;
      // play on from the loop start with the state of the header, as the console does: the same samples again
      let y1 = c.ly1, y2 = c.ly2, p = c.lps;
      for (let s = start; s < start + 400 && s < N; s++) {
        if (s % 14 === 0) p = c.data[Math.floor(s / 14) * 8];
        const v = c.data[Math.floor(s / 14) * 8 + 1 + ((s % 14) >> 1)]; let q = s % 14 & 1 ? v & 15 : v >> 4; if (q > 7) q -= 16;
        const y = Math.max(-32768, Math.min(32767, (q * (1 << (p & 15)) * 2048 + 1024 + c.coef[(p >> 4) * 2] * y1 + c.coef[(p >> 4) * 2 + 1] * y2) >> 11));
        if (y !== pcm[s]) seam = false;
        y2 = y1; y1 = y;
      }
    });
  }
  ok(good, 'loop fields for starts at any place in a frame'); ok(seam, 'the sound after the jump back is exact, sample by sample');
  const b = encodeDspw({ pcm: x, rate: R }), i = dspwInfo(b.subarray(0, 0x80));
  ok(i.loop === null && be32(b, 0x10) === 0 && be32(b, 0x14) === 0 && be32(b, 0x30) === 2 && be32(b, 0x34) === nibble(N - 1) && be16(b, 0x64) === 0, 'no loop: the fields as in the originals');
  ok(i.samples === N && i.rate === R && i.channels === 2 && i.size === b.length && Math.abs(i.seconds - 1.25) < 1e-9, 'the first 80h bytes are enough for the list');
  ok(throws(() => encodeDspw({ pcm: x, rate: R, loop: { start: 5, end: N } })) && throws(() => encodeDspw({ pcm: x, rate: R, loop: { start: 9, end: 9 } })), 'a loop outside the sound is refused');
  // broken files are found
  const lb = encodeDspw({ pcm: x, rate: R, loop: { start: 9999, end: N - 1 } });
  const codes = (at, v) => { const c = lb.slice(); if (typeof at === 'function') return checkDspw(at(c)).map(p => p.code); put32(c, at, v); return checkDspw(c).map(p => p.code); };
  ok(codes(c => c.subarray(0, 9000)).includes('SUARA_RUSAK'), 'cut file found');
  ok(codes(8, 5).includes('SUARA_UKURAN'), 'wrong size found'); ok(codes(0x14, N + 5).includes('SUARA_ULANG'), 'loop end past the end found');
  { const u = encodeDspw({ pcm: [Int16Array.from({ length: 3000 }, (_, i) => 900 * Math.sin(i / 7))], rate: 28000 }), one = new Uint8Array(u); ok(!checkDspw(u).length, 'a sound without a loop: nothing to say'); one[0x17] = 9; ok(checkDspw(one).some(x => x.code === 'SUARA_ULANG'), 'loop points of a sound that does not loop found'); }
  ok(codes(0x30, 2).includes('SUARA_ULANG'), 'wrong loop address found'); ok(codes(0x28, 96000).includes('SUARA_RATE'), 'impossible rate found');
  ok(codes(c => { c[0x67] ^= 1; return c; }).includes('SUARA_SAMBUNGAN'), 'wrong loop state found'); ok(codes(0, 0x52494646).includes('SUARA_RUSAK'), 'another file type found');
}

// ------------------------------------------------------------------ tables
{
  const names = ['sound\\stream\\bgm\\data\\bgm_a', 'sound\\stream\\bgm\\data\\bgm_b'], strs = names.join('\0') + '\0', at = 0x3c, rq = at + 80, str = rq + 156 * 3, b = new Uint8Array(str + strs.length);
  put32(b, 0, 0x51525453); put32(b, 4, 0x1a); put32(b, 8, 2); put32(b, 12, 3); put32(b, 0x20, at); put32(b, 0x24, rq); put32(b, 0x28, 0xffffffff);
  names.forEach((s, i) => { put32(b, at + i * 40, str + strs.indexOf(s)); });
  for (let i = 0; i < strs.length; i++) b[str + i] = strs.charCodeAt(i);
  const info = { size: 123456, samples: 9000, channels: 2, rate: 32000, loop: { start: 100, end: 8999 } }, p = patchStrq(b, 'sound\\stream\\bgm\\data\\BGM_B', info), rows = readStrq(p);
  ok(rows.length === 2 && rows[1].values.join() === [123456, 9000, 2, 100, 8999, 64, 5144, 32000].join() && rows[0].values.every(v => v === 0), 'a row gets the numbers of its file, the others stay', rows[1].values.join());
  ok(b[at + 44] === 0 && patchStrq(p, names[1], info) === p && patchStrq(b, 'sound\\stream\\x', info) === null, 'the input is not written; nothing to do gives the same bytes; an unknown name gives null');
  ok(equalBytes(patchStrq(p, names[1], { size: 0, samples: 0, channels: 0, rate: 0, loop: null }), b), 'back to the old numbers gives the old table');
  ok(strqValues({ ...info, loop: null }).slice(3, 7).every(v => v === 0) && throws(() => readStrq(b.subarray(0, 100))) && throws(() => readStrq(new Uint8Array(99))), 'no loop = zeros; a broken table is refused');
  const P = 'nativeWii/sound/stream/voice/3h001/data/3h001_002.dspw';
  ok(streamPath(streamName(P)) === P && streamName(P) === 'sound\\stream\\voice\\3h001\\data\\3h001_002', 'names in tables and on the disc');
}

// ------------------------------------------------------------------ editing
{
  const y = resample(sine(44100, 1000, 44100), 44100, 28000), z = sine(28000, 1000, 28000);
  ok(y.length === 28000 && snr(z.subarray(200, 27800), y.subarray(200, 27800)) > 60, 'resampling 44.1 -> 28 kHz keeps a tone', snr(z.subarray(200, 27800), y.subarray(200, 27800)).toFixed(0) + ' dB');
  const hi = resample(sine(48000, 18000, 48000), 48000, 28000);
  ok(loudness([hi], 28000, 500, 27500).loud < -60, 'a tone above the new limit is gone, not folded back', loudness([hi], 28000, 500, 27500).loud.toFixed(0) + ' dB');
  ok(resample(z, 28000, 28000) === z && resample(sine(8000, 500, 8000), 8000, 32000).length === 32000, 'same rate: untouched; upwards works');
  const a = gen(10, () => 0.5), c = gen(10, () => 0.1), m = mix([a, c], 1)[0];
  ok(Math.abs(m[3] - 0.3) < 1e-6 && mix([a], 2)[1] === a && mix([a, a, a, a, a, a], 2).length === 2 && mix([a, c], 2)[0] === a, 'mono / stereo / surround');
  const l = loudness([sine(28000, 500, 28000, 0.1)], 28000), gap = Float32Array.from([...new Float32Array(28000), ...sine(28000, 500, 28000, 0.1), ...new Float32Array(28000)]);
  ok(Math.abs(l.loud + 23) < 0.1 && Math.abs(l.peak + 20) < 0.1 && Math.abs(loudness([gap], 28000).loud - l.loud) < 0.3, 'loudness leaves silence out', `${l.loud.toFixed(2)} / ${loudness([gap], 28000).loud.toFixed(2)} dB`);
  const rg = soundRange([gap], 28000);
  ok(rg.start > 26000 && rg.start < 28000 && rg.end > 56000 && rg.end < 59500, 'silence at both ends is found', `${rg.start}-${rg.end}`);
  ok(soundRange([new Float32Array(500)], 28000).end === 500, 'an all silent sound is left as it is'); ok(peaks([sine(600, 10, 600, 0.5)], 10).length === 20, 'drawing data');

  const R = 28000, src = [sine(R * 3, 400, R, 0.3)], max = x => x.reduce((q, v) => Math.max(q, Math.abs(v)), 0);
  const shorter = render(src, R, { start: 0, end: R, length: R * 2 }), longer = render(src, R, { start: 0, end: R * 3, length: R * 2 });
  ok(shorter.pcm[0].length === R * 2 && shorter.info.padded === R && shorter.info.cut === 0 && shorter.pcm[0].subarray(R).every(v => v === 0), 'too short: silence added');
  ok(longer.pcm[0].length === R * 2 && longer.info.cut === R && longer.info.padded === 0 && Math.abs(longer.pcm[0][R * 2 - 1]) < 60 && max(longer.pcm[0].subarray(R, R * 1.9)) > 9000, 'too long: cut with a short fade');
  const trimmed = render(src, R, { start: 1000, end: 11000 });
  ok(trimmed.pcm[0].length === 10000 && trimmed.loop === null && Math.abs(trimmed.pcm[0][0]) < 200, 'a trimmed part starts and ends softly');
  const loud = render(src, R, { gain: 20 }), raw = render(src, R, { gain: 20, limit: false });
  ok(loud.info.clipped === 0 && max(loud.pcm[0]) <= CEILING * 32768 + 1 && loud.info.limited > 8 && raw.info.clipped > 1000, 'the limiter keeps a loud sound whole', `${loud.info.limited.toFixed(1)} dB down; without it ${raw.info.clipped} samples clip`);
  const quiet = render(src, R, { gain: -6 }); ok(quiet.info.limited === 0 && Math.abs(max(quiet.pcm[0]) - 0.3 * 32768 * 10 ** -0.3) < 6, 'volume alone changes nothing else');
  const burst = [gen(R, i => (i > 14000 && i < 14100 ? 0.9 : 0.1) * Math.sin(i / 5))], bl = render(burst, R, { gain: 12 });
  ok(max(bl.pcm[0]) <= CEILING * 32768 + 1 && Math.abs(max(bl.pcm[0].subarray(0, 12000)) / 32768 - 0.1 * 10 ** 0.6) < 0.01, 'one loud peak does not turn the rest down');

  // songs
  const song = [gen(R * 4, i => 0.4 * Math.sin(i / 11) + 0.1 * Math.sin(i / 3)), gen(R * 4, i => 0.4 * Math.sin(i / 17))], lp = render(song, R, { start: 0, end: R * 3, loopFrom: R, smooth: true });
  ok(lp.loop.start === R && lp.loop.end === R * 3 - 1 && lp.pcm[0].length === R * 3 + LOOP_TAIL && lp.pcm.length === 2, 'loop points and the bit after the end');
  const jump = Math.abs(lp.pcm[0][lp.loop.end] - lp.pcm[0][lp.loop.start]), usual = Math.max(...Array.from({ length: 500 }, (_, i) => Math.abs(lp.pcm[0][i + 1] - lp.pcm[0][i])));
  ok(jump <= usual * 1.5, 'the smoothed seam has no jump', `${jump} against ${usual}`);
  const hot = render(song, R, { start: 0, end: R * 3, loopFrom: R, smooth: true, gain: 14 }), hj = Math.abs(hot.pcm[0][hot.loop.end] - hot.pcm[0][hot.loop.start]);
  ok(hot.info.clipped === 0 && hj < 5 * usual * 1.5, 'a limited song keeps its seam', `${hj}`);
  const zero = render(song, R, { start: 500, end: R * 2, loopFrom: 0, smooth: true });
  ok(zero.loop.start === 0 && zero.loop.end === R * 2 - 501 && Math.abs(zero.pcm[0][zero.loop.end]) < 200, 'loop from the very start');
  const fixed = render(song, R, { length: R * 2, loop: { start: 5000, end: 50000 }, smooth: true });
  ok(fixed.pcm[0].length === R * 2 && fixed.loop.start === 5000 && !checkDspw(encodeDspw({ pcm: fixed.pcm, rate: R, loop: fixed.loop })).length, 'the original length with the original loop points');
  const both = render([song[0], song[0]], R, {}); ok(both.pcm[0] === both.pcm[1] && decodeDspw(encodeDspw({ pcm: both.pcm, rate: R })).channels === 2, 'mono into a stereo file is encoded once');
}
console.log(bad ? `${bad} of ${n} FAILED` : `all ${n} passed`);
process.exitCode = bad ? 1 : 0;
