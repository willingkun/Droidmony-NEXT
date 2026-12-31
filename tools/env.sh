# Where the tools are. Sourced by every build script, with the repository's folder as the current one. Everything can be set in the environment or in local.env (not in git), for example:
#   SYSROOT=$HOME/sysroot NDK=$HOME/android-ndk-r29 DROIDMONY_KEY=$HOME/keys/droidmony.jks
[ ! -f local.env ] || . ./local.env
# musl's and the kernel's headers for aarch64 (include/), clang's own headers (cl/), HarmonyOS' or musl's libc.so (lib/), Vulkan's headers (vulkan/): docs/building.md
SYSROOT=${SYSROOT:-$PWD/build/sysroot}
export ANDROID_HOME=${ANDROID_HOME:-$HOME/Library/Android/sdk}
NDK=${NDK:-$(ls -d "$ANDROID_HOME"/ndk/* 2>/dev/null | tail -1)}
NDKBIN=$(ls -d "$NDK"/toolchains/llvm/prebuilt/*/bin 2>/dev/null | head -1)
# LLVM's linker: Rust brings one, so does the NDK
LLD=${LLD:-$(ls "$HOME"/.rustup/toolchains/*/lib/rustlib/*/bin/rust-lld 2>/dev/null | head -1)}
if [ -z "${LINK:-}" ]; then if [ -n "$LLD" ]; then LINK="$LLD -flavor gnu"; else LINK="$NDKBIN/ld.lld"; fi; fi
need() { [ -e "$2" ] || { echo "missing: $1 ($2). See docs/building.md" >&2; exit 1; }; }
