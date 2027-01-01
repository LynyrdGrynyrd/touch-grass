#!/usr/bin/env python3
"""Print the results in a folder as a Markdown table: python3 escape/summary.py results"""

from itertools import product
import json
from pathlib import Path
from statistics import median
import sys

import calls


def span(low, high):
    return f"{low} to {high}"


def row(result):
    runs, retries = result["runs"], result["retries"]
    cells = [result["route"], result["image"], result["build"],
             ", ".join(dict.fromkeys([result["status"], *["broke_allowed"] * harms(result)])),
             "/".join(str(sum(retry["focus"] is focus for retry in retries)) for focus in (True, False))]
    if runs:
        cells += [span(*(max(run[key] for run in runs) for key in ("longest_ms", "longest_upper_ms"))),
                  ", ".join(str(run["hidden_ms"]) for run in runs),
                  *([f"{sum(run['lost_to'].count(word) for run in runs)} of {sum(run.get('attempts', 1) for run in runs)}"
                     for word in ("first", "later")] if "lost_to" in runs[0] else ["-", "-"]),
                  *([", ".join("/".join({True: "yes", False: "no", None: "-"}[run["reached"][key]]
                                        for key in ("opened", "stayed", "touched")) for run in runs),
                     ", ".join(str(run["reached"]["under_cover_ms"]) for run in runs)] if "reached" in runs[0]
                    else ["-", "-"]),
                  "{} of {}".format(*result["pushed_out"]) if "pushed_out" in result else "-",
                  span(*(max(run[key] for run in runs) for key in ("strip_ms", "strip_upper_ms"))),
                  span(*(round(median(run[key] for run in runs)) for key in ("longest_ms", "longest_upper_ms"))),
                  span(*(round(median(run[key] for run in runs)) for key in ("total_ms", "total_upper_ms"))),
                  str(round(median(run["window_ms"] for run in runs))),
                  str(result["control_usable_ms"] or "-"),
                  {True: "yes", False: "no", None: "-"}[result["allowed_usable"]],
                  {True: "yes", False: "no", None: "-"}[result["cover_left"]],
                  {True: "yes", False: "no", None: "-"}[result.get("focus_lasted")],
                  ", ".join(str(run["released_ms"]) for run in runs) if "released_ms" in runs[0] else "-",
                  ", ".join("yes" if first not in ("", last) else "no" for first, last in (run["processes"] for run in runs)),
                  ", ".join(result["evidence"]),
                  "yes" if result["touch_evidence"] else "absent",
                  ", ".join(str(run.get("late_frame_ms", "-")) for run in runs)]
    else:
        cells += ["-"] * 20
    return "| " + " | ".join(cells) + " |"


def harms(result):
    """Whether a row shows that something nobody blocked was lost or covered, also if an escape is its status."""
    return result["status"] == "broke_allowed" or result.get("pushed_out", [0])[0] > 0


def totals(results):
    """How many rows of each build show an escape and how many harm something allowed. One row can count as both."""
    for build in sorted({result["build"] for result in results}):
        rows = [result for result in results if result["build"] == build and result["runs"]]
        yield (f"Build {build}, {len(rows)} rows: {sum(row['status'] == 'escaped' for row in rows)} with an escape, "
               f"{sum(map(harms, rows))} that harm something allowed, {sum(row.get('pushed_out', [0])[0] > 0 for row in rows)} of "
               "them because a HOME of ours took it away.")


def louder(results):
    """Where a build lets a blocked app be heard for longer than the old one does: each try for longer than each of old's.
    What plays to the end of old's recording too can't be told apart."""
    rows = {(r["route"], r["image"], r["build"]): r["runs"] for r in results if r["runs"] and "sound_ms" in r["runs"][0]}
    for (route, image, build), runs in sorted(rows.items()):
        old = rows.get((route, image, "old-release" if build.endswith("-release") else "old"))
        if not old or any(run["sound_left"] for run in old):
            continue
        times, before = ([run["sound_ms"] for run in tries] for tries in (runs, old))
        if min(times) > max(before):
            yield (f"Worse than today: in {route} on {image}, build {build} lets the sound go on behind the block for "
                   f"{', '.join(map(str, times))} ms, and the old build for {', '.join(map(str, before))} ms, by run.")


