// utage_roster_shell.inc - part of utage_roster.cpp (inside its namespace): what MoveShell::More adds to a shell.
// Taken over from the Yukimura-den characters: their shells keep to the
// ground, fall and stand, remember where they ended, follow a path, take a struck man along, show a weapon model where they are.
// Every word is opt-in: MoreOf() answers nothing for a shell without one, and nothing here runs for it. In a session all of it
// waits for the next kSimVersion (NetplayCompat::CourseMayDiffer): a 1.0.9 passes over the words, and the shells would fly apart.
// Rotations are made of products and square roots only: the angles of the host's libm are not the same on every device.
void ShellSetRow(CpuContext* ctx, uint32_t s, int row);
uint32_t WorldLook(CpuContext* ctx, RosterObject& ro, int row, uint32_t mask, int eco, int life, const float* pos, const float* turn = nullptr);
uint32_t MarkInfo(uint32_t victim, uint32_t mySide);
uint32_t MySide(const RosterObject& ro);

const MoveShell::More* MoreOf(const MoveShell& sh) {
    return sh.more.any && NetplayCompat::CourseMayDiffer() ? &sh.more : nullptr;
}

// What the running shells of these words leave behind, one per player. Beside RosterObject, whose members a save state counts;
// a state keeps it behind everything else, and only when something is in it.
struct ShellPlace {  // mark_end: where a shell stopped, its end look, the shell that still stands there (0 = only a point)
    int set = 0;     // 0 = free
    uint32_t order = 0, look = 0, shell = 0;
    float pos[3] = {};
};
struct ShellDragged {  // drag: who goes along with which shell
    uint32_t victim = 0, shell = 0;
};
struct ShellWeapon {  // weapon: a sub-model of his that stands in the world, and what it goes back to
    uint32_t sub = 0, parent = 0, joint = 0, parts = 0, flags = 0;
    float at[7] = {};  // its place and rotation on the parent
};
struct ShellLeft {
    uint32_t order = 0;  // of the last place
    ShellPlace places[24];
    ShellDragged dragged[64];
    ShellWeapon weapons[12];
    bool Any() const {
        return std::any_of(std::begin(places), std::end(places), [](const ShellPlace& p) { return p.set != 0; }) ||
               std::any_of(std::begin(dragged), std::end(dragged), [](const ShellDragged& d) { return d.victim != 0; }) ||
               std::any_of(std::begin(weapons), std::end(weapons), [](const ShellWeapon& w) { return w.sub != 0; });
    }
};
ShellLeft g_shellLeft[2];
ShellLeft& Left(const RosterObject& ro) { return g_shellLeft[&ro == &g_rosterObjects[1] ? 1 : 0]; }

// The game's own ray against the stage (0x8006B368 with a result object of 0x80099DE0, the place at +0x80), for the kinds of
// ground and walls 0x80148874 asks for.
bool StageRay(CpuContext* ctx, const float from[3], const float to[3], float at[3]) {
    constexpr uint32_t kResult = 0x80099DE0u, kResultEnd = 0x8002C3ECu, kRay = 0x8006B368u, kStage = 0x151500u;
    const StackBytes room(ctx, 0xE0u);  // two vectors, then the result (0xB0 bytes in the game's own frames)
    if (room.at == 0 || !Memory::Contains(room.at - 0x400u, 0x4E0u)) return false;
    for (uint32_t i = 0; i < 3u; ++i) {
        if (!std::isfinite(from[i]) || !std::isfinite(to[i])) return false;
        WriteF32(room.at + 4u * i, from[i]);
        WriteF32(room.at + 0x10u + 4u * i, to[i]);
    }
    WriteF32(room.at + 0xCu, 1.0f);
    WriteF32(room.at + 0x1Cu, 1.0f);
    const uint32_t result = room.at + 0x20u;
    Call(room.ctx, kResult, {result});
    const bool there = (Call(room.ctx, kRay, {result, room.at, room.at + 0x10u, kStage}) & 0xFFu) != 0;
    for (uint32_t i = 0; there && i < 3u; ++i) at[i] = GuestF32(result + 0x80u + 4u * i);
    Call(room.ctx, kResultEnd, {result, 0xFFFFFFFFu});
    return there && std::isfinite(at[0]) && std::isfinite(at[1]) && std::isfinite(at[2]);
}

