#!/usr/bin/env python3
"""Writes a translation patch's texture base map: the texture names only the original disc has, and those only the
patch has. The app ships one per patch version (app/src/main/assets/texture_bases/<id>@<version>.bin) and warns
when a ticked texture mod was made for the other base (TextureBase.java).

python -I tools/u_texture_basemap.py --original F:/utage/extracted/DATA --patched <S3HJ08 folder> [--patched ...] \
    --utage-tools F:/utage/tools --id full --version 1.4.0 --out app/src/main/assets/texture_bases \
    [--xxh64-dll <xxh64.dll>] [--jobs 6] [--text]

A Dolphin texture pack names each file after the texture it replaces: tex1_<w>x<h>_<texture hash>[_<palette
hash>]_<format>, the hashes being XXH64 of the texture's data and of the palette entries it reaches. The patch
redraws many UI textures, so their names change: a pack made on the original disc (Dolphin packs for S3HJ08) misses
them on the patch, and one made on the patch misses them on the disc. The names are computed for every texture of
every archive (modmap.dolphin_name, as tools/u_rehash_textures.py does) on the disc and on the patched game, then
kept: the names the original disc has and the patched game nowhere (a pack made on the disc misses them there), and
the names the patched game has and the disc nowhere. Names are lower case, without _m (the app matches with and
without it). --patched may be given more than once: the layers of one version, top first (a file is taken from the
first layer that has it), e.g. the 1.4.0 overlay, then the 1.3.2 package it was laid on. Archives the patch leaves
alone are read from the disc.

The app's file, <id>@<version>.bin: "SB3UTB1" and a line feed, u32 count of disc-only names, u32 count of patch-only
names (big-endian), then each set as sorted u64 (big-endian): the first 8 bytes of SHA-1 of the name
"tex1_<w>x<h>_<hash>[_<palette hash>]_<format>" (TextureBase.java hashes a pack's names the same way). --text also
writes <id>@<version>.txt with the names ("-name" disc only, "+name" patch only).

--xxh64-dll: a DLL exporting uint64_t xxh64(const void*, size_t, uint64_t) (the pure-Python hash of utage/tools
takes hours for every texture of the game); without it the xxhash module is used when installed.
"""
import argparse
import ctypes
import hashlib
import os
import re
import struct
import sys
from multiprocessing import Pool

TOOLS = None
DLL = None
MAGIC = b'SB3UTB1' + bytes([10])
NL = chr(10)


def load_tools(path, dll):
    global TOOLS, DLL
    if TOOLS is None:
        sys.path.insert(0, path)
        import arc
        import gxtex
        import modmap
        if dll:
            DLL = ctypes.CDLL(dll)
            DLL.xxh64.restype = ctypes.c_uint64
            DLL.xxh64.argtypes = [ctypes.c_char_p, ctypes.c_size_t, ctypes.c_uint64]
            modmap.xxh64 = lambda data, seed=0: DLL.xxh64(bytes(data), len(data), seed)
        else:
            try:
                import xxhash
                modmap.xxh64 = lambda data, seed=0: xxhash.xxh64_intdigest(bytes(data), seed)
            except ImportError:
                pass
        TOOLS = (arc, gxtex, modmap)
    return TOOLS


KEY_RE = re.compile(r'^tex1_(\d+x\d+)(?:_m)?_(.+)$')


def key(dolphin_name):
    """TextureNames.key's form: tex1_<w>x<h>_<hash>[_<palette hash>]_<format>, lower case, no _m."""
    m = KEY_RE.match(dolphin_name)
    return ('tex1_' + m.group(1) + '_' + m.group(2)).lower() if m else dolphin_name.lower()


def h64(name):
    return struct.unpack('>Q', hashlib.sha1(name.encode('utf-8')).digest()[:8])[0]


