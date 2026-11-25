// updater_c3.h — "update mode" for NowPlayingC3: hand over to C3Updater, the Wi-Fi updates
// program in the other app slot (examples/C3Updater). This sketch itself carries no Wi-Fi: linking
// it would cost ~26 KB of RAM even switched off, and the covers need that RAM.
//
// Switch off (hold BOOT 3 s), then hold BOOT 3 s again: "Update mode", let go, and C3Updater
// starts. Upload NowPlayingC3 from the Arduino IDE to the "MusicLink-XXXX" network port; the
// updater then starts the new version.
#pragma once

#include <MusicLinkUpdater.h>

namespace updater {

// Two lines, centred, built-in font (max 13 / 20 characters across in portrait).
inline void screen(LGFX& d, const char* title, const char* line) {
  d.fillScreen(0x0000);
  d.setTextDatum(1);  // top centre
  d.setTextColor(0xFFFF, 0x0000);
  d.setTextSize(3);
  d.drawString(title, d.width() / 2, d.height() / 2 - 30);
  d.setTextSize(2);
  d.drawString(line, d.width() / 2, d.height() / 2 + 10);
}

// The "hold BOOT while off" hook (BOOT is still held; the restart when it's let go starts
// whichever program is set to start). The screen was asleep, so wake it first.
inline void request(LGFX& d) {
  d.wakeup();
  delay(120);
  if (mlupdater::bootInto(mlupdater::updaterPartition())) {
    screen(d, "Update mode", "let go of BOOT");
  } else {
    screen(d, "No updater", "see firmware README");
  }
}

}  // namespace updater
