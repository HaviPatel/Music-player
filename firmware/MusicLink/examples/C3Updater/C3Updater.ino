/*
  MusicLink — C3Updater  (Wi-Fi updates for NowPlayingC3 on the ESP32-C3 SuperMini)

  A small second program that sits next to NowPlayingC3 on the C3 (the default partition scheme
  has two program slots). NowPlayingC3 has no Wi-Fi in it: Wi-Fi would cost it ~26 KB of RAM,
  which the album covers need. So for an update it starts this program, which takes the new
  NowPlayingC3 over Wi-Fi from the Arduino IDE and then starts it.

  Put it on once (the only USB upload, well under a minute):
    1. Copy your NowPlayingC3 config.h into this folder (replace the one here: it's the same
       file) and fill in OTA_WIFI_SSID / OTA_WIFI_PASSWORD at its end. Left "", the board makes
       its own hotspot instead (password OTA_AP_PASSWORD).
    2. Board "ESP32C3 Dev Module", USB CDC On Boot "Enabled", Partition Scheme "Default". Upload
       over USB, then unplug. The screen says "Update mode" and "Upload NowPlayingC3".
    3. Open NowPlayingC3, Tools > Port > the "MusicLink-XXXX" network port, Upload.
  Every update after that: switch off (hold BOOT 3 s), hold BOOT 3 s again ("Update mode"), let
  go, then upload NowPlayingC3 to the network port. BOOT, or 5 minutes without an upload, goes
  back to the music unchanged.

  Or from the phone (2.0): the Music Link app's Library asks NowPlayingC3 over Bluetooth, which
  starts this program for the phone. It then opens its own hotspot (named like the device, the
  password is a secret the phone made up) and takes the program over HTTP (PROTOCOL.md §10.3):
    GET  http://192.168.4.1/info     what's installed, how much fits
    POST http://192.168.4.1/update   the program (multipart), headers X-Secret / X-Size / X-MD5
  After every install the new program is on trial: if it doesn't run properly three starts in
  a row it comes back here, to the same hotspot, and the phone can install another one.

  Libraries: LovyanGFX 1.2.x and MusicLink (for MusicLinkUpdater.h; MusicLink needs
  NimBLE-Arduino installed, though this sketch doesn't use Bluetooth).
*/
#include <ArduinoOTA.h>
#include <MusicLinkUpdater.h>
#include <Update.h>
#include <WebServer.h>
#include <WiFi.h>
#include <driver/gpio.h>
#include <esp_mac.h>
#include <esp_sleep.h>
#include <esp_system.h>

#include "config.h"

// Defaults, so a config.h from an older NowPlayingC3 works too.
#ifndef DISPLAY_ROTATION
#define DISPLAY_ROTATION 0
#endif
#ifndef TFT_BACKLIGHT_PIN
#define TFT_BACKLIGHT_PIN 3
#endif
#ifndef BACKLIGHT_LEVEL
#define BACKLIGHT_LEVEL 170
#endif
#ifndef BACKLIGHT_PWM_HZ
#define BACKLIGHT_PWM_HZ 12000
#endif
#ifndef BOOT_BUTTON_PIN
#define BOOT_BUTTON_PIN 9
#endif
#ifndef DEVICE_NAME
#define DEVICE_NAME nullptr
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
#include "display_c3.h"

#if !defined(CONFIG_IDF_TARGET_ESP32C3)
#error "C3Updater is the Wi-Fi updater for NowPlayingC3 on an ESP32-C3."
#endif
#if BOOT_BUTTON_PIN < 0
#error "C3Updater needs the BOOT button (BOOT_BUTTON_PIN): it is how update mode starts and ends."
#endif

#define C3UPDATER_VERSION "2.1"

static const uint32_t kIdleMs = 5UL * 60UL * 1000UL;  // no upload for this long: back to the music

LGFX display;
static WebServer http(80);            // installs from the phone (phone mode only)
static char host[33];                 // the IDE's network port, and the hotspot's name
static char how1[48], how2[40];       // how to reach it (shown on the screen)
static volatile bool busy = false;    // an upload is running
static int lastPct = -1;
static uint32_t idleSince = 0;
static bool phoneMode = false;        // started by the phone: own hotspot + HTTP
static char phoneSecret[64];          // the hotspot password and the upload key

