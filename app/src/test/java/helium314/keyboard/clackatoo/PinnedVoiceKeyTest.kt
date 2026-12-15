// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.clackatoo

import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.latin.common.Constants.Separators
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.ToolbarKey
import helium314.keyboard.latin.utils.getPinnedToolbarKeys
import helium314.keyboard.latin.utils.pinVoiceKeyOnUpgrade
import helium314.keyboard.latin.utils.removePinnedKey
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals

/** The Voice key is on the suggestion strip (a pinned key) unless the user decided otherwise. */
@RunWith(RobolectricTestRunner::class)
class PinnedVoiceKeyTest {
    private val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("pinned-voice-test", Context.MODE_PRIVATE)

    private fun list(vararg on: ToolbarKey) =
        ToolbarKey.entries.filter { it != ToolbarKey.CLOSE_HISTORY }.joinToString(Separators.ENTRY) { it.name + Separators.KV + (it in on) }

    @Test fun `a new install has the Voice key pinned and nothing else`() {
        prefs.edit { clear() }
        assertEquals(listOf(ToolbarKey.VOICE), getPinnedToolbarKeys(prefs))
    }

    @Test fun `an install that never touched its pinned keys gets the Voice key`() {
        prefs.edit { clear() }
        pinVoiceKeyOnUpgrade(prefs)
        assertEquals(listOf(ToolbarKey.VOICE), getPinnedToolbarKeys(prefs))
    }

    @Test fun `an install with its own pinned keys gets the Voice key after them`() {
        prefs.edit { clear(); putString(Settings.PREF_PINNED_TOOLBAR_KEYS, list(ToolbarKey.CLIPBOARD, ToolbarKey.UNDO)) }
        pinVoiceKeyOnUpgrade(prefs)
        assertEquals(listOf(ToolbarKey.CLIPBOARD, ToolbarKey.UNDO, ToolbarKey.VOICE), getPinnedToolbarKeys(prefs))
    }

    @Test fun `an install that stored an empty pinned list gets the Voice key`() {
        prefs.edit { clear(); putString(Settings.PREF_PINNED_TOOLBAR_KEYS, list()) }
        pinVoiceKeyOnUpgrade(prefs)
        assertEquals(listOf(ToolbarKey.VOICE), getPinnedToolbarKeys(prefs))
    }

    @Test fun `the Voice key does not come back for someone who took it off the toolbar`() {
        val toolbarWithoutVoice = list(ToolbarKey.SETTINGS, ToolbarKey.CLIPBOARD)
        // the pinned keys were never touched: the new default must not apply
        prefs.edit { clear(); putString(Settings.PREF_TOOLBAR_KEYS, toolbarWithoutVoice) }
        pinVoiceKeyOnUpgrade(prefs)
        assertEquals(emptyList(), getPinnedToolbarKeys(prefs))
        // the pinned keys were chosen: they stay as they are
        prefs.edit { clear(); putString(Settings.PREF_TOOLBAR_KEYS, toolbarWithoutVoice); putString(Settings.PREF_PINNED_TOOLBAR_KEYS, list(ToolbarKey.CLIPBOARD)) }
        pinVoiceKeyOnUpgrade(prefs)
        assertEquals(listOf(ToolbarKey.CLIPBOARD), getPinnedToolbarKeys(prefs))
    }

    @Test fun `unpinning the Voice key is kept`() {
        prefs.edit { clear() }
        removePinnedKey(prefs, ToolbarKey.VOICE)
        assertEquals(emptyList(), getPinnedToolbarKeys(prefs))
    }
}
