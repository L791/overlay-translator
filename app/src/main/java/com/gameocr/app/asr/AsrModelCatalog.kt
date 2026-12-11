package com.gameocr.app.asr

import com.gameocr.app.data.AsrEngineKind
import com.gameocr.app.data.AsrWhisperVariant

/**
 * Pinned sherpa-onnx speech models. Sources (verified HTTP 200 and SHA-256 on 2026-10-17):
 * - https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17
 * - https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-bilingual-zh-en-2023-02-20
 * - https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny
 * - https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base
 *
 * URLs use the repository commit, never `main`, so the hashes below cannot drift.
 */
data class AsrModelFile(
    val name: String,
    val bytes: Long,
    val sha256: String,
    val remoteName: String = name,
)

enum class AsrModelId(
    val displayName: String,
    val repo: String,
    val revision: String,
    val files: List<AsrModelFile>,
) {
    SENSE_VOICE(
        displayName = "SenseVoice Small INT8",
        repo = "csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17",
        revision = "2365baeacb507f821a0c8120fcee3d484dba7a07",
        files = listOf(
            AsrModelFile("model.int8.onnx", 239_233_841L, "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51"),
            AsrModelFile("tokens.txt", 315_894L, "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc"),
        ),
    ),

    /** INT8 encoder/joiner with the float decoder, matching the upstream Android example. */
    ZIPFORMER(
        displayName = "Streaming Zipformer INT8",
        repo = "csukuangfj/sherpa-onnx-streaming-zipformer-bilingual-zh-en-2023-02-20",
        revision = "98590b7ed6443e77b714204da2757d75e1a642f4",
        files = listOf(
            AsrModelFile("encoder-epoch-99-avg-1.int8.onnx", 181_895_032L, "8fa764187a261844f859d7143ebaa563af5d10adfece4c18a8f414c88cba2a9b"),
            AsrModelFile("decoder-epoch-99-avg-1.onnx", 13_876_452L, "2e3b5ec371f8899ee6acd829fd753ba45772df57a91bdf37cde3136354e7db7d"),
            AsrModelFile("joiner-epoch-99-avg-1.int8.onnx", 3_228_404L, "1ed689c5ed19dbaa725d9d191bb4822b5f4855a39e1ffd28cbc1f340d25b2ee0"),
            AsrModelFile("tokens.txt", 56_317L, "a8e0e4ec53810e433789b54a5c0134a7eaa2ffca595a6334d54c00da858841d3"),
        ),
    ),
    WHISPER_TINY(
        displayName = "Whisper tiny",
        repo = "csukuangfj/sherpa-onnx-whisper-tiny",
        revision = "65176e2deb88badc814a94058666cadccc29b61c",
        files = listOf(
            AsrModelFile("tiny-encoder.int8.onnx", 12_937_772L, "d24fb083ae3b1041fc24e97971d60e280c9342201fbb67b0ab428a8b4a51a434"),
            AsrModelFile("tiny-decoder.int8.onnx", 89_855_401L, "d2fece8dd42771f1df975c6c0445770d0c292bf7547c2cae04a6c0cc57540925"),
            AsrModelFile("tiny-tokens.txt", 816_730L, "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126"),
        ),
    ),
    WHISPER_BASE(
        displayName = "Whisper base",
        repo = "csukuangfj/sherpa-onnx-whisper-base",
        revision = "bb53ee204431c90d314c1cc08d28d23e5b7927cc",
        files = listOf(
            AsrModelFile("base-encoder.int8.onnx", 29_120_534L, "0b8fb1304b6109976038efff5ace81720e00386f3ff6b54ee8c75291ca0a1e11"),
            AsrModelFile("base-decoder.int8.onnx", 130_672_026L, "9759d217388a01b3a4c7c15533201067b48ae819c4daafc8624e64b9409dc02d"),
            AsrModelFile("base-tokens.txt", 816_730L, "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126"),
        ),
    ),
    WHISPER_SMALL(
        displayName = "Whisper Small INT8",
        repo = "csukuangfj/sherpa-onnx-whisper-small",
        revision = "8f3c18b358db4d1f2fc1eae49d75cd20989e4309",
        files = listOf(
            AsrModelFile("small-encoder.int8.onnx", 112_442_483L, "4cbe7b22fa9026b843b60a68640c747de05bafb1a11b57edc0e66c232d9f33a9"),
            AsrModelFile("small-decoder.int8.onnx", 262_226_114L, "acad50b5c782696e91b55914cc5ab4f756f1532f76e22aa6fc615f39fb69a8ee"),
            AsrModelFile("small-tokens.txt", 816_730L, "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126"),
        ),
    ),
    WHISPER_MEDIUM(
        displayName = "Whisper Medium INT8",
        repo = "csukuangfj/sherpa-onnx-whisper-medium",
        revision = "8c31d28503847560985df21f90e14f0c736e075e",
        files = listOf(
            AsrModelFile("medium-encoder.int8.onnx", 374_196_283L, "1c54582b4d829de0089f6cb63bbbdb3bf7555398bacaf855fbecf1a84dfd193e"),
            AsrModelFile("medium-decoder.int8.onnx", 571_059_257L, "595d00a338a365a7bfa0ca7f296cabc639583bef770ab6130df90f49a6412747"),
            AsrModelFile("medium-tokens.txt", 816_730L, "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126"),
        ),
    ),
    WHISPER_LARGE_V3(
        displayName = "Whisper Large-v3 INT8",
        repo = "csukuangfj/sherpa-onnx-whisper-large-v3",
        revision = "2a6507094dd6020d939d78e3f1834a1d06267fca",
        files = listOf(
            AsrModelFile("large-v3-encoder.int8.onnx", 766_671_985L, "d531cf17248acc43e8c09b472a0877055e770877857a5332fc1304b36534ec85"),
            AsrModelFile("large-v3-decoder.int8.onnx", 1_008_265_203L, "ebc6bfd88e162a46cb3edee8a7e727e1dcbc65cabecb19e2573695e4d495e1af"),
            AsrModelFile("large-v3-tokens.txt", 816_730L, "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126"),
        ),
    ),
    WHISPER_TURBO(
        displayName = "Whisper Large-v3-Turbo INT8",
        repo = "csukuangfj/sherpa-onnx-whisper-turbo",
        revision = "2ca6ff69fc878651b770880507669577ac41c2ff",
        files = listOf(
            AsrModelFile("turbo-encoder.int8.onnx", 674_716_297L, "b02dcdf54f348741e93fe732b67d933c8dcb6735655f710640143081db38878b"),
            AsrModelFile("turbo-decoder.int8.onnx", 361_080_764L, "20accd02388482eb3a46bd615631adfdc85e1eb2c7db9ea3f02a40ffe6b81547"),
            AsrModelFile("turbo-tokens.txt", 816_730L, "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126"),
        ),
    ),
    TYPHOON_THAI(
        displayName = "Typhoon Thai FastConformer INT8",
        repo = "juti-ai/typhoon-asr-realtime-onnx",
        revision = "787f2fc8dc9b1842f0e1d13f4d8ba38c8a220733",
        files = listOf(
            AsrModelFile("encoder.int8.onnx", 131_113_689L, "98fc2356b7c8b472c93d0e24cd2ed38c1170e26d64abbfb469f0fedc23079bd7"),
            AsrModelFile("decoder.int8.onnx", 4_611_223L, "b32cc819a1c888a228c3f26164e094483fc2c3f1db35c67b3469cf5eb72cc397"),
            AsrModelFile("joiner.int8.onnx", 2_067_638L, "4ad2b398fb5f2a0bbf33e2e93b1b0248bc87cae18f551972fe94dbe4e549e885"),
            AsrModelFile("tokens.txt", 35_094L, "233bcf07eb4127b89138f779d532459fdeb9896b81376083e1670dc9f1e61357"),
        ),
    ),
    WHISPER_TYPHOON_TURBO(
        displayName = "Typhoon Whisper Turbo INT8",
        repo = "Guohao2012/mascotai-typhoon-whisper-turbo-onnx",
        revision = "0759d5704efc60f0188e21b141defb14c21a4db3",
        files = listOf(
            AsrModelFile("turbo-encoder.int8.onnx", 674_622_355L, "89ec9b08216baf61838265880c04a0d851e32f77294e630cdb90bb5c223cf50a"),
            AsrModelFile("turbo-decoder.int8.onnx", 361_070_805L, "e4fd0684f1eda9425ae4953478488f73e32031999e02143ef36ef51d31d92e59"),
            AsrModelFile("turbo-tokens.txt", 816_730L, "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126"),
        ),
    ),
    PAXA(
        displayName = "Paxa PoopeyASR INT8",
        repo = "paxalabs/paxa-poopeyasr-50m",
        revision = "8663a4bceb31ca0c7993a786dd1ea7fbb418c220",
        files = listOf(
            AsrModelFile("stream.int8.onnx", 21_302_790L, "588181a6914a7c1aac802a1068f00d8db150c0959edb38fbfe15b0f4019ec35a", remoteName = "onnx/stream.int8.onnx"),
            AsrModelFile("read.int8.onnx", 35_663_421L, "5f7baa8dbaf9a244bd5afb676e9f6ab7a611c6b64c19e959ea6e6751eb94708b", remoteName = "onnx/read.int8.onnx"),
        ),
    ),
    VISAI_STREAM(
        displayName = "VISAI OpenSpeech Streaming",
        repo = "VISAI-AI/visai-openspeech-streaming-flash-preview",
        revision = "93cbdbd9dc1fd3ffa34805691e7292d88af710c7",
        files = listOf(
            AsrModelFile("encoder_chunk_c5.fp32.onnx", 1_054_128_518L, "5216e6cec2fefaac99fd6243f0b122b0d76a7bdb9d8b69073e0165d3ff2ef450"),
            AsrModelFile("frontend.fp32.onnx", 1_147_710L, "ce652eb1c30328b60a1c20381640552dd66f8dae03c2b59b7331f315cbf1e2aa"),
            AsrModelFile("spec.json", 212_593L, "03d1594837955c6272ecdde15e845ee01c788e5077965c354b735856502e1c2f"),
            AsrModelFile("tokenizer.model", 437_113L, "09932f3fff6cd869cc91de5bfb4f76599bff373e22bc1d26fe334a21dba3775f"),
        ),
    ),
    VISAI_PERFORMANCE(
        displayName = "VISAI OpenSpeech Performance",
        repo = "VISAI-AI/visai-openspeech-offline-flash-preview",
        revision = "3305a4c99d3a6d33aa0a28a1faa88b3fd78959f5",
        files = listOf(
            AsrModelFile("encoder5.fp32.onnx", 1_055_311_297L, "1968147fc2b1bb89e7d4e1cb6fed236a36dcccde36814104a5ec8277911fd514"),
            AsrModelFile("cross_kv3.fp32.onnx", 28_375_997L, "2be9d200a3e34daefee02a29148dabb9ea10e6fd6745de46437e091c75b5492d"),
            AsrModelFile("dec_prefill_topk.fp32.onnx", 334_949_078L, "f46af1f219ea55a4b7f7284cfae9f174327ce5e3c594015a79d5072b6fa23537"),
            AsrModelFile("dec_lean_topk.fp32.onnx", 334_897_157L, "8fb822ff5c771cda95683aac03fa10119922fbac101d5abd6861e571b67ba293"),
            AsrModelFile("spec.json", 213_429L, "dbffe1b3eb828259fae4aa581bc51bb5b897a01f63eadbfc13a003c4f6c802f2"),
            AsrModelFile("tokenizer.model", 437_113L, "09932f3fff6cd869cc91de5bfb4f76599bff373e22bc1d26fe334a21dba3775f"),
        ),
    );

    val totalBytes: Long get() = files.sumOf { it.bytes }

    fun officialUrl(file: AsrModelFile): String = "https://huggingface.co/$repo/resolve/$revision/${file.remoteName}"

    fun mirrorUrl(file: AsrModelFile): String = "https://hf-mirror.com/$repo/resolve/$revision/${file.remoteName}"

    companion object {
        /** The on-device model for an engine selection, or null for a cloud engine. */
        fun forSettings(engine: AsrEngineKind, variant: AsrWhisperVariant): AsrModelId? = when (engine) {
            AsrEngineKind.SENSE_VOICE -> SENSE_VOICE
            AsrEngineKind.ZIPFORMER -> ZIPFORMER
            AsrEngineKind.TYPHOON_THAI -> TYPHOON_THAI
            AsrEngineKind.PAXA -> PAXA
            AsrEngineKind.VISAI_STREAM -> VISAI_STREAM
            AsrEngineKind.VISAI_PERFORMANCE -> VISAI_PERFORMANCE
            AsrEngineKind.WHISPER -> when (variant) {
                AsrWhisperVariant.TINY -> WHISPER_TINY
                AsrWhisperVariant.BASE -> WHISPER_BASE
                AsrWhisperVariant.SMALL -> WHISPER_SMALL
                AsrWhisperVariant.MEDIUM -> WHISPER_MEDIUM
                AsrWhisperVariant.LARGE_V3 -> WHISPER_LARGE_V3
                AsrWhisperVariant.TURBO -> WHISPER_TURBO
                AsrWhisperVariant.TYPHOON_TURBO -> WHISPER_TYPHOON_TURBO
            }
            AsrEngineKind.PARAFORMER_CLOUD -> null
        }
    }
}

/** Bundled with the app (sherpa-onnx `asr-models` release asset), so it is never downloaded. */
internal object AsrVadModel {
    const val ASSET_PATH = "asr/silero_vad.onnx"
}
