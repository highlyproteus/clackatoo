// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.clackatoo.assist

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.provider.Settings.Secure
import android.widget.Toast
import helium314.keyboard.clackatoo.models.ModelChoice
import helium314.keyboard.latin.R
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID

/** At most one foreground recording or explicit re-transcription. All transitions run on Main. */
internal object SavedDictation {
    private val active = MutableStateFlow<String?>(null)
    val activeId: StateFlow<String?> = active
    var current: SavedRecording? = null
        private set

    fun begin(context: Context, request: SavedRecording) {
        if (current != null || active.value != null) return request.failStart()
        current = request
        try {
            DictationService.launch(context, request)
        } catch (_: RuntimeException) {
            request.failStart()
        }
    }

    fun opened(request: SavedRecording, id: String) {
        if (current === request) active.value = id
    }

    fun end(request: SavedRecording) {
        if (current !== request) return
        current = null
        active.value = null
    }

    suspend fun retry(context: Context, entry: DictationHistory.Entry): Boolean = withContext(Dispatchers.Main.immediate) {
        if (current != null || active.value != null) return@withContext false
        val language = AssistLanguages.all.firstOrNull { it.code == entry.language } ?: return@withContext false
        val app = context.applicationContext
        val history = DictationHistory(app)
        val store = AssistSettings.modelStore(app)
        val speech = store.best(ModelKind.SPEECH, ModelChoice.selectedId(app, ModelKind.SPEECH), language.code, ModelChoice::runsHere)
            ?: return@withContext false
        val client = MlClient(app)
        active.value = entry.id
        try {
            val samples = withContext(Dispatchers.IO) { history.samples(entry.id) }
            if (AudioRecorder.isSilent(samples)) return@withContext false
            val live = if (speech.engine == SpeechEngine.PARAKEET) {
                if (!withContext(Dispatchers.IO) { store.ensureBundled(ModelCatalog.SILERO_VAD) }) return@withContext false
                client.live(store.file(speech), store.file(ModelCatalog.SILERO_VAD), language.code) { _, _ -> }
                    .also { it.write(samples, samples.size) }
            } else null
            transcribeSaved(app, client, speech, language, samples, live, history, entry.id, true, retry = true).isNotBlank()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        } finally {
            client.release()
            active.value = null
        }
    }
}

