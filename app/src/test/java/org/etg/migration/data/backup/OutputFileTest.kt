package org.etg.migration.data.backup

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OutputFileTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun recognisesTheFileBeingWrittenByPath() {
        val target = folder.newFile("my own name.etg")
        val other = folder.newFile("other.etg")
        val output = OutputFile("my own name.etg", target.path, null, System.currentTimeMillis())
        assertTrue(output.matches(target))
        assertFalse(output.matches(other))
    }

    @Test
    fun withoutPathMatchesOnlyAFreshFileWithTheSameName() {
        val started = System.currentTimeMillis()
        val output = OutputFile("backup.etg", null, null, started)
        val fresh = folder.newFile("backup.etg")
        assertTrue(output.matches(fresh))
        fresh.setLastModified(started - 86_400_000L)
        assertFalse(output.matches(fresh))
        assertFalse(output.matches(folder.newFile("photo.jpg")))
    }

    @Test
    fun cappedStreamStopsAtTheSizeKnownAtTheStart() {
        val data = ByteArray(1000) { it.toByte() }
        assertArrayEquals(data.copyOf(300), CappedInputStream(data.inputStream(), 300).use { it.readBytes() })
        assertEquals(1000, CappedInputStream(data.inputStream(), 5000).use { it.readBytes() }.size)
        assertEquals(-1, CappedInputStream(data.inputStream(), 0).read())
    }
}
