// MusicLinkUpdater.h — two programs on one ESP32: the music sketch (NowPlayingC3) in one app slot
// and C3Updater (Wi-Fi updates) in the other. The default partition scheme has two (app0 / app1).
//
// The music sketch carries no Wi-Fi at all (linking it costs ~26 KB of RAM even switched off).
// For an update it starts the updater; the new program arrives over Wi-Fi (from the Arduino IDE,
// or from the phone app, PROTOCOL.md §10) into the other slot and the updater starts it.
//
//   C3Updater, at start:            recordUpdater()               (its slot, fingerprint, API)
//   music sketch, "update mode":    bootInto(updaterPartition())  then restart
//     ... asked by the phone:       requestPhoneMode(ssid, secret) first
//   C3Updater:                      takePhoneRequest() -> hotspot `ssid`, password `secret`
//   C3Updater, cancel / timeout:    bootInto(otherProgram())      then restart
//   C3Updater, after an install:    startTrial()
//   new program, first in setup():  trialBegin()   (3 starts without trialConfirm() -> updater)
//   new program, in loop():         trialLoop()    (confirms itself after 15 s)
//
// Header-only: ESP-IDF OTA API + Preferences (NVS) + the task watchdog.
#pragma once

#include <Arduino.h>
#include <Preferences.h>
#include <esp_ota_ops.h>
#include <esp_partition.h>
#include <esp_task_wdt.h>
#include <string.h>

