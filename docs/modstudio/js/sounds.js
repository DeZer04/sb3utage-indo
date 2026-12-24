// The replaced sounds of the mod (S.sounds: disc path -> {data, note, info}) and the tables that must agree with them.
// A sound goes into the package as a whole new file, so none of the game's audio is in it. A song may get another length
// or loop: the two ARCs that list the songs hold its size, length and loop points, and are changed in the same undo
// step. Voice lines and cutscene tracks keep their length, so their tables (up to 1,410 for one line) stay as they are.
import { dspwInfo, patchStrq, streamName, STRQ_TYPE } from './dspw.js';
import { equalBytes } from './bin.js';
import { kindOf, soundLine, MUSIC_TABLES } from './soundlist.js';

export const TABLE_NOTE = 'daftar musik: panjang lagu yang diganti';
/** a table line of the change list that only follows a replaced song */
export const isTableRow = (path, type) => type === STRQ_TYPE && MUSIC_TABLES.includes(path);
export const soundBytes = S => [...S.sounds.values()].reduce((n, s) => n + s.data.length, 0);

export function initSounds({ S, getArc, setMember, record, charName }) {
  const line = path => soundLine(path, charName);

  /** the two song lists say what the song of `path` is now */
  async function syncTables(path, info) {
    if (kindOf(path) !== 'music' || !info) return;
    for (const p of MUSIC_TABLES) {
      if (!S.game.has(p)) continue;
      for (const m of (await getArc(p)).members) {
        if (m.type !== STRQ_TYPE) continue;
        const d = patchStrq(m.data, streamName(path), info);
        if (d && d !== m.data) await setMember(p, m.name, m.type, d, TABLE_NOTE);
      }
    }
  }
  /** put a new file in the place of a sound, as one undo step. false = it is the game's own file again */
  async function put(path, data, note, label = line(path)) {
    const orig = await S.game.read(path), info = dspwInfo(data);
    if (!orig) throw new Error('Suara ini tidak ada di game: ' + path.split('/').pop());
    if (!info) throw new Error('Hasilnya bukan file suara game.');
    const own = equalBytes(orig, data);
    await record(label, async () => {
      if (own) S.sounds.delete(path); else S.sounds.set(path, { data, note, info });
      await syncTables(path, info);
    });
    return !own;
  }
  /** the game's own sound again */
  async function revert(path, label = 'Kembalikan ' + line(path)) {
    await record(label, async () => {
      S.sounds.delete(path);
      await syncTables(path, dspwInfo(await S.game.read(path)));
    });
  }
  /** after a song list was put back by itself: the replaced songs go into it again */
  async function resync() { for (const [p, s] of S.sounds) await syncTables(p, s.info); }
  return { put, revert, resync, line };
}
