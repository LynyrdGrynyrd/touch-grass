# Working on Touch Grass

Start with the [user flows and build prerequisites](README.md) and [product terms](GLOSSARY.md). The [wiring diagram](docs/knots.html) is a historical snapshot of `ad51fc7` → `dfae09f`. Check current callers and line numbers before editing.

## Find the behavior

The installed app ID is `org.touchgrass.nfcguard`. Kotlin sources keep the upstream namespace `com.andebugulin.nfcguard`.

- [Domain](domain/src/main/kotlin/com/andebugulin/nfcguard) holds the pure Kotlin rules. Start with `AppState`, `PuckEligibility`, `ScheduleTransitions` or `BlockDecider`. Cover changes in `domain/src/test`.
- [Android](app/src/main/java/com/andebugulin/nfcguard) handles NFC delivery, Compose and Android services. Write app state through `data/AppStateRepository`. Its `sync/StateSyncer` updates alarms, the blocker and widgets. Check `BlockerService.enforcement` before showing a confirmed start.
- Check persistence changes against existing preferences, `data/ConfigManager` exports and the [upgrade rehearsal](docs/device-upgrade.md). Keep real tag IDs, app lists, reminders, raw logs and signing material out of fixtures and reports. See [privacy](docs/privacy.md).

## Check the change

- Run `bash scripts/verify.sh quick` for domain tests or `bash scripts/verify.sh full` for the [CI host checks](.github/workflows/android.yml). Full builds both debug APKs. [Release checks](docs/release.md) run separately.
- Use `app/src/test` for Robolectric. Builders in `app/src/testShared` also compile for `app/src/androidTest`. Report which checks ran and which still need a device.
- The [research review](docs/research-review.md) records which assumptions need device evidence. Keep [phone pilot](docs/phone-pilot.html) exports private. Run the optional offline browser test from [TESTS.md](TESTS.md#candidate-37-changes) if you change the form.
- **Use a dedicated test phone for instrumentation.** The [instrumented suite](TESTS.md#instrumented-suite-real-device) replaces saved modes, tags, schedules and preferences. An export cannot restore stats or a running session. See the [physical smoke test](TESTS.md#physical-smoke-test) for NFC dispatch and actual blocking.
