# Display terminology

[简体中文](display-terms.zh-CN.md) · [Home](../../README.md)

## Standard and Pro modes

The app starts in **Standard**. Tap **Pro** at the top right to enter the instrument panel. Press **STD** to return to Standard. You can also switch modes in **Settings → Display mode**. The app remembers the selection. Both modes share the same location, INS, logging and connection state. Standard uses a pin for its launcher icon. Pro keeps the 1.0 navigation display.

**POS** shows current position, **GNSS** altitude and speed, **INS** estimates and corrections, **SYS** providers and sensors, **RX** satellite observations, **LINK** bridge reports and **DATA** raw measurements. **MCDU MENU** opens the index. **RETURN** goes back to the last page you viewed. With no history it goes to **POS**. Left and right follow the fixed page order. Up and down select a row. Tap a reading or its line key for details. Prompts with angle brackets run the indicated action. Hold a side key for its localized description.

The bottom line holds up to 24 characters. Use the keypad or tap a reading and choose **↓ SCRATCHPAD** to insert the displayed value. **CLR** deletes the last character. Hold to clear the line. The scratchpad stays in memory for this session and never changes the location. **BRT / DIM** adjust instrument brightness only.

## Readings

| Label | Meaning in this app |
| --- | --- |
| POS / LAT / LONG | Position / latitude / longitude. |
| GS | Ground speed. Pro shows knots. Tap the value to see km/h and kts together. |
| TRK TRUE / TRK MAG | Direction of movement relative to true / magnetic north. These are not aircraft or phone heading. |
| MAG VAR (EST) | Estimated magnetic variation from Android's magnetic model. East is positive in the true-to-magnetic track calculation. |
| WGS84 ELLIP ALT | Height above the WGS84 ellipsoid, shown in metres and feet. |
| H ACC / V ACC / GS ACC | The source-reported horizontal, vertical and speed accuracy. The app does not relabel these as protection levels. |
| INS | The app's GNSS-initialized horizontal inertial estimate. |
| INS EPU | Estimated Position Uncertainty from the current INS model. Its confidence level is uncalibrated; this is not a validated 95% containment bound, ANP, HFOM or protection-level output. |
| LAST POS Δ | Last pre-correction INS position minus the same-time GNSS position; GNSS uncertainty also contributes to the difference. |
| ΔE (+E) / ΔN (+N) | Signed east / north components of that difference. |
| GNSS AGE / POS Δ AGE | Time since the last GNSS alignment. The INS page shows a separate age for the recorded position difference only when it came from an earlier alignment. |
| ALIGN WAIT / ALIGNED / IN USE | Waiting for a valid GNSS anchor / estimate initialized / INS selected for output. ALIGNED does not mean that the INS source is currently selected. |
| ON / OFF | Feature enabled / disabled, not a declaration of hardware serviceability. |
| UNKNOWN / UNAVAIL / NO DATA | State unknown / resource unavailable / measurement absent. Missing readings are shown as `---` in their usual positions. |
| ATT / ACCEL | Attitude / acceleration. ACCEL is kept distinct from accuracy (ACC). |
| SV USED / SV VISIBLE | Satellites used in a GNSS fix / observed satellites, deduplicated across signals. |
| FULL TRK REQ / HW CONFIRMED | GNSS full-tracking request / whether the hardware reports full tracking. An accepted request alone does not confirm operation. |
| RX / TX | Reception / transmission. LAST TX refers to the bridge's reported last applied source, not simply the phone's currently selected source. |
| BLE / RSSI / MTU | Bluetooth Low Energy / received signal strength indicator / maximum transmission unit. These retain their protocol meanings. |
| DESELECT / RESELECT | Exclude / restore eligibility of the external BLE position while retaining its Bluetooth connection. |
| REPORT AGE / FIX AGE | Time since the report was sent / time since the last transmitted fix was sampled. Only report age remains when the report expires. |
| LSK | Line-select key: the side key beside an action label. |

**POS START / POS STOP** control location collection on Android. **INS ON / INS OFF** turn inertial positioning on or off. **CONNECT / DISCONNECT** start or stop the connection to an iPad or iPhone. The status line shows whether the connection succeeded. **SET** opens settings. **SETUP** opens the setup wizard.

The naming follows established terminology where its meaning matches the data. See [FAA aeronautical contractions](https://www.faa.gov/air_traffic/publications/atpubs/cnt_html/chap2_section_2.html) for GS, TRK, GNSS and INS, and [FAA navigation guidance](https://www.faa.gov/air_traffic/publications/atpubs/AIM/aim0102.html) for EPE/EPU/ANP terminology. [Android Location](https://developer.android.com/reference/android/location/Location) defines the reported position, altitude, speed and accuracy fields. Renaming a display field does not change its calculation or confidence level.
