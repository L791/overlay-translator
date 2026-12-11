package com.gameocr.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.gameocr.app.R
import com.gameocr.app.data.Settings
import com.gameocr.app.data.TranslatorEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun TranslationTrialControl(settings: () -> Settings, viewModel: SettingsViewModel) {
    var showDialog by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { showDialog = true }) {
        Text(stringResource(R.string.translation_trial_title))
    }
    if (showDialog) {
        TranslationTrialDialog(settings(), viewModel) { showDialog = false }
    }
}

@Composable
private fun TranslationTrialDialog(settings: Settings, viewModel: SettingsViewModel, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val imageOnly = settings.translatorEngine == TranslatorEngine.YOUDAO_PICTRANS
    var source by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<TranslationTrialResult?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    fun start(image: Uri? = null) {
        running = true
        report = null
        error = null
        scope.launch {
            try {
                report = viewModel.runTranslationTrial(settings, source, image)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.message ?: failure.javaClass.simpleName
            } finally {
                running = false
            }
        }
    }

    val selectImage = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) start(uri)
    }
    CatalystAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.translation_trial_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (imageOnly) {
                    Text(stringResource(R.string.translation_trial_image_help))
                } else {
                    OutlinedTextField(
                        source,
                        { source = it.take(4000) },
                        label = { Text(stringResource(R.string.translation_trial_source)) },
                        enabled = !running,
                        minLines = 2,
                        maxLines = 7,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (running) Text(stringResource(R.string.asr_trial_translating))
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                report?.let { result ->
                    if (result.firstMs != null) {
                        Text(stringResource(R.string.translation_trial_first, result.firstMs))
                    }
                    Text(stringResource(R.string.translation_trial_total, result.totalMs))
                    if (result.text.isBlank()) Text(stringResource(R.string.translation_trial_empty))
                    else SelectionContainer { Text(result.text) }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !running && (imageOnly || source.isNotBlank()),
                onClick = { if (imageOnly) selectImage.launch(arrayOf("image/*")) else start() },
            ) { Text(stringResource(if (imageOnly) R.string.translation_trial_choose_image else R.string.translation_trial_start)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}
