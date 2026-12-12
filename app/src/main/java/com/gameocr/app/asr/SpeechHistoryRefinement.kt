package com.gameocr.app.asr

import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

internal class SpeechHistoryRefinement @Inject constructor(
    private val history: SpeechHistoryStore,
    private val client: SpeechRefinementClient,
    private val preferences: SpeechRefinementPreferences,
) {
    /** Historic runs use look-behind and look-ahead, retaining all raw records and preliminary translations. */
    suspend fun refine(
        session: String, selected: List<SpeechHistoryRecord>?, useGlossary: Boolean,
        onProgress: (Int) -> Unit,
    ) {
        val config = preferences.settings()
        if (!config.enabled) throw RefinementFailure("disabled")
        val version = preferences.changes.value
        var complete = 0
        suspend fun run(batch: List<SpeechHistoryRecord>) {
            if (preferences.changes.value != version) throw RefinementFailure("settings_changed")
            val before = history.before(session, batch.first().sequence, config.window)
            val after = history.page(session, batch.last().sequence, minOf(4, config.window))
            val refined = withTimeoutOrNull(config.timeoutSeconds * 1000L) {
                client.refine(config, batch, before, after, useGlossary)
            } ?: throw RefinementFailure("timeout")
            if (preferences.changes.value != version) throw RefinementFailure("settings_changed")
            if (!history.apply(batch, refined.rows)) throw RefinementFailure("stale")
            history.notifyManualEdit(session)
            complete += batch.size
            onProgress(complete)
            delay(config.intervalMs.toLong())
        }

        suspend fun process(rows: List<SpeechHistoryRecord>) {
            var start = 0
            while (start < rows.size) {
                val target = rows[start].targetLanguage
                val batch = rows.drop(start).takeWhile { it.targetLanguage == target }
                run(batch)
                start += batch.size
            }
        }
        val size = config.batch.coerceAtLeast(1)
        if (selected == null) history.forEachBatch(session, size, ::process)
        else selected.chunked(size).forEach { process(it) }
    }

    suspend fun restore(session: String) {
        history.forEachBatch(session, 100) { rows ->
            if (!history.apply(rows, rows.map(SpeechHistoryRecord::restore))) throw RefinementFailure("stale")
        }
        history.notifyManualEdit(session)
    }
}
