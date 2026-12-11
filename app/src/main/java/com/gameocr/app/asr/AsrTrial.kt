package com.gameocr.app.asr

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import com.gameocr.app.data.AsrCloudProvider
import com.gameocr.app.data.AsrLanguage
import com.gameocr.app.data.AsrSegmentationPolicy
import com.gameocr.app.data.OpenAiAsrTransport
import com.gameocr.app.data.Settings
import com.gameocr.app.translate.RoutingTranslator
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Response

class AsrTrial @Inject internal constructor(
    @ApplicationContext private val context: Context,
    private val installer: AsrModelInstaller,
    private val models: CustomWhisperModels,
    private val httpClient: OkHttpClient,
    private val hintResolver: AsrHintResolver,
    private val translator: RoutingTranslator,
) {
    internal enum class Stage { LOADING, RECOGNIZING, TRANSLATING }

    internal data class Result(
        val original: String,
        val translated: String?,
        val translationError: String?,
        val loadMs: Long,
        val recognitionMs: Long,
        val translationMs: Long,
        val totalMs: Long,
    )

    internal suspend fun read(uri: Uri): FloatArray = withContext(Dispatchers.IO) { AsrTrialAudio.decode(context, uri) }

    internal suspend fun testConnection(settings: Settings) {
        require(settings.asrCloudConnections.openAiModel.isNotBlank()) { "Enter an ASR model name." }
        transcribe(
            OpenAiAsrProtocol.client(httpClient, settings.asrCloudConnections),
            settings, ByteArray(32_000), AsrRecognitionHints(),
        )
    }

    internal suspend fun run(
        settings: Settings,
        samples: FloatArray,
        onStage: suspend (Stage) -> Unit,
    ): Result {
        require(samples.isNotEmpty()) { "The input contains no audio." }
        require(!settings.asrEngine.isCloud || (
            settings.asrCloudProvider == AsrCloudProvider.OPENAI_COMPATIBLE &&
                settings.asrCloudConnections.openAiTransport == OpenAiAsrTransport.HTTP_TRANSCRIPTION
        )) { "The test supports local ASR and OpenAI-compatible HTTP transcription." }
        val durations = checkNotNull(AsrSegmentationPolicy.durations(settings))
        val started = SystemClock.elapsedRealtime()
        val text = arrayListOf<String>()
        var loadMs: Long
        var recognitionMs: Long
        onStage(Stage.LOADING)
        if (settings.asrEngine.isCloud) {
            require(settings.asrCloudConnections.openAiModel.isNotBlank()) { "Enter an ASR model name." }
            val client = OpenAiAsrProtocol.client(httpClient, settings.asrCloudConnections)
            val hints = hintResolver.resolve(settings)
            val recognitionStart = SystemClock.elapsedRealtime()
            loadMs = recognitionStart - started
            onStage(Stage.RECOGNIZING)
            val chunks = withContext(Dispatchers.Default) {
                HttpSileroSegmenter(context.assets, durations).use { segmenter ->
                    buildList {
                        for (offset in samples.indices step CHUNK_SAMPLES) {
                            coroutineContext.ensureActive()
                            addAll(segmenter.accept(samples.copyOfRange(offset, minOf(offset + CHUNK_SAMPLES, samples.size))))
                        }
                        addAll(segmenter.finish())
                    }
                }
            }
            for (chunk in chunks) transcribe(client, settings, chunk, hints).takeIf(String::isNotBlank)?.let(text::add)
            recognitionMs = SystemClock.elapsedRealtime() - recognitionStart
        } else {
            val times = withContext(Dispatchers.Default) {
                models.createLocal(settings, installer, { if (it.isFinal) text.add(it.text) }, null, durations).use { engine ->
                    val recognitionStart = SystemClock.elapsedRealtime()
                    onStage(Stage.RECOGNIZING)
                    for (offset in samples.indices step CHUNK_SAMPLES) {
                        coroutineContext.ensureActive()
                        engine.accept(samples.copyOfRange(offset, minOf(offset + CHUNK_SAMPLES, samples.size)), backlogSamples = CHUNK_SAMPLES)
                    }
                    engine.finish()
                    recognitionStart - started to SystemClock.elapsedRealtime() - recognitionStart
                }
            }
            loadMs = times.first
            recognitionMs = times.second
        }
        val original = text.joinToString("\n")
        if (original.isBlank()) return Result("", null, null, loadMs, recognitionMs, 0, SystemClock.elapsedRealtime() - started)
        onStage(Stage.TRANSLATING)
        val translateStart = SystemClock.elapsedRealtime()
        val language = settings.recognitionLanguage()
        val sourceLang = if (language == AsrLanguage.AUTO) "auto" else language.code
        var failure: String? = null
        val translated = try {
            translator.translate(original, settings.copy(sourceLang = sourceLang, targetLang = "zh-CN"))
                .also { if (it.isNullOrBlank()) failure = "The translation engine returned no text." }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            failure = error.javaClass.simpleName
            null
        }
        val now = SystemClock.elapsedRealtime()
        return Result(original, translated, failure, loadMs, recognitionMs, now - translateStart, now - started)
    }

    private suspend fun transcribe(client: OkHttpClient, settings: Settings, pcm: ByteArray, hints: AsrRecognitionHints): String {
        val request = OpenAiAsrProtocol.request(settings.asrCloudConnections, settings.recognitionLanguage(), pcm, hints)
        return suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, error: IOException) {
                    continuation.resumeWith(kotlin.Result.failure(error))
                }

                override fun onResponse(call: Call, response: Response) {
                    val decoded = runCatching {
                        response.use {
                            if (!it.isSuccessful) throw IOException("ASR server returned HTTP ${it.code}.")
                            OpenAiAsrProtocol.transcript(it.body)
                        }
                    }
                    continuation.resumeWith(decoded)
                }
            })
        }
    }

    private companion object { const val CHUNK_SAMPLES = 1600 }
}
