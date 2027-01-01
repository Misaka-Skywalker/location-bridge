# Change log

[简体中文](CHANGELOG.zh-CN.md) · [Home](README.md)

## 1.1.5 (build 45)

- Fixed-mount INS compares up to three seconds of ground-track change with gyro readings over the same interval to recover more of the turn entry. Turn-rate and lateral-force limits remain unchanged.
- When linear acceleration arrives faster than raw force, the helper can reuse a confirmed correction within the original 40 ms limit to reduce missed braking. A sudden attitude change or conflicting force cancels reuse.
- Callbacks without horizontal accuracy no longer withdraw valid fixes. Late malformed readings cannot clear newer motion data. Each retained fix still expires based on its original measurement time.
- Disconnect before upgrading. After installing the APK, update the Termux components in the final **Settings → Setup** step before reconnecting.

## 1.1.4-test.3 (build 44)

- Keep confirmed shallow turns through brief vibration with a fixed mount. A weak yaw signal can continue an existing turn but cannot start or reverse one.
- Recover part of a missed turn from recent changes in ground track without GNSS support. Phone handling, lateral force and relative heading checks still apply.

## 1.1.4-test.2 (build 43)

- Smooth the ground velocity vector during pushback and slow taxi. Pro POS shows **FILT GS** and **FILT TRK**, while GNSS retains the raw observations.
- Compare recent GNSS travel with time-matched inertial readings. Carry established takeoff acceleration, gradual braking and taxi turns briefly through a loss of fixes. Isolate phone handling and resume integration once the phone settles.
- Blend relative heading into confirmed fixed-mount turns when both halves of the observation agree with the gyro. Recover missed bank entry during confirmation. Validate isolated GPS returns against the previous measured track after long outages. On supported phones, consistent NMEA observations can correct INS velocity.
- Press **CLR** to dismiss a white **LINK** message on the Pro scratchpad. An expired send can clear the old point and reuse a healthy connection during INS handover.
- Disconnect before upgrading. After installing the APK, update the Termux components in the final **Settings → Setup** step before reconnecting.

## 1.1.3

- Build 41 improves tracking through long GNSS outages. After a large phone rotation, the helper rechecks shallow turns. At lower sample rates, strong sustained turns can survive a single missing gyro pairing.
- **INS EPU** now accounts for alignment accuracy, motion and sensor quality at each sample. During initial rest it distinguishes vibration from persistent weak acceleration. Source selection and GPS recovery retain their previous checks.
- On the Pro scratchpad, press **CLR** to dismiss an amber message and reveal your previous entry. When editing text, tap **CLR** to delete one character or hold it to clear the line.

- Build 40 checks for initial rest after manual alignment even if the phone omits heading accuracy. It replays a short acceleration buffer on departure and never rearms at constant speed. A direction check limits erroneous turn assistance during long outages.
- Re-alignment and manual exclusions withdraw in-flight positions even with immediate replacements. Routine updates are coalesced while stop, cleanup and error changes still persist immediately.
- Without GNSS, use **INS → ALIGN ON REF** or **Settings → ALIGN ON REF** to confirm a reference or enter WGS84 decimal degrees. Align while stationary. The initial ground speed is assumed to be zero. Offline magnetic variation uses WMM2025.
- **Settings → Location source → Fixed-mount assistance** is enabled by default. It improves response to acceleration, braking and turns. Turn it off for handheld use because phone rotation can mimic a turn.
- Improves handover from intermittent weak GPS and the transition back to GNSS. Pending stationary jumps cannot change alignment. Repeated remote standby fixes must pass the GNSS travel bound. Large errors can still accumulate during prolonged outages.
- Handles in-flight withdrawals, reports unconfirmed cleanup for individual receivers and distinguishes cancellation from USB role failures.

Disconnect before upgrading. After installing the APK, update Termux components in the final **Settings → Setup** step before reconnecting.

## 1.1.2-test.6 (local test build)

