"""Build an offline review catalog from pinned OBDb GM signalsets. Python 3.9+."""
import argparse
import json
import re
import urllib.request
from pathlib import Path

MODELS = ("Cadillac-Escalade", "GMC-Sierra-1500", "Chevrolet-Silverado-1500")
LICENSE = "https://creativecommons.org/licenses/by-sa/4.0/"


def catalog(data, model, revision):
    if model not in MODELS or not re.fullmatch("[a-f0-9]{40}", revision):
        raise ValueError("Choose a supported model and a full Git commit SHA")
    records = []
    for c in data["commands"]:
        cmd = c.get("cmd", {})
        if set(cmd) != {"22"} or not re.fullmatch("[0-9A-F]{4}", str(cmd["22"])):
            continue
        if (c.get("hdr"), c.get("rax")) not in (("7E0", "7E8"), ("7E2", "7EA")):
            continue
        for signal in c["signals"]:
            records.append(dict(model=model, header=c["hdr"], response=c["rax"],
                                did=str(cmd["22"]), signal=signal,
                                sourceFilter=c.get("dbgfilter"), enabled=False,
                                status="unverified"))
    return dict(source=f"https://github.com/OBDb/{model}/blob/{revision}/signalsets/v3/default.json",
                attribution="OBDb contributors (https://github.com/OBDb), filtered and reformatted",
                license=LICENSE, notice=data.get("notice"), records=records)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model", choices=MODELS)
    parser.add_argument("revision", type=lambda s: s if re.fullmatch("[a-f0-9]{40}", s)
                        else parser.error("Expected a full commit SHA"))
    parser.add_argument("--local", type=Path, help="Use the corresponding saved signalset")
    args = parser.parse_args()
    if args.local:
        raw = args.local.read_bytes()
    else:
        url = f"https://raw.githubusercontent.com/OBDb/{args.model}/{args.revision}/signalsets/v3/default.json"
        with urllib.request.urlopen(url, timeout=15) as response:
            raw = response.read(4000001)
    if len(raw) > 4000000:
        parser.error("Signalset exceeds 4 MB")
    print(json.dumps(catalog(json.loads(raw), args.model, args.revision), indent=2))