namespace mlupdater {

static const char* const kPrefs = "mlupdater";  // NVS namespace (shared by both sketches)

// What the updater can do. 1 = Arduino IDE uploads only (C3Updater 1.x). 2 = also installs from
// the phone (hotspot + HTTP, PROTOCOL.md §10.3) and trial starts.
static const uint8_t kApiPhone = 2;
static const uint8_t kTrialStarts = 3;          // unconfirmed starts before going back to the updater
static const uint32_t kTrialConfirmMs = 15000;  // a program that runs this long is good
static const uint32_t kTrialWatchdogMs = 30000; // a hang during the trial restarts it (counts as a failed start)

// C3Updater: remember which slot it lives in, its SHA-256 and what it can do, so the music sketch
// never starts a slot that was overwritten since (by a USB upload, say). Writes only what changed.
inline bool recordUpdater(uint8_t api = kApiPhone) {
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
  if (p.getUChar("api", 0) != api) p.putUChar("api", api);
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

// Music sketch: what the installed updater can do (0 = none recorded; 1 = an updater from before
// installs from the phone, which never wrote this).
inline uint8_t updaterApi() {
  Preferences p;
  if (!p.begin(kPrefs, true)) return 0;
  const bool recorded = p.isKey("label");
  const uint8_t api = p.getUChar("api", recorded ? 1 : 0);
  p.end();
  return api;
}

// The C3Updater's hotspot name for a device name: letters and digits kept, anything else '-',
// at most 32 bytes (a Wi-Fi network name's limit).
inline void hotspotName(const char* deviceName, char* out, size_t cap) {
  if (cap == 0) return;
  size_t n = 0;
  for (const char* c = deviceName != nullptr ? deviceName : ""; *c && n + 1 < cap && n < 32; ++c) {
    out[n++] = isalnum(static_cast<unsigned char>(*c)) ? *c : '-';
  }
  out[n] = '\0';
}

// Music sketch, asked by the phone: the updater should open hotspot `ssid` with password `secret`
// (both kept, so a failed trial can reopen the same hotspot) instead of its usual Wi-Fi.
inline bool requestPhoneMode(const char* ssid, const char* secret) {
  Preferences p;
  if (!p.begin(kPrefs, false)) return false;
  const bool ok = p.putString("ph_ssid", ssid) > 0 && p.putString("ph_pw", secret) > 0 && p.putUChar("ph_req", 1) == 1;
  p.end();
  return ok;
}

// The phone's hotspot name and password from the last request (false if there never was one).
inline bool phoneCredentials(char* ssid, size_t ssidCap, char* secret, size_t secretCap) {
  Preferences p;
  if (!p.begin(kPrefs, true)) return false;
  const bool ok = p.getString("ph_ssid", ssid, ssidCap) > 0 && p.getString("ph_pw", secret, secretCap) > 0;
  p.end();
  return ok;
}

// C3Updater: true if the music sketch started it for the phone; fills in the credentials. It stays
// true until endPhoneSession(), so a restart in the middle of an install (power lost, a crash)
// reopens the phone's hotspot instead of leaving the phone no way back in.
inline bool takePhoneRequest(char* ssid, size_t ssidCap, char* secret, size_t secretCap) {
  Preferences p;
  if (!p.begin(kPrefs, true)) return false;
  const bool requested = p.getUChar("ph_req", 0) != 0;
  p.end();
  return requested && phoneCredentials(ssid, ssidCap, secret, secretCap);
}

// The phone's session is over (installed, given up, or never started): the next start of the
// updater uses its usual Wi-Fi again.
inline void endPhoneSession() {
  Preferences p;
  if (!p.begin(kPrefs, false)) return;
  if (p.isKey("ph_req")) p.remove("ph_req");
  p.end();
}

// ---------------------------------------------------------------------------------------------
// Trial starts (PROTOCOL.md §10.4)
// ---------------------------------------------------------------------------------------------

// C3Updater, right after a successful install: the new program is on trial. False if that
// couldn't be written down (then the new program would start without the safety net).
inline bool startTrial() {
  Preferences p;
  if (!p.begin(kPrefs, false)) return false;
  bool ok = p.putUChar("trial", 0) == 1;  // unconfirmed starts so far
  if (p.isKey("failed")) ok = p.remove("failed") && ok;
  p.end();
  return ok;
}

// C3Updater: the program in the other slot failed its trial (it must not be started again).
inline bool trialFailed() {
  Preferences p;
  if (!p.begin(kPrefs, true)) return false;
  const bool failed = p.getUChar("failed", 0) != 0;
  p.end();
  return failed;
}

namespace detail {
inline bool& onTrial() {
  static bool v = false;
  return v;
}
inline bool& watchdogSubscribed() {
  static bool v = false;
  return v;
}
// 0 = untouched, 1 = reconfigured (put Arduino's settings back after), 2 = started by us (stop it)
inline uint8_t& watchdogChanged() {
  static uint8_t v = 0;
  return v;
}
// The task watchdog as Arduino sets it up (sdkconfig), to put back after the trial.
inline esp_task_wdt_config_t defaultWatchdog() {
  esp_task_wdt_config_t c = {};
#ifdef CONFIG_ESP_TASK_WDT_TIMEOUT_S
  c.timeout_ms = CONFIG_ESP_TASK_WDT_TIMEOUT_S * 1000;
#else
  c.timeout_ms = 5000;
#endif
  c.idle_core_mask = 0;
#ifdef CONFIG_ESP_TASK_WDT_CHECK_IDLE_TASK_CPU0
  c.idle_core_mask |= 1u << 0;
#endif
#if defined(CONFIG_ESP_TASK_WDT_CHECK_IDLE_TASK_CPU1) && !defined(CONFIG_FREERTOS_UNICORE)
  c.idle_core_mask |= 1u << 1;
#endif
#ifdef CONFIG_ESP_TASK_WDT_PANIC
  c.trigger_panic = true;
#else
  c.trigger_panic = false;
#endif
  return c;
}
// During the trial a hang restarts the chip (a restart is a failed start): only the calling
// (loop) task is watched, never the idle task, so long animations can't trip it.
inline void startWatchdog() {
  esp_task_wdt_config_t c = {};
  c.timeout_ms = kTrialWatchdogMs;
  c.idle_core_mask = 0;
  c.trigger_panic = true;
  if (esp_task_wdt_reconfigure(&c) == ESP_OK) {
    watchdogChanged() = 1;
  } else if (esp_task_wdt_init(&c) == ESP_OK) {  // the sdkconfig didn't start it
    watchdogChanged() = 2;
  } else {
    return;
  }
  watchdogSubscribed() = esp_task_wdt_add(nullptr) == ESP_OK;
}
inline void stopWatchdog() {
  if (watchdogSubscribed()) esp_task_wdt_delete(nullptr);
  watchdogSubscribed() = false;
  if (watchdogChanged() == 1) {
    esp_task_wdt_config_t c = defaultWatchdog();
    esp_task_wdt_reconfigure(&c);
  } else if (watchdogChanged() == 2) {
    esp_task_wdt_deinit();
  }
  watchdogChanged() = 0;
}
}  // namespace detail

// New program, first thing in setup(): counts this start if the program is on trial. After
// kTrialStarts unconfirmed starts it gives up: marks the trial failed and restarts into the
// updater (which reopens the phone's hotspot). Returns true while on trial.
inline bool trialBegin() {
  Preferences p;
  if (!p.begin(kPrefs, false)) return false;
  if (!p.isKey("trial")) {
    p.end();
    return false;
  }
  const uint8_t starts = static_cast<uint8_t>(p.getUChar("trial", 0) + 1);
  if (starts > kTrialStarts) {
    p.remove("trial");
    p.end();
    const esp_partition_t* updater = updaterPartition();
    Serial.printf("trial: %u starts without running properly, %s\n", static_cast<unsigned>(kTrialStarts),
                  updater != nullptr ? "back to the updater" : "but there is no updater to go back to");
    if (updater != nullptr && p.begin(kPrefs, false)) {
      p.putUChar("failed", 1);
      p.end();
      if (esp_ota_set_boot_partition(updater) == ESP_OK) {
        Serial.flush();
        esp_restart();
      }
    }
    return false;  // nothing to go back to: carry on and hope for the best
  }
  p.putUChar("trial", starts);
  p.end();
  Serial.printf("trial: start %u of %u for this newly installed program\n", static_cast<unsigned>(starts),
                static_cast<unsigned>(kTrialStarts));
  detail::onTrial() = true;
  detail::startWatchdog();
  return true;
}

// The program works (it ran long enough, or it is being switched off / handing over on purpose).
inline void trialConfirm() {
  if (!detail::onTrial()) return;
  detail::onTrial() = false;
  detail::stopWatchdog();
  Preferences p;
  if (p.begin(kPrefs, false)) {
    if (p.isKey("trial")) p.remove("trial");
    p.end();
  }
  Serial.println("trial: confirmed, this program stays");
}

// New program, in loop(): feeds the trial watchdog and confirms after kTrialConfirmMs.
inline void trialLoop() {
  if (!detail::onTrial()) return;
  if (detail::watchdogSubscribed()) esp_task_wdt_reset();
  if (millis() >= kTrialConfirmMs) trialConfirm();
}

// C3Updater: the other slot if it holds a program (the music sketch), else nullptr. A failed
// upload leaves the image's first byte blank (the updater writes it last), so that counts as none,
// and so does a program that failed its trial.
inline const esp_partition_t* otherProgram() {
  const esp_partition_t* other = esp_ota_get_next_update_partition(nullptr);
  if (other == nullptr) return nullptr;
  uint8_t magic = 0;
  esp_app_desc_t desc;
  if (esp_partition_read(other, 0, &magic, 1) != ESP_OK || magic != 0xE9) return nullptr;  // image header
  if (esp_ota_get_partition_description(other, &desc) != ESP_OK) return nullptr;
  if (trialFailed()) return nullptr;
  return other;
}

// Start `part` after the next restart (checks the whole image first). False if it isn't valid.
inline bool bootInto(const esp_partition_t* part) {
  return part != nullptr && esp_ota_set_boot_partition(part) == ESP_OK;
}

}  // namespace mlupdater
