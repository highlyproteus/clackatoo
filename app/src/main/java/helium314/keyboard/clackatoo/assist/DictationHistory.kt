// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.clackatoo.assist

import android.content.Context
import helium314.keyboard.latin.utils.Log
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * The saved dictations: audio and text, kept until [delete]. Each is a folder in the app's credential-protected
 * no-backup storage (never backed up or transferred) holding a 16 kHz mono 16-bit WAV file and a small file with the
 * language and the text. The audio is written while it is recorded, so it survives the death of the process.
 *
 * All calls block on the disk: use them from IO or audio threads only. Instances share their state, so any of them
 * knows which recordings are still being written. Nothing kept here is ever logged.
 */
internal class DictationHistory(context: Context, private val now: () -> Long = System::currentTimeMillis) {

    /** [samples] is what reached the disk; [text] is empty until there is a final one. */
    data class Entry(
        val id: String,
        val startedAt: Long,
        val language: String,
        val samples: Int,
        val raw: String,
        val text: String,
        val complete: Boolean,
    )

    /** One recording being written, see [begin]. */
    inner class Writer internal constructor(val id: String, file: File) : Closeable {
        private val out = RandomAccessFile(file, "rw")
        private val bytes = ByteArray(BUFFER_SAMPLES * 2)
        private var written = 0
        private var checkpoint = 0
        private var closed = false

        init {
            try {
                writeHeader(out, 0)
            } catch (e: IOException) {
                out.close()
                throw e
            }
        }

        /**
         * Appends the samples [0, count) of [block], which is not kept. Throws [IOException] when they cannot be saved
         * (or the writer is closed); what was saved before stays.
         */
        @Synchronized
        fun append(block: ShortArray, count: Int) {
            if (closed) throw IOException("the recording is closed")
            out.seek(HEADER_BYTES + 2L * written) // over whatever a failed write left
            var done = 0
            while (done < count) {
                val n = minOf(count - done, BUFFER_SAMPLES)
                for (i in 0 until n) {
                    val sample = block[done + i].toInt()
                    bytes[2 * i] = sample.toByte()
                    bytes[2 * i + 1] = (sample shr 8).toByte()
                }
                out.write(bytes, 0, 2 * n)
                done += n
            }
            written += count
            if (written - checkpoint >= CHECKPOINT_SAMPLES) {
                writeHeader(out, written)
                checkpoint = written
            }
        }

        /** Finishes the file. Never deletes it; a header that cannot be written now is repaired by [audio] later. */
        @Synchronized
        override fun close() {
            if (closed) return
            closed = true
            try {
                out.use {
                    writeHeader(it, samplesIn(it.length()))
                    it.fd.sync()
                }
            } catch (e: IOException) {
                Log.w(TAG, "could not finish a recording: ${e.javaClass.simpleName}")
            } finally {
                synchronized(lock) { active.remove(id) }
            }
        }
    }

    private val appContext = context.applicationContext
    private val dir by lazy { File(appContext.noBackupFilesDir, FOLDER) }

    /** Starts a new dictation in [language]; the caller appends its audio and closes the writer. */
    fun begin(language: String): Writer = synchronized(lock) {
        val id = "${now()}-${UUID.randomUUID().toString().take(8)}"
        val entry = entryDir(id)
        dir.mkdirs()
        if (!entry.mkdir()) throw IOException("could not create the dictation")
        try {
            writeMeta(entry, Meta(language, "", "", false))
            Writer(id, File(entry, AUDIO)).also { active.add(id) }
        } catch (e: IOException) {
            entry.deleteRecursively() // holds no audio yet
            throw e
        }
    }

    /**
     * Replaces the text of a dictation, all of it or (when [IOException] is thrown) nothing. Does nothing when the
     * dictation has been deleted.
     */
    fun update(id: String, raw: String, text: String, complete: Boolean) {
        synchronized(lock) {
            val entry = entryDir(id)
            if (!entry.isDirectory) return
            val language = readMeta(File(entry, META))?.language.orEmpty()
            writeMeta(entry, Meta(language, raw, text, complete))
        }
    }

    /** All dictations, newest first, including those still being recorded or interrupted. */
    fun entries(): List<Entry> = synchronized(lock) {
        dir.listFiles().orEmpty()
            .mapNotNull(::readEntry)
            .sortedWith(compareByDescending<Entry> { it.startedAt }.thenByDescending { it.id })
    }

    /**
     * The WAV file of a dictation (it does not exist when there is no such dictation). One whose recording was cut off
     * is repaired first; one still being written is left alone and plays up to its last checkpoint.
     */
    fun audio(id: String): File {
        val file = File(entryDir(id), AUDIO)
        synchronized(lock) {
            if (id !in active && file.isFile) {
                try {
                    repairHeader(file)
                } catch (e: IOException) {
                    Log.w(TAG, "could not repair a recording: ${e.javaClass.simpleName}")
                }
            }
        }
        return file
    }

