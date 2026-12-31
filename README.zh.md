<p align="center">
  <img src="docs/header.svg" alt="Droidmony" width="880">
</p>

<p align="center">
  在Android手机上运行HarmonyOS的应用，无需root，也不使用虚拟机。
</p>

<p align="center">
  <a href="#开始使用">开始使用</a> ·
  <a href="#工作原理">工作原理</a> ·
  <a href="docs/building.zh.md">构建</a> ·
  <a href="README.md">English</a> ·
  <a href="README.ja.md">日本語</a>
</p>

---

Droidmony-NEXT（基于 [NarYuki/Droidmony](https://github.com/NarYuki/Droidmony)）可以在Android手机上启动HUAWEI原版的HarmonyOS 7。程序直接在手机的CPU上运行，内核的工作由运行时承担。除了Pura 70 Pro+的HarmonyOS，也可以运行MateBook Pro的桌面版HarmonyOS。

> **仍在开发中。** 部分功能还无法使用，显示也存在一些问题。支持搭载Snapdragon（Adreno）与新一代Arm Mali / Immortalis CSF GPU（如联发科天玑 9000–9500）的手机。在小米15T Pro（天玑 9400+，Immortalis-G925）上可以启动，并正常显示锁屏、桌面和设置；其他机型的实测与适用情况见 [docs/mali.md](docs/mali.md)。本发行版采用独立包名 `com.harmory.kun`，可与上游 `moe.n4tsu.ash` 共存安装。

## 功能

- **多个容器。** 手机版和桌面版HarmonyOS可以并存，应用和数据各自独立。
- **GPU渲染。** 画面、玻璃效果和WebGL都由手机的GPU绘制，并支持120 Hz屏幕。
- **声音和相机。** HarmonyOS可以使用Android的扬声器、麦克风和相机。
- **与Android同步。** 网络、SIM卡状态、电量、屏幕亮度、时间和时区会随Android变化。
- **免 AppGallery 全能侧载 `.hap`。** 未签名的包也可以安装，Droidmony会在手机上为它签名。支持本地多选、导入目录批量直推（`tools/sideload_push.py`）与局域网浏览器隔空上传，并提供安装前权限预览与 ACL 开关。
- **文件直通手机「文件管理」。** 容器内下载和文档实时双向映射到手机 `Download/HarmonyOS/` 目录，并内置系统级 `DocumentsProvider` 兜底访问。
- **本地固件包自动发现与迁移。** 自动查询并复用本地 7–12 GB 鸿蒙固件 zip，支持断点续传，重装或升级无需重复下载。
- **编辑系统。** 可以更改型号和序列号，打开root Shell、日志以及HUAWEI原装的恢复模式。
- **三指菜单。** 从屏幕顶部向下滑动，可以打开电脑布局的键盘、性能显示和电源菜单。也可以改用屏幕上的按钮打开。

## 尚未支持

以下是接下来想要实现的内容，没有固定的先后顺序，也欢迎参与。

- **Adreno 与 CSF 架构 Mali 以外的 GPU。** 搭载 Xclipse、PowerVR 的手机暂无法运行；旧款 Job Manager 架构 Mali（如 G57/G68/G77/G78）缺少 `drivers/kbase.h` 依赖的 CSF 队列，也不支持（[列表](docs/mali.md)）。
- **从AppGallery下载应用。** 它要求提供只有HUAWEI真机才有的证书，因此无法使用。HUAWEI ID可以登录，应用可以通过Droidmony安装 `.hap` 文件。
- **通话和短信。** 可以显示SIM卡状态，但无法在HarmonyOS中打电话或收发短信。
- **蓝牙、NFC和定位。**
- **指纹识别。** 运动传感器和振动已通过桥接接入Android。
- **USB。** HarmonyOS无法识别连接到USB接口的设备，只有键盘和鼠标可以通过Android使用。调试只能通过Wi-Fi进行，且尚未充分测试。
- **休眠时的闹钟。** HarmonyOS无法唤醒休眠中的Android。
- **在HarmonyOS中更新系统。** 尚未确认能否正常更新。
- **相机拍摄模式。** 人像、夜景和专业模式拍出的照片与普通拍照模式相同。
- **HDR。** 可以开启，但仍在试验阶段。
- **同时运行多个容器。** 可以创建多个容器，但同一时间只能运行一个。
- **其他机型的固件。** 目前只测试过Pura 70 Pro+和MateBook Pro。

## 工作原理

HarmonyOS的每个进程都作为应用内的普通Linux进程运行。Android内核没有的功能，以及应用无权使用的系统调用，都由Droidmony的运行时代为处理。

图形部分使用Mesa的Turnip驱动（Adreno）或PanVK驱动（Mali / Immortalis CSF），加上为HarmonyOS编写的适配层，交给手机的GPU绘制。画面、触摸、声音、视频、相机、Wi-Fi和SIM卡通过专用驱动与Android连接。

详情请参阅[docs/how-it-works.md](docs/how-it-works.md)（英文）。

## 开始使用

1. 从[发布页面](https://github.com/willingkun/Droidmony-NEXT/releases/latest)下载APK并安装，也可以[自行构建](docs/building.zh.md)。
2. 打开Droidmony，在初次设置中解除电池和进程数的限制。HarmonyOS会使用100多个进程。
3. 创建容器。应用会从HUAWEI的服务器下载固件（7 GB，桌面版为12 GB），也可以使用已有的更新包。
4. 启动容器，完成初始设置。

需要Android 12或更高版本，以及4.19或更高版本的内核。创建容器需要13 GB可用空间，桌面版需要22 GB。

## 参与项目

问题、建议和机型测试结果请提交到[issue](https://github.com/willingkun/Droidmony-NEXT/issues/new/choose)，使用上的疑问请发到[Discussions](https://github.com/willingkun/Droidmony-NEXT/discussions)。提交Pull Request的方法见[CONTRIBUTING.zh.md](CONTRIBUTING.zh.md)。也欢迎翻译应用（[翻译方法](docs/translating.zh.md)）。安全漏洞请[私下报告](SECURITY.md#安全)。

## 权利声明

Droidmony是独立项目，与Huawei和Google没有关联。HarmonyOS、HUAWEI、Pura、MateBook和AppGallery是Huawei的商标，Android是Google LLC的商标。本仓库不包含HUAWEI的固件。

图标中的机器人由Google创建并共享的Android机器人修改而成，依照[知识共享 署名3.0](https://creativecommons.org/licenses/by/3.0/)许可证使用。

## 许可证

[AGPL-3.0](LICENSE)。他人的成果适用各自的许可证（[THIRD_PARTY.md](THIRD_PARTY.md)）。

## 致谢

Droidmony-NEXT 基于 NarYuki 的 [Droidmony](https://github.com/NarYuki/Droidmony) 开发，原项目灵感来自 [iDroid](https://github.com/tiann/iDroid)，在此向所有原作者致以衷心感谢。

Mali GPU 的移植由 [adamk324](https://github.com/adamk324) 完成，基于 Mesa 的 PanVK 以及 [panvk-kbase-android](https://github.com/zenithblue-oss/panvk-kbase-android) 针对 Arm 内核驱动的补丁。
