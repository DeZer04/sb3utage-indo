""".sb3umod v1 packages (docs/sb3umod-spec.md): read, check, build from modified files, merge onto a base.

Paths are disc paths below the disc's files/ folder with forward slashes ('nativeWii/rom/...'). A "root" is a folder
that holds nativeWii/ (an extracted disc's files/ folder, or a translation patch's S3HJ08/ folder).
"""
import base64
import copy
import hashlib
import io
import json
import os
import re
import shutil
import zipfile
import zlib

import mtarc
import vcdiff

FORMAT_VERSION = 5          # 2 (draft 3): `from` on files and `characters` (extra playable characters); 3: `former_ids`;
                            # 4: a skin's member as a difference from the character's own (op patch); 5: `copy` in an add
GAME = 'S3HJ08'
ID_RE = re.compile(r'^[a-z0-9_-]{1,40}$')
CHAR_ID_RE = re.compile(r'^[a-z0-9_]{1,24}$')
BASE_COUNT = 30             # the game's generals, pl000..pl029
ROSTER_PATH = 'nativeWii/roster/roster.toml'
SELECT_ARC_PATH = 'nativeWii/roster/select.arc'
ELEMENT7_ARC_PATH = 'nativeWii/roster/element7.arc'
# The select screen's page groups, in page order after page 0 (the game's own generals): (id, title). A character's
# `group` names one; without one it is 'mod'. The runtime keeps the same list for an older roster.toml.
ROSTER_BASE_TITLE = 'Basara 3 Utage'
ROSTER_GROUPS = (('b4s', 'Basara 4 Sumeragi'), ('b2h', 'Basara 2 Heroes'), ('yd', 'Sanada Yukimura-den'),
                 ('npc', 'Utage NPC Generals'), ('mod', 'Mods'))
ROSTER_GROUP_IDS = tuple(g for g, _ in ROSTER_GROUPS)
# A character's own element on the select screen's status panel (the game's six, and quake = 揺, element 7, B4S's 7th
# with its own icon (nativeWii/roster/element7.arc) and its own proc (utage_element7.cpp); the base's when absent).
ROSTER_ELEMENTS = ('fire', 'lightning', 'dark', 'light', 'ice', 'wind', 'quake')
TYPE_RE = re.compile(r'^[0-9a-f]{8}$')
SHA1_RE = re.compile(r'^[0-9a-f]{40}$')
MEMBER_OPS = ('patch', 'replace', 'add', 'remove')
FILE_OPS = ('patch', 'replace', 'add')
MERGE_TAG = 'sb3umod-merge-3'
LANGS = ('id', 'en', 'ja')   # a file entry's `lang`: ops of its own for a language the game talks (base_lang)
TALK = 'nativeWii/rom/jpn/id/msg_m001_pl000.arc'   # in every translation of the game's texts, not in one of the item descriptions


class ModError(Exception):
    pass


def sha1(b):
    return hashlib.sha1(b).hexdigest()


def sha256(b):
    return hashlib.sha256(b).hexdigest()


def disc_file(root, path):
    return os.path.join(root, *path.split('/'))


def version_key(v):
    """'1.10' > '1.9': numeric parts compared as numbers, the rest as text."""
    return [(0, int(x), '') if x.isdigit() else (1, 0, x) for x in re.split(r'[.\-+]', str(v))]


# ------------------------------------------------------------------------------------------------- the package
class Package:
    def __init__(self, data, name='?'):
        self.bytes = bytes(data)
        self.name = name
        self._discs = None
        self.sha256 = sha256(self.bytes)
        try:
            self.zip = zipfile.ZipFile(io.BytesIO(self.bytes))
            self.manifest = json.loads(self.zip.read('mod.json').decode('utf-8'))
        except (zipfile.BadZipFile, KeyError, ValueError) as ex:
            raise ModError(f'{name}: not a .sb3umod package ({ex})') from None

    @classmethod
    def open(cls, path):
        with open(path, 'rb') as f:
            return cls(f.read(), os.path.basename(path))

    @property
    def id(self):
        return self.manifest.get('id')

    @property
    def version(self):
        return str(self.manifest.get('version'))

    def payload(self, name):
        try:
            return self.zip.read(name)
        except KeyError:
            raise ModError(f'{self.id}: payload {name} missing') from None

    def check(self):
        """Structural errors of the manifest (empty list = well formed)."""
        return check_manifest(self.manifest, set(self.zip.namelist()))

    def discs(self):
        """Its Discs, or None when it has none. Raises ModError on damaged ones."""
        if self._discs is None:
            self._discs = Discs(self) if DISCS in self.zip.namelist() else False
        return self._discs or None


# ------------------------------------------------------------------------------------------------- translated discs
DISCS, DISCS_FORMAT = 'discs.json', 1
DISCS_PAYLOAD_RE = re.compile(r'^(discs|payload)/[A-Za-z0-9_.-]{1,64}\.(vcdiff|bin)$')
DISCS_MAX = {'json': 4 << 20, 'ways': 20000, 'orders': 2000, 'names': 200000}     # what the app takes


def disc_ops(man, lang):
    """[(disc file, member ('' for the file itself), op)] of the changes measured against the disc, as they play in `lang`."""
    for f in (in_lang(f, lang) for f in man['files']):
        if not skin_owner(man, f['path']):
            for o in f['members'] if f['kind'] == 'arc' else [f]:
                if o['op'] != 'add':
                    yield f.get('from', f['path']), f"{o['member']}:{o['type']}" if f['kind'] == 'arc' else '', o


def copy_ops(man, lang):
    """[(disc file, member, op, the file it goes into)] of the pieces taken from the player's disc (`copy`), as they play in `lang`."""
    for f in (in_lang(f, lang) for f in man['files']):
        for o in f['members'] if f['kind'] == 'arc' else ():
            if 'copy' in o:
                yield o['copy']['path'], f"{o['copy']['member']}:{o['copy']['type']}", o, f['path']


def goal(o):
    """What a change makes, as a way names it: its result, or for a remove '-' and the original it takes away."""
    return '-' + o['src_sha1'] if o['op'] == 'remove' else o['dst_sha1']


class Discs:
    """discs.json (docs/sb3umod-spec.md "Translated discs"): `ways` {(the disc's member's sha1, '' for none; goal): way}, and
    `order`, the original's members of the ARCs a disc lacks some of."""

    def __init__(self, pkg):
        self.pkg, self.ways, self.order = pkg, {}, {}
        bad = lambda what: ModError(f'{pkg.id}: discs.json: {what}')   # noqa: E731
        if pkg.zip.getinfo(DISCS).file_size > DISCS_MAX['json']:
            raise bad('too large')
        try:
            d = json.loads(pkg.payload(DISCS).decode('utf-8'))
            fmt, ways, order = d['format'], d.get('ways', []), d.get('order', {})
        except (ValueError, KeyError, TypeError, AttributeError) as ex:
            raise bad(ex) from None
        if fmt != DISCS_FORMAT:
            return                                             # of a later tool: as if there were none
        if len(ways) > DISCS_MAX['ways'] or len(order) > DISCS_MAX['orders'] or sum(map(len, order.values())) > DISCS_MAX['names']:
            raise bad('too many')
        ops = [x for lang in ('', *LANGS) for x in disc_ops(pkg.manifest, lang)]
        goals, sources, names = {goal(o) for _, _, o in ops}, {src for src, _, _ in ops}, set(pkg.zip.namelist())
        for w in ways:
            src, size, orig, dst, pl = (w.get(k) for k in ('src_sha1', 'src_size', 'orig_sha1', 'dst_sha1', 'payload'))
            to = '-' + orig if orig and src and not dst and not pl else dst
            if to not in goals or (src is None) != (size is None) or src is not None and not (SHA1_RE.match(src) and isinstance(size, int)):
                raise bad(f'a way: {w}')
            if dst and (not DISCS_PAYLOAD_RE.match(str(pl)) or pl not in names or not src and not pl.endswith('.bin')):
                raise bad(f'a way: {w}')
            if self.ways.setdefault((src or '', to), w) is not w:
                raise bad(f'two ways: {w}')
        if set(order) - sources:
            raise bad('the order of a file the mod does not change')
        self.order = order

    def make(self, o, have, what):
        """The result of a change whose member on this disc is `have` (None: it has no such member), neither the original nor
        the result. Raises ModError when it has no way."""
        w = self.ways.get((sha1(have) if have is not None else '', goal(o)))
        if w is None or have is not None and len(have) != w['src_size']:
            raise ModError(f'{what}: differs from the original disc (src_sha1)')
        if o['op'] == 'remove':
            return None
        res = self.pkg.payload(w['payload'])
        if w['payload'].endswith('.vcdiff'):
            try:
                res = vcdiff.decode(have, res, o['dst_size'])
            except vcdiff.VcdiffError as ex:
                raise ModError(f'{what}: {ex}') from None
        if len(res) != o['dst_size'] or sha1(res) != o['dst_sha1']:
            raise ModError(f'{what}: result differs (dst_sha1)')
        return res


