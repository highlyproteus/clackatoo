// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.clackatoo.assist

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.os.Looper
import android.provider.Settings.Secure
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.Duration
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class SavedRecordingTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val host = Robolectric.buildService(DictationService::class.java)
    private var listening = false
    private var deliveries = 0
    private var visible = true
    private lateinit var feed: (ShortArray, Int) -> Unit
    private val panel = object : SavedRecording.Panel {
        override fun canStart() = visible
        override fun listening() { listening = true }
        override fun working() { listening = false }
        override fun live(committed: String, partial: String) = Unit
        override fun level(value: Float) = Unit
        override fun finished(text: String?, error: Int?) { deliveries++ }
    }
    private val request = SavedRecording(
        AssistLanguages.ENGLISH, ModelCatalog.all.first { it.engine == SpeechEngine.WHISPER }, true,
        { _, _, chunk ->
            feed = checkNotNull(chunk)
            object : VoiceRecorder {
                override fun start() = true
                override fun stop() = ShortArray(200) // deliberately too short for inference
                override fun cancel() { listening = false }
            }
        }, panel,
    )

    @BeforeTest fun setup() {
        app.prefs().edit().remove(Settings.PREF_ALWAYS_INCOGNITO_MODE).commit()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.RECORD_AUDIO)
        DictationPreferences.setEnabled(app, true)
        host.create()
    }

    @AfterTest fun teardown() {
        SavedDictation.current?.discard()
        app.prefs().edit().remove(Settings.PREF_ALWAYS_INCOGNITO_MODE).commit()
        host.destroy()
    }

    private fun launch() {
        SavedDictation.begin(app, request)
        val start = assertNotNull(shadowOf(app).nextStartedService)
        host.get().onStartCommand(start, 0, 1)
        await { listening || SavedDictation.current == null }
    }

    private fun await(ready: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!ready() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.yield()
        }
        assertTrue(ready(), "Foreground transition did not finish")
    }

    @Test fun `notification stops detached capture and no result goes to another field`() {
        launch()
        assertTrue(listening)
        val note = assertNotNull(shadowOf(host.get()).lastForegroundNotification)
        feed(shortArrayOf(1, 2), 2)
        request.detach()
        visible = false
        assertTrue(request.isListening)
        feed(shortArrayOf(3, 4), 2)
        note.actions.single().actionIntent.send()
        host.get().onStartCommand(assertNotNull(shadowOf(app).nextStartedService), 0, 2)
        await { SavedDictation.current == null }
        assertFalse(request.isListening)
        assertEquals(0, deliveries)
        val history = DictationHistory(app)
        val entry = history.entries().single()
        assertEquals(listOf<Short>(1, 2, 3, 4), history.samples(entry.id).toList())
        assertFalse(entry.complete)
    }

    @Test fun `a panel lost before the service opens never starts capture`() {
        visible = false
        launch()
        assertFalse(listening)
        assertFalse(::feed.isInitialized)
        assertTrue(DictationHistory(app).entries().isEmpty())
    }

    @Test fun `a blocked notification cannot authorize recording`() {
        shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)
        SavedDictation.begin(app, request)
        assertNull(shadowOf(app).nextStartedService)
        assertFalse(::feed.isInitialized)
        assertNull(SavedDictation.current)
        assertTrue(DictationHistory(app).entries().isEmpty())
    }

    @Test fun `switching to incognito while the keyboard is hidden closes the microphone`() {
        launch()
        request.detach()
        app.prefs().edit().putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, true).apply()
        await { !request.isListening }
        await { SavedDictation.current == null }
        assertEquals(0, deliveries)
    }

    @Test fun `hiding before foreground promotion consumes the pending start without recording`() {
        SavedDictation.begin(app, request)
        val start = assertNotNull(shadowOf(app).nextStartedService)
        request.detach()
        host.get().onStartCommand(start, 0, 1)
        assertNotNull(shadowOf(host.get()).lastForegroundNotification)
        assertFalse(::feed.isInitialized)
        assertNull(SavedDictation.current)
    }

    @Test fun `entering an incognito editor ends capture but keeps the earlier audio`() {
        launch()
        feed(shortArrayOf(75, 85), 2)
        request.detach()
        AssistController(mock(LatinIME::class.java)).onEditorStarted(EditorInfo().apply {
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        })
        assertFalse(request.isListening)
        await { SavedDictation.current == null }
        assertEquals(2, DictationHistory(app).entries().single().samples)
        assertEquals(0, deliveries)
    }

    @Test fun `choosing another keyboard closes the microphone and keeps the audio`() {
        fun choose(id: String) = Secure.putString(app.contentResolver, Secure.DEFAULT_INPUT_METHOD, id)
        fun pass(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))
        choose("${app.packageName}/.LatinIME")
        launch()
        feed(shortArrayOf(1, 2), 2)
        request.detach()
        pass(2)
        assertTrue(request.isListening)
        choose("another.keyboard/.Ime")
        pass(1)
        assertFalse(request.isListening)
        await { SavedDictation.current == null }
        assertEquals(2, DictationHistory(app).entries().single().samples)
    }

    @Test fun `turning off save dictations stops an active recording synchronously`() {
        launch()
        feed(shortArrayOf(10, 20), 2)
        request.detach()
        assertFalse(DictationPreferences.setEnabled(app, false))
        assertFalse(request.isListening)
        await { SavedDictation.current == null }
        assertEquals(2, DictationHistory(app).entries().single().samples)
    }

    @Test fun `explicit discard removes audio even after the panel has closed`() {
        launch()
        feed(shortArrayOf(200, 300), 2)
        assertEquals(2, DictationHistory(app).entries().single().samples)
        request.discard()
        assertFalse(request.isListening)
        await { DictationHistory(app).entries().isEmpty() }
    }
}
