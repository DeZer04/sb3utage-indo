#!/usr/bin/env python3
"""The words of a character's move file (moveset.toml) that this program reads, collected from its own source.

  roster_words.py            writes app/src/main/assets/roster_words.txt and runtime/src/hle/roster_words.inc anew
  roster_words.py --check    makes both in memory and compares them with those in the tree (exit code 1: older than the source)
  roster_words.py --list     prints the words; --open also names the reads the tool could not place
  roster_words.py --file M.toml [..]   which words of these move files this program does not know (exit code 1: at least one)

One list for the app (it says "made for a newer SB3Utage"), for the program (it logs each unknown word once) and for the
package tools (the oldest app a package needs). To be run after every change of what ParseMoveset reads.

Format: UTF-8, sorted, one entry a line, "#" = comment, what follows a TAB is a note ("since 1.1.0").
  word         at the top level
  table/word   below a table, an array of tables or an inline table of that name; only the nearest named parent counts
  table/*      the names below it are the author's own; words below such a name count as below the table
  *_item       every known word may have this ending

How it reads the source: every variable of the parser is followed to the table it stands for (`const auto& x = y.at("t")`,
`for (const auto& x : y.at("t").as_array())`, the argument of a helper such as ParseShell). A read it cannot follow is named with
--open, and the check fails; then one comment in the source helps:   // roster-words: table/word, other/*
Words only the package tools read (notes, sources) stand in EXTRA below, the versions in tools/roster_words_since.txt.
"""
import os, re, sys

sys.dont_write_bytecode = True
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
HLE = os.path.join(ROOT, 'runtime', 'src', 'hle')
ASSET = os.path.join(ROOT, 'app', 'src', 'main', 'assets', 'roster_words.txt')
INC = os.path.join(HLE, 'roster_words.inc')
SINCE = os.path.join(ROOT, 'tools', 'roster_words_since.txt')
# read by the package tools only; the program passes over them on purpose
EXTRA = ['format', 'note', 'notes', 'source', 'sources']
# "<word>_item" beside any word: its value while he wears his own item (utage_roster_item.inc, ItemValues)
ENDING = '_item'
STR = r'"([A-Za-z0-9_]+)"'


def strip(t):
    """Comments out (strings stay), but the tool's own notes are kept as they are."""
    keep = re.compile(r'//\s*roster-words:[^\n]*')
    out, i = [], 0
    for m in re.finditer(r'"(?:\\.|[^"\\\n])*"|\'(?:\\.|[^\'\\\n])*\'|//[^\n]*|/\*.*?\*/', t, re.S):
        out.append(t[i:m.start()])
        s = m.group()
        out.append(s if s[0] in '"\'' or keep.match(s) else '\n' * s.count('\n'))
        i = m.end()
    return ''.join(out) + t[i:]


def close(t, i, a='(', b=')'):
    """Index behind the bracket that closes the one at i."""
    d, k = 0, i
    while k < len(t):
        c = t[k]
        if c == '"':
            k += 1
            while t[k] != '"':
                k += 2 if t[k] == '\\' else 1
        elif c == a:
            d += 1
        elif c == b:
            d -= 1
            if d == 0:
                return k + 1
        k += 1
    return len(t)


def split(s):
    """The arguments of a call."""
    out, d, k, i = [], 0, 0, 0
    while i < len(s):
        c = s[i]
        if c == '"':
            i += 1
            while s[i] != '"':
                i += 2 if s[i] == '\\' else 1
        elif c in '([{':
            d += 1
        elif c in ')]}':
            d -= 1
        elif c == ',' and d == 0:
            out.append(s[k:i].strip())
            k = i + 1
        i += 1
    out.append(s[k:].strip())
    return out


def choice(e):
    """The two values of `c ? x : y`, None: no such expression."""
    d, q = 0, -1
    for i, c in enumerate(e):
        if c in '([{':
            d += 1
        elif c in ')]}':
            d -= 1
        elif d == 0 and c == '?' and q < 0:
            q = i
        elif d == 0 and c == ':' and q >= 0 and e[i - 1] != ':' and e[i + 1:i + 2] != ':':
            return e[q + 1:i], e[i + 1:]
    return None


