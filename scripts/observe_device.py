#!/usr/bin/env python3
"""Read two Android snapshots. No settings writes, app launches, resets or raw output."""

import argparse
import json
import os
import re
import subprocess
import sys
import time
from typing import NamedTuple, Optional

PACKAGE = "org.touchgrass.nfcguard"


class ObservationError(Exception):
    pass


class Frames(NamedTuple):
    pid: int
    since: int
    total: int
    janky: int


class Battery(NamedTuple):
    discharging: bool
    level: int
    scale: int
    charge: Optional[int]


def field(raw, name, suffix=""):
    values = re.findall(r"^[ \t]*" + re.escape(name) + r":[ \t]*(\d{1,18})" + suffix + r"[ \t]*$",
                        raw, re.MULTILINE)
    return int(values[0]) if len(values) == 1 else None


def frames(raw):
    # Reject shared, partial and multi-process reports. Never combine counters
    # from the app with another PID or a vendor-specific per-window section.
    raw = raw.replace("\r", "")
    headers = re.findall(r"Graphics info for pid (\d{1,12}) \[([^\]\n]+)\]", raw)
    if len(headers) != 1 or headers[0][1] != PACKAGE:
        return None
    since = field(raw, "Stats since", r"[ \t]*ns")
    total = field(raw, "Total frames rendered")
    janky = field(raw, "Janky frames", r"(?:[ \t]*\([^\n)]*%\))?")
    if since is None or total is None or janky is None or janky > total:
        return None
    return Frames(int(headers[0][0]), since, total, janky)


def battery(raw):
    raw = raw.replace("\r", "")
    if "UPDATES STOPPED" in raw.upper() or not re.search(r"(?m)^\s*present: true\s*$", raw):
        return None
    level, scale, status = (field(raw, name) for name in ("level", "scale", "status"))
    if not scale or level is None or level > scale or status is None:
        return None
    powered = re.findall(r"(?m)^[ \t]*\w+ powered: (true|false)[ \t]*$", raw)
    # BatteryManager.BATTERY_STATUS_DISCHARGING = 3. A USB cable can charge
    # even when the phone appears idle. Report no discharge estimate then.
    discharging = status == 3 and bool(powered) and all(x == "false" for x in powered)
    charge = field(raw, "Charge counter")
    # Some devices return zero, a sentinel or unsupported units.
    return Battery(discharging, level, scale, charge if charge and charge < 2**31 - 1 else None)


def frame_change(before, after):
    if before is None or after is None:
        return {"status": "unavailable"}
    if before.pid != after.pid or before.since != after.since:
        return {"status": "process_or_window_changed"}
    total, janky = after.total - before.total, after.janky - before.janky
    if not 0 <= janky <= total:
        return {"status": "counters_inconsistent"}
    return {"status": "observed" if total else "no_new_frames", "frames": total,
            "janky_frames": janky, "janky_percent": round(100 * janky / total, 2) if total else None}


def battery_change(before, after):
    if before is None or after is None:
        return {"status": "unavailable"}
    if not before.discharging or not after.discharging:
        return {"status": "not_confirmed_discharging"}
    if before.scale != after.scale or after.level > before.level:
        return {"status": "counters_inconsistent"}
    charge_drop = None
    if before.charge is not None and after.charge is not None:
        if after.charge > before.charge:
            return {"status": "counters_inconsistent"}
        charge_drop = before.charge - after.charge
    return {"status": "observed", "level_drop_percentage_points":
            round(100 * (before.level - after.level) / before.scale, 3), "charge_drop_uah": charge_drop}


def adb(*args):
    # adb reads ANDROID_SERIAL from the environment. Never echo a device
    # identifier, a window name, output from a failing command or a raw dump.
    try:
        return subprocess.run(["adb", *args], check=True, capture_output=True, timeout=20,
                              encoding="utf-8", errors="replace").stdout.strip()
    except (OSError, subprocess.SubprocessError):
        raise ObservationError("ADB read failed. Check Platform Tools and the selected phone.") from None


def snapshot():
    return frames(adb("shell", "dumpsys", "gfxinfo", PACKAGE)), battery(adb("shell", "dumpsys", "battery"))


def observe(seconds, scenario):
    if not os.environ.get("ANDROID_SERIAL", "").strip():
        raise ObservationError("Select one authorized test phone with ANDROID_SERIAL.")
    if adb("get-state") != "device":
        raise ObservationError("The selected phone is unavailable.")
    if not adb("shell", "pm", "path", PACKAGE).startswith("package:"):
        raise ObservationError("Install Touch Grass on the test phone first.")
    start_frames, start_battery = snapshot()
    print("Observation started. Keep the chosen conditions steady.", file=sys.stderr)
    started = time.monotonic()
    time.sleep(seconds)
    end_frames, end_battery = snapshot()
    return {"scenario": scenario, "elapsed_seconds": round(time.monotonic() - started, 2),
            "app_rendering": frame_change(start_frames, end_frames),
            "whole_phone_battery": battery_change(start_battery, end_battery)}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dedicated-device", action="store_true", required=True,
                        help="Confirm that ANDROID_SERIAL selects your dedicated test phone")
    parser.add_argument("--seconds", type=int, required=True)
    parser.add_argument("--scenario", choices=["meadow", "focus-screen-on", "focus-screen-off", "idle"], required=True)
    args = parser.parse_args(argv)
    if not 1 <= args.seconds <= 86_400:
        parser.error("Choose 1 to 86400 seconds.")
    try:
        print(json.dumps(observe(args.seconds, args.scenario), indent=2))
    except ObservationError as error:
        print(error, file=sys.stderr)
        return 1
    except KeyboardInterrupt:
        print("Observation cancelled.", file=sys.stderr)
        return 130
    return 0


if __name__ == "__main__":
    sys.exit(main())