    /** The audio of a dictation, at most [MlProtocol.MAX_SAMPLES]; throws [IOException] when it cannot be read. */
    fun samples(id: String): ShortArray = RandomAccessFile(File(entryDir(id), AUDIO), "r").use { file ->
        val count = minOf(samplesIn(file.length()), MlProtocol.MAX_SAMPLES)
        val bytes = ByteArray(2 * count)
        if (count > 0) {
            file.seek(HEADER_BYTES.toLong())
            file.readFully(bytes)
        }
        ShortArray(count) { ((bytes[2 * it].toInt() and 0xff) or (bytes[2 * it + 1].toInt() shl 8)).toShort() }
    }

    /** Deletes a dictation for good, also while it is being recorded; false when there is none or it cannot be deleted. */
    fun delete(id: String): Boolean = synchronized(lock) {
        val entry = entryDir(id)
        // one rename takes it out of the history at once; a writer that still has the file open cannot bring it back
        val deleted = File(dir, DELETED_PREFIX + id)
        if (entry.isDirectory && !entry.renameTo(deleted)) return@synchronized false
        deleted.isDirectory && deleted.deleteRecursively()
    }

    private fun entryDir(id: String): File {
        require(ID.matches(id)) { "not a dictation id" }
        return File(dir, id)
    }

    private fun readEntry(entry: File): Entry? {
        val id = entry.name
        if (id.startsWith(DELETED_PREFIX)) {
            entry.deleteRecursively() // finish a deletion that was interrupted
            return null
        }
        val audio = File(entry, AUDIO)
        if (!ID.matches(id) || !audio.isFile) return null
        val meta = readMeta(File(entry, META)) // unreadable text must not hide the audio
        return Entry(
            id, id.substringBefore('-').toLong(), meta?.language.orEmpty(), samplesIn(audio.length()),
            meta?.raw.orEmpty(), meta?.text.orEmpty(), meta?.complete == true,
        )
    }

    private class Meta(val language: String, val raw: String, val text: String, val complete: Boolean)

    private companion object {
        const val TAG = "ClackatooHistory"
        const val FOLDER = "dictations"
        const val AUDIO = "audio.wav"
        const val META = "meta"
        const val DELETED_PREFIX = ".deleted-"
        const val META_VERSION = 1
        const val HEADER_BYTES = 44
        const val BUFFER_SAMPLES = 1_600 // one block of the recorder
        const val CHECKPOINT_SAMPLES = MlProtocol.SAMPLE_RATE // the header is brought up to date every second
        val ID = Regex("[0-9]{1,18}-[0-9a-f]{8}")

        val lock = Any()
        /** The dictations a [Writer] of this process has open (none after the process died). Guarded by [lock]. */
        val active = HashSet<String>()

        /** Whole samples in a WAV file of [length] bytes; half a sample at the end does not count. */
        fun samplesIn(length: Long): Int = ((length - HEADER_BYTES).coerceAtLeast(0) / 2).toInt()

        fun wavHeader(samples: Int): ByteArray {
            val dataBytes = 2 * samples
            return ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".toByteArray()).putInt(HEADER_BYTES - 8 + dataBytes).put("WAVE".toByteArray())
                .put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1) // PCM, mono
                .putInt(MlProtocol.SAMPLE_RATE).putInt(2 * MlProtocol.SAMPLE_RATE).putShort(2).putShort(16)
                .put("data".toByteArray()).putInt(dataBytes)
                .array()
        }

        fun writeHeader(file: RandomAccessFile, samples: Int) {
            file.seek(0)
            file.write(wavHeader(samples))
        }

        fun repairHeader(file: File) {
            RandomAccessFile(file, "rw").use {
                val expected = wavHeader(samplesIn(it.length()))
                val found = ByteArray(HEADER_BYTES)
                if (it.read(found) != HEADER_BYTES || !found.contentEquals(expected)) {
                    it.seek(0)
                    it.write(expected)
                }
            }
        }

        /** Writes a new file and renames it over the old one, which therefore stays whole when anything fails. */
        fun writeMeta(entry: File, meta: Meta) {
            val temp = File(entry, "$META.tmp")
            FileOutputStream(temp).use { stream ->
                val out = DataOutputStream(stream.buffered())
                out.writeByte(META_VERSION)
                out.writeBoolean(meta.complete)
                for (value in arrayOf(meta.language, meta.raw, meta.text)) {
                    val bytes = value.toByteArray()
                    out.writeInt(bytes.size)
                    out.write(bytes)
                }
                out.flush()
                stream.fd.sync()
            }
            if (!temp.renameTo(File(entry, META))) throw IOException("could not save the dictation")
        }

        /** Null when the file is missing or damaged. */
        fun readMeta(file: File): Meta? = try {
            DataInputStream(file.inputStream().buffered()).use { input ->
                if (input.readByte().toInt() != META_VERSION) throw IOException("unknown version")
                val complete = input.readBoolean()
                fun text(): String {
                    val size = input.readInt()
                    if (size < 0 || size > file.length()) throw IOException("bad length")
                    return String(ByteArray(size).also { input.readFully(it) })
                }
                Meta(text(), text(), text(), complete)
            }
        } catch (_: IOException) {
            null
        }
    }
}
