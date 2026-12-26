# GM ignition investigation

VS-GM-Ignition.csv adapts two definitions from the [OBDb Escalade signalset](https://github.com/OBDb/Cadillac-Escalade/blob/9d279aa45df96f069e2e3cf0d93e84c2ca1ee313/signalsets/v3/default.json) by [OBDb contributors](https://github.com/OBDb). The converted CSV and adapted catalog data are licensed under [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/). Changes include selection, renaming and conversion to Torque raw byte equations.

VS-GM-Auto.csv uses the same source and license, with blank Torque headers and distinct names. Auto means Torque selects routing. It does not guarantee a different ECU request. Use one set at a time if Torque merges IDs. Keep the long names intact. Remove only the experimental VS definitions to opt out.

Import the CSV as a predefined set in Torque Pro. Open Quick Controls → GM PID Investigation to rescan. The background service checks the Torque catalog when connected and samples matched imports once per second. The page shows the raw value and sample clock time, or a reason. Compare parked ACC, normal start, remote start, takeover and shutdown. Zero is a valid byte. No interpretation is confirmed. Logs use GM_IGNITION_CATALOG and GM_IGNITION_SAMPLE. No direct OBD commands. Remove experimental definitions if errors rise.

## Catalog review

Run `python3 tools/gm_catalog.py Cadillac-Escalade 9d279aa45df96f069e2e3cf0d93e84c2ca1ee313 > review.json` from the repo root. The output is review data only. It preserves upstream signal formats and debug filters without treating them as model-year proof. No app polling or activation occurs. Verify definitions against dated vehicle responses and check licenses before preparing a consumer pack.
