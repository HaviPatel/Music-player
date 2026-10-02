// config.h — settings for the NowPlayingTFT example. Everything has a sensible default for
// a NodeMCU-32S + red 2.8" ILI9341 (240x320) wired as in the table below; you normally don't
// need to change anything.
//
// The DISPLAY driver and pins live in build_opt.h (next to this file). Arduino applies those
// -D flags to the whole build, including the TFT_eSPI library, so you never have to edit
// TFT_eSPI's User_Setup.h. The wiring they describe (your known-working TFT_eSPI pins):
//
//   ILI9341 pin        NodeMCU-32S          build_opt.h
//   VCC                3V3
//   GND                GND
//   CS                 GPIO13               -DTFT_CS=13
//   RESET              EN (board reset)     -DTFT_RST=-1  (TFT_eSPI then uses a software reset)
//   DC / RS            GPIO14               -DTFT_DC=14
//   SDI (MOSI)         GPIO27               -DTFT_MOSI=27
//   SCK                GPIO26               -DTFT_SCLK=26
//   SDO (MISO)         GPIO25               -DTFT_MISO=25  (only used for reading pixels)
//   LED                3V3                  (no backlight GPIO; see TFT_BACKLIGHT_PIN)
//
// These are not the ESP32's dedicated (IO-MUX) SPI pins, so SPI is routed through the GPIO
// matrix. The clock is 27 MHz (-DSPI_FREQUENCY=27000000), the safe choice for that and
// for jumper wires. 40 MHz (-DSPI_FREQUENCY=40000000) usually works for writing to the
// screen (this sketch never reads from it) and is ~30% faster; go back to 27 MHz if you
// see noise or shifted pixels.
//
// IMPORTANT: after you change build_opt.h, Arduino does not notice that the TFT_eSPI
// library must be recompiled. Force a full rebuild once, e.g. switch Tools > Core Debug
// Level to another value (and back later). The sketch checks this at start-up and shows
// "Rebuild needed" instead of a broken screen if the library is stale.
#pragma once

// ---------------------------------------------------------------------------
// Screen orientation (TFT_eSPI rotation)
//   0 = portrait, 2 = portrait upside down        -> 240 x 320, cover on top + controls row
//   1 = landscape, 3 = landscape upside down      -> 320 x 240, cover left, text right
// ---------------------------------------------------------------------------
#ifndef DISPLAY_ROTATION
#define DISPLAY_ROTATION 0
#endif

// ---------------------------------------------------------------------------
// Backlight. Your LED pin is tied to 3V3: leave -1 (no dimming).
// If you ever wire LED to a free GPIO (e.g. 22 or 32), put it here: the screen then dims after
// 30 s of "Waiting for phone" / "Not Playing" and lights up again on any event.
// ---------------------------------------------------------------------------
#ifndef TFT_BACKLIGHT_PIN
#define TFT_BACKLIGHT_PIN -1
#endif
#ifndef BACKLIGHT_FULL
#define BACKLIGHT_FULL 255  // 0..255
#endif
#ifndef BACKLIGHT_DIM
#define BACKLIGHT_DIM 40    // 0..255, idle level
#endif

// ---------------------------------------------------------------------------
// Buttons (to GND, internal pull-ups). The BOOT button on the board is used by default:
//   short press = play / pause, long press = next, double press = previous.
// Extra buttons are optional: -1 = not connected. Don't use GPIO 12-14 or 25-27 (display) or
// 6-11 (flash); good choices are 16, 17, 21, 22, 32, 33 (34-39 need an external pull-up).
// ---------------------------------------------------------------------------
#ifndef BOOT_BUTTON_PIN
#define BOOT_BUTTON_PIN 0
#endif
#ifndef BUTTON_PREV_PIN
#define BUTTON_PREV_PIN -1
#endif
#ifndef BUTTON_PLAY_PIN
#define BUTTON_PLAY_PIN -1
#endif
#ifndef BUTTON_NEXT_PIN
#define BUTTON_NEXT_PIN -1
#endif

// Device name shown in the Music Link app. nullptr = "MusicLink-XXXX" (end of the MAC).
#ifndef DEVICE_NAME
#define DEVICE_NAME nullptr
#endif