// Text lines, centred, built-in font: up to 13 characters across in the title and 20 in the
// lines below (portrait). Small 128 px wide panels get the next size down (same text fits).
static void screen(const char* title, const char* l1 = "", const char* l2 = "", const char* l3 = "") {
  const int t = display.width() < 200 ? 2 : 3;
  display.fillScreen(0x0000);
  display.setTextDatum(1);  // top centre
  display.setTextColor(0xFFFF, 0x0000);
  const int cx = display.width() / 2;
  int y = display.height() / 2 - 52 * t / 3;
  display.setTextSize(t);
  display.drawString(title, cx, y);
  display.setTextSize(t - 1);
  y += 40 * t / 3;
  for (const char* s : {l1, l2, l3}) {
    if (s && *s) display.drawString(s, cx, y);
    y += 11 * (t - 1);
  }
}

static void bar(int percent) {
  const int w = display.width() - 60, x = 30, y = display.height() / 2 + 40;
  display.drawRect(x, y, w, 12, 0xFFFF);
  display.fillRect(x + 2, y + 2, (w - 4) * percent / 100, 8, 0x07E0);
}

static void backlight(int level) {
#if TFT_BACKLIGHT_PIN >= 0 && ESP_ARDUINO_VERSION_MAJOR >= 3
  ledcWrite(TFT_BACKLIGHT_PIN, static_cast<uint32_t>(level));
#elif TFT_BACKLIGHT_PIN >= 0
  ledcWrite(0, static_cast<uint32_t>(level));
#else
  (void)level;
#endif
}

// BOOT is a strapping pin: never restart while it's held (that could start the download mode).
static void waitBootReleased() {
  uint32_t upSince = millis();
  for (;;) {
    if (digitalRead(BOOT_BUTTON_PIN) == LOW) upSince = millis();
    else if (millis() - upSince >= 50) return;
    delay(5);
  }
}

static void showReady() {
  if (phoneMode) {
    if (mlupdater::trialFailed()) {  // the last install didn't start: say so, offer another try
      screen("Didn't start", "install again from", "the Music Link app", how1);
    } else {
      screen("Update mode", "installing from", "your phone", how1);
    }
    return;
  }
  const bool music = mlupdater::otherProgram() != nullptr;
  screen("Update mode", how1, how2, music ? "IDE: Tools > Port" : "Upload NowPlayingC3");
}

// Back to the music without an update. Returns only if there's no music program to go back to
// (not uploaded yet, or a failed upload broke it).
static void backToMusic() {
  if (!mlupdater::bootInto(mlupdater::otherProgram())) return;
  mlupdater::endPhoneSession();
  Serial.println("updater: back to the music");
  screen("Back to music");
  waitBootReleased();
  esp_restart();
}

// Off like NowPlayingC3's off (screen and Wi-Fi off, light sleep) instead of draining the battery
// with Wi-Fi on. BOOT switches it on again, into update mode. Never returns (it ends in a
// restart); no [[noreturn]] here, because the prototype Arduino writes for it wouldn't have it.
static void sleepUntilBoot() {
  Serial.println("updater: off (press BOOT for update mode)");
  backlight(0);
  display.sleep();
  WiFi.mode(WIFI_OFF);
  waitBootReleased();  // a held button would wake it straight away
  Serial.flush();
  gpio_wakeup_enable(static_cast<gpio_num_t>(BOOT_BUTTON_PIN), GPIO_INTR_LOW_LEVEL);
  esp_sleep_enable_gpio_wakeup();
  esp_light_sleep_start();
  waitBootReleased();
  esp_restart();
}

