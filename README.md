<div align="center">
<img src="assets/touch-grass-mark.svg" width="120" alt="Touch Grass logo"/>
<h1>Touch Grass</h1>
<p><strong>Tap a real-world NFC tag to take back your attention.</strong></p>
</div>

Touch Grass is an open-source, local-first Android focus app. Pair an ordinary NFC sticker or a DIY puck, pick distracting apps, tap to start a focus session, and tap the same puck again to stop it. No proprietary NFC hardware, subscription, account, or service required.

![A confirmed tap, the app being blocked and a completed session](assets/touch-grass-taps.png)

*Android screens with sample data. [See setup, modes and weekly activity.](assets/touch-grass-flow.png)*

This is an independent modified version of [nfcGuard](https://github.com/Andebugulin/nfcGuard), based on [v1.3.4](https://github.com/Andebugulin/nfcGuard/releases/tag/v1.3.4) at commit `8305f5e9187617a24357cc798b30293c00823170`. Thank you to Andrei Gulin and the original contributors. The [original MIT license](LICENSE) and [upstream README](UPSTREAM.md) are retained. Touch Grass is not affiliated with nfcGuard or Brick.

## What it does

- Pair a registered NFC tag to an unscheduled focus mode and toggle it with the same tag.
- Choose which apps to block and keep essential apps available.
- See the active puck, elapsed time and today’s blocked attempts on Home.
- Keep your configuration on the device and export a private backup. Touch Grass has no Internet permission.

## After a tap

In **All controls → Settings & Permissions → After a tap**, turn on **Return to Home** to go back to the Android launcher shortly after a confirmed start from Touch Grass Home. It starts off. Touch the screen to stay. Setup, errors, TalkBack touch exploration and an extended Android action timeout keep the app visible. An accepted start means the service confirmed the active rules. Always check the target app when setting up a phone.

**Session summary** brings the confirmed stop into view even if you scrolled down Home. It shows elapsed time and, when available, blocked attempts after your last mode ends by puck. No app names appear in the totals. A restart can leave the attempt count unavailable. Turn summaries off to keep just the brief tap message.

Leaving the app dismisses the summary. If confirmation arrives while the app is in the background, the session still counts and the card stays dismissed.

![A completed session, earned discoveries and settings with a backup conflict](assets/touch-grass-journal.png)

*Sample Android components. The right panel combines the tap preferences with the review shown when importing an older backup.*

## Take your meadow with you

Open **Meadow style → Discovery journal** and tap a discovery to revisit it by day or night. Switching the light leaves your session count and Home screen unchanged. A white hare makes its first visit at five completed sessions. Look for a little hop on the summary if motion is enabled. The hare visits again without repeating the greeting. Visit in the morning for dew and at dusk for fireflies.

Choose **Move your meadow** on both phones. Enter the old phone’s code on the new phone, including any leading zeros. Pasted spaces and local decimal digits are fine. Check the preview and confirm. If this phone is already as far along, choose **Done** to return to the journal or **Edit code** to make a correction. The code represents only a session count with check digits. The larger count wins. Configuration, sticker pairings, reminders and history stay separate.

## Beyond twelve flowers

Every completed puck session counts. At 13 sessions, mushrooms sprout. At 25, a creek winds through the grass. A fox arrives at 50 and a lantern bridge at 100. At 365, look for a rainbow by day and the northern lights at night. There’s no streak to keep. Open **All controls → Settings & Permissions → Meadow style** and use the arrows to preview each stage, including the night sky. A preview leaves your progress unchanged.

<details>
<summary>Watch all seven scenes, drawn by the app</summary>

![From twelve wildflowers to a sleeping fox under the northern lights](assets/touch-grass-growth.webp)

This preview steps through sample session counts, seasons and lighting. In the app, the breeze continues while the meadow is in view. Watch for butterflies by day and fireflies at night. The ripple and the hare’s first hop each play once.

</details>

## Replace a lost or damaged sticker

Open **All controls → NFC tags → Replace sticker** on the old sticker’s card. You only need the new sticker. Leave the old one in the list, including during recovery.

1. Review the name, linked modes and break limits. Complete the recovery check if a linked mode is active or paused. Focus stays in its current state.
2. Tap an unused sticker, lift away for a full second and wait for **Tap the new sticker now** before tapping again. If the IDs differ, start over with one sticker. You can cancel without changing the pairing.
3. Choose **Use new sticker**. After **Done**, wait a full second away from the sticker before the next tap. The old sticker loses its dedicated links. Modes that accept any sticker still do so.

![Review a sticker, verify two matching reads and confirm the replacement](assets/touch-grass-swap.png)

Before leaving the replacement screen, **Test my new sticker** lets you verify the saved pairing without starting or stopping focus. Lift the phone away for a second before this test and again after choosing Done.

![A saved sticker, a private test and a successful match](assets/touch-grass-replacement-test.png)

## Make it yours

![Spring meadow preview, a practice NFC tap and four focus rituals](assets/touch-grass-alive.png)

- **Find the best tap spot** on Home opens **Tap check**. Try a bare sticker before mounting it. On supported Android 14+ phones the diagram uses the reader position Android reports, with the screen facing you. Without those coordinates, some Galaxy S22–S25 phones show a dashed area based on Samsung’s guides. Treat it as a starting point. Other phones show a suggested search path. Lift away for a second between reads. Three matching reads help identify a reliable spot. While this screen is open you can practice without pairing, changing focus or recording a session. Lift the sticker before leaving.
- **Try a 10-tap check** lets you compare the same sticker loose and mounted. Start each attempt, then tap. If Android stays silent, lift your phone and choose **No response**. Advice considers both rounds. If only the mount is weaker, try a spacer or an on-metal sticker and repeat. Your comparison clears when you leave the test.
- **Tap response** shows the latest 20 puck requests in memory. The medians cover confirmed starts and stops from Android delivery to service confirmation. They exclude the time it takes to find a sticker. You can clear the list at any time.

![A practice attempt, a placement comparison and Tap response with sample data](assets/touch-grass-field.png)

- **Modes → Start from a ritual** offers Work, Study, Family and Bedtime. Choose your apps and edit the reminder. Hours are optional. A new schedule starts at its next start time, even if you save it midway through today’s window. A ritual creates a regular mode. Set up a puck separately for two-way tap control.
- **All controls → Settings & Permissions → Meadow style** lets you preview day and night in full bloom without earning flowers or changing focus. Choose a season or follow the Northern Hemisphere calendar. The blocking screen shares the breeze. The launcher widget and its preview show a still of the same season. Turn off **Animate the meadow** for a still scene throughout the app. Battery Saver and disabled system animations also stop the motion.

<details>
<summary>Watch the meadow change through all four seasons</summary>

![Daylight, butterflies, falling leaves, snow and fireflies over four seasonal meadows](assets/touch-grass-seasons.webp)

A silent montage drawn with the Android renderer. The transitions between seasons are for this preview.

</details>

If blocking stops after locking your phone, open **Settings & Permissions → System settings** and expand the screen-off help. It offers steps for your phone. Check the result with a nonessential app before relying on a schedule.

## Plan the week

In **Schedules → Week ahead**, look for overnight windows, open-ended blocks and overlapping schedules. **Skip next start** lets you review a specific date and skip that automatic start. Undo before the start time if plans change. It leaves the recurring schedule intact. A running or paused session keeps its protections. Skips follow the phone’s local calendar and stay out of configuration exports.

![Meadow milestones, overlapping schedules and the five-minute trial with sample data](assets/touch-grass-wild.png)

## Try your first focus session

On a fresh setup, with or without an NFC reader, choose **Try five minutes without a sticker**. Pick one nonessential app, check permissions and exact alarm access, and review the timer before starting. With NFC enabled, any sticker can open the unlock options. A timed break pauses the countdown. The regular Quick focus mode remains available afterward. The trial earns no puck session.

For the sticker experience, use Android 8 or later, a phone with NFC, and a tag with a stable ID. Test the bare sticker before mounting it. Metal and magnets can interfere with scanning.

1. [Build and install the debug APK](#build-from-source). Open Touch Grass. **Quick tour** explains how the puck works. Check the permission count and use the info buttons to see why each permission is needed. You can explore first and finish setup later in **All controls → Settings & Permissions**.
2. Grant the required permissions and choose **Set up my puck**. Pick one nonessential app you can easily test. Keep your launcher, phone and messaging apps available.
3. Choose **Continue to pairing**. If NFC is off, use **Open NFC settings**, enable NFC and return. Hold the sticker against the back of your unlocked phone. Pairing leaves focus off.
4. At **Try the tap**, lift the phone away for at least a second, then tap again. After **Focus is on** appears, try the suggested app. Look for the blocking screen or a return to the launcher. Come back to Touch Grass and tap again. Reopen the app to verify that access returned. **Done** leaves the guide without changing focus.
5. Repeat from the unlocked Android home screen. If the tag works only inside Touch Grass, check which app Android opens for that tag.

[See the optional first-tap guide.](assets/touch-grass-trial.png)

## Read your Home screen

- **Focus is on** appears once the blocker reports the current rules and required permissions are available. **Focus requested** means the app is still waiting for confirmation. Tap **Review missing permissions** if it appears.
- A confirmed tap gives a short Android haptic when the app is in the foreground and system settings allow it. The first twelve confirmed puck sessions you finish with a tap each add a flower. Later milestones add scenery and wildlife. Taking a day off keeps every discovery. Progress is a local count outside your configuration backup.
- The timer shows elapsed time since you activated the mode, including time the screen was off. Sessions started before this update may have no timer until the next tap cycle. If several pucks are active, Home shows the most recently started one with a known start time.
- Tap the app count to see what this mode blocks or allows. If other modes are active, Home lists them by name. Tap the list for details in **All controls**.
- Tap **Today** for statistics across all modes. The seven bars run from six days ago to today. Empty days have a short, dim mark.
- Use **All controls** for schedules, tags, settings, and **Recover access**. A toggle mode needs one dedicated registered tag, unlimited unlock and no schedule. Regular modes can still use temporary unlocks.

If you lose your sticker, choose **Can’t find your puck?** under the active puck or **All controls → Recover access**. Review the modes that will turn off and the challenge duration. Leave the tag list unchecked to keep every sticker. Cancelling the challenge keeps the original choices.

When Accessibility sends you Home, a lock closes over your meadow. The **App blocked** card disappears after a few seconds. Open Touch Grass to see the reason. If you return to Stats or Modes, choose **Why was that blocked?** or **Review a short visit** without losing your place. **App paused** means a short visit may be available through Gentle focus. The card accepts no taps. Android’s text message is the fallback if the card cannot be shown. Turning off **Animate the meadow** leaves a still lock.

With Accessibility on, blocking a popular app such as Instagram or YouTube also covers its website in Chrome and browsers built from it, Samsung Internet, Firefox, Opera, Yandex and DuckDuckGo. Touch Grass sees which app windows are open. In a browser it also reads the address bar and checks which of the browser's own screens is showing. It never stores or sends this.

When the full blocking screen appears, it lists the modes that apply and shows the end time or puck name when available. If several modes cover the same app, ending just one may leave it blocked. You can review the recent block in Touch Grass while it still applies. The recent app reference is kept in memory and cleared on lock.

When the blocking overlay appears, **Go to home screen** takes you to the Android launcher and **Open Touch Grass** brings you back to the app to scan your tag. Both actions keep focus on.

Foreground app checks pause while the screen is off or no modes are active. Android alarms still handle scheduled work. The blocking overlay respects the screen timeout.

## Set up a routine

![Schedules with an overnight routine, NFC tag actions and Settings](assets/touch-grass-routines.png)

*Android screens rendered with sample data. The Desk puck starts and ends Study time. The Nightstand sticker gives a break of up to ten minutes during Wind down.*

- **All controls → Schedules** shows the next start or end, including overnight sessions. Choose a regular mode, select days, set a time and use **Copy to all selected days** to repeat it. Adjust individual days as needed. Leaving the end time off keeps focus on until you unlock it. Puck modes start with a tap and stay separate from schedules.
- **All controls → NFC tags** shows what each tap will do. Choose **Scan tag** before tapping an unfamiliar sticker to identify it without changing focus. **View tag** jumps to its card. Use **Link modes** to change what an ordinary sticker unlocks. Set break limits in the mode editor.
- **All controls → Settings & Permissions** shows your blocking method, permission status, protection options and backup counts. Expand **Permissions** to check access or use **Test challenge** to try the timer. **Review missing permissions** on Home opens the checklist directly.

Back returns to the previous screen. If you open Modes from Schedules to create your first mode, Back brings you straight to Schedules.

## Pause before opening an app

![A private reminder in the editor, a gentle block and a weekly reflection](assets/touch-grass-gentle.png)

Open **Modes**, edit an inactive mode and expand **When an app is blocked**. You can write a reminder of up to 120 characters, such as “I want to finish this chapter.” The reminder appears on the blocking screen and in the recent block card. It stays on this phone.

Blocking is strict by default. In a **Block** mode, turn on **Gentle focus** to offer a short visit to a blocked app.

1. Choose **1, 2 or 5 minutes** on the blocking screen, then **Pause for 10 seconds**. If accessibility sends you to the launcher, open Touch Grass and use the recent block card.
2. Choose **Stay focused** at any time during or after the pause. **Open once** becomes available after ten seconds. Waiting by itself leaves the block in place.
3. The chosen time starts when you approve the visit. Leaving the app, locking your phone or changing the active rules ends the visit early. The next visit defaults to five minutes. The mode stays on. Use your sticker as usual to end a puck session.

A strict mode covering the same app prevents visits. **Allow only** modes always stay strict. A visit needs a fresh pause each time. As with other blocks, Android can take a moment to report an app switch.

## Review modes and activity

- In **Modes**, tap the app count to see what a mode blocks or allows. To change an inactive mode, tap its pencil and use **Selected** to review your choices. You can remove entries marked **Unavailable on this phone**.
- In **Stats**, tap a day to see which apps you tried to open, along with tag unlocks and recoveries. Tap **Last week** to see the same weekday. Comparisons use the same days of both weeks, so on Friday you’re comparing Monday through Friday.
- Tap **Weekly reflection** under the chart for a question about the selected week. It uses local counts and never asks you to record an answer.
- Choose **Show all** to expand the lists for a single day or the week. Activity stays on the phone.

## Use the Android widgets

**Your meadow** shows your focus status, flowers and latest meadow discoveries. Tap it to open Touch Grass. It never changes your modes. In **All controls → Settings & Permissions**, scroll to **Home screen widget** and choose **Add to Home screen**. If your launcher handles placement manually, touch and hold a blank spot on the Home screen and look for **Widgets → Touch Grass → Your meadow**.

[Preview the widget in Settings.](assets/touch-grass-meadows.png)

For **mode controls**, add the original Touch Grass widget from your launcher’s widget picker. Move between modes with the arrows. When a mode is available, tap its duration to cycle through the options and choose **Activate**. The gear opens Touch Grass. Screen readers can announce the arrows and duration control. The smallest widget has room for two lines of status text at the default font size.

## Back up your setup

In **All controls → Settings & Permissions → Export config**, save a JSON or YAML file somewhere private. It contains app and tag identifiers. Check that **Import config** shows the expected counts, then cancel the dialog to leave your setup untouched. Do this before switching signing keys or uninstalling.

- Backups include the Gentle focus choice. Private reminders stay on the original phone when the restored mode has the same ID and name. Deleting a mode removes its reminder.
- If the same mode has different sticker assignments, limits or tap behavior, review the differences. **Keep my current stickers** starts checked for both import choices. This applies to matching modes only. Replace still drops modes absent from the backup.
- **Merge** adds new items and updates items with matching IDs.
- **Replace** overwrites your modes, tags and schedules and clears the current session. Backups do not include running timers or statistics.

If Touch Grass cannot read earlier settings or progress, **Keep both** preserves the original on your phone and saves new changes separately. Review [local recovery](docs/privacy.md#unreadable-local-data) before replacing either original.

## What Touch Grass can’t prevent

- Force-stopping Touch Grass ends blocking.
- Uninstalling Touch Grass ends blocking.
- In safe mode, Android doesn’t run downloaded apps, so nothing is blocked.
- With Accessibility off, websites aren’t blocked and some apps may stay open.
- On Android 17, Advanced Protection turns Accessibility off for Touch Grass.

## Status and limitations

Experimental beta candidate 37 (`1.3.4-touchgrass.11`). Android 8 and 16 run clean-install checks. The [Android 14 emulator rehearsal](docs/device-upgrade.md) checks updates from beta 31 and beta 36 and measures cold starts and rule evaluation with synthetic data. The GitHub job also exercises an active sticker swap and session 50 across app process restarts. The [Android checks workflow](.github/workflows/android.yml) runs JVM tests, Android Lint, both debug builds and [unsigned release checks](docs/release.md) on pull requests and pushes to main. Physical NFC dispatch, enforcement, updates and widgets still need [device verification](TESTS.md#instrumented-suite-real-device). There is no public signed release.

Beta 37 adds one, two and five-minute Gentle visits, **Stay focused**, Galaxy placement hints and help with background limits. Restoring exact alarm access also requests a restart if the blocker stopped during an active session. The [research review](docs/research-review.md) explains the evidence behind these changes. The [offline phone pilot](docs/phone-pilot.html) records real observations on dedicated test devices. Download the HTML file to use it.

See [setup and build history](TOUCH-GRASS.md) and [privacy details](docs/privacy.md).

## Build from source

Use Android Studio or a full JDK 17 or 21 with Android SDK Platform 36, Build Tools 35.0.0 and Platform Tools. Set `ANDROID_HOME` to your SDK directory for full verification. Gradle can also read `sdk.dir` from an untracked `local.properties` file.

```sh
bash scripts/verify.sh quick   # Kotlin domain tests
bash scripts/verify.sh full    # Host tests, lint, both debug APKs and the Internet permission check
```

Full verification uses Python 3.9+ and runs the same host checks as [Android CI](.github/workflows/android.yml). Neither command installs anything on a device. Append Gradle options as needed, for example `bash scripts/verify.sh quick --offline --max-workers=4` with cached dependencies. The [unsigned release check](docs/release.md) runs separately.

On a dedicated test phone with USB debugging enabled, install with `adb install -r app/build/outputs/apk/debug/app-debug.apk`. See [TESTS.md](TESTS.md) for the test harness and device tests. The minimum Android API is 26 (Android 8). A physical phone and tag are needed to test real NFC taps.

Keep signing credentials out of the repository. Android will not install an APK signed by a different key as an update to an existing installation. Export configuration before changing signers. The public source does not contain the personal beta key.

## Contributing

Issues and pull requests welcome. Report the Android version, device model and clear reproduction steps; omit app lists, tag identifiers, config exports and raw logs. If contributing code, preserve the original license and add tests for behavior changes. Do not use this app as a security control or rely on it for access to essential apps.

[MIT License](LICENSE).
