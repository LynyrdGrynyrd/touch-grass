#!/usr/bin/env python3
"""Compare the processor time builds use, on one emulator, taking turns. Stands in for battery use."""

import argparse
import json
from pathlib import Path
import re
from statistics import median
import time

from run import ALLOWED, BLOCKED, OTHER, TG, Device, RigError, TouchGrass, session


TIMES = ("both_ms", "touch_grass_ms", "system_server_ms", "phone_ms")


def used(device):
    """Processor time so far of Touch Grass, system_server and everything on the phone, in ms."""
    busy = [int(ticks) for ticks in device.sh("head -n 1 /proc/stat").split()[1:9]]
    total = {"phone": (None, (sum(busy) - busy[3] - busy[4]) * 10)}  # Without idle and waiting for storage.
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
    own, system, phone = (after[name][1] - before[name][1] for name in (TG, "system_server", "phone"))
    return dict(zip(TIMES, (own + system, own, system, phone))) | {"seconds": round(took, 1)}


def switching(device, seconds, every):
    """Open two apps in turn, one every so many seconds."""
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        for app in (OTHER, ALLOWED):
            began = time.monotonic()
            device.start(app)
            time.sleep(max(0, every - (time.monotonic() - began)))


def memory(device):
    """Memory of Touch Grass in KB."""
    dump = device.sh(f"dumpsys meminfo {TG}")
    return {name: int(re.search(rf"{name}:\s+(\d+)", dump)[1])
            for name in ("TOTAL PSS", "Java Heap", "Native Heap", "Graphics")}


def while_up(device):
    """Its memory while its cover or card is up, or None if neither was all the time."""
    before, now = device.shows(TG), memory(device)
    return now if before and device.shows(TG) else None


def covering(device):
    """Memory with the card up, and with the cover on half of the screen, and processor time over 30 s of the latter."""
    device.start(BLOCKED)
    time.sleep(1.5)
    card = while_up(device)
    time.sleep(3)
    device.start(ALLOWED)
    time.sleep(1.5)
    device.sh(device.move_to_half(BLOCKED, 0))
    time.sleep(4)
    cost, cover = over(device, lambda: time.sleep(30)), while_up(device)
    device.sh(f"am force-stop {BLOCKED}; am force-stop {ALLOWED}")
    device.home()
    return {"card_kb": card, "cover_kb": cover, "cover_30_s": cost}


def left_open(device, seconds):
    """The blocked app is opened and nobody does anything about it. Either a cover stays up or the home screen does."""
    device.start(BLOCKED)
    time.sleep(5)
    covered = device.shows(TG)
    cost = over(device, lambda: time.sleep(seconds))
    return {"left_open": cost | {"covered": [covered, device.shows(TG)], "in_front": device.top()}}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--apks", type=Path, required=True, help="Folder with an APK for each build, and helpers")
    parser.add_argument("--build", nargs=2, required=True, action="append", metavar=("NAME", "COMMIT"))
    parser.add_argument("--image", required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--repeats", type=int, default=3)
    parser.add_argument("--left-open", type=int, metavar="SECONDS",
                        help="Only measure this long with a blocked app opened and left alone")
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-\d+", args.serial):
        parser.error("Only a disposable emulator: this replaces Touch Grass and its data")
    args.out.mkdir(parents=True, exist_ok=True)
    device = Device(args.serial, args.out)
    device.prepare(sorted((args.apks / "helpers").glob("*.apk")), freeform=False)

    results = {build: {"build": build, "commit": commit, "api": device.api, "image": args.image, "runs": []}
               for build, commit in args.build}
    for turn in range(args.repeats):
        # Swap who goes first, so that an emulator getting slower or faster favors neither.
        for build in results if turn % 2 == 0 else reversed(results):
            app = TouchGrass(device, args.apks / f"{build}.apk", accessibility=True)
            app.focus(session())
            device.settle()
            device.start(ALLOWED)
            time.sleep(10)
            run = left_open(device, args.left_open) if args.left_open else {
                "idle": over(device, lambda: time.sleep(60)),
                "switching_2_a_minute": over(device, lambda: switching(device, 60, 30)),
                "switching": over(device, lambda: switching(device, 60, 2))}
            if device.api > 28:  # Older versions don't sum it up.
                results[build].setdefault("rest_kb", []).append(memory(device))
            if not app.ready():
                raise RigError("The accessibility service went away while measuring")
            results[build]["runs"].append(run)
            if device.api > 30 and not build.startswith("old") and not args.left_open:  # The old build has no cover.
                results[build].setdefault("windows", []).append(covering(device))
            print(build, turn + 1, json.dumps(run), json.dumps(results[build].get("windows", [None])[-1]), flush=True)
    for build, result in results.items():
        result["median"] = {phase: {name: median(run[phase][name] for run in result["runs"])
                                    for name in TIMES}
                            for phase in result["runs"][0]}
    (args.out / f"cost-{args.image}{'-left-open' if args.left_open else ''}.json").write_text(json.dumps(list(results.values()), indent=1))


if __name__ == "__main__":
    main()
