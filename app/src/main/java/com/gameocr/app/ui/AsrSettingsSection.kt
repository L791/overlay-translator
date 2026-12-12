package com.gameocr.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.work.WorkInfo
import com.gameocr.app.R
import com.gameocr.app.asr.AsrImportResult
import com.gameocr.app.asr.RecoveryStatus
import com.gameocr.app.asr.AsrModelId
import com.gameocr.app.asr.customWhisperId
import com.gameocr.app.data.AsrDisplayPolicy
import com.gameocr.app.data.AsrCloudModel
import com.gameocr.app.data.AsrCloudProvider
import com.gameocr.app.data.AsrEngineKind
import com.gameocr.app.data.AsrLanguage
import com.gameocr.app.data.AsrLanguagePolicy
import com.gameocr.app.data.AsrWhisperVariant
import com.gameocr.app.data.AsrSegmentDurations
import com.gameocr.app.data.AsrSegmentationPolicy
import com.gameocr.app.data.AsrSegmentationProfile
import com.gameocr.app.data.OpenAiAsrTransport
import com.gameocr.app.data.Settings
import com.gameocr.app.data.AsrHintPolicy
import com.gameocr.app.data.AsrHintMode
import com.gameocr.app.download.ModelDownloadProgressText
import com.gameocr.app.download.ModelDownloadSpec
import com.gameocr.app.download.ModelDownloadWorker
import java.util.UUID
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Model status shown on its own line under the selected engine. */
internal sealed interface AsrModelUiState {
    data object Checking : AsrModelUiState
    data object Queued : AsrModelUiState
    data object Importing : AsrModelUiState
    data object NotDownloaded : AsrModelUiState
    data class Downloading(val percent: Int?) : AsrModelUiState
    data object Verifying : AsrModelUiState
    data object Ready : AsrModelUiState
    data object Failed : AsrModelUiState
}

internal object AsrModelUiPolicy {
    /** Background work wins over the static file check, so progress survives leaving the screen. */
    fun state(ready: Boolean, failed: Boolean, downloaded: Long?, total: Long?,
        busy: Boolean = downloaded != null, verifying: Boolean = false,
        importing: Boolean = false, checking: Boolean = false): AsrModelUiState = when {
        importing -> AsrModelUiState.Importing
        busy && verifying -> AsrModelUiState.Verifying
        busy && downloaded != null -> AsrModelUiState.Downloading(
            total?.let { ModelDownloadProgressText.percent(downloaded, it) })
        busy -> AsrModelUiState.Queued
        checking -> AsrModelUiState.Checking
        ready -> AsrModelUiState.Ready
        failed -> AsrModelUiState.Failed
        else -> AsrModelUiState.NotDownloaded
    }
    fun isBusy(state: AsrModelUiState): Boolean = state == AsrModelUiState.Checking ||
        state == AsrModelUiState.Queued || state == AsrModelUiState.Importing ||
        state is AsrModelUiState.Downloading || state == AsrModelUiState.Verifying
    fun canDownload(state: AsrModelUiState): Boolean = state == AsrModelUiState.NotDownloaded || state == AsrModelUiState.Failed

    fun sizeMegabytes(model: AsrModelId): Long = (model.totalBytes + 512 * 1024) / (1024 * 1024)

    /** Same enabled states as the OCR download/import row. */
    fun canImport(state: AsrModelUiState): Boolean = canDownload(state)

}

