// utage_roster_state.inc - part of utage_roster.cpp (inside its unnamed namespace).
// Save states and the roster (2026-12-23). A state is the console's memory; the roster also keeps things on the host: who is
// picked, whose records sit in a base's place, the references and blocks it holds, everything about a fighter in battle. After
// a load all of that spoke of a memory that is gone: a spawn wrote its position into whatever lay at the old address (a
// crash: a rain position in a model's part list), the fighter "gone" with the load had its packs released and its
// blocks freed in the loaded memory (the game's heap damaged), files "laid back" that were never laid over.
// So the state carries a section "ROST" with the roster's side as of the save, and a load puts exactly that back: every guest
// address in it belongs to the memory it came with. Rules: (1) nothing from before a load is used, released or freed after it;
// (2) nothing is written to the side file (roster_h.bin) from a memory without the section; (3) a fighter in battle needs the
// same package and the same layout of these structs (CarryShape), else the load is refused before the memory is touched;
// (4) without extra characters no section is written: such a state stays byte-equal, and older apps skip an unknown section.
// Version 2 = 1 with the own records of two characters of one general (g_own), written only while they play together: an older
// app refuses such a state instead of losing their progress.
// Version 3 = 1 and 4 = 2 with a made character's pieces in memory under names of his own (GivenInMemory): the same bytes in the
// section, but an older app would ask for those pieces by the general's name and find nothing, so it has to refuse the state.
constexpr uint32_t kCarryVersion = 1u, kCarryVersionOwn = 2u, kCarryGiven = 2u;
constexpr uint32_t kCarryNewest = kCarryVersionOwn + kCarryGiven;
constexpr bool CarriesOwn(uint32_t version) { return version == kCarryVersionOwn || version == kCarryVersionOwn + kCarryGiven; }
// Behind everything else, only when something is in it: what running shells left (utage_roster_shell.inc) and PhaseMore. An older
// app doesn't look there: it has no such words either.
constexpr uint32_t kCarryLeft = 0x4C656674u;  // "Left"
constexpr uint32_t kCarryYd = 0x59644C76u;    // "YdLv": g_yd (utage_yd_live.inc), behind that one

struct CarryOut {
    std::vector<uint8_t>& d;
    static constexpr bool kIn = false;
    void Raw(void* p, size_t n) {
        const uint8_t* b = static_cast<const uint8_t*>(p);
        d.insert(d.end(), b, b + n);
    }
    bool ok = true;
};
struct CarryIn {
    const uint8_t* p = nullptr;
    size_t n = 0, at = 0;
    static constexpr bool kIn = true;
    bool ok = true;
    void Raw(void* to, size_t size) {
        if (!ok || size > n - at) {
            ok = false;
            return;
        }
        std::memcpy(to, p + at, size);
        at += size;
    }
};
template <class A, class... T>
void Pods(A& a, T&... x) {
    static_assert(((std::is_trivially_copyable_v<T> && !std::is_pointer_v<std::remove_all_extents_t<T>>) && ...));
    (a.Raw(&x, sizeof(x)), ...);
}
template <class A>
uint32_t Count32(A& a, size_t now, uint32_t most) {
    uint32_t n = static_cast<uint32_t>(now);
    Pods(a, n);
    if (n > most) a.ok = false;
    return a.ok ? n : 0u;
}
template <class A>
void Text(A& a, std::string& s) {
    const uint32_t n = Count32(a, s.size(), 4096u);
    if constexpr (A::kIn) s.assign(n, '\0');
    if (n != 0) a.Raw(s.data(), n);
}
template <class A, class T>
void List(A& a, std::vector<T>& v, uint32_t most = 65536u) {
    const uint32_t n = Count32(a, v.size(), most);
    if constexpr (A::kIn) v.assign(n, T{});
    for (T& x : v) Pods(a, x);
}

// The moveset's pieces the host side points to, in a fixed order (the same package gives the same list).
struct Specs {
    std::vector<const MoveEffect*> fx;
    std::vector<const MoveShell*> sh;
    std::vector<const ScreenFilter*> fl;
    std::vector<const MoveState*> st;
};
Specs SpecsOf(const Moveset& m) {
    Specs s;
    auto fx = [&](const std::vector<MoveEffect>& v) { for (const MoveEffect& e : v) s.fx.push_back(&e); };
    auto sh = [&](const std::vector<MoveShell>& v) { for (const MoveShell& e : v) s.sh.push_back(&e); };
    for (const auto& [action, st] : m.states) {
        s.st.push_back(&st);
        s.fl.push_back(&st.filter);
        fx(st.chargeStages.look);
        s.fx.push_back(&st.field.look);
        for (const MovePhase& ph : st.phases) {
            fx(ph.effects);
            sh(ph.shells);
            s.fx.push_back(&ph.shieldFlash);
        }
    }
    fx(m.bitEffects);
    fx(m.warmEffects);
    for (const auto& w : m.weaponLooks) s.fx.push_back(&w.fx);
    for (const auto& b : m.bitEvents) {
        s.fx.push_back(&b.fx);
        s.sh.push_back(&b.shell);
    }
    for (const auto& t : m.timeStops) s.fx.push_back(&t.fx);
    for (const auto& o : m.modes) {
        for (const MoveEffect* e : {&o.cue, &o.startFx, &o.endFx, &o.levelCue}) s.fx.push_back(e);
        fx(o.moreCues);
        s.fl.push_back(&o.filter);
    }
    for (const auto& r : m.modeRolls) {
        s.fx.push_back(&r.spin);
        fx(r.win);
        fx(r.lose);
    }
    s.fx.push_back(&m.speedLevel.upFx);
    s.fx.push_back(&m.speedLevel.downFx);
    sh(m.speedLevel.bursts);
    s.fx.push_back(&m.phantom.look);
    if (m.worn != nullptr) {  // with his own item worn he runs on those; behind the others, so a state from before still fits
        const Specs w = SpecsOf(*m.worn);
        s.fx.insert(s.fx.end(), w.fx.begin(), w.fx.end());
        s.sh.insert(s.sh.end(), w.sh.begin(), w.sh.end());
        s.fl.insert(s.fl.end(), w.fl.begin(), w.fl.end());
        s.st.insert(s.st.end(), w.st.begin(), w.st.end());
    }
    return s;
}
int g_specsLost = 0;
template <class A, class T>
void Spec(A& a, const std::vector<const T*>& all, const T*& p) {
    int32_t i = -1;
    if constexpr (!A::kIn) {
        const auto it = std::find(all.begin(), all.end(), p);
        if (it != all.end()) i = static_cast<int32_t>(it - all.begin());
        if (p != nullptr && i < 0) ++g_specsLost;
    }
    Pods(a, i);
    if constexpr (A::kIn) p = i >= 0 && static_cast<size_t>(i) < all.size() ? all[static_cast<size_t>(i)] : nullptr;
}

