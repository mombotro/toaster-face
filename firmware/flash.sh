#!/bin/sh
# Flash toaster_fw with the Mac's current local time baked in.
# Usage: ./flash.sh [port]   (default /dev/cu.usbmodem101)
set -e
cd "$(dirname "$0")"
PORT="${1:-/dev/cu.usbmodem101}"
FQBN=esp32:esp32:esp32c3:CDCOnBoot=cdc,UploadSpeed=115200
# Local wall time expressed as epoch seconds (as if it were UTC).
EPOCH=$(date -u -j -f "%Y-%m-%d %H:%M:%S" "$(date '+%Y-%m-%d %H:%M:%S')" +%s)
arduino-cli compile --fqbn "$FQBN" --build-property "compiler.cpp.extra_flags=-DBUILD_EPOCH_LOCAL=${EPOCH}UL" toaster_fw
arduino-cli upload -p "$PORT" --fqbn "$FQBN" toaster_fw
