// ADD Task Watch - Phase 1 bench prototype (see add-task-watch-requirements.pdf).
// ESP32-C3, SSD1306 128x64 I2C @0x3C (SDA=5, SCL=6).
//
// Flow:  home --press--> task --press--> "Done?" --press--> done --> home (no task)
//        home with no task --press--> smile and nod
//
// Input (no button wired yet):
//   * BOOT button on GPIO9 (active low), if your board has one
//   * serial monitor 115200: Enter = press, "n" = re-arm "Fold laundry", "t <text>" = set task
// Time: flash-time clock (BUILD_EPOCH_LOCAL, set by flash.sh). Swap nowEpoch() for the DS3231.
#include <Wire.h>
#include <Adafruit_GFX.h>
#include <Adafruit_SSD1306.h>
#include <Preferences.h>
#include <time.h>
#include "toaster_faces30.h"

#ifndef BUILD_EPOCH_LOCAL
#define BUILD_EPOCH_LOCAL 0UL
#endif
#define BUTTON_PIN 9          // -1 to disable
#define SPEAKER_SCALE 1       // final scale of the shrunken face (1 or 2)
#define DEFAULT_TASK "Fold laundry"
#define CONFIRM_TIMEOUT_MS 8000

#define SCR_W 128
#define SCR_H 64
#define BOX_W SCR_W
#define BOX_H (SCR_H - 16 * SPEAKER_SCALE - 4)

enum State { HOME, TASK, CONFIRM };

Adafruit_SSD1306 oled(SCR_W, SCR_H, &Wire, -1);
Preferences prefs;
String task;

// ---------- time ----------
// Local wall-clock seconds, treated as UTC so gmtime_r gives local time.
uint32_t nowEpoch() { return BUILD_EPOCH_LOCAL + millis() / 1000; }

// ---------- input ----------
static String lineBuf;
static bool pressQueued = false;

void flushInput() {
  while (Serial.available()) Serial.read();
  lineBuf = "";
  pressQueued = false;
}

void setTask(const String& t) {
  task = t;
  prefs.putString("task", task);
  Serial.printf("task = \"%s\"\n", task.c_str());
}

void handleLine() {
  lineBuf.trim();
  if (lineBuf.length() == 0) pressQueued = true;
  else if (lineBuf == "n") setTask(DEFAULT_TASK);
  else if (lineBuf.startsWith("t ")) setTask(lineBuf.substring(2).substring(0, 40));
  lineBuf = "";
}

// True once per press. Call often.
bool pressed() {
  while (Serial.available()) {
    char c = Serial.read();
    if (c == '\n' || c == '\r') handleLine();
    else if (lineBuf.length() < 60) lineBuf += c;
  }
#if BUTTON_PIN >= 0
  static bool last = true;
  static uint32_t lastChange = 0;
  bool now = digitalRead(BUTTON_PIN);
  if (now != last && millis() - lastChange > 50) {
    lastChange = millis();
    last = now;
    if (!now) pressQueued = true;
  }
#endif
  bool p = pressQueued;
  pressQueued = false;
  return p;
}

// ---------- drawing ----------
void drawFace(Eyes e, Mouth m, int scale, int ox, int oy) {
  for (int y = 0; y < 16; y++) {
    uint32_t row = pgm_read_dword(&FACES[e][m][y]);
    if (!row) continue;
    for (int x = 0; x < 32;) {
      if (!(row >> (31 - x) & 1)) { x++; continue; }
      int run = 1;
      while (x + run < 32 && (row >> (31 - x - run) & 1)) run++;
      oled.fillRect(ox + x * scale, oy + y * scale, run * scale, scale, SSD1306_WHITE);
      x += run;
    }
  }
}

void drawDateTime() {
  static const char* DOW[] = {"Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"};
  static const char* MON[] = {"Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"};
  time_t t = nowEpoch();
  struct tm tm;
  gmtime_r(&t, &tm);
  int h = tm.tm_hour % 12;
  if (h == 0) h = 12;
  char buf[32];
  snprintf(buf, sizeof(buf), "%d:%02d %s, %s %s %d", h, tm.tm_min, tm.tm_hour < 12 ? "AM" : "PM",
           DOW[tm.tm_wday], MON[tm.tm_mon], tm.tm_mday);
  oled.setTextSize(1);
  oled.setTextColor(SSD1306_WHITE);
  oled.setCursor((SCR_W - (int)strlen(buf) * 6) / 2, 4);
  oled.print(buf);
}

