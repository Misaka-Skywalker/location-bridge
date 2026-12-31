# 开发与操作说明

[English](development.md) · [首页](../../README.zh-CN.md)

在 Android 手机上进行常规安装时，请从[应用内配置指南](app-launch.zh-CN.md)开始。本页介绍源码构建和本地运行环境部署。

## 构建与测试

在仓库根目录使用 Python 3 和 JDK 运行 `python3 scripts/run_tests.py`。该命令运行 Python 和独立 Java 测试，无需 Android SDK 或设备。

助手支持 Android API 31 或更高版本。安装 JDK 17 或更新版本、Android SDK API 36 平台及构建工具，然后运行：

```sh
python3 android/helper/build.py --sdk /path/to/android-sdk --build-tools 36.0.0
```

也可设置 `ANDROID_HOME` 或 `ANDROID_SDK_ROOT`，并用 `JAVA_HOME` 选择 JDK。1.1.4-test.3（构建 44）的输出为 `android/apks/location-bridge-source-1.1.4-test.3.apk`。请妥善保存本地签名密钥，后续覆盖更新已装 APK 时，Android 要求签名一致。CI 可通过 `--unsigned` 生成未签名 APK。源码归档不包含 SDK、密钥、APK 或生成的运行环境包。[下载预编译 APK 和安装指南](../../README.zh-CN.md#安装与连接)

升级到 1.1.4-test.3 前，先断开桥接并更新 APK。重新连接前，在官方配置向导最后一步同步更新 Termux 组件。工作进程在发送期间和报告成功前检查测点是否已撤销。多设备连接时，即使其他设备仍在发送，已停止设备的清除结果未确认也会触发提醒。桥接识别手动 INS 优先标记 `manual_ins_priority`，允许在持续 GNSS 校准间隙转发已经推算的惯导测点。助手通过 `stop --expected-run` 传入选择目标时记录的会话 ID，Termux 核对后才会发出停止请求。如果会话已变化，请重新选择目标。

构建 41 的快照保留最近一次手动拒选以及手动对准的单调时间。即使两个轮询之间发生了重新启用，或立即切换到其他位置，工作进程也可以撤销旧序号。普通状态更新最多每 200 毫秒写入一次，未变化的采集状态约每秒写入一次。位置文件、撤销标记、连接状态变化、清除责任和测试点计数独立处理。

手动对准的惯导测点携带 `anchor_source=reference`、`anchor_kind=align_on_ref` 和 `zero_speed_assumed=true`。采集进程和工作进程都核对这三个字段。必须有对准后真实到达的惯性样本，且距今不超过 500 毫秒。正常 GNSS 对准沿用 `anchor_source=gps`。每次正式更新要同步安装 APK 与内置脚本。

## 准备本地部署的运行环境

在安装 Python 和 pip 的 Mac 上运行以下命令，准备固定版本的 Linux ARM64 客户环境镜像和带哈希锁定的 Python wheel：

```sh
python3 scripts/prepare_runtime.py
```

该步骤需要联网，在 `android/repo/` 下生成 OCI 归档、wheel 包和校验清单。首次在线准备成功后，可以使用 `--offline` 从已保存的镜像层和经过校验的 wheel 重新打包。这些生成文件不随源码发布。校验清单用于检查传输完整性，请通过可信本地通道传输清单和文件。

手动部署脚本需要在 Termux 中安装 Python、curl、`proot-distro`、`sha256sum` 和 tar，并将本地文件服务转发到 `127.0.0.1:18765`，用于提供文件和接收报告。`android/repo/install-runtime.sh` 校验清单并安装客户环境，`install-service.sh` 部署工作进程，`configure-source.sh` 启动本地助手配对。使用此流程时，请安排本地服务和文件传输，在替换服务前保留目标配置，再完成目标设备的 USB 或 Wi-Fi 配对。[目标设备配对步骤](app-launch.zh-CN.md#配对目标设备)

### 安装服务前配置目标设备

对于目标设备标识保存在旧版 `bridge_service.py` 中的安装，请将 `migrate-target.py` 传到 Termux，并在 `install-service.sh` 替换旧服务**之前**运行。脚本以私有权限创建 `~/location-bridge/bridge-config.json`，不会覆盖已有配置。如果提示未找到旧目标，请按下述方式手动配置。

使用手动部署全新安装时，请在启动服务前私密创建 `~/location-bridge/bridge-config.json`。在 Termux 中运行以下命令，并按提示输入目标 iPad 或 iPhone 的 UDID。

```sh
mkdir -p ~/location-bridge
umask 077
python -c 'import json, pathlib; p = pathlib.Path.home() / "location-bridge" / "bridge-config.json"; p.write_text(json.dumps({"udid": input("Target device UDID: ").strip()}) + "\n"); p.chmod(0o600)'
```

请将此文件保存在本地私有目录中。然后运行 `install-service.sh`，使用 `configure-source.sh` 配对助手，再完成 Apple 设备的信任和配对步骤。

### 可选：USB 主机角色自动纠正

USB-C 连接时，Android 可能被协商为从设备。USB 启动流程在设备列表为空时，会通过已配对的助手检查真实端口角色，并在支持的端口上尝试切换为主机。它先保留供电方向，必要时才尝试端口支持的另一供电方向；确认真实主机状态后，还必须等待 USB 设备枚举，才继续连接。普通 USB 访问弹窗仍需允许。

此功能使用受厂商实现影响的系统 USB 诊断接口，需用户同意后由可信电脑通过 ADB 一次性授予助手 `DUMP` 权限：

```sh
adb shell pm grant org.locationbridge.source android.permission.DUMP
```

`DUMP` 允许读取广泛的系统诊断信息，并非仅限于 USB。助手仅执行固定的 USB 查询和角色切换命令，不保存或传出完整诊断内容；权限只授予助手，不授予 Termux。卸载助手或执行以下命令可以撤销：

```sh
adb shell pm revoke org.locationbridge.source android.permission.DUMP
```

部分设备限制 ADB 授权，可能需要修改开发者选项。该选项影响系统级监控，请在用户同意后更改。

不授予权限时，已经处于主机模式的 USB 连接仍可使用；否则请在系统 USB 设置中将控制权切换为“本机”，并按机型要求开启 OTG。不要在连接电脑时运行角色纠正测试，因为切换可能中断 USB 调试。底层接口依据 [AOSP UsbService](https://android.googlesource.com/platform/frameworks/base/+/HEAD/services/usb/java/com/android/server/usb/UsbService.java)。

手机的 USB 文件／照片传输可能占用同一接口。如果启动时提示设备忙，请退出相关传输会话后重试。

若已确认系统 MTP 主机组件反复重新启动并占用接口，专用设备的用户可以选择停用它。停用会影响手机通过 OTG 读取相机、iPad 等设备的文件或照片；这不是普通安装的必需步骤，执行前需用户明确同意。适用于存在该组件的设备：

```sh
adb shell pm disable-user --user 0 com.android.mtp
# 需要恢复 MTP 主机功能时：
adb shell pm enable --user 0 com.android.mtp
```

已验证过的主机角色和接口配置见[早期 USB 验证记录](../../CHANGELOG.zh-CN.md#早期-usb-验证)。

## 数据流

定位助手通过经认证的本机接口向 Termux 提供带采样时间的位置。融合模式默认依次检查 GNSS、INS、系统融合和网络定位。设置中可优先使用一个来源或拒选多个来源。仅在助手运行且没有可用输出时，Termux 才考虑符合条件、带定位时间的蓝牙观测。蓝牙拒选和静止 TXT 检查仍生效。与该测点无法匹配时，蓝牙定位精度保留为未知。

Termux 工作进程经 USB 或 Wi-Fi，向选定的 iPad 或 iPhone 发送经纬度。提供蓝牙位置的外部设备是输入源。配置为位置模拟目标的 iPhone 通过 Apple 开发者服务接收输出。

惯导推算需要有效的 GNSS 校准或用户确认的参考位置，以及连续可用的运动数据。**INS EPU** 显示推算位置的不确定度。选源和校准单独使用 `selection_uncertainty_m`。Pro 暂记栏出现琥珀色提示或白色 **LINK** 信息时，按 **CLR** 收起提示，原有输入会重新显示。编辑文字时短按删除末尾字符，长按清空。[惯导有效条件与诊断](adaptive-core.zh-CN.md)

手机定位或惯导短暂接管期间，助手仍需连续报告同一个合格的蓝牙测点，桥接才能按原采样时间恢复转发。接收器、采样内容或助手会话发生变化，或出现拒选、断连、过期或认证失败时，旧点失去接替资格。延迟超过 1.5 秒的 GPS 点可以参加实测选源，但不会更新磁差参考或中断有效惯导。

助手由桥接启动时，激活后需由已认证的 `snapshot` 请求续期。连续 15 秒没有轮询，助手会关闭桥接监听并停止仅供桥接使用的采集。手动启动的定位不受该超时影响，单独记录的测试日志也会继续。Termux 在所有目标退出后删除共享的临时测点 `fix.json`，下次启动时重试清理遗留文件。设备待清除记录、会话终态及已保存的测试日志保留。

## 测试与反馈

使用启用了开发者模式并完成信任／配对的设备。测试前确认目标设备和传输方式；结束后停止桥接，检查正常位置是否恢复。断线可能中断清除过程。

请勿提交配对记录、签名密钥、凭据、真实坐标、设备标识、截图、私人日志或本地配置。反馈问题时请提供经过脱敏的最小复现步骤、系统／工具版本，并说明位置来自模拟还是真实测量。
