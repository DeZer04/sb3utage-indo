"""Made-up packages of skins that carry only their difference (docs/sb3umod-spec.md "What a skin carries"), for the other
appliers' tests:  python -I tools/sb3umod/skin_cases.py OUT_DIR
OUT/game is a made-up disc, OUT/patch a translation of it. OUT/cases.txt, a line per case, what this reference makes of it:
"[patch]|packages, lowest first=ids kept | ids refused | sha1 (10 digits) of the character's ARCs | of their members alone,
for a packer of its own (Mod Studio)=parts of the reason, |".
bad0..: packages a reader refuses (bad0 for its format_version, the others for made_for)."""
import json
import os
import random
import shutil
import sys
import zipfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import modpkg  # noqa: E402
import mtarc  # noqa: E402
import vcdiff  # noqa: E402

TEX, RMD = 0x241f5deb, 0x58a15856
SRC, MODEL, FACE = 'nativeWii/rom/pl/base16.arc', 'rom/pl/pl016.arc', 'ui.arc'
OUT = sys.argv[1]


def rnd(n, r=random.Random(5)):
    return bytes(r.getrandbits(8) for _ in range(n))


def arc(*members):
    return mtarc.Arc(7, [mtarc.Member(n, t, 2, data=d) for n, t, d in members]).build(6)


def write(path, data):
    path = os.path.join(OUT, *path.split('/'))
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, 'wb') as f:
        f.write(data)
    return path


def char(name, mod, version, body, **more):
    """A character whose body differs from the disc's, whose coat is the disc's and whose cape and face are its own."""
    at = f'nativeWii/roster/{mod}/azai/'
    files = {at + MODEL: write('tmp/model.arc', arc(('m\\body', RMD, body), ('m\\coat', TEX, COAT), ('m\\cape', TEX, CAPE))),
             at + FACE: write('tmp/face.arc', arc(('ui\\face', TEX, CAPE)))}
    man, payloads, _ = modpkg.build(files, os.path.join(OUT, 'game'), dict(id=mod, name='Azai ' + mod, version=version, author='x', **more),
                                    copies=False, sources={at + MODEL: SRC},
                                    characters=[{'id': 'azai', 'base': 16, 'names': {'en': 'Azai'}, 'own_names': True}])
    modpkg.write_package(os.path.join(OUT, name + '.sb3umod'), man, payloads)


def skin(name, ops, made='1.0', fmt=4, spoil=False):
    """ops: (file, member, type, the character's own or None, the skin's)."""
    payloads, files = {}, {}
    for i, (path, member, th, own, new) in enumerate(ops):
        o = {'member': member, 'type': f'{th:08x}', 'flags': 2, 'op': 'add', 'dst_size': len(new), 'dst_sha1': modpkg.sha1(new), 'payload': f'payload/{i}.bin'}
        if own is not None:
            o.update(op='patch', src_size=len(own), src_sha1=modpkg.sha1(own), payload=f'payload/{i}.vcdiff')
        data = bytearray(new if own is None else vcdiff.encode(own, new))
        if spoil:
            data[-9] ^= 1
        payloads[o['payload']] = bytes(data)
        files.setdefault(path, []).append(o)
    man = {'format': 'sb3umod', 'format_version': fmt, 'game': 'S3HJ08', 'id': name, 'name': name, 'version': '1', 'author': 'x', 'requires': ['azai'],
           'files': [{'path': 'nativeWii/roster/azai/azai/' + p, 'kind': 'arc', 'members': m} for p, m in files.items()]}
    if made is not None:
        man['made_for'] = {'azai': made} if isinstance(made, str) else made
    with zipfile.ZipFile(os.path.join(OUT, name + '.sb3umod'), 'w') as z:      # (not write_package: some are wrong on purpose)
        z.writestr('mod.json', json.dumps(man))
        for n, d in payloads.items():
            z.writestr(n, d)