// A member added to RosterObject or to one of the structs carried by hand has to go into CarryObject too: these stop the build
// when a number of members changed.
[[maybe_unused]] void CarryMembers(const RosterObject& o) {
    const auto& [m0, m1, m2, m3, m4, m5, m6, m7, m8, m9, m10, m11, m12, m13, m14, m15, m16, m17, m18, m19, m20,
                 m21, m22, m23, m24, m25, m26, m27, m28, m29, m30, m31, m32, m33, m34, m35, m36, m37, m38, m39,
                 m40, m41, m42, m43, m44, m45, m46, m47, m48, m49, m50, m51, m52, m53, m54, m55, m56, m57, m58,
                 m59, m60, m61, m62, m63, m64, m65, m66, m67, m68, m69, m70, m71, m72, m73, m74, m75, m76, m77,
                 m78, m79, m80, m81, m82, m83, m84, m85, m86, m87, m88, m89, m90, m91, m92, m93, m94, m95, m96,
                 m97, m98, m99, m100, m101, m102, m103, m104, m105, m106, m107, m108, m109, m110, m111, m112,
                 m113, m114, m115, m116, m117, m118, m119, m120, m121, m122, m123, m124, m125, m126, m127,
                 m128, m129, m130, m131, m132, m133, m134, m135, m136, m137, m138, m139, m140, m141, m142,
                 m143, m144, m145, m146, m147, m148, m149, m150, m151, m152, m153, m154, m155, m156, m157,
                 m158, m159, m160, m161, m162, m163, m164, m165, m166, m167, m168, m169, m170, m171, m172,
                 m173, m174, m175, m176, m177, m178, m179, m180, m181, m182, m183, m184, m185, m186, m187,
                 m188, m189, m190, m191, m192, m193, m194, m195, m196, m197, m198, m199, m200, m201, m202,
                 m203, m204, m205, m206, m207, m208, m209, m210, m211, m212, m213, m214, m215, m216, m217,
                 m218, m219, m220, m221, m222, m223, m224, m225, m226, m227, m228, m229, m230, m231, m232,
                 m233, m234, m235, m236, m237, m238, m239, m240, m241, m242, m243, m244, m245, m246, m247,
                 m248, m249, m250, m251, m252, m253, m254, m255, m256, m257, m258, m259] = o;
    static_cast<void>(m0);
}

[[maybe_unused]] void CarryMembers(const RosterObject::BoundEffect& o) {
    const auto& [m0, m1, m2, m3, m4, m5] = o;
    static_cast<void>(m0);
}

[[maybe_unused]] void CarryMembers(const RosterObject::SpinEffect& o) {
    const auto& [m0, m1, m2, m3, m4, m5, m6, m7, m8, m9, m10] = o;
    static_cast<void>(m0);
}

[[maybe_unused]] void CarryMembers(const RosterObject::FilterRun& o) {
    const auto& [m0, m1, m2, m3, m4] = o;
    static_cast<void>(m0);
}

[[maybe_unused]] void CarryMembers(const RosterObject::LiveShell& o) {
    const auto& [m0, m1, m2, m3, m4, m5, m6, m7, m8, m9, m10, m11] = o;
    static_cast<void>(m0);
}

[[maybe_unused]] void CarryMembers(const RosterObject::Emitter& o) {
    const auto& [m0, m1, m2, m3, m4, m5, m6, m7, m8] = o;
    static_cast<void>(m0);
}

