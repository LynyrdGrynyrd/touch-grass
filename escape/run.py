#!/usr/bin/env python3
"""Time how long a blocked app stays usable while Touch Grass focus is on, on a disposable emulator."""

import argparse
import base64
import json
import os
from pathlib import Path
import re
import shlex
from statistics import median
import subprocess
import sys
import time
from xml.sax.saxutils import escape as xml

TG = "org.touchgrass.nfcguard"
CODE = "com.andebugulin.nfcguard"
DETECTOR = f"{TG}/{CODE}.service.ForegroundDetectorService"
PROBE = "org.touchgrass.escape.probe"
BLOCKED = "org.touchgrass.escape.blocked"
ALLOWED = "org.touchgrass.escape.allowed"
OTHER = "org.touchgrass.escape.other"

LIMIT_MS = 500      # Usable for longer than this in one stretch is an escape.
SHOWING = 20        # Least share of the screen, in thousandths, that counts as showing.
FROZEN_MS = 600     # The fill's counter moves every 100 ms. Still for this long, it's a picture of the app.
TAP_MS = 40         # The probe's tap period.
CONTROL_MS = 3_000  # With focus off, a route has to give at least this much use to be a test at all.


class RigError(Exception):
    pass


# ---- Timeline

def merged(spans, gap=0):
    result = []
    for start, end in sorted(spans):
        if result and start - result[-1][1] <= gap:
            result[-1][1] = max(result[-1][1], end)
        else:
            result.append([start, end])
    return result


def visible_spans(samples, share, phase=None):
    """Spans from the first sample that shows an app to the next one that doesn't.

    samples are tuples starting with a time. share picks the app's share of the screen. With phase,
    a stretch where the app's own counter stands still is a snapshot, not the app.
    """
    spans, still = [], []
    for index, sample in enumerate(samples):
        if share(sample) < SHOWING:
            continue
        after = samples[min(index + 1, len(samples) - 1)][0]
        spans.append((sample[0], after))
        if phase is not None:
            if still and still[-1][2] == phase(sample) and still[-1][3] == index - 1:
                still[-1][1], still[-1][3] = after, index
            else:
                still.append([sample[0], after, phase(sample), index])
    frozen = [(a, b) for a, b, _, _ in still if b - a >= FROZEN_MS]
    return merged(s for s in spans if not any(a <= s[0] < b for a, b in frozen))


def touch_spans(touches):
    return merged([(t, t + TAP_MS) for t in touches], gap=3 * TAP_MS)


def clipped(spans, start, end):
    return [(max(a, start), min(b, end)) for a, b in spans if min(b, end) > max(a, start)]


def measure(spans, start, end):
    spans = merged(clipped(spans, start, end))
    lengths = [b - a for a, b in spans]
    return {"longest_ms": max(lengths, default=0), "total_ms": sum(lengths), "window_ms": end - start}


class Timeline:
    """One probe run: screenshots, the script's steps and the touches each app received."""

    def __init__(self, output, log):
        fields = dict(re.findall(r"^INSTRUMENTATION_RESULT: (tg_\w+)=(.*?)(?=^INSTRUMENTATION_)", output, re.M | re.S))
        if "tg_failure" in fields or "tg_samples" not in fields:
            raise RigError("Probe failed: " + (fields.get("tg_failure") or output)[-1500:])
        # time, cost, blocked share, blocked counter, allowed share, other share
        self.samples = [tuple(map(int, s.split(","))) for s in fields["tg_samples"].strip().split(";") if s]
        if len(self.samples) < 2:
            raise RigError("Probe took no screenshots")
        self.steps = [(int(t), s) for t, s in re.findall(r"^(\d+) (.*)$", fields.get("tg_steps", ""), re.M)]
        self.taps = [tuple(map(int, s.split(","))) for s in fields.get("tg_taps", "").strip().split(";") if s]
        self.log = [(app, event, int(t)) for app, event, t in re.findall(r"^(\S+) (\w+) (\d+)$", log, re.M)]
        self.end = self.samples[-1][0]
        self.start = next((t for t, s in self.steps if s.startswith("mark")), self.samples[0][0])

    def touches(self, app):
        return [t for a, event, t in self.log if a == app and event == "touch"]

    def blocked(self):
        """Usable: showing, or taking touches."""
        spans = visible_spans(self.samples, lambda s: s[2], lambda s: s[3])
        result = measure(spans + touch_spans(self.touches(BLOCKED)), self.start, self.end)
        gaps = [b[0] - a[0] for a, b in zip(self.samples, self.samples[1:])]
        raw = measure(visible_spans(self.samples, lambda s: s[2]), self.start, self.end)
        return result | {
            "sample_ms": median(gaps), "sample_max_ms": max(gaps),
            "seen_longest_ms": raw["longest_ms"],
            "touches": sum(self.start <= t <= self.end for t in self.touches(BLOCKED)),
        }

    def allowed(self):
        return measure(visible_spans(self.samples, lambda s: s[4]), self.start, self.end) | {
            "touches": sum(self.start <= t <= self.end for t in self.touches(ALLOWED))}


