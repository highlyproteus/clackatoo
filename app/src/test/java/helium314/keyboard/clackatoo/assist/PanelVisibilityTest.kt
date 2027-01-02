// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.clackatoo.assist

import android.Manifest
import android.app.Activity
import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.App
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.R
import helium314.keyboard.latin.settings.Settings
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The recording panel and the controller on a real view tree: window > frame (the keyboard frame) > wrapper (the key
 * wrapper, hidden in toolbar-only mode) > panel. Nothing may record, or go on recording, behind a panel nobody can see.
 */
@RunWith(RobolectricTestRunner::class)
class PanelVisibilityTest {
    private class Unavailable : AssistPanelView.Listener {
        var calls = 0
        /** What canBeSeen() said inside the callback. */
        val seenInside = ArrayList<Boolean>()
        var panel: AssistPanelView? = null
        override fun onStop() {}
        override fun onCancel() {}
        override fun onAccept() {}
        override fun onClose() {}
        override fun onOpenSettings() {}
        override fun onPanelUnavailable() {
            calls++
            seenInside += panel?.canBeSeen() == true
        }
    }

    private class FakeRecorder(val onLevel: (Float) -> Unit) : VoiceRecorder {
        var started = 0
        var stopped = 0
        var cancelled = 0
        var startResult = true
        override fun start() = startResult.also { if (it) started++ }
        override fun stop(): ShortArray { stopped++; return ShortArray(16_000) { 5000 } }
        override fun cancel() { cancelled++ }
    }

    private lateinit var activity: Activity
    private lateinit var frame: FrameLayout
    private lateinit var wrapper: FrameLayout
    private lateinit var panel: AssistPanelView

    private val width = 400
    private val height = 300

    @Before fun setUp() {
        val app = ApplicationProvider.getApplicationContext<App>()
        Settings.getInstance().loadSettings(app)
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        frame = FrameLayout(activity)
        wrapper = FrameLayout(activity)
        panel = AssistPanelView(activity)
        frame.addView(wrapper, FrameLayout.LayoutParams(-1, -1))
        wrapper.addView(panel, FrameLayout.LayoutParams(-1, -1))
        activity.setContentView(frame, ViewGroup.LayoutParams(width, height))
        idle()
        setWindowVisibility(View.VISIBLE)
        layOut()
        // a panel that was shown and hidden before keeps the size of its last layout while it is GONE
        panel.visibility = View.VISIBLE
        layOut()
        panel.hide()
        idle()
        assertTrue(panel.width > 0 && panel.height > 0, "the hidden panel keeps its old size")
    }

    /**
     * Robolectric's window never reports itself as visible (the visibility a real window's root view hands to its views);
     * this does what the root view does when a window is shown or hidden.
     */
    private fun setWindowVisibility(visibility: Int) {
        val decor = activity.window.decorView
        val attachInfo = ReflectionHelpers.getField<Any>(decor, "mAttachInfo")
        ReflectionHelpers.setField(attachInfo, "mWindowVisibility", visibility)
        decor.dispatchWindowVisibilityChanged(visibility)
    }

    @After fun tearDown() {
        activity.finish()
    }