static void startWiFi() {
  // For the phone: its own hotspot, named (host) and locked the way NowPlayingC3 told the phone.
  if (phoneMode) {
    WiFi.mode(WIFI_AP);
    WiFi.softAP(host, phoneSecret);
    WiFi.setTxPower(WIFI_POWER_8_5dBm);
    snprintf(how1, sizeof how1, "%s", host);
    how2[0] = '\0';
    Serial.printf("updater: for the phone, hotspot %s, %s\n", host, WiFi.softAPIP().toString().c_str());
    return;
  }

  // Same name as the Bluetooth one (MusicLink.cpp), so it's easy to spot in the IDE.
  const char* configured = DEVICE_NAME;
  char name[32];
  if (configured && *configured) {
    snprintf(name, sizeof name, "%s", configured);
  } else {
    uint8_t mac[6] = {};
    esp_read_mac(mac, ESP_MAC_BT);
    snprintf(name, sizeof name, "MusicLink-%02X%02X", mac[4], mac[5]);
  }
  mlupdater::hotspotName(name, host, sizeof host);  // network names: letters, digits and '-'

  // Many C3 SuperMinis don't connect at full transmit power (antenna too close to the chip);
  // 8.5 dBm works and is plenty across a room. It also draws less from the battery.
  bool joined = false;
  if (OTA_WIFI_SSID[0]) {
    screen("Update mode", "joining Wi-Fi", OTA_WIFI_SSID);
    WiFi.setHostname(host);
    WiFi.mode(WIFI_STA);
    WiFi.setTxPower(WIFI_POWER_8_5dBm);
    WiFi.begin(OTA_WIFI_SSID, OTA_WIFI_PASSWORD);
    const uint32_t t0 = millis();
    while (WiFi.status() != WL_CONNECTED && millis() - t0 < 20000) delay(100);
    joined = WiFi.status() == WL_CONNECTED;
  }
  if (joined) {
    snprintf(how1, sizeof how1, "Wi-Fi %s", OTA_WIFI_SSID);
    snprintf(how2, sizeof how2, "%s", WiFi.localIP().toString().c_str());
  } else {  // own hotspot: join it from the PC first
    if (OTA_WIFI_SSID[0]) WiFi.disconnect(true);
    WiFi.mode(WIFI_AP);
    WiFi.softAP(host, OTA_AP_PASSWORD);
    WiFi.setTxPower(WIFI_POWER_8_5dBm);
    snprintf(how1, sizeof how1, "join %s", host);
    snprintf(how2, sizeof how2, "password %s", OTA_AP_PASSWORD);
  }
  Serial.printf("updater: %s, %s, IDE port \"%s\"\n", how1, how2, host);
}

static void startOta() {
  ArduinoOTA.setHostname(host);
  if (OTA_PASSWORD[0]) ArduinoOTA.setPassword(OTA_PASSWORD);
  ArduinoOTA.onStart([]() {
    busy = true;
    lastPct = -1;
    screen("Updating", "don't switch off");
    bar(0);
  });
  ArduinoOTA.onProgress([](unsigned int done, unsigned int total) {
    const int pct = total ? static_cast<int>(100ULL * done / total) : 0;
    if (pct != lastPct) {
      lastPct = pct;
      bar(pct);
    }
  });
  // Done: the new NowPlayingC3 is set to start (on trial) and ArduinoOTA restarts into it.
  ArduinoOTA.onEnd([]() {
    if (!mlupdater::startTrial()) {
      // without the safety net written down, don't start it: stay in update mode after the restart
      mlupdater::bootInto(esp_ota_get_running_partition());
      Serial.println("updater: couldn't note down the trial, not starting the new program");
      screen("Update failed", "storage error", "upload again");
      return;
    }
    mlupdater::endPhoneSession();
    screen("Done", "starting the music");
  });
  ArduinoOTA.onError([](ota_error_t err) {  // stays in update mode: just upload again
    char why[24];
    snprintf(why, sizeof why, "error %d", static_cast<int>(err));
    Serial.printf("updater: upload failed, %s\n", why);
    screen("Update failed", why, "upload again");
    delay(3000);
    busy = false;
    idleSince = millis();
    showReady();
  });
  ArduinoOTA.begin();
}

// ---------------------------------------------------------------------------------------------
// Installs from the phone (PROTOCOL.md §10.3)
// ---------------------------------------------------------------------------------------------
static String uploadError;     // "" = fine so far
static bool uploadStarted = false;
static bool uploadOk = false;
static size_t uploadSize = 0;  // X-Size (0 = not given)
static size_t uploadDone = 0;

static void replyJson(int code, const String& body) {
  http.sendHeader("Connection", "close");
  http.send(code, "application/json", body);
}

static String jsonText(const String& s) {  // a JSON string literal (names here are plain ASCII)
  String out = "\"";
  for (size_t i = 0; i < s.length(); ++i) {
    const char c = s[i];
    if (c == '"' || c == '\\') out += '\\';
    if (static_cast<unsigned char>(c) >= 0x20) out += c;
  }
  return out + "\"";
}

