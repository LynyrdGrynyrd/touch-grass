package com.andebugulin.nfcguard.ui

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.data.AppLogger
import com.andebugulin.nfcguard.data.AppStateRepository
import com.andebugulin.nfcguard.service.BlockerService
import com.andebugulin.nfcguard.service.watchFocusDeadlines
import com.andebugulin.nfcguard.ui.components.GuardianDialog
import com.andebugulin.nfcguard.ui.components.GuardianType
import com.andebugulin.nfcguard.ui.home.HomeScreen
import com.andebugulin.nfcguard.ui.home.LocalMeadowPreferences
import com.andebugulin.nfcguard.ui.home.RecentBlock
import com.andebugulin.nfcguard.ui.home.RecoveryFlow
import com.andebugulin.nfcguard.ui.home.SettingsDialog
import com.andebugulin.nfcguard.ui.info.InfoScreen
import com.andebugulin.nfcguard.ui.modes.ModesScreen
import com.andebugulin.nfcguard.ui.modes.UnlockDurationDialog
import com.andebugulin.nfcguard.ui.modes.UnlockModeInfo
import com.andebugulin.nfcguard.ui.nfc.NfcTagsScreen
import com.andebugulin.nfcguard.ui.nfc.StickerTrialScreen
import com.andebugulin.nfcguard.ui.nfc.TapCheckScreen
import com.andebugulin.nfcguard.ui.nfc.TapResponsesScreen
import com.andebugulin.nfcguard.ui.puck.LocalMeadowMotion
import com.andebugulin.nfcguard.ui.puck.LocalMeadowSeason
import com.andebugulin.nfcguard.ui.puck.LocalTagReader
import com.andebugulin.nfcguard.ui.puck.LocalTapOptions
import com.andebugulin.nfcguard.ui.puck.LocalTimerSetup
import com.andebugulin.nfcguard.ui.puck.NfcAvailability
import com.andebugulin.nfcguard.ui.puck.TapFeedbackHost
import com.andebugulin.nfcguard.ui.puck.TapOptions
import com.andebugulin.nfcguard.ui.puck.rememberMeadowPreferences
import com.andebugulin.nfcguard.ui.puck.rememberNfcAvailability
import com.andebugulin.nfcguard.ui.schedules.SchedulesScreen
import com.andebugulin.nfcguard.ui.stats.StatsScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

enum class Screen {
    HOME, PUCK_SETUP, CONTROLS, MODES, SCHEDULES, NFC_TAGS, STATS, INFO, TAP_CHECK, TAP_RESPONSES, REPLACE_STICKER
}

class MainActivity : ComponentActivity() {
    private var nfcAdapter: NfcAdapter? = null
    private var pendingIntent: PendingIntent? = null
    private var readerStatus by mutableStateOf<NfcAvailability?>(null)
    private val guardian by viewModels<GuardianViewModel>()
    var nfcRegistrationMode = mutableStateOf(false)
    // The registration tests supply a simulated reader on emulators without an NFC adapter.
    internal var tagReaderStatus by mutableStateOf<NfcAvailability?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        val receivedAt = SystemClock.elapsedRealtime()
        BlockerService.ownScreenStarts()
        super.onCreate(savedInstanceState)

        // Initialize logger first
        AppLogger.init(this)

        // MinimalistTheme is always dark (darkColorScheme, no system-theme branch),
        // so pin the bar styles to dark instead of the default auto(): auto() would
        // pick dark icons on a light-mode device and make them invisible on our
        // dark background.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )

        pendingIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, javaClass).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_MUTABLE
        )

        setContent {
            MinimalistTheme {
                val meadow = rememberMeadowPreferences()
                CompositionLocalProvider(
                    LocalTapOptions provides remember { TapOptions(applicationContext) },
                    LocalMeadowPreferences provides meadow,
                    LocalMeadowSeason provides meadow.effectiveSeason,
                    LocalMeadowMotion provides meadow.motion
                ) {
                    MainNavigation(
                        viewModel = guardian,
                        nfcRegistrationMode = nfcRegistrationMode,
                        tagReaderStatus = tagReaderStatus ?: readerStatus
                    )
                }
            }
        }

        // Notification permission (Android 13+) is requested as an explained,
        // optional step inside the permission onboarding flow — not fired
        // blindly at launch, where it lands before the user knows what it's for.

        // Only cover deadlines while the UI is visible and the service is absent.
        // The service and AlarmManager own background recovery.
        lifecycleScope.launch(Dispatchers.Default) {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                BlockerService.running.collectLatest { running ->
                    if (!running) watchFocusDeadlines(applicationContext)
                }
            }
        }
        if (savedInstanceState == null) handleNfcIntent(intent, receivedAt)
    }

    override fun onNewIntent(intent: Intent?) {
        val receivedAt = SystemClock.elapsedRealtime()
        super.onNewIntent(intent)
        setIntent(intent)
        handleNfcIntent(intent, receivedAt)
    }

    override fun onResume() {
        super.onResume()
        ContextCompat.registerReceiver(this, adapterChanges,
            IntentFilter(NfcAdapter.ACTION_ADAPTER_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED)
        refreshReader()
        val state = AppStateRepository.getInstance(this).current
        com.andebugulin.nfcguard.sync.StateSyncer.reconcileRunningBlock(this, state)
    }

    override fun onStop() {
        if (!isChangingConfigurations) guardian.taps.onBackground()
        super.onStop()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        guardian.taps.stayHere()
    }

    override fun onPause() {
        guardian.taps.stayHere()
        unregisterReceiver(adapterChanges)
        runCatching { nfcAdapter?.disableForegroundDispatch(this) }
        nfcAdapter = null
        super.onPause()
    }

    private val adapterChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            refreshReader()
        }
    }

    private fun refreshReader() {
        // The NFC service can restart while the screen stays open, including from Quick Settings.
        readerStatus = runCatching {
            val adapter = NfcAdapter.getDefaultAdapter(this)
            when {
                adapter == null -> NfcAvailability.UNAVAILABLE
                !adapter.isEnabled -> {
                    runCatching { nfcAdapter?.disableForegroundDispatch(this) }
                    nfcAdapter = null
                    NfcAvailability.OFF
                }
                else -> {
                    if (adapter !== nfcAdapter) adapter.enableForegroundDispatch(this, pendingIntent, null, null)
                    nfcAdapter = adapter
                    NfcAvailability.READY
                }
            }
        }.getOrElse {
            nfcAdapter = null
            AppLogger.log("NFC", "Reader unavailable")
            NfcAvailability.UNAVAILABLE
        }
    }

    internal fun deliverTagId(id: ByteArray?, receivedAt: Long = SystemClock.elapsedRealtime()) {
        guardian.scans.deliver(id?.joinToString("") { "%02x".format(it) }.orEmpty(), receivedAt)
    }

    private fun handleNfcIntent(intent: Intent?, receivedAt: Long) {
        if (intent?.action == NfcAdapter.ACTION_TAG_DISCOVERED ||
            intent?.action == NfcAdapter.ACTION_TECH_DISCOVERED ||
            intent?.action == NfcAdapter.ACTION_NDEF_DISCOVERED
        ) {
            val tag = runCatching {
                IntentCompat.getParcelableExtra(intent, NfcAdapter.EXTRA_TAG, Tag::class.java)
            }.getOrNull()
            val id = tag?.id
            deliverTagId(id, receivedAt)
            // An NFC launch is consumed once. Do not retain the raw Tag in the Activity.
            setIntent(Intent(this, MainActivity::class.java))
            if (tag != null && id != null && id.isNotEmpty()) {
                // Ask the controller to wait for removal. Some devices only support the software gate.
                runCatching {
                    // A cold launch or onNewIntent can precede onResume.
                    (nfcAdapter ?: NfcAdapter.getDefaultAdapter(this))?.ignore(tag, 300, null, null)
                }
            }
        }
    }

}

