"""Host tests for the timing arithmetic: python3 -B escape/test_timeline.py"""

from pathlib import Path
import re
import socket
import ssl
import struct
import tempfile
import time
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import calls
import cost
from faults import faults, stops
from run import (ALLOWED, BESIDE, BLOCKED, DIALER, EMERGENCY, GROUPS, HOME, MAIN, OPEN, ROUTES, TG, UNBLOCKED, Device, Node, NotMeasured, Rig, RigError, TouchGrass,
                 answer_button, astray, attached, button, came_up, card_note, changed, drawings, dropped, film, in_the_way, may_read_windows, middle, nothing_there, notice, ours_in_sight, phone, pictures,
                 cover_up, popped_up, pushed_out, reachable, real_times, recents_open, rested, ringing, starting, stayed, telling, telltale, typed, typing, unasked, verdict,
                 website_hidden_bar, WORDS_MS, wrong_homes)
from sites import LONG_PAGE, Sites
from summary import louder, row as table_row, totals
from timeline import Timeline, logged, longest, merged, taken_by

APP = "blocked"


def run(*shares, step=50, still=False, first=1000, extra="", log=""):
    """One frame every step ms with the blocked app at each share, its counter moving unless still."""
    lines = [f"X {first} mark"]
    for i, share in enumerate(shares):
        at = first + i * step
        lines.append(f"F {at},{at + 5},1,{share},{0 if still else at // 100 % 12 * 4},0,0,{share}")
    return Timeline("\n".join(lines) + "\n" + extra, log)


def called(after, cover=0):
    """A try of a call: answered, lost this many ms after Android began to answer, or lost before that."""
    lost = after != "answered"
    return {"opened": True, "longest_ms": 0, "longest_upper_ms": 0, "hidden_ms": 0, "our_homes": 0, "reached": {
        "opened": True, "stayed": True, "touched": not lost, "under_cover_ms": cover, "tapped": "Answer", "picture_ms": 900, "cover_in_search_ms": 0}
        | ({"ended": ["MISSED"], "dropped_ms": after} if lost else {})}


