package com.gameocr.app.asr

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaRecorder
import android.net.Uri
import android.os.SystemClock
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal object AsrTrialAudio {
    private const val RATE = 16_000
    private const val FILE_SECONDS = 60
    const val MIC_SECONDS = 30

    @SuppressLint("MissingPermission")
    suspend fun record(keepRecording: () -> Boolean): FloatArray = withContext(Dispatchers.IO) {
        val channel = AudioFormat.CHANNEL_IN_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minimum = AudioRecord.getMinBufferSize(RATE, channel, encoding)
        check(minimum > 0) { "16 kHz microphone recording is unavailable." }
        val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, channel, encoding, maxOf(minimum, 6400))
        try {
            check(recorder.state == AudioRecord.STATE_INITIALIZED) { "Microphone initialization failed." }
            recorder.startRecording()
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "The microphone is busy." }
            val pcm = FloatArray(RATE * MIC_SECONDS)
            val chunk = ShortArray(1600)
            var count = 0
            while (keepRecording() && count < pcm.size) {
                coroutineContext.ensureActive()
                val read = recorder.read(chunk, 0, minOf(chunk.size, pcm.size - count))
                check(read > 0) { "Microphone read failed ($read)." }
                for (index in 0 until read) pcm[count++] = chunk[index] / 32768f
            }
            pcm.copyOf(count)
        } finally {
            try { if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop() }
            finally { recorder.release() }
        }
    }

    suspend fun decode(context: Context, uri: Uri): FloatArray {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("The file contains no supported audio track.")
            val format = extractor.getTrackFormat(track)
            extractor.selectTrack(track)
            if (format.containsKey(MediaFormat.KEY_DURATION)) {
                require(format.getLong(MediaFormat.KEY_DURATION) <= FILE_SECONDS * 1_000_000L) { "Choose a clip of at most 60 seconds." }
            }
            val mime = checkNotNull(format.getString(MediaFormat.KEY_MIME))
            // Raw PCM WAV is also common and need not have a MediaCodec decoder on the device.
            return if (mime == MediaFormat.MIMETYPE_AUDIO_RAW) decodeRaw(extractor, format) else {
                val codec = MediaCodec.createDecoderByType(mime)
                try {
                    codec.configure(format, null, null, 0)
                    codec.start()
                    decodeCompressed(codec, extractor, format)
                } finally { codec.release() }
            }
        } finally {
            extractor.release()
        }
    }

    private suspend fun decodeRaw(extractor: MediaExtractor, format: MediaFormat): FloatArray {
        val pcm = MonoBuffer(format)
        val buffer = java.nio.ByteBuffer.allocate(1_048_576)
        while (true) {
            coroutineContext.ensureActive()
            buffer.clear()
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) break
            require(size <= buffer.capacity()) { "The WAV frame is too large." }
            buffer.position(0)
            buffer.limit(size)
            pcm.append(buffer)
            if (!extractor.advance()) break
        }
        return pcm.resample()
    }

    private suspend fun decodeCompressed(codec: MediaCodec, extractor: MediaExtractor, format: MediaFormat): FloatArray {
        var pcm = MonoBuffer(format)
        var inputDone = false
        var outputDone = false
        var lastOutput = SystemClock.elapsedRealtime()
        val info = MediaCodec.BufferInfo()
        while (!outputDone) {
            coroutineContext.ensureActive()
            check(SystemClock.elapsedRealtime() - lastOutput < 8000) { "The Android audio decoder stopped producing output." }
            if (!inputDone) {
                val index = codec.dequeueInputBuffer(10_000)
                if (index >= 0) {
                    val input = checkNotNull(codec.getInputBuffer(index))
                    val size = extractor.readSampleData(input, 0)
                    if (size < 0) {
                        codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            when (val index = codec.dequeueOutputBuffer(info, 10_000)) {
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    check(pcm.empty) { "Audio changes format mid-file. Export a fixed-rate WAV." }
                    pcm = MonoBuffer(codec.outputFormat)
                }
                in 0..Int.MAX_VALUE -> {
                    try {
                        lastOutput = SystemClock.elapsedRealtime()
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            val output = checkNotNull(codec.getOutputBuffer(index))
                            output.position(info.offset)
                            output.limit(info.offset + info.size)
                            pcm.append(output)
                        }
                        outputDone = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    } finally { codec.releaseOutputBuffer(index, false) }
                }
            }
        }
        return pcm.resample()
    }

    private class MonoBuffer(format: MediaFormat) {
        private val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        private val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        private val encoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
            format.getInteger(MediaFormat.KEY_PCM_ENCODING)
        } else AudioFormat.ENCODING_PCM_16BIT

        init {
            require(rate in 8000..192_000 && channels in 1..8) { "Unsupported sample rate or channel count." }
            require(encoding in listOf(AudioFormat.ENCODING_PCM_16BIT, AudioFormat.ENCODING_PCM_FLOAT)) {
                "Unsupported PCM format. Export 16-bit WAV or AAC."
            }
        }

        private var pcm = FloatArray(minOf(rate, RATE))
        private var frames = 0
        val empty get() = frames == 0

        fun append(buffer: java.nio.ByteBuffer) {
            buffer.order(ByteOrder.LITTLE_ENDIAN)
            val stride = (if (encoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2) * channels
            check(buffer.remaining() % stride == 0) { "The decoded PCM frame is incomplete." }
            val end = frames + buffer.remaining() / stride
            require(end <= FILE_SECONDS * rate) { "Choose a clip of at most 60 seconds." }
            if (end > pcm.size) pcm = pcm.copyOf(maxOf(end, minOf(pcm.size * 2, FILE_SECONDS * rate)))
            while (frames < end) {
                var sum = 0f
                repeat(channels) {
                    sum += if (encoding == AudioFormat.ENCODING_PCM_FLOAT) buffer.float else buffer.short / 32768f
                }
                pcm[frames++] = (sum / channels).takeIf(Float::isFinite)?.coerceIn(-1f, 1f) ?: 0f
            }
        }

        fun resample(): FloatArray {
            val count = (frames.toDouble() * RATE / rate).roundToInt()
            if (count == 0) return FloatArray(0)
            val ratio = rate.toDouble() / RATE
            return FloatArray(count) { index ->
                val position = index * ratio
                val left = position.toInt().coerceAtMost(frames - 1)
                val right = (left + 1).coerceAtMost(frames - 1)
                if (ratio <= 1) {
                    val fraction = (position - left).toFloat()
                    pcm[left] * (1f - fraction) + pcm[right] * fraction
                } else {
                    // Average the source interval for downsampling instead of discarding samples.
                    val end = minOf(position + ratio, frames.toDouble())
                    var total = 0.0
                    var offset = position
                    while (offset < end) {
                        val next = minOf(offset.toInt() + 1.0, end)
                        total += pcm[offset.toInt()] * (next - offset)
                        offset = next
                    }
                    (total / (end - position)).toFloat()
                }
            }
        }
    }
}
