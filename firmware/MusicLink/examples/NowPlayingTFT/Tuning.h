// Tuning.h — Serial-tunable settings and the ILI9341 panel tuning presets (NowPlayingTFT).
// (In a header because the Arduino IDE would put its function prototypes above these types.)
#pragma once

#include "NowPlayingTFTUI.h"

// Settings that can be changed over Serial (defaults from config.h).
struct Settings {
  uint8_t backlight;
  uint8_t panel;
  nptui::Tone tone;
};

static bool sameSettings(const Settings& a, const Settings& b) {
  return a.backlight == b.backlight && a.panel == b.panel && a.tone.contrast == b.tone.contrast &&
         a.tone.black == b.tone.black && a.tone.gamma == b.tone.gamma && a.tone.saturation == b.tone.saturation;
}

// ---------------------------------------------------------------------------
// Panel tuning. TFT_eSPI's ILI9341_2 init (needed for this panel) loads low drive voltages and
// a gamma table whose bright end is zeroed (VP0-VP4 / VN0-VN2), which clips highlights to white
// and washes everything out. Preset 1 re-sends the standard ILI9341 values on top of it.
//
// Gamma registers (ILI9341 datasheet 8.3.24/25 and 14.3):
//   E0 = VP63 VP62 VP61 VP59 VP57 VP50 VP43 VP27|VP36 VP20 VP13 VP6 VP4 VP2 VP1 VP0
//   E1 = the same for the negative polarity (8th byte VN36|VN27), mirrored.
// VP0/1/2/20/43/61/62/63 pick taps on a 130-step resistor ladder below GVDD:
//   V = (130 - x)/130 for VP0-2, (130 - x [-1])/130 for VP20/43, (65 - x)/130 for VP61/62 and
//   (23 - x)/130 for VP63; the other registers place levels between those.
// Level 0 gets the most drive, level 63 the least. With TFT_INVERSION_ON (this panel is normally
// black) black pixels use level 63 and white ones level 0. Preset 2 lowers the dark half:
// V62 16->11, V61 22->16, V43 51->46 (in 1/130 of GVDD), the negative table the same way; the
// bright half is unchanged.
// ---------------------------------------------------------------------------
struct PanelCmd {
  uint8_t cmd, len;
  uint8_t data[15];
};
static const PanelCmd kPanelPower[] = {
    {0xC0, 1, {0x23}},        // PWCTR1: GVDD 4.60 V   (ILI9341_2: 0x10 = 3.65 V)
    {0xC1, 1, {0x10}},        // PWCTR2: step-up factor
    {0xC5, 2, {0x3E, 0x28}},  // VMCTR1: VCOMH 4.25 V, VCOML -1.5 V
    {0xC7, 1, {0x86}},        // VMCTR2: VCOM offset
    {0x26, 1, {0x01}},        // GAMMASET: curve 1 (the only one)
};
static const PanelCmd kGammaStandard[] = {
    {0xE0, 15, {0x0F, 0x31, 0x2B, 0x0C, 0x0E, 0x08, 0x4E, 0xF1, 0x37, 0x07, 0x10, 0x03, 0x0E, 0x09, 0x00}},
    {0xE1, 15, {0x00, 0x0E, 0x14, 0x03, 0x11, 0x07, 0x31, 0xC1, 0x48, 0x08, 0x0F, 0x0C, 0x31, 0x36, 0x0F}},
};
static const PanelCmd kGammaDeepBlacks[] = {
    {0xE0, 15, {0x0F, 0x36, 0x31, 0x0C, 0x0E, 0x08, 0x53, 0xF1, 0x37, 0x07, 0x10, 0x03, 0x0E, 0x09, 0x00}},
    {0xE1, 15, {0x00, 0x09, 0x0E, 0x03, 0x11, 0x07, 0x2C, 0xC1, 0x48, 0x08, 0x0F, 0x0C, 0x31, 0x36, 0x0F}},
};

static void sendPanel(TFT_eSPI& tft, const PanelCmd* cmds, size_t n) {
  for (size_t i = 0; i < n; ++i) {
    tft.writecommand(cmds[i].cmd);
    for (uint8_t j = 0; j < cmds[i].len; ++j) tft.writedata(cmds[i].data[j]);
  }
}

// Sends preset 1 or 2 (0 = leave TFT_eSPI's values). Call after tft.init() + setRotation().
static void applyPanelTuning(TFT_eSPI& tft, uint8_t preset) {
  if (preset == 0) return;
  sendPanel(tft, kPanelPower, sizeof kPanelPower / sizeof kPanelPower[0]);
  sendPanel(tft, preset >= 2 ? kGammaDeepBlacks : kGammaStandard, 2);
}
