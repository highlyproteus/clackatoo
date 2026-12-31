// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.clackatoo.assist

import android.content.Context
import androidx.annotation.MainThread
import androidx.core.os.UserManagerCompat
import java.io.File
import java.io.IOException

/**
 * The opt-in to saved dictations ("Save dictations" in Settings > Voice typing): off until the user turns it on.
 *
 * It is a marker file, not a preference, because nothing but the user may turn it on: preferences travel in the
 * settings backup and are readable before the first unlock. The no-backup folder is left out of the settings backup and
 * of Android's own backup and device transfer. It is credential-protected: until the phone has been unlocked this is off,
 * and the folder is not touched.
 */
internal object DictationPreferences {
    private const val MARKER = "save_dictations"

    fun enabled(context: Context): Boolean = UserManagerCompat.isUserUnlocked(context) && marker(context).exists()

    /**
     * Returns the setting as it is stored afterwards: unchanged if it could not be saved. Turning it off withdraws the
     * consent a running recording was started on, so that recording ends before this returns.
     */
    @MainThread
    fun setEnabled(context: Context, enabled: Boolean): Boolean {
        val marker = marker(context)
        try {
            if (enabled) marker.createNewFile() else marker.delete()
        } catch (_: IOException) { } // no space left
        if (!enabled) SavedDictation.current?.stop()
        return enabled(context)
    }

    private fun marker(context: Context) = File(context.applicationContext.noBackupFilesDir, MARKER)
}
