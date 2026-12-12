// Decoder prompt and beam search adapted from VISAI AI's speech_server/runtime.py (Apache-2.0).
package com.gameocr.app.asr

import ai.onnxruntime.OrtSession
import java.io.File
import kotlinx.serialization.json.*

/** Offline Performance decoder. Each live beam owns a next-step result while its children share
 * that result read-only. Cross-attention tensors are shared by all four beams. */
internal class VisaiAttention private constructor(
    private val ort: NativeSpeechOrt,
    private val encoder: OrtSession,
    private val cross: OrtSession,
    private val prefill: OrtSession,
    private val step: OrtSession,
    private val tokenizer: VisaiTokenizer,
    private val prompt: LongArray,
    private val eot: Long,
) : NativeSpeechRecognizer {
    override fun begin(): NativeSpeechTurn = object : NativeSpeechTurn {
        private val samples = FloatArray(30 * 16_000)
        private var filled = 0

        override fun accept(samples: FloatArray): String {
            require(filled + samples.size <= this.samples.size) { "VISAI Performance turn exceeds 30 seconds." }
            samples.copyInto(this.samples, filled)
            filled += samples.size
            return ""
        }

        override fun finish(): String = if (filled == 0) "" else recognize(samples.copyOf(filled))
    }

    override fun close() = ort.close()

    private data class Beam(val tokens: List<Long>, val score: Float, val cache: OrtSession.Result)

    private fun recognize(audio: FloatArray): String {
        val encoded = ort.run(encoder, ENCODER_OUTPUTS) {
            floats("audio", audio, 1, audio.size.toLong())
            longs("audio_lens", longArrayOf(audio.size.toLong()), 1)
        }
        val attention = encoded.use { result ->
            ort.run(cross) {
                borrow("enc", result.tensor("enc"))
                borrow("enc_lens", result.tensor("enc_lens"))
            }
        }
        return attention.use { crossResult -> beamSearch(crossResult) }
    }

    private fun beamSearch(attention: OrtSession.Result): String {
        val crossInputs = cross.outputNames
        val initial = ort.run(prefill) {
            longs("tokens", prompt, 1, prompt.size.toLong())
            for (name in crossInputs) borrow(name, attention.tensor(name))
        }
        var live = try {
            expand(initial, null).also { check(it.isNotEmpty()) { "VISAI decoder returned no initial tokens." } }
        } catch (error: Throwable) {
            initial.closeAfterFailure(error)
            throw error
        }
        val complete = mutableListOf<Beam>()
        try {
            repeat(MAX_TOKENS) { position ->
                live.filterTo(complete) { it.tokens.last() == eot }
                val active = live.filter { it.tokens.last() != eot }
                if (complete.size >= WIDTH || active.isEmpty() || Thread.currentThread().isInterrupted) {
                    return tokenizer.decode((complete.ifEmpty { live }).maxBy { it.score / it.tokens.size }.tokens)
                }
                val current = live.map { it.cache }.toSet()
                val created = mutableListOf<OrtSession.Result>()
                try {
                    val candidates = active.flatMap { beam ->
                        val result = ort.run(step) {
                            longs("tokens", longArrayOf(beam.tokens.last()), 1, 1)
                            longs("pos", longArrayOf(64L + position), 1)
                            for (name in crossInputs) borrow(name, attention.tensor(name))
                            for (name in step.inputNames.filter { it.startsWith("past_") }) {
                                borrow(name, beam.cache.tensor("present_" + name.removePrefix("past_")))
                            }
                        }
                        created.add(result)
                        expand(result, beam)
                    }
                    live = candidates.sortedByDescending { it.score }.take(WIDTH)
                    val retained = live.map { it.cache }.toSet()
                    created.filterNot { it in retained }.forEach { it.close() }
                } catch (error: Throwable) {
                    created.forEach { it.closeAfterFailure(error) }
                    live = emptyList()
                    throw error
                } finally {
                    current.forEach { it.close() }
                }
            }
            return tokenizer.decode((complete.ifEmpty { live }).maxBy { it.score / it.tokens.size }.tokens)
        } finally {
            live.map { it.cache }.toSet().forEach { it.close() }
        }
    }

    private fun expand(result: OrtSession.Result, parent: Beam?): List<Beam> {
        val ids = result.longs("top_ids")
        val scores = result.floats("top_logp")
        return List(minOf(WIDTH, ids.size, scores.size)) { index ->
            Beam(parent?.tokens.orEmpty() + ids[index], (parent?.score ?: 0f) + scores[index], result)
        }
    }

    companion object {
        private const val WIDTH = 4
        private const val MAX_TOKENS = 448
        private val ENCODER_OUTPUTS = setOf("enc", "enc_lens")

        fun open(dir: File, language: String): VisaiAttention {
            val vocab = visaiVocab(dir)
            val ids = vocab.getValue("ids").jsonObject
            val promptNames = listOf("<|sot|>", "<|$language|>", "<|transcribe|>", "<|itn|>", "<|pnc|>",
                "<|notimestamps|>", "<|nospeakerchange|>")
            val prompt = promptNames.mapNotNull { ids[it]?.jsonPrimitive?.long }.toLongArray()
            val ort = NativeSpeechOrt(reduceWeightCopies = true)
            try {
                return VisaiAttention(
                    ort, ort.session(dir, "encoder5.fp32.onnx"), ort.session(dir, "cross_kv3.fp32.onnx"),
                    ort.session(dir, "dec_prefill_topk.fp32.onnx"), ort.session(dir, "dec_lean_topk.fp32.onnx"),
                    VisaiTokenizer(File(dir, "tokenizer.model"), vocab.getValue("text0").jsonPrimitive.int),
                    prompt, vocab.getValue("eot").jsonPrimitive.long,
                )
            } catch (error: Throwable) {
                ort.closeAfterFailure(error)
                throw error
            }
        }
    }
}