def check_manifest(man, names=None):
    err = []
    if man.get('format') != 'sb3umod':
        err.append('format is not "sb3umod"')
    fv = man.get('format_version')
    if not isinstance(fv, int) or fv < 1:
        err.append('format_version missing')
    elif fv > FORMAT_VERSION:
        err.append(f'format_version {fv} is newer than this reader ({FORMAT_VERSION})')
    if man.get('game') != GAME:
        err.append(f'game is not {GAME}')
    if not isinstance(man.get('id'), str) or not ID_RE.match(man['id']):
        err.append('id must match [a-z0-9_-]{1,40}')
    for k in ('name', 'version', 'author'):
        if not isinstance(man.get(k), str) or not man[k]:
            err.append(f'{k} missing')
    for k in ('requires', 'conflicts'):
        if not isinstance(man.get(k, []), list) or not all(isinstance(x, str) for x in man.get(k, [])):
            err.append(f'{k} must be a list of ids')
    files = man.get('files')
    # a package may be only a Dolphin texture pack (textures/...): files is then empty
    textures_only = names is not None and any(n.startswith('textures/') and n.endswith('.png') for n in names)
    if not isinstance(files, list) or (not files and not textures_only):
        err.append('files missing or empty')
        return err
    seen_paths = set()
    for f in files:
        path = f.get('path', '')
        where = f'file {path!r}'
        if not _disc_path_ok(path):
            err.append(f'{where}: path must be a disc path below nativeWii/ with forward slashes')
        if 'from' in f:
            # draft 3: a new disc path made from another disc file (an extra character's copy of its base's file)
            if not _disc_path_ok(f['from']) or f['from'] == path:
                err.append(f'{where}: from must be another disc path below nativeWii/')
            if not path.startswith('nativeWii/roster/'):
                err.append(f'{where}: a file with from must be below nativeWii/roster/')
        if path == ROSTER_PATH:
            err.append(f'{where}: the applier writes this file')
        if path in seen_paths:
            err.append(f'{where}: listed twice')
        seen_paths.add(path)
        kind = f.get('kind')
        if kind not in ('arc', 'file'):
            err.append(f'{where}: kind must be "arc" or "file"')
            continue
        err += [f'{where}: {e}' for e in _check_ops(f, kind, names)]
        lang = f.get('lang', {})
        if not isinstance(lang, dict) or not all(isinstance(lang.get(x, {}), dict) for x in LANGS):
            err.append(f'{where}: lang must be {{language: ops}}')
            continue
        for x in LANGS:
            if x in lang:
                err += [f'{where} ({x}): {e}' for e in _check_ops(lang[x], kind, names)]
    skins = [f for f in files if skin_owner(man, str(f.get('path', '')))]
    for f in skins:
        err += _check_skin(f)
    err += _check_characters(man, seen_paths - {f['path'] for f in skins})
    if (man.get('characters') or skins or any('from' in f for f in files)) and isinstance(fv, int) and fv < 2:
        err.append('format_version must be 2 with characters, from or a skin')
    if isinstance(fv, int) and fv < 4 and any(isinstance(m, dict) and m.get('op') == 'patch' for f in skins for m in f.get('members') or []):
        err.append('format_version must be 4 with a patch in a skin')
    if isinstance(fv, int) and fv < 5 and any(_has_copy(f) or isinstance(f.get('lang'), dict) and any(map(_has_copy, f['lang'].values())) for f in files):
        err.append('format_version must be 5 with a copy')
    made = man.get('made_for', {})
    if not isinstance(made, dict) or any(k not in (man.get('requires') or []) or not isinstance(v, str) or not 1 <= len(v) <= 40
                                         for k, v in made.items()):
        err.append('made_for must be {required id: version}')
    err += _check_former_ids(man)
    return err


def _check_former_ids(man):
    """`former_ids`: the ids this mod's characters had before, the oldest first (docs/sb3umod-spec.md "A new id")."""
    if 'former_ids' not in man:
        return []
    ids = man['former_ids']
    if not isinstance(ids, list) or not 1 <= len(ids) <= 4 or len(set(map(str, ids))) != len(ids) or \
            any(not isinstance(x, str) or not ID_RE.match(x) or x == man.get('id') for x in ids):
        return ['former_ids must be a list of 1 to 4 other ids']
    err = []
    if not man.get('characters'):
        err.append('former_ids is only for a mod with characters')
    if any(x in (man.get(k) or []) for k in ('requires', 'conflicts') for x in ids):
        err.append('a former id can\'t be in requires or conflicts')
    if isinstance(man.get('format_version'), int) and man['format_version'] < 3:
        err.append('format_version must be 3 with former_ids')
    return err


def in_lang(f, lang):
    """A file entry as it plays in `lang`: its own ops for that language in place of the normal ones."""
    own = (f.get('lang') or {}).get(lang) if lang in LANGS else None
    return f if own is None else {k: v for k, v in {**f, **own}.items() if k != 'lang'}


def base_lang(base_label, base_root):
    """The language the game talks on a base: 'ja' without a patch or with one that leaves the talk alone, 'en' for a patch
    with "en" as a part of its id (full-en), 'id' for every other."""
    if not base_root or not os.path.isfile(disc_file(base_root, TALK)):
        return 'ja'
    return 'en' if 'en' in re.split('[_-]', base_label.split('@', 1)[0]) else 'id'


def names_id(man):
    """The mod id the resource names of its characters are made from (ui_tag, name_tag): the oldest one it had, so
    they never change."""
    return (man.get('former_ids') or [man['id']])[0]


def _disc_path_ok(path):
    return isinstance(path, str) and path.startswith('nativeWii/') and '\\' not in path and \
        not any(p in ('', '.', '..') for p in path.split('/'))


def character_dir(mod_id, char_id):
    """An extra character's folder on the disc: its files mirror its base's paths below it."""
    return f'nativeWii/roster/{mod_id}/{char_id}'


def skin_owner(man, path):
    """The mod whose extra character this file changes: `path` below nativeWii/roster/<that mod>/<character>/ and that
    mod in `requires` (a skin). None for any other file."""
    parts = path.split('/')
    if len(parts) < 5 or parts[:2] != ['nativeWii', 'roster'] or parts[2] == man.get('id'):
        return None
    req = man.get('requires')
    return parts[2] if isinstance(req, list) and parts[2] in req else None


def _check_skin(f):
    """A skin's file: members put into one ARC of another mod's character, new ones whole (add), the ones the character has
    as a difference from its own (patch). Nothing in it is measured against the disc, so no from and no orig_size."""
    where = f"file {f.get('path')!r}"
    if f.get('kind') != 'arc' or not str(f.get('path')).endswith('.arc'):
        return [f'{where}: a skin may only change ARC files of the character (kind arc)']
    err = []
    if any(isinstance(m, dict) and m.get('op') not in ('add', 'patch') for m in f.get('members') or []):
        err.append(f"{where}: a skin's members must be op add or patch")
    if 'from' in f or 'orig_size' in f or 'lang' in f:
        err.append(f'{where}: a skin has no from, no orig_size and no lang')
    return err


