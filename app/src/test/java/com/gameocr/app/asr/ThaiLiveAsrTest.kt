package com.gameocr.app.asr

import com.gameocr.app.data.AsrCloudConnections
import com.gameocr.app.data.AsrCloudProvider
import com.gameocr.app.data.AsrEngineKind
import com.gameocr.app.data.AsrLanguage
import com.gameocr.app.data.AsrSegmentDurations
import com.gameocr.app.data.AsrWhisperVariant
import com.gameocr.app.data.OpenAiAsrTransport
import com.gameocr.app.data.Settings
import com.gameocr.app.data.SettingsFieldPolicy
import okhttp3.MultipartBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class ThaiLiveAsrTest {
    @Test fun localHttpWorksWithoutApiKeyAndSendsThaiLanguage() {
        val connection = AsrCloudConnections(openAiBaseUrl = "http://192.168.1.10:8000",
            openAiModel = "large-v3", httpTimeoutSeconds = 60)
        val settings = Settings(asrEngine = AsrEngineKind.PARAFORMER_CLOUD,
            asrCloudProvider = AsrCloudProvider.OPENAI_COMPATIBLE,
            asrCloudConnections = connection, asrLanguage = AsrLanguage.TH)
        assertNull(SpeechStartPolicy.blockReason(settings, null))
        val request = OpenAiAsrProtocol.request(connection, settings.recognitionLanguage(), ByteArray(3200))
        assertEquals("http://192.168.1.10:8000/v1/audio/transcriptions", request.url.toString())
        assertNull(request.header("Authorization"))
        val parts = (request.body as MultipartBody).parts
        val languagePart = parts.single { it.headers?.get("Content-Disposition") == "form-data; name=\"language\"" }
        assertEquals("th", Buffer().also(languagePart.body::writeTo).readUtf8())
        val filePart = parts.single { it.body.contentType()?.toString() == "audio/wav" }
        assertEquals("RIFF", Buffer().also(filePart.body::writeTo).readUtf8(4))
        assertNotNull(SpeechStartPolicy.blockReason(settings.copy(asrCloudConnections =
            connection.copy(openAiTransport = OpenAiAsrTransport.REALTIME_TRANSCRIPTION)), null))
        assertNotEquals(SpeechStartPolicy.engineKey(settings), SpeechStartPolicy.engineKey(settings.copy(
            asrCloudConnections = connection.copy(httpTimeoutSeconds = 30))))
    }

    @Test fun thaiProfilesChangeSegmentationAndVadSensitivity() {
        val live = AsrSegmentDurations.THAI_LIVE
        val accurate = AsrSegmentDurations.THAI_ACCURATE
        assertTrue(live.maxSpeechMs < accurate.maxSpeechMs)
        assertTrue(live.pauseMs < accurate.pauseMs)
        assertEquals(live.vadThreshold, AsrVadPolicy.config(live).sileroVadModelConfig.threshold, 0f)
        assertEquals(0.85f, live.copy(vadThreshold = 9f).normalized().vadThreshold, 0f)
    }

    @Test fun fourNewWhisperVariantsUseThreePinnedAssets() {
        val models = listOf(AsrWhisperVariant.SMALL, AsrWhisperVariant.MEDIUM, AsrWhisperVariant.LARGE_V3, AsrWhisperVariant.TURBO)
            .map { checkNotNull(AsrModelId.forSettings(AsrEngineKind.WHISPER, it)) }
        assertEquals(4, models.toSet().size)
        for (model in models) {
            assertTrue(model.files[0].name.endsWith("-encoder.int8.onnx"))
            assertTrue(model.files[1].name.endsWith("-decoder.int8.onnx"))
            assertTrue(model.files[2].name.endsWith("-tokens.txt"))
        }
    }

    @Test fun customSelectionStaysOnDeviceAndParticipatesInSessionRestart() {
        val original = Settings(asrEngine = AsrEngineKind.WHISPER)
        val custom = original.copy(asrCustomWhisperId = "a-model", asrLanguage = AsrLanguage.TH)
        assertNotEquals(SpeechStartPolicy.engineKey(original), SpeechStartPolicy.engineKey(custom))
        assertNull(custom.copy(asrEngine = AsrEngineKind.SENSE_VOICE).customWhisperId)
        assertFalse(SettingsFieldPolicy.encodePortable(custom).containsKey("asrCustomWhisperId"))
    }

    @Test fun quietAudioGainKeepsSilenceAndCapsPeaks() {
        assertArrayEquals(floatArrayOf(0f, 0f), AsrVadPolicy.amplify(floatArrayOf(0f, 0f), 8), 0f)
        assertArrayEquals(floatArrayOf(0.04f, -0.08f), AsrVadPolicy.amplify(floatArrayOf(0.01f, -0.02f), 4), 0.0001f)
        assertArrayEquals(floatArrayOf(0.5f, -1f), AsrVadPolicy.amplify(floatArrayOf(0.4f, -0.8f), 8), 0.0001f)
    }

    @Test fun thaiFastConformerUsesTheThaiOnlyTransducerRoute() {
        val settings = Settings(asrEngine = AsrEngineKind.TYPHOON_THAI, asrLanguage = AsrLanguage.EN)
        assertEquals(AsrLanguage.TH, settings.recognitionLanguage())
        val model = checkNotNull(AsrModelId.forSettings(settings.asrEngine, settings.asrWhisperVariant))
        assertEquals(AsrModelId.TYPHOON_THAI, model)
        assertEquals(listOf("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt"),
            model.files.map { it.name })
    }

    @Test fun repeatedSubtitlesRequireAFullLongLineAndARecentEndpoint() {
        val phrase = "สวัสดีครับทุกคน"
        assertTrue(SpeechTextPolicy.isNearbyDuplicate(phrase, phrase, 16_000))
        assertFalse(SpeechTextPolicy.isNearbyDuplicate("ครับ", "ครับ", 16_000))
        assertFalse(SpeechTextPolicy.isNearbyDuplicate(phrase, phrase, 40_000))
    }
}
