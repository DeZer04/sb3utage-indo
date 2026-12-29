// Golden suites of "Buat Karakter" (make_golden.mjs loads this file):
//   maker      the pieces: ids, numbers, colours, pictures, sentences, moves, effects, an own model looked at
//   makerpkg   whole packages from the general's own parts (colours, effects, moves, names)
//   makerown   whole packages with an own model and an own weapon (tools/modstudio/ownmodel.mjs). Those .glb hang on a general's
//              skeleton, so they are never kept in the repo: they go to core/build/glb-karakter, where the Kotlin test takes them
// A case's id is the draft as JSON; pictures and drawn names come from formulas both sides know.
import { mkdirSync, writeFileSync, existsSync, readdirSync, readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

export default async function maker({ Suite, imp, R, root, sha, shaS }) {
  const { Arc, TYPES } = await imp('arc.js'), { MapGame } = await imp('game.js'), { parseRmd } = await imp('rmd.js'), { decodePng } = await imp('gltf.js'), { texRGBA } = await imp('tex.js');
  const C = await imp('charcore.js'), F = await imp('charfx.js'), O = await imp('charmodel.js'), M = await imp('moves.js'), S = await imp('sb3umod.js'), T = await imp('roster.js'), V = await imp('verify.js');
  const GLB = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../core/build/glb-karakter');
  const game = new MapGame(async p => (existsSync(path.join(root, p)) ? R(p) : null), []);
  game.original = true;
  game.list = dir => (existsSync(path.join(root, dir)) ? readdirSync(path.join(root, dir), { withFileTypes: true }).map(e => ({ name: e.name, dir: e.isDirectory() })) : []);
  /** a drawn name: every letter its own pattern of dots */
  const text = (s, w, h, vertical = false) => {
    const c = [...s], n = c.length, rgba = new Uint8Array(w * h * 4);
    for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) { const k = c[Math.floor((vertical ? y : x) * n / (vertical ? h : w))].codePointAt(0), on = (x * 7 + y * 13 + k * 31) % 5 < 3; rgba.set([255, k & 255, (x * y) & 255, on ? 255 : (k % 3) * 80], (y * w + x) * 4); }
    return { rgba, w, h };
  };
  const pictures = {
    cg: () => { const rgba = new Uint8Array(512 * 512 * 4); for (let y = 0; y < 512; y++) for (let x = 0; x < 512; x++) { const q = (x - 256) ** 2 + (y - 240) ** 2; if (q < 200 * 200) rgba.set([x & 255, y & 255, (x + y) & 255, q < 190 * 190 ? 255 : 100], (y * 512 + x) * 4); } return { rgba, w: 512, h: 512 }; },
    face: () => { const rgba = new Uint8Array(72 * 72 * 4); for (let y = 0; y < 72; y++) for (let x = 0; x < 72; x++) rgba.set([3 * x, 3 * y, 90, Math.abs(x - 36) + Math.abs(y - 36) < 34 ? 255 : 0], (y * 72 + x) * 4); return { rgba, w: 72, h: 72 }; },
    kamon: () => { const rgba = new Uint8Array(256 * 256 * 4); for (let y = 0; y < 256; y++) for (let x = 0; x < 256; x++) if ((x ^ y) & 32) rgba.set([255, 255, 255, (x + y) >> 1], (y * 256 + x) * 4); return { rgba, w: 256, h: 256 }; },
  };
  const glb = n => (existsSync(path.join(GLB, n)) ? new Uint8Array(readFileSync(path.join(GLB, n))) : new TextEncoder().encode('bukan glb'));
  const draft = given => {
    const spec = structuredClone(given);
    const d = { ...C.newDraft('uji', spec.base ?? 23), ...spec, art: { cg: null, face: null, kamon: null }, weapon: { colour: null, own: null, sheath: false, ...spec.weapon } };
    for (const k of spec.art || []) d.art[k] = pictures[k]();
    for (const o of [d.model, d.weapon.own]) if (o) o.glb = glb(o.file);
    return d;
  };
  const decode = async b => decodePng(b);
  const notes = l => l.map(n => [n.level, n.code, n.id, n.of || null]);
  const thing = async (fn, out) => { try { return out(await fn()); } catch (e) { return { throws: e.message }; } };
  const whole = async spec => thing(() => C.buildCharacter(game, draft(spec), { text, decode, random: () => 1234567 }), async r => {
    const v = await V.verifyPackage(r.bytes, game);
    return { bytes: [r.bytes.length, sha(r.bytes)], characters: r.manifest.characters, format: r.manifest.format_version, manifest: shaS(JSON.stringify(r.manifest)), notes: notes(r.notes), changed: r.changed,
      files: [...r.files].map(([p, d]) => [p, d.length, sha(d)]), verdict: v.verdict, answer: (a => [a.level, a.text])(V.answerOf(v)), findings: v.findings.map(f => [f.level, f.code, f.where, f.text]) };
  });
  const FULL = { name: 'Kaze Rin', author: 'Uji Coba', army: 'Kaze', art: ['cg'], source: 'gambar sendiri', mine: true };
  const on = (hue, sat = 1, val = 1, more = {}) => ({ on: true, hue, sat, val, keepSkin: true, ...more });

  return {
    maker: async () => {
      const s = new Suite('maker');
      s.add('slug', ['Kaze Rin', 'Ōtani  no. 2!', '風', 'a'.repeat(50), '', 'Ébène--Noir_7', 'Sasuke Uchiha dari Desa Konoha'].map(C.slug), true);
      s.add('ids', ['Kaze Rin', '風', 'Ōtani  no. 2!', 'Naruto', 'Sasuke Uchiha dari Desa', 'x', 'ab cd ef gh ij kl'].map(name => { const d = C.giveIds({ ...C.newDraft('a'), name }, () => 1234567), e = C.shortIds({ ...d, name: 'Baru' }, () => 5); return [d.modId, d.charId, C.nameLetters(d), e.modId, e.charId, e.renamed]; }), true);
      for (const b of T.BASES.keys()) {
        const info = await C.readBase(game, b);
        s.add('base|' + b, [info.hp, info.attack, info.defense, info.weapons, [{ health: 'strong', attack: 'strong', defense: 'weak' }, { health: 'weak', attack: 'weak', defense: 'strong' }].map(strength => { const q = C.strengthOf(info, { ...C.newDraft('a', b), strength }); return [q.stats, q.weapon_attack]; }),
          (q => [q.stats, q.weapon_attack])(C.strengthOf(info, { ...C.newDraft('a', b), expert: { hp: 31000, attack: 333, defense: 0 } }))], true);
      }
      // colours on the generals' own pictures
      for (const [b, costume] of [[23, 1], [2, 1], [7, 1], [19, 0], [22, 1], [28, 1], [8, 0]]) {
        const d = { ...C.newDraft('a', b), costume }, arc = Arc.parse(await game.read('nativeWii/' + C.modelPath(d))), parts = [...C.colourParts(arc, b)];
        const [, names] = parts[0], p = texRGBA(arc.get(names[0], TYPES.TEX).data);
        s.add(`colour|${b}|${costume}`, { parts, mask: sha(C.clothMask(p.rgba, p.w, p.h)), painted: [on(190, 1.1, 2.6), on(350, 0.4, 0.5), on(40, 2, 1, { keepSkin: false }), on(0, 0, 1)].map(c => sha(C.paintPart(p.rgba, p.w, p.h, c))),
          weapon: await (async () => { const w = await game.read('nativeWii/' + C.weaponPath(d, 0)); return w ? C.weaponPictures(Arc.parse(w)).map(m => m.name) : null; })() }, true);
      }
      // the pictures
      const pics = o => Object.entries(o).filter(([, v]) => v).map(([k, v]) => [k, v.w, v.h, sha(v.rgba)]);
      for (const spec of [FULL, { ...FULL, army: '', art: ['cg', 'face', 'kamon'], name: 'Sasuke' }, { ...FULL, colours: { body: on(20) }, faceBox: { x: 120.5, y: 40, s: 300 } }, { ...FULL, faceBox: { x: 300, y: 400, s: 40 } }, { ...FULL, art: [] }])
        s.add('pictures|' + JSON.stringify(spec), pics(C.makePictures(draft(spec), text)), true);
      s.add('select', Object.entries(T.selectArcs('0123456789abcdef', C.makePictures(draft({ ...FULL, art: ['cg', 'kamon'] }), text))).map(([n, b]) => [n, b.length, sha(b)]), true);
      { const p = C.makePictures(draft(FULL), text), a = await game.read(T.ATLAS.path), atlas = T.arcPicture(a, T.ATLAS.member);
        s.add('previews', [T.portraitPreview(p.cg, p.name), T.gridPreview(p.face, atlas, 3), T.gridPreview(p.face)].map(i => [i.w, i.h, sha(i.rgba)]), true); }
      // what is missing or odd
      for (const spec of [{}, { name: 'x'.repeat(41), author: ' ', art: ['cg'], source: '', mine: false }, { name: 'Dua puluh huruf ini', author: 'a', art: ['cg', 'face'], source: '', mine: false }, { ...FULL, modId: 'Besar', charId: 'x' },
        { ...FULL, modId: 'sangat-panjang-sekali-1234', charId: 'sangat_panjang' }, { ...FULL, renamed: true, photo: true, source: '', mine: false }, { ...FULL, expert: { hp: 500, attack: 0, defense: 100 } }, { ...FULL, expert: { hp: 90000, attack: 1200, defense: 10 } },
        { ...FULL, strength: { health: 'strong', attack: 'normal', defense: 'weak' }, fx: { all: on(10) }, weapon: { colour: on(5) } }, { ...FULL, base: 2, moves: { skills: { l1: ['l1'] }, chain: 2, finish: null } }])
        s.add('notes|' + JSON.stringify(spec), notes(C.checkDraft(draft(spec), await C.readBase(game, spec.base ?? 23))), true);
      // the moves: every general that can mix, some orders, read back
      const mixes = b => { const p = M.plainMoves(b), K = M.SKILLS; return [p, { ...p, skills: { ...p.skills, [K[0]]: [K[1]], [K[1]]: [K[0]] } }, { ...p, skills: { ...p.skills, [K[0]]: [K[0], K[2]], [K[3]]: [K[2], K[1], K[0]] }, chain: 2, finish: K[1] }, { skills: {}, chain: 9, finish: 'x' }]; };
      for (const b of Object.keys(M.MOVES).map(Number)) s.add('moves|' + b, [M.canMix(b), M.canCombo(b), M.goesOn(b), M.SKILLS.map(k => M.offers(b, k)), ...mixes(b).map((m, i) => { const r = M.readMoves(m, b), t = M.writeMoveset(b, m, i % 2 ? 8 : -1), q = t && M.parseMoveset(t, b); return [r, M.samePlain(m, b), t && shaS(t), q && [q.moves, q.ally], M.parseMoveset((t || '') + '\n', b) === null]; })], true);
      // the effects by what starts them, and the choice
      for (const b of [23, 2, 7, 19, 22, 28, 0, 8, 14]) { const e = await F.effectsOf(game, b); s.add('effects|' + b, [e.list.map(x => [x.slot, x.path, x.group, F.FX_GROUPS.map(g => x.uses[g]), x.trail]), F.FX_GROUPS.map(g => e.calls[g])], true); }
      // an own file against the general, good and bad
      const { doll, mallet } = await import('../../../tools/modstudio/ownmodel.mjs'), made = await makeGlb(doll, mallet);
      for (const file of made) for (const [weapon, add] of [[false, false], [false, true], [true, false]]) {
        const spec = { base: 23, ...(weapon ? { weapon: { own: { file } } } : { model: { file, mode: add ? 'add' : 'all' } }) }, d = draft(spec);
        s.add('own|' + JSON.stringify(spec), await (async () => { const r = await C.readOwn(game, d, decode); return notes(r.notes); })(), true);
      }
      { const o = await C.originals(game, draft({ base: 23 })), own = await O.readOwnModel(glb('doll.glb'), decode); s.add('zones', [Object.entries(O.zoneNodes(o.model)), O.sharedWith(own, o.model), own.unit, own.prims.length], true); }
      s.write();
    },
    makerpkg: async () => {
      const s = new Suite('makerpkg'), K = M.SKILLS;
      for (const spec of [
        { ...FULL, colours: { body: on(190, 1.1, 1.6) }, strength: { health: 'strong', attack: 'strong', defense: 'weak' }, ally: 8 },
        { ...FULL, base: 2, colours: { coat: on(300) }, weapon: { colour: on(40) }, nameJa: 'かぜりん', art: ['cg', 'kamon'], fx: { all: on(200, 1, 1, { white: true }), basara: on(20, 1.5, 0.8, { white: false }) } },
        { ...FULL, base: 7, costume: 0, name: 'Naruto Uzumaki', army: '', art: ['cg', 'face'], moves: { skills: { [K[0]]: [K[1]], [K[1]]: [K[0]] }, chain: 2, finish: null } },
        { ...FULL, base: 19, fx: { square: on(120, 1, 1, { white: true }), from: { skill: 23, ougi: 0 } }, expert: { hp: 30000, attack: 320, defense: 150 } },
        { ...FULL, base: 22, colours: { body: on(10, 1.2, 1.1, { keepSkin: false }), hair: on(50) }, fx: { from: { square: 8, basara: 2 }, all: on(280, 0.7, 1.2, { white: true }) } },
        { ...FULL, base: 28, weapon: { colour: on(220, 0.6, 1.4) }, moves: { skills: { [K[2]]: [K[2], K[0]] }, chain: 3, finish: K[1] }, ally: 2, modId: 'tetap-1abc', charId: 'tetap' },
        { ...FULL, base: 23, name: '風', nameJa: '風' },
      ]) s.add(JSON.stringify(spec), await whole(spec), true);
      s.write();
    },
    makerown: async () => {
      const s = new Suite('makerown'), { doll, mallet } = await import('../../../tools/modstudio/ownmodel.mjs');
      await makeGlb(doll, mallet);
      for (const spec of [
        { ...FULL, model: { file: 'doll.glb', mode: 'all', bright: false }, weapon: { own: { file: 'mallet.glb', bright: false }, sheath: false } },
        { ...FULL, model: { file: 'mallet_big.glb', mode: 'add', bright: true }, colours: { body: on(100) } },
        { ...FULL, base: 2, weapon: { own: { file: 'mallet.glb', bright: true }, sheath: true, colour: on(80) } },
        { ...FULL, base: 22, model: { file: 'doll22_fine.glb', mode: 'all', bright: true } },
        { ...FULL, model: { file: 'rusak.glb', mode: 'all', bright: false } },
      ]) s.add(JSON.stringify(spec), await whole(spec), true);
      s.write();
    },
  };

  async function makeGlb(doll, mallet) {
    mkdirSync(GLB, { recursive: true });
    const model = async b => parseRmd(Arc.parse(await game.read(`nativeWii/rom/player/pl0${b}/pl0${b}_model_2p.arc`)).get(`model\\game\\pl0${b}\\pl0${b}_2p`, TYPES.RMD).data);
    const files = { 'doll.glb': doll(await model(23)), 'doll22_fine.glb': doll(await model(22), { fine: 3 }), 'mallet.glb': mallet(), 'mallet_big.glb': mallet({ size: 1.2 }), 'mallet_huge.glb': mallet({ size: 5 }), 'rusak.glb': new Uint8Array(100) };
    for (const [n, b] of Object.entries(files)) writeFileSync(path.join(GLB, n), b);
    return Object.keys(files);
  }
}
