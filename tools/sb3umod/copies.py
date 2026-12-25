"""The game's own pieces out of a .sb3umod package: an added member that is byte for byte one of the game's is named (`copy`,
docs/sb3umod-spec.md) instead of carried, and the app takes it from the player's disc.

  python -I -X utf8 tools/sb3umod/copies.py make  PKG --out NEW    the package in that form (format_version 5), and checks it.
                                                                   Before discs.py or after it, always before it is signed
  python -I -X utf8 tools/sb3umod/copies.py check PKG...           names the pieces of the game that a package still carries;
                                                                   exit code 1 when there are some

--orig ROOT (or SB3U_ORIG) is the original disc's files/ folder, --discs DIR (or SB3U_DISCS) the released translated discs, as
for discs.py: a piece is only taken from where it is the same on every one of them. --index FILE keeps the list of the disc's
members for the next time (made when it isn't there; it takes a minute or two).
"""
import argparse
import hashlib
import json
import os
import sys
import time
import zipfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import discs   # noqa: E402
import modpkg  # noqa: E402
import mtarc   # noqa: E402


def sha1(b):
    return hashlib.sha1(b).hexdigest()


def index(orig, file=None):
    """[(disc path, member name, type, size)] of every ARC on the disc, in the order of the paths."""
    if file and os.path.isfile(file):
        with open(file, encoding='utf-8') as f:
            return [(p, n, int(t, 16), int(s)) for p, n, t, s in (x.rstrip('\n').split('\t') for x in f)]
    out = []
    for folder, sub, names in os.walk(os.path.join(orig, 'nativeWii')):
        sub.sort()
        for name in sorted(names):
            if name.endswith('.arc'):
                p, seen = os.path.join(folder, name), set()
                try:
                    table = mtarc.read_table(p)[1]
                except mtarc.ArcError:
                    continue
                for t in table:
                    if (t[0], t[1]) not in seen:       # (a second one of the same name is never found)
                        seen.add((t[0], t[1]))
                        out.append((os.path.relpath(p, orig).replace('\\', '/'), t[0], t[1], t[3]))
    out.sort()
    if file:
        with open(file + '.part', 'w', encoding='utf-8', newline='\n') as f:
            f.writelines(f'{p}\t{n}\t{t:08x}\t{s}\n' for p, n, t, s in out)
        os.replace(file + '.part', file)
    return out


def carried(man):
    """[(file entry, language or '', op)] of everything the package brings whole."""
    for f in man['files']:
        for lang, own in (('', f), *f.get('lang', {}).items()):
            for o in own['members'] if f['kind'] == 'arc' else [own]:
                if o['op'] in ('add', 'replace') and 'copy' not in o:
                    yield f, lang, o


def sources(man, orig, members):
    """{sha1 of a piece the package carries: [where the disc has it]}. Only what has the size of one of them is read."""
    want = {}
    for _, _, o in carried(man):
        want.setdefault(o['dst_size'], set()).add(o['dst_sha1'])
    want.pop(0, None)
    out, by_file = {}, {}
    for p, n, t, s in members:
        if s in want:
            by_file.setdefault(p, []).append((n, t))
    for p, keys in by_file.items():
        arc = mtarc.Arc.read(modpkg.disc_file(orig, p))
        for n, t in keys:
            m = arc.get(n, t)
            x = sha1(m.data)
            if x in want[len(m.data)]:
                out.setdefault(x, []).append((p, n, t))
    return out


def plays_on(f, lang, store):
    """The released discs on which this list of the entry plays."""
    return [d for d, v in store.discs.items() if (v['language'] if v['language'] in f.get('lang', {}) else '') == lang]


def make(man, orig, store, members):
    """(the manifest with `copy` wherever it goes, how many, [(piece, why not)])."""
    man = json.loads(json.dumps(man))
    have, n, left = sources(man, orig, members), 0, []
    for f, lang, o in list(carried(man)):
        if o['dst_sha1'] not in have:
            continue
        what = f['path'] + (f' ({lang})' if lang else '') + (f' {o["member"]}:{o["type"]}' if f['kind'] == 'arc' else '')
        if o['op'] != 'add' or f['kind'] != 'arc':
            left.append((what, 'only an add into an ARC can name a piece'))
            continue

        def same(at):
            for d in plays_on(f, lang, store):
                file = store.changed(d, at[0])
                got = store.listed(file).get(mtarc.key_str(at[1], at[2])) if file else None
                if file and (got is None or got[1] != o['dst_sha1']):
                    return False
            return True
        # The file the entry is made from first: the app has that one open already. Then the smallest one.
        own = f.get('from', f['path'])
        at = next((x for x in sorted(have[o['dst_sha1']], key=lambda x: (x[0] != own, os.path.getsize(modpkg.disc_file(orig, x[0])), x)) if same(x)), None)
        if at is None:
            left.append((what, 'not the same on every released disc it plays on'))
            continue
        del o['payload']
        o['copy'] = {'path': at[0], 'member': at[1], 'type': f'{at[2]:08x}'}
        n += 1
    if n:
        man['format_version'] = max(5, man['format_version'])
    return man, n, left