def _check_characters(man, paths):
    """draft 3 `characters`: extra playable characters, each on a base character's moveset."""
    chars = man.get('characters')
    if chars is None:
        chars = []
    err = []
    if not isinstance(chars, list):
        return ['characters must be a list']
    mod_id = man.get('id') if isinstance(man.get('id'), str) else '?'
    ids = set()
    for c in chars:
        cid = c.get('id') if isinstance(c, dict) else None
        where = f'character {cid!r}'
        if not isinstance(cid, str) or not CHAR_ID_RE.match(cid):
            err.append(f'{where}: id must match [a-z0-9_]{{1,24}}')
            continue
        if cid in ids:
            err.append(f'{where}: listed twice')
        ids.add(cid)
        if not isinstance(c.get('base'), int) or not 0 <= c['base'] < BASE_COUNT:
            err.append(f'{where}: base must be a character id 0..{BASE_COUNT - 1}')
        if c.get('costume', 1) not in (0, 1):
            err.append(f'{where}: costume must be 0 (the base\'s costume 1 files) or 1 (costume 2, _2p)')
        names = c.get('names')
        if not isinstance(names, dict) or not isinstance(names.get('en'), str) or not names['en'].strip():
            err.append(f'{where}: names.en missing')
        elif any(not isinstance(v, str) or len(v) > 40 for v in names.values()):
            err.append(f'{where}: names must be strings of at most 40 characters')
        if c.get('voice', 'base') != 'base':
            err.append(f'{where}: voice must be "base" (own voices are not supported yet)')
        if c.get('unlock', 'always') not in ('always', 'with_base'):
            err.append(f'{where}: unlock must be "always" or "with_base"')
        if c.get('group', 'mod') not in ROSTER_GROUP_IDS:
            err.append(f'{where}: group must be one of {", ".join(ROSTER_GROUP_IDS)}')
        if 'element' in c and c['element'] not in ROSTER_ELEMENTS:
            err.append(f'{where}: element must be one of {", ".join(ROSTER_ELEMENTS)}')
        st = c.get('stats')
        if st is not None and not (isinstance(st, dict) and set(st) == {'hp', 'attack', 'defense'} and
                                   all(isinstance(v, (int, float)) and not isinstance(v, bool) for v in st.values()) and
                                   1000 <= st['hp'] <= 99999 and 0 <= st['attack'] <= 2000 and
                                   0 <= st['defense'] <= 2000):
            err.append(f'{where}: stats must be {{"hp": 1000..99999, "attack": 0..2000, "defense": 0..2000}}')
        if not isinstance(c.get('own_names', False), bool):
            err.append(f'{where}: own_names must be true or false')
        hide = c.get('hide_weapon_slots', [])
        if not isinstance(hide, list) or any(not isinstance(k, int) or not 0 <= k < 12 for k in hide):
            err.append(f'{where}: hide_weapon_slots must be a list of weapon slots 0..11')
        wa = c.get('weapon_attack')
        if wa is not None and not (isinstance(wa, list) and 1 <= len(wa) <= 7 and
                                   all(isinstance(v, int) and not isinstance(v, bool) and -1 <= v <= 9999 for v in wa)):
            err.append(f'{where}: weapon_attack must be a list of up to 7 base attacks (weapon types 0..6, -1..9999)')
        prefix = character_dir(mod_id, cid) + '/'
        own = [p for p in paths if p.startswith(prefix)]
        if not own:
            err.append(f'{where}: no files below {prefix}')
        base = c.get('base') if isinstance(c.get('base'), int) else -1
        tag = f'/pl{base:03d}'
        for p in own:
            rel = p[len(prefix):]
            if rel in ('ui.arc', 'portrait.arc'):
                continue                      # its select-screen textures: the face; the portrait and name card
            if rel == 'moveset.toml':
                continue                      # its own moves for the roster player class (a text file, kind file)
            if not rel.startswith('rom/'):
                err.append(f'{where}: {p}: must be ui.arc, portrait.arc, moveset.toml or mirror a disc path (rom/...) '
                           'below its folder')
            elif rel.startswith('rom/player/') and tag not in rel:
                err.append(f'{where}: {p}: player files must be its base\'s (pl{base:03d})')
    for p in paths:
        if p.startswith('nativeWii/roster/') and not any(p.startswith(character_dir(mod_id, i) + '/') for i in ids):
            err.append(f'file {p!r}: below nativeWii/roster/ but no character of this mod owns it')
    return err


def _check_ops(f, kind, names):
    if kind == 'file':
        return _check_op(f, False, names)
    ms = f.get('members')
    if not isinstance(ms, list) or not ms:
        return ['members missing']
    err, keys = [], set()
    for m in ms:
        err += _check_op(m, True, names)
        k = (m.get('member'), m.get('type'))
        if k in keys:
            err.append(f'member {k[0]}:{k[1]} listed twice')
        keys.add(k)
    return err


def _check_op(o, member, names):
    err = []
    op = o.get('op')
    if op not in (MEMBER_OPS if member else FILE_OPS):
        return [f'unknown op {op!r}']
    if member:
        if not isinstance(o.get('member'), str) or not o['member'] or len(o['member'].encode('latin-1', 'replace')) >= 64:
            err.append('member name missing or too long')
        if not isinstance(o.get('type'), str) or not TYPE_RE.match(o['type']):
            err.append('type must be 8 lowercase hex digits')
        if op != 'remove' and not (isinstance(o.get('flags'), int) and 0 <= o['flags'] <= 7):
            err.append('flags must be 0..7')
    if 'copy' in o:
        err += _check_copy(o, member)
    if op in ('patch', 'replace', 'remove'):
        if not isinstance(o.get('src_size'), int) or not SHA1_RE.match(str(o.get('src_sha1', ''))):
            err.append(f'{op}: src_size/src_sha1 missing')
    if op in ('patch', 'replace', 'add'):
        if not isinstance(o.get('dst_size'), int) or not SHA1_RE.match(str(o.get('dst_sha1', ''))):
            err.append(f'{op}: dst_size/dst_sha1 missing')
        pl = o.get('payload')
        if 'copy' in o:
            pass
        elif not isinstance(pl, str) or not pl.startswith('payload/'):
            err.append(f'{op}: payload missing')
        elif names is not None and pl not in names:
            err.append(f'{op}: payload {pl} not in the package')
        elif op == 'patch' and not pl.endswith('.vcdiff'):
            err.append('patch: payload must be a .vcdiff')
    if op == 'add' and member and 'after' in o and not isinstance(o['after'], str):
        err.append('add: after must be "member:type"')
    return err


def _has_copy(own):
    ms = own.get('members') if isinstance(own, dict) else None
    return isinstance(ms, list) and any(isinstance(m, dict) and 'copy' in m for m in ms)


def _check_copy(o, member):
    """`copy` of an add: the member of the player's own disc that it is, instead of a payload."""
    c = o['copy']
    if not member or o.get('op') != 'add':
        return ['copy: only an add into an ARC can have it']
    if 'payload' in o:
        return ['copy: instead of a payload, not with one']
    if not isinstance(c, dict) or set(c) != {'path', 'member', 'type'}:
        return ['copy must be {path, member, type}']
    err = []
    if not _disc_path_ok(c['path']) or c['path'].startswith('nativeWii/roster/'):
        err.append('copy: path must be a disc path below nativeWii/')
    try:
        ok = isinstance(c['member'], str) and 0 < len(c['member'].encode('latin-1')) < 64
    except UnicodeEncodeError:
        ok = False
    if not ok:
        err.append('copy: member name missing or too long')
    if not isinstance(c['type'], str) or not TYPE_RE.match(c['type']):
        err.append('copy: type must be 8 lowercase hex digits')
    return err


# ------------------------------------------------------------------------------------------------- merging
class Original:
    """Read-only access to the original JP disc files (a root folder), cached per file."""

    def __init__(self, root):
        self.root = root
        self.orders = {}        # path -> the original's members, of an ARC that lacks some on this (translated) disc
        self._arcs = {}

    def file(self, path):
        p = disc_file(self.root, path)
        if not os.path.isfile(p):
            return None
        with open(p, 'rb') as f:
            return f.read()

    def arc(self, path):
        if path not in self._arcs:
            d = self.file(path)
            self._arcs[path] = mtarc.Arc.parse(d) if d is not None else None
        return self._arcs[path]

    def order(self, path):
        arc = self.arc(path)
        return [mtarc.key_str(m.name, m.type) for m in arc.members] if arc is not None else []