/** UI is optional after the microphone opens. Detaching permanently revokes insertion into the editor. */
internal class SavedRecording(
    val language: AssistLanguage,
    private val speech: ModelSpec,
    private val multiLine: Boolean,
    private val factory: RecorderFactory,
    var panel: Panel?,
) {
    interface Panel {
        fun canStart(): Boolean
        fun listening()
        fun level(value: Float)
        fun live(committed: String, partial: String)
        fun working()
        fun finished(text: String?, error: Int?)
    }

    val token = UUID.randomUUID().toString()
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val metadata = Dispatchers.IO.limitedParallelism(1)
    private var service: DictationService? = null
    private val privacyListener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        if (key == Settings.PREF_ALWAYS_INCOGNITO_MODE && prefs.getBoolean(key, false)) stop()
    }
    private var writer: DictationHistory.Writer? = null
    private var recorder: VoiceRecorder? = null
    private var live: LiveCall? = null
    private var client: MlClient? = null
    private var done = false
    private var starting = true
    @Volatile private var savingFailed = false
    val isListening get() = recorder != null
    var resultId: String? = null
        private set

    fun detach() {
        panel = null
        if (starting) finish(null, null)
    }

    fun start(host: DictationService) {
        service = host
        host.prefs().registerOnSharedPreferenceChangeListener(privacyListener)
        val history = DictationHistory(host)
        val store = AssistSettings.modelStore(host)
        scope.launch {
            try {
                val w = withContext(Dispatchers.IO) {
                    if (speech.engine == SpeechEngine.PARAKEET && !store.ensureBundled(ModelCatalog.SILERO_VAD)) throw IOException()
                    history.begin(language.code)
                }
                writer = w
                if (done || panel?.canStart() != true || !host.notificationAllowed() || !DictationPreferences.enabled(host) ||
                    host.prefs().getBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false)) {
                    abandonEmpty(history, w)
                    return@launch
                }
                SavedDictation.opened(this@SavedRecording, w.id)
                val ml = MlClient(host).also { client = it }
                if (speech.engine == SpeechEngine.PARAKEET) {
                    live = ml.live(store.file(speech), store.file(ModelCatalog.SILERO_VAD), language.code) { committed, partial ->
                        if (!isListening) return@live
                        panel?.live(committed, partial)
                        val words = "$committed $partial".trim()
                        if (words.isNotBlank()) scope.launch(metadata) {
                            try {
                                history.update(w.id, words, "", false)
                            } catch (_: IOException) {
                                // The final transcript gets another atomic write after Stop.
                            }
                        }
                    }
                }
                val rec = factory(
                    { value -> main.post { if (isListening) panel?.level(value) } },
                    { main.post { stop() } },
                    { samples, count ->
                        if (!savingFailed) {
                            try {
                                w.append(samples, count)
                            } catch (_: IOException) {
                                savingFailed = true
                                main.post { stop() }
                            }
                        }
                        live?.write(samples, count)
                    },
                )
                if (panel?.canStart() != true || !rec.start()) {
                    abandonEmpty(history, w)
                    return@launch
                }
                recorder = rec
                starting = false
                panel?.listening()
                scope.launch {
                    // Also bound a stalled AudioRecord.read, or notification access revoked mid-recording. With another
                    // keyboard in use nobody would tell us about a private field.
                    val deadline = android.os.SystemClock.elapsedRealtime() + MlProtocol.MAX_SAMPLES * 1000L / MlProtocol.SAMPLE_RATE
                    while (isListening) {
                        delay(500)
                        if (android.os.SystemClock.elapsedRealtime() >= deadline || !host.notificationAllowed() ||
                            !DictationPreferences.enabled(host) || !AudioRecorderAvailability.hasPermission(host) ||
                            otherKeyboardChosen(host)) stop()
                    }
                }
                live?.let { call ->
                    scope.launch {
                        try {
                            call.await()
                        } catch (e: MlException) {
                            if (e.modelFailedWhileLoading) store.markBroken(speech) // else the next dictation fails the same way
                            if (isListening) stop()
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                writer?.let { abandonEmpty(history, it) } ?: failStart()
            }
        }
    }

    private fun otherKeyboardChosen(context: Context): Boolean {
        val chosen = Secure.getString(context.contentResolver, Secure.DEFAULT_INPUT_METHOD) ?: return false
        return chosen.substringBefore('/') != context.packageName
    }

    private suspend fun abandonEmpty(history: DictationHistory, w: DictationHistory.Writer) {
        writer = null
        withContext(Dispatchers.IO) {
            w.close()
            history.delete(w.id)
        }
        failStart()
    }

    fun failStart() = finish(null, R.string.saved_voice_unavailable)

    fun stop() {
        if (starting) return failStart()
        val rec = recorder ?: return
        recorder = null
        val host = checkNotNull(service)
        val w = checkNotNull(writer)
        val ml = checkNotNull(client)
        val pcm = rec.stop()
        resultId = w.id
        panel?.working()
        try { host.publish(this, listening = false) } catch (_: RuntimeException) { /* already stopped */ }
        val history = DictationHistory(host)
        scope.launch {
            try {
                withContext(metadata) { w.close() }
                writer = null
                if (AudioRecorder.isSilent(pcm)) return@launch finish(null, R.string.assist_no_speech)
                val text = transcribeSaved(host, ml, speech, language, pcm, live, history, w.id, multiLine)
                if (text.isBlank()) return@launch finish(null, R.string.assist_no_speech)
                finish(text, if (savingFailed) R.string.saved_voice_incomplete else null)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                finish(null, R.string.saved_voice_incomplete)
            }
        }
    }

    fun discard() {
        val host = service
        val id = if (SavedDictation.current === this) SavedDictation.activeId.value else null
        panel = null
        finish(null, null)
        if (host != null && id != null) delete(host, id)
    }

    fun interrupt() = finish(null, R.string.saved_voice_incomplete)

    private fun finish(text: String?, error: Int?) {
        if (done) return
        done = true
        val host = service
        val ui = panel
        panel = null
        val w = writer
        writer = null
        val rec = recorder
        recorder = null
        val call = live
        val ml = client
        try {
            rec?.cancel()
            call?.cancel()
            ml?.release()
        } finally {
            host?.prefs()?.unregisterOnSharedPreferenceChangeListener(privacyListener)
            // A cancelled start must still close a file being created off-thread. It observes done on return.
            if (!starting || w != null) scope.cancel()
            if (w != null) CoroutineScope(metadata).launch { w.close() }
            SavedDictation.end(this)
            host?.finish(this)
        }
        if (ui != null) ui.finished(text, error)
        else if (host != null && error != null) Toast.makeText(host, error, Toast.LENGTH_LONG).show()
    }

    companion object {
        fun delete(context: Context, id: String) {
            val app = context.applicationContext
            CoroutineScope(Dispatchers.IO).launch {
                if (!DictationHistory(app).delete(id)) withContext(Dispatchers.Main) {
                    Toast.makeText(app, R.string.saved_voice_delete_failed, Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}

private suspend fun transcribeSaved(
    context: Context, client: MlClient, speech: ModelSpec, language: AssistLanguage, samples: ShortArray,
    live: LiveCall?, history: DictationHistory, id: String, multiLine: Boolean, retry: Boolean = false,
): String {
    val store = AssistSettings.modelStore(context)
    val result = try {
        if (live != null) { live.finish(); live.await() }
        else client.transcribe(store.file(speech), language.whisperCode, samples)
    } catch (e: MlException) {
        if (e.modelFailedWhileLoading) store.markBroken(speech)
        throw e
    }
    val maxChars = OutputSanitizer.maxCharsForClip(samples.size)
    val raw = OutputSanitizer.clean(result.text, multiLine, maxChars)
    if (raw.isBlank()) return ""
    // During retry keep the previous text intact until the whole replacement is ready.
    if (!retry) withContext(Dispatchers.IO) { history.update(id, raw, "", false) }
    val text = cleanTranscript(context, client, language, raw, multiLine, maxChars)
    withContext(Dispatchers.IO) { history.update(id, raw, text, true) }
    return text
}

internal suspend fun cleanTranscript(
    context: Context, client: MlClient, language: AssistLanguage, raw: String, multiLine: Boolean, maxChars: Int,
    onCleaning: () -> Unit = {},
): String {
    if (raw.isBlank() || !language.cleanUpWithS1Mini || !AssistSettings.s1MiniEnabled(context.prefs())) return raw
    val store = AssistSettings.modelStore(context)
    val model = store.best(ModelKind.CLEAN_UP, ModelChoice.selectedId(context, ModelKind.CLEAN_UP), language.code, ModelChoice::runsHere)
        ?: return raw
    onCleaning()
    val styling = AssistSettings.styling(context.prefs())
    return try {
        val cleaned = if (model.ownTemplate) {
            client.chat(store.file(model), model.contextTokens, S1MiniPrompt.turns(raw, styling), 600, MlProtocol.PURPOSE_CLEAN_UP)
        } else {
            client.generate(store.file(model), model.contextTokens, S1MiniPrompt.build(raw, styling), 600, MlProtocol.PURPOSE_CLEAN_UP)
        }
        OutputSanitizer.clean(S1MiniPrompt.parse(cleaned.text), multiLine, maxChars).ifBlank { raw }
    } catch (e: MlException) {
        if (e.cancelled) throw e
        if (e.modelFailedWhileLoading) store.markBroken(model)
        raw
    }
}
