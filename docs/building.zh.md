# 构建

[English](building.md)

可以在Mac和Ubuntu 24.04上构建。GitHub也使用Ubuntu 24.04构建每次修改，所需的软件包写在`.github/actions/parts/action.yml`中。

**所需工具：** clang、LLVM的链接器（Rust的`rust-lld`或NDK的`ld.lld`）、`glslangValidator`、Python 3、JDK 21、Android SDK（平台37）和NDK、Docker。构建Mesa还需要meson、ninja、bison 3（macOS自带的版本太旧）、flex，以及安装了mako和pyyaml的Python 3.10或更高版本。如果路径不同，请写入`local.env`（不纳入git），具体见`tools/env.sh`开头。

首次构建时，依次执行：

1. `sh tools/sysroot.sh`：将HarmonyOS部分所需的头文件放入`build/sysroot`。
2. `MESA=git检出目录 sh drivers/mesa/mesa.sh`：构建Turnip和OpenGL ES（`build/vulkan.tu.so`、`build/gles`）。所用的提交写在脚本中。
3. `sh drivers/mali/mali.sh`与`sh drivers/mali/kirin.sh`：按脚本中写明的固定提交获取Mesa和针对Arm内核驱动的补丁，构建两个PanVK驱动（CSF架构的`build/vulkan.mali.so`与麒麟990 / Mali-G76等Job Manager架构的`build/vulkan.mali.jm.so`，运行时自动选择）。仅限Linux，所需软件包见`.github/actions/parts/action.yml`（macOS上的Docker命令见[麒麟990说明](kirin990.md)）。如只需在本机构建Adreno版本，可在运行`build.sh`时设置`DROIDMONY_NO_MALI=1`；在容器里构建需要忽略宿主机`local.env`时，设置`DROIDMONY_IGNORE_LOCAL_ENV=1`。
4. `sh chip/build.sh`：下载OpenHarmony的源代码，构建安全芯片（`build/chip`）。所用的提交写在`chip/sources.txt`中。不需要固件。

之后：

* `sh build.sh all`：构建运行时、驱动、Android部分和应用，运行测试，并生成`build/droidmony.apk`。
* 如果只修改了`app/`、`shared/`、`overlay/`或`tools/`，执行`sh build.sh`即可。

`VARIANT=debug sh build.sh`会生成调试版，可以用`adb shell run-as com.harmory.kun`读取其中的文件。请不要分发调试版。

**签名密钥。** 首次构建时会生成`build/debug.jks`。要使用其他密钥，请设置`DROIDMONY_KEY`、`DROIDMONY_KEY_ALIAS`和`DROIDMONY_KEY_PASS_FILE`（只包含密码的文件）。Android只接受用同一密钥签名的更新；更换密钥后，必须先卸载应用，所有容器也会随之删除。

测试方法和各文件夹的说明，请参阅[英文版](building.md#tests)。
