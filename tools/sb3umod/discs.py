"""discs.json of a .sb3umod package: how its changes are made on a disc that has our translation in it already
(docs/sb3umod-spec.md "Translated discs").

  python -I -X utf8 tools/sb3umod/discs.py add   PKG [--out NEW]    puts the ways into a finished package (again: anew),
                                                                    right before it is signed, and checks it
  python -I -X utf8 tools/sb3umod/discs.py check PKG...             whether every change has a way on every released disc,
                                                                    each one made and compared; exit code 1 when not

--discs DIR (or SB3U_DISCS) holds the archives of the released discs that differ from the original's: files.zip (each
under its SHA-1) and discs.json {name: {"language": id|en|ja, "files": {disc path: [size, sha1]}}}; members.json beside
them is a cache. --orig ROOT (or SB3U_ORIG) is the original disc's files/ folder. Neither goes anywhere: a package gets differences to its
own results, and no member of the game's.
"""
import argparse
import hashlib
import json
import os
import re
import sys
import time
import zipfile
import zlib

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import modpkg  # noqa: E402
import mtarc   # noqa: E402
import vcdiff  # noqa: E402

DISCS, ORIG = os.environ.get('SB3U_DISCS'), os.environ.get('SB3U_ORIG')


def sha1(b):
    return hashlib.sha1(b).hexdigest()


def packed(b):
    return len(zlib.compress(b, 9))


class Store:
    """The released translated discs, and the original."""

    def __init__(self, folder, orig):
        self.folder, self.orig = folder, orig
        with open(os.path.join(folder, 'discs.json'), encoding='utf-8') as f:
            self.discs = json.load(f)
        self.zip = zipfile.ZipFile(os.path.join(folder, 'files.zip'))
        self.cache = os.path.join(folder, 'members.json')
        self.members, self.added = {}, 0
        if os.path.isfile(self.cache):
            with open(self.cache, encoding='utf-8') as f:
                self.members = json.load(f)
        self._last, self._orders = {}, {}

    def changed(self, disc, path):
        """The SHA-1 of the disc's file when it isn't the original's, else None."""
        v = self.discs[disc]['files'].get(path)
        return v[1] if v else None

    def listed(self, file):
        """{member: [size, sha1]} of one of the changed files, '' for the whole of it."""
        if file not in self.members:
            data = self.zip.read(file)
            out = {'': [len(data), sha1(data)]}
            if data[:4] == mtarc.MAGIC:
                for m in mtarc.Arc.parse(data).members:
                    out.setdefault(mtarc.key_str(m.name, m.type), [len(m.data), sha1(m.data)])
            self.members[file] = out
            self.added += 1
        return self.members[file]

    def save(self):
        if self.added:
            with open(self.cache + '.part', 'w', encoding='utf-8') as f:
                json.dump(self.members, f, separators=(',', ':'))
            os.replace(self.cache + '.part', self.cache)
            self.added = 0

    def _member(self, name, load, key):
        if self._last.get('name') != name:
            self._last = {'name': name, 'data': load()}
        if not key:
            return self._last['data']
        if 'arc' not in self._last:
            self._last['arc'] = mtarc.Arc.parse(self._last['data'])
        n, _, th = key.rpartition(':')
        return self._last['arc'].get(n, int(th, 16)).data

    def content(self, file, key):
        """A member of one of the changed files ('': the whole file)."""
        return self._member(file, lambda: self.zip.read(file), key)

    def original(self, path, key):
        def load():
            with open(modpkg.disc_file(self.orig, path), 'rb') as f:
                return f.read()
        return self._member(path, load, key)

    def order(self, path):
        """The original's members in their order (their names only)."""
        if path not in self._orders:
            self._orders[path] = [mtarc.key_str(t[0], t[1]) for t in mtarc.read_table(modpkg.disc_file(self.orig, path))[1]]
        return self._orders[path]


