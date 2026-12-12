package com.gameocr.app.asr

import com.gameocr.app.data.AsrLanguage
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.StringWriter
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient
import okhttp3.Request

class SpeechRefinementTest {
    private val thai = record(1, "เขาอยู่ในกล่อง", "他在盒子里")
    private val mixed = record(2, "ตอนถ่าย scene นี้", "在拍摄这一幕时")
    private val english = record(3, "I could not stop laughing.", "我笑个不停。")

    @Test fun outOfOrderResponseMatchesIdsAndRetainsEveryOriginal() {
        val result = apply(listOf(mixed, thai), listOf(thai, mixed), correct = true)
        assertEquals(listOf(thai.id, mixed.id), result.map { it.id })
        assertEquals(listOf(thai.raw, mixed.raw), result.map { it.raw })
        assertEquals(listOf(thai.fast, mixed.fast), result.map { it.fast })
        assertEquals("เขาอยู่ในกอง", result.first().suggestedSource)
        assertEquals("在拍这一场戏时", result.last().refined)
        assertEquals(1L, result.first().revision)
    }

    @Test fun malformedOmittedDuplicateOrExtraneousIdsRejectEntireResponse() {
        assertThrows(SerializationException::class.java) {
            SpeechRefinementProtocol.apply("not JSON", listOf(thai), "test", 10, false)
        }
        listOf(listOf(thai), listOf(thai, thai), listOf(thai, english)).forEach { result ->
            assertThrows(IllegalArgumentException::class.java) { apply(result, listOf(thai, mixed)) }
        }
    }

    @Test fun disabledAndUncertainCorrectionsNeverReplaceRawText() {
        assertNull(apply(listOf(thai), listOf(thai)).single().suggestedSource)
        val uncertain = refine(thai).copy(uncertain = true)
        val result = SpeechRefinementProtocol.apply(Json.encodeToString(RefinementResponse(listOf(uncertain), emptyList())),
            listOf(thai), "test", 12, true).single()
        assertTrue(result.uncertain)
        assertNull(result.suggestedSource)
        assertEquals(thai.raw, result.raw)
    }

