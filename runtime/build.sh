#!/bin/sh
# The runtime, a static program without any library: build/msh. Clang and LLVM's linker are enough.
set -e; cd "$(dirname "$0")/.."; . tools/env.sh; O=build/o/runtime; mkdir -p $O
F="-target aarch64-linux-gnu -ffreestanding -fno-stack-protector -fno-exceptions -fno-rtti -fno-threadsafe-statics -fno-pic -fno-asynchronous-unwind-tables -mgeneral-regs-only -mno-outline-atomics -O2 -std=c++20 -Wall -Wno-unused -Wno-parentheses"
for f in main sys filter dev arena binder net; do clang++ $F -c runtime/$f.cc -o $O/$f.o & P="$P $!"; done
clang -target aarch64-linux-gnu -c runtime/entry.S -o $O/entry.o; for p in $P; do wait $p; done
rm -f build/msh; $LINK -static --image-base=0x2000000000 -z separate-code -o build/msh $O/entry.o $O/main.o $O/sys.o $O/filter.o $O/dev.o $O/arena.o $O/binder.o $O/net.o
# the address of rt_entry: the C library's rewritten system calls jump there (Firmware.kt)
python3 - build/msh <<'P'
import struct, sys
d = open(sys.argv[1], 'rb').read()
at, = struct.unpack_from('<Q', d, 40); n, = struct.unpack_from('<H', d, 60)
S = [struct.unpack_from('<IIQQQQIIQQ', d, at + 64 * i) for i in range(n)]
for s in S:
    if s[1] != 2: continue
    names = S[s[6]][4]
    for k in range(s[5] // 24):
        name, _, _, _, value, _ = struct.unpack_from('<IBBHQQ', d, s[4] + 24 * k)
        if d[names + name:].split(b'\0', 1)[0] == b'rt_entry': open(sys.argv[1] + '.entry', 'w').write(hex(value))
P
[ -s build/msh.entry ]; ls -la build/msh