def needs(man, store):
    """({(the disc's member's sha1 or '', modpkg.goal of the change): an example}, the ARCs that lack a member) for every
    change that finds neither its original nor its result on one of the discs. In the disc's own language: the in-app patches
    refuse a translated disc, so no other one comes on top of it."""
    out, lack = {}, set()
    for disc, d in store.discs.items():
        for src, key, o in modpkg.disc_ops(man, d['language']):
            file = store.changed(disc, src)
            if file is None:
                continue
            have = store.listed(file).get(key)
            if have is None:
                if o['op'] == 'remove':
                    continue                                   # gone already
                lack.add(src)
            elif have[1] in (o['src_sha1'], o.get('dst_sha1')):
                continue
            out.setdefault((have[1] if have else '', modpkg.goal(o)), (file, src, key, o, have, disc))
    store.save()
    return out, lack


def pieces(man, store):
    """What is wrong with the pieces the package takes from the player's disc (`copy`): each one has to be the same on every
    released disc it plays on, there is no way round it."""
    err = []
    for disc, d in store.discs.items():
        for path, key, o, into in modpkg.copy_ops(man, d['language']):
            file = store.changed(disc, path)
            have = store.listed(file).get(key) if file else None
            if file and (have is None or have[1] != o['dst_sha1']):
                err.append(f'{into} {o["member"]}:{o["type"]}: {path} {key} is another one on {disc}')
    store.save()
    return err


def make(pkg, store, xdelta=None):
    """(discs.json, {payload name: bytes}) for the package."""
    todo, lack = needs(pkg.manifest, store)
    ways, payloads, whole = [], {}, {}
    for f in pkg.manifest['files']:                             # results the package has whole already
        for x in (f, *f.get('lang', {}).values()):
            for o in x.get('members') or [x]:
                if o.get('op') in ('add', 'replace') and 'copy' not in o:
                    whole.setdefault(o['dst_sha1'], o['payload'])
    results = {}
    for (src, goal), (file, path, key, o, have, _) in sorted(todo.items(), key=lambda t: (t[1][1], t[1][2])):
        if o['op'] != 'remove' and goal not in whole and goal not in results:
            results[goal] = vcdiff.decode(store.original(path, key), pkg.payload(o['payload']), o['dst_size'])
            assert sha1(results[goal]) == goal, (path, key)
    # Members a disc has nothing of first: the result goes in whole, and serves whatever else wants the same.
    for (src, goal), (file, path, key, o, have, _) in sorted(todo.items(), key=lambda t: (t[0][0] != '', t[1][0], t[1][2], t[0])):
        way = {'src_sha1': src, 'src_size': have[0]} if src else {}
        if o['op'] == 'remove':
            ways.append({**way, 'orig_sha1': o['src_sha1']})
            continue
        if goal not in whole:
            name, data = f'discs/{goal[:20]}.bin', results[goal]
            if src:
                old = store.content(file, key)
                d = vcdiff.encode_xdelta(old, data, xdelta) if xdelta else vcdiff.encode(old, data)
                if packed(d) + 64 < packed(data):
                    name, data = f'discs/{src[:12]}-{goal[:20]}.vcdiff', d
            payloads[name] = data
            if name.endswith('.bin'):
                whole[goal] = name
        ways.append({**way, 'dst_sha1': goal, 'payload': whole.get(goal) or name})
    order = {p: store.order(p) for p in sorted(lack)}
    return {'format': modpkg.DISCS_FORMAT, 'discs': sorted(store.discs), 'ways': ways, 'order': order}, payloads


