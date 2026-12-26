<div align="center">
<img src="assets/touch-grass-mark.svg" width="120" alt="Touch Grass logo"/>
<h1>Touch Grass</h1>
<p><strong>Tap a real-world NFC tag to take back your attention.</strong></p>
</div>

Touch Grass is an open-source, local-first Android focus app. Pair an ordinary NFC sticker or a DIY puck, pick distracting apps, tap to start a focus session, and tap the same puck again to stop it. No proprietary NFC hardware, subscription, account, or service required.

![Touch Grass status cards showing pairing, idle and active focus for a sample study mode](assets/puck-states.png)

This is an independent modified version of [nfcGuard](https://github.com/Andebugulin/nfcGuard), based on [v1.3.4](https://github.com/Andebugulin/nfcGuard/releases/tag/v1.3.4) at commit `8305f5e9187617a24357cc798b30293c00823170`. Thank you to Andrei Gulin and the original contributors. The [original MIT license](LICENSE) and [upstream README](UPSTREAM.md) are retained. Touch Grass is not affiliated with nfcGuard or Brick.

## What it does

- Pair a registered NFC tag to an unscheduled focus mode and toggle it with the same tag.
- Choose which apps to block; keep essential apps available.
- Use the focus status screen, schedules, statistics, tag management, optional widget and recovery tools.
- Keep configuration local; export it intentionally for backup. The app does not include an Internet permission.

## Try your first focus session

You need Android 8 or later, a phone with NFC, and a tag with a stable ID. Test the bare sticker before mounting it. Metal and magnets can interfere with scanning.

1. [Build and install the debug APK](#build-from-source). Open Touch Grass and review the permissions it requests. Grant usage access, overlay and the other permissions marked as required on your device.
2. Choose **Set up my puck**. Pick one nonessential app you can easily test. Keep your launcher, phone and messaging apps available.
3. Choose **Continue to pairing**. If NFC is off, use **Open NFC settings**, enable NFC and return. Hold the sticker against the back of your unlocked phone. Pairing leaves focus off.
4. At **Try the tap**, lift the phone away for at least a second, then tap again. Open your selected app and check that it is blocked. Lift and tap once more, then check that the app opens normally.
5. Repeat from the unlocked Android home screen. If the tag works only inside Touch Grass, check which app Android opens for that tag.

Use **All controls** for schedules, tags, statistics, settings and **Recover access**. A toggle mode needs one dedicated registered tag, unlimited unlock and no schedule. Regular modes can still use temporary unlocks.

## Back up your setup

In **All controls → Settings → Export config**, save a JSON or YAML file somewhere private. It contains app and tag identifiers. Check that **Import config** shows the expected counts, then cancel the dialog to leave your setup untouched. Do this before switching signing keys or uninstalling.

- **Merge** adds new items and updates items with matching IDs.
- **Replace** overwrites your modes, tags and schedules and clears the current session. Backups do not include running timers or statistics.

## Status and limitations

Experimental Android beta based on the v5 personal test build (`1.3.4-touchgrass.5`). The [Android checks workflow](.github/workflows/android.yml) runs JVM tests, Android Lint, both debug builds and a check for Internet permission in the packaged app on pull requests and pushes to main. Physical NFC dispatch, enforcement, updates and widgets still need [device verification](TESTS.md#instrumented-suite-real-device). There is no public signed release.

See [setup and build history](TOUCH-GRASS.md) and [privacy details](docs/privacy.md).

## Build from source

Use Android Studio or a full JDK 17 or 21 with Android SDK Platform 36, Build Tools 35.0.0 and Platform Tools. Set `ANDROID_HOME` to your SDK directory or set `sdk.dir` in an untracked `local.properties` file.

```sh
./gradlew :domain:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

On a dedicated test phone with USB debugging enabled, install with `adb install -r app/build/outputs/apk/debug/app-debug.apk`. See [TESTS.md](TESTS.md) for the test harness and device tests. The minimum Android API is 26 (Android 8). A physical phone and tag are needed to test real NFC taps.

Keep signing credentials out of the repository. Android will not install an APK signed by a different key as an update to an existing installation. Export configuration before changing signers. The public source does not contain the personal beta key.

## Contributing

Issues and pull requests welcome. Report the Android version, device model and clear reproduction steps; omit app lists, tag identifiers, config exports and raw logs. If contributing code, preserve the original license and add tests for behavior changes. Do not use this app as a security control or rely on it for access to essential apps.

[MIT License](LICENSE).
