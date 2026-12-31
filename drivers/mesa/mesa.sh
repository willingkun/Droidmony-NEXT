#!/bin/sh
# builds Mesa's drivers for HarmonyOS: Turnip (Vulkan for Adreno on /dev/kgsl-3d0), output build/vulkan.tu.so, and EGL with OpenGL ES on top of whatever Vulkan
# the system has (zink), output build/gles/*.so: HarmonyOS' web engine draws with nothing else, and Huawei's own driver only knows its own chip
#   MESA=GIT_CHECKOUT sh drivers/mesa/mesa.sh       (Mesa 27.0.0-devel, commit 2f8478ce085dfefc005033b0a0aa5eceab3844e6)
# Needed: meson, ninja, bison, flex, python3 with mako and pyyaml, Rust's rust-lld, and the headers (tools/sysroot.sh)
set -e; cd "$(dirname "$0")"; H=$PWD; R=$(cd "$H/../.." && pwd); cd "$R"; . tools/env.sh; cd "$H"; S=$(cd "$SYSROOT" && pwd); W=${MESA_BUILD:-$(cd "$R" && mkdir -p build/mesa && cd build/mesa && pwd)}; COMMIT=2f8478ce085dfefc005033b0a0aa5eceab3844e6
EXT=; case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) EXT=.exe;; esac
OC=${OBJCOPY:-$(dirname "$LLD")/rust-objcopy}; [ -x "$OC" ] || OC=$(command -v llvm-objcopy || command -v objcopy); mkdir -p "$W/bin" "$W/lib"; ln -sf "${LLD:-$(command -v ld.lld)}" "$W/bin/ld.lld$EXT"; cp "$H/gnuar" "$W/bin/"; chmod 755 "$W/bin/gnuar"
if [ ! -d "$W/mesa" ]; then [ -n "$MESA" ] || { echo "MESA= names a git checkout of Mesa"; exit 1; }; mkdir "$W/mesa.new"; git -C "$MESA" archive $COMMIT | tar -xf - -C "$W/mesa.new"; patch -s -p1 -d "$W/mesa.new" < "$H/mesa.patch"; mv "$W/mesa.new" "$W/mesa"; fi
CROSS_PKG=false; CROSS_PKGDIR=/nonexistent; . "$H/cross.sh"
setup() { d=$1; shift; [ -f "$W/$d/build.ninja" ] || meson setup "$W/$d" "$W/mesa" --cross-file "$W/cross.ini" --wrap-mode=nodownload -Dbuildtype=release -Db_ndebug=true -Dplatforms= -Dvulkan-drivers=freedreno -Dfreedreno-kmds=kgsl -Dopengl=false -Dglx=disabled -Dgbm=disabled -Dglvnd=disabled -Dllvm=disabled -Dshader-cache=enabled -Dshader-cache-max-size=256M -Dzstd=disabled -Dzlib=disabled -Dexpat=disabled -Dxmlconfig=disabled -Dlibunwind=disabled -Dvalgrind=disabled -Dbuild-tests=false -Dvideo-codecs= -Dtools= -Dvulkan-icd-dir=x "$@" > "$W/setup.log" 2>&1 || { tail -5 "$W/setup.log"; exit 1; }; }
make() { d=$1; shift; ninja -C "$W/$d" "$@" > "$W/link.log" 2>&1 || { grep -E 'error|FAILED' "$W/link.log" | head; exit 1; }; }
O=$R/build; mkdir -p "$O/gles"
if [ "$1" != gles ]; then setup out -Dgallium-drivers= -Dgles1=disabled -Dgles2=disabled -Degl=disabled; make out src/freedreno/vulkan/libvulkan_freedreno.so; cp "$W/out/src/freedreno/vulkan/libvulkan_freedreno.so" "$O/vulkan.tu.so"; fi
if [ "$1" != vulkan ]; then rm -f "$O/gles/libgallium-"*.so; setup outgl -Dgallium-drivers=zink -Dgles1=enabled -Dgles2=enabled -Degl=enabled; G=src/gallium/targets/dri/libgallium-27.0.0-devel.so; A=src/mesa/glapi; make outgl src/egl/libEGL.so.1.0.0 $G $A/es1api/libGLESv1_CM.so.1.1.0 $A/es2api/libGLESv2.so.2.0.0
  # the names that HarmonyOS' own libEGL.so loads its driver by; ES 3 is the same library as ES 2
  for x in src/egl/libEGL.so.1.0.0:libEGL_impl $A/es1api/libGLESv1_CM.so.1.1.0:libGLESv1_impl $A/es2api/libGLESv2.so.2.0.0:libGLESv2_impl $A/es2api/libGLESv2.so.2.0.0:libGLESv3_impl $G:libgallium-27.0.0-devel; do DYLD_LIBRARY_PATH=${OC%/lib/rustlib*}/lib LD_LIBRARY_PATH=${OC%/lib/rustlib*}/lib "$OC" --strip-unneeded "$W/outgl/${x%:*}" "$O/gles/${x#*:}.so"; done; fi
ls -la "$O/vulkan.tu.so" "$O"/gles/lib*impl.so "$O"/gles/libgallium*
