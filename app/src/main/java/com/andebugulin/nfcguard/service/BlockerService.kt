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
import com.andebugulin.nfcguard.sync.AlarmDelivery
import com.andebugulin.nfcguard.sync.StateSyncer
import com.andebugulin.nfcguard.ui.MainActivity

import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean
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
    private val phone by lazy { PhonePackages(this) }
    private val feedback = BlockFeedback(this)
    private var blockedApps = setOf<String>()
    private var blockMode = BlockMode.BLOCK_SELECTED
    @Volatile private var activeModeIds = setOf<String>()
    private var manuallyActivatedModeIds = setOf<String>()
    private var timedModeDeactivations = mapOf<String, Long>()
    private var timedModeReactivations = mapOf<String, Long>()
    private var modeNames = mapOf<String, String>()
    /** When each blocked app was last in view. Only the worker uses it. */
    private val blockedSeenAt = HashMap<String, Long>()
    private var blockedInView = emptySet<String>()
    /** The blocked app that was sent Home and has yet to go. Only the worker uses it. */
    private var goingHome: String? = null
    /** The window list has had no app for a while. Set by one check for the next. */
    private var askUsage = false

    // A repeated set of mode IDs can belong to a *new* tap. Only a check made
    // for the latest service command can acknowledge it to the UI.
    @Volatile private var checkingCommand = -1L
    private val monitor = ForegroundMonitor()
    private val windowsChanged: () -> Unit = monitor::requestCheck
    private var deadlineJob: Job? = null

    private val systemChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) {
                feedback.clear()
                visits.reset()
                mutableRecentBlock.value = null
                ForegroundDetectorService.windows?.clear()
            } else phone.forget()
            // Recalculate delays when the wall clock changes, or after the
            // display wakes. The watcher checks overdue timers on startup.
            refreshDeadlines()
            monitor.requestCheck()
        }
    }

    /** An [AudioManager.OnModeChangedListener], which Android has had since version 12. */
    private var ringing: Any? = null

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
        ForegroundDetectorService.onWindowsChanged = windowsChanged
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ringing = AudioManager.OnModeChangedListener { mode ->
                if (mode == AudioManager.MODE_RINGTONE || mode == AudioManager.MODE_IN_CALL) {
                    ForegroundDetectorService.windows?.callStarts()
                    monitor.requestCheck()
                }
            }.also {
                // Unlike mainExecutor, this does not wait behind the next frame.
                getSystemService(AudioManager::class.java).addOnModeChangedListener(Dispatchers.Main.asExecutor(), it)
            }
        }
        serviceScope.launch { guardStart() }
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
                    SLOW_POLL_MS // Retry transient detector errors.
                }
            }
        }
    }

    /**
     * When our process is killed twice within 2 minutes, Android waits 30 minutes before it restarts the service.
     * It also drops every broadcast to us, the watchdog's included. An alarm that starts the service itself still
     * arrives. While the process lives, this keeps moving that alarm ahead.
     */
    internal suspend fun guardStart() {
        val alarms = getSystemService(AlarmManager::class.java)
        val until = android.os.SystemClock.elapsedRealtime() + GUARD_MS
        while (android.os.SystemClock.elapsedRealtime() < until) {
            if (StateSyncer.needsMonitoring(repository.current)) {
                AlarmDelivery.schedule(alarms, System.currentTimeMillis() + GUARD_AHEAD_MS, guard())
            }
            delay(GUARD_AHEAD_MS / 2)
        }
        alarms.cancel(guard())
        ScheduleAlarmReceiver.scheduleWatchdog(this)
    }

    private fun guard() = PendingIntent.getForegroundService(
        this, 0, Intent(this, BlockerService::class.java).setAction(ACTION_GUARD),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val guarding = intent?.action == ACTION_GUARD
        if (guarding && checkingCommand != -1L) return START_STICKY // Nobody killed us.
        if (guarding && !StateSyncer.needsMonitoring(repository.current)) {
            stopSelf()
            return START_NOT_STICKY
        }
        checkingCommand = -1L
        feedback.clear()
        visits.reset()
        mutableIdle.value = false
        mutableEnforcement.value = null
        if (intent == null || guarding) {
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
        ForegroundDetectorService.watchWindows(activeModeIds.isNotEmpty())
        phone.forget()
        if (activeModeIds.isEmpty()) {
            mutableRecentBlock.value = null
            overlayEnforcer.forceHideImmediate()
            ForegroundDetectorService.windows?.clear()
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
        private const val ACTION_GUARD = "com.andebugulin.nfcguard.GUARD"
        private const val GUARD_MS = 150_000L
        private const val GUARD_AHEAD_MS = 10_000L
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

        internal fun beginPause(
            context: Context, app: String, fromOverlay: Boolean,
            length: GentleVisits.Length = GentleVisits.Length.FIVE
        ): GentleVisits.Pause? = if (eligible(context, app)) visits.begin(app, fromOverlay, length) else null

        internal fun dismissRecentBlock(app: String) {
            mutableRecentBlock.compareAndSet(app, null)
        }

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
        /** Gap after which seeing the same blocked app again is a new attempt. */
        private const val ATTEMPT_GAP_MS = 5_000L
        /** Usage events have to be asked for. This leaves time to cover an app within half a second. */
        private const val USAGE_POLL_MS = 200L
        private const val SLOW_POLL_MS = 500L
        /** Main is often busy for 100 ms while apps open and close. Later than this, HOME comes too late as well. */
        private const val MAIN_WAIT_MS = 200L
        private const val OWN_SCREEN_MS = 5_000L
        @Volatile private var ownScreenUntil = 0L

        /**
         * Starting a screen of ours keeps the main thread busy for up to 4 seconds. Window events wait in line
         * behind it, so for that long the worker checks without them.
         */
        internal fun ownScreenStarts() {
            ownScreenUntil = android.os.SystemClock.elapsedRealtime() + OWN_SCREEN_MS
            ForegroundDetectorService.onWindowsChanged?.invoke()
        }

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

    /** What a check found, whichever way it looked. */
    private class Found(
        val blocked: List<String>, val applied: Boolean, val sentHome: Boolean, val otherApp: Boolean, val next: Long,
        /** Nothing was found in front, not even the home screen. */
        val noApp: Boolean = false,
        /** The main thread was too busy to look, so this says little about what is on the screen. */
        val unseen: Boolean = false
    )

    /** Return how long the next check can wait if nothing happens, or null to wait for a request. */
    internal suspend fun checkCurrentApp(): Long? {
        val command = checkingCommand
        val modes = activeModeIds
        val rule = BlockDecider.Rule(blockMode, blockedApps)
        if (modes.isEmpty() || !powerManager.isInteractive) {
            standDown()
            return null
        }
        val locked = keyguardManager.isKeyguardLocked
        if (locked) standDown()
        val windows = checkWindows(command, modes, rule, locked)
        if (locked) {
            windows?.blocked?.let(::recordAttempts)
            // Keep a fallback for devices that omit USER_PRESENT on unlock.
            return windows?.next ?: SLOW_POLL_MS
        }

        val found = windows ?: checkUsage(modes, rule)
        if (found == null) {
            visits.reset()
            mutableEnforcement.value = null
            return USAGE_POLL_MS
        }
        recordAttempts(found.blocked)
        val top = found.blocked.firstOrNull()
        if (top == null) {
            if (found.otherApp) feedback.clear()
            forceCloseEnforcer.onAllowed()
        }
        // The window list covers apps by itself. An overlay can still be up from before accessibility connected.
        if (top == null || windows != null) overlayEnforcer.onAllowed()
        if (!serviceScope.isActive) return null
        // WindowManager can refuse an overlay even with permission. Retry on
        // the next check and never acknowledge an action Android rejected.
        val confirmed = if (found.applied && isScreenUsable() && modes == activeModeIds &&
            rule == BlockDecider.Rule(blockMode, blockedApps) && Settings.canDrawOverlays(this)
        ) Enforcement(modes, rule).takeIf { !found.unseen || it == mutableEnforcement.value } else null
        synchronized(confirmationLock) {
            if (command == checkingCommand && command == latestCommand && serviceScope.isActive) {
                mutableEnforcement.value = confirmed
                if (confirmed == null) mutableRecentBlock.value = null
                else if (top != null) mutableRecentBlock.value = top
            }
        }
        // Only fresh, confirmed HOME actions get a card, and only once the app has gone: building the card
        // takes the main thread, which has a cover to take down first. Never wait for its UI on this worker.
        if (top != null) {
            goingHome = top.takeIf { found.sentHome || it == goingHome }
        } else if (!found.noApp) goingHome?.let { app ->
            goingHome = null
            if (found.otherApp || confirmed == null || command != checkingCommand || command != latestCommand) return@let
            val gentle = blockReason(repository.current, app, enforcement = confirmed)?.gentle == true
            feedback.show(gentle) {
                serviceScope.isActive && command == checkingCommand && command == latestCommand &&
                    mutableEnforcement.value == confirmed && mutableRecentBlock.value == app &&
                    isScreenUsable() && Settings.canDrawOverlays(this)
            }
        }
        return listOfNotNull(
            found.next, visits.remainingVisit(),
            MAIN_WAIT_MS.takeIf { android.os.SystemClock.elapsedRealtime() < ownScreenUntil }
        ).min()
    }

    /** There is nothing to confirm behind the lock screen, and nothing left to explain. */
    private suspend fun standDown() {
        goingHome = null
        feedback.clear()
        visits.reset()
        mutableEnforcement.value = null
        mutableRecentBlock.value = null
        // The last-used app may be blocked but there's nothing to enforce
        // behind the keyguard. Always remove a lingering overlay.
        overlayEnforcer.onAllowed()
    }

    /** The precise way, with accessibility on. Returns null when Android has no window list for us. */
    private suspend fun checkWindows(
        command: Long, modes: Set<String>, rule: BlockDecider.Rule, locked: Boolean
    ): Found? {
        if (!ForegroundDetectorService.isRunning) return null
        val packages = phone.current(rule.blockMode == BlockMode.ALLOW_SELECTED)
        val inFront = if (askUsage) foregroundAppDetector.inFront(packages.launchers).orEmpty() else null
        // Decides who acts. Whichever of the two comes second does nothing.
        val taken = AtomicBoolean()
        // Not a child of this check, which would then have to wait for it.
        val look = serviceScope.async(Dispatchers.Main) {
            // Events that came while Main was busy are still behind us in its queue. Until they are handled,
            // Android gives us the window list from before.
            if (!taken.compareAndSet(false, true)) return@async null
            // Commands, unlocking and screen changes also arrive on Main. If one came first, a new check is due.
            if (command != checkingCommand || modes != activeModeIds || locked != keyguardManager.isKeyguardLocked ||
                !powerManager.isInteractive) return@async Found(emptyList(), false, false, false, next = 0L)
            val state = repository.current
            val look = ForegroundDetectorService.windows?.enforce(
                rule, packages, locked, inFront,
                visiting = { if (it == null) visits.current() else visits.visiting(it, packageName in it) },
                reason = { blockReason(state, it, enforcement = Enforcement(modes, rule)) }
            )
            askUsage = look?.askUsage == true
            look?.run { Found(blocked, applied, sentHome, otherApp, nextLook, noApp) }
        }
        withTimeoutOrNull(MAIN_WAIT_MS) { look.join() }
        if (!look.isCompleted && taken.compareAndSet(false, true)) {
            return goHomeUnseen(command, rule, packages)
        }
        return look.await()
    }

    /**
     * Starting a screen of ours can keep the main thread for seconds, and without it nothing can be covered.
     * Usage events and HOME work from here. Only an app that is alone in front is sent Home, because we can't
     * see what else HOME would close.
     */
    private fun goHomeUnseen(command: Long, rule: BlockDecider.Rule, packages: PhonePackages.Found): Found {
        val inFront = foregroundAppDetector.inFront(packages.launchers).orEmpty()
        // Between two apps there is none in front. That does not end a visit.
        val visiting = if (inFront.isEmpty()) null else visits.visiting(inFront.toSet(), inTouchGrass = packageName in inFront)
        val app = inFront.singleOrNull()?.takeIf {
            // The person may have ended focus or locked the phone. The service hears of it on the main thread.
            isScreenUsable() && command == checkingCommand && command == latestCommand &&
                it != visiting && BlockDecider.blocks(rule, it, packages.launchers + packages.essential)
        }
        val home = ForegroundDetectorService.windows?.sendHomeUnseen(app)
        return Found(
            blocked = listOfNotNull(app), applied = home != ForceCloseEnforcer.HomeResult.FAILED,
            sentHome = home == ForceCloseEnforcer.HomeResult.SENT, otherApp = false, next = 0L,
            noApp = app == null, unseen = true
        )
    }

    /** The other way, from usage events. It knows which apps are in front but not where they are. */
    private suspend fun checkUsage(modes: Set<String>, rule: BlockDecider.Rule): Found? {
        val packages = phone.current(rule.blockMode == BlockMode.ALLOW_SELECTED)
        val inFront = foregroundAppDetector.visible(packages.launchers)
        if (inFront.isEmpty()) return null
        val visiting = visits.visiting(inFront.toSet(), inTouchGrass = packageName in inFront)
        val blocked = inFront.filter { it != visiting && BlockDecider.blocks(rule, it, packages.launchers + packages.essential) }
        val others = inFront - blocked.toSet() - packages.launchers
        // With accessibility on, the window list is only missing for a moment. It has to know about our HOME.
        val home = ForegroundDetectorService.windows?.home ?: forceCloseEnforcer
        var sentHome = false
        val applied = when {
            blocked.isEmpty() -> {
                if (home.settling() == 0L) home.forget()
                true
            }
            // The overlay hides the whole screen, so it must never cover a call, Settings or an allowed app.
            // HOME ends the split screen or pop-up instead. With accessibility on, an overlay has bugs:
            // stuck-on-home on MIUI, disappearing on Samsung.
            others.isNotEmpty() || ForegroundDetectorService.isRunning -> {
                overlayEnforcer.onAllowed()
                val app = blocked.first()
                val result = home.sendHome(app, stillInFront = others.none { it in BlockDecider.CALL_APPS || it in packages.dialers } &&
                    app in foregroundAppDetector.inFront(packages.launchers).orEmpty())
                sentHome = result == ForceCloseEnforcer.HomeResult.SENT && home.tries == 1
                result != ForceCloseEnforcer.HomeResult.FAILED
            }
            else -> {
                feedback.clear()
                overlayEnforcer.block(blocked.first(), repository.current, Enforcement(modes, rule))
            }
        }
        return Found(blocked, applied, sentHome, others.isNotEmpty(), USAGE_POLL_MS)
    }

    /**
     * Count one stats attempt per visit to a blocked app, not one per check.
     * An app that stays in view, or is seen again within [ATTEMPT_GAP_MS], is the same attempt:
     * that covers a cover sitting over the app, and going straight back after HOME.
     */
    private fun recordAttempts(blocked: List<String>) {
        val now = android.os.SystemClock.elapsedRealtime()
        // Checks can be seconds apart, so an app that has just left was in view until now.
        for (app in blockedInView) blockedSeenAt[app] = now
        for (app in blocked) {
            val seen = blockedSeenAt.put(app, now)
            if (app !in blockedInView && (seen == null || now - seen > ATTEMPT_GAP_MS)) {
                AppLogger.log("SERVICE", "BLOCKING: $app (mode=$blockMode)")
                StatsRepository.getInstance(this).recordBlockedAttempt(app)
            }
        }
        blockedInView = blocked.toSet()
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
                if (activeModeIds.isNotEmpty()) {
                    notificationAppSummary(blockedApps, blockMode)?.let { append(it).append("\n\n") }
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
                AlarmDelivery.schedule(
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getSystemService(AudioManager::class.java)
                .removeOnModeChangedListener(ringing as AudioManager.OnModeChangedListener)
        }
        serviceScope.cancel()
        getSystemService(AlarmManager::class.java).cancel(guard())
        if (ForegroundDetectorService.onWindowsChanged === windowsChanged) {
            ForegroundDetectorService.onWindowsChanged = null
            ForegroundDetectorService.watchWindows(false)
            ForegroundDetectorService.windows?.clear()
        }
        feedback.clear()
        overlayEnforcer.onDestroy()
        forceCloseEnforcer.onDestroy()
        mutableIdle.value = true

        scheduleServiceRestart()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

private const val NOTIFICATION_APP_LIMIT = 7

/** Avoid package manager work on the main thread when the notification only shows a count. */
internal fun Context.notificationAppSummary(
    apps: Set<String>,
    mode: BlockMode,
    label: (String) -> String = { InstalledApps.label(this, it) }
): String? {
    val allow = mode == BlockMode.ALLOW_SELECTED
    if (apps.isEmpty()) return if (allow) getString(R.string.notif_blocking_all) else null
    if (apps.size > NOTIFICATION_APP_LIMIT) {
        val count = if (allow) R.plurals.notif_only_allowed_count else R.plurals.notif_blocking_count
        return resources.getQuantityString(count, apps.size, apps.size)
    }
    val names = apps.map(label).sortedBy { it.lowercase() }.joinToString(", ")
    return getString(if (allow) R.string.notif_only_allowed_list else R.string.notif_blocking_list, names)
}
