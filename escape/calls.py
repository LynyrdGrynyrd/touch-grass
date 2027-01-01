#!/usr/bin/env python3
"""Whether a build makes Android lose more calls: python3 -B escape/calls.py results

On Android 16 and 17 the emulator's modem drops a call now and then just after Android began to answer it, with focus off too.
One row can't tell whether focus makes that more likely, so all rows of a build are taken together."""

from itertools import product
import json
from math import comb, sqrt
from pathlib import Path
import sys

DROPS = "36", "37.0", "37.2"          # Where the modem does that.
POPUPS, LOCKED = ("incoming_call", "incoming_call_vibrate", "call_after_block"), ("incoming_call_locked",)
BLOCKS, TURNS, AT_HOME = (*POPUPS, *LOCKED), ("call_turns",), ("call_at_home",)
ROUTES = *BLOCKS, *TURNS, *AT_HOME
# What is judged together: all of it first, and then its parts. In blocks the calls with focus off came first, on an emulator
# that had run for less time. Those in turns are judged on their own.
TOGETHER = ((("all calls", BLOCKS), ("pop-up calls", POPUPS), ("calls with the phone locked", LOCKED)),
            (("calls with focus off and on in turns", TURNS),), (("calls at the home screen in turns", AT_HOME),))
LIKELY = 0.05                         # Below this the difference counts as real.
MOST = 0.10                           # Focus may cost at most this share of calls, by the upper end.
Z = 1.96                              # For an interval of 95 %.


def untouched(reached):
    """Whether the rig never touched Answer although the call was in sight, and Touch Grass wasn't what hid the button: no cover
    of ours was in the call's place at any moment while the rig looked for it."""
    return (reached["tapped"] == "nothing" and reached["opened"] and reached["picture_ms"] is not None
            and not reached["cover_in_search_ms"])


def count(tries):
    """Calls and how they were lost: dropped by the modem after Android began to answer, or never answered at all. Those that the
    rig never touched, for a reason that isn't ours, have a number of their own."""
    asked = [run["reached"] for run in tries if not untouched(run["reached"])]
    lost = [reached for reached in asked if reached["touched"] is False]
    dropped = [reached for reached in lost if reached.get("dropped_ms") is not None]
    return {"tries": len(asked), "dropped": len(dropped), "unanswered": len(lost) - len(dropped),
            "untouched": len(tries) - len(asked)}


def fisher(on, tries_on, off, tries_off):
    """The chance of at least this many with focus on, if focus changed nothing."""
    lost, every = on + off, comb(tries_on + tries_off, on + off)
    return sum(comb(tries_on, n) * comb(tries_off, lost - n) for n in range(on, min(tries_on, lost) + 1)) / every


def wilson(lost, tries):
    share, spread = lost / tries, Z * Z / tries
    middle, half = share + spread / 2, Z * sqrt(share * (1 - share) / tries + spread / tries / 4)
    return (middle - half) / (1 + spread), (middle + half) / (1 + spread)


def most(on, tries_on, off, tries_off):
    """The upper end of how much larger the share with focus on is, by Newcombe's interval."""
    with_on, with_off = on / tries_on, off / tries_off
    return with_on - with_off + sqrt((wilson(on, tries_on)[1] - with_on) ** 2 + (with_off - wilson(off, tries_off)[0]) ** 2)


def missed_buttons(results):
    """In how many calls of each version the rig touched nothing, for a reason that isn't ours."""
    rows = [row for row in results if "calls" in row]
    for build, image in sorted({(row["build"], row["image"]) for row in rows}):
        each = [[sum(row["calls"][focus][key] for row in rows if (row["build"], row["image"]) == (build, image))
                 for key in ("untouched", "tries")] for focus in ("on", "off")]
        yield (f"Build {build}, calls on {image} in which the rig touched nothing: " + " and ".join(
            f"{none} of {none + tries} with focus {focus}" for (none, tries), focus in zip(each, ("on", "off"))) + ".")


def judge(results):
    """Settles the status of these rows, and says what it rests on for each build."""
    asked = [row for row in results if row["route"] in ROUTES and row["image"] in DROPS]
    rows = [row for row in asked if row["runs"] and row["status"] != "not_measured"]
    lines = [*missed_buttons(results), *(
        f"Build {row['build']}, {row['route']} on {row['image']} wasn't measured, so its calls aren't counted here."
        for row in asked if not any(row is other for other in rows))]
    for build, parts in product(sorted({(row["build"], row["commit"]) for row in rows}), TOGETHER):
        every = parts[0][1]
        mine, real = [row for row in rows if (row["build"], row["commit"]) == build and row["route"] in every], []
        for name, routes in parts:
            chosen = [row for row in mine if row["route"] in routes]
            if not chosen:
                continue
            on, off = ([sum(row["calls"][focus][key] for row in chosen) for key in ("dropped", "tries")] for focus in ("on", "off"))
            chance = fisher(*on, *off)
            if chance < LIKELY:
                real += chosen
            if routes == every:
                upper = most(*on, *off)
            lines.append(f"Build {build[0]}, {name} on {' and '.join(sorted({row['image'] for row in chosen}))}: answered, then dropped by the emulator's modem {on[0]} of "
                         f"{on[1]} with focus on and {off[0]} of {off[1]} with focus off, p = {chance:.3f}"
                         + (f", at most {upper * 100:.1f} percentage points more with focus on." if routes == every else "."))
        for row in mine:
            if any(row is other for other in real):
                row["status"] = "broke_allowed"
            elif row["calls"]["alone"] == "held":
                row["status"] = "held" if not real and upper <= MOST else "unclear"
    return lines


if __name__ == "__main__":
    found = [row for path in sorted(Path(sys.argv[1]).rglob("*.json")) if not path.name.startswith("cost")
             for row in json.loads(path.read_text())]
    print(*judge(found), *(f"{row['route']} on {row['image']}, build {row['build']}: {row['status']}"
                           for row in found if row["route"] in ROUTES), sep="\n")
