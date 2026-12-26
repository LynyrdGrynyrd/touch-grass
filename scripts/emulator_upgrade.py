#!/usr/bin/env python3
"""Rehearse a Touch Grass debug upgrade on a fresh, explicitly selected Android emulator."""

import argparse
from filecmp import cmp
import json
import os
from pathlib import Path
import re
from statistics import median
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
PACKAGE = "org.touchgrass.nfcguard"
TEST_PACKAGE = PACKAGE + ".test"
ACTIVITY = PACKAGE + "/com.andebugulin.nfcguard.ui.MainActivity"
RUNNER = TEST_PACKAGE + "/androidx.test.runner.AndroidJUnitRunner"
TEST = "com.andebugulin.nfcguard.EmulatorUpgradeTest#rehearseUpdate"
TAP_TEST = "com.andebugulin.nfcguard.EmulatorTapTest#practiceAfterUpdate"
SESSION_TEST = "com.andebugulin.nfcguard.EmulatorSessionTest#fiftiethSession"


class RehearsalError(Exception):
    pass


def run(*args):
    # Do not echo serials, package inventories, instrumentation text or signer details.
    try:
        timeout = 240 if SESSION_TEST in args else 120
        return subprocess.run(args, capture_output=True, text=True, timeout=timeout,
                              check=True).stdout.strip()
    except (OSError, subprocess.SubprocessError) as error:
        reason = type(error).__name__
        if isinstance(error, subprocess.CalledProcessError):
            code = re.search(r"\bINSTALL_FAILED_[A-Z_]+\b", error.stderr or "")
            if code:
                reason = code[0]
        raise RehearsalError(f"{Path(args[0]).name} failed ({reason})") from None


def debug_pair(root, tools):
    folder = root / "app/build/outputs/apk"
    paths = (folder / "debug/app-debug.apk",
             folder / "androidTest/debug/app-debug-androidTest.apk")
    signers = set()
    for path, package in zip(paths, (PACKAGE, TEST_PACKAGE)):
        info = run(tools / "aapt", "dump", "badging", path)
        if (f"package: name='{package}' " not in info or
                "application-debuggable" not in info.splitlines()):
            raise RehearsalError(f"Expected debuggable {package}")
        cert = run(tools / "apksigner", "verify", "--print-certs", path)
        digests = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-f]{64})$", cert, re.M)
        if len(digests) != 1:
            raise RehearsalError("Cannot confirm a single APK signer")
        signers.add(digests[0])
    if len(signers) != 1:
        raise RehearsalError("App and instrumentation APKs have different signers")
    return paths, signers.pop()


def check_emulator(adb, *, fresh):
    def prop(key):
        return adb("shell", "getprop", key)

    if (prop("ro.hardware") not in {"ranchu", "goldfish"} or
            (prop("ro.boot.qemu") != "1" and prop("ro.kernel.qemu") != "1") or
            prop("sys.boot_completed") != "1" or adb("shell", "am", "get-current-user") != "0"):
        raise RehearsalError("Use a fully booted Android emulator on its primary user")
    api = prop("ro.build.version.sdk")
    if not api.isdecimal() or int(api) < 26:
        raise RehearsalError("Cannot confirm a supported Android API")
    packages = adb("shell", "pm", "list", "packages", "-u").splitlines()
    if "package:android" not in packages or any(not p.startswith("package:") for p in packages):
        raise RehearsalError("Cannot verify emulator package inventory")
    expected = {f"package:{PACKAGE}", f"package:{TEST_PACKAGE}"}
    if fresh and expected.intersection(packages):
        raise RehearsalError("Use a fresh AVD without Touch Grass or its test package")
    if not fresh and not expected.issubset(packages):
        raise RehearsalError("Cannot confirm both baseline packages before replacement")
    return int(api)


def run_stage(adb, stage, test):
    output = adb("shell", "am", "instrument", "-w", "-r", "-e", "touchGrassStage", stage,
                 "-e", "class", test, RUNNER)
    lines = output.splitlines()
    if "INSTRUMENTATION_CODE: -1" not in lines or "OK (1 test)" not in lines:
        location = re.search(r"Emulator(?:Upgrade|Tap|Session)Test\.kt:\d+", output)
        detail = f" at {location[0]}" if location else ""
        # Only print named categories from the fixture, never ADB output or device IDs.
        for permission in ("usage", "overlay", "battery", "accessibility", "autostart"):
            if f"tg_missing_{permission}" in output:
                detail += f" (missing {permission})"
        raise RehearsalError(f"{stage} instrumentation failed{detail}")
    # An assumption skip can still print OK. Require the test's final status data too.
    if re.findall(r"^INSTRUMENTATION_STATUS: tg_stage=(.*)$", output, re.M) != [stage]:
        raise RehearsalError(f"{stage} skipped or missing its completion marker")
    return output