- At high speed, INS can take over two to three seconds after weak GPS updates stop if the tracks and velocities agree. On GPS recovery, the helper compares positions at the same sample time and can remove a limited offset over three seconds. Large corrections remain possible after long outages. [Conditions and limitations](docs/public/adaptive-core.md)
- Large jumps at rest require confirmation before INS alignment. Repeated distant network or fused fixes cannot override the remaining GNSS travel bound.
- A withdrawal during transmission triggers cleanup without a successful send receipt. The dashboard reports unconfirmed cleanup for a stopped receiver while others continue sending. Cancelling a USB role check no longer reports a role failure.
- Disconnect before upgrading. After installing the APK, update the Termux components in the final step of **Settings → Setup** before reconnecting.

## 1.1.2-test.5 (unreleased)

- Automatic selection favors GNSS, then usable INS. Android fused and network locations serve as fallbacks when both are unavailable. The helper excludes conflicting aids from publication and calibration and requires repeated GNSS observations to confirm large corrections to an active INS track.
- **Settings → Location source** saves a preferred source and individual exclusions. The preferred source still has to pass freshness, quality and track checks. The Pro SYS page identifies excluded sources and track conflicts.
- Reduces drift during brief speed outages at rest and adjusts smoothing at taxi speeds. Coordinated turn estimates use sustained rotation and recent GNSS track observations. [Conditions and limitations](docs/public/adaptive-core.md)
- Disconnect before upgrading. After updating the APK, update the Termux components in the final setup wizard step for manual INS priority and the revised BLE fallback order.

## 1.1.2-test.4 (unreleased)

- Holds the published GPS position during a confirmed stop and smooths low-speed travel across brief gaps when GPS velocity supports it. Waiting for conflicting fixes to settle after reacquisition can briefly pause position updates.
- Adds INS assistance for supported ground turns and short-term acceleration recovery from the raw accelerometer and gyroscope.
- Allows an already aligned INS to recover from consistent weak GNSS fixes or a confirmed stop. Test logs identify the alignment method and show when raw acceleration assisted the estimate. [Conditions and diagnostics](docs/public/adaptive-core.md)
- Disconnect checks that the bridge session is still the one selected. After updating the APK, update the Termux components in the final step of the setup wizard before reconnecting. The updated bridge supports `stop --expected-run`.

## 1.1.2-test.3 (unreleased)

- At high speed, the helper can switch to INS after two seconds without a GPS update when the last GPS fix also initialized a fresh, consistent prediction. New measurements still take priority.
- Recent, accurate GPS tracks can suppress conflicting turn assistance. Once the track evidence expires, inertial turn detection continues independently.
- [Test logs](docs/public/adaptive-core.md) now separate provider callbacks, rejected fixes, snapshot requests and bridge status. The low-speed filters remain unchanged.

## 1.1.2-test.2 (unreleased)

- Further dampens drift at rest under weak GPS reception. At low speeds, the helper uses recent GPS velocity and multiple fixes to smooth the return from INS.
- Speeds up corrections when GPS quality improves sharply. A persistent conflict with an old INS estimate can still cause a position jump. See [conditions and limits](docs/public/adaptive-core.md).

## 1.1.2-test (pre-release)

- The Android helper limits drift at rest and sudden jumps at low speed. If an older INS track conflicts with recent GPS motion, position output can pause until a usable fix or new alignment arrives.
- At higher speeds, the experimental INS can use sustained rotation to estimate a coordinated turn. Consistent GNSS velocity can also update the INS when position accuracy is too poor for realignment.
- Test logs now show the last published position, rejected INS handovers, turn assistance and GNSS velocity updates. See the [experimental limits and diagnostics](docs/public/adaptive-core.md).

## 1.1.1

- On the Pro keypad, **RETURN** replaces **MODE** and goes back to the last page viewed. **STD** still switches directly to Standard. The arrow keys keep their fixed page order.

## 1.1.0

- Standard mode puts setup, permission requests or the location switch on the home screen. Connect and Disconnect remain separate actions.
- Pro mode adds six pairs of line keys, a keypad and seven pages for position, altitude and speed, INS, system, receiver, bridge and raw data. Tap a reading for its full value and units.
- Switching modes keeps services running and changes the launcher icon. Standard uses a location pin and Pro retains the 1.0 navigation display.
- Updated all six languages, including Pro field descriptions, tooltips and accessibility labels.