// ---- turns ----
void QuatTimes(const float a[4], const float b[4], float out[4]) {  // a * b (x, y, z, w)
    const float r[4] = {a[3] * b[0] + a[0] * b[3] + a[1] * b[2] - a[2] * b[1], a[3] * b[1] - a[0] * b[2] + a[1] * b[3] + a[2] * b[0],
                        a[3] * b[2] + a[0] * b[1] - a[1] * b[0] + a[2] * b[3], a[3] * b[3] - a[0] * b[0] - a[1] * b[1] - a[2] * b[2]};
    std::copy(std::begin(r), std::end(r), out);
}
void HeadingOf(uint32_t unit, float out[4]) {  // only its turn about the up axis
    const float y = GuestF32(unit + 0x44u), w = GuestF32(unit + 0x4Cu), n = std::sqrt(y * y + w * w);
    out[0] = out[2] = 0.0f;
    out[1] = n > 0.0001f ? y / n : 0.0f;
    out[3] = n > 0.0001f ? w / n : 1.0f;
}
// The turn about one axis (0 = x, 1 = y) by an angle whose cosine and sine are known.
void QuatAbout(int axis, float c, float s, float out[4]) {
    out[0] = out[1] = out[2] = 0.0f;
    out[axis] = std::copysign(std::sqrt(std::max(0.0f, 0.5f * (1.0f - c))), s);
    out[3] = std::sqrt(std::max(0.0f, 0.5f * (1.0f + c)));
}
// turn_look: the shell itself turned by its place in the fan, its rotation times (0, sin, 0, cos)
void ShellYaw(uint32_t s, float deg) {
    const auto [sn, c] = GameSinCos(deg * 3.14159265f / 360.0f);
    const float l[4] = {0.0f, sn, 0.0f, c};
    float q[4];
    for (uint32_t i = 0; i < 4u; ++i) q[i] = GuestF32(s + 0x40u + 4u * i);
    QuatTimes(q, l, q);
    for (uint32_t i = 0; i < 4u; ++i) WriteF32(s + 0x40u + 4u * i, q[i]);
}

// ---- the places (mark_end / from_mark) ----
bool Landed(const RosterObject::LiveShell& l, const MoveShell::More& more) { return more.drop > 0.0f && l.vel[1] == 0.0f; }
// Used up: its look plays its own end, a shell that stands there goes.
void DropPlace(CpuContext* ctx, RosterObject& ro, ShellPlace& p) {
    for (auto& t : ro.timed) {
        if (p.look == 0 || t.eff != p.look) continue;
        EndEffect(ctx, t.eff);
        t.eff = 0;
    }
    for (auto& l : ro.shells) {
        if (p.shell == 0 || l.shell != p.shell) continue;
        if (UnitLive(l.shell)) CallVt(ctx, l.shell, 0x38u, {l.shell});
        l = {};
    }
    p = {};
}
void MarkPlace(CpuContext* ctx, RosterObject& ro, int set, const float pos[3], uint32_t look, uint32_t shell) {
    ShellLeft& left = Left(ro);
    ShellPlace* to = &left.places[0];
    for (auto& p : left.places) {
        if (p.set == 0) {
            to = &p;
            break;
        }
        if (p.order < to->order) to = &p;
    }
    if (to->set != 0) DropPlace(ctx, ro, *to);  // full: the oldest goes
    *to = {set, ++left.order, look, shell, {pos[0], pos[1], pos[2]}};
}
// The places of a set, the first that was remembered first.
std::vector<ShellPlace*> PlacesOf(const RosterObject& ro, int set) {
    std::vector<ShellPlace*> v;
    for (auto& p : Left(ro).places) {
        if (set != 0 && p.set == set) v.push_back(&p);
    }
    std::sort(v.begin(), v.end(), [](const ShellPlace* a, const ShellPlace* b) { return a->order < b->order; });
    return v;
}

