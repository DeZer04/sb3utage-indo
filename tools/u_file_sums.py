#!/usr/bin/env python3
"""Writes app/src/main/assets/file_sums.bin: the sums "Check Game Files" compares the player's files with
(FileSums.java, FileCheck.java). Sums only, no game data.

  python3.14 -X utf8 -I tools/u_file_sums.py SPEC.json --out app/src/main/assets/file_sums.bin
  python3.14 -X utf8 -I tools/u_file_sums.py --list app/src/main/assets/file_sums.bin

SPEC.json: {"games": [{"name", "folder" | "image" [, "overlay"]}], "patches": ["x.patch", ...]}
  games    the first one is the original disc; the others hold the same files with some replaced (a disc patched
           for Dolphin and the Wii). "folder": the game unpacked (Dolphin's DATA with sys/ and files/); "image": an
           ISO or RVZ (tools/u_disc_iso.py reads it); "overlay": an unpacked translation package laid over the
           original, as tools/u_disc_iso.py builds a disc from it. "name" is what the app says: "" for the original.
  patches  the released .patch files the app installs (tools/u_make_patch.py): their own entries name every file
           they write, with its SHA-1.
A new release: add its disc and its .patch, run, run tools/file_check/file_check_test.sh.

file_sums.bin, big-endian: "SB3USUM1"; u16 games, each: name (u16 + UTF-8), u64 key, u32 main.dol's sum, u32 count
of its files, u32 count of rows, then, for the first game a u32 sum per file in the disc's order, for the others rows
of u16 file number, u32 sum: the files that differ from the first game's. u16 patches, each: "<id>@<version>" (u16 +
UTF-8), then its game files and its textures, each a u32 count and rows of 5 bytes path, u32 sum, sorted by path: the
first 5 bytes of SHA-1 of the path as the .patch has it ("S3HJ08/nativeWii/...", "Textures/...").
A sum is the first 4 bytes of the file's SHA-1. A key is the first 8 bytes of SHA-1 of every file's path below files/,
a zero byte, its size (u32) in the disc's order: where a file lies is left out, so it is the same for every form the
disc is kept in (ISO, RVZ, WBFS, NKit, unpacked).
"""
import argparse
import hashlib
import json
import os
import struct
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import u_disc_iso as disc  # noqa: E402

MAGIC = b'SB3USUM1'


def sha1(b):
    return hashlib.sha1(b).digest()


def key(rows):
    h = hashlib.sha1()
    for path, size, _ in rows:
        h.update(path.encode('utf-8') + b'\0' + struct.pack('>I', size))
    return h.digest()[:8]


def files_of(part, over=None):
    """([(path, size, sum)] in the disc's order, main.dol) of a game"""
    rows, sums = [], {}
    for _, path, off, size in sorted(part.files, key=lambda f: f[2]):  # read in the order they lie
        if over and path in over:
            with open(over[path], 'rb') as f:
                data = f.read()
        else:
            # by its path when unpacked: two files may lie at the same place (an empty one before another)
            data = (open(os.path.join(part.root, 'files', path), 'rb').read() if hasattr(part, 'root')
                    else part.read_file(off, size))
        sums[path] = (len(data), sha1(data)[:4])
        if len(sums) % 2000 == 0:
            disc.say('  %d of %d' % (len(sums), len(part.files)))
    for _, path, _, _ in part.files:
        rows.append((path,) + sums[path])
    return rows


def game(spec, original, original_part):
    if 'overlay' in spec:
        over = disc.overlay_map(spec['overlay'], original_part.files)
        rows = []
        for path, size, s in original:
            if path in over:
                with open(over[path], 'rb') as f:
                    data = f.read()
                size, s = len(data), sha1(data)[:4]
            rows.append((path, size, s))
        return rows, disc.dol_apply(original_part.dol, disc.memory_patches(spec['overlay'])), None
    part = disc.Folder(spec['folder']) if 'folder' in spec else disc.Partition(disc.open_disc(spec['image']))
    return files_of(part), part.dol, part


