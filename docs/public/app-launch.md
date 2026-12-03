# Set up and connect from the Android app

[简体中文](app-launch.zh-CN.md) · [Home](../../README.md)

## Set up Termux

1. Open the setup wizard from the home screen or Settings. Turn on Android location and grant the app precise location access.
2. Install Termux and Termux:API from the same source. Their signatures must match. Tap **Open Termux** or open it from the Android launcher, wait for its first launch to finish, then return to the wizard.
3. Tap **Allow Termux commands** and grant the permission in the Android prompt if you trust the helper. Tap **Copy command**, open Termux, then paste and run the command to set `allow-external-apps=true`.
4. Tap **Install components** to prepare the bridge scripts and ARM64 runtime. If the helper asks to pair with Termux, compare the fingerprints shown in both apps before confirming. Existing helper pairing and target configuration can be reused.

First-time setup downloads packages from the Termux repository, Docker Hub and PyPI. Keep the Android phone online until installation finishes. On an existing installation, open **Repair / update environment** to refresh the scripts and dependencies. If you lose the installer session, return to the wizard and use the recovery action. An installation already running in Termux must finish before another can start.

The Android permission allows the helper to run commands and access the Termux environment and files. The helper runs fixed setup and bridge scripts. The Termux setting also permits other apps that already hold the `RUN_COMMAND` permission to make requests. To revoke access, remove the helper’s Termux command permission in Android settings, set `allow-external-apps=false` in `~/.termux/termux.properties`, then run `termux-reload-settings` in Termux.

## Pair the target

On the iPad or iPhone, open **Settings → Privacy & Security → Developer Mode**. Turn it on, restart and confirm after unlocking. If the switch is missing, connect the target to a Mac and begin pairing in Xcode, then check Settings again. You can find the target’s UDID in Finder or iTunes device information. [Apple’s Developer Mode guide](https://developer.apple.com/documentation/xcode/enabling-developer-mode-on-a-device)

- **USB.** Connect the Android phone and target with a data cable. In the wizard, tap **USB pairing**. Allow USB access on Android, unlock the target, tap **Trust** when prompted, and enter the target’s passcode if requested. If there is a single eligible USB target, the wizard can identify it with the UDID field empty. An empty field can also reuse the saved target.
- **Wi-Fi.** First-time Wi-Fi pairing in the wizard uses `pymobiledevice3` 11.52.1’s `remote pair-host`, which requires iOS/iPadOS 27 or later. Join both devices to the same network and enter the target UDID unless it is already saved. Tap **Wi-Fi pairing**, open **Settings → Developer → Paired Macs** on the target, and choose the advertised host under **Other Devices**. Enter the six-digit code shown in Termux on the target. Use USB on older systems or keep an existing working Wi-Fi pairing.

Previous releases delivered locations to an iPad over USB and Wi-Fi, including an app-initiated USB connection. The 0.7.0 wizard still needs a fresh-device end-to-end test for each transport. An iPhone receiving simulated location also still needs device testing. [Validation history](../../CHANGELOG.md)

## Start, check and disconnect

Tap **Connect** on the home screen. It prefers a recognized USB target and otherwise looks for a paired target over Wi-Fi. Settings also offers explicit USB and Wi-Fi starts. When using the Android phone’s hotspot, join it from the target before connecting.

If Android blocks the terminal session, tap the Termux notification and check the terminal. Under **Termux Setup**, **Check Launcher** requests status and **Open Termux** opens the terminal without starting the bridge. Use the authenticated bridge status to confirm connection, since a launcher request or command completion can occur before a connection is established.

Tap **Disconnect** to stop. Verify independently that the target has returned to normal location, particularly after an interrupted connection.
