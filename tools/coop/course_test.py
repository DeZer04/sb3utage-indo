"""Who plays which course: every pair of apps in a co-op room, host and guest, with the real code of each version, without the game.
  python course_test.py OUT.cpp [revision=name ..]     default: v1.0.9=1.0.9 faf234bc=rc11, this tree=now, this tree with the next number=next
  clang++ -std=c++20 OUT.cpp -o course_test && ./course_test      exit code 1 when something is wrong
Taken from each version's netplay_compat.h / .cpp and netplay_lobby.cpp: what a guest writes into its join request, what a host reads of it and
puts together for the session, and what the guest reads of the start. Checked for every pair, PCs and phones (the native reverb's bit):
the request is read without an error, both sides answer CourseMayDiffer() alike, and with yes only when both are the same program."""
import re, subprocess, sys
NOW = None
def text(rev, path):
    if rev is NOW: return open(path, encoding='utf8').read().replace('\r\n', '\n')
    return subprocess.run(['git', 'show', rev + ':' + path], capture_output=True, check=True).stdout.decode('utf8').replace('\r\n', '\n')
def cut(s, start, end, off=False):
    if off and start not in s: return ''
    a = s.index(start); b = s.index(end, a); return s[a:b]
def version(rev, name, number=None):
    h = text(rev, 'runtime/include/netplay_compat.h'); c = text(rev, 'runtime/src/netplay/netplay_compat.cpp'); l = text(rev, 'runtime/src/netplay/netplay_lobby.cpp')
    h = '\n'.join(x for x in h.split('\n') if not x.startswith(('#include', '#pragma')))
    if number: h, n = re.subn(r'(kCourse110 = )\d+;', r'\g<1>%s;' % number, h); assert n == 1
    known = cut(c, 'uint8_t KnownHere() {', '\n}\n') + '\n}\n' if 'uint8_t KnownHere() {' in c else ''
    o = [h, 'namespace NetplayCompat {\n' + known + '}']
    o += [cut(l, 'struct Writer {', '\n};\n') + '\n};', cut(l, 'struct Reader {', '\n};\n') + '\n};']
    o += [cut(l, 'void WriteCompat(Writer& w', '\n}\n') + '\n}', cut(l, 'NetplayCompat::Info ReadCompat(Reader& r)', '\n}\n') + '\n}', cut(l, 'std::string ReadName(Reader& r)', '\n}\n') + '\n}']
    join = cut(l, '        w.Str(Netplay::DeviceName());\n        w.U32(s.nonce);\n        WriteCompat(w, s.compat);', '        Send(s, s.hostAddress, kJoin')
    read = cut(l, '        const std::string name = ReadName(r);\n        const uint32_t nonce = r.U32();\n        const NetplayCompat::Info theirs', '        Writer reply;')
    has = 'plan.knows' in l
    put = cut(l, '    const uint8_t ownKnows', '    if (plan.knows != ownKnows)') if has else ''
    start = 'w.U8(s.plan.knows);' if 'w.U8(s.plan.knows);' in l else ''
    take = cut(l, '        plan.knows = !r.bad', '\n') if has else ''
    may = 'plan.knows & NetplayCompat::kKnowsCourse110' if 'kKnowsCourse110' in h else 'false'
    may = '(%s) != 0' % may
    rev2 = '(plan.knows & NetplayCompat::kKnowsNativeReverb) != 0' if 'kKnowsNativeReverb' in h else 'false'
    o.append('struct Plan { uint8_t knows = 0; }; struct HostMember { uint8_t knows = 0; }; struct St { uint32_t nonce = 7; NetplayCompat::Info compat; Plan plan; std::vector<HostMember> members; };')
    o.append('std::vector<uint8_t> Join() { St s; s.compat.app = "1.1.0-x"; s.compat.mods = "m"; s.compat.files = 5; s.compat.sim = NetplayCompat::kSimVersion; s.compat.crossPlay = true; Writer w;\n' + join + '        return w.data; }')
    o.append('bool Host(St& s, const std::vector<uint8_t>& body, std::string& sim) { Reader r{body.data(), body.size()};\n' + read + '        sim = theirs.sim; HostMember added; ' +
             ('added.knows = knows; ' if has else '') + 's.members.push_back(added); return !r.bad && name == "guest" && nonce == 7 && theirs.files == 5; }')
    o.append('std::vector<uint8_t> Start(St& s) { Plan plan;\n' + put + '    s.plan = plan; Writer w; ' + start + ' return w.data; }')
    o.append('Answer Guest(const std::vector<uint8_t>& body) { Reader r{body.data(), body.size()}; Plan plan;\n' + take + '\n return {%s, %s}; }' % (may, rev2))
    o.append('Answer Own(const St& s) { const Plan& plan = s.plan; return {%s, %s}; }' % (may, rev2))
    o.append('bool Play(const std::vector<uint8_t>& body, std::vector<uint8_t>& start, Answer& host, std::string& sim) { St s; const bool ok = Host(s, body, sim); start = Start(s); host = Own(s); return ok; }')
    return 'namespace %s {\n%s\n}\n' % (name, '\n'.join(o))
