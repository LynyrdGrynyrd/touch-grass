# Touch Grass beta qualification

**All physical results are pending.** Use a fresh copy of this checklist for each candidate. Record the build code, commit, phone family, Android version, launcher, relevant settings, attempts, failures and observed outcome. Leave out identities, tag IDs, app lists, reminders, exports and raw device logs.

**Pause distribution immediately** for a lockout, blocked essential function, unintended unlock, lost data or pairing, false confirmation or disclosure of private details. Keep the installation intact. Record the shortest reproduction, fix it and repeat the failed scenario and a full tap cycle before resuming.

## Everyday checks on your own phone

These need no computer, reinstall or change to a live rule.

- In **Tap check**, hold a sticker still, lift for a second, then tap again. Check that practice counts two reads and leaves focus and progress unchanged. Lift the sticker before leaving.
- Preview a schedule and return without saving. Revisit an earned **Discovery journal** scene by day and night. Check that the next start, active modes and flower count stay the same.
- If an unreadable-data warning appears, choose **Keep both**. Earlier rules may be unavailable. See [how local recovery works](privacy.md#unreadable-local-data) before making changes.

## Dedicated test phones only

Use disposable test data, nonessential apps and spare stickers. Keep a second phone available. Confirm the recovery route before enabling a rule. Never run the [instrumented suite](../TESTS.md#instrumented-suite-real-device) on a personal install. It replaces app data and a config export excludes history.

| Check | What to try and what must happen | Result |
| --- | --- | --- |
| 1. Missed schedule end | Run a Mon/Tue 09:00–17:00 rule on Monday, skip Tuesday and power down before 17:00. Try separate Tuesday boots at 08:00 and 10:00. Monday’s block must clear after unlock and Tuesday must stay free. Repeat at 10:00 without the skip and expect Tuesday’s block. | Pending |
| 2. Edited schedule | Remove one weekday, keeping the other. Start the same mode manually without a timer before the removed end. That end must leave it running. Verify an unchanged scheduled window still ends on time. | Pending |
| 3. Conflicting resume | Pause a timed Block mode with a sticker, start an incompatible Allow mode and choose Resume early. Check that the conflict names the other mode and retains the break. End the conflict before expiry, resume and verify the remaining timer runs once. | Pending |
| 4. Data recovery | On a disposable debug fixture with unreadable settings and history, choose **Keep both**. Import sample settings and restore a meadow code. Relaunch and cancel **Review replacement**. Both new values must survive. Confirm **Replace original** for just one store and relaunch. Only the other warning should return. | Pending |
| 5. First session | On fresh installs with NFC ready, off and unavailable, choose **Try five minutes without a sticker**. Rotate, block one sample app and check the countdown and restored access on expiry. Repeat with early recovery. Verify pairing still works on an NFC phone. | Pending |
| 6. Sticker replacement | Hold the new sticker in place. Repeated reads must never advance verification. Lift until **Tap the new sticker now**, rotate and tap deliberately. Cancel once to verify the original mapping. Then save, reboot and verify only the replacement operates the mode. | Pending |
| 7. Block explanation | Leave Touch Grass on Stats or Modes and open a blocked app. Verify the launcher card reveals no names or reminders. Return to the same screen, review the cause and dismiss it. A Gentle focus visit must require confirmation and become unavailable on lock or a new strict block. | Pending |
| 8. Accessible feedback | Try TalkBack, 200% text and Android’s 10-second action timeout. With that timeout, a tap’s permission shortcut should remain reachable for 10 seconds and Return to Home should wait for you to leave. With motion off or Battery Saver on, revisit the creek at 25 sessions and fox at 50. Scenes should stay still and progress unchanged. | Pending |
| 9. Notification summaries | Expand the active notification with seven and then eight selected apps in both Block and Allow modes. Expect sorted labels at seven, a count at eight and the correct rule in both. Check actual enforcement separately. | Pending |
| 10. Signed update | Follow the [release checklist](release.md) with the previous trusted APK and the same signer. Update in place, reboot and unlock. Verify tags, schedules, settings, widget, history and a complete tap cycle. Test fresh installation separately. | Pending |

For check 4, use only prepared synthetic data. If no fixture is available, leave it pending. The [repository tests](../app/src/test/java/com/andebugulin/nfcguard/data/StorageRecoveryTest.kt) check preservation independently of the phone UI.

## Pilot and measurement on dedicated phones

Start with the [candidate 37 changes](../TESTS.md#candidate-37-changes), including the grant and restart checks. Use separate runs for a fresh install and a same-signer update from beta 36.

Download the [offline field scorecard](phone-pilot.html) and open it in a browser. It starts empty. Record each presentation and the two real access checks independently. Save JSON to a private location before closing the page. Resume from that file on the next phone. Use one file per build and preserve failed runs. The form has no automatic storage, upload or analytics. The optional [browser test](../scripts/test_phone_pilot.cjs) uses only synthetic inputs.

- **Pending · 0 of 60 cycles.** Follow the [phone pilot](../TESTS.md#candidate-37-phone-pilot) for 20 cycles each on Pixel, Samsung and a third family. Balance loose and mounted stickers, cases on and off, warm and cold starts. For every start → block → stop → reopen cycle, verify actual access. Record misses, duplicates and physical tap-to-feedback time separately from the in-app **Tap response** medians.
- **Pending · 0 of 5 first-time users.** With consent and permissions ready, time an unaided sticker cycle through restored access. Note where help was needed, whether the two-minute goal was met and whether the placement tip helped the tester choose a spot. Keep the five-minute timer trial separate.
- **Pending · rendering and battery.** Follow the [measurement guide](device-observation.md). Collect at least two matched, unplugged runs per build and scenario with `scripts/observe_device.py`. Exercise `meadow` for 120 seconds and compare `idle` and `focus-screen-off` separately for at least an hour each. Use `scripts/compare_observations.py --matched-conditions` only after checking conditions. Report the median janky-frame percentage for the meadow and whole-phone charge drop per hour. Repeat invalid runs and investigate consistent regressions.
