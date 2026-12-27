# Rehearse a Touch Grass update

The [emulator workflow](../.github/workflows/emulator.yml) runs alongside the main Android checks when a PR changes app code, Android instrumentation, module build files or the rehearsal. Once the workflow is on the default branch, use **Actions → Emulator upgrade rehearsal → Run workflow** to check another branch.

| Android image | What runs |
| --- | --- |
| 8.0 (API 26) and 16 (API 36) | Fresh debug install, synthetic configuration, one cold launch, persistence, Tap check and a sticker replacement round trip. |
| 14 (API 34) | Separate in-place updates from beta 31 and beta 36, five cold launches on each version, Tap check, replacement round trip and a separate test of the 50th focus session. |

## Run locally

Use a **new, disposable Android Virtual Device** with no account, personal data or previous installation. Boot and unlock it on the primary user. CI uses Android 14 (API 34), Google APIs, x86_64. Set `ANDROID_HOME` to an SDK with platform-tools, build-tools 35.0.0 and platform 36. Use JDK 21, Python 3.9+ and a Git checkout containing `93dbc3d` and `9887135`. Run from the repository root and substitute your emulator serial below.

```sh
python3 -B scripts/test_emulator_upgrade.py
baseline="$(mktemp -d)/baseline"
TG_BASELINE=36 bash scripts/build-emulator-upgrade.sh "$baseline"
python3 -B scripts/emulator_upgrade.py --disposable --serial emulator-5554 \
  --baseline "$baseline" > "$baseline/upgrade.json"
cat "$baseline/upgrade.json"
```

The first command uses simulated SDK responses and runs without a device. The example builds beta 36 from `9887135d79d3d66b5bd9e79e3a486b496212695e`. Repeat on a separate fresh emulator with `TG_BASELINE=31` for the original baseline at `93dbc3db060baba126690528b7e9cd2a3b19f833`. The builder defaults to 31 and copies only `EmulatorUpgradeTest.kt` into the baseline test sources. `EmulatorTapTest.kt` runs on the candidate after the timing and update checks. It builds both app and test APK pairs with the same local debug key. No release key is needed.

For a clean install check, build the candidate debug pair with `./gradlew :app:assembleDebug :app:assembleDebugAndroidTest` and run `python3 -B scripts/emulator_upgrade.py --disposable --serial emulator-5554 --smoke-api 26` or use `--smoke-api 36` on the corresponding image.

The local commands require an explicit emulator serial, a QEMU device reporting emulator hardware, and an empty Touch Grass installation history. They verify package identities, debug flags and APK signers before installing. They install only these two packages, force-stop Touch Grass between cold launches, and run two named test methods. They never clear app data, uninstall packages, change Android permission settings or run the separate grant helper. All fixtures skip ordinary test runs. Discard the AVD after use, including after a partial failure. Keep the report before removing the temporary baseline directory.

## What the upgrade checks

1. The baseline stores two modes, a private reminder, a Gentle focus preference, one paired sticker, an overnight schedule, onboarding and recovery settings, and three completed meadow sessions. All names, packages and tag values are synthetic.
2. Five cold launches preserve that state. The script checks it in another process before replacing the app and test APKs with `adb install -r -t`.
3. Five more cold launches preserve the same state on the candidate. The test reads the installed app's repositories and settings without reseeding. A skipped test, missing timing, incorrect activity or mismatched state fails the run.
4. The updated app opens **Tap check** from Home. Simulated sticker IDs exercise a different sticker, an unreadable scan, a rapid burst that counts once, activity recreation and three consecutive matches. The test finishes practice and verifies that the active modes, paired tags, schedule and meadow progress stayed unchanged in memory and in the saved configuration and statistics.
5. From NFC tags the test replaces the synthetic sticker, rotates the Activity between two reads, checks the 48 dp action targets, verifies persisted links, and restores the original sticker through the same UI. Repeated reads must leave the session off. The script requires proof of this round trip.

Any loss of state should block a release until investigated. A failed install or an unavailable emulator leaves the rehearsal unverified. Repeat on a fresh AVD. If the fixture starts failing after a deliberate schema change, verify the migration from the original stored data before updating the expected values. Avoid posting raw device logs, tag identifiers, serials or installed app lists.

## Session 50 on the hosted API 34 emulator

Only the GitHub-hosted API 34 job passes `--ci-session`. This runs **after** setup, the upgrade, all timing samples and the idle sticker round trip. It gives Touch Grass usage access, overlay permission and a battery exemption on that disposable emulator. If the image requires the accessibility service, the host enables only the app’s service and refuses to overwrite any other service. No hidden API policy change is needed.

Three separate invocations of `EmulatorSessionTest` require distinct target processes, explicit completion markers and the expected session counts. The host compares process IDs in memory, reporting only the number of distinct processes. A repeated or missing ID fails the job. Each instrumentation launch creates a fresh process, so the host avoids an additional package force-stop that can disrupt accessibility settings. The test checks real permissions before launch and before the tap. Only the category of missing access enters the error message.

1. The fixture increases the count from 3 to 49 and starts Study with a simulated sticker. It waits for the blocker service to report the expected rules. Cancelling a replacement must preserve the running session and its original pairing. The test then answers the recovery prompts using Compose’s test clock, confirms two reads of the new sticker and tests it without changing focus.
2. The host restarts the app process. The saved sticker, active mode, original start time and 49 sessions must survive. After the service confirms the active rules again, the test scrolls to the bottom of Home and ends the session with the new sticker. Two deliveries of that contact must earn only one completion. The confirmation must be visible without scrolling back, and the session card must show the fox discovery.
3. Another app process must retain 50 completions and the new pairing. The completion card must stay dismissed.

The host records only the outcomes in `session_50`. A simulated ID exercises the app from the Android handoff onward. Service confirmation uses the real app service with synthetic rules. No real third-party app or physical tag is involved, and the restarts exercise process death rather than a phone reboot.

## Reading the report

CI keeps an `upgrade.json` artifact for each API for seven days. In the API 34 update comparison each build reports five Android Activity Manager `TotalTime` values in milliseconds and their median. These measure cold launches of the seeded debug app with no special access granted. The first launch can include one-time work.

Each `rule_cycle_ns` sample is the mean time for one in-memory start/stop pair in a batch of 50 pairs on Android Runtime. The fixture warms up 100 pairs and reports nine batches and their median. It checks each decision and leaves stored focus state unchanged. Compare medians within the same run, then repeat large regressions on fresh AVDs. Shared runners and debug builds can be noisy.

The `tap_check` object reports simulated tag input, three matches, activity recreation and unchanged state. The host requires the UI test’s explicit completion marker after the final state checks. The test supplies ID bytes at the app’s handoff from Android, before formatting and routing. It exercises the installed app’s UI and leaves Android’s permission and hidden API settings untouched. Cold-launch and rule timings exclude this stage. After the test, the device draws the 365-session winter night scene to a reusable 720 × 328 software bitmap. The report includes nine `meadow_software_draw_ns` samples after 12 warmups and their median. These are isolated drawing times. Use [physical observations](device-observation.md) to check actual rendering and battery behavior.

This exercise allows same-version debug replacements. Follow the [release checklist](release.md) for version codes and same-signer release updates. Physical NFC detection, dispatch, service enforcement, haptics, real launch responsiveness, battery use and recovery after restarting the phone still require [dedicated device checks](../TESTS.md#physical-smoke-test).