def main():
    files = [json.loads(path.read_text()) for path in sorted(Path(sys.argv[1]).rglob("*.json"))
             if not path.name.startswith("cost")]
    results = [result for group in files for result in group]
    lost = calls.judge(results)
    print("Measured: " + ", ".join(f"{build} at commit {commit[:7]}" for build, commit in
                                   sorted({(r["build"], r["commit"]) for r in results})) + ".")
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
              "up after the blocked app had gone, or hid something else for over 500 ms at any time, or that our HOME took away an "
              "allowed app, a dialer, a call or a system screen. A row can say escaped as well, and counts as both. "
              "Still heard means that a blocked app's sound went on behind a block for over 5 s, and is a failure too. "
              "So is late words, a cover that said nothing for over 1.8 s in the median or over 3 s in one run. "
              "Touch Grass's own screen isn't a cover, for the old build as for the others. "
              "Time under our cover counts from when Android brought the dialer or call to the front. "
              "Each dialer had been open before, so this says nothing about one that starts cold.\n")
        heads = ["Route", "Android API", "Build", "Status", "Tries that didn't count, focus on/off", "Longest use, worst run",
                 "Cover over something else, by run", "Something allowed lost the front to our first HOME", "To a later HOME of ours",
                 "Opened/stayed/took touches, by run", "Under our cover, ms, by run",
                 "Tries in which our HOME took away something that isn't blocked",
                 "Longest use, including behind the navigation bar, worst run",
                 "Longest use, median run", "Total use, median run", "Timed for", "Longest use, focus off",
                 "Allowed app stays usable", "Cover left behind", "Kept blocking until the real end",
                 "Focus ended, ms after its real end, by run",
                 "Touch Grass's process ended, by run", "Longest use rests on, by run", "Touch evidence",
                 "Longest late frame of Touch Grass, by run, 0 if none over about 500 ms"]
        print("| " + " | ".join(heads) + " |\n|" + " --- |" * len(heads))
        for result in sorted(chosen, key=lambda r: (r["route"], float(r["image"]), r["build"])):
            print(row(result))
    # Every result of a group repeats what happened during that group.
    starts = {}
    for group in files:
        starts.setdefault(group[0]["build"], []).extend((s, group[0]) for s in group[0]["first_blocks_s"])
    for build, blocks in sorted(starts.items()):
        missed = [f"{first['route']} on {first['image']}" for seconds, first in blocks if seconds is None]
        print(f"\nBuild {build}: after focus was turned on, the first app opened wasn't blocked within 20 s in "
              f"{len(missed)} of {len(blocks)} starts{': ' + ', '.join(missed) if missed else ''}.")
    dialogs = [title for group in files for title in group[0]["dialogs_closed"]]
    print(f"\nA dialog about a hanging or crashed app was open before the first start {len(dialogs)} times in "
          f"{len(files)} jobs{': ' + ', '.join(dialogs) if dialogs else ''}.")
    tipped = [f"{r['route']} on {r['image']}, build {r['build']}" for r in results if r.get("tipped_by_fading")]
    print(f"\nRows over the limit only because a darkened or faded app or cover counts too: {', '.join(tipped) or 'none'}.")
    gone = [f"HOME wasn't sent as it should be in {r['route']} on {r['image']}, build {r['build']}, {'; '.join(r['homes_wrong'])}."
            for r in results if r.get("homes_wrong") and not r["build"].startswith("old")]
    for line in (*totals(results), *lost, *louder(results), *gone):
        print("\n" + line)
    for result in results:
        for retry in result["retries"]:
            shown = (f"It shows a cover for {retry['cover_seen_ms']} ms, "
                     f"{'an unknown number of' if retry['our_homes'] is None else retry['our_homes']} HOMEs of ours and "
                     f"up to {retry['longest_upper_ms']} ms of use." if retry["recorded"] else "It has no recording.")
            print(f"\n{result['route']} on {result['image']}, build {result['build']}: a try of run {retry['run']} "
                  f"with focus {'on' if retry['focus'] else 'off'} didn't count: `{retry['why']}`.{' ' + shown if retry['focus'] else ''}")
        if result["android_restarts"]:
            print(f"\nAndroid's core restarted {result['android_restarts']} times during {result['build']} "
                  f"{result['route']} and its group on {result['image']}.")
        if {"lost_to", "after_crash_ms", "connected_ms", "reached", "homes", "behind_ms", "openings_ms", "recents"} & result.get("control", {}).keys():
            print(f"\n{result['route']} on {result['image']}, build {result['build']}: {result['note']}")
        for run in result["runs"]:
            if "may_read_windows" in run:
                reads, traced = ({True: "yes", False: "no", None: "unknown"}[run[key]] for key in ("may_read_windows", "traced_reading"))
                print(f"\n{result['route']} on {result['image']}, build {result['build']}: may the service read windows after the "
                      f"update? {reads}, by its trace {traced}. A cover showed for {run['cover_seen_ms']} ms. "
                      f"HOMEs of ours: {run['our_homes']}.")
        if not result["runs"]:
            print(f"\n{result['route']} on {result['image']}: `{result['note'][-300:]}`")


if __name__ == "__main__":
    main()
