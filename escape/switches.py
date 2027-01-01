#!/usr/bin/env python3
"""Switch between apps at random while focus is on, and count how often an allowed one was blocked.

Example: python3 escape/switches.py --serial emulator-5554 --apk new.apk --build new-release --commit abc
         --image 34 --helpers helpers --out switches --job 1

A block of switches follows from the seed, the job and its own number, and the results name all three. To play a block
with a fault again, add --off 0 --blocks 1 --first and its number. Its steps are the same then, but not how long
Android takes for them.

To add up the results of several jobs: python3 escape/switches.py --total FOLDER"""

import argparse
from collections import Counter
from itertools import groupby
import json
import math
from pathlib import Path
import random
import re
import sys
import time

from run import (ALLOWED, BLOCKED, CLOCK_MS, DIALER, EMERGENCY, LIMIT_MS, MAIN, OTHER, SCREEN, SERVICE, WHOLE, Device, RigError,
                 TouchGrass, attempt, five, halves, look, middle, play_steps, session, typed)
from timeline import NEARLY_ALL, SHOWING, clipped, longest

# How often each comes up, out of 100.
OFTEN = {"allowed": 18, "other": 14, "phone": 12, "emergency": 10, "settings": 8, "video": 2,
         "blocked": 24, "home": 4, "recents": 3, "shade": 3, "turn": 2}
GOOD = {"allowed", "other", "phone", "emergency", "settings"}  # What has to stay in front, and uncovered.
SWITCHES = 100       # In a block. The sheet of pictures has one about every two seconds then.
SHORTEST_MS, LONGEST_MS = 50, 3_000
COMES_MS = 1_000     # On all six versions 9 of 10 starts of an allowed app took less than 600 ms.
TYPING_MS = 1_500    # The emergency dialer is there by then. Before, the touch would meet whatever was below.
SPLIT_MS = 2_500     # So long a split screen takes to settle, as in the rig's other routes.
LATE_MS = 500        # A HOME can come this long after the command that sent the key.
HALF = 150           # Least share of the screen, in thousandths, of an app beside another one.
SPLITS = ("two allowed", "blocked above", "blocked below")
STARTS = {"allowed": f"-n {ALLOWED}/{SCREEN}", "other": f"-n {OTHER}/{SCREEN}", "phone": DIALER, "emergency": EMERGENCY,
          "settings": "-a android.settings.SETTINGS", "blocked": f"-n {BLOCKED}/{SCREEN}"}
TARGETS = {ALLOWED: "allowed", OTHER: "other", BLOCKED: "blocked"}
# Whose screen it is, by its class. The target apps have the same one and log for themselves.
NAMES = (("emergency", "(?i)emergencydialer"), ("phone", "(?i)dialer"), ("settings", r"com\.android\.settings"),
         ("Touch Grass", re.escape(MAIN)), ("home", "(?i)launcher"))


# ---- What to do


def plan(rng):
    """The switches of a block: what comes next, and for how many ms it stays."""
    switches, left = [], 0  # How many more switches the small video window stays for.
    while len(switches) < SWITCHES or left:
        thing = rng.choices(list(OFTEN), OFTEN.values())[0]
        # As many between 50 and 100 ms as between 1.5 and 3 s.
        stay = round(math.exp(rng.uniform(math.log(SHORTEST_MS), math.log(LONGEST_MS))))
        if thing == "emergency" and rng.random() < 0.5:
            thing = "digit"
        elif left and thing in ("other", "video"):
            thing = "allowed"  # Opening the app would end its small window.
        elif thing in ("recents", "video"):
            stay = max(stay, COMES_MS)  # Both come late. Recents would take the front from the next app.
        switches.append((thing, stay))
        if thing == "video":
            left = rng.randint(3, 10)
        elif left:
            left -= 1
            if not left:
                switches.append(("close", TYPING_MS))
    return switches


