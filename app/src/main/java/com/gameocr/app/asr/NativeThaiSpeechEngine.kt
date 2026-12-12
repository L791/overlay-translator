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

    private var startAt = 0L
    private var endAt = 0L
    private var decodeMs = 0L
    private var vadMs = 0L

    override fun accept(samples: FloatArray, backlogSamples: Int) =
        acceptCaptured(samples, backlogSamples, SystemClock.elapsedRealtime())

    override fun acceptCaptured(samples: FloatArray, backlogSamples: Int, capturedAt: Long) {
        if (samples.isEmpty()) return
        val audio = AsrVadPolicy.amplify(samples, durations.inputGain)
        val vadStarted = SystemClock.elapsedRealtime()
        vad.acceptWaveform(audio)
        val inSpeech = vad.isSpeechDetected() || turn != null
        var end = false
        while (!vad.empty()) {
            vad.pop()
            end = true
        }
        val cost = SystemClock.elapsedRealtime() - vadStarted
        metrics?.onVad(cost)
        if (inSpeech) {
            vadMs += cost
            if (turn == null) start(capturedAt - audio.size / 16)
            feed(audio, backlogSamples, capturedAt)
        } else {
            lead.append(audio)
        }
        if (end) endTurn(paused = true)
    }

    private fun start(chunkStart: Long) {
        turn = recognizer.begin()
        val preRoll = lead.toArray()
        lead.clear()
        if (preRoll.isNotEmpty()) feed(preRoll, backlogSamples = 0, capturedAt = chunkStart)
    }

    private fun feed(audio: FloatArray, backlogSamples: Int, capturedAt: Long) {
        var offset = 0
        while (offset < audio.size) {
            if (turn == null) turn = recognizer.begin()
            val count = minOf(maxSamples - fed, audio.size - offset)
            if (fed == 0) startAt = capturedAt - (audio.size - offset) / 16
            val now = SystemClock.elapsedRealtime()
            val result = checkNotNull(turn).accept(audio.copyOfRange(offset, offset + count))
            val cost = SystemClock.elapsedRealtime() - now
            decodeMs += cost
            metrics?.onDecode(count, cost, final = false)
            if (backlogSamples < 16_000 && result.isNotBlank() && result != previous) {
                sink(SpeechEvent(id, result.trim(), isFinal = false))
                previous = result
            }
            fed += count
            offset += count
            endAt = capturedAt - (audio.size - offset) / 16
            if (fed == maxSamples) endTurn()
        }
    }

    private fun endTurn(paused: Boolean = false) {
        val active = turn ?: return
        turn = null
        val started = SystemClock.elapsedRealtime()
        val result = active.use { SpeechTextPolicy.clean(it.finish()) }
        val cost = SystemClock.elapsedRealtime() - started
        metrics?.onDecode(fed, cost, final = true)
        if (result.isNotEmpty()) sink(SpeechEvent(id, result, isFinal = true,
            audioTiming = SpeechAudioTiming(startAt, endAt, decodeMs + cost, vadMs, paused)))
        id++
        fed = 0
        decodeMs = 0
        vadMs = 0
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
        decodeMs = 0
        vadMs = 0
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
