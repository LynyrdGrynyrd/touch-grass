# Rehearse a Touch Grass update

The [emulator workflow](../.github/workflows/emulator.yml) checks whether a seeded installation survives an in-place debug update, then exercises Tap check on the updated app. It runs independently of the main Android checks when a PR changes the app or domain sources, module build files, rehearsal scripts, workflow or either instrumentation fixture. Once the workflow is on the default branch, use **Actions → Emulator upgrade rehearsal → Run workflow** to check another branch.

## Run locally

Use a **new, disposable Android Virtual Device** with no account, personal data or previous installation. Boot and unlock it on the primary user. CI uses Android 14 (API 34), Google APIs, x86_64. Set `ANDROID_HOME` to an SDK with platform-tools, build-tools 35.0.0 and platform 36. Use JDK 21, Python 3.9+ and a Git checkout containing `93dbc3d`. Run from the repository root and substitute your emulator serial below.

```sh
python3 -B scripts/test_emulator_upgrade.py
baseline="$(mktemp -d)/baseline"
bash scripts/build-emulator-upgrade.sh "$baseline"
python3 -B scripts/emulator_upgrade.py --disposable --serial emulator-5554 \
  --baseline "$baseline" > "$baseline/upgrade.json"
cat "$baseline/upgrade.json"
```

The first command uses simulated SDK responses and runs without a device. The builder extracts `93dbc3db060baba126690528b7e9cd2a3b19f833` and copies only `EmulatorUpgradeTest.kt` into the baseline test sources. `EmulatorTapTest.kt` runs on the candidate after the timing and update checks. It builds both app and test APK pairs with the same local debug key. No release key is needed.

The runner requires an explicit emulator serial, a QEMU device reporting emulator hardware, and an empty Touch Grass installation history. It verifies package identities, debug flags and APK signers before installing. It installs only these two packages, force-stops Touch Grass between cold launches, and runs two named test methods. It never clears app data, uninstalls packages, changes Android permission settings or runs the separate grant helper. Both fixtures skip ordinary test runs. Discard the AVD after use, including after a partial failure. Keep the report before removing the temporary baseline directory.

## What a passing run proves

1. The baseline stores two modes, a private reminder, a Gentle focus preference, one paired sticker, an overnight schedule, onboarding and recovery settings, and three completed meadow sessions. All names, packages and tag values are synthetic.
2. Five cold launches preserve that state. The script checks it in another process before replacing the app and test APKs with `adb install -r -t`.
3. Five more cold launches preserve the same state on the candidate. The test reads the installed app's repositories and settings without reseeding. A skipped test, missing timing, incorrect activity or mismatched state fails the run.
4. The updated app opens **Tap check** from Home. Simulated sticker IDs exercise a different sticker, an unreadable scan, a rapid burst that counts once, activity recreation and three consecutive matches. The test finishes practice and verifies that the active modes, paired tags, schedule and meadow progress stayed unchanged in memory and in the saved configuration and statistics.

5. From NFC tags the test replaces the synthetic sticker, rotates the Activity between two reads, checks the 48 dp action targets, verifies persisted links, and restores the original sticker through the same UI. Repeated reads must leave the session off. The script requires proof of this round trip.

Any loss of state should block a release until investigated. A failed install or an unavailable emulator leaves the rehearsal unverified. Repeat on a fresh AVD. If the fixture starts failing after a deliberate schema change, verify the migration from the original stored data before updating the expected values. Avoid posting raw device logs, tag identifiers, serials or installed app lists.

## Reading the report

CI keeps `upgrade.json` for seven days in the run's artifact. Each build reports five Android Activity Manager `TotalTime` values in milliseconds and their median. These measure cold launches of the seeded debug app with no special access granted. The first launch can include one-time work.

Each `rule_cycle_ns` sample is the mean time for one in-memory start/stop pair in a batch of 50 pairs on Android Runtime. The fixture warms up 100 pairs and reports nine batches and their median. It checks each decision and leaves stored focus state unchanged. Compare medians within the same run, then repeat large regressions on fresh AVDs. Shared runners and debug builds can be noisy.

The `tap_check` object reports simulated tag input, three matches, activity recreation and unchanged state. The host requires the UI test’s explicit completion marker after the final state checks. The test supplies ID bytes at the app’s handoff from Android, before formatting and routing. It exercises the installed app’s UI and leaves Android’s permission and hidden API settings untouched. Cold-launch and rule timings exclude this stage. After the test, the device draws the 365-session winter night scene to a reusable 720 × 328 software bitmap. The report includes nine `meadow_software_draw_ns` samples after 12 warmups and their median. These are isolated drawing times. Use [physical observations](device-observation.md) to check actual rendering and battery behavior.

This exercise allows same-version debug replacements. Follow the [release checklist](release.md) for version codes and same-signer release updates. Physical NFC detection, dispatch, service enforcement, haptics, real launch responsiveness, battery use and recovery after restarting the phone still require [dedicated device checks](../TESTS.md#physical-smoke-test).
