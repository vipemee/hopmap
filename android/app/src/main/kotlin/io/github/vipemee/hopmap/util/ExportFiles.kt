package io.github.vipemee.hopmap.util

import java.io.File

/**
 * CR-S1: files written to `cache/exports` for the share sheet (diagnostic backup JSON, GPX) hold the trace in clear. They are
 * deleted once shared (at the next start or return to Settings, when older than the keep time) and by "Delete all my trace".
 */
object ExportFiles {
    /** Deletes every file of [dir]; returns how many were deleted. */
    fun deleteAll(dir: File): Int = deleteIf(dir) { true }

    /** Deletes the files of [dir] last modified more than [keepMs] before [nowMs]; returns how many were deleted. */
    fun deleteOlderThan(dir: File, nowMs: Long, keepMs: Long): Int = deleteIf(dir) { nowMs - it.lastModified() > keepMs }

    private fun deleteIf(dir: File, pred: (File) -> Boolean): Int =
        (dir.listFiles { f -> f.isFile } ?: emptyArray()).count { pred(it) && it.delete() }
}
