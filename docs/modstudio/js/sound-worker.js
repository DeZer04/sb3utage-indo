// The sound editor's worker (module): decodes the game's files, holds the sound a modder brought in, applies the
// settings and encodes, so the page never waits. Messages carry `id`; the answer has the same id.
//   {type:'decode', bytes}            -> {pcm: [Int16Array], rate, loop, samples, peak, loud, peaks}
//   {type:'source', ch, from, rate, channels, auto}  -> {samples, rate, peaks, range: {start, end}}   kept here as the source
//   {type:'level', start, end}        -> {peak, loud} of that part of the source
//   {type:'render', p}                -> {pcm, loop, info, peaks}
//   {type:'encode', p}                -> {progress}... then {bytes, info, snr} · {type:'cancel'} stops it ({cancelled: true})
//   {type:'drop'}                     the source is let go
import { decodeDspw, encodeSteps } from './dspw.js';
import { resample, mix, loudness, loudness16, soundRange, peaks, render } from './pcm.js';

let src = null, stop = 0;
const pause = (() => { const c = new MessageChannel(), q = []; c.port1.onmessage = () => q.shift()(); return () => new Promise(r => { q.push(r); c.port2.postMessage(0); }); })();
const send = (id, o, move = []) => postMessage({ id, ...o }, [...new Set(move)]);
const bufs = pcm => [...new Set(pcm.map(x => x.buffer))];

function wave16(pcm, cols) {
  const p = peaks(pcm, cols);
  for (let i = 0; i < p.length; i++) p[i] /= 32768;
  return p;
}

async function encode(id, p) {
  const run = ++stop, { pcm, loop, info } = render(src.ch, src.rate, p), steps = encodeSteps({ pcm, rate: src.rate, loop });
  let r = steps.next(), t = performance.now();
  while (!r.done) {
    if (performance.now() - t > 60) { send(id, { progress: r.value }); await pause(); t = performance.now(); if (run !== stop) return send(id, { cancelled: true }); }
    r = steps.next();
  }
  // listen to it as the game will: how far is it from what went in?
  const back = decodeDspw(r.value).pcm;
  let s = 0, e = 0;
  pcm.forEach((x, c) => { const y = back[c]; for (let i = 0; i < x.length; i++) { s += x[i] * x[i]; const d = x[i] - y[i]; e += d * d; } });
  send(id, { bytes: r.value, info, snr: s ? 10 * Math.log10(s / Math.max(e, 1)) : 99 }, [r.value.buffer]);
}

onmessage = async ({ data: m }) => {
  try {
    if (m.type === 'cancel') { stop++; return; }
    if (m.type === 'drop') { src = null; stop++; return; }
    if (m.type === 'decode') {
      const d = decodeDspw(m.bytes);
      return send(m.id, { ...d, ...loudness16(d.pcm, d.rate), peaks: wave16(d.pcm, 600) }, bufs(d.pcm));
    }
    if (m.type === 'source') {
      const ch = mix(m.ch, m.channels), same = ch.length > 1 && ch[0] === ch[1], one = resample(ch[0], m.from, m.rate);
      src = { ch: ch.length === 1 ? [one] : [one, same ? one : resample(ch[1], m.from, m.rate)], rate: m.rate };
      return send(m.id, { samples: one.length, rate: m.rate, peaks: peaks(src.ch, 600), range: soundRange(src.ch, m.rate) });
    }
    if (!src) throw new Error('Belum ada suara baru.');
    if (m.type === 'level') return send(m.id, loudness(src.ch, src.rate, m.start, m.end));
    if (m.type === 'render') { const r = render(src.ch, src.rate, m.p); return send(m.id, { ...r, peaks: wave16(r.pcm, 600) }, bufs(r.pcm)); }
    if (m.type === 'encode') await encode(m.id, m.p);
  } catch (e) { send(m.id, { error: e.message || String(e) }); }
};