def script(switches, key):
    """The probe's steps for these switches, and which step asks for what. The key is where the emergency dialer has its 5."""
    steps, asks, turned = [], [], 0
    for thing, stay in switches:
        wait = f"wait {stay}"
        if thing == "digit":
            asks.append((len(steps) + turned, "emergency"))
            steps += [*["sh settings put system user_rotation 0"] * turned, f"sh am start {EMERGENCY}", f"wait {TYPING_MS}",
                      "sh input tap {} {}".format(*key), wait]
            turned = 0
        elif thing in STARTS:
            asks.append((len(steps), thing))
            steps += [f"sh am start {STARTS[thing]}", wait]
        elif thing == "video":
            asks += [(len(steps), "other"), (len(steps), "video"), (len(steps) + 2, "home")]
            steps += [f"sh am start --ez pip true {STARTS['other']}", f"wait {TYPING_MS}", "sh input keyevent HOME", wait]
        elif thing == "close":
            # Over the home screen nothing hides the small window, if it is still there.
            asks += [(len(steps), "home"), (len(steps) + 2, "close")]
            steps += ["sh input keyevent HOME", wait, f"sh am force-stop {OTHER}"]
        elif thing == "shade":
            steps += ["sh cmd statusbar expand-notifications", wait, "sh cmd statusbar collapse"]
        elif thing == "turn":
            turned = 1 - turned
            steps += [f"sh settings put system user_rotation {turned}", wait]
        else:
            asks.append((len(steps), thing))
            steps += [f"sh input keyevent {'HOME' if thing == 'home' else 'APP_SWITCH'}", wait]
    return steps, asks


# ---- What came of it


def timed(asks, rows, starts):
    """When Android got to each ask, and each HOME that nobody asked for. Starts are (time, whether it was HOME), and
    rows the times of the steps. A HOME can come after what was asked for next, and then it takes the front from that."""
    homes, times = [at for at, home in starts if home], []
    for step, thing in asks:
        at, done = rows[step], rows[step + 1] if step + 1 < len(rows) else rows[step] + LATE_MS
        came = [t for t in homes if at - CLOCK_MS <= t < done + LATE_MS] if thing == "home" else \
            [t for t, home in starts if not home and at - CLOCK_MS <= t < done + CLOCK_MS] if thing in STARTS else []
        if came and thing == "home":
            homes.remove(came[0])
        times.append((came[0] if came else at, thing))
    return sorted(times, key=lambda ask: ask[0]), homes


def fronts(log, screens):
    """Each time something came to the front or left it: (whose it is, resume or pause, when)."""
    return sorted([(TARGETS[app], event, at) for app, event, at in log if app in TARGETS and event in ("resume", "pause")]
                  + [(next((name for name, pattern in NAMES if re.search(pattern, screen)), screen), event, at)
                     for screen, event, at in screens if screen != SCREEN], key=lambda entry: entry[2])


def in_front(seen, at):
    """What had the front at this moment, or None if it was on its way from one to the next."""
    last, since = next(((name, t) for name, event, t in reversed(seen) if event == "resume" and t < at), (None, 0))
    return None if any((name, event) == (last, "pause") and since <= t < at for name, event, t in seen) else last


def lost(seen, thing, came, until):
    """When something left the front and what came then, or None if it stayed. It may go for a moment: if it is asked for
    again, or if one of its screens opens another."""
    for name, event, left in seen:
        if (name, event) == (thing, "pause") and came <= left < until - CLOCK_MS:
            # What comes next may have logged by another clock.
            after, at = next(((name, at) for name, event, at in seen if event == "resume"
                              and at >= (left if name == thing else left - CLOCK_MS)), (None, until))
            if after != thing and at < until or min(at, until) - left > LIMIT_MS:
                return left, after if at < until else "nothing"


