// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.clackatoo.assist

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import helium314.keyboard.latin.R

/** The process-local request is the authority to start, never an Intent or a service restart. */
class DictationService : Service() {
    private var recording: SavedRecording? = null

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val request = SavedDictation.current
        val matches = request != null && intent?.data?.schemeSpecificPart == request.token
        if (intent?.action == STOP) {
            if (matches && recording === request) request?.stop()
            if (recording == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        if (recording != null) return START_NOT_STICKY
        try {
            // Even a START that lost its panel in transit must meet Android's foreground deadline.
            val authorized = request?.takeIf { matches && intent?.action == START && notificationAllowed() }
            publish(authorized, listening = authorized != null)
            if (authorized == null) {
                if (matches) request?.failStart()
                stopSelf(startId)
                return START_NOT_STICKY
            }
            recording = authorized
            authorized.start(this)
        } catch (_: RuntimeException) {
            // Android can deny foreground microphone access even with RECORD_AUDIO granted.
            if (matches) request?.failStart()
            recording = null
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    internal fun notificationAllowed() = notificationsAvailable(this)

    internal fun publish(request: SavedRecording?, listening: Boolean) {
        val note = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.sym_keyboard_voice_lxx)
            .setContentTitle(getString(when {
                request == null -> R.string.assist_voice_title
                listening -> R.string.saved_voice_recording
                else -> R.string.assist_transcribing
            }))
            .setContentText(getString(R.string.saved_voice_destination))
            .setOnlyAlertOnce(true).setOngoing(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC) // fixed texts only; a locked phone must show that it records, and Stop
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (listening && request != null) {
            val stop = PendingIntent.getService(this, 0, command(this, STOP, request), PendingIntent.FLAG_IMMUTABLE)
            note.addAction(0, getString(R.string.assist_stop), stop).setDeleteIntent(stop)
        }
        ServiceCompat.startForeground(this, NOTIFICATION, note.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
    }

    internal fun finish(request: SavedRecording) {
        if (recording !== request) return
        recording = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        recording?.interrupt()
        recording = null
        super.onDestroy()
    }

    internal companion object {
        internal const val CHANNEL = "active_voice_typing"
        private const val NOTIFICATION = 4237
        private const val START = "voice.start"
        private const val STOP = "voice.stop"

        // Per-recording action identity prevents an old notification from stopping a newer recording.
        private fun command(context: Context, action: String, request: SavedRecording) =
            Intent(context, DictationService::class.java).setAction(action).setData(android.net.Uri.parse("dictation:${request.token}"))

        private fun notificationsAvailable(context: Context): Boolean {
            val manager = NotificationManagerCompat.from(context)
            if (!manager.areNotificationsEnabled()) return false
            if (Build.VERSION.SDK_INT < 26) return true
            val channel = manager.getNotificationChannel(CHANNEL) ?: return false
            return channel.importance != NotificationManager.IMPORTANCE_NONE
        }

        fun launch(context: Context, request: SavedRecording) {
            if (Build.VERSION.SDK_INT >= 26) {
                // makes no sound, but is not a "silent" one, which Android leaves out of the lock screen: Stop has to be there
                val channel = NotificationChannel(CHANNEL, context.getString(R.string.assist_voice_title), NotificationManager.IMPORTANCE_DEFAULT)
                channel.setSound(null, null)
                context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
            }
            if (!notificationsAvailable(context)) return request.failStart()
            ContextCompat.startForegroundService(context, command(context, START, request))
        }
    }
}