[[maybe_unused]] void CarryMembers(const RosterObject::ScreenRun& o) {
    const auto& [m0, m1, m2, m3, m4, m5, m6, m7, m8, m9, m10] = o;
    static_cast<void>(m0);
}
// A fighter in battle. Everything but what follows from the character (ResolveSlots) and pointers into the moveset.
template <class A>
void CarryObject(A& a, RosterObject& o, const Moveset& m) {
    const Specs s = SpecsOf(m);
    Pods(a,
          o.actor, o.hostVtable, o.ownVtable, o.rowMem, o.statesSeen, o.tracedMotion, o.tracedBanks, o.info, o.vitals,
          o.afterOn, o.heroSeLeft, o.heroSeFirst, o.rows, o.emptyRow, o.zab, o.zabNext, o.ougiHeld, o.ougiMuted, o.phase,
          o.loopsLeft, o.rulePlays, o.rulePressCount, o.artRepeats, o.sideChosen, o.sideLast, o.sideCount, o.layerOn,
          o.layerMotionNow, o.layerState, o.lastNativeAction, o.lastNativeFrame, o.lastState, o.lastMotion,
          o.lastGauge, o.lastDrive, o.savedMask, o.drivePose, o.maskLogged, o.artHitBits, o.artHostSaved,
          o.artHitLogs, o.carrierKills, o.gatedEffects, o.zabArc, o.zabList, o.zabCam, o.zabOwned, o.phaseFired,
          o.heldRun, o.chargeL0, o.shieldLeft, o.shieldFull, o.speedClock, o.shieldHp, o.shieldFrameNo, o.shieldHit,
          o.shieldHitDmg, o.marks, o.markSelf, o.markSelfWait, o.pendingMark, o.pendingHero, o.detonated,
          o.gaugeFired, o.struckFrame, o.bitEffect.first, o.weaponLook, o.weaponLookWait, o.timed, o.clocked, o.warmed,
          o.warmFrame, o.updatedAt, o.spinOff, o.fieldAction, o.fieldEff, o.fieldScale, o.fieldGrown, o.roll,
          o.phaseEntered, o.filterEntry, o.lightAction, o.lightEndFade, o.envOn, o.envEndFade, o.lightTail,
          o.fieldEntry, o.lightEntry, o.anchorSet, o.anchorPos, o.anchorQuat, o.cameraMark, o.cameraFrames,
          o.cameraSeen, o.cameraStart, o.cameraHold, o.cameraYaw, o.cameraCue, o.cameraOut, o.cameraBack, o.cameraLast,
          o.cameraLogged, o.shellFired, o.shellVtable, o.hitsLanded, o.phaseHits, o.heroGauge, o.heroTime,
          o.heroNoGain, o.heroLevel, o.heroOn, o.heroTested, o.heroHitsSeen, o.heroCue, o.heroLastState, o.speedLevel,
          o.fxLook, o.criticalAdd, o.criticalSeen, o.levelUp, o.levelDown, o.motionRim, o.motionRimLayer,
          o.motionRimBit, o.motionRimAge, o.motionRimOut, o.motionRimFrame, o.motionRimNow, o.levelRimAge,
          o.levelRimUp, o.levelStepAt, o.stateNow, o.stateBefore, o.stateAge, o.heldStep, o.levelRose,
          o.levelRoseBefore, o.prevHeld, o.heldEdge, o.quietFrames, o.quietBefore, o.heldFor, o.wallTime,
          o.lastMovePos, o.lastMoveSet, o.jumpActive, o.jumpedAt, o.landFrame, o.airFrames, o.airPeak, o.airGravity,
          o.jumpState, o.introStill, o.introFrame, o.weaponLogged, o.weaponMissLogged, o.weaponTraced,
          o.weaponTraceLeft, o.wepPacks, o.wepBodyPack, o.showWeaponMask, o.showWeaponWas, o.showWeaponNow,
          o.artWeaponsIdle, o.artWeaponsOn, o.artWeaponsStep, o.artWeaponsPhase, o.artWeaponsFired, o.artWeaponsBit,
          o.formsStarted, o.modes.first, o.modeFiredAt, o.oppHp, o.oppHpLogged, o.oppInfo, o.oppHpSet, o.oppHit,
          o.oppHitMax, o.dealt, o.dealtUnits, o.dealtKills, o.dealtState, o.dealtLogs, o.lastG2, o.evPrev, o.target,
          o.targetInfo, o.targetState, o.targetSpeed, o.warpDoneAt, o.releaseDoneAt, o.relActor, o.relInfo, o.relHp,
          o.relWatchUntil, o.zones, o.seekDoneAt, o.healDoneAt, o.selfDamageAt, o.qte, o.screenFired, o.rng,
          o.entryAction, o.entryPhase, o.stateStarting, o.techArmedAt, o.heroPauseAt, o.techOn, o.techAction,
          o.airHitsLogged, o.linkState, o.linkMotion, o.linkHeldRun, o.chargeState, o.chargeStage, o.chargeHeld,
          o.charging, o.chargeLook, o.slowed, o.nSlowed, o.slowState, o.stop, o.stopHits, o.stopHitState, o.phantom,
          o.speedSet, o.presses, o.mashLeft, o.mashMaxLeft, o.mashCheckLeft, o.mashPending, o.clockPhase,
          o.clockAction, o.releasedAt, o.phaseFrame, o.heldRate, o.heldRateFrame, o.speedBase, o.timeLeft,
          o.moveSpeed, o.moveIdle, o.lastOnFrame, o.runOnFrame, o.runOnDue, o.stateTimer, o.latchedOn);
    Spec(a, s.st, o.markState);
    for (auto& b : o.bound) {
        Pods(a, b.eff, b.until, b.phase, b.state, b.hard);
        Spec(a, s.fx, b.spec);
    }
    for (auto& p : o.spins) {
        Pods(a, p.eff, p.state, p.axis, p.end, p.left, p.hard, p.keep, p.speed, p.angle, p.base);
        const uint32_t n = Count32(a, p.stop.size(), 256u);
        if constexpr (A::kIn) p.stop.assign(n, {});
        for (auto& [at, to] : p.stop) Pods(a, at, to);
    }
    Pods(a, o.filter.obj, o.filter.t, o.filter.ending, o.filter.seen);
    Spec(a, s.fl, o.filter.spec);
    for (auto& l : o.shells) {
        Pods(a, l.shell, l.vel, l.t, l.hero, l.q0, l.angle, l.spinSpeed, l.life, l.floor, l.carry, l.ending);
        Spec(a, s.sh, l.spec);
        if constexpr (A::kIn) if (l.spec == nullptr) l = {};
    }
    for (auto& e : o.emitters) {
        Pods(a, e.t, e.total, e.wait, e.carry, e.fired, e.center, e.ground, e.state);
        Spec(a, s.sh, e.spec);
    }
    for (auto& c : o.screens) {
        Pods(a, c.on, c.split, c.overHud, c.part, c.delay, c.age, c.hold, c.until, c.phase, c.state);
        Text(a, c.clip);
    }
    List(a, o.mefSaved, 4096u);
    std::vector<std::pair<uint32_t, uint32_t>> hp(o.enemyHp.begin(), o.enemyHp.end());
    const uint32_t n = Count32(a, hp.size(), 65536u);
    if constexpr (A::kIn) hp.assign(n, {});
    for (auto& [enemy, value] : hp) Pods(a, enemy, value);
    if constexpr (A::kIn) o.enemyHp = {hp.begin(), hp.end()};
    if (m.bitEffects.size() > std::size(o.bitEffect.first)) Pods(a, o.bitEffect.more);  // Grown
    if (m.modes.size() > std::size(o.modes.first)) Pods(a, o.modes.more);
    if (!m.weaponHide.empty()) Pods(a, o.hiddenParts);  // only with weapon_hide, so nobody else's state changes
}

