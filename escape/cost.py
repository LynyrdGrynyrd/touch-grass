#!/usr/bin/env python3
"""Compare the processor time builds use, on one emulator, taking turns. Stands in for battery use."""

import argparse
from collections import Counter
import json
import os
from pathlib import Path
import re
from statistics import median
import time

from run import ALLOWED, BLOCKED, OTHER, TG, Device, RigError, TouchGrass, session


SCREEN_OFF_S = 15  # The phone's own screen timeout while that is measured.
LIT_S = 120       # So long it is watched. Touch Grass's picture comes to rest after 32 s.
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


def threads(device):
    """Processor time so far of each thread of system_server, in ms, by its number and name."""
    said = device.sh("su 0 sh -c 'cat /proc/$(pidof system_server)/task/*/stat'", check=False)  # Some end meanwhile.
    return {(number, name): sum(map(int, rest.split()[11:13])) * 10
            for number, name, rest in re.findall(r"^(\d+) \((.*)\) (.*)$", said, re.M)}


def spent(before, after):
    """What each kind of thread used in between, the busiest first. The time of one that has ended isn't known."""
    kinds = Counter()
    for (number, name), ms in after.items():
        kinds[re.sub(r"(:.*|[-\d]+)$", "", name)] += ms - before.get((number, name), 0)
    return {name: ms for name, ms in kinds.most_common() if ms}


def over(device, work):
    earlier = threads(device)
    before, began = used(device), time.monotonic()
    switches = work()
    after, took = used(device), time.monotonic() - began
    if any(before[name][0] != after[name][0] for name in before):
        raise RigError("A process restarted while its processor time was measured")
    later = threads(device)
    own, system, phone = (after[name][1] - before[name][1] for name in (TG, "system_server", "phone"))
    return dict(zip(TIMES, (own + system, own, system, phone))) | {
        "seconds": round(took, 1), "system_server_threads_ms": spent(earlier, later)} | (
        {"switches": switches} if switches else {})


def switching(device, seconds, every):
    """Open two apps in turn, one every so many seconds. Says how many times it did."""
    end, switches = time.monotonic() + seconds, 0
    while time.monotonic() < end:
        for app in (OTHER, ALLOWED):
            began = time.monotonic()
            device.start(app)
            switches += 1
            time.sleep(max(0, every - (time.monotonic() - began)))
    return switches


def against(old, runs):
    """Whether a build needs more than the old one, by every run of each: failed if that is beyond doubt, which is when
    even its lowest run is above old's highest, unclear if only its median is higher, and otherwise passed."""
    return "failed" if min(runs) > max(old) else "unclear" if median(runs) > median(old) else "passed"


def memory(device):
    """Memory of Touch Grass in KB."""
    dump = device.sh(f"dumpsys meminfo {TG}")
    # Android 10 calls the first one TOTAL.
    return {name: int(re.search(rf"{pattern}:\s+(\d+)", dump)[1]) for name, pattern in {
        "TOTAL PSS": "TOTAL(?: PSS)?", "Java Heap": "Java Heap", "Native Heap": "Native Heap", "Graphics": "Graphics"}.items()}


def while_up(device, up):
    """Its memory while its cover or card is up, or None if it wasn't all the time."""
    before, now = up(), memory(device)
    return now if before and up() else None


def covering(device):
    """Memory with the card up, and with the cover on half of the screen, and processor time over 30 s of the latter."""
    device.start(BLOCKED)
    time.sleep(1.5)
    # The card covers nothing, so only its window tells that it's there.
    card = while_up(device, lambda: device.shows(TG))
    time.sleep(3)
    device.start(ALLOWED)
    time.sleep(1.5)
    device.sh(device.move_to_half(BLOCKED, 0))
    time.sleep(4)
    cost, cover = over(device, lambda: time.sleep(30)), while_up(device, device.covered)
    device.sh(f"am force-stop {BLOCKED}; am force-stop {ALLOWED}")
    device.home()
    return {"card_kb": card, "cover_kb": cover, "cover_30_s": cost}


def left_open(device, seconds, still):
    """The blocked app is opened and nobody does anything about it. From then on, either a cover or the home screen stays.

    home_s is how many seconds after that each HOME went out, or None where Android doesn't log it."""
    def work():
        device.start(BLOCKED, f"--ez still {str(still).lower()}")
        time.sleep(seconds)

    opened = device.clocks()[0]
    cost = over(device, work)
    homes = [round((at - opened) / 1000, 1) for at in device.homes() if at >= opened] if device.notes_home else None
    return {"left_open": cost | {"home_s": homes, "covered_at_end": device.covered(), "in_front": device.top()}}


