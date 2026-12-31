package com.andebugulin.nfcguard.testing

import com.andebugulin.nfcguard.ClockReading
import com.andebugulin.nfcguard.data.AppStateRepository
import com.andebugulin.nfcguard.data.DeviceClock
import com.andebugulin.nfcguard.data.StatsRepository
import com.andebugulin.nfcguard.service.ForegroundDetectorService

import android.content.Context
import java.util.TimeZone
import org.robolectric.shadows.ShadowSettings

/**
 * Robolectric-only harness helpers for the `:app` unit suite.
 *
 * The domain builders (`mode()`, `schedule()`, `tag()`, `emptyState()`) live in
 * `src/testShared/.../testing/Builders.kt` so the instrumented suite can share
 * them; everything here depends on Robolectric shadows and cannot.
 */

/**
 * Both view model repositories are process-wide singletons. Robolectric hands each test a
 * fresh Application, so a stale INSTANCE would keep a dead Context and leak
 * state between tests. Clear it in @Before. The clock runs steadily until a test
 * changes it: Robolectric's own elapsed time does not follow the wall clock.
 */
fun resetAppStateRepository() {
    setDeviceClock()
    for (repository in listOf(AppStateRepository::class.java, StatsRepository::class.java)) {
        val field = repository.getDeclaredField("INSTANCE")
        field.isAccessible = true
        field.set(null, null)
    }
}

/**
 * The clock the app sees. App code reads the JVM's wall clock, which a test cannot
 * change, so [ahead] says how far that clock is from the true one: write state with
 * one value, then change it to move the clock.
 */
fun setDeviceClock(ahead: Long = 0, boot: Int = 1, elapsed: Long = REAL_TIME_UP, networkTime: Boolean = false) {
    DeviceClock.read = {
        val real = System.currentTimeMillis()
        ClockReading(boot, elapsed + (System.nanoTime() - TESTS_BEGAN) / 1_000_000, real + ahead,
            TimeZone.getDefault().id, if (networkTime) real else null)
    }
}
private val TESTS_BEGAN = System.nanoTime()
private const val REAL_TIME_UP = 60 * 60_000L

/**
 * `ForegroundDetectorService.isRunning` / `lastDetectedTime` are `private set`,
 * so tests that need to pose as "accessibility is (not) bound" write the
 * backing field directly. Which enforcer `BlockerService` picks, and which of
 * `ForegroundAppDetector`'s three strategies runs, both hang off these.
 */
fun setDetectorState(name: String, value: Any?) {
    val field = ForegroundDetectorService::class.java.getDeclaredField(name)
    field.isAccessible = true
    field.set(null, value)
}

/**
 * Pose as the accessibility service being enabled in system settings.
 *
 * Distinct from [setDetectorState] on purpose: `isRunning` says the service is
 * *bound right now* (which enforcer a tick picks), while the Settings.Secure
 * list says the user has *granted* it — which is what the settings sheet reads
 * to report the blocking method.
 */
fun enableAccessibilityService(context: Context) {
    android.provider.Settings.Secure.putString(
        context.contentResolver,
        android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        "${context.packageName}/${ForegroundDetectorService::class.java.canonicalName}"
    )
}

/**
 * Empty the logger's in-memory buffer.
 *
 * `AppLogger.clear()` is not usable here: it deliberately records that it
 * happened, so it leaves one entry behind and a test asserting an empty log
 * would see a count of 1. The buffer is a static, so it also survives between
 * tests in a sandbox — reset it in @Before when the count matters.
 */
fun resetAppLogger() {
    val field = com.andebugulin.nfcguard.data.AppLogger::class.java.getDeclaredField("entries")
    field.isAccessible = true
    (field.get(com.andebugulin.nfcguard.data.AppLogger) as MutableCollection<*>).clear()
}

/** `BlockerService.start` bails out early without this. */
fun grantOverlayPermission() = ShadowSettings.setCanDrawOverlays(true)

fun seedPersistedState(context: Context, rawJson: String) {
    context.getSharedPreferences("guardian_prefs", Context.MODE_PRIVATE)
        .edit().putString("app_state", rawJson).commit()
}

fun persistedStateJson(context: Context): String? =
    context.getSharedPreferences("guardian_prefs", Context.MODE_PRIVATE)
        .getString("app_state", null)

/**
 * Cancel a ViewModel's scope. `GuardianViewModel.init` starts an endless 5s
 * polling loop; left running it keeps the test JVM from settling.
 */
fun cancelViewModel(vm: androidx.lifecycle.ViewModel) {
    runCatching {
        val clear = androidx.lifecycle.ViewModel::class.java.getDeclaredMethod("clear")
        clear.isAccessible = true
        clear.invoke(vm)
    }
}