// A character's references and blocks in guest memory.
template <class A>
void CarryCharacter(A& a, Character& c) {
    Pods(a, c.uiArchive, c.face, c.portraitArchive, c.cg, c.name, c.army, c.kamon, c.param, c.cpName, c.cpFaceMsg, c.cpFace,
         c.name128, c.cpNameArmy, c.evp, c.wep, c.portraitUse, c.portraitFailed, c.weaponCopy, c.weaponLogged);
    Text(a, c.weaponName);
}
template <class A>
void CarrySelect(A& a, SelectState& s) {
    Pods(a, s.logic, s.view, s.page, s.focus, s.shownPage, s.lastShown, s.lastCell, s.lastSlotState, s.twoPlayers, s.latched,
         s.latchedBase, s.decided, s.framesApart, s.saved, s.paneTex, s.paneUv, s.newVis, s.titleTried, s.titleArchive, s.titleTex,
         s.titleData, s.questSaved, s.questTex, s.questUv);
    Text(a, s.titleDrawn);
}

// The byte sizes of the parts that are kept word for word: another layout (another app version) is not read.
// The sizes don't show a field that means something else at the same size: raise the number then.
constexpr uint64_t kCarryLayout = 1u;
uint64_t CarryShape(bool battle) {
    static const std::pair<uint64_t, uint64_t> s_shape = [] {
        std::vector<uint8_t> d;
        CarryOut out{d};
        Character c;
        SelectState sel;
        CarryCharacter(out, c);
        const size_t ch = d.size();
        CarrySelect(out, sel);
        Pods(out, g_ownUi[0], g_results, g_briefs);
        const size_t ui = d.size();
        auto o = std::make_unique<RosterObject>();
        CarryObject(out, *o, Moveset{});
        const size_t ob = d.size();
        Pods(out, g_trackedShells, g_weaponNumbers, g_turns, g_heapLows, g_gameClock);
        return std::pair<uint64_t, uint64_t>{kCarryLayout << 56 | uint64_t(ch) << 32 | ui, kCarryLayout << 56 | uint64_t(ob - ui) << 32 | (d.size() - ob)};
    }();
    return battle ? s_shape.second : s_shape.first;
}