@Composable
fun MinimalistTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            background = GuardianTheme.BackgroundPrimary,
            surface = GuardianTheme.BackgroundSurface,
            primary = GuardianTheme.ButtonPrimary,
            onPrimary = GuardianTheme.ButtonPrimaryText,
            secondary = GuardianTheme.TextSecondary,
            surfaceVariant = GuardianTheme.BackgroundSurfaceVariant,
            onSurfaceVariant = GuardianTheme.TextSecondary,
            outline = GuardianTheme.BorderUnfocused,
            onBackground = GuardianTheme.TextPrimary,
            onSurface = GuardianTheme.TextPrimary,
        ),
        content = content
    )
}

@Composable
internal fun MainNavigation(
    viewModel: GuardianViewModel,
    nfcRegistrationMode: MutableState<Boolean>,
    tagReaderStatus: NfcAvailability? = null
) {
    val context = LocalContext.current
    var setupPending by rememberSaveable {
        mutableStateOf(com.andebugulin.nfcguard.ui.onboarding.needsOnboarding(context))
    }
    // Modes is reachable from Home, All controls, Schedules and Tags. Keep
    // the path and the previous screen's scroll position across rotation.
    var route by rememberSaveable { mutableStateOf(listOf(Screen.HOME)) }
    val screenState = rememberSaveableStateHolder()
    val currentScreen = route.last()
    var timerSetup by rememberSaveable { mutableStateOf(false) }
    val registrationScan = remember { mutableStateOf<String?>(null) }
    fun discardPracticeReads() {
        viewModel.scans.discard()?.let(viewModel.practice::ignoreRead)
    }
    fun navigate(screen: Screen) {
        viewModel.taps.closeFinish()
        if (screen == Screen.TAP_RESPONSES) discardPracticeReads()
        if (screen == Screen.TAP_CHECK) {
            viewModel.scans.discard()
            registrationScan.value = null
            viewModel.practice.begin()
            viewModel.taps.dismiss()
        }
        if (screen != route.last()) route = route + screen
    }
    fun goBack() {
        if (route.size <= 1) return
        if (route.last() == Screen.REPLACE_STICKER && !viewModel.closeReplacement()) return
        if (route.last() == Screen.TAP_RESPONSES) discardPracticeReads()
        if (route.last() == Screen.TAP_CHECK) {
            discardPracticeReads()
            viewModel.practice.finish(SystemClock.elapsedRealtime())
        }
        screenState.removeState(route.last().name)
        route = route.dropLast(1)
    }
    val appState by viewModel.appState.collectAsState()
    val pendingUnlock by viewModel.pendingUnlock.collectAsState()
    val log by viewModel.statsLog.collectAsState()
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    var recoveryOpen by remember { mutableStateOf(false) }

    val completed by viewModel.taps.finish.collectAsState()
    val clearHome = !setupPending && currentScreen == Screen.HOME && !settingsOpen && !recoveryOpen &&
        pendingUnlock == null && !nfcRegistrationMode.value
    StorageRecoveryPrompt(enabled = clearHome)
    if (pendingUnlock == null && !recoveryOpen && !settingsOpen) {
        ResumeConflictNotice(viewModel, appState)
    }
    val showEnd = clearHome && appState.activeModes.isEmpty() && LocalTapOptions.current?.recap != false
    LaunchedEffect(completed, showEnd) {
        if (!showEnd && completed != null) viewModel.taps.closeFinish()
    }

    // Consume distinct events in receipt order. Gaps use Android delivery time,
    // even if a slow composition or service update delayed handling the scan.
    LaunchedEffect(viewModel, nfcRegistrationMode) {
        viewModel.scans.collect { id, now ->
            if (setupPending) return@collect
            val practice = viewModel.practice
            when {
                route.last() == Screen.REPLACE_STICKER -> viewModel.replacement.value?.read(id, now)
                route.last() == Screen.TAP_CHECK ->
                    practice.read(id, viewModel.appState.value.nfcTags.find { it.id == id }?.name, now)
                route.last() == Screen.TAP_RESPONSES -> practice.ignoreRead(now)
                practice.consumeExitEcho(now) -> Unit
                id.isBlank() -> viewModel.taps.unreadable()
                nfcRegistrationMode.value -> registrationScan.value = id
                else -> viewModel.handleNfcTag(id, receivedAt = now)
            }
        }
    }

    // Show unlock duration dialog when pending
    pendingUnlock?.let { pending ->
        val unlockModes = pending.modeIds.mapNotNull { id ->
            val mode = appState.modes.find { it.id == id }
            if (mode != null) UnlockModeInfo(id, mode.name, pending.modeLimits[id])
            else null
        }
        // A new scan must not inherit the previous tag's duration or selected modes.
        key(pending) {
            UnlockDurationDialog(
                modes = unlockModes,
                onDismiss = { viewModel.dismissUnlock() },
                onConfirm = { reactivateAtMillis, selectedModeIds ->
                    viewModel.confirmUnlock(reactivateAtMillis, selectedModeIds)
                }
            )
        }
    }

    BackHandler(enabled = !setupPending && route.size > 1, onBack = ::goBack)

    Box(modifier = Modifier.fillMaxSize().background(GuardianTheme.BackgroundPrimary)) {
        if (setupPending) {
            val challengeSeconds by viewModel.challengeDurationSeconds.collectAsState()
            com.andebugulin.nfcguard.ui.onboarding.OnboardingFlow(
                onComplete = { setupPending = false },
                startAtPermissions = true,
                challengeSeconds = challengeSeconds
            )
        } else {
            val destination: @Composable () -> Unit = {
                screenState.SaveableStateProvider(currentScreen.name) {
                    when (currentScreen) {
                        Screen.HOME -> {
                            com.andebugulin.nfcguard.ui.puck.PuckHome(
                                state = appState,
                                log = log,
                                finish = completed.takeIf { showEnd },
                                onDone = viewModel.taps::dismiss,
                                onSetup = {
                                    timerSetup = false
                                    navigate(Screen.PUCK_SETUP)
                                },
                                onTryTimer = {
                                    timerSetup = true
                                    navigate(Screen.PUCK_SETUP)
                                },
                                onModes = { navigate(Screen.MODES) },
                                onStats = { navigate(Screen.STATS) },
                                onSettings = { settingsOpen = true },
                                onRecover = { recoveryOpen = true },
                                onPractice = { navigate(Screen.TAP_CHECK) },
                                onControls = { navigate(Screen.CONTROLS) }
                            )
                        }
                        Screen.PUCK_SETUP -> com.andebugulin.nfcguard.ui.puck.PuckSetup(
                            viewModel = viewModel,
                            state = appState,
                            scannedTag = registrationScan,
                            onPractice = { navigate(Screen.TAP_CHECK) },
                            isRegistering = nfcRegistrationMode,
                            onReviewPermissions = { settingsOpen = true },
                            onRecover = { recoveryOpen = true },
                            onClose = ::goBack
                        )
                        Screen.CONTROLS -> HomeScreen(
                            viewModel = viewModel,
                            onNavigate = { screen -> if (screen == Screen.HOME) goBack() else navigate(screen) }
                        )
                        Screen.MODES -> ModesScreen(
                            viewModel = viewModel,
                            onBack = ::goBack,
                            scannedNfcTagId = registrationScan,
                            nfcRegistrationMode = nfcRegistrationMode
                        )
                        Screen.SCHEDULES -> SchedulesScreen(
                            viewModel = viewModel,
                            onModes = { navigate(Screen.MODES) },
                            onBack = ::goBack
                        )
                        Screen.TAP_CHECK -> {
                            val practice = viewModel.practice
                            val reader = rememberNfcAvailability()
                            if (practice.trial.active) {
                                fun leaveTrial() {
                                    discardPracticeReads()
                                    practice.endTrial()
                                }
                                BackHandler(onBack = ::leaveTrial)
                                StickerTrialScreen(practice.trial, reader, onBack = ::leaveTrial)
                            } else {
                                TapCheckScreen(
                                    result = practice.result,
                                    nfc = reader,
                                    onReset = practice::clear,
                                    onBack = ::goBack,
                                    onTrial = {
                                        discardPracticeReads()
                                        practice.beginTrial()
                                    },
                                    onResponses = { navigate(Screen.TAP_RESPONSES) }
                                )
                            }
                        }
                        Screen.TAP_RESPONSES -> {
                            val responses by viewModel.taps.responses.collectAsState()
                            TapResponsesScreen(responses, viewModel.taps::clearResponses, ::goBack)
                        }
                        Screen.REPLACE_STICKER -> {
                            val swap by viewModel.replacement.collectAsState()
                            val duration by viewModel.challengeDurationSeconds.collectAsState()
                            com.andebugulin.nfcguard.ui.nfc.ReplaceStickerScreen(
                                swap, rememberNfcAvailability(), duration, ::goBack,
                                onSave = viewModel::saveReplacement,
                                onRefresh = viewModel::beginReplacement
                            )
                        }
                        Screen.NFC_TAGS -> NfcTagsScreen(
                            onReplace = { id ->
                                registrationScan.value = null
                                viewModel.beginReplacement(id)
                                navigate(Screen.REPLACE_STICKER)
                            },
                            onPractice = { navigate(Screen.TAP_CHECK) },
                            nfc = rememberNfcAvailability(),
                            viewModel = viewModel,
                            onModes = { navigate(Screen.MODES) },
                            scannedNfcTagId = registrationScan,
                            nfcRegistrationMode = nfcRegistrationMode,
                            onBack = ::goBack
                        )
                        Screen.STATS -> StatsScreen(
                            viewModel = viewModel,
                            onBack = ::goBack
                        )
                        Screen.INFO -> InfoScreen(
                            onBack = ::goBack
                        )
                    }
                }
            }
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    CompositionLocalProvider(
                        LocalTagReader provides tagReaderStatus,
                        LocalTimerSetup provides timerSetup,
                        content = destination
                    )
                }
                // Keep the restored destination (and any unsaved edits) under the explanation.
                if (currentScreen != Screen.HOME && currentScreen != Screen.CONTROLS &&
                    !nfcRegistrationMode.value && appState.activeModes.isNotEmpty()
                ) RecentBlock(appState, shortcut = true)
            }
            if (settingsOpen) SettingsDialog(viewModel, appState, initialPermissions = true) {
                settingsOpen = false
            }
            if (recoveryOpen) RecoveryFlow(viewModel, appState) { recoveryOpen = false }
            TapFeedbackHost(viewModel.taps, log.completedPuckSessions,
                allowHome = clearHome && LocalTapOptions.current?.returnHome == true,
                showingFinish = showEnd && completed != null) { settingsOpen = true }
        }
    }
}

@Composable
private fun ResumeConflictNotice(viewModel: GuardianViewModel, state: AppState) {
    val conflict by viewModel.resumeConflict.collectAsState()
    val request = conflict ?: return
    val mode = state.modes.find { it.id == request.modeId }
    val others = state.modes.filter { it.id in state.activeModes && it.blockMode != mode?.blockMode }
    val now by visibleClock(listOf(request.deadline))
    if (mode == null || others.isEmpty() || now >= request.deadline ||
        state.timedModeReactivations[request.modeId] != request.deadline) {
        LaunchedEffect(request) { viewModel.dismissResumeConflict() }
        return
    }
    GuardianDialog(
        title = stringResource(R.string.resume_conflict_title),
        confirmLabel = stringResource(R.string.tg_done),
        onConfirm = viewModel::dismissResumeConflict
    ) {
        Text(stringResource(R.string.resume_conflict_body, others.joinToString { it.name }, mode.name),
            style = GuardianType.Body, color = GuardianTheme.TextPrimary,
            modifier = Modifier.verticalScroll(rememberScrollState()))
    }
}
