// Adapted from Paxa PoopeyASR's examples/onnx_transcribe.py, Apache-2.0.
// Copyright 2026 Paxa Labs. Kotlin port for the Android ONNX runtime.
package com.gameocr.app.asr

import ai.onnxruntime.OrtSession
import java.io.File
import kotlinx.serialization.json.*

/** Paxa PoopeyASR by Paxa Labs. Frame-at-a-time cache and syllable-rate reader from the INT8 export. */
internal class PaxaStream private constructor(
    private val ort: NativeSpeechOrt,
    private val step: OrtSession,
    private val reader: OrtSession,
    private val chars: List<String>,
    private val frames: Int,
    private val width: Int,
    private val layers: Int,
) : NativeSpeechRecognizer {
    override fun begin(): NativeSpeechTurn = Turn()
    override fun close() = ort.close()

    private inner class Turn : NativeSpeechTurn {
        private val pcm = FloatArray(30 * 16_000)
        private var size = 0
        private val mel = ArrayList<FloatArray>()
        private var peak = -1e9f
        private var chunk = 0
        private var cache = FloatArray(0)
        private var columns = IntArray(0)
        private val front = ArrayList<FloatArray>()
        private val state = ArrayList<FloatArray>()
        private val boundaries = ArrayList<Boolean>()
        private var previousToken = 0L
        private val text = StringBuilder()

        override fun accept(samples: FloatArray): String {
            require(size + samples.size <= pcm.size) { "Paxa turn is limited to 30 seconds." }
            samples.copyInto(pcm, size)
            size += samples.size
            while (true) {
                val upper = (chunk + 1) * frames
                if ((2 * upper + 1) * PaxaMel.HOP + 200 > size || (2 * upper + 2) * PaxaMel.HOP > size) break
                advance(upper, null)
            }
            return text.toString()
        }

        override fun finish(): String {
            val count = size / PaxaMel.HOP
            if (count < 2) return text.toString()
            val end = (count + 1) / 2
            val chunks = (end + frames - 1) / frames
            while (chunk < chunks) {
                advance(minOf((chunk + 1) * frames, end), end.takeIf { chunk == chunks - 1 })
            }
            return text.toString()
        }

        private fun advance(upper: Int, audioEnd: Int?) {
            val last = audioEnd != null
            val lower = maxOf(0, (chunk - 1) * frames)
            val melFrom = maxOf(0, 2 * lower - 4)
            val melUntil = if (last) minOf(size / PaxaMel.HOP, 2 * upper + 2) else 2 * upper + 2
            while (mel.size < melUntil) {
                val row = PaxaMel.row(pcm, size, mel.size, last)
                peak = maxOf(peak, row.max())
                mel.add(row)
            }
            val melRows = maxOf(melUntil, 2 * (upper + 1)) - melFrom
            val features = FloatArray(melRows * PaxaMel.BINS)
            for (row in melFrom until melUntil) {
                for (band in 0 until PaxaMel.BINS) {
                    features[(row - melFrom) * PaxaMel.BINS + band] = (maxOf(mel[row][band], peak - 8f) + 4f) / 4f
                }
            }
            val query = upper - lower
            val keys = columns.size + query
            val mask = ByteArray(query * keys) { k ->
                val q = (lower + k / keys) / frames
                val index = k % keys
                val frame = lower + index - columns.size
                val key = if (index < columns.size) columns[index] else frame / frames
                if (q - key <= LOOKBACK && (audioEnd == null || frame < audioEnd)) 1 else 0
            }
            val frontFrom = maxOf(0, lower - 30)
            val context = FloatArray((lower - frontFrom) * width)
            for (row in frontFrom until lower) front[row].copyInto(context, (row - frontFrom) * width)
            val priorState = state.lastOrNull().takeIf { chunk >= 2 } ?: FloatArray(0)
            ort.run(step) {
                floats("features", features, melRows.toLong(), PaxaMel.BINS.toLong())
                scalar("skip", (lower - melFrom / 2).toLong())
                scalar("limit", audioEnd?.let { (it - melFrom / 2).toLong() } ?: Long.MAX_VALUE)
                floats("past_front", context, (lower - frontFrom).toLong(), width.toLong())
                floats("past_cache", cache, layers.toLong(), columns.size.toLong(), width.toLong())
                bools("mask", mask, query.toLong(), keys.toLong())
                floats("prev_state", priorState, (priorState.size / width).toLong(), width.toLong())
            }.use { result ->
                val projection = result.floats("front")
                val nextCache = result.floats("cache")
                val current = result.floats("states")
                val cut = result.floats("cut")
                check(projection.size == query * width && current.size == query * width)
                val commit = (chunk * frames - lower).coerceIn(0, query)
                while (front.size > lower) front.removeAt(front.lastIndex)
                for (row in 0 until query) front.add(projection.copyOfRange(row * width, (row + 1) * width))
                for (row in 0 until commit) state.add(current.copyOfRange(row * width, (row + 1) * width))
                updateCache(nextCache, query, commit)
                val boundaryFrom = maxOf(0, (chunk - 1) * frames - 1)
                while (boundaries.size > boundaryFrom) boundaries.removeAt(boundaries.lastIndex)
                for (row in 0 until cut.size / 2) {
                    boundaries.add(cut[row * 2 + 1] > 0f && (last || row < cut.size / 2 - 1))
                }
                decodeSyllables(current, commit, audioEnd ?: upper, last)
            }
            chunk++
        }

        private fun updateCache(next: FloatArray, query: Int, commit: Int) {
            val old = columns.size
            val first = columns.indexOfFirst { it >= chunk - LOOKBACK }.let { if (it < 0) old else it }
            val keep = old - first
            val updated = FloatArray(layers * (keep + commit) * width)
            for (layer in 0 until layers) {
                val output = layer * (keep + commit) * width
                cache.copyInto(updated, output, (layer * old + first) * width, (layer + 1) * old * width)
                next.copyInto(updated, output + keep * width, layer * query * width, (layer * query + commit) * width)
            }
            columns = columns.copyOfRange(first, old) + IntArray(commit) { chunk - 1 }
            cache = updated
        }

        private fun decodeSyllables(current: FloatArray, commit: Int, end: Int, last: Boolean) {
            val ends = (0 until minOf(end, boundaries.size)).filter { boundaries[it] }
                .ifEmpty { if (last && end > 0) listOf(end - 1) else emptyList() }
            val available = if (last) ends.size else ends.count { it + 1 < end }
            val first = if (chunk >= 1) ends.count { it + 1 < (chunk - 1) * frames } else 0
            val stop = if (last) available else if (chunk >= 1) ends.count { it + 1 < chunk * frames } else 0
            if (stop <= first) return
            val contextStart = maxOf(0, first - 8)
            val frameStart = if (contextStart == 0) 0 else ends[contextStart - 1] + 1
            val frameEnd = if (last) end else ends[available - 1] + 1
            val input = FloatArray((frameEnd - frameStart) * width)
            val segments = LongArray(frameEnd - frameStart)
            var syllable = contextStart
            for (frame in frameStart until frameEnd) {
                val dest = (frame - frameStart) * width
                if (frame < state.size) {
                    state[frame].copyInto(input, dest)
                } else {
                    val from = (frame - state.size + commit) * width
                    current.copyInto(input, dest, from, from + width)
                }
                while (syllable < available - 1 && frame > ends[syllable]) syllable++
                segments[frame - frameStart] = (syllable - contextStart).toLong()
            }
            ort.run(reader) {
                floats("states", input, segments.size.toLong(), width.toLong())
                longs("segments", segments, segments.size.toLong())
            }.use { result ->
                val scores = result.floats("logits")
                val slots = result.longs("slots")
                check(scores.size == slots.size * chars.size)
                for (place in slots.indices) {
                    if (slots[place] !in (first - contextStart).toLong() until (stop - contextStart).toLong()) continue
                    val offset = place * chars.size
                    var best = 0
                    for (i in 1 until chars.size) if (scores[offset + i] > scores[offset + best]) best = i
                    if (best > 1 && best.toLong() != previousToken) text.append(chars[best])
                    previousToken = best.toLong()
                }
            }
        }
    }

    companion object {
        private const val LOOKBACK = 12

        fun open(dir: File): PaxaStream {
            val ort = NativeSpeechOrt()
            try {
                val step = ort.session(dir, "stream.int8.onnx", int8 = true)
                val reader = ort.session(dir, "read.int8.onnx", int8 = true)
                val cfg = Json.parseToJsonElement(checkNotNull(step.metadata.customMetadata["config"])).jsonObject
                fun number(name: String) = cfg.getValue(name).jsonPrimitive.int
                val chars = cfg.getValue("chars").jsonArray
                    .map { it.jsonPrimitive.content }
                require(chars.size == number("nch") + 1) { "Paxa alphabet differs from the graph vocabulary." }
                return PaxaStream(ort, step, reader, chars, number("chunk_ms") / 20, number("df"), number("lf"))
            } catch (error: Throwable) {
                ort.close()
                throw error
            }
        }
    }
}
