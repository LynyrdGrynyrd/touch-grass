"""Read-only observation fixtures. No ADB connection or Android SDK required."""

from contextlib import redirect_stderr, redirect_stdout
from io import StringIO
import json
import os
import subprocess
import unittest
from unittest.mock import patch

import observe_device as probe

GFX = f"""** Graphics info for pid 7441 [{probe.PACKAGE}] **
Stats since: 77001122ns
Total frames rendered: 200
Janky frames: 8 (4.00%)
Janky frames (legacy): 42 (21.00%)
95th percentile: 33ms
App window: PERSONAL_TEXT
"""
END_GFX = GFX.replace("rendered: 200", "rendered: 280").replace("frames: 8", "frames: 10")

BATTERY = """Current Battery Service state:
  AC powered: false
  USB powered: false
  Wireless powered: false
  Charge counter: 3200000
  status: 3
  present: true
  level: 144
  scale: 200
  vendor text: PERSONAL_TEXT
"""
END_BATTERY = BATTERY.replace("3200000", "3175600").replace("144", "143")
ARGS = ["--dedicated-device", "--seconds", "120", "--scenario", "meadow"]


class ObserveTest(unittest.TestCase):
    def setUp(self):
        self.serial = patch.dict(os.environ, ANDROID_SERIAL="TEST_PHONE")
        self.serial.start()
        self.addCleanup(self.serial.stop)

    def test_only_package_frames_and_device_battery_are_read(self):
        responses = iter(["device", "package:/test", GFX, BATTERY, END_GFX, END_BATTERY])
        commands = []

        def run(cmd, **kwargs):
            self.assertTrue(kwargs["check"] and kwargs["capture_output"])
            commands.append(cmd)
            return subprocess.CompletedProcess(cmd, 0, stdout=next(responses))

        out, err = StringIO(), StringIO()
        with patch("observe_device.subprocess.run", run), patch("observe_device.time.sleep") as wait, \
                patch("observe_device.time.monotonic", side_effect=[3.2, 123.35]), \
                redirect_stdout(out), redirect_stderr(err):
            self.assertEqual(probe.main(ARGS), 0)
        wait.assert_called_once_with(120)
        self.assertEqual(commands, [["adb", "get-state"], ["adb", "shell", "pm", "path", probe.PACKAGE]] +
                         [["adb", "shell", "dumpsys", "gfxinfo", probe.PACKAGE],
                          ["adb", "shell", "dumpsys", "battery"]] * 2)
        for private in ("PERSONAL_TEXT", "TEST_PHONE", "7441", "77001122", "percentile"):
            self.assertNotIn(private, out.getvalue() + err.getvalue())
        result = json.loads(out.getvalue())
        self.assertEqual(result["elapsed_seconds"], 120.15)
        self.assertEqual(result["app_rendering"],
                         {"status": "observed", "frames": 80, "janky_frames": 2, "janky_percent": 2.5})
        self.assertEqual(result["whole_phone_battery"],
                         {"status": "observed", "level_drop_percentage_points": 0.5, "charge_drop_uah": 24400})

    def test_requires_consent_valid_duration_and_phone_before_adb(self):
        with patch("observe_device.adb") as adb, redirect_stderr(StringIO()):
            for args in (ARGS[1:], ["--dedicated-device", "--seconds", "0", "--scenario", "idle"]):
                with self.assertRaises(SystemExit):
                    probe.main(args)
            with patch.dict(os.environ, ANDROID_SERIAL=""):
                self.assertEqual(probe.main(ARGS), 1)
            adb.assert_not_called()

    def test_aborts_on_missing_package_without_raw_error_text(self):
        for value in (["unauthorized"], ["device", "not installed PERSONAL_TEXT"]):
            with patch("observe_device.adb", side_effect=value), self.assertRaises(probe.ObservationError):
                probe.observe(1, "idle")
        raw = subprocess.CalledProcessError(1, "adb", stderr="TEST_PHONE PERSONAL_TEXT")
        out, err = StringIO(), StringIO()
        with patch("observe_device.subprocess.run", side_effect=raw), redirect_stdout(out), redirect_stderr(err):
            self.assertEqual(probe.main(ARGS), 1)
        self.assertEqual(out.getvalue(), "")
        self.assertNotIn("TEST_PHONE", err.getvalue())
        self.assertNotIn("PERSONAL_TEXT", err.getvalue())

    def test_incomplete_or_ambiguous_graphics_data_is_unavailable(self):
        for raw in (GFX + GFX, GFX.replace(probe.PACKAGE, "other"), GFX.replace("Stats since", "start"),
                    "permission denied", GFX.replace("frames: 8", "frames: 400")):
            self.assertEqual(probe.frame_change(probe.frames(GFX), probe.frames(raw)), {"status": "unavailable"})

    def test_process_restart_and_counter_reset_never_generate_rates(self):
        for raw in (END_GFX.replace("7441", "8808"), END_GFX.replace("77001122", "88001122"),
                    END_GFX.replace("280", "150"), END_GFX.replace("280", "201"),
                    END_GFX.replace("frames: 10", "frames: 3")):
            self.assertNotIn("janky_percent", probe.frame_change(probe.frames(GFX), probe.frames(raw)))

    def test_zero_new_frames_has_no_jank_rate(self):
        before = probe.frames(GFX.replace("\n", "\r\n"))
        self.assertIsNone(probe.frame_change(before, before)["janky_percent"])

    def test_powered_or_simulated_data_does_not_estimate_drain(self):
        for raw in (BATTERY.replace("USB powered: false", "USB powered: true"),
                    BATTERY.replace("status: 3", "status: 2"), "UPDATES STOPPED\n" + BATTERY,
                    BATTERY.replace("scale: 200", "scale: 0"), "unsupported"):
            self.assertNotIn("charge_drop_uah", probe.battery_change(probe.battery(raw), probe.battery(END_BATTERY)))

    def test_no_charge_counter_or_unreliable_counter(self):
        for counter in ("-1", "0", "2147483647", "missing"):
            end = probe.battery(END_BATTERY.replace("3175600", counter))
            result = probe.battery_change(probe.battery(BATTERY), end)
            self.assertIsNone(result["charge_drop_uah"])
            self.assertEqual(result["level_drop_percentage_points"], 0.5)
        for end in (END_BATTERY.replace("3175600", "3500000"), END_BATTERY.replace("143", "156"),
                    END_BATTERY.replace("200", "210")):
            self.assertEqual(probe.battery_change(probe.battery(BATTERY), probe.battery(end)),
                             {"status": "counters_inconsistent"})


if __name__ == "__main__":
    unittest.main()