shutil.rmtree(OUT, ignore_errors=True)
DISC, COAT, CAPE, SLIM = rnd(30000), rnd(15000), rnd(900), rnd(28000)
MINE = DISC[:100] + b'AZAI' + DISC[104:]
write('game/' + SRC, arc(('m\\body', RMD, DISC), ('m\\coat', TEX, COAT)))
write('patch/' + SRC, arc(('m\\body', RMD, DISC), ('m\\coat', TEX, COAT[:-3] + b'fan')))
for n, mod, version, body in (('c10', 'azai', '1.0', MINE), ('c12', 'azai', '1.2', MINE), ('s12', 'azai', '1.2', SLIM), ('s09', 'azai', '0.9', SLIM), ('s10', 'azai', '1.0', SLIM)):
    char(n, mod, version, body)
char('n20', 'nagamasa', '2.0', MINE, former_ids=['azai'])
char('sn20', 'nagamasa', '2.0', SLIM, former_ids=['azai'])
ARM = (MODEL, 'm\\body', RMD, MINE, MINE[:20000] + b'bigger arm' + MINE[20000:])
RED = (MODEL, 'm\\coat', TEX, COAT, COAT[:700] + b'red' + COAT[703:])
skin('one', [ARM, RED, (FACE, 'ui\\face', TEX, CAPE, b'!' + CAPE)])
skin('two', [(MODEL, 'm\\coat', TEX, COAT, COAT[:300] + b'dark' + COAT[304:]), (MODEL, 'm\\new', TEX, None, b'new')])
skin('nover', [ARM], made=None)
skin('gone', [(MODEL, 'm\\scarf', *RED[2:])])
skin('damaged', [ARM], spoil=True)
skin('bad0', [ARM], fmt=3)
for i, made in enumerate(({'other': '1'}, {'azai': 1}, ['azai'], {'azai': ''})):
    skin(f'bad{i + 1}', [ARM], made=made)

AUTHOR, PLAYER = 'needs an update from its maker', 'Update Azai azai first.'
OTHER = 'is for another version of Azai azai: roster/azai/azai/rom/pl/pl016.arc is different'
lines = []
for order, said in (('|c10 one', ''), ('patch|c10 one', ''), ('|c10 one two', ''), ('|c10 two one', ''), ('patch|c10 two one', ''), ('|c12 one two', ''),
                    ('|s12 one two', 'Made for Azai azai 1.0. You have 1.2,|' + AUTHOR), ('|s09 one two', 'Made for Azai azai 1.0. You have 0.9,|' + PLAYER),
                    ('|s10 one two', OTHER), ('|s12 nover two', OTHER), ('|c10 gone', OTHER), ('|c10 damaged', 'damaged'), ('|n20 one', ''), ('|one n20', ''),
                    ('|sn20 one', 'Made for Azai nagamasa 1.0. You have 2.0,|' + AUTHOR), ('|one', 'turned on')):
    patch, _, names = order.partition('|')
    res = modpkg.merge(os.path.join(OUT, 'game'), [modpkg.Package.open(os.path.join(OUT, n + '.sb3umod')) for n in names.split()],
                       os.path.join(OUT, 'patch') if patch else None, 't@1' if patch else 'jp')
    arcs = ' '.join(modpkg.sha1(res.files[p])[:10] for p in sorted(res.files) if p.endswith(('pl016.arc', 'ui.arc')))
    members = b''.join(f'{m.name}:{m.type:08x}:{m.flags}:'.encode() + m.data
                       for p in sorted(res.files) if p.endswith(('pl016.arc', 'ui.arc')) for m in mtarc.Arc.parse(res.files[p]).members)
    lines.append(f'{order}={",".join(p.id for p in res.applied)} | {",".join(p.id for p, _ in res.refused)} | {arcs} | '
                 f'{modpkg.sha1(members)[:10]}={said}')
    print(lines[-1], [why for _, why in res.refused])
write('cases.txt', '\n'.join(lines).encode() + b'\n')
shutil.rmtree(os.path.join(OUT, 'tmp'))
