#!/bin/sh
# 构建面向 HarmonyOS（musl libc）的 Mesa PanVK Vulkan 驱动（Arm mali_kbase /dev/mali0）：输出 build/vulkan.mali.so
# 底层 PanVK 代码基于 zenithblue-oss/panvk-kbase-android v27.0.0（覆盖 arch v6~v14，含天玑 9500 / 9600 / 9600M 的 G1-Ultra）；Droidmony 的 KCPU 同步桥（drivers/kbase.h）要求 CSF 架构（arch v10~v14：Mali-G310/G610/G710/G615/G715/G720/G925/G1-Ultra 等）。天玑 9600 Pro（MT6995 / Mali-G2-Ultra NX，v15 Magni）需待上游 Mesa/panvk-kbase-android 增加 v15 后端与 pan_model 条目后接入。
set -e; cd "$(dirname "$0")"; H=$PWD; R=$(cd "$H/../.." && pwd); cd "$R"; . tools/env.sh; S=$(cd "$SYSROOT" && pwd); mkdir -p build/mali; W=$R/build/mali
MESA=5a07217f034b3e50d8c7c7794f97a2df1742613b; KBASE=74878b127b3bfddaae68a6dc79d028208934a5ea; DRM_COMMIT=76a1e97a9a7c29fa3035bb370d654791bdc23d90
EXT=; case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) EXT=.exe;; esac
OC=${OBJCOPY:-$(dirname "$LLD")/rust-objcopy}; [ -x "$OC" ] || OC=$(command -v llvm-objcopy || command -v objcopy)
mkdir -p "$W/bin" "$W/lib"; ln -sf "${LLD:-$(command -v ld.lld)}" "$W/bin/ld.lld$EXT"; cp drivers/mesa/gnuar "$W/bin/"; chmod 755 "$W/bin/gnuar"
get() { for i in 1 2 3; do git -C "$1" fetch -q --depth 1 $4 "$2" "$3" && return; sleep 15; done; return 1; }
hash_of() { if command -v sha256sum >/dev/null 2>&1; then sha256sum "$@"; else shasum -a 256 "$@"; fi; }
STAMP=$( { printf '%s %s %s\n' "$MESA" "$KBASE" "$DRM_COMMIT"; hash_of "$H/mali.patch" "$H/libc.c" "$H/mali.sh" drivers/mesa/mesa.patch drivers/mesa/cross.sh; } | hash_of | cut -d' ' -f1 )
export GIT_AUTHOR_NAME=msh GIT_AUTHOR_EMAIL=msh@localhost GIT_COMMITTER_NAME=msh GIT_COMMITTER_EMAIL=msh@localhost
if [ ! -f "$W/src.stamp" ] || [ "$(cat "$W/src.stamp")" != "$STAMP" ]; then rm -rf "$W/mesa" "$W/out" "$W/host" "$W/src.stamp"; fi
if [ ! -d "$W/kbase/patches" ] || [ "$(git -C "$W/kbase" rev-parse HEAD 2>/dev/null)" != "$KBASE" ]; then rm -rf "$W/kbase"; git init -q "$W/kbase"; git -C "$W/kbase" remote add origin https://github.com/zenithblue-oss/panvk-kbase-android.git; git -C "$W/kbase" sparse-checkout set patches scripts; get "$W/kbase" origin $KBASE --filter=blob:none; git -C "$W/kbase" checkout -q $KBASE; fi
if [ ! -d "$W/mesa" ]; then rm -rf "$W/mesa.new"; git init -q "$W/mesa.new"; get "$W/mesa.new" https://gitlab.freedesktop.org/mesa/mesa.git $MESA; git -C "$W/mesa.new" checkout -q $MESA
  sh "$W/kbase/scripts/prepare-rc5-tree.sh" --mesa "$W/mesa.new"
  # 复用 drivers/mesa/mesa.patch 中对所有 HarmonyOS 驱动生效的 6 处公共补丁
  awk '/^diff /{ on=0; next } /^--- /{ on=$2 ~ /^a\/(meson\.build|src\/compiler\/spirv\/spirv_to_nir\.c|src\/util\/(compress|disk_cache_os|log)\.c|src\/vulkan\/runtime\/vk_device\.c)$/ } on' drivers/mesa/mesa.patch > "$W/common.patch"; [ "$(grep -c '^--- ' "$W/common.patch")" = 6 ] || { echo "mesa.patch no longer has the six parts that the Mali driver needs too"; exit 1; }; patch -s -p1 -d "$W/mesa.new" < "$W/common.patch"
  [ ! -f "$H/mali.patch" ] || patch -s -p1 -d "$W/mesa.new" < "$H/mali.patch"; mv "$W/mesa.new" "$W/mesa"; printf '%s\n' "$STAMP" > "$W/src.stamp"; fi
