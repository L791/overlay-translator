package com.gameocr.app.asr

import com.gameocr.app.data.AsrEngineKind
import com.gameocr.app.data.AsrLanguage
import com.gameocr.app.data.AsrSegmentationPolicy
import com.gameocr.app.data.AsrSegmentationProfile
import com.gameocr.app.data.Settings
import org.junit.Assert.*
import org.junit.Test

class NativeThaiAsrTest {
    @Test fun eachLocalArchitectureSelectsItsDistinctManifestAndPreservesTheTranslator() {
        val fallback = Settings()
        val pairs = listOf(
            AsrEngineKind.PAXA to AsrModelId.PAXA,
            AsrEngineKind.VISAI_STREAM to AsrModelId.VISAI_STREAM,
            AsrEngineKind.VISAI_PERFORMANCE to AsrModelId.VISAI_PERFORMANCE,
        )
        for ((engine, model) in pairs) {
            val current = fallback.copy(asrEngine = engine)
            assertEquals(model, AsrModelId.forSettings(current.asrEngine, current.asrWhisperVariant))
            assertEquals(AsrSegmentationProfile.ON_DEVICE, AsrSegmentationPolicy.profile(current))
            assertEquals(fallback.translatorEngine, current.translatorEngine)
            assertNull(SpeechStartPolicy.blockReason(current, true))
        }
    }

    @Test fun paxaPinnedDownloadPathAndLocalImportNameAreIndependent() {
        val paxa = AsrModelId.PAXA
        assertEquals(listOf("stream.int8.onnx", "read.int8.onnx"), paxa.files.map { it.name })
        for (asset in paxa.files) {
            assertEquals("onnx/${asset.name}", asset.remoteName)
            assertTrue(paxa.officialUrl(asset).endsWith(asset.remoteName))
        }
        assertEquals(AsrLanguage.AUTO, Settings(asrEngine = AsrEngineKind.PAXA, asrLanguage = AsrLanguage.TH).recognitionLanguage())
    }

    @Test fun paxaSilenceProducesFiniteMelFloor() {
        val audio = FloatArray(16000)
        val row = PaxaMel.row(audio, audio.size, 0, end = false)
        assertEquals(128, row.size)
        for (value in row) assertEquals(-10f, value, 0.00001f)
    }
}