## 1.0.0

- After GNSS initialization, the INS can use consistent Android fused or network fixes to correct horizontal drift gradually. Position updates preserve the GNSS timestamp, velocity and accumulated model uncertainty. The INS page shows the source and age of the latest position aid.
- At high speed, the helper checks repeated GPS delivery delays against ground speed and the fused position before changing sources. Staggered sampling alone does not trigger a switch.
- Track smoothing can now bridge a gap of up to 250 ms between the latest GNSS velocity and a newer fused fix. The helper checks at least six seconds of raw positions for agreement and retains the original timestamp and accuracy.
- After at least five seconds of confirmed rest with reliable sensors, the helper can estimate horizontal acceleration bias. The correction lasts up to 30 seconds and clears sooner if the phone changes orientation or sensor readings stop. Drift can still accumulate during a GNSS outage.

## 0.8.6

- A disconnect detected while sending a clear command or shortly afterwards leaves cleanup pending and blocks a direct switch to a link test. The device does not acknowledge this command. Check normal location on the receiver.
- Disconnecting one or all receivers now checks the session selected in the picker. Send status, source and sample age track the last completed send.
- GPS fixes delayed by more than 1.5 seconds preserve a valid INS solution. A continuously eligible Bluetooth fix can resume with its original sample time after a brief switch to a phone measurement.
- The bridge listener closes after 15 seconds without authenticated polling. Manually started positioning and independent test logs can continue. Termux removes temporary fixes at shutdown and checks for leftovers from interrupted sessions on the next start.
- After reinstalling Termux, choose **Pair with Termux again** in Setup and verify the fingerprints. Saved test logs are preserved. After upgrading the helper, update the bridge components in the last setup step.

## 0.8.5

- Revised wording across all six app languages for permissions, device selection, Wi-Fi pairing, link tests and connection status. The Wi-Fi pairing repair prompt now shows the selected device on a separate line in every language.
- Updated Termux setup instructions and bridge messages, including the explanation shown when USB falls back to Wi-Fi. To update these messages on an existing installation, refresh the components in the final step of **Settings → Setup**.

## 0.8.4

- Each receiver now has its own worker lock and cleanup record. If the supervisor exits unexpectedly, a replacement worker waits for the old worker to release the receiver. A pending cleanup stays visible when another device connects.
- Automatic USB selection recognizes iPhones and can switch to the selected receiver over Wi-Fi if Android USB authorization fails. During installation or pairing, bridge commands report that the environment is busy.
- A receiver that has forgotten its Wi-Fi pairing can be paired again. The helper asks for confirmation and keeps the existing record until the new pairing succeeds.
- Speed-only BLE notifications preserve the last valid position. When Android switches back to a fresh GPS or fused fix, forwarding resumes with its original sample time.
- Online runtime preparation now saves the verified wheels for offline rebuilds.

## 0.8.3

- Link test now shows the receivers, route and start button together. When a bridge is already active, **Disconnect and test** waits for the confirmed session to clear and close before starting the test.
- Moved **Pair new device** to Settings beside **Paired devices**. USB and Wi-Fi pairing buttons now match the dark instrument panel.

## 0.8.2

- The pairing screen shows how long the current request can wait and lets you stop waiting for a pairing result. If the foreground Termux callback is lost, the helper can read the finished request’s exit code.
- Confirmed that a second physical receiver, an iPhone, can pair over Wi-Fi while the original iPad stays in the device list.

## 0.8.1

- Added **Pair new device** to the home screen. Choose USB or Wi-Fi directly. The paired-device list opens the same screen.
- USB pairing can now ask Android to take the host role when the cable is connected and the device is missing from the USB list. An active USB debugging connection takes priority.
- Fixed Wi-Fi pairing with a second iPad or iPhone. Entering the six-digit code on the new device identifies the receiver. Existing pairing records and the default target are preserved.

## 0.8.0

- Added an on-demand Point Nemo circle to test a USB or Wi-Fi link. The home screen reports how many selected receivers completed the test.
- Choose a paired iPad or iPhone when connecting, or send the same position to up to eight Wi-Fi targets. Disconnect one device or all of them. The home screen shows the number connected out of the number selected.

