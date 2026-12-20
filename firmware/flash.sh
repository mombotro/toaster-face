#!/bin/sh
# Flash toaster_fw with the Mac's current local time baked in.
# Usage: ./flash.sh [--small | --sh1106 | --st7735] [port]   (default port /dev/cu.usbmodem101)
#   --small   72x40 0.42" OLED profile (window at 28,24 of the 128x64 buffer, no date/time)
#   --sh1106  ESP32-C3 Super Mini + 1.3" SH1106 128x64 on SDA=GPIO0, SCL=GPIO1
#   --st7735  ESP32-C3 dev board with built-in 1.44" ST7735 128x128 TFT (SPI)
set -e
cd "$(dirname "$0")"
FLAGS=""
if [ "$1" = "--small" ]; then FLAGS="-DPROFILE_SMALL"; shift; fi
if [ "$1" = "--sh1106" ]; then FLAGS="-DDISPLAY_SH1106"; shift; fi
if [ "$1" = "--st7735" ]; then FLAGS="-DDISPLAY_ST7735"; shift; fi
PORT="${1:-/dev/cu.usbmodem101}"
FQBN=esp32:esp32:esp32c3:CDCOnBoot=cdc,UploadSpeed=115200,PartitionScheme=huge_app
# Local wall time expressed as epoch seconds (as if it were UTC).
EPOCH=$(date -u -j -f "%Y-%m-%d %H:%M:%S" "$(date '+%Y-%m-%d %H:%M:%S')" +%s)
arduino-cli compile --fqbn "$FQBN" --build-property "compiler.cpp.extra_flags=-DBUILD_EPOCH_LOCAL=${EPOCH}UL $FLAGS" toaster_fw
arduino-cli upload -p "$PORT" --fqbn "$FQBN" toaster_fw
