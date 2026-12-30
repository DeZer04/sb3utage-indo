// ---- the game's instructions ----
// proof.cpp and item.cpp: runs main.dol's own code from `pc` until it returns to `stop`. g_instead, when set, gets every address that is
// called or branched to out of the function: true = it did the work itself, on to the return address.
bool (*g_instead)(CpuContext&, uint32_t) = nullptr;
constexpr uint32_t STOP = 0x80001000u;
void Interpret(CpuContext& c, uint32_t pc, uint32_t stop = STOP) {
    uint32_t* r = c.gpr;
    for (int steps = 0; pc != stop; ++steps) {
        if (steps > 2000000) { std::printf("endless\n"); std::exit(3); }
        const uint32_t w = Memory::Read32(pc), op = w >> 26, d = w >> 21 & 31, a = w >> 16 & 31, b = w >> 11 & 31;
        const uint32_t s = uint32_t(int32_t(int16_t(w))), u = w & 0xFFFF, ea = (a ? r[a] : 0) + s;
        uint32_t next = pc + 4;
        auto cmp = [&](bool lt, bool gt) { const uint32_t f = d >> 2; c.cr = (c.cr & ~(0xFu << (28 - 4 * f))) | (lt ? 8u : gt ? 4u : 2u) << (28 - 4 * f); };
        auto rc = [&](uint32_t v) { c.cr = (c.cr & 0x0FFFFFFFu) | (int32_t(v) < 0 ? 8u : v ? 4u : 2u) << 28; };
        auto carry = [&](bool x) { c.xer = (c.xer & ~0x20000000u) | (x ? 0x20000000u : 0u); };
        switch (op) {
            case 7: r[d] = r[a] * s; break;
            case 8: { const uint64_t x = uint64_t(~r[a]) + s + 1; r[d] = uint32_t(x); carry(x >> 32); break; }
            case 10: cmp(r[a] < u, r[a] > u); break;
            case 11: cmp(int32_t(r[a]) < int32_t(s), int32_t(r[a]) > int32_t(s)); break;
            case 12: case 13: { const uint64_t x = uint64_t(r[a]) + s; r[d] = uint32_t(x); carry(x >> 32); if (op == 13) rc(r[d]); break; }
            case 14: r[d] = ea; break;
            case 15: r[d] = (a ? r[a] : 0) + (u << 16); break;
            case 16: {
                bool ok = true;
                if (!(d & 4)) { --c.ctr; ok = (c.ctr != 0) != bool(d & 2); }
                if (!(d & 16)) ok = ok && bool(c.cr >> (31 - a) & 1) == bool(d & 8);
                if (w & 1) c.lr = pc + 4;
                if (ok) next = pc + uint32_t(int32_t(int16_t(w & 0xFFFC)));
                break;
            }
            case 18: if (w & 1) c.lr = pc + 4; next = pc + (uint32_t(int32_t(w << 6) >> 6) & ~3u); break;
            case 19: if ((w >> 1 & 1023) == 193) { const uint32_t x = (c.cr >> (31 - a) ^ c.cr >> (31 - b)) & 1; c.cr = (c.cr & ~(1u << (31 - d))) | x << (31 - d); break; }
                if ((w >> 1 & 1023) != 16 || d != 20) { std::printf("op 19 at %08X\n", pc); std::exit(3); } next = c.lr; break;
            case 21: { const uint32_t sh = b, mb = w >> 6 & 31, me = w >> 1 & 31, x = sh ? r[d] << sh | r[d] >> (32 - sh) : r[d];
                const uint32_t m = mb <= me ? (0xFFFFFFFFu >> mb) & (0xFFFFFFFFu << (31 - me)) : (0xFFFFFFFFu >> mb) | (0xFFFFFFFFu << (31 - me));
                r[a] = x & m; if (w & 1) rc(r[a]); break; }
            case 24: r[a] = r[d] | u; break;
            case 32: r[d] = Memory::Read32(ea); break;
            case 33: r[d] = Memory::Read32(ea); r[a] = ea; break;
            case 34: r[d] = Memory::Read8(ea); break;
            case 35: r[d] = Memory::Read8(ea); r[a] = ea; break;
            case 36: Memory::Write32(ea, r[d]); break;
            case 37: Memory::Write32(ea, r[d]); r[a] = ea; break;
            case 38: Memory::Write8(ea, uint8_t(r[d])); break;
            case 40: r[d] = Memory::Read16(ea); break;
            case 42: r[d] = uint32_t(int32_t(int16_t(Memory::Read16(ea)))); break;
            case 44: Memory::Write16(ea, uint16_t(r[d])); break;
            case 46: for (uint32_t i = d; i < 32; ++i) r[i] = Memory::Read32(ea + 4 * (i - d)); break;
            case 47: for (uint32_t i = d; i < 32; ++i) Memory::Write32(ea + 4 * (i - d), r[i]); break;
            case 48: { const uint32_t v = Memory::Read32(ea); std::memcpy(&c.fpr[d], &v, 4); break; }
            case 52: { uint32_t v; std::memcpy(&v, &c.fpr[d], 4); Memory::Write32(ea, v); break; }
            case 31: switch (w >> 1 & 1023) {
                case 0: cmp(int32_t(r[a]) < int32_t(r[b]), int32_t(r[a]) > int32_t(r[b])); break;
                case 32: cmp(r[a] < r[b], r[a] > r[b]); break;
                case 23: r[d] = Memory::Read32((a ? r[a] : 0) + r[b]); break;
                case 55: { const uint32_t x = r[a] + r[b]; r[d] = Memory::Read32(x); r[a] = x; break; }
                case 24: r[a] = r[b] & 32 ? 0 : r[d] << (r[b] & 31); break;
                case 28: r[a] = r[d] & r[b]; if (w & 1) rc(r[a]); break;
                case 40: r[d] = r[b] - r[a]; if (w & 1) rc(r[d]); break;
                case 60: r[a] = r[d] & ~r[b]; if (w & 1) rc(r[a]); break;
                case 87: r[d] = Memory::Read8((a ? r[a] : 0) + r[b]); break;
                case 104: r[d] = 0u - r[a]; if (w & 1) rc(r[d]); break;
                case 136: { const uint64_t x = uint64_t(~r[a]) + r[b] + (c.xer >> 29 & 1); r[d] = uint32_t(x); carry(x >> 32); break; }
                case 215: Memory::Write8((a ? r[a] : 0) + r[b], uint8_t(r[d])); break;
                case 266: r[d] = r[a] + r[b]; if (w & 1) rc(r[d]); break;
                case 316: r[a] = r[d] ^ r[b]; if (w & 1) rc(r[a]); break;
                case 444: r[a] = r[d] | r[b]; if (w & 1) rc(r[a]); break;
                case 922: r[a] = uint32_t(int32_t(int16_t(r[d]))); if (w & 1) rc(r[a]); break;
                case 954: r[a] = uint32_t(int32_t(int8_t(r[d]))); if (w & 1) rc(r[a]); break;
                case 536: r[a] = r[b] & 32 ? 0 : r[d] >> (r[b] & 31); break;
                case 11: r[d] = uint32_t(uint64_t(r[a]) * r[b] >> 32); if (w & 1) rc(r[d]); break;
                case 235: r[d] = r[a] * r[b]; if (w & 1) rc(r[d]); break;
                case 339: r[d] = (w >> 16 & 31) == 8 ? c.lr : c.ctr; break;
                case 467: ((w >> 16 & 31) == 8 ? c.lr : c.ctr) = r[d]; break;
                default: std::printf("op 31/%u at %08X\n", w >> 1 & 1023, pc); std::exit(3);
            } break;
            default: std::printf("op %u at %08X\n", op, pc); std::exit(3);
        }
        if (next != pc + 4 && next != stop && g_instead != nullptr && (op == 18 || (op == 19 && (w >> 1 & 1023) == 528))) {
            if (g_instead(c, next)) next = c.lr;
        }
        pc = next;
    }
}
