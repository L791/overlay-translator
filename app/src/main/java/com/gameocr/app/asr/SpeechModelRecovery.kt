package com.gameocr.app.asr

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.gameocr.app.shizuku.ShizukuManager
import com.gameocr.app.shizuku.runPermissionCommand
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.FileNotFoundException
import java.security.MessageDigest
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal object LegacyThaiModel {
    const val PACKAGE = "com.gameocr.app.thai.debug"
    const val CERT = "c16fd12d55a37de7798bbdc23fd84f9442214f4a63f6e4603323dfd443e8c9d4"
    fun matches(code: Int, debuggable: Boolean, fingerprint: String) =
        code == 25 && debuggable && fingerprint == CERT

    // Only the files pinned in the .4 and stable manifests. No paths from intents or shell strings.
    fun path(model: AsrModelId, file: AsrModelFile): String {
        require(file in model.files)
        return "files/asr/${model.name.lowercase()}/${model.revision}/${file.name}"
    }
}

internal enum class RecoveryStatus { NOT_FOUND, UNAVAILABLE, DENIED, INCOMPLETE, SPACE, READY, IMPORTED, FAILED }

internal class SpeechModelRecovery @Inject constructor(
    @ApplicationContext private val context: Context,
    private val installer: AsrModelInstaller,
    private val manager: ShizukuManager,
) {
    @Suppress("DEPRECATION")
    private fun verifiedLegacy(): Boolean {
        val pm = context.packageManager
        val modern = Build.VERSION.SDK_INT >= 28
        val info = try {
            pm.getPackageInfo(LegacyThaiModel.PACKAGE,
                if (modern) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES)
        } catch (_: PackageManager.NameNotFoundException) { return false }
        val signatures = if (modern) info.signingInfo?.apkContentsSigners else info.signatures
        val cert = signatures?.singleOrNull()?.toByteArray() ?: return false
        val digest = MessageDigest.getInstance("SHA-256").digest(cert).joinToString("") { "%02x".format(it) }
        val flags = info.applicationInfo?.flags ?: return false
        return LegacyThaiModel.matches(info.versionCode, flags and ApplicationInfo.FLAG_DEBUGGABLE != 0, digest)
    }

    /** No prompt on startup, no root, no export to public storage. Check again at confirmation. */
    suspend fun legacy(model: AsrModelId, confirmed: Boolean): RecoveryStatus = withContext(Dispatchers.IO) {
        if (!verifiedLegacy()) return@withContext RecoveryStatus.NOT_FOUND
        if (!manager.isServiceRunning()) return@withContext RecoveryStatus.UNAVAILABLE
        if (!manager.ensureReady()) return@withContext RecoveryStatus.DENIED
        for (spec in model.files) {
            val stat = manager.legacyModelProcess(model, spec, false) ?: return@withContext RecoveryStatus.DENIED
            val result = runPermissionCommand(stat) ?: return@withContext RecoveryStatus.DENIED
            if (result.exitCode != 0) return@withContext RecoveryStatus.DENIED
            if (result.output.toLongOrNull() != spec.bytes) return@withContext RecoveryStatus.INCOMPLETE
            val probe = manager.legacyModelProcess(model, spec, true, probe = true)
                ?: return@withContext RecoveryStatus.DENIED
            if (runPermissionCommand(probe)?.exitCode != 0) return@withContext RecoveryStatus.DENIED
        }
        if (context.filesDir.usableSpace < model.totalBytes) return@withContext RecoveryStatus.SPACE
        if (!confirmed) return@withContext RecoveryStatus.READY
        install(model, model.files.map { spec ->
            AsrImportSource(spec.name, spec.bytes) {
                val process = manager.legacyModelProcess(model, spec, true) ?: throw FileNotFoundException()
                object : java.io.FilterInputStream(process.inputStream) {
                    override fun close() {
                        try { super.close() } finally {
                            runCatching { process.destroy() }
                            runCatching { process.errorStream.close() }
                            runCatching { process.outputStream.close() }
                        }
                    }
                }
            }
        })
    }

    /** Search only a user-selected SAF tree. Never combine files from different directories. */
    suspend fun folder(model: AsrModelId, tree: Uri): RecoveryStatus = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val pending = ArrayDeque<Pair<String, Int>>()
        pending.add(DocumentsContract.getTreeDocumentId(tree) to 0)
        val seen = mutableSetOf<String>()
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_SIZE, Document.COLUMN_MIME_TYPE)
        var entries = 0
        while (pending.isNotEmpty() && seen.size < 128 && entries < 4096) {
            ensureActive()
            val (id, depth) = pending.removeFirst()
            if (!seen.add(id)) continue
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
            val files = mutableListOf<AsrImportSource>()
            resolver.query(children, columns, null, null, null)?.use { cursor ->
                while (entries < 4096 && cursor.moveToNext()) {
                    entries++
                    val child = cursor.getString(0) ?: continue
                    if (cursor.getString(3) == Document.MIME_TYPE_DIR) {
                        if (depth < 5) pending.add(child to depth + 1)
                        continue
                    }
                    val name = cursor.getString(1) ?: continue
                    val size = if (cursor.isNull(2)) null else cursor.getLong(2)
                    if (model.files.none { it.name == name && (size == null || it.bytes == size) }) continue
                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, child)
                    files.add(AsrImportSource(name, size) {
                        resolver.openInputStream(uri) ?: throw FileNotFoundException()
                    })
                }
            }
            if (AsrImportPolicy.match(model, files) is AsrImportPolicy.Match.Matched) {
                if (context.filesDir.usableSpace < model.totalBytes) return@withContext RecoveryStatus.SPACE
                return@withContext install(model, files)
            }
        }
        RecoveryStatus.INCOMPLETE
    }

    private suspend fun install(model: AsrModelId, files: List<AsrImportSource>) =
        if (installer.import(model, files) == AsrImportResult.Imported) RecoveryStatus.IMPORTED else RecoveryStatus.FAILED
}
