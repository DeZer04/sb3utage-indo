#!/usr/bin/env python
"""Does the translated text still give the native functions what they read?

    lr_check.py <runtime/src> <base_translation_sources.bin> [--all] [--logged-too]

A full translate (tools/u-translate.ps1) leaves out what a called function doesn't read: `ctx->lr = 0x...` before the call when the
callee doesn't read the return address, and a small function's body is written into its callers. `-ShardsOnly` keeps the old text, so
a function that became native, or that began to read ctx->lr, after the last full translate gets an old return address, or isn't
called at all. Either is silent.

Listed: every call of a PPC_NATIVE_OVERRIDE* that reaches a read of ->lr (in its own body or by name through the functions it calls)
with no `ctx->lr = 0x...` before it, and every copy of a native function's original body in a caller. Exit code 1 if there is one: a
full translate is needed. A function that jumps on into such a one (a tail call) hands on what it was given, so its
callers are checked too. Reads that only save and restore LR don't count, nor do those of a log line or a note (--logged-too: they do).
--all lists the native functions that read LR, with the number of their calls."""
import bisect, os, re, struct, sys

# These read LR for a log line or a note only (their callers never act on it).
NOTES = {'NoteHostAccess', 'LogDlWalkOnce', 'SaveStateNoteWait', 'BasaraHud_Begin'}
SKIP = {'if', 'for', 'while', 'switch', 'return', 'sizeof', 'catch', 'defined', 'static_cast', 'reinterpret_cast', 'const_cast'}

def blank(text):
    """Comments and strings as spaces (same length, line ends kept)."""
    def f(m):
        s = m[0]
        return re.sub(r'[^\n]', ' ', s)
    return re.sub(r'//[^\n]*|/\*.*?\*/|"(?:\\.|[^"\\\n])*"|\'(?:\\.|[^\'\\\n])\'', f, text, flags=re.S)

def close(t, i, a='{', b='}'):
    n = 0
    for m in re.compile('[' + re.escape(a + b) + ']').finditer(t, i):
        n += 1 if m[0] == a else -1
        if n == 0: return m.start()
    return len(t)

def read_sources(root):
    funcs, natives = {}, []   # name -> [(file, body)], [(address, name, file)]
    for folder, _, names in os.walk(root):
        for n in names:
            if not n.endswith(('.cpp', '.inc', '.h', '.hpp')): continue
            path = os.path.join(folder, n); raw = open(path, encoding='utf-8', errors='replace').read(); t = blank(raw)
            rel = os.path.relpath(path, root).replace('\\', '/')
            for m in re.finditer(r'^[ \t]*PPC_NATIVE_OVERRIDE\w*\(\s*([0-9A-Fa-f]{8})\s*,\s*(\w+)', t, re.M): natives.append((int(m[1], 16), m[2], rel))
            for m in re.finditer(r'\bREGISTER_NATIVE_FUNCTION\(\s*0x([0-9A-Fa-f]{8})u?\s*,\s*(\w+)', t): natives.append((int(m[1], 16), m[2], rel))
            for m in re.finditer(r'\b(\w+)\s*\(', t):
                if m[1] in SKIP: continue
                e = close(t, m.end() - 1, '(', ')')
                k = re.compile(r'\)\s*(?:const\s*)?(?:noexcept\s*)?(?:->\s*[\w:<>*& ]+)?\{').match(t, e)
                if not k: continue
                before = t[t.rfind('\n', 0, m.start()) + 1:m.start()]
                if not re.search(r'[\w>*&]\s*$', before) or re.search(r'\b(?:return|else)\s*$|[=(,]\s*$', before): continue
                o = k.end() - 1; funcs.setdefault(m[1], []).append((rel, t[o:close(t, o) + 1]))
    return funcs, natives

def without(b, call):
    """The body without these calls and their arguments."""
    out = []; i = 0
    for m in re.finditer(call, b):
        if m.start() < i: continue
        out.append(b[i:m.start()]); i = close(b, m.end() - 1, '(', ')') + 1
    return ''.join(out) + b[i:]

