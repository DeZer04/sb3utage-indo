"""VCDIFF (RFC 3284) as .sb3umod packages carry it: no secondary compression, no application header, no custom
code table, copies from the source segment and the window's own output (no VCD_TARGET), optional per-window
Adler-32 (xdelta3's VCD_ADLER32 bit 4 of the window indicator).

decode(source, patch, size)   the same checks as docs/patcher/patcher-core.js and the app's Vcdiff.java
encode(source, target)        a small pure-Python encoder (greedy LZ77 over source + target, hash chains), the
                              reference of docs/modstudio/js/vcdiff-enc.js; the output decodes with all three
encode_xdelta(src, dst, exe)  xdelta3 -e -9 -S none -A (the spec's reference encoder), when the exe is around
"""
import os
import subprocess
import tempfile
import zlib

NOOP, ADD, RUN, COPY = 0, 1, 2, 3
S_NEAR, S_SAME = 4, 3


def _code_table():
    t = [(RUN, 0, 0, NOOP, 0, 0), (ADD, 0, 0, NOOP, 0, 0)]
    t += [(ADD, s, 0, NOOP, 0, 0) for s in range(1, 18)]
    for m in range(9):
        t.append((COPY, 0, m, NOOP, 0, 0))
        t += [(COPY, s, m, NOOP, 0, 0) for s in range(4, 19)]
    for m in range(6):
        t += [(ADD, a, 0, COPY, c, m) for a in range(1, 5) for c in range(4, 7)]
    for m in range(6, 9):
        t += [(ADD, a, 0, COPY, 4, m) for a in range(1, 5)]
    t += [(COPY, 4, m, ADD, 1, 0) for m in range(9)]
    assert len(t) == 256
    return t


TABLE = _code_table()


class VcdiffError(ValueError):
    pass


def _damaged(what):
    return VcdiffError(f'damaged VCDIFF ({what})')


def decode(source, patch, size):
    source = memoryview(bytes(source))
    patch = bytes(patch)
    p = 0
    n_patch = len(patch)

    def u8():
        nonlocal p
        if p >= n_patch:
            raise _damaged('truncated')
        p += 1
        return patch[p - 1]

    def varint():
        v = 0
        while True:
            c = u8()
            v = (v << 7) | (c & 0x7F)
            if not c & 0x80:
                return v

    if (u8(), u8(), u8(), u8()) != (0xD6, 0xC3, 0xC4, 0):
        raise _damaged('header')
    hdr = u8()
    if hdr & 1:
        raise _damaged('secondary compression')
    if hdr & 2:
        raise _damaged('code table')
    if hdr & 4:
        p += varint()
    out = bytearray(size)
    written = 0
    while p < n_patch:
        wi = u8()
        if wi & 2:
            raise _damaged('VCD_TARGET')
        src_len = src_pos = 0
        if wi & 1:
            src_len = varint()
            src_pos = varint()
            if src_pos + src_len > len(source):
                raise _damaged('source window')
        varint()
        tgt_len = varint()
        if u8() != 0:
            raise _damaged('compressed sections')
        data_len, inst_len, addr_len = varint(), varint(), varint()
        csum = None
        if wi & 4:
            csum = (u8() << 24) | (u8() << 16) | (u8() << 8) | u8()
        dp = p
        ip = dp + data_len
        ap = ip + inst_len
        inst_end = ap
        end = ap + addr_len
        if end > n_patch or written + tgt_len > size:
            raise _damaged('window size')
        near = [0] * S_NEAR
        same = [0] * (S_SAME * 256)
        base = written
        slot = 0
        t = 0
        while ip < inst_end:
            e = TABLE[patch[ip]]
            ip += 1
            for half in (0, 3):
                typ, n, mode = e[half], e[half + 1], e[half + 2]
                if typ == NOOP:
                    continue
                if n == 0:
                    v = 0
                    while True:
                        c = patch[ip]
                        ip += 1
                        v = (v << 7) | (c & 0x7F)
                        if not c & 0x80:
                            break
                    n = v
                if t + n > tgt_len:
                    raise _damaged('instruction size')
                if typ == ADD:
                    out[base + t:base + t + n] = patch[dp:dp + n]
                    dp += n
                    t += n
                elif typ == RUN:
                    out[base + t:base + t + n] = bytes([patch[dp]]) * n
                    dp += 1
                    t += n
                else:
                    here = src_len + t
                    if mode < 2 + S_NEAR:
                        v = 0
                        while True:
                            c = patch[ap]
                            ap += 1
                            v = (v << 7) | (c & 0x7F)
                            if not c & 0x80:
                                break
                        a = v if mode == 0 else here - v if mode == 1 else near[mode - 2] + v
                    else:
                        a = same[(mode - 2 - S_NEAR) * 256 + patch[ap]]
                        ap += 1
                    near[slot] = a
                    slot = (slot + 1) % S_NEAR
                    same[a % (S_SAME * 256)] = a
                    if a < 0 or a >= here:
                        raise _damaged('copy address')
                    if a < src_len:
                        k = min(n, src_len - a)
                        out[base + t:base + t + k] = source[src_pos + a:src_pos + a + k]
                        t += k
                        n -= k
                        a = src_len
                    frm = base + a - src_len
                    if n:
                        dst = base + t
                        if frm + n <= dst:
                            out[dst:dst + n] = out[frm:frm + n]
                        else:                       # overlapping: repeats the last (dst - frm) bytes
                            for k in range(n):
                                out[dst + k] = out[frm + k]
                    t += n
        if t != tgt_len or dp != inst_end - inst_len or ap != end:
            raise _damaged('window end')
        if csum is not None and zlib.adler32(bytes(out[base:base + tgt_len])) != csum:
            raise _damaged('window checksum')
        written += tgt_len
        p = end
    if written != size:
        raise _damaged('size')
    return bytes(out)


