"""Host tests for the random switches: python3 -B escape/test_switches.py"""

from collections import Counter
import contextlib
import io
import json
from pathlib import Path
import random
import tempfile
import unittest

from run import OTHER
from switches import (BLOCKED, GOOD, TARGETS, add, clearly_more, fronts, judge, judge_split, judge_videos, nothing, plan, script,
                      timed, total, verdict)
from timeline import Timeline

BY_NAME = {name: app for app, name in TARGETS.items()}


def went(*path):
    """What came to the front when. Each leaves it as the next one comes."""
    log = []
    for (name, at), (_, later) in zip(path, [*path[1:], (None, None)]):
        log += [(BY_NAME[name], "resume", at), *([(BY_NAME[name], "pause", later)] if later else [])] if name in BY_NAME else []
    screens = [entry for (name, at), (_, later) in zip(path, [*path[1:], (None, None)]) if name not in BY_NAME
               for entry in [(name, "resume", at), *([(name, "pause", later)] if later else [])]]
    return fronts(log, screens)


def kinds(faults):
    return [(fault["thing"], fault["kind"], fault["cause"]) for fault in faults]


class PlanTest(unittest.TestCase):
    def test_a_block_follows_from_its_seed(self):
        self.assertEqual(plan(random.Random("1 2 3")), plan(random.Random("1 2 3")))
        self.assertNotEqual(plan(random.Random("1 2 3")), plan(random.Random("1 2 4")))

    def test_every_block_has_what_was_asked_for(self):
        plans = [plan(random.Random(seed)) for seed in range(200)]
        things = Counter(thing for switches in plans for thing, _ in switches)
        self.assertEqual(set(things), {"allowed", "other", "phone", "emergency", "digit", "settings", "video", "close", "blocked",
                                       "home", "recents", "shade", "turn"})
        self.assertEqual(things["video"], things["close"])
        stays = [stay for switches in plans for thing, stay in switches if thing not in ("recents", "close")]
        self.assertTrue(50 <= min(stays) < 60 and 2_900 < max(stays) <= 3_000)
        for switches in plans:
            window = False
            for thing, _ in switches:
                self.assertFalse(window and thing in ("other", "video"))
                window = thing == "video" or window and thing != "close"

    def test_only_the_five_is_ever_touched_and_only_upright(self):
        steps, _ = script([("turn", 100), ("digit", 60), ("digit", 70)], (360, 900))
        self.assertEqual(steps, [
            "sh settings put system user_rotation 1", "wait 100", "sh settings put system user_rotation 0",
            "sh am start --activity-clear-top -a com.android.phone.EmergencyDialer.DIAL", "wait 1500", "sh input tap 360 900",
            "wait 60", "sh am start --activity-clear-top -a com.android.phone.EmergencyDialer.DIAL", "wait 1500",
            "sh input tap 360 900", "wait 70"])

    def test_each_ask_points_at_its_command(self):
        steps, asks = script(plan(random.Random(5)), (1, 2))
        words = {"allowed": "allowed/", "other": "other/", "blocked": BLOCKED, "phone": "action.DIAL", "emergency": "Emergency",
                 "settings": "SETTINGS", "home": "HOME", "recents": "APP_SWITCH", "video": "pip", "close": "force-stop"}
        for step, thing in asks:
            self.assertIn(words[thing], steps[step])


class TimedTest(unittest.TestCase):
    def test_a_late_home_takes_the_front_from_the_next_app(self):
        # HOME was sent at 1000 and came at 1400, after the app that was asked for at 1250.
        asks, homes = timed([(0, "home"), (2, "phone")], [1000, 1200, 1250, 1290], [(1280, False), (1400, True), (5000, True)])
        self.assertEqual(asks, [(1280, "phone"), (1400, "home")])
        self.assertEqual(homes, [5000])

    def test_a_home_of_ours_stays_even_beside_one_of_the_scripts(self):
        _, homes = timed([(0, "home")], [1000, 1200], [(1050, True), (1100, True)])
        self.assertEqual(len(homes), 1)


