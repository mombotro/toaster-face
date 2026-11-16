// Toaster face + 12-hour clock. SSD1306 128x64 I2C @0x3C on ESP32-C3 (SDA=5, SCL=6).
// Face art uses rows 16-63. Clock sits in rows 0-15 (text size 2).
// Time comes from BUILD_EPOCH_LOCAL (Mac local wall time at flash, set by flash.sh).
// It drifts and resets to flash time on power loss. WiFi/NTP: replace nowEpoch().
#include <Wire.h>
#include <Adafruit_GFX.h>
#include <Adafruit_SSD1306.h>
#include "toaster_faces.h"

#ifndef BUILD_EPOCH_LOCAL
#define BUILD_EPOCH_LOCAL 0UL
#endif

Adafruit_SSD1306 oled(128, 64, &Wire, -1);

static const unsigned char* const TALK[] = {FACE_WIDE_TALK, FACE_SMALL_O, FACE_BIG_O, FACE_WIDE_TALK, FACE_SMALL_O};

// Local wall-clock seconds since 1970 (treated as UTC so gmtime gives local time).
// Hook for later: return NTP-synced local time here.
uint32_t nowEpoch() { return BUILD_EPOCH_LOCAL + millis() / 1000; }

void drawClock() {
  time_t t = nowEpoch();
  struct tm tmv;
  gmtime_r(&t, &tmv);
  int h = tmv.tm_hour % 12;
  if (h == 0) h = 12;
  char buf[8];
  snprintf(buf, sizeof(buf), "%d:%02d", h, tmv.tm_min);
  int16_t x1, y1; uint16_t w, hgt;
  oled.setTextSize(2);
  oled.setTextColor(SSD1306_WHITE);
  oled.getTextBounds(buf, 0, 0, &x1, &y1, &w, &hgt);
  oled.setCursor((128 - w) / 2 - x1, 0);
  oled.print(buf);
}

void show(const unsigned char* bmp) {
  oled.clearDisplay();
  oled.drawBitmap(0, 0, bmp, 128, 64, SSD1306_WHITE);
  drawClock();
  oled.display();
}

void setup() {
  Wire.begin(5, 6);
  if (!oled.begin(SSD1306_SWITCHCAPVCC, 0x3C)) { for (;;) delay(1000); }
  show(FACE_FLAT);
}

void loop() {
  show(FACE_FLAT); delay(2000);
  for (int i = 0; i < 5; i++) { show(TALK[i]); delay(150); }
  show(FACE_SMILE); delay(2000);
}
