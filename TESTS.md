# Testing

Start with the [beta qualification checklist](docs/beta-qualification.md) for everyday checks, dedicated test phone scenarios, measurements and reasons to pause a rollout.

The [Android checks workflow](.github/workflows/android.yml) runs the following checks on pull requests, pushes to main and manual dispatch. Open the workflow run to download the test and lint reports. The instrumentation APK is compiled here. Run it separately on a test device.

```sh
bash scripts/verify.sh full
./gradlew -PtouchGrassUnsigned :app:assembleRelease
scripts/check-release.sh
```

Set `ANDROID_HOME` to the Android SDK directory before running these checks. Use `bash scripts/verify.sh quick` for the domain suite alone. See the [release checklist](docs/release.md) for signing and in-place updates.

## Android emulator rehearsal

Follow the [update runbook](docs/device-upgrade.md) for the separate Android 14 workflow. It installs two debug builds from source on a fresh emulator with synthetic settings. Run `python3 -B scripts/test_emulator_upgrade.py` to exercise the host checks without ADB. The timing samples cover cold launches and in-memory toggle rules. Measuring tap-to-enforcement latency still requires a phone and sticker.

## Escape rig

The [escape rig](.github/workflows/escape.yml) times how long a blocked app stays usable when someone tries to get around the blocker: reopening it, Recents, split screen, pop-up windows, chat heads, bubbles, picture-in-picture, the website version, a website left open below an address that never answers, clock changes, a restart, an app update, a crash of Touch Grass and another one soon after, Touch Grass's own screen just opening, and a window of another app or a system dialog lying on top, below which the blocked app is opened again. The button of the dialog has to take a touch all the same. If only the pop-up is left on the screen with focus off too, as on Android 8, what lies around it has to stay free of our cover instead of the allowed app. It also checks that allowed apps, calls and emergency calls still open, stay and take touches, also right after a blocked app or while a cover is up, and how long a cover lies over them. That includes the emergency button on the lock screen, both with and without a cover up when the phone was locked. Other checks look at what of a blocked app shows, and takes touches, behind the power menu and the notification shade. One more check goes home from behind a cover, with the home key and with a swipe, and times how long the blocked app shows once the cover starts to go. More checks time how long a blocked app's sound goes on, whether an allowed app's music plays through a block, and how much processor time it takes to leave a blocked app open for five minutes. It compares the current branch with an older commit and with the patches in `escape/builds`, each of which names its commit, on emulators from Android 8 to 17. Most of it runs on release builds. Debug builds have a table of their own. The job summary has the table. Each results artifact has the JSON, the raw frame log and a sheet of frames per run.

- `held` means that the longest use was at most 500 ms in every run, counting the upper end of the range. `escaped` means that the lower end was over 500 ms in at least one run. Anything between is `unclear`. The clock and restart routes go by the same limit. The table says separately whether blocking went on until the real end, without a gap of 4 s or longer. For a restart, a note under the table splits the use into before and after Android connected the accessibility service. Nothing can block earlier. Another column tells how long after its real end focus ended. Less than 0 means too early, and that time counts as use.
- `broke_allowed` means that the time held but an allowed app didn't stay usable, or a cover stayed up after the blocked app had gone, or a cover hid something else, such as that dialog, for over 500 ms. The rig knows where the blocked app sat from the run with focus off, and when it was open from the app's own log. Touch Grass's own screen isn't a cover, so the time in which it is open doesn't count. Nor does a cover while the screen is off, from the last picture after the sleep key to the wake key, if a new picture came within a second of that. The rule is the same for every build.
- A row is `broke_allowed` too if our HOME took away an allowed app, a dialer, a call or a system screen in one try, whatever the row times otherwise. That covers what was in front when the HOME came, and what had just been asked for and never came. One column has the number of tries. If the row is an escape as well, the table gives both and the totals below it count both. The power menu, the shade and the volume panel are windows and no screens, and Android doesn't log when they go, so the rig can't see a HOME that closes only one of them.
- The shade counts as open if the picture with focus off shows it, even if the app below has the focus. An update of Android 17 gives the app the focus back when the shade is opened again right after it was closed. A cover over the shade then breaks the row, also if the escape itself wasn't reproduced. `shade_later` opens it again after 300, 450 or 600 ms, by turns. The shade slides in at a different speed each time. So in the blocked app's own place a cover surely lies over it once the slowest run with focus off had it open, and at most once the fastest had. A row is `unclear` if the limit lies between the two. The recording goes on for 40 s after the second pull, since a cover there may never end.
- `still_heard` means that nothing was seen or touched for too long, but the blocked app's sound went on behind the block for over 5 s in at least one run. It only applies to an app that stops its sound when it is left, and it's a failure like `escaped`. A line under the table names each row in which every run was heard for longer than every run of the old build, even if that was under 5 s.
- `late_words` means that nothing else was wrong, but a cover said nothing for too long after a blocked app was opened and nothing else came: over 1.8 s in the median or over 3 s in one run. It counts until words come or our HOME takes the cover away, and the note says which of the two it was. A second row does the same without usage access, where no HOME goes out.
- One picture-in-picture route has sound. Its note and the JSON say how long after the app was left its small window was in sight and heard.
- A darkened, faded or see-through app counts as shown for as long as 15 % of its colour is left, and a cover for as long as 15 % of it is, or until the screen is black or has one colour that filled it with focus off too, like the window Android shows while an app starts, or a grey between that and the app. The table names the rows that are over the limit only because of this.
- Two routes open an app that keeps its own main thread busy for 2 s. It stands still then, so its still picture counts as use there, and a touch counts from when it was made.
- Nobody can use an app behind the navigation bar, so what shows there doesn't count. A separate column has the time with that strip included.
- For calls, emergency calls and other things nobody may lose, `broke_allowed` also means that one didn't open, didn't stay, took no touches, or lay under a cover for over 500 ms. Two columns have the details of every run. The rig only dials and answers made-up numbers. On the lock screen it types one digit and never calls. That row can't say `held` unless Android's log shows that the lock screen itself opened the dialer each time.
- A call or a dialer also fails if it comes up too late, from the ring or the request to its first picture: if the median is more than 250 ms later than with focus off, or if one run is more than 500 ms later than the slowest with focus off. To fail takes 3 runs with focus off. To say `held` takes 10, and a first picture in every run. Our cover over a call counts from that picture. The JSON has the time from the ring as well. After Answer is touched, it counts from when the call's own screen is there. In split screen that moment is a range, so the time is one too. The note also says when the button that ends the call came, with focus on and off, on Android 14 and newer, where the recording can show it. That has no limit.
- A lost call is `broke_allowed`, unless Android had already begun to answer it. The emulator's modem drops some of those on Android 16 and 17, with focus off too. Every such call is counted, and [calls.py](escape/calls.py) compares focus on and off over all calls of a build there, over the pop-up calls and over the calls with the phone locked, with a one-sided Fisher test. If one of the three has p < 0.05, those rows are `broke_allowed`. They only say `held` if none has and focus costs at most 10 percentage points more calls at the upper end of the 95 % interval. Until then a row's JSON says `unclear`. In these rows all calls with focus off come before those with focus on. In `call_turns` focus goes off and on between the calls, and its calls are judged on their own by the same rule. `call_at_home` does the same at the home screen, with no cover up, so the difference between the two is what a cover costs. If the call was in sight but something hid its button, and no cover of ours was there while the rig looked for it, the rig touched nothing. Such calls have a number of their own. With one of them a row can't say `held`, and with more than half it's `not_measured`. On a real phone no lost call is allowed.
- Five routes crash Touch Grass while its cover is up, once or twice, hang its main thread for 30 s or stop its whole process that long, with Android's crash dialogs on, as on any phone. Only traced builds can hang the main thread alone, so the others get the whole process stopped there too, and the note says so. The emergency dialer, the phone app and an allowed app open right after. None may lie under our cover for over 500 ms, and the blocked app, opened again at least 10 s later, has to be blocked.
- The update routes go from the old build to the one under test, with accessibility on. On API 26 and 29 they also end Touch Grass's process after the update, turn the accessibility service off and on, or restart the phone. The note under the table says whether the service may then read which windows are open, and for how long a cover showed.
- Recents opens 0.1, 0.3, 0.6 and 5 s after the blocked app. Only a card that keeps moving counts as use. The time in which our cover hid Recents starts where the run with focus off and the same delay showed it, and not before the app says that it was paused. Some Android versions never say so. If that leaves a range that crosses the limit, or if the row only holds because of the later start and fewer than 3 runs with focus off had that delay, it's `unclear`. It's `not_reproduced` if Recents didn't stay open in every run.
- Some routes change the whole phone: its phone app, navigation, clock, time zone or which way up it is. The rig puts that back and checks it before every run. If it can't, the row is `not_measured`. Before the big jobs, `phone_changed` changes all of them on each version, and the route after it has to find them put back.
- Something opened right after a block can lose the front to Touch Grass's HOME. Android logs each HOME, so two columns count the losses to the first one and to a later one apart. The `front` list in the JSON has the times. If an allowed app hasn't come 2 s after a script opened it, a `missing.log` beside the recording says what Android held at that moment.
- Two kinds of rows aim at the moment of a HOME itself. The `*_at_home` rows open something 4.4 to 6 s after a block, when some builds send the app Home. `emergency_dialer_at_sound` opens the emergency dialer while the HOME for a blocked app's new sound is due. Each run has how long after the request that HOME was sent, and with fewer than 10 runs in which it came within 250 ms the row is `not_measured`.
- A try doesn't count, and is done again up to two times, when the app never opened this way or the rig itself failed. One column counts these tries, and the JSON has each with its reason. If one with focus on showed a cover, a HOME of ours or use over 500 ms, or has no recording to rule that out, the row can't say `held`. Its recording is kept under a name with `dropped`.
- The way out of focus is a route as well: from the button on a cover through Recover access and its checks, with no touch lost and nothing of ours over Touch Grass's own screens for over 500 ms. Since a picture can't tell a cover from those screens, Android's list of windows does.
- `real_apps` opens YouTube, Chrome, Photos, Gmail and Maps, as far as the image has them and they open without an account, five times with their process closed and five times from memory. The rig doesn't know their colours, so the time without a cover is a range: at most from the app's first own drawing in Android's log, and at least while the picture shows what this app shows with focus off but its starting picture doesn't. If nothing tells the two apart, only the upper end is measured. Only package names, times, colours of some points and small frames are kept. Only an update of Android 17 logs that drawing.
- `side_by_side` is for a build with an id of its own, which `TOUCH_GRASS` has to name. The old build is on the phone first, with its focus over, and has to keep everything it saved.
- Where the cover of a blocked site lies over the address bar too, an address typed there must not reach the browser, and the tab that the cover offers has to lead to an allowed site.
- `not_measured` means that the emulator can't show this, for example because its power key opens no menu.
- `not_offered` means that this version of Android doesn't have what the route needs.
- Processor time of Touch Grass and Android's system_server stands in for battery use. Each build takes its turn five times: idle, with 2 app switches a minute and with a switch every 2 s. A build fails if each of its runs needs more than every run of the old one, and is `unclear` if only its median is higher. Less use in one situation doesn't make up for another. The same rule holds for a blocked app that is left open for five minutes, there also for the whole phone. One app keeps moving and another stands still, which tells the app's own use from the blocker's. The JSON also has the time of each kind of thread in system_server, and when HOME went out.
- `not_reproduced` means that the route didn't work with focus off either, or that the app never opened this way. It says nothing about the blocker. Use over 500 ms with focus on counts as `escaped` even then, except below the address that never answers.