def own_reads(b):
    """The reads of ->lr that aren't only saving it."""
    n = 0
    for m in re.finditer(r'->\s*lr\b(?!\s*=[^=])', b):
        v = re.search(r'\b(\w+)\s*=\s*(?:static_cast<\w+>\()?\s*\w+$', b[:m.start()])
        if v is None: n += 1; continue
        rest = b[m.end():]
        uses = len(re.findall(r'(?<!->)(?<!-> )\b' + v[1] + r'\b', rest)); back = len(re.findall(r'->\s*lr\s*=\s*' + v[1] + r'\b', rest))
        n += uses > back
    return n

def reach(funcs, natives, logged):
    """Native functions that reach a read of LR: name -> the function that reads it."""
    calls = {}; why = {}
    for n, defs in funcs.items():
        for f, b in defs:
            if not logged:
                if n in NOTES: continue
                b = without(b, r'\b(?:RT_LOG\w*|f?printf|' + '|'.join(NOTES) + r')\s*\(')
            if own_reads(b): why[(n, f)] = n
            calls[(n, f)] = set(re.findall(r'\b(\w+)\s*\(', b)) - SKIP - {n}
    def of(name, f):
        d = [x for x, _ in funcs.get(name, ())]
        if f in d: return [(name, f)]
        inc = [x for x in d if x.endswith(('.inc', '.h', '.hpp')) or f.endswith('.inc')]
        return [(name, x) for x in (inc or d)]
    again = True
    while again:
        again = False
        for k, cs in calls.items():
            if k in why: continue
            for c in cs:
                hit = next((why[x] for x in of(c, k[1]) if x in why), None)
                if hit: why[k] = hit; again = True; break
    out = {}
    for a, n, f in natives:
        for x in of(n, f):
            if x in why: out[a] = (n, f, why[x])
    return out

def compared(root):
    """Return addresses the runtime compares ->lr (or a variable called lr) with: address -> [file:line]."""
    out = {}; named = {}; texts = []
    for folder, _, names in os.walk(root):
        for n in names:
            if n.endswith(('.cpp', '.inc', '.h')):
                t = blank(open(os.path.join(folder, n), encoding='utf-8', errors='replace').read()); texts.append((n, t))
                for m in re.finditer(r'\b(k\w+)\s*(?:\[\w*\])?\s*=\s*(\{[^{};]*\}|0x8[0-9A-Fa-f]{7}u?)\s*;', t):
                    v = [int(x, 16) for x in re.findall(r'\b0x(8[0-9A-Fa-f]{7})u?\b', m[2])]
                    if v: named.setdefault((n, m[1]), v)
    lr = r'(?:->\s*lr|\blr)\b'
    for n, t in texts:
        for i, s in enumerate(t.split('\n'), 1):
            if not re.search(lr, s): continue
            found = re.findall(lr + r'\s*\)?\s*[!=]=\s*(\w+)', s) + re.findall(r'\b(\w+)\s*[!=]=\s*(?:static_cast<\w+>\()?(?:\w+\s*->\s*)?lr\b', s)
            found += re.findall(r'\b(k\w+)\b', s) if 'std::find' in s else []
            for w in found:
                k = re.fullmatch(r'0x(8[0-9A-Fa-f]{7})u?', w)
                for a in [int(k[1], 16)] if k else named.get((n, w), []): out.setdefault(a, []).append(f'{n}:{i}')
    return out

def records(path):
    with open(path, 'rb') as h:
        assert h.read(8) == b'MKWSRC01', 'not a translation bundle'
        _, count = struct.unpack('<II', h.read(8))
        for _ in range(count):
            address, n = struct.unpack('<II', h.read(8)); h.read(n); size, = struct.unpack('<I', h.read(4)); h.read(32)
            yield address, h.read(size).decode('utf-8', 'replace')

