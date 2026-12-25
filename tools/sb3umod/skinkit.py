"""The skin kit of an extra character: a .sb3umod with the character's textures and nothing else (no model, motion, sound
or move), for people who want to repaint it in Mod Studio. The character's own package never has to be handed out.

    python tools/sb3umod/skinkit.py CHARACTER.sb3umod GAME_FILES_DIR OUT.sb3umod [--menus]

The kit is itself a skin that changes nothing (docs/sb3umod-spec.md "Skins"), marked "skin_kit": true. Mod Studio opens
it, shows its textures beside the game's, and writes the changed ones as a new mod that needs the character's.
GAME_FILES_DIR: the original disc's files/ (textures of a character's copies are patches against it).
--menus: also the pictures in menu, story and card files (the base's screens with the character on them); without it the
model, weapons, close-ups, face and portrait."""
import argparse
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import modpkg  # noqa: E402
import mtarc  # noqa: E402

TEX = 0x241F5DEB


def kit(char, orig_root, menus=False):
    """(manifest, payloads) of the kit of the character package `char` (a modpkg.Package)."""
    man = char.manifest
    if not man.get('characters'):
        raise modpkg.ModError(f'{char.id} has no extra character')
    dirs = [modpkg.character_dir(char.id, c['id']) + '/' for c in man['characters']]

    def wanted(path):
        rel = next((path[len(d):] for d in dirs if path.startswith(d)), None)
        return rel is not None and rel.endswith('.arc') and (menus or rel.startswith('rom/player/') or '/' not in rel)

    # only the wanted files, so the rest needn't be merged; the character's own rules hold for the whole package
    errs = char.check()
    if errs:
        raise modpkg.ModError('; '.join(errs[:3]))
    man['files'] = [f for f in man['files'] if wanted(f['path'])]
    res = modpkg.merge(orig_root, [char])
    if res.refused:
        raise modpkg.ModError(res.refused[0][1])
    files, payloads, names = [], {}, {}
    for f in man['files']:
        members = []
        for m in mtarc.Arc.parse(res.files[f['path']]).members:
            if m.type != TEX:
                continue
            sha = modpkg.sha1(m.data)
            if sha not in names:
                names[sha] = f'payload/{len(names) + 1:04d}.bin'
                payloads[names[sha]] = m.data
            members.append({'member': m.name, 'type': f'{m.type:08x}', 'flags': m.flags, 'op': 'add', 'dst_size': len(m.data),
                            'dst_sha1': sha, 'payload': names[sha]})
        if members:
            files.append({'path': f['path'], 'kind': 'arc', 'members': members})
    title = man['characters'][0]['names'].get('id') or man['characters'][0]['names']['en']
    out = {'format': 'sb3umod', 'format_version': 2, 'game': 'S3HJ08', 'id': f'{char.id[:36]}-kit', 'name': f'Skin kit {title}',
           'version': char.version, 'author': man['author'], 'skin_kit': True,
           **({'skin_kit_former': man['former_ids']} if man.get('former_ids') else {}), 'requires': [char.id], 'conflicts': [], 'files': files}
    return out, payloads


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('character')
    ap.add_argument('files')
    ap.add_argument('out')
    ap.add_argument('--menus', action='store_true')
    a = ap.parse_args()
    man, payloads = kit(modpkg.Package.open(a.character), a.files, a.menus)
    errs = modpkg.check_manifest(man, set(payloads))
    if errs:
        sys.exit('kit: ' + '; '.join(errs[:5]))
    modpkg.write_package(a.out, man, payloads)
    print(f"{a.out}: {man['id']} {man['version']}, {sum(len(f['members']) for f in man['files'])} textures "
          f"({len(payloads)} different) in {len(man['files'])} files, {os.path.getsize(a.out) / 1048576:.1f} MB")


if __name__ == '__main__':
    main()
