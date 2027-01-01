"""What a force stop of Touch Grass leaves of its blocking. This only reads and judges nothing:

python3 -B escape/force_stop.py --serial emulator-5554 --apk touch-grass.apk --helpers DIR --image 34 --out DIR"""

import argparse
import json
from pathlib import Path
import re
import time

from run import BLOCKED, DETECTOR, MAIN, OPEN, TG, Device, TouchGrass, session

WAITS_S = 0, 10, 60  # Before looking. Each time focus is started again and Touch Grass stopped again.


def look(device, name):
    """What Android says about Touch Grass's accessibility service and the app. The whole answer is kept."""
    said = device.sh("dumpsys accessibility")
    (device.out / f"{name}.txt").write_text(said)
    listed = lambda kind: next((DETECTOR.split("/")[0] in line for line in said.splitlines()
                                if line.strip().lower().startswith(kind)), None)  # Older versions don't say.
    return {"in_the_setting": DETECTOR in device.sh("settings get secure enabled_accessibility_services"),
            "accessibility_on": device.sh("settings get secure accessibility_enabled").strip() == "1",
            "enabled": listed("enabled services"), "bound": "Service[label=Touch Grass," in said,
            "runs": bool(device.sh(f"pidof {TG}", check=False).strip()),
            "stopped": re.findall(r"stopped=(\w+)", device.sh(f"dumpsys package {TG}"))[:1] == ["true"]}


def opens(device, name):
    """For how long the blocked app can be used when it is opened now and left open for 8 s."""
    used = device.probe(name, 9_000, ["taps off", "wait 500", "mark", OPEN, "wait 300", "taps on"]).blocked(BLOCKED)
    return {key: used[key] for key in ("longest_ms", "longest_upper_ms", "window_ms")}


def check(device, app, wait):
    app.focus(session())  # Proves that it blocks.
    device.home()
    found = {"wait_s": wait, "before": look(device, f"before-{wait}")}
    device.sh(f"am force-stop {TG}")
    time.sleep(wait)
    found |= {"after": look(device, f"after-{wait}"), "use": opens(device, f"use-{wait}"),
              "after_use": look(device, f"after-use-{wait}")}
    # Whether it helps to open Touch Grass once.
    device.start(TG, "", MAIN)
    time.sleep(5)
    device.home()
    return found | {"opened_again": look(device, f"opened-again-{wait}"), "use_then": opens(device, f"use-then-{wait}")}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--apk", type=Path, required=True)
    parser.add_argument("--helpers", type=Path, required=True)
    parser.add_argument("--image", required=True)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-\d+", args.serial):
        parser.error("Only a disposable emulator: this replaces Touch Grass and its data")
    args.out.mkdir(parents=True, exist_ok=True)
    device = Device(args.serial, args.out)
    device.prepare(sorted(args.helpers.glob("*.apk")), freeform=False)
    app = TouchGrass(device, args.apk, True)
    found = {"image": args.image, "api": device.api, "tries": [check(device, app, wait) for wait in WAITS_S]}
    (args.out / f"force-stop-{args.image}.json").write_text(json.dumps(found, indent=1))
    print(json.dumps(found, indent=1))


if __name__ == "__main__":
    main()
