#!/usr/bin/env python3
"""Reference disc image (ISO) of Sengoku Basara 3 Utage with a translation package, for Dolphin (PC/Android) and
the Wii: the image the disc patches (tools/u_make_disc_patch.py) rebuild and are checked against.

  python3.14 -I tools/u_disc_iso.py build SOURCE OUT.iso [--overlay DIR]
      SOURCE: the original disc S3HJ08 (Dolphin RVZ or plain ISO). DIR: an unpacked translation package
      (S3HJ08/nativeWii/... as the launcher installs it, e.g. node + docs/patcher/patcher-core.js); its files
      replace the disc's nativeWii/... files, exactly what Riivolution loads. No overlay: the original game.
      The package's Riivolution <memory> patches that are on by default (e.g. "Subtitle cutscene", the caption
      gate 0x802A3A18) are written into main.dol, each checked against its `original` bytes first: a disc image
      has no Riivolution to apply them.
  python3.14 -I tools/u_disc_iso.py check IMAGE SOURCE [--overlay DIR]
      decrypts the image back: every hash level, the H3 table, the TMD hash and fakesign, then every file
      against SOURCE (+ overlay), boot/bi2/apploader/main.dol against SOURCE. SOURCE may also be a folder of
      Dolphin's "Extract Entire Disc" (DATA with sys/ and files/): a check independent of this file's readers.
  python3.14 -I tools/u_disc_iso.py tmd IMAGE
      the disc ID and the TMD content hash (SHA-1 of the H3 table) of an image's game partition: what the
      patchers check a player's dump against (u_make_disc_patch.py --source, the app catalog)

Layout (the same rules as the Basara 2 Wii patch, github_repo/wii/tools/wiiiso.py): the source's disc header and
region info, one partition (the game; the update partition is left out, Dolphin and USB loaders never use it) at
0x50000 with the dump's ticket and certificates, its TMD with content size and hash updated and fakesigned.
Partition data: boot.bin / bi2.bin / apploader / main.dol / fst at their original offsets, then the files in
their original disc order, 32 KiB aligned, zeroes in the gaps. Each 0x8000 cluster = 0x400 hash block (H0 per
0x400 of data, H1 per cluster of a subgroup of 8, H2 per subgroup of a group of 64) + 0x7C00 data,
AES-128-CBC with the title key: the hash block with a zero IV, the data with IV = encrypted block 0x3D0.
"""
import bisect
import ctypes
import hashlib
import os
import struct
import sys

try:
    from compression import zstd as _zstd

    def zstd_decompress(b):
        return _zstd.decompress(b)
except ImportError:                                           # Python < 3.14
    import zstandard as _zs

    def zstd_decompress(b):
        return _zs.ZstdDecompressor().decompress(b, max_output_size=1 << 28)

SECT, DATA = 0x8000, 0x7C00
CL, CD = 0x8000, 0x7C00
GD = 64 * CD
ALIGN = 0x8000
OUT_POFF = 0x50000                     # the game partition in the image: where the update partition was
COMMON_KEY = bytes.fromhex('ebe42a225e8593e448d9c5457381aaf7')    # Wii common key (as in Dolphin)


def say(*a):
    print(*a, flush=True)


