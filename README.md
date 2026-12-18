# Location Bridge

[简体中文](README.zh-CN.md) · [Releases](https://github.com/Misaka-Skywalker/location-bridge/releases) · [Change log](CHANGELOG.md)

<img src="docs/assets/icon.svg" width="96" height="96" alt="Location Bridge app icon">

Location Bridge sends an Android phone’s location to an iPad or iPhone through Apple’s developer location simulation service. The Android app collects and displays location and motion data. A Termux worker uses `pymobiledevice3` to send the selected position over USB or Wi-Fi.

**For research and testing only. Do not rely on it for safety-critical decisions.** Simulated location can affect other apps on the target. After you disconnect, check that normal location has returned, especially if the connection dropped during cleanup.

## Install and connect

The download below points to the latest stable release. The [1.1.2-test pre-release](https://github.com/Misaka-Skywalker/location-bridge/releases/tag/v1.1.2-test) adds low-speed filtering and experimental coordinated-turn detection. [Read the limits before testing](docs/public/adaptive-core.md).

Use an ARM64 phone running Android 12 or later and an iPad or iPhone for testing.

1. [Download the Location Bridge APK](https://github.com/Misaka-Skywalker/location-bridge/releases/latest/download/location-bridge.apk) and install it on Android.
2. Install Termux and Termux:API from the same distribution source so their signatures match. Open Termux manually once and wait for its initial setup. [Termux on F-Droid](https://f-droid.org/en/packages/com.termux/) · [Termux:API on F-Droid](https://f-droid.org/en/packages/com.termux.api/)
3. Open **Setup** from the Location Bridge home screen or Settings. Follow the prompts to grant Android permissions, enable external app calls in Termux, and install the bridge scripts and ARM64 runtime. Open **Settings → Pair new device**, then choose USB or Wi-Fi. First-time Wi-Fi pairing requires iOS/iPadOS 27 or later. Enter the six-digit code from Termux on the device you want to add.
4. Tap **Connect** after setup. The app prefers USB when it finds a cabled target and otherwise tries Wi-Fi. For Wi-Fi, connect both devices to the same network or join the Android phone’s hotspot from the target.

To send to several paired devices, select them together over Wi-Fi. You can disconnect devices individually.

Disconnect before upgrading the helper. Update the Termux components in the final step of **Settings → Setup** before reconnecting. See [setup and troubleshooting](docs/public/app-launch.md) for pairing recovery after reinstalling Termux.

## Switch dashboards

The app starts in **Standard** mode. Tap **Pro** at the top right to open the instrument panel. Press **STD** to return, or use **Settings → Display mode**. The app remembers your choice and changes its launcher icon. Pro keeps the navigation display icon from 1.0. Switching dashboards leaves location, logging and bridge sessions running. [Instrument controls and terminology](docs/public/display-terms.md)

## Compatibility and limits

- Fixed points and simulated tracks have been observed on an iPad over USB and Wi-Fi. The tested USB path runs without a LAN. An upgrade to 0.8.0 on Android preserved the paired-device directory and displayed the link-test confirmation. On an ARM64 phone running Android 16, the signed 1.0.0 helper was installed over 0.8.5 and the instrument panel opened successfully. Fresh installs, simultaneous delivery to physical devices and an iPhone receiving the simulated location still need end-to-end testing. Continuous real-world movement, long sessions and lock-screen operation remain unverified.
- The simulation service receives **latitude and longitude only**. Altitude, accuracy and motion readings are available in the helper as display data or metadata. The Bluetooth receiver can also supply a location input when the phone has no usable fix. In test build 1.1.2-test.5, open **Settings → Location source** to prefer GNSS in weak reception or reject NETWORK. Tap **OK** to save. [Source selection, inertial fallback and display terms](docs/public/adaptive-core.md) · [Instrument labels](docs/public/display-terms.md)
- Choose from English, Simplified Chinese, Japanese, Korean, Russian and Spanish in **Settings → Language**. The app saves your choice and applies it while the service runs.

## Development

[Build, test and operating notes](docs/public/development.md) · [Contributing](CONTRIBUTING.md) · [Third-party notices](THIRD_PARTY_NOTICES.md)

Copyright 2026 Location Bridge contributors. Licensed under the [GNU General Public License v3.0 or later](LICENSE). Dependencies have their own licenses, including `pymobiledevice3` under GPL-3.0-or-later.