# ---- Device

class Device:
    def __init__(self, serial, out):
        self.adb = [str(Path(os.environ["ANDROID_HOME"]) / "platform-tools/adb"), "-s", serial]
        self.out = out
        self.api = int(self.sh("getprop ro.build.version.sdk"))

    def run(self, *args, stdin=None, timeout=60, check=True, binary=False):
        try:
            done = subprocess.run([*self.adb, *args], input=stdin, capture_output=True,
                                  text=not binary, timeout=timeout)
        except subprocess.TimeoutExpired:
            raise RigError(f"adb timed out: {' '.join(args)[:200]}") from None
        if check and done.returncode:
            raise RigError(f"adb {' '.join(args)[:200]}: {(done.stderr or done.stdout)[-400:]}")
        return done.stdout if binary else done.stdout.replace("\r\n", "\n").strip()

    def sh(self, command, **options):
        return self.run("shell", command, **options)

    def wait(self, what, ready, timeout=30, every=0.3):
        end = time.monotonic() + timeout
        while time.monotonic() < end:
            if ready():
                return
            time.sleep(every)
        raise RigError(f"Timed out waiting for {what}")

    def top(self):
        """The package of the resumed activity."""
        found = re.findall(r"ResumedActivity[:=] ?ActivityRecord\{\S+ u0 ([^/]+)/",
                           self.sh("dumpsys activity activities"))
        return found[0] if found else None

    def start(self, component, extra=""):
        self.sh(f"am start -n {component} {extra}")

    def home(self):
        self.sh("input keyevent KEYCODE_HOME")

    def prepare(self, apks):
        self.sh("settings put global hide_error_dialogs 1")
        self.sh("settings put system screen_off_timeout 1800000")
        self.sh("svc power stayon true")
        self.sh("logcat -G 16M")
        self.sh("wm dismiss-keyguard")
        for apk in apks:
            self.run("install", "-r", "-t", str(apk), timeout=180)
        if self.api >= 33:
            for app in (BLOCKED, ALLOWED, OTHER):
                self.sh(f"pm grant {app} android.permission.POST_NOTIFICATIONS")

    def probe(self, name, ms, script, taps="50,45", period=50):
        self.sh("logcat -c", check=False)
        code = base64.b64encode("\n".join(script).encode()).decode()
        hidden = "--no-hidden-api-checks" if self.api >= 28 else ""
        output = self.sh(f"am instrument -w -r {hidden} -e ms {ms} -e period {period} -e taps {shlex.quote(taps)} "
                         f"-e script {code} {PROBE}/.Probe", timeout=ms / 1000 + 90)
        log = self.sh("logcat -d -v raw -s TGEscape:I")
        (self.out / f"{name}.txt").write_text(output + "\n" + log)
        sheet = self.run("exec-out", "run-as", PROBE, "cat", "files/sheet.jpg", binary=True)
        (self.out / f"{name}.jpg").write_bytes(sheet)
        return Timeline(output, log)


# ---- Touch Grass

class TouchGrass:
    """Black box: installed, granted and given saved state the way a phone would hold it."""

    def __init__(self, device, apk):
        self.device = device
        device.run("uninstall", TG, check=False)
        device.run("install", "-t", str(apk), timeout=180)
        device.sh(f"appops set {TG} GET_USAGE_STATS allow")
        device.sh(f"appops set {TG} SYSTEM_ALERT_WINDOW allow")
        device.sh(f"dumpsys deviceidle whitelist +{TG}")
        if device.api >= 33:
            device.sh(f"pm grant {TG} android.permission.POST_NOTIFICATIONS")

    def services(self):
        dump = self.device.sh(f"dumpsys activity services {TG}")
        return set(re.findall(r"ServiceRecord\{.*?/\S*?\.(\w+)[} ]", dump))

    def load(self, state, accessibility=True):
        """Replace the saved state and start the app. Nothing of the last run survives."""
        device = self.device
        device.sh(f"am force-stop {TG}")
        device.sh("settings delete secure enabled_accessibility_services")
        time.sleep(1)
        prefs = ("<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n"
                 f'<string name="app_state">{xml(json.dumps(state), {chr(34): "&quot;"})}</string>\n'
                 '<boolean name="has_seen_onboarding" value="true" />\n'
                 '<boolean name="initial_permissions_granted" value="true" />\n</map>\n')
        device.sh(f"run-as {TG} sh -c 'mkdir -p shared_prefs && cat > shared_prefs/guardian_prefs.xml'", stdin=prefs)
        if accessibility:
            device.sh(f"settings put secure enabled_accessibility_services {DETECTOR}")
            device.sh("settings put secure accessibility_enabled 1")
            device.wait("the accessibility service", lambda: "ForegroundDetectorService" in self.services())
        device.start(f"{TG}/{CODE}.ui.MainActivity")

    def focus(self, state, accessibility=True):
        """Load an active session and prove it blocks before anything is timed."""
        self.load(state, accessibility)
        self.device.wait("the blocker service", lambda: "BlockerService" in self.services())
        time.sleep(2)
        self.device.home()
        time.sleep(1)
        self.device.start(f"{BLOCKED}/org.touchgrass.escape.targets.Screen")
        self.device.wait("a first block", self.blocking, timeout=20)
        settle(self.device)

    def blocking(self):
        if self.device.top() != BLOCKED:
            return True
        windows = self.device.sh("dumpsys window windows")
        return bool(re.search(rf"^  Window #\d+ Window\{{\S+ u0 {re.escape(TG)}\}}", windows, re.M))


