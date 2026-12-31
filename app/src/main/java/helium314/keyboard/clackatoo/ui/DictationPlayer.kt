// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.clackatoo.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.IOException

/**
 * Plays the audio of one saved dictation at a time. The media player and the audio focus are given back however it ends: at
 * its last sample, by [stop], when [scope] is cancelled, or when another app or a call needs the speaker.
 */
internal class DictationPlayer(private val context: Context, private val scope: CoroutineScope) {
    /** The id of the dictation that is playing, or null. */
    var playing by mutableStateOf<String?>(null)
        private set
    private var job: Job? = null

    /** Plays dictation [id] from its start, instead of what is playing; [file] is asked for its audio off the main thread. */
    fun play(id: String, file: () -> File, onFailed: () -> Unit) {
        val previous = job
        job = scope.launch {
            previous?.cancelAndJoin()
            playing = id
            try {
                if (!playToEnd(file)) onFailed()
            } finally {
                playing = null
            }
        }
    }

    /** Ends the job itself and not a state that the next composition acts on: in the background nothing is composed. */
    fun stop() {
        job?.cancel()
    }

    /** False when it cannot be played. */
    @Suppress("DEPRECATION") // the replacement of the audio focus calls needs Android 8
    private suspend fun playToEnd(file: () -> File): Boolean {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val ended = CompletableDeferred<Boolean>()
        val onFocusChange = AudioManager.OnAudioFocusChangeListener { change ->
            // a call or another player, but not a notification sound, which only asks the others to be quieter
            if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) ended.complete(true)
        }
        // what was heard on headphones must not go on from the loudspeaker when they are unplugged
        val onHeadphonesGone = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                ended.complete(true)
            }
        }
        val player = MediaPlayer()
        context.registerReceiver(onHeadphonesGone, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        try {
            player.setAudioAttributes(attributes())
            player.setOnCompletionListener { ended.complete(true) }
            player.setOnErrorListener { _, _, _ ->
                ended.complete(false)
                true
            }
            withContext(Dispatchers.IO) {
                FileInputStream(file()).use { player.setDataSource(it.fd) }
                player.prepare()
            }
            val focus = audio.requestAudioFocus(onFocusChange, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            if (focus != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false // during a call
            player.start()
            return ended.await()
        } catch (_: IOException) {
            return false
        } finally {
            audio.abandonAudioFocus(onFocusChange)
            context.unregisterReceiver(onHeadphonesGone)
            player.release()
        }
    }

    private fun attributes() = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .apply {
            // as private as the screen: other apps cannot record it, while Android's own captions still work
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_SYSTEM)
        }
        .build()
}
