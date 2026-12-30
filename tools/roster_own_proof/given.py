"""What given.cpp plays with: the battle files of a character's general on the disc and his own, member by member, in their order.
  python given.py OUT --made                      a small made-up general and character (names only), for a run without any package
  python given.py OUT ROM LAID_OUT KEY            ROM = the disc's nativeWii/rom, LAID_OUT = a folder the applier wrote (roster.toml in it),
                                                  KEY = the character ("kaze-uji/kaze_uji")
Lines: "C key base costume name_tag dir", "F path" (an archive as it is asked for), "M class name print class:name,class:name" (a print of
the content; the names its content asks for). No content is written."""
import glob, os, re, struct, sys, tomllib, zlib
T = {'RMD': 0x58A15856, 'TEX': 0x241F5DEB, 'EFL': 0x6D5AE854, 'EAN': 0x4E397417, 'E2D': 0x276DE8B7, 'ECO': 0x76042FD2, 'MEF': 0x052CCE4E, 'LMT': 0x76820D81, 'PRM': 0x3B5A0DA5}
WHAT = {v: k for k, v in T.items()}
NAMED = re.compile(rb'[A-Za-z0-9_\\]{8,63}')
def wants(kind, name):  # the class a piece asks for by this name
    if kind == 'RMD': return 'TEX'
    for start, c in (('effect\\tex\\', 'TEX'), ('effect\\ean\\', 'EAN'), ('effect\\efl\\', 'EFL'), ('effect\\e2d\\', 'E2D'), ('effect\\mod\\', 'RMD'), ('model\\', 'RMD'), ('id\\texture\\', 'TEX')):
        if name.startswith(start): return c
    return None
def members(d):
    n = struct.unpack('>H', d[6:8])[0]
    for i in range(n):
        e = d[8 + 80 * i:88 + 80 * i]
        kind, packed, _, off = struct.unpack('>4I', e[64:80])
        raw = d[off:off + packed]
        try: raw = zlib.decompress(raw)
        except zlib.error: pass
        yield e[:64].split(b'\0')[0].decode('latin1'), kind, raw
def write(out, path, d):
    out.append('F ' + path)
    for name, kind, raw in members(d):
        k = WHAT.get(kind); asks = []
        if k in ('RMD', 'EFL', 'E2D', 'ECO'):
            for m in dict.fromkeys(x.decode().lower() for x in NAMED.findall(raw) if b'\\' in x):
                w = wants(k, m)
                if w and m != name.lower(): asks.append('%08X:%s' % (T[w], m))
        out.append('M %08X %s %08X %s' % (kind, name, zlib.crc32(raw), ','.join(asks) or '-'))
def main():
    out = []; b, tag = 16, 'r1abc'
    if sys.argv[2] == '--made':
        own = 'roster\\made\\made\\'; out.append('C made/made 16 0 %s /nativeWii/roster/made/made' % tag)
        def file(path, mark, brings):
            out.append('F ' + path)
            for kind, name, asks in brings:
                out.append('M %08X %s %s %s' % (T[kind], name, mark, ','.join('%08X:%s' % (T[a], n) for a, n in asks) or '-'))
        g = 'model\\game\\pl016\\'; e = 'effect\\efl\\pl\\pl016\\pl016_0'
        parts = {'_model': [('TEX', g + 'pl016_BM', []), ('RMD', g + 'pl016', [('TEX', g + 'pl016_bm')])],
                 '_wep00': [('TEX', g + 'wp016_00_BM', []), ('RMD', g + 'wp016_00', [('TEX', g + 'wp016_00_bm')]), ('RMD', g + 'wp016_01', [('TEX', g + 'wp016_00_bm')])],
                 '_def': [('TEX', 'effect\\tex\\pl016', []), ('EAN', 'effect\\ean\\pl016', []), ('EFL', e + '00', [('TEX', 'effect\\tex\\pl016'), ('EAN', 'effect\\ean\\pl016')]),
                          ('EFL', e + '01', [('TEX', 'effect\\tex\\pl016')]), ('ECO', 'effect\\xls\\efl_pl016', [('EFL', e + '00'), ('EFL', e + '01')]), ('MEF', 'effect\\mef\\pl016', []),
                          ('PRM', 'actorParam\\pl016\\pl016', []), ('LMT', 'motion\\pl016\\pl016', [])],
                 '': [('LMT', 'motion\\pl016\\pl016_01', [])]}
        parts['_id'] = [m for m in parts['_def'] if m[0] in ('TEX', 'EAN', 'EFL', 'ECO', 'MEF', 'PRM')]
        for end, brings in parts.items(): file('rom\\player\\pl016\\pl016' + end, 'D15C0000', brings)
        for end in ('_model', '_wep00', '_def', ''): file(own + 'rom\\player\\pl016\\pl016' + end, '0A110000', parts[end])
    else:
        rom, laid, key = sys.argv[2:5]
        lists = [p for p in glob.glob(laid + '/**/roster.toml', recursive=True)]
        c = next(x for x in tomllib.load(open(lists[0], 'rb'))['character'] if x['key'] == key)
        b = c['base']; root = os.path.dirname(lists[0]) + '/' + key
        out.append('C %s %d %d %s %s' % (key, b, c['costume'], c.get('name_tag', '-'), c['dir']))
        for p in sorted(glob.glob('%s/player/pl%03d/*.arc' % (rom, b))): write(out, 'rom\\player\\pl%03d\\%s' % (b, os.path.basename(p)[:-4].lower()), open(p, 'rb').read())
        for f in c['files']:
            if re.match(r'rom/player/pl%03d/.*\.arc$' % b, f): write(out, (c['dir'][len('/nativeWii/'):] + '/' + f[:-4]).replace('/', '\\').lower(), open(root + '/' + f, 'rb').read())
    open(sys.argv[1], 'w', encoding='latin1', newline='\n').write('\n'.join(out) + '\n')
main()
