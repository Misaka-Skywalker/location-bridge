# Adaptive positioning core

[简体中文](adaptive-core.zh-CN.md) · [Home](../../README.md)

The Android helper selects a position using location and motion sensors. The iPad or iPhone receives latitude and longitude. The dashboard displays the source, accuracy and motion data.

## Motion corrections in build 45

**Pushback and taxi.** At low speeds, the helper smooths east and north velocity when speed or track is uncertain and gradually corrects position residuals. Sustained reverse motion and coordinate changes can confirm a reversal. POS shows filtered values. GNSS keeps the original speed and track. The nose can point opposite to the direction of travel during pushback.

**Takeoff and braking.** During normal reception the helper aligns 6 to 8 seconds of GNSS positions and velocity vectors with the corresponding IMU integral. When travel agrees with velocity and the IMU misses a sustained acceleration, fixed-mount assistance supplies the missing part. A plateau over the last two seconds ends the correction. A separate 40 to 60 second fit estimates gradual high-speed deceleration. The correction fades and is capped by the fitted speed loss. New velocity measurements or sustained acceleration in the opposite direction end the correction. All estimates use data already received in the current session.

**Phone motion and turns.** Relative attitude, rotation rate and acceleration help isolate handling. The helper carries the existing velocity through a pickup or flip and resumes integration after a settling interval. Keep the phone fixed relative to the vehicle before and during INS handover. The helper never treats the direction the phone faces as ground track. A phone translation alone can resemble vehicle acceleration.

**Sparse GPS recovery.** Entry into INS follows the build 41 rules. After at least 60 seconds without alignment, a conflicting GPS observation can be checked against the two measured velocity vectors, turn direction, displacement and elapsed time. A precise, coherent observation can restore alignment. A less precise position with reliable speed can update velocity alone. An isolated stop still needs confirmation.

