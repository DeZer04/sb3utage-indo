// utage_yd_hits.inc - part of utage_roster.cpp (inside its unnamed namespace), before AirHits: what a blow does to people, for move
// sets with `rank_hits = 1` (Sanada Yukimura-den; measured in the original by the character's author, frame by frame).
//
// THE RANK OF A HIT: a hurt unit is untouchable for a while (Utage +0xE40, YD +0x129C), but in YD a hit of a HIGHER rank than the one
// that made him so goes through (0x8BA2D8: the rank is kept at +0x12A8, -1 when the time is over; refused when kept >= the ATK entry's
// +0xB4). The rank travels in the last word of our ATK entries (+0xAC): 'RK' << 16 | kind << 8 | rank + 1; -1 is the lowest one.
// kind: 1 the wind keeps him up, 2 THE POINT, 4 the push of his body and no blow, 8 carried by a shell on a path, 16 pulled back by it,
// 32 snatched at once, 0x38 + 3 = the kinds that turn the push at all.
//
// THE SWIRL (YD ATK flag3 0x200): the way of the push is not fixed at the blow; every frame it is the line from the attacker to the
// victim turned by the entry's angle (+0x98), so angles of 100 - 120 degrees carry the crowd round him and a little inwards. The game
// moves the victim as always; only the direction of that step is changed here.
// THE POINT (YD ATK flag2 0x40000000): the victim is carried in a straight line to a place before the attacker (+0x58: forward, right,
// -, height), ceil(way / speed) frames long, and stays there in the air until the next blow or the ground.
// CARRIED BY A SHELL ON A PATH (the dragon of the BASARA): the blows of its body pull the victim after its head and lift him; he
// follows with some 30 cm a frame at most, is lost when the head is 7 - 8 m away, then flies up and falls.
// PULLED BACK: the first blow throws the victim towards the head, a second one snatches him to just before it, then he slides on to the
// attacker.
bool LedRay(CpuContext* ctx, const float from[3], const float to[3], float at[3]) {
    ++g_ydNow.rays;
    return StageRay(ctx, from, to, at);
}
// A ray through the stage is what leading people costs, and it took two for each of them in every frame. So everybody asks only every
// second frame, one half of the crowd in this one, the other half in the next. The ray for a wall starts where the way was last known
// to be free and reaches a step further, so nobody gets through one between two rays; the ground between two rays goes on as it rose
// between the two before. Counted by himself and his place in the list: the same on every device of a room.
// BASARA_ROSTER_LED_EVERY=1 (tests): every frame, as the character's author does it.
bool LedEvery() {
    static const bool s_on = EnvOn("BASARA_ROSTER_LED_EVERY");
    return s_on;
}
bool LedAsks(const RosterObject& ro, YdSwirl& e) {
    const uint32_t turn = e.turn++ + static_cast<uint32_t>(&e - Yd(ro).swirl);
    return LedEvery() || (turn & 1u) == 0u;
}
// Whether a wall is in his way from e.last to x, z (at the height y). `ahead`: so much of this step further on is looked at.
bool LedWall(CpuContext* ctx, YdSwirl& e, bool ask, float x, float y, float z, float ahead) {
    if (!ask) return e.wall != 0u;
    const bool every = LedEvery();
    if (!every) ahead += 1.0f;
    const float from[3] = {every ? e.last[0] : e.seen[0], y + 80.0f, every ? e.last[2] : e.seen[1]};
    const float to[3] = {x + (x - e.last[0]) * ahead, y + 80.0f, z + (z - e.last[2]) * ahead};
    float at[3];
    e.wall = LedRay(ctx, from, to, at) ? 1u : 0u;
    if (every) return e.wall != 0u;
    if (e.wall == 0u) {
        e.seen[0] = x;
        e.seen[1] = z;
        return false;
    }
    const auto way = [&](float px, float pz) { return (px - e.seen[0]) * (px - e.seen[0]) + (pz - e.seen[1]) * (pz - e.seen[1]); };
    if (way(at[0], at[2]) < way(e.last[0], e.last[2])) {  // it stands behind him already: back to where the way was free
        e.last[0] = e.seen[0];
        e.last[2] = e.seen[1];
    }
    return true;
}
// The height of the ground under x, z, down to `depth` below y; false = none there.
bool LedGround(CpuContext* ctx, YdSwirl& e, bool ask, float x, float y, float top, float z, float depth, float& height) {
    if (ask) {
        const float up[3] = {x, top + 150.0f, z}, down[3] = {x, y - depth, z};
        float at[3];
        const bool there = LedRay(ctx, up, down, at);
        e.rise = there && e.land == 1 ? std::clamp((at[1] - e.ground) * 0.5f, -20.0f, 20.0f) : 0.0f;
        e.land = there ? 1 : 2;
        if (there) e.ground = at[1];
        height = e.ground;
    } else {
        height = e.ground + e.rise;
    }
    return e.land == 1;
}
constexpr uint32_t kRankMark = 0x524Bu;   // 'RK'
constexpr uint32_t kUntouchable = 0xE40u;  // f32: frames
constexpr uint32_t kDamage = 0x828u;       // the blow he takes in this frame

