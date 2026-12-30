// Whose port is whose (aurora/lib/pad_order.hpp). Run by native_test.sh.
#include "pad_order.hpp"

#include <cstdio>
#include <string>

using namespace aurora::input;

namespace {
int g_all = 0, g_bad = 0;

std::string Text(const std::vector<PortEntry>& pads) {
  std::string out;
  for (const PortEntry& pad : pads) out += (out.empty() ? "" : " ") + std::to_string(pad.id) + ":" + std::to_string(pad.port + 1);
  return out;
}

void Is(const std::string& want, const std::string& got, const char* what) {
  ++g_all;
  if (want != got) ++g_bad;
  std::printf("%s %s%s\n", want == got ? "ok  " : "FAIL", what, want == got ? "" : (": " + got + ", wanted " + want).c_str());
}

void Order(const std::string& want, std::vector<PortEntry> pads, const char* what) {
  const std::string before = Text(pads);
  const bool changed = order_ports(pads);
  Is(want + ((before != want) ? " changed" : ""), Text(pads) + (changed ? " changed" : ""), what);
}
} // namespace

int main() {
  constexpr bool kReal = true, kOdd = false;
  // {id, port (0 = the first), real, pressed, fixed}
  Order("1:2 2:1", {{1, 0, kOdd}, {2, 1, kReal}}, "the receiver was there first: the PlayStation pad has port 1");
  Order("1:1 2:2", {{1, 0, kReal}, {2, 1, kReal}}, "two real pads: in the order they came");
  Order("1:1 2:2", {{1, 0, kReal}, {2, 1, kOdd}}, "the receiver came second");
  Order("1:3 2:1 3:2", {{1, 0, kOdd}, {2, 1, kReal}, {3, 2, kReal}}, "the receiver and two pads: the pads keep their order");
  Order("1:2 2:1", {{1, 1, kOdd}, {2, 0, kReal}}, "in order already");
  Order("1:1", {{1, 0, kOdd}}, "alone it has port 1: a remote can be all there is");
  Order("1:1 2:2", {{1, 0, kOdd, true}, {2, 1, kReal}}, "a small pad without a stick that is being played on keeps port 1");
  Order("1:1 2:2", {{1, 0, kOdd, false, true}, {2, 1, kReal}}, "a port chosen in the settings stays");
  Order("1:0 2:1", {{1, -1, kOdd}, {2, 0, kReal}}, "one without a port");
  Order("1:4 2:1", {{1, 0, kOdd}, {2, 3, kReal}}, "ports with a gap");

  std::vector<PortEntry> pads{{1, 0, kReal}, {2, 1, kReal}};
  bool two = false;
  auto press = [&](uint32_t id) { return std::string(press_ports(pads, id, two) ? "moved " : "") + Text(pads); };
  Is("moved 1:2 2:1", press(2), "one player, the other pad lies idle: the pressed one is player 1");
  Is("1:2 2:1", press(2), "its next press changes nothing");
  Is("1:2 2:1", press(1), "the idle one is picked up as player 2: player 1 stays");
  Is("1:2 2:1", press(1), "and stays");

  pads = {{1, 0, kReal}, {2, 1, kReal}};
  two = false;
  Is("1:1 2:2", press(1), "player 1 presses");
  Is("1:1 2:2", press(2), "a second player's first press doesn't take player 1");
  // Both pads slept and came back, the second player's first.
  pads = {{4, 1, kReal}, {5, 0, kReal}};
  Is("4:2 5:1", press(4), "two people played: after both reconnect nobody is swapped");

  pads = {{1, 0, kReal, true}, {2, 1, kReal, true}};
  pads.erase(pads.begin());
  two = true;
  Is("2:2", press(2), "player 1's pad ran out of power: player 2 stays player 2");

  pads = {{2, 1, kReal}};
  two = false;
  Is("moved 2:1", press(2), "port 1 is empty and the pad was never used: it plays player 1");

  pads = {{1, 0, kReal, false, true}, {2, 1, kReal}};
  two = false;
  Is("1:1 2:2", press(2), "port 1 chosen in the settings: nothing moves");
  Is("1:1 2:2", press(9), "a pad that isn't there");
  std::printf("%d of %d right\n", g_all - g_bad, g_all);
  return g_bad == 0 ? 0 : 1;
}
