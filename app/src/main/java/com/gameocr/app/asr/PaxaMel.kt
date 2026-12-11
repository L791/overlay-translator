// Adapted from Paxa PoopeyASR's examples/onnx_transcribe.py, Apache-2.0.
// Copyright 2026 Paxa Labs. Kotlin port for the Android ONNX runtime.
package com.gameocr.app.asr

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.sin

/** 25 ms periodic Hann, 10 ms hop, Slaney filter bank and running log-mel peak. */
internal object PaxaMel {
    const val HOP = 160
    const val BINS = 128
    private const val FFT = 400
    private const val SPECTRUM = FFT / 2 + 1
    private val window = FloatArray(FFT) { (0.5 - 0.5 * cos(2 * PI * it / FFT)).toFloat() }
    private val cosine = Array(SPECTRUM) { bin -> FloatArray(FFT) { cos(2 * PI * bin * it / FFT).toFloat() } }
    private val sine = Array(SPECTRUM) { bin -> FloatArray(FFT) { sin(2 * PI * bin * it / FFT).toFloat() } }
    private val filters = Array(BINS) { mel ->
        val logStep = ln(6.4) / 27
        val maxMel = 15 + ln(8.0) / logStep
        fun hz(b: Int): Double {
            val value = b * maxMel / (BINS + 1)
            return if (value < 15) value * 200 / 3 else 1000 * exp(logStep * (value - 15))
        }
        val a = hz(mel)
        val b = hz(mel + 1)
        val c = hz(mel + 2)
        FloatArray(SPECTRUM) { bin ->
            val f = bin * 40.0
            (minOf((f - a) / (b - a), (c - f) / (c - b)).coerceAtLeast(0.0) * 2 / (c - a)).toFloat()
        }
    }
    private val nonZero = filters.map { weights -> weights.indices.filter { weights[it] > 0 }.toIntArray() }

    fun row(samples: FloatArray, length: Int, index: Int, end: Boolean): FloatArray {
        val paddedLength = if (end) ((length + 15_999) / 16_000) * 16_000 else length
        val t = index * HOP - FFT / 2
        val signal = FloatArray(FFT) { i ->
            val frame = t + i
            val reflected = if (frame < 0) -frame else if (frame >= paddedLength) 2 * paddedLength - 2 - frame else frame
            (if (reflected in 0 until length) samples[reflected] else 0f) * window[i]
        }
        val power = FloatArray(SPECTRUM) { k ->
            var re = 0f
            var im = 0f
            val cos = cosine[k]
            val sin = sine[k]
            for (i in 0 until FFT) {
                re += signal[i] * cos[i]
                im += signal[i] * sin[i]
            }
            re * re + im * im
        }
        return FloatArray(BINS) { mel ->
            var sum = 0f
            for (bin in nonZero[mel]) sum += power[bin] * filters[mel][bin]
            log10(sum.coerceAtLeast(1e-10f))
        }
    }
}