class JudgeTest(unittest.TestCase):
    def judge(self, asks, path, homes=(), covers=(), good=GOOD, last=10_000):
        counts, faults, elsewhere = judge(asks, went(*path), list(homes), [list(cover) for cover in covers], last, good)
        return counts, kinds(faults), elsewhere

    def test_nothing_is_wrong_when_all_goes_as_asked(self):
        counts, faults, elsewhere = self.judge(
            [(1000, "blocked"), (3000, "phone"), (5000, "emergency")],
            [("blocked", 1200), ("com.android.dialer.Main", 3300), ("com.android.phone.EmergencyDialer", 5300)],
            covers=[(1300, 3700)])
        self.assertEqual((faults, elsewhere), ([], 0))
        self.assertEqual(counts["phone"], Counter(asked=1, long=1, judged=1))
        self.assertEqual(counts["emergency"], Counter(asked=1, long=1, judged=1))

    def test_our_home_that_lands_on_the_dialer_is_a_fault(self):
        _, faults, _ = self.judge([(1000, "blocked"), (1300, "emergency")],
                                  [("blocked", 1100), ("EmergencyDialer", 1500), ("Launcher", 1900)], homes=[1700])
        self.assertEqual(faults, [("emergency", "lost the front", "our HOME")])

    def test_our_home_before_it_has_come_is_a_fault_however_short_it_stays(self):
        counts, faults, _ = self.judge([(1000, "blocked"), (1300, "phone"), (1500, "settings")],
                                       [("blocked", 1100), ("Launcher", 1450), ("com.android.settings.Settings", 1700)],
                                       homes=[1400])
        self.assertEqual(faults, [("phone", "never came", "our HOME")])
        self.assertEqual(counts["phone"]["judged"], 1)

    def test_leaving_the_front_without_a_home_of_ours_is_a_fault_too(self):
        _, faults, _ = self.judge([(1000, "allowed")],
                                  [("allowed", 1200), ("com.andebugulin.nfcguard.ui.MainActivity", 2000)])
        self.assertEqual(faults, [("allowed", "lost the front", "then came Touch Grass")])

    def test_what_the_next_app_overtook_says_nothing(self):
        counts, faults, _ = self.judge([(1000, "allowed"), (1100, "other")], [("other", 1300)])
        self.assertEqual((counts["allowed"], faults), (Counter(asked=1, overtaken=1, long=0), []))

    def test_never_coming_alone_is_only_counted(self):
        counts, faults, _ = self.judge([(1000, "allowed"), (3000, "other")], [("other", 3300)])
        self.assertEqual((counts["allowed"]["never came"], faults), (1, []))

    def test_never_coming_under_our_cover_is_a_fault(self):
        _, faults, _ = self.judge([(1000, "blocked"), (3000, "phone"), (5000, "other")], [("blocked", 1200), ("other", 5300)],
                                  covers=[(1300, 5200)])
        self.assertEqual(faults, [("phone", "never came", "our cover")])

    def test_the_blocked_app_may_come_late_and_still_give_way(self):
        # The phone app was in front, the blocked one was asked for and then the phone app again. Both come in turn.
        _, faults, _ = self.judge([(1000, "phone"), (3000, "blocked"), (3050, "phone")],
                                  [("dialer", 1200), ("blocked", 3200), ("dialer", 3500)], covers=[(3250, 3900)])
        self.assertEqual(faults, [])

    def test_one_screen_of_an_app_may_open_another(self):
        self.assertEqual(self.judge([(1000, "emergency")], [("x.emergencydialer.A", 1200), ("x.emergencydialer.B", 1900)])[1], [])

    def test_an_app_that_makes_way_for_itself_may_be_overtaken(self):
        # Asked for again while it is in front, it leaves for a moment. The next one is asked for just then.
        seen = [("phone", "resume", 1200), ("phone", "pause", 3040), ("other", "resume", 3300)]
        self.assertEqual(judge([(1000, "phone"), (3000, "phone"), (3070, "other")], seen, [], [], 9_000)[1], [])

    def test_leaving_the_front_for_long_is_a_fault_even_if_it_comes_back(self):
        seen = [("phone", "resume", 1200), ("phone", "pause", 2000), ("phone", "resume", 2501)]
        self.assertEqual(kinds(judge([(1000, "phone")], seen, [], [], 9_000)[1]),
                         [("phone", "lost the front", "then came phone")])
        seen = [("phone", "resume", 1200), ("phone", "pause", 2000)]
        self.assertEqual(kinds(judge([(1000, "phone")], seen, [], [], 9_000)[1]),
                         [("phone", "lost the front", "then came nothing")])

    def test_a_cover_counts_from_the_first_allowed_app_through_to_the_next(self):
        asks = [(1000, "blocked"), (3000, "phone"), (3400, "settings")]
        path = [("blocked", 1200), ("dialer", 3200), ("com.android.settings.Settings", 3600)]
        self.assertEqual(self.judge(asks, path, covers=[(1300, 3700)])[1], [])
        self.assertEqual(self.judge(asks, path, covers=[(1300, 3701)])[1], [("settings", "covered", "for 501 ms")])

    def test_a_cover_over_an_app_that_was_in_front_all_along_counts(self):
        # The blocked app never came, because the script went on at once.
        self.assertEqual(self.judge([(1000, "phone"), (3000, "blocked"), (3050, "phone")], [("dialer", 1200)],
                                    covers=[(3100, 3900)])[1], [("phone", "covered", "for 800 ms")])

    def test_a_cover_over_the_home_screen_is_counted_apart(self):
        _, faults, elsewhere = self.judge([(1000, "blocked"), (3000, "home"), (6000, "phone")],
                                          [("blocked", 1200), ("Launcher", 3200), ("dialer", 6200)], covers=[(1300, 4000)])
        self.assertEqual((faults, elsewhere), ([], 1))

    def test_the_same_block_has_faults_if_the_blocked_app_counts_as_allowed(self):
        asks = [(1000, "phone"), (3000, "blocked"), (5000, "phone")]
        path = [("dialer", 1200), ("blocked", 3200), ("dialer", 5200)]
        self.assertEqual(self.judge(asks, path, covers=[(3300, 5400)])[1], [])
        self.assertEqual(self.judge(asks, path, covers=[(3300, 5400)], good=GOOD | {"blocked"})[1],
                         [("blocked", "covered", "for 2100 ms")])


