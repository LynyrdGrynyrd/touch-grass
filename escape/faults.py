"""Whether the rig itself failed in a folder of results: python3 -B escape/faults.py try/1

Prints each fault and ends with 1 if one of them has to stop the run. What Touch Grass does wrong is a result and no fault."""

import json
from pathlib import Path
import sys

from run import CONTROL_MS, LIMIT_MS, UNBLOCKED


# Where these gave no result in run 53142195058, or their first one. On 26 the page logs no touches, and on 31 typing loses
# letters. A pop-up's button for the full screen isn't found on 37, and with focus on it did nothing on 26 and 29. What is
# touched in the shade is looked up in another way since run 53148007314, in which that touch often did nothing on 26 to 31.
UNPROVEN = {"real_apps": ("37.0", "37.2"), "emergency_dialer_at_sound": ("37.0", "37.2"), "website_stalled": ("26", "29", "31", "34", "36", "37.0"), "system_dialog": ("34", "36"),
            "popup_full_screen": ("26", "29", "37.0")} | {
            route: ("26", "29", "31") for route in ("shade", "shade_full", "shade_split", "shade_split_full")}


def faults(result):
    """What kept the rig from measuring this row."""
    if result["status"] in ("rig_error", "not_measured"):
        # A button that Android itself hides only spoils the rows of calls.
        hidden = any(result["calls"][focus]["untouched"] for focus in ("on", "off")) if "calls" in result else False
        return [] if UNBLOCKED in result["note"] or hidden else [result["note"][-500:]]
    if result["status"] == "not_offered":
        return []  # Nothing to measure on this version, which is no fault of the rig.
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


def left_changed(results):
    """Where phone_changed didn't change everything, or the next route didn't find all of it put back, with focus off and on."""
    rows = {result["route"]: result for result in results}
    if "phone_changed" not in rows:
        return []
    changed, after = rows["phone_changed"], rows["cold_open"]
    if not changed["runs"] or not after["runs"]:
        return ["phone_changed or the route after it has no result."]
    # Android 8 only has buttons, and no command that changes the phone app.
    wanted = ["ahead", "side", "turns", "zone"] if after["image"] == "26" else ["ahead", "phone", "side", "turns", "way", "zone"]
    return [f"phone_changed only changed {run['changed']}." for run in (changed["control"], *changed["runs"])
            if run["changed"] != wanted] + [
            f"The route after phone_changed only put back {run['put_back']}." for run in (after["control"], after["runs"][0])
            if run["put_back"] != wanted]


def stops(results):
    """Whether the other jobs shouldn't run: a fault in a route they can count on, or no results at all."""
    unproven = lambda result: result["image"] in UNPROVEN.get(result["route"], ())
    return not results or bool(left_changed(results)) or any(faults(result) for result in results if not unproven(result))


if __name__ == "__main__":
    results = [result for path in Path(sys.argv[1]).glob("*.json") for result in json.loads(path.read_text())]
    for result in results:
        print(result["route"], result["status"], *faults(result), sep=" | ")
    print(*left_changed(results), sep="\n")
    sys.exit(stops(results))
