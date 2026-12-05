"""sb3umod: the Python reference for .sb3umod mod packages (docs/sb3umod-spec.md).

  python -I tools/sb3umod/sb3umod.py build  --orig ROOT --out PKG --id ID --name NAME --version V --author A
                                            [--description T] [--license L] [--app-min V] [--tested jp,full@1.4.0]
                                            [--base ROOT] [--no-copies] [--index CACHE.json] [--encoder xdelta|py]
                                            (--file LOCAL=DISC_PATH | --dir LOCAL_DIR=DISC_DIR)...
  python -I tools/sb3umod/sb3umod.py apply  --orig ROOT [--base ROOT --base-label full@1.4.0] --out DIR
                                            [--layout files|riivolution] [--manifest OUT.json] PKG...
  python -I tools/sb3umod/sb3umod.py verify [--orig ROOT] PKG...
  python -I tools/sb3umod/sb3umod.py info   PKG...

ROOT = a folder holding nativeWii/ (an extracted disc's files/ folder, or a translation patch's S3HJ08/ folder).
DISC_PATH = nativeWii/rom/... (forward slashes). PKGs of `apply` are in priority order, lowest first.
"""
import argparse
import json
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import modpkg  # noqa: E402
import vcdiff  # noqa: E402


def cmd_build(a):
    mod_files = {}
    for spec in a.file or []:
        local, _, disc = spec.rpartition('=')
        mod_files[disc.strip('/')] = local
    for spec in a.dir or []:
        local, _, disc = spec.rpartition('=')
        for f in sorted(os.listdir(local)):
            p = os.path.join(local, f)
            if os.path.isfile(p) and f.lower().endswith('.arc'):
                mod_files[disc.strip('/') + '/' + f] = p
    if not mod_files:
        sys.exit('nothing to build: give --file or --dir')
    meta = {'id': a.id, 'name': a.name, 'version': a.version, 'author': a.author,
            'description': a.description or ''}
    if a.license:
        meta['license'] = a.license
    if a.app_min:
        meta['app_min'] = a.app_min
    meta['bases'] = {'any': True, 'tested': [t for t in (a.tested or '').split(',') if t]}
    meta['requires'] = [x for x in (a.requires or '').split(',') if x]
    meta['conflicts'] = [x for x in (a.conflicts or '').split(',') if x]
    xd = None
    if a.encoder != 'py':
        xd = modpkg.find_xdelta()
        if not xd and a.encoder == 'xdelta':
            sys.exit('xdelta3 not found (set SB3UMOD_XDELTA)')
    man, payloads, copies = modpkg.build(mod_files, a.orig, meta, base_root=a.base, copies=not a.no_copies,
                                         index_cache=a.index, xdelta=xd)
    extra = {}
    if a.preview:
        with open(a.preview, 'rb') as f:
            extra['preview.jpg'] = f.read()
    digest = modpkg.write_package(a.out, man, payloads, extra)
    nops = sum(len(f.get('members', [None])) for f in man['files'])
    print(f'{a.out}: {len(man["files"])} files, {nops} ops, {len(payloads)} payloads, '
          f'{os.path.getsize(a.out):,} bytes, sha256 {digest}')
    for other, name in copies:
        print(f'  copy: {other} {name}')
    return 0


def cmd_apply(a):
    pkgs = [modpkg.Package.open(p) for p in a.packages]
    res = modpkg.merge(a.orig, pkgs, base_root=a.base, base_label=a.base_label)
    for p, why in res.refused:
        print(f'REFUSED {p.id or p.name}: {why}')
    for w in res.warnings:
        print('warning:', w)
    written = modpkg.write_layer(res, a.out, a.layout)
    man = modpkg.member_manifest(res)
    man['base'] = a.base_label
    if a.manifest:
        with open(a.manifest, 'w', encoding='utf-8', newline='\n') as f:
            json.dump(man, f, indent=1)
    print(f'key {res.key}; applied {", ".join(p.id + "@" + p.version for p in res.applied) or "none"}; '
          f'{len(written)} files written to {a.out}')
    return 1 if res.refused else 0


def cmd_verify(a):
    bad = 0
    for path in a.packages:
        try:
            pkg = modpkg.Package.open(path)
            errs = modpkg.verify(pkg, a.orig)
        except modpkg.ModError as ex:
            errs = [str(ex)]
        print(f'{path}: ' + ('OK' + (' (checked against the original disc)' if a.orig else '') if not errs else
                             'BAD\n  ' + '\n  '.join(errs)))
        bad += bool(errs)
    return 1 if bad else 0


def cmd_info(a):
    for path in a.packages:
        pkg = modpkg.Package.open(path)
        m = pkg.manifest
        print(f'{path}\n  {m.get("name")} ({m.get("id")} {m.get("version")}) by {m.get("author")}, '
              f'format {m.get("format_version")}, sha256 {pkg.sha256}')
        if m.get('description'):
            print('  ' + m['description'])
        for f in m.get('files', []):
            if f.get('kind') == 'arc':
                print(f'  {f["path"]} ({len(f["members"])} ops)')
                for o in f['members']:
                    sz = f'{o.get("src_size", "-")} -> {o.get("dst_size", "-")}'
                    pl = o.get('payload', '')
                    pls = f' {pl} {len(pkg.payload(pl)):,} B' if pl else ''
                    print(f'    {o["op"]:7} {o["member"]}:{o["type"]} {sz}{pls}')
            else:
                print(f'  {f["path"]} file {f.get("op")} {f.get("dst_size")}')
    return 0


def main(argv=None):
    ap = argparse.ArgumentParser(prog='sb3umod', description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest='cmd', required=True)
    b = sub.add_parser('build')
    b.add_argument('--orig', required=True)
    b.add_argument('--base')
    b.add_argument('--out', required=True)
    b.add_argument('--id', required=True)
    b.add_argument('--name', required=True)
    b.add_argument('--version', required=True)
    b.add_argument('--author', required=True)
    b.add_argument('--description')
    b.add_argument('--license')
    b.add_argument('--app-min')
    b.add_argument('--tested')
    b.add_argument('--requires')
    b.add_argument('--conflicts')
    b.add_argument('--preview')
    b.add_argument('--file', action='append')
    b.add_argument('--dir', action='append')
    b.add_argument('--no-copies', action='store_true')
    b.add_argument('--index')
    b.add_argument('--encoder', choices=('auto', 'xdelta', 'py'), default='auto')
    b.set_defaults(fn=cmd_build)
    p = sub.add_parser('apply')
    p.add_argument('--orig', required=True)
    p.add_argument('--base')
    p.add_argument('--base-label', default='jp')
    p.add_argument('--out', required=True)
    p.add_argument('--layout', choices=('files', 'riivolution'), default='files')
    p.add_argument('--manifest')
    p.add_argument('packages', nargs='+')
    p.set_defaults(fn=cmd_apply)
    v = sub.add_parser('verify')
    v.add_argument('--orig')
    v.add_argument('packages', nargs='+')
    v.set_defaults(fn=cmd_verify)
    i = sub.add_parser('info')
    i.add_argument('packages', nargs='+')
    i.set_defaults(fn=cmd_info)
    a = ap.parse_args(argv)
    if getattr(a, 'base', None) and a.cmd == 'apply' and a.base_label == 'jp':
        sys.exit('--base needs --base-label id@version (e.g. full@1.4.0)')
    return a.fn(a)


if __name__ == '__main__':
    sys.exit(main())
