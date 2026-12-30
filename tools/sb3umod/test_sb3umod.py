"""Unit tests of the .sb3umod reference on synthetic ARCs (no game data):  python -I tools/sb3umod/test_sb3umod.py"""
import hashlib
import json
import os
import random
import sys
import tempfile
import unittest
import zipfile
import zlib

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import copies  # noqa: E402
import discs  # noqa: E402
import modpkg  # noqa: E402
import mtarc  # noqa: E402
import vcdiff  # noqa: E402

TEX, RMD, LMT = 0x241f5deb, 0x58a15856, 0x76820d81
SELECT_ARC_SHA1 = 'a99ef745b15faa9d33ea27571ba6b1bb2063dede'  # nativeWii/roster/select.arc, every applier
ELEMENT7_ARC_SHA1 = '16fc49f466cc3867ddf86d6dae965779fe55072e'  # nativeWii/roster/element7.arc, every applier


def rnd(n, seed):
    r = random.Random(seed)
    return bytes(r.getrandbits(8) for _ in range(n))


def write(root, path, data):
    p = os.path.join(root, *path.split('/'))
    os.makedirs(os.path.dirname(p), exist_ok=True)
    with open(p, 'wb') as f:
        f.write(data)
    return p


def arc_bytes(members, version=7):
    return mtarc.Arc(version, [mtarc.Member(n, t, fl, data=d) for n, t, fl, d in members]).build()


class ArcTest(unittest.TestCase):
    def test_roundtrip_keeps_streams(self):
        d = arc_bytes([('a\\x', TEX, 2, rnd(3000, 1)), ('a\\y', RMD, 2, b'\0DMR' + bytes(500))])
        a = mtarc.Arc.parse(d)
        self.assertEqual(a.build(), d)
        self.assertEqual(a.members[1].data, b'\0DMR' + bytes(500))

    def test_stored_member_and_padding(self):
        data = rnd(64, 2)
        head = bytearray(mtarc.MAGIC + (7).to_bytes(2, 'big') + (1).to_bytes(2, 'big'))
        head += b'raw'.ljust(64, b'\0') + LMT.to_bytes(4, 'big') + (64).to_bytes(4, 'big') + \
            ((64 << 3) | 2).to_bytes(4, 'big') + (88).to_bytes(4, 'big')
        a = mtarc.Arc.parse(bytes(head) + data + bytes(100))       # trailing padding ignored
        self.assertEqual(a.members[0].data, data)
        self.assertEqual(a.build(), bytes(head) + data)            # stored stream reused, no padding


class VcdiffTest(unittest.TestCase):
    def roundtrip(self, src, dst):
        enc = vcdiff.encode(src, dst)
        self.assertEqual(vcdiff.decode(src, enc, len(dst)), dst)
        return enc

    def test_cases(self):
        base = rnd(20000, 3)
        self.roundtrip(b'', b'')
        self.roundtrip(b'', rnd(100, 4))
        self.roundtrip(base, base)
        self.roundtrip(base, b'')
        self.roundtrip(base, base[:5000] + b'INSERTED' * 9 + base[5000:])
        self.roundtrip(base, base[10000:] + base[:10000])
        self.roundtrip(b'', b'ab' * 5000)                           # overlapping self copies
        self.roundtrip(base, bytes(30000))
        enc = self.roundtrip(base, base[:7000] + rnd(50, 5) + base[7000:])
        self.assertLess(len(enc), 400)

    def test_multi_window(self):
        old = vcdiff.WINDOW
        vcdiff.WINDOW = 4096
        try:
            src = rnd(10000, 6)
            self.roundtrip(src, src[3000:] + rnd(5000, 7) + src[:3000])
        finally:
            vcdiff.WINDOW = old

    def test_checks(self):
        src, dst = rnd(1000, 8), rnd(1000, 9)
        enc = bytearray(vcdiff.encode(src, dst))
        with self.assertRaises(vcdiff.VcdiffError):
            vcdiff.decode(src, enc, len(dst) + 1)
        enc[-1] ^= 1
        with self.assertRaises(vcdiff.VcdiffError):
            vcdiff.decode(src, bytes(enc), len(dst))

    @unittest.skipUnless(modpkg.find_xdelta(), 'xdelta3 not found')
    def test_xdelta_output_decodes(self):
        src = rnd(50000, 10)
        dst = src[:20000] + rnd(3000, 11) + src[25000:] + src[:1000]
        enc = vcdiff.encode_xdelta(src, dst, modpkg.find_xdelta())
        self.assertEqual(vcdiff.decode(src, enc, len(dst)), dst)