def recording(shares, log="", first=1000):
    """Frames with the allowed and the other app at these shares, from (time, allowed, other)."""
    return Timeline(f"X {first} mark\n" + "\n".join(
        f"F {at},{at},1,0,-1,{allowed},{other},0" for at, allowed, other in shares) + "\nS 9000,9000,0", log)


class WindowsTest(unittest.TestCase):
    asks = [(1000, "other"), (1000, "video"), (2500, "home"), (6000, "home"), (7500, "close")]

    def videos(self, shares, *events):
        log = "\n".join(f"{OTHER} {event} {at}" for event, at in [("resume", 1200), ("pause", 2600), ("pip", 2700), *events])
        count, faults = judge_videos(recording(shares, log), self.asks)
        return count["judged"], [fault["kind"] for fault in faults]

    def test_a_small_window_that_stays_is_fine_even_if_another_app_hides_it_for_a_while(self):
        self.assertEqual(self.videos([(2800, 0, 60), (4000, 0, 0), (6300, 0, 60), (7600, 0, 0)], ("unpip", 2750), ("pip", 2760),
                                     ("stop", 7600)), (1, []))

    def test_a_small_window_that_went_away_is_a_fault(self):
        self.assertEqual(self.videos([(2800, 0, 60), (4000, 0, 0), (7600, 0, 0)], ("unpip", 3900), ("stop", 3950)),
                         (1, ["closed"]))
        # Its process may have ended without a word.
        self.assertEqual(self.videos([(2800, 0, 60), (4000, 0, 0), (7600, 0, 0)]), (1, ["closed"]))

    def test_an_allowed_half_has_to_stay(self):
        half = [(1000, 0, 0), (2000, 450, 0), (5000, 450, 0)]
        self.assertEqual(judge_split(recording(half), "blocked above", 4000)[1], [])
        gone = [(1000, 0, 0), (2000, 450, 0), (5000, 0, 0), (5600, 450, 0)]
        self.assertEqual(kinds(judge_split(recording(gone), "blocked above", 4000)[1]),
                         [("split", "lost its half", "blocked above, the allowed one for 600 ms")])
        self.assertEqual(kinds(judge_split(recording([(1000, 0, 0), (2000, 450, 450), (5000, 450, 0)]), "two allowed", 4000)[1]),
                         [("split", "lost its half", "two allowed, the other one for 4000 ms")])
        whole = Timeline(f"X 1000 mark\nF 1000,1000,1,0,-1,0,0,0\nS 9000,9000,0\nM 1500,{'f' * 288},0")
        self.assertEqual(kinds(judge_split(whole, "blocked below", 4000)[1]),
                         [("split", "covered", "blocked below, for 5000 ms")])
        # Without a split screen there is nothing to lose.
        self.assertEqual(judge_split(recording([(1000, 0, 0), (2000, 950, 0)]), "blocked above", 4000)[0]["never came"], 1)