/**
 * Speech recognition card: same structure as translation-engine settings (engine groups, then the
 * selected engine's configuration). Model choices save immediately; credentials use the parent
 * settings form's Save action. Speech mode on the ball is always
 * available; recording starts only from the ball.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AsrSettingsSection(
    settings: Settings?,
    viewModel: SettingsViewModel,
    snackbarHostState: SnackbarHostState,
    requestModelDownload: (label: String, onConfirmed: () -> Unit) -> Unit,
    onSaved: (Settings) -> Unit,
    onCredentialsEdited: ((Settings) -> Settings) -> Unit,
    advancedExpanded: Boolean,
    onAdvancedExpandedChange: (Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val engine = settings?.asrEngine ?: AsrEngineKind.SENSE_VOICE
    val variant = settings?.asrWhisperVariant ?: AsrWhisperVariant.TINY
    val cloudModel = settings?.asrCloudModel ?: AsrCloudModel.PARAFORMER
    val provider = settings?.asrCloudProvider ?: AsrCloudProvider.ALIYUN
    val connections = settings?.asrCloudConnections ?: com.gameocr.app.data.AsrCloudConnections()
    val language = AsrLanguagePolicy.effective(engine, settings?.asrLanguage ?: AsrLanguage.AUTO, cloudModel, provider, connections)
    val model = AsrModelId.forSettings(engine, variant)
    val customId = settings?.customWhisperId
    var manageCustom by remember { mutableStateOf(false) }
    var showTrial by remember { mutableStateOf(false) }
    var customName by remember(customId) { mutableStateOf<String?>(null) }
    LaunchedEffect(customId) {
        if (customId != null) customName = viewModel.customWhisperModels.list().firstOrNull { it.id == customId }?.name
    }

    fun save(transform: (Settings) -> Settings) {
        val current = settings ?: return
        val next = transform(current)
        if (next.asrEngine != current.asrEngine) viewModel.customWhisperModels.memoryGuard.clearManualAttempt()
        onSaved(next)
        scope.launch {
            try {
                viewModel.saveAsrSettings(transform)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                onSaved(current)
                snackbarHostState.showSnackbar(settingsWriteErrorMessage(context, error))
            }
        }
    }

    SectionCard(title = stringResource(R.string.settings_asr_title)) {
        Text(
            stringResource(R.string.settings_asr_group_on_device),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            listOf(
                AsrEngineKind.PAXA to "Paxa PoopeyASR INT8",
                AsrEngineKind.VISAI_STREAM to "VISAI Streaming",
                AsrEngineKind.VISAI_PERFORMANCE to "VISAI Performance",
                AsrEngineKind.SENSE_VOICE to "SenseVoice",
                AsrEngineKind.ZIPFORMER to "Zipformer",
                AsrEngineKind.WHISPER to "Whisper",
                AsrEngineKind.TYPHOON_THAI to "Typhoon Thai",
            ).forEach { (option, label) ->
                EngineChip(engine, option, label, enabled = settings != null) { picked ->
                    save { it.copy(asrEngine = picked) }
                }
            }
        }
        Text(
            stringResource(R.string.settings_asr_group_audio_api),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            EngineChip(provider, AsrCloudProvider.OPENAI_COMPATIBLE,
                stringResource(R.string.settings_asr_openai), enabled = settings != null,
                selected = engine.isCloud && provider == AsrCloudProvider.OPENAI_COMPATIBLE) { picked ->
                save { it.copy(asrEngine = AsrEngineKind.PARAFORMER_CLOUD, asrCloudProvider = picked) }
            }
        }
        Text(
            stringResource(R.string.settings_asr_group_cloud),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            listOf(
                AsrCloudProvider.ALIYUN to R.string.settings_asr_aliyun,
                AsrCloudProvider.TENCENT to R.string.settings_ocr_tencent,
                AsrCloudProvider.VOLCENGINE to R.string.settings_engine_volc,
            ).forEach { (option, label) ->
                EngineChip(provider, option, stringResource(label), enabled = settings != null,
                    selected = engine.isCloud && provider == option) { picked ->
                    save { it.copy(asrEngine = AsrEngineKind.PARAFORMER_CLOUD, asrCloudProvider = picked) }
                }
            }
        }

        if (engine == AsrEngineKind.WHISPER) {
            SettingsOptionDropdown(
                label = stringResource(R.string.settings_asr_whisper_variant),
                value = if (customId != null) "" else variant.name,
                options = listOf("") + AsrWhisperVariant.entries.map { it.name },
                optionLabel = { option ->
                    option.takeIf(String::isNotEmpty)?.let { AsrModelId.forSettings(AsrEngineKind.WHISPER, AsrWhisperVariant.valueOf(it))?.displayName }
                        ?: (customName ?: stringResource(R.string.asr_custom_title))
                },
                onValueChange = { picked ->
                    if (picked.isEmpty()) manageCustom = true
                    else save { it.copy(asrWhisperVariant = AsrWhisperVariant.valueOf(picked), asrCustomWhisperId = "") }
                },
            )
            OutlinedButton(onClick = { manageCustom = true }) { Text(stringResource(R.string.asr_custom_title)) }
        }
        if (model != null && customId == null) {
            OnDeviceModelSection(
                model = model,
                settings = settings,
                viewModel = viewModel,
                snackbarHostState = snackbarHostState,
                requestModelDownload = requestModelDownload,
            )
        } else if (engine.isCloud) {
            CloudEngineSection(settings = settings, viewModel = viewModel, save = ::save, onCredentialsEdited = onCredentialsEdited)
        }

        val languageOptions = AsrLanguagePolicy.options(engine, cloudModel, provider, connections)
        if (languageOptions.isEmpty()) {
            Text(stringResource(R.string.settings_asr_language), style = MaterialTheme.typography.labelLarge)
            Text(stringResource(R.string.settings_asr_language_zh_en), style = MaterialTheme.typography.bodyMedium)
        } else {
            SettingsOptionDropdown(
                label = stringResource(R.string.settings_asr_language),
                value = language,
                options = languageOptions,
                optionLabel = { asrLanguageLabel(it) },
                onValueChange = { picked -> save { it.copy(asrLanguage = picked) } },
            )
        }
        if (settings != null && (!engine.isCloud ||
                provider == AsrCloudProvider.OPENAI_COMPATIBLE && connections.openAiTransport == OpenAiAsrTransport.HTTP_TRANSCRIPTION)) {
            OutlinedButton(onClick = { showTrial = true }) { Text(stringResource(R.string.asr_trial_title)) }
        }
        SpeechWorkspaceEntry(viewModel, settings?.translationGlossaryEnabled == true)
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button) { onAdvancedExpandedChange(!advancedExpanded) }
            .padding(horizontal = 4.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.settings_niutrans_advanced), Modifier.weight(1f),
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Icon(Icons.Default.ExpandMore, contentDescription = null,
                modifier = Modifier.graphicsLayer { rotationZ = if (advancedExpanded) 180f else 0f },
                tint = MaterialTheme.colorScheme.primary)
        }
        if (advancedExpanded) {
            if (model == AsrModelId.VISAI_PERFORMANCE || model == AsrModelId.VISAI_STREAM) {
                AsrMemoryControls(model, viewModel.customWhisperModels.memoryGuard)
            }
            settings?.let { current ->
                RecognitionHintRows(current, ::save, onCredentialsEdited)
                AsrSegmentationPolicy.profile(current)?.let { profile ->
                    key(profile) { SegmentationRows(current, profile, ::save) }
                }
            }
            MaxRecordsRow(settings = settings, save = ::save)
        }
    }
    if (manageCustom) {
        CustomAsrModelDialog(viewModel.customWhisperModels, customId, onSelect = { id ->
            save { it.copy(asrCustomWhisperId = id, asrLanguage = if (id.isEmpty()) it.asrLanguage else AsrLanguage.TH) }
        }, onDismiss = { manageCustom = false })
    }
    if (showTrial && settings != null) AsrTrialDialog(settings, viewModel.asrTrial) { showTrial = false }
}

@Composable
private fun OnDeviceModelSection(
    model: AsrModelId,
    settings: Settings?,
    viewModel: SettingsViewModel,
    snackbarHostState: SnackbarHostState,
    requestModelDownload: (label: String, onConfirmed: () -> Unit) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val resources = LocalContext.current.resources
    var readiness by remember { mutableStateOf<Map<AsrModelId, Boolean>>(emptyMap()) }
    var failures by remember { mutableStateOf<Map<AsrModelId, String>>(emptyMap()) }
    var startingModels by remember { mutableStateOf<Set<AsrModelId>>(emptySet()) }
    var checkedWorkIds by remember { mutableStateOf<Map<AsrModelId, UUID?>>(emptyMap()) }
    var workIds by remember { mutableStateOf<Map<AsrModelId, UUID>>(emptyMap()) }
    var importTarget by remember { mutableStateOf<AsrModelId?>(null) }
    var importingModel by remember { mutableStateOf<AsrModelId?>(null) }
    val importing = importingModel == model
    var confirmDelete by remember { mutableStateOf(false) }
    var askPaxaToken by remember { mutableStateOf(false) }
    var paxaProgress by remember { mutableStateOf<com.gameocr.app.asr.AsrModelInstaller.Progress?>(null) }
    suspend fun refresh(target: AsrModelId) {
        val ready = withContext(Dispatchers.IO) { viewModel.asrModelReady(target) }
        readiness = readiness + (target to ready)
    }

    val workInfos by viewModel.modelDownloadWorkInfos.collectAsState(initial = emptyList())
    val selectedWork = AsrModelWorkUi.latest(workInfos, ModelDownloadSpec.asr(model), workIds[model])
    val active = selectedWork?.takeIf { !it.state.isFinished }
    val ownProgress = AsrModelWorkUi.ownProgress(active, ModelDownloadSpec.asr(model))
    val downloaded = paxaProgress?.downloaded ?: active?.progress?.takeIf { ownProgress && it.keyValueMap.containsKey(ModelDownloadWorker.KEY_DOWNLOADED) }
        ?.getLong(ModelDownloadWorker.KEY_DOWNLOADED, 0L)
    val total = paxaProgress?.total ?: active?.progress?.getLong(ModelDownloadWorker.KEY_TOTAL, -1L)?.takeIf { ownProgress && it > 0 }
    val modelState = AsrModelUiPolicy.state(
        ready = readiness[model] == true,
        failed = selectedWork?.state == WorkInfo.State.FAILED || model in failures,
        downloaded = downloaded, total = total,
        busy = active != null || model in startingModels,
        verifying = paxaProgress?.verifying == true || ownProgress && active?.state == WorkInfo.State.RUNNING && active.progress.getBoolean(ModelDownloadWorker.KEY_VERIFYING, false),
        importing = importing,
        checking = readiness[model] == null || (selectedWork?.state == WorkInfo.State.SUCCEEDED && checkedWorkIds[model] != selectedWork.id),
    )
    LaunchedEffect(model, selectedWork?.id, selectedWork?.state) {
        if (active == null && !importing) {
            try {
                viewModel.recoverAsrModel(model)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failures = failures + (model to resources.getString(R.string.recovery_failed))
            }
        }
        refresh(model)
        checkedWorkIds = checkedWorkIds + (model to selectedWork?.id)
    }
    val failureStatus = selectedWork?.takeIf { it.state == WorkInfo.State.FAILED }
        ?.outputData?.getString(ModelDownloadWorker.KEY_STATUS)?.takeIf { it.isNotBlank() }
        ?: failures[model]?.let { stringResource(R.string.model_download_failed_format, it) }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris: List<Uri> ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        val target = importTarget ?: return@rememberLauncherForActivityResult
        importTarget = null
        importingModel = target
        scope.launch {
            val message = try {
                when (val result = viewModel.importAsrModel(target, uris)) {
                    AsrImportResult.Imported -> resources.getString(R.string.settings_asr_import_done)
                    is AsrImportResult.MissingFile ->
                        resources.getString(R.string.settings_asr_import_missing, result.name)
                    is AsrImportResult.Mismatch, is AsrImportResult.Failed ->
                        resources.getString(R.string.settings_asr_import_mismatch, target.displayName)
                }
            } finally {
                try { refresh(target) } finally {
                    importingModel = null
                    failures = failures - target
                }
            }
            snackbarHostState.showSnackbar(message)
        }
    }

    var recovery by remember(model) { mutableStateOf<RecoveryStatus?>(null) }
    var probing by remember(model) { mutableStateOf(false) }
    fun recover(target: AsrModelId, tree: Uri? = null, confirmed: Boolean = false) {
        if (importingModel != null) return
        importingModel = target
        probing = tree == null && !confirmed
        recovery = null
        scope.launch {
            try {
                recovery = if (tree != null) viewModel.speechRecovery.folder(target, tree)
                else viewModel.speechRecovery.legacy(target, confirmed)
                if (recovery == RecoveryStatus.IMPORTED) failures = failures - target
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                recovery = RecoveryStatus.FAILED
            } finally {
                try { refresh(target) } finally {
                    importingModel = null
                    probing = false
                }
            }
        }
    }
    val treeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        val target = importTarget
        importTarget = null
        if (tree != null && target != null) recover(target, tree)
    }
    recovery?.let { outcome ->
        val message = when (outcome) {
            RecoveryStatus.NOT_FOUND -> R.string.recovery_not_found
            RecoveryStatus.UNAVAILABLE -> R.string.recovery_unavailable
            RecoveryStatus.DENIED -> R.string.recovery_denied
            RecoveryStatus.INCOMPLETE -> R.string.recovery_incomplete
            RecoveryStatus.SPACE -> R.string.recovery_space
            RecoveryStatus.READY -> R.string.recovery_ready
            RecoveryStatus.IMPORTED -> R.string.settings_asr_import_done
            RecoveryStatus.FAILED -> R.string.recovery_failed
        }
        CatalystAlertDialog(
            onDismissRequest = { recovery = null },
            title = { Text(model.displayName) },
            text = { Text(stringResource(message, AsrModelUiPolicy.sizeMegabytes(model))) },
            confirmButton = {
                TextButton(onClick = {
                    recovery = null
                    if (outcome == RecoveryStatus.READY) recover(model, confirmed = true)
                }) { Text(stringResource(if (outcome == RecoveryStatus.READY) R.string.recovery_copy else android.R.string.ok)) }
            },
            dismissButton = {
                if (outcome == RecoveryStatus.READY) {
                    TextButton(onClick = { recovery = null }) { Text(stringResource(android.R.string.cancel)) }
                }
            },
        )
    }

    if (askPaxaToken) {
        PaxaDownloadDialog(
            onDismiss = { askPaxaToken = false },
            onDownload = { token ->
                askPaxaToken = false
                val target = AsrModelId.PAXA
                startingModels = startingModels + target
                failures = failures - target
                scope.launch {
                    try {
                        viewModel.downloadPaxa(token).collect { paxaProgress = it }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        failures = failures + (target to (error.message ?: error.javaClass.simpleName))
                    } finally {
                        paxaProgress = null
                        startingModels = startingModels - target
                        refresh(target)
                    }
                }
            },
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ModelVersionRow(model.displayName)
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            if (AsrModelUiPolicy.isBusy(modelState)) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                Box(modifier = Modifier.size(8.dp))
            }
            Text(when (modelState) {
                AsrModelUiState.Importing -> stringResource(if (probing) R.string.recovery_checking else R.string.recovery_copying)
                is AsrModelUiState.Downloading ->
                    "${model.displayName} ${modelDownloadAmountText(downloaded ?: 0L, total ?: -1L)}"
                AsrModelUiState.Queued -> "${model.displayName} ${asrModelStatusText(modelState, model)}"
                AsrModelUiState.Failed -> failureStatus ?: asrModelStatusText(modelState, model)
                else -> asrModelStatusText(modelState, model)
            }, style = MaterialTheme.typography.bodyMedium)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                enabled = settings != null && AsrModelUiPolicy.canDownload(modelState),
                onClick = {
                    val target = model
                    if (target == AsrModelId.PAXA) {
                        askPaxaToken = true
                        return@Button
                    }
                    requestModelDownload(target.displayName) {
                        failures = failures - target
                        startingModels = startingModels + target
                        scope.launch {
                            var terminalState: WorkInfo.State? = null
                            try {
                                viewModel.downloadAsrModel(target,
                                    onEnqueued = { id -> workIds = workIds + (target to id) },
                                    onWorkInfo = { terminalState = it.state })
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                if (terminalState != WorkInfo.State.CANCELLED) failures = failures + (target to error.message.orEmpty())
                            } finally {
                                try { refresh(target) } finally {
                                    startingModels = startingModels - target
                                }
                            }
                        }
                    }
                },
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(
                    if (AsrModelUiPolicy.isBusy(modelState)) R.string.settings_paddle_btn_processing
                    else R.string.settings_paddle_btn_auto_download
                ))
            }
            OutlinedButton(
                enabled = settings != null && AsrModelUiPolicy.canImport(modelState),
                onClick = { importTarget = model; importLauncher.launch("*/*") },
                modifier = Modifier.weight(1f),
            ) { Text(stringResource(R.string.settings_paddle_btn_local_import)) }
        }
        if (AsrModelUiPolicy.canImport(modelState) && importingModel == null) {
            OutlinedButton(
                onClick = { importTarget = model; treeLauncher.launch(null) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.recovery_folder)) }
            Text(stringResource(R.string.recovery_hint), style = MaterialTheme.typography.bodySmall)
            OutlinedButton(
                onClick = { recover(model) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.recovery_legacy)) }
        }
        OutlinedButton(
            enabled = !AsrModelUiPolicy.isBusy(modelState),
            onClick = { confirmDelete = true },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.settings_paddle_btn_delete)) }
        if (confirmDelete) {
            CatalystAlertDialog(
                onDismissRequest = { confirmDelete = false },
                title = { Text(stringResource(R.string.settings_model_delete_confirm_title)) },
                text = { Text(stringResource(R.string.settings_model_delete_confirm_message)) },
                confirmButton = {
                    DestructiveTextButton(label = stringResource(R.string.settings_model_delete_confirm_yes), onClick = {
                        confirmDelete = false
                        val target = model
                        scope.launch {
                            viewModel.deleteAsrModel(target)
                            refresh(target)
                            snackbarHostState.showSnackbar(resources.getString(R.string.settings_asr_deleted))
                        }
                    })
                },
                dismissButton = {
                    TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.settings_model_delete_confirm_no)) }
                },
            )
        }
    }
}

