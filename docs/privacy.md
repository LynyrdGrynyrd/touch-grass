# Touch Grass privacy notes

Touch Grass is a locally running Android focus app. It has no account, advertising, analytics integration or Internet permission. It reads NFC tag identifiers and uses device permissions to detect and block selected apps. Modes, tags, schedules, runtime state and statistics are stored locally. For each active puck, the app keeps its start time locally to display elapsed time. Turning off that mode clears the start time. Configuration exports omit these timestamps and statistics. Exports can include app and tag identifiers and should be kept private.

Android backup and device transfer rules exclude app configuration, stats and legacy diagnostics. New diagnostic events use a bounded in-memory buffer; old on-disk logs from earlier versions may remain until the user clears them. The diagnostic share feature previews a technical summary without tag IDs, app lists, schedule names or raw logs. Sharing a summary or export is a user action; the destination you choose can have its own privacy practices. Tapping GitHub opens an external browser with no diagnostic data in the URL.

Permissions include usage access for foreground app detection, overlay or accessibility for enforcement, NFC for tag reading, foreground service and battery settings for monitoring, notifications, and alarms/reboot support for schedules. The app is a voluntary focus aid, not a security product.

Report privacy issues through the Touch Grass repository; please do not attach sensitive config or raw logs.
