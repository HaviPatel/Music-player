// ota_c3.h — over-the-air updates for NowPlayingC3 (Wi-Fi + the Arduino IDE's network port).
//
// For a battery soldered to the 5V pin: no USB cable after the first upload, so the PC's 5 V
// never meets the battery.
//
//   1. Switch off (hold BOOT 3 s), then hold BOOT 3 s again: "Update mode", let go.
//   2. It restarts with Bluetooth off and Wi-Fi on: it joins OTA_WIFI_SSID, or (empty / not
//      found) makes its own hotspot named like the device (password OTA_AP_PASSWORD).
//   3. Arduino IDE: Tools > Port > the "MusicLink-XXXX" network port, then Upload. It restarts
//      with the new code. BOOT, or 5 minutes without an upload, goes back to normal.
//
// Needs a partition scheme with two big app slots: Tools > Partition Scheme > "Minimal SPIFFS
// (1.9MB APP with OTA/190KB SPIFFS)", also for the one USB upload that puts this on the board.
#pragma once

#include <ArduinoOTA.h>
#include <Preferences.h>
#include <WiFi.h>
#include <esp_mac.h>

namespace ota {

static const char* const kPrefs = "npc3ota";
static const uint32_t kIdleMs = 5UL * 60UL * 1000UL;

// Text lines, top-centred, with the built-in font (same calls on every panel driver).
inline void screen(LGFX& d, const char* title, const char* l1 = "", const char* l2 = "", const char* l3 = "") {
  d.fillScreen(0x0000);
  d.setTextDatum(1);  // top centre
  d.setTextColor(0xFFFF, 0x0000);
  const int cx = d.width() / 2;
  int y = d.height() / 2 - 52;
  d.setTextSize(3);
  d.drawString(title, cx, y);
  d.setTextSize(2);
  y += 40;
  for (const char* s : {l1, l2, l3}) {
    if (s && *s) d.drawString(s, cx, y);
    y += 22;
  }
}

inline void bar(LGFX& d, int percent) {
  const int w = d.width() - 60, x = 30, y = d.height() / 2 + 40;
  d.drawRect(x, y, w, 12, 0xFFFF);
  d.fillRect(x + 2, y + 2, (w - 4) * percent / 100, 8, 0x07E0);
}

// The "hold BOOT while off" hook: remember the request and say so (the screen was asleep).
inline void request(LGFX& d) {
  Preferences p;
  if (p.begin(kPrefs, false)) {
    p.putBool("go", true);
    p.end();
  }
  d.wakeup();
  delay(120);
  screen(d, "Update mode", "let go of BOOT");
}

// True once after request(): the restart that should go into update mode.
inline bool takeRequest() {
  Preferences p;
  if (!p.begin(kPrefs, false)) return false;
  const bool go = p.getBool("go", false);
  if (go) p.remove("go");
  p.end();
  return go;
}

inline void waitReleased(int pin) {
  uint32_t upSince = millis();
  while (millis() - upSince < 50) {
    if (digitalRead(pin) == LOW) upSince = millis();
    delay(5);
  }
}

// Update mode. Never returns: restarts after an upload, on BOOT, or after kIdleMs.
[[noreturn]] inline void run(LGFX& d, const char* configuredName, int bootPin) {
  // Same name as the Bluetooth one (MusicLink.cpp), so it's easy to spot in the IDE.
  char name[32];
  if (configuredName && *configuredName) {
    snprintf(name, sizeof name, "%s", configuredName);
  } else {
    uint8_t mac[6] = {};
    esp_read_mac(mac, ESP_MAC_BT);
    snprintf(name, sizeof name, "MusicLink-%02X%02X", mac[4], mac[5]);
  }
  char host[32];  // network names: letters, digits and '-'
  snprintf(host, sizeof host, "%s", name);
  for (char* c = host; *c; ++c) {
    if (!isalnum(static_cast<unsigned char>(*c))) *c = '-';
  }

  screen(d, "Update mode", "starting Wi-Fi...");
  bool joined = false;
  if (OTA_WIFI_SSID[0]) {
    WiFi.setHostname(host);
    WiFi.mode(WIFI_STA);
    WiFi.begin(OTA_WIFI_SSID, OTA_WIFI_PASSWORD);
    const uint32_t t0 = millis();
    while (WiFi.status() != WL_CONNECTED && millis() - t0 < 20000) delay(100);
    joined = WiFi.status() == WL_CONNECTED;
  }
  char net[48], ip[24];
  if (joined) {
    snprintf(net, sizeof net, "Wi-Fi %s", OTA_WIFI_SSID);
    snprintf(ip, sizeof ip, "%s", WiFi.localIP().toString().c_str());
  } else {  // own hotspot: join it from the PC first
    WiFi.disconnect(true);
    WiFi.mode(WIFI_AP);
    WiFi.softAP(host, OTA_AP_PASSWORD);
    snprintf(net, sizeof net, "join %s", host);
    snprintf(ip, sizeof ip, "password %s", OTA_AP_PASSWORD);
  }
  Serial.printf("update mode: %s, %s, IDE port \"%s\"\n", net, ip, host);

  static bool busy = false;  // static, so the callbacks below can use it without capturing
  ArduinoOTA.setHostname(host);
  if (OTA_PASSWORD[0]) ArduinoOTA.setPassword(OTA_PASSWORD);
  ArduinoOTA.onStart([&d]() {
    busy = true;
    screen(d, "Updating", "don't switch off");
    bar(d, 0);
  });
  ArduinoOTA.onProgress([&d](unsigned int done, unsigned int total) {
    static int last = -1;
    const int pct = total ? static_cast<int>(100ULL * done / total) : 0;
    if (pct != last) {
      last = pct;
      bar(d, pct);
    }
  });
  ArduinoOTA.onEnd([&d]() { screen(d, "Done", "restarting"); });
  ArduinoOTA.onError([&d](ota_error_t err) {
    char why[24];
    snprintf(why, sizeof why, "error %d", static_cast<int>(err));
    screen(d, "Update failed", why, "restarting");
    delay(3000);
    ESP.restart();
  });
  ArduinoOTA.begin();

  screen(d, "Update mode", net, ip, "IDE: Tools > Port");
  pinMode(bootPin, INPUT_PULLUP);
  waitReleased(bootPin);
  const uint32_t readyAt = millis();
  for (;;) {
    ArduinoOTA.handle();
    if (!busy && digitalRead(bootPin) == LOW) {  // cancel: back to normal
      waitReleased(bootPin);
      ESP.restart();
    }
    if (!busy && millis() - readyAt > kIdleMs) ESP.restart();
    delay(10);
  }
}

}  // namespace ota