def _resolve_ops(pkg, orig, below=(), lang=''):
    """Every op of one mod as it plays in `lang`, checked against the original disc (`below`: the (package, its result here)
    lower in the order, whose characters a skin changes). Returns {path: ('arc', [ops]) | ('file', result)}
    with ops = (op, name, type, flags, data|None, after). Raises ModError on the first failed check."""
    out = {}
    cache = {}

    def payload(name):
        if name not in cache:
            cache[name] = pkg.payload(name)
        return cache[name]

    def build_result(o, src, what, size=None):
        if o['op'] in ('patch', 'replace', 'remove') and (
                src is None or len(src) != (o['src_size'] if size is None else size) or sha1(src) != o['src_sha1']):
            # not the original: a translated disc may have the result already, or the package knows the way from it
            if src is None and o['op'] == 'remove' or src is not None and sha1(src) == o.get('dst_sha1'):
                return src
            discs = pkg.discs()
            if discs is None:
                raise ModError(f'{what}: ' + ('not on the original disc' if src is None else 'differs from the original disc (src_sha1)'))
            return discs.make(o, src, what)
        if o['op'] == 'remove':
            return None
        if o['op'] == 'patch':
            try:
                res = vcdiff.decode(src, payload(o['payload']), o['dst_size'])
            except vcdiff.VcdiffError as ex:
                raise ModError(f'{what}: {ex}') from None
        elif 'copy' in o:                        # a piece of the disc itself
            c, arc = o['copy'], None
            try:
                arc = orig.arc(c['path'])
                m = arc.get(c['member'], int(c['type'], 16)) if arc is not None else None
                res = m.data if m is not None else None
            except (mtarc.ArcError, zlib.error):
                res = None
            if res is None or len(res) != o['dst_size'] or sha1(res) != o['dst_sha1']:
                raise ModError(f'{what}: {c["path"]} {c["member"]}:{c["type"]} is not on the disc, or differs from the original disc (dst_sha1)')
        else:
            res = payload(o['payload'])
        if len(res) != o['dst_size'] or sha1(res) != o['dst_sha1']:
            raise ModError(f'{what}: result differs (dst_sha1)')
        return res

    for f in (in_lang(f, lang) for f in pkg.manifest['files']):
        path = f['path']
        owner = skin_owner(pkg.manifest, path)
        if owner:                                # a skin: members into an ARC of a character lower in the order
            char, theirs = next(((p, r[path]) for p, r in below if p.id == owner and path in r), (None, None))
            if char is None:
                raise ModError(f'{path}: the mod {owner} turned on has no such file (made for another version of it)')
            ops = []
            for m in f['members']:
                th, src = int(m['type'], 16), None
                if m['op'] == 'patch':
                    src = _own_member(theirs, orig, path, m['member'], th)
                    if src is None or len(src) != m['src_size'] or sha1(src) != m['src_sha1']:
                        raise ModError(f'{path} {m["member"]}:{m["type"]}: ' + other_version(pkg.manifest, char))
                ops.append(('add', m['member'], th, m.get('flags', 0), build_result(m, src, f'{path} {m["member"]}:{m["type"]}'),
                            m.get('after')))
            out[path] = ('arc', ops)
            continue
        src_path = f.get('from', path)           # draft 3: a copy of another disc file
        od = orig.file(src_path)
        if od is None and isinstance(f.get('orig_size'), int) and f['orig_size'] >= 0:
            raise ModError(f'{path}: not on the original disc')
        if f['kind'] == 'file':
            out[path] = ('file', build_result(f, od if f['op'] != 'add' else None, path, f.get('orig_size')))
            continue
        oa = orig.arc(src_path)
        if oa is None:
            raise ModError(f'{src_path}: not on the original disc')
        ops = []
        for m in f['members']:
            th = int(m['type'], 16)
            what = f'{path} {m["member"]}:{m["type"]}'
            src = None
            if m['op'] != 'add':
                om = oa.get(m['member'], th)
                src = om.data if om is not None else None
            data = build_result(m, src, what)
            ops.append((m['op'], m['member'], th, m.get('flags', 0), data, m.get('after')))
            if m['op'] != 'add' and oa.get(m['member'], th) is None and pkg.discs() is not None:
                orig.orders.setdefault(src_path, pkg.discs().order.get(src_path))
        out[path] = ('arc', ops, src_path) if src_path != path else ('arc', ops)
        if src_path != path and orig.file(path) is not None:
            raise ModError(f'{path}: a copy (from) can\'t replace a file the disc has')
    return out


def _own_member(theirs, orig, path, name, th):
    """A member of a character's ARC as its own package makes it from the original disc: what a skin's patch is measured
    against, whatever a translation or another skin does to it. None when the character has no such member."""
    if theirs[0] == 'file':
        try:
            m = mtarc.Arc.parse(theirs[1]).get(name, th)
        except mtarc.ArcError:
            return None
        return m.data if m is not None else None
    for op in theirs[1]:
        if (op[1], op[2]) == (name, th):
            return op[4]
    m = orig.arc(theirs[2] if len(theirs) > 2 else path).get(name, th)
    return m.data if m is not None else None


def other_version(man, char):
    """Why a skin's difference doesn't fit the character that is on, and which of the two is the older one."""
    made = (man.get('made_for') or {}).get(char.id)
    if not made or made == char.version:
        return f'the mod {char.id} has another one (made for another version of it)'
    older = version_key(char.version) < version_key(made)
    return f'made for {char.id} {made}, and {char.version} has another one: ' + (f'update {char.id}' if older else 'this mod needs an update')


def layer_key(base_label, mods):
    """sha1 of MERGE_TAG + base + per mod 'id@version:sha256' (base: 'jp' or 'id@version')."""
    s = MERGE_TAG + base_label + ''.join(f'{p.id}@{p.version}:{p.sha256}' for p in mods)
    return sha1(s.encode('utf-8'))


class MergeResult:
    def __init__(self):
        self.key = None
        self.applied = []        # packages applied, in order
        self.refused = []        # (package, reason)
        self.files = {}          # path -> bytes
        self.owners = {}         # path -> {member key str: mod id} (who wrote each touched member)
        self.warnings = []
        self.create = False      # a mod adds a file the disc (and the base) doesn't have


def _follow(kept):
    """Skins made for a former id of a character that is on (that id's own package being off): they paint the character
    under its present id, their paths and `requires` renamed. A mod that is nothing but such a skin comes right above
    the character when it is below. A former id stands for nothing else in `requires`. Returns the new list."""
    at = {p.id: i for i, p in enumerate(kept)}
    now = {old: p.id for p in kept for old in p.manifest.get('former_ids', []) if old not in at}
    out, above = [], {}
    for i, p in enumerate(kept):
        man = p.manifest
        owners = [skin_owner(man, f['path']) for f in man['files']]
        names = {o: now[o] for o in owners if o in now and now[o] not in man['requires']}
        if names:
            def path(f, o):
                return f if o not in names else dict(f, path='/'.join(['nativeWii/roster', names[o], *f['path'].split('/')[3:]]))
            p = copy.copy(p)
            p.manifest = dict(man, requires=[names.get(x, x) for x in man['requires']], files=[path(f, o) for f, o in zip(man['files'], owners)])
            if 'made_for' in man:
                p.manifest['made_for'] = {names.get(k, k): v for k, v in man['made_for'].items()}
        mine = set(owners)
        if len(mine) == 1 and mine <= set(names) and at[names[owners[0]]] > i:
            above.setdefault(names[owners[0]], []).append(p)
        else:
            out.append(p)
        out += above.pop(p.id, [])
    return out


def precheck(packages, base_label='jp', already=None):
    """The rules weighed before merging: {id: reason} of the mods that stay off. `packages` lowest priority first.
    Manifest errors and bases first; conflicts from the top of the order down (a mod is kept unless it clashes with
    one kept already, declared by either side, or one of them has an id the other has or had); then requires: each
    required mod kept and lower in the order, repeated until nothing changes."""
    return _weigh(packages, base_label, already)[0]


def _weigh(packages, base_label, already):
    """precheck's {id: reason}, and the mods that stay on in the order they are merged (_follow)."""
    refused = dict(already or {})
    base_id = base_label.split('@', 1)[0]
    seen = set()
    for p in packages:
        if p.id in refused:
            continue
        errs = p.check()
        if errs:
            refused[p.id] = 'manifest: ' + '; '.join(errs[:3])
        elif p.id in seen:
            refused[p.id] = 'the same id is already in the list'
        else:
            b = p.manifest.get('bases') or {}
            if b.get('any') is False and base_label not in b.get('tested', []) and base_id not in b.get('tested', []):
                refused[p.id] = 'made only for: ' + ', '.join(b.get('tested', []))
        seen.add(p.id)
    kept = []
    for p in reversed(packages):
        if p.id in refused:
            continue
        clash = [k for k in kept if k.id in p.manifest.get('conflicts', []) or p.id in k.manifest.get('conflicts', []) or
                 {k.id, *k.manifest.get('former_ids', [])} & {p.id, *p.manifest.get('former_ids', [])}]
        if clash:
            refused[p.id] = 'cannot be on together with ' + clash[-1].id
        else:
            kept.insert(0, p)
    kept = _follow(kept)
    again = True
    while again:
        again = False
        for i, p in enumerate(kept):
            for need in p.manifest.get('requires', []):
                at = next((j for j, k in enumerate(kept) if k.id == need), -1)
                if 0 <= at < i:
                    continue
                refused[p.id] = f'needs the mod {need}' + (' turned on' if at < 0 else ' below it in the order')
                del kept[i]
                again = True
                break
            if again:
                break
    return refused, kept