// ---- drop ----
// Where a falling shell lands under `pos`. False: a wall stands between him and that place, it isn't fired.
bool DropFloor(CpuContext* ctx, const RosterObject& ro, const float pos[3], float& floor) {
    const float his[3] = {GuestF32(ro.actor + 0x30u), GuestF32(ro.actor + 0x34u), GuestF32(ro.actor + 0x38u)};
    const float eye[3] = {his[0], his[1] + 100.0f, his[2]}, there[3] = {pos[0], his[1] + 100.0f, pos[2]};
    const float up[3] = {pos[0], his[1] + 400.0f, pos[2]}, down[3] = {pos[0], his[1] - 1000.0f, pos[2]};
    float at[3];
    if (StageRay(ctx, eye, there, at)) return false;
    floor = StageRay(ctx, up, down, at) ? at[1] : his[1];
    return true;
}
// end_link: a look from the last place of the same set to `pos`, turned that way and stretched to the distance.
void EndLink(CpuContext* ctx, RosterObject& ro, const MoveShell::More& m, const float pos[3]) {
    const auto places = PlacesOf(ro, m.linkRow >= 0 ? m.markEnd : 0);
    if (places.empty()) return;
    const float* from = places.back()->pos;
    const float v[3] = {pos[0] - from[0], pos[1] - from[1], pos[2] - from[2]}, flat = std::sqrt(v[0] * v[0] + v[2] * v[2]);
    const float length = std::sqrt(flat * flat + v[1] * v[1]), at[3] = {from[0], from[1] + m.linkUp, from[2]};
    if (!(length > 1.0f)) return;
    float his[4], yaw[4] = {0.0f, 0.0f, 0.0f, 1.0f}, pitch[4], turn[4];
    HeadingOf(ro.actor, his);
    his[1] = -his[1];
    if (flat > 0.0f) QuatAbout(1, v[2] / flat, v[0] / flat, yaw);
    QuatAbout(0, flat / length, -v[1] / length, pitch);
    QuatTimes(his, yaw, turn);
    QuatTimes(turn, pitch, turn);
    const uint32_t eff = WorldLook(ctx, ro, m.linkRow, m.linkMask, m.linkEco, m.linkLife, at, turn);
    if (eff != 0 && Memory::Contains(eff + 0x50u, 12u)) WriteF32(eff + 0x58u, length / m.linkLength);
}
// The look of its end: end_effect's `up` and `rotate`, and with turn_look the shell's own heading.
uint32_t EndLookOf(CpuContext* ctx, RosterObject& ro, const MoveShell& sh, uint32_t shell, const float pos[3]) {
    if (sh.endRow < 0) return 0;
    const float at[3] = {pos[0], pos[1] + sh.more.endUp, pos[2]};
    float turn[4], l[4];
    RotateQuat(sh.more.endRotate, turn);
    if (sh.more.turnLook) {
        float his[4];
        HeadingOf(ro.actor, his);
        his[1] = -his[1];
        HeadingOf(shell, l);
        QuatTimes(his, l, l);
        QuatTimes(l, turn, turn);
    }
    return WorldLook(ctx, ro, sh.endRow, sh.endMask, sh.endEco, sh.endLife, at, turn);
}

