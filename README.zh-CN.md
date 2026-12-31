# Location Bridge

[English](README.md) · [版本下载](https://github.com/Misaka-Skywalker/location-bridge/releases) · [更新记录](CHANGELOG.zh-CN.md)

<img src="docs/assets/icon.svg" width="96" height="96" alt="Location Bridge 应用图标">

Location Bridge 通过 Apple 的开发者位置模拟服务，将 Android 手机的位置发送到 iPad 或 iPhone。Android 助手采集并显示定位和运动数据，Termux 中的工作进程通过 `pymobiledevice3`，经 USB 或 Wi-Fi 发送选定的位置。

断开后请确认目标设备已恢复正常位置，尤其是在清除过程中发生断线时。

## 安装与连接

当前源码为 **1.1.4-test.2（构建 43）**，改进推出、滑行转弯、起飞加速和 INS 接管期间的连接。下载链接指向最新公开版。覆盖安装 APK 后，请在**设置 → 配置向导**最后一步更新 Termux 组件。

准备一台运行 Android 12 或更高版本的 ARM64 手机，以及用于测试的 iPad 或 iPhone。

1. [下载 Location Bridge APK](https://github.com/Misaka-Skywalker/location-bridge/releases/latest/download/location-bridge.apk)，安装到 Android 手机。
2. 从同一发行渠道安装 Termux 和 Termux:API，确保两个应用使用相同签名。手动打开一次 Termux，等待首次初始化完成。[F-Droid 上的 Termux](https://f-droid.org/en/packages/com.termux/) · [F-Droid 上的 Termux:API](https://f-droid.org/en/packages/com.termux.api/)
3. 从 Location Bridge 首页或设置打开**配置向导**。按提示授予 Android 权限、在 Termux 中启用外部应用调用，再安装桥接脚本和 ARM64 运行环境。打开**设置 → 配对新设备**，选择 USB 或 Wi-Fi。首次 Wi-Fi 配对需要 iOS／iPadOS 27 或更高版本，在要添加的设备上输入 Termux 显示的六位码即可。
4. 配置完成后点击**连接**。接有数据线且能识别目标时优先使用 USB，否则尝试 Wi-Fi。使用 Wi-Fi 时，请将两台设备接入同一网络，或让目标设备加入 Android 手机的热点。

有多台已配对设备时，可在连接时选择接收端。通过 Wi-Fi 可多选，连接后可逐台断开。

升级助手前先断开桥接，更新 Termux 组件后再重新连接。重装 Termux 后更换配对密钥的步骤见[首次设置与连接排查](docs/public/app-launch.zh-CN.md)。

## 切换界面

默认使用**普通模式**。点击首页右上角的 **Pro 模式**进入仪表，按 **STD** 返回，也可以在**设置 → 界面模式**中选择。应用会记住选择，切换界面时定位、记录和桥接会继续运行。Pro 暂记栏出现琥珀色提示或白色 **LINK** 信息时，按 **CLR** 收起提示，原有输入会重新显示。编辑文字时短按删除末尾字符，长按清空。[查看仪表操作和术语](docs/public/display-terms.zh-CN.md)

## 没有 GNSS 时手动对准

启动定位并开启惯性推算，静止约三秒。打开 **INS → ALIGN ON REF** 或 **设置 → ALIGN ON REF**，核对参考位置或手动输入 WGS84 十进制度坐标，按 **ALIGN ON REF** 确认。助手在确认时将地速设为零，随后按运动传感器推算。移动中对准会带入初速误差。**设置 → 定位来源 → 固定安装增强**默认开启，手持时请关闭。[使用条件与漂移限制](docs/public/adaptive-core.zh-CN.md)

## 定位与显示

桥接向目标设备发送经纬度。助手另外显示高度、精度和运动读数。手机没有可用定位时，符合条件的蓝牙接收机可提供位置。

**INS EPU** 显示当前推算位置的不确定度。恢复 GNSS 时，**LAST POS Δ** 显示校准前的位置差。在**设置 → 定位来源**中，可优先使用 GNSS 或拒选 NETWORK，按**确定**保存。[选源和惯导接替](docs/public/adaptive-core.zh-CN.md)

在**设置 → 语言**可选择简体中文、英语、日语、韩语、俄语和西班牙语。语言设置会保存，服务可继续运行。

## 开发

[构建、测试与操作说明](docs/public/development.zh-CN.md) · [贡献指南](CONTRIBUTING.md) · [第三方许可说明](THIRD_PARTY_NOTICES.md)

版权所有 2026 Location Bridge contributors。项目采用 [GNU General Public License v3.0 or later](LICENSE)。依赖遵循各自许可，其中 `pymobiledevice3` 采用 GPL-3.0-or-later。
