// config.h — settings for the NowPlayingC3 example: ESP32-C3 SuperMini + 2.0" GMT020-02
// (ST7789V, 240x320 IPS, SPI). Everything has a sensible default for the wiring below.
// A 1.8" ST7735S (128x160) works too: PANEL_DRIVER 7735 (below).
//
//   Display pin   C3 SuperMini   here
//   VCC           3V3
//   GND           GND
//   SCL           GPIO4          TFT_SCLK_PIN
//   SDA           GPIO6          TFT_MOSI_PIN
//   RES           GPIO10         TFT_RST_PIN
//   DC            GPIO5          TFT_DC_PIN
//   CS            GPIO7          TFT_CS_PIN   (7-pin modules have no CS: set -1)
//   BLK           GPIO3          TFT_BACKLIGHT_PIN (PWM brightness)
//
// Pins 2, 8 and 9 are strapping pins (8 also drives the blue LED, 9 is the BOOT button), so the
// display stays off them.
//
// Arduino IDE: board "ESP32C3 Dev Module", Tools > USB CDC On Boot: "Enabled" (the SuperMini
// has no USB-serial chip; without it the Serial Monitor stays empty).
//
// Colours and brightness can be tried live from the Serial Monitor (115200 baud, type
// "help"): no re-upload needed. "save" keeps them and prints the #define lines for this file.
#pragma once

// ---------------------------------------------------------------------------
// Display wiring
// ---------------------------------------------------------------------------
#ifndef TFT_SCLK_PIN
#define TFT_SCLK_PIN 4
#endif
#ifndef TFT_MOSI_PIN
#define TFT_MOSI_PIN 6
#endif
#ifndef TFT_DC_PIN
#define TFT_DC_PIN 5
#endif
#ifndef TFT_RST_PIN
#define TFT_RST_PIN 10
#endif
// 8-pin module (with a CS pin): 7. 7-pin module (no CS pin): -1, the sketch then switches the
// bus to SPI mode 3, which these CS-less ST7789 boards need.
#ifndef TFT_CS_PIN
#define TFT_CS_PIN 7
#endif
// 27 MHz works with jumper wires (the user's setup). With short wires 40000000 is a bit
// smoother; 10 MHz is noticeably laggy.
#ifndef TFT_SPI_FREQ
#define TFT_SPI_FREQ 27000000
#endif

// Display chip: 7789 = ST7789 (the GMT020-02, 2.0" 240x320 IPS), 7735 = ST7735S (1.8" 128x160,
// what Adafruit's library calls INITR_BLACKTAB). A "green tab" ST7735S shows a stripe of noise
// along two edges: add PANEL_OFFSET_X 2 and PANEL_OFFSET_Y 1.
#ifndef PANEL_DRIVER
#define PANEL_DRIVER 7789
#endif

// The defaults are right for the GMT020-02 (invert on, BGR) and the ST7735S (invert off, RGB).
// Only change them if the WHOLE screen (text and background too) looks wrong: all of it a photo
// negative -> flip PANEL_INVERT; red and blue swapped everywhere -> flip PANEL_RGB_ORDER.
#ifndef PANEL_INVERT
#define PANEL_INVERT (PANEL_DRIVER == 7789)  // IPS panels need inversion
#endif
#ifndef PANEL_RGB_ORDER
#define PANEL_RGB_ORDER (PANEL_DRIVER == 7735)
#endif

// ---------------------------------------------------------------------------
// Screen orientation (LovyanGFX rotation)
//   0 = portrait, 2 = portrait upside down        -> 240 x 320, cover on top, text below
//   1 = landscape, 3 = landscape upside down      -> 320 x 240, cover left, text right
// The 1.8" 128x160 ST7735S is best in portrait; its 2 is Adafruit's rotation 0.
// ---------------------------------------------------------------------------
#ifndef DISPLAY_ROTATION
#define DISPLAY_ROTATION 0
#endif

// ---------------------------------------------------------------------------
// Backlight (the display's BLK pin, PWM-dimmed). -1 = BLK tied to 3V3 (always full).
// The screen dims to BACKLIGHT_DIM after BACKLIGHT_DIM_AFTER_S seconds of nothing happening
// while waiting / not playing / paused, and lights up again on any event or button.
// ---------------------------------------------------------------------------
#ifndef TFT_BACKLIGHT_PIN
#define TFT_BACKLIGHT_PIN 3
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
#define BACKLIGHT_PWM_HZ 12000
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
// Buttons (to GND, internal pull-ups). The BOOT button (GPIO9) is used by default:
//   short press = play / pause, long press = next, double press = previous,
//   hold BOOT_HOLD_OFF_MS = switch off (press again to switch on).
// Extra buttons are optional: -1 = not connected. Free pins: 0, 1, 20, 21 (20/21 are the
// UART pins, free while Serial runs over USB).
// ---------------------------------------------------------------------------
#ifndef BOOT_BUTTON_PIN
#define BOOT_BUTTON_PIN 9
#endif
// BOOT as on/off: hold it this long (ms) to switch off (screen and Bluetooth off, the chip sleeps
// and uses very little); press it to switch back on. A long press (next) then fires when you let
// go. It also guards a battery wired straight to the 5V pin: a restart caused by a nearly empty
// battery shows "Battery low" and switches off. 0 = neither (a long press fires while held).
#ifndef BOOT_HOLD_OFF_MS
#define BOOT_HOLD_OFF_MS 3000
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

// ---------------------------------------------------------------------------
// Updates over Wi-Fi, no USB cable. Switch off (hold BOOT 3 s), then hold BOOT 3 s again:
// "Update mode". That starts C3Updater, a small second program in the board's other program slot
// (this sketch has no Wi-Fi, so it keeps its RAM). In the Arduino IDE pick Tools > Port > the
// "MusicLink-XXXX" network port and Upload this sketch. Put C3Updater on once first: copy this
// config.h into examples/C3Updater and upload it (firmware/README.md). Partition Scheme: Default.
//   OTA_UPDATES 0                      hold BOOT while off does nothing extra
// Read by C3Updater (here too, so one config.h serves both sketches):
//   OTA_WIFI_SSID / OTA_WIFI_PASSWORD  your Wi-Fi; "" = the board makes its own hotspot, named
//                                      like the device, password OTA_AP_PASSWORD (8+ characters)
//   OTA_PASSWORD                       asked by the IDE when uploading; "" = none
// ---------------------------------------------------------------------------
#ifndef OTA_UPDATES
#define OTA_UPDATES 1
#endif
#ifndef OTA_WIFI_SSID
#define OTA_WIFI_SSID ""
#endif
#ifndef OTA_WIFI_PASSWORD
#define OTA_WIFI_PASSWORD ""
#endif
#ifndef OTA_AP_PASSWORD
#define OTA_AP_PASSWORD "musiclink"
#endif
#ifndef OTA_PASSWORD
#define OTA_PASSWORD ""
#endif