def instrument(adb, stage):
    output = run_stage(adb, stage, TEST)
    samples = re.findall(r"^INSTRUMENTATION_STATUS: tg_rule_cycle_ns=([0-9,]+)$", output, re.M)
    if len(samples) != 1 or not re.fullmatch(r"[1-9]\d*(,[1-9]\d*){8}", samples[0]):
        raise RehearsalError(f"{stage} missing the expected nine timing samples")
    return list(map(int, samples[0].split(",")))


def check_practice(adb):
    output = run_stage(adb, "practice", TAP_TEST)
    proofs = re.findall(r"^INSTRUMENTATION_STATUS: tg_practice=(.*)$", output, re.M)
    if proofs != ["three_matches_recreated_unchanged"]:
        raise RehearsalError("Missing or unexpected Tap check result")
    if re.findall(r"^INSTRUMENTATION_STATUS: tg_swap=(.*)$", output, re.M) != ["round_trip_saved"]:
        raise RehearsalError("Missing replacement verification")
    samples = re.findall(r"^INSTRUMENTATION_STATUS: tg_meadow_ns=(.*)$", output, re.M)
    if len(samples) != 1 or not re.fullmatch(r"[1-9]\d*(,[1-9]\d*){8}", samples[0]):
        raise RehearsalError("Missing meadow rendering samples")
    draws = list(map(int, samples[0].split(",")))
    return {"replacement_round_trip": True, "meadow_software_draw_ns": draws,
            "median_meadow_software_draw_ns": median(draws),
            "input": "simulated_tag_ids", "consecutive_matches": 3,
            "activity_recreated": True, "state_unchanged": True}


def cold_start(adb):
    lines = adb("shell", "am", "start", "-S", "-W", "-a", "android.intent.action.MAIN",
                "-c", "android.intent.category.LAUNCHER", "-n", ACTIVITY).splitlines()
    times = [line.removeprefix("TotalTime: ") for line in lines if line.startswith("TotalTime: ")]
    if ("Status: ok" not in lines or f"Activity: {ACTIVITY}" not in lines or
            any(line.startswith("LaunchState:") and line != "LaunchState: COLD" for line in lines) or
            len(times) != 1 or not times[0].isdecimal() or int(times[0]) <= 0):
        raise RehearsalError("Cold start failed or Android reported an unexpected activity or timing")
    return int(times[0])


def hosted_runner():
    return os.environ.get("GITHUB_ACTIONS") == "true" and os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted"


def check_session(adb):
    # This opt-in action runs only after this host installed and verified the
    # synthetic fixture on the temporary GitHub runner. Never use a test phone.
    if not hosted_runner() or check_emulator(adb, fresh=False) != 34:
        raise RehearsalError("Session test requires the disposable GitHub-hosted API 34 emulator")

    adb("shell", "appops", "set", PACKAGE, "GET_USAGE_STATS", "allow")
    adb("shell", "appops", "set", PACKAGE, "SYSTEM_ALERT_WINDOW", "allow")
    adb("shell", "dumpsys", "deviceidle", "whitelist", f"+{PACKAGE}")
    needs_accessibility = adb("shell", "getprop", "ro.product.manufacturer").lower() in {"google", "samsung"}
    service = PACKAGE + "/com.andebugulin.nfcguard.service.ForegroundDetectorService"
    # am instrument starts the target in a new process. An extra package
    # force-stop can revoke the accessibility setting asynchronously. Prove
    # process changes directly and leave the chosen grants in place.
    processes = set()
    for stage, count in (("exchange", 49), ("finish", 50), ("persist", 50)):
        print(f"Checking session 50: {stage}", file=sys.stderr)
        # Only enable the service on images where the app requires it.
        # Never overwrite other enabled services.
        if needs_accessibility:
            enabled = adb("shell", "settings", "get", "secure", "enabled_accessibility_services")
            if enabled not in {"", "null", service}:
                raise RehearsalError("Session test requires an unused emulator accessibility configuration")
            adb("shell", "settings", "put", "secure", "enabled_accessibility_services", service)
            adb("shell", "settings", "put", "secure", "accessibility_enabled", "1")
        output = run_stage(adb, stage, SESSION_TEST)
        ids = re.findall(r"^INSTRUMENTATION_STATUS: tg_process=(.*)$", output, re.M)
        if len(ids) != 1 or not re.fullmatch(r"[1-9]\d*", ids[0]) or ids[0] in processes:
            raise RehearsalError(f"{stage} could not verify a fresh app process")
        processes.add(ids[0])
        if re.findall(r"^INSTRUMENTATION_STATUS: tg_count=(.*)$", output, re.M) != [str(count)]:
            raise RehearsalError(f"{stage} unexpected progress after replacement")
    return {"input": "simulated_tag_ids", "cancel_kept_original": True, "active_swap": True,
            "verified_without_toggling": True,
            "survived_process_restart": True, "distinct_processes": len(processes),
            "fox_shown_once": True, "persisted_sessions": 50}