@Composable
private fun CloudEngineSection(settings: Settings?, viewModel: SettingsViewModel, save: ((Settings) -> Settings) -> Unit,
    onCredentialsEdited: ((Settings) -> Settings) -> Unit) {
    val provider = settings?.asrCloudProvider ?: AsrCloudProvider.ALIYUN
    if (provider != AsrCloudProvider.ALIYUN) {
        key(provider) {
            val connection = settings?.asrCloudConnections ?: com.gameocr.app.data.AsrCloudConnections()
            when (provider) {
                AsrCloudProvider.TENCENT -> {
                    SettingsOptionDropdown(
                        label = stringResource(R.string.settings_asr_cloud_model),
                        value = connection.tencentModel,
                        options = com.gameocr.app.data.TencentAsrModel.entries,
                        optionLabel = { stringResource(when (it) {
                            com.gameocr.app.data.TencentAsrModel.STANDARD -> R.string.asr_model_tencent_standard
                            com.gameocr.app.data.TencentAsrModel.TRANSLATE_LITE -> R.string.asr_model_tencent_translate_lite
                            com.gameocr.app.data.TencentAsrModel.TRANSLATE_STANDARD -> R.string.asr_model_tencent_translate_standard
                            com.gameocr.app.data.TencentAsrModel.GENERAL -> R.string.asr_model_tencent_v2
                            com.gameocr.app.data.TencentAsrModel.SPEAKER -> R.string.asr_model_tencent_v2_speaker
                        }) },
                        onValueChange = { value -> save { it.copy(asrCloudConnections = it.asrCloudConnections.copy(tencentModel = value)) } },
                    )
                    AsrConnectionField(connection.tencentAppId, stringResource(R.string.settings_asr_tencent_app_id)) { value ->
                        onCredentialsEdited { it.copy(asrCloudConnections = it.asrCloudConnections.copy(tencentAppId = value)) }
                    }
                    AsrConnectionField(settings?.tencentSecretId.orEmpty(), stringResource(R.string.settings_tencent_id), secret = true) { value ->
                        onCredentialsEdited { it.copy(tencentSecretId = value) }
                    }
                    AsrConnectionField(settings?.tencentSecretKey.orEmpty(), stringResource(R.string.settings_tencent_key), secret = true) { value ->
                        onCredentialsEdited { it.copy(tencentSecretKey = value) }
                    }
                }
                AsrCloudProvider.VOLCENGINE -> {
                    SettingsOptionDropdown(
                        label = stringResource(R.string.settings_asr_cloud_model),
                        value = connection.volcResource,
                        options = com.gameocr.app.data.VolcAsrResource.entries,
                        optionLabel = { stringResource(when (it) {
                            com.gameocr.app.data.VolcAsrResource.V2_DURATION -> R.string.asr_model_volc_v2_duration
                            com.gameocr.app.data.VolcAsrResource.V2_CONCURRENT -> R.string.asr_model_volc_v2_concurrent
                        }) },
                        onValueChange = { value -> save { it.copy(asrCloudConnections = it.asrCloudConnections.copy(volcResource = value)) } },
                    )
                    AsrConnectionField(connection.volcApiKey, stringResource(R.string.settings_api_key), secret = true) { value ->
                        onCredentialsEdited { it.copy(asrCloudConnections = it.asrCloudConnections.copy(volcApiKey = value)) }
                    }
                }
                AsrCloudProvider.OPENAI_COMPATIBLE -> {
                    Text(stringResource(R.string.settings_asr_protocol), style = MaterialTheme.typography.labelLarge)
                    SettingsChoiceRow(Modifier.fillMaxWidth()) {
                        OpenAiAsrTransport.entries.forEach { option ->
                            SettingsChoiceButton(
                                selected = connection.openAiTransport == option,
                                enabled = settings != null,
                                onClick = {
                                    if (connection.openAiTransport != option) save {
                                        it.copy(asrCloudConnections = it.asrCloudConnections.copy(openAiTransport = option))
                                    }
                                },
                                label = { Text(stringResource(when (option) {
                                    OpenAiAsrTransport.HTTP_TRANSCRIPTION -> R.string.settings_asr_protocol_file
                                    OpenAiAsrTransport.REALTIME_TRANSCRIPTION -> R.string.settings_asr_protocol_realtime
                                })) },
                            )
                        }
                    }
                    AsrConnectionField(connection.openAiBaseUrl, stringResource(R.string.settings_base_url)) { value ->
                        onCredentialsEdited { it.copy(asrCloudConnections = it.asrCloudConnections.copy(openAiBaseUrl = value)) }
                    }
                    AsrConnectionField(connection.openAiModel, stringResource(R.string.settings_model)) { value ->
                        onCredentialsEdited { it.copy(asrCloudConnections = it.asrCloudConnections.copy(openAiModel = value)) }
                    }
                    AsrConnectionField(connection.openAiApiKey, stringResource(R.string.settings_api_key), secret = true) { value ->
                        onCredentialsEdited { it.copy(asrCloudConnections = it.asrCloudConnections.copy(openAiApiKey = value)) }
                    }
                    if (settings != null) {
                        if (connection.openAiTransport == OpenAiAsrTransport.HTTP_TRANSCRIPTION) {
                            HttpAsrSettings(settings, viewModel, save)
                        }
                        if (connection.openAiApiKey.isNotBlank() || connection.openAiTransport == OpenAiAsrTransport.REALTIME_TRANSCRIPTION) {
                            OpenAiAsrModelList(settings, viewModel, onCredentialsEdited)
                        }
                    }
                }
                else -> Unit
            }
        }
        return
    }
    SettingsOptionDropdown(
        label = stringResource(R.string.settings_asr_cloud_model),
        value = settings?.asrCloudModel ?: AsrCloudModel.PARAFORMER,
        options = AsrCloudModel.entries,
        optionLabel = { it.modelId },
        onValueChange = { picked -> save { it.copy(asrCloudModel = picked) } },
    )
    SecretTextField(
        value = settings?.asrDashScopeApiKey.orEmpty(),
        onValueChange = { value -> onCredentialsEdited { it.copy(asrDashScopeApiKey = value) } },
        label = stringResource(R.string.settings_asr_cloud_api_key),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun HttpAsrSettings(settings: Settings, viewModel: SettingsViewModel, save: ((Settings) -> Settings) -> Unit) {
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var success by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val connection = settings.asrCloudConnections
    Text(stringResource(R.string.asr_http_help))
    SettingsOptionDropdown(
        label = stringResource(R.string.asr_http_timeout),
        value = connection.httpTimeoutSeconds,
        options = listOf(5, 10, 15, 30, 45, 60, 90, 120, 180),
        optionLabel = { stringResource(R.string.asr_seconds, it) },
        onValueChange = { value -> save { it.copy(asrCloudConnections = it.asrCloudConnections.copy(httpTimeoutSeconds = value)) } },
    )
    OutlinedButton(
        enabled = !checking && connection.openAiBaseUrl.isNotBlank() && connection.openAiModel.isNotBlank(),
        onClick = {
            checking = true
            success = false
            failure = null
            scope.launch {
                try {
                    viewModel.asrTrial.testConnection(settings)
                    success = true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    failure = error.message ?: error.javaClass.simpleName
                } finally { checking = false }
            }
        },
    ) { Text(stringResource(R.string.asr_http_test)) }
    if (checking) Text(stringResource(R.string.asr_trial_recognizing))
    if (success) Text(stringResource(R.string.asr_http_ok))
    failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
}

@Composable
private fun OpenAiAsrModelList(
    settings: Settings,
    viewModel: SettingsViewModel,
    onCredentialsEdited: ((Settings) -> Settings) -> Unit,
) {
    val connection = settings.asrCloudConnections
    key(connection.openAiBaseUrl, connection.openAiApiKey, connection.openAiTransport, settings.apiTimeoutSeconds) {
        var fetchedModels by remember { mutableStateOf<List<String>>(emptyList()) }
        TranslatorConnectionTestPanel(
            inputKey = Unit,
            onTest = { viewModel.fetchAsrModels(settings) },
            onModels = { fetchedModels = it },
        )
        TranslatorModelPicker(fetchedModels) { model ->
            onCredentialsEdited {
                it.copy(asrCloudConnections = it.asrCloudConnections.copy(openAiModel = model))
            }
        }
    }
}

@Composable
private fun AsrConnectionField(value: String, label: String, secret: Boolean = false, onValueChange: (String) -> Unit) {
    if (secret) SecretTextField(value, onValueChange, label = label, modifier = Modifier.fillMaxWidth())
    else OutlinedTextField(value = value, onValueChange = onValueChange, label = { Text(label) }, singleLine = true,
        modifier = Modifier.fillMaxWidth())
}

@Composable
private fun RecognitionHintRows(settings: Settings, save: ((Settings) -> Settings) -> Unit,
    onDraftEdited: ((Settings) -> Settings) -> Unit) {
    val cap = AsrHintPolicy.capabilities(settings)
    val hints = settings.asrHints
    if (settings.asrEngine.isCloud && settings.asrCloudProvider == AsrCloudProvider.OPENAI_COMPATIBLE) {
        SettingsOptionDropdown(label = stringResource(R.string.settings_asr_hint_mode), value = hints.openAiMode,
            options = AsrHintMode.entries, optionLabel = { stringResource(when (it) {
                AsrHintMode.AUTO -> R.string.settings_asr_hint_mode_auto
                AsrHintMode.PROMPT -> R.string.settings_asr_hint_mode_prompt
                AsrHintMode.KEYWORDS -> R.string.settings_asr_hint_mode_keywords
                AsrHintMode.PROMPT_HOTWORDS -> R.string.settings_asr_hint_mode_prompt_hotwords
            }) }, onValueChange = { value -> save { it.copy(asrHints = it.asrHints.copy(openAiMode = value)) } })
    }
    if (cap.prompt) OutlinedTextField(value = hints.prompt,
        onValueChange = { value -> onDraftEdited { it.copy(asrHints = it.asrHints.copy(prompt = value)) } },
        label = { Text(stringResource(R.string.settings_asr_hint_prompt)) },
        modifier = Modifier.fillMaxWidth(), singleLine = false, minLines = 3, maxLines = 6)
    if (cap.hotwords) {
        OutlinedTextField(value = hints.hotwords,
            onValueChange = { value -> onDraftEdited { it.copy(asrHints = it.asrHints.copy(hotwords = value)) } },
            label = { Text(stringResource(R.string.settings_asr_hotwords)) },
            placeholder = { Text(stringResource(R.string.settings_asr_hotwords_placeholder)) },
            modifier = Modifier.fillMaxWidth(), singleLine = false, minLines = 3, maxLines = 6)
        SwitchRow(label = stringResource(R.string.settings_asr_use_glossary), checked = hints.useGlossary,
            helpText = stringResource(R.string.settings_asr_use_glossary_help)) { checked ->
            save { it.copy(asrHints = it.asrHints.copy(useGlossary = checked)) }
        }
    }
    if (cap.vocabulary) AsrConnectionField(hints.vocabularyIds[settings.asrCloudModel.modelId].orEmpty(),
        stringResource(R.string.settings_asr_vocabulary_id)) { value ->
        onDraftEdited { it.copy(asrHints = it.asrHints.copy(vocabularyIds = it.asrHints.vocabularyIds +
            (settings.asrCloudModel.modelId to value))) }
    }
}

@Composable
private fun SegmentationRows(settings: Settings, profile: AsrSegmentationProfile, save: ((Settings) -> Settings) -> Unit) {
    val durations = settings.asrSegmentation.forProfile(profile)
    if (settings.asrEngine in setOf(AsrEngineKind.WHISPER, AsrEngineKind.TYPHOON_THAI, AsrEngineKind.PAXA,
        AsrEngineKind.VISAI_STREAM, AsrEngineKind.VISAI_PERFORMANCE) ||
        profile == AsrSegmentationProfile.HTTP) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(R.string.asr_thai_live to AsrSegmentDurations.THAI_LIVE,
                R.string.asr_thai_accurate to AsrSegmentDurations.THAI_ACCURATE).forEach { (label, preset) ->
                OutlinedButton(onClick = {
                    save { it.copy(asrLanguage = AsrLanguage.TH,
                        asrSegmentation = it.asrSegmentation.withProfile(profile, preset)) }
                }) { Text(stringResource(label)) }
            }
        }
        SettingsOptionDropdown(
            label = stringResource(R.string.asr_input_gain),
            value = durations.inputGain,
            options = listOf(1, 2, 4, 8),
            optionLabel = { stringResource(R.string.asr_input_gain_factor, it) },
            onValueChange = { gain -> save {
                it.copy(asrSegmentation = it.asrSegmentation.withProfile(profile,
                    it.asrSegmentation.forProfile(profile).copy(inputGain = gain)))
            } },
        )
    }
    if (profile != AsrSegmentationProfile.ZIPFORMER) {
        var threshold by remember(durations.vadThreshold) { mutableFloatStateOf(durations.vadThreshold) }
        Text(stringResource(R.string.asr_vad_threshold, threshold))
        Slider(value = threshold, onValueChange = { threshold = it }, valueRange = 0.25f..0.85f, steps = 11,
            onValueChangeFinished = {
                save { it.copy(asrSegmentation = it.asrSegmentation.withProfile(profile,
                    it.asrSegmentation.forProfile(profile).copy(vadThreshold = threshold))) }
            })
    }
    DurationSlider(
        label = stringResource(R.string.settings_asr_pause_duration),
        saved = durations.pauseMs,
        min = AsrSegmentDurations.MIN_PAUSE_MS,
        max = AsrSegmentDurations.MAX_PAUSE_MS,
        step = 50,
        decimals = 2,
    ) { picked ->
        save { it.copy(asrSegmentation = it.asrSegmentation.withProfile(profile,
            it.asrSegmentation.forProfile(profile).copy(pauseMs = picked))) }
    }
    DurationSlider(
        label = stringResource(R.string.settings_asr_max_segment_duration),
        saved = durations.maxSpeechMs,
        min = AsrSegmentDurations.MIN_SPEECH_MS,
        max = AsrSegmentDurations.MAX_SPEECH_MS,
        step = 1000,
        decimals = 0,
    ) { picked ->
        save { it.copy(asrSegmentation = it.asrSegmentation.withProfile(profile,
            it.asrSegmentation.forProfile(profile).copy(maxSpeechMs = picked))) }
    }
}