def names_in(path, tools):
    """The keys of every texture in one archive (empty when it holds none or can't be read)."""
    arc, gxtex, modmap = tools
    try:
        heads = arc.read_names(path)
    except OSError:
        return set()
    if not any(h == modmap.TEX_TYPE for _, h in heads):
        return set()
    _, entries = arc.read_arc(path)
    by = {(e.name, e.type_hash): e for e in entries}
    out = set()
    for e in entries:
        if e.type_hash != modmap.TEX_TYPE:
            continue
        try:
            t = gxtex.Tex0(e.data)
            pe = by.get((e.name, modmap.PLT_TYPE))
            out.add(key(modmap.dolphin_name(t, gxtex.Plt0(pe.data) if pe else None)))
        except Exception:  # an entry the readers don't know: the game can't draw it as a texture either
            continue
    return out


def scan(job):
    rel, original, patched, tools_path, dll = job
    tools = load_tools(tools_path, dll)
    before = names_in(os.path.join(original, rel), tools)
    if patched is None:
        return rel, before, None
    return rel, before, names_in(patched, tools)


def main():
    ap = argparse.ArgumentParser(description=__doc__.split(NL)[0])
    ap.add_argument('--original', required=True, help='the unpacked original game (sys/, files/)')
    ap.add_argument('--patched', required=True, action='append',
                    help="a layer of the patched game: its S3HJ08 folder (nativeWii/...), top layer first")
    ap.add_argument('--utage-tools', required=True)
    ap.add_argument('--id', required=True, help='the patch id (patches.json), e.g. full')
    ap.add_argument('--version', required=True)
    ap.add_argument('--out', required=True, help='the folder the map goes to (<id>@<version>.bin)')
    ap.add_argument('--xxh64-dll')
    ap.add_argument('--jobs', type=int, default=6)
    ap.add_argument('--text', action='store_true', help='also write the names as text (<id>@<version>.txt)')
    a = ap.parse_args()

    game = os.path.join(a.original, 'files', 'nativeWii')
    layers = [os.path.join(p, 'nativeWii') for p in a.patched]
    rels = sorted(os.path.relpath(os.path.join(dp, f), game).replace(os.sep, '/')
                  for dp, _, fn in os.walk(game) for f in fn if f.endswith('.arc'))

    def patched_path(rel):
        for layer in layers:
            p = os.path.join(layer, rel)
            if os.path.isfile(p):
                return p
        return None

    jobs = [(rel, game, patched_path(rel), a.utage_tools, a.xxh64_dll) for rel in rels]
    untouched, disc_changed, patch_changed = set(), set(), set()
    patched_arcs = 0
    with Pool(a.jobs) as pool:
        for i, (rel, before, after) in enumerate(pool.imap_unordered(scan, jobs, chunksize=8)):
            if after is None:
                untouched |= before
            else:
                patched_arcs += 1
                disc_changed |= before - after
                patch_changed |= after - before
                untouched |= before & after
            if i % 500 == 0:
                print(i, '/', len(jobs), flush=True)
    disc_only = sorted(disc_changed - untouched - patch_changed)
    patch_only = sorted(patch_changed - untouched - disc_changed)

    os.makedirs(a.out, exist_ok=True)
    base = os.path.join(a.out, '%s@%s' % (a.id, a.version))
    disc_h, patch_h = sorted({h64(n) for n in disc_only}), sorted({h64(n) for n in patch_only})
    with open(base + '.bin', 'wb') as f:
        f.write(MAGIC + struct.pack('>II', len(disc_h), len(patch_h)))
        f.write(b''.join(struct.pack('>Q', x) for x in disc_h))
        f.write(b''.join(struct.pack('>Q', x) for x in patch_h))
    if a.text:
        with open(base + '.txt', 'w', encoding='utf-8', newline=NL) as f:
            f.write('# Texture base map of %s %s against the original S3HJ08 disc (tools/u_texture_basemap.py).%s'
                    '# -name: only the disc has it; +name: only this patch has it.%s' % (a.id, a.version, NL, NL))
            f.writelines('-' + n + NL for n in disc_only)
            f.writelines('+' + n + NL for n in patch_only)
    print('%d archives, %d patched: %d names only on the disc, %d only on the patch -> %s.bin'
          % (len(rels), patched_arcs, len(disc_only), len(patch_only), base))


if __name__ == '__main__':
    main()
