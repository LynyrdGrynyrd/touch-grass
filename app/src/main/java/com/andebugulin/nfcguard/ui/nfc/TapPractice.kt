package com.andebugulin.nfcguard.ui.nfc

import android.content.Context
import android.nfc.NfcAdapter
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Screen-facing coordinates, as reported by Android in the phone's natural orientation. */
internal data class AntennaPoint(val x: Float, val y: Float)

internal fun antennaPoints(width: Int, height: Int, foldable: Boolean, points: List<Pair<Int, Int>>): List<AntennaPoint> {
    // A folded phone, tablet or square screen has no unambiguous portrait map here.
    if (foldable || width <= 0 || height <= width) return emptyList()
    return points.filter { (x, y) -> x in 0..width && y in 0..height }
        .distinct().map { (x, y) -> AntennaPoint(x.toFloat() / width, y.toFloat() / height) }
}

internal fun Context.reportedAntennas(): List<AntennaPoint> {
    if (Build.VERSION.SDK_INT < 34) return emptyList()
    return runCatching {
        val info = NfcAdapter.getDefaultAdapter(this)?.nfcAntennaInfo ?: return emptyList()
        antennaPoints(info.deviceWidth, info.deviceHeight, info.isDeviceFoldable,
            info.availableNfcAntennas.map { it.locationX to it.locationY })
    }.getOrDefault(emptyList())
}

internal enum class SearchZone { MIDDLE, UPPER }

// Broad search bands read from the base, Plus and Ultra diagrams for S22–S25.
// https://www.samsung.com/hk_en/nfc-support/ . No images or measured points.
private val galaxyModel = Regex("""SM-S(901|906|908|911|916|918|921|926|928|931|936|938)(?:0|B|U1?|N|W|E)(?:/DS)?""")

internal fun searchZone(points: List<AntennaPoint>, maker: String, model: String): SearchZone? {
    if (points.isNotEmpty() || !maker.equals("samsung", ignoreCase = true)) return null
    val series = galaxyModel.matchEntire(model.trim().uppercase())?.groupValues?.get(1) ?: return null
    return if (series.toInt() < 920) SearchZone.MIDDLE else SearchZone.UPPER
}

internal data class PracticeResult(
    val count: Int = 0,
    val name: String? = null,
    val different: Boolean = false,
    val lastAt: Long = 0,
    val unreadable: Boolean = false
)

/** In-memory only, deliberately independent of the real registration and focus state machines. */
internal class TapPractice {
    val trial = StickerTrial()

    fun beginTrial() {
        clear()
        trial.begin(lastRead)
    }

    fun endTrial() {
        trial.finish()
        clear()
    }

    fun ignoreRead(now: Long) {
        lastRead = now
    }

    private var previous: String? = null
    private var lastRead: Long? = null
    private fun waitingForLift(now: Long) = lastRead?.let { now - it in 0 until LIFT_MS } == true

    // A stream of echoes must go quiet for a full second, even across a screen change.
    // No tag identity needs to survive leaving practice.
    fun consumeExitEcho(now: Long): Boolean {
        if (lastRead?.let { now < it } == true) return true
        val echo = waitingForLift(now)
        lastRead = if (echo) now else null
        return echo
    }

    var result by mutableStateOf(PracticeResult())
        private set

    fun read(id: String, name: String?, now: Long) {
        if (trial.active) {
            ignoreRead(now)
            trial.read(id, now)
            return
        }
        if (id.isBlank()) {
            lastRead = now
            previous = null
            result = PracticeResult(lastAt = now, unreadable = true)
            return
        }
        val same = previous == id
        val duplicate = same && waitingForLift(now)
        lastRead = now
        if (duplicate || (same && result.count == 3)) return
        result = PracticeResult(
            count = if (same) (result.count + 1).coerceAtMost(3) else 1,
            name = name, different = !same && previous != null, lastAt = now
        )
        previous = id
    }

    fun begin() {
        lastRead = null
        endTrial()
    }

    fun finish(now: Long) {
        // Someone may leave the phone on the sticker while reading the instructions.
        if (lastRead != null) lastRead = now
        endTrial()
    }

    fun clear() {
        result = PracticeResult()
        previous = null
    }

    companion object { const val LIFT_MS = 1_000L }
}
