# Touch Grass privacy notes

Touch Grass is a locally running Android focus app. It has no account, advertising, analytics integration or Internet permission. It reads NFC tag identifiers and uses device permissions to detect and block selected apps. Modes, tags, schedules, runtime state and statistics are stored locally. For each active puck, the app keeps its start time locally to display elapsed time. Turning off that mode clears the start time. To keep a session at its real length when the clock changes, the app stores its last clock reading, the time zone and Android’s count of phone starts. Configuration exports omit these timestamps and statistics. Exports can include app and tag identifiers and should be kept private.

A personal reminder is part of a mode on this phone. Anyone who can see the blocking screen or the recent block card can read it. JSON and YAML configuration exports omit the reminder and include the Gentle focus choice. The app holds the current pause, chosen duration and visit in memory. The duration resets to five minutes for a new visit. The recent block is cleared on lock. Weekly reflections use the existing activity totals and store no written responses.

Accessibility is optional consent, and some phones need it for reliable blocking. With it on, Touch Grass sees which app windows are open. In a browser it also reads the address bar and checks which of the browser's own screens is showing. It never stores or sends this. It reads the site's name from the browser's own toolbar, never the page, and skips the bar while you type in it. A web app added to the Home screen has no address bar, so Touch Grass reads its start address from the installed package. The list of sites that belong to each app ships with Touch Grass. Stats still count blocked attempts by app.

With Accessibility on, Touch Grass also checks whether sound started after a blocked app opened. Android gives it a number and the kind of sound for each player, not the app or what is playing. This stays in memory until focus ends.

When Accessibility sends you Home, a temporary card shows your meadow and whether an app was blocked or paused. It omits app, mode and sticker names and personal reminders. The card receives no touches. Touch Grass recognizes Android Home apps so it can dismiss the card when you switch away from the launcher.

Tap check uses the NFC reader position Android provides when available. When it is missing, Tap check compares the manufacturer and model against a short, bundled list of approximate Galaxy search areas on the phone. The lookup saves nothing and contacts no server. Practice compares sticker IDs in memory. The optional 10-tap check compares both placements against the first readable sticker and counts misses you report. Leaving the test clears its comparison. Practice adds no saved tag, focus session or scan history.

Sticker replacement compares two scans in memory. Only confirmation updates the registered ID and linked rules. A later configuration export includes that new ID. Older exports can still contain the previous ID. One-time schedule skips stay in the local runtime state. Meadow discoveries come from the existing completion total.

Tap response keeps up to 20 recent puck requests in the app’s memory. Each entry contains a start or stop, a duration and the outcome. There are no dates, sticker IDs, names or app lists in these entries. You can clear them without changing focus or meadow progress. Neither the comparison nor the response list goes into exports, shared diagnostics or disk storage.

Meadow style stores season and motion choices on this device. Calendar mode uses the month and never requests location. Neither preference is included in configuration exports.

The optional Your meadow widget shares focus status and a flower count with the Android launcher. It shows up to twelve flowers. The separate mode control widget can also display mode names.

Android backup and device transfer rules exclude app configuration, stats and legacy diagnostics. New diagnostic events use a bounded in-memory buffer; old on-disk logs from earlier versions may remain until the user clears them. The diagnostic share feature previews a technical summary without tag IDs, app lists, schedule names or raw logs. Sharing a summary or export is a user action; the destination you choose can have its own privacy practices. Tapping GitHub opens an external browser with no diagnostic data in the URL.

Permissions include usage access for foreground app detection, accessibility for open windows and blocked sites, overlay or accessibility for enforcement, NFC for tag reading, foreground service and battery settings for monitoring, notifications, and alarms/reboot support for schedules. The app is a voluntary focus aid, not a security product.

Report privacy issues through the Touch Grass repository; please do not attach sensitive config or raw logs.

The optional Return to Home setting and session summary choice stay on the phone. The finish card uses the recorded start time and, when available, differences between daily attempt totals captured in memory. It lists no apps. If the baseline is missing after a restart, the count is omitted. Leaving the app clears the card. The sticker practice step after replacement never records a session or saves an additional sticker.

Discovery journal uses the existing completion count. Local time adds morning dew and evening fireflies without location access. Move your meadow is manual and optional. The code represents a number with check digits to catch typing errors. Anyone who sees it can read the count. It carries no identity, activity dates, app lists, reminders, device or sticker information. A code can be reused. It is not proof of activity. Confirming a transfer keeps the higher count. It never combines statistics. The existing configuration backup still excludes progress.

## Unreadable local data

If Touch Grass cannot read your saved focus settings or activity history, it keeps the unreadable value on this phone. Earlier rules may be unavailable. New edits, imports and progress use a separate working copy in the same backup-excluded preferences. Only current, readable settings can be exported. The app does not include the unreadable values in diagnostics.

Choose **Keep both** to continue. You can import a saved configuration in Settings or use an existing meadow code in the Discovery journal. Neither action deletes the protected originals. A fresh launch offers the choice again. **Review replacement** followed by **Replace original** permanently discards the earlier values for the selected category, even if the current copy is empty. Settings and activity history are reviewed separately. Clearing app data or uninstalling removes all local copies.
