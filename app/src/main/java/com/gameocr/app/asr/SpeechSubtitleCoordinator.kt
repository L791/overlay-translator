package com.gameocr.app.asr

import android.os.SystemClock
import com.gameocr.app.R
import com.gameocr.app.data.AsrDisplayPolicy
import com.gameocr.app.data.Settings
import com.gameocr.app.data.resolveOpenAiProvider
import com.gameocr.app.data.LogRepository
import com.gameocr.app.translate.DialogueTranslationContextPolicy
import com.gameocr.app.translate.Translator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.Locale
import timber.log.Timber

/**
 * Turns speech events into records for the existing floating window and translates each
 * finished record as its own request. When the context mode allows it, the request also carries
 * the previous segments as read-only context ([SpeechTranslationContextPolicy]).
 *
 * Events are applied strictly in arrival order through one inbox. Every final segment gets its
 * own translation task; tasks start in arrival order on [MAX_CONCURRENT_TRANSLATIONS] workers,
 * and a new segment never replaces or cancels an older one. A translation that finishes late is
 * applied to its own record by id, so display order never changes. Only a generation boundary
 * (pause, resume, stop) cancels unfinished work from before it, and results from earlier
 * generations are rejected.
 */
internal class SpeechSubtitleCoordinator(
    private val scope: CoroutineScope,
    private val translator: Translator,
    private val settings: suspend () -> Settings,
    private val currentGeneration: () -> Long,
    private val metrics: () -> SpeechMetrics?,
    /** Receives the complete record list, oldest first; the caller renders it on the main thread. */
    private val render: (List<SpeechDisplayRecord>) -> Unit,
    private val userMessage: (Int) -> String,
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
    private val logRepository: LogRepository? = null,
    private val archive: SpeechHistoryStore? = null,
    refinementPreferences: SpeechRefinementPreferences? = null,
    refinementClient: SpeechRefinementClient? = null,
) {
    private class Task(val record: SpeechRecord, val enqueuedAt: Long, val stored: SpeechHistoryRecord?) {
        var canceled = false
        var job: Job? = null
    }

    private val lock = Mutex()
    private val transcript = SpeechTranscript()
    /** Survives pause and resume, which continue the same conversation; cleared by [reset]. */
    private val history = SpeechTranslationHistory()
    /** Pending and running translations by record id; independent of what is displayed. */
    private val tasks = LinkedHashMap<Long, Task>()
    private val inbox = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val queue = Channel<Task>(Channel.UNLIMITED)
    private var maxRecords = AsrDisplayPolicy.DEFAULT_RECORDS
    private var renderJob: Job? = null
    private var dirty = false
    private var activeSession = UUID.randomUUID().toString()
    private var startedAt: Long? = null
    private val acceptedSegments = linkedSetOf<Long>()
    private var lastOpenAt = 0L
    private var diskPending = 0
    private var scheduledThrough = 0L
    private val refined = linkedMapOf<Long, SpeechHistoryRecord>()
    private val preferences = refinementPreferences
    private val refinement = if (archive != null && refinementPreferences != null && refinementClient != null) {
        SpeechLiveRefinement(scope, archive, refinementPreferences, refinementClient, metrics, ::commitRefinement)
    } else null
    private val loggedProviderResults = linkedMapOf<Long, SpeechRecord>()

    init {
        scope.launch { for (action in inbox) lock.withLock { action() } }
        if (archive != null) scope.launch { archive.manualEdits.collect { session ->
            post {
                if (session == activeSession && transcript.all.isNotEmpty()) guardedStorage {
                    val sequences = transcript.all.map { it.id }
                    archive.between(session, sequences.min(), sequences.max()).forEach {
                        if (it.refined == null) refined.remove(it.sequence) else refined[it.sequence] = it
                    }
                    scheduleRender()
                }
            }
        } }
        repeat(MAX_CONCURRENT_TRANSLATIONS) {
            scope.launch { for (task in queue) run(task) }
        }
    }

    fun setMaxRecords(value: Int) = post {
        maxRecords = AsrDisplayPolicy.clampRecords(value)
        scheduleRender()
    }

    fun onEvent(generation: Long, event: SpeechEvent) {
        if (generation != currentGeneration()) return
        val receivedAt = clock()
        post { onSpeechEvent(generation, event, receivedAt) }
    }

    private suspend fun onSpeechEvent(generation: Long, event: SpeechEvent, receivedAt: Long) {
        if (generation != currentGeneration()) {
            if (event.isFinal && event.text.isNotBlank() && !event.providerTranslationFailed) {
                val sequence = transcript.reserveId()
                val raw = makeHistory(sequence, generation, event, receivedAt, historySettings())
                write(raw.copy(state = "canceled", fast = event.providerTranslation.orEmpty()))
            }
            return
        }
        if (event.providerTranslation != null) {
            transcript.onProviderResult(generation, event)
            val record = transcript.all.lastOrNull { it.generation == generation && it.segmentId == event.segmentId }
            if (record != null && record.state in setOf(SpeechRecordState.DONE, SpeechRecordState.FAILED) &&
                loggedProviderResults[record.id] != record) {
                loggedProviderResults[record.id] = record
                while (loggedProviderResults.size > 256) loggedProviderResults.remove(loggedProviderResults.keys.first())
                if (event.isFinal && record.source.isNotBlank() && archive != null) {
                    write(makeHistory(record.id, generation, event, receivedAt, historySettings()).copy(
                        fast = record.translation, state = record.state.name.lowercase(Locale.ROOT),
                        fastModel = "ASR/S2TT", sourceLanguage = "auto",
                    ))
                }
                logRepository?.info(LogRepository.Category.SPEECH, userMessage(R.string.asr_log_result) + record.source)
                if (record.state == SpeechRecordState.FAILED) {
                    logRepository?.error(LogRepository.Category.TRANSLATE, userMessage(R.string.asr_log_translation_failed))
                } else {
                    logRepository?.pair(LogRepository.Category.TRANSLATE, record.source, record.translation)
                }
            }
        } else if (event.isFinal) {
            if (event.text.isBlank()) {
                transcript.discardPartial(generation, event.segmentId)
                scheduleRender()
                return
            }
            if (!acceptedSegments.add(event.segmentId)) return
            if (acceptedSegments.size > 256) acceptedSegments.remove(acceptedSegments.first())
            logRepository?.info(LogRepository.Category.SPEECH, userMessage(R.string.asr_log_result) + event.text)
            val row = transcript.onFinal(generation, event.segmentId, event.text)
            val stored = if (archive == null) null else makeHistory(row.id, generation, event, receivedAt, historySettings())
            lastOpenAt = 0L
            val saved = stored != null && write(stored)
            history.add(row.id, row.source)
            if (saved && (diskPending > 0 || tasks.size >= MAX_MEMORY_TASKS)) {
                diskPending++
                metrics()?.onTranslationQueued(tasks.size + diskPending)
                refill(generation)
            } else {
                enqueue(row, receivedAt, stored, advanceSpool = saved || diskPending == 0)
            }
        } else {
            if (event.segmentId in acceptedSegments) return
            if (lastOpenAt == 0L || transcript.all.lastOrNull()?.segmentId != event.segmentId) lastOpenAt = receivedAt
            transcript.onPartial(generation, event.segmentId, event.text)
        }
        scheduleRender()
    }

    /**
     * Called when the controller starts a new generation. Drops the unfinished utterance, cancels
     * every translation from before, and keeps finished history visible.
     */
    fun onGenerationChanged() = post {
        cancelTasks()
        refinement?.cancel()
        guardedStorage { archive?.cancelPending(activeSession, currentGeneration()) }
        acceptedSegments.clear()
        lastOpenAt = 0
        if (startedAt == null) startedAt = clock()
        loggedProviderResults.clear()
        transcript.closeGeneration()
        scheduleRender()
    }

    /** Clears all speech records and work; the caller owns window visibility. */
    fun reset() = post {
        cancelTasks()
        refinement?.cancel()
        guardedStorage { archive?.cancelPending(activeSession, null) }
        activeSession = UUID.randomUUID().toString()
        startedAt = null
        acceptedSegments.clear()
        lastOpenAt = 0
        refined.clear()
        loggedProviderResults.clear()
        transcript.clear()
        history.clear()
        renderJob?.cancel()
        renderJob = null
        dirty = false
    }

    /** Runs [action] under [lock], after everything posted before it. */
    private fun post(action: suspend () -> Unit) {
        inbox.trySend(action)
    }

    /** Called under [lock]. */
    private fun cancelTasks() {
        if (tasks.isNotEmpty()) Timber.i("[asr] canceled %d unfinished translations", tasks.size)
        tasks.values.forEach { task ->
            task.canceled = true
            task.job?.cancel()
        }
        tasks.clear()
        while (queue.tryReceive().isSuccess) { /* Canceled before a worker picked them up. */ }
        diskPending = 0
        scheduledThrough = 0L
        metrics()?.onTranslationQueued(0)
    }

    fun refreshAppearance() = post {
        if (preferences?.settings()?.let { it.enabled && it.automatic } == false) refinement?.cancel()
        if (transcript.all.isNotEmpty()) scheduleRender()
    }

    /** Called under [lock]. Newer items cannot overtake items spooled to disk. */
    private suspend fun refill(generation: Long) {
        val store = archive ?: return
        val room = MAX_MEMORY_TASKS - tasks.size
        if (diskPending == 0 || room <= 0 || generation != currentGeneration()) return
        guardedStorage {
            for (row in store.pending(activeSession, generation, scheduledThrough, room)) {
                val record = SpeechRecord(row.sequence, generation, -1, row.raw, "", SpeechRecordState.QUEUED)
                val enqueuedAt = clock() - (System.currentTimeMillis() - row.finalizedAtMs).coerceAtLeast(0)
                diskPending--
                enqueue(record, enqueuedAt, row)
            }
        }
    }

    private fun enqueue(record: SpeechRecord, enqueuedAt: Long, stored: SpeechHistoryRecord?, advanceSpool: Boolean = true) {
        val task = Task(record, enqueuedAt, stored)
        tasks[record.id] = task
        if (advanceSpool) scheduledThrough = maxOf(scheduledThrough, record.id)
        queue.trySend(task)
        metrics()?.onTranslationQueued(tasks.size + diskPending)
    }

    private suspend fun historySettings(): Settings = try {
        settings()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        Settings()
    }

    private fun makeHistory(sequence: Long, generation: Long, event: SpeechEvent, now: Long, current: Settings): SpeechHistoryRecord {
        val timing = event.audioTiming
        val zero = startedAt ?: (timing?.startedAt ?: now).also { startedAt = it }
        val start = ((timing?.startedAt ?: lastOpenAt.takeIf { it > 0 } ?: now) - zero).coerceAtLeast(0)
        val end = ((timing?.endedAt ?: now) - zero).coerceAtLeast(start + 1)
        return SpeechHistoryRecord(activeSession, sequence, generation, start, end, event.text,
            audioTimeMeasured = timing != null, finalizedAtMs = System.currentTimeMillis(),
            recognitionModel = current.asrEngine.name, recognitionMs = timing?.recognitionMs, vadMs = timing?.vadMs,
            pausedAfter = timing?.endedAtPause == true, sourceLanguage = current.sourceLang, targetLanguage = current.targetLang)
    }

    private suspend fun guardedStorage(action: suspend () -> Unit): Boolean = try {
        action()
        true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        Timber.w("[asr] speech history write or read failed")
        false
    }

    private suspend fun write(record: SpeechHistoryRecord) = guardedStorage { archive?.write(record) }

    private suspend fun commitRefinement(expected: List<SpeechHistoryRecord>, response: RefinedSpeechBatch,
        config: SpeechRefinementSettings) = lock.withLock {
        val store = archive ?: return@withLock
        val cutoff = System.currentTimeMillis() - config.stableSeconds * 1000L
        if (preferences?.settings() != config || expected.any {
                it.session != activeSession || it.generation != currentGeneration() || it.finalizedAtMs < cutoff
            }) return@withLock
        if (store.apply(expected, response.rows)) {
            response.rows.forEach { refined[it.sequence] = it }
            while (refined.size > MAX_MEMORY_TASKS * 3) refined.remove(refined.keys.first())
            metrics()?.onRefined(response.rows.size, response.rows.count { it.suggestedSource != null })
            scheduleRender()
        }
    }

    /** One worker step; the translation runs as a child so a boundary can cancel just it. */
    private suspend fun run(task: Task) = coroutineScope {
        val job = launch { translate(task) }
        lock.withLock {
            if (task.canceled) job.cancel() else task.job = job
        }
    }

    private suspend fun translate(task: Task) {
        val record = task.record
        val startedAt = clock()
        var failed = false
        var canceled = false
        var firstAt: Long? = null
        var latest = ""
        var activeSettings: Settings? = null
        try {
            if (!update(record, "", SpeechRecordState.TRANSLATING)) return
            val current = settings()
            val language = SpeechInputLanguage.resolve(record.source, current.recognitionLanguage(), current.sourceLang)
            val snapshot = if (current.sourceLang == language) current else current.copy(sourceLang = language)
            activeSettings = snapshot
            val request = if (SpeechTranslationContextPolicy.enabled(snapshot)) {
                val turns = lock.withLock {
                    history.before(record.id, DialogueTranslationContextPolicy.contextKey(current))
                }
                SpeechTranslationContextPolicy.contextualize(snapshot, record.source, turns)
            } else snapshot
            val translated = withTimeoutOrNull(request.apiTimeoutSeconds.coerceIn(3, 180) * 1000L) {
                translator.translateStream(record.source, request).collect { partial ->
                    if (partial.isBlank() || latest == partial) return@collect
                    latest = partial
                    if (firstAt == null) {
                        firstAt = clock()
                        val capturedGap = task.stored?.takeIf { it.audioTimeMeasured }
                            ?.let { (startedAtFor(it.endMs) ?: task.enqueuedAt) }
                            ?: task.enqueuedAt
                        metrics()?.onFirstSubtitle(checkNotNull(firstAt) - capturedGap)
                    }
                    update(record, partial, SpeechRecordState.TRANSLATING)
                }
                latest
            }
            if (translated == null) {
                metrics()?.onTimeout()
                throw IllegalStateException("speech_translation_timeout")
            }
            if (translated.isBlank()) throw IllegalStateException("speech_translation_empty")
            if (update(record, translated, SpeechRecordState.DONE)) {
                logRepository?.pair(LogRepository.Category.TRANSLATE, record.source, translated, elapsedMs = clock() - startedAt)
            }
        } catch (cancelled: CancellationException) {
            canceled = true
            throw cancelled
        } catch (_: Exception) {
            failed = true
            Timber.w("[asr] translation failed record=%d", record.id)
            if (update(record, latest, SpeechRecordState.FAILED)) {
                logRepository?.error(LogRepository.Category.TRANSLATE, userMessage(R.string.asr_log_translation_failed))
            }
        } finally {
            if (!canceled) {
                val finishedAt = clock()
                withContext(NonCancellable) {
                    val pending = lock.withLock {
                        tasks.remove(record.id)
                        val stored = task.stored
                        if (stored != null && stored.session == activeSession && record.generation == currentGeneration() && !task.canceled) {
                            val model = activeSettings?.resolveOpenAiProvider()?.let {
                                when (it.translatorEngine) {
                                    com.gameocr.app.data.TranslatorEngine.OPENAI -> it.model
                                    else -> it.localModelId ?: it.translatorEngine.name
                                }
                            }.orEmpty()
                            val complete = stored.copy(fast = latest, state = if (failed) "failed" else "done",
                                fastModel = model, fastMs = finishedAt - startedAt, queueMs = startedAt - task.enqueuedAt,
                                firstTextMs = firstAt?.minus(task.enqueuedAt),
                                sourceLanguage = activeSettings?.sourceLang ?: stored.sourceLanguage,
                                targetLanguage = activeSettings?.targetLang ?: stored.targetLanguage)
                            if (write(complete) && !failed) refinement?.available(complete, activeSettings?.translationGlossaryEnabled == true)
                        }
                        refill(record.generation)
                        tasks.size + diskPending
                    }
                    metrics()?.onTranslation(startedAt - task.enqueuedAt, finishedAt - startedAt, failed, pending)
                }
            }
        }
    }

    private suspend fun startedAtFor(offset: Long): Long? = lock.withLock { startedAt?.plus(offset) }

    /** Applies a translation to its record. Returns false when its generation has ended. */
    private suspend fun update(record: SpeechRecord, translation: String, state: SpeechRecordState): Boolean =
        lock.withLock {
            if (record.generation != currentGeneration()) return@withLock false
            if (state == SpeechRecordState.DONE) history.complete(record.id, translation)
            // The record may have scrolled out of the display limit; its task still completes.
            if (transcript.applyTranslation(record.id, translation, state)) scheduleRender()
            true
        }

    /** Called under [lock]. Coalesces bursts of updates into at most one render per interval. */
    private fun scheduleRender() {
        dirty = true
        if (renderJob?.isActive == true) return
        renderJob = scope.launch {
            while (true) {
                val records = lock.withLock {
                    if (!dirty) return@launch
                    dirty = false
                    transcript.trim(maxRecords)
                    applyRefinement(transcript.display())
                }
                render(records)
                delay(RENDER_INTERVAL_MS)
            }
        }
    }

    private fun applyRefinement(records: List<SpeechDisplayRecord>): List<SpeechDisplayRecord> {
        val config = preferences?.settings() ?: return records
        val visible = records.mapNotNull { refined[it.id] }.associateBy { it.id }
        return records.mapNotNull { record ->
            val row = refined[record.id] ?: return@mapNotNull record
            val group = row.mergedIds.takeIf { ids ->
                ids.isNotEmpty() && ids.all { visible[it]?.mergedIds == ids }
            }
            if (group != null && group.first() != row.id && config.displayMode != SpeechTextMode.SOURCE) return@mapNotNull null
            val original = if (group != null && config.displayMode != SpeechTextMode.SOURCE) {
                group.mapNotNull { id -> visible[id]?.raw }.joinToString("\n")
            } else record.source
            val text = (row.mergedTranslation?.takeIf { group != null } ?: row.displayText)
            val marker = if (config.showRefined) "✓ " else ""
            record.copy(source = original, translation = marker + text)
        }
    }

    private companion object {
        /** Two overlap network latency; a local model serializes them internally anyway. */
        const val MAX_CONCURRENT_TRANSLATIONS = 2
        const val MAX_MEMORY_TASKS = 32
        const val RENDER_INTERVAL_MS = 100L
    }
}
