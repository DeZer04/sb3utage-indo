#!/usr/bin/env python3
"""Makes a small update .patch: what a player with OLD installed needs to have NEW.

python -I tools/u_patch_update.py OLD.patch NEW.patch --out UPDATE.patch

Both are full patches of the same id. The update holds only NEW's entries whose file is new or whose
result differs from OLD's (by size and SHA-1), copied byte for byte, and names the files OLD has that
NEW does not ("removed"). Header format 3, with "update_from" (OLD's version) and NEW's totals
("total_files", "total_bytes") for the installed marker. The app (GamePatch.java) installs it only over
OLD's version of that patch, writes the entries, deletes the removed files and keeps every other file;
apps before format 3 refuse it ("needs a newer SB3 UTAGE:INDO") instead of taking it for a whole patch
and pruning everything it does not list.
"""
import argparse
import hashlib
import json
import struct
import sys
from pathlib import Path


def read(path):
    with open(path, 'rb') as f:
        if f.read(8) != b'SB3UPAT1':
            sys.exit('%s: not a SB3UPAT1 patch' % path)
        header = json.loads(f.read(struct.unpack('>I', f.read(4))[0]).decode('utf-8'))
        if not 1 <= header.get('format', 0) <= 2:
            sys.exit('%s: format %s is not a whole patch' % (path, header.get('format')))
        entries = []
        for _ in range(header['files']):
            fixed = f.read(2)
            out = f.read(struct.unpack('>H', fixed)[0])
            n = f.read(2)
            disc = f.read(struct.unpack('>H', n)[0])
            meta = f.read(1 + 4 + 20 + 4 + 20)
            length = f.read(4)
            payload = f.read(struct.unpack('>I', length)[0])
            result = meta[25:49]  # u32 size + SHA-1
            entries.append((out.decode('utf-8'), result, fixed + out + n + disc + meta + length + payload))
        if f.read(8) != b'SB3UEND1' or struct.unpack('>I', f.read(4))[0] != header['files']:
            sys.exit('%s: bad trailer' % path)
    return header, entries


def main():
    ap = argparse.ArgumentParser(description=__doc__.split('\n')[0])
    ap.add_argument('old', type=Path)
    ap.add_argument('new', type=Path)
    ap.add_argument('--out', required=True, type=Path)
    a = ap.parse_args()

    old_header, old_entries = read(a.old)
    new_header, new_entries = read(a.new)
    if old_header['id'] != new_header['id']:
        sys.exit('ids differ: %s, %s' % (old_header['id'], new_header['id']))
    if old_header['version'] == new_header['version']:
        sys.exit('both are version %s' % new_header['version'])
    old_results = {out: result for out, result, _ in old_entries}
    changed = [(out, raw) for out, result, raw in new_entries if old_results.get(out) != result]
    new_outputs = {out for out, _, _ in new_entries}
    removed = sorted(out for out in old_results if out not in new_outputs)
    if not changed and not removed:
        sys.exit('nothing differs')

    header = dict(new_header)
    header.update({
        'format': 3, 'update_from': old_header['version'],
        'files': len(changed),
        'total_files': new_header['files'], 'total_bytes': new_header['bytes'],
        'removed': removed,
    })
    # Bytes this update writes (the result sizes of its entries).
    written = 0
    for out, raw in changed:
        p = 2 + len(out.encode('utf-8'))
        p += 2 + struct.unpack('>H', raw[p:p + 2])[0]
        written += struct.unpack('>I', raw[p + 1 + 4 + 20:p + 1 + 4 + 20 + 4])[0]
    header['bytes'] = written
    hb = json.dumps(header, ensure_ascii=False).encode('utf-8')
    a.out.parent.mkdir(parents=True, exist_ok=True)
    part = a.out.with_name(a.out.name + '.part')
    with open(part, 'wb') as f:
        f.write(b'SB3UPAT1' + struct.pack('>I', len(hb)) + hb)
        for _, raw in changed:
            f.write(raw)
        f.write(b'SB3UEND1' + struct.pack('>I', len(changed)))
    part.replace(a.out)
    sha = hashlib.sha256(a.out.read_bytes()).hexdigest()
    print('%s: %s %s -> %s, %d files changed (%s), %d removed, %.2f MB, sha256 %s' % (
        a.out, new_header['id'], old_header['version'], new_header['version'], len(changed),
        ', '.join(out for out, _ in changed[:5]) + (' ...' if len(changed) > 5 else ''), len(removed),
        a.out.stat().st_size / 1e6, sha))


if __name__ == '__main__':
    main()
