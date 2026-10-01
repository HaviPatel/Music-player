// display_config.h — pick your display and wiring for the NowPlayingDisplay example.
//
// 1. Set DISPLAY_PRESET to your panel (one line, below).
// 2. Check the pin table for your chip (ESP32 / ESP32-S3 / ESP32-C3 / ESP32-C6) and wire
//    the display accordingly, or change the numbers to match your wiring.
// 3. Optional: buttons (prev / play-pause / next). -1 = not connected.
//
// Colours wrong? Toggle PANEL_INVERT. Red and blue swapped? Toggle PANEL_RGB_ORDER.
// Picture shifted / garbage band at one edge? Check PANEL_OFFSET_X / PANEL_OFFSET_Y.
#pragma once

#define LGFX_USE_V1
#include <LovyanGFX.hpp>

// ===========================================================================
// 1. DISPLAY PRESET
// ===========================================================================
#define PRESET_ST7789_240x240 1       // 1.3"/1.54" IPS, often without a CS pin
#define PRESET_ST7789_240x320 2       // 2.0" / 2.4" IPS, portrait
#define PRESET_ILI9341_320x240 3      // 2.4" / 2.8" / 3.2" TFT, landscape
#define PRESET_GC9A01_240x240 4       // 1.28" round IPS
#define PRESET_LILYGO_T_DISPLAY_S3 5  // LilyGO T-Display-S3 (ESP32-S3, 1.9" 170x320, parallel)

#ifndef DISPLAY_PRESET  // (can also be passed with -DDISPLAY_PRESET=...)
#define DISPLAY_PRESET PRESET_ST7789_240x240
#endif

// ===========================================================================
// 2. SPI WIRING (presets 1-4). Display pin -> ESP32 GPIO.
//    VCC -> 3V3, GND -> GND. Displays have no MISO/SDO need.
//    "SDA"/"DIN" on the display = MOSI, "SCL"/"CLK" = SCLK, "RS"/"A0" = DC,
//    "BLK"/"LED"/"BL" = backlight.
// ===========================================================================
#if defined(CONFIG_IDF_TARGET_ESP32C3)
//                             ESP32-C3 (e.g. ESP32-C3-DevKitM-1, SuperMini)
#define TFT_SCLK_PIN 6
#define TFT_MOSI_PIN 7
#define TFT_CS_PIN 10
#define TFT_DC_PIN 4
#define TFT_RST_PIN 5
#define TFT_BL_PIN 3
#define BOOT_BUTTON_PIN 9
#elif defined(CONFIG_IDF_TARGET_ESP32C6)
//                             ESP32-C6 (e.g. ESP32-C6-DevKitC-1)
#define TFT_SCLK_PIN 6
#define TFT_MOSI_PIN 7
#define TFT_CS_PIN 18
#define TFT_DC_PIN 19
#define TFT_RST_PIN 20
#define TFT_BL_PIN 21
#define BOOT_BUTTON_PIN 9
#elif defined(CONFIG_IDF_TARGET_ESP32S3)
//                             ESP32-S3 (e.g. ESP32-S3-DevKitC-1)
#define TFT_SCLK_PIN 12
#define TFT_MOSI_PIN 11
#define TFT_CS_PIN 10
#define TFT_DC_PIN 13
#define TFT_RST_PIN 14
#define TFT_BL_PIN 21
#define BOOT_BUTTON_PIN 0
#elif defined(CONFIG_IDF_TARGET_ESP32)
//                             ESP32 classic (e.g. ESP32-DevKitC, WROOM-32)
#define TFT_SCLK_PIN 18
#define TFT_MOSI_PIN 23
#define TFT_CS_PIN 15
#define TFT_DC_PIN 2
#define TFT_RST_PIN 4
#define TFT_BL_PIN 32
#define BOOT_BUTTON_PIN 0
#else
#error "No default pins for this chip (supported: ESP32, ESP32-S3, ESP32-C3, ESP32-C6). Add a pin block above."
#endif

// ===========================================================================
// 3. BUTTONS (optional). Wire each button between the GPIO and GND (internal
//    pull-ups are used). -1 = disabled. By default the on-board BOOT button is
//    play/pause.
// ===========================================================================
#if DISPLAY_PRESET == PRESET_LILYGO_T_DISPLAY_S3
#define BUTTON_PLAY_PIN 0   // left button (BOOT)
#define BUTTON_NEXT_PIN 14  // right button
#define BUTTON_PREV_PIN -1
#else
#define BUTTON_PLAY_PIN BOOT_BUTTON_PIN
#define BUTTON_NEXT_PIN -1
#define BUTTON_PREV_PIN -1
#endif

