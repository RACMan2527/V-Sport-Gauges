# GM ignition investigation

VS-GM-Ignition.csv adapts two definitions from the [OBDb Escalade signalset](https://github.com/OBDb/Cadillac-Escalade/blob/9d279aa45df96f069e2e3cf0d93e84c2ca1ee313/signalsets/v3/default.json) by [OBDb contributors](https://github.com/OBDb). The converted CSV and adapted catalog data are licensed under [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/). Changes include selection, renaming and conversion to Torque raw byte equations.

Import the CSV as a predefined set in Torque Pro's extra PID manager. Keep the long names intact. Open Quick Controls → Diagnostics after importing. Close and reopen Diagnostics after changes. With the vehicle parked, compare ACC, starting, running, remote start, takeover and shutdown. Record the actual state and time for each observation. Dashes mean no usable fresh sample. Zero is a real byte. No value has a confirmed 2023 interpretation. Remove the two test definitions in Torque to opt out. If adapter errors or APL losses rise, close Diagnostics and remove the test definitions.

GM_IGNITION_CATALOG logs matched Torque IDs. GM_IGNITION_SAMPLE records changes and 15-second summaries. Only wall-clock timestamps with consistent before/after tokens from the current connection and at most three seconds old qualify. Remote start detection reflects fuel compensation recorded during this ECU connection. Raw bytes never drive session decisions.

## Catalog review

Run `python3 tools/gm_catalog.py Cadillac-Escalade 9d279aa45df96f069e2e3cf0d93e84c2ca1ee313 > review.json` from the repo root. The output is review data only. It preserves upstream signal formats and debug filters without treating them as model-year proof. No app polling or activation occurs. Verify definitions against dated vehicle responses and check licenses before preparing a consumer pack.
