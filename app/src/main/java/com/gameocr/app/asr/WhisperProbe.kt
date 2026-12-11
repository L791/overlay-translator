package com.gameocr.app.asr

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import com.gameocr.app.data.AsrLanguage
import java.io.File
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** An invalid native model can terminate sherpa. Validate in a separate process before installing it. */
internal object WhisperProbe {
    const val PROCESS_SUFFIX = ":asr_probe"
    const val DIRECTORY = "directory"
    const val LANGUAGES = "languages"
    const val FAILURE = "failure"

    suspend fun validate(context: Context, directory: File): List<String> = withContext(Dispatchers.Main) {
        withTimeoutOrNull(180_000) {
            var bound = false
            lateinit var connection: ServiceConnection
            try {
                suspendCancellableCoroutine { result ->
                    val response = Messenger(Handler(Looper.getMainLooper()) { message ->
                        if (result.isActive) {
                            val failure = message.data.getString(FAILURE)
                            if (failure != null) result.resumeWithException(IllegalArgumentException(failure))
                            else result.resume(message.data.getStringArrayList(LANGUAGES).orEmpty())
                        }
                        true
                    })
                    connection = object : ServiceConnection {
                        private fun failed() {
                            if (result.isActive) result.resumeWithException(
                                IllegalArgumentException("sherpa-onnx could not load or decode this encoder/decoder pair."),
                            )
                        }

                        override fun onServiceConnected(name: ComponentName, service: IBinder) {
                            try {
                                Messenger(service).send(Message.obtain().apply {
                                    replyTo = response
                                    data.putString(DIRECTORY, directory.absolutePath)
                                })
                            } catch (_: android.os.RemoteException) { failed() }
                        }

                        override fun onServiceDisconnected(name: ComponentName) = failed()
                        override fun onBindingDied(name: ComponentName) = failed()
                        override fun onNullBinding(name: ComponentName) = failed()
                    }
                    bound = context.bindService(Intent(context, WhisperProbeService::class.java), connection, Context.BIND_AUTO_CREATE)
                    if (!bound) result.resumeWithException(IllegalStateException("Cannot start the model compatibility check."))
                }
            } finally {
                if (bound) context.unbindService(connection)
            }
        } ?: error("Model compatibility check exceeded three minutes.")
    }
}

class WhisperProbeService : Service() {
    private val executor = Executors.newSingleThreadExecutor()
    private val receiver = Messenger(Handler(Looper.getMainLooper()) { request ->
        val path = request.data.getString(WhisperProbe.DIRECTORY)
        val reply = request.replyTo
        if (path != null && reply != null) executor.execute {
            val report = Bundle()
            try {
                val files = WhisperFiles.fromDirectory(File(path))
                val languages = readMetadata(files)
                require("th" in languages) { "The encoder does not declare Thai. Import multilingual Whisper, including Thai." }
                val recognizer = SpeechEngineFactory.whisperRecognizer(files, AsrLanguage.TH)
                try {
                    val stream = recognizer.createStream()
                    try {
                        stream.acceptWaveform(FloatArray(16_000), 16_000)
                        recognizer.decode(stream)
                        recognizer.getResult(stream)
                    } finally { stream.release() }
                } finally { recognizer.release() }
                report.putStringArrayList(WhisperProbe.LANGUAGES, ArrayList(languages))
            } catch (error: Exception) {
                report.putString(WhisperProbe.FAILURE, (error.message ?: error.javaClass.simpleName).take(480))
            }
            runCatching { reply.send(Message.obtain().apply { data = report }) }
        }
        true
    })

    override fun onBind(intent: Intent): IBinder = receiver.binder

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    private fun readMetadata(files: WhisperFiles): List<String> {
        val ort = OrtEnvironment.getEnvironment()
        return OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(1)
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT)
            val languages = ort.createSession(files.encoder.absolutePath, options).use { session ->
                val metadata = session.metadata.customMetadata
                require(metadata["n_mels"]?.toIntOrNull() in listOf(80, 128) &&
                    metadata["is_multilingual"] == "1" && session.numInputs == 1L && session.numOutputs == 2L) {
                    "Encoder is missing sherpa multilingual Whisper metadata or has unexpected inputs/outputs."
                }
                metadata["all_language_codes"].orEmpty().split(',').map(String::trim)
                    .filter { it.matches(Regex("[a-z]{2,3}")) }.distinct().sorted()
            }
            ort.createSession(files.decoder.absolutePath, options).use { session ->
                require(session.numInputs == 6L && session.numOutputs in 3L..4L && "logits" in session.outputNames) {
                    "Decoder does not match the sherpa Whisper ONNX input/output signature."
                }
            }
            languages
        }
    }
}
