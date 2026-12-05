// Cutscene data checks (docs/modstudio/js/mcl.js, lds.js resources, cutscene.js rules) on the player's own files:
//   node tools/modstudio/test_mcl.mjs <JP files root>
// Every camera list (MCL) of rom/demo parses (cuts with frames, aspect, finite eye / target / field of view); every
// scene scheduler names a camera list of its ARC, its mCut values are cuts of that list, its actors are player
// models that exist (Char ID - 1, Char TYPE 1..4) and its motion lists are LMTs of the ARC with the motion numbers.
import { readFileSync, readdirSync, statSync, existsSync } from 'node:fs';
import path from 'node:path';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { parseMcl, isMcl, MCL_TYPE } from '../../docs/modstudio/js/mcl.js';
import { parseLds } from '../../docs/modstudio/js/lds.js';
import { listMotions } from '../../docs/modstudio/js/lmt.js';

const [root] = process.argv.slice(2);
const demo = path.join(root, 'nativeWii', 'rom', 'demo'), player = path.join(root, 'nativeWii', 'rom', 'player');
let lists = 0, cuts = 0, frames = 0, scenes = 0, actors = 0, fails = 0;
const ok = (c, what) => { if (!c) { fails++; if (fails < 25) console.log('FAIL', what); } return c; };
for (const g of readdirSync(demo)) {
  const d = path.join(demo, g);
  if (!statSync(d).isDirectory()) continue;
  for (const f of readdirSync(d).filter(x => x.endsWith('.arc'))) {
    const arc = Arc.parse(new Uint8Array(readFileSync(path.join(d, f))));
    const cams = new Map();
    for (const m of arc.members.filter(x => x.type === MCL_TYPE)) {
      if (!ok(isMcl(m.data), `${f} ${m.name}: magic`)) continue;
      try {
        const cs = parseMcl(m.data);
        lists++; cuts += cs.length;
        for (const c of cs) {
          frames += c.frames;
          ok(c.aspect > 0.5 && c.aspect < 4, `${f}: aspect ${c.aspect}`);
          ok([...c.eye, ...c.target, ...c.fov].every(Number.isFinite) && c.fov.every(v => v > 1 && v < 179), `${f}: finite camera`);
        }
        cams.set(m.name, cs);
      } catch (e) { ok(false, `${f} ${m.name}: ${e.message}`); }
    }
    const sdl = arc.members.filter(m => m.type === 0x4c0db839 && !/demo\\cmn\\/.test(m.name)).sort((a, b) => b.size - a.size)[0];
    if (!sdl) continue;
    let L;
    try { L = parseLds(sdl.data); } catch (e) { ok(false, `${f}: scheduler ${e.message}`); continue; }
    scenes++;
    const cam = L.objects.find(o => o.props.has('mpCameraList'));
    if (cam) {
      const res = cam.props.get('mpCameraList').keys[0].value, cs = res && cams.get(res.path);
      if (ok(!!cs, `${f}: camera list ${res && res.path}`)) {
        const cut = cam.props.get('mCut');
        if (cut) ok(cut.keys.every(k => k.value < cs.length), `${f}: mCut within ${cs.length} cuts`);
      }
    }
    for (const o of L.objects) {
      const id = o.props.get('Char ID'), type = o.props.get('Char TYPE');
      if (!id || !type) continue;
      const t = type.keys[0].value, pl = 'pl' + String(id.keys[0].value - 1).padStart(3, '0');
      if (t < 1 || t > 4) continue;
      actors++;
      const file = path.join(player, pl, `${pl}${t === 1 ? '_model' : t === 2 ? '_ev_face' : '_ev_hand'}.arc`);
      ok(existsSync(file), `${f} ${o.name}: ${path.basename(file)}`);
      const ml = o.props.get('mpMotionList'), no = o.props.get('mMotion.mMotionNo');
      if (ml) for (const k of ml.keys) {
        if (!k.value) continue;
        const m = arc.get(k.value.path, TYPES.LMT);
        if (!ok(!!m, `${f} ${o.name}: motion list ${k.value.path}`)) continue;
        const idx = new Set(listMotions(m.data).map(x => x.index));
        const n = no && no.keys.filter(x => x.frame >= k.frame).map(x => x.value)[0];
        if (n !== undefined) ok(idx.has(n) || n === 0, `${f} ${o.name}: motion #${n} in ${path.basename(k.value.path.replace(/\\/g, '/'))}`);
      }
    }
  }
}
console.log(`${lists} camera lists, ${cuts} cuts, ${frames} camera frames; ${scenes} scene schedulers, ${actors} actor parts`);
console.log(fails ? `${fails} FAILED` : 'all ok');
process.exit(fails ? 1 : 0);