def _insert_at(arc, order, op, name, th, after):
    """Where a member the base lacks goes: after `after`, else after its neighbour in the original, else last
    (an add) or first (a patch/replace whose earlier neighbours are all gone)."""
    if after:
        an, _, at = after.rpartition(':')
        k = arc.find(an, int(at, 16)) if TYPE_RE.match(at) else -1
        if k >= 0:
            return k + 1
    key = mtarc.key_str(name, th)
    i = order.index(key) if op != 'add' and key in order else -1
    for j in range(i - 1, -1, -1):
        n, _, t = order[j].rpartition(':')
        k = arc.find(n, int(t, 16))
        if k >= 0:
            return k + 1
    return len(arc.members) if op == 'add' or i < 0 else 0


def merge(orig_root, packages, base_root=None, base_label='jp'):
    """The spec's algorithm. `packages`: the active mods' packages, lowest priority first. A mod whose op fails its
    check is refused and the rules are weighed again (it may break another mod's requires)."""
    orig = Original(orig_root)
    lang = base_lang(base_label, base_root)
    failed = {}
    while True:
        refused, kept = _weigh(packages, base_label, failed)
        active = []
        try:
            for p in kept:
                try:
                    active.append((p, _resolve_ops(p, orig, active, lang)))
                except ModError as ex:
                    failed[p.id] = str(ex)
                    raise
            break
        except ModError:
            continue
    res = MergeResult()
    res.refused = [(p, refused[p.id]) for p in packages if p.id in refused]
    res.applied = [p for p in packages if p.id not in refused]
    res.key = layer_key(base_label, res.applied)
    for path in sorted({path for _, ops in active for path in ops}):
        # draft 3: a copy starts from its source as the base has it (a translation's version of the base character's
        # file), and its ops were checked against the source's original
        src_path = next((ops[path][2] for _, ops in active if path in ops and len(ops[path]) > 2), path)
        bp = disc_file(base_root, src_path) if base_root else None
        from_base = None
        if bp and os.path.isfile(bp):
            with open(bp, 'rb') as f:
                from_base = f.read()
        od = orig.file(src_path)
        current = from_base if from_base is not None else od
        if src_path != path:
            res.create = True
        arc = None
        owners = res.owners.setdefault(path, {})
        for p, ops in active:
            if path not in ops:
                continue
            kind, body = ops[path][:2]
            if kind == 'file':
                current, arc = body, None
                owners.clear()
                owners[''] = p.id
                if od is None and from_base is None:
                    res.create = True
                continue
            if arc is None:
                arc = mtarc.Arc.parse(current)
            order = orig.orders.get(src_path) or orig.order(src_path)
            for op, name, th, flags, data, after in body:
                owners[mtarc.key_str(name, th)] = p.id
                i = arc.find(name, th)
                if op == 'remove':
                    if i >= 0:
                        del arc.members[i]
                elif i >= 0:
                    arc.members[i].set_data(data, flags)
                else:
                    arc.members.insert(_insert_at(arc, order, op, name, th, after),
                                       mtarc.Member(name, th, flags, data=data))
        res.files[path] = arc.build(6) if arc is not None else current  # 6: as the app packs (ArcDeflate.java)
    roster = roster_toml(res.applied)
    if roster is not None:
        res.files[ROSTER_PATH] = roster
        res.files[SELECT_ARC_PATH] = SELECT_ARC
        res.files[ELEMENT7_ARC_PATH] = ELEMENT7_ARC
        res.create = True
    return res


def _toml_str(s):
    return '"' + str(s).replace('\\', '\\\\').replace('"', '\\"') + '"'


def ui_tag(mod_id, char_id):
    """The member names of a character's ui.arc: roster\\<tag>\\face, \\cg, \\name (unique across mods)."""
    return sha1(f'{mod_id}/{char_id}'.encode('utf-8'))[:10]


def name_tag(mod_id, char_id):
    """A character's own resource-name token (own_names): 'r' + 4 base-36 digits of its ui tag, the same length as
    'plNNN' so its battle files' members and the references inside them are renamed in place ('plNNN' -> the tag,
    'wpNNN' -> 'w' + tag[1:]); the runtime maps the character's own requests by the same rule."""
    v = int(ui_tag(mod_id, char_id), 16) % 36 ** 4
    d = '0123456789abcdefghijklmnopqrstuvwxyz'
    s = ''
    for _ in range(4):
        s = d[v % 36] + s
        v //= 36
    if s[0] == 'p':   # never 'w' + 'p' + digits, a weapon token of the game's own
        s = 'q' + s[1:]
    return 'r' + s


def _toml_num(v):
    """A TOML float (attack and defense are the game's floats)."""
    return repr(float(v))


def roster_toml(packages):
    """The runtime's list of extra characters (nativeWii/roster/roster.toml) from the applied mods, lowest priority
    first: the select pages' groups ([[group]], page order), then one [[character]] each, in that order (the order of
    the extra slots within a group). None when no mod has one."""
    out = ['# Extra playable characters of the active mods (written by the mod applier; docs/sb3umod-spec.md).',
           'format = 1', f'base_title = {_toml_str(ROSTER_BASE_TITLE)}', '']
    for gid, title in ROSTER_GROUPS:
        out += ['[[group]]', f'id = {_toml_str(gid)}', f'title = {_toml_str(title)}', '']
    n = 0
    for p in packages:
        paths = [f['path'] for f in p.manifest.get('files', [])]
        for c in p.manifest.get('characters', []) or []:
            prefix = character_dir(p.id, c['id']) + '/'
            files = sorted(x[len(prefix):] for x in paths if x.startswith(prefix))
            names = c.get('names', {})
            out += ['[[character]]',
                    f'key = {_toml_str(p.id + "/" + c["id"])}',
                    f'mod_version = {_toml_str(p.version)}',
                    f'base = {int(c["base"])}',
                    f'costume = {int(c.get("costume", 1))}',
                    f'name_en = {_toml_str(names.get("en", ""))}',
                    f'name_id = {_toml_str(names.get("id", names.get("en", "")))}',
                    f'name_ja = {_toml_str(names.get("ja", ""))}',
                    f'unlock = {_toml_str(c.get("unlock", "always"))}',
                    f'group = {_toml_str(c.get("group", "mod"))}',
                    *([f'element = {_toml_str(c["element"])}'] if c.get('element') else []),
                    *([f'stats = [{int(c["stats"]["hp"])}, {_toml_num(c["stats"]["attack"])}, '
                       f'{_toml_num(c["stats"]["defense"])}]'] if c.get('stats') else []),
                    f'ui_tag = {_toml_str(ui_tag(names_id(p.manifest), c["id"]))}',
                    *([f'name_tag = {_toml_str(name_tag(names_id(p.manifest), c["id"]))}'] if c.get('own_names') else []),
                    *([f'hide_weapon_slots = [{", ".join(str(int(k)) for k in c["hide_weapon_slots"])}]']
                      if c.get('hide_weapon_slots') else []),
                    *([f'weapon_attack = [{", ".join(str(int(v)) for v in c["weapon_attack"])}]']
                      if c.get('weapon_attack') else []),
                    f'dir = {_toml_str("/" + prefix[:-1])}',
                    'files = [' + ', '.join(_toml_str(x) for x in files) + ']', '']
            n += 1
    return ('\n'.join(out) + '\n').encode('utf-8') if n else None


