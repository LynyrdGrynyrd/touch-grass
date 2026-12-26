"""Host-only fixtures. No emulator, SDK, Gradle, network or credentials needed."""

from contextlib import redirect_stderr
from io import StringIO
from pathlib import Path
import unittest
from unittest.mock import patch

import emulator_upgrade as upgrade

SERIAL = "emulator-5554"
BASE = Path("/fake/baseline")
SDK = Path("/fake/sdk")
ANDROID = "package:android\npackage:example.other"
BOTH = f"{ANDROID}\npackage:{upgrade.PACKAGE}\npackage:{upgrade.TEST_PACKAGE}"
COLD = f"Status: ok\nLaunchState: COLD\nActivity: {upgrade.ACTIVITY}\nTotalTime: 123"


def passed(stage):
    return (f"INSTRUMENTATION_STATUS: tg_stage={stage}\n"
            "INSTRUMENTATION_STATUS: tg_rule_cycle_ns=9,1,8,2,7,3,6,4,5\n"
            "INSTRUMENTATION_RESULT: stream=\nTime: 0.07\n\nOK (1 test)\n"
            "INSTRUMENTATION_CODE: -1")


PRACTICE = passed("practice").replace("tg_rule_cycle_ns=9,1,8,2,7,3,6,4,5",
                                      "tg_practice=three_matches_recreated_unchanged\n"
                                      "INSTRUMENTATION_STATUS: tg_swap=round_trip_saved\n"
                                      "INSTRUMENTATION_STATUS: tg_meadow_ns=9,1,8,2,7,3,6,4,5")


