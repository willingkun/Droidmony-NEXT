# Building

[简体中文](building.zh.md)

Works on a Mac, and on Ubuntu 24.04: that is how GitHub builds every change (`.github/actions/parts/action.yml` has the packages it needs).

**Needed:** clang, LLVM's linker (Rust's `rust-lld` or the NDK's `ld.lld`), `glslangValidator`, Python 3, JDK 21, the Android SDK (platform 37) and NDK, Docker. For Mesa also meson, ninja, bison 3 (macOS' own is too old), flex, and Python 3.10 or later with mako and pyyaml (without them meson says that Python itself is missing). Paths that differ go into `local.env` (not in git), see the head of `tools/env.sh`.

Once:

1. `sh tools/sysroot.sh` puts the headers for HarmonyOS' side into `build/sysroot`.
2. `MESA=GIT_CHECKOUT sh drivers/mesa/mesa.sh` builds Turnip and OpenGL ES (`build/vulkan.tu.so`, `build/gles`). The commit is named in the script.
3. `sh drivers/mali/mali.sh` and `sh drivers/mali/kirin.sh` fetch Mesa and the patches for Arm's kernel driver at fixed commits and build both PanVK drivers (`build/vulkan.mali.so` for CSF GPUs and `build/vulkan.mali.jm.so` for Job Manager GPUs such as Kirin 990 / Mali-G76 on HarmonyOS 4.2). On Linux only; the packages they need are in `.github/actions/parts/action.yml` (see [Kirin 990 notes](kirin990.md) for a Docker invocation on macOS). Set `DROIDMONY_NO_MALI=1` when running `build.sh` if you only want an Adreno build locally, and set `DROIDMONY_IGNORE_LOCAL_ENV=1` inside a container that should ignore a workstation's `local.env`.
4. `sh chip/build.sh` fetches OpenHarmony's sources and builds the security chip (`build/chip`). The commits are in `chip/sources.txt`; `REF=master` takes the newest instead. No firmware is needed: the names of HarmonyOS' functions in `chip/names.txt` are enough for the linker.

Then:

* `sh build.sh all` builds runtime, drivers, Android's side and the app, runs the tests, and leaves `build/droidmony.apk`.
* `sh build.sh` is enough when only `app/`, `shared/`, `overlay/` or `tools/` changed.

`VARIANT=debug sh build.sh` makes one whose files `adb shell run-as com.harmory.kun` can read. Do not give that one to others.

**The key.** The first build makes `build/debug.jks`. Another one is named by `DROIDMONY_KEY`, `DROIDMONY_KEY_ALIAS` and `DROIDMONY_KEY_PASS_FILE`, a file with nothing but the passphrase; `VARIANT=debug` never uses it. Android accepts an update only with the same key; with another one the app has to be removed first, and every container goes with it. How a release is made: [releasing.md](releasing.md).

## Tests
* `sh tests/display.sh` uses the NDK and adb to test display registration, buffer allocation and frame fences on an Android phone. It needs no firmware or installed app. The Android handler acknowledges the frame without a visible surface, so this checks the display protocol only.
* `./gradlew :shared:jvmTest` (part of `build.sh`). `DROIDMONY_SIGNER=hap-sign-tool.jar` also checks signed HAPs with OpenHarmony's own tool, `DROIDMONY_HAP=FILE` with a real package.
* `sh tools/try.sh UPDATE.zip DIR` makes a HarmonyOS out of an update package on the computer, with the code that runs on the phone.
* `sh tools/licenses.sh` after changing a dependency: is every library on the app's page of licences?
* `tests/` holds small programs for the runtime, each with its use in its head.
* After `sh drivers/build.sh`, run `sh tests/blur.sh` and copy `build/tests/blur` into the running guest. Run it there to check the HPS descriptor set limit, scaling, both blur axes and reuse of larger work images. The timings include queue submission and waiting for the GPU, excluding upload and readback.

## Folders
| Folder | What |
|---|---|
| `app/` | the Android app: pages, the screen HarmonyOS runs in, recovery |
| `shared/` | the app's logic without Android (firmware, containers, HAP signing), with tests |
| `native/` | Android's side of screen, sound, video, camera and terminal; reader of firmware images |
| `runtime/` | the kernel's parts: system calls, binder, paths, devices, network |
| `drivers/` | HarmonyOS' side of the hardware, and the patch for Mesa |
| `protocol/` | what `native/` and `drivers/` say to each other |
| `chip/` | the security chip as software |
| `overlay/` | files laid over a firmware's |
