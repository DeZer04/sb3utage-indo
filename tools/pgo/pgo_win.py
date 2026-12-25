"""Windows PGO profiles from testers: check them against the instrumented build and work out merge weights.

  pgo_win.py reference <run.profraw> <out.json> [--exe SB3Utage.exe]
      The build's fingerprint from a .profraw of a run of that build: the raw profile header's fields that are the
      same in every run of one binary (data/counter/names sizes and offsets), plus the exe's size and PE timestamp.
  pgo_win.py check <reference.json> <run.profraw>...  [--min-seconds N] [--json out.json]
      Each file: OK / why not (another build, cut short, too short a run), with the run's .json beside it.
  pgo_win.py weights <checked.json> <tester|run|time> <out.txt>
      llvm-profdata --weighted-input lines (weight,path) for the files the check passed, from each file's total count
      (<file>.total, written by b-pgo-win.ps1 with llvm-profdata show --detailed-summary):
        time    every file weight 1: counts add up, a long session weighs more than a short one;
        run     every run the same total;
        tester  every tester (folder) the same total, their runs added up inside it.

The header is LLVM's raw profile header: version 10 (clang 19-20) Magic Version BinaryIdsSize NumData
PaddingBytesBeforeCounters NumCounters PaddingBytesAfterCounters NumBitmapBytes PaddingBytesAfterBitmapBytes NamesSize
CountersDelta BitmapDelta NamesDelta NumVTables VNamesSize ValueKindLast; version 11 (llvm-mingw's clang 23, read from
a file it wrote) has three more fields before NamesSize (zero in our builds). NamesDelta is an address (ASLR), so it
is left out of the fingerprint; the binary id after the header (the exe's 16-byte build id on Windows) is in it.
"""
import json
import os
import pathlib
import struct
import sys

MAGIC = 0xFF6C70726F667281
FIELDS_V10 = ['Magic', 'Version', 'BinaryIdsSize', 'NumData', 'PaddingBytesBeforeCounters', 'NumCounters',
              'PaddingBytesAfterCounters', 'NumBitmapBytes', 'PaddingBytesAfterBitmapBytes', 'NamesSize',
              'CountersDelta', 'BitmapDelta', 'NamesDelta', 'NumVTables', 'VNamesSize', 'ValueKindLast']
FIELDS_V11 = FIELDS_V10[:9] + ['V11Field9', 'V11Field10', 'V11Field11'] + FIELDS_V10[9:]
LAYOUTS = {10: FIELDS_V10, 11: FIELDS_V11}
VOLATILE = {'NamesDelta', '_size'}
# __llvm_profile_data in raw version 10 (x86-64): NameRef FuncHash CounterPtr BitmapPtr FunctionPointer Values
# (8 bytes each) NumCounters(4) NumValueSites(2 x 2... ) NumBitmapBytes(4): 64 bytes with padding.
DATA_RECORD = 64


def read_header(path):
    with open(path, 'rb') as f:
        raw = f.read(4096)
    if len(raw) < 16:
        raise ValueError('shorter than a raw profile header')
    magic, version = struct.unpack_from('<QQ', raw, 0)
    if magic != MAGIC:
        raise ValueError('not an LLVM raw profile (magic %016x)' % magic)
    fields = LAYOUTS.get(version & 0xFFFFFFFF)
    if fields is None:
        raise ValueError('raw profile version %d, this tool knows %s' % (version & 0xFFFFFFFF, sorted(LAYOUTS)))
    if len(raw) < 8 * len(fields):
        raise ValueError('shorter than a raw profile header')
    header = dict(zip(fields, struct.unpack_from('<%dQ' % len(fields), raw, 0)))
    header['_size'] = 8 * len(fields)
    ids = header['BinaryIdsSize']
    if ids > 4096 - header['_size']:
        raise ValueError('binary ids too long (%d)' % ids)
    header['BinaryIds'] = raw[header['_size']:header['_size'] + ids].hex()
    return header


def minimal_size(h):
    return (h['_size'] + h['BinaryIdsSize'] + h['NumData'] * DATA_RECORD + h['PaddingBytesBeforeCounters'] +
            h['NumCounters'] * 8 + h['PaddingBytesAfterCounters'] + h['NumBitmapBytes'] +
            h['PaddingBytesAfterBitmapBytes'] + h['NamesSize'])


def fingerprint(h):
    return {k: v for k, v in h.items() if k not in VOLATILE}


def run_meta(profraw):
    meta = pathlib.Path(profraw).with_suffix('.json')
    if not meta.exists():
        return None
    try:
        return json.loads(meta.read_text(encoding='utf-8'))
    except (OSError, ValueError):
        return {'_error': 'unreadable .json'}


