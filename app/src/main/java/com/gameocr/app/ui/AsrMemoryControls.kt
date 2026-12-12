package com.gameocr.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.gameocr.app.R
import com.gameocr.app.asr.AsrMemoryGuard
import com.gameocr.app.asr.AsrMemoryPolicy
import com.gameocr.app.asr.AsrMemoryProtection
import com.gameocr.app.asr.AsrModelId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun AsrMemoryControls(model: AsrModelId, guard: AsrMemoryGuard) {
    val protection by guard.protection.collectAsState()
    val armed by guard.manualAttempt.collectAsState()
    var refresh by remember { mutableIntStateOf(0) }
    var report by remember(model, protection) { mutableStateOf<AsrMemoryPolicy.Assessment?>(null) }
    var confirm by remember(model) { mutableStateOf(false) }

    LaunchedEffect(model, protection, refresh) {
        report = withContext(Dispatchers.IO) { guard.assess(model) }
    }
    LaunchedEffect(armed) {
        armed?.let {
            delay(guard.remainingMillis(it))
            guard.clearExpiredAttempt(it)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SettingsOptionDropdown(
            label = stringResource(R.string.asr_memory_protection),
            value = protection,
            options = AsrMemoryProtection.entries,
            optionLabel = {
                stringResource(when (it) {
                    AsrMemoryProtection.BALANCED -> R.string.asr_memory_balanced
                    AsrMemoryProtection.CONSERVATIVE -> R.string.asr_memory_conservative
                })
            },
            onValueChange = guard::select,
        )
        report?.let { snapshot ->
            Text(guard.details(snapshot), style = MaterialTheme.typography.bodySmall)
            Text(
                guard.reason(snapshot),
                color = if (snapshot.block == null) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { refresh++ }) { Text(stringResource(R.string.asr_memory_refresh)) }
            if (report?.canTryManually == true) {
                TextButton(onClick = { confirm = true }) { Text(stringResource(R.string.asr_memory_try_once)) }
            }
        }
        if (armed?.model == model) {
            Text(stringResource(R.string.asr_memory_attempt_armed), style = MaterialTheme.typography.bodySmall)
        }
    }
    if (confirm) {
        CatalystAlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.asr_memory_try_once)) },
            text = { Text(stringResource(R.string.asr_memory_risk_warning)) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    guard.requestManualAttempt(model)
                    refresh++
                }) { Text(stringResource(R.string.asr_memory_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirm = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}
