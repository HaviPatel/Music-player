// config.h — settings for the NowPlayingTFT example. Everything has a sensible default for
// a NodeMCU-32S + red 2.8" ILI9341 (240x320) wired as in the table below.
//
// The DISPLAY driver and pins live in build_opt.h (next to this file). Arduino applies those
// -D flags to the whole build, including the TFT_eSPI library, so you never have to edit
// TFT_eSPI's User_Setup.h. This panel needs TFT_eSPI's ILI9341_2_DRIVER (the plain
// ILI9341_DRIVER leaves it white) with colour inversion on (TFT_INVERSION_ON).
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
//   LED                GPIO33               TFT_BACKLIGHT_PIN below (PWM brightness)
//
// SPI clock: 10 MHz (-DSPI_FREQUENCY=10000000), the setting that works with long jumper
// wires. With short wires try 20000000 or 27000000 in build_opt.h: everything, especially the
// pause / play animation, gets 2-3x smoother (~8 frames/s at 10 MHz, ~20 at 27 MHz).
//
// IMPORTANT: after you change build_opt.h, Arduino does not notice that the TFT_eSPI
// library must be recompiled. Force a full rebuild once, e.g. switch Tools > Core Debug
// Level to another value (and back later). The sketch checks this at start-up and shows
// "Rebuild needed" instead of a broken screen if the library is stale.
//
// Colours and brightness can be tried live from the Serial Monitor (115200 baud, type
// "help"): no re-upload needed. "save" keeps them and prints the #define lines for this file.
#pragma once

// ---------------------------------------------------------------------------
// Screen orientation (TFT_eSPI rotation)
//   0 = portrait, 2 = portrait upside down        -> 240 x 320, cover on top, text below
//   1 = landscape, 3 = landscape upside down      -> 320 x 240, cover left, text right
// ---------------------------------------------------------------------------
#ifndef DISPLAY_ROTATION
#define DISPLAY_ROTATION 0
#endif

// ---------------------------------------------------------------------------
// Backlight (the display's LED pin, PWM-dimmed). -1 = LED tied to 3V3 (always full).
// The screen dims to BACKLIGHT_DIM after BACKLIGHT_DIM_AFTER_S seconds of nothing happening
// while waiting / not playing / paused, and lights up again on any event or button.
// ---------------------------------------------------------------------------
#ifndef TFT_BACKLIGHT_PIN
#define TFT_BACKLIGHT_PIN 33
#endif
#ifndef BACKLIGHT_LEVEL
#define BACKLIGHT_LEVEL 170  // 0..255; below full = less glare, darker-looking blacks
#endif
#ifndef BACKLIGHT_DIM
#define BACKLIGHT_DIM 24  // 0..255
#endif
#ifndef BACKLIGHT_DIM_AFTER_S
#define BACKLIGHT_DIM_AFTER_S 30  // 0 = never dim
#endif
#ifndef BACKLIGHT_PWM_HZ
#define BACKLIGHT_PWM_HZ 12000  // above what eyes and cameras pick up as flicker
#endif

// ---------------------------------------------------------------------------
// Panel tuning: analog settings sent to the ILI9341 after TFT_eSPI's init.
//   0 = keep TFT_eSPI's ILI9341_2 values (washed out, highlights clip to white on this panel)
//   1 = standard ILI9341 power / VCOM / gamma values (default)
//   2 = "deep blacks": like 1 with a steeper gamma in the dark half (darker shadows)
// ---------------------------------------------------------------------------
#ifndef PANEL_TUNING
#define PANEL_TUNING 1
#endif

// ---------------------------------------------------------------------------
// Colour tuning, applied to the cover and the background (the text stays white / grey).
// ---------------------------------------------------------------------------
#ifndef CONTRAST
#define CONTRAST 1.10  // 1 = unchanged; 1.2 = punchier; 0.9 = softer
#endif
#ifndef BLACK_LEVEL
#define BLACK_LEVEL 0.03  // 0..0.3: this much of the darkest range becomes pure black
#endif
#ifndef GAMMA
#define GAMMA 1.05  // 1 = unchanged; >1 darker midtones; <1 lighter
#endif
#ifndef SATURATION
#define SATURATION 1.10  // 1 = unchanged; 0 = black and white
#endif

// 1 = a thin progress line under the artist name (no times, no buttons on screen).
#ifndef SHOW_PROGRESS
#define SHOW_PROGRESS 0
#endif

// ---------------------------------------------------------------------------
// v1.1: the Music Link app can change rotation, mode, brightness and colours too; the device
// remembers them (flash). These are the defaults until then (and after Serial "reset").
//   DISPLAY_MODE      0 = now playing (cover, title, artist), 1 = full-screen lyrics
//   LANDSCAPE_LYRICS  1 = in landscape now-playing, show lyrics under the artist
//   MAX_LYRICS_BYTES  lyrics text the device keeps per song (RAM: this + ~3 KB)
// ---------------------------------------------------------------------------
#ifndef DISPLAY_MODE
#define DISPLAY_MODE 0
#endif
#ifndef LANDSCAPE_LYRICS
#define LANDSCAPE_LYRICS 1
#endif
#ifndef MAX_LYRICS_BYTES
#define MAX_LYRICS_BYTES 6144
#endif

// ---------------------------------------------------------------------------
// Buttons (to GND, internal pull-ups). The BOOT button on the board is used by default:
//   short press = play / pause, long press = next, double press = previous.
// Extra buttons are optional: -1 = not connected. Don't use GPIO 12-14 or 25-27 (display),
// 33 (backlight) or 6-11 (flash); good choices are 16, 17, 21, 22, 32 (34-39 need an external
// pull-up).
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
