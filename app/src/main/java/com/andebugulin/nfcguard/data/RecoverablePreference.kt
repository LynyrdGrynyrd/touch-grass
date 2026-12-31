package com.andebugulin.nfcguard.data

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Owns one JSON preference, under its repository's existing write lock.
 * Leave an unreadable value in place. Later saves go to a separate working
 * value in the same private, backup-excluded file. No shadow write on read.
 */
internal class RecoverablePreference(
    private val prefs: SharedPreferences,
    private val name: String
) {
    private fun key(index: Int) = if (index == 0) name else "${name}_recovery_$index"

    private var index = 0
    private val recoveryRequired = MutableStateFlow(false)
    val needsRecovery = recoveryRequired.asStateFlow()

    /** Called once during repository construction, before migration or any writes. */
    fun <T : Any> read(decode: (String) -> T): T? {
        // A second failed decode must protect the working value too. Never
        // resurrect an older session if a later app can decode the original.
        while (prefs.contains(key(index + 1))) index++
        val result = try {
            prefs.getString(key(index), null)?.let(decode)
        } catch (e: Exception) {
            // Parser messages can contain private reminders, tags or app names.
            AppLogger.log("STORAGE", "Protected unreadable $name (${e.javaClass.simpleName})")
            index++
            null
        }
        recoveryRequired.value = index > 0
        return result
    }

    /** [alongside] saves other keys in the same step, so neither can be stored without the other. */
    fun write(encoded: String, alongside: SharedPreferences.Editor.() -> Unit = {}) {
        prefs.edit {
            putString(key(index), encoded)
            alongside()
        }
    }

    /** Only after explicit confirmation, under the same lock as ordinary saves. */
    fun replaceOriginal(encoded: String): Boolean {
        if (index == 0) return false
        val keys = (0..index).map(::key)
        val snapshot = prefs.all.filterKeys { it in keys }
        val editor = prefs.edit()
        editor.putString(name, encoded)
        for (i in 1..index) editor.remove(key(i))
        if (!editor.commit()) {
            // A failed commit can still change Android's in-memory preferences.
            // Restore only this value's keys, leaving unrelated preferences alone.
            prefs.edit {
                for (k in keys) when (val old = snapshot[k]) {
                    is String -> putString(k, old)
                    is Boolean -> putBoolean(k, old)
                    is Long -> putLong(k, old)
                    is Int -> putInt(k, old)
                    is Float -> putFloat(k, old)
                    is Set<*> -> putStringSet(k, old.filterIsInstance<String>().toSet())
                    null -> remove(k)
                }
            }
            return false
        }
        index = 0
        recoveryRequired.value = false
        return true
    }
}
