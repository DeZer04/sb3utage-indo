"""Test records for the pair runs, and what a run did to them.
  records.py make  FROM_DIR TO_DIR                 save_h.bin + roster_h.bin with clearly different records: Azai level 5, weapon 2;
                                                   Muneshige level 40, weapon 5, other items
  records.py show  DIR                             both, field by field
  records.py check BEFORE_DIR AFTER_DIR [may ...]  what changed; exit code 1 when a record changed that isn't in `may`
                                                   (16 = the general in the save, azai = an entry of the side file)"""
import os, re, struct, sys, zlib
REC = [('Player', 0x60), ('Equipment', 0x2D0), ('Tenka', 0xE0), ('Versus', 0x20)]
ARR = ('mPlData', 'mEquipment', 'mTenkaData', 'mVersusData')
FLAGS = [(0, 0, 7), (1, 7, 9), (2, 16, 1), (3, 17, 1), (20, 64, 66), (28, 142, 12)]

class Save:
    """save_h.bin (XFS): {path.field: [(file offset, size)...]}"""
    def __init__(self, path):
        self.d = bytearray(open(path, 'rb').read()); d = self.d
        u32 = lambda o: struct.unpack_from('>I', d, o)[0]
        n, base = u32(8), 0x10
        self.cls = []
        for i in range(n):
            p = base + u32(0x10 + 4 * i); cnt = u32(p + 4) >> 17; pr = []
            for k in range(cnt):
                q = p + 8 + k * 0x38; o = base + u32(q); pr.append((d[o:d.index(b'\0', o)].decode(), d[q + 4]))
            self.cls.append(pr)
        self.f = {}; self.obj(base + u32(12), 'root'); self.u32 = u32
    def obj(self, pos, path):
        d = self.d; hdr, size = struct.unpack_from('>II', d, pos); start = pos + 8; pos = start
        for nm, t in self.cls[hdr >> 16 & 0x7FFF]:
            cnt = struct.unpack_from('>I', d, pos)[0]; pos += 4; at = []
            for i in range(cnt):
                if t in (1, 2): pos = self.obj(pos, f'{path}.{nm}[{i}]'); continue
                sz = {3: 1, 4: 1, 8: 1, 5: 2, 9: 2, 7: 8, 11: 8, 13: 8}.get(t, 4); at.append((pos, sz)); pos += sz
            if t not in (1, 2): self.f[f'{path}.{nm}'] = at
        return start + size - 4
    def at(self, name):
        if 'root.' + name in self.f: return self.f['root.' + name]
        return self.f['root.mGame[0].' + name]
    def get(self, name, i=0):
        o, s = self.at(name)[i]; return int.from_bytes(self.d[o:o + s], 'big')
    def put(self, name, v, i=0):
        o, s = self.at(name)[i]; self.d[o:o + s] = (v & (1 << 8 * s) - 1).to_bytes(s, 'big')
    def crc(self): return zlib.crc32(bytes(self.d[:0x13FFC])) ^ 0xFFFFFFFF
    def write(self, path): struct.pack_into('>I', self.d, 0x13FFC, self.crc()); open(path, 'wb').write(self.d)
    def general(self, g):
        r = {}
        for a in ARR:
            pre = f'root.{a}[{g}].'
            for k, at in self.f.items():
                if k.startswith(pre): r[a + '.' + k[len(pre):]] = [int.from_bytes(self.d[o:o + s], 'big') for o, s in at]
        for grp, first, per in FLAGS:
            r[f'flags {grp}'] = [self.get('mGameFlag', first + b // 32) >> b % 32 & 1 for b in range(g * per, g * per + per)]
        return r
    def rest(self):
        mine = re.compile(r'root\.(%s)\[\d+\]\.' % '|'.join(ARR))
        return {k[5:]: [int.from_bytes(self.d[o:o + s], 'big') for o, s in at] for k, at in self.f.items() if not mine.match(k)}

def side(path):
    d = open(path, 'rb').read(); assert d[:4] == b'SB3R'; n = struct.unpack_from('>I', d, 8)[0]; p = 12; e = {}
    for _ in range(n):
        k = struct.unpack_from('>H', d, p)[0]; p += 2; key = d[p:p + k].decode(); p += k
        s = struct.unpack_from('>I', d, p)[0]; p += 4; e[key] = bytearray(d[p:p + s]); p += s
    return e
def write_side(path, e):
    o = b'SB3R' + struct.pack('>II', 1, len(e))
    for k in sorted(e): o += struct.pack('>H', len(k)) + k.encode() + struct.pack('>I', len(e[k])) + bytes(e[k])
    open(path, 'wb').write(o)
E = 0x60  # the equipment in a side entry
def w32(b, at, v): struct.pack_into('>I', b, at, v & 0xFFFFFFFF)
def r32(b, at): return struct.unpack_from('>I', b, at)[0]
def side_line(b):
    own = ' '.join(f'{k}:Lv{b[E + 0x24 * k + 0xB]}/{b[E + 0x24 * k + 0xC]}' for k in range(7) if b[E + 0x24 * k + 8])
    worn = [r32(b, E + 0x1DC + 0xE0 * s) for s in (0, 1)]
    items = [[r32(b, E + 0x100 + 0xE0 * s + 8 + 0x1C * min(worn[s], 6) + 4 * m) for m in range(6)] for s in (0, 1)]
    return f'level {r32(b, 4)}, exp {r32(b, 8)}, weapons {own}, worn {worn}, items on it {items}, kills {r32(b, 0x28)}'
def save_line(s, g):
    p = f'mEquipment[{g}].'
    own = ' '.join(f"{k}:Lv{s.get(p + f'mWpnBody[{k}].Level')}/{s.get(p + f'mWpnBody[{k}].SlotMax')}" for k in range(7) if s.get(p + f'mWpnBody[{k}].Enable'))
    worn = [s.get(p + f'mPlOutfit[{o}].EquipWeaponNo') for o in (0, 1)]
    items = [[s.get(p + f'mPlOutfit[{o}].mWpnOutfit[{min(worn[o], 6)}].SetMarble', m) for m in range(6)] for o in (0, 1)]
    return f"level {s.get(f'mPlData[{g}].mLevel')}, exp {s.get(f'mPlData[{g}].mExp')}, weapons {own}, worn {worn}, items on it {items}, kills {s.get(f'mPlData[{g}].mTotalKillNum')}"
def load(d): return Save(os.path.join(d, 'save_h.bin')), side(os.path.join(d, 'roster_h.bin'))
def show(d):
    s, e = load(d)
    print(f"money {s.get('mMoney')}, stored crc {'right' if s.crc() == s.u32(0x13FFC) else 'WRONG'}")
    print('general 16 (save_h.bin):', save_line(s, 16))
    for k in sorted(e):
        if '#' not in k: print(f'{k} (roster_h.bin):', side_line(e[k]))

def make(src, dst):
    s, e = load(src); assert s.crc() == s.u32(0x13FFC), 'the check sum of the save is worked out differently'
    os.makedirs(dst, exist_ok=True); g = 'mPlData[16].'; q = 'mEquipment[16].'
    s.put(g + 'mLevel', 40); s.put(g + 'mExp', 180500)          # level 40 from 180000 (plcommon.mExpTable[39])
    for k in range(6):
        w = q + f'mWpnBody[{k}].'; s.put(w + 'Enable', 1); s.put(w + 'Level', 10 + k); s.put(w + 'SlotMax', 3)
    for f, v in (('VitalExp', 500), ('OffenceExp', 900), ('DefenceExp', 700)): s.put(q + 'mWpnBody[5].' + f, v)
    for o in (0, 1):
        s.put(q + f'mPlOutfit[{o}].EquipWeaponNo', 5)
        for m, v in enumerate((3, 7)): s.put(q + f'mPlOutfit[{o}].mWpnOutfit[5].SetMarble', v, m)
    s.put('mMoney', 50000)
    for i in range(1, 30): s.put('mStockMarble', 5, i)
    a = next(k for k in e if k.split('/')[-1] == 'azai' and '#' not in k); b = e[a]
    w32(b, 4, 5); w32(b, 8, 6100)                                # level 5 from 6000
    for k in range(3): b[E + 0x24 * k + 8] = 1; b[E + 0x24 * k + 0xB] = 2 + k; b[E + 0x24 * k + 0xC] = 2
    for o in (0, 1):
        w32(b, E + 0x1DC + 0xE0 * o, 2); w32(b, E + 0x100 + 0xE0 * o + 8 + 0x1C * 2, 12)
    s.write(os.path.join(dst, 'save_h.bin')); write_side(os.path.join(dst, 'roster_h.bin'), e); show(dst)

def check(before, after, may):
    (s0, e0), (s1, e1) = load(before), load(after); bad = 0
    print('before:'); show(before); print('after:'); show(after)
    if s1.crc() != s1.u32(0x13FFC): print('WRONG: the check sum of the save'); bad += 1
    for g in range(30):
        x, y = s0.general(g), s1.general(g); diff = [k for k in x if x[k] != y[k]]
        if not diff: continue
        ok = str(g) in may; bad += not ok
        print(f"{'changed' if ok else 'WRONG'}: general {g}:", '; '.join(f'{k} {x[k]} -> {y[k]}' for k in diff)[:900])
    for k in sorted(set(e0) | set(e1)):
        x, y = e0.get(k), e1.get(k)
        if x == y: continue
        ok = '#' in k or k.split('/')[-1] in may; bad += not ok
        if '#' in k or x is None or y is None: print(f"{'changed' if ok else 'WRONG'}: side entry {k}: {'new' if x is None else 'gone' if y is None else 'other'}"); continue
        at = [i for i in range(0, min(len(x), len(y)) & ~3, 4) if x[i:i + 4] != y[i:i + 4]]; out = []
        for i in at:
            p = 0
            for n, z in REC:
                if i < p + z: out.append(f'{n}+{i - p:X} {r32(x, i):X} -> {r32(y, i):X}'); break
                p += z
            else: out.append(f'flag bytes {i - p}..{i - p + 3} {x[i:i + 4].hex()} -> {y[i:i + 4].hex()}')
        print(f"{'changed' if ok else 'WRONG'}: {k}:", '; '.join(out)[:900])
    x, y = s0.rest(), s1.rest()
    print('shared by all:', '; '.join(f'{k} {x[k][:6]} -> {y[k][:6]}' for k in x if x[k] != y.get(k))[:700] or 'nothing')
    print('every record that must not change is byte for byte the same' if not bad else f'{bad} WRONG'); return bad != 0
if __name__ == '__main__':
    c, a = sys.argv[1], sys.argv[2:]
    if c == 'make': make(*a)
    elif c == 'show': show(a[0])
    else: sys.exit(check(a[0], a[1], a[2:]))
