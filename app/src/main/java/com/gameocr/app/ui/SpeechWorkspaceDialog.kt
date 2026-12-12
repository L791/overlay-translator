package com.gameocr.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.gameocr.app.R
import com.gameocr.app.asr.RecordedSpeechSession
import com.gameocr.app.asr.RefinementFailure
import com.gameocr.app.asr.SpeechExportFormat
import com.gameocr.app.asr.SpeechHistoryRecord
import com.gameocr.app.asr.SpeechTextMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

@Composable
internal fun SpeechWorkspaceEntry(model: SettingsViewModel, useGlossary: Boolean) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }) { Text(stringResource(R.string.speech_workspace)) }
    if (open) SpeechWorkspaceDialog(model, useGlossary) { open = false }
}

@Composable
private fun SpeechWorkspaceDialog(model: SettingsViewModel, useGlossary: Boolean, dismiss: () -> Unit) {
    var history by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = dismiss) {
        Surface(shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth().fillMaxHeight(0.9f)) {
            Column(Modifier.padding(14.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    FilterChip(selected = !history, onClick = { history = false },
                        label = { Text(stringResource(R.string.speech_workspace_settings)) })
                    FilterChip(selected = history, onClick = { history = true },
                        label = { Text(stringResource(R.string.speech_workspace_history)) })
                    TextButton(onClick = dismiss) { Text(stringResource(android.R.string.cancel)) }
                }
                HorizontalDivider()
                if (history) SpeechHistoryPane(model, useGlossary) else SpeechRefinementPane(model)
            }
        }
    }
}

