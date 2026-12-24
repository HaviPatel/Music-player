// pocket-c3 — the pocket build: ESP32-C3 SuperMini + 2.0" GMT020-02 (ST7789V, 240x320 IPS),
// rewired for the pocket stack (hardware/pocket). The library builds (firmware/scripts/
// build_library.py) put this in front of the sketch's config.h; everything not set here keeps
// config.h's default. No Wi-Fi details here: installs from the phone don't need them.
#pragma once

#define TFT_SCLK_PIN 0
#define TFT_MOSI_PIN 1
#define TFT_DC_PIN 3
#define TFT_RST_PIN 2
#define TFT_CS_PIN 4
#define TFT_BACKLIGHT_PIN 6

// BOOT (GPIO9) is the only button.
#define BUTTON_PREV_PIN -1
#define BUTTON_PLAY_PIN -1
#define BUTTON_NEXT_PIN -1

// Screen link at 40 MHz (the sketch's default is 27 MHz): every full redraw, cover, lyric frame and
// screensaver frame goes out about a third faster. The ST7789V takes writes far faster than that;
// the limit is the wiring, which is short in the pocket stack. If the picture shows specks, shifted
// rows or wrong colours, Roll Back in the app's Library goes to the 27 MHz version.
#define TFT_SPI_FREQ 40000000
