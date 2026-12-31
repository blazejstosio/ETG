package org.etg.migration.data.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class AutoBackupFilesTest {
    private val tag = "Pixel8-a1b2"

    private fun name(day: Int, ext: String = ".etg") = AutoBackupFiles.stem(tag, LocalDateTime.of(2026, 12, day, 20, 0)) + ext

    @Test
    fun keepsNewestCopies() {
        val names = listOf(name(3), name(24), name(10, ".etg.zip"), name(17, ""))
        assertEquals(listOf(name(10, ".etg.zip"), name(3)), AutoBackupFiles.expired(names, tag, 2))
    }

    @Test
    fun keepsEverythingWhenLimitIsOff() {
        assertTrue(AutoBackupFiles.expired(listOf(name(1), name(2), name(3)), tag, 0).isEmpty())
    }

    @Test
    fun neverTouchesForeignFiles() {
        val foreign = listOf(
            "ETG_Backup_20261201_2000.etg",
            "ETG_Backup_auto_Pixel8-ffff_20261201_2000.etg",
            "ETG_Backup_auto_Pixel8-a1b2_notes.txt",
            "holiday.jpg"
        )
        assertEquals(emptyList<String>(), AutoBackupFiles.expired(foreign + name(5), tag, 1))
    }

    @Test
    fun recognisesOwnBackupsInPaths() {
        assertTrue(AutoBackupFiles.isAutoBackup(name(1)))
        assertTrue(AutoBackupFiles.isAutoBackup(AutoBackupFiles.tempPrefix(tag) + "1"))
        assertFalse(AutoBackupFiles.isAutoBackup("ETG_Backup_20261201_2000.etg"))
        assertTrue(AutoBackupFiles.pathHasBackup("Documents/" + name(1, "") + "/media/photos"))
        assertFalse(AutoBackupFiles.pathHasBackup("DCIM/Camera/"))
        assertTrue(AutoBackupFiles.isBackup("ETG_Backup_20261201_2000.etg"))
        assertTrue(AutoBackupFiles.isBackup("ETG_Backup_20261201_2000 (1).etg.zip"))
        assertTrue(AutoBackupFiles.pathHasBackup("Download/ETG_Backup_20261201_2000/media/"))
        assertFalse(AutoBackupFiles.isBackup("ETG_Backup_notes.txt"))
    }
}
