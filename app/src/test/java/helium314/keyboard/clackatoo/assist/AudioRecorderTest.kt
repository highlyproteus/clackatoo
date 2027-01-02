// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.clackatoo.assist

import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowAudioRecord
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class AudioRecorderTest {
    /** Gives one block at once (samples of 1), and a second one (samples of 2) that is still being read until [release]. */
    private class Microphone : ShadowAudioRecord.AudioRecordSource {
        val reading = CountDownLatch(1)
        val release = CountDownLatch(1)
        private var blocks = 0

        override fun readInShortArray(audioData: ShortArray, offsetInShorts: Int, sizeInShorts: Int, isBlocking: Boolean): Int {
            when (++blocks) {
                1 -> Unit
                2 -> {
                    reading.countDown()
                    release.await(5, TimeUnit.SECONDS)
                }
                else -> {
                    Thread.sleep(5)
                    return 0
                }
            }
            audioData.fill(blocks.toShort(), offsetInShorts, offsetInShorts + sizeInShorts)
            return sizeInShorts
        }
    }

    private val microphone = Microphone()
    private val chunks = Collections.synchronizedList(ArrayList<Short>()) // the first sample of each block passed on
    private val recorder = AudioRecorder({ }, { }) { samples, _ -> chunks += samples[0] }

    /** Ends the recording with [end] while the second block is being read; that block arrives a moment later. */
    private fun <T> endWhileReading(end: () -> T): T {
        ShadowAudioRecord.setSourceProvider { microphone }
        assertTrue(recorder.start())
        assertTrue(microphone.reading.await(5, TimeUnit.SECONDS))
        Thread { Thread.sleep(100); microphone.release.countDown() }.start()
        return end()
    }

    @Test fun `the block that is being read at Stop still counts, for the samples and the live text alike`() {
        val samples = endWhileReading { recorder.stop() }
        assertEquals(listOf<Short>(1, 2), samples.toSet().toList())
        assertEquals(listOf<Short>(1, 2), chunks.toList())
    }

    @Test fun `after Cancel nothing that was still being read goes anywhere`() {
        endWhileReading { recorder.cancel() }
        assertEquals(listOf<Short>(1), chunks.toList())
    }
}
