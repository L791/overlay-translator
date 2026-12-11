package com.gameocr.app.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.gameocr.app.R
import com.gameocr.app.asr.AsrTrial
import com.gameocr.app.asr.AsrTrialAudio
import com.gameocr.app.data.Settings
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal fun AsrTrialDialog(settings: Settings, trial: AsrTrial, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val recording = remember { AtomicBoolean(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    var capturing by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<Int?>(null) }
    var result by remember { mutableStateOf<AsrTrial.Result?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) { onDispose { recording.set(false) } }

    fun runTrial(input: suspend () -> FloatArray) {
        if (job != null) return
        failure = null
        result = null
        job = scope.launch {
            try {
                val samples = input()
                result = trial.run(settings, samples) { stage ->
                    status = when (stage) {
                        AsrTrial.Stage.LOADING -> R.string.asr_trial_loading
                        AsrTrial.Stage.RECOGNIZING -> R.string.asr_trial_recognizing
                        AsrTrial.Stage.TRANSLATING -> R.string.asr_trial_translating
                    }
                }
                status = R.string.asr_trial_complete
            } catch (cancelled: CancellationException) {
                status = null
                throw cancelled
            } catch (error: Exception) {
                status = null
                failure = error.message ?: error.javaClass.simpleName
            } finally {
                recording.set(false)
                capturing = false
                job = null
            }
        }
    }

    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) {
            runTrial {
                recording.set(true)
                capturing = true
                status = R.string.asr_trial_recording
                AsrTrialAudio.record(recording::get).also { capturing = false }
            }
        } else failure = context.getString(R.string.asr_error_audio_denied)
    }
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runTrial {
            status = R.string.asr_trial_reading
            trial.read(uri)
        }
    }
    fun copy(label: String, text: String) {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.asr_trial_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.asr_trial_input_help))
                if (settings.asrEngine.isCloud) Text(stringResource(R.string.asr_trial_remote_help))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = capturing || job == null, onClick = {
                        if (capturing) recording.set(false) else microphone.launch(Manifest.permission.RECORD_AUDIO)
                    }) { Text(stringResource(if (capturing) R.string.asr_trial_end_mic else R.string.asr_trial_mic)) }
                    Button(enabled = job == null, onClick = { file.launch(arrayOf("audio/*", "video/*", "application/ogg")) }) {
                        Text(stringResource(R.string.asr_trial_file))
                    }
                }
                status?.let { Text(stringResource(it)) }
                failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                result?.let { report ->
                    Text(stringResource(R.string.asr_trial_timing, report.loadMs, report.recognitionMs, report.translationMs, report.totalMs))
                    val originalLabel = stringResource(R.string.asr_trial_original)
                    val translatedLabel = stringResource(R.string.asr_trial_translated)
                    Text(originalLabel, style = MaterialTheme.typography.labelLarge)
                    SelectionContainer { Text(report.original.ifBlank { stringResource(R.string.asr_trial_no_speech) }) }
                    if (report.original.isNotBlank()) {
                        TextButton(onClick = { copy(originalLabel, report.original) }) {
                            Text(stringResource(R.string.asr_trial_copy_original))
                        }
                    }
                    Text(translatedLabel, style = MaterialTheme.typography.labelLarge)
                    report.translationError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    report.translated?.let { translated ->
                        SelectionContainer { Text(translated) }
                        TextButton(onClick = { copy(translatedLabel, translated) }) {
                            Text(stringResource(R.string.asr_trial_copy_translation))
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}
