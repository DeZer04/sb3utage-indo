#!/usr/bin/env python3
"""Hand fixes for the Utage port, applied after u_remap.py and u_dataremap.py (tools/u_port.sh).
Each entry: file under runtime/, the text as the remap leaves it, the Utage text. Fails loudly when
a text is missing, so a change upstream shows here instead of silently skipping a fix."""
import sys
from pathlib import Path

RT = Path(__file__).resolve().parent.parent / 'runtime'  # entries name src/... or include/...

LOCK_CPP = '\n// Lock target (R3, the touch LOCK button; BASARA_LOCKON=1 forces it on for a PC test): the camera\n// turns toward an enemy general or a named enemy officer (never a plain soldier) by moving the right stick as a\n// player would, so the game\'s own camera (its shakes, zooms, collision) does the turning and the\n// player\'s own right stick always wins. From battle memory dumps: sUnit (pointer at 0x808F4020)\n// keeps 64 move lines of 0x18 bytes from +0x20, each with its first unit at +0xC, and units chain\n// through +0xC. Line 12 holds the generals (uPlNNN: the player and the computer\'s), line 20 the\n// soldiers and captains (uEmNN), line 38 the player camera (uPlCamera: eye +0x30, look-at +0x50,\n// player +0x2E8). Every unit\'s position is at +0x30. Line 10 holds every actor\'s uActorInfo (its unit at\n// +0x1C0): a named officer\'s carries its name index at +0x1D8 (6, 7, 8.. in order; -1 for a plain\n// soldier) and a general\'s the flag 0x2000 at +0x248, which is what the game\'s own life gauges read\n// (0x802EEF08) to keep a named enemy\'s gauge up at any distance. Its army (cArmy, +0x280) keeps\n// the side it fights on at +0x128: the player\'s 0, and in a three-way battle (Matsunaga against\n// Date and Takeda) the other armies 1 and 2. Units on the player\'s side are never locked.\nnamespace {\nconstexpr uint32_t kUtageUnitPtr = 0x808F4020u;\nconstexpr int kLineActorInfo = 10, kLineGenerals = 12, kLineEnemies = 20, kLineCamera = 38;\nconstexpr float kLockRange = 3500.0f;  // battle units: a character runs about 500 a second\nstd::atomic<bool> g_lockRequested{false};\nstd::atomic<float> g_lockStickX{0.0f};\nstd::atomic<float> g_playerStickX{0.0f};  // the player\'s own right stick, for the flick that switches targets\nbool g_lockFresh = true;                  // no target yet since the lock went on: a wider cone\nbool g_lockTurning = false;               // turning toward the target (it left the comfortable middle)\nfloat g_lockStickSmooth = 0.0f;\nbool g_utageInBattle = false;  // the player camera exists (camera zoom applies only then)\nuint32_t g_fovCamera = 0;      // the camera whose field of view the distance widened\nfloat g_fovBase = 0.0f;        // its field of view as the game set it\nfloat g_fovWritten = 0.0f;     // and as written here\nuint32_t g_lockTarget = 0;\nfloat g_lockSign = -1.0f;  // with the game\'s default camera (both PC tests); learned below all the same\nint g_lockProbe = 0;\nbool g_lockSignKnown = false;  // a probe showed which way the stick turns the camera\nfloat g_lockProbeYaw = 0.0f;   // the camera heading when the probe began\nfloat g_lockProbeDir = 0.0f;   // and the stick direction it holds\nfloat g_lockTurnDir = 0.0f;    // the way the camera is turning (kept while the target is behind)\n\nstruct LockVec {\n    float x, y, z;\n};\n\nLockVec UnitPos(uint32_t unit, uint32_t offset = 0x30u) {\n    return {ReadF32(unit + offset), ReadF32(unit + offset + 4u), ReadF32(unit + offset + 8u)};\n}\n\n// An MT object\'s class: vtable slot 6 is getDTI, a lis/addi/blr returning its MtDTI, whose +4 is\n// the class name. Cached per vtable.\nconst std::string& UnitClass(uint32_t obj) {\n    static std::unordered_map<uint32_t, std::string> s_names;\n    static const std::string s_none;\n    uint32_t vt = 0;\n    if (obj == 0 || !Memory::TryRead32(obj, vt) || vt < 0x80000000u) return s_none;\n    if (const auto it = s_names.find(vt); it != s_names.end()) return it->second;\n    std::string name;\n    uint32_t fn = 0, i0 = 0, i1 = 0, i2 = 0, namePtr = 0;\n    if (Memory::TryRead32(vt + 0x18u, fn) && Memory::TryRead32(fn, i0) && Memory::TryRead32(fn + 4u, i1) &&\n        Memory::TryRead32(fn + 8u, i2) && (i0 >> 26) == 15u && (i1 >> 26) == 14u && i2 == 0x4E800020u) {\n        const uint32_t dti = ((i0 & 0xFFFFu) << 16) +\n                             static_cast<uint32_t>(static_cast<int32_t>(static_cast<int16_t>(i1 & 0xFFFFu)));\n        if (Memory::TryRead32(dti + 4u, namePtr)) {\n            for (uint32_t k = 0; k < 48; k += 4) {\n                uint32_t word = 0;\n                if (!Memory::TryRead32(namePtr + k, word)) break;\n                bool end = false;\n                for (int b = 3; b >= 0 && !end; --b) {\n                    const char c = static_cast<char>((word >> (8 * b)) & 0xFFu);\n                    if (c == 0) end = true; else name.push_back(c);\n                }\n                if (end) break;\n            }\n        }\n    }\n    return s_names.emplace(vt, std::move(name)).first->second;\n}\n\nbool ClassIs(uint32_t obj, const char* prefix) {\n    return UnitClass(obj).rfind(prefix, 0) == 0;\n}\n\nuint32_t LineHead(uint32_t unitSystem, int line) {\n    uint32_t head = 0;\n    Memory::TryRead32(unitSystem + 0x20u + 0x18u * static_cast<uint32_t>(line) + 0xCu, head);\n    return head;\n}\n\ntemplate <typename F>\nvoid ForEachUnit(uint32_t unitSystem, int line, F&& visit) {\n    uint32_t unit = LineHead(unitSystem, line);\n    for (int n = 0; unit != 0 && n < 512; ++n) {\n        visit(unit);\n        if (!Memory::TryRead32(unit + 0xCu, unit)) break;\n    }\n}\n\nbool IsGeneral(uint32_t unit, uint32_t player) {\n    if (unit == player) return false;\n    const std::string& c = UnitClass(unit);\n    return c.size() == 6 && c.rfind("uPl", 0) == 0;  // uPlNNN, not uPlCamera or uPlWep\n}\n\n// This frame\'s actors: the named enemies worth a lock (officers with a name, general-class units)\n// and the units on the player\'s side.\nstruct LockActors {\n    uint32_t named[64];\n    uint32_t friends[128];\n    int namedCount = 0, friendCount = 0;\n    bool sideKnown = false;\n    uint32_t playerSide = 0;\n    bool Named(uint32_t unit) const { return std::find(named, named + namedCount, unit) != named + namedCount; }\n    bool Friend(uint32_t unit) const { return std::find(friends, friends + friendCount, unit) != friends + friendCount; }\n};\n\nbool ActorSide(uint32_t info, uint32_t& side) {\n    uint32_t army = 0;\n    return Memory::TryRead32(info + 0x280u, army) && army != 0 && ClassIs(army, "cArmy") &&\n           Memory::TryRead32(army + 0x128u, side);\n}\n\nLockActors CollectActors(uint32_t unitSystem, uint32_t player) {\n    LockActors actors;\n    ForEachUnit(unitSystem, kLineActorInfo, [&](uint32_t info) {\n        uint32_t unit = 0;\n        if (!actors.sideKnown && Memory::TryRead32(info + 0x1C0u, unit) && unit == player && player != 0 &&\n            ClassIs(info, "uActorInfo")) {\n            actors.sideKnown = ActorSide(info, actors.playerSide);\n        }\n    });\n    ForEachUnit(unitSystem, kLineActorInfo, [&](uint32_t info) {\n        uint32_t unit = 0, index = 0, flags = 0, side = 0;\n        if (!Memory::TryRead32(info + 0x1C0u, unit) || unit == 0 || unit == player || !ClassIs(info, "uActorInfo")) return;\n        if (actors.sideKnown && ActorSide(info, side) && side == actors.playerSide) {\n            if (actors.friendCount < 128) actors.friends[actors.friendCount++] = unit;\n            return;\n        }\n        if (actors.namedCount < 64 && Memory::TryRead32(info + 0x1D8u, index) && Memory::TryRead32(info + 0x248u, flags) &&\n            (static_cast<int32_t>(index) >= 0 || (flags & 0x2000u) != 0)) {\n            actors.named[actors.namedCount++] = unit;\n        }\n    });\n    return actors;\n}\n\nvoid LockOff() {\n    g_lockStickX.store(0.0f, std::memory_order_relaxed);\n    g_lockTarget = 0;\n    g_lockFresh = true;\n    g_lockTurning = false;\n    g_lockStickSmooth = 0.0f;\n    g_lockTurnDir = 0.0f;\n}\n}  // namespace\n\n// extern "C": android_bridge.cpp declares it inside its JNI extern "C" block.\nextern "C" bool UtageLockOnToggle() {\n    const bool on = !g_lockRequested.load(std::memory_order_relaxed);\n    g_lockRequested.store(on, std::memory_order_relaxed);\n    RT_LOGF(RT_TAG_VI, "lock: %s\\n", on ? "on" : "off");\n    return on;\n}\n\nfloat UtageLockOnStickX() { return g_lockStickX.load(std::memory_order_relaxed); }\nvoid UtageLockOnPlayerStick(float x) { g_playerStickX.store(x, std::memory_order_relaxed); }\n\n// Once a frame (UtageFpsApply_HLE, game thread).\nvoid UtageLockOnUpdate() {\n    static const bool s_forced = std::getenv("BASARA_LOCKON") != nullptr;\n    if (s_forced) g_lockRequested.store(true, std::memory_order_relaxed);\n    {\n        uint32_t sys = 0;\n        const uint32_t camera = Memory::TryRead32(kUtageUnitPtr, sys) && sys != 0 ? LineHead(sys, kLineCamera) : 0u;\n        g_utageInBattle = camera != 0 && UnitClass(camera) == "uPlCamera";\n        // Camera distance: the player camera\'s own field of view (uCamera mFov, +0x2C, degrees; 40\n        // in battle), widened as if the eye stood k times farther back. Its projection (+0x100), the\n        // culling and every screen position the game derives from it (enemy names, markers) follow,\n        // where widening only the GX projection left the names behind. A value that differs from\n        // the one written here is the game\'s own new one.\n        if (g_utageInBattle) {\n            const float current = ReadF32(camera + 0x2Cu);\n            if (camera != g_fovCamera) {\n                g_fovCamera = camera;\n                g_fovBase = current;\n            } else if (current != g_fovWritten) {\n                g_fovBase = current;\n            }\n            const float k = Cheats::CameraDistance();\n            float want = g_fovBase;\n            if (k > 1.0f && g_utageFps != 30.0f && g_fovBase > 1.0f && g_fovBase < 150.0f) {\n                constexpr float kDeg = 0.01745329252f;\n                want = std::min(120.0f, 2.0f * std::atan(std::tan(g_fovBase * 0.5f * kDeg) * std::min(k, 2.0f)) / kDeg);\n            }\n            if (want != current) {\n                uint32_t bits;\n                std::memcpy(&bits, &want, sizeof(bits));\n                Memory::TryWrite32(camera + 0x2Cu, bits);\n                static float s_logged = 0.0f;\n                if (s_logged != want) {\n                    s_logged = want;\n                    RT_LOGF(RT_TAG_VI, "camera: battle field of view %.1f -> %.1f (distance %.2f)\\n", g_fovBase, want, k);\n                }\n            }\n            g_fovWritten = want;\n        } else {\n            g_fovCamera = 0;\n        }\n    }\n    if (!g_lockRequested.load(std::memory_order_relaxed) || g_utageFps == 30.0f) {  // cutscenes: hands off\n        LockOff();\n        return;\n    }\n    uint32_t sys = 0;\n    if (!Memory::TryRead32(kUtageUnitPtr, sys) || sys == 0) return LockOff();\n    const uint32_t cam = LineHead(sys, kLineCamera);\n    if (cam == 0 || UnitClass(cam) != "uPlCamera") return LockOff();  // not in a battle\n    uint32_t player = 0;\n    Memory::TryRead32(cam + 0x2E8u, player);\n    const LockVec eye = UnitPos(cam, 0x30u), look = UnitPos(cam, 0x50u);\n    const LockVec me = (player != 0 && ClassIs(player, "uPl")) ? UnitPos(player) : look;\n    float fx = look.x - eye.x, fz = look.z - eye.z;\n    const float flen = std::sqrt(fx * fx + fz * fz);\n    if (!(flen > 1.0f)) return LockOff();\n    fx /= flen;\n    fz /= flen;\n    const auto distance = [&](const LockVec& t) {\n        const float dx = t.x - me.x, dz = t.z - me.z;\n        return std::sqrt(dx * dx + dz * dz);\n    };\n    // Framed from the player, as Elden Ring frames a lock: the camera should look along\n    // player -> target, with the target anywhere in a comfortable middle of the screen.\n    const auto angleTo = [&](const LockVec& t) {  // signed, from the view\'s heading to player -> target\n        const float dx = t.x - me.x, dz = t.z - me.z;\n        return std::atan2(fx * dz - fz * dx, fx * dx + fz * dz);\n    };\n    const auto alive = [&](uint32_t unit) {\n        const LockVec t = UnitPos(unit);\n        return t.x != 0.0f || t.z != 0.0f;\n    };\n    // A flick of the player\'s own right stick (from rest to past 0.8) moves the lock to the next\n    // enemy on that side.\n    static bool s_flickArmed = true;\n    int flick = 0;\n    const float own = g_playerStickX.load(std::memory_order_relaxed);\n    if (std::fabs(own) < 0.3f) {\n        s_flickArmed = true;\n    } else if (s_flickArmed && std::fabs(own) > 0.8f) {\n        s_flickArmed = false;\n        flick = own > 0.0f ? 1 : -1;\n    }\n    const LockActors actors = CollectActors(sys, player);\n    // The target stays until it is defeated (unlinked from its line, its slot reused) or far away.\n    if (g_lockTarget != 0) {\n        bool present = false;\n        ForEachUnit(sys, kLineGenerals, [&](uint32_t u) { present = present || (u == g_lockTarget && IsGeneral(u, player) && !actors.Friend(u)); });\n        ForEachUnit(sys, kLineEnemies, [&](uint32_t u) { present = present || (u == g_lockTarget && actors.Named(u)); });\n        if (!present || !alive(g_lockTarget) || distance(UnitPos(g_lockTarget)) > kLockRange * 1.5f) {\n            g_lockTarget = 0;\n            g_lockTurning = false;\n        }\n    }\n    // Generals and named officers only (the user: plain soldiers are left alone), a general\n    // preferred unless an officer is clearly nearer.\n    const auto pick = [&](float cone, float side, float fromAngle) {\n        uint32_t best = 0;\n        float bestScore = 1e30f;\n        const auto consider = [&](uint32_t u, float rank) {\n            if (u == g_lockTarget || !alive(u)) return;\n            const LockVec t = UnitPos(u);\n            const float d = distance(t), a = angleTo(t);\n            if (d > kLockRange || std::fabs(a) > cone) return;\n            float score = rank + d + 600.0f * std::fabs(a);  // near and near the middle\n            if (side != 0.0f) {  // a flick: the next one on that side of the current target\n                const float delta = (a - fromAngle) * side;\n                if (delta < 0.05f) return;\n                score = rank + 1000.0f * delta + 0.2f * d;\n            }\n            if (score < bestScore) {\n                bestScore = score;\n                best = u;\n            }\n        };\n        ForEachUnit(sys, kLineGenerals, [&](uint32_t u) { if (IsGeneral(u, player) && !actors.Friend(u)) consider(u, 0.0f); });\n        ForEachUnit(sys, kLineEnemies, [&](uint32_t u) { if (actors.Named(u) && ClassIs(u, "uEm")) consider(u, 800.0f); });\n        return best;\n    };\n    if (flick != 0 && g_lockTarget != 0) {\n        // The stick turns the view toward angles of sign g_lockSign, so that is "right" here.\n        if (const uint32_t next = pick(3.2f, static_cast<float>(flick) * g_lockSign, angleTo(UnitPos(g_lockTarget)))) {\n            g_lockTarget = next;\n            g_lockTurning = true;\n            RT_LOGF(RT_TAG_VI, "lock: switched to %s at %.0f\\n", UnitClass(next).c_str(), distance(UnitPos(next)));\n        }\n    }\n    if (g_lockTarget == 0) {\n        // A new lock looks a little wider; after a target falls only enemies already in front are\n        // taken, so the camera never swings around to one behind.\n        g_lockTarget = pick(g_lockFresh ? 1.75f : 1.2f, 0.0f, 0.0f);\n        if (g_lockTarget == 0) {\n            g_lockStickSmooth = 0.0f;\n            g_lockTurning = false;\n            g_lockStickX.store(0.0f, std::memory_order_relaxed);\n            static int s_waitFrames = 0;\n            if (++s_waitFrames >= 300) {\n                s_waitFrames = 0;\n                float nearest = 1e30f;\n                for (int n = 0; n < actors.namedCount; ++n) nearest = std::min(nearest, distance(UnitPos(actors.named[n])));\n                RT_LOGF(RT_TAG_VI, "lock: waiting, %d named enemies (nearest %.0f), %d on the player\'s side %u%s\\n",\n                        actors.namedCount, actors.namedCount ? nearest : 0.0f, actors.friendCount, actors.playerSide,\n                        actors.sideKnown ? "" : " (side unknown)");\n            }\n            return;  // armed: waits for an enemy in front\n        }\n        g_lockFresh = false;\n        RT_LOGF(RT_TAG_VI, "lock: target %s at %.0f (%d named enemies, %d on the player\'s side %u%s)\\n",\n                UnitClass(g_lockTarget).c_str(), distance(UnitPos(g_lockTarget)), actors.namedCount, actors.friendCount,\n                actors.playerSide, actors.sideKnown ? "" : ", side unknown");\n    }\n    const LockVec t = UnitPos(g_lockTarget);\n    const float angle = angleTo(t), d = distance(t);\n    // Turn only when the target leaves a comfortable middle, and stop once it is well inside it.\n    // Up close (sword range) the middle is much wider: a general circling the player swung the\n    // camera back and forth.\n    const bool close = d < 450.0f;\n    const float outer = close ? 0.75f : 0.32f;  // about 43 / 18 degrees\n    const float inner = close ? 0.35f : 0.17f;  // about 20 / 10 degrees (7 kept it steering for seconds)\n    if (std::fabs(angle) > outer) g_lockTurning = true;\n    else if (std::fabs(angle) < inner) g_lockTurning = false;\n    float want = 0.0f;\n    if (g_lockTurning) {\n        const float mag = std::clamp(0.4f + (std::fabs(angle) - inner) * 1.2f, 0.4f, close ? 0.55f : 0.85f);\n        // Straight behind, the angle flips between +180 and -180 as the target moves: the turn\n        // keeps its way until the target is back past the side (PC test: the stick flipped).\n        float dir = angle > 0.0f ? 1.0f : -1.0f;\n        if (std::fabs(angle) > 2.4f && g_lockTurnDir != 0.0f) dir = g_lockTurnDir;\n        g_lockTurnDir = dir;\n        want = dir * mag * g_lockSign;\n    } else {\n        g_lockTurnDir = 0.0f;\n    }\n    // Eased: the stick moves a third of the way each frame, and lets go at once.\n    g_lockStickSmooth = want == 0.0f ? 0.0f : g_lockStickSmooth + (want - g_lockStickSmooth) * 0.33f;\n    const float stick = g_lockStickSmooth;\n    // Which way the stick turns this camera is learned, not assumed (the game has an invert\n    // option): from the camera\'s own heading over 16 frames of steering one way. The angle to the\n    // target was a poor witness, as the player and the target move too (PC test: a wrong flip).\n    if (!g_lockSignKnown) {\n        const float yaw = std::atan2(fz, fx);\n        const float dir = want > 0.0f ? 1.0f : want < 0.0f ? -1.0f : 0.0f;\n        if (dir == 0.0f) {\n            g_lockProbe = 0;\n        } else if (g_lockProbe == 0 || dir != g_lockProbeDir) {\n            g_lockProbe = 1;\n            g_lockProbeYaw = yaw;\n            g_lockProbeDir = dir;\n        } else if (++g_lockProbe == 16) {\n            float turned = yaw - g_lockProbeYaw;\n            if (turned > 3.14159265f) turned -= 6.2831853f;\n            if (turned < -3.14159265f) turned += 6.2831853f;\n            g_lockProbe = 0;\n            if (std::fabs(turned) > 0.06f) {\n                // A positive angle closes as the heading grows, so g_lockSign is the stick\n                // direction that grows it.\n                const float sign = turned * dir > 0.0f ? 1.0f : -1.0f;\n                if (sign != g_lockSign) RT_LOGF(RT_TAG_VI, "lock: the stick turns the other way here\\n");\n                g_lockSign = sign;\n                g_lockSignKnown = true;\n            }\n        }\n    }\n    g_lockStickX.store(stick, std::memory_order_relaxed);\n    static int s_logFrames = 0;\n    if (++s_logFrames >= 120) {\n        s_logFrames = 0;\n        RT_LOGF(RT_TAG_VI, "lock: %s at %.0f, %.1f degrees off, stick %.2f%s\\n", UnitClass(g_lockTarget).c_str(), d,\n                angle * 57.2958f, stick, close ? " (close)" : "");\n    }\n}\n'

FIXES = [
    # The app's own Java package (io.github.dezer04.sb3utage, 0.6.0; Basara 2 Heroes' was
    # com.shiinobu.basara): every JNI entry point. First for this file, so the FIXES below use it.
    ('src/android/android_bridge.cpp', 'Java_com_shiinobu_basara_', 'Java_io_github_dezer04_sb3utage_'),
    # The app's name, SB3 UTAGE:INDO, where the runtime shows one (startup screen, PC menu bar and
    # window, Discord, the missing-game messages).
    ('src/settings_overlay.cpp', '        constexpr const char* kTitle = "Sengoku Basara 2 Heroes";\n',
     '        constexpr const char* kTitle = "SB3 UTAGE:INDO";\n'),
    ('src/settings_overlay.cpp', '    ImGui::TextUnformatted("Basara 2 Heroes Wii");\n',
     '    ImGui::TextUnformatted("SB3 UTAGE:INDO");\n'),
    ('src/product/base_product.cpp', '        "Basara 2 Heroes Wii",\n', '        "SB3 UTAGE:INDO",\n'),
    ('src/main.cpp', 'DiscordPresence::Initialize(RuntimeConfigFile::DiscordClientId(), "Basara 2 Heroes Wii");',
     'DiscordPresence::Initialize(RuntimeConfigFile::DiscordClientId(), "SB3 UTAGE:INDO");'),
    ('src/hle/storage/dvd.cpp', 'dvd_root in Config.toml to your Sengoku Basara 2 Heroes, ',
     'dvd_root in Config.toml to your Sengoku Basara 3 Utage, '),
    ('src/hle/storage/dvd.cpp', 'dvd_root in Config.toml to your Sengoku Basara 2 Heroes "\n               "(RBSJ08)',
     'dvd_root in Config.toml to your Sengoku Basara 3 Utage "\n               "(S3HJ08)'),
    # The screen starts black, as after the SDK's VIInit, until the game's VISetBlack(FALSE). Utage's
    # video setup (0x8071A07C) clears both XFBs with GXCopyDisp before it unblanks; this runtime
    # presents at every GXCopyDisp, so with the screen not black those copies showed as a grey
    # picture for a few frames before the Wii Remote strap screen (and lifted the startup cover on
    # them). Starting black keeps the cover up until the game shows its first real frame.
    ('src/hle/vi.cpp', '    uint32_t retraceCount = 0;\n    bool black = false;\n',
     '    uint32_t retraceCount = 0;\n    bool black = true;  // Utage: VIInit leaves the screen black\n'),
    ('src/hle/vi.cpp', '    uint32_t pendingNextFrameBuffer = 0;\n    bool pendingBlack = false;\n',
     '    uint32_t pendingNextFrameBuffer = 0;\n    bool pendingBlack = true;\n'),
    # The SDK's GXInit sets the copy clear colour to grey (64,64,64), so the first frame's EFB starts
    # grey; Utage's first GXCopyDisp (video setup, before it sets its own black clear) showed that
    # grey picture before the Wii Remote strap screen, for seconds on a PC. On a console the EFB holds
    # whatever was there, normally black. Utage clears to black everywhere (its colour table entry
    # 0x808F3D98 is 0x000000FF), so start with black.
    ('src/hle/gx/gx_init.cpp',
     '    GXInit(GuestToHostPtr(fifoBase, fifoSize), fifoSize);\n',
     '    GXInit(GuestToHostPtr(fifoBase, fifoSize), fifoSize);\n'
     '    GXSetCopyClear(GXColor{0, 0, 0, 255}, 0x00FFFFFFu);  // Utage: black, not the SDK\'s grey\n'
     '    UtageWaitForBootShaders();  // gx_copy.cpp: the precompile screen, before any frame\n'),
    ('src/hle/gx/gx_init.cpp', 'extern "C" uint32_t GX__Init_8016b850(uint32_t fifoBase, uint32_t fifoSize)\n',
     'void UtageWaitForBootShaders();\n'
     'extern "C" uint32_t GX__Init_8016b850(uint32_t fifoBase, uint32_t fifoSize)\n'),
    # HOME never reaches the game. Utage's Wii HOME Menu lives in a module it loads at run time
    # (files/nativeWii/rso/hbm.rso, read through NAND tmp), which this static translation of main.dol
    # does not contain: pressing HOME loaded it and jumped into it, "missing translated function"
    # 0x81236648 from 0x807F57CC (tester report, Infinix X6882, 2026-11-22). The app's own menu
    # replaces it.
    ('src/virtual_remote.cpp', '    sample.hasClassic = true;\n    sample.clHold = intent.cl;\n',
     '    sample.hasClassic = true;\n'
     '    intent.cl &= ~kClHome;  // Utage: the HOME Menu is an untranslated module (hbm.rso)\n'
     '    sample.clHold = intent.cl;\n'),
    # The disc this build runs (game_folder.cpp: the folder/ISO check before boot).
    ('src/game_folder.cpp', 'if (id != "RBSJ08") {', 'if (id != "S3HJ08") {'),
    ('src/game_folder.cpp', 'not Sengoku Basara 2 Heroes (RBSJ08). This port runs only the Japanese disc.',
     'not Sengoku Basara 3 Utage (S3HJ08). This port runs only the Japanese disc.'),
    ('src/game_folder.cpp', 'your own copy of Sengoku Basara 2 Heroes (Japan, RBSJ08). ',
     'your own copy of Sengoku Basara 3 Utage (Japan, S3HJ08). '),
    # Low memory the boot code fills in: game code, the title's IOS (TMD system version), MEM1 arena top.
    ('src/system_bridge.cpp', 'entries.push_back({0x80000000u, 0x5242534Au, "Disc game code"}); // RBSJ',
     'entries.push_back({0x80000000u, 0x5333484Au, "Disc game code"}); // S3HJ'),
    ('src/system_bridge.cpp', 'entries.push_back({0x80003180u, 0x5242534Au, "OS app game code"}); // RBSJ',
     'entries.push_back({0x80003180u, 0x5333484Au, "OS app game code"}); // S3HJ'),
    ('src/system_bridge.cpp', 'entries.push_back({0x80003194u, 0x5242534Au, "OS app gamename"});  // RBSJ',
     'entries.push_back({0x80003194u, 0x5333484Au, "OS app gamename"});  // S3HJ'),
    ('src/system_bridge.cpp', 'constexpr uint32_t kIos36Version = 0x0015040Fu;  // Basara RBSJ08 TMD: IOS21 v1039 (name kept from MKW)',
     'constexpr uint32_t kIos36Version = 0x0038171Eu;  // Utage S3HJ08 TMD: IOS56 (v5918, Dolphin VersionInfo; name kept from MKW)'),
    ('src/system_bridge.cpp', 'uint32_t mem1ArenaHiDefault = 0x817FF8A0u;  // Basara: MEM1 end - FST 0x748, 32-aligned.',
     'uint32_t mem1ArenaHiDefault = 0x8177A300u;  // Utage: MEM1 end - FST 0x85CF8 (548088 B), 32-aligned. Basara was 0x817FF8A0.'),
    ('src/system_bridge.cpp', '"Title\'s required IOS (IOS21)"', '"Title\'s required IOS (IOS56)"'),
    # ISFS_OpenLib: Basara's HLE rebuilt the 2006 SDK's IOS heap by hand (its IPC buffer used to be 0).
    # With IPCCltInit setting the buffer, Utage's own 2010 ISFS_OpenLib runs and keeps its own globals
    # (the HLE's heap was invisible to ISFS_OpenAsync, which then failed with ISFS_ENOMEM -> OSFatal).
    ('src/hle/storage/nand_isfs.cpp',
     'REGISTER_NATIVE_FUNCTION_AS(0x8059C210, ISFS_OpenLib_HLE_80169BCC, "ISFS_OpenLib_HLE_80169BCC");',
     "#if 0  // Utage: the game's own ISFS_OpenLib runs\n"
     'REGISTER_NATIVE_FUNCTION_AS(0x8059C210, ISFS_OpenLib_HLE_80169BCC, "ISFS_OpenLib_HLE_80169BCC");\n'
     '#endif'),
    # The DOL's entry point (__start), which main.cpp boots.
    ('include/system_bridge.h', 'inline constexpr uint32_t kDefaultEntryAddress = 0x8000403Cu;',
     'inline constexpr uint32_t kDefaultEntryAddress = 0x80004050u;  // Utage __start (Basara 0x8000403C)'),
    # VIGetScanMode (newer SDK, not in Basara): reads VICLK (0xCC00206C) and DCR. Interlaced, matching
    # VIGetDTVStatus's "no component cable".
    ('src/hle/vi.cpp',
     'PPC_NATIVE_OVERRIDE_VOID(805D0910, VIGetDTVStatus_HLE_801bad38, (CpuContext* ctx), (ctx));',
     'PPC_NATIVE_OVERRIDE_VOID(805D0910, VIGetDTVStatus_HLE_801bad38, (CpuContext* ctx), (ctx));\n'
     '\n'
     '// VIGetScanMode (Utage 0x805D08B0; newer SDK than Basara\'s): 2 progressive when VICLK is 54 MHz,\n'
     '// else 1/0 from DCR. No VI hardware here: interlaced, as VIGetDTVStatus reports no component cable.\n'
     'extern "C" void VIGetScanMode_HLE_utage(CpuContext* ctx)\n'
     '{\n'
     '    ViSetR3(ctx, 0);\n'
     '}\n'
     'PPC_NATIVE_OVERRIDE_VOID(805D08B0, VIGetScanMode_HLE_utage, (CpuContext* ctx), (ctx));'),
    # OSGetFontEncode's cache (r13-0x7688 = 0x808F2E98, 0xFFFF until set): the OS decides ANSI or SJIS
    # from VI register 0xCC00206E (the Japanese-console bit) the first time, in OSGetFontEncode
    # (0x805BE750) and in six copies inlined into the font functions. No VI hardware here: seed SJIS,
    # the encoding os_font.cpp reports, before any of them runs.
    ('src/hle/os/os_init.cpp',
     '    RT_LOG(RT_TAG_OS) << "__init_hardware_80006348 called (stubbed)" << std::endl;\n}',
     '    RT_LOG(RT_TAG_OS) << "__init_hardware_80006348 called (stubbed)" << std::endl;\n'
     '    // Utage: OSGetFontEncode\'s cached encoding (r13-0x7688): 1 = SJIS, so the font functions never\n'
     '    // read VI register 0xCC00206E to work it out.\n'
     '    ::Memory::Write16(0x808F2E98u, 1);\n}'),
    # The OS font HLE at Utage's addresses. OSInitFont (0x805BF410) would read the console's ROM font over
    # EXI (stubbed) and decode whatever came back, forever; the HLE reports "no font" as os_font.cpp says.
    ('src/hle/os/os_font.cpp',
     'PPC_NATIVE_OVERRIDE(801B00A0, OSGetFontEncode_HLE_801b00a0, uint32_t, (), ());\n#endif',
     'PPC_NATIVE_OVERRIDE(801B00A0, OSGetFontEncode_HLE_801b00a0, uint32_t, (), ());\n#endif\n'
     'PPC_NATIVE_OVERRIDE(805BE750, OSGetFontEncode_HLE_801b00a0, uint32_t, (), ());  // Utage OSGetFontEncode'),
    ('src/hle/os/os_font.cpp',
     'PPC_NATIVE_OVERRIDE(801B0D60, OSInitFont_HLE_801b0d60, uint32_t, (uint32_t fontData), (fontData));\n#endif',
     'PPC_NATIVE_OVERRIDE(801B0D60, OSInitFont_HLE_801b0d60, uint32_t, (uint32_t fontData), (fontData));\n#endif\n'
     'PPC_NATIVE_OVERRIDE(805BF410, OSInitFont_HLE_801b0d60, uint32_t, (uint32_t fontData), (fontData));  // Utage OSInitFont'),
    # GX setters Basara never called (their hooks stayed disabled) that only store into __GXData and set
    # a dirtyState bit (+0x5FC). The flush is __GXSetDirtyState inside GXBegin, an HLE here, so run
    # natively their state never reached aurora: NW4R's GXSetVtxDescv left POS unset ("unmapped vtx attr 9").
    ('src/hle/gx/gx_vertex.cpp',
     'PPC_NATIVE_OVERRIDE_VOID(801c3a30, GX__SetVtxDescv_8016d608, (uint32_t la), (la));\n#endif',
     'PPC_NATIVE_OVERRIDE_VOID(801c3a30, GX__SetVtxDescv_8016d608, (uint32_t la), (la));\n#endif\n'
     'PPC_NATIVE_OVERRIDE_VOID(8059F6D0, GX__SetVtxDescv_8016d608, (uint32_t la), (la));  // Utage GXSetVtxDescv'),
    ('src/hle/gx/gx_transform.cpp',
     'PPC_NATIVE_OVERRIDE_VOID(801C9BD0, GX__SetViewportJitter_80173378, (float l, float t, float w, float h, float nz, float fz, uint32_t f), (l, t, w, h, nz, fz, f));\n#endif',
     'PPC_NATIVE_OVERRIDE_VOID(801C9BD0, GX__SetViewportJitter_80173378, (float l, float t, float w, float h, float nz, float fz, uint32_t f), (l, t, w, h, nz, fz, f));\n#endif\n'
     'PPC_NATIVE_OVERRIDE_VOID(805A4CE0, GX__SetViewportJitter_80173378, (float l, float t, float w, float h, float nz, float fz, uint32_t f), (l, t, w, h, nz, fz, f));  // Utage GXSetViewportJitter'),
    ('src/hle/gx/gx_transform.cpp',
     'PPC_NATIVE_OVERRIDE_VOID(80173400, GX__SetZScaleOffset_80173400, (float s, float o), (s, o));\n#endif\n#endif',
     'PPC_NATIVE_OVERRIDE_VOID(80173400, GX__SetZScaleOffset_80173400, (float s, float o), (s, o));\n#endif\n#endif\n'
     'PPC_NATIVE_OVERRIDE_VOID(805A4D50, GX__SetZScaleOffset_80173400, (float s, float o), (s, o));  // Utage GXSetZScaleOffset'),
    # KPADRead (0x805AAF80): "li r6,0; li r7,0; b KPADiRead" (0x805AAF90, the 2010 SDK's reader; 0x688-byte
    # channel state at 0x80978340, called from the game's input wrapper 0x807EB704). Its KPADStatus is 0xF0
    # bytes (MotionPlus fields after ex_status) against Basara's 0x84; the HLE fills entry 0's first 0x84,
    # whose offsets are unchanged (KPADiRead itself writes dev_type at 0x5C, wpad_err 0x5D, data_format 0x5F).
    ('src/hle/input/kpad.cpp',
     '#if 0  // u_remap: no Utage address\n'
     'PPC_NATIVE_OVERRIDE(803E9EF0, KPAD__Read_HLE, int32_t, (uint32_t chan, uint32_t statusPtr, uint32_t count),\n'
     '         (chan, statusPtr, count));\n#endif',
     '#if 0  // u_remap: no Utage address\n'
     'PPC_NATIVE_OVERRIDE(803E9EF0, KPAD__Read_HLE, int32_t, (uint32_t chan, uint32_t statusPtr, uint32_t count),\n'
     '         (chan, statusPtr, count));\n#endif\n'
     'PPC_NATIVE_OVERRIDE(805AAF80, KPAD__Read_HLE, int32_t, (uint32_t chan, uint32_t statusPtr, uint32_t count),\n'
     '         (chan, statusPtr, count));  // Utage KPADRead'),
    # VIGetRetraceCount: Basara's 0x8036F900 is "lwz r3,-0x50EC(r13); blr" (Dolphin's IPCGetBufferLo is a
    # look-alike), the counter in VI .sbss; with the VI block delta that is 0x808F3BF4 = r13-0x692C, which
    # Utage reads at 0x805D0710 (right after VISetBlack 0x805D0690). The HLE also polls the retrace.
    ('src/hle/vi.cpp',
     'PPC_NATIVE_OVERRIDE_VOID(8036F900, VIGetRetraceCount_HLE_801baba4, (CpuContext* ctx), (ctx));\n#endif',
     'PPC_NATIVE_OVERRIDE_VOID(8036F900, VIGetRetraceCount_HLE_801baba4, (CpuContext* ctx), (ctx));\n#endif\n'
     'PPC_NATIVE_OVERRIDE_VOID(805D0710, VIGetRetraceCount_HLE_801baba4, (CpuContext* ctx), (ctx));  // Utage VIGetRetraceCount'),
    # GXInitTexObjWrapMode: Basara's five words (0x80383414) occur once in Utage. The HLE keeps the host
    # texobj's wrap mode in step; run natively only the guest word changed.
    ('src/hle/gx/gx_texture.cpp',
     'PPC_NATIVE_OVERRIDE_VOID(80383414, GX__InitTexObjWrapMode_80170b50, (uint32_t oa, uint32_t ws, uint32_t wt), (oa, ws, wt));\n#endif',
     'PPC_NATIVE_OVERRIDE_VOID(80383414, GX__InitTexObjWrapMode_80170b50, (uint32_t oa, uint32_t ws, uint32_t wt), (oa, ws, wt));\n#endif\n'
     'PPC_NATIVE_OVERRIDE_VOID(805A28E0, GX__InitTexObjWrapMode_80170b50, (uint32_t oa, uint32_t ws, uint32_t wt), (oa, ws, wt));  // Utage GXInitTexObjWrapMode'),
    # NANDCreate / NANDPrivateCreateAsync: Utage links NANDCreate, NANDPrivateCreate (its twin, li r8,1)
    # and NANDPrivateCreateAsync back to back (0x805B4EF0/4F70/4FF0); Basara's two match the first and
    # the third instruction for instruction.
    ('src/hle/storage/nand_api.cpp',
     'PPC_NATIVE_OVERRIDE(803A2EA8, NANDCreate_HLE, int32_t, (uint32_t pathPtr, uint32_t perm, uint32_t attr), (pathPtr, perm, attr));\n#endif',
     'PPC_NATIVE_OVERRIDE(803A2EA8, NANDCreate_HLE, int32_t, (uint32_t pathPtr, uint32_t perm, uint32_t attr), (pathPtr, perm, attr));\n#endif\n'
     'PPC_NATIVE_OVERRIDE(805B4EF0, NANDCreate_HLE, int32_t, (uint32_t pathPtr, uint32_t perm, uint32_t attr), (pathPtr, perm, attr));  // Utage NANDCreate'),
    ('src/hle/storage/nand_async.cpp',
     'PPC_NATIVE_OVERRIDE(803A2F1C, NANDPrivateCreateAsync_HLE, int32_t,\n'
     '    (uint32_t pathPtr, uint32_t perm, uint32_t attr, uint32_t callbackPtr, uint32_t commandBlockPtr),\n'
     '    (pathPtr, perm, attr, callbackPtr, commandBlockPtr));\n#endif',
     'PPC_NATIVE_OVERRIDE(803A2F1C, NANDPrivateCreateAsync_HLE, int32_t,\n'
     '    (uint32_t pathPtr, uint32_t perm, uint32_t attr, uint32_t callbackPtr, uint32_t commandBlockPtr),\n'
     '    (pathPtr, perm, attr, callbackPtr, commandBlockPtr));\n#endif\n'
     'PPC_NATIVE_OVERRIDE(805B4FF0, NANDPrivateCreateAsync_HLE, int32_t,  // Utage NANDPrivateCreateAsync\n'
     '    (uint32_t pathPtr, uint32_t perm, uint32_t attr, uint32_t callbackPtr, uint32_t commandBlockPtr),\n'
     '    (pathPtr, perm, attr, callbackPtr, commandBlockPtr));'),
    # AIRegisterDMACallback: right before AIInitDMA (0x80559050) as in Basara (0x80371EEC before 0x80371F30);
    # Dolphin's name also fits every "swap a callback under OSDisableInterrupts" setter. Without it the
    # AI HLE never learns AX's DMA callback, so no audio frame is ever mixed.
    ('src/hle/audio/audio.cpp',
     'PPC_NATIVE_OVERRIDE(80371EEC, AIRegisterDMACallback_80123f88, uint32_t, (uint32_t callback), (callback));\n#endif',
     'PPC_NATIVE_OVERRIDE(80371EEC, AIRegisterDMACallback_80123f88, uint32_t, (uint32_t callback), (callback));\n#endif\n'
     'PPC_NATIVE_OVERRIDE(80559000, AIRegisterDMACallback_80123f88, uint32_t, (uint32_t callback), (callback));  // Utage AIRegisterDMACallback'),
    # The rest of the AI DMA block, which Basara never called (0x805590D0 AIStartDMA, 0x805590F0 AIStopDMA,
    # 0x80559110 AIGetDMABytesLeft, 0x80559120 AIGetDMAStartAddr, 0x80559140 AIGetDMALength). Utage's
    # sound system restarts the AI DMA when the opening movie ends (0x80732510: AIStopDMA, AIInitDMA,
    # AIRegisterDMACallback, AIStartDMA); the native AIStopDMA read-modify-wrote 0xCC005036 and the
    # MMIO guard stopped the game ("force close after the video").
    ('src/hle/audio/audio.cpp',
     'PPC_NATIVE_OVERRIDE_VOID(805590D0, AIStartDMA_80124048, (), ());\n',
     'PPC_NATIVE_OVERRIDE_VOID(805590D0, AIStartDMA_80124048, (), ());\n\n'
     '// Utage: AIStopDMA clears the DMA enable bit; the length and the bytes-left count stay.\n'
     'extern "C" void AIStopDMA_utage()\n'
     '{\n'
     '    std::lock_guard<std::mutex> lock(g_ai.mutex);\n'
     '    g_ai.enabled = false;\n'
     '}\n'
     'PPC_NATIVE_OVERRIDE_VOID(805590F0, AIStopDMA_utage, (), ());\n'),
    ('src/hle/audio/audio.cpp',
     'PPC_NATIVE_OVERRIDE(8019F1B0, AIGetDMAStartAddr_8012406c, uint32_t, (), ());\n#endif\n',
     'PPC_NATIVE_OVERRIDE(8019F1B0, AIGetDMAStartAddr_8012406c, uint32_t, (), ());\n#endif\n'
     'PPC_NATIVE_OVERRIDE(80559120, AIGetDMAStartAddr_8012406c, uint32_t, (), ());  // Utage AIGetDMAStartAddr\n'),
    ('src/hle/audio/audio.cpp',
     'PPC_NATIVE_OVERRIDE(8019F1D0, AIGetDMALength_80124084, uint32_t, (), ());\n#endif\n',
     'PPC_NATIVE_OVERRIDE(8019F1D0, AIGetDMALength_80124084, uint32_t, (), ());\n#endif\n'
     'PPC_NATIVE_OVERRIDE(80559140, AIGetDMALength_80124084, uint32_t, (), ());  // Utage AIGetDMALength\n'),
    # VIGetNextField (0x805D0720, between VIGetRetraceCount and VIGetCurrentLine): reads the VI beam
    # counters 0xCC00202C/E, which the MMIO guard stops; the game calls it at the end of a frame
    # (0x8071BDFC, 0x8071C110).
    ('src/hle/vi.cpp',
     'PPC_NATIVE_OVERRIDE_VOID(801BDEE0, VIGetNextField_HLE_801babac, (CpuContext* ctx), (ctx));\n#endif\n',
     'PPC_NATIVE_OVERRIDE_VOID(801BDEE0, VIGetNextField_HLE_801babac, (CpuContext* ctx), (ctx));\n#endif\n'
     'PPC_NATIVE_OVERRIDE_VOID(805D0720, VIGetNextField_HLE_801babac, (CpuContext* ctx), (ctx));  // Utage VIGetNextField\n'),
    # OSSleepTicks (0x805C3A20) through the runtime's host-timer HLE (the scheduler peels the sleep in
    # SelectThread) instead of the native alarm + OSSuspendThread chain: natively a 1 ms sleep woke
    # ~5 s late, and Utage's loader sleeps 1 ms after every 64 KB it reads from its NAND cache, so the
    # "読み込み中" loading screen after the opening crawled for minutes. Ticks are in r3:r4 as there.
    ('src/hle/os/os_sleep.cpp',
     'REGISTER_NATIVE_FUNCTION(0x801AACA8, OS__SleepTicks_HLE_801aaca8);\n#endif\n#endif\n',
     'REGISTER_NATIVE_FUNCTION(0x801AACA8, OS__SleepTicks_HLE_801aaca8);\n#endif\n#endif\n'
     'REGISTER_NATIVE_FUNCTION(0x805C3A20, OS__SleepTicks_HLE_801aaca8);  // Utage OSSleepTicks\n'),
    # GameSaveKey fingerprinted every file of the game folder with std::filesystem::relative (several
    # stats per file): instant for Basara's handful of files, 35+ s at boot for Utage's 19,585 (worse on
    # a phone's shared storage). sys/ alone is enough: fst.bin lists every disc file with its size, so a
    # mod still gets its own key. The relative name is computed lexically, without touching the disk.
    ('include/nand_path.h',
     '    for (std::filesystem::recursive_directory_iterator it(root, ec), end; !ec && it != end; it.increment(ec)) {',
     '    // Utage: sys/ only (fst.bin carries every file\'s size); the whole folder is 19,585 files.\n'
     '    const std::filesystem::path scan = std::filesystem::is_directory(root / "sys", ec) ? root / "sys" : root;\n'
     '    for (std::filesystem::recursive_directory_iterator it(scan, ec), end; !ec && it != end; it.increment(ec)) {'),
    ('include/nand_path.h',
     '            const auto relative = std::filesystem::relative(it->path(), root, fileError).generic_u8string();',
     '            const auto relative = it->path().lexically_relative(root).generic_u8string();'),
    # IOS_Seek (synchronous, 0x805A68D0: builds IPC command 5 like IOS_Read/IOS_Write next to it): Basara
    # never called it, so only IOS_SeekAsync had an HLE. Utage's NANDSeek runs the real IPC code: no IOS
    # behind it, an error comes back, and the game's NAND fatal-error loop (0x807EFDA0: dimmed screen,
    # "Wii本体保存メモリ..." message, OSSleepTicks forever) took over while copying files to NAND /tmp.
    ('src/hle/ios.cpp',
     'PPC_NATIVE_OVERRIDE_VOID(805A67F0, IOS_SeekAsync_HLE, (CpuContext* ctx), (ctx));\n',
     'PPC_NATIVE_OVERRIDE_VOID(805A67F0, IOS_SeekAsync_HLE, (CpuContext* ctx), (ctx));\n\n'
     '// Utage: IOS_Seek, the synchronous one (see tools/u_manual.py).\n'
     'extern "C" void IOS_Seek_HLE_utage(CpuContext* ctx) {\n'
     '    const uint32_t fd = ctx->gpr[3];\n'
     '    const int32_t offset = static_cast<int32_t>(ctx->gpr[4]);\n'
     '    const int32_t whence = static_cast<int32_t>(ctx->gpr[5]);\n'
     '    SetIosReturn(ctx, NAND_IOS_Seek_HLE(fd, offset, whence));\n'
     '}\n'
     'PPC_NATIVE_OVERRIDE_VOID(805A68D0, IOS_Seek_HLE_utage, (CpuContext* ctx), (ctx));\n'),
    # NAND /tmp is emptied at every boot on the console. Here it kept what earlier runs left, 0-byte
    # copies from failed runs among them, and the game took those as its cached files.
    ('src/hle/storage/nand_fs.cpp',
     '        g_dolphinWiiBase = RuntimeNandPath::DiscoverNandRootPath();\n',
     '        g_dolphinWiiBase = RuntimeNandPath::DiscoverNandRootPath();\n'
     '        std::error_code tmpError;  // Utage: the console empties /tmp at boot\n'
     '        std::filesystem::remove_all(g_dolphinWiiBase / "tmp", tmpError);\n'),
    # IOS/NAND completion callbacks ran inside the async call itself (queued, then drained at once),
    # i.e. before IOS_OpenAsync & co. returned. On hardware they come later through the IPC
    # interrupt, and code that sets a "waiting" state after the async call returns would have its
    # callback's "done" overwritten. They now stay queued for the next alarm-queue pump (idle loop,
    # retrace, interrupt restore), which drains them and reschedules, like the IPC interrupt.
    ('src/hle/storage/nand_async.cpp',
     '        g_pendingNandCallbacks.push_back({callbackPtr, result, commandBlock});\n    }\n\n'
     '    if (g_nandCallbackDrainDepth == 0) {\n        NandProcessPendingCallbacks(nullptr, 64);\n    }\n}\n',
     '        g_pendingNandCallbacks.push_back({callbackPtr, result, commandBlock});\n    }\n'
     '    // Utage: delivered by the next ProcessAlarmQueue pump, never inside the async call.\n}\n'),
    # SCGetLanguage: NSMBW's USA logic answered 1 (English). Utage is a Japanese disc for Japanese
    # consoles (SC_LANG_JAPANESE = 0; the disc has rom/jpn only). With 0 it caches the Japanese HOME
    # menu (hbm_jpn.hbm) to NAND /tmp at boot as on a Japanese Wii.
    ('src/hle/sc.cpp',
     '        const uint32_t code = chosen == "es" ? 4u : chosen == "fr" ? 3u : 1u;\n',
     '        const uint32_t code = 0u;  // Utage: SC_LANG_JAPANESE (Japanese disc and console)\n'),
    # Utage save manager (singleton r13-0x644C = 0x808F40D4, state at +0xF30C under its mutex): the main
    # thread posts a request (state 2) and spins "while (state != 0)" in 0x8010E74C / 0x8010E7C0; the
    # worker thread polls every 5 ms (0x807F28F8: state 2? else OSSleepTicks(5 ms)). On hardware the
    # worker's alarm preempts the spinner; here the spin starved the host loop (no alarms, no
    # retraces): frozen on the "Load" dialog. From those two loops, the busy query now waits one
    # retrace while the manager is busy, which parks the main thread and lets the worker run.
    ('src/hle/vi.cpp',
     'PPC_NATIVE_OVERRIDE_VOID(805CF540, VIWaitForRetrace_HLE_801b99ec, (CpuContext* ctx), (ctx));\n',
     'PPC_NATIVE_OVERRIDE_VOID(805CF540, VIWaitForRetrace_HLE_801b99ec, (CpuContext* ctx), (ctx));\n'
     '\n'
     '// Utage: the save manager\'s busy query (0x8010EA8C, state != 0). See tools/u_manual.py.\n'
     'extern "C" void UtageSaveBusy_HLE_8010ea8c(CpuContext* ctx)\n'
     '{\n'
     '    CpuContext* cpu = ctx ? ctx : &GetPersistentCpuContext();\n'
     '    const uint32_t caller = cpu->lr;\n'
     '    cpu->gpr[3] = ::Memory::Read32(0x808F40D4u);  // the manager (r13-0x644C)\n'
     '    InvokeIndirectCpu(0x807F187Cu, cpu);          // its state, read under its mutex\n'
     '    const uint32_t busy = cpu->gpr[3] != 0 ? 1u : 0u;\n'
     '    if (busy && (caller == 0x8010E77Cu || caller == 0x8010E7DCu)) {\n'
     '        VIWaitForRetrace_HLE_801b99ec(cpu);  // the spin loops: give the worker a frame\n'
     '    }\n'
     '    ViSetR3(cpu, busy);\n'
     '}\n'
     'PPC_NATIVE_OVERRIDE_VOID(8010EA8C, UtageSaveBusy_HLE_8010ea8c, (CpuContext* ctx), (ctx));\n'),
    # RunQueueBits out of step with RunQueue: at the stuck "Load" dialog RunQueue[2] held a READY
    # thread (priority 2) while its bit was clear, so SelectThread never saw it and the main thread
    # (priority 16) ran on alone. SelectThread now rebuilds the bits from the queue heads first (the
    # SDK's invariant: bit set <=> queue not empty), logging each correction.
    ('src/hle/os/os_scheduler.cpp',
     'extern "C" void SelectThread_801a9c08(CpuContext* ctx)\n{\n'
     '    CpuContext* cpu = ctx ? ctx : &GetPersistentCpuContext();\n'
     '    const uint32_t forceSwitch = cpu->gpr[3];\n\n'
     '    ProcessSleepTimers(cpu);\n',
     'namespace {\n'
     '// Utage: RunQueueBits from the RunQueue heads (see tools/u_manual.py).\n'
     'void ResyncRunQueueBits()\n'
     '{\n'
     '    uint32_t bits = 0;\n'
     '    for (uint32_t q = 0; q < 32u; ++q) {\n'
     '        if (::Memory::Read32(kThreadQueueArrayAddr + q * 8u) != 0) {\n'
     '            bits |= 1u << (31u - q);\n'
     '        }\n'
     '    }\n'
     '    const uint32_t old = ::Memory::Read32(kSchedulerPendingFlagAddr);\n'
     '    if (bits != old) {\n'
     '        static uint32_t s_reports = 0;\n'
     '        if (s_reports < 20) {\n'
     '            ++s_reports;\n'
     '            RT_LOGF(RT_TAG_OS, "SelectThread: RunQueueBits 0x%08X -> 0x%08X (from the queue heads)\\n", old, bits);\n'
     '        }\n'
     '        ::Memory::Write32(kSchedulerPendingFlagAddr, bits);\n'
     '    }\n'
     '}\n'
     '} // namespace\n\n'
     'extern "C" void SelectThread_801a9c08(CpuContext* ctx)\n{\n'
     '    CpuContext* cpu = ctx ? ctx : &GetPersistentCpuContext();\n'
     '    const uint32_t forceSwitch = cpu->gpr[3];\n\n'
     '    ProcessSleepTimers(cpu);\n'
     '    ResyncRunQueueBits();\n'),
    # GXDrawDone: on the console the caller sleeps on an OS queue until the GPU's draw-done interrupt,
    # so other threads run meanwhile. The HLE waited for aurora on the host thread (~13 ms a frame on a
    # phone) with no guest thread able to run: Utage's resource job thread and loader, which work in
    # small steps with 1 ms sleeps between them, only got the leftovers between frames, and the
    # "読み込み中" loading screen after the opening crawled. The main thread now parks 0.5 ms at a time
    # (up to 6 ms) before waiting for aurora, but only while that buys something: a guest thread is
    # ready, or a sleep timer is armed and the frame is still inside its 60 Hz budget (loading screens).
    # It stops as soon as the GX thread has drawn everything. Parking for the timers alone in every
    # frame (the first version) cost a busy battle about 6 ms a frame: the game thread slept 1 ms
    # seven times a frame, 23% of its time (Poco X6 sched trace, 2026-11-23).
    ('src/hle/gx/gx_stubs.cpp',
     'extern "C" void GX__DrawDone_8016eab0() {\n'
     '    try { Memory::Write8(kGxDrawDoneFlagAddr, 0); } catch (...) {}\n'
     '    GXDrawDone(); GX__FinishInterruptHandler_8016ed94();\n}\n',
     '// Utage: let other guest threads run while the GPU drains (see tools/u_manual.py).\n'
     'namespace OsHleInternal { uint64_t NextSleepTimerTicks(); }\n'
     'extern "C" void OS__SleepTicks_HLE_801aaca8(CpuContext* ctx);\n'
     'extern "C" bool AuroraGxThreadEnabled();\n'
     'extern "C" uint64_t AuroraGxThreadMark();\n'
     'extern "C" bool AuroraGxThreadMarkReached(uint64_t ticket);\n'
     'uint64_t VI_HLE_SinceRetraceNanos();\n'
     'static void UtageYieldWhileGpuDrains() {\n'
     '    CpuContext* cpu = TryGetCpuContext();\n'
     '    if (!cpu) return;\n'
     '    const bool gxThread = AuroraGxThreadEnabled();\n'
     '    const uint64_t mark = gxThread ? AuroraGxThreadMark() : 0;\n'
     '    constexpr uint64_t kFrameBudgetNanos = 12000000;  // well inside a 60 Hz frame\n'
     '    const auto start = std::chrono::steady_clock::now();\n'
     '    while (std::chrono::steady_clock::now() - start < std::chrono::milliseconds(6)) {\n'
     '        if (gxThread && AuroraGxThreadMarkReached(mark)) break;  // drawn: nothing left to wait for\n'
     '        const bool ready = Memory::Read32(0x808F3A60u) != 0;  // RunQueueBits\n'
     '        const bool timers = OsHleInternal::NextSleepTimerTicks() != std::numeric_limits<uint64_t>::max();\n'
     '        if (!ready && !(timers && VI_HLE_SinceRetraceNanos() < kFrameBudgetNanos)) break;\n'
     '        const uint32_t r3 = cpu->gpr[3], r4 = cpu->gpr[4];\n'
     '        cpu->gpr[3] = 0;\n'
     '        cpu->gpr[4] = 30375u;  // 0.5 ms of time base (243 MHz / 4 / 2000)\n'
     '        OS__SleepTicks_HLE_801aaca8(cpu);\n'
     '        cpu->gpr[3] = r3;\n'
     '        cpu->gpr[4] = r4;\n'
     '    }\n'
     '}\n\n'
     'extern "C" void GX__DrawDone_8016eab0() {\n'
     '    try { Memory::Write8(kGxDrawDoneFlagAddr, 0); } catch (...) {}\n'
     '    UtageYieldWhileGpuDrains();\n'
     '    GXDrawDone(); GX__FinishInterruptHandler_8016ed94();\n}\n'),
    ('src/hle/gx/gx_stubs.cpp', '#include "runtime_log.h"\n',
     '#include "runtime_log.h"\n#include "isa/ppc_isa_context.h"\n#include <chrono>\n#include <limits>\n'),
    # Camera distance in battle: the view's projection as it is loaded into GX (basara_frameskip.cpp,
    # UtageWidenProjection).
    ('src/hle/gx/gx_transform.cpp', 'extern "C" void GX__SetProjection_8017301c(uint32_t ma, uint32_t pt) {\n',
     'void UtageWidenProjection(float* m, uint32_t lr);\n\n'
     'extern "C" void GX__SetProjection_8017301c(uint32_t ma, uint32_t pt) {\n'),
    ('src/hle/gx/gx_transform.cpp',
     '    BasaraHud_SetProjection(pt == GX_ORTHOGRAPHIC, m[0]);\n    GXSetProjection(m, (GXProjectionType)pt);\n',
     '    if (pt == GX_PERSPECTIVE) {\n'
     '        if (const CpuContext* cpu = TryGetCpuContext()) UtageWidenProjection(m, cpu->lr);\n'
     '    }\n'
     '    BasaraHud_SetProjection(pt == GX_ORTHOGRAPHIC, m[0]);\n    GXSetProjection(m, (GXProjectionType)pt);\n'),
    # How far the current frame is from its retrace (gx_stubs.cpp's GXDrawDone yield).
    ('src/hle/vi.cpp', 'uint64_t VI_HLE_IdleNanosTotal() {\n',
     'uint64_t VI_HLE_SinceRetraceNanos() {\n'
     '    std::lock_guard<std::mutex> lock(g_viMutex);\n'
     '    return static_cast<uint64_t>(std::max<int64_t>(0, std::chrono::duration_cast<std::chrono::nanoseconds>(\n'
     '        Clock::now() - g_vi.lastRetrace).count()));\n'
     '}\n\n'
     'uint64_t VI_HLE_IdleNanosTotal() {\n'),
    # Diagnostic: per second, how many GX_QUADS draws of each vertex count (immediate GXBegin and raw FIFO),
    # to tell a one-glyph text draw from a multi-glyph draw that renders only its first quad.
    ('src/hle/gx/gx_vertex.cpp',
     'extern "C" void GX__Begin_8016f0f0(uint32_t t, uint32_t vf, uint32_t nv) {\n',
     'void UtageQuadDiag(uint32_t prim, uint32_t nv, const char* path) {  // Utage diagnostic\n'
     '    static std::mutex s_m;\n'
     '    static std::map<std::pair<std::string, uint32_t>, uint32_t> s_counts;\n'
     '    static auto s_last = std::chrono::steady_clock::now();\n'
     '    std::lock_guard<std::mutex> lock(s_m);\n'
     '    std::string key = std::string(path) + "/p" + std::to_string(prim);\n'
     '    if (nv == 4 && g_currentCpuContext) { char lr[16]; std::snprintf(lr, sizeof(lr), "@%08X", g_currentCpuContext->lr); key += lr; }\n'
     '    ++s_counts[{key, nv}];\n'
     '    const auto now = std::chrono::steady_clock::now();\n'
     '    if (now - s_last < std::chrono::seconds(5)) return;\n'
     '    s_last = now;\n'
     '    std::string line;\n'
     '    for (const auto& [k, n] : s_counts) line += " " + k.first + ":" + std::to_string(k.second) + "x" + std::to_string(n);\n'
     '    RT_LOGF(RT_TAG_GX, "[quads] 5s:%s\\n", line.c_str());\n'
     '    s_counts.clear();\n'
     '}\n\n'
     'extern "C" void GX__Begin_8016f0f0(uint32_t t, uint32_t vf, uint32_t nv) {\n'
     '    UtageQuadDiag(t, nv, "begin");\n'),
    ('src/hle/gx/gx_vertex.cpp', '#include <cstdio>\n', '#include <cstdio>\n#include <map>\n#include <mutex>\n#include <string>\n#include <chrono>\n#include "isa/ppc_isa_context.h"\n'),
    ('src/hle/gx/gx_fifo.cpp',
     'static bool TrySubmitRawDirectFifoDraw(const uint8_t* packet, uint32_t packetBytes, GXPrimitive prim,\n',
     'void UtageQuadDiag(uint32_t prim, uint32_t nv, const char* path);  // Utage diagnostic (gx_vertex.cpp)\n'
     'static bool TrySubmitRawDirectFifoDraw(const uint8_t* packet, uint32_t packetBytes, GXPrimitive prim,\n'),
    ('src/hle/gx/gx_fifo.cpp',
     '            const GXPrimitive prim = OpcodeToGXPrimitive(cmd);\n'
     '            uint32_t rawVertexSize = 0;\n',
     '            const GXPrimitive prim = OpcodeToGXPrimitive(cmd);\n'
     '            UtageQuadDiag(prim, vtxCount, "fifo");\n'
     '            uint32_t rawVertexSize = 0;\n'),
    ('src/hle/gx/gx_dl.cpp',
     '        ApplyAuroraVtxStateForDlBegin(vtxfmt);\n        GXBegin(OpcodeToGXPrimitive(opcode), vtxfmt, vtxCount);\n',
     '        ApplyAuroraVtxStateForDlBegin(vtxfmt);\n        UtageQuadDiag(OpcodeToGXPrimitive(opcode), vtxCount, "dl");  // Utage diagnostic\n'
     '        GXBegin(OpcodeToGXPrimitive(opcode), vtxfmt, vtxCount);\n'),
    ('src/hle/gx/gx_dl.cpp', 'extern "C" bool AuroraGxThreadMarkReached(uint64_t ticket);\n',
     'extern "C" bool AuroraGxThreadMarkReached(uint64_t ticket);\n'
     'void UtageQuadDiag(uint32_t prim, uint32_t nv, const char* path);  // Utage diagnostic (gx_vertex.cpp)\n'),
    # Diagnostic: OSDisableScheduler / OSEnableScheduler (0x805C25C0 / 0x805C2600: Reschedule += / -= 1
    # under disabled interrupts, the old value returned) as HLEs that remember who last raised the count
    # from 0 (thread, caller), printed with the [sched] line: during the stuck loading screen the count
    # sat at 1 and SelectThread never switched.
    ('src/hle/os/os_scheduler.cpp',
     'extern "C" void SelectThread_801a9c08(CpuContext* ctx)\n{\n',
     'static uint32_t g_utageSchedRaiseThread = 0, g_utageSchedRaiseLr = 0, g_utageSchedRaises = 0;\n'
     'extern "C" void UtageOSDisableScheduler(CpuContext* ctx)\n'
     '{\n'
     '    const int32_t irq = OS__DisableInterrupts_801a65ac();\n'
     '    const uint32_t old = ::Memory::Read32(kSchedulerIdleFlagAddr);\n'
     '    ::Memory::Write32(kSchedulerIdleFlagAddr, old + 1u);\n'
     '    if (old == 0) {\n'
     '        g_utageSchedRaiseThread = ::Memory::Read32(kOSRunningContextAddr);\n'
     '        g_utageSchedRaiseLr = ctx->lr;\n'
     '        ++g_utageSchedRaises;\n'
     '    }\n'
     '    OS__RestoreInterrupts_801a65d4(irq);\n'
     '    ctx->gpr[3] = old;\n'
     '}\n'
     'PPC_NATIVE_OVERRIDE_VOID(805C25C0, UtageOSDisableScheduler, (CpuContext* ctx), (ctx));\n'
     'extern "C" void UtageOSEnableScheduler(CpuContext* ctx)\n'
     '{\n'
     '    const int32_t irq = OS__DisableInterrupts_801a65ac();\n'
     '    const uint32_t old = ::Memory::Read32(kSchedulerIdleFlagAddr);\n'
     '    ::Memory::Write32(kSchedulerIdleFlagAddr, old - 1u);\n'
     '    OS__RestoreInterrupts_801a65d4(irq);\n'
     '    ctx->gpr[3] = old;\n'
     '}\n'
     'PPC_NATIVE_OVERRIDE_VOID(805C2600, UtageOSEnableScheduler, (CpuContext* ctx), (ctx));\n\n'
     'extern "C" void SelectThread_801a9c08(CpuContext* ctx)\n{\n'),
    # Two GX hooks the remap put on game code (tiny bodies that many functions share): GXSetTevDirect
    # on 0x80343CF4 (a game function starting "li r4,-1; li r5,0") and GXInitTexObjUserData on 0x800303CC
    # (a game setter). The SDK ones are 0x805A39B0 (calls GXSetTevIndirect 0x805A3610, Dolphin name) and
    # 0x805A2A50 ("stw r4,0x10(r3); blr" after GXInitTexObjMaxAniso). Those game functions run natively again.
    ('src/hle/gx/gx_indirect.cpp',
     'PPC_NATIVE_OVERRIDE_VOID(80343CF4, GX__SetTevDirect_80171b58, (uint32_t s), (s));\n',
     'PPC_NATIVE_OVERRIDE_VOID(805A39B0, GX__SetTevDirect_80171b58, (uint32_t s), (s));  // Utage GXSetTevDirect\n'),
    ('src/hle/gx/gx_texture.cpp',
     'PPC_NATIVE_OVERRIDE_VOID(800303CC, GX__InitTexObjUserData_80170be8,\n',
     'PPC_NATIVE_OVERRIDE_VOID(805A2A50, GX__InitTexObjUserData_80170be8,  // Utage GXInitTexObjUserData\n'),
    # VI startup retraces: g_catchUpRetraceNanos starts at kStartupRetraces (2 ms retraces, plus a
    # catch-up retrace on every idle poll) until Basara's main-loop hook (basara_frameskip, 0x802BE4F4)
    # sets its own value at its first frame. Utage has no such hook, so the mode never ended: the
    # retrace count ran into the tens of millions and the game's frame clock with it (message text
    # stopped at its first character). Utage starts in normal 60 Hz retraces.
    ('src/hle/vi.cpp',
     'std::atomic<int64_t> g_catchUpRetraceNanos{kStartupRetraces};\n',
     'std::atomic<int64_t> g_catchUpRetraceNanos{0};  // Utage: no Basara main-loop hook ends the startup mode\n'),
    # A thread whose entry function returns. On hardware it returns into OSExitThread(r3), which
    # terminates the thread and reschedules. The fiber wrapper instead cleared the OS running/current
    # thread to 0 and switched straight to the scheduler fiber, i.e. resumed the main thread wherever it
    # had last switched away, picked by nobody and possibly still meant to be waiting. With running = 0
    # every later SelectThread returned at once: no thread switch ever again. Basara's threads never
    # return; Utage's MT Framework workers do (the NAND cache copier, ~35 s in), and the loader then
    # starved on the "読み込み中" screen. A returning entry now goes through the OSExitThread HLE (the
    # old cleanup + scheduler switch stays as the fallback if no switch happens).
    ('src/fiber_manager.cpp', '#include "system_bridge.h"\n',
     '#include "system_bridge.h"\n'
     'extern "C" void OSExitThread_HLE_801aa0f0(CpuContext* ctx);  // Utage: returning thread entries\n'),
    ('src/fiber_manager.cpp',
     '    // Thread entry functions normally return into OSExitThread on hardware.\n',
     '    // Utage: exit the way the console does, through OSExitThread with the entry\'s return value.\n'
     '    if (Memory::Read32(kOSRunningContextAddr) == guestThreadAddr) {\n'
     '        OSExitThread_HLE_801aa0f0(cpu);\n'
     '    }\n\n'
     '    // Thread entry functions normally return into OSExitThread on hardware.\n'),
    # Diagnostic: a host backtrace (offsets into libmain.so) of SelectThread calls made with the
    # scheduler disabled and no running thread, every 3 s, to see which runtime path runs guest code there.
    ('src/hle/os/os_scheduler.cpp',
     'static uint32_t g_utageSchedRaiseThread = 0, g_utageSchedRaiseLr = 0, g_utageSchedRaises = 0;\n',
     'static uint32_t g_utageSchedRaiseThread = 0, g_utageSchedRaiseLr = 0, g_utageSchedRaises = 0;\n'
     '#if defined(__ANDROID__)\n'
     '#include <unwind.h>\n'
     '#include <dlfcn.h>\n'
     'namespace {\n'
     'struct UtageBt { uintptr_t pcs[48]; int n = 0; };\n'
     '_Unwind_Reason_Code UtageBtStep(struct _Unwind_Context* c, void* arg) {\n'
     '    auto* bt = static_cast<UtageBt*>(arg);\n'
     '    const uintptr_t pc = _Unwind_GetIP(c);\n'
     '    if (pc != 0 && bt->n < 48) bt->pcs[bt->n++] = pc;\n'
     '    return bt->n < 48 ? _URC_NO_REASON : _URC_END_OF_STACK;\n'
     '}\n'
     '} // namespace\n'
     'static void UtageLogHostBacktrace() {\n'
     '    UtageBt bt;\n'
     '    _Unwind_Backtrace(UtageBtStep, &bt);\n'
     '    Dl_info info{};\n'
     '    uintptr_t base = 0;\n'
     '    if (dladdr(reinterpret_cast<void*>(&UtageLogHostBacktrace), &info)) base = reinterpret_cast<uintptr_t>(info.dli_fbase);\n'
     '    std::string line;\n'
     '    char item[24];\n'
     '    for (int i = 0; i < bt.n; ++i) {\n'
     '        std::snprintf(item, sizeof(item), " 0x%lx", static_cast<unsigned long>(bt.pcs[i] - base));\n'
     '        line += item;\n'
     '    }\n'
     '    RT_LOGF(RT_TAG_OS, "[sched] host bt:%s\\n", line.c_str());\n'
     '}\n'
     '#else\n'
     'static void UtageLogHostBacktrace() {}\n'
     '#endif\n'),
    # Diagnostic: what SelectThread sees (every 3 s) and the switches it makes (rate-limited).
    ('src/hle/os/os_scheduler.cpp',
     '    ProcessSleepTimers(cpu);\n    ResyncRunQueueBits();\n',
     '    ProcessSleepTimers(cpu);\n    ResyncRunQueueBits();\n'
     '    {  // Utage diagnostic\n'
     '        static uint64_t s_calls = 0;\n'
     '        static std::chrono::steady_clock::time_point s_last{};\n'
     '        ++s_calls;\n'
     '        const auto now = std::chrono::steady_clock::now();\n'
     '        if (now - s_last > std::chrono::seconds(3)) {\n'
     '            s_last = now;\n'
     '            RT_LOGF(RT_TAG_OS, "[sched] calls=%llu force=%u idle=%u cur=0x%08X run=0x%08X pending=0x%08X lr=0x%08X fiber=0x%08X raised-by 0x%08X lr 0x%08X (x%u)\\n",\n'
     '                    static_cast<unsigned long long>(s_calls), cpu->gpr[3], ::Memory::Read32(kSchedulerIdleFlagAddr),\n'
     '                    ::Memory::Read32(kOSCurrentContextAddr), ::Memory::Read32(kOSRunningContextAddr),\n'
     '                    ::Memory::Read32(kSchedulerPendingFlagAddr), cpu->lr,\n'
     '                    Fiber::GuestFiberManager::IsInitialized() ? Fiber::GuestFiberManager::GetCurrentGuestThread() : 0u,\n'
     '                    g_utageSchedRaiseThread, g_utageSchedRaiseLr, g_utageSchedRaises);\n'
     '            if (::Memory::Read32(kSchedulerIdleFlagAddr) != 0 && ::Memory::Read32(kOSRunningContextAddr) == 0) {\n'
     '                UtageLogHostBacktrace();\n'
     '            }\n'
     '        }\n'
     '    }\n'),
    ('src/hle/os/os_scheduler.cpp',
     '    TryInvokeSwitchCallback(runningContext, nextThread, cpu);\n',
     '    {  // Utage diagnostic\n'
     '        static uint32_t s_switches = 0;\n'
     '        if (++s_switches <= 40 || (s_switches % 500) == 0) {\n'
     '            RT_LOGF(RT_TAG_OS, "[sched] switch #%u 0x%08X -> 0x%08X (prio %d)\\n", s_switches, runningContext, nextThread,\n'
     '                    static_cast<int>(priorityLevel));\n'
     '        }\n'
     '    }\n'
     '    TryInvokeSwitchCallback(runningContext, nextThread, cpu);\n'),
    # Diagnostic: the VI watchdog also looks at 30-60 s and dumps the guest threads whenever the frame
    # count stopped moving since its last look (Utage froze on the save-load dialog after the strap screen).
    ('src/hle/vi.cpp',
     '            const auto start = std::chrono::steady_clock::now();\n'
     '            for (const int seconds : {12, 20}) {\n',
     '            const auto start = std::chrono::steady_clock::now();\n'
     '            uint32_t prevFrames = 0;  // Utage: also dump when frames stop advancing later on\n'
     '            for (const int seconds : {12, 20, 30, 40, 50, 60, 80, 100, 120}) {\n'),
    ('src/hle/vi.cpp',
     '                if (frames > 2 && !black) {  // Basara: also dump when stalled after the first frame\n',
     '                const bool advanced = frames != prevFrames;\n'
     '                prevFrames = frames;\n'
     '                if (frames > 2 && !black && advanced && seconds != 100 && seconds != 120) {  // Basara: also dump when stalled after the first frame; Utage diagnostic: always at 100/120 s\n'),
    # Diagnostic: distinct pixel format / alpha update / dst alpha / color update calls, once each.
    ('src/hle/gx/gx_pixel.cpp', '// gx_pixel.cpp - Pixel Processing, Blending, and Fog\n#include "gx_internal.h"\n',
     '// gx_pixel.cpp - Pixel Processing, Blending, and Fog\n#include "gx_internal.h"\n#include "runtime_log.h"\n#include <cstdio>\n#include <set>\n#include <string>\n'
     'static void UtagePixDiag(const char* what, uint32_t a, uint32_t b) {  // Utage diagnostic\n'
     '    static std::set<std::string> s_seen;\n'
     '    char key[64]; std::snprintf(key, sizeof(key), "%s %u %u", what, a, b);\n'
     '    if (s_seen.size() < 100 && s_seen.insert(key).second) {\n'
     '        const CpuContext* cpu = TryGetCpuContext();\n'
     '        RT_LOGF(RT_TAG_GX, "[pixdiag] %s lr %08X\\n", key, cpu ? cpu->lr : 0);\n'
     '    }\n'
     '}\n'),
    ('src/hle/gx/gx_pixel.cpp',
     'extern "C" void GX__SetPixelFmt_80172888(uint32_t pf, uint32_t zf) {\n',
     'extern "C" void GX__SetPixelFmt_80172888(uint32_t pf, uint32_t zf) {\n'
     '    UtagePixDiag("pixelfmt", pf, zf);\n'),
    ('src/hle/gx/gx_pixel.cpp',
     'extern "C" void GX__SetAlphaUpdate_801727f8(uint32_t en) {\n',
     'extern "C" void GX__SetAlphaUpdate_801727f8(uint32_t en) {\n    UtagePixDiag("alphaupdate", en, 0);\n'),
    ('src/hle/gx/gx_pixel.cpp',
     'extern "C" void GX__SetDstAlpha_8017295c(uint32_t en, uint32_t a) {\n',
     'extern "C" void GX__SetDstAlpha_8017295c(uint32_t en, uint32_t a) {\n    UtagePixDiag("dstalpha", en, a);\n'),
    # Diagnostic: distinct TEV compare ops (op >= 8) and swap tables, once each.
    ('src/hle/gx/gx_tev.cpp', '#include "runtime_log.h"\n', '#include "runtime_log.h"\n#include <cstdio>\n#include <set>\n#include <string>\n'),
    ('src/hle/gx/gx_tev.cpp',
     'extern "C" void GX__SetTevColorOp_80171d60(uint32_t s, uint32_t op, uint32_t b, uint32_t sc, uint32_t cl, uint32_t or_) {\n',
     'static void UtageTevDiag(const char* what, uint32_t a, uint32_t b, uint32_t c, uint32_t d, uint32_t e, uint32_t f) {  // Utage diagnostic\n'
     '    static std::set<std::string> s_seen;\n'
     '    char key[96]; std::snprintf(key, sizeof(key), "%s %u %u %u %u %u %u", what, a, b, c, d, e, f);\n'
     '    if (s_seen.size() < 200 && s_seen.insert(key).second) {\n'
     '        const CpuContext* cpu = TryGetCpuContext();\n'
     '        RT_LOGF(RT_TAG_GX, "[tevdiag] %s lr %08X\\n", key, cpu ? cpu->lr : 0);\n'
     '    }\n'
     '}\n\n'
     'extern "C" void GX__SetTevColorOp_80171d60(uint32_t s, uint32_t op, uint32_t b, uint32_t sc, uint32_t cl, uint32_t or_) {\n'
     '    if (op >= 8) UtageTevDiag("colorop", s, op, b, sc, cl, or_);\n'),
    ('src/hle/gx/gx_tev.cpp',
     'extern "C" void GX__SetTevAlphaOp_80171db8(uint32_t s, uint32_t op, uint32_t b, uint32_t sc, uint32_t cl, uint32_t or_) {\n',
     'extern "C" void GX__SetTevAlphaOp_80171db8(uint32_t s, uint32_t op, uint32_t b, uint32_t sc, uint32_t cl, uint32_t or_) {\n'
     '    if (op >= 8) UtageTevDiag("alphaop", s, op, b, sc, cl, or_);\n'),
    ('src/hle/gx/gx_tev.cpp',
     'extern "C" void GX__SetTevSwapModeTable_8017200c(uint32_t id, uint32_t r, uint32_t g, uint32_t b, uint32_t a) {\n',
     'extern "C" void GX__SetTevSwapModeTable_8017200c(uint32_t id, uint32_t r, uint32_t g, uint32_t b, uint32_t a) {\n'
     '    UtageTevDiag("swaptable", id, r, g, b, a, 0);\n'),
    # Diagnostic: every 5 s, the last perspective projection, viewport and immediate position matrices.
    ('src/hle/gx/gx_transform.cpp',
     '    const uint32_t* raw=(const uint32_t*)GuestToHostPtr(ma); float m[12];\n    SwapBeF32ArrayToHost(raw, m, 12);\n    GXLoadPosMtxImm((float(*)[4])m, id);\n',
     '    const uint32_t* raw=(const uint32_t*)GuestToHostPtr(ma); float m[12];\n    SwapBeF32ArrayToHost(raw, m, 12);\n    GXLoadPosMtxImm((float(*)[4])m, id);\n'
     '    {  // Utage diagnostic\n'
     '        static uint32_t s_count = 0; static auto s_last = std::chrono::steady_clock::now();\n'
     '        static uint32_t s_ids[64] = {};\n'
     '        ++s_count; ++s_ids[id & 63];\n'
     '        const auto now = std::chrono::steady_clock::now();\n'
     '        if (now - s_last > std::chrono::seconds(5)) {\n'
     '            s_last = now;\n'
     '            std::fprintf(stderr, "[mtx] %u posmtx/5s; id %u: %.3f %.3f %.3f %.2f | %.3f %.3f %.3f %.2f | %.3f %.3f %.3f %.2f; proj %.3f %.3f %.3f %.3f %.3f %.3f %.3f; vp %.1f %.1f %.1f %.1f %.3f %.3f\\n",\n'
     '                s_count, id, m[0], m[1], m[2], m[3], m[4], m[5], m[6], m[7], m[8], m[9], m[10], m[11],\n'
     '                g_projectionVector[0], g_projectionVector[1], g_projectionVector[2], g_projectionVector[3], g_projectionVector[4], g_projectionVector[5], g_projectionVector[6],\n'
     '                g_viewportState[0], g_viewportState[1], g_viewportState[2], g_viewportState[3], g_viewportState[4], g_viewportState[5]);\n'
     '            std::string ids;\n'
     '            for (int i = 0; i < 64; ++i) if (s_ids[i]) { ids += " " + std::to_string(i) + ":" + std::to_string(s_ids[i]); s_ids[i] = 0; }\n'
     '            std::fprintf(stderr, "[mtx] ids%s\\n", ids.c_str());\n'
     '            s_count = 0;\n'
     '        }\n'
     '    }\n'),
    ('src/hle/gx/gx_transform.cpp', '#include <utility>\n', '#include <utility>\n#include <chrono>\n'),
    # Locked-cache DMA. MT Framework computes bone matrices in the locked cache and moves them with
    # LCLoadBlocks / LCStoreBlocks / LCStoreData (through tail-call wrappers 0x8060FCA0/B0/C0). The
    # native functions only program the DMA_U/DMA_L SPRs, which nothing emulates, so the matrix
    # palette the battle display lists load with GX_LOAD_INDX_A/B/C stayed zero and every skinned
    # model exploded into screen-sized polygons. The NSMBW-era synchronous copies, at Utage addresses.
    # Diagnostic: the first locked-cache transfers and a count every 5 s.
    ('src/hle/os/os_cache.cpp',
     'extern "C" void LCLoadBlocks_HLE_801a1894(CpuContext* ctx)\n{\n',
     'static void UtageLcDiag(const char* what, uint32_t dst, uint32_t src, uint32_t len) {  // Utage diagnostic\n'
     '    static uint32_t s_first = 0, s_count = 0; static auto s_last = std::chrono::steady_clock::now();\n'
     '    ++s_count;\n'
     '    if (s_first < 12) { ++s_first; RT_LOGF(RT_TAG_OS, "[lc] %s dst %08X src %08X len %u\\n", what, dst, src, len); }\n'
     '    const auto now = std::chrono::steady_clock::now();\n'
     '    if (now - s_last > std::chrono::seconds(5)) { s_last = now; RT_LOGF(RT_TAG_OS, "[lc] %u transfers/5s, last %s dst %08X src %08X len %u\\n", s_count, what, dst, src, len); s_count = 0; }\n'
     '}\n\n'
     'extern "C" void LCLoadBlocks_HLE_801a1894(CpuContext* ctx)\n{\n'
     '    UtageLcDiag("load", (uint32_t)ctx->gpr[3], (uint32_t)ctx->gpr[4], DecodeLcBlockCount((uint32_t)ctx->gpr[5]) * kCacheOpLineSize);\n'),
    ('src/hle/os/os_cache.cpp', '#include <cstring>\n', '#include <cstring>\n#include <chrono>\n'),
    ('src/hle/os/os_cache.cpp',
     'extern "C" uint32_t LCStoreData_HLE_801a18dc(CpuContext* ctx)\n{\n',
     'extern "C" uint32_t LCStoreData_HLE_801a18dc(CpuContext* ctx)\n{\n'
     '    UtageLcDiag("storedata", (uint32_t)ctx->gpr[3], (uint32_t)ctx->gpr[4], (uint32_t)ctx->gpr[5]);\n'),
    ('src/hle/os/os_cache.cpp',
     'extern "C" void LCStoreBlocks_HLE_801a18b8(CpuContext* ctx)\n{\n',
     'extern "C" void LCStoreBlocks_HLE_801a18b8(CpuContext* ctx)\n{\n'
     '    UtageLcDiag("store", (uint32_t)ctx->gpr[3], (uint32_t)ctx->gpr[4], DecodeLcBlockCount((uint32_t)ctx->gpr[5]) * kCacheOpLineSize);\n'),
    ('src/hle/os/os_cache.cpp',
     'PPC_NATIVE_OVERRIDE_VOID(805bad90, Cache_Maintenance_Stub, (), ()); // LCDisable\n',
     'PPC_NATIVE_OVERRIDE_VOID(805bad90, Cache_Maintenance_Stub, (), ()); // LCDisable\n'
     'PPC_NATIVE_OVERRIDE_VOID(805BADC0, LCLoadBlocks_HLE_801a1894, (CpuContext* ctx), (ctx));  // Utage LCLoadBlocks\n'
     'PPC_NATIVE_OVERRIDE_VOID(805BADF0, LCStoreBlocks_HLE_801a18b8, (CpuContext* ctx), (ctx));  // Utage LCStoreBlocks\n'
     'PPC_NATIVE_OVERRIDE(805BAE20, LCStoreData_HLE_801a18dc, uint32_t, (CpuContext* ctx), (ctx));  // Utage LCStoreData\n'
     'PPC_NATIVE_OVERRIDE(805BAEC0, LCQueueLength_HLE_801a197c, uint32_t, (CpuContext* ctx), (ctx));  // Utage LCQueueLength\n'
     'PPC_NATIVE_OVERRIDE_VOID(805BAED0, LCQueueWait_HLE_801a1988, (CpuContext* ctx), (ctx));  // Utage LCQueueWait\n'
     '// Utage: MT Framework\'s locked-cache manager. Its enable (0x8060FB10) calls LCEnable and sets the\n'
     '// flag byte 0x809AEC00 that every locked-cache user checks (acquire 0x8060FBF0). With the flag set,\n'
     '// model bone matrices are built at 0xE0000000 and DMA\'d out; that path comes out with zero rotation\n'
     '// rows here (cause not pinned down), so every skinned model exploded across the screen. With the\n'
     '// flag left at 0 MT builds the matrices straight into their buffers, which renders correctly and\n'
     '// skips a copy that buys nothing on a host CPU.\n'
     'extern "C" void UtageMtLockedCacheEnable_HLE() {}\n'
     'PPC_NATIVE_OVERRIDE_VOID(8060FB10, UtageMtLockedCacheEnable_HLE, (), ());\n'),
    # SDK 2010 GXSetZScaleOffset(scale, offset) only stores a depth multiplier (1 + 2^24-1 * scale) and
    # offset (2^24-1 * offset) that __GXSetViewport applies to near/far: zRange = (far - near) * mul,
    # farZ = far * mul + offset. Aurora's version writes mul/offset straight into the viewport's zRange
    # and farZ registers, so the game's GXSetZScaleOffset(1, 0) at every render pass (and per draw
    # group, 0x8071C7AC) collapsed the depth range to zero: znear = zfar = 1.0 and every 3D object
    # failed the depth test (battle world invisible, HUD fine). Keep the SDK's math instead.
    ('src/hle/gx/gx_transform.cpp',
     'extern "C" void GX__SetViewportJitter_80173378(float l, float t, float w, float h, float nz, float fz, uint32_t f) {\n'
     '    g_viewportState[0]=l; g_viewportState[1]=t; g_viewportState[2]=w; g_viewportState[3]=h; g_viewportState[4]=nz; g_viewportState[5]=fz;\n'
     '    GXSetViewportJitter(l, t, w, h, nz, fz, f);\n',
     'static bool g_utageZScaleSet = false;\n'
     'static float g_utageZMul = 16777215.0f;\n'
     'static float g_utageZOffset = 0.0f;\n'
     '// Rewrites the viewport depth registers (XF 0x101C zRange, 0x101F farZ) from the stored viewport and\n'
     '// the SDK depth multiplier/offset.\n'
     'static void UtageEmitViewportDepth() {\n'
     '    if (!g_utageZScaleSet) return;\n'
     '    const float zRange = (g_viewportState[5] - g_viewportState[4]) * g_utageZMul;\n'
     '    const float farZ = g_viewportState[5] * g_utageZMul + g_utageZOffset;\n'
     '    uint8_t packet[18];\n'
     '    packet[0] = 0x10; BigEndian::Write32(packet + 1, 0x0000101Cu); BigEndian::WriteFloat32(packet + 5, zRange);\n'
     '    packet[9] = 0x10; BigEndian::Write32(packet + 10, 0x0000101Fu); BigEndian::WriteFloat32(packet + 14, farZ);\n'
     '    GXCallDisplayList(packet, sizeof(packet));\n'
     '}\n\n'
     'extern "C" void GX__SetViewportJitter_80173378(float l, float t, float w, float h, float nz, float fz, uint32_t f) {\n'
     '    g_viewportState[0]=l; g_viewportState[1]=t; g_viewportState[2]=w; g_viewportState[3]=h; g_viewportState[4]=nz; g_viewportState[5]=fz;\n'
     '    GXSetViewportJitter(l, t, w, h, nz, fz, f);\n'
     '    UtageEmitViewportDepth();\n'),
    ('src/hle/gx/gx_transform.cpp',
     '    GXSetViewport(l, t, w, h, nz, fz);\n}\n',
     '    GXSetViewport(l, t, w, h, nz, fz);\n    UtageEmitViewportDepth();\n}\n'),
    ('src/hle/gx/gx_transform.cpp',
     'extern "C" void GX__SetZScaleOffset_80173400(float s, float o) {\n    GXSetZScaleOffset(s, o);\n',
     'extern "C" void GX__SetZScaleOffset_80173400(float s, float o) {\n'
     '    g_utageZScaleSet = true;\n'
     '    g_utageZMul = 1.0f + 16777215.0f * s;\n'
     '    g_utageZOffset = 16777215.0f * o;\n'
     '    UtageEmitViewportDepth();\n'),
    # Diagnostic: display-list calls per 5 s by vertex descriptor (attrs 0..20 as N/D/1/2 = none, direct,
    # index8, index16), with how many fell back to per-vertex decoding.
    ('src/hle/gx/gx_dl.cpp',
     'extern "C" void GX__CallDisplayList_80172f64(uint32_t listAddr, uint32_t nbytes) {\n    if (nbytes == 0 || listAddr == 0) return;\n',
     'void UtageDlDiag(int kind) {  // Utage diagnostic: kind 0 = call, 1 = fallback\n'
     '    static std::mutex s_m; static std::map<std::string, std::pair<uint32_t, uint32_t>> s_counts;\n'
     '    static auto s_last = std::chrono::steady_clock::now();\n'
     '    std::lock_guard<std::mutex> lock(s_m);\n'
     '    std::string key;\n'
     '    for (int a = 0; a <= 20; ++a) key += "ND12"[g_hleGxState.vtxDesc[a] & 3];\n'
     '    const auto& vf = g_hleGxState.vtxAttrFmt[g_hleGxState.currentVtxFmt];\n'
     '    char extra[160]; std::snprintf(extra, sizeof(extra), " fmt%u pos@%08X/%u vat pos %u/%u/%u nrm %u/%u/%u tex0 %u/%u/%u", (unsigned)g_hleGxState.currentVtxFmt, g_hleGxState.vtxArray[GX_VA_POS].base, g_hleGxState.vtxArray[GX_VA_POS].stride,\n'
     '        (unsigned)vf[GX_VA_POS].cnt, (unsigned)vf[GX_VA_POS].type, (unsigned)vf[GX_VA_POS].frac, (unsigned)vf[GX_VA_NRM].cnt, (unsigned)vf[GX_VA_NRM].type, (unsigned)vf[GX_VA_NRM].frac,\n'
     '        (unsigned)vf[GX_VA_TEX0].cnt, (unsigned)vf[GX_VA_TEX0].type, (unsigned)vf[GX_VA_TEX0].frac);\n'
     '    key += extra;\n'
     '    auto& c = s_counts[key]; (kind == 0 ? c.first : c.second)++;\n'
     '    const auto now = std::chrono::steady_clock::now();\n'
     '    if (now - s_last < std::chrono::seconds(5)) return;\n'
     '    s_last = now;\n'
     '    std::string line;\n'
     '    int shown = 0;\n'
     '    for (const auto& [k, v] : s_counts) { if (shown++ < 12) line += "\\n   " + k + " calls " + std::to_string(v.first) + " fallback " + std::to_string(v.second); }\n'
     '    RT_LOGF(RT_TAG_GX, "[dlcalls] %zu layouts:%s\\n", s_counts.size(), line.c_str());\n'
     '    s_counts.clear();\n'
     '}\n\n'
     'extern "C" void GX__CallDisplayList_80172f64(uint32_t listAddr, uint32_t nbytes) {\n    if (nbytes == 0 || listAddr == 0) return;\n'
     '    UtageDlDiag(0);\n'
     '    if (g_hleGxState.vtxDesc[GX_VA_PNMTXIDX] == GX_DIRECT) {  // Utage diagnostic: sample DL bytes\n'
     '        static uint32_t s_samples = 0, s_calls = 0;\n'
     '        if ((++s_calls % 3000) == 1 && s_samples < 40 && (++s_samples, true)) {\n'
     '            const uint8_t* p = static_cast<const uint8_t*>(GuestToHostPtr(listAddr, std::min<uint32_t>(nbytes, 96)));\n'
     '            std::string hex;\n'
     '            for (uint32_t i = 0; p && i < std::min<uint32_t>(nbytes, 96); ++i) { char b[4]; std::snprintf(b, sizeof(b), "%02x", p[i]); hex += b; if ((i & 3) == 3) hex += " "; }\n'
     '            RT_LOGF(RT_TAG_GX, "[dlbytes] %08X+%u: %s\\n", listAddr, nbytes, hex.c_str());\n'
     '            for (int a = GX_POS_MTX_ARRAY; a <= GX_LIGHT_ARRAY; ++a) {\n'
     '                const auto& arr = g_hleGxState.vtxArray[a];\n'
     '                std::string m;\n'
     '                if (p && arr.base && arr.stride && (p[0] & 0xF8) >= 0x20 && (p[0] & 0xF8) <= 0x38) {\n'
     '                    const uint32_t idx = (uint32_t(p[1]) << 8) | p[2];\n'
     '                    for (int i = 0; i < 12; ++i) { uint32_t w = 0; Memory::TryRead32(arr.base + idx * arr.stride + i * 4, w); float f; std::memcpy(&f, &w, 4); char b[24]; std::snprintf(b, sizeof(b), " %.3f", f); m += b; }\n'
     '                }\n'
     '                RT_LOGF(RT_TAG_GX, "[dlbytes]   array %d base %08X stride %u first-idx mtx:%s\\n", a, arr.base, arr.stride, m.c_str());\n'
     '            }\n'
     '        }\n'
     '    }\n'),
    ('src/hle/gx/gx_dl.cpp', '#include <unordered_map>\n', '#include <unordered_map>\n#include <map>\n#include <mutex>\n#include <string>\n'),
    ('src/hle/gx/gx_dl.cpp',
     '        if (haveStateBeforeScan) {\n            RestoreGxVertexState(stateBeforeScan);\n        }\n        EnsureAuroraFrameActive();\n',
     '        if (haveStateBeforeScan) {\n            RestoreGxVertexState(stateBeforeScan);\n        }\n        UtageDlDiag(1);\n        EnsureAuroraFrameActive();\n'),
    # Boot shader precompile: the cached pipelines (about 1300 after a few sessions) were rebuilt in
    # the background while the game booted, every core busy: the first minute stuttered and its audio
    # crackled on a phone. Now the boot is held at its first black frame until they are built, with a
    # progress bar; with the driver cache kept (AURORA_VK_CACHE_DIR) later starts take seconds.
    ('include/settings_overlay.h', '#include <aurora/event.h>\n', '#include <aurora/event.h>\n#include <string>\n'),
    ('include/settings_overlay.h', 'bool StartupScreenVisible() noexcept;\n',
     'bool StartupScreenVisible() noexcept;\n'
     '// The boot shader precompile screen: total pipelines to build (0 hides it); progress is read live.\n'
     'void SetBootShaderProgress(uint32_t total) noexcept;\n'
     'bool BootShaderProgressVisible() noexcept;\n'
     '// Shaders building behind the game: a small corner counter until the queue empties, then\n'
     '// stampLine is written to stampPath (the next start knows the caches are warm).\n'
     'void StartBootShaderBackground(uint32_t total, const std::string& stampPath, const std::string& stampLine);\n'),
    # The boot is held at its first frame while the shaders build: not a stall for the watchdog (its
    # thread dump and guest samples at 12 and 20 s only cluttered the log).
    ('src/hle/vi.cpp',
     '                if (HostSuspend::Paused() || HostSuspend::PausedNanoseconds() != 0) {\n',
     '                if (settings_overlay::BootShaderProgressVisible()) {\n'
     '                    RT_LOGF(RT_TAG_VI, "[watchdog] building shaders; no stall dump\\n");\n'
     '                    continue;\n'
     '                }\n'
     '                if (HostSuspend::Paused() || HostSuspend::PausedNanoseconds() != 0) {\n'),
    ('src/settings_overlay.cpp', 'void DrawStartupScreen() {\n',
     'std::atomic<uint32_t> g_bootShaderTotal{0};\n'
     'std::atomic<uint32_t> g_bootShaderBackground{0};\n'
     'std::string g_bootShaderStampPath, g_bootShaderStampLine;\n\n'
     '// The background build\'s corner counter (bottom left, small, no input); the stamp once done.\n'
     'void DrawBootShaderBackground() {\n'
     '    const uint32_t total = g_bootShaderBackground.load(std::memory_order_acquire);\n'
     '    if (total == 0) {\n'
     '        return;\n'
     '    }\n'
     '    const uint32_t remaining = std::min(aurora_get_queued_pipeline_count(), total);\n'
     '    if (remaining == 0) {\n'
     '        g_bootShaderBackground.store(0, std::memory_order_relaxed);\n'
     '        if (!g_bootShaderStampPath.empty()) {\n'
     '            if (std::FILE* f = std::fopen(g_bootShaderStampPath.c_str(), "w")) {\n'
     '                std::fputs(g_bootShaderStampLine.c_str(), f);\n'
     '                std::fclose(f);\n'
     '            }\n'
     '        }\n'
     '        RT_LOGF(RT_TAG_GX, "boot: background shader build done (%u)\\n", total);\n'
     '        return;\n'
     '    }\n'
     '    const ImGuiViewport* viewport = ImGui::GetMainViewport();\n'
     '    const float scale = std::clamp(std::min(viewport->Size.x, viewport->Size.y) / 400.0f, 1.2f, 2.6f);\n'
     '    char line[64];\n'
     '    std::snprintf(line, sizeof(line), "Shaders %d%%", static_cast<int>(100.0f * static_cast<float>(total - remaining) / static_cast<float>(total)));\n'
     '    ImGui::SetNextWindowPos(ImVec2(viewport->Pos.x + 8.0f * scale, viewport->Pos.y + viewport->Size.y - 8.0f * scale), ImGuiCond_Always, ImVec2(0.0f, 1.0f));\n'
     '    ImGui::SetNextWindowBgAlpha(0.45f);\n'
     '    constexpr ImGuiWindowFlags kCornerFlags = ImGuiWindowFlags_NoDecoration | ImGuiWindowFlags_NoFocusOnAppearing |\n'
     '                                              ImGuiWindowFlags_NoInputs | ImGuiWindowFlags_NoMove | ImGuiWindowFlags_NoNav |\n'
     '                                              ImGuiWindowFlags_NoSavedSettings | ImGuiWindowFlags_AlwaysAutoResize;\n'
     '    if (ImGui::Begin("Boot Shader Background", nullptr, kCornerFlags)) {\n'
     '        ImGui::SetWindowFontScale(scale * 0.75f);\n'
     '        ImGui::TextColored(ImVec4(0.80f, 0.82f, 0.88f, 1.0f), "%s", line);\n'
     '        ImGui::SetWindowFontScale(1.0f);\n'
     '    }\n'
     '    ImGui::End();\n'
     '}\n\n'
     'void DrawBootShaderProgress() {\n'
     '    const uint32_t total = g_bootShaderTotal.load(std::memory_order_relaxed);\n'
     '    if (total == 0) {\n'
     '        DrawBootShaderBackground();\n'
     '        return;\n'
     '    }\n'
     '    const uint32_t remaining = std::min(aurora_get_queued_pipeline_count(), total);\n'
     '    const uint32_t done = total - remaining;\n'
     '    const ImGuiViewport* viewport = ImGui::GetMainViewport();\n'
     '    ImGui::SetNextWindowPos(viewport->Pos, ImGuiCond_Always);\n'
     '    ImGui::SetNextWindowSize(viewport->Size, ImGuiCond_Always);\n'
     '    ImGui::SetNextWindowBgAlpha(1.0f);\n'
     '    ImGui::PushStyleColor(ImGuiCol_WindowBg, IM_COL32(0, 0, 0, 255));\n'
     '    constexpr ImGuiWindowFlags kFlags = ImGuiWindowFlags_NoDecoration | ImGuiWindowFlags_NoFocusOnAppearing |\n'
     '                                        ImGuiWindowFlags_NoInputs | ImGuiWindowFlags_NoMove | ImGuiWindowFlags_NoNav |\n'
     '                                        ImGuiWindowFlags_NoSavedSettings;\n'
     '    if (ImGui::Begin("Boot Shader Precompile", nullptr, kFlags)) {\n'
     '        // Sized from the screen\'s short side (a phone\'s default font is tiny at 1080p and up), in the\n'
     '        // launcher\'s colours: red accent bar on a dark track, rounded.\n'
     '        const float scale = std::clamp(std::min(viewport->Size.x, viewport->Size.y) / 400.0f, 1.4f, 3.2f);\n'
     '        const float width = std::min(viewport->Size.x * 0.62f, 520.0f * scale);\n'
     '        const float left = (viewport->Size.x - width) * 0.5f;\n'
     '        const float fraction = static_cast<float>(done) / static_cast<float>(total);\n'
     '        ImGui::SetWindowFontScale(scale * 1.25f);\n'
     '        constexpr const char* kTitle = "Preparing shaders";\n'
     '        float y = viewport->Size.y * 0.36f;\n'
     '        ImGui::SetCursorPos(ImVec2((viewport->Size.x - ImGui::CalcTextSize(kTitle).x) * 0.5f, y));\n'
     '        ImGui::TextUnformatted(kTitle);\n'
     '        y += ImGui::GetTextLineHeight() * 1.5f;\n'
     '        ImGui::SetWindowFontScale(scale);\n'
     '        char line[96];\n'
     '        std::snprintf(line, sizeof(line), "%u / %u   %d%%", done, total, static_cast<int>(fraction * 100.0f));\n'
     '        ImGui::SetCursorPos(ImVec2((viewport->Size.x - ImGui::CalcTextSize(line).x) * 0.5f, y));\n'
     '        ImGui::TextColored(ImVec4(0.74f, 0.76f, 0.82f, 1.0f), "%s", line);\n'
     '        y += ImGui::GetTextLineHeight() * 1.6f;\n'
     '        ImGui::PushStyleVar(ImGuiStyleVar_FrameRounding, 999.0f);\n'
     '        ImGui::PushStyleColor(ImGuiCol_FrameBg, IM_COL32(36, 39, 49, 255));\n'
     '        ImGui::PushStyleColor(ImGuiCol_PlotHistogram, IM_COL32(229, 72, 77, 255));\n'
     '        ImGui::SetCursorPos(ImVec2(left, y));\n'
     '        ImGui::ProgressBar(fraction, ImVec2(width, 10.0f * scale), "");\n'
     '        ImGui::PopStyleColor(2);\n'
     '        ImGui::PopStyleVar();\n'
     '        y += 10.0f * scale + ImGui::GetTextLineHeight() * 1.2f;\n'
     '        ImGui::SetWindowFontScale(scale * 0.8f);\n'
     '        constexpr const char* kHint = "Only the first start after installing or updating takes long.";\n'
     '        ImGui::SetCursorPos(ImVec2((viewport->Size.x - ImGui::CalcTextSize(kHint).x) * 0.5f, y));\n'
     '        ImGui::TextColored(ImVec4(0.55f, 0.57f, 0.63f, 1.0f), "%s", kHint);\n'
     '        ImGui::SetWindowFontScale(1.0f);\n'
     '    }\n'
     '    ImGui::End();\n'
     '    ImGui::PopStyleColor();\n'
     '}\n\n'
     'void DrawStartupScreen() {\n'),
    ('src/settings_overlay.cpp', '    DrawStartupScreen();\n}\n',
     '    DrawStartupScreen();\n    DrawBootShaderProgress();\n}\n'),
    ('src/settings_overlay.cpp', 'void AdvancePresentedFrame() noexcept { ++g_presentedFrame; }\n',
     'void AdvancePresentedFrame() noexcept { ++g_presentedFrame; }\n\n'
     'void SetBootShaderProgress(uint32_t total) noexcept { g_bootShaderTotal.store(total, std::memory_order_relaxed); }\n'
     'bool BootShaderProgressVisible() noexcept { return g_bootShaderTotal.load(std::memory_order_relaxed) != 0; }\n'
     'void StartBootShaderBackground(uint32_t total, const std::string& stampPath, const std::string& stampLine) {\n'
     '    g_bootShaderStampPath = stampPath;\n'
     '    g_bootShaderStampLine = stampLine;\n'
     '    g_bootShaderBackground.store(total, std::memory_order_release);\n'
     '    // The startup screen counts as up (and the pads stay blocked, ApplyInputBlockState) until the\n'
     '    // pipeline queue is empty or 3 minutes pass: with the build behind the game, a dialog ignored\n'
     '    // A for minutes (0.5.8, 0.6.0-dev4). These shaders do not hold the boot.\n'
     '    g_bootShadersReady.store(true, std::memory_order_release);\n'
     '}\n'),
    # The hold runs from GXInit (gx_init.cpp, below), before the game has drawn or copied anything:
    # held at the game's first GXCopyDisp instead, with GX Thread on a frame was sealed while that
    # copy's resolve was still the last pass (aurora "Final render pass must not have resolve target",
    # tester report, Infinix X6882, 2026-11-22).
    ('src/hle/gx/gx_copy.cpp', 'extern "C" void GX__CopyDisp_8016fc38(uint32_t da, uint32_t c) {\n',
     'extern "C" bool AuroraGxThreadEnabled();\n'
     'extern "C" uint64_t AuroraGxThreadMark();\n'
     'extern "C" void AuroraGxThreadWaitMark(uint64_t ticket);\n'
     '// Holds the boot at GXInit until the boot pipeline prewarm has drained, presenting the\n'
     '// precompile screen meanwhile (settings_overlay::SetBootShaderProgress).\n'
     'void UtageWaitForBootShaders() {\n'
     '    static bool s_done = false;\n'
     '    if (s_done) {\n'
     '        return;\n'
     '    }\n'
     '    s_done = true;\n'
     '    // The cached shaders wait unbuilt in aurora: a draw builds the one it needs. This hold builds\n'
     '    // them all only to fill the translated-shader and driver caches (0.6.0).\n'
     '    const uint32_t total = aurora_get_queued_pipeline_count() + aurora_get_dormant_pipeline_count();\n'
     '    RT_LOGF(RT_TAG_GX, "boot: %u cached pipelines at GX init\\n", total);\n'
     '    if (total <= 64) {\n'
     '        return;\n'
     '    }\n'
     '    // A start skips this only when the driver pipeline cache (AURORA_VK_CACHE_DIR, Android) holds\n'
     '    // what it needs: the last hold built at least this many shaders, under the same settings that\n'
     '    // key them (Graphics Compatibility, Disable Fog), as utage_prewarm.txt there records. A new\n'
     '    // install, an update with new shaders, or a changed setting waits here. Building thousands\n'
     '    // behind the game left it unresponsive for minutes and effects missing (0.5.8 test).\n'
     '    const char* cacheDir = std::getenv("AURORA_VK_CACHE_DIR");\n'
     '    // The shader generation too (aurora_shader_generation): an update that makes different shaders\n'
     '    // for the same pipelines needs the build once more.\n'
     '    std::string stamp = "compat" + std::to_string(RuntimeConfigFile::GpuCompat()) + (aurora_get_disable_fog() ? "-nofog" : "");\n'
     '    if (const char* generation = aurora_shader_generation(); generation != nullptr && generation[0] != \'\\0\') {\n'
     '        stamp += std::string("-") + generation;\n'
     '    }\n'
     '    // And the driver\'s cache identity: one another driver wrote (a system update, a custom GPU\n'
     '    // driver) is ignored by this one, so the shaders build again behind the game (1.0.0).\n'
     '    if (const char* driver = aurora_driver_cache_id(); driver != nullptr && driver[0] != \'\\0\') {\n'
     '        stamp += std::string("-") + driver;\n'
     '    }\n'
     '    if (cacheDir != nullptr) {\n'
     '        const std::filesystem::path dir(cacheDir);\n'
     '        std::error_code ec;\n'
     '        const auto bytes = std::filesystem::file_size(dir / "vk_pipeline_cache.bin", ec);\n'
     '        uint32_t built = 0;\n'
     '        std::string builtStamp;\n'
     '        {\n'
     '            std::ifstream f(dir / "utage_prewarm.txt");\n'
     '            f >> built >> builtStamp;\n'
     '        }\n'
     '        if (!ec && bytes > (4u << 20) && total <= built + 64u && builtStamp == stamp) {\n'
     '            RT_LOGF(RT_TAG_GX, "boot: driver pipeline cache present (%llu MiB, %u shaders built before): each builds when first drawn\\n",\n'
     '                    static_cast<unsigned long long>(bytes >> 20), built);\n'
     '            aurora_discard_cached_pipelines();\n'
     '            return;\n'
     '        }\n'
     '        RT_LOGF(RT_TAG_GX, "boot: %u shaders, %u built before (%s, now %s)\\n", total, built,\n'
     '                builtStamp.empty() ? "-" : builtStamp.c_str(), stamp.c_str());\n'
     '        // No Preparing shaders screen (0.6.0): they build behind the game on aurora\'s background\n'
     '        // workers (small cores, lowest priority, only to fill the caches) while a draw that needs\n'
     '        // one builds it first. A corner counter shows the progress and writes the stamp when\n'
     '        // done. BASARA_SHADER_HOLD=1 waits here as before.\n'
     '        if (const char* hold = std::getenv("BASARA_SHADER_HOLD"); hold == nullptr || hold[0] != \'1\') {\n'
     '            // The stamp names only a build that completed: a swipe out of Recents mid-build left\n'
     '            // the last stamp with a half-filled driver cache, and the next start took it for warm\n'
     '            // (1.0.0). The background build writes it again when done.\n'
     '            std::filesystem::remove(dir / "utage_prewarm.txt", ec);\n'
     '            const uint32_t queued = aurora_prewarm_cached_pipelines(false);\n'
     '            settings_overlay::StartBootShaderBackground(queued, (dir / "utage_prewarm.txt").string(),\n'
     '                                                        std::to_string(total) + \' \' + stamp + \'\\n\');\n'
     '            RT_LOGF(RT_TAG_GX, "boot: %u shaders build in the background\\n", queued);\n'
     '            return;\n'
     '        }\n'
     '    }\n'
     '    if (AuroraGxThreadEnabled()) AuroraGxThreadWaitMark(AuroraGxThreadMark());  // nothing in flight\n'
     '    EnsureAuroraFrameActive();\n'
     '    const auto start = std::chrono::steady_clock::now();\n'
     '    // Kept only where no driver cache carries them to the next start (the PC).\n'
     '    aurora_prewarm_cached_pipelines(cacheDir == nullptr);\n'
     '    settings_overlay::SetBootShaderProgress(total);\n'
     '    while (aurora_get_queued_pipeline_count() > 0 && std::chrono::steady_clock::now() - start < std::chrono::minutes(5)) {\n'
     '        settings_overlay::Draw();\n'
     '        VI_HLE_PresentFrame(false, false);\n'
     '        UpdateAuroraAndProcessEvents();\n'
     '        std::this_thread::sleep_for(std::chrono::milliseconds(33));\n'
     '        EnsureAuroraFrameActive();\n'
     '        aurora_wait_for_frame_worker();\n'
     '    }\n'
     '    settings_overlay::SetBootShaderProgress(0);\n'
     '    if (cacheDir != nullptr && aurora_get_queued_pipeline_count() == 0) {\n'
     '        std::ofstream f(std::filesystem::path(cacheDir) / "utage_prewarm.txt", std::ios::trunc);\n'
     '        f << total << \' \' << stamp << \'\\n\';\n'
     '    }\n'
     '    RT_LOGF(RT_TAG_GX, "boot: pipelines built in %.1f s\\n",\n'
     '            std::chrono::duration<double>(std::chrono::steady_clock::now() - start).count());\n'
     '}\n\n'
     'extern "C" void GX__CopyDisp_8016fc38(uint32_t da, uint32_t c) {\n'),
    ('src/hle/gx/gx_copy.cpp', '#include <dolphin/gx/GXAurora.h>\n', '#include <dolphin/gx/GXAurora.h>\n#include <aurora/gfx.h>\n#include "runtime_config.h"\n#include <cstdlib>\n#include <filesystem>\n#include <fstream>\n#include <thread>\n'),
    # Game speed on a slow phone. Utage is not stepped once per frame like Basara (whose main-loop
    # frameskip, above in the same file, has no Utage address): MT Framework's sMain times each frame
    # itself and the game moves by its mDeltaTime. See the comment in the code.
    ('src/hle/basara_frameskip.cpp', '#include <cstdlib>\n', '#include <cmath>\n#include <cstdlib>\n#include <cstring>\n#include <thread>\n'),
    ('src/hle/basara_frameskip.cpp',
     '#if 0  // u_remap: no Utage address\nPPC_NATIVE_OVERRIDE_VOID(802BE4F4,',
     '// Utage (MT Framework): sMain (pointer at 0x808F3FD8) times each frame itself (0x80716A60). With\n'
     '// mFrameWait (+0x40) set it waits out a whole 1/mFps and moves the game by exactly one step\n'
     '// (mDeltaTime +0x68 = 1); without it mDeltaTime is the real time since the last frame in 1/mFps\n'
     '// steps, capped at mDeltaTimeLimite (+0x70), and the game moves by that much. The game\'s fps manager\n'
     '// (requests 0x800EA524/0x800EA604, applied every frame by 0x800EA558/0x800EA638) runs cutscenes at\n'
     '// 30 fps with the frame wait, and battles at 60 fps without it but capped at 2 steps, so a phone\n'
     '// drawing 20 fps played both at two-thirds speed.\n'
     '// Frameskip Auto (1): the frame wait is never set and the cap at 60 fps is 4 steps, so the game\n'
     '// keeps real-time speed down to 15 fps (at 30 fps the game\'s own cap, 16 steps, stays). 30 FPS Lock\n'
     '// (2): the same, and a 60 fps scene draws at most 30 frames a second (mMaxFps), 2 steps each.\n'
     '// Off (0) is the game\'s own behaviour.\n'
     'namespace {\n'
     'constexpr uint32_t kUtageMainPtr = 0x808F3FD8u;\n'
     'int g_utageMode = -1;     // the mode last applied: the player\'s, or 30 FPS Lock while warm\n'
     'bool g_utageThermalLock = false;\n'
     '// Game Speed in percent (Settings > Performance, UtageSetGameSpeed), and as last applied.\n'
     'std::atomic<int> g_utageSpeedPercent{100};\n'
     'bool g_utageSpeedFromEnv = false;\n'
     'float g_utageSpeedApplied = 1.0f;\n'
     'Clock::time_point g_utageThermalSince{};\n'
     'uint32_t g_utageThermalFrames = 0;\n'
     'bool g_utageFpsSeen = false;\n'
     'float g_utageFps = 60.0f;  // the game\'s last fps request\n'
     'bool g_utageWaitSeen = false;\n'
     'uint8_t g_utageWait = 0;   // and frame wait request\n'
     'double g_utageGameSeconds = 0.0;\n'
     'uint32_t g_utageFrames = 0;\n'
     'Clock::time_point g_utageStatsStart{};\n'
     '\n'
     'float ReadF32(uint32_t addr) {\n'
     '    const uint32_t bits = Memory::Read32(addr);\n'
     '    float value;\n'
     '    std::memcpy(&value, &bits, sizeof(value));\n'
     '    return value;\n'
     '}\n'
     '\n'
     'void WriteF32(uint32_t addr, float value) {\n'
     '    uint32_t bits;\n'
     '    std::memcpy(&bits, &value, sizeof(bits));\n'
     '    Memory::Write32(addr, bits);\n'
     '}\n'
     '\n'
     '// sMain\'s deferred requests, as its own setters write them (frame wait 0x807168F0, fps 0x8071691C,\n'
     '// max fps 0x80716944): its next timing pass applies them.\n'
     'void UtageRequestWait(uint32_t main) {\n'
     '    Memory::Write8(main + 0x82u, 1);\n'
     '    Memory::Write8(main + 0x8Cu, (g_utageMode >= 0 ? g_utageMode : Mode()) != 0 ? 0 : g_utageWait);\n'
     '}\n'
     '\n'
     '// sMain::setFrameWait (0x8071696C): at once, restarting its frame clock.\n'
     'void UtageSetWaitNow(uint32_t main, uint8_t wait) {\n'
     '    Memory::Write8(main + 0x40u, wait);\n'
     '    Memory::Write32(main + 0x54u, Memory::Read32(main + 0x4Cu));\n'
     '    Memory::Write32(main + 0x50u, Memory::Read32(main + 0x48u));\n'
     '    Memory::Write32(main + 0x5Cu, 0);\n'
     '    Memory::Write32(main + 0x58u, 0);\n'
     '    WriteF32(main + 0x68u, 1.0f);\n'
     '    WriteF32(main + 0x78u, 0.0f);\n'
     '}\n'
     '\n'
     '// Game Speed: a 60 fps scene asks for 60 x speed. sMain moves the game by real time x its fps each\n'
     '// frame, so the game runs that much faster while drawing keeps the display\'s pace (30 with 30\n'
     '// FPS Lock, through mMaxFps). Cutscenes (30 fps with the frame wait, voices timed to it) keep\n'
     '// their speed. The step cap grows with it, up to 6 steps a frame.\n'
     'void UtageApplyFps(uint32_t main, int mode) {\n'
     '    const bool cutscene = g_utageFps == 30.0f;\n'
     '    const float speed = cutscene ? 1.0f : g_utageSpeedApplied;\n'
     '    const float fps = cutscene ? 29.97f : g_utageFps * speed;\n'
     '    Memory::Write8(main + 0x80u, 1);\n'
     '    WriteF32(main + 0x84u, fps);\n'
     '    Memory::Write8(main + 0x81u, 1);\n'
     '    WriteF32(main + 0x88u, mode == 2 && !cutscene ? std::min(fps, 30.0f) : fps);\n'
     '    WriteF32(main + 0x70u, cutscene ? 16.0f : std::min((mode != 0 ? 4.0f : 2.0f) * speed, 6.0f));  // mDeltaTimeLimite\n'
     '    WriteF32(main + 0x6Cu, cutscene ? 10000.0f : 100.0f);                // mDeltaTimeBorder\n'
     '}\n'
     '\n'
     '// Game time per real second (1.00x is full speed), logged every 10 s.\n'
     'void UtageSpeedStats(uint32_t main) {\n'
     '    const Clock::time_point now = Clock::now();\n'
     '    if (g_utageStatsStart == Clock::time_point{}) {\n'
     '        g_utageStatsStart = now;\n'
     '        return;\n'
     '    }\n'
     '    const float fps = ReadF32(main + 0x38u);\n'
     '    // The last frame\'s step, in the scene\'s own time (a sped-up scene asks for fps x speed).\n'
     '    const float sceneFps = g_utageFps == 30.0f ? fps : fps / g_utageSpeedApplied;\n'
     '    if (sceneFps > 0.0f) g_utageGameSeconds += ReadF32(main + 0x68u) / sceneFps;\n'
     '    ++g_utageFrames;\n'
     '    const double seconds = std::chrono::duration<double>(now - g_utageStatsStart).count();\n'
     '    if (seconds < 10.0) return;\n'
     '    RT_LOGF(RT_TAG_VI, "utage speed: %.2fx, %.1f fps, scene %.0f fps%s, frameskip %s%s, game speed %d%%\\n",\n'
     '            g_utageGameSeconds / seconds, g_utageFrames / seconds, fps,\n'
     '            Memory::Read8(main + 0x40u) != 0 ? " frame wait" : "", ModeName(Mode()),\n'
     '            g_utageThermalLock ? " (30 fps: warm)" : "", static_cast<int>(g_utageSpeedApplied * 100.0f + 0.5f));\n'
     '    g_utageGameSeconds = 0.0;\n'
     '    g_utageFrames = 0;\n'
     '    g_utageStatsStart = now;\n'
     '}\n'
     '} // namespace\n'
     '\n'
     '// The fps manager\'s apply (0x800EA558), every frame before sMain\'s timing pass.\n'
     'void UtageRefreshViews();  // the camera distance, below\n'
     '\n'
     '// GameActivity.nativeSetGameSpeed: Settings > Performance > Game Speed, in percent (100-200).\n'
     'extern "C" void UtageSetGameSpeed(int percent) {\n'
     '    if (!g_utageSpeedFromEnv) g_utageSpeedPercent.store(std::clamp(percent, 100, 200), std::memory_order_relaxed);\n'
     '}\n'
     '\n'
     '// Thermal Control: while the phone is warm (Thermal::Warm, ten seconds ahead) the player\'s mode\n'
     '// becomes 30 FPS Lock, held kThermalHoldSeconds past the last warm reading so it does not flap.\n'
     '// The game keeps full speed (2 steps a frame), the CPU and GPU do half the frames.\n'
     'int UtageThermalMode(int mode) {\n'
     '    if (++g_utageThermalFrames % kThermalCheckFrames == 0) {\n'
     '        const Clock::time_point now = Clock::now();\n'
     '        const bool warm = Thermal::Warm();\n'
     '        if (warm && !g_utageThermalLock) {\n'
     '            g_utageThermalLock = true;\n'
     '            g_utageThermalSince = now;\n'
     '            RT_LOGF(RT_TAG_VI, "thermal: warm, drawing at 30 fps (headroom %.2f)\\n", Thermal::Headroom());\n'
     '        } else if (warm) {\n'
     '            g_utageThermalSince = now;\n'
     '        } else if (g_utageThermalLock &&\n'
     '                   now - g_utageThermalSince > std::chrono::duration<double>(kThermalHoldSeconds)) {\n'
     '            g_utageThermalLock = false;\n'
     '            RT_LOGF(RT_TAG_VI, "thermal: cooled down, back to the player\'s frame rate (headroom %.2f)\\n",\n'
     '                    Thermal::Headroom());\n'
     '        }\n'
     '    }\n'
     '    return g_utageThermalLock ? 2 : mode;\n'
     '}\n'
     '\n'
     'extern "C" void UtageFpsApply_HLE(CpuContext* ctx) {\n'
     '    UtageRefreshViews();\n'
     '    const uint32_t main = Memory::Read32(kUtageMainPtr);\n'
     '    if (main == 0) return;\n'
     '    const uint32_t manager = static_cast<uint32_t>(ctx->gpr[3]);\n'
     '    const int mode = UtageThermalMode(Mode());\n'
     '    bool apply = false;\n'
     '    if (Memory::Read8(manager + 0x38u) == 1) {\n'
     '        g_utageFps = ReadF32(manager + 0x3Cu);\n'
     '        g_utageFpsSeen = true;\n'
     '        Memory::Write8(manager + 0x38u, 0);\n'
     '        apply = true;\n'
     '    }\n'
     '    if (mode != g_utageMode) {  // first frame, or changed in the in-game settings\n'
     '        g_utageMode = mode;\n'
     '        RT_LOGF(RT_TAG_VI, "utage speed: frameskip %s\\n", ModeName(mode));\n'
     '        apply = apply || g_utageFpsSeen;\n'
     '        if (g_utageWaitSeen) UtageRequestWait(main);\n'
     '    }\n'
     '    static const bool s_speedEnv = [] {\n'
     '        const char* env = std::getenv("UTAGE_GAME_SPEED");\n'
     '        if (env == nullptr) return false;\n'
     '        g_utageSpeedPercent.store(std::clamp(std::atoi(env), 100, 200), std::memory_order_relaxed);\n'
     '        g_utageSpeedFromEnv = true;\n'
     '        return true;\n'
     '    }();\n'
     '    (void)s_speedEnv;\n'
     '    const float speed = static_cast<float>(g_utageSpeedPercent.load(std::memory_order_relaxed)) / 100.0f;\n'
     '    if (speed != g_utageSpeedApplied) {\n'
     '        g_utageSpeedApplied = speed;\n'
     '        RT_LOGF(RT_TAG_VI, "utage speed: game speed %d%%\\n", static_cast<int>(speed * 100.0f + 0.5f));\n'
     '        apply = apply || g_utageFpsSeen;\n'
     '    }\n'
     '    if (apply) UtageApplyFps(main, mode);\n'
     '    // A frame wait set some other way (MT\'s system properties at boot, the movie player\'s\n'
     '    // setFrameWait): kept as the game\'s choice for Off, cleared for the other modes.\n'
     '    if (mode != 0 && Memory::Read8(main + 0x40u) != 0 && Memory::Read8(main + 0x82u) == 0) {\n'
     '        g_utageWait = 1;\n'
     '        g_utageWaitSeen = true;\n'
     '        UtageSetWaitNow(main, 0);\n'
     '        RT_LOGF(RT_TAG_VI, "utage speed: frame wait cleared (scene %.0f fps)\\n", ReadF32(main + 0x38u));\n'
     '    }\n'
     '    UtageSpeedStats(main);\n'
     '    // UTAGE_SIM_FRAME_MS: a slow phone on a PC, this much longer every frame (testing the above).\n'
     '    static const int simMs = [] {\n'
     '        const char* env = std::getenv("UTAGE_SIM_FRAME_MS");\n'
     '        return env != nullptr ? std::clamp(std::atoi(env), 0, 200) : 0;\n'
     '    }();\n'
     '    if (simMs > 0) std::this_thread::sleep_for(std::chrono::milliseconds(simMs));\n'
     '}\n'
     '\n'
     '// sMain::requestFrameWait (0x807168F0): the fps manager\'s frame wait apply and the movie player\'s\n'
     '// restore go through it.\n'
     'extern "C" void UtageMainRequestFrameWait_HLE(CpuContext* ctx) {\n'
     '    if (static_cast<uint8_t>(ctx->gpr[4]) != g_utageWait || !g_utageWaitSeen) {\n'
     '        RT_LOGF(RT_TAG_VI, "utage speed: the game asks for frame wait %u\\n", static_cast<uint32_t>(ctx->gpr[4] & 0xFF));\n'
     '    }\n'
     '    g_utageWait = static_cast<uint8_t>(ctx->gpr[4]);\n'
     '    g_utageWaitSeen = true;\n'
     '    UtageRequestWait(static_cast<uint32_t>(ctx->gpr[3]));\n'
     '}\n'
     'PPC_NATIVE_OVERRIDE_VOID(800EA558, UtageFpsApply_HLE, (CpuContext* ctx), (ctx));\n'
     'PPC_NATIVE_OVERRIDE_VOID(807168F0, UtageMainRequestFrameWait_HLE, (CpuContext* ctx), (ctx));\n'
     '\n'
     '// Camera distance (Settings > Display > Camera Distance, Cheats::CameraDistance). MT\'s view update\n'
     '// (calls at 0x80601F68 and 0x80602218; the view is r3 - 0x30: fovY +0xAC, aspect +0xB0, near +0xB4,\n'
     '// far +0xB8) builds its projection with C_MTXPerspective (0x805B4A60), replaced here. The field of\n'
     '// view is widened as if the eye stood k times farther back, tan(fov\'/2) = k * tan(fov/2), and the\n'
     '// eye stays where the game put it (Basara 2: moving it back went into walls). The game culls with\n'
     '// this matrix, so the wider view stays filled. Cutscenes (the game asks for 30 fps) keep their framing.\n'
     '// The view caches its projection (flag 0x80 at +0x70, set once built) and builds it again only when\n'
     '// its lens changes, so a new distance clears that flag on the views seen here (once per change, from\n'
     '// the per-frame fps apply above) and the next frame builds them with it. Battle views use the\n'
     '// frustum form (C_MTXFrustum 0x805B49C0, flag 0x10), the rest the perspective one.\n'
     'namespace {\n'
     'uint32_t g_utageViews[8];\n'
     'int g_utageViewCount = 0;\n'
     'float g_utageViewK = 1.0f;\n'
     '\n'
     '// The battle camera (uBasaraCamera) builds its own projection and hands it to the view, so these\n'
     '// SDK builds only ever see menu views: the distance is applied where the view loads its matrix\n'
     '// into GX instead (UtageWidenProjection, below). The views are still logged and refreshed.\n'
     'bool UtageWidensView(uint32_t, float) { return false; }\n'
     '\n'
     'void UtageRememberView(uint32_t lr, uint32_t matrix) {\n'
     '    if (lr != 0x80601F6Cu && lr != 0x8060221Cu && lr != 0x80601F50u && lr != 0x80602200u) return;\n'
     '    const uint32_t view = matrix - 0x30u;\n'
     '    for (int i = 0; i < g_utageViewCount; ++i) {\n'
     '        if (g_utageViews[i] == view) return;\n'
     '    }\n'
     '    g_utageViews[g_utageViewCount < 8 ? g_utageViewCount++ : 7] = view;\n'
     '}\n'
     '\n'
     'void UtageNoteView(uint32_t lr, const char* form, float a, float b, float n, float f, float k) {\n'
     '    static uint32_t s_seen[24];\n'
     '    static int s_count = 0;\n'
     '    uint32_t bits;\n'
     '    std::memcpy(&bits, &a, sizeof(bits));\n'
     '    const uint32_t key = (lr & 0xFFFFu) ^ (bits >> 8);\n'
     '    for (int i = 0; i < s_count; ++i) {\n'
     '        if (s_seen[i] == key) return;\n'
     '    }\n'
     '    if (s_count == 24) return;\n'
     '    s_seen[s_count++] = key;\n'
     '    RT_LOGF(RT_TAG_VI, "camera: %s from %08X (%.3f, %.3f, near %.2f, far %.0f), scene %.0f fps, distance %.2f%s\\n",\n'
     '            form, lr, a, b, n, f, g_utageFps, k, UtageWidensView(lr, k) ? " widened" : "");\n'
     '}\n'
     '}  // namespace\n'
     '\n'
     '// Once a frame (UtageFpsApply_HLE): a new camera distance rebuilds the views\' projections.\n'
     'void UtageRefreshViews() {\n'
     '    const float k = Cheats::CameraDistance();\n'
     '    if (k == g_utageViewK) return;\n'
     '    g_utageViewK = k;\n'
     '    int cleared = 0;\n'
     '    for (int i = 0; i < g_utageViewCount; ++i) {\n'
     '        uint32_t flags = 0;\n'
     '        if (Memory::TryRead32(g_utageViews[i] + 0x70u, flags) && (flags & 0x80u) != 0 &&\n'
     '            Memory::TryWrite32(g_utageViews[i] + 0x70u, flags & ~0x80u)) {\n'
     '            ++cleared;\n'
     '        }\n'
     '    }\n'
     '    RT_LOGF(RT_TAG_VI, "camera: distance %.2f, %d of %d views rebuild\\n", k, cleared, g_utageViewCount);\n'
     '}\n'
     '\n'
     '// C_MTXFrustum(m, t, b, l, r, n, f) as the SDK computes it; a wider battle view scales t, b, l and r.\n'
     'extern "C" void UtageMTXFrustum_HLE(CpuContext* ctx) {\n'
     '    const uint32_t m = static_cast<uint32_t>(ctx->gpr[3]);\n'
     '    float t = static_cast<float>(ctx->fpr[1].d), b = static_cast<float>(ctx->fpr[2].d);\n'
     '    float l = static_cast<float>(ctx->fpr[3].d), r = static_cast<float>(ctx->fpr[4].d);\n'
     '    const float n = static_cast<float>(ctx->fpr[5].d), f = static_cast<float>(ctx->fpr[6].d);\n'
     '    const float k = Cheats::CameraDistance();\n'
     '    UtageRememberView(ctx->lr, m);\n'
     '    UtageNoteView(ctx->lr, "frustum", r - l, t - b, n, f, k);\n'
     '    if (UtageWidensView(ctx->lr, k)) {\n'
     '        const float s = std::min(k, 2.0f);\n'
     '        t *= s;\n'
     '        b *= s;\n'
     '        l *= s;\n'
     '        r *= s;\n'
     '    }\n'
     '    const float two_n = 2.0f * n;\n'
     '    const float w = 1.0f / (r - l), h = 1.0f / (t - b), depth = 1.0f / (f - n);\n'
     '    const float out[16] = {two_n * w, 0.0f, w * (r + l), 0.0f, 0.0f, two_n * h, h * (t + b), 0.0f,\n'
     '                           0.0f, 0.0f, -n * depth, depth * -(f * n), 0.0f, 0.0f, -1.0f, 0.0f};\n'
     '    for (int i = 0; i < 16; ++i) {\n'
     '        uint32_t bits;\n'
     '        std::memcpy(&bits, &out[i], sizeof(bits));\n'
     '        Memory::Write32(m + 4u * static_cast<uint32_t>(i), bits);\n'
     '    }\n'
     '}\n'
     'PPC_NATIVE_OVERRIDE_VOID(805B49C0, UtageMTXFrustum_HLE, (CpuContext* ctx), (ctx));\n'
     '\n'
     'extern "C" void UtageMTXPerspective_HLE(CpuContext* ctx) {\n'
     '    const uint32_t m = static_cast<uint32_t>(ctx->gpr[3]);\n'
     '    const float fov = static_cast<float>(ctx->fpr[1].d);\n'
     '    const float aspect = static_cast<float>(ctx->fpr[2].d);\n'
     '    const float n = static_cast<float>(ctx->fpr[3].d);\n'
     '    const float f = static_cast<float>(ctx->fpr[4].d);\n'
     '    constexpr float kDegToRad = 0.01745329238f;  // the SDK\'s constant (SDA2 0x808FE2AC)\n'
     '    float fovY = fov;\n'
     '    const float k = Cheats::CameraDistance();\n'
     '    UtageRememberView(ctx->lr, m);\n'
     '    UtageNoteView(ctx->lr, "perspective", fov, aspect, n, f, k);\n'
     '    if (UtageWidensView(ctx->lr, k) && fov > 1.0f && fov < 150.0f) {\n'
     '        const float wide = 2.0f * std::atan(std::tan(fov * 0.5f * kDegToRad) * k) / kDegToRad;\n'
     '        fovY = std::min(wide, 120.0f);\n'
     '    }\n'
     '    // C_MTXPerspective as the SDK computes it (Mtx44, row-major).\n'
     '    const float cot = 1.0f / static_cast<float>(std::tan(static_cast<double>(kDegToRad * (0.5f * fovY))));\n'
     '    const float depth = 1.0f / (f - n);\n'
     '    const float out[16] = {cot / aspect, 0.0f, 0.0f, 0.0f, 0.0f, cot, 0.0f, 0.0f,\n'
     '                           0.0f, 0.0f, -n * depth, depth * -(f * n), 0.0f, 0.0f, -1.0f, 0.0f};\n'
     '    for (int i = 0; i < 16; ++i) {\n'
     '        uint32_t bits;\n'
     '        std::memcpy(&bits, &out[i], sizeof(bits));\n'
     '        Memory::Write32(m + 4u * static_cast<uint32_t>(i), bits);\n'
     '    }\n'
     '}\n'
     'PPC_NATIVE_OVERRIDE_VOID(805B4A60, UtageMTXPerspective_HLE, (CpuContext* ctx), (ctx));\n'
     '\n'
     '// GXSetProjection (gx_transform.cpp) with a perspective matrix: MT\'s view loads its projection\n'
     '// from 0x80602218 (return address 0x80602234), the battle camera\'s included (aspect 1.905 on PC).\n'
     '// Widened as if the eye stood k times farther back: x and y scale over k. Cutscenes keep theirs.\n'
     '// The game still culls with its own frustum, so things at the new edges can appear late.\n'
     'void UtageWidenProjection(float* m, uint32_t lr) {\n'
     '    const float k = Cheats::CameraDistance();\n'
     '    // Battle only (the player camera exists): menus draw their 3D backgrounds through the same view,\n'
     '    // and a wider one showed black bands above and below them.\n'
     '    // Off: the battle camera\'s own field of view is widened instead (UtageLockOnUpdate), so the\n'
     '    // names and markers the game places from it follow the picture. Kept for reference.\n'
     '    if (true || k <= 1.0f || lr != 0x80602234u || g_utageFps == 30.0f || !g_utageInBattle) return;\n'
     '    const float s = 1.0f / std::min(k, 2.0f);\n'
     '    m[0] *= s;\n'
     '    m[1] *= s;\n'
     '    m[2] *= s;\n'
     '    m[4] *= s;\n'
     '    m[5] *= s;\n'
     '    m[6] *= s;\n'
     '    static float s_logged = 0.0f;\n'
     '    if (s_logged != k) {\n'
     '        s_logged = k;\n'
     '        RT_LOGF(RT_TAG_VI, "camera: battle view widened, distance %.2f (aspect %.3f)\\n", k,\n'
     '                m[0] != 0.0f ? m[5] / m[0] : 0.0f);\n'
     '    }\n'
     '}\n'
     '\n'
     '#if 0  // u_remap: no Utage address\nPPC_NATIVE_OVERRIDE_VOID(802BE4F4,'),
    # A texture copy shorter than its destination texture writes part of a texture the game assembles
    # in RAM: MT's pre-battle bloom builds one 160x112 texture from two EFB copies (0,448 160x80 at
    # 0x80FDE1E0 and 160,452 160x36 at row 76 of it) and samples it from RAM. EFB copies stay GPU-only
    # here, so that texture decoded stale RAM, the bloom saturated and the cutscene came out yellow/white.
    # Console copies always land in RAM; do that for these copies (Dolphin: partial texture updates).
    ('src/hle/gx/gx_copy.cpp',
     '    const uint32_t copiedHeight = std::max<uint32_t>(rawSrcHeight >> (g_texCopyState.dstMipmap ? 1 : 0), 1);\n',
     '    const uint32_t copiedHeight = std::max<uint32_t>(rawSrcHeight >> (g_texCopyState.dstMipmap ? 1 : 0), 1);\n'
     '    static const bool partialReadback = std::getenv("BASARA_PARTIAL_COPY_READBACK") != nullptr;\n'
     '    if (partialReadback && copiedHeight < g_texCopyState.dstHeight && copiedWidth >= g_texCopyState.dstWidth &&\n'
     '        aurora_flush_efb_copy_to_ram(GuestToHostPtr(da))) {\n'
     '        GxNotifyGuestRamDmaWrite(da, GXGetTexBufferSize(g_texCopyState.dstWidth, copiedHeight, g_texCopyState.dstFormat, GX_FALSE, 0));\n'
     '    }\n'),
    # Diagnostic: a file generated/b/copydump.req (holding an output prefix) makes the next frame's
    # texture copies read back into guest RAM and written as <prefix>_<n>_<w>x<h>_f<fmt>.raw.
    ('src/hle/gx/gx_copy.cpp',
     '    GXCopyTex(GuestToHostPtr(da), (GXBool)c);\n',
     '    GXCopyTex(GuestToHostPtr(da), (GXBool)c);\n'
     '    {  // Utage diagnostic\n'
     '        static int s_dumpFrame = -1, s_dumpIndex = 0, s_lastCheck = -1;\n'
     '        static std::string s_prefix;\n'
     '        if (s_lastCheck != g_gxFrameCount) {\n'
     '            s_lastCheck = g_gxFrameCount;\n'
     '            if (s_dumpFrame >= 0 && s_dumpFrame != g_gxFrameCount) s_dumpFrame = -1;\n'
     '            if (std::FILE* f = std::fopen("generated/b/copydump.req", "rb")) {\n'
     '                char buf[512] = {};\n'
     '                std::fgets(buf, sizeof(buf) - 1, f);\n'
     '                std::fclose(f);\n'
     '                std::remove("generated/b/copydump.req");\n'
     '                s_prefix = buf;\n'
     '                while (!s_prefix.empty() && (s_prefix.back() == \'\\n\' || s_prefix.back() == \'\\r\' || s_prefix.back() == \' \')) s_prefix.pop_back();\n'
     '                s_dumpFrame = g_gxFrameCount; s_dumpIndex = 0;\n'
     '            }\n'
     '        }\n'
     '        if (s_dumpFrame == g_gxFrameCount && !s_prefix.empty()) {\n'
     '            const bool ok = aurora_flush_efb_copy_to_ram(GuestToHostPtr(da));\n'
     '            const uint32_t bytes = GXGetTexBufferSize(g_texCopyState.dstWidth, g_texCopyState.dstHeight, g_texCopyState.dstFormat, GX_FALSE, 0);\n'
     '            char name[640];\n'
     '            std::snprintf(name, sizeof(name), "%s_%02d_%ux%u_f%u_%08X.raw", s_prefix.c_str(), s_dumpIndex++, g_texCopyState.dstWidth, g_texCopyState.dstHeight, g_texCopyState.dstFormat, da);\n'
     '            if (std::FILE* o = std::fopen(name, "wb")) { std::fwrite(GuestToHostPtr(da, bytes), 1, bytes, o); std::fclose(o); }\n'
     '            RT_LOGF(RT_TAG_GX, "[copydump] %s readback=%d src %u,%u %ux%u clear=%u\\n", name, ok ? 1 : 0, rawSrcLeft, rawSrcTop, rawSrcWidth, rawSrcHeight, c);\n'
     '        }\n'
     '    }\n'),
    ('src/hle/gx/gx_copy.cpp', '#include <dolphin/gx/GXAurora.h>\n', '#include <dolphin/gx/GXAurora.h>\n#include <aurora/aurora.h>\n'),
    # Diagnostic: a file generated/b/memdump.req (written by u-shots "SEC:dump", holding the output
    # path) makes the runtime write MEM1/MEM2 snapshots there.
    ('src/hle/vi.cpp',
     '    std::call_once(once, [] {\n        std::thread([] {\n            const auto start = std::chrono::steady_clock::now();\n',
     '    std::call_once(once, [] {\n'
     '        std::thread([] {  // Utage diagnostic\n'
     '            const std::filesystem::path req = std::filesystem::path("generated") / "b" / "memdump.req";\n'
     '            for (;;) {\n'
     '                std::this_thread::sleep_for(std::chrono::milliseconds(100));\n'
     '                std::error_code ec;\n'
     '                if (!std::filesystem::exists(req, ec)) continue;\n'
     '                std::string out;\n'
     '                { std::ifstream f(req); std::getline(f, out); }\n'
     '                std::filesystem::remove(req, ec);\n'
     '                while (!out.empty() && (out.back() == \'\\r\' || out.back() == \' \')) out.pop_back();\n'
     '                if (out.empty()) continue;\n'
     '                std::ostringstream log;\n'
     '                SystemBridge::WriteGuestMemorySnapshot(log, std::filesystem::path(out));\n'
     '                RT_LOGF(RT_TAG_VI, "[memdump] %s", log.str().c_str());\n'
     '            }\n'
     '        }).detach();\n'
     '        std::thread([] {\n            const auto start = std::chrono::steady_clock::now();\n'),
    ('src/hle/vi.cpp', '#include "system_stats.h"\n', '#include "system_stats.h"\n#include "system_bridge.h"\n#include <filesystem>\n#include <fstream>\n'),
    ('src/hle/vi.cpp',
     '                Fiber::GuestFiberManager::DumpGuestThreads(dump);\n',
     '                Fiber::GuestFiberManager::DumpGuestThreads(dump);\n'
     '                for (uint32_t q = 0; q < 32; ++q) {  // Utage diagnostic: RunQueue[q] head/tail\n'
     '                    uint32_t head = 0, tail = 0;\n'
     '                    ::Memory::TryRead32(0x8097EC30u + q * 8u, head);\n'
     '                    ::Memory::TryRead32(0x8097EC34u + q * 8u, tail);\n'
     '                    if (head || tail) dump << "[fiber] RunQueue[" << q << "] head=0x" << std::hex << head\n'
     '                                           << " tail=0x" << tail << std::dec << "\\n";\n'
     '                }\n'),
    # Diagnostic: one-frame GX trace, armed together with a copydump request ("SEC:copies").
    ('src/hle/gx/gx_copy.cpp', '#include <aurora/aurora.h>\n',
     '#include <aurora/aurora.h>\n#include <cstdarg>\n'
     'static int g_utageTraceFrame = -1;  // Utage diagnostic\n'
     'extern "C" void UtageTrace(const char* fmt, ...) {\n'
     '    if (g_utageTraceFrame != g_gxFrameCount) return;\n'
     '    char buf[256]; va_list ap; va_start(ap, fmt); std::vsnprintf(buf, sizeof(buf), fmt, ap); va_end(ap);\n'
     '    RT_LOGF(RT_TAG_GX, "[trace] %s\\n", buf);\n'
     '}\n'),
    ('src/hle/gx/gx_copy.cpp', '                s_dumpFrame = g_gxFrameCount; s_dumpIndex = 0;\n',
     '                s_dumpFrame = g_gxFrameCount; s_dumpIndex = 0; g_utageTraceFrame = g_gxFrameCount;\n'),
    ('src/hle/gx/gx_copy.cpp', 'extern "C" void GX__CopyDisp_8016fc38(uint32_t da, uint32_t c) {\n',
     'extern "C" void GX__CopyDisp_8016fc38(uint32_t da, uint32_t c) {\n    UtageTrace("copydisp %08X clear %u", da, c);\n'),
    ('src/hle/gx/gx_copy.cpp', '    GXCopyTex(GuestToHostPtr(da), (GXBool)c);\n',
     '    UtageTrace("copytex %08X %ux%u f%u src %u,%u %ux%u clear %u", da, g_texCopyState.dstWidth, g_texCopyState.dstHeight, g_texCopyState.dstFormat, rawSrcLeft, rawSrcTop, rawSrcWidth, rawSrcHeight, c);\n'
     '    GXCopyTex(GuestToHostPtr(da), (GXBool)c);\n'),
    ('src/hle/gx/gx_vertex.cpp', '    UtageQuadDiag(t, nv, "begin");\n',
     '    UtageQuadDiag(t, nv, "begin");\n    UtageTrace("begin p%u vf%u n%u", t, vf, nv);\n'),
    ('src/hle/gx/gx_vertex.cpp', 'void UtageQuadDiag(uint32_t prim, uint32_t nv, const char* path) {  // Utage diagnostic\n',
     'extern "C" void UtageTrace(const char* fmt, ...);\nvoid UtageQuadDiag(uint32_t prim, uint32_t nv, const char* path) {  // Utage diagnostic\n'),
    ('src/hle/gx/gx_dl.cpp', '    UtageDlDiag(0);\n',
     '    UtageDlDiag(0);\n    UtageTrace("calldl %08X+%u", listAddr, nbytes);\n'),
    ('src/hle/gx/gx_dl.cpp', 'void UtageDlDiag(int kind) {  // Utage diagnostic: kind 0 = call, 1 = fallback\n',
     'extern "C" void UtageTrace(const char* fmt, ...);\nvoid UtageDlDiag(int kind) {  // Utage diagnostic: kind 0 = call, 1 = fallback\n'),
    ('src/hle/gx/gx_pixel.cpp', 'static void UtagePixDiag(const char* what, uint32_t a, uint32_t b) {  // Utage diagnostic\n',
     'extern "C" void UtageTrace(const char* fmt, ...);\nstatic void UtagePixDiag(const char* what, uint32_t a, uint32_t b) {  // Utage diagnostic\n'),
    ('src/hle/gx/gx_pixel.cpp', 'extern "C" void GX__SetBlendMode_8017277c(uint32_t t, uint32_t s, uint32_t d, uint32_t op) {\n',
     'extern "C" void GX__SetBlendMode_8017277c(uint32_t t, uint32_t s, uint32_t d, uint32_t op) {\n    UtageTrace("blend t%u s%u d%u op%u", t, s, d, op);\n'),
    ('src/hle/gx/gx_pixel.cpp', 'extern "C" void GX__SetZMode_80172824(uint32_t ce, uint32_t f, uint32_t ue) {\n',
     'extern "C" void GX__SetZMode_80172824(uint32_t ce, uint32_t f, uint32_t ue) {\n    UtageTrace("zmode %u f%u upd%u", ce, f, ue);\n'),
    ('src/hle/gx/gx_pixel.cpp', 'extern "C" void GX__SetAlphaCompare_80172088(uint32_t c0, uint32_t r0, uint32_t op, uint32_t c1, uint32_t r1) {\n',
     'extern "C" void GX__SetAlphaCompare_80172088(uint32_t c0, uint32_t r0, uint32_t op, uint32_t c1, uint32_t r1) {\n    UtageTrace("alphacmp %u %u op%u %u %u", c0, r0, op, c1, r1);\n'),
    ('src/hle/gx/gx_pixel.cpp', '    UtagePixDiag("alphaupdate", en, 0);\n', '    UtagePixDiag("alphaupdate", en, 0);\n    UtageTrace("alphaupdate %u", en);\n'),
    ('src/hle/gx/gx_pixel.cpp', 'extern "C" void GX__SetColorUpdate_801727cc(uint32_t en) {\n',
     'extern "C" void GX__SetColorUpdate_801727cc(uint32_t en) {\n    UtageTrace("colorupdate %u", en);\n'),
    ('src/hle/gx/gx_tev.cpp', 'static void UtageTevDiag(const char* what, uint32_t a, uint32_t b, uint32_t c, uint32_t d, uint32_t e, uint32_t f) {  // Utage diagnostic\n',
     'extern "C" void UtageTrace(const char* fmt, ...);\nstatic void UtageTevDiag(const char* what, uint32_t a, uint32_t b, uint32_t c, uint32_t d, uint32_t e, uint32_t f) {  // Utage diagnostic\n'),
    ('src/hle/gx/gx_tev.cpp', 'extern "C" void GX__SetNumTevStages_801722a8(uint32_t n) {\n',
     'extern "C" void GX__SetNumTevStages_801722a8(uint32_t n) {\n    UtageTrace("numtev %u", n);\n'),
    ('src/hle/gx/gx_tev.cpp', 'extern "C" void GX__SetTevOrder_8017214c(uint32_t s, uint32_t c, uint32_t m, uint32_t col) {\n',
     'extern "C" void GX__SetTevOrder_8017214c(uint32_t s, uint32_t c, uint32_t m, uint32_t col) {\n    UtageTrace("tevorder s%u coord%u map%u chan%u", s, c, m, col);\n'),
    ('src/hle/gx/gx_tev.cpp', 'extern "C" void GX__SetTevColorIn_80171ce0(uint32_t s, uint32_t a, uint32_t b, uint32_t c, uint32_t d) {\n',
     'extern "C" void GX__SetTevColorIn_80171ce0(uint32_t s, uint32_t a, uint32_t b, uint32_t c, uint32_t d) {\n    UtageTrace("colorin s%u %u %u %u %u", s, a, b, c, d);\n'),
    ('src/hle/gx/gx_tev.cpp', 'extern "C" void GX__SetTevAlphaIn_80171d20(uint32_t s, uint32_t a, uint32_t b, uint32_t c, uint32_t d) {\n',
     'extern "C" void GX__SetTevAlphaIn_80171d20(uint32_t s, uint32_t a, uint32_t b, uint32_t c, uint32_t d) {\n    UtageTrace("alphain s%u %u %u %u %u", s, a, b, c, d);\n'),
    ('src/hle/gx/gx_tev.cpp', '    if (op >= 8) UtageTevDiag("colorop", s, op, b, sc, cl, or_);\n',
     '    if (op >= 8) UtageTevDiag("colorop", s, op, b, sc, cl, or_);\n    UtageTrace("colorop s%u op%u b%u sc%u cl%u out%u", s, op, b, sc, cl, or_);\n'),
    ('src/hle/gx/gx_tev.cpp', '    if (op >= 8) UtageTevDiag("alphaop", s, op, b, sc, cl, or_);\n',
     '    if (op >= 8) UtageTevDiag("alphaop", s, op, b, sc, cl, or_);\n    UtageTrace("alphaop s%u op%u b%u sc%u cl%u out%u", s, op, b, sc, cl, or_);\n'),
    ('src/hle/gx/gx_tev.cpp', 'extern "C" void GX__SetTevColor_80171e10(uint32_t id, uint32_t cp) {\n',
     'extern "C" void GX__SetTevColor_80171e10(uint32_t id, uint32_t cp) {\n    { uint32_t v = 0; Memory::TryRead32(cp, v); UtageTrace("tevcolor %u %08X", id, v); }\n'),
    ('src/hle/gx/gx_tev.cpp', 'extern "C" void GX__SetTevKColor_80171ed4(uint32_t id, uint32_t cp) {\n',
     'extern "C" void GX__SetTevKColor_80171ed4(uint32_t id, uint32_t cp) {\n    { uint32_t v = 0; Memory::TryRead32(cp, v); UtageTrace("kcolor %u %08X", id, v); }\n'),
    ('src/hle/gx/gx_tev.cpp', 'extern "C" void GX__SetTevKColorSel_80171f30(uint32_t s, uint32_t sel) {',
     'extern "C" void GX__SetTevKColorSel_80171f30(uint32_t s, uint32_t sel) { UtageTrace("kcsel s%u %u", s, sel);'),
    ('src/hle/gx/gx_tev.cpp', 'extern "C" void GX__SetTevKAlphaSel_80171f80(uint32_t s, uint32_t sel) {',
     'extern "C" void GX__SetTevKAlphaSel_80171f80(uint32_t s, uint32_t sel) { UtageTrace("kasel s%u %u", s, sel);'),
    ('src/hle/gx/gx_texture.cpp', 'extern "C" void GX__LoadTexObj_80170f2c(uint32_t oa, uint32_t tid) {\n',
     'extern "C" void UtageTrace(const char* fmt, ...);\n'
     'extern "C" void GX__LoadTexObj_80170f2c(uint32_t oa, uint32_t tid) {\n'
     '    { uint32_t w[6] = {}; for (int i = 0; i < 6; ++i) Memory::TryRead32(oa + i * 4, w[i]); UtageTrace("loadtex map%u obj %08X: %08X %08X %08X %08X %08X %08X", tid, oa, w[0], w[1], w[2], w[3], w[4], w[5]); }\n'),
    ('src/hle/gx/gx_lighting.cpp', 'extern "C" void GX__SetChanCtrl_80170570(uint32_t ch, uint32_t en, uint32_t as, uint32_t ms, uint32_t lm, uint32_t df, uint32_t af) {\n',
     'extern "C" void UtageTrace(const char* fmt, ...);\n'
     'extern "C" void GX__SetChanCtrl_80170570(uint32_t ch, uint32_t en, uint32_t as, uint32_t ms, uint32_t lm, uint32_t df, uint32_t af) {\n'
     '    UtageTrace("chanctrl %u en%u amb%u mat%u lights%X df%u af%u", ch, en, as, ms, lm, df, af);\n'),
    # --- 0.5.8: the display-list path, from Perfetto CPU samples of busy battles on a Poco X6 ---
    # GX_HLE_FIFO_Write32 was 14-16% of the game thread: MT calls each display list with three raw
    # FIFO writes (805F0140, 805F0220), and GX__CallDisplayList_80172f64 runs inline under them.
    # Read BASARA_DL_SOFT once: getenv ran for every display list (35 of 6379 samples).
    ('src/hle/gx/gx_dl.cpp',
     '        if (static bool s_softLogged = false; !s_softLogged && std::getenv("BASARA_DL_SOFT")) {\n',
     '        static const bool s_dlSoft = std::getenv("BASARA_DL_SOFT") != nullptr;  // once: every list runs this\n'
     '        if (static bool s_softLogged = false; !s_softLogged && s_dlSoft) {\n'),
    # The vertex-state snapshot holds raw bytes: VtxAttrFmt and VtxArray have default member
    # initializers, so every snapshot (one or two per display list) first filled 208 + 26 entries
    # with defaults that the memcpy right after overwrote (12% of the FIFO path).
    ('src/hle/gx/gx_dl.cpp', '#include <unordered_map>\n', '#include <type_traits>\n#include <unordered_map>\n'),
    ('src/hle/gx/gx_dl.cpp',
     'struct HleGxVertexStateSnapshot {\n'
     '    GXAttrType vtxDesc[26];\n'
     '    VtxAttrFmt vtxAttrFmt[8][26];\n'
     '    HleGxState::VtxArray vtxArray[26];\n',
     '// Uninitialized storage for memcpy\'d copies (rows are copied in and out whole).\n'
     'template <typename T>\n'
     'struct alignas(T) RawCopyOf {\n'
     '    unsigned char bytes[sizeof(T)];\n'
     '};\n'
     'static_assert(std::is_trivially_copyable_v<VtxAttrFmt> && std::is_trivially_copyable_v<HleGxState::VtxArray>);\n'
     '\n'
     'struct HleGxVertexStateSnapshot {\n'
     '    GXAttrType vtxDesc[26];\n'
     '    RawCopyOf<VtxAttrFmt> vtxAttrFmt[8][26];\n'
     '    RawCopyOf<HleGxState::VtxArray> vtxArray[26];\n'),
    # The layout hash, recomputed after each real VCD/VAT change (MT changes them between most
    # lists): 650 serial FNV steps (17% of the FIFO path) become a packed copy and one XXH3.
    ('src/hle/gx/gx_dl.cpp',
     '    uint64_t hash = 1469598103934665603ull;\n'
     '    auto mix = [&hash](uint32_t value) {\n'
     '        hash ^= static_cast<uint64_t>(value);\n'
     '        hash *= 1099511628211ull;\n'
     '    };\n'
     '    for (int attr = 0; attr < 26; ++attr) {\n'
     '        mix(static_cast<uint32_t>(g_hleGxState.vtxDesc[attr]));\n'
     '    }\n'
     '    for (int fmt = 0; fmt < 8; ++fmt) {\n'
     '        for (int attr = 0; attr < 26; ++attr) {\n'
     '            const auto& f = g_hleGxState.vtxAttrFmt[fmt][attr];\n'
     '            mix(static_cast<uint32_t>(f.cnt));\n'
     '            mix(static_cast<uint32_t>(f.type));\n'
     '            mix(static_cast<uint32_t>(f.frac));\n'
     '        }\n'
     '    }\n'
     '    g_hleGxState.vtxLayoutHash = hash;\n',
     '    // Packed (desc words, then cnt/type/frac bytes per format and attribute) and hashed at once.\n'
     '    uint8_t packed[26 * 4 + 8 * 26 * 3];\n'
     '    size_t n = 0;\n'
     '    for (int attr = 0; attr < 26; ++attr) {\n'
     '        const uint32_t desc = static_cast<uint32_t>(g_hleGxState.vtxDesc[attr]);\n'
     '        std::memcpy(packed + n, &desc, sizeof(desc));\n'
     '        n += sizeof(desc);\n'
     '    }\n'
     '    for (int fmt = 0; fmt < 8; ++fmt) {\n'
     '        for (int attr = 0; attr < 26; ++attr) {\n'
     '            const auto& f = g_hleGxState.vtxAttrFmt[fmt][attr];\n'
     '            packed[n++] = static_cast<uint8_t>(f.cnt);\n'
     '            packed[n++] = static_cast<uint8_t>(f.type);\n'
     '            packed[n++] = f.frac;\n'
     '        }\n'
     '    }\n'
     '    g_hleGxState.vtxLayoutHash = static_cast<uint64_t>(XXH3_64bits(packed, n));\n'),
    # The scan cache's lookup (std::unordered_map: a prime modulo and a node chase, 31% of the FIFO
    # path) gets a direct-mapped front: the same few hundred lists come back every frame. Node
    # pointers survive inserts and rehashes; only the clear below drops them, and clears the front too.
    ('src/hle/gx/gx_dl.cpp',
     '    std::unordered_map<uint64_t, DlScanCacheRecord> entries{};\n',
     '    std::unordered_map<uint64_t, DlScanCacheRecord> entries{};\n'
     '    struct FrontSlot {\n'
     '        uint64_t key = 0;\n'
     '        DlScanCacheRecord* record = nullptr;\n'
     '    };\n'
     '    std::array<FrontSlot, 2048> front{};\n'),
    ('src/hle/gx/gx_dl.cpp',
     'static DlScanCacheProbe ProbeDlScanCache(',
     'static DlScanCacheRecord* DlScanCacheFind(DlScanCacheState& cache, uint64_t key) {\n'
     '    auto& slot = cache.front[(key ^ (key >> 21) ^ (key >> 42)) & (cache.front.size() - 1)];\n'
     '    if (slot.record != nullptr && slot.key == key) {\n'
     '        return slot.record;\n'
     '    }\n'
     '    const auto it = cache.entries.find(key);\n'
     '    if (it == cache.entries.end()) {\n'
     '        return nullptr;\n'
     '    }\n'
     '    slot.key = key;\n'
     '    slot.record = &it->second;\n'
     '    return slot.record;\n'
     '}\n\n'
     'static DlScanCacheProbe ProbeDlScanCache('),
    ('src/hle/gx/gx_dl.cpp',
     '    const auto it = s_cache.entries.find(key);\n'
     '    if (it != s_cache.entries.end()) {\n'
     '        auto& record = it->second;\n',
     '    if (DlScanCacheRecord* found = DlScanCacheFind(s_cache, key); found != nullptr) {\n'
     '        auto& record = *found;\n'),
    ('src/hle/gx/gx_dl.cpp',
     '        s_cache.entries.clear();\n',
     '        s_cache.entries.clear();\n'
     '        s_cache.front.fill({});\n'),
    # --- Lock target (basara_frameskip.cpp, UtageLockOnUpdate) ---
    ('src/hle/basara_frameskip.cpp', 'void UtageWidenProjection(float* m, uint32_t lr) {\n',
     LOCK_CPP + '\nvoid UtageWidenProjection(float* m, uint32_t lr) {\n'),
    ('src/hle/basara_frameskip.cpp', 'void UtageRefreshViews();  // the camera distance, below\n',
     'void UtageRefreshViews();  // the camera distance, below\nvoid UtageLockOnUpdate();  // lock target, below\n'),
    ('src/hle/basara_frameskip.cpp', '    UtageRefreshViews();\n    const uint32_t main = Memory::Read32(kUtageMainPtr);\n',
     '    UtageRefreshViews();\n    UtageLockOnUpdate();\n    const uint32_t main = Memory::Read32(kUtageMainPtr);\n'),
    ('src/hle/basara_frameskip.cpp', '#include <cmath>\n', '#include <cmath>\n#include <string>\n#include <unordered_map>\n'),
    ('src/virtual_remote.cpp', '#include "virtual_remote.h"\n',
     '#include "virtual_remote.h"\n\nfloat UtageLockOnStickX();  // lock target (hle/basara_frameskip.cpp)\n'
     'void UtageLockOnPlayerStick(float x);\n'),
    ('src/virtual_remote.cpp', '        merge(AutomationIntent());\n',
     '        merge(AutomationIntent());\n'
     '        // Lock target: turns the camera toward the locked enemy while the player\'s right stick rests.\n'
     '        UtageLockOnPlayerStick(intent.rStick[0]);  // a flick switches the locked enemy\n'
     '        if (intent.rStick[0] == 0.0f) intent.rStick[0] = UtageLockOnStickX();\n'),
    # Leaving the screen saves the driver's pipeline cache from here: the paused game thread never
    # sees SDL's background event (aurora window.cpp saves on it), so a swipe out of Recents during
    # the background shader build lost every shader built since the last save (0.6.0).
    ('src/android/android_bridge.cpp',
     '        HostSuspend::RequestPause(true);\n',
     '        HostSuspend::RequestPause(true);\n'
     '        // The shaders built so far go to disk now, off this (UI) thread: the paused game thread\n'
     '        // never sees SDL\'s background event, which aurora saves them on, and a swipe out of\n'
     '        // Recents then ends the process without one.\n'
     '        std::thread([] { aurora_save_pipeline_caches(); }).detach();\n'),
    ('src/android/android_bridge.cpp',
     '// GameActivity.nativeSetCameraDistance: Settings > Display > Camera Distance (cheats.cpp).\n',
     'bool UtageLockOnToggle();  // hle/basara_frameskip.cpp\n'
     'void UtageSetGameSpeed(int percent);  // hle/basara_frameskip.cpp\n\n'
     '// GameActivity.nativeSetGameSpeed: Settings > Performance > Game Speed (100-200%).\n'
     'JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeSetGameSpeed(JNIEnv*, jclass, jint percent)\n'
     '{\n'
     '    UtageSetGameSpeed(static_cast<int>(percent));\n'
     '}\n\n'
     '// GameActivity.nativeToggleLockOn: R3 and the touch LOCK button. Returns whether it is now on.\n'
     'JNIEXPORT jboolean JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeToggleLockOn(JNIEnv*, jclass)\n'
     '{\n'
     '    return UtageLockOnToggle() ? JNI_TRUE : JNI_FALSE;\n'
     '}\n\n'
     '// GameActivity.nativeSetCameraDistance: Settings > Display > Camera Distance (cheats.cpp).\n'),
    # The overlay's CPU and game ms from the game thread's own CPU time (1.0.0): wall time minus its
    # idle and the producer's frame-worker waits read 0% with GX Thread on, where the GX thread waits.
    ('src/settings_overlay.cpp', '#include "system_stats.h"\n', '#include "system_stats.h"\n#include "guest_profiler.h"\n'),
    ('src/settings_overlay.cpp',
     '    static uint64_t s_lastIdle = 0, s_lastGx = 0, s_lastDraws = 0;\n',
     '    static uint64_t s_lastIdle = 0, s_lastGx = 0, s_lastDraws = 0;\n'
     '    static double s_lastCpuMs = 0.0;\n'),
    ('src/settings_overlay.cpp',
     '        s_stats.loadPercent = static_cast<float>(busyNs * 100.0 / wallNs);\n'
     '        s_stats.busyMs = n ? static_cast<float>(busyNs / 1e6 / n) : 0.0f;\n',
     '        // The game thread\'s own CPU time (this runs on it: settings_overlay::Draw from GXCopyDisp or\n'
     '        // the VI present). Wall time minus its idle and the producer\'s frame-worker waits read 0%\n'
     '        // with GX Thread on, where the GX thread is the one waiting (a GPU-bound menu showed 0%).\n'
     '        double cpuUser = 0.0, cpuKernel = 0.0;\n'
     '        GuestProfiler::ThreadCpuMs(&cpuUser, &cpuKernel);\n'
     '        const double cpuMs = cpuUser + cpuKernel - s_lastCpuMs;\n'
     '        const double usedNs = cpuMs > 0.0 ? cpuMs * 1e6 : busyNs;  // no thread clock: the old estimate\n'
     '        s_stats.loadPercent = static_cast<float>(usedNs * 100.0 / wallNs);\n'
     '        s_stats.busyMs = n ? static_cast<float>(usedNs / 1e6 / n) : 0.0f;\n'),
    ('src/settings_overlay.cpp',
     '    s_lastWorker = worker;\n'
     '    return s_stats;\n',
     '    s_lastWorker = worker;\n'
     '    {\n'
     '        double cpuUser = 0.0, cpuKernel = 0.0;\n'
     '        GuestProfiler::ThreadCpuMs(&cpuUser, &cpuKernel);\n'
     '        s_lastCpuMs = cpuUser + cpuKernel;\n'
     '    }\n'
     '    return s_stats;\n'),
    # Game rumble (1.0.0): the Wii Remote motor drives the gamepad on that channel and, through the app,
    # the phone's vibrator; Settings > Controls > Rumble.
    ('src/hle/input/wpad.cpp', '#include <cstdint>\n', '#include "runtime_log.h"\n#include "virtual_remote.h"\n\n#include <atomic>\n#include <cstdint>\n#include <dolphin/pad.h>\n'),
    ('src/hle/input/wpad.cpp',
     'extern "C" void WPADControlMotor_HLE(uint32_t chan, uint32_t command)\n'
     '{\n'
     '    (void)chan;\n'
     '    (void)command;\n'
     '}\n',
     '// Game rumble (Settings > Controls > Rumble: 0 off, 1 the gamepad, 2 the gamepad and the phone). A\n'
     '// motor that turns on or off goes to the gamepad playing that channel (aurora PADControlMotor, SDL\n'
     '// rumble); the bits let the app pulse the phone\'s vibrator while it is on (nativeRumbleBits).\n'
     'namespace {\n'
     'std::atomic<uint32_t> g_wpadMotorBits{0};\n'
     'std::atomic<int> g_wpadRumbleMode{1};\n'
     '}  // namespace\n'
     '\n'
     'extern "C" uint32_t WPAD_HLE_MotorBits() { return g_wpadMotorBits.load(std::memory_order_relaxed); }\n'
     '\n'
     'extern "C" void WPAD_HLE_StopMotors() {\n'
     '    const uint32_t bits = g_wpadMotorBits.exchange(0, std::memory_order_relaxed);\n'
     '    for (uint32_t chan = 0; chan < 4; ++chan) {\n'
     '        const int port = VirtualRemote::PadPortFor(chan);\n'
     '        if ((bits & (1u << chan)) != 0 && port >= 0) PADControlMotor(static_cast<uint32_t>(port), PAD_MOTOR_STOP);\n'
     '    }\n'
     '}\n'
     '\n'
     'extern "C" void WPAD_HLE_SetRumbleMode(int mode) {\n'
     '    g_wpadRumbleMode.store(mode, std::memory_order_relaxed);\n'
     '    if (mode == 0) WPAD_HLE_StopMotors();\n'
     '}\n'
     '\n'
     'extern "C" void WPADControlMotor_HLE(uint32_t chan, uint32_t command)\n'
     '{\n'
     '    if (chan >= 4) return;\n'
     '    static bool s_logged = false;\n'
     '    if (!s_logged && command != 0) {\n'
     '        s_logged = true;\n'
     '        RT_LOGF(RT_TAG_HLE, "rumble: the game drives the Wii Remote motor (channel %u)\\n", chan);\n'
     '    }\n'
     '    const bool on = command != 0 && g_wpadRumbleMode.load(std::memory_order_relaxed) != 0;\n'
     '    const uint32_t bit = 1u << chan;\n'
     '    const uint32_t before = on ? g_wpadMotorBits.fetch_or(bit, std::memory_order_relaxed)\n'
     '                               : g_wpadMotorBits.fetch_and(~bit, std::memory_order_relaxed);\n'
     '    if (((before & bit) != 0) == on) return;  // unchanged: the game repeats its command every frame\n'
     '    // The gamepad playing that channel (Two Players moves the first one to player 2).\n'
     '    const int port = VirtualRemote::PadPortFor(chan);\n'
     '    if (port >= 0) PADControlMotor(static_cast<uint32_t>(port), on ? PAD_MOTOR_RUMBLE : PAD_MOTOR_STOP);\n'
     '}\n'),
    ('src/android/android_bridge.cpp',
     'void UtageSetGameSpeed(int percent);  // hle/basara_frameskip.cpp\n',
     'void UtageSetGameSpeed(int percent);  // hle/basara_frameskip.cpp\n'
     'uint32_t WPAD_HLE_MotorBits();         // hle/input/wpad.cpp\n'
     'void WPAD_HLE_StopMotors();\n'
     'void WPAD_HLE_SetRumbleMode(int mode);\n\n'
     '// GameActivity.nativeSetRumble: Settings > Controls > Rumble (0 off, 1 gamepad, 2 gamepad and phone).\n'
     'JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeSetRumble(JNIEnv*, jclass, jint mode)\n'
     '{\n'
     '    WPAD_HLE_SetRumbleMode(static_cast<int>(mode));\n'
     '}\n\n'
     '// GameActivity.nativeRumbleBits: the Wii Remote motors on now (bit 0 = channel 0), for the phone\'s vibrator.\n'
     'JNIEXPORT jint JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeRumbleBits(JNIEnv*, jclass)\n'
     '{\n'
     '    return static_cast<jint>(WPAD_HLE_MotorBits());\n'
     '}\n'),
    ('src/android/android_bridge.cpp',
     '        HostSuspend::RequestPause(true);\n'
     '        // The shaders built so far',
     '        HostSuspend::RequestPause(true);\n'
     '        WPAD_HLE_StopMotors();  // a motor left on would buzz until the game came back\n'
     '        // The shaders built so far'),
    ('src/android/android_bridge.cpp',
     '        HostSuspend::RequestPause(false);\n',
     '        HostSuspend::RequestPause(false);\n'
     '        WPAD_HLE_StopMotors();\n'),
    # Cheats for Utage (1.0.0): data writes from the community's S3HJ08 Gecko codes, +0x2000 on this
    # runtime's heap; the Basara 2 call hooks (other functions at their addresses here) go.
    ('include/abi_bridge.h',
     '    // Basara cheats (cheats.cpp). The target is a constant at every static call site, so these fold\n'
     '    // away everywhere else; indirect calls pay four compares.\n'
     '    // The shop\'s purchase (0x80048B20) stores money - price, then refreshes the shop through 0x80158650.\n'
     '    if (target == 0x80158650u) {\n'
     '        BasaraCheats_BeforeShopRefresh(ctx);\n'
     '    }\n'
     '    // cPl::hpSub(this, amount): every HP loss of a player character.\n'
     '    if (target == 0x80247BE0u) {\n'
     '        BasaraCheats_BeforeHpSub(ctx);\n'
     '    }\n'
     '    // The damage virtual (vtable slot 0x70) every character class shares, always reached via bctrl.\n'
     '    if (target == 0x8012C850u) {\n'
     '        BasaraCheats_BeforeDamage(ctx);\n'
     '    }\n'
     '    // cPl::plGaugeCalc: a character\'s Basara gauge update, once a frame.\n'
     '    if (target == 0x8022D4D8u) {\n'
     '        BasaraCheats_BeforeGaugeCalc(ctx);\n'
     '    }\n'
     '    // The cameras\' MTXPerspective wrapper: camera distance widens the main camera\'s field of view.\n'
     '    if (target == 0x802BF3F4u) {\n'
     '        BasaraCheats_BeforePerspective(ctx);\n'
     '    }\n'
     ,
     '    // Utage: the Basara 2 cheat hooks lived here, at Basara 2 addresses that are other functions in this\n'
     '    // game. Utage\'s cheats write data instead (cheats.cpp Apply, from its fps manager hook).\n'
    ),
    ('src/cheats.cpp',
     'void Apply() {\n'
     '    if (!Available()) {\n'
     '        return;\n'
     '    }\n'
     '    if (InfiniteMoney()) {\n'
     '        // Logged each time the game had changed it (boot, loading a save, spending), the first few times.\n'
     '        static int s_logged = 0;\n'
     '        uint32_t before = 0;\n'
     '        Memory::TryRead32(kMoneyAddr, before);\n'
     '        const uint32_t amount = g_amount.load(std::memory_order_relaxed);\n'
     '        if (Memory::TryWrite32(kMoneyAddr, amount) && before != amount && s_logged < 8) {\n'
     '            ++s_logged;\n'
     '            RT_LOGF(RT_TAG_OS, "cheats: infinite money holds %u (was %u)\\n", amount, before);\n'
     '        }\n'
     '    } else if (g_oncePending.exchange(false)) {\n'
     '        const uint32_t amount = g_amount.load(std::memory_order_relaxed);\n'
     '        if (Memory::TryWrite32(kMoneyAddr, amount)) {\n'
     '            RT_LOGF(RT_TAG_OS, "cheats: money set to %u once\\n", amount);\n'
     '        }\n'
     '    }\n'
     '    // Once a second: a save loaded later replaces what was opened before it.\n'
     '    static uint32_t s_frame = 0;\n'
     '    if (g_unlockAll.load(std::memory_order_relaxed) && ++s_frame % 60u == 1u) {\n'
     '        static int s_logged = 0;\n'
     '        const uint32_t opened = UnlockAllNow();\n'
     '        if (opened != 0 && s_logged < 8) {\n'
     '            ++s_logged;\n'
     '            RT_LOGF(RT_TAG_OS, "cheats: unlock all opened %u entries\\n", opened);\n'
     '        }\n'
     '    }\n'
     '}\n'
     '\n'
     ,
     '// Sengoku Basara 3 Utage (S3HJ08), from the community\'s Gecko code lists (A9VG thread 2071373, ameblo\n'
     '// tales-of-bleach). Their addresses are a real Wii\'s; this runtime\'s MEM1 heap holds the same objects\n'
     '// 0x2000 higher (battle memory dumps), so each base is tried at +0x2000, then as listed, and used only\n'
     '// when what it holds makes sense.\n'
     '// - P1\'s battle status (pointer at 0x810468B0, P2\'s at +4): HP at +0x204 of max +0x208, the BASARA\n'
     '//   gauge at +0x220 of max +0x224 (func_8014A4F4 adds to it and clamps at the max).\n'
     '// - The save\'s game data: money at 0x811AA454; open generals 0x811AA668, extra costumes 0x811AA64C,\n'
     '//   Japan game destinations 0x811AA694 (bit masks); gallery movies 0x811AA830/834, music 0x811AA81C/820\n'
     '//   and the u16 at 0x811AA826, titles 0x811AA808/80C; the 30 generals\' levels at 0x811AB260, 0x60 apart.\n'
     'namespace {\n'
     'constexpr uint32_t kUtageShifts[] = {0x2000u, 0u};\n'
     'constexpr uint32_t kUtageStatusPtr = 0x810468B0u;\n'
     'constexpr uint32_t kUtageMoney = 0x811AA454u;\n'
     '\n'
     'bool InGuestHeap(uint32_t p) { return p >= 0x80000000u && p < 0x81800000u - 0x400u; }\n'
     '\n'
     'uint32_t UtageStatus() {\n'
     '    for (const uint32_t shift : kUtageShifts) {\n'
     '        uint32_t st = 0, hp = 0, hpMax = 0, gaugeMax = 0;\n'
     '        if (Memory::TryRead32(kUtageStatusPtr + shift, st) && InGuestHeap(st) && Memory::TryRead32(st + 0x204u, hp) &&\n'
     '            Memory::TryRead32(st + 0x208u, hpMax) && Memory::TryRead32(st + 0x224u, gaugeMax) && hpMax > 0 &&\n'
     '            hpMax <= 10000000u && hp <= hpMax && gaugeMax > 0 && gaugeMax <= 10000000u) {\n'
     '            return st;\n'
     '        }\n'
     '    }\n'
     '    return 0;\n'
     '}\n'
     '\n'
     '// The shift the save\'s game data sits at, or ~0 while no save is loaded (every general\'s level 1..200).\n'
     'uint32_t UtageGameDataShift() {\n'
     '    for (const uint32_t shift : kUtageShifts) {\n'
     '        bool ok = true;\n'
     '        for (uint32_t i = 0; i < 30u && ok; ++i) {\n'
     '            uint32_t level = 0;\n'
     '            ok = Memory::TryRead32(0x811AB260u + shift + i * 0x60u, level) && level >= 1u && level <= 200u;\n'
     '        }\n'
     '        uint32_t generals = 0;\n'
     '        if (ok && Memory::TryRead32(0x811AA668u + shift, generals) && generals != 0) return shift;\n'
     '    }\n'
     '    return ~0u;\n'
     '}\n'
     '\n'
     'void OrBits(uint32_t addr, uint32_t bits, uint32_t& opened) {\n'
     '    uint32_t value = 0;\n'
     '    if (Memory::TryRead32(addr, value) && (value | bits) != value && Memory::TryWrite32(addr, value | bits)) ++opened;\n'
     '}\n'
     '\n'
     'void LogOnce(bool& done, const char* what, uint32_t value) {\n'
     '    if (!done) {\n'
     '        done = true;\n'
     '        RT_LOGF(RT_TAG_OS, "cheats: %s (%u)\\n", what, value);\n'
     '    }\n'
     '}\n'
     '}  // namespace\n'
     '\n'
     '// Once a frame (Utage\'s fps manager hook, guest thread).\n'
     'void Apply() {\n'
     '    if (!Available()) {\n'
     '        return;\n'
     '    }\n'
     '    static uint32_t s_frame = 0;\n'
     '    static uint32_t s_shift = ~0u;\n'
     '    ++s_frame;\n'
     '    const int32_t money = g_money.load(std::memory_order_relaxed);\n'
     '    const bool unlockAll = g_unlockAll.load(std::memory_order_relaxed);\n'
     '    // The save\'s game data: looked for twice a second (a save loaded later puts it in place).\n'
     '    if ((money != kMoneyOff || unlockAll || g_oncePending.load(std::memory_order_relaxed)) && s_frame % 30u == 1u) {\n'
     '        s_shift = UtageGameDataShift();\n'
     '    }\n'
     '    if (s_shift != ~0u) {\n'
     '        const uint32_t amount = g_amount.load(std::memory_order_relaxed);\n'
     '        const uint32_t moneyAddr = kUtageMoney + s_shift;\n'
     '        static bool s_loggedMoney = false, s_loggedOnce = false;\n'
     '        uint32_t before = 0;\n'
     '        if (money == kMoneyInfinite) {\n'
     '            if (Memory::TryRead32(moneyAddr, before) && before != amount && Memory::TryWrite32(moneyAddr, amount)) {\n'
     '                LogOnce(s_loggedMoney, "infinite money holds the amount", amount);\n'
     '            }\n'
     '        } else if (g_oncePending.exchange(false)) {\n'
     '            if (Memory::TryWrite32(moneyAddr, amount)) LogOnce(s_loggedOnce, "money set once", amount);\n'
     '        }\n'
     '        if (unlockAll && s_frame % 60u == 1u) {\n'
     '            uint32_t opened = 0;\n'
     '            OrBits(0x811AA668u + s_shift, 0x3FFFFFFFu, opened);  // generals\n'
     '            OrBits(0x811AA64Cu + s_shift, 0x3FFFFFFFu, opened);  // extra costumes\n'
     '            OrBits(0x811AA694u + s_shift, 0x7FFFFFFFu, opened);  // Japan game destinations\n'
     '            OrBits(0x811AA830u + s_shift, 0xFFFFFFFFu, opened);  // gallery: movies\n'
     '            OrBits(0x811AA834u + s_shift, 0x1FFFFFFFu, opened);\n'
     '            OrBits(0x811AA81Cu + s_shift, 0xFFFFFFFFu, opened);  // music\n'
     '            OrBits(0x811AA820u + s_shift, 0xFFFFFFFFu, opened);\n'
     '            OrBits(0x811AA824u + s_shift, 0x0000FFFFu, opened);  // the u16 at 0x811AA826\n'
     '            OrBits(0x811AA808u + s_shift, 0xFFFFFFFFu, opened);  // titles\n'
     '            OrBits(0x811AA80Cu + s_shift, 0x03FFFFFFu, opened);\n'
     '            static int s_logged = 0;\n'
     '            if (opened != 0 && s_logged < 4) {\n'
     '                ++s_logged;\n'
     '                RT_LOGF(RT_TAG_OS, "cheats: unlock all opened %u masks\\n", opened);\n'
     '            }\n'
     '        }\n'
     '    }\n'
     '    const bool hp = g_infiniteHp.load(std::memory_order_relaxed);\n'
     '    const bool basara = g_infiniteBasara.load(std::memory_order_relaxed);\n'
     '    if (!hp && !basara) {\n'
     '        return;\n'
     '    }\n'
     '    const uint32_t st = UtageStatus();\n'
     '    if (st == 0) {\n'
     '        return;\n'
     '    }\n'
     '    if (hp) {\n'
     '        static bool s_logged = false;\n'
     '        uint32_t now = 0, max = 0;\n'
     '        if (Memory::TryRead32(st + 0x204u, now) && Memory::TryRead32(st + 0x208u, max) && now < max &&\n'
     '            Memory::TryWrite32(st + 0x204u, max)) {\n'
     '            LogOnce(s_logged, "infinite HP refilled", max - now);\n'
     '        }\n'
     '    }\n'
     '    if (basara) {\n'
     '        // Full as soon as it grows, as the Gecko code makes the game\'s own add do: using an art still\n'
     '        // empties it, so arts run their course.\n'
     '        static uint32_t s_status = 0, s_last = 0;\n'
     '        static bool s_logged = false;\n'
     '        uint32_t gauge = 0, max = 0;\n'
     '        if (Memory::TryRead32(st + 0x220u, gauge) && Memory::TryRead32(st + 0x224u, max)) {\n'
     '            if (st == s_status && gauge > s_last && gauge < max && Memory::TryWrite32(st + 0x220u, max)) {\n'
     '                LogOnce(s_logged, "infinite BASARA filled the gauge", max);\n'
     '                gauge = max;\n'
     '            }\n'
     '            s_status = st;\n'
     '            s_last = gauge;\n'
     '        }\n'
     '    }\n'
     '}\n'
    ),
    ('src/hle/basara_frameskip.cpp',
     '    UtageRefreshViews();\n'
     '    UtageLockOnUpdate();\n'
     ,
     '    UtageRefreshViews();\n'
     '    UtageLockOnUpdate();\n'
     '    Cheats::Apply();  // Settings > Cheats\n'
    ),
    # Two players on one phone (1.0.0): touch = player 1, the first gamepad = player 2.
    ('include/virtual_remote.h',
     'void SetGamepadMap(const char* map);\n'
     ,
     'void SetGamepadMap(const char* map);\n'
     '\n'
     '// Two players on one phone (Settings > Controls > Two Players (Touch + Gamepad)): the touch controls\n'
     '// play player 1 alone and the first gamepad plays player 2. Off: a gamepad plays player 1 with them.\n'
     'void SetTouchPlusPad(bool on);\n'
     '// The PAD port whose gamepad plays `chan`, or -1 when only touch does.\n'
     'int PadPortFor(uint32_t chan);\n'
    ),
    ('src/virtual_remote.cpp',
     'namespace VirtualRemote {\n'
     'namespace {\n'
     ,
     'namespace VirtualRemote {\n'
     'namespace {\n'
     '// Two Players (Touch + Gamepad): touch plays player 1 alone, the first gamepad (port 0) player 2.\n'
     'std::atomic<bool> g_touchPlusPad{[] {\n'
     '    const char* env = std::getenv("BASARA_TOUCH_PLUS_PAD");\n'
     '    return env != nullptr && env[0] == \'1\';\n'
     '}()};\n'
     '\n'
     '// The PAD port whose gamepad plays `chan`, or -1 for touch only.\n'
     'int PadPortForChannel(uint32_t chan) {\n'
     '    if (!g_touchPlusPad.load(std::memory_order_relaxed)) return static_cast<int>(chan);\n'
     '    if (chan == 0) return -1;\n'
     '    return chan == 1 ? 0 : static_cast<int>(chan);\n'
     '}\n'
    ),
    ('src/virtual_remote.cpp',
     'void AnnounceLocked(uint32_t chan, bool pad) {\n'
     ,
     'void AnnounceLocked(uint32_t chan, bool pad, uint32_t port) {\n'
    ),
    ('src/virtual_remote.cpp',
     '    if (pad) {\n'
     '        const s32 index = PADGetIndexForPort(chan);\n'
     ,
     '    if (pad) {\n'
     '        const s32 index = PADGetIndexForPort(port);\n'
    ),
    ('src/virtual_remote.cpp',
     '    return chan == 0 || g_pads[chan].err == PAD_ERR_NONE;\n'
     ,
     '    const int port = PadPortForChannel(chan);\n'
     '    return chan == 0 || (port >= 0 && g_pads[port].err == PAD_ERR_NONE);\n'
    ),
    ('src/virtual_remote.cpp',
     '    const bool pad = g_pads[chan].err == PAD_ERR_NONE;\n'
     '    if (chan != 0 && !pad) {\n'
     '        return false;\n'
     '    }\n'
     '    AnnounceLocked(chan, pad);\n'
     ,
     '    const int port = PadPortForChannel(chan);\n'
     '    const bool pad = port >= 0 && g_pads[port].err == PAD_ERR_NONE;\n'
     '    if (chan != 0 && !pad) {\n'
     '        return false;\n'
     '    }\n'
     '    AnnounceLocked(chan, pad, static_cast<uint32_t>(std::max(port, 0)));\n'
    ),
    ('src/virtual_remote.cpp',
     '        intent = PadIntent(chan, g_pads[chan]);\n'
     ,
     '        intent = PadIntent(static_cast<uint32_t>(port), g_pads[port]);\n'
    ),
    ('src/virtual_remote.cpp',
     '} // namespace VirtualRemote\n'
     ,
     'void SetTouchPlusPad(bool on) {\n'
     '    if (g_touchPlusPad.exchange(on) != on) {\n'
     '        std::lock_guard<std::mutex> lock(g_mutex);\n'
     '        g_announced[0] = g_announced[1] = false;  // say again who plays what\n'
     '        RT_LOGF(RT_TAG_RUNTIME, "two players: %s\\n", on ? "touch plays player 1, the first gamepad player 2" : "off");\n'
     '    }\n'
     '}\n'
     '\n'
     'int PadPortFor(uint32_t chan) { return chan < PAD_MAX_CONTROLLERS ? PadPortForChannel(chan) : -1; }\n'
     '\n'
     '} // namespace VirtualRemote\n'
    ),
    ('src/android/android_bridge.cpp',
     '// GameActivity.nativeSetRumble:',
     '// GameActivity.nativeSetTouchPlusPad: Settings > Controls > Two Players (Touch + Gamepad).\n'
     'JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeSetTouchPlusPad(JNIEnv*, jclass, jboolean on)\n'
     '{\n'
     '    VirtualRemote::SetTouchPlusPad(on == JNI_TRUE);\n'
     '}\n\n'
     '// GameActivity.nativeSetRumble:'),
    # Riivolution <id disc= version=> from the game's disc header (1.0.0): the Indonesian patch's XML
    # names disc 0 version 0 and was skipped with both unknown.
    ('src/hle/storage/dvd.cpp',
     'static const fs::path& GetDvdRoot() {\n'
     ,
     'static const fs::path& GetDvdRoot();\n'
     '\n'
     '// The disc header\'s disc number and revision (sys/boot.bin bytes 6 and 7, from the image or the\n'
     '// unpacked folder) for Riivolution\'s <id disc= version=> (riivolution.cpp). Low memory\n'
     '// 0x80000006 is no help: DVDInit below writes 1 there.\n'
     'bool DvdHeaderDiscAndRevision(uint8_t& discNumber, uint8_t& revision) {\n'
     '    uint8_t header[8] = {};\n'
     '    bool read = false;\n'
     '    if (g_discImage) {\n'
     '        for (const disc::DiscFile& file : g_discImage->Files()) {\n'
     '            if (file.path == "sys/boot.bin" && file.size >= sizeof(header)) {\n'
     '                read = g_discImage->Read(file.offset, header, sizeof(header));\n'
     '                break;\n'
     '            }\n'
     '        }\n'
     '    } else {\n'
     '        std::ifstream boot(GetDvdRoot() / "sys" / "boot.bin", std::ios::binary);\n'
     '        read = static_cast<bool>(boot.read(reinterpret_cast<char*>(header), sizeof(header)));\n'
     '    }\n'
     '    if (!read) return false;\n'
     '    discNumber = header[6];\n'
     '    revision = header[7];\n'
     '    return true;\n'
     '}\n'
     '\n'
     'static const fs::path& GetDvdRoot() {\n'
    ),
    ('src/hle/storage/riivolution.cpp',
     'namespace fs = std::filesystem;\n'
     ,
     'namespace fs = std::filesystem;\n'
     '\n'
     'bool DvdHeaderDiscAndRevision(uint8_t& discNumber, uint8_t& revision);  // dvd.cpp, global\n'
    ),
    ('src/hle/storage/riivolution.cpp',
     '        if (!disc->IsValidForGame(gameId, std::nullopt, std::nullopt)) {\n'
     ,
     '        // The disc number and revision from the game\'s own header, as Dolphin passes them: an XML\n'
     '        // naming them (<id disc="0" version="0"/>) was skipped with both unknown.\n'
     '        uint8_t headerDisc = 0, headerRevision = 0;\n'
     '        const bool headerKnown = DvdHeaderDiscAndRevision(headerDisc, headerRevision);\n'
     '        if (!disc->IsValidForGame(gameId,\n'
     '                                  headerKnown ? std::optional<uint16_t>(headerRevision) : std::nullopt,\n'
     '                                  headerKnown ? std::optional<uint8_t>(headerDisc) : std::nullopt)) {\n'
    ),
    # The 10 s summary and the utage speed line leave out time paused in the background (1.0.0):
    # a 70 s pause read as 7 fps and 0.12x.
    ('src/hle/vi.cpp',
     '            const double frame = ms(now - s_lastEnd);\n'
     ,
     '            // Time paused in the background (HostSuspend) is not the game\'s: left out of the frame it\n'
     '            // fell in and of the summary below.\n'
     '            static uint64_t s_framePausedBase = HostSuspend::PausedNanoseconds();\n'
     '            const uint64_t pausedTotal = HostSuspend::PausedNanoseconds();\n'
     '            const double framePausedMs = (pausedTotal - s_framePausedBase) / 1e6;\n'
     '            s_framePausedBase = pausedTotal;\n'
     '            const double frame = std::max(0.0, ms(now - s_lastEnd) - framePausedMs);\n'
    ),
    ('src/hle/vi.cpp',
     '                static uint64_t s_sumSkipBase = 0, s_sumStepBase = 0;\n'
     '                if (s_sumStart == Clock::time_point{}) {\n'
     '                    s_sumStart = now;\n'
     ,
     '                static uint64_t s_sumSkipBase = 0, s_sumStepBase = 0, s_sumPausedBase = 0;\n'
     '                if (s_sumStart == Clock::time_point{}) {\n'
     '                    s_sumStart = now;\n'
     '                    s_sumPausedBase = pausedTotal;\n'
    ),
    ('src/hle/vi.cpp',
     '                const double span = std::chrono::duration<double>(now - s_sumStart).count();\n'
     '                if (span >= 10.0) {\n'
     ,
     '                const double pausedSpan = (pausedTotal - s_sumPausedBase) / 1e9;\n'
     '                const double span = std::chrono::duration<double>(now - s_sumStart).count() - pausedSpan;\n'
     '                if (span >= 10.0) {\n'
     '                    char paused[48] = "";\n'
     '                    if (pausedSpan >= 0.5) std::snprintf(paused, sizeof(paused), " (%.0f s paused left out)", pausedSpan);\n'
    ),
    ('src/hle/vi.cpp',
     '                            "thread cpu %.1f ms, %u frames over 20 ms\\n",\n'
     '                            span, s_sumFrames / span, (steps - s_sumStepBase) / span,\n'
     '                            static_cast<unsigned long long>(skipped - s_sumSkipBase), s_sumMs / s_sumFrames,\n'
     '                            s_sumCpu / s_sumFrames, s_sumSlow);\n'
     '                    s_sumStart = now;\n'
     ,
     '                            "thread cpu %.1f ms, %u frames over 20 ms%s\\n",\n'
     '                            span, s_sumFrames / span, (steps - s_sumStepBase) / span,\n'
     '                            static_cast<unsigned long long>(skipped - s_sumSkipBase), s_sumMs / s_sumFrames,\n'
     '                            s_sumCpu / s_sumFrames, s_sumSlow, paused);\n'
     '                    s_sumStart = now;\n'
     '                    s_sumPausedBase = pausedTotal;\n'
    ),
    ('src/hle/basara_frameskip.cpp',
     '#include "cheats.h"\n'
     ,
     '#include "cheats.h"\n'
     '#include "host_suspend.h"\n'
    ),
    ('src/hle/basara_frameskip.cpp',
     'Clock::time_point g_utageStatsStart{};\n'
     ,
     'Clock::time_point g_utageStatsStart{};\n'
     'uint64_t g_utageStatsPaused = 0;  // HostSuspend::PausedNanoseconds() at g_utageStatsStart\n'
    ),
    ('src/hle/basara_frameskip.cpp',
     '    if (g_utageStatsStart == Clock::time_point{}) {\n'
     '        g_utageStatsStart = now;\n'
     '        return;\n'
     ,
     '    if (g_utageStatsStart == Clock::time_point{}) {\n'
     '        g_utageStatsStart = now;\n'
     '        g_utageStatsPaused = HostSuspend::PausedNanoseconds();\n'
     '        return;\n'
    ),
    ('src/hle/basara_frameskip.cpp',
     '    const double seconds = std::chrono::duration<double>(now - g_utageStatsStart).count();\n'
     ,
     '    // Time paused in the background is left out: it is neither game time nor real playing time.\n'
     '    const double seconds = std::chrono::duration<double>(now - g_utageStatsStart).count()\n'
     '            - (HostSuspend::PausedNanoseconds() - g_utageStatsPaused) / 1e9;\n'
    ),
    ('src/hle/basara_frameskip.cpp',
     '    g_utageFrames = 0;\n'
     '    g_utageStatsStart = now;\n'
     ,
     '    g_utageFrames = 0;\n'
     '    g_utageStatsStart = now;\n'
     '    g_utageStatsPaused = HostSuspend::PausedNanoseconds();\n'
    ),
    # Widescreen: Basara's SCGetAspectRatio hook (an NSMBW address) found no Utage function, so the game
    # read IPL.AR from the emulated SYSCONF (none: 4:3) and the app stretched its 4:3 picture to 16:9.
    # Utage's SCGetAspectRatio (scapi, before SCGetDisplayOffsetH 0x805C8BB0): SCFindU8Item(item 1),
    # 1 for 16:9; the game reads it once at boot (0x806DEB6C) into its system state.
    ('src/hle/sc.cpp',
     'extern "C" uint32_t SCGetAspectRatio_HLE()\n'
     '{\n'
     '    return DisplaySettings::GameWidescreen() ? 1u : 0u;\n'
     '}\n',
     'extern "C" uint32_t SCGetAspectRatio_HLE()\n'
     '{\n'
     '    return DisplaySettings::GameWidescreen() ? 1u : 0u;\n'
     '}\n'
     '\n'
     'PPC_NATIVE_OVERRIDE(805C8B50, SCGetAspectRatio_HLE, uint32_t, (), ());\n'
    ),
    # A patch did nothing in Read mode: Riivolution checks the XML's <id disc= version=> at boot, from
    # the NAND's save redirect, before anything opened the disc. The header then came from
    # "<image>/sys/boot.bin", which is no file, and an XML naming disc and version was skipped.
    ('src/hle/storage/dvd.cpp',
     'bool DvdHeaderDiscAndRevision(uint8_t& discNumber, uint8_t& revision) {\n'
     '    uint8_t header[8] = {};\n'
     '    bool read = false;\n'
     '    if (g_discImage) {\n',
     'bool DvdHeaderDiscAndRevision(uint8_t& discNumber, uint8_t& revision) {\n'
     '    uint8_t header[8] = {};\n'
     '    bool read = false;\n'
     '    GetDvdRoot();  // opens the image in Read mode: Riivolution can ask before anything else did\n'
     '    if (g_discImage) {\n'
    ),
    # The in-app recorder (aurora/lib/recorder.cpp) hears what the output plays, before the volume.
    ('src/audio_backend.cpp',
     '#include <SDL3/SDL_timer.h>\n',
     '#include <SDL3/SDL_timer.h>\n'
     '\n'
     'extern "C" void aurora_recorder_audio(const int16_t* frames, uint32_t count, uint32_t sampleRate);\n'
    ),
    ('src/audio_backend.cpp',
     '    self->PullStretched(self->m_pullBuffer.data(), frames);\n',
     '    self->PullStretched(self->m_pullBuffer.data(), frames);\n'
     '    aurora_recorder_audio(self->m_pullBuffer.data(), static_cast<uint32_t>(frames), self->m_sampleRate);\n'
    ),
    ('src/audio_backend.cpp',
     '    self->PullStretched(out, static_cast<size_t>(numFrames));\n',
     '    self->PullStretched(out, static_cast<size_t>(numFrames));\n'
     '    aurora_recorder_audio(out, static_cast<uint32_t>(numFrames), self->m_sampleRate);\n'
    ),
    # Audio (OPPO A54, 1.0.5): a slow phone delivers the game's audio in lumps 70-250 ms apart; the
    # stretcher read each gap as the game slowing down and the next lump as a catch-up, and warbled
    # (tempo 0.8-1.24) through 40% of full-rate seconds, with 20 ms silences in movies. The rate is
    # now taken over two seconds and the stretch decisions over the averaged backlog (checked in a
    # simulation with the A54's own frame timings: no change on 60 fps phones).
    ('src/audio_stretcher.cpp',
     "constexpr float kTempoSmoothing = 0.2f;\n// The game's audio rate (input per real time), averaged over about 400 ms of bursts.\nconstexpr float kRateSmoothing = 0.05f;\nconstexpr float kBurstDecay = 0.995f;\nconstexpr float kTempoDeadBand = 0.12f;\n",
     "constexpr float kTempoSmoothing = 0.2f;\n// The game's audio rate (input per real time) is measured over the last two seconds: a slow phone\n// (OPPO A54) delivers in lumps up to 250 ms apart, which swung a 400 ms average past the dead band at\n// full speed, and the tempo went 0.8-1.24 in 40% of its full-rate seconds (heard as a warble in movies).\nconstexpr int64_t kRateWindowMs = 2000;\n// The backlog the decisions read, averaged over about 200 ms: between two lumps it drains by a whole\n// lump, and acting on that swing stretched audio that was arriving at full rate.\nconstexpr float kBacklogSmoothing = 0.1f;\n// The largest lump lately is held for about 15 s: on a slow phone the long ones come every several\n// seconds, and a cushion that shrank in between ran dry at the next (OPPO A54 movies).\nconstexpr float kBurstDecay = 0.999f;\nconstexpr float kPullDecay = 0.995f;\nconstexpr float kTempoDeadBand = 0.12f;\n"),
    ('src/audio_stretcher.cpp',
     '    m_inputRate = 1.0f;\n    m_pushedFrames = 0;\n',
     '    m_inputRate = 1.0f;\n    m_rateHops.assign(static_cast<size_t>(std::max<int64_t>(1, kRateWindowMs * sampleRate / 1000 / m_hop)), m_hop);\n    m_rateAt = 0;\n    m_rateSum = m_hop * static_cast<int64_t>(m_rateHops.size());  // full rate until measured\n    m_avgBacklog = 0.0f;\n    m_pushedFrames = 0;\n'),
    ('src/audio_stretcher.cpp',
     '    m_stats.minBacklogMs = m_stats.minBacklogMs < 0.0f ? backlogMs : std::min(m_stats.minBacklogMs, backlogMs);\n\n    m_inputRate += (static_cast<float>(m_pushedFrames) / static_cast<float>(m_hop) - m_inputRate) * kRateSmoothing;\n    // The largest burst lately (decays over a few seconds): at 30 fps a G99 delivers full-rate audio\n    // in lumps big enough to drain a 40 ms cushion between them.\n',
     '    m_stats.minBacklogMs = m_stats.minBacklogMs < 0.0f ? backlogMs : std::min(m_stats.minBacklogMs, backlogMs);\n    m_avgBacklog = resync ? static_cast<float>(backlog)\n                          : m_avgBacklog + (static_cast<float>(backlog) - m_avgBacklog) * kBacklogSmoothing;\n\n    m_rateSum += m_pushedFrames - m_rateHops[m_rateAt];\n    m_rateHops[m_rateAt] = m_pushedFrames;\n    m_rateAt = (m_rateAt + 1) % m_rateHops.size();\n    m_inputRate = static_cast<float>(m_rateSum) / static_cast<float>(m_hop * static_cast<int64_t>(m_rateHops.size()));\n    // The largest burst lately (held about 15 s, kBurstDecay): at 30 fps a G99 delivers full-rate audio\n    // in lumps big enough to drain a 40 ms cushion between them.\n'),
    ('src/audio_stretcher.cpp',
     '        }\n        const int64_t c = static_cast<int64_t>(m_nominal);\n',
     '        }\n        // The game is back (after a load, say): taken at full rate, and the average starts from here.\n        std::fill(m_rateHops.begin(), m_rateHops.end(), m_hop);\n        m_rateSum = m_hop * static_cast<int64_t>(m_rateHops.size());\n        m_avgBacklog = static_cast<float>(backlog);\n        const int64_t c = static_cast<int64_t>(m_nominal);\n'),
    ('src/audio_stretcher.cpp',
     '    const float fill = std::clamp(rawFill, 0.5f, 2.0f);\n    // At full speed the bursts alone swing the fill by half a cushion or more (a movie on a G81 decodes\n',
     '    const float fill = std::clamp(rawFill, 0.5f, 2.0f);\n    // Whether to stretch at all is judged on the averaged backlog: between two lumps it drains by a\n    // whole lump, and acting on that swing stretched audio that was arriving at full rate.\n    const float avgFill = (m_avgBacklog - static_cast<float>(m_need)) / static_cast<float>(cushion);\n    // At full speed the bursts alone swing the fill by half a cushion or more (a movie on a G81 decodes\n'),
    ('src/audio_stretcher.cpp',
     '    // A backlog past 1.4 cushions (left over from a load) is drained back to about one, instead of\n    // sitting there with the voice late behind the picture.\n    if (rawFill >= 1.4f) {\n        m_draining = true;\n    } else if (rawFill <= 1.05f) {\n        m_draining = false;\n    }\n    const bool fullSpeed = std::fabs(m_inputRate - 1.0f) < kTempoDeadBand && rawFill > 0.3f && !m_draining;\n    const float raw = fullSpeed ? 1.0f : std::clamp(m_inputRate * fill, kMinTempo, kMaxTempo);\n',
     "    // A backlog past 1.4 cushions (left over from a load) is drained back to about one, instead of\n    // sitting there with the voice late behind the picture. The backlog dips half a lump below its\n    // average before the next lump: lumps longer than two segments (a slow phone's, 70-250 ms on an\n    // OPPO A54) raise its average by their excess, which is no backlog to drain.\n    const float halfBurst = 0.5f * m_burstPeak / static_cast<float>(cushion);\n    const float excess = 0.5f * std::max(0.0f, m_burstPeak - 2.0f * static_cast<float>(m_hop)) / static_cast<float>(cushion);\n    if (avgFill >= 1.4f + excess) {\n        m_draining = true;\n    } else if (avgFill <= 1.05f + excess) {\n        m_draining = false;\n    }\n    // Tempo 1 only while that dip still clears the segment's need.\n    const bool fullSpeed = std::fabs(m_inputRate - 1.0f) < kTempoDeadBand && avgFill > std::max(0.3f, halfBurst + 0.15f) &&\n                           !m_draining;\n    const float raw = fullSpeed ? 1.0f : std::clamp(m_inputRate * fill, kMinTempo, kMaxTempo);\n"),
    ('src/audio_stretcher.cpp',
     '    // dry inside it and restarts from silence every few pulls: crackle. Size the cushion to it.\n    m_pullPeak = std::max(static_cast<float>(frameCount), m_pullPeak * kBurstDecay);\n    while ((m_out.size() - m_outPos) / 2 < frameCount) {\n',
     '    // dry inside it and restarts from silence every few pulls: crackle. Size the cushion to it.\n    m_pullPeak = std::max(static_cast<float>(frameCount), m_pullPeak * kPullDecay);\n    while ((m_out.size() - m_outPos) / 2 < frameCount) {\n'),
    ('include/audio_stretcher.h',
     '    float m_tempo = 1.0f;\n    float m_inputRate = 1.0f;  // input frames per output frame\n    int64_t m_pushedFrames = 0;  // since the last segment\n',
     "    float m_tempo = 1.0f;\n    float m_inputRate = 1.0f;  // input frames per output frame, over the last two seconds\n    std::vector<int64_t> m_rateHops;  // input frames of each of the last segments (two seconds' worth)\n    size_t m_rateAt = 0;\n    int64_t m_rateSum = 0;\n    float m_avgBacklog = 0.0f;   // input frames past the analysis position, averaged over the bursts\n    int64_t m_pushedFrames = 0;  // since the last segment\n"),
    # Movie audio under the 30 FPS Lock (1.0.5): the real-time AI DMA tick timed every block of a tick
    # by the first one's length; Mobiclip queues blocks of varying length, so a tick that took
    # several (the 30 FPS Lock's longer frames) pushed 1.5-1.85x real time. Each block by its own.
    ('src/hle/audio/audio.cpp',
     '    const double bytesPerSecond = static_cast<double>(sampleRate) * kAudioChannels * kBytesPerSample;\n    const double blockDuration = static_cast<double>(length) / bytesPerSecond;\n    if (blockDuration <= 0.0) {\n        return;\n    }\n',
     '    // Each block is timed by its own length (below, after the callback queues the next one).\n    const auto durationOf = [](uint32_t bytes, uint32_t rate) {\n        return static_cast<double>(bytes) / (static_cast<double>(rate) * kAudioChannels * kBytesPerSample);\n    };\n    double blockDuration = durationOf(length, sampleRate);\n    if (blockDuration <= 0.0) {\n        return;\n    }\n'),
    ('src/hle/audio/audio.cpp',
     '            sampleRate = g_ai.sampleRate;\n            g_ai.bytesLeft = g_ai.length;\n        }\n\n        if (++blocksCompleted >= kMaxBlocksPerTick) {\n            break;\n        }\n',
     "            sampleRate = g_ai.sampleRate;\n            g_ai.bytesLeft = g_ai.length;\n        }\n        // The callback may have queued a block of another length: the movie player (Mobiclip) varies\n        // them, where AX keeps 3 ms. Timing it by the first block's length pushed more audio than time\n        // passed whenever a tick took several blocks, as under the 30 FPS Lock (movies came in at\n        // 1.5-1.85x real time and the stretcher played them at up to 2x: the stutter).\n        blockDuration = sampleRate != 0 ? durationOf(length, sampleRate) : 0.0;\n        if (blockDuration <= 0.0) {\n            break;\n        }\n\n        if (++blocksCompleted >= kMaxBlocksPerTick) {\n            break;\n        }\n"),
    ('src/hle/audio/audio.cpp',
     '        if (g_ai.length != 0) {\n            const double bytesRemaining = g_ai.length * (g_ai.accumulatorSeconds / blockDuration);\n',
     '        if (g_ai.length != 0 && blockDuration > 0.0) {\n            const double bytesRemaining = g_ai.length * (g_ai.accumulatorSeconds / blockDuration);\n'),
    # Battle CPU (1.0.6, simpleperf and logs on the Poco X6): the display-list scan cache is an open-addressed
    # table of 8-byte slots (unordered_map lookups behind a 2048-slot front cache were ~3% of the game thread
    # with thousands of lists a frame) and logs when it fills; packed vertex/XF array slots are guarded by GX
    # stream marks instead of a fenced closure per list (aurora gx_thread.cpp; the mark still hands the bytes
    # over). The game thread runs at nice -10 and its cores are logged (fastest/middle/slowest share), the
    # device line shows the Android game mode (GameActivity sets BASARA_GAME_MODE).
    ('src/hle/gx/gx_dl.cpp',
     'extern "C" bool AuroraGxThreadMarkReached(uint64_t ticket);\n\n',
     'extern "C" bool AuroraGxThreadMarkReached(uint64_t ticket);\nextern "C" uint64_t AuroraGxStreamMark();\nextern "C" bool AuroraGxStreamMarkReached(uint64_t mark);\nextern "C" void AuroraGxWaitStreamMark(uint64_t mark);\n\n'),
    ('src/hle/gx/gx_dl.cpp',
     'struct DlScanCacheRecord {\n    DlScanCacheEntry result{};\n',
     "struct DlScanCacheRecord {\n    uint64_t key = 0;  // the table's slots hold only its high half\n    DlScanCacheEntry result{};\n"),
    ('src/hle/gx/gx_dl.cpp',
     '\nstruct DlScanCacheState {\n    std::unordered_map<uint64_t, DlScanCacheRecord> entries{};\n    struct FrontSlot {\n        uint64_t key = 0;\n        DlScanCacheRecord* record = nullptr;\n    };\n    std::array<FrontSlot, 2048> front{};\n    size_t storedCommandBytes = 0;\n};\n\n',
     '\n// Open addressing (linear probing) over the keys. The unordered_map\'s bucket and node were two cache\n// misses a lookup, and its 2048-slot front cache missed in battles with thousands of lists a frame:\n// lookups were ~3% of the game thread (simpleperf, Poco X6). Twice the entry cap, so probes stay\n// short and always end at an empty slot. A slot is 8 bytes (128 KB in all, half an A78\'s L2): the\n// key\'s high half as a tag and the record\'s index plus one (0: empty); the record holds the full key.\n// The records are reserved up front and only cleared all at once, so the pointers a lookup hands out\n// stay put until the next clear.\nconstexpr unsigned kDlScanCacheSlotBits = 14;\nconstexpr size_t kDlScanCacheSlots = size_t{1} << kDlScanCacheSlotBits;\nstatic_assert(kDlScanCacheSlots >= 2 * kDlScanCacheMaxEntries, "keep the table at most half full");\n\nstruct DlScanCacheState {\n    struct Slot {\n        uint32_t tag = 0;\n        uint32_t index = 0;  // record index + 1, 0 when empty\n    };\n    std::vector<Slot> slots = std::vector<Slot>(kDlScanCacheSlots);\n    std::vector<DlScanCacheRecord> records = [] {\n        std::vector<DlScanCacheRecord> v;\n        v.reserve(kDlScanCacheMaxEntries);\n        return v;\n    }();\n    size_t storedCommandBytes = 0;\n    uint64_t clears = 0;\n};\n\n// Fibonacci hashing: the top bits of key * 2^64/phi, well spread even for keys that differ little.\nstatic size_t DlScanCacheSlot(uint64_t key) {\n    return static_cast<size_t>((key * 0x9E3779B97F4A7C15ull) >> (64 - kDlScanCacheSlotBits));\n}\n\n'),
    ('src/hle/gx/gx_dl.cpp',
     'static DlScanCacheRecord* DlScanCacheFind(DlScanCacheState& cache, uint64_t key) {\n    auto& slot = cache.front[(key ^ (key >> 21) ^ (key >> 42)) & (cache.front.size() - 1)];\n    if (slot.record != nullptr && slot.key == key) {\n        return slot.record;\n    }\n    const auto it = cache.entries.find(key);\n    if (it == cache.entries.end()) {\n        return nullptr;\n    }\n    slot.key = key;\n    slot.record = &it->second;\n    return slot.record;\n}\n',
     'static DlScanCacheRecord* DlScanCacheFind(DlScanCacheState& cache, uint64_t key) {\n    const auto tag = static_cast<uint32_t>(key >> 32);\n    for (size_t i = DlScanCacheSlot(key);; i = (i + 1) & (kDlScanCacheSlots - 1)) {\n        const auto& slot = cache.slots[i];\n        if (slot.index == 0) {\n            return nullptr;\n        }\n        if (slot.tag == tag) {\n            DlScanCacheRecord& record = cache.records[slot.index - 1];\n            if (record.key == key) {\n                return &record;\n            }\n        }\n    }\n}\n'),
    ('src/hle/gx/gx_dl.cpp',
     '    const uint64_t key = DlScanCacheKey(listAddr, nbytes, layoutHash);\n    auto old = s_cache.entries.find(key);\n    bool replacing = old != s_cache.entries.end();\n    size_t replacedBytes = replacing ? DlScanCacheRecordBytes(old->second) : 0;\n    const size_t incomingBytes = static_cast<size_t>(flattenedBytes) +\n                                 cpWrites.size() * sizeof(DlCpWrite);\n    if ((!replacing && s_cache.entries.size() >= kDlScanCacheMaxEntries) ||\n        s_cache.storedCommandBytes - replacedBytes + incomingBytes > kDlScanCacheMaxStoredBytes) {\n        s_cache.entries.clear();\n        s_cache.front.fill({});\n        s_cache.storedCommandBytes = 0;\n        replacing = false;\n',
     '    const uint64_t key = DlScanCacheKey(listAddr, nbytes, layoutHash);\n    DlScanCacheRecord* old = DlScanCacheFind(s_cache, key);\n    bool replacing = old != nullptr;\n    size_t replacedBytes = replacing ? DlScanCacheRecordBytes(*old) : 0;\n    const size_t incomingBytes = static_cast<size_t>(flattenedBytes) +\n                                 cpWrites.size() * sizeof(DlCpWrite);\n    if ((!replacing && s_cache.records.size() >= std::min(kDlScanCacheMaxEntries, s_cache.records.capacity())) ||\n        s_cache.storedCommandBytes - replacedBytes + incomingBytes > kDlScanCacheMaxStoredBytes) {\n        // Every list is scanned again after this, so how often it happens is worth seeing.\n        if (++s_cache.clears <= 3 || s_cache.clears % 50 == 0) {\n            RT_LOGF(RT_TAG_GX, "dl scan cache full (%zu lists, %zu KB): cleared, %llu times so far\\n",\n                    s_cache.records.size(), s_cache.storedCommandBytes / 1024,\n                    static_cast<unsigned long long>(s_cache.clears));\n        }\n        s_cache.records.clear();\n        std::fill(s_cache.slots.begin(), s_cache.slots.end(), DlScanCacheState::Slot{});\n        s_cache.storedCommandBytes = 0;\n        old = nullptr;\n        replacing = false;\n'),
    ('src/hle/gx/gx_dl.cpp',
     '    }\n    auto [it, inserted] = s_cache.entries.insert_or_assign(key, std::move(record));\n    (void)inserted;\n    s_cache.storedCommandBytes += DlScanCacheRecordBytes(it->second);\n    if (replacing) {\n',
     '    }\n    record.key = key;\n    DlScanCacheRecord* stored = old;\n    if (stored != nullptr) {\n        *stored = std::move(record);\n    } else {\n        stored = &s_cache.records.emplace_back(std::move(record));\n        size_t i = DlScanCacheSlot(key);\n        while (s_cache.slots[i].index != 0) {\n            i = (i + 1) & (kDlScanCacheSlots - 1);\n        }\n        s_cache.slots[i] = DlScanCacheState::Slot{static_cast<uint32_t>(key >> 32),\n                                                  static_cast<uint32_t>(s_cache.records.size())};\n    }\n    s_cache.storedCommandBytes += DlScanCacheRecordBytes(*stored);\n    if (replacing) {\n'),
    ('src/hle/gx/gx_dl.cpp',
     '    static const bool s_gxThread = AuroraGxThreadEnabled();\n    // Slots the previous call packed: its display list has been queued by now, so one fence\n    // after it covers them all.\n    static std::array<uint64_t*, GX_VA_MAX_ATTR> s_packedPending{};\n    static bool s_anyPackedPending = false;\n    if (s_anyPackedPending) {\n        const uint64_t fence = AuroraGxThreadMark();\n        for (auto& pending : s_packedPending) {\n',
     "    static const bool s_gxThread = AuroraGxThreadEnabled();\n    // Slots the previous call packed: its display list has been queued by now, so one stream mark\n    // after it covers them all (a position in the GX thread's queue, no fenced closure; taking it\n    // hands the list's bytes to the GX thread, which keeps it decoding alongside the game).\n    static std::array<uint64_t*, GX_VA_MAX_ATTR> s_packedPending{};\n    static bool s_anyPackedPending = false;\n    if (s_anyPackedPending) {\n        const uint64_t fence = AuroraGxStreamMark();\n        for (auto& pending : s_packedPending) {\n"),
    ('src/hle/gx/gx_dl.cpp',
     '        if (slot.fence != 0) {\n            if (!AuroraGxThreadMarkReached(slot.fence)) AuroraGxThreadWaitMark(slot.fence);\n            slot.fence = 0;\n',
     '        if (slot.fence != 0) {\n            if (!AuroraGxStreamMarkReached(slot.fence)) AuroraGxWaitStreamMark(slot.fence);\n            slot.fence = 0;\n'),
    ('src/hle/gx/gx_dl.cpp',
     '    if (s_anyXfPackedPending) {\n        const uint64_t fence = AuroraGxThreadMark();\n        for (auto& pending : s_xfPackedPending) {\n',
     '    if (s_anyXfPackedPending) {\n        const uint64_t fence = AuroraGxStreamMark();\n        for (auto& pending : s_xfPackedPending) {\n'),
    ('src/hle/gx/gx_dl.cpp',
     '            if (slot.fence != 0) {\n                if (!AuroraGxThreadMarkReached(slot.fence)) AuroraGxThreadWaitMark(slot.fence);\n                slot.fence = 0;\n',
     '            if (slot.fence != 0) {\n                if (!AuroraGxStreamMarkReached(slot.fence)) AuroraGxWaitStreamMark(slot.fence);\n                slot.fence = 0;\n'),
    ('src/main.cpp',
     '                                       << ", display " << (std::getenv("BASARA_DISPLAY_HZ") ? std::getenv("BASARA_DISPLAY_HZ") : "?")\n                                       << " Hz" << std::endl;\n                RT_LOG(RT_TAG_RUNTIME) << "settings: frameskip " << RuntimeConfigFile::Frameskip() << ", fsr "\n',
     '                                       << ", display " << (std::getenv("BASARA_DISPLAY_HZ") ? std::getenv("BASARA_DISPLAY_HZ") : "?")\n                                       << " Hz, game mode " << (std::getenv("BASARA_GAME_MODE") ? std::getenv("BASARA_GAME_MODE") : "?")\n                                       << std::endl;\n                RT_LOG(RT_TAG_RUNTIME) << "settings: frameskip " << RuntimeConfigFile::Frameskip() << ", fsr "\n'),
    ('src/cpu_boost.cpp',
     '#include <sched.h>\n#include <unistd.h>\n\n#include <atomic>\n',
     '#include <sched.h>\n#include <sys/resource.h>\n#include <unistd.h>\n\n#include <algorithm>\n#include <atomic>\n'),
    ('src/cpu_boost.cpp',
     '\n} // namespace\n',
     '\n// Which cores the game thread runs on: one sample a frame, logged every 600 frames as the share on\n// the fastest, middle and slowest clusters. Where the system refuses the pin and the hint session\n// (HyperOS) the scheduler alone places it, and a frame on a little core costs about twice as much.\nint g_coreClass[kMaxCpus];  // 2 fastest cluster, 1 middle, 0 slowest, -1 no such core\nuint32_t g_coreFrames[3] = {};\nuint32_t g_coreSamples = 0;\n\nvoid ClassifyCores() {\n    long long freq[kMaxCpus];\n    long long fastest = -1, slowest = -1;\n    for (int cpu = 0; cpu < kMaxCpus; ++cpu) {\n        freq[cpu] = MaxFreqKhz(cpu);\n        if (freq[cpu] > 0) {\n            fastest = std::max(fastest, freq[cpu]);\n            slowest = slowest < 0 ? freq[cpu] : std::min(slowest, freq[cpu]);\n        }\n    }\n    for (int cpu = 0; cpu < kMaxCpus; ++cpu) {\n        g_coreClass[cpu] = freq[cpu] <= 0 ? -1 : freq[cpu] == fastest ? 2 : freq[cpu] == slowest ? 0 : 1;\n    }\n}\n\nvoid SampleCore() {\n    const int cpu = sched_getcpu();\n    if (cpu >= 0 && cpu < kMaxCpus && g_coreClass[cpu] >= 0) {\n        ++g_coreFrames[g_coreClass[cpu]];\n    }\n    if (++g_coreSamples < 600) {\n        return;\n    }\n    const double n = static_cast<double>(g_coreFrames[0] + g_coreFrames[1] + g_coreFrames[2]);\n    if (n > 0) {\n        RT_LOGF(RT_TAG_RUNTIME, "cpu boost: game thread frames on fastest/middle/slowest cores %.0f/%.0f/%.0f%%\\n",\n                g_coreFrames[2] * 100.0 / n, g_coreFrames[1] * 100.0 / n, g_coreFrames[0] * 100.0 / n);\n    }\n    g_coreFrames[0] = g_coreFrames[1] = g_coreFrames[2] = 0;\n    g_coreSamples = 0;\n}\n\n} // namespace\n'),
    ('src/cpu_boost.cpp',
     '        Thermal::Start();\n        if (!Enabled()) {\n',
     '        Thermal::Start();\n        ClassifyCores();\n        // Above the app\'s other threads (nice -10, within what Android leaves an app): helper and\n        // background threads no longer preempt it inside a frame. Core and clock stay the system\'s.\n        if (setpriority(PRIO_PROCESS, static_cast<id_t>(gettid()), -10) == 0) {\n            RT_LOGF(RT_TAG_RUNTIME, "cpu boost: game thread priority -10\\n");\n        } else {\n            RT_LOGF(RT_TAG_RUNTIME, "cpu boost: game thread priority refused (%s)\\n", std::strerror(errno));\n        }\n        if (!Enabled()) {\n'),
    ('src/cpu_boost.cpp',
     '        g_report(g_session, static_cast<int64_t>(workNanos));\n    }\n}\n#else\n',
     '        g_report(g_session, static_cast<int64_t>(workNanos));\n    }\n    SampleCore();\n}\n#else\n'),
    # The overlay draws only inside an ImGui frame: after a frame the worker could not prepare (the
    # surface taken as the game went to the background), the first frame back crashed in
    # NetplayUi::Draw (1.0.5, Helio G96).
    ('src/settings_overlay.cpp', '#include <imgui.h>\n#include <SDL3/SDL_events.h>\n',
     '#include <imgui.h>\n#include <imgui_internal.h>\n#include <SDL3/SDL_events.h>\n'),
    ('src/settings_overlay.cpp',
     '    UpdateCursorAutoHide();\n    UpdateBootShaderState();\n    if (!StartupScreenVisible()) {\n',
     '    UpdateCursorAutoHide();\n    UpdateBootShaderState();\n    // No ImGui frame when the frame worker could not prepare one: the surface was taken while the\n    // game went to the background, and every ImGui window call below read a null window (1.0.5,\n    // Helio G96, SIGSEGV in NetplayUi::Draw on the first frame back). The next frame draws them.\n    if (const ImGuiContext* imgui = ImGui::GetCurrentContext(); imgui == nullptr || !imgui->WithinFrameScope) {\n        ApplyInputBlockState();\n        return;\n    }\n    if (!StartupScreenVisible()) {\n'),
    # Patched Mobiclip movies read 4 zero bytes past their end: Full Patch Indo v1.3's re-encoded story movies
    # lack the zero-size frame that ends the stream, and the game waited for it (black screen after cutscenes).
    ('src/hle/storage/dvd.cpp',
     '    bool isDirectory = false;\n};\n',
     "    bool isDirectory = false;\n    uint32_t zeroTail = 0;  // the last bytes of `size` are zeros past the host file's end\n};\n"),
    ('src/hle/storage/dvd.cpp',
     '    g_dvdReads.fetch_add(1, std::memory_order_relaxed);\n    return ok;\n}\n',
     "    g_dvdReads.fetch_add(1, std::memory_order_relaxed);\n    return ok;\n}\n\n// An entry's bytes: its host file, then entry.zeroTail zero bytes past the file's end.\nstatic bool ReadEntryBytes(const DVDFileEntry& entry, uint64_t offset, uint32_t length,\n                           std::vector<uint8_t>& destination, DvdReadContract::HostReadFailure& failure) {\n    if (entry.zeroTail == 0) {\n        return ReadHostFile(entry.hostPath, offset, length, destination, failure);\n    }\n    const uint64_t hostSize = entry.size - entry.zeroTail;\n    const uint32_t fromHost =\n        offset >= hostSize ? 0u : static_cast<uint32_t>(std::min<uint64_t>(length, hostSize - offset));\n    destination.clear();\n    if (fromHost != 0 && !ReadHostFile(entry.hostPath, offset, fromHost, destination, failure)) {\n        return false;\n    }\n    destination.resize(length, 0);\n    failure = DvdReadContract::HostReadFailure::None;\n    return true;\n}\n"),
    ('src/hle/storage/dvd.cpp',
     'static void RegisterFileEntry(std::string dvdPath, const fs::path& hostPath, uint32_t size) {\n    dvdPath = DvdFstContract::CanonicalizePath(dvdPath);\n\n    DVDFileEntry fileEntry;\n    fileEntry.hostPath = hostPath;\n    fileEntry.dvdPath = dvdPath;\n    fileEntry.size = size;\n',
     '// A Mobiclip movie (MOC5, nativeWii/movie/*.mo) ends with a frame header of size 0. The re-encoded\n// story movies of Full Patch Indo v1.3 stop right after their last frame instead, so the game\'s\n// player waited for one more frame forever: a black screen after every subtitled cutscene that was\n// left to finish (skipping it worked). Every movie a patch replaces reads 4 zero bytes past its end;\n// one that has its marker stops there and never reads them.\nstatic uint32_t g_moviesGivenEndMarker = 0;\n\nstatic bool IsMobiclipMovie(const std::string& dvdPath, const fs::path& hostPath) {\n    if (dvdPath.size() < 3) {\n        return false;\n    }\n    std::string ext = dvdPath.substr(dvdPath.size() - 3);\n    RuntimeHle::LowerInPlace(ext);\n    if (ext != ".mo") {\n        return false;\n    }\n    std::vector<uint8_t> magic;\n    DvdReadContract::HostReadFailure failure;\n    return ReadHostFile(hostPath, 0, 4, magic, failure) && magic.size() == 4 &&\n           std::memcmp(magic.data(), "MOC5", 4) == 0;\n}\n\nstatic void RegisterFileEntry(std::string dvdPath, const fs::path& hostPath, uint32_t size) {\n    dvdPath = DvdFstContract::CanonicalizePath(dvdPath);\n\n    DVDFileEntry fileEntry;\n    fileEntry.hostPath = hostPath;\n    fileEntry.dvdPath = dvdPath;\n    fileEntry.size = size;\n    if (!FindImageFile(hostPath) && IsMobiclipMovie(dvdPath, hostPath)) {\n        fileEntry.zeroTail = 4;\n        fileEntry.size += 4;\n        ++g_moviesGivenEndMarker;\n    }\n'),
    ('src/hle/storage/dvd.cpp',
     'ReadHostFile(entry.hostPath, uOffset, uLength, tempBuf, failure)',
     'ReadEntryBytes(entry, uOffset, uLength, tempBuf, failure)'),
    ('src/hle/storage/dvd.cpp',
     'ReadHostFile(readInfo.entry->hostPath,',
     'ReadEntryBytes(*readInfo.entry,'),
    ('src/hle/storage/dvd.cpp',
     '              << overlays.size() << " root(s)" << std::endl;\n',
     '              << overlays.size() << " root(s)" << std::endl;\n    if (g_moviesGivenEndMarker != 0) {\n        RT_LOG(RT_TAG_DVD) << "movies: " << g_moviesGivenEndMarker\n                  << " movie(s) read with an end-of-stream marker after them" << std::endl;\n    }\n'),
    # The FST rebuild (DvdFstContract) keeps each movie's zeroTail: its size already counted the 4 bytes.
    ('src/hle/storage/dvd.cpp',
     '    registrations.reserve(g_fileEntries.size());\n    for (const DVDFileEntry& entry : g_fileEntries) {\n        registrations.push_back({entry.hostPath, entry.dvdPath, entry.size, entry.discOffsetWords});\n    }\n',
     "    registrations.reserve(g_fileEntries.size());\n    // The contract's entries carry no zeroTail: keep each movie's end-of-stream bytes across the rebuild\n    // (their size already counts them, so a read reached past the host file and failed).\n    std::map<std::string, uint32_t> zeroTails;\n    for (const DVDFileEntry& entry : g_fileEntries) {\n        registrations.push_back({entry.hostPath, entry.dvdPath, entry.size, entry.discOffsetWords});\n        if (entry.zeroTail != 0) {\n            zeroTails[entry.hostPath.string()] = entry.zeroTail;\n        }\n    }\n"),
    ('src/hle/storage/dvd.cpp',
     '                                  entry.discOffsetWords, entry.isDirectory});\n    }\n',
     '                                  entry.discOffsetWords, entry.isDirectory});\n        if (!zeroTails.empty() && !entry.isDirectory) {\n            if (const auto tail = zeroTails.find(entry.hostPath.string()); tail != zeroTails.end()) {\n                indexedEntries.back().zeroTail = tail->second;\n            }\n        }\n    }\n'),
    # Battle clock (Poco X6, HyperOS: big cores ~1190 MHz in battles while scaling_max_freq reads 2400): A/B
    # switches read once from env.txt, BASARA_GAME_NICE (the game thread's nice, -10 by default, off/none sets
    # nothing) and BASARA_CPU_PIN=0 (hint session kept, no core placement; BASARA_GX_NICE is in aurora's
    # gx_thread.cpp), and the fps log's system line ends with each cluster's scaling_max_freq, the game
    # thread's nice and its uclamp request (sched_getattr).
    ('src/cpu_boost.cpp',
     'bool Enabled() {\n    const char* value = std::getenv("BASARA_CPU_BOOST");\n    return value == nullptr || std::strcmp(value, "0") != 0;\n}\n',
     'bool Enabled() {\n    const char* value = std::getenv("BASARA_CPU_BOOST");\n    return value == nullptr || std::strcmp(value, "0") != 0;\n}\n\n// A/B switches for the battle clock, read once (env.txt): on a Poco X6 (HyperOS) the big cores run\n// about 1190 MHz in battles while scaling_max_freq reads 2400, and the pin and the priority are\n// suspects next to thermal limits, a vendor policy and the governor seeing the game thread sleep in\n// its frame pacing. BASARA_CPU_PIN=0 keeps the hint session but places no thread (the game thread\n// and its helpers stay where the scheduler puts them); BASARA_CPU_BOOST=0 turns off both.\nbool PinEnabled() {\n    static const bool s_enabled = [] {\n        const char* value = std::getenv("BASARA_CPU_PIN");\n        return value == nullptr || std::strcmp(value, "0") != 0;\n    }();\n    return s_enabled;\n}\n\n// BASARA_GAME_NICE: the game thread\'s nice, -10 by default or when the value is not a number, kept\n// within -20..19 as the kernel would so the log shows what was set; "off" or "none" sets nothing and\n// returns false. Independent of BASARA_CPU_BOOST, which never covered the priority.\nbool GameNice(int* priority) {\n    *priority = -10;\n    const char* value = std::getenv("BASARA_GAME_NICE");\n    if (value == nullptr || value[0] == \'\\0\') {\n        return true;\n    }\n    if (std::strcmp(value, "off") == 0 || std::strcmp(value, "none") == 0) {\n        return false;\n    }\n    char* end = nullptr;\n    const long n = std::strtol(value, &end, 10);\n    if (end != value) {\n        *priority = static_cast<int>(std::clamp(n, -20L, 19L));\n    }\n    return true;\n}\n'),
    ('src/cpu_boost.cpp',
     '    }\n    if (CPU_COUNT(&all) > 0) {\n        sched_setaffinity(0, sizeof(all), &all);\n',
     '    }\n    // Nothing was placed without a pin (BASARA_CPU_PIN=0, or the system refused it): no affinity call.\n    if (g_pinned && CPU_COUNT(&all) > 0) {\n        sched_setaffinity(0, sizeof(all), &all);\n'),
    ('src/cpu_boost.cpp',
     '        // background threads no longer preempt it inside a frame. Core and clock stay the system\'s.\n        if (setpriority(PRIO_PROCESS, static_cast<id_t>(gettid()), -10) == 0) {\n            RT_LOGF(RT_TAG_RUNTIME, "cpu boost: game thread priority -10\\n");\n        } else {\n            RT_LOGF(RT_TAG_RUNTIME, "cpu boost: game thread priority refused (%s)\\n", std::strerror(errno));\n        }\n',
     '        // background threads no longer preempt it inside a frame. Core and clock stay the system\'s.\n        // BASARA_GAME_NICE sets another value or none (GameNice).\n        int priority = 0;\n        if (!GameNice(&priority)) {\n            RT_LOGF(RT_TAG_RUNTIME, "cpu boost: game thread priority not set (BASARA_GAME_NICE=%s)\\n",\n                    std::getenv("BASARA_GAME_NICE"));\n        } else if (setpriority(PRIO_PROCESS, static_cast<id_t>(gettid()), priority) == 0) {\n            RT_LOGF(RT_TAG_RUNTIME, "cpu boost: game thread priority %d\\n", priority);\n        } else {\n            RT_LOGF(RT_TAG_RUNTIME, "cpu boost: game thread priority %d refused (%s)\\n", priority,\n                    std::strerror(errno));\n        }\n'),
    ('src/cpu_boost.cpp',
     '        } else {\n            PinToFastestCores();\n            CreateHintSession();\n',
     '        } else {\n            if (PinEnabled()) {\n                PinToFastestCores();\n            } else {\n                RT_LOGF(RT_TAG_RUNTIME, "cpu boost: cores left to the scheduler (BASARA_CPU_PIN=0)\\n");\n            }\n            CreateHintSession();\n'),
    ('src/cpu_boost.cpp',
     '    } else if (request == 1 && !s_active) {\n        PinToFastestCores();\n        if (g_manager != nullptr) {\n',
     '    } else if (request == 1 && !s_active) {\n        if (PinEnabled()) {\n            PinToFastestCores();\n        }\n        if (g_manager != nullptr) {\n'),
    ('src/hle/vi.cpp',
     'static bool LogFpsEnabled() {\n    static const bool on = std::getenv("BASARA_LOG_FPS") != nullptr;\n    return on;\n}\n',
     'static bool LogFpsEnabled() {\n    static const bool on = std::getenv("BASARA_LOG_FPS") != nullptr;\n    return on;\n}\n\n#if defined(__ANDROID__)\n// For the battle clock (Poco X6, HyperOS: big cores at ~1190 MHz in battles while scaling_max_freq\n// read 2400): each cluster\'s ceiling now, re-read every window since thermal limits and vendor\n// policies lower it while playing, and the game thread\'s nice and uclamp request (sched_getattr;\n// 0/1024 unless the thread itself is clamped: a cgroup\'s clamp does not show here). Appended to the\n// system line so the existing "clusters A/B MHz" token keeps its form. On the game thread, once a\n// window (two seconds): a few sysfs reads and one syscall.\nstatic std::string GameThreadClockText() {\n    std::string maxMHz;\n    for (int policy = 0; policy < 16; ++policy) {\n        char path[96];\n        std::snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpufreq/policy%d/scaling_max_freq", policy);\n        FILE* file = std::fopen(path, "r");\n        if (file == nullptr) {\n            continue;\n        }\n        long long khz = 0;\n        const bool ok = std::fscanf(file, "%lld", &khz) == 1 && khz > 0;\n        std::fclose(file);\n        if (ok) {\n            maxMHz += maxMHz.empty() ? "" : "/";\n            maxMHz += std::to_string(khz / 1000);\n        }\n    }\n    // struct sched_attr with the uclamp fields (Linux 5.3), declared here so no NDK header or API\n    // level is needed; the syscall is in the app seccomp allowlist since Android 8.\n    struct SchedAttr {\n        uint32_t size, policy;\n        uint64_t flags;\n        int32_t nice;\n        uint32_t priority;\n        uint64_t runtime, deadline, period;\n        uint32_t utilMin, utilMax;\n    } attr{};\n    static_assert(sizeof(SchedAttr) == 56, "SCHED_ATTR_SIZE_VER1");\n    char niceText[16] = "?", uclampText[32] = "?";\n    if (syscall(SYS_sched_getattr, 0, &attr, sizeof(attr), 0) == 0) {\n        std::snprintf(niceText, sizeof(niceText), "%d", attr.nice);\n        // An older kernel answers with the 48-byte struct and no uclamp.\n        if (attr.size >= sizeof(attr)) {\n            std::snprintf(uclampText, sizeof(uclampText), "%u/%u", attr.utilMin, attr.utilMax);\n        }\n    }\n    char text[160];\n    std::snprintf(text, sizeof(text), ", max %s MHz, nice %s, uclamp %s", maxMHz.empty() ? "?" : maxMHz.c_str(),\n                  niceText, uclampText);\n    return text;\n}\n#endif\n'),
    ('src/hle/vi.cpp',
     '                const int cpu = sched_getcpu();\n#else\n                const int cpu = -1;\n#endif\n',
     '                const int cpu = sched_getcpu();\n                const std::string clockText = GameThreadClockText();\n#else\n                const int cpu = -1;\n                const std::string clockText;\n#endif\n'),
    ('src/hle/vi.cpp',
     '                        "cpu %.0f C, gpu %d%% %d MHz %.0f C, ram free %.2f GB, battery %.0f C, "\n                        "thermal headroom %.2f status %d%s\\n",\n                        cpu, sys.processCpuPercent, sys.cores, clusters.c_str(), sys.cpuTempC, sys.gpuBusyPercent,\n                        sys.gpuMHz, sys.gpuTempC, sys.ramAvailableBytes / 1073741824.0, sys.batteryTempC,\n                        Thermal::Headroom(), Thermal::Status(), Thermal::Hot() ? " (hot)" : "");\n            }\n',
     '                        "cpu %.0f C, gpu %d%% %d MHz %.0f C, ram free %.2f GB, battery %.0f C, "\n                        "thermal headroom %.2f status %d%s%s\\n",\n                        cpu, sys.processCpuPercent, sys.cores, clusters.c_str(), sys.cpuTempC, sys.gpuBusyPercent,\n                        sys.gpuMHz, sys.gpuTempC, sys.ramAvailableBytes / 1073741824.0, sys.batteryTempC,\n                        Thermal::Headroom(), Thermal::Status(), Thermal::Hot() ? " (hot)" : "", clockText.c_str());\n            }\n'),
    # PowerVR on a Vulkan 1.1/1.2 driver: no boot pipeline build behind the game (ADVAN S50 crashed in
    # libufwriter.so at every start on 1.0.6.1, one build at a time); each builds when first drawn.
    ('src/hle/gx/gx_copy.cpp',
     '        stamp += std::string("-") + driver;\n    }\n    if (cacheDir != nullptr) {\n',
     '        stamp += std::string("-") + driver;\n    }\n    // PowerVR on a Vulkan 1.1/1.2 driver (one pipeline build at a time): no build behind the game. An\n    // ADVAN S50 (BXM-8-256, Vulkan 1.1.170) still crashed in the driver\'s shader compiler\n    // (libufwriter.so) during it on 1.0.6.1, one build at a time and with the pipelines of earlier\n    // crashes left out (pipeline_cache.db-skip). A start that found more shaders than the stamp\n    // removed it and began all of them (3253) again, so the next start began again and crashed\n    // again; a pipeline now builds only when a draw first needs it.\n    if (aurora_serial_pipeline_builds()) {\n        RT_LOGF(RT_TAG_GX, "boot: one pipeline build at a time on this driver: each builds when first drawn\\n");\n        aurora_discard_cached_pipelines();\n        return;\n    }\n    if (cacheDir != nullptr) {\n'),
    # fdsan warns instead of ending the game (ADVAN S50: a second close of a descriptor a Binder Parcel
    # had taken stopped 1.0.6.2 at the title screen); SIGABRT logs the host frame-pointer chain like SIGSEGV.
    ('src/main.cpp',
     '#if defined(__ANDROID__)\n#include <sys/system_properties.h>\n',
     '#if defined(__ANDROID__)\n#include <android/fdsan.h>\n#include <sys/system_properties.h>\n'),
    ('src/main.cpp',
     '\nvoid PosixMemoryFaultHandler(int sig, siginfo_t* info, void* ucontextVoid) {\n',
     '\n#if defined(__ANDROID__) && defined(__aarch64__)\n// A host code address as module+offset, so a tester\'s crash can be symbolized against the same\n// build\'s libmain.so.\nstd::string HostCodeLocation(uintptr_t address) {\n    std::ostringstream text;\n    text << "0x" << std::hex << address;\n    Dl_info dl{};\n    if (address != 0 && dladdr(reinterpret_cast<void*>(address), &dl) != 0 && dl.dli_fname != nullptr) {\n        const char* slash = std::strrchr(dl.dli_fname, \'/\');\n        text << " " << (slash != nullptr ? slash + 1 : dl.dli_fname) << "+0x"\n             << (address - reinterpret_cast<uintptr_t>(dl.dli_fbase));\n    }\n    return text.str();\n}\n\n// The frame-pointer chain from `fp` (a stack at or above `sp`), each return address on its own line.\nvoid LogHostFrames(uintptr_t fp, uintptr_t sp) {\n    for (int depth = 0; depth < 32 && fp != 0 && (fp & 0xF) == 0 && fp >= sp && fp - sp < (8u << 20); ++depth) {\n        const auto* frame = reinterpret_cast<const uintptr_t*>(fp);\n        const uintptr_t next = frame[0];\n        const uintptr_t ret = frame[1];\n        if (ret == 0) break;\n        RT_LOG(RT_TAG_RUNTIME) << "host #" << depth << " " << HostCodeLocation(ret) << std::endl;\n        if (next <= fp) break;\n        fp = next;\n    }\n}\n#endif\n\nvoid PosixMemoryFaultHandler(int sig, siginfo_t* info, void* ucontextVoid) {\n'),
    ('src/main.cpp',
     '        const auto& mc = static_cast<ucontext_t*>(ucontextVoid)->uc_mcontext;\n        const auto where = [](uintptr_t address) {\n            std::ostringstream text;\n            text << "0x" << std::hex << address;\n            Dl_info dl{};\n            if (address != 0 && dladdr(reinterpret_cast<void*>(address), &dl) != 0 && dl.dli_fname != nullptr) {\n                const char* slash = std::strrchr(dl.dli_fname, \'/\');\n                text << " " << (slash != nullptr ? slash + 1 : dl.dli_fname) << "+0x"\n                     << (address - reinterpret_cast<uintptr_t>(dl.dli_fbase));\n            }\n            return text.str();\n        };\n        RT_LOG(RT_TAG_RUNTIME) << "host pc " << where(mc.pc) << ", lr " << where(mc.regs[30]) << std::endl;\n        uintptr_t fp = mc.regs[29];\n        const uintptr_t sp = mc.sp;\n        for (int depth = 0; depth < 32 && fp != 0 && (fp & 0xF) == 0 && fp >= sp && fp - sp < (8u << 20); ++depth) {\n            const auto* frame = reinterpret_cast<const uintptr_t*>(fp);\n            const uintptr_t next = frame[0];\n            const uintptr_t ret = frame[1];\n            if (ret == 0) break;\n            RT_LOG(RT_TAG_RUNTIME) << "host #" << depth << " " << where(ret) << std::endl;\n            if (next <= fp) break;\n            fp = next;\n        }\n    }\n',
     '        const auto& mc = static_cast<ucontext_t*>(ucontextVoid)->uc_mcontext;\n        RT_LOG(RT_TAG_RUNTIME) << "host pc " << HostCodeLocation(mc.pc) << ", lr " << HostCodeLocation(mc.regs[30])\n                               << std::endl;\n        LogHostFrames(mc.regs[29], mc.sp);\n    }\n'),
    ('src/main.cpp',
     '        std::_Exit(EXIT_FAILURE);\n    }\n\n    // abort() bypasses atexit, so the guest-memory fault summary has to be\n',
     "        std::_Exit(EXIT_FAILURE);\n    }\n\n#if defined(__ANDROID__) && defined(__aarch64__)\n    // Who called abort: this handler runs on the aborting thread, and the kernel's signal frame keeps\n    // the frame-pointer chain going into the interrupted code (abort, then its caller).\n    {\n        uintptr_t here = 0;\n        LogHostFrames(reinterpret_cast<uintptr_t>(__builtin_frame_address(0)), reinterpret_cast<uintptr_t>(&here));\n    }\n#endif\n\n    // abort() bypasses atexit, so the guest-memory fault summary has to be\n"),
    ('src/main.cpp',
     '    std::signal(SIGABRT, AbortSignalHandler);\n    // Install exit/terminate handlers to ensure we get crash info\n',
     '    std::signal(SIGABRT, AbortSignalHandler);\n#if defined(__ANDROID__)\n    // fdsan warns instead of ending the game. On an ADVAN S50 (MT6855, PowerVR BXM-8-256, Android\n    // 15) something closed a descriptor a second time after a Binder Parcel had taken its number\n    // ("expected to be unowned, actually owned by Parcel"), and fdsan stopped the game at the title\n    // screen (1.0.6.2 test). None of the runtime\'s own closes does that twice; a system graphics or\n    // audio library is the likely one.\n    android_fdsan_set_error_level(ANDROID_FDSAN_ERROR_LEVEL_WARN_ONCE);\n#endif\n    // Install exit/terminate handlers to ensure we get crash info\n'),
    # Mario Kart Wii's native call catalog (its addresses) left out: no Utage call site targets one, and a later
    # build that did would silently run that GX function.
    ('include/abi_bridge.h',
     '\n#include "native_cpu_calls.inc"\n',
     '\n// The native call catalog names Mario Kart Wii\'s addresses. No Utage call site targets one (0 of\n// 12,055 direct call sites, 2026-11-26), but a later build that did would silently run that GX\n// function instead of its own code, so Utage leaves the catalog out.\n#if defined(MKW_NATIVE_CPU_CALL_CATALOG)\n#include "native_cpu_calls.inc"\n'),
    ('include/abi_bridge.h',
     '#include "native_cpu_calls.inc"\n\n',
     '#include "native_cpu_calls.inc"\n#endif\n\n'),
    # 1.0.7 M0: GxHleCounters, how often each GX HLE mechanism runs, for the BASARA_LOG_FPS "[vi] gxhle" line.
    # Plain hidden counters: GX HLE runs on the guest thread only, which also prints the line.
    ('src/hle/gx/gx_internal.h',
     'extern HleGxState g_hleGxState;\n// Set once the guest (or a default-injection site) has published an alpha\n',
     'extern HleGxState g_hleGxState;\n\n// How often each GX HLE mechanism runs, for the BASARA_LOG_FPS "[vi] gxhle" line (gx_stubs.cpp\n// formats it): the profiles only suggest per-call costs, and counts turn them into numbers. Always\n// on, so the counters must stay this cheap: GX HLE runs on the guest thread only, which also prints\n// the line, so they are plain integers, and hidden, so a bump is a load, an add and a store with no\n// GOT load in front.\nstruct GxHleCounters {\n    uint64_t dlCalls = 0;              // GX__CallDisplayList\n    uint64_t dlCacheHits = 0;          // ... whose scan the cache had\n    uint64_t dlRegisterOnlyWalks = 0;  // ... without draws, walked again because they are never cached\n    uint64_t vtxDescApplied = 0;       // ApplyAuroraVtxDesc that sent aurora at least one descriptor\n    uint64_t vtxDescSkipped = 0;       // ... and that found nothing changed\n    uint64_t vtxFmtApplied = 0;        // ApplyAuroraVtxAttrFmt, per format row, as above\n    uint64_t vtxFmtSkipped = 0;\n    uint64_t vtxRawPublishes = 0;      // PublishAuroraVtxState (raw FIFO, GXBegin), which always resends\n    uint64_t arrayPacks = 0;           // ApplyAuroraArraysForDisplayList: arrays copied for the GX thread\n    uint64_t xfArrayCopies = 0;        // ... and the XF variant\'s matrix palette copies\n    uint64_t loadTexObj = 0;           // GX__LoadTexObj\n    uint64_t loadTexObjHost = 0;       // ... that called aurora\'s GXLoadTexObj\n    uint64_t fifoWrites = 0;           // GX_HLE_FIFO_Write8/16/32/Float: one gather-pipe store each\n};\n#if defined(__ELF__)\n__attribute__((visibility("hidden")))\n#endif\nextern GxHleCounters g_gxHleCounters;\n\n// Set once the guest (or a default-injection site) has published an alpha\n'),
    # 1.0.7 M0: the GxHleCounters definition, the gxhle line's text (GX_HLE_TakeCounterReport) and the
    # gather-pipe store count in GX_HLE_FIFO_Write8/16/32/Float.
    ('src/hle/gx/gx_stubs.cpp',
     'extern "C" void __GXSetSUTexRegs();\n\n// ============================================================================\n// FIFO Write Helpers\n',
     'extern "C" void __GXSetSUTexRegs();\n\nGxHleCounters g_gxHleCounters;\n\n// The "[vi] gxhle" line\'s text, averaged over `frames`, and the counters cleared for the next\n// window. Called by the fps log on the guest thread, the one thread that bumps them.\nextern "C" void GX_HLE_TakeCounterReport(char* out, size_t size, double frames) {\n    const GxHleCounters c = g_gxHleCounters;\n    g_gxHleCounters = GxHleCounters{};\n    const double n = frames > 0.0 ? frames : 1.0;\n    std::snprintf(out, size,\n                  "%.0f display lists a frame (%.0f cache hits, %.0f misses, %.0f register-only walked), "\n                  "vtx desc %.0f applied %.0f skipped, vtx fmt %.0f applied %.0f skipped, %.0f raw publishes, "\n                  "%.0f array packs (+%.0f xf), %.0f GXLoadTexObj (%.0f to aurora), %.0f fifo writes",\n                  c.dlCalls / n, c.dlCacheHits / n, (c.dlCalls - c.dlCacheHits) / n, c.dlRegisterOnlyWalks / n,\n                  c.vtxDescApplied / n, c.vtxDescSkipped / n, c.vtxFmtApplied / n, c.vtxFmtSkipped / n,\n                  c.vtxRawPublishes / n, c.arrayPacks / n, c.xfArrayCopies / n, c.loadTexObj / n,\n                  c.loadTexObjHost / n, c.fifoWrites / n);\n}\n\n// ============================================================================\n// FIFO Write Helpers\n'),
    ('src/hle/gx/gx_stubs.cpp',
     '\nextern "C" void GX_HLE_FIFO_WriteFloat(float val) {\n',
     '\n// Each is one store from translated code to the gather pipe; the count is the "fifo writes" of\n// the gxhle line.\nextern "C" void GX_HLE_FIFO_WriteFloat(float val) {\n'),
    ('src/hle/gx/gx_stubs.cpp',
     'extern "C" void GX_HLE_FIFO_WriteFloat(float val) {\n    u32 raw; std::memcpy(&raw, &val, 4);\n',
     'extern "C" void GX_HLE_FIFO_WriteFloat(float val) {\n    ++g_gxHleCounters.fifoWrites;\n    u32 raw; std::memcpy(&raw, &val, 4);\n'),
    ('src/hle/gx/gx_stubs.cpp',
     '\nextern "C" void GX_HLE_FIFO_Write32(uint32_t val) { HleFifoWrite(val, 4); }\nextern "C" void GX_HLE_FIFO_Write16(uint16_t val) { HleFifoWrite(static_cast<u32>(val), 2); }\nextern "C" void GX_HLE_FIFO_Write8(uint8_t val) { HleFifoWrite(static_cast<u32>(val), 1); }\n\n',
     '\nextern "C" void GX_HLE_FIFO_Write32(uint32_t val) { ++g_gxHleCounters.fifoWrites; HleFifoWrite(val, 4); }\nextern "C" void GX_HLE_FIFO_Write16(uint16_t val) { ++g_gxHleCounters.fifoWrites; HleFifoWrite(static_cast<u32>(val), 2); }\nextern "C" void GX_HLE_FIFO_Write8(uint8_t val) { ++g_gxHleCounters.fifoWrites; HleFifoWrite(static_cast<u32>(val), 1); }\n\n'),
    # 1.0.7 M0 gxhle counters: display-list calls, scan-cache hits, register-only lists walked, vertex
    # descriptor and format rows applied or skipped, packed arrays and XF palette copies.
    ('src/hle/gx/gx_dl.cpp',
     '    if (!hadValidState) {\n        s_appliedVtxStateMatchesHle = false;\n    }\n    for (int attr = 0; attr < 26; ++attr) {\n        if (attr == GX_VA_NBT) continue;\n        const GXAttr gxAttr = static_cast<GXAttr>(attr);\n',
     '    if (!hadValidState) {\n        s_appliedVtxStateMatchesHle = false;\n    }\n    bool sent = false;\n    for (int attr = 0; attr < 26; ++attr) {\n        if (attr == GX_VA_NBT) continue;\n        const GXAttr gxAttr = static_cast<GXAttr>(attr);\n'),
    ('src/hle/gx/gx_dl.cpp',
     '            s_appliedVtxDesc[attr] = type;\n        }\n',
     '            s_appliedVtxDesc[attr] = type;\n            sent = true;\n        }\n'),
    ('src/hle/gx/gx_dl.cpp',
     '            s_appliedSourceVtxDesc[attr] = type;\n        }\n',
     '            s_appliedSourceVtxDesc[attr] = type;\n            sent = true;\n        }\n'),
    ('src/hle/gx/gx_dl.cpp',
     '    s_appliedVtxDescValid = true;\n}\n',
     '    s_appliedVtxDescValid = true;\n    ++(sent ? g_gxHleCounters.vtxDescApplied : g_gxHleCounters.vtxDescSkipped);\n}\n'),
    ('src/hle/gx/gx_dl.cpp',
     '    if (!hadValidState) {\n        s_appliedVtxStateMatchesHle = false;\n    }\n    for (int attr = 0; attr < 26; ++attr) {\n        if (attr == GX_VA_NBT) continue;\n        if (IsMatrixIndexAttr(static_cast<GXAttr>(attr))) continue;\n',
     '    if (!hadValidState) {\n        s_appliedVtxStateMatchesHle = false;\n    }\n    bool sent = false;\n    for (int attr = 0; attr < 26; ++attr) {\n        if (attr == GX_VA_NBT) continue;\n        if (IsMatrixIndexAttr(static_cast<GXAttr>(attr))) continue;\n'),
    ('src/hle/gx/gx_dl.cpp',
     '        s_appliedVtxAttrFmt[fmt][attr] = f;\n    }\n',
     '        s_appliedVtxAttrFmt[fmt][attr] = f;\n        sent = true;\n    }\n'),
    ('src/hle/gx/gx_dl.cpp',
     '    s_appliedVtxAttrFmtValid = true;\n}\n',
     '    s_appliedVtxAttrFmtValid = true;\n    ++(sent ? g_gxHleCounters.vtxFmtApplied : g_gxHleCounters.vtxFmtSkipped);\n}\n'),
    ('src/hle/gx/gx_dl.cpp',
     '        auto& packed = slot.bytes;\n        if (!PackIndexedAttrData(hostPtr, arr.stride, count, elemSize, packed)) {\n',
     '        auto& packed = slot.bytes;\n        ++g_gxHleCounters.arrayPacks;\n        if (!PackIndexedAttrData(hostPtr, arr.stride, count, elemSize, packed)) {\n'),
    ('src/hle/gx/gx_dl.cpp',
     '            }\n            slot.bytes.assign(hostPtr, hostPtr + span);\n',
     '            }\n            ++g_gxHleCounters.xfArrayCopies;\n            slot.bytes.assign(hostPtr, hostPtr + span);\n'),
    ('src/hle/gx/gx_dl.cpp',
     'extern "C" void GX__CallDisplayList_80172f64(uint32_t listAddr, uint32_t nbytes) {\n    if (nbytes == 0 || listAddr == 0) return;\n',
     'extern "C" void GX__CallDisplayList_80172f64(uint32_t listAddr, uint32_t nbytes) {\n    ++g_gxHleCounters.dlCalls;\n    if (nbytes == 0 || listAddr == 0) return;\n'),
    ('src/hle/gx/gx_dl.cpp',
     '        const DlScanCacheRecord* cached = probe.record;\n\n',
     '        const DlScanCacheRecord* cached = probe.record;\n        g_gxHleCounters.dlCacheHits += cached != nullptr;\n\n'),
    ('src/hle/gx/gx_dl.cpp',
     '        if (!mayContainDraw) {\n            EnsureAuroraFrameActive();\n',
     '        if (!mayContainDraw) {\n            g_gxHleCounters.dlRegisterOnlyWalks += cached == nullptr;\n            EnsureAuroraFrameActive();\n'),
    # 1.0.7 M0 gxhle counters: PublishAuroraVtxState (raw FIFO and GXBegin draws), which always resends.
    ('src/hle/gx/gx_stream_common.h',
     'inline void PublishAuroraVtxState(GXVtxFmt fmt, const AuroraVtxPublishOptions& options) {\n    for (int attr = 0; attr < 26; ++attr) {\n',
     'inline void PublishAuroraVtxState(GXVtxFmt fmt, const AuroraVtxPublishOptions& options) {\n    ++g_gxHleCounters.vtxRawPublishes;\n    for (int attr = 0; attr < 26; ++attr) {\n'),
    # 1.0.7 M0 gxhle counters: GX__LoadTexObj calls, and those that reach aurora's GXLoadTexObj.
    ('src/hle/gx/gx_texture.cpp',
     '    g_boundTexMaps[tid] = BoundTexInfo{};\n    GXLoadTexObj(&s_placeholder, (GXTexMapID)tid);\n',
     '    g_boundTexMaps[tid] = BoundTexInfo{};\n    ++g_gxHleCounters.loadTexObjHost;\n    GXLoadTexObj(&s_placeholder, (GXTexMapID)tid);\n'),
    ('src/hle/gx/gx_texture.cpp',
     '    static uint32_t s_invalidDataLogCount = 0;\n    std::lock_guard<std::mutex> guard(g_texObjMutex);\n',
     '    static uint32_t s_invalidDataLogCount = 0;\n    ++g_gxHleCounters.loadTexObj;\n    std::lock_guard<std::mutex> guard(g_texObjMutex);\n'),
    ('src/hle/gx/gx_texture.cpp',
     '        if (!canSkipHostLoad) {\n            GXLoadTexObj(obj, (GXTexMapID)tid);\n',
     '        if (!canSkipHostLoad) {\n            ++g_gxHleCounters.loadTexObjHost;\n            GXLoadTexObj(obj, (GXTexMapID)tid);\n'),
    # 1.0.7 M0: the fps log's gxhle line (GX HLE counts a frame), dispatch line (memo misses a frame) and
    # axfx line (the game's AX callbacks in ms a second).
    ('src/hle/vi.cpp',
     'extern "C" uint32_t GX_HLE_TakeBreakPtCallback();\nextern "C" bool AuroraGxThreadEnabled();\n',
     'extern "C" uint32_t GX_HLE_TakeBreakPtCallback();\n// gx_stubs.cpp: the gxhle line\'s counts a frame over the window, then cleared.\nextern "C" void GX_HLE_TakeCounterReport(char* out, size_t size, double frames);\nextern "C" bool AuroraGxThreadEnabled();\n'),
    ('src/hle/vi.cpp',
     "                        blocks ? callbackNanos / 1e6 / blocks : 0.0, Audio_HLE_TakeMixDeferrals());\n                // The speaker: audio pushed against the window's length (less means the game runs\n",
     '                        blocks ? callbackNanos / 1e6 / blocks : 0.0, Audio_HLE_TakeMixDeferrals());\n                // The same callback time a second: the game\'s AX callbacks (the AI DMA one and the DSP\n                // resume ones after it, where the AXFX reverb runs) follow the 3 ms audio blocks, not the\n                // frames, so their cost a frame grows as fps falls while their cost a second does not.\n                RT_LOGF(RT_TAG_VI, "axfx: %.2f ms a second in the game\'s AX callbacks, %.0f blocks a second\\n",\n                        callbackNanos / 1e6 / (window / 1000.0), blocks / (window / 1000.0));\n                // The speaker: audio pushed against the window\'s length (less means the game runs\n'),
    ('src/hle/vi.cpp',
     '                }\n                if (AuroraGxThreadEnabled()) {\n',
     '                }\n                // Taken with the GX thread off as well (then all zero): the gxhle line reports the closures.\n                uint64_t chunks = 0, closures = 0, bytes = 0, waitNanos = 0, busyNanos = 0;\n                uint64_t syncs[7] = {};\n                AuroraTakeGxThreadStats(&chunks, &closures, &bytes, syncs, 7, &waitNanos, &busyNanos);\n                if (AuroraGxThreadEnabled()) {\n'),
    ('src/hle/vi.cpp',
     '                    // thread (draw done, begin/end frame, queries, copies, settings, other) and for how long.\n                    uint64_t chunks = 0, closures = 0, bytes = 0, waitNanos = 0, busyNanos = 0;\n                    uint64_t syncs[7] = {};\n                    AuroraTakeGxThreadStats(&chunks, &closures, &bytes, syncs, 7, &waitNanos, &busyNanos);\n                    RT_LOGF(RT_TAG_VI, "gx thread: busy %.2f ms, game waited %.2f ms a frame; %.1f chunks (%.0f KB), "\n',
     '                    // thread (draw done, begin/end frame, queries, copies, settings, other) and for how long.\n                    RT_LOGF(RT_TAG_VI, "gx thread: busy %.2f ms, game waited %.2f ms a frame; %.1f chunks (%.0f KB), "\n'),
    ('src/hle/vi.cpp',
     '                            syncs[3] / double(n), syncs[4] / double(n), syncs[5] / double(n), syncs[6] / double(n));\n                }\n',
     '                            syncs[3] / double(n), syncs[4] / double(n), syncs[5] / double(n), syncs[6] / double(n));\n                }\n                {\n                    // How often each GX HLE mechanism ran a frame (GxHleCounters in gx_internal.h) and the\n                    // closures posted to the GX thread: the per-call costs the profiles suggest need counts.\n                    char gxhle[512];\n                    GX_HLE_TakeCounterReport(gxhle, sizeof(gxhle), n);\n                    RT_LOGF(RT_TAG_VI, "gxhle: %s, %.1f closures\\n", gxhle, closures / n);\n                    // Indirect calls whose target the dispatch memo did not hold: each one searches the\n                    // generated table, with cache misses on the way (FindRawByAddressPtrMiss).\n                    static uint64_t s_lastDispatchMisses = 0;\n                    const uint64_t dispatchMisses = TranslatedFunctionRegistry::RawDispatchMissCount();\n                    RT_LOGF(RT_TAG_VI, "dispatch: %.0f indirect-call memo misses a frame\\n",\n                            (dispatchMisses - s_lastDispatchMisses) / n);\n                    s_lastDispatchMisses = dispatchMisses;\n                }\n'),
    # 1.0.7 M0: the host page size in the device line, to learn whether any phone in the field uses 16 KB pages.
    ('src/main.cpp',
     '                                       << property("ro.build.version.sdk") << "), cpu max MHz " << cpus\n                                       << ", display " << (std::getenv("BASARA_DISPLAY_HZ") ? std::getenv("BASARA_DISPLAY_HZ") : "?")\n',
     '                                       << property("ro.build.version.sdk") << "), cpu max MHz " << cpus\n                                       // Whether every phone in the field uses 4 KB pages decides if the\n                                       // translated code may assume them (16 KB hosts exist).\n                                       << ", page size " << sysconf(_SC_PAGESIZE)\n                                       << ", display " << (std::getenv("BASARA_DISPLAY_HZ") ? std::getenv("BASARA_DISPLAY_HZ") : "?")\n'),
    # 1.0.7 M0: indirect-dispatch memo misses, counted on the out-of-line miss path only (the inline hit path
    # is unchanged), for the fps log's dispatch line.
    ('include/abi_bridge.h',
     '    }\n\nprivate:\n    // Memo miss: resolve against the header-inline generated table first; only dynamically\n',
     '    }\n\n    // Indirect calls and jumps that missed the memo since start (the BASARA_LOG_FPS dispatch line).\n    static uint64_t RawDispatchMissCount() noexcept {\n        return rawDispatchMisses_.load(std::memory_order_relaxed);\n    }\n\nprivate:\n    // Memo miss: resolve against the header-inline generated table first; only dynamically\n'),
    ('include/abi_bridge.h',
     '        uint32_t address, IndirectRawDispatchMemoEntry& cached) {\n        const RawDispatchRecord* record = nullptr;\n',
     '        uint32_t address, IndirectRawDispatchMemoEntry& cached) {\n        // Counted here and not on the inline hit path, which every bctrl runs. A load and a store,\n        // not an atomic add (a call on the A53): guest code runs on one thread, and a count lost to\n        // a rare miss elsewhere only blurs a statistic.\n        rawDispatchMisses_.store(rawDispatchMisses_.load(std::memory_order_relaxed) + 1,\n                                 std::memory_order_relaxed);\n        const RawDispatchRecord* record = nullptr;\n'),
    ('include/abi_bridge.h',
     '    inline static size_t runtimeRedirectCount_ = 0;\n};\n',
     '    inline static size_t runtimeRedirectCount_ = 0;\n    inline static std::atomic<uint64_t> rawDispatchMisses_{0};\n};\n'),
    # 1.0.7 M1: register-only display lists cached in their own table (BASARA_DL_CACHE_REGONLY, on by default);
    # the gxhle line counts register-only hits and uncacheable walks.
    ('src/hle/gx/gx_internal.h',
     '    uint64_t dlCacheHits = 0;          // ... whose scan the cache had\n    uint64_t dlRegisterOnlyWalks = 0;  // ... without draws, walked again because they are never cached\n    uint64_t vtxDescApplied = 0;       // ApplyAuroraVtxDesc that sent aurora at least one descriptor\n',
     '    uint64_t dlCacheHits = 0;          // ... whose scan the cache had\n    uint64_t dlRegisterOnlyHits = 0;   // ... without draws, known from the register-only cache: not walked\n    uint64_t dlRegisterOnlyWalks = 0;  // ... without draws, walked (not cached yet, uncacheable, or cache off)\n    uint64_t dlRegisterOnlyUncacheable = 0;  // ... of those walked, ones it cannot hold: nested list, > 64 KiB\n    uint64_t vtxDescApplied = 0;       // ApplyAuroraVtxDesc that sent aurora at least one descriptor\n'),
    # 1.0.7 M1: register-only display lists cached in their own table (BASARA_DL_CACHE_REGONLY, on by default);
    # the gxhle line counts register-only hits and uncacheable walks.
    ('src/hle/gx/gx_dl.cpp',
     '\nstruct DlScanCacheState {\n',
     '\n// Register-only lists (no draw and no array base/stride write; material and TEV setup, typically)\n// are about half of a battle\'s display-list calls. A call of one needs nothing a scan records, only\n// DisplayListMayContainDraw\'s "no": it then forwards the live guest bytes to aurora, the same calls\n// whether the answer came from a walk or from here. The walk reads nothing but the list\'s bytes, so\n// these entries are keyed by address and size alone; the vertex layout the scan cache keys on would\n// only split one list into several entries. The part a call reads when nothing has written the list\n// since is 16 bytes, four to a cache line; the digest that validates an entry after a write\n// notification lives in a parallel array that only that case and a store touch.\nstruct DlRegisterOnlyEntry {\n    uint32_t listAddr = 0;  // canonical (CanonicalizeGxMainRamAddress)\n    uint32_t nbytes = 0;    // 0: empty slot (a zero-byte list returns before any lookup)\n    uint64_t writeGeneration = kDlWriteGenerationUntracked;\n};\nstatic_assert(sizeof(DlRegisterOnlyEntry) == 16, "four entries a cache line");\n\n// Sized like the scan cache\'s slot table and cleared all at once the same way when full: at most\n// half full, so probes stay short and always end at an empty slot.\nconstexpr unsigned kDlRegisterOnlySlotBits = 14;\nconstexpr size_t kDlRegisterOnlySlots = size_t{1} << kDlRegisterOnlySlotBits;\nconstexpr size_t kDlRegisterOnlyMaxEntries = kDlRegisterOnlySlots / 2;\n\nstruct DlScanCacheState {\n'),
    ('src/hle/gx/gx_dl.cpp',
     '    uint64_t clears = 0;\n};\n',
     '    uint64_t clears = 0;\n    // Register-only lists: open addressing (linear probing) with the entries in the table itself.\n    // registerOnlyDigests[i] is the content digest of registerOnly[i].\n    std::vector<DlRegisterOnlyEntry> registerOnly = std::vector<DlRegisterOnlyEntry>(kDlRegisterOnlySlots);\n    std::vector<uint64_t> registerOnlyDigests = std::vector<uint64_t>(kDlRegisterOnlySlots);\n    size_t registerOnlyCount = 0;\n    uint64_t registerOnlyClears = 0;\n};\n'),
    ('src/hle/gx/gx_dl.cpp',
     '        s_cache.storedCommandBytes -= replacedBytes;\n    }\n}\n\n',
     '        s_cache.storedCommandBytes -= replacedBytes;\n    }\n}\n\nstatic size_t DlRegisterOnlyHome(uint32_t canonicalAddr, uint32_t nbytes) {\n    const uint64_t key = (static_cast<uint64_t>(canonicalAddr) << 32) | nbytes;\n    return static_cast<size_t>((key * 0x9E3779B97F4A7C15ull) >> (64 - kDlRegisterOnlySlotBits));\n}\n\n// The slot holding this list\'s entry, or the empty slot where it would go.\nstatic size_t DlRegisterOnlyLocate(const DlScanCacheState& cache, uint32_t canonicalAddr, uint32_t nbytes) {\n    for (size_t i = DlRegisterOnlyHome(canonicalAddr, nbytes);; i = (i + 1) & (kDlRegisterOnlySlots - 1)) {\n        const DlRegisterOnlyEntry& entry = cache.registerOnly[i];\n        if (entry.nbytes == 0 || (entry.listAddr == canonicalAddr && entry.nbytes == nbytes)) {\n            return i;\n        }\n    }\n}\n\n// Removes the entry in slot `i`. Backward-shift deletion: each later entry of the same run that may\n// live in the hole (its home slot is not past the hole) moves into it, so no probe sequence is left\n// with a gap that would end it early.\nstatic void EraseDlRegisterOnly(DlScanCacheState& cache, size_t i) {\n    constexpr size_t kMask = kDlRegisterOnlySlots - 1;\n    size_t hole = i;\n    for (size_t j = (i + 1) & kMask; cache.registerOnly[j].nbytes != 0; j = (j + 1) & kMask) {\n        const DlRegisterOnlyEntry& entry = cache.registerOnly[j];\n        const size_t home = DlRegisterOnlyHome(entry.listAddr, entry.nbytes);\n        if (((j - home) & kMask) >= ((j - hole) & kMask)) {\n            cache.registerOnly[hole] = entry;\n            cache.registerOnlyDigests[hole] = cache.registerOnlyDigests[j];\n            hole = j;\n        }\n    }\n    cache.registerOnly[hole] = DlRegisterOnlyEntry{};\n    --cache.registerOnlyCount;\n}\n\n// True when these bytes are known to be register-only. Validated exactly like a scan-cache record\n// (ProbeDlScanCache): the stored digest is trusted while no write notification has landed on the\n// list\'s granules since it was taken, and otherwise the bytes are digested again. That digest is\n// left in `probe`, so a list that turns out to draw does not hash its bytes again for the scan cache.\nstatic bool ProbeDlRegisterOnlyCache(const uint8_t* list, uint32_t listAddr, uint32_t nbytes,\n                                     DlScanCacheProbe& probe) {\n    auto& cache = DlScanCache();\n    const size_t i = DlRegisterOnlyLocate(cache, CanonicalizeGxMainRamAddress(listAddr), nbytes);\n    DlRegisterOnlyEntry& entry = cache.registerOnly[i];\n    if (entry.nbytes == 0) {\n        return false;\n    }\n    if (GxGuestWrite::CanSkipDigest(entry.writeGeneration, probe.writeGeneration)) {\n        return true;\n    }\n    if (!probe.digestValid) {\n        probe.contentDigest = DlContentDigest(list, nbytes);\n        probe.digestValid = true;\n    }\n    if (cache.registerOnlyDigests[i] != probe.contentDigest) {\n        // The list was rewritten. A stale entry would cost every later call that misses the scan\n        // cache a digest (a list that now draws and calls another list, say, which the scan cache\n        // never holds), so drop it; if the new bytes are register-only too, the walk stores them.\n        EraseDlRegisterOnly(cache, i);\n        return false;\n    }\n    // False alarm: the bump did not actually change this list.\n    entry.writeGeneration = probe.writeGeneration;\n    return true;\n}\n\n// Remembers that these bytes are register-only. As in StoreDlScanCache, `writeGeneration` was\n// sampled before the digest was taken, so a write racing the digest can only make the next call\n// digest again, never make it trust a stale entry.\nstatic void StoreDlRegisterOnly(uint32_t listAddr, uint32_t nbytes, uint64_t contentDigest,\n                                uint64_t writeGeneration) {\n    auto& cache = DlScanCache();\n    const uint32_t canonicalAddr = CanonicalizeGxMainRamAddress(listAddr);\n    size_t i = DlRegisterOnlyLocate(cache, canonicalAddr, nbytes);\n    if (cache.registerOnly[i].nbytes == 0) {\n        if (cache.registerOnlyCount >= kDlRegisterOnlyMaxEntries) {\n            // Every register-only list is walked once more after this, so how often it happens is\n            // worth seeing. Lists in rings the game rewrites at new addresses fill the table fastest.\n            if (++cache.registerOnlyClears <= 3 || cache.registerOnlyClears % 50 == 0) {\n                RT_LOGF(RT_TAG_GX, "dl register-only cache full (%zu lists): cleared, %llu times so far\\n",\n                        cache.registerOnlyCount, static_cast<unsigned long long>(cache.registerOnlyClears));\n            }\n            std::fill(cache.registerOnly.begin(), cache.registerOnly.end(), DlRegisterOnlyEntry{});\n            cache.registerOnlyCount = 0;\n            i = DlRegisterOnlyHome(canonicalAddr, nbytes);\n        }\n        ++cache.registerOnlyCount;\n    }\n    cache.registerOnly[i] = DlRegisterOnlyEntry{canonicalAddr, nbytes, writeGeneration};\n    cache.registerOnlyDigests[i] = contentDigest;\n}\n\n'),
    ('src/hle/gx/gx_dl.cpp',
     '    static constexpr bool kHandlesDraw = false;\n\n    bool OnNop(uint8_t) { return true; }\n    bool OnBpReg(const uint8_t*, uint32_t) { return true; }\n',
     "    static constexpr bool kHandlesDraw = false;\n\n    // Set when the list calls another list. The callee's bytes are outside the caller's digest and\n    // write generation, so the register-only cache must not remember the caller's answer.\n    bool* outHasNestedDl = nullptr;\n\n    bool OnNop(uint8_t) { return true; }\n    bool OnBpReg(const uint8_t*, uint32_t) { return true; }\n"),
    ('src/hle/gx/gx_dl.cpp',
     '    bool OnCallDisplayList(uint32_t addr, uint32_t size, int depth) {\n        if (addr == 0 || size == 0) return true;\n        const uint8_t* nested = static_cast<const uint8_t*>(GuestToHostPtr(addr, size));\n        if (!nested) return false;\n',
     '    bool OnCallDisplayList(uint32_t addr, uint32_t size, int depth) {\n        if (addr == 0 || size == 0) return true;\n        if (outHasNestedDl != nullptr) *outHasNestedDl = true;\n        const uint8_t* nested = static_cast<const uint8_t*>(GuestToHostPtr(addr, size));\n        if (!nested) return false;\n'),
    ('src/hle/gx/gx_dl.cpp',
     '\nstatic bool DisplayListMayContainDraw(const uint8_t* data, uint32_t nbytes) {\n    DlMayContainDrawVisitor visitor;\n',
     '\nstatic bool DisplayListMayContainDraw(const uint8_t* data, uint32_t nbytes, bool* outHasNestedDl = nullptr) {\n    DlMayContainDrawVisitor visitor;\n'),
    ('src/hle/gx/gx_dl.cpp',
     '    DlMayContainDrawVisitor visitor;\n    return !WalkDisplayList(data, nbytes, visitor, 0);\n',
     '    DlMayContainDrawVisitor visitor;\n    visitor.outHasNestedDl = outHasNestedDl;\n    return !WalkDisplayList(data, nbytes, visitor, 0);\n'),
    ('src/hle/gx/gx_dl.cpp',
     '        // recorded digest and skips the XXH3 pass over the whole list entirely.\n        const DlScanCacheProbe probe =\n            allowScanCache ? ProbeDlScanCache(list, listAddr, nbytes, scanLayoutHash)\n',
     '        // recorded digest and skips the XXH3 pass over the whole list entirely.\n        DlScanCacheProbe probe =\n            allowScanCache ? ProbeDlScanCache(list, listAddr, nbytes, scanLayoutHash)\n'),
    ('src/hle/gx/gx_dl.cpp',
     '\n        // The scan a cached record came from already walked the list for this,\n',
     '\n        // Lists without draws are remembered in a table of their own (DlRegisterOnlyEntry), which a\n        // list the scan cache holds never needs. BASARA_DL_CACHE_REGONLY=0 walks every one of them\n        // again as before, so one APK can A/B it; BASARA_DL_SOFT, the reference path, does too.\n        // Read on the first call, after main() has applied env.txt.\n        static const bool s_cacheRegisterOnly = [] {\n            const char* env = std::getenv("BASARA_DL_CACHE_REGONLY");\n            const bool on = (env == nullptr || env[0] != \'0\') && std::getenv("BASARA_DL_SOFT") == nullptr;\n            RT_LOGF(RT_TAG_GX, "register-only display-list cache %s\\n", on ? "on" : "off");\n            return on;\n        }();\n        const bool useRegisterOnlyCache = s_cacheRegisterOnly && allowScanCache && cached == nullptr;\n        const bool registerOnlyHit =\n            useRegisterOnlyCache && ProbeDlRegisterOnlyCache(list, listAddr, nbytes, probe);\n\n        // The scan a cached record came from already walked the list for this,\n'),
    ('src/hle/gx/gx_dl.cpp',
     '        // so only a miss pays for DisplayListMayContainDraw.\n        const bool mayContainDraw =\n            (cached != nullptr) ? cached->mayContainDraw : DisplayListMayContainDraw(list, nbytes);\n        if (!mayContainDraw) {\n',
     '        // so only a miss pays for DisplayListMayContainDraw.\n        bool hasNestedDl = false;\n        const bool mayContainDraw = (cached != nullptr) ? cached->mayContainDraw\n                                    : registerOnlyHit   ? false\n                                                        : DisplayListMayContainDraw(list, nbytes, &hasNestedDl);\n        if (!mayContainDraw) {\n'),
    ('src/hle/gx/gx_dl.cpp',
     '        if (!mayContainDraw) {\n            g_gxHleCounters.dlRegisterOnlyWalks += cached == nullptr;\n            EnsureAuroraFrameActive();\n',
     "        if (!mayContainDraw) {\n            if (registerOnlyHit) {\n                ++g_gxHleCounters.dlRegisterOnlyHits;\n            } else if (cached == nullptr) {\n                ++g_gxHleCounters.dlRegisterOnlyWalks;\n                // Lists too large for the scan cache stay walked, and so do lists that call others:\n                // a rewritten callee would go unnoticed (the scan cache leaves those out as well).\n                const bool cacheable = allowScanCache && !hasNestedDl;\n                g_gxHleCounters.dlRegisterOnlyUncacheable += !cacheable;\n                if (useRegisterOnlyCache && cacheable) {\n                    // A digest the probes already took was taken before the walk; otherwise this is\n                    // the scan cache's order (walk, then digest), see StoreDlRegisterOnly.\n                    StoreDlRegisterOnly(listAddr, nbytes,\n                                        probe.digestValid ? probe.contentDigest : DlContentDigest(list, nbytes),\n                                        probe.writeGeneration);\n                }\n            }\n            // Everything below is the same for a walked list and a cached one, and reads the live\n            // bytes: the walk changed no state, so skipping it leaves nothing to replay.\n            EnsureAuroraFrameActive();\n"),
    # 1.0.7 M1: register-only display lists cached in their own table (BASARA_DL_CACHE_REGONLY, on by default);
    # the gxhle line counts register-only hits and uncacheable walks.
    ('src/hle/gx/gx_stubs.cpp',
     '    const double n = frames > 0.0 ? frames : 1.0;\n    std::snprintf(out, size,\n',
     '    const double n = frames > 0.0 ? frames : 1.0;\n    // "misses" are the calls that walked or scanned their list: a register-only list the\n    // register-only cache knew is not one (with BASARA_DL_CACHE_REGONLY=0 there are none of those,\n    // so the figure means what it did before). "uncacheable" is part of "register-only walked".\n    std::snprintf(out, size,\n'),
    ('src/hle/gx/gx_stubs.cpp',
     '    std::snprintf(out, size,\n                  "%.0f display lists a frame (%.0f cache hits, %.0f misses, %.0f register-only walked), "\n                  "vtx desc %.0f applied %.0f skipped, vtx fmt %.0f applied %.0f skipped, %.0f raw publishes, "\n',
     '    std::snprintf(out, size,\n                  "%.0f display lists a frame (%.0f cache hits, %.0f misses, %.0f register-only walked, "\n                  "%.0f register-only cached, %.0f register-only uncacheable), "\n                  "vtx desc %.0f applied %.0f skipped, vtx fmt %.0f applied %.0f skipped, %.0f raw publishes, "\n'),
    ('src/hle/gx/gx_stubs.cpp',
     '                  "%.0f array packs (+%.0f xf), %.0f GXLoadTexObj (%.0f to aurora), %.0f fifo writes",\n                  c.dlCalls / n, c.dlCacheHits / n, (c.dlCalls - c.dlCacheHits) / n, c.dlRegisterOnlyWalks / n,\n                  c.vtxDescApplied / n, c.vtxDescSkipped / n, c.vtxFmtApplied / n, c.vtxFmtSkipped / n,\n',
     '                  "%.0f array packs (+%.0f xf), %.0f GXLoadTexObj (%.0f to aurora), %.0f fifo writes",\n                  c.dlCalls / n, c.dlCacheHits / n, (c.dlCalls - c.dlCacheHits - c.dlRegisterOnlyHits) / n,\n                  c.dlRegisterOnlyWalks / n, c.dlRegisterOnlyHits / n, c.dlRegisterOnlyUncacheable / n,\n                  c.vtxDescApplied / n, c.vtxDescSkipped / n, c.vtxFmtApplied / n, c.vtxFmtSkipped / n,\n'),
    # 1.0.7 M1: native AXFX ReverbHi for Utage (entry 0x8055DBB0/0x8055DFF0 via runtime redirects, constants from r2,
    # bit-exact; BASARA_REVERB_NATIVE=1 to use it, BASARA_REVERB_COMPARE=1 to check it against the game's own).
    ('src/hle/audio/axfx_reverb_native.cpp',
     "// Couch play only: a native FxReverbHi::UpdateBuffer, the AX aux effect that was the hottest\n// translated function (a fifth of the game thread on a Pixel 3 XL). The translated version emulates\n// every Gekko single-precision operation exactly (25-bit fmuls operand rounding, FPSCR[NI] flushing,\n// big-endian loads and stores through the checked flat-memory helpers); this one runs the same\n// reverb (AXFXReverbHiExpCallback's network: early reflections, pre-delay, three combs, two shared\n// all-passes, damping and a per-channel all-pass, then the crosstalk mix) in plain host float math\n// on host pointers. Its rounding differs in the last bits, which nobody can hear but which would\n// split two machines in lockstep, so it is installed only outside LAN play (Install, at startup);\n// lockstep play keeps the translated original. The effect's state stays in guest memory in the\n// game's own layout, so the two never disagree about it.\n//\n",
     '// A native AXFX ReverbHi for Utage. AXFXReverbHiExpCallback (func_8055DFF0, which the game registers\n// as its AX aux callback through the thunk func_8055DBB0) is the hottest translated function in\n// battle: 8.6% of the game thread on an OPPO A54 and 3% on a Poco X6 (profiles of 2026-11-26). The\n// translated version emulates every Gekko single-precision operation (a double round trip, the\n// 25-bit fmuls operand rounding, the FPSCR[NI] flush check, big-endian loads and stores through the\n// checked flat-memory helpers), about 770 arm64 instructions per sample and channel. This one runs\n// the same network (early reflections, pre-delay, three combs, two all-passes, damping and a\n// per-channel all-pass, then the crosstalk mix) in host float math on host pointers.\n//\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '//\n// BASARA_REVERB_COMPARE=1 runs both on every block (the translated result is kept) and logs how far\n// apart they are.\n#include "axfx_reverb_native.h"\n',
     '//\n// It is meant to give the translated original\'s bits exactly, not just an inaudibly close result.\n// The guest code uses only fmuls, fadds and fsubs (no fused multiply-adds) on single-precision\n// values, and for each of those one host float operation rounds exactly as the translated\n// double-then-narrow sequence does: a product of two floats is exact in double, so narrowing it\n// rounds once; a sum of two floats rounded to double and then to float equals the float sum\n// (53 >= 2*24+2 bits) and is exact whenever it is subnormal; and on the game thread FPCR.FZ\n// mirrors FPSCR[NI] and flushes before rounding, as the translated flush check does. So Run below\n// does the guest\'s operations in the guest\'s order, one float operation for each guest fmuls,\n// fadds or fsubs, and this file is compiled without fast math and without contraction\n// (MKW_PPC_SEMANTIC_RUNTIME_SOURCES in runtime/CMakeLists.txt), because a fused multiply-add or a\n// reassociated sum would round differently. Only NaN payloads could still differ (quieting and\n// operand order), and reverb audio carries no NaNs. BASARA_REVERB_COMPARE=1 checks all of this on\n// the device.\n//\n// The effect\'s state stays in guest memory in the game\'s own layout, so the two versions never\n// disagree about it. A block whose buffers are not plain guest RAM, or whose indices are out of\n// range, runs the translated original instead.\n//\n// BASARA_REVERB_NATIVE=1 (env.txt) runs this one. Anything else, or nothing, keeps the game\'s own\n// translated reverb and installs nothing, so the switch costs nothing when it is off.\n// BASARA_REVERB_COMPARE=1 runs both on every block from the same input, keeps the translated\n// result, and logs once a second how many output samples and delay-line words differ bit for bit.\n#include "axfx_reverb_native.h"\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '#include "abi_bridge.h"\n#include "det_clock.h"\n#include "memory.h"\n',
     '#include "abi_bridge.h"\n#include "memory.h"\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '#include "memory.h"\n#include "runtime_log.h"\n',
     '#include "memory.h"\n#include "netplay_session.h"\n#include "ppc_runtime.h"\n#include "runtime_log.h"\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '#include <algorithm>\n#include <cmath>\n',
     '#include <algorithm>\n#include <chrono>\n#include <cmath>\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '#include <cstdint>\n#include <cstdlib>\n',
     '#include <cstdint>\n#include <cstdio>\n#include <cstdlib>\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '\nextern "C" void func_8026C210(CpuContext*) {}\n\n',
     '\n// The runtime\'s unity batches build with -ffast-math, which would contract and reassociate the\n// float operations below and lose the bit-exactness without a sound. Refuse to build that way.\n#if defined(__FAST_MATH__)\n#error "axfx_reverb_native.cpp needs -fno-fast-math -ffp-contract=off (MKW_PPC_SEMANTIC_RUNTIME_SOURCES)"\n#endif\n#if defined(__clang__)\n// Next to -ffp-contract=off: keeps the front end from forming fused multiply-adds should the\n// option ever fall back to clang\'s default (on). It cannot stop -ffp-contract=fast, which fuses in\n// the back end whatever the pragmas say (a test build fused every block); fast math, which implies\n// it, is refused above.\n#pragma clang fp contract(off)\n#endif\n\n// The translated original (generated/build_shards/base_common): the fallback, and the reference\n// the compare mode checks against.\nextern "C" void func_8055DFF0(CpuContext* ctx);\n\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     "\nconstexpr uint32_t kUpdateBuffer = 0x8026C210u;  // UpdateBuffer__Q34nw4r3snd10FxReverbHi...\nconstexpr uint32_t kSamplesPerBlock = 96;         // one 3 ms AX frame at 32 kHz\nconstexpr uint32_t kStateBytes = 0x148;           // the AXFX_REVERBHI_EXP fields used here\n// The callback's float constants in .sdata2 (read from the game, not assumed).\nconstexpr uint32_t kZeroAddr = 0x8042DF3Cu, kOneAddr = 0x8042DF40u, kCrossAddr = 0x8042DF44u,\n                   kMixAddr = 0x8042DF48u;\n\n",
     '\n// AXFXReverbHiExpCallback(AXFX_BUFFERUPDATE* r3, AXFX_REVERBHI_EXP* r4). The game registers the\n// thunk as its AX aux callback. The thunk is a single tail call with the same registers, and\n// nothing reaches either address but through the indirect dispatch tables or the thunk itself (no\n// static caller of the thunk, only the thunk calls the callback), so redirecting both catches every\n// call.\nconstexpr uint32_t kCallbackThunk = 0x8055DBB0u;\nconstexpr uint32_t kCallback = 0x8055DFF0u;\nconstexpr uint32_t kSamplesPerBlock = 96;  // one 3 ms AX frame at 32 kHz (the guest loops r31 < 96)\nconstexpr uint32_t kStateBytes = 0x148;    // the AXFX_REVERBHI_EXP fields the callback uses\nconstexpr uint32_t kFlagsOffset = 0x10C;\n// The callback reads its constants from .sdata2 through r2 (the SDA2 base 0x808FC1C0, so\n// 0x808FDEAC..0x808FDEB8 and 0x808FDEC0): 0.0, 1.0, the crosstalk scale 0.6, the mix scale 0.5,\n// and the double 2^52 + 2^31 its int-to-float idiom subtracts. They are read the same way here,\n// every block, so the two versions cannot disagree about them.\nconstexpr uint32_t kZeroOffset = 7404, kOneOffset = 7408, kCrossOffset = 7412, kMixOffset = 7416,\n                   kIntToFloatOffset = 7424;\n\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '}\n// fctiwz: toward zero, saturating, NaN to INT32_MIN.\nint32_t ToInt(float v) {\n    if (!(v > -2147483648.0f)) return INT32_MIN;  // also NaN\n    if (v >= 2147483648.0f) return INT32_MAX;\n    return static_cast<int32_t>(v);\n}\n',
     "}\n// fctiwz through the translated code's own helper (PPC_Fctiwz): toward zero, saturating, NaN to\n// INT32_MIN. The guest converts the double of a single-precision product, which is what this is.\nuint32_t ToInt(float v) {\n    return static_cast<uint32_t>(PpcClampIntegerWordInline(static_cast<double>(v)));\n}\n"),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '    float zero = 0, one = 1, cross = 0, mix = 0;\n    bool loaded = false;\n};\n',
     '    float zero = 0, one = 1, cross = 0, mix = 0;\n};\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '};\nConstants g_k;\n\n',
     '};\n\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '\nbool LoadConstants() {\n    if (g_k.loaded) return true;\n    uint32_t bits[4];\n    if (!Memory::TryRead32(kZeroAddr, bits[0]) || !Memory::TryRead32(kOneAddr, bits[1]) ||\n        !Memory::TryRead32(kCrossAddr, bits[2]) || !Memory::TryRead32(kMixAddr, bits[3])) {\n        return false;\n',
     '\nbool LoadConstants(uint32_t r2, Constants& k) {\n    uint32_t bits[4], magicHi = 0, magicLo = 0;\n    if (!Memory::TryRead32(r2 + kZeroOffset, bits[0]) || !Memory::TryRead32(r2 + kOneOffset, bits[1]) ||\n        !Memory::TryRead32(r2 + kCrossOffset, bits[2]) || !Memory::TryRead32(r2 + kMixOffset, bits[3]) ||\n        !Memory::TryRead32(r2 + kIntToFloatOffset, magicHi) || !Memory::TryRead32(r2 + kIntToFloatOffset + 4, magicLo)) {\n        return false;\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '    }\n    std::memcpy(&g_k.zero, &bits[0], 4);\n    std::memcpy(&g_k.one, &bits[1], 4);\n    std::memcpy(&g_k.cross, &bits[2], 4);\n    std::memcpy(&g_k.mix, &bits[3], 4);\n    g_k.loaded = true;\n    return true;\n',
     "    }\n    // The guest converts a sample s as (double)(0x43300000 : s ^ 0x80000000) minus this double, then\n    // rounds to single. With CodeWarrior's 2^52 + 2^31 the difference is exactly (double)s, so the\n    // result is (float)s, which is what Run computes; any other value runs the translated original.\n    if (magicHi != 0x43300000u || magicLo != 0x80000000u) return false;\n    std::memcpy(&k.zero, &bits[0], 4);\n    std::memcpy(&k.one, &bits[1], 4);\n    std::memcpy(&k.cross, &bits[2], 4);\n    std::memcpy(&k.mix, &bits[3], 4);\n    return true;\n"),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '    return true;\n}\n\n// Everything one block reads and writes, as host pointers into guest RAM.\n',
     '    return true;\n}\n\n// What the compare mode does with a range: output samples (integers), delay-line samples\n// (floats), or the state struct (indices, lengths, the lowpass memories).\nenum class RangeKind { State, Output, Line };\n\n// Everything one block reads and writes, as host pointers into guest RAM.\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '\n    // For BASARA_REVERB_COMPARE: every range a block may write, with its kind (0 int, 1 float).\n    template <typename F>\n',
     '\n    // For BASARA_REVERB_COMPARE: every range a block may write, with its kind and a name for the log.\n    template <typename F>\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '    void ForEachRange(F&& f) const {\n        f(state, kStateBytes, 2);\n        for (int ch = 0; ch < 3; ++ch) {\n',
     '    void ForEachRange(F&& f) const {\n        f(state, kStateBytes, RangeKind::State, "state", -1, -1);\n        for (int ch = 0; ch < 3; ++ch) {\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '        for (int ch = 0; ch < 3; ++ch) {\n            f(in[ch], kSamplesPerBlock * 4, 0);\n            if (busOut[ch] != nullptr) f(busOut[ch], kSamplesPerBlock * 4, 0);\n            f(early[ch], earlyLen * 4, 1);\n            if (pre[ch] != nullptr) f(pre[ch], preLen * 4, 1);\n            for (int k = 0; k < 3; ++k) f(comb[ch][k], combLen[k] * 4, 1);\n            for (int k = 0; k < 2; ++k) f(ap[ch][k], apLen[k] * 4, 1);\n            f(last[ch], lastLen[ch] * 4, 1);\n        }\n',
     '        for (int ch = 0; ch < 3; ++ch) {\n            f(in[ch], kSamplesPerBlock * 4, RangeKind::Output, "output", ch, -1);\n            if (busOut[ch] != nullptr) f(busOut[ch], kSamplesPerBlock * 4, RangeKind::Output, "bus output", ch, -1);\n            f(early[ch], earlyLen * 4, RangeKind::Line, "early", ch, -1);\n            if (pre[ch] != nullptr) f(pre[ch], preLen * 4, RangeKind::Line, "pre-delay", ch, -1);\n            for (int k = 0; k < 3; ++k) f(comb[ch][k], combLen[k] * 4, RangeKind::Line, "comb", ch, k);\n            for (int k = 0; k < 2; ++k) f(ap[ch][k], apLen[k] * 4, RangeKind::Line, "all-pass", ch, k);\n            f(last[ch], lastLen[ch] * 4, RangeKind::Line, "last all-pass", ch, -1);\n        }\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '// False when anything a block would touch is not plain guest RAM, or an index is out of range: the\n// caller then runs the translated original instead.\nbool Gather(uint32_t r, const uint32_t inGuest[3], Buffers& b) {\n',
     "// False when anything a block would touch is not plain guest RAM, or an index is out of range: the\n// caller then runs the translated original instead. `r` is the state (the guest's r4).\nbool Gather(uint32_t r, const uint32_t inGuest[3], Buffers& b) {\n"),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '\nvoid Run(const Buffers& b) {\n    uint8_t* R = b.state;\n',
     "\n// One block. Each float operation stands for one guest fmuls, fadds or fsubs, in the guest's order\n// and with the guest's operand order (which matters only for NaN payloads); the comments name the\n// guest blocks of func_8055DFF0. The guest re-reads the coefficients, indices and lowpass memories\n// from the state for every sample; nothing in a block writes them but the callback itself, so\n// keeping them in locals reads the same values.\nvoid Run(const Buffers& buffers, const Constants& k) {\n    const Buffers b = buffers;  // a local copy, so the byte stores below cannot alias its pointers\n    uint8_t* R = b.state;\n"),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '    }\n    const float tap[3] = {LoadF(R + 0x20), LoadF(R + 0x24), LoadF(R + 0x28)};\n',
     '    }\n    // loc_8055E070, once a call.\n    const float damping = LoadF(R + 0x108);\n    const float undamped = k.one - damping;          // fsubs f4, f0 (1.0), f1\n    const float cross = k.cross * LoadF(R + 0x134);  // fmuls f5, f5 (0.6), f3\n    const float mix = k.mix * LoadF(R + 0x12C);      // fmuls f6, f2 (0.5), f0\n    const float allpass = LoadF(R + 0xF8);\n    const float tap[3] = {LoadF(R + 0x20), LoadF(R + 0x24), LoadF(R + 0x28)};\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '    const float combCoef[3] = {LoadF(R + 0x8C), LoadF(R + 0x90), LoadF(R + 0x94)};\n    const float allpass = LoadF(R + 0xF8);\n    const float damping = LoadF(R + 0x108), undamped = g_k.one - damping;\n    const float cross = g_k.cross * LoadF(R + 0x134);\n    const float mix = g_k.mix * LoadF(R + 0x12C);\n    const float gain = LoadF(R + 0x140), busGain = LoadF(R + 0x144);\n',
     '    const float combCoef[3] = {LoadF(R + 0x8C), LoadF(R + 0x90), LoadF(R + 0x94)};\n    const float gain = LoadF(R + 0x140), busGain = LoadF(R + 0x144);\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '        for (int ch = 0; ch < 3; ++ch) {\n            uint32_t sample = Load32(b.in[ch] + 4 * i);\n',
     '        for (int ch = 0; ch < 3; ++ch) {\n            // loc_8055E0DC / loc_8055E110: the input plus the bus input (an integer add), converted\n            // through the double magic, which is exactly (float)sample.\n            uint32_t sample = Load32(b.in[ch] + 4 * i);\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '            uint32_t sample = Load32(b.in[ch] + 4 * i);\n            if (b.busIn[ch] != nullptr) sample += Load32(b.busIn[ch] + 4 * i);\n            const float x = static_cast<float>(static_cast<int32_t>(sample));\n',
     '            uint32_t sample = Load32(b.in[ch] + 4 * i);\n            if (b.busIn[ch] != nullptr) sample = sample + Load32(b.busIn[ch] + 4 * i);\n            const float x = static_cast<float>(static_cast<int32_t>(sample));\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '            const float x = static_cast<float>(static_cast<int32_t>(sample));\n            uint8_t* e = b.early[ch];\n',
     "            const float x = static_cast<float>(static_cast<int32_t>(sample));\n            // loc_8055E12C: early reflections. The input replaces the third tap's sample after all\n            // three are read.\n            uint8_t* e = b.early[ch];\n"),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '            uint8_t* e = b.early[ch];\n            const float e0 = LoadF(e + 4 * earlyIdx[0]), e1 = LoadF(e + 4 * earlyIdx[1]), e2 = LoadF(e + 4 * earlyIdx[2]);\n            StoreF(e + 4 * earlyIdx[2], x);\n',
     '            uint8_t* e = b.early[ch];\n            const float e0 = LoadF(e + 4 * earlyIdx[0]);\n            const float e1 = LoadF(e + 4 * earlyIdx[1]);\n            const float e2 = LoadF(e + 4 * earlyIdx[2]);\n            const float p0 = tap[0] * e0;  // fmuls f8, f9, f8\n            const float p1 = tap[1] * e1;  // fmuls f2, f7, f2\n            StoreF(e + 4 * earlyIdx[2], x);\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '            StoreF(e + 4 * earlyIdx[2], x);\n            const float reflections = tap[2] * e2 + (tap[0] * e0 + tap[1] * e1);\n            float delayed = x;\n',
     '            StoreF(e + 4 * earlyIdx[2], x);\n            const float p2 = tap[2] * e2;        // fmuls f7, f10, f9\n            const float p01 = p0 + p1;           // fadds f2, f8, f2\n            const float reflections = p2 + p01;  // fadds f2, f7, f2\n            // loc_8055E184: the pre-delay line, when it has a length (loc_8055E19C otherwise).\n            float delayed = x;\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '            }\n            float acc = g_k.zero;\n            for (int k = 0; k < 3; ++k) {\n                uint8_t* slot = b.comb[ch][k] + 4 * combIdx[k];\n                const float v = LoadF(slot);\n',
     "            }\n            // loc_8055E1A0: three combs, summed from the guest's 0.0 constant (a load, not a literal:\n            // 0.0 + -0.0 is +0.0).\n            float acc = k.zero;\n            for (int c = 0; c < 3; ++c) {\n                uint8_t* slot = b.comb[ch][c] + 4 * combIdx[c];\n                const float v = LoadF(slot);\n"),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '                const float v = LoadF(slot);\n                acc += v;\n                StoreF(slot, delayed + v * combCoef[k]);\n            }\n',
     '                const float v = LoadF(slot);\n                const float fed = v * combCoef[c];  // fmuls f7, f8, f7\n                acc = acc + v;                      // fadds f10, f10, f8\n                StoreF(slot, delayed + fed);        // fadds f7, f9, f7\n            }\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '            }\n            float a = acc;\n',
     '            }\n            // Two all-passes in series, one coefficient.\n            float a = acc;\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '            float a = acc;\n            for (int k = 0; k < 2; ++k) {\n                uint8_t* slot = b.ap[ch][k] + 4 * apIdx[k];\n                const float v = LoadF(slot);\n',
     '            float a = acc;\n            for (int c = 0; c < 2; ++c) {\n                uint8_t* slot = b.ap[ch][c] + 4 * apIdx[c];\n                const float v = LoadF(slot);\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '                const float v = LoadF(slot);\n                const float t = a + v * allpass;\n                StoreF(slot, t);\n',
     '                const float v = LoadF(slot);\n                const float vScaled = v * allpass;  // fmuls f7, f8, f3\n                const float t = a + vScaled;        // fadds f7, f10, f7\n                StoreF(slot, t);\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '                StoreF(slot, t);\n                a = v - t * allpass;\n            }\n',
     '                StoreF(slot, t);\n                const float tScaled = t * allpass;  // fmuls f7, f7, f3\n                a = v - tScaled;                    // fsubs f8, f8, f7\n            }\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '            }\n            lowpass[ch] = undamped * a + damping * lowpass[ch];\n            uint8_t* slot = b.last[ch] + 4 * lastIdx[ch];\n',
     "            }\n            // Damping: a one-pole lowpass on the all-pass output (stored at r9+252).\n            const float damped = damping * lowpass[ch];  // fmuls f7, f1, f7\n            const float kept = undamped * a;             // fmuls f8, f4, f8\n            lowpass[ch] = kept + damped;                 // fadds f9, f8, f7\n            // loc_8055E278: the channel's own all-pass.\n            uint8_t* slot = b.last[ch] + 4 * lastIdx[ch];\n"),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '            const float v = LoadF(slot);\n            const float t = lowpass[ch] + v * allpass;\n            StoreF(slot, t);\n',
     '            const float v = LoadF(slot);\n            const float vScaled = v * allpass;      // fmuls f7, f8, f3\n            const float t = lowpass[ch] + vScaled;  // fadds f7, f9, f7\n            StoreF(slot, t);\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '            StoreF(slot, t);\n            if (++lastIdx[ch] >= b.lastLen[ch]) lastIdx[ch] = 0;\n',
     '            StoreF(slot, t);\n            const float tScaled = t * allpass;  // fmuls f7, f7, f3\n            if (++lastIdx[ch] >= b.lastLen[ch]) lastIdx[ch] = 0;\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '            if (++lastIdx[ch] >= b.lastLen[ch]) lastIdx[ch] = 0;\n            out[ch] = (v - t * allpass) * cross + reflections;\n        }\n',
     '            if (++lastIdx[ch] >= b.lastLen[ch]) lastIdx[ch] = 0;\n            const float tail = v - tScaled;  // fsubs f7, f8, f7\n            // loc_8055E2B0: the crosstalk scale, plus the early reflections.\n            const float scaled = tail * cross;  // fmuls f7, f7, f5\n            out[ch] = scaled + reflections;     // fadds f2, f7, f2\n        }\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '        }\n        const float mixed[3] = {out[0] + (out[1] + out[2]) * mix, out[1] + (out[0] + out[2]) * mix,\n                                out[2] + (out[0] + out[1]) * mix};\n        for (int ch = 0; ch < 3; ++ch) {\n',
     '        }\n        // loc_8055E2DC: each channel plus the other two times the mix scale.\n        const float sum12 = out[1] + out[2];  // fadds f2, f12, f11\n        const float sum02 = out[0] + out[2];  // fadds f7, f10, f11\n        const float mix12 = sum12 * mix;      // fmuls f9, f2, f6\n        const float mix02 = sum02 * mix;      // fmuls f8, f7, f6\n        const float sum01 = out[0] + out[1];  // fadds f13, f10, f12\n        const float mix01 = sum01 * mix;      // fmuls f7, f13, f6\n        const float mixed[3] = {out[0] + mix12,   // fadds f9, f10, f9\n                                out[1] + mix02,   // fadds f8, f12, f8\n                                out[2] + mix01};  // fadds f7, f11, f7\n        // The gains and fctiwz, all three outputs first and then the bus outputs, as the guest\n        // stores them.\n        for (int ch = 0; ch < 3; ++ch) Store32(b.in[ch] + 4 * i, ToInt(mixed[ch] * gain));\n        for (int ch = 0; ch < 3; ++ch) {\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '        for (int ch = 0; ch < 3; ++ch) {\n            Store32(b.in[ch] + 4 * i, static_cast<uint32_t>(ToInt(mixed[ch] * gain)));\n            if (b.busOut[ch] != nullptr) Store32(b.busOut[ch] + 4 * i, static_cast<uint32_t>(ToInt(mixed[ch] * busGain)));\n        }\n',
     '        for (int ch = 0; ch < 3; ++ch) {\n            if (b.busOut[ch] != nullptr) Store32(b.busOut[ch] + 4 * i, ToInt(mixed[ch] * busGain));\n        }\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '        }\n        for (int k = 0; k < 3; ++k) {\n            if (++earlyIdx[k] >= b.earlyLen) earlyIdx[k] = 0;\n            if (++combIdx[k] >= b.combLen[k]) combIdx[k] = 0;\n        }\n',
     '        }\n        // loc_8055E3E4..loc_8055E4F0: every index steps and wraps at its length.\n        for (int c = 0; c < 3; ++c) {\n            if (++earlyIdx[c] >= b.earlyLen) earlyIdx[c] = 0;\n            if (++combIdx[c] >= b.combLen[c]) combIdx[c] = 0;\n        }\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '        if (b.preLen != 0 && ++preIdx >= b.preLen) preIdx = 0;\n        for (int k = 0; k < 2; ++k) {\n            if (++apIdx[k] >= b.apLen[k]) apIdx[k] = 0;\n        }\n',
     '        if (b.preLen != 0 && ++preIdx >= b.preLen) preIdx = 0;\n        for (int c = 0; c < 2; ++c) {\n            if (++apIdx[c] >= b.apLen[c]) apIdx[c] = 0;\n        }\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '\n    for (int k = 0; k < 3; ++k) {\n        Store32(R + 0x0C + 4 * k, earlyIdx[k]);\n        Store32(R + 0x68 + 4 * k, combIdx[k]);\n    }\n',
     '\n    for (int c = 0; c < 3; ++c) {\n        Store32(R + 0x0C + 4 * c, earlyIdx[c]);\n        Store32(R + 0x68 + 4 * c, combIdx[c]);\n    }\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '\n// BASARA_REVERB_COMPARE: run the native block on a snapshot, put the snapshot back, run the\n// translated one, and log the largest differences (outputs in sample units, state relative).\nvoid Compare(const Buffers& b, CpuContext* ctx) {\n    std::vector<std::vector<uint8_t>> before, native;\n    b.ForEachRange([&](uint8_t* p, uint32_t n, int) { before.emplace_back(p, p + n); });\n    Run(b);\n    b.ForEachRange([&](uint8_t* p, uint32_t n, int) { native.emplace_back(p, p + n); });\n    size_t i = 0;\n    b.ForEachRange([&](uint8_t* p, uint32_t n, int) { std::memcpy(p, before[i++].data(), n); });\n    func_8026C210(ctx);\n    static double s_maxOut = 0, s_maxState = 0;\n    static uint32_t s_blocks = 0, s_indexMismatches = 0;\n    i = 0;\n    b.ForEachRange([&](uint8_t* p, uint32_t n, int kind) {\n        const std::vector<uint8_t>& mine = native[i++];\n        for (uint32_t o = 0; o + 4 <= n; o += 4) {\n',
     '\nbool g_compare = false;\n\n// BASARA_REVERB_COMPARE: both versions on every block from the same input. The native block runs\n// first on the live data and its result is copied aside; the input is put back, the translated\n// original runs, and its result is the one the game keeps. Every word either version may write is\n// then compared bit for bit, so a single differing rounding shows, and the next block starts again\n// from the translated result (a difference never carries over into the next comparison).\nusing Clock = std::chrono::steady_clock;\n\nstruct CompareStats {\n    Clock::time_point windowStart{};\n    uint32_t blocks = 0, fallbacks = 0;\n    uint64_t outputWords = 0, outputDiffs = 0, lineDiffs = 0, stateDiffs = 0;\n    double largestOutputDiff = 0;\n    uint64_t nativeNanos = 0, translatedNanos = 0;\n    uint64_t totalBlocks = 0, totalDiffBlocks = 0;\n    uint32_t detailsLogged = 0;\n};\nCompareStats g_stats;\nstd::vector<uint8_t> g_before, g_native;\n\n// One line a second. The times are rough: the translated run finds the data in the cache after\n// the snapshot copies, the native one does not.\nvoid LogCompareWindow() {\n    const Clock::time_point now = Clock::now();\n    const double seconds = std::chrono::duration<double>(now - g_stats.windowStart).count();\n    if (seconds < 1.0) return;\n    if (g_stats.blocks + g_stats.fallbacks != 0) {\n        const bool same = g_stats.outputDiffs == 0 && g_stats.lineDiffs == 0 && g_stats.stateDiffs == 0;\n        const double perBlock = g_stats.blocks != 0 ? 1e-3 / g_stats.blocks : 0.0;\n        RT_LOGF(RT_TAG_AUDIO,\n                "reverb compare: %.1f s, %u blocks (%u ran only the translated original): %llu of %llu "\n                "output samples differ (largest by %.0f), %llu delay-line and %llu state words differ: %s "\n                "(%llu of %llu blocks differed since start); native %.1f us, translated %.1f us a block\\n",\n                seconds, g_stats.blocks, g_stats.fallbacks, static_cast<unsigned long long>(g_stats.outputDiffs),\n                static_cast<unsigned long long>(g_stats.outputWords), g_stats.largestOutputDiff,\n                static_cast<unsigned long long>(g_stats.lineDiffs), static_cast<unsigned long long>(g_stats.stateDiffs),\n                same ? "bit-identical" : "DIFFERENT", static_cast<unsigned long long>(g_stats.totalDiffBlocks),\n                static_cast<unsigned long long>(g_stats.totalBlocks), g_stats.nativeNanos * perBlock,\n                g_stats.translatedNanos * perBlock);\n    }\n    const uint64_t totalBlocks = g_stats.totalBlocks, totalDiffBlocks = g_stats.totalDiffBlocks;\n    const uint32_t detailsLogged = g_stats.detailsLogged;\n    g_stats = CompareStats{};\n    g_stats.windowStart = now;\n    g_stats.totalBlocks = totalBlocks;\n    g_stats.totalDiffBlocks = totalDiffBlocks;\n    g_stats.detailsLogged = detailsLogged;\n}\n\nvoid Compare(const Buffers& b, const Constants& k, CpuContext* ctx) {\n    size_t total = 0;\n    b.ForEachRange([&](uint8_t*, uint32_t n, RangeKind, const char*, int, int) { total += n; });\n    g_before.resize(total);\n    g_native.resize(total);\n    size_t at = 0;\n    b.ForEachRange([&](uint8_t* p, uint32_t n, RangeKind, const char*, int, int) {\n        std::memcpy(g_before.data() + at, p, n);\n        at += n;\n    });\n    const Clock::time_point nativeStart = Clock::now();\n    Run(b, k);\n    const Clock::time_point nativeEnd = Clock::now();\n    at = 0;\n    b.ForEachRange([&](uint8_t* p, uint32_t n, RangeKind, const char*, int, int) {\n        std::memcpy(g_native.data() + at, p, n);\n        std::memcpy(p, g_before.data() + at, n);\n        at += n;\n    });\n    const Clock::time_point translatedStart = Clock::now();\n    func_8055DFF0(ctx);\n    const Clock::time_point translatedEnd = Clock::now();\n\n    at = 0;\n    bool differed = false;\n    b.ForEachRange([&](uint8_t* p, uint32_t n, RangeKind kind, const char* name, int ch, int index) {\n        const uint8_t* mine = g_native.data() + at;\n        at += n;\n        if (kind == RangeKind::Output) g_stats.outputWords += n / 4;\n        if (std::memcmp(p, mine, n) == 0) return;\n        for (uint32_t o = 0; o + 4 <= n; o += 4) {\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '        for (uint32_t o = 0; o + 4 <= n; o += 4) {\n            if (kind == 0) {\n                const double d = std::fabs(double(int32_t(Load32(p + o))) - double(int32_t(Load32(mine.data() + o))));\n                s_maxOut = std::max(s_maxOut, d);\n            } else if (kind == 1 || (kind == 2 && (o == 0xFC || o == 0x100 || o == 0x104))) {\n                const float a = LoadF(p + o), c = LoadF(mine.data() + o);\n                const double scale = std::max(1.0, double(std::fabs(a)));\n                s_maxState = std::max(s_maxState, std::fabs(double(a) - double(c)) / scale);\n            } else if (Load32(p + o) != Load32(mine.data() + o)) {\n                ++s_indexMismatches;  // the indices and lengths must agree exactly\n            }\n',
     '        for (uint32_t o = 0; o + 4 <= n; o += 4) {\n            const uint32_t translated = Load32(p + o), native = Load32(mine + o);\n            if (translated == native) continue;\n            differed = true;\n            if (kind == RangeKind::Output) {\n                ++g_stats.outputDiffs;\n                const double d = std::fabs(double(int32_t(translated)) - double(int32_t(native)));\n                g_stats.largestOutputDiff = std::max(g_stats.largestOutputDiff, d);\n            } else if (kind == RangeKind::Line) {\n                ++g_stats.lineDiffs;\n            } else {\n                ++g_stats.stateDiffs;\n            }\n            // The first few differences in full, to find the operation that rounds differently.\n            if (g_stats.detailsLogged < 8) {\n                ++g_stats.detailsLogged;\n                char where[48];\n                if (ch < 0) {\n                    std::snprintf(where, sizeof(where), "%s +0x%X", name, o);\n                } else if (index < 0) {\n                    std::snprintf(where, sizeof(where), "%s, channel %d, word %u", name, ch, o / 4);\n                } else {\n                    std::snprintf(where, sizeof(where), "%s %d, channel %d, word %u", name, index, ch, o / 4);\n                }\n                RT_LOGF(RT_TAG_AUDIO, "reverb compare: block %llu, %s: translated 0x%08X, native 0x%08X\\n",\n                        static_cast<unsigned long long>(g_stats.totalBlocks), where, translated, native);\n            }\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '    });\n    if (++s_blocks % 2000 == 0) {\n        RT_LOGF(RT_TAG_RUNTIME,\n                "reverb compare: %u blocks, largest output difference %.0f (of +-8388608), state %.2e, "\n                "index mismatches %u\\n",\n                s_blocks, s_maxOut, s_maxState, s_indexMismatches);\n        s_maxOut = s_maxState = 0;\n    }\n',
     '    });\n    ++g_stats.blocks;\n    ++g_stats.totalBlocks;\n    if (differed) ++g_stats.totalDiffBlocks;\n    g_stats.nativeNanos += static_cast<uint64_t>(\n        std::chrono::duration_cast<std::chrono::nanoseconds>(nativeEnd - nativeStart).count());\n    g_stats.translatedNanos += static_cast<uint64_t>(\n        std::chrono::duration_cast<std::chrono::nanoseconds>(translatedEnd - translatedStart).count());\n    LogCompareWindow();\n}\n\n// The translated original, for a block the native code does not take.\nvoid RunTranslated(CpuContext* ctx, const char* why) {\n    func_8055DFF0(ctx);\n    if (g_compare) {\n        ++g_stats.fallbacks;\n        LogCompareWindow();\n        return;\n    }\n    static bool s_logged = false;\n    if (!s_logged) {\n        s_logged = true;\n        RT_LOGF(RT_TAG_AUDIO, "reverb: a block ran the translated original (%s); logged once\\n", why);\n    }\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '\n// FxReverbHi::UpdateBuffer(this, channels, buffers, size, format, sampleRate, outputMode): runs the\n// reverb on the three aux buffers unless the effect is off or the output is Dolby Pro Logic II (2).\nvoid UpdateBuffer(CpuContext* ctx) {\n    static const bool compare = std::getenv("BASARA_REVERB_COMPARE") != nullptr;\n    const uint32_t self = ctx->gpr[3], buffers = ctx->gpr[5], outputMode = ctx->gpr[8];\n    uint32_t active = 0, in[3] = {};\n    if (!Memory::TryRead32(self + 0xC, active) || !Memory::TryRead32(buffers, in[0]) ||\n        !Memory::TryRead32(buffers + 4, in[1]) || !Memory::TryRead32(buffers + 8, in[2]) || !LoadConstants()) {\n        func_8026C210(ctx);\n        return;\n',
     '\n// The callback: r3 = AXFX_BUFFERUPDATE (the left, right and surround aux buffers), r4 = the\n// AXFX_REVERBHI_EXP state the game registered with it, r2 = the SDA2 base. It writes no guest\n// register; the caller of an aux callback expects none back.\nvoid ExpCallback(CpuContext* ctx) {\n    const uint32_t update = ctx->gpr[3], state = ctx->gpr[4];\n    uint32_t flags = 0;\n    if (!Memory::TryRead32(state + kFlagsOffset, flags)) {\n        RunTranslated(ctx, "the state is not in guest RAM");\n        return;\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '    }\n    if ((active >> 24) == 0 || outputMode == 2) return;\n    uint32_t flags = 0;\n    if (!Memory::TryRead32(self + 0x44 + 0x10C, flags)) {\n        func_8026C210(ctx);\n        return;\n',
     "    }\n    // loc_8055E00C: a non-zero flag word (the effect was just set up or switched) skips the block\n    // and clears its bit 1. This is the guest's only early return.\n    if (flags != 0) {\n        Memory::Write32(state + kFlagsOffset, flags & ~2u);\n        return;\n"),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '    }\n    if (flags != 0) {\n        Memory::Write32(self + 0x44 + 0x10C, flags & ~2u);  // the effect was just switched: skip a block\n        return;\n',
     '    }\n    uint32_t in[3] = {};\n    if (!Memory::TryRead32(update, in[0]) || !Memory::TryRead32(update + 4, in[1]) ||\n        !Memory::TryRead32(update + 8, in[2])) {\n        RunTranslated(ctx, "the buffer list is not in guest RAM");\n        return;\n    }\n    Constants k;\n    if (!LoadConstants(ctx->gpr[2], k)) {\n        RunTranslated(ctx, "unexpected .sdata2 constants");\n        return;\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '    Buffers b;\n    if (!Gather(self + 0x44, in, b)) {\n        func_8026C210(ctx);  // not plain RAM somewhere: the translated original handles it\n        return;\n',
     '    Buffers b;\n    if (!Gather(state, in, b)) {\n        RunTranslated(ctx, "a buffer outside plain guest RAM or an index out of range");\n        return;\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '    }\n    if (compare) {\n        Compare(b, ctx);\n        return;\n',
     '    }\n    if (g_compare) {\n        Compare(b, k, ctx);\n        return;\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '    }\n    Run(b);\n}\n',
     '    }\n    Run(b, k);\n}\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '\nconst RawDispatchRecord kRecord{kUpdateBuffer, &UpdateBuffer, 0, false};\n\n',
     '\n// The dispatch properties the generated indirect dispatch table gives both translated entries: no\n// non-volatile FPR or GPR guard.\nconst RawDispatchRecord kThunkRecord{kCallbackThunk, &ExpCallback, 0, false};\nconst RawDispatchRecord kCallbackRecord{kCallback, &ExpCallback, 0, false};\n\nbool EnvIsOne(const char* name) {\n    const char* value = std::getenv(name);\n    return value != nullptr && std::strcmp(value, "1") == 0;\n}\n\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     'void Install() {\n    if (DetClock::Enabled() || std::getenv("BASARA_NO_COUCH_FASTPATHS") != nullptr) {\n        return;  // lockstep play keeps the translated, bit-exact reverb (and the switch, for A/B tests)\n    }\n',
     'void Install() {\n    // Read once, at startup: the choice holds for the whole run.\n    const bool native = EnvIsOne("BASARA_REVERB_NATIVE");\n    const bool compare = EnvIsOne("BASARA_REVERB_COMPARE");\n    if (!native && !compare) {\n        RT_LOGF(RT_TAG_AUDIO, "reverb: translated (the game\'s own AXFXReverbHiExpCallback, func_8055DFF0)\\n");\n        return;\n    }\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '    }\n    TranslatedFunctionRegistry::SetRuntimeRedirect(&kRecord);\n    RT_LOGF(RT_TAG_RUNTIME, "audio: native FxReverbHi (couch play)\\n");\n}\n',
     '    }\n    // Network play compares slices of guest memory between the devices every frame. Until the\n    // native reverb is shown bit-identical on the phones, a session keeps the translated one. The\n    // compare mode keeps the translated result, so it may run.\n    if (!compare && NetplaySession::Active()) {\n        RT_LOGF(RT_TAG_AUDIO, "reverb: translated (network play keeps the game\'s own; BASARA_REVERB_NATIVE=1 ignored)\\n");\n        return;\n    }\n    g_compare = compare;\n    g_stats.windowStart = Clock::now();\n    // A redirect is consulted on an indirect-dispatch memo miss only, so it costs nothing a call;\n    // installed here, before any guest code runs, it is in place before the first lookup fills the\n    // memo for these addresses.\n    TranslatedFunctionRegistry::SetRuntimeRedirect(&kThunkRecord);\n    TranslatedFunctionRegistry::SetRuntimeRedirect(&kCallbackRecord);\n    if (compare) {\n        RT_LOGF(RT_TAG_AUDIO, "reverb: compare (native and translated on every block from the same input, the "\n                              "translated result kept; a line a second)\\n");\n    } else {\n        RT_LOGF(RT_TAG_AUDIO, "reverb: native (AXFX ReverbHi in host float math; BASARA_REVERB_NATIVE=1)\\n");\n    }\n}\n'),
    # 1.0.7 M1: native AXFX ReverbHi for Utage (entry 0x8055DBB0/0x8055DFF0 via runtime redirects, constants from r2,
    # bit-exact; BASARA_REVERB_NATIVE=1 to use it, BASARA_REVERB_COMPARE=1 to check it against the game's own).
    ('src/hle/audio/axfx_reverb_native.h',
     "\n// A native FxReverbHi::UpdateBuffer for couch play (axfx_reverb_native.cpp). Install, once at\n// startup after lockstep (LAN) mode is decided, routes the game's calls to it; in lockstep play it\n// does nothing and the translated, bit-exact reverb runs.\nnamespace AxfxReverbNative {\n",
     "\n// A native AXFX ReverbHi for Utage (axfx_reverb_native.cpp). Install, once at startup after network\n// play is decided and before guest code runs, routes the game's reverb callback to it when env.txt\n// asks for it (BASARA_REVERB_NATIVE=1, or BASARA_REVERB_COMPARE=1 to run both and compare them);\n// otherwise it changes nothing and the game's own translated reverb runs.\nnamespace AxfxReverbNative {\n"),
    # 1.0.7 M1: native AXFX ReverbHi for Utage (entry 0x8055DBB0/0x8055DFF0 via runtime redirects, constants from r2,
    # bit-exact; BASARA_REVERB_NATIVE=1 to use it, BASARA_REVERB_COMPARE=1 to check it against the game's own).
    ('src/main.cpp',
     '        GxGuestWrite::InstallAuroraHooks();\n        // AxfxReverbNative::Install(): NSMBW nw4r FxReverbHi at 0x8026C210; Basara has none.\n        DisplaySettings::OnFrameBoundary(auroraInfo.windowSize.native_fb_width,\n',
     '        GxGuestWrite::InstallAuroraHooks();\n        // The native AXFX reverb when env.txt asks for it (BASARA_REVERB_NATIVE=1): after the network\n        // session is decided, before any guest code fills the indirect-dispatch memo.\n        AxfxReverbNative::Install();\n        DisplaySettings::OnFrameBoundary(auroraInfo.windowSize.native_fb_width,\n'),
    # 1.0.7: the native reverb is on unless BASARA_REVERB_NATIVE=0 (bit-identical on a Poco X6: 83,270 blocks, 0 differences).
    ('src/hle/audio/axfx_reverb_native.cpp',
     "//\n// BASARA_REVERB_NATIVE=1 (env.txt) runs this one. Anything else, or nothing, keeps the game's own\n// translated reverb and installs nothing, so the switch costs nothing when it is off.\n// BASARA_REVERB_COMPARE=1 runs both on every block from the same input, keeps the translated\n",
     "//\n// This one runs unless BASARA_REVERB_NATIVE=0 (env.txt), which keeps the game's own translated\n// reverb and installs nothing. It was off by default until a phone showed it bit-identical: 83,270\n// blocks with BASARA_REVERB_COMPARE on a Poco X6 (1.0.7-dev3), 0 samples, delay-line or state words\n// differing.\n// BASARA_REVERB_COMPARE=1 runs both on every block from the same input, keeps the translated\n"),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '\n} // namespace\n',
     '\nbool EnvIsZero(const char* name) {\n    const char* value = std::getenv(name);\n    return value != nullptr && std::strcmp(value, "0") == 0;\n}\n\n} // namespace\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '    // Read once, at startup: the choice holds for the whole run.\n    const bool native = EnvIsOne("BASARA_REVERB_NATIVE");\n    const bool compare = EnvIsOne("BASARA_REVERB_COMPARE");\n',
     '    // Read once, at startup: the choice holds for the whole run.\n    const bool native = !EnvIsZero("BASARA_REVERB_NATIVE");\n    const bool compare = EnvIsOne("BASARA_REVERB_COMPARE");\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '    if (!native && !compare) {\n        RT_LOGF(RT_TAG_AUDIO, "reverb: translated (the game\'s own AXFXReverbHiExpCallback, func_8055DFF0)\\n");\n        return;\n',
     '    if (!native && !compare) {\n        RT_LOGF(RT_TAG_AUDIO, "reverb: translated (the game\'s own AXFXReverbHiExpCallback, func_8055DFF0; "\n                              "BASARA_REVERB_NATIVE=0)\\n");\n        return;\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '    if (!compare && NetplaySession::Active()) {\n        RT_LOGF(RT_TAG_AUDIO, "reverb: translated (network play keeps the game\'s own; BASARA_REVERB_NATIVE=1 ignored)\\n");\n        return;\n',
     '    if (!compare && NetplaySession::Active()) {\n        RT_LOGF(RT_TAG_AUDIO, "reverb: translated (network play keeps the game\'s own)\\n");\n        return;\n'),
    ('src/hle/audio/axfx_reverb_native.cpp',
     '    } else {\n        RT_LOGF(RT_TAG_AUDIO, "reverb: native (AXFX ReverbHi in host float math; BASARA_REVERB_NATIVE=1)\\n");\n    }\n',
     '    } else {\n        RT_LOGF(RT_TAG_AUDIO, "reverb: native (AXFX ReverbHi in host float math; BASARA_REVERB_NATIVE=0 turns it off)\\n");\n    }\n'),
    # 1.0.7: Fill's Hor+ (real_widescreen) and proportional HUD (fill_2d) come from Config.toml, written by the app's
    # Widescreen 3D and Proportional HUD switches; BASARA_WIDE_GUEST / BASARA_FILL_2D still force them.
    ('include/runtime_config.h',
     '    std::optional<bool> realWidescreen;  // Basara: [video] real_widescreen, Hor+ instead of stretching 4:3\n    std::optional<bool> thermalControl;  // lower the render lines while the phone runs hot (thermal.h)\n',
     "    std::optional<bool> realWidescreen;  // Basara: [video] real_widescreen, Hor+ instead of stretching 4:3\n    std::optional<bool> fill2D;          // Basara: [video] fill_2d, Fill keeps the HUD's 16:9 shape in the middle\n    std::optional<bool> thermalControl;  // lower the render lines while the phone runs hot (thermal.h)\n"),
    ('include/runtime_config.h',
     '    config.realWidescreen = FindConfigValue<bool>(document, "video", "real_widescreen");\n    config.dynamicResolution = FindConfigValue<bool>(document, "video", "dynamic_resolution");\n',
     '    config.realWidescreen = FindConfigValue<bool>(document, "video", "real_widescreen");\n    config.fill2D = FindConfigValue<bool>(document, "video", "fill_2d");\n    config.dynamicResolution = FindConfigValue<bool>(document, "video", "dynamic_resolution");\n'),
    ('include/runtime_config.h',
     "// Hor+ widescreen widens the game's own camera, so it also wakes the enemies at the sides: more\n// work on the game thread, and players heard the sound break up. Off (the default) stretches the\n// 4:3 picture as 1.0 did. BASARA_WIDE_GUEST=1/0 forces it.\ninline bool RealWidescreen() {\n",
     "// Hor+ widescreen widens the game's own camera, so it also wakes the enemies at the sides: more\n// work on the game thread (1.0 players heard the sound break up). Off stretches the picture as 1.0\n// did. The Android app writes it (Widescreen 3D, on unless a Low-End preset is); BASARA_WIDE_GUEST=1/0\n// forces it.\ninline bool RealWidescreen() {\n"),
    ('include/runtime_config.h',
     '    return Get().realWidescreen.value_or(false);\n}\n',
     '    return Get().realWidescreen.value_or(false);\n}\n\n// Fill keeps 2D (HUD, text, menus) in its 16:9 shape in the middle instead of stretching it to the\n// edges, as Dolphin shows it. The Android app writes it (Proportional HUD); BASARA_FILL_2D=1/0\n// forces it.\ninline bool Fill2D() {\n    if (const char* env = std::getenv("BASARA_FILL_2D"); env && *env) return *env == \'1\';\n    return Get().fill2D.value_or(false);\n}\n'),
    # 1.0.7: Fill's Hor+ (real_widescreen) and proportional HUD (fill_2d) come from Config.toml, written by the app's
    # Widescreen 3D and Proportional HUD switches; BASARA_WIDE_GUEST / BASARA_FILL_2D still force them.
    ('src/display_settings.cpp',
     "\n// Real widescreen (Hor+, 1.1) only when Config.toml real_widescreen asks (BASARA_WIDE_GUEST). Off,\n// the default: 16:9 and Fill stretch the 4:3 picture as 1.0 did, without the extra enemies the wider\n// camera wakes (the sound broke up on slower phones). Network play always uses it: the camera's width decides which enemies wake.\nbool RealWidescreen() {\n",
     "\n// Real widescreen (Hor+, 1.1) when Config.toml real_widescreen asks (BASARA_WIDE_GUEST): the Android\n// app's Widescreen 3D, on unless a Low-End preset is. Off: 16:9 and Fill stretch the 4:3 picture as\n// 1.0 did, without the extra enemies the wider camera wakes (the sound broke up on slower phones). Network play always uses it: the camera's width decides which enemies wake.\nbool RealWidescreen() {\n"),
    ('src/display_settings.cpp',
     '        : aspect == kAspect16x9 ? kRatio16x9 : 0.0f);\n    // BASARA_FILL_2D=1 (test): 2D (HUD, text, menus) keeps its 16:9 shape in the middle instead of\n    // stretching to the edges. Off: players found the narrowed HUD and the bars in menus worse.\n    static const bool s_fill2D = [] {\n        const char* v = std::getenv("BASARA_FILL_2D");\n        return v && *v == \'1\';\n    }();\n    AuroraSetFill2D(fitted && s_fill2D);\n',
     "        : aspect == kAspect16x9 ? kRatio16x9 : 0.0f);\n    // Proportional HUD (Config.toml fill_2d, BASARA_FILL_2D): 2D (HUD, text, menus) keeps its 16:9\n    // shape in the middle instead of stretching to the edges, as Dolphin shows it. It was a test\n    // switch while players found the narrowed HUD worse; with Hor+ it matches Dolphin's proportions.\n    static const bool s_fill2D = RuntimeConfigFile::Fill2D();\n    AuroraSetFill2D(fitted && s_fill2D);\n"),
    # 1.0.7: dynamic resolution under the 30 FPS Lock steps down only when frames come late
    # (wall time per window); a GPU that fills the period no longer blocks steps up.
    ('src/display_settings.cpp',
     '#include "hle_stubs.h"\n\n',
     '#include "hle_stubs.h"\n#include "host_suspend.h"\n\n'),
    ('src/display_settings.cpp',
     '#include <atomic>\n#include <mutex>\n',
     '#include <atomic>\n#include <chrono>\n#include <mutex>\n'),
    ('src/display_settings.cpp',
     'AuroraFrameWorkerTotals g_dynLast{};\n\n',
     "AuroraFrameWorkerTotals g_dynLast{};\n// Under the 30 FPS Lock the GPU timestamps fill the frame period at any resolution (an OPPO A18, Mali-G52\n// MC2: 29.9 ms a frame at 1128x504 and at 967x432, the clock lowered to fit), so the GPU time alone took\n// a steady 30 fps down a step after another. There a step down also needs frames that came late, from\n// the window's wall time: kDynWindowFrames game frames in that many seconds, the background left out.\nstd::chrono::steady_clock::time_point g_dynWindowStart{};\nuint64_t g_dynWindowPaused = 0;               // HostSuspend::PausedNanoseconds() at g_dynWindowStart\nconstexpr double kDynLockMissFps = 28.5;      // under the lock, a window this slow missed frames\nconstexpr double kDynLockHoldFps = 29.5;      // ...and this fast held every one\n\n"),
    ('src/display_settings.cpp',
     '        g_dynSkipWindow = true;  // the worker totals since now are stale when this wakes up\n        return false;\n',
     '        g_dynSkipWindow = true;  // the worker totals since now are stale when this wakes up\n        g_dynWindowStart = {};\n        return false;\n'),
    ('src/display_settings.cpp',
     '        g_dynFrames = 0;\n        RT_LOGF(RT_TAG_VI, "dynamic resolution: %.0f%% -> %.0f%% (cool again)\\n", kDynSteps[g_dynStep] * 100.0f,\n',
     '        g_dynFrames = 0;\n        g_dynWindowStart = {};\n        RT_LOGF(RT_TAG_VI, "dynamic resolution: %.0f%% -> %.0f%% (cool again)\\n", kDynSteps[g_dynStep] * 100.0f,\n'),
    ('src/display_settings.cpp',
     '    g_dynFrames = 0;\n    if (g_dynSinceUp < (1 << 20)) {\n',
     '    g_dynFrames = 0;\n    // Frames a second over the window (unknown, -1, for the first one).\n    const auto windowNow = std::chrono::steady_clock::now();\n    const uint64_t pausedNow = HostSuspend::PausedNanoseconds();\n    double fps = -1.0;\n    if (g_dynWindowStart != std::chrono::steady_clock::time_point{}) {\n        const double secs = std::chrono::duration<double>(windowNow - g_dynWindowStart).count() -\n                            static_cast<double>(pausedNow - g_dynWindowPaused) / 1e9;\n        if (secs > 0.1) fps = kDynWindowFrames / secs;\n    }\n    g_dynWindowStart = windowNow;\n    g_dynWindowPaused = pausedNow;\n    if (g_dynSinceUp < (1 << 20)) {\n'),
    ('src/display_settings.cpp',
     '    const double budget = BasaraFrameskip_Mode() == 2 ? 2.0 : 1.0;\n    static const bool s_cycleTest = [] {\n',
     '    const double budget = BasaraFrameskip_Mode() == 2 ? 2.0 : 1.0;\n    const bool locked30 = budget == 2.0;\n    const bool missed = (fps > 0.0 && fps < kDynLockMissFps) || dropped > 0 || waitMs > kDynDownWaitMs;\n    static const bool s_cycleTest = [] {\n'),
    ('src/display_settings.cpp',
     '        step += s_dir;\n    } else if (dynamic && (busyMs > kDynDownBusyMs * budget || gpuMs > kDynDownGpuMs * budget ||\n                           (waitMs > kDynDownWaitMs && busyMs > kDynDownWaitBusyMs * budget))) {\n        g_dynCalm = 0;\n',
     '        step += s_dir;\n    } else if (dynamic &&\n               (busyMs > kDynDownBusyMs * budget || gpuMs > kDynDownGpuMs * budget ||\n                (waitMs > kDynDownWaitMs && busyMs > kDynDownWaitBusyMs * budget)) &&\n               (!locked30 || missed)) {\n        g_dynCalm = 0;\n'),
    ('src/display_settings.cpp',
     '        const double predictedGpu = gpuMs * ratio;\n        const bool fits = predicted < kDynUpBusyMs * budget && predictedGpu < kDynUpGpuMs * budget;\n        if (fits && ++g_dynCalm >= g_dynUpNeed) {\n',
     '        const double predictedGpu = gpuMs * ratio;\n        bool fits = predicted < kDynUpBusyMs * budget && predictedGpu < kDynUpGpuMs * budget;\n        // Under the lock a GPU that fills the frame period reads near it at any resolution, so its\n        // prediction never fits: with every frame on time, step up anyway. A step up that does not\n        // hold is a bounce and doubles the calm windows needed (g_dynUpNeed).\n        if (!fits && locked30 && predicted < kDynUpBusyMs * budget && fps >= kDynLockHoldFps && waitMs < 1.0 &&\n            dropped == 0) {\n            fits = true;\n        }\n        if (fits && ++g_dynCalm >= g_dynUpNeed) {\n'),
    ('src/display_settings.cpp',
     '            "dynamic resolution: %.0f%% -> %.0f%% (worker %.2f ms a cycle, gpu %.2f ms a frame, game waited %.2f ms a "\n            "frame%s)\\n",\n            kDynSteps[g_dynStep] * 100.0f, kDynSteps[step] * 100.0f, busyMs, gpuMs, waitMs, reason);\n    g_dynStep = step;\n',
     '            "dynamic resolution: %.0f%% -> %.0f%% (worker %.2f ms a cycle, gpu %.2f ms a frame, game waited %.2f ms a "\n            "frame, prepare %.2f ms, %llu dropped, %.1f fps%s)\\n",\n            kDynSteps[g_dynStep] * 100.0f, kDynSteps[step] * 100.0f, busyMs, gpuMs, waitMs, prepareMs,\n            static_cast<unsigned long long>(dropped), fps, reason);\n    g_dynStep = step;\n'),
    # 1.0.7: BasaraFrameskip_Mode reports Thermal Control's 30 FPS lock too (DRS budget).
    ('src/hle/basara_frameskip.cpp',
     '    }\n}\n\nint BasaraFrameskip_Mode() {\n    return Mode();\n}\n',
     '    }\n}\n'),
    ('src/hle/basara_frameskip.cpp',
     '    return g_utageThermalLock ? 2 : mode;\n}\n',
     "    return g_utageThermalLock ? 2 : mode;\n}\n\n// The mode in use: the player's, or 30 FPS Lock while Thermal Control holds it there (dynamic\n// resolution's budget, which kept the 60 fps thresholds through a thermal lock).\nint BasaraFrameskip_Mode() {\n    return g_utageThermalLock ? 2 : Mode();\n}\n"),
    # 1.0.7: the graphics backend line names the renderer that draws (OpenGL ES read as vulkan).
    ('src/main.cpp',
     '        } else {\n            RT_LOG(RT_TAG_RUNTIME) << "graphics backend: " << backendDisplayName(auroraInfo.backend)\n',
     '        } else {\n            // The API asked for, and what draws: a GPU that gets Dawn\'s OpenGL ES still reports Vulkan here.\n            RT_LOG(RT_TAG_RUNTIME) << "graphics backend: " << backendDisplayName(auroraInfo.backend)\n'),
    ('src/main.cpp',
     '            RT_LOG(RT_TAG_RUNTIME) << "graphics backend: " << backendDisplayName(auroraInfo.backend)\n                      << std::endl;\n        }\n',
     '            RT_LOG(RT_TAG_RUNTIME) << "graphics backend: " << backendDisplayName(auroraInfo.backend)\n                      << " (renderer " << aurora_renderer_name() << ")" << std::endl;\n        }\n'),
    # 1.0.7: NandPendingCallbackCount for the pause dump.
    ('src/hle/storage/nand_async.cpp',
     '    InvokeNandCallback(callbackPtr, result, callbackArg);\n}\n',
     "    InvokeNandCallback(callbackPtr, result, callbackArg);\n}\n\n// Guest completion callbacks queued and not yet run (host_suspend.cpp's pause dump).\nsize_t NandPendingCallbackCount() {\n    std::lock_guard<std::mutex> lock(g_pendingNandCallbackMutex);\n    return g_pendingNandCallbacks.size();\n}\n"),
    # 1.0.7: guest threads and pending NAND callbacks logged at a pause after 30 s (issue #3).
    ('src/host_suspend.cpp',
     '#include <thread>\n\n',
     '#include <thread>\n#include <sstream>\n\n#include "fiber_manager.h"\n\nsize_t NandPendingCallbackCount();  // hle/storage/nand_async.cpp\n\n'),
    ('src/host_suspend.cpp',
     '    }\n}\n',
     '    }\n}\n\n// Where the guest stood when the app left the screen, in the log: a game frozen while it still draws\n// (a Penyatuan Negeri map left on the light of a picked area, GitHub issue #3) is paused by the player\n// on the way to Share Log, and the stall watchdog only looks at the first 20 s. Every guest thread is\n// parked here (the game thread is in OnRetrace), so the dump only reads. Twice a run at most, after 30 s.\nvoid LogGuestStateAtPause() {\n    static const Clock::time_point s_start = Clock::now();\n    static int s_dumps = 0;\n    if (s_dumps >= 2 || Clock::now() - s_start < std::chrono::seconds(30)) {\n        return;\n    }\n    ++s_dumps;\n    std::ostringstream dump;\n    Fiber::GuestFiberManager::DumpGuestThreads(dump);\n    RT_LOGF(RT_TAG_RUNTIME, "suspend: guest state at the pause: %zu NAND callback(s) waiting\\n",\n            NandPendingCallbackCount());\n    RT_LOG(RT_TAG_RUNTIME) << dump.str() << std::endl;\n}\n'),
    ('src/host_suspend.cpp',
     '    RT_LOGF(RT_TAG_RUNTIME, "suspend: game paused\\n");\n    const auto stopped = Clock::now();\n',
     '    RT_LOGF(RT_TAG_RUNTIME, "suspend: game paused\\n");\n    LogGuestStateAtPause();\n    const auto stopped = Clock::now();\n'),
    # 1.0.7: dynamic resolution steps down only when frames come late at 60 fps too (an Infinix X6882,
    # Mali-G57 MC2, went from 100% to 50% in the menus at 59.6 fps with its GPU time filling the period).
    ('src/display_settings.cpp',
     "AuroraFrameWorkerTotals g_dynLast{};\n// Under the 30 FPS Lock the GPU timestamps fill the frame period at any resolution (an OPPO A18, Mali-G52\n// MC2: 29.9 ms a frame at 1128x504 and at 967x432, the clock lowered to fit), so the GPU time alone took\n// a steady 30 fps down a step after another. There a step down also needs frames that came late, from\n// the window's wall time: kDynWindowFrames game frames in that many seconds, the background left out.\nstd::chrono::steady_clock::time_point g_dynWindowStart{};\n",
     "AuroraFrameWorkerTotals g_dynLast{};\n// The GPU timestamps fill the frame period at any resolution, the clock lowered to fit: under the 30 FPS\n// Lock (an OPPO A18, Mali-G52 MC2: 29.9 ms a frame at 1128x504 and at 967x432) and at 60 fps (an Infinix\n// X6882, Mali-G57 MC2: 16.0-16.6 ms a frame from 100% down to 50% in the menus, at 59.6 fps with no\n// frame late). So the GPU time alone took a steady picture down a step after another. A step down also\n// needs frames that came late, from the window's wall time: kDynWindowFrames game frames in that many\n// seconds, the background left out.\nstd::chrono::steady_clock::time_point g_dynWindowStart{};\n"),
    ('src/display_settings.cpp',
     'uint64_t g_dynWindowPaused = 0;               // HostSuspend::PausedNanoseconds() at g_dynWindowStart\nconstexpr double kDynLockMissFps = 28.5;      // under the lock, a window this slow missed frames\nconstexpr double kDynLockHoldFps = 29.5;      // ...and this fast held every one\n\n',
     'uint64_t g_dynWindowPaused = 0;               // HostSuspend::PausedNanoseconds() at g_dynWindowStart\nconstexpr double kDynMissShare = 0.95;        // a window this far under the target fps (57, 28.5) missed frames\nconstexpr double kDynHoldShare = 59.0 / 60.0; // ...and this close to it (59, 29.5) held every one\n\n'),
    ('src/display_settings.cpp',
     '    const double budget = BasaraFrameskip_Mode() == 2 ? 2.0 : 1.0;\n    const bool locked30 = budget == 2.0;\n    const bool missed = (fps > 0.0 && fps < kDynLockMissFps) || dropped > 0 || waitMs > kDynDownWaitMs;\n    static const bool s_cycleTest = [] {\n',
     '    const double budget = BasaraFrameskip_Mode() == 2 ? 2.0 : 1.0;\n    const double targetFps = 60.0 / budget;\n    const bool missed = (fps > 0.0 && fps < targetFps * kDynMissShare) || dropped > 0 || waitMs > kDynDownWaitMs;\n    static const bool s_cycleTest = [] {\n'),
    ('src/display_settings.cpp',
     '                (waitMs > kDynDownWaitMs && busyMs > kDynDownWaitBusyMs * budget)) &&\n               (!locked30 || missed)) {\n        g_dynCalm = 0;\n',
     '                (waitMs > kDynDownWaitMs && busyMs > kDynDownWaitBusyMs * budget)) &&\n               missed) {\n        g_dynCalm = 0;\n'),
    ('src/display_settings.cpp',
     '        bool fits = predicted < kDynUpBusyMs * budget && predictedGpu < kDynUpGpuMs * budget;\n        // Under the lock a GPU that fills the frame period reads near it at any resolution, so its\n        // prediction never fits: with every frame on time, step up anyway. A step up that does not\n        // hold is a bounce and doubles the calm windows needed (g_dynUpNeed).\n        if (!fits && locked30 && predicted < kDynUpBusyMs * budget && fps >= kDynLockHoldFps && waitMs < 1.0 &&\n            dropped == 0) {\n',
     '        bool fits = predicted < kDynUpBusyMs * budget && predictedGpu < kDynUpGpuMs * budget;\n        // A GPU that fills the frame period reads near it at any resolution, so its prediction never\n        // fits: with every frame on time, step up anyway. A step up that does not hold is a bounce and\n        // doubles the calm windows needed (g_dynUpNeed).\n        if (!fits && predicted < kDynUpBusyMs * budget && fps >= targetFps * kDynHoldShare && waitMs < 1.0 &&\n            dropped == 0) {\n'),
    # 1.0.7: a dynamic-resolution window also ends after 2 s (10 frames at least), so a battle at 11 fps (a Mali-G57
    # MC2 at 2x) gets its GPU spike jump in 2 s, not after 60 frames (5.5 s).
    ('src/display_settings.cpp',
     'constexpr uint32_t kDynWindowFrames = 60;     // one decision a second at 60 fps\nconstexpr double kDynDownBusyMs = 15.0;       // worker this busy a cycle: it is the limit\n',
     'constexpr uint32_t kDynWindowFrames = 60;     // one decision a second at 60 fps\n// ...or after this long, with this many frames: a Mali-G57 MC2 at 2x drew a battle at 11 fps, where 60\n// frames took 5.5 s before the GPU spike jump. 30 fps keeps its 60 frames in 2 s.\nconstexpr double kDynWindowMaxSeconds = 2.0;\nconstexpr uint32_t kDynWindowMinFrames = 10;\nconstexpr double kDynDownBusyMs = 15.0;       // worker this busy a cycle: it is the limit\n'),
    ('src/display_settings.cpp',
     "// frame late). So the GPU time alone took a steady picture down a step after another. A step down also\n// needs frames that came late, from the window's wall time: kDynWindowFrames game frames in that many\n// seconds, the background left out.\nstd::chrono::steady_clock::time_point g_dynWindowStart{};\n",
     "// frame late). So the GPU time alone took a steady picture down a step after another. A step down also\n// needs frames that came late, from the window's wall time: its game frames in that many seconds, the\n// background left out.\nstd::chrono::steady_clock::time_point g_dynWindowStart{};\n"),
    ('src/display_settings.cpp',
     '    }\n    if (++g_dynFrames < kDynWindowFrames) {\n        return false;\n',
     "    }\n    ++g_dynFrames;\n    // The window's wall time, the background left out (unknown, -1, for the first one).\n    const auto windowNow = std::chrono::steady_clock::now();\n    const uint64_t pausedNow = HostSuspend::PausedNanoseconds();\n    double secs = -1.0;\n    if (g_dynWindowStart != std::chrono::steady_clock::time_point{}) {\n        secs = std::chrono::duration<double>(windowNow - g_dynWindowStart).count() -\n               static_cast<double>(pausedNow - g_dynWindowPaused) / 1e9;\n    }\n    if (g_dynFrames < kDynWindowFrames && (g_dynFrames < kDynWindowMinFrames || secs < kDynWindowMaxSeconds)) {\n        return false;\n"),
    ('src/display_settings.cpp',
     '    }\n    AuroraFrameWorkerTotals now{};\n',
     '    }\n    const uint32_t frames = g_dynFrames;\n    AuroraFrameWorkerTotals now{};\n'),
    ('src/display_settings.cpp',
     '    const double busyMs = cycles ? (now.busyNanos - g_dynLast.busyNanos) / 1e6 / cycles : 0.0;\n    const double waitMs = (now.producerWaitNanos - g_dynLast.producerWaitNanos) / 1e6 / g_dynFrames;\n    const uint64_t gpuFrames = now.gpuFrames - g_dynLast.gpuFrames;\n',
     '    const double busyMs = cycles ? (now.busyNanos - g_dynLast.busyNanos) / 1e6 / cycles : 0.0;\n    const double waitMs = (now.producerWaitNanos - g_dynLast.producerWaitNanos) / 1e6 / frames;\n    const uint64_t gpuFrames = now.gpuFrames - g_dynLast.gpuFrames;\n'),
    ('src/display_settings.cpp',
     '    g_dynFrames = 0;\n    // Frames a second over the window (unknown, -1, for the first one).\n    const auto windowNow = std::chrono::steady_clock::now();\n    const uint64_t pausedNow = HostSuspend::PausedNanoseconds();\n    double fps = -1.0;\n    if (g_dynWindowStart != std::chrono::steady_clock::time_point{}) {\n        const double secs = std::chrono::duration<double>(windowNow - g_dynWindowStart).count() -\n                            static_cast<double>(pausedNow - g_dynWindowPaused) / 1e9;\n        if (secs > 0.1) fps = kDynWindowFrames / secs;\n    }\n    g_dynWindowStart = windowNow;\n',
     '    g_dynFrames = 0;\n    const double fps = secs > 0.1 ? frames / secs : -1.0;  // frames a second over the window\n    g_dynWindowStart = windowNow;\n'),
    # 1.0.7: the guest-state dump at a pause only with BASARA_PAUSE_DUMP=1 (an OPPO A54 held the game thread 35-52 s
    # after the settings while it ran).
    ('src/host_suspend.cpp',
     '// on the way to Share Log, and the stall watchdog only looks at the first 20 s. Every guest thread is\n// parked here (the game thread is in OnRetrace), so the dump only reads. Twice a run at most, after 30 s.\nvoid LogGuestStateAtPause() {\n',
     '// on the way to Share Log, and the stall watchdog only looks at the first 20 s. Every guest thread is\n// parked here (the game thread is in OnRetrace), so the dump only reads. Twice a run at most, after 30 s,\n// and only with BASARA_PAUSE_DUMP=1: on an OPPO A54 (Helio P35) the dump of 30 guest threads in a battle\n// held the game thread 35-52 s after the player came back from the settings.\nvoid LogGuestStateAtPause() {\n'),
    ('src/host_suspend.cpp',
     'void LogGuestStateAtPause() {\n    static const Clock::time_point s_start = Clock::now();\n',
     'void LogGuestStateAtPause() {\n    static const bool s_on = [] {\n        const char* v = std::getenv("BASARA_PAUSE_DUMP");\n        return v != nullptr && *v == \'1\';\n    }();\n    static const Clock::time_point s_start = Clock::now();\n'),
    ('src/host_suspend.cpp',
     '    static int s_dumps = 0;\n    if (s_dumps >= 2 || Clock::now() - s_start < std::chrono::seconds(30)) {\n        return;\n',
     '    static int s_dumps = 0;\n    if (!s_on || s_dumps >= 2 || Clock::now() - s_start < std::chrono::seconds(30)) {\n        return;\n'),
    # 1.0.7 dispatch: indirect calls, the generated table through a rank bitmap (stage 1 S1-B) and the
    # translated code's TLS-free fast path (S1-A, S1-D).
    # 1.0.7 dispatch (S1-A/S1-D): translated shards (MKW_TRANSLATED_TU, set by PublicProducts.cmake) get their own
    # TLS-free dispatch entry points in an inline namespace; MKW_FAST_INDIRECT=0 keeps the checked ones for an A/B pair.
    ('include/abi_bridge.h',
     '#include <type_traits>\n\ninline void InvokeIndirectCpu(uint32_t target, CpuContext* ctx);\n',
     "#include <type_traits>\n\n// Translated shards (MKW_TRANSLATED_TU, set by the build for their targets) call other translated\n// code through their own copies of the dispatch entry points below, which skip the thread-local\n// context check and the thread-local memo: translated code always runs inside the scope of the\n// context it is given, and libmain is dlopen'ed, so every thread-local access is a call into the\n// dynamic TLS resolver (three a bctrl before 1.0.7). The copies live in an inline namespace, so\n// their names differ and the linker can never hand one to a runtime caller, which keeps the checked\n// path (nand callbacks, fiber entries and the like call in without a scope of their own).\n// MKW_FAST_INDIRECT=0 compiles the checked path into the shards as well, for an A/B pair.\n#ifndef MKW_FAST_INDIRECT\n#define MKW_FAST_INDIRECT 1\n#endif\n#if defined(MKW_TRANSLATED_TU) && MKW_FAST_INDIRECT\n#define MKW_TRANSLATED_FAST_DISPATCH 1\n#define MKW_TRANSLATED_DISPATCH_BEGIN inline namespace mkw_translated_dispatch {\n#define MKW_TRANSLATED_DISPATCH_END }\n#else\n#define MKW_TRANSLATED_FAST_DISPATCH 0\n#define MKW_TRANSLATED_DISPATCH_BEGIN\n#define MKW_TRANSLATED_DISPATCH_END\n#endif\n\nMKW_TRANSLATED_DISPATCH_BEGIN\ninline void InvokeIndirectCpu(uint32_t target, CpuContext* ctx);\nMKW_TRANSLATED_DISPATCH_END\n"),
    # 1.0.7 dispatch (S1-B): the generated table looked up through a rank bitmap (indirect_dispatch_fast.cpp)
    # on a memo miss; BASARA_DISPATCH_EXACT=0 keeps the binary search.
    ('include/abi_bridge.h',
     'void RegisterStaticIndirectDispatchTable(const StaticIndirectDispatchTable* table);\n',
     'void RegisterStaticIndirectDispatchTable(const StaticIndirectDispatchTable* table);\n// FindStaticIndirectDispatchEntry through the rank bitmap InitializeIndirectDispatchFastPaths builds\n// (indirect_dispatch_fast.cpp): one block load, a popcount and the entry, where the search reads a\n// page descriptor and then about ten entries 24 bytes apart, a likely cache miss each. The same\n// answer for every address; the search itself without the bitmap (BASARA_DISPATCH_EXACT=0) or for\n// another table.\nconst RawDispatchRecord* FindStaticIndirectDispatchEntryFast(const StaticIndirectDispatchTable* table,\n                                                             uint32_t address) noexcept;\n// Called by Finalize with the generated table (or null), before the registry is published.\nvoid InitializeIndirectDispatchFastPaths(const StaticIndirectDispatchTable* table);\n'),
    # 1.0.7 dispatch (S1-A): the translated code's shared memo of packed 64-bit entries and its cold miss path.
    ('include/abi_bridge.h',
     '    g_indirectRawDispatchMemo[kIndirectDispatchCacheEntries]{};\n\nclass TranslatedFunctionRegistry {\n',
     '    g_indirectRawDispatchMemo[kIndirectDispatchCacheEntries]{};\n\n// The translated code\'s memo (MKW_TRANSLATED_FAST_DISPATCH): one for the process instead of one a\n// thread, so reaching it costs no TLS call. An entry packs {guest address, index in the generated\n// table} into one 64-bit word, loaded and stored whole (relaxed), so a reader on any thread sees a\n// whole entry or an older one, checks it by its address and indexes an immutable table: never a\n// torn or wrong target. Only generated-table entries are memoized; an empty entry reads as address\n// 0, which never is one. 4096 entries, 32 KiB; a power of two, as the slot is the hash\'s top bits.\ninline constexpr unsigned kTranslatedIndirectMemoBits = 12;\ninline constexpr size_t kTranslatedIndirectMemoEntries = size_t{1} << kTranslatedIndirectMemoBits;\ninline constexpr uint32_t TranslatedIndirectMemoSlot(uint32_t address) noexcept {\n    return ((address >> 2) * 2654435761u) >> (32 - kTranslatedIndirectMemoBits);\n}\n// Hidden, so the stub reaches both with no GOT load in front.\n#if defined(__ELF__)\n__attribute__((visibility("hidden")))\n#endif\nextern std::atomic<uint64_t> g_translatedIndirectMemo[kTranslatedIndirectMemoEntries];\n// The generated table\'s entries, which the memo\'s indexes refer to (set before Finalize publishes).\n#if defined(__ELF__)\n__attribute__((visibility("hidden")))\n#endif\nextern const RawDispatchRecord* g_translatedIndirectEntries;\n// The memo missed (or BASARA_DISPATCH_CHECK=1 bypasses it): resolve, memoize and call, or hand any\n// target that is not a generated-table entry to the runtime\'s checked InvokeIndirectCpu/Jump.\nMKW_PPC_COLD void InvokeIndirectFromTranslatedMiss(uint32_t target, CpuContext* ctx, bool jump);\n\nclass TranslatedFunctionRegistry {\n'),
    ('include/abi_bridge.h',
     '            runtimeRedirects_[runtimeRedirectCount_++] = record;\n        }\n    }\n',
     "            runtimeRedirects_[runtimeRedirectCount_++] = record;\n            // The translated code's memo is shared, so an entry made before the redirect is dropped\n            // here; its miss path checks the redirects first as well.\n            g_translatedIndirectMemo[TranslatedIndirectMemoSlot(record->address)].store(\n                0, std::memory_order_relaxed);\n        }\n    }\n"),
    ('include/abi_bridge.h',
     '        return rawDispatchMisses_.load(std::memory_order_relaxed);\n    }\n',
     "        return rawDispatchMisses_.load(std::memory_order_relaxed);\n    }\n\n    // The generated-table index an indirect call to `address` goes to, for the translated code's\n    // shared memo: the entry FindRawByAddressPtr returns when that is a generated-table entry, else\n    // kNoGeneratedIndirectIndex (a runtime redirect, a native or registry-only target, a missing one,\n    // or a lookup before Finalize). Counted as a memo miss. In indirect_dispatch_fast.cpp.\n    static constexpr uint32_t kNoGeneratedIndirectIndex = UINT32_MAX;\n    static uint32_t ResolveGeneratedIndirectIndex(uint32_t address) noexcept;\n"),
    ('include/abi_bridge.h',
     '            record = FindStaticIndirectDispatchEntry(table, address);\n',
     '            record = FindStaticIndirectDispatchEntryFast(table, address);\n'),
    # 1.0.7 dispatch (S1-D): a statically bound translated callee of translated code without the context check.
    ('include/abi_bridge.h',
     'template <uint32_t Target>\ninline void InvokeDirectCpu(CpuContext* ctx) {\n',
     "MKW_TRANSLATED_DISPATCH_BEGIN\n\n#if MKW_TRANSLATED_FAST_DISPATCH\n// InvokeDirectCpu of translated code to a statically bound translated callee (one with a trait: a\n// measured FPR writer): the FPR guard and the call. DispatchKnownTranslatedCpuTargetStatic's\n// context check is always true for a translated caller, and cost a TLS call at each such site.\ntemplate <uint32_t Target>\ninline void DispatchKnownTranslatedCpuTargetFromTranslated(CpuContext* cpu) {\n    if constexpr (KnownTranslatedCpuCall<Target>::kNonvolatileFprWriteMask == 0) {\n        KnownTranslatedCpuCall<Target>::Entry(cpu);\n    } else {\n        PpcNonvolatileFprGuard fprGuard(cpu, KnownTranslatedCpuCall<Target>::kNonvolatileFprWriteMask);\n        KnownTranslatedCpuCall<Target>::Entry(cpu);\n    }\n}\n#endif\n\ntemplate <uint32_t Target>\ninline void InvokeDirectCpu(CpuContext* ctx) {\n"),
    ('include/abi_bridge.h',
     '    if constexpr (KnownTranslatedCpuCall<Target>::kAvailable) {\n        DispatchKnownTranslatedCpuTargetStatic<Target>(cpu);\n        return;\n    }\n',
     '    if constexpr (KnownTranslatedCpuCall<Target>::kAvailable) {\n#if MKW_TRANSLATED_FAST_DISPATCH\n        DispatchKnownTranslatedCpuTargetFromTranslated<Target>(cpu);\n#else\n        DispatchKnownTranslatedCpuTargetStatic<Target>(cpu);\n#endif\n        return;\n    }\n'),
    # 1.0.7 dispatch (S1-A): bctrl/bctr of translated code through the shared memo, out of line, the rest cold.
    ('include/abi_bridge.h',
     '// Indirect jump (bctr without link) - used for switch tables.\ninline void InvokeIndirectJump(uint32_t target, CpuContext* ctx) {\n',
     "#if MKW_TRANSLATED_FAST_DISPATCH\n// A memoized target whose record keeps nonvolatile registers (a measured FPR writer's mask, a\n// native's GPRs): the guards need a stack frame, so they stay out of the stub.\nMKW_PPC_NO_INLINE inline void InvokeRawRecordFromTranslated(const RawDispatchRecord& record, CpuContext* ctx) {\n    PpcNonvolatileGprGuard gprGuard(ctx, record.preserveNonvolatileGprs);\n    PpcNonvolatileFprGuard fprGuard(ctx, record.nonvolatileFprWriteMask);\n    record.entry(ctx);\n}\n\n// A hit in the shared memo: a load, a compare and the call, a tail call when no guard is needed.\n// ctx->pc takes the target for the crash and fault reports, in place of the thread-local\n// ScopedTranslatedExecutionAddress of the checked path (nothing else reads either).\ntemplate <bool kCall>\nMKW_PPC_FORCE_INLINE bool TryInvokeMemoizedIndirect(uint32_t target, CpuContext* ctx) {\n    const uint64_t memo =\n        g_translatedIndirectMemo[TranslatedIndirectMemoSlot(target)].load(std::memory_order_relaxed);\n    if (target == 0 || static_cast<uint32_t>(memo >> 32) != target) {\n        return false;\n    }\n    if constexpr (kCall) {\n        ApplyRuntimeCallOptions(target, ctx);\n    }\n    const RawDispatchRecord& record = g_translatedIndirectEntries[static_cast<uint32_t>(memo)];\n    ctx->pc = target;\n    if (record.nonvolatileFprWriteMask != 0 || record.preserveNonvolatileGprs) {\n        InvokeRawRecordFromTranslated(record, ctx);\n    } else {\n        record.entry(ctx);\n    }\n    return true;\n}\n\n// bctrl and bctr: one small stub each, out of line (a copy at each of the 25,000 sites would bloat\n// the largest functions), with everything but a memo hit in the cold miss path.\nMKW_PPC_NO_INLINE inline void InvokeIndirectFromTranslated(uint32_t target, CpuContext* ctx) {\n    if (!TryInvokeMemoizedIndirect<true>(target, ctx)) {\n        InvokeIndirectFromTranslatedMiss(target, ctx, false);\n    }\n}\n\nMKW_PPC_NO_INLINE inline void InvokeIndirectJumpFromTranslated(uint32_t target, CpuContext* ctx) {\n    if (!TryInvokeMemoizedIndirect<false>(target, ctx)) {\n        InvokeIndirectFromTranslatedMiss(target, ctx, true);\n    }\n}\n\ninline void InvokeIndirectJump(uint32_t target, CpuContext* ctx) {\n    InvokeIndirectJumpFromTranslated(target, ctx);\n}\n\ninline void InvokeIndirectCpu(uint32_t target, CpuContext* ctx) {\n    InvokeIndirectFromTranslated(target, ctx);\n}\n#else\n// Indirect jump (bctr without link) - used for switch tables.\ninline void InvokeIndirectJump(uint32_t target, CpuContext* ctx) {\n"),
    ('include/abi_bridge.h',
     '    ReportMissingCpuTarget(target, cpu);\n}\n\ntemplate <typename Signature>\nclass AbiTrampoline;\n',
     '    ReportMissingCpuTarget(target, cpu);\n}\n#endif\n\nMKW_TRANSLATED_DISPATCH_END\n\ntemplate <typename Signature>\nclass AbiTrampoline;\n'),
    # 1.0.7 dispatch: indirect_dispatch_fast.cpp's startup work and its log line, before the registry is published.
    ('src/abi_bridge.cpp',
     '            addressEntries.rehash(0);\n            RegistryFrozen().store(true, std::memory_order_release);\n',
     "            addressEntries.rehash(0);\n            // Indirect dispatch's startup work (indirect_dispatch_fast.cpp) is done before any lookup\n            // can see the registry published.\n            InitializeIndirectDispatchFastPaths(GeneratedIndirectDispatchTable());\n            RegistryFrozen().store(true, std::memory_order_release);\n"),
    # 1.0.7 fp: MKW_FP_SINGLE_FAST (default 1) switches the single-precision fast paths below (=0 builds
    # the double paths everywhere, for an A/B pair), and the "exactly a float" tests they share.
    ('include/isa/ppc_isa_config.h',
     '#define MKW_PPC_COLD __attribute__((cold))\n\n',
     '#define MKW_PPC_COLD __attribute__((cold))\n\n// Single-precision fast paths: fadds/fsubs/fdivs/frsp narrow with a plain float conversion on\n// AArch64, and fmuls, the fmadds family and stfs use float arithmetic when every input already is\n// exactly a float (ppc_isa_float.h, memory_access.h). They are inlined into every translated\n// function, so a toggle per call would cost more than it saves: building with\n// -DMKW_FP_SINGLE_FAST=0 keeps the double-precision paths everywhere, for an A/B pair of builds.\n#ifndef MKW_FP_SINGLE_FAST\n#define MKW_FP_SINGLE_FAST 1\n#endif\n'),
    ('include/isa/ppc_isa_float.h',
     '\ninline float PpcFlushSingleForNiInline(float value)\n',
     '\n// True when an FPR value is exactly a float - what lfs, every single-precision op and frsp leave\n// there - with that float in `single`. Never true for a NaN, so the fast paths below leave every\n// NaN to the double paths and their NaN rules. Where the value is a widened float the compiler can\n// see, the test is just "not NaN". Under NI it also takes a double denormal, as the zero the\n// conversion makes of it: the double path\'s arithmetic flushes that input to the same zero.\ninline bool PpcIsSingleExactInline(double value, float& single)\n{\n    single = static_cast<float>(value);\n    return static_cast<double>(single) == value;\n}\n\n// The same, comparing bits, for the C operand of fmuls and the fmadds family: the double path\n// rounds C to 25 bits before the multiply, which can turn a double denormal into the smallest\n// normal double instead of the zero NI flushes it to. A widened float still costs only "not NaN".\ninline bool PpcIsSingleExactBitsInline(double value, float& single)\n{\n    single = static_cast<float>(value);\n    return PpcBitCastToU64Inline(static_cast<double>(single)) == PpcBitCastToU64Inline(value) &&\n           single == single;\n}\n\ninline float PpcFlushSingleForNiInline(float value)\n'),
    # 1.0.7 fp R1: on arm64 PpcForceSingleValueInline is the plain float conversion (FPCR.FZ flushes before
    # rounding, as the NI check does); FPCR.AH kept clear; NI logged once; FPCR checked once a frame.
    ('include/isa/ppc_isa_float.h',
     'inline float PpcForceSingleValueInline(double value)\n{\n    // Convert first, and take',
     "inline float PpcForceSingleValueInline(double value)\n{\n#if MKW_FP_SINGLE_FAST && defined(__aarch64__)\n    // On AArch64 the conversion alone already is the NI rule below. FPCR.FZ is set exactly while\n    // guest FPSCR[NI] is (MkwApplyHostNiMode), and with FPCR.AH clear (which MkwApplyHostNiMode\n    // keeps) FZ flushes a result whose magnitude *before rounding* is below 2^-126 to a zero of its\n    // sign, as the slow path does; with NI off both are a plain conversion. With the double used\n    // only here, clang also turns an fadd/fsub/fdiv of two widened floats into the float\n    // instruction (exact: 53 bits hold any such result before its one rounding). x86's FTZ flushes\n    // after rounding instead, so x86 keeps the check.\n    return static_cast<float>(value);\n#else\n    // Convert first, and take"),
    ('include/isa/ppc_isa_float.h',
     '        return PpcForceSingleValueSlowInline(value);\n    return converted;\n}\n',
     '        return PpcForceSingleValueSlowInline(value);\n    return converted;\n#endif\n}\n'),
    ('include/isa/ppc_isa_fpenv.h',
     '#endif\n\ninline thread_local bool g_mkwHostNiActive = false;\n',
     '#endif\n\n// Control bits guest code always runs with clear. FPCR.AH (bit 1, FEAT_AFP; reserved and zero on\n// cores without it) makes FZ flush by the rounded result instead of the exact one, and\n// PpcForceSingleValueInline relies on the exact one (AH clear is also the reset state).\n#if MKW_FP_SINGLE_FAST && defined(__aarch64__)\ninline constexpr uint32_t kMkwFpControlGuestClearBits = (1u << 1); // AH\n#else\ninline constexpr uint32_t kMkwFpControlGuestClearBits = 0;\n#endif\n\ninline thread_local bool g_mkwHostNiActive = false;\n'),
    ('include/isa/ppc_isa_fpenv.h',
     '    const uint32_t want = wantNi\n        ? (csr | kMkwFpControlFlushToZeroBits)\n        : (csr & ~kMkwFpControlFlushToZeroBits);\n',
     '    const uint32_t want = (wantNi\n        ? (csr | kMkwFpControlFlushToZeroBits)\n        : (csr & ~kMkwFpControlFlushToZeroBits)) & ~kMkwFpControlGuestClearBits;\n'),
    ('src/fpu_helpers.cpp',
     '#include "ppc_runtime.h"\n#include "memory.h"\n',
     '#include "ppc_runtime.h"\n#include "memory.h"\n#include "runtime_log.h"\n'),
    ('src/fpu_helpers.cpp',
     '    cpu->fpscr |= (1u << shift);\n    MkwApplyHostNiMode(cpu->fpscr);\n}\n\nextern "C" void PPC_Mtfsb0(uint32_t bit) {\n',
     '    cpu->fpscr |= (1u << shift);\n    MkwApplyHostNiMode(cpu->fpscr);\n    // The SDK\'s PPCSetFpNonIEEEMode is exactly mtfsb1 29. Said once, with the build\'s\n    // single-precision fast paths: on arm64 those take NI from the host flush-to-zero alone.\n    static bool s_niLogged = false;\n    if (bit == 29 && !s_niLogged) {\n        s_niLogged = true;\n        RT_LOGF(RT_TAG_RUNTIME, "fp: the game turned on non-IEEE mode (FPSCR[NI], host flush-to-zero); "\n                "single-precision fast paths %s\\n", MKW_FP_SINGLE_FAST ? "on" : "off (MKW_FP_SINGLE_FAST=0)");\n    }\n}\n\nextern "C" void PPC_Mtfsb0(uint32_t bit) {\n'),
    ('src/hle/vi.cpp',
     '        s_boostLastEnd = Clock::now();\n        s_boostLastIdle = idle;\n    }\n',
     '        s_boostLastEnd = Clock::now();\n        s_boostLastIdle = idle;\n    }\n#if MKW_FP_SINGLE_FAST && defined(__aarch64__)\n    // On arm64 the single-precision fast paths take guest FPSCR[NI] from FPCR.FZ alone, with AH clear\n    // (PpcForceSingleValueInline). MkwApplyHostNiMode writes them with their mirror; should anything\n    // ever change FPCR behind it on the game thread, say so once and put it back. One read a frame.\n    {\n        const uint32_t fpcr = MkwGetHostFpControl();\n        if (((fpcr & kMkwFpControlFlushToZeroBits) != 0) != g_mkwHostNiActive ||\n            (fpcr & kMkwFpControlGuestClearBits) != 0) [[unlikely]] {\n            static bool s_fpcrLogged = false;\n            if (!s_fpcrLogged) {\n                s_fpcrLogged = true;\n                RT_LOGF(RT_TAG_RUNTIME, "fp: FPCR %08x on the game thread disagreed with guest NI %s; set again\\n",\n                        fpcr, g_mkwHostNiActive ? "on" : "off");\n            }\n            MkwApplyHostNiMode(g_mkwHostNiActive ? 0x4u : 0u);\n        }\n    }\n#endif\n'),
    # 1.0.7 fp R2: stfs of a value that is exactly a float stores its bits (ConvertPpcStfsBits); anything else
    # narrows as before.
    ('include/memory_access.h',
     '#include "guest_flat_memory.h"\n#include "memory.h"\n',
     '#include "guest_flat_memory.h"\n#include "isa/ppc_isa_config.h"\n#include "memory.h"\n'),
    ('include/memory_access.h',
     'MKW_MEMORY_FORCE_INLINE float PpcSingleBitsToFloat(uint32_t bits) {\n',
     "// What stfs stores. An FPR value that is exactly a float - what lfs and every single-precision op\n// leave there, so nearly every stfs - narrows to that float's bits, the same as the conversion\n// above gives; where the value is a widened float the compiler can see, the store then needs no\n// conversion at all, only a NaN test. The test compares bits, so a NaN, a double denormal under NI\n// (which the FPU would compare as equal to zero) and anything else take the conversion above.\n// One case stores other bits than before: under NI, a denormal that lfs loaded and stfs stores with\n// no arithmetic between keeps its bits, as on the console, where widening it to double used to\n// flush it.\nMKW_MEMORY_FORCE_INLINE uint32_t ConvertPpcStfsBits(double value) {\n#if MKW_FP_SINGLE_FAST\n    const float single = static_cast<float>(value);\n    const double widened = single;\n    uint64_t valueBits = 0, widenedBits = 0;\n    std::memcpy(&valueBits, &value, sizeof(valueBits));\n    std::memcpy(&widenedBits, &widened, sizeof(widenedBits));\n    if (widenedBits == valueBits && single == single) [[likely]] {\n        uint32_t bits = 0;\n        std::memcpy(&bits, &single, sizeof(bits));\n        return bits;\n    }\n#endif\n    return ConvertPpcDoubleToSingleBits(value);\n}\n\nMKW_MEMORY_FORCE_INLINE float PpcSingleBitsToFloat(uint32_t bits) {\n"),
    ('include/memory_access.h',
     '    const uint32_t bits = ConvertPpcDoubleToSingleBits(v);\n    if (WriteResolvedScalar(r, o, bits)) return;\n',
     '    const uint32_t bits = ConvertPpcStfsBits(v);\n    if (WriteResolvedScalar(r, o, bits)) return;\n'),
    ('include/memory_access.h',
     '    const uint32_t bits = ConvertPpcDoubleToSingleBits(value);\n    if (FlatWriteNeedsPolicy(address)) [[unlikely]] { WriteFloat32Slow(address, value); return; }\n',
     '    const uint32_t bits = ConvertPpcStfsBits(value);\n    if (FlatWriteNeedsPolicy(address)) [[unlikely]] { WriteFloat32Slow(address, value); return; }\n'),
    ('include/memory_access.h',
     '    FlatStore<uint32_t>(address, ConvertPpcDoubleToSingleBits(value));\n',
     '    FlatStore<uint32_t>(address, ConvertPpcStfsBits(value));\n'),
    # 1.0.7 fp R3: fmuls of two exact floats is one float multiply (C needs no 25-bit rounding then).
    ('include/isa/ppc_isa_float.h',
     'inline double PpcFmulsInline(double a, double c)\n{\n    return static_cast<double>(\n        PpcForceSingleValueInline(a * PpcForce25BitInline(c)));\n}\n',
     'inline double PpcFmulsInline(double a, double c)\n{\n#if MKW_FP_SINGLE_FAST\n    // A and C exactly floats (nearly every fmuls): the 25-bit rounding leaves C as it is and the\n    // product of two floats is exact in a double, so this is the same single rounding as below,\n    // and on AArch64 one float multiply. Both inputs are tested: with only C tested, clang merges\n    // the two multiplies into one double multiply and the narrowing is lost.\n    float af, cf;\n    if (PpcIsSingleExactInline(a, af) && PpcIsSingleExactBitsInline(c, cf)) [[likely]]\n        return static_cast<double>(\n            PpcForceSingleValueInline(static_cast<double>(af) * static_cast<double>(cf)));\n#endif\n    return static_cast<double>(\n        PpcForceSingleValueInline(a * PpcForce25BitInline(c)));\n}\n'),
    # 1.0.7 fp R4: the fmadds family on three exact floats is one float FMA; results at or under FLT_MIN and
    # zeros that may be flushes keep the double path.
    ('include/isa/ppc_isa_float.h',
     'inline double PpcFmaddsInline(double a, double c, double b)\n{\n    return static_cast<double>(\n        PpcForceSingleValueInline(PpcAccurateSingleMaddIntermediateInline<false>(a, c, b)));\n}\n\ninline double PpcFmsubsInline(double a, double c, double b)\n{\n    return static_cast<double>(\n        PpcForceSingleValueInline(PpcAccurateSingleMaddIntermediateInline<true>(a, c, b)));\n}\n\ninline double PpcFnmaddsInline(double a, double c, double b)\n{\n    const float result = PpcForceSingleValueInline(\n        PpcAccurateSingleMaddIntermediateInline<false>(a, c, b));\n    return static_cast<double>(std::isnan(result) ? result : -result);\n}\n\ninline double PpcFnmsubsInline(double a, double c, double b)\n{\n    const float result = PpcForceSingleValueInline(\n        PpcAccurateSingleMaddIntermediateInline<true>(a, c, b));\n    return static_cast<double>(std::isnan(result) ? result : -result);\n}\n',
     '// Without the FMA instruction (the x86-64-v2 build) a float FMA is software as well, no faster\n// than the double path, so that build keeps the double path.\n#if MKW_FP_SINGLE_FAST && !MKW_SOFT_FMA\n#define MKW_FP_SINGLE_FAST_FMA 1\n#else\n#define MKW_FP_SINGLE_FAST_FMA 0\n#endif\n\n#if MKW_FP_SINGLE_FAST_FMA\n// The fmadds family with A, C and B all exactly floats (nearly every one): a float FMA rounds the\n// exact a*c+-b once, and so do the double FMA, tie fix-up and conversion below for any result above\n// FLT_MIN in magnitude. At or under FLT_MIN the two can part: with NI off the double path rounds a\n// subnormal result twice, and with NI on it flushes by its double result, which can round up to\n// exactly 2^-126 where the float FMA flushes by the exact one (and x86 flushes after rounding).\n// Such a result returns false and takes the double path, and so does a zero that may be such a\n// flush. A zero with a zero input is not: a*c alone or b alone never lies that close under 2^-126,\n// so that zero is exact, with the same sign on both paths.\ntemplate <bool Subtract>\ninline bool PpcSingleMaddFastInline(double a, double c, double b, float& result)\n{\n    float af, cf, bf;\n    if (!PpcIsSingleExactInline(a, af) || !PpcIsSingleExactBitsInline(c, cf) ||\n        !PpcIsSingleExactInline(b, bf)) [[unlikely]]\n        return false;\n    result = std::fma(af, cf, Subtract ? -bf : bf);\n    const uint32_t magnitude = PpcBitCastToU32Inline(result) & 0x7FFFFFFFu;\n    if (magnitude > 0x00800000u) [[likely]]\n        return true;\n    return magnitude == 0 && (af == 0.0f || cf == 0.0f || bf == 0.0f);\n}\n#endif\n\ninline double PpcFmaddsInline(double a, double c, double b)\n{\n#if MKW_FP_SINGLE_FAST_FMA\n    float fast;\n    if (PpcSingleMaddFastInline<false>(a, c, b, fast)) [[likely]]\n        return static_cast<double>(fast);\n#endif\n    return static_cast<double>(\n        PpcForceSingleValueInline(PpcAccurateSingleMaddIntermediateInline<false>(a, c, b)));\n}\n\ninline double PpcFmsubsInline(double a, double c, double b)\n{\n#if MKW_FP_SINGLE_FAST_FMA\n    float fast;\n    if (PpcSingleMaddFastInline<true>(a, c, b, fast)) [[likely]]\n        return static_cast<double>(fast);\n#endif\n    return static_cast<double>(\n        PpcForceSingleValueInline(PpcAccurateSingleMaddIntermediateInline<true>(a, c, b)));\n}\n\n// Both paths share the negation below, which must stay "unless NaN": a plain -fma would let clang\n// pick fnmadd, which flips the sign of a NaN result too.\ninline double PpcFnmaddsInline(double a, double c, double b)\n{\n    float result;\n#if MKW_FP_SINGLE_FAST_FMA\n    if (!PpcSingleMaddFastInline<false>(a, c, b, result)) [[unlikely]]\n#endif\n        result = PpcForceSingleValueInline(PpcAccurateSingleMaddIntermediateInline<false>(a, c, b));\n    return static_cast<double>(std::isnan(result) ? result : -result);\n}\n\ninline double PpcFnmsubsInline(double a, double c, double b)\n{\n    float result;\n#if MKW_FP_SINGLE_FAST_FMA\n    if (!PpcSingleMaddFastInline<true>(a, c, b, result)) [[unlikely]]\n#endif\n        result = PpcForceSingleValueInline(PpcAccurateSingleMaddIntermediateInline<true>(a, c, b));\n    return static_cast<double>(std::isnan(result) ? result : -result);\n}\n'),
    # 1.0.7: S3HJ08's int64 -> double compiler helper natively (its store pair -> lfd stalls on ARM).
    ('src/hle/c_string.cpp',
     'extern "C" uint32_t BreftSearchName_HLE_80294e90(uint32_t project, uint32_t name)\n{\n    return SearchEffectNameTable(project, name);\n}\n',
     'extern "C" uint32_t BreftSearchName_HLE_80294e90(uint32_t project, uint32_t name)\n{\n    return SearchEffectNameTable(project, name);\n}\n\n// S3HJ08\'s compiler helper at 0x8081D330 (CodeWarrior __cvt_sll_dbl): signed 64-bit r3:r4 to a double in\n// f1. The guest normalizes with cntlzw and rounds to nearest-even by hand, then stores r3:r4 to its stack\n// frame and reloads them as one lfd, a store pair -> 64-bit load that misses store forwarding on ARM (up to\n// ~0.8% of the game thread in a Poco battle window, ~1.2% in another port\'s profile). The host conversion\n// rounds the same way (FPCR stays round-to-nearest, and FZ cannot matter: the result is never denormal),\n// checked bit for bit against the translated routine on 2e8 values. As the guest does, r3:r4 are left\n// holding the double\'s bits; its scratch r5-r10, cr0, xer and dead stack words are volatile by the EABI.\n// After Cholifbima/basara-3-android (runtime/src/hle/s3h_cvt.cpp, GPL-3.0).\nextern "C" void S3hCvtSllDbl_HLE_8081d330(CpuContext* ctx)\n{\n    const uint64_t value = (static_cast<uint64_t>(ctx->gpr[3]) << 32) | ctx->gpr[4];\n    PPC_FPR result;\n    result.d = static_cast<double>(static_cast<int64_t>(value));\n    ctx->fpr[1] = result;\n    ctx->gpr[3] = static_cast<uint32_t>(result.raw >> 32);\n    ctx->gpr[4] = static_cast<uint32_t>(result.raw);\n}\nPPC_NATIVE_OVERRIDE_VOID(8081D330, S3hCvtSllDbl_HLE_8081d330, (CpuContext* ctx), (ctx));\n'),
    # 1.0.7 gxa: game-thread GX HLE work (research107 stage 2: GX-1, GX-3, GX-6 steps 1-2).
    # GX-1: GXSetSourceVtxDesc only feeds aurora state that nothing but its tests reads, and with the GX
    # thread on each call was a posted closure. BASARA_GX_SKIP_SOURCE_DESC=0 sends it again.
    ('src/hle/gx/gx_dl.cpp',
     'static void ApplyAuroraVtxDesc() {\n    const bool hadValidState = s_appliedVtxDescValid;\n',
     'static void ApplyAuroraVtxDesc() {\n    // aurora keeps the source descriptor only for its own tests: nothing in it reads\n    // g_gxState.sourceVtxDesc, and with the GX thread on every GXSetSourceVtxDesc was a posted\n    // closure that also split the FIFO chunk. BASARA_GX_SKIP_SOURCE_DESC=0 sends it again. Read on\n    // the first call, after main() has applied env.txt.\n    static const bool s_skipSourceDesc = [] {\n        const char* env = std::getenv("BASARA_GX_SKIP_SOURCE_DESC");\n        const bool on = env == nullptr || env[0] != \'0\';\n        RT_LOGF(RT_TAG_GX, "GXSetSourceVtxDesc %s\\n", on ? "skipped (state nothing reads)" : "sent");\n        return on;\n    }();\n    const bool hadValidState = s_appliedVtxDescValid;\n'),
    ('src/hle/gx/gx_dl.cpp',
     '        }\n        if (!hadValidState || s_appliedSourceVtxDesc[attr] != type) {\n            GXSetSourceVtxDesc(gxAttr, type);\n',
     '        }\n        if (!s_skipSourceDesc && (!hadValidState || s_appliedSourceVtxDesc[attr] != type)) {\n            GXSetSourceVtxDesc(gxAttr, type);\n'),
    # GX-3: GX__LoadTexObj fast path (BASARA_GX_TEXOBJ_FAST) and the DC-flush page filter (BASARA_GX_DC_FILTER).
    # The fast path keeps, per texobj address, what its last full load decided (gx_texobj_fast.cpp, a new file);
    # every change to that object's slot or host object drops the entry (ForgetTexObjFast). The filter skips the
    # texobj, TLUT and EFB-copy searches for DMA writes that touch no watched page. Counters on the gxhle line.
    ('src/hle/gx/gx_internal.h',
     'void MarkTlutObjsDirtyForRange(uint32_t addr, uint32_t size);\n// One-stop invalidation for DMA-class host-side writes into guest RAM (DVD\n',
     "void MarkTlutObjsDirtyForRange(uint32_t addr, uint32_t size);\n\n// GX__LoadTexObj's fast path (BASARA_GX_TEXOBJ_FAST, gx_texobj_fast.cpp): what the last full load of\n// a texture object decided, kept by its guest address. Valid while `objAddr` holds that address:\n// every change to the object's slot or host object (GetTexObjMeta, CreateHostTexObj, the shadow\n// re-read, a DMA write over its data) clears it with ForgetTexObjFast, and the 32 guest bytes must\n// still be the ones its metadata came from.\nstruct TexObjFastEntry {\n    std::atomic<uint32_t> objAddr{0};\n    uint64_t guestBytes[4] = {};  // as TexObjSlot::guestShadow\n    GXTexObj* hostObj = nullptr;\n    BoundTexInfo bound{};         // the binding that load made\n};\nbool TexObjFastEnabled() noexcept;\nconst TexObjFastEntry* FindTexObjFast(uint32_t objAddr) noexcept;\nvoid RememberTexObjFast(uint32_t objAddr, const uint64_t (&guestBytes)[4], GXTexObj* hostObj,\n                        const BoundTexInfo& bound) noexcept;\nvoid ForgetTexObjFast(uint32_t objAddr) noexcept;\n// gx_objects.cpp: GX__LoadTexObj's final metadata write, and the fast-path entry it may leave.\nvoid StoreLoadedTexObjMeta(uint32_t addr, const TexObjMeta& meta, uint32_t dataSize);\nvoid RememberLoadedTexObj(uint32_t addr, GXTexObj* hostObj, const BoundTexInfo& bound);\n// The DC-flush page filter (BASARA_GX_DC_FILTER): pages holding texture-object data, TLUT payloads\n// or EFB-copy destinations are watched, and a DMA write that touches none of them skips the three\n// searches GxNotifyGuestRamDmaWrite makes.\nbool DcFilterEnabled() noexcept;\nvoid WatchGxDmaRange(uint32_t addr, uint32_t size) noexcept;\nbool GxDmaRangeWatched(uint32_t addr, uint32_t size) noexcept;\n// One-stop invalidation for DMA-class host-side writes into guest RAM (DVD\n"),
    ('src/hle/gx/gx_internal.h',
     "    uint64_t loadTexObjHost = 0;       // ... that called aurora's GXLoadTexObj\n    uint64_t fifoWrites = 0;           // GX_HLE_FIFO_Write8/16/32/Float: one gather-pipe store each\n};\n#if defined(__ELF__)\n",
     "    uint64_t loadTexObjHost = 0;       // ... that called aurora's GXLoadTexObj\n    uint64_t fifoWrites = 0;           // GX_HLE_FIFO_Write8/16/32/Float: one gather-pipe store each\n    uint64_t loadTexObjFast = 0;       // GX__LoadTexObj calls the fast path took (BASARA_GX_TEXOBJ_FAST)\n    uint64_t dmaNotifies = 0;          // GxNotifyGuestRamDmaWrite: DC range operations, DVD reads, LC copies\n    uint64_t dmaNotifiesFiltered = 0;  // ... skipped by the page filter (BASARA_GX_DC_FILTER)\n};\n#if defined(__ELF__)\n"),
    ('src/hle/gx/gx_objects.cpp',
     "std::vector<TexObjSlot*> g_texObjIntervalsPending;\nbool g_texObjIntervalsRebuildAll = true;\n\n// Upper bound on any entry's byte size. The dirty scan walks left from lower_bound(dirtyStart)\n",
     "std::vector<TexObjSlot*> g_texObjIntervalsPending;\nbool g_texObjIntervalsRebuildAll = true;\n// For the DC-flush page filter: true while an update is queued or the first build is due, when the\n// watched pages may not cover every texture's data yet. Cleared once the index is current again,\n// after TryBuildTexObjIntervalEntry has watched the new ranges.\nstd::atomic<bool> g_texObjIntervalsStale{true};\n\n// Upper bound on any entry's byte size. The dirty scan walks left from lower_bound(dirtyStart)\n"),
    ('src/hle/gx/gx_objects.cpp',
     '        .size = texSize,\n        .objAddr = slot.objAddr,\n        .slot = &slot,\n    };\n    return true;\n}\n\n// --- Slot lookup -------------------------------------------------------------\n',
     '        .size = texSize,\n        .objAddr = slot.objAddr,\n        .slot = &slot,\n    };\n    WatchGxDmaRange(outEntry.dataAddr, texSize);\n    return true;\n}\n\n// --- Slot lookup -------------------------------------------------------------\n'),
    ('src/hle/gx/gx_objects.cpp',
     '    g_texObjIntervalsRebuildAll = false;\n    g_texObjIntervalsPending.clear();\n}\n\n',
     '    g_texObjIntervalsRebuildAll = false;\n    g_texObjIntervalsPending.clear();\n    g_texObjIntervalsStale.store(false, std::memory_order_release);\n}\n\n'),
    ('src/hle/gx/gx_objects.cpp',
     '    slot.pendingIntervalUpdate = true;\n    g_texObjIntervalsPending.push_back(&slot);\n}\n\n',
     '    slot.pendingIntervalUpdate = true;\n    g_texObjIntervalsPending.push_back(&slot);\n    g_texObjIntervalsStale.store(true, std::memory_order_relaxed);\n}\n\n'),
    ('src/hle/gx/gx_objects.cpp',
     '        }\n    }\n    g_texObjIntervalsPending.clear();\n}\n\nstatic bool TlutObjIndexed(const TlutObjMeta& meta) {\n',
     '        }\n    }\n    g_texObjIntervalsPending.clear();\n    g_texObjIntervalsStale.store(false, std::memory_order_release);\n}\n\nstatic bool TlutObjIndexed(const TlutObjMeta& meta) {\n'),
    ('src/hle/gx/gx_objects.cpp',
     '                return true;\n            }\n            MarkTexObjSyncedLocked(*slot);\n            outMeta = *slot;\n',
     '                return true;\n            }\n            ForgetTexObjFast(addr);\n            MarkTexObjSyncedLocked(*slot);\n            outMeta = *slot;\n'),
    ('src/hle/gx/gx_objects.cpp',
     '        if (extractedUsable) {\n            QueueTexObjIntervalUpdate(*slot);\n',
     '        if (extractedUsable) {\n            ForgetTexObjFast(addr);\n            QueueTexObjIntervalUpdate(*slot);\n'),
    ('src/hle/gx/gx_objects.cpp',
     'TexObjMeta& GetTexObjMeta(uint32_t addr) {\n    TexObjSlot& slot = FindOrCreateTexObjSlot(addr);\n    QueueTexObjIntervalUpdate(slot);\n    MarkTexObjSyncedLocked(slot);\n    return slot;\n}\n\n',
     "TexObjMeta& GetTexObjMeta(uint32_t addr) {\n    TexObjSlot& slot = FindOrCreateTexObjSlot(addr);\n    ForgetTexObjFast(addr);\n    QueueTexObjIntervalUpdate(slot);\n    MarkTexObjSyncedLocked(slot);\n    return slot;\n}\n\n// GX__LoadTexObj's last metadata write, GetTexObjMeta(addr) = meta. With the fast path on it leaves\n// the interval index alone when the slot is indexed with exactly the data range this load checked\n// (`dataSize` comes from the same fields and the same GXGetTexBufferSize call the index uses): that\n// patch would find nothing to do, and a load of an unchanged texture then queues nothing, which\n// keeps the DC-flush page filter usable.\nvoid StoreLoadedTexObjMeta(uint32_t addr, const TexObjMeta& meta, uint32_t dataSize) {\n    TexObjSlot& slot = FindOrCreateTexObjSlot(addr);\n    ForgetTexObjFast(addr);\n    const bool indexedAlready = TexObjFastEnabled() && IsUsableTexObjMeta(meta) && slot.inIntervalIndex &&\n                                slot.indexedDataAddr == CanonicalizeGxMainRamAddress(meta.dataAddr) &&\n                                slot.indexedSize == dataSize;\n    if (!indexedAlready) {\n        QueueTexObjIntervalUpdate(slot);\n    }\n    MarkTexObjSyncedLocked(slot);\n    static_cast<TexObjMeta&>(slot) = meta;\n}\n\n// Called by GX__LoadTexObj right after StoreLoadedTexObjMeta, once the load has passed every check:\n// the slot's shadow then holds the guest bytes this metadata came from.\nvoid RememberLoadedTexObj(uint32_t addr, GXTexObj* hostObj, const BoundTexInfo& bound) {\n    const TexObjSlot* slot = FindTexObjSlot(addr);\n    if (slot != nullptr && slot->hasGuestShadow && !slot->needsUpload && slot->host && slot->host->constructed &&\n        slot->host->PublicPtr() == hostObj) {\n        RememberTexObjFast(addr, slot->guestShadow, hostObj, bound);\n    }\n}\n\n"),
    ('src/hle/gx/gx_objects.cpp',
     '    if (!same && TlutObjIndexed(meta)) {\n        g_tlutObjsByData.emplace(canonical, addr);\n',
     '    if (!same && TlutObjIndexed(meta)) {\n        WatchGxDmaRange(canonical, static_cast<uint32_t>(entries) * 2u);\n        g_tlutObjsByData.emplace(canonical, addr);\n'),
    ('src/hle/gx/gx_objects.cpp',
     '    TexObjSlot& slot = FindOrCreateTexObjSlot(addr);\n    // GXInitTexObj/GXInitTexObjCI land here and rewrite the entire guest struct,\n',
     '    TexObjSlot& slot = FindOrCreateTexObjSlot(addr);\n    ForgetTexObjFast(addr);\n    // GXInitTexObj/GXInitTexObjCI land here and rewrite the entire guest struct,\n'),
    ('src/hle/gx/gx_objects.cpp',
     '    TexObjSlot* slot = FindTexObjSlot(addr);\n    if (slot != nullptr && slot->host) {\n',
     '    TexObjSlot* slot = FindTexObjSlot(addr);\n    ForgetTexObjFast(addr);\n    if (slot != nullptr && slot->host) {\n'),
    ('src/hle/gx/gx_objects.cpp',
     '            continue;\n        }\n        it->slot->needsUpload = true;\n    }\n\n    for (auto it = lower; it != g_texObjIntervals.end(); ++it) {\n',
     '            continue;\n        }\n        it->slot->needsUpload = true;\n        ForgetTexObjFast(it->slot->objAddr);\n    }\n\n    for (auto it = lower; it != g_texObjIntervals.end(); ++it) {\n'),
    ('src/hle/gx/gx_objects.cpp',
     '        if (texStart >= dirtyEnd) {\n            break;\n        }\n        it->slot->needsUpload = true;\n    }\n}\n\n// Defined in gx_dl.cpp.\n',
     '        if (texStart >= dirtyEnd) {\n            break;\n        }\n        it->slot->needsUpload = true;\n        ForgetTexObjFast(it->slot->objAddr);\n    }\n}\n\n// Defined in gx_dl.cpp.\n'),
    ('src/hle/gx/gx_objects.cpp',
     '    if (size == 0) {\n        return;\n    }\n    MarkTexObjsDirtyForRange(addr, size);\n    MarkTlutObjsDirtyForRange(addr, size);\n    GxNotifyDisplayListMemoryWrite(addr, size);\n}\n\n',
     '    if (size == 0) {\n        return;\n    }\n    ++g_gxHleCounters.dmaNotifies;\n    // BASARA_GX_DC_FILTER: a range on no page that holds texture data, a TLUT payload or an EFB-copy\n    // destination cannot meet anything the three searches look for (their indexes are watched as they\n    // grow; the texobj one only counts while no update is queued). The display-list granules are\n    // bumped either way.\n    if (DcFilterEnabled() && !g_texObjIntervalsStale.load(std::memory_order_acquire) &&\n        !GxDmaRangeWatched(addr, size)) {\n        ++g_gxHleCounters.dmaNotifiesFiltered;\n    } else {\n        MarkTexObjsDirtyForRange(addr, size);\n        MarkTlutObjsDirtyForRange(addr, size);\n    }\n    GxNotifyDisplayListMemoryWrite(addr, size);\n}\n\n'),
    ('src/hle/gx/gx_texture.cpp',
     '    ++g_gxHleCounters.loadTexObj;\n    std::lock_guard<std::mutex> guard(g_texObjMutex);\n',
     '    ++g_gxHleCounters.loadTexObj;\n    // BASARA_GX_TEXOBJ_FAST: an object whose last full load left an entry, and that nothing has\n    // changed since (the same 32 guest bytes; no GXInitTexObj*, shadow re-read, host rebuild or DMA\n    // write over its data, each of which drops the entry), would take every branch below the same\n    // way again: the binding is all there is left to compare.\n    if (tid < g_boundTexMaps.size()) {\n        if (const TexObjFastEntry* fast = FindTexObjFast(oa)) {\n            ++g_gxHleCounters.loadTexObjFast;\n            const BoundTexInfo bound = fast->bound;\n            const bool canSkipHostLoad = GxTextureBindingContract::SameBinding(g_boundTexMaps[tid], bound);\n            g_boundTexMaps[tid] = bound;\n            if (!canSkipHostLoad) {\n                ++g_gxHleCounters.loadTexObjHost;\n                try {\n                    GXLoadTexObj(fast->hostObj, (GXTexMapID)tid);\n                } catch (const std::exception& ex) {\n                    std::lock_guard<std::mutex> guard(g_texObjMutex);\n                    if (s_hostExceptionLogCount++ < 64) {\n                        RT_LOGF(RT_TAG_GX,\n                                "GXLoadTexObj rejected reason=host-exception (%s) oa=0x%08X tid=%u fmt=0x%X %ux%u data=0x%08X\\n",\n                                ex.what(), oa, tid, bound.format, bound.width, bound.height, bound.dataAddr);\n                    }\n                    BindUnloadableTexturePlaceholder(tid);\n                    return;\n                } catch (...) {\n                    std::lock_guard<std::mutex> guard(g_texObjMutex);\n                    if (s_hostExceptionLogCount++ < 64) {\n                        RT_LOGF(RT_TAG_GX,\n                                "GXLoadTexObj rejected reason=host-exception-unknown oa=0x%08X tid=%u fmt=0x%X %ux%u data=0x%08X\\n",\n                                oa, tid, bound.format, bound.width, bound.height, bound.dataAddr);\n                    }\n                    BindUnloadableTexturePlaceholder(tid);\n                    return;\n                }\n            }\n            TexStatRecord(bound.format, true, false);\n            try { uint32_t gd = Memory::Read32(kGXDataPtrAddr); if (gd) { Memory::Write32(gd + 0x5FCu, Memory::Read32(gd + 0x5FCu) | 1u); Memory::Write16(gd + 2, 0); } } catch (...) {}\n            return;\n        }\n    }\n    std::lock_guard<std::mutex> guard(g_texObjMutex);\n'),
    ('src/hle/gx/gx_texture.cpp',
     '        g_boundTexMaps[tid] = newBound;\n        GetTexObjMeta(oa) = meta;\n        if (!canSkipHostLoad) {\n',
     '        g_boundTexMaps[tid] = newBound;\n        StoreLoadedTexObjMeta(oa, meta, size);\n        // The next load of this object may take the fast path above: only after a load that passed\n        // every check, with the data in reach and the host object describing the same image, so\n        // that the next full load would find nothing to set up again.\n        if (TexObjFastEnabled() && dp != nullptr && GXGetTexObjWidth(obj) == meta.width &&\n            GXGetTexObjHeight(obj) == meta.height && static_cast<uint32_t>(GXGetTexObjFmt(obj)) == meta.format) {\n            RememberLoadedTexObj(oa, obj, newBound);\n        }\n        if (!canSkipHostLoad) {\n'),
    ('src/hle/gx/gx_copy.cpp',
     '    std::lock_guard<std::mutex> guard(g_efbCopyDestinationsMutex);\n    g_efbCopyDestinations[CanonicalizeGxMainRamAddress(addr)] = size;\n',
     '    std::lock_guard<std::mutex> guard(g_efbCopyDestinationsMutex);\n    // Before the entry: a flush over it must not be filtered out once it is there.\n    WatchGxDmaRange(addr, size);\n    g_efbCopyDestinations[CanonicalizeGxMainRamAddress(addr)] = size;\n'),
    ('src/hle/gx/gx_stubs.cpp',
     '                  "vtx desc %.0f applied %.0f skipped, vtx fmt %.0f applied %.0f skipped, %.0f raw publishes, "\n                  "%.0f array packs (+%.0f xf), %.0f GXLoadTexObj (%.0f to aurora), %.0f fifo writes",\n                  c.dlCalls / n, c.dlCacheHits / n, (c.dlCalls - c.dlCacheHits - c.dlRegisterOnlyHits) / n,\n',
     '                  "vtx desc %.0f applied %.0f skipped, vtx fmt %.0f applied %.0f skipped, %.0f raw publishes, "\n                  "%.0f array packs (+%.0f xf), %.0f GXLoadTexObj (%.0f fast, %.0f to aurora), %.0f fifo writes, "\n                  "%.0f DMA notifications (%.0f filtered)",\n                  c.dlCalls / n, c.dlCacheHits / n, (c.dlCalls - c.dlCacheHits - c.dlRegisterOnlyHits) / n,\n'),
    ('src/hle/gx/gx_stubs.cpp',
     '                  c.vtxDescApplied / n, c.vtxDescSkipped / n, c.vtxFmtApplied / n, c.vtxFmtSkipped / n,\n                  c.vtxRawPublishes / n, c.arrayPacks / n, c.xfArrayCopies / n, c.loadTexObj / n,\n                  c.loadTexObjHost / n, c.fifoWrites / n);\n}\n\n',
     '                  c.vtxDescApplied / n, c.vtxDescSkipped / n, c.vtxFmtApplied / n, c.vtxFmtSkipped / n,\n                  c.vtxRawPublishes / n, c.arrayPacks / n, c.xfArrayCopies / n, c.loadTexObj / n,\n                  c.loadTexObjFast / n, c.loadTexObjHost / n, c.fifoWrites / n, c.dmaNotifies / n,\n                  c.dmaNotifiesFiltered / n);\n}\n\n'),
    # 1.0.7 gxb: dev13's keepers in the FIFO parser. A raw direct draw that spans many gather-pipe writes is sized
    # once and latched (rawPacketBytesPending) while vtxStateGeneration says the vertex state it was sized with holds
    # (BASARA_GX_RAW_PENDING=0 sizes it on every write as before); indexed components are read from guest memory once.
    ('src/hle/gx/gx_internal.h',
     '    size_t fifoReadOffset = 0;\n    size_t fifoByteCount = 0;\n',
     "    size_t fifoReadOffset = 0;\n    size_t fifoByteCount = 0;\n    // A raw direct draw packet at the queue's front still arriving: its full size, so the writes\n    // until then only append (0: none). Nothing behind it can be parsed before it anyway. The size\n    // comes from the vertex state, so it holds only while vtxStateGeneration is still\n    // rawPacketGeneration, the generation it was taken at.\n    size_t rawPacketBytesPending = 0;\n    uint32_t rawPacketGeneration = 0;\n"),
    ('src/hle/gx/gx_fifo.cpp',
     '        const int count = static_cast<int>(AttrCompCount(GX_VA_POS, fmt, 0u));\n        const int step = GetCompSizeBytes(fmt.type);\n        uint32_t addr = baseAddr;\n        for (int i = 0; i < count; ++i, addr += step) {\n            comps[i] = ReadArrayComp(addr, fmt.type, fmt.frac);\n            rawComps[i] = ReadArrayRawComp(addr, fmt.type);\n        }\n',
     '        const int count = static_cast<int>(AttrCompCount(GX_VA_POS, fmt, 0u));\n        const int step = GetCompSizeBytes(fmt.type);\n        uint32_t addr = baseAddr;\n        for (int i = 0; i < count; ++i, addr += step) {\n            // One guest read: ReadArrayComp is ConvertCompToFloat of this same raw value.\n            rawComps[i] = ReadArrayRawComp(addr, fmt.type);\n            comps[i] = ConvertCompToFloat(rawComps[i], fmt.type, fmt.frac);\n        }\n'),
    ('src/hle/gx/gx_fifo.cpp',
     '        const int count = static_cast<int>(AttrCompCount(GX_VA_NRM, fmt, 0u));\n        const int step = GetCompSizeBytes(fmt.type);\n        uint32_t addr = baseAddr;\n        for (int i = 0; i < count; ++i, addr += step) {\n            comps[i] = ReadArrayComp(addr, fmt.type, fmt.frac);\n            rawComps[i] = ReadArrayRawComp(addr, fmt.type);\n        }\n',
     '        const int count = static_cast<int>(AttrCompCount(GX_VA_NRM, fmt, 0u));\n        const int step = GetCompSizeBytes(fmt.type);\n        uint32_t addr = baseAddr;\n        for (int i = 0; i < count; ++i, addr += step) {\n            rawComps[i] = ReadArrayRawComp(addr, fmt.type);\n            comps[i] = ConvertCompToFloat(rawComps[i], fmt.type, fmt.frac);\n        }\n'),
    ('src/hle/gx/gx_fifo.cpp',
     '        const int count = static_cast<int>(AttrCompCount(GX_VA_TEX0, fmt, 0u));\n        const int step = GetCompSizeBytes(fmt.type);\n        uint32_t addr = baseAddr;\n        for (int i = 0; i < count; ++i, addr += step) {\n            comps[i] = ReadArrayComp(addr, fmt.type, fmt.frac);\n            rawComps[i] = ReadArrayRawComp(addr, fmt.type);\n        }\n',
     '        const int count = static_cast<int>(AttrCompCount(GX_VA_TEX0, fmt, 0u));\n        const int step = GetCompSizeBytes(fmt.type);\n        uint32_t addr = baseAddr;\n        for (int i = 0; i < count; ++i, addr += step) {\n            rawComps[i] = ReadArrayRawComp(addr, fmt.type);\n            comps[i] = ConvertCompToFloat(rawComps[i], fmt.type, fmt.frac);\n        }\n'),
    ('src/hle/gx/gx_fifo.cpp',
     '// `val` is a raw big-endian bit pattern: the FIFO stream is type-agnostic, and\n// the float entry point converts before it gets here.\nvoid HleFifoWrite(u32 val, uint32_t sizeBytes) {\n',
     '// dev13\'s latch on a raw direct draw that is still arriving (rawPacketBytesPending). Off\n// (BASARA_GX_RAW_PENDING=0), every write sizes it again, as before. Read on the first such draw,\n// after main() has applied env.txt.\nstatic bool RawPacketLatchEnabled() {\n    static const bool s_on = [] {\n        const char* env = std::getenv("BASARA_GX_RAW_PENDING");\n        const bool on = env == nullptr || env[0] != \'0\';\n        RT_LOGF(RT_TAG_GX, "raw FIFO draw latch %s\\n", on ? "on" : "off");\n        return on;\n    }();\n    return s_on;\n}\n\n// `val` is a raw big-endian bit pattern: the FIFO stream is type-agnostic, and\n// the float entry point converts before it gets here.\nvoid HleFifoWrite(u32 val, uint32_t sizeBytes) {\n'),
    ('src/hle/gx/gx_fifo.cpp',
     '    auto resetFifoBuffer = [&]() {\n        g_hleGxState.fifoReadOffset = 0;\n        g_hleGxState.fifoByteCount = 0;\n    };\n',
     '    auto resetFifoBuffer = [&]() {\n        g_hleGxState.fifoReadOffset = 0;\n        g_hleGxState.fifoByteCount = 0;\n        g_hleGxState.rawPacketBytesPending = 0;\n    };\n'),
    ('src/hle/gx/gx_fifo.cpp',
     '    pushBytes(val, sizeBytes == 0 ? 4 : sizeBytes);\n\n',
     '    pushBytes(val, sizeBytes == 0 ? 4 : sizeBytes);\n\n    // A raw draw packet still arriving: every write of it used to walk the 26 attributes again for\n    // its size (a battle draw of 2.4 KB is ~600 writes), and the loop below would only stop at it\n    // once more. That walk reads nothing but vtxDesc and vtxAttrFmt, and every change to those bumps\n    // vtxStateGeneration, so while the generation holds the answer would be the same.\n    if (g_hleGxState.rawPacketBytesPending != 0) {\n        if (!g_hleGxState.inBegin && g_hleGxState.fifoByteCount < g_hleGxState.rawPacketBytesPending &&\n            g_hleGxState.rawPacketGeneration == g_hleGxState.vtxStateGeneration) {\n            return;\n        }\n        g_hleGxState.rawPacketBytesPending = 0;\n    }\n\n'),
    ('src/hle/gx/gx_fifo.cpp',
     '                if (g_hleGxState.fifoByteCount < packetBytes) {\n                    break;\n                }\n',
     '                if (g_hleGxState.fifoByteCount < packetBytes) {\n                    if (RawPacketLatchEnabled()) {\n                        g_hleGxState.rawPacketBytesPending = packetBytes;\n                        g_hleGxState.rawPacketGeneration = g_hleGxState.vtxStateGeneration;\n                    }\n                    break;\n                }\n'),
    ('src/hle/gx/gx_vertex.cpp',
     '    g_hleGxState.fifoByteCount=0; g_hleGxState.ResetVertex();\n',
     '    g_hleGxState.fifoByteCount=0; g_hleGxState.rawPacketBytesPending = 0; g_hleGxState.ResetVertex();\n'),
    ('src/hle/gx/gx_stream_common.h',
     '            comps[out] = ReadArrayComp(addr, fmt.type, fmt.frac);\n            rawComps[out] = ReadArrayRawComp(addr, fmt.type);\n',
     '            rawComps[out] = ReadArrayRawComp(addr, fmt.type);\n            comps[out] = ConvertCompToFloat(rawComps[out], fmt.type, fmt.frac);\n'),
    # 1.0.7 gxb: GX-2, the display-list scan cache with split records (BASARA_GX_SCAN_V2, on unless 0; BASARA_DL_SOFT
    # keeps the old path). The new path is runtime/src/hle/gx/gx_dl_scan_v2.inc, included by gx_dl.cpp; these entries
    # hook it in, give the scan a read-order output, move the BASARA_LOG_VPOS array diagnostics into a function both
    # paths call, and make the display-list caches plain statics (BASARA_GX_HLE_THREAD_CHECK=1 logs another thread).
    ('src/hle/gx/gx_dl.cpp',
     'struct DlCpWrite {\n    uint8_t reg = 0;\n    uint32_t value = 0;\n};\n',
     "struct DlCpWrite {\n    uint8_t reg = 0;\n    uint32_t value = 0;\n};\n\n// The scan's read order (DlIndexScanVisitor::outReadOrder): whether a CP write follows a command that\n// reads the vertex or array state. If none does, interpreting the list from the state its CP writes\n// leave decodes every command as from the state before them.\nconstexpr uint8_t kDlScanSawStateRead = 1;\nconstexpr uint8_t kDlScanCpWriteAfterRead = 2;\n"),
    ('src/hle/gx/gx_dl.cpp',
     'static DlScanCacheState& DlScanCache() {\n    static thread_local DlScanCacheState s_cache;\n    return s_cache;\n}\n',
     "// A plain static, like the scan's layout cache and the flatten scratch: GX HLE runs on the game thread\n// only (guest threads are fibers on it). As thread_local in a dlopen'ed library each access was a call\n// into the dynamic TLS resolver. BASARA_GX_HLE_THREAD_CHECK=1 logs a display list from another thread.\nstatic DlScanCacheState& DlScanCache() {\n    static DlScanCacheState s_cache;\n    return s_cache;\n}\n"),
    ('src/hle/gx/gx_dl.cpp',
     '    static std::array<ScanLayoutCacheEntry, 8>& LayoutCache() {\n        static thread_local std::array<ScanLayoutCacheEntry, 8> cache;\n        return cache;\n    }\n    static uint32_t NextLayoutGeneration() {\n        static thread_local uint32_t counter = 0;\n        return ++counter;\n    }\n',
     '    static std::array<ScanLayoutCacheEntry, 8>& LayoutCache() {\n        static std::array<ScanLayoutCacheEntry, 8> cache;\n        return cache;\n    }\n    static uint32_t NextLayoutGeneration() {\n        static uint32_t counter = 0;\n        return ++counter;\n    }\n'),
    ('src/hle/gx/gx_dl.cpp',
     '    const ScanLayoutCacheEntry* pendingLayout = nullptr;\n',
     '    const ScanLayoutCacheEntry* pendingLayout = nullptr;\n    // When given, kDlScanSawStateRead once a draw or an indexed XF load has gone by, and\n    // kDlScanCpWriteAfterRead once a CP write follows one. Shared with nested walks.\n    uint8_t* outReadOrder = nullptr;\n'),
    ('src/hle/gx/gx_dl.cpp',
     '    bool OnCpReg(const uint8_t*, uint8_t reg, uint32_t value) {\n        if (outHasCpWrites) *outHasCpWrites = true;\n',
     '    bool OnCpReg(const uint8_t*, uint8_t reg, uint32_t value) {\n        if (outReadOrder && (*outReadOrder & kDlScanSawStateRead)) *outReadOrder |= kDlScanCpWriteAfterRead;\n        if (outHasCpWrites) *outHasCpWrites = true;\n'),
    ('src/hle/gx/gx_dl.cpp',
     '    bool OnIndexedXf(const uint8_t*, uint8_t cmd, uint32_t value) {\n        const int attr =\n',
     '    bool OnIndexedXf(const uint8_t*, uint8_t cmd, uint32_t value) {\n        if (outReadOrder) *outReadOrder |= kDlScanSawStateRead;\n        const int attr =\n'),
    ('src/hle/gx/gx_dl.cpp',
     '                                         outHasCpWrites, outCpWrites};\n                if (!WalkDisplayList(nested, size, child, depth + 1)) return false;\n',
     '                                         outHasCpWrites, outCpWrites};\n                child.outReadOrder = outReadOrder;\n                if (!WalkDisplayList(nested, size, child, depth + 1)) return false;\n'),
    ('src/hle/gx/gx_dl.cpp',
     '                uint32_t&) {\n        ScanDLVerticesMaxIndices(vertices, vtxCount, pendingLayout->indexedSteps,\n',
     '                uint32_t&) {\n        if (outReadOrder) *outReadOrder |= kDlScanSawStateRead;\n        ScanDLVerticesMaxIndices(vertices, vtxCount, pendingLayout->indexedSteps,\n'),
    ('src/hle/gx/gx_dl.cpp',
     '                                      bool* outHasArrayStateWrites, bool* outHasCpWrites,\n                                      std::vector<DlCpWrite>* outCpWrites) {\n    DlIndexScanVisitor visitor{maxIdx,         sawIdx,         maxXfIdx,\n                               maxXfBytes,     sawXfIdx,       outFmt,\n                               outFmtMixed,    outHasNestedDl, outHasArrayStateWrites,\n                               outHasCpWrites, outCpWrites};\n    return WalkDisplayList(data, nbytes, visitor, 0);\n',
     '                                      bool* outHasArrayStateWrites, bool* outHasCpWrites,\n                                      std::vector<DlCpWrite>* outCpWrites, uint8_t* outReadOrder = nullptr) {\n    DlIndexScanVisitor visitor{maxIdx,         sawIdx,         maxXfIdx,\n                               maxXfBytes,     sawXfIdx,       outFmt,\n                               outFmtMixed,    outHasNestedDl, outHasArrayStateWrites,\n                               outHasCpWrites, outCpWrites};\n    visitor.outReadOrder = outReadOrder;\n    return WalkDisplayList(data, nbytes, visitor, 0);\n'),
    ('src/hle/gx/gx_dl.cpp',
     'static std::vector<uint8_t>& FlattenDisplayListScratch() {\n    static thread_local std::vector<uint8_t> s_scratch;\n    return s_scratch;\n}\n',
     'static std::vector<uint8_t>& FlattenDisplayListScratch() {\n    static std::vector<uint8_t> s_scratch;\n    return s_scratch;\n}\n'),
    ('src/hle/gx/gx_dl.cpp',
     'static bool ApplyAuroraArraysForDisplayList(const std::array<uint32_t, GX_VA_MAX_ATTR>& maxIdx,\n',
     '// BASARA_LOG_VPOS: what the indexed arrays a display list draws from hold. Both display-list paths\n// call it, for each array they apply.\nstatic void RecordIndexedArrayDiag(GXAttr gxAttr, const VtxAttrFmt& fmt, const HleGxState::VtxArray& arr,\n                                   uint32_t count) {\n    if (gxAttr == GX_VA_POS && fmt.type == GX_F32) {\n        const int n = fmt.cnt == GX_POS_XY ? 2 : 3;\n        for (uint32_t i = 0; i < count; ++i) {\n            float comps[3]{};\n            for (int c = 0; c < n; ++c) {\n                comps[c] = ReadArrayComp(arr.base + i * arr.stride + c * 4u, GX_F32, 0);\n            }\n            VPosDiagRecord(arr.base, arr.stride, i, comps, n, true);\n        }\n    }\n    if (gxAttr == GX_VA_NRM || gxAttr == GX_VA_CLR0) {\n        struct AttrStat { uint64_t n = 0; double len = 0, rgba[4]{}; uint64_t shortLen = 0; uint32_t base = 0, stride = 0, type = 0; };\n        static AttrStat s_stat[2][2];\n        static auto s_last = std::chrono::steady_clock::now();\n        const uint32_t posBase = g_hleGxState.vtxArray[GX_VA_POS].base;\n        const int isChar = (posBase >= 0x81200000u && posBase < 0x81400000u) ? 1 : 0;\n        AttrStat& st = s_stat[gxAttr == GX_VA_NRM ? 0 : 1][isChar];\n        st.base = arr.base;\n        st.stride = arr.stride;\n        st.type = static_cast<uint32_t>(fmt.type) | (static_cast<uint32_t>(fmt.cnt) << 4) | (static_cast<uint32_t>(fmt.frac) << 8);\n        for (uint32_t i = 0; i < count; ++i) {\n            const uint32_t a = arr.base + i * arr.stride;\n            if (gxAttr == GX_VA_NRM) {\n                const float x = ReadArrayComp(a, fmt.type, fmt.frac);\n                const float y = ReadArrayComp(a + GetCompSizeBytes(fmt.type), fmt.type, fmt.frac);\n                const float z = ReadArrayComp(a + 2 * GetCompSizeBytes(fmt.type), fmt.type, fmt.frac);\n                const double l = std::sqrt(double(x) * x + double(y) * y + double(z) * z);\n                st.len += l;\n                st.shortLen += l < 0.5 ? 1 : 0;\n            } else {\n                for (int c = 0; c < 4; ++c) st.rgba[c] += Memory::Read8(a + c);\n            }\n            ++st.n;\n        }\n        const auto now = std::chrono::steady_clock::now();\n        if (now - s_last >= std::chrono::seconds(2)) {\n            s_last = now;\n            for (int k = 0; k < 2; ++k) {\n                const AttrStat& s = s_stat[0][k];\n                const AttrStat& c = s_stat[1][k];\n                RT_LOGF(RT_TAG_GX,\n                        "vattr %s nrm n=%llu avgLen=%.3f short=%llu base=%08X str=%u fmt=%X | clr0 n=%llu avg=(%.0f %.0f %.0f %.0f) base=%08X str=%u fmt=%X\\n",\n                        k ? "CHAR" : "other", (unsigned long long)s.n, s.n ? s.len / s.n : 0.0,\n                        (unsigned long long)s.shortLen, s.base, s.stride, s.type, (unsigned long long)c.n,\n                        c.n ? c.rgba[0] / c.n : 0.0, c.n ? c.rgba[1] / c.n : 0.0, c.n ? c.rgba[2] / c.n : 0.0,\n                        c.n ? c.rgba[3] / c.n : 0.0, c.base, c.stride, c.type);\n            }\n            for (auto& row : s_stat) for (auto& s : row) s = AttrStat{};\n        }\n    }\n}\n\nstatic bool ApplyAuroraArraysForDisplayList(const std::array<uint32_t, GX_VA_MAX_ATTR>& maxIdx,\n'),
    ('src/hle/gx/gx_dl.cpp',
     '        if (gxAttr == GX_VA_POS && fmt.type == GX_F32 && VPosDiagEnabled()) {\n            const int n = fmt.cnt == GX_POS_XY ? 2 : 3;\n            for (uint32_t i = 0; i < count; ++i) {\n                float comps[3]{};\n                for (int c = 0; c < n; ++c) {\n                    comps[c] = ReadArrayComp(arr.base + i * arr.stride + c * 4u, GX_F32, 0);\n                }\n                VPosDiagRecord(arr.base, arr.stride, i, comps, n, true);\n            }\n        }\n        if ((gxAttr == GX_VA_NRM || gxAttr == GX_VA_CLR0) && VPosDiagEnabled()) {\n            struct AttrStat { uint64_t n = 0; double len = 0, rgba[4]{}; uint64_t shortLen = 0; uint32_t base = 0, stride = 0, type = 0; };\n            static AttrStat s_stat[2][2];\n            static auto s_last = std::chrono::steady_clock::now();\n            const uint32_t posBase = g_hleGxState.vtxArray[GX_VA_POS].base;\n            const int isChar = (posBase >= 0x81200000u && posBase < 0x81400000u) ? 1 : 0;\n            AttrStat& st = s_stat[gxAttr == GX_VA_NRM ? 0 : 1][isChar];\n            st.base = arr.base;\n            st.stride = arr.stride;\n            st.type = static_cast<uint32_t>(fmt.type) | (static_cast<uint32_t>(fmt.cnt) << 4) | (static_cast<uint32_t>(fmt.frac) << 8);\n            for (uint32_t i = 0; i < count; ++i) {\n                const uint32_t a = arr.base + i * arr.stride;\n                if (gxAttr == GX_VA_NRM) {\n                    const float x = ReadArrayComp(a, fmt.type, fmt.frac);\n                    const float y = ReadArrayComp(a + GetCompSizeBytes(fmt.type), fmt.type, fmt.frac);\n                    const float z = ReadArrayComp(a + 2 * GetCompSizeBytes(fmt.type), fmt.type, fmt.frac);\n                    const double l = std::sqrt(double(x) * x + double(y) * y + double(z) * z);\n                    st.len += l;\n                    st.shortLen += l < 0.5 ? 1 : 0;\n                } else {\n                    for (int c = 0; c < 4; ++c) st.rgba[c] += Memory::Read8(a + c);\n                }\n                ++st.n;\n            }\n            const auto now = std::chrono::steady_clock::now();\n            if (now - s_last >= std::chrono::seconds(2)) {\n                s_last = now;\n                for (int k = 0; k < 2; ++k) {\n                    const AttrStat& s = s_stat[0][k];\n                    const AttrStat& c = s_stat[1][k];\n                    RT_LOGF(RT_TAG_GX,\n                            "vattr %s nrm n=%llu avgLen=%.3f short=%llu base=%08X str=%u fmt=%X | clr0 n=%llu avg=(%.0f %.0f %.0f %.0f) base=%08X str=%u fmt=%X\\n",\n                            k ? "CHAR" : "other", (unsigned long long)s.n, s.n ? s.len / s.n : 0.0,\n                            (unsigned long long)s.shortLen, s.base, s.stride, s.type, (unsigned long long)c.n,\n                            c.n ? c.rgba[0] / c.n : 0.0, c.n ? c.rgba[1] / c.n : 0.0, c.n ? c.rgba[2] / c.n : 0.0,\n                            c.n ? c.rgba[3] / c.n : 0.0, c.base, c.stride, c.type);\n                }\n                for (auto& row : s_stat) for (auto& s : row) s = AttrStat{};\n            }\n        }\n',
     '        if (VPosDiagEnabled()) {\n            RecordIndexedArrayDiag(gxAttr, fmt, arr, count);\n        }\n'),
    ('src/hle/gx/gx_dl.cpp',
     'extern "C" void GX__CallDisplayList_80172f64(uint32_t listAddr, uint32_t nbytes) {\n    ++g_gxHleCounters.dlCalls;\n    if (nbytes == 0 || listAddr == 0) return;\n    try {\n        const uint8_t* list = static_cast<const uint8_t*>(GuestToHostPtr(listAddr, nbytes));\n        if (!list) return;\n',
     '// The default path, BASARA_GX_SCAN_V2: split scan-cache records, arrays applied from the ones a list\n// uses. In a file of its own, so the body below stays the old path as it was.\n#include "gx_dl_scan_v2.inc"\n\nextern "C" void GX__CallDisplayList_80172f64(uint32_t listAddr, uint32_t nbytes) {\n    ++g_gxHleCounters.dlCalls;\n    if (nbytes == 0 || listAddr == 0) return;\n    CheckGxHleThread();\n    try {\n        const uint8_t* list = static_cast<const uint8_t*>(GuestToHostPtr(listAddr, nbytes));\n        if (!list) return;\n        if (DlScanV2Enabled()) {\n            CallDisplayListV2(list, listAddr, nbytes);\n            return;\n        }\n'),
    # 1.0.7 gxb: GX-7, packed arrays in an arena (BASARA_GX_ARENA, on unless 0; in gx_dl_scan_v2.inc). The gxhle
    # line counts how often packing waited for the GX thread, on either path.
    ('src/hle/gx/gx_internal.h',
     "    uint64_t xfArrayCopies = 0;        // ... and the XF variant's matrix palette copies\n",
     "    uint64_t xfArrayCopies = 0;        // ... and the XF variant's matrix palette copies\n    uint64_t arrayPackWaits = 0;       // ... times one of those waited for the GX thread to finish with a copy\n"),
    ('src/hle/gx/gx_stubs.cpp',
     '                  "%.0f array packs (+%.0f xf), %.0f GXLoadTexObj (%.0f fast, %.0f to aurora), %.0f fifo writes, "\n',
     '                  "%.0f array packs (+%.0f xf, %.2f waits), %.0f GXLoadTexObj (%.0f fast, %.0f to aurora), %.0f fifo writes, "\n'),
    ('src/hle/gx/gx_stubs.cpp',
     '                  c.vtxRawPublishes / n, c.arrayPacks / n, c.xfArrayCopies / n, c.loadTexObj / n,\n',
     '                  c.vtxRawPublishes / n, c.arrayPacks / n, c.xfArrayCopies / n, c.arrayPackWaits / n, c.loadTexObj / n,\n'),
    ('src/hle/gx/gx_dl.cpp',
     '        auto& slot = s_packedArrays[attr][++s_packedArrayCursor[attr] % (s_gxThread ? kPackedSlots : 2u)];\n        if (slot.fence != 0) {\n            if (!AuroraGxStreamMarkReached(slot.fence)) AuroraGxWaitStreamMark(slot.fence);\n',
     '        auto& slot = s_packedArrays[attr][++s_packedArrayCursor[attr] % (s_gxThread ? kPackedSlots : 2u)];\n        if (slot.fence != 0) {\n            if (!AuroraGxStreamMarkReached(slot.fence)) {\n                ++g_gxHleCounters.arrayPackWaits;\n                AuroraGxWaitStreamMark(slot.fence);\n            }\n'),
    ('src/hle/gx/gx_dl.cpp',
     '            auto& slot = s_xfPackedArrays[xfIdx][++s_xfPackedCursor[xfIdx] % kXfPackedSlots];\n            if (slot.fence != 0) {\n                if (!AuroraGxStreamMarkReached(slot.fence)) AuroraGxWaitStreamMark(slot.fence);\n',
     '            auto& slot = s_xfPackedArrays[xfIdx][++s_xfPackedCursor[xfIdx] % kXfPackedSlots];\n            if (slot.fence != 0) {\n                if (!AuroraGxStreamMarkReached(slot.fence)) {\n                    ++g_gxHleCounters.arrayPackWaits;\n                    AuroraGxWaitStreamMark(slot.fence);\n                }\n'),
    # 1.0.7: leaf natives (the int64 -> double helper) called straight from InvokeDirectCpu, without the
    # non-volatile guards and context scope the general native path adds.
    ('include/abi_bridge.h',
     'template <uint32_t Target>\nstruct KnownTypedNativeCpuCall {\n    static constexpr bool kAvailable = false;\n};\n',
     'template <uint32_t Target>\nstruct KnownTypedNativeCpuCall {\n    static constexpr bool kAvailable = false;\n};\n\n// Natives that read and write only volatile registers of the context they are given (r0, r3-r12, f0-f13,\n// cr0/1/5-7, xer, ctr), never call guest code and never look up the current context: InvokeDirectCpu\n// calls them straight, without the non-volatile register guards or the context scope (those cost more\n// than such a small function). Keyed to Utage\'s own addresses.\ntemplate <uint32_t Target>\nstruct KnownLeafNativeCpuCall {\n    static constexpr bool kAvailable = false;\n};\n\nextern "C" void S3hCvtSllDbl_HLE_8081d330(CpuContext* ctx);\ntemplate <>\nstruct KnownLeafNativeCpuCall<0x8081D330u> {  // __cvt_sll_dbl, hle/c_string.cpp: r3, r4, f1\n    static constexpr bool kAvailable = true;\n    static constexpr void (*Entry)(CpuContext*) = &S3hCvtSllDbl_HLE_8081d330;\n};\n'),
    ('include/abi_bridge.h',
     '    CpuContext* cpu = ctx ? ctx : &GetPersistentCpuContext();\n    ApplyRuntimeCallOptions(Target, cpu);\n    if constexpr (KnownNativeCpuCall<Target>::kAvailable) {\n',
     '    CpuContext* cpu = ctx ? ctx : &GetPersistentCpuContext();\n    ApplyRuntimeCallOptions(Target, cpu);\n    if constexpr (KnownLeafNativeCpuCall<Target>::kAvailable) {\n        KnownLeafNativeCpuCall<Target>::Entry(cpu);\n        return;\n    }\n    if constexpr (KnownNativeCpuCall<Target>::kAvailable) {\n'),
    # Audio latency (1.0.7, "suara telat"): AAudio opens at the device's own rate and the stretcher's
    # 32 kHz output is converted to it (AudioRateConverter), since at 32 kHz every phone's log showed
    # "none (asked low latency)": the normal mixer path, tens of ms later than the low-latency one.
    # BASARA_AUDIO_DEVICE_RATE=0 keeps 32 kHz. The log gets a latency line (device + stretcher).
    ('include/audio_stretcher.h',
     '    Stats TakeStats();\n',
     "    Stats TakeStats();\n    // What a push waits before it is heard from the stretcher: the backlog past the analysis position\n    // plus the output made but not yet pulled, in ms at the game's rate.\n    float BufferedMs() const;\n"),
    ('include/audio_stretcher.h',
     '    Stats m_stats;\n    bool m_statsFresh = true;\n};\n',
     "    Stats m_stats;\n    bool m_statsFresh = true;\n};\n\n// Sample rate conversion for the host output (stereo int16, windowed sinc, 32 taps): the game mixes at\n// 32 kHz, and only the device's own rate (48 kHz on the phones so far) gets AAudio's low-latency path.\n// Adds half the filter (16 input frames, 0.5 ms). Not thread-safe: the caller locks.\nclass AudioRateConverter {\npublic:\n    void Reset(uint32_t inRate, uint32_t outRate);\n    // Input frames Push must add before Convert can write frameCount output frames.\n    size_t InputNeeded(size_t frameCount) const;\n    void Push(const int16_t* frames, size_t frameCount);\n    // Writes frameCount frames; silence for any it has no input for.\n    void Convert(int16_t* out, size_t frameCount);\n\nprivate:\n    static constexpr int kHalfTaps = 16;\n    static constexpr int kPhases = 128;\n    std::vector<float> m_table;  // kPhases + 1 rows of 2 * kHalfTaps taps, each row summing to 1\n    std::vector<float> m_in;     // interleaved stereo, frame 0 = oldest kept\n    double m_pos = 0.0;          // input position of the next output frame\n    double m_step = 1.0;         // input frames per output frame\n};\n"),
    ('src/audio_stretcher.cpp',
     'AudioStretcher::Stats AudioStretcher::TakeStats() {\n    Stats stats = m_stats;\n    m_stats = {};\n    m_statsFresh = true;\n    return stats;\n}\n',
     'AudioStretcher::Stats AudioStretcher::TakeStats() {\n    Stats stats = m_stats;\n    m_stats = {};\n    m_statsFresh = true;\n    return stats;\n}\n\nfloat AudioStretcher::BufferedMs() const {\n    if (m_rate == 0) {\n        return 0.0f;\n    }\n    const double backlog = static_cast<double>(m_in.size() / 2) - m_nominal;\n    const double made = static_cast<double>((m_out.size() - m_outPos) / 2);\n    return static_cast<float>((std::max(0.0, backlog) + made) * 1000.0 / m_rate);\n}\n\nvoid AudioRateConverter::Reset(uint32_t inRate, uint32_t outRate) {\n    constexpr double kPi = 3.14159265358979323846;\n    constexpr int taps = 2 * kHalfTaps;\n    m_step = static_cast<double>(inRate) / static_cast<double>(outRate);\n    // A little under the lower Nyquist: 14.7 kHz for 32 -> 48 kHz (flat to 13 kHz).\n    const double cutoff = 0.92 * std::min(1.0, 1.0 / m_step);\n    m_table.assign(static_cast<size_t>(kPhases + 1) * taps, 0.0f);\n    for (int p = 0; p <= kPhases; ++p) {\n        const double frac = static_cast<double>(p) / kPhases;\n        double row[taps];\n        double sum = 0.0;\n        for (int t = 0; t < taps; ++t) {\n            // Tap t reads input frame floor(pos) + t - kHalfTaps + 1, x frames from the output position.\n            const double x = static_cast<double>(t - kHalfTaps + 1) - frac;\n            const double w = x / kHalfTaps;\n            const double window = std::fabs(w) >= 1.0 ? 0.0\n                                                     : 0.42 + 0.5 * std::cos(kPi * w) + 0.08 * std::cos(2.0 * kPi * w);\n            const double arg = kPi * cutoff * x;\n            row[t] = (x == 0.0 ? 1.0 : std::sin(arg) / arg) * window;\n            sum += row[t];\n        }\n        for (int t = 0; t < taps; ++t) {\n            m_table[static_cast<size_t>(p) * taps + t] = static_cast<float>(row[t] / sum);\n        }\n    }\n    // A silent history before the first input, so the first output frame is the first input frame.\n    m_in.assign(static_cast<size_t>(kHalfTaps) * 2, 0.0f);\n    m_pos = kHalfTaps;\n}\n\nsize_t AudioRateConverter::InputNeeded(size_t frameCount) const {\n    if (frameCount == 0) {\n        return 0;\n    }\n    const double last = m_pos + static_cast<double>(frameCount - 1) * m_step;\n    const int64_t need = static_cast<int64_t>(last) + kHalfTaps + 1;\n    const int64_t have = static_cast<int64_t>(m_in.size() / 2);\n    return need > have ? static_cast<size_t>(need - have) : 0;\n}\n\nvoid AudioRateConverter::Push(const int16_t* frames, size_t frameCount) {\n    const size_t at = m_in.size();\n    m_in.resize(at + frameCount * 2);\n    for (size_t i = 0; i < frameCount * 2; ++i) {\n        m_in[at + i] = static_cast<float>(frames[i]);\n    }\n}\n\nvoid AudioRateConverter::Convert(int16_t* out, size_t frameCount) {\n    constexpr int taps = 2 * kHalfTaps;\n    const int64_t have = static_cast<int64_t>(m_in.size() / 2);\n    for (size_t i = 0; i < frameCount; ++i) {\n        const int64_t base = static_cast<int64_t>(m_pos);\n        if (m_table.empty() || base + kHalfTaps >= have) {\n            std::fill(out + i * 2, out + frameCount * 2, int16_t{0});\n            break;\n        }\n        const double phase = (m_pos - static_cast<double>(base)) * kPhases;\n        const int p = std::min(static_cast<int>(phase), kPhases - 1);\n        const float mix = static_cast<float>(phase - p);\n        const float* c0 = &m_table[static_cast<size_t>(p) * taps];\n        const float* c1 = c0 + taps;\n        const float* src = &m_in[static_cast<size_t>(base - kHalfTaps + 1) * 2];\n        float left = 0.0f;\n        float right = 0.0f;\n        for (int t = 0; t < taps; ++t) {\n            const float c = c0[t] + (c1[t] - c0[t]) * mix;\n            left += src[t * 2] * c;\n            right += src[t * 2 + 1] * c;\n        }\n        out[i * 2] = ToSample(left);\n        out[i * 2 + 1] = ToSample(right);\n        m_pos += m_step;\n    }\n    // Drop the input no later output frame reads, in chunks so the erase stays rare.\n    const int64_t drop = static_cast<int64_t>(m_pos) - kHalfTaps + 1;\n    if (drop >= 4096) {\n        m_in.erase(m_in.begin(), m_in.begin() + drop * 2);\n        m_pos -= static_cast<double>(drop);\n    }\n}\n'),
    ('include/audio_backend.h',
     '    bool TryOpenAAudioLocked(aaudio_performance_mode_t mode);\n',
     '    bool TryOpenAAudioLocked(aaudio_performance_mode_t mode, bool deviceRate = false);\n    void PullConverted(int16_t* out, size_t frames);\n    void LogLatencyLocked();\n'),
    ('include/audio_backend.h',
     '    int32_t m_lastXruns = 0;\n#endif\n',
     "    int32_t m_lastXruns = 0;\n    // The stream's rate when it is the device's own and not the game's (the low-latency path): the\n    // stretcher's output goes through m_converter in the data callback. 0: no conversion.\n    int32_t m_deviceRate = 0;\n    bool m_deviceRateRefused = false;  // the last device-rate open got no low-latency path\n    AudioRateConverter m_converter;    // under m_stretchMutex\n    std::vector<int16_t> m_convertIn;  // the data callback's own\n    uint64_t m_nextLatencyLogMs = 0;\n#endif\n"),
    ('src/audio_backend.cpp',
     '#include <cstring>\n#include <iostream>\n',
     '#include <cstring>\n#include <ctime>\n#include <iostream>\n'),
    ('src/audio_backend.cpp',
     'const char* PerfModeName(aaudio_performance_mode_t mode) {\n',
     '// BASARA_AUDIO_DEVICE_RATE=0: AAudio at the game\'s 32 kHz (1.0.6 and before), not the device\'s own rate.\nbool DeviceRateWanted() {\n    const char* value = std::getenv("BASARA_AUDIO_DEVICE_RATE");\n    return value == nullptr || std::strcmp(value, "0") != 0;\n}\n\nconst char* PerfModeName(aaudio_performance_mode_t mode) {\n'),
    ('src/audio_backend.cpp',
     '#if defined(__ANDROID__)\naaudio_data_callback_result_t AudioBackend::AAudioData(',
     "#if defined(__ANDROID__)\n// The low-latency path at the device's rate: the stretcher's output, converted. The recorder hears it\n// before the conversion, at the game's rate like every other path. Only the data callback calls this.\nvoid AudioBackend::PullConverted(int16_t* out, size_t frames) {\n    size_t pulled = 0;\n    {\n        std::lock_guard<std::mutex> lock(m_stretchMutex);\n        pulled = m_converter.InputNeeded(frames);\n        if (pulled > 0) {\n            m_convertIn.resize(pulled * 2);\n            m_stretcher.Pull(m_convertIn.data(), pulled);\n            m_converter.Push(m_convertIn.data(), pulled);\n        }\n        m_converter.Convert(out, frames);\n    }\n    m_lastPullMs.store(SDL_GetTicks(), std::memory_order_relaxed);\n    if (pulled > 0) {\n        aurora_recorder_audio(m_convertIn.data(), static_cast<uint32_t>(pulled), m_sampleRate);\n    }\n}\n\naaudio_data_callback_result_t AudioBackend::AAudioData("),
    ('src/audio_backend.cpp',
     '    auto* out = static_cast<int16_t*>(audioData);\n    self->PullStretched(out, static_cast<size_t>(numFrames));\n    aurora_recorder_audio(out, static_cast<uint32_t>(numFrames), self->m_sampleRate);\n',
     '    auto* out = static_cast<int16_t*>(audioData);\n    if (self->m_deviceRate != 0) {\n        self->PullConverted(out, static_cast<size_t>(numFrames));\n    } else {\n        self->PullStretched(out, static_cast<size_t>(numFrames));\n        aurora_recorder_audio(out, static_cast<uint32_t>(numFrames), self->m_sampleRate);\n    }\n'),
    ('src/audio_backend.cpp',
     'bool AudioBackend::TryOpenAAudioLocked(aaudio_performance_mode_t mode) {\n',
     'bool AudioBackend::TryOpenAAudioLocked(aaudio_performance_mode_t mode, bool deviceRate) {\n'),
    ('src/audio_backend.cpp',
     '    AAudioStreamBuilder_setSampleRate(builder, static_cast<int32_t>(m_sampleRate));\n',
     "    // deviceRate: no rate asked, so the stream opens at the device's own (OpenAAudioLocked).\n    if (!deviceRate) {\n        AAudioStreamBuilder_setSampleRate(builder, static_cast<int32_t>(m_sampleRate));\n    }\n"),
    ('src/audio_backend.cpp',
     '    m_aaudio = stream;\n    m_aaudioLost.store(false, std::memory_order_release);\n',
     '    const int32_t rate = AAudioStream_getSampleRate(stream);\n    if (deviceRate && (AAudioStream_getPerformanceMode(stream) != AAUDIO_PERFORMANCE_MODE_LOW_LATENCY || rate <= 0)) {\n        RT_LOGF(RT_TAG_AUDIO, "AAudio at the device rate (%d Hz): %s, not low latency; staying at %u Hz\\n", rate,\n                PerfModeName(AAudioStream_getPerformanceMode(stream)), m_sampleRate);\n        AAudioStream_close(stream);\n        m_deviceRateRefused = true;\n        return false;\n    }\n    // Set before the stream starts: the data callback reads it without a lock.\n    m_deviceRate = rate != static_cast<int32_t>(m_sampleRate) ? rate : 0;\n    if (m_deviceRate != 0) {\n        std::lock_guard<std::mutex> lock(m_stretchMutex);\n        m_converter.Reset(m_sampleRate, static_cast<uint32_t>(m_deviceRate));\n    }\n    m_aaudio = stream;\n    m_aaudioLost.store(false, std::memory_order_release);\n'),
    ('src/audio_backend.cpp',
     '            AAudioStream_getBufferCapacityInFrames(stream));\n    return true;\n',
     '            AAudioStream_getBufferCapacityInFrames(stream));\n    if (m_deviceRate != 0) {\n        RT_LOGF(RT_TAG_AUDIO, "AAudio: the game\'s %u Hz converted to the device\'s %d Hz for the low-latency path\\n",\n                m_sampleRate, m_deviceRate);\n    }\n    return true;\n'),
    ('src/audio_backend.cpp',
     'bool AudioBackend::OpenAAudioLocked() {\n',
     'bool AudioBackend::OpenAAudioLocked() {\n    // The device\'s own rate first (1.0.7): at the game\'s 32 kHz every phone so far was refused the\n    // low-latency path ("none (asked low latency)") and played through the normal mixer, its sound\n    // well behind the picture. Opened but refused again: the 32 kHz path below, as before.\n    m_deviceRate = 0;\n    if (m_aaudioMode == AAUDIO_PERFORMANCE_MODE_LOW_LATENCY && DeviceRateWanted()) {\n        for (int attempt = 0; attempt < 2; ++attempt) {\n            m_deviceRateRefused = false;\n            if (TryOpenAAudioLocked(AAUDIO_PERFORMANCE_MODE_LOW_LATENCY, true)) {\n                return true;\n            }\n            if (m_deviceRateRefused) {\n                break;\n            }\n            SDL_Delay(60);\n        }\n        m_deviceRate = 0;\n    }\n'),
    ('src/audio_backend.cpp',
     'void AudioBackend::CloseAAudioLocked() {\n',
     '// How far the sound is behind the game, logged 10 s after the first push and then every minute:\n// what the device holds (AAudio\'s timestamp: frames written and not yet heard, which includes a\n// Bluetooth headset\'s delay where the system reports it) plus the stretcher\'s backlog.\nvoid AudioBackend::LogLatencyLocked() {\n    const uint64_t now = SDL_GetTicks();\n    if (m_aaudio == nullptr || m_background) {\n        return;\n    }\n    if (m_nextLatencyLogMs == 0) {\n        m_nextLatencyLogMs = now + 10000;\n    }\n    if (now < m_nextLatencyLogMs) {\n        return;\n    }\n    m_nextLatencyLogMs = now + 60000;\n    int64_t position = 0;\n    int64_t timeNs = 0;\n    const int32_t rate = AAudioStream_getSampleRate(m_aaudio);\n    if (rate <= 0 || AAudioStream_getTimestamp(m_aaudio, CLOCK_MONOTONIC, &position, &timeNs) != AAUDIO_OK) {\n        return;\n    }\n    timespec ts{};\n    clock_gettime(CLOCK_MONOTONIC, &ts);\n    const int64_t nowNs = static_cast<int64_t>(ts.tv_sec) * 1000000000LL + ts.tv_nsec;\n    const double heard = static_cast<double>(position) + static_cast<double>(nowNs - timeNs) * rate / 1e9;\n    const double deviceMs = (static_cast<double>(AAudioStream_getFramesWritten(m_aaudio)) - heard) * 1000.0 / rate;\n    float stretchMs = 0.0f;\n    {\n        std::lock_guard<std::mutex> lock(m_stretchMutex);\n        stretchMs = m_stretcher.BufferedMs();\n    }\n    RT_LOGF(RT_TAG_AUDIO, "latency: sound about %.0f ms behind the game (device %.0f ms, stretcher %.0f ms), %s at %d Hz, "\n            "buffer %d frames\\n", deviceMs + stretchMs, deviceMs, stretchMs,\n            PerfModeName(AAudioStream_getPerformanceMode(m_aaudio)), rate, AAudioStream_getBufferSizeInFrames(m_aaudio));\n}\n\nvoid AudioBackend::CloseAAudioLocked() {\n'),
    ('src/audio_backend.cpp',
     '    if (m_stretch) {\n        ReopenIfStalledLocked();\n        std::lock_guard<std::mutex> lock(m_stretchMutex);\n',
     '    if (m_stretch) {\n        ReopenIfStalledLocked();\n#if defined(__ANDROID__)\n        LogLatencyLocked();\n#endif\n        std::lock_guard<std::mutex> lock(m_stretchMutex);\n'),
    # 1.0.7: every vertex array a display list's scan saw indexed is applied, not only those the descriptor
    # indexes at apply time (BASARA_GX_APPLY_SEEN=0 restores that); gx_dl_scan_v2.inc does the same.
    ('src/hle/gx/gx_dl.cpp',
     'static bool ApplyAuroraArraysForDisplayList(const std::array<uint32_t, GX_VA_MAX_ATTR>& maxIdx,\n',
     '// A display list that changes its vertex layout mid-way (a nested call with another layout) can index an\n// attribute in its early draws and not at its end; the arrays were applied by the descriptor at apply time,\n// so that attribute\'s array was skipped and those draws read its previous array, possibly a recycled packed\n// copy: garbage geometry (found by the 1.0.7 GX harness, old and new path alike). Every vertex array the\n// scan saw indexed is applied now; BASARA_GX_APPLY_SEEN=0 skips them by the descriptor as before.\nstatic bool ApplySeenIndexedArrays() {\n    static const bool s_on = [] {\n        const char* env = std::getenv("BASARA_GX_APPLY_SEEN");\n        return env == nullptr || env[0] != \'0\';\n    }();\n    return s_on;\n}\n\nstatic bool ApplyAuroraArraysForDisplayList(const std::array<uint32_t, GX_VA_MAX_ATTR>& maxIdx,\n'),
    ('src/hle/gx/gx_dl.cpp',
     '        const GXAttrType type = g_hleGxState.vtxDesc[attr]; if (type != GX_INDEX8 && type != GX_INDEX16) continue;\n        if (!sawIdx[attr]) continue;\n',
     '        const GXAttrType type = g_hleGxState.vtxDesc[attr];\n        if (!sawIdx[attr]) continue;\n        if (type != GX_INDEX8 && type != GX_INDEX16 && !ApplySeenIndexedArrays()) continue;\n'),
    # Issue #5 (Helio G96: a voice line repeating over the next ones): Utage plays a stream longer than 32 KB as a
    # looping AX voice over a 32 KB ring that only sSound::StreamThread refills and stops. A guard in the AI tick
    # stops such a voice once it has played its data plus 4 KB, and logs a voice the StreamThread left alone for
    # over 300 ms (thread state, suspend, queue, mutex). BASARA_STREAM_GUARD=0 off, =2 logs only.
    ('src/hle/audio/audio.cpp',
     '// Each delivered block runs the AI DMA callback and deferred AX task callbacks before the\n// next block, preserving the SoundThread/DSP interleave order real hardware provides.\n',
     '// Utage voice streams (issue #5). sSound (pointer at 0x808F4014) keeps 4 stream slots of 0x720 bytes\n// from +0x14120 (their count at +0x28E4C). A stream file longer than 32 KB a channel plays from a 32 KB\n// ring as a LOOPING AX voice (0x8072F5BC, stream mode); only sSound::StreamThread (priority 2, a 1 ms\n// poll loop at 0x80740854) refills the ring\'s halves and stops the voice when it passes the data\'s end\n// (0x80731F98, slot +0x6FC end, +0x700 its last look at the voice, +0x710 end read), and only for a slot\n// in state 1. A slot it leaves alone loops its ring forever: the line repeats over the next ones. This\n// guard watches each such voice from the AI tick, counts the ring bytes it has played and stops it (as\n// AXSetVoiceState(voice, 0) does) once that passes the file\'s data by 4 KB, which the game\'s own stop\n// always beats. It logs a voice the StreamThread left alone for over 300 ms, and every stop.\n// BASARA_STREAM_GUARD=0 turns it off, =2 only logs.\nnamespace {\nconstexpr uint32_t kUtageSoundPtr = 0x808F4014u;          // sSound::mpInstance (SDA r13-0x650C)\nconstexpr uint32_t kStreamSlotsOffset = 0x14120u;\nconstexpr uint32_t kStreamSlotSize = 0x720u;\nconstexpr uint32_t kStreamSlotCountOffset = 0x28E4Cu;\nconstexpr uint32_t kStreamThreadOffset = 0x2AA60u;        // the StreamThread\'s OSThread (MtThread +0x70)\nconstexpr uint32_t kStreamRingBytes = 0x8000u;\nconstexpr uint32_t kStreamHeaderBytes = 0x60u;            // the DSP ADPCM header at the ring\'s start\nconstexpr uint32_t kStreamGuardMargin = 0x1000u;\nconstexpr int64_t kStreamUnservicedMs = 300;\nconstexpr uint32_t kStreamLogBudget = 40;\n\nint StreamGuardMode()\n{\n    static const int mode = [] {\n        const char* v = std::getenv("BASARA_STREAM_GUARD");\n        if (v != nullptr && v[0] == \'0\') {\n            return 0;\n        }\n        if (v != nullptr && v[0] == \'2\') {\n            return 2;\n        }\n        return 1;\n    }();\n    return mode;\n}\n\nbool StreamRead16(uint32_t addr, uint16_t& out)\n{\n    try {\n        out = Memory::Read16(addr);\n        return true;\n    } catch (const Memory::AccessViolation&) {\n        return false;\n    }\n}\n\n// AXVPB fields are halfword-aligned words (the SDK writes them with stw at +0x9A..): read the halves.\nbool StreamRead32(uint32_t addr, uint32_t& out)\n{\n    uint16_t hi = 0;\n    uint16_t lo = 0;\n    if (!StreamRead16(addr, hi) || !StreamRead16(addr + 2u, lo)) {\n        return false;\n    }\n    out = static_cast<uint32_t>(hi) << 16 | lo;\n    return true;\n}\n\n// AXSetVoiceState(vpb, AX_PB_STATE_STOP) (0x8055D330): pb.state 0, sync |= AX_SYNC_USER_STATE, depop.\nvoid StreamStopVoice(uint32_t vpb)\n{\n    uint16_t state = 0;\n    uint32_t sync = 0;\n    if (vpb == 0 || !StreamRead16(vpb + 0x38u, state) || state == 0 || !Memory::TryRead32(vpb + 0x1Cu, sync)) {\n        return;\n    }\n    try {\n        Memory::Write16(vpb + 0x38u, 0);\n    } catch (const Memory::AccessViolation&) {\n        return;\n    }\n    Memory::TryWrite32(vpb + 0x1Cu, sync | 4u);\n    Memory::TryWrite32(vpb + 0x20u, 1u);\n}\n\nstruct StreamWatch {\n    uint32_t voice = 0;\n    uint32_t stride = 0;\n    uint32_t readPos = 0;\n    uint32_t lastCur = 0;\n    uint32_t played = 0;\n    uint32_t lastLook = 0;\n    std::chrono::steady_clock::time_point lastService{};\n    bool reported = false;\n    bool stopped = false;\n};\n\nvoid UtageStreamGuard()\n{\n    using Clock = std::chrono::steady_clock;\n    const int mode = StreamGuardMode();\n    if (mode == 0) {\n        return;\n    }\n    uint32_t sound = 0;\n    uint32_t count = 0;\n    if (!Memory::TryRead32(kUtageSoundPtr, sound) || sound == 0 ||\n        !Memory::TryRead32(sound + kStreamSlotCountOffset, count)) {\n        return;\n    }\n    count = std::min<uint32_t>(count, 4u);\n\n    static StreamWatch s_watch[4];\n    static Clock::time_point s_lastRun{};\n    static Clock::time_point s_summaryStart{};\n    static uint32_t s_voices = 0;\n    static uint32_t s_stops = 0;\n    static uint32_t s_logs = 0;\n    static int64_t s_longestGapMs = 0;\n    const Clock::time_point now = Clock::now();\n    // The tick itself stood still (background, debugger): nobody was late, start every clock again.\n    const bool resumed = s_lastRun == Clock::time_point{} || now - s_lastRun > std::chrono::milliseconds(250);\n    s_lastRun = now;\n    if (s_summaryStart == Clock::time_point{}) {\n        s_summaryStart = now;\n    }\n\n    for (uint32_t i = 0; i < count; ++i) {\n        StreamWatch& w = s_watch[i];\n        const uint32_t slot = sound + kStreamSlotsOffset + i * kStreamSlotSize;\n        uint32_t streaming = 0, stride = 0, channels = 0, voice = 0, buf = 0, readPos = 0;\n        uint32_t file = 0, fileLoops = 0, look = 0, state = 0, cmd = 0, flags = 0, endAt = 0;\n        uint16_t running = 0, looping = 0;\n        uint32_t loopAddr = 0, endAddr = 0, curAddr = 0;\n        bool ok = Memory::TryRead32(slot + 0x6ACu, streaming) && streaming != 0 &&\n                  Memory::TryRead32(slot + 0x708u, stride) && stride > kStreamRingBytes &&\n                  Memory::TryRead32(slot + 0x90u, channels) && channels != 0 && channels <= 6 &&\n                  Memory::TryRead32(slot + 0x6C0u, voice) && voice != 0 &&\n                  Memory::TryRead32(slot + 0x6D8u, buf) && buf != 0 &&\n                  Memory::TryRead32(slot + 0x6F8u, readPos) && Memory::TryRead32(slot + 0x6BCu, file) &&\n                  Memory::TryRead32(slot + 0x700u, look) && Memory::TryRead32(slot + 0x4u, state) &&\n                  Memory::TryRead32(slot + 0x8u, cmd) && Memory::TryRead32(slot + 0x6F0u, flags) &&\n                  Memory::TryRead32(slot + 0x6FCu, endAt) &&\n                  StreamRead16(voice + 0x38u, running) && StreamRead16(voice + 0x96u, looping) &&\n                  StreamRead32(voice + 0x9Au, loopAddr) && StreamRead32(voice + 0x9Eu, endAddr) &&\n                  StreamRead32(voice + 0xA2u, curAddr);\n        // The game\'s own ring arithmetic (0x80731D18): physical = virtual - 0x80000000.\n        const uint32_t ring = buf - 0x80000000u;\n        ok = ok && looping == 1 && loopAddr == ring * 2u + 2u && endAddr == (ring + kStreamRingBytes) * 2u - 1u;\n        const uint32_t cur = curAddr >> 1;\n        ok = ok && cur >= ring && cur < ring + kStreamRingBytes;\n        if (!ok) {\n            w.voice = 0;\n            continue;\n        }\n        // A looping file (BGM) never ends here: only the unserviced log applies to it.\n        const bool fileEnds = file != 0 && Memory::TryRead32(file + 0x214u, fileLoops) && fileLoops == 0;\n        uint8_t endRead = 0;\n        try {\n            endRead = Memory::Read8(slot + 0x710u);\n        } catch (const Memory::AccessViolation&) {\n        }\n\n        // A new stream in this slot: another voice, or the same AXVPB handed out again (the read\n        // position starts over).\n        if (w.voice != voice || w.stride != stride || readPos < w.readPos) {\n            w = StreamWatch{};\n            w.voice = voice;\n            w.stride = stride;\n            w.lastCur = cur;\n            w.played = cur > ring + kStreamHeaderBytes ? cur - (ring + kStreamHeaderBytes) : 0u;\n            w.lastLook = look;\n            w.lastService = now;\n            ++s_voices;\n        }\n        w.readPos = readPos;\n        const uint32_t moved = (cur - w.lastCur) & (kStreamRingBytes - 1u);\n        w.lastCur = cur;\n        if (running == 1) {\n            w.played += moved;\n        }\n        // The StreamThread writes its last look at the voice (+0x700) on every pass over a playing slot.\n        if (look != w.lastLook || moved == 0 || resumed) {\n            w.lastLook = look;\n            w.lastService = now;\n            w.reported = false;\n        }\n        const int64_t gapMs = std::chrono::duration_cast<std::chrono::milliseconds>(now - w.lastService).count();\n        if (running == 1) {\n            s_longestGapMs = std::max(s_longestGapMs, gapMs);\n        }\n        if (running == 1 && gapMs > kStreamUnservicedMs && !w.reported && s_logs < kStreamLogBudget) {\n            w.reported = true;\n            ++s_logs;\n            const uint32_t thread = sound + kStreamThreadOffset;\n            uint16_t tState = 0;\n            uint32_t tSuspend = 0, tPriority = 0, tQueue = 0, tMutex = 0, schedDisable = 0, runBits = 0;\n            StreamRead16(thread + 0x2C8u, tState);\n            Memory::TryRead32(thread + 0x2CCu, tSuspend);\n            Memory::TryRead32(thread + 0x2D0u, tPriority);\n            Memory::TryRead32(thread + 0x2DCu, tQueue);\n            Memory::TryRead32(thread + 0x2F0u, tMutex);\n            Memory::TryRead32(0x808F3A58u, schedDisable);\n            Memory::TryRead32(0x808F3A60u, runBits);\n            RT_LOGF(RT_TAG_AUDIO,\n                    "stream slot %u: its voice played %lld ms without sSound::StreamThread servicing it "\n                    "(slot state %u cmd %u flags %#x end read %u; voice at %#x, ring %#x, last look %#x, end %#x; "\n                    "%u of %u bytes played); StreamThread state %u suspend %d priority %d queue %#x mutex %#x; "\n                    "scheduler disable %u run bits %#x\\n",\n                    i, static_cast<long long>(gapMs), state, cmd, flags, static_cast<unsigned>(endRead), cur, ring,\n                    look, endAt, w.played, stride - kStreamHeaderBytes, static_cast<unsigned>(tState),\n                    static_cast<int32_t>(tSuspend),\n                    static_cast<int32_t>(tPriority), tQueue, tMutex, schedDisable, runBits);\n        }\n        if (running == 1 && fileEnds && w.played > stride - kStreamHeaderBytes + kStreamGuardMargin) {\n            if (!w.stopped && s_logs < kStreamLogBudget) {\n                ++s_logs;\n                RT_LOGF(RT_TAG_AUDIO,\n                        "stream guard: slot %u\'s voice played %u bytes, past its %u bytes of data; %s "\n                        "(StreamThread last serviced it %lld ms ago; slot state %u cmd %u flags %#x end read %u)\\n",\n                        i, w.played, stride - kStreamHeaderBytes,\n                        mode == 1 ? "stopped it" : "left it playing (BASARA_STREAM_GUARD=2)",\n                        static_cast<long long>(gapMs), state, cmd, flags, static_cast<unsigned>(endRead));\n            }\n            if (!w.stopped && mode == 1) {\n                ++s_stops;\n            }\n            w.stopped = true;\n            if (mode == 1) {\n                for (uint32_t ch = 0; ch < channels; ++ch) {\n                    uint32_t v = 0;\n                    if (Memory::TryRead32(slot + 0x6C0u + ch * 4u, v)) {\n                        StreamStopVoice(v);\n                    }\n                }\n            }\n        }\n    }\n\n    if (now - s_summaryStart >= std::chrono::seconds(60)) {\n        if (s_voices != 0) {\n            RT_LOGF(RT_TAG_AUDIO,\n                    "streams (60 s): %u long voices, StreamThread\'s longest gap while one played %lld ms, "\n                    "%u guard stops\\n",\n                    s_voices, static_cast<long long>(s_longestGapMs), s_stops);\n        }\n        s_summaryStart = now;\n        s_voices = 0;\n        s_stops = 0;\n        s_longestGapMs = 0;\n    }\n}\n} // namespace\n\n// Each delivered block runs the AI DMA callback and deferred AX task callbacks before the\n// next block, preserving the SoundThread/DSP interleave order real hardware provides.\n'),
    ('src/hle/audio/audio.cpp',
     '        if (++blocksCompleted >= kMaxBlocksPerTick) {\n            break;\n        }\n    }\n\n    {\n        std::lock_guard<std::mutex> lock(g_ai.mutex);\n        if (g_ai.length != 0 && blockDuration > 0.0) {\n',
     "        if (++blocksCompleted >= kMaxBlocksPerTick) {\n            break;\n        }\n    }\n\n    // After the blocks, so __AXSyncPBs has copied the DSP's voice positions into the AXVPBs.\n    if (blocksCompleted > 0) {\n        UtageStreamGuard();\n    }\n\n    {\n        std::lock_guard<std::mutex> lock(g_ai.mutex);\n        if (g_ai.length != 0 && blockDuration > 0.0) {\n"),
    # Issue #5 test switch: BASARA_MIX_WORKER=0 turns the AX mix worker off on Android too.
    ('src/hle/audio/ax_mix.cpp',
     '        m_mixWorkerEnabled = RuntimeConfigFile::AudioMixWorkerEnabled(true);\n        MarkDspInitialized();\n',
     '        m_mixWorkerEnabled = RuntimeConfigFile::AudioMixWorkerEnabled(true);\n        // BASARA_MIX_WORKER=0 (env.txt) mixes on the calling thread: the Android app always writes\n        // mix_worker = true, and issue #5 (voices looping on low-end phones) needs it as a test.\n        if (const char* v = std::getenv("BASARA_MIX_WORKER"); v != nullptr && v[0] == \'0\') {\n            m_mixWorkerEnabled = false;\n        }\n        MarkDspInitialized();\n'),
    # 1.0.7 Cutscene 60: the game's 3D cutscenes (30 fps with the frame wait, one 1/30 s step a frame) drawn at up
    # to 60 fps in half steps at a 60 fps target; movies keep 30. Config.toml cutscene_60, BASARA_CUTSCENE_60.
    ('src/hle/basara_frameskip.cpp',
     'uint8_t g_utageWait = 0;   // and frame wait request\n',
     'uint8_t g_utageWait = 0;   // and frame wait request\n// The movie player set the frame wait itself since the last fps request: a movie, which Cutscene 60 leaves at 30.\nbool g_utageMovieWait = false;\n'),
    ('src/hle/basara_frameskip.cpp',
     "// sMain's deferred requests, as its own setters write them (frame wait 0x807168F0, fps 0x8071691C,\n",
     "// Cutscene 60 (Config.toml [video] cutscene_60, on unless false; BASARA_CUTSCENE_60=0/1). The game runs its 3D\n// cutscenes at 30 fps with the frame wait, one 1/30 s step a frame: on the Wii those close-ups (detailed faces,\n// more lights and characters) could not hold 60, so animation, camera cuts and voices are timed in whole 1/30 s\n// steps. At a 60 fps target (frameskip off or auto) the wait is dropped and the cutscene draws up to 59.94 frames\n// a second in half steps, sMain's own variable time step that battles use: the same speed, twice the pictures.\n// A movie keeps its 30 (g_utageMovieWait).\nbool CutsceneSmooth(int mode) {\n    static const bool s_on = RuntimeConfigFile::Cutscene60();\n    return s_on && g_utageFps == 30.0f && mode <= 1 && !g_utageMovieWait;\n}\n\n// sMain's deferred requests, as its own setters write them (frame wait 0x807168F0, fps 0x8071691C,\n"),
    ('src/hle/basara_frameskip.cpp',
     '    Memory::Write8(main + 0x8Cu, (g_utageMode >= 0 ? g_utageMode : Mode()) != 0 ? 0 : g_utageWait);\n',
     '    const int mode = g_utageMode >= 0 ? g_utageMode : Mode();\n    Memory::Write8(main + 0x8Cu, mode != 0 || CutsceneSmooth(mode) ? 0 : g_utageWait);\n'),
    ('src/hle/basara_frameskip.cpp',
     '    WriteF32(main + 0x88u, mode == 2 && !cutscene ? std::min(fps, 30.0f) : fps);\n',
     '    WriteF32(main + 0x88u, CutsceneSmooth(mode) ? 59.94f : mode == 2 && !cutscene ? std::min(fps, 30.0f) : fps);\n'),
    ('src/hle/basara_frameskip.cpp',
     '        g_utageFps = ReadF32(manager + 0x3Cu);\n        g_utageFpsSeen = true;\n',
     '        g_utageFps = ReadF32(manager + 0x3Cu);\n        g_utageFpsSeen = true;\n        g_utageMovieWait = false;  // a new scene: a movie sets its own wait again\n'),
    ('src/hle/basara_frameskip.cpp',
     '    if (apply) UtageApplyFps(main, mode);\n',
     "    if (apply) {\n        UtageApplyFps(main, mode);\n        // The fps request can come after this frame's wait request: decide the wait again (Cutscene 60).\n        if (g_utageWaitSeen) UtageRequestWait(main);\n    }\n"),
    ('src/hle/basara_frameskip.cpp',
     '    // A frame wait set some other way (MT\'s system properties at boot, the movie player\'s\n    // setFrameWait): kept as the game\'s choice for Off, cleared for the other modes.\n    if (mode != 0 && Memory::Read8(main + 0x40u) != 0 && Memory::Read8(main + 0x82u) == 0) {\n        g_utageWait = 1;\n        g_utageWaitSeen = true;\n        UtageSetWaitNow(main, 0);\n        RT_LOGF(RT_TAG_VI, "utage speed: frame wait cleared (scene %.0f fps)\\n", ReadF32(main + 0x38u));\n    }\n',
     '    // A frame wait set some other way (MT\'s system properties at boot, the movie player\'s\n    // setFrameWait): kept as the game\'s choice for Off, cleared for the other modes. Either way it marks a\n    // movie, which Cutscene 60 leaves at 30 pictures a second.\n    if (Memory::Read8(main + 0x40u) != 0 && Memory::Read8(main + 0x82u) == 0 && (mode != 0 || CutsceneSmooth(mode))) {\n        const bool smooth = CutsceneSmooth(mode);\n        g_utageMovieWait = true;\n        if (smooth) UtageApplyFps(main, mode);\n        if (mode != 0) {\n            g_utageWait = 1;\n            g_utageWaitSeen = true;\n            UtageSetWaitNow(main, 0);\n            RT_LOGF(RT_TAG_VI, "utage speed: frame wait cleared (scene %.0f fps)\\n", ReadF32(main + 0x38u));\n        }\n    }\n'),
    ('include/runtime_config.h',
     "    std::optional<bool> fill2D;          // Basara: [video] fill_2d, Fill keeps the HUD's 16:9 shape in the middle\n",
     "    std::optional<bool> fill2D;          // Basara: [video] fill_2d, Fill keeps the HUD's 16:9 shape in the middle\n    std::optional<bool> cutscene60;      // Basara: [video] cutscene_60, 3D cutscenes drawn at up to 60 fps\n"),
    ('include/runtime_config.h',
     '    config.fill2D = FindConfigValue<bool>(document, "video", "fill_2d");\n',
     '    config.fill2D = FindConfigValue<bool>(document, "video", "fill_2d");\n    config.cutscene60 = FindConfigValue<bool>(document, "video", "cutscene_60");\n'),
    ('include/runtime_config.h',
     'inline bool SkipBoot() {\n',
     '// The game\'s 3D cutscenes at up to 60 fps in half steps instead of its own 30 (basara_frameskip.cpp). On unless\n// the app writes false; BASARA_CUTSCENE_60=1/0 forces it.\ninline bool Cutscene60() {\n    if (const char* env = std::getenv("BASARA_CUTSCENE_60"); env && *env) return *env != \'0\';\n    return Get().cutscene60.value_or(true);\n}\n\ninline bool SkipBoot() {\n'),
    # Audio latency, part 2 (Poco X6 dev18test2: device 30 ms, stretcher 140-165 ms): a phone whose lumps are hitches
    # holds its cushion about a second, not 15 s; regular lumps (a slow phone) keep the long hold. Simulated with the
    # A54's frame timings: identical; a load then 60 fps: 276 -> 71 ms average.
    ('src/audio_stretcher.cpp',
     'constexpr float kBurstDecay = 0.999f;\n',
     "constexpr float kBurstDecay = 0.999f;\n// A phone whose lumps are hitches (a load, a long frame) holds its cushion only about a second past one: held for\n// 15 s, one load on a Poco X6 kept the sound 140-165 ms behind the picture (1.0.7-dev18test2, the latency line).\n// Lumps over two segments (40 ms) counted with a 4 s memory: about one every 2.7 s or more is a slow phone's\n// regular delivery (OPPO A54: lumps 70-250 ms apart), which keeps the long hold.\nconstexpr float kBurstFastDecay = 0.98f;\nconstexpr float kLumpDecay = 0.995f;\nconstexpr float kRegularLumps = 1.5f;\n"),
    ('src/audio_stretcher.cpp',
     '    m_burstPeak = 0.0f;\n',
     '    m_burstPeak = 0.0f;\n    m_burstFast = 0.0f;\n    m_lumpRate = 0.0f;\n'),
    ('src/audio_stretcher.cpp',
     '    m_burstPeak = std::max(static_cast<float>(m_pushedFrames), m_burstPeak * kBurstDecay);\n',
     '    m_burstPeak = std::max(static_cast<float>(m_pushedFrames), m_burstPeak * kBurstDecay);\n    m_burstFast = std::max(static_cast<float>(m_pushedFrames), m_burstFast * kBurstFastDecay);\n    m_lumpRate = m_lumpRate * kLumpDecay + (m_pushedFrames > 2 * m_hop ? 1.0f : 0.0f);\n    const float burstPeak = m_lumpRate >= kRegularLumps ? m_burstPeak : m_burstFast;\n'),
    ('src/audio_stretcher.cpp',
     '                                      std::max(m_burstPeak, m_pullPeak) * 1.25f)));\n',
     '                                      std::max(burstPeak, m_pullPeak) * 1.25f)));\n'),
    ('src/audio_stretcher.cpp',
     '    const float halfBurst = 0.5f * m_burstPeak / static_cast<float>(cushion);\n    const float excess = 0.5f * std::max(0.0f, m_burstPeak - 2.0f * static_cast<float>(m_hop)) / static_cast<float>(cushion);\n',
     '    const float halfBurst = 0.5f * burstPeak / static_cast<float>(cushion);\n    const float excess = 0.5f * std::max(0.0f, burstPeak - 2.0f * static_cast<float>(m_hop)) / static_cast<float>(cushion);\n'),
    ('include/audio_stretcher.h',
     '    float m_burstPeak = 0.0f;    // largest input between two segments lately, frames\n',
     '    float m_burstPeak = 0.0f;    // largest input between two segments lately, frames\n    float m_burstFast = 0.0f;    // the same, held about a second (a phone whose lumps are hitches)\n    float m_lumpRate = 0.0f;     // lumps over two segments, with a 4 s memory\n'),
    # Texture mod tools (1.0.7): Save On-Screen Textures, Reload Textures and Texture Creator Mode from the
    # app's in-game Settings > Textures (TextureTools.java), to aurora's texture_replacement.cpp.
    ('src/android/android_bridge.cpp',
     '    return HostSuspend::Paused() ? JNI_TRUE : JNI_FALSE;\n}\n',
     '    return HostSuspend::Paused() ? JNI_TRUE : JNI_FALSE;\n}\n'
     '\n'
     '// TextureTools.nativeSnapshot: Settings > Textures > Save On-Screen Textures. The folder the next frames\'\n'
     '// textures go to (aurora gfx.h), or null when there is none or the last snapshot is still busy.\n'
     'JNIEXPORT jstring JNICALL Java_io_github_dezer04_sb3utage_TextureTools_nativeSnapshot(JNIEnv* env, jclass)\n'
     '{\n'
     '    char folder[1024];\n'
     '    return aurora_texture_snapshot(folder, sizeof(folder)) ? env->NewStringUTF(folder) : nullptr;\n'
     '}\n'
     '\n'
     '// TextureTools.nativeSnapshotResult: -1 while the snapshot is taken or written, else the textures it wrote.\n'
     'JNIEXPORT jint JNICALL Java_io_github_dezer04_sb3utage_TextureTools_nativeSnapshotResult(JNIEnv*, jclass)\n'
     '{\n'
     '    return static_cast<jint>(aurora_texture_snapshot_result());\n'
     '}\n'
     '\n'
     '// TextureTools.nativeReload: Settings > Textures > Reload Textures, with the packs ticked now (one folder a\n'
     '// line, as BASARA_TEXTURE_PACKS). False when texture replacement is off in this run.\n'
     'JNIEXPORT jboolean JNICALL Java_io_github_dezer04_sb3utage_TextureTools_nativeReload(JNIEnv* env, jclass, jstring packs)\n'
     '{\n'
     '    const char* text = packs != nullptr ? env->GetStringUTFChars(packs, nullptr) : nullptr;\n'
     '    const bool reloading = aurora_reload_textures(text);\n'
     '    if (text != nullptr) {\n'
     '        env->ReleaseStringUTFChars(packs, text);\n'
     '    }\n'
     '    return reloading ? JNI_TRUE : JNI_FALSE;\n'
     '}\n'
     '\n'
     '// TextureTools.nativeReloadResult: -1 until the game has reloaded, else the replacements it indexed.\n'
     'JNIEXPORT jint JNICALL Java_io_github_dezer04_sb3utage_TextureTools_nativeReloadResult(JNIEnv*, jclass)\n'
     '{\n'
     '    return static_cast<jint>(aurora_texture_reload_result());\n'
     '}\n'
     '\n'
     '// TextureTools.nativeSetWatch: Settings > Textures > Texture Creator Mode while playing.\n'
     'JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_TextureTools_nativeSetWatch(JNIEnv*, jclass, jboolean on)\n'
     '{\n'
     '    aurora_set_texture_watch(on == JNI_TRUE);\n'
     '}\n'),
    # 1.0.7 Render frameskip, as Dolphin's: the game moves every frame, one frame in N+1 is drawn and shown (MT's draw
    # phase left out of the others). Config.toml [video] render_frameskip = 0..4, BASARA_RENDER_SKIP=0..4, the in-game
    # menu through GameActivity.nativeSetRenderFrameskip. New hook 0x8071AFC4: run tools/u-translate.ps1 -ShardsOnly.
    ('include/runtime_config.h',
     "    std::optional<bool> cutscene60;      // Basara: [video] cutscene_60, 3D cutscenes drawn at up to 60 fps\n",
     "    std::optional<bool> cutscene60;      // Basara: [video] cutscene_60, 3D cutscenes drawn at up to 60 fps\n"
     "    std::optional<int32_t> renderFrameskip;  // [video] render_frameskip: draw 1 frame in N+1 (0 off .. 4)\n"),
    ('include/runtime_config.h',
     '    if (auto value = FindConfigInt(document, "video", "frameskip"); value && *value >= 0 && *value <= 2) {\n'
     '        config.frameskip = *value;\n'
     '    }\n',
     '    if (auto value = FindConfigInt(document, "video", "frameskip"); value && *value >= 0 && *value <= 2) {\n'
     '        config.frameskip = *value;\n'
     '    }\n'
     '    if (auto value = FindConfigInt(document, "video", "render_frameskip"); value && *value >= 0 && *value <= 4) {\n'
     '        config.renderFrameskip = *value;\n'
     '    }\n'),
    ('include/runtime_config.h',
     'inline bool SkipBoot() {\n',
     r'''// Render frameskip (basara_frameskip.cpp): the game moves every frame at full speed and one frame in N+1 is drawn
// and shown, as Dolphin's frame skip. 0 off .. 4; BASARA_RENDER_SKIP=0..4 forces it (and the in-game menu then
// leaves it alone).
inline int32_t RenderFrameskip() {
    if (const char* env = std::getenv("BASARA_RENDER_SKIP"); env && *env >= '0' && *env <= '4') return *env - '0';
    return Get().renderFrameskip.value_or(0);
}

inline bool SkipBoot() {
'''),
    ('include/hle_stubs.h',
     '// The mode in use (0 off, 1 auto, 2 30 FPS lock).\nint BasaraFrameskip_Mode();\n',
     '// The mode in use (0 off, 1 auto, 2 30 FPS lock).\nint BasaraFrameskip_Mode();\n'
     '// Render frameskip (basara_frameskip.cpp): the in-game menu\'s choice, 0 off .. 4, from the next frame (ignored\n'
     '// when BASARA_RENDER_SKIP is set).\n'
     'void BasaraRenderSkip_Set(int skip);\n'
     '// The render frameskip in force (0 in a movie, at most 1 in a cutscene): a picture every 1 + this frames.\n'
     'int BasaraRenderSkip_Effective();\n'),
    ('src/android/android_bridge.cpp',
     '    BasaraFrameskip_SetMode(static_cast<int>(frameskip));\n}\n',
     '    BasaraFrameskip_SetMode(static_cast<int>(frameskip));\n}\n\n'
     '// GameActivity.nativeSetRenderFrameskip: the render frameskip while playing (draw 1 frame in N+1, the game keeps\n'
     '// full speed), 0 off .. 4, from the next frame. At start it comes from Config.toml [video] render_frameskip.\n'
     'JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeSetRenderFrameskip(JNIEnv*, jclass, jint skip)\n'
     '{\n'
     '    BasaraRenderSkip_Set(static_cast<int>(skip));\n'
     '}\n'),
    ('src/display_settings.cpp',
     '    // thresholds took a Mali-G52 MC2 at a steady 30 fps from 720 down to 360 lines for nothing.\n'
     '    const double budget = BasaraFrameskip_Mode() == 2 ? 2.0 : 1.0;\n',
     '    // thresholds took a Mali-G52 MC2 at a steady 30 fps from 720 down to 360 lines for nothing. Render\n'
     '    // frameskip N draws one frame in N+1: a picture has N+1 times that.\n'
     '    const double budget = (BasaraFrameskip_Mode() == 2 ? 2.0 : 1.0) * (1 + BasaraRenderSkip_Effective());\n'),
    ('src/hle/basara_frameskip.cpp',
     '// The movie player set the frame wait itself since the last fps request: a movie, which Cutscene 60 leaves at 30.\n'
     'bool g_utageMovieWait = false;\n',
     '// The movie player set the frame wait itself since the last fps request: a movie, which Cutscene 60 leaves at 30.\n'
     'bool g_utageMovieWait = false;\n'
     '// Render frameskip (below): pictures shown and frames left undrawn since the last speed summary, a new scene\n'
     '// seen by the fps apply (the skip starts over), and the skip in force.\n'
     'uint32_t g_renderShown = 0;\n'
     'uint32_t g_renderLeftOut = 0;\n'
     'bool g_renderSceneChange = false;\n'
     'std::atomic<int> g_renderSkipNow{0};\n'),
    ('src/hle/basara_frameskip.cpp',
     r'''    RT_LOGF(RT_TAG_VI, "utage speed: %.2fx, %.1f fps, scene %.0f fps%s, frameskip %s%s, game speed %d%%\n",
            g_utageGameSeconds / seconds, g_utageFrames / seconds, fps,
            Memory::Read8(main + 0x40u) != 0 ? " frame wait" : "", ModeName(Mode()),
            g_utageThermalLock ? " (30 fps: warm)" : "", static_cast<int>(g_utageSpeedApplied * 100.0f + 0.5f));
''',
     r'''    RT_LOGF(RT_TAG_VI, "utage speed: %.2fx, %.1f fps, scene %.0f fps%s, frameskip %s%s, game speed %d%%, "
            "render frameskip %d: %u drawn, %u skipped\n",
            g_utageGameSeconds / seconds, g_utageFrames / seconds, fps,
            Memory::Read8(main + 0x40u) != 0 ? " frame wait" : "", ModeName(Mode()),
            g_utageThermalLock ? " (30 fps: warm)" : "", static_cast<int>(g_utageSpeedApplied * 100.0f + 0.5f),
            g_renderSkipNow.load(std::memory_order_relaxed), g_renderShown, g_renderLeftOut);
    g_renderShown = 0;
    g_renderLeftOut = 0;
'''),
    ('src/hle/basara_frameskip.cpp',
     'void UtageLockOnUpdate();  // lock target, below\n',
     'void UtageLockOnUpdate();  // lock target, below\n'
     'void UtageRenderSkipFrame(int mode);  // render frameskip, below\n'),
    ('src/hle/basara_frameskip.cpp',
     '        g_utageMovieWait = false;  // a new scene: a movie sets its own wait again\n',
     '        g_utageMovieWait = false;  // a new scene: a movie sets its own wait again\n'
     '        g_renderSceneChange = true;\n'),
    ('src/hle/basara_frameskip.cpp',
     '    UtageSpeedStats(main);\n    // UTAGE_SIM_FRAME_MS',
     '    // Render frameskip: sMain\'s update (0x800CC6B8) calls this once a frame, before its draw phase. A scene\'s\n'
     '    // setup calls it too (0x80335A68), in the middle of a frame.\n'
     '    if (ctx->lr == 0x800CC6D4u) UtageRenderSkipFrame(mode);\n'
     '    UtageSpeedStats(main);\n    // UTAGE_SIM_FRAME_MS'),
    ('src/hle/basara_frameskip.cpp',
     'PPC_NATIVE_OVERRIDE_VOID(807168F0, UtageMainRequestFrameWait_HLE, (CpuContext* ctx), (ctx));\n',
     r'''PPC_NATIVE_OVERRIDE_VOID(807168F0, UtageMainRequestFrameWait_HLE, (CpuContext* ctx), (ctx));

// Render frameskip, as Dolphin's frame skip (Config.toml [video] render_frameskip = 0 off .. 4; BASARA_RENDER_SKIP=0..4
// overrides it; the in-game menu through BasaraRenderSkip_Set): the game moves every frame at full speed and only one
// frame in N+1 is drawn and shown. The screen keeps the last picture in between. Separate from the 30 FPS Lock.
// MT's renderer (sRender, pointer at 0x808F3FF0, vtable 0x808E2B90) runs a frame behind the game. sMain's update
// (0x800CC6B8) first moves everything (sUnit::move 0x80744B4C, each unit's vt+0x20, its animation and joints too).
// Then its draw phase, sRender vt+0x20 (0x8071F5A0, called at 0x800CCB78), has each unit draw itself (sUnit::draw
// 0x80744970, unit vt+0x2C) and the scene and 2D managers queue their work in a command list. The list is sorted and
// kept for the frame's buffer (list +0x216D0, count +0x216D8, 4 bytes a buffer; the buffer, 0 or 1, at +0x16AC).
// None of this issues GX. The next frame's begin (0x8071AEEC: frame counter, buffer flip) runs the list through GX
// (0x8071BAC4), and that frame's end (0x8071AFC4, below) copies the EFB to the XFB (0x8071B3A4: GXCopyDisp and
// GXDrawDone; the post-retrace callback 0x8071B79C flips to it).
// So a frame shows the list of the frame before it, and a list always runs one frame after it was made. A frame is
// shown when its phase is 0 and draws when the next one is shown (phase N). The frames between do neither: sRender's
// vt+0x24 (0x8071B038, a blr) stands in for the draw phase, the list slot it would have filled is emptied (the next
// begin runs no GX, and never a stale list), and the end leaves out the copy: aurora sees no GXCopyDisp and vi.cpp
// presents nothing (it presents only a fresh XFB). With frameskip 1 the frames alternate between drawing and showing.
// The end puts the draw phase back every frame, so a frame drawn some other way (0x807F4C44, the system message
// loop) draws as before.
// Movies (the game's movie system 0x808F34A8 with one open) and the HOME button menu never skip. A cutscene at the
// game's own 30 steps a second never skips (that is 30 pictures already); a Cutscene 60 one skips at most every other
// frame, the 30 pictures the game made it for. Menus and battles skip as set. A new scene, a movie opening or closing
// and a new setting start over: the next picture comes as soon as there is a list for it.
namespace {
constexpr uint32_t kRenderPtr = 0x808F3FF0u;
constexpr uint32_t kRenderDrawSlot = 0x808E2BB0u;  // sRender vt+0x20
constexpr uint32_t kRenderDraw = 0x8071F5A0u;
constexpr uint32_t kRenderNoDraw = 0x8071B038u;    // sRender vt+0x24, a blr
constexpr uint32_t kMovieSystemPtr = 0x808F34A8u;  // the movies open: up to 4 at +0x24, their count at +0x34
constexpr uint32_t kHomeButtonPtr = 0x808F40A4u;   // sHomebutton: open while its state (+0x24) is not 0, 3 or 4
constexpr int kRenderSkipMax = 4;

// One frame of the skip: whether it is shown (its end copies the picture) and whether it draws (makes the next
// frame's list). No guest memory here, so a PC test can run it.
struct RenderSkipPhase {
    int phase = 0;
    int skip = -1;
    bool builtLast = true;  // the frame before drew: its list is there to show
    void Step(int want, bool restart, bool& show, bool& build) {
        if (want != skip || restart) {
            skip = want;
            phase = builtLast ? 0 : want;  // show now if there is a list, else draw now and show the next frame
        }
        show = phase == 0 && builtLast;
        build = phase == skip;
        phase = phase == skip ? 0 : phase + 1;
        builtLast = build;
    }
};

std::atomic<int> g_renderSkipLive{-1};       // the in-game menu's choice (BasaraRenderSkip_Set), -1 none yet
std::atomic<bool> g_renderSkipFixed{false};  // BASARA_RENDER_SKIP is set: the menu is ignored
RenderSkipPhase g_renderPhase;
bool g_renderLeaveOut = false;  // this frame's end leaves out the copy
bool g_renderDrawCut = false;   // the draw phase is out of sRender's vtable

int RenderSkipSetting() {
    static const int s_start = [] {
        const char* env = std::getenv("BASARA_RENDER_SKIP");
        g_renderSkipFixed.store(env != nullptr && *env >= '0' && *env <= '4', std::memory_order_relaxed);
        const int value = std::clamp(static_cast<int>(RuntimeConfigFile::RenderFrameskip()), 0, kRenderSkipMax);
        RT_LOGF(RT_TAG_VI, "render frameskip: %d at start (draw 1 frame in %d)%s\n", value, value + 1,
                g_renderSkipFixed.load(std::memory_order_relaxed) ? ", from BASARA_RENDER_SKIP" : "");
        return value;
    }();
    const int live = g_renderSkipLive.load(std::memory_order_relaxed);
    return live >= 0 && !g_renderSkipFixed.load(std::memory_order_relaxed) ? live : s_start;
}

bool MovieOpen() {
    uint32_t movies = 0, count = 0;
    return Memory::TryRead32(kMovieSystemPtr, movies) && movies != 0 && Memory::TryRead32(movies + 0x34u, count) &&
           count != 0;
}

bool HomeMenuOpen() {
    uint32_t home = 0, state = 0;
    return Memory::TryRead32(kHomeButtonPtr, home) && home != 0 && Memory::TryRead32(home + 0x24u, state) &&
           state != 0 && state != 3 && state != 4;
}

void PutDrawBack() {
    if (!g_renderDrawCut) return;
    Memory::Write32(kRenderDrawSlot, kRenderDraw);
    g_renderDrawCut = false;
}
}  // namespace

// GameActivity.nativeSetRenderFrameskip (android_bridge.cpp): the in-game menu, from the next frame.
void BasaraRenderSkip_Set(int skip) {
    skip = std::clamp(skip, 0, kRenderSkipMax);
    if (g_renderSkipLive.exchange(skip, std::memory_order_relaxed) != skip) {
        RT_LOGF(RT_TAG_VI, "render frameskip: %d (set by the app%s)\n", skip,
                g_renderSkipFixed.load(std::memory_order_relaxed) ? "; BASARA_RENDER_SKIP keeps its own" : "");
    }
}

// The skip in force: a picture every 1 + this frames (dynamic resolution's budget).
int BasaraRenderSkip_Effective() {
    return g_renderSkipNow.load(std::memory_order_relaxed);
}

// Once a frame, from the fps apply in sMain's update, before sRender's begin.
void UtageRenderSkipFrame(int mode) {
    PutDrawBack();  // the end puts it back; this is for a frame that never got there
    g_renderLeaveOut = false;
    const uint32_t render = Memory::Read32(kRenderPtr);
    if (render == 0) return;
    int want = RenderSkipSetting();
    const char* why = "";
    if (want != 0 && (MovieOpen() || HomeMenuOpen())) {
        want = 0;
        why = ": a movie or the HOME menu";
    } else if (want != 0 && g_utageFps == 30.0f) {
        want = CutsceneSmooth(mode) ? 1 : 0;
        why = ": a cutscene";
    }
    const int before = g_renderPhase.skip;
    bool show = true, build = true;
    g_renderPhase.Step(want, g_renderSceneChange, show, build);
    g_renderSceneChange = false;
    if (want != before && (before >= 0 || want != 0)) {
        RT_LOGF(RT_TAG_VI, "render frameskip: drawing 1 frame in %d%s\n", want + 1, why);
    }
    g_renderSkipNow.store(want, std::memory_order_relaxed);
    if (show) {
        ++g_renderShown;
    } else {
        ++g_renderLeftOut;
    }
    g_renderLeaveOut = !show;
    if (!build) {
        // The slot this frame's draw phase would fill (the begin flips +0x16AC first), emptied: the next begin runs
        // nothing instead of the list from two frames ago.
        const uint32_t slot = (Memory::Read32(render + 0x16ACu) ^ 1u) & 1u;
        Memory::Write32(render + 0x216D8u + 4u * slot, 0);
        Memory::Write32(kRenderDrawSlot, kRenderNoDraw);
        g_renderDrawCut = true;
    }
}

// sRender's end of frame (0x8071AFC4) as the game has it, without the copy for a frame that is not shown, and with
// the draw phase put back in sRender's vtable.
extern "C" void UtageRenderEnd_HLE(CpuContext* ctx) {
    const uint32_t render = static_cast<uint32_t>(ctx->gpr[3]);
    const bool leaveOut = g_renderLeaveOut;
    g_renderLeaveOut = false;
    PutDrawBack();
    const uint32_t sp = static_cast<uint32_t>(ctx->gpr[1]);
    const uint32_t lr = ctx->lr;
    ctx->gpr[1] = sp - 0x10u;  // a guest frame: the callees save their link register in it
    Memory::Write32(sp - 0x10u, sp);
    const uint32_t hi = render + 0x20000u;
    if (Memory::Read8(hi + 0x227Bu) != 0) {  // the frame was begun
        // +0x22279: MT's own "no copy this frame", taken from +0x22278 at the begin (never set in this game).
        if (Memory::Read8(hi + 0x2279u) == 0 && !leaveOut) {
            ctx->gpr[3] = Memory::Read32(kRenderPtr);
            InvokeIndirectCpu(0x8071B3A4u, ctx);
        }
        Memory::Write8(hi + 0x227Bu, 0);
    }
    if (const uint32_t shader = Memory::Read32(0x808F4008u)) {  // sShader vt+0x2C
        ctx->gpr[3] = shader;
        InvokeIndirectCpu(Memory::Read32(Memory::Read32(shader) + 0x2Cu), ctx);
    }
    ctx->gpr[3] = render;
    InvokeIndirectCpu(0x80722D1Cu, ctx);  // frees what the GPU is done with (by sRender's frame counter)
    ctx->gpr[1] = sp;
    ctx->lr = lr;
}
PPC_NATIVE_OVERRIDE_VOID(8071AFC4, UtageRenderEnd_HLE, (CpuContext* ctx), (ctx));
'''),
    # Render frameskip: a picture spans 1 + N game frames, so the work reported to the performance hint (its
    # target is one 60 Hz frame) is per game frame, and a slow picture is one over 20 ms a game frame.
    ('src/hle/vi.cpp',
     '            CpuBoost::ReportFrameWork(work > 0 ? static_cast<uint64_t>(work) : 0);\n',
     '            // Per game frame: with render frameskip a picture spans 1 + N of them.\n'
     '            CpuBoost::ReportFrameWork(work > 0 ? static_cast<uint64_t>(work) / (1u + BasaraRenderSkip_Effective()) : 0);\n'),
    ('src/hle/vi.cpp',
     '                s_sumSlow += frame > 20.0 ? 1u : 0u;\n',
     '                s_sumSlow += frame > 20.0 * (1 + BasaraRenderSkip_Effective()) ? 1u : 0u;  // per picture\n'),
    ('src/hle/vi.cpp',
     '            if (frame > 20.0 && frame < 2000.0 && s_logged++ < 30) {\n',
     '            if (frame > 20.0 * (1 + BasaraRenderSkip_Effective()) && frame < 2000.0 && s_logged++ < 30) {\n'),
    # Cutscene 60 leaves a movie at 30 by the movie system's own count (MovieOpen, from the render frameskip).
    ('src/hle/basara_frameskip.cpp',
     'bool CutsceneSmooth(int mode) {\n    static const bool s_on = RuntimeConfigFile::Cutscene60();\n    return s_on && g_utageFps == 30.0f && mode <= 1 && !g_utageMovieWait;\n}\n',
     "// A movie is open in the game's movie system (0x808F34A8; the render frameskip's check, below): the frame wait\n// the movie player sets itself (g_utageMovieWait) may never be seen for a real .mo movie, so both count.\nbool MovieOpen();\n\nbool CutsceneSmooth(int mode) {\n    static const bool s_on = RuntimeConfigFile::Cutscene60();\n    return s_on && g_utageFps == 30.0f && mode <= 1 && !g_utageMovieWait && !MovieOpen();\n}\n"),
    ('src/hle/basara_frameskip.cpp',
     '        apply = apply || g_utageFpsSeen;\n    }\n    if (apply) {\n',
     '        apply = apply || g_utageFpsSeen;\n    }\n    // Cutscene 60 follows a movie opening or closing mid-scene (CutsceneSmooth reads MovieOpen).\n    static bool s_movieOpen = false;\n    if (const bool movie = MovieOpen(); movie != s_movieOpen) {\n        s_movieOpen = movie;\n        apply = apply || g_utageFpsSeen;\n    }\n    if (apply) {\n'),
    # Rumble off in the app stops the GameCube pad motor too (it followed only the PC overlay's switch).
    ('src/hle/input/wpad.cpp',
     'extern "C" void WPAD_HLE_SetRumbleMode(int mode) {\n    g_wpadRumbleMode.store(mode, std::memory_order_relaxed);\n    if (mode == 0) WPAD_HLE_StopMotors();\n}\n',
     'extern "C" void PAD_HLE_SetRumbleEnabled(bool enabled);\n\n// The app\'s Rumble covers the GameCube pad motor too (PAD__ControlMotor_HLE): it only followed the PC overlay\'s\n// "Controller vibration", so with Rumble off a gamepad still shook when the game drove the PAD motor.\nextern "C" void WPAD_HLE_SetRumbleMode(int mode) {\n    g_wpadRumbleMode.store(mode, std::memory_order_relaxed);\n    PAD_HLE_SetRumbleEnabled(mode != 0);\n    if (mode == 0) WPAD_HLE_StopMotors();\n}\n'),
    # Preemption at safe points (issue #5, voice lines repeating on slow phones; BASARA_PREEMPT=0 turns it
    # off, never in deterministic mode). On the console a sleep alarm or any interrupt that readies a
    # higher-priority thread switches to it on the way out of the interrupt (__OSReschedule). The HLE's
    # fibers switched only where the running thread blocked, and sleep timers were delivered only in
    # SelectThread and the idle loop, so a game thread that works or spins without blocking (sMain's
    # frame pacing busy-waits on OSGetTime; GXCopyDisp waits for the GPU and the retrace on the host)
    # kept sSound::StreamThread (priority 2, 1 ms OSSleepTicks) off the CPU for seconds and its voice
    # looped its ring. OSGetTime, the OSRestoreInterrupts pump and the end of OSUnlockMutex now deliver
    # due sleep timers and switch to a higher-priority ready thread, at most every 0.5 ms.
    ('src/hle/os/os_internal.h',
     r'''// Defined in os_time.cpp.
uint64_t ReadSystemTime();

} // namespace OsHleInternal
''',
     r'''// Defined in os_time.cpp.
uint64_t ReadSystemTime();

// Defined in os_scheduler.cpp: preemption at safe points (BASARA_PREEMPT=0 turns it off; the notes
// are there). The guest calls where the console could take an interrupt and reschedule call these.
enum PreemptSite : int {
    kPreemptGetTime = 0,
    kPreemptRestoreInterrupts = 1,
    kPreemptUnlockMutex = 2,
    kPreemptSiteCount = 3,
};
// OSGetTime, with the time base it read: one look every 0.5 ms of it at most. True when a
// higher-priority thread ran before the call went on.
bool PreemptAtTimeBase(uint64_t timeBase);
// A caller that keeps its own pace (the OSRestoreInterrupts pump, every 1 ms at most).
void PreemptAtSafePoint(PreemptSite site);
// Any other caller: one call in 8 reads the clock, one look every 0.5 ms at most.
void PreemptAtSafePointGated(PreemptSite site);
// For the minute's log, kept by ProcessSleepTimers so it comes with preemption off too: a sleeper
// woken this long after its deadline, and the log itself.
void NoteSleepTimerWake(uint32_t threadPtr, int64_t lateNanos);
void PreemptStatsTick(std::chrono::steady_clock::time_point now);

// Defined in os_sleep.cpp: the earliest armed sleep deadline, time_point::max() with none.
std::chrono::steady_clock::time_point EarliestSleepDeadline();

} // namespace OsHleInternal
'''),
    ('src/hle/os/os_sleep.cpp',
     r'''    return next;
}

bool SleepTimerIsPending(uint32_t threadPtr)
''',
     r'''    return next;
}

std::chrono::steady_clock::time_point EarliestSleepDeadline()
{
    const SleepRep ticks = gEarliestDeadline.load(std::memory_order_relaxed);
    return ticks == kNoDeadline ? std::chrono::steady_clock::time_point::max()
                                : std::chrono::steady_clock::time_point(std::chrono::steady_clock::duration(ticks));
}

bool SleepTimerIsPending(uint32_t threadPtr)
'''),
    ('src/hle/os/os_sleep.cpp',
     r'''        ClearOutstandingPark(threadPtr);
        cpu->gpr[3] = threadPtr;
        OSResumeThread_HLE_801aa58c(cpu);
''',
     r'''        ClearOutstandingPark(threadPtr);
        if (!DetClock::Enabled()) {
            NoteSleepTimerWake(threadPtr,
                               std::chrono::duration_cast<std::chrono::nanoseconds>(now - timer.deadline).count());
        }
        cpu->gpr[3] = threadPtr;
        OSResumeThread_HLE_801aa58c(cpu);
'''),
    ('src/hle/os/os_sleep.cpp',
     r'''    return processedAny;
}
} // namespace OsHleInternal
''',
     r'''    if (processedAny && !DetClock::Enabled()) {
        PreemptStatsTick(now);
    }
    return processedAny;
}
} // namespace OsHleInternal
'''),
    ('src/hle/os/os_time.cpp',
     r'''    ReadTimeBaseRegisters(hi, lo);
    ctx->gpr[3] = hi;
    ctx->gpr[4] = lo;
}
''',
     r'''    ReadTimeBaseRegisters(hi, lo);
    // A safe point for preemption (os_scheduler.cpp): sMain's frame pacing spins on this call.
    if (OsHleInternal::PreemptAtTimeBase((static_cast<uint64_t>(hi) << 32) | lo)) {
        ReadTimeBaseRegisters(hi, lo);  // the time after the higher-priority thread ran
    }
    ctx->gpr[3] = hi;
    ctx->gpr[4] = lo;
}
'''),
    ('src/hle/os/os_interrupt.cpp',
     r'''// waiting on the retrace queue forever. Same deferred pump as gx_vertex.cpp; thread switches
// wait for the guest's next reschedule.
''',
     r'''// waiting on the retrace queue forever. Same deferred pump as gx_vertex.cpp, with the scheduler
// held; the thread switch it calls for comes after it (preemption, os_scheduler.cpp).
'''),
    ('src/hle/os/os_interrupt.cpp',
     r'''    g_inEnablePump = false;
}
} // namespace
''',
     r'''    g_inEnablePump = false;
    // Then what the console's interrupt return does: switch to a higher-priority thread a sleep
    // timer, an alarm or a retrace made ready (os_scheduler.cpp, BASARA_PREEMPT).
    PreemptAtSafePoint(kPreemptRestoreInterrupts);
}
} // namespace
'''),
    ('src/hle/os/os_scheduler.cpp',
     r'''#include <array>
#include <chrono>
#include <string>
''',
     r'''#include <array>
#include <chrono>
#include <cstdlib>
#include <string>
'''),
    ('src/hle/os/os_scheduler.cpp',
     r'''namespace {
// Utage: RunQueueBits from the RunQueue heads (see tools/u_manual.py).
''',
     r'''namespace {
// Switches SelectThread made to another thread: preemption (below) tells its own by this.
std::atomic<uint64_t> g_schedulerSwitches{0};

// Utage: RunQueueBits from the RunQueue heads (see tools/u_manual.py).
'''),
    ('src/hle/os/os_scheduler.cpp',
     r'''    // Invoke switch callback
    TryInvokeSwitchCallback(runningContext, nextThread, cpu);
''',
     r'''    if (nextThread != runningContext) {
        g_schedulerSwitches.fetch_add(1, std::memory_order_relaxed);
    }
    // Invoke switch callback
    TryInvokeSwitchCallback(runningContext, nextThread, cpu);
'''),
    ('src/hle/os/os_scheduler.cpp',
     r'''    } catch (const ::Memory::AccessViolation& e) {
        LogMemoryError(RT_TAG_OS, "OSUnlockMutex", e);
    }

    OS__RestoreInterrupts_801a65d4(irqState);
}
PPC_NATIVE_OVERRIDE_VOID(805C0B80, OSUnlockMutex_HLE_801a7fc0, (CpuContext* ctx), (ctx));
''',
     r'''    } catch (const ::Memory::AccessViolation& e) {
        LogMemoryError(RT_TAG_OS, "OSUnlockMutex", e);
    }

    OS__RestoreInterrupts_801a65d4(irqState);
    if (irqState != 0) {
        PreemptAtSafePointGated(kPreemptUnlockMutex);  // interrupts back on: a safe point (below)
    }
}
PPC_NATIVE_OVERRIDE_VOID(805C0B80, OSUnlockMutex_HLE_801a7fc0, (CpuContext* ctx), (ctx));

// ============================================================================
// Preemption at safe points (BASARA_PREEMPT=0 turns it off; never in deterministic mode)
// ============================================================================
// On the console a thread runs until a higher-priority one becomes ready: OSSleepTicks' alarm, a
// retrace or any other interrupt that readies one switches to it on the way out of the interrupt
// (__OSReschedule), whatever the running thread was doing. Here guest threads are fibers that switch
// only where the running one blocks (OSSleepThread, OSSleepTicks, a wakeup, the idle loop), and sleep
// timers are delivered only in SelectThread and the idle loop: the interrupt pumps (OSRestoreInterrupts,
// GXBegin, the retrace pacing in GXCopyDisp, Aurora's frame waits) deliver alarms, retraces and audio
// with the scheduler held. So a thread that works or spins without blocking kept every higher-priority
// one off the CPU. Utage's game thread paces its frames itself: sMain's timing pass (0x80716A60)
// busy-waits on OSGetTime, GXCopyDisp waits for the GPU and the retrace on the host. On slow phones
// sSound::StreamThread (priority 2, a 1 ms OSSleepTicks loop, the only thread that refills a voice's
// ring and stops it at its end) went unserved for 1 to 12 seconds, and the voice looped its ring
// (issue #5). Now the guest calls where interrupts come back on (the OSRestoreInterrupts pump, the
// end of OSUnlockMutex) and OSGetTime do what the interrupt return would, at most every 0.5 ms:
// deliver the sleep timers that came due and switch to a higher-priority ready thread. The running
// thread goes back on its run queue and comes back later with its registers as they were.
// Not here: interrupts off, the scheduler held (OSDisableScheduler, a deferred callback batch, an
// alarm handler), inside a retrace or an interrupt callback (those run on a private copy of the
// registers), or a running thread the OS does not show as running. Suspended threads stay off the
// run queues, so they never run. Natives calling these keep their translator contracts: the full
// register file is put back before the guest call returns.
namespace {
constexpr int64_t kPreemptIntervalNanos = 500'000;
constexpr uint64_t kPreemptTimeBaseTicks = TimeBaseContract::kTicksPerSecond / 2000u;  // 0.5 ms
constexpr int64_t kPreemptLogNanos = 60'000'000'000;

bool PreemptOn()
{
    static const bool s_on = [] {
        const char* v = std::getenv("BASARA_PREEMPT");
        const bool on = v == nullptr || v[0] != '0';
        RT_LOGF(RT_TAG_OS, "preempt: %s (a higher-priority guest thread runs at the next safe point; "
                "BASARA_PREEMPT=0 turns it off)\n", on ? "on" : "off");
        return on;
    }();
    return s_on;
}

int64_t PreemptNanos(std::chrono::steady_clock::time_point t)
{
    return std::chrono::duration_cast<std::chrono::nanoseconds>(t.time_since_epoch()).count();
}

void PreemptNoteMax(std::atomic<int64_t>& slot, int64_t value)
{
    int64_t seen = slot.load(std::memory_order_relaxed);
    while (value > seen && !slot.compare_exchange_weak(seen, value, std::memory_order_relaxed)) {
    }
}

std::atomic<uint64_t> g_preemptLastTimeBase{0};
std::atomic<int64_t> g_preemptNextNanos{0};
// The last look, and the scheduler's switch count then: a look with the same count finds the same
// thread running since, so a higher-priority one readied in between waited at most that long.
std::atomic<int64_t> g_preemptLastCheckNanos{0};
std::atomic<uint64_t> g_preemptLastCheckSwitches{0};
thread_local uint32_t g_preemptCalls = 0;
thread_local bool g_inPreempt = false;
// The minute's log (PreemptStatsTick).
std::atomic<uint32_t> g_preemptSwitches[kPreemptSiteCount] = {};
std::atomic<int64_t> g_preemptLongestWaitNanos{0};
std::atomic<int64_t> g_sleepLatestNanos{0};
std::atomic<uint32_t> g_sleepLatestThread{0};
std::atomic<int64_t> g_preemptLogDueNanos{0};

// One look: true when a higher-priority thread ran before this one came back.
bool PreemptNow(PreemptSite site, std::chrono::steady_clock::time_point now)
{
    if (g_inPreempt || DetClock::Enabled() || !Fiber::GuestFiberManager::IsInitialized() ||
        !g_interrupts_enabled.load(std::memory_order_relaxed) || VI_HLE_IsAdvancingRetrace()) {
        return false;
    }
    // The live register file: all guest threads share the persistent context, and an interrupt
    // callback's private copy means this is not the running thread's own code.
    CpuContext* cpu = TryGetCpuContext();
    if (cpu == nullptr || cpu != &GetPersistentCpuContext() || ::Memory::Read32(kSchedulerIdleFlagAddr) != 0) {
        return false;
    }
    const uint32_t running = ::Memory::Read32(kOSRunningContextAddr);
    if (running == 0 || ::Memory::Read32(kOSCurrentContextAddr) != running ||
        ::Memory::Read16(running + kThreadStateOffset) != kThreadStateRunning) {
        return false;
    }
    const uint32_t fiberThread = Fiber::GuestFiberManager::GetCurrentGuestThread();
    if (fiberThread != 0 && fiberThread != running) {
        return false;
    }
    const int32_t priority = static_cast<int32_t>(::Memory::Read32(running + kThreadPriorityOffset));
    if (priority <= 0 || priority > 31) {
        return false;
    }

    const int64_t nowNanos = PreemptNanos(now);
    const int64_t lastCheck = g_preemptLastCheckNanos.exchange(nowNanos, std::memory_order_relaxed);
    const uint64_t switchesNow = g_schedulerSwitches.load(std::memory_order_relaxed);
    const bool ranSinceCheck =
        lastCheck != 0 && g_preemptLastCheckSwitches.exchange(switchesNow, std::memory_order_relaxed) == switchesNow;
    const auto earliestSleep = EarliestSleepDeadline();
    const CpuContext saved = *cpu;

    // The sleep timers that came due, as their alarms would: the sleepers become ready here with the
    // scheduler held, so nothing switches inside; the switch is below.
    g_inPreempt = true;
    OS_HLE_BeginDeferredGuestCallbacks();
    try {
        ProcessSleepTimers(cpu);
    } catch (...) {
        OS_HLE_EndDeferredGuestCallbacks();
        g_inPreempt = false;
        *cpu = saved;
        throw;
    }
    OS_HLE_EndDeferredGuestCallbacks();
    g_inPreempt = false;

    ResyncRunQueueBits();  // the bits as SelectThread will see them
    const uint32_t ready = ::Memory::Read32(kSchedulerPendingFlagAddr);
    if (ready == 0 || static_cast<int32_t>(PPC_Cntlzw(ready)) >= priority) {
        *cpu = saved;
        return false;
    }

    // SelectThread(0) puts this thread back on its run queue and switches to the higher-priority one;
    // the switch keeps this thread's registers and brings them back when it runs again. The copy
    // above undoes what the scheduler wrote into them meanwhile (r3, the switch callback's).
    const int32_t level = OS__DisableInterrupts_801a65ac();
    cpu->gpr[3] = 0;
    SelectThread_801a9c08(cpu);
    const uint64_t switchesAfter = g_schedulerSwitches.load(std::memory_order_relaxed);
    const bool switched = switchesAfter != switchesNow;
    *cpu = saved;
    MkwApplyHostNiMode(cpu->fpscr);
    OS__RestoreInterrupts_801a65d4(level);

    if (switched) {
        g_preemptSwitches[site].fetch_add(1, std::memory_order_relaxed);
        // How long the thread it ran had been ready: from its sleep deadline, or (readied some other
        // way) at most since the previous look, if this thread ran all along since.
        int64_t wait = ranSinceCheck ? nowNanos - lastCheck : 0;
        if (earliestSleep <= now) {
            wait = nowNanos - PreemptNanos(earliestSleep);
        }
        PreemptNoteMax(g_preemptLongestWaitNanos, wait);
        // This thread runs again from here.
        g_preemptLastCheckSwitches.store(switchesAfter, std::memory_order_relaxed);
        g_preemptLastCheckNanos.store(PreemptNanos(std::chrono::steady_clock::now()), std::memory_order_relaxed);
    }
    return switched;
}
} // namespace

bool OsHleInternal::PreemptAtTimeBase(uint64_t timeBase)
{
    // Unsigned: a time base that went back (a pause) starts a new interval at once.
    if (timeBase - g_preemptLastTimeBase.load(std::memory_order_relaxed) < kPreemptTimeBaseTicks) {
        return false;
    }
    g_preemptLastTimeBase.store(timeBase, std::memory_order_relaxed);
    return PreemptOn() && PreemptNow(kPreemptGetTime, std::chrono::steady_clock::now());
}

void OsHleInternal::PreemptAtSafePoint(PreemptSite site)
{
    if (!PreemptOn()) {
        return;
    }
    const auto now = std::chrono::steady_clock::now();
    g_preemptNextNanos.store(PreemptNanos(now) + kPreemptIntervalNanos, std::memory_order_relaxed);
    PreemptNow(site, now);
}

void OsHleInternal::PreemptAtSafePointGated(PreemptSite site)
{
    // A clock read on every call would cost more than some of the calls: one in 8 looks.
    if ((++g_preemptCalls & 7u) != 0 || !PreemptOn()) {
        return;
    }
    const auto now = std::chrono::steady_clock::now();
    const int64_t nowNanos = PreemptNanos(now);
    if (nowNanos < g_preemptNextNanos.load(std::memory_order_relaxed)) {
        return;
    }
    g_preemptNextNanos.store(nowNanos + kPreemptIntervalNanos, std::memory_order_relaxed);
    PreemptNow(site, now);
}

void OsHleInternal::NoteSleepTimerWake(uint32_t threadPtr, int64_t lateNanos)
{
    if (lateNanos > g_sleepLatestNanos.load(std::memory_order_relaxed)) {
        g_sleepLatestNanos.store(lateNanos, std::memory_order_relaxed);
        g_sleepLatestThread.store(threadPtr, std::memory_order_relaxed);
    }
}

// Once a minute: the switches made at safe points, the longest a ready higher-priority thread waited
// for one, and the latest a sleep timer was delivered (with preemption off too, for comparison).
void OsHleInternal::PreemptStatsTick(std::chrono::steady_clock::time_point now)
{
    const int64_t nowNanos = PreemptNanos(now);
    int64_t due = g_preemptLogDueNanos.load(std::memory_order_relaxed);
    if (due == 0) {
        g_preemptLogDueNanos.compare_exchange_strong(due, nowNanos + kPreemptLogNanos, std::memory_order_relaxed);
        return;
    }
    if (nowNanos < due ||
        !g_preemptLogDueNanos.compare_exchange_strong(due, nowNanos + kPreemptLogNanos, std::memory_order_relaxed)) {
        return;
    }
    uint32_t switches[kPreemptSiteCount] = {};
    uint32_t total = 0;
    for (int i = 0; i < kPreemptSiteCount; ++i) {
        switches[i] = g_preemptSwitches[i].exchange(0, std::memory_order_relaxed);
        total += switches[i];
    }
    const int64_t wait = g_preemptLongestWaitNanos.exchange(0, std::memory_order_relaxed);
    const int64_t late = g_sleepLatestNanos.exchange(0, std::memory_order_relaxed);
    const uint32_t lateThread = g_sleepLatestThread.exchange(0, std::memory_order_relaxed);
    RT_LOGF(RT_TAG_OS,
            "preempt (60 s): %u switches to a higher-priority thread at safe points (OSGetTime %u, "
            "OSRestoreInterrupts %u, OSUnlockMutex %u), longest wait of a ready higher-priority thread %.1f ms; "
            "sleep timers delivered up to %.1f ms late (thread 0x%08X)%s\n",
            total, switches[kPreemptGetTime], switches[kPreemptRestoreInterrupts], switches[kPreemptUnlockMutex],
            static_cast<double>(wait) / 1e6, static_cast<double>(late) / 1e6, lateThread,
            PreemptOn() ? "" : "; preemption off (BASARA_PREEMPT=0)");
}
'''),
    # Cheat: infinite Sengoku Boost (1.0.7-dev18.4).
    ('include/runtime_config.h',
     '''    std::optional<bool> cheatInfiniteBasara;
''',
     '''    std::optional<bool> cheatInfiniteBasara;
    std::optional<bool> cheatInfiniteBoost;  // [cheats] infinite_boost: the Sengoku Boost gauge (cheats.cpp)
'''),
    ('include/runtime_config.h',
     '''    config.cheatInfiniteBasara = FindConfigValue<bool>(document, "cheats", "infinite_basara");
''',
     '''    config.cheatInfiniteBasara = FindConfigValue<bool>(document, "cheats", "infinite_basara");
    config.cheatInfiniteBoost = FindConfigValue<bool>(document, "cheats", "infinite_boost");
'''),
    ('include/runtime_config.h',
     '''inline bool CheatInfiniteBasara() { return Get().cheatInfiniteBasara.value_or(false); }
''',
     '''inline bool CheatInfiniteBasara() { return Get().cheatInfiniteBasara.value_or(false); }
inline bool CheatInfiniteBoost() { return Get().cheatInfiniteBoost.value_or(false); }
'''),
    ('include/cheats.h',
     '''void SetFromLauncher(int32_t money, uint32_t amount, uint32_t onceSeq, bool infiniteHp, bool infiniteBasara,
                     bool unlockAll);
''',
     '''void SetFromLauncher(int32_t money, uint32_t amount, uint32_t onceSeq, bool infiniteHp, bool infiniteBasara,
                     bool unlockAll, bool infiniteBoost);
'''),
    ('src/cheats.cpp',
     '''std::atomic<bool> g_infiniteBasara{RuntimeConfigFile::CheatInfiniteBasara()};
''',
     '''std::atomic<bool> g_infiniteBasara{RuntimeConfigFile::CheatInfiniteBasara()};
std::atomic<bool> g_infiniteBoost{RuntimeConfigFile::CheatInfiniteBoost()};
'''),
    ('src/cheats.cpp',
     '''void SetFromLauncher(int32_t money, uint32_t amount, uint32_t onceSeq, bool infiniteHp, bool infiniteBasara,
                     bool unlockAll) {
''',
     '''void SetFromLauncher(int32_t money, uint32_t amount, uint32_t onceSeq, bool infiniteHp, bool infiniteBasara,
                     bool unlockAll, bool infiniteBoost) {
'''),
    ('src/cheats.cpp',
     '''    g_infiniteBasara = infiniteBasara;
''',
     '''    g_infiniteBasara = infiniteBasara;
    g_infiniteBoost = infiniteBoost;
'''),
    ('src/cheats.cpp',
     '''// - The save's game data: money at 0x811AA454;''',
     '''// - The Sengoku Boost gauge (the ring around the portrait): +0x14A0 of 10000 in P1's player object, the one
//   the game's own add (func_804AE15C) takes: *(*(*(0x808F3498) + 0x230) + 0x1C0), 0x808F3498 being r13 - 0x7088.
// - The save's game data: money at 0x811AA454;'''),
    ('src/cheats.cpp',
     '''bool InGuestHeap(uint32_t p) { return p >= 0x80000000u && p < 0x81800000u - 0x400u; }
''',
     '''bool InGuestHeap(uint32_t p) { return p >= 0x80000000u && p < 0x81800000u - 0x400u; }
// MEM1 or MEM2: the player objects can sit in either.
bool InGuestRam(uint32_t p) { return InGuestHeap(p) || (p >= 0x90000000u && p < 0x94000000u - 0x2000u); }
'''),
    ('src/cheats.cpp',
     '''    const bool hp = g_infiniteHp.load(std::memory_order_relaxed);
    const bool basara = g_infiniteBasara.load(std::memory_order_relaxed);
    if (!hp && !basara) {
''',
     '''    if (g_infiniteBoost.load(std::memory_order_relaxed)) {
        // Full as soon as it grows, as the Gecko code "Sengoku Boost gauge MAX when it grows" (044AE1E4 60000000)
        // makes the game's own add do: a boost still runs its course and empties it.
        constexpr uint32_t kBoostMax = 10000u;
        static uint32_t s_player = 0, s_last = 0;
        static bool s_logged = false;
        uint32_t game = 0, slot = 0, player = 0, gauge = 0;
        if (Memory::TryRead32(0x808F3498u, game) && InGuestRam(game) && Memory::TryRead32(game + 0x230u, slot) &&
            InGuestRam(slot) && Memory::TryRead32(slot + 0x1C0u, player) && InGuestRam(player) &&
            Memory::TryRead32(player + 0x14A0u, gauge) && gauge <= kBoostMax) {
            if (player == s_player && gauge > s_last && gauge < kBoostMax &&
                Memory::TryWrite32(player + 0x14A0u, kBoostMax)) {
                LogOnce(s_logged, "infinite Sengoku Boost filled the gauge", kBoostMax);
                gauge = kBoostMax;
            }
            s_player = player;
            s_last = gauge;
        } else {
            s_player = 0;
        }
    }
    const bool hp = g_infiniteHp.load(std::memory_order_relaxed);
    const bool basara = g_infiniteBasara.load(std::memory_order_relaxed);
    if (!hp && !basara) {
'''),
    ('src/android/android_bridge.cpp',
     '''    JNIEnv*, jclass, jint money, jint amount, jint onceSeq, jboolean infiniteHp, jboolean infiniteBasara,
    jboolean unlockAll)
''',
     '''    JNIEnv*, jclass, jint money, jint amount, jint onceSeq, jboolean infiniteHp, jboolean infiniteBasara,
    jboolean unlockAll, jboolean infiniteBoost)
'''),
    ('src/android/android_bridge.cpp',
     '''                            unlockAll == JNI_TRUE);
''',
     '''                            unlockAll == JNI_TRUE, infiniteBoost == JNI_TRUE);
'''),
    # Overlay FPS with a render frameskip: game frames / pictures (1.0.7-dev25).
    ('src/hle/basara_frameskip.cpp',
     '''std::atomic<int> g_renderSkipNow{0};
''',
     '''std::atomic<int> g_renderSkipNow{0};
std::atomic<uint32_t> g_utageFramesTotal{0};  // game frames since boot, drawn or not (BasaraGameFramesTotal)
'''),
    ('src/hle/basara_frameskip.cpp',
     '''    ++g_utageFrames;
''',
     '''    ++g_utageFrames;
    g_utageFramesTotal.fetch_add(1, std::memory_order_relaxed);
'''),
    ('src/hle/basara_frameskip.cpp',
     '''int BasaraRenderSkip_Effective() {
    return g_renderSkipNow.load(std::memory_order_relaxed);
}
''',
     '''int BasaraRenderSkip_Effective() {
    return g_renderSkipNow.load(std::memory_order_relaxed);
}

// Game frames since boot, drawn or not: the overlay shows them as FPS while a render frameskip draws fewer.
uint32_t BasaraGameFramesTotal() {
    return g_utageFramesTotal.load(std::memory_order_relaxed);
}
'''),
    ('include/hle_stubs.h',
     '''int BasaraRenderSkip_Effective();
''',
     '''int BasaraRenderSkip_Effective();
// Game frames since boot, drawn or not (basara_frameskip.cpp).
uint32_t BasaraGameFramesTotal();
'''),
    ('src/settings_overlay.cpp',
     '''namespace settings_overlay {
namespace {
''',
     '''int BasaraRenderSkip_Effective();  // hle/basara_frameskip.cpp
uint32_t BasaraGameFramesTotal();  // hle/basara_frameskip.cpp

namespace settings_overlay {
namespace {
'''),
    ('src/settings_overlay.cpp',
     '''struct ShownFps {
    float fps = -1.0f;
    float worstMs = 0.0f;
};
''',
     '''// With a render frameskip the pictures are fewer than the game's frames: FPS is then the game's frames (its
// speed) and the pictures come after it (30/15), as a player reads FPS to see whether the game slows down.
struct ShownFps {
    float fps = -1.0f;
    float drawnFps = -1.0f;  // the pictures, when a render frameskip draws fewer than the game's frames
    float worstMs = 0.0f;
};
'''),
    ('src/settings_overlay.cpp',
     '''    static uint32_t s_startGame = 0;
    const Clock::time_point now = Clock::now();
    const uint32_t game = VI_HLE_PresentedFramesTotal();
''',
     '''    static uint32_t s_startGame = 0;
    static uint32_t s_startLogic = 0;
    const Clock::time_point now = Clock::now();
    const uint32_t game = VI_HLE_PresentedFramesTotal();
    const uint32_t logic = BasaraGameFramesTotal();
'''),
    ('src/settings_overlay.cpp',
     '''        s_startMotion = timing.totalNewMotionCount;
        s_startGame = game;
        return s_shown;
    }
''',
     '''        s_startMotion = timing.totalNewMotionCount;
        s_startGame = game;
        s_startLogic = logic;
        return s_shown;
    }
'''),
    ('src/settings_overlay.cpp',
     '''    s_shown.worstMs = static_cast<float>(timing.worstFrameTimeMs);
    s_start = now;
    s_startMotion = timing.totalNewMotionCount;
    s_startGame = game;
    return s_shown;
''',
     '''    const double logicFps = (logic - s_startLogic) / secs;
    s_shown.drawnFps = -1.0f;
    if (BasaraRenderSkip_Effective() > 0 && logicFps > s_shown.fps + 1.0) {
        s_shown.drawnFps = s_shown.fps;
        s_shown.fps = static_cast<float>(logicFps);
    }
    s_shown.worstMs = static_cast<float>(timing.worstFrameTimeMs);
    s_start = now;
    s_startMotion = timing.totalNewMotionCount;
    s_startGame = game;
    s_startLogic = logic;
    return s_shown;
'''),
    ('src/settings_overlay.cpp',
     '''        if (fps >= 0.0f) std::snprintf(v, sizeof(v), "%.0f", fps);
''',
     '''        if (fps >= 0.0f && shown.drawnFps >= 0.0f) std::snprintf(v, sizeof(v), "%.0f/%.0f", fps, shown.drawnFps);
        else if (fps >= 0.0f) std::snprintf(v, sizeof(v), "%.0f", fps);
'''),
    # 1.0.7: a GPU spike jumps dynamic resolution straight to the step predicted to fit, down to the
    # 240-line floor (an OPPO A54 took ~18 s from 100% to 50% on the 3D main menu); BASARA_DYNRES_JUMP=0.
    ('src/display_settings.cpp',
     'constexpr uint64_t kDynEmergencyDrops = 6;    // presenter drops in one window (a tenth of the frames)\n',
     'constexpr uint64_t kDynEmergencyDrops = 6;    // presenter drops in one window (a tenth of the frames)\n// A spike also jumps to the step predicted to fit, down to the 240-line floor (the emergency lines, 336,\n// date from the 480-line floor and now stop above it). The frame time is split into a part that stays at\n// any render size (the surface-size passes, the encode) and a part that follows the pixels, the square\n// of the line factor; the aim is a share of the frame period. An OPPO A54 (GE8320, 30 FPS Lock) on the\n// 3D main menu at 1x went 100% -> 70% at "prepare 66.8 ms", then 70 -> 60 -> 50 a step per five\n// windows: 14-20 fps for ~18 s (1.0.7-dev22). Its worker time there fit ~13 ms + 51 ms x the pixel\n// share, which this model puts at 50% in one jump. BASARA_DYNRES_JUMP=0: the emergency lines only.\nconstexpr double kDynJumpShare = 0.8;         // of the frame period (26.7 ms under the 30 FPS Lock)\nconstexpr double kDynJumpFixedShare = 0.25;   // of the measured frame time, kept at any render size\nbool DynJump() {\n    static const bool on = [] {\n        const char* v = std::getenv("BASARA_DYNRES_JUMP");\n        return v == nullptr || v[0] != \'0\';\n    }();\n    return on;\n}\n'),
    ('src/display_settings.cpp',
     '        while (target + 1 < kDynStepCount && curLines * kDynSteps[target + 1] >= emergencyLines - 0.5f) {\n            ++target;\n        }\n        if (target > g_dynStep && (!g_dynEmergency || curLines * kDynSteps[g_dynStep] > emergencyLines)) {\n            g_dynEmergency = true;\n            g_dynCalm = 0;\n            g_dynSinceChange = 0;\n            RT_LOGF(RT_TAG_VI,\n                    "dynamic resolution: %.0f%% -> %.0f%% (gpu spike: gpu %.2f ms, prepare %.2f ms a frame, %llu "\n                    "dropped, emergency %.0f lines)\\n",\n                    kDynSteps[g_dynStep] * 100.0f, kDynSteps[target] * 100.0f, gpuMs, prepareMs,\n                    static_cast<unsigned long long>(dropped), curLines * kDynSteps[target]);\n',
     '        while (target + 1 < kDynStepCount && curLines * kDynSteps[target + 1] >= emergencyLines - 0.5f) {\n            ++target;\n        }\n        // ...or deeper, to the step predicted to fit (kDynJumpShare), never under the 240-line floor. The\n        // frame time is the worker\'s cycle when the GPU holds it in prepare (no timestamps on tier 0).\n        int predicted = -1;\n        double frameMs = 0.0;\n        if (DynJump()) {\n            frameMs = std::max(std::max(gpuMs, busyMs), prepareMs);\n            const double wantMs = kDynJumpShare * (1000.0 / 60.0) * budget;\n            const double share = (wantMs / std::max(frameMs, 1.0) - kDynJumpFixedShare) / (1.0 - kDynJumpFixedShare);\n            const float want = kDynSteps[g_dynStep] * static_cast<float>(std::sqrt(std::clamp(share, 0.0, 1.0)));\n            const float floorLines = std::min(emergencyLines, kDynMinLines);\n            predicted = g_dynStep;\n            while (predicted + 1 < kDynStepCount && kDynSteps[predicted] > want + 0.001f &&\n                   curLines * kDynSteps[predicted + 1] >= floorLines - 0.5f) {\n                ++predicted;\n            }\n            target = std::max(target, predicted);\n        }\n        if (target > g_dynStep &&\n            (predicted >= 0 || !g_dynEmergency || curLines * kDynSteps[g_dynStep] > emergencyLines)) {\n            g_dynEmergency = true;\n            g_dynCalm = 0;\n            g_dynSinceChange = 0;\n            char predictedNote[64] = "";\n            if (predicted >= 0) {\n                std::snprintf(predictedNote, sizeof(predictedNote), ", %.1f ms a frame predicts %.0f%%", frameMs,\n                              kDynSteps[predicted] * 100.0f);\n            }\n            RT_LOGF(RT_TAG_VI,\n                    "dynamic resolution: %.0f%% -> %.0f%% (gpu spike: gpu %.2f ms, prepare %.2f ms a frame, %llu "\n                    "dropped, emergency %.0f lines%s)\\n",\n                    kDynSteps[g_dynStep] * 100.0f, kDynSteps[target] * 100.0f, gpuMs, prepareMs,\n                    static_cast<unsigned long long>(dropped), curLines * kDynSteps[target], predictedNote);\n'),
    # 1.0.7 release safety: crash handler chained (tombstones) with a signal-safe record and the build id,
    # memory dumps opt-in, env.txt only from the app folder, Config.toml written whole under a lock.
    ('src/main.cpp',
     '#if defined(__ANDROID__)\n#include <android/fdsan.h>\n#include <sys/system_properties.h>\n#if defined(__aarch64__)',
     '#if defined(__ANDROID__)\n#include <android/fdsan.h>\n#include <dlfcn.h>\n#include <elf.h>\n#include <fcntl.h>\n#include <link.h>\n#include <sys/prctl.h>\n#include <sys/stat.h>\n#include <sys/system_properties.h>\n#if defined(__aarch64__)'),
    ('src/main.cpp',
     "#if defined(__ANDROID__) && defined(__aarch64__)\n// A host code address as module+offset, so a tester's crash can be symbolized against the same\n// build's libmain.so.",
     '#if defined(__ANDROID__)\n// The native crash record (crash/crash_native.txt): written first in the fault and abort handlers with\n// open() and write() alone, so it is there even when the fuller report after it (iostreams, dladdr,\n// malloc) hangs on a heap the crash corrupted, which the OPPO A54\'s PowerVR driver crash looks like. It\n// names the build (libmain\'s GNU build id, the app\'s version), so the matching libmain.so symbolizes it,\n// and carries /proc/self/maps for every other library. Then the signal goes on to the handler that was\n// there before ours (debuggerd\'s, through ART\'s sigchain), so Android writes its tombstone and records a\n// native crash, where ours used to end the process with _Exit and leave nothing (backbone audit C1/C2,\n// 2026-11-28). Everything is prepared at start; nothing here runs outside a crash.\nchar g_crashDir[512] = "";\nchar g_crashRecordPath[600] = "";\nchar g_libmainBuildId[48] = "unknown";\nchar g_appVersion[48] = "unknown";\nuintptr_t g_libmainBase = 0;\nstruct sigaction g_previousSegv {};\nstruct sigaction g_previousBus {};\nstruct sigaction g_previousAbrt {};\nstd::atomic<bool> g_previousSaved{false};\nvolatile sig_atomic_t g_crashSignal = 0;\n\nstruct BuildIdSearch {\n    uintptr_t address;\n    char* out;\n    size_t outSize;\n};\n\n// dl_iterate_phdr: the GNU build id of the module whose PT_LOAD holds `address` (libmain.so).\nint FindBuildId(dl_phdr_info* info, size_t, void* data) {\n    auto* search = static_cast<BuildIdSearch*>(data);\n    bool mine = false;\n    for (int i = 0; i < info->dlpi_phnum && !mine; ++i) {\n        const ElfW(Phdr)& ph = info->dlpi_phdr[i];\n        const uintptr_t start = info->dlpi_addr + ph.p_vaddr;\n        mine = ph.p_type == PT_LOAD && search->address >= start && search->address < start + ph.p_memsz;\n    }\n    if (!mine) return 0;\n    for (int i = 0; i < info->dlpi_phnum; ++i) {\n        const ElfW(Phdr)& ph = info->dlpi_phdr[i];\n        if (ph.p_type != PT_NOTE) continue;\n        const auto* note = reinterpret_cast<const uint8_t*>(info->dlpi_addr + ph.p_vaddr);\n        const uint8_t* end = note + ph.p_memsz;\n        while (note + sizeof(ElfW(Nhdr)) <= end) {\n            const auto* header = reinterpret_cast<const ElfW(Nhdr)*>(note);\n            const uint8_t* name = note + sizeof(ElfW(Nhdr));\n            const uint8_t* desc = name + ((header->n_namesz + 3u) & ~3u);\n            if (header->n_type == NT_GNU_BUILD_ID && header->n_namesz == 4 && std::memcmp(name, "GNU", 4) == 0) {\n                const size_t bytes = std::min<size_t>(header->n_descsz, (search->outSize - 1) / 2);\n                for (size_t k = 0; k < bytes; ++k) std::snprintf(search->out + k * 2, 3, "%02x", desc[k]);\n                return 1;\n            }\n            note = desc + ((header->n_descsz + 3u) & ~3u);\n        }\n    }\n    return 1;\n}\n\n// At start: the build id, the app\'s version and the record\'s path, all kept in fixed buffers.\nvoid PrepareCrashRecord() {\n    Dl_info dl{};\n    if (dladdr(reinterpret_cast<void*>(&PrepareCrashRecord), &dl) != 0) {\n        g_libmainBase = reinterpret_cast<uintptr_t>(dl.dli_fbase);\n    }\n    BuildIdSearch search{reinterpret_cast<uintptr_t>(&PrepareCrashRecord), g_libmainBuildId, sizeof(g_libmainBuildId)};\n    dl_iterate_phdr(FindBuildId, &search);\n    if (const char* version = std::getenv("BASARA_APP_VERSION"); version != nullptr && version[0] != \'\\0\') {\n        std::snprintf(g_appVersion, sizeof(g_appVersion), "%s", version);\n    }\n    // The run\'s crash/ folder next to log/ (GetRunCrashDirectory), without making it now: an empty one\n    // would sit in every run.\n    std::filesystem::path crash = GetRunLogDirectory();\n    if (SharedLogDirectory() != nullptr && crash == std::filesystem::path(SharedLogDirectory())) {\n        crash = crash.parent_path() / "crash";\n    }\n    const std::string dir = RuntimeConfigFile::PathToUtf8(crash);\n    if (!dir.empty() && dir.size() + 20 < sizeof(g_crashDir)) {\n        std::snprintf(g_crashDir, sizeof(g_crashDir), "%s", dir.c_str());\n        std::snprintf(g_crashRecordPath, sizeof(g_crashRecordPath), "%s/crash_native.txt", dir.c_str());\n    }\n}\n\n// The same, in console.log once it is open (PrepareCrashRecord runs before it): which libmain.so\n// symbolizes this run\'s crashes.\nvoid LogCrashRecordSetup() {\n    RT_LOG(RT_TAG_RUNTIME) << "crash handler: chained to the system\'s (tombstones), libmain build id "\n                           << g_libmainBuildId << ", app " << g_appVersion << std::endl;\n}\n\n// A line put together in a fixed buffer and written with write(): nothing that can take a lock.\nstruct CrashText {\n    char buf[768];\n    size_t len = 0;\n    void str(const char* s) {\n        while (s != nullptr && *s != \'\\0\' && len + 1 < sizeof(buf)) buf[len++] = *s++;\n    }\n    void hex(uintptr_t value) {\n        str("0x");\n        char digits[16];\n        int n = 0;\n        do {\n            digits[n++] = "0123456789abcdef"[value & 15u];\n            value >>= 4;\n        } while (value != 0 && n < 16);\n        while (n > 0 && len + 1 < sizeof(buf)) buf[len++] = digits[--n];\n    }\n    void dec(long value) {\n        if (value < 0) {\n            str("-");\n            value = -value;\n        }\n        char digits[20];\n        int n = 0;\n        do {\n            digits[n++] = static_cast<char>(\'0\' + value % 10);\n            value /= 10;\n        } while (value != 0 && n < 20);\n        while (n > 0 && len + 1 < sizeof(buf)) buf[len++] = digits[--n];\n    }\n    void flush(int fd) {\n        for (size_t off = 0; off < len;) {\n            const ssize_t wrote = write(fd, buf + off, len - off);\n            if (wrote <= 0) break;\n            off += static_cast<size_t>(wrote);\n        }\n        len = 0;\n    }\n};\n\nvoid WriteCrashRecord(int sig, const siginfo_t* info, void* ucontextVoid) {\n    if (g_crashRecordPath[0] == \'\\0\') return;\n    mkdir(g_crashDir, 0775);\n    const int fd = open(g_crashRecordPath, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0664);\n    if (fd < 0) return;\n    CrashText text;\n    text.str("reason: native crash (signal ");\n    text.dec(sig);\n    text.str(sig == SIGSEGV ? " SIGSEGV" : sig == SIGBUS ? " SIGBUS" : sig == SIGABRT ? " SIGABRT" : "");\n    text.str(")\\napp: ");\n    text.str(g_appVersion);\n    text.str("\\nlibmain build id: ");\n    text.str(g_libmainBuildId);\n    text.str("\\nlibmain base: ");\n    text.hex(g_libmainBase);\n    text.str("\\nthread: ");\n    text.dec(gettid());\n    char threadName[17] = {};\n    if (prctl(PR_GET_NAME, threadName) == 0) {\n        text.str(" ");\n        text.str(threadName);\n    }\n    text.str("\\n");\n    if (info != nullptr) {\n        text.str("si_code ");\n        text.dec(info->si_code);\n        text.str(", fault address ");\n        text.hex(reinterpret_cast<uintptr_t>(info->si_addr));\n        text.str("\\n");\n    }\n#if defined(__aarch64__)\n    if (ucontextVoid != nullptr) {\n        const auto& mc = static_cast<ucontext_t*>(ucontextVoid)->uc_mcontext;\n        text.str("pc ");\n        text.hex(mc.pc);\n        text.str(" (libmain+");\n        text.hex(mc.pc - g_libmainBase);\n        text.str("), lr ");\n        text.hex(mc.regs[30]);\n        text.str(" (libmain+");\n        text.hex(mc.regs[30] - g_libmainBase);\n        text.str("), sp ");\n        text.hex(mc.sp);\n        text.str("\\n");\n    }\n#endif\n    text.str("The tombstone (Android 12+: last_crash_tombstone.pb) has the full backtrace.\\n--- /proc/self/maps ---\\n");\n    text.flush(fd);\n    const int maps = open("/proc/self/maps", O_RDONLY | O_CLOEXEC);\n    if (maps >= 0) {\n        char chunk[4096];\n        for (ssize_t got; (got = read(maps, chunk, sizeof(chunk))) > 0;) {\n            for (ssize_t off = 0; off < got;) {\n                const ssize_t wrote = write(fd, chunk + off, static_cast<size_t>(got - off));\n                if (wrote <= 0) break;\n                off += wrote;\n            }\n        }\n        close(maps);\n    }\n    close(fd);\n}\n\n// Back to the handler that was there before ours: a fault runs its instruction again when this returns,\n// now with that handler; a signal sent with kill/raise (si_code <= 0) or an abort is raised again and\n// delivered when this returns.\nvoid ChainToPreviousHandler(int sig, const siginfo_t* info) {\n    if (!g_previousSaved.load(std::memory_order_acquire)) {\n        signal(sig, SIG_DFL);\n        raise(sig);\n        return;\n    }\n    const struct sigaction* previous = sig == SIGSEGV ? &g_previousSegv : sig == SIGBUS ? &g_previousBus : &g_previousAbrt;\n    sigaction(sig, previous, nullptr);\n    if (sig == SIGABRT || info == nullptr || info->si_code <= 0) raise(sig);\n}\n\n// The fuller report took over 10 s (a lock held by the crashed code): hand the crash on from here.\nvoid CrashReportTimedOut(int) {\n    const int sig = g_crashSignal != 0 ? g_crashSignal : SIGABRT;\n    if (g_previousSaved.load(std::memory_order_acquire)) {\n        const struct sigaction* previous = sig == SIGSEGV ? &g_previousSegv : sig == SIGBUS ? &g_previousBus : &g_previousAbrt;\n        sigaction(sig, previous, nullptr);\n    } else {\n        signal(sig, SIG_DFL);\n    }\n    raise(sig);\n}\n\nvoid ArmCrashReportTimeout(int sig) {\n    g_crashSignal = sig;\n    struct sigaction timeout {};\n    timeout.sa_handler = CrashReportTimedOut;\n    sigemptyset(&timeout.sa_mask);\n    sigaction(SIGALRM, &timeout, nullptr);\n    alarm(10);\n}\n#endif\n\n#if defined(__ANDROID__) && defined(__aarch64__)\n// A host code address as module+offset, so a tester\'s crash can be symbolized against the same\n// build\'s libmain.so.'),
    ('src/main.cpp',
     "    // Guard against re-entrancy: if we crash while reporting, don't recurse.\n    static std::atomic_flag s_inCrashHandler = ATOMIC_FLAG_INIT;\n    if (s_inCrashHandler.test_and_set()) {\n        std::_Exit(EXIT_FAILURE);\n    }\n\n    ReportUnhandledSignalFault(sig, faultAddress);",
     "    // Guard against re-entrancy: if we crash while reporting, don't recurse.\n    static std::atomic_flag s_inCrashHandler = ATOMIC_FLAG_INIT;\n    if (s_inCrashHandler.test_and_set()) {\n#if defined(__ANDROID__)\n        ChainToPreviousHandler(sig, info);\n        return;\n#else\n        std::_Exit(EXIT_FAILURE);\n#endif\n    }\n\n#if defined(__ANDROID__)\n    WriteCrashRecord(sig, info, ucontextVoid);\n    ArmCrashReportTimeout(sig);\n#endif\n    ReportUnhandledSignalFault(sig, faultAddress);"),
    ('src/main.cpp',
     '    ShowRuntimeFatalPopup("a native crash occurred", popupDetails.str());\n    DumpHostStackTrace();\n    WriteFatalLogImpl(sig == SIGBUS ? "sigbus" : "sigsegv");\n\n    std::cerr.flush();\n    std::cout.flush();\n    std::fflush(stdout);\n    std::fflush(stderr);\n    std::_Exit(EXIT_FAILURE);\n}',
     '    ShowRuntimeFatalPopup("a native crash occurred", popupDetails.str());\n    DumpHostStackTrace();\n    WriteFatalLogImpl(sig == SIGBUS ? "sigbus" : "sigsegv");\n\n    std::cerr.flush();\n    std::cout.flush();\n    std::fflush(stdout);\n    std::fflush(stderr);\n#if defined(__ANDROID__)\n    alarm(0);\n    ChainToPreviousHandler(sig, info);\n#else\n    std::_Exit(EXIT_FAILURE);\n#endif\n}'),
    ('src/main.cpp',
     "    sigaction(SIGSEGV, &action, nullptr);\n    // A touch beyond a memfd-backed mapping's ftruncate()'d size raises SIGBUS rather than\n    // SIGSEGV on Linux; region sizing should make this unreachable, but routing it to the same\n    // handler costs nothing and avoids a silent gap if it ever isn't.\n    sigaction(SIGBUS, &action, nullptr);\n}",
     "#if defined(__ANDROID__)\n    sigaction(SIGSEGV, &action, &g_previousSegv);\n    sigaction(SIGBUS, &action, &g_previousBus);\n    g_previousSaved.store(true, std::memory_order_release);\n    PrepareCrashRecord();\n#else\n    sigaction(SIGSEGV, &action, nullptr);\n    // A touch beyond a memfd-backed mapping's ftruncate()'d size raises SIGBUS rather than\n    // SIGSEGV on Linux; region sizing should make this unreachable, but routing it to the same\n    // handler costs nothing and avoids a silent gap if it ever isn't.\n    sigaction(SIGBUS, &action, nullptr);\n#endif\n}"),
    ('src/main.cpp',
     'void AbortSignalHandler(int signum) {\n    // Guard against re-entrancy if multiple aborts are raised in quick succession\n    if (g_abortSignalHandled.test_and_set()) {\n        std::_Exit(EXIT_FAILURE);\n    }\n',
     'void AbortSignalHandler(int signum) {\n    // Guard against re-entrancy if multiple aborts are raised in quick succession\n    if (g_abortSignalHandled.test_and_set()) {\n#if defined(__ANDROID__)\n        ChainToPreviousHandler(SIGABRT, nullptr);\n        return;\n#else\n        std::_Exit(EXIT_FAILURE);\n#endif\n    }\n#if defined(__ANDROID__)\n    WriteCrashRecord(SIGABRT, nullptr, nullptr);\n    ArmCrashReportTimeout(SIGABRT);\n#endif\n'),
    ('src/main.cpp',
     '    // Skip detailed dump if already reported by another handler\n    if (g_fatalErrorReported.load(std::memory_order_acquire)) {\n        std::fflush(stderr);\n        std::fflush(stdout);\n        std::_Exit(EXIT_FAILURE);\n    }\n\n    WriteFatalLogImpl("sigabrt");\n\n    std::fflush(stderr);\n    std::fflush(stdout);\n    std::_Exit(EXIT_FAILURE);\n}',
     '    // Skip detailed dump if already reported by another handler\n    if (g_fatalErrorReported.load(std::memory_order_acquire)) {\n        std::fflush(stderr);\n        std::fflush(stdout);\n#if defined(__ANDROID__)\n        alarm(0);\n        ChainToPreviousHandler(SIGABRT, nullptr);\n        return;\n#else\n        std::_Exit(EXIT_FAILURE);\n#endif\n    }\n\n    WriteFatalLogImpl("sigabrt");\n\n    std::fflush(stderr);\n    std::fflush(stdout);\n#if defined(__ANDROID__)\n    alarm(0);\n    ChainToPreviousHandler(SIGABRT, nullptr);\n#else\n    std::_Exit(EXIT_FAILURE);\n#endif\n}'),
    ('src/main.cpp',
     '    InitializeProcessTranscript(argc, argv);\n    std::signal(SIGABRT, AbortSignalHandler);',
     '    InitializeProcessTranscript(argc, argv);\n#if defined(__ANDROID__)\n    LogCrashRecordSetup();\n    {\n        struct sigaction abortAction {};\n        abortAction.sa_handler = AbortSignalHandler;\n        sigemptyset(&abortAction.sa_mask);\n        sigaction(SIGABRT, &abortAction, &g_previousAbrt);\n    }\n#else\n    std::signal(SIGABRT, AbortSignalHandler);\n#endif'),
    ('src/main.cpp',
     '    static std::atomic_bool s_memorySnapshotWritten{false};\n    if (!s_memorySnapshotWritten.exchange(true, std::memory_order_acq_rel)) {\n        SystemBridge::WriteGuestMemorySnapshot(out, runDirectory / "mem1.bin");\n    }',
     '    // On Android only with BASARA_CRASH_MEMDUMP=1: ~152 MB on the phone\'s storage at every crash, and\n    // slow to write from a crashed process (the backbone audit, M4).\n    bool wantSnapshot = true;\n#if defined(__ANDROID__)\n    const char* memDump = std::getenv("BASARA_CRASH_MEMDUMP");\n    wantSnapshot = memDump != nullptr && memDump[0] == \'1\';\n#endif\n    static std::atomic_bool s_memorySnapshotWritten{false};\n    if (wantSnapshot && !s_memorySnapshotWritten.exchange(true, std::memory_order_acq_rel)) {\n        SystemBridge::WriteGuestMemorySnapshot(out, runDirectory / "mem1.bin");\n    }'),
    ('src/main.cpp',
     '            // Phones whose SELinux keeps debug.* properties from apps: env.txt in BASARA_LOG_DIR (the\n            // run\'s folder) or a folder above it, e.g. /sdcard/Basara2Heroes-Beta/env.txt (adb push),\n            // one NAME=value a line, applied before the GPU driver loads.\n            std::FILE* envFile = nullptr;\n            if (const char* logDir = std::getenv("BASARA_LOG_DIR"); logDir != nullptr) {\n                for (std::filesystem::path dir(logDir); envFile == nullptr && !dir.empty() && dir != dir.parent_path();\n                     dir = dir.parent_path()) {\n                    envFile = std::fopen((dir / "env.txt").c_str(), "r");\n                }\n            }',
     '            // Phones whose SELinux keeps debug.* properties from apps: env.txt in BASARA_LOG_DIR (the\n            // run\'s log/ folder) or a folder above it up to the app\'s own (Logs/<run>/log, Logs/<run>,\n            // Logs, SB3Utage), e.g. /sdcard/SB3Utage/env.txt (adb push), one NAME=value a line, applied\n            // before the GPU driver loads. It used to be looked for up to /, so a stray /sdcard/env.txt\n            // changed the game too (the backbone audit and the curation, 2026-11-28).\n            std::FILE* envFile = nullptr;\n            if (const char* logDir = std::getenv("BASARA_LOG_DIR"); logDir != nullptr) {\n                std::filesystem::path dir(logDir);\n                for (int level = 0; level < 4 && envFile == nullptr && !dir.empty() && dir != dir.parent_path();\n                     ++level, dir = dir.parent_path()) {\n                    envFile = std::fopen((dir / "env.txt").c_str(), "r");\n                }\n            }'),
    ('src/main.cpp',
     '                        if (const size_t eq = item.find(\'=\'); eq != std::string::npos && eq > 0 && item[0] != \'#\') {\n                            setenv(item.substr(0, eq).c_str(), item.substr(eq + 1).c_str(), 1);\n                            RT_LOG(RT_TAG_RUNTIME) << "env.txt: " << item << std::endl;\n                        }',
     '                        if (const size_t eq = item.find(\'=\'); eq != std::string::npos && eq > 0 && item[0] != \'#\') {\n                            const std::string name = item.substr(0, eq);\n                            // The folders and files the app hands the game stay the app\'s.\n                            const auto endsWith = [&name](std::string_view tail) {\n                                return name.size() >= tail.size() && name.compare(name.size() - tail.size(), tail.size(), tail) == 0;\n                            };\n                            if (endsWith("_DIR") || endsWith("_FILE") || endsWith("_MARKER") || name == "BASARA_DVD_IMAGE" ||\n                                name == "BASARA_GPU_DRIVER" || name == "BASARA_TEXTURE_PACKS") {\n                                RT_LOG(RT_TAG_RUNTIME) << "env.txt: " << name << " left as the app set it" << std::endl;\n                                continue;\n                            }\n                            setenv(name.c_str(), item.substr(eq + 1).c_str(), 1);\n                            RT_LOG(RT_TAG_RUNTIME) << "env.txt: " << item << std::endl;\n                        }'),
    ('include/runtime_config.h',
     '#include <map>\n',
     '#include <map>\n#include <mutex>\n'),
    ('include/runtime_config.h',
     "inline bool WriteSetting(std::string_view section, std::string_view key, std::string_view value) {\n    const auto path = ResolveConfigPath();\n    std::ifstream input(path);\n    std::vector<std::string> lines;\n    std::string line;\n    while (std::getline(input, line)) {\n        if (!line.empty() && line.back() == '\\r') {\n            line.pop_back();\n        }\n        lines.push_back(std::move(line));\n    }\n",
     "inline bool WriteSetting(std::string_view section, std::string_view key, std::string_view value) {\n    // One writer at a time: the app's settings (JNI, the UI thread) and the game's own (the settings bar,\n    // volume) both come here, and two read-modify-writes crossing lost one change or tore the file.\n    static std::mutex s_writeMutex;\n    const std::lock_guard<std::mutex> lock(s_writeMutex);\n    const auto path = ResolveConfigPath();\n    std::ifstream input(path);\n    std::vector<std::string> lines;\n    std::string line;\n    while (std::getline(input, line)) {\n        if (!line.empty() && line.back() == '\\r') {\n            line.pop_back();\n        }\n        lines.push_back(std::move(line));\n    }\n    input.close();\n"),
    ('include/runtime_config.h',
     '    std::ofstream output(path, std::ios::trunc);\n    if (!output) {\n        std::cerr << "[runtime-config] Unable to write " << PathToUtf8(path) << std::endl;\n        return false;\n    }\n    for (const auto& outputLine : lines) {\n        output << outputLine << \'\\n\';\n    }\n    return static_cast<bool>(output);\n}',
     '    // Written whole to Config.toml.tmp, then renamed over Config.toml: a reader (the app, the next start)\n    // never sees a half-written file, which loaded as built-in defaults (every setting reset; the backbone\n    // audit, C6).\n    std::filesystem::path temporary = path;\n    temporary += ".tmp";\n    {\n        std::ofstream output(temporary, std::ios::trunc);\n        if (!output) {\n            std::cerr << "[runtime-config] Unable to write " << PathToUtf8(temporary) << std::endl;\n            return false;\n        }\n        for (const auto& outputLine : lines) {\n            output << outputLine << \'\\n\';\n        }\n        output.flush();\n        if (!output) {\n            std::cerr << "[runtime-config] Unable to write " << PathToUtf8(temporary) << std::endl;\n            output.close();\n            std::filesystem::remove(temporary, ec);\n            return false;\n        }\n    }\n    std::filesystem::rename(temporary, path, ec);\n    if (ec) {\n        std::cerr << "[runtime-config] Unable to replace " << PathToUtf8(path) << ": " << ec.message() << std::endl;\n        std::error_code ignored;\n        std::filesystem::remove(temporary, ignored);\n        return false;\n    }\n    return true;\n}'),
    # The transcript's first line names the app's version on Android (it said "WiiCompiled version unknown").
    ('src/main.cpp',
     '    const std::string setupVersion = ReadInstalledSetupVersion();\n',
     '    std::string setupVersion = ReadInstalledSetupVersion();\n#if defined(__ANDROID__)\n    if (const char* app = std::getenv("BASARA_APP_VERSION"); setupVersion.empty() && app != nullptr && app[0] != \'\x00\') {\n        setupVersion = std::string("(SB3Utage ") + app + ")";\n    }\n#endif\n'),
    # Settings > Display > Screen Colours (aurora gpu.cpp): brightness, contrast, saturation and gamma
    # 0-100 and FXAA on the final copy of the picture (a player asked for AetherSX2's Shade Boost and
    # Dolphin's post-processing, 2026-11-30).
    ('src/android/android_bridge.cpp',
     '// GameActivity.nativeSetGamepadMap: Settings > Controls > Gamepad Buttons (virtual_remote.h).\n',
     '// GameActivity.nativeSetColorAdjust: Settings > Display > Screen Colours (aurora gpu.cpp).\n'
     'JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeSetColorAdjust(JNIEnv*, jclass, jint brightness,\n'
     '                                                                                        jint contrast, jint saturation,\n'
     '                                                                                        jint gamma, jboolean fxaa)\n'
     '{\n'
     '    aurora_set_color_adjust(brightness, contrast, saturation, gamma, fxaa == JNI_TRUE);\n'
     '}\n\n'
     '// GameActivity.nativeSetGamepadMap: Settings > Controls > Gamepad Buttons (virtual_remote.h).\n'),
    # Portrait (the app's Screen Orientation): the picture sits above the touch controls in 16:9; Fill
    # would make it as narrow as the screen and Hor+ would narrow the cameras. A turn between landscape
    # and portrait renders again with the other aspect (2026-11-30).
    ('src/display_settings.cpp',
     'int32_t EffectiveAspect(int32_t aspect) {\n    return aspect;\n}\n',
     'int32_t EffectiveAspect(int32_t aspect) {\n'
     '    if (aspect == kAspectFill && g_surfaceHeight > g_surfaceWidth) {\n'
     '        return kAspect16x9;  // portrait: the picture above the touch controls\n'
     '    }\n'
     '    return aspect;\n}\n'),
    ('src/display_settings.cpp',
     '            g_surfaceWidth = surfaceWidth;\n            g_surfaceHeight = surfaceHeight;\n            // A "match screen" render follows every size.\n            if (g_current.renderScale <= 0.0f) {\n',
     '            const bool wasLandscape = g_surfaceWidth >= g_surfaceHeight;\n'
     '            g_surfaceWidth = surfaceWidth;\n            g_surfaceHeight = surfaceHeight;\n'
     '            // A "match screen" render follows every size, and every render a turn between landscape\n'
     '            // and portrait (Fill becomes 16:9 there: EffectiveAspect).\n'
     '            if (g_current.renderScale <= 0.0f || (surfaceWidth >= surfaceHeight) != wasLandscape) {\n'),
    # Portrait (Screen Orientation): the overlay is sized from the screen's short side; from the height it
    # came out at its largest on a tall screen and ran off the right edge (2026-11-30).
    ('src/settings_overlay.cpp',
     '    const float ui = std::clamp(io.DisplaySize.y * 0.03f / 13.0f, 1.0f, 3.0f);\n',
     '    const float ui = std::clamp(std::min(io.DisplaySize.x, io.DisplaySize.y) * 0.03f / 13.0f, 1.0f, 3.0f);\n'),
    # Gamepads (1.0.7.1): a pad with a stick but no face buttons in what Android reports gets SDL's Android
    # layout, and every Android mapping takes the L2/R2 keys (buttons 15/16) as the triggers too
    # (controller_mapping_wizard.cpp; SDLControllerManager.java gives every pad 20+ buttons).
    ('src/controller_mapping_wizard.cpp',
     '\n// Generic Android HID pads (cheap PS-style "Twin USB Gamepad" and the like) report KEYCODE_BUTTON_1..16,\n',
     '\n#if defined(SDL_PLATFORM_ANDROID)\n// The L2/R2 key codes are SDL\'s Android joystick buttons 15 and 16, which its own mapping leaves out: it\n// takes the triggers from axes only, so on a pad whose L2/R2 are plain buttons they did nothing in the game\n// though Gamepad Buttons offered them. A second binding beside an axis is fine (SDL reads the trigger from\n// whichever is non-zero); a mapping that already uses the button keeps it.\nstd::string WithDigitalTriggers(std::string mapping) {\n    const auto uses = [&mapping](const std::string& input) {\n        for (size_t at = mapping.find(input); at != std::string::npos; at = mapping.find(input, at + 1)) {\n            const size_t end = at + input.size();\n            if (at > 0 && mapping[at - 1] == \':\' && (end == mapping.size() || mapping[end] == \',\')) {\n                return true;\n            }\n        }\n        return false;\n    };\n    if (!mapping.empty() && mapping.back() != \',\') {\n        mapping += \',\';\n    }\n    if (!uses("b15")) mapping += "lefttrigger:b15,";\n    if (!uses("b16")) mapping += "righttrigger:b16,";\n    return mapping;\n}\n\nvoid AddDigitalTriggers(SDL_JoystickID id, const std::string& name) {\n    char* current = SDL_GetGamepadMappingForID(id);\n    if (current == nullptr) {\n        return;\n    }\n    const std::string text = current;\n    SDL_free(current);\n    // "guid,name,bindings": put back with the joystick\'s own GUID and name (SDL\'s made-up one is named "*").\n    const size_t first = text.find(\',\');\n    const size_t second = first == std::string::npos ? std::string::npos : text.find(\',\', first + 1);\n    if (second == std::string::npos) {\n        return;\n    }\n    std::string bindings = text.substr(second + 1);\n    if (!bindings.empty() && bindings.back() != \',\') {\n        bindings += \',\';\n    }\n    const std::string updated = WithDigitalTriggers(bindings);\n    if (updated == bindings) {\n        return;\n    }\n    const std::string mapping = GuidString(id) + "," + name + "," + updated;\n    if (SDL_AddGamepadMapping(mapping.c_str()) < 0) {\n        RT_LOG(RT_TAG_CONFIG) << "L2/R2 buttons as triggers: mapping rejected (" << SDL_GetError() << "): "\n                              << mapping << std::endl;\n        return;\n    }\n    RT_LOG(RT_TAG_CONFIG) << "L2/R2 buttons as triggers: \'" << name << "\': " << mapping << std::endl;\n}\n#endif\n\n// Generic Android HID pads (cheap PS-style "Twin USB Gamepad" and the like) report KEYCODE_BUTTON_1..16,\n'),
    ('src/controller_mapping_wizard.cpp',
     "// The player's own Gamepad Buttons map still overrides every button.\nvoid AutoMapGenericAndroidPad(SDL_JoystickID id) {\n",
     "// The player's own Gamepad Buttons map still overrides every button.\n//\n// A pad with Android's own gamepad key codes can miss its face buttons in what the system reports\n// (hasKeys): gamecontrollerdb.txt carries Xbox and PS4 pads that way, and SDL makes up no mapping for one\n// that is not listed. Gamepad Buttons still took its presses, but the game never opened it. One with a\n// stick gets SDL's usual Android layout with every button (SDLControllerManager.getButtonMask gives every\n// pad 20 buttons or more); anything stick-less without those buttons (a remote, a keyboard) is left alone.\n//\n// Pads SDL does map get the L2/R2 keys as their triggers as well (WithDigitalTriggers).\nvoid AutoMapGenericAndroidPad(SDL_JoystickID id) {\n"),
    ('src/controller_mapping_wizard.cpp',
     '#if defined(SDL_PLATFORM_ANDROID)\n    if (SDL_IsGamepad(id)) {\n',
     '#if defined(SDL_PLATFORM_ANDROID)\n    const char* rawName = SDL_GetJoystickNameForID(id);\n    std::string name = rawName != nullptr ? rawName : "Generic USB Gamepad";\n    std::replace(name.begin(), name.end(), \',\', \' \');\n    if (SDL_IsGamepad(id)) {\n'),
    ('src/controller_mapping_wizard.cpp',
     '    if (SDL_IsGamepad(id)) {\n        return;\n',
     '    if (SDL_IsGamepad(id)) {\n        AddDigitalTriggers(id, name);\n        return;\n'),
    ('src/controller_mapping_wizard.cpp',
     '    SDL_CloseJoystick(joystick);\n    if (buttons <= 23) {\n',
     '    SDL_CloseJoystick(joystick);\n    std::string mapping = GuidString(id) + "," + name + ",";\n    if (buttons <= 23) {\n'),
    ('src/controller_mapping_wizard.cpp',
     '    if (buttons <= 23) {\n        return; // no generic BUTTON_1..4 range: not this kind of pad\n    }\n',
     '    if (buttons <= 23) {\n        // No generic BUTTON_1..4 range: the Android layout, as SDL\'s own mapping numbers the key codes.\n        if (axes < 2) {\n            return;\n        }\n        mapping += "a:b0,b:b1,x:b2,y:b3,back:b4,start:b6,leftstick:b7,rightstick:b8,leftshoulder:b9,"\n                   "rightshoulder:b10,dpup:b11,dpdown:b12,dpleft:b13,dpright:b14,leftx:a0,lefty:a1,";\n        if (axes >= 4) mapping += "rightx:a2,righty:a3,";\n        if (axes >= 6) mapping += "lefttrigger:a4,righttrigger:a5,";\n        mapping = WithDigitalTriggers(mapping);\n        if (SDL_AddGamepadMapping(mapping.c_str()) < 0) {\n            RT_LOG(RT_TAG_CONFIG) << "pad without face buttons: mapping rejected (" << SDL_GetError()\n                                  << "): " << mapping << std::endl;\n            return;\n        }\n        RT_LOG(RT_TAG_CONFIG) << "pad without face buttons: \'" << name << "\' (" << buttons << " buttons, "\n                              << axes << " axes) mapped in the Android layout: " << mapping << std::endl;\n        return;\n    }\n'),
    ('src/controller_mapping_wizard.cpp',
     '    }\n    const char* rawName = SDL_GetJoystickNameForID(id);\n    std::string name = rawName != nullptr ? rawName : "Generic USB Gamepad";\n    std::replace(name.begin(), name.end(), \',\', \' \');\n    std::string mapping = GuidString(id) + "," + name + ",";\n    static constexpr std::array<std::pair<const char*, int>, 12> kButtons = {{\n',
     '    }\n    static constexpr std::array<std::pair<const char*, int>, 12> kButtons = {{\n'),
    # The stall watchdog for the whole run, not only the first 20 s (an A54 froze in a battle with nothing
    # in the log to say where): guest threads, the game thread's native stack, every host thread's state.
    ('src/hle/vi.cpp',
     '#include <iostream>\n#include <mutex>\n',
     '#include <iostream>\n#include <map>\n#include <mutex>\n'),
    ('src/hle/vi.cpp',
     '}\n#else\n',
     '}\n// Every host thread of the process: its name, state (R running, S sleeping, D in the kernel) and the CPU\n// it used over one second, so a stall shows which thread spins and which waits.\nstatic void LogHostThreads() {\n    struct Sample {\n        std::string name;\n        char state = \'?\';\n        unsigned long long ticks = 0;\n    };\n    const auto read = [] {\n        std::map<int, Sample> threads;\n        std::error_code ec;\n        for (const auto& entry : std::filesystem::directory_iterator("/proc/self/task", ec)) {\n            const std::string dir = entry.path().string();\n            Sample s;\n            std::ifstream comm(dir + "/comm");\n            std::getline(comm, s.name);\n            std::ifstream statFile(dir + "/stat");\n            std::string stat;\n            std::getline(statFile, stat);\n            // "tid (name) S ppid ... utime stime": fields after the name\'s closing parenthesis.\n            const size_t close = stat.rfind(\')\');\n            if (close == std::string::npos) continue;\n            std::istringstream rest(stat.substr(close + 2));\n            std::string field;\n            rest >> s.state;\n            for (int i = 0; i < 10 && rest >> field; ++i) {\n            }\n            unsigned long long utime = 0, stime = 0;\n            rest >> utime >> stime;\n            s.ticks = utime + stime;\n            threads[std::atoi(entry.path().filename().string().c_str())] = s;\n        }\n        return threads;\n    };\n    const auto before = read();\n    std::this_thread::sleep_for(std::chrono::seconds(1));\n    const auto after = read();\n    std::ostringstream os;\n    os << "[watchdog] host threads (state, cpu ticks in 1 s):";\n    for (const auto& [tid, s] : after) {\n        const auto it = before.find(tid);\n        const unsigned long long used = it != before.end() && s.ticks >= it->second.ticks ? s.ticks - it->second.ticks : 0;\n        os << \' \' << tid << \':\' << s.name << \':\' << s.state << \':\' << used;\n    }\n    RT_LOG(RT_TAG_VI) << os.str() << std::endl;\n}\n#else\n'),
    ('src/hle/vi.cpp',
     'static void SampleGuestThread(int) {}\n#endif\n',
     'static void SampleGuestThread(int) {}\nstatic void LogHostThreads() {}\n#endif\n'),
    ('src/hle/vi.cpp',
     '                    std::this_thread::sleep_for(std::chrono::milliseconds(37));\n                }\n            }\n        }).detach();\n',
     '                    std::this_thread::sleep_for(std::chrono::milliseconds(37));\n                }\n            }\n            // Utage: later in the run as well. An OPPO A54 froze in a battle (1.0.7.1-pvr1): no frame for\n            // good while the game thread still polled VI (a pause still came through) and\n            // sSound::StreamThread went unserviced, with nothing in the log to say where it stood. 10 s\n            // without a presented frame while running gives the guest threads, the game thread\'s native\n            // stack and every host thread\'s state, twice a run at most.\n            uint32_t lastFrames = s_presentedXfbFrames.load(std::memory_order_relaxed);\n            uint64_t lastPaused = HostSuspend::PausedNanoseconds();\n            auto lastChange = std::chrono::steady_clock::now();\n            for (int dumps = 0; dumps < 2;) {\n                std::this_thread::sleep_for(std::chrono::seconds(2));\n                const uint32_t frames = s_presentedXfbFrames.load(std::memory_order_relaxed);\n                const uint64_t paused = HostSuspend::PausedNanoseconds();\n                const auto now = std::chrono::steady_clock::now();\n                if (frames != lastFrames || paused != lastPaused || HostSuspend::Paused() ||\n                    settings_overlay::BootShaderProgressVisible()) {\n                    lastFrames = frames;\n                    lastPaused = paused;\n                    lastChange = now;\n                    continue;\n                }\n                if (now - lastChange < std::chrono::seconds(10)) {\n                    continue;\n                }\n                ++dumps;\n                lastChange = now;\n                RT_LOGF(RT_TAG_VI,\n                        "[watchdog] no frame for 10 s while running (%u presented, retraces %u, disc reads %u); "\n                        "guest threads:\\n",\n                        frames, g_vi.retraceCount, DvdReadCount());\n                std::ostringstream dump;\n                Fiber::GuestFiberManager::DumpGuestThreads(dump);\n                RT_LOG(RT_TAG_VI) << dump.str() << std::endl;\n                for (int round = 0; round < 6; ++round) {\n                    SampleGuestThread(round);\n                    std::this_thread::sleep_for(std::chrono::milliseconds(37));\n                }\n                LogHostThreads();\n            }\n        }).detach();\n'),
    # PowerVR: dynamic resolution no higher than 80% (an A54 ran out of GPU memory after holding 90%).
    ('src/display_settings.cpp',
     '#include "host_suspend.h"\n\n',
     '#include "host_suspend.h"\n#include "graphics_info.h"\n\n'),
    ('src/display_settings.cpp',
     '\n#include <cmath>\n',
     '\n#include <cctype>\n#include <cmath>\n'),
    ('src/display_settings.cpp',
     'constexpr double kDynHotBusyMs = 8.0;\nstd::atomic<bool> g_dynEnabled{false};\n',
     'constexpr double kDynHotBusyMs = 8.0;\n// PowerVR: an OPPO A54 (GE8320) ran out of GPU memory in a battle (vkQueueSubmit2:\n// VK_ERROR_OUT_OF_DEVICE_MEMORY) after dynamic resolution held 90%, and froze another time 10 s after a\n// step to 100%; every run that stayed at 80% or below was clean, and the game\'s own GPU memory stayed\n// flat (no leak). Dynamic resolution goes no higher than 80% there; a fixed resolution is left alone.\nint DynTopStep() {\n    std::string name = GraphicsInfo::Name();\n    std::transform(name.begin(), name.end(), name.begin(), [](unsigned char c) { return std::tolower(c); });\n    return name.find("powervr") != std::string::npos ? 2 : 0;\n}\nstd::atomic<bool> g_dynEnabled{false};\n'),
    ('src/display_settings.cpp',
     '        if (g_dynStep == 0) g_dynEmergency = false;\n        return true;\n',
     '        if (g_dynStep == 0) g_dynEmergency = false;\n        return true;\n    }\n    if (dynamic && g_dynStep < DynTopStep()) {\n        RT_LOGF(RT_TAG_VI, "dynamic resolution: %.0f%% -> %.0f%% (the most on PowerVR)\\n",\n                kDynSteps[g_dynStep] * 100.0f, kDynSteps[DynTopStep()] * 100.0f);\n        g_dynStep = DynTopStep();\n        g_dynCalm = 0;\n        g_dynSinceChange = 0;\n        g_dynSkipWindow = true;\n        return true;\n'),
    ('src/display_settings.cpp',
     "        step -= 1;  // hot only: below the heat's step from an earlier dynamic run, back up to it\n    } else if (step > 0) {\n        // Predicted worker time one step up. Measured on Mali (G81, ~9,000 draws) the worker grows about\n",
     "        step -= 1;  // hot only: below the heat's step from an earlier dynamic run, back up to it\n    } else if (step > DynTopStep()) {\n        // Predicted worker time one step up. Measured on Mali (G81, ~9,000 draws) the worker grows about\n"),
    # FPS Limit (1.0.8): the 30 FPS Lock's max fps at 50/45/40/30/20/15 (frameskip 10-59 = the limit),
    # thermal keeps a lower limit, dynamic resolution's budget from the limit (the file's header is u_clean's).
    ('src/hle/basara_frameskip.cpp',
     '#include <cmath>\n#include <string>\n',
     '#include <cmath>\n#include <cstdio>\n#include <string>\n'),
    ('src/hle/basara_frameskip.cpp',
     '\nconst char* ModeName(int value) { return value == 0 ? "off" : value == 1 ? "auto" : "30 fps lock"; }\n\n',
     '\nconst char* ModeName(int value) {\n    static thread_local char s_name[24];\n    if (value >= 10) {\n        std::snprintf(s_name, sizeof(s_name), "fps limit %d", value);\n        return s_name;\n    }\n    return value == 0 ? "off" : value == 1 ? "auto" : "30 fps lock";\n}\n\n// The frames-a-second limit a mode sets: 30 for the 30 FPS Lock (2), the value itself for an FPS Limit\n// (10-59), none (0) for off and auto.\nint CapOf(int mode) { return mode == 2 ? 30 : mode >= 10 && mode < 60 ? mode : 0; }\n\n// A mode from the config, the app or BASARA_FRAMESKIP: 0, 1, 2 or a limit of 10-59 (30 is the lock, 2).\nint ValidMode(int value) {\n    if (value >= 10 && value < 60) return value == 30 ? 2 : value;\n    return std::clamp(value, 0, 2);\n}\n\n'),
    ('src/hle/basara_frameskip.cpp',
     '    }\n    value = std::clamp(value, 0, 2);\n    int expected = -1;\n',
     '    }\n    value = ValidMode(value);\n    int expected = -1;\n'),
    ('src/hle/basara_frameskip.cpp',
     'void BasaraFrameskip_SetMode(int mode) {\n    mode = std::clamp(mode, 0, 2);\n    if (g_mode.load(std::memory_order_relaxed) < 0) {\n',
     'void BasaraFrameskip_SetMode(int mode) {\n    mode = ValidMode(mode);\n    if (g_mode.load(std::memory_order_relaxed) < 0) {\n'),
    ('src/hle/basara_frameskip.cpp',
     '    Memory::Write8(main + 0x81u, 1);\n    WriteF32(main + 0x88u, CutsceneSmooth(mode) ? 59.94f : mode == 2 && !cutscene ? std::min(fps, 30.0f) : fps);\n    WriteF32(main + 0x70u, cutscene ? 16.0f : std::min((mode != 0 ? 4.0f : 2.0f) * speed, 6.0f));  // mDeltaTimeLimite\n',
     '    Memory::Write8(main + 0x81u, 1);\n    // mMaxFps: sMain waits out 1/mMaxFps by the clock (0x80716F24), so any limit paces evenly, 45 as well as 30.\n    const float cap = static_cast<float>(CapOf(mode));\n    WriteF32(main + 0x88u, CutsceneSmooth(mode) ? 59.94f : cap > 0.0f && !cutscene ? std::min(fps, cap) : fps);\n    WriteF32(main + 0x70u, cutscene ? 16.0f : std::min((mode != 0 ? 4.0f : 2.0f) * speed, 6.0f));  // mDeltaTimeLimite\n'),
    ('src/hle/basara_frameskip.cpp',
     '// The game keeps full speed (2 steps a frame), the CPU and GPU do half the frames.\nint UtageThermalMode(int mode) {\n',
     "// The game keeps full speed (2 steps a frame), the CPU and GPU do half the frames.\n// Warm: the 30 FPS Lock, or the player's own limit when it is lower (20, 15).\nint ThermalMode(int mode) {\n    const int cap = CapOf(mode);\n    return cap > 0 && cap < 30 ? mode : 2;\n}\n\nint UtageThermalMode(int mode) {\n"),
    ('src/hle/basara_frameskip.cpp',
     '    }\n    return g_utageThermalLock ? 2 : mode;\n}\n',
     '    }\n    return g_utageThermalLock ? ThermalMode(mode) : mode;\n}\n'),
    ('src/hle/basara_frameskip.cpp',
     'int BasaraFrameskip_Mode() {\n    return g_utageThermalLock ? 2 : Mode();\n}\n',
     'int BasaraFrameskip_Mode() {\n    return g_utageThermalLock ? ThermalMode(Mode()) : Mode();\n}\n'),
    ('src/display_settings.cpp',
     '    // frameskip N draws one frame in N+1: a picture has N+1 times that.\n    const double budget = (BasaraFrameskip_Mode() == 2 ? 2.0 : 1.0) * (1 + BasaraRenderSkip_Effective());\n    const double targetFps = 60.0 / budget;\n',
     '    // frameskip N draws one frame in N+1: a picture has N+1 times that.\n    // An FPS Limit (BasaraFrameskip_Mode 2 = 30, 10-59 = that limit) gives each picture 60/limit retraces.\n    const int fsMode = BasaraFrameskip_Mode();\n    const int fpsCap = fsMode == 2 ? 30 : fsMode >= 10 && fsMode < 60 ? fsMode : 60;\n    const double budget = (60.0 / fpsCap) * (1 + BasaraRenderSkip_Effective());\n    const double targetFps = 60.0 / budget;\n'),
    ('src/android/android_bridge.cpp',
     '// GameActivity.nativeApplyLiveSettings: settings the in-game menu changes while playing. Upscaler\n// 0 off, 1 FSR Light, 2 FSR Full, 3 SGSR; frameskip 0 off, 1 auto, 2 30 FPS lock.\nJNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeApplyLiveSettings(\n',
     '// GameActivity.nativeApplyLiveSettings: settings the in-game menu changes while playing. Upscaler\n// 0 off, 1 FSR Light, 2 FSR Full, 3 SGSR; frameskip 0 off, 1 auto, 2 30 FPS lock, 10-59 an FPS Limit.\nJNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeApplyLiveSettings(\n'),
    # Battle cutscene subtitles: the game's own demo captions (uIdCaption) without its language check, so a
    # translation patch's caption tracks show. Research: D:/basara_scratch/battle_subs/report.md.
    ('src/hle/basara_frameskip.cpp',
     'PPC_NATIVE_OVERRIDE_VOID(8071AFC4, UtageRenderEnd_HLE, (CpuContext* ctx), (ctx));\n',
     r'''PPC_NATIVE_OVERRIDE_VOID(8071AFC4, UtageRenderEnd_HLE, (CpuContext* ctx), (ctx));

// Demo captions (subtitles for the in-battle cutscenes). The 412 voiced demos (rom/demo/evm, evp, evs) each carry
// an IdCaption unit (uIdCaption, DTI 0x0E286DCF; mMsgId at +0x124, -1 = none, keyed on the demo's 30 fps SDL
// timeline) and the caption message set msg\caption\jpn\caption. Its move (0x802A39F8, vt+0x20) shows string mMsgId
// at the bottom centre through uIdBase::setMessage (0x80341380: x 320, y 418) and hides it once the key moves on,
// but only when the language (sId 0x808F3498 +0x20, read by 0x800EA490) is above 1: the PAL SB3's German, French,
// Spanish and Italian subtitles for its English voices. Utage is always Japanese (0), so no caption ever showed and
// every demo on the disc keeps mMsgId -1. This is the same function without that check: a translation patch's
// caption tracks (mMsgId keys + the caption set) show, and the plain disc still shows nothing. Dolphin and a real Wii
// get the same from the patch's Riivolution memory patch (0x802A3A18: 408100C0 -> 60000000).
// BASARA_CAPTIONS=0 keeps the game's check (no captions).
// The caption's line on the 448-line screen (the game: 418). BASARA_CAPTION_Y moves it, for testing bigger text.
static uint32_t CaptionY() {
    static const uint32_t s_y = [] {
        const char* env = std::getenv("BASARA_CAPTION_Y");
        const int y = env != nullptr ? std::atoi(env) : 0;
        return y > 0 && y < 448 ? static_cast<uint32_t>(y) : 0x1A2u;
    }();
    return s_y;
}

extern "C" void UtageCaptionMove_HLE(CpuContext* ctx) {
    static const bool s_gameCheck = [] {
        const char* env = std::getenv("BASARA_CAPTIONS");
        return env != nullptr && *env == '0';
    }();
    const uint32_t self = static_cast<uint32_t>(ctx->gpr[3]);
    if (s_gameCheck) {
        const uint32_t id = Memory::Read32(0x808F3498u);
        if (id == 0 || Memory::Read32(id + 0x20u) <= 1u) return;  // as the game: nothing at all this frame
    }
    const uint32_t sp = static_cast<uint32_t>(ctx->gpr[1]);
    const uint32_t lr = ctx->lr;
    const uint32_t frame = sp - 0x20u;  // a guest frame: setMessage reads its 9th and 10th arguments at +8 and +0xC
    ctx->gpr[1] = frame;
    Memory::Write32(frame, sp);
    auto setMessage = [&](int32_t msg, uint32_t x, uint32_t y, uint32_t a, uint32_t b, uint32_t c, uint32_t d) {
        Memory::Write32(frame + 8u, 0);
        Memory::Write32(frame + 0xCu, 0);
        ctx->gpr[3] = self;
        ctx->gpr[4] = static_cast<uint32_t>(msg);
        ctx->gpr[5] = x;
        ctx->gpr[6] = y;
        ctx->gpr[7] = a;
        ctx->gpr[8] = b;
        ctx->gpr[9] = c;
        ctx->gpr[10] = d;
        InvokeIndirectCpu(0x80341380u, ctx);
    };
    const uint32_t flags = Memory::Read32(self + 0x18u);
    const uint32_t state = (flags >> 8) & 0xFFu;
    if (state == 0) {
        const int32_t msg = static_cast<int32_t>(Memory::Read32(self + 0x124u));  // mMsgId
        if (msg > -1) {
            Memory::Write32(self + 0x128u, static_cast<uint32_t>(msg));  // the one shown
            Memory::Write32(self + 0x18u, (flags & ~0xFF00u) | 0x100u);
            setMessage(msg, 0x140u, CaptionY(), 0x25u, 0x78u, 1u, 4u);
            RT_LOGF(RT_TAG_VI, "caption: %d shown\n", msg);  // one line a cue: which subtitles a log saw
        }
    } else if (state == 1 && Memory::Read32(self + 0x128u) != Memory::Read32(self + 0x124u)) {
        setMessage(-1, 0u, 0u, 0x64u, 0x5Au, 0u, 1u);  // hide; the next frame shows the new key, if any
        Memory::Write32(self + 0x18u, Memory::Read32(self + 0x18u) & 0xFFFF00FFu);
    }
    ctx->gpr[3] = self;
    InvokeIndirectCpu(0x80340CDCu, ctx);  // uIdBase::move
    ctx->gpr[1] = sp;
    ctx->lr = lr;
}
PPC_NATIVE_OVERRIDE_VOID(802A39F8, UtageCaptionMove_HLE, (CpuContext* ctx), (ctx));
'''),
    # --- Save states (test build, feature/savestate; design: D:/basara_scratch/savestate_research_v2.md) ---
    # A state is saved and loaded only at the frame head (sMain's update calling the fps apply 0x800EA558
    # from 0x800CC6D4), where every other guest thread is parked in a known HLE wait; savestate.cpp does the
    # work. A load installs the saved register files into the current process's parked threads, so a
    # register guard made before the load must not put the old session's r14-r31/f14-f31 back: the epoch.
    ('include/abi_bridge.h',
     'class PpcNonvolatileFprGuard {\npublic:\n    explicit PpcNonvolatileFprGuard(CpuContext* cpu, uint32_t mask = kPpcAllNonvolatileFprMask) noexcept\n        : cpu_(cpu), mask_(mask & kPpcAllNonvolatileFprMask) {\n        if (!cpu_ || mask_ == 0) {\n            return;\n        }\n',
     r'''// Save states (savestate.cpp): a state load bumps this; a register guard made before the load must not put
// the old session's r14-r31/f14-f31 back over the loaded ones. Every guest fiber runs on the one game thread,
// which is also the thread that loads, so a plain variable; read only by guards that save something.
#if defined(__ELF__)
__attribute__((visibility("hidden")))
#endif
inline uint32_t g_saveStateLoadEpoch = 0;

class PpcNonvolatileFprGuard {
public:
    explicit PpcNonvolatileFprGuard(CpuContext* cpu, uint32_t mask = kPpcAllNonvolatileFprMask) noexcept
        : cpu_(cpu), mask_(mask & kPpcAllNonvolatileFprMask) {
        if (!cpu_ || mask_ == 0) {
            return;
        }
        epoch_ = g_saveStateLoadEpoch;
'''),
    ('include/abi_bridge.h',
     '    ~PpcNonvolatileFprGuard() noexcept {\n        if (!cpu_ || mask_ == 0) {\n            return;\n        }\n',
     '    ~PpcNonvolatileFprGuard() noexcept {\n        if (!cpu_ || mask_ == 0 || epoch_ != g_saveStateLoadEpoch) {\n            return;\n        }\n'),
    ('include/abi_bridge.h',
     '    CpuContext* cpu_ = nullptr;\n    uint32_t mask_ = 0;\n    // Contiguous-run description of mask_.',
     '    CpuContext* cpu_ = nullptr;\n    uint32_t mask_ = 0;\n    uint32_t epoch_ = 0;  // g_saveStateLoadEpoch when the registers were saved\n    // Contiguous-run description of mask_.'),
    ('include/abi_bridge.h',
     '        : cpu_(enabled ? cpu : nullptr) {\n        if (!cpu_) {\n            return;\n        }\n        for (size_t i = 0; i < saved_.size(); ++i) {\n            saved_[i] = cpu_->gpr[14 + i];\n        }\n    }\n\n    ~PpcNonvolatileGprGuard() noexcept {\n        if (!cpu_) {\n            return;\n        }\n',
     '        : cpu_(enabled ? cpu : nullptr) {\n        if (!cpu_) {\n            return;\n        }\n        epoch_ = g_saveStateLoadEpoch;\n        for (size_t i = 0; i < saved_.size(); ++i) {\n            saved_[i] = cpu_->gpr[14 + i];\n        }\n    }\n\n    ~PpcNonvolatileGprGuard() noexcept {\n        if (!cpu_ || epoch_ != g_saveStateLoadEpoch) {\n            return;\n        }\n'),
    ('include/abi_bridge.h',
     'private:\n    CpuContext* cpu_ = nullptr;\n    // Left uninitialized: enabled writes all 18 slots',
     'private:\n    CpuContext* cpu_ = nullptr;\n    uint32_t epoch_ = 0;  // g_saveStateLoadEpoch when the registers were saved\n    // Left uninitialized: enabled writes all 18 slots'),
    # Save states: every fiber visited with the table lock held (the parked threads' register files).
    ('include/fiber_manager.h',
     '    static bool IsTerminated(uint32_t guestThreadAddr);\n',
     '    static bool IsTerminated(uint32_t guestThreadAddr);\n'
     '    // Save states (savestate.cpp): visit every fiber with the table lock held.\n'
     '    static void ForEachFiberForSaveState(void (*fn)(void* user, uint32_t thread, GuestFiber& fiber), void* user);\n'),
    ('src/fiber_manager.cpp',
     'bool GuestFiberManager::IsTerminated(uint32_t guestThreadAddr) {\n',
     'void GuestFiberManager::ForEachFiberForSaveState(void (*fn)(void*, uint32_t, GuestFiber&), void* user) {\n'
     '    std::lock_guard<std::mutex> lock(s_mutex);\n'
     '    for (auto& [thread, fiber] : s_fibers) fn(user, thread, fiber);\n'
     '}\n\n'
     'bool GuestFiberManager::IsTerminated(uint32_t guestThreadAddr) {\n'),
    # Save states: a fiber that resumes without the OS showing its thread running put back the registers it
    # had when it switched away (callerContext); after a state load those are the old session's, so it takes
    # the fiber record, which the load filled.
    ('src/fiber_manager.cpp',
     '    const bool haveCallerContext = (cpu != nullptr);\n',
     '    const bool haveCallerContext = (cpu != nullptr);\n    const uint32_t loadEpochAtSwitch = g_saveStateLoadEpoch;  // save states\n'),
    ('src/fiber_manager.cpp',
     '        } else {\n            if (cpu && haveCallerContext) {\n                *cpu = callerContext;\n                MkwApplyHostNiMode(cpu->fpscr);\n            }\n            s_currentGuestThread = 0;\n        }',
     '        } else {\n'
     '            if (cpu && haveCallerContext && loadEpochAtSwitch != g_saveStateLoadEpoch && previousThread != 0) {\n'
     '                // A save state was loaded while this fiber was away: callerContext is the old session\'s.\n'
     '                const auto loaded = s_fibers.find(previousThread);\n'
     '                *cpu = loaded != s_fibers.end() ? loaded->second.cpuContext : callerContext;\n'
     '                MkwApplyHostNiMode(cpu->fpscr);\n'
     '            } else if (cpu && haveCallerContext) {\n'
     '                *cpu = callerContext;\n'
     '                MkwApplyHostNiMode(cpu->fpscr);\n'
     '            }\n'
     '            s_currentGuestThread = 0;\n'
     '        }'),
    # Save states: the time base goes on from a loaded state's value (guest alarms hold absolute time-base
    # fire times), through an offset added to the host clock.
    ('src/ppc_helpers.cpp',
     '    return TimeBaseContract::NanosecondsToTicks(static_cast<uint64_t>(nanoseconds) - HostSuspend::PausedNanoseconds());\n}\n',
     '    return TimeBaseContract::NanosecondsToTicks(static_cast<uint64_t>(nanoseconds) - HostSuspend::PausedNanoseconds()) +\n'
     '           static_cast<uint64_t>(g_timeBaseOffsetTicks.load(std::memory_order_relaxed));  // save states\n}\n'
     '} // namespace\n\n'
     '// Save states (savestate.cpp): the time base now, and a load setting it to the saved value.\n'
     'uint64_t SaveStateTimeBase() { return GetTimeBase(); }\n'
     'void SaveStateSetTimeBase(uint64_t value) {\n'
     '    const uint64_t now = GetTimeBase();\n'
     '    g_timeBaseOffsetTicks.fetch_add(static_cast<int64_t>(value - now), std::memory_order_relaxed);\n'
     '}\n\n'
     'namespace {\n'),
    ('src/ppc_helpers.cpp',
     'const auto g_timeBaseStart = std::chrono::steady_clock::now();\n',
     'const auto g_timeBaseStart = std::chrono::steady_clock::now();\n'
     '// Save states: added to the time base so a loaded state\'s time goes on from where it was saved.\n'
     'std::atomic<int64_t> g_timeBaseOffsetTicks{0};\n'),
    # Save states: where each guest thread parks (kind, return address, guest SP, queue, r4, interrupt level),
    # so a save knows the threads' wait sites and a load can match them.
    ('src/hle/os/os_sleep.cpp',
     'extern "C" void OS__SleepTicks_HLE_801aaca8(CpuContext* ctx)\n{\n',
     'void SaveStateNoteWait(uint32_t thread, uint32_t kind, uint32_t arg, uint32_t lr, uint32_t sp, uint32_t r4,\n'
     '                       int32_t irq);  // savestate.cpp\n'
     'extern "C" void OS__SleepTicks_HLE_801aaca8(CpuContext* ctx)\n{\n'),
    ('src/hle/os/os_sleep.cpp',
     '        ScheduleSleepTimer(currentThread, ticks);\n        MarkParkOutstanding(currentThread);\n',
     '        SaveStateNoteWait(currentThread, 2, static_cast<uint32_t>(ticks), cpu->lr, cpu->gpr[1], cpu->gpr[4], irqState);\n'
     '        ScheduleSleepTimer(currentThread, ticks);\n        MarkParkOutstanding(currentThread);\n'),
    ('src/hle/os/os_sleep.cpp',
     '        // Mark thread as WAITING\n        ::Memory::Write16(currentThread + 0x2C8u, 4);\n',
     '        SaveStateNoteWait(currentThread, 1, queuePtr, cpu->lr, cpu->gpr[1], cpu->gpr[4], irqState);  // save states\n'
     '        // Mark thread as WAITING\n        ::Memory::Write16(currentThread + 0x2C8u, 4);\n'),
    # Save states: served at the frame head, before anything else the fps apply does.
    ('src/hle/basara_frameskip.cpp',
     'extern "C" void UtageFpsApply_HLE(CpuContext* ctx) {\n    UtageRefreshViews();\n',
     'void SaveState_FrameHead(CpuContext* ctx);  // savestate.cpp: a queued save or load, else nothing\n'
     'extern "C" void UtageFpsApply_HLE(CpuContext* ctx) {\n'
     '    if (ctx->lr == 0x800CC6D4u) SaveState_FrameHead(ctx);\n'
     '    UtageRefreshViews();\n'),
    ('src/hle/basara_frameskip.cpp',
     '        RT_LOGF(RT_TAG_VI, "camera: battle view widened, distance %.2f (aspect %.3f)\\n", k,\n                m[0] != 0.0f ? m[5] / m[0] : 0.0f);\n    }\n}\n',
     r'''        RT_LOGF(RT_TAG_VI, "camera: battle view widened, distance %.2f (aspect %.3f)\n", k,
                m[0] != 0.0f ? m[5] / m[0] : 0.0f);
    }
}

// Save states (savestate.cpp): the game state this file mirrors on the host, kept with a state (the fps
// the game asked for, its frame wait, the movie wait), and on a load the per-session caches of guest
// addresses (the camera the distance widened, the lock target, the views to rebuild) start over, so they
// never write through an address from another session. fps: 1 float; flags: 4 bytes.
void UtageSaveStateMirrors(bool restore, float* fps, uint8_t* flags) {
    if (!restore) {
        *fps = g_utageFps;
        flags[0] = g_utageFpsSeen ? 1 : 0;
        flags[1] = g_utageWait;
        flags[2] = g_utageWaitSeen ? 1 : 0;
        flags[3] = g_utageMovieWait ? 1 : 0;
        return;
    }
    g_utageFps = *fps;
    g_utageFpsSeen = flags[0] != 0;
    g_utageWait = flags[1];
    g_utageWaitSeen = flags[2] != 0;
    g_utageMovieWait = flags[3] != 0;
    g_utageMode = -1;  // the next frame head applies the fps and the wait to sMain again
    g_renderSceneChange = true;
    g_renderLeaveOut = false;
    g_fovCamera = 0;
    g_fovWritten = 0.0f;
    LockOff();
    g_utageViewCount = 0;
}
'''),
    # Save states: the VI state a state carries (retrace count, framebuffers, black, callbacks, sizes and
    # the pending values), as plain words; the retrace clock starts over from now.
    ('src/hle/vi.cpp',
     'static void SeedViStateForInit(CpuContext* ctx, const char* who)\n',
     r'''// Save states (savestate.cpp): kSaveStateViWords words in, or out with restore.
constexpr size_t kSaveStateViWords = 32;
bool VI_SaveStateWords(bool restore, uint32_t* w, size_t n) {
    if (n != kSaveStateViWords) return false;
    std::lock_guard<std::mutex> lock(g_viMutex);
    ViState& v = g_vi;
    uint32_t* const fields[] = {&v.tvFormat, &v.nextFrameBuffer, &v.currentFrameBuffer, &v.retraceCount,
                                &v.preRetraceCallback, &v.postRetraceCallback, &v.renderWidth, &v.renderHeight,
                                &v.viXOrigin, &v.viYOrigin, &v.xfbWidth, &v.xfbHeight, &v.readyXfb,
                                &v.pendingNextFrameBuffer, &v.pendingTvFormat, &v.pendingRenderWidth,
                                &v.pendingRenderHeight, &v.pendingViXOrigin, &v.pendingViYOrigin,
                                &v.pendingXfbWidth, &v.pendingXfbHeight};
    constexpr size_t kFields = sizeof(fields) / sizeof(fields[0]);
    static_assert(kFields + 8 <= kSaveStateViWords);
    bool* const bools[] = {&v.initialized, &v.black, &v.fieldOdd, &v.hasValidXfb, &v.pendingBlack, &v.flushArmed};
    if (!restore) {
        for (size_t i = 0; i < kSaveStateViWords; ++i) w[i] = 0;
        for (size_t i = 0; i < kFields; ++i) w[i] = *fields[i];
        for (size_t i = 0; i < 6; ++i) w[kFields + i] = *bools[i] ? 1u : 0u;
        w[kFields + 6] = static_cast<uint32_t>(v.retraceInterval.count());
        w[kFields + 7] = static_cast<uint32_t>(v.pendingRetraceInterval.count());
        return true;
    }
    for (size_t i = 0; i < kFields; ++i) *fields[i] = w[i];
    for (size_t i = 0; i < 6; ++i) *bools[i] = w[kFields + i] != 0;
    if (w[kFields + 6] != 0) v.retraceInterval = std::chrono::microseconds(w[kFields + 6]);
    if (w[kFields + 7] != 0) v.pendingRetraceInterval = std::chrono::microseconds(w[kFields + 7]);
    v.lastRetrace = Clock::now();
    return true;
}

static void SeedViStateForInit(CpuContext* ctx, const char* who)
'''),
    # Save states: the AX DSP mail protocol and the values the mix carries from one frame to the next.
    ('src/hle/audio/ax_mix.cpp',
     '    void SetMixWorkerEnabled(bool enabled) {\n        std::lock_guard<std::mutex> lock(m_mutex);\n        m_mixWorkerEnabled = enabled;\n    }\n',
     r'''    void SetMixWorkerEnabled(bool enabled) {
        std::lock_guard<std::mutex> lock(m_mutex);
        m_mixWorkerEnabled = enabled;
    }

    // Save states (savestate.cpp): the mail protocol and the carried mix values, with the worker idle.
    void SaveStateBytes(std::vector<uint8_t>& out) {
        JoinMix();
        std::lock_guard<std::mutex> lock(m_mutex);
        const auto put = [&out](const void* p, size_t n) {
            const auto* b = static_cast<const uint8_t*>(p);
            out.insert(out.end(), b, b + n);
        };
        const uint32_t words[] = {static_cast<uint32_t>(m_mailState), m_toDspBusy ? 1u : 0u, m_cmdListSize,
                                  m_lastCpuMail, m_compressorPos, m_deferredResumeCallbacks,
                                  static_cast<uint32_t>(m_cpuMails.size()), m_lastMainVolume};
        put(words, sizeof(words));
        put(m_cmdList.data(), sizeof(m_cmdList));
        for (uint32_t mail : m_cpuMails) put(&mail, 4);
        put(&m_limiterGain, sizeof(m_limiterGain));
        put(m_lastAuxVolumes.data(), sizeof(m_lastAuxVolumes));
    }

    bool LoadStateBytes(const uint8_t* p, size_t n) {
        JoinMix();
        std::lock_guard<std::mutex> lock(m_mutex);
        uint32_t words[8];
        const size_t fixed = sizeof(words) + sizeof(m_cmdList);
        if (n < fixed) return false;
        std::memcpy(words, p, sizeof(words));
        const size_t mails = words[6];
        if (n != fixed + mails * 4 + sizeof(m_limiterGain) + sizeof(m_lastAuxVolumes)) return false;
        m_mailState = static_cast<MailState>(words[0]);
        m_toDspBusy = words[1] != 0;
        m_cmdListSize = words[2];
        m_lastCpuMail = words[3];
        m_compressorPos = words[4];
        m_deferredResumeCallbacks = words[5];
        m_lastMainVolume = static_cast<uint16_t>(words[7]);
        std::memcpy(m_cmdList.data(), p + sizeof(words), sizeof(m_cmdList));
        const uint8_t* q = p + fixed;
        m_cpuMails.clear();
        for (size_t i = 0; i < mails; ++i, q += 4) {
            uint32_t mail;
            std::memcpy(&mail, q, 4);
            m_cpuMails.push_back(mail);
        }
        std::memcpy(&m_limiterGain, q, sizeof(m_limiterGain));
        std::memcpy(m_lastAuxVolumes.data(), q + sizeof(m_limiterGain), sizeof(m_lastAuxVolumes));
        return true;
    }
'''),
    ('src/hle/audio/ax_mix.cpp',
     'void Init() {\n    InitAram();\n    Instance().Initialize();\n}\n',
     'void Init() {\n    InitAram();\n    Instance().Initialize();\n}\n\n'
     '// Save states (savestate.cpp).\n'
     'void SaveStateBytes(std::vector<uint8_t>& out) { Instance().SaveStateBytes(out); }\n'
     'bool LoadStateBytes(const uint8_t* p, size_t n) { return Instance().LoadStateBytes(p, n); }\n'),
    # Save states: the AI DMA registers (not in guest RAM); the elapsed-time accumulator starts over.
    ('src/hle/audio/audio.cpp',
     '\nnamespace {\n\n// Wall-clock delta since the previous poll, from whichever pump ran it.',
     r'''
// Save states (savestate.cpp): 8 words in, or out with restore.
bool Audio_SaveStateWords(bool restore, uint32_t* w, size_t n) {
    if (n != 8) return false;
    std::lock_guard<std::mutex> lock(g_ai.mutex);
    if (!restore) {
        w[0] = g_ai.startAddr;
        w[1] = g_ai.registerStartAddr;
        w[2] = g_ai.length;
        w[3] = g_ai.callback;
        w[4] = g_ai.enabled ? 1u : 0u;
        w[5] = g_ai.sampleRate;
        w[6] = g_ai.bytesLeft;
        w[7] = 0;
        return true;
    }
    g_ai.startAddr = w[0];
    g_ai.registerStartAddr = w[1];
    g_ai.length = w[2];
    g_ai.callback = w[3];
    g_ai.enabled = w[4] != 0;
    if (w[5] != 0) g_ai.sampleRate = w[5];
    g_ai.bytesLeft = w[6];
    g_ai.accumulatorSeconds = 0.0;
    return true;
}

namespace {

// Wall-clock delta since the previous poll, from whichever pump ran it.'''),
    # Save states: the z scale the projection HLE keeps, saved and put back with a state.
    ('src/hle/gx/gx_transform.cpp',
     'static float g_utageZOffset = 0.0f;\n',
     'static float g_utageZOffset = 0.0f;\n'
     '// Save states (savestate.cpp): set (0/1), multiplier, offset.\n'
     'void GxSaveStateZScale(bool restore, float* v) {\n'
     '    if (!restore) {\n'
     '        v[0] = g_utageZScaleSet ? 1.0f : 0.0f;\n'
     '        v[1] = g_utageZMul;\n'
     '        v[2] = g_utageZOffset;\n'
     '        return;\n'
     '    }\n'
     '    g_utageZScaleSet = v[0] != 0.0f;\n'
     '    g_utageZMul = v[1];\n'
     '    g_utageZOffset = v[2];\n'
     '}\n'),
    # Save states: after a load what the HLE last sent aurora and the display-list caches start over.
    ('src/hle/gx/gx_dl.cpp',
     'static void InvalidateAppliedAuroraState() {\n    s_appliedVtxDescValid = false;\n    s_appliedVtxAttrFmtValid = false;\n    s_appliedVtxStateMatchesHle = false;\n    for (auto& array : s_appliedArrays) {\n        array.valid = false;\n    }\n}\n',
     r'''static void InvalidateAppliedAuroraState() {
    s_appliedVtxDescValid = false;
    s_appliedVtxAttrFmtValid = false;
    s_appliedVtxStateMatchesHle = false;
    for (auto& array : s_appliedArrays) {
        array.valid = false;
    }
}

} // namespace

// Save states (savestate.cpp): after a load, what was last sent to aurora and the display-list scans start over.
void GxSaveStateResetCaches() {
    InvalidateAppliedAuroraState();
    auto& cache = DlScanCache();
    cache.records.clear();
    std::fill(cache.slots.begin(), cache.slots.end(), DlScanCacheState::Slot{});
    cache.storedCommandBytes = 0;
    std::fill(cache.registerOnly.begin(), cache.registerOnly.end(), DlRegisterOnlyEntry{});
    cache.registerOnlyCount = 0;
}

namespace {
'''),
    # save states: the state keeps the battle camera's own field of view (a load widened it twice at camera distance 1.50)
    ('src/hle/basara_frameskip.cpp',
     '        flags[3] = g_utageMovieWait ? 1 : 0;\n        return;\n',
     "        flags[3] = g_utageMovieWait ? 1 : 0;\n        // The state keeps the battle camera's own field of view, not the one the camera distance widened: a\n        // load starts the widening over from what it finds (g_fovCamera 0), and widened it a second time\n        // (an OPPO A54 at distance 1.50 came back farther than 2x until the ultimate's camera reset it). The\n        // RAM is captured after this; UtageLockOnUpdate, later in this frame head, widens it again.\n        if (g_fovCamera != 0 && g_fovWritten != g_fovBase && ReadF32(g_fovCamera + 0x2Cu) == g_fovWritten) {\n            uint32_t bits;\n            std::memcpy(&bits, &g_fovBase, sizeof(bits));\n            if (Memory::TryWrite32(g_fovCamera + 0x2Cu, bits)) g_fovWritten = g_fovBase;\n        }\n        return;\n"),
    # PowerVR: the boot builds its shaders on the Preparing shaders screen (crashes building behind battles)
    ('src/hle/gx/gx_copy.cpp',
     '        // done. BASARA_SHADER_HOLD=1 waits here as before.\n        if (const char* hold = std::getenv("BASARA_SHADER_HOLD"); hold == nullptr || hold[0] != \'1\') {\n            // The stamp names only a build that completed: a swipe out of Recents mid-build left\n',
     '        // done. BASARA_SHADER_HOLD=1 waits here as before.\n        // PowerVR waits here: its drivers\' shader compilers crashed building behind the game, in a\n        // battle (OPPO A16, ADVAN S50, a Xiaomi with a BXM-8-256; 1.0.7 to 1.0.7.3), and a build there\n        // is slow enough to stall one. On the Preparing shaders screen they build one at a time before\n        // the game goes on; a crash leaves the pipeline it was on to the skip list (the crash guard)\n        // and the next start goes on from where this one stopped. The user, 2026-12-03: "kembalikan\n        // layar compiler shader untuk powervr". BASARA_SHADER_HOLD=0 builds behind the game there too.\n        const char* hold = std::getenv("BASARA_SHADER_HOLD");\n        const bool holdHere = hold != nullptr && hold[0] != \'\\0\' ? hold[0] == \'1\' : aurora_gpu_is_powervr();\n        if (!holdHere) {\n            // The stamp names only a build that completed: a swipe out of Recents mid-build left\n'),
    # 1.0.8 audio: a due block waits for a running AX mix up to 8 blocks behind (BASARA_AUDIO_OVERLAP_BLOCKS), the joins that waited
    # counted; the Nyquist detector on its own switch (BASARA_AUDIO_NOISE_DETECT); __AXOutNewFrame's phase stamps summed
    # in the ax frame line (BASARA_LOG_FPS).
    ('src/hle/audio/audio.cpp',
     'std::atomic<uint32_t> g_tickMixDeferrals{0};\n\n',
     'std::atomic<uint32_t> g_tickMixDeferrals{0};\n// Blocks that joined a mix still running (the guest waited for it), and the largest backlog seen.\nstd::atomic<uint32_t> g_tickForcedJoins{0};\nstd::atomic<uint32_t> g_tickMaxBacklogTenths{0};\n\n'),
    ('src/hle/audio/audio.cpp',
     "// Backlog (in blocks) below which a due block may wait for the mix worker instead of joining it.\n// 4 blocks = 12 ms, well inside the stretcher's 60 ms cushion.\nconstexpr double kMixOverlapMaxBacklogBlocks = 4.0;\n\n",
     '// Backlog (in blocks) below which a due block may wait for the mix worker instead of joining it.\n// 8 blocks = 24 ms, inside the stretcher\'s 40-60 ms cushion. At 4 (1.0.7) an OPPO A54 battle\n// still waited 1-3 ms a frame: a stretch of game code without a pump left 4-6 blocks due, and each\n// one after the first then joined the mix its predecessor had just started.\n// BASARA_AUDIO_OVERLAP_BLOCKS=1..16 sets it (4 is 1.0.7\'s).\ndouble MixOverlapMaxBacklogBlocks()\n{\n    static const double s_blocks = [] {\n        const char* v = std::getenv("BASARA_AUDIO_OVERLAP_BLOCKS");\n        const int n = v ? std::atoi(v) : 0;\n        return n >= 1 && n <= 16 ? static_cast<double>(n) : 8.0;\n    }();\n    return s_blocks;\n}\n\n'),
    ('src/hle/audio/audio.cpp',
     '    return g_tickMixDeferrals.exchange(0, std::memory_order_relaxed);\n}\n',
     '    return g_tickMixDeferrals.exchange(0, std::memory_order_relaxed);\n}\n\nvoid Audio_HLE_TakeForcedJoins(uint32_t* joins, double* maxBacklogBlocks)\n{\n    *joins = g_tickForcedJoins.exchange(0, std::memory_order_relaxed);\n    *maxBacklogBlocks = g_tickMaxBacklogTenths.exchange(0, std::memory_order_relaxed) / 10.0;\n}\n'),
    ('src/hle/audio/audio.cpp',
     '            std::lock_guard<std::mutex> lock(g_ai.mutex);\n            if (g_ai.accumulatorSeconds < blockDuration * kMixOverlapMaxBacklogBlocks) {\n                g_tickMixDeferrals.fetch_add(1, std::memory_order_relaxed);\n',
     '            std::lock_guard<std::mutex> lock(g_ai.mutex);\n            const double backlog = g_ai.accumulatorSeconds / blockDuration;\n            if (backlog < MixOverlapMaxBacklogBlocks()) {\n                g_tickMixDeferrals.fetch_add(1, std::memory_order_relaxed);\n'),
    ('src/hle/audio/audio.cpp',
     '                g_tickMixDeferrals.fetch_add(1, std::memory_order_relaxed);\n                break;\n            }\n        }\n',
     '                g_tickMixDeferrals.fetch_add(1, std::memory_order_relaxed);\n                break;\n            }\n            g_tickForcedJoins.fetch_add(1, std::memory_order_relaxed);\n            const uint32_t tenths = static_cast<uint32_t>(backlog * 10.0);\n            uint32_t seen = g_tickMaxBacklogTenths.load(std::memory_order_relaxed);\n            while (tenths > seen && !g_tickMaxBacklogTenths.compare_exchange_weak(seen, tenths, std::memory_order_relaxed)) {\n            }\n        }\n'),
    ('src/hle/audio/ax_mix.cpp',
     '        }\n        static const bool s_stats = std::getenv("BASARA_LOG_FPS") != nullptr;\n        if ((s_prefix && *s_prefix) || s_stats) {\n',
     '        }\n        // Its own switch: under BASARA_LOG_FPS alone it ran on every voice of every measured run.\n        static const bool s_stats = std::getenv("BASARA_AUDIO_NOISE_DETECT") != nullptr;\n        if ((s_prefix && *s_prefix) || s_stats) {\n'),
    ('src/hle/vi.cpp',
     'uint32_t Audio_HLE_TakeMixDeferrals();\nvoid Audio_HLE_TakeOutputStats(uint32_t* peak, uint32_t* clipped, double* diffRatio);\n',
     'uint32_t Audio_HLE_TakeMixDeferrals();\nvoid Audio_HLE_TakeForcedJoins(uint32_t* joins, double* maxBacklogBlocks);\nvoid BasaraAxProfile_TakeStats(double ms[4], uint32_t* frames, uint64_t* voices);  // basara_axprofile.cpp\nvoid Audio_HLE_TakeOutputStats(uint32_t* peak, uint32_t* clipped, double* diffRatio);\n'),
    ('src/hle/vi.cpp',
     '                Audio_HLE_TakeTickStats(&pushNanos, &callbackNanos, &blocks);\n                RT_LOGF(RT_TAG_VI, "audio blocks: %.1f a frame, speaker push %.2f ms, AI callback %.2f ms (%.3f ms each), %u mix overlaps\\n",\n                        blocks / n, pushNanos / 1e6 / n, callbackNanos / 1e6 / n,\n',
     '                Audio_HLE_TakeTickStats(&pushNanos, &callbackNanos, &blocks);\n                uint32_t forcedJoins = 0;\n                double maxBacklog = 0.0;\n                Audio_HLE_TakeForcedJoins(&forcedJoins, &maxBacklog);\n                RT_LOGF(RT_TAG_VI, "audio blocks: %.1f a frame, speaker push %.2f ms, AI callback %.2f ms (%.3f ms each), %u mix overlaps, "\n                        "%u joined a running mix (backlog up to %.1f blocks)\\n",\n                        blocks / n, pushNanos / 1e6 / n, callbackNanos / 1e6 / n,\n'),
    ('src/hle/vi.cpp',
     "                        blocks / n, pushNanos / 1e6 / n, callbackNanos / 1e6 / n,\n                        blocks ? callbackNanos / 1e6 / blocks : 0.0, Audio_HLE_TakeMixDeferrals());\n                // The same callback time a second: the game's AX callbacks (the AI DMA one and the DSP\n",
     "                        blocks / n, pushNanos / 1e6 / n, callbackNanos / 1e6 / n,\n                        blocks ? callbackNanos / 1e6 / blocks : 0.0, Audio_HLE_TakeMixDeferrals(), forcedJoins, maxBacklog);\n                // The same callback time a second: the game's AX callbacks (the AI DMA one and the DSP\n"),
    ('src/hle/vi.cpp',
     "                        callbackNanos / 1e6 / (window / 1000.0), blocks / (window / 1000.0));\n                // The speaker: audio pushed against the window's length (less means the game runs\n",
     '                        callbackNanos / 1e6 / (window / 1000.0), blocks / (window / 1000.0));\n                {\n                    double phase[4] = {};\n                    uint32_t axFrames = 0;\n                    uint64_t axVoices = 0;\n                    BasaraAxProfile_TakeStats(phase, &axFrames, &axVoices);\n                    RT_LOGF(RT_TAG_VI, "ax frame (ms a frame): pb sync + mails %.2f, aux %.2f, sound callback %.2f, "\n                            "next command list %.2f; %.1f AX frames, %.0f voices\\n",\n                            phase[0] / n, phase[1] / n, phase[2] / n, phase[3] / n, axFrames / n,\n                            axFrames ? static_cast<double>(axVoices) / axFrames : 0.0);\n                }\n                // The speaker: audio pushed against the window\'s length (less means the game runs\n'),
    ('src/hle/basara_axprofile.cpp',
     '\n#include <atomic>\n',
     '\n#include "timebase_contract.h"\n\n#include <atomic>\n'),
    ('src/hle/basara_axprofile.cpp',
     '#include <cstdint>\n#include <iostream>\n',
     '#include <cstdint>\n#include <cstdlib>\n#include <iostream>\n'),
    ('src/hle/basara_axprofile.cpp',
     '\n} // namespace\n',
     '\n// __AXOutNewFrame (0x8055B990) stamps its phases into its own static AXPROFILE at 0x80927D00 every\n// frame (OSGetTime at the start, around __AXProcessAux, around the user frame callback, at the end,\n// then the voice count at +0x30) and asks for the profile buffer here right after. BASARA_LOG_FPS\n// sums the phases (the "ax frame" line): PB sync and the DSP mails, aux (reverb), the game\'s sound\n// callback, and the next frame\'s command list.\nconstexpr uint32_t kAxFrameTimesAddr = 0x80927D00u;\nstd::atomic<uint64_t> g_axPhaseTicks[4]{};\nstd::atomic<uint32_t> g_axFrames{0};\nstd::atomic<uint64_t> g_axVoices{0};\n\nuint64_t ReadTime(uint32_t addr) {\n    return (static_cast<uint64_t>(Memory::Read32(addr)) << 32) | Memory::Read32(addr + 4u);\n}\n\nvoid NoteAxFrame() {\n    uint64_t t[6];\n    for (uint32_t i = 0; i < 6; ++i) t[i] = ReadTime(kAxFrameTimesAddr + 8u * i);\n    // start <= aux start <= aux end <= user start <= user end <= end, or a frame cut short.\n    for (int i = 1; i < 6; ++i) {\n        if (t[i] < t[i - 1] || t[i] - t[i - 1] > TimeBaseContract::kTicksPerSecond) return;\n    }\n    g_axPhaseTicks[0].fetch_add(t[1] - t[0], std::memory_order_relaxed);\n    g_axPhaseTicks[1].fetch_add(t[2] - t[1], std::memory_order_relaxed);\n    g_axPhaseTicks[2].fetch_add(t[4] - t[3], std::memory_order_relaxed);\n    g_axPhaseTicks[3].fetch_add(t[5] - t[4], std::memory_order_relaxed);\n    g_axVoices.fetch_add(Memory::Read32(kAxFrameTimesAddr + 0x30u), std::memory_order_relaxed);\n    g_axFrames.fetch_add(1, std::memory_order_relaxed);\n}\n\n} // namespace\n'),
    ('src/hle/basara_axprofile.cpp',
     '\nextern "C" void BasaraAxProfile_HLE_80375ff4(CpuContext* ctx) {\n',
     '\n// The "ax frame" line (vi.cpp): milliseconds in each phase since the last call, AX frames and voices.\nvoid BasaraAxProfile_TakeStats(double ms[4], uint32_t* frames, uint64_t* voices) {\n    for (int i = 0; i < 4; ++i) {\n        ms[i] = g_axPhaseTicks[i].exchange(0, std::memory_order_relaxed) * 1000.0 /\n                static_cast<double>(TimeBaseContract::kTicksPerSecond);\n    }\n    *frames = g_axFrames.exchange(0, std::memory_order_relaxed);\n    *voices = g_axVoices.exchange(0, std::memory_order_relaxed);\n}\n\nextern "C" void BasaraAxProfile_HLE_80375ff4(CpuContext* ctx) {\n'),
    ('src/hle/basara_axprofile.cpp',
     'extern "C" void BasaraAxProfile_HLE_80375ff4(CpuContext* ctx) {\n    const uint32_t flag = Memory::Read32(kProfileFlagAddr);\n',
     'extern "C" void BasaraAxProfile_HLE_80375ff4(CpuContext* ctx) {\n    static const bool s_stats = std::getenv("BASARA_LOG_FPS") != nullptr;\n    if (s_stats) NoteAxFrame();\n    const uint32_t flag = Memory::Read32(kProfileFlagAddr);\n'),
    # 1.0.8: the hottest typed natives (leaf_natives.h) called without the registry and its guards; BASARA_LEAF_NATIVES=0 off.
    ('include/abi_bridge.h',
     "\n// The native call catalog names Mario Kart Wii's addresses. No Utage call site targets one (0 of\n",
     '\n// Typed natives on the same terms, listed in leaf_natives.h (which ones and why); unlike the trait\n// above, BASARA_LEAF_NATIVES=0 sends them back through the registry at run time, for an A/B.\ntemplate <uint32_t Target>\nstruct KnownGuardFreeNativeCpuCall {\n    static constexpr bool kAvailable = false;\n};\n// -1 until the first such call reads BASARA_LEAF_NATIVES (leaf_natives.cpp), then 1 on, 0 off.\n#if defined(__ELF__)\n__attribute__((visibility("hidden")))\n#endif\ninline std::atomic<int8_t> g_guardFreeNatives{-1};\nMKW_PPC_COLD bool GuardFreeNativesInit() noexcept;\ninline bool GuardFreeNativesOn() noexcept {\n    const int8_t on = g_guardFreeNatives.load(std::memory_order_relaxed);\n    return on > 0 || (on < 0 && GuardFreeNativesInit());\n}\n#include "leaf_natives.h"\n\n// The native call catalog names Mario Kart Wii\'s addresses. No Utage call site targets one (0 of\n'),
    ('include/abi_bridge.h',
     '    }\n    if constexpr (KnownNativeCpuCall<Target>::kAvailable) {\n',
     '    }\n    if constexpr (KnownGuardFreeNativeCpuCall<Target>::kAvailable) {\n        if (GuardFreeNativesOn()) {\n            KnownGuardFreeNativeCpuCall<Target>::Invoke(cpu);\n            return;\n        }\n    }\n    if constexpr (KnownNativeCpuCall<Target>::kAvailable) {\n'),
    # 1.0.8: the guest's time in the DSP mail HLE in the ax frame line (BASARA_LOG_FPS).
    ('src/hle/audio/ax_mix.cpp',
     'std::atomic<int> g_mixCpu{-1};\n// BASARA_LOG_FPS: mixed voice frames that came out as near-Nyquist noise, and the last such voice\n',
     "std::atomic<int> g_mixCpu{-1};\n// BASARA_LOG_FPS: the guest's time in the DSP mail HLE (a command list's copy, scan and hand-over).\nstd::atomic<uint64_t> g_mailNanos{0};\n// BASARA_LOG_FPS: mixed voice frames that came out as near-Nyquist noise, and the last such voice\n"),
    ('src/hle/audio/ax_mix.cpp',
     'void SendMailToDSP(uint32_t mail) {\n    Instance().SendMail(mail);\n',
     'void SendMailToDSP(uint32_t mail) {\n    static const bool s_stats = std::getenv("BASARA_LOG_FPS") != nullptr;\n    if (!s_stats) {\n        Instance().SendMail(mail);\n        return;\n    }\n    const auto start = std::chrono::steady_clock::now();\n    Instance().SendMail(mail);\n'),
    ('src/hle/audio/ax_mix.cpp',
     '    Instance().SendMail(mail);\n}\n',
     '    Instance().SendMail(mail);\n    g_mailNanos.fetch_add(static_cast<uint64_t>(std::chrono::duration_cast<std::chrono::nanoseconds>(\n        std::chrono::steady_clock::now() - start).count()), std::memory_order_relaxed);\n}\n\nuint64_t TakeMailNanos() {\n    return g_mailNanos.exchange(0, std::memory_order_relaxed);\n}\n'),
    ('src/hle/vi.cpp',
     'void TakeMixStats(uint64_t* mixNanos, uint64_t* waitNanos, uint32_t* mixes, int* lastCpu);\n}\n',
     'void TakeMixStats(uint64_t* mixNanos, uint64_t* waitNanos, uint32_t* mixes, int* lastCpu);\nuint64_t TakeMailNanos();\n}\n'),
    ('src/hle/vi.cpp',
     '                    BasaraAxProfile_TakeStats(phase, &axFrames, &axVoices);\n                    RT_LOGF(RT_TAG_VI, "ax frame (ms a frame): pb sync + mails %.2f, aux %.2f, sound callback %.2f, "\n                            "next command list %.2f; %.1f AX frames, %.0f voices\\n",\n                            phase[0] / n, phase[1] / n, phase[2] / n, phase[3] / n, axFrames / n,\n                            axFrames ? static_cast<double>(axVoices) / axFrames : 0.0);\n                }\n',
     '                    BasaraAxProfile_TakeStats(phase, &axFrames, &axVoices);\n                    RT_LOGF(RT_TAG_VI, "ax frame (ms a frame): pb sync + mails %.2f (DSP mail HLE %.2f), aux %.2f, "\n                            "sound callback %.2f, next command list %.2f; %.1f AX frames, %.0f voices\\n",\n                            phase[0] / n, AxDspHle::TakeMailNanos() / 1e6 / n, phase[1] / n, phase[2] / n,\n                            phase[3] / n, axFrames / n, axFrames ? static_cast<double>(axVoices) / axFrames : 0.0);\n                }\n'),
    # 1.0.8 diagnostics (BASARA_LOG_FPS): the AI callback's time spent in other guest threads (preemption at its safe points),
    # the DSP mail HLE in parts, __AXSyncPBs' own time and its cache operations, audio polls a frame and the longest gap.
    ('src/hle/audio/audio.cpp',
     'std::atomic<uint64_t> g_tickPushNanos{0}, g_tickCallbackNanos{0};\nstd::atomic<uint32_t> g_tickBlocks{0};\n',
     "std::atomic<uint64_t> g_tickPushNanos{0}, g_tickCallbackNanos{0};\n// ... and of the callback's time, what other guest threads ran in it (preemption at its safe points).\nstd::atomic<uint64_t> g_tickCallbackAwayNanos{0};\n// Audio polls (from any pump) and the longest time between two: blocks pile up across such a gap.\nstd::atomic<uint32_t> g_tickPolls{0};\nstd::atomic<uint32_t> g_tickMaxGapMicros{0};\nstd::atomic<uint32_t> g_tickBlocks{0};\n"),
    ('src/hle/audio/audio.cpp',
     '\nvoid Audio_HLE_TakeForcedJoins(uint32_t* joins, double* maxBacklogBlocks)\n',
     '\nvoid Audio_HLE_TakePollStats(uint32_t* polls, double* maxGapMs)\n{\n    *polls = g_tickPolls.exchange(0, std::memory_order_relaxed);\n    *maxGapMs = g_tickMaxGapMicros.exchange(0, std::memory_order_relaxed) / 1000.0;\n}\n\nuint64_t Audio_HLE_TakeCallbackAwayNanos()\n{\n    return g_tickCallbackAwayNanos.exchange(0, std::memory_order_relaxed);\n}\n\nvoid Audio_HLE_TakeForcedJoins(uint32_t* joins, double* maxBacklogBlocks)\n'),
    ('src/hle/audio/audio.cpp',
     '\nvoid Audio_HLE_Tick(CpuContext* ctx, uint32_t deltaMicros)\n',
     '\nuint64_t OS_HLE_PreemptAwayNanos();  // os_scheduler.cpp\n\nvoid Audio_HLE_Tick(CpuContext* ctx, uint32_t deltaMicros)\n'),
    ('src/hle/audio/audio.cpp',
     'void Audio_HLE_Tick(CpuContext* ctx, uint32_t deltaMicros)\n{\n    uint32_t startAddr = 0;\n    uint32_t length = 0;\n',
     'void Audio_HLE_Tick(CpuContext* ctx, uint32_t deltaMicros)\n{\n    g_tickPolls.fetch_add(1, std::memory_order_relaxed);\n    if (deltaMicros > g_tickMaxGapMicros.load(std::memory_order_relaxed)) {\n        g_tickMaxGapMicros.store(deltaMicros, std::memory_order_relaxed);  // the guest thread only\n    }\n    uint32_t startAddr = 0;\n    uint32_t length = 0;\n'),
    ('src/hle/audio/audio.cpp',
     '                const auto callbackStart = std::chrono::steady_clock::now();\n                Memory::TryWrite32(kAICallbackBusyAddr, 1);\n',
     '                const auto callbackStart = std::chrono::steady_clock::now();\n                const uint64_t awayBefore = OS_HLE_PreemptAwayNanos();\n                Memory::TryWrite32(kAICallbackBusyAddr, 1);\n'),
    ('src/hle/audio/audio.cpp',
     '                AxDspHle::ServiceDeferredCallbacks();\n                g_tickCallbackNanos.fetch_add(static_cast<uint64_t>(std::chrono::duration_cast<std::chrono::nanoseconds>(\n',
     '                AxDspHle::ServiceDeferredCallbacks();\n                g_tickCallbackAwayNanos.fetch_add(OS_HLE_PreemptAwayNanos() - awayBefore, std::memory_order_relaxed);\n                g_tickCallbackNanos.fetch_add(static_cast<uint64_t>(std::chrono::duration_cast<std::chrono::nanoseconds>(\n'),
    ('src/hle/audio/ax_mix.cpp',
     'std::atomic<uint64_t> g_mailNanos{0};\n// BASARA_LOG_FPS: mixed voice frames that came out as near-Nyquist noise, and the last such voice\n',
     "std::atomic<uint64_t> g_mailNanos{0};\n// ... and of it: the join of the previous mix, the command list's copy, its scan and hand-over.\nstd::atomic<uint64_t> g_mailPartNanos[3]{};\n\nuint64_t ElapsedNanos(std::chrono::steady_clock::time_point since) {\n    return static_cast<uint64_t>(\n        std::chrono::duration_cast<std::chrono::nanoseconds>(std::chrono::steady_clock::now() - since).count());\n}\n// BASARA_LOG_FPS: mixed voice frames that came out as near-Nyquist noise, and the last such voice\n"),
    ('src/hle/audio/ax_mix.cpp',
     '        case MailState::WaitingForCmdListAddress:\n            // The previous mix owns m_cmdList, the mix buses and the PB chain\n',
     '        case MailState::WaitingForCmdListAddress:\n        {\n            // The previous mix owns m_cmdList, the mix buses and the PB chain\n'),
    ('src/hle/audio/ax_mix.cpp',
     '            // until it finishes. In practice this join is free\n            JoinMix();\n',
     '            // until it finishes. In practice this join is free\n            static const bool s_stats = std::getenv("BASARA_LOG_FPS") != nullptr;\n            auto t = std::chrono::steady_clock::now();\n            JoinMix();\n'),
    ('src/hle/audio/ax_mix.cpp',
     '            JoinMix();\n            CopyCmdList(mail, m_cmdListSize);\n',
     '            JoinMix();\n            if (s_stats) {\n                g_mailPartNanos[0].fetch_add(ElapsedNanos(t), std::memory_order_relaxed);\n                t = std::chrono::steady_clock::now();\n            }\n            CopyCmdList(mail, m_cmdListSize);\n'),
    ('src/hle/audio/ax_mix.cpp',
     '            CopyCmdList(mail, m_cmdListSize);\n            DispatchCommandList();\n',
     '            CopyCmdList(mail, m_cmdListSize);\n            if (s_stats) {\n                g_mailPartNanos[1].fetch_add(ElapsedNanos(t), std::memory_order_relaxed);\n                t = std::chrono::steady_clock::now();\n            }\n            DispatchCommandList();\n'),
    ('src/hle/audio/ax_mix.cpp',
     '            DispatchCommandList();\n            m_cmdListSize = 0;\n',
     '            DispatchCommandList();\n            if (s_stats) g_mailPartNanos[2].fetch_add(ElapsedNanos(t), std::memory_order_relaxed);\n        }\n            m_cmdListSize = 0;\n'),
    ('src/hle/audio/ax_mix.cpp',
     '\nuint32_t CheckMailToDSP() {\n',
     '\nvoid TakeMailPartNanos(uint64_t parts[3]) {\n    for (int i = 0; i < 3; ++i) parts[i] = g_mailPartNanos[i].exchange(0, std::memory_order_relaxed);\n}\n\nuint32_t CheckMailToDSP() {\n'),
    ('src/hle/os/os_scheduler.cpp',
     'std::atomic<uint64_t> g_schedulerSwitches{0};\n\n',
     "std::atomic<uint64_t> g_schedulerSwitches{0};\n// Host time the guest thread that hit a safe point spent away while a higher-priority one ran\n// (PreemptNow): the AX callback's time a frame left it out (audio.cpp, BASARA_LOG_FPS).\nstd::atomic<uint64_t> g_preemptAwayNanos{0};\n\n"),
    ('src/hle/os/os_scheduler.cpp',
     '    cpu->gpr[3] = 0;\n    SelectThread_801a9c08(cpu);\n',
     '    cpu->gpr[3] = 0;\n    const auto beforeSwitch = std::chrono::steady_clock::now();\n    SelectThread_801a9c08(cpu);\n'),
    ('src/hle/os/os_scheduler.cpp',
     '    const bool switched = switchesAfter != switchesNow;\n    *cpu = saved;\n',
     '    const bool switched = switchesAfter != switchesNow;\n    if (switched) {\n        g_preemptAwayNanos.fetch_add(static_cast<uint64_t>(std::chrono::duration_cast<std::chrono::nanoseconds>(\n            std::chrono::steady_clock::now() - beforeSwitch).count()), std::memory_order_relaxed);\n    }\n    *cpu = saved;\n'),
    ('src/hle/os/os_scheduler.cpp',
     '}\n} // namespace\n\nbool OsHleInternal::PreemptAtTimeBase(uint64_t timeBase)\n',
     '}\n} // namespace\n\nuint64_t OS_HLE_PreemptAwayNanos()\n{\n    return g_preemptAwayNanos.load(std::memory_order_relaxed);\n}\n\nbool OsHleInternal::PreemptAtTimeBase(uint64_t timeBase)\n'),
    ('src/hle/vi.cpp',
     'void BasaraAxProfile_TakeStats(double ms[4], uint32_t* frames, uint64_t* voices);  // basara_axprofile.cpp\nvoid Audio_HLE_TakeOutputStats(uint32_t* peak, uint32_t* clipped, double* diffRatio);\n',
     'void BasaraAxProfile_TakeStats(double ms[4], uint32_t* frames, uint64_t* voices);  // basara_axprofile.cpp\ndouble UtageAXSyncPBs_TakeMs(double* cacheMs);  // ax_sync_native.cpp\nuint64_t Audio_HLE_TakeCallbackAwayNanos();\nvoid Audio_HLE_TakePollStats(uint32_t* polls, double* maxGapMs);\nvoid Audio_HLE_TakeOutputStats(uint32_t* peak, uint32_t* clipped, double* diffRatio);\n'),
    ('src/hle/vi.cpp',
     'uint64_t TakeMailNanos();\n}\n',
     'uint64_t TakeMailNanos();\nvoid TakeMailPartNanos(uint64_t parts[3]);\n}\n'),
    ('src/hle/vi.cpp',
     '                Audio_HLE_TakeForcedJoins(&forcedJoins, &maxBacklog);\n                RT_LOGF(RT_TAG_VI, "audio blocks: %.1f a frame, speaker push %.2f ms, AI callback %.2f ms (%.3f ms each), %u mix overlaps, "\n                        "%u joined a running mix (backlog up to %.1f blocks)\\n",\n                        blocks / n, pushNanos / 1e6 / n, callbackNanos / 1e6 / n,\n',
     '                Audio_HLE_TakeForcedJoins(&forcedJoins, &maxBacklog);\n                uint32_t polls = 0;\n                double maxGapMs = 0.0;\n                Audio_HLE_TakePollStats(&polls, &maxGapMs);\n                RT_LOGF(RT_TAG_VI, "audio blocks: %.1f a frame, speaker push %.2f ms, AI callback %.2f ms (%.3f ms each, "\n                        "other threads in it %.2f ms), %u mix overlaps, %u joined a running mix (backlog up to %.1f blocks), "\n                        "%.1f polls a frame, longest gap %.1f ms\\n",\n                        blocks / n, pushNanos / 1e6 / n, callbackNanos / 1e6 / n,\n'),
    ('src/hle/vi.cpp',
     "                        blocks / n, pushNanos / 1e6 / n, callbackNanos / 1e6 / n,\n                        blocks ? callbackNanos / 1e6 / blocks : 0.0, Audio_HLE_TakeMixDeferrals(), forcedJoins, maxBacklog);\n                // The same callback time a second: the game's AX callbacks (the AI DMA one and the DSP\n",
     "                        blocks / n, pushNanos / 1e6 / n, callbackNanos / 1e6 / n,\n                        blocks ? callbackNanos / 1e6 / blocks : 0.0, Audio_HLE_TakeCallbackAwayNanos() / 1e6 / n,\n                        Audio_HLE_TakeMixDeferrals(), forcedJoins, maxBacklog, polls / n, maxGapMs);\n                // The same callback time a second: the game's AX callbacks (the AI DMA one and the DSP\n"),
    ('src/hle/vi.cpp',
     '                    BasaraAxProfile_TakeStats(phase, &axFrames, &axVoices);\n                    RT_LOGF(RT_TAG_VI, "ax frame (ms a frame): pb sync + mails %.2f (DSP mail HLE %.2f), aux %.2f, "\n                            "sound callback %.2f, next command list %.2f; %.1f AX frames, %.0f voices\\n",\n                            phase[0] / n, AxDspHle::TakeMailNanos() / 1e6 / n, phase[1] / n, phase[2] / n,\n                            phase[3] / n, axFrames / n, axFrames ? static_cast<double>(axVoices) / axFrames : 0.0);\n                }\n',
     '                    BasaraAxProfile_TakeStats(phase, &axFrames, &axVoices);\n                    uint64_t mailParts[3] = {};\n                    AxDspHle::TakeMailPartNanos(mailParts);\n                    double syncCacheMs = 0.0;\n                    const double syncMs = UtageAXSyncPBs_TakeMs(&syncCacheMs);\n                    RT_LOGF(RT_TAG_VI, "ax frame (ms a frame): pb sync + mails %.2f (DSP mail HLE %.2f: join %.2f, copy %.2f, "\n                            "dispatch %.2f; __AXSyncPBs %.2f, its cache ops %.2f), aux %.2f, sound callback %.2f, next command list %.2f; "\n                            "%.1f AX frames, %.0f voices\\n",\n                            phase[0] / n, AxDspHle::TakeMailNanos() / 1e6 / n, mailParts[0] / 1e6 / n,\n                            mailParts[1] / 1e6 / n, mailParts[2] / 1e6 / n, syncMs / n, syncCacheMs / n, phase[1] / n,\n                            phase[2] / n, phase[3] / n, axFrames / n,\n                            axFrames ? static_cast<double>(axVoices) / axFrames : 0.0);\n                }\n'),
    # ax_sync_native.cpp (1.0.8) names its address in Utage terms: u_remap, which reads every hook as a
    # Basara address, found none for it and turned the override off; this turns it back on.
    ('src/hle/audio/ax_sync_native.cpp',
     '#if 0  // u_remap: no Utage address\nPPC_NATIVE_OVERRIDE_VOID(8055CBE0, UtageAXSyncPBs_HLE, (CpuContext* ctx), (ctx));\n#endif\n',
     'PPC_NATIVE_OVERRIDE_VOID(8055CBE0, UtageAXSyncPBs_HLE, (CpuContext* ctx), (ctx));\n'),
    # 1.0.8 diagnostics: DC range operations counted and timed in the gxhle line (BASARA_LOG_FPS).
    ('src/hle/gx/gx_internal.h',
     '    uint64_t dmaNotifiesFiltered = 0;  // ... skipped by the page filter (BASARA_GX_DC_FILTER)\n};\n',
     '    uint64_t dmaNotifiesFiltered = 0;  // ... skipped by the page filter (BASARA_GX_DC_FILTER)\n    uint64_t dcOps = 0;                // DC range operations (os_cache.cpp), timed under BASARA_LOG_FPS\n    uint64_t dcOpNanos = 0;\n};\n'),
    ('src/hle/os/os_cache.cpp',
     '#include <cstdint>\n#include <cstring>\n',
     '#include <cstdint>\n#include <cstdlib>\n#include <cstring>\n'),
    ('src/hle/os/os_cache.cpp',
     '\nvoid DcRangeOp(const char* label, uint32_t addr, uint32_t length)\n{\n',
     '\nvoid DcRangeOpUntimed(const char* label, uint32_t addr, uint32_t length)\n{\n'),
    ('src/hle/os/os_cache.cpp',
     '    GxNotifyGuestRamDmaWrite(range.start, range.size);\n}\n',
     '    GxNotifyGuestRamDmaWrite(range.start, range.size);\n}\n\n// The game makes about a thousand of these a battle frame (the gxhle line counts and times them).\nvoid DcRangeOp(const char* label, uint32_t addr, uint32_t length)\n{\n    static const bool s_stats = std::getenv("BASARA_LOG_FPS") != nullptr;\n    if (!s_stats) {\n        DcRangeOpUntimed(label, addr, length);\n        return;\n    }\n    const auto start = std::chrono::steady_clock::now();\n    DcRangeOpUntimed(label, addr, length);\n    ++g_gxHleCounters.dcOps;\n    g_gxHleCounters.dcOpNanos += static_cast<uint64_t>(\n        std::chrono::duration_cast<std::chrono::nanoseconds>(std::chrono::steady_clock::now() - start).count());\n}\n'),
    ('src/hle/gx/gx_stubs.cpp',
     '                  "%.0f array packs (+%.0f xf, %.2f waits), %.0f GXLoadTexObj (%.0f fast, %.0f to aurora), %.0f fifo writes, "\n                  "%.0f DMA notifications (%.0f filtered)",\n                  c.dlCalls / n, c.dlCacheHits / n, (c.dlCalls - c.dlCacheHits - c.dlRegisterOnlyHits) / n,\n',
     '                  "%.0f array packs (+%.0f xf, %.2f waits), %.0f GXLoadTexObj (%.0f fast, %.0f to aurora), %.0f fifo writes, "\n                  "%.0f DMA notifications (%.0f filtered), %.0f DC range ops in %.3f ms",\n                  c.dlCalls / n, c.dlCacheHits / n, (c.dlCalls - c.dlCacheHits - c.dlRegisterOnlyHits) / n,\n'),
    ('src/hle/gx/gx_stubs.cpp',
     '                  c.loadTexObjFast / n, c.loadTexObjHost / n, c.fifoWrites / n, c.dmaNotifies / n,\n                  c.dmaNotifiesFiltered / n);\n}\n',
     '                  c.loadTexObjFast / n, c.loadTexObjHost / n, c.fifoWrites / n, c.dmaNotifies / n,\n                  c.dmaNotifiesFiltered / n, c.dcOps / n, c.dcOpNanos / 1e6 / n);\n}\n'),
    # 1.0.8 diagnostics: the GX thread's vertex decode time in the fps line (BASARA_LOG_FPS).
    ('src/hle/vi.cpp',
     '            AuroraTakeGxStats(&gxNanos, &lockNanos, &draws);\n            uint64_t copies = 0, creates = 0;\n',
     '            AuroraTakeGxStats(&gxNanos, &lockNanos, &draws);\n            const uint64_t decodeNanos = AuroraTakeGxDecodeNanos();\n            uint64_t copies = 0, creates = 0;\n'),
    ('src/hle/vi.cpp',
     '            RT_LOGF(RT_TAG_VI,\n                    "fps %.1f: game %.2f ms (gx %.2f ms, lock wait %.2f ms, %.0f draws, %.1f copies, %.1f new copy "\n                    "textures), end_frame %.2f ms, pace %.2f ms, worst frame %.1f ms, jitter %.2f ms, %d over 20 ms\\n",\n',
     '            RT_LOGF(RT_TAG_VI,\n                    "fps %.1f: game %.2f ms (gx %.2f ms, vertex decode %.2f ms, lock wait %.2f ms, %.0f draws, %.1f copies, %.1f new copy "\n                    "textures), end_frame %.2f ms, pace %.2f ms, worst frame %.1f ms, jitter %.2f ms, %d over 20 ms\\n",\n'),
    ('src/hle/vi.cpp',
     '                    "textures), end_frame %.2f ms, pace %.2f ms, worst frame %.1f ms, jitter %.2f ms, %d over 20 ms\\n",\n                    n * 1000.0 / window, times.gameMs / n, gxNanos / 1e6 / n, lockNanos / 1e6 / n, draws / n,\n                    copies / n, creates / n, times.endFrameMs / n, times.paceMs / n, times.worstMs,\n',
     '                    "textures), end_frame %.2f ms, pace %.2f ms, worst frame %.1f ms, jitter %.2f ms, %d over 20 ms\\n",\n                    n * 1000.0 / window, times.gameMs / n, gxNanos / 1e6 / n, decodeNanos / 1e6 / n,\n                    lockNanos / 1e6 / n, draws / n,\n                    copies / n, creates / n, times.endFrameMs / n, times.paceMs / n, times.worstMs,\n'),
    # 1.0.8: the AX mix worker named AXMixWorker; BASARA_MIX_WORKER_OFFCORE=1 keeps it off the game thread's cores (experiment).
    ('src/hle/audio/ax_mix.cpp',
     '#if defined(__linux__)\n#include <sched.h>\n',
     '#if defined(__linux__)\n#include <pthread.h>\n#include <sched.h>\n'),
    ('src/hle/audio/ax_mix.cpp',
     '        t_onMixWorker = true;\n        for (;;) {\n',
     '        t_onMixWorker = true;\n#if defined(__linux__)\n        // Named, so the CPU placement can find it (cpu_boost.cpp, BASARA_MIX_WORKER_OFFCORE).\n        pthread_setname_np(pthread_self(), "AXMixWorker");\n#endif\n        for (;;) {\n'),
    ('src/cpu_boost.cpp',
     'bool IsHelperThread(const char* name) {\n    return std::strncmp(name, "FrameWorker", 11) == 0 || std::strncmp(name, "SDLAudio", 8) == 0;\n}\n',
     'bool IsHelperThread(const char* name) {\n    // The AX mix worker, only as an experiment (BASARA_MIX_WORKER_OFFCORE=1): an OPPO A54 battle spent\n    // ~30 us an AX frame handing each mix to it on the game thread\'s own cluster; off those cores its\n    // wakeup cannot displace the game thread, but each mix runs on slower cores.\n    static const bool s_mixOffCore = [] {\n        const char* value = std::getenv("BASARA_MIX_WORKER_OFFCORE");\n        return value != nullptr && value[0] == \'1\';\n    }();\n    return std::strncmp(name, "FrameWorker", 11) == 0 || std::strncmp(name, "SDLAudio", 8) == 0 ||\n           (s_mixOffCore && std::strncmp(name, "AXMixWorker", 11) == 0);\n}\n'),
    # PC launcher (pc-launcher): SB3UTAGE_DATA_DIR names the data folder ahead of portable.txt and Documents;
    # --write-default-config <path> writes the default Config.toml and exits.
    ('include/runtime_config.h',
     '\ninline std::filesystem::path ApplicationDataDirectory() {\n',
     '\n// SB3UTAGE_DATA_DIR: the PC launcher (pc-launcher) names the folder it set up itself, ahead of\n// portable.txt and Documents, so the game and the launcher can never pick different ones.\ninline std::optional<std::filesystem::path> ForcedDataDirectory() {\n#ifdef _WIN32\n    if (const wchar_t* forced = _wgetenv(L"SB3UTAGE_DATA_DIR"); forced != nullptr && *forced != L\'\\0\') {\n        return std::filesystem::path(forced);\n    }\n#elif !defined(__ANDROID__)\n    if (const char* forced = std::getenv("SB3UTAGE_DATA_DIR"); forced != nullptr && *forced != \'\\0\') {\n        return std::filesystem::u8path(forced);\n    }\n#endif\n    return std::nullopt;\n}\n\ninline std::filesystem::path ApplicationDataDirectory() {\n'),
    ('include/runtime_config.h',
     'inline std::filesystem::path ApplicationDataDirectory() {\n    if (const auto& portableRoot = PortableRootDirectory()) {\n',
     'inline std::filesystem::path ApplicationDataDirectory() {\n    if (const auto forced = ForcedDataDirectory()) {\n        return *forced;\n    }\n    if (const auto& portableRoot = PortableRootDirectory()) {\n'),
    ('include/runtime_config.h',
     '\ninline std::filesystem::path ResolveConfigPath() {\n',
     '\ninline bool WriteDefaultConfigFile(const std::filesystem::path& path);\n\ninline std::filesystem::path ResolveConfigPath() {\n'),
    ('include/runtime_config.h',
     '\n    std::ofstream output(path);\n',
     '\n    WriteDefaultConfigFile(path);\n}\n\n// The Config.toml a new data folder starts with (EnsureConfigFile), also written on its own by\n// `WiiCompiled --write-default-config <path>` for the PC launcher.\ninline bool WriteDefaultConfigFile(const std::filesystem::path& path) {\n    std::ofstream output(path);\n'),
    ('include/runtime_config.h',
     '    if (!output) {\n        return;\n    }\n',
     '    if (!output) {\n        return false;\n    }\n'),
    ('include/runtime_config.h',
     '              "# overlay_roots = [\\"D:\\\\\\\\RetroRewind\\"]\\n";\n}\n',
     '              "# overlay_roots = [\\"D:\\\\\\\\RetroRewind\\"]\\n";\n    return static_cast<bool>(output);\n}\n'),
    ('src/main.cpp',
     '#include <windows.h>\n#include <mmsystem.h>\n',
     '#include <windows.h>\n#include <shellapi.h>\n#include <mmsystem.h>\n'),
    ('src/main.cpp',
     '// Runtime entry point: loads the configuration, brings up aurora and runs the game.\nint RuntimeMain(int argc, char** argv) {\n',
     '// Runtime entry point: loads the configuration, brings up aurora and runs the game.\n// The PC launcher (pc-launcher): `--write-default-config <path>` writes the Config.toml a new data folder\n// starts with (RuntimeConfigFile::WriteDefaultConfigFile) and exits before anything else runs: no log\n// folder, no window, no game. Exit code 0 when the file was written.\nstatic bool WriteDefaultConfigRequested(int argc, char** argv, int& exitCode) {\n    if (argc != 3 || std::string_view(argv[1]) != "--write-default-config") {\n        return false;\n    }\n    std::filesystem::path path;\n#if defined(_WIN32)\n    // argv is in the ANSI code page: a user folder with other characters needs the wide command line.\n    int wideCount = 0;\n    if (LPWSTR* wide = CommandLineToArgvW(GetCommandLineW(), &wideCount)) {\n        if (wideCount == 3) {\n            path = std::filesystem::path(wide[2]);\n        }\n        LocalFree(wide);\n    }\n#endif\n    if (path.empty()) {\n        path = std::filesystem::u8path(argv[2]);\n    }\n    exitCode = RuntimeConfigFile::WriteDefaultConfigFile(path) ? 0 : 1;\n    return true;\n}\n\nint RuntimeMain(int argc, char** argv) {\n'),
    ('src/main.cpp',
     'int RuntimeMain(int argc, char** argv) {\n    // Must run before the transcript duplicates stdout/stderr: it decides what\n',
     'int RuntimeMain(int argc, char** argv) {\n    if (int exitCode = 0; WriteDefaultConfigRequested(argc, argv, exitCode)) {\n        return exitCode;\n    }\n    // Must run before the transcript duplicates stdout/stderr: it decides what\n'),
    # PC: SB3:Utage as the program's name (window, overlay); the disc folder scan handles the window's messages.
    ('src/product/base_product.cpp',
     '        Kind::BaseGame,\n        "SB3 UTAGE:INDO",\n    };\n',
     '        Kind::BaseGame,\n        "SB3:Utage",\n    };\n'),
    ('src/settings_overlay.cpp',
     '        // the game can start), else in the overlay\'s font.\n        constexpr const char* kTitle = "SB3 UTAGE:INDO";\n        constexpr const char* kCredit =\n',
     '        // the game can start), else in the overlay\'s font.\n        constexpr const char* kTitle = "SB3:Utage";\n        constexpr const char* kCredit =\n'),
    ('src/settings_overlay.cpp',
     '\n    ImGui::TextUnformatted("SB3 UTAGE:INDO");\n    ImGui::Separator();\n',
     '\n    ImGui::TextUnformatted("SB3:Utage");\n    ImGui::Separator();\n'),
    ('src/hle/storage/dvd.cpp',
     '#include <windows.h>\n#elif defined(__ANDROID__)\n',
     '#include <windows.h>\n#include <SDL3/SDL_events.h>\n#elif defined(__ANDROID__)\n'),
    ('src/hle/storage/dvd.cpp',
     '\n    const auto registerEntry = [&](const fs::directory_entry& entry) {\n',
     '\n#if defined(_WIN32)\n    // An extracted game is ~19,600 files, each opened for its size: from a hard disk with the virus\n    // scanner looking at every open that took minutes, and the window, whose thread this is, showed\n    // "Not Responding" (PC launcher test, 2026-12-02). Its messages are handled every 50 ms meanwhile.\n    auto lastPump = std::chrono::steady_clock::now();\n    uint32_t sincePump = 0;\n#endif\n    const auto registerEntry = [&](const fs::directory_entry& entry) {\n'),
    ('src/hle/storage/dvd.cpp',
     '    const auto registerEntry = [&](const fs::directory_entry& entry) {\n        std::error_code entryEc;\n',
     '    const auto registerEntry = [&](const fs::directory_entry& entry) {\n#if defined(_WIN32)\n        if ((++sincePump & 31u) == 0) {\n            const auto now = std::chrono::steady_clock::now();\n            if (now - lastPump > std::chrono::milliseconds(50)) {\n                lastPump = now;\n                SDL_PumpEvents();\n            }\n        }\n#endif\n        std::error_code entryEc;\n'),
    # 1.0.8: Gecko codes (gecko.cpp) run once a frame after the built-in cheats, at the frame head only.
    ('src/hle/basara_frameskip.cpp',
     '#include "cheats.h"\n#include "host_suspend.h"\n',
     '#include "cheats.h"\n#include "gecko.h"\n#include "host_suspend.h"\n'),
    ('src/hle/basara_frameskip.cpp',
     '    Cheats::Apply();  // Settings > Cheats\n    const uint32_t main = Memory::Read32(kUtageMainPtr);\n',
     '    Cheats::Apply();  // Settings > Cheats\n    if (ctx->lr == 0x800CC6D4u) Gecko::RunFrame();  // Settings > Cheats > Gecko Codes, once a frame\n    const uint32_t main = Memory::Read32(kUtageMainPtr);\n'),
    # Time base: mftbu/mftb/mftbu reads the host clock once (Poco profile: clock 4.4 % of the game thread)
    ('src/ppc_helpers.cpp',
     '\nextern "C" uint32_t PPC_Mftb()\n',
     '\n// The SDK reads the time base as upper, lower, upper (mftbu, mftb, mftbu) and tries again if the two uppers\n// differ. Each read was a host clock read, three for one value: the game reads the time base thousands of times\n// a frame, and the clock was 4.4 % of a Poco\'s game thread in a battle (1.0.8-topcam2 profile). That sequence\n// now reads the clock once: the first upper read takes the whole value, and the lower and the closing upper come\n// from it (one consistent value, so the loop ends at once). Any other order reads the clock afresh. Guest\n// threads switch only at safe points, never inside the sequence. Not with the deterministic clock (LAN).\nnamespace {\nthread_local uint64_t t_timeBaseRead = 0;\nthread_local int t_timeBaseStep = 0;  // 1: an upper read took t_timeBaseRead, 2: then its lower read\n}\n\nextern "C" uint32_t PPC_Mftb()\n'),
    ('src/ppc_helpers.cpp',
     '    }\n    return static_cast<uint32_t>(GetTimeBase());\n',
     '    }\n    if (t_timeBaseStep == 1) {\n        t_timeBaseStep = 2;\n        return static_cast<uint32_t>(t_timeBaseRead);\n    }\n    t_timeBaseStep = 0;\n    return static_cast<uint32_t>(GetTimeBase());\n'),
    ('src/ppc_helpers.cpp',
     '{\n    return static_cast<uint32_t>(GetTimeBase() >> 32);\n}\n',
     '{\n    if (DetClock::Enabled()) {\n        return static_cast<uint32_t>(GetTimeBase() >> 32);\n    }\n    if (t_timeBaseStep == 2) {\n        t_timeBaseStep = 0;\n        return static_cast<uint32_t>(t_timeBaseRead >> 32);\n    }\n    t_timeBaseRead = GetTimeBase();\n    t_timeBaseStep = 1;\n    return static_cast<uint32_t>(t_timeBaseRead >> 32);\n}\n'),
    # utage_topcam.cpp (1.0.8, a new file) names its two overrides in Utage terms: u_remap, which reads every hook as a
    # Basara address, wrapped them in #if 0 and u_clean dropped them (the top-down camera was gone after u_port).
    ('src/hle/utage_topcam.cpp',
     '#if 0  // u_remap: no Utage address\nPPC_NATIVE_OVERRIDE_VOID(80150FAC, UtageTopCamGetView_HLE, (CpuContext* ctx), (ctx));\n#endif\n',
     'PPC_NATIVE_OVERRIDE_VOID(80150FAC, UtageTopCamGetView_HLE, (CpuContext* ctx), (ctx));\n'),
    ('src/hle/utage_topcam.cpp',
     '#if 0  // u_remap: no Utage address\nPPC_NATIVE_OVERRIDE_VOID(80151060, UtageTopCamGetProjection_HLE, (CpuContext* ctx), (ctx));\n#endif\n',
     'PPC_NATIVE_OVERRIDE_VOID(80151060, UtageTopCamGetProjection_HLE, (CpuContext* ctx), (ctx));\n'),
    # 1.0.8: a failed read of a game file ends the game with a note (ef5e0ce), and the PGO dump writes a fresh .tmp
    # renamed over libmain.profraw (9c08a59); both were edited in runtime/src without a booking here.
    ('src/hle/storage/dvd.cpp',
     'static std::unordered_map<fs::path::string_type, ImageFile> g_imageFiles;\n\n',
     "static std::unordered_map<fs::path::string_type, ImageFile> g_imageFiles;\n// Why this thread's last read of the image failed (the reader's message and trace code), for FailDamagedGameFile.\nstatic thread_local std::string tl_imageReadError;\n\n"),
    ('src/hle/storage/dvd.cpp',
     '        RT_LOGF(RT_TAG_DVD, "ERROR: reading the game file: %s\\n", error.c_str());\n        failure = DvdReadContract::HostReadFailure::ShortRead;\n',
     '        RT_LOGF(RT_TAG_DVD, "ERROR: reading the game file: %s\\n", error.c_str());\n        tl_imageReadError = error;\n        failure = DvdReadContract::HostReadFailure::ShortRead;\n'),
    ('src/hle/storage/dvd.cpp',
     '\n// Read mode: opens the image at `path` and lists its files.\n',
     '\nstatic const fs::path& GetDvdRoot();\n\n// The game\'s bytes could not be read: the ISO or RVZ read in place is damaged or cut short there, or a file of\n// the unpacked game or of a patch is missing or shorter than listed. The game only retried, and the screen\n// froze (an Infinix X6728 read a damaged RVZ 44,042 times, 1.0.7). A note for the launcher, which tells the\n// player what to do (BASARA_DAMAGED_FILE_NOTE, DamagedFile.java), then the game ends.\n[[noreturn]] static void FailDamagedGameFile(const DVDFileEntry& entry, DvdReadContract::HostReadFailure failure) {\n    const bool image = FindImageFile(entry.hostPath) != nullptr;\n    const std::string error =\n        image && !tl_imageReadError.empty() ? tl_imageReadError : std::string(DvdReadContract::Describe(failure));\n    const std::string host = HostPathText(entry.hostPath);\n    RT_LOGF(RT_TAG_DVD, "ERROR: damaged game file %s (%s): %s\\n", entry.dvdPath.c_str(), host.c_str(), error.c_str());\n    if (const char* note = std::getenv("BASARA_DAMAGED_FILE_NOTE"); note != nullptr && note[0] != \'\\0\') {\n        if (std::FILE* out = std::fopen(note, "w")) {\n            std::fprintf(out, "file: %s\\nhost: %s\\nsource: %s\\nerror: %s\\n", entry.dvdPath.c_str(), host.c_str(),\n                         image ? "image" : "folder", error.c_str());\n            std::error_code ec;\n            const uintmax_t size = image ? fs::file_size(GetDvdRoot(), ec) : 0;\n            if (image && !ec) {\n                std::fprintf(out, "image size: %llu\\n", static_cast<unsigned long long>(size));\n            }\n            std::fclose(out);\n        }\n    }\n    FailDvd("damaged_game_file", "a game file is damaged", entry.dvdPath + ": " + error);\n}\n\n// Read mode: opens the image at `path` and lists its files.\n'),
    ('src/hle/storage/dvd.cpp',
     "            g_discImage->Files().size());\n}\n\nstatic const fs::path& GetDvdRoot();\n\n// The disc header's disc number and revision (sys/boot.bin bytes 6 and 7, from the image or the\n",
     "            g_discImage->Files().size());\n}\n\n// The disc header's disc number and revision (sys/boot.bin bytes 6 and 7, from the image or the\n"),
    ('src/hle/storage/dvd.cpp',
     '    if (!ReadEntryBytes(entry, uOffset, uLength, tempBuf, failure)) {\n        return DvdReadFatal(fileInfoPtr, HostPathText(entry.hostPath), offset, uLength,\n                            DvdReadContract::Describe(failure));\n    }\n',
     '    if (!ReadEntryBytes(entry, uOffset, uLength, tempBuf, failure)) {\n        ReportDvdReadError(HostPathText(entry.hostPath), offset, uLength, DvdReadContract::Describe(failure));\n        FailDamagedGameFile(entry, failure);\n    }\n'),
    ('src/hle/storage/dvd.cpp',
     '                                            failure)) {\n                bytesRead = DvdReadFatal(cmdBlockPtr, HostPathText(readInfo.entry->hostPath),\n                                         readInfo.fileOffset, readInfo.readLength,\n                                         DvdReadContract::Describe(failure));\n            } else {\n',
     '                                            failure)) {\n                ReportDvdReadError(HostPathText(readInfo.entry->hostPath), readInfo.fileOffset,\n                                   readInfo.readLength, DvdReadContract::Describe(failure));\n                FailDamagedGameFile(*readInfo.entry, failure);\n            } else {\n'),
    ('src/hle/storage/dvd.cpp',
     '                           readInfo.readLength, DvdReadContract::Describe(failure));\n        return finish(false);\n    }\n',
     '                           readInfo.readLength, DvdReadContract::Describe(failure));\n        FailDamagedGameFile(*readInfo.entry, failure);\n    }\n'),
    ('src/pgo_dump.cpp',
     '// counters every BASARA_PGO_DUMP seconds (30 by default) to <log or data dir>/libmain.profraw;\n// the counters are cumulative, so the last write holds the whole session.\n#if defined(MKW_PGO_GENERATE)\n',
     '// counters every BASARA_PGO_DUMP seconds (30 by default) to <log or data dir>/libmain.profraw;\n// the counters are cumulative, so the last write holds the whole session. Each write goes to a fresh .tmp that is\n// renamed over libmain.profraw: written in place, the profile runtime merged every write into the file (the default\n// %m merge mode stays on after set_filename), so a 23-minute run held 47 snapshots summed and the boot and menus\n// weighed ~47x the last minute (InitializeDataSections, once a start, read 664 in libmain_20261204-1054). The file\n// on the phone is then always one whole write, safe to pull at any time (found in the B2H session, 0c84315).\n#if defined(MKW_PGO_GENERATE)\n'),
    ('src/pgo_dump.cpp',
     '#include <chrono>\n#include <cstdlib>\n',
     '#include <chrono>\n#include <cstdio>\n#include <cstdlib>\n'),
    ('src/pgo_dump.cpp',
     '            static std::string path = std::string(dir ? dir : "/data/local/tmp") + "/libmain.profraw";\n            __llvm_profile_set_filename(path.c_str());\n            int seconds = 30;\n',
     '            static std::string path = std::string(dir ? dir : "/data/local/tmp") + "/libmain.profraw";\n            static std::string temp = path + ".tmp";\n            __llvm_profile_set_filename(temp.c_str());\n            int seconds = 30;\n'),
    ('src/pgo_dump.cpp',
     '                std::this_thread::sleep_for(std::chrono::seconds(seconds));\n                __llvm_profile_write_file();\n            }\n',
     '                std::this_thread::sleep_for(std::chrono::seconds(seconds));\n                std::remove(temp.c_str());\n                if (__llvm_profile_write_file() == 0) std::rename(temp.c_str(), path.c_str());\n            }\n'),
    # PC release: the first start asks for the game file itself (ISO, or RVZ with Zstandard or no
    # compression, read in place by dvd.cpp as the Android app's Read mode does) or the folder Dolphin's
    # Extract Entire Disc made; the Indonesian ISO of the web ISO patcher is such a file. The Basara 2
    # Heroes texts these replace are the ones u_clean renames, so its count there is 4 (the Linux ones).
    ('src/game_folder.cpp', r'''constexpr const wchar_t* kTitle = L"Sengoku Basara 2 Heroes";

constexpr const wchar_t* kSteps =
    L"This port runs your own copy of Sengoku Basara 3 Utage (Japan, S3HJ08). "
    L"Extract it once with Dolphin:\n\n"
    L"1. Open Dolphin on this computer and find Sengoku Basara 2 Heroes in the game list.\n"
    L"2. Right-click it, choose Properties, then the Filesystem tab.\n"
    L"3. Right-click the disc at the top and choose Extract Entire Disc, then pick an empty folder.\n"
    L"4. Click OK here and choose that folder. Keep it: the game reads it every time.\n\n"
    L"(Or put the extracted folder next to this "
    L"program and name it \"game\".)";
''', r'''constexpr const wchar_t* kTitle = L"SB3Utage";

// Yes / No / Cancel (MessageBoxW); Windows names the buttons in its own language (Ya / Tidak / Batal).
constexpr const wchar_t* kSteps =
    L"This port runs your own copy of Sengoku Basara 3 Utage (Japan, S3HJ08).\n\n"
    L"Yes: choose your game file, an .iso or an .rvz (Dolphin's RVZ with Zstandard or no "
    L"compression). The Indonesian ISO the SB3Utage ISO patcher makes from your game works too.\n\n"
    L"No: choose a folder Dolphin extracted the game to (right-click the game, Properties, "
    L"Filesystem, right-click the disc, Extract Entire Disc).\n\n"
    L"Keep it where it is: the game reads it every time. (Or put it next to this program as "
    L"game.iso, game.rvz or a folder named \"game\".)\n\n"
    L"Ya: pilih file game (.iso atau .rvz), termasuk ISO Indonesia dari patcher ISO SB3Utage. "
    L"Tidak: pilih folder hasil Extract Entire Disc di Dolphin. Jangan pindahkan file atau folder "
    L"itu setelah dipilih.";
'''),
    ('src/game_folder.cpp', r'''// The Windows folder picker; empty when cancelled.
fs::path PickFolder() {
    fs::path result;
    const HRESULT init = CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED | COINIT_DISABLE_OLE1DDE);
    IFileOpenDialog* dialog = nullptr;
    if (SUCCEEDED(CoCreateInstance(CLSID_FileOpenDialog, nullptr, CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&dialog)))) {
        DWORD options = 0;
        dialog->GetOptions(&options);
        dialog->SetOptions(options | FOS_PICKFOLDERS | FOS_FORCEFILESYSTEM | FOS_PATHMUSTEXIST);
        dialog->SetTitle(L"Choose the folder Dolphin extracted Sengoku Basara 2 Heroes to");
''', r'''// The Windows picker: the game file (.iso, .rvz), or with `folder` an extracted game's folder; empty
// when cancelled.
fs::path Pick(bool folder) {
    fs::path result;
    const HRESULT init = CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED | COINIT_DISABLE_OLE1DDE);
    IFileOpenDialog* dialog = nullptr;
    if (SUCCEEDED(CoCreateInstance(CLSID_FileOpenDialog, nullptr, CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&dialog)))) {
        DWORD options = 0;
        dialog->GetOptions(&options);
        if (folder) {
            dialog->SetOptions(options | FOS_PICKFOLDERS | FOS_FORCEFILESYSTEM | FOS_PATHMUSTEXIST);
            dialog->SetTitle(L"Choose the folder Dolphin extracted Sengoku Basara 3 Utage to");
        } else {
            static const COMDLG_FILTERSPEC kTypes[] = {
                {L"Wii disc image (*.iso, *.rvz)", L"*.iso;*.rvz"},
                {L"All files (*.*)", L"*.*"},
            };
            dialog->SetFileTypes(2, kTypes);
            dialog->SetOptions(options | FOS_FORCEFILESYSTEM | FOS_FILEMUSTEXIST | FOS_PATHMUSTEXIST);
            dialog->SetTitle(L"Choose your Sengoku Basara 3 Utage game file (.iso or .rvz)");
        }
'''),
    ('src/game_folder.cpp', r'''    // A "game" folder next to the program needs no questions, and wins over the saved folder: every
    // install shares Documents\BasaraSaveData, so this is how two installs play two games (say the
    // original and a mod), each with its own saves (nand_path.h keeps saves per game).
    if (const fs::path beside = Find(ProgramDirectory() / "game"); !beside.empty() && Problem(beside).empty()) {
''', r'''    // A "game" folder next to the program (or the game file there, as game.iso or game.rvz) needs no
    // questions, and wins over the saved one: every install shares Documents\SB3Utage, so this is how
    // two installs play two games (say the original and a mod), each extracted game with its own saves
    // (nand_path.h).
    for (const char* name : {"game", "game.iso", "game.rvz"}) {
        const fs::path beside = Find(ProgramDirectory() / name);
        if (beside.empty() || !Problem(beside).empty()) {
            continue;
        }
'''),
    ('src/game_folder.cpp', r'''    for (;;) {
        if (MessageBoxW(nullptr, message.c_str(), kTitle, MB_OKCANCEL | MB_ICONINFORMATION) != IDOK) {
            return false;
        }
        const fs::path picked = PickFolder();
''', r'''    for (;;) {
        // Yes: the game file, No: an extracted folder, Cancel: quit.
        const int answer = MessageBoxW(nullptr, message.c_str(), kTitle, MB_YESNOCANCEL | MB_ICONINFORMATION);
        if (answer != IDYES && answer != IDNO) {
            return false;
        }
        const fs::path picked = Pick(answer == IDNO);
'''),
    # PC release: Documents\SB3Utage, not Documents\BasaraSaveData: the Basara 2 Heroes port's Windows
    # build keeps its settings there, and its Config.toml names that game (the two would keep asking for
    # each other's disc). Only an earlier SB3Utage's portable UserData is taken over, never another
    # port's (NSMBW, Basara 2 Heroes, %LOCALAPPDATA%\WiiCompiled).
    ('include/runtime_config.h', r'''// NSMBW: on Windows the settings (with the game folder), saves and caches live in
// Documents\BasaraSaveData, so a new version extracted anywhere carries on where the last left off.
inline constexpr const wchar_t* kDocumentsDataDirectoryName = L"BasaraSaveData";

// The first start with an empty BasaraSaveData takes over the newest earlier data: a portable
// UserData beside this executable or beside another version's NSMBW.exe in the folder above it
// (each release extracts to its own NSMBW-x.y.z-windows-x64 folder), or %LOCALAPPDATA%\WiiCompiled.
// Logs stay behind.
inline void AdoptEarlierUserData(const std::filesystem::path& target) {
    std::error_code ec;
    if (std::filesystem::exists(target / kConfigFileName, ec)) {
        return;
    }
    std::vector<std::filesystem::path> candidates;
    if (const auto executableDirectory = ExecutableDirectory()) {
        candidates.push_back(*executableDirectory / kPortableUserDataDirectoryName);
        const auto parent = executableDirectory->parent_path();
        for (std::filesystem::directory_iterator it(parent, ec), end; !ec && it != end; it.increment(ec)) {
            if (it->is_directory(ec) && it->path() != *executableDirectory) {
                candidates.push_back(it->path() / kPortableUserDataDirectoryName);
            }
        }
    }
    PWSTR localPath = nullptr;
    if (SUCCEEDED(SHGetKnownFolderPath(FOLDERID_LocalAppData, 0, nullptr, &localPath)) && localPath) {
        candidates.push_back(std::filesystem::path(localPath) / kApplicationDirectoryName);
        CoTaskMemFree(localPath);
    }
''', r'''// On Windows the settings (with the game file or folder), saves and caches live in Documents\SB3Utage,
// so a new version extracted anywhere carries on where the last left off. Not Documents\BasaraSaveData:
// the Basara 2 Heroes port's Windows build keeps its own settings there.
inline constexpr const wchar_t* kDocumentsDataDirectoryName = L"SB3Utage";

// The first start with an empty Documents\SB3Utage takes over the newest earlier data: a portable
// UserData beside this executable or beside another SB3Utage version in the folder above it (each
// release extracts to its own SB3Utage-x.y.z-windows-x64 folder). Other ports' data (NSMBW, Basara 2
// Heroes, %LOCALAPPDATA%\WiiCompiled) is left alone. Logs stay behind.
inline void AdoptEarlierUserData(const std::filesystem::path& target) {
    std::error_code ec;
    if (std::filesystem::exists(target / kConfigFileName, ec)) {
        return;
    }
    // A folder whose name starts with SB3Utage, in any case.
    const auto isSb3Utage = [](const std::filesystem::path& path) {
        const std::wstring name = path.filename().wstring();
        constexpr std::wstring_view kPrefix = L"sb3utage";
        if (name.size() < kPrefix.size()) {
            return false;
        }
        for (size_t i = 0; i < kPrefix.size(); ++i) {
            wchar_t c = name[i];
            if (c >= L'A' && c <= L'Z') {
                c = static_cast<wchar_t>(c - L'A' + L'a');
            }
            if (c != kPrefix[i]) {
                return false;
            }
        }
        return true;
    };
    std::vector<std::filesystem::path> candidates;
    if (const auto executableDirectory = ExecutableDirectory()) {
        candidates.push_back(*executableDirectory / kPortableUserDataDirectoryName);
        const auto parent = executableDirectory->parent_path();
        for (std::filesystem::directory_iterator it(parent, ec), end; !ec && it != end; it.increment(ec)) {
            if (it->is_directory(ec) && it->path() != *executableDirectory && isSb3Utage(it->path())) {
                candidates.push_back(it->path() / kPortableUserDataDirectoryName);
            }
        }
    }
'''),
    # PC release: Discord Rich Presence off unless the player turns it on and names an application. The
    # default ID was the Basara 2 Heroes port's application, which a PC with Discord running would have
    # shown. (The Android app writes [discord] enabled = false itself.)
    ('include/runtime_config.h', r'''              "# to WiiCompiled's Discord application ID for basic base-game presence.\n"
              "enabled = true\n"
''', r'''              "# to a Discord application ID of your own to show it (SB3Utage has none yet).\n"
              "enabled = false\n"
'''),
    ('include/runtime_config.h', r'''inline bool DiscordPresenceEnabled(bool fallback = true) {
    return Get().discordPresenceEnabled.value_or(fallback);
}

inline std::string DiscordClientId(std::string fallback = "1543984562369990706") {
''', r'''inline bool DiscordPresenceEnabled(bool fallback = false) {
    return Get().discordPresenceEnabled.value_or(fallback);
}

// No default application: "1543984562369990706" was the Basara 2 Heroes port's.
inline std::string DiscordClientId(std::string fallback = "") {
'''),
    # PC release: the fatal error box with the app's name and where its logs are (Android unchanged).
    ('src/main.cpp', r'''        message.append("\n\nSee the WiiCompiled Logs folder for the full diagnostic.");
#if defined(_WIN32)
        ::MessageBoxA(nullptr, message.c_str(), "WiiCompiled - Fatal Error",
''', r'''#if defined(_WIN32)
        message.append("\n\nThe full diagnostic is in the newest folder of Documents\\SB3Utage\\Logs "
                       "(UserData\\Logs beside the program in a portable install): send it with the report.");
        ::MessageBoxA(nullptr, message.c_str(), "SB3Utage - Fatal Error",
'''),
    ('src/main.cpp', r'''#else
        // The console keeps the diagnostic; a Linux desktop also gets a dialog (SDL's, through X11,
''', r'''#else
        message.append("\n\nSee the WiiCompiled Logs folder for the full diagnostic.");
        // The console keeps the diagnostic; a Linux desktop also gets a dialog (SDL's, through X11,
'''),
    # PC release (pc_menu.cpp): the in-game menu with cheats, save states and pause for the Windows build. The F10
    # bar's Menu item, its events (F9, F1-F5, F6, F12, a gamepad's Guide), its drawing, the game's controls off while
    # it is open; the game held at its frame head while it is open, that time skipped as an Android pause is.
    ('src/settings_overlay.cpp',
     '#include "guest_profiler.h"\n',
     '#include "guest_profiler.h"\n#include "pc_menu.h"\n'),
    ('src/settings_overlay.cpp',
     '                         g_exitPromptOpen || g_topBarVisible || StartupScreenVisible();\n',
     '                         g_exitPromptOpen || g_topBarVisible || StartupScreenVisible() ||\n                         PcMenu::BlocksGameInput();\n'),
    ('src/settings_overlay.cpp',
     '        !g_topBarVisible && Clock::now() - g_lastMouseActivity >= kCursorAutoHideDelay;\n',
     '        !g_topBarVisible && !PcMenu::WantsCursor() && Clock::now() - g_lastMouseActivity >= kCursorAutoHideDelay;\n'),
    ('src/settings_overlay.cpp',
     "        // F7 / F8: the battle camera closer / farther (cheats.cpp, steps of Android's Camera Distance).\n",
     "        // PC: the menu (F9, a gamepad's Guide button), save state keys (F1-F5), pause (F6), screenshot (F12).\n        if (!g_rebind.active) PcMenu::HandleEvent(ev->sdl);\n        // F7 / F8: the battle camera closer / farther (cheats.cpp, steps of Android's Camera Distance).\n"),
    ('src/settings_overlay.cpp',
     '    DrawTopBar();\n    DrawExitPrompt();\n',
     '    DrawTopBar();\n    PcMenu::Draw();  // PC: cheats, save states, pause (pc_menu.cpp)\n    DrawExitPrompt();\n'),
    ('src/settings_overlay.cpp',
     '    const ImGuiStyle& style = ImGui::GetStyle();\n    const float hideWidth = ImGui::CalcTextSize("Hide (F10)").x + style.FramePadding.x * 2.0f;\n',
     '    // PC: cheats, save states and the game\'s settings (pc_menu.cpp), F9 as well.\n    if (ImGui::MenuItem("Menu (F9)")) {\n        SetTopBarVisible(false);\n        PcMenu::Open();\n    }\n\n    const ImGuiStyle& style = ImGui::GetStyle();\n    const float hideWidth = ImGui::CalcTextSize("Hide (F10)").x + style.FramePadding.x * 2.0f;\n'),
    ('src/hle/basara_frameskip.cpp',
     'void SaveState_FrameHead(CpuContext* ctx);  // savestate.cpp: a queued save or load, else nothing\nextern "C" void UtageFpsApply_HLE(CpuContext* ctx) {\n    if (ctx->lr == 0x800CC6D4u) SaveState_FrameHead(ctx);\n',
     'namespace PcMenu {\nvoid FrameHead(CpuContext* ctx);  // pc_menu.cpp: the PC menu holds the game here while it is open\n}\nvoid SaveState_FrameHead(CpuContext* ctx);  // savestate.cpp: a queued save or load, else nothing\nextern "C" void UtageFpsApply_HLE(CpuContext* ctx) {\n    if (ctx->lr == 0x800CC6D4u) PcMenu::FrameHead(ctx);\n    if (ctx->lr == 0x800CC6D4u) SaveState_FrameHead(ctx);\n'),
    ('src/host_suspend.h',
     "// Total time the game has spent paused: subtracted from the guest's time base.\nuint64_t PausedNanoseconds();\n",
     "// Total time the game has spent paused: subtracted from the guest's time base.\nuint64_t PausedNanoseconds();\n\n// The PC menu (pc_menu.cpp) holding the game at its frame head: that time is skipped as a pause's is (the\n// guest's time base, and the retrace clock at the next retrace). Any thread.\nvoid AddPausedNanoseconds(uint64_t ns);\n"),
    ('src/host_suspend.cpp',
     'std::atomic<uint64_t> g_pausedNs{0};\n',
     "std::atomic<uint64_t> g_pausedNs{0};\nstd::atomic<uint64_t> g_retraceSkipNs{0};  // AddPausedNanoseconds' time, for the next retrace to skip\n"),
    ('src/host_suspend.cpp',
     '    if (g_state == State::Running && !g_pauseRequested.load(std::memory_order_acquire)) {\n        return 0;\n    }\n    // The guest code called from here can poll VI again: that nested retrace is left alone.\n',
     "    if (g_state == State::Running && !g_pauseRequested.load(std::memory_order_acquire)) {\n        // The PC menu's hold (AddPausedNanoseconds) is skipped as a pause's time is.\n        return g_retraceSkipNs.load(std::memory_order_relaxed) != 0 ? g_retraceSkipNs.exchange(0) : 0;\n    }\n    // The guest code called from here can poll VI again: that nested retrace is left alone.\n"),
    ('src/host_suspend.cpp',
     'uint64_t PausedNanoseconds() {\n    return g_pausedNs.load(std::memory_order_acquire);\n}\n',
     'uint64_t PausedNanoseconds() {\n    return g_pausedNs.load(std::memory_order_acquire);\n}\n\nvoid AddPausedNanoseconds(uint64_t ns) {\n    g_pausedNs.fetch_add(ns, std::memory_order_acq_rel);\n    g_retraceSkipNs.fetch_add(ns, std::memory_order_relaxed);\n}\n'),
]


# Investigation-only entries (logs, traces, dumps, the scheduler loggers): left out unless U_DIAG=1,
# since they cost frame time. Recognised by what they add.
DIAG_MARKERS = ('Utage diagnostic', 'UtageTrace', 'g_utageTraceFrame', 'UtagePixDiag', 'UtageTevDiag',
                'UtageLcDiag', 'UtageDlDiag', 'UtageQuadDiag', 'g_utageSchedRaise', 'UtageLogHostBacktrace',
                'prevFrames', '[sched] host bt')


def is_diag(new):
    return any(m in new for m in DIAG_MARKERS)


def main():
    import os
    diag = os.environ.get('U_DIAG') == '1'
    by_file = {}
    skipped = 0
    for name, old, new in FIXES:
        # U_MEMDUMP=1: only the memory snapshot hook (u-shots "SEC:dump"), for a PC investigation build.
        if not diag and is_diag(new) and not (os.environ.get('U_MEMDUMP') == '1' and 'memdump.req' in new):
            skipped += 1
            if os.environ.get('U_DIAG_LIST') == '1':
                print('  skip %s: %s' % (name, new.strip().splitlines()[0][:90]))
            continue
        by_file.setdefault(name, []).append((old, new))
    for name, pairs in by_file.items():
        f = RT / name
        s = f.read_text(encoding='utf-8')
        for old, new in pairs:
            if old not in s:
                sys.exit('u_manual: not found in %s: %s' % (name, old[:70]))
            s = s.replace(old, new)
        f.write_text(s, encoding='utf-8', newline='\n')
    print('u_manual: %d fixes in %d files%s' % (len(FIXES) - skipped, len(by_file),
                                                '' if diag else ' (%d diagnostic entries left out; U_DIAG=1 adds them)' % skipped))


if __name__ == '__main__':
    main()