def emulator_adb(serial, sdk):
    if not re.fullmatch(r"emulator-[0-9]{4,5}", serial):
        raise RehearsalError("Explicit emulator-NNNN serial required")

    def adb(*args):
        return run(sdk / "platform-tools/adb", "-s", serial, *args)

    return adb


def smoke(serial, sdk, expected_api):
    adb = emulator_adb(serial, sdk)
    candidate, _ = debug_pair(ROOT, sdk / "build-tools/35.0.0")
    api = check_emulator(adb, fresh=True)
    if api != expected_api:
        raise RehearsalError("Unexpected API level for smoke test")
    for path in candidate:
        if "Success" not in adb("install", "-t", path).splitlines():
            raise RehearsalError("Smoke test install failed")
    instrument(adb, "seed")
    launch = cold_start(adb)
    instrument(adb, "verify")
    return {"android_api": api, "clean_install": True, "cold_start_ms": launch,
            "tap_check": check_practice(adb)}


def rehearse(serial, baseline, sdk, *, ci_session=False):
    adb = emulator_adb(serial, sdk)
    if ci_session and not hosted_runner():
        raise RehearsalError("The session check runs only on a hosted GitHub runner")
    if baseline.resolve() == ROOT:
        raise RehearsalError("Use the separate checkout from build-emulator-upgrade.sh")
    tools = sdk / "build-tools/35.0.0"
    before, old_signer = debug_pair(baseline, tools)
    after, new_signer = debug_pair(ROOT, tools)
    if old_signer != new_signer:
        raise RehearsalError("Rebuild both debug pairs with the same local debug key")

    if cmp(before[0], after[0], shallow=False):
        raise RehearsalError("Both application APKs are identical. Check the build inputs")

    report = {"android_api": check_emulator(adb, fresh=True)}
    if ci_session and report["android_api"] != 34:
        raise RehearsalError("The session check requires API 34")
    for name, pair in (("baseline", before), ("candidate", after)):
        print(f"Checking {name}", file=sys.stderr)
        update = []
        if name == "candidate":
            check_emulator(adb, fresh=False)
            update = ["-r"]
        for path in pair:
            if "Success" not in adb("install", "-t", *update, path).splitlines():
                raise RehearsalError(f"{name} install did not succeed")
        if name == "baseline":
            instrument(adb, "seed")
        starts = [cold_start(adb) for _ in range(5)]
        cycles = instrument(adb, "verify")
        report[name] = {
            "cold_start_ms": starts, "median_cold_start_ms": median(starts),
            "rule_cycle_ns": cycles, "median_rule_cycle_ns": median(cycles),
        }
    # Only the candidate includes this UI test. Keep it outside the timing samples.
    print("Checking Tap check with simulated IDs", file=sys.stderr)
    report["tap_check"] = check_practice(adb)
    if ci_session:
        report["session_50"] = check_session(adb)
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--baseline", type=Path)
    source.add_argument("--smoke-api", type=int, choices=(26, 36))
    parser.add_argument("--ci-session", action="store_true",
                        help="Also exercise a running session with special access on the hosted API 34 emulator")
    parser.add_argument("--disposable", action="store_true", required=True,
                        help="Confirm this is a disposable, empty emulator")
    args = parser.parse_args()
    if not os.environ.get("ANDROID_HOME"):
        parser.error("Set ANDROID_HOME to the Android SDK directory")
    if args.smoke_api and args.ci_session:
        parser.error("The session test requires an upgrade run")
    sdk = Path(os.environ["ANDROID_HOME"])
    try:
        report = (smoke(args.serial, sdk, args.smoke_api) if args.smoke_api
                  else rehearse(args.serial, args.baseline, sdk, ci_session=args.ci_session))
        print(json.dumps(report, indent=2))
    except RehearsalError as error:
        sys.exit(str(error))


if __name__ == "__main__":
    main()
