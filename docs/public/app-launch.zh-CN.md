# 从 Android 助手配置和连接定位桥

[English](app-launch.md) · [首页](../../README.zh-CN.md)

## 配置 Termux

1. 从首页或设置打开**配置向导**。开启 Android 系统定位，授予助手精确位置权限。
2. 从同一来源安装 Termux 和 Termux:API，确保签名一致。点击**打开 Termux**，也可从 Android 应用列表手动打开。等待首次初始化结束，再返回向导。
3. 点击**允许 Termux 命令**，在信任助手的前提下通过 Android 系统提示授权。点击**复制命令**，打开 Termux，粘贴并运行命令，将 `allow-external-apps` 设为 `true`。
4. 点击**安装组件**，准备桥接脚本和 ARM64 运行环境。若提示配对助手与 Termux，请先核对两处显示的指纹，确认一致后再继续。已有的助手配对和目标配置可继续使用。

首次安装需要安卓手机联网访问 Termux 软件源、Docker Hub 和 PyPI。已有环境可点击**修复 / 更新环境**刷新组件。如果安装会话意外中断，可返回向导解除等待后重试。Termux 中若还有安装进程在运行，请先等它结束。

这项 Android 权限允许助手在 Termux 中执行命令并访问其环境和文件。助手只运行固定的配置和桥接脚本。启用 Termux 的外部调用设置后，其他已获得 `RUN_COMMAND` 权限的应用也可发起请求。如需撤销，请在 Android 设置中取消助手的 Termux 命令权限，并在 `~/.termux/termux.properties` 中将 `allow-external-apps` 设为 `false`，然后在 Termux 中运行 `termux-reload-settings`。

## 配对目标设备

在 iPad 或 iPhone 的**设置 → 隐私与安全性 → 开发者模式**中打开开关，重启并解锁后再确认一次。如果找不到开关，可先连接 Mac，在 Xcode 中发起设备配对，再回到设置查看。目标设备的 UDID 可在电脑的 Finder 或 iTunes 设备信息中查看。[Apple 开发者模式说明](https://developer.apple.com/documentation/xcode/enabling-developer-mode-on-a-device)

- **USB 配对。** 用数据线连接 Android 手机和目标设备，在向导中点击**USB 配对**。允许 Android 访问 USB 设备，解锁目标设备，按提示点击**信任**，需要时输入目标设备的锁屏密码。仅有一个可识别的 USB 目标时，可留空 UDID 由向导识别。留空也可沿用已有目标配置。
- **Wi-Fi 配对。** 向导中的首次 Wi-Fi 配对使用 `pymobiledevice3` 11.52.1 的 `remote pair-host`，要求 iOS／iPadOS 27 或更高版本。将两台设备接入同一网络，填写目标 UDID，已有记录时可沿用。点击**Wi-Fi 配对**，在目标设备上进入**设置 → 开发者 → 已配对的 Mac（Paired Macs）**，在**其他设备**中选择广播出来的主机，再在目标设备上输入 Termux 显示的六位码。旧版系统可使用 USB，或继续使用已经可用的 Wi-Fi 配对。

此前已通过 USB 和 Wi-Fi 向 iPad 发送位置，也验证过在助手内发起 USB 连接。0.7.0 的向导仍需在全新环境中分别验证两种传输方式的完整流程。iPhone 接收模拟位置的场景也仍待实机验证。[验证记录](../../CHANGELOG.zh-CN.md)

## 启动、查看状态和断开

在首页点击**连接**。助手优先使用已识别的 USB 目标，否则通过 Wi-Fi 查找已配对的目标。也可在设置内指定 USB 或 Wi-Fi。使用 Android 手机热点时，先让目标设备加入热点。

如果 Android 阻止终端会话，请点击 Termux 通知查看终端。“Termux 启动设置”中的**检查启动接口**会请求状态，**仅打开 Termux**只打开终端。请以经认证的桥接状态确认连接是否建立，启动请求发出或命令执行完成时，连接仍可能尚未建立。

点击**断开连接**可停止桥接。请独立确认目标设备已恢复正常位置，尤其是在连接中断后。