def judge(asks, seen, homes, covers, last, good=GOOD):
    """What became of each ask for something allowed: a Counter for each thing, the faults, and how often a cover stayed
    over the home screen or Recents for too long. Homes are those nobody asked for."""
    counts, faults, elsewhere, shown = {}, [], 0, []
    stays = [(thing, at, until) for (at, thing), (until, _) in zip(asks, [*asks[1:], (last, None)])]

    def fault(thing, asked, kind, at, cause):
        faults.append({"thing": thing, "asked_at": asked, "kind": kind, "at": at, "cause": cause})

    for thing, at, until in stays:
        if thing not in good:
            continue
        long = until - at >= COMES_MS
        count = counts.setdefault(thing, Counter())
        count.update(asked=1, long=long)
        before = in_front(seen, at)
        # If it was in front already, whatever was asked for just before can still come first. Or nothing happens at all.
        came = next((t for name, event, t in seen if (name, event) == (thing, "resume") and at - CLOCK_MS <= t < until),
                    at if before == thing else None)
        # One allowed app stays on the screen until the next has come.
        shown.append((at if before in good else until if came is None else came, until, thing, at))
        if came is None:
            # Our HOME takes the front from it even if the next app was asked for before it had come.
            sent, hidden = any(at <= home < until for home in homes), longest(clipped(covers, at, until)) > LIMIT_MS
            count["judged" if long or sent else "overtaken"] += 1
            if sent or long and hidden:
                fault(thing, at, "never came", at, "our HOME" if sent else "our cover")
            elif long:
                count["never came"] += 1
            continue
        count["judged"] += 1
        gone = lost(seen, thing, came, until)
        if gone:
            sent = any(at <= home <= gone[0] + CLOCK_MS for home in homes)
            fault(thing, at, "lost the front", gone[0], "our HOME" if sent else f"then came {gone[1]}")

    # From the first thing allowed until the blocked app is asked for, going from one to the next changes nothing.
    for calm, group in groupby(stays, lambda stay: stay[0] != "blocked" or "blocked" in good):
        group = list(group)
        if not calm:
            continue
        start, end = group[0][1], group[-1][2]
        free = lambda name: name not in (None, "blocked") or name in good
        since, open_for = start if free(in_front(seen, start)) else None, []
        for name, event, at in seen:
            if start <= at < end and event == "resume":
                if since is not None and not free(name):
                    open_for.append((since, at))
                since = None if not free(name) else at if since is None else since
        if since is not None:
            open_for.append((since, end))
        for a, b in (cover for stretch in open_for for cover in clipped(covers, *stretch)):
            over = [(min(until, b) - max(since, a), thing, at) for since, until, thing, at in shown if since < b and a < until]
            hid = sum(ms for ms, *_ in over)
            if hid > LIMIT_MS:
                _, thing, at = max(over)
                fault(thing, at, "covered", a, f"for {hid} ms")
            elif b - a > LIMIT_MS:
                elsewhere += 1
    return counts, faults, elsewhere


def judge_videos(timeline, asks):
    """Whether each small video window stayed until the script closed it."""
    count, faults = Counter(), []
    for (at, _), (until, _) in zip(*([ask for ask in asks if ask[1] == thing] for thing in ("video", "close"))):
        # Android 8 and 10 take a window in and out again while it is on its way.
        log = [event for app, event, t in timeline.log
               if app == OTHER and at <= t < until - CLOCK_MS and event in ("resume", "pip", "unpip", "stop")]
        if "pip" not in log:
            count.update({"asked": 1, "judged": 1, "long": 1, "never came": 1})
            continue
        count.update(asked=1, judged=1, long=1)
        shows = any(frame.other >= SHOWING for frame, later in zip(timeline.frames, [*timeline.frames[1:], None])
                    if frame.stamp < until and (not later or later.stamp > until - LATE_MS))
        if log[-1] != "pip" or not shows:
            faults.append({"thing": "video", "asked_at": at, "kind": "closed", "at": until,
                           "cause": f"its last word was {log[-1]}, and it {'shows' if shows else 'no longer shows'}"})
    return count, faults


