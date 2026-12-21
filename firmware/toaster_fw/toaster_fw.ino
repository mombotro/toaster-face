// ADD Task Watch - Phase 1 bench prototype (see add-task-watch-requirements.pdf).
// ESP32-C3. Display, picked at build time:
//   default            SSD1306 I2C @0x3C on SDA=5/SCL=6
//   -DDISPLAY_SH1106   1.3" SH1106 I2C @0x3C on SDA=0/SCL=1 (flash.sh --sh1106, untested)
//   -DDISPLAY_ST7735   1.44" ST7735 128x128 SPI: SCK=3 MOSI=4 DC=0 RST=5 CS=2 (flash.sh --st7735)
//
// Two screen profiles (flash.sh picks one):
//   default      128x64 OLED: date/time on top, face below.
//   PROFILE_SMALL  0.42" OLED, a 72x40 window at (28,24) of the 128x64 buffer. No date/time.
//
// Flow:  home --press--> task --press--> "Done?" --press--> done --> home (no task)
//        home with no task --press--> smile and nod
//
// New task: a phone writes one short text over BLE, or POSTs it over Wi-Fi (see those sections).
// It replaces the stored task. The waving hand shows on the home screen until the task is opened.
// A task can carry a chore icon (id 1..ICON_COUNT, see toaster_icons.h). BLE write format:
//   [0x01, icon_id] + UTF-8 text   (icon optional; text may be empty for an icon-only task)
// Wi-Fi (off by default, -DENABLE_WIFI=1): POST /task?icon=N with the text as the body.
// Time: the phone writes local wall-clock seconds (uint32 LE) to the time characteristic.
// Status: [hasTask, doneCount] is readable and notifies on change; doneCount rises each time
// the child marks a task done, so the phone can notify and send the next task.
//
// Input:
//   * BOOT button on GPIO9 (active low); K1 on GPIO8 for the ST7735 board
//   * ST7735 board only: K2 on GPIO10 changes the screen colour (saved across power-off);
//     hold BOOT (GPIO9) 2 s for soft off, press BOOT to wake
//   * serial monitor 115200: Enter = press, "n" = re-arm "Fold laundry", "t <text>" = set task
// Time (default profile): flash-time clock (BUILD_EPOCH_LOCAL, set by flash.sh). Swap nowEpoch() for the DS3231.
#include <Wire.h>
#include <Adafruit_GFX.h>
#if defined(DISPLAY_ST7735)
// ESP32-C3 dev board with a built-in 1.44" ST7735 128x128 colour TFT (SPI). Backlight on GPIO6.
// The firmware draws monochrome frames into a 128x128 off-screen canvas (square profile:
// time above the 4x face, date below); display() pushes it to the panel in cyan.
#include <SPI.h>
#include <Adafruit_ST7735.h>
#define SSD1306_WHITE 1
#define SSD1306_BLACK 0
#define TFT_SCK 3
#define TFT_MOSI 4
#define TFT_DC 0
#define TFT_RST 5
#define TFT_CS 2
#define BUTTON_PIN 8                 // K1 (active low) is the action button on this board
#define COLOR_PIN 10                 // K2 (active low) steps through COLORS; the choice is saved
#define POWER_PIN 9                  // BOOT: hold POWER_HOLD_MS for soft off, press to wake
#define POWER_HOLD_MS 2000
#define BL_PIN 6                     // backlight, active high (LOW = off)
// Foreground colours (RGB565). The first is cyan #31D8FF, the spec's look.
static const uint16_t COLORS[] = {0x36DF /*cyan*/, 0xFFFF /*white*/, 0x07E0 /*green*/,
                                  0xFD80 /*amber*/, 0xFB78 /*pink*/};
#define COLOR_COUNT (sizeof(COLORS) / sizeof(COLORS[0]))
#define TFT_BG ST77XX_BLACK
#elif defined(DISPLAY_SH1106)
// ESP32-C3 Super Mini + 1.3" SH1106 128x64 (requirements doc): I2C SDA=GPIO0, SCL=GPIO1.
#include <Adafruit_SH110X.h>
#define SSD1306_WHITE SH110X_WHITE
#define SSD1306_BLACK SH110X_BLACK
#define I2C_SDA 0
#define I2C_SCL 1
#else
// Bench boards with a built-in SSD1306: I2C SDA=GPIO5, SCL=GPIO6.
#include <Adafruit_SSD1306.h>
#define I2C_SDA 5
#define I2C_SCL 6
#endif
#include <Preferences.h>
#include <time.h>
#include <NimBLEDevice.h>
#ifndef ENABLE_WIFI
#define ENABLE_WIFI 0              // Wi-Fi sync is off for now; build with -DENABLE_WIFI=1 to turn it on
#endif
#if ENABLE_WIFI && __has_include("secrets.h")
#include "secrets.h"        // WIFI_SSID, WIFI_PASS (gitignored)
#define HAVE_WIFI 1
#include <WiFi.h>
#include <WebServer.h>
#include <ESPmDNS.h>
#endif
#include "toaster_faces30.h"
#include "toaster_icons.h"
#include "wave_hands.h"

