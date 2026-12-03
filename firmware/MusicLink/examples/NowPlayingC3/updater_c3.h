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

// Two lines, centred, built-in font (max 13 / 20 characters across in portrait; small 128 px
// wide panels get the next size down, which fits the same text).
inline void screen(LGFX& d, const char* title, const char* line) {
  const int t = d.width() < 200 ? 2 : 3;
  d.fillScreen(0x0000);
  d.setTextDatum(1);  // top centre
  d.setTextColor(0xFFFF, 0x0000);
  d.setTextSize(t);
  d.drawString(title, d.width() / 2, d.height() / 2 - 10 * t);
  d.setTextSize(t - 1);
  d.drawString(line, d.width() / 2, d.height() / 2 + 4 * t - 2);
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
