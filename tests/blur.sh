#!/bin/sh
# Build after drivers/build.sh. Run build/tests/blur in the guest.
set -e
cd "$(dirname "$0")/.."
. tools/env.sh
S=$SYSROOT
T=build/tests
need "the drivers" build/o/drivers/start.o
mkdir -p "$T"
clang++ -target aarch64-linux-musl -nostdinc -nostdinc++ -isystem "$S/cl" -isystem "$S/include" \
    -I"$S/vulkan" -Idrivers -Iprotocol -Ibuild/o/drivers -march=armv8.2-a -mno-outline-atomics \
    -O2 -fPIC -fno-exceptions -fno-rtti -fno-stack-protector -fno-threadsafe-statics -std=c++20 \
    -c tests/blur.cc -o "$T/blur.o"
$LINK -pie -dynamic-linker /lib/ld-musl-aarch64.so.1 build/o/drivers/start.o "$T/blur.o" "$S/lib/libc.so" -o "$T/blur"