**Receiver velocity.** When ordinary GPS fixes pause, a GPS-aligned INS can begin using receiver velocity at high speed. The helper checks timing, quality, checksums and displacement across at least three fresh [RMC](https://receiverhelp.trimble.com/oem-gnss/nmea0183-messages-rmc.html) and [GGA](https://receiverhelp.trimble.com/oem-gnss/nmea0183-messages-gga.html) pairs. Continuous braking can remain aided through 45 m/s. The update preserves position and anchor time and respects GNSS and INS exclusions. The phone must supply usable sentences through the [Android NMEA interface](https://developer.android.com/reference/android/location/OnNmeaMessageListener).

**Replay diagnostics.** With logging enabled, available motion sensors continue recording during normal GNSS reception. New logs include `gps_rejected` events with the candidate and the reason for rejection. INS diagnostics include `phone_motion_filtered` and `nmea_velocity_update_ns`. Termux counts expired sends under `location_delivery_expired` and labels transport timeouts as `transport_timeout`.

## ALIGN ON REF without GNSS

1. Start location tracking, enable INS and allow it under **Location source**. Hold the phone still for about three seconds.
2. Use **ALIGN ON REF** on the Pro **INS** page or under **Settings**. The dialog suggests the selected fix or an eligible retained fix up to two minutes old. It shows the source, age at opening and raw accuracy. A suggestion does not extend the publication deadline.
3. Check the reference or enter WGS84 decimal degrees. South and west are negative. Latitude is limited to ±85° and longitude to ±180°. Confirmation replaces the origin, resets velocity to zero and discards old corrections and standby fixes. **Aligning while moving introduces speed and position errors.**
4. Output requires a live IMU sample after confirmation. Check **REF AGE** and the assumed-zero message. Estimated track is blank if the speed is disputed or at most 0.2 m/s. A valid GNSS fix can realign the estimate. Sensor interruption still requires new alignment.

Initial modeled uncertainty uses at least 100 m for suggested coordinates and 1,000 m for manual entry. An active recording includes an `align_on_ref` event. Published INS samples use `anchor_source=reference` and `zero_speed_assumed=true`. Manual entry does not change Android system location.

### Initial rest after manual alignment

A quiet three-second window of relative pose, linear acceleration and gyro data can arm the **REF · assuming rest** state. It works without absolute heading error metadata. Position and speed are held at the declared origin and zero while sensor time continues to advance. EPU assumes the declared zero speed and accounts for reference accuracy, stationary noise and persistent weak acceleration.

A clear launch releases the hold immediately. Gentle motion uses 0.25 s and 1.25 s observation windows and replays up to 1.5 s at departure. A change of pose, missing sensors, independent raw acceleration or a velocity update also ends the hold. It cannot rearm during later constant-speed travel. Very weak acceleration can be indistinguishable from noise. Do not declare zero speed while moving.

### Descent during a GNSS outage

With fixed-mount assistance enabled, a sustained drop in GNSS speed and altitude before signal loss can extend a deceleration estimate. After one observation window, the longer estimate uses at most 75% of the fitted deceleration, capped at 0.15 m/s². The helper takes the larger of the two estimated speed losses, not their sum. This trend alone cannot reduce speed by more than 30% of the initial speed.

After a minute without a fix, a steady bank supported by relative attitude, gyro and specific force can separately constrain speed. Sustained forward acceleration cancels the approach constraint even before the first bank. Rapid phone rotation interrupts the acceleration check. A later near-level turn must be confirmed before it can renew a speed bound. These are motion estimates, not touchdown detection or an independent position fix.

With fixed-mount assistance, the helper compares relative heading from the Android rotation vector with gyro yaw. Each half of the window must match the mean gyro rate within 20%. In a strong bank without GNSS support, a reported heading accuracy throughout the three-second window allows a 40% heading weight in the slow component, which supplies 70% of the rate. A confirmed approach bank uses a four-second window and 40% weight, reduced to 20% if accuracy is unknown because specific force also corroborates the bank. Unknown accuracy gives no extra weight in ordinary turns. The rotation vector shares sensors with the gyro and cannot start a turn by itself.

Once a bank is confirmed, the helper gradually restores the missing entry angle from the start of the first qualifying window through confirmation. It counts changes in velocity direction already measured by the accelerometer or supplied by turn assistance. A sensor gap over 200 ms or rapid phone rotation clears the remaining correction.

### Turns during long outages

After phone rotation reaches 2 rad/s, the helper pauses unaided turns with a sustained yaw rate below 1°/s. About three seconds of stable observations can restore assistance early. The pause lasts at most 30 seconds. Measured acceleration continues to update the solution.

After 30 seconds of high-speed propagation, the helper accumulates disagreement if short and sustained gyro observations both oppose the expected bank direction. Three seconds of conflict suspend assistance in that direction for the duration of the conflict and for one further second when the expected horizontal rotation stands out from gyro noise. Fresh GPS support or a sustained reversal can release the hold immediately.

At acceleration rates around 10 Hz, a single unpaired callback can retain its surrounding turn history if both fresh gyro observations agree in direction and reach 1°/s. The missing interval adds no observation time. Gyro readings still expire after 50 ms.

### Reading INS EPU

**INS EPU** estimates current position uncertainty. The model combines alignment position, speed and track errors with motion since alignment. It accounts for GNSS acceleration and turns already in progress at loss, then accumulates bias and noise per sample. A brief sensor downgrade affects only that interval. A stationary alignment uses a quiet-motion model until departure. When GNSS returns, **LAST POS Δ** shows the position difference before correction at the same measurement time.

From build 41, the INS `accuracy_m` in snapshots and logs carries the displayed EPU and `epu_model` identifies the model. Source selection, handover, aiding and recovery continue to use the previous conservative estimate, logged as `navigation.ins.selection_uncertainty_m`. Compare that field with INS `accuracy_m` from older logs. The `session_info` record now includes `version_code`.

### Offline magnetic variation and motion response

The helper includes 90 coefficient sets from [NOAA and BGS WMM2025](https://www.ncei.noaa.gov/products/world-magnetic-model). It uses position, ellipsoid height and date, with zero height for manual alignment. The embedded model covers 2025 through 2029. Android’s model serves as a fallback outside that range. Declination is unavailable below 2,000 nT of horizontal field. The model cannot supply a position or velocity by itself.

**Fixed-mount assistance** is on by default under **Settings → Location source**. With a movement history or manual alignment, about one second of stable yaw can support a low-speed turn. Turn this setting off for handheld use because rotating the phone can mimic a turn. With it off, turns lacking lateral force evidence need recent corroborating GNSS track changes.

The helper warms up gyro leveling before alignment. A quiet three-second window can seed a horizontal acceleration bias estimate at confirmation. Motion after alignment is integrated. After a verified raw acceleration correction, a release window of up to three seconds can reject a false reverse acceleration as the platform tilt estimate recovers. Staggered sensor callbacks can preserve leveling without using raw force older than 40 ms.

A sustained GNSS speed trend can temporarily supply missing longitudinal acceleration up to 2 m/s². Fixed-mount mode holds it for up to two seconds before a four-second fade. Otherwise the fade starts immediately. Opposing or adequate measured acceleration takes priority. A manual start without GNSS history must rely on the sensors. Quiet inertial data alone cannot distinguish rest from constant velocity.

## Location selection and requests

In **Auto**, the helper checks GNSS first, followed by INS, Android fused location and Android network location. Each source must pass its freshness and consistency checks. When GNSS reports horizontal accuracy worse than 50 m, INS can take priority if its internal selection estimate is smaller and acceleration integration is active. A superseded weak GPS fix can stay suppressed until a new fix or a change in eligibility. If the helper is running and has no usable local position, Termux can fall back to an eligible Bluetooth LNS position.

Under **Settings → Location source**, select **Prefer** for one local source or **Reject** for individual sources. A preferred source still has to pass its quality and consistency checks. When it is unavailable, the helper checks the remaining allowed sources in automatic order. INS requires its separate inertial switch to be on. Rejecting INS blocks its publication while the enabled INS can continue estimating. Rejecting GNSS blocks satellite alignments. Manual reference alignment remains available. **Reset to auto** restores automatic selection for all four sources.

The helper requests high-accuracy Android GPS, fused and network fixes when available. The GPS and fused request intervals adapt between 500 ms and 1,000 ms with hysteresis based on recent position and speed. The network request interval is 1,000 ms. The OS may deliver fixes less often, depending on provider behavior and power management. [Android LocationRequest documentation](https://developer.android.com/reference/android/location/LocationRequest.Builder)

## Track consistency and stationary drift

The helper checks new positions against recent GNSS history. It uses a reliable GNSS velocity to project the track to the fix's measurement time and allows for reported errors and motion between samples. It can also compare fixes against a usable INS estimate. If returning GNSS fixes lie far from that estimate, at least three consistent GNSS fixes spanning at least two seconds are required to confirm the new track. Confirmation withdraws the displaced INS anchor from publication. The new GNSS fixes must still meet the criteria for realignment.

Fused and network fixes are checked when received and rechecked before selection. A fix that clearly disagrees with recent GNSS or the usable INS estimate is withdrawn as a candidate and excluded from INS corrections. A repeated position from either auxiliary source cannot confirm a distant track. After the short GNSS projection expires, a travel bound based on elapsed time and reported accuracy still applies to auxiliary fixes. During an IMU gap, the last published INS point can screen returning GNSS and auxiliary fixes for up to ten seconds. Its publication deadline stays unchanged.

### Low-speed GPS and INS handover

With fresh GPS motion estimates at up to 20 m/s, the helper holds the published position after confirming rest. A noisy low-speed reading can include a course even while stopped. Missing or uncertain speed can preserve an established stop, and reliable speed or sustained movement in the raw positions can release the hold. At a confirmed stop, a large jump requires at least three fixes within the same small area spanning at least 1.5 seconds before the helper relocates. This check runs before updating the motion reference or aligning INS. A pending point cannot become a candidate or an anchor. Invalid callbacks and duplicate polls cannot confirm it.

While moving, the helper uses reliable GPS velocity to smooth corrections. It can bridge a gap of up to 5.5 seconds when both ends have usable ground speeds. If the course is uncertain, those speeds bound the displacement toward the new fix. Consistent raw fixes allow the estimate to catch up.

After a short GPS gap, a fix that reports much better accuracy but lies beyond the distance recent motion could explain may require confirmation. Publication resumes after three consistent raw fixes or when a new fix reaches the six-second confirmation limit. The previous output keeps its timestamp and sequence and expires on schedule, so updates can briefly pause. Relocation can still produce a position jump.

Before an older INS track takes over from recent low-speed GPS, the helper can check whether the track agrees with the published position and motion. A large discrepancy blocks the handover, including when only a position comparison is possible. The helper can then use an eligible fused or network fix, or pause output while the INS continues to estimate. Polling leaves a rejected anchor blocked. A new eligible GPS position or INS alignment allows the helper to check again.

When GPS returns immediately after INS output, the helper can smooth weak fixes for up to 10 seconds if both speeds are at most 20 m/s and the preceding low-speed GPS fix is at most 40 seconds old. It compensates for travel using reliable GPS velocity. A faster correction requires at least three fixes with a consistent offset spanning at least 1.5 seconds. Repeated polls do not count. GPS accuracy of 50 m or better, or a discrepancy greater than twice the reported accuracy, ends the transition and passes the fix through.

If GPS keeps reporting rest, the last INS alignment is over 40 seconds old and INS uncertainty exceeds three times the reported GPS accuracy, a confirmed offset beyond the GPS accuracy radius can replace the published position directly. In poor reception, the smoothed position can lag behind measurements. Its reported accuracy describes the raw fix. The error of the smoothed position may be larger.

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

When the standard rotation vector, linear acceleration, raw accelerometer and calibrated gyroscope are available, the helper can recover some horizontal acceleration if the system linear-acceleration estimate attenuates it. It starts from a quiet alignment and propagates the vertical with the gyroscope for at most 20 seconds. It requires a raw sample within 40 ms and sustained evidence that the measured force changed. Faster linear acceleration callbacks can reuse a confirmed correction while attitude and force still agree. Reuse never extends the sample’s lifetime. Excessive rotation, tilt or conflicting sensor readings send it back to the standard estimate. The model increases uncertainty when this aid is used.

The preferred motion backend uses the system rotation vector and linear acceleration. Android's rotation vector is a fused orientation sensor, typically using gyroscope and magnetic-field inputs. Its underlying implementation and available sensors vary by device. If the preferred streams are missing or cannot be registered, the helper can use a geomagnetic rotation vector or subtract a suitably timed gravity sample from accelerometer data, subject to quality and freshness gates. [Android position sensors](https://developer.android.com/develop/sensors-and-location/sensors/sensors_position) · [Android motion sensors](https://developer.android.com/develop/sensors-and-location/sensors/sensors_motion)

A pressure sensor, when available, reports pressure in hPa while inertial collection is enabled. Pressure is not substituted for geometric altitude.

## Continuous inertial estimation

The helper obtains the platform `fused` provider through `LocationManager`. The phone determines how the provider combines inputs. See the SYS page for registration, exclusions and track conflicts and the POS page for the selected source. [Android fused provider](https://developer.android.com/reference/android/location/LocationManager#FUSED_PROVIDER)

The aligned INS can keep estimating past 150 m of modeled uncertainty as long as motion data remains usable. Publication depends on the source rules and handover checks above. The output sequence increases across source changes, and each fix retains its original measurement time. A fresh, eligible fix from a different provider can take over even when it was measured slightly earlier.

After updating the APK, update the Termux components in the final step of the official setup wizard before reconnecting. The updated bridge supports the `stop --expected-run` check to prevent a disconnect request from acting on a different session.

### High-speed handover and GPS recovery

If the last published GPS fix remains selected for at least two seconds, the helper can switch to INS before the usual ten-second expiry. Both speeds must reach 45 m/s and the prediction must be at most half a second old. The helper checks speed agreement and the residual against projected GPS travel. Setting GNSS to **Prefer** disables early handover.

- For reported horizontal accuracy of 50 m or better, the fix must be the current INS anchor. The helper checks the internal selection estimate and requires uninterrupted acceleration integration since alignment.
- For accuracy worse than 50 m and up to 300 m, a consistent INS track can take over between two and three seconds. The estimate must be integrating acceleration. Reported course error must be at most 5° and the GPS and INS tracks must agree within 8°. The position residual must stay within 250 m, twice the reported accuracy and 75% of projected travel. Speed error normally has to be at most 5 m/s. At least three consistent raw fixes with matching displacement and velocity allow up to the smaller of 8 m/s and 5% of speed. Repeated polls do not count.
- At GPS expiry, an older INS anchor can be blocked if its position or velocity clearly disagrees with recent fast GNSS motion. A new eligible GPS fix or alignment allows reassessment.

When returning from at least five seconds of INS to fresh high-speed GPS, the helper compares both tracks at the same sample time. If velocities agree, it can smooth a residual above 25 m and up to the smaller of 1,200 m and six seconds of travel. The initial retained offset is limited to the smallest of two thirds of the residual, 400 m and two seconds of travel. With consistent updates, it falls to zero over three seconds. Alignment uses the accepted raw measurement. Only the published position is adjusted, with `position_filter` set to `ins_recovery`. **Reported raw accuracy excludes this offset.** Diverging tracks, gaps or excessive offsets end the transition. A confirmed GPS fix can still be far from the last prediction after a long outage.

After early handover, a temporary loss of predictions can pause output. The helper keeps the superseded GPS fix withdrawn and can resume measured output when a new eligible fix passes the consistency checks. Early handover can shorten a freeze. Errors still accumulate during a long outage.

### INS validity

Automatic initialization needs a recent, quality-checked GNSS position and velocity. A sufficiently precise near-zero speed can initialize at rest without a movement track. Rotation and acceleration data must continue to meet quality and timing checks. An acceleration gap over 250 ms or a prediction older than 500 ms prevents continued output. Invalid orientation, numerical failure, excessive acceleration or speed, and the supported latitude limit can also stop propagation. An anchor is not fabricated when these conditions fail.

Propagation advances in local WGS84 coordinates. The most recent magnetic reference remains in use until a new one arrives, with its age available in diagnostics. This reference can become inaccurate over a long journey. Degraded sensor backends increase modeled uncertainty rather than shorten a time limit. Phone sensor bias accumulates, so unlimited duration does not imply reliable long-term accuracy.

The INS page displays its own latitude/longitude, modeled uncertainty, ground speed, time since GNSS or manual alignment, and the last correction residual. The residual is the **pre-correction INS position minus the incoming GNSS position at the same measurement time**, with total distance and signed east/north components. Positive values mean east/north. It is retained with its age until the next successful correction. GNSS error contributes to it, so it is not an independent measurement of INS error. During an outage, no new measured residual is available.

Ground speed is displayed simultaneously in km/h and kts. Protocol fields and calculations stay in m/s. Optional snapshot fields `inertial.position` and `inertial.last_correction` carry the diagnostics. A null position means no current usable INS estimate. A null correction means none has been recorded. `maximum_horizon_s` and sensor `prediction_horizon_s` are null, with `time_limit_enabled=false`.

Offline regression tests cover a one-hour synthetic track, growing uncertainty, delayed GNSS correction, source priority and stale-motion rejection.

The helper runs with standard Android app permissions. Sensor availability, accuracy and performance vary by device.

## Horizontal position updates during GNSS outages

An initialized INS can use eligible Android fused and network fixes to limit horizontal drift. Initialization uses GNSS position and velocity or a user-confirmed reference with zero initial ground speed. Android decides which inputs the fused provider uses, so a fused fix may include GNSS data. Bluetooth LNS remains a separate Termux fallback.

The helper matches each fix to the IMU trajectory at its measurement time. It requires at least three consistent observations from the same provider spanning at least one second. Identical coordinates cannot accumulate confirmations. Gaps over four seconds restart confirmation. Fixes must be at most 1.5 seconds old and more precise than the internal INS selection estimate. Reported horizontal accuracy must be positive and within 25 m for fused or 50 m for network. Recently confirmed fused observations take precedence over network fixes.

The helper applies a fraction of the offset, capped at 8 m per update. It preserves ground speed, course, the original GNSS time and accumulated uncertainty. Ground-speed checks use the unshifted trajectory. Once a correction is applied, the INS page shows the source and measurement age. The snapshot and navigation log include `position_aid_source` and `position_aid_elapsed_ns`. A new GNSS alignment clears the aid history. The GNSS residual then reflects the aided estimate at the time of the new fix.

## Checking ground speed during GNSS outages

The helper compares INS displacement with time-matched eligible fused or network fixes. Each provider has its own history. Repeated coordinates do not count. A substantial discrepancy over one interval can trigger **CHECK INS GS** when both fixes report horizontal accuracy within 150 m. When two successive intervals and their combined span disagree in the same direction beyond the position and speed margins, the panel shows **INS GS DISAGREE**, displays `---` for INS ground speed and blocks publication of that INS estimate. Logs keep the raw speed and record `speed_check` as `no_alert`, `check`, or `disagree`. An independent speed check requires external observations.

After a sustained discrepancy, the helper can resume propagation with a fresh fused velocity when both endpoints report precise moving speeds and tracks consistent with the observed displacement. The log records the measurement time in `fused_velocity_update_ns`. A velocity update preserves the INS position, GNSS alignment time and accumulated position uncertainty. A qualifying GNSS alignment restores both position and velocity.

## Turn assistance and GNSS recovery

From 2.5 m/s to just below 45 m/s, the helper can supplement a weak lateral signal using yaw and horizontal acceleration over roughly half a second. It compares both halves in the current heading frame and preserves along-track acceleration. With nearly absent lateral force, the low-speed yaw path described above can take over. At high speeds, a recent, precise GNSS turn can refine an already confirmed gyroscope rate for up to eight seconds.

After four or more consecutive high-quality GPS alignments at 45 m/s or more spanning at least three seconds, the helper checks track accuracy, recent direction and track change across the window. Fresh evidence can suppress conflicting turn assistance or support a turn consistent with the measured change in course. Suppression expires 1.5 seconds after the latest fix. Matching GNSS evidence can support a sustained turn for up to four seconds. Each `navigation` record includes the proposed rate in `turn_candidate_deg_s` and the outcome in `turn_check` and `turn_suppressed`.

At ground speeds of at least 45 m/s, coordinated-turn assistance uses the standard rotation vector, linear acceleration and recent calibrated gyroscope data. It estimates the turn rate from steady yaw over the latest half-second with a bounded tilt correction. To start assistance without supportive GNSS evidence, the helper checks roughly three seconds of rotation and whether the tilt agrees with the expected lateral force. When the measured lateral acceleration already explains the turn, the ordinary acceleration update applies. When assistance fills in missing lateral acceleration, it rotates the ground-velocity vector, keeps the measured acceleration along the track and accounts for the added correction in the modeled uncertainty.

With fixed-mount enhancement on, a stable three-second gyro average can replace a noisy or weak half-second estimate if both windows agree in direction and rate. Below the normal yaw threshold, this can only continue a turn in the same direction. In a confirmed bank without GNSS support, the helper compares gyro yaw with the actual change in ground velocity direction over the last 1.5 to 3 seconds. It can increase the accepted rate by at most half to recover a shortfall, still subject to the turn-rate and lateral-force limits. The Android rotation vector is not an independent compass reading or a measurement of ground track.

The [FAA discussion of turn rate](https://www.faa.gov/sites/faa.gov/files/FAA-H-8083-25C.pdf#page=135) uses true airspeed. The helper has no airspeed or wind input and uses ground speed for an approximate consistency check. Wind and phone movement can make device rotation differ from the change in ground track. The helper can miss a turn, detect one late or report one in error. In snapshot `inertial.position` and logged `ins`, `turn_assist_deg_s` gives the applied rate in degrees per second. Positive means clockwise. Zero means the helper applied no turn assistance.

Automatic initial alignment requires GNSS horizontal accuracy of 50 m or better. An existing INS can recover using fresh GNSS fixes with reported accuracy above 50 m and up to 300 m. At least five seconds must have elapsed since alignment, and the internal selection estimate must be at least three times the reported accuracy. Adjacent fixes must be at most 1.6 seconds apart. In motion, at least three fixes must agree in speed, course and displacement over at least 1.5 seconds. Ground speed must be at least 2 m/s and at least twice its reported error. Reported course error must be at most 12° below 45 m/s and at most 2° at 45 m/s or above. The latest fix must differ from the estimate by more than 1.5 times its reported accuracy. A confirmed correction updates position and velocity and uses the reported GNSS accuracy to start the new uncertainty estimate.

For a confirmed stop, the helper requires at least four position-consistent fixes spanning 2.5 seconds, with ground speed at most 0.25 m/s and reported speed error at most 1 m/s. It checks for a substantial position discrepancy. If horizontal accuracy is 50 m or better, a time-matched INS speed above 2 m/s can also justify resetting the stopped velocity. These confirmation paths require continuous usable motion data.

If full recovery has yet to qualify, the helper can apply a velocity-only update with reported horizontal accuracy above 50 m and up to 300 m. This requires a speed of at least 45 m/s and three successive fixes spanning at least one second, with consistent speed, course, displacement and timing. Position, alignment time and accumulated uncertainty are preserved. `gnss_velocity_update_ns` records the latest such measurement in nanoseconds since boot, or `null` before the first velocity-only update after alignment.

## Flight test logs

Choose **SETUP → Test logs → Start recording**. The panel shows **TEST LOG RECORDING**. The Android foreground location service can record with the screen off and with Termux and the iPad disconnected. To finish, use **Stop recording**, then **Export a saved log**. Choose the session time and save location. Each start creates a separate file. Allow sufficient battery and free storage for the session.

To measure drift during a GNSS outage, start where satellites are visible and confirm alignment on the INS page. Keep recording through GNSS reacquisition and the next alignment. **LAST POS Δ** shows the horizontal difference between the pre-update INS position and the time-matched GNSS fix in metric units and nautical miles (1 NM = 1852 m). East and north components retain their signs. INS EPU reports the model’s estimated uncertainty. A manual reference starts a separate estimate with assumed initial velocity. Without either alignment, only sensor status is available.

In a `navigation` record, `selected_source` and `selected_fix_ns` describe the selected native fix. `last_published` is the most recent position retained by the helper. It can be old or `null` because recording alone does not request a new publication. Check its timestamp and sequence before counting an update. It does not confirm delivery to a receiver. `inertial_handover_rejected` corresponds to the snapshot flag `inertial.handover_rejected`.

`fix.received_ns` records callback arrival and `fix.elapsed_ns` records measurement time. The following diagnostics appear in `navigation` about once per second. Counters reset at the start of each recording.

- `diagnostics.providers` counts callbacks, accepted fixes and rejections by reason for each provider. `last_accepted_ns` records the arrival of the latest accepted callback. Selection is a separate step.
- `source_preferences` records the currently preferred local source and which sources are rejected. An empty `preferred` value means automatic ordering among the allowed sources.
- `diagnostics.polls` tracks UI reads (`ui`), bridge snapshot requests (`socket`) and control requests (`control`) separately. Providers and callers appear on first use. `empty` counts requests with no output. `early_count` counts reads during early INS handover, including repeated reads of the same position. `early_ins_handover` describes the last publication decision.
- `bridge` tracks report freshness and includes worker state, source and sequence only for fresh reports. The bridge and helper maintain separate sequences. Neither confirms delivery to the iPad.
- `fix.anchor_kind` identifies a successful alignment as `standard`, `coarse_recovery`, or `confirmed_stop` and is `null` for other fixes. `navigation.last_anchor_kind` records the most recent alignment method, or `none` before any alignment.
- `navigation.motion` reports raw accelerometer registration, current use of the gyro-leveled estimate and the number of assisted samples in `gyro_level_raw_registered`, `gyro_level_active` and `gyro_level_samples`.

Exports use UTF-8 JSONL with one object per line. Align streams using monotonic nanoseconds since device boot and use UTC milliseconds for external time references. Recordings include actual locations and motion data and stay in app-private storage until exported.

| Record type | Contents |
| --- | --- |
| `session_start`, `session_info`, `session_end` | Schema, app version and session bounds. The footer includes the total number of dropped records. Complete lines can be recovered after an interruption. |
| `motion` | Subscribed device-frame motion streams, each capped at 20 Hz. Acceleration is in m/s², calibrated gyro rates in rad/s. Rotation vectors include a quaternion and reported heading accuracy in radians (−1 if unavailable). Data collection can precede INS alignment. |
| `fix` | Accepted native GPS, fused and network measurements with time, coordinates, horizontal accuracy and available velocity, track and accuracy fields. `anchor_applied` marks a successful GNSS alignment. A time-matched pre-update residual is included when available. |
| `navigation` | Approximately one sample per second with native selection, provider states, satellite and sensor diagnostics, most recent anchor time, INS solution, estimated uncertainty and last position difference. Missing data is `null`. |
| `samples_dropped`, `recording_stop` | Cumulative queue drops and the reason recording ended normally. Per-stream timestamps also expose sampling gaps. |