// ===========================================================================
// Preset details (you normally don't need to touch these)
// ===========================================================================
#if DISPLAY_PRESET == PRESET_ST7789_240x240
#define PANEL_CLASS lgfx::Panel_ST7789
#define PANEL_WIDTH 240
#define PANEL_HEIGHT 240
#define PANEL_MEMORY_WIDTH 240
#define PANEL_MEMORY_HEIGHT 320
#define PANEL_OFFSET_X 0
#define PANEL_OFFSET_Y 0
#define PANEL_INVERT true
#define PANEL_RGB_ORDER false
#define PANEL_SPI_MODE 3  // mode 3 works for the common CS-less modules too
#define PANEL_SPI_FREQ 40000000
#define PANEL_ROTATION 0
#define PANEL_ROUND 0
#elif DISPLAY_PRESET == PRESET_ST7789_240x320
#define PANEL_CLASS lgfx::Panel_ST7789
#define PANEL_WIDTH 240
#define PANEL_HEIGHT 320
#define PANEL_MEMORY_WIDTH 240
#define PANEL_MEMORY_HEIGHT 320
#define PANEL_OFFSET_X 0
#define PANEL_OFFSET_Y 0
#define PANEL_INVERT true
#define PANEL_RGB_ORDER false
#define PANEL_SPI_MODE 0
#define PANEL_SPI_FREQ 40000000
#define PANEL_ROTATION 0  // portrait
#define PANEL_ROUND 0
#elif DISPLAY_PRESET == PRESET_ILI9341_320x240
#define PANEL_CLASS lgfx::Panel_ILI9341
#define PANEL_WIDTH 240
#define PANEL_HEIGHT 320
#define PANEL_MEMORY_WIDTH 240
#define PANEL_MEMORY_HEIGHT 320
#define PANEL_OFFSET_X 0
#define PANEL_OFFSET_Y 0
#define PANEL_INVERT false
#define PANEL_RGB_ORDER false
#define PANEL_SPI_MODE 0
#define PANEL_SPI_FREQ 40000000
#define PANEL_ROTATION 1  // landscape 320x240
#define PANEL_ROUND 0
#elif DISPLAY_PRESET == PRESET_GC9A01_240x240
#define PANEL_CLASS lgfx::Panel_GC9A01
#define PANEL_WIDTH 240
#define PANEL_HEIGHT 240
#define PANEL_MEMORY_WIDTH 240
#define PANEL_MEMORY_HEIGHT 240
#define PANEL_OFFSET_X 0
#define PANEL_OFFSET_Y 0
#define PANEL_INVERT true
#define PANEL_RGB_ORDER false
#define PANEL_SPI_MODE 0
#define PANEL_SPI_FREQ 40000000
#define PANEL_ROTATION 0
#define PANEL_ROUND 1
#elif DISPLAY_PRESET == PRESET_LILYGO_T_DISPLAY_S3
#if !defined(CONFIG_IDF_TARGET_ESP32S3)
#error "PRESET_LILYGO_T_DISPLAY_S3 needs an ESP32-S3 board (Tools > Board > ESP32S3 Dev Module)"
#endif
#define PANEL_CLASS lgfx::Panel_ST7789
#define PANEL_WIDTH 170
#define PANEL_HEIGHT 320
#define PANEL_MEMORY_WIDTH 240
#define PANEL_MEMORY_HEIGHT 320
#define PANEL_OFFSET_X 35
#define PANEL_OFFSET_Y 0
#define PANEL_INVERT true
#define PANEL_RGB_ORDER false
#define PANEL_ROTATION 1  // landscape 320x170
#define PANEL_ROUND 0
#define TDS3_POWER_ON_PIN 15  // must be HIGH to power the LCD from battery
#else
#error "Unknown DISPLAY_PRESET"
#endif

class LGFX : public lgfx::LGFX_Device {
 public:
  LGFX() {
#if DISPLAY_PRESET == PRESET_LILYGO_T_DISPLAY_S3
    {
      auto cfg = bus_.config();
      cfg.freq_write = 20000000;
      cfg.pin_wr = 8;
      cfg.pin_rd = 9;
      cfg.pin_rs = 7;  // D/C
      cfg.pin_d0 = 39;
      cfg.pin_d1 = 40;
      cfg.pin_d2 = 41;
      cfg.pin_d3 = 42;
      cfg.pin_d4 = 45;
      cfg.pin_d5 = 46;
      cfg.pin_d6 = 47;
      cfg.pin_d7 = 48;
      bus_.config(cfg);
      panel_.setBus(&bus_);
    }
    const int csPin = 6, rstPin = 5, blPin = 38;
#else
    {
      auto cfg = bus_.config();
      cfg.spi_mode = PANEL_SPI_MODE;
      cfg.freq_write = PANEL_SPI_FREQ;
      cfg.freq_read = 16000000;
      cfg.spi_3wire = true;
      cfg.use_lock = true;
      cfg.dma_channel = SPI_DMA_CH_AUTO;
      cfg.pin_sclk = TFT_SCLK_PIN;
      cfg.pin_mosi = TFT_MOSI_PIN;
      cfg.pin_miso = -1;
      cfg.pin_dc = TFT_DC_PIN;
      bus_.config(cfg);
      panel_.setBus(&bus_);
    }
    const int csPin = TFT_CS_PIN, rstPin = TFT_RST_PIN, blPin = TFT_BL_PIN;
#endif
    {
      auto cfg = panel_.config();
      cfg.pin_cs = csPin;
      cfg.pin_rst = rstPin;
      cfg.pin_busy = -1;
      cfg.memory_width = PANEL_MEMORY_WIDTH;
      cfg.memory_height = PANEL_MEMORY_HEIGHT;
      cfg.panel_width = PANEL_WIDTH;
      cfg.panel_height = PANEL_HEIGHT;
      cfg.offset_x = PANEL_OFFSET_X;
      cfg.offset_y = PANEL_OFFSET_Y;
      cfg.offset_rotation = 0;
      cfg.readable = false;
      cfg.invert = PANEL_INVERT;
      cfg.rgb_order = PANEL_RGB_ORDER;
      cfg.dlen_16bit = false;
      cfg.bus_shared = false;
      panel_.config(cfg);
    }
    if (blPin >= 0) {
      auto cfg = light_.config();
      cfg.pin_bl = blPin;
      cfg.invert = false;
      cfg.freq = 44100;
      cfg.pwm_channel = 0;
      light_.config(cfg);
      panel_.setLight(&light_);
    }
    setPanel(&panel_);
  }

 private:
  PANEL_CLASS panel_;
#if DISPLAY_PRESET == PRESET_LILYGO_T_DISPLAY_S3
  lgfx::Bus_Parallel8 bus_;
#else
  lgfx::Bus_SPI bus_;
#endif
  lgfx::Light_PWM light_;
};
