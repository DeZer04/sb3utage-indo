#include "gecko.h"

#ifndef GECKO_HOST_TEST
#include "cheats.h"
#include "cheats_extra.h"
#include "memory.h"
#include "runtime_log.h"
#else
#include "gecko_host_test.h"  // a fake guest memory for the host test (D:\basara_scratch\gecko)
#endif

#include <atomic>
#include <cstdarg>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <iterator>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

#ifdef __ANDROID__
#include <jni.h>
#endif

// The code types as the Gecko code handler documents them and Dolphin 3.0's interpreter ran them (Core/GeckoCode.cpp,
// from before Dolphin ran the real code handler): a code's first word is type:3 | po:1 | subtype:3 | address:25.
// On purpose unlike that interpreter: 32-bit ifs compare unsigned (the handler's cmplw); a string's or serial's data
// lines are skipped while execution is off; rol rotates within 32 bits; CT5 masks the values, not the addresses.
// As there, each code starts afresh with ba = po = 0x80000000 and has its own registers (the Wii's handler shares
// them along the list).
namespace Gecko {
namespace {

using u32 = uint32_t;
using u64 = uint64_t;

struct Line {
    u32 a, d;
};

struct Code {
    std::string name;
    std::vector<Line> lines;
    bool enabled = false;
    char state = 'R';
    std::string detail;
};

std::string Format(const char* format, ...) {
    char buffer[256];
    va_list args;
    va_start(args, format);
    std::vsnprintf(buffer, sizeof(buffer), format, args);
    va_end(args);
    return buffer;
}

// --- Sengoku Basara 3 Utage's memory: main.dol's sections, and the heap's place on a Wii ----------------------

// Where codes may write besides the heaps: .data, .sdata and .sbss, then .bss. Not low memory, .init/.text,
// .ctors/.dtors/.rodata, .sdata2 (r2's constants), the stack, the FST above the arena or anything else.
struct Range {
    u32 lo, hi;
};
constexpr Range kGameData[] = {
    {0x8086C600u, 0x808F41C0u},  // .data, .sdata (r13 = 0x808FA520), .sbss
    {0x808FFD20u, 0x809C25D0u},  // .bss
};
constexpr u32 kCodeLo = 0x80004000u, kCodeHi = 0x808335E0u;  // .init and .text
constexpr u32 kHeapLo = 0x809F45D0u;                          // __ArenaLo: the MEM1 heap from here
constexpr u32 kMem1ArenaHi = 0x8177A300u;                     // system_bridge.cpp's mem1ArenaHiDefault
constexpr u32 kMem2Lo = 0x90000800u, kMem2ArenaHi = 0x93400000u;
// The heap lies 0x2000 higher here than on a Wii: the runtime's MEM1 arena top is 0x8177A300, a Wii's
// 0x81778F60 below the apploader's FST, and the game carves its heaps top-down at 8 KiB. An address a code
// names in a Wii's heap moves by the game object's own offset, *(0x808F3498) - 0x81046680 (0x2000 or 0).
constexpr u32 kWiiArenaHi = 0x81778F60u;
constexpr u32 kGameObjectPtr = 0x808F3498u, kWiiGameObject = 0x81046680u;

// Budgets: a frame runs at most kFrameLines lines of all codes together; a code that runs more than
// kCodeLines lines or writes more than kCodeBytes in a frame is turned off (a loop without end, a runaway fill).
constexpr u32 kFrameLines = 16384, kCodeLines = 4096, kCodeBytes = 1u << 20;

bool Inside(u32 addr, u64 size, u32 lo, u32 hi) {
    return addr >= lo && addr < hi && size <= u64(hi - addr);
}
bool InRam(u32 addr, u64 size) {
    return Inside(addr, size, 0x80000000u, 0x81800000u) || Inside(addr, size, 0x90000000u, 0x94000000u);
}
bool InGameData(u32 addr, u64 size) {
    for (const Range& r : kGameData) {
        if (Inside(addr, size, r.lo, r.hi)) return true;
    }
    return false;
}
bool TouchesCode(u32 addr, u64 size) {
    return u64(addr) < kCodeHi && u64(addr) + size > kCodeLo;
}

// --- Parsing: a Dolphin game INI ------------------------------------------------------------------------------

std::string Trim(std::string_view s) {
    // Spaces, tabs, CR, and U+3000 (the ideographic space Japanese code lists use).
    auto space = [&](size_t i, bool back) -> size_t {
        if (back) {
            if (s.size() >= 3 && s.substr(s.size() - 3) == "\xE3\x80\x80") return 3;
            const char c = s.back();
            return c == ' ' || c == '\t' || c == '\r' || c == '\n' ? 1 : 0;
        }
        if (s.substr(i, 3) == "\xE3\x80\x80") return 3;
        const char c = s[i];
        return c == ' ' || c == '\t' || c == '\r' || c == '\n' ? 1 : 0;
    };
    while (!s.empty()) {
        const size_t n = space(0, false);
        if (n == 0) break;
        s.remove_prefix(n);
    }
    while (!s.empty()) {
        const size_t n = space(0, true);
        if (n == 0) break;
        s.remove_suffix(n);
    }
    return std::string(s);
}

std::string Lower(std::string s) {
    for (char& c : s) {
        if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
    }
    return s;
}

// "XXXXXXXX YYYYYYYY": 1 = read, 0 = not a code line, -1 = a code line with x's still to fill in.
int ParseCodeLine(const std::string& line, Line& out) {
    u32 words[2] = {};
    size_t i = 0;
    bool placeholder = false;
    for (int w = 0; w < 2; ++w) {
        while (i < line.size() && (line[i] == ' ' || line[i] == '\t')) ++i;
        int digits = 0;
        u32 value = 0;
        for (; i < line.size() && digits < 9; ++i, ++digits) {
            const char c = line[i];
            u32 v;
            if (c >= '0' && c <= '9') {
                v = u32(c - '0');
            } else if (c >= 'a' && c <= 'f') {
                v = u32(c - 'a' + 10);
            } else if (c >= 'A' && c <= 'F') {
                v = u32(c - 'A' + 10);
            } else if (c == 'x' || c == 'X') {
                placeholder = true;
                v = 0;
            } else {
                break;
            }
            value = value << 4 | v;
        }
        if (digits != 8) return 0;
        words[w] = value;
    }
    while (i < line.size() && (line[i] == ' ' || line[i] == '\t')) ++i;
    if (i != line.size()) return 0;
    out = {words[0], words[1]};
    return placeholder ? -1 : 1;
}

// [Gecko]: "$Name [Creator]" starts a code, "*" lines are its notes, then its lines; [Gecko_Enabled]: "$Name"
// for each code switched on (Dolphin's GeckoCodeConfig: the name is the text before '[', trimmed).
std::vector<Code> ParseIni(std::string_view ini) {
    std::vector<Code> codes;
    std::vector<std::string> enabled;
    enum { kOther, kGecko, kEnabled } section = kOther;
    size_t pos = 0;
    while (pos < ini.size()) {
        size_t end = ini.find('\n', pos);
        if (end == std::string_view::npos) end = ini.size();
        const std::string line = Trim(ini.substr(pos, end - pos));
        pos = end + 1;
        if (line.empty()) continue;
        if (line[0] == '[') {
            const std::string name = Lower(line);
            section = name == "[gecko]" ? kGecko : name == "[gecko_enabled]" ? kEnabled : kOther;
            continue;
        }
        if (section == kEnabled) {
            if (line[0] == '$') enabled.push_back(Trim(std::string_view(line).substr(1)));
            continue;
        }
        if (section != kGecko) continue;
        if (line[0] == '$') {
            Code code;
            const std::string_view rest = std::string_view(line).substr(1);
            code.name = Trim(rest.substr(0, rest.find('[')));
            codes.push_back(std::move(code));
            continue;
        }
        if (line[0] == '*' || codes.empty()) continue;  // a note, or lines before the first name (Dolphin drops them)
        Code& code = codes.back();
        Line parsed{};
        const int kind = ParseCodeLine(line, parsed);
        if (kind != 1 && code.state == 'R') {
            code.state = 'I';
            code.detail = kind == 0 ? Format("line %u is not two 8-digit hex numbers", unsigned(code.lines.size() + 1))
                                    : Format("line %u still has x's to fill in", unsigned(code.lines.size() + 1));
        }
        code.lines.push_back(parsed);
    }
    for (Code& code : codes) {
        for (const std::string& name : enabled) {
            if (name == code.name) code.enabled = true;
        }
    }
    return codes;
}

// --- Checking a code before it runs ---------------------------------------------------------------------------

unsigned Type(u32 a) { return a >> 29; }
unsigned Subtype(u32 a) { return (a >> 25) & 7u; }
bool UsesPo(u32 a) { return (a >> 28) & 1u; }

// Data lines after line i that are not codes of their own: a string's bytes, a serial's second line.
size_t DataLines(const std::vector<Line>& lines, size_t i) {
    const Line& l = lines[i];
    if (Type(l.a) != 0) return 0;
    if (Subtype(l.a) == 3) return size_t((u64(l.d) + 7) / 8);
    if (Subtype(l.a) == 4) return 1;
    return 0;
}

// R: every line is a code type run here and nothing writes into the game's code; A: it patches or runs PowerPC
// code, which needs the Wii's code handler and a game that runs its own instructions; I: not a valid code.
void Check(Code& code) {
    if (code.state != 'R') return;
    if (code.lines.empty()) {
        code.state = 'I';
        code.detail = "it has no code lines";
        return;
    }
    auto verdict = [&](char state, size_t i, const std::string& why) {
        code.state = state;
        code.detail = Format("line %u (%08X): ", unsigned(i + 1), code.lines[i].a) + why;
    };
    bool baMoved = false;  // ba may no longer be in 0x80000000-0x81FFFFFF: addresses can't be checked here
    const size_t n = code.lines.size();
    for (size_t i = 0; i < n; ++i) {
        const u32 a = code.lines[i].a, d = code.lines[i].d;
        const unsigned type = Type(a), sub = Subtype(a);
        const bool po = UsesPo(a);
        const u32 literal = 0x80000000u + (a & 0x01FFFFFFu);
        switch (type) {
        case 0: {
            if (sub > 4) return verdict('I', i, "not a Gecko code type");
            const size_t extra = DataLines(code.lines, i);
            if (extra > n - 1 - i) return verdict('I', i, "the code ends before this line's data");
            u64 size = 0;
            if (sub == 0) size = (d >> 16) + 1u;
            if (sub == 1) size = 2u * ((d >> 16) + 1u);
            if (sub == 2) size = 4;
            if (sub == 3) size = d;
            if (sub == 4) {
                const Line& next = code.lines[i + 1];
                const unsigned kind = next.a >> 28;
                if (kind > 2) return verdict('I', i, "a serial write of an unknown size");
                const u64 count = ((next.a >> 16) & 0xFFFu) + 1u;
                size = (count - 1) * (next.a & 0xFFFFu) + (1u << kind);
            }
            if (!po && !baMoved && !InGameData(literal, size) && !Inside(literal, size, kHeapLo, kWiiArenaHi)) {
                if (TouchesCode(literal, size)) {
                    return verdict('A', i, Format("changes the game's code at %08X (recompiled in this port)", literal));
                }
                return verdict('I', i, Format("writes at %08X, outside the game's data", literal));
            }
            i += extra;
            break;
        }
        case 1:
            if (!po && !baMoved && !InRam(literal & ~1u, (sub & 4) != 0 ? 2 : 4)) {
                return verdict('I', i, Format("reads %08X, outside the game's memory", literal & ~1u));
            }
            break;
        case 2:
            if ((sub & 3) == 3) return verdict('A', i, "needs the code's own place in the Wii's memory");
            if ((sub & 4) == 0) baMoved = true;
            break;
        case 3:
            if (sub > 4) return verdict('I', i, "not a Gecko code type");
            break;
        case 4: {
            const unsigned t = (a >> 20) & 0xFu;
            if (sub == 7) return verdict('I', i, "not a Gecko code type");
            if ((sub == 1 || sub == 2) && t > 2) return verdict('I', i, "a register load or store of an unknown size");
            if ((sub == 3 || sub == 4) && t > 0xA) return verdict('I', i, "an unknown register operation");
            break;
        }
        case 5:
            break;
        case 6:
            if (sub <= 3) return verdict('A', i, "runs or inserts PowerPC code (C0/C2): not possible in this port");
            if (sub < 6) return verdict('I', i, "not a Gecko code type");
            break;
        case 7:
            if (!po && sub > 1) return verdict('I', i, "not a Gecko code type");
            if (po && sub >= 1 && sub <= 3) return verdict('A', i, "a checksum or search code of the Wii's code handler");
            if (po && sub != 0 && sub != 7) return verdict('I', i, "not a Gecko code type");
            if ((d >> 16) != 0 && (d & 0xFE000000u) != 0x80000000u) baMoved = true;
            break;
        }
    }
}

// --- Running ----------------------------------------------------------------------------------------------------

// One enabled code as it runs: its lines (CT5 counters and CT6 switches keep their state in them, as in Dolphin's
// interpreter), registers and repeat blocks, kept from frame to frame.
struct Running {
    size_t index = 0;  // in the code list
    std::string name;
    std::vector<Line> lines;
    u32 gr[16] = {};
    bool grLiteral[16] = {};
    struct {
        u32 number = 0, address = 0;
    } block[16];
    bool off = false;
    bool waitLogged = false;
};

struct Frame {
    u32 shift = 0;  // the heap's offset from a Wii's
    u32 heapHi = kMem1ArenaHi, mem2Hi = kMem2ArenaHi;
    u32 lines = 0;  // run this frame, all codes
};

class Exec {
public:
    Exec(Running& run, Frame& frame) : r_(run), f_(frame) {}

