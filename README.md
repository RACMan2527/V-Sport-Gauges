# V-Sport Gauges

### Cadillac-Inspired Performance Instrumentation for Android Auto

**From a few personal modifications to a fully customized vehicle instrumentation experience.**

## My V-Sport Gauges Setup

**User Guide:** [Dashboard operation](docs/USER_GUIDE.md#guide-dashboard-navigation-and-startup).

![My V-Sport Gauges setup running on the Cadillac Escalade factory OLED display](V-Sport%20Gauges.webp)

*My V-Sport Gauges setup in my 2023 Cadillac Escalade Sport Platinum, displaying live vehicle information through Android Auto on the factory OLED screen.*

V-Sport Gauges is my personal evolution of the open-source AA Torque application. What began as a few manual source-code modifications to improve the appearance of its gauges developed into a much larger project involving custom instrumentation, smoother performance, advanced peak monitoring, diagnostic data validation, and a dashboard tailored to my Cadillac Escalade.

The project has evolved through repeated experimentation, real-world testing, and collaboration with ChatGPT. I established the requirements, made the initial code changes, tested the application in my vehicle, and directed subsequent development as ChatGPT increasingly assisted with implementation, debugging, and GitHub builds.

The result is an Android Auto instrumentation application designed to complement the vehicle's factory display. **V-Sport Gauges now communicates directly with a Bluetooth OBD-II adapter through its built-in Native OBD interface. Torque Pro is optional**, and remains available as an alternative data source.

## Current release

**[Download V-Sport Gauges](https://github.com/RACMan2527/V-Sport-Gauges/releases/latest)** · **[Illustrated User Guide](docs/USER_GUIDE.md)**

The dashboard combines configurable Cadillac-inspired instrumentation with persistent daily and all-time records, trip and tank statistics, automatic event recordings, road-speed awareness, and on-phone or in-vehicle controls.

| Feature | Details in the User Guide |
|---|---|
| **Native OBD — live vehicle telemetry and engine data without Torque Pro** | [OBD interface and data source](docs/USER_GUIDE.md#guide-obd-interface-and-data-source) |
| Cadillac-style instruments, scales and configurable dashboard fields | [Gauge configuration](docs/USER_GUIDE.md#guide-gauge-configuration) |
| Quick Controls and compact version footer | [Quick Controls](docs/USER_GUIDE.md#guide-quick-controls) |
| **QueenInstaller** — in-app updates, current-version reinstall and optional hands-free confirmation | [QueenInstaller](docs/USER_GUIDE.md#guide-queeninstaller-updating-the-application) |
| Live Diagnostics — data stream, polling and PID health | [Live Diagnostics](docs/USER_GUIDE.md#guide-live-diagnostics-display) |
| Automatic Performance Logging and stationary playback | [APL controls and playback](docs/USER_GUIDE.md#guide-apl-performance-playback) |
| Cumulative trip and fuel statistics; background instrumentation | [Trip and fuel tracking](docs/USER_GUIDE.md#guide-trip-and-fuel-tank-tracking) · [Background monitoring](docs/USER_GUIDE.md#guide-background-performance-recording) |
| Official road-speed databases for Delaware, Pennsylvania and Maryland, plus cached OSM fallback | [Speed limits and source comparison](docs/USER_GUIDE.md#guide-road-source-comparison) · [Offline road archive](docs/USER_GUIDE.md#guide-offline-road-archive) |
| Automatic Android Auto launch and vehicle-proportioned phone preview | [Auto-Launch](docs/USER_GUIDE.md#guide-automatic-android-auto-launch) · [Android Auto Test Screen](docs/USER_GUIDE.md#guide-android-auto-test-screen) |

Official and OSM road data are compared where both sources are usable; the lower comparable limit is selected. Actual posted signs always take precedence.

## Automatic Android Auto Launch

**V-Sport Gauges can now request its own projected dashboard automatically when Android Auto connects.** Enable **Auto-Launch Gauges** in the Android Auto section after Performance on the phone app's main settings screen.

Android Auto starts normally; V-Sport requests its dashboard without an intentional startup delay. With **Respect Last Display** enabled (default), Gauges automatically opens only if it was the last displayed app in the previous projection session. If Gauges was left in the background, Android Auto retains its normal startup screen. A first connection without recorded display history permits automatic launch. Once the request is made, the driver remains free to switch to Maps or another app without recurring takeover attempts during the same connection. A new projection connection permits a new attempt. No root, simulated screen taps, Tasker launch action or modification of Android Auto is required.

**Compatibility:** Auto-Launch is opt-in and supports Android Auto 18.0.664264-release. Manual dashboard selection remains available.

[Enable Auto-Launch](docs/USER_GUIDE.md#guide-automatic-android-auto-launch) · [Troubleshoot Auto-Launch](docs/USER_GUIDE.md#guide-auto-launch-troubleshooting).

## User Guide — Features & Controls

**[Read the illustrated V-Sport Gauges User Guide](docs/USER_GUIDE.md)** — the operating reference for the current application, with explanatory illustrations and step-by-step instructions.

![Illustrated Dashboard 1 overview](docs/images/dashboard-overview.svg)

*Illustrative reconstruction of the performance dashboard; not a live screenshot. The photograph above shows the actual vehicle installation.*

| Getting started and controls | Monitoring and records |
|---|---|
| [Automatic Android Auto launch](docs/USER_GUIDE.md#guide-automatic-android-auto-launch) | [Startup and dashboard operation](docs/USER_GUIDE.md#guide-dashboard-navigation-and-startup) |
| [OBD interface and data source](docs/USER_GUIDE.md#guide-obd-interface-and-data-source) | [Live Diagnostics](docs/USER_GUIDE.md#guide-live-diagnostics-display) |
| [First-time setup and file recovery](docs/USER_GUIDE.md#guide-first-time-setup-and-documents-folder-access) | [Trip 3](docs/USER_GUIDE.md#guide-trip-3-manually-resettable-trip-totals) |
| [Dashboard 1 overview](docs/USER_GUIDE.md#guide-dashboard-navigation-and-startup) | [Fuel tank tracking](docs/USER_GUIDE.md#guide-trip-and-fuel-tank-tracking) |
| [Appearance and gauge configuration](docs/USER_GUIDE.md#guide-gauge-configuration) | [Background monitoring](docs/USER_GUIDE.md#guide-background-performance-recording) |
| [Quick Controls](docs/USER_GUIDE.md#guide-quick-controls) | [Battery Stats](docs/USER_GUIDE.md#guide-host-android-phone-battery-monitoring) |
| [Live Diagnostics](docs/USER_GUIDE.md#guide-live-diagnostics-display) | [Android Auto Test Screen](docs/USER_GUIDE.md#guide-android-auto-test-screen) |
| [Automatic Performance Logging](docs/USER_GUIDE.md#guide-automatic-performance-logging) | [Diagnostic logs](docs/USER_GUIDE.md#guide-persistent-diagnostic-logs) |
| [Daily statistics](docs/USER_GUIDE.md#guide-torque-session-trips-and-v-sport-daily-statistics) | [Troubleshooting](docs/USER_GUIDE.md#guide-troubleshooting) |
| [Selectable gauge scales](docs/USER_GUIDE.md#guide-selectable-gauge-scales-and-center-zero) | [Average speed and rolling efficiency](docs/USER_GUIDE.md#guide-average-speed-and-rolling-efficiency) |
| [Posted speed limit and elevation](docs/USER_GUIDE.md#guide-posted-speed-limit-and-limit-delta) | [Offline road archive](docs/USER_GUIDE.md#guide-offline-road-archive) |
| [Road Data setup and updates](docs/USER_GUIDE.md#guide-road-data-settings) | [Source agreement and diagnostics](docs/USER_GUIDE.md#guide-live-diagnostics-display) |
| [QueenInstaller updates](docs/USER_GUIDE.md#guide-queeninstaller-updating-the-application) | [APL playback](docs/USER_GUIDE.md#guide-apl-performance-playback) |

---

## Origins — Acknowledging the Developers Who Made This Possible

**User Guide:** [Guide scope and upstream features](docs/USER_GUIDE.md#guide-scope).

**None of the V-Sport Gauges customizations would have been possible without the original work of Kevin Agronick and the developers whose innovations came before his.**

The primary foundation of this project is [Kevin Agronick's AA Torque](https://github.com/agronick/aa-torque).

Kevin's application made it possible to bring customizable Torque Pro diagnostic information into Android Auto. Its support for custom PIDs, multiple dashboards, themes, expressions, rotary controls, and configuration options provided the platform on which my work was built.

The software's lineage extends further:

- **Martoreto** — Creator of aa-stats, an early Android Auto vehicle-monitoring application.
- **Chillout / jilleb** — Developer of [Performance Monitor](https://github.com/jilleb/mqb-pm), based on aa-stats.
- **Kevin Agronick** — Developer of [AA Torque](https://github.com/agronick/aa-torque), which expanded the concept into a flexible, customizable Torque Pro instrumentation application.

I am grateful to these developers for making their work available to others.

**V-Sport Gauges is a customization and extension of their work, not a replacement for it.**

---

# Before V-Sport Gauges — The CTS-V That Started It All

**User Guide:** [Current instrumentation](docs/USER_GUIDE.md#guide-gauge-configuration).

### A long-standing passion for Cadillac performance instrumentation

**User Guide:** [Cadillac theme](docs/USER_GUIDE.md#guide-cadillac-theme-and-font).

My interest in custom automotive instrumentation began long before V-Sport Gauges and my 2023 Cadillac Escalade. As an enthusiast of Cadillac's V-Series performance vehicles, I wanted to see what the engine was actually doing, in real time, on a display that looked like it belonged in the car.

Dodge's SRT and Hellcat Performance Pages offered an appealing example: factory displays devoted to horsepower, torque, operating parameters, and performance measurements. I wanted that same level of visibility in my Cadillacs—not an aftermarket gauge pod, but instrumentation integrated into the factory display.

## My Cadillac CTS-V Coupe — The Original Custom Dashboard

**User Guide:** [Configuring instruments](docs/USER_GUIDE.md#guide-gauge-configuration).

![Custom DashCommand performance gauges in my Cadillac CTS-V Coupe](CTS-V%20Coupe%20Gauges.jpg)

*My original CTS-V Coupe dashboard: custom DashCommand instrumentation projected onto the factory retractable display using a jailbroken iPhone 5.*

My CTS-V Coupe featured a motorized, retractable center-console display. I modified the vehicle's video system to intercept the original display signal and show the output of a dedicated **jailbroken iPhone 5** instead.

The phone ran Palmer Performance Engineering's **DashCommand**, connected to the vehicle through a **Wi-Fi OBD-II adapter**. Rather than adding another visible screen, I made the Cadillac's existing display serve as a custom performance instrument panel.

### Making the system operate automatically

**User Guide:** [Automatic launch](docs/USER_GUIDE.md#guide-automatic-android-auto-launch).

A permanently installed iPhone had to behave like part of the car, not like a phone that required attention every time I drove.

I used a combination of hardware relays and jailbreak-based triggers to coordinate the system: wake the phone when the vehicle started, establish the Wi-Fi connection to the OBD adapter, display the gauges, and return the phone to a low-power state after shutdown.

This required integrating vehicle power behavior, hardware switching, mobile automation, wireless diagnostics, and the factory display. The objective was a seamless, factory-like experience.

### Designing my own DashCommand gauges

**User Guide:** [Round gauges](docs/USER_GUIDE.md#guide-round-gauges).

Getting the display working was only the beginning.

One of my biggest inspirations was the **Nissan GT-R's distinctive multifunction performance display**, which presented detailed engine and vehicle operating information through purpose-built digital gauges.

I admired how the GT-R combined technical information with a cockpit-like presentation, making engine performance and vehicle dynamics part of the driving experience.

Using Palmer Performance Engineering's **DashXL dashboard editor**, I set out to bring that same philosophy to my Cadillac CTS-V Coupe.

I designed and refined dozens of custom dashboard versions, experimenting with circular gauges, layouts, graphics, scales, colors, and the selection of engine parameters.

I wasn't satisfied with generic OBD gauges. I wanted something that combined the GT-R's performance-focused instrumentation with the character of Cadillac's V-Series.

I used the system extensively while running the CTS-V at the track, where monitoring engine operating conditions and performance-related information was especially valuable.

Those experiences established an approach that would reappear years later in V-Sport Gauges: **select the information that matters, make it visually engaging, and integrate it naturally into the vehicle.**

### The Escalade — A new vehicle, the same ambition

**User Guide:** [Dashboard navigation](docs/USER_GUIDE.md#guide-dashboard-navigation-and-startup).

Years later, my 2023 Cadillac Escalade Sport Platinum presented a new opportunity. Its factory OLED infotainment system offered a remarkable display platform, and Cadillac provided built-in readings such as coolant, oil, and transmission temperatures.

But I still missed something from my CTS-V project: a dedicated view of **real-time engine horsepower and torque**, similar in spirit to the SRT Performance Pages.

I knew what I wanted to see. The challenge was finding a practical way to display it without compromising the Escalade's factory appearance.

### From hardware modification to Android Auto

**User Guide:** [Setup and file access](docs/USER_GUIDE.md#guide-first-time-setup-and-documents-folder-access).

The technical approach had changed dramatically. In the CTS-V, I intercepted the factory video signal and used a jailbroken iPhone, hardware relays, and Wi-Fi diagnostics.

I first tried **DashCommand on an Android phone**, intending to mount the phone near the A-pillar to show a few engine parameters, particularly horsepower. I already had a camera monitor in that area for use while towing my trailer. But swapping devices and adding another non-factory-looking display were not appealing. I wanted the gauges integrated into the Escalade's infotainment screen instead.

**My next attempt was DashCommand on an AI-Box.** The AI-Box used the vehicle's CarPlay connection to display an Android interface, potentially allowing me to reuse the dashboard software I had customized so extensively for the CTS-V. Unfortunately, the AI-Box wasn't robust enough for the job.

I then returned to an old, damaged-screen Android phone I had purchased and repurposed. Instead of adding a separate display, could I use **Android Auto** to project its instrumentation onto the Escalade's factory OLED screen?

DashCommand presented the next obstacle: **its custom dashboards could not be projected through Android Auto**. I needed another OBD-II application and a compatible way to show its data on the vehicle's display.

That search led me first to **Torque Pro** for reading vehicle diagnostics, and then to **Kevin Agronick's open-source AA Torque**, which could display customizable Torque Pro gauges through Android Auto.

Only after finding that software combination did I turn to the deeper question: **could I expose the L87's horsepower and torque rather than settle for conventional temperature and pressure gauges?**

I investigated GM's engine torque-related diagnostic parameters and worked through custom Torque Pro calculations to derive estimates of **crankshaft torque and horsepower**. I also pursued an **L87-specific oil-pressure PID** to obtain a reading better suited to my engine.

Those discoveries gave me the engine information I had wanted to see. Torque Pro and AA Torque gave me a way to bring it onto the Escalade's factory screen—**without intercepting video signals or modifying the display hardware**.

The technologies were different, but the ambition remained the same: **make my Cadillac show me what its engine is doing—with instrumentation worthy of its performance.**

**V-Sport Gauges is not where that interest began. It is the latest evolution of something I started building years earlier.**

---

# The Development of V-Sport Gauges

**User Guide:** [Complete illustrated guide](docs/USER_GUIDE.md).

## Phase 1 — The First Manual Modifications
### October 2026 | Before Version 3.0.0

**Illustrated User Guide:** [Round gauge anatomy and setup](docs/USER_GUIDE.md#guide-round-gauges) · [Polling and refresh](docs/USER_GUIDE.md#guide-polling-refresh-and-dashboard-exports).

The project began with a straightforward goal: make AA Torque's instrumentation look more appropriate on the large factory OLED display in my Cadillac Escalade.

I initially made source-code modifications myself, working through the changes with guidance from ChatGPT.

### Refining the round gauges

**User Guide:** [Round gauge configuration](docs/USER_GUIDE.md#guide-round-gauges).

The first recorded change, in October 2026, modified `TorqueGauge.kt` to reduce the gauge tick count from nine to five.

Later that month, I experimented further by reducing the count from five to three.

These changes began a longer process of experimenting with tick spacing, gauge readability, labels, needle presentation, and the visual balance of the dashboard.

The objective was not simply to fit more information on the screen. I wanted a cleaner, more purposeful instrument display.

### Establishing the V-Sport identity

**User Guide:** [Cadillac theme](docs/USER_GUIDE.md#guide-cadillac-theme-and-font).

As the work continued, I was modifying application strings to reflect the V-Sport customization.

Later in October, further changes to the application identity included the name **AA Torque V-Sport**.

The project was beginning to develop an identity distinct from the original application, although it remained entirely dependent on AA Torque's underlying architecture.

### Introducing configurable refresh behavior

**User Guide:** [Polling and refresh](docs/USER_GUIDE.md#guide-polling-refresh-and-dashboard-exports).

This period also marked an important step beyond appearance.

The original `TorqueRefresher.kt` used a fixed 300 ms refresh interval. I began modifying this behavior to allow configuration rather than relying on a permanently fixed value.

This work involved changes to the refresher, settings interface, preferences, and associated resources.

It became the starting point for a much larger investigation into gauge responsiveness and diagnostic polling performance.

### What this phase established

**User Guide:** [Gauge configuration](docs/USER_GUIDE.md#guide-gauge-configuration).

These early manual changes defined the principles that would guide the project:

- Customize the instrumentation for the Cadillac display.
- Improve readability without unnecessary visual clutter.
- Make important behavior configurable.
- Preserve AA Torque's existing functionality.
- Test changes in the actual vehicle rather than relying solely on simulations.

At this stage, the project was still primarily a collection of personal modifications to AA Torque.

That was about to change.

---

## Phase 2 — Establishing V-Sport Gauges
### October 2026 | Versions 3.0–3.1

**Illustrated User Guide:** [Dashboard overview](docs/USER_GUIDE.md#guide-dashboard-navigation-and-startup) · [Horizontal gauge](docs/USER_GUIDE.md#guide-horizontal-gauge-one-per-dashboard).

As my manual changes expanded, the work became a structured GitHub development project. I continued defining requirements and testing in the Escalade, while ChatGPT increasingly assisted with code changes, troubleshooting, and builds.

The interface took shape as a Cadillac-inspired instrument panel with configurable round gauges and a compact horizontal engine-load bar. Work included themed colors, typography, tick labels, bar height, rounded ends, and precise positioning. The horizontal bar's color and text contrast were refined in the 3.0.1 work, and **3.1.0 was released in October 2026**.

Versioned builds and separate test identities helped isolate experiments. The `master` branch became the production release line.

### Introducing the Horizontal Performance Gauge — October 2026

**User Guide:** [Horizontal gauge](docs/USER_GUIDE.md#guide-horizontal-gauge-one-per-dashboard).

One of the first major additions that distinguished V-Sport Gauges from the original AA Torque application was the introduction of a **custom horizontal performance gauge**.

The inspiration came from my earlier Cadillac CTS-V Coupe instrumentation project, where I had used DashCommand and DashXL to create a purpose-built performance dashboard. That experience established the design philosophy I wanted to carry forward into the Escalade: present meaningful engine information clearly, using an instrument layout that feels integrated with the vehicle.

The horizontal gauge extended the traditional round-gauge layout by introducing a wide, continuously updating bar along the bottom of the dashboard. Originally developed to display engine load, it provided an immediately recognizable indication of engine demand while preserving the three prominent round gauges for horsepower, torque, oil pressure, or other selected parameters.

Its design emphasized visual balance and readability, incorporating a graduated scale, configurable range, labeled values, distinctive bar styling, and careful integration with the existing dashboard.

Initial development began in late October 2026, with the feature established in the 3.1 release series. It subsequently evolved to support independently configured dashboard PIDs, peak indicators, and additional display options.

**The horizontal gauge represented a significant milestone:** V-Sport Gauges was no longer simply modifying the appearance of AA Torque's existing instruments. It was introducing new instrumentation inspired by the custom performance displays I had developed years earlier for my CTS-V.

---

## Phase 3 — Persistent Peaks and Gauge Refinements
### November 2026 | Versions 3.2.0–3.2.3

**Illustrated User Guide:** [All-time PEAK records](docs/USER_GUIDE.md#guide-saved-all-time-peak-and-the-peak-label).

**3.2.0:** I introduced persistent all-time peak tracking for round gauges. A white triangular marker identified the recorded maximum, with storage keyed to the selected PID so values survived dashboard switches and application restarts. Recording could remain active even when the marker was hidden. This work also included restoring existing records and allowing peak values to be edited or reset in settings.

The dashboard continued to evolve visually, including AudiTT tick-label sizing and spacing and adjustments to the horizontal gauge's ticks and position.

**3.2.1:** The release incorporated further horizontal gauge tick placement, including stopping major ticks at the bar midpoint.

**3.2.2–3.2.3:** Peak readouts became more useful. Saved peaks could appear temporarily when a gauge loaded, and a new all-time maximum could trigger an on-screen label. The label was raised and enlarged for readability.

The development of smooth needle movement also distinguished **PID polling** (how often diagnostic values are obtained) from **gauge animation** (how the needle moves between values). A 200 ms polling target was used during this work, while animation timing could be adjusted independently. This distinction became important in the subsequent 3.3 experiments.

---

## Phase 4 — Calibration Experiments and Live Controls
### November 2026 | Versions 3.3.0–3.3.8

**Illustrated User Guide:** [Polling versus screen refresh](docs/USER_GUIDE.md#guide-polling-refresh-and-dashboard-exports).

**3.3.0 — Automatic calibration:** An experimental first-connection process measured diagnostic polling behavior and saved a recommended interval, rather than assuming every phone, adapter, and vehicle could support the same rate.

**3.3.1 — Calibration Results:** A dedicated on-screen results panel reported calibration information and could be dismissed using the vehicle's rotary controller.

**3.3.2–3.3.3 — Live gauge adjustment:** Long-pressing the V-Series logo was developed as a way to change gauge refresh or animation behavior from an overlay without leaving the dashboard.

**3.3.4–3.3.6 — Calibration refinements:** The experimental calibration logic was extended with ECU-qualified samples, dashboard-change handling, timing improvements, and more detailed results.

**3.3.7–3.3.8 — Change of direction:** Real-world testing led me to **remove automatic polling calibration**, its results screen, and the CAL indicator. In their place, development introduced a **persistent, manually adjustable PID polling interval**, accessible from settings and a clock long-press control. The logo-based gauge control was retained. This is an important distinction: the earlier calibration feature was part of the development history, **not a feature that remained in the later releases**.

These iterations reinforced the value of testing actual ECU communication and keeping polling control separate from the visual behavior of the gauges.

---

## Phase 5 — Peak Visibility, Clock, Compass, and Header
### November 2026 | Versions 3.3.9–3.3.14

**Illustrated User Guide:** [All-time PEAK label](docs/USER_GUIDE.md#guide-saved-all-time-peak-and-the-peak-label) · [Clock and direction](docs/USER_GUIDE.md#guide-clock-travel-direction-and-startup) · [Shared header indicators](docs/USER_GUIDE.md#guide-connection-indicators).

**3.3.9–3.3.10:** Peak-label behavior was refined so newly achieved all-time peaks could remain visible until the dashboard changed.

**3.3.11:** The dashboard gained a compact **clock and GPS-derived travel direction**. Unlike engine readings, these values came from the phone rather than Torque Pro. The required location-permission handling was also added.

**3.3.12–3.3.14:** The V-Series logo and header presentation were refined.

The clock, compass, and Cadillac-inspired branding made the display feel more like an integrated vehicle instrument panel rather than a generic diagnostic application.

---

## Phase 6 — Per-Dashboard Horizontal Gauges
### November 2026 | Versions 3.4.0–3.4.4

**Illustrated User Guide:** [Horizontal gauge configuration](docs/USER_GUIDE.md#guide-horizontal-gauge-one-per-dashboard).

**3.4.0:** The horizontal gauge moved into **individual dashboard configuration**. Each dashboard could select its own horizontal PID and reuse relevant round-gauge display options. The renderer gained support for dashboard-specific label, numeric value, tick, and peak-display settings.

**3.4.1:** The Tick Values option was refined to hide numeric tick labels without removing the major and minor tick marks.

**3.4.2–3.4.3:** Configured units were added to the horizontal value, and dashboard-specific configuration replaced the earlier global controls.

**3.4.4:** The horizontal value font was matched to the 18sp label font.

This sequence completed the transition from a globally configured bar to a gauge that could be tailored independently for each dashboard.

---

## Phase 7 — Direction Persistence and Horizontal Peak Markers
### November 2026 | Versions 3.4.5–3.4.6

**Illustrated User Guide:** [Clock and travel direction](docs/USER_GUIDE.md#guide-clock-travel-direction-and-startup) · [Horizontal MIN/MAX and PEAK markers](docs/USER_GUIDE.md#guide-horizontal-gauge-one-per-dashboard).

**3.4.5:** The last known GPS travel direction was persisted and restored, so the compass could continue showing the previous heading while a fresh direction was unavailable.

**3.4.6:** The horizontal gauge gained distinct peak indicators: a **colored session marker** and a **white persistent all-time marker**. This let the bar communicate current and previously achieved values without permanently displaying additional numbers.

---

## Phase 8 — Diagnostic Validation and Stable Startup Layout
### November 2026 | Refinements after 3.4.6, before 3.5.0

**Illustrated User Guide:** [PID data quality](docs/USER_GUIDE.md#guide-data-quality-and-calculated-power) · [Troubleshooting](docs/USER_GUIDE.md#guide-troubleshooting).

Testing the Escalade revealed that shutdown and ECU communication changes could produce implausibly large PID values, corrupting gauge readings or recorded peaks.

Validation was tightened to reject non-finite and clearly out-of-range values, including readings outside **twice the configured gauge display limits**. Subsequent corrections preserved legitimate negative readings and transitions toward zero during deceleration, rather than allowing the gauges to freeze above zero.

The dashboard header was also stabilized during ECU connection. The clock, direction, and V-Series branding could remain visible while waiting for diagnostic data, without the previous shift in layout. Clock and direction text were enlarged, and the logo was positioned and clipped to the header boundary.

These changes were aimed at making the instrumentation both more trustworthy and more visually consistent in everyday use.

---

## Phase 9 — Daily Peak Tracking
### November 2026 | Versions 3.5.0–3.5.2

**Illustrated User Guide:** [Round gauge daily and all-time markers](docs/USER_GUIDE.md#guide-round-gauges) · [Daily minimum startup protection](docs/USER_GUIDE.md#guide-daily-minimum-startup-protection) · [Horizontal gauge markers](docs/USER_GUIDE.md#guide-horizontal-gauge-one-per-dashboard).

**3.5.0:** The next development series began, preserving the working foreground polling baseline.

**3.5.1:** Date-scoped persistent daily extrema were introduced for gauges, allowing a day's maximum and minimum to be tracked separately from all-time records. Round and horizontal gauge displays were connected to the stored daily values.



This extended the original all-time peak idea into a more useful record of **today's driving**, without indefinitely carrying daily records forward.

---

## Phase 10 — Making Daily Records Useful on the Road
### November 2026 | Versions 3.5.3–3.6.6

**Illustrated User Guide:** [Daily MIN validation](docs/USER_GUIDE.md#guide-daily-minimum-startup-protection) · [Daily record notifications](docs/USER_GUIDE.md#guide-daily-record-notification) · [Cadillac theme](docs/USER_GUIDE.md#guide-cadillac-theme-and-font) · [Views 1–4](docs/USER_GUIDE.md#guide-change-dashboards-and-views).

Recording a high or low is only useful if it represents the engine actually running. As daily MIN tracking evolved, that became particularly important for oil pressure: the reading naturally falls toward zero when the engine stops, but an engine-off zero is not a meaningful running minimum.

The daily MIN feature therefore uses a simple two-part check: engine speed must be above **300 RPM** when a candidate minimum appears and again **five seconds later** before the minimum is accepted. A **cyan triangle** marks the daily low; a separate marker identifies the daily high. Round gauges can show **MIN, MAX, both, or neither**, while the horizontal gauge retains its own daily MAX indicator.

### Refining the instrument panel

**User Guide:** [Gauge configuration](docs/USER_GUIDE.md#guide-gauge-configuration).

**3.5.4–3.5.6** brought a dedicated About screen and selectable **Cadillac V-Sport** theme and **Cadillac Escalade** font. The V-Series emblem in the header is associated with the Cadillac theme, giving the display a more distinct identity without changing the underlying gauge data.

**3.5.7–3.5.8** introduced larger round-gauge layouts and refined the positioning of the four smaller data views between them. The dashboard can present all three gauges at normal size, enlarge only the center, or enlarge all three. The horizontal gauge retains its own proportions. The current sizing controls are described in the [User Guide](docs/USER_GUIDE.md#guide-gauge-fonts-and-sizes).

**3.5.17** added the manually selected PID polling interval to settings export and import, so an established configuration can be carried between installations without resetting that adjustment.

### Notifications that matter

**User Guide:** [Daily record notification](docs/USER_GUIDE.md#guide-daily-record-notification).

**3.6.4–3.6.6** added and refined a visual notification for new daily records. Rather than drawing attention to every incremental change as an engine warms up or load increases, the round gauge's unit label signals a new high or low only after a meaningful improvement: **5% of the configured gauge range**, subject to a **60-second interval** for that PID and direction. The record itself still updates as readings improve. The notification does not interrupt the live number, needle, or all-time `PEAK:` display.

This phase made the daily markers more than decorative pointers: they became a way to review a drive without letting ordinary fluctuations dominate the display.

---

## Phase 11 — Quick Controls: Adjusting the Dashboard from the Driver's Seat
### November 2026 | Version 3.7.0

**Illustrated User Guide:** [Quick Controls](docs/USER_GUIDE.md#guide-quick-controls).

As the dashboard gained more options, repeatedly returning to the phone's settings became less appealing. **Quick Controls** brought the most useful adjustments onto the Android Auto display itself.

Using the vehicle's rotary controller, the driver can open a menu over the current dashboard and select **Daily MIN/MAX Reset**, **Gauge Sizes**, **PID Polling**, or **Screen Refresh**. Daily records can be reset without disturbing all-time peaks. Gauge sizing and the two timing controls can be adjusted without navigating through the phone's full settings screens.

Clockwise rotation advances down every Quick Controls list and submenu; counterclockwise moves up. Returning to the main menu selects Close Menu for immediate exit. Dashboard rotation remains unchanged.

The menu is designed for brief interaction: ordinary pages close after five seconds without input. The phone's test screen also provides a three-second clock hold to open Quick Controls.

This was an important shift in how V-Sport Gauges operates. The screen was no longer just a place to *view* engine information; it became a place to *manage* the instrumentation.

---

## Phase 12 — Live Diagnostics: Seeing How the Gauges Are Performing
### November 2026 | Version 3.7.6

**Illustrated User Guide:** [Live Diagnostics display](docs/USER_GUIDE.md#guide-live-diagnostics-display).

A gauge can look convincing while the underlying data is delayed, intermittent, or unavailable. **Live Diagnostics** was introduced to make the data path more visible without requiring a separate debugging session.

At its introduction, the diagnostic panel accessible through Quick Controls presented six measurements: **PID polling target**, **actual accepted PID rate**, **screen refresh interval**, **latest ECU response time**, **PID failures**, and **age of the last successful reading**. Connection and data-stream labels provide additional context.

The distinction between a *configured* polling interval and the *rate actually achieved* is particularly useful. It helps explain why a gauge may respond differently from what its settings suggest. The panel observes existing activity rather than issuing extra ECU requests.

The 3.19.23 display uses larger polling and timing values, a yellow rolling expired-data bar and a red cumulative suspect-data bar (one decimal place), and removes the redundant connection row. Missing observations are shown as a dash rather than zero. [Current layout](docs/USER_GUIDE.md#guide-live-diagnostics-display).

Unlike the brief Quick Controls pages, **Live Diagnostics remains displayed until explicitly dismissed**, allowing the readings to be observed over time.

---

## Phase 13 — Persistent Diagnostic Logging: Understanding What Happened During a Drive
### November 2026 | Version 3.8.0

**Illustrated User Guide:** [Log naming and continuity](docs/USER_GUIDE.md#guide-persistent-diagnostic-logs).

Live Diagnostics answers an immediate question: *What is the app doing right now?* Persistent logging addresses the next one: *What happened a few minutes ago, when a reading changed unexpectedly?*

**3.8.0** introduced **automatic, timestamped diagnostic logs** saved on the Android phone (now under **Documents/V-Sport Gauges/Logs**). There is no need to start a recording or manually export a file before driving.

The logs provide a record of events that can be difficult to catch on the screen: PID request failures, Torque and ECU connection changes, daily MIN qualification, daily MIN/MAX and all-time PEAK changes, dashboard changes, and selected adjustments. Repetitive high-frequency events are summarized so the useful sequence is easier to follow.

Together, the live panel and persistent logs provide two complementary views: one for understanding the system *as it runs*, and another for investigating an event *after it occurs*. See the [User Guide](docs/USER_GUIDE.md#guide-persistent-diagnostic-logs) for where to find the files and what they contain.

---

## Phase 14 — Automatic Trip and Fuel Tank Tracking
### November 2026 | Versions 3.9–3.12

**Illustrated User Guide:** [Refill detection and fuel summaries](docs/USER_GUIDE.md#guide-trip-and-fuel-tank-tracking).

As V-Sport Gauges became more useful during individual drives, I wanted it to capture the larger picture: how far the Escalade traveled on a tank, how long the driving took, and what fuel economy it achieved.

**Automatic trip and fuel tank tracking** extended the dashboard beyond live instrumentation. The original implementation accumulated tank information across driving sessions using Torque Pro's trip distance, trip time, and trip MPG readings. Later versions moved to shared validated cumulative-fuel accounting, described in the illustrated guide. Fuel-level readings are used to detect a refill, rather than to calculate distance or MPG.

### Monitoring beyond the dashboard

**User Guide:** [Background recording](docs/USER_GUIDE.md#guide-background-performance-recording).

The next step was keeping the host Android phone ready to collect trip information even when Android Auto was not displaying the gauges. Background monitoring maintains that continuity while the vehicle is parked, and available trip readings are accumulated when Torque and ECU data return.

After a confirmed refill, a **Last Tank** summary displays accumulated miles, driving time, and average MPG. Completed tanks are retained in the fuel-up history. A **Fuel Summary Preview** in Quick Controls also provides an immediate view of the current tank without waiting for the next refill.

This was the transition from watching a drive unfold to building a record across many drives. The [User Guide](docs/USER_GUIDE.md#guide-trip-and-fuel-tank-tracking) explains how the tracking and summary screens work.

---

## Phase 15 — Application Persistence and Recovery
### November 2026 | Versions 3.11–3.12

**Illustrated User Guide:** [Documents folder authorization and recovery](docs/USER_GUIDE.md#guide-first-time-setup-and-documents-folder-access).

As the application collected information over longer periods, I wanted that information to survive not only individual drives but also the frequent updates made during development.

**Persistent application state** preserves all-time peak records, current-day MIN/MAX values, round-gauge sizing choices, and host-phone battery statistics in a recoverable file. Daily records still follow the phone's local calendar date, while all-time records retain their longer history.

I also brought the application's user-accessible files together under **Documents/V-Sport Gauges** on the host Android phone. Tank tracking, fuel-up history, application state, dashboard exports, and diagnostic logs now have recognizable locations. Folder authorization allows existing files to be recovered after reinstalling, without selecting each file individually.

These changes made the application easier to update without starting over. The [User Guide](docs/USER_GUIDE.md#guide-first-time-setup-and-documents-folder-access) describes the folder layout and recovery process.

---

## Phase 16 — Host Android Phone Battery Monitoring
### November 2026 | Versions 3.11–3.12

**Illustrated User Guide:** [Phone Battery Stats](docs/USER_GUIDE.md#guide-host-android-phone-battery-monitoring).

Background monitoring raised a practical question: how long could the Samsung S10 remain ready for the next drive while the Escalade was parked? The host phone might remain in the vehicle for days, making battery consumption an important part of the design.

V-Sport Gauges now displays the **host Android phone's** charge level and charging status. The original objective was to measure consumption while parked. During qualifying noncharging monitoring, it measures battery consumption and estimates an average discharge rate and remaining time to a 20% charge level.

**Battery Stats** in Quick Controls provides direct visibility into those measurements. In 3.19.23, battery level alone gains a graphical bar; the original discharge-rate styling remains, and remaining time is shown in days, hours and minutes. This is monitoring of the Android phone running V-Sport Gauges, **not the Escalade's 12-volt vehicle battery**.

In 3.20.8, the shared header shows a pulsing battery outline during the first ECU connection wait of each Android Auto session. It uses the retained qualified discharge rate: green at or below 0.50%/hour, red above target, gray without qualified data. It disappears for the rest of the projection once the initial wait ends or the driver leaves Gauges after seeing it; it does not return for ECU reconnects or dashboard navigation. No additional battery sampling or polling is needed. Version 3.20.9 also enables the same startup indicator in both phone preview layouts, with independent once-per-opening eligibility that does not affect the real Android Auto session. Version 3.20.10 strengthens the battery, APL and engine status artwork within the unchanged 24 dp header slot; Broken Link is unchanged. Version 3.20.11 separates successful PID transport from rejected sample values and provides one brief startup battery presentation even if the ECU is already connected. Version 3.20.12 restores uniform Torque-provided PID bounds without PID-specific overrides. Incorrect PID metadata (including FF1266 trip-time bounds) must be corrected in Torque Pro; rejected data is not itself a communication failure.

Together, these features make it easier to balance persistent trip monitoring with the phone's available battery life. The [User Guide](docs/USER_GUIDE.md#guide-host-android-phone-battery-monitoring) explains the displayed measurements.

---

## Phase 17 — Background Performance Recording
### November 2026 | Version 3.13.0

**Illustrated User Guide:** [Background Dashboard 1 monitoring](docs/USER_GUIDE.md#guide-background-performance-recording).

V-Sport Gauges extends its background monitoring beyond fuel and trip information to **performance records from Dashboard 1**. When Android Auto is showing Maps or the Gauges dashboard is otherwise not visible, the app can continue requesting the configured Dashboard 1 performance PIDs while Torque Pro and the ECU are connected.

The same daily **MIN/MAX** rules apply to those readings, including RPM qualification for daily minima. **All-time PEAK** recording also continues without requiring the round gauges to be displayed. Records remain available when the dashboard is opened again.

Foreground and background performance polling are coordinated so the visible dashboard takes precedence; performance polling pauses when ECU data is unavailable. The existing fuel, trip, and host-phone battery monitoring remain separate.

The [User Guide](docs/USER_GUIDE.md#guide-background-performance-recording) explains which dashboard is monitored and when recording runs.

---

## Phase 18 — Daily Trip Statistics with Virtual PIDs
### November 2026 | Version 3.14.0

**Illustrated User Guide:** [Session and daily virtual PIDs](docs/USER_GUIDE.md#guide-torque-session-trips-and-v-sport-daily-statistics).

To complement Torque Pro's session trip readings, V-Sport Gauges adds four selectable **daily virtual PIDs**: **Daily Distance**, **Daily Drive Time**, **Daily MPG**, and **Daily Fuel Used**. These can be assigned to gauges or data views on a separate dashboard, while the original Torque session trip PIDs remain available.

The daily readings accumulate trip information across sessions and reset at the phone's local midnight, independently of fuel-tank totals and refill detection. They use existing Torque trip data rather than additional ECU requests. Daily Distance and Daily Drive Time use Torque-compatible units (kilometers and seconds); Daily MPG is expressed in MPG and Daily Fuel Used in gallons. The [User Guide](docs/USER_GUIDE.md#guide-torque-session-trips-and-v-sport-daily-statistics) describes the selections and display conversions.

---

## Phase 19 — Per-Gauge Trend and Average Modifiers
### November 2026 | Version 3.15

**Illustrated User Guide:** [Trend and Rolling Average](docs/USER_GUIDE.md#guide-statistical-modifiers-trend-and-rolling-average).

V-Sport Gauges adds configurable **Trend** and **Average** modifiers to individual gauges. A Trend displays the difference between the current reading and its rolling average over a selected time window; Average displays the rolling mean over its configured window. The modifier type and duration are set per gauge, after the gauge's unit-conversion settings, and are retained with the dashboard configuration.

The modified numeric reading can be distinguished from the unmodified value while its statistical window fills. These options allow gauges to show how a measurement is changing over time or to smooth short-term fluctuations, without requiring additional ECU PIDs. The [User Guide](docs/USER_GUIDE.md#guide-statistical-modifiers-trend-and-rolling-average) explains modifier setup, window selection, and warm-up behavior.

---

## Phase 20 — Bidirectional Horizontal Gauges
### November 2026 | Version 3.16

**Illustrated User Guide:** [Bidirectional horizontal ranges](docs/USER_GUIDE.md#guide-bidirectional-horizontal-gauge-ranges).

The horizontal gauge supports **zero-origin bidirectional ranges**. When a PID's configured range extends below zero, the bar fills outward from zero toward the current positive or negative reading rather than filling from the negative minimum. A visible zero tick provides a reference between the two directions.

This makes the horizontal gauge useful for measurements that can cross zero, while preserving the existing horizontal layout and per-gauge settings. The [User Guide](docs/USER_GUIDE.md#guide-bidirectional-horizontal-gauge-ranges) explains range configuration, zero-origin filling, and the zero tick.

---

## Phase 21 — Trip 3 Persistent Trip Statistics
### November 2026 | Version 3.17

**Illustrated User Guide:** [Trip 3](docs/USER_GUIDE.md#guide-trip-3-manually-resettable-trip-totals) · [Gauge typography](docs/USER_GUIDE.md#guide-gauge-fonts-and-sizes).

**Trip 3** provides a manually resettable set of four selectable virtual PIDs: **Trip 3 Distance**, **Trip 3 Drive Time**, **Trip 3 MPG**, and **Trip 3 Fuel Used**. Unlike the daily statistics, Trip 3 accumulates across sessions and midnight until explicitly reset. Distance and time use kilometers and seconds, while fuel used is expressed in gallons and fuel economy in MPG.

Trip 3 uses the existing fuel tracker's accepted trip samples and persistent `Fuel-Tracker.json` totals, without adding ECU PID requests. The [User Guide](docs/USER_GUIDE.md#guide-trip-3-manually-resettable-trip-totals) describes the available PIDs, conversions, and reset confirmation.

### Additional instrumentation refinements

**User Guide:** [Gauge fonts and sizes](docs/USER_GUIDE.md#guide-gauge-fonts-and-sizes) · [Cadillac theme](docs/USER_GUIDE.md#guide-cadillac-theme-and-font).

Version 3.17 also introduces adjustable gauge typography through Quick Controls, including round and horizontal font sizes and round tick-label positioning. The Cadillac V-Sport theme evolved toward white round-gauge marks, labels and units, with ice-blue horizontal marks and framing, white horizontal labels, and ice-blue View 1–4 labels.

---

## Phase 22 — Android Auto Test Screen
### November 2026 | Version 3.18

**Illustrated User Guide:** [Android Auto Test Screen](docs/USER_GUIDE.md#guide-android-auto-test-screen).

The phone's **Android Auto Test Screen** reproduces the proportions of the dashboard displayed in the vehicle, using the allocated Android Auto screen dimensions, display density, and font scale captured during a connection. The entire dashboard scales uniformly to fit the phone while retaining its aspect ratio, making it easier to evaluate gauge placement, typography, and spacing away from the vehicle.

The original phone preview remains available through **Reset Test Screen**. The [User Guide](docs/USER_GUIDE.md#guide-android-auto-test-screen) explains how to capture the vehicle's display characteristics, use the scaled preview, and return to the original phone preview.

---

## Phase 23 — Automatic Performance Logging and Monitoring Refinements
### November 2026 | Version 3.19

**Illustrated User Guide:** [Automatic Performance Logging](docs/USER_GUIDE.md#guide-automatic-performance-logging) · [Status indicators](docs/USER_GUIDE.md#guide-connection-indicators) · [Current diagnostic logging](docs/USER_GUIDE.md#guide-persistent-diagnostic-logs) · [Shared fuel accounting](docs/USER_GUIDE.md#guide-torque-session-trips-and-v-sport-daily-statistics).

While daily MIN/MAX and all-time PEAK records capture important individual readings, they do not tell the whole story of an acceleration event. I wanted to preserve the sequence leading into an event, the event itself, and the return to ordinary driving, without manually starting a recording.

**Automatic Performance Logging (APL)** extends the instrumentation with a separate event recorder. It monitors a fixed inventory of ten performance PIDs independently of the selected dashboard, reusing existing samples where possible. A rolling 50-row buffer, sampled at a target of 200 ms, retains approximately ten seconds of pre-trigger data.

When the engine speed, accelerator pedal position and engine load satisfy the configured event criteria and the source readings corroborate the condition, recording begins automatically. The event continues through the release confirmation and a five-second post-event period. Completed recordings are saved as CSV files in the Performance folder, with timestamps and quality information for each PID. This allows an event to be examined in context rather than treating every recorded number as a fresh ECU reading.

One of the important design considerations was protecting normal gauge responsiveness. Supplemental acquisition adapts to the observed source update cadence and can reduce or suspend its requests when gauge polling performance deteriorates. APL also responds to ECU connection, engine state and folder authorization. The shared header indicator communicates readiness or recording status without adding several competing icons to the instrument panel.

In 3.19.22–3.19.23, the APL Status menu separates Recording Stats from readiness and shows qualified buffer percentage as a live bar. A row qualifies only when all ten readings are usable; raw fullness is not a readiness metric. The ordinary event trigger remains independent of full telemetry qualification. [APL controls and recording stats](docs/USER_GUIDE.md#guide-apl-recording-stats).

The 3.19 development series also refined cumulative-fuel accounting, diagnostic freshness reporting, battery monitoring and daily log continuity. These improvements continue the same approach established in earlier phases: preserve meaningful data, understand the behavior of the underlying diagnostic system, and keep the display usable.

---

## Phase 24 — Automatic Android Auto Launch
### December 2026 | Version 3.20

**Illustrated User Guide:** [Automatic Android Auto launch](docs/USER_GUIDE.md#guide-automatic-android-auto-launch).

The goal of the original CTS-V installation was to have instrumentation ready without repeating a series of manual startup steps. Android Auto introduced a different challenge: starting a phone application or a background service is not the same as bringing its projected dashboard to the vehicle display.

To investigate this distinction, I connected the actual Samsung S10 to Google's Desktop Head Unit on a Windows computer. Comparing Android service records before and after a manual dashboard launch confirmed that the existing V-Sport background service and Android Auto's application-decoration service could already be available before the gauges were selected. A direct service-start test did not foreground the gauges.

The first implementation detected projection and connected to the host, but its interface check correctly stopped the request. The next revision handled the host's readiness callback, verified the returned interfaces, obtained the primary display region and requested the V-Sport car activity. The December 1 DHU test confirmed that the dashboard appeared automatically. The successful request completed in approximately 3.127 seconds after projection detection, including the intentional three-second delay.

Further DHU testing confirmed that switching to Maps does not cause V-Sport to reclaim the display, reconnecting triggers another automatic launch, and switching the feature off disables automatic launch. The controls are now grouped in the Android Auto section after Performance on the main phone settings screen, with **Respect Last Display** and no intentional startup delay. Both preferences and the last displayed state are included in the persistent AppState save/recovery mechanism.

Version 3.20.0 marks the introduction of Automatic Android Auto Launch as a major V-Sport Gauges feature. The launch sequence runs once per projection connection, preserves normal driver control and retains the user's selection through AppState recovery. Auto-Launch defaults to OFF on a fresh installation without saved state and supports Android Auto 18.0.664264-release. If initialization cannot complete, manual dashboard selection remains available.

---

## Phase 25 — Configurable Gauge Scales
### December 2026 | Version 3.21

**Illustrated User Guide:** [Selectable scales and Center Zero](docs/USER_GUIDE.md#guide-selectable-gauge-scales-and-center-zero).

I wanted each instrument's numeric labels and tick marks to suit the quantity being monitored. Selectable scales replace fixed Cadillac round-gauge ticks and provide configurable horizontal scales. The choices belong to each gauge, not a global setting. Negative-to-positive scales accommodate zero at the center; the subsequent 3.22 series adds the choice of a proportional scale.

---

## Phase 26 — Road Awareness and Trip Instrumentation
### December 2026 | Versions 3.22.0–3.22.18

**Illustrated User Guide:** [Road awareness](docs/USER_GUIDE.md#guide-posted-speed-limit-and-limit-delta) · [Offline archive](docs/USER_GUIDE.md#guide-offline-road-archive) · [Average speed and rolling efficiency](docs/USER_GUIDE.md#guide-average-speed-and-rolling-efficiency).

The dashboard now uses phone GPS and OpenStreetMap road geometry to provide a posted speed-limit sign, while the Speed Limit Delta virtual PID compares the mapped limit with validated OBD vehicle speed. A confirmed change in the posted limit pulses the sign for fifteen seconds. Shared GPS acquisition also supplies direction and a rolling mean-sea-level elevation reading. A steady yellow exclamation mark distinguishes unavailable road-data coverage after a failed download from the ordinary white unknown-limit sign. In 3.22, usable cached limits retained the white sign. The 3.23 series adds source-specific inset colors. Actual roadside signs remain authoritative.

Geographic coverage is cached to support driving without internet access. The archive uses compressed binary storage, capacity-based retention, and the authorized Documents folder for recovery across installations. Coverage becomes due for refresh after 24 hours, but continues to support offline matching until successfully replaced or evicted by capacity. See the User Guide for the archive filename and synchronization options.

The existing per-display Modifier Type and Time Window settings offer Smooth Transition, providing adjustable linear smoothing for fuel and trip virtual PIDs, with a suggested two-second transition for Rolling MPG, Trip 3 Efficiency Delta, Daily and Trip 3 MPG, and Daily, Trip 3 and Tank Average Speed. Modifiers are disabled by default and enabled only through the individual display configuration. It does not alter recorded values or request additional Torque data. [Presentation smoothing](docs/USER_GUIDE.md#guide-presentation-smoothing).

Trip instrumentation extends the existing cumulative accounting with Daily, Trip 3 and Tank average speed, a sixty-second rolling MPG calculation and Trip 3 Efficiency Delta. The latter compares recent economy with the accumulated trip, making changes in driving efficiency easier to see. Rolling MPG progressively fills its sixty-second window and continues during validated stationary operation using the existing cumulative fuel and distance readings.

Live Diagnostics now reports cached, expired and suspect data over rolling windows. The all-time PEAK numeric label uses a fifteen-second display interval; enlarged side gauges retain their outward placement to preserve the four central Views.

---

## Phase 27 — Official Road Databases and Source Comparison
### December 2026 | Versions 3.22.19–3.23.26

**Illustrated User Guide:** [Road Data settings](docs/USER_GUIDE.md#guide-road-data-settings) · [Source comparison](docs/USER_GUIDE.md#guide-road-source-comparison) · [Offline storage](docs/USER_GUIDE.md#guide-offline-road-archive).

- 3.22.19–3.23.4: shared download status, SQLite staging, indexed geographic lookup, persistent Road Data folder and Delaware acquisition.
- 3.23.5–3.23.17: Delaware live matching, Pennsylvania acquisition, bounded retries, missing-geometry rechecks and reference-coordinate checks.
- 3.23.18–3.23.22: reference results in Settings, state/OSM comparison, lower-limit selection, source-colored insets, Pennsylvania live matching, optional record-update metadata and OSM reference comparisons.
- 3.23.23–3.23.24: parallel lookup workers, performance summaries and a 300-foot / five-second buffer for amber and agreement statistics.
- 3.23.25–3.23.26: Maryland source preflight followed by shared acquisition and live matching; the temporary preflight option was removed.

Observed source counts were 16,162 Delaware records, 234,967 eligible Pennsylvania records and 5,807 eligible Maryland records. These are source observations, not fixed download targets or comparable measures of road mileage. The importer checks current counts and IDs and preserves the previous valid database if replacement fails. Maryland's 35 MPH reference is a source baseline, not independently verified against a roadside sign.

State downloads share one worker. Local matching and OSM matching run in parallel. Live Diagnostics reports comparable-source agreement; persistent logs record acquisition, comparisons, reference results and lookup timing. On-road agreement and performance remain subject to driving validation.

---

## Phase 28 — Performance Recording Playback
### December 2026 | Version 3.24

**Illustrated User Guide:** [Performance Playback](docs/USER_GUIDE.md#guide-apl-performance-playback) · [Recording Stats](docs/USER_GUIDE.md#guide-apl-recording-stats) · [Live Diagnostics](docs/USER_GUIDE.md#guide-live-diagnostics-display).

Saved APL recordings became viewable directly on the dashboard while stationary. Recording Stats provides an inventory of saved events; a green header pulse identifies a new recording until APL is selected. Playback presents power, torque, RPM, speed and gear along a shared timeline, with selectable channels, pause, replay and a rotary-controlled scrub track. Directional presses navigate the playback controls, and the scrub track advances by recorded samples. This brings the recorded sequence into the same instrumentation environment as the live gauges.

---

## Phase 29 — Background Instrumentation and Trip Accounting
### December 2026 | Version 3.25

**Illustrated User Guide:** [Background performance recording](docs/USER_GUIDE.md#guide-background-performance-recording) · [Fuel Summary Preview and remote starts](docs/USER_GUIDE.md#guide-fuel-summary-preview) · [Phone battery monitoring](docs/USER_GUIDE.md#guide-host-android-phone-battery-monitoring).

The goal of a dedicated Android phone is to preserve meaningful instrumentation even when another Android Auto application is visible. Dashboard 1 remains the background instrumentation source, and trip and fuel totals continue to share a persistent tracker. The current-tank preview brings those totals together without completing or resetting a tank. The preview includes a remote-start summary and notification preference.

---

## Phase 30 — Live Diagnostics and Acquisition Health
### December 2026 | Version 3.26

**Illustrated User Guide:** [Live Diagnostics](docs/USER_GUIDE.md#guide-live-diagnostics-display) · [Data quality and calculated power](docs/USER_GUIDE.md#guide-data-quality-and-calculated-power) · [Persistent diagnostic logs](docs/USER_GUIDE.md#guide-persistent-diagnostic-logs).

Live Diagnostics evolved from polling totals and individual timing measures to a view of the data stream, normalized PID health, learned timing and road-source agreement. The display distinguishes V-Sport's acquisition rate from Torque's reported peak read rate. Engine Run Time provides an additional diagnostic reading when supplied by Torque; the centered panel keeps the surrounding dashboard visible.

---

## Phase 31 — QueenInstaller: Bringing the Update Process Inside V-Sport Gauges
### December 2026 | Version 3.27

**Illustrated User Guide:** [QueenInstaller updates](docs/USER_GUIDE.md#guide-queeninstaller-updating-the-application) · [Quick Controls version selector](docs/USER_GUIDE.md#guide-version-footer).

### From an installation problem to an integrated feature

One of the most persistent challenges in developing V-Sport Gauges was not the instrumentation itself, but keeping the application updated on the dedicated Android Auto phone. With development moving rapidly, downloading an APK, opening a separate installer and working through phone-side prompts became a recurring interruption. Installing an update was only part of the challenge: the application also needed to remain available in the Android Auto launcher after the installation.

KingInstaller had been an important part of my original installation workflow. I initially explored the idea of a bridge that would allow V-Sport Gauges to download an update and hand it to KingInstaller. The more ambitious idea was to bring that capability into V-Sport Gauges itself, eliminating the separate application handoff. That became **QueenInstaller**, named in recognition of KingInstaller's role in the original installation process.

### Engineering a complete update experience

QueenInstaller is more than a download link or a shortcut to an external installer. It brings the release check, download, package validation, installation request and user controls together within V-Sport Gauges. Android's system package installer still performs the actual installation. The objective is a coherent, repeatable update process that respects the identity of the existing application.

Several considerations shaped the design:

- **Release discovery and recovery:** Check the project's GitHub release directly, download the APK from that release, and offer a deliberate reinstall when the installed version is already current.
- **Application identity and integrity:** Verify the downloaded APK belongs to V-Sport Gauges, matches the installed signing certificate and is not an older version before presenting it for installation.
- **In-place updates:** Replace the existing installation rather than requiring an uninstall and a separate fresh installation, preserving the user's configuration and accumulated records.
- **Optional hands-free confirmation:** With the user's explicit permission, confirm the selected, validated update without requiring an additional phone-screen tap. The confirmation is limited to the selected installation and does not approve unrelated installer prompts.
- **User control:** Retain the manual Android installation path and provide clear version, download and failure messages rather than leaving the user to navigate an uncertain handoff.

The persistence behind the development mattered. Each iteration had to address not just whether the APK installed, but whether V-Sport Gauges remained available to Android Auto afterward. On my dedicated Galaxy S10, the hands-free procedure worked through the Android Auto Test Screen; reopening V-Sport Gauges after installation was the remaining manual step. I subsequently rebooted the phone and confirmed that V-Sport Gauges was still present in the Android Auto launcher. That was an important milestone for the integrated approach.

### Bringing QueenInstaller into Quick Controls

The final experience is intentionally compact. Rather than adding another permanent menu entry, the bottom of Quick Controls is divided into **Close Menu** and a version selector. The selector displays the current version or highlights an available update; selecting it checks for updates and can offer installation or reinstallation. Centered ice-blue headings and thin separators distinguish titles from choices across the Quick Controls family.

QueenInstaller represents a significant progression in the project: V-Sport Gauges is no longer just the application being updated. It also manages its own update workflow, from release discovery through validated handoff to Android, while retaining explicit user choice. It is a practical improvement born from persistent real-world use and the decision to solve the complete problem rather than assemble another bridge.

---

<a name="phase-32--native-obd-making-v-sport-gauges-a-standalone-diagnostic-application"></a>

## Phase 32 — Native OBD: Making V-Sport Gauges a Standalone Vehicle Telemetry Application
### December 2026 | Versions 3.32–3.34

**Illustrated User Guide:** [OBD interface and data source](docs/USER_GUIDE.md#guide-obd-interface-and-data-source) · [Gauge configuration](docs/USER_GUIDE.md#guide-gauge-configuration).

### Christmas 2026 — The loss of a dependable source of vehicle telemetry

For many years, Torque Pro had been a remarkably capable and dependable source of live vehicle telemetry and engine data. It had provided the underlying OBD-II communication, custom PID definitions and calculated engine parameters on which my original Android Auto instrumentation was built. Its flexibility was one of the reasons V-Sport Gauges was possible in the first place.

That changed over Christmas 2026, when Torque Pro users began [reporting that the application had disappeared from Google Play and that existing paid installations were failing their license checks](https://www.reddit.com/r/Cartalk/comments/1ys4tbg/torque_pro_delisted/). On Christmas Day, my own installation on the dedicated Galaxy S10 would start normally, then close after approximately 30 seconds and return me to the Play Store. The Gauges application remained installed and functional, but the external application supplying its live engine and vehicle data was no longer dependable.

Temporary workarounds, including disabling the Google Play Store or temporarily disconnecting the phone from the internet, could allow Torque Pro to operate for limited periods. They did not provide a sustainable solution for a dedicated automotive installation designed to connect automatically, monitor the vehicle in the background and operate without driver intervention. An unexpected restart or another licensing failure could again leave the dashboard without live vehicle data.

## For my Escalade installation, this effectively marked the **end of Torque Pro's useful life as a dependable external dependency**. I did not want the future of V-Sport Gauges to depend on the availability or licensing of another application, nor did I want to build a permanent operating procedure around temporary workarounds. The decision was to integrate vehicle telemetry and engine data acquisition directly into V-Sport Gauges.

### From a companion application to integrated vehicle telemetry

The most significant architectural evolution since the project's beginnings was therefore bringing live vehicle telemetry and engine data into V-Sport Gauges itself. With the integrated **Native OBD interface**, V-Sport Gauges connects directly to the paired Bluetooth OBD-II adapter, acquires real-time vehicle and engine parameters, and supplies the Android Auto instrumentation without requiring Torque Pro. The focus remains on performance instrumentation: engine speed, vehicle speed, engine load, oil pressure, temperatures, and calculated horsepower and torque.

The transition introduced a vehicle-specific PID library for my Cadillac Escalade, including standard OBD-II and GM-enhanced definitions. The same configurable gauges, views and saved dashboard selections can display supported Native readings. The application has its own PID selector when operating in Native mode, rather than depending on Torque Pro for its list of parameters.

Beginning with version 3.34.0, Native OBD became the default source. The **OBD Interface** control provides explicit selection between Native OBD and Torque Pro, so the original Torque-based configuration remains available. Only the selected provider supplies vehicle data.

In my Escalade, this represents a change from a companion display for another application to a self-contained vehicle telemetry and performance instrumentation application that communicates with the vehicle itself.

---

# My Development and Testing Environment

**User Guide:** [Setup and troubleshooting](docs/USER_GUIDE.md#guide-troubleshooting).

| Component | Configuration |
|---|---|
| Vehicle | 2023 Cadillac Escalade Sport Platinum |
| Engine | GM 6.2L L87 V8 |
| Factory display | Cadillac OLED |
| Android phone | Samsung Galaxy S10 |
| Operating system | Android 12 |
| Projection interface | Android Auto |
| Diagnostic application | V-Sport Gauges Native OBD; optional Torque Pro |
| OBD-II adapter | Vgate vLinker BM Bluetooth |
| Development repository | RACMan2527/V-Sport-Gauges |

The application may work with other vehicles and configurations, although individual PIDs, performance characteristics, and Android Auto compatibility will vary.

---

# Installation and Configuration

V-Sport Gauges requires a compatible Bluetooth OBD-II interface for live vehicle data. **Torque Pro is not required when using Native OBD**, the default data source.

1. Pair a compatible Bluetooth Classic OBD-II adapter in Android Settings.
2. Download the appropriate APK from [V-Sport Gauges Releases](https://github.com/RACMan2527/V-Sport-Gauges/releases).
3. Install V-Sport Gauges and grant the required Android Bluetooth and Android Auto permissions.
4. On the phone, open the V-Sport Gauges settings menu → **OBD Interface**, enable **Use Native OBD** and select **Choose paired adapter**. Close Torque Pro if it is holding the adapter.
5. Configure the desired dashboards, gauges, PIDs, and display settings. Check supported PID availability for your vehicle.
6. Verify the displayed data against known vehicle readings before relying on calculated parameters.

If you prefer the original Torque-based source, install and configure [Torque Pro](https://play.google.com/store/apps/details?id=org.prowl.torque) and turn off **Use Native OBD**. See [OBD interface and data source](docs/USER_GUIDE.md#guide-obd-interface-and-data-source) for switching and reconnection.

For current setup steps, including folder authorization and file recovery, see [First-time setup and Documents folder access](docs/USER_GUIDE.md#guide-first-time-setup-and-documents-folder-access). For configuring instruments, see [Gauge configuration](docs/USER_GUIDE.md#guide-gauge-configuration).

For updates to an existing installation, see [QueenInstaller](docs/USER_GUIDE.md#guide-queeninstaller-updating-the-application). Android Auto installation requirements vary by Android version and device. The [original AA Torque documentation](https://github.com/agronick/aa-torque) provides additional background on installation and configuration.

---

# Development Philosophy

**User Guide:** [Data quality and calculated power](docs/USER_GUIDE.md#guide-data-quality-and-calculated-power).

This project began because I wanted something more personalized than the original AA Torque display.

What started as adjusting a few gauge tick marks became an extended process of improving the appearance, performance, accuracy, and usability of the application.

My approach has remained consistent:

**Make the gauges look right. Make them respond smoothly. Make the data meaningful. Keep the implementation as simple and reliable as practical.**

Many of the most satisfying improvements have involved small details: moving a gauge a few pixels, correcting a peak indicator, preserving a compass heading, or preventing a bad diagnostic reading from corrupting a record.

Those details collectively make the dashboard feel more like a cohesive instrument cluster.

The development continues through a collaboration in which I define and evaluate the requirements, and ChatGPT assists with implementation and technical problem-solving.

---

# Credits, Licensing & Disclaimer

**User Guide:** [Guide scope](docs/USER_GUIDE.md#guide-scope).

**Original software foundation:** [Kevin Agronick — AA Torque](https://github.com/agronick/aa-torque)

**Earlier development lineage:** [Chillout / jilleb — Performance Monitor](https://github.com/jilleb/mqb-pm), based on Martoreto's aa-stats.

**Native OBD transport:** [zakwakian — obd2-reader](https://github.com/zakwakian/obd2-reader) (MIT); adapted vehicle signal definitions from [OBDb — Cadillac Escalade](https://github.com/OBDb/Cadillac-Escalade) (CC BY-SA 4.0).

**V-Sport Gauges customization:** RACMan2527, with development assistance from ChatGPT.

This project retains its dependency on the original developers' contributions and is subject to applicable upstream open-source licensing and attribution requirements.

V-Sport Gauges is an independent personal customization project. It is not affiliated with, sponsored by, or endorsed by Cadillac, General Motors, Google, or the upstream developers.

Vehicle diagnostic data and calculated performance values are provided for informational purposes. Their accuracy depends on the vehicle, ECU, OBD-II adapter, diagnostic definitions, and configured calculations.

---

**V-Sport Gauges**

*Built upon the innovations of others. Developed through experimentation. Refined through real-world driving.*
