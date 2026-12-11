"""MT Framework ARC v7 (Wii, big-endian), member level, as docs/sb3umod-spec.md uses it.

    header : "\\0CRA" | u16 version | u16 count
    entry  : name[64] (latin-1, backslashes) | u32 type hash | u32 stored size | u32 (size << 3 | flags) | u32 offset
    data   : one zlib stream per member (a few are stored as is: stored size == size, no zlib header)

A member's identity is (name, type). Untouched members keep their stored stream byte for byte when an ARC is
rebuilt; touched members are deflated again. Trailing padding after the last stream is ignored on read and never
written.
"""
import struct
import zlib

MAGIC = b'\0CRA'
ENTRY = 80


class ArcError(ValueError):
    pass


class Member:
    """One ARC member. `raw` is the stored stream (None once the data was replaced), `data` the decompressed bytes
    (inflated on first use)."""
    __slots__ = ('name', 'type', 'flags', 'size', 'raw', '_data')

    def __init__(self, name, type_hash, flags, data=None, raw=None, size=None):
        self.name = name
        self.type = type_hash
        self.flags = flags
        self.raw = raw
        self._data = data
        self.size = len(data) if data is not None else size

    @property
    def key(self):
        return (self.name, self.type)

    @property
    def data(self):
        if self._data is None:
            self._data = inflate_member(self.raw, self.size, self.name)
        return self._data

    def set_data(self, data, flags=None):
        self._data = bytes(data)
        self.size = len(data)
        self.raw = None
        if flags is not None:
            self.flags = flags

    def __repr__(self):
        return f'Member({self.name!r}, {self.type:08x}, flags={self.flags}, size={self.size})'


def key_str(name, type_hash):
    """'name:type' as mod.json's `after` writes it."""
    return f'{name}:{type_hash:08x}'


def inflate_member(raw, size, name='?'):
    if len(raw) == size and not (len(raw) >= 2 and raw[0] == 0x78 and (raw[0] * 256 + raw[1]) % 31 == 0):
        return bytes(raw)                       # stored without compression
    try:
        data = zlib.decompress(raw)
    except zlib.error:
        if len(raw) == size:
            return bytes(raw)
        raise ArcError(f'member {name}: stream is not zlib')
    if len(data) != size:
        raise ArcError(f'member {name}: {len(data)} bytes inflated, table says {size}')
    return data


def _table(d):
    if len(d) < 8 or d[:4] != MAGIC:
        raise ArcError('not an MT ARC (magic)')
    ver, cnt = struct.unpack_from('>HH', d, 4)
    if len(d) < 8 + cnt * ENTRY:
        raise ArcError('ARC table cut short')
    out = []
    for i in range(cnt):
        o = 8 + i * ENTRY
        name = d[o:o + 64].split(b'\0')[0].decode('latin-1')
        h, cs, ds, off = struct.unpack_from('>IIII', d, o + 64)
        out.append((name, h, cs, ds >> 3, ds & 7, off))
    return ver, out


class Arc:
    def __init__(self, version=7, members=None):
        self.version = version
        self.members = members if members is not None else []

    @classmethod
    def parse(cls, d):
        d = bytes(d)
        ver, tbl = _table(d)
        ms = []
        for name, h, cs, size, flags, off in tbl:
            if off + cs > len(d):
                raise ArcError(f'member {name}: stream past the end of the file')
            ms.append(Member(name, h, flags, raw=d[off:off + cs], size=size))
        return cls(ver, ms)

    @classmethod
    def read(cls, path):
        with open(path, 'rb') as f:
            return cls.parse(f.read())

    def find(self, name, type_hash):
        for i, m in enumerate(self.members):
            if m.name == name and m.type == type_hash:
                return i
        return -1

    def get(self, name, type_hash):
        i = self.find(name, type_hash)
        return self.members[i] if i >= 0 else None

    def build(self, level=9):
        cnt = len(self.members)
        head = bytearray(MAGIC + struct.pack('>HH', self.version, cnt))
        blobs = []
        off = 8 + cnt * ENTRY
        for m in self.members:
            comp = m.raw if m.raw is not None else zlib.compress(m.data, level)
            nm = m.name.encode('latin-1')
            if len(nm) >= 64:
                raise ArcError(f'member name too long: {m.name}')
            if m.size >= 1 << 29:
                raise ArcError(f'member too large: {m.name}')
            head += nm.ljust(64, b'\0')
            head += struct.pack('>IIII', m.type, len(comp), (m.size << 3) | (m.flags & 7), off)
            blobs.append(comp)
            off += len(comp)
        return bytes(head) + b''.join(blobs)


def read_table(path):
    """(version, [(name, type, stored_size, size, flags, offset)]) without reading the streams."""
    with open(path, 'rb') as f:
        head = f.read(8)
        if head[:4] != MAGIC:
            raise ArcError(f'{path}: not an MT ARC')
        cnt = struct.unpack('>H', head[6:8])[0]
        return _table(head + f.read(cnt * ENTRY))


def read_member(path, name, type_hash):
    """Decompressed bytes of one member (None if absent), reading only its stream."""
    _, tbl = read_table(path)
    for nm, h, cs, size, flags, off in tbl:
        if nm == name and h == type_hash:
            with open(path, 'rb') as f:
                f.seek(off)
                return inflate_member(f.read(cs), size, nm)
    return None
