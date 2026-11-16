#include <Wire.h>
void setup() { Serial.begin(115200); }
void loop() {
  delay(3000);
  Serial.println("SCAN START");
  const int pins[] = {0,1,2,3,4,5,6,7,8,9,10,20,21};
  const int n = sizeof(pins)/sizeof(pins[0]);
  for (int a = 0; a < n; a++) for (int b = 0; b < n; b++) {
    if (a == b) continue;
    Wire.end();
    if (!Wire.begin(pins[a], pins[b])) continue;
    for (int addr = 1; addr < 127; addr++) {
      Wire.beginTransmission(addr);
      if (Wire.endTransmission() == 0) {
        Serial.printf("FOUND 0x%02X SDA=%d SCL=%d\n", addr, pins[a], pins[b]);
      }
    }
  }
  Serial.println("SCAN DONE");
}
