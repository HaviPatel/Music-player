// updater_c3.h — "update mode" for NowPlayingC3: hand over to C3Updater, the Wi-Fi updates
// program in the other app slot (examples/C3Updater). This sketch itself carries no Wi-Fi: linking
// it would cost ~26 KB of RAM even switched off, and the covers need that RAM.
//
// Two ways in:
//   * BOOT: switch off (hold BOOT 3 s), then hold BOOT 3 s again: "Update mode", let go, and
//     C3Updater starts. Upload NowPlayingC3 from the Arduino IDE to the "MusicLink-XXXX" network
//     port; the updater then starts the new version.
//   * The Music Link app's Library (PROTOCOL.md §10): the phone asks over Bluetooth, C3Updater
//     opens a hotspot named like this device with the phone's secret as its password, and the
//     phone sends the program. Needs C3Updater 2.0 or newer.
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
  mlupdater::trialConfirm();  // handing over on purpose: this program works
  if (mlupdater::bootInto(mlupdater::updaterPartition())) {
    screen(d, "Update mode", "let go of BOOT");
  } else {
    screen(d, "No updater", "see firmware README");
  }
}

// The phone asks to install a program (UPDATE_MODE): answer, then restart into C3Updater.
// Returns only if the answer was "no" (no updater, or one too old for installs from the phone).
inline void fromPhone(LGFX& d, MusicLink& link, const char* secret) {
  const esp_partition_t* up = mlupdater::updaterPartition();
  if (up == nullptr) {
    Serial.println("update: the phone asked, but there is no updater (put C3Updater on, firmware/README.md)");
    link.replyUpdate(MusicLinkUpdateStatus::NoUpdater);
    return;
  }
  if (mlupdater::updaterApi() < mlupdater::kApiPhone) {
    Serial.println("update: the phone asked, but this C3Updater is too old for that (put C3Updater 2.0 on)");
    link.replyUpdate(MusicLinkUpdateStatus::UpdaterTooOld);
    return;
  }
  char ssid[33];
  mlupdater::hotspotName(link.deviceName(), ssid, sizeof ssid);
  if (!mlupdater::bootInto(up)) {
    link.replyUpdate(MusicLinkUpdateStatus::NoUpdater);
    return;
  }
  if (!mlupdater::requestPhoneMode(ssid, secret)) {
    mlupdater::bootInto(esp_ota_get_running_partition());  // stay with this program
    link.replyUpdate(MusicLinkUpdateStatus::NoUpdater);
    return;
  }
  if (!link.replyUpdate(MusicLinkUpdateStatus::Ready, ssid)) {
    // The phone wouldn't learn the hotspot's name: undo the handover and stay (it can ask again).
    Serial.println("update: couldn't answer the phone, staying");
    mlupdater::endPhoneSession();
    mlupdater::bootInto(esp_ota_get_running_partition());
    return;
  }
  mlupdater::trialConfirm();  // handing over on purpose: this program works
  Serial.printf("update: installing from the phone, starting the updater (hotspot %s)\n", ssid);
  screen(d, "Update mode", "from your phone");
  delay(500);  // let UPDATE_STATUS reach the phone
  link.disconnect();
  delay(300);
  Serial.flush();
  esp_restart();
}

}  // namespace updater