def lit(device, awake):
    """Open the blocked app, which may ask to keep the screen on, and leave the phone alone until the screen goes off.

    off_s is between which seconds after the app was opened that was, or None if it was still on in the end."""
    device.sh(f"input keyevent WAKEUP; wm dismiss-keyguard; am force-stop {BLOCKED}")
    device.home()
    # Charging would keep it on.
    device.sh(f"settings put system screen_off_timeout {SCREEN_OFF_S * 1000}; svc power stayon false")
    try:
        time.sleep(2)
        began = time.monotonic()
        device.start(BLOCKED, f"--ez awake {str(awake).lower()}")
        looks, on = [], 0
        while on < LIT_S:
            if "mWakefulness=Awake" not in device.sh("dumpsys power | grep -F mWakefulness="):
                return {"off_s": [on, round(time.monotonic() - began, 1)], "looks": looks}
            on = round(time.monotonic() - began, 1)
            if on >= 10 * (len(looks) + 1):
                looks.append({"s": on, "covered": device.covered(), "in_front": device.top()})
            time.sleep(1)
        return {"off_s": None, "looks": looks}
    finally:
        device.sh("settings put system screen_off_timeout 1800000; svc power stayon true; "
                  "input keyevent WAKEUP; wm dismiss-keyguard")


def screen_on(device, app, repeats):
    """How long a blocked app keeps the screen on. With focus off it has to, and without asking for it it must not."""
    app.load(session(active=False))
    device.settle()
    controls = {"awake": lit(device, True), "not_awake": lit(device, False)}
    runs = []
    for _ in range(repeats):
        app.focus(session())
        device.settle()
        runs.append(lit(device, True))
        if not app.ready():
            raise RigError("The accessibility service went away while measuring")
    return {"controls": controls, "runs": runs,
            "proven": controls["awake"]["off_s"] is None and controls["not_awake"]["off_s"] is not None}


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
    parser.add_argument("--still", action="store_true", help="That app stands still, so what it uses itself is left out")
    parser.add_argument("--screen-on", action="store_true",
                        help="Only measure how long a blocked app that asks for it keeps the screen on")
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-\d+", args.serial):
        parser.error("Only a disposable emulator: this replaces Touch Grass and its data")
    args.out.mkdir(parents=True, exist_ok=True)
    device = Device(args.serial, args.out)
    device.prepare(sorted((args.apks / "helpers").glob("*.apk")), freeform=False)

    results = {build: {"build": build, "commit": commit, "rig_commit": os.environ.get("GITHUB_SHA"), "api": device.api, "image": args.image, "runs": []}
               for build, commit in args.build}
    if args.screen_on:
        for build, result in results.items():
            measure = lambda: screen_on(device, TouchGrass(device, args.apks / f"{build}.apk", accessibility=True), args.repeats)
            try:
                result |= measure()
            except RigError as error:
                # In run 53148007314 Android 10 once refused to start the service again. It does for an app that is installed anew.
                print(build, error, "- once more", flush=True)
                result |= measure() | {"again_because": str(error)}
            print(build, json.dumps(result), flush=True)
        (args.out / f"cost-{args.image}-screen-on.json").write_text(json.dumps(list(results.values()), indent=1))
        return
    for turn in range(args.repeats):
        # Swap who goes first, so that an emulator getting slower or faster favors neither.
        for build in results if turn % 2 == 0 else reversed(results):
            app = TouchGrass(device, args.apks / f"{build}.apk", accessibility=True)
            app.focus(session())
            device.settle()
            device.start(ALLOWED)
            time.sleep(10)
            run = left_open(device, args.left_open, args.still) if args.left_open else {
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
        result["per_switch"] = {phase: {name: round(median(run[phase][name] / run[phase]["switches"] for run in result["runs"]), 1)
                                        for name in TIMES}
                                for phase, first in result["runs"][0].items() if "switches" in first}
        names = {name for run in result["runs"] for phase in run.values() for name in phase["system_server_threads_ms"]}
        result["system_server_threads_ms"] = {phase: {name: ms for name, ms in Counter({
            name: median(run[phase]["system_server_threads_ms"].get(name, 0) for run in result["runs"])
            for name in names}).most_common() if ms} for phase in result["runs"][0]}
        old = results.get("old-release")
        if old and result is not old:
            # A blocked app that goes on behind a cover uses the battery too.
            result["against_old"] = {phase: {name: against(*([run[phase][name] for run in tried["runs"]] for tried in (old, result)))
                                             for name in (("both_ms", "phone_ms") if args.left_open else ("both_ms",))}
                                     for phase in result["runs"][0]}
        print(build, json.dumps({key: result.get(key) for key in (
            "median", "per_switch", "system_server_threads_ms", "against_old")}), flush=True)
    (args.out / f"cost-{args.image}{'-left-open' if args.left_open else ''}{'-still' if args.still else ''}.json").write_text(json.dumps(list(results.values()), indent=1))


if __name__ == "__main__":
    main()
