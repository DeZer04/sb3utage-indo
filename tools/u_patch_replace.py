#!/usr/bin/env python3
"""Makes a new version of a launcher .patch with some game files replaced.

python -I tools/u_patch_replace.py BASE.patch --original F:/utage/extracted/DATA --version 1.3.1 \
    --replace nativeWii/movie/op016_01.mo=NEW.mo [--replace ...] --out OUT.patch

The base patch's entries are copied as they are (byte for byte), except each replaced file: its entry is
made again from the new file the way tools/u_make_patch.py makes one (a VCDIFF against the original
disc's file, or the whole file when that is not smaller). A replaced path the base does not have is added.
The header keeps the base's format, id, name, description and textures; files and bytes are counted again.
"""
import argparse
import hashlib
import json
import shutil
import struct
import sys
import tempfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import u_make_patch  # noqa: E402


def read_entries(f, count):
    """The base's entries as (output path, raw bytes of the whole entry, result size)."""
    entries = []
    for _ in range(count):
        fixed = f.read(2)
        path = f.read(struct.unpack('>H', fixed)[0])
        n = f.read(2)
        disc = f.read(struct.unpack('>H', n)[0])
        meta = f.read(1 + 4 + 20 + 4 + 20)
        length = f.read(4)
        payload = f.read(struct.unpack('>I', length)[0])
        result_size = struct.unpack('>I', meta[25:29])[0]
        entries.append((path.decode('utf-8'), fixed + path + n + disc + meta + length + payload, result_size))
    return entries


def main():
    ap = argparse.ArgumentParser(description=__doc__.split('\n')[0])
    ap.add_argument('base', type=Path)
    ap.add_argument('--original', required=True, type=Path, help='the unpacked original game (sys/, files/)')
    ap.add_argument('--version', required=True)
    ap.add_argument('--replace', action='append', required=True, metavar='nativeWii/PATH=FILE',
                    help='a game file under nativeWii/ and the new file for it')
    ap.add_argument('--out', required=True, type=Path)
    a = ap.parse_args()

    replacements = {}
    for item in a.replace:
        rel, _, file = item.partition('=')
        rel = rel.replace('\\', '/')
        if not rel.startswith('nativeWii/') or not file or not Path(file).is_file():
            sys.exit('--replace %s: want nativeWii/PATH=an existing file' % item)
        replacements['S3HJ08/' + rel] = Path(file)

    with open(a.base, 'rb') as f:
        if f.read(8) != b'SB3UPAT1':
            sys.exit('%s: not a SB3UPAT1 patch' % a.base)
        header = json.loads(f.read(struct.unpack('>I', f.read(4))[0]).decode('utf-8'))
        entries = read_entries(f, header['files'])
        if f.read(8) != b'SB3UEND1' or struct.unpack('>I', f.read(4))[0] != header['files']:
            sys.exit('%s: bad trailer' % a.base)

    # u_make_patch.encode wants the new file inside a package tree: S3HJ08/nativeWii/<rel>.
    tmp = Path(tempfile.mkdtemp())
    made = {}
    try:
        for out, file in replacements.items():
            rel = Path(out[len('S3HJ08/nativeWii/'):])
            staged = tmp / 'pkg' / rel
            staged.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(file, staged)
            rel_, disc, kind, ssize, ssha, dsize, dsha, payload = u_make_patch.encode((staged, rel, a.original, str(tmp)))
            o = out.encode('utf-8')
            d = disc.encode('utf-8')
            raw = (struct.pack('>H', len(o)) + o + struct.pack('>H', len(d)) + d +
                   struct.pack('>BI', kind, ssize) + ssha + struct.pack('>I', dsize) + dsha +
                   struct.pack('>I', len(payload)) + payload)
            made[out] = (raw, dsize, kind)
            print('%s: %s, %d bytes -> %.2f MB entry' % (out, 'VCDIFF' if kind == 0 else 'whole file', dsize,
                                                         len(raw) / 1e6))
    finally:
        shutil.rmtree(tmp, ignore_errors=True)

    out_entries = []
    for path, raw, size in entries:
        if path in made:
            raw, size, _ = made.pop(path)
        out_entries.append((path, raw, size))
    for path, (raw, size, _) in made.items():  # new files
        out_entries.append((path, raw, size))
    header.update({'version': a.version, 'files': len(out_entries), 'bytes': sum(e[2] for e in out_entries)})
    hb = json.dumps(header, ensure_ascii=False).encode('utf-8')
    a.out.parent.mkdir(parents=True, exist_ok=True)
    part = a.out.with_name(a.out.name + '.part')
    with open(part, 'wb') as f:
        f.write(b'SB3UPAT1' + struct.pack('>I', len(hb)) + hb)
        for _, raw, _ in out_entries:
            f.write(raw)
        f.write(b'SB3UEND1' + struct.pack('>I', len(out_entries)))
    part.replace(a.out)
    sha = hashlib.sha256(a.out.read_bytes()).hexdigest()
    print('%s: %s %s, %d files, %.1f MB (installed %.1f MB), sha256 %s' % (
        a.out, header['id'], a.version, len(out_entries), a.out.stat().st_size / 1e6, header['bytes'] / 1e6, sha))


if __name__ == '__main__':
    main()