def judge_split(timeline, kind, settled):
    """Whether the allowed app, or both, kept their halves of a split screen from this moment on."""
    count, faults = Counter(asked=1, judged=1, long=1), []
    # Over two allowed apps there is no cover, and beside a blocked one it never takes two thirds of the screen.
    over = timeline.covered(WHOLE, settled, timeline.last, 10 if kind == "two allowed" else 1.5)
    if over > LIMIT_MS:
        return count, [{"thing": "split", "kind": "covered", "at": settled, "cause": f"{kind}, for {over} ms"}]
    for thing in ("allowed", "other") if kind == "two allowed" else ("allowed",):
        shares = [(getattr(frame, thing), later) for frame, later in
                  zip(timeline.frames, [*(frame.stamp for frame in timeline.frames[1:]), timeline.last])]
        if max(share for share, _ in shares) < HALF or min(share for share, later in shares if later > settled) >= NEARLY_ALL:
            return count + Counter({"never came": 1}), []
        lost = timeline.lost(lambda frame: getattr(frame, thing), HALF, settled, timeline.last)
        if lost > LIMIT_MS:
            faults.append({"thing": "split", "kind": "lost its half", "at": settled,
                           "cause": f"{kind}, the {thing} one for {lost} ms"})
    return count, faults


# ---- All of it together


def clearly_more(part, whole, usual, tries):
    """Whether something happened more often than usual by more than chance: Fisher's exact test, at one in a thousand."""
    total = part + usual
    return 1_000 * sum(math.comb(whole, n) * math.comb(tries, total - n)
                       for n in range(part, min(whole, total) + 1)) < math.comb(whole + tries, total)


def nothing():
    return {"blocks": 0, "counts": {}, "faults": [], "covers_elsewhere": 0, "restarts": 0,
            "blocked_app": Counter(long=0, hit=0)}


def add(total, part):
    for key in ("blocks", "covers_elsewhere", "restarts"):
        total[key] += part[key]
    total["faults"] += part["faults"]
    total["blocked_app"].update(part["blocked_app"])
    for thing, count in part["counts"].items():
        total["counts"].setdefault(thing, Counter()).update(count)
    return total


def tally(part, key, *things):
    """How often this happened to something allowed, or only to these things."""
    return sum(counted.get(key, 0) for thing, counted in part["counts"].items() if not things or thing in things)


def verdict(on, off, wanted, counted="asked"):
    """What these switches show, and why it isn't a pass if it isn't. There have to be this many that were asked for, or
    that had the time to come."""
    if not on["blocked_app"]["hit"]:
        return "not_measured", ["it finds no fault even where the blocked app counts as allowed"]
    why = [f"{len(on['faults'])} faults"] if on["faults"] else []
    if clearly_more(tally(on, "never came"), tally(on, "long"), tally(off, "never came"), tally(off, "long")):
        why.append(f"something allowed never came in {tally(on, 'never came')} of {tally(on, 'long')} tries of a second or more, "
                   f"and with focus off in {tally(off, 'never came')} of {tally(off, 'long')}")
    if why:
        return "failed", why
    if tally(on, counted) < wanted:
        return "not_measured", [f"only {tally(on, counted)} of {wanted} switches "
                                f"{'were recorded in full' if counted == 'asked' else 'had time to come'}"]
    return "passed", []


