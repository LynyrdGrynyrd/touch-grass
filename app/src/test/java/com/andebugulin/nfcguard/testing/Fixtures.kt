package com.andebugulin.nfcguard.testing

import com.andebugulin.nfcguard.ClockReading
import com.andebugulin.nfcguard.data.AppStateRepository
import com.andebugulin.nfcguard.data.DeviceClock
import com.andebugulin.nfcguard.data.StatsRepository
import com.andebugulin.nfcguard.service.CoversUp
import com.andebugulin.nfcguard.service.ForegroundDetectorService

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Rect
import android.graphics.Region
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityRecord
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.core.app.ApplicationProvider
import java.util.TimeZone
import kotlinx.coroutines.flow.MutableStateFlow
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.shadows.ShadowSettings
import org.robolectric.util.ReflectionHelpers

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
    // Covers that an earlier test left up.
    ReflectionHelpers.getStaticField<MutableStateFlow<Int>>(CoversUp::class.java, "count").value = 0
}

/**
 * The clock the app sees. App code reads the JVM's wall clock, which a test cannot
 * change, so [ahead] says how far that clock is from the true one: write state with
 * one value, then change it to move the clock.
 */
fun setDeviceClock(ahead: Long = 0, boot: Int = 1, bootedAt: Long = FIRST_BOOT, networkTime: Boolean = false) {
    DeviceClock.read = {
        val real = System.currentTimeMillis()
        ClockReading(boot, elapsed = real - bootedAt, wall = real + ahead,
            TimeZone.getDefault().id, if (networkTime) real else null)
    }
}
val FIRST_BOOT = System.currentTimeMillis() - 60 * 60_000L

/**
 * `ForegroundDetectorService.isRunning` is `private set`, so tests that need
 * to pose as "accessibility is (not) bound" write the backing field directly.
 * Which way `BlockerService` looks for blocked apps hangs off it.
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

/** Bind the accessibility service the way Android does. Destroy the controller to unbind it. */
fun connectAccessibilityService(): ServiceController<ForegroundDetectorService> {
    val controller = Robolectric.buildService(ForegroundDetectorService::class.java).create()
    // onServiceConnected is protected in AccessibilityService.
    ForegroundDetectorService::class.java.getDeclaredMethod("onServiceConnected")
        .apply { isAccessible = true }.invoke(controller.get())
    return controller
}

/** One entry of the window list Android gives an accessibility service. */
fun openWindow(
    id: Int, bounds: Rect, type: Int = AccessibilityWindowInfo.TYPE_APPLICATION, layer: Int = id,
    pip: Boolean = false, focused: Boolean = false, root: AccessibilityNodeInfo? = null, display: Int = 0
): AccessibilityWindowInfo {
    val info = AccessibilityWindowInfo.obtain()
    shadowOf(info).apply {
        setId(id)
        setType(type)
        setLayer(layer)
        setBoundsInScreen(bounds)
        setPictureInPicture(pip)
        setFocused(focused)
        setRoot(root)
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        shadowOf(info).setDisplayId(display)
        // Robolectric's shadow does not know the region.
        ReflectionHelpers.callInstanceMethod<Unit>(
            info, "setRegionInScreen", ReflectionHelpers.ClassParameter.from(Region::class.java, Region(bounds))
        )
    }
    return info
}

/** What an app sends when its window comes into view. This is how the service learns whose it is. */
fun windowEvent(id: Int, app: String, activity: String? = null): AccessibilityEvent =
    AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED).apply {
        packageName = app
        className = activity
        eventTime = SystemClock.uptimeMillis()
        ReflectionHelpers.setField(AccessibilityRecord::class.java, this, "mSourceWindowId", id)
    }

/** An installed app. One with [schemes] opens web addresses: those of [host], or all of them like a browser. */
fun installApp(name: String, vararg schemes: String, host: String? = null, metaData: Bundle? = null) {
    val packages = shadowOf(ApplicationProvider.getApplicationContext<Context>().packageManager)
    packages.installPackage(PackageInfo().apply {
        packageName = name
        applicationInfo = ApplicationInfo().apply { packageName = name; this.metaData = metaData }
    })
    val activity = ComponentName(name, "$name.Main")
    packages.addActivityIfNotPresent(activity)
    if (schemes.isNotEmpty()) packages.addIntentFilterForActivity(activity, IntentFilter(Intent.ACTION_VIEW).apply {
        addCategory(Intent.CATEGORY_DEFAULT)
        addCategory(Intent.CATEGORY_BROWSABLE)
        schemes.forEach(::addDataScheme)
        if (host != null) addDataAuthority(host, null)
    })
}