def own_bytes(patch):
    """How many bytes of the result the difference writes itself (its data sections); the rest comes from the source."""
    patch = bytes(patch)
    p, n = 5, 0

    def varint():
        nonlocal p
        v = 0
        while True:
            c = patch[p]
            p += 1
            v = (v << 7) | (c & 0x7F)
            if not c & 0x80:
                return v
    try:
        if patch[4] & 4:
            skip = varint()
            p += skip
        while p < len(patch):
            wi = patch[p]
            p += 1
            if wi & 1:
                varint()
                varint()
            size = varint()
            end = p + size
            varint()
            p += 1
            n += varint()
            p = end
    except IndexError:
        raise _damaged('truncated') from None
    return n


# ---------------------------------------------------------------------------------------------------- encoder
def _varint(v):
    b = [v & 0x7F]
    v >>= 7
    while v:
        b.append(0x80 | (v & 0x7F))
        v >>= 7
    return bytes(reversed(b))


def _varint_len(v):
    n = 1
    while v >= 0x80:
        v >>= 7
        n += 1
    return n


WINDOW = 1 << 22          # target bytes per window (4 MiB)
MIN_MATCH = 4
HASH_BITS = 16


def _hash4(b, i):
    return ((b[i] << 24 | b[i + 1] << 16 | b[i + 2] << 8 | b[i + 3]) * 2654435761 >> (32 - HASH_BITS)) & ((1 << HASH_BITS) - 1)


def encode(source, target, chain=16, checksum=True):
    """VCDIFF of `target` against `source` (whole source as the source segment of every window). Greedy LZ77 with
    one step of lazy matching over the address space source + target-so-far, as RFC 3284 defines it."""
    source = bytes(source)
    target = bytes(target)
    out = bytearray(b'\xd6\xc3\xc4\x00\x00')
    if not target:
        return bytes(out)
    for w0 in range(0, len(target), WINDOW):
        out += _window(source, target[w0:w0 + WINDOW], chain, checksum)
    return bytes(out)