quiet() { L=$W/$1.log; shift; "$@" > "$L" 2>&1 || { grep -E 'error|ERROR|FAILED|undefined' "$L" | head -40; tail -25 "$L"; exit 1; }; }
NONE="-Dbuildtype=release -Dplatforms= -Dgallium-drivers= -Dvulkan-drivers=panfrost -Dopengl=false -Dgles1=disabled -Dgles2=disabled -Degl=disabled -Dglx=disabled -Dgbm=disabled -Dzstd=disabled"
# 构建宿主机着色器编译工具（禁 wrap 下载与无关 microsoft-clc，避免拉取 DirectX-Headers）
if [ ! -x "$W/host/src/panfrost/clc/panfrost_compile$EXT" ]; then rm -rf "$W/host"; quiet host-setup meson setup "$W/host" "$W/mesa" --wrap-mode=nodownload $NONE -Dllvm=enabled -Dmesa-clc=enabled -Dinstall-mesa-clc=true -Dprecomp-compiler=enabled -Dinstall-precomp-compiler=true -Dmicrosoft-clc=disabled; quiet host ninja -C "$W/host" src/compiler/clc/mesa_clc$EXT src/compiler/spirv/vtn_bindgen2$EXT src/panfrost/clc/panfrost_compile$EXT; fi
for x in src/compiler/clc/mesa_clc$EXT src/compiler/spirv/vtn_bindgen2$EXT src/panfrost/clc/panfrost_compile$EXT; do ln -sf "$W/host/$x" "$W/bin/"; done
unset PKG_CONFIG_PATH
CROSS_PKG=$(command -v pkg-config || command -v pkgconf || echo pkg-config); CROSS_PKGDIR=$W/drm/lib/pkgconfig; . "$R/drivers/mesa/cross.sh"
"$CC_BIN" -target aarch64-linux-musl -O2 -fPIC -ffreestanding -c "$H/libc.c" -o "$W/lib/libc_more.o"; "$AR_BIN" csr "$W/lib/libcxxshim.a" "$W/lib/cxx.o" "$W/lib/libc_more.o"
# libdrm：固定到 libdrm-2.4.125 的 40 位 commit SHA；Mesa 公共代码仅需其声明，与 Arm kbase 无运行时依赖
if [ ! -f "$CROSS_PKGDIR/libdrm.pc" ]; then
  if [ ! -d "$W/libdrm/.git" ] || [ "$(git -C "$W/libdrm" rev-parse HEAD 2>/dev/null)" != "$DRM_COMMIT" ]; then rm -rf "$W/libdrm"; git init -q "$W/libdrm"; get "$W/libdrm" https://gitlab.freedesktop.org/mesa/libdrm.git $DRM_COMMIT; git -C "$W/libdrm" checkout -q $DRM_COMMIT; fi
  rm -rf "$W/drmout" "$W/drm"
  quiet drm-setup env MSYS2_ARG_CONV_EXCL="--prefix=" meson setup "$W/drmout" "$W/libdrm" --cross-file "$W/cross.ini" --wrap-mode=nodownload --prefix=/ --libdir=lib -Dbuildtype=release -Ddefault_library=static -Dintel=disabled -Dradeon=disabled -Damdgpu=disabled -Dnouveau=disabled -Dvmwgfx=disabled -Domap=disabled -Dexynos=disabled -Dfreedreno=disabled -Dtegra=disabled -Dvc4=disabled -Detnaviv=disabled -Dcairo-tests=disabled -Dman-pages=disabled -Dvalgrind=disabled -Dtests=false -Dudev=false
  quiet drm env DESTDIR="$W/drm" ninja -C "$W/drmout" install
  for p in "$CROSS_PKGDIR"/*.pc; do sed "s|^prefix=/$|prefix=$(mp "$W/drm")|" "$p" > "$p.tmp" && mv "$p.tmp" "$p"; done
fi
export PATH="$W/bin:$PATH"
[ -f "$W/out/build.ninja" ] || quiet setup meson setup "$W/out" "$W/mesa" --cross-file "$W/cross.ini" --wrap-mode=nodownload $NONE -Db_ndebug=true -Dpanfrost-kmds=kbase -Dmesa-clc=system -Dprecomp-compiler=system -Dllvm=disabled -Dshader-cache=enabled -Dshader-cache-max-size=256M -Dzlib=disabled -Dexpat=disabled -Dxmlconfig=disabled -Dlibunwind=disabled -Dvalgrind=disabled -Dbuild-tests=false -Dvideo-codecs= -Dtools= -Dvulkan-icd-dir=x
quiet link ninja -C "$W/out" src/panfrost/vulkan/libvulkan_panfrost.so
# 原子输出与强制符号校验：失败绝不留下过时或损坏的 build/vulkan.mali.so
TMP="$R/build/vulkan.mali.so.tmp"; rm -f "$TMP"
DYLD_LIBRARY_PATH=${OC%/lib/rustlib*}/lib LD_LIBRARY_PATH=${OC%/lib/rustlib*}/lib "$OC" --strip-unneeded "$W/out/src/panfrost/vulkan/libvulkan_panfrost.so" "$TMP"
N=$(command -v llvm-nm || ls "$(dirname "$LLD")"/llvm-nm* /usr/bin/llvm-nm* /usr/lib/llvm-*/bin/llvm-nm 2>/dev/null | head -1)
[ -n "$N" ] || { echo "llvm-nm not found: cannot verify musl symbols"; rm -f "$TMP"; exit 1; }
if "$N" -D --undefined-only "$TMP" | grep -E ' pthread_(cancel|setcancel)'; then echo "HarmonyOS' C library does not have these"; rm -f "$TMP"; exit 1; fi
mv -f "$TMP" "$R/build/vulkan.mali.so"; ls -la "$R/build/vulkan.mali.so"
