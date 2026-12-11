package com.gameocr.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.gameocr.app.R
import com.gameocr.app.asr.CustomWhisperModel
import com.gameocr.app.asr.CustomWhisperModels
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun CustomAsrModelDialog(
    models: CustomWhisperModels,
    currentId: String?,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<CustomWhisperModel>>(emptyList()) }
    var name by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<CustomWhisperModel?>(null) }
    LaunchedEffect(models) { entries = models.list() }

    fun update(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                action()
                entries = models.list()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.message ?: failure.javaClass.simpleName
            } finally {
                busy = false
            }
        }
    }
    fun importModel(uris: List<Uri>, directory: Uri?) {
        update {
            models.import(name, uris, directory)
            name = ""
        }
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        if (it.isNotEmpty()) importModel(it, null)
    }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
        if (it != null) importModel(emptyList(), it)
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.asr_custom_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.asr_custom_backend))
                Text(stringResource(R.string.asr_custom_instructions))
                OutlinedTextField(name, { name = it }, enabled = !busy, singleLine = true,
                    label = { Text(stringResource(R.string.asr_custom_name)) }, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(enabled = !busy, onClick = { files.launch(arrayOf("*/*")) }) {
                        Text(stringResource(R.string.asr_custom_files))
                    }
                    TextButton(enabled = !busy, onClick = { folder.launch(null) }) {
                        Text(stringResource(R.string.asr_custom_folder))
                    }
                }
                if (busy) Text(stringResource(R.string.asr_custom_working))
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                for (model in entries) {
                    HorizontalDivider()
                    Text(model.name, style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.asr_custom_details, model.bytes / (1024.0 * 1024), model.languages.size))
                    Text(model.languages.joinToString(", "), style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(enabled = !busy && currentId != model.id, onClick = { onSelect(model.id) }) {
                            Text(stringResource(if (currentId == model.id) R.string.asr_custom_selected else R.string.asr_custom_select))
                        }
                        TextButton(enabled = !busy, onClick = { pendingDelete = model }) {
                            Text(stringResource(R.string.asr_custom_delete))
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
    pendingDelete?.let { model ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.asr_custom_delete_confirm, model.name)) },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    update {
                        models.delete(model.id)
                        if (currentId == model.id) onSelect("")
                    }
                }) { Text(stringResource(R.string.asr_custom_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}
