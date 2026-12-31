#!/bin/sh
# ANDROID_SERIAL selects the phone when more than one is connected.
set -e
cd "$(dirname "$0")/.."
. tools/env.sh
need "the Android NDK" "$NDKBIN"
mkdir -p build/tests
"$NDKBIN/aarch64-linux-android31-clang++" -std=c++20 -O2 -DSYSTEM_NEW -Idrivers -Iprotocol \
  -nostdlib++ -fno-exceptions -fno-rtti -fno-sized-deallocation \
  tests/display.cc tests/display-host.cc -landroid -lnativewindow -llog -lmediandk -laaudio \
  -Wl,-z,max-page-size=16384 -o build/tests/display
bin=/data/local/tmp/droidmony-display-$$
adb push build/tests/display "$bin"
trap 'adb shell rm -f "$bin"' EXIT
adb shell "$bin"
