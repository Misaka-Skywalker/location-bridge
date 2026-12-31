# Location Bridge

[简体中文](README.zh-CN.md) · [Releases](https://github.com/Misaka-Skywalker/location-bridge/releases) · [Change log](CHANGELOG.md)

<img src="docs/assets/icon.svg" width="96" height="96" alt="Location Bridge app icon">

Location Bridge sends an Android phone’s location to an iPad or iPhone through Apple’s developer location simulation service. The Android app collects and displays location and motion data. A Termux worker uses `pymobiledevice3` to send the selected position over USB or Wi-Fi.

After disconnecting, check that the target has returned to its normal location, especially if the connection dropped during cleanup.

## Install and connect

The source tree is at **1.1.4-test.2 (build 43)** with changes to pushback, taxi turns, takeoff acceleration and connection continuity during INS handover. The download link points to the latest public release. After upgrading the APK, update the Termux components in the final **Settings → Setup** step.

Use an ARM64 phone running Android 12 or later and an iPad or iPhone for testing.

1. [Download the Location Bridge APK](https://github.com/Misaka-Skywalker/location-bridge/releases/latest/download/location-bridge.apk) and install it on Android.
2. Install Termux and Termux:API from the same distribution source so their signatures match. Open Termux manually once and wait for its initial setup. [Termux on F-Droid](https://f-droid.org/en/packages/com.termux/) · [Termux:API on F-Droid](https://f-droid.org/en/packages/com.termux.api/)
3. Open **Setup** from the Location Bridge home screen or Settings. Follow the prompts to grant Android permissions, enable external app calls in Termux, and install the bridge scripts and ARM64 runtime. Open **Settings → Pair new device**, then choose USB or Wi-Fi. First-time Wi-Fi pairing requires iOS/iPadOS 27 or later. Enter the six-digit code from Termux on the device you want to add.
4. Tap **Connect** after setup. The app prefers USB when it finds a cabled target and otherwise tries Wi-Fi. For Wi-Fi, connect both devices to the same network or join the Android phone’s hotspot from the target.

To send to several paired devices, select them together over Wi-Fi. You can disconnect devices individually.

Disconnect before upgrading the helper and reconnect after updating the Termux components. See [setup and troubleshooting](docs/public/app-launch.md) for pairing recovery after reinstalling Termux.

## Switch dashboards

The app starts in **Standard** mode. Tap **Pro** at the top right to open the instrument panel. Press **STD** to return. You can also use **Settings → Display mode**. The app remembers your choice, and switching dashboards leaves location, logging and bridge sessions running. On the Pro scratchpad, press **CLR** to dismiss an amber message or a white **LINK** summary and reveal your previous entry. When editing text, tap **CLR** to delete one character or hold it to clear the line. [Instrument controls and terminology](docs/public/display-terms.md)

## Align without GNSS

Start location tracking and enable INS. Keep the phone still for three seconds. Open **INS → ALIGN ON REF** or **Settings → ALIGN ON REF**. Check the suggested reference position or enter WGS84 decimal degrees, then press **ALIGN ON REF**. This sets ground speed to zero once. Motion measurements then drive the estimate. Aligning while moving introduces an initial speed error. **Settings → Location source → Fixed-mount assistance** is on by default. Turn it off when holding the phone. [Operating conditions and drift](docs/public/adaptive-core.md)

## Location and display

The bridge sends latitude and longitude to the target. Altitude, accuracy and motion readings remain available in the helper as display data or metadata. When the phone has no usable fix, an eligible Bluetooth receiver can provide a location.

**INS EPU** shows the estimated uncertainty of the current position. When GNSS returns, **LAST POS Δ** shows the position difference before correction. In **Settings → Location source**, you can prefer GNSS or reject NETWORK and tap **OK** to save. [Source selection and inertial fallback](docs/public/adaptive-core.md)

Choose English, Simplified Chinese, Japanese, Korean, Russian or Spanish in **Settings → Language**. The app saves the selection while the service runs.

## Development

[Build, test and operating notes](docs/public/development.md) · [Contributing](CONTRIBUTING.md) · [Third-party notices](THIRD_PARTY_NOTICES.md)

Copyright 2026 Location Bridge contributors. Licensed under the [GNU General Public License v3.0 or later](LICENSE). Dependencies have their own licenses, including `pymobiledevice3` under GPL-3.0-or-later.