def used(man, ways):
    """The payloads something still asks for."""
    out = {w['payload'] for w in ways if 'payload' in w}
    for f in man['files']:
        for own in (f, *f.get('lang', {}).values()):
            out |= {o['payload'] for o in (own['members'] if f['kind'] == 'arc' else [own]) if 'payload' in o}
    return out


def write(src, out, man):
    """The package `src` with this manifest, without the payloads nothing asks for any more. Returns (their number, their bytes)."""
    gone = [0, 0]
    with zipfile.ZipFile(src) as z, zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED, compresslevel=9) as o:
        ways = json.loads(z.read(modpkg.DISCS))['ways'] if modpkg.DISCS in z.namelist() else []
        keep = used(man, ways)
        for i in z.infolist():
            if i.filename.startswith('payload/') and i.filename not in keep:
                gone[0] += 1
                gone[1] += i.file_size
                continue
            data = json.dumps(man, indent=1, ensure_ascii=False).encode('utf-8') if i.filename == 'mod.json' else z.read(i)
            o.writestr(zipfile.ZipInfo(i.filename, i.date_time), data, i.compress_type)
    return gone


def same_result(a, b, orig):
    """Whether both packages make the same of the original disc in every language."""
    for lang in ('', *modpkg.LANGS):
        if modpkg._resolve_ops(a, modpkg.Original(orig), (), lang) != modpkg._resolve_ops(b, modpkg.Original(orig), (), lang):
            return False
    return True


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('cmd', choices=('make', 'check'))
    ap.add_argument('packages', nargs='+')
    ap.add_argument('--out')
    ap.add_argument('--index')
    ap.add_argument('--discs', default=discs.DISCS, required=not discs.DISCS)
    ap.add_argument('--orig', default=discs.ORIG, required=not discs.ORIG)
    a = ap.parse_args()
    if a.cmd == 'make' and (len(a.packages) != 1 or not a.out):
        ap.error('one package, and --out')
    t, store, members, bad = time.time(), discs.Store(a.discs, a.orig), index(a.orig, a.index), 0
    for path in a.packages:
        pkg = modpkg.Package.open(path)
        errs = pkg.check()
        if errs:
            sys.exit(f'{path}: ' + '; '.join(errs[:5]))
        if a.cmd == 'check':
            have = sources(pkg.manifest, a.orig, members)
            still = [(f, lang, o) for f, lang, o in carried(pkg.manifest) if o['dst_sha1'] in have]
            size = sum({o['dst_sha1']: o['dst_size'] for _, _, o in still}.values())
            print(f'{path}: ' + (f'CARRIES {len({o["dst_sha1"] for _, _, o in still})} pieces of the game, {size:,} bytes' if still else 'no piece of the game'))
            for f, lang, o in still[:40]:
                p, n, _ = have[o['dst_sha1']][0]
                print(f'  {f["path"]}{" (" + lang + ")" if lang else ""} {o.get("member", "")} = {p} {n}')
            bad += bool(still)
            continue
        if pkg.zip.comment:
            sys.exit(f'{path}: signed already. This goes before it is signed.')
        man, n, left = make(pkg.manifest, a.orig, store, members)
        files, size = write(path, a.out + '.part', man)
        new = modpkg.Package.open(a.out + '.part')
        errs = new.check() + discs.pieces(new.manifest, store)
        if not errs and not same_result(pkg, new, a.orig):
            errs = ['it makes other files than before']
        if errs:
            os.remove(a.out + '.part')
            sys.exit(f'{path}: REFUSED: ' + '; '.join(errs[:5]))
        os.replace(a.out + '.part', a.out)
        print(f'{a.out}: {n} members named instead of carried, {files} payloads less ({size:,} bytes), {len(pkg.bytes):,} -> {len(new.bytes):,} bytes, '
              f'format_version {new.manifest["format_version"]}, the same files on the original disc ({time.time() - t:.0f} s)')
        for what, why in left:
            print(f'  STILL CARRIED {what}: {why}')
        bad += bool(left)
    store.save()
    return 1 if bad else 0


if __name__ == '__main__':
    sys.exit(main())