# ------------------------------------------------------------------ AES-128-CBC (Windows CNG, else cryptography)
class AES:
    def __init__(self, key):
        self.key = bytes(key)
        self.mode = None
        if os.name == 'nt':
            bc = ctypes.WinDLL('bcrypt')
            self.alg, self.h = ctypes.c_void_p(), ctypes.c_void_p()
            mode = 'ChainingModeCBC'
            ok = bc.BCryptOpenAlgorithmProvider(ctypes.byref(self.alg), ctypes.c_wchar_p('AES'), None, 0) == 0
            ok = ok and bc.BCryptSetProperty(self.alg, ctypes.c_wchar_p('ChainingMode'), ctypes.c_wchar_p(mode),
                                             (len(mode) + 1) * 2, 0) == 0
            self.kb = ctypes.create_string_buffer(self.key, 16)
            ok = ok and bc.BCryptGenerateSymmetricKey(self.alg, ctypes.byref(self.h), None, 0, self.kb, 16, 0) == 0
            if ok:
                self.bc, self.mode = bc, 'cng'
        if self.mode is None:
            from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes
            self.C, self.A, self.M, self.mode = Cipher, algorithms, modes, 'cryptography'

    def _cng(self, fn, data, iv):
        n = len(data)
        out = ctypes.create_string_buffer(n)
        ivb = ctypes.create_string_buffer(bytes(iv), 16)          # CNG updates the IV buffer: a fresh copy each time
        res = ctypes.c_ulong()
        st = fn(self.h, bytes(data), n, None, ivb, 16, out, n, ctypes.byref(res), 0)
        if st:
            raise OSError('bcrypt 0x%08X' % (st & 0xFFFFFFFF))
        return out.raw

    def enc(self, data, iv):
        if self.mode == 'cng':
            return self._cng(self.bc.BCryptEncrypt, data, iv)
        e = self.C(self.A.AES(self.key), self.M.CBC(bytes(iv))).encryptor()
        return e.update(bytes(data)) + e.finalize()

    def dec(self, data, iv):
        if self.mode == 'cng':
            return self._cng(self.bc.BCryptDecrypt, data, iv)
        d = self.C(self.A.AES(self.key), self.M.CBC(bytes(iv))).decryptor()
        return d.update(bytes(data)) + d.finalize()


def aes_selftest():
    assert AES(bytes(range(16))).enc(bytes.fromhex('00112233445566778899aabbccddeeff'), bytes(16)).hex() == \
        '69c4e0d86a7b0430d8cdb78070b4c55a', 'AES'


