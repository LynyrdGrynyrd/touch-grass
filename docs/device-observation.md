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