def cmd_reference(args):
    profraw, out = args[0], args[1]
    exe = args[args.index('--exe') + 1] if '--exe' in args else None
    h = read_header(profraw)
    ref = {'format': 1, 'from': os.path.basename(profraw), 'header': fingerprint(h), 'minimal_size': minimal_size(h)}
    meta = run_meta(profraw)
    if meta and 'exe' in meta:
        ref['exe'] = meta['exe']
    if exe:
        with open(exe, 'rb') as f:
            data = f.read(4096)
        pe = struct.unpack_from('<I', data, 0x3C)[0]
        ref['exe_file'] = {'name': os.path.basename(exe), 'size': os.path.getsize(exe),
                           'pe_timestamp': struct.unpack_from('<I', data, pe + 8)[0]}
    pathlib.Path(out).write_text(json.dumps(ref, indent=2) + '\n', encoding='utf-8')
    print('reference: %d functions, %d counters, names %d bytes -> %s' %
          (h['NumData'], h['NumCounters'], h['NamesSize'], out))


def cmd_check(args):
    ref = json.loads(pathlib.Path(args[0]).read_text(encoding='utf-8'))
    min_seconds = 0
    out = None
    files = []
    i = 1
    while i < len(args):
        if args[i] == '--min-seconds':
            min_seconds = int(args[i + 1]); i += 2
        elif args[i] == '--json':
            out = args[i + 1]; i += 2
        else:
            files.append(args[i]); i += 1
    results = []
    for path in files:
        r = {'path': os.path.abspath(path), 'tester': pathlib.Path(path).parent.name, 'ok': False}
        try:
            h = read_header(path)
            fp = fingerprint(h)
            diff = [k for k in ref['header'] if fp.get(k) != ref['header'][k]]
            size = os.path.getsize(path)
            meta = run_meta(path)
            r['seconds'] = (meta or {}).get('seconds')
            r['cpu'] = (meta or {}).get('cpu')
            r['started'] = (meta or {}).get('started_utc')
            if diff:
                r['why'] = 'another build (%s differ)' % ', '.join(diff[:4])
            elif size < ref['minimal_size']:
                r['why'] = 'cut short (%d of at least %d bytes)' % (size, ref['minimal_size'])
            elif meta is None:
                r['why'] = 'no .json beside it'
            elif 'exe' in ref and meta.get('exe', {}).get('size') not in (None, 0, ref['exe'].get('size')):
                r['why'] = 'the .json names another exe (size %s)' % meta['exe'].get('size')
            elif min_seconds and (r['seconds'] or 0) < min_seconds:
                r['why'] = 'short run (%s s < %d s)' % (r['seconds'], min_seconds)
            else:
                r['ok'] = True
                r['why'] = ''
        except (OSError, ValueError) as e:
            r['why'] = str(e)
        results.append(r)
        print('%-4s %-60s %6s s  %s' % ('OK' if r['ok'] else 'SKIP', os.path.relpath(path)[-60:],
                                         r.get('seconds') if r.get('seconds') is not None else '?', r['why']))
    ok = sum(1 for r in results if r['ok'])
    print('%d of %d files usable' % (ok, len(results)))
    if out:
        pathlib.Path(out).write_text(json.dumps(results, indent=2) + '\n', encoding='utf-8')
    return 0 if ok else 1


def cmd_weights(args):
    results = json.loads(pathlib.Path(args[0]).read_text(encoding='utf-8'))
    mode, out = args[1], args[2]
    usable = [r for r in results if r['ok']]
    for r in usable:
        total = pathlib.Path(r['path'] + '.total')
        r['total'] = int(total.read_text().strip()) if total.exists() else 0
    lines = []
    if mode == 'time' or not usable:
        lines = ['1,%s' % r['path'] for r in usable]
    else:
        key = (lambda r: r['tester']) if mode == 'tester' else (lambda r: r['path'])
        groups = {}
        for r in usable:
            groups.setdefault(key(r), []).append(r)
        totals = {g: sum(r['total'] for r in rs) for g, rs in groups.items()}
        top = max(totals.values()) or 1
        for g, rs in sorted(groups.items()):
            w = 1 if totals[g] <= 0 else max(1, min(1000, round(top / totals[g])))
            print('group %-40s %3d runs  total %15d  weight %d' % (g[-40:], len(rs), totals[g], w))
            lines += ['%d,%s' % (w, r['path']) for r in rs]
    pathlib.Path(out).write_text('\n'.join(lines) + '\n', encoding='utf-8')
    print('%d weighted inputs (%s) -> %s' % (len(lines), mode, out))


def main():
    if len(sys.argv) < 2:
        print(__doc__)
        return 2
    cmd, args = sys.argv[1], sys.argv[2:]
    if cmd == 'reference':
        return cmd_reference(args)
    if cmd == 'check':
        return cmd_check(args)
    if cmd == 'weights':
        return cmd_weights(args)
    print(__doc__)
    return 2


if __name__ == '__main__':
    sys.exit(main() or 0)
