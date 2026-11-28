#!/usr/bin/env python3
"""Disc patch for Sengoku Basara 3 Utage (Wii, S3HJ08): the player's own dump (RVZ or ISO) + this patch -> the
translated disc image (ISO) for Dolphin and the Wii, byte-identical to a reference image of tools/u_disc_iso.py.
Applied by the web patcher (docs/patcher, disc/engine.js) and the Android patcher app (WiiPatcher.java), the same
engine as the Basara 2 Heroes Wii patch.

  python3.14 -I tools/u_make_disc_patch.py --source SRC[,SRC2...] --ref REF.iso --version V --name NAME \
      [--from V0] [--package PKG.patch,...] --out OUT.patch

  --source  the disc image(s) the patch goes on: the original dump for a full patch; the previous release's image
            for an updater. With several, a file that differs between them ships whole (so the result is the same
            from any of them), and each one's TMD content hash is accepted by the patchers' source check.
  --ref     the result (u_disc_iso.py build): its TMD, H3 table, size and SHA-1 go into the patch.
  --package SB3UPAT1 packages (tools/u_make_patch.py) whose VCDIFF deltas are reused when an entry's source and
            result SHA-1 match; other changed files get xdelta3 -e -9 -S none -A, or ship whole if that is smaller.
  --from    the version an updater expects (named in the patchers' messages).
  --src-label what the patch goes on, for the patchers' "wrong game file" message ("dump asli S3HJ08 ...").

Format: b'BSR2WII3', u32 LE manifest length, manifest JSON, u32 TMD length, TMD, u32 H3 length, H3, then one
zlib stream of the payloads in disc order: main.dol ranges (manifest 'dol': [offset, length]), then per manifest
'stream' entry ['whole', path] the whole file, or ['xdelta', path] a VCDIFF against the source's file
('xdelta': {path: [result size, VCDIFF length]}). Version 2 (Basara 2 Heroes) also has ['afs', path] entries.
'src_tmd' lists the accepted sources (TMD content hash of the game partition); 'game' the disc ID.
Nothing in the patch comes from the game itself except the deltas' literal bytes.
"""
import argparse
import hashlib
import json
import os
import struct
import subprocess
import sys
import tempfile
import zlib

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from u_disc_iso import Partition, open_disc, tmd_of  # noqa: E402

XDELTA = os.environ.get('XDELTA3', r'F:\basara_work\tools\xdelta_dl\xdelta3-3.1.0-x86_64.exe')
CHUNK = 1 << 24


def say(*a):
    print(*a, flush=True)


def file_sha(P, off, size):
    h = hashlib.sha1()
    for a in range(0, size, CHUNK):
        h.update(P.read_file(off + a, min(CHUNK, size - a)))
    return h.digest()


def digests(P, label):
    """{path: (size, sha1)} of every file of a partition"""
    out = {}
    for n, (_, path, off, size) in enumerate(sorted(P.files, key=lambda t: t[2]), 1):    # disc order: reads go forward
        out[path] = (size, file_sha(P, off, size))
        if n % 4000 == 0:
            say('  %s: %d / %d files hashed' % (label, n, len(P.files)))
    return out


def fst_shape(fst):
    """the FST without file offsets / sizes: names, folders, order"""
    b = bytearray(fst)
    n, = struct.unpack_from('>I', fst, 8)
    for i in range(1, n):
        if not b[12 * i]:
            b[12 * i + 4:12 * i + 12] = bytes(8)
    return bytes(b)


def package_deltas(paths):
    """{(source sha1, result sha1): (file, payload offset, payload length)} of SB3UPAT1 VCDIFF entries"""
    out = {}
    for p in paths:
        f = open(p, 'rb')
        assert f.read(8) == b'SB3UPAT1', p
        hl, = struct.unpack('>I', f.read(4))
        header = json.loads(f.read(hl))
        for _ in range(header['files']):
            n, = struct.unpack('>H', f.read(2))
            f.read(n)
            n, = struct.unpack('>H', f.read(2))
            f.read(n)
            kind, _ = struct.unpack('>BI', f.read(5))
            ssha = f.read(20)
            f.read(4)
            dsha = f.read(20)
            plen, = struct.unpack('>I', f.read(4))
            if kind == 0:
                out[(ssha, dsha)] = (f, f.tell(), plen)
            f.seek(plen, 1)
    return out