class Switcher:
    def __init__(self, device, app, args):
        self.device, self.app, self.args = device, app, args
        self.cost = 150  # How many ms a command takes. Each recording corrects it.

    def load(self, focused):
        state = session(self.args.allow, active=focused)
        if self.args.allow:
            state["modes"][0]["blockedApps"].append(OTHER)
        if focused:
            self.app.focus(state)
            return
        self.app.load(state)
        time.sleep(3)
        nodes, _ = look(self.device, EMERGENCY, False)
        # Where the emergency dialer has its 5. No other key is ever touched.
        self.key, self.empty = middle(five(nodes).box), typed(nodes)

    def start_over(self, name, focused):
        self.app.explain(name)
        self.device.check_system(name)
        self.load(focused)

    def tidy(self):
        self.device.sh("cmd statusbar collapse; "
                       "settings put system accelerometer_rotation 0; settings put system user_rotation 0")
        self.device.home()
        if self.device.api <= 28:
            self.device.sh("am stack remove 3", check=False)
        self.device.sh(f"am force-stop {BLOCKED}; am force-stop {ALLOWED}; am force-stop {OTHER}")

    def record(self, name, steps):
        """The recording of these steps, if it has all of them, and when each one began."""
        steps = ["taps off", "wait 500", "mark", *steps]
        pauses = [int(step.split()[1]) if step.startswith("wait ") else 0 for step in steps]
        commands = [step.startswith("sh ") for step in steps]
        timeline = self.device.probe(name, round(sum(pauses) + sum(commands) * self.cost * 1.2) + 4_000, steps, after=[])
        rows = [at for at, step in timeline.steps if step != SERVICE]
        begun = len(rows) - 1
        self.cost = max(20, (rows[-1] - rows[0] - sum(pauses[:begun])) / max(1, sum(commands[:begun])))
        if len(rows) < len(steps):
            raise RigError(f"Only {len(rows)} of {len(steps)} steps were played")
        if timeline.unknown_ms() > LIMIT_MS:
            raise RigError(f"There may be no pictures for {timeline.unknown_ms()} ms")
        if not self.app.ready():
            raise RigError("Touch Grass lost its accessibility service")
        return timeline, rows[3:]

    def block(self, number, focused):
        """What a block showed, and which of its recordings broke off. Those count for nothing."""
        result, broken = nothing(), []
        parts = {"": self.switch} | ({"-digit": self.type_digit} if number % 2 == 0 else
                                     {"-split": self.split} if number % 4 == 1 else {})
        for ending, part in parts.items():
            name = f"{self.args.build}-{self.args.job}-{number}{'' if focused else '-off'}{ending}"
            rng = random.Random(f"{self.args.seed} {self.args.job} {number}{ending}")
            played = attempt(lambda: self.play(part, name, rng, focused))
            if isinstance(played, RigError):
                broken.append({"files": name, "why": str(played)[-500:]})
                attempt(lambda: self.start_over(f"{name}-broke-off", focused))
            else:
                add(result, played)
        for fault in result["faults"]:
            fault["block"] = number
        return result, broken

    def play(self, part, name, rng, focused):
        self.tidy()
        counts, faults, more = part(name, rng, focused)
        if faults or self.args.blocks:
            (self.device.out / f"{name}.log").write_text(
                self.device.sh("logcat -d -b main -b system -b events -v threadtime -v uptime", check=False))
        else:
            for path in self.device.out.glob(f"{name}.*"):
                path.unlink()
        return nothing() | more | {"counts": counts, "faults": [fault | {"files": name} for fault in faults]}

    def switch(self, name, rng, focused):
        """One switch after the other."""
        steps, asks = script(plan(rng), self.key)
        timeline, rows = self.record(name, steps)
        said = self.device.sh("logcat -d -b system -v epoch | grep -F 'START u0'", check=False)
        booted = self.device.booted()
        asks, homes = timed(asks, rows, [(round(float(at) * 1000 - booted), "cat=[android.intent.category.HOME]" in what)
                                         for at, what in re.findall(r"^ *(\d+\.\d+) (.*)", said, re.M)])
        seen, covers = fronts(timeline.log, self.device.screens()), timeline.covers(WHOLE, timeline.start, timeline.last, 10)
        opened = [ask for ask in asks if ask[1] not in ("video", "close")]
        counts, faults, elsewhere = judge(opened, seen, homes, covers, timeline.last)
        counts["video"], closed = judge_videos(timeline, asks)
        # The same recording, but the blocked app counts as allowed. If that gives no faults, no faults say nothing.
        doubted, wrong, _ = judge(opened, seen, homes, covers, timeline.last, GOOD | {"blocked"})
        control = Counter(long=doubted.get("blocked", {}).get("long", 0),
                          hit=len({fault["asked_at"] for fault in wrong if fault["thing"] == "blocked"}))
        if focused and control["long"] >= 3 and not control["hit"]:
            raise RigError(f"The blocked app stayed in front {control['long']} times for a second or more")
        if faults or closed:
            (self.device.out / f"{name}.json").write_text(json.dumps(
                {"asks": asks, "seen": seen, "homes_nobody_asked_for": homes, "covers": covers}))
        before, after = timeline.processes
        return counts, [fault | {"sheet_ms": fault["at"] - timeline.frames[0].stamp} for fault in faults + closed], {
            "blocks": 1, "covers_elsewhere": elsewhere, "restarts": int(before != after), "blocked_app": control}

    def type_digit(self, name, rng, focused):
        """The emergency dialer takes a digit. Not during a recording, which reading the screen would end."""
        play_steps(self.device, [f"sh am start {EMERGENCY}", f"wait {TYPING_MS}", "sh input tap {} {}".format(*self.key),
                                 "wait 500"])
        digits = typed(self.device.read()) - self.empty
        if digits != 1:
            (self.device.out / f"{name}.png").write_bytes(self.device.run("exec-out", "screencap", "-p", binary=True))
        return {"a digit": Counter(asked=1, judged=1, long=1)}, [] if digits == 1 else [
            {"thing": "a digit", "kind": "wasn't taken", "cause": f"the emergency dialer has {digits} instead of 1"}], {}

    def split(self, name, rng, focused):
        """Two apps side by side. At most one of them is blocked."""
        kind = rng.choice(SPLITS)
        opening, resumed = halves(self.device, kind != "blocked below", blocked=OTHER if kind == "two allowed" else BLOCKED)
        timeline, rows = self.record(name, [*opening, resumed, f"wait {2 * SPLIT_MS}"])
        count, faults = judge_split(timeline, kind, rows[-1] + SPLIT_MS)
        return {"split": count}, [fault | {"sheet_ms": fault["at"] - timeline.frames[0].stamp} for fault in faults], {}


