# Square Layout Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** On the ST7735 build, use the full 128x128 square: time above the 4x face, date below it, a tall task box, all in cyan #31D8FF on black.

**Architecture:** `DISPLAY_ST7735` gets its own screen profile (a `#elif` in the profile block) with VIEW 128x128. `TftScreen` becomes a 128x128 `GFXcanvas1` and pushes the full square. The existing scene code (`showHome`, `showTask`, `drawBox`, the animations) is driven by profile macros, so most of the change is in the macros. `drawDateTime` gets a square variant.

**Tech Stack:** Arduino ESP32 core 3.3.12, Adafruit GFX, Adafruit ST7735, built with arduino-cli through `firmware/flash.sh --st7735`.

**Spec:** `docs/superpowers/specs/2026-12-20-square-layout-design.md`

## Global Constraints
- The face and the hand are pixel-true, at integer scale only. The face is `HOME_SCALE 4` on home.
- Foreground is RGB565 `0x36DF` (#31D8FF) and background is black.
- K1 = GPIO8 is the action button (already in the working tree). K2 is not used in this pass.
- The SSD1306 default, `PROFILE_SMALL` and `DISPLAY_SH1106` builds must still compile, with no change in behaviour.
- There are no unit tests for the firmware. Verification is: compile all builds, flash `--st7735`, drive it over serial (`t <text>`, Enter = press), and check by eye on the panel.

## Review Focus
- **Longest task (40 chars, BLE max):** it must wrap inside the tall box, at size 2 or smaller, with no overflow. Test with `t Put your shoes by the door and wash hands`.
- **Icon task with text:** the icon must sit left and the text right, inside the box. Test with BLE or the serial icon path if one exists. Otherwise check by reading the code that `drawBox`'s icon branch uses `BOX_*`.
- **Nod:** at maximum depth the face must not draw over the date band. `NOD_STEP` must keep the face content above row 96.
- **Waving hand:** it must stay inside 128px wide and move with the face's y (`WV_Y + HOME_OY`).
- **Widest time and date strings:** "12:59 PM" and "Wed Sep 30" at size 2 must be centred and not clipped (8x12 = 96px and 10x12 = 120px).

---

### Task 1: Square canvas, profile, cyan, home layout

**Files:**
- Modify: `firmware/toaster_fw/toaster_fw.ino`, in these places:
  - the `DISPLAY_ST7735` defines (`TFT_Y0`, `TFT_FG`)
  - the `TftScreen` class
  - the screen-profile block, where `#ifdef PROFILE_SMALL … #else … #endif` gains `#elif defined(DISPLAY_ST7735)`
  - `drawDateTime()`
  - `drawHand()`

**Interfaces:**
- Produces:
  - profile macros `VIEW_W 128`, `VIEW_H 128`, `HOME_OY 32`, `SPK_OY (VIEW_H - 16)`, `BOX_H (VIEW_H - 16 - 4)`, `WV_Y (WAVE_Y + HOME_OY)`
  - `SQUARE_CLOCK 1`, which selects the split time/date drawing

- [ ] **Step 1:** Change `TftScreen` to `GFXcanvas1(128, 128)`. `display()` writes the window `(0, 0, 128, 128)` row by row, 16 bytes per row. Delete `TFT_Y0`. Set `TFT_FG` to `0x36DF`.
- [ ] **Step 2:** Add the `#elif defined(DISPLAY_ST7735)` profile. Copy the default profile, then change these values:
  - `VIEW_H 128`
  - `HOME_OY 32`
  - `SPK_OY (VIEW_H - 16)`
  - `BOX_H (VIEW_H - 16 - 4)`
  - `WV_Y (WAVE_Y + HOME_OY)`
  - `SQUARE_CLOCK 1`

  The default profile defines `SQUARE_CLOCK 0`. Check that `PROFILE_SMALL` takes precedence over the ST7735 profile, or is never combined with it.
- [ ] **Step 3:** In `drawDateTime()`, when `SQUARE_CLOCK` is set, draw two lines at text size 2, each centred with width `strlen * 12`:
  - the time `"%d:%02d %s"` (h, min, AM/PM) at y = 9
  - the date `"%s %s %d"` (DOW, MON, mday) at y = 105

  Otherwise keep the existing one-line output.
- [ ] **Step 4:** Compile all four builds. Each must report `Sketch uses` and no `error`:

  ```bash
  cd firmware
  FQBN=esp32:esp32:esp32c3:CDCOnBoot=cdc,UploadSpeed=115200,PartitionScheme=huge_app
  for f in "" "-DPROFILE_SMALL" "-DDISPLAY_SH1106" "-DDISPLAY_ST7735"; do
    arduino-cli compile --fqbn $FQBN --build-property "compiler.cpp.extra_flags=$f" toaster_fw 2>&1 | grep -E "error|Sketch uses"
  done
  ```

- [ ] **Step 5:** Flash with `./flash.sh --st7735`. Check on the panel:
  - the time is in the top band, the face is in the middle, the date is in the bottom band, all in cyan
  - the face blinks
  - a K1 press with no task gives the nod, and the face stays clear of the date

  Send `t Fold laundry` and check that the waving hand stays at the face's right, inside the screen.
- [ ] **Step 6:** Commit the firmware file with the message "Use the full square on the ST7735 board: time, face, date in cyan". Include the K1 change.

### Task 2: Task screen, "Done?" and animations on the square

**Files:**
- Modify: `firmware/toaster_fw/toaster_fw.ino`, only if the checks below fail. Fix by adjusting the ST7735 profile macros (`BOX_*`, `SPK_*`, `TAIL_LEFT`), not the scene code.

**Interfaces:**
- Consumes: the Task 1 profile macros.

- [ ] **Step 1:** Over serial, send `t Fold laundry` and then Enter. Check:
  - the face talks, shrinks to the bottom-left and the box opens
  - the text is size 2 or 3, centred, and the tail points at the face
- [ ] **Step 2:** Send `t Put your shoes by the door and wash hands`, then Enter. Check that it wraps inside the box, at size 2 if it fits, with no clipping.
- [ ] **Step 3:** Press Enter again. Check that "Done?" fills the square. Press Enter again. Check that the happy face grows back and then home shows with no hand.
- [ ] **Step 4:** Leave a task screen alone for 8 s. Check that the face grows back to home and the task stays stored, so the hand does not wave again and a K1 press reopens the task.
- [ ] **Step 5:** If a check failed and needed a macro fix, compile all four builds (Task 1 Step 4), reflash, recheck, then commit "Tune ST7735 task box layout". If nothing changed, there is no commit.
