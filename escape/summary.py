#!/usr/bin/env python3
"""Print the results in a folder as a Markdown table: python3 escape/summary.py results"""

from itertools import product
import json
from pathlib import Path
from statistics import median
import sys


def span(low, high):
    return f"{low} to {high}"


def row(result):
    runs = result["runs"]
    cells = [result["route"], result["image"], result["build"], result["status"]]
    if runs:
        cells += [span(*(max(run[key] for run in runs) for key in ("longest_ms", "longest_upper_ms"))),
                  span(*(round(median(run[key] for run in runs)) for key in ("longest_ms", "longest_upper_ms"))),
                  span(*(round(median(run[key] for run in runs)) for key in ("total_ms", "total_upper_ms"))),
                  str(round(median(run["window_ms"] for run in runs))),
                  str(result["control_usable_ms"] or "-"),
                  {True: "yes", False: "no", None: "-"}[result["allowed_usable"]],
                  {True: "yes", False: "no", None: "-"}[result["cover_left"]],
                  ", ".join(str(run["hidden_ms"]) for run in runs),
                  ", ".join(result["evidence"]),
                  "yes" if result["touch_evidence"] else "absent"]
    else:
        cells += ["-"] * 10
    return "| " + " | ".join(cells) + " |"


def main():
    results = [result for path in sorted(Path(sys.argv[1]).rglob("*.json"))
               if not path.name.startswith("cost") for result in json.loads(path.read_text())]
    for release, allow, accessibility in product((False, True), (False, True), (True, False)):
        chosen = [r for r in results if (r["build"].endswith("-release"), r["block_mode"] == "allow",
                                         r["accessibility"]) == (release, allow, accessibility)]
        if not chosen:
            continue
        print(f"\n### {'Allow list' if allow else 'Block list'}, accessibility {'on' if accessibility else 'off'}, "
              f"{'release' if release else 'debug'} builds\n")
        print("Times are in ms, as a range from what was surely usable to what may have been. "
              "Held needs the upper end at 500 or less in every run. "
              "Broke allowed means that the time held but an allowed app didn't stay usable, or a cover stayed "
              "up after the blocked app had gone, or hid something else for over 500 ms at any time.\n")
        heads = ["Route", "Android API", "Build", "Status", "Longest use, worst run", "Longest use, median run",
                 "Total use, median run", "Timed for", "Longest use, focus off", "Allowed app stays usable",
                 "Cover left behind", "Cover over something else, by run", "Longest use rests on, by run", "Touch evidence"]
        print("| " + " | ".join(heads) + " |\n|" + " --- |" * len(heads))
        for result in sorted(chosen, key=lambda r: (r["route"], float(r["image"]), r["build"])):
            print(row(result))
    for result in results:
        if result["android_restarts"]:
            print(f"\nAndroid's core restarted {result['android_restarts']} times during {result['build']} "
                  f"{result['route']} and its group on {result['image']}.")
        if result["first_blocks_missed"]:
            print(f"\nWith focus on, the first app opened wasn't blocked within 20 s, {result['first_blocks_missed']} "
                  f"times during {result['build']} {result['route']} and its group on {result['image']}.")
        if not result["runs"]:
            print(f"\n{result['route']} on {result['image']}: `{result['note'][-300:]}`")


if __name__ == "__main__":
    main()