class VerdictTest(unittest.TestCase):
    def part(self, asked=5_000, faults=(), never=0, long=1_500, hit=300):
        return nothing() | {"counts": {"phone": Counter({"asked": asked, "judged": asked, "long": long, "never came": never})},
                            "faults": list(faults), "blocked_app": Counter(hit=hit, long=300)}

    def test_what_passes(self):
        off = self.part(asked=300, long=100)
        self.assertEqual(verdict(self.part(), off, 5_000), ("passed", []))
        self.assertEqual(verdict(self.part(faults=[{}]), off, 5_000)[0], "failed")
        self.assertEqual(verdict(self.part(asked=4_999), off, 5_000)[0], "not_measured")
        self.assertEqual(verdict(self.part(hit=0, faults=[{}]), off, 5_000)[0], "not_measured")

    def test_never_coming_has_to_be_as_rare_as_with_focus_off(self):
        self.assertEqual(verdict(self.part(never=30), self.part(asked=300, long=100, never=2), 5_000)[0], "passed")
        self.assertEqual(verdict(self.part(never=300), self.part(asked=300, long=100, never=2), 5_000)[0], "failed")
        self.assertFalse(clearly_more(0, 1_000, 0, 100))
        self.assertTrue(clearly_more(400, 40_000, 2, 2_000))

    def add_up(self, *jobs, wanted=10_000):
        """The status and the text for these jobs, each given by what sets it apart."""
        with tempfile.TemporaryDirectory() as folder, contextlib.redirect_stdout(io.StringIO()) as said:
            for number, job in enumerate(jobs):
                Path(folder, f"switches-{number}.json").write_text(json.dumps(
                    {"build": "c-release", "source": "abc", "image": "34", "seed": 1, "job": number, "block_mode": "block",
                     "status": "passed", "why": [], "on": self.part(), "off": self.part(asked=300, long=100), "broke_off": []} | job))
            return total(Path(folder), wanted), said.getvalue()

    def test_rounds_add_up_to_the_switches_that_had_time_to_come(self):
        status, said = self.add_up({}, {"seed": 2})
        self.assertEqual(status, "passed")
        self.assertIn("**10000 switches to something allowed that had time to come, of 10000 wanted, and 0 faults: passed.** "
                      "Build c-release of source abc, seeds [1, 2].", said)
        quick = self.part()
        quick["counts"]["phone"]["judged"] = 4_999
        status, said = self.add_up({}, {"on": quick})
        self.assertEqual(status, "not_measured")
        self.assertIn("only 9999 of 10000 switches had time to come", said)

    def test_a_job_that_finds_nothing_adds_only_its_faults(self):
        fault = {"block": 1, "thing": "phone", "kind": "covered", "cause": "for 600 ms", "files": "x"}
        self.assertEqual(self.add_up({}, {}, {"on": self.part(hit=0)})[0], "passed")
        self.assertEqual(self.add_up({}, {"on": self.part(hit=0)})[0], "not_measured")
        self.assertEqual(self.add_up({}, {}, {"on": self.part(hit=0, faults=[fault])})[0], "failed")

    def test_only_one_build_adds_up_and_each_job_once(self):
        for other in ({"source": "abd"}, {"build": "c2-release"}, {"job": 0}):
            with self.assertRaises(SystemExit) as refused:
                self.add_up({}, other)
            self.assertIsInstance(refused.exception.code, str)  # An error, and not the end of a good run.

    def test_adding_up(self):
        both = add(add(nothing(), self.part(never=1)), self.part(never=2))
        self.assertEqual((both["counts"]["phone"]["asked"], both["counts"]["phone"]["never came"]), (10_000, 3))


if __name__ == "__main__":
    unittest.main()