def main():
    args = [a for a in sys.argv[1:] if not a.startswith('--')]
    if len(args) != 2: sys.exit(__doc__)
    funcs, natives = read_sources(args[0]); lr = reach(funcs, natives, '--logged-too' in sys.argv)
    native = {a: (n, f) for a, n, f in natives}
    want = re.compile(r'\b(?:InvokeDirectCpu|KnownTranslatedCpuCall)<0x([0-9A-F]{8})u|\bfunc_([0-9A-F]{8})(?:_\w+)?\(|// inline leaf 0x([0-9A-F]{8})')
    asked = compared(args[0]); given = set()
    calls, inlined, functions = [], {}, 0   # calls: (caller, called, has the address, is a tail call)
    for address, text in records(args[1]):
        given |= {int(x, 16) for x in re.findall(r'ctx->lr = 0x(8[0-9A-Fa-f]{7})u', text)} & asked.keys()
        functions += 1; lines = text.splitlines(); own = f'func_{address:08X}'
        for i, line in enumerate(lines):
            m = want.search(line)
            if not m: continue
            to = int(m[1] or m[2] or m[3], 16)
            if m[3]:
                if to in native: inlined.setdefault(to, set()).add(address)
                continue
            if m[2] and (to == address or re.match(r'\s*(?:extern|static|inline|\w+\s+func_)', line)): continue   # a definition or declaration
            ok = False
            for j in range(i - 1, max(-1, i - 90), -1):
                if re.match(r'\s*ctx->lr = (?:0x8|\d)', lines[j]): ok = True; break
                if want.search(lines[j]) or re.match(r'\s*\w+:\s*;?\s*$', lines[j]) or re.search(r'\bfunc_|Invoke\w+[<(]', lines[j]): break
            tail = False
            for j in range(i + 1, len(lines)):
                if re.match(r'\s*return;', lines[j]): tail = True; break
                if not re.match(r'\s*(?:ctx->(?!lr)[\w.\[\]]+ = \w+;|\w+ = ctx->(?!lr)[\w.\[\]]+;|)\s*$', lines[j]): break
            calls.append((address, to, ok, tail and not ok))
    # A tail call (`b`, not `bl`) hands on the address its own caller was given: then that caller has to give one.
    by = {}
    for c in calls: by.setdefault(c[1], []).append(c)
    todo = list(lr)
    while todo:
        a = todo.pop()
        for caller, _, ok, tail in by.get(a, ()):
            if tail and caller not in lr: lr[caller] = (f'func_{caller:08X}', 'translated, jumps on', lr[a][0]); todo.append(caller)
    good, bad = {}, {}
    for a in lr:
        for caller, _, ok, tail in by.get(a, ()):
            if not tail: (good if ok else bad).setdefault(a, []).append(caller)
    print(f'{functions} translated functions, {len(native)} native ones, {sum(a in native for a in lr)} of them act on LR, {len(lr) - sum(a in native for a in lr)} translated ones jump on into them')
    if '--all' in sys.argv:
        for a in sorted(lr): print(f'  {a:08X} {lr[a][0]} ({lr[a][1]}; read in {lr[a][2]}): {len(good.get(a, []))} calls with the address, {len(bad.get(a, []))} without')
    note = sorted(a for a in bad if a not in native)
    for a in sorted(a for a in bad if a in native):
        print(f'OLD ADDRESS: {a:08X} {lr[a][0]} ({lr[a][1]}; read in {lr[a][2]}): {len(bad[a])} of {len(bad[a]) + len(good.get(a, []))} calls, in ' + ' '.join(f'{x:08X}' for x in sorted(set(bad[a]))[:40]))
    for a in sorted(inlined):
        print(f'NOT CALLED: {a:08X} {native[a][0]} ({native[a][1]}): its original body is written into ' + ' '.join(f'{x:08X}' for x in sorted(inlined[a])[:40]))
    never = sorted(asked.keys() - given)
    for a in never: print(f'NEVER GIVEN: {a:08X}, compared in ' + ' '.join(asked[a][:6]) + ': no call in the text stores it')
    print(f'{len(asked)} return addresses are compared, {len(asked) - len(never)} of them are given by the text')
    if note:
        print('Note, no fault of an old text: these translated functions jump on into a native function that reads LR, and a full translate gives their')
        print('callers no address either. The native function sees an older one there, so it may only ask for addresses of direct calls (checked above):')
        for a in note: print(f'  {a:08X} -> {lr[a][2]}: {len(bad[a])} calls')
    fault = any(a in native for a in bad) or bool(inlined) or bool(never)
    print('a full translate is needed' if fault else 'ok: every call of these native functions gives the return address, none is bypassed')
    return fault
if __name__ == '__main__': sys.exit(main())