def main():
    out, given = sys.argv[1], [a.split('=') for a in sys.argv[2:]] or [('v1.0.9', '1.0.9'), ('faf234bc', 'rc11')]
    number = int(re.search(r'kCourse110 = (\d+);', text(NOW, 'runtime/include/netplay_compat.h'))[1])
    vs = [(r, n, None) for r, n in given] + [(NOW, 'now, course %d' % number, None), (NOW, 'next, course %d' % (number + 1), number + 1)]
    s = '#include <algorithm>\n#include <array>\n#include <cstdint>\n#include <cstdio>\n#include <cstdlib>\n#include <cstring>\n#include <string>\n#include <string_view>\n#include <vector>\n'
    s += 'namespace Netplay { constexpr size_t kMaxPlayerName = 24; inline std::string DeviceName() { return "guest"; } inline std::string CleanText(std::string t, size_t) { return t; } }\nstruct Answer { bool course = false, reverb = false; };\n'
    s += ''.join(version(r, 'v%d' % i, k) for i, (r, _, k) in enumerate(vs))
    s += 'struct App { const char* name; std::vector<uint8_t> (*join)(); bool (*play)(const std::vector<uint8_t>&, std::vector<uint8_t>&, Answer&, std::string&); Answer (*guest)(const std::vector<uint8_t>&); const char* sim; };\n'
    s += 'const App kApps[] = {%s};\n' % ', '.join('{"%s", v%d::Join, v%d::Play, v%d::Guest, v%d::NetplayCompat::kSimVersion}' % (n, i, i, i, i) for i, (_, n, _) in enumerate(vs))
    s += r'''
int main() {
    int bad = 0, pairs = 0;
    const auto phone = [](bool on) {
#ifdef _WIN32
        _putenv(on ? "BASARA_KNOW_REVERB=1" : "BASARA_KNOW_REVERB=");
#else
        setenv("BASARA_KNOW_REVERB", on ? "1" : "0", 1);
#endif
    };
    for (const App& h : kApps) for (const App& g : kApps) for (int k = 0; k < 4; ++k) {
        ++pairs; phone(k & 1); const std::vector<uint8_t> join = g.join();
        phone(k & 2); std::vector<uint8_t> start; Answer host; std::string sim; const bool read = h.play(join, start, host, sim);
        const Answer guest = g.guest(start); const bool same = &h == &g && std::strcmp(h.name, "1.0.9") != 0;
        const bool ok = read && sim == g.sim && host.course == guest.course && host.reverb == guest.reverb && host.course == same && (!host.reverb || k == 3);
        bad += !ok;
        if (k == 0 || !ok) std::printf("%-5s host %-16s guest %-16s %zu bytes: %s / %s%s\n", ok ? "" : "FAIL", h.name, g.name, join.size(), host.course ? "1.1.0" : "1.0.9", guest.course ? "1.1.0" : "1.0.9", ok ? "" : " (not alike, or two programs with one course)");
    }
    std::printf("%d pairs, %d wrong\n", pairs, bad); return bad != 0;
}
'''
    open(out, 'w', encoding='utf8', newline='\n').write(s)
main()
