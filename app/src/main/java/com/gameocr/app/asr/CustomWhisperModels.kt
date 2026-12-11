package com.gameocr.app.asr

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.gameocr.app.data.AsrEngineKind
import com.gameocr.app.data.AsrLanguage
import com.gameocr.app.data.AsrLanguagePolicy
import com.gameocr.app.data.AsrSegmentDurations
import com.gameocr.app.data.Settings
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal val Settings.customWhisperId: String?
    get() = asrCustomWhisperId.takeIf { asrEngine == AsrEngineKind.WHISPER && it.isNotEmpty() }

internal fun Settings.recognitionLanguage(): AsrLanguage =
    AsrLanguagePolicy.effective(asrEngine, asrLanguage, asrCloudModel, asrCloudProvider, asrCloudConnections)

internal data class WhisperFiles(val encoder: File, val decoder: File, val tokens: File) {
    val all get() = listOf(encoder, decoder, tokens)

    companion object {
        fun fromPreset(dir: File, model: AsrModelId) =
            WhisperFiles(File(dir, model.files[0].name), File(dir, model.files[1].name), File(dir, model.files[2].name))

        fun fromDirectory(dir: File) =
            WhisperFiles(File(dir, "encoder.onnx"), File(dir, "decoder.onnx"), File(dir, "tokens.txt"))
    }
}

@Serializable
internal data class CustomWhisperModel(
    val id: String,
    val name: String,
    val languages: List<String>,
    val files: List<CustomWhisperFile>,
) {
    val bytes get() = files.sumOf { it.bytes }
}

@Serializable
internal data class CustomWhisperFile(val bytes: Long, val sha256: String)

