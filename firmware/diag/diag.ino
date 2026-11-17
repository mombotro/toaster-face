// Diagnostic: shows which part of the 128x64 SSD1306 buffer is visible, and
// prints every GPIO that goes low (finds built-in buttons). I2C SDA=5, SCL=6.
#include <Wire.h>
#include <Adafruit_GFX.h>
#include <Adafruit_SSD1306.h>
Adafruit_SSD1306 oled(128, 64, &Wire, -1);
const int PINS[] = {0, 1, 2, 3, 4, 7, 8, 9, 10, 20, 21};
bool last[sizeof(PINS)/sizeof(PINS[0])];
void setup() {
  Serial.begin(115200);
  Wire.begin(5, 6);
  oled.begin(SSD1306_SWITCHCAPVCC, 0x3C);
  oled.clearDisplay();
  oled.drawRect(0, 0, 128, 64, SSD1306_WHITE);          // full buffer edge
  oled.drawRect(28, 24, 72, 40, SSD1306_WHITE);         // 0.42" window (72x40 at 28,24)
  oled.drawLine(0, 0, 127, 63, SSD1306_WHITE);
  oled.drawLine(127, 0, 0, 63, SSD1306_WHITE);
  oled.setTextSize(1); oled.setTextColor(SSD1306_WHITE);
  oled.setCursor(30, 26); oled.print("TL");
  oled.setCursor(84, 26); oled.print("TR");
  oled.setCursor(30, 55); oled.print("BL");
  oled.setCursor(84, 55); oled.print("BR");
  oled.display();
  for (unsigned i = 0; i < sizeof(PINS)/sizeof(PINS[0]); i++) { pinMode(PINS[i], INPUT_PULLUP); last[i] = digitalRead(PINS[i]); }
}
void loop() {
  for (unsigned i = 0; i < sizeof(PINS)/sizeof(PINS[0]); i++) {
    bool v = digitalRead(PINS[i]);
    if (v != last[i]) { last[i] = v; Serial.printf("GPIO%d %s\n", PINS[i], v ? "HIGH" : "LOW"); delay(20); }
  }
  delay(5);
}