    // Runs the code once. Returns "" or why the code was turned off.
    std::string Run();

private:
    enum Stop { kGo, kWait, kOff, kEnd };

    // A code line's address: (ba & 0xFE000000) or po, plus its 25 bits. `literal`: written in the code.
    u32 Address(u32 a, bool& literal) const {
        literal = UsesPo(a) ? poLiteral_ : true;
        return (a & 0x01FFFFFFu) + (UsesPo(a) ? po_ : (ba_ & 0xFE000000u));
    }
    u32 Moved(u32 addr, bool literal) const {
        return literal && addr >= kHeapLo && addr < kWiiArenaHi ? addr + f_.shift : addr;
    }
    bool Writable(u32 addr, u32 size) const {
        return InGameData(addr, size) || Inside(addr, size, kHeapLo, f_.heapHi) || Inside(addr, size, kMem2Lo, f_.mem2Hi);
    }
    // Outside the game's memory (through a pointer not set yet): wait for a later frame. Inside it but not the
    // game's data (code, constants, stack): the code is wrong for this game, and is turned off.
    void Refuse(u32 addr, bool write) {
        if (!InRam(addr, 1)) {
            stop_ = kWait;
            why_ = Format("%s %08X, outside the game's memory", write ? "write at" : "read of", addr);
        } else {
            stop_ = kOff;
            why_ = Format("%s %08X, outside the game's data", write ? "wrote at" : "read", addr);
        }
    }
    bool Read(u32 addr, u32 size, u32& value) {
        if (stop_ != kGo) return false;
        if (!InRam(addr, size) || !Memory::Contains(addr, size)) {
            Refuse(addr, false);
            return false;
        }
        value = size == 1 ? Memory::Read8(addr) : size == 2 ? Memory::Read16(addr) : Memory::Read32(addr);
        return true;
    }
    bool Write(u32 addr, u32 size, u32 value) {
        if (stop_ != kGo) return false;
        if (!Writable(addr, size) || !Memory::Contains(addr, size)) {
            Refuse(addr, true);
            return false;
        }
        if ((bytes_ += size) > kCodeBytes) {
            stop_ = kOff;
            why_ = "it wrote more than 1 MiB in a frame";
            return false;
        }
        if (size == 1) {
            Memory::Write8(addr, static_cast<uint8_t>(value));
        } else if (size == 2) {
            Memory::Write16(addr, static_cast<uint16_t>(value));
        } else {
            Memory::Write32(addr, value);
        }
        return true;
    }