def select_canvas_tex():
    """The page title canvas: an MT TEX (NW4R TEX0 in a one-texture BRRES, as Mod Studio's buildTex) of 512x64 RGB5A3,
    all texels 0 (clear). The runtime draws each page's title into its pixels."""
    import struct
    w, h, fmt, name, folder = 512, 64, 5, 'select_title', 'Textures(NW4R)'
    data = bytes(w * h * 2)
    str_len = lambda x: (4 + len(x) + 1 + 3) & ~3
    strings = 0xE0 + len(data)
    total = (strings + str_len(folder) + str_len(name) + 0x1C + 31) & ~31
    d = bytearray(total)
    d[0:4] = b'\0XET'
    struct.pack_into('>II', d, 4, 0x87, 0x20)
    d[0x20:0x24] = b'bres'
    d[0x24:0x28] = b'\xFE\xFF\0\0'
    struct.pack_into('>IHH', d, 0x28, total - 0x20, 0x10, 2)
    d[0x30:0x34] = b'root'
    struct.pack_into('>I', d, 0x34, 0x58)

    def bit(n):
        return (len(n) - 1) * 8 + (ord(n[-1]).bit_length() - 1)

    def put_dict(at, name_abs, data_abs, b):
        struct.pack_into('>II', d, at, 0x28, 1)
        struct.pack_into('>H', d, at + 8, 0xFFFF)
        struct.pack_into('>H', d, at + 12, 1)
        struct.pack_into('>H', d, at + 24, b)
        struct.pack_into('>HH', d, at + 28, 0, 1)
        struct.pack_into('>ii', d, at + 32, name_abs - at, data_abs - at)
    folder_str = strings + 4
    name_str = strings + str_len(folder) + 4
    put_dict(0x38, folder_str, 0x60, bit(folder))
    put_dict(0x60, name_str, 0xA0, bit(name))
    t = 0xA0
    d[t:t + 4] = b'TEX0'
    struct.pack_into('>IIi', d, t + 4, 0x40 + len(data), 3, 0x20 - t)
    struct.pack_into('>IiI', d, t + 0x10, 0x40, name_str - t, 0)
    struct.pack_into('>HHII', d, t + 0x1C, w, h, fmt, 1)
    struct.pack_into('>ff', d, t + 0x28, 0.0, 0.0)
    d[0xE0:0xE0 + len(data)] = data
    struct.pack_into('>I', d, strings, len(folder))
    d[strings + 4:strings + 4 + len(folder)] = folder.encode('latin-1')
    struct.pack_into('>I', d, name_str - 4, len(name))
    d[name_str:name_str + len(name)] = name.encode('latin-1')
    return bytes(d)


# nativeWii/roster/select.arc: one member roster\select\title (rTexture, zlib) = select_canvas_tex(). The same bytes
# in every applier (app ModLayer.SELECT_ARC, Mod Studio sb3umod.js SELECT_ARC_B64; test_sb3umod checks them).
SELECT_ARC_B64 = ('AENSQQAHAAFyb3N0ZXJcc2VsZWN0XHRpdGxlAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAJB9d'
                  '6wAAAOMACAoCAAAAWHja7c09SgQxGAbgb1bsRDzClmtn4QFstrWQAadSUFIIKwszWbC08woewjMas1FEZKxsnyfk78ubJIZ1HxEv'
                  'tS9jxt2YpvdSF123jJNYjNttrruh9tW+WtrZjwuPbexqe/vKzOduvnOvdb6IP/Tr4axm9ucHpZTnlu3a/7H4vHf462UAAAAAAAAA'
                  'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAACYc9ynp7wb07S6vD6/Om21oylt'
                  '0n2+zQ95k/7z+Af+PB4b')
SELECT_ARC = base64.b64decode(SELECT_ARC_B64)

# nativeWii/roster/element7.arc: element 7's (quake, 揺) icon, one member roster\element7\icon (rTexture, zlib, 128x128
# RGB5A3 laid out like the game's element atlas common_008, the 32x32 icon in cell 0; our own drawing).
# The runtime (utage_element7.cpp) puts it on the element panes while element 7 shows. The same bytes in
# every applier (app ModLayer.ELEMENT7_ARC_B64; test_sb3umod checks them).
ELEMENT7_ARC_B64 = ('AENSQQAHAAFyb3N0ZXJcZWxlbWVudDdcaWNvbgAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAJB9d'
                    '6wAABKAABAoCAAAAWHja7dnBa9tWAAZweaI4l23Jf5AsYUluHhvsmikuTcwYoWQstwXJGp69NpBm0GOaWJu8auCDDj740KRWiMEq'
                    '8cEHHXSwizV0UIYHOTSHwOxNAQeU4kIHOSx7T7KytY3pxugY9PsJ50nW05Pa8L2n98IsXV1kGOZb8hllLsGvird+P6d7d0aZYeaN'
                    '1ZWVNXKwRD5T5BM5p+cif7nghv+TfLNe6de5vN4XF/UKpJxhBli8uhQjdeh59vz8fD2ou77kn1xn6PGV51r+DwzTW47EGJkLjmP+'
                    'dwuMqs0wSlJP1z1t2vQMvWiF/6mqtuBfZXrlhCLMMEXXcMz9raFBd5C5GLkDAwCvTOy5VNOMBgmWOZrgWmWUWY4Ujw1H1WoVkt35'
                    'ulfNFDSFL1p5gWyb5r42RPfULD26ZCPfalOm5+/zpNamuun/zPrXZw29YC2TrldPkJYVlbRc0Kp3615wvuiGzxb0Hgyjp2nvMcwY'
                    '5Gm06bD/edm/DOD1NcMUrKDUM/0y0S/TZBR2tqJ5wagEWSX58lNazSh8mN+XbWH2Sa+wTY54M+6lFKH08Gm5l1O43U6VzfOO1pMP'
                    'LHPizO6mbNGRejl30hZt0b+a3KW4EbRhi5WGSkpHaibVDXpmK2o6hhM8CX1KNavwejq4H+mLrODVSc/0y0S/TM/gFw/Qz/mgMsz5'
                    'oPIi4cFev1Q4P7P3dxsK1xSflr2Uyh9Fad53H9KjA6spduccySbnjqIk55J7jR79uTlSuBnjeZ7mfa9D3iI2W1KpQVs3JyqderzA'
                    'hzl/oRRoP1DNhDkfVAIg/383/2pYZmmp+lkvbHSvHUYVoTbhj+dkJCcJlwsb7lyv3CtXWYM1J2yxmzqK1pN7nV7uzG6TkZ2O745G'
                    'k16P19i9zl5nt1HpdFOOVGMP3DPbkSod0kLOjLcnH7n1OG2b9BCSJ3sp2lP0cvQ9wZZK23lBEaoZWp/m3ZHq8fxHtDTGFQ75B/gH'
                    '+U88Ow8oWH7Os4oQvPcrfDAPUDfDeUGVpWlvkyyT8ZzkudSosc1kS1Lo7Hx7t9HaCUZzmtVwVLfpqM4243aSvMXHa+O0nzBYe4f2'
                    'DJVOq9nSmmKNbT9wFTvZkx+59Fq/hSTZpOass/NkuBlvZ35773AozPnBDwarcHq6W6k06FPu/Vz6xSDzgou8J56dB4TzAoDXXmTw'
                    'apg8G6zz0bW/fDboF0bJfqhoKYLM3fuV1Pnup4/dU33uyfV2qzz/zhg/plqGc/h9d7/5jTFh5Gqy++PJiMLJY2qJ1tdI76HwpyP1'
                    'k+aJ99jIyWMyp00qHJ1L+O8cwr1jw/FOuw9qbOm+/m7xjj5vnpLZvlfTC5bpbQ3RvwFU08a+Ni3PVu/ms3QNcLn/Zxr2/XCdLxLB'
                    'LxjgVb4/KMKVT+ne8Avngt6jaAW9h+nR3mO5v9749uMYE6zmlxOmv7q/wBSPgwSHPRJdzb+8ZQAAAAAAAAAAAAAAAAAAAAAAAAAA'
                    'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAID/hbcWxdtrX6+Kt6Y++eyD69P+d2+KX4k3xJtrH37+pbBy8180/gdgt/Hw')
ELEMENT7_ARC = base64.b64decode(ELEMENT7_ARC_B64)


def riivolution_xml(create=False, patch_id='sb3umods', folder='/sb3umods', name='Mods'):
    """The layer's XML; create="true" only when a mod adds a file the disc doesn't have."""
    return ('<wiidisc version="1" root="">\n'
            '  <id game="S3H" disc="0" version="0" />\n'
            '  <options>\n'
            f'    <section name="Sengoku Basara 3 Utage ({name})">\n'
            f'      <option name="{name}" default="1">\n'
            '        <choice name="Aktif">\n'
            f'          <patch id="{patch_id}" />\n'
            '        </choice>\n'
            '      </option>\n'
            '    </section>\n'
            '  </options>\n'
            f'  <patch id="{patch_id}">\n'
            f'    <folder external="{folder}" disc="/nativeWii" create="{"true" if create else "false"}" recursive="true" />\n'
            '  </patch>\n'
            '</wiidisc>\n')


