package com.gameocr.app.asr

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Keeps at most one scheduled/in-flight batch. Follow-up work is selected from the durable
 * recent window, so a slow service cannot create an unbounded second queue.
 */
internal class SpeechLiveRefinement(
    private val scope: CoroutineScope,
    private val history: SpeechHistoryStore,
    private val preferences: SpeechRefinementPreferences,
    private val client: SpeechRefinementClient,
    private val metrics: () -> SpeechMetrics?,
    private val commit: suspend (List<SpeechHistoryRecord>, RefinedSpeechBatch, SpeechRefinementSettings) -> Unit,
) {
    private var worker: Job? = null
    private var firstPendingAt = 0L
    private var latestAt = 0L
    private var lastRequestAt = 0L
    private val attempted = mutableSetOf<Long>()
    private var signaledThrough = 0L
    private var sentenceEnded = false
    private var pendingCount = 0

    /** Accessed by the subtitle coordinator while holding its mutex. */
    @Synchronized
    fun available(record: SpeechHistoryRecord, useGlossary: Boolean) {
        val config = preferences.settings()
        if (!config.enabled || !config.automatic || config.model.isBlank() || config.endpoint.isBlank()) return
        val now = SystemClock.elapsedRealtime()
        if (pendingCount++ == 0) firstPendingAt = now
        latestAt = now
        sentenceEnded = SpeechBoundaryPolicy.complete(record.raw, record.pausedAfter)
        signaledThrough = maxOf(signaledThrough, record.sequence)
        if (worker?.isActive == true) return
        worker = scope.launch { run(record.session, record.generation, useGlossary) }
    }

    @Synchronized
    fun cancel() {
        worker?.cancel()
        worker = null
        attempted.clear()
        signaledThrough = 0L
        pendingCount = 0
    }

    private suspend fun run(session: String, generation: Long, useGlossary: Boolean) {
        while (true) {
            val config = preferences.settings()
            if (!config.enabled || !config.automatic) return
            val wait = synchronized(this) {
                if (pendingCount == 0) {
                    worker = null
                    return
                }
                val now = SystemClock.elapsedRealtime()
                val scheduledAt = if (pendingCount >= config.batch || sentenceEnded) now else
                    minOf(latestAt + config.pauseMs, firstPendingAt + config.maxWaitMs)
                maxOf(scheduledAt, lastRequestAt + config.intervalMs) - now
            }
            if (wait > 0) {
                delay(minOf(wait, 150L))
                continue
            }
            val pendingThrough = synchronized(this) {
                val through = signaledThrough
                pendingCount = 0
                through
            }
            val window = try {
                history.before(session, Long.MAX_VALUE, config.window)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                continue
            }
            val tried = synchronized(this) {
                attempted.retainAll(window.mapTo(HashSet()) { it.sequence })
                attempted.toSet()
            }
            val cutoff = System.currentTimeMillis() - config.stableSeconds * 1000L
            val ready = window.filter {
                it.generation == generation && it.sequence !in tried && it.sequence <= pendingThrough &&
                    it.finalizedAtMs >= cutoff && it.state == "done" && !it.stable && it.fast.isNotBlank()
            }
            val editable = ready.takeWhile { it.targetLanguage == ready.first().targetLanguage }.take(config.batch)
            if (editable.isEmpty()) continue
            synchronized(this) {
                if (ready.size > editable.size && pendingCount == 0) {
                    pendingCount = 1
                    firstPendingAt = SystemClock.elapsedRealtime()
                }
                attempted.addAll(editable.map { it.sequence })
                lastRequestAt = SystemClock.elapsedRealtime()
            }
            val context = window.filter { row -> editable.none { it.id == row.id } }
            val start = SystemClock.elapsedRealtime()
            try {
                val response = withTimeoutOrNull(config.timeoutSeconds * 1000L) {
                    client.refine(config, editable, context.filter { it.sequence <= editable.last().sequence },
                        context.filter { it.sequence > editable.last().sequence }, useGlossary)
                } ?: throw RefinementFailure("timeout")
                metrics()?.onRefinement(response.elapsedMs, failure = false, timeout = false, response.tokens)
                commit(editable, response, config)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val kind = (error as? RefinementFailure)?.kind ?: "internal"
                metrics()?.onRefinement(SystemClock.elapsedRealtime() - start, failure = true, timeout = kind == "timeout", tokens = null)
            }
        }
    }
}

/** A short unpunctuated phrase or a trailing connector can wait for context without delaying preview. */
internal object SpeechBoundaryPolicy {
    private val terminal = setOf('.', '?', '!', '。', '？', '！', '…')
    private val latinConnectors = Regex("(?i)(?:^|\\s)(?:and|or|because|but|so|then|that|if)$")
    private val thaiConnectors = listOf("เพราะว่า", "เพราะ", "แล้วก็", "แต่ว่า", "แต่", "ถ้า", "และ", "หรือ", "ซึ่ง", "ที่")

    fun complete(source: String, paused: Boolean): Boolean {
        val text = source.trim().trimEnd('"', '”', '’', ')', ']')
        if (text.isEmpty()) return false
        if (text.last() in terminal) return true
        if (!paused || latinConnectors.containsMatchIn(text) || thaiConnectors.any(text::endsWith)) return false
        return text.count(Char::isLetterOrDigit) >= 20
    }
}