def _window(source, tgt, chain, checksum):
    S = len(source)
    buf = source + tgt                    # VCDIFF addresses: [0, S) source, [S, S + here) this window's output
    n = len(buf)
    head = [-1] * (1 << HASH_BITS)
    prev = [-1] * n

    def insert(i):
        if i + MIN_MATCH <= n:
            h = _hash4(buf, i)
            prev[i] = head[h]
            head[h] = i

    for i in range(S):
        insert(i)

    def longest(pos):
        """(length, address) of the best earlier match at pos (target position, absolute in buf)."""
        best_len, best_addr = 0, 0
        if pos + MIN_MATCH > n:
            return 0, 0
        cand = head[_hash4(buf, pos)]
        limit = n - pos
        tries = chain
        while cand >= 0 and tries:
            tries -= 1
            if buf[cand:cand + MIN_MATCH] == buf[pos:pos + MIN_MATCH]:
                # extend (overlap allowed: cand < pos)
                # a copy never crosses from the source segment into the target (xdelta3: "size too large")
                lim = min(limit, S - cand) if cand < S else limit
                k = MIN_MATCH
                while k < lim and buf[cand + k] == buf[pos + k]:
                    k += 1
                if k > best_len:
                    best_len, best_addr = k, cand
                    if k >= 258 or k == lim:
                        break
            cand = prev[cand]
        return best_len, best_addr

    data = bytearray()
    inst = bytearray()
    addr = bytearray()
    pending = bytearray()

    def flush_add():
        if not pending:
            return
        k = len(pending)
        if k <= 17:
            inst.append(1 + k)
        else:
            inst.append(1)
            inst.extend(_varint(k))
        data.extend(pending)
        pending.clear()

    def emit_copy(length, a, here):
        flush_add()
        d_self, d_here = a, here - a
        mode, v = (0, d_self) if _varint_len(d_self) <= _varint_len(d_here) else (1, d_here)
        if 4 <= length <= 18:
            inst.append(19 + mode * 16 + (length - 3))
        else:
            inst.append(19 + mode * 16)
            inst.extend(_varint(length))
        addr.extend(_varint(v))

    def worth(length, a, here):
        cost = 1 + min(_varint_len(a), _varint_len(here - a)) + (0 if length <= 18 else _varint_len(length))
        return length >= MIN_MATCH and length > cost

    pos = S
    while pos < n:
        length, a = longest(pos)
        if worth(length, a, pos):
            # one step lazy: a longer match one byte later wins
            if pos + 1 < n:
                l2, a2 = longest(pos + 1)
                if l2 > length + 1 and worth(l2, a2, pos + 1):
                    insert(pos)
                    pending.append(buf[pos])
                    pos += 1
                    length, a = l2, a2
            emit_copy(length, a, pos)
            for i in range(pos, pos + length):
                insert(i)
            pos += length
        else:
            insert(pos)
            pending.append(buf[pos])
            pos += 1
    flush_add()
    tlen = len(tgt)
    body = bytearray(_varint(tlen))
    body.append(0)
    body += _varint(len(data)) + _varint(len(inst)) + _varint(len(addr))
    if checksum:
        body += zlib.adler32(tgt).to_bytes(4, 'big')
    body += data + inst + addr
    cs = 4 if checksum else 0
    head_bytes = bytes([1 | cs]) + _varint(S) + _varint(0) if S else bytes([cs])
    return head_bytes + _varint(len(body)) + bytes(body)


def encode_xdelta(source, target, exe):
    """xdelta3 -e -9 -S none -A -s source (the spec's reference encoder)."""
    with tempfile.TemporaryDirectory(prefix='sb3umod_') as tmp:
        a, b, c = (os.path.join(tmp, x) for x in ('src.bin', 'dst.bin', 'out.vcdiff'))
        with open(a, 'wb') as f:
            f.write(source)
        with open(b, 'wb') as f:
            f.write(target)
        subprocess.run([exe, '-e', '-9', '-S', 'none', '-A', '-f', '-s', a, b, c], check=True,
                       stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)
        with open(c, 'rb') as f:
            return f.read()