#ifndef BUILD_EPOCH_LOCAL
#define BUILD_EPOCH_LOCAL 0UL
#endif
#ifndef BUTTON_PIN
#define BUTTON_PIN 9          // BOOT button; -1 to disable
#endif
#define DEFAULT_TASK "Fold laundry"
#define TASK_TIMEOUT_MS 8000      // task screen goes back to the face after this
#define CONFIRM_TIMEOUT_MS 8000   // so does "Done?" if nobody presses

// ---- screen profile. All X/Y below are relative to the visible viewport. ----
#ifdef PROFILE_SMALL
  #define VIEW_X 28
  #define VIEW_Y 24
  #define VIEW_W 72
  #define VIEW_H 40
  #define SHOW_DATE 0
  #define HOME_SCALE 3                 // face at 3x: its content (x15-56, y4-37) fits the window
  #define HOME_OX (-12)
  #define HOME_OY (-8)
  #define SPK_OX (-9)                  // shrunken 1x face, content hugging bottom-left
  #define SPK_OY (VIEW_H - 16)
  #define BOX_X 16                     // dialogue box right of the face, tail pointing left
  #define BOX_Y 0
  #define BOX_W (VIEW_W - 16)
  #define BOX_H VIEW_H
  #define TAIL_LEFT 1
  #define NOD_STEP 1
  #define CONFIRM_FULLBOX 1            // "Done?" gets the whole window so it can be size 2
  #define ICON_ONLY 1                  // task box shows just the icon when there is one
  #define WV_SCALE 2                   // hand from the 8x8 frames at 2x (16x16), face nudged left to make room
  #define WV_X1 54
  #define WV_X2 53                     // half a cell (1px at 2x) left of frame 1, so the wrist stays put
  #define WV_Y 16
  #define WV_FACE_SHIFT (-6)
#elif defined(DISPLAY_ST7735)
  // 128x128 square: time in rows 0-31, the 4x face in rows 32-95, date in rows 96-127.
  #define VIEW_X 0
  #define VIEW_Y 0
  #define VIEW_W 128
  #define VIEW_H 128
  #define SHOW_DATE 1
  #define SQUARE_CLOCK 1               // time above the face, date below (drawDateTime)
  #define HOME_SCALE 4
  #define HOME_OX 0
  #define HOME_OY 32
  #define SPK_OX 0
  #define SPK_OY (VIEW_H - 16)
  #define BOX_X 0
  #define BOX_Y 0
  #define BOX_W VIEW_W
  #define BOX_H (VIEW_H - 16 - 4)      // tall box: task text at size 2-3
  #define TAIL_LEFT 0
  #define NOD_STEP 2
  #define CONFIRM_FULLBOX 0
  #define ICON_ONLY 0
  #define WV_SCALE 4
  #define WV_X1 WAVE_F1_X
  #define WV_X2 WAVE_F2_X
  #define WV_Y (WAVE_Y + HOME_OY)      // the hand moves down with the face
  #define WV_FACE_SHIFT 0
#else
  #define VIEW_X 0
  #define VIEW_Y 0
  #define VIEW_W 128
  #define VIEW_H 64
  #define SHOW_DATE 1
  #define HOME_SCALE 4
  #define HOME_OX 0
  #define HOME_OY 0
  #define SPK_OX 0
  #define SPK_OY (VIEW_H - 16)
  #define BOX_X 0
  #define BOX_Y 0
  #define BOX_W VIEW_W
  #define BOX_H (VIEW_H - 16 - 4)
  #define TAIL_LEFT 0
  #define NOD_STEP 2
  #define CONFIRM_FULLBOX 0
  #define ICON_ONLY 0                  // icon left, text right
  #define WV_SCALE 4                   // wave_hands.h placement: wrist at (112,48), frames 94 / 92, y 16
  #define WV_X1 WAVE_F1_X
  #define WV_X2 WAVE_F2_X
  #define WV_Y WAVE_Y
  #define WV_FACE_SHIFT 0