static void handleInfo() {
  const esp_partition_t* target = esp_ota_get_next_update_partition(nullptr);
  String program;
  esp_app_desc_t desc;
  if (target != nullptr && esp_ota_get_partition_description(target, &desc) == ESP_OK) program = desc.project_name;
  String j = "{\"updater\":\"C3Updater " C3UPDATER_VERSION "\",\"api\":";
  j += String(static_cast<int>(mlupdater::kApiPhone));
  j += ",\"name\":" + jsonText(host);
  j += ",\"slotBytes\":" + String(target != nullptr ? static_cast<unsigned long>(target->size) : 0UL);
  j += ",\"program\":" + jsonText(program);
  j += String(",\"failed\":") + (mlupdater::trialFailed() ? "true" : "false") + "}";
  idleSince = millis();
  replyJson(200, j);
}

// The file part of POST /update, piece by piece (HTTP_UPLOAD_BUFLEN bytes at a time).
static void handleUploadPart() {
  HTTPUpload& up = http.upload();
  switch (up.status) {
    case UPLOAD_FILE_START: {
      uploadStarted = true;
      uploadOk = false;
      uploadError = "";
      uploadDone = 0;
      if (!http.hasHeader("X-Secret") || http.header("X-Secret") != phoneSecret) {
        uploadError = "wrong secret";
        return;
      }
      uploadSize = static_cast<size_t>(http.header("X-Size").toInt());
      const esp_partition_t* target = esp_ota_get_next_update_partition(nullptr);
      if (target == nullptr || uploadSize > target->size) {
        uploadError = "too big for this board";
        return;
      }
      if (!Update.begin(uploadSize > 0 ? uploadSize : UPDATE_SIZE_UNKNOWN, U_FLASH)) {
        uploadError = Update.errorString();
        return;
      }
      const String md5 = http.header("X-MD5");
      if (md5.length() == 32) Update.setMD5(md5.c_str());
      busy = true;
      lastPct = -1;
      Serial.printf("updater: installing from the phone, %u bytes\n", static_cast<unsigned>(uploadSize));
      screen("Updating", "don't switch off");
      bar(0);
      break;
    }
    case UPLOAD_FILE_WRITE:
      if (uploadError.length() > 0 || !Update.isRunning()) return;
      if (Update.write(up.buf, up.currentSize) != up.currentSize) {
        uploadError = Update.errorString();
        Update.abort();
        return;
      }
      uploadDone += up.currentSize;
      if (uploadSize > 0) {
        const int pct = static_cast<int>(100ULL * uploadDone / uploadSize);
        if (pct != lastPct) {
          lastPct = pct;
          bar(pct > 100 ? 100 : pct);
        }
      }
      break;
    case UPLOAD_FILE_END:
      if (uploadError.length() > 0 || !Update.isRunning()) return;
      if (uploadSize > 0 && uploadDone != uploadSize) {
        uploadError = "size mismatch";
        Update.abort();
        return;
      }
      // checks the MD5 and the image, then sets it to start next
      if (!Update.end(uploadSize == 0)) {
        uploadError = Update.errorString();
        return;
      }
      uploadOk = true;
      break;
    case UPLOAD_FILE_ABORTED:
      // The phone went away mid-upload. The web server drops the request, so handleUploadDone()
      // won't run: tidy up here, or "busy" would block BOOT and the idle timeout until a restart.
      if (Update.isRunning()) Update.abort();
      Serial.println("updater: install from the phone interrupted");
      uploadStarted = false;
      uploadOk = false;
      uploadError = "";
      if (busy) {
        screen("Update failed", "connection lost", "try again");
        delay(1500);
        busy = false;
        showReady();
      }
      idleSince = millis();
      break;
    default:
      break;
  }
}

