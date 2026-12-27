package com.andebugulin.nfcguard.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.StatsLog
import com.andebugulin.nfcguard.testing.grantOverlayPermission
import com.andebugulin.nfcguard.testing.mode
import com.andebugulin.nfcguard.testing.persistedStateJson
import com.andebugulin.nfcguard.testing.resetAppStateRepository
import com.andebugulin.nfcguard.testing.seedPersistedState
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class StorageRecoveryTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val configPrefs get() = context.getSharedPreferences("guardian_prefs", Context.MODE_PRIVATE)
    private val historyPrefs get() = context.getSharedPreferences("guardian_stats", Context.MODE_PRIVATE)
    private val config get() = AppStateRepository.getInstance(context)
    private val stats get() = StatsRepository.getInstance(context)

    @Before fun setUp() {
        resetAppStateRepository()
        grantOverlayPermission()
    }

    @Test fun `a fresh installation needs no recovery and writes no defaults`() = runTest {
        assertFalse(config.needsRecovery.value)
        assertFalse(stats.needsRecovery.value)
        assertFalse(config.replaceUnreadableOriginal())
        assertFalse(stats.replaceUnreadableOriginal())
        assertFalse(configPrefs.contains("app_state"))
        assertFalse(historyPrefs.contains("stats_log"))
    }

    @Test fun `unknown enum survives edits and restart until the user adopts current settings`() = runTest {
        val raw = """{"modes":[{"id":"x","name":"Private","blockedApps":[],"blockMode":"FUTURE_MODE"}]}"""
        seedPersistedState(context, raw)
        configPrefs.edit { putBoolean("safe_regime_enabled", true) }

        assertTrue(config.needsRecovery.value)
        assertEquals(AppState(), config.current)
        config.update { it.copy(modes = listOf(mode(id = "new"))) }
        val result = config.updateWith { it.copy(activeModes = setOf("new")) to "saved" }
        assertEquals("saved", result)
        assertEquals(raw, persistedStateJson(context))
        val working = config.current

        resetAppStateRepository()
        assertEquals(working, config.current)
        assertTrue(config.needsRecovery.value)
        assertEquals(raw, persistedStateJson(context))
        assertTrue(config.replaceUnreadableOriginal())
        assertFalse(config.needsRecovery.value)
        assertTrue(configPrefs.getBoolean("safe_regime_enabled", false))
        assertEquals(listOf("app_state"), configPrefs.all.keys.filter { it.startsWith("app_state") })
        resetAppStateRepository()
        assertEquals(working, config.current)
        assertFalse(config.needsRecovery.value)
    }

    @Test fun `new stats and restored progress survive separately without disclosing unreadable history`() = runTest {
        val raw = """{"days":{"private-history-923":{"blockedAttempts":"invalid"}}}"""
        historyPrefs.edit { putString("stats_log", raw) }
        assertTrue(stats.needsRecovery.value)
        assertEquals(StatsLog(), stats.log.value)
        stats.recordBlockedAttempt("test.social")
        stats.recordPuckCompletion()
        stats.restoreMeadowProgress(25)
        val working = stats.log.value

        resetAppStateRepository()
        assertEquals(working, stats.log.value)
        assertEquals(25, stats.log.value.completedPuckSessions)
        assertEquals(1, stats.log.value.days.values.single().attemptCount)
        assertEquals(raw, historyPrefs.getString("stats_log", null))
        assertFalse(AppLogger.getLogText().contains("private-history-923"))
        assertTrue(stats.needsRecovery.value)
        assertTrue(stats.replaceUnreadableOriginal())
        resetAppStateRepository()
        assertEquals(working, stats.log.value)
        assertFalse(stats.needsRecovery.value)
        assertEquals(setOf("stats_log"), historyPrefs.all.keys)
    }

    @Test fun `confirmation applies to one store only and a second failure protects both generations`() = runTest {
        configPrefs.edit { putInt("app_state", 777) }
        historyPrefs.edit { putString("stats_log", "unreadable") }
        assertTrue(config.needsRecovery.value)
        assertTrue(stats.needsRecovery.value)
        config.update { it.copy(modes = listOf(mode())) }
        val workingKey = configPrefs.all.keys.single { it.startsWith("app_state_") }
        configPrefs.edit { putString(workingKey, "damaged again") }
        resetAppStateRepository()

        assertTrue(config.needsRecovery.value)
        config.update { it.copy(modes = listOf(mode(id = "later"))) }
        resetAppStateRepository()
        assertEquals("later", config.current.modes.single().id)
        assertEquals(777, configPrefs.getInt("app_state", 0))
        assertEquals("damaged again", configPrefs.getString(workingKey, null))
        assertTrue(config.replaceUnreadableOriginal())
        assertEquals(listOf("app_state"), configPrefs.all.keys.filter { it.startsWith("app_state") })
        assertEquals("unreadable", historyPrefs.getString("stats_log", null))
        assertTrue(stats.needsRecovery.value)
    }

    @Test fun `a failed disk commit restores the in-memory original and working value`() {
        val prefs = configPrefs
        prefs.edit { putString("app_state", "unreadable") }
        val failure = object : SharedPreferences by prefs {
            override fun edit(): SharedPreferences.Editor {
                val editor = prefs.edit()
                return object : SharedPreferences.Editor by editor {
                    override fun commit(): Boolean {
                        editor.apply()
                        return false
                    }
                }
            }
        }
        val storage = RecoverablePreference(failure, "app_state")
        storage.read { it.toInt() }
        storage.write("42")
        val before = prefs.all.toMap()
        assertFalse(storage.replaceOriginal("42"))
        assertTrue(storage.needsRecovery.value)
        assertEquals(before, prefs.all)
        assertEquals(42, RecoverablePreference(prefs, "app_state").read { it.toInt() })
    }
}
