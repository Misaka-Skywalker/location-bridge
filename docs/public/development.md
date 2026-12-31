# Development and operating notes

[简体中文](development.zh-CN.md) · [Home](../../README.md)

For a standard installation on an Android phone, start with the [in-app setup guide](app-launch.md). These notes cover source builds and local runtime staging.

## Build and test

From the repository root, run `python3 scripts/run_tests.py` with Python 3 and a JDK. The runner exercises Python and standalone Java tests without an Android SDK or device.

The helper supports Android API 31 or newer. Install a JDK 17 or newer, Android SDK platform API 36 and build tools, then run:

```sh
python3 android/helper/build.py --sdk /path/to/android-sdk --build-tools 36.0.0
```

Alternatively set `ANDROID_HOME` or `ANDROID_SDK_ROOT`. Use `JAVA_HOME` to select the JDK. Version 1.1.4-test.3 (build 44) produces `android/apks/location-bridge-source-1.1.4-test.3.apk`. Keep the local signing key secure for future upgrades. Android requires the same signing key when updating an installed APK in place. For unsigned CI builds, pass `--unsigned`. The source archive excludes SDKs, keys, APKs and generated runtime bundles. [Prebuilt APK and installation](../../README.md#install-and-connect)

When upgrading to 1.1.4-test.3, disconnect the bridge before updating the APK. In the official setup wizard, update the Termux components in the final step before reconnecting. The worker checks for withdrawn fixes during a send and again before reporting success. In a multi-device session, a stopped receiver with unconfirmed cleanup raises a warning even if other devices remain connected. The bridge recognizes the `manual_ins_priority` flag so it can forward a propagated estimate between successive GNSS alignments. The helper sends `stop --expected-run` with the session ID captured when the target was selected. Termux checks that ID before sending a stop request. If the session changed, select the target again.

Build 41 snapshots retain monotonic timestamps for manual exclusions and re-alignment. A worker can withdraw old sequences even if a source was re-enabled between polls or another fix arrived immediately. Routine worker telemetry is coalesced to 200 ms intervals and unchanged collector diagnostics use a one-second heartbeat. Position files, withdrawals, connection changes, cleanup obligations and test counts are handled separately.

Manual alignment produces INS samples with `anchor_source=reference`, `anchor_kind=align_on_ref` and `zero_speed_assumed=true`. Both the collector and worker check all three fields. Propagation requires a real post-alignment sensor sample at most 500 ms old. GNSS alignment keeps `anchor_source=gps`.

## Prepare a runtime for local staging

On a Mac with Python and pip, prepare the pinned Linux ARM64 guest image and hash-locked Python wheels with:

```sh
python3 scripts/prepare_runtime.py
```

This needs Internet access and produces an OCI archive, wheel bundle and checksum manifest under `android/repo/`. After one successful online preparation, `--offline` rebuilds the bundle from the saved image layers and verified wheels. These generated artifacts are excluded from the source release. The manifest checks transfer integrity; transfer it and the artifacts over a trusted local channel.

The manual staging scripts expect Python, curl, `proot-distro`, `sha256sum` and tar in Termux, plus a local forwarded server at `127.0.0.1:18765` serving the staged files and accepting their report requests. `android/repo/install-runtime.sh` verifies the manifest and sets up the guest runtime. `install-service.sh` stages the worker, and `configure-source.sh` starts local helper pairing. For this route, set up the local server and file transfer, preserve the target configuration before replacing the service, then complete USB or Wi-Fi target pairing. [Target pairing steps](app-launch.md#pair-the-target)

### Target configuration before service installation

On an existing installation with a target embedded in the old `bridge_service.py`, transfer `migrate-target.py` to Termux and run it **before** `install-service.sh` replaces the old service. It creates `~/location-bridge/bridge-config.json` with private permissions and does not overwrite an existing configuration. If migration reports no legacy target, configure it manually as below.

For a new installation using manual staging, create `~/location-bridge/bridge-config.json` privately before starting the service. Run the following in Termux and enter the target iPad or iPhone UDID when prompted.

```sh
mkdir -p ~/location-bridge
umask 077
python -c 'import json, pathlib; p = pathlib.Path.home() / "location-bridge" / "bridge-config.json"; p.write_text(json.dumps({"udid": input("Target device UDID: ").strip()}) + "\n"); p.chmod(0o600)'
```

Keep this file private and out of version control. Then run `install-service.sh`, pair the helper with `configure-source.sh`, and complete the Apple device’s trust and pairing steps.

### Optional USB host role correction

USB-C negotiation can leave Android in the device role. When USB startup finds an empty device list, it asks the paired helper to inspect the real port and request the host role where supported. The helper preserves the power direction first, trying the other supported direction only if necessary. Startup requires both a confirmed host role and subsequent USB device enumeration before connecting. The normal USB access prompt still requires permission.

This feature uses a vendor-dependent system USB diagnostic interface. It needs a one-time ADB grant from a trusted computer after the user consents:

```sh
adb shell pm grant org.locationbridge.source android.permission.DUMP
```

`DUMP` permits access to broad system diagnostic information, not just USB. The helper executes fixed USB queries and role changes only, without storing or transmitting the complete dump. The grant applies to the helper, not Termux. Uninstall the helper or revoke it with:

```sh
adb shell pm revoke org.locationbridge.source android.permission.DUMP
```

Some devices restrict ADB grants and may require a developer-option change. That option affects system-wide monitoring; change it only with the user’s consent.

Without this grant, USB connections already in host mode continue to work. Otherwise, select This device as controller in system USB settings and enable OTG if required by the device. Do not run role-correction tests while attached to a computer: switching roles may interrupt USB debugging. The interface comes from [AOSP UsbService](https://android.googlesource.com/platform/frameworks/base/+/HEAD/services/usb/java/com/android/server/usb/UsbService.java).

USB file or photo transfer can occupy the same interface. If startup reports that the device is busy, close the transfer session and retry.

If the system MTP host component has been confirmed to restart and reclaim the interface, users of a dedicated device may choose to disable it. This affects importing files or photos from cameras, iPads and similar devices connected through OTG. It is not a routine installation requirement and requires explicit user consent. On devices with this component:

```sh
adb shell pm disable-user --user 0 com.android.mtp
# Restore MTP host functionality when needed:
adb shell pm enable --user 0 com.android.mtp
```

See the [record of earlier USB validation](../../CHANGELOG.md#earlier-usb-validation) for a tested host-role and interface configuration.

## Data flow

The Android helper supplies timestamped, authenticated position snapshots to Termux. Fusion mode checks GNSS, INS, Android fused and network locations in that order by default. Users can prefer one source and exclude several. Termux considers eligible BLE observations with a valid fix time only when the running helper has no usable output. Manual BLE deselection and the static TXT gate apply to the transmitted source. BLE accuracy stays unknown when it cannot be matched to the fix.

The Termux worker sends latitude and longitude to the selected iPad or iPhone over USB or Wi-Fi. An external device supplying a BLE location is an input to this pipeline. An iPhone configured as a location simulation target receives output through the Apple developer service.

The inertial estimate needs a valid GNSS or user-confirmed reference anchor and continuous usable motion data. **INS EPU** shows estimated position uncertainty. Source selection and alignment use the separate `selection_uncertainty_m` value. On the Pro scratchpad, press **CLR** to dismiss an amber message or a white **LINK** summary and reveal your previous entry. When editing text, tap **CLR** to delete one character or hold it to clear the line. [INS validity and diagnostics](adaptive-core.md)

A Bluetooth observation can resume after a brief switch to a phone measurement or INS only while the helper continuously reports the same eligible fix. The bridge retains its original sample time. A changed receiver, sample or helper session, deselection, disconnection, expiry or failed authentication breaks continuity. A GPS fix delayed by more than 1.5 seconds can still qualify for measured position selection while leaving the magnetic reference and a valid INS solution intact.

After activation, a bridge-started helper requires authenticated `snapshot` requests. After 15 seconds without polling it closes the listener and stops bridge-only collection. Manually started positioning and independent test logs can continue. Termux removes the shared temporary `fix.json` when all targets exit and checks for leftovers on the next start. Pending cleanup records, final session status and saved test logs are retained.

## Testing and reporting

Use a device with Developer Mode and the required trust and pairing configured. Confirm the target and transport before testing. Afterwards, stop the bridge and check that normal location has returned; a disconnect can interrupt cleanup.

Do not commit pairing records, signing keys, credentials, real coordinates, device identifiers, screenshots, private logs, or local configuration. When reporting an issue, provide a minimal redacted reproduction and OS/tool versions, and describe whether a test used simulated or measured positions.
