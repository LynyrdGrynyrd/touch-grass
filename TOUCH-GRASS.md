# Touch Grass for Android

A local fork of [nfcGuard v1.3.4](https://github.com/Andebugulin/nfcGuard/releases/tag/v1.3.4), pinned to upstream commit `8305f5e9187617a24357cc798b30293c00823170` (MIT; see LICENSE). No account or network service is added. The application ID is `org.touchgrass.nfcguard`, so it does not replace the upstream Android app or edit its settings.

## First test

1. Open Touch Grass, finish onboarding and enable the blocker permissions it asks for. Leave stock nfcGuard installed if you like, but stop its active blocks during the test so you can tell which app is blocking. If Android asks which app should open the tag, choose **Touch Grass**.
2. Choose **Set up my puck**, pick one nonessential app and continue to pairing. Scan a bare sticker with NFC enabled. This creates a dedicated, unscheduled toggle mode and leaves it off. If you already have a mode, use **Modes** to check for one registered, unshared tag with unlimited unlock and **Tap to toggle** enabled.
3. With the phone awake and unlocked, lift it away for a second and tap again. Check that the selected app is blocked. Lift the phone for at least a second before tapping again and verify the app opens. Repeat starting from Android’s home screen.
4. Test the loose sticker before sealing it in the puck. Then repeat with the printed case and any magnet fitted; nearby metal can change scan reliability. No tag rewrite is needed for stickers the app can register.

A duplicate scan within roughly one second is ignored. Other modes retain stock unlock behavior. The toggle will not disable schedules or override a tag’s timed unlock setting. If Android routes the sticker to another app from Home, start with Touch Grass in the foreground to isolate dispatch from the blocking logic.

## Build and update it yourself

Open the source directory in Android Studio or use a JDK 17 or 21 with Android SDK Platform 36 and standard build tools:

```sh
./gradlew :domain:test :app:assembleDebug
```

The APK is at `app/build/outputs/apk/debug/app-debug.apk`. For automated instrumentation on a dedicated test device, follow [TESTS.md](TESTS.md#instrumented-suite-real-device); do not use the connected Gradle test command that reinstalls the APK and clears required permissions. Confirm physical NFC separately with an actual phone and tag. A clean-clone debug APK is not an update to a differently signed personal beta; keep that installation for the manual smoke test or use a separate device.

Android requires updates to use the same package ID and signing key. For ongoing self-built updates, use your own stable signing key and keep it backed up outside the repository. An APK you sign yourself will not update a differently signed test APK in place. Export configuration first if you need to uninstall a test build before switching signers. Do not reuse an upstream or another party’s signing key.

## Code wiring review

[Interactive wiring diagram](docs/knots.html) · [Before and after](docs/knots-comparison.png) · `ad51fc7` → `dfae09f`

- **Fixed 1–3.** Centralized monitoring recovery, shared alarm scheduling and cancellation, and unified the last-linked-mode rule for manual stops and timer expiry.
- **Fixed 4–7.** Shared duration fields and localized action labels, removed the redundant state-update wrapper, and removed `NfcTagCard` and `EmptyState` after approval and a second caller check.
- **Rolled back or skipped.** None. Other public APIs, stored data and upgrade compatibility stayed in place.
- **Next run.** Start with any rollbacks. With none pending, verify reboot recovery, delayed alarms, overlapping schedules and a capped NFC break on a phone. Device tests were built but not run.

Each change passed the JVM and script suites and the debug build. The final run covered 731 JVM tests, 40 Python tests and two shell checks.

## Historical build notes

The notes below describe earlier personal test APKs. Their signing and in-place update instructions apply only to those builds.

### Design update (test build 2)

The Home screen shows the paired puck’s state and next tap. To set up a new one, choose **Set up my puck → Choose apps → Pair your puck → Try the tap**. The setup creates one unscheduled mode with tap-to-toggle enabled. It doesn’t activate the mode during pairing, and won’t reassign tags already linked to another mode. The first install still shows Android’s permission setup before Home. **All controls** opens the upstream controls: schedules, tag management, statistics, permissions, configuration import/export, and lost-tag recovery.

If this APK is signed by a different key than the first test APK, Android will refuse an in-place update. On the first test build, export any config you want to keep through **Settings → Export config**, then uninstall only **Touch Grass** and install the redesign. Import the config via **All controls → Settings → Import config**, or use the new setup. Leave stock nfcGuard installed if you want. Do not uninstall anything before verifying that the exported config saved.

`assets/touch-grass-mark.svg` is a standalone vector for print or further editing. The actual Android adaptive icon uses vector drawables, including a monochrome layer for themed icons.

### Test build 3: finish the re-skin

- **Blocked app:** a dark green screen with a clear **Open Touch Grass** button. That opens the app that listens for the NFC tap. With Accessibility enforcement, Android may instead send you Home and show a short branded message. This is expected.
- **Modes and NFC tags:** the same green palette and labels distinguishing toggle vs. unlock-only. Turning toggle on in the editor removes “Any other NFC tag” from the draft. Pick one registered tag; the editor explains why it cannot save a shared, timed, or scheduled setup. Unlock-only modes still keep their existing options.
- **Permission setup:** if a switch is gray and Android says **App was denied access**, use **App info → ⋮ → Allow restricted settings** only for an APK you trust. Return to Touch Grass and grant the affected permission again. Do not disable Play Protect.
- **Updating:** the provided v3 APK is intended to install over v2 as an update, not a reinstall. Export your config first for a backup. After updating, verify the mode, apps, and tag are still listed, and Android still shows the permissions as granted.

### On-phone release check

1. With Touch Grass v2 installed, export a config and note the paired tag and app list. Leave Focus off before updating. Install the v3 APK by choosing **Update**, without uninstalling v2.
2. Open Touch Grass. Confirm the tag, mode, and permission status are still there. Do not reset the config or pair again unless the old setup is actually missing.
3. With the phone unlocked at Android Home, tap a bare paired sticker and open one nonessential selected app. It should be blocked or sent back to Home. Lift the phone away for a second, tap again, and open the same app; it should now work.
4. Repeat with the sticker in the printed puck, then with any magnet or mounting surface. If the bare sticker works and the mounted sticker does not, treat it as a case/magnet scan issue rather than changing app permissions.

### Test build 4: the remaining screens

Schedules, the clock picker, and the stats dashboard now use the same colors and rounded cards as the puck screen. Settings, About, recovery dialogs, the safety challenge, and the optional home-screen widget also match. Warning and destructive actions retain amber and red accents. This is a visual update; mode rules, schedules, stats data, recovery checks, and Android permission requirements are unchanged.

Install over Touch Grass v2 or v3 as an update; v1 used a different signer. The physical verification checklist above still applies. Optionally open Schedules, Stats, and the first recovery dialog to inspect the new design without changing a schedule or confirming a reset.

### Test build 5: audit fixes

- Config writers share the same eligibility guard as NFC dispatch. Schedule editors do not offer puck modes. Existing incompatible configurations are left intact so you can repair them deliberately. The lost-tag and active-mode safety checks are not relaxed.
- The puck screen separates a requested mode from a matching rule being monitored. A phone-side test with a nonessential app is still required to verify Android actually blocks it.
- GitHub opens a blank issue; sharing previews a short technical summary without tag IDs, app lists, schedule names, or event logs. Diagnostic events remain in a bounded in-memory buffer. Explicit config export is the portable backup; private config, stats and old logs are excluded from Android backup and device transfer, not erased from this install.
- Widget actions are private to the app receiver and use the same mode activation decision as the rest of the app. Overlay removal no longer waits for an animation. Schedules fall back to delayed alarms when Android does not grant exact delivery. The ordinary post-unlock boot and package-update recovery paths remain.
- New Touch Grass-specific copy is intentionally English-only; old upstream translations remain. The remaining distribution work includes exercising the application and widget on a real phone and upgrading the Kotlin toolchain as a compatible set. This test build disables Gradle build caching and uses the same private test signer as v2–v4. Configure an independent owner-controlled release signer explicitly before public distribution; SDK-only local.properties is no longer treated as signing configuration.

Update over v2–v4 without uninstalling. In-place configuration should remain; test one whole block/unblock tap cycle from the unlocked launcher after updating. If permission or setup looks wrong, keep the current installation and verify before removing or re-pairing anything.
