// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.clackatoo.assist

import android.app.Application
import android.content.Context
import android.os.UserManager
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.latin.utils.DeviceProtectedUtils
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.latin.utils.protectedPrefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Only the user turns saved dictations on: a restored settings backup does not, and nothing does before the first unlock. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DictationPreferencesTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()

    /** Everything the settings backup reads (see BackupRestorePreference). */
    private fun exportable(): List<Any> = listOf(
        app.prefs().all.toMap(), app.protectedPrefs().all.toMap(), files(app.filesDir), files(DeviceProtectedUtils.getFilesDir(app)),
    )

    private fun files(dir: File) = dir.walk().filter { it.isFile }.toSet()

    @Test fun `it is off at first, and the settings backup never sees it`() {
        assertFalse(DictationPreferences.enabled(app))
        val before = exportable()
        assertTrue(DictationPreferences.setEnabled(app, true))
        assertTrue(DictationPreferences.enabled(app))
        assertEquals(before, exportable())
        assertFalse(DictationPreferences.setEnabled(app, false))
        assertFalse(DictationPreferences.enabled(app))
    }

    @Test fun `it is off until the phone is unlocked`() {
        assertTrue(DictationPreferences.setEnabled(app, true))
        val user = shadowOf(app.getSystemService(Context.USER_SERVICE) as UserManager)
        user.setUserUnlocked(false)
        assertFalse(DictationPreferences.enabled(app))
        user.setUserUnlocked(true)
        assertTrue(DictationPreferences.enabled(app))
    }
}
