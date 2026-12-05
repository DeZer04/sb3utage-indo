""".sb3umod v1 packages (docs/sb3umod-spec.md): read, check, build from modified files, merge onto a base.

Paths are disc paths below the disc's files/ folder with forward slashes ('nativeWii/rom/...'). A "root" is a folder
that holds nativeWii/ (an extracted disc's files/ folder, or a translation patch's S3HJ08/ folder).
"""
import hashlib
import io
import json
import os
import re
import zipfile

import mtarc
import vcdiff

FORMAT_VERSION = 1
GAME = 'S3HJ08'
ID_RE = re.compile(r'^[a-z0-9_-]{1,40}$')
TYPE_RE = re.compile(r'^[0-9a-f]{8}$')
SHA1_RE = re.compile(r'^[0-9a-f]{40}$')
MEMBER_OPS = ('patch', 'replace', 'add', 'remove')
FILE_OPS = ('patch', 'replace', 'add')
MERGE_TAG = 'sb3umod-merge-1'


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
        if not isinstance(path, str) or not path.startswith('nativeWii/') or '\\' in path or \
                any(p in ('', '.', '..') for p in path.split('/')):
            err.append(f'{where}: path must be a disc path below nativeWii/ with forward slashes')
        if path in seen_paths:
            err.append(f'{where}: listed twice')
        seen_paths.add(path)
        kind = f.get('kind')
        if kind == 'arc':
            ms = f.get('members')
            if not isinstance(ms, list) or not ms:
                err.append(f'{where}: members missing')
                continue
            keys = set()
            for m in ms:
                err += [f'{where}: {e}' for e in _check_op(m, True, names)]
                k = (m.get('member'), m.get('type'))
                if k in keys:
                    err.append(f'{where}: member {k[0]}:{k[1]} listed twice')
                keys.add(k)
        elif kind == 'file':
            err += [f'{where}: {e}' for e in _check_op(f, False, names)]
        else:
            err.append(f'{where}: kind must be "arc" or "file"')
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
    if op in ('patch', 'replace', 'remove'):
        if not isinstance(o.get('src_size'), int) or not SHA1_RE.match(str(o.get('src_sha1', ''))):
            err.append(f'{op}: src_size/src_sha1 missing')
    if op in ('patch', 'replace', 'add'):
        if not isinstance(o.get('dst_size'), int) or not SHA1_RE.match(str(o.get('dst_sha1', ''))):
            err.append(f'{op}: dst_size/dst_sha1 missing')
        pl = o.get('payload')
        if not isinstance(pl, str) or not pl.startswith('payload/'):
            err.append(f'{op}: payload missing')
        elif names is not None and pl not in names:
            err.append(f'{op}: payload {pl} not in the package')
        elif op == 'patch' and not pl.endswith('.vcdiff'):
            err.append('patch: payload must be a .vcdiff')
    if op == 'add' and member and 'after' in o and not isinstance(o['after'], str):
        err.append('add: after must be "member:type"')
    return err


# ------------------------------------------------------------------------------------------------- merging
class Original:
    """Read-only access to the original JP disc files (a root folder), cached per file."""

    def __init__(self, root):
        self.root = root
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


def _resolve_ops(pkg, orig):
    """Every op of one mod, checked against the original disc. Returns {path: ('arc', [ops]) | ('file', result)}
    with ops = (op, name, type, flags, data|None, after). Raises ModError on the first failed check."""
    out = {}
    cache = {}

    def payload(name):
        if name not in cache:
            cache[name] = pkg.payload(name)
        return cache[name]

    def build_result(o, src, what):
        if o['op'] in ('patch', 'replace', 'remove'):
            if src is None:
                raise ModError(f'{what}: not on the original disc')
            if len(src) != o['src_size'] or sha1(src) != o['src_sha1']:
                raise ModError(f'{what}: differs from the original disc (src_sha1)')
        if o['op'] == 'remove':
            return None
        if o['op'] == 'patch':
            try:
                res = vcdiff.decode(src, payload(o['payload']), o['dst_size'])
            except vcdiff.VcdiffError as ex:
                raise ModError(f'{what}: {ex}') from None
        else:
            res = payload(o['payload'])
        if len(res) != o['dst_size'] or sha1(res) != o['dst_sha1']:
            raise ModError(f'{what}: result differs (dst_sha1)')
        return res

    for f in pkg.manifest['files']:
        path = f['path']
        od = orig.file(path)
        if isinstance(f.get('orig_size'), int) and f['orig_size'] >= 0 and (od is None or len(od) != f['orig_size']):
            raise ModError(f'{path}: not the original disc\'s file (orig_size)')
        if f['kind'] == 'file':
            out[path] = ('file', build_result(f, od if f['op'] != 'add' else None, path))
            continue
        oa = orig.arc(path)
        if oa is None:
            raise ModError(f'{path}: not on the original disc')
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
        out[path] = ('arc', ops)
    return out


def layer_key(base_label, mods):
    """sha1 of 'sb3umod-merge-1' + base + per mod 'id@version:sha256' (base: 'jp' or 'id@version')."""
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