// Word-wrap into at most maxLines lines of cols chars. Returns line count, or -1 if it does not fit.
int wrapText(const String& s, int cols, char out[][24], int maxLines) {
  int n = 0, len = 0;
  char cur[24] = "";
  int i = 0;
  while (i < (int)s.length()) {
    while (i < (int)s.length() && s[i] == ' ') i++;
    int j = i;
    while (j < (int)s.length() && s[j] != ' ') j++;
    String word = s.substring(i, j);
    i = j;
    while (word.length() > 0) {
      int need = len ? len + 1 + word.length() : word.length();
      if (need <= cols) {
        if (len) cur[len++] = ' ';
        for (unsigned k = 0; k < word.length(); k++) cur[len++] = word[k];
        cur[len] = 0;
        word = "";
      } else if (len) {
        if (n >= maxLines) return -1;
        strcpy(out[n++], cur); len = 0; cur[0] = 0;
      } else {  // single word longer than a line: hard split
        for (int k = 0; k < cols; k++) cur[k] = word[k];
        cur[cols] = 0; len = cols;
        word = word.substring(cols);
      }
    }
  }
  if (len) { if (n >= maxLines) return -1; strcpy(out[n++], cur); }
  return n;
}

// Text centred in the dialogue box, biggest size that fits. Size 3 only for very short text ("Done?").
void drawBoxText(const String& text, int boxH) {
  char lines[6][24];
  for (int size = 3; size >= 1; size--) {
    if (size == 3 && text.length() > 6) continue;
    int cols = (BOX_W - 12) / (6 * size);
    int maxLines = min(6, (boxH - 8) / (8 * size));
    if (maxLines < 1) continue;
    int n = wrapText(text, cols, lines, maxLines);
    if (n < 0) continue;
    oled.setTextSize(size);
    oled.setTextColor(SSD1306_WHITE);
    int lh = 8 * size, top = (boxH - n * lh) / 2;
    for (int i = 0; i < n; i++) {
      oled.setCursor((BOX_W - (int)strlen(lines[i]) * 6 * size) / 2, top + i * lh);
      oled.print(lines[i]);
    }
    return;
  }
}

// Dialogue box growing out of the speaker face, anchored bottom-left. p = 1..4 (4 = full, with text).
void drawBox(int p, const String& text) {
  int w = max(16, BOX_W * p / 4), h = max(8, BOX_H * p / 4);
  int y = BOX_H - h;
  oled.drawRoundRect(0, y, w, h, min(6, h / 2), SSD1306_WHITE);
  if (p < 4) return;
  oled.drawFastHLine(11, BOX_H, 8, SSD1306_BLACK);               // gap for the tail
  oled.drawLine(10, BOX_H, 15, BOX_H + 3, SSD1306_WHITE);
  oled.drawLine(15, BOX_H + 3, 20, BOX_H, SSD1306_WHITE);
  drawBoxText(text, BOX_H);
}

// ---------- idle behaviour: blink + occasional look ----------
struct Idle {
  bool blinking = false, looking = false;
  int lookDir = 0;
  uint32_t nextBlink = 2500, blinkEnd = 0, nextLook = 7000, lookEnd = 0;
  Eyes eyes(bool allowLook) {
    uint32_t now = millis();
    if (!blinking && now >= nextBlink) { blinking = true; blinkEnd = now + 130; }
    else if (blinking && now >= blinkEnd) { blinking = false; nextBlink = now + random(2500, 5500); }
    if (allowLook) {
      if (!looking && now >= nextLook) { looking = true; lookDir = random(2); lookEnd = now + random(700, 1200); }
      else if (looking && now >= lookEnd) { looking = false; nextLook = now + random(7000, 14000); }
    } else looking = false;
    return blinking ? E_BLINK : looking ? (lookDir ? E_LOOK_R : E_LOOK_L) : E_OPEN;
  }
} idle;