def write_layer(res, out_dir, layout='files', xml_name='S3HJ08_mods.xml'):
    """layout 'files': out/<disc path>; 'riivolution': out/riivolution/<xml> + out/sb3umods/<path below nativeWii>."""
    written = []
    for path, data in sorted(res.files.items()):
        rel = path if layout == 'files' else 'sb3umods/' + path[len('nativeWii/'):]
        p = os.path.join(out_dir, *rel.split('/'))
        os.makedirs(os.path.dirname(p), exist_ok=True)
        with open(p, 'wb') as f:
            f.write(data)
        written.append(rel)
    if layout == 'riivolution':
        p = os.path.join(out_dir, 'riivolution', xml_name)
        os.makedirs(os.path.dirname(p), exist_ok=True)
        with open(p, 'w', encoding='utf-8', newline='\n') as f:
            f.write(riivolution_xml(res.create))
        written.append('riivolution/' + xml_name)
    return written


def member_manifest(res):
    """What an independent applier must reproduce: per file every member (order, name, type, flags, size, sha1 of
    the decompressed bytes) plus who wrote it. Whole-file sha1s are informative only (deflate output differs)."""
    files = {}
    for path, data in sorted(res.files.items()):
        ent = {'size': len(data), 'sha1': sha1(data), 'owners': res.owners.get(path, {})}
        if data[:4] == mtarc.MAGIC:
            arc = mtarc.Arc.parse(data)
            ent['arc_version'] = arc.version
            ent['members'] = [{'member': m.name, 'type': f'{m.type:08x}', 'flags': m.flags, 'size': m.size,
                               'sha1': sha1(m.data)} for m in arc.members]
        files[path] = ent
    return {'key': res.key, 'create': res.create,
            'mods': [{'id': p.id, 'version': p.version, 'sha256': p.sha256} for p in res.applied],
            'refused': [{'id': p.id, 'reason': r} for p, r in res.refused], 'warnings': res.warnings, 'files': files}


# ------------------------------------------------------------------------------------------------- building
class DiscIndex:
    """(member name, type) -> ARC paths holding it, over every .arc of a root (entry tables only; cached as JSON)."""

    def __init__(self, root, cache=None, log=print):
        self.root = root
        self.by_key = {}
        data = None
        if cache and os.path.isfile(cache):
            with open(cache, encoding='utf-8') as f:
                data = json.load(f)
            if data.get('root') != os.path.abspath(root):
                data = None
        if data is None:
            log(f'indexing ARC members under {root} (once)...')
            arcs = {}
            nat = os.path.join(root, 'nativeWii')
            for dp, dn, fn in os.walk(nat):
                dn.sort()
                rel_dir = os.path.relpath(dp, root).replace('\\', '/')
                if rel_dir.startswith(('nativeWii/sound', 'nativeWii/movie')):
                    continue
                for f in sorted(fn):
                    if not f.endswith('.arc'):
                        continue
                    try:
                        _, tbl = mtarc.read_table(os.path.join(dp, f))
                    except (mtarc.ArcError, OSError):
                        continue
                    arcs[rel_dir + '/' + f] = [[t[0], f'{t[1]:08x}'] for t in tbl]
            data = {'root': os.path.abspath(root), 'arcs': arcs}
            if cache:
                os.makedirs(os.path.dirname(os.path.abspath(cache)), exist_ok=True)
                with open(cache, 'w', encoding='utf-8') as f:
                    json.dump(data, f)
        for path, ms in data['arcs'].items():
            for name, th in ms:
                self.by_key.setdefault((name, th), []).append(path)

    def holders(self, name, type_hex):
        return self.by_key.get((name, type_hex), [])


def default_index_cache(root):
    base = os.environ.get('LOCALAPPDATA') or os.path.join(os.path.expanduser('~'), '.cache')
    tag = hashlib.sha1(os.path.abspath(root).lower().encode('utf-8')).hexdigest()[:12]
    return os.path.join(base, 'sb3umod', f'index_{tag}.json')


def find_xdelta():
    for c in (os.environ.get('SB3UMOD_XDELTA'), shutil.which('xdelta3')):
        if c and os.path.isfile(c):
            return c
    return None


EFL, ECO, E2D, MEF = 0x6d5ae854, 0x76042fd2, 0x276de8b7, 0x052cce4e       # an effect, a character's list of them, a picture, their calls
EAN, TEX, PLT, RMD = 0x4e397417, 0x241f5deb, 0x619cf7e7, 0x58a15856       # what an effect names
NAMED = re.compile(rb'(?:effect|model|ui|stage)\\[\x20-\x7e]{3,90}')


def _named(data):
    return {x.decode('ascii') for x in NAMED.findall(data)}


def _effects_along(ops, into, arc, eco, effects, added, effect):
    """What the mod ADDS for its effects goes into the copy too (`into`, the ops of the character's file as an opponent, whose
    original is `arc`): the effects its list (`eco`, None: the list is unchanged) names, and the pictures and models of the
    changed and new effects. Without them the opponent crashes. Pictures stand before the ARC's first effect, effects before
    the list, as in the game's own files. The same rule as buildPackage of the studio (docs/modstudio/js/sb3umod.js).
    added(op) -> the bytes of an added member, effect(name) -> those of a changed effect. Returns what was put in."""
    adds = [x for x in ops if x['op'] == 'add']
    listed = [x for x in adds if eco is not None and x['member'].lower().startswith('effect\\')]
    need = set()
    for data in [effect(n) for n in effects] + [added(x) for x in listed if int(x['type'], 16) == EFL]:
        need |= _named(data)
    for x in adds:
        if int(x['type'], 16) == RMD and x['member'] in need:
            need |= _named(added(x))
    out = []
    order = [(m.name, m.type) for m in arc.members]
    for x in adds:
        th = int(x['type'], 16)
        key = (x['member'], th)
        if x not in listed and not (x['member'] in need and th in (EAN, TEX, PLT, RMD)):
            continue
        if key in order or any(y['member'] == key[0] and int(y['type'], 16) == th for y in into):
            continue
        before = [i for i, (n, t) in enumerate(order)
                  if ((n, t) == (eco, ECO) if th in (EFL, E2D) else t in (EFL, E2D, ECO, MEF))]
        at = before[0] if before else len(order)
        c = {k: v for k, v in x.items() if k != 'after'}
        if before and at > 0:
            c['after'] = mtarc.key_str(*order[at - 1])
        order.insert(at, key)
        into.append(c)
        out.append('+ ' + x['member'])
    return out


