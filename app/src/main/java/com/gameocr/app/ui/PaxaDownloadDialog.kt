package com.gameocr.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.gameocr.app.R

@Composable
internal fun PaxaDownloadDialog(onDismiss: () -> Unit, onDownload: (String) -> Unit) {
    var token by remember { mutableStateOf("") }
    val context = LocalContext.current
    CatalystAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.asr_paxa_download)) },
        text = {
            Column {
                Text(stringResource(R.string.asr_paxa_download_help))
                TextButton(onClick = {
                    context.startActivity(Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://huggingface.co/paxalabs/paxa-poopeyasr-50m")))
                }) { Text(stringResource(R.string.asr_paxa_model_page)) }
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    visualTransformation = PasswordVisualTransformation(),
                    label = { Text(stringResource(R.string.asr_paxa_read_token)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = token.isNotBlank(), onClick = { onDownload(token.trim()) }) {
                Text(stringResource(R.string.settings_paddle_btn_auto_download))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}
