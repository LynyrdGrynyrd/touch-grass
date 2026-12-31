package com.andebugulin.nfcguard.service

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import android.provider.Settings
import android.telecom.TelecomManager
import android.view.accessibility.AccessibilityManager
import androidx.test.core.app.ApplicationProvider
import com.andebugulin.nfcguard.testing.installApp
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
class PhonePackagesTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val phone = PhonePackages(app)
    private val telecom = shadowOf(app.getSystemService(TelecomManager::class.java))

    /** An app with an icon in the app drawer, or whichever [category] is asked for. */
    private fun openable(name: String, preinstalled: Boolean = false, category: String = Intent.CATEGORY_LAUNCHER) {
        installApp(name)
        val packages = shadowOf(app.packageManager)
        if (preinstalled) packages.getInternalMutablePackageInfo(name).applicationInfo!!.run {
            flags = flags or ApplicationInfo.FLAG_SYSTEM
        }
        packages.addIntentFilterForActivity(ComponentName(name, "$name.Main"),
            IntentFilter(Intent.ACTION_MAIN).apply { addCategory(category) })
    }

    @Test @Config(sdk = [26, 29, 34]) fun `finds the home screens, phone app and keyboard of this phone`() {
        openable("example.home", category = Intent.CATEGORY_HOME)
        telecom.setDefaultDialerPackage("example.dialer")
        Settings.Secure.putString(app.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD, "example.keyboard/.Service")
        val found = phone.current(allowList = false)
        assertEquals(setOf("example.home"), found.launchers)
        assertTrue("$found", found.essential.containsAll(setOf(app.packageName, "example.dialer", "example.keyboard")))
        assertTrue("$found", "example.dialer" in found.dialers && "example.keyboard" !in found.dialers)
    }

    @Test fun `keeps the answer until it is told to forget it or a minute has passed`() {
        telecom.setDefaultDialerPackage("example.first")
        assertTrue("example.first" in phone.current(false).dialers)
        telecom.setDefaultDialerPackage("example.second")
        assertTrue("example.first" in phone.current(false).dialers)
        phone.forget()
        assertTrue("example.second" in phone.current(false).dialers)
        telecom.setDefaultDialerPackage("example.third")
        ShadowSystemClock.advanceBy(Duration.ofMinutes(1))
        assertTrue("example.third" in phone.current(false).dialers)
    }

    @Test fun `tells the apps a person chose from the ones that came with the phone`() {
        openable("example.chat")
        openable("example.maker.clock", preinstalled = true)
        openable("com.facebook.orca", preinstalled = true)
        installApp("example.hidden")
        openable("example.voice.control")
        shadowOf(app.getSystemService(AccessibilityManager::class.java)).setEnabledAccessibilityServiceList(listOf(
            AccessibilityServiceInfo().apply {
                ReflectionHelpers.setField(this, "mResolveInfo", ResolveInfo().apply {
                    serviceInfo = ServiceInfo().apply { packageName = "example.voice.control" }
                })
            }
        ))
        assertEquals(setOf("example.chat", "com.facebook.orca"), phone.current(allowList = true).chosen - app.packageName)
        phone.forget()
        assertTrue("a block list names its apps", phone.current(allowList = false).chosen.isEmpty())
    }
}
