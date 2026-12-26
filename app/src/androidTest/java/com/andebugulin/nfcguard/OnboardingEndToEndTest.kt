package com.andebugulin.nfcguard

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import com.andebugulin.nfcguard.data.Permissions
import com.andebugulin.nfcguard.harness.GuardianHarness
import com.andebugulin.nfcguard.harness.HomeRobot
import com.andebugulin.nfcguard.harness.OnboardingRobot
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Touch Grass opens directly on permissions. The optional upstream tour is tested separately. */
class OnboardingEndToEndTest {

    @get:Rule val compose = createEmptyComposeRule()

    private lateinit var harness: GuardianHarness

    @Before fun setUp() {
        harness = GuardianHarness(compose)
        harness.resetToFirstRun()
    }

    @After fun tearDown() {
        harness.close()
        harness.resetToOnboardedHome()
    }

    @Test fun rotatingDuringPermissionSetupDoesNotCompleteIt() {
        val activity = harness.launch()
        OnboardingRobot(compose).assertOnPermissions()
        activity.recreate()
        OnboardingRobot(compose).assertOnPermissions()
        assertTrue(com.andebugulin.nfcguard.ui.onboarding.needsOnboarding(harness.context))
    }

    /**
     * The regression that mattered: a row goes green because the permission is
     * held, not because a button was pressed.
     */
    @Test fun thePermissionsPageReflectsWhatTheDeviceActuallyGrants() {
        val context = androidx.test.platform.app.InstrumentationRegistry
            .getInstrumentation().targetContext
        assumeTrue(
            "run scripts/grant-test-permissions.sh first",
            Permissions.hasUsageStats(context) && Permissions.hasOverlay(context)
        )

        harness.launch()

        val onboarding = OnboardingRobot(compose).assertOnPermissions()

        onboarding.assertGranted("USAGE ACCESS")
        onboarding.assertGranted("DISPLAY OVER APPS")
    }

    /**
     * Nothing blocks: a user may look around before granting anything, and
     * setup must then stay done rather than reappearing on the next launch.
     */
    @Test fun setupCompletesAndDoesNotComeBack() {
        harness.launch()

        OnboardingRobot(compose)
            .assertOnPermissions()
            .getStarted()

        HomeRobot(compose).assertOnHome()

        val prefs = androidx.test.platform.app.InstrumentationRegistry
            .getInstrumentation().targetContext
            .getSharedPreferences("guardian_prefs", android.content.Context.MODE_PRIVATE)
        assertTrue(prefs.getBoolean("has_seen_onboarding", false))
        assertTrue(prefs.getBoolean("initial_permissions_granted", false))

        // Relaunching lands on Home, not back in the tour.
        harness.close()
        harness.launch()
        HomeRobot(compose).assertOnHome()
        assertFalse(
            "setup must not reappear",
            com.andebugulin.nfcguard.ui.onboarding.needsOnboarding(
                androidx.test.platform.app.InstrumentationRegistry
                    .getInstrumentation().targetContext
            )
        )
    }
}