class Source:
    def __init__(self):
        self.words, self.open, self.calls, self.bodies = set(), [], {}, {}
        self.files = {}
        for n in sorted(os.listdir(HLE)):
            if n.endswith(('.cpp', '.inc', '.h')) and n != 'roster_words.inc':
                with open(os.path.join(HLE, n), encoding='utf-8') as f:
                    t = f.read()
                if 'toml::value' in t or 'roster-words:' in t:
                    self.files[n] = strip(t)

    def functions(self):
        """name -> (file, parameter names of a toml value with their place, all parameter names, body)"""
        for n, t in self.files.items():
            for m in re.finditer(r'(?m)^(?:static |inline )?[A-Za-z_][\w:<>, *&]*?\b(\w+)\(([^;{}]*?const toml::value& \w+[^;{}]*?)\)\s*\{', t):
                e = close(t, t.index('{', m.end() - 1), '{', '}')
                args = split(m.group(2))
                par = [(i, a.split()[-1].split('=')[0]) for i, a in enumerate(args) if 'const toml::value&' in a]
                par = [(i, re.search(r'const toml::value& (\w+)', args[i]).group(1)) for i, _ in par]
                keys = [i for i, a in enumerate(args) if re.match(r'(?:const char\*|const std::string&|std::string_view) \w+', a)]
                self.bodies[m.group(1)] = (n, par, keys, t[m.end() - 1:e], [re.sub(r'\s*=.*', '', a).split()[-1].lstrip('*&') for a in args])

    def run(self):
        self.functions()
        todo, seen = [], set()
        if 'ParseMoveset' in self.bodies:                       # (1.0.9 had it all in LoadMoveset, found below)
            todo.append(('ParseMoveset', {self.bodies['ParseMoveset'][1][0][1]: frozenset([''])}, {}))
        # other places that read a move file themselves: `const toml::value doc = toml::parse(..)` in a function that names moveset.toml
        for n, t in self.files.items():
            for m in re.finditer(r'(?m)^[A-Za-z_][^\n;=]*\)\s*\{', t):
                body = t[m.end() - 1:close(t, m.end() - 1, '{', '}')]
                if 'toml::parse(' in body and '/moveset.toml"' in body and 'ParseMoveset(' not in body:
                    name = '%s:%d' % (n, t.count('\n', 0, m.start()) + 1)
                    self.bodies[name] = (n, [(0, 'doc')], [], body, ['doc'])
                    todo.append((name, {'doc': frozenset([''])}, {}))
        while todo:
            f, tables, strings = todo.pop()
            k = (f, tuple(sorted((a, tuple(sorted(b))) for a, b in tables.items())), tuple(sorted((a, tuple(b)) for a, b in strings.items())))
            if k in seen:
                continue
            seen.add(k)
            todo += self.walk(f, dict(tables), dict(strings))
        for n, t in self.files.items():
            for m in re.finditer(r'roster-words:([^\n]*)', t):
                self.words |= {w.strip() for w in m.group(1).split(',') if w.strip()}

    def walk(self, f, tables, strings):
        """Reads one body in its order; blocks have scopes. Gives the calls of other helpers with a table as argument."""
        body, out = self.bodies[f][3], []
        scope = [(dict(tables), dict(strings), set())]
        T, S, F = scope[-1]                                     # variable -> table, variable -> strings, names of the author's own below
        lam = {}
        i, n = 0, len(body)

        def table(e):
            """The table an expression stands for; None: not one of ours."""
            e = e.strip()
            q = choice(e)
            if q:                                               # c ? x : y
                a, b = table(q[0]), table(q[1])
                return (a or frozenset()) | (b or frozenset()) if a is not None or b is not None else None
            e = re.sub(r'\.as_(?:array|table)\(\)', '', e)
            m = re.match(r'^(\w+)((?:\.at\(' + STR + r'\)|\[\w+\]|\.at\(\w+\)|\.(?:front|back)\(\)|\.second)*)$', e)
            if not m or m.group(1) not in T:
                return None
            r = T[m.group(1)]
            for a, v in re.findall(r'\.at\((?:' + STR + r'|([a-z]\w*))\)', m.group(2)):
                if a:
                    r = frozenset([a])
                elif S.get(v):                                  # y.at(name), name one of several words
                    r = frozenset(S[v])
            return r

        def strs(e):
            e = e.strip()
            m = re.fullmatch(STR, e)
            if m:
                return [m.group(1)]
            q = re.fullmatch(r'(\w+)\s*\?\s*' + STR + r'\s*:\s*' + STR, e) or re.fullmatch(r'(.+?)\?\s*' + STR + r'\s*:\s*' + STR, e)
            if q:
                return [q.group(2), q.group(3)]
            return S.get(e)

        def word(r, w, at):
            if r is None:
                return
            if w is None:
                self.open.append('%s: %s' % (f, ' '.join(body[max(0, at - 30):at + 70].split())))
                return
            for q in r:
                for x in w:
                    self.words.add('%s/%s' % (q, x) if q else x)

        pat = re.compile(
            r'(?P<open>\{)|(?P<close>\})'
            r'|for \(const auto& (?P<lv>\w+) : (?P<le>[^;{]*?)\)\s*(?=[\{\w])'
            r'|for \((?:const )?auto& \[(?P<mk>\w+), (?P<mv>\w+)\] : (?P<me>[^;{]*?)\)\s*(?=[\{\w])'
            r'|for \(const auto& \[(?P<pk>\w+), \w+\] : (?P<pp>\{)'
            r'|for \((?:const char\*(?: const)?|const auto\*?|const std::string&) (?P<sv>\w+) : \{(?P<ss>[^{}]*)\}\)'
            r'|(?:(?:const )?auto&?|const toml::value&?) (?P<v>\w+) = (?P<e>[^;{]*);'
            r'|(?:const char\*|const std::string|const auto\*) (?P<cv>\w+) = (?P<ce>[^;{]*"[^;{]*);'
            r'|(?:const )?auto (?P<ln>\w+) = \[[^\]]*\]\((?P<la>[^)]*)\)'
            r'|(?P<call>\b[A-Za-z_][\w:]*(?:<[^()<>]*(?:<[^()<>]*>)?>)?)\('
            r'|(?P<recv>\b\w+(?:\.at\("\w+"\)|\[\w+\])*)\.(?P<how>contains|at|count)\(')
        while i < n:
            m = pat.search(body, i)
            if not m:
                break
            i = m.end()
            if m.group('open'):
                scope.append((dict(T), dict(S), set(F)))
                T, S, F = scope[-1]
                continue
            if m.group('close'):
                if len(scope) > 1:
                    scope.pop()
                    T, S, F = scope[-1]
                continue
            if m.group('lv'):
                r = table(m.group('le'))
                self.reads(m.group('le'), table, strs, word, m.start())
                if r is not None:
                    T[m.group('lv')] = r
                else:
                    T.pop(m.group('lv'), None)
                continue
            if m.group('mk'):
                r = table(m.group('me'))
                self.reads(m.group('me'), table, strs, word, m.start())
                if r is not None:
                    for q in r:
                        self.words.add('%s/*' % q if q else '*')
                    T[m.group('mv')] = r
                    S[m.group('mk')] = []
                continue
            if m.group('pk'):                                   # for (const auto& [key, x] : {pair{"a", ..}, {"b", ..}})
                e = close(body, m.start('pp'), '{', '}')
                S[m.group('pk')] = re.findall(r'\{\s*' + STR, body[m.start('pp'):e])
                i = e
                continue
            if m.group('sv'):
                S[m.group('sv')] = re.findall(STR, m.group('ss'))
                continue
            if m.group('v'):
                r = table(m.group('e'))
                if r is None:
                    q = re.match(r'^(.+?)\?\s*(\w+)\.at\(' + STR + r'\)\s*:\s*(\w+)$', m.group('e').strip())
                    if q and q.group(2) in T:                   # x = t.contains("a") ? t.at("a") : t
                        r = frozenset([q.group(3)]) | T.get(q.group(4), frozenset())
                if r is not None:
                    T[m.group('v')] = r
                i = m.start('e')
                continue
            if m.group('cv'):
                w = re.findall(STR, m.group('ce'))
                S[m.group('cv')] = w
                i = m.start('ce')
                continue
            if m.group('ln'):
                a = split(m.group('la'))
                p = [(k, re.search(r'(\w+)$', x).group(1)) for k, x in enumerate(a) if 'toml::value&' in x or re.match(r'const auto& \w+$', x)]
                q = [(k, re.search(r'(\w+)$', x).group(1)) for k, x in enumerate(a) if 'const char*' in x]
                b = body.find('{', i)
                e = close(body, b, '{', '}')
                if p or q:
                    name = '%s::%s' % (f, m.group('ln'))
                    self.bodies[name] = (self.bodies[f][0], p, [k for k, _ in q], body[b:e], [(re.findall(r'\w+', re.sub(r'\[\d*\]$', '', x)) or [''])[-1] for x in a])
                    lam[m.group('ln')] = (name, dict(T), dict(S))
                    i = e
                continue
            if m.group('call'):
                c = m.group('call').split('<')[0].split('::')[-1]
                e = close(body, m.end() - 1)
                args = split(body[m.end():e - 1])
                if c in ('find', 'find_or') and 'toml::' in m.group('call') and len(args) > 1:
                    word(table(args[0]), strs(args[1]), m.start())
                    continue
                name, t0, s0 = lam.get(c, (c, {}, {}))
                if name in self.bodies:
                    _, par, keys, _, names = self.bodies[name]
                    t1, s1, any_ = dict(t0), dict(s0), False
                    for k, p in par:
                        r = table(args[k]) if k < len(args) else None
                        if r is not None:
                            t1[p] = r
                            any_ = True
                        else:
                            t1.pop(p, None)
                    for k in keys:
                        w = strs(args[k]) if k < len(args) else None
                        if w is None:
                            s1.pop(names[k], None)
                        else:
                            s1[names[k]] = w
                    if any_ or (c in lam and keys):
                        out.append((name, t1, s1))
                continue
            if m.group('recv'):
                e = close(body, m.end() - 1)
                a = split(body[m.end():e - 1])
                r = table(m.group('recv'))
                if r is not None and a and a[0] and not re.fullmatch(r'\d+|[a-z]\w*(?:\s*[-+]\s*\d+)?', a[0]):
                    word(r, strs(a[0]), m.start())
                elif r is not None and a and strs(a[0]):
                    word(r, strs(a[0]), m.start())
        return out

    def reads(self, e, table, strs, word, at):
        for m in re.finditer(r'(\w+(?:\.at\("\w+"\))*)\.at\(' + STR + r'\)', e):
            r = table(m.group(1))
            if r is not None:
                word(r, [m.group(2)], at)