An escape is a result, so it doesn't fail the job. The job fails only if the rig couldn't measure something. A few try jobs run first, and such a [fault](escape/faults.py) in one of them stops the rest, unless the route itself is still unproven.

[switches.py](escape/switches.py) moves between allowed apps, both dialers, Settings, Home, Recents, split screen, the shade and rotation at random while focus is on, and opens a blocked app in between. It counts a fault if an allowed app lay under a cover for over 500 ms, if it left the front or its small video window closed without the script asking for it, or if a cover or a HOME of Touch Grass kept it from coming. Some of it runs with focus off first, to see what Android does by itself. The result only counts if the same check finds faults once the blocked app is taken for an allowed one. Everything follows from a seed, so a stretch with a fault can be played again. `--total` adds up several rounds of the same code and refuses a mix. Only switches whose app had time to come count towards the total.

To run one group on a disposable emulator, which replaces Touch Grass and its data there:

```sh
./gradlew :app:assembleDebug :escape:targets:assembleDebug :escape:probe:assembleDebug
mkdir -p build/helpers && find escape -name '*-debug.apk' -exec cp {} build/helpers/ \;
python3 -B escape/run.py --serial emulator-5554 --apk app/build/outputs/apk/debug/app-debug.apk \
  --build new --commit "$(git rev-parse HEAD)" --image 34 --group split --helpers build/helpers --out build/escape
```

With `--clips` and a folder of results the rig only films the routes. It keeps a film if the use in it lies within that of the row's own tries, for every build alike. Otherwise it films again, up to two more times, and then there is none.

On Android 12 and newer the probe doesn't run as an accessibility service. On older versions it has to, so Android tracks windows there even with the blocker's own service off. Emulator times include software drawing. They can't replace a real phone.

## Physical smoke test

### New flows and measurement

- From NFC tags, replace a spare sticker, a shared unlock sticker with different limits, and a dedicated puck. Check mismatches, unreadable IDs, duplicate reads and cancellation. Verify the old mapping before saving. A running or paused linked mode requires the challenge. Start a schedule mid-review and check that the stale change is rejected. Finish with a separate, deliberate tap after lifting away.
- Inspect the week preview before and after skipping one overnight start and undoing it. Reboot before a skipped start. Check the next week, a timezone change, the repeated hour and a different schedule using the same mode. A manual start should still work.
- Start a 30-minute timer, a temporary NFC break and a schedule with an hour left, one at a time. For each, turn off automatic time, move the clock past the end, then back two hours, then return to automatic time. Repeat with Touch Grass swiped away, with another time zone and with a restart straight after the change. Time the session with a different clock. It should end after the real time that was left. Home, the notification, the widget and the blocking screen should agree. A schedule that already ran should not start again that day. One that has not started follows the new clock. Touch Grass cannot detect a clock changed while the phone is off if network time is unavailable, which includes every phone before Android 13.
- Try the five-minute timer on fresh installations with NFC enabled, disabled and unavailable. Pick a nonessential app. Check missing permissions, expiry, early recovery, 200% type and TalkBack. With a paired sticker, finish setup while another rule still applies and verify the guide names that rule.
- Preview 12, 13, 25, 50, 100 and 365 sessions by day and night. Check motion off, Battery Saver, the widget and a relaunch. Previewing or missing days must leave progress intact. Rehearse a milestone on test data and verify the discovery appears exactly once.
- Compare the same tasks using the [read-only rendering and whole-phone battery observations](docs/device-observation.md). Use dedicated devices. The emulator also samples the cost of drawing the winter night scene to a software bitmap. Its results cannot establish frame rate or battery consumption on real phones.

### Existing flows