class UpgradeTest(unittest.TestCase):
    def setUp(self):
        self.calls = []
        self.props = {"ro.hardware": "ranchu", "ro.boot.qemu": "1", "ro.kernel.qemu": "",
                      "sys.boot_completed": "1", "ro.build.version.sdk": "34"}
        self.packages = [ANDROID, BOTH]
        self.debuggable = True
        self.same_key = True
        self.install_result = "Performing Streamed Install\nSuccess"
        self.verify_result = passed("verify")
        self.practice_result = PRACTICE
        self.launch = COLD
        self.props["ro.product.manufacturer"] = "Android"
        self.service = "null"
        self.processes = {"exchange": 321, "finish": 432, "persist": 543}
        self.counts = {"exchange": 49, "finish": 50, "persist": 50}

    def command(self, binary, *args):
        if binary.name == "aapt":
            name = upgrade.TEST_PACKAGE if "androidTest" in args[-1].name else upgrade.PACKAGE
            return f"package: name='{name}' versionCode='31'\n" + (
                "application-debuggable" if self.debuggable else "")
        if binary.name == "apksigner":
            key = "a" if self.same_key or BASE in args[-1].parents else "b"
            return "Signer #1 certificate SHA-256 digest: " + key * 64

        self.assertEqual(binary, SDK / "platform-tools/adb")
        self.assertEqual(args[:2], ("-s", SERIAL))
        args = args[2:]
        self.calls.append(args)
        if args[:2] == ("shell", "getprop"):
            return self.props[args[2]]
        if args == ("shell", "am", "get-current-user"):
            return "0"
        if args == ("shell", "pm", "list", "packages", "-u"):
            return self.packages.pop(0)
        if args[0] == "install":
            return self.install_result
        if args[:2] in (("shell", "appops"), ("shell", "dumpsys")):
            return ""
        if args == ("shell", "settings", "get", "secure", "enabled_accessibility_services"):
            return self.service
        if args[:4] == ("shell", "settings", "put", "secure"):
            return ""
        if args[:3] == ("shell", "am", "instrument"):
            if args[-2] == upgrade.SESSION_TEST:
                stage = args[args.index("touchGrassStage") + 1]
                return passed(stage).replace("tg_rule_cycle_ns=9,1,8,2,7,3,6,4,5",
                                             f"tg_count={self.counts[stage]}\n"
                                             f"INSTRUMENTATION_STATUS: tg_process={self.processes[stage]}")
            if "practice" in args:
                self.assertEqual(args[-3:], ("class", upgrade.TAP_TEST, upgrade.RUNNER))
                return self.practice_result
            self.assertEqual(args[-3:], ("class", upgrade.TEST, upgrade.RUNNER))
            return passed("seed") if "seed" in args else self.verify_result
        if args[:5] == ("shell", "am", "start", "-S", "-W"):
            return self.launch
        self.fail("Unexpected ADB command")

    def rehearse(self, serial=SERIAL, identical=False, ci_session=False):
        with patch.object(upgrade, "run", self.command), patch.object(upgrade, "cmp", return_value=identical):
            with redirect_stderr(StringIO()):
                return upgrade.rehearse(serial, BASE, SDK, ci_session=ci_session)

    def test_installs_then_replaces_the_pair_without_clearing_and_reports_medians(self):
        report = self.rehearse()
        self.assertEqual(report["android_api"], 34)
        for version in ("baseline", "candidate"):
            self.assertEqual(report[version]["cold_start_ms"], [123] * 5)
            self.assertEqual(report[version]["median_rule_cycle_ns"], 5)
        installs = [args[1:-1] for args in self.calls if args[0] == "install"]
        self.assertEqual(installs, [("-t",)] * 2 + [("-t", "-r")] * 2)
        stages = [args[args.index("touchGrassStage") + 1] for args in self.calls if "instrument" in args]
        self.assertEqual(stages, ["seed", "verify", "verify", "practice"])
        self.assertEqual(self.calls[-1][-2], upgrade.TAP_TEST)
        self.assertEqual(report["tap_check"], {
            "replacement_round_trip": True, "meadow_software_draw_ns": [9,1,8,2,7,3,6,4,5],
            "median_meadow_software_draw_ns": 5,
            "input": "simulated_tag_ids", "consecutive_matches": 3,
            "activity_recreated": True, "state_unchanged": True
        })

    def test_practice_requires_complete_proof_even_when_runner_prints_ok(self):
        for output in (
            "OK (1 test)\nINSTRUMENTATION_CODE: -1", passed("practice"),
            PRACTICE.replace("tg_stage=practice", "tg_stage=verify"),
            PRACTICE.replace("unchanged", "failed"), PRACTICE.replace("OK (1 test)", "FAILURES!!!"),
            PRACTICE.replace("CODE: -1", "CODE: 0"), PRACTICE + "\nINSTRUMENTATION_STATUS: tg_practice=extra",
            PRACTICE + "\nINSTRUMENTATION_STATUS: tg_stage=practice",
        ):
            with self.assertRaises(upgrade.RehearsalError):
                upgrade.check_practice(lambda *args: output)

    def test_round_trip_and_all_nine_raster_samples_required(self):
        for output in (PRACTICE.replace("round_trip_saved", "skipped"),
                       PRACTICE.replace("tg_meadow_ns=9,1,", "tg_meadow_ns="),
                       PRACTICE + "\nINSTRUMENTATION_STATUS: tg_swap=round_trip_saved"):
            with self.assertRaises(upgrade.RehearsalError):
                upgrade.check_practice(lambda *args: output)

    def test_final_practice_failure_stops_the_run_without_leaking_state(self):
        self.practice_result = "private data (EmulatorTapTest.kt:51)\nINSTRUMENTATION_CODE: 0"
        with self.assertRaises(upgrade.RehearsalError) as caught:
            self.rehearse()
        self.assertEqual(str(caught.exception), "practice instrumentation failed at EmulatorTapTest.kt:51")
        self.assertEqual(self.calls[-1][-2], upgrade.TAP_TEST)

    def test_no_practice_when_upgrade_verification_fails(self):
        self.verify_result = passed("verify").replace("OK (1 test)", "FAILURES!!!")
        with self.assertRaises(upgrade.RehearsalError):
            self.rehearse()
        self.assertFalse(any(upgrade.TAP_TEST in args for args in self.calls))

    def test_smoke_install_has_one_pair_and_no_grants(self):
        with patch.object(upgrade, "run", self.command):
            for api in (26, 36):
                self.calls.clear()
                self.packages = [ANDROID]
                self.props["ro.build.version.sdk"] = str(api)
                report = upgrade.smoke(SERIAL, SDK, api)
                self.assertEqual(report["android_api"], api)
                self.assertTrue(report["tap_check"]["replacement_round_trip"])
                self.assertEqual([c[1:-1] for c in self.calls if c[0] == "install"], [("-t",), ("-t",)])
                self.assertFalse(any(c[1] in {"settings", "appops", "dumpsys"} for c in self.calls))

    def test_smoke_checks_serial_and_api_before_installing(self):
        with patch.object(upgrade, "run", self.command):
            for serial in ("physical", SERIAL):
                with self.assertRaises(upgrade.RehearsalError):
                    upgrade.smoke(serial, SDK, 26)
        self.assertFalse(any(c[0] == "install" for c in self.calls))

    def test_session_is_opt_in_and_requires_a_hosted_runner_on_api34(self):
        for runner in ("", "self-hosted", "github-hosted"):
            self.packages = [ANDROID, BOTH, BOTH]
            self.props["ro.build.version.sdk"] = "36" if runner == "github-hosted" else "34"
            with patch.dict(upgrade.os.environ, GITHUB_ACTIONS="true", RUNNER_ENVIRONMENT=runner):
                with self.assertRaises(upgrade.RehearsalError):
                    self.rehearse(ci_session=True)
            self.assertFalse(any(c[1] in {"settings", "appops", "dumpsys"} for c in self.calls))

    @patch.dict(upgrade.os.environ, GITHUB_ACTIONS="true", RUNNER_ENVIRONMENT="github-hosted")
    def test_session_only_after_verified_replacement_with_two_restarts(self):
        self.packages.append(BOTH)
        report = self.rehearse(ci_session=True)
        self.assertTrue(report["session_50"]["fox_shown_once"])
        trail = [c for c in self.calls if upgrade.SESSION_TEST in c]
        self.assertEqual(len(trail), 3)
        for index, stage in enumerate(("exchange", "finish", "persist")):
            self.assertIn(stage, trail[index])
        self.assertEqual(report["session_50"]["distinct_processes"], 3)
        self.assertNotIn("321", str(report["session_50"]))
        self.assertFalse(any("settings" in c or "force-stop" in c for c in self.calls))

    @patch.dict(upgrade.os.environ, GITHUB_ACTIONS="true", RUNNER_ENVIRONMENT="github-hosted")
    def test_rejects_missing_or_reused_process_proof(self):
        for invalid in ("", 0, 321, "private"):
            self.packages = [ANDROID, BOTH, BOTH]
            with patch.dict(self.processes, finish=invalid), self.assertRaisesRegex(
                    upgrade.RehearsalError, "fresh app process"):
                self.rehearse(ci_session=True)

    def test_only_known_permission_categories_are_reported(self):
        failure = "tg_missing_accessibility tg_missing_private sensitive data"
        with self.assertRaises(upgrade.RehearsalError) as error:
            upgrade.run_stage(lambda *args: failure, "finish", upgrade.SESSION_TEST)
        self.assertEqual(str(error.exception), "finish instrumentation failed (missing accessibility)")

    @patch.dict(upgrade.os.environ, GITHUB_ACTIONS="true", RUNNER_ENVIRONMENT="github-hosted")
    def test_rejects_incorrect_session_count_at_every_stage(self):
        for stage in self.counts:
            self.packages = [ANDROID, BOTH, BOTH]
            with patch.dict(self.counts, {stage: 51}), self.assertRaises(upgrade.RehearsalError):
                self.rehearse(ci_session=True)
            self.assertIn(stage, self.calls[-1])

    @patch.dict(upgrade.os.environ, GITHUB_ACTIONS="true", RUNNER_ENVIRONMENT="github-hosted")
    def test_never_overwrites_another_accessibility_service(self):
        self.packages.append(BOTH)
        self.props["ro.product.manufacturer"] = "Google"
        self.service = "other/service"
        with self.assertRaises(upgrade.RehearsalError):
            self.rehearse(ci_session=True)
        self.assertFalse(any("put" in c for c in self.calls))

    def test_requires_disposable_flag(self):
        with patch.object(upgrade.sys, "argv", ["script", "--serial", SERIAL, "--baseline", str(BASE)]):
            with redirect_stderr(StringIO()), self.assertRaises(SystemExit) as exit_info:
                upgrade.main()
        self.assertEqual(exit_info.exception.code, 2)

    def test_invalid_serial_is_rejected_before_adb(self):
        for serial in ("phone", "", "192.0.2.1:5555", "emulator-5554\n"):
            with self.assertRaises(upgrade.RehearsalError):
                self.rehearse(serial)
        self.assertFalse(self.calls)

    def test_unverified_emulator_is_rejected_before_install(self):
        for key, bad in (("ro.boot.qemu", ""), ("ro.hardware", "phone"), ("sys.boot_completed", "0")):
            with patch.dict(self.props, {key: bad}), self.assertRaises(upgrade.RehearsalError):
                self.rehearse()
        self.assertFalse(any(args[0] == "install" for args in self.calls))

    def test_existing_package_or_unreadable_inventory_is_rejected_before_install(self):
        for packages in ("", "Error", ANDROID + "\npackage:" + upgrade.PACKAGE,
                         ANDROID + "\npackage:" + upgrade.TEST_PACKAGE):
            self.packages = [packages]
            with self.assertRaises(upgrade.RehearsalError):
                self.rehearse()
        self.assertFalse(any(args[0] == "install" for args in self.calls))

    def test_rejects_release_identical_or_mismatched_pairs_before_adb(self):
        with self.assertRaises(upgrade.RehearsalError):
            self.rehearse(identical=True)
        self.same_key = False
        with self.assertRaises(upgrade.RehearsalError):
            self.rehearse()
        self.debuggable = False
        with self.assertRaises(upgrade.RehearsalError):
            self.rehearse()
        self.assertFalse(self.calls)

    def test_stop_if_install_fails_despite_success_exit_code(self):
        self.install_result = "Failure"
        with self.assertRaises(upgrade.RehearsalError):
            self.rehearse()
        self.assertEqual(self.calls[-1][0], "install")

    def test_stop_before_upgrade_if_baseline_disappeared(self):
        self.packages = [ANDROID, ANDROID]
        with self.assertRaises(upgrade.RehearsalError):
            self.rehearse()
        self.assertFalse(any("-r" in args for args in self.calls if args[0] == "install"))

    def test_never_treat_skipped_failed_or_malformed_instrumentation_as_success(self):
        for output in ("OK (1 test)\nINSTRUMENTATION_CODE: -1", passed("seed"),
                       passed("verify").replace("OK (1 test)", "FAILURES!!!"),
                       passed("verify").replace("9,1", "x"), passed("verify").replace("-1", "0")):
            with self.assertRaises(upgrade.RehearsalError):
                upgrade.instrument(lambda *args: output, "verify")

    def test_failures_only_identify_the_failed_line_or_install_code(self):
        output = "private data (EmulatorUpgradeTest.kt:50)\nINSTRUMENTATION_CODE: 0"
        with self.assertRaises(upgrade.RehearsalError) as caught:
            upgrade.instrument(lambda *args: output, "verify")
        self.assertEqual(str(caught.exception), "verify instrumentation failed at EmulatorUpgradeTest.kt:50")
        error = upgrade.subprocess.CalledProcessError(1, "adb", stderr="INSTALL_FAILED_INVALID_APK private")
        with patch.object(upgrade.subprocess, "run", side_effect=error):
            with self.assertRaises(upgrade.RehearsalError) as caught:
                upgrade.run("adb", "install")
        self.assertEqual(str(caught.exception), "adb failed (INSTALL_FAILED_INVALID_APK)")

    def test_reject_unreliable_start_times(self):
        for output in (COLD.replace("COLD", "WARM"), COLD.replace("ok", "timeout"),
                       COLD.replace("123", "0"), COLD.replace(upgrade.ACTIVITY, "other")):
            with self.assertRaises(upgrade.RehearsalError):
                upgrade.cold_start(lambda *args: output)


if __name__ == "__main__":
    unittest.main()