// ---- drag ----
// Whoever went along with a shell that is gone, or with the one that had `shell`'s address before: his place in the list is free again.
void DragForget(const RosterObject& ro, uint32_t shell) {
    for (auto& d : Left(ro).dragged) {
        if (d.victim == 0) continue;
        const bool flies = d.shell != shell && std::any_of(std::begin(ro.shells), std::end(ro.shells), [&](const RosterObject::LiveShell& l) {
            const MoveShell::More* const more = l.shell == d.shell && l.spec != nullptr ? MoreOf(*l.spec) : nullptr;
            return more != nullptr && !more->drag.empty();
        });
        if (!flies) d = {};
    }
}
void DragHit(const RosterObject& ro, uint32_t shell, uint32_t victim) {  // from the damage code: no spawns here
    const MoveShell::More* more = nullptr;
    for (const auto& l : ro.shells) {
        if (l.shell == shell && shell != 0 && l.spec != nullptr) more = MoreOf(*l.spec);
    }
    const uint32_t info = more != nullptr && !more->drag.empty() ? MarkInfo(victim, MySide(ro)) : 0u;
    if (info == 0) return;
    const uint32_t actor = Guest32(info + 0x1C0u);
    if (actor == 0 || actor == ro.actor || !Memory::Contains(actor, 0x8E0u)) return;
    DragForget(ro, 0u);
    ShellDragged* to = nullptr;
    for (auto& d : Left(ro).dragged) {
        if (d.victim == actor) {
            to = &d;
            break;
        }
        if (to == nullptr && d.victim == 0) to = &d;
    }
    if (to == nullptr || (to->victim == actor && to->shell == shell)) return;
    *to = {actor, shell};
    RT_LOGF(RT_TAG_MOD, "roster: %s %s shell %08X takes %08X along (state %u)\n", g_chars[ro.character].key.c_str(), Stamp().c_str(), shell,
            actor, Guest8(actor + 0x1Au));
}
// The shell's way of this frame, for everyone it has taken: on the ground, up to a wall.
void DragAlong(CpuContext* ctx, const RosterObject& ro, uint32_t shell, const MoveShell::More& more, float wayX, float wayZ) {
    for (auto& d : Left(ro).dragged) {
        if (d.victim == 0 || d.shell != shell) continue;
        const uint32_t info = MarkInfo(d.victim, MySide(ro)), alive = info != 0 && Memory::Contains(d.victim, 0x8E0u) ? Guest32(d.victim + 4u) >> 29 : 0u;
        if (alive != 1u && alive != 2u) {  // (cUnit: 1 new, 2 alive) gone: his memory may be another's by now
            d = {};
            continue;
        }
        if (std::find(more.drag.begin(), more.drag.end(), static_cast<int>(Guest8(d.victim + 0x1Au))) == more.drag.end()) continue;
        const float p[3] = {GuestF32(d.victim + 0x30u), GuestF32(d.victim + 0x34u), GuestF32(d.victim + 0x38u)};
        const float from[3] = {p[0], p[1] + 80.0f, p[2]}, to[3] = {p[0] + wayX * 1.3f, p[1] + 80.0f, p[2] + wayZ * 1.3f};
        float at[3];
        if (StageRay(ctx, from, to, at)) continue;  // a wall
        const float up[3] = {p[0] + wayX, p[1] + 150.0f, p[2] + wayZ}, down[3] = {up[0], p[1] - 300.0f, up[2]};
        WriteF32(d.victim + 0x30u, up[0]);
        WriteF32(d.victim + 0x38u, up[2]);
        if (StageRay(ctx, up, down, at)) WriteF32(d.victim + 0x34u, at[1]);
    }
}

// ---- path ----
// From the place it was fired at (kept in `vel`, which such a shell does not use), in the heading of that moment (q0): a curve
// through the points, its rotation between theirs.
void PathPlace(const RosterObject::LiveShell& l, const MoveShell::More& m, float pos[3]) {
    const auto& k = m.path;  // two points at least, their frames rise (ParseShellMore)
    const float t = std::max(0.0f, l.t - m.pathDelay);
    size_t i = 0;
    while (i + 2 < k.size() && t >= k[i + 1][0]) ++i;
    const auto &a = k[i], &b = k[i + 1], &z = k[i > 0 ? i - 1 : 0], &c = k[std::min(i + 2, k.size() - 1)];
    const float u = std::clamp((t - a[0]) / (b[0] - a[0]), 0.0f, 1.0f), u2 = u * u, u3 = u2 * u;
    float v[3], r[4], dot = 0.0f, length = 0.0f;
    for (size_t n = 0; n < 3; ++n) {
        v[n] = 0.5f * (2.0f * a[n + 1] + (b[n + 1] - z[n + 1]) * u + (2.0f * z[n + 1] - 5.0f * a[n + 1] + 4.0f * b[n + 1] - c[n + 1]) * u2 +
                       (3.0f * a[n + 1] - z[n + 1] - 3.0f * b[n + 1] + c[n + 1]) * u3);
    }
    for (size_t n = 0; n < 4; ++n) dot += a[n + 4] * b[n + 4];
    for (size_t n = 0; n < 4; ++n) {
        r[n] = a[n + 4] * (1.0f - u) + b[n + 4] * (dot < 0.0f ? -u : u);
        length += r[n] * r[n];
    }
    length = std::sqrt(length);
    for (size_t n = 0; n < 4; ++n) r[n] = length > 0.0001f ? r[n] / length : n == 3 ? 1.0f : 0.0f;
    const float* q = l.q0;
    const float tx = 2.0f * (q[1] * v[2] - q[2] * v[1]), ty = 2.0f * (q[2] * v[0] - q[0] * v[2]), tz = 2.0f * (q[0] * v[1] - q[1] * v[0]);
    pos[0] = l.vel[0] + v[0] + q[3] * tx + (q[1] * tz - q[2] * ty);
    pos[1] = l.vel[1] + v[1] + q[3] * ty + (q[2] * tx - q[0] * tz);
    pos[2] = l.vel[2] + v[2] + q[3] * tz + (q[0] * ty - q[1] * tx);
    QuatTimes(q, r, r);
    for (uint32_t n = 0; n < 3u; ++n) WriteF32(l.shell + 0x30u + 4u * n, pos[n]);
    for (uint32_t n = 0; n < 4u; ++n) WriteF32(l.shell + 0x40u + 4u * n, r[n]);
}
// se_every / rehit / rows, between the frames `was` and l.t of its life. The shells of a tail (path_delay) don't strike at the same
// moment: theirs come three times their delay earlier.
void ShellAgain(CpuContext* ctx, RosterObject& ro, const RosterObject::LiveShell& l, const MoveShell::More& m, float was) {
    const MoveShell& sh = *l.spec;
    const auto step = [&](float every, float at) { return every > 0.0f ? static_cast<int>((at + 3.0f * m.pathDelay) / every) : 0; };
    if (sh.se >= 0 && step(m.seEvery, l.t) != step(m.seEvery, was)) RosterSe(ctx, ro, sh.se, "shell");
    if (m.rehit <= 0.0f && m.rows.empty()) return;
    int now = -1, before = -1;
    for (size_t i = 0; i < m.rows.size(); ++i) {
        if (l.t >= m.rows[i][0]) now = static_cast<int>(i);
        if (was >= m.rows[i][0]) before = static_cast<int>(i);
    }
    if (now == before && step(m.rehit, l.t) == step(m.rehit, was)) return;
    const bool hero = l.hero && sh.heroRow >= 0;
    const int row = now >= 0 ? static_cast<int>(m.rows[static_cast<size_t>(now)][1]) : hero ? sh.heroRow : sh.row;
    const int row2 = now >= 0 ? static_cast<int>(m.rows[static_cast<size_t>(now)][2]) : hero ? sh.heroRow2 : sh.row2;
    const uint32_t atk = Guest32(l.shell + kAttackObject);
    if (atk == 0) return;
    if (row >= 0) {
        ShellSetRow(ctx, l.shell, row);
        if (row2 > 0) Call(ctx, kAttackStart, {atk, static_cast<uint32_t>(row2), 0xFFFFFFFFu, 0xFFFFFFFFu});
    } else if (now != before) {
        Call(ctx, kAttackEndAll, {atk});
    }
}

