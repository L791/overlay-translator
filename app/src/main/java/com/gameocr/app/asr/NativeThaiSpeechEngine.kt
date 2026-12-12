package com.gameocr.app.asr

import android.content.res.AssetManager
import android.os.SystemClock
import com.gameocr.app.data.AsrSegmentDurations
import com.k2fsa.sherpa.onnx.Vad

/** Silero controls utterance boundaries, while the two streaming recognizers process audio as
 * it arrives. Each turn is capped before feeding it, independent of the VAD's soft duration. */
internal class NativeThaiSpeechEngine private constructor(
    private val recognizer: NativeSpeechRecognizer,
    private val vad: Vad,
    private val durations: AsrSegmentDurations,
    private val sink: (SpeechEvent) -> Unit,
    private val metrics: SpeechMetrics?,
) : SpeechEngine {
    private val maxSamples = durations.maxSpeechMs * 16
    private val lead = SampleBuffer(maxSamples = 6_400)
    private var turn: NativeSpeechTurn? = null
    private var closed = false
    private var id = 0L
    private var fed = 0
    private var previous = ""

    override fun accept(samples: FloatArray, backlogSamples: Int) {
        if (samples.isEmpty()) return
        val audio = AsrVadPolicy.amplify(samples, durations.inputGain)
        vad.acceptWaveform(audio)
        if (vad.isSpeechDetected() || turn != null) {
            if (turn == null) start()
            feed(audio, backlogSamples)
        } else {
            lead.append(audio)
        }
        var end = false
        while (!vad.empty()) {
            vad.pop()
            end = true
        }
        if (end) endTurn()
    }

    private fun start() {
        turn = recognizer.begin()
        val preRoll = lead.toArray()
        lead.clear()
        if (preRoll.isNotEmpty()) feed(preRoll, backlogSamples = 0)
    }

    private fun feed(audio: FloatArray, backlogSamples: Int) {
        var offset = 0
        while (offset < audio.size) {
            if (turn == null) turn = recognizer.begin()
            val count = minOf(maxSamples - fed, audio.size - offset)
            val now = SystemClock.elapsedRealtime()
            val result = checkNotNull(turn).accept(audio.copyOfRange(offset, offset + count))
            metrics?.onDecode(count, SystemClock.elapsedRealtime() - now, final = false)
            if (backlogSamples < 16_000 && result.isNotBlank() && result != previous) {
                sink(SpeechEvent(id, result.trim(), isFinal = false))
                previous = result
            }
            fed += count
            offset += count
            if (fed == maxSamples) endTurn()
        }
    }

    private fun endTurn() {
        val active = turn ?: return
        turn = null
        val started = SystemClock.elapsedRealtime()
        val result = active.use { SpeechTextPolicy.clean(it.finish()) }
        metrics?.onDecode(fed, SystemClock.elapsedRealtime() - started, final = true)
        if (result.isNotEmpty()) sink(SpeechEvent(id, result, isFinal = true))
        id++
        fed = 0
        previous = ""
        lead.clear()
    }

    override fun finish() = endTurn()

    override fun reset() {
        turn?.close()
        turn = null
        vad.reset()
        lead.clear()
        fed = 0
        previous = ""
        id++
    }

    override fun close() {
        if (closed) return
        closed = true
        val active = turn
        turn = null
        lead.clear()
        try {
            active?.close()
        } finally {
            try { vad.release() } finally { recognizer.close() }
        }
    }

    companion object {
        fun open(
            assets: AssetManager,
            durations: AsrSegmentDurations,
            sink: (SpeechEvent) -> Unit,
            metrics: SpeechMetrics?,
            create: () -> NativeSpeechRecognizer,
        ): SpeechEngine {
            val vad = Vad(assetManager = assets, config = AsrVadPolicy.config(durations))
            return try {
                NativeThaiSpeechEngine(create(), vad, durations.normalized(), sink, metrics)
            } catch (error: Throwable) {
                vad.release()
                throw error
            }
        }
    }
}