- On first launch, open **Quick tour** and return to setup. Check an explanation with TalkBack, grant one permission and confirm the progress count changes. Finish setup from **All controls → Settings & Permissions**.
- Open **Tap check** from Home and from the pairing screen. Compare the reported location or suggested search path with the real phone. Hold one sticker in place and verify that a single tap counts once. Lift for a second between reads. Rotate after the first tap. Try a second sticker and check that the count restarts. Exit with the sticker lifted. Confirm practice never changes modes, statistics, pending unlocks or paired tags. Repeat during an active session.
- In **Try a 10-tap check**, start each tap separately and compare ten loose attempts with ten mounted. Hold the sticker, lift it, change IDs mid-run and manually mark a missed read. Rotate while waiting. Verify that a repeat never fills an extra slot, that the comparison uses the same reference sticker, and that Back clears the comparison. Review the first ordinary tap after a full second away.
- Start and stop a real puck with the phone warm and after a cold launch. In **Tap response**, compare the newest outcomes and both medians to observed confirmations. Try a second paired puck between echoes of the first. Force a permission interruption on a test phone. Verify that unconfirmed taps stay out of the medians, a scan here cannot change focus, and clearing the list affects neither sessions nor flowers. Record physical placement-to-feedback time separately.
- The Android 14 emulator workflow exercises practice after an upgrade with synthetic IDs at the Activity boundary. See [the runbook](docs/device-upgrade.md) for what that covers. Physical stickers are still required for reader, vibration and placement measurements.
- In **Meadow style**, try each season, preview day and night, then return to Home. Confirm that previewing full bloom never adds flowers. Check the same season on the blocking screen and launcher widget. The widget and its preview stay still.
- Save a **Bedtime** ritual with two sample apps and a private reminder, first without a schedule and then with a unique name and overnight hours. Save inside the current window and restart. Focus should stay off until the next start. Check both Modes and Schedules. Verify the reminder stays private on export.
- At 200% font size on a narrow phone, use TalkBack and a keyboard to explore permissions, the Info screen, practice taps, ritual app selection and the recovery challenge. Verify the timed response is visible and focusable, and that scrolling never hides Cancel.
- Start with NFC off. Check that pairing offers Android NFC settings. Turn NFC on and verify the scan prompt returns.
- Select one nonessential test app. Pair a bare sticker and verify the app still opens. Lift the phone for a second, tap to block, check the app, lift and tap to unblock. Repeat from the unlocked launcher.
- Follow **Try the tap**. Open the selected app from the guide. Check the blocking screen or the return to the launcher. Return to the guide, tap again and try the app after the stop is confirmed. Repeat on an unlocked cold start and with Android haptic feedback turned off.
- Check for a single haptic per confirmed transition on supported phones. Rotate the phone, switch away and return. Confirm the pulse never repeats. With animations disabled, the meadow should settle immediately. Confirm the first twelve completed puck sessions each add one flower, and the count survives a restart and a day off.
- Try an unrelated sticker during a session. Look for the correct sticker name and check that focus stays on. Open **Can’t find your puck?**, verify the affected modes and challenge duration, then cancel. Confirm all tags and modes are unchanged.
- While focus is on, check that the selected apps match your choice. Verify the counter advances after one minute. Check **Today** after a blocked attempt and confirm the count agrees with Stats.
- In overlay mode, choose **Go to home screen**. Reopen the blocked app and choose **Open Touch Grass**. Both buttons should leave the mode on. Repeat on a short screen with large text and confirm both buttons are reachable by scrolling.
- Set two modes that cover one test app. Confirm the overlay lists both causes, then stop one mode. Check that the remaining mode still appears with the correct end time or unlock instructions. Confirm that the recent app explanation disappears after locking the phone.
- Set a sample reminder in a strict mode. Verify it appears on the blocking screen and recent block card. Export JSON and YAML. Search both for the sample text and confirm it is absent. Restore on a separate test device and check that the reminder is absent there too.
- Enable **Gentle focus** on a selected-app block list. Try both the overlay and the recent block card after accessibility sends you home. Wait ten seconds without touching the final button. Check that access stays blocked until you choose **Open once**. Confirm only that app opens, and the mode stays on.
- Repeat with a different app, a lock, a rapid switch, a restart and a second strict mode covering the same app. Check that each ends the visit. Leave the app open for five minutes and verify blocking resumes. Repeat with a clock change. The wait and visit use elapsed time. With a timer running, the change can end a visit early but never extend it.
- Expand **Weekly reflection**, change weeks and return. Check the busiest day or tie against the chart. Check a week without attempts and use large text and TalkBack to read the prompt.
- Add **Your meadow** from Settings and from the launcher. Cancel one placement. Check manual instructions on launchers without pin support. Place the widget next to the original control widget, resize each, tap the meadow and verify the mode remains unchanged. Look for a confirmed status and a new flower after a completed session. No app name, reminder, sticker identifier or mode name should appear in the meadow widget.
- In **Stats**, tap today and check the app breakdown. Switch to last week and back. Confirm the same weekday is selected and future dates cannot be selected.
- Open an inactive mode in **Modes**, search for an app and select it. Check **Selected** after rotating the phone. Save, then check the app count and preview. Confirm an active mode cannot be edited.
- Let the screen time out while the blocker is visible. Unlock and repeat the app check. Turn off the mode and confirm the timer vanishes. Restart the app with the mode on and check the start time is preserved.
- Open **Schedules** from **All controls**. With only a puck mode, follow **Go to modes**, create a regular mode and press Back. Set a weekday schedule from 22:30 to 07:00, copy the times and adjust one day. Check the grouped times, next-day label and next transition after rotation. When Android restricts exact alarms, try **Open alarm settings** and return.
- In **NFC tags**, choose **Scan tag**, rotate and tap a paired sticker. Check the saved name, then **View tag**. Focus should stay unchanged until the next normal tap. Rename a separate sticker, check its break limit, then deselect it as a mode’s last tag and check the warning before saving. With NFC off, confirm you can still manage saved stickers.
- Keep a regular mode running and turn off the puck. Home should name the remaining mode. Follow it to **All controls**, open **Settings & Permissions**, expand the checklist and try **Test challenge**. Check that cancelling leaves protection unchanged. Repeat with large text and TalkBack.
- On a separate scheduled mode, take a temporary NFC break longer than the remaining schedule. Check the app remains accessible after both deadlines.
- Export a backup, preview it through Import config and cancel. Confirm the mode and tag counts and check that no session changed.
- If the phone supports split screen, change usage access in Settings beside Touch Grass, then return focus to the app. Verify the missing permission link appears after revocation and disappears after restoration.
- Add the widget at its smallest size. With TalkBack enabled, check the previous and next arrows, duration and gear. Confirm the duration prompt goes away when that mode is active.
- Check widget state and repeat the tap cycle after a same-signer update. Record the phone model, Android version and observed behavior without app lists or tag IDs.

## Running tests locally

The rest of this guide retains historical test-suite descriptions, counts and examples from earlier runs. They are not fresh execution results for the current public commit; individual suite counts and timings may differ. Record the commit, JDK/SDK, actual test counts and Lint results when running this revision.

```bash
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk   # AGP needs JDK 17+

./gradlew :domain:test              # pure Kotlin
./gradlew :app:testDebugUnitTest    # Robolectric
./gradlew test                      # both of the above
```

`./gradlew test` means `:domain:test` + `:app:testDebugUnitTest`, because the
release unit-test variant is switched off in `app/build.gradle.kts`. It has to
be: the Compose test manifest that supplies the `ComponentActivity` every
`createComposeRule` test launches into ships as `debugImplementation`, so a
Compose test in the release variant dies with *"Unable to resolve activity for
Intent … androidx.activity.ComponentActivity"*. Release unit tests would re-run
identical sources for no extra signal — minification does not apply to unit
tests — so the variant is disabled rather than worked around.

## Instrumented suite (real device)

**Use a dedicated test phone. The end-to-end tests replace the app’s modes, tags, schedules and preferences.** Keep the personal beta and its data on a separate phone. A configuration export cannot restore statistics or a running session.

### Read-only preflight

If the debug app and test runner are already installed, run the following check. Set `ANDROID_SERIAL` first if multiple devices are connected.

```bash
bash scripts/device-preflight.sh
```

This checks Android API 26+, the exact app and runner, NFC hardware, usage access, overlay permission, battery exemption and accessibility settings. It never launches the app, changes device settings or runs tests. A nonzero exit identifies a missing prerequisite or a setting ADB could not confirm. The check cannot verify the APK signer, whether both APKs came from the same build, real NFC dispatch or enforcement. Run `bash scripts/test-device-preflight.sh` to test the checker offline with simulated ADB responses.

### Installing and testing on a dedicated phone

Build both APKs together. A reinstall can reset grants, so use the instrumentation runner directly after setup. `./gradlew :app:connectedDebugAndroidTest` reinstalls the app for each run.

```bash
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
adb install -r -t app/build/outputs/apk/debug/app-debug.apk
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
bash scripts/device-preflight.sh --installed
```

The `--installed` check stops after verifying the SDK, app and runner. Set the app language to English for the screen text assertions. Keep the phone unlocked and awake, and enable NFC.

