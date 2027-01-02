// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.clackatoo.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import android.text.format.DateUtils
import android.view.WindowManager
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import helium314.keyboard.clackatoo.assist.DictationHistory
import helium314.keyboard.clackatoo.assist.MlProtocol
import helium314.keyboard.clackatoo.assist.SavedDictation
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.getActivity
import helium314.keyboard.settings.SearchScreen
import helium314.keyboard.settings.dialogs.ConfirmationDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * The dictations as they were read, by day, and which of them was in progress then. Kept together, so that one that has just
 * ended does not look interrupted until its final text is read.
 */
private class HistoryList(val days: Map<String, List<DictationHistory.Entry>>, val activeId: String?)

/** What went wrong with one dictation, shown on its card. */
private class Problem(val id: String, @StringRes val text: Int)

/**
 * The saved dictations by day, newest first: play one, copy its text, transcribe an unfinished one again, delete it. They
 * stay here after saving was switched off. The search button searches in their text.
 *
 * All of it is private: the window is kept out of screenshots and the recent apps view, copies are marked sensitive,
 * playing ends when the screen goes to the background, and no text goes into the saved instance state or a log.
 */
@Composable
fun DictationHistoryScreen(onClickBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val history = remember { DictationHistory(ctx) }
    val player = remember { DictationPlayer(ctx.applicationContext, scope) }
    var list by remember { mutableStateOf<HistoryList?>(null) } // null until it was read once
    var refresh by remember { mutableIntStateOf(0) }
    var retrying by remember { mutableStateOf<Job?>(null) } // transcribes the dictation in progress; cancelled when the screen is left
    var deleting by remember { mutableStateOf<String?>(null) } // the dictation the user is asked about
    var problem by remember { mutableStateOf<Problem?>(null) }

    SecureWindowEffect()
    // read again whenever the user comes back, a dictation begins or ends, or one was deleted
    LaunchedEffect(lifecycle, refresh) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            SavedDictation.activeId.collect { active ->
                if (SavedDictation.current != null) player.stop() // the microphone would hear it
                list = withContext(Dispatchers.IO) { HistoryList(history.entries().groupBy { dayLabel(ctx, it.startedAt) }, active) }
            }
        }
    }
    LifecycleStartEffect(player) { onStopOrDispose { player.stop() } }
    // playing ends in the background, so the screen must not go off in the middle of a recording
    if (player.playing != null) Spacer(Modifier.keepScreenOn())

    fun playOrStop(id: String) {
        problem = null
        if (player.playing == id) player.stop()
        else player.play(id, { history.audio(id) }) { problem = Problem(id, R.string.dictation_play_failed) }
    }
    fun retry(entry: DictationHistory.Entry) {
        problem = null
        retrying = scope.launch {
            try {
                if (!SavedDictation.retry(ctx, entry)) problem = Problem(entry.id, R.string.dictation_retry_failed)
            } finally {
                retrying = null
            }
        }
    }
    fun delete(id: String) {
        if (player.playing == id) player.stop()
        scope.launch {
            // confirmed: it goes through even if the user leaves the screen right away
            val deleted = withContext(NonCancellable + Dispatchers.IO) { history.delete(id) }
            problem = if (deleted) null else Problem(id, R.string.dictation_delete_failed)
            refresh++
        }
    }
    @Composable fun card(entry: DictationHistory.Entry, withDate: Boolean) {
        val activeId = list?.activeId
        val active = entry.id == activeId
        DictationCard(
            entry, withDate, active,
            playing = player.playing == entry.id,
            problem = problem?.takeIf { it.id == entry.id }?.text,
            canPlay = activeId == null || retrying != null,
            onPlay = { playOrStop(entry.id) },
            canRetry = activeId == null && retrying == null,
            onRetry = { retry(entry) },
            onCancelRetry = retrying?.takeIf { active }?.let { job -> { job.cancel() } },
            onDelete = { deleting = entry.id },
        )
    }

    SearchScreen(
        onClickBack = onClickBack,
        title = { Text(stringResource(R.string.dictation_history)) },
        filteredItems = { term ->
            val words = term.trim()
            list?.days.orEmpty().values.flatten().filter { it.text.contains(words, true) || it.raw.contains(words, true) }
        },
        itemContent = { card(it, withDate = true) },
    ) {
        Scaffold(contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)) { innerPadding ->
            val days = list?.days
            when {
                days == null -> LinearProgressIndicator(Modifier.padding(innerPadding).padding(16.dp).fillMaxWidth())
                days.isEmpty() -> SettingsHint(stringResource(R.string.dictation_history_empty), Modifier.padding(innerPadding))
                else -> LazyColumn(contentPadding = innerPadding) {
                    item { SettingsHint(stringResource(R.string.dictation_history_note)) }
                    days.forEach { (day, entries) ->
                        item(key = day) { SettingsSectionHeader(day, Modifier.semantics { heading() }) }
                        items(entries, key = { it.id }) { card(it, withDate = false) }
                    }
                }
            }
        }
    }
    deleting?.let { id ->
        ConfirmationDialog(
            onDismissRequest = { deleting = null },
            onConfirmed = { delete(id) },
            title = { Text(stringResource(R.string.dictation_delete_title)) },
            content = { Text(stringResource(R.string.dictation_delete_text)) },
            confirmButtonText = stringResource(R.string.delete),
        )
    }
}

/**
 * One dictation: when it was, its language and length, its text and, where the clean-up changed it, the text before that.
 * The one in progress ([active]) can only be looked at.
 */