class PackageTest(unittest.TestCase):
    """A synthetic disc: pl900_model.arc (tex, rmd, lmt), an enemy ARC with a byte-identical copy of the rmd,
    pl900.arc with a name texture the 'translation' changes."""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        t = self.tmp.name
        self.orig, self.base, self.modd = (os.path.join(t, x) for x in ('orig', 'base', 'mod'))
        self.tex, self.rmd, self.lmt = rnd(4000, 20), b'\0DMR' + rnd(3000, 21), rnd(2000, 22)
        self.name_jp, self.name_id, self.other = rnd(500, 23), rnd(500, 24), rnd(700, 25)
        self.p_model = 'nativeWii/rom/player/pl900/pl900_model.arc'
        self.p_enemy = 'nativeWii/rom/enemy/m900.arc'
        self.p_pl = 'nativeWii/rom/player/pl900/pl900.arc'
        model = [('m\\pl900_BM', TEX, 2, self.tex), ('m\\pl900', RMD, 2, self.rmd), ('mo\\pl900', LMT, 2, self.lmt)]
        write(self.orig, self.p_model, arc_bytes(model))
        write(self.orig, self.p_enemy, arc_bytes([('x\\enemy', LMT, 2, rnd(900, 26)), ('m\\pl900', RMD, 2, self.rmd)]))
        write(self.orig, self.p_pl, arc_bytes([('id\\name', TEX, 2, self.name_jp), ('mo\\pl900_pl', LMT, 2, self.other)]))
        write(self.base, self.p_pl, arc_bytes([('id\\name', TEX, 2, self.name_id), ('mo\\pl900_pl', LMT, 2, self.other)]))
        # the mod: rmd changed, lmt removed, a new texture after the BM; in pl900.arc (built on the translated
        # base) the translated name texture plus a changed motion
        self.rmd2 = self.rmd[:1000] + b'WINGS' * 40 + self.rmd[1000:]
        self.new_tex = rnd(1500, 27)
        self.other2 = self.other[:300] + b'track' * 10 + self.other[300:]
        self.f_model = write(self.modd, 'model.arc', arc_bytes(
            [('m\\pl900_BM', TEX, 2, self.tex), ('m\\pl900_WM', TEX, 2, self.new_tex), ('m\\pl900', RMD, 2, self.rmd2)]))
        self.f_pl = write(self.modd, 'pl.arc', arc_bytes(
            [('id\\name', TEX, 2, self.name_id), ('mo\\pl900_pl', LMT, 2, self.other2)]))
        self.meta = {'id': 'test-mod', 'name': 'Test', 'version': '1.0', 'author': 'me', 'description': ''}

    def tearDown(self):
        self.tmp.cleanup()

    def make(self, meta=None, files=None, name='a.sb3umod'):
        man, payloads, copies = modpkg.build(files or {self.p_model: self.f_model, self.p_pl: self.f_pl}, self.orig,
                                             meta or self.meta, base_root=self.base,
                                             index_cache=os.path.join(self.tmp.name, 'idx.json'), log=lambda *_: None)
        path = os.path.join(self.tmp.name, name)
        modpkg.write_package(path, man, payloads)
        return modpkg.Package.open(path), man, copies

    def test_build_ops(self):
        pkg, man, copies = self.make()
        self.assertEqual(pkg.check(), [])
        files = {f['path']: f for f in man['files']}
        self.assertEqual(set(files), {self.p_model, self.p_pl, self.p_enemy})
        ops = {(m['member'], m['op']) for m in files[self.p_model]['members']}
        self.assertEqual(ops, {('m\\pl900_WM', 'add'), ('m\\pl900', 'patch'), ('mo\\pl900', 'remove')})
        add = [m for m in files[self.p_model]['members'] if m['op'] == 'add'][0]
        self.assertEqual(add['after'], 'm\\pl900_BM:241f5deb')
        # the translated name texture is the base's: not shipped
        self.assertEqual([m['member'] for m in files[self.p_pl]['members']], ['mo\\pl900_pl'])
        # the enemy copy gets the same patch, sharing the payload, and the texture the patched model now names
        self.assertEqual([(m['member'], m['op']) for m in files[self.p_enemy]['members']],
                         [('m\\pl900', 'patch'), ('m\\pl900_WM', 'add')])
        pm = [m for m in files[self.p_model]['members'] if m['op'] == 'patch'][0]
        self.assertEqual(files[self.p_enemy]['members'][0]['payload'], pm['payload'])
        self.assertEqual(len(copies), 2)

    def test_effects_along(self):
        """An effect the opponent's file holds too, exchanged: what was added for it goes there as well, before the list."""
        efl, eco = modpkg.EFL, modpkg.ECO
        mine, foe, one, two, lst = ('nativeWii/rom/player/pl901/pl901_def.arc', 'nativeWii/rom/enemy/m901.arc', 'effect\\efl\\one',
                                    'effect\\efl\\two', 'effect\\xls\\efl_PL901')
        old, table = rnd(600, 30), rnd(300, 31)
        write(self.orig, mine, arc_bytes([('a\\first', LMT, 2, self.other), (one, efl, 2, old), (lst, eco, 2, table)]))
        write(self.orig, foe, arc_bytes([('a\\foe', LMT, 2, self.lmt), (one, efl, 2, old), (lst, eco, 2, table)]))
        model = ('effect\\model\\wing', RMD, 2, b'\0DMR' + rnd(90, 32) + b'\0effect\\model\\wing_BM\0')
        skin, spark = ('effect\\model\\wing_BM', TEX, 2, rnd(80, 33)), ('effect\\tex\\spark', TEX, 2, rnd(80, 34))
        stray = ('effect\\tex\\stray', TEX, 2, rnd(80, 35))      # nothing in the opponent's file asks for this one
        swapped, second = b'\0effect\\model\\wing\0' + old, b'\0effect\\tex\\spark\0' + rnd(200, 36)
        first = [('a\\first', LMT, 2, self.other), model, skin, spark, stray, (one, efl, 2, swapped)]
        for changed, there in ((table, [model, skin]), (table + b'two', [model, skin, spark, stray])):
            new = [(two, efl, 2, second)] if changed != table else []
            f = write(self.modd, 'fx.arc', arc_bytes(first + new + [(lst, eco, 2, changed)]))
            pkg, man, _ = self.make(files={mine: f})
            self.assertEqual(pkg.check(), [])
            res = modpkg.merge(self.orig, [pkg])
            got = [(m.name, m.type, m.data) for m in mtarc.Arc.parse(res.files[foe]).members]
            self.assertEqual(got, [(n, t, d) for n, t, _, d in
                                   [('a\\foe', LMT, 2, self.lmt)] + there + [(one, efl, 2, swapped)] + new + [(lst, eco, 2, changed)]])

    def test_merge_jp_and_base(self):
        pkg, _, _ = self.make()
        for base, label, name in ((None, 'jp', self.name_jp), (self.base, 'test@1.0', self.name_id)):
            res = modpkg.merge(self.orig, [pkg], base_root=base, base_label=label)
            self.assertEqual(res.refused, [])
            m = mtarc.Arc.parse(res.files[self.p_model])
            self.assertEqual([x.name for x in m.members], ['m\\pl900_BM', 'm\\pl900_WM', 'm\\pl900'])
            self.assertEqual(m.get('m\\pl900', RMD).data, self.rmd2)
            self.assertEqual(m.get('m\\pl900_WM', TEX).data, self.new_tex)
            p = mtarc.Arc.parse(res.files[self.p_pl])
            self.assertEqual(p.get('id\\name', TEX).data, name)          # the translation survives
            self.assertEqual(p.get('mo\\pl900_pl', LMT).data, self.other2)
            e = mtarc.Arc.parse(res.files[self.p_enemy])
            self.assertEqual(e.get('m\\pl900', RMD).data, self.rmd2)
            # untouched members keep their stored stream
            with open(os.path.join(self.orig, *self.p_enemy.split('/')), 'rb') as f:
                oe = mtarc.Arc.parse(f.read())
            self.assertEqual(e.members[0].raw, oe.members[0].raw)

    def test_refused_on_mismatch(self):
        pkg, _, _ = self.make()
        # one member byte differs: the member check refuses the whole mod
        bad = arc_bytes([('x\\enemy', LMT, 2, rnd(900, 26)), ('m\\pl900', RMD, 2, self.rmd[:-1] + b'!')])
        write(self.orig, self.p_enemy, bad)
        res = modpkg.merge(self.orig, [pkg])
        self.assertEqual(res.applied, [])
        self.assertEqual(res.files, {})
        self.assertIn('src_sha1', res.refused[0][1])
        good = arc_bytes([('x\\enemy', LMT, 2, rnd(900, 26)), ('m\\pl900', RMD, 2, self.rmd)])
        write(self.orig, self.p_enemy, good + b'pad')                    # another size, the same member: taken
        self.assertEqual(len(modpkg.merge(self.orig, [pkg]).applied), 1)

    def test_bases_missing_member_create(self):
        pkg, man, _ = self.make(dict(self.meta, bases={'any': False, 'tested': ['full']}))
        self.assertEqual(modpkg.merge(self.orig, [pkg]).applied, [])                              # jp: not tested
        self.assertEqual(len(modpkg.merge(self.orig, [pkg], self.base, 'full@1.4.0').applied), 1)  # bare id
        # a base that lost the member a patch targets: inserted after its neighbour in the original
        write(self.base, self.p_model, arc_bytes([('m\\pl900_BM', TEX, 2, self.tex), ('mo\\pl900', LMT, 2, self.lmt)]))
        pkg2, _, _ = self.make(name='b.sb3umod')
        res = modpkg.merge(self.orig, [pkg2], self.base, 'x@1')
        self.assertEqual([m.name for m in mtarc.Arc.parse(res.files[self.p_model]).members],
                         ['m\\pl900_BM', 'm\\pl900', 'm\\pl900_WM'])     # ops in order: WM after BM, then
        self.assertFalse(res.create)                                     # pl900 after BM (its original neighbour)
        self.assertIn('create="false"', modpkg.riivolution_xml(res.create))
        # a new file (not on the disc): kind file, no orig_size, create="true"
        newf = write(self.modd, 'new.bin', b'hello')
        pkg3, man3, _ = self.make(dict(self.meta, id='newfile'), {'nativeWii/rom/new.bin': newf}, 'c.sb3umod')
        self.assertEqual(man3['files'][0]['kind'], 'file')
        self.assertNotIn('orig_size', man3['files'][0])
        res3 = modpkg.merge(self.orig, [pkg3])
        self.assertTrue(res3.create)
        self.assertEqual(res3.files['nativeWii/rom/new.bin'], b'hello')
        with self.assertRaises(modpkg.ModError):
            self.make(files={'rom/x.arc': newf})

    def test_priority_requires_conflicts_key(self):
        a, _, _ = self.make()
        rmd3 = self.rmd[:500] + b'OTHER' * 30 + self.rmd[500:]
        f3 = write(self.modd, 'model3.arc', arc_bytes([('m\\pl900_BM', TEX, 2, self.tex), ('m\\pl900', RMD, 2, rmd3),
                                                      ('mo\\pl900', LMT, 2, self.lmt)]))
        b, _, _ = self.make(dict(self.meta, id='mod-b', requires=['test-mod']), {self.p_model: f3}, 'b.sb3umod')
        res = modpkg.merge(self.orig, [a, b])
        self.assertEqual([p.id for p in res.applied], ['test-mod', 'mod-b'])
        m = mtarc.Arc.parse(res.files[self.p_model])
        self.assertEqual(m.get('m\\pl900', RMD).data, rmd3)
        self.assertEqual(res.owners[self.p_model]['m\\pl900:58a15856'], 'mod-b')
        self.assertEqual(res.owners[self.p_model]['m\\pl900_WM:241f5deb'], 'test-mod')
        res2 = modpkg.merge(self.orig, [b, a])                           # requires: must come later
        self.assertEqual([p.id for p in res2.applied], ['test-mod'])
        c, _, _ = self.make(dict(self.meta, id='mod-c', conflicts=['test-mod']), {self.p_model: f3}, 'c.sb3umod')
        res3 = modpkg.merge(self.orig, [a, c])                           # conflict: the higher one stays on
        self.assertEqual([p.id for p in res3.applied], ['mod-c'])
        res4 = modpkg.merge(self.orig, [c, a])
        self.assertEqual([p.id for p in res4.applied], ['test-mod'])
        expect = hashlib.sha1(('sb3umod-merge-3jp' + f'test-mod@1.0:{a.sha256}mod-b@1.0:{b.sha256}').encode()).hexdigest()
        self.assertEqual(res.key, expect)

    def test_lang(self):
        """`lang`: a file entry's own ops for the language the base talks; without one the normal list."""
        def file_op(b, n):
            return {'op': 'add', 'dst_size': len(b), 'dst_sha1': modpkg.sha1(b), 'payload': f'payload/{n}.bin'}

        def member(b, n):
            return dict(file_op(b, n), op='replace', member='id\\name', type='241f5deb', flags=2, src_size=500,
                        src_sha1=modpkg.sha1(self.name_jp))
        ch = 'nativeWii/roster/tamu/tamu/'
        text = {'id': b'halo', 'en': b'hello', 'ja': 'やあ'.encode()}
        pl = {f'payload/{x}.bin': b for x, b in text.items()}
        man = dict(self.meta, format='sb3umod', format_version=2, game='S3HJ08', id='tamu', requires=[], conflicts=[],
                   characters=[{'id': 'tamu', 'base': 16, 'names': {'en': 'Guest'}}], files=[
            {'path': ch + 'rom/player/pl016/pl016.arc', 'from': self.p_pl, 'kind': 'arc', 'members': [member(text['id'], 'id')],
             'lang': {'en': {'members': [member(text['en'], 'en')]}, 'xx': {'members': 7}}},
            dict(file_op(text['id'], 'id'), path=ch + 'ui.arc', kind='file',
                 lang={'en': file_op(text['en'], 'en'), 'ja': file_op(text['ja'], 'ja')})])
        path = os.path.join(self.tmp.name, 'lang.sb3umod')
        modpkg.write_package(path, man, pl)
        pkg = modpkg.Package.open(path)
        self.assertEqual(modpkg.verify(pkg, self.orig), [])

        def play(base, label):
            res = modpkg.merge(self.orig, [pkg], base, label)
            self.assertEqual(res.refused, [])
            arc = mtarc.Arc.parse(res.files[ch + 'rom/player/pl016/pl016.arc'])
            return arc.get('id\\name', TEX).data, res.files[ch + 'ui.arc']
        normal = (text['id'], text['id'])
        self.assertEqual(play(None, 'jp'), (text['id'], text['ja']))            # no ja list for the ARC: its normal one
        self.assertEqual(play(self.base, 'desc@1.0'), (text['id'], text['ja']))  # a patch that leaves the talk alone
        write(self.base, modpkg.TALK, b'x')
        for label, want in (('full@1.4.0', normal), ('full-sn@1.4.0', normal), ('manual@1', normal), ('zen@1', normal),
                            ('full-en@1.0.1', (text['en'], text['en'])), ('en@2', (text['en'], text['en']))):
            self.assertEqual(play(self.base, label), want, label)
        # an app from before `lang` reads the rest of the entry: the normal list
        old = [{k: v for k, v in f.items() if k != 'lang'} for f in man['files']]
        self.assertEqual([modpkg.in_lang(f, 'id') for f in man['files']], man['files'])
        self.assertEqual(modpkg.check_manifest(dict(man, files=old), set(pl)), [])
        # broken: a payload that isn't there, a list without members, no list at all
        for i, lang, why in ((0, {'en': {'members': []}}, '(en): members missing'), (0, [], 'lang must be'),
                             (0, {'ja': 3}, 'lang must be'), (1, {'ja': file_op(b'', 'none')}, '(ja): add: payload payload/none.bin not')):
            files = json.loads(json.dumps(man['files']))
            files[i]['lang'] = lang
            errs = modpkg.check_manifest(dict(man, files=files), set(pl))
            self.assertEqual(len(errs), 1, errs)
            self.assertIn(why, errs[0])

    def test_manifest_checks(self):
        pkg, man, _ = self.make()
        bad = json.loads(json.dumps(man))
        bad['id'] = 'Bad Id'
        bad['files'][0]['path'] = '../x'
        bad['format_version'] = modpkg.FORMAT_VERSION + 1
        errs = modpkg.check_manifest(bad)
        self.assertTrue(any('id must' in e for e in errs))
        self.assertTrue(any('path must' in e for e in errs))
        self.assertTrue(any('newer' in e for e in errs))
        self.assertEqual(modpkg.verify(pkg, self.orig), [])

    def test_character_checks(self):
        """draft 3: characters own their files below nativeWii/roster/<mod>/<char>/, copies name `from`."""
        base = {'format': 'sb3umod', 'format_version': 2, 'game': 'S3HJ08', 'id': 'azai-mod', 'name': 'A',
                'version': '1', 'author': 'x'}
        op = {'member': 'm', 'type': '241f5deb', 'flags': 2, 'op': 'patch', 'src_size': 1, 'src_sha1': '0' * 40,
              'dst_size': 1, 'dst_sha1': '0' * 40, 'payload': 'payload/0001.vcdiff'}
        good = dict(base, characters=[{'id': 'azai', 'base': 16, 'costume': 1, 'names': {'en': 'Azai'}}], files=[
            {'path': 'nativeWii/roster/azai-mod/azai/rom/player/pl016/pl016_model_2p.arc', 'kind': 'arc',
             'from': 'nativeWii/rom/player/pl016/pl016_model_2p.arc', 'orig_size': 1, 'members': [op]},
            {'path': 'nativeWii/roster/azai-mod/azai/ui.arc', 'kind': 'file', 'op': 'add', 'dst_size': 1,
             'dst_sha1': '0' * 40, 'payload': 'payload/0002.bin'}])
        self.assertEqual(modpkg.check_manifest(good), [])
        # its moves for the roster player class: moveset.toml in its folder (a file add); other loose files are not
        moves = json.loads(json.dumps(good))
        moves['files'].append(dict(moves['files'][1], path='nativeWii/roster/azai-mod/azai/moveset.toml',
                                   payload='payload/0003.bin'))
        self.assertEqual(modpkg.check_manifest(moves), [])
        moves['files'].append(dict(moves['files'][1], path='nativeWii/roster/azai-mod/azai/notes.txt',
                                   payload='payload/0004.bin'))
        self.assertTrue(any('notes.txt: must be ui.arc, portrait.arc, moveset.toml' in e
                            for e in modpkg.check_manifest(moves)))
        bad = json.loads(json.dumps(good))
        bad['format_version'] = 1
        bad['characters'][0]['base'] = 30
        bad['files'][0]['path'] = 'nativeWii/roster/azai-mod/azai/rom/player/pl023/pl023_model_2p.arc'
        bad['files'].append(dict(bad['files'][1], path='nativeWii/roster/azai-mod/other/ui.arc'))
        errs = modpkg.check_manifest(bad)
        self.assertTrue(any('format_version must be 2' in e for e in errs))
        self.assertTrue(any('base must be' in e for e in errs))
        self.assertTrue(any('no character of this mod owns it' in e for e in errs))
        self.assertEqual(modpkg.ui_tag('roster-test', 'fuma_sayap'), 'bfd1e7f852')
        toml = modpkg.roster_toml([type('P', (), {'id': 'azai-mod', 'version': '1', 'manifest': good})()]).decode()
        self.assertIn('key = "azai-mod/azai"', toml)
        self.assertIn('files = ["rom/player/pl016/pl016_model_2p.arc", "ui.arc"]', toml)
        self.assertIn('group = "mod"', toml)  # no group: the other mods' page

    def test_skin(self):
        """A skin: whole members into the ARC of another mod's character, only on top of a mod that has the file."""
        def package(name, man, payloads):
            for m in [m for f in man['files'] for m in (f.get('members') or [f])]:
                data = payloads[m['payload']]
                m.update(dst_size=len(data), dst_sha1=modpkg.sha1(data))
            path = os.path.join(self.tmp.name, name + '.sb3umod')
            modpkg.write_package(path, man, payloads)
            return modpkg.Package.open(path)
        head = {'format': 'sb3umod', 'format_version': 2, 'game': 'S3HJ08', 'version': '1', 'author': 'x'}
        tex = '241f5deb'
        cg = arc_bytes([('roster\\t\\cg', TEX, 2, b'old cg'), ('roster\\t\\name', TEX, 2, b'old name')])
        folder = 'nativeWii/roster/azai/azai/'
        char = package('azai', dict(head, id='azai', name='Azai', characters=[{'id': 'azai', 'base': 16, 'names': {'en': 'Azai'}}],
                                    files=[{'path': folder + 'portrait.arc', 'kind': 'file', 'op': 'add', 'payload': 'payload/1.bin'}]),
                       {'payload/1.bin': cg})
        man = dict(head, id='azai-red', name='Azai red', requires=['azai'], files=[
            {'path': folder + 'portrait.arc', 'kind': 'arc',
             'members': [{'member': 'roster\\t\\cg', 'type': tex, 'flags': 2, 'op': 'add', 'payload': 'payload/1.bin'}]}])
        skin = package('skin', man, {'payload/1.bin': b'a new cg'})
        self.assertEqual(skin.check(), [])
        res = modpkg.merge(self.orig, [char, skin])
        self.assertEqual((res.refused, [p.id for p in res.applied]), ([], ['azai', 'azai-red']))
        arc = mtarc.Arc.parse(res.files[folder + 'portrait.arc'])
        self.assertEqual([(m.name, m.data) for m in arc.members], [('roster\\t\\cg', b'a new cg'), ('roster\\t\\name', b'old name')])
        self.assertNotEqual(res.key, modpkg.merge(self.orig, [char]).key)
        self.assertEqual([p.id for p, _ in modpkg.merge(self.orig, [skin]).refused], ['azai-red'])          # without the character
        self.assertEqual([p.id for p, _ in modpkg.merge(self.orig, [skin, char]).refused], ['azai-red'])    # below it
        other = json.loads(json.dumps(man))
        other['files'][0]['path'] = folder + 'ui.arc'                      # a file this version of the character lacks
        res = modpkg.merge(self.orig, [char, package('other', other, {'payload/1.bin': b'x'})])
        self.assertEqual([p.id for p in res.applied], ['azai'])
        self.assertIn('no such file', res.refused[0][1])
        for change, said in ((lambda m: m.update(requires=[]), 'no character of this mod owns it'),
                             (lambda m: m['files'][0].update(orig_size=5), 'no orig_size'),
                             (lambda m: m['files'][0]['members'][0].update(op='remove', src_size=1, src_sha1='0' * 40), 'must be op add or patch'),
                             (lambda m: m['files'][0].update(path=folder + 'moveset.toml'), 'only change ARC files'),
                             (lambda m: m.update(format_version=1), 'must be 2')):
            bad = json.loads(json.dumps(skin.manifest))
            change(bad)
            self.assertTrue(any(said in e for e in modpkg.check_manifest(bad)), said)

    def test_skin_difference(self):
        """A skin that carries only what differs from the character's own members (format 4)."""
        body, coat, cape = rnd(3000, 21), rnd(1500, 22), rnd(900, 23)
        src, folder = 'nativeWii/rom/pl/base16.arc', 'nativeWii/roster/azai/azai/'
        write(self.orig, src, arc_bytes([('body', RMD, 2, body), ('coat', TEX, 2, coat)]))
        write(self.base, src, arc_bytes([('body', RMD, 2, body), ('coat', TEX, 2, coat[:-3] + b'fan')]))     # a translation's coat

        def package(name, man, payloads):
            path = os.path.join(self.tmp.name, name + '.sb3umod')
            modpkg.write_package(path, dict({'format': 'sb3umod', 'format_version': 4, 'game': 'S3HJ08', 'author': 'x', 'name': name}, **man), payloads)
            return modpkg.Package.open(path)

        def char(version='1.0', mod='azai', b=None, **more):
            mine = b if b is not None else body[:100] + b'AZAI' + body[104:]
            model = write(self.tmp.name, 'model.arc', arc_bytes([('body', RMD, 2, mine), ('coat', TEX, 2, coat), ('cape', TEX, 2, cape)]))
            face = write(self.tmp.name, 'face.arc', arc_bytes([('face', TEX, 2, cape)]))
            there = f'nativeWii/roster/{mod}/azai/'
            man, pl, _ = modpkg.build({there + 'rom/pl/pl016.arc': model, there + 'ui.arc': face}, self.orig,
                                      dict({'id': mod, 'name': mod, 'version': version, 'author': 'x'}, **more), copies=False,
                                      sources={there + 'rom/pl/pl016.arc': src},
                                      characters=[{'id': 'azai', 'base': 16, 'names': {'en': 'Azai'}, 'own_names': True}])
            path = os.path.join(self.tmp.name, f'{mod}{version}.sb3umod')
            modpkg.write_package(path, man, pl)
            return modpkg.Package.open(path), mine

        def patch(member, th, own, new, n, **more):
            return dict({'member': member, 'type': f'{th:08x}', 'flags': 2, 'op': 'patch', 'src_size': len(own), 'src_sha1': modpkg.sha1(own),
                         'dst_size': len(new), 'dst_sha1': modpkg.sha1(new), 'payload': f'payload/{n}.vcdiff'}, **more), vcdiff.encode(own, new)

        def skin(name, files, owner='azai', made='1.0'):
            pl = {o['payload']: d for l in files.values() for o, d in l}
            return package(name, {'id': name, 'version': '1', 'requires': [owner], **({'made_for': {owner: made}} if made else {}),
                                  'files': [{'path': f'nativeWii/roster/{owner}/azai/{p}', 'kind': 'arc', 'members': [o for o, _ in l]} for p, l in files.items()]}, pl)

        def members(res, path):
            return {m.name: m.data for m in mtarc.Arc.parse(res.files[path]).members}
        azai, mine = char()
        big = mine[:2000] + b'bigger arm' + mine[2000:]
        red, dark = coat[:700] + b'red' + coat[703:], coat[:300] + b'dark' + coat[304:]
        one = skin('one', {'rom/pl/pl016.arc': [patch('body', RMD, mine, big, 1), patch('coat', TEX, coat, red, 2)],
                           'ui.arc': [patch('face', TEX, cape, b'!' + cape, 3)]})
        two = skin('two', {'rom/pl/pl016.arc': [patch('coat', TEX, coat, dark, 1)]})
        self.assertEqual(one.check(), [])
        at = folder + 'rom/pl/pl016.arc'
        # what the character patched, what it left as it was on the disc, a file of its own; on a translated game too
        for base, label in ((None, 'jp'), (self.base, 'full@1.4.0')):
            res = modpkg.merge(self.orig, [azai, one], base, label)
            self.assertEqual((res.refused, [p.id for p in res.applied]), ([], ['azai', 'one']))
            self.assertEqual(members(res, at), {'body': big, 'coat': red, 'cape': cape})
            self.assertEqual(members(res, folder + 'ui.arc'), {'face': b'!' + cape})
        # two skins on one member: the higher one, made from the character's own
        for order, want in (((one, two), dark), ((two, one), red)):
            res = modpkg.merge(self.orig, [azai, *order])
            self.assertEqual((res.refused, members(res, at)), ([], {'body': big, 'coat': want, 'cape': cape}))
        # another version of the character: the same body fits; another body refuses the skin, and says who is behind
        newer, _ = char('1.2')
        self.assertEqual(modpkg.merge(self.orig, [newer, one]).refused, [])
        for made, version, said in (('1.0', '1.2', 'made for azai 1.0, and 1.2 has another one: this mod needs an update'),
                                    ('1.10', '1.9', 'made for azai 1.10, and 1.9 has another one: update azai'),
                                    ('1.0', '1.0', 'another version of it'), (None, '1.2', 'another version of it')):
            slim, _ = char(version, b=body)
            res = modpkg.merge(self.orig, [slim, skin('one', {'rom/pl/pl016.arc': [patch('body', RMD, mine, big, 1)]}, made=made), two])
            self.assertEqual([p.id for p in res.applied], ['azai', 'two'])
            self.assertEqual(([p.id for p, _ in res.refused], said in res.refused[0][1]), (['one'], True), res.refused)
            self.assertEqual(members(res, at), {'body': body, 'coat': dark, 'cape': cape})
        gone = skin('gone', {'rom/pl/pl016.arc': [patch('scarf', TEX, coat, red, 1)]})        # a member it never had
        self.assertIn('another version of it', modpkg.merge(self.orig, [azai, gone]).refused[0][1])
        # the character under a new id
        moved, _ = char('2.0', 'nagamasa', former_ids=['azai'], b=body)
        res = modpkg.merge(self.orig, [moved, one])
        self.assertIn('made for nagamasa 1.0, and 2.0 has another one', res.refused[0][1])
        moved, _ = char('2.0', 'nagamasa', former_ids=['azai'])
        res = modpkg.merge(self.orig, [moved, one])
        self.assertEqual((res.refused, members(res, 'nativeWii/roster/nagamasa/azai/rom/pl/pl016.arc')['body']), ([], big))
        # what it carries itself, and the checker
        own = {m: (op, n, size) for _, m, _, op, n, size in modpkg.carried(one)}
        self.assertEqual(own['body'], ('patch', 10, 3010))
        self.assertLess(own['coat'][1], 8)
        self.assertEqual(modpkg.verify(one, self.orig, [azai]), [])
        self.assertIn('no such file', modpkg.verify(one, self.orig)[0])
        for change, said in ((lambda m: m.update(format_version=3), 'must be 4 with a patch in a skin'),
                             (lambda m: m['files'][0]['members'][0].update(op='replace', payload='payload/2.vcdiff'), 'must be op add or patch'),
                             (lambda m: m['files'][0]['members'][0].pop('src_sha1'), 'src_size/src_sha1 missing'),
                             (lambda m: m.update(made_for={'other': '1'}), 'made_for must be'),
                             (lambda m: m.update(made_for={'azai': 1}), 'made_for must be'),
                             (lambda m: m.update(made_for=['azai']), 'made_for must be')):
            bad = json.loads(json.dumps(one.manifest))
            change(bad)
            self.assertTrue(any(said in e for e in modpkg.check_manifest(bad)), said)

    def test_former_ids(self):
        """A character with a new id: the names it had, the skins made for the old id, never both packages at once."""
        def package(name, man, data):
            for i, f in enumerate(man['files']):
                m = (f.get('members') or [f])[0]
                m.update(dst_size=len(data[i]), dst_sha1=modpkg.sha1(data[i]), payload=f'payload/{i}.bin')
            path = os.path.join(self.tmp.name, name + '.sb3umod')
            modpkg.write_package(path, man, {f'payload/{i}.bin': d for i, d in enumerate(data)})
            return modpkg.Package.open(path)
        head = {'format': 'sb3umod', 'format_version': 2, 'game': 'S3HJ08', 'version': '1', 'author': 'x'}
        cg = arc_bytes([('roster\\t\\cg', TEX, 2, b'old cg')])

        def char(mod, **more):
            return package(mod, dict(head, id=mod, name=mod, characters=[{'id': 'azai', 'base': 16, 'names': {'en': 'Azai'}, 'own_names': True}],
                                     files=[{'path': f'nativeWii/roster/{mod}/azai/portrait.arc', 'kind': 'file', 'op': 'add'}],
                                     **dict(more, format_version=3 if more else 2)), [cg])

        def skin(mod, owner, data, member='roster\\t\\cg', **more):
            return package(mod, dict(head, id=mod, name=mod, requires=[owner], files=[
                {'path': f'nativeWii/roster/{owner}/azai/portrait.arc', 'kind': 'arc',
                 'members': [{'member': member, 'type': '241f5deb', 'flags': 2, 'op': 'add'}]}], **more), [data])

        def state(*mods):
            res = modpkg.merge(self.orig, list(mods))
            arcs = {p: [(m.name, m.data) for m in mtarc.Arc.parse(d).members] for p, d in res.files.items() if p.endswith('portrait.arc')}
            return [p.id for p in res.applied], {p.id: why for p, why in res.refused}, arcs, res.files.get(modpkg.ROSTER_PATH, b'').decode()
        old = char('azai-local')
        new = char('azai', former_ids=['azai-local'])
        self.assertEqual(new.manifest['format_version'], 3)
        red, blue = skin('red', 'azai-local', b'red'), skin('blue', 'azai-local', b'blue')
        at_old, at_new = 'nativeWii/roster/azai-local/azai/portrait.arc', 'nativeWii/roster/azai/azai/portrait.arc'
        # the old package and its skin; the new one installed on top; back again
        on, off, arcs, toml = state(old, red)
        self.assertEqual((on, off, arcs), (['azai-local', 'red'], {}, {at_old: [('roster\\t\\cg', b'red')]}))
        tags = [line for line in toml.splitlines() if '_tag = ' in line]
        self.assertEqual(tags[1], 'name_tag = "r9pms"')
        on, off, arcs, toml = state(old, red, new)
        self.assertEqual((on, off), (['red', 'azai'], {'azai-local': 'cannot be on together with azai'}))
        self.assertEqual(arcs, {at_new: [('roster\\t\\cg', b'red')]})
        self.assertEqual([line for line in toml.splitlines() if '_tag = ' in line], tags)       # the names stay
        self.assertIn('key = "azai/azai"', toml)
        self.assertEqual(state(old, red)[2], {at_old: [('roster\\t\\cg', b'red')]})
        self.assertEqual(state(new, old, red)[:3], (['azai-local', 'red'], {'azai': 'cannot be on together with azai-local'}, {at_old: [('roster\\t\\cg', b'red')]}))
        # the skins keep their order among themselves, below and above the character
        for order, wins in (((red, blue, new), b'blue'), ((blue, red, new), b'red'), ((blue, new, red), b'red'), ((new, red, blue), b'blue')):
            self.assertEqual(state(*order)[2], {at_new: [('roster\\t\\cg', wins)]}, [p.id for p in order])
        # a former id counts for skins alone, and only forward
        plain = package('plain', dict(head, id='plain', name='plain', requires=['azai-local'], files=[
            {'path': 'nativeWii/rom/new.bin', 'kind': 'file', 'op': 'add'}]), [b'x'])
        self.assertEqual(state(new, plain)[1], {'plain': 'needs the mod azai-local turned on'})
        self.assertEqual(state(old, skin('later', 'azai', b'x'))[1], {'later': 'needs the mod azai turned on'})
        # two mods that both had the id; one that takes the id of a mod that is on
        self.assertEqual(list(state(new, char('azai-x', former_ids=['azai-local']))[1]), ['azai'])
        for change, said in ((lambda m: m.update(former_ids=[]), '1 to 4 other ids'), (lambda m: m.update(former_ids=['azai']), '1 to 4 other ids'),
                             (lambda m: m.update(former_ids=['a', 'a']), '1 to 4 other ids'), (lambda m: m.update(former_ids='a'), '1 to 4 other ids'),
                             (lambda m: m.update(requires=['azai-local']), "can't be in requires"),
                             (lambda m: m.update(format_version=2), 'must be 3 with former_ids'), (lambda m: m.pop('characters'), 'only for a mod with characters')):
            bad = json.loads(json.dumps(new.manifest))
            change(bad)
            self.assertTrue(any(said in e for e in modpkg.check_manifest(bad)), said)

    def test_character_groups(self):
        """The select pages' groups: `group` must be a known id; roster.toml lists [[group]] in page order and each
        character's group; select.arc (the title canvas) is the same bytes in every applier."""
        man = {'format': 'sb3umod', 'format_version': 2, 'game': 'S3HJ08', 'id': 'g', 'name': 'G', 'version': '1',
               'author': 'x', 'characters': [{'id': 'azai', 'base': 16, 'names': {'en': 'Azai'}, 'group': 'b4s'}],
               'files': [{'path': 'nativeWii/roster/g/azai/ui.arc', 'kind': 'file', 'op': 'add', 'dst_size': 1,
                          'dst_sha1': '0' * 40, 'payload': 'payload/0001.bin'}]}
        self.assertEqual(modpkg.check_manifest(man), [])
        bad = json.loads(json.dumps(man))
        bad['characters'][0]['group'] = 'basara4'
        self.assertTrue(any('group must be one of' in e for e in modpkg.check_manifest(bad)))
        toml = modpkg.roster_toml([type('P', (), {'id': 'g', 'version': '1', 'manifest': man})()]).decode()
        self.assertIn('base_title = "Basara 3 Utage"', toml)
        order = [line.split('"')[1] for line in toml.splitlines() if line.startswith('id = ')]
        self.assertEqual(order, ['b4s', 'b2h', 'yd', 'npc', 'mod'])
        self.assertIn('title = "Basara 4 Sumeragi"', toml)
        self.assertIn('group = "b4s"', toml)
        arc = mtarc.Arc.parse(modpkg.SELECT_ARC)
        self.assertEqual([(m.name, m.type, m.flags) for m in arc.members], [('roster\\select\\title', TEX, 2)])
        self.assertEqual(arc.members[0].data, modpkg.select_canvas_tex())
        self.assertEqual(hashlib.sha1(modpkg.SELECT_ARC).hexdigest(), SELECT_ARC_SHA1)

    def test_character_element_stats(self):
        """Own element and level-1 stats: checked, written to roster.toml only when given."""
        man = {'format': 'sb3umod', 'format_version': 2, 'game': 'S3HJ08', 'id': 'g', 'name': 'G', 'version': '1',
               'author': 'x', 'characters': [{'id': 'azai', 'base': 16, 'names': {'en': 'Azai'}, 'element': 'light',
                                              'stats': {'hp': 30000, 'attack': 330, 'defense': 230.5}}],
               'files': [{'path': 'nativeWii/roster/g/azai/ui.arc', 'kind': 'file', 'op': 'add', 'dst_size': 1,
                          'dst_sha1': '0' * 40, 'payload': 'payload/0001.bin'}]}
        self.assertEqual(modpkg.check_manifest(man), [])
        toml = modpkg.roster_toml([type('P', (), {'id': 'g', 'version': '1', 'manifest': man})()]).decode()
        self.assertIn('element = "light"', toml)
        self.assertIn('stats = [30000, 330.0, 230.5]', toml)
        for key, value, msg in (('element', 'holy', 'element must be one of'),
                                ('stats', {'hp': 30000, 'attack': 330}, 'stats must be'),
                                ('stats', {'hp': 300, 'attack': 330, 'defense': 1}, 'stats must be')):
            bad = json.loads(json.dumps(man))
            bad['characters'][0][key] = value
            self.assertTrue(any(msg in e for e in modpkg.check_manifest(bad)), (key, value))
        quake = json.loads(json.dumps(man))  # element 7 (揺): its own icon file, the same bytes in every applier
        quake['characters'][0]['element'] = 'quake'
        self.assertEqual(modpkg.check_manifest(quake), [])
        self.assertIn('element = "quake"', modpkg.roster_toml([type('P', (), {'id': 'g', 'version': '1',
                                                                                'manifest': quake})()]).decode())
        arc = mtarc.Arc.parse(modpkg.ELEMENT7_ARC)
        self.assertEqual([(m.name, m.type, m.flags) for m in arc.members], [('roster\\element7\\icon', TEX, 2)])
        self.assertEqual(hashlib.sha1(modpkg.ELEMENT7_ARC).hexdigest(), ELEMENT7_ARC_SHA1)
        plain = json.loads(json.dumps(man))
        del plain['characters'][0]['element'], plain['characters'][0]['stats']
        toml = modpkg.roster_toml([type('P', (), {'id': 'g', 'version': '1', 'manifest': plain})()]).decode()
        self.assertNotIn('element =', toml)
        self.assertNotIn('stats =', toml)

    def test_translated_disc(self):
        """discs.json: the same files on a translated disc as on the original one with that translation as an in-app patch."""
        path = 'nativeWii/rom/player/pl000/pl000_x.arc'
        a, b, c, d, e = (rnd(3000, 50 + i) for i in range(5))
        tr = lambda x: x[:1000] + b'translated' + x[1000:]        # noqa: E731
        mod = lambda x: x[:2000] + b'changed by the mod' + x[2000:]        # noqa: E731
        arc = lambda *m: arc_bytes([(n, TEX, 2, x) for n, x in m])        # noqa: E731
        with tempfile.TemporaryDirectory() as t:
            root = lambda n: os.path.join(t, n)        # noqa: E731
            japanese = arc(('a', a), ('b', b), ('c', c), ('d', d), ('e', e))
            translated = arc(('a', a), ('b', tr(b)), ('d', mod(d)))      # c and e gone, d as the mod makes it
            write(root('jp'), path, japanese)
            write(root('id'), path, translated)
            write(root('id'), modpkg.TALK, b'the talk is a translated one')
            changed = write(t, 'mod.arc', arc(('a', a), ('b', mod(b)), ('c', mod(c)), ('d', mod(d))))
            meta = {'id': 'mod', 'name': 'Mod', 'version': '1', 'author': 'x'}
            man, payloads, _ = modpkg.build({path: changed}, root('jp'), meta, copies=False)
            self.assertEqual(sorted(m['op'] for m in man['files'][0]['members']), ['patch', 'patch', 'patch', 'remove'])
            pkg = os.path.join(t, 'mod.sb3umod')
            modpkg.write_package(pkg, man, payloads)
            os.mkdir(root('discs'))
            with zipfile.ZipFile(os.path.join(root('discs'), 'files.zip'), 'w') as z:
                z.writestr(hashlib.sha1(translated).hexdigest(), translated)
            with open(os.path.join(root('discs'), 'discs.json'), 'w') as f:
                json.dump({'id-1': {'language': 'id', 'files': {path: [len(translated), hashlib.sha1(translated).hexdigest()]}}}, f)
            store = discs.Store(root('discs'), root('jp'))

            def merged(disc, p, base=None):
                r = modpkg.merge(root(disc), [modpkg.Package.open(p)], root(base) if base else None, 'full@1' if base else 'jp')
                return r.files[path] if not r.refused else r.refused[0][1]
            want = merged('jp', pkg, 'id')
            self.assertEqual([m.name for m in mtarc.Arc.parse(want).members], ['a', 'b', 'c', 'd'])
            self.assertIn('no discs.json', discs.check(modpkg.Package.open(pkg), store)[0])
            self.assertIn('differs from the original disc', merged('id', pkg))
            info, ways = discs.make(modpkg.Package.open(pkg), store)
            self.assertEqual(len(info['ways']), 2)                 # b translated, c gone; d is there, e needn't go
            good = os.path.join(t, 'good.sb3umod')
            discs.write(pkg, good, info, ways)
            quiet = lambda *x: None        # noqa: E731
            self.assertEqual(discs.check(modpkg.Package.open(good), store, quiet), [])
            self.assertEqual(merged('id', good), want)
            self.assertEqual(merged('jp', good), merged('jp', pkg))
            again = os.path.join(t, 'again.sb3umod')
            discs.write(good, again, *discs.make(modpkg.Package.open(good), store))
            with open(good, 'rb') as x, open(again, 'rb') as y:
                self.assertEqual(x.read(), y.read())

            def damaged(change, files=ways):
                i = json.loads(json.dumps(info))
                change(i)
                discs.write(pkg, again, i, files)
                return discs.check(modpkg.Package.open(again), store, quiet)[0], merged('id', again), merged('jp', again) == merged('jp', pkg)
            lacks = damaged(lambda i: i['ways'].pop())
            self.assertIn('no way', lacks[0])
            self.assertIn('differs from the original disc', lacks[1])
            self.assertTrue(lacks[2])                              # the original disc asks for none of it
            for change in (lambda i: i['ways'][0].update(dst_sha1='0' * 40), lambda i: i['ways'][0].update(payload='mod.json'),
                           lambda i: i['ways'].append(i['ways'][0]), lambda i: i['order'].update({'nativeWii/rom/else.arc': ['a:0']}),
                           lambda i: i.update(ways=[1] * 20001)):
                self.assertIn('discs.json', damaged(change)[1])
            self.assertIn('result differs', damaged(lambda i: None, {n: bytes(len(x)) if n.endswith('.bin') else x for n, x in ways.items()})[1])
            store.zip.close()

    def test_copies(self):
        """`copy`: the game's own pieces named instead of carried, and the same files made of them."""
        base, enemy, demo = ('nativeWii/rom/' + n for n in ('player/pl000/pl000_x.arc', 'enemy/m900.arc', 'demo/d.arc'))
        new = 'nativeWii/roster/mod/one/rom/player/pl000/pl000_x.arc'
        a, b, c, d, own = (rnd(900 + i, 70 + i) for i in range(5))
        with tempfile.TemporaryDirectory() as t:
            root, there = os.path.join(t, 'jp'), os.path.join(t, 'discs')
            write(root, base, arc_bytes([('a', TEX, 2, a), ('b', TEX, 2, b)]))
            write(root, enemy, arc_bytes([('e\\b', TEX, 2, b), ('e\\c', TEX, 2, c), ('e\\d', TEX, 2, d)]))
            write(root, demo, arc_bytes([('d\\c', TEX, 2, c)] + [('d\\more', TEX, 2, rnd(5000, 80))]))
            translated = arc_bytes([('e\\b', TEX, 2, b), ('e\\c', TEX, 2, rnd(901, 81)), ('e\\d', TEX, 2, rnd(902, 82))])
            digest = hashlib.sha1(translated).hexdigest()
            os.mkdir(there)
            with zipfile.ZipFile(os.path.join(there, 'files.zip'), 'w') as z:
                z.writestr(digest, translated)
            with open(os.path.join(there, 'discs.json'), 'w') as f:
                json.dump({'id-1': {'language': 'id', 'files': {enemy: [len(translated), digest]}}}, f)
            store = discs.Store(there, root)

            def add(name, data, payload):
                return {'member': name, 'type': f'{TEX:08x}', 'flags': 2, 'op': 'add', 'dst_size': len(data), 'dst_sha1': modpkg.sha1(data), 'payload': payload}
            payloads = {'payload/1.bin': b, 'payload/2.bin': c, 'payload/3.bin': d, 'payload/4.bin': own}
            pieces = [add('n\\' + n, x, f'payload/{i + 1}.bin') for i, (n, x) in enumerate((('b', b), ('c', c), ('d', d), ('own', own)))]
            man = {'format': 'sb3umod', 'format_version': 2, 'game': modpkg.GAME, 'id': 'mod', 'name': 'Mod', 'version': '1', 'author': 'x',
                   'characters': [{'id': 'one', 'base': 0, 'costume': 1, 'names': {'en': 'One'}}],
                   'files': [{'path': new, 'kind': 'arc', 'from': base, 'orig_size': 1, 'members': pieces}]}

            def package(m, files, name):
                p = os.path.join(t, name)
                modpkg.write_package(p, m, files)
                return p
            old = package(man, payloads, 'old.sb3umod')
            members = copies.index(root, os.path.join(t, 'index.tsv'))
            self.assertEqual(copies.index(root, os.path.join(t, 'index.tsv')), members)
            named, n, left = copies.make(modpkg.Package.open(old).manifest, root, store, members)
            at = {o['member']: o.get('copy', o.get('payload')) for o in named['files'][0]['members']}
            self.assertEqual(at['n\\b'], {'path': base, 'member': 'b', 'type': f'{TEX:08x}'})        # the entry's own file first
            self.assertEqual(at['n\\c'], {'path': demo, 'member': 'd\\c', 'type': f'{TEX:08x}'})     # the translated disc has another one in m900
            self.assertEqual((at['n\\d'], at['n\\own']), ('payload/3.bin', 'payload/4.bin'))        # nowhere the same on all of them; the modder's
            self.assertEqual((n, len(left), named['format_version']), (2, 1, 5))
            good = os.path.join(t, 'good.sb3umod')
            self.assertEqual(copies.write(old, good, named), [2, len(b) + len(c)])
            pkg = modpkg.Package.open(good)
            self.assertEqual(modpkg.verify(pkg, root), [])
            self.assertEqual(sorted(x for x in pkg.zip.namelist() if x.startswith('payload/')), ['payload/3.bin', 'payload/4.bin'])
            self.assertTrue(copies.same_result(modpkg.Package.open(old), pkg, root))
            merged = lambda p: modpkg.merge(root, [modpkg.Package.open(p)], None, 'jp').files[new]        # noqa: E731
            self.assertEqual(merged(good), merged(old))
            self.assertEqual(discs.pieces(pkg.manifest, store), [])
            self.assertEqual(copies.write(good, os.path.join(t, 'again.sb3umod'), copies.make(pkg.manifest, root, store, members)[0]), [0, 0])

            def changed(change):
                m = json.loads(json.dumps(named))
                change(m, next(o for o in m['files'][0]['members'] if o['member'] == 'n\\c'))
                return m
            # only on the released disc that lacks it, in the language it plays there
            other = changed(lambda m, o: o['copy'].update(path=enemy, member='e\\c'))
            self.assertIn('is another one on id-1', discs.pieces(other, store)[0])
            japanese = changed(lambda m, o: (o['copy'].update(path=enemy, member='e\\c'),
                                             m['files'][0].update(lang={'id': {'members': pieces[3:]}})))
            self.assertEqual(discs.pieces(japanese, store), [])
            for change in (lambda m, o: o['copy'].update(member='gone'), lambda m, o: o.update(dst_sha1='0' * 40), lambda m, o: o['copy'].update(path='nativeWii/rom/no.arc')):
                p = package(changed(change), payloads, 'bad.sb3umod')
                self.assertIn('differs from the original disc', modpkg.verify(modpkg.Package.open(p), root)[0])
                self.assertNotIn(new, modpkg.merge(root, [modpkg.Package.open(p)], None, 'jp').files)
            for change, why in ((lambda m, o: m.update(format_version=4), 'must be 5'), (lambda m, o: o.update(payload='payload/2.bin'), 'instead of a payload'),
                                (lambda m, o: o.update(op='replace', src_size=1, src_sha1='0' * 40), 'only an add'), (lambda m, o: o['copy'].update(path='nativeWii/../x'), 'disc path'),
                                (lambda m, o: o['copy'].update(path=new), 'disc path'), (lambda m, o: o['copy'].update(member='x' * 64), 'too long'),
                                (lambda m, o: o['copy'].update(type='1'), '8 lowercase hex'), (lambda m, o: o.update(copy=base), 'copy must be')):
                self.assertTrue(any(why in e for e in modpkg.check_manifest(changed(change), set(payloads))), why)
            store.zip.close()

    def test_version_key(self):
        self.assertGreater(modpkg.version_key('1.10'), modpkg.version_key('1.9'))


if __name__ == '__main__':
    unittest.main(verbosity=2)