**The existing grant helper changes device settings.** It grants special app access, battery exemption, accessibility and notification permissions and changes the device-wide hidden API policy for [simulated NFC](#simulating-an-nfc-tap). Record the original policy and settings before using it. To test physical tags only, use the app’s normal permission setup and the [manual smoke test](#physical-smoke-test) instead.

```bash
adb shell settings get global hidden_api_policy
bash scripts/grant-test-permissions.sh
```

The helper runs the preflight again at the end. Once it passes, run the environment checks separately.

```bash
adb shell am instrument -w -e class com.andebugulin.nfcguard.EnvironmentTest \
  org.touchgrass.nfcguard.test/androidx.test.runner.AndroidJUnitRunner
```

Continue to the full suite if the environment checks report `OK`. The full run resets your configuration even if a later test fails.

```bash
adb shell am instrument -w \
  org.touchgrass.nfcguard.test/androidx.test.runner.AndroidJUnitRunner
```

After testing or an interrupted setup, restore the original device settings. If the policy originally read `null`, restore the default with `adb shell settings delete global hidden_api_policy`. If a value was already set, restore that exact value.

On Xiaomi/HyperOS `-t` matters (`adb install -r -t`); without it some builds
reject the test APK. Older HyperOS releases gate "Install via USB" behind a
Mi account and reject `pm install` with `INSTALL_FAILED_USER_RESTRICTED`, which
needs a manual tap per install.

First Robolectric run downloads `android-all` jars per API level (several
minutes, once). Cached runs are seconds. Add `--rerun-tasks` when results look
suspiciously `UP-TO-DATE`.

HTML reports: `domain/build/reports/tests/test/index.html`,
`app/build/reports/tests/testDebugUnitTest/index.html`.

## Historical coverage inventory

| Layer | LOC | Tool | Status |
|---|---|---|---|
| `:domain` — pure state math | 779 | JUnit | **covered** (78 tests) |
| `:app` data | 971 | Robolectric | **covered** (41 tests) |
| `:app` sync | 243 | Robolectric | **covered** (10 tests) |
| `:app` receiver | 474 | Robolectric | **covered** (10 tests) |
| `:app` service | 2,716 | Robolectric | **covered** (149 tests) |
| `:app` viewmodel | 473 | Robolectric | **covered** (18 tests) |
| `:app` Compose screens | 7,699 | Robolectric + Compose | **covered** (116 tests) |
| `:app` widget | 308 | Robolectric | **covered** (16 tests) |
| `:app` first-run showcase | 226 | Robolectric | **covered** (8 tests) |
| app end-to-end (nav, NFC, dialogs, emergency reset, tag caps, schedules) | — | instrumented | **covered** (64 tests) |
| device behaviour | — | instrumented | **covered** (22 tests) |

## `:domain` — pure state math

Plain JUnit, no Android. The Gradle boundary forbids Android imports, which is
what keeps these tests fast and deterministic.

| Suite | Tests | Covers |
|---|---|---|
| `NfcUnlockLogicTest` | 25 | `computePendingUnlock`, `applyUnlock`, `applyReactivation` |
| `ModeActivationLogicTest` | 16 | manual activate/deactivate, strict conflict rejection |
| `ScheduleTransitionsTest` | 15 | alarm-driven activation, permissive conflict skipping |
| `BlockDeciderTest` | 17 | critical-app / launcher / polarity decisions |
| `WindowPlanTest` | 46 | which part of the screen to cover, when to go Home and which picture-in-picture windows to close |
| `SiteRulesTest` | 25 | address text to host, which app a site belongs to, lookalike and shared hosts |
| `NfcUnlockFlowTest` | 5 | end-to-end unlock incl. the paused-timer round-trip |
| `ScheduleFlowTest` | 5 | end-to-end schedule start → end |

## `:app` data

| Suite | Tests | Covers |
|---|---|---|
| `AppStateRepositoryTest` | 11 | persistence, reload, no-op short-circuit, `updateWith`, corrupt-JSON fallback, legacy `nfcTagId` migration (incl. write-back) |
| `ConfigManagerTest` | 11 | JSON + YAML round-trips, block mode / tag links / per-tag limits, quotes and colons in names, **runtime state never exported** |
| `PermissionsTest` | 10 | usage-access probe across API 26/28/29/33/34 |
| `AppLoggerTest` | 9 | ordering, category tag, 1000-entry cap, oldest-dropped-first, report build across API levels |

## `:app` sync and receivers

`StateSyncerTest` (10) pins the arguments `BlockerService.start` receives,
since `StateSyncer` is the only place allowed to dispatch it: BLOCK/ALLOW
polarity, the app union across active modes, **ALLOW precedence without BLOCK
apps leaking into the allowlist**, keep-alive vs stop, alarm diffing, and
idempotence.

`ReceiversTest` (10) treats receivers as the thin adapters they are — that the
right action reaches the right transform and state actually changes. Timed
deactivate/reactivate, unknown and missing mode ids, watchdog revival and
self-chaining, boot restore, service-restart re-sync.

## `:app` service

| Suite | Tests | Covers |
|---|---|---|
| `PhonePackagesTest` | 3 | this phone's home screens, phone app and keyboard, and which apps a person installed |
| `WindowEnforcerTest` | 51 | live windows from accessibility: covers, Home, retries, calls, picture-in-picture, the lock screen and unnamed windows |
| `ForegroundAppDetectorTest` | 10 | which apps are in front from usage events, read only since the last check |
| `ForceCloseEnforcerTest` | 9 | when HOME is sent, the second it gets to take effect, and the proof that a second one needs |
| `BlockerServiceTickTest` | 48 | one check: how it looks, which enforcer acts, the allow path, gentle visits, a busy main thread, and the gates before it |
| `BlockerServiceLifecycleTest` | 16 | onCreate/onStartCommand/onDestroy, the notification, and the restart guard |
| `BlockerServiceScreenGateTest` | 5 | enforcement gated on interactive + unlocked |
| `ForegroundDetectorServiceTest` | 6 | accessibility reconnect restores blocking, and windows are watched only while something is blocked |
| `WebPagesTest` | 15 | from a made-up address to the cover: when an address is read, what keeps or ends a decision, and web apps on the Home screen |
| `AddressBarTest` | 19 | the site and toolbar strip in each browser, reading no other text. The view ids need checking on a phone |

`BlockerServiceLifecycleTest` covers the service's own lifecycle, which was
listed here as effectively untestable on the grounds that starting the service
kills the process. That is true of *instrumentation* — Android answers a late
`startForeground` with `ForegroundServiceDidNotStartInTimeException` and takes
the app down — but not of the JVM, where Robolectric drives the lifecycle
directly and no foreground-service deadline applies.

It pins the far end of the intent contract (`StateSyncerTest` asserts what is
sent; this asserts what is read), the notification the user actually sees
(active vs monitoring vs *paused* — an NFC unlock leaves a mode paused, not
off), that `START_STICKY` is returned so the system recreates the service, and
the restart-on-death guard in both directions: swiping the task away with a
mode active schedules the service back, and with nothing active it does not
resurrect itself.

### How a blocked app is found and stopped

With accessibility connected, `WindowEnforcer` reads the list of open windows,
asks `WindowPlanner` what to do, puts covers up and only then goes Home. All of
it happens in one step on the main thread, so HOME always answers what is on
screen now and an old event cannot throw anyone out of the next app. Window
events ask for a look at once. The 5-second check is a backstop. Android calls the
covers `TYPE_ACCESSIBILITY_OVERLAY`. It leaves the windows under them in the list.

HOME closes whatever is in front when it takes effect, and the window list can be half a second
behind. So a second HOME for the same app needs proof that the first one did not work: a second has
passed, usage events still have the app as the last one in front, no other app's window has reported
itself, and no call has started. If any of these is missing, the app stays covered in place. The same goes
after two HOMEs.

The blocking screen, the covers and the card are drawn without Android's render thread. On a busy
phone the main thread waited 5 to 8 seconds for it while a cover was up. The main thread now draws
the meadow itself and rests after each frame, so a slow phone shows fewer of them. After three
frames of more than 50 ms, less one for each quicker frame, it shows the finished picture for a minute.

A call screen or the emergency dialer takes the covers down with its own event, on the lock screen
too. Until the window list has it in front, half a second at most, nothing is covered or sent Home.
From Android 12 the covers also go when the phone rings or dials. They come back around the call
pop-up, or after 300 ms.

In split screen the phone app's own dialogs would show the blocked app next to it again and again.
So while the phone app is already in view and there is no call, they do this once in 10 seconds.
A call screen that follows such a dialog before Android reports the call keeps the cover over the
blocked half until then. Android 8 to 11 tell us nothing, so there it stays until the window list has the call.

In split screen nothing goes Home. Each blocked half is covered, and the divider and
the navigation bar stay free, so either one still ends it.

Android can list a window that is no longer on the screen. It also makes a
picture-in-picture window full size just before taking it away. So a blocked app that
hides the one with the focus is given half a second to come or go, and is then ignored
until it gets the focus itself. Time in which nothing has the focus does not count,
because an app that opens slowly looks like that. HOME is not repeated while another app has the focus, and not sent at all while the
person can see and use the home screen. A pop-up over it is covered where it is.
Android 9 and 10 list a free-floating window too far up and left, by the size of its shadow.
There the app is asked once per position where its window is.
Android can also leave out an allowed app while it moves to the front, and give the focus to
the app beside it. So a blocked app that shared the screen with one stays covered in place for
half a second. It goes Home at once if it grows, as when it takes over a split screen.

Android leaves every app out of its list while a system dialog or another app's floating
window takes all touches. When the list has had no app for 200 ms, usage events say which one
is in front. If that is a single blocked app, it goes Home and is covered around the listed
windows. Behind the notification shade, the power menu and the lock screen nothing is asked.

Starting a screen of ours can keep the main thread busy for seconds. If it has not answered
within 200 ms, the worker asks usage events and sends HOME itself, but only for a blocked app
that is alone in front. The look that comes too late does nothing, because Android still gives
it the old window list. For 5 seconds after our own screen starts, the worker checks every
200 ms, because window events wait for the main thread too.

`WebPages` finds the websites of blocked apps. While a browser is in view and the
rule could block a site, it reads the address bar on a background thread, at most
once every 200 ms, and the page below the bar is covered. A site never leads Home,
so another address can be typed. The last address belongs to its window: it survives
a hidden bar and goes away with the window. A web app installed by Chrome is blocked
like the app whose site it shows.

Without accessibility, `BlockerService` reads usage events every 200 ms and covers
the whole screen, or goes Home when an allowed app shares it.

Known limits:

- **A blocked app that HOME does not close stays open behind its cover.** Its sound can go on there.
- **With an allow list, nothing is covered over the lock screen.** An alarm, the
  camera or a call must never be hidden there, and an allow list cannot tell them
  from other apps. A block list does cover its apps there.
- **With an allow list, the floating windows of preinstalled apps stay open,** except
  those of apps in `SiteRules` such as Messenger. They can be an alarm, the assistant
  or a navigation control. Apps the person installed are covered.
- **A blocked chat head stays usable over the phone app.** Once covered it can no
  longer be dragged off the keypad or the answer button.
- **Without accessibility, picture-in-picture is not seen.** Neither are websites,
  chat heads or the exact halves of a split screen.
- **With an allow list, a site stays open when none of its apps is installed.** So
  removing the app opens its website. A block list covers the site either way.
- **Only the address bars in `AddressBar` are read.** Any other browser can show a
  blocked site. Tor Browser is listed with Firefox's view ids, which nobody has
  checked in Tor itself.
- **A floating window that fills the screen is never covered.** It can be an alarm. If it
  takes all touches and lets a blocked app show through, the app goes Home below it. Windows
  made for Android 7 or older can ignore that, and the app stays visible but out of reach.
- **A window that never says whose it is can be the notification shade.** If one fills the
  screen and hides every app from the list, nothing below it is blocked. It is asked ten times
  within a second and then every 5 seconds. Any window that opens while focus is on says so
  itself, so this concerns only one that was already open when accessibility connected.
- **After two quick kills, blocking can be off for about 10 seconds.** Android then waits 30
  minutes before it restarts the service, and drops our broadcasts, the 15-minute check
  included. So for the first 2.5 minutes an alarm that starts the service itself is kept 5 to
  10 seconds ahead. Without exact-alarm access it can come much later.
- **While the main thread is stuck, covers stay as they are.** Only that thread can put one
  up or take one down. Until it is free, split screens, pop-ups, picture-in-picture and
  websites are not covered, and a focus session that starts then is not known yet.
- **Below such a window, a split screen stays as it is.** Usage events name both apps but
  not their places.
- **A web app is recognized only while it opens.** If its page was already open when
  accessibility connected, or a browser not built from Chrome shows it, its site is
  not known.

`BlockerServiceTickTest` covers one check of the monitoring loop. The plan is
`WindowPlanner`'s and each enforcer is covered alone. What only lives here is
which of them acts, chosen on every check from `ForegroundDetectorService`. Exactly
one may act: overlay and accessibility race badly, and on Samsung the overlay's
appearance kills the accessibility service. When nothing is blocked *both*
`onAllowed` hooks fire, so whichever enforcer is not in charge can still clean up
after itself.

Three mechanics worth knowing before writing anything similar:

- **Stop the real loop first.** `onStartCommand` starts it, and its checks race the
  ones a test drives. The `service()` helper cancels the loop's jobs.
- **Windows are read and covered on `Dispatchers.Main`.** A paused looper cannot
  drain that while the test thread is blocked. The `tick` helper runs the check on a
  worker while the test thread idles the main looper, with a five-second deadline.
- **Robolectric knows no window regions.** `openWindow()` in `Fixtures.kt` sets one
  through reflection on API 30+.

`ForceCloseEnforcer` was previously listed as device-only ("needs a device test
that can observe the launcher coming forward"). Observing the launcher is not
necessary: the HOME **intent** is the observable, and with
`ForegroundDetectorService.isRunning` forced false the accessibility path is
skipped and the documented Intent fallback runs deterministically.

What stays device-only is whether accessibility's `goHome()` actually moves the
launcher on a given OEM build.

## `:app` widget

`GuardianWidgetTest` (16). Robolectric's `ShadowAppWidgetManager` inflates the
real `RemoteViews`, so rendered text can be read back, and the buttons are plain
broadcasts, so `onReceive` can be called directly — no device needed.

Covers every render state (no modes, inactive, active, active-and-timed,
conflicting polarity, stackable same-polarity), mode and duration cycling
including wrap-around in both directions, activation as a *manual* activation,
timed activation, conflict refusal, clearing a pending NFC reactivation,
`onDeleted` forgetting per-widget prefs, and a stale selection index being
clamped rather than crashing when modes are deleted in the app.

The action strings are duplicated in the test on purpose. They are private to
the provider but they are also a *published contract* — baked into
`PendingIntent`s that live in the launcher's process and survive app upgrades.
Pinning the literals means renaming one breaks the test, which is the point:
already-placed widgets would silently stop working.

## `:app` viewmodel and UI

`GuardianViewModelTest` (19) covers what is not mere delegation: the
safe-regime flag and challenge duration that deliberately live outside
`AppState` (so a config import cannot weaken the safety gate), the raise-only
floor and the separate (longer) starting default, import replace vs merge,
orphan tag cleanup, tag↔mode linking, and the NFC unlock round-trip.

| Suite | Tests | Covers |
|---|---|---|
| `SettingsDialogTest` | 15 | permission rows, the anti-bypass toggle and its gate, blocking method, data section |
| `ModesScreenTest` | 13 | empty state, listing, both polarities, active badge, delete dialog (incl. naming affected schedules), activation dialog |
| `UnlockDurationDialogTest` | 7 | uncapped unlock paths, multi-mode selection, the last mode not being deselectable |
| `NfcTagsScreenTest` | 8 | empty state, listing, unlinked-tag notice, delete dialog |
| `OnboardingFlowTest` | 19 | the tour, the safety page, the accessibility promise in every language, and the permissions page — above all that a row reports the permission rather than the fact a button was pressed |
| `SchedulesScreenTest` | 5 | "create modes first" gate, creation once a mode exists, listing |
| `ConfigFileTransferTest` | 10 | export/import file I/O and the YAML-vs-JSON heuristic |
| `LogViewerDialogTest` | 6 | the event log behind a bug report, and the share hand-off |
| `InfoScreenTest` | 5 | renders offline, both enforcement explanations, bug-report entry |
| `ModeEditorScreenTest` | 16 | the app picker — search, selection, critical-app filtering — and both polarities |
| `SafeRegimeChallengeDialogTest` | 4 | never completes early, giving up cancels rather than satisfies |
| `HomeScreenTest` | 3 | renders empty, with modes, with an active mode |

### Selecting nodes: tags for identity, text for wording

`TestTags` (in `app/src/main/.../ui/TestTags.kt`) gives the nodes tests drive a
stable handle, shared by production and both test source sets so a rename fails
to compile rather than at runtime.

It exists because this UI is unusually hostile to text selectors: names,
permission titles and status messages all render `.uppercase()`; several actions
carry two labels depending on state ("CREATE MODE" empty vs "+ NEW MODE" in a
list); and a dialog's button label usually also exists on the screen behind it.
That last one does not fail loudly — picking the wrong CANCEL dismisses the
wrong dialog and the test fails somewhere else entirely.

Tags are applied to **identity and interaction targets only**. Wording stays on
text, because that is what those assertions are actually about:

```kotlin
compose.onNodeWithTag(TestTags.Modes.delete("m1")).performClick()   // which button
assertVisible("A mode with this name already exists")               // what it says
```

Adopting them immediately exposed two latent bugs in tests that had been
passing: one navigated to Modes while already on Modes (the old selector tapped
the screen's own "MODES" heading, which did nothing), and one picked an app by
label while tapping by package. Both had been green.

Four Compose gotchas this codebase hits, all encoded in the suites:

- **Names render `.uppercase()`.** Assert `"DEEP WORK"`, not `"Deep Work"`.
- **Below-the-fold content in a `LazyColumn` is not composed.** Reach it with
  `onNode(hasScrollAction()).performScrollToNode(hasText(...))`.
- **`HomeScreen` runs endless `LaunchedEffect` loops** (2s permission refresh,
  30s poll), so the auto-advancing clock never reaches idle. Set
  `compose.mainClock.autoAdvance = false` and advance by frame.
- **A dialog's button label is usually also on the screen behind it** — the mode
  card's own DELETE sits under the delete dialog's DELETE. Scope the match with
  `hasAnyAncestor(isDialog())` rather than guessing at node order.

### A dialog with a text field cannot be tested under Robolectric

This is the one real boundary in the JVM UI suite, and it is worth knowing
before you spend an afternoon on it.

A Compose dialog containing an `OutlinedTextField` **never reaches idle** under
Robolectric. Composition spins until Espresso gives up after 60 seconds with
`AppNotIdleException: Compose did not get idle after ~450000 attempts`. It is
not the clock, so `mainClock.autoAdvance = false` does not help; and it is not
the app, since an otherwise identical dialog with the text field removed is
fine in the same graphics mode. It reproduces in a ten-line test with a
hand-written `AlertDialog`, in both `NATIVE` and `LEGACY` graphics.

So every branch that needs typing — the mode create dialog, the tag register
and rename dialogs, and the unlock dialog's *capped* paths (a cap opens the
dialog on the timed option, which renders the HOURS/MINUTES fields) — is
covered on a real device in `DialogFlowsEndToEndTest`, where it all works. The
delete and activation dialogs have no text field, so they stayed on the JVM.

A future alternative: the unlock dialog's limit arithmetic (resolve the
effective limit across selected modes, clamp the typed duration) is pure logic
living in a composable. Extracting it into `:domain` would make the app's most
safety-critical rules testable in milliseconds. That is a production refactor,
not a test change, so it has not been done here.

### Monitoring and Home

`FocusMonitoringTest` uses a virtual clock to check that the worker sleeps while idle, wakes on a signal, handles edits to timers and follows overnight schedules. `BlockerServiceScreenGateTest` checks screen and lock state. For a battery comparison, use the same device, screen brightness, Android build, permissions and test duration for both versions. Compare idle, active with screen off, and active with screen on separately. Record the duration and Android battery usage for each run. JVM tests alone cannot quantify battery savings.

`ClockGuardTest` runs sessions against a simulated phone while its clock, time zone and power change. `ClockChangeTest` covers the receivers, alarms and storage. Neither proves that a phone delivers the time broadcasts.

`PuckDashboardTest` covers the Home actions, a narrow screen with enlarged text, allow lists, permission repair and an invalid puck. `PuckStatusTest` covers NFC availability. The split-screen test changes usage access while another window has focus. These tests run in Robolectric. Verify tag dispatch with a real sticker.

`BlockerServiceLifecycleTest` exercises foreground startup on Android API 26, 29, 33 and 34. The older Robolectric profiles need an explicit grant for AndroidX’s app-specific receiver permission. The [APK check](scripts/check-release.sh) verifies that the merged release manifest defines and requests this permission.

## Instrumented suite (historical inventory)

Split in two: the end-to-end suites that drive the real app through its own
entry point, and the device-behaviour suites that answer what the JVM cannot.

| Suite | Tests | Covers |
|---|---|---|
| `DialogFlowsEndToEndTest` | 20 | every dialog branch that needs typing — unlock caps, tag naming, the challenge-duration floor |
| `EmergencyResetEndToEndTest` | 10 | the lost-tag escape hatch and the challenge that gates it |
| `ScheduleEditorEndToEndTest` | 22 | building and editing a schedule, per-day times, and the gate on active edits |
| `TagLimitEndToEndTest` | 11 | where per-tag unlock caps are *set*, and that they bind at unlock |
| `TagLinkingEndToEndTest` | 8 | the three screens that write `Mode.nfcTagIds` — the mode editor, the tag card's LINK MODES, and a schedule's TAGS shortcut |
| `DeviceBehaviourTest` | 8 | live `UsageStatsManager` detection, real accessibility binding, a covered window staying in the window list, the #13 gate against real `PowerManager`/`KeyguardManager`, real SharedPreferences persistence |
| `EnvironmentTest` | 7 | preflight — every grant the suite needs, each failure naming its own `adb` fix |
| `NfcToggleEndToEndTest` | 1 | Simulated tap on cold launch and a second tap to stop |
| `NfcTapEndToEndTest` | 6 | simulated taps: register, unlock, wrong tag, cold start |
| `AppNavigationEndToEndTest` | 5 | navigation, Back semantics, first-run onboarding, create/activate persistence |
| `OnboardingEndToEndTest` | 3 | Permission rows, recreation during setup and persistence after completion |
| `PuckSetupEndToEndTest` | 1 | App selection, recreation during pairing and a simulated tap cycle |
| `OverlayEnforcerInstrumentedTest` | 4 | a real `TYPE_APPLICATION_OVERLAY` window: show, hide, double-block idempotence, teardown |
| `MockNfcTagProbeTest` | 3 | that a `Tag` really can be fabricated on this device |

The whole run takes around 8 minutes. Keep it that way: no test should sit
through wall-clock waits. See the note on the attention challenge below for the
one case where that was tempting.

### The emergency reset — the only flow that can switch blocking off

`EmergencyResetEndToEndTest` covers the lost-tag escape hatch, which had no
coverage at all when it was written: the only mention of it anywhere in the
suites was a first-run tip (since removed).

The flow is now one screen — outcome stated, tags ticked, button naming its own
effect — with the challenge *after* confirmation rather than before it, so the
user knows what they are waiting for. The branch that matters is `HomeScreen`'s
decision on confirm: challenge when modes are active, straight through when
none are. Both halves are pinned, along with the stricter property that the
gate does **not** consult
`safe_regime_enabled`: that setting lives outside `AppState` so an imported
config cannot weaken the safety challenge, and a gate a toggle could switch off
would undo that. Every abort path (cancel the warning, give up the challenge,
cancel tag selection, confirm with nothing selected) is asserted to leave modes
active and tags intact.

**Actually passing the challenge is deliberately not automated.** It is a
90-second attention gate — 15 seconds of waiting, then a 5-second window to
press, repeatedly — and it cannot be shortened from a test. The duration floor
is raise-only, and the countdown runs on *real* time: `mainClock.advanceTimeBy`
drives recomposition but not the dialog's `delay()`, so pausing Compose's clock
only freezes the countdown instead of fast-forwarding it. A test that presses
through it added ~100 seconds to every run for a single assertion, and was
removed. The gate itself — required, skipped, given up, and nothing changing on
any of those paths — is covered above in milliseconds.

### Where unlock caps are set

`TagLimitEndToEndTest` covers `TagLimitConfigDialog`, closing an asymmetry: the
suite pinned that a cap is *enforced* at unlock time, but nothing covered the
screen that writes `tagUnlockLimits`, because the enforcement tests seed the map
directly. A bug storing the wrong key or number would have sailed through.

It covers the round-trip (set 30 minutes, read back "0H 30M", reopen prefilled),
clearing a cap back to permanent, cancel keeping the old value, the `ANY`
wildcard storing under its literal key, and the "NO PERMANENT UNLOCK" guard that
fires when *every* selected tag is capped — including that backing out of that
warning writes nothing. The last test joins both ends: a cap typed into the
editor is the cap the unlock dialog honours after a tag tap.

### Config export and import

`ConfigFileTransferTest` covers the file I/O above `ConfigManager`: writing the
chosen document, reading one back, and the heuristic that decides whether a file
is YAML or JSON — misroute that and a valid backup reports as corrupt. It also
pins that a corrupt file costs the user nothing, and that neither format is
applied until they pick MERGE or REPLACE.

Reaching the launchers needs no production change:
`rememberLauncherForActivityResult` resolves `LocalActivityResultRegistryOwner`,
so the test supplies a registry that records the launch and hands back a URI on
demand, with Robolectric's ContentResolver backing that URI with an in-memory
stream. Two things are required to make it work, both easy to lose an afternoon
to: the callbacks write Compose state from *outside* the composition, so
`Snapshot.sendApplyNotifications()` is needed before advancing frames or nothing
recomposes (the bytes land, but no dialog and no message ever appear); and the
status message renders `.uppercase()` like everything else.

### The settings sheet and the permission flow

`SettingsDialogTest` covers the sheet on the JVM — it holds no text field of its
own, only `ChallengeDurationDialog` does, so that one dialog is covered on
device in `DialogFlowsEndToEndTest` (a value under the floor is *refused*, not
silently coerced; the floor itself is reachable) and everything else runs in
milliseconds.

The gate here is a third variant, and all three are now pinned side by side:

| Action | Gated when |
|---|---|
| Emergency reset | `activeModes.isNotEmpty()` — ignores the toggle |
| Schedule edit/delete | `safeRegimeEnabled && activeModes.isNotEmpty()` |
| Switching the toggle off | `activeModes.isNotEmpty()` |

First-run setup is covered from both sides. `OnboardingFlowTest` runs the whole
flow on the JVM against shadowed permission state; `OnboardingEndToEndTest`
checks permission rows on the device, activity recreation and persistence after completion.

The property worth naming is *permission state is read, never assumed*. The
previous flow was a chain of dialogs that fired `startActivity` and advanced
its queue in the same breath: it moved on before the system screen appeared,
never re-checked, and could mark setup complete with nothing granted. Rows now
derive from `Permissions` and re-probe on `ON_RESUME`, and a test pins that
tapping GRANT alone does not turn a row green. This is the neighbourhood issue
#12 lived in.

Note that `ChallengeDurationDialog`'s row sits *outside* the
`if (safeRegimeEnabled)` block, so it stays configurable with protection off.
That is pinned as current behaviour rather than asserted as correct.

### Schedules, and two gates that differ on purpose

`ScheduleEditorEndToEndTest` covers `ScheduleEditorDialog`: that a schedule
assembled in the UI reaches the repository with the right days and links, that
all three of name, day and linked mode are required (a schedule linked to
nothing would fire and do nothing), duplicate names, day toggling, and delete
with its confirmation.

It also pins the challenge on editing or deleting a schedule *while a mode is
active* — and deliberately pins that this gate reads `safeRegimeEnabled`, where
the emergency reset's does not. The asymmetry is intentional: the emergency
reset is the last way back in when a tag is lost, so its gate is
unconditional. Both directions are asserted so neither is "harmonised" into the
other by accident.

The clock picker the editor opens is covered on the JVM instead — see
`ModernTimePickerDialogTest`, which is where the tap and rounding fix in
`ClockFace` is pinned.

### Simulating an NFC tap

The Android NFC stack delivers a discovery intent with an `android.nfc.Tag`.
`MockNfcTag` provides a sample tag so instrumentation can exercise hex
encoding, scan routing, the unlock dialog and persistence. Registration tests
use `launchWithTagReader()` to show the scanner on emulators without NFC.
This substitutes the reader status for that screen on that activity only.
Physical tap detection and launcher dispatch still need a phone and sticker.

Three things make it work:

- **There is no public way to build a `Tag`.** No public constructor; the only
  factory is the `@hide` `Tag.createMockTag`. Its signature has changed across
  platform versions (Android 14 added a trailing `long` cookie), so
  `MockNfcTag` matches parameters **by type at runtime** instead of pinning one
  release.
- **The hidden-API blocklist hides it from reflection entirely** — on API 35
  `Tag::class.java.declaredMethods` does not even list `createMockTag` until
  `adb shell settings put global hidden_api_policy 1`. That is why
  `MockNfcTagProbeTest` exists and why the suites `Assume` on
  `MockNfcTag.isSupported()`: without the policy the tests skip loudly instead
  of passing vacuously.
- **Two delivery paths, both covered.** A tap on the already-open app goes to
  `onNewIntent`; a tap that wakes the app from cold goes through `onCreate`.
  `tapNfcTagFromColdStart` uses a genuine `ActivityScenario.launch(intent)`, so
  AMS delivery is exercised for real. The warm path calls `onNewIntent`
  directly — see the teardown note below for why.

What is still **not** covered: the radio itself and `enableForegroundDispatch`.
Those belong to the platform.

### The end-to-end harness

`GuardianHarness` and `Robots.kt` in `app/src/androidTest/.../harness/`
seed a known state, launch `MainActivity` and drive the real app.
`ControlNavigationTest` also exercises the Compose routes on the JVM.
It checks navigation after recreation, opening the permissions checklist,
and how inspection and ordinary NFC taps interact. Back returns to the
previous screen, which depends on where the user opened the current one.

Robots use `TestTags` for actions and visible text for content checks.
Scroll off-screen list items into view before interacting with them.
Scope ambiguous dialog controls to the dialog.

Four things learned the hard way here, all encoded in the harness:

- **Click the node that owns the click action, not the label.** A label matches
  *two* nodes: the clickable container (whose merged semantics include the
  label) and the inner `Text`. `onFirst()` can land on the `Text`, and the tap
  is then silently swallowed — the test reports success while nothing happened.
  The unlock dialog's mode rows behaved exactly that way. `Robot.click` prefers
  `matcher and hasClickAction()`.
- **Never let `ActivityScenario.close()` drive teardown.** It works through
  `InstrumentationActivityInvoker`, whose helper Activity is hosted in the
  *test* package's own process. Once the app is in front, that process goes
  cached and the system reaps it (`lowmemorykiller … adj=900`, confirmed in
  logcat on this Xiaomi). `close()` then blocks for its full 45-second timeout
  waiting for a DESTROYED it can no longer cause — every test failed in
  teardown with a perfectly healthy body, and the suite took 230s instead of 7s.
  `GuardianHarness.close` calls `finish()` in-process and waits on the
  lifecycle monitor.
- **Do not seed an *active* mode.** `StateSyncer` would start `BlockerService`
  while the app is in the background, and Android answers the late
  `startForeground` with `ForegroundServiceDidNotStartInTimeException`, taking
  the whole process down. Seed **config** only and activate through the UI,
  which is a legal foreground start and what a user does anyway.
- **Wait for background loads explicitly.** `waitForIdle` knows nothing about a
  coroutine on `Dispatchers.IO`, so the mode editor's app picker is briefly
  settled *and* empty. `Robot.waitFor` waits for the node.
- **Never wait with `Thread.sleep`.** A Compose test rule drives the clock that
  composed `delay(...)` loops tick on, and that clock only advances while the
  test framework is pumping. Sleeping on the test thread freezes them: the
  safe-regime countdown sat at 1:30 on screen for the whole test, which looks
  exactly like an app-side race and is not one — the same dialog ticks
  correctly when the app is driven by hand with `adb shell input`. Use
  `compose.waitUntil`, which keeps the framework pumping.
- **Scroll on *displayed*, never on present.** A `verticalScroll` column
  composes every child, so "does this node exist?" is always true and a
  scroll-before-tap that asks it never scrolls — the tap then lands off-screen
  and silently does nothing, which reads as a dead button. (A `LazyColumn`
  hides this, because its off-screen rows really are absent.) `Robot.scrollTo`
  checks `assertIsDisplayed` instead.
- **Assert on displayed, with a wait.** A dialog animates in, so its buttons are
  composed a frame or two before they are on screen, and `waitForIdle` can
  return inside that window. `Robot.assertVisible` waits for display.
- **Rebuild *both* APKs.** `assembleDebugAndroidTest` does not rebuild
  `app-debug.apk`, so installing only the test APK runs new tests against the
  old app — which looks like a mass of mysterious failures. Always
  `./gradlew :app:assembleDebug :app:assembleDebugAndroidTest`.

State is seeded through `AppStateRepository.update`, not by nulling the
singleton as the Robolectric fixtures do: instrumentation shares a process with
the app, so it is the *same* singleton the running Activity observes. Resetting
it would leave two repositories writing one prefs file and the Activity holding
the dead one.

The picker's app list comes from the app's own `loadInstalledApps`, so the tests
do not assume Chrome is installed and stay in step with critical-app filtering.

### Device-behaviour notes

- **Keep the main thread free while testing overlays.** The instrumentation
  thread dispatches the overlay call to Main. UI Automator then waits for
  the Touch Grass button to appear and disappear in the real window. A normal
  return from `block()` alone can hide an Android window permission failure.
- **Starting `BlockerService` from an instrumentation context kills the app**,
  as above. There is deliberately no instrumented test that starts the service;
  its Intent contract is asserted by `StateSyncerTest` instead.

Accessibility assertions use `Assume` rather than `assertTrue`: `am instrument`
restarts the target process and the system rebinds an AccessibilityService on
its own schedule, so those tests skip instead of failing when the rebind has
not landed.

## Regression tests tied to real issues

Each production bug now has a test that fails without its fix.

| Issue | Test | Reproduces |
|---|---|---|
| [#12](https://github.com/Andebugulin/nfcGuard/issues/12) Galaxy S8 crash | `PermissionsTest`, `AppLoggerTest`, `AppNavigationEndToEndTest` | `unsafeCheckOpNoThrow` is API 29+; on API 26/28 it raised `NoSuchMethodError`, which `catch (Exception)` does not catch. The e2e test walks the whole tour and asserts it reaches Home, which is the handoff that crashed |
| [#13](https://github.com/Andebugulin/nfcGuard/issues/13) app opens on unlock | `BlockerServiceScreenGateTest` | screen-off detection fell back to "last used app", so the overlay appeared over the lock screen |
| [#10](https://github.com/Andebugulin/nfcGuard/issues/10) force-stop bypass | `ForegroundDetectorServiceTest` | force-stop kills alarms and broadcasts; the rebound accessibility service is the only recovery hook |

## Multi-SDK testing

The single highest-value technique here, and the direct lesson from #12.

```kotlin
@Config(sdk = [26, 28, 29, 33, 34])
fun `reports granted when the op is allowed, on every supported API level`()
```

Robolectric loads the real `android-all` jar for each SDK, so a method that
does not exist on API 28 genuinely is absent — the same `NoSuchMethodError` a
Galaxy S8 user hit. `minSdk = 26` and `targetSdk = 36` span ten API levels that
cannot be checked by hand.

**Any code touching a version-gated API should carry a multi-SDK `@Config`.**

Robolectric 4.15 supports up to SDK 35, so `app/src/test/resources/robolectric.properties`
pins the default to 34. Tests that care declare their own range.

## Gaps

Not covered, in rough priority order:

1. **Accessibility on each phone.** Automated tests feed `WindowEnforcer` made-up
   window lists for split screen, pop-ups, bubbles, picture-in-picture and the lock
   screen. Which windows a real phone lists, how fast its events arrive and whether
   a picture-in-picture window closes when asked need checking on each Android build.
2. **The system share sheet.** `FileProvider` hand-off for bug reports and
   config export — the app's side is covered, the chooser itself is not.
3. **The monitoring loop's timing.** `FocusMonitoringTest` covers waits and wakes on a
   virtual clock. How long a blocked app stays visible on a phone is not covered.
4. **The NFC radio and `enableForegroundDispatch`.** Everything downstream of
   the intent is covered; the radio is the platform's.

Manual device checks that no suite replaces: a real tag tap against a real
radio, force-closing a blocked app with accessibility on, and the widget on an
actual launcher.

## Adding tests

- Pure logic with no Android types → `:domain`, plain JUnit. Prefer this.
- Anything touching `Context`, prefs, alarms, services → `:app`, Robolectric.
- Anything that needs typing into a dialog, the real Activity, or a simulated
  NFC tap → `:app` `androidTest`, via `GuardianHarness` and the robots.
- Domain builders (`mode()`, `schedule()`, `tag()`, `emptyState()`) live in
  `app/src/testShared/java/.../testing/Builders.kt`, wired into **both** the
  `test` and `androidTest` source sets in `app/build.gradle.kts`. Robolectric-only
  helpers stay in `app/src/test/java/.../testing/Fixtures.kt`, because
  Robolectric is not on the instrumented classpath.
- Call `resetAppStateRepository()` in `@Before` for Robolectric tests — it is a
  process-wide singleton and would otherwise leak a dead `Context`. Do **not**
  do this in instrumented tests; seed through the repository instead.
- Call `grantOverlayPermission()` whenever a path reaches
  `BlockerService.start`; it early-returns without it.
- Use `setDetectorState("isRunning", …)` to pose as accessibility being bound
  or not; the field is `private set`.
- Name tests as sentences describing the behaviour, not the method.

## Candidate 37 changes

Use the [field scorecard](docs/phone-pilot.html) and [safety checklist](docs/beta-qualification.md) for each new build. With Node 18+, Playwright and Chromium already installed, run `node scripts/test_phone_pilot.cjs` for the optional offline form checks. Set `CHROMIUM_BIN` if using a system Chromium. These checks never use a phone.

- On a supported Galaxy with no Android antenna points, compare the dashed suggestion with a real sticker. On a phone with points, check that Android takes precedence. Test the generic sweep on an unknown device. Compare both mounting orders, including unreadable and different IDs in round one.
- Exercise both the blocking screen and recent card. Try one, two and five minutes. Stay focused at second nine and after the countdown. Check that no visit starts. Approve once, keep the app visible until expiry and try again. Expect a fresh pause. Repeat at 200% text and with TalkBack.
- On a test phone that permits changes to exact alarm access, grant access during a pending schedule and timed break. Observe one transition each. After a genuine revocation stops monitoring, restore the grant with focus still active. Verify the blocker returns without waiting for the watchdog. Restore access during a live Gentle visit separately and verify the visit survives. Test denial, process restart and overdue catch-up separately. Mark unavailable controls as untested. On Samsung, check the sleeping apps link and the App info fallback. Confirm help alone never changes the permission count.
- On Android 14+, confirm that Home returns you to the launcher and reopening the test app is blocked. The app can still appear in Recents. Check the updated explanation in the installed language.

## Candidate 37 phone pilot

Record separate results for each phone, OS version, launcher, build code and case. Use a dedicated phone and nonessential test apps. Record totals locally. Leave identifiers, package names and screenshots with personal data out of shared reports.

- With Accessibility connected, open a blocked nonessential app. Look for a cover at once, HOME, then one **App blocked** card on the home screen and a single lock animation. Reopen the app while the card is up. The same card should stay and play its lock again. The launcher must respond immediately. Check the default 2.8-second timeout, Android’s extended reading time, a rapid switch to an allowed app, locking, stopping focus and disconnecting Accessibility. Look for a text fallback if the device rejects the card. Check that the card and fallback reveal no app, mode, tag or reminder.
- With Accessibility connected, put a blocked test app in split screen, a pop-up window, a bubble and picture-in-picture, and open one over the lock screen. Check that only its own area is covered, the allowed app next to it stays usable and picture-in-picture closes. Reopen a blocked app ten times quickly. Place and receive a call during each.
- Repeat with Gentle focus. Check **App paused**, then open Touch Grass and verify the visit still requires a deliberate pause. Add an overlapping strict mode and check that the visit invitation disappears. With Accessibility off, confirm the same lock animation on the full blocking panel, its working buttons and a still closed lock with motion off.
- Watch the meadow for 20 seconds on Home, setup, first tap, the empty screens for modes, schedules, stickers and stats, Meadow style, Discovery journal, transfer review, the finish card and a blocked test app. Look for a steady breeze across the eight-second loop at normal speed. Check for a single ripple per change. Reopening Home should never replay a tap.
- Scroll the art fully out of view and back. Cover the app, lock the phone, then return. Check for stopped drawing while hidden and a breeze without a new ripple on return. Check the overlay with a long block explanation and 200% text. The screen should time out normally.
- Toggle **Animate the meadow**, Battery Saver and Android’s animator duration scale individually. With motion disabled, verify an immediate change of light after a confirmed tap, readable milestone text, a still blocking screen and no replay when re-enabled.

- Run 20 complete start → block → stop → reopen cycles on each of three phone families, including a Pixel, Samsung and a third vendor. Split the 20 evenly by loose or mounted sticker and case on or off. Include cold and warm starts. Count every attempt, missed read, duplicate, wrong sticker, unreadable result and unexpected state. Time detection separately from a confirmed service start. Verify actual enforcement and restored access independently.
- With Return to Home off and on, start from the launcher and from Touch Grass Home. Only a fresh confirmed start on the ordinary Home route may send you to the launcher. Touch the screen during the pause to stay. Check TalkBack, 200% text, small screens, rotation, reduced motion, Battery Saver and revoked access.
- Scroll to the bottom of Home at 200% text and end the last active mode. The confirmation should be visible immediately. Scroll down to Done and rotate. Check that your position is preserved. Repeat with summaries disabled and check the brief confirmation.
- In a separate trial, leave or lock the phone immediately after the stop tap, before confirmation. Check actual app access and Tap response on return. A confirmed session should count once, without a delayed card, haptic or launcher exit. Verify the next tap works normally.
- End session five with summaries on. Check the white hare greeting, one hop and no replay on rotation. Repeat with reduced motion and TalkBack. On a second test profile with summaries off, check the greeting in the banner. A visit at 22 should have no new greeting.
- Set a non-English app language. Test the sticker replacement prompts, verification, cancellation, active mode check, break limits and the final practice tap. Check an unlinked spare as well. Confirm the saved summary describes what already moved.
- Enter a short code, a wrong check digit and a letter in Move your meadow. Verify that the field keeps focus and TalkBack identifies each error. Paste a valid code with full-width digits and nonbreaking spaces. For equal and older counts, Edit code should retain the draft and Done should clear it. Verify the count and history are unchanged.
- At 49 completed puck sessions, start, cancel a replacement, then replace the lost sticker during focus. A test read must leave the session active. Reboot, unlock Android, end with the new sticker and look for exactly one fox at 50. Repeat the launch and verify the count. Check a paused mode separately. Review restores of older backups with Merge and Replace and confirm that the current links are selected by default. Repeat a meadow transfer and verify the higher count wins.
- Test shared overnight schedules and one skipped start across restart. Check a same-signer update with existing data. Complete the [rendering and battery comparison](docs/device-observation.md). Watch five new users try to complete a cycle from permissions ready through restored access. Record elapsed time and where help was needed.
- Stop distribution on any lockout, unintended unlock, lost configuration, lost progress or false confirmation. Investigate misses separately. No physical results are implied by the emulator jobs or this plan.

## Android image comparisons

`VisualBaselineTest` uses native Robolectric graphics at API 34. It draws four deterministic meadow scenes and renders the two tap settings, then compares each image with the reviewed PNG in `app/src/test/resources/visual`. More than 0.5% of pixels changing by over 16 in any RGB channel fails the test. The same class checks that the 50th-session card remains usable at 200% text on a short screen.

```sh
./gradlew :app:testDebugUnitTest --tests '*VisualBaselineTest'
```

Inspect the actual renders in `app/build/reports/visual` or in the Android reports artifact. For intentional design changes, review each affected image at full size, copy just the approved files into the reference directory and rerun the tests. Reference images are never rewritten by the test.