# ------------------------------------------------------------------ disc readers: read_raw(off, n), part(off, n), key
class RVZ:
    """Dolphin RVZ / WIA: partition data stored decrypted (the game partition = the last one)"""

    def __init__(self, path):
        self.f = open(path, 'rb')
        h = self._read(0, 0x48)
        if h[:4] not in (b'RVZ\x01', b'WIA\x01'):
            raise ValueError('not RVZ/WIA')
        self.rvz = h[:4] == b'RVZ\x01'
        d = self._read(0x48, 0xDC)
        _, self.compression, _, self.chunk = struct.unpack_from('>IIiI', d, 0)
        if self.compression not in (0, 5):
            raise ValueError('RVZ compression %d (only none / Zstandard)' % self.compression)
        self.dhead = d[0x10:0x90]
        n_part, part_t, part_off = struct.unpack_from('>IIQ', d, 0x90)
        n_raw, raw_off, raw_size, n_groups, group_off, group_size = struct.unpack_from('>IQIIQI', d, 0xB4)
        self.parts = []
        for k in range(n_part):
            p = self._read(part_off + k * part_t, part_t).ljust(0x30, b'\0')
            self.parts.append({'key': p[:16], 'pd': [struct.unpack_from('>IIII', p, 0x10 + 16 * j) for j in range(2)]})
        raw = self._unz(self._read(raw_off, raw_size))
        self.raws = [struct.unpack_from('>QQII', raw, 24 * k) for k in range(n_raw)]
        gs = 12 if self.rvz else 8
        gt = self._unz(self._read(group_off, group_size))
        self.groups = [struct.unpack_from('>III' if self.rvz else '>II', gt, gs * k) for k in range(n_groups)]
        self.key = self.parts[-1]['key']
        self._cache = {}

    def _read(self, off, n):
        self.f.seek(off)
        return self.f.read(n)

    def _unz(self, b):
        return zstd_decompress(b) if self.compression == 5 else b

    @staticmethod
    def _unpack(b, size):
        out, i = bytearray(), 0
        while i < len(b) and len(out) < size:
            n, = struct.unpack_from('>I', b, i)
            i += 4
            if n & 0x80000000:                           # junk padding -> zeroes
                n &= 0x7FFFFFFF
                i += 68
                out += bytes(n)
            else:
                out += b[i:i + n]
                i += n
        return bytes(out[:size]).ljust(size, b'\0')

    def group(self, gi, size, part):
        key = (gi, part)
        if key in self._cache:
            return self._cache[key]
        g = self.groups[gi]
        off4, sz = g[0], g[1]
        packed = g[2] if self.rvz else 0
        stored = sz & 0x7FFFFFFF
        comp = bool(sz & 0x80000000) if self.rvz else self.compression != 0
        if stored == 0:
            data = bytes(size)
        else:
            raw = self._read(off4 * 4, stored)
            if comp:
                raw = zstd_decompress(raw)
            i = 0
            if part:
                for _ in range(max(1, self.chunk // 0x200000)):
                    n, = struct.unpack_from('>H', raw, i)
                    i += 2 + n * 22
                if not comp and i % 4:
                    i += 4 - i % 4
            body = raw[i:]
            data = self._unpack(body, size) if packed else bytes(body[:size]).ljust(size, b'\0')
        if len(self._cache) > 64:
            self._cache.clear()
        self._cache[key] = data
        return data

    def part(self, off, n):
        pd = self.parts[-1]['pd']
        first, per_group = pd[0][0], self.chunk // SECT * DATA
        out = bytearray()
        while n > 0:
            sector = first + off // DATA
            for fs, ns, gi, _ in pd:
                if fs <= sector < fs + ns:
                    rel = off - (fs - first) * DATA
                    g = rel // per_group
                    gsize = min(per_group, ns * DATA - g * per_group)
                    s = rel - g * per_group
                    take = min(n, gsize - s)
                    out += self.group(gi + g, gsize, True)[s:s + take]
                    off += take
                    n -= take
                    break
            else:
                raise ValueError('outside the game partition: %X' % off)
        return bytes(out)

    def read_raw(self, off, n):
        out = bytearray()
        while n > 0:
            if off < 0x80:
                take = min(n, 0x80 - off)
                out += self.dhead[off:off + take]
                off += take
                n -= take
                continue
            for ro, rs, gi, _ in self.raws:
                start, end = ro - ro % SECT, ro + rs
                if start <= off < end:
                    rel = off - start
                    g = rel // self.chunk
                    gsize = min(self.chunk, end - start - g * self.chunk)
                    s = rel - g * self.chunk
                    take = min(n, gsize - s)
                    out += self.group(gi + g, gsize, False)[s:s + take]
                    off += take
                    n -= take
                    break
            else:
                take = min(n, SECT - off % SECT)
                out += bytes(take)
                off += take
                n -= take
        return bytes(out)


class ISO:
    """a plain Wii disc image: the game partition decrypted with the title key from its ticket"""

    def __init__(self, path):
        self.f = open(path, 'rb')
        game = game_partition(self.read_raw)
        ph = self.read_raw(game, 0x2C0)
        self.base = game + (struct.unpack_from('>I', ph, 0x2B8)[0] << 2)
        self.size = struct.unpack_from('>I', ph, 0x2BC)[0] << 2
        if os.path.getsize(path) < self.base + self.size:
            raise ValueError('ISO cut short')
        self.key = AES(COMMON_KEY).dec(ph[0x1BF:0x1CF], ph[0x1DC:0x1E4] + bytes(8))
        self.aes = AES(self.key)
        self._cache = {}
        assert self.part(0, 6) == self.read_raw(0, 6), 'title key'

    def read_raw(self, off, n):
        self.f.seek(off)
        return self.f.read(n).ljust(n, b'\0')

    def group(self, g):
        if g in self._cache:
            return self._cache[g]
        ncl = min(64, self.size // CL - g * 64)
        self.f.seek(self.base + g * 64 * CL)
        enc = self.f.read(ncl * CL)
        data = b''.join(self.aes.dec(enc[c * CL + 0x400:(c + 1) * CL], enc[c * CL + 0x3D0:c * CL + 0x3E0])
                        for c in range(ncl))
        if len(self._cache) > 4:
            self._cache.clear()
        self._cache[g] = data
        return data

    def part(self, off, n):
        out = bytearray()
        while n > 0:
            g, s = divmod(off, GD)
            take = min(n, GD - s)
            out += self.group(g)[s:s + take]
            off += take
            n -= take
        return bytes(out)


def open_disc(path):
    with open(path, 'rb') as f:
        h = f.read(0x20)
    if h[:4] in (b'RVZ\x01', b'WIA\x01'):
        return RVZ(path)
    if h[0x18:0x1C] == b'\x5D\x1C\x9E\xA3':
        return ISO(path)
    raise ValueError('%s: not a Wii RVZ or ISO' % path)


def game_partition(read_raw):
    n, toff = struct.unpack('>II', read_raw(0x40000, 8))
    ents = read_raw(toff << 2, 8 * n)
    for k in range(n):
        off, typ = struct.unpack_from('>II', ents, 8 * k)
        if typ == 0:
            return off << 2
    raise ValueError('no game partition')


def tmd_of(d):
    """(TMD bytes, partition offset, partition header) of a disc's game partition"""
    game = game_partition(d.read_raw)
    ph = d.read_raw(game, 0x20000)
    size, off = struct.unpack_from('>II', ph, 0x2A4)
    return ph[off << 2:(off << 2) + size], game, ph


# ------------------------------------------------------------------ the partition's file system
def fst_files(fst):
    """[(fst index, path, offset, size)] of the files, in FST order"""
    n, = struct.unpack_from('>I', fst, 8)
    names = 12 * n
    nm = lambda o: fst[names + o:fst.index(b'\0', names + o)].decode('shift_jis')   # noqa: E731
    out = []

    def walk(i, end, path):
        while i < end:
            no = int.from_bytes(fst[12 * i + 1:12 * i + 4], 'big')
            a, b = struct.unpack_from('>II', fst, 12 * i + 4)
            if fst[12 * i]:
                walk(i + 1, b, path + nm(no) + '/')
                i = b
            else:
                out.append((i, path + nm(no), a << 2, b))
                i += 1
    walk(1, n, '')
    return out


class Partition:
    """the source disc's game partition: sys parts and files"""

    def __init__(self, d):
        self.d = d
        boot = d.part(0, 0x440)
        self.dol_off, self.fst_off, self.fst_size = (x << 2 for x in struct.unpack_from('>III', boot, 0x420))
        self.boot = boot
        self.bi2 = d.part(0x440, 0x2000)
        ah = d.part(0x2440, 0x20)
        self.apploader = d.part(0x2440, 0x20 + struct.unpack_from('>I', ah, 0x14)[0] + struct.unpack_from('>I', ah, 0x18)[0])
        dh = d.part(self.dol_off, 0x100)
        offs, sizes = struct.unpack_from('>18I', dh, 0), struct.unpack_from('>18I', dh, 0x90)
        self.dol = d.part(self.dol_off, max(o + s for o, s in zip(offs, sizes) if s))
        self.fst = d.part(self.fst_off, self.fst_size)
        self.files = fst_files(self.fst)

    def read_file(self, off, size):
        return self.d.part(off, size)


class Folder:
    """the game partition as Dolphin extracts it (DATA/sys, DATA/files): Partition's fields without a disc reader"""

    def __init__(self, root):
        sysd = os.path.join(root, 'sys')
        rd = lambda n: open(os.path.join(sysd, n), 'rb').read()   # noqa: E731
        self.boot, self.bi2, self.apploader, self.dol, self.fst = (
            rd('boot.bin'), rd('bi2.bin'), rd('apploader.img'), rd('main.dol'), rd('fst.bin'))
        self.root = root
        self.files = fst_files(self.fst)
        self.where = {o: os.path.join(root, 'files', p) for _, p, o, _ in self.files}

    def read_file(self, off, size):
        return _file_read(self.where[off], 0, size)


def overlay_map(overlay, files):
    """{fst path: local file} of an unpacked package (S3HJ08/nativeWii/... -> nativeWii/...)"""
    if not overlay:
        return {}
    root = os.path.join(overlay, 'S3HJ08')
    names = {p for _, p, _, _ in files}
    out = {}
    for d, _, fs in os.walk(root):
        for f in fs:
            full = os.path.join(d, f)
            rel = os.path.relpath(full, root).replace(os.sep, '/')
            if rel not in names:
                raise SystemExit('%s: not a file of the disc (new files are not supported)' % rel)
            out[rel] = full
    return out


def memory_patches(overlay):
    """[(address, value bytes, original bytes, option name)] of the package's Riivolution XML (overlay/riivolution/
    *.xml): the <memory> entries of the patches its options turn on by default (the first choice of an option with
    default="1"). A disc image has no Riivolution, so these go into main.dol (dol_apply)."""
    if not overlay:
        return []
    import xml.etree.ElementTree as ET
    d = os.path.join(overlay, 'riivolution')
    out = []
    for f in sorted(os.listdir(d)) if os.path.isdir(d) else []:
        if not f.lower().endswith('.xml'):
            continue
        root = ET.parse(os.path.join(d, f)).getroot()
        on = {}
        for opt in root.iter('option'):
            choices = opt.findall('choice')
            if opt.get('default', '0') not in ('0', '') and choices:
                pick = choices[int(opt.get('default')) - 1]
                for pr in pick.findall('patch'):
                    on[pr.get('id')] = opt.get('name')
        for patch in root.findall('patch'):
            if patch.get('id') not in on:
                continue
            for m in patch.findall('memory'):
                if m.get('valuefile') or m.get('target'):
                    raise SystemExit('%s: <memory> form not supported for a disc image' % f)
                out.append((int(m.get('offset'), 16), bytes.fromhex(m.get('value')),
                            bytes.fromhex(m.get('original')) if m.get('original') else None, on[patch.get('id')]))
    return out


def dol_apply(dol, patches):
    """main.dol with memory patches written at the file offsets of their addresses (text/data sections)."""
    if not patches:
        return dol
    dol = bytearray(dol)
    offs, addrs, sizes = (struct.unpack_from('>18I', dol, x) for x in (0, 0x48, 0x90))
    for addr, value, original, name in patches:
        for o, a, n in zip(offs, addrs, sizes):
            if n and a <= addr and addr + len(value) <= a + n:
                fo = o + addr - a
                break
        else:
            raise SystemExit('memory patch 0x%08X (%s): not inside a main.dol section' % (addr, name))
        if original is not None and bytes(dol[fo:fo + len(original)]) != original:
            raise SystemExit('memory patch 0x%08X (%s): main.dol has %s, the patch expects %s' % (
                addr, name, bytes(dol[fo:fo + len(original)]).hex(), original.hex()))
        dol[fo:fo + len(value)] = value
        say('main.dol: %s 0x%08X (file 0x%X) %s -> %s' % (name, addr, fo, (original or b'').hex(), value.hex()))
    return bytes(dol)


def layout(P, over):
    """segments [(offset, size, reader(a, k))], logical end, new FST: the files in original disc order"""
    segs = [(0, 0x440, P.boot), (0x440, 0x2000, P.bi2), (0x2440, len(P.apploader), P.apploader),
            (P.dol_off, len(P.dol), P.dol)]
    segs = [(o, n, (lambda a, k, b=b: b[a:a + k])) for o, n, b in segs]
    fst = bytearray(P.fst)
    pos = max(min(o for _, _, o, _ in P.files), P.fst_off + P.fst_size)
    for i, path, o, s in sorted(P.files, key=lambda t: t[2]):
        if path in over:
            fn = over[path]
            size = os.path.getsize(fn)
            rd = (lambda a, k, fn=fn: _file_read(fn, a, k))
        else:
            size = s
            rd = (lambda a, k, o=o: P.read_file(o + a, k))
        pos = (pos + ALIGN - 1) // ALIGN * ALIGN
        struct.pack_into('>II', fst, 12 * i + 4, pos >> 2, size)
        segs.append((pos, size, rd))
        pos += size
    segs.append((P.fst_off, P.fst_size, (lambda a, k, b=bytes(fst): b[a:a + k])))
    segs.sort(key=lambda t: t[0])
    return segs, pos, bytes(fst)


_fh = {}


def _file_read(fn, a, k):
    f = _fh.get(fn)
    if f is None:
        if len(_fh) > 32:
            for x in _fh.values():
                x.close()
            _fh.clear()
        f = _fh[fn] = open(fn, 'rb')
    f.seek(a)
    return f.read(k)


class Logical:
    def __init__(self, segs):
        self.segs = segs
        self.starts = [s[0] for s in segs]

    def read(self, off, n):
        out = bytearray(n)
        i = max(0, bisect.bisect_right(self.starts, off) - 1)
        while i < len(self.segs) and self.segs[i][0] < off + n:
            o, size, rd = self.segs[i]
            a, b = max(off, o), min(off + n, o + size)
            if a < b:
                out[a - off:b - off] = rd(a - o, b - a)
            i += 1
        return bytes(out)


# ------------------------------------------------------------------ hashing
def sha1(b):
    return hashlib.sha1(b).digest()


def group_hashes(data):
    h0s, h1s = [], []
    mv = memoryview(data)
    for c in range(64):
        h0 = b''.join(sha1(mv[c * CD + i * 0x400:c * CD + (i + 1) * 0x400]) for i in range(31))
        h0s.append(h0)
        h1s.append(sha1(h0))
    h2 = b''.join(sha1(b''.join(h1s[s * 8:(s + 1) * 8])) for s in range(8))
    return h0s, h1s, h2


def fakesign(tmd):
    """zero signature + a value in the reserved bytes at 0x1D4 that makes SHA-1 of the signed part start with 00"""
    tmd = bytearray(tmd)
    tmd[4:0x104] = bytes(0x100)
    for k in range(1 << 24):
        struct.pack_into('>I', tmd, 0x1D4, k)
        if sha1(bytes(tmd[0x140:]))[0] == 0:
            return bytes(tmd)
    raise RuntimeError('fakesign failed')


# ------------------------------------------------------------------ commands
def build(source, out, overlay=None):
    aes_selftest()
    d = open_disc(source)
    P = Partition(d)
    over = overlay_map(overlay, P.files)
    say('source %s: %d files, %d replaced by %s' % (source, len(P.files), len(over), overlay or '-'))
    P.dol = dol_apply(P.dol, memory_patches(overlay))
    segs, end, _ = layout(P, over)
    L = Logical(segs)
    nclu = (end + CD - 1) // CD
    ngrp = (nclu + 63) // 64
    tmd0, game, ph = tmd_of(d)
    ph = bytearray(ph)
    disc = bytearray(d.read_raw(0, 0x50000))
    assert disc[:6] == b'S3HJ08', disc[:6]
    disc[0x40000:0x40040] = bytes(0x40)
    struct.pack_into('>II', disc, 0x40000, 1, 0x40020 >> 2)
    struct.pack_into('>II', disc, 0x40020, OUT_POFF >> 2, 0)
    tmd_size, tmd_off = struct.unpack_from('>II', ph, 0x2A4)
    tmd_off <<= 2
    h3_off, data_off = (x << 2 for x in struct.unpack_from('>II', ph, 0x2B4))
    assert (h3_off, data_off) == (0x8000, 0x20000), (h3_off, data_off)
    aes = AES(d.key)
    h3 = bytearray(0x18000)
    say('%d clusters, %d groups, data end 0x%X' % (nclu, ngrp, end))
    with open(out + '.tmp', 'wb') as f:
        f.write(disc)
        f.seek(OUT_POFF + data_off)
        for g in range(ngrp):
            n = min(64, nclu - g * 64)
            data = L.read(g * GD, GD)
            h0s, h1s, h2 = group_hashes(data)
            h3[20 * g:20 * g + 20] = sha1(h2)
            buf = bytearray()
            for c in range(n):
                s = c // 8
                hb = h0s[c] + bytes(0x14) + b''.join(h1s[s * 8:(s + 1) * 8]) + bytes(0x20) + h2 + bytes(0x20)
                ehb = aes.enc(hb, bytes(16))
                buf += ehb + aes.enc(data[c * CD:(c + 1) * CD], ehb[0x3D0:0x3E0])
            f.write(buf)
            if g % 250 == 0:
                say('  group %d / %d' % (g, ngrp))
        total = f.tell()
        struct.pack_into('>I', ph, 0x2BC, (nclu * CL) >> 2)
        tmd = bytearray(ph[tmd_off:tmd_off + tmd_size])
        struct.pack_into('>Q', tmd, 0x1EC, (end + 0x7FFF) // 0x8000 * 0x8000)
        tmd[0x1F4:0x208] = sha1(bytes(h3))
        ph[tmd_off:tmd_off + tmd_size] = fakesign(tmd)
        ph[h3_off:h3_off + 0x18000] = h3
        f.seek(OUT_POFF)
        f.write(ph)
    os.replace(out + '.tmp', out)
    h = hashlib.sha1()
    with open(out, 'rb') as f:
        while True:
            b = f.read(1 << 24)
            if not b:
                break
            h.update(b)
    say('written %s: %d bytes, sha1 %s, TMD content hash %s' % (out, total, h.hexdigest(), sha1(bytes(h3)).hex()))


def check(image, source, overlay=None):
    """decrypt the image: every hash level, H3, TMD hash + fakesign; then every file / sys part against the source"""
    aes_selftest()
    img = ISO(image)
    tmd, game, ph = tmd_of(img)
    h3 = ph[0x8000:0x20000]
    nclu = img.size // CL
    assert tmd[0x1F4:0x208] == sha1(h3), 'TMD content hash'
    assert sha1(tmd[0x140:])[0] == 0, 'fakesign'
    bad = 0
    f = img.f
    for g in range((nclu + 63) // 64):
        n = min(64, nclu - g * 64)
        f.seek(img.base + g * 64 * CL)
        raw = f.read(n * CL)
        data = bytearray(GD)
        hbs = []
        for c in range(n):
            blk = raw[c * CL:(c + 1) * CL]
            hbs.append(img.aes.dec(blk[:0x400], bytes(16)))
            data[c * CD:(c + 1) * CD] = img.aes.dec(blk[0x400:], blk[0x3D0:0x3E0])
        h0s, h1s, h2 = group_hashes(bytes(data))
        ok = sha1(h2) == h3[20 * g:20 * g + 20]
        for c in range(n):
            s = c // 8
            ok &= hbs[c][:0x26C] == h0s[c] and hbs[c][0x280:0x320] == b''.join(h1s[s * 8:(s + 1) * 8]) \
                and hbs[c][0x340:0x3E0] == h2
        bad += not ok
    say('hash groups bad:', bad)
    S = Folder(source) if os.path.isdir(source) else Partition(open_disc(source))
    over = overlay_map(overlay, S.files)
    S.dol = dol_apply(S.dol, memory_patches(overlay))
    I = Partition(img)
    diff = 0
    for name in ('boot', 'bi2', 'apploader', 'dol'):
        if getattr(I, name) != getattr(S, name):
            say('  %s DIFFERENT' % name)
            diff += 1
    src = {p: (o, s) for _, p, o, s in S.files}
    for _, path, o, s in I.files:
        if path in over:
            want_size, want = os.path.getsize(over[path]), (lambda fn=over[path]: open(fn, 'rb').read())
        else:
            so, ss = src[path]
            want_size, want = ss, (lambda so=so, ss=ss: S.read_file(so, ss))
        if s != want_size or I.read_file(o, s) != want():
            say('  %s DIFFERENT' % path)
            diff += 1
    say('files checked: %d, different: %d' % (len(I.files), diff))
    say('RESULT', 'OK' if not bad and not diff else 'FAILED')
    return not bad and not diff


def tmd(image):
    d = open_disc(image)
    t, game, _ = tmd_of(d)
    say('%s disc %s rev %d partition 0x%X TMD content hash %s' % (
        image, d.read_raw(0, 6).decode('ascii', 'replace'), d.read_raw(7, 1)[0], game, t[0x1F4:0x208].hex()))


if __name__ == '__main__':
    args = [a for a in sys.argv[1:] if not a.startswith('--')]
    opt = sys.argv[sys.argv.index('--overlay') + 1] if '--overlay' in sys.argv else None
    if opt:
        args.remove(opt)
    cmd = args[0]
    if cmd == 'build':
        build(args[1], args[2], opt)
    elif cmd == 'check':
        sys.exit(0 if check(args[1], args[2], opt) else 1)
    elif cmd == 'tmd':
        for a in args[1:]:
            tmd(a)
    else:
        sys.exit(__doc__)
