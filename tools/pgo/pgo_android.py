"""Android PGO profiles from testers (the 1.0.9-pgogen recorder APK): check them against the instrumented build and
work out merge weights. The Android twin of the PC's tools/pgo/pgo_win.py (perf/pc-1.0.9); tools/b-pgo-android.ps1
runs it.

  pgo_android.py reference <run.profraw> <out.json> [--lib libmain.so]
      The build's fingerprint from a .profraw of a run of that build: the raw profile header's fields that are the
      same in every run of one library (data/counter/names sizes, relative offsets) and its binary id (libmain's
      GNU build id), plus, with --lib, the build id read from the unstripped library itself as a cross-check.
  pgo_android.py check <reference.json> <run.profraw>... [--min-seconds N] [--json out.json]
      Each file: OK / why not (another build, cut short, too short a run), with what the run's .json says.
  pgo_android.py weights <checked.json> <tester|class|run|time> <out.txt> [--class-weights entry=5,low=3]
      llvm-profdata --weighted-input lines (weight,path) for the files the check passed, from each file's total count
      (<file>.total, written by b-pgo-android.ps1 with llvm-profdata show --detailed-summary):
        time    every file weight 1: counts add up, a long session weighs more than a short one;
        run     every run the same total;
        tester  every tester (zip or folder) the same total, their runs added up inside it;
        class   every phone class (the .json's phone_class: entry, low, mid, high) the same total, and inside a class
                every tester the same; --class-weights then multiplies a class (the 1.0.8 merge gave the A54 5x:
                a slow phone plays few frames, and its 30 FPS Limit and catch-up paths count only with weight).

The header is LLVM's raw profile header, version 10 for the NDK r28c clang 19 (and 20): Magic Version BinaryIdsSize
NumData PaddingBytesBeforeCounters NumCounters PaddingBytesAfterCounters NumBitmapBytes PaddingBytesAfterBitmapBytes
NamesSize CountersDelta BitmapDelta NamesDelta NumVTables VNamesSize ValueKindLast. NamesDelta is an address (the
library loads at a random one), so it is left out of the fingerprint; the binary ids after the header are in it.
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
# With no bitmap bytes (no MC/DC), BitmapDelta is the empty bitmap section's start minus the data section's: an
# address like NamesDelta, different in every run of the same build (seen 2026-12-18 on 6 testers' phones).
# __llvm_profile_data, raw version 10 on a 64-bit target: NameRef FuncHash CounterPtr BitmapPtr FunctionPointer Values
# (8 bytes each), NumCounters (4), NumValueSites (2 x 2), NumBitmapBytes (4): 60, padded to 64.
DATA_RECORD = 64
CLASSES = ['entry', 'low', 'mid', 'high']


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
    volatile = VOLATILE | ({'BitmapDelta'} if h.get('NumBitmapBytes') == 0 else set())
    return {k: v for k, v in h.items() if k not in volatile}


def elf_build_id(path):
    """The GNU build id of an ELF64 little-endian file (libmain.so), as hex, or None."""
    with open(path, 'rb') as f:
        data = f.read()
    if data[:4] != b'\x7fELF' or data[4] != 2 or data[5] != 1:
        return None
    shoff, = struct.unpack_from('<Q', data, 0x28)
    shentsize, shnum = struct.unpack_from('<HH', data, 0x3A)
    for i in range(shnum):
        base = shoff + i * shentsize
        sh_type, = struct.unpack_from('<I', data, base + 4)
        if sh_type != 7:  # SHT_NOTE
            continue
        off, size = struct.unpack_from('<QQ', data, base + 0x18)
        pos = off
        while pos + 12 <= off + size:
            namesz, descsz, ntype = struct.unpack_from('<III', data, pos)
            name = data[pos + 12:pos + 12 + namesz]
            desc_at = pos + 12 + ((namesz + 3) & ~3)
            if ntype == 3 and name.rstrip(b'\0') == b'GNU':
                return data[desc_at:desc_at + descsz].hex()
            pos = desc_at + ((descsz + 3) & ~3)
    return None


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
    lib = args[args.index('--lib') + 1] if '--lib' in args else None
    h = read_header(profraw)
    ref = {'format': 1, 'platform': 'android', 'from': os.path.basename(profraw), 'header': fingerprint(h),
           'minimal_size': minimal_size(h)}
    meta = run_meta(profraw)
    if meta and meta.get('app_version'):
        ref['app_version'] = meta['app_version']
    if lib:
        build_id = elf_build_id(lib)
        ref['lib'] = {'name': os.path.basename(lib), 'size': os.path.getsize(lib), 'build_id': build_id}
        if build_id and build_id not in h['BinaryIds']:
            print('WARNING: %s build id %s is not in the profile\'s binary ids %s' % (lib, build_id, h['BinaryIds']))
    pathlib.Path(out).write_text(json.dumps(ref, indent=2) + '\n', encoding='utf-8')
    print('reference: %d functions, %d counters, names %d bytes, binary ids %s -> %s' %
          (h['NumData'], h['NumCounters'], h['NamesSize'], h['BinaryIds'][:48], out))


def short(path):
    """The path relative to here when it can be (another drive cannot), cut to its last 58 characters."""
    try:
        path = os.path.relpath(path)
    except ValueError:
        pass
    return path[-58:]


def cmd_check(args):
    ref = json.loads(pathlib.Path(args[0]).read_text(encoding='utf-8'))
    min_seconds = 0
    out = None
    files = []
    i = 1
    while i < len(args):
        if args[i] == '--min-seconds':
            min_seconds = int(args[i + 1])
            i += 2
        elif args[i] == '--json':
            out = args[i + 1]
            i += 2
        else:
            files.append(args[i])
            i += 1
    results = []
    for path in files:
        r = {'path': os.path.abspath(path), 'tester': pathlib.Path(path).parent.name, 'ok': False}
        try:
            h = read_header(path)
            fp = fingerprint(h)
            diff = [k for k in ref['header'] if fp.get(k) != ref['header'][k]]
            size = os.path.getsize(path)
            meta = run_meta(path) or {}
            r['seconds'] = meta.get('seconds')
            r['phone_class'] = meta.get('phone_class') if meta.get('phone_class') in CLASSES else '?'
            r['device'] = meta.get('device')
            r['soc'] = meta.get('soc')
            r['gpu'] = meta.get('gpu')
            r['app_version'] = meta.get('app_version')
            if diff:
                r['why'] = 'another build (%s differ)' % ', '.join(diff[:4])
            elif size < ref['minimal_size']:
                r['why'] = 'cut short (%d of at least %d bytes)' % (size, ref['minimal_size'])
            elif not meta:
                r['why'] = 'no .json beside it'
            elif min_seconds and (r['seconds'] or 0) < min_seconds:
                r['why'] = 'short run (%s s < %d s)' % (r['seconds'], min_seconds)
            else:
                r['ok'] = True
                r['why'] = ''
        except (OSError, ValueError) as e:
            r['why'] = str(e)
        results.append(r)
        print('%-4s %-58s %6s s  %-5s %-28s %s' % (
            'OK' if r['ok'] else 'SKIP', short(path),
            r.get('seconds') if r.get('seconds') is not None else '?', r.get('phone_class', '?'),
            (r.get('device') or '?')[:28], r['why']))
    ok = sum(1 for r in results if r['ok'])
    print('%d of %d files usable' % (ok, len(results)))
    if out:
        pathlib.Path(out).write_text(json.dumps(results, indent=2) + '\n', encoding='utf-8')
    return 0 if ok else 1


def parse_class_weights(text):
    weights = {}
    for part in (text or '').split(','):
        if '=' in part:
            k, v = part.split('=', 1)
            weights[k.strip()] = float(v)
    return weights


def cmd_weights(args):
    results = json.loads(pathlib.Path(args[0]).read_text(encoding='utf-8'))
    mode, out = args[1], args[2]
    class_weights = parse_class_weights(args[args.index('--class-weights') + 1]) if '--class-weights' in args else {}
    usable = [r for r in results if r['ok']]
    for r in usable:
        total = pathlib.Path(r['path'] + '.total')
        r['total'] = int(total.read_text().strip()) if total.exists() else 0
    lines = []
    if mode == 'time' or not usable:
        for r in usable:
            w = max(1, round(class_weights.get(r.get('phone_class'), 1)))
            lines.append('%d,%s' % (w, r['path']))
    else:
        # Group totals first: each group (run, tester or class) is brought to the largest group's total.
        if mode == 'class':
            groups = {}
            for r in usable:
                groups.setdefault(r.get('phone_class', '?'), {}).setdefault(r['tester'], []).append(r)
            class_totals = {}
            tester_scale = {}
            for c, testers in groups.items():
                totals = {t: sum(x['total'] for x in rs) for t, rs in testers.items()}
                top = max(totals.values()) or 1
                for t, total in totals.items():
                    tester_scale[(c, t)] = 1.0 if total <= 0 else top / total
                class_totals[c] = top * len(testers)
            top_class = max(class_totals.values()) or 1
            for c, testers in sorted(groups.items()):
                cscale = (top_class / class_totals[c] if class_totals[c] > 0 else 1.0) * class_weights.get(c, 1.0)
                for t, rs in sorted(testers.items()):
                    w = max(1, min(1000, round(cscale * tester_scale[(c, t)])))
                    print('class %-5s tester %-34s %3d runs  total %15d  weight %d' %
                          (c, t[-34:], len(rs), sum(x['total'] for x in rs), w))
                    lines += ['%d,%s' % (w, r['path']) for r in rs]
        else:
            key = (lambda r: r['tester']) if mode == 'tester' else (lambda r: r['path'])
            groups = {}
            for r in usable:
                groups.setdefault(key(r), []).append(r)
            totals = {g: sum(r['total'] for r in rs) for g, rs in groups.items()}
            top = max(totals.values()) or 1
            for g, rs in sorted(groups.items()):
                base = 1.0 if totals[g] <= 0 else top / totals[g]
                cls = rs[0].get('phone_class', '?')
                w = max(1, min(1000, round(base * class_weights.get(cls, 1.0))))
                print('group %-40s %-5s %3d runs  total %15d  weight %d' % (g[-40:], cls, len(rs), totals[g], w))
                lines += ['%d,%s' % (w, r['path']) for r in rs]
    pathlib.Path(out).write_text('\n'.join(lines) + '\n', encoding='utf-8')
    print('%d weighted inputs (%s%s) -> %s' % (len(lines), mode,
                                               ', class weights %s' % class_weights if class_weights else '', out))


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