// After the whole request: answer, then start the new program (or stay, ready for another try).
static void handleUploadDone() {
  if (!uploadStarted && uploadError.length() == 0) uploadError = "no program in the request";
  const bool ok = uploadOk;
  const String why = uploadError;
  uploadStarted = false;
  uploadOk = false;
  uploadError = "";
  if (ok && !mlupdater::startTrial()) {  // the new program has to prove itself (MusicLinkUpdater.h)
    // Without the trial written down it would start with no way back: keep the updater instead.
    mlupdater::bootInto(esp_ota_get_running_partition());
    replyJson(500, "{\"ok\":false,\"error\":\"couldn't note down the trial (storage)\"}");
    screen("Update failed", "storage error", "try again");
    delay(1500);
    busy = false;
    idleSince = millis();
    showReady();
    return;
  }
  if (ok) {
    mlupdater::endPhoneSession();
    replyJson(200, "{\"ok\":true}");
    Serial.println("updater: installed from the phone, starting it");
    screen("Done", "starting it");
    delay(800);  // let the answer reach the phone
    esp_restart();
  }
  Serial.printf("updater: install from the phone failed: %s\n", why.c_str());
  // 403, not 401: a 401 asks HTTP clients to log in, and some then retry instead of reporting it
  replyJson(why == "wrong secret" ? 403 : 400, "{\"ok\":false,\"error\":" + jsonText(why) + "}");
  screen("Update failed", why.c_str(), "try again");
  delay(1500);
  busy = false;
  idleSince = millis();
  showReady();
}

static void startHttp() {
  static const char* keys[] = {"X-Secret", "X-Size", "X-MD5"};
  http.collectHeaders(keys, sizeof keys / sizeof keys[0]);
  http.on("/info", HTTP_GET, handleInfo);
  http.on("/update", HTTP_POST, handleUploadDone, handleUploadPart);
  http.onNotFound([]() { replyJson(404, "{\"ok\":false,\"error\":\"not found\"}"); });
  http.begin();
}

void setup() {
  Serial.begin(115200);
  delay(300);  // USB CDC: give the PC a moment to open the port
  Serial.println("\n=== MusicLink C3Updater ===");
  pinMode(BOOT_BUTTON_PIN, INPUT_PULLUP);

  display.init();
  display.setRotation(DISPLAY_ROTATION);
  display.fillScreen(0);
#if TFT_BACKLIGHT_PIN >= 0 && ESP_ARDUINO_VERSION_MAJOR >= 3
  ledcAttach(TFT_BACKLIGHT_PIN, BACKLIGHT_PWM_HZ, 8);
#elif TFT_BACKLIGHT_PIN >= 0
  ledcSetup(0, BACKLIGHT_PWM_HZ, 8);
  ledcAttachPin(TFT_BACKLIGHT_PIN, 0);
#endif
  backlight(BACKLIGHT_LEVEL);

  // A nearly empty battery restarted it (Wi-Fi draws a lot): back to the music, which shows
  // "Battery low" and switches off if it happens there too.
  if (esp_reset_reason() == ESP_RST_BROWNOUT) {
    backToMusic();
    screen("Battery low", "charge it, then", "press BOOT");
    delay(2500);
    sleepUntilBoot();
  }

  // So NowPlayingC3's "update mode" can find this program (and knows it's still this one, and
  // that it takes installs from the phone).
  if (!mlupdater::recordUpdater()) Serial.println("updater: couldn't note down this program's slot");

  // Started for the phone? Or did the last program it installed fail its trial? Then the
  // phone's hotspot (the phone may still be waiting, or will try again).
  char ssid[33] = {};
  phoneMode = mlupdater::takePhoneRequest(ssid, sizeof ssid, phoneSecret, sizeof phoneSecret);
  if (!phoneMode && mlupdater::trialFailed()) {
    phoneMode = mlupdater::phoneCredentials(ssid, sizeof ssid, phoneSecret, sizeof phoneSecret);
    Serial.println("updater: the last install didn't start properly");
  }

  if (phoneMode) snprintf(host, sizeof host, "%s", ssid);  // exactly the name the phone was given
  startWiFi();
  if (phoneMode) startHttp();
  startOta();
  showReady();
  waitBootReleased();
  idleSince = millis();
}

void loop() {
  ArduinoOTA.handle();
  if (phoneMode) http.handleClient();
  // BOOT, or nobody uploading for a while: back to the music. With no music program to go back
  // to, switch off instead.
  if (!busy && (digitalRead(BOOT_BUTTON_PIN) == LOW || millis() - idleSince > kIdleMs)) {
    backToMusic();
    sleepUntilBoot();
  }
  delay(10);
}
