// display_c3.h — LovyanGFX set-up for the 2.0" GMT020-02 (ST7789V, 240x320 IPS) on an
// ESP32-C3 SuperMini. Pins and options: config.h. (TFT_eSPI 2.5.43 can't be used here: on the
// C3 with arduino-esp32 3.x its SPI_PORT is SPI2_HOST = 1, but REG_SPI_BASE(1) is 0 on the C3,
// so init() writes to address 0 and crashes; the fix would mean editing the library.)
#pragma once

#define LGFX_USE_V1
#include <LovyanGFX.hpp>

#include "config.h"

class LGFX : public lgfx::LGFX_Device {
 public:
  LGFX() {
    {
      auto cfg = bus_.config();
      cfg.spi_host = SPI2_HOST;                // the C3's only general-purpose SPI
      cfg.spi_mode = TFT_CS_PIN < 0 ? 3 : 0;   // CS-less ST7789 modules need mode 3
      cfg.freq_write = TFT_SPI_FREQ;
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
    {
      auto cfg = panel_.config();
      cfg.pin_cs = TFT_CS_PIN;
      cfg.pin_rst = TFT_RST_PIN;
      cfg.pin_busy = -1;
      cfg.memory_width = 240;
      cfg.memory_height = 320;
      cfg.panel_width = 240;
      cfg.panel_height = 320;
      cfg.offset_x = 0;
      cfg.offset_y = 0;
      cfg.offset_rotation = 0;
      cfg.readable = false;
      cfg.invert = PANEL_INVERT;
      cfg.rgb_order = PANEL_RGB_ORDER;
      cfg.dlen_16bit = false;
      cfg.bus_shared = false;
      panel_.config(cfg);
    }
    setPanel(&panel_);  // backlight: PWM by the sketch (NowPlayingApp), not by LovyanGFX
  }

 private:
  lgfx::Panel_ST7789 panel_;
  lgfx::Bus_SPI bus_;
};