def since():
    out = {}
    if os.path.exists(SINCE):
        with open(SINCE, encoding='utf-8') as f:
            for l in f:
                l = l.rstrip('\n')
                if l and not l.startswith('#'):
                    w, _, v = l.partition('\t')
                    out[w] = v
    return out


def collect():
    s = Source()
    s.run()
    return sorted(s.words | set(EXTRA) | {'*' + ENDING}), s.open


def texts(words):
    v = since()
    head = ['# Words of moveset.toml this program reads. Made by tools/roster_words.py from the source; not to be edited by hand.',
            '# word | table/word | table/* (names of the author) | *_item (every known word may have this ending); after a TAB: the app version that knows the word first (none: 1.0.9 or older)']
    a = '\n'.join(head + [w + ('\t' + v[w] if w in v else '') for w in words]) + '\n'
    b = '// Made by tools/roster_words.py from the source; not to be edited by hand. The same words as app/src/main/assets/roster_words.txt.\n' + ''.join('"%s",\n' % w for w in words)
    return a, b


def unknown(path, words):
    """Words of a move file that are not on the list: {'table/word': how often}."""
    import tomllib
    with open(path, 'rb') as f:
        doc = tomllib.load(f)
    known, out = set(words), {}

    def go(x, parent, own_name=False):      # own_name: x is one of the author's names below parent, its words have to be parent's
        if isinstance(x, list):
            for y in x:
                go(y, parent, own_name)
        elif isinstance(x, dict):
            own = not own_name and (parent + '/*' if parent else '*') in known
            for k, y in x.items():
                w = parent + '/' + k if parent else k
                if w.endswith(ENDING) and w[:-len(ENDING)] in known:
                    w, k = w[:-len(ENDING)], k[:-len(ENDING)]
                if w in known:
                    go(y, k)
                elif own:
                    go(y, parent, True)
                else:
                    out[w] = out.get(w, 0) + 1
                    go(y, k)
    go(doc, '')
    return out


