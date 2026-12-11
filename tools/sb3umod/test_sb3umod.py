"""Unit tests of the .sb3umod reference on synthetic ARCs (no game data):  python -I tools/sb3umod/test_sb3umod.py"""
import hashlib
import json
import os
import random
import sys
import tempfile
import unittest
import zlib

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import modpkg  # noqa: E402
import mtarc  # noqa: E402
import vcdiff  # noqa: E402

TEX, RMD, LMT = 0x241f5deb, 0x58a15856, 0x76820d81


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
        # one member byte differs (the file size can stay the same): the member check refuses the whole mod
        bad = arc_bytes([('x\\enemy', LMT, 2, rnd(900, 26)), ('m\\pl900', RMD, 2, self.rmd[:-1] + b'!')])
        orig_size = os.path.getsize(os.path.join(self.orig, *self.p_enemy.split('/')))
        write(self.orig, self.p_enemy, bad)
        res = modpkg.merge(self.orig, [pkg])
        self.assertEqual(res.applied, [])
        self.assertEqual(res.files, {})
        self.assertIn('orig_size' if len(bad) != orig_size else 'src_sha1', res.refused[0][1])
        write(self.orig, self.p_enemy, bad + b'pad')                     # another size: orig_size refuses
        self.assertIn('orig_size', modpkg.merge(self.orig, [pkg]).refused[0][1])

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
        expect = hashlib.sha1(('sb3umod-merge-1jp' + f'test-mod@1.0:{a.sha256}mod-b@1.0:{b.sha256}').encode()).hexdigest()
        self.assertEqual(res.key, expect)

    def test_manifest_checks(self):
        pkg, man, _ = self.make()
        bad = json.loads(json.dumps(man))
        bad['id'] = 'Bad Id'
        bad['files'][0]['path'] = '../x'
        bad['format_version'] = 2
        errs = modpkg.check_manifest(bad)
        self.assertTrue(any('id must' in e for e in errs))
        self.assertTrue(any('path must' in e for e in errs))
        self.assertTrue(any('newer' in e for e in errs))
        self.assertEqual(modpkg.verify(pkg, self.orig), [])

    def test_version_key(self):
        self.assertGreater(modpkg.version_key('1.10'), modpkg.version_key('1.9'))


if __name__ == '__main__':
    unittest.main(verbosity=2)
