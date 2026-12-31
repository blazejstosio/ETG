package org.etg.migration.data.exporter

import org.etg.migration.crypto.Sha256Helper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

class SafeRestoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun sha(text: String) = Sha256Helper.toHex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray()))

    private fun restore(dir: File, name: String, text: String): SafeRestore.Target {
        val target = SafeRestore.target(dir, name, text.length.toLong(), sha(text))
        if (target is SafeRestore.Target.Write) target.file.writeText(text)
        return target
    }

    @Test
    fun differentFileIsKeptNextToTheRestoredOne() {
        val dir = folder.newFolder("Papers")
        File(dir, "notes.txt").writeText("new text on this phone")

        val target = restore(dir, "notes.txt", "old text from backup")

        assertTrue(target is SafeRestore.Target.Write && target.renamed)
        assertEquals("new text on this phone", File(dir, "notes.txt").readText())
        assertEquals("old text from backup", File(dir, "notes (1).txt").readText())
    }

    @Test
    fun sameSizeWithDifferentContentIsNotTreatedAsTheSameFile() {
        val dir = folder.newFolder()
        File(dir, "pin.txt").writeText("1111")
        restore(dir, "pin.txt", "2222")
        assertEquals("1111", File(dir, "pin.txt").readText())
        assertEquals("2222", File(dir, "pin (1).txt").readText())
    }

    @Test
    fun secondRestoreAddsNothing() {
        val dir = folder.newFolder()
        File(dir, "notes.txt").writeText("mine")
        restore(dir, "notes.txt", "from backup")
        assertEquals(SafeRestore.Target.AlreadyThere, restore(dir, "notes.txt", "from backup"))
        assertEquals(2, dir.listFiles()?.size)
    }

    @Test
    fun numberedNames() {
        assertEquals("a.tar (2).gz", SafeRestore.numbered("a.tar.gz", 2))
        assertEquals("README (1)", SafeRestore.numbered("README", 1))
        assertEquals(".nomedia (1)", SafeRestore.numbered(".nomedia", 1))
        assertTrue(SafeRestore.isSameOrNumbered("notes (12).txt", "notes.txt"))
        assertTrue(SafeRestore.isSameOrNumbered("notes.txt", "notes.txt"))
        assertFalse(SafeRestore.isSameOrNumbered("notes (old).txt", "notes.txt"))
        assertFalse(SafeRestore.isSameOrNumbered("notes2.txt", "notes.txt"))
        assertFalse(SafeRestore.isSameOrNumbered("notes ().txt", "notes.txt"))
    }
}
