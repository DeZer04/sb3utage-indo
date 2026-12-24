// A mod whose data keeps a reader busy for ever, for the tests of the verifier's time limit: a parameter class of a
// thousand empty columns that each claim a million values.
import { Arc } from '../../docs/modstudio/js/arc.js';
import { put16, put32, latin1 } from '../../docs/modstudio/js/bin.js';
import { buildPackage } from '../../docs/modstudio/js/sb3umod.js';
import { isXfs, xfsSchema } from '../../docs/modstudio/js/xfs.js';

export async function hangPackage(game) {
  const file = 'nativeWii/rom/demo/evm/evm001_00.arc', arc = Arc.parse(await game.read(file)), m = arc.members.find(q => isXfs(q.data));
  const P = 1000, name = latin1('x\0'), at = 0x10 + ((4 + 8 + 0x38 * P + name.length + 3) & ~3), d = new Uint8Array(at + 8 + 4 * P);
  d.set([0, 0x53, 0x46, 0x58]); put16(d, 4, 8); put32(d, 8, 1); put32(d, 12, at - 0x10); put32(d, 0x10, 4);
  put32(d, 0x14, xfsSchema(m.data).classes[0].hash); put16(d, 0x18, P << 1);
  for (let i = 0; i < P; i++) { const p = 0x1C + 0x38 * i; put32(d, p, 12 + 0x38 * P); d[p + 4] = 99; }
  d.set(name, 0x1C + 0x38 * P);
  put16(d, at, 0x8000); put32(d, at + 4, 4 + 4 * P);
  for (let i = 0; i < P; i++) put32(d, at + 8 + 4 * i, 1000000);
  m.setData(d);
  const meta = { id: 'uji-macet', name: 'Uji macet', version: '1.0', author: 'uji', bases: { any: true, tested: ['jp'] } };
  return (await buildPackage({ meta, edits: new Map([[file, arc]]), game, copies: false })).bytes;
}
