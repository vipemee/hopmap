package io.github.vipemee.hopmap.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** CR-S1: plaintext exports (backup JSON, GPX) do not stay on the phone. */
class CrS1ExportFilesTest {
    private fun dir(): File = Files.createTempDirectory("exports").toFile()

    @Test fun `delete all removes the backup JSON and the GPX`() {
        val d = dir()
        val json = File(d, "hopmap-backup-1.json").apply { writeText("{}") }
        val gpx = File(d, "day.gpx").apply { writeText("<gpx/>") }
        assertEquals(2, ExportFiles.deleteAll(d))
        assertFalse(json.exists())
        assertFalse(gpx.exists())
    }

    @Test fun `only files older than the keep time are deleted`() {
        val d = dir()
        val now = 1_800_000_000_000L
        val old = File(d, "hopmap-backup-old.json").apply { writeText("{}"); setLastModified(now - 700_000L) }
        val fresh = File(d, "hopmap-backup-new.json").apply { writeText("{}"); setLastModified(now - 60_000L) }
        assertEquals(1, ExportFiles.deleteOlderThan(d, now, 600_000L))
        assertFalse(old.exists())
        assertTrue(fresh.exists())
    }

    @Test fun `a missing folder is nothing to delete`() {
        assertEquals(0, ExportFiles.deleteAll(File(dir(), "none")))
    }
}