    @Test fun mergeRequiresConsecutiveOrderedEditableIdsAndSameGeneration() {
        val group = RefinementMerge(listOf(thai.id, mixed.id), "他拍这场戏时在剧组。")
        val result = apply(listOf(thai, mixed, english), listOf(thai, mixed, english), merges = listOf(group))
        assertEquals(group.ids, result[0].mergedIds)
        assertEquals(group.translation, result[1].mergedTranslation)
        assertTrue(result[2].mergedIds.isEmpty())
        for (ids in listOf(listOf(thai.id, english.id), group.ids.reversed(), listOf(thai.id, "read-only"))) {
            assertThrows(IllegalArgumentException::class.java) {
                apply(listOf(thai, mixed, english), listOf(thai, mixed, english), merges = listOf(group.copy(ids = ids)))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            apply(listOf(thai, mixed, english), listOf(thai, mixed.copy(generation = 2), english), merges = listOf(group))
        }
    }

    @Test fun exportersStreamOrderedCuesAndJsonPreservesFastAndRaw() {
        val result = apply(listOf(thai, mixed), listOf(thai, mixed), true,
            listOf(RefinementMerge(listOf(thai.id, mixed.id), "他拍这场戏时在剧组。")))
        val srt = export(result, SpeechExportFormat.SRT, SpeechTextMode.BILINGUAL)
        assertTrue(srt.startsWith("1\n00:00:01,000 --> 00:00:02,600"))
        assertTrue(srt.contains(thai.raw) && srt.contains(mixed.raw))
        assertTrue(srt.contains("他拍这场戏时在剧组。"))
        val vtt = export(result, SpeechExportFormat.VTT, SpeechTextMode.TRANSLATION)
        assertTrue(vtt.startsWith("WEBVTT\n\n00:00:01.000"))
        assertFalse(vtt.contains(thai.raw))
        val source = export(result, SpeechExportFormat.TXT, SpeechTextMode.SOURCE)
        assertTrue(source.contains(thai.raw))
        assertFalse(source.contains("剧组"))
        val json = export(result, SpeechExportFormat.JSON, SpeechTextMode.BILINGUAL)
        assertFalse(export(result, SpeechExportFormat.JSON, SpeechTextMode.TRANSLATION).contains(thai.raw))
        assertFalse(export(result, SpeechExportFormat.JSON, SpeechTextMode.SOURCE).contains(thai.fast))
        val rows = Json.decodeFromString<List<SpeechHistoryRecord>>(json)
        assertEquals(result, rows)
        assertEquals(thai.fast, rows.first().restore().displayText)
        assertEquals(thai.raw, rows.first().restore().raw)
        assertNull(rows.first().restore().suggestedSource)
    }

    @Test fun textLanguageAndPausePolicyHandleThaiEnglishMixedAndFragments() {
        assertEquals("th", SpeechInputLanguage.resolve(thai.raw, AsrLanguage.TH, "auto"))
        assertEquals("en", SpeechInputLanguage.resolve(english.raw, AsrLanguage.TH, "th"))
        assertEquals("auto", SpeechInputLanguage.resolve(mixed.raw, AsrLanguage.TH, "th"))
        assertEquals("ja", SpeechInputLanguage.resolve("こんにちは", AsrLanguage.AUTO, "ja"))
        assertFalse(SpeechBoundaryPolicy.complete("เขาบอกว่าเพราะ", paused = true))
        assertFalse(SpeechBoundaryPolicy.complete("I was laughing because", paused = true))
        assertFalse(SpeechBoundaryPolicy.complete("ตอนถ่าย", paused = true))
        assertTrue(SpeechBoundaryPolicy.complete(english.raw, paused = false))
        assertTrue(SpeechBoundaryPolicy.complete("พี่เขาชวนคุยเรื่องถ่ายละครกันทั้งวัน", paused = true))
    }

    @Test fun realHttpFailureAndTimeoutLeaveTransportUsable() = runBlocking {
        val server = ServerSocket().apply { bind(InetSocketAddress("127.0.0.1", 0)) }
        val threads = java.util.concurrent.Executors.newFixedThreadPool(3)
        threads.submit {
            while (!server.isClosed) {
                val connection = try {
                    server.accept()
                } catch (_: java.io.IOException) {
                    break
                }
                threads.submit {
                    connection.use {
                        try {
                            it.soTimeout = 2_000
                            val reader = it.getInputStream().bufferedReader(Charsets.US_ASCII)
                            val path = reader.readLine()?.split(' ')?.getOrNull(1) ?: return@submit
                            while (!reader.readLine().isNullOrEmpty()) { /* Request headers. */ }
                            if (path == "/slow") Thread.sleep(500)
                            val bytes = if (path == "/large") ByteArray(400_000) else "payload".toByteArray()
                            val status = if (path == "/failure") "503 Service Unavailable" else "200 OK"
                            val output = it.getOutputStream()
                            output.write("HTTP/1.1 $status\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                                .toByteArray(Charsets.US_ASCII))
                            output.write(bytes)
                            output.flush()
                        } catch (_: java.io.IOException) {
                            // A deadline or cancellation can close the test connection.
                        }
                    }
                }
            }
        }
        val client = OkHttpClient.Builder().retryOnConnectionFailure(false).callTimeout(5, TimeUnit.SECONDS).build()
        fun call(path: String) = client.newCall(Request.Builder().url("http://127.0.0.1:${server.localPort}/$path").build())
        try {
            val slow = call("slow")
            slow.timeout().timeout(80, TimeUnit.MILLISECONDS)
            try {
                readSpeechRefinementBody(slow)
                error("Expected deadline")
            } catch (expected: RefinementFailure) {
                assertEquals("timeout", expected.kind)
            }
            for ((path, kind) in listOf("failure" to "http_503", "large" to "response_size")) {
                try {
                    readSpeechRefinementBody(call(path))
                    error("Expected $kind")
                } catch (expected: RefinementFailure) {
                    assertEquals(kind, expected.kind)
                }
            }
            val canceled = call("slow")
            val running = async { readSpeechRefinementBody(canceled) }
            delay(20)
            running.cancelAndJoin()
            assertTrue(canceled.isCanceled())
            assertEquals("payload", readSpeechRefinementBody(call("ok")))
        } finally {
            server.close()
            threads.shutdownNow()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    private fun record(sequence: Long, text: String, fast: String) =
        SpeechHistoryRecord("session", sequence, 1, sequence * 1000, sequence * 1000 + 600, text,
            finalizedAtMs = 1, fast = fast, state = "done")

    private fun refine(row: SpeechHistoryRecord) = when (row.id) {
        thai.id -> RefinementSegment(row.id, "他在剧组里", "เขาอยู่ในกอง", false, "拍摄语境")
        mixed.id -> RefinementSegment(row.id, "在拍这一场戏时", null, false, null)
        else -> RefinementSegment(row.id, "我笑个不停。", null, false, null)
    }

    private fun apply(
        output: List<SpeechHistoryRecord>, input: List<SpeechHistoryRecord>,
        correct: Boolean = false, merges: List<RefinementMerge> = emptyList(),
    ) = SpeechRefinementProtocol.apply(Json.encodeToString(RefinementResponse(output.map(::refine), merges)),
        input, "test", 25, correct)

    private fun export(rows: List<SpeechHistoryRecord>, format: SpeechExportFormat, mode: SpeechTextMode): String {
        val writer = StringWriter()
        SpeechExportWriter(writer, format, mode).apply { rows.forEach(::add); finish() }
        return writer.toString()
    }
}
