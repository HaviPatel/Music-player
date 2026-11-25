// MusicLinkUpdater.h — two programs on one ESP32: the music sketch (NowPlayingC3) in one app slot
// and C3Updater (Wi-Fi updates) in the other. The default partition scheme has two (app0 / app1).
//
// The music sketch carries no Wi-Fi at all (linking it costs ~26 KB of RAM even switched off).
// For an update it starts the updater; the Arduino IDE uploads the new music sketch over Wi-Fi
// into the other slot (the one the music sketch came from) and the updater starts it.
//
//   C3Updater, at start:            recordUpdater()               (its slot + fingerprint)
//   music sketch, "update mode":    bootInto(updaterPartition())  then restart
//   C3Updater, cancel / timeout:    bootInto(otherProgram())      then restart
//
// Header-only: ESP-IDF OTA API + Preferences (NVS).
#pragma once

#include <Arduino.h>
#include <Preferences.h>
#include <esp_ota_ops.h>
#include <esp_partition.h>
#include <string.h>

namespace mlupdater {

static const char* const kPrefs = "mlupdater";  // NVS namespace (shared by both sketches)

// C3Updater: remember which slot it lives in and its SHA-256, so the music sketch never starts a
// slot that was overwritten since (by a USB upload, say). Writes only when something changed.
inline bool recordUpdater() {
  const esp_partition_t* self = esp_ota_get_running_partition();
  uint8_t sha[32];
  if (self == nullptr || esp_partition_get_sha256(self, sha) != ESP_OK) return false;
  Preferences p;
  if (!p.begin(kPrefs, false)) return false;
  char label[17] = {};
  uint8_t old[32] = {};
  const bool same = p.getString("label", label, sizeof label) > 0 && strcmp(label, self->label) == 0 &&
                    p.getBytes("sha", old, sizeof old) == sizeof old && memcmp(old, sha, sizeof sha) == 0;
  if (!same) {
    p.putString("label", self->label);
    p.putBytes("sha", sha, sizeof sha);
  }
  p.end();
  return true;
}

// Music sketch: the other slot if it still holds the updater recorded above, else nullptr.
inline const esp_partition_t* updaterPartition() {
  const esp_partition_t* other = esp_ota_get_next_update_partition(nullptr);
  if (other == nullptr) return nullptr;
  Preferences p;
  if (!p.begin(kPrefs, true)) return nullptr;  // never recorded: no updater installed
  char label[17] = {};
  uint8_t sha[32] = {};
  const bool found =
      p.getString("label", label, sizeof label) > 0 && p.getBytes("sha", sha, sizeof sha) == sizeof sha;
  p.end();
  if (!found || strcmp(label, other->label) != 0) return nullptr;
  uint8_t now[32];
  if (esp_partition_get_sha256(other, now) != ESP_OK || memcmp(now, sha, sizeof now) != 0) return nullptr;
  return other;
}

// C3Updater: the other slot if it holds a program (the music sketch), else nullptr. A failed
// upload leaves the image's first byte blank (the updater writes it last), so that counts as none.
inline const esp_partition_t* otherProgram() {
  const esp_partition_t* other = esp_ota_get_next_update_partition(nullptr);
  if (other == nullptr) return nullptr;
  uint8_t magic = 0;
  esp_app_desc_t desc;
  if (esp_partition_read(other, 0, &magic, 1) != ESP_OK || magic != 0xE9) return nullptr;  // image header
  if (esp_ota_get_partition_description(other, &desc) != ESP_OK) return nullptr;
  return other;
}

// Start `part` after the next restart (checks the whole image first). False if it isn't valid.
inline bool bootInto(const esp_partition_t* part) {
  return part != nullptr && esp_ota_set_boot_partition(part) == ESP_OK;
}

}  // namespace mlupdater
