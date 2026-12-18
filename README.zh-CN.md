# Location Bridge

[English](README.md) · [版本下载](https://github.com/Misaka-Skywalker/location-bridge/releases) · [更新记录](CHANGELOG.zh-CN.md)

<img src="docs/assets/icon.svg" width="96" height="96" alt="Location Bridge 应用图标">

Location Bridge 通过 Apple 的开发者位置模拟服务，将 Android 手机的位置发送到 iPad 或 iPhone。Android 助手采集并显示定位和运动数据，Termux 中的工作进程通过 `pymobiledevice3`，经 USB 或 Wi-Fi 发送选定的位置。

**仅供研究和测试，请勿用于安全关键决策。** 模拟位置可能影响目标设备上的其他应用。断开后请确认已恢复正常位置，尤其是在清除过程中发生断线时。

## 安装与连接

下方安装步骤默认下载稳定版。[1.1.2-test 预发布版](https://github.com/Misaka-Skywalker/location-bridge/releases/tag/v1.1.2-test) 增加低速滤波和实验性协调转弯识别。测试前请阅读[适用条件与限制](docs/public/adaptive-core.zh-CN.md)。

准备一台运行 Android 12 或更高版本的 ARM64 手机，以及用于测试的 iPad 或 iPhone。

1. [下载 Location Bridge APK](https://github.com/Misaka-Skywalker/location-bridge/releases/latest/download/location-bridge.apk)，安装到 Android 手机。
2. 从同一发行渠道安装 Termux 和 Termux:API，确保两个应用使用相同签名。手动打开一次 Termux，等待首次初始化完成。[F-Droid 上的 Termux](https://f-droid.org/en/packages/com.termux/) · [F-Droid 上的 Termux:API](https://f-droid.org/en/packages/com.termux.api/)
3. 从 Location Bridge 首页或设置打开**配置向导**。按提示授予 Android 权限、在 Termux 中启用外部应用调用，再安装桥接脚本和 ARM64 运行环境。打开**设置 → 配对新设备**，选择 USB 或 Wi-Fi。首次 Wi-Fi 配对需要 iOS／iPadOS 27 或更高版本，在要添加的设备上输入 Termux 显示的六位码即可。
4. 配置完成后点击**连接**。接有数据线且能识别目标时优先使用 USB，否则尝试 Wi-Fi。使用 Wi-Fi 时，请将两台设备接入同一网络，或让目标设备加入 Android 手机的热点。

有多台已配对设备时，可在连接时选择接收端。通过 Wi-Fi 可多选，连接后可逐台断开。

升级助手前先断开桥接，升级后在**设置 → 配置向导**最后一步更新 Termux 组件，再重新连接。重装 Termux 后更换配对密钥的步骤见[首次设置与连接排查](docs/public/app-launch.zh-CN.md)。

## 切换界面

默认使用**普通模式**。点击首页右上角的 **Pro 模式**进入仪表，按 **STD** 返回普通模式。也可以在**设置 → 界面模式**中选择。应用会记住选择并切换桌面图标。Pro 保留 1.0 的导航显示图标。切换界面不会停止定位、记录或桥接。[查看仪表操作和术语](docs/public/display-terms.zh-CN.md)

## 兼容性与限制

- 已在 iPad 上通过 USB 和 Wi-Fi 验证固定点与模拟轨迹，测试过的 USB 通道不依赖局域网。安卓手机覆盖升级至 0.8.0 后已验证旧配对可读取、链路测试可预览和取消。在搭载 Android 16 的 ARM64 手机上已验证从 0.8.5 覆盖安装 1.0.0 并打开仪表主页。全新安装、多台真机同时接收及 iPhone 接收模拟位置仍待端到端实测。真实移动时的持续传输、长时间运行和锁屏场景也仍待验证。
- 模拟服务**仅接收经纬度**。高度、精度和运动读数用于助手显示或作为元数据。手机没有有效定位时，蓝牙接收机也可提供输入位置。在测试版 1.1.2-test.5 的**设置 → 定位来源**中，可将弱信号 GNSS 设为优先，或拒选 NETWORK。按**确定**保存。[选源和惯导接替](docs/public/adaptive-core.zh-CN.md) · [仪表术语](docs/public/display-terms.zh-CN.md)
- 在**设置 → 语言**可选择简体中文、英语、日语、韩语、俄语和西班牙语。语言设置会保存，运行中的服务无需停止。

## 开发

[构建、测试与操作说明](docs/public/development.zh-CN.md) · [贡献指南](CONTRIBUTING.md) · [第三方许可说明](THIRD_PARTY_NOTICES.md)

版权所有 2026 Location Bridge contributors。项目采用 [GNU General Public License v3.0 or later](LICENSE)。依赖遵循各自许可，其中 `pymobiledevice3` 采用 GPL-3.0-or-later。