def main():
    ap = argparse.ArgumentParser(description=__doc__.split('\n')[0])
    ap.add_argument('--source', required=True)
    ap.add_argument('--ref', required=True)
    ap.add_argument('--version', required=True)
    ap.add_argument('--name', required=True)
    ap.add_argument('--from', dest='frm')
    ap.add_argument('--package', default='')
    ap.add_argument('--src-label')
    ap.add_argument('--out', required=True)
    a = ap.parse_args()

    srcs = [open_disc(s) for s in a.source.split(',')]
    ref = open_disc(a.ref)
    SP = [Partition(d) for d in srcs]
    R = Partition(ref)
    for P in SP:                                       # the patchers copy these from the player's disc
        assert (P.boot, P.bi2, P.apploader) == (R.boot, R.bi2, R.apploader), 'boot/bi2/apploader differ'
        assert len(P.dol) == len(R.dol), 'main.dol size'
        assert fst_shape(P.fst) == fst_shape(R.fst), 'the file system differs (files added, removed or renamed)'
    for P in SP[1:]:
        assert P.dol == SP[0].dol, 'main.dol differs between the sources'
    src_tmd = []
    for d in srcs:
        t, _, _ = tmd_of(d)
        src_tmd.append(t[0x1F4:0x208].hex())
    game = ref.read_raw(0, 6).decode('ascii')
    for d in srcs:
        assert d.read_raw(0, 6).decode('ascii') == game, 'disc ID'

    man = {'format': 3, 'game': game, 'name': a.name, 'version': a.version, 'src_tmd': src_tmd,
           'dol': [], 'stream': [], 'whole': {}, 'xdelta': {}, 'afs': {}}
    if a.frm:
        man['from'] = a.frm
    if a.src_label:
        man['src_label'] = a.src_label
    payloads = []
    # main.dol: changed ranges (first in the stream)
    da, db = SP[0].dol, R.dol
    k = 0
    while k < len(da):
        if da[k] != db[k]:
            e = k
            while e < len(da) and da[e:e + 16] != db[e:e + 16]:
                e += 1
            man['dol'].append([k, e - k])
            payloads.append(db[k:e])
            k = e
        else:
            k += 1

    say('hashing the files of %d source(s) and the reference...' % len(SP))
    sd = [digests(P, 'source %d' % i) for i, P in enumerate(SP)]
    rd = digests(R, 'reference')
    deltas = package_deltas([p for p in a.package.split(',') if p])
    say('package deltas available: %d' % len(deltas))
    tmp = tempfile.mkdtemp()
    src_files = {p: (o, s) for _, p, o, s in SP[0].files}
    ref_files = {p: (o, s) for _, p, o, s in R.files}
    n_whole = n_delta = n_pkg = 0
    for _, path, off, size in sorted(SP[0].files, key=lambda t: t[2]):     # the order the patchers read them
        target = rd[path]
        if all(d[path] == target for d in sd):
            continue                                                       # read from the player's disc
        assert path.isascii(), '%r: the patchers match FST names byte for byte (Latin-1)' % path
        ro, rs = ref_files[path]
        new = R.read_file(ro, rs)
        assert hashlib.sha1(new).digest() == target[1]
        same_src = all(d[path] == sd[0][path] for d in sd) and rs > 0     # an empty result ships whole
        payload = None
        if same_src:
            hit = deltas.get((sd[0][path][1], target[1]))
            if hit:
                f, pos, plen = hit
                f.seek(pos)
                payload = zlib.decompress(f.read(plen))
                n_pkg += 1
            else:
                so, ss = src_files[path]
                old = SP[0].read_file(so, ss)
                po, pn, pd = (os.path.join(tmp, x) for x in ('old', 'new', 'delta'))
                open(po, 'wb').write(old)
                open(pn, 'wb').write(new)
                subprocess.run([XDELTA, '-e', '-9', '-S', 'none', '-A', '-f', '-s', po, pn, pd], check=True,
                               stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                d = open(pd, 'rb').read()
                if len(zlib.compress(d, 6)) < len(zlib.compress(new, 6)):
                    payload = d
        if payload is not None:
            man['xdelta'][path] = [rs, len(payload)]
            man['stream'].append(['xdelta', path])
            payloads.append(payload)
            n_delta += 1
        else:
            man['whole'][path] = rs
            man['stream'].append(['whole', path])
            payloads.append(new)
            n_whole += 1
    # TMD and H3 of the reference image
    tmd, game_off, ph = tmd_of(ref)
    data_size = struct.unpack_from('>I', ph, 0x2BC)[0] << 2
    ngrp = (data_size // 0x8000 + 63) // 64
    h3 = ph[0x8000:0x8000 + 20 * ngrp]
    h = hashlib.sha1()
    with open(a.ref, 'rb') as f:
        while True:
            b = f.read(CHUNK)
            if not b:
                break
            h.update(b)
    man['data_size'] = data_size
    man['poff'] = game_off
    man['iso'] = [os.path.getsize(a.ref), h.hexdigest()]
    blob = json.dumps(man, separators=(',', ':'), ensure_ascii=False).encode('utf-8')
    z = zlib.compressobj(9)
    with open(a.out + '.tmp', 'wb') as f:
        f.write(b'BSR2WII3' + struct.pack('<I', len(blob)) + blob + struct.pack('<I', len(tmd)) + tmd +
                struct.pack('<I', len(h3)) + h3)
        for p in payloads:
            for i in range(0, len(p), 1 << 22):
                f.write(z.compress(p[i:i + (1 << 22)]))
        f.write(z.flush())
    os.replace(a.out + '.tmp', a.out)
    sha = hashlib.sha256(open(a.out, 'rb').read()).hexdigest()
    say('%s: %d bytes, sha256 %s' % (a.out, os.path.getsize(a.out), sha))
    say('  %d files changed: %d VCDIFF (%d from the package), %d whole; dol ranges %d; sources %s' % (
        n_delta + n_whole, n_delta, n_pkg, n_whole, len(man['dol']), src_tmd))
    say('  result: %d bytes, sha1 %s' % tuple(man['iso']))


if __name__ == '__main__':
    main()