@Singleton
class CustomWhisperModels @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val root = File(context.filesDir, "asr/custom-whisper")
    private val lease = Semaphore(1)

    internal fun installed(settings: Settings, installer: AsrModelInstaller): Boolean? =
        settings.customWhisperId?.let { find(it) != null }
            ?: AsrModelId.forSettings(settings.asrEngine, settings.asrWhisperVariant)?.let { installer.checkInstalled(it) != null }

    internal suspend fun list(): List<CustomWhisperModel> = withContext(Dispatchers.IO) {
        root.listFiles().orEmpty().mapNotNull { find(it.name) }.sortedBy { it.name.lowercase() }
    }

    internal suspend fun import(name: String, uris: List<Uri>, tree: Uri?): CustomWhisperModel =
        withContext(Dispatchers.IO) {
            check(lease.tryAcquire()) { BUSY }
            try {
                val inputs = if (tree == null) uris else children(tree)
                val names = inputs.associateWith(::displayName)
                val encoder = choose(names, "encoder", ".onnx")
                val decoder = choose(names, "decoder", ".onnx")
                val tokens = choose(names, "tokens", ".txt")
                val modelName = name.trim().ifBlank { names.getValue(encoder).substringBefore("encoder").trimEnd('-', '_', '.') }
                    .ifBlank { "Whisper ONNX" }.take(64)
                val id = UUID.randomUUID().toString()
                val stage = File(root, ".import-$id")
                check(stage.mkdirs()) { "Cannot create model directory. Check available storage." }
                try {
                    val staged = WhisperFiles.fromDirectory(stage)
                    var remaining = MAX_BYTES
                    val records = listOf(encoder, decoder, tokens).zip(staged.all).map { (uri, dest) ->
                        copy(uri, dest, if (dest == staged.tokens) minOf(remaining, MAX_TOKEN_BYTES) else remaining)
                            .also { remaining -= it.bytes }
                    }
                    checkMemory(records.sumOf { it.bytes })
                    val languages = WhisperProbe.validate(context, stage)
                    coroutineContext.ensureActive()
                    val model = CustomWhisperModel(id, modelName, languages, records)
                    File(stage, MANIFEST).writeText(Json.encodeToString(CustomWhisperModel.serializer(), model))
                    check(stage.renameTo(File(root, id))) { "Cannot install the verified model." }
                    model
                } finally {
                    stage.deleteRecursively()
                }
            } finally {
                lease.release()
            }
        }

    internal suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        require(isId(id)) { "Invalid model ID." }
        check(lease.tryAcquire()) { BUSY }
        try {
            val target = File(root, id)
            val removed = File(root, ".deleted-${UUID.randomUUID()}")
            check(!target.exists() || target.renameTo(removed)) { "Cannot remove the model from storage." }
            check(removed.deleteRecursively()) { "Model removed from the list, but some files could not be deleted." }
        } finally {
            lease.release()
        }
    }

    internal fun createLocal(
        settings: Settings,
        installer: AsrModelInstaller,
        sink: (SpeechEvent) -> Unit,
        metrics: SpeechMetrics?,
        durations: AsrSegmentDurations,
    ): SpeechEngine {
        check(lease.tryAcquire()) { BUSY }
        return try {
            val language = settings.recognitionLanguage()
            val id = settings.customWhisperId
            val delegate = if (id != null) {
                val model = checkNotNull(find(id)) { "Custom Whisper files are missing or incomplete." }
                require(language == AsrLanguage.AUTO || language.code in model.languages) {
                    "${model.name} does not declare language ${language.code}."
                }
                checkMemory(model.bytes)
                SpeechEngineFactory.createWhisper(WhisperFiles.fromDirectory(File(root, id)), language,
                    context.assets, sink, metrics, durations)
            } else {
                val model = checkNotNull(AsrModelId.forSettings(settings.asrEngine, settings.asrWhisperVariant))
                val dir = checkNotNull(installer.checkInstalled(model)) { "${model.displayName} files are missing or incomplete." }
                checkMemory(model.totalBytes)
                SpeechEngineFactory.create(model, dir, language, context.assets, sink, metrics, durations)
            }
            object : SpeechEngine by delegate {
                override fun close() {
                    try { delegate.close() } finally { lease.release() }
                }
            }
        } catch (error: Throwable) {
            lease.release()
            throw error
        }
    }

    private fun find(id: String): CustomWhisperModel? {
        if (!isId(id)) return null
        val dir = File(root, id)
        return runCatching {
            val manifest = Json.decodeFromString(CustomWhisperModel.serializer(), File(dir, MANIFEST).readText())
            val actual = WhisperFiles.fromDirectory(dir).all.map { it.length() }
            manifest.takeIf { it.id == id && actual.all { bytes -> bytes > 0 } && it.files.map { file -> file.bytes } == actual }
        }.getOrNull()
    }

    private fun checkMemory(bytes: Long) {
        if (bytes < 300_000_000L) return
        val info = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        check(!info.lowMemory && info.availMem - info.threshold >= bytes * 2 + 256_000_000L) {
            "Available RAM is too low for this model. Close other apps or select a smaller model."
        }
    }

    private fun displayName(uri: Uri): String =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: uri.lastPathSegment.orEmpty()

    private fun children(tree: Uri): List<Uri> {
        val parent = DocumentsContract.getTreeDocumentId(tree)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
        return context.contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)
            ?.use { cursor -> buildList {
                while (cursor.moveToNext()) add(DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0)))
            } }.orEmpty()
    }

    private fun choose(names: Map<Uri, String>, label: String, extension: String): Uri {
        val matches = names.filterValues { it.endsWith(extension, true) && label in it.lowercase() }
        require(matches.size == 1) { "Select exactly one $label$extension file. Found ${matches.size}." }
        return matches.keys.single()
    }

    private suspend fun copy(uri: Uri, target: File, limit: Long): CustomWhisperFile {
        val digest = MessageDigest.getInstance("SHA-256")
        var bytes = 0L
        val source = checkNotNull(context.contentResolver.openInputStream(uri)) { "Cannot open ${target.name}." }
        source.use { input ->
            target.outputStream().buffered().use { output ->
                val buffer = ByteArray(65_536)
                while (true) {
                    coroutineContext.ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    bytes += count
                    require(bytes <= limit) { "Model exceeds the import limit (2 GB total and 8 MB for tokens)." }
                    digest.update(buffer, 0, count)
                    output.write(buffer, 0, count)
                }
            }
        }
        require(bytes > 0L) { "${target.name} is empty." }
        return CustomWhisperFile(bytes, digest.digest().joinToString("") { "%02x".format(it) })
    }

    private companion object {
        const val MANIFEST = "model.json"
        const val MAX_BYTES = 2_000_000_000L
        const val MAX_TOKEN_BYTES = 8_000_000L
        const val BUSY = "Stop live speech or the ASR test before loading or editing a model."
        fun isId(value: String) = runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)
    }
}