/** Same label/slider/save-on-release interaction as the speech history limit below. */
@Composable
private fun DurationSlider(label: String, saved: Int, min: Int, max: Int, step: Int, decimals: Int, onSave: (Int) -> Unit) {
    var value by remember(saved) { mutableFloatStateOf(saved.toFloat()) }
    Text(stringResource(R.string.settings_asr_duration_value, label,
        String.format(Locale.getDefault(), "%.${decimals}f", value / 1000f)),
        style = MaterialTheme.typography.labelLarge)
    Slider(
        value = value,
        onValueChange = { value = it },
        onValueChangeFinished = {
            val picked = ((value / step).roundToInt() * step).coerceIn(min, max)
            if (picked != saved) onSave(picked)
        },
        valueRange = min.toFloat()..max.toFloat(),
        steps = (max - min) / step - 1,
    )
}

@Composable
private fun MaxRecordsRow(settings: Settings?, save: ((Settings) -> Settings) -> Unit) {
    val saved = settings?.asrMaxDisplayedRecords ?: AsrDisplayPolicy.DEFAULT_RECORDS
    var value by remember(saved) { mutableFloatStateOf(saved.toFloat()) }
    Text(
        stringResource(R.string.settings_asr_max_records_format, value.roundToInt()),
        style = MaterialTheme.typography.labelLarge,
    )
    Slider(
        value = value,
        onValueChange = { value = it },
        onValueChangeFinished = {
            val picked = AsrDisplayPolicy.clampRecords(value.roundToInt())
            if (picked != saved) save { it.copy(asrMaxDisplayedRecords = picked) }
        },
        valueRange = AsrDisplayPolicy.MIN_RECORDS.toFloat()..AsrDisplayPolicy.MAX_RECORDS.toFloat(),
        steps = AsrDisplayPolicy.MAX_RECORDS - AsrDisplayPolicy.MIN_RECORDS - 1,
        enabled = settings != null,
    )
}

