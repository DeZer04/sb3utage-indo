#pragma once

// An analog trigger as a button (virtual_remote.cpp); on its own so runtime/tests/trigger_pull_tests.cpp can run it.

struct TriggerPull {
    static constexpr int kPress = 128;   // of 255
    static constexpr int kRelease = 96;  // a trigger held about half-way wavers: once down it stays down until here
    bool down = false;

    bool Update(int level) {
        down = level >= (down ? kRelease : kPress);
        return down;
    }
};

// A trigger that is an axis and has a key of its own as well (Android: WithDigitalTriggers). SDL answers with the axis
// as soon as it is not zero and with the key before that, so one pull could count twice: the key first, let go while
// the axis was still low, then the axis. The key counts only until the axis has been seen to work, all the way through
// the pull that shows it; an axis that never gets anywhere (a pad whose L2/R2 are plain buttons) leaves it to the key.
// Not the larger of the two: some pads send the key at the lightest touch.
struct TriggerKey {
    bool axisWorks = false;

    int Level(int axis, bool key) {
        axisWorks = axisWorks || axis >= TriggerPull::kPress;
        return key && !axisWorks ? 255 : axis;
    }
};