#endif
#ifndef SQUARE_CLOCK
#define SQUARE_CLOCK 0
#endif


enum State { HOME, TASK, CONFIRM };

#if defined(DISPLAY_ST7735)
class TftScreen : public GFXcanvas1 {
 public:
  TftScreen() : GFXcanvas1(128, 128), tft(&SPI, TFT_CS, TFT_DC, TFT_RST) {}
  bool begin() {
    SPI.begin(TFT_SCK, -1, TFT_MOSI, TFT_CS);
    tft.initR(INITR_144GREENTAB);
    tft.fillScreen(TFT_BG);
#if BL_PIN >= 0
    pinMode(BL_PIN, OUTPUT); digitalWrite(BL_PIN, HIGH);
#endif
    return true;
  }
  void clearDisplay() { fillScreen(0); }
  void setColor(uint16_t c) { fg = c; }
  void sleep(bool on) {                // panel off + sleep (and backlight off, if it has a pin)
    if (on) {
      tft.enableDisplay(false);
      tft.enableSleep(true);
#if BL_PIN >= 0
      digitalWrite(BL_PIN, LOW);
      gpio_hold_en((gpio_num_t)BL_PIN);  // light sleep swaps pins to a floating sleep config; hold it low
#endif
    } else {
#if BL_PIN >= 0
      gpio_hold_dis((gpio_num_t)BL_PIN);
      digitalWrite(BL_PIN, HIGH);
#endif
      tft.enableSleep(false);
      delay(120);                      // ST7735: wait after sleep-out before the next command
      tft.enableDisplay(true);
    }
  }
  void display() {                     // one window write: 128x128 1-bit -> RGB565
    static uint16_t line[128];
    const uint8_t *buf = getBuffer();
    tft.startWrite();
    tft.setAddrWindow(0, 0, 128, 128);
    for (int y = 0; y < 128; y++) {
      for (int x = 0; x < 128; x++) line[x] = (buf[y * 16 + x / 8] & (0x80 >> (x & 7))) ? fg : TFT_BG;
      tft.writePixels(line, 128);
    }
    tft.endWrite();
  }
 private:
  Adafruit_ST7735 tft;
  uint16_t fg = COLORS[0];
};
TftScreen oled;
#elif defined(DISPLAY_SH1106)
Adafruit_SH1106G oled(128, 64, &Wire, -1);
#else
Adafruit_SSD1306 oled(128, 64, &Wire, -1);
#endif
Preferences prefs;
String task;
int taskIcon = 0;                // 0 = none, else 1..ICON_COUNT
bool hasTask() { return task.length() > 0 || taskIcon > 0; }
uint8_t doneCount = 0;          // rises on each completed task; persisted
void publishStatus();

// ---------- time ----------
// Local wall-clock seconds, treated as UTC so gmtime_r gives local time.
static uint32_t timeBase = BUILD_EPOCH_LOCAL;      // local seconds at millis() == 0; set by BLE time sync
uint32_t nowEpoch() { return timeBase + millis() / 1000; }

// ---------- input ----------
static String lineBuf;
static bool pressQueued = false;

void flushInput() {
  while (Serial.available()) Serial.read();
  lineBuf = "";
  pressQueued = false;
}

void setTask(const String& t, int icon = 0) {
  if (icon < 0 || icon > ICON_COUNT) icon = 0;
  taskIcon = icon;
  prefs.putInt("icon", taskIcon);
  task = t;
  prefs.putString("task", task);
  Serial.printf("task = \"%s\"\n", task.c_str());
}

