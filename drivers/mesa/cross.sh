# cross.sh: how Mesa is compiled for HarmonyOS, as meson wants to be told ($W/cross.ini). Sourced by mesa.sh, mali.sh and kirin.sh, with R the repository, S the headers, W the folder to build in, LLD and OC the tools.
# CROSS_PKG/PKG and CROSS_PKGDIR/PKGDIR name pkg-config and the libraries built for HarmonyOS that it may find; without them it finds none
mp() { if command -v cygpath >/dev/null 2>&1; then cygpath -m "$1"; else printf '%s' "$1"; fi; }
CROSS_EXT=; case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) CROSS_EXT=.exe;; esac
CC_BIN=${MALI_CLANG:-$(command -v clang)}
CXX_BIN=${MALI_CLANGXX:-$(command -v clang++)}
AR_BIN=$(command -v llvm-ar || echo "$W/bin/gnuar")
CXXDIR=$(ls -d "$S"/include/c++/* | head -1); CXXARCH=$(dirname "$(ls -d "$CXXDIR"/*/bits/c++config.h | head -1)"); CXXARCH=$(dirname "$CXXARCH")
S_M=$(mp "$S"); W_M=$(mp "$W"); CXXDIR_M=$(mp "$CXXDIR"); CXXARCH_M=$(mp "$CXXARCH")
CC_M=$(mp "$CC_BIN"); CXX_M=$(mp "$CXX_BIN"); AR_M=$(mp "$AR_BIN"); OC_M=$(mp "$OC")
PKG_RAW=${CROSS_PKG:-${PKG:-false}}; PKG_M=$PKG_RAW; [ "$PKG_M" = false ] || PKG_M=$(mp "$PKG_M")
PKGDIR_RAW=${CROSS_PKGDIR:-${PKGDIR:-/nonexistent}}; PKGDIR_M=$PKGDIR_RAW; [ "$PKGDIR_M" = /nonexistent ] || PKGDIR_M=$(mp "$PKGDIR_M")
LD_M=$(mp "$W/bin/ld.lld$CROSS_EXT")
C="'-nostdinc','-isystem','$S_M/cl','-isystem','$S_M/include','-mno-outline-atomics','-D_GNU_SOURCE','-Wno-everything','-DMSH_OHOS','-DVK_USE_PLATFORM_OHOS'"
X="'-nostdinc','-nostdinc++','-isystem','$CXXDIR_M','-isystem','$CXXARCH_M','-isystem','$S_M/cl','-isystem','$S_M/include','-mno-outline-atomics','-D_GNU_SOURCE','-Wno-everything','-DMSH_OHOS','-DVK_USE_PLATFORM_OHOS'"
L="'-nostdlib','--ld-path=$LD_M','-L$W_M/lib','-L$S_M/lib','-lcxxshim','-lcxxgl','-lc','-Wl,-z,max-page-size=16384','-Wl,--undefined-version','-Wl,--build-id=sha1','-Wl,--error-limit=0'"
cat > "$W/cross.ini" <<I
[binaries]
c = ['$CC_M','-target','aarch64-linux-musl']
cpp = ['$CXX_M','-target','aarch64-linux-musl']
ar = '$AR_M'
strip = '$OC_M'
pkg-config = '$PKG_M'
[properties]
pkg_config_libdir = ['$PKGDIR_M']
[built-in options]
c_args = [$C]
cpp_args = [$X]
c_link_args = [$L]
cpp_link_args = [$L]
[host_machine]
system = 'linux'
cpu_family = 'aarch64'
cpu = 'armv8'
endian = 'little'
I
# the few functions of the C++ library the driver needs, so that it depends on nothing but HarmonyOS' C library
for x in cxx:cxxshim cxx_gl:cxxgl; do "$CXX_BIN" -target aarch64-linux-musl -nostdinc -nostdinc++ -isystem "$CXXDIR" -isystem "$CXXARCH" -isystem "$S/cl" -isystem "$S/include" -mno-outline-atomics -O2 -fPIC -fno-exceptions -fno-rtti -fvisibility=hidden -std=c++20 -Wno-everything -D_GNU_SOURCE -c "$R/drivers/mesa/${x%:*}.cc" -o "$W/lib/${x%:*}.o"; "$AR_BIN" csr "$W/lib/lib${x#*:}.a" "$W/lib/${x%:*}.o"; done
