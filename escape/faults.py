"""Whether the rig itself failed in a folder of results: python3 -B escape/faults.py try/1

Prints each fault and ends with 1 if one of them has to stop the run. What Touch Grass does wrong is a result and no fault."""

import json
from pathlib import Path
import sys

from run import CONTROL_MS, LIMIT_MS, UNBLOCKED


def faults(result):
    """What kept the rig from measuring this row."""
    if result["status"] in ("rig_error", "not_measured"):
        return [] if UNBLOCKED in result["note"] else [result["note"][-500:]]
    found, control = [], result["control"]
    if "reached" in control:
        # Here it counts whose HOME took the front away.
        if not result["notes_home"]:
            found.append("Android doesn't log HOME.")
    elif result["route"] == "website_stalled":
        # Whether the old page stays is what this one asks.
        if not control["opened"]:
            found.append("The page never opened with focus off, or the address was never entered.")
    elif control["longest_ms"] < CONTROL_MS or not control["proof"]:
        found.append(f"With focus off the blocked app could be used for only {control['longest_ms']} ms.")
    if "dialog" in control and (control["dialog"]["hidden_ms"] > LIMIT_MS or control["dialog"]["taken"] is False):
        found.append(f"The window above wasn't usable with focus off: {control['dialog']}")
    return found


def stops(results):
    """Whether the other jobs shouldn't run: a fault in a route they can count on, or no results at all."""
    # The button in a pop-up's title bar has no name on 37.
    unproven = lambda result: result["route"] == "website_stalled" or (result["route"], result["image"]) in (
        ("system_dialog", "34"), ("system_dialog", "36"), ("popup_full_screen", "37.0"))
    return not results or any(faults(result) for result in results if not unproven(result))


if __name__ == "__main__":
    results = [result for path in Path(sys.argv[1]).glob("*.json") for result in json.loads(path.read_text())]
    for result in results:
        print(result["route"], result["status"], *faults(result), sep=" | ")
    sys.exit(stops(results))
