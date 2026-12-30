# 联发科天玑 / Mali GPU 支持说明

Droidmony 通过 Mesa **PanVK** 直接在 Arm 原生内核驱动（`/dev/mali0`，`mali_kbase`）上运行，无需 Root 权限，支持具备 CSF（Command Stream Frontend）硬件队列的 Mali / Immortalis GPU。

## 支持的天玑与 Mali 芯片矩阵

| Mali / Immortalis GPU | 架构代次 | 代表天玑芯片 | 典型设备 |
| --- | --- | --- | --- |
| Mali-G1-Ultra / G1-Premium / G1-Pro | 5th Gen (v14, CSF) | 天玑 9500 (`MT6993`) | vivo X300 系列 (`V2502A`)、OPPO Find X9 |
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
| 联发科天玑 7200–9500（Mali CSF） | kbase + PanVK (v10–v14) | 已真机验证 | vivo V2502A（天玑 9500 / G1-Ultra）实测 120 Hz 流畅运行，默认启用 ArkWeb Vulkan 规避浏览器崩溃 |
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