@Composable
private fun SpeechRefinementPane(model: SettingsViewModel) {
    val preferences = model.speechRefinementPreferences
    var draft by remember { mutableStateOf(preferences.settings()) }
    var key by remember { mutableStateOf("") }
    var ready by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(preferences) {
        try {
            key = preferences.key()
            ready = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            status = R.string.speech_workspace_key_unreadable
            ready = true
        }
    }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.speech_workspace_privacy), style = MaterialTheme.typography.bodySmall)
        SpeechToggle(R.string.speech_workspace_enable, draft.enabled) { draft = draft.copy(enabled = it) }
        SpeechToggle(R.string.speech_workspace_automatic, draft.automatic) { draft = draft.copy(automatic = it) }
        SpeechToggle(R.string.speech_workspace_correction, draft.correctSource) { draft = draft.copy(correctSource = it) }
        OutlinedTextField(draft.endpoint, { draft = draft.copy(endpoint = it) },
            label = { Text(stringResource(R.string.settings_base_url)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(draft.model, { draft = draft.copy(model = it) },
            label = { Text(stringResource(R.string.settings_model)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        SecretTextField(value = key, onValueChange = { key = it }, label = stringResource(R.string.settings_api_key),
            modifier = Modifier.fillMaxWidth())
        SpeechOption(R.string.speech_workspace_window, draft.window) { draft = draft.copy(window = it) }
        SpeechOption(R.string.speech_workspace_batch, draft.batch) { draft = draft.copy(batch = it) }
        SpeechOption(R.string.speech_workspace_pause, draft.pauseMs) { draft = draft.copy(pauseMs = it) }
        SpeechOption(R.string.speech_workspace_max_wait, draft.maxWaitMs) { draft = draft.copy(maxWaitMs = it) }
        SpeechOption(R.string.speech_workspace_frequency, draft.intervalMs) { draft = draft.copy(intervalMs = it) }
        SpeechOption(R.string.speech_workspace_stability, draft.stableSeconds) { draft = draft.copy(stableSeconds = it) }
        SpeechOption(R.string.speech_workspace_timeout, draft.timeoutSeconds) { draft = draft.copy(timeoutSeconds = it) }
        SpeechOption(R.string.speech_workspace_tokens, draft.maxTokens) { draft = draft.copy(maxTokens = it) }
        SpeechOption(R.string.speech_workspace_concurrency, draft.maxConcurrent) { draft = draft.copy(maxConcurrent = it) }
        SettingsOptionDropdown(label = stringResource(R.string.speech_workspace_mode),
            value = draft.displayMode, options = listOf(null) + SpeechTextMode.entries,
            optionLabel = { stringResource(speechModeLabel(it)) }, onValueChange = { draft = draft.copy(displayMode = it) })
        SpeechOption(R.string.speech_workspace_hold, draft.holdSeconds) { draft = draft.copy(holdSeconds = it) }
        SpeechToggle(R.string.speech_workspace_marker, draft.showRefined) { draft = draft.copy(showRefined = it) }
        status?.let { Text(stringResource(it)) }
        Button(enabled = ready && !saving, onClick = {
            scope.launch {
                saving = true
                try {
                    preferences.save(draft, key)
                    draft = preferences.settings()
                    status = R.string.speech_workspace_saved
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    status = R.string.speech_workspace_failed
                } finally {
                    saving = false
                }
            }
        }) { Text(stringResource(R.string.speech_workspace_save)) }
    }
}

@Composable
private fun SpeechToggle(label: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun SpeechOption(label: Int, value: Int, onValueChange: (Int) -> Unit) {
    var text by remember { mutableStateOf(value.toString()) }
    LaunchedEffect(value) { if (text.toIntOrNull() != value) text = value.toString() }
    OutlinedTextField(text, {
        text = it.filter(Char::isDigit).take(6)
        text.toIntOrNull()?.let(onValueChange)
    }, label = { Text(stringResource(label)) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
}

private fun speechModeLabel(mode: SpeechTextMode?): Int = when (mode) {
    SpeechTextMode.SOURCE -> R.string.speech_workspace_original
    SpeechTextMode.TRANSLATION -> R.string.speech_workspace_translation
    SpeechTextMode.BILINGUAL -> R.string.speech_workspace_bilingual
    null -> R.string.speech_workspace_inherit
}

private data class SpeechOutput(val session: String?, val format: SpeechExportFormat, val mode: SpeechTextMode)

@Composable
private fun SpeechHistoryPane(model: SettingsViewModel, useGlossary: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = model.speechHistory
    var sessions by remember { mutableStateOf<List<RecordedSpeechSession>>(emptyList()) }
    var session by remember { mutableStateOf<String?>(null) }
    var starts by remember { mutableStateOf(listOf(0L)) }
    var records by remember { mutableStateOf<List<SpeechHistoryRecord>>(emptyList()) }
    var reload by remember { mutableStateOf(0) }
    var status by remember { mutableStateOf("") }
    var operation by remember { mutableStateOf<Job?>(null) }
    var format by remember { mutableStateOf(SpeechExportFormat.SRT) }
    var mode by remember { mutableStateOf(SpeechTextMode.BILINGUAL) }
    var pendingOutput by remember { mutableStateOf<SpeechOutput?>(null) }
    val busy = operation != null
    val pageSize = 30

    fun run(block: suspend () -> Unit) {
        if (operation != null) return
        status = ""
        operation = scope.launch {
            try {
                block()
                status = context.getString(R.string.speech_workspace_done)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                val suffix = (e as? RefinementFailure)?.kind?.let { " ($it)" }.orEmpty()
                status = context.getString(R.string.speech_workspace_failed) + suffix
            } finally {
                operation = null
                reload++
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val target = pendingOutput ?: return@rememberLauncherForActivityResult
        pendingOutput = null
        val uri = result.data?.data ?: return@rememberLauncherForActivityResult
        run {
            withContext(Dispatchers.IO) {
                val stream = checkNotNull(context.contentResolver.openOutputStream(uri))
                stream.bufferedWriter().use { writer ->
                    if (target.session == null) {
                        model.speechLogs.entries.value.asSequence()
                            .filter { it.message.startsWith("[asr-metrics] ") && it.category == com.gameocr.app.data.LogRepository.Category.SPEECH }
                            .forEach { writer.appendLine("${it.timestamp} ${it.message}") }
                    } else store.export(target.session, writer, target.format, target.mode)
                }
            }
        }
    }

    fun export(selected: String?) {
        val finalFormat = if (selected == null) SpeechExportFormat.TXT else format
        pendingOutput = SpeechOutput(selected, finalFormat, mode)
        val filename = if (selected == null) "speech-metrics.txt" else "speech.${finalFormat.extension}"
        picker.launch(android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(android.content.Intent.CATEGORY_OPENABLE)
            type = finalFormat.mime
            putExtra(android.content.Intent.EXTRA_TITLE, filename)
        })
    }

    LaunchedEffect(reload) {
        try {
            sessions = store.sessions()
            if (session !in sessions.map { it.id }) {
                session = sessions.firstOrNull()?.id
                starts = listOf(0L)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            status = context.getString(R.string.speech_workspace_failed)
        }
    }
    LaunchedEffect(session, starts, reload) {
        records = try {
            session?.let { store.page(it, starts.last(), pageSize + 1) }.orEmpty()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            status = context.getString(R.string.speech_workspace_failed)
            emptyList()
        }
    }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            val date = remember { DateFormat.getDateTimeInstance() }
            if (sessions.isEmpty()) Text(stringResource(R.string.speech_workspace_empty))
            else SettingsOptionDropdown(label = stringResource(R.string.speech_workspace_session),
                value = session.orEmpty(), options = sessions.map { it.id }, optionEnabled = { !busy },
                optionLabel = { id -> sessions.firstOrNull { it.id == id }?.let { "${date.format(Date(it.startedAt))} (${it.count})" }.orEmpty() },
                onValueChange = { session = it; starts = listOf(0L); records = emptyList() })
            TextButton(onClick = { reload++ }, enabled = !busy) { Text(stringResource(R.string.speech_workspace_refresh)) }
            TextButton(onClick = { export(null) }, enabled = !busy) { Text(stringResource(R.string.speech_workspace_export_metrics)) }
            if (status.isNotEmpty()) Text(status)
            if (busy) TextButton(onClick = { operation?.cancel() }) { Text(stringResource(android.R.string.cancel)) }
        }
        val selected = session
        if (selected != null) {
            item {
                val recent = records.take(pageSize)
                val canRefine = model.speechRefinementPreferences.settings().enabled && !busy
                TextButton(enabled = canRefine && recent.isNotEmpty(), onClick = {
                    run { model.speechHistoryRefinement.refine(selected, recent, useGlossary) { status = "$it" } }
                }) { Text(stringResource(R.string.speech_workspace_refine_page)) }
                TextButton(enabled = canRefine, onClick = {
                    run { model.speechHistoryRefinement.refine(selected, null, useGlossary) { status = "$it" } }
                }) { Text(stringResource(R.string.speech_workspace_refine_all)) }
                TextButton(enabled = !busy, onClick = { run { model.speechHistoryRefinement.restore(selected) } }) {
                    Text(stringResource(R.string.speech_workspace_restore))
                }
                SettingsOptionDropdown(label = stringResource(R.string.speech_workspace_export_format),
                    value = format, options = SpeechExportFormat.entries, optionLabel = { it.name }, onValueChange = { format = it })
                SettingsOptionDropdown(label = stringResource(R.string.speech_workspace_mode), value = mode,
                    options = SpeechTextMode.entries, optionLabel = { stringResource(speechModeLabel(it)) }, onValueChange = { mode = it })
                OutlinedButton(enabled = !busy, onClick = { export(selected) }) { Text(stringResource(R.string.speech_workspace_export)) }
                HorizontalDivider()
            }
            items(records.take(pageSize), key = { it.id }) { row -> SpeechHistoryRow(row) }
            item {
                Row {
                    TextButton(enabled = !busy && starts.size > 1, onClick = { starts = starts.dropLast(1) }) {
                        Text(stringResource(R.string.speech_workspace_previous))
                    }
                    TextButton(enabled = !busy && records.size > pageSize,
                        onClick = { starts = starts + records[pageSize - 1].sequence }) {
                        Text(stringResource(R.string.speech_workspace_next))
                    }
                }
            }
        }
    }
}

@Composable
private fun SpeechHistoryRow(row: SpeechHistoryRecord) {
    Text("#${row.sequence}  ${row.startMs}–${row.endMs} ms", style = MaterialTheme.typography.labelSmall)
    Text(row.raw)
    if (row.fast.isNotBlank()) Text(stringResource(R.string.speech_workspace_fast_row, row.fast))
    row.refined?.let { Text(stringResource(R.string.speech_workspace_refined_row, it)) }
    row.suggestedSource?.let { Text(stringResource(R.string.speech_workspace_suggestion_row, it)) }
    row.correctionReason?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    if (row.uncertain) Text(stringResource(R.string.speech_workspace_uncertain), style = MaterialTheme.typography.bodySmall)
    HorizontalDivider()
}
