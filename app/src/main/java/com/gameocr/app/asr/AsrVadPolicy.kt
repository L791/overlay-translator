package com.gameocr.app.asr

import com.gameocr.app.data.AsrSegmentDurations
import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlin.math.abs

/** sherpa-onnx v1.13.8 kotlin-api/Vad.kt and OnlineRecognizer.kt (verified HTTP 200). */
internal object AsrVadPolicy {
    fun config(durations: AsrSegmentDurations): VadModelConfig = durations.normalized().let {
        VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = AsrVadModel.ASSET_PATH,
                threshold = it.vadThreshold,
                minSilenceDuration = it.pauseMs / 1000f,
                minSpeechDuration = 0.25f,
                windowSize = 512,
                maxSpeechDuration = it.maxSpeechMs / 1000f,
            ),
            sampleRate = 16000, numThreads = 1, provider = "cpu",
        )
    }

    fun streamingConfig(durations: AsrSegmentDurations): EndpointConfig = durations.normalized().let {
        EndpointConfig(
            // No-token silence remains a cleanup rule, independent of recognized-speech endpointing.
            rule1 = EndpointRule(false, 2.4f, 0f),
            rule2 = EndpointRule(true, it.pauseMs / 1000f, 0f),
            rule3 = EndpointRule(false, 0f, it.maxSpeechMs / 1000f),
        )
    }

    /** Boost quiet input without clipping. Zero stays zero, and loud blocks need no boost. */
    fun amplify(samples: FloatArray, gain: Int): FloatArray {
        if (gain <= 1 || samples.isEmpty()) return samples
        val peak = samples.maxOf { abs(it) }
        if (peak <= 0f || peak >= 1f) return samples
        val multiplier = minOf(gain.toFloat(), 1f / peak)
        return FloatArray(samples.size) { samples[it] * multiplier }
    }

    fun openBufferSamples(durations: AsrSegmentDurations): Int =
        (durations.normalized().maxSpeechMs + 1000) * 16
}
