#pragma once

// Whose port is whose among the connected controllers (input.cpp). The rule alone, without SDL: tools/gamepad/pad_order_test.cpp.
//
// SDL hands out ports in the order of connection. A wireless mouse's receiver that Android calls a joystick was there first on a
// Galaxy S21 Ultra: it had port 1 and the player's PlayStation pad port 2, which plays nobody in a game for one. The receiver no
// longer counts as a pad (PadRule.java); this is for the next device nobody has thought of.

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <vector>

namespace aurora::input {

struct PortEntry {
  uint32_t id = 0;       // SDL's instance: a higher one connected later
  int32_t port = -1;     // -1: none
  bool real = false;     // A, B and a stick
  bool pressed = false;  // a button was pressed on it since it connected
  bool fixed = false;    // its port was chosen in the settings
};

// What only says that it is a controller goes behind the real ones. One that a button was pressed on is in somebody's hands and
// counts as real, whatever it lacks (a small pad without a stick). True when a port changed.
inline bool order_ports(std::vector<PortEntry>& pads) {
  std::vector<PortEntry*> order;
  std::vector<int32_t> ports;
  for (PortEntry& pad : pads) {
    if (pad.port >= 0 && !pad.fixed) {
      order.push_back(&pad);
    }
  }
  std::sort(order.begin(), order.end(), [](const PortEntry* a, const PortEntry* b) { return a->port < b->port; });
  for (const PortEntry* pad : order) {
    ports.push_back(pad->port);
  }
  std::stable_partition(order.begin(), order.end(), [](const PortEntry* pad) { return pad->real || pad->pressed; });
  bool changed = false;
  for (size_t i = 0; i < order.size(); ++i) {
    changed = changed || order[i]->port != ports[i];
    order[i]->port = ports[i];
  }
  return changed;
}

// A button went down on controller `id`. Its first press gives it port 1 while no button was pressed on the one there: that is
// the pad in the player's hands. Not when the port was chosen, and never again once buttons were pressed on two controllers that
// were both connected (`two`, kept by the caller): then two people play, and a pad that reconnects must not swap them. True when
// a port changed.
inline bool press_ports(std::vector<PortEntry>& pads, uint32_t id, bool& two) {
  PortEntry* pressed = nullptr;
  PortEntry* first = nullptr;
  for (PortEntry& pad : pads) {
    if (pad.id == id) {
      pressed = &pad;
    } else if (pad.port == 0) {
      first = &pad;
    }
  }
  if (pressed == nullptr || pressed->pressed) {
    return false;
  }
  two = two || std::any_of(pads.begin(), pads.end(), [](const PortEntry& pad) { return pad.pressed; });
  pressed->pressed = true;
  if (two || pressed->port == 0 || pressed->fixed || (first != nullptr && first->fixed)) {
    return false;
  }
  if (first != nullptr) {
    first->port = pressed->port;
  }
  pressed->port = 0;
  return true;
}

} // namespace aurora::input