## 0.7.0

- The setup wizard guides first-time users through Termux permissions, bridge component installation, and USB or Wi-Fi pairing. Existing target configuration and pairing records can be reused. See the [setup guide](docs/public/app-launch.md).
- The bridge accepts an iPad or iPhone as the Apple location simulation target. An iPhone target and fresh setup over USB or Wi-Fi still need end-to-end device testing.
- Added Japanese, Korean, Russian and Spanish alongside English and Simplified Chinese. The app saves the language preference and applies it while the service runs.
- Aligned corroborated fused velocity updates with the IMU timeline. The INS waits for the sensor data to reach the measurement time and carries forward the velocity change since that measurement. An expired measurement or one from a withdrawn provider is discarded.

## 0.6.4

- Compared INS and measured displacement over the same intervals. Repeated, corroborated discrepancies can flag INS ground speed as unreliable, and precise fused velocity can aid subsequent propagation. [Ground-speed checks](docs/public/adaptive-core.md#checking-ground-speed-during-gnss-outages)

## 0.6.3

- Added local flight test logs and nautical-mile readouts for INS position differences. [Recording and interpreting a test](docs/public/adaptive-core.md#flight-test-logs)

## 0.6.2

- Smoothed ground position with verified GNSS velocity and track while preserving the measurement timestamp. Averaged nearby acceleration samples and briefly coasted during detected phone disturbances. [Adaptive positioning core](docs/public/adaptive-core.md)

## 0.6.1

- Reduced switching between similarly accurate GPS and fused fixes and reduced stationary position jitter. Used recent gyroscope samples to align attitude with acceleration timestamps. [Adaptive positioning core](docs/public/adaptive-core.md)

## 0.6.0

- The **CONNECT** action began selecting USB or Wi-Fi at startup. A paired iPad could join the Android phone’s hotspot for a Wi-Fi connection.
- Simplified the INS page to one state indicator and four fixed reading rows.

## 0.5.3

- Grouped INS position and calibration in five fixed rows. Showed WGS84 ellipsoid altitude in metres and feet, and made the pairing key fingerprint available under **SETUP → TERMUX PAIRING**.

## 0.5.2

- Kept instrument tabs visible while scrolling and across orientation changes.
- Retained two seconds of motion history at input rates up to 200 Hz to replay a delayed GNSS fix.
- Gave newer bridge reports precedence over older launch commands, including after the report expires.

## 0.5.1

- Refined English instrument labels, POS and INS monitor pages, and action keys. `INS EPU` shows the INS model’s position uncertainty in metres or nautical miles. `LAST POS Δ` shows the time-aligned pre-correction INS position minus the GNSS position. [Display terminology](docs/public/display-terms.md)

## 0.5.0

- Displayed ground speed in km/h and kts. Added continuous GNSS-initialized INS fallback and readouts for the INS position and last correction. [Source priority and validity requirements](docs/public/adaptive-core.md)

## 0.4.2

- Introduced a text-free vector launcher icon inspired by a standby navigation display, with a monochrome layer for themed icons.

## 0.4.1

- Added helper-to-Termux launch controls. On 2026-11-13, testing on an OPPO K12s with Android 16 and Termux 0.118.3 confirmed the launcher status request, command completion callback and authenticated status return.
- An app-initiated USB connection also delivered location to an iPad with its Wi-Fi disabled. The test used the in-app connect button, without a terminal command or desktop widget. Disconnect and other Android models were outside the scope of that test.

## 0.4.0

- Introduced the experimental adaptive positioning core. Device checks confirmed native location, GNSS diagnostics and authenticated Termux snapshots. Continuous end-to-end operation while moving remained unverified. [Adaptive positioning core](docs/public/adaptive-core.md)

## Earlier USB validation

- A helper 0.3.1 test switched the phone’s data role from USB device to host while preserving sink power. After the conflicting MTP host component was disabled, a 30-second simulated track completed on an iPad with its Wi-Fi off. The worker stopped without a last error or pending clearance. The result applies to that tested configuration. [USB host role and troubleshooting](docs/public/development.md#optional-usb-host-role-correction)
