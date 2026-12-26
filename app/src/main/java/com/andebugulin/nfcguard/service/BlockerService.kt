package com.andebugulin.nfcguard.service

import com.andebugulin.nfcguard.data.openSelectedApp
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.ScheduleClock
import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.BlockDecider
import com.andebugulin.nfcguard.BlockMode
import com.andebugulin.nfcguard.data.AppLogger
import com.andebugulin.nfcguard.data.AppStateRepository
import com.andebugulin.nfcguard.data.InstalledApps
import com.andebugulin.nfcguard.data.StatsRepository
import com.andebugulin.nfcguard.receiver.ScheduleAlarmReceiver
import com.andebugulin.nfcguard.receiver.ServiceRestartReceiver
import com.andebugulin.nfcguard.sync.StateSyncer
import com.andebugulin.nfcguard.ui.MainActivity

import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import android.content.pm.ServiceInfo

class BlockerService : Service() {

    private val serviceScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val repository by lazy { AppStateRepository.getInstance(this) }
    private lateinit var foregroundAppDetector: ForegroundAppDetector
    private lateinit var overlayEnforcer: OverlayEnforcer
    private lateinit var forceCloseEnforcer: ForceCloseEnforcer
    private val feedback = BlockFeedback(this)
    private var blockedApps = setOf<String>()
    private var blockMode = BlockMode.BLOCK_SELECTED
    @Volatile private var activeModeIds = setOf<String>()
    private var manuallyActivatedModeIds = setOf<String>()
    private var timedModeDeactivations = mapOf<String, Long>()
    private var timedModeReactivations = mapOf<String, Long>()
    private var modeNames = mapOf<String, String>()
    private var lastBlockedApp: String? = null
    private var lastBlockedSeenAt = 0L

    // A repeated set of mode IDs can belong to a *new* tap. Only a check made
    // for the latest service command can acknowledge it to the UI.
    @Volatile private var checkingCommand = -1L
    private val monitor = ForegroundMonitor()
    private var deadlineJob: Job? = null

