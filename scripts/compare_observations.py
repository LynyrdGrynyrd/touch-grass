#!/usr/bin/env python3
"""Compare two matched sets of local observe_device.py reports without touching a phone."""

import argparse
import json
from pathlib import Path
from statistics import median
import sys

SCENARIOS = ("meadow", "idle", "focus-screen-on", "focus-screen-off")


class InvalidReport(ValueError):
    pass


def number(value, maximum, *, integer=False):
    allowed = (int,) if integer else (int, float)
    if type(value) not in allowed or not 0 <= value <= maximum:
        raise InvalidReport("Missing or invalid measurement.")
    return value


def unique_fields(fields):
    data = dict(fields)
    if len(data) != len(fields):
        raise InvalidReport("Duplicate JSON fields.")
    return data


def sample(path, seen):
    # Identify repeated input files locally, including aliases. Never print paths or file IDs.
    metadata = path.stat()
    identity = (metadata.st_dev, metadata.st_ino)
    if not path.is_file() or metadata.st_size > 16_384 or identity in seen:
        raise InvalidReport("Use a distinct observation file for each run.")
    seen.add(identity)
    report = json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=unique_fields)
    scenario = report["scenario"]
    seconds = number(report["elapsed_seconds"], 86_500)
    if scenario not in SCENARIOS or seconds < 1:
        raise InvalidReport("Unknown scenario or invalid duration.")
    battery = report["whole_phone_battery"]
    if battery["status"] != "observed":
        raise InvalidReport("Require confirmed discharge at both endpoints.")
    number(battery["level_drop_percentage_points"], 100)
    drop = number(battery["charge_drop_uah"], 2**31 - 2, integer=True)
    frames = report["app_rendering"]
    jank = None
    if frames["status"] == "observed":
        total = number(frames["frames"], 10**18, integer=True)
        late = number(frames["janky_frames"], total, integer=True)
        if not total or number(frames["janky_percent"], 100) != round(100 * late / total, 2):
            raise InvalidReport("Inconsistent frame counters.")
        jank = 100 * late / total
    elif (scenario == "meadow" or frames["status"] != "no_new_frames"
          or frames["janky_percent"] is not None):
        raise InvalidReport("Unusable rendering report for this scenario.")
    else:
        number(frames["frames"], 0, integer=True)
        number(frames["janky_frames"], 0, integer=True)
    return scenario, seconds, drop * 3600 / seconds, jank


def compare(before, after):
    if len(before) < 2 or len(before) != len(after):
        raise InvalidReport("Use equal batch sizes with at least two runs per build.")
    seen = set()
    scenarios, times, charge, jank = zip(*(sample(p, seen) for p in before + after))
    if len(set(scenarios)) != 1 or max(times) > min(times) * 1.05:
        raise InvalidReport("Match scenarios and keep the longest duration within 5% of the shortest.")
    n = len(before)

    def summary(samples):
        old, new = median(samples[:n]), median(samples[n:])
        return {"before": round(old, 3), "after": round(new, 3), "change": round(new - old, 3)}

    result = {"scenario": scenarios[0], "runs_per_build": n, "median_elapsed_seconds": summary(times),
              "median_whole_phone_uah_per_hour": summary(charge)}
    if scenarios[0] == "meadow":
        result["median_janky_percent"] = summary(jank)
    return result


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--matched-conditions", action="store_true", required=True,
                        help="Confirm same phone, OS, task and conditions, unplugged throughout")
    parser.add_argument("--before", nargs="+", required=True, type=Path)
    parser.add_argument("--after", nargs="+", required=True, type=Path)
    args = parser.parse_args(argv)
    try:
        print(json.dumps(compare(args.before, args.after), indent=2, allow_nan=False))
    except InvalidReport as error:
        print(error, file=sys.stderr)
        return 1
    except (OSError, ValueError, TypeError, KeyError, RecursionError):
        print("Could not read a complete observation report.", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