def play(switcher, args):
    """The blocks of a job: a few with focus off, and then with it on until there are enough switches."""
    on, off, broken, began = nothing(), nothing(), [], time.monotonic()
    number = args.first
    for focused, part in (False, off), (True, on):
        if attempt(lambda: switcher.load(focused)):
            switcher.load(focused)
        failed = 0
        while failed < 5 and time.monotonic() - began < args.minutes * 60 and (
                part["blocks"] < args.off if not focused else
                part["blocks"] < args.blocks if args.blocks else tally(on, "asked") < args.switches):
            result, gone = switcher.block(number, focused)
            add(part, result)
            broken += gone
            failed = 0 if result["blocks"] else failed + 1
            print(f"Seed {args.seed}, job {args.job}, block {number}, focus {'on' if focused else 'off'}:",
                  json.dumps(result | {"broke_off": gone}), flush=True)
            number += 1
    status, why = verdict(on, off, 0 if args.blocks else args.switches)
    return {"build": args.build, "source": args.source, "commit": args.commit, "image": args.image, "block_mode": "allow" if args.allow else "block",
            "seed": args.seed, "job": args.job, "status": status, "why": why, "on": on, "off": off, "broke_off": broken,
            "minutes": round((time.monotonic() - began) / 60)}


def row(*cells):
    print("| " + " | ".join(map(str, cells)) + " |")


def cells(on, off, broken):
    never = [f"{tally(part, 'never came')} of {tally(part, 'long')}" for part in (on, off)]
    emergency = [tally(on, key, "emergency", "a digit") for key in ("asked", "judged")]
    return (tally(on, "asked"), tally(on, "judged"), *emergency, len(on["faults"]),
            f"{len(off['faults'])} of {tally(off, 'asked')}", *never, on["covers_elsewhere"], on["blocked_app"]["hit"], broken)


