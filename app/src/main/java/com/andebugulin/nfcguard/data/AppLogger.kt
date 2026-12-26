package com.andebugulin.nfcguard.data

import com.andebugulin.nfcguard.service.BlockerService

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.*
import java.util.concurrent.ConcurrentLinkedDeque

/**
 * Bounded in-app diagnostic buffer. The explicit share flow exports only
 * a separate technical summary, never the raw event buffer.
 *
 * Usage:  AppLogger.log("SERVICE", "Overlay shown for com.example.app")
 */
object AppLogger {

    private const val MAX_ENTRIES = 1000
    private const val LOG_FILE = "guardian_debug.log"
    private const val GITHUB_ISSUES_URL = "https://github.com/LynyrdGrynyrd/touch-grass/issues/new"

    private val dateFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    private val entries = ConcurrentLinkedDeque<String>()

    @Volatile
    private var initialized = false
    private var logFile: File? = null

    /** Keep diagnostics in a bounded local memory buffer; no periodic disk writes. */
    @Synchronized
    fun init(context: Context) {
        if (initialized) return
        // Preserve an older build's on-disk file until the user explicitly clears logs;
        // never reload or export its contents.
        logFile = File(context.filesDir, LOG_FILE)
        initialized = true
        log("SYSTEM", "Logger initialized | App launched")
    }

    @Synchronized
    fun log(category: String, message: String) {
        val timestamp = LocalDateTime.now().format(dateFormat)
        entries.addLast("$timestamp [$category] $message")
        while (entries.size > MAX_ENTRIES) entries.pollFirst()
    }

    /** Get all log entries as a single string */
    fun getLogText(): String = entries.joinToString("\n")

    /** Get entry count */
    fun getEntryCount(): Int = entries.size

    /** Clear all logs */
    fun clear() {
        entries.clear()
        try { logFile?.writeText("") } catch (_: Exception) {}
        log("SYSTEM", "Logs cleared by user")
    }

    /** Safety boundary: shared text never reads the raw event buffer or configuration. */
    fun buildFullReport(context: Context): String = buildString {
        val appVersion = runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull()
        appendLine("TOUCH GRASS DIAGNOSTICS")
        appendLine("App: ${appVersion ?: "unknown"}")
        appendLine("Android API: ${Build.VERSION.SDK_INT}")
        appendLine("Overlay granted: ${Permissions.hasOverlay(context)}")
        appendLine("Usage access granted: ${Permissions.hasUsageStats(context)}")
        appendLine("Accessibility enabled: ${Permissions.hasAccessibility(context)}")
        appendLine("Monitoring service running: ${BlockerService.isRunning()}")
    }

    /** Blank issue only: no device or app data in the URL. */
    fun openGitHubIssue(context: Context) {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, GITHUB_ISSUES_URL.toUri())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    /** Save the sanitized summary and open Android's share sheet. */
    fun saveAndShareLogFile(context: Context, report: String) {
        try {
            val folder = File(context.cacheDir, "touch_grass_reports").apply { mkdirs() }
            val olderThan = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
            folder.listFiles()?.filter { it.lastModified() < olderThan }?.forEach { it.delete() }
            val reportFile = File.createTempFile("touch_grass_", ".txt", folder)
            reportFile.writeText(report)

            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                reportFile
            )

            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "Touch Grass diagnostics")
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }

            context.startActivity(Intent.createChooser(shareIntent, "Save/Share Log File").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        } catch (_: Exception) {}
    }
}