def precheck(packages, base_label='jp', already=None):
    """The rules weighed before merging: {id: reason} of the mods that stay off. `packages` lowest priority first.
    Manifest errors and bases first; conflicts from the top of the order down (a mod is kept unless it clashes with
    one kept already, declared by either side); then requires: each required mod kept and lower in the order,
    repeated until nothing changes."""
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
        clash = [k for k in kept if k.id in p.manifest.get('conflicts', []) or p.id in k.manifest.get('conflicts', [])]
        if clash:
            refused[p.id] = 'cannot be on together with ' + clash[-1].id
        else:
            kept.insert(0, p)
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
    return refused


def _insert_at(arc, orig_arc, op, name, th, after):
    """Where a member the base lacks goes: after `after`, else after its neighbour in the original, else last
    (an add) or first (a patch/replace whose earlier neighbours are all gone)."""
    if after:
        an, _, at = after.rpartition(':')
        k = arc.find(an, int(at, 16)) if TYPE_RE.match(at) else -1
        if k >= 0:
            return k + 1
    i = orig_arc.find(name, th) if (op != 'add' and orig_arc is not None) else -1
    for j in range(i - 1, -1, -1):
        k = arc.find(orig_arc.members[j].name, orig_arc.members[j].type)
        if k >= 0:
            return k + 1
    return len(arc.members) if op == 'add' or i < 0 else 0


def merge(orig_root, packages, base_root=None, base_label='jp'):
    """The spec's algorithm. `packages`: the active mods' packages, lowest priority first. A mod whose op fails its
    check is refused and the rules are weighed again (it may break another mod's requires)."""
    orig = Original(orig_root)
    failed = {}
    while True:
        refused = precheck(packages, base_label, failed)
        active = []
        try:
            for p in packages:
                if p.id in refused:
                    continue
                try:
                    active.append((p, _resolve_ops(p, orig)))
                except ModError as ex:
                    failed[p.id] = str(ex)
                    raise
            break
        except ModError:
            continue
    res = MergeResult()
    res.refused = [(p, refused[p.id]) for p in packages if p.id in refused]
    res.applied = [p for p, _ in active]
    res.key = layer_key(base_label, res.applied)
    for path in sorted({path for _, ops in active for path in ops}):
        bp = disc_file(base_root, path) if base_root else None
        from_base = None
        if bp and os.path.isfile(bp):
            with open(bp, 'rb') as f:
                from_base = f.read()
        od = orig.file(path)
        current = from_base if from_base is not None else od
        arc = None
        owners = res.owners.setdefault(path, {})
        for p, ops in active:
            if path not in ops:
                continue
            kind, body = ops[path]
            if kind == 'file':
                current, arc = body, None
                owners.clear()
                owners[''] = p.id
                if od is None and from_base is None:
                    res.create = True
                continue
            if arc is None:
                arc = mtarc.Arc.parse(current)
            orig_arc = orig.arc(path)
            for op, name, th, flags, data, after in body:
                owners[mtarc.key_str(name, th)] = p.id
                i = arc.find(name, th)
                if op == 'remove':
                    if i >= 0:
                        del arc.members[i]
                elif i >= 0:
                    arc.members[i].set_data(data, flags)
                else:
                    arc.members.insert(_insert_at(arc, orig_arc, op, name, th, after),
                                       mtarc.Member(name, th, flags, data=data))
        res.files[path] = arc.build() if arc is not None else current
    return res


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
    for c in (os.environ.get('SB3UMOD_XDELTA'), r'F:\basara_work\tools\xdelta_dl\xdelta3-3.1.0-x86_64.exe'):
        if c and os.path.isfile(c):
            return c
    return None


def build(mod_files, orig_root, meta, base_root=None, copies=True, index_cache=None, xdelta=None, log=print):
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
    for path in mod_files:
        if not path.startswith('nativeWii/') or '\\' in path or any(x in ('', '.', '..') for x in path.split('/')):
            raise ModError(f'{path}: a mod path must be a disc path below nativeWii/ (forward slashes)')
    for path in sorted(mod_files):
        with open(mod_files[path], 'rb') as fh:
            mod = fh.read()
        od = orig.file(path)
        bd = None
        if base_root and os.path.isfile(disc_file(base_root, path)):
            with open(disc_file(base_root, path), 'rb') as fh:
                bd = fh.read()
        if mod[:4] == mtarc.MAGIC and od is not None and od[:4] == mtarc.MAGIC:
            ma = mtarc.Arc.parse(mod)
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
                    member_ops.append((path, om.name, o['type'], o, om.data))
            if ops:
                files[path] = {'path': path, 'kind': 'arc', 'orig_size': len(od), 'members': ops}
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
    man = {'format': 'sb3umod', 'format_version': FORMAT_VERSION, 'game': GAME}
    man.update(meta)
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


def verify(pkg, orig_root=None):
    """Structural check, then (with the original disc) every op decoded and checked. Returns a list of problems."""
    errs = pkg.check()
    if errs or not orig_root:
        return errs
    try:
        _resolve_ops(pkg, Original(orig_root))
    except ModError as ex:
        errs.append(str(ex))
    return errs