void handleLine() {
  lineBuf.trim();
  if (lineBuf.length() == 0) pressQueued = true;
  else if (lineBuf == "n") { setTask(DEFAULT_TASK); publishStatus(); }
  else if (lineBuf.startsWith("t ")) { setTask(lineBuf.substring(2).substring(0, 40)); publishStatus(); }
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

// ---------- drawing (x/y relative to the viewport) ----------
void drawFace(Eyes e, Mouth m, int scale, int ox, int oy) {
  for (int y = 0; y < 16; y++) {
    uint32_t row = pgm_read_dword(&FACES[e][m][y]);
    if (!row) continue;
    for (int x = 0; x < 32;) {
      if (!(row >> (31 - x) & 1)) { x++; continue; }
      int run = 1;
      while (x + run < 32 && (row >> (31 - x - run) & 1)) run++;
      oled.fillRect(VIEW_X + ox + x * scale, VIEW_Y + oy + y * scale, run * scale, scale, SSD1306_WHITE);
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
  oled.setTextColor(SSD1306_WHITE);
#if SQUARE_CLOCK
  oled.setTextSize(2);                 // 12x16 per char
  snprintf(buf, sizeof(buf), "%d:%02d %s", h, tm.tm_min, tm.tm_hour < 12 ? "AM" : "PM");
  oled.setCursor(VIEW_X + (VIEW_W - (int)strlen(buf) * 12) / 2, VIEW_Y + 9);
  oled.print(buf);
  snprintf(buf, sizeof(buf), "%s %s %d", DOW[tm.tm_wday], MON[tm.tm_mon], tm.tm_mday);
  oled.setCursor(VIEW_X + (VIEW_W - (int)strlen(buf) * 12) / 2, VIEW_Y + 105);
  oled.print(buf);
#else
  snprintf(buf, sizeof(buf), "%d:%02d %s, %s %s %d", h, tm.tm_min, tm.tm_hour < 12 ? "AM" : "PM",
           DOW[tm.tm_wday], MON[tm.tm_mon], tm.tm_mday);
  oled.setTextSize(1);
  oled.setCursor(VIEW_X + (VIEW_W - (int)strlen(buf) * 6) / 2, VIEW_Y + 4);
  oled.print(buf);
#endif
}

// Word-wrap into at most maxLines lines of cols chars. Returns line count, or -1 if it does not fit.
int wrapText(const String& s, int cols, char out[][24], int maxLines, bool allowSplit) {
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
      } else {  // single word longer than a line: split it only as a last resort (smallest size)
        if (!allowSplit) return -1;
        for (int k = 0; k < cols; k++) cur[k] = word[k];
        cur[cols] = 0; len = cols;
        word = word.substring(cols);
      }
    }
  }
  if (len) { if (n >= maxLines) return -1; strcpy(out[n++], cur); }
  return n;
}

// Text centred in a box (bx,by,bw,bh), biggest size that fits. Size 3 only for very short text.
void drawBoxText(const String& text, int bx, int by, int bw, int bh) {
  char lines[6][24];
  for (int size = 3; size >= 1; size--) {
    if (size == 3 && text.length() > 6) continue;
    int cols = (bw - 8) / (6 * size);
    int maxLines = min(6, (bh - 8) / (8 * size));
    if (cols < 1 || maxLines < 1) continue;
    int n = wrapText(text, cols, lines, maxLines, size == 1);
    if (n < 0) continue;
    oled.setTextSize(size);
    oled.setTextColor(SSD1306_WHITE);
    int lh = 8 * size, top = (bh - n * lh) / 2;
    for (int i = 0; i < n; i++) {
      oled.setCursor(VIEW_X + bx + (bw - (int)strlen(lines[i]) * 6 * size) / 2, VIEW_Y + by + top + i * lh);
      oled.print(lines[i]);
    }
    return;
  }
}

