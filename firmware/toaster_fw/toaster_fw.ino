// Toaster face demo: SSD1306 128x64 I2C @0x3C on ESP32-C3 default pins (SDA=5, SCL=6).
#include <Wire.h>
#include <Adafruit_GFX.h>
#include <Adafruit_SSD1306.h>
#include "toaster_faces.h"

Adafruit_SSD1306 oled(128, 64, &Wire, -1);

static const unsigned char* const TALK[] = {FACE_WIDE_TALK, FACE_SMALL_O, FACE_BIG_O, FACE_WIDE_TALK, FACE_SMALL_O};

void show(const unsigned char* bmp) {
  oled.clearDisplay();
  oled.drawBitmap(0, 0, bmp, 128, 64, SSD1306_WHITE);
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
