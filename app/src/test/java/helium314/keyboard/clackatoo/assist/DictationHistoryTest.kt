// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.clackatoo.assist

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DictationHistoryTest {
    private var time = 1_000L
    private lateinit var history: DictationHistory

    @BeforeTest fun setUp() {
        history = DictationHistory(ApplicationProvider.getApplicationContext<Application>()) { time }
    }

    private fun record(pcm: ShortArray): String {
        val writer = history.begin("en")
        writer.append(pcm, pcm.size)
        writer.close()
        return writer.id
    }

    private fun played(file: File) = WavReader.read(file.readBytes())

    @Test fun `a dictation keeps its audio, language and text`() {
        val writer = history.begin("es")
        writer.append(shortArrayOf(1, -2, 300, 999), 3) // only the first three were read
        val long = ShortArray(20_000) { (it - 10_000).toShort() } // more than one block, past a checkpoint
        writer.append(long, long.size)
        writer.close()
        writer.close()
        val expected = shortArrayOf(1, -2, 300) + long
        assertContentEquals(expected, played(history.audio(writer.id)))
        assertContentEquals(expected, history.samples(writer.id))
        history.update(writer.id, "raw words", "Final words.", true)
        assertEquals(
            listOf(DictationHistory.Entry(writer.id, 1_000, "es", expected.size, "raw words", "Final words.", true)),
            history.entries(),
        )
    }

    @Test fun `a recording cut off by the death of the process plays what reached the disk`() {
        val pcm = shortArrayOf(10, -20, 30)
        val id = record(pcm)
        // as a killed process leaves it: a header that was never finished, and half a sample at the end
        RandomAccessFile(history.audio(id), "rw").use {
            it.seek(40)
            it.writeInt(0)
            it.seek(it.length())
            it.write(7)
        }
        assertEquals(3, history.entries().single().samples)
        assertContentEquals(pcm, history.samples(id))
        assertContentEquals(pcm, played(history.audio(id)))
    }

    @Test fun `a recording still being written is not repaired`() {
        val writer = history.begin("en")
        writer.append(ShortArray(100) { 5 }, 100)
        // the history screen has its own instance
        val screen = DictationHistory(ApplicationProvider.getApplicationContext<Application>())
        assertEquals(0, played(screen.audio(writer.id)).size)
        writer.append(ShortArray(100) { 6 }, 100)
        writer.close()
        assertEquals(200, played(screen.audio(writer.id)).size)
    }

    @Test fun `a deleted dictation does not come back`() {
        val writer = history.begin("en")
        writer.append(shortArrayOf(1), 1)
        assertTrue(history.delete(writer.id))
        writer.append(shortArrayOf(2), 1)
        writer.close()
        history.update(writer.id, "late", "Late.", true)
        assertEquals(emptyList(), history.entries())
        assertFalse(history.audio(writer.id).exists())
        assertFalse(history.delete(writer.id))
    }

    @Test fun `a failed save keeps the earlier text`() {
        val id = record(shortArrayOf(1))
        history.update(id, "first", "First.", true)
        File(history.audio(id).parentFile, "meta.tmp").mkdir() // the new text cannot be written
        assertFailsWith<IOException> { history.update(id, "second", "Second.", false) }
        val entry = history.entries().single()
        assertEquals("First.", entry.text)
        assertTrue(entry.complete)
    }

    @Test fun `the newest dictation comes first`() {
        val old = record(shortArrayOf(1))
        time = 2_000
        val new = record(shortArrayOf(2))
        assertEquals(listOf(new, old), history.entries().map { it.id })
    }
}
