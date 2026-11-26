#pragma once

// A native AXFX ReverbHi for Utage (axfx_reverb_native.cpp). Install, once at startup after network
// play is decided and before guest code runs, routes the game's reverb callback to it when env.txt
// asks for it (BASARA_REVERB_NATIVE=1, or BASARA_REVERB_COMPARE=1 to run both and compare them);
// otherwise it changes nothing and the game's own translated reverb runs.
namespace AxfxReverbNative {
void Install();
} // namespace AxfxReverbNative