// The whole roster side. Character numbers in it are those of the writer: `map` turns them into ours (-1 not installed).
struct CarryKeys {
    std::vector<std::string> key;
    std::vector<uint64_t> print;
    std::vector<int> map;
    int Of(int n) const { return n >= 0 && static_cast<size_t>(n) < map.size() ? map[static_cast<size_t>(n)] : -1; }
};
template <class A>
void CarryHead(A& a, uint32_t& version, CarryKeys& k, uint64_t shape[2]) {
    Pods(a, version);
    if (version < kCarryVersion || version > kCarryNewest) a.ok = false;
    const uint32_t n = Count32(a, k.key.size(), 1024u);
    if constexpr (A::kIn) {
        k.key.assign(n, {});
        k.print.assign(n, 0);
    }
    for (uint32_t i = 0; i < n && a.ok; ++i) {
        Text(a, k.key[i]);
        Pods(a, k.print[i]);
        if constexpr (A::kIn) {
            const auto it = std::find_if(g_chars.begin(), g_chars.end(), [&](const Character& c) { return c.key == k.key[i]; });
            k.map.push_back(it != g_chars.end() ? static_cast<int>(it - g_chars.begin()) : -1);
        }
    }
    a.Raw(shape, 2 * sizeof(uint64_t));
}
struct CarryPicks {  // who is picked, and whose records sit in a base's place (read by every version)
    int pick[2] = {-1, -1}, held[2] = {-1, -1}, join = -1, costume[2] = {-1, -1};
    bool satOut = false, missionSeen = false, topWasTitle = true;
    uint32_t frame = 0;
    std::vector<Stash> stash;
    int fighter[2] = {-1, -1};  // the characters that stand in the battle
    OwnRecords own;
};
template <class A>
void CarryPick(A& a, CarryPicks& p, uint32_t version) {
    Pods(a, p.pick, p.held, p.join, p.costume, p.satOut, p.missionSeen, p.topWasTitle, p.frame, p.fighter);
    const uint32_t n = Count32(a, p.stash.size(), 8u);
    if constexpr (A::kIn) p.stash.assign(n, {});
    auto one = [&](Stash& s) {
        Pods(a, s.n, s.base, s.levelShown, s.realLevelExp);
        List(a, s.records);
        List(a, s.bits);
        if (s.records.size() != RecordBytes() || s.bits.size() != BitCount()) a.ok = false;
    };
    for (Stash& s : p.stash) {
        one(s);
        if (s.base < 0 || s.base >= kBaseCount) a.ok = false;
    }
    if (!CarriesOwn(version)) return;
    Pods(a, p.own.base, p.own.working);
    for (Stash* s : {&p.own.of[0], &p.own.of[1], &p.own.still}) one(*s);
    if (p.own.base < 0 || p.own.base >= kBaseCount) a.ok = false;
}

// ---- the save ----
// At the frame head, before the memory is taken: what the roster changes for part of a frame is put back (FrameHead does the
// same a moment later).
void CarryBeforeSave() {
    if (!g_hudHidden.empty()) ShowHudAgain();
    ShowCleared();
    PutBackParam();
    LookOut();
}
void CarryWrite(std::vector<uint8_t>& d) {
    if (g_chars.empty()) return;
    g_specsLost = 0;
    CarryOut a{d};
    CarryKeys k;
    for (const Character& c : g_chars) {
        k.key.push_back(c.key);
        k.print.push_back(c.print);
    }
    uint32_t version = (g_own.base >= 0 ? kCarryVersionOwn : kCarryVersion) + (GivenInMemory() ? kCarryGiven : 0u);
    uint64_t shape[2] = {CarryShape(false), CarryShape(true)};
    CarryHead(a, version, k, shape);
    CarryPicks p;
    for (int s = 0; s < 2; ++s) {
        p.pick[s] = g_pick[s];
        p.held[s] = g_heldPick[s];
        p.costume[s] = g_costumeSynced[s];
        const RosterObject& ro = g_rosterObjects[s];
        if (ro.actor != 0 && ro.character >= 0 && Guest32(ro.actor) == ro.ownVtable) p.fighter[s] = ro.character;
    }
    p.join = g_joinPick;
    p.satOut = g_satOut;
    p.missionSeen = g_missionSeen;
    p.topWasTitle = g_topWasTitle;
    p.frame = g_frameNo;
    p.stash = g_stash;
    p.own = g_own;
    CarryPick(a, p, version);
    // the character's names and tables, by key
    for (Character& c : g_chars) Pods(a, c.collection, c.collection2, c.skillTable);
    Pods(a, g_resultText);
    // the menus' part
    for (Character& c : g_chars) CarryCharacter(a, c);
    CarrySelect(a, g_sel);
    Pods(a, g_ownUi, g_results, g_briefs, g_demoOwner, g_demoRecord, g_demoArchive);
    // the battle's part
    for (RosterObject& ro : g_rosterObjects) {
        int n = ro.actor != 0 ? ro.character : -1;
        Pods(a, n);
        if (n >= 0) CarryObject(a, ro, g_chars[static_cast<size_t>(n)].moves);
    }
    Pods(a, g_trackedShells, g_weaponNumbers, g_turns, g_heapLows, g_gameClock);
    for (VanillaActors& v : g_vanilla) {
        Pods(a, v.vtable);
        List(a, v.objects);
    }
    if (g_shellLeft[0].Any() || g_shellLeft[1].Any() || std::any_of(std::begin(g_phaseMore), std::end(g_phaseMore), [](const PhaseMore& p) { return p.lingers || p.ougiFor > 0.0f; })) {
        uint32_t mark = kCarryLeft, bytes = sizeof(g_shellLeft) + sizeof(g_phaseMore);
        Pods(a, mark, bytes, g_shellLeft, g_phaseMore);
    }
    if (g_yd.Any()) {
        uint32_t mark = kCarryYd, bytes = sizeof(g_yd);
        Pods(a, mark, bytes, g_yd);
    }
    RT_LOGF(RT_TAG_MOD, "roster: the state keeps the roster's side: %zu bytes; picks %s / %s, in battle %s / %s, %zu records laid in%s\n",
            d.size(), PickName(g_pick[0]), PickName(g_pick[1]), PickName(p.fighter[0]), PickName(p.fighter[1]), g_stash.size(),
            g_specsLost != 0 ? "; some running pieces have no place in the moveset" : "");
}

