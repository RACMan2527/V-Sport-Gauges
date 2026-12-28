<a name="guide-v-sport-gauges-user-guide"></a>

# V-Sport Gauges — User Guide

**V-Sport Gauges — Native OBD and Torque Pro** · [Back to README](../README.md) · [Development history](../README.md#the-development-of-v-sport-gauges)

<!-- Keep guide-* anchors permanent when renaming or moving headings. README and guide navigation use these IDs. -->

This guide covers the **features and controls added to the original AA Torque app**, in the order a new user needs them: first-time setup, global settings, gauge configuration, and then the driving and monitoring features. Illustrations are explanatory, source-based reconstructions with example values, not live screenshots. The README contains photographs of the actual vehicle installation.


| Getting started | Driving and monitoring |
| --- | --- |
| [OBD interface and data source](#guide-obd-interface-and-data-source) | [Connection indicators](#guide-connection-indicators) |
| [Installation and file recovery](#guide-first-time-setup-and-documents-folder-access) | [Quick Controls](#guide-quick-controls) |
| [QueenInstaller updates](#guide-queeninstaller-updating-the-application) | [Live Diagnostics](#guide-live-diagnostics-display) |
| [Appearance and global settings](#guide-global-settings-and-appearance) | [Road awareness](#guide-posted-speed-limit-and-limit-delta) |
| [Automatic Android Auto Launch](#guide-automatic-android-auto-launch) | [Trip and tank tracking](#guide-trip-and-fuel-tank-tracking) |
| [Android Auto Test Screen](#guide-android-auto-test-screen) | [Phone battery](#guide-host-android-phone-battery-monitoring) |
| [Gauge configuration](#guide-gauge-configuration) | [APL](#guide-automatic-performance-logging) · [Playback](#guide-apl-performance-playback) |
| [Dashboard navigation](#guide-dashboard-navigation-and-startup) | [Troubleshooting](#guide-troubleshooting) |

<a name="guide-first-time-setup-and-documents-folder-access"></a>

## 1. First-time setup and Documents folder access

V-Sport Gauges has an integrated **Native OBD** interface that reads the vehicle directly through a compatible Bluetooth Classic OBD-II adapter. Install V-Sport Gauges on the host Android phone; Torque Pro is optional.

<a name="guide-obd-interface-and-data-source"></a>

### OBD interface and data source

| Source | When to use it |
| --- | --- |
| **Native OBD (default)** | V-Sport Gauges connects directly to the vehicle using its built-in adapter interface and PID library. Torque Pro does not need to be installed or running. |
| **Torque Pro** | Use the original Torque-based data source and its configured PID definitions. Torque Pro must be installed, configured and connected to the adapter. |

#### Connect using Native OBD

1. Pair the Bluetooth Classic OBD-II adapter in the phone's Android Bluetooth settings.
2. Open V-Sport Gauges on the phone. In the settings menu, select **OBD Interface**.
3. Turn on **Use Native OBD** and select **Choose paired adapter**. Choose the adapter paired in Android settings (for example, the vLinker BM).
4. Grant the Bluetooth/Nearby devices permission if Android requests it. If Torque Pro is still holding the adapter, close Torque Pro.
5. Use **Reconnect adapter** if necessary. With the ECU available, open the dashboard and check that values arrive.

#### Switch or reconnect from Android Auto

Open **Quick Controls → OBD Interface**. **Use Native OBD** selects Native when on and Torque Pro when off. In Native mode, **Reconnect adapter** reconnects the selected adapter; change the paired-adapter selection from the phone. The screen displays connection progress. The source selection is retained when reopening the application.

Only one source is selected at a time. Native mode does not require Torque Pro for data acquisition, PID definitions or adapter communication. Supported existing dashboard selections keep their original identifiers; it is not necessary to recreate those gauges. Some vehicle-specific or Torque-only PIDs may not be available in Native mode. In the PID selector, entries marked **unavailable in Native** cannot be assigned until a reader is available. Use [Live Diagnostics](#guide-live-diagnostics-display) to check the active source and delivery.

<a name="guide-authorize-the-documents-folder"></a>

### Authorize the Documents folder

1. Open **V-Sport Gauges** on the Android phone. If Android requests location permission, respond to the phone's permission prompt.
2. At the **V-Sport Gauges files** prompt, select **Select folder**.
3. In Android's folder picker, select the existing **Documents/V-Sport Gauges** folder—not Documents itself or a subfolder—and grant read/write access.
4. If the app finds a valid **AppState.json**, it recovers the saved application state. If recovery fails, the app reports the problem and preserves the original file.
5. The app checks for **Fuel-Tracker.json** and **Fuel-Up-History.csv**. If a file is missing, the **Missing fuel file** dialog offers **Create if missing**. Use this only when the file truly does not exist; an existing unreadable file must be repaired or restored rather than overwritten.
6. On reinstall, keep the Documents folder and select it again when prompted. The permission must be granted again after an uninstall.

Official state databases additionally require Android **All files access** (Android 11 or later). Grant it during setup or through **Settings → Road Data → Road database storage access**. It is separate from Documents authorization and must be granted again after uninstalling. Declining it does not disable normal gauges or the OSM cache.

Choosing **Later** postpones folder authorization and can prevent persistent file recovery or background fuel tracking until the necessary files are accessible.

<img src="images/storage-and-recovery.svg" alt="B.01 — Storage authorization and recovery" width="1400" height="740" style="max-width:100%;height:auto;">

| Location | Purpose |
| --- | --- |
| `Documents/V-Sport Gauges/Fuel-Tracker.json` | Current tank, daily driving totals, and completed-tank records |
| `Documents/V-Sport Gauges/Fuel-Up-History.csv` | Fuel-up history |
| `Documents/V-Sport Gauges/AppState.json` | All-time peaks, current-day records, gauge sizes, phone battery statistics, captured Android Auto display characteristics, and Auto-Launch preferences and last display state |
| `Documents/V-Sport Gauges/Road Data/road-cache.gz` | Compressed OSM geographic cache |
| `Documents/V-Sport Gauges/Road Data/road-cache-DE.db`, `road-cache-PA.db`, `road-cache-MD.db` | Indexed official state databases |
| `Documents/V-Sport Gauges/Road Data/Road-Database-Status.json` | Acquisition metadata and reference results |
| `Documents/V-Sport Gauges/Exports/` | Exported dashboards |
| `Documents/V-Sport Gauges/Logs/` | Diagnostic logs |
| `Documents/V-Sport Gauges/Performance/` | APL performance CSV recordings |

The fuel tracker also maintains private recovery data. **Do not delete existing files during upgrades or reinstalls.**

<a name="guide-queeninstaller-updating-the-application"></a>

### QueenInstaller — updating the application

QueenInstaller downloads the released V-Sport Gauges APK from the project's GitHub release and checks the package, signing certificate and version before passing the APK to Android's installer. Keep the existing installation and Documents folder; an in-place update does not require uninstalling. Internet access and sufficient free storage on the phone are needed.

<img src="images/queen-installer.svg" alt="A.02 — QueenInstaller update controls" width="1400" height="740" style="max-width:100%;height:auto;">

**On the host Android phone:**

1. Open the three-dot menu in V-Sport Gauges and select **QueenInstaller**.
2. When a newer version is available, select **QueenInstaller** in the availability message to start downloading.
3. If Android requires permission to install apps from V-Sport Gauges, grant it only if you intend to install this downloaded release. Follow the system's Update prompt.
4. Open V-Sport Gauges again after Android completes the update. An update replaces the running application, so an automatic return to the dashboard is not implied.

**Optional hands-free confirmation (phone Test Screen):** Open Android Settings → Accessibility, and enable **Queen Hands-Free Updates** only if you want QueenInstaller to confirm its own validated application update. The service is optional; it is not needed for manual phone updates. It is armed only for the selected update and does not approve unrelated installer prompts. Disable it from Android Accessibility whenever you prefer manual confirmation.

With the service enabled and installation permission granted, open the Android Auto Test Screen, hold the clock to open [Quick Controls](#guide-quick-controls), and select the version button at the bottom. Choose **Install** for a newer release or **Reinstall** for the current release when offered. The app may close during installation; reopen it afterward. Check the version before resuming use. The hands-free procedure has been used on the Samsung S10's Test Screen; the updated app remained present in Android Auto after a phone reboot. Android Auto availability and installation prompts depend on the host and Android's installation policies. Perform updates while parked, and use the phone if necessary.

Do not disable Android security checks solely to install an update. If Android refuses the installation, use [official project releases](https://github.com/RACMan2527/V-Sport-Gauges/releases) and the normal system installation flow. A release that is older than the installed version is not offered through the Quick Controls version checker.

<a name="guide-global-settings-and-appearance"></a>

## 2. Global settings and appearance

<a name="guide-cadillac-theme-and-font"></a>

### Cadillac theme and font

The Cadillac V-Sport theme uses white round-gauge ticks, labels and units; blue horizontal tick marks and frame with white numeric labels; and ice-blue View 1–4 labels with white values and units.

On the Android phone, open **V-Sport Gauges → Settings → Appearance**.

- **Theme → Cadillac V-Sport** selects the Cadillac-named appearance, based on the Audi TT gauge theme.
- **Font → Cadillac Escalade** selects the Cadillac-named font option, based on Volkswagen Thesis.
- The header's **V-Series logo** appears with the Cadillac V-Sport theme. Choosing the font alone does not turn the logo on.

The **Dashboards** group is directly below **Appearance**. Set the number of dashboards in Appearance, then select the desired dashboard in the Dashboards group.

<a name="guide-automatic-android-auto-launch"></a>

### Automatic Android Auto Launch (3.20)

<img src="images/aa-auto-launch.svg" alt="C.05 — Automatic launch settings and connection sequence" width="1400" height="740" style="max-width:100%;height:auto;">

Auto-Launch requests the V-Sport dashboard on the Android Auto display without requiring a manual selection from the Android Auto app launcher. It does not start Android Auto itself, and does not require Torque or ECU data to be available for the launch request.

**Enable or disable on the phone:**

1. Open V-Sport Gauges on the host Android phone. The **Android Auto** section follows **Performance** on the main settings screen.
2. Check **Auto-Launch Gauges**. Directly below it, **Respect Last Display** restores Gauges only if they were last displayed during the previous Android Auto session. It is enabled by default and unavailable while Auto-Launch is off. Changes apply to the next projection connection.
3. Leave the existing V-Sport background monitoring service available. Disconnect Android Auto if already connected, then reconnect to begin a new projection session.

Android Auto initializes normally. V-Sport makes at most one launch attempt per projection connection with no intentional startup delay; Android Auto still needs to initialize.

| Auto-Launch | Respect Last Display | Previous session | Next connection |
|---|---|---|---|
| OFF | — | Any | Android Auto starts normally |
| ON | OFF | Any | Request Gauges |
| ON | ON | Gauges last displayed | Request Gauges |
| ON | ON | Gauges left in background or never opened | Android Auto starts normally |
| ON | ON | No recorded history | Permit the first automatic launch |

Switching to another Android Auto app afterward does not cause repeated automatic takeover. V-Sport remembers its own projected activity, not the identity or layout of another app. A brief background confirmation distinguishes an app switch from the pause that commonly accompanies projection shutdown; a pause not yet confirmed when projection ends retains the last confirmed state.

**Turning it off:** Uncheck **Auto-Launch Gauges** on the main settings screen. This cancels pending launch work; it does not close a dashboard already displayed or disable background monitoring. If a launch request has already been sent, turning the option off cannot retract that completed request. Enabling during an existing connection is intended for the next connection.

**Persistence:** Both preferences and the last known display state are stored locally and included in `Documents/V-Sport Gauges/AppState.json` as `autoLaunchEnabled`, `autoLaunchRespectLastDisplay`, and `autoLaunchLastDisplayed`. The existing automatic AppState journal writes these fields. After reinstalling, authorize the same Documents folder and allow recovery to finish before connecting to Android Auto. Fresh defaults are Auto-Launch OFF and Respect Last Display ON; unknown display history allows the first launch. Older saved launch-delay settings are ignored.

**Compatibility:** Automatic launch supports Android Auto version **18.0.664264-release**. If the host version is unsupported or initialization cannot complete, the attempt stops without repeated retries during that connection. Select V-Sport manually as usual.

<a name="guide-polling-refresh-and-dashboard-exports"></a>

### Polling, refresh, and dashboard exports

<img src="images/polling-refresh.svg" alt="C.02 — Polling versus refresh" width="1400" height="740" style="max-width:100%;height:auto;">

The phone settings group **Gauge refresh interval (ms)** and **PID polling interval (ms)** together under **Performance**, in that order. In Torque mode, **PID Polling** controls the configured request interval (50–500 ms; default 200 ms). **Screen Refresh** controls gauge animation timing (50–500 ms; default 300 ms), not the PID request rate. Both can also be adjusted through Quick Controls.

The dashboard export/import feature preserves configured polling and refresh settings. Exported dashboards are stored under **Documents/V-Sport Gauges/Exports**; import uses Android's document picker. These settings are not duplicated in **AppState.json**.

**Export safety:** Every manual dashboard export requires confirmation before writing `dashboards.pb`. Exporting replaces any existing backup with the current settings. To restore a saved configuration (especially after reinstalling), choose **Cancel** and then **Import dashboards**. Canceling leaves the backup untouched.

<a name="guide-android-auto-test-screen"></a>

### Android Auto Test Screen (3.18)

<img src="images/android-auto-test-screen.svg" alt="F.03 — Captured viewport and scaled preview" width="1400" height="740" style="max-width:100%;height:auto;">

The scaled Test Screen lets you inspect the dashboard on the Android phone using the vehicle's Android Auto display proportions rather than the phone's native display proportions.

1. Connect the phone to Android Auto and open V-Sport Gauges in the vehicle. The app captures the allocated dashboard dimensions, display density, and font scale.
2. On the phone, open V-Sport Gauges and select **Use Android Auto Test Screen** from the three-dot menu.
3. Inspect the dashboard with the captured proportions. The entire dashboard is scaled uniformly to fit the available phone screen, with black margins as needed to preserve its aspect ratio.
4. After enabling this mode, the regular **Preview** control also opens the scaled Test Screen.

The preview uses a default 1280 × 555 layout when no dimensions have been captured. Connect to the vehicle first for proportions based on its actual display characteristics. The preview uses your configured gauges, theme, and typography without changing the vehicle's Android Auto layout.

To return to the original phone preview, select **Reset Test Screen** from the three-dot menu and confirm. This clears the saved display measurements and restores the original preview without resetting gauge settings or records. Android Auto captures new measurements when the dashboard is opened in the vehicle again; select **Use Android Auto Test Screen** to re-enable scaled rendering.

<a name="guide-gauge-configuration"></a>

## 3. Gauge configuration

These instructions cover the gauge settings and indicators added to the original AA Torque application. Other standard AA Torque gauge settings remain available.

<a name="guide-round-gauges"></a>

### Round gauges

<img src="images/round-gauge-anatomy.svg" alt="B.02 — Round gauge anatomy" width="1400" height="740" style="max-width:100%;height:auto;">

A round gauge displays its configured PID from the selected data source, label, units, scale, live numeric value and animated needle. The Cadillac V-Sport round gauge uses programmatically drawn selectable ticks. Other round themes retain their existing artwork and scale behavior.

**Example:** the illustration shows a torque gauge with separate current, daily, and all-time readings. Marker positions follow the configured gauge scale; the example values are illustrative, not live vehicle measurements.

| Indicator | Meaning | Persistence |
| --- | --- | --- |
| **White triangle** | Highest saved all-time reading for the selected PID | Retained across sessions and restarts |
| **Theme-colored triangle** (red in the example) | **Daily maximum** when the round gauge's marker mode is **MAX** | New local calendar day starts a fresh daily record |
| **Cyan triangle** | **Daily minimum** when marker mode is **MIN** | New local calendar day starts a fresh daily record; RPM qualification required |
| **`PEAK: 455`** | Numeric **all-time** maximum, not the live value or daily record | Appears for 15 seconds on load or a new all-time record |

**Important:** A round gauge can show **MAX, MIN, or BOTH** daily markers. The diagram illustrates both colored triangles; the white all-time marker is independent.

<a name="guide-configure-a-round-gauge"></a>

#### Configure a round gauge

1. On the Android phone, open **V-Sport Gauges → Settings → Dashboards**.
2. Open the desired dashboard and select the **left, center or right round gauge**.
3. Select the **PID**. The selector uses the selected OBD provider’s PID library and includes application-owned V-Sport metrics, including [trip and efficiency PIDs](#guide-average-speed-and-rolling-efficiency) and [Speed Limit Delta](#guide-posted-speed-limit-and-limit-delta). Configure **Enabled**, **Show label**, **Label**, **Unit**, **Minimum**, **Maximum**, **Whole numbers**, and **Ticks** as needed.
4. Set **High/low markers** (`maxMarksActive`) to **Off**, **Max**, **Min**, or **Both**. This controls the colored triangle. The marker color is theme-dependent for MAX; MIN is cyan.
5. Set **High/low values** (`maxValuesActive`) independently if you want the separate numeric high/low readout. This is **not** the `PEAK:` all-time label.
6. Enable **Show all-time peak marker** to display the **white triangle** when a saved peak exists.

For Views 1–4, **Minimum** and **Maximum** limit the displayed numeric value without changing the PID reading, statistics or records. The initial range comes from the selected PID.

The **High/low markers** selector is also available for the horizontal gauge. Its daily MIN and MAX markers use the same saved PID records as round gauges.

<a name="guide-saved-all-time-peak-and-the-peak-label"></a>

#### Saved all-time peak and the `PEAK:` label

- All-time values are saved against the complete saved PID identifier and can be shared by gauges using that PID.
- **Show all-time peak marker** controls visibility of the **white triangle**, not whether the app records a peak.
- **All-time peak value** displays the saved value for the PID and lets you **manually enter a replacement**. Entering **0** stores a zero-valued peak (it does **not** delete the saved record). A subsequent higher valid reading can then establish a new maximum.
- When a saved peak is loaded, **`PEAK: <value>`** appears for approximately **15 seconds**.
- When a **new all-time maximum** is reached while the all-time marker is enabled, the `PEAK:` label appears for 15 seconds; a subsequent higher accepted record restarts that period. It is not a continuously displayed live measurement.

<a name="guide-daily-minimum-startup-protection"></a>

#### Daily minimum startup protection

<img src="images/record-markers-and-validation.svg" alt="B.05 — Record markers and minimum validation" width="1400" height="740" style="max-width:100%;height:auto;">

A candidate daily minimum is not accepted immediately. The app qualifies fresh RPM above 300 (and at most 7000), collects subsequent normal polling readings over a fixed five-second window, and then checks fresh RPM again. The final RPM value and source timestamp must differ from the initial check. The lowest accepted intervening sample is recorded only if the checks succeed and the polling session/date remain valid. A confirmed engine-off state blocks new minimum validation.

Daily records are scoped to the **local calendar date** and the PID/conversion. They do not replace the saved all-time maximum.

<a name="guide-daily-record-notification"></a>

#### Daily record notification

Daily MIN/MAX records continue updating with every accepted improvement. The round gauge's unit label blinks for **3 seconds** (half a second visible, half a second hidden) only when the record improves by at least **5% of that gauge's configured range** relative to the last notification baseline, and at least **60 seconds** have passed since that PID/direction last blinked. The first observed record establishes a baseline without blinking. Improvements during cooldown are recorded but do not queue a later notification; a subsequent qualifying record change is needed. MIN and MAX are gated independently, and dashboards sharing a PID/conversion share notification state during the app session. This notification does not alter the live numeric value, needle, daily triangles, or all-time `PEAK:` label.

<a name="guide-selectable-gauge-scales-and-center-zero"></a>

### Selectable gauge scales and Center Zero (3.21–3.22)

<img src="images/selectable-scales.svg" alt="G.01 — Centered and proportional scales" width="1400" height="740" style="max-width:100%;height:auto;">

Open the individual round or horizontal gauge in **Settings → Dashboards**. Under gauge settings, select **Tick count**, **Numeric label count**, and **Center Zero**. Tick counts include both endpoints. Compatible label choices depend on the tick count and range; the app adjusts incompatible combinations. These settings are saved separately for each gauge and included in dashboard export/import.

- **Center Zero checked (default):** for a negative-to-positive range, zero sits at the midpoint. Each half spans its own numeric interval. The needle therefore moves at different angular rates per MPH on an asymmetric scale.
- **Center Zero unchecked:** the scale is proportional across the entire range. For −10 to +20, zero is one-third of the way from minimum to maximum. Regular tick spacing may not place a labeled tick exactly at zero.
- Positive-only and negative-only ranges retain ordinary linear scaling.
- Selectable round scales apply to the Cadillac V-Sport theme. Horizontal scales support the new controls independently of the round theme.

<a name="guide-statistical-modifiers-trend-and-rolling-average"></a>

### Statistical modifiers — Trend and Rolling Average (3.15)

<img src="images/statistical-modifiers.svg" alt="F.01 — Statistical modifiers" width="1400" height="740" style="max-width:100%;height:auto;">

Each gauge can optionally apply a time-based modifier to its selected PID. **Trend** shows the current reading minus the time-weighted mean over the selected time window; **Rolling Average** displays the arithmetic mean of accepted samples in that window. The modifier operates on the reading after the gauge's configured unit conversion, so the result uses those configured units.

1. On the Android phone, open **Settings → Dashboards**, select the dashboard, then open the desired gauge or numeric display.
2. Configure the PID and **Units** first. In **Modifier**, enable **Enable Modifier**.
3. Open **Modifier Type** and choose **Trend** or **Rolling Average**.
4. Set **Time Window (seconds)** to a whole number from **1 to 3600**. The default window is **30 seconds**.
5. Return to the dashboard. Modifier settings are stored with each display and retained by dashboard export/import. Disable **Enable Modifier** to show the normal reading again.

While a statistical modifier's observation window is still filling, the displayed numeric value is **cyan**; it becomes white after the window is established (unless an alarm changes its color). A new observation window can be needed when monitoring starts or resumes. Trend measures deviation from the rolling average, not the original PID's absolute value; Rolling Average reports the mean of readings within its window. The modified display should not be interpreted as an instantaneous ECU measurement.

<a name="guide-horizontal-gauge-one-per-dashboard"></a>

### Horizontal gauge — one per dashboard

<img src="images/horizontal-gauge-anatomy.svg" alt="B.03 — Horizontal gauge anatomy" width="1400" height="740" style="max-width:100%;height:auto;">

The horizontal gauge has its **own configuration on each dashboard**, rather than a global horizontal-gauge setting.

1. On the phone, open **Settings → Dashboards → [dashboard] → Horizontal Gauge**.
2. Select its PID, label, unit, minimum and maximum, and choose whether to show the label, whole numbers and tick marks.
3. Use **Show all-time peak marker** for the **white all-time triangle** on the bar.
4. Set **High/low markers** to **Off**, **Max**, **Min**, or **Both**. The daily MAX triangle uses the theme color and daily MIN uses cyan; the white all-time marker remains independent. The filled portion follows the **current reading**, not the records.
5. The current numeric reading displays the configured unit **without an added space** (for example, `68%`).

<a name="guide-bidirectional-horizontal-gauge-ranges"></a>

#### Bidirectional horizontal gauge ranges (3.16)

<img src="images/bidirectional-gauges.svg" alt="F.02 — Zero-origin horizontal fill" width="1400" height="740" style="max-width:100%;height:auto;">

If the horizontal gauge's **Minimum** is negative and its **Maximum** is positive, the fill starts at **zero** and extends right for positive readings or left for negative readings. With **Center Zero** enabled, zero is a center tick. With Center Zero disabled, the zero origin follows the proportional scale. A range of **0 to 100** retains normal left-to-right fill.

The bar's appearance, tick marks and colored markers are theme/rendering dependent. The diagram is a functional explanation, not a screenshot.

<a name="guide-features-and-on-road-operation"></a>

## 4. Features and on-road operation

<a name="guide-dashboard-navigation-and-startup"></a>

### Dashboard navigation and startup

<img src="images/dashboard-overview.svg" alt="A.01 — Dashboard 1 overview" width="1400" height="900" style="max-width:100%;height:auto;">

The illustration uses an example performance dashboard. Actual values, configured PIDs and title vary by dashboard; the Android Auto navigation bar is illustrative.

<a name="guide-change-dashboards-and-views"></a>

#### Change dashboards and views

<img src="images/views-1-4.svg" alt="B.04 — Views 1–4" width="1400" height="940" style="max-width:100%;height:auto;">

- **Swipe horizontally** across the dashboard to switch between configured dashboards.
- **Rotary/directional inputs** can also change dashboards: left/up and right/down navigate in opposite directions.
- **Vertical swipe** or the supported **center/select button** toggles the alternate chart view.
- Dashboard titles, round gauges, four smaller display fields and horizontal gauge are configured for each dashboard on the phone.
- The **clock, direction and elevation field** remain part of the dashboard header while ECU data is being connected. The **V-Series logo** also remains visible during connection when Cadillac V-Sport is selected; it is hidden for other themes. A connection-state/title change should not require the entire layout to move.

The precise vehicle rotary mappings can vary by Android Auto receiver; the list above describes the events handled by the app code.

<a name="guide-clock-travel-direction-and-startup"></a>

#### Clock, travel direction, and startup

- The **clock** comes from the phone, not an ECU PID.
- **Travel direction** is derived from phone GPS movement; when a fresh direction is unavailable, the last known direction is retained.
- Engine data requires the selected [OBD data source](#guide-obd-interface-and-data-source), a working OBD connection, and an available PID. The gauges may wait for ECU data while the header remains visible.
- The app considers the ECU **connected** after receiving a qualifying nonzero reading; a zero-only stream may still display as waiting. That status rule does not mean every legitimate zero value is invalid.

For automatic dashboard startup, see [Automatic Android Auto Launch](#guide-automatic-android-auto-launch). Manual dashboard selection remains available.

<a name="guide-posted-speed-limit-and-limit-delta"></a>

### Posted speed limit and Limit Delta

<img src="images/road-awareness.svg" alt="G.02 — Road awareness header and speed comparison" width="1400" height="740" style="max-width:100%;height:auto;">

The posted-speed sign uses phone GPS independently of OBD speed. It matches enabled, ready official state databases and OSM road geometry obtained using Overpass. Both use the same qualified GPS fix and available bearing, with parallel lookup workers. Where state coverage overlaps, eligible state matches are evaluated independently; conflicting state limits can leave OSM as fallback. No speed is invented for an untagged road.

<a name="guide-road-source-comparison"></a>

#### Road-source comparison

<img src="images/road-source-comparison.svg" alt="G.05 — Speed-limit source indicators and disagreement buffer" width="1400" height="740" style="max-width:100%;height:auto;">

| Appearance | Meaning |
| --- | --- |
| White, black inset | Comparable official state and OSM limits agree |
| White, ice-blue inset | OSM supplied the selected limit |
| White, lavender inset | Official state database supplied the selected limit without confirmed agreement |
| White, dashed gray inset | Assumed limit (when enabled and eligible) |
| White with black `--` | Unknown limit, uncertain match or unavailable GPS |
| Yellow with black `!` | No usable limit, qualified position outside cached coverage, and failed OSM download after loading ends |

Both sources must independently match and their snapped positions must be within 8 meters, with unoriented headings within 25 degrees, to compare. If rounded MPH differs, the lower limit is selected; equal limits favor the state. Non-comparable geometry favors state without counting disagreement. These checks reduce cross-road comparisons but do not prove both refer to the same carriageway.

The **disagreement buffer** delays classification of a persistent disagreement in the lookup statistics, not the lower-limit choice or the selected-source border. The same state and conflicting MPH pair must persist for both five seconds and 300 feet (91.44 meters) of qualified travel. Standing still cannot accumulate that distance. Agreement, loss of comparable sources, a changed pair/state, GPS continuity loss or a new session resets the buffer. Pending samples are excluded from the comparable-source agreement statistic in the lookup logs. Normal match confirmation still applies to changes in MPH.

Interchanges, parallel roads, poor GPS accuracy, missing tags and coverage gaps may prevent a unique match. A previously confirmed numerical limit can be retained briefly (up to five seconds) during uncertainty.

When a confirmed limit changes from one valid value to another, the sign pulses for **15 seconds** using the shared header animation (1.6-second period, 30–100% opacity). A subsequent confirmed change restarts the period. Initial acquisition, unchanged MPH and border-only changes do not initiate a pulse.

The overspeed tone and current-speed display use the same speed thresholds. For a 55 MPH limit and a 5 MPH allowance, the display appears and the tone sounds at 60 MPH. The tone does not repeat and the display remains active through decreases to 55 MPH; a speed below 55 MPH clears the excursion and rearms the tone. A confirmed limit change updates the thresholds without starting a new excursion while vehicle speed remains at or above the new limit. If a higher limit is above vehicle speed, the excursion ends; if a lower limit makes a previously unalerted speed reach the allowance, a new excursion starts. Temporary unavailable speeds hide the overlay without rearming the tone. Sound and current-speed display preferences remain independent.

<a name="guide-limit-delta"></a>

#### Limit Delta gauge

To add a Limit Delta gauge, select **V-Sport — Speed Limit Delta** in the PID selector. The application uses validated OBD vehicle speed (PID 010D) minus the confirmed posted limit; GPS speed is not substituted for OBD speed. For example, 48 MPH in a 45 MPH zone gives +3 MPH. Negative values indicate travel below the mapped limit. Choose a useful range such as −10 to +25 MPH; a zero-crossing scale can use Center Zero. If the necessary reading is unavailable, do not interpret the display as a zero difference.

**Always obey actual road signs and conditions.** Map data can be missing, stale or incorrect, including temporary and conditional restrictions.

<a name="guide-elevation-and-gps-quality"></a>

#### Elevation and GPS quality

The header displays elevation in feet above mean sea level (MSL), derived from GPS NMEA GGA data rather than raw ellipsoid altitude. A five-second rolling average requires at least three distinct qualified fixes. Vertical accuracy must be within 10 meters, and position and NMEA data must be fresh and time-aligned. The last averaged elevation is retained for up to 15 seconds after its newest qualified fix during temporary data interruptions. The field shows `--′` when no qualified average is available or the retained value expires; a 100-foot display threshold is not applied in this version. Direction, elevation and speed-limit matching share the phone's GPS feed. GPS quality is logged periodically and when horizontal accuracy becomes degraded or recovers.

<a name="guide-road-data-settings"></a>

#### Road Data settings

<img src="images/road-data-settings.svg" alt="G.06 — Road Data settings and reference results" width="1400" height="740" style="max-width:100%;height:auto;">

On the host phone, open **V-Sport Gauges → Settings → Road Data**.

1. Confirm **Road database storage access** is granted and the Documents folder is authorized.
2. Enable desired states: **Delaware (DelDOT)**, **Pennsylvania (PennDOT)** and **Maryland (MDOT SHA)**. Delaware is enabled by default; Pennsylvania and Maryland are opt-in.
3. **Automatic updates** defaults to on. **Update interval** offers 1, 3, 7, 14 or 30 days (default 7). A routine update of a valid state database becomes eligible after the interval and ten minutes of driving in projection. Missing/invalid databases do not require driving. Downloads require validated internet and both storage permissions.
4. Tap **Update Delaware now**, **Update Pennsylvania now** or **Update Maryland now** for a manual refresh of an enabled state. Downloads are serialized on a background worker. A disabled state retains its local file but is not matched.
5. Inspect state status: phase, fetched/total records, skipped/missing geometry, file size, free space, checked/downloaded/content-change dates and elapsed time. At least 1 GiB of free space is required to start acquisition.

The shared header icon pulses ice blue during acquisition; green indicates success and red failure for 15 seconds. Ordinary local lookup does not display this icon. A failed update preserves the previous valid file.

| State | Reference latitude, longitude | Baseline MPH |
| --- | --- | ---: |
| Delaware | 38.607842, -75.063681 | 50 |
| Pennsylvania | 39.873944, -75.567846 | 45 |
| Maryland | 38.333119, -75.093288 | 35 |

A reference check is diagnostic, not a statewide coverage guarantee or database publication gate. Pennsylvania's baseline was observed in Street View; Maryland's is from the official source, not independent sign confirmation. **Reference passed** means the local result matches the configured baseline. Settings also shows OSM limit, status, timestamp, selected MPH, comparison reason and available record-update metadata. Unknown dates do not prove staleness, and a record date is not necessarily the date a speed limit changed. OSM reference results can be reused for 24 hours and retained with an offline/failure status.

Enabled states, automatic updates and interval are included in dashboard export/import, not archives, metadata or Android permissions. Older exports without a state choice leave the existing choice unchanged.

<a name="guide-offline-road-archive"></a>

#### Offline road archive

<img src="images/road-cache-storage.svg" alt="G.03 — Road cache storage and recovery" width="1400" height="740" style="max-width:100%;height:auto;">

The authorized **Documents/V-Sport Gauges/Road Data/** folder contains the compressed OSM archive, indexed state SQLite databases and acquisition metadata. OSM also maintains a private atomic copy. A usable legacy root-level OSM archive may be recovered and copied forward; the original is retained.

OSM coverage older than 24 hours is due for refresh but usable until replaced or evicted (capacity: 24 areas and two million coordinate points). State files remain usable until a validated replacement succeeds. The importer checks source counts and IDs, retrieves bounded geometry batches, rechecks missing geometry and validates/indexes a staged database before replacement. Integrity checks do not guarantee that all posted limits are current.

New downloads require internet; usable local coverage works offline. Reinstalling requires the same Documents folder and All files access for state files. Missing or inaccessible archives do not prevent ordinary gauges from operating.

For FolderSync, optionally exclude `road-cache.gz`, `road-cache-DE.db`, `road-cache-PA.db` and `road-cache-MD.db` from routine transfers. Keep `Road-Database-Status.json` and logs synchronized for diagnostic verification. Exclusions do not delete local files; copy archives separately for analysis or backup.

<a name="guide-quick-controls"></a>

### Quick Controls

<img src="images/quick-controls-illustrated.svg" alt="C.01 — Quick Controls" width="1400" height="740" style="max-width:100%;height:auto;">

Press the rotary controller to open Quick Controls, rotate clockwise to move down or counterclockwise to move up in every Quick Controls menu and submenu, and press to select. Entering a menu starts at its first selectable option; returning to the Quick Controls main menu highlights Close Menu at the bottom for immediate exit. Dashboard rotation and slider adjustment retain their existing direction. In the test screen, hold the clock for three seconds to open the same menu, then tap items. The previous logo and round-gauge long holds are no longer assigned.

To choose Native OBD or Torque Pro, open **OBD Interface** in Quick Controls. See [OBD interface and data source](#guide-obd-interface-and-data-source) for the phone-side adapter selection.

<img src="images/quick-controls-submenus.svg" alt="C.01a — Quick Controls configuration submenus" width="1400" height="900" style="max-width:100%;height:auto;">

<a name="guide-polling-refresh-controls"></a>

#### Polling and refresh controls

**Polling & Refresh → PID Polling** opens the existing 50–500 ms polling slider (default 200 ms). It controls the request interval, not necessarily the measured per-PID update rate.

**Polling & Refresh → Screen Refresh** opens the existing 50–500 ms gauge animation slider (default 300 ms). It changes needle transition timing, not ECU polling. SAVE retains a value and CANCEL restores the previous one.

<img src="images/polling-refresh-controls.svg" alt="C.02a — Polling and refresh sliders" width="1400" height="740" style="max-width:100%;height:auto;">

<a name="guide-gauge-fonts-and-sizes"></a>

#### Gauge fonts and sizes

**Gauge Sizes → Gauge Fonts** provides Round Font (10sp/15sp/20sp), Round Tick Offset (-25dp to +25dp relative to the theme), Horizontal Font (16sp/20sp/24sp), and View 1–4 Font (Low/Medium/High). Medium is the default for the font controls. Changes are global, persist across restarts, and are included in AppState.json recovery.

**Gauge Sizes** selects all round gauges or the center gauge. The three modes are all normal (100%), center enlarged (110%), and all enlarged (110%). When all three round gauges enlarge, the side gauges move outward and Views 1–4 are centered within the remaining space. The horizontal gauge is not scaled.

<a name="guide-reset-records"></a>

#### Reset records

**Reset Records** opens **Reset TRIP 3**, **Reset MIN/MAX**, and **Back**. **Reset TRIP 3** opens a CONFIRM/CANCEL screen to clear Trip 3 totals. **Reset MIN/MAX** opens **Reset Daily MAX**, **Reset Daily MIN**, **Reset Both**, and **Back**; each daily selection has its own CONFIRM/CANCEL screen. Daily resets apply across dashboards sharing PID identities and do not affect saved all-time peaks.

**Live Diagnostics** displays connection, runtime, data-stream, polling-effectiveness and PID-health measurements, with a road-source breakdown. **Battery Stats** shows host-phone discharge and charge state; **Fuel Summary Preview** shows the current tank without resetting it; **APL** opens the recorder's status and playback controls.

<a name="guide-version-footer"></a>

#### Version and update controls

The bottom row contains two independent selections: **Close Menu** and **Ver x.y.z**. The version field shows an available release in green, or the current version in ice blue. Select it to check again or open QueenInstaller; a current release can be reinstalled after explicit selection. See [QueenInstaller](#guide-queeninstaller-updating-the-application). Titles are centered ice blue with a thin separator; only the charcoal menu rows and highlighted choices are actions.

Ordinary Quick Controls pages close after five seconds without interaction. Live Diagnostics, Battery Stats, APL pages and QueenInstaller remain open until explicitly dismissed. A timeout cancels unconfirmed resets and unsaved slider adjustments.

<a name="guide-exporting-and-importing-pid-polling-settings"></a>

#### Exporting and importing PID polling settings

Settings export includes the manually selected **PID Polling Interval** as well as gauge animation settings. Import restores the saved polling interval and applies it to active polling. Older exports without this setting use the 200 ms default. The polling slider reflects the restored value after import.

<a name="guide-live-diagnostics-display"></a>

### Live Diagnostics display

<img src="images/live-diagnostics-illustrated.svg" alt="C.03 — Live Diagnostics" width="1400" height="740" style="max-width:100%;height:auto;">

Select **Live Diagnostics** from Quick Controls. The centered panel leaves the surrounding dashboard visible, with a boxed status-card layout and source-specific Native OBD or Torque indicators. Its values refresh approximately once per second while the panel is open. The illustration shows the Torque source. When Native is selected, the top card is labeled **NATIVE PID ACQUISITION** instead of **TORQUE ACQUISITION**.

| Display | What it reports |
| --- | --- |
| **ECU status / Engine Run Time / Adapter Errors** | Current connection state, the Native OBD or Torque engine-runtime reading when available, and reported adapter errors. Native OBD shows adapter response metrics instead of Torque-only errors. A blank runtime means no usable runtime evidence; it is not an estimated running time. |
| **Active PIDs** | Number of distinct PIDs requested within the health measurement window. |
| **V-Sport Reads (PID/s)** | Rate of PID values returned by the selected source across V-Sport acquisition owners over the recent ten-second window. In Native OBD mode this is the adapter-read stream; in Torque mode it is the Torque API stream. Returned cached or invalid values can contribute; failed or incomplete batches do not. It is not a measure of fresh ECU updates. |
| **Torque Peak Rate (PID/s)** | In Torque mode, mean of Torque's reported maximum PID read rates over the recent ten-second measurement window. It is not the V-Sport read rate or individual request latency. |
| **PID response status / Avg Torque IPC** | Responding PIDs out of active PIDs, with average request response time. The label changes to Avg Adapter Response in Native OBD mode. |
| **Fuel Flow** | The current Native OBD fuel flow in US gallons/hour and liters/hour, with its source (ECU-reported or MAF-estimated). A dash means no fresh rate is available. |
| **Polling Effectiveness** | Timing balance is available after one qualified measurement window: ice blue is the overlapping request/source interval, green is spare timing headroom, yellow is request interval over the observed source interval. Comparative capture and Learning/Optimal/Too fast/Too slow are separate. |
| **Set / Actual avg / Recommended / Source avg** | Configured interval, observed average request interval, measured recommended setting when enough evidence exists, and observed source update interval. |
| **PID Health** | Count and share of active PIDs in each status: Responding, Awaiting data, Source stopped, Invalid, Missing and Unresponsive. |
| **Road Data** | Full stacked bar of fresh limits supplied during the road session: green = agreement, ice blue = OSM, lavender = state database, gray = assumed. Right-hand value is the green share of those observations. |

A dash and empty track indicate unavailable statistics or a reference still being learned, not zero. Conditional probes are evaluated when requested; their intentional idle time is not a communication fault. Repeated usable readings are not necessarily bad. The normalized health view prevents a fast or frequently requested PID from dominating the health of slower sources.

Polling Effectiveness is advisory: the signed headroom is the observed source interval minus the actual request interval for the same PID. It is not a percentage of ECU updates captured. Comparative capture uses the best observed rate for the same advancing PID across at least two manually selected settings. Neither measurement changes settings or triggers recovery. Allow a measurement window after changing the target in **Quick Controls → Polling & Refresh → PID Polling**. Screen refresh controls animation only. Engine Run Time uses a dedicated diagnostic probe when the live panel is open on the vehicle display.

**Road Data** counts each completed qualified GPS fix that supplies a fresh confirmed or eligible assumed limit once. Unknown, retained and not-yet-confirmed readings are excluded. The four segments make up the entire counted population; the percentage at right is the share that both comparable providers agreed on. It is not a measure of all roads or driving time. See [Posted speed limit and Limit Delta](#guide-posted-speed-limit-and-limit-delta) for source selection.

The app version appears in the Quick Controls footer rather than on this diagnostic screen.

<a name="guide-torque-session-trips-and-v-sport-daily-statistics"></a>

### Session trips and V-Sport daily statistics

<img src="images/trip-fuel-accounting.svg" alt="E.01 — Shared trip and fuel accounting" width="1400" height="740" style="max-width:100%;height:auto;">

The existing **Trip Distance, Trip Time, and Trip MPG** gauge selections display session data from the selected source. In Torque mode, these represent Torque's own trip session; Native mode uses V-Sport's own session readings. To show totals accumulated throughout the local calendar day, configure another dashboard with the **V-Sport daily** PIDs from the same gauge PID selector. These are app-generated readings, not additional ECU requests.

Daily Distance and Daily Drive Time accumulate accepted trip-distance and trip-time changes across sessions in the original gauge units: kilometers (km) and seconds (s). To display miles or minutes, use the same gauge conversion formulas as for Torque's original trip PIDs (distance: `a * 0.621371192`; time: `a / 60`). Daily Fuel Used accumulates accepted fuel increments, in Torque mode preferably from verified cumulative fuel PID `FF1271` (liters converted to US gallons). Daily MPG divides fuel-paired distance by accepted gallons, not an average of individual trip MPG readings. Distance without defensible fuel allocation does not inflate MPG. The daily counters reset at midnight according to the phone's local date. They are separate from the tank totals and do not reset when a refill is detected. Both daily and tank totals are saved in `Fuel-Tracker.json`.

<a name="guide-trip-3-manually-resettable-trip-totals"></a>

### Trip 3 — manually resettable trip totals

<img src="images/trip-3-dashboard.svg" alt="E.02 — Example Trip 3 dashboard" width="1400" height="740" style="max-width:100%;height:auto;">

Trip 3 is separate from the selected source's session trip readings and V-Sport's midnight-reset daily totals. Select **Trip 3 Distance (km)**, **Trip 3 Drive Time (s)**, **Trip 3 MPG**, **Trip 3 Fuel Used (gal)**, or **Trip 3 Average Speed (mph)** in a gauge's PID selector. Trip 3 retains its accumulated totals across driving sessions and midnight boundaries. The fuel-used reading comes from the existing Trip 3 gallons total in `Fuel-Tracker.json`; Trip 3 MPG is calculated from accumulated paired distance and fuel used. To show miles or minutes, use the gauge conversions `a * 0.621371192` and `a / 60`, respectively.

To reset Trip 3, open **Quick Controls → Reset Records → Reset TRIP 3** and choose **CONFIRM** to clear the totals or **CANCEL** to keep them. The previous three-second hold on a Trip 3 numeric display is no longer assigned. Reset clears Trip 3 distance, driving time, fuel used, and MPG and records a new start time. This reset is independent of the daily MIN/MAX reset in Quick Controls.

<a name="guide-average-speed-and-rolling-efficiency"></a>

### Average speed and rolling efficiency

<img src="images/trip-efficiency.svg" alt="G.04 — Accumulated and rolling trip metrics" width="1400" height="740" style="max-width:100%;height:auto;">

Select these application-owned metrics from the normal gauge PID selector. They reuse the existing fuel/trip accounting, rather than requesting additional ECU data.

| PID selector label (V-Sport) | Identifier | Calculation and scope |
|---|---|---|
| Daily Average Speed | `vs_VS_DAILY_AVG_SPEED` | Daily accumulated miles ÷ daily accumulated hours; resets at local midnight |
| Trip 3 Average Speed | `vs_VS_TRIP3_AVG_SPEED` | Trip 3 miles ÷ Trip 3 hours; resets with Trip 3 |
| Tank Average Speed | `vs_VS_TANK_AVG_SPEED` | Current tank miles ÷ tank hours; resets on confirmed refill |
| Rolling MPG (60s) | `vs_VS_ROLLING_MPG` | Distance traveled ÷ fuel consumed over the latest qualified window, up to 60 seconds |
| Trip 3 Efficiency Delta | `vs_VS_TRIP3_MPG_DELTA` | Rolling MPG minus accumulated Trip 3 MPG |

Average speeds are already in MPH; do not apply the kilometers-to-miles conversion. Before accumulated drive time is available they return zero. The rolling economy uses accepted cumulative fuel and distance, not an arithmetic average of instantaneous MPG. The window progressively fills up to 60 seconds. A fresh stationary observation allows an unchanged distance counter while valid cumulative fuel continues to arrive; existing OBD speed takes priority, with precise fresh GPS speed as a fallback. Confirmed stationary startup can show zero. Missing or invalid data shows unavailable; gaps longer than ten seconds and counter resets can restart the window. Efficiency Delta also requires a valid Trip 3 MPG. A positive delta indicates better recent economy than the accumulated trip; a negative delta indicates worse. Example: rolling 22 MPG minus Trip 3 19 MPG gives +3 MPG.

<a name="guide-trip-and-fuel-tank-tracking"></a>

### Trip and fuel tank tracking

<img src="images/refill-detection.svg" alt="E.03 — Refill detection" width="1400" height="740" style="max-width:100%;height:auto;">

Tank tracking uses accepted distance, drive time and fuel information from the selected source. In Torque mode, the app uses **trip distance (FF1204), trip time (FF1266), and verified cumulative fuel (FF1271)**. Until the direct counter is established, the tracker may use the legacy distance/MPG method (FF1205); after establishment, missing direct fuel does not silently switch back. In Native mode, V-Sport obtains the session readings through its own OBD interface. Fuel level (012F) gates refill detection only.

Valid trip information is accumulated across driving sessions. Background monitoring can continue when Android Auto is not showing the gauges. While the vehicle is parked and the ECU is disconnected, the service can remain ready; new driving information requires an available selected source and ECU data.

After a confirmed refill, the completed tank is retained in the history and a **LAST TANK** summary can appear with accumulated miles, driving time, and MPG. Select **OK** to dismiss it. For an interim view of the current tank, use **Quick Controls → Fuel Summary Preview**. Previewing does not complete or reset a tank.

<a name="guide-fuel-summary-preview"></a>

#### Fuel Summary Preview and remote starts

<img src="images/fuel-summary-preview.svg" alt="E.03a — Current tank preview" width="1400" height="740" style="max-width:100%;height:auto;">

The preview includes Tank MPG, Distance, Fuel Consumed, Driving Time and remote-start summary fields. The **Disable Remote Start Popup** checkbox controls the completion notification (enabled by default); the preference is saved in AppState.json. When a remote-start estimate is recorded, it is included in the tank, daily and Trip 3 fuel totals. The notification reports the estimated duration and fuel added. These are calculated estimates rather than direct injector measurements; disabling the notification does not disable accounting or reset accumulated fuel.

The refill detector requires a rise of at least 25 percentage points above the persisted baseline and at least five valid distinct updates. An observed engine OFF-to-running transition enables the early acceptance path; otherwise a 60-second stability window is required. A further rise greater than 0.5 percentage point restarts that window. Small top-ups may not reach the threshold.

<a name="guide-background-performance-recording"></a>

### Background performance recording

<img src="images/background-monitoring.svg" alt="E.04 — Background monitoring" width="1400" height="740" style="max-width:100%;height:auto;">

**Dashboard 1** is the source for background performance monitoring. The app uses the PIDs configured in its three round gauges, four smaller displays, and horizontal gauge, where enabled. It does not switch background monitoring to whichever dashboard was last viewed.

When V-Sport Gauges is not visible—for example, while Android Auto shows Maps, or when the gauge screen was never opened during the drive—the existing background service can poll those Dashboard 1 PIDs when the selected OBD source is available and the ECU is connected. Opening the gauge dashboard gives normal foreground polling priority; leaving it allows background performance polling to resume. Performance PID polling stops while the ECU is disconnected, while the existing connection checks remain active.

Accepted readings can update **daily MAX**, **daily MIN** (subject to the existing five-second RPM validation), and **all-time PEAK** records. All-time PEAK recording does not require the white peak marker to be visible. The saved records are available when the gauges are displayed again. The usual PID configuration, validity checks, and local-day record rules still apply.

PID availability recovery requests source refresh without explicitly stopping and restarting the background performance poller. Background polling start/stop events include lifecycle reasons in the diagnostic log.

This feature does not require opening Dashboard 1 before a drive, provided the background service has already been activated and its required file access is available. It does not change fuel and trip accumulation or phone battery monitoring.

<a name="guide-host-android-phone-battery-monitoring"></a>

### Host Android phone battery monitoring

<img src="images/battery-stats-illustrated.svg" alt="E.05 — Phone Battery Stats" width="1400" height="740" style="max-width:100%;height:auto;">

**Battery Stats monitors the Android phone running V-Sport Gauges, not the Escalade's 12-volt battery.**

Open **Quick Controls → Battery Stats** to see **Battery Level**, **Charging**, **Start / Duration**, **Starting Battery**, **Battery Consumed**, **Discharge Rate**, and **Est. Time to 20%**.

Battery consumption is measured when the phone is not charging and its level has not increased. A measurement qualifies after at least four hours. The current implementation requires ECU disconnection during off-time sampling. A qualifying cycle can continue across service restarts; a version change resets the active baseline. The last qualified result remains available. Battery Level alone has a graphical bar: green above 40%, yellow from 21–40%, red at 20% or below. The discharge-rate value is green at or below 0.50%/hour, red above that target, and muted when unavailable. The label is ice blue. Remaining time is formatted as days, hours and minutes. The remaining-time figure is an estimate based on the observed discharge rate, not a guaranteed runtime.

<a name="guide-automatic-performance-logging"></a>

### Automatic Performance Logging (3.19)

<img src="images/apl-controls.svg" alt="D.01 — APL controls" width="1400" height="740" style="max-width:100%;height:auto;">

APL is enabled by default. After a real event is successfully saved, its green header icon fades continuously until APL is selected in Quick Controls. The unread indication survives ignition and app restarts; test files do not activate it. Active recording and higher-priority header indicators retain their normal appearance. Open **Quick Controls → APL** to toggle it or inspect status, qualified buffer percentage, valid PID count, recording frequency, acquisition mode and supplemental request rate. Qualified buffer is the percentage of the required 50 rows that contain usable readings from all ten PIDs; raw buffer fullness is not displayed. The graphical qualified buffer bar appears immediately below its percentage, above the other status metrics, with a visible gray track. It is yellow below 100%, green at 100%, and gray with a dash when unavailable, disabled or in standby. A valid cached reading within its own age limit qualifies. The first-ready test requires a complete qualified window and current usable data from all ten PIDs; ordinary event triggering retains the three-PID readiness rule.

<a name="guide-apl-recording-stats"></a>

#### Recording Stats

<img src="images/apl-recording-stats.svg" alt="D.01a — Recording Stats" width="1400" height="740" style="max-width:100%;height:auto;">

**Recording Stats** shows current event duration, saved-recording count, last save date/time, last recording duration (including pre-trigger capture) and last recording sample count. Finalized non-test CSVs in Performance are authoritative; the APL-Recording-Stats.json cache is rebuilt on startup, refreshed when this menu opens and after a successful save. Counts survive engine shutdown, ECU disconnect and app restarts. If storage is temporarily unavailable, the last known count is marked cached; an unknown count is shown as a dash. Test and partial files are excluded. Both this screen and Live PID Diagnostics update while open.

<a name="guide-apl-performance-playback"></a>

#### Performance Playback

**Performance Playback** (3.24.5) is available from Quick Controls → APL → Performance Playback while stationary. Select a finalized non-test recording. Playback begins at the first saved row and progresses using original relative timestamps. The final frame is identified as COMPLETE; choose Replay or Back to continue. The trigger is at zero; negative time is pre-trigger. The default view has five color-coded numeric readouts above three aligned graph bands (HP/torque, RPM/speed, stepped gear), with a shared signed time axis. The bottom includes Play/Pause/Replay, elapsed time/speed (select to cycle 0.5×/1×/2×), Back, restart, scrub track and skip to end. Playback defaults to scrub focus: rotate clockwise to advance or counterclockwise to rewind one recorded sample per detent (automatically pauses); press center to play/pause. Use the four directional knob presses to move the highlight between the transport controls, scrub track and title; rotate to cycle controls when a control other than the scrub track is focused. Return to the scrub track to resume rotary scrubbing. Directional navigation is confined to playback and requires Android Auto to deliver those key events to the app. Select the APL PLAYBACK title to toggle individual PIDs, restore the default layout or enable optional peak markers. Usable cached readings are plotted normally; invalid or expired readings create gaps. Optional peak triangles identify the maximum VALID values revealed so far. Playback stops if stationary evidence is lost. The normal rolling graph fills the available dashboard content area and uses a fixed 22-second scrolling viewport; playback is independent of live polling and records.

<img src="images/apl-performance-playback.svg" alt="D.01b — APL Performance Playback" width="1400" height="740" style="max-width:100%;height:auto;">

<a name="guide-apl-live-pids"></a>

#### Live PID Diagnostics

<img src="images/apl-live-pids.svg" alt="D.02 — Live PID values" width="1400" height="740" style="max-width:100%;height:auto;">

**Live PID Diagnostics** shows the fixed ten-PID inventory: horsepower, torque, RPM, OBD vehicle speed, gear, accelerator pedal, throttle, engine load, timing advance and oil pressure. Values use the selected data source; consult the PID definition for units. Quality, source age and observed cadence help distinguish current values from cached, missing, expired or suspect data. The recorder's 5 Hz target does not imply that all ten ECU values update at 5 Hz.

<a name="guide-apl-event-timeline"></a>

#### Event recording and timeline

<img src="images/apl-timeline.svg" alt="D.03 — Event timeline" width="1400" height="740" style="max-width:100%;height:auto;">

APL maintains a 50-row rolling buffer at a 200 ms recording target (approximately ten seconds). To arm, the buffer must span at least 9.5 seconds and the RPM, pedal and load inputs must have verified metadata and acceptable freshness. Optional telemetry need not all be fresh. A trigger requires RPM above 300, pedal at least 60%, load at least 75%, and distinct source timestamps corroborating the condition over at least 400 ms. Release requires RPM at most 300, pedal below 35%, or load below 50%, corroborated for at least one second; five seconds of post-event capture follows. Renewed qualifying acceleration may extend the event. Active recording is capped at 120 seconds and total rows at 660.

<img src="images/apl-readiness-storage.svg" alt="D.04 — Readiness and storage" width="1400" height="740" style="max-width:100%;height:auto;">

APL runs independently of the visible dashboard and reuses existing PID samples where possible. Supplemental acquisition adapts to source cadence; a polling guard reduces or suspends supplemental requests if gauge performance deteriorates. APL requires enabled status, authorized storage, ECU connection and a confirmed running engine. A brief readiness display grace period reduces indicator flicker without relaxing trigger qualification. Stopping clears the rolling buffer; an in-progress event is submitted with its end reason.

Completed events are written asynchronously to `Documents/V-Sport Gauges/Performance/APL-<timestamp>-<id>.csv`. Each row includes local time, relative milliseconds, session, end reason, and raw value, quality, source token, age and age limit for each PID. Use relative time zero to align the trigger across recordings. Missing or expired values must not be interpreted as fresh measurements.

<a name="guide-persistent-diagnostic-logs"></a>

### Persistent diagnostic logs

<img src="images/diagnostic-logging.svg" alt="F.04 — Daily log continuity" width="1400" height="740" style="max-width:100%;height:auto;">

V-Sport Gauges automatically writes diagnostic logs to **Documents/V-Sport Gauges/Logs** on the host Android phone. Logging starts when the application starts; it does not wait for the folder-selection prompt. Android 10 and later uses the system media storage service for log files.

Events use the phone's **local time**. Daily filenames resemble `V-Sport-Gauges-20261117.log`; the next event after a date change starts the new day's log. The logger retains one established filename per version, date and selected path. A new version may create a numbered filename (for example `V-Sport-Gauges-20261129 (1).log`), and subsequent sessions of that version continue that filename rather than reverting to the base file. When authorization changes without a path change, the logger resolves the established name. Retention covers eight distinct log dates; there is no 5 MB rollover.

Logs capture connection events, PID issues, daily MIN/MAX and all-time PEAK changes, selected settings changes, and battery observations. Writing occurs off the PID polling thread.

<a name="guide-data-quality-and-calculated-power"></a>

### Data quality and calculated power

- PID validation uses the selected source's PID metadata bounds when available (one native unit tolerance), timestamps and finite-value checks. A separate display-level filter also rejects certain shutdown sentinels and implausible readings associated with the configured maximum. These are distinct checks.
- Negative readings are **allowed** for PIDs that legitimately produce them. The visual gauge may clamp a reading to the dial minimum without changing the underlying value.
- This is a **plausibility filter**, not a guarantee that every ECU/adapter error is detected.
- The Native PID library and custom Torque Pro definitions can supply calculated **horsepower and torque**. These are **ECU-based estimates**, not dynamometer measurements. Verify the PID definition, units and formula for your vehicle.

<a name="guide-troubleshooting"></a>

## 5. Troubleshooting

<img src="images/troubleshooting-illustrated.svg" alt="F.05 — Troubleshooting and recovery" width="1400" height="740" style="max-width:100%;height:auto;">

| Symptom | Check |
| --- | --- |
| Test Screen proportions differ from the vehicle | Connect to Android Auto and open V-Sport Gauges to capture the vehicle's display characteristics, then reopen the scaled Test Screen |
| Gauge stays empty or waiting | Selected OBD source, adapter connection, ECU status, and PID availability |
| Native adapter does not connect | Confirm Bluetooth pairing and Nearby devices permission, close Torque Pro if it holds the adapter, choose the paired adapter in **OBD Interface**, then select **Reconnect adapter** |
| PID marked unavailable in Native | Select a supported Native PID, or use Torque Pro with the appropriate configured PID |
| White peak triangle missing | The gauge's **Show all-time peak marker** option and whether a saved value exists |
| `PEAK:` number disappears after startup | Expected: a loaded all-time peak is shown for approximately three seconds |
| Red/cyan marker absent | Round-gauge **High/low markers** mode; daily record may not yet exist |
| Daily MIN not updating | Two qualifying RPM readings **above 300**, five seconds apart |
| Peak marker unexpectedly at end of scale | Check PID formula, units, saved peak and configured maximum |
| Gauge freezes after a spike | Check PID formula, display maximum and the implausible-reading filter |
| QueenInstaller cannot install | Make sure the phone has network access and permits installation from V-Sport Gauges; use the system prompt and reinstall only from the official signed release. |
| App closes during installation | Reopen V-Sport Gauges after Android finishes replacing it. Check Android Auto launcher availability before driving. |
| APL recording does not open | Select a finalized recording while stationary. A missing or unreadable file, invalid data or lack of stationary evidence can prevent playback. |
| Polling slider changes response time | This is expected: polling actually reschedules diagnostic requests |
| Needle slider changes animation but not PID speed | This is expected: animation and polling are independent |

<a name="guide-auto-launch-troubleshooting"></a>

### Auto-Launch troubleshooting

| Symptom | What to check |
|---|---|
| Gauges does not open automatically | Confirm Auto-Launch Gauges in the Android Auto section after Performance is checked, the V-Sport background service is available, and reconnect Android Auto. |
| Android Auto recently updated | The tested host version is 18.0.664264-release. An unsupported version intentionally disables the automatic request; use manual launch. |
| Maps remains visible on reconnection | With Respect Last Display enabled, this is normal if Gauges was left in the background. Select Gauges manually or turn Respect Last Display off for unconditional automatic launch. |
| Auto-Launch was enabled while connected | Disconnect and reconnect to start a new projection session. |
| Setting lost after reinstall | Reauthorize the same Documents/V-Sport Gauges folder, allow AppState recovery to finish, and check the Auto-Launch settings. |
| Launch still fails | Select V-Sport manually. Inspect `AA_AUTO_LAUNCH` entries in the application diagnostic log or, when ADB is available, run `adb logcat -d -s VSportAutoLaunch`. A returned launch request is not by itself proof that the dashboard became visible. |

When switching from DHU to the vehicle, close DHU and stop the Android Auto Head Unit Server on the phone; leave normal Android Auto configuration and V-Sport background monitoring intact.

<a name="guide-connection-indicators"></a>

### Connection indicators

<img src="images/header-status-indicators.svg" alt="C.04 — Shared header status slot" width="1400" height="740" style="max-width:100%;height:auto;">

The header uses one shared status icon slot. Road database acquisition or its brief result has highest priority, then Broken Link unless engine shutdown is confirmed, startup battery, engine OFF, engine UNKNOWN, and APL when enabled and applicable. Road acquisition pulses ice blue; success is green and failure red for 15 seconds. This icon is separate from the speed-limit sign. Engine UNKNOWN pulses. A confirmed OFF symbol is an operating status, not a diagnostic trouble code. APL colors are gray waiting, yellow initializing, ice blue armed, red recording and green saved.

During the first ECU connection wait in each Android Auto projection, the outline-only phone battery icon pulses on the existing 1.6-second cycle. Green indicates the last qualified off-time discharge rate is at or below 0.50%/hour; red indicates it exceeds 0.50%/hour; gray means no valid qualified measurement. It is independent of APL and current charge level. After the ECU connects and the icon has been visible for at least 1.6 seconds, or when the displayed icon is left behind as Gauges closes or goes to the background, it cannot return until a new projection session. If the ECU has already connected before Gauges opens, the battery status is still shown for one 1.6-second pulse cycle; the connection message is not artificially delayed. The phone Test Screen and standard preview use the same battery outline and colors, with a separate startup session for each opening; they neither require nor consume an Android Auto projection session.

During startup, **Connecting to ECU** appears with a small cyan rotating spinner when the selected source is available but ECU communication is not yet established. The spinner and message are centered together and disappear when the existing connection state reports connected.

The initial connection message identifies the selected provider. Native mode displays **Connecting to Native OBD…** on the dashboard and **Native OBD Connecting** in Live Diagnostics. Torque mode displays **Connecting to Torque…** and **Torque Connecting**.

In Torque mode, the amber **Broken Link** symbol appears beside the time and direction display if the app remains in **Connecting to Torque** for five seconds. It clears immediately when Torque connects; it stays hidden during normal **Connecting to ECU** startup. After ECU connection, three consecutive unsuccessful Torque PID requests for an active gauge cause the indicator to appear; a successful response for that gauge clears its failure streak. The symbol disappears when no active gauge has a persistent request failure.

The Torque-mode indicator reports detectable Torque service/PID request failures. It does not prove that Torque's adapter or ECU is connected, and valid zero readings alone do not trigger the warning. The existing **Connecting to ECU** text remains a startup-only message.

<a name="guide-scope"></a>

### Scope

This guide covers the application's controls and features, including `DashboardFragment.kt`, `RoundGauge.kt`, `HorizontalGauge.kt`, `GaugeRefresher.kt`, `GaugeData.kt`, `DailyPeakStore.kt`, `AllTimePeakStore.kt`, `SettingsPIDFragment.kt` and the settings XML.

The original AA Torque features (themes, alarms, formulas, dashboard fields and chart views) remain available subject to their own configuration. For the history of additions, revisions and removed experiments, see the [development history](../README.md#the-development-of-v-sport-gauges).
