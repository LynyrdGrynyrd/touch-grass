package com.andebugulin.nfcguard.ui.safety

import com.andebugulin.nfcguard.R
import androidx.compose.ui.res.stringResource
import com.andebugulin.nfcguard.ui.GuardianTheme
import com.andebugulin.nfcguard.ui.TestTags

import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.andebugulin.nfcguard.ui.components.FitText
import com.andebugulin.nfcguard.ui.components.GuardianType
import androidx.compose.ui.platform.testTag
import java.util.Locale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay

/**
 * Safe Regime Challenge Dialog.
 *
 * Requires the user to remain attentive for 1.5 minutes before allowing
 * a potentially bypass-enabling action. Every 15 seconds a button appears
 * that the user must press within 5 seconds, otherwise the challenge
 * fails and the action is cancelled.
 *
 * Design rationale: an impulsive user (e.g. during an addiction craving)
 * is unlikely to stay focused for 1.5 solid minutes, making it very hard
 * to bypass the blocker in a moment of weakness.
 *
 * The timer lives here; everything visible lives in [SafeRegimeChallengeBody],
 * which onboarding also renders so the user meets this exact screen before
 * they ever need it.
 */
@Composable
fun SafeRegimeChallengeDialog(
    actionDescription: String,
    onComplete: () -> Unit,
    onCancel: () -> Unit,
    totalDurationSeconds: Int = 90 // default 1.5 minutes; configurable in Settings
) {
    val waitPhaseSeconds = 15     // seconds of passive waiting per cycle
    val checkPhaseSeconds = 5     // seconds the user has to press

    var totalSecondsLeft by remember { mutableIntStateOf(totalDurationSeconds) }
    var cycleSecondsLeft by remember { mutableIntStateOf(waitPhaseSeconds) }
    var inCheckPhase by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var completed by remember { mutableStateOf(false) }
    var checksCompleted by remember { mutableIntStateOf(0) }

    // Note: the number of attention checks isn't fixed — pressing quickly fits
    // more cycles into the total time — so we show checks *passed*, never a
    // total to chase (a misleading "x / 4" let fast tappers overshoot to 5/4).

    // Main timer tick — 1 second resolution
    LaunchedEffect(failed, completed) {
        if (failed || completed) return@LaunchedEffect
        while (totalSecondsLeft > 0) {
            delay(1000)
            totalSecondsLeft--
            cycleSecondsLeft--

            if (cycleSecondsLeft <= 0) {
                if (!inCheckPhase) {
                    // Wait phase ended → start attention check
                    inCheckPhase = true
                    cycleSecondsLeft = checkPhaseSeconds
                } else {
                    // Check phase expired without press → FAIL
                    failed = true
                    return@LaunchedEffect
                }
            }
        }
        // 1.5 minutes passed with all checks — success
        completed = true
        onComplete()
    }

    Dialog(
        onDismissRequest = { /* prevent accidental dismiss */ },
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false
        )
    ) {
        SafeRegimeChallengeBody(
            actionDescription = actionDescription,
            totalSecondsLeft = totalSecondsLeft,
            totalDurationSeconds = totalDurationSeconds,
            cycleSecondsLeft = cycleSecondsLeft,
            inCheckPhase = inCheckPhase,
            failed = failed,
            checksPassed = checksCompleted,
            onPress = {
                if (inCheckPhase) {
                    checksCompleted++
                    inCheckPhase = false
                    cycleSecondsLeft = waitPhaseSeconds
                }
            },
            onFailedAction = onCancel,
            onCancel = onCancel,
            modifier = Modifier.fillMaxWidth().padding(16.dp)
        )
    }
}

/**
 * Everything the challenge looks like, with none of its timing.
 *
 * Split out of [SafeRegimeChallengeDialog] so the onboarding safety page can
 * show the genuine article — same header, countdown, progress, amber PRESS NOW
 * panel and red failure state — driven by a faster demo clock. Earlier attempts
 * rebuilt an approximation of this screen by hand, which meant onboarding
 * taught something subtly different from what the user would later meet.
 */
