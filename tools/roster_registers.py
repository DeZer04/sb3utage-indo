#!/usr/bin/env python3
"""Does the translated code write back every register the record table reads?

  python -I tools/roster_registers.py GENERATED/base_translation_sources.bin
  python -I tools/roster_registers.py SYNCS.txt              the same from a list "PLACE<tab>1,3,30,31<tab>called" (made where the big file is)
  python -I tools/roster_registers.py --places FILE          writes the places such a list needs
  --table FILE                                               another table than the repo's

A guest register is a variable of the translated function (`uint32_t r25 = ctx->gpr[25];`). Before a call only those the called
function can read are written to ctx->gpr; a native one gets all that were changed. OwnRow (utage_roster_own.inc) looks at the
registers of the place a request comes from, which may be some calls up: one that nobody in between keeps isn't written back,
and OwnRow would read what another function left there. The interpreter of the offline proofs has all 32, so no proof sees it.

Checked in utage_roster_records.inc: a row's own register at its place (kReg, kField) when it has no entry in kRecordCures, the
register that keeps the argument in the function in between (kArg), the object's register at the call that leads into its method
(kFrame, roster_records.py CALLERS).
Ends with 1 when a register is not written back, or a place is not in the translated code."""
import re, sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from roster_records import CALLERS, TABLE

# Called for nothing but an address: the translator puts 0x8010D8C4 and 0x8010D8D8 in the caller's text, and no native is asked there.
INLINED = {0x800DAFE4, 0x800DB0E0, 0x800DB1DC, 0x800DB3B4, 0x80171AF8, 0x80171C10, 0x80531994}


def needs(table=None):
    text = (Path(table) if table else Path(__file__).resolve().parent.parent / TABLE).read_text(encoding='utf8')
    out = {}   # place: {register: what for}
    def need(place, reg, why): out.setdefault(place, {})[reg] = why
    cured = set(re.findall(r'\{G\((\w+)\), (?:kArg|kFrame|kOpen), \w+, \w+\}', text))
    for p, w, who, reg in re.findall(r'\{G\((\w+)\), -?\d+, (\d), (kReg|kField), (\d+),', text):
        if p not in cured:
            need(0x80000000 | int(p, 16), int(reg), 'write' if w == '1' else 'read')
    for p, f, reg in re.findall(r'\{G\((\w+)\), G\((\w+)\), (\d+)\}', text):
        if reg != '0':
            need(0x80000000 | int(p, 16), int(reg), f'the argument of 80{f}')
    for (first, _), (chain, reg) in CALLERS.items():
        need(chain[0], reg, f'the object of the method {first:08X}')
    return out


def written(path, places):
    """{place: [set of registers written back, one for each time the call is in the text]}"""
    got = {}
    if path.suffix == '.txt':
        for l in path.read_text(encoding='utf8', errors='replace').splitlines():
            c = l.strip('\ufeff').split('\t')
            if len(c) >= 2 and len(c[0]) == 8:
                got.setdefault(int(c[0], 16), []).append({int(x) for x in c[1].split(',') if x})
        return got
    want = {b'%08X' % (p + 4): p for p in places}
    call, back = re.compile(rb'ctx->lr = 0x([0-9A-Fa-f]{8})u;'), re.compile(rb'ctx->gpr\[(\d+)\] = r\1;')
    with open(path, 'rb') as f:
        keep = b''
        while True:
            b = f.read(32 << 20)
            t = keep + b
            edge = len(t) if not b else len(t) - 16384
            for m in call.finditer(t):
                if m.start() >= edge:
                    break
                p = want.get(m[1].upper())
                if p is not None:
                    ends = [x for x in (t.find(b'ctx->lr = 0x', m.end(), m.end() + 12000), t.find(b'Invoke', m.end(), m.end() + 12000)) if x >= 0]
                    got.setdefault(p, []).append({int(x[1]) for x in back.finditer(t, m.end(), min(ends, default=m.end() + 12000))})
            if not b:
                return got
            keep = t[max(0, edge):]


def main():
    want = needs(sys.argv[sys.argv.index('--table') + 1] if '--table' in sys.argv else None)
    if sys.argv[1] == '--places':
        Path(sys.argv[2]).write_text('\n'.join(f'{p:08X}' for p in sorted(want)) + '\n', encoding='ascii')
        print(len(want), 'places')
        return 0
    got = written(Path(sys.argv[1]), want)
    bad = lost = 0
    for p, regs in sorted(want.items()):
        if p not in got:
            if p not in INLINED:
                lost += 1
                print(f'WRONG: {p:08X}: no such call in the translated code')
            continue
        for reg, why in regs.items():
            if not all(reg in s for s in got[p]):
                bad += 1
                print(f'WRONG: {p:08X}: r{reg} ({why}) is not written back; written: {sorted(set.intersection(*got[p]))}')
    print(f'{len(want)} places, {bad} registers not written back, {lost} places not found')
    return 1 if bad or lost else 0


if __name__ == '__main__':
    sys.exit(main())
