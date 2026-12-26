package com.andebugulin.nfcguard.ui

import android.app.PendingIntent
import android.content.Intent
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.andebugulin.nfcguard.data.AppLogger
import com.andebugulin.nfcguard.data.AppStateRepository
import com.andebugulin.nfcguard.service.BlockerService
import com.andebugulin.nfcguard.service.watchFocusDeadlines
import com.andebugulin.nfcguard.ui.home.HomeScreen
import com.andebugulin.nfcguard.ui.home.LocalMeadowPreferences
import com.andebugulin.nfcguard.ui.puck.LocalMeadowSeason
import com.andebugulin.nfcguard.ui.puck.LocalMeadowMotion
import com.andebugulin.nfcguard.ui.puck.rememberMeadowPreferences
import com.andebugulin.nfcguard.ui.home.SettingsDialog
import com.andebugulin.nfcguard.ui.info.InfoScreen
import com.andebugulin.nfcguard.ui.modes.ModesScreen
import com.andebugulin.nfcguard.ui.modes.UnlockDurationDialog
import com.andebugulin.nfcguard.ui.modes.UnlockModeInfo
import com.andebugulin.nfcguard.ui.nfc.NfcTagsScreen
import com.andebugulin.nfcguard.ui.puck.NfcAvailability
import com.andebugulin.nfcguard.ui.puck.LocalTagReader
import com.andebugulin.nfcguard.ui.puck.TapFeedbackHost
import com.andebugulin.nfcguard.ui.home.RecoveryFlow
import com.andebugulin.nfcguard.ui.puck.rememberNfcAvailability
import com.andebugulin.nfcguard.ui.schedules.SchedulesScreen
import com.andebugulin.nfcguard.ui.stats.StatsScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

enum class Screen {
    HOME, PUCK_SETUP, CONTROLS, MODES, SCHEDULES, NFC_TAGS, STATS, INFO
}

class MainActivity : ComponentActivity() {
    private var nfcAdapter: NfcAdapter? = null
    private var pendingIntent: PendingIntent? = null
    private var scannedNfcTagId = mutableStateOf<String?>(null)
    var nfcRegistrationMode = mutableStateOf(false)
    // The registration tests supply a simulated reader on emulators without an NFC adapter.
    internal var tagReaderStatus by mutableStateOf<NfcAvailability?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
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

        nfcAdapter = NfcAdapter.getDefaultAdapter(this)
        pendingIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, javaClass).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_MUTABLE
        )

        setContent {
            MinimalistTheme {
                val viewModel: GuardianViewModel = viewModel()
                val meadow = rememberMeadowPreferences()
                CompositionLocalProvider(
                    LocalMeadowPreferences provides meadow,
                    LocalMeadowSeason provides meadow.effectiveSeason,
                    LocalMeadowMotion provides meadow.motion
                ) {
                    MainNavigation(
                        viewModel = viewModel,
                        scannedNfcTagId = scannedNfcTagId,
                        nfcRegistrationMode = nfcRegistrationMode,
                        tagReaderStatus = tagReaderStatus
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
        if (savedInstanceState == null) handleNfcIntent(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNfcIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        nfcAdapter?.enableForegroundDispatch(this, pendingIntent, null, null)
        val state = AppStateRepository.getInstance(this).current
        com.andebugulin.nfcguard.sync.StateSyncer.reconcileRunningBlock(this, state)
    }

    override fun onPause() {
        super.onPause()
        nfcAdapter?.disableForegroundDispatch(this)
    }

    private fun handleNfcIntent(intent: Intent?) {
        if (intent?.action == NfcAdapter.ACTION_TAG_DISCOVERED ||
            intent?.action == NfcAdapter.ACTION_TECH_DISCOVERED ||
            intent?.action == NfcAdapter.ACTION_NDEF_DISCOVERED
        ) {
            val tag: Tag? = intent.getParcelableExtra(NfcAdapter.EXTRA_TAG)
            tag?.let {
                val tagId = it.id.joinToString("") { byte -> "%02x".format(byte) }
                android.util.Log.d("NFC_SCAN", "NFC tag received")
                AppLogger.log("NFC", "NFC tag received")

                scannedNfcTagId.value = tagId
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
    scannedNfcTagId: MutableState<String?>,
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
    fun navigate(screen: Screen) {
        if (screen != route.last()) route = route + screen
    }
    fun goBack() {
        if (route.size <= 1) return
        screenState.removeState(route.last().name)
        route = route.dropLast(1)
    }
    val appState by viewModel.appState.collectAsState()
    val pendingUnlock by viewModel.pendingUnlock.collectAsState()
    val log by viewModel.statsLog.collectAsState()
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    var recoveryOpen by remember { mutableStateOf(false) }

    // Consume the scan even when nothing is active: it may start a toggle mode.
    LaunchedEffect(scannedNfcTagId.value) {
        val tagId = scannedNfcTagId.value
        if (tagId != null && !nfcRegistrationMode.value) {
            scannedNfcTagId.value = null
            if (!setupPending) viewModel.handleNfcTag(tagId)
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
            CompositionLocalProvider(LocalTagReader provides tagReaderStatus) {
                screenState.SaveableStateProvider(currentScreen.name) {
                    when (currentScreen) {
                        Screen.HOME -> {
                            com.andebugulin.nfcguard.ui.puck.PuckHome(
                                state = appState,
                                log = log,
                                onSetup = { navigate(Screen.PUCK_SETUP) },
                                onModes = { navigate(Screen.MODES) },
                                onStats = { navigate(Screen.STATS) },
                                onSettings = { settingsOpen = true },
                                onRecover = { recoveryOpen = true },
                                onControls = { navigate(Screen.CONTROLS) }
                            )
                        }
                        Screen.PUCK_SETUP -> com.andebugulin.nfcguard.ui.puck.PuckSetup(
                            viewModel = viewModel,
                            state = appState,
                            scannedTag = scannedNfcTagId,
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
                            scannedNfcTagId = scannedNfcTagId,
                            nfcRegistrationMode = nfcRegistrationMode
                        )
                        Screen.SCHEDULES -> SchedulesScreen(
                            viewModel = viewModel,
                            onModes = { navigate(Screen.MODES) },
                            onBack = ::goBack
                        )
                        Screen.NFC_TAGS -> NfcTagsScreen(
                            nfc = rememberNfcAvailability(),
                            viewModel = viewModel,
                            onModes = { navigate(Screen.MODES) },
                            scannedNfcTagId = scannedNfcTagId,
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
            if (settingsOpen) SettingsDialog(viewModel, appState, initialPermissions = true) {
                settingsOpen = false
            }
            if (recoveryOpen) RecoveryFlow(viewModel, appState) { recoveryOpen = false }
            TapFeedbackHost(viewModel.taps, log.completedPuckSessions) { settingsOpen = true }
        }
    }
}