    void RamWrite(size_t& i);
    void If(const Line& l);
    void BaPo(const Line& l);
    void Flow(size_t i, size_t& next);
    void Register(const Line& l);
    void SpecialIf(Line& l);
    void Switch(Line& l);
    void End(const Line& l);

    Running& r_;
    Frame& f_;
    u32 ba_ = 0x80000000u, po_ = 0x80000000u;
    bool baLiteral_ = true, poLiteral_ = true;
    int counter_ = 0;  // runs lines when 0; each false if adds one
    u32 bytes_ = 0;
    Stop stop_ = kGo;
    std::string why_;
};

std::string Exec::Run() {
    const size_t n = r_.lines.size();
    u32 lines = 0;
    for (size_t i = 0; i < n && stop_ == kGo;) {
        if (++lines > kCodeLines) return "it ran more than 4096 lines in a frame (a loop without end?)";
        if (++f_.lines > kFrameLines) return "";  // the frame's budget: the rest waits for the next frame
        Line& l = r_.lines[i];
        size_t next = i + 1;
        const bool on = counter_ == 0;
        switch (Type(l.a)) {
        case 0:
            if (on) {
                RamWrite(i);
                next = i + 1;
            } else {
                next = i + 1 + DataLines(r_.lines, i);
            }
            break;
        case 1: If(l); break;
        case 2:
            if (on) BaPo(l);
            break;
        case 3: Flow(i, next); break;
        case 4:
            if (on) Register(l);
            break;
        case 5: SpecialIf(l); break;
        case 6: Switch(l); break;
        case 7: End(l); break;
        }
        i = next;
    }
    if (stop_ == kOff) return why_;
    if (stop_ == kWait && !r_.waitLogged) {
        r_.waitLogged = true;
        RT_LOGF(RT_TAG_OS, "gecko: \"%s\" waits: %s\n", r_.name.c_str(), why_.c_str());
    }
    return "";
}

// CT0: 00/02/04 write and fill 8/16/32 bits, 06 a string, 08 a serial write (+ 10-18 from po).
void Exec::RamWrite(size_t& i) {
    const Line l = r_.lines[i];
    bool literal = true;
    u32 addr = Address(l.a, literal);
    addr = Moved(addr, literal);
    switch (Subtype(l.a)) {
    case 0:
        for (u32 k = 0, count = (l.d >> 16) + 1u; k < count && Write(addr + k, 1, l.d); ++k) {
        }
        break;
    case 1:
        for (u32 k = 0, count = (l.d >> 16) + 1u; k < count && Write(addr + 2u * k, 2, l.d); ++k) {
        }
        break;
    case 2: Write(addr, 4, l.d); break;
    case 3: {
        u32 count = l.d;
        while (count != 0 && i + 1 < r_.lines.size()) {
            const Line& data = r_.lines[++i];
            const u32 words[2] = {data.a, data.d};
            for (const u32 word : words) {
                for (int b = 3; b >= 0 && count != 0; --b, --count) {
                    if (!Write(addr++, 1, word >> (b * 8))) return;
                }
            }
        }
        break;
    }
    case 4: {
        if (i + 1 >= r_.lines.size()) return;
        const Line& next = r_.lines[++i];
        const unsigned kind = next.a >> 28;
        const u32 step = next.a & 0xFFFFu;
        u32 value = l.d;
        for (u32 k = 0, count = ((next.a >> 16) & 0xFFFu) + 1u; k < count; ++k, addr += step) {
            if (kind > 2 || !Write(addr, 1u << kind, value)) return;
            value = kind == 0 ? u32(uint8_t(value + next.d)) : kind == 1 ? u32(uint16_t(value + next.d)) : value + next.d;
        }
        break;
    }
    default: break;  // refused by Check
    }
}

bool Compare(unsigned how, u32 left, u32 right) {
    switch (how & 3u) {
    case 0: return left == right;
    case 1: return left != right;
    case 2: return left > right;
    default: return left < right;
    }
}

// CT1: 20-2E ifs (equal, not equal, greater, lower; 32 bits, then 16 bits with a mask), address bit 0 = endif first.
void Exec::If(const Line& l) {
    if (counter_ != 0 && (l.a & 1u) != 0) --counter_;
    bool result = false;
    if (counter_ == 0) {
        bool literal = true;
        const u32 addr = Moved(Address(l.a, literal) & ~1u, literal);
        u32 value = 0;
        if ((Subtype(l.a) & 4u) != 0) {
            if (!Read(addr, 2, value)) return;
            result = Compare(Subtype(l.a), value & ~(l.d >> 16) & 0xFFFFu, l.d & 0xFFFFu);
        } else {
            if (!Read(addr, 4, value)) return;
            result = Compare(Subtype(l.a), value, l.d);
        }
    }
    if (!result) ++counter_;
}

// CT2: 4STYZ00N XXXXXXXX: load ba/po from, set it to, or store it at XXXXXXXX (+grN if Z, +ba/po if Y, +itself if T).
void Exec::BaPo(const Line& l) {
    const bool toPo = (Subtype(l.a) & 4u) != 0;
    u32& target = toPo ? po_ : ba_;
    bool& targetLiteral = toPo ? poLiteral_ : baLiteral_;
    u32 value = l.d;
    bool literal = true;
    if (((l.a >> 4) & 0xFFFu) != 0) {
        value += r_.gr[l.a & 0xFu];
        literal = literal && r_.grLiteral[l.a & 0xFu];
    }
    if (((l.a >> 16) & 0xFu) != 0) {
        value += UsesPo(l.a) ? po_ : ba_;
        literal = literal && (UsesPo(l.a) ? poLiteral_ : baLiteral_);
    }
    if (((l.a >> 20) & 0xFu) != 0) {
        value += target;
        literal = literal && targetLiteral;
    }
    switch (Subtype(l.a) & 3u) {
    case 0: {
        u32 loaded = 0;
        if (Read(Moved(value, literal), 4, loaded)) {
            target = loaded;
            targetLiteral = false;
        }
        break;
    }
    case 1:
        target = value;
        targetLiteral = literal;
        break;
    case 2: Write(Moved(value, literal), 4, target); break;
    default: break;  // refused by Check
    }
}

// CT3: 60 set repeat, 62 run repeat, 64 return, 66 goto, 68 gosub (lines counted from this one, as Dolphin did).
void Exec::Flow(size_t i, size_t& next) {
    const Line& l = r_.lines[i];
    const unsigned sub = Subtype(l.a);
    const bool on = counter_ == 0;
    if (!on && sub != 2) return;
    auto& block = r_.block[l.d & 0xFu];
    const bool when = (((l.a >> 20) & 0xFu) ^ (on ? 1u : 0u)) != 0;
    auto jump = [&](long target) {
        if (target < 0 || target >= long(r_.lines.size())) {
            stop_ = kOff;
            why_ = "it jumps outside its own lines";
            return false;
        }
        next = size_t(target);
        return true;
    };
    switch (sub) {
    case 0:
        block.number = l.a & 0xFFFFu;
        block.address = u32(i + 1);
        break;
    case 1:
        if (block.number != 0) {
            --block.number;
            jump(long(block.address));
        }
        break;
    case 2:
        if (when) jump(long(block.address));
        break;
    case 3:
        if (when) jump(long(i) + int16_t(l.a & 0xFFFFu));
        break;
    case 4:
        if (when) {
            block.address = u32(i + 1);
            jump(long(i) + int16_t(l.a & 0xFFFFu));
        }
        break;
    default: break;
    }
}

u32 Math(unsigned op, u32 left, u32 right) {
    const u32 s = right & 63u;
    float a, b, out;
    switch (op) {
    case 0: return left + right;
    case 1: return left * right;
    case 2: return left | right;
    case 3: return left & right;
    case 4: return left ^ right;
    case 5: return s >= 32 ? 0 : left << s;
    case 6: return s >= 32 ? 0 : left >> s;
    case 7: return (left << (right & 31u)) | (left >> ((32u - (right & 31u)) & 31u));
    case 8: return s >= 32 ? u32(int32_t(left) >> 31) : u32(int32_t(left) >> s);
    default:
        std::memcpy(&a, &left, 4);
        std::memcpy(&b, &right, 4);
        out = op == 9 ? a + b : a * b;
        u32 bits;
        std::memcpy(&bits, &out, 4);
        return bits;
    }
}

// CT4: 80 set grN, 82 load, 84 store (Z+1 times), 86 grN op value, 88 grN op grM, 8A/8C copy bytes (+ 90-9C from po).
void Exec::Register(const Line& l) {
    const unsigned sub = Subtype(l.a), t = (l.a >> 20) & 0xFu, y = (l.a >> 16) & 0xFu, n = l.a & 0xFu;
    u32 value = l.d;
    bool literal = true;
    if (y != 0 && sub <= 2) {
        value += UsesPo(l.a) ? po_ : ba_;
        literal = UsesPo(l.a) ? poLiteral_ : baLiteral_;
    }
    u32& gr = r_.gr[n];
    bool& grLiteral = r_.grLiteral[n];
    switch (sub) {
    case 0:
        gr = value + (t != 0 ? gr : 0u);
        grLiteral = literal && (t == 0 || grLiteral);
        break;
    case 1: {
        u32 loaded = 0;
        if (Read(Moved(value, literal), 1u << t, loaded)) {
            gr = loaded;
            grLiteral = false;
        }
        break;
    }
    case 2: {
        const u32 addr = Moved(value, literal);
        for (u32 k = 0, count = ((l.a >> 4) & 0xFFFu) + 1u; k < count; ++k) {
            if (!Write(addr + (k << t), 1u << t, gr)) break;
        }
        break;
    }
    case 3:
    case 4: {
        u32 right = sub == 3 ? l.d : r_.gr[l.d & 0xFu];
        u32 left = gr;
        if ((y & 2u) != 0 && !Read(right, 4, right)) return;
        if ((y & 1u) != 0 && !Read(left, 4, left)) return;
        gr = Math(t, left, right);
        grLiteral = false;
        break;
    }
    case 5:
    case 6: {
        const unsigned from = (l.a >> 4) & 0xFu, to = n;
        const u32 base = UsesPo(l.a) ? po_ : ba_;
        const bool baseLiteral = UsesPo(l.a) ? poLiteral_ : baLiteral_;
        u32 src = from == 0xF ? base : r_.gr[from];
        u32 dst = to == 0xF ? base : r_.gr[to];
        bool srcLiteral = from == 0xF ? baseLiteral : r_.grLiteral[from];
        bool dstLiteral = to == 0xF ? baseLiteral : r_.grLiteral[to];
        if (sub == 5) {
            dst += l.d;
        } else {
            src += l.d;
        }
        src = Moved(src, srcLiteral);
        dst = Moved(dst, dstLiteral);
        for (u32 k = 0, count = (l.a >> 8) & 0xFFFFu; k < count; ++k) {
            u32 byte = 0;
            if (!Read(src + k, 1, byte) || !Write(dst + k, 1, byte)) break;
        }
        break;
    }
    default: break;  // refused by Check
    }
}

// CT5: A0-A6 compare 16 bits at two places (grN/grM or the address, values masked), A8-AE a counter.
void Exec::SpecialIf(Line& l) {
    if (counter_ != 0 && (l.a & 1u) != 0) --counter_;
    bool result = false;
    const bool counter = (Subtype(l.a) & 4u) != 0;
    u32 left = 0, right = 0;
    if (counter_ == 0) {
        bool literal = true;
        const u32 addr = Moved(Address(l.a, literal) & ~1u, literal);
        if (!counter) {
            const unsigned gn = l.d >> 28, gm = (l.d >> 24) & 0xFu;
            const u32 mask = l.d & 0xFFFFu;
            if (!Read(gn == 0xF ? addr : r_.gr[gn], 2, left) || !Read(gm == 0xF ? addr : r_.gr[gm], 2, right)) return;
            left &= ~mask & 0xFFFFu;
            right &= ~mask & 0xFFFFu;
        } else {
            left = (l.d & 0xFFFFu) & ~(l.d >> 16) & 0xFFFFu;
            right = (l.a >> 4) & 0xFFFFu;
        }
        result = Compare(Subtype(l.a), left, right);
    } else if (counter) {
        l.a &= ~0x000FFFF0u;  // a counter starts again while execution is off
    }
    if (!result) {
        ++counter_;
    } else if (counter) {
        l.a = (l.a & ~0x000FFFF0u) | (((right + 1u) & 0xFFFFu) << 4);
    }
}

// CT6: CC on/off switch, CE/DE ba/po range check (C0/C2/C4/C6 refused by Check).
void Exec::Switch(Line& l) {
    const unsigned sub = Subtype(l.a);
    if (counter_ != 0 && (sub < 6 || counter_ != 1)) return;
    if (sub == 6) {
        // Bit 0 of the data: execution was off the last time; bit 1: the switch.
        if (counter_ == 0) {
            if ((l.d & 1u) != 0) l.d ^= 2u;
            l.d &= ~1u;
        } else {
            l.d |= 1u;
        }
        counter_ = (l.d & 2u) != 0 ? 0 : 1;
    } else if (sub == 7) {
        if ((l.a & 1u) != 0 && counter_ > 0) --counter_;
        if (counter_ == 0) {
            const u32 addr = UsesPo(l.a) ? po_ : ba_;
            if (addr < (l.d & 0xFFFF0000u) || addr > (l.d << 16)) ++counter_;
        }
    }
}

// CT7: E0 full terminator, E2 endifs (+ else), F0 end of the code; the data's halves set ba and po when not 0.
void Exec::End(const Line& l) {
    if ((l.d & 0xFFFF0000u) != 0) {
        ba_ = l.d & 0xFFFF0000u;
        baLiteral_ = true;
    }
    if ((l.d << 16) != 0) {
        po_ = l.d << 16;
        poLiteral_ = true;
    }
    if (UsesPo(l.a)) {
        stop_ = kEnd;  // F0/FE
        return;
    }
    if (Subtype(l.a) == 0) {
        counter_ = 0;
    } else {
        const int endifs = int(l.a & 0xFFu);
        counter_ = counter_ >= endifs ? counter_ - endifs : 0;
        if ((l.a & 0x00100000u) != 0 && counter_ <= 1) counter_ ^= 1;
    }
}

// --- The code list, set from any thread and run on the guest thread --------------------------------------------

struct List {
    bool on = false;
    std::string text;
    std::vector<Code> codes;
};

std::mutex g_mutex;
std::shared_ptr<const List> g_list = std::make_shared<List>();
std::vector<std::string> g_offWhy;  // why each code of g_list was turned off while running ("" = it wasn't)
std::atomic<uint32_t> g_generation{0};
std::atomic<bool> g_set{false};

std::string Lines(const List& list, const std::vector<std::string>& off) {
    std::string out;
    for (size_t i = 0; i < list.codes.size(); ++i) {
        const Code& code = list.codes[i];
        const bool turnedOff = i < off.size() && !off[i].empty();
        out += turnedOff ? 'O' : code.state;
        out += '\t';
        out += turnedOff ? off[i] : code.detail;
        out += '\n';
    }
    return out;
}

} // namespace

std::string SetCodes(bool on, std::string_view ini) {
    g_set = true;
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_list->on == on && g_list->text == ini) return Lines(*g_list, g_offWhy);
    auto list = std::make_shared<List>();
    list->on = on;
    list->text = std::string(ini);
    list->codes = ParseIni(ini);
    unsigned ready = 0, enabled = 0;
    for (Code& code : list->codes) {
        Check(code);
        if (code.enabled) {
            ++enabled;
            if (code.state == 'R') ++ready;
        }
    }
    g_list = list;
    g_offWhy.assign(list->codes.size(), std::string());
    g_generation.fetch_add(1);
    RT_LOGF(RT_TAG_OS, "gecko: %s, %u codes, %u enabled, %u of them can run\n", on ? "on" : "off",
            unsigned(list->codes.size()), enabled, ready);
    for (const Code& code : list->codes) {
        if (code.enabled && code.state != 'R') {
            RT_LOGF(RT_TAG_OS, "gecko: \"%s\" cannot run: %s\n", code.name.c_str(), code.detail.c_str());
        }
    }
    return Lines(*g_list, g_offWhy);
}