YdHurt* HurtOf(uint32_t actor, bool make) {
    YdHurt* free = nullptr;
    for (YdHurt& h : g_yd.hurt) {
        if (h.actor == actor) return &h;
        if (free == nullptr && h.actor == 0) free = &h;
    }
    if (!make || free == nullptr) return nullptr;  // full: the game's own rule for him
    *free = {actor, 0u, kNoRank};
    return free;
}
uint32_t PathHead(const RosterObject& ro) {  // the first of his live shells on a path
    for (const auto& l : ro.shells) {
        const MoveShell::More* const more = l.shell != 0u && l.spec != nullptr && l.ending < 0.0f ? MoreOf(*l.spec) : nullptr;
        if (more != nullptr && !more->path.empty() && more->pathDelay <= 0.0f && UnitLive(l.shell)) return l.shell;
    }
    return 0u;
}
void PutUnit(uint32_t unit, float x, float y, float z) {
    if (!std::isfinite(x) || !std::isfinite(y) || !std::isfinite(z)) return;
    WriteF32(unit + 0x30u, x);
    WriteF32(unit + 0x34u, y);
    WriteF32(unit + 0x38u, z);
}
void CarryFrame(CpuContext* ctx, const RosterObject& ro, YdSwirl& e) {
    if (e.down != 0u && !LedEvery()) {  // he lies there: nothing moves him any more
        PutUnit(e.victim, e.last[0], e.last[1], e.last[2]);
        return;
    }
    const bool ask = LedAsks(ro, e);
    if (e.yank > 0) {
        const float k = 1.0f / static_cast<float>(e.yank--);
        e.v[0] = (e.to[0] - e.last[0]) * k;
        e.v[1] = 3.0f;
        e.v[2] = (e.to[1] - e.last[2]) * k;
        if (e.yank == 0) {  // from here on he slides towards the attacker
            const float dx = GuestF32(ro.actor + 0x30u) - e.to[0], dz = GuestF32(ro.actor + 0x38u) - e.to[1];
            const float d = std::max(1.0f, std::sqrt(dx * dx + dz * dz));
            e.off[0] = 30.0f * dx / d;
            e.off[1] = 30.0f * dz / d;
        }
    } else if (e.pulled) {
        const float go = std::sqrt(e.off[0] * e.off[0] + e.off[1] * e.off[1]), k = go > 0.5f ? (go - 0.5f) / go : 0.0f;
        e.v[0] = e.off[0] *= k;
        e.v[1] -= 0.5f;
        e.v[2] = e.off[1] *= k;
    } else if (!e.lost) {
        const uint32_t head = PathHead(ro);
        const float hx = head != 0u ? GuestF32(head + 0x30u) : 0.0f, hz = head != 0u ? GuestF32(head + 0x38u) : 0.0f;
        const float ax = hx - e.last[0], az = hz - e.last[2];
        if (head == 0u || ax * ax + az * az > 750.0f * 750.0f) {
            const SinCos his = GameSinCos(HeadingAt(ro.actor));
            e.lost = 1u;
            e.v[0] = -6.0f * his.s;
            e.v[1] = head != 0u ? 15.0f : e.v[1];
            e.v[2] = -6.0f * his.c;
        } else {
            e.off[0] *= 0.98f;  // they hang on the body itself after a second or so (the original: 1.5 m from its nearest point, at its height)
            e.off[1] *= 0.98f;
            e.v[0] = (ax + e.off[0]) * 0.12f;
            e.v[1] = std::clamp((GuestF32(head + 0x34u) - 60.0f - e.last[1]) * 0.12f, -22.0f, 15.0f);
            e.v[2] = (az + e.off[1]) * 0.12f;
            const float go = std::sqrt(e.v[0] * e.v[0] + e.v[2] * e.v[2]);
            const float most = 30.0f + 1.3f * static_cast<float>(e.victim * 2654435761u >> 29);  // not all alike: some stay on it to the end
            if (go > most) {
                e.v[0] *= most / go;
                e.v[2] *= most / go;
            }
        }
    } else {
        e.v[1] -= 0.55f;
    }
    float x = e.last[0] + e.v[0], y = e.last[1] + e.v[1], z = e.last[2] + e.v[2];
    if (!e.pulled && LedWall(ctx, e, ask, x, y, z, 2.0f)) {  // a wall (none on the way back: the dragon has carried them over it)
        x = e.last[0];
        z = e.last[2];
    }
    if (!ask && e.land == 0) y = std::max(y, e.last[1]);  // where the ground is isn't known yet: not down
    const float clear = e.lost ? 0.0f : 30.0f;  // carried along just over the ground: touching it would end the state of the blow
    float ground = 0.0f;
    const bool floor = LedGround(ctx, e, ask, x, y, std::max(y, e.last[1]), z, 60.0f, ground) && y <= ground + clear;
    if (floor) y = ground + clear;
    PutUnit(e.victim, x, y, z);
    e.last[0] = x;
    e.last[1] = y;
    e.last[2] = z;
    if (floor && e.lost) {  // down again: he lies there (the game would let him slide on with the speed of the blow)
        e.down = 1u;
        e.v[0] = e.v[1] = e.v[2] = 0.0f;
        e.off[0] = e.off[1] = 0.0f;
    }
}
void SwirlHit(CpuContext* ctx, const RosterObject& ro, uint32_t victim, uint32_t atk, uint32_t kind) {
    YdSwirl* to = nullptr;
    for (YdSwirl& e : Yd(ro).swirl) {
        if (e.victim == victim) to = &e;
    }
    if (kind == 0u) {
        if (to != nullptr && to->left < 0) *to = {};  // on his way to a point: only a new state ends it (blows for the ground do nothing up there)
        return;
    }
    for (YdSwirl& e : Yd(ro).swirl) {
        if (to == nullptr && e.victim == 0) to = &e;
    }
    if (to == nullptr) return;
    const auto begin = [&](YdSwirl& e) {
        e = {};
        e.victim = victim;
        e.kind = Guest32(victim);
        for (uint32_t i = 0; i < 3u; ++i) e.last[i] = GuestF32(victim + 0x30u + 4u * i);
        e.seen[0] = e.last[0];
        e.seen[1] = e.last[2];
    };
    const uint32_t head = (kind & 24u) != 0u ? PathHead(ro) : 0u;
    if ((kind & 16u) != 0u) {
        if (head == 0u) return;
        const bool snatch = (kind & 32u) != 0u || (to->victim == victim && to->pulled != 0u);
        begin(*to);
        to->carried = to->lost = to->pulled = 1u;
        const float x = GuestF32(head + 0x30u) - to->last[0], z = GuestF32(head + 0x38u) - to->last[2], d = std::max(1.0f, std::sqrt(x * x + z * z));
        if (snatch) {  // 1.4 m of the way are left (measured: 80 - 370 cm)
            const float k = std::max(0.0f, d - 140.0f) / d;
            to->to[0] = to->last[0] + x * k;
            to->to[1] = to->last[2] + z * k;
            to->yank = 2;
        } else {
            to->off[0] = 26.0f * x / d;
            to->off[1] = 26.0f * z / d;
            to->v[1] = 12.0f;
        }
        return;
    }
    if ((kind & 8u) != 0u) {
        if (head == 0u || (to->victim == victim && to->carried != 0u && to->down == 0u)) return;
        begin(*to);
        to->carried = 1u;
        const float x = to->last[0] - GuestF32(head + 0x30u), z = to->last[2] - GuestF32(head + 0x38u), d = std::sqrt(x * x + z * z);
        const float k = d > 250.0f ? 250.0f / d : 1.0f;
        to->off[0] = x * k;
        to->off[1] = z * k;
        return;
    }
    begin(*to);
    to->angle = GuestF32(atk + 0x98u);
    if ((kind & 1u) != 0u) {  // the wind also keeps him up: the entry's own lift and fall, for the ground (+0x70) or in the air (+0x78)
        const float up[3] = {to->last[0], to->last[1] + 100.0f, to->last[2]}, down[3] = {to->last[0], to->last[1] - 15.0f, to->last[2]};
        float at[3];
        const uint32_t part = LedRay(ctx, up, down, at) ? 0x70u : 0x78u;
        to->v[1] = GuestF32(atk + part);
        to->fall = GuestF32(atk + part + 4u);
    }
    if ((kind & 2u) != 0u) {
        const SinCos his = GameSinCos(HeadingAt(ro.actor));
        const auto part = [&](uint32_t k) { return static_cast<float>(static_cast<int32_t>(Guest32(atk + 0x58u + 4u * k))); };
        const float f = part(0), w = part(1);
        to->goal[0] = GuestF32(ro.actor + 0x30u) + his.s * f + his.c * w;
        to->goal[1] = GuestF32(ro.actor + 0x34u) + part(3);
        to->goal[2] = GuestF32(ro.actor + 0x38u) + his.c * f - his.s * w;
        const float dx = to->goal[0] - to->last[0], dz = to->goal[2] - to->last[2], v = std::max(1.0f, GuestF32(atk + 0x68u));
        to->left = static_cast<int>(std::clamp(std::ceil(std::sqrt(dx * dx + dz * dz) / v), 1.0f, 30.0f));
    }
}
void SwirlFrame(CpuContext* ctx, const RosterObject& ro) {
    for (YdSwirl& e : Yd(ro).swirl) {
        if (e.victim == 0) continue;
        ++g_ydNow.led;
        if (!UnitAlive(e.victim, 0xE44u) || Guest32(e.victim) != e.kind) {
            e = {};
            continue;
        }
        const int state = Guest8(e.victim + 0x1Au);
        // 40 - 42 are the guard of a general, but blows in the air for a soldier, and for a general too while he plays a motion of the
        // hurt banks 1 and 5 (his guard is bank 0)
        const uint32_t bank = state >= 40 && state <= 42 ? static_cast<uint32_t>(Guest16(e.victim + 0x344u)) >> 8 : 0u;
        const bool hurt = state > 30 && (state < 40 || state > 42 || bank == 1u || bank == 5u) && state < 80;
        if (e.waited < 4) {  // the state of the blow before goes on for a frame or two
            ++e.waited;
            if (hurt) e.state = state;
        } else if (e.carried && hurt) {
            e.state = state;
        } else if (e.state < 0 || state != e.state) {
            e = {};
            continue;
        }
        if (e.carried) {
            if (e.state >= 0) CarryFrame(ctx, ro, e);
            continue;
        }
        const float p[3] = {GuestF32(e.victim + 0x30u), GuestF32(e.victim + 0x34u), GuestF32(e.victim + 0x38u)};
        float at[3];
        if (e.left >= 0) {
            if (e.state < 0 || (p[0] == e.last[0] && p[1] == e.last[1] && p[2] == e.last[2])) continue;
            float x = e.last[0], y = p[1], z = e.last[2];
            if (e.left > 0) {
                const float k = 1.0f / static_cast<float>(e.left--);
                x += (e.goal[0] - x) * k;
                y = e.last[1] + (e.goal[1] - e.last[1]) * k;
                z += (e.goal[2] - z) * k;
                const float from[3] = {e.last[0], y + 80.0f, e.last[2]}, to[3] = {x + (x - e.last[0]) * .3f, y + 80.0f, z + (z - e.last[2]) * .3f};
                if (LedRay(ctx, from, to, at)) {  // a wall: he stays before it
                    x = e.last[0];
                    z = e.last[2];
                    e.left = 0;
                }
            }
            PutUnit(e.victim, x, y, z);
            e.last[0] = x;
            e.last[1] = y;
            e.last[2] = z;
            continue;
        }
        const float sx = p[0] - e.last[0], sz = p[2] - e.last[2], step = std::sqrt(sx * sx + sz * sz);
        const float rx = e.last[0] - GuestF32(ro.actor + 0x30u), rz = e.last[2] - GuestF32(ro.actor + 0x38u), r = std::sqrt(rx * rx + rz * rz);
        if (e.state >= 0 && step > 0.05f && step < 150.0f && r > 1.0f) {
            const SinCos t = GameSinCos(e.angle * 3.14159265f / 180.0f);
            const float x = e.last[0] + step * (rx * t.c + rz * t.s) / r, z = e.last[2] + step * (rz * t.c - rx * t.s) / r;
            const bool ask = LedAsks(ro, e);
            const float was[2] = {e.last[0], e.last[2]};
            float ground = 0.0f;
            if (LedWall(ctx, e, ask, x, p[1], z, .3f)) {  // the game's own step stays
                if (e.last[0] != was[0] || e.last[2] != was[1]) {
                    PutUnit(e.victim, e.last[0], p[1], e.last[2]);
                } else {
                    e.seen[0] = p[0];
                    e.seen[1] = p[2];
                }
            } else if (e.fall > 0.0f) {
                const float y = e.last[1] + e.v[1];
                e.v[1] -= e.fall;
                const bool floor = LedGround(ctx, e, ask, x, y, std::max(y, e.last[1]), z, LedEvery() ? 5.0f : 60.0f, ground) && y <= ground;
                if (floor) e.v[1] = 0.0f;
                PutUnit(e.victim, x, floor ? ground : y, z);
            } else {
                const bool there = LedGround(ctx, e, ask, x, p[1], p[1], z, 300.0f, ground) && (p[1] < ground || std::fabs(p[1] - e.last[1]) < 0.5f * step + 1.0f);
                PutUnit(e.victim, x, there ? ground : p[1], z);
            }
        } else {  // the game's own way, with its own walls
            e.seen[0] = p[0];
            e.seen[1] = p[2];
        }
        for (uint32_t i = 0; i < 3u; ++i) e.last[i] = GuestF32(e.victim + 0x30u + 4u * i);
    }
}

