# Square layout for the 1.44" ST7735 board

## Intent
The ESP32-C3 dev board with the built-in 128x128 ST7735 TFT shows the firmware's 128x64 frames as a band in the middle, with 32px empty at the top and at the bottom. Use the whole square. The face stays pixel-true at 4x, as the requirements doc says, so the extra height goes to the clock and the task text.

## Goals
- Home: time above the face, date below it. The face stays 4x (128x64) in the middle band.
- Task screen: a tall speech box, so the task text is bigger and easier to read at arm's length (the spec asks for this).
- Cyan #31D8FF on black, the spec's look, instead of white.
- K1 (GPIO8) is the one action button on this board. This is already done (uncommitted).

## Non-goals and anti-goals
- No new controls in this pass. K2 stays unused here.
- **Next pass (owner):** K2 changes the screen colour. This departs from the spec's one-button rule, at the owner's request. K2's GPIO is not found yet.
- No redrawn, smoothed or non-integer-scaled face or hand. Pixel-true only.
- No change to the SSD1306, SH1106 or PROFILE_SMALL builds.

## Approaches
- **A. Clock on top, face at the bottom.** The face is off-centre.
- **B. Face centred, small clock, bottom 32px empty.** This wastes space.
- **Chosen (owner): time above, face centred, date below.** It is balanced and uses all 128 rows.

## Design
- **Profile.** `DISPLAY_ST7735` gets its own screen profile. The canvas becomes 128x128 (`GFXcanvas1`, 2 KB) and `display()` pushes the full square. VIEW is 128x128.
- **Home layout.**
  - Rows 0-31: time, text size 2, centred, "12:05 PM".
  - Rows 32-95: face, `HOME_SCALE 4`, `HOME_OY 32`.
  - Rows 96-127: date, text size 2, centred, "Sun Dec 20".
  - The hand moves with the face (y + 32), so it still pivots at the same wrist point relative to the face.
- **Task screen.**
  - The speech box fills about rows 0-107 across the full width.
  - The 1x speaker face sits bottom-left with the tail pointing at it, as today.
  - The existing `drawBoxText` picks the biggest size that fits: size 3 for up to 6 characters, otherwise size 2 (10 columns by 6 lines).
- **"Done?" screen.** Full box, as today, now 128x128.
- **Animations.** The shrink and grow animations keep their logic. They interpolate from the centred home face to the bottom-left speaker face.
- **Colour.** The foreground is cyan RGB565 `0x36DF` (#31D8FF) on black. Check on the panel that it shows cyan, not orange (BGR order).

## Left to the builder
- The exact pixel offsets for the time and the date.
- Whether "AM/PM" sits at a smaller size beside the time.