def build(mod_files, orig_root, meta, base_root=None, copies=True, index_cache=None, xdelta=None, log=print,
          sources=None, characters=None):
    """mod_files: {disc path: local file of the modified version}. Returns (manifest, {payload name: bytes}).

    Members equal to the original are not shipped; members equal to the translated base (base_root) are the
    translation's and are not shipped either. With `copies`, every ARC of the original disc holding the same original
    member (same name, type and sha1) gets the same op (spec: Copies of shared resources)."""
    orig = Original(orig_root)
    payloads = {}
    by_content = {}          # (src sha1, dst sha1, op) -> payload name (copies share one payload)
    files = {}

    def put_payload(src, dst, op):
        k = (sha1(src) if src is not None else '', sha1(dst), op)
        if k in by_content:
            return by_content[k]
        n = len(payloads) + 1
        if op == 'patch':
            pl = vcdiff.encode_xdelta(src, dst, xdelta) if xdelta else vcdiff.encode(src, dst)
            assert vcdiff.decode(src, pl, len(dst)) == dst
            name = f'payload/{n:04d}.vcdiff'
        else:
            pl = dst
            name = f'payload/{n:04d}.bin'
        payloads[name] = pl
        by_content[k] = name
        return name

    member_ops = []          # (path, name, type_hex, op dict, src bytes) for the copies finder
    mods = {}                # path: the modified ARC
    for path in mod_files:
        if not path.startswith('nativeWii/') or '\\' in path or any(x in ('', '.', '..') for x in path.split('/')):
            raise ModError(f'{path}: a mod path must be a disc path below nativeWii/ (forward slashes)')
    sources = dict(sources or {})
    for path in sorted(mod_files):
        with open(mod_files[path], 'rb') as fh:
            mod = fh.read()
        src = sources.get(path, path)
        if src != path and orig.file(path) is not None:
            raise ModError(f'{path}: a copy (from {src}) can\'t replace a file the disc has')
        od = orig.file(src)
        if src != path and od is None:
            raise ModError(f'{path}: its source {src} is not on the original disc')
        bd = None
        if base_root and os.path.isfile(disc_file(base_root, src)):
            with open(disc_file(base_root, src), 'rb') as fh:
                bd = fh.read()
        if mod[:4] == mtarc.MAGIC and od is not None and od[:4] == mtarc.MAGIC:
            ma = mods[path] = mtarc.Arc.parse(mod)
            oa = mtarc.Arc.parse(od)
            ba = mtarc.Arc.parse(bd) if bd is not None and bd[:4] == mtarc.MAGIC else None
            ops = []
            prev = None
            for m in ma.members:
                om = oa.get(m.name, m.type)
                th = f'{m.type:08x}'
                if om is not None and om.data == m.data:
                    if om.flags != m.flags:
                        log(f'  note: {path} {m.name}: only the flags differ; not shipped')
                    prev = m
                    continue
                bm = ba.get(m.name, m.type) if ba is not None else None
                if bm is not None and bm.data == m.data:
                    prev = m
                    continue                     # the translation's member
                if om is not None:
                    o = {'member': m.name, 'type': th, 'flags': m.flags, 'op': 'patch',
                         'src_size': om.size, 'src_sha1': sha1(om.data),
                         'dst_size': m.size, 'dst_sha1': sha1(m.data),
                         'payload': put_payload(om.data, m.data, 'patch')}
                    if src == path:      # a character's copy never changes the enemy copies of its base
                        member_ops.append((path, m.name, th, o, om.data))
                else:
                    o = {'member': m.name, 'type': th, 'flags': m.flags, 'op': 'add',
                         'dst_size': m.size, 'dst_sha1': sha1(m.data),
                         'payload': put_payload(None, m.data, 'add')}
                    if prev is not None:
                        o['after'] = mtarc.key_str(prev.name, prev.type)
                ops.append(o)
                prev = m
            mod_keys = {m.key for m in ma.members}
            for om in oa.members:
                if om.key not in mod_keys:
                    o = {'member': om.name, 'type': f'{om.type:08x}', 'op': 'remove',
                         'src_size': om.size, 'src_sha1': sha1(om.data)}
                    ops.append(o)
                    if src == path:
                        member_ops.append((path, om.name, o['type'], o, om.data))
            if src != path and not ops:      # an unchanged copy: one op keeps the file (a no-op patch of a member)
                m0 = oa.members[0]
                ops.append({'member': m0.name, 'type': f'{m0.type:08x}', 'flags': m0.flags, 'op': 'patch',
                            'src_size': m0.size, 'src_sha1': sha1(m0.data), 'dst_size': m0.size,
                            'dst_sha1': sha1(m0.data), 'payload': put_payload(m0.data, m0.data, 'patch')})
            if ops:
                files[path] = {'path': path, 'kind': 'arc', 'orig_size': len(od), 'members': ops}
                if src != path:
                    files[path]['from'] = src
        else:
            if od is not None and od == mod:
                continue
            if bd is not None and bd == mod:
                continue
            if od is not None:
                f = {'path': path, 'kind': 'file', 'orig_size': len(od), 'op': 'patch',
                     'src_size': len(od), 'src_sha1': sha1(od), 'dst_size': len(mod), 'dst_sha1': sha1(mod),
                     'payload': put_payload(od, mod, 'patch')}
            else:
                f = {'path': path, 'kind': 'file', 'op': 'add',          # a new file: no orig_size
                     'dst_size': len(mod), 'dst_sha1': sha1(mod), 'payload': put_payload(None, mod, 'add')}
            files[path] = f
    copies_found = []
    fx = {}                  # (path, other): [its list of effects or None, the changed effects] of a copy
    if copies and member_ops:
        idx = DiscIndex(orig_root, index_cache or default_index_cache(orig_root), log)
        for path, name, th, o, src in member_ops:
            for other in idx.holders(name, th):
                if other == path or other in mod_files:
                    continue
                om = mtarc.read_member(disc_file(orig_root, other), name, int(th, 16))
                if om is None or sha1(om) != o['src_sha1']:
                    continue
                f = files.setdefault(other, {'path': other, 'kind': 'arc',
                                             'orig_size': os.path.getsize(disc_file(orig_root, other)),
                                             'members': []})
                if any(x['member'] == name and x['type'] == th for x in f['members']):
                    continue
                c = dict(o)
                if c['op'] != 'remove':
                    oflags = mtarc.Arc.parse(orig.file(other)).get(name, int(th, 16)).flags
                    src_flags = orig.arc(path).get(name, int(th, 16)).flags
                    c['flags'] = c['flags'] if c['flags'] != src_flags else oflags
                f['members'].append(c)
                copies_found.append((other, name))
                # a model patched here may name textures the mod ADDS next to it: the copy's ARC gets them too
                if th == '58a15856' and c['op'] == 'patch':
                    for x in files[path]['members']:
                        if x['op'] == 'add' and x['type'] == '241f5deb' and \
                                not any(y['member'] == x['member'] and y['type'] == x['type'] for y in f['members']):
                            f['members'].append(dict(x))
                            copies_found.append((other, '+ ' + x['member']))
                if int(th, 16) in (ECO, EFL) and c['op'] == 'patch':
                    of = fx.setdefault((path, other), [None, []])
                    if int(th, 16) == ECO:
                        of[0] = name
                    else:
                        of[1].append(name)
        for (path, other), (eco, effects) in fx.items():
            along = _effects_along(files[path]['members'], files[other]['members'], orig.arc(other), eco, effects,
                                   added=lambda x: payloads[x['payload']],
                                   effect=lambda n, p=path: mods[p].get(n, EFL).data)
            copies_found += [(other, n) for n in along]
    draft3 = bool(characters) or any('from' in f for f in files.values())
    man = {'format': 'sb3umod', 'format_version': 3 if meta.get('former_ids') else 2 if draft3 else 1, 'game': GAME}
    man.update(meta)
    if characters:
        man['characters'] = characters
    man.setdefault('requires', [])
    man.setdefault('conflicts', [])
    man['files'] = [files[p] for p in sorted(files)]
    return man, payloads, copies_found


def write_package(path, man, payloads, extra=None):
    """Zip: mod.json (stored first), payloads deflated, extra {name: bytes} (textures/, preview.jpg)."""
    errs = check_manifest(man, set(payloads) | set(extra or {}))
    if errs:
        raise ModError('manifest: ' + '; '.join(errs))
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, 'w', zipfile.ZIP_DEFLATED, compresslevel=9) as z:
        z.writestr(zipfile.ZipInfo('mod.json', (2026, 1, 1, 0, 0, 0)),
                   json.dumps(man, indent=1, ensure_ascii=False).encode('utf-8'), zipfile.ZIP_DEFLATED)
        for name in sorted(payloads):
            z.writestr(zipfile.ZipInfo(name, (2026, 1, 1, 0, 0, 0)), payloads[name], zipfile.ZIP_DEFLATED)
        for name in sorted(extra or {}):
            z.writestr(zipfile.ZipInfo(name, (2026, 1, 1, 0, 0, 0)), extra[name], zipfile.ZIP_DEFLATED)
    data = buf.getvalue()
    with open(path, 'wb') as f:
        f.write(data)
    return sha256(data)


def carried(pkg):
    """What a skin brings itself of the members it changes: [(path, member, type, op, bytes of its own, size)]. All of an
    `add`; of a patch only what isn't taken from the character's own member (docs/sb3umod-spec.md "What a skin carries")."""
    out = []
    for f in pkg.manifest['files']:
        for m in f['members'] if skin_owner(pkg.manifest, f['path']) else []:
            own = m['dst_size'] if m['op'] == 'add' else vcdiff.own_bytes(pkg.payload(m['payload']))
            out.append((f['path'], m['member'], m['type'], m['op'], own, m['dst_size']))
    return out


def verify(pkg, orig_root=None, below=()):
    """Structural check, then (with the original disc) every op decoded and checked. `below`: the packages of the
    characters a skin changes. Returns a list of problems."""
    errs = pkg.check()
    if errs or not orig_root:
        return errs
    try:
        orig = Original(orig_root)
        chars = [(p, _resolve_ops(p, orig)) for p in below]
        for lang in ('', *LANGS):               # the normal lists, then only what a language brings of its own
            p = copy.copy(pkg)
            p.manifest = dict(pkg.manifest, files=[f for f in pkg.manifest['files'] if not lang or lang in f.get('lang', {})])
            _resolve_ops(p, orig, chars, lang)
    except ModError as ex:
        errs.append(str(ex))
    return errs
