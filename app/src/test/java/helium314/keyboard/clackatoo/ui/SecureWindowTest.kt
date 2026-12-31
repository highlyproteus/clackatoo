// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.clackatoo.ui

import android.os.Looper
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The dictation history keeps its window out of screenshots and the recent apps view for as long as it can be seen. */
@RunWith(RobolectricTestRunner::class)
class SecureWindowTest {
    @Test fun `a history that is opened again while it is closing stays secure`() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        fun isSecure(): Boolean {
            shadowOf(Looper.getMainLooper()).idle()
            return activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
        }
        val screens = mutableStateListOf("closing")
        activity.setContent { screens.forEach { key(it) { SecureWindowEffect() } } }
        assertTrue(isSecure())

        screens.add("opened again") // both are composed while the navigation fades from one to the other
        assertTrue(isSecure())
        screens.remove("closing")
        assertTrue(isSecure())

        screens.clear()
        assertFalse(isSecure())
    }
}