// ---- each frame, after its own step (ShellsFrame). True: it ends here and now. ----
bool MoreStep(CpuContext* ctx, RosterObject& ro, RosterObject::LiveShell& l, const MoveShell::More& m, const float before[3], float pos[3], float dt) {
    const uint32_t s = l.shell;
    const bool onPath = !m.path.empty();
    bool over = false;
    if (onPath) PathPlace(l, m, pos);
    ShellAgain(ctx, ro, l, m, l.t - dt);
    if (m.drop > 0.0f) {
        if (!Landed(l, m) && pos[1] <= l.floor) {  // it stands there until its life ends or its place is used up
            pos[1] = l.floor;
            WriteF32(s + 0x34u, pos[1]);
            l.vel[1] = 0.0f;
            const uint32_t look = EndLookOf(ctx, ro, *l.spec, s, pos);
            EndLink(ctx, ro, m, pos);
            if (m.markEnd > 0) MarkPlace(ctx, ro, m.markEnd, pos, look, s);
            RT_LOGF(RT_TAG_MOD, "roster: %s %s shell %08X landed at %.0f %.0f %.0f (he stands at %.0f), look %08X\n", g_chars[ro.character].key.c_str(),
                    Stamp().c_str(), s, pos[0], pos[1], pos[2], GuestF32(ro.actor + 0x34u), look);
        }
    } else if (m.ground) {
        const float back[3] = {before[0], before[1] + 60.0f, before[2]}, ahead[3] = {pos[0], back[1] + m.groundUp * 0.5f, pos[2]};
        float at[3];
        if (StageRay(ctx, back, ahead, at)) {  // a wall: it ends before it
            pos[0] = back[0];
            pos[2] = back[2];
            WriteF32(s + 0x30u, pos[0]);
            WriteF32(s + 0x38u, pos[2]);
            over = true;
        }
        const float up[3] = {pos[0], pos[1] + m.groundUp, pos[2]}, down[3] = {pos[0], pos[1] - m.groundDown, pos[2]};
        if (StageRay(ctx, up, down, at)) {
            pos[1] = m.groundFall > 0.0f ? std::max(at[1], pos[1] - m.groundFall * dt) : at[1];
            WriteF32(s + 0x34u, pos[1]);
        }
    }
    if (!m.drag.empty() && !onPath) DragAlong(ctx, ro, s, m, pos[0] - before[0], pos[2] - before[2]);
    if (m.stopOnHit) {
        over = over || std::any_of(std::begin(g_trackedShells), std::end(g_trackedShells), [&](const TrackedShell& t) { return t.shell == s && t.hits > 0; });
    }
    return over;
}

