# Adaptive positioning core

[简体中文](adaptive-core.zh-CN.md) · [Home](../../README.md)

The Android helper’s adaptive positioning core is experimental. Version 1.1.2-test is a pre-release. The iPad still receives only latitude and longitude. Use this build for testing and log analysis only. It is unsuitable for safety-critical navigation. End-to-end validation in motion and long-duration testing remain incomplete.

## Location selection and requests

The helper requests high-accuracy locations from the Android platform GPS, fused and network providers when available. It checks freshness and quality and chooses among candidates. A recent, quality-checked GNSS ground-speed estimate increases the age penalty used when comparing candidates. The helper preserves the reported accuracy. Depending on recent location and speed, GPS and fused requests adapt between 500 ms and 1,000 ms with hysteresis. Network requests remain at 1,000 ms. The system may deliver fixes less often than requested. Availability, provider behavior and system power management affect results. [Android LocationRequest documentation](https://developer.android.com/reference/android/location/LocationRequest.Builder)

## Source changes and stationary drift

The helper normally allows one second of sampling phase difference between GPS and fused fixes of similar quality. The active source keeps publishing during a challenge. Repeated evidence of a better fix or a stalled source can trigger a handover.

At high speed, two successive GPS callbacks can each have over 250 ms more delivery delay than the fused callback. The helper checks the GPS displacement against GNSS ground speed and projects the GPS track to the fused measurement time. It charges GPS for sustained delay only when the positions agree and projection uncertainty is small. On-time callbacks with different sampling phases retain the usual selection rules. The projection is used only for source comparison.

### Low-speed GPS and INS handover in 1.1.2-test

With fresh GPS speed and accuracy estimates at up to 20 m/s, the helper limits how far a noisy fix can move the published position. At rest it dampens drift. In motion it integrates velocity when a reliable course is available. Otherwise it limits displacement using speed alone. Consistent raw fixes allow the estimate to catch up. Smoothing can delay a real correction, and jumps can still occur.

If the last GPS fix expires and no other measurement is available, the helper checks whether an older INS track agrees with the recent low-speed position and speed. A large discrepancy blocks that handover. **Position output can pause** even while the INS continues to estimate a position. Repeated requests cannot override the rejection. A usable measurement or a new GNSS alignment allows another handover. When GPS returns after a short INS interval, a weak first fix can be smoothed if the speeds agree and the separation fits the reported GPS accuracy.

In snapshots, `sample` holds the published position and `native_sample` the selected raw fix. During a rejected handover, `sample` can be `null` even when `inertial.position` is available. Filtering preserves the measurement time and reported `accuracy_m`. The optional `sample.position_filter` identifies rest smoothing (`stationary`), motion smoothing (`velocity_track`), a smoothed return from INS (`ins_recovery`) or lateral smoothing (`cross_track`).

### Other GPS and fused fixes

When the low-speed filter does not apply, two seconds of reliable near-zero GNSS speed can enable stationary smoothing with a five-second time constant. If velocity covers the interval between two fixes from the same GPS or fused provider, the regular track filter smooths the difference between predicted and measured positions. The smaller of 8 m and 1.5 times the reported accuracy limits this filter’s correction. [Android speed and bearing accuracy](https://developer.android.com/reference/android/location/Location)

Above 15 m/s, a fused position can be up to 250 ms newer than the latest GNSS velocity. The helper compares at least six seconds of raw positions with integrated velocity. With consistent motion and little change in velocity, it can use the latest velocity to complete that short interval. Sharp turns, hard braking, gaps and source switches require fresh evidence. Smoothing retains the original fix time and accuracy and never generates a new fix on its own.

When velocity samples do not bracket the interval, three seconds of consistent low-speed travel can still enable the cross-track filter. It preserves distance along the measured course.

## GNSS diagnostics

The helper requests GNSS full tracking by default and provides a setting to turn that request off. A request can be accepted without the system reporting whether full tracking actually occurred. The reported state may remain unknown. Turning this request off does not force other clients or the firmware to stop full tracking. Full tracking can consume more power and its operation depends on the device and OS. [Android full-tracking documentation](https://developer.android.com/reference/android/location/GnssMeasurementRequest.Builder#setFullTracking(boolean))

The diagnostics summarize available satellite status, observed constellations and bands, raw measurement counts, automatic gain control (AGC) and antenna capabilities when the platform exposes them. The receiver page counts distinct constellation/signal types, not independent RF bands or antenna channels. Satellite totals are deduplicated across signal types. These observations are diagnostics. The helper does not compute RTK positions or solve for position from raw observations. Measurement counts alone cannot establish accuracy. [Android GNSS measurements](https://developer.android.com/reference/android/location/GnssMeasurementsEvent) · [Android GNSS capabilities](https://developer.android.com/reference/android/location/GnssCapabilities)

## Motion and pressure

The helper estimates horizontal acceleration bias after at least five seconds of precise GNSS fixes consistent with rest. This requires a stable phone pose, reliable gyroscope and heading data, and the standard rotation vector and linear acceleration sensors. Only a significant, stable bias is subtracted. Acceleration when the vehicle starts moving still contributes to velocity and position.

The correction expires 30 seconds after its last valid estimate. A change in pose, missing sensors or a sampling gap can clear it sooner. The helper stops learning bias during a GNSS outage. Changes in bias and long-term drift can still cause substantial errors. The 30-second limit applies to the correction alone. Inertial prediction continues subject to the checks below.

The INS integrates the average horizontal acceleration over closely spaced sample pairs. This dampens rapid vibration and preserves a sustained acceleration or turn. If fast phone rotation coincides with a sharp change in linear acceleration, the INS can briefly propagate at the last estimated ground velocity. A new disturbance can extend this period. Clean samples resume normal integration 150 ms after the last trigger. The INS page shows **INS COAST** during these intervals, and the modeled position uncertainty grows to account for the missing acceleration. Sensor gaps and excessive horizontal acceleration still invalidate the estimate.

Bench replays cover horizontal vibration, vertical motion with a tilted phone, and a real change in horizontal velocity. The short disturbance detector can also trigger on genuine vehicle motion with similar sensor readings. These checks do not establish performance in flight.

On devices with a calibrated gyroscope, the helper uses recent angular-rate samples to align the attitude with the linear-acceleration timestamp over intervals of up to 100 ms. The resulting horizontal acceleration updates the ground-velocity vector. This alignment step does not use phone heading as ground track. Missing, saturated or unreliable gyroscope samples leave the existing rotation-vector path available.

The preferred motion backend uses the system rotation vector and linear acceleration. Android's rotation vector is a fused orientation sensor, typically using gyroscope and magnetic-field inputs. Its underlying implementation and available sensors vary by device. If the preferred streams are missing or cannot be registered, the helper can use a geomagnetic rotation vector or subtract a suitably timed gravity sample from accelerometer data, subject to quality and freshness gates. [Android position sensors](https://developer.android.com/develop/sensors-and-location/sensors/sensors_position) · [Android motion sensors](https://developer.android.com/develop/sensors-and-location/sensors/sensors_motion)

A pressure sensor, when available, reports pressure in hPa while inertial collection is enabled. Pressure is not substituted for geometric altitude.

## Continuous inertial estimation

The platform `fused` provider is a real input to location selection alongside GPS and network. This uses `LocationManager`, not the Google Play services fused-location SDK. The phone determines how its fused provider combines inputs. Registering it does not prove that a particular radio or sensor contributed to a fix. See the SYS page for registration and the POS page for the selected source. [Android fused provider](https://developer.android.com/reference/android/location/LocationManager#FUSED_PROVIDER)

Usable measured locations always take priority. When none remain, the GNSS-initialized INS can keep estimating position without a fixed time limit or a 150 m uncertainty cutoff. Publishing that estimate also requires a successful handover. Both the APK and Termux worker must be updated together. As of 0.6.0, sequence numbers increase across source changes. Each source retains its original measurement time. A fresh, eligible fix from a different provider can take over even when it was measured slightly earlier.

INS needs a recent, quality-checked GNSS position and velocity to initialize. A sufficiently precise near-zero speed can initialize at rest without a movement track. Rotation and acceleration data must continue to meet quality and timing checks. An acceleration gap over 250 ms or a prediction older than 500 ms prevents continued output. Invalid orientation, numerical failure, excessive acceleration or speed, and the supported latitude limit can also stop propagation. An anchor is not fabricated when these conditions fail.

Propagation advances in local WGS84 coordinates. The last accepted GNSS magnetic reference remains in use until a new one arrives, with its age available in diagnostics. This reference can become inaccurate over a long journey. Degraded sensor backends increase modeled uncertainty rather than shorten a time limit. Phone sensor bias accumulates, so unlimited duration does not imply reliable long-term accuracy.

The INS page displays its own latitude/longitude, modeled uncertainty, ground speed, time since GNSS alignment, and the last correction residual. The residual is the **pre-correction INS position minus the incoming GNSS position at the same measurement time**, with total distance and signed east/north components. Positive values mean east/north. It is retained with its age until the next successful correction. GNSS error contributes to it, so it is not an independent measurement of INS error. During an outage, no new measured residual is available.

Ground speed is displayed simultaneously in km/h and kts. Protocol fields and calculations stay in m/s. Optional snapshot fields `inertial.position` and `inertial.last_correction` carry the diagnostics. A null position means no current usable INS estimate. A null correction means none has been recorded. `maximum_horizon_s` and sensor `prediction_horizon_s` are null, with `time_limit_enabled=false`.

Offline regression tests cover a one-hour synthetic track, growing uncertainty, delayed GNSS correction, measured-source priority and stale-motion rejection. They do not validate physical sensor drift or sustained operation on a moving phone.

Root access is not required. The helper does not invoke `su` or modify a vendor HAL. The core has not been tested on a Redmi K60 Pro, and the same sensor availability, accuracy or performance should not be assumed across models.

## Horizontal position updates during GNSS outages

Starting with 1.0.0, an initialized INS can use raw Android fused and network fixes to limit horizontal drift. GNSS still supplies the initial position and ground speed. Android decides which inputs the fused provider uses, so a fused fix may include GNSS data. Bluetooth LNS reports lack a verified accuracy value for each position and remain a separate fallback.

The helper matches each fix to the IMU trajectory at its measurement time. It requires at least three consistent observations from the same provider spanning at least one second. Identical coordinates cannot accumulate confirmations. Gaps over four seconds restart confirmation. Fixes must be at most 1.5 seconds old and more precise than the modeled INS uncertainty. Reported horizontal accuracy must be positive and within 25 m for fused or 50 m for network. Recently confirmed fused observations take precedence over network fixes.

The helper applies a fraction of the offset, capped at 8 m per update. It preserves ground speed, course, the original GNSS time and accumulated uncertainty. Ground-speed checks use the unshifted trajectory. Once a correction is applied, the INS page shows the source and measurement age. The snapshot and navigation log include `position_aid_source` and `position_aid_elapsed_ns`. A new GNSS alignment clears the aid history. The GNSS residual then reflects the aided estimate at the time of the new fix.

## Checking ground speed during GNSS outages

Version 0.6.4 compares INS displacement with time-matched fused or network fixes. Each provider has its own history. Repeated coordinates do not count. A substantial discrepancy over one interval can trigger **CHECK INS GS** when both fixes report horizontal accuracy within 150 m. When two successive intervals and their combined span disagree in the same direction beyond the position and speed margins, the panel shows **INS GS DISAGREE** and displays `---` for INS ground speed. Logs keep the raw speed and record `speed_check` as `no_alert`, `check`, or `disagree`. An independent speed check requires external observations.

After a sustained discrepancy, the helper can resume propagation with a fresh fused velocity when both endpoints report precise moving speeds and tracks consistent with the observed displacement. The log records the measurement time in `fused_velocity_update_ns`. A velocity update preserves the INS position, GNSS alignment time and accumulated position uncertainty. A qualifying GNSS alignment restores both position and velocity.

## Coordinated turns and GNSS velocity in 1.1.2-test

At ground speeds of at least 45 m/s, the INS looks for about three seconds of steady rotation in one direction, a tilted rotation axis and little measured linear acceleration. This requires the standard rotation vector, linear acceleration and recent calibrated gyroscope data. When these checks pass, the INS turns the ground-velocity vector and keeps the measured acceleration along the track. This replaces the lateral acceleration term for that step and increases modeled uncertainty.

The [FAA discussion of turn rate](https://www.faa.gov/sites/faa.gov/files/FAA-H-8083-25C.pdf#page=135) uses true airspeed. The helper has no airspeed or wind input and uses ground speed for an approximate consistency check. Wind and phone movement can make device rotation differ from the change in ground track. The helper can miss a turn, detect one late or report one in error. In snapshot `inertial.position` and logged `ins`, `turn_assist_deg_s` gives the applied rate in degrees per second. Positive means clockwise. Zero means the helper applied no turn assistance.

GNSS fixes with reported horizontal accuracy above 50 m cannot realign the INS. The helper can still use their velocity if the reported accuracy is within 300 m. This requires speeds of at least 45 m/s and three successive fixes spanning at least one second. Speed, course, displacement and timing must agree. This leaves position, alignment time and accumulated uncertainty unchanged. In the same diagnostics, `gnss_velocity_update_ns` records the most recent such measurement in nanoseconds since boot, or `null` if none has been applied since alignment.

## Flight test logs

Choose **SETUP → Test logs → Start recording**. The panel shows **TEST LOG RECORDING**. The Android foreground location service can record with the screen off and with Termux and the iPad disconnected. To finish, use **Stop recording**, then **Export a saved log**. Choose the session time and save location. Each start creates a separate file. Allow sufficient battery and free storage for the session.

To measure drift during a GNSS outage, start where satellites are visible and confirm alignment on the INS page. Keep recording through GNSS reacquisition and the next alignment. **LAST POS Δ** shows the horizontal difference between the pre-update INS position and the time-matched GNSS fix in metric units and nautical miles (1 NM = 1852 m). East and north components retain their signs. INS EPU reports the model’s estimated uncertainty. A cold start without a qualifying GNSS anchor can establish sensor availability and continuity. An absolute trajectory and measured drift require a reference.

In a `navigation` record, `selected_source` and `selected_fix_ns` describe the selected native fix. `last_published` is the most recent position retained by the helper. It can be old or `null` because recording alone does not request a new publication. Check its timestamp and sequence before counting an update. It does not confirm delivery to a receiver. `inertial_handover_rejected` corresponds to the snapshot flag `inertial.handover_rejected`.

Exports use UTF-8 JSONL with one object per line. Align streams using monotonic nanoseconds since device boot and use UTC milliseconds for external time references. Recordings include actual locations and motion data and stay in app-private storage until exported.

| Record type | Contents |
| --- | --- |
| `session_start`, `session_info`, `session_end` | Schema, app version and session bounds. The footer includes the total number of dropped records. Complete lines can be recovered after an interruption. |
| `motion` | Subscribed device-frame motion streams, each capped at 20 Hz. Acceleration is in m/s², calibrated gyro rates in rad/s. Rotation vectors include a quaternion and reported heading accuracy in radians (−1 if unavailable). Data collection can precede INS alignment. |
| `fix` | Accepted native GPS, fused and network measurements with time, coordinates, horizontal accuracy and available velocity, track and accuracy fields. `anchor_applied` marks a successful GNSS alignment. A time-matched pre-update residual is included when available. |
| `navigation` | Approximately one sample per second with native selection, provider states, satellite and sensor diagnostics, most recent anchor time, INS solution, estimated uncertainty and last position difference. Missing data is `null`. |
| `samples_dropped`, `recording_stop` | Cumulative queue drops and the reason recording ended normally. Per-stream timestamps also expose sampling gaps. |