// Dialogue box growing out of the speaker face, anchored bottom-left. p = 1..4 (4 = full, with text).
// tail: draw the speech tail pointing at the face. full: use the whole viewport (no tail, no face).
void drawBox(int p, const String& text, bool tail = true, bool full = false, int icon = 0) {
  int bx = full ? 0 : BOX_X, by = full ? 0 : BOX_Y, bw = full ? VIEW_W : BOX_W, bh = full ? VIEW_H : BOX_H;
  int w = max(16, bw * p / 4), h = max(8, bh * p / 4);
  int x = bx, y = by + bh - h;
  oled.drawRoundRect(VIEW_X + x, VIEW_Y + y, w, h, min(6, h / 2), SSD1306_WHITE);
  if (p < 4) return;
  if (tail && !full) {
#if TAIL_LEFT
    int ty = by + bh - 12;                                       // tail on the left edge, near the bottom
    oled.drawFastVLine(VIEW_X + bx, VIEW_Y + ty - 3, 7, SSD1306_BLACK);
    oled.drawLine(VIEW_X + bx, VIEW_Y + ty - 3, VIEW_X + bx - 3, VIEW_Y + ty, SSD1306_WHITE);
    oled.drawLine(VIEW_X + bx - 3, VIEW_Y + ty, VIEW_X + bx, VIEW_Y + ty + 3, SSD1306_WHITE);
#else
    int row = VIEW_Y + by + bh - 1;                              // the box's bottom border row
    oled.drawFastHLine(VIEW_X + bx + 11, row, 9, SSD1306_BLACK); // open the border under the tail
    oled.drawLine(VIEW_X + bx + 10, row, VIEW_X + bx + 15, row + 3, SSD1306_WHITE);
    oled.drawLine(VIEW_X + bx + 15, row + 3, VIEW_X + bx + 20, row, SSD1306_WHITE);
#endif
  }
  if (icon > 0) {
    bool textToo = !ICON_ONLY && text.length() > 0;
    int ix = textToo ? bx + 8 : bx + (bw - ICON_W) / 2, iy = by + (bh - ICON_H) / 2;
    oled.drawBitmap(VIEW_X + ix, VIEW_Y + iy, ICONS[icon - 1], ICON_W, ICON_H, SSD1306_WHITE);
    if (textToo) drawBoxText(text, bx + 44, by, bw - 48, bh);
    return;
  }
  drawBoxText(text, bx, by, bw, bh);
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
// The owner's waving hand, right of the face. Frame 0/1 alternate; the wrist stays on one point.
void drawHand(int frame) {
  const uint8_t* a = frame ? wave_hand_f2_8x8 : wave_hand_f1_8x8;
  int x = VIEW_X + (frame ? WV_X2 : WV_X1), y = VIEW_Y + WV_Y;
  for (int r = 0; r < 8; r++) {
    uint8_t b = pgm_read_byte(a + r);
    for (int c = 0; c < 8; c++)
      if (b >> (7 - c) & 1) oled.fillRect(x + c * WV_SCALE, y + r * WV_SCALE, WV_SCALE, WV_SCALE, SSD1306_WHITE);
  }
}

// waveFrame: -1 = no hand, 0/1 = hand frame.
void showHome(Eyes e, int nodY = 0, int waveFrame = -1) {
  oled.clearDisplay();
#if SHOW_DATE
  drawDateTime();
#endif
  drawFace(e, M_SMILE, HOME_SCALE, HOME_OX + (waveFrame >= 0 ? WV_FACE_SHIFT : 0), HOME_OY + nodY);
  if (waveFrame >= 0) drawHand(waveFrame);
  oled.display();
}

void showTask(Eyes e, const String& text) {
  oled.clearDisplay();
  drawBox(4, text, true, false, taskIcon);
  drawFace(e, M_SMILE, 1, SPK_OX, SPK_OY);
  oled.display();
}

// Face at step i of n between home (big) and speaker (1x, bottom-left). i=0 home, i=n speaker.
void drawFaceStep(Eyes e, Mouth m, int i, int n) {
  int s = HOME_SCALE - (HOME_SCALE - 1) * i / n;
  int ox = HOME_OX + (SPK_OX - HOME_OX) * i / n;
  int oy = HOME_OY + (SPK_OY - HOME_OY) * i / n;
  drawFace(e, m, s, ox, oy);
}

void showFaceStep(Eyes e, Mouth m, int i, int n) {
  oled.clearDisplay();
  drawFaceStep(e, m, i, n);
  oled.display();
}

// ---------- animations (blocking; input is dropped while they run) ----------
// The mouth keeps talking the whole time: the face shrinks to the corner and the dialogue
// box opens out of it while it talks. The box starts once the face is small enough not to collide.
void animTaskIn() {
  const Mouth talk[] = {M_FLAT, M_WIDE_TALK, M_SMALL_O, M_BIG_O, M_WIDE_TALK, M_SMALL_O, M_BIG_O, M_WIDE_TALK};
  const int F = sizeof(talk) / sizeof(talk[0]), n = HOME_SCALE - 1;
  for (int f = 0; f < F; f++) {
    int i = min(n, max(0, f - 1));      // shrink step: starts on frame 2
    int p = min(4, max(0, f - 2));      // box size 0..4: starts on frame 3
    oled.clearDisplay();
    if (p > 0) drawBox(p, task, true, false, taskIcon);
    drawFaceStep(E_OPEN, talk[f], i, n);
    oled.display();
    delay(110);
  }
}

void animDone() {
  for (int i = HOME_SCALE - 1; i >= 0; i--) { showFaceStep(E_HAPPY, M_SMILE, i, HOME_SCALE - 1); delay(90); }
  delay(1200);
}

// Task screen times out: the face grows back from the corner to the home position.
void animBack() {
  for (int i = HOME_SCALE - 1; i >= 0; i--) { showFaceStep(E_OPEN, M_SMILE, i, HOME_SCALE - 1); delay(90); }
}

void animNod() {
  const int bob[] = {1, 2, 1, 0, 1, 2, 1, 0};
  for (int d : bob) { showHome(E_OPEN, d * NOD_STEP); delay(110); }
}

// ---------- BLE: phone writes the current task ----------
// Service a4d70001-..., characteristic a4d70002-... (write / write-without-response / read).
// Write one short UTF-8 text (max 40 chars). Empty write clears the task. A new task replaces
// the old one: the watch never holds a queue. Callbacks run on the BLE task, so they only hand
// the text to loop() through a flag.
#define SVC_UUID  "a4d70001-7a5c-4e3b-9c1f-0add7a5c0001"
#define TASK_UUID "a4d70002-7a5c-4e3b-9c1f-0add7a5c0001"
#define TIME_UUID "a4d70003-7a5c-4e3b-9c1f-0add7a5c0001"
#define STATUS_UUID "a4d70004-7a5c-4e3b-9c1f-0add7a5c0001"
static char pendingTask[48];
static volatile int pendingIcon = 0;
static volatile bool pendingFlag = false;
NimBLECharacteristic* taskChar = nullptr;
NimBLECharacteristic* statusChar = nullptr;

class TaskWrite : public NimBLECharacteristicCallbacks {
  void onWrite(NimBLECharacteristic* c, NimBLEConnInfo& info) override {
    std::string v = c->getValue();
    size_t off = 0;
    int icon = 0;
    if (v.size() >= 2 && v[0] == 0x01) { icon = (uint8_t)v[1]; off = 2; }   // optional [0x01, icon id] prefix
    size_t n = v.size() - off > 40 ? 40 : v.size() - off;
    memcpy(pendingTask, v.data() + off, n);
    pendingTask[n] = 0;
    pendingIcon = icon;
    pendingFlag = true;
  }
};

class TimeWrite : public NimBLECharacteristicCallbacks {
  void onWrite(NimBLECharacteristic* c, NimBLEConnInfo& info) override {
    std::string v = c->getValue();
    if (v.size() < 4) return;
    uint32_t epoch = (uint8_t)v[0] | (uint8_t)v[1] << 8 | (uint8_t)v[2] << 16 | (uint32_t)(uint8_t)v[3] << 24;
    timeBase = epoch - millis() / 1000;
  }
};

// Tell the phone whether a task is waiting and how many tasks have been completed.
void publishStatus() {
  if (!statusChar) return;
  if (taskChar) taskChar->setValue(task.c_str());      // keep the readable task text in step too
  uint8_t v[2] = {(uint8_t)(hasTask() ? 1 : 0), doneCount};
  statusChar->setValue(v, 2);
  statusChar->notify();
}

void bleBegin() {
  char name[24];
  snprintf(name, sizeof(name), "ADD Watch %04X", (unsigned)(ESP.getEfuseMac() >> 32) & 0xFFFF);
  NimBLEDevice::init(name);
  NimBLEServer* server = NimBLEDevice::createServer();
  NimBLEService* svc = server->createService(SVC_UUID);
  taskChar = svc->createCharacteristic(TASK_UUID,
      NIMBLE_PROPERTY::READ | NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_NR);
  static TaskWrite taskWriteCb;        // static: bleBegin() runs again after soft off
  taskChar->setCallbacks(&taskWriteCb);
  taskChar->setValue(task.c_str());
  NimBLECharacteristic* timeChar = svc->createCharacteristic(TIME_UUID, NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_NR);
  static TimeWrite timeWriteCb;
  timeChar->setCallbacks(&timeWriteCb);
  statusChar = svc->createCharacteristic(STATUS_UUID, NIMBLE_PROPERTY::READ | NIMBLE_PROPERTY::NOTIFY);
  publishStatus();
  svc->start();
  NimBLEAdvertising* adv = NimBLEDevice::getAdvertising();
  adv->setName(name);
  adv->addServiceUUID(SVC_UUID);
  adv->start();
  Serial.printf("BLE advertising as \"%s\"\n", name);
}

// ---------- Wi-Fi: POST a task on the home network ----------
// curl -X POST -H "Content-Type: text/plain" --data-binary "Fold laundry" http://addwatch-XXXX.local/task
// GET /task returns the current task. Same rules as BLE: replace, max 40 chars, empty clears.
// Credentials live in secrets.h (gitignored); without it the watch is BLE-only.
#ifdef HAVE_WIFI
WebServer http(80);
static bool httpUp = false;
static char hostName[24];

void wifiBegin() {
  snprintf(hostName, sizeof(hostName), "addwatch-%04x", (unsigned)(ESP.getEfuseMac() >> 32) & 0xFFFF);
  WiFi.mode(WIFI_STA);
  WiFi.setHostname(hostName);
  WiFi.setTxPower(WIFI_POWER_8_5dBm);    // C3 Super Mini boards: full power breaks the auth handshake
  WiFi.onEvent([](arduino_event_id_t, arduino_event_info_t info) {   // 15 = bad password / handshake timeout, 201 = AP not found, 202 = auth failed
    Serial.printf("wifi disconnect reason=%d\n", info.wifi_sta_disconnected.reason);
  }, ARDUINO_EVENT_WIFI_STA_DISCONNECTED);
  WiFi.setScanMethod(WIFI_ALL_CHANNEL_SCAN);   // full scan, strongest AP first: the joins that worked followed a full scan
  WiFi.setSortMethod(WIFI_CONNECT_AP_BY_SIGNAL);
  WiFi.setAutoReconnect(true);
  WiFi.begin(WIFI_SSID, WIFI_PASS);
  http.on("/task", HTTP_GET, []() { http.send(200, "text/plain", task); });
  http.on("/task", HTTP_POST, []() {
    String t = http.hasArg("plain") ? http.arg("plain") : http.arg("t");
    t = t.substring(0, 40);
    memcpy(pendingTask, t.c_str(), t.length() + 1);
    pendingIcon = http.arg("icon").toInt();
    pendingFlag = true;
    http.send(200, "text/plain", "ok");
  });
}

void wifiLoop() {
  static uint32_t lastLog = 0;
  if (millis() - lastLog > 30000) {   // status: 3 = connected, 6 = disconnected, 1 = SSID not found
    lastLog = millis();
    Serial.printf("wifi status=%d ip=%s\n", WiFi.status(), WiFi.localIP().toString().c_str());
  }
  if (WiFi.status() != WL_CONNECTED) { httpUp = false; return; }
  if (!httpUp) {
    http.begin();
    MDNS.begin(hostName);
    httpUp = true;
    Serial.printf("Wi-Fi up: http://%s.local/task  (%s)\n", hostName, WiFi.localIP().toString().c_str());
  }
  http.handleClient();
}
#else
void wifiBegin() {}
void wifiLoop() {}
#endif

// ---------- state machine ----------
State state = HOME;
uint32_t confirmAt = 0;
uint32_t stateAt = 0;       // when the current state began
uint32_t lastMinute = 0xFFFFFFFF;
uint32_t waveStart = 0;
bool waving = false;
int lastWave = -2;
Eyes lastEyes = E_HALF;   // E_HALF is never produced by idle, so it forces a redraw

void enter(State s) {
  state = s;
  stateAt = millis();
  lastEyes = E_HALF;
  lastMinute = 0xFFFFFFFF;
  lastWave = -2;
  if (s != HOME) waving = false;
  if (s == CONFIRM) {
    oled.clearDisplay();
    drawBox(4, "Done?", true, CONFIRM_FULLBOX);
    if (!CONFIRM_FULLBOX) drawFace(E_OPEN, M_SMILE, 1, SPK_OX, SPK_OY);
    oled.display();
    confirmAt = millis();
  }
}

#ifdef COLOR_PIN
static uint8_t colorIdx = 0;
// K2: next colour, saved, and the current screen redrawn in it at once.
void colorButton() {
  static bool last = true;
  static uint32_t lastChange = 0;
  bool now = digitalRead(COLOR_PIN);
  if (now == last || millis() - lastChange < 50) return;
  lastChange = millis();
  last = now;
  if (now) return;                         // act on press, not release
  colorIdx = (colorIdx + 1) % COLOR_COUNT;
  prefs.putUChar("color", colorIdx);
  oled.setColor(COLORS[colorIdx]);
  oled.display();
}
#endif

#ifdef POWER_PIN
// Soft off (BOOT held): panel asleep, BLE shut down, chip in light sleep until BOOT is pressed.
// Not a true off: the board's regulator and the chip in light sleep still draw a little from the battery.
// Light sleep, not deep sleep: on the C3 only GPIO0-5 can wake deep sleep, and the screen uses them.
// The clock keeps running through light sleep.
void softOff() {
  oled.sleep(true);
  taskChar = statusChar = nullptr;
  NimBLEDevice::deinit(true);
  while (digitalRead(POWER_PIN) == LOW) delay(10);      // wait for the hold to be let go
  delay(50);
  Serial.flush();
  gpio_wakeup_enable((gpio_num_t)POWER_PIN, GPIO_INTR_LOW_LEVEL);
  esp_sleep_enable_gpio_wakeup();
  esp_light_sleep_start();
  gpio_wakeup_disable((gpio_num_t)POWER_PIN);
  while (digitalRead(POWER_PIN) == LOW) delay(10);      // the waking press does nothing else
  delay(50);
  bleBegin();
  oled.sleep(false);
  flushInput();
  enter(HOME);
}

void powerButton() {
  static uint32_t downAt = 0;
  if (digitalRead(POWER_PIN) == HIGH) { downAt = 0; return; }
  if (!downAt) downAt = millis() | 1;
  else if (millis() - downAt >= POWER_HOLD_MS) { downAt = 0; softOff(); }
}
#endif

void setup() {
  Serial.begin(115200);
#if defined(DISPLAY_ST7735)
  oled.begin();
#else
  Wire.begin(I2C_SDA, I2C_SCL);
#ifdef DISPLAY_SH1106
  if (!oled.begin(0x3C, true)) { for (;;) delay(1000); }
#else
  if (!oled.begin(SSD1306_SWITCHCAPVCC, 0x3C)) { for (;;) delay(1000); }
#endif
  Wire.setClock(400000);
#endif
#if BUTTON_PIN >= 0
  pinMode(BUTTON_PIN, INPUT_PULLUP);
#endif
  randomSeed(esp_random());
  prefs.begin("watch", false);
  if (!prefs.isKey("init")) { prefs.putString("task", DEFAULT_TASK); prefs.putBool("init", true); }
  task = prefs.getString("task", "");
  taskIcon = prefs.getInt("icon", 0);
  doneCount = prefs.getUChar("done", 0);
#ifdef POWER_PIN
  pinMode(POWER_PIN, INPUT_PULLUP);
#endif
#ifdef COLOR_PIN
  pinMode(COLOR_PIN, INPUT_PULLUP);
  colorIdx = prefs.getUChar("color", 0) % COLOR_COUNT;
  oled.setColor(COLORS[colorIdx]);
#endif
  Serial.printf("task = \"%s\"\n", task.c_str());
  enter(HOME);   // the stored task waits for a press, as when switched back on
  waving = hasTask() && prefs.getBool("new", false);   // unread task: keep waving after power-up
  waveStart = millis();
  bleBegin();
  wifiBegin();
}

void loop() {
  bool press = pressed();
#ifdef COLOR_PIN
  colorButton();
#endif
#ifdef POWER_PIN
  powerButton();
#endif
  wifiLoop();
  if (pendingFlag) {                       // new task from the phone: replace, go home, wave
    String t = String(pendingTask);
    t.trim();
    pendingFlag = false;
    setTask(t, pendingIcon);
    if (taskChar) taskChar->setValue(task.c_str());
    publishStatus();
    enter(HOME);
    waving = hasTask();                // hand waves until the task is opened
    waveStart = millis();
    prefs.putBool("new", waving);
  }
  switch (state) {
    case HOME: {
      Eyes e = idle.eyes(true);
      uint32_t minute = nowEpoch() / 60;
      int wf = -1;
      if (waving) {
        wf = ((millis() - waveStart) / WAVE_FRAME_MS) % 2;
      }
      if (e != lastEyes || wf != lastWave || (SHOW_DATE && minute != lastMinute)) {
        showHome(e, 0, wf); lastEyes = e; lastMinute = minute; lastWave = wf;
      }
      if (press) {
        if (hasTask()) {
          waving = false;
          prefs.putBool("new", false);
          animTaskIn(); flushInput(); enter(TASK);
        }
        else { animNod(); flushInput(); enter(HOME); }
      }
      break;
    }
    case TASK: {
      Eyes e = idle.eyes(false);
      if (e != lastEyes) { showTask(e, task); lastEyes = e; }
      if (press) enter(CONFIRM);
      else if (millis() - stateAt > TASK_TIMEOUT_MS) { animBack(); flushInput(); enter(HOME); }
      break;
    }
    case CONFIRM:
      if (press) {
        setTask("");
        doneCount++;
        prefs.putUChar("done", doneCount);
        publishStatus();                   // one update carries both: no task, one more done
        animDone();
        flushInput();
        enter(HOME);
      } else if (millis() - confirmAt > CONFIRM_TIMEOUT_MS) {
        animBack();                          // not done: the task stays stored, back to the face
        flushInput();
        enter(HOME);
      }
      break;
  }
  delay(15);
}
