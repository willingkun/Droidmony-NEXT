// Vibrator: what HarmonyOS' vibrator VDI (drivers/vibrator/vibrator.cc) sends to Android (native/screen.cc -> Main.java) over MSHDISP after a D_VIBRATOR header.
#pragma once
#include "disp.h"
enum { VIB_STOP=0, VIB_ONCE=1, VIB_EFFECT=2, VIB_WAVE=3 };
// Preset effect categories mapped from HarmonyOS "haptic.*" names to Android VibrationEffect
enum { VIB_FX_CLICK=0, VIB_FX_TICK=1, VIB_FX_HEAVY=2, VIB_FX_DOUBLE=3, VIB_FX_SOFT=4 };
enum { VIB_MAX_STEPS=32 };
struct VibMsg {
  u32 op;                         // VIB_STOP, VIB_ONCE, VIB_EFFECT, VIB_WAVE
  u32 duration;                   // ms for VIB_ONCE (clamped to 1..60000)
  int amplitude;                  // -1 = default, or 1..255
  int effect;                     // VIB_FX_* for VIB_EFFECT
  u32 count;                      // number of steps for VIB_WAVE (<= VIB_MAX_STEPS)
  u32 durations[VIB_MAX_STEPS];   // ms per step (amplitude 0 = pause)
  u8 amplitudes[VIB_MAX_STEPS];   // 0..255 per step
};
