package com.gameocr.app.asr

import android.content.Context
import com.gameocr.app.data.SettingsSecretCipher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
internal data class SpeechRefinementSettings(
    val enabled: Boolean = false,
    val automatic: Boolean = true,
    val endpoint: String = "",
    val model: String = "",
    val window: Int = 15,
    val batch: Int = 4,
    val pauseMs: Int = 650,
    val maxWaitMs: Int = 2200,
    val intervalMs: Int = 2500,
    val stableSeconds: Int = 40,
    val timeoutSeconds: Int = 18,
    val maxTokens: Int = 1100,
    val maxConcurrent: Int = 1,
    val correctSource: Boolean = false,
    val displayMode: SpeechTextMode? = null,
    val showRefined: Boolean = false,
    val holdSeconds: Int = 0,
) {
    fun validated() = copy(
        endpoint = endpoint.trim().take(2048), model = model.trim().take(128),
        window = window.coerceIn(4, 30), batch = batch.coerceIn(1, minOf(window.coerceIn(4, 30), 8)),
        pauseMs = pauseMs.coerceIn(100, 3000), maxWaitMs = maxWaitMs.coerceIn(pauseMs.coerceIn(100, 3000), 8000),
        intervalMs = intervalMs.coerceIn(1000, 30000), stableSeconds = stableSeconds.coerceIn(8, 180),
        holdSeconds = holdSeconds.coerceIn(0, 120), maxConcurrent = maxConcurrent.coerceIn(1, 2),
        timeoutSeconds = timeoutSeconds.coerceIn(3, 60), maxTokens = maxTokens.coerceIn(256, 4096),
    )
}

@Singleton
internal class SpeechRefinementPreferences @Inject constructor(
    @ApplicationContext context: Context,
    private val cipher: SettingsSecretCipher,
) {
    private val prefs = context.getSharedPreferences("speech_refinement", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    val changes = MutableStateFlow(0L)
    @Volatile private var cached: SpeechRefinementSettings? = null

    fun settings(): SpeechRefinementSettings = cached ?: synchronized(this) {
        cached ?: (prefs.getString("settings", null)?.let {
            runCatching { json.decodeFromString<SpeechRefinementSettings>(it).validated() }.getOrNull()
        } ?: SpeechRefinementSettings()).also { cached = it }
    }

    suspend fun key() = withContext(Dispatchers.IO) {
        prefs.getString("key", null)?.let(cipher::decrypt).orEmpty()
    }

    suspend fun save(settings: SpeechRefinementSettings, key: String) = withContext(Dispatchers.IO) {
        val normalized = settings.validated()
        synchronized(this@SpeechRefinementPreferences) {
            val oldKey = prefs.getString("key", null)
            val encrypted = when {
                key.isBlank() -> null
                oldKey != null && runCatching { cipher.decrypt(oldKey) }.getOrNull() == key -> oldKey
                else -> cipher.encrypt(key)
            }
            check(prefs.edit().putString("settings", json.encodeToString(normalized)).putString("key", encrypted).commit())
            cached = normalized
            changes.value++
        }
    }
}