std::string States() {
    std::lock_guard<std::mutex> lock(g_mutex);
    return Lines(*g_list, g_offWhy);
}

void RunFrame() {
    CheatsExtra::Apply();  // the built-in cheats for codes that cannot run as Gecko codes (cheats_extra.h)
    if (!Cheats::Available()) return;
    // The PC build: a Dolphin INI named by BASARA_GECKO_INI, all its enabled codes on (the launcher sets none).
    static bool s_envRead = false;
    if (!s_envRead && !g_set) {
        s_envRead = true;
        if (const char* path = std::getenv("BASARA_GECKO_INI"); path != nullptr && path[0] != '\0') {
            std::ifstream file(path, std::ios::binary);
            const std::string text((std::istreambuf_iterator<char>(file)), std::istreambuf_iterator<char>());
            SetCodes(true, text);
        }
    }
    static uint32_t s_generation = ~0u;
    static std::vector<Running> s_run;
    if (const uint32_t generation = g_generation.load(); generation != s_generation) {
        s_generation = generation;
        std::shared_ptr<const List> list;
        {
            std::lock_guard<std::mutex> lock(g_mutex);
            list = g_list;
        }
        s_run.clear();
        for (size_t i = 0; list->on && i < list->codes.size(); ++i) {
            const Code& code = list->codes[i];
            if (!code.enabled || code.state != 'R') continue;
            Running run;
            run.index = i;
            run.name = code.name;
            run.lines = code.lines;
            s_run.push_back(std::move(run));
        }
    }
    if (s_run.empty()) return;
    // The game object's place gives the heap's offset from a Wii's; codes wait until it is there.
    static u32 s_shift = ~0u;
    if (s_shift == ~0u) {
        const u32 game = Memory::Read32(kGameObjectPtr);
        if (game != kWiiGameObject && game != kWiiGameObject + 0x2000u) {
            static bool s_logged = false;
            if (!s_logged && game != 0) {
                s_logged = true;
                RT_LOGF(RT_TAG_OS, "gecko: the game object is at %08X, not where a Wii has it: codes wait\n", game);
            }
            return;
        }
        s_shift = game - kWiiGameObject;
        RT_LOGF(RT_TAG_OS, "gecko: heap %s a Wii's (+0x%X)\n", s_shift != 0 ? "moved from" : "where it is on", s_shift);
    }
    Frame frame;
    frame.shift = s_shift;
    const u32 mem1Hi = Memory::Read32(0x80003110u), mem2Hi = Memory::Read32(0x80003128u);
    if (mem1Hi > kHeapLo && mem1Hi <= 0x81800000u) frame.heapHi = mem1Hi;
    if (mem2Hi > kMem2Lo && mem2Hi <= 0x94000000u) frame.mem2Hi = mem2Hi;
    for (Running& run : s_run) {
        if (run.off) continue;
        const std::string why = Exec(run, frame).Run();
        if (!why.empty()) {
            run.off = true;
            RT_LOGF(RT_TAG_OS, "gecko: \"%s\" turned off: %s\n", run.name.c_str(), why.c_str());
            std::lock_guard<std::mutex> lock(g_mutex);
            if (g_generation.load() == s_generation && run.index < g_offWhy.size()) g_offWhy[run.index] = why;
        }
        if (frame.lines > kFrameLines) break;
    }
}

} // namespace Gecko

#ifdef __ANDROID__
namespace {
std::string JavaString(JNIEnv* env, jstring text) {
    if (text == nullptr) return {};
    const char* utf8 = env->GetStringUTFChars(text, nullptr);
    std::string out = utf8 != nullptr ? utf8 : "";
    if (utf8 != nullptr) env->ReleaseStringUTFChars(text, utf8);
    return out;
}
} // namespace

// GameActivity.nativeSetGeckoCodes: Settings > Cheats > Gecko Codes; returns Gecko::SetCodes's lines (ASCII).
extern "C" JNIEXPORT jstring JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeSetGeckoCodes(
    JNIEnv* env, jclass, jboolean on, jstring ini) {
    return env->NewStringUTF(Gecko::SetCodes(on == JNI_TRUE, JavaString(env, ini)).c_str());
}

// GameActivity.nativeGeckoStates: the codes' states now (O = turned off while running).
extern "C" JNIEXPORT jstring JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeGeckoStates(JNIEnv* env, jclass) {
    return env->NewStringUTF(Gecko::States().c_str());
}
#endif