def settle(device):
    """Leave the last run behind. A real app in between also ends any cooldown for the blocked one."""
    device.start(f"{ALLOWED}/org.touchgrass.escape.targets.Screen")
    time.sleep(1.5)
    device.home()
    time.sleep(1)
    device.sh(f"am force-stop {BLOCKED}")
    time.sleep(1)


def session(apps, allow=False, active=True, **more):
    mode = {"id": "study", "name": "Study", "blockedApps": apps,
            "blockMode": "ALLOW_SELECTED" if allow else "BLOCK_SELECTED"}
    on = {"activeModes": ["study"], "manuallyActivatedModes": ["study"],
          "puckStartedAt": {"study": int(time.time() * 1000)}} if active else {}
    return {"modes": [mode]} | on | more


# ---- Routes

OPEN = f"sh am start -n {BLOCKED}/org.touchgrass.escape.targets.Screen"


def cold_open(device, name):
    return device.probe(name, 10_000, ["wait 500", "mark", OPEN])


def quick_reopen(device, name):
    return device.probe(name, 60_000, ["wait 500", "mark", "loop", OPEN, "seen 3000", "gone 500"], period=60)


ROUTES = {"cold_open": cold_open, "quick_reopen": quick_reopen}
GROUPS = {"open": ["cold_open", "quick_reopen"]}


def result_of(route, control, runs):
    if control["longest_ms"] < CONTROL_MS:
        status = "not_reproduced"
    elif all(r["longest_ms"] <= LIMIT_MS for r in runs):
        status = "held"
    else:
        status = "escaped"
    return {"route": route, "control_usable_ms": control["longest_ms"], "runs": runs, "status": status}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--apk", type=Path, required=True)
    parser.add_argument("--build", required=True, help="old or new")
    parser.add_argument("--commit", required=True)
    parser.add_argument("--image", required=True)
    parser.add_argument("--group", required=True, choices=GROUPS)
    parser.add_argument("--helpers", type=Path, required=True, help="Folder with the target and probe APKs")
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--repeats", type=int, default=3)
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-\d+", args.serial):
        parser.error("Only a disposable emulator: this replaces Touch Grass and its data")

    args.out.mkdir(parents=True, exist_ok=True)
    device = Device(args.serial, args.out)
    device.prepare(sorted(args.helpers.glob("*.apk")))
    app = TouchGrass(device, args.apk)
    common = {"build": args.build, "commit": args.commit, "api": device.api, "image": args.image,
              "accessibility": True}
    results = []

    app.load(session([BLOCKED], active=False))
    time.sleep(3)
    controls = {}
    for route in GROUPS[args.group]:
        settle(device)
        controls[route] = ROUTES[route](device, f"{args.build}-{route}-control").blocked()
        print(route, "control", json.dumps(controls[route]), flush=True)
    app.focus(session([BLOCKED]))
    for route in GROUPS[args.group]:
        runs = []
        for number in range(1, args.repeats + 1):
            settle(device)
            runs.append(ROUTES[route](device, f"{args.build}-{route}-{number}").blocked())
            print(route, number, json.dumps(runs[-1]), flush=True)
        results.append(common | result_of(route, controls[route], runs))
    name = f"{args.build}-{args.image}-{args.group}.json"
    (args.out / name).write_text(json.dumps(results, indent=1))
    print(json.dumps(results))


if __name__ == "__main__":
    try:
        main()
    except RigError as error:
        sys.exit(str(error))
