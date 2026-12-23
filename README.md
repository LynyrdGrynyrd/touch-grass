<div align="center">
<img src="assets/touch-grass-mark.svg" width="120" alt="Touch Grass logo"/>
<h1>Touch Grass</h1>
<p><strong>Tap a real-world NFC tag to take back your attention.</strong></p>
</div>

Touch Grass is an open-source, local-first Android focus app. Pair an ordinary NFC sticker or a DIY puck, pick distracting apps, tap to start a focus session, and tap the same puck again to stop it. No proprietary NFC hardware, subscription, account, or service required.

This is an independent modified version of [nfcGuard](https://github.com/Andebugulin/nfcGuard), based on [v1.3.4](https://github.com/Andebugulin/nfcGuard/releases/tag/v1.3.4) at commit `8305f5e9187617a24357cc798b30293c00823170`. Thank you to Andrei Gulin and the original contributors. The [original MIT license](LICENSE) and [upstream README](UPSTREAM.md) are retained. Touch Grass is not affiliated with nfcGuard or Brick.

## What it does

- Pair a registered NFC tag to an unscheduled focus mode and toggle it with the same tag.
- Choose which apps to block; keep essential apps available.
- Use the focus status screen, schedules, statistics, tag management, optional widget and recovery tools.
- Keep configuration local; export it intentionally for backup. The app does not include an Internet permission.

## Status and limitations

Experimental Android beta, based on the v5 personal test build (`1.3.4-touchgrass.5`). The earlier v5 run reported 395 unit tests passing and no Android Lint errors. The source-only publication changes links and documentation; it has not been independently rebuilt on this machine. Physical tag dispatch, actual foreground enforcement, update behavior and widget operation need real-device verification. Android device manufacturers and OS versions differ. No public signed APK or Play Store distribution is implied.

## Get started

1. Install a locally built APK and complete the permission walkthrough (usage access, overlay and, as needed, accessibility).
2. In **Modes**, create a mode containing one nonessential app. Select a registered NFC tag, choose permanent/unlimited unlock, and enable **Tap to toggle**. Do not share the tag with another mode or schedule this mode.
3. While the phone is awake and unlocked, tap the bare tag to block. Verify the selected app is blocked. Lift the phone for at least a second, then tap again to unblock.
4. Repeat from the Home screen and with your tag in a case. Nearby metal and magnets may affect NFC reliability.

Read [the detailed setup and v5 notes](TOUCH-GRASS.md) and [privacy details](docs/privacy.md).

## Build from source

Android Studio or JDK 17/21, Android SDK Platform 36, and standard Android build tools:

```sh
./gradlew :domain:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

The debug APK is produced at `app/build/outputs/apk/debug/app-debug.apk`. See [TESTS.md](TESTS.md) for the test harness and device tests. The minimum Android API is 26 (Android 8). A physical phone and tag are needed to test real NFC taps.

Keep signing credentials out of the repository. Android will not install an APK signed by a different key as an update to an existing installation. Export configuration before changing signers. The public source does not contain the personal beta key.

## Contributing

Issues and pull requests welcome. Report the Android version, device model and clear reproduction steps; omit app lists, tag identifiers, config exports and raw logs. If contributing code, preserve the original license and add tests for behavior changes. Do not use this app as a security control or rely on it for access to essential apps.

[MIT License](LICENSE).
