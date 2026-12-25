#!/usr/bin/env python3
"""Compares two replay-hashes.txt files (runtime netplay_replay.cpp: a recorded co-op session played again on two
devices, the XXH3 of every 1 MiB of MEM1 and MEM2 every 60 frames). Names the first frame whose memory differs and
which megabytes differ there, and how long they stay different (a buffer that differs and comes back is not the
same as a game that went another way).

  python -I tools/replay_compare.py pc/replay-hashes.txt poco/replay-hashes.txt

Exit code 0: identical over every frame both have; 1: a difference; 2: nothing to compare.
"""
import sys

MEM1_CHUNKS = 24  # 24 MiB at 0x80000000, then 64 MiB at 0x90000000
CHUNKS = 24 + 64  # one more: the own records of an extra character and the general he is built on, while they play together


def chunk_name(i):
    if i >= CHUNKS:
        return "the pair's own records"
    if i < MEM1_CHUNKS:
        base = 0x80000000 + (i << 20)
        return 'MEM1 %08X-%08X' % (base, base + (1 << 20) - 1)
    base = 0x90000000 + ((i - MEM1_CHUNKS) << 20)
    return 'MEM2 %08X-%08X' % (base, base + (1 << 20) - 1)


def load(path):
    header, rows = [], {}
    with open(path, encoding='utf-8', errors='replace') as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            if line.startswith('#'):
                header.append(line)
                continue
            parts = line.split()
            try:
                rows[int(parts[0])] = (parts[1], parts[2:])
            except (ValueError, IndexError):
                continue
    return header, rows


def main():
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    ha, a = load(sys.argv[1])
    hb, b = load(sys.argv[2])
    for name, h in (('A', ha), ('B', hb)):
        for line in h:
            print('%s %s' % (name, line))
    frames = sorted(set(a) & set(b))
    if not frames:
        print('no frame in both files')
        return 2
    differing = [f for f in frames if a[f][0] != b[f][0]]
    print('frames in both: %d (%u..%u, A has %d, B has %d)' % (len(frames), frames[0], frames[-1], len(a), len(b)))
    if not differing:
        print('IDENTICAL: every 1 MiB of MEM1 and MEM2 the same at all %d frames' % len(frames))
        return 0
    first = differing[0]
    print('FIRST DIFFERENCE at frame %u (%.1f s of game), %d of %d frames differ, last at %u' %
          (first, first / 60.0, len(differing), len(frames), differing[-1]))
    ca, cb = a[first][1], b[first][1]
    regions = [i for i in range(min(len(ca), len(cb))) if ca[i] != cb[i]]
    print('megabytes that differ at frame %u (%d):' % (first, len(regions)))
    for i in regions:
        # How long this megabyte stays different from here on.
        run = 0
        for f in frames[frames.index(first):]:
            if i < len(a[f][1]) and i < len(b[f][1]) and a[f][1][i] != b[f][1][i]:
                run += 1
            else:
                break
        print('  %-24s different for %d sample(s) from there' % (chunk_name(i), run))
    # Every megabyte that differs at any frame, with its first frame.
    firsts = {}
    for f in differing:
        for i in range(min(len(a[f][1]), len(b[f][1]))):
            if a[f][1][i] != b[f][1][i] and i not in firsts:
                firsts[i] = f
    print('all megabytes that ever differ (%d):' % len(firsts))
    for i in sorted(firsts, key=lambda k: firsts[k]):
        print('  %-24s first at frame %u' % (chunk_name(i), firsts[i]))
    tail = [f for f in frames if f > differing[-1]]
    if tail:
        print('identical again from frame %u to the end (%d samples)' % (tail[0], len(tail)))
    return 1


if __name__ == '__main__':
    sys.exit(main())