@Composable
private fun DictationCard(
    entry: DictationHistory.Entry,
    withDate: Boolean,
    active: Boolean,
    playing: Boolean,
    @StringRes problem: Int?,
    /** False while a new one is being recorded: the microphone would hear this one. */
    canPlay: Boolean,
    /** Plays it, or stops it when it is [playing]. */
    onPlay: () -> Unit,
    /** False while any dictation is in progress. */
    canRetry: Boolean,
    onRetry: () -> Unit,
    /** Not null while this one is being transcribed again. */
    onCancelRetry: (() -> Unit)?,
    onDelete: () -> Unit,
) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    var expanded by rememberSaveable(entry.id) { mutableStateOf(false) }
    var cut by remember(entry) { mutableStateOf(false) } // there is more text than the folded card shows
    val text = entry.text.ifEmpty { entry.raw }
    val facts = remember(entry, withDate, active) {
        val date = if (withDate) DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH else 0
        listOfNotNull(
            DateUtils.formatDateTime(ctx, entry.startedAt, DateUtils.FORMAT_SHOW_TIME or date),
            Locale.forLanguageTag(entry.language).displayLanguage.ifEmpty { null },
            // still growing while it is recorded
            if (active) null else DateUtils.formatElapsedTime(entry.samples / MlProtocol.SAMPLE_RATE.toLong()),
        ).joinToString(" \u00b7 ")
    }
    @Composable fun Words(words: String, style: TextStyle, color: Color) = Text(
        words, style = style, color = color,
        maxLines = if (expanded) Int.MAX_VALUE else FOLDED_LINES, overflow = TextOverflow.Ellipsis,
        onTextLayout = { if (it.hasVisualOverflow) cut = true },
        modifier = Modifier.padding(horizontal = 16.dp),
    )
    SettingsPanel(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        Column(Modifier.padding(vertical = 4.dp)) {
            CopyLine(facts, text, R.string.dictation_copy)
            when {
                active -> {
                    Note(if (onCancelRetry != null) R.string.assist_transcribing else R.string.dictation_in_progress, scheme.onSurfaceVariant)
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
                }
                !entry.complete -> Note(if (text.isEmpty()) R.string.dictation_no_text else R.string.dictation_interrupted, scheme.error)
            }
            if (text.isNotEmpty()) Words(text, MaterialTheme.typography.bodyLarge, scheme.onSurface)
            if (entry.text.isNotEmpty() && entry.raw != entry.text) {
                CopyLine(stringResource(R.string.dictation_before_clean_up), entry.raw, R.string.dictation_copy_before_clean_up)
                Words(entry.raw, MaterialTheme.typography.bodyMedium, scheme.onSurfaceVariant)
            }
            if (problem != null) Note(problem, scheme.error, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            FlowRow(Modifier.padding(horizontal = 4.dp)) { // with the buttons' own padding their labels line up with the text
                val hasAudio = entry.samples > 0
                TextButton(onPlay, enabled = hasAudio && canPlay && !active) {
                    Text(stringResource(if (playing) R.string.assist_stop else R.string.dictation_play))
                }
                if (onCancelRetry != null) TextButton(onCancelRetry) { Text(stringResource(R.string.assist_cancel)) }
                else if (!entry.complete) TextButton(onRetry, enabled = hasAudio && canRetry) { Text(stringResource(R.string.dictation_retry)) }
                if (cut || expanded) TextButton({ expanded = !expanded }) {
                    Text(stringResource(if (expanded) R.string.content_show_less else R.string.content_show_more))
                }
                TextButton(onDelete, enabled = !active) { Text(stringResource(R.string.delete)) }
            }
        }
    }
}

private const val FOLDED_LINES = 6

/** A line of small type above a [text], with the button that copies the text (none while there is no text). */
@Composable
private fun CopyLine(line: String, text: String, @StringRes copyLabel: Int) {
    val ctx = LocalContext.current
    Row(Modifier.heightIn(min = 48.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(line, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        if (text.isNotEmpty())
            IconButton({ copySensitive(ctx, text) }) { Icon(painterResource(R.drawable.sym_keyboard_copy), stringResource(copyLabel)) }
    }
}

/** What state a dictation is in, or what went wrong with it. */
@Composable
private fun Note(@StringRes text: Int, color: Color, modifier: Modifier = Modifier) =
    Text(stringResource(text), modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = color, style = MaterialTheme.typography.bodyMedium)

/** "Today", "Yesterday" or the date of [time]; every day has a label of its own. */
private fun dayLabel(context: Context, time: Long): String =
    if (DateUtils.isToday(time) || DateUtils.isToday(time + DateUtils.DAY_IN_MILLIS))
        DateUtils.getRelativeTimeSpanString(time, System.currentTimeMillis(), DateUtils.DAY_IN_MILLIS).toString()
    else DateUtils.formatDateTime(context, time, DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_SHOW_DATE)

/** Marked sensitive, a copy is not shown in Android's copy confirmation and stays out of Clackatoo's clipboard history. */
private fun copySensitive(context: Context, text: String) {
    val clip = ClipData.newPlainText("", text)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N)
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) // later versions confirm every copy themselves
        Toast.makeText(context, R.string.dictation_copied, Toast.LENGTH_SHORT).show()
}

private var secureScreens = 0 // composed now; only used on the main thread

/**
 * Keeps the window, and the dialogs over it, out of screenshots, screen recordings and the recent apps view while the
 * caller is composed. Counted, because one that is left and opened again at once is composed twice while the screens change:
 * the old one, going last, must not expose the new one.
 */
@Composable
internal fun SecureWindowEffect() {
    val window = LocalContext.current.getActivity()?.window ?: return
    DisposableEffect(window) {
        secureScreens++
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { if (--secureScreens == 0) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
}