// ---- the check, before anything is changed (on the reader's thread; g_chars does not change after the start) ----
// `word` reads a guest word of the state's memory. False: `why` says what is missing.
bool CarryCheck(const uint8_t* bytes, size_t size, const std::function<uint32_t(uint32_t)>& word, std::string& why) {
    if (bytes == nullptr) {
        // a state of an app without this section: fine unless one of our fighters stands in it (its actor's vtable is a copy
        // in the heap, no class's own in the program), of which nothing is known
        const uint32_t mediator = word(kMediatorPtr);
        for (uint32_t s = 0; s < 2 && mediator != 0; ++s) {
            const uint32_t info = word(mediator + 0x230u + 4u * s), actor = info != 0 ? word(info + 0x1C0u) : 0u;
            const uint32_t vtable = actor != 0 ? word(actor) : 0u;
            if (vtable == 0 || word(vtable + 8u + 4u * kInitSlot) != kTrampolineBase + 4u * kInitSlot) continue;
            why = "an extra character fights in this state, and it was saved by an older app version|roster-old";
            return false;
        }
        return true;
    }
    CarryIn a{bytes, size};
    uint32_t version = 0;
    CarryKeys k;
    uint64_t shape[2] = {};
    CarryPicks p;
    CarryHead(a, version, k, shape);
    if (a.ok) CarryPick(a, p, version);
    if (!a.ok) {
        why = version > kCarryNewest ? "the state was saved by a newer app version|roster-newer"
                                      : "the state is damaged (extra characters)";
        return false;
    }
    auto NameOf = [&](int n) { return static_cast<size_t>(n) < k.key.size() ? k.key[static_cast<size_t>(n)] : std::string("?"); };
    std::vector<int> used{p.pick[0], p.pick[1], p.held[0], p.held[1], p.join, p.fighter[0], p.fighter[1]};
    for (const Stash& s : p.stash) used.push_back(s.n);
    for (const Stash& s : p.own.of) used.push_back(s.n);
    for (int n : used) {
        if (n < 0 || k.Of(n) >= 0) continue;
        why = "the state needs the character " + NameOf(n) + ", which is not installed or not switched on|roster-missing";
        return false;
    }
    for (int n : p.fighter) {
        if (n < 0 || static_cast<size_t>(n) >= k.print.size()) continue;
        if (k.print[static_cast<size_t>(n)] != g_chars[static_cast<size_t>(k.Of(n))].print) {
            why = NameOf(n) + " fights in this state with another version of the package|roster-version";
            return false;
        }
        if (shape[1] != CarryShape(true)) {
            why = NameOf(n) + " fights in this state, and it was saved by another app version|roster-app";
            return false;
        }
    }
    return true;
}

// ---- the load ----
std::vector<uint8_t> g_carryIn;
bool g_stateLoaded = false;  // the memory was replaced since the last frame head

// The host side as if nothing had been taken yet: no address, no pick, no records. Nothing is released or freed.
void CarryForget() {
    g_armyIcon = {};
    YdForget();
    for (Character& c : g_chars) {
        c.uiArchive = c.face = c.portraitArchive = c.cg = c.name = c.army = c.kamon = c.param = 0;
        c.cpName = c.cpFaceMsg = c.cpFace = c.name128 = c.cpNameArmy = c.evp = c.wep = 0;
        c.portraitFailed = false;
        std::fill(std::begin(c.weaponCopy), std::end(c.weaponCopy), 0u);
        c.weaponName.clear();
    }
    g_sel = {};
    g_vs = {};
    g_selectGate = false;
    g_pageBitsRead = false;
    for (int s = 0; s < 2; ++s) {
        g_ownUi[s] = {};
        g_results[s] = {};
        g_resultText[s] = 0;
        g_briefs[s] = {};
        g_rosterObjects[s] = {};
        g_kaiAsked[s] = false;
        g_shellLeft[s] = {};
        g_phaseMore[s] = {};
        g_heldViews[s] = {};
        g_turns[s] = {};
        g_tint[s] = {};
        g_pick[s] = g_heldPick[s] = g_costumeSynced[s] = -1;
    }
    g_tag = g_tagRefused = false;
    g_extras = {};  // a page of the companions in another run's memory is not the one we turned
    g_assistAdded = 0;
    g_menuContent.clear();  // (what was loaded beside another there is found by its name: g_apart)
    g_apart = true;
    g_assistTitle = {};
    g_tagNotice = {};
    g_ownUiOn = false;
    g_effect2d.clear();
    g_joinPick = -1;
    g_lastChoice[0] = g_lastChoice[1] = -1;
    g_satOut = g_missionSeen = false;
    g_topWasTitle = true;
    g_stash.clear();
    g_own = {};
    g_ownAsk = -1;
    g_runs.fill({});
    g_keepNew.fill(false);
    g_lastKey.clear();
    g_loadedNow = false;
    g_runNow = g_selectQuest = g_askedQuest = -1;
    g_continued = false;
    g_demoOwner = -1;
    g_demoRecord = g_demoArchive = 0;
    g_demoSwap = {-1, -1};
    g_swapped.clear();
    g_playerFilesChanged = true;
    g_hudHidden.clear();
    DropCleared();
    g_paramPatch.object = 0;
    g_look = {};
    g_weaponNumbers.fill({});
    for (TrackedShell& t : g_trackedShells) t = {};
    g_slides.clear();
    g_sortedModels.clear();
    g_layerTurns.clear();
    for (ShellShapeCheck& t : g_shapeChecks) t = {};
    for (VanillaActors& v : g_vanilla) v = {};
    g_heapLows = {};
    g_farLow = 0xFFFFFFFFu;
    g_cpuFighter = 0;
    g_heapBlocks.clear();
    g_archiveLoads.clear();
}

