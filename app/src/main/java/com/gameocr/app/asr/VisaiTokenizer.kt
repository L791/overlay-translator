package com.gameocr.app.asr

import java.io.ByteArrayOutputStream
import java.io.File

/** Reads the repeated SentencePieceModel.pieces field. Only decode is needed for ASR. */
internal class VisaiTokenizer(file: File, private val textStart: Int) {
    private val pieces = buildList {
        val model = ProtoCursor(file.readBytes())
        while (model.hasNext()) {
            val tag = model.varint()
            if (tag == 10) {
                val entry = model.message()
                var piece = ""
                while (entry.hasNext()) {
                    val field = entry.varint()
                    if (field == 10) piece = entry.message().string() else entry.skip(field)
                }
                add(piece)
            } else {
                model.skip(tag)
            }
        }
    }

    fun decode(ids: Iterable<Long>): String = buildString {
        val bytes = ByteArrayOutputStream()
        fun flush() {
            if (bytes.size() != 0) {
                append(bytes.toByteArray().toString(Charsets.UTF_8))
                bytes.reset()
            }
        }
        for (id in ids) {
            if (id < 256L || id in 512L until textStart.toLong()) continue
            val piece = pieces.getOrNull(id.toInt()) ?: continue
            if (id < 512L && piece.length == 6 && piece.startsWith("<0x") && piece.endsWith(">")) {
                bytes.write(checkNotNull(piece.substring(3, 5).toIntOrNull(16)))
            } else {
                flush()
                append(piece)
            }
        }
        flush()
    }.replace('▁', ' ').trimStart()

    private class ProtoCursor(private val data: ByteArray, private var offset: Int = 0, private val end: Int = data.size) {
        fun hasNext() = offset < end
        fun varint(): Int {
            var value = 0
            for (shift in 0..28 step 7) {
                require(offset < end) { "Truncated SentencePiece model" }
                val next = data[offset++].toInt() and 0xff
                value = value or ((next and 127) shl shift)
                if (next < 128) return value
            }
            error("Invalid SentencePiece varint")
        }

        fun message(): ProtoCursor {
            val size = varint()
            require(size in 0..(end - offset)) { "Invalid SentencePiece message length" }
            return ProtoCursor(data, offset, offset + size).also { offset += size }
        }

        fun string() = String(data, offset, end - offset, Charsets.UTF_8)

        fun skip(tag: Int) {
            when (tag and 7) {
                0 -> {
                    do {
                        require(offset < end) { "Truncated SentencePiece value" }
                        val more = data[offset++].toInt() < 0
                    } while (more)
                }
                1 -> offset += 8
                2 -> message()
                5 -> offset += 4
                else -> error("Unsupported SentencePiece wire type")
            }
            require(offset <= end) { "Truncated SentencePiece field" }
        }
    }
}