// ---- weapon ----
// A sub-model of his in slot N (an extra_weapons slot or a blade the host class made) stands where such a shell is: without a parent
// (+0x20), every part drawn; when no shell holds it any more it hangs on him as before. The class hides the blades he does not draw
// (flag 0 of the set at +0x7E8, 0x80552AB0) and may do so again at any time, so that is looked at every frame.
void ShellWeapons(RosterObject& ro) {
    ShellLeft& left = Left(ro);
    const RosterObject::LiveShell* by[12] = {};
    bool any = false;
    for (const auto& l : ro.shells) {
        const MoveShell::More* more = l.shell != 0 && l.spec != nullptr && l.ending < 0.0f ? MoreOf(*l.spec) : nullptr;
        if (more == nullptr || more->weapon < 0 || !UnitLive(l.shell)) continue;
        by[more->weapon] = &l;
        any = true;
    }
    if (!any && std::none_of(std::begin(left.weapons), std::end(left.weapons), [](const ShellWeapon& w) { return w.sub != 0; })) return;
    for (uint32_t slot = 0; slot < 12u; ++slot) {
        const uint32_t sub = Guest32(ro.actor + 0x880u + 4u * slot);
        ShellWeapon& w = left.weapons[slot];
        if (sub == 0 || !Memory::Contains(sub, 0x7ECu) || (w.sub != 0 && (w.sub != sub || Guest32(sub + 0x20u) != 0))) w = {};  // another model, or hung up by the game
        if (sub == 0 || !Memory::Contains(sub, 0x7ECu) || (by[slot] == nullptr && w.sub == 0)) continue;
        const bool goes = w.sub == 0, comes = by[slot] == nullptr;
        if (goes) {
            w = {sub, Guest32(sub + 0x20u), Guest32(sub + 0x24u), Guest32(sub + 0x18Cu), Guest32(sub + 0x7E8u)};
            for (uint32_t i = 0; i < 7u; ++i) w.at[i] = GuestF32(sub + (i < 3u ? 0x30u : 0x34u) + 4u * i);
            RT_LOGF(RT_TAG_MOD, "roster: %s %s weapon model %u stands in the world (joint %u)\n", g_chars[ro.character].key.c_str(), Stamp().c_str(), slot, w.joint);
        }
        float p[3] = {w.at[0], w.at[1], w.at[2]}, q[4] = {w.at[3], w.at[4], w.at[5], w.at[6]};
        if (!comes) {
            const MoveShell::More& m = by[slot]->spec->more;
            float a[4], b[4];
            RotateQuat(m.weaponRotate, b);
            for (uint32_t i = 0; i < 4u; ++i) a[i] = GuestF32(by[slot]->shell + 0x40u + 4u * i);
            for (uint32_t i = 0; i < 3u; ++i) p[i] = GuestF32(by[slot]->shell + 0x30u + 4u * i) + (i == 1u ? m.weaponUp : 0.0f);
            QuatTimes(a, b, q);
        }
        Memory::Write32(sub + 0x20u, comes ? w.parent : 0u);
        Memory::Write32(sub + 0x24u, comes ? w.joint : 0xFFFFFFFFu);
        for (uint32_t i = 0; i < 3u; ++i) WriteF32(sub + 0x30u + 4u * i, p[i]);
        for (uint32_t i = 0; i < 4u; ++i) WriteF32(sub + 0x40u + 4u * i, q[i]);
        const uint32_t flags = Guest32(sub + 0x7E8u), want = comes ? w.flags & 0x80000000u : 0u;
        if ((flags & 0x80000000u) != want) Memory::Write32(sub + 0x7E8u, flags ^ 0x80000000u);
        if (!goes && !comes) continue;
        Memory::Write32(sub + 0x18Cu, comes ? w.parts : 0xFFFFFFFFu);
        Memory::Write32(sub + 0x2F0u, Guest32(sub + 0x2F0u) | 0x00040000u);
        if (comes) w = {};
    }
}