// The file table of the loaded memory: every file at the place it has on this run's disc (a state can bring files laid over
// each other, or the table of another set of mods).
uint32_t FstPutRight() {
    if (!ReadFst()) return 0;
    uint32_t moved = 0;
    for (const auto& [path, i] : g_fst.index) {
        const auto it = g_fstPristine.find(path);
        if (it == g_fstPristine.end()) continue;
        const uint32_t e = g_fst.base + i * 12u;
        if (Guest32(e + 4u) == it->second.first && Guest32(e + 8u) == it->second.second) continue;
        Memory::Write32(e + 4u, it->second.first);
        Memory::Write32(e + 8u, it->second.second);
        ++moved;
    }
    return moved;
}

// Its effect names and skill table: where the state has them, else where the table names them, else taken again.
void TablesAgain(CpuContext* ctx, uint32_t* found) {
    bool names = false;
    for (Character& c : g_chars) {
        auto entry = [&](int& index, const std::string& eco) {
            auto is = [&](uint32_t i) { return GuestCString(Guest32(kCollectionNames + 4u * i)) == eco; };
            if (index >= 0 && index < static_cast<int>(kCollectionCount) && is(static_cast<uint32_t>(index))) return;
            if (index < 0 && c.givesNames) return;  // his files had the general's names then (GivenCollection asks again in the next battle)
            index = -1;
            for (uint32_t i = 40u; i < kCollectionCount && index < 0; ++i) {
                if (is(i)) index = static_cast<int>(i);
            }
            if (index < 0 && c.ownNames.count(eco) != 0) names = true;
        };
        if (g_nameHooks && !c.nameTag.empty() && !c.ownFiles.empty()) {
            entry(c.collection, "effect\\xls\\efl_" + c.nameTag);
            entry(c.collection2, "effect\\xls\\efl_" + c.nameTag + "_2");
        }
        bool same = c.skillTable != 0 && c.skillWords.size() * 4u == kSkillTableBytes && Memory::Contains(c.skillTable, kSkillTableBytes);
        for (size_t i = 0; same && i < c.skillWords.size(); ++i) same = Guest32(c.skillTable + 4u * static_cast<uint32_t>(i)) == c.skillWords[i];
        if (!same) c.skillTable = 0;
        if (same) ++*found;
    }
    if (names) AssignCollections(ctx);
    InstallSkillTables(ctx);
}

// Whose talk file the loaded battle has (g_ownTalk) is told when the file is asked for, which was before the state was saved. It is still
// loaded, under his own name or the game's. Without this his lines count as the general's until the next battle and are skipped.
void TalkFilesAgain(CpuContext* ctx) {
    std::fill(std::begin(g_ownTalk), std::end(g_ownTalk), false);
    const uint32_t resource = Guest32(kResourcePtr);
    for (const int n : g_pick) {
        if (n < 0 || resource == 0) continue;
        const Character& c = g_chars[static_cast<size_t>(n)];
        for (const auto& [asked, own] : c.ownArchives) {
            if (asked.find("\\jpn\\msg\\") == std::string::npos || TalkFileBase(asked) != c.base) continue;
            const uint32_t found = CallWithString(ctx, kFindLoaded, own, {resource, kDtiArchive}, {});
            if (found == 0) continue;
            Call(ctx, kReleaseLoaded, {found});
            NoteTalkFile(asked, true);
            break;
        }
    }
}