def check(pkg, store, say=print):
    """Every change on every disc, made as the app makes it. Returns the problems."""
    try:
        discs = pkg.discs()
    except modpkg.ModError as ex:
        return [str(ex)]
    taken = pieces(pkg.manifest, store)
    if taken:
        return taken
    if discs is None:
        return ['no discs.json: it plays on the original disc only (discs.py add PKG)']
    todo, lack = needs(pkg.manifest, store)
    err = [f'{p}: the order of its members is missing' for p in sorted(lack) if discs.order.get(p) != store.order(p)]
    bad = set()
    for at, (file, path, key, o, have, disc) in sorted(todo.items(), key=lambda t: (t[1][0], t[1][2])):
        what = f'{path} {key} ({disc})'
        try:
            if at not in discs.ways:
                raise modpkg.ModError(f'{what}: no way')
            if o['op'] != 'remove':
                discs.make(o, store.content(file, key) if have else None, what)
        except modpkg.ModError as ex:
            bad.add(at)
            err.append(str(ex))
    extra = len(discs.ways) - len(todo)
    if extra > 0:
        err.append(f'{extra} ways nothing on the released discs asks for')
    for disc, d in store.discs.items():
        n = dict.fromkeys(('original', 'done', 'way', 'none'), 0)
        for src, key, o in modpkg.disc_ops(pkg.manifest, d['language']):
            file = store.changed(disc, src)
            have = store.listed(file).get(key) if file else [0, o['src_sha1']]
            at = (have[1] if have else '', modpkg.goal(o))
            n['original' if have and have[1] == o['src_sha1'] else 'done' if have is None and o['op'] == 'remove' or
              have and have[1] == o.get('dst_sha1') else 'none' if at in bad else 'way'] += 1
        say(f'  {disc:9} {sum(n.values())} changes: {n["original"]} find the original, {n["done"]} are there already, {n["way"]} '
            'have a way of their own' + (f', {n["none"]} HAVE NONE' if n['none'] else ''))
    return err


def write(src, out, man, payloads):
    """The package `src` with these ways; the ones it had are left out."""
    with zipfile.ZipFile(src) as z, zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED, compresslevel=9) as o:
        for i in z.infolist():
            if i.filename != modpkg.DISCS and not i.filename.startswith('discs/'):
                o.writestr(zipfile.ZipInfo(i.filename, i.date_time), z.read(i), i.compress_type)
        o.writestr(zipfile.ZipInfo(modpkg.DISCS, (2026, 1, 1, 0, 0, 0)), json.dumps(man, separators=(',', ':')), zipfile.ZIP_DEFLATED)
        for name in sorted(payloads):
            o.writestr(zipfile.ZipInfo(name, (2026, 1, 1, 0, 0, 0)), payloads[name], zipfile.ZIP_DEFLATED)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('cmd', choices=('add', 'check'))
    ap.add_argument('packages', nargs='+')
    ap.add_argument('--out')
    ap.add_argument('--discs', default=DISCS, required=not DISCS)
    ap.add_argument('--orig', default=ORIG, required=not ORIG)
    a = ap.parse_args()
    if a.cmd == 'add' and len(a.packages) != 1:
        ap.error('one package')
    store, bad = Store(a.discs, a.orig), 0
    for path in a.packages:
        t, pkg = time.time(), modpkg.Package.open(path)
        if a.cmd == 'add':
            if pkg.zip.comment:
                sys.exit(f'{path}: signed already. The ways go into the package before it is signed.')
            out = a.out or path
            man, payloads = make(pkg, store, modpkg.find_xdelta())
            write(path, out + '.part', man, payloads)
            before, pkg = len(pkg.bytes), modpkg.Package.open(out + '.part')
            errs = check(pkg, store)
            if errs:
                os.remove(out + '.part')
            else:
                os.replace(out + '.part', out)
                print(f'{out}: {len(man["ways"])} ways, {before:,} -> {len(pkg.bytes):,} bytes')
        else:
            errs = check(pkg, store)
        print(f'{path}: ' + ('REFUSED' if errs else 'OK on ' + ', '.join(sorted(store.discs))) + f' ({time.time() - t:.0f} s)')
        for e in errs[:20]:
            print('  ' + e)
        if len(errs) > 20:
            print(f'  and {len(errs) - 20} more')
        bad += bool(errs)
    store.save()
    return 1 if bad else 0


if __name__ == '__main__':
    sys.exit(main())
