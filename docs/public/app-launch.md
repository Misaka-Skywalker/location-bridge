# Set up and connect from the Android app

[简体中文](app-launch.zh-CN.md) · [Home](../../README.md)

## Set up Termux

1. Open the setup wizard from the home screen or Settings. Turn on Android location and grant the app precise location access.
2. Install Termux and Termux:API from the same source. Their signatures must match. Tap **Open Termux** or open it from the Android launcher, wait for its first launch to finish, then return to the wizard.
3. Tap **Allow Termux commands** and grant the permission in the Android prompt if you trust the helper. Tap **Copy command**, open Termux, then paste and run the command to set `allow-external-apps=true`.
4. Tap **Install components** to prepare the bridge scripts and ARM64 runtime. If the helper asks to pair with Termux, compare the fingerprints shown in both apps before confirming. Existing helper pairing and target configuration can be reused.

First-time setup downloads packages from the Termux repository, Docker Hub and PyPI. Keep the Android phone online until installation finishes. On an existing installation, open **Repair / update environment** to refresh the scripts and dependencies. If you lose the installer session, return to the wizard and use the recovery action. An installation already running in Termux must finish before another can start.

The Android permission allows the helper to run commands and access the Termux environment and files. The helper runs fixed setup and bridge scripts. The Termux setting also permits other apps that already hold the `RUN_COMMAND` permission to make requests. To revoke access, remove the helper’s Termux command permission in Android settings, set `allow-external-apps=false` in `~/.termux/termux.properties`, then run `termux-reload-settings` in Termux.

### Recover pairing after reinstalling Termux

If Termux lost its pairing file and the helper still has the old key, restore the permissions and external app setting above. Disconnect the bridge, save any active test log and open **Settings → Termux pairing → Pair with Termux again**.

1. On the final setup screen, tap **Pair with Termux again** and confirm. Once setup finishes, switch back to Termux, note the new fingerprint and press Enter.
2. Return to the helper and tap **Check pairing fingerprints**. Review the saved and proposed fingerprints. Choose **Fingerprints match, replace key** only if the proposed fingerprint matches the one you saw in Termux.
3. Cancel if the values differ or you did not initiate the request. Cancellation keeps the old key. Replacing the key stops local positioning and preserves saved test logs. If reinstalling Termux removed the receiver records, pair those devices again.

## Pair the target

On the iPad or iPhone, open **Settings → Privacy & Security → Developer Mode**. Turn it on, restart and confirm after unlocking. If the switch is missing, connect the target to a Mac and begin pairing in Xcode, then check Settings again. You can find the target’s UDID in Finder or iTunes device information. [Apple’s Developer Mode guide](https://developer.apple.com/documentation/xcode/enabling-developer-mode-on-a-device)

Open **Settings → Pair new device** in the Android helper. Each attempt pairs one receiver.

- **USB.** Connect the two devices with a data cable, then tap **USB pairing**. Android must control the USB connection. If the phone only charges, select the phone as the USB host or enable OTG in its settings. Allow USB access on Android. Unlock the iPad or iPhone and tap **Trust** when prompted.
- **Wi-Fi.** Join both devices to the same Wi-Fi network, then tap **Wi-Fi pairing**. On the iPad or iPhone, open **Settings → Privacy & Security → Developer Mode** and look under **Other Devices**. On versions with a separate list, open **Settings → Developer → Paired Macs**. Select **Location Bridge** while the Android phone is advertising. Enter the six-digit code shown in Termux on that device. First-time Wi-Fi pairing requires iOS/iPadOS 27 or later. For older versions, use USB or an existing Wi-Fi pairing.

Return to the helper for the result. If the terminal has exited but the screen is still waiting, leave the pairing page open briefly to read the saved result, or tap **Stop waiting** and retry. Open **Settings → Paired devices** to check the list. Pairing another receiver keeps the existing records and the default device.

If an iPhone or iPad has forgotten Location Bridge, disconnect any active bridge session. In the Android helper, open **Settings → Paired devices → Repair Wi-Fi pairing**, select the affected device, and confirm. Follow the Wi-Fi steps above and enter the new code on that device. Repair requires iOS/iPadOS 27 or later. The helper replaces the selected device’s saved Wi-Fi record after a successful PIN pairing and identity check. If pairing fails, the saved record is kept. USB pairing, other devices, and the default device are preserved.

## Choose receiving devices

After upgrading, open the final step of **Setup** and install or update the components. Pair devices individually, then tap **Connect**. One eligible device connects directly. With several eligible devices, the picker shows names, identifier suffixes and available transports. The list comes from local pairing records, so offline devices can also appear. Open **Settings → Paired devices** to view the list at any time, or choose **Add device** to pair another target.

USB connects one device at a time. To send to several devices, join them to the same Wi-Fi network or Android hotspot, pair each over Wi-Fi, and select up to eight. Each receives the same position. **1/2** on the home screen means one of two selected devices is connected. **Disconnect** lets you stop one device or the whole group. To start with a different group, disconnect all and select again.

Disconnect requests check the session shown in the picker. If it has changed, reopen the list and select again. If the directory is unavailable, you can explicitly choose **Disconnect all** to stop the current session. If older scripts reject `--expected-run`, run `~/location-bridge/bridge-launch.sh stop` in Termux to stop all current connections before updating the components.

## Link test

Choose **Settings → Link test**, select the receivers, open their maps with location tracking enabled, then tap **Start test**. With an active bridge, **Disconnect and test** ends the current connections first. When the session changes or cleanup is still pending, the test stops before sending the route. Reconnect from the home screen after testing. The synthetic route starts north of Point Nemo and travels clockwise around a **1 nautical mile (1.852 km)** radius. It returns to the start in 60 seconds, holds for five seconds and requests that simulated location be cleared. **Disconnect** ends the test early. A map can show the moving marker. A receiver that records tracks can retain the circle. [NOAA coordinates for Point Nemo](https://oceanservice.noaa.gov/facts/nemo.html)

The home screen shows how many selected receivers passed. A pass means every test position was sent successfully to that target and the bridge detected no disconnect while sending the clear command or in the following 0.5 seconds. The receiver sends no acknowledgment for that command. Check the track and verify normal location on the receiver.

## Start, check and disconnect

Tap **Connect** on the home screen. It prefers a recognized USB target and otherwise looks for a paired target over Wi-Fi. Settings also offers explicit USB and Wi-Fi starts. When using the Android phone’s hotspot, join it from the target before connecting.

If Android blocks the terminal session, tap the Termux notification and check the terminal. Under **Termux Setup**, **Check Launcher** requests status and **Open Termux** opens the terminal without starting the bridge. Use the authenticated bridge status to confirm connection, since a launcher request or command completion can occur before a connection is established.

Tap **Disconnect** to stop. Verify independently that the target has returned to normal location, particularly after an interrupted connection.