void AfterLoad(CpuContext* ctx) {
    g_stateLoaded = false;
    g_sideCopyDue = true;
    const std::vector<uint8_t> bytes = std::move(g_carryIn);
    g_carryIn.clear();
    CarryForget();
    const uint32_t moved = FstPutRight();
    CarryIn a{bytes.data(), bytes.size()};
    uint32_t version = 0;
    CarryKeys k;
    uint64_t shape[2] = {};
    CarryPicks p;
    const char* parts = "none (a state without the section: nothing is released, no progress is written from it)";
    if (!bytes.empty()) {
        CarryHead(a, version, k, shape);
        if (a.ok) CarryPick(a, p, version);
    }
    if (!bytes.empty() && a.ok) {
        parts = "picks";
        for (int s = 0; s < 2; ++s) {
            g_pick[s] = k.Of(p.pick[s]);
            g_heldPick[s] = k.Of(p.held[s]);
            g_costumeSynced[s] = k.Of(p.costume[s]);
        }
        g_joinPick = k.Of(p.join);
        g_satOut = p.satOut;
        g_missionSeen = p.missionSeen;
        g_topWasTitle = p.topWasTitle;
        for (Stash& s : p.stash) {
            s.n = k.Of(s.n);
            if (s.n >= 0) g_stash.push_back(std::move(s));
        }
        g_own = std::move(p.own);
        for (Stash& s : g_own.of) s.n = k.Of(s.n);  // (-1 = the general himself; CarryCheck has seen that the others are here)
        // a Tag Mode partner who needs our second slot: with one player, and not in 決戦, nobody else has it
        const uint32_t med = Guest32(kMediatorPtr);
        g_tag = med != 0 && !TwoPlayers(med) && Guest32(med + kMode) != 3u && (g_own.base >= 0 || g_pick[1] >= 0);
        g_tagNumber = med != 0 ? Guest32(med + kPlayerId + 4u) : 0u;
        GuardAfterState();
        const size_t n = k.key.size();
        for (size_t i = 0; i < n; ++i) {
            int one = -1, two = -1;
            uint32_t table = 0;
            Pods(a, one, two, table);
            if (k.map[i] < 0) continue;
            Character& c = g_chars[static_cast<size_t>(k.map[i])];
            c.collection = one;
            c.collection2 = two;
            c.skillTable = table;
        }
        uint32_t text[2] = {};
        Pods(a, text);
        if (a.ok) std::copy(std::begin(text), std::end(text), std::begin(g_resultText));
        if (a.ok && shape[0] == CarryShape(false)) {
            parts = "picks, menus";
            for (size_t i = 0; i < n; ++i) {
                Character other;
                const bool ours = k.map[i] >= 0;
                CarryCharacter(a, ours ? g_chars[static_cast<size_t>(k.map[i])] : other);
            }
            CarrySelect(a, g_sel);
            Pods(a, g_ownUi, g_results, g_briefs, g_demoOwner, g_demoRecord, g_demoArchive);
            for (int s = 0; s < 2; ++s) {
                g_sel.latched[s] = k.Of(g_sel.latched[s]);
                g_sel.page[s] = std::clamp(g_sel.page[s], 0, std::max(0, Pages() - 1));
                // (n < 0 with references of a character that is gone: HoldOwnUi lets them go, they belong to this memory)
                g_ownUi[s].n = k.Of(g_ownUi[s].n);
                g_results[s].n = k.Of(g_results[s].n);
                g_briefs[s].n = k.Of(g_briefs[s].n);
            }
            g_demoOwner = k.Of(g_demoOwner);
            if (n != g_chars.size() || !std::is_sorted(k.map.begin(), k.map.end())) g_sel.shownPage = -1;  // draw the page again
            for (int s = 0; a.ok && shape[1] == CarryShape(true) && s < 2; ++s) {
                parts = "picks, menus, battle";
                int was = -1;
                Pods(a, was);
                if (was < 0) continue;
                const int now = k.Of(was);
                if (now < 0 || static_cast<size_t>(was) >= k.print.size() || k.print[static_cast<size_t>(was)] != g_chars[static_cast<size_t>(now)].print) {
                    a.ok = false;  // no fighter (CarryCheck), a leftover of an earlier battle: not read any further
                    break;
                }
                RosterObject& ro = g_rosterObjects[s];
                CarryObject(a, ro, g_chars[static_cast<size_t>(now)].moves);
                ro.character = now;
            }
            if (a.ok && shape[1] == CarryShape(true)) {
                Pods(a, g_trackedShells, g_weaponNumbers, g_turns, g_heapLows, g_gameClock);
                for (TrackedShell& t : g_trackedShells) {
                    t.character = k.Of(t.character);
                    if (t.shell != 0 && t.character < 0) t = {};
                }
                for (VanillaActors& v : g_vanilla) {
                    Pods(a, v.vtable);
                    List(a, v.objects);
                }
                while (a.ok && a.n - a.at >= 8u) {
                    uint32_t mark = 0, size = 0;
                    Pods(a, mark, size);
                    if (mark == kCarryLeft && size == sizeof(g_shellLeft) + sizeof(g_phaseMore) && size <= a.n - a.at) {
                        Pods(a, g_shellLeft, g_phaseMore);
                    } else if (mark == kCarryYd && size == sizeof(g_yd) && size <= a.n - a.at) {
                        Pods(a, g_yd);
                        aurora_gx_soft_edge_cm(g_yd.softCm != 0u);
                    } else if (a.ok && size <= a.n - a.at) {
                        a.at += size;  // another app's, or another size of one of these: they only live for moments
                    } else {
                        break;
                    }
                }
                g_frameNo = p.frame;  // the fighters' times are counted in frames (and on g_gameClock)
            }
        }
        if (!a.ok) {  // half a battle is worse than none: only what names records and picks stays
            parts = "picks (the rest did not fit)";
            for (RosterObject& ro : g_rosterObjects) ro = {};
            g_kaiAsked[0] = g_kaiAsked[1] = false;
        }
    }
    uint32_t tables = 0;
    TablesAgain(ctx, &tables);
    int fighters = 0, wrong = 0;
    for (RosterObject& ro : g_rosterObjects) {
        if (ro.actor == 0) continue;
        if (Guest32(ro.actor) != ro.ownVtable) {  // gone already when the state was saved: RosterClassFrame lets its packs go
            ++wrong;
            continue;
        }
        BattleHooks(ro);
        ++fighters;
    }
    TalkFilesAgain(ctx);
    UtageElement7::StateLoaded();
    RT_LOGF(RT_TAG_MOD, "roster: a state was loaded: the roster's side from it: %s; %u files put to their places, %u of %zu skill "
            "tables in place, picks %s / %s, %zu records laid in, %d fighters%s\n", parts, moved, tables, g_chars.size(),
            PickName(g_pick[0]), PickName(g_pick[1]), g_stash.size(), fighters, wrong != 0 ? ", one was gone already" : "");
}