@Composable
fun SafeRegimeChallengeBody(
    actionDescription: String,
    totalSecondsLeft: Int,
    totalDurationSeconds: Int,
    cycleSecondsLeft: Int,
    inCheckPhase: Boolean,
    failed: Boolean,
    checksPassed: Int,
    onPress: () -> Unit,
    onFailedAction: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    failedActionLabel: String = stringResource(R.string.home_close),
    /** Null hides the bail-out entirely — onboarding has nothing to abandon. */
    cancelLabel: String? = stringResource(R.string.safety_give_up)
) {
    Surface(
        modifier = modifier
            .border(
                width = GuardianTheme.DialogBorderWidth,
                color = if (failed) GuardianTheme.Error else if (inCheckPhase) GuardianTheme.WarningAccent else GuardianTheme.DialogBorderWarning,
                shape = RoundedCornerShape(16.dp)
            ),
        shape = RoundedCornerShape(16.dp),
        color = GuardianTheme.ButtonSecondary
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Give the response and exit controls first claim on the available height.
            // The preview already lives inside the tour's scrolling page.
            val details = if (cancelLabel == null) Modifier else {
                val scroll = key(failed) { rememberScrollState() }
                Modifier.weight(1f, fill = false).verticalScroll(scroll)
            }
            Column(
                modifier = details.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Header
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        Icons.Default.Shield,
                        contentDescription = null,
                        tint = GuardianTheme.Warning,
                        modifier = Modifier.size(24.dp)
                    )
                    Text(
                        stringResource(R.string.home_safe_regime),
                        modifier = Modifier.semantics { heading() },
                        fontWeight = FontWeight.Black,
                        letterSpacing = 2.sp,
                        fontSize = 18.sp,
                        color = GuardianTheme.TextPrimary
                    )
                }

                if (failed) {
                    // Announce the result above any long list of modes in the action description.
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = GuardianTheme.ErrorDark
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = null,
                                tint = GuardianTheme.ErrorText,
                                modifier = Modifier.size(24.dp)
                            )
                            Text(
                                stringResource(R.string.safety_challenge_failed),
                                modifier = Modifier.testTag(TestTags.Challenge.FAILED).semantics {
                                    if (cancelLabel != null) liveRegion = LiveRegionMode.Assertive
                                },
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Black,
                                color = GuardianTheme.ErrorText,
                                textAlign = TextAlign.Center
                            )
                            Text(
                                stringResource(R.string.safety_you_didnt_press_in_time),
                                fontSize = 11.sp,
                                color = GuardianTheme.ErrorText,
                                letterSpacing = 0.5.sp,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }

                // Action description
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = GuardianTheme.WarningBackground
                ) {
                    Text(
                        actionDescription,
                        fontSize = 11.sp,
                        color = GuardianTheme.Warning,
                        letterSpacing = 0.5.sp,
                        modifier = Modifier.padding(12.dp),
                        textAlign = TextAlign.Center
                    )
                }

                if (!failed) {
                    // Big countdown
                    val minutes = totalSecondsLeft / 60
                    val seconds = totalSecondsLeft % 60
                    FitText(
                        String.format(Locale.getDefault(Locale.Category.FORMAT), "%d:%02d", minutes, seconds),
                        style = GuardianType.Countdown.copy(letterSpacing = 0.sp),
                        maxLines = 1,
                        color = if (inCheckPhase) GuardianTheme.WarningAccent else GuardianTheme.TextPrimary
                    )

                    // Progress
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = GuardianTheme.BackgroundSurface
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            LinearProgressIndicator(
                                progress = {
                                    1f - (totalSecondsLeft.toFloat() / totalDurationSeconds)
                                },
                                modifier = Modifier.fillMaxWidth().height(4.dp),
                                color = GuardianTheme.ButtonPrimary,
                                trackColor = GuardianTheme.ButtonDisabledContainer
                            )
                            Text(
                                stringResource(R.string.safety_checks_passed, checksPassed),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = GuardianTheme.TextSecondary,
                                letterSpacing = 1.sp
                            )
                        }
                    }
                }
            }

            if (failed) {
                Button(
                    onClick = onFailedAction,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = GuardianTheme.BackgroundSurface,
                        contentColor = GuardianTheme.TextPrimary
                    ),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Text(failedActionLabel, textAlign = TextAlign.Center, fontWeight = FontWeight.Bold)
                }
            } else {
                // Check phase or wait phase
                if (inCheckPhase) {
                    // Focus once when the control appears. The ticking text is outside
                    // the live region so it cannot interrupt the prompt every second.
                    val respond = remember { FocusRequester() }
                    if (cancelLabel != null) {
                        LaunchedEffect(Unit) { respond.requestFocus() }
                    }
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = Color(0xFF332200)
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                stringResource(R.string.safety_press_now, cycleSecondsLeft),
                                fontSize = 14.sp, fontWeight = FontWeight.Black,
                                textAlign = TextAlign.Center, color = GuardianTheme.WarningAccent
                            )
                            Button(
                                onClick = onPress,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = GuardianTheme.WarningAccent,
                                    contentColor = Color.Black
                                ),
                                shape = RoundedCornerShape(16.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                                    .focusRequester(respond)
                                    .testTag(TestTags.Challenge.PRESS)
                                    .semantics {
                                        if (cancelLabel != null) liveRegion = LiveRegionMode.Assertive
                                    }
                            ) {
                                Text(
                                    stringResource(R.string.safety_im_here),
                                    fontSize = 16.sp, fontWeight = FontWeight.Black,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                } else {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = GuardianTheme.BackgroundSurface
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                stringResource(R.string.safety_waiting),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = GuardianTheme.TextSecondary,
                                letterSpacing = 2.sp
                            )
                            Text(
                                stringResource(R.string.safety_next_check_in, cycleSecondsLeft),
                                fontSize = 10.sp,
                                color = GuardianTheme.TextTertiary,
                                letterSpacing = 0.5.sp
                            )
                        }
                    }
                }

                if (cancelLabel != null) {
                    TextButton(
                        onClick = onCancel,
                        modifier = Modifier.heightIn(min = 48.dp).testTag(TestTags.Challenge.GIVE_UP),
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = GuardianTheme.TextSecondary
                        )
                    ) {
                        Text(cancelLabel, textAlign = TextAlign.Center, fontSize = 14.sp)
                    }
                }
            }
        }
    }
}