@Composable
private fun asrModelStatusText(state: AsrModelUiState, model: AsrModelId): String {
    return when (state) {
        AsrModelUiState.Checking -> stringResource(R.string.settings_paddle_status_checking)
        AsrModelUiState.Queued -> stringResource(R.string.settings_paddle_btn_processing)
        AsrModelUiState.Importing -> stringResource(R.string.settings_asr_model_importing_format, model.displayName)
        AsrModelUiState.NotDownloaded -> stringResource(R.string.settings_asr_model_missing_hint, model.displayName)
        is AsrModelUiState.Downloading -> state.percent
            ?.let { stringResource(R.string.settings_asr_state_downloading, "$it%") }
            ?: stringResource(R.string.settings_asr_state_downloading, "")
        AsrModelUiState.Verifying -> stringResource(R.string.settings_asr_model_verifying_format, model.displayName)
        AsrModelUiState.Ready -> stringResource(R.string.settings_asr_model_ready_format, model.displayName, AsrModelUiPolicy.sizeMegabytes(model))
        AsrModelUiState.Failed -> stringResource(R.string.settings_asr_state_failed)
    }
}

@Composable
private fun asrLanguageLabel(language: AsrLanguage): String = when (language) {
    AsrLanguage.ZH_EN -> stringResource(R.string.settings_asr_language_zh_en)
    AsrLanguage.AUTO -> stringResource(R.string.settings_asr_language_auto)
    AsrLanguage.ZH -> stringResource(R.string.settings_asr_language_zh)
    AsrLanguage.EN -> stringResource(R.string.settings_asr_language_en)
    AsrLanguage.JA -> stringResource(R.string.settings_asr_language_ja)
    AsrLanguage.KO -> stringResource(R.string.settings_asr_language_ko)
    AsrLanguage.YUE -> stringResource(R.string.settings_asr_language_yue)
    else -> com.gameocr.app.data.Languages.nameOf(LocalContext.current, when (language) {
        AsrLanguage.JW -> "jv"
        AsrLanguage.FIL -> "tl"
        AsrLanguage.NO -> "nb"
        else -> language.code
    })
}