    /** Measures and lays out the whole window now, at [width] x [height]. */
    private fun layOut() {
        val decor = activity.window.decorView
        decor.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, width, height)
        layOutFrame(width, height) // also when the frame was laid out differently before (measure results are cached)
    }

    /** Measures and lays out the keyboard frame and everything below it at [w] x [h], leaving the views above as they are. */
    private fun layOutFrame(w: Int, h: Int) {
        frame.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        frame.layout(0, 0, w, h)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun controller(recorders: MutableList<FakeRecorder>, ime: LatinIME = mock(LatinIME::class.java)): AssistController {
        val controller = AssistController(ime)
        controller.recorderFactory = { onLevel, _, _ -> FakeRecorder(onLevel).also { recorders += it } }
        controller.attachPanel(panel)
        return controller
    }

    // ---- the panel on its own

    @Test fun `an attached panel in visible parents can be seen, also while it is still hidden itself`() {
        assertTrue(panel.isAttachedToWindow)
        assertFalse(panel.isShowing)
        assertTrue(panel.canBeSeen()) // GONE itself: it has no layout yet, only the views above it count
        assertFalse(panel.isOnScreen())
    }

    @Test fun `an ancestor set to GONE hides the panel and tells the listener`() {
        val listener = Unavailable().also { it.panel = panel }
        panel.listener = listener
        panel.showListening()
        layOut()
        assertTrue(panel.canBeSeen())
        assertTrue(panel.isOnScreen())
        wrapper.visibility = View.GONE
        assertFalse(panel.canBeSeen())
        assertFalse(panel.isOnScreen())
        assertTrue(listener.calls >= 1, "calls=${listener.calls}")
        assertTrue(listener.seenInside.all { !it }, "canBeSeen inside the callback: ${listener.seenInside}")
    }

    @Test fun `a higher ancestor set to GONE or INVISIBLE hides the panel too`() {
        val listener = Unavailable().also { it.panel = panel }
        panel.listener = listener
        panel.showListening()
        layOut()
        frame.visibility = View.INVISIBLE
        assertFalse(panel.canBeSeen())
        assertTrue(listener.calls >= 1)
        frame.visibility = View.VISIBLE
        assertTrue(panel.canBeSeen())
        frame.visibility = View.GONE
        assertFalse(panel.canBeSeen())
    }

    @Test fun `a panel taken out of its parent can not be seen and the listener is told`() {
        val listener = Unavailable().also { it.panel = panel }
        panel.listener = listener
        panel.showListening()
        layOut()
        wrapper.removeView(panel)
        assertFalse(panel.isAttachedToWindow)
        assertFalse(panel.canBeSeen())
        assertTrue(listener.calls >= 1)
        assertTrue(listener.seenInside.all { !it }, "canBeSeen inside the callback: ${listener.seenInside}")
    }

    @Test fun `a panel whose whole tree leaves the window can not be seen and the listener is told`() {
        val listener = Unavailable().also { it.panel = panel }
        panel.listener = listener
        panel.showListening()
        layOut()
        activity.setContentView(View(activity)) // the panel keeps its parents, but the window loses all of them
        assertFalse(panel.isAttachedToWindow)
        assertFalse(panel.canBeSeen())
        assertTrue(listener.calls >= 1)
        assertTrue(listener.seenInside.all { !it }, "canBeSeen inside the callback: ${listener.seenInside}")
    }

    @Test fun `a panel in a window that is not shown can not be seen`() {
        val listener = Unavailable().also { it.panel = panel }
        panel.listener = listener
        panel.showListening()
        layOut()
        val before = listener.calls
        setWindowVisibility(View.GONE)
        assertFalse(panel.canBeSeen())
        assertTrue(listener.calls > before)
        setWindowVisibility(View.VISIBLE)
        assertTrue(panel.canBeSeen())
    }

    @Test fun `zero width or zero height means nothing can be seen`() {
        panel.showListening()
        layOut()
        assertTrue(panel.canBeSeen())
        // an ancestor without area
        layOutFrame(0, height)
        assertFalse(panel.canBeSeen(), "zero width")
        layOutFrame(width, 0)
        assertFalse(panel.canBeSeen(), "zero height")
        layOut()
        assertTrue(panel.canBeSeen())
        wrapper.layout(0, 0, width, 0)
        assertFalse(panel.canBeSeen(), "wrapper without height")
        layOut()
        // the shown panel itself without area
        panel.layout(0, 0, 0, height)
        assertFalse(panel.canBeSeen(), "panel without width")
        panel.layout(0, 0, width, 0)
        assertFalse(panel.canBeSeen(), "panel without height")
        assertFalse(panel.isOnScreen())
    }

    // ---- the controller: the microphone opens only once the panel is on screen, and a recording ends when it no longer is

    /** Asks for a recording and lets the window lay out and draw; returns the outcome, or null while the start is still pending. */
    private fun start(controller: AssistController, live: (() -> LiveCall)? = null): AssistController.ListeningStart? {
        var result: AssistController.ListeningStart? = null
        controller.startListening(panel, newLiveCall = live) { result = it }
        idle()
        return result
    }

    /** Keeps the key wrapper, and so the panel below it, at zero height from now on: the panel can never be on screen. */
    private fun keepPanelOffScreen() {
        wrapper.layoutParams = FrameLayout.LayoutParams(-1, 0)
        wrapper.layout(0, 0, width, 0)
    }

    private fun idleFor(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))

    /** A saved dictation ("Save dictations" is on) that was started from the panel and is recording. */
    private class Saved(val app: App, val ime: LatinIME, val controller: AssistController, val service: DictationService, val recorder: FakeRecorder)

    private fun whileSaving(test: Saved.() -> Unit) {
        val app = ApplicationProvider.getApplicationContext<App>()
        val ime = mock(LatinIME::class.java)
        val info = EditorInfo().apply { inputType = android.text.InputType.TYPE_CLASS_TEXT }
        `when`(ime.currentInputEditorInfo).thenReturn(info)
        `when`(ime.applicationContext).thenReturn(app)
        `when`(ime.getString(anyInt())).thenAnswer { app.getString(it.getArgument(0)) }
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        assertFalse(DictationPreferences.enabled(app))
        assertTrue(DictationPreferences.setEnabled(app, true))
        val recorders = ArrayList<FakeRecorder>()
        val controller = controller(recorders, ime)
        val host = Robolectric.buildService(DictationService::class.java).create()
        val speech = ModelCatalog.all.first { it.engine == SpeechEngine.WHISPER }
        try {
            controller.startListening(panel, onVisible = { controller.startSaved(panel, speech, AssistLanguages.ENGLISH, info) })
            idle()
            host.get().onStartCommand(checkNotNull(shadowOf(app).nextStartedService), 0, 1)
            val deadline = System.nanoTime() + 5_000_000_000L
            while (controller.isStarting && System.nanoTime() < deadline) { idle(); Thread.yield() }
            assertTrue(controller.isListening)
            Saved(app, ime, controller, host.get(), recorders.single()).test()
        } finally {
            SavedDictation.current?.discard()
            host.destroy()
            DictationPreferences.setEnabled(app, false)
        }
    }

    private val savedIsListening get() = SavedDictation.current?.isListening == true

    /** Every text the panel shows now. */
    private fun shown(view: View = panel): List<String> = when {
        view.visibility != View.VISIBLE -> emptyList()
        view is TextView -> listOf(view.text.toString())
        view is ViewGroup -> (0 until view.childCount).flatMap { shown(view.getChildAt(it)) }
        else -> emptyList()
    }

    @Test fun `Back hides the keyboard and an opted in recording goes on until the notification's Stop`() = whileSaving {
        assertTrue(controller.onBack())
        verify(ime).requestHideSelf(0)
        controller.onSessionChanged()
        controller.onDestroy()
        assertFalse(panel.isShowing)
        assertEquals(0, recorder.cancelled)
        assertEquals(0, recorder.stopped)
        assertTrue(savedIsListening)
        val action = checkNotNull(shadowOf(service).lastForegroundNotification).actions.single()
        action.actionIntent.send()
        service.onStartCommand(checkNotNull(shadowOf(app).nextStartedService), 0, 2)
        assertEquals(1, recorder.stopped)
        assertFalse(savedIsListening)
    }

    @Test fun `the Voice key stops a saved dictation that goes on without its panel`() = whileSaving {
        controller.onSessionChanged() // another field
        assertFalse(panel.isShowing)
        assertTrue(savedIsListening)
        controller.onVoiceKey()
        assertEquals(1, recorder.stopped)
        assertFalse(savedIsListening)
        assertTrue(app.getString(R.string.saved_voice_stopped) in shown())
        controller.onVoiceKey() // its text is still on the way
        assertEquals(1, recorder.stopped)
        assertTrue(app.getString(R.string.saved_voice_working) in shown())
    }

    @Test fun `the Check key does not wait behind a saved dictation`() = whileSaving {
        controller.onSessionChanged()
        controller.onCheckKey()
        assertTrue(app.getString(R.string.saved_voice_busy) in shown())
        assertTrue(savedIsListening)
    }

    @Test fun `a toolbar key asks before it takes the panel of a saved dictation away, hiding the keyboard does not`() = whileSaving {
        var ran = 0
        assertTrue(controller.askBeforeLeaving(KeyCode.CLIPBOARD) { ran++ })
        assertTrue(panel.isAskingToDiscard)
        controller.onKeepDictation()
        assertTrue(controller.isListening)
        assertTrue(app.getString(R.string.assist_listening) in shown())
        assertFalse(controller.askBeforeLeaving(KeyCode.NOT_SPECIFIED) { ran++ }) // the toolbar was swiped down
        assertFalse(panel.isShowing)
        assertTrue(savedIsListening)
        assertEquals(0, ran)
    }

    @Test fun `Keep does not show Listening again when the saved dictation has ended meanwhile`() = whileSaving {
        controller.onCancel()
        assertTrue(panel.isAskingToDiscard)
        checkNotNull(SavedDictation.current).stop() // its limit, or Stop in the notification
        controller.onKeepDictation()
        assertTrue(app.getString(R.string.assist_transcribing) in shown())
        assertFalse(app.getString(R.string.assist_listening) in shown())
    }

    @Test fun `recording starts when the panel can be seen`() {
        val recorders = ArrayList<FakeRecorder>()
        val controller = controller(recorders)
        assertEquals(AssistController.ListeningStart.STARTED, start(controller))
        assertEquals(1, recorders.size)
        assertEquals(1, recorders[0].started)
        assertTrue(controller.isListening)
        assertTrue(panel.isShowing)
    }

    @Test fun `recording never starts behind a hidden ancestor`() {
        val recorders = ArrayList<FakeRecorder>()
        val ime = mock(LatinIME::class.java)
        val controller = controller(recorders, ime)
        wrapper.visibility = View.GONE
        assertEquals(AssistController.ListeningStart.PANEL_HIDDEN, start(controller))
        assertEquals(0, recorders.size, "the microphone must not even be asked")
        assertTrue(controller.isIdle)
        assertFalse(panel.isShowing)
    }

    @Test fun `recording never starts in a panel without area`() {
        val recorders = ArrayList<FakeRecorder>()
        val controller = controller(recorders)
        layOutFrame(0, 0)
        assertEquals(AssistController.ListeningStart.PANEL_HIDDEN, start(controller))
        assertEquals(0, recorders.size)
        assertTrue(controller.isIdle)
    }

    @Test fun `a microphone that does not open leaves nothing listening`() {
        val recorders = ArrayList<FakeRecorder>()
        val controller = controller(recorders)
        controller.recorderFactory = { onLevel, _, _ -> FakeRecorder(onLevel).also { it.startResult = false; recorders += it } }
        assertEquals(AssistController.ListeningStart.MIC_UNAVAILABLE, start(controller))
        assertTrue(controller.isIdle)
        assertFalse(panel.isShowing)
    }

    /** After the recording was cancelled: nothing is transcribed or inserted, however late the Stop button or the audio thread comes. */
    private fun assertCancelledForGood(controller: AssistController, recorder: FakeRecorder, ime: LatinIME) {
        assertEquals(1, recorder.cancelled, "the recorder is cancelled (stopped and released) exactly once")
        assertEquals(0, recorder.stopped, "the audio is dropped, never taken")
        assertTrue(controller.isIdle)
        assertFalse(panel.isShowing)
        controller.onStop() // a late press of Stop
        recorder.onLevel(0.8f) // a late level from the audio thread
        idle()
        assertEquals(0, recorder.stopped)
        assertEquals(1, recorder.cancelled)
        assertTrue(controller.isIdle)
        // transcribing and inserting both start by asking the keyboard for the editor and the models: never happened
        verifyNoInteractions(ime)
    }

    @Test fun `hiding an ancestor while recording cancels the recording`() {
        val recorders = ArrayList<FakeRecorder>()
        val ime = mock(LatinIME::class.java)
        val controller = controller(recorders, ime)
        assertEquals(AssistController.ListeningStart.STARTED, start(controller))
        layOut()
        wrapper.visibility = View.GONE
        assertCancelledForGood(controller, recorders.single(), ime)
    }

    @Test fun `hiding the whole keyboard frame while recording cancels the recording`() {
        val recorders = ArrayList<FakeRecorder>()
        val ime = mock(LatinIME::class.java)
        val controller = controller(recorders, ime)
        start(controller)
        layOut()
        frame.visibility = View.GONE // emoji or clipboard take over
        assertCancelledForGood(controller, recorders.single(), ime)
    }

    @Test fun `detaching the panel while recording cancels the recording`() {
        val recorders = ArrayList<FakeRecorder>()
        val ime = mock(LatinIME::class.java)
        val controller = controller(recorders, ime)
        start(controller)
        layOut()
        wrapper.removeView(panel)
        assertCancelledForGood(controller, recorders.single(), ime)
    }

    @Test fun `the panel's tree leaving the window while recording cancels the recording`() {
        val recorders = ArrayList<FakeRecorder>()
        val ime = mock(LatinIME::class.java)
        val controller = controller(recorders, ime)
        start(controller)
        layOut()
        activity.setContentView(View(activity))
        assertCancelledForGood(controller, recorders.single(), ime)
    }

    @Test fun `a panel that shrinks to nothing is noticed by the level check`() {
        val recorders = ArrayList<FakeRecorder>()
        val ime = mock(LatinIME::class.java)
        val controller = controller(recorders, ime)
        start(controller)
        layOut()
        // no visibility change, so no callback: only the check on every level update (every 100 ms) can see this
        wrapper.layout(0, 0, width, 0)
        assertTrue(controller.isListening)
        recorders.single().onLevel(0.5f)
        idle()
        assertEquals(1, recorders.single().cancelled)
        assertEquals(0, recorders.single().stopped)
        assertTrue(controller.isIdle)
        assertFalse(panel.isShowing)
    }

    @Test fun `a panel that stays on screen keeps recording and shows the level`() {
        val recorders = ArrayList<FakeRecorder>()
        val controller = controller(recorders)
        start(controller)
        layOut()
        recorders.single().onLevel(0.5f)
        idle()
        assertTrue(controller.isListening)
        assertEquals(0, recorders.single().cancelled)
        assertTrue(panel.isShowing)
    }

    @Test fun `showing the wrapper again does not bring a cancelled recording back`() {
        val recorders = ArrayList<FakeRecorder>()
        val controller = controller(recorders)
        start(controller)
        layOut()
        wrapper.visibility = View.GONE
        wrapper.visibility = View.VISIBLE
        layOut()
        assertTrue(controller.isIdle)
        assertEquals(1, recorders.single().cancelled)
        assertFalse(panel.isShowing)
    }

    // ---- STARTING: the microphone stays closed until the panel is on screen

    @Test fun `the microphone is not opened before the panel is on screen`() {
        val recorders = ArrayList<FakeRecorder>()
        var lives = 0
        val controller = controller(recorders)
        var result: AssistController.ListeningStart? = null
        controller.startListening(panel, newLiveCall = { lives++; throw IllegalStateException("no live call before the microphone") }) { result = it }
        // the panel was made visible but has not been laid out or drawn yet
        assertTrue(controller.isStarting)
        assertEquals(0, recorders.size, "the recorder is not even created")
        assertEquals(0, lives)
        assertEquals(null, result)
        assertTrue(panel.isShowing)
    }

    @Test fun `the microphone opens once, as soon as the panel is on screen`() {
        val recorders = ArrayList<FakeRecorder>()
        val controller = controller(recorders)
        var result: AssistController.ListeningStart? = null
        var results = 0
        controller.startListening(panel) { result = it; results++ }
        assertEquals(0, recorders.size)
        idle() // the panel's first layout and draw
        assertEquals(AssistController.ListeningStart.STARTED, result)
        assertEquals(1, results)
        assertEquals(1, recorders.size)
        assertEquals(1, recorders.single().started)
        assertTrue(controller.isListening)
        idle(); idleFor(AssistController.START_TIMEOUT_MS + 100) // the timeout of the start does nothing to a recording
        assertTrue(controller.isListening)
        assertEquals(1, recorders.single().started)
    }

    @Test fun `a live call is created only when the microphone opens`() {
        val recorders = ArrayList<FakeRecorder>()
        val controller = controller(recorders)
        var lives = 0
        controller.startListening(panel, newLiveCall = { lives++; LiveCall() }) { }
        assertEquals(0, lives)
        idle()
        assertEquals(1, lives)
        assertEquals(1, recorders.single().started)
    }

    @Test fun `a start whose panel is never on screen is cancelled at the timeout with the microphone never opened`() {
        val recorders = ArrayList<FakeRecorder>()
        var lives = 0
        val controller = controller(recorders)
        var result: AssistController.ListeningStart? = null
        controller.startListening(panel, newLiveCall = { lives++; LiveCall() }) { result = it }
        keepPanelOffScreen()
        idleFor(AssistController.START_TIMEOUT_MS - 100)
        assertTrue(controller.isStarting)
        assertEquals(null, result)
        idleFor(200)
        assertEquals(AssistController.ListeningStart.PANEL_HIDDEN, result)
        assertEquals(0, recorders.size)
        assertEquals(0, lives)
        assertTrue(controller.isIdle)
        assertFalse(panel.isShowing)
        // nothing happens later either
        idleFor(AssistController.START_TIMEOUT_MS)
        assertEquals(0, recorders.size)
    }

    private fun assertNeverOpened(controller: AssistController, recorders: List<FakeRecorder>, lives: () -> Int) {
        keepPanelOffScreen() // had the start survived, nothing but the timeout could have ended it
        idleFor(AssistController.START_TIMEOUT_MS + 200)
        restoreLayout()
        idle()
        assertEquals(0, recorders.size, "the microphone was never asked for")
        assertEquals(0, lives())
        assertTrue(controller.isIdle)
    }

    private fun restoreLayout() {
        wrapper.layoutParams = FrameLayout.LayoutParams(-1, -1)
        layOut()
    }

    @Test fun `every way out of a pending start leaves the microphone closed`() {
        val ways = linkedMapOf<String, (AssistController) -> Unit>(
            "close" to { it.close() },
            "the field, keyboard or language changed" to { it.onSessionChanged() },
            "Stop" to { it.onStop() },
            "Cancel" to { it.onCancel() },
            "the panel is replaced" to { it.attachPanel(AssistPanelView(activity)) },
            "an ancestor is hidden" to { wrapper.visibility = View.GONE },
            "the whole keyboard frame is hidden" to { frame.visibility = View.GONE },
            "the panel is detached" to { wrapper.removeView(panel) },
            "the window content is replaced" to { activity.setContentView(View(activity)) },
        )
        for ((name, way) in ways) {
            tearDownViews(); setUp()
            val recorders = ArrayList<FakeRecorder>()
            var lives = 0
            val controller = controller(recorders)
            controller.startListening(panel, newLiveCall = { lives++; LiveCall() }) { }
            assertTrue(controller.isStarting, name)
            way(controller)
            idle()
            assertTrue(controller.isIdle, name)
            assertEquals(0, recorders.size, name)
            assertEquals(0, lives, name)
            idleFor(AssistController.START_TIMEOUT_MS + 200)
            assertEquals(0, recorders.size, "$name: nor later")
            assertEquals(0, lives, "$name: nor later")
            assertTrue(controller.isIdle, name)
        }
    }

    private fun tearDownViews() { activity.finish() }

    @Test fun `a late layout of a cancelled start does nothing, and does not disturb the next start`() {
        val recorders = ArrayList<FakeRecorder>()
        val controller = controller(recorders)
        var first = 0
        controller.startListening(panel) { first++ }
        controller.close() // before any layout happened
        idle() // the layout and draw that the cancelled start was waiting for
        assertEquals(0, recorders.size)
        assertEquals(0, first)
        assertTrue(controller.isIdle)
        var second: AssistController.ListeningStart? = null
        controller.startListening(panel) { second = it }
        idle()
        assertEquals(AssistController.ListeningStart.STARTED, second)
        assertEquals(1, recorders.size)
        assertEquals(0, first, "the first start never reports")
    }

    @Test fun `a microphone that does not open ends the start`() {
        val recorders = ArrayList<FakeRecorder>()
        val controller = controller(recorders)
        controller.recorderFactory = { onLevel, _, _ -> FakeRecorder(onLevel).also { it.startResult = false; recorders += it } }
        assertEquals(AssistController.ListeningStart.MIC_UNAVAILABLE, start(controller))
        assertTrue(controller.isIdle)
    }

    @Test fun `a panel that leaves the screen once recording is closed at the first level update, with no allowance`() {
        val recorders = ArrayList<FakeRecorder>()
        val controller = controller(recorders)
        assertEquals(AssistController.ListeningStart.STARTED, start(controller))
        wrapper.layout(0, 0, width, 0)
        recorders.single().onLevel(0.5f)
        idle()
        assertEquals(1, recorders.single().cancelled)
        assertTrue(controller.isIdle)
    }

    @Test fun `a second start does not open the microphone on the stale size of the hidden panel`() {
        val recorders = ArrayList<FakeRecorder>()
        val controller = controller(recorders)
        assertEquals(AssistController.ListeningStart.STARTED, start(controller))
        assertEquals(1, recorders.size)
        controller.close() // hides the panel: GONE, but it keeps its old width and height
        assertTrue(panel.width > 0 && panel.height > 0)
        var result: AssistController.ListeningStart? = null
        controller.startListening(panel) { result = it }
        // no layout or draw has run yet since the panel was made visible again
        assertTrue(panel.isLayoutRequested)
        assertEquals(1, recorders.size, "no second recorder before the layout")
        assertTrue(controller.isStarting)
        assertEquals(null, result)
        idle()
        assertEquals(2, recorders.size)
        assertEquals(AssistController.ListeningStart.STARTED, result)
        assertFalse(panel.isLayoutRequested, "the microphone opened after the layout")
    }

    @Test fun `many starts in a row each wait for their layout`() {
        val recorders = ArrayList<FakeRecorder>()
        val controller = controller(recorders)
        repeat(5) { n ->
            controller.startListening(panel) { }
            assertEquals(n, recorders.size, "start ${n + 1}: nothing before the layout")
            idle()
            assertEquals(n + 1, recorders.size)
            controller.close()
        }
    }

    @Test fun `the window being hidden while a start is pending cancels it, microphone closed`() {
        val recorders = ArrayList<FakeRecorder>()
        val controller = controller(recorders)
        controller.startListening(panel) { }
        assertTrue(controller.isStarting)
        setWindowVisibility(View.GONE)
        idle()
        assertTrue(controller.isIdle)
        setWindowVisibility(View.VISIBLE)
        idle(); idleFor(AssistController.START_TIMEOUT_MS + 100)
        assertEquals(0, recorders.size)
    }

    @Test fun `a recording whose panel loses its area ends on the next frame, without waiting for a level update`() {
        val recorders = ArrayList<FakeRecorder>()
        val controller = controller(recorders)
        assertEquals(AssistController.ListeningStart.STARTED, start(controller))
        assertTrue(controller.isListening)
        wrapper.layoutParams = FrameLayout.LayoutParams(-1, 0)
        idle() // the next layout and draw: the panel has no area any more
        assertTrue(controller.isIdle)
        assertEquals(1, recorders.single().cancelled)
        assertEquals(0, recorders.single().stopped)
    }

    /** How many pre-draw listeners the window's view tree observer holds (the panel shares the window's observer). */
    private fun preDrawListeners(): Int {
        val listeners = ReflectionHelpers.getField<Any?>(panel.viewTreeObserver, "mOnPreDrawListeners") ?: return 0
        return ReflectionHelpers.callInstanceMethod<Int>(listeners, "size")
    }

    @Test fun `no pre-draw listener outlives a pending start or a recording, whichever way it ends`() {
        val ways = linkedMapOf<String, (AssistController) -> Unit>(
            "close" to { it.close() },
            "the session changed" to { it.onSessionChanged() },
            "Cancel, then Discard" to { it.onCancel(); it.onDiscardDictation() },
            "Stop" to { it.onStop() },
            "hidden ancestor" to { wrapper.visibility = View.GONE },
        )
        for (listening in listOf(false, true)) for ((name, way) in ways) {
            tearDownViews(); setUp()
            val baseline = preDrawListeners()
            val recorders = ArrayList<FakeRecorder>()
            val controller = controller(recorders)
            controller.startListening(panel) { }
            if (listening) idle()
            assertEquals(if (listening) 1 else 0, recorders.size, name)
            assertTrue(preDrawListeners() > baseline, "$name: a listener is registered while waiting or recording")
            way(controller)
            idle()
            assertEquals(baseline, preDrawListeners(), "$name (${if (listening) "recording" else "pending"}): the listener is removed")
        }
    }

    @Test fun `a message or the needs-a-model sheet also removes the watches`() {
        val recorders = ArrayList<FakeRecorder>()
        val controller = controller(recorders)
        val baseline = preDrawListeners()
        start(controller)
        assertTrue(preDrawListeners() > baseline)
        controller.close()
        assertEquals(baseline, preDrawListeners())
        // a frame without area after the recording ended touches nothing and a later start works
        wrapper.layoutParams = FrameLayout.LayoutParams(-1, 0)
        idle()
        assertTrue(controller.isIdle)
        restoreLayout()
        start(controller)
        assertEquals(2, recorders.size)
        assertTrue(controller.isListening)
    }

    // ---- leaving a dictation asks first, and the screen stays on while it runs

    @Test fun `Cancel while recording asks first, and the recording goes on until Discard`() {
        val recorders = ArrayList<FakeRecorder>()
        val controller = controller(recorders)
        assertEquals(AssistController.ListeningStart.STARTED, start(controller))
        controller.onCancel()
        assertTrue(panel.isAskingToDiscard)
        assertTrue(controller.isListening, "the question does not end the recording")
        recorders.single().onLevel(0.5f)
        idle()
        assertTrue(controller.isListening, "the panel is still on screen, so recording goes on")
        controller.onKeepDictation()
        assertFalse(panel.isAskingToDiscard)
        assertTrue(controller.isListening)
        assertEquals(0, recorders.single().cancelled)
        controller.onCancel()
        controller.onDiscardDictation()
        assertEquals(1, recorders.single().cancelled)
        assertEquals(0, recorders.single().stopped, "discarded audio is dropped, never transcribed")
        assertTrue(controller.isIdle)
        assertFalse(panel.isShowing)
    }

    @Test fun `a recording that fills up while the question shows closes the microphone and is never transcribed on Discard`() {
        val recorders = ArrayList<FakeRecorder>()
        val ime = mock(LatinIME::class.java)
        val controller = controller(recorders, ime)
        var full: () -> Unit = {}
        controller.recorderFactory = { onLevel, onFull, _ -> full = onFull; FakeRecorder(onLevel).also { recorders += it } }
        start(controller)
        controller.onCancel()
        full() // the length limit, from the audio thread
        idle()
        assertEquals(1, recorders.single().stopped, "the microphone is closed at the limit")
        assertTrue(panel.isAskingToDiscard, "the question stays: the audio waits for the answer")
        assertFalse(controller.isIdle)
        controller.onDiscardDictation()
        assertTrue(controller.isIdle)
        assertFalse(panel.isShowing)
        verifyNoInteractions(ime) // transcribing starts by asking the keyboard for the editor and the models: never happened
    }

    @Test fun `a recording that fills up while the question shows is dropped when its panel leaves the screen`() {
        val recorders = ArrayList<FakeRecorder>()
        val ime = mock(LatinIME::class.java)
        val controller = controller(recorders, ime)
        var full: () -> Unit = {}
        controller.recorderFactory = { onLevel, onFull, _ -> full = onFull; FakeRecorder(onLevel).also { recorders += it } }
        start(controller)
        controller.onCancel()
        full()
        idle()
        wrapper.visibility = View.GONE
        idle()
        assertTrue(controller.isIdle)
        controller.onKeepDictation() // too late: nothing is left to keep
        verifyNoInteractions(ime)
    }

    /** Clicks the panel's button labelled [label]; fails if there is none on screen. */
    private fun press(label: String) {
        val found = ArrayList<View>()
        panel.findViewsWithText(found, label, View.FIND_VIEWS_WITH_TEXT)
        found.single { it.isShown }.performClick()
    }

    @Test fun `the discard question covers the recording's buttons, which come back on Keep`() {
        val recorders = ArrayList<FakeRecorder>()
        val controller = controller(recorders)
        start(controller)
        press("Cancel")
        assertTrue(panel.isAskingToDiscard)
        press("Keep")
        assertFalse(panel.isAskingToDiscard)
        // Stop is a button of the recording state again: it ends the recording and takes the audio
        press("Stop")
        assertEquals(1, recorders.single().stopped)
        assertEquals(0, recorders.single().cancelled)
    }

    @Test fun `Back while recording asks, Back again keeps dictating, and Discard then hides the keyboard`() {
        val recorders = ArrayList<FakeRecorder>()
        val ime = mock(LatinIME::class.java)
        val controller = controller(recorders, ime)
        start(controller)
        assertTrue(controller.onBack(), "Back is taken while recording")
        assertTrue(controller.takesBackUp())
        assertTrue(panel.isAskingToDiscard)
        assertTrue(controller.onBack())
        assertFalse(panel.isAskingToDiscard, "Back again answers Keep")
        assertTrue(controller.isListening)
        verify(ime, never()).requestHideSelf(0)
        controller.onBack()
        controller.onDiscardDictation()
        assertEquals(1, recorders.single().cancelled)
        assertTrue(controller.isIdle)
        verify(ime).requestHideSelf(0)
    }

    @Test fun `a key during a recording runs only after Discard, and the Voice key stays Stop`() {
        val recorders = ArrayList<FakeRecorder>()
        val controller = controller(recorders)
        start(controller)
        assertFalse(controller.askBeforeLeaving(KeyCode.VOICE_INPUT) { error("Stop is never held back") })
        var opened = 0
        assertTrue(controller.askBeforeLeaving(KeyCode.CLIPBOARD) { opened++ })
        assertTrue(panel.isAskingToDiscard)
        controller.onKeepDictation()
        assertEquals(0, opened, "Keep drops the key")
        assertTrue(controller.isListening)
        controller.askBeforeLeaving(KeyCode.CLIPBOARD) { opened++ }
        controller.onDiscardDictation()
        assertEquals(1, opened)
        assertTrue(controller.isIdle)
        assertEquals(1, recorders.single().cancelled)
    }

    @Test fun `without a dictation nothing is asked or held back`() {
        val controller = controller(ArrayList())
        assertFalse(controller.onBack())
        assertFalse(controller.takesBackUp())
        assertFalse(controller.askBeforeLeaving(KeyCode.CLIPBOARD) { })
        controller.startListening(panel) { } // a pending start: the microphone is closed, nothing to lose
        assertTrue(controller.isStarting)
        assertFalse(controller.onBack())
        controller.onCancel()
        assertTrue(controller.isIdle, "Cancel before the microphone opened closes at once")
        assertFalse(panel.isAskingToDiscard)
    }

    @Test fun `the screen is kept on from the start of a recording until it ends, however it ends`() {
        val ways = linkedMapOf<String, (AssistController) -> Unit>(
            "Discard" to { it.onCancel(); it.onDiscardDictation() },
            "the session changed" to { it.onSessionChanged() },
            "hidden ancestor" to { wrapper.visibility = View.GONE },
        )
        for ((name, way) in ways) {
            tearDownViews(); setUp()
            val controller = controller(ArrayList())
            assertFalse(panel.keepScreenOn, name)
            controller.startListening(panel) { }
            assertTrue(panel.keepScreenOn, "$name: while the start waits for the panel")
            idle()
            assertTrue(controller.isListening, name)
            assertTrue(panel.keepScreenOn, "$name: while recording")
            way(controller)
            idle()
            assertTrue(controller.isIdle, name)
            assertFalse(panel.keepScreenOn, "$name: after the recording ended")
        }
    }
}
