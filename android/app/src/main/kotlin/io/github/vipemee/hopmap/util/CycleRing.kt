package io.github.vipemee.hopmap.util

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * MV6: one line per recording cycle (time, provider, accuracy bucket, verdict of the acceptance rule, movement state) in a small
 * file of its own, so the outcome of every cycle of a whole day survives long after the text log (export: last 10000 lines, about a day) has
 * rotated. Bounded by a line count (setting) and therefore by bytes (a line is about 50 bytes). NO coordinates, no names.
 * The pure parts ([format], [bucket], [trim]) are unit-tested; the file part never throws.
 */
object CycleRing {

    private const val FILE = "cycle_ring.txt"

    /** The accuracy as a bucket: it says how good a fix was without being a measurement worth keeping. */
    fun bucket(accM: Float?): String = when {
        accM == null || accM <= 0f -> "none"
        accM <= 10f -> "<=10"
        accM <= 20f -> "<=20"
        accM <= 30f -> "<=30"
        accM <= 100f -> "<=100"
        accM <= 1000f -> "<=1000"
        else -> ">1000"
    }

    /** `MM-dd HH:mm:ss provider acc=<bucket> verdict=<x> state=<y>`; the time zone is the phone's. */
    fun format(timeMs: Long, provider: String?, accM: Float?, verdict: String, state: String): String =
        SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date(timeMs)) +
            " ${(provider ?: "none").take(12)} acc=${bucket(accM)} verdict=${verdict.lowercase().removePrefix("reject_").take(24)} state=${state.take(10)}"

    /** The last [maxLines] lines of [text]. */
    fun trim(text: String, maxLines: Int): String {
        if (maxLines <= 0) return ""
        val lines = text.lines().filter { it.isNotEmpty() }
        return if (lines.size <= maxLines) lines.joinToString("\n") else lines.takeLast(maxLines).joinToString("\n")
    }

    @Synchronized
    fun record(context: Context, line: String, maxLines: Int) {
        try {
            val f = File(context.filesDir, FILE)
            f.appendText(line + "\n")
            // About 50 bytes a line: rewrite only when the file is a quarter longer than needed (not at every cycle).
            if (f.length() > maxLines * 62L) f.writeText(trim(f.readText(), maxLines) + "\n")
        } catch (e: Exception) {
            // diagnostic only: never break a cycle
        }
    }

    /** The ring as text (oldest first), for the export. */
    @Synchronized
    fun read(context: Context, maxLines: Int): String = try {
        val f = File(context.filesDir, FILE)
        if (f.exists()) trim(f.readText(), maxLines) else ""
    } catch (e: Exception) {
        ""
    }
}