def patch_rows(path):
    """("<id>@<version>", {path hash: sum} of its game files, the same of its textures) of a whole .patch"""
    rows, textures = {}, {}
    with open(path, 'rb') as f:
        if f.read(8) != b'SB3UPAT1':
            raise SystemExit('%s: not a .patch' % path)
        n, = struct.unpack('>I', f.read(4))
        head = json.loads(f.read(n).decode('utf-8'))
        if head.get('update_from'):
            raise SystemExit('%s: an update; give the whole patch' % path)
        text = lambda: f.read(struct.unpack('>H', f.read(2))[0]).decode('utf-8')   # noqa: E731
        for _ in range(head['files']):
            out = text()
            text()
            f.read(1 + 4 + 20 + 4)
            digest = f.read(20)
            f.seek(struct.unpack('>I', f.read(4))[0], 1)
            k = sha1(out.encode('utf-8'))[:5]
            if k in rows or k in textures:
                raise SystemExit('%s: two paths with the hash %s' % (path, k.hex()))
            (textures if out.startswith('Textures/') else rows)[k] = digest[:4]
        if f.read(8) != b'SB3UEND1':
            raise SystemExit('%s: cut short' % path)
    return '%s@%s' % (head['id'], head['version']), rows, textures


def text(s):
    b = s.encode('utf-8')
    return struct.pack('>H', len(b)) + b


def build(spec, out):
    games, original, part = [], None, None
    for g in spec['games']:
        disc.say('game "%s"' % g['name'])
        rows, dol, p = game(g, original, part)
        if original is None:
            original, part = rows, p
            body = b''.join(s for _, _, s in rows)
            count = len(rows)
        else:
            if [r[0] for r in rows] != [r[0] for r in original]:
                raise SystemExit('"%s" does not hold the same files as the original' % g['name'])
            differ = [(i, r[2]) for i, (r, o) in enumerate(zip(rows, original)) if r[2] != o[2]]
            body = b''.join(struct.pack('>H', i) + s for i, s in differ)
            count = len(differ)
        disc.say('  key %s, %d files, %d rows' % (key(rows).hex(), len(rows), count))
        games.append(text(g['name']) + key(rows) + sha1(dol)[:4] + struct.pack('>II', len(rows), count) + body)
    patches = []
    for path in spec['patches']:
        tag, rows, textures = patch_rows(path)
        disc.say('patch %s: %d game files, %d textures' % (tag, len(rows), len(textures)))
        patches.append(text(tag) + b''.join(struct.pack('>I', len(r)) + b''.join(k + r[k] for k in sorted(r))
                                            for r in (rows, textures)))
    data = (MAGIC + struct.pack('>H', len(games)) + b''.join(games) + struct.pack('>H', len(patches)) + b''.join(patches))
    with open(out, 'wb') as f:
        f.write(data)
    disc.say('%s: %d bytes' % (out, len(data)))


def show(path):
    with open(path, 'rb') as f:
        d = f.read()
    if d[:8] != MAGIC:
        raise SystemExit('not a list of sums')
    p = 8

    def take(form):
        nonlocal p
        v = struct.unpack_from(form, d, p)
        p += struct.calcsize(form)
        return v

    def name():
        nonlocal p
        n, = take('>H')
        p += n
        return d[p - n:p].decode('utf-8')
    for i in range(take('>H')[0]):
        n = name()
        k, dol, files, rows = take('>8sIII')
        p += rows * (6 if i else 4)
        print('game "%s": key %s, main.dol %08x, %d files, %d rows' % (n, k.hex(), dol, files, rows))
    for _ in range(take('>H')[0]):
        n = name()
        rows, = take('>I')
        p += rows * 9
        textures, = take('>I')
        p += textures * 9
        print('patch %s: %d game files, %d textures' % (n, rows, textures))
    if p != len(d):
        raise SystemExit('%d bytes left over' % (len(d) - p))


if __name__ == '__main__':
    a = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    a.add_argument('spec', nargs='?')
    a.add_argument('--out')
    a.add_argument('--list')
    a = a.parse_args()
    if a.list:
        show(a.list)
    else:
        with open(a.spec, encoding='utf-8') as f:
            build(json.load(f), a.out)
