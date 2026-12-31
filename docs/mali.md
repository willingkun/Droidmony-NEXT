# Which Mali GPUs can run it

**[adamk324](https://github.com/adamk324) tested the Immortalis-G925 on a Xiaomi 15T Pro.** A Pixel 9 Pro with a Mali-G715 has also reached the setup guide, and an Honor 30 Pro (Kirin 990 5G, Mali-G76 MP16) reaches the home screen on HarmonyOS 4.2 (Linux 5.10). If you try another phone, please report how far it gets.

![HarmonyOS 7 on the Xiaomi 15T Pro: setup guide, home screen, editing it, a panel over it, settings](mali-g925.jpg)

*Taken on that phone on 2026-12-28. The name of the Wi-Fi is painted over.*

To find your GPU: Android's settings name the chip under "About phone", and Droidmony shows it on the page "Requirements".

## Works, tested

| GPU | Phone | What works | Not tried yet |
| --- | --- | --- | --- |
| **Mali-G1-Ultra MC12** | **vivo V2502A**, Dimensity 9500, Android 17 | Cold start, home, browser (ArkWeb Vulkan), audio/video, LTPO 1.95 FPS idle / 90–120 FPS swipe | Camera, long soak |
| **Immortalis-G925 MC12** | **Xiaomi 15T Pro**, Dimensity 9400+, 12 GB, Android 17, kernel 6.6 | Start, setup guide, lock screen, home screen, settings, sound of the start | Browser, camera, films, a long run |
| **Mali-G715 MC7** | **Pixel 9 Pro**, Tensor G4, Android 17, kernel 6.1, kbase 1.38 | Start and pages of the setup guide (Pura 70 Pro+ 7.0.0.107 SP8) | Home screen, apps, a long run |
| **Mali-G76 MP16** | **Honor 30 Pro** (EBG-AN00, pre-spin-off Huawei/HONOR), Kirin 990 5G, 8 GB, HarmonyOS 4.2.0.121 / Android 12, Linux 5.10.43, kbase JM 11.38 | Start, boot logo, setup guide, home screen, settings, WLAN, browser, camera app (photos saved), Huawei Video, HAP installs (PiliNara, ZhihuPlus), lock/sleep/wake, touch, 7-hour idle run | Everyday physical rotation, other Kirin 990 models |

On this Pixel, PanVK times out on the second command stream when three share a queue group. Droidmony asks PanVK for a group per stream on Tensor G4. This also turns off incremental rendering, so a scene that fills the tiler heap may still fail. See [panvk-kbase-android #46](https://github.com/zenithblue-oss/panvk-kbase-android/issues/46).

## May work, by phone

These GPUs take their work the same way as the G925 (a "command stream frontend"), which is what Droidmony's fences for Mali need (`drivers/kbase.h`), and the driver, PanVK, knows them. For those marked with * the makers of the [patches for Arm's kernel driver](https://github.com/zenithblue-oss/panvk-kbase-android) report that their own driver tests passed; that was with Android, not with HarmonyOS.

| Mali GPU | Chips | Phones and tablets, for example |
|---|---|---|
| G1-Ultra*, G1-Premium, G1-Pro | Dimensity 9500, 9600 / 9600M (`MT6993`) | vivo X300, OPPO Find X9 |
| G925*, G725, G625 | Dimensity 9400, 9400+ | vivo X200, OPPO Find X8, Galaxy Tab S11 |
| G720*, G620 | Dimensity 9300, 9300+, 8400 | Xiaomi 14T Pro, vivo X100, POCO X7 Pro, Galaxy Tab S10+ |
| G715*, G615* | Dimensity 9200, 9200+, 8300, 7300; Tensor G3, G4 | Xiaomi 13T Pro, Xiaomi 14T, POCO X6 Pro, Pixel 8, Pixel 9 |
| G710*, G610 | Dimensity 9000, 8000, 8100, 8200, 7200; Tensor G2 | Xiaomi 13T, Redmi Note 13 Pro+, Pixel 7 |
| G310 | few phones | |

### Older Mali: job manager

Older Bifrost GPUs take their work through a job manager instead of a command stream frontend. Droidmony has a fence path for them too: two small software jobs wait on a byte in shared memory and turn that wait into a real `sync_file`, and `KBASE_IOCTL_SOFT_EVENT_UPDATE` wakes it when Android has displayed the frame (`drivers/kbase.h`). This needs kbase uAPI 11.x; `tests/kbase.cc` passes on the Honor 30 Pro.

For Job Manager GPUs such as the Mali-G76 in Kirin 990, Droidmony bundles `vulkan.mali.jm.so` (built by [`drivers/mali/kirin.sh`](../drivers/mali/kirin.sh) and selected automatically at runtime) with [soulexit's PanVK patches](https://github.com/soulexit/panvk-kirin990) and `drivers/mali/kirin990.patch` (72-byte job atoms, intra-batch varying fix, 2x→4x MSAA promotion on `arch < 12`, JM fence export via ioctl 24, default `PANVK_OVERLAP`, and hiding `VK_KHR_swapchain_maintenance1` while the rotation crash is not root-caused). See [Kirin 990 notes](kirin990.md) for build and test details.

| Mali GPU | Chips | Notes |
|---|---|---|
| G76 MP16 | Kirin 990 4G/5G | Honor 30 Pro (EBG-AN00) reaches the home screen and runs apps on HarmonyOS 4.2 / Android 12 / kernel 5.10.43 / kbase 11.38 (HarmonyOS 4.2 upgrades Kirin 990 to Linux 5.10; EMUI's older Linux 4.14 kernel is not supported). P40, Mate 30 and other Kirin 990 phones run the same GPU and kbase family and are likely to work, but have not been tested with Droidmony. |
| G78, G77, G68, G57, G72, G71, G52, G51, G31 | Kirin 9000/9000E, Pixel 6, Galaxy S21 (Exynos), Helio G99 and many cheaper phones | PanVK knows them and the job-manager fences may work on kernels with the same ioctls, but Droidmony has not been tested on them. Some are slow for HarmonyOS' glass effects. |
The same model can be sold with different chips: look at the chip, not only at the name. Phones with little memory or a small GPU (7200, 7300) may start and still be too slow to use.

What decides beside the GPU: Android 12, Linux 4.19 or newer, 13 GB of free storage, and enough memory: about 150 processes run, they took some 3 to 4 GB on the phone above. Another maker's memory allocator can bring surprises of its own; MediaTek's did ([how it works](how-it-works.md)).

**A first start on another Mali phone can restart the phone.** That happened here once, before the fault was found. Save what is open in other apps.

## Does not work

| Mali | Why |
|---|---|
| G78, G77, G68, G57 (Pixel 6, Galaxy S21 with Exynos, Helio G99 and many cheaper phones) | They take their work in another way (a "job manager"). PanVK knows them, but the fences of `drivers/kbase.h` do not exist there; something else would have to be written |
| G76, G72, G71, G52, G51, G31 | The same, and they are slow for HarmonyOS' glass effects |
| G510 | Not in the driver's table of models |
| G2-Ultra NX (Dimensity 9600 Pro, `MT6995`, arch v15 Magni) | Not yet supported by upstream `panvk-kbase-android` v27.0.0 / Mesa (`PER_ARCH_FUNCS` stops at v14 and `pan_model.c` has no v15 entry yet); CSF probing does not block it once upstream adds v15 support |
| T series | Too old: no Vulkan driver for them |

Even a phone whose Mali is in the table above can stop at the logo: the requirements check cannot test every driver path in advance.

## Fences, caching and driver tests

The fences for Mali (`drivers/kbase.h`) use kbase's KCPU queues to make real `sync_file` descriptors. After raising the shared number they clean the cache line to the point of coherence, and the fence cache in `drivers/link.h` reuses a fence for the same sequence number instead of queueing dozens of copies. `drivers/mali/mali.patch` also bounds CPU waits on external sync files (`PANVK_KBASE_SYNC_WAIT_TIMEOUT_MS`, default 3000 ms), frees sync-file waiter descriptors when semaphores are reused or destroyed, keeps out-of-range constant-table reads inside the table, and clears `BASE_MEM_COHERENT_SYSTEM` on buffers that go to the screen.

`tests/kbase.cc` and `tests/mali.cc` test those fences and the PanVK driver directly on a phone, without starting HarmonyOS. Their header comments give the build and `adb` commands.

---

# 联发科天玑 / Mali GPU 支持说明

Droidmony 通过 Mesa **PanVK** 直接在 Arm 原生内核驱动（`/dev/mali0`，`mali_kbase`）上运行，无需 Root 权限，支持具备 CSF（Command Stream Frontend）硬件队列的 Mali / Immortalis GPU。

## 支持的天玑与 Mali 芯片矩阵

| Mali / Immortalis GPU | 架构代次 | 代表天玑芯片 | 典型设备 |
| --- | --- | --- | --- |
| Mali-G1-Ultra / G1-Premium / G1-Pro | 5th Gen (v14, CSF) | 天玑 9500 / 9600 / 9600M (`MT6993`) | vivo X300 系列 (`V2502A`)、OPPO Find X9 |
| Immortalis-G925 / Mali-G725 / G625 | 5th Gen (v13, CSF) | 天玑 9400 / 9400+ (`MT6991`) | 小米 15T Pro、vivo X200、OPPO Find X8 |
| Immortalis-G720 / Mali-G720 / G620 | 5th Gen (v12, CSF) | 天玑 9300 / 9300+ / 8400 | vivo X100、小米 14T Pro、Galaxy Tab S10+ |
| Immortalis-G715 / Mali-G715 / G615 | Valhall (v11, CSF) | 天玑 9200 / 9200+ / 8300 / 7300 | 小米 13T Pro / 14T、POCO X6 Pro |
| Mali-G710 / G610 / G310 | Valhall (v10, CSF) | 天玑 9000 / 8000 / 8100 / 8200 / 7200 | Redmi Note 13 Pro+、小米 13T |

## 暂不直接支持的旧款 Mali（Job Manager 架构）

- 底层 PanVK 代码库虽包含 arch v6/v7/v9 实验性路径，但 Droidmony 的显示同步桥（`drivers/kbase.h`）依赖 CSF KCPU 同步队列。
- 因此 Mali-G78 / G77 / G68 / G57 / G76 / G72 / G52（如天玑 1200、天玑 1080、Helio G99）等旧款 Job Manager 芯片会被 `Limits.probeGpu()` 与 `drivers/vulkan/icd.cc` 明确识别为不支持，不会在引导页误判通过。

## 近五年主流平台兼容矩阵（2022–2026）

| 阵营 / SoC | GPU 架构 | 当前状态 | 关键说明 |
| --- | --- | --- | --- |
| 高通骁龙 7xx / 8xx（Adreno 7xx / 840） | KGSL + Turnip | 已适配 | 合入 Flutter 双等 semaphore 去重与低描述符集恢复；本轮未在骁龙真机复测 |
| 高通骁龙 6xx（Adreno 650 等） | KGSL + Turnip（旧同步源） | 已合入补丁 | `drivers/link.h` 支持 `SyncSource` 回退，`blur.h` 自动切 `set 3` 并恢复绑定（无真机实测） |
| 高通骁龙 8E6 / SM8950（Adreno 845 / 850） | KGSL + Turnip（gen81100） | 补丁已写入 | `drivers/mesa/mesa.patch` 已合入 `Adreno 845/850` 支持，待后续 CI 重编 `vulkan.tu.so`（Issue #1，无真机实测） |
| 联发科天玑 7200–9500 / 9600M（Mali CSF） | kbase + PanVK (v10–v14) | 已真机验证 | vivo V2502A（天玑 9500 / G1-Ultra）实测运行，默认启用 ArkWeb Vulkan；天玑 9600 / 9600M（`MT6993` 系 G1-Ultra）归属同一 v14 支持范围 |
| 联发科天玑 9600 Pro（`MT6995`，Mali-G2-Ultra NX） | kbase + PanVK (v15 Magni) | 暂不支持（待上游） | 探测层（`drivers/kbase.h` / `icd.cc`）不拦截 v15 CSF，但当前上游 `panvk-kbase-android` v27.0.0 与 Mesa `pan_model.c` 仅实现到 v14（`PER_ARCH_FUNCS(14)`），无 v15 后端与公开 `PAN_PROD_ID` |
| Google Tensor G3 / G4（Mali-G715） | kbase 1.38 + PanVK | 已合入缓解 | `Graphics.kt` 自动注入 `PANVK_KBASE_TILER_IR=0` 避免多子队列超时（缓解 Issue #3，无真机实测） |
| 华为麒麟 8000（Mali-G610 CSF） | kbase + PanVK (v10) | 实验观察 | 属 CSF 理论支持范围；上游 `#124` 存在外部导入失败，已增强 `icd.cc` 诊断日志与环境变量透传接口 |
| 联发科/麒麟旧 JM Mali（G78/G77/G68/G57） | kbase JM | 暂不支持 | 需二期软同步桥与 JM PanVK 分支，`Limits.probeGpu()` 诚实拦截 |
| 华为麒麟 9000S / 9010 / 9020 / 9030（Maleoon） | Maleoon 910/920/935 | 物理受限 | GPU ISA 闭源且无开源 Mesa Vulkan 驱动，当前无法支持 |

## 联发科平台关键适配说明

1. **Gralloc 多 FD 解析与 64 KiB 元数据对齐（`native/screen.cc`、`protocol/disp.h`）**：联发科 `AHardwareBuffer` 在像素 `dma-buf` 之前包含私有元数据 FD，通过遍历 `/proc/self/fd/*` 并结合 `fstat(st_size)` 严格校验容量精确定位像素缓冲（找不到直接返回 `-1`，绝不回退私有 FD）；元数据偏移统一按 64 KiB 对齐，同时兼容 4 KiB / 16 KiB / 64 KiB 页内核。
2. **防未缓存内存 SError 整机重启与跨进程并发（`drivers/display/gralloc.cc`、`native/screen.cc`）**：彻底移除图像末尾元数据区上的 ARM64 原子 RMW 指令与 `memset`，Mali 设备申请 cached 缓冲区（`0x33`）；写者通过 `/dev/msh/meta.lock` 的 `F_OFD_SETLKW`（按 buffer inode 偏移）实现跨进程互斥，读者校验严格递增偶数 seqlock 并在写者崩溃残留奇数时安全拒绝。
3. **Kbase CQS 缓存清理与 fence 缓存复用（`drivers/kbase.h`、`drivers/link.h`）**：写入 CQS 事件序号后执行 `dc cvac` + `dsb sy` 再发 `CS_EVENT_SIGNAL`；同序号 fence 通过 `F_DUPFD_CLOEXEC` 复用，避免 64 layer 导出命令放大，导出失败与已完成严格区分。
4. **PanVK 外部 sync_file 生命周期与超时保护（`drivers/mali/mali.patch`）**：修复上游 `panvk_physical_device.c` 在 `wait_one`/`signal`/`reset`/`move`/`set_pending` 路径上的 `kbase_sync_file_waiter` FD 与堆内存泄漏，并为队列外部 sync 等待设置有限超时（默认 3000 ms，可用 `PANVK_KBASE_SYNC_WAIT_TIMEOUT_MS` 覆盖）。
5. **ACE-Lite 缓存一致性与常量表越界防护（`drivers/mali/mali.patch`、`drivers/vulkan/icd.cc`）**：所有外部共享 `dma-buf` 导入均清除 `BASE_MEM_COHERENT_SYSTEM` 以防 64 字节（16px）条纹残影；常量表动态与常量越界索引均按原始 `align_mul` 契约无符号上限钳制，防止 GPU MMU Fault。
6. **Linux 6.12 兼容（`runtime/binder.cc`、`runtime/sys.cc`）**：所有 `'b'` magic ioctl 先经 `ctx_real()` 验证再分发；为 `fstat`、`newfstatat` 和 `statx` 下的 `anon_inode:sync_file` 统一补齐 `S_IFCHR` 类型位防止 FD 泄漏。

## 真机验证工具

`tests/kbase.cc`、`tests/mtk_gralloc.cc` 与 `tests/mali.cc` 文件头均附带交叉编译与真机 ADB 压测命令，可在不启动完整 HarmonyOS 容器的情况下独立回归 KCPU 同步、Gralloc 跨进程并发、PanVK 零 FD 泄漏、超时恢复与越界常量表 shader。
