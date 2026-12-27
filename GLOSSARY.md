# Touch Grass terms

| Term | Meaning in the app |
| --- | --- |
| Mode | One set of rules for blocking selected apps or allowing only selected apps. Multiple modes can cover the same app. |
| Sticker or tag | An NFC tag identified by its ID. A registered `NfcTag` stores its name and ID. The mode owns the links and break limits. |
| Puck | A sticker dedicated to one unscheduled **Tap to toggle** mode. Its unlimited unlock lets the same tag start and end focus. See `PuckEligibility`. |
| Requested and confirmed | The app requests the active rules. **Focus is on** means the blocker reports matching rules and the essential permissions are available. [Test the chosen app on a phone](TESTS.md#physical-smoke-test) to check actual blocking. |
| NFC break | A timed unlock pauses an eligible mode. It can resume early or when the break expires, provided the session still applies. |
| Gentle focus visit | **Open once** temporarily admits one app while the mode stays on. A strict rule covering that app prevents a visit. |
| Schedule and window | A schedule links regular modes to weekly times. A window is one dated occurrence, possibly overnight or open-ended. **Skip next start** applies to one local start date. |
| Meadow progress | A local count of completed puck sessions. Previews and practice taps leave it unchanged. **Move your meadow** transfers the count separately from configuration backups. |

See [how to use Touch Grass](README.md) and the [domain model](domain/src/main/kotlin/com/andebugulin/nfcguard/AppState.kt).
