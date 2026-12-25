"""arcnames.py ROM NUMBER...: which of the game's archives (not rom/player/plNNN itself) have members named after a general (pl016, wp016, se_pl016, evp016 left out)."""
import os, re, struct, sys, collections
if len(sys.argv) > 2 and sys.argv[2] == '--list':  # every archive's name (bounds.cpp --archives)
    for d, _, fs in sorted(os.walk(sys.argv[1])):
        for f in sorted(fs):
            if f.lower().endswith('.arc'): print(os.path.relpath(os.path.join(d, f), sys.argv[1]).replace('\\', '/'))
    sys.exit(0)
rom = sys.argv[1]; want = {int(x) for x in sys.argv[2:]}; pat = re.compile(r'(?:^|[\\/_])(?:pl|wp)(\d{3})(?=[\\/_.]|$)')
out = collections.defaultdict(lambda: collections.defaultdict(list)); seen = bad = 0
for d, _, fs in os.walk(rom):
    for f in fs:
        if not f.lower().endswith('.arc'): continue
        p = os.path.join(d, f); rel = os.path.relpath(p, rom).replace('\\', '/'); seen += 1
        with open(p, 'rb') as h:
            head = h.read(12)
            big = head[:4] in (b'\0CRA',); e = '>' if big else '<'
            if head[:4] not in (b'\0CRA', b'ARC\0'): bad += 1; continue
            n = struct.unpack(e + 'H', head[6:8])[0]; h.seek(8); t = h.read(80 * n + 16)
        off = 0
        names = [m.group(0).decode('latin1') for m in re.finditer(rb'[A-Za-z0-9_\\]{6,63}(?=\0)', t)]
        for m in names:
            for x in set(pat.findall(m.lower())):
                if int(x) in want: out[rel][int(x)].append(m)
print(seen, 'archives,', bad, 'of another kind')
for rel in sorted(out):
    for n, m in sorted(out[rel].items()):
        if rel.startswith('player/pl%03d/' % n): continue
        kinds = collections.Counter(x.split('\\')[0].lower() for x in m); body = any('_body' in x or re.search(r'\\pl\d+$', x) for x in m if x.lower().startswith('model'))
        print('%-40s general %2d: %3d names %s%s | %s' % (rel, n, len(m), dict(kinds), ' MODEL' if body else '', ', '.join(m[:2])))