// Twice a frame: for the crowd while he is updated, for everybody else (generals, heroes) at the head of the frame. The hero classes
// are updated before him and have taken the blow by then.
void RankHits(CpuContext* ctx, const RosterObject& ro, bool crowd) {
    if (crowd) {
        g_ydNow = {};
        const auto from = std::chrono::steady_clock::now();
        SwirlFrame(ctx, ro);
        if (g_ydNow.led != 0u) {
            const auto us = std::chrono::duration_cast<std::chrono::microseconds>(std::chrono::steady_clock::now() - from).count();
            g_ydMost = {std::max(g_ydMost.led, g_ydNow.led), std::max(g_ydMost.rays, g_ydNow.rays), std::max(g_ydMost.us, static_cast<uint32_t>(us))};
        }
        if (g_yd.biteFrame != g_frameNo) ++g_yd.biteClock;
        g_yd.biteFrame = g_frameNo;
    }
    bool ranked = false;  // somebody is in the list at all
    for (YdHurt& h : g_yd.hurt) {
        if (h.actor != 0 && !UnitAlive(h.actor, 0xE44u)) h = {};
        ranked = ranked || h.actor != 0;
    }
    const uint32_t system = Guest32(kUnitSystemPtr);
    for (uint32_t info = system != 0 ? Guest32(system + 0x20u + 0x18u * 10u + 0xCu) : 0u, n = 0; info != 0 && n < 4096; ++n, info = Guest32(info + 0xCu)) {
        const uint32_t actor = Guest32(info + 0x1C0u);
        if (actor == 0 || actor == ro.actor || ((Guest32(info + 0x24Cu) & 7u) == 4u) != crowd || !Memory::Contains(actor, 0xE44u)) continue;
        const float safe = GuestF32(actor + kUntouchable);
        const uint32_t dmg = Guest32(actor + kDamage);
        const bool hit = dmg != 0 && Memory::Contains(dmg, 0xC0u) && Guest8(dmg + 0x25u) != 0;
        if (!hit) {
            YdHurt* const h = safe > 0.0f || !ranked ? nullptr : HurtOf(actor, false);
            if (h != nullptr) {
                h->rank = kNoRank;
                if (static_cast<int32_t>(g_yd.biteClock - h->nextBite) >= 0) *h = {};
            }
            continue;
        }
        const uint32_t atk = Guest32(dmg + 0x94u);
        const uint32_t word = atk != 0 && Memory::Contains(atk, 0xB0u) ? Guest32(atk + 0xACu) : 0u;
        if ((word >> 16) != kRankMark) {  // not one of ours: the game's rule
            if (!(safe > 0.0f)) SwirlHit(ctx, ro, actor, atk, 0u);
            continue;
        }
        const uint32_t kind = word >> 8 & 0xFFu;
        if ((kind & 4u) != 0u) continue;  // the push of his body (entry 0), no blow
        const int rank = static_cast<int>(word & 0xFFu) - 1;
        YdHurt* const h = HurtOf(actor, !(safe > 0.0f));
        if (safe > 0.0f) {
            if (h == nullptr || h->rank == kNoRank || h->rank >= rank) continue;
            WriteF32(actor + kUntouchable, 0.0f);
        }
        if (h != nullptr) h->rank = rank;
        // A PUSH THAT BITES NOW AND THEN (+0x4C = entries to the bite's own one, 0, frames between two bites): the game keeps one blow per
        // victim and frame, so a damaging attack inside a shape that pushes every other frame would hardly ever land
        if (const uint32_t bite = Guest32(atk + 0x4Cu); bite != 0u && h != nullptr && static_cast<int32_t>(g_yd.biteClock - h->nextBite) >= 0) {
            const uint32_t entry = atk + static_cast<uint32_t>(static_cast<int32_t>(bite) >> 16) * 0xB0u;
            if (Memory::Contains(entry, 0xB0u)) {
                h->nextBite = g_yd.biteClock + (bite & 0xFFu);
                Memory::Write32(dmg + 0x94u, entry);
                Memory::Write32(dmg + 0x50u, Guest32(entry + 0x10u));
                Memory::Write32(dmg + 0xB4u, Guest32(entry + 0x10u));
                Memory::Write32(dmg + 0xBCu, Guest32(entry + 0x14u));
            }
        }
        if (Guest32(dmg + 0x90u) == ro.actor || (kind & 3u) == 0u) SwirlHit(ctx, ro, actor, atk, kind & 59u);
    }
}
