package com.gameocr.app.asr

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import java.io.Writer
import java.util.Locale

@Serializable
internal data class SpeechHistoryRecord(
    val session: String,
    val sequence: Long,
    val generation: Long,
    val startMs: Long,
    val endMs: Long,
    val raw: String,
    val audioTimeMeasured: Boolean = false,
    val finalizedAtMs: Long,
    val recognitionModel: String = "",
    val recognitionMs: Long? = null,
    val vadMs: Long? = null,
    val state: String = "queued",
    val fast: String = "",
    val fastModel: String = "",
    val firstTextMs: Long? = null,
    val fastMs: Long? = null,
    val queueMs: Long? = null,
    val refined: String? = null,
    val suggestedSource: String? = null,
    val uncertain: Boolean = false,
    val correctionReason: String? = null,
    val refineModel: String? = null,
    val refineMs: Long? = null,
    val mergedIds: List<String> = emptyList(),
    val mergedTranslation: String? = null,
    val revision: Long = 0,
    val suggestedCorrectionEnabled: Boolean = false,
    val pausedAfter: Boolean = false,
    val sourceLanguage: String = "auto",
    val targetLanguage: String = "zh",
) {
    val id get() = "$session-$sequence"
    val displayText get() = refined ?: fast
    val stable get() = refined != null

    fun restore() = copy(
        refined = null, suggestedSource = null, uncertain = false, correctionReason = null,
        refineModel = null, refineMs = null, mergedIds = emptyList(), mergedTranslation = null,
        revision = revision + 1,
    )
}

internal enum class SpeechExportFormat(val extension: String, val mime: String) {
    TXT("txt", "text/plain"), SRT("srt", "application/x-subrip"),
    VTT("vtt", "text/vtt"), JSON("json", "application/json"),
}

@Serializable
internal enum class SpeechTextMode { TRANSLATION, SOURCE, BILINGUAL }

/** Incremental writer so a long recording can be exported without building a single large string. */
internal class SpeechExportWriter(
    private val writer: Writer,
    private val format: SpeechExportFormat,
    private val mode: SpeechTextMode,
) {
    private var written = 0
    private var pending = ArrayList<SpeechHistoryRecord>()
    private var previousEnd = 0L
    private val json = Json { encodeDefaults = true }

    init {
        when (format) {
            SpeechExportFormat.VTT -> writer.write("WEBVTT\n\n")
            SpeechExportFormat.JSON -> writer.write("[\n")
            else -> Unit
        }
    }

    fun add(row: SpeechHistoryRecord) {
        if (format == SpeechExportFormat.JSON) {
            if (written++ > 0) writer.write(",\n")
            val body = when (mode) {
                SpeechTextMode.BILINGUAL -> json.encodeToString(row)
                SpeechTextMode.SOURCE -> filteredJson(row, setOf("fast", "refined", "mergedTranslation"))
                SpeechTextMode.TRANSLATION -> filteredJson(row, setOf("raw", "suggestedSource", "correctionReason"))
            }
            writer.write(body)
            return
        }
        if (pending.isNotEmpty() && row.id != pending.first().mergedIds.getOrNull(pending.size)) flushPending()
        if (pending.isEmpty() && row.mergedIds.firstOrNull() != row.id) {
            writeCue(listOf(row))
            return
        }
        pending.add(row)
        if (pending.size == pending.first().mergedIds.size) flushPending()
    }

    private fun filteredJson(row: SpeechHistoryRecord, omitted: Set<String>): String {
        val body = json.encodeToJsonElement(row) as JsonObject
        return JsonObject(body.filterKeys { it !in omitted }).toString()
    }

    private fun flushPending() {
        if (pending.isEmpty()) return
        val first = pending.first()
        if (pending.map { it.id } == first.mergedIds && pending.all { it.mergedIds == first.mergedIds }) {
            writeCue(pending)
        } else {
            pending.forEach { writeCue(listOf(it)) }
        }
        pending = ArrayList()
    }

    private fun writeCue(rows: List<SpeechHistoryRecord>) {
        val original = rows.joinToString("\n") { it.raw }
        val translation = rows.first().mergedTranslation?.takeIf { rows.size > 1 }
            ?: rows.map { it.displayText }.filter(String::isNotBlank).joinToString("\n")
        val content = when (mode) {
            SpeechTextMode.SOURCE -> original
            SpeechTextMode.TRANSLATION -> translation.ifBlank { "…" }
            SpeechTextMode.BILINGUAL -> listOf(original, translation).filter(String::isNotBlank).joinToString("\n")
        }.lines().filter(String::isNotBlank).joinToString("\n")
        val start = maxOf(previousEnd, rows.first().startMs)
        val end = maxOf(start + 1, rows.maxOf { it.endMs })
        previousEnd = end
        if (format == SpeechExportFormat.SRT) writer.write("${++written}\n")
        if (format == SpeechExportFormat.SRT || format == SpeechExportFormat.VTT) {
            writer.write("${timestamp(start)} --> ${timestamp(end)}\n")
        }
        val escaped = if (format == SpeechExportFormat.VTT) {
            content.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        } else content
        writer.write(escaped)
        writer.write("\n\n")
    }

    private fun timestamp(ms: Long): String {
        val separator = if (format == SpeechExportFormat.SRT) "," else "."
        return String.format(Locale.ROOT, "%02d:%02d:%02d%s%03d", ms / 3_600_000, ms / 60_000 % 60,
            ms / 1_000 % 60, separator, ms % 1_000)
    }

    fun finish() {
        flushPending()
        if (format == SpeechExportFormat.JSON) writer.write("\n]\n")
    }
}
