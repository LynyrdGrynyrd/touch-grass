"""Synthetic local reports only. No device, SDK or network required."""

from contextlib import redirect_stderr, redirect_stdout
from io import StringIO
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

import compare_observations as compare
import observe_device as probe


def fixture(drop, late):
    return {"scenario": "meadow", "elapsed_seconds": 120,
            "whole_phone_battery": {"status": "observed", "level_drop_percentage_points": 0,
                                    "charge_drop_uah": drop},
            "app_rendering": {"status": "observed", "frames": 100, "janky_frames": late,
                              "janky_percent": late}}


class ComparisonTest(unittest.TestCase):
    def setUp(self):
        folder = TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.files = [Path(folder.name) / f"PRIVATE-{i}.json" for i in range(6)]
        self.rows = [fixture(drop, late) for drop, late in
                     [(30, 1), (50, 9), (700, 5), (30, 3), (0, 5), (70, 0)]]
        self.args = ["--matched-conditions", "--before", *map(str, self.files[:3]),
                     "--after", *map(str, self.files[3:])]

    def invoke(self, success=True):
        for path, row in zip(self.files, self.rows):
            path.write_text(json.dumps(row) if isinstance(row, dict) else row, encoding="utf-8")
        out, err = StringIO(), StringIO()
        with redirect_stdout(out), redirect_stderr(err):
            self.assertEqual(compare.main(self.args), 0 if success else 1)
        self.assertNotIn("PRIVATE", out.getvalue() + err.getvalue())
        if success:
            return json.loads(out.getvalue())
        self.assertEqual(out.getvalue(), "")

    def test_median_normalizes_each_run_and_reports_percentage_point_change(self):
        self.rows[1]["elapsed_seconds"] = 125
        self.rows[1]["extra"] = "PRIVATE"
        result = self.invoke()
        self.assertEqual(result["runs_per_build"], 3)
        self.assertEqual(result["median_janky_percent"], dict(before=5, after=3, change=-2))
        self.assertEqual(result["median_whole_phone_uah_per_hour"], dict(before=1440, after=900, change=-540))

    def test_accepts_observer_rounding_and_uses_original_frame_counts(self):
        for row in self.rows:
            row["app_rendering"] = probe.frame_change(probe.Frames(1, 10, 0, 0), probe.Frames(1, 10, 300, 7))
            row["whole_phone_battery"] = probe.battery_change(probe.Battery(True, 90, 100, 91_000),
                                                             probe.Battery(True, 89, 100, 90_000))
        result = self.invoke()
        self.assertEqual(result["median_janky_percent"]["before"], 2.333)
        self.assertEqual(result["median_whole_phone_uah_per_hour"]["before"], 30_000)

    def test_idle_reports_only_whole_phone_charge_when_no_frames(self):
        for row in self.rows:
            row["scenario"] = "idle"
            row["app_rendering"] = dict(status="no_new_frames", frames=0, janky_frames=0, janky_percent=None)
        self.assertNotIn("median_janky_percent", self.invoke())
        for row in self.rows:
            row["scenario"] = "meadow"
        self.invoke(False)

    def test_no_silent_exclusion_of_mismatches_or_missing_observations(self):
        for key, values in (("scenario", ["idle", "PRIVATE"]), ("elapsed_seconds", [127, 0, -1, float("nan")]),
                            ("whole_phone_battery", [{}, None]), ("app_rendering", [None, {}])):
            for value in values:
                self.rows[3] = dict(fixture(10, 1), **{key: value})
                self.invoke(False)

    def test_reject_plugged_or_missing_charge_counters(self):
        for field, value in (("status", "not_confirmed_discharging"), ("status", "unavailable"),
                             ("charge_drop_uah", None), ("charge_drop_uah", -1), ("charge_drop_uah", True)):
            self.rows[0] = fixture(10, 5)
            self.rows[0]["whole_phone_battery"][field] = value
            self.invoke(False)

    def test_require_trustworthy_rendering_samples(self):
        for field, value in (("status", "process_or_window_changed"), ("frames", 0),
                             ("janky_frames", 110), ("janky_percent", 99), ("janky_percent", None)):
            self.rows[4] = fixture(20, 2)
            self.rows[4]["app_rendering"][field] = value
            self.invoke(False)

    def test_repeated_files_and_incomplete_batches_fail(self):
        self.args[-1] = str(self.files[0])
        self.invoke(False)
        self.args.pop()
        self.invoke(False)
        with self.assertRaises(compare.InvalidReport):
            compare.compare(self.files[:1], self.files[1:2])

    def test_bad_files_and_duplicate_json_fields_never_leak_inputs(self):
        for raw in ("PRIVATE", '{"scenario": "PRIVATE", "scenario": "idle"}', "[]"):
            self.rows[0] = raw
            self.invoke(False)
        self.args[-1] = str(self.files[0].with_suffix(".missing"))
        self.rows[0] = fixture(30, 1)
        self.invoke(False)

    def test_requiring_manual_match_for_conditions_that_are_absent_from_reports(self):
        with redirect_stderr(StringIO()), self.assertRaises(SystemExit):
            compare.main(self.args[1:])


if __name__ == "__main__":
    unittest.main()
