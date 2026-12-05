// Scheduler (SDL, "\0LDS") reader checks (docs/modstudio/js/lds.js) and the battlefield data, on the player's files:
//   node tools/modstudio/test_lds.mjs <JP files root>
// Every LDS member of every stage ARC parses; every property has as many keys as it says and keys sorted by frame;
// every mission scheduler names the lights the Peta view uses (scr_InfiniteLight / scr_AmbientLight, obj_keyLight,
// a BasaraFog with a colour and a range). Every mission's enemy groups / battalions (battlefield.js) resolve to
// models of rom/enemy/mNNN.arc for most soldiers.
import { readFileSync, readdirSync, statSync, existsSync } from 'node:fs';
import path from 'node:path';
import { Arc, TYPES } from '../../docs/modstudio/js/arc.js';
import { parseLds, isLds, ldsFirst } from '../../docs/modstudio/js/lds.js';
import { parseXfs, xfsObjects } from '../../docs/modstudio/js/xfs.js';

const [root] = process.argv.slice(2);
const stage = path.join(root, 'nativeWii', 'rom', 'stage'), enemy = path.join(root, 'nativeWii', 'rom', 'enemy');
let n = 0, fails = 0, missions = 0, lit = 0, soldiers = 0, withModel = 0;
const ok = (c, what) => { if (!c) { fails++; if (fails < 20) console.log('FAIL', what); } return c; };
for (const dir of readdirSync(stage)) {
  const d = path.join(stage, dir);
  if (!statSync(d).isDirectory()) continue;
  for (const f of readdirSync(d).filter(x => x.endsWith('.arc'))) {
    const arc = Arc.parse(new Uint8Array(readFileSync(path.join(d, f))));
    for (const m of arc.members) {
      if (m.type !== 0x4c0db839 || !isLds(m.data)) continue;
      n++;
      try {
        const L = parseLds(m.data);
        for (const o of L.objects) for (const [k, p] of o.props) ok(p.keys.every((x, i) => !i || x.frame >= p.keys[i - 1].frame), `${f} ${m.name} ${o.name}.${k}: keys in frame order`);
        if (/sdl\\mission$/.test(m.name)) {
          missions++;
          const fog = L.objects.find(o => /^BasaraFog/.test(o.name));
          const good = (ldsFirst(L, 'scr_InfiniteLight', 'mDir') || []).length === 4 && (ldsFirst(L, 'obj_keyLight', 'mColor') || []).length === 4 &&
            fog && fog.props.get('mRevColor') && fog.props.get('mRevEnd');
          if (ok(good, `${f}: mission lights / fog`)) lit++;
        }
      } catch (e) { ok(false, `${f} ${m.name}: ${e.message}`); }
    }
    // the battlefield: spawns of a mission ARC and the models of its enemy ARC
    if (/^m\d{3}\.arc$/.test(f) && existsSync(path.join(enemy, f))) {
      const ea = Arc.parse(new Uint8Array(readFileSync(path.join(enemy, f))));
      const ids = new Set(ea.members.filter(m => m.type === TYPES.RMD).map(m => /^em(\d\d)\d\d_\d{3}$/.exec(m.short)).filter(Boolean).map(e => +e[1]));
      for (const m of arc.members.filter(x => x.type === 0x3cd26cfd || x.type === 0x2be3a5ba)) {
        for (const o of xfsObjects(parseXfs(m.data).root)) if ('mEmId' in o && o.mEmId < 100) { soldiers += o.mEmNum || 1; if (ids.has(o.mEmId)) withModel += o.mEmNum || 1; }
      }
    }
  }
}
console.log(`${n} schedulers parsed, ${missions} mission schedulers, ${lit} with lights and fog`);
console.log(`soldiers in the missions' data: ${soldiers}, with a model in rom/enemy/mNNN.arc: ${withModel} (${(100 * withModel / Math.max(1, soldiers)).toFixed(1)}%)`);
ok(withModel / Math.max(1, soldiers) > 0.9, 'most soldiers have a model');
console.log(fails ? `${fails} FAILED` : 'all ok');
process.exit(fails ? 1 : 0);
