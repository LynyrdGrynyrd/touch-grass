#!/usr/bin/env python3
"""Compare the processor time two builds use, on one emulator, taking turns. Stands in for battery use."""

import argparse
import json
from pathlib import Path
import re
from statistics import median
import time

from run import ALLOWED, OTHER, TG, Device, RigError, TouchGrass, session


def used(device):
    """Processor time so far of Touch Grass and system_server, in ms."""
    total = {}
    for name in (TG, "system_server"):
        pid = device.sh(f"pidof {name}")
        fields = device.sh(f"su 0 cat /proc/{pid}/stat").rsplit(")", 1)[1].split()
        total[name] = (pid, (int(fields[11]) + int(fields[12])) * 10)  # utime and stime, 100 ticks a second.
    return total


def over(device, work):
    before, began = used(device), time.monotonic()
    work()
    after, took = used(device), time.monotonic() - began
    if any(before[name][0] != after[name][0] for name in before):
        raise RigError("A process restarted while its processor time was measured")
    own, system = (after[name][1] - before[name][1] for name in (TG, "system_server"))
    return {"both_ms": own + system, "touch_grass_ms": own, "system_server_ms": system, "seconds": round(took, 1)}


def switching(device, seconds, every):
    """Open two apps in turn, one every so many seconds."""
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        for app in (OTHER, ALLOWED):
            began = time.monotonic()
            device.start(app)
            time.sleep(max(0, every - (time.monotonic() - began)))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--apks", type=Path, required=True, help="Folder with old.apk, new.apk and helpers")
    parser.add_argument("--commit", nargs=2, required=True, metavar=("OLD", "NEW"))
    parser.add_argument("--image", required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--repeats", type=int, default=3)
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-\d+", args.serial):
        parser.error("Only a disposable emulator: this replaces Touch Grass and its data")
    args.out.mkdir(parents=True, exist_ok=True)
    device = Device(args.serial, args.out)
    device.prepare(sorted((args.apks / "helpers").glob("*.apk")), freeform=False)

    results = {build: {"build": build, "commit": commit, "api": device.api, "image": args.image, "runs": []}
               for build, commit in zip(("old", "new"), args.commit)}
    for turn in range(args.repeats):
        # Swap who goes first, so that an emulator getting slower or faster favors neither.
        for build in ("old", "new") if turn % 2 == 0 else ("new", "old"):
            app = TouchGrass(device, args.apks / f"{build}.apk", accessibility=True)
            app.focus(session())
            device.settle()
            device.start(ALLOWED)
            time.sleep(10)
            run = {"idle": over(device, lambda: time.sleep(60)),
                   "switching_2_a_minute": over(device, lambda: switching(device, 60, 30)),
                   "switching": over(device, lambda: switching(device, 60, 2))}
            if not app.ready():
                raise RigError("The accessibility service went away while measuring")
            results[build]["runs"].append(run)
            print(build, turn + 1, json.dumps(run), flush=True)
    for build, result in results.items():
        result["median"] = {phase: {name: median(run[phase][name] for run in result["runs"])
                                    for name in ("both_ms", "touch_grass_ms", "system_server_ms")}
                            for phase in result["runs"][0]}
    (args.out / f"cost-{args.image}.json").write_text(json.dumps(list(results.values()), indent=1))


if __name__ == "__main__":
    main()
