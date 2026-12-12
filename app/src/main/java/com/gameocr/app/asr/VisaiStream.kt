// Streaming feature and cache layout adapted from VISAI AI's speech_server/stream.py (Apache-2.0).
package com.gameocr.app.asr

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.io.File
import kotlinx.serialization.json.*

internal class VisaiStream private constructor(
    private val ort: NativeSpeechOrt,
    private val frontend: OrtSession,
    private val encoder: OrtSession,
    private val tokenizer: VisaiTokenizer,
    private val blank: Long,
) : NativeSpeechRecognizer {
    private val shape = (encoder.inputInfo.getValue("mel").info as TensorInfo).shape
    private val chunk = shape[1].toInt()
    private val bands = shape[2].toInt()
    private val cache = encoder.inputInfo.filterKeys { it !in setOf("mel", "pos", "n_valid") }
        .mapValues { (_, value) -> value.info as TensorInfo }

    override fun begin(): NativeSpeechTurn = Turn()
    override fun close() = ort.close()

    private inner class Turn : NativeSpeechTurn {
        private var audio = FloatArray(0)
        private var received = 0
        private var sampleOffset = 0
        private var emitted = 0
        private val pending = FloatArray(chunk * bands)
        private var pendingFrames = 0
        private var position = 0L
        private var previous = blank
        private var state: OrtSession.Result? = null
        private val tokens = arrayListOf<Long>()

        override fun accept(samples: FloatArray): String {
            if (samples.isEmpty()) return tokenizer.decode(tokens)
            audio += samples
            received += samples.size
            val ready = if (received >= 256) (received - 256) / 160 + 1 else 0
            if (ready > emitted) readFeatures(ready, last = false)
            return tokenizer.decode(tokens)
        }

        override fun finish(): String {
            if (received > 0 && received / 160 + 1 > emitted) readFeatures(received / 160 + 1, last = true)
            if (pendingFrames > 0) encode(pendingFrames)
            return tokenizer.decode(tokens)
        }

        private fun readFeatures(ready: Int, last: Boolean) {
            val context = maxOf(0, emitted - 2) * 160
            val from = context - sampleOffset
            val until = if (last) audio.size else (ready - 1) * 160 + 256 - sampleOffset
            val samples = audio.copyOfRange(from, until)
            val mel = ort.run(frontend) {
                floats("audio", samples, 1, samples.size.toLong())
                longs("audio_lens", longArrayOf(samples.size.toLong()), 1)
            }.use { it.floats("mel") }
            val discard = emitted - context / 160
            check(mel.size >= (discard + ready - emitted) * bands) { "VISAI front-end produced too few frames." }
            for (frame in discard until discard + ready - emitted) {
                mel.copyInto(pending, pendingFrames * bands, frame * bands, (frame + 1) * bands)
                pendingFrames++
                if (pendingFrames == chunk) encode(chunk)
            }
            emitted = ready
            val keep = maxOf(0, emitted - 2) * 160
            audio = audio.copyOfRange(keep - sampleOffset, audio.size)
            sampleOffset = keep
        }

        private fun encode(valid: Int) {
            if (valid < chunk) pending.fill(0f, valid * bands)
            val before = state
            state = ort.run(encoder) {
                floats("mel", pending, 1, chunk.toLong(), bands.toLong())
                scalar("n_valid", valid.toLong())
                scalar("pos", position)
                for ((name, tensor) in cache) {
                    if (before != null) {
                        borrow(name, before.tensor("new_$name"))
                    } else if (tensor.type == OnnxJavaType.INT64) {
                        scalar(name, 0L)
                    } else {
                        val dims = tensor.shape
                        floats(name, FloatArray(dims.fold(1L, Long::times).toInt()), *dims)
                    }
                }
            }
            before?.close()
            val result = checkNotNull(state)
            val count = result.longs("n_out").single().toInt()
            val ids = result.longs("ctc_ids")
            require(count in 0..ids.size)
            for (i in 0 until count) {
                val id = ids[i]
                if (id != blank && id != previous) tokens.add(id)
                previous = id
            }
            position += count
            pendingFrames = 0
        }

        override fun close() {
            state?.close()
            state = null
        }
    }

    companion object {
        fun open(dir: File): VisaiStream {
            val vocab = visaiVocab(dir)
            val ort = NativeSpeechOrt(reduceWeightCopies = true)
            try {
                return VisaiStream(
                    ort, ort.session(dir, "frontend.fp32.onnx"), ort.session(dir, "encoder_chunk_c5.fp32.onnx"),
                    VisaiTokenizer(File(dir, "tokenizer.model"), vocab.getValue("text0").jsonPrimitive.int),
                    vocab.getValue("blank").jsonPrimitive.long,
                )
            } catch (error: Throwable) {
                ort.closeAfterFailure(error)
                throw error
            }
        }
    }
}

internal fun visaiVocab(directory: File): JsonObject =
    Json.parseToJsonElement(File(directory, "spec.json").readText()).jsonObject.getValue("vocab").jsonObject