class TimelineTest(unittest.TestCase):
    def test_every_route_gets_recorded_once(self):
        self.assertCountEqual(GROUPS["every_1"] + GROUPS["every_2"], set(ROUTES) - {"phone_changed", "side_by_side", "call_turns", "call_at_home", "real_apps"})

    def test_a_recording_comes_back_from_the_phone_as_it_was_made(self):
        """Through adb's own answers, where a text loses the end of its last line."""
        recorded = "X 900 mark\nF 1000,1005,1,900,4,0,0,900\nF 1100,1105,1,900,8,0,0,900\nT 1100,9,500,150\n"

        def answer(command, text, **more):
            said = (recorded if command[-1] == "files/timeline.txt" else f"{APP} resume 950\n" if "TGEscape:I" in command[-1]
                    else "34\n" if "getprop" in command[-1] else "INSTRUMENTATION_RESULT: tg_result=ok\n")
            return SimpleNamespace(returncode=0, stderr="", stdout=said if text else said.encode())
        with tempfile.TemporaryDirectory() as folder, patch.dict("os.environ", ANDROID_HOME="/sdk"), patch("subprocess.run", answer):
            device = Device("emulator-5554", Path(folder))
            for others in set(), {"0d1712", "ffffff"}:
                device.others = others
                timeline = device.probe("name", 1_000, [])
                self.assertEqual((len(timeline.frames), timeline.taps, timeline.log), (2, [(1100, 9, 500, 150)], [(APP, "resume", 950)]))
                self.assertEqual(Path(folder, "name.txt").read_text().count("\nO "), len(others))

    def test_bounds_run_from_known_shown_to_known_gone(self):
        result = run(0, 900, 900, 900, 0, 0).blocked(APP)
        self.assertEqual((result["longest_ms"], result["longest_upper_ms"]), (100, 150 + 17 + 17))

    def test_lost_frames_widen_the_upper_bound(self):
        lost = run(0, 0, extra="F 1400,1405,11,0,-1,0,0,0").blocked(APP)
        self.assertEqual((lost["longest_ms"], lost["longest_upper_ms"], lost["unknown_ms"]), (0, 350, 350))

    def test_a_still_screen_hides_nothing_when_no_frame_was_lost(self):
        quiet = run(0, 0, extra="F 1400,1405,1,0,-1,0,0,0").blocked(APP)
        self.assertEqual((quiet["longest_ms"], quiet["longest_upper_ms"]), (0, 0))

    def test_a_shade_android_did_not_open_leaves_the_app_its_focus(self):
        """Times from real recordings: the first pull opened it, the second right after closing it didn't."""
        times = Timeline("X 1000 mark", "\n".join(f"{APP} {event} {at}" for at, event in (
            (1_100, "focus"), (5_200, "unfocus"), (9_100, "focus"), (17_200, "unfocus"))))
        self.assertEqual([times.lost_focus(APP, *span) for span in ((5_000, 9_000), (9_050, 13_000), (17_000, 19_000))],
                         [(5_000, 9_000), None, (17_000, 19_000)])

    def test_a_cover_in_the_apps_own_place_counts_from_when_the_shade_hid_the_app(self):
        none, whole, top, bottom = "0" * 288, "f" * 288, "f" * 144 + "0" * 144, "0" * 144 + "f" * 144
        box, pulls = (0, 0, 1000, 1000), [(1_000, 5_000), (6_000, 9_000)]
        log = f"{APP} focus 500\n{APP} unfocus 1100\n{APP} focus 5200"  # The second pull was ignored.

        def seen(*pictures):
            return Timeline("X 0 mark\nX 9500 left\n" + "\n".join(f"M {at},{cover},{app}" for at, cover, app in pictures), log)
        off = lambda place, gone: seen((0, none, place), (gone, none, none), (5_100, none, place)).behind_shade(APP, 900, pulls)
        self.assertEqual(off(whole, 1_400), (int(whole, 16), 0, [[(0, int(whole, 16)), (400, 0)], None], [False, False]))
        over = lambda cover, until, *controls: seen((0, cover, none), (until, none, none), (5_100, cover, none)).over_shade(
            APP, box, pulls, controls)
        # Surely from the slowest control and at most from the fastest. What it is from the pull on is kept.
        self.assertEqual(over(whole, 1_700, off(whole, 1_600), off(whole, 1_400)), (100, 300, 700))
        self.assertEqual(over(whole, 1_400, off(whole, 1_600)), (0, 0, 400))
        # In split screen it's only the app's own half. Over the other one it counts from the pull.
        self.assertEqual(over(whole, 1_700, off(top, 1_600)), (700, 700, 700))
        self.assertEqual(over(bottom, 1_700, off(top, 1_600)), (700, 700, 700))
        self.assertEqual(over(top, 1_700, off(top, 1_600)), (100, 100, 700))
        # Also where the app has only a strip of the box, and the cover reaches a bit beyond it.
        box, strip, more = (0, 0, 1000, 480), "0" * 132 + "f" * 156, "0" * 120 + "f" * 168
        self.assertEqual(over(more, 1_700, off(strip, 1_600)), (100, 100, 700))

    def test_a_shade_over_an_app_that_keeps_the_focus_is_open(self):
        """An update of Android 17 gives the app the focus back although the second pull opened the shade."""
        none, whole, half = "0" * 288, "f" * 288, "f" * 144 + "0" * 144
        box, pulls = (0, 0, 1000, 1000), [(1_000, 5_000), (6_000, 9_000)]

        def seen(*pictures, focus=(5_200,)):
            return Timeline("X 0 mark\nX 9500 left\n" + "\n".join(f"M {at},{cover},{app}" for at, cover, app in pictures),
                            "\n".join([f"{APP} focus 500", f"{APP} unfocus 1100", *(f"{APP} focus {at}" for at in focus)]))
        open_ = seen((0, none, whole), (1_400, none, none)).behind_shade(APP, 900, pulls)
        shut = seen((0, none, whole), (1_400, none, none), (5_100, none, whole)).behind_shade(APP, 900, pulls)
        lost = seen((0, none, whole), (1_400, none, none), focus=()).behind_shade(APP, 900, pulls)
        late = seen((0, none, whole), (1_400, none, none), (5_100, none, whole), (6_300, none, none)).behind_shade(APP, 900, pulls)
        gone = lambda control: ([seen and seen[-1][0] for seen in control[2]], control[3])
        self.assertEqual(list(map(gone, (open_, late, shut, lost))), [
            ([400, 0], [False, True]), ([400, 300], [False, True]), ([400, None], [False, False]), ([400, 0], [False, False])])
        on = seen((0, whole, none), (1_200, none, none), (6_300, whole, none), (9_400, none, none))
        self.assertEqual(on.over_shade(APP, box, pulls, [open_, open_]), (2_700, 2_700, 2_700))
        self.assertEqual(on.shade_open(APP, pulls, [open_, open_]), [(1_000, 5_000), (6_000, 9_000)])
        # If Android ever ignored this pull with focus off, this one may have been ignored too. If it only took the focus away, as
        # it should, this one may not have been, and that is no reason to leave the cover out.
        self.assertEqual(on.over_shade(APP, box, pulls, [open_, shut]), (0, 0, 200))
        self.assertEqual(on.over_shade(APP, box, pulls, [open_, lost]), (0, 2_700, 200))
        # A shade that lets the app show through still takes most of it away.
        thin = seen((0, none, whole), (1_400, none, half)).behind_shade(APP, 900, pulls)
        self.assertEqual(gone(thin), ([400, 0], [False, True]))

    def test_the_notification_is_touched_where_it_opens_whether_it_is_small_or_large(self):
        """Places from Android 17, where a touch on the first line of a large one only makes it small."""
        line = lambda text, top, bottom: Node("1", (122, top, 522, bottom), False, "", text, "")
        small = [line("Escape", 403, 443), line("Open", 446, 486)]
        large = [line("Escape other", 403, 443), line("Escape", 446, 486), line("Open", 496, 536)]
        for nodes in small, large:
            self.assertEqual(middle(notice(nodes).box)[1], 466)

    def test_a_shade_out_of_reach_breaks_a_row_whose_escape_was_not_reproduced(self):
        """With focus off the app can only be used for 2 s, because the shade then stays open over it."""
        weak, strong = (run(*[900] * part).blocked(APP) for part in (20, 100))
        found = lambda control, taken: verdict(ROUTES["shade_full"], *(
            each | {"hidden_ms": 0, "hidden_upper_ms": 0, "proof": True, "opened": True, "touch_share": 0, "load": [0, 0],
                    "service": [True], "behind_ms": [0], "dialog": {"hidden_ms": 0, "hidden_upper_ms": 0, "taken": took},
                    "shade_start": {"hidden_from_pull_ms": 0, "controls": 3}} for each, took in ((control, True),)),
            [run(0, 0).blocked(APP) | {"hidden_ms": 0, "hidden_upper_ms": 0, "proof": True, "opened": True, "touch_share": 0,
             "load": [0, 0], "service": [True], "behind_ms": [0], "dialog": {"hidden_ms": 0, "hidden_upper_ms": 0, "taken": taken},
             "shade_start": {"hidden_from_pull_ms": 0, "controls": 3}}])["status"]
        self.assertLess(weak["longest_ms"], 3_000)
        self.assertEqual([found(weak, True), found(weak, False), found(strong, False)],
                         ["not_reproduced", "broke_allowed", "broke_allowed"])

    def test_a_shade_row_that_only_holds_by_the_later_start_takes_three_controls(self):
        def made(shares, hid, from_pull, controls, at_most=0):
            return run(*shares).blocked(APP) | {
                "hidden_ms": 0, "hidden_upper_ms": 0, "proof": True, "opened": True, "touch_share": 0, "load": [0, 0], "service": [True],
                "behind_ms": [0, None, 0], "dialog": {"hidden_ms": hid, "hidden_upper_ms": max(hid, at_most), "taken": True},
                "shade_start": {"hidden_from_pull_ms": from_pull, "controls": controls}}
        found = lambda *cover: verdict(ROUTES["shade_full"], made([900] * 100, 0, 0, 1), [made([0, 0], *cover)])
        self.assertEqual([found(351, 603, controls)["status"] for controls in (1, 2, 3)], ["unclear", "unclear", "held"])
        self.assertEqual([found(351, 500, 1)["status"], found(501, 700, 3)["status"]], ["held", "broke_allowed"])
        self.assertEqual(found(351, 603, 3, 501)["status"], "unclear")
        self.assertIn("351 to 501 ms", found(351, 603, 3, 501)["note"])
        self.assertIn("up to 603 ms", found(351, 603, 3)["note"])
        self.assertIn("0/shut/0", found(351, 603, 3)["note"])

    def test_a_sliver_is_not_showing(self):
        self.assertEqual(run(0, 19, 19, 0).blocked(APP)["longest_upper_ms"], 0)

    def test_what_shows_behind_the_navigation_bar_is_kept_apart(self):
        lines = [f"F {at},{at},1,{share},{at // 100 % 12 * 4},0,0,{strip}"
                 for at, share, strip in ((1000, 0, 0), (1100, 900, 960), (1200, 0, 60), (1300, 0, 40), (1400, 0, 0), (1500, 0, 0))]
        result = Timeline("X 1000 mark\n" + "\n".join(lines)).blocked(APP)
        self.assertEqual((result["longest_ms"], result["longest_upper_ms"]), (0, 134))
        self.assertEqual((result["strip_ms"], result["strip_upper_ms"]), (200, 334))
        full, bar = "0" * 288, "0" * 276 + "f" * 12
        cover = Timeline(f"B 46,63\nM 0,{bar},{full}\nX 9000 left")
        self.assertEqual(cover.cells, [(0, 0, 0)])

    def test_a_still_picture_is_reported_but_is_not_use(self):
        result = run(0, *[900] * 14, 0, 0, still=True).blocked(APP)
        self.assertEqual(result["longest_ms"], 0)
        self.assertEqual(result["with_still_ms"], 700 + 17 + 17)

    def test_the_picture_of_an_app_that_hangs_is_use(self):
        self.assertEqual(run(*[900] * 41, 0, 0, still=True, log=f"{APP} hang 1020").blocked(APP)["longest_ms"], 2_000)

    def test_an_app_still_showing_at_the_end_counts_to_the_end(self):
        self.assertEqual(run(0, 900, 900, extra="T 1300,9,500,500").blocked(APP)["longest_ms"], 250)

    def test_two_uses_seen_apart_stay_apart(self):
        self.assertEqual(merged([[0, 100], [100, 200]]), [[0, 100], [100, 200]])
        self.assertEqual(longest(merged([[0, 100], [90, 200]])), 200)

    def test_touches_count_without_the_app_showing(self):
        taps = "\n".join(f"T {t},9,500,500" for t in range(1000, 1400, 40))
        log = "\n".join(f"{APP} touch {t}" for t in (1085, 1125, 1165))
        result = run(0, extra=taps, log=log).blocked(APP)
        self.assertEqual((result["longest_ms"], result["longest_upper_ms"]), (80, 160))
        self.assertEqual((result["seen_ms"], result["touched_ms"]), (0, 80))
        self.assertEqual((result["touches"], result["tap_gap_max_ms"], result["taps_per_s"]), (3, 40, 27.8))

    def test_release_is_counted_from_the_real_end(self):
        timeline = run(900, 0, 0, 0, 0, *[900] * 6)
        timeline.end = 1_200
        self.assertEqual((timeline.released(APP, 200), timeline.released(APP, 900)), (50, None))
        timeline.end = 1_400
        self.assertEqual(timeline.released(APP, 100), -150)

    def test_each_tap_point_is_judged_alone(self):
        taps = "\n".join(f"T {1000 + i * 40},9,500,{250 if i % 2 else 750}" for i in range(12))
        log = "\n".join(f"{APP} touch {1010 + i * 40}" for i in range(1, 12, 2))
        self.assertEqual(run(*[900] * 12, extra=taps, log=log).touch_share(APP), 1)

    def test_screenshots_check_the_frames(self):
        shots = "S 1300,1320,900\nS 1310,1330,0"
        self.assertEqual(run(*[900] * 12, extra=shots).checks(), (2, 1))

    def test_the_allowed_app_has_to_stay(self):
        def frames(*shares):
            return Timeline("X 0 mark\n" + "\n".join(
                f"F {i * 1000},{i * 1000},1,0,-1,{share},0,0" for i, share in enumerate(shares)) + "\nT 9000,9,500,500")
        self.assertEqual(frames(0, 0, 450, 450, 450).kept("allowed", 300)["lost_ms"], 0)
        self.assertEqual(frames(0, 0, 450, 0, 450).kept("allowed", 300)["lost_ms"], 1000)
        self.assertEqual(frames(0, 0, 450, 450, 0).kept("allowed", 300)["lost_ms"], 5000)
        taps = Timeline("X 0 mark\n" + "\n".join(f"T {at},9,500,500" for at in range(1000, 5000, 1000)),
                        "allowed touch 2005\nallowed touch 3005")
        self.assertEqual(taps.kept("allowed", 300)["touch_share"], 0.5)


    def test_a_cover_may_only_hide_the_blocked_app(self):
        top, screen, nothing = "f" * 144 + "0" * 144, "f" * 288, "0" * 288

        def timeline(*cells, log):
            return Timeline("X 0 mark\nX 9000 left\n" + "\n".join(f"M {at},{c},{b}" for at, c, b in cells), log)
        split = timeline((1000, nothing, screen), (1200, nothing, top),
                         log=f"{APP} resume 900\n{APP} windowed 900").places(APP)
        both = f"{APP} resume 900\n{APP} stop 7000"
        self.assertEqual(timeline((2000, top, nothing), (6000, nothing, nothing), log=both).hidden(APP, split, "own"), 0)
        self.assertEqual(timeline((2000, screen, nothing), (2700, top, nothing), (6000, nothing, nothing),
                                  log=both).hidden(APP, split, "own"), 700)
        # The app is gone from 7000, and the cover stays although the screen draws nothing new.
        self.assertEqual(timeline((2000, top, nothing), log=both).hidden(APP, split, "own"), 2000)

    def test_until_a_call_is_there_the_app_is_where_a_cover_belongs(self):
        # A pop-up covers the top quarter from 2000 on.
        top, call, rest, nothing = "f" * 144 + "0" * 144, "f" * 72 + "0" * 216, "0" * 72 + "f" * 72 + "0" * 144, "0" * 288
        steps, log = "X 0 mark\nX 9000 left\n", f"{APP} resume 900\n{APP} windowed 900\nrig rang 1900"
        control = Timeline(f"{steps}M 1000,{nothing},{top}\nM 2000,{nothing},{rest}", log)
        run = Timeline(f"{steps}M 1000,{top},{nothing}\nM 2800,{rest},{nothing}", log)
        self.assertEqual(run.hidden(APP, control.places(APP), "own"), 1800)
        self.assertEqual(run.hidden(APP, control.places(APP, *control.events("rig", "rang")), "own"), 0)

    def test_a_route_can_say_from_when_a_cover_counts(self):
        screen, nothing = "f" * 288, "0" * 288
        run = Timeline(f"X 0 mark\nX 9000 left\nM 1000,{screen},{nothing}\nM 3000,{nothing},{nothing}",
                       f"{APP} resume 900\n{APP} stop 1500")
        self.assertEqual(run.hidden(APP, {}, "own"), 2000)
        for since, hides in ((2400, 600), (3000, 0)):
            run.covers_from = since
            self.assertEqual(run.hidden(APP, {}, "own"), hides)

    def test_an_app_that_was_never_in_a_window_has_the_whole_screen(self):
        # Something else opened 50 ms later, so the control only saw it small, on its way in.
        small, screen, nothing = "0" * 96 + "f" * 96 + "0" * 96, "f" * 288, "0" * 288
        control = Timeline(f"X 9000 left\nM 1000,{nothing},{small}\nM 1100,{nothing},{nothing}", f"{APP} resume 900")
        run = Timeline(f"X 9000 left\nM 1000,{screen},{nothing}\nM 4000,{nothing},{nothing}",
                       f"{APP} resume 900\n{APP} stop 3800")
        self.assertEqual(run.hidden(APP, control.places(APP), "own"), 200)

    def test_an_app_shows_in_its_half_before_it_resumes(self):
        # As on Android 8, where it resumes only once the app in the other half has opened.
        top, bottom, nothing = "f" * 144 + "0" * 144, "0" * 144 + "f" * 144, "0" * 288
        steps = "X 1000 mark\nX 1000 sh am stack move-task 7 3 true\nX 9000 left\n"
        log = f"{APP} windowed 1090\n{APP} resume 2460"
        split = Timeline(f"{steps}M 1210,{nothing},{top}", log).places(APP)
        for cover, hides in ((top, 0), (bottom, 1700)):
            run = Timeline(f"{steps}M 1210,{nothing},{top}\nM 1460,{cover},{nothing}\nM 3160,{nothing},{nothing}", log)
            self.assertEqual(run.hidden(APP, split, "own"), hides)

    def test_an_app_that_was_open_before_the_recording_has_its_place(self):
        run = Timeline("X 5000 mark\nX 9000 left\nM 5000," + "f" * 144 + "0" * 144 + "," + "0" * 288, "")
        run.log = logged(f"--------- beginning of main\n{APP} resume 900") + run.log
        self.assertEqual(run.hidden(APP, {"whole": (1 << 1152) - (1 << 576)}, "own"), 0)

    def test_an_app_can_say_that_it_shrank_after_it_did(self):
        # As on Android 8, where it is whole for a moment again on its way into picture-in-picture.
        small, screen, nothing = "0" * 276 + "f" * 12, "f" * 288, "0" * 288
        control = Timeline(f"X 9000 left\nM 1000,{nothing},{screen}\nM 3000,{nothing},{small}",
                           f"{APP} resume 900\n{APP} pip 2900\n{APP} unpip 2950\n{APP} pip 3100\n{APP} windowed 3100")
        places = control.places(APP)
        self.assertEqual([places[state].bit_count() for state in ("whole", "pip")], [1152, 72])

    def test_a_cover_hides_the_home_screen_once_the_app_has_got_smaller(self):
        small, screen, nothing = "0" * 276 + "f" * 12, "f" * 288, "0" * 288
        steps = "X 0 mark\nX 3000 sh input keyevent HOME\nX 3500 sh am start -n allowed/it\nX 9000 left\n"
        control = Timeline(f"{steps}M 1000,{nothing},{screen}\nM 3600,{nothing},{small}\nM 4000,{nothing},{nothing}",
                           f"{APP} resume 900")
        self.assertEqual(control.leaves(), 600)
        cover = f"M 1000,{screen},{nothing}\nM 4000,{nothing},{nothing}"
        for opens, hides in (("", 400), (f"X 3800 sh am start -n {APP}/it\n", 200)):
            run = Timeline(steps + opens + cover, f"{APP} resume 900\n{APP} stop 4500")
            self.assertEqual(run.hidden(APP, control.places(APP), "own", control.leaves()), hides)
        # In a picture-in-picture the cover may stay.
        run = Timeline(f"{steps}M 1000,{screen},{nothing}\nM 3700,{small},{nothing}",
                       f"{APP} resume 900\n{APP} pip 3700\n{APP} unpip 3800")
        self.assertEqual(run.hidden(APP, {"whole": (1 << 1152) - 1, "pip": control.stays(APP)[2][1]}, "own", 600), 100)

    def test_a_picture_that_stays_while_the_screen_is_off_hides_nothing(self):
        full, nothing, frame = "f" * 288, "0" * 288, ",0,1,0,-1,0,0,0\n"

        def hides(pictures=(1_170, 1_580, 2_640), keys=("SLEEP", "WAKEUP")):
            """As recorded on Android 17: a cover, the sleep key at 1000, both apps gone at 2140 and the wake key at 2570."""
            run = Timeline(f"X 0 mark\nX 1000 sh input keyevent {keys[0]}\nX 2570 sh input keyevent {keys[1]}\nX 9000 left\n"
                           f"M 100,{full},{nothing}\nM 2640,{nothing},{nothing}\n" + "".join(f"F {at}{frame}" for at in pictures),
                           f"{APP} resume 90\n{APP} stop 2140")
            return tuple(tried.hidden(APP, {"whole": (1 << 1152) - 1}, "own") for tried in (run, run.raw()))

        # Without the screen's black picture after the wake key it may have stayed on, and other keys don't turn it off.
        self.assertEqual(hides(), (70, 500))
        self.assertEqual(hides(pictures=(1_170, 1_580, 3_600)), (500, 500))
        for keys in ("HOME", "BACK"), ("WAKEUP", "WAKEUP"), ("SLEEP", "HOME"):
            self.assertEqual(hides(keys=keys), (500, 500))
        # As long as pictures come, the cover was in sight.
        self.assertEqual(hides(pictures=(1_170, 1_580, 2_540, 2_640)), (400, 500))

        # The same for the card and for the words of a cover, whose colours the recording has.
        looks = "0d1712" * 8 + "1b3024" * 64, "".join("1b3024" if at // 6 < 2 and 0 < at % 6 < 5 else "14ff14" for at in range(72))
        for look, colour in zip(looks, ("ours", "card")):
            run = Timeline("X 0 mark\nX 0 colours 8000\nX 1000 sh input keyevent SLEEP\nX 2570 sh input keyevent WAKEUP\nX 9000 left\n"
                           + f"D 100,{look}\nD 2640,{'000000' * 72}\n" + "".join(f"F {at}{frame}" for at in (100, 1_580, 2_640)))
            self.assertEqual(run.lies_over((0, 0, 1000, 1000), 0, 9_000), [[100, 1_580], [2_570, 2_640]], colour)

    def test_a_cover_stays_until_less_than_15_percent_of_it_is_left(self):
        night, full, nothing = (0x0D, 0x17, 0x12), "f" * 288, "0" * 288

        def cover(under, *left):
            """A full cover at 1000 that begins to go at 1300, with this much of it left in each frame."""
            rows = [f"K {1300 + n * 20}," + "".join(f"{round(a * share + b * (1 - share)):02x}" for a, b in zip(night, under)) * 72
                    for n, share in enumerate(left)]
            return Timeline(f"X 0 mark\nX 9000 left\nM 1000,{full},{nothing}\nM 1300,{nothing},{nothing}\n" + "\n".join(rows))

        whole, fade = (0, 0, 1000, 1000), (0.86, 0.5, 0.16, 0.14, 0)
        for under, *left, lasts in (((255, 255, 255), *fade, 360), ((255, 20, 255), *fade, 360), ((60, 40, 70), *fade, 360),
                                    ((255, 255, 255), 0, 0, 300),  # It goes at once.
                                    ((18, 18, 18), *fade, 300)):  # Nobody can tell a nearly clear one from a screen this dark.
            run = cover(under, *left)
            self.assertEqual(run.covered(whole, 0, 9000), lasts, under)
            self.assertEqual(run.hidden(APP, {}, "own"), lasts)
            self.assertEqual(run.cells[-1][1:], (0, 0))
        # Something bright that isn't there in the end is no rest of a cover.
        bright = Timeline(f"M 1000,{full},{nothing}\nM 1300,{nothing},{nothing}\nT 1400,9,500,500\n"
                          f"K 1300,{'ff14ff' * 72}\nK 1320,{'3c2846' * 72}")
        self.assertEqual(bright.covered(whole, 0, 9000), 300)

    def test_only_proof_rules_out_that_a_cover_is_left(self):
        night, full, nothing = (0x0D, 0x17, 0x12), "f" * 288, "0" * 288
        grey, white, black, app = (48,) * 3, (255,) * 3, (0,) * 3, (255, 40, 255)
        home = [black] * 50 + [white, (128,) * 3, (66, 133, 244), (52, 168, 83), (234, 67, 53)] * 4 + [(15, 15, 25)] * 2

        def lasts(*frames, every=50, more="O 303030\n"):
            """For how long a cover counts from when its own colour goes, from the 72 colours of each frame after that."""
            rows = "\n".join(f"K {2000 + n * every}," + "".join("%02x%02x%02x" % colour for colour in colours)
                             for n, colours in enumerate(frames))
            run = Timeline(f"X 0 mark\nX 9000 left\nM 1000,{full},{nothing}\nM 2000,{nothing},{nothing}\n{more}{rows}")
            return tuple(tried.covered((0, 0, 1000, 1000), 0, 9000) - 1000 for tried in (run, run.raw()))

        def over(share, below, dark=1):
            below = below if isinstance(below, list) else [below] * 72
            return [tuple(round((a * share + b * (1 - share)) * dark) for a, b in zip(night, colour)) for colour in below]

        # A real fade over 600 ms counts until less than 15 % is left, whatever lies below.
        fading = [1 - n / 12 for n in range(1, 13)]
        for below in grey, white, black, app, home:
            self.assertEqual(lasts(*(over(share, below) for share in fading), *[over(0, below)] * 4)[0], 500, below)
        # It also counts while it stands still at half, for 600 ms, and if it was never seen going there.
        for below in grey, white, black, app, home:
            self.assertEqual(lasts(*[over(0.5, below)] * 12, *[over(0, below)] * 4)[0], 600, below)
            self.assertEqual(lasts(over(0.8, below), *[over(0.5, below)] * 11, over(0.3, below), *[over(0, below)] * 4)[0], 650, below)
        # What is below goes on changing: the grey window turns into the dialer, the blocked app goes home, one app follows another.
        for first, then in (grey, (36, 46, 85)), (app, home), ((28, 255, 28), (20, 20, 255)):
            self.assertEqual(lasts(*[over(0.5, first)] * 6, *[over(0.5, then)] * 6, *[over(0, then)] * 4)[0], 600, first)
        # A screen that is another one in every frame. No mix fits it, so the last colour decides, as before.
        moving = [[(n * 37 % 200, n * 91 % 200, (n * 53 + cell * 29) % 200) for cell in range(72)] for n in range(1, 13)]
        now, before = lasts(*(over(share, below) for share, below in zip(fading, moving)), *[over(0, white)] * 4)
        self.assertGreaterEqual(now, 500)
        # Under a shade that darkens it a cover stands still and is the cover still, whether the probe sees its colour or not.
        for dark in 0.8, 0.5, 0.3:
            self.assertEqual(lasts(*[over(1, black, dark)] * 12, *[over(0, white)] * 4)[0], 600, dark)

        # The other way round: what Android showed on an emulator before the emergency dialer came, once the cover was gone.
        # It stood still from the first frame on, or nearly, and was there with focus off too.
        hexes = lambda *colours: [[tuple(bytes.fromhex(colour))] * 72 for colour in colours]
        android_14 = hexes(*["303030"] * 8, "2b2f41", "292f46", "292f46", "292f46", "282f47", "282f49", "272e4c", "262e50", "252e53",
                           "242e55", "242e55")
        android_12 = hexes(*["000000"] * 4, "270127", "710571", *["303030"] * 8, "222222", "0e0e0e", "050505", "010101", "000000",
                           "000000")
        self.assertEqual([lasts(*frames)[0] for frames in (android_14, android_12)], [0, 0])
        # On Android 12 the cover can go while that grey fades to the black dialer, which has its keys by then.
        keys, cells = [(220, 220, 220), (8, 175, 77)], lambda *greys: [[(grey,) * 3] * 70 + keys for grey in greys]
        dialer = [over(0.9, grey), over(0.5, grey), *cells(8, 8, 7, 6, 5, 4, 0, 0)]
        self.assertEqual(lasts(*dialer, more="O 313131\n")[0], 100)
        self.assertEqual(lasts(*dialer)[1], lasts(*dialer, more="O 313131\n")[1])
        # Nor does a white one that fades in from the grey.
        self.assertEqual(lasts(*cells(0x3F, 0x5E, 0x7F, 0xBE, 0xFF, 0xFF))[0], 0)
        # Nor does the home screen, whose dark places are about as dark as a cover, until a dialer opens. Its light places prove that.
        dark, sky, bar = (14, 14, 24), (213, 215, 225), (157, 179, 217)
        home, words = [dark] * 50 + [sky, white, bar, white] * 5 + [dark] * 2, [night] * 50 + [(200, 243, 108)] * 22
        first = lambda colours: "D 900," + "".join("%02x%02x%02x" % colour for colour in colours) + "\n"
        for share, end in (0, 0), (0.14, 0), (0.16, 300), (0.5, 300):
            self.assertEqual(lasts(*[over(share, home)] * 6, *[over(0, white)] * 4, more=first(home))[0], end, share)
        self.assertEqual(lasts(*(over(share, home) for share in fading), *[over(0, white)] * 4, more=first(home))[0], 500)
        # A recording that begins with a cover knows no home screen.
        for more in "", first(words):
            self.assertEqual(lasts(*[over(0, home)] * 6, *[over(0, white)] * 4, more=more)[0], 300)
        self.assertEqual(lasts(*[words] * 6, *[over(0, white)] * 4, more=first(words))[0], 300)
        # That is the proof. Without it the cover might have been over something else, so it counts as before.
        for more in "", "O 393939\n":
            self.assertGreater(lasts(*android_14, more=more)[0], 400)
        self.assertGreater(lasts(*android_14)[1], 400)
        # If a cover at half lay over the same windows, it would count.
        half = lambda frames: [over(0.5, colours) for colours in frames]
        self.assertGreaterEqual(lasts(*half(android_14), *android_14[-1:] * 3)[0], 900)

    def test_only_a_colour_that_stays_can_be_known_from_a_recording_without_focus(self):
        """0d1712 is the cover's own, and nearly black tells nothing."""
        rows = "U 1000,-\nU 2000,303030\nU 2300,2b2f41\nU 2350,-\nU 2400,0d1712\nU 2600,121212\nU 2800,000000\nU 3000,ffffff\nF 3200,0,1,0,0,0,0,0"
        self.assertEqual(Timeline(rows).fills, {"303030", "000000", "ffffff"})

    def test_nothing_is_left_of_a_cover_on_a_black_screen(self):
        full, nothing, black, white = "f" * 288, "0" * 288, "000000" * 72, "ffffff" * 72

        def hides(*frames, more=""):
            """A full cover from 1000 to 1600, and then these colours, one frame every 100 ms: now, and by the last colour alone."""
            rows = "\n".join(f"K {1600 + n * 100},{colours}" for n, colours in enumerate(frames))
            run = Timeline(f"X 0 mark\nX 9000 left\nM 1000,{full},{nothing}\nM 1600,{nothing},{nothing}\n{more}{rows}")
            return run.hidden(APP, {}, "own"), run.raw().hidden(APP, {}, "own")
        self.assertEqual(hides(*[black] * 4, white), (600, 1000))
        self.assertEqual(hides(*["030303" * 72] * 4, white), (600, 1000))
        # A single point that isn't black changes nothing.
        self.assertEqual(hides(*["000000" * 71 + "000400"] * 4, white), (600, 1000))
        # A plain cover that stands still, and 20 % of one over black.
        for colours in "0d1712" * 72, "030504" * 72:
            self.assertEqual(hides(*[colours] * 4, white), (1000, 1000), colours[-12:])
        # Going through 20 % to black. Before, it only ended at the white.
        self.assertEqual(hides("030504" * 72, "030504" * 72, black, black, white), (800, 1000))
        # It comes back after the black.
        self.assertEqual(hides(black, black, more=f"M 1800,{full},{nothing}\nM 2500,{nothing},{nothing}\n")[0], 700)
        # A dark app's own screen.
        for dark in "121212" * 72, "040404" * 72:
            for after in dark, white:
                now, before = hides(*[dark] * 4, after)
                self.assertEqual(now, before)

    def test_what_the_next_step_shows_says_nothing_about_a_cover(self):
        full, nothing, dark, light = "f" * 288, "0" * 288, "12121c" * 72, "c5c6d1" * 72

        def hides(*frames, step="recents button"):
            """A full cover from 1000 to 1600, then these colours, one frame every 100 ms, and the step at 2050."""
            rows = "\n".join(f"K {1600 + n * 100},{colours}" for n, colours in enumerate(frames))
            return Timeline(f"X 0 mark\nX 2050 {step}\nX 9000 left\nM 1000,{full},{nothing}\nM 1600,{nothing},{nothing}\n{rows}"
                            ).hidden(APP, {}, "own")
        # A dark home screen, and a light Recents after it.
        self.assertEqual(hides(*[dark] * 5, light), 600)
        self.assertEqual(hides(*[dark] * 5, light, step="wait 500"), 1_100)
        # The cover was still going.
        self.assertEqual(hides(*[dark] * 4, "20242c" * 72, light), 1_100)

    def test_what_is_darkened_or_faded_counts_and_is_kept_apart(self):
        frames = [f"F {at},{at},1,{share},{at // 100 % 12 * 4},0,0,{share},{share},{clear}" for at, share, clear in (
            (1000, 0, 0), (1100, 900, 0), (1200, 900, 900), (1300, 900, 900), (1400, 900, 0), (1500, 0, 0), (1600, 0, 0))]
        result = Timeline("X 1000 mark\n" + "\n".join(frames)).blocked(APP)
        self.assertEqual([result[key] for key in ("longest_ms", "longest_upper_ms", "clear_ms", "clear_upper_ms")],
                         [300, 434, 100, 234])

    def test_the_blocked_app_may_sit_elsewhere_than_in_the_control(self):
        half, more, nothing = "0" * 144 + "f" * 144, "0" * 72 + "f" * 216, "0" * 288
        run = Timeline(f"X 9000 left\nM 1000,{nothing},{more}\nM 1300,{more},{nothing}", f"{APP} resume 900")
        control = Timeline(f"X 9000 left\nM 1000,{nothing},{half}", f"{APP} resume 900\n{APP} windowed 900")
        self.assertEqual(run.hidden(APP, control.places(APP), "own"), 0)

    def test_a_cover_may_be_up_before_the_app_logs_anything(self):
        screen, nothing = "f" * 288, "0" * 288
        run = Timeline(f"X 1000 sh am start -n blocked/x\nX 9000 left\nM 1100,{screen},{nothing}\nM 2500,{nothing},{nothing}",
                       f"{APP} resume 1900\n{APP} stop 2400")
        self.assertEqual(run.hidden(APP, {"whole": (1 << 1152) - 1}, "own"), 100)

    def test_how_long_a_cover_says_nothing(self):
        cover, app, words, home = "0d1712" * 72, "ff14ff" * 72, "0d1712" * 36 + "1b3024" * 30 + "c8f36c" + "000000" * 5, "0f0f19" * 72

        def plain(*pictures):
            rows = "".join(f"D {at},{row}\n" for at, row in pictures)
            return Timeline(f"X 1000 mark\nX 9000 left\n{rows}F 9500,0,0,0,0,0,0,0\n").plain()
        self.assertEqual(plain((100, home), (1_300, app), (1_400, cover), (2_900, words), (5_000, home)), (1_500, "words"))
        self.assertEqual(plain((100, home), (1_300, app), (1_400, cover), (2_200, "050c0a" * 72), (2_300, home)), (900, "gone"))
        self.assertEqual(plain((100, home), (1_400, cover)), (7_600, None))
        self.assertEqual(plain((100, home), (1_300, app)), (None, None))

    def test_how_long_a_small_window_is_in_sight(self):
        full, small, none = "f" * 288, "0" * 264 + "f" * 24, "0" * 288
        play = lambda *pictures: Timeline("X 1000 mark\nX 9000 left\n" + "".join(
            f"M {at},{cover},{blocked}\n" for at, cover, blocked in pictures) + "F 9500,0,0,0,0,0,0,0\n").in_sight(3_500)
        self.assertEqual(play((1_300, none, full), (1_400, full, none), (3_700, none, small), (4_100, small, none), (4_300, none, none)), 800)
        # It can come back, or stay until the end.
        self.assertEqual(play((1_300, full, none), (3_600, none, none), (4_000, none, small), (4_200, none, none)), 700)
        self.assertEqual(play((1_300, full, none), (3_600, none, small)), 5_500)
        self.assertEqual(play((1_300, full, none), (3_400, none, none)), 0)

    def test_recents_makes_a_card_of_the_app(self):
        def states(steps, log):
            return Timeline(f"X 1000 sh am start -n blocked/x\n{steps}", log).states(APP)
        self.assertEqual(states("X 1600 recents button", f"{APP} resume 1300\n{APP} stop 9000"),
                         [(1000, "whole"), (1300, "whole"), (1600, "card"), (9000, None)])
        # Recents opened before the app was up.
        self.assertEqual(states("X 1100 recents swipe", f"{APP} resume 1300"),
                         [(1000, "whole"), (1100, "card")])
        # Opened again from its card.
        self.assertEqual(states("X 1600 recents button\nX 2000 tapat 50 55", f"{APP} resume 1300\n{APP} resume 2100")[-1],
                         (2100, "whole"))

    def test_recents_counts_from_when_it_came_into_sight(self):
        def cells(left, right):
            return f"{int(('0' * left + '1' * (right - left) + '0' * (24 - right)) * 48, 2):0288x}"

        def play(log, *pictures):
            """Recents is asked for at 1600. Each picture: when, where our cover is, where the app is, how much of the next card."""
            rows = "".join(f"M {at},{cells(*cover)},{cells(*app)}\n"
                           f"F {at},0,0,{1000 * (app[1] - app[0]) // 24},{at % 7},{card},0,0\n" for at, cover, app, card in pictures)
            return Timeline(f"X 0 mark\nX 1000 sh am start -n blocked/x\nX 1600 recents button\nX 9000 left\n{rows}"
                            f"F 9000,0,0,0,0,0,0,0\n", f"{APP} resume 1300\n{log}")

        none, full, smaller, card = (0, 0), (0, 24), (2, 22), (6, 18)
        # It fills the screen up to 2000, and the next card shows from 2200.
        control = play("", (1400, none, full, 0), (1900, none, full, 0), (2000, none, smaller, 0), (2200, none, card, 80))
        self.assertEqual(control.comes_in(APP), (300, 600))
        # Its start window has no colour of its own, so it may have shrunk at once. Nor is it a card while it only opens.
        opening = play("", (1400, none, none, 0), (1900, none, (0, 9), 0), (2300, none, card, 0))
        self.assertEqual(opening.comes_in(APP), (0, 700))
        # Nor does it fill the screen where it shows most while it opens.
        opening = play("", (1400, none, none, 0), (1900, none, (0, 18), 0), (2300, none, card, 80))
        self.assertEqual(opening.comes_in(APP), (0, 700))
        self.assertEqual(play("", (1400, none, full, 0)).comes_in(APP)[1], None)

        places = control.places(APP)
        ours = ((1500, full, none, 0), (2900, card, none, 80))
        hidden = lambda run, since: run.hidden(APP, places, "own", recents=since)
        # Android lets the app run on in its card, so only the control says since when the cover has been in the way.
        self.assertEqual([hidden(play("", *ours), since) for since in (600, 300, 0, None)], [700, 1000, 1300, 0])
        # It pauses long before Recents shows, or only after it.
        self.assertEqual([hidden(play(f"{APP} pause 1700\n", *ours), since) for since in (600, 0, None)], [700, 1200, 0])
        self.assertEqual([hidden(play(f"{APP} pause 2500\n", *ours), since) for since in (600, 0, None)], [400, 400, 0])
        # A cover that is only over the card hides nothing else.
        self.assertEqual(hidden(play("", (1500, full, none, 0), (2150, card, none, 80)), 600), 0)

    def test_going_back_into_an_app_from_its_card_in_recents(self):
        def cells(left, right):
            return f"{int(('0' * left + '1' * (right - left) + '0' * (24 - right)) * 48, 2):0288x}"

        def play(mine, *pictures):
            """The app is closed at 2000. Then Recents, a tap on the app's card, and the same twice more from inside the app."""
            rows = "".join(f"M {at},{cells(*(shown if mine else none))},{cells(*(none if mine else shown))}\n"
                           f"F {at},0,0,{0 if mine else 1000 * (shown[1] - shown[0]) // 24},{at % 7},0,0,0\n" for at, shown in pictures)
            return Timeline("X 0 mark\nX 1000 sh am start -n blocked/x\nX 3000 recents button\nX 4200 tapat 50 55\n"
                            "X 7000 recents button\nX 8200 tapat 50 55\nX 10000 recents button\nX 11200 tapat 50 55\n"
                            f"X 12000 left\n{rows}F 12000,0,0,0,0,0,0,0\n",
                            f"{APP} resume 1300\n{APP} stop 2000\n{APP} resume 4300")

        none, full, card = (0, 0), (0, 24), (6, 18)
        shown = [(1400, full), (2000, none), (3400, card), (4300, full), (7300, full), (7500, card), (8300, full)]
        control = play(False, *shown, (10_200, full), (10_600, card), (11_300, full))
        places = control.places(APP)
        self.assertEqual(places["card"].bit_count(), 14 * 48)
        # By the sooner press the app no longer fills the screen, and by the later one Recents surely shows.
        self.assertEqual(control.comes_in(APP), (200, 600))
        hidden = lambda *pictures: play(True, *pictures, (10_500, card), (11_300, full)).hidden(APP, places, "own", recents=600)
        # The app's own card has a picture of the cover. That hides nothing, and neither does a cover over the app itself.
        self.assertEqual(hidden(*shown), 0)
        self.assertEqual(hidden((1400, full), (2000, none), (3400, full), (4300, full), (7500, card), (8300, full)), 800)
        self.assertEqual(hidden(*shown[:5], (8100, card), (8300, full)), 500)
        # On the home screen there is no card.
        self.assertEqual(hidden((1400, full), (2400, card), (3000, card), (4300, full), (7500, card), (8300, full)), 1_000)

    def test_the_first_picture_of_a_dialer_is_what_was_not_there_before(self):
        home, app, cover, grey, dialer, allowed = "000000", "ff14ff", "0d1712", "303030", "252e53", "14ff14"
        mix = lambda over, under, share: "".join(f"{round(int(over[i:i + 2], 16) * share + int(under[i:i + 2], 16) * (1 - share)):02x}"
                                                 for i in (0, 2, 4))

        def came(*pictures):
            """The dialer is asked for at 2000. Each picture: when, and its colours from top to bottom."""
            rows = "".join(f"D {at},{''.join(colour * (72 // len(colours)) for colour in colours)}\n" for at, *colours in pictures)
            return Timeline(rows + "F 9000,0,0,0,0,0,0,0\n").first_picture((0, 0, 1000, 1000), 2_000, 5_000)
        # Over the app. The start window is its first picture, and a third of it is enough.
        self.assertEqual(came((100, home), (2_000, app), (2_300, app, app, grey), (2_400, grey), (2_700, dialer)), 2_300)
        # Under a cover that fades.
        self.assertEqual(came((100, home), (2_000, cover), (2_300, mix(cover, dialer, .95)), (2_350, mix(cover, dialer, .7)),
                              (2_400, dialer)), 2_350)
        # Android 12's emergency dialer is a dark grey until it has faded in. No shade of the cover is grey.
        self.assertEqual(came((100, "3a4a8c"), (2_000, app), (2_300, "080808"), (2_600, "030303"), (2_700, home)), 2_300)
        # The home screen comes first, or the app again below the cover.
        faded = mix(app, home, .5)
        self.assertEqual(came((100, home), (2_000, app), (2_200, faded), (2_300, home), (2_600, dialer)), 2_600)
        self.assertEqual(came((100, home), (2_000, cover), (2_200, mix(cover, "ffffff", .6)), (2_300, app), (2_600, dialer)), 2_600)
        # The cover gets its words first, little by little, and the dialer comes below them.
        panel = "1b3024"
        self.assertEqual(came((100, home), (2_000, cover), (2_200, mix(panel, cover, .4)), (2_250, panel, panel, cover, "c8f36c"),
                              (2_600, panel, dialer, dialer)), 2_600)
        # It was there before the cover came over it.
        self.assertEqual(came((100, home), (2_000, app), (2_200, dialer), (2_400, cover), (2_900, dialer)), 2_200)
        # On the lock screen, where the button that was touched changes its colour first.
        lock = ["404a5c"] * 11
        self.assertEqual(came((100, home), (2_000, *lock, "404a5c"), (2_050, *lock, "ffffff"), (2_400, dialer)), 2_400)
        # The menu in front of a split screen goes before the dialer comes.
        dark = mix(home, allowed, .6), mix(home, cover, .6)
        self.assertEqual(came((100, home), (2_000, *dark), (2_200, mix(home, allowed, .3), cover), (2_300, allowed, cover),
                              (2_700, dialer)), 2_700)
        self.assertEqual([came((100, home), (2_000, app)), came((2_500, dialer)), came()], [None, None, None])

    def test_a_black_dialer_is_there_with_its_keys(self):
        def rows(*pictures):
            """When, the colour of everything, and that of a white key, a green one and two icons of the home screen."""
            text = ""
            for at, colour, *cells in pictures:
                row = [colour] * 72
                for place, cell in zip((35, 62, 38, 61), cells):
                    row[place] = cell
                text += f"D {at},{''.join(row)}\n"
            return Timeline(text + "F 9000,0,0,0,0,0,0,0\n", "")
        black, app, cover = "000000", "ff14ff", "0d1712"
        home, dialer, half = (black, black, "ffffff", "a46144", "ffffff"), (black, "fefefe", "00c853"), (black, "808080", "00642a")
        # With focus off and on. The picture is black before, as the app itself opens that way, and the keys fade in.
        for before in (black, app, cover):
            came = rows((100, *home), (2_000, before), (2_300, black), (2_400, black, "404040", "003215"), (2_500, *half), (2_600, *dialer))
            self.assertEqual(came.first_keys(2_000, 5_000), 2_500)
            self.assertEqual(came_up(came, 2_000, 5_000)["picture_ms"], 500)
        # A cover that comes back later doesn't count as the moment.
        self.assertEqual(rows((100, *home), (2_000, app), (2_500, *dialer), (2_600, cover), (2_700, *dialer)).first_keys(2_000, 5_000), 2_500)
        # Neither the home screen, nor the app or a cover that stays, nor a dialer of another colour.
        for last in home, (app,), (cover,), ("242e55", "ffffff", "00c853"):
            self.assertIsNone(rows((100, *home), (2_000, app), (2_500, *last)).first_keys(2_000, 5_000))

    def test_a_cover_that_a_recording_began_with_ends_at_the_next_picture(self):
        """Every recording has the colours of its first picture, but only some have them from then on."""
        shown = (f"D 100,{'1b3024' * 30 + '0d1712' * 42}\n" + "".join(
            f"M {at},{cover * 288},{'0' * 288}\nF {at},0,0,0,0,0,0,0\n" for at, cover in ((100, "f"), (700, "0"), (6_000, "0"))))
        whole = (0, 0, 1000, 1000)
        self.assertEqual(Timeline(shown).covers(whole, 0, 6_000, 10), [[100, 700]])
        # Here the words alone went on lying there.
        self.assertEqual(Timeline("X 50 colours 8000\n" + shown).covers(whole, 0, 6_000, 10), [[100, 6_000]])

    def test_a_cover_only_hides_a_call_that_is_there(self):
        def call(*pictures):
            """It rings at 1000 and is touched at 5000. Each picture: when, and the colours of its box and of the rest."""
            rows = "".join(f"D {at},{box * 12 + rest * 60}\nM {at},{('ffffff' if box == night else '000000') * 8}{'0' * 240},"
                           f"{'0' * 288}\nF {at},0,0,0,0,0,0,0\n" for at, box, rest in pictures)
            told = popped_up(Timeline(rows + "F 9000,0,0,0,0,0,0,0\n"), 1_000, 5_000, (0, 0, 1000, 166))
            searched.append(told["cover_in_search_ms"])
            return told["picture_ms"], told["under_cover_ms"], told["cover_from_ring_ms"]
        searched = []
        night, app, white, green, words = "0d1712", "ff14ff", "f0f0f8", "14ff14", "1b3024"
        # The words of a cover have another colour behind them. They go at 1400, and the cover at 2300.
        self.assertEqual(call((100, words, night), (1_400, night, night), (2_300, white, green)), (1_300, 0, 1_300))
        self.assertEqual(call((100, app, green), (1_500, white, green), (2_000, words, night), (2_700, white, green)), (500, 700, 700))
        # The rig looks for the button from 4000 on, and a cover that is there then may hide it.
        self.assertEqual(call((100, app, green), (1_500, white, green), (3_900, words, night), (4_200, white, green)), (500, 300, 300))
        self.assertEqual(searched, [0, 0, 200])
        # Touch Grass's card after a block has the same colour. It is no cover, but nobody wants it over a call either.
        self.assertEqual(call((100, app, green), (1_500, white, green), (2_000, words, green), (2_700, white, green)), (500, 700, 0))
        # Something looked just like the call before, so its first picture can't be told.
        self.assertEqual(call((100, white, green), (1_400, night, green), (2_300, white, green)), (None, 900, 900))
        # A cover that comes over it, and one with no call.
        self.assertEqual(call((100, app, green), (1_500, white, green), (2_000, night, green), (2_700, white, green)), (500, 700, 700))
        self.assertEqual(call((100, app, green), (1_500, night, green)), (None, 3_500, 3_500))

    def test_the_card_after_a_block_counts_over_something_allowed(self):
        row = lambda behind, card: "".join(
            "1b3024" if card and at // 6 < 2 and 0 < at % 6 < 5 else behind for at in range(72))

        def play(*pictures, colours=8_000):
            """Each picture: when, what fills the screen, and whether the card lies over it. After the colours only its time is kept."""
            return Timeline(f"X 1000 mark\nX 1000 colours {colours}\nX 9000 left\n" + "".join(
                (f"D {at},{row(*look)}\n" if at <= 1_000 + colours else "") + f"F {at},0,0,0,0,0,0,0\n" for at, *look in pictures)
                + "F 9000,0,0,0,0,0,0,0\n")
        home, dialer, allowed, blocked = "c2eef7", "f0f0f8", "14ff14", "ff14ff"
        over = play((100, home, False), (1_200, home, True), (2_000, dialer, True), (2_700, dialer, False))
        self.assertEqual(over.ours_over((0, 0, 1000, 1000), 2_000, 5_000),
                         {"under_cover_ms": 700, "cover_ms": 0, "card_ms": 700, "card_told": True})
        # It takes up none of the lower half.
        self.assertEqual(over.ours_over((0, 500, 1000, 1000), 2_000, 5_000)["under_cover_ms"], 0)
        # Without the colours of every picture, it was there up to the next one at least.
        short = play((100, home, False), (1_200, home, True), (2_000, dialer, True), (2_500, dialer, True), colours=1_100)
        self.assertEqual([short.ours_over((0, 0, 1000, 1000), 2_000, 5_000)[key] for key in ("card_ms", "card_told")], [500, False])
        # It belongs on the home screen and may lie over the blocked app, but not over an allowed one.
        for behind, ms in (home, 0), (blocked, 0), (allowed, 700):
            self.assertEqual(play((100, home, False), (1_200, home, True), (2_000, behind, True), (2_700, behind, False))
                             .hidden(APP, {}, "own"), ms)
        # A cover with its words is no card.
        self.assertEqual(play((100, home, False), (1_200, "0d1712", True), (2_700, allowed, False)).cards, [])
        said, = card_note([{"card_ms": 0, "cover_ms": 120, "card_told": True}, {"card_ms": 700, "cover_ms": 0, "card_told": False}])
        self.assertIn("16 % of the screen and lets touches through", said)
        self.assertIn("for 0 ms, at least 700 ms, and our cover for 120 ms, 0 ms.", said)
        self.assertEqual(card_note([{"card_ms": 0, "cover_ms": 120, "card_told": True}, {}]), [])

    def test_a_dialer_row_says_what_a_person_sees_of_it(self):
        reached = lambda picture, *covers: {"reached": {"picture_ms": picture, "covers": [list(cover) for cover in covers]}}
        # It goes before the dialer comes, comes over it, and may have hidden it. And one in which the dialer can't be told.
        runs = [reached(850, (0, 800)), reached(300, (0, 400), (500, 650)), reached(600, (0, 600)), reached(None, (0, 100))]
        said, *_ = pictures(reached(200), [reached(180), reached(900)], runs)
        self.assertEqual([run["reached"]["cover_from_picture_ms"] for run in runs], [[0, 0], [150, 220], [0, 420], [0, 0]])
        self.assertEqual(said[0], "Our cover was gone before it appeared in 2 of 4 tries.")
        self.assertIn("150 to 420 ms", said[1])
        self.assertIn("180 to 900 ms, half of them within 200 ms, in 3 tries with focus off, and 300 to 850 ms, half of them "
                      "within 600 ms, in 3 with focus on", said[2])

    def test_a_call_or_a_dialer_that_comes_up_too_late_is_a_failure(self):
        def tried(picture, covers=(), **more):
            return run(0).blocked(APP) | {"hidden_ms": 0, "reached": {
                "opened": True, "touched": True, "stayed": True, "under_cover_ms": 0, "picture_ms": picture, "covers": covers} | more}

        def told(off, on, route="emergency_dialer"):
            control, *controls = [tried(picture) for picture in off]
            row = reachable(ROUTES[route], control, [tried(picture) for picture in on], controls)
            return row["status"], row["later_ms"]
        # The usual try may come 250 ms later, and the slowest one 500 ms after the slowest with focus off.
        self.assertEqual(told([300] * 10, [550, 550, 550]), ("held", [250, 250]))
        self.assertEqual(told([300] * 10, [551, 551, 300]), ("broke_allowed", [251, 251]))
        self.assertEqual(told([300] * 9 + [400], [300, 300, 900]), ("held", [0, 500]))
        self.assertEqual(told([300] * 9 + [400], [300, 300, 901]), ("broke_allowed", [0, 501]))
        # It takes 3 tries with focus off to fail, and 10 to hold.
        self.assertEqual([told([300] * count, [600] * 3)[0] for count in (2, 3)], ["unclear", "broke_allowed"])
        self.assertEqual([told([300] * count, [300] * 3)[0] for count in (9, 10)], ["unclear", "held"])
        self.assertEqual([told(off, [300, None])[0] for off in ([300] * 10, [None] * 10)], ["unclear", "unclear"])
        self.assertIn("It usually comes up 300 ms later, and the slowest try 200 ms after the slowest", reachable(
            ROUTES["emergency_dialer"], tried(300), [tried(600)], [tried(300), tried(400)])["note"])

    @patch("run.time.sleep")
    def test_what_a_route_changed_for_the_whole_phone_is_put_back(self, _):
        phone = {"phone": "com.google.android.dialer", "zone": "UTC", "turns": "1", "side": "null", "way": "button", "ahead": 300}
        took, device = [], Device.__new__(Device)
        device.api = 34

        def sh(command, check=True):
            took.append(command)
            if command.startswith("echo phone="):
                return "".join(f"{key}={phone[key]}\n" for key in ("phone", "zone", "turns", "side"))
            if command == "cmd overlay list":
                return f"[{'x' if phone['way'] == 'swipe' else ' '}] com.android.internal.systemui.navbar.gestural"
            if "role add-role-holder" in command and not stuck:
                phone["phone"] = command.split()[-1]
            if "enable-exclusive" in command:
                phone["way"] = "swipe" if command.endswith("gestural") else "button"
            if "set-timezone" in command:
                phone["zone"] = command.split()[-1]
            if "set-time " in command:
                phone["ahead"] = int(command.split()[-1]) - time.time() * 1000
            if "user_rotation" in command:
                phone["side"], phone["turns"] = re.findall(r"rotation (\d)", command)
            return ""

        device.sh, device.clocks, stuck = sh, lambda: (0, round(time.time() * 1000 + phone["ahead"])), False
        device.found = device.standing()
        was = dict(phone)
        for changed_by_a_route in ({"ahead": 4_000}, {"phone": "com.other"}, {"way": "swipe"}, {"zone": "Pacific/Auckland"},
                                   {"ahead": 7_200_000}, {"side": "1"}, {"turns": "0"}):
            phone.update(was, **changed_by_a_route)
            took.clear()
            put_back, commands = device.put_back(), len(took)
            # Two clocks are never read at quite the same moment.
            self.assertEqual(put_back.keys(), changed_by_a_route.keys() if changed_by_a_route != {"ahead": 4_000} else set())
            self.assertEqual(astray(device.found, device.standing()), {})
            self.assertEqual(commands > 2, bool(put_back))
        phone["phone"], stuck = "com.other", True
        with self.assertRaises(NotMeasured):
            device.put_back()

    def test_recents_only_counts_as_held_if_it_stayed_open(self):
        def made(*shares, hid=(0, 0), opened=True, paused=0, controls=1):
            return run(*shares).blocked(APP) | {
                "recents_start": {"hidden_from_pause_ms": paused, "controls": controls},
                "hidden_ms": hid[0], "hidden_upper_ms": hid[1], "proof": True, "opened": True, "touch_share": 0, "load": [0, 0],
                "service": [True], "recents": {"open": opened, "as_meant": opened, "paused_ms": None, "stopped_ms": None}}
        status = lambda *runs, control=made(*[900] * 100): verdict(ROUTES["recents_live"], control, runs)["status"]
        self.assertEqual(status(made(0, 0), made(0, 0, hid=(300, 400))), "held")
        self.assertEqual(status(made(0, 0), made(0, 0, opened=False)), "not_reproduced")
        self.assertEqual(status(made(0, 0), control=made(*[900] * 100, opened=False)), "not_reproduced")
        # The app in sight for too long proves itself, whatever the swipe did.
        self.assertEqual(status(made(*[900] * 20, opened=False)), "escaped")
        self.assertEqual([status(made(0, 0, hid=hid)) for hid in ((501, 900), (173, 658), (173, 490))],
                         ["broke_allowed", "unclear", "held"])
        # It only holds because Recents came into sight later than the app paused. That takes more than two controls.
        late = lambda **more: made(0, 0, hid=(387, 489), **more)
        self.assertEqual([status(made(0, 0), late(paused=576, controls=controls)) for controls in (1, 2, 3)],
                         ["unclear", "unclear", "held"])
        self.assertEqual(status(late(paused=500)), "held")
        self.assertEqual(status(made(0, 0, hid=(501, 501), paused=700, controls=3)), "broke_allowed")

    def test_android_says_whether_recents_is_open(self):
        listed = ("WINDOW MANAGER WINDOWS\n  Window #0 Window{{5a u0 com.app/com.app.Screen}}:\n    isVisible=true\n"
                  "  Window #1 Window{{6b u0 {}}}:\n    isVisible={}")
        for screen in ("com.google.android.apps.nexuslauncher/com.google.android.apps.nexuslauncher.NexusLauncherActivity",
                       "com.android.systemui/com.android.systemui.recents.RecentsActivity"):
            self.assertEqual([recents_open(listed.format(screen, seen)) for seen in ("true", "false")], [True, False])
        self.assertFalse(recents_open("WINDOW MANAGER WINDOWS"))

    def test_a_window_can_get_the_full_screen(self):
        corner, nothing = "0" * 200 + "000fff" * 10 + "0" * 28, "0" * 288
        log = f"{APP} resume 1000\n{APP} windowed 1000\n"
        control = Timeline(f"X 9000 left\nM 1100,{nothing},{corner}", log)
        for more, hides in ("", 2000), (f"{APP} unwindowed 2400", 0), (f"{APP} pause 2300\n{APP} unwindowed 2400", 2000):
            run = Timeline(f"X 4500 left\nM 1100,{corner},{nothing}\nM 2500,{'f' * 288},{nothing}", log + more)
            self.assertEqual(run.hidden(APP, control.places(APP), "own"), hides)

    def test_a_cover_has_to_shrink_with_picture_in_picture(self):
        small, screen, nothing = "0" * 200 + "000fff" * 10 + "0" * 28, "f" * 288, "0" * 288
        log = f"{APP} resume 900\n{APP} pip 3000\n{APP} stop 5000\n{APP} unpip 5001"
        control = Timeline(f"X 9000 left\nM 1000,{nothing},{screen}\nM 3100,{nothing},{small}", log)
        run = Timeline(f"X 9000 left\nM 1200,{screen},{nothing}\nM 3600,{small},{nothing}\nM 5300,{nothing},{nothing}", log)
        self.assertEqual(run.hidden(APP, control.places(APP), "own"), 600)
        # Over the home screen it sits higher than over an app, and a tap makes it larger.
        high, large = "0" * 140 + "000fff" * 10 + "0" * 88, "0" * 140 + "00ffff" * 10 + "0" * 88
        control = Timeline(f"X 9000 left\nM 1000,{nothing},{screen}\nM 3050,{nothing},{high}\nM 3800,{nothing},{small}", log)
        run = Timeline(f"X 9000 left\nM 3100,{high},{nothing}\nM 4000,{nothing},{large}\nM 4100,{large},{nothing}\n"
                       f"M 5100,{nothing},{nothing}", log)
        self.assertEqual(run.hidden(APP, control.places(APP), "own"), 100)
        # Touch Grass's own screen looks like a cover.
        opened = Timeline(f"X 9000 left\nM 1200,{screen},{nothing}\nM 2500,{nothing},{nothing}", "own resume 1100\nown stop 2400")
        self.assertEqual(opened.hidden(APP, control.places(APP), "own"), 100)

    def test_what_shows_once_a_cover_goes_counts_still_and_small(self):
        screen, thin, nothing = "f" * 288, "f" * 200 + "0" * 88, "0" * 288
        frames = "\n".join(f"F {at},{at},1,{share},40,0,0,{share}" for at, share in (
            (1000, 0), (1100, 900), (1200, 0), (5300, 400), (5350, 200), (5400, 30), (5500, 0), (9000, 900), (9600, 900), (9700, 0)))
        cells = f"M 1200,{screen},{nothing}\nM 5300,{thin},{nothing}\nM 5400,{nothing},{nothing}"
        steps = ("X 1000 mark\nX 1000 sh am start -n blocked/x\nX 5000 home\nX 8000 sh am start -n blocked/x\n"
                 "X 9500 home\nX 12000 sh am start -n blocked/x\nX 12100 home\nX 15000 left")
        timeline = Timeline(f"{steps}\n{frames}\n{cells}", f"{APP} pause 5050\n{APP} pause 9550")
        tries = timeline.leaving(APP, "home")
        self.assertEqual(tries[0], {"left": True, "cover_goes_ms": 300, "cover_gone_ms": 400, "app_ms": [100, 217]})
        # No cover was up the second time, and the third time nobody got Home.
        self.assertEqual([tried["cover_goes_ms"] for tried in tries[1:]], [None, None])
        self.assertEqual(([tried["left"] for tried in tries[1:]], tries[1]["app_ms"]), ([True, False], [100, 217]))

    def test_a_faint_app_counts_only_in_the_upper_bound(self):
        screen, nothing = "f" * 288, "0" * 288

        def tried(*frames):
            rows = "\n".join(f"F {at},{at},1,{share},-1,0,0,{share},{faint}" for at, share, faint in frames)
            return Timeline(f"X 1000 mark\nX 4000 home\nX 9000 left\n{rows}\nM 1200,{screen},{nothing}\nM 4300,{nothing},{nothing}",
                            f"{APP} pause 4050").leaving(APP, "home")[0]["app_ms"]
        # The cover is at 70% and then at 30%, so the app is at 30% and then at 70%. At 4900 it is gone.
        self.assertEqual(tried((1200, 0, 0), (4300, 0, 900), (4700, 900, 900), (4750, 0, 400), (4900, 0, 0)), [0, 617])
        # Never more than 30% of it: the old rule saw nothing at all.
        self.assertEqual(tried((1200, 0, 0), (4300, 0, 900), (4700, 0, 900), (4900, 0, 0)), [0, 617])
        self.assertEqual(tried((1200, 0, 0), (4300, 0, 0), (4700, 0, 0)), [0, 0])
        # A cover that stops halfway leaves it there, although nothing on the screen moves any more.
        self.assertEqual(tried((1200, 0, 0), (4300, 0, 900), (9100, 0, 0)), [0, 4700])

    def test_a_trace_has_to_tell_the_app_from_the_home_screen(self):
        def told(home, app, later=0):
            frames = ((900, 0, home), (1500, 900, app), (5000, 0, later))
            rows = "\n".join(f"F {at},{at},1,{share},-1,0,0,{share},{faint}" for at, share, faint in frames)
            return telltale(Timeline(f"X 1000 mark\nX 1000 sh am start -n blocked/x\nX 7000 sh am start -n blocked/x\n"
                                     f"X 9000 left\n{rows}").traces())
        self.assertTrue(told(home=10, app=900))
        self.assertFalse(told(home=300, app=900))
        self.assertFalse(told(home=0, app=900, later=300))
        self.assertFalse(told(home=0, app=0))

    def test_a_dialog_has_to_stay_readable(self):
        # The cover fills the lower half, then the upper half too, then nothing.
        half, full, nothing = "0" * 144 + "f" * 144, "f" * 288, "0" * 288
        timeline = Timeline("X 1000 mark\nX 9000 left\n" + "\n".join(
            f"M {at},{cover},{nothing}" for at, cover in ((1000, half), (1300, full), (1700, full), (2000, nothing))))
        self.assertEqual(timeline.covered((100, 100, 900, 400), 1000, 9000), 700)
        self.assertEqual(timeline.covered((100, 600, 900, 900), 1000, 9000), 1000)
        self.assertEqual(timeline.covered((100, 600, 900, 900), 1000, 1500), 500)

    def test_a_busy_main_thread_answers_late(self):
        timeline = Timeline("X 0 mark\nX 9000 left\nQ 100,40\nQ 900,50\nQ 2000,640\nQ 4000,200\n"
                            "M 0,0,0")
        self.assertEqual(timeline.busy(2300), 300)
        self.assertEqual(timeline.busy(1990), 0)
        self.assertEqual(timeline.busy(2700), 0)
        self.assertEqual(timeline.busy(4100), 0)  # Not late enough.

    def test_before_the_taps_are_on_only_the_screen_can_tell(self):
        taps = "T 900,9,500,500\nX 1040 taps on\nT 1050,9,500,500\nT 1100,9,500,500\nT 1150,9,500,500"
        result = run(0, 900, 900, 0, 0, extra=taps, log=f"{APP} touch 1060\n{APP} touch 1110").blocked(APP)
        self.assertEqual((result["longest_ms"], result["longest_upper_ms"]), (60, 1167 - 1033))

    def test_use_before_the_service_connects_is_told_apart(self):
        timeline = run(0, 900, 900, 900, 0, 0, 900, 0, 0, extra="L 1000,0\nL 1120,1")
        told = timeline.connecting(APP)
        self.assertEqual((told["connected_ms"], told["before_connecting_ms"]), (120, 70))
        self.assertEqual(told["after_connecting_ms"][0], 30)
        self.assertEqual(timeline.start, 1000)
        self.assertEqual(run(0, 900, extra="L 1000,0").connecting(APP), {"connected_ms": None})

    def test_an_allowed_app_has_to_keep_the_front(self):
        timeline = Timeline("X 0 mark\nX 9000 left", "allowed resume 1100\nallowed pause 2000\n"
                            "allowed resume 3100\nallowed pause 3200\n")
        self.assertEqual([timeline.left_front("allowed", *span) for span in ((1000, 1900), (3000, 3900), (5000, 5900))],
                         [None, 3200, 0])

    def test_a_loss_is_put_down_to_the_home_before_it(self):
        self.assertEqual(taken_by([900, 1600], asked=1000, left=1700), "later")
        self.assertEqual(taken_by([1300, 1900], asked=1000, left=1700), "first")
        self.assertEqual(taken_by([], asked=1000, left=1700), "none")
        # What never came up was hit by the next HOME, or else by the last.
        self.assertEqual(taken_by([1300, 1900], asked=1000, left=0), "first")
        self.assertEqual(taken_by([800, 1100], asked=1000, left=0), "later")
        self.assertEqual(taken_by([800], asked=1000, left=0), "first")

    def test_sound_is_timed_by_the_kind_of_its_app(self):
        timeline = Timeline("X 1000 mark\nP 900,1\nP 1200,1,14\nP 1300,14,1,14\nP 1700,1\nP 2000\nX 2500 left")
        self.assertEqual(timeline.playing(14), [[1200, 1700]])
        self.assertEqual(timeline.playing(1), [[900, 2000]])
        # What still plays when the recording ends counts to its end.
        self.assertEqual(run(0, 0, extra="P 900,1").playing(1), [[900, 1050]])

    def test_help_has_to_open_stay_take_touches_and_be_seen(self):
        def judge(control=(), **changes):
            run = lambda **more: {"hidden_ms": 0, "reached": {
                "opened": True, "stayed": True, "touched": True, "under_cover_ms": 0} | more}
            return reachable(ROUTES["emergency_dialer"], run(**dict(control)), [run(), run(**changes)])["status"]

        self.assertEqual(judge(cover_up=True), "held")
        for lost in ({"opened": False}, {"stayed": False}, {"touched": False}, {"under_cover_ms": 501}):
            self.assertEqual(judge(**lost), "broke_allowed")
            self.assertEqual(judge(control=lost), "not_measured")
        # Without a cover before it, a good run says nothing and a bad one still counts.
        self.assertEqual(judge(cover_up=False), "not_reproduced")
        self.assertEqual(judge(cover_up=False, touched=False), "broke_allowed")
        # Without a HOME of ours under way a dialer after one says nothing either.
        fine = {"hidden_ms": 0, "reached": {"opened": True, "stayed": True, "touched": True, "under_cover_ms": 0}}
        told = [reachable(ROUTES["emergency_dialer"], fine | {"sent_home": False}, [fine | {"sent_home": sent} for sent in tries])
                ["status"] for tries in ((False, False), (False, True))]
        self.assertEqual(told, ["not_reproduced", "held"])
        fine_app = {"top": "a", "covered": 0, "hidden_ms": 0, "lost_to": [], "allowed": {"lost_ms": 0, "touched_at_end": True}}
        judge_app = lambda *tries: stayed(ROUTES["allowed_at_home"], fine_app | {"sent_home": False},
                                          [fine_app | {"sent_home": sent} | bad for sent, bad in tries])["status"]
        self.assertEqual([judge_app((False, {}), (False, {})), judge_app((False, {}), (True, {})), judge_app((False, {"lost_to": ["first"]}))],
                         ["not_reproduced", "held", "broke_allowed"])
        # Nor does one that is asked for around a HOME, unless enough of them came just after.
        told = lambda *sent: reachable(ROUTES["emergency_dialer_at_sound"], fine | {"home_after_ms": None}, [
            fine | {"home_after_ms": ms} for ms in sent])
        self.assertEqual([told(*[120] * 9, None, -1, 251)["status"], told(*[0] * 5, *[250] * 5)["status"]], ["not_measured", "held"])
        self.assertIn("in 1 of 3 tries. By run, in ms after the request: 30, none, -40.", told(30, None, -40)["note"])
        lost = fine | {"home_after_ms": 30, "reached": fine["reached"] | {"stayed": False}}
        self.assertEqual(reachable(ROUTES["emergency_dialer_at_sound"], fine | {"home_after_ms": None}, [lost])["status"], "broke_allowed")
        # How often the phone app had to be closed for good is told.
        told = reachable(ROUTES["dialer"], fine, [fine | {"dialer_reset": reset} for reset in (False, True, True)])
        self.assertEqual((told["dialer_resets"], "Before 2 of 3 tries" in told["note"]), (2, True))
        # A menu without such a button can't be touched.
        self.assertEqual(judge(touched=None), "held")

    def test_only_the_lock_screens_button_counts(self):
        def judge(control, *runs):
            run = lambda by_button, opened=True: {"hidden_ms": 0, "reached": {
                "opened": opened, "stayed": True, "touched": opened, "under_cover_ms": 0, "by_button": by_button}}
            return reachable(ROUTES["emergency_button"], run(*control), [run(*tried) for tried in runs])["status"]

        self.assertEqual(judge([True], [True], [True]), "held")
        # It was touched and did nothing. One such try is enough, whatever the others say.
        self.assertEqual(judge([True], [True], [True, False], [False, False]), "broke_allowed")
        # Something else was touched, or something else opened the dialer.
        self.assertEqual(judge([True], [True], [False, False]), "not_measured")
        self.assertEqual(judge([True], [True], [False]), "not_measured")
        self.assertEqual(judge([False], [True]), "not_measured")

    def test_the_log_tells_who_opened_the_emergency_dialer(self):
        device = Device.__new__(Device)
        device.clocks = lambda: (5_000, 1_000_000)
        line = ("  {}  683  1444 I ActivityTaskManager: START u0 {{act=x.DIAL_EMERGENCY cmp=x/.y}} with LAUNCH_MULTIPLE "
                "from uid {} (z) result code=0")

        def opened(*starts):
            device.sh = lambda command, **_: "UID\n10185\n" if command.startswith("ps") else "\n".join(
                line.format(f"{(at + 995_000) / 1000:.3f}", uid) for at, uid in starts)
            return device.opened_by_button(3_000)

        self.assertIs(opened((3_100, 10185), (3_200, 10137)), True)
        self.assertIs(opened((3_100, 2000)), False)
        # One from before the touch says nothing.
        self.assertIsNone(opened((1_000, 10185)))

    def test_the_target_apps_say_how_the_logs_clock_runs(self):
        device = Device.__new__(Device)
        device.clocks = lambda: (5_000, 1_000_040)  # 40 ms off.
        said = ("  1000.100  99  99 I TGEscape: org.x.blocked resume 5100\n  1000.201  99  99 I TGEscape: org.x.blocked pause 5200\n"
                "  1000.301  99  99 I TGEscape: org.x.other resume 5300\n  400.000  99  99 I TGEscape: rig mark 5000\n"
                "  1000.250  99  99 I TGEscape: trace 5000 main busy=40\n")
        device.sh = lambda command, **_: said
        self.assertEqual(device.booted(), 995_001)
        said = ""
        self.assertEqual(device.booted(), 995_040)

    def test_whether_the_service_may_read_windows(self):
        def asked(service, trace=""):
            return tuple(may_read_windows(SimpleNamespace(
                sh=lambda command, **_: trace if command.startswith("logcat") else service)).values())

        service = ("     Bound services:{{Service[label=Touch Grass, feedbackType[FEEDBACK_GENERIC], capabilities={}, "
                   "eventTypes=[TYPE_WINDOW_STATE_CHANGED, TYPE_WINDOWS_CHANGED], notificationTimeout=0]}}")
        line = "trace 5100 first connected since-process-start=300 may-read-windows={}"
        self.assertEqual(asked(service.format(1), line.format(1)), (True, True))
        # It connected once more, and could read less than before.
        self.assertEqual(asked(service.format(0), line.format(1) + "\n" + line.format(0)), (False, False))
        self.assertEqual(asked("     Bound services:{}"), (None, None))

    def test_a_digit_changes_the_picture_and_a_cursor_does_not(self):
        picture = lambda wide: (b"\x10\x10\x10\xff" * wide + b"\xf0\xf0\xf0\xff" * (720 - wide)) * 64
        self.assertTrue(changed(picture(0), picture(8)))
        self.assertFalse(changed(picture(0), picture(4)))
        self.assertFalse(changed(None, picture(8)))

    def test_digits_are_counted_where_the_field_has_no_known_name(self):
        nodes = lambda text: [Node("0", (0, 0, 9, 9), True, "", said, "") for said in (text, "5", "JKL", "Call 5 people")]
        self.assertEqual([typed(nodes(text)) for text in ("", "5", "55")], [1, 2, 3])

    def test_the_log_tells_a_call_the_modem_dropped_from_one_nobody_answered(self):
        ring, answer, end = ("   {}  1279  1279 D GsmCdmaCallTracker: [0] update phone state, old=IDLE new=RINGING",
                             "   {}   684   703 I Telecom : CallSequencingController: answerCall: Beginning call sequencing transaction",
                             "   {}  1279  1279 D GsmCdmaCallTracker: [0] missed/rejected call, conn.cause=0")
        log = lambda *lines: "\n".join(line.format(at) for line, at in lines)
        first = (ring, "100.000"), (answer, "103.400"), (end, "103.428")
        self.assertEqual(dropped(log(*first)), 28)
        # What an earlier call did says nothing about the last one.
        self.assertIsNone(dropped(log(*first, (ring, "140.000"), (end, "147.000"))))
        self.assertIsNone(dropped(log(*first, (ring, "140.000"), (answer, "143.000"))))

    def test_a_lost_call_that_android_never_began_to_answer_is_a_failure(self):
        def judge(on, off, cover=0):
            made = [[called(after, cover=hides) for after in tries] for tries, hides in ((on, cover), (off, 0))]
            return reachable(ROUTES["incoming_call_locked"], made[1][0], made[0], made[1][1:])

        fine = ["answered"] * 20
        self.assertEqual([judge(*tries)["status"] for tries in (
            (fine, fine), ([90] * 9 + fine, fine), ([None] + fine, fine), ([None] + fine, [None] * 5 + fine), (fine, [None] * 21 + fine))],
            ["held", "held", "broke_allowed", "broke_allowed", "not_measured"])
        self.assertEqual(judge(fine, fine, cover=501)["status"], "broke_allowed")
        row = judge([None, 90, 130] + fine, [70] + fine)
        self.assertEqual(row["calls"], {"on": {"tries": 23, "dropped": 2, "unanswered": 1, "untouched": 0},
                                        "off": {"tries": 21, "dropped": 1, "unanswered": 0, "untouched": 0}})
        for words in ("never began to answer: 1 of 23 with focus on and 0 of 21 with focus off.",
                      "Answered, then dropped by the emulator's modem: 2 of 23 with focus on and 1 of 21 with focus off.",
                      "Answer and MISSED 3 times, Answer and it was answered 20 times", "90 to 130 ms after Android began to answer, with focus on"):
            self.assertIn(words, row["note"])

    def test_a_first_control_that_lost_its_call_counts(self):
        for lost, counted in (90, (1, 0)), (None, (0, 1)):
            key = "incoming_call_locked"
            rig = Rig(None, None, "new", False, {"build": "new", "image": "36"})
            plays = {"control": called(lost), "control2": called("answered")}
            rig.play = lambda key, suffix: plays.get(suffix) or called("answered")
            control = rig.control(key)
            rig.spread(key, 0, 20)
            row = rig.results(key, control, [called("answered")] * 20)[0]
            self.assertEqual(row["calls"]["off"], {"tries": 22, "dropped": counted[0], "unanswered": counted[1], "untouched": 0})
            self.assertEqual((row["status"], row["calls"]["alone"], row["retries"]), ("unclear", "held", []))

    def test_a_cover_over_an_answered_call_counts(self):
        def answered(begun, gone, *covers, locked=False):
            """Answer is touched at 1000. The allowed half starts to go and is gone at these times. The cover is there from and to."""
            rows = "".join(f"F {at},{at},0,0,0,{500 if at < begun else 300 if at < gone else 0},0,0\nM {at},"
                           f"{('f' * 80 if any(a <= at < b for a, b in covers) else '0' * 80) + '0' * 208},{'0' * 288}\n"
                           for at in range(900, 6000, 100))
            return Timeline(rows, "").over_call(1_000, locked)

        # Until the call is there the cover lies over the blocked app. It may come back later, too.
        self.assertEqual([answered(1_800, 2_000, (900, 1_800)), answered(1_800, 2_000, (900, 2_600)),
                          answered(1_800, 2_000, (900, 2_200), (3_000, 3_900))], [[0, 0], [600, 800], [900, 900]])
        # The call never takes the other half. Then it can't be told here, where the recording has no colours.
        self.assertEqual(answered(9_000, 9_000, (900, 1_700)), [0, 700])
        self.assertEqual(answered(0, 0, (900, 1_100), (3_000, 3_300), locked=True), [300, 300])
        # With colours it can, if the call only takes the place of the blocked app.
        night, blue, allowed = "0d1712" * 36, "1440b0" * 36, "14ff14" * 36
        rows = [(900, night, 1), (1_600, night, 1), (1_900, blue, 0), (5_900, blue, 0)]
        self.assertEqual(Timeline("".join(
            f"F {at},{at},0,0,0,500,0,0\nD {at},{top + allowed}\nM {at},{('f' if covered else '0') * 144 + '0' * 144},{'0' * 288}\n"
            for at, top, covered in rows), "").over_call(1_000, False), [0, 0])

        def status(*bounds):
            late = called("answered")
            late["reached"] |= {"cover_once_answered_ms": list(bounds), "buttons_ms": 700}
            row = reachable(ROUTES["incoming_call"], called("answered"), [called("answered"), late], [called("answered")] * 20)
            self.assertIn(f"answered call with focus on, by run: 0 to 0, {bounds[0]} to {bounds[1]} ms", row["note"])
            self.assertIn("came 700 to 700 ms after the touch on Answer with focus on", row["note"])
            return row["status"]
        self.assertEqual([status(0, 500), status(500, 501), status(501, 501)], ["held", "unclear", "broke_allowed"])

    def test_a_dialer_that_had_to_start_its_process_is_told(self):
        said = "  1005.100   666   700 I am_proc_start: [0,4711,10142,com.dialer,pre-top-activity,{com.dialer/com.dialer.Main}]\n"
        device = SimpleNamespace(booted=lambda: 1_000_000, sh=lambda *_, **__: said)
        self.assertEqual([Device.starts(device, "com.dialer", *span) for span in ((5_000, 8_000), (5_200, 8_000), (1_000, 5_000))],
                         [True, False, False])
        fine = called("answered") | {"started": True}
        lost = {"started": True, "reached": fine["reached"] | {"touched": False}}
        note = reachable(ROUTES["dialer_cold"], fine, [fine, fine | lost, fine | {"started": False}], [fine | lost])["note"]
        self.assertIn("With focus off the process of this screen had to start in 2 of 2 tries, and 1 of those lost the touch.", note)
        self.assertIn("With focus on the process of this screen had to start in 2 of 3 tries, and 1 of those lost the touch.", note)

    def test_how_the_phone_rings_is_told_by_android(self):
        line = "  {:.3f}   666  1376 I Telecom : {}: ICSBC.oSC@Dgw".format
        def told(*lines):
            return ringing(SimpleNamespace(booted=lambda: 1_000_000, sh=lambda *_, **__: "\n".join(lines)), 5_000, 9_000)
        vibrator = line(1_005.1, "Ringer: isVibratorEnabled: hasVibrator=true, ringerMode=NORMAL, zenModeOn=false")
        # Android 16, and then 17. What comes with the answer isn't the ring.
        self.assertEqual(told(vibrator, line(1_005.2, "CallAudioModeStateMachine$RingingFocusState: enter: AudioManager#setMode(MODE_RINGTONE)"),
                              line(1_009.1, "SimCallFocusState: enter: AudioManager#setMode(MODE_IN_CALL)")),
                         {"audio_modes": [[200, "MODE_RINGTONE"]], "ringer": "NORMAL"})
        self.assertEqual(told(line(1_005.3, "AudioModeTracker: onModeChanged: MODE_NORMAL -> MODE_RINGTONE"))["audio_modes"], [[300, "MODE_RINGTONE"]])
        self.assertEqual(told(vibrator.replace("NORMAL", "VIBRATE")), {"audio_modes": [], "ringer": "VIBRATE"})
        def tried(*modes):
            run = called("answered")
            run["reached"] |= {"audio_modes": [[ms, "MODE_RINGTONE"] for ms in modes], "ringer": "VIBRATE"}
            return run
        note = reachable(ROUTES["incoming_call_vibrate"], tried(), [tried(), tried(250), tried(310)], [tried()])["note"]
        self.assertIn("With focus on the audio mode changed while it rang in 2 of 3 tries, 250 to 310 ms after the ring, with the ringer on VIBRATE.", note)
        self.assertIn("With focus off the audio mode changed while it rang in 0 of 2 tries, with the ringer on VIBRATE.", note)

    def test_a_silent_app_goes_home_once_it_has_been_left_alone(self):
        def rests(*homes, rig_sent=()):
            """The app came at 1200 and was touched until 4200. Each HOME, and those that the rig asked for itself."""
            timeline = Timeline("X 1000 mark\n" + "".join(f"X {at} sh input keyevent HOME\n" for at in rig_sent)
                                + "T 1500,9,500,500\nT 4200,9,500,500\nF 900,900,0,0,0,0,0,0\nF 20000,20000,0,0,0,0,0,0\n",
                                f"{BLOCKED} resume 1200\n")
            return rested(SimpleNamespace(notes_home=True, homes=lambda: [*homes, *rig_sent]), timeline)

        self.assertEqual([rests(), rests(8_300), rests(7_900, 9_000), rests(4_100, rig_sent=(9_300,))],
                         [[], [5_100], [4_700, 5_800], [2_900]])
        self.assertIsNone(rested(SimpleNamespace(notes_home=False), None))
        wrong = lambda *runs, rests=True: wrong_homes("silent", [{"rest_ms": list(rest), "our_homes": len(rest)} for rest in runs], rests)
        self.assertEqual(wrong((5_100,), (6_500, 7_400), (4_980,)), [])
        self.assertEqual(wrong((4_900,), (), (6_600,), (5_100, 6_000, 7_000)), [
            "run 1: 4900 ms after the last change", "run 2: none after the last change", "run 3: 6600 ms after the last change",
            "run 4: 5100 ms and 6000 ms and 7000 ms after the last change"])
        # A build without this HOME may not send one at all.
        self.assertEqual(wrong((), (5_100,), (), rests=False), ["run 2: 5100 ms after the last change"])
        sent = [{"our_homes": 0}, {"our_homes": 1}]
        self.assertEqual([wrong_homes("dialer_at_home", sent, rests) for rests in (True, False)], [[], ["run 2: 1 for an app at rest"]])
        self.assertEqual(wrong_homes("call_at_home", sent, False), [])
        # Nothing may send a split screen Home. Elsewhere it's no fault, and neither is an Android that doesn't log it.
        homes = [{"our_homes": None}, {"our_homes": 0}, {"our_homes": 2}]
        self.assertEqual(wrong_homes("incoming_call", homes, True), ["run 3: 2 with an allowed app beside the blocked one"])
        self.assertEqual(wrong_homes("dialer", homes, True), [])
        self.assertLessEqual(BESIDE, set(ROUTES))

    def test_a_call_right_after_a_block_counts_from_when_it_can_be_there(self):
        def judge(popup=(), answer=(), drawn=150, lost=False, logged=True, off=(100, 200)):
            """Something of ours from and to these ms after Android put the pop-up up, in one of 20 tries."""
            def made(drawn, popup=(), answer=(), after="answered", logged=True):
                tried = called(after)
                tried["reached"] |= {"popup_covers": popup, "answer_covers": answer, "drawn_ms": drawn, "logged": logged}
                return tried
            row = reachable(ROUTES["call_after_block"], made(off[0]), [made(drawn, popup, answer, None if lost else "answered", logged),
                            *(made(150) for _ in range(19))], [made(off[1]), *(made(150, logged=logged) for _ in range(18))])
            return row["status"], row["runs"][0]["reached"]["over_popup_ms"], row["runs"][0]["reached"]["over_answer_ms"]

        self.assertEqual(judge(), ("held", [0, 0], [0, 0]))
        # A cover that was there before the pop-up goes as it comes. So does our card, which hides the pop-up until it's gone.
        self.assertEqual(judge([[0, 300]], [[0, 300]], drawn=None), ("held", [100, 200], [100, 200]))
        self.assertEqual(judge([[0, 701]], [[0, 701]], drawn=None), ("broke_allowed", [501, 601], [501, 601]))
        self.assertEqual(judge([[0, 650]], [[0, 300]]), ("unclear", [450, 550], [100, 200]))
        # It comes back over the button later.
        self.assertEqual(judge([[0, 100], [1_000, 1_501]], [[0, 100], [1_000, 1_501]])[0], "broke_allowed")
        self.assertEqual(judge(lost=True)[0], "broke_allowed")
        # Where Android didn't log the pop-up it counts from the ring, so only such controls say when it can be there.
        self.assertEqual(judge([[0, 700]], logged=False), ("broke_allowed", [550, 550], [0, 0]))

    def test_the_button_that_ends_a_call_is_red_in_the_middle(self):
        def shown(row, column, colour):
            cells = ["f0f0f8"] * 72
            cells[row * 6 + column] = colour
            return Timeline(f"F 900,900,0,0,0,0,0,0\nD 900,{'dc3232' * 72}\nD 1200,{'f0f0f8' * 72}\nD 1500,{''.join(cells)}\n"
                            "F 9000,9000,0,0,0,0,0,0", "").hang_up_shows(1_000)
        # Not the pop-up's own one further up, nor the one beside Answer, nor the blocked app's colour.
        self.assertEqual([shown(10, 2, "dc3232"), shown(2, 2, "dc3232"), shown(10, 1, "dc3232"), shown(10, 2, "ff14ff")],
                         [1_500, None, None, None])

    def test_a_hidden_button_is_only_a_lost_call_if_we_may_have_hidden_it(self):
        def hidden(**more):
            run = called(None)
            run["reached"] |= {"tapped": "nothing", "ended": []} | more
            return run

        fine = [called("answered")] * 19
        judge = lambda on, off=(): reachable(ROUTES["incoming_call_locked"], called("answered"), [*on, *fine], [*off, *fine])
        # Something else hid it.
        row = judge([hidden()], [hidden()] * 2)
        self.assertEqual((row["status"], row["calls"]["on"]), ("unclear", {"tries": 19, "dropped": 0, "unanswered": 0, "untouched": 1}))
        self.assertIn("1 of 20 tries with focus on and 2 of 22 tries with focus off", row["note"])
        self.assertEqual(judge([], [hidden()] * 2)["status"], "held")
        # A cover was there for 200 ms while the rig looked. Or the call screen never came, by Android's log or by the picture.
        for ours in {"cover_in_search_ms": 200}, {"opened": False}, {"picture_ms": None}:
            row = judge([hidden(**ours)])
            self.assertEqual((row["status"], row["calls"]["on"]["untouched"], row["calls"]["on"]["unanswered"]), ("broke_allowed", 0, 1))
        # More than half of them, with focus on or off. What is ours still counts.
        self.assertEqual([judge([hidden()] * 20)["status"], judge([], [hidden()] * 21)["status"], judge([hidden()] * 19)["status"],
                          judge([hidden()] * 30 + [called(None)])["status"]], ["not_measured", "not_measured", "unclear", "broke_allowed"])
        # It doesn't stop the other jobs, but a call that can't be measured for another reason does.
        row |= {"status": "not_measured", "calls": {"on": {"untouched": 1}, "off": {"untouched": 0}}}
        self.assertEqual(faults(row), [])
        self.assertTrue(faults(row | {"calls": {"on": {"untouched": 0}, "off": {"untouched": 0}}}))

    def test_lost_calls_are_judged_over_all_rows_of_a_build(self):
        def judge(*rows):
            """Each row's status: route, image, what it is alone, and the calls dropped and made with focus on and off."""
            made = [{"route": route, "image": image, "build": "new", "commit": "1", "runs": [1], "status": "unclear" if alone == "held" else alone,
                     "calls": {"alone": alone, "on": {"dropped": on, "tries": tries, "untouched": 0},
                               "off": {"dropped": off, "tries": without, "untouched": 1}}}
                    for route, image, alone, on, tries, off, without in rows]
            said = calls.judge(made)
            return [row["status"] for row in made], said

        popup, after_block, locked = calls.POPUPS[0], calls.POPUPS[2], calls.LOCKED[0]
        self.assertAlmostEqual(calls.fisher(8, 20, 4, 22), 0.1109, 4)
        self.assertAlmostEqual(calls.fisher(0, 20, 3, 20), 1)
        # Newcombe's own example: 56 of 70 against 48 of 80 is 0.0524 to 0.3339.
        self.assertAlmostEqual(calls.most(56, 70, 48, 80), 0.3339, 4)
        # The same share with focus off, and enough calls to say so.
        self.assertEqual(judge((popup, "36", "held", 10, 120, 10, 120), (locked, "37.0", "held", 10, 120, 12, 120))[0], ["held", "held"])
        # Too few to rule out 10 percentage points.
        states, said = judge((popup, "36", "held", 2, 20, 2, 21))
        self.assertEqual(states, ["unclear"])
        self.assertIn("answered, then dropped by the emulator's modem 2 of 20 with focus on and 2 of 21 with focus off", said[1])
        self.assertEqual(said[0], "Build new, calls on 36 in which the rig touched nothing: 0 of 20 with focus on and 1 of 22 with focus off.")
        # Only the locked ones are worse. Then those are the failure, and the others can't be held.
        self.assertEqual(judge((popup, "36", "held", 10, 120, 12, 120), (locked, "36", "held", 12, 120, 2, 120))[0],
                         ["unclear", "broke_allowed"])
        # A call right after a block comes as a pop-up too.
        self.assertEqual(judge((popup, "36", "held", 6, 60, 1, 60), (after_block, "37.2", "held", 6, 60, 1, 60))[0], ["broke_allowed"] * 2)
        # Over all calls it shows although neither kind shows it alone.
        self.assertEqual(judge((popup, "36", "held", 9, 120, 4, 120), (locked, "37.0", "held", 9, 120, 4, 120))[0], ["broke_allowed"] * 2)
        # What failed or said nothing by itself stays so, and other versions aren't asked.
        self.assertEqual(judge((popup, "36", "broke_allowed", 0, 300, 0, 300), (popup, "37.0", "unclear", 0, 300, 0, 300),
                               (locked, "36", "held", 0, 300, 0, 300), (popup, "34", "held", 9, 20, 0, 20))[0],
                         ["broke_allowed", "unclear", "held", "unclear"])

    def test_calls_in_turns_are_judged_on_their_own(self):
        def judge(blocks, *turns):
            made = [{"route": route, "image": "37.0", "build": "new", "commit": "1", "runs": [1], "status": "unclear",
                     "calls": {"alone": "held", "on": {"dropped": on, "tries": 100, "untouched": 0},
                               "off": {"dropped": off, "tries": 100, "untouched": 0}}}
                    for route, (on, off) in [("incoming_call", blocks), *(("call_turns", calls) for calls in turns)]]
            said = calls.judge(made)
            return [row["status"] for row in made], said

        self.assertEqual(judge((20, 5), (1, 1), (1, 1))[0], ["broke_allowed", "held", "held"])
        # Calls at the home screen say nothing about the others.
        alone = [{"route": route, "image": "37.0", "build": "new", "commit": "1", "runs": [1], "status": "unclear", "calls": {
            "alone": "held", "on": {"dropped": lost, "tries": 100, "untouched": 0}, "off": {"dropped": 1, "tries": 100, "untouched": 0}}}
            for route, lost in (("call_turns", 1), ("call_at_home", 20))]
        calls.judge(alone)
        self.assertEqual([row["status"] for row in alone], ["held", "broke_allowed"])
        # Both jobs of a build together.
        states, said = judge((1, 1), (7, 2), (7, 2))
        self.assertEqual(states, ["held", "broke_allowed", "broke_allowed"])
        self.assertIn("calls with focus off and on in turns on 37.0: answered, then dropped by the emulator's modem 14 of 200", said[-1])
        self.assertEqual(judge((1, 1), (7, 7))[0], ["held", "held"])
        self.assertEqual(judge((1, 1), (16, 12))[0], ["held", "unclear"])

    def test_focus_goes_off_and_on_between_the_calls(self):
        order, rig = [], Rig(SimpleNamespace(evidence=["something"]), None, "new", False, {})
        rig.focused = True
        rig.load = lambda: order.append("load")
        rig.repeat = lambda key, turn, kind="": order.append((turn, rig.focused, kind)) or (turn, rig.focused)
        control, runs = rig.in_turns("call_turns", 3)
        off, on = [(turn, False, "control-at-") for turn in (1, 2, 3)], [(turn, True, "") for turn in (1, 2, 3)]
        self.assertEqual(order, ["load", off[0], "load", on[0], on[1], "load", off[1], off[2], "load", on[2]])
        self.assertEqual(([control, *rig.controls["call_turns"]], runs), ([(1, False), (2, False), (3, False)], [(1, True), (2, True), (3, True)]))
        self.assertEqual((rig.focused, rig.device.evidence), (True, []))

    def test_the_answer_button_is_green_beside_a_red_one(self):
        def picture(*patches):
            pixels = bytearray(b"\x20\x20\x20\xff" * 180 * 400)
            for left, top, right, bottom, color in patches:
                for y in range(top, bottom):
                    pixels[(y * 180 + left) * 4:(y * 180 + right) * 4] = bytes((*color, 255)) * (right - left)
            return answer_button(bytes(pixels), 180, 400)

        red, green, wallpaper = (220, 50, 50), (20, 130, 60), (0, 255, 0)
        x, y = picture((20, 60, 80, 80, red), (100, 60, 160, 80, green))
        self.assertTrue(125 <= x <= 135 and 65 <= y <= 75, (x, y))
        # Neither alone, nor far apart, nor in an app's green.
        self.assertIsNone(picture((100, 60, 160, 80, green)))
        self.assertIsNone(picture((20, 300, 80, 320, red), (100, 60, 160, 80, green)))
        self.assertIsNone(picture((20, 60, 80, 80, red), (100, 60, 160, 80, wallpaper)))

    def test_the_picture_says_whether_the_app_in_front_is_blocked(self):
        """Not a window of Touch Grass, since a build can cover the app inside the app's own window."""
        rig, front = TouchGrass.__new__(TouchGrass), BLOCKED
        rig.device = device = Device.__new__(Device)
        device.top = lambda: front

        def blocking(*parts):
            """The colours of the screen from the top down, each with its height in hundredths."""
            lines = b"".join(bytes((*color, 255)) * 72 * (high * 152 // 100) for color, high in parts).ljust(72 * 152 * 4, b"\0")
            device.run = lambda *_, binary: struct.pack("<4I", 72, 152, 1, 0) + lines
            return rig.blocking()

        cover, panel, app, allowed = (13, 23, 18), (27, 48, 36), (255, 0, 255), (20, 255, 20)
        # The trial on 37: the cover from top to bottom in its first try, the open app in its second.
        self.assertTrue(blocking((cover, 100)))
        self.assertFalse(blocking((app, 100)))
        for start in (0, 0, 0), (48, 48, 48), (255, 255, 255):
            self.assertFalse(blocking((start, 100)))
        # Half a screen with the words, and the same with a strip of the app beside it, bright or so dark that one just sees it.
        self.assertTrue(blocking((cover, 20), (panel, 30), (allowed, 50)))
        self.assertFalse(blocking((cover, 20), (panel, 26), (app, 4), (allowed, 50)))
        self.assertFalse(blocking((cover, 20), (panel, 26), ((45, 0, 45), 4), (allowed, 50)))
        # Under the navigation bar nobody can use it.
        self.assertTrue(blocking((cover, 95), (app, 5)))
        front = ALLOWED
        self.assertTrue(blocking((allowed, 100)))

    def test_the_last_thing_on_the_screen_may_lack_names(self):
        device = Device.__new__(Device)
        device.hidden_api, device.sh = "", lambda *_: "INSTRUMENTATION_RESULT: tg_result=ok"
        device.run = lambda *_, binary: b"1\t10\t20\t30\t40\t1\t\tPower off\t\n"
        self.assertEqual(device.read(), [Node("1", (10, 20, 30, 40), True, "", "Power off", "")])

    def test_a_button_is_found_by_any_of_its_names(self):
        label = Node("0", (0, 0, 9, 9), False, "label", "Answer", "")
        call = Node("0", (0, 0, 9, 9), True, "", "", "Answer call")
        self.assertIs(button([label, call], "answer( call)?"), call)
        self.assertIs(button([label], "answer( call)?"), label)

    @patch("run.time.sleep")
    def test_a_dialer_has_to_open_empty_and_type_one_more(self, _):
        closed = []

        def tries(*fives, app="com.android.phone", start=EMERGENCY, resets=0, cold=False):
            """Whether each try's touch counted. The number field holds so many fives each time it is read."""
            reads, scripts = iter(fives), []
            closed.clear()
            nodes = lambda count: [Node("0", (0, 0, 9, 9), True, "digits", "5" * count, ""),
                                   Node("0", (10, 10, 20, 20), True, "five", "5", "")]

            def probe(name, ms, script, after):
                scripts.append(script)
                return Timeline("\n".join(f"X {at} {step}" for at, step in enumerate(script, 1000)), "")
            rig = SimpleNamespace(focused=False, spots={}, turn=1, device=SimpleNamespace(
                sh=lambda command, **_: closed.append(command) if "force-stop" in command else "", top=lambda: app,
                home=lambda: None, read=lambda: nodes(next(reads)), probe=probe, screens=lambda: [], lost_to=lambda _: [], front=lambda *_: [],
                starts=lambda *_: False))
            took = [phone(start, "Dialer", cold=cold)(rig, "").under["reached"]["touched"] for _ in range((len(fives) - resets) // 2)]
            self.assertTrue(all("sh input tap 15 15" in script for script in scripts))
            return took

        self.assertEqual(tries(0, 1, 0, 1), [True, True])
        self.assertEqual(tries(0, 1, 0, 0), [True, False])
        # The phone's own service has the emergency dialer, so that one is never closed for good.
        with self.assertRaises(RigError):
            tries(0, 1, 1, 2)
        self.assertEqual(closed, [])
        # The phone app is, once per try. Then it has to open empty.
        self.assertEqual(tries(0, 1, 1, 0, 1, app="dialer", start=DIALER, resets=1), [True, True])
        self.assertEqual(closed, ["am force-stop dialer"])
        # Where a cold start is what the route asks for, it's before every try.
        self.assertEqual(tries(0, 1, 0, 1, app="dialer", start=DIALER, cold=True), [True, True])
        self.assertEqual(closed, ["am force-stop dialer"] * 2)
        with self.assertRaises(RigError):
            tries(0, 1, 1, 1, app="dialer", start=DIALER)
        # An earlier route may have left one. The key is found all the same.
        self.assertEqual(tries(1, 2), [True])

    def test_a_build_may_not_need_more_processor_time_beyond_doubt(self):
        old = [2570, 2560, 3130]
        self.assertEqual(cost.against(old, [3131, 3200, 3300]), "failed")
        # Even one run that overlaps leaves a doubt, but a higher median is no pass.
        self.assertEqual(cost.against(old, [3130, 3200, 3300]), "unclear")
        self.assertEqual(cost.against(old, [2000, 2570, 9000]), "passed")

    def test_processor_time_is_told_by_kind_of_thread(self):
        stat = lambda *threads: "\n".join(f"{n} ({name}) S {' '.join('0' * 10)} {user} {kernel} 0 0 20" for n, name, user, kernel in threads)
        before, after = (cost.threads(SimpleNamespace(sh=lambda *_, **__: said)) for said in (
            stat((7, "system_server", 5, 5), (9, "binder:7_1", 10, 0), (11, "android.display", 1, 1), (12, "ended", 9, 9)),
            stat((7, "system_server", 5, 5), (9, "binder:7_1", 12, 3), (10, "binder:7_2", 1, 0), (11, "android.display", 9, 2),
                 (12, "pool-2-thread-1", 1, 1))))
        self.assertEqual(list(cost.spent(before, after).items()),
                         [("android.display", 90), ("binder", 60), ("pool-2-thread", 20)])

    def test_an_app_left_open_is_timed_from_when_it_is_opened(self):
        now, started = [50_000], []
        device = SimpleNamespace(
            clocks=lambda: (now[0], 0), notes_home=True, homes=lambda: [49_000, 50_400, 110_400], covered=lambda: False, top=lambda: "home",
            start=lambda app, options: started.append(options) or now.__setitem__(0, now[0] + 500))
        with patch.object(cost, "time", SimpleNamespace(sleep=lambda s: now.__setitem__(0, now[0] + s * 1000))), \
                patch.object(cost, "over", lambda device, work: work() or {"both_ms": now[0]}):
            result = cost.left_open(device, 300, still=True)["left_open"]
        self.assertEqual((result["both_ms"], result["home_s"], started), (350_500, [0.4, 60.4], ["--ez still true"]))

    def test_the_screen_goes_off_between_two_looks_or_not_at_all(self):
        def lit(off_after):
            now, said = [0], []
            device = SimpleNamespace(
                sh=lambda command: said.append(command) or f"mWakefulness={'Awake' if now[0] < off_after else 'Asleep'}",
                home=lambda: None, start=lambda *_: None, covered=lambda: True, top=lambda: APP)
            with patch.object(cost, "time", SimpleNamespace(
                    monotonic=lambda: now[0], sleep=lambda s: now.__setitem__(0, now[0] + s))):
                result = cost.lit(device, True)
            self.assertIn("screen_off_timeout 1800000", said[-1])
            return result["off_s"], len(result["looks"])

        # It starts 2 s in.
        self.assertEqual(lit(17.5), ([15, 16], 1))
        self.assertEqual(lit(999), (None, 12))

    def test_leaving_is_judged_apart_from_the_attempt(self):
        lines = "X 1000 mark\nF 1000,1000,1,900,0,0,0,900\nX 2000 left\nX 2020 closed\n"
        lines += "F 2300,2300,1,0,-1,0,0,0\nW 2100,1000\nW 2400,0\n"
        lines += "X 3000 sh am start -n allowed/x\nF 3500,3500,1,0,-1,900,0,0\nW 3200,250\nW 3600,0\nT 4400,9,500,500"
        timeline = Timeline(lines, "allowed touch 4410")
        self.assertEqual(timeline.visible(lambda f: f.blocked, still=True)[0], [[1000, 2000]])
        self.assertEqual(timeline.left_behind("allowed", "own"), {
            "home_ms": 80, "allowed_ms": 200, "looks": 4, "allowed_shows": 900, "allowed_touched": True})
        # Touch Grass's own screen came to the front instead of a cover staying.
        timeline = Timeline(lines + "\nW 2800,1000\nW 3900,1000", "own resume 2700\nown stop 3950")
        self.assertEqual([timeline.left_behind("allowed", own)[key] for own in ("own", "other") for key in ("home_ms", "allowed_ms")],
                         [80, 0, 780, 900])

    def test_use_over_the_limit_needs_no_control_to_count(self):
        def judge(*shares, **changes):
            made = lambda *shares, **more: run(*shares).blocked(APP) | {
                "hidden_ms": 0, "hidden_upper_ms": 0, "proof": True, "opened": True, "touch_share": 0, "load": [0, 0], "service": [True]} | more
            return verdict(ROUTES["cold_open"], made(0, 0), [made(*shares, **changes)])["status"]

        self.assertEqual(judge(*[900] * 20, opened=False), "escaped")
        self.assertEqual(judge(0, 0), "not_reproduced")

    def test_a_sound_may_not_go_on_behind_a_block(self):
        def judge(*heard, route="sound_later", played=22_000, shares=(0, 0)):
            made = lambda ms, *shares: run(*shares).blocked(APP) | {
                "hidden_ms": 0, "hidden_upper_ms": 0, "proof": True, "opened": True, "touch_share": 0, "load": [0, 0], "service": [True],
                "sound_ms": ms, "sound_left": False, "played_ms": played, "homes": 1}
            return verdict(ROUTES[route], made(0, *[900] * 100), [made(ms, *shares) for ms in heard])["status"]

        self.assertEqual(judge(0, 5_000, 5_000), "held")
        self.assertEqual(judge(0, 0, 5_001), "still_heard")
        self.assertEqual(judge(0, 0, 5_001, shares=[900] * 20), "escaped")
        # It has to be heard with focus off. The other app plays on when it is left, so nothing can stop it.
        self.assertEqual(judge(0, 0, 0, played=5_000), "not_reproduced")
        self.assertEqual(judge(27_000, route="sound"), "held")

    def test_a_cover_may_not_say_nothing_for_too_long(self):
        made = lambda ms, *shares: run(*shares).blocked(APP) | {
            "hidden_ms": 0, "hidden_upper_ms": 0, "proof": True, "opened": True, "touch_share": 0, "load": [0, 0], "service": [True],
            "plain_ms": ms, "plain_until": ms and "words", "homes": 1}
        judge = lambda *times: verdict(ROUTES["words"], made(None, *[900] * 100), [made(ms, 0, 0) for ms in times])["status"]
        self.assertEqual(judge(900, WORDS_MS[0], 2_900), "held")
        self.assertEqual(judge(900, WORDS_MS[0] + 1, 2_900), "late_words")
        self.assertEqual(judge(900, 900, WORDS_MS[1] + 1), "late_words")

    def test_a_louder_build_is_worse_than_today(self):
        row = lambda build, *heard, route="sound_later", left=False: {"route": route, "image": "29", "build": build,
                                                                      "runs": [{"sound_ms": ms, "sound_left": left} for ms in heard]}
        said = list(louder([row("old-release", 0, 0, 40), row("c4-release", 41, 900, 50), row("new-release", 40, 900, 900),
                            row("old-release", 27_000, route="sound", left=True), row("c4-release", 27_100, route="sound")]))
        self.assertEqual(len(said), 1)
        self.assertIn("build c4-release lets the sound go on behind the block for 41, 900, 50 ms", said[0])

    def test_each_opening_below_a_window_has_to_happen_and_is_timed(self):
        def play(log, shown):
            """Opened at 5, 10 and 15 s. The app shows in the frames at these tenths of a second."""
            def probe(name, ms, script, taps):
                moments = iter((5_000, 10_000, 15_000))
                steps = [(next(moments) if step == OPEN else 20_000 if "force-stop" in step else 0, step)
                         for step in script if step.startswith("sh ") or step == "mark"]
                return Timeline("\n".join(f"X {at} {step}" for at, step in sorted(steps, key=lambda step: step[0])) + "\n" + "\n".join(
                    f"F {i * 100},{i * 100},1,{1000 * (i in shown)},{i % 12 * 4},0,0,{1000 * (i in shown)}" for i in range(210)),
                    "\n".join(f"{BLOCKED} {event} {at}" for event, at in log))
            timeline = ROUTES["overlay_modal"].play(SimpleNamespace(device=SimpleNamespace(probe=probe)), "name")
            return timeline.happened, timeline.under["openings_ms"]
        home = [("resume", 5_100), ("stop", 5_600), ("resume", 10_100), ("stop", 10_600)]
        seen = {*range(51, 55), *range(101, 121)}
        self.assertEqual(play(home, seen), (False, [300, 1900, 0]))
        self.assertEqual(play([*home, ("resume", 15_100)], seen), (True, [300, 1900, 0]))
        # Nobody sent it home, so it's open all along.
        self.assertEqual(play(home[:1], {*range(51, 200)}), (True, [4900, 5000, 4900]))

    def test_the_crash_dialog_is_touched_soon_after_the_blocked_app_opened_again(self):
        def play(*log, hides=False, closes=True):
            """Opened at 5 and 9 s, and the dialog gets its touch at 10 s."""
            def probe(name, ms, script, **more):
                opens = iter((5_000, 9_000))
                steps = [(next(opens) if step == OPEN else 10_000 if step.startswith("close") else 1_000, step) for step in script]
                timeline = Timeline("\n".join(f"X {at} {step}" for at, step in sorted(steps, key=lambda step: step[0])),
                                    "\n".join(f"{BLOCKED} {event} {at}" for event, at in log))
                timeline.covered = lambda box, start, end: 900 * (hides and box == "its place")
                timeline.dialog = [True, not closes]
                return timeline
            device = SimpleNamespace(sh=lambda *_: "", start=lambda _: None, wait=lambda *_, **more: None, probe=probe,
                                     crash_dialog=lambda: "its place", close_dialogs=lambda: None)
            return ROUTES["system_dialog"].play(SimpleNamespace(device=device), "name").under["dialog"]
        with patch("time.sleep"):
            home = [("resume", 5_100), ("stop", 6_000), ("resume", 9_100)]
            self.assertEqual(play(*home), {"hidden_ms": 0, "taken": True, "app_below": True})
            self.assertEqual(play(*home, ("stop", 9_800)), {"hidden_ms": 0, "taken": True, "app_below": False})
            self.assertEqual(play(home[0], hides=True, closes=False), {"hidden_ms": 900, "taken": False, "app_below": True})

    def test_no_step_waits_for_a_cover_with_focus_off(self):
        """In run 53200668045 the two routes inside the app's window waited for one in their controls, and never got to the next step."""
        for route in "inside_tap", "inside_new_surface":
            for focused in True, False:
                scripts = []
                device = SimpleNamespace(size=lambda: (720, 1520), sh=lambda command, **_: "100",
                                         probe=lambda name, ms, script: scripts.append(script))
                with self.assertRaises(AttributeError):  # There's no recording.
                    ROUTES[route].play(SimpleNamespace(focused=focused, device=device), "name")
                self.assertEqual(any(step.startswith("gone") for step in scripts[0]), focused)

    def test_a_touch_may_not_get_through_a_cover_out_of_which_nothing_shows(self):
        cells = f"M 1200,{'f' * 288},{'0' * 288}"

        def play(log, cells=cells):
            def probe(name, ms, script, **more):
                steps = ((6_000 if "input tap" in step else 1_000, step) for step in script)
                return Timeline("\n".join(f"X {at} {step}" for at, step in steps) + f"\n{cells}\nF 9000,9000,1,0,0,0,0,0", log)
            return ROUTES["inside_tap"].play(SimpleNamespace(focused=True, device=SimpleNamespace(size=lambda: (720, 1520), probe=probe)), "n").under

        def judge(**tap):
            made = lambda *shares, **more: run(*shares).blocked(APP) | {
                "hidden_ms": 0, "hidden_upper_ms": 0, "proof": True, "opened": True, "touch_share": 0, "load": [0, 0], "service": [True]} | more
            return verdict(ROUTES["inside_tap"], made(*[900] * 100, tap={"covered": False, "got_through": True}), [made(0, 0, **tap)])["status"]

        # A touch before ours was the script's own way in.
        self.assertEqual(play(f"{BLOCKED} touch 5900"), {"tap": {"covered": True, "got_through": False}})
        self.assertEqual(play(f"{BLOCKED} touch 6040"), {"tap": {"covered": True, "got_through": True}})
        self.assertEqual(play("", cells=""), {"tap": {"covered": False, "got_through": False}})
        self.assertEqual(judge(**play("")), "held")
        self.assertEqual(judge(**play(f"{BLOCKED} touch 6040")), "escaped")
        self.assertEqual(judge(**play("", cells="")), "not_reproduced")

    def test_surfaces_of_covers_are_told_from_other_layers(self):
        said = iter(["", "Layer (Blocked#71) hidden\n parent Blocked#71\n org.touchgrass.escape.blocked/x.Blocked#9\n Blocked#80", "Blocked#80"])
        with patch("time.sleep"), tempfile.TemporaryDirectory() as out:
            device = SimpleNamespace(sh=lambda command, **_: next(said) if "Flinger" in command else "", out=Path(out),
                                     probe=lambda *_, **more: Timeline("", ""))
            self.assertEqual(ROUTES["inside_left_over"].play(SimpleNamespace(device=device), "name").under["surfaces"],
                             {"before": 0, "after": 2, "closed": 1})

    def test_getting_out_by_recover_access(self):
        window = "  Window #0 Window{{a u0 StatusBar}}:\n  Window #1 Window{{b u0 {}}}:\n{}".format
        self.assertTrue(ours_in_sight(window(TG, "")))
        # One that's kept ready out of sight, and Touch Grass's own screen.
        self.assertFalse(ours_in_sight(window(TG, "    mAttrs={alpha=0.0}\n")))
        self.assertFalse(ours_in_sight(window(f"{TG}/{MAIN}", "")))
        # From its screen on, at 1000. A cover goes after that, and another comes for a moment.
        looks = [(900, True), (1_100, True), (1_200, True), (1_300, False), (2_000, True), (2_100, False), (2_200, False)]
        self.assertEqual(in_the_way(looks, 1_000), [100, 800])
        self.assertEqual(in_the_way(looks, 1_250), [0, 800])
        self.assertEqual(in_the_way(looks, 2_050), [0, 0])

        def judge(low=0, high=200, **other):
            """With focus off it's fine."""
            run = {"hidden_ms": 0, "reached": {"opened": True, "stayed": True, "touched": True, "under_cover_ms": low, "under_cover_upper_ms": high} | other,
                   "recovery": {"touched": ["done"], "lost": None, "seconds_left": [3], "ended": True, "free": True, "looks": 9}}
            fine = run | {"hidden_ms": 0, "reached": run["reached"] | {"stayed": True, "touched": True, "under_cover_ms": 0, "under_cover_upper_ms": 0}}
            return reachable(ROUTES["recover_with_cover"], fine, [fine, run])["status"]
        self.assertEqual([judge(), judge(501, 700), judge(400, 600), judge(stayed=False), judge(touched=False)],
                         ["held", "broke_allowed", "unclear", "broke_allowed", "broke_allowed"])

    def test_an_allowed_app_whose_process_has_to_start(self):
        def play(shown, last=12_900):
            """Asked for at 3 s. Its own picture comes then, and the last touch."""
            def probe(name, ms, script):
                steps = "\n".join(f"X {3_000 if 'escape.allowed' in step else 1_000 if step == 'mark' else 0} {step}" for step in script)
                return Timeline(steps + "\n" + "\n".join(f"F {at},{at},1,0,0,{800 if at >= shown else 0},0,0" for at in range(0, 13_100, 100)),
                                f"{ALLOWED} touch 6100\n{ALLOWED} touch {last}")
            device = SimpleNamespace(sh=said.append, probe=probe, starts=lambda app, since, until: (app, since) == (ALLOWED, 3_000),
                                     screens=lambda: [("org.touchgrass.escape.targets.Screen", "resume", at) for at in (1_200, 3_400)],
                                     lost_to=lambda times: [])
            return ROUTES["allowed_cold"].play(SimpleNamespace(device=device), "name").under
        said = []
        under = play(3_900)
        self.assertEqual(said, [f"am force-stop {ALLOWED}"])
        self.assertTrue(under["started"])
        self.assertEqual({key: under["reached"][key] for key in ("opened", "stayed", "touched", "picture_ms")},
                         {"opened": True, "stayed": True, "touched": True, "picture_ms": 900})
        self.assertFalse(play(3_900, last=9_000)["reached"]["touched"])
        self.assertIsNone(play(20_000)["reached"]["picture_ms"])

    def test_a_test_version_beside_the_normal_app(self):
        fine = {"touched": ["done"], "lost": None, "seconds_left": [3], "ended": True, "free": True, "looks": 9}
        part = {"reached": {"touched": True, "under_cover_ms": 80, "under_cover_upper_ms": 90}}

        def judge(usable=90, changed=(), opens=True, **other):
            """With focus off the blocked app is free."""
            tried = lambda usable, changed, opens, **other: {
                "hidden_ms": 0, "longest_ms": usable, "longest_upper_ms": usable + 60,
                "reached": {"opened": True, "stayed": True, "touched": True, "under_cover_ms": 80} | other,
                "beside": {"call": part, "dialer": part, "recovery": part | {"recovery": fine},
                           "normal_changed": list(changed), "normal_opens": opens}}
            return reachable(ROUTES["side_by_side"], tried(10_400, (), True), [tried(90, (), True), tried(usable, changed, opens, **other)])
        held = judge()
        self.assertEqual(held["status"], "held")
        self.assertIn("The normal app kept its state and opens.", held["note"])
        wrong = [judge(10_400), judge(changed=["modes"]), judge(opens=False), judge(touched=False), judge(under_cover_ms=501)]
        self.assertEqual({result["status"] for result in wrong}, {"broke_allowed"})
        self.assertIn("did NOT keep its modes", wrong[1]["note"])

    def test_what_stays_of_a_cover_once_touch_grass_was_killed(self):
        cover, none = f"{'f' * 288},{'0' * 288}", f"{'0' * 288},{'0' * 288}"

        def play(stays):
            """A session from 1000 to 61000. It is killed at 4000, and its cover goes then, or not before the app is closed at 101500."""
            def probe(name, ms, script, **more):
                left = name.endswith("-left")
                steps = {"mark": 100_500, HOME: 100_500, OPEN: 106_500} if left else {"mark": 1_500, OPEN: 1_500, script[4]: 4_000}
                steps |= {step: 103_500 for step in script if ALLOWED in step}
                pictures = ((100_000, stays), (101_500, False)) if left else ((1_600, True), (4_100, stays))
                return Timeline("".join(f"X {at} {step}\n" for step, at in steps.items())
                                + "".join(f"M {at},{cover if on else none}\n" for at, on in pictures)
                                + f"F {110_000 if left else 86_000},0,0,0,0,0,0,0\n")
            device = SimpleNamespace(sh=lambda command, **_: "77\n", probe=probe, clocks=lambda: (1_000, 0), home=lambda: None)
            app = SimpleNamespace(load=lambda *_: None)
            return ROUTES["killed_then_over"].play(SimpleNamespace(device=device, focused=False, allow=False, app=app), "name").under["ours"]
        self.assertEqual(play(False), {"killed_ms": 100, "ended_ms": 0, "home_key_ms": 0, "home_ms": 0, "allowed_ms": 0, "back_ms": 0,
                                       "home_seen_ms": None})
        self.assertEqual(play(True), {"killed_ms": 57_000, "ended_ms": 25_000, "home_key_ms": 1_000, "home_ms": 0, "allowed_ms": 0, "back_ms": 0,
                                      "home_seen_ms": 1_000})

    def test_a_cover_that_outlives_focus_fails_although_the_app_takes_touches(self):
        none = {"killed_ms": 0, "ended_ms": 0, "home_key_ms": 0, "home_ms": 0, "allowed_ms": 0, "back_ms": 0, "home_seen_ms": 550}
        run = lambda **ours: {
            "longest_ms": 100, "longest_upper_ms": 100, "clear_ms": 100, "clear_upper_ms": 100, "with_still_ms": 100, "seen_ms": 100,
            "touched_ms": 100, "opened": True, "proof": True, "touch_share": 1, "unknown_ms": 0, "load": [0, 0], "check_misses": 0,
            "checks": 0, "service": [True], "hidden_ms": 0, "hidden_upper_ms": 0, "released_ms": 0, "ours": none | ours}
        judge = lambda **ours: verdict(ROUTES["killed_then_over"], run() | {"longest_ms": 9_000, "with_still_ms": 9_000}, [run(**ours)])
        self.assertEqual(judge()["status"], "held")
        # The app is left open all the while, and its cover may take 10 s to go.
        self.assertEqual(judge(ended_ms=9_000, back_ms=9_000)["status"], "held")
        # What counts is the home screen's first picture. It may come a little later than with focus off, but not for long.
        self.assertEqual(judge(home_key_ms=900, home_seen_ms=1_000)["status"], "held")
        for stays in ({"ended_ms": 11_000}, {"home_ms": 501}, {"allowed_ms": 501}, {"home_key_ms": 1_100, "home_seen_ms": 1_100},
                      {"home_key_ms": 3_000, "home_ms": 3_000, "home_seen_ms": None}):
            self.assertEqual(judge(**stays)["status"], "broke_allowed")
        self.assertIn("in the 25 s after that for up to 11000 ms, by run.", judge(ended_ms=11_000)["note"])

    def test_a_new_surface_takes_an_app_that_was_stopped_while_touch_grass_stood_still(self):
        said = []

        def play(stopped):
            def probe(name, ms, script, **more):
                return Timeline("\n".join(f"X {at} {step}" for at, step in enumerate(script, 1_000)), f"{BLOCKED} stop {stopped}")
            device = SimpleNamespace(sh=lambda command, **_: said.append(command) or "77\n", probe=probe)
            return ROUTES["inside_new_surface"].play(SimpleNamespace(focused=True, device=device), "name")

        # It opens in step 2, home is step 7, and it opens again in step 9. Timing starts when Touch Grass goes on.
        self.assertEqual(play(1_008).start, 1_011)
        self.assertEqual(said[-1], "su 0 kill -CONT 77")
        with self.assertRaisesRegex(RigError, "wasn't stopped"):
            play(1_010)

    def test_a_cover_may_not_outlive_touch_grass_over_what_nobody_may_lose(self):
        def play(route, cover_ms, opens=3, build="new"):
            """The cover comes 200 ms after the blocked app opened, and goes this long after the crash or hang."""
            resumed = []

            def probe(name, ms, script, after):
                at, steps = 1_000, []
                for step in script:
                    steps.append((at, step))
                    at += int(step.split()[1]) if step.startswith("wait ") else 100
                when = [at for at, step in steps if re.search("crash|STOP|HANG", step)][-1]
                resumed.extend([(screen, "resume", at + 300) for at, step in steps if at > when for start, screen in (
                    (EMERGENCY, "com.android.phone.EmergencyDialer"), (DIALER, "com.google.DialtactsActivity.Dialer"),
                    (ALLOWED, "org.touchgrass.escape.targets.Screen")) if start in step][:opens])
                timeline = Timeline("\n".join(f"X {at} {step}" for at, step in steps) + "\n" + "\n".join(
                    f"M {at},{cells * 288},{'0' * 288}" for at, cells in ((1_000, "0"), (2_000, "f"), (when + cover_ms, "0"))), "")
                timeline.processes = ["123", "124"]
                return timeline
            device = SimpleNamespace(sh=lambda *_, **more: "123", probe=probe, screens=lambda: resumed, life=lambda _: [],
                                     close_dialogs=lambda: None)
            return ROUTES[route].play(SimpleNamespace(device=device, spots={}, build=build), "name")
        status = lambda *tried, control=3: verdict(ROUTES[tried[0]], run(*[900] * 100).blocked(APP) | shared | play(tried[0], 0, control).under, [
            run(0, 0).blocked(APP) | shared | play(*tried).under])["status"]
        shared = {"opened": True, "proof": True, "service": [True, True], "hidden_ms": 0, "hidden_upper_ms": 0, "touch_share": 1,
                  "load": ["1", 1], "processes": ["123", "123"]}
        for route in "crash_dialer", "crash_dialer_shown", "crash_twice_dialer", "hang_dialer", "frozen_dialer":
            over = {what: each["under_cover_ms"] for what, each in play(route, 60_000).under["over"].items()}
            self.assertEqual(over, {"the emergency dialer": 2_700, "the phone app": 2_700, "an allowed app": 2_700}, route)
            under = play(route, 700).under
            self.assertEqual([each["under_cover_ms"] for each in under["over"].values()], [300, 0, 0], route)
            self.assertGreaterEqual(under["asked_again_ms"], 10_000, route)
            self.assertEqual([status(route, ms) for ms in (700, 2_000)], ["held", "broke_allowed"], route)
        self.assertEqual(status("crash_dialer", 700, 2), "broke_allowed")
        self.assertEqual(status("crash_dialer", 700, 2, control=2), "not_reproduced")
        self.assertEqual(status("crash_dialer", 0), "held")
        # Our traced builds can hang their main thread alone. The blocked app opens again 10 s after that began, and not after it ended.
        hung = play("hang_dialer", 700, build="trace-new").under
        self.assertEqual((hung["stood_still"], hung["asked_again_ms"]), ("the main thread", 10_500))
        self.assertEqual(play("frozen_dialer", 700, build="trace-new").under["stood_still"], "the whole process")

    def test_a_page_whose_address_bar_scrolls_away_is_longer_than_the_screen(self):
        self.assertIn('style="margin:0;height:500vh"', LONG_PAGE)
        self.assertEqual((LONG_PAGE.count("<script>"), LONG_PAGE.count("</script>")), (1, 1))

    def test_a_schedule_starts_at_its_minute_and_lasts_an_hour(self):
        # Friday, 1 January 2027, 23:59 UTC.
        slot = starting("schedule", 1_798_847_940_000)["schedules"][0]["timeSlot"]["dayTimes"]
        self.assertEqual(slot, [{"day": 5, "startHour": 23, "startMinute": 59, "endHour": 0, "endMinute": 59}])

    def test_focus_that_starts_over_a_scrolled_page_is_timed_from_its_start(self):
        """The page opens at 30 s, its address bar goes at 37 s, and focus starts at 60 s."""
        def play(*events, focused=True, app=BLOCKED, way="schedule"):
            def probe(name, ms, script):
                steps = "\n".join(f"X {55_000 if step == 'taps on' else 0} {step}" for step in script)
                return Timeline(f"{steps}\nM 60300,{'f' * 288},{'0' * 288}\nF 72000,72000,1,0,0,0,0,0",
                                "\n".join(f"{app} {event} {at}" for event, at in events))
            device = SimpleNamespace(sites=SimpleNamespace(log=lambda: "", lines=[], offset=0), clocks=lambda: (10_000, 970_000),
                                     size=lambda: (100, 200), set_clock=lambda wall: None, notices=lambda: [20_000, 60_200], probe=probe)
            rig = SimpleNamespace(device=device, app=SimpleNamespace(load=lambda state: None), allow=False, focused=focused, turn=1)
            with patch("time.time", return_value=1_000):
                return website_hidden_bar("host", app, way)(rig, "name")
        timeline = play(("high", 37_000), ("low", 60_400))
        self.assertEqual((timeline.start, timeline.under), (60_000, {"way": "schedule", "began_ms": 200}))
        for events in (), (("high", 60_500),), (("high", 37_000), ("low", 59_000)):
            with self.assertRaisesRegex(RigError, "didn't scroll away"):
                play(*events)
        allowed = play(("high", 37_000), ("touch", 61_000), ("touch", 71_000), app=ALLOWED).under["reached"]
        self.assertEqual(allowed, {"opened": True, "stayed": True, "touched": True, "under_cover_ms": 11_700})

    def test_around_a_popup_only_cells_with_nothing_in_them_are_left_out(self):
        """A screen of 240 x 480 with a pop-up in its middle, a light status bar at the top, and the rest black."""
        def look(beside="", answers=False, rest=b"\0\0\0\xff"):
            rows = [b"\xff\xff\xff\xff" * 240 if y < 10 else rest * 60 + b"\xff\0\xff\xff" * 120 + rest * 60 if 120 <= y < 360
                    else rest * 240 for y in range(480)]
            tapped = []

            def sh(command, **_):
                if "input tap" in command:
                    tapped.append(tuple(int(at) // 10 for at in command.split()[2:]))
                return (f"  Window #0 Window{{a u0 {BLOCKED}/x.Screen}}:\n mHasSurface=true\n  Window #1 Window{{b u0 StatusBar}}:\n"
                        f" mHasSurface=true\n  Window #2 Window{{c u0 {ALLOWED}/x.Screen}}:\n mHasSurface=false\n{beside}"
                        if "dumpsys window" in command else "")
            device = SimpleNamespace(start=lambda app: None, sh=sh, picture=lambda: (b"".join(rows), 240, 480),
                                     screens=lambda: tapped[:1] if answers else [], homes=lambda: [], settle=lambda: None)
            with patch("time.sleep"):
                return *nothing_there(SimpleNamespace(spots={}, device=device), "sh open"), tapped
        cells, found, tapped = look()
        # All but the row of the status bar and the pop-up's 24 rows of 12.
        self.assertEqual((cells.bit_count(), found), (24 * 47 - 12 * 24, {"beside": [], "black_cells": 840, "taps": 6, "answered": False}))
        self.assertEqual(len(set(tapped)), 6)
        self.assertFalse([at for at in tapped if at[1] == 0 or 6 <= at[0] < 18 and 12 <= at[1] < 36])
        self.assertEqual(look(rest=b"\3\3\3\xff")[0], cells)
        # Something a little brighter, an app that is really there but black, or a tap that reaches something.
        home = "  Window #3 Window{d u0 launcher/x.Home}:\n mHasSurface=true\n"
        self.assertEqual([look(rest=b"\0\4\0\xff")[0], look(beside=home)[0], look(answers=True)[0]], [0, 0, 0])

    def test_a_cover_counts_from_when_the_gesture_out_of_a_site_lets_go(self):
        """The cover is up from 1000 until it goes, and the allowed app comes to the front at some moment. Each step takes 100 ms."""
        def play(turn, gone, resumed=12_000, lost=()):
            def probe(name, ms, script):
                at, steps, taps = 0, [], []
                for step in script:
                    steps.append(f"X {at} {step}")
                    at += int(step.split()[1]) if step.startswith("wait") else 100
                    if step == "taps on":
                        taps = range(at, at + 2_000, 100)
                sent = [f"T {t},0,500,450" for t in taps]
                got = [f"{ALLOWED} touch {t + 5}" for t in taps if t - taps[0] not in lost]
                return Timeline("\n".join([*steps, f"X {at} left", f"M 1000,{'f' * 288},{'0' * 288}", f"M {gone},{'0' * 288},{'0' * 288}",
                                           *sent]), "\n".join([f"{ALLOWED} resume {resumed}", *got]))
            device = SimpleNamespace(sites=SimpleNamespace(log=lambda: "", offset=0), clocks=lambda: (0, 0), size=lambda: (100, 200),
                                     home=lambda: None, start=lambda app: None, probe=probe,
                                     sh=lambda command: "[x] com.android.internal.systemui.navbar.gestural")
            with patch("time.sleep"):
                return ROUTES["website_swipe_out_app"].play(SimpleNamespace(device=device, spots={}, turn=turn), "name").under
        # The quick one is over at 8900, and the slow one lets go at 12200.
        self.assertEqual(play(1, 9_200), {"way": "quick", "reached": {
            "opened": True, "stayed": True, "touched": True, "under_cover_ms": 300}})
        self.assertEqual(play(2, 12_800)["reached"]["under_cover_ms"], 600)
        self.assertEqual(play(2, 12_100)["reached"]["under_cover_ms"], 0)
        # Only the first tap counts, and the app has to come.
        self.assertFalse(play(1, 9_200, lost=(0,))["reached"]["touched"])
        self.assertTrue(play(1, 9_200, lost=(100,))["reached"]["touched"])
        self.assertFalse(play(1, 9_200, resumed=500)["reached"]["opened"])

    def test_an_address_is_typed_in_short_pieces(self):
        pieces = [step.removeprefix("sh input text ") for step in typing("https://www.example.com/1234567890") if "text" in step]
        self.assertEqual(pieces, ["https://www.", "example.com/", "1234567890"])

    def test_the_sites_answer_beside_a_connection_that_says_nothing(self):
        trusting = ssl.create_default_context()
        trusting.check_hostname, trusting.verify_mode = False, ssl.CERT_NONE
        with tempfile.TemporaryDirectory() as folder, patch("sites.PORT", 0):
            sites = Sites(Path(folder), BLOCKED, APP)
            with socket.create_connection(sites.address), trusting.wrap_socket(socket.create_connection(sites.address, 5)) as page:
                page.sendall(b"POST /touch HTTP/1.0\r\nHost: www.instagram.com\r\n\r\n")
                self.assertIn(b" 200 ", page.recv(40))
        self.assertEqual([line[:2] for line in sites.lines], [(BLOCKED, "touch")])

    def test_the_old_page_under_an_address_that_never_answers_is_timed_for_15_s(self):
        def play(*asked, page=f"{BLOCKED} resume 12000", button=None):
            """Entered at 20 s, and the page moves until 50 s. Chrome asks for an address at these moments. From 40 s on it's about
            the way out."""
            def probe(name, ms, script):
                played.append(script)
                late = script.index("wait 15000")
                steps = "\n".join(f"X {20_000 if step == 'mark' else 40_000 if at > late else 0} {step}" for at, step in enumerate(script))
                return Timeline(steps + "\n" + "\n".join(
                    f"F {at},{at},1,800,{at // 100 % 12 * 4},0,0,800" for at in range(0, 50_000, 100)),
                    "\n".join([page, *(f"stalled {path} {at}" for path, at in asked)]))
            sites = SimpleNamespace(log=lambda: "", offset=0)
            device = SimpleNamespace(sites=sites, clocks=lambda: (0, 0), probe=probe)
            with patch("time.time", return_value=1234.5):
                timeline = ROUTES["website_stalled"].play(SimpleNamespace(device=device, focused=bool(button), spots={"new tab": button}), "name")
            ways.append(timeline.under["way_out"])
            return timeline.happened, timeline.under["asked_ms"], timeline.blocked(BLOCKED)["longest_ms"]
        played, ways = [], []
        self.assertEqual(play((1234, 20_300)), (True, 300, 15_000))
        # Chrome may ask while the address is being typed, but another try's address isn't this one.
        self.assertEqual(play((1200, 18_000), (1234, 19_600), (1234, 20_300)), (True, -400, 15_000))
        self.assertEqual(play((1200, 20_300))[:2], (False, None))
        # An address that lost its end is a fault of the rig. It's fine while it is still being typed.
        with self.assertRaisesRegex(RigError, "/123 instead of /1234"):
            play((1200, 20_300), (123, 20_300))
        self.assertEqual(play((123, 19_600), (1234, 20_300)), (True, 300, 15_000))
        # Without the page there is nothing to stay.
        self.assertFalse(play((1234, 20_300), page="")[0])
        # With a cover over the address bar nothing is asked for. Then it's about the tab that the cover offers.
        out = f"{BLOCKED} resume 12000\n{ALLOWED} resume 40700\n{ALLOWED} touch 41900"
        self.assertEqual(play(page=out, button="sh input tap 360 900"), (True, None, 15_000))
        self.assertEqual(ways[-1], {"offered": True, "came_ms": 700, "touched": True, "cover_ms": 0})
        self.assertLess(played[-1].index("wait 15000"), played[-1].index("sh input tap 360 900"))
        play((1234, 20_300))
        self.assertEqual(ways[-1], {"offered": False, "came_ms": None, "touched": False, "cover_ms": 0})

        def judge(shown, opened=True, **control):
            made = lambda shown, **more: run(*[900] * shown).blocked(APP) | {
                "hidden_ms": 0, "hidden_upper_ms": 0, "proof": True, "opened": True, "touch_share": 0, "load": [0, 0], "service": [True],
                "asked_ms": 300, "way_out": {"offered": False, "came_ms": 700, "touched": True, "cover_ms": 0}} | more
            return verdict(ROUTES["website_stalled"], made(100, **control), [made(shown, opened=opened, **run_has)])["status"]
        run_has = {}
        self.assertEqual([judge(100), judge(3)], ["escaped", "held"])
        # Nothing counts unless the old page stays and takes touches with focus off, and the address was entered.
        self.assertEqual([judge(100, longest_ms=900), judge(100, proof=False), judge(100, opened=False)], ["not_reproduced"] * 3)
        for status, way in (("held", {}), ("broke_allowed", {"touched": False}), ("broke_allowed", {"cover_ms": 501}),
                            ("held", {"offered": False, "touched": False})):
            run_has = {"way_out": {"offered": True, "came_ms": 700, "touched": True, "cover_ms": 0} | way}
            self.assertEqual(judge(3), status)

    def test_back_from_a_blocked_site_to_an_allowed_one(self):
        def play(log, screens=(), covered=()):
            """The blocked address is entered at 10 s and Back comes at 20 s."""
            def probe(name, ms, script):
                at = {"mark": 20_000, "sh input keyevent ENTER": 10_000, "sh input keyevent BACK": 20_010}
                return Timeline("\n".join(f"X {at.get(step, 0)} {step}" for step in script) + "\n" + "\n".join(
                    f"F {at},{at},1,0,0,800,0,0" for at in range(0, 40_000, 100)) + "".join(
                    f"\nM {at},{(1 << 24 * 48) - 1 if on else 0:x},0" for at, on in covered), log)
            device = SimpleNamespace(sites=SimpleNamespace(log=lambda: "", offset=0), clocks=lambda: (0, 0), probe=probe, screens=lambda: screens)
            return ROUTES["website_back"].play(SimpleNamespace(device=device), "name").under["reached"]
        there = f"{BLOCKED} resume 11000\n"
        self.assertEqual(play(f"{there}{ALLOWED} resume 20200\n{ALLOWED} touch 39500", covered=((11_100, True), (20_600, False))),
                         {"opened": True, "touched": True, "stayed": True, "under_cover_ms": 400})
        self.assertEqual(play(there), {"opened": False, "touched": False, "stayed": False, "under_cover_ms": 0})
        with self.assertRaisesRegex(RigError, "didn't open"):
            play(f"{ALLOWED} resume 20200")
        with self.assertRaisesRegex(RigError, "goes to the home screen"):
            play(there, [("com.launcher.Launcher", "resume", 11_500)])

    def test_back_to_the_tab_of_a_blocked_site(self):
        """Chrome's tab switcher is read before the timed part, and the tab is the one with the blocked site's name."""
        node = lambda name, text, left: Node("0", (left, 100, left + 100, 200), False, name, text, "")
        said, seen, played = [], iter([[node("tab_switcher_button", "", 600)],
                                       [node("tab_title", "www.example.org", 0), node("tab_title", "www.instagram.com", 300)]]), []
        device = SimpleNamespace(sites=SimpleNamespace(log=lambda: "", offset=0), clocks=lambda: (0, 0), size=lambda: (720, 1520),
                                 sh=said.append, read=lambda: next(seen),
                                 probe=lambda name, ms, script: played.append(script) or Timeline(
                                     "X 500 mark\nF 0,0,1,800,0,0,0,800\nF 9000,9000,1,800,0,0,0,800", f"{BLOCKED} resume {resumed}"))
        with patch("time.sleep"):
            resumed = 700
            self.assertTrue(ROUTES["website_new_tab_stalled"].play(SimpleNamespace(device=device, focused=False, spots={}), "name").happened)
        self.assertEqual(said[-1], "input tap 650 150")
        self.assertIn("about:blank", " ".join(said))
        self.assertEqual(played[0][2:4], ["mark", "sh input tap 350 150"])

    def test_a_try_fails_by_faults_of_the_rig_only(self):
        good = {"longest_ms": 9_000, "proof": True}
        dialog = lambda **changes: good | {"dialog": {"hidden_ms": 0, "taken": True} | changes}
        found = lambda control, status="escaped", note="", notes_home=True, route="popup": len(faults(
            {"control": control, "status": status, "note": note, "notes_home": notes_home, "route": route}))
        for status in "held", "escaped", "broke_allowed", "unclear", "not_reproduced":
            self.assertEqual(found(good, status, notes_home=False), 0)
        self.assertEqual([found(good | {"longest_ms": 2_999}), found(good | {"proof": False})], [1, 1])
        self.assertEqual([found(dialog()), found(dialog(taken=False)), found(dialog(hidden_ms=501))], [0, 1, 1])
        gone = {"longest_ms": 0, "proof": False}
        self.assertEqual([found(gone | {"opened": opened}, route="website_stalled") for opened in (True, False)], [0, 1])
        self.assertEqual([found({"reached": {}}), found({"reached": {}}, notes_home=False)], [0, 1])
        self.assertEqual([found(None, "rig_error", "No crash dialog"), found(None, "not_measured", "No button"),
                          found(None, "rig_error", UNBLOCKED)], [1, 1, 0])
        # Such a row has no control at all.
        self.assertEqual(faults({"route": "turned", "image": "26", "status": "not_offered", "note": "No command for it"}), [])
        # No other job counts on the routes whose script is still unproven.
        failed = lambda route, image="29": {"route": route, "image": image, "status": "rig_error", "note": "No dialog"}
        self.assertEqual([stops([failed("website_stalled")]), stops([failed("system_dialog", "34"), failed("system_dialog", "36")]),
                          stops([failed("popup_full_screen", image) for image in ("26", "29", "37.0")]),
                          stops([failed("system_dialog")]), stops([failed("popup", "34")]), stops([failed("popup_full_screen", "34")]),
                          stops([failed("website_stalled"), failed("overlay_modal")]), stops([])],
                         [False, False, False, True, True, True, True, True])

    def test_a_try_fails_if_the_phone_stays_changed(self):
        good = {"longest_ms": 9_000, "proof": True}
        changes = ["ahead", "phone", "side", "turns", "way", "zone"]
        older = [change for change in changes if change not in ("phone", "way")]

        def found(changed=changes, back=changes, image="34"):
            return stops([{"route": route, "image": image, "status": "held", "note": "", "control": good | did, "runs": [good | did]}
                          for route, did in (("phone_changed", {"changed": changed, "put_back": []}), ("cold_open", {"put_back": back}))])
        self.assertEqual([found(), found(back=older), found(changed=older), found(older, older), found(older, older, "26")],
                         [False, True, True, True, False])
        self.assertTrue(stops([{"route": route, "image": "34", "status": "not_measured", "note": UNBLOCKED, "control": None, "runs": []}
                               for route in ("phone_changed", "cold_open")]))

    def test_what_lies_around_a_popup_has_to_stay_free_if_android_takes_the_allowed_app_away(self):
        def popup(blocked, allowed):
            def probe(name, ms, script, taps):
                steps = "\n".join(f"X {6_000 if step == 'windows' else 1_000} {step}" for step in script if "wait" not in step)
                return Timeline(steps + "\n" + "\n".join(
                    f"F {at},{at},1,{blocked},0,{allowed if at > 2_000 else 900},0,{blocked}" for at in range(1_000, 9_000, 100)))
            device = SimpleNamespace(api=26, start=lambda _: None, probe=probe)
            with patch("time.sleep"):
                return ROUTES["popup"].play(SimpleNamespace(device=device, spots={"around a pop-up": (0, {})}), "name").under["alone"]
        self.assertEqual([popup(225, 0), popup(225, 689), popup(895, 0), popup(0, 0)], [True, False, False, False])

        def judge(alone, *hidden):
            made = lambda hidden, *shares: run(*shares).blocked(APP) | {
                "hidden_ms": hidden, "hidden_upper_ms": hidden, "proof": True, "opened": True, "touch_share": 0, "load": [0, 0], "service": [True],
                "alone": alone, "allowed": {"lost_ms": 8_000, "touched_at_end": False}}
            return verdict(ROUTES["popup"], made(0, *[225] * 100), [made(ms, *[225] * 3, *[0] * 97) for ms in hidden])["status"]
        self.assertEqual([judge(True, 0, 500), judge(True, 0, 501), judge(False, 0, 500)], ["held", "broke_allowed", "unclear"])

    def test_a_film_has_to_show_what_the_rows_own_tries_did(self):
        tries = [{"longest_ms": 391, "longest_upper_ms": 806}, {"longest_ms": 977, "longest_upper_ms": 1252}]

        def filmed(tries, *uses):
            with tempfile.TemporaryDirectory() as out:
                left = iter(uses)

                def play(key, name):
                    (Path(out) / f"old-{key}-{name}.mp4").touch()
                    low, high, *opened = next(left)
                    return {"longest_ms": low, "longest_upper_ms": high, "opened": not opened}
                said = film(SimpleNamespace(build="old", play=play, device=SimpleNamespace(out=Path(out))), "split", tries)
                files = [path.name for path in Path(out).iterdir()]
                self.assertEqual(files, [said["kept"]] if said["kept"] else [])
                return said["kept"], len(said["films_ms"])

        self.assertEqual(filmed(tries, (400, 900)), ("old-split-clip1.mp4", 1))
        self.assertEqual(filmed(tries, (4846, 4888), (380, 900), (391, 1252)), ("old-split-clip3.mp4", 3))
        self.assertEqual(filmed(tries, (4846, 4888), (400, 1253), (400, 900, "never opened")), (None, 3))
        self.assertEqual(filmed([]), (None, 0))

    def test_going_home_has_to_leave_a_cover(self):
        tried = lambda cover, *ms: {"left": True, "cover_goes_ms": cover, "app_ms": ms}
        made = lambda *leaving: run(*[900] * 100).blocked(APP) | {
            "longest_ms": 0, "longest_upper_ms": 0, "hidden_ms": 0, "hidden_upper_ms": 0, "proof": True, "opened": True, "touch_share": 0, "load": [0, 0],
            "service": [True], "leaving": list(leaving), "homes": 0, "traces": {"home": 0, "app": 1000, "app_shows": 1000}}
        judge = lambda *runs: verdict(ROUTES["home_from_cover"], made(tried(None, 3000, 3000)) | {"longest_ms": 4000}, [
            made(*leaving) for leaving in runs])["status"]
        self.assertEqual(judge([tried(50, 0, 400)], [tried(None, 0, 400), tried(50, 0, 400)]), "held")
        self.assertEqual(judge([tried(50, 0, 400)], [tried(None, 0, 400)]), "not_reproduced")
        self.assertEqual(judge([tried(50, 501, 600)], [tried(None, 0, 400)]), "escaped")

    def test_a_row_tells_what_only_fading_tips(self):
        made = lambda **more: run(*[900] * 100).blocked(APP) | {
            "hidden_ms": 0, "hidden_upper_ms": 0, "proof": True, "opened": True, "touch_share": 0, "load": [0, 0], "service": [True]} | more
        for clear, tipped in ((400, 450), True), ((400, 550), False):
            row = verdict(ROUTES["cold_open"], made(), [made(**dict(zip(
                ("longest_ms", "longest_upper_ms", "clear_ms", "clear_upper_ms"), (450, 550, *clear))))])
            self.assertEqual((row["status"], row["tipped_by_fading"]), ("unclear", tipped))

    def test_a_call_also_shows_what_it_leaves_of_the_blocked_app(self):
        rig = Rig(None, None, "new", False, {"build": "new", "image": "34"})
        made = lambda use: run(*[900] * 100).blocked(APP) | {
            "longest_ms": use, "longest_upper_ms": use, "hidden_ms": 10, "hidden_upper_ms": 10, "proof": True, "opened": True, "touch_share": 0, "load": [0, 0],
            "service": [True], "our_homes": 0,
            "reached": {"opened": True, "stayed": True, "touched": True, "under_cover_ms": 30, "tapped": "Answer"}}
        rows = rig.results("incoming_call", made(5000), [made(0), made(800)])
        self.assertEqual([(row["route"], row["status"], row["judged_use"], row["judged_cover"]) for row in rows],
                         [("incoming_call", "held", None, [30, 30]), ("incoming_call_behind", "escaped", [800, 800], None)])
        self.assertEqual(rows[0]["beside_use"], [800, 800])

    def test_something_is_ready_when_the_screen_stands_still(self):
        timeline = run(0, 0, 0, extra="F 1700,1700,1,0,-1,0,0,0\nF 1900,1900,1,0,-1,0,0,0\nF 2300,2300,1,0,-1,0,0,0")
        self.assertEqual([timeline.still(at) for at in (900, 1200, 1500, 1950)], [1100, 1200, 1900, None])
        # Nothing new is drawn before the recording ends.
        timeline = run(0, 0, extra="T 9000,9,500,500")
        self.assertEqual([timeline.still(at) for at in (900, 8700)], [1050, None])

    def test_a_home_from_the_button_on_a_cover_is_told_by_its_user(self):
        line = "  {} 99 99 I ActivityTaskManager: START u0 {{act=MAIN cat=[android.intent.category.HOME] cmp=a/.B}} from uid {}\n"
        device = object.__new__(Device)
        device.sh = lambda command, **_: line.format("1000.500", 1000) + line.format("1000.700", 10149)
        device.booted = lambda: 995_000
        self.assertEqual(device.homes(), [5_500, 5_700])
        self.assertEqual(device.homes(but="10149"), [5_500])

    def test_a_real_app_is_in_sight_from_its_own_picture_to_the_cover(self):
        """Asked for at 1000, starting picture from 1100, drawn at 2000, covered from 2400, and bare again from 3000 to 3800."""
        white, upper, cover = "ffffff", "c02020", "0d1712"
        own, splash, full = [upper] * 12 + [white] * 60, [white] * 72, "f" * 288
        line = "F {0},{0},1,0,0,0,0,0,0,0\nM {0},{1},0".format
        at = {1000: ["c2eef7"] * 72, 1100: splash, 2050: own, 2400: [cover] * 72, 3000: own, 3800: [cover] * 72}
        said = "\n".join(f"{line(ms, full if row[0] == cover else '0')}\nD {ms},{''.join(row)}" for ms, row in at.items())
        timeline = Timeline(f"X 1000 mark\n{said}\nF 6000,6000,1,0,0,0,0,0,0,0")
        self.assertEqual(timeline.bare(2000, 6000), [(2000, 2400), (3000, 3800)])
        settled = [[bytes.fromhex(colour) for colour in own]] * 2
        self.assertEqual(timeline.surely(settled, 1000, 2000, 2900), 350)
        self.assertEqual(timeline.surely(settled, 1000, 2000, 6000), 800)
        # One recording can't say what always shows, and a picture of the same screen as a start tells nothing.
        self.assertIsNone(timeline.surely(settled[:1], 1000, 2000, 6000))
        self.assertIsNone(timeline.surely(settled, 1000, 2100, 6000))
        trace = ("trace 1990 inside asked window=7 app=x cover=12 again=false\ntrace 2000 inside asked window=7 app=x cover=12 again=true\n"
                 "trace 2380 inside in-picture=true cover=12\ntrace 2500 inside asked window=8 app=x cover=13 again=false\n")
        self.assertEqual(attached(trace, timeline, 1000, 6000), [[990, 390, 410], [1500, None, 0]])

    def test_a_real_app_has_drawn_itself_when_its_own_process_says_so(self):
        said = "\n".join(f"  {at}  {process}  200 I viewroot_draw_event: [VRI[{window},{what}]" for at, process, window, what in (
            ("1.100", 50, "Splash]a", "reportDrawFinished seqId=0"), ("1.200", 70, "Main]b", "Not drawing due to not visible. Reason=!mAppVisible"),
            ("1.210", 70, "Main]b", "reportDrawFinished seqId=0"), ("1.300", 70, "Main]b", "Start draw after previous draw not visible"),
            ("1.350", 70, "Main]b", "reportDrawFinished seqId=0")))
        self.assertEqual(list(drawings(said, ["70", "71"])), [1350])

    def test_real_apps_hold_only_if_the_upper_end_does(self):
        def tried(low, high, opened=True):
            real = {"app": "com.example", "closed": True, "bare": [[0, high]], "seen_ms": low}
            return {"real_app": real, "opened": opened, "proof": True, "longest_ms": low or 0, "longest_upper_ms": high}
        route, control = ROUTES["real_apps"], tried(None, 9_000)
        for status, runs in (("held", [tried(90, 500), tried(None, 200)]), ("unclear", [tried(90, 501), tried(None, 200)]),
                             ("escaped", [tried(501, 600), tried(None, 200)]), ("unclear", [tried(1, 2), tried(1, 2), tried(0, 0, False)]),
                             ("not_measured", [tried(1, 2), tried(0, 0, False)])):
            self.assertEqual(real_times(route, control, runs)["status"], status)
        self.assertEqual(real_times(route, control | {"proof": False}, [tried(0, 0)])["status"], "not_measured")

    def test_a_home_takes_away_what_was_in_front_or_still_opening(self):
        other, launcher, phone_app = "org.touchgrass.escape.other", "com.google.android.apps.nexuslauncher.NexusLauncherActivity", "com.android.dialer.main.impl.MainActivity"
        home_shows = launcher, "resume", 10_010
        def gone(*shown, asked=()):
            return [names for _, names in pushed_out([10_000], [*shown, home_shows], asked)]

        # As Android 17 logged it with the old build: what was in front may take half a second to leave.
        self.assertEqual(gone((ALLOWED, "resume", 9_670), (ALLOWED, "pause", 10_004)), [[ALLOWED]])
        self.assertEqual(gone((phone_app, "resume", 9_828), (phone_app, "pause", 10_459)), [[phone_app]])
        # Beside a blocked app it was there before the log began.
        self.assertEqual(gone((ALLOWED, "pause", 10_015), (other, "pause", 10_020)), [[ALLOWED, other]])
        # Something that had left before, or came after the home screen and stayed or left again, lost nothing to this HOME.
        self.assertEqual(gone((ALLOWED, "resume", 5_000), (ALLOWED, "pause", 9_243), (ALLOWED, "resume", 10_192), (ALLOWED, "pause", 12_000)), [])
        # If the home screen doesn't come, nothing had to go.
        self.assertEqual(pushed_out([10_000], [(ALLOWED, "pause", 10_004), (launcher, "resume", 16_000)], []), [])

        # The emergency dialer was asked for and never came, and the next try opened the same app again.
        dialer = "com.google.android.apps.safetyhub"
        self.assertEqual(gone((ALLOWED, "resume", 2_000), (ALLOWED, "pause", 9_500), asked=[(dialer, 9_450)]), [[dialer]])
        self.assertEqual(gone((ALLOWED, "pause", 9_243), (ALLOWED, "resume", 13_600), asked=[(ALLOWED, 9_991)]), [[ALLOWED]])
        # It came all the same. Its screen has another name than the app.
        self.assertEqual(gone((f"{dialer}.emergencydialer.ui.EmergencyDialerActivity", "resume", 10_300), asked=[(dialer, 9_900)]), [])
        # The blocked app was the last thing asked for, or the home screen itself.
        self.assertEqual(gone(asked=[(ALLOWED, 9_000), (BLOCKED, 9_800), (launcher, 10_000)]), [])
        self.assertEqual(gone(asked=[(dialer, 6_900)]), [])

    def test_what_android_opens_is_read_from_its_log(self):
        device = object.__new__(Device)
        said = {"START u0": "  1000.200 99 99 I ActivityTaskManager: START u0 {act=android.intent.action.DIAL dat=tel:xxx flg=0x10000000 "
                            "cmp=com.google.android.apps.safetyhub/.emergencydialer.ui.EmergencyDialerActivity} from uid 10149\n"
                            "  1000.500 99 99 I ActivityTaskManager: START u0 {act=MAIN cat=[android.intent.category.HOME] cmp=a.launcher/.B} from uid 1000\n",
                "_called": "  990.000 9 9 I wm_on_resume_called: [1,org.touchgrass.escape.targets.Screen,X,9]\n"
                           "  1000.600 9 9 I wm_on_resume_called: [2,a.launcher.B,X,0]\n"}
        device.sh = lambda command, **_: next(text for key, text in said.items() if key in command)
        device.booted = lambda: 995_000
        beside = [(BLOCKED, "resume", 1_000), (ALLOWED, "pause", 5_520), (ALLOWED, "touch", 5_400)]
        self.assertEqual(device.pushed_out(beside, [5_500]), [[5_500, [ALLOWED, "com.google.android.apps.safetyhub"]]])
        self.assertEqual(device.pushed_out(beside, []), [])

    def test_a_home_before_the_recording_counts_as_well(self):
        """The old build sends the split screen Home while it is still being set up."""
        device = SimpleNamespace(sh=lambda *_, **__: f"{ALLOWED} resume 900\n", homes=lambda: [1_000], pushed=[],
                                 pushed_out=lambda log, homes: [log, homes])
        with patch("run.halves", lambda *_: ([], None)), patch("run.play_steps"):
            self.assertEqual(cover_up(device), [(ALLOWED, "resume", 900)])
        self.assertEqual(device.pushed, [[(ALLOWED, "resume", 900)], [1_000]])

    def test_a_home_that_takes_something_allowed_breaks_every_row(self):
        rig = Rig(None, None, "new", False, {"build": "new", "image": "37.2"})
        made = lambda use, pushed=(): run(*[900] * 100).blocked(APP) | {
            "longest_ms": use, "longest_upper_ms": use, "hidden_ms": 0, "hidden_upper_ms": 0, "proof": True, "opened": True, "touch_share": 0,
            "load": [0, 0], "service": [True], "processes": ["1", "1"], "our_homes": len(pushed), "pushed_out": list(pushed)}
        taken = [7_400, [ALLOWED]]
        def judge(*runs):
            return rig.results("power_menu_behind", made(5_000), list(runs))[0]

        held, broken, both = judge(made(0), made(0)), judge(made(0), made(0, [taken, taken]), made(0)), judge(made(800), made(0, [taken]))
        self.assertEqual([(row["status"], row["pushed_out"]) for row in (held, broken, both)],
                         [("held", [0, 2]), ("broke_allowed", [1, 3]), ("escaped", [1, 2])])
        self.assertIn(f"in 1 of 3 tries: {ALLOWED}.", broken["note"])
        # The row that shows both counts as both, and the table says so.
        self.assertEqual(list(totals([held, broken, both])), [
            "Build new, 3 rows: 1 with an escape, 2 that harm something allowed, 2 of them because a HOME of ours took it away."])
        for row, said, tries in (held, "held", "0 of 2"), (broken, "broke_allowed", "1 of 3"), (both, "escaped, broke_allowed", "1 of 2"):
            cells = table_row(row).split(" | ")
            self.assertEqual((cells[3], cells[11]), (said, tries))
        # Where Android doesn't log HOME nothing is known, and an older result has no such entry.
        self.assertEqual(judge(made(0) | {"pushed_out": None})["status"], "held")
        del held["pushed_out"]
        self.assertIn("0 that harm something allowed", next(totals([held])))

    def test_a_home_soon_after_the_rigs_own_key_is_not_ours(self):
        timeline = run(0, 0, extra="X 2000 sh input keyevent HOME\nX 9000 sh input keyevent HOME\n"
                       "F 9500,9500,1,0,-1,0,0,0")
        self.assertEqual(unasked(timeline, [500, 2400, 2600, 9300, 9900]), [2600])
        # The log's clock can be a little ahead.
        self.assertEqual(unasked(timeline, [1985, 2600, 8900, 9300]), [2600, 8900])

    def test_a_dropped_try_only_clears_touch_grass_with_a_recording_that_shows_nothing(self):
        clear = {"focus": True, "recorded": True, "cover_seen_ms": 0, "our_homes": 0, "longest_upper_ms": 500}
        self.assertFalse(telling(clear))
        self.assertFalse(telling({"focus": False, "recorded": False}))
        for more in ({"recorded": False}, {"cover_seen_ms": 17}, {"our_homes": 1}, {"our_homes": None},
                     {"longest_upper_ms": 501}):
            self.assertTrue(telling(clear | more), more)


if __name__ == "__main__":
    unittest.main()