// ---------- scenes ----------
void showHome(Eyes e, int nodY = 0) {
  oled.clearDisplay();
  drawDateTime();
  drawFace(e, M_SMILE, 4, 0, nodY);
  oled.display();
}

void showTask(Eyes e, const String& text) {
  oled.clearDisplay();
  drawBox(4, text);
  drawFace(e, M_SMILE, SPEAKER_SCALE, 0, SCR_H - 16 * SPEAKER_SCALE);
  oled.display();
}

void showFull(Eyes e, Mouth m, int scale) {  // face anchored bottom-left at any scale
  oled.clearDisplay();
  drawFace(e, m, scale, 0, SCR_H - 16 * scale);
  oled.display();
}

// ---------- animations (blocking; input is dropped while they run) ----------
void animTaskIn() {
  const Mouth talk[] = {M_FLAT, M_WIDE_TALK, M_SMALL_O, M_BIG_O, M_WIDE_TALK};
  for (Mouth m : talk) { showFull(E_OPEN, m, 4); delay(170); }
  for (int s = 3; s >= SPEAKER_SCALE; s--) { showFull(E_OPEN, M_SMILE, s); delay(90); }
  for (int p = 1; p <= 4; p++) {
    oled.clearDisplay();
    drawBox(p, task);
    drawFace(E_OPEN, M_SMILE, SPEAKER_SCALE, 0, SCR_H - 16 * SPEAKER_SCALE);
    oled.display();
    delay(80);
  }
}

void animDone() {
  for (int s = SPEAKER_SCALE; s <= 4; s++) { showFull(E_HAPPY, M_SMILE, s); delay(90); }
  delay(1200);
}

void animNod() {
  const int bob[] = {2, 4, 2, 0, 2, 4, 2, 0};
  for (int d : bob) { showHome(E_OPEN, d); delay(110); }
}

// ---------- state machine ----------
State state = HOME;
uint32_t confirmAt = 0;
uint32_t lastMinute = 0xFFFFFFFF;
Eyes lastEyes = E_HALF;   // E_HALF is never produced by idle, so it forces a redraw

void enter(State s) {
  state = s;
  lastEyes = E_HALF;
  lastMinute = 0xFFFFFFFF;
  if (s == CONFIRM) {
    oled.clearDisplay();
    drawBox(4, "Done?");
    drawFace(E_OPEN, M_SMILE, SPEAKER_SCALE, 0, SCR_H - 16 * SPEAKER_SCALE);
    oled.display();
    confirmAt = millis();
  }
}

void setup() {
  Serial.begin(115200);
  Wire.begin(5, 6);
  if (!oled.begin(SSD1306_SWITCHCAPVCC, 0x3C)) { for (;;) delay(1000); }
  Wire.setClock(400000);
#if BUTTON_PIN >= 0
  pinMode(BUTTON_PIN, INPUT_PULLUP);
#endif
  randomSeed(esp_random());
  prefs.begin("watch", false);
  if (!prefs.isKey("init")) { prefs.putString("task", DEFAULT_TASK); prefs.putBool("init", true); }
  task = prefs.getString("task", "");
  Serial.printf("task = \"%s\"\n", task.c_str());
  enter(HOME);   // the stored task waits for a press, as when switched back on
}

void loop() {
  bool press = pressed();
  switch (state) {
    case HOME: {
      Eyes e = idle.eyes(true);
      uint32_t minute = nowEpoch() / 60;
      if (e != lastEyes || minute != lastMinute) { showHome(e); lastEyes = e; lastMinute = minute; }
      if (press) {
        if (task.length()) { animTaskIn(); flushInput(); enter(TASK); }
        else { animNod(); flushInput(); enter(HOME); }
      }
      break;
    }
    case TASK: {
      Eyes e = idle.eyes(false);
      if (e != lastEyes) { showTask(e, task); lastEyes = e; }
      if (press) enter(CONFIRM);
      break;
    }
    case CONFIRM:
      if (press) {
        setTask("");
        animDone();
        flushInput();
        enter(HOME);
      } else if (millis() - confirmAt > CONFIRM_TIMEOUT_MS) {
        enter(TASK);
      }
      break;
  }
  delay(15);
}