    private val systemChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) {
                feedback.clear()
                visits.reset()
                mutableRecentBlock.value = null
            }
            // Recalculate delays when the wall clock changes, or after the
            // display wakes. The watcher checks overdue timers on startup.
            refreshDeadlines()
            monitor.requestCheck()
        }
    }

    override fun onCreate() {
        super.onCreate()
        AppLogger.init(this)
        mutableIdle.value = false
        mutableRunning.value = true
        com.andebugulin.nfcguard.widget.MeadowWidget.refresh(this)
        foregroundAppDetector = ForegroundAppDetector(this)
        forceCloseEnforcer = ForceCloseEnforcer(this)
        overlayEnforcer = OverlayEnforcer(
            this,
            canShow = { serviceScope.isActive && activeModeIds.isNotEmpty() && isScreenUsable() },
            onTouch = monitor::requestCheck
        )
        createNotificationChannel()
        AppLogger.log("SERVICE", "BlockerService CREATED")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                createNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, createNotification())
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        ContextCompat.registerReceiver(this, systemChanges, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        serviceScope.launch {
            monitor.run {
                try {
                    checkCurrentApp()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    visits.reset()
                    mutableEnforcement.value = null
                    AppLogger.log("SERVICE", "Monitoring error: ${e.javaClass.simpleName}")
                    true // Retry transient detector errors on the next tick.
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        checkingCommand = -1L
        feedback.clear()
        visits.reset()
        mutableIdle.value = false
        mutableEnforcement.value = null
        if (intent == null) {
            // Android can recreate a sticky foreground service without its original intent.
            val state = repository.current
            val rule = BlockDecider.ruleFor(state)
            blockedApps = rule.apps
            blockMode = rule.blockMode
            activeModeIds = state.activeModes
            manuallyActivatedModeIds = state.manuallyActivatedModes
            timedModeDeactivations = state.timedModeDeactivations
            timedModeReactivations = state.timedModeReactivations
            modeNames = state.modes.associate { it.id to it.name }
        }
        intent?.getStringArrayListExtra("blocked_apps")?.let {
            blockedApps = it.toSet()
            AppLogger.log("SERVICE", "onStartCommand: ${blockedApps.size} apps in blocklist")
        }

        intent?.getStringExtra("block_mode")?.let {
            blockMode = BlockMode.valueOf(it)
            AppLogger.log("SERVICE", "onStartCommand: blockMode=$blockMode")
        }

        intent?.getStringArrayListExtra("active_mode_ids")?.let {
            activeModeIds = it.toSet()
            AppLogger.log("SERVICE", "onStartCommand: activeModeIds=$activeModeIds")
        }

        intent?.getStringArrayListExtra("manually_activated_mode_ids")?.let {
            manuallyActivatedModeIds = it.toSet()
        }

        intent?.getSerializableExtra("timed_mode_deactivations")?.let {
            @Suppress("UNCHECKED_CAST")
            timedModeDeactivations = (it as? java.util.HashMap<String, Long>)?.toMap() ?: emptyMap()
        }

        intent?.getSerializableExtra("mode_names")?.let {
            @Suppress("UNCHECKED_CAST")
            modeNames = (it as? java.util.HashMap<String, String>)?.toMap() ?: emptyMap()
        }
        intent?.getSerializableExtra("timed_mode_reactivations")?.let {
            @Suppress("UNCHECKED_CAST")
            timedModeReactivations = (it as? java.util.HashMap<String, Long>)?.toMap() ?: emptyMap()
        }

        // FIX: When no active modes arrive, force-hide any in-flight overlay
        // immediately. This prevents the race condition where the OLD monitoring
        // loop showed the overlay using stale blocklist data right before this
        // intent was processed. Without this, the overlay flashes for ~400ms
        // and on Samsung devices that flash kills the accessibility service.
        if (activeModeIds.isEmpty()) {
            mutableRecentBlock.value = null
            overlayEnforcer.forceHideImmediate()
        } else {
            // Keep the explanation if another mode still blocks this app.
            // Once it is allowed, a later mode must not resurrect an old visit.
            val lastApp = mutableRecentBlock.value
            if (lastApp != null && BlockDecider.decide(lastApp, false, activeModeIds, blockedApps, blockMode) ==
                BlockDecider.Decision.ALLOW) mutableRecentBlock.value = null
        }

        checkingCommand = intent?.getLongExtra(COMMAND_NUMBER, latestCommand) ?: latestCommand
        mutableIdle.value = activeModeIds.isEmpty()
        if (deadlineJob?.isActive != true) refreshDeadlines()
        monitor.requestCheck()

        // Refresh notification to reflect current mode state
        try {
            val notificationManager = getSystemService(NotificationManager::class.java)
            notificationManager.notify(NOTIFICATION_ID, createNotification())
        } catch (_: Exception) {}

        return START_STICKY
    }

    data class Enforcement(val modes: Set<String>, val rule: BlockDecider.Rule)

    companion object {
        private const val COMMAND_NUMBER = "command_number"
        private val confirmationLock = Any()
        @Volatile private var latestCommand = 0L
        private val mutableIdle = MutableStateFlow(true)
        // Waiting for a scheduled start can keep the service alive with no active rules.
        val idle = mutableIdle.asStateFlow()
        private val mutableEnforcement = MutableStateFlow<Enforcement?>(null)
        val enforcement = mutableEnforcement.asStateFlow()

        // Keep just the last attempted package in memory for the return from
        // accessibility HOME. The UI recomputes the reasons from current rules.
        private val mutableRecentBlock = MutableStateFlow<String?>(null)
        internal val recentBlock = mutableRecentBlock.asStateFlow()
        private val visits = GentleVisits(android.os.SystemClock::elapsedRealtime)

        // A quick switch can begin and end between the monitor's half-second ticks.
        // Use accessibility window changes when available so leaving closes a visit.
        internal fun observedWindow(app: String, ownPackage: String) {
            visits.allows(app, inTouchGrass = app == ownPackage)
        }

        // Re-read configuration and the latest successful enforcement report at
        // both ends of the pause. A stale panel must never approve another app.
        private fun eligible(context: Context, app: String): Boolean {
            val applied = enforcement.value ?: return false
            if (recentBlock.value != app || !Settings.canDrawOverlays(context)) return false
            if (!context.getSystemService(PowerManager::class.java).isInteractive ||
                context.getSystemService(KeyguardManager::class.java).isKeyguardLocked) return false
            return blockReason(AppStateRepository.getInstance(context).current,
                app, enforcement = applied)?.gentle == true
        }

        internal fun beginPause(context: Context, app: String, fromOverlay: Boolean): GentleVisits.Pause? =
            if (eligible(context, app)) visits.begin(app, fromOverlay) else null

        internal fun cancelPause(pause: GentleVisits.Pause) = visits.cancel(pause)
        internal fun remainingPause(pause: GentleVisits.Pause) = visits.remaining(pause)

        internal fun openVisit(context: Context, pause: GentleVisits.Pause): Boolean {
            if (!eligible(context, pause.app) || !visits.enter(pause)) return false
            if (!pause.fromOverlay && !context.openSelectedApp(pause.app)) {
                visits.reset()
                return false
            }
            mutableRecentBlock.value = null
            return true
        }

        private const val NOTIFICATION_ID = 1
        private const val CHANNEL_ID = "guardian_channel"
        /** Most app names the notification lists before switching to a count. */
        private const val NOTIFICATION_APP_LIMIT = 7
        /** Gap after which seeing the same blocked app again is a new attempt. */
        private const val ATTEMPT_GAP_MS = 5_000L
        private val mutableRunning = MutableStateFlow(false)
        val running = mutableRunning.asStateFlow()

        fun start(
            context: Context,
            blockedApps: Set<String>,
            blockMode: BlockMode,
            activeModeIds: Set<String>,
            manuallyActivatedModeIds: Set<String> = emptySet(),
            timedModeDeactivations: Map<String, Long> = emptyMap(),
            modeNames: Map<String, String> = emptyMap(),
            timedModeReactivations: Map<String, Long> = emptyMap()
        ) {
            val command = synchronized(confirmationLock) {
                mutableEnforcement.value = null
                visits.reset()
                ++latestCommand
            }
            if (!Settings.canDrawOverlays(context)) {
                AppLogger.log("SERVICE", "Overlay permission is missing")
                return
            }

            val intent = Intent(context, BlockerService::class.java).apply {
                putExtra(COMMAND_NUMBER, command)
                putStringArrayListExtra("blocked_apps", ArrayList(blockedApps))
                putExtra("block_mode", blockMode.name)
                putStringArrayListExtra("active_mode_ids", ArrayList(activeModeIds))
                putStringArrayListExtra("manually_activated_mode_ids", ArrayList(manuallyActivatedModeIds))
                putExtra("timed_mode_deactivations", HashMap(timedModeDeactivations))
                putExtra("mode_names", HashMap(modeNames))
                putExtra("timed_mode_reactivations", HashMap(timedModeReactivations))
            }
            runCatching { context.startForegroundService(intent) }.onFailure {
                mutableEnforcement.value = null
                AppLogger.log("SERVICE", "Android refused to start monitoring: ${it.javaClass.simpleName}")
            }
            runCatching { ScheduleAlarmReceiver.scheduleWatchdog(context) }
        }

        fun stop(context: Context) {
            synchronized(confirmationLock) {
                ++latestCommand
                mutableEnforcement.value = null
                visits.reset()
            }
            AppLogger.log("SERVICE", "Stop requested")
            context.stopService(Intent(context, BlockerService::class.java))
        }

        fun isRunning() = running.value
    }

    private val powerManager by lazy {
        getSystemService(Context.POWER_SERVICE) as PowerManager
    }
    private val keyguardManager by lazy {
        getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
    }

    private fun refreshDeadlines() {
        deadlineJob?.cancel()
        deadlineJob = if (powerManager.isInteractive) {
            serviceScope.launch { watchFocusDeadlines(this@BlockerService) }
        } else null
    }

    /** Enforcement only makes sense while the user can actually reach an app. */
    internal fun isScreenUsable(): Boolean =
        powerManager.isInteractive && !keyguardManager.isKeyguardLocked

    /** Return true if the next foreground check needs a 500 ms timeout. */
    internal suspend fun checkCurrentApp(): Boolean {
        val command = checkingCommand
        if (activeModeIds.isEmpty() || !isScreenUsable()) {
            feedback.clear()
            visits.reset()
            // The last-used package may be blocked but there's nothing to
            // enforce behind the keyguard. Always remove a lingering overlay.
            mutableEnforcement.value = null
            mutableRecentBlock.value = null
            overlayEnforcer.onAllowed(currentApp = "", isLauncher = false)
            // Keep a fallback for devices that omit USER_PRESENT on unlock.
            // SCREEN_ON and new commands explicitly wake a suspended worker.
            return activeModeIds.isNotEmpty() && powerManager.isInteractive
        }

        val currentApp = foregroundAppDetector.current()

        android.util.Log.v("BLOCKER_SERVICE", "---- Current foreground app: $currentApp")

        if (currentApp == null) {
            visits.reset()
            mutableEnforcement.value = null
            android.util.Log.v("BLOCKER_SERVICE", "------  Could not determine foreground app")
            return true
        }

        val modes = activeModeIds
        val rule = BlockDecider.Rule(blockMode, blockedApps)
        val isLauncher = isSystemLauncher(currentApp)
        val decision = if (currentApp == packageName) BlockDecider.Decision.ALLOW else BlockDecider.decide(
            currentApp = currentApp,
            isLauncher = isLauncher,
            activeModeIds = activeModeIds,
            blockedApps = blockedApps,
            blockMode = blockMode
        )
        android.util.Log.d("BLOCKER_SERVICE", "---- Decision for $currentApp: $decision (launcher=$isLauncher, mode=$blockMode, inList=${blockedApps.contains(currentApp)})")

        val visiting = visits.allows(currentApp, inTouchGrass = currentApp == packageName)
        val shouldBlock = decision == BlockDecider.Decision.BLOCK && !visiting
        var sentHome = false
        val applied = if (shouldBlock) {
            // Strategy:
            //   Accessibility ON  → force-close (HOME + kill). Overlay has
            //                       bugs with accessibility (stuck-on-home
            //                       on MIUI, disappearing on Samsung).
            //   Accessibility OFF → overlay. Force-close needs accessibility
            //                       for the HOME action.
            val useForceClose = ForegroundDetectorService.isRunning
            recordAttemptIfNew(currentApp)
            AppLogger.log("SERVICE", "BLOCKING: $currentApp (mode=$blockMode, inList=${blockedApps.contains(currentApp)}, forceClose=$useForceClose)")
            if (useForceClose) {
                val home = forceCloseEnforcer.sendHome(currentApp)
                sentHome = home == ForceCloseEnforcer.HomeResult.SENT
                home != ForceCloseEnforcer.HomeResult.FAILED
            } else {
                feedback.clear()
                overlayEnforcer.block(currentApp, repository.current, Enforcement(modes, rule))
            }
        } else {
            // Both enforcers' onAllowed fire — defense in depth. The cooldown
            // reset for force-close and the "hide a stale overlay from a
            // prior fallback" are independent concerns.
            if (!isLauncher) feedback.clear()
            forceCloseEnforcer.onAllowed(currentApp, isLauncher)
            overlayEnforcer.onAllowed(currentApp, isLauncher)
            true
        }
        if (!serviceScope.isActive) return false
        // WindowManager can refuse an overlay even with permission. Retry on
        // the next poll and never acknowledge an action Android rejected.
        val confirmed = if (applied && isScreenUsable() && modes.isNotEmpty() && modes == activeModeIds &&
            rule == BlockDecider.Rule(blockMode, blockedApps) && Settings.canDrawOverlays(this)
        ) Enforcement(modes, rule) else null
        synchronized(confirmationLock) {
            if (command == checkingCommand && command == latestCommand && serviceScope.isActive) {
                mutableEnforcement.value = confirmed
                if (confirmed == null) mutableRecentBlock.value = null
                else if (shouldBlock) mutableRecentBlock.value = currentApp
            }
        }
        // Only fresh, confirmed HOME actions get a card. Never wait for its UI on this worker.
        if (sentHome && confirmed != null && command == checkingCommand && command == latestCommand) {
            val gentle = blockReason(repository.current, currentApp, enforcement = confirmed)?.gentle == true
            feedback.show(gentle) {
                serviceScope.isActive && command == checkingCommand && command == latestCommand &&
                    mutableEnforcement.value == confirmed && mutableRecentBlock.value == currentApp &&
                    isScreenUsable() && Settings.canDrawOverlays(this)
            }
        }
        return true
    }

    /**
     * Count one stats attempt per visit to a blocked app, not one per tick.
     * The same app seen again within [ATTEMPT_GAP_MS] is the same attempt:
     * that covers the overlay sitting over the app, and the few seconds of
     * stale detection after force-close sends the user HOME.
     */
    private fun recordAttemptIfNew(packageName: String) {
        val now = System.currentTimeMillis()
        if (packageName != lastBlockedApp || now - lastBlockedSeenAt > ATTEMPT_GAP_MS) {
            StatsRepository.getInstance(this).recordBlockedAttempt(packageName)
        }
        lastBlockedApp = packageName
        lastBlockedSeenAt = now
    }

    private fun isSystemLauncher(packageName: String): Boolean {
        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
        }
        val resolveInfos = packageManager.queryIntentActivities(intent, 0)
        return resolveInfos.any { it.activityInfo.packageName == packageName }
    }


    private fun createNotification(): Notification {
        val intent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_IMMUTABLE
        )

        val timedDeactivationCount = activeModeIds.count { timedModeDeactivations.containsKey(it) }
        val timedReactivationCount = timedModeReactivations.size

        val titleText = when {
            activeModeIds.isNotEmpty() -> getString(R.string.notif_title_active)
            timedReactivationCount > 0 -> getString(R.string.notif_title_paused)
            else -> getString(R.string.notif_title_monitoring)
        }

        val contentText = if (activeModeIds.isEmpty() && timedReactivationCount == 0) {
            getString(R.string.notif_waiting)
        } else {
            val modeCount = activeModeIds.size + timedReactivationCount
            val manualCount = activeModeIds.count { manuallyActivatedModeIds.contains(it) }
            val scheduleCount = modeCount - manualCount - timedReactivationCount

            fun count(id: Int, n: Int) = resources.getQuantityString(id, n, n)
            val modes = count(R.plurals.notif_mode_count, modeCount)
            val parts = listOfNotNull(
                count(R.plurals.notif_manual_count, manualCount).takeIf { manualCount > 0 },
                count(R.plurals.notif_scheduled_count, scheduleCount).takeIf { scheduleCount > 0 },
                count(R.plurals.notif_paused_count, timedReactivationCount).takeIf { timedReactivationCount > 0 }
            )
            if (parts.isEmpty()) modes
            else getString(R.string.notif_modes_breakdown, modes, parts.joinToString(", "))
        }

        val bigTextStyle = NotificationCompat.BigTextStyle()

        // Resolve mode names and schedule info from the repository
        var resolvedAppState: AppState? = null
        val resolvedNames = if (modeNames.isNotEmpty()) modeNames else {
            try {
                val state = AppStateRepository.getInstance(this).current
                resolvedAppState = state
                state.modes.associate { it.id to it.name }
            } catch (_: Exception) { emptyMap() }
        }

        // Helper to find schedule end time for a mode
        fun getScheduleEndTimeForMode(modeId: String): String? {
            val state = resolvedAppState ?: run {
                try {
                    AppStateRepository.getInstance(this).current.also { resolvedAppState = it }
                } catch (_: Exception) { return null }
            }
            val moment = ScheduleClock.momentOf(System.currentTimeMillis())
            return ScheduleClock.modeHeldUntil(state, modeId, moment)?.let(ScheduleClock::format)
        }

        if (activeModeIds.isNotEmpty() || timedModeReactivations.isNotEmpty()) {
            val details = buildString {
                blockedAppsSummary()?.let { append(it).append("\n\n") }
                if (activeModeIds.isNotEmpty()) {
                    activeModeIds.forEach { modeId ->
                        val name = resolvedNames[modeId]?.uppercase() ?: modeId.take(8)
                        val isManual = manuallyActivatedModeIds.contains(modeId)
                        val isTimed = timedModeDeactivations.containsKey(modeId)
                        val line = if (isTimed) {
                            val endTime = formatNotificationTime(timedModeDeactivations[modeId] ?: 0)
                            getString(
                                if (isManual) R.string.notif_mode_timed_manual else R.string.notif_mode_timed_active,
                                name, endTime
                            )
                        } else if (isManual) {
                            getString(R.string.notif_mode_manual, name)
                        } else {
                            val schedEnd = getScheduleEndTimeForMode(modeId)
                            if (schedEnd != null) getString(R.string.notif_mode_schedule_until, name, schedEnd)
                            else getString(R.string.notif_mode_schedule, name)
                        }
                        append(line).append("\n")
                    }
                }

                if (timedModeReactivations.isNotEmpty()) {
                    if (isNotEmpty()) append("\n")
                    timedModeReactivations.forEach { (modeId, reactivateAt) ->
                        val name = resolvedNames[modeId]?.uppercase() ?: modeId.take(8)
                        append(getString(R.string.notif_mode_resumes, name, formatNotificationTime(reactivateAt))).append("\n")
                    }
                }
            }.trimEnd()
            bigTextStyle.bigText(details)
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(titleText)
            .setContentText(contentText)
            .setStyle(bigTextStyle)
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setContentIntent(pendingIntent)
            .build()
    }

    /**
     * One line saying what is blocked right now, or null when nothing is.
     * Names are listed up to [NOTIFICATION_APP_LIMIT]; past that the line
     * gives the count and points at the app, where the full list lives.
     */
    private fun blockedAppsSummary(): String? {
        if (activeModeIds.isEmpty()) return null
        val names = blockedApps.map { InstalledApps.label(this, it) }.sortedBy { it.lowercase() }
        val listed = names.size <= NOTIFICATION_APP_LIMIT
        return when (blockMode) {
            BlockMode.BLOCK_SELECTED -> when {
                names.isEmpty() -> null
                listed -> getString(R.string.notif_blocking_list, names.joinToString(", "))
                else -> resources.getQuantityString(R.plurals.notif_blocking_count, names.size, names.size)
            }
            BlockMode.ALLOW_SELECTED -> when {
                names.isEmpty() -> getString(R.string.notif_blocking_all)
                listed -> getString(R.string.notif_only_allowed_list, names.joinToString(", "))
                else -> resources.getQuantityString(R.plurals.notif_only_allowed_count, names.size, names.size)
            }
        }
    }

    private fun formatNotificationTime(epochMillis: Long): String {
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = epochMillis }
        return String.format(java.util.Locale.getDefault(), "%02d:%02d:%02d", cal.get(java.util.Calendar.HOUR_OF_DAY), cal.get(java.util.Calendar.MINUTE), cal.get(java.util.Calendar.SECOND))
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notif_channel_description)
        }
        val notificationManager = getSystemService(NotificationManager::class.java)
        notificationManager.createNotificationChannel(channel)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        AppLogger.log("SERVICE", "Task removed - scheduling restart")
        scheduleServiceRestart()
    }

    private fun scheduleServiceRestart() {
        try {
            val appState = AppStateRepository.getInstance(applicationContext).current

            if (StateSyncer.needsMonitoring(appState)) {
                val restartIntent =
                    Intent(applicationContext, ServiceRestartReceiver::class.java)
                val pendingIntent = android.app.PendingIntent.getBroadcast(
                    applicationContext,
                    0,
                    restartIntent,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
                )

                val alarmManager =
                    applicationContext.getSystemService(android.content.Context.ALARM_SERVICE) as android.app.AlarmManager
                com.andebugulin.nfcguard.sync.AlarmDelivery.schedule(
                    alarmManager, System.currentTimeMillis() + 1000, pendingIntent
                )
            }
        } catch (e: Exception) {
            AppLogger.log("SERVICE", "Error scheduling restart: ${e.message}")
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        visits.reset()
        mutableRunning.value = false
        synchronized(confirmationLock) {
            checkingCommand = -1L
            mutableRecentBlock.value = null
            mutableEnforcement.value = null
        }
        AppLogger.log("SERVICE", "BlockerService DESTROYED")

        unregisterReceiver(systemChanges)
        serviceScope.cancel()
        feedback.clear()
        overlayEnforcer.onDestroy()
        forceCloseEnforcer.onDestroy()
        mutableIdle.value = true

        scheduleServiceRestart()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