def total(folder, wanted):
    """All jobs as a Markdown table, with their sum, and then each fault. They can come from several rounds."""
    jobs = sorted((json.loads(path.read_text()) for path in folder.rglob("switches-*.json")),
                  key=lambda job: (job["image"], job["seed"], job["job"]))
    builds = {(job["build"], job["source"]) for job in jobs}
    if len(builds) != 1:
        sys.exit(f"Only jobs of one and the same build add up, not of {sorted(builds)}")
    twice = [played for played, times in Counter((job["seed"], job["job"]) for job in jobs).items() if times > 1]
    if twice:
        sys.exit(f"The same switches are there twice, by seed and job: {twice}")
    sums = nothing(), nothing()
    for job in jobs:
        # A job that can't find a fault adds nothing to the sum but the faults it found all the same.
        works = job["on"]["blocked_app"]["hit"]
        add(sums[0], job["on"] if works else nothing() | {"faults": job["on"]["faults"]})
        add(sums[1], job["off"] if works else nothing())
    status, why = verdict(*sums, wanted, "judged")
    (build, source), = builds
    rounds = sorted({job["seed"] for job in jobs})
    print(f"**{tally(sums[0], 'judged')} switches to something allowed that had time to come, of {wanted} wanted, and "
          f"{len(sums[0]['faults'])} faults: {status}.** Build {build} of source {source}, seeds {rounds}.\n")
    row("API", "Seed/job", "List", "Result", "Switches to something allowed", "Had time to come", "Emergency dialer",
        "Had time to come", "Faults", "Faults with focus off", "Never came", "Never came with focus off",
        "Cover over home or Recents", "Blocked app was blocked", "Recordings that broke off")
    row(*["---"] * 15)
    for job in jobs:
        row(job["image"], f"{job['seed']}/{job['job']}", job["block_mode"], "; ".join([job["status"], *job["why"]]),
            *cells(job["on"], job["off"], len(job["broke_off"])))
    row("All", len(jobs), "both", "; ".join([status, *why]), *cells(*sums, sum(len(job["broke_off"]) for job in jobs)))
    for job in jobs:
        for fault in job["on"]["faults"]:
            print(f"\n- API {job['image']}, seed {job['seed']}, job {job['job']}, block {fault['block']}: {fault['thing']} "
                  f"{fault['kind']}, {fault['cause']}. See {fault['files']}, {fault.get('sheet_ms', 0)} ms in.")
    return status


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--total", type=Path, metavar="FOLDER", help="Only add up the results in this folder")
    parser.add_argument("--serial")
    parser.add_argument("--apk", type=Path)
    parser.add_argument("--build")
    parser.add_argument("--commit")
    parser.add_argument("--source", help="What release.sh says of the code in the build. Only jobs with the same one add up")
    parser.add_argument("--image")
    parser.add_argument("--allow", action="store_true", help="Allow only the listed apps, instead of blocking them")
    parser.add_argument("--helpers", type=Path, help="Folder with the target and probe APKs")
    parser.add_argument("--out", type=Path)
    parser.add_argument("--seed", type=int, default=1)
    parser.add_argument("--job", type=int, default=0)
    parser.add_argument("--switches", type=int, default=5_000,
                        help="Go on until so many to something allowed are recorded in full. For a total, so many that had time to come")
    parser.add_argument("--minutes", type=int, default=240, help="Begin no block after this time")
    parser.add_argument("--off", type=int, default=8, help="How many blocks to play with focus off first")
    parser.add_argument("--first", type=int, default=0, help="The number of the first block")
    parser.add_argument("--blocks", type=int, default=0, help="Play only so many with focus on, and keep their recordings")
    args = parser.parse_args()
    if args.total:
        sys.exit(total(args.total, args.switches) != "passed")
    if not re.fullmatch(r"emulator-\d+", args.serial or ""):
        parser.error("Only a disposable emulator: this replaces Touch Grass and its data")
    args.out.mkdir(parents=True, exist_ok=True)
    device = Device(args.serial, args.out)
    device.prepare(sorted(args.helpers.glob("*.apk")), freeform=False)
    app = TouchGrass(device, args.apk, accessibility=True)
    device.close_dialogs()
    result = play(Switcher(device, app, args), args)
    (args.out / f"switches-{args.image}-{args.build}-{args.job}.json").write_text(json.dumps(result, indent=1))
    print(result["status"], *result["why"], sep="\n")
    sys.exit(result["status"] != "passed")


if __name__ == "__main__":
    main()
