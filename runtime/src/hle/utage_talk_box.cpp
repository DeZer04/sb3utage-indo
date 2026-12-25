// The talk box of the battle HUD, hidden with 2 players (utage_talk_box.h). The box is one group of the HUD's layout
// (uIdGameCockpit; the group's root pane holds the strip, face, name plate and crest) and its text a unit of its own.
// Both only stop being drawn: the talk still runs, so its voice, its length and the scripts that wait for it stay.
// The two switches lie in the game's memory, which must be the same on every device of a co-op session: there the
// host's choice counts (NetplaySession::SessionHideTalk), as with the Camera Distance.
// The battle's objectives ("Defeat ...!") are lines of the same box without a speaker: the page setup 0x802D6788 takes
// the face and the name plate away for them (page slot -1 -> 0x80056250 (pane, no texture)). Those stay in sight.

#include "utage_talk_box.h"

#include "det_clock.h"
#include "memory.h"
#include "netplay_session.h"
#include "runtime_config.h"
#include "runtime_log.h"

#include <atomic>
#include <cstdint>
#include <cstdlib>

namespace UtageTalkBox {
namespace {

constexpr uint32_t kMediatorPtr = 0x808F3498u, kCockpit = 0x8Cu;  // sMediator, its battle HUD
constexpr uint32_t kCockpitDraw = 0x802CA1C8u;                    // uIdGameCockpit's draw (vt +0x2C)
constexpr uint32_t kLayout = 0x28u, kPaneCount = 0xCu, kPanes = 0x18u, kPaneShown = 9u;  // 0x8005CAA8 (layout, pane, shown)
constexpr uint32_t kTalkPane = 0xA50u;                            // the talk group's first pane
constexpr uint32_t kFacePane = 4u, kPlatePane = 5u;               // from it: the speaker's face and name plate
constexpr uint32_t kPaneTexture = 0x28u;
constexpr uint32_t kTalkText = 0x404u;                            // its uMessage
constexpr uint32_t kUnitFlags = 4u, kViewMask = 0xFFC0u;          // the views a unit is drawn in (0x8029E90C)

int Forced() {
    static const int s_forced = [] {
        const char* env = std::getenv("BASARA_HIDE_TALK_2P");
        return env == nullptr ? -1 : std::atoi(env);
    }();
    return s_forced;
}
std::atomic<bool> g_hidden{RuntimeConfigFile::HideTalk2p()};

struct Box {
    uint32_t cockpit = 0, pane = 0, text = 0;  // cockpit 0: nothing hidden
    uint8_t shown = 1;                         // what the game had there
    uint32_t views = 0;
    bool speaker = false;                      // the line has a face or a name plate
};
Box g_box;

// The battle HUD's talk box now, false without one.
bool Find(Box& box) {
    uint32_t mediator = 0, vtable = 0, draw = 0, index = 0, count = 0, panes = 0;
    if (!Memory::TryRead32(kMediatorPtr, mediator) || mediator == 0 ||
        !Memory::TryRead32(mediator + kCockpit, box.cockpit) || box.cockpit == 0 ||
        !Memory::TryRead32(box.cockpit, vtable) || !Memory::TryRead32(vtable + 0x2Cu, draw) || draw != kCockpitDraw) {
        return false;
    }
    if (!Memory::TryRead32(box.cockpit + kTalkPane, index) ||
        !Memory::TryRead32(box.cockpit + kLayout + kPaneCount, count) || index >= count ||
        count - index <= kPlatePane ||
        !Memory::TryRead32(box.cockpit + kLayout + kPanes, panes) || panes == 0 ||
        !Memory::TryRead32(panes + 4u * index, box.pane) || box.pane == 0 || !Memory::Contains(box.pane, 0x10u) ||
        !Memory::TryRead32(box.cockpit + kTalkText, box.text) || box.text == 0 || !Memory::Contains(box.text, 8u)) {
        return false;
    }
    for (const uint32_t part : {kFacePane, kPlatePane}) {
        uint32_t pane = 0, texture = 0;
        box.speaker = box.speaker || (Memory::TryRead32(panes + 4u * (index + part), pane) && pane != 0 &&
                                      Memory::TryRead32(pane + kPaneTexture, texture) && texture != 0);
    }
    return true;
}

}  // namespace

void SetHidden(bool hidden) { g_hidden.store(hidden, std::memory_order_relaxed); }

bool Chosen() { return Forced() >= 0 ? Forced() > 0 : g_hidden.load(std::memory_order_relaxed); }

void Update(bool twoPlayers) {
    const bool wanted = NetplaySession::Active() ? NetplaySession::SessionHideTalk()
                                                 : Chosen() && (!DetClock::Enabled() || Forced() > 0);
    const bool counts = wanted && (twoPlayers || Forced() == 2);
    if (!counts && g_box.cockpit == 0) return;
    Box now;
    if (!Find(now)) {
        g_box = {};
        return;
    }
    const bool hide = counts && now.speaker;
    static int s_logs = 0;  // a battle switches with every objective line
    const bool same = now.cockpit == g_box.cockpit && now.pane == g_box.pane && now.text == g_box.text;
    const uint8_t shown = Memory::Read8(now.pane + kPaneShown);
    const uint32_t flags = Memory::Read32(now.text + kUnitFlags);
    if (hide) {
        if (!same) {
            g_box = now;
            g_box.shown = shown;
            g_box.views = flags & kViewMask;
            if (s_logs++ < 12) {
                RT_LOGF(RT_TAG_MOD, "talk box: hidden (HUD %08X, pane %08X shown %u, text %08X views %04X)\n", now.cockpit,
                        now.pane, shown, now.text, flags & kViewMask);
            }
        }
        if (shown != 0) {  // the game showed it again: that is what comes back later
            g_box.shown = shown;
            Memory::Write8(now.pane + kPaneShown, 0);
        }
        if ((flags & kViewMask) != 0) {
            g_box.views = flags & kViewMask;
            Memory::Write32(now.text + kUnitFlags, flags & ~kViewMask);
        }
        return;
    }
    if (same) {
        Memory::Write8(now.pane + kPaneShown, g_box.shown);
        Memory::Write32(now.text + kUnitFlags, (flags & ~kViewMask) | g_box.views);
        if (s_logs++ < 12) {
            RT_LOGF(RT_TAG_MOD, "talk box: shown %s\n", counts ? "for a line without a speaker" : "again");
        }
    }
    g_box = {};
}

}  // namespace UtageTalkBox
