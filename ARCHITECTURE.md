# Binding architecture requirement

Changes require explicit agreement with Roger Clary. This requirement governs the migration and future maintenance.

- Native OBD exclusively owns Bluetooth acquisition, scheduling, decoding and timestamping. No Torque Pro IPC, launch, restart, fallback or provider switching.
- An internal TelemetrySource supplies the PID Manager. The manager distributes observations to virtual calculations and consumers. Preserve sample time, identity, validation and recovery semantics. No consumer may initiate adapter reads.
- Gauges, fuel accounting, engine sessions, APL and diagnostics consume distributed data. Keep AFR validation downstream.
- The in-tree SpeedView Android library renders instruments only. It must remain independent of telemetry, vehicle connections and business logic.
- Preserve application identity, signing, saved PID identifiers, dashboard imports, settings, extrema, fuel and trip history. Legacy serialization names do not authorize external connections.
- Work stays on the migration branch through regression and vehicle acceptance. Reserve 4.0.0 for the agreed master promotion.
