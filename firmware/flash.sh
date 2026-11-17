#!/bin/sh
# Flash toaster_fw with the Mac's current local time baked in.
# Usage: ./flash.sh [--small] [port]   (default port /dev/cu.usbmodem101)
#   --small  72x40 0.42" OLED profile (window at 28,24 of the 128x64 buffer, no date/time)
set -e
cd "$(dirname "$0")"
FLAGS=""
if [ "$1" = "--small" ]; then FLAGS="-DPROFILE_SMALL"; shift; fi
PORT="${1:-/dev/cu.usbmodem101}"
FQBN=esp32:esp32:esp32c3:CDCOnBoot=cdc,UploadSpeed=115200,PartitionScheme=huge_app
# Local wall time expressed as epoch seconds (as if it were UTC).
EPOCH=$(date -u -j -f "%Y-%m-%d %H:%M:%S" "$(date '+%Y-%m-%d %H:%M:%S')" +%s)
arduino-cli compile --fqbn "$FQBN" --build-property "compiler.cpp.extra_flags=-DBUILD_EPOCH_LOCAL=${EPOCH}UL $FLAGS" toaster_fw
arduino-cli upload -p "$PORT" --fqbn "$FQBN" toaster_fw
