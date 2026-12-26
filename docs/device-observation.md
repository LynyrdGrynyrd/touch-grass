# Observe rendering and battery use on a test phone

Use the [observation script](../scripts/observe_device.py) with a dedicated Android phone you control. It reads Touch Grass frame counts and whole-phone battery readings at the start and end of a period. The script sleeps between snapshots. It does not open apps, change device settings, grant permissions, reset counters or send a report anywhere.

## Compare the same task twice

Use Python 3.9 or newer and Android Platform Tools with `adb` on your path. Install the build and open Touch Grass before starting. Select your authorized test phone using the `ANDROID_SERIAL` environment variable. The following command reads it without adding its value to the shell history. The first test uses simulated responses and needs no phone.

```bash
python3 -B scripts/test_observe_device.py
read -r -s -p 'Test phone serial ' ANDROID_SERIAL
export ANDROID_SERIAL
python3 -B scripts/observe_device.py --dedicated-device --scenario meadow --seconds 120 > meadow-before.json
```

Repeat after the update using a different output file, such as `meadow-after.json`. The script prints a start cue on stderr and the summary on stdout. A scenario is a label for the test you perform. The script never drives the phone. Use a fresh output filename each time. If the command fails or is cancelled, discard the incomplete file.

| Scenario | What to do |
| --- | --- |
| `meadow` | Open Meadow style first. At the cue, repeat the same day and night preview changes on both builds for two minutes. Keep the same season, motion and display settings. |
| `idle` | Leave focus off with the screen locked for an hour or longer. |
| `focus-screen-off` | Repeat the idle run with the same test mode active. Compare runs of equal length. |
| `focus-screen-on` | Keep the same mode active and the same unblocked screen visible, at fixed brightness. Avoid screen timeout or discard the run. |

For battery observations use an already authorized, unplugged test setup. Many USB connections supply power. Keep charging disconnected for the entire period, as only the endpoints are checked. Match phone, Android version, build type, battery range, brightness, background activity, connection, temperature and Battery Saver. Repeat each condition several times. An ADB connection and the two snapshots themselves can affect idle measurements. If the connection drops, no result is inferred.

## Read the report

- `app_rendering` subtracts the package's cumulative `dumpsys gfxinfo` counters for rendered and janky frames. A small sample is noisy. Jank classification varies by Android version. The calculation excludes percentiles because subtracting cumulative percentiles cannot yield an interval percentile. A restarted process, changed statistics window, missing fields or inconsistent counters produces a status instead. With no new frames the rate is null.
- `whole_phone_battery` reports the level decrease in percentage points and, when available, charge decrease in microampere-hours from `dumpsys battery`. This includes the screen, radios and other apps. It cannot attribute consumption to Touch Grass. A zero change can reflect a coarse gauge. Varying charge levels, simulated states, plugged-in measurements and missing vendor fields can make readings unusable. Discard any run in which charging, a restart, or simulated readings might have affected the result.
- `elapsed_seconds` uses the host's monotonic clock and includes the final snapshot. Scope is limited to app rendering and whole-phone battery. NFC radio detection, tap latency and haptics require the [physical smoke test](../TESTS.md#physical-smoke-test).

The only other reads are connection status and the path of the installed Touch Grass package. Device and process identifiers, app window names and raw command output stay out of the summary. Keep the JSON locally, inspect it before sharing and never post raw ADB output.

## Compare repeated runs locally

Collect equal batches before and after an update. Use a separate file for every run, with at least two runs per build and preferably three or more. Keep the phone unplugged throughout. Verify the phone, OS, scenario, build type, display settings, temperature and other conditions yourself before passing `--matched-conditions`. Reports omit device identity, settings and mid-run charging history, so the tool cannot verify these facts.

```bash
python3 -B scripts/test_compare_observations.py
python3 -B scripts/compare_observations.py --matched-conditions \
  --before meadow-before-1.json meadow-before-2.json meadow-before-3.json \
  --after meadow-after-1.json meadow-after-2.json meadow-after-3.json
```

The [comparison script](../scripts/compare_observations.py) uses only local files. It prints aggregate JSON without input paths or raw report fields. It rejects repeated files, mixed scenarios, unequal batch sizes, durations differing by more than 5% of the shortest run, invalid counters, missing charge data and unconfirmed discharge. If any run is unusable, repeat it under matched conditions. No samples are silently dropped.

- Each build’s charge estimate is the median of individual runs’ whole-phone charge drop in microampere-hours divided by elapsed hours. A two-minute sample is especially sensitive to rounding. Prefer hour-long idle and screen-off comparisons for battery observations.
- The `meadow` scenario also reports median janky-frame percentage from each run’s counts. Every meadow run needs at least one rendered frame. Other scenarios compare charge alone because Touch Grass may render no frames while another app is visible or the screen is off.
- Each `change` is the after median minus the before median. A change from 5% janky frames to 3% is −2 percentage points. A comparison describes that test phone under those conditions. It cannot isolate the app’s battery use or establish a performance improvement across devices.