def main(a):
    words, left = collect()
    if a[:1] == ['--list']:
        print('\n'.join(words))
        return 0
    if a[:1] == ['--open']:
        print('%d words, %d reads not placed' % (len(words), len(left)))
        print('\n'.join(sorted(set(left))))
        return 1 if left else 0
    if a[:1] == ['--file']:
        bad = 0
        for p in a[1:]:
            u = unknown(p, words)
            bad += bool(u)
            print('%s: %d unknown%s' % (os.path.basename(p), len(u), ''.join('\n  %s (%d x)' % x for x in sorted(u.items()))))
        return 1 if bad else 0
    x, y = texts(words)
    if a[:1] == ['--check']:
        rc = 0
        for p, t in ((ASSET, x), (INC, y)):
            old = ''
            if os.path.exists(p):
                with open(p, encoding='utf-8', newline='') as f:
                    old = f.read().replace('\r\n', '\n')
            if old != t:
                rc = 1
                o, n = set(old.split('\n')), set(t.split('\n'))
                print('%s is older than the source: new %s; gone %s' % (os.path.relpath(p, ROOT), sorted(n - o)[:12], sorted(o - n)[:12]))
        if left:
            rc = 1
            print('%d reads the tool cannot place (--open): a comment "// roster-words: table/word" beside them helps' % len(set(left)))
        print('roster words: %d, %s' % (len(words), 'ok' if rc == 0 else 'NOT ok'))
        return rc
    for p, t in ((ASSET, x), (INC, y)):
        os.makedirs(os.path.dirname(p), exist_ok=True)
        with open(p, 'w', encoding='utf-8', newline='\n') as f:
            f.write(t)
    print('%d words written, %d reads not placed' % (len(words), len(set(left))))
    return 1 if left else 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
