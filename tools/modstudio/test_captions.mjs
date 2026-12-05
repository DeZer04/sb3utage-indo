// Caption set checks (docs/modstudio/js/captions.js parseMsg / parseFnt) on the player's own files:
//   node tools/modstudio/test_captions.mjs <JP files root> [captioned build root, e.g. F:/utage-captions/build/captions/S3HJ08]
// Every caption set (msg\caption\jpn\caption) of rom/demo (and of the captioned build's rom/battle.arc and demos):
// the MSG and FNT parse, every glyph index of every string is a glyph of the font (control codes and _r references
// skipped like the studio draws them), the font's atlas pages exist; and the build's demo schedulers' IdCaption.mMsgId
// ids are strings of the resident set.
import { readFileSync, readdirSync, statSync, existsSync } from 'node:fs';
import path from 'node:path';
import { Arc } from '../../docs/modstudio/js/arc.js';
import { parseMsg, parseFnt, CAP, MSG_T, FNT_T } from '../../docs/modstudio/js/captions.js';
import { parseLds } from '../../docs/modstudio/js/lds.js';

const [root, build] = process.argv.slice(2);
const CTRL_ARGS = { 0xFC0D: 1, 0xFC0E: 2, 0xFC0F: 1, 0xFC16: 1, 0xFC17: 3, 0xFED2: 2, 0xFF92: 1, 0xFFFA: 1, 0xFFFB: 1, 0xFF90: 1 };
let sets = 0, strings = 0, fails = 0, ids = 0;
const ok = (c, what) => { if (!c) { fails++; if (fails < 20) console.log('FAIL', what); } return c; };
function check(arc, label) {
  const m = arc.get(CAP, MSG_T), f = arc.get(CAP, FNT_T);
  if (!m || !f) return null;
  sets++;
  const S = parseMsg(m.data), F = parseFnt(f.data);
  const pages = new Set(F.glyphs.map(g => g.page));
  for (const p of pages) ok(!!arc.get(`${CAP}_${String(p).padStart(2, '0')}_ID_HQ`, 0x241F5DEB), `${label}: atlas page ${p}`);
  S.forEach((s, i) => {
    if (!s) return;
    strings++;
    for (let k = 0; k < s.length; k++) {
      const v = s[k];
      if (v >= 0xF000) { k += CTRL_ARGS[v] || 0; continue; }
      if (v >= 0xD000 && v <= 0xDFFF) continue;
      if (!ok(v < F.glyphs.length, `${label} string ${i}: glyph ${v} of ${F.glyphs.length}`)) break;
    }
  });
  return S;
}
const arcsUnder = d => { const out = []; (function walk(x) { for (const e of readdirSync(x)) { const p = path.join(x, e); if (statSync(p).isDirectory()) walk(p); else if (e.endsWith('.arc')) out.push(p); } })(d); return out; };
for (const f of arcsUnder(path.join(root, 'nativeWii', 'rom', 'demo'))) check(Arc.parse(new Uint8Array(readFileSync(f))), path.basename(f));
if (build && existsSync(path.join(build, 'nativeWii', 'rom', 'battle.arc'))) {
  const resident = check(Arc.parse(new Uint8Array(readFileSync(path.join(build, 'nativeWii', 'rom', 'battle.arc')))), 'battle.arc (build)');
  ok(!!resident, 'the build carries a resident caption set');
  for (const f of arcsUnder(path.join(build, 'nativeWii', 'rom', 'demo'))) {
    const a = Arc.parse(new Uint8Array(readFileSync(f)));
    const sdl = a.members.filter(m => m.type === 0x4c0db839 && !/demo\\cmn\\/.test(m.name)).sort((x, y) => y.size - x.size)[0];
    if (!sdl) continue;
    const cap = parseLds(sdl.data).objects.find(o => o.props.has('mMsgId'));
    if (!cap) continue;
    for (const k of cap.props.get('mMsgId').keys) if (k.value >= 0) { ids++; ok(resident && resident[k.value], `${path.basename(f)}: mMsgId ${k.value}`); }
  }
}
console.log(`${sets} caption sets, ${strings} strings` + (build ? `, ${ids} caption cues in the build's demos` : ''));
console.log(fails ? `${fails} FAILED` : 'all ok');
process.exit(fails ? 1 : 0);
