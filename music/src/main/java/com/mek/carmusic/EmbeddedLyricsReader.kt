package com.mek.carmusic

import java.io.ByteArrayOutputStream
import java.nio.charset.Charset

/** Bounded random-access reads: a USB audio file is never copied into memory. */
interface LyricsByteSource {
    val length: Long
    fun read(offset: Long, count: Int): ByteArray
}

object EmbeddedLyricsReader {
    private const val MAX_SCAN = 8 * 1024 * 1024
    private const val MAX_TAG = LyricsReader.MAX_BYTES

    fun read(source: LyricsByteSource, fileName: String): Lyrics = try {
        when (fileName.substringAfterLast('.', "").lowercase()) {
            "mp3", "aac" -> readId3(source)
            "flac" -> readFlac(source)
            "ogg", "opus" -> readOgg(source)
            "m4a", "mp4" -> readM4a(source)
            else -> Lyrics()
        }
    } catch (_: Exception) { Lyrics() }

    private fun be32(a: ByteArray, at: Int): Long = ((a[at].toLong() and 255) shl 24) or
        ((a[at + 1].toLong() and 255) shl 16) or ((a[at + 2].toLong() and 255) shl 8) or (a[at + 3].toLong() and 255)
    private fun le32(a: ByteArray, at: Int): Long = (a[at].toLong() and 255) or
        ((a[at + 1].toLong() and 255) shl 8) or ((a[at + 2].toLong() and 255) shl 16) or ((a[at + 3].toLong() and 255) shl 24)
    private fun sync32(a: ByteArray, at: Int): Int = ((a[at].toInt() and 127) shl 21) or
        ((a[at + 1].toInt() and 127) shl 14) or ((a[at + 2].toInt() and 127) shl 7) or (a[at + 3].toInt() and 127)
    private fun text(a: ByteArray, at: Int, size: Int): String = String(a, at, size, Charsets.ISO_8859_1)
    private fun deUnsync(a: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(a.size)
        var i = 0
        while (i < a.size) { val v = a[i++]; out.write(v.toInt()); if (v == 0xFF.toByte() && i < a.size && a[i] == 0.toByte()) i++ }
        return out.toByteArray()
    }

    private fun readId3(source: LyricsByteSource): Lyrics {
        val head = source.read(0, 10)
        if (head.size < 10 || text(head, 0, 3) != "ID3") return Lyrics()
        val version = head[3].toInt()
        if (version !in 2..4) return Lyrics()
        val size = sync32(head, 6)
        if (size <= 0) return Lyrics()
        if (size > MAX_TAG) return readLargeId3(source, head, version, size)
        var body = source.read(10, size)
        if ((head[5].toInt() and 128) != 0 && version < 4) body = deUnsync(body)
        var pos = 0
        if (version >= 3 && (head[5].toInt() and 64) != 0) {
            if (body.size < 4) return Lyrics()
            pos = if (version == 4) sync32(body, 0) else (be32(body, 0) + 4).toInt()
        }
        var unsynced = Lyrics()
        val frameHeader = if (version == 2) 6 else 10
        while (pos >= 0 && pos + frameHeader <= body.size) {
            val id = text(body, pos, if (version == 2) 3 else 4)
            if (id.all { it == '\u0000' }) break
            val len = when (version) {
                2 -> ((body[pos + 3].toInt() and 255) shl 16) or ((body[pos + 4].toInt() and 255) shl 8) or (body[pos + 5].toInt() and 255)
                4 -> sync32(body, pos + 4)
                else -> be32(body, pos + 4).toInt()
            }
            if (len <= 0 || len > MAX_TAG || pos + frameHeader + len > body.size) break
            var payload = body.copyOfRange(pos + frameHeader, pos + frameHeader + len)
            val flags = if (version == 2) 0 else body[pos + 9].toInt() and 255
            val compressedOrEncrypted = if (version == 4) flags and 12 != 0 else flags and 192 != 0
            if (!compressedOrEncrypted) {
                if (version == 4 && ((head[5].toInt() and 128) != 0 || flags and 2 != 0)) payload = deUnsync(payload)
                if (version == 4 && flags and 1 != 0 && payload.size >= 4) payload = payload.copyOfRange(4, payload.size)
                if (id == "SYLT" || id == "SLT") {
                    val lyrics = sylt(payload)
                    if (lyrics.synced) return lyrics
                    if (unsynced.plainText.isEmpty()) unsynced = lyrics
                } else if (id == "USLT" || id == "ULT") {
                    val lyrics = uslt(payload)
                    if (lyrics.synced || unsynced.plainText.isEmpty()) unsynced = lyrics
                }
            }
            pos += frameHeader + len
        }
        return unsynced
    }

    /** Large artwork is skipped by frame size; only bounded lyric payloads enter memory. */
    private fun readLargeId3(source: LyricsByteSource, head: ByteArray, version: Int, size: Int): Lyrics {
        // ID3v2.2/v2.3 tag-level unsynchronisation changes physical offsets. Those rare large
        // tags cannot be skipped safely without reading their artwork; keep the bounded fallback.
        if (version < 4 && head[5].toInt() and 128 != 0) return Lyrics()
        if (version == 2 && head[5].toInt() and 64 != 0) return Lyrics()
        val end = 10L + size
        if (source.length >= 0 && end > source.length) return Lyrics()
        var bytesRead = 10 // Account for the ID3 header already read by the caller.
        fun readAt(offset: Long, count: Int): ByteArray {
            if (count !in 0..MAX_TAG || bytesRead.toLong() + count > MAX_SCAN) return byteArrayOf()
            bytesRead += count
            return source.read(offset, count)
        }
        var pos = 10L
        if (version >= 3 && head[5].toInt() and 64 != 0) {
            val extension = readAt(pos, 4)
            if (extension.size < 4) return Lyrics()
            val length = if (version == 4) sync32(extension, 0).toLong() else be32(extension, 0) + 4
            if (length < 4 || length > end - pos) return Lyrics()
            pos += length
        }
        val headerSize = if (version == 2) 6 else 10
        var frameCount = 0
        var fallback = Lyrics()
        while (pos + headerSize <= end && frameCount++ < 4096) {
            val header = readAt(pos, headerSize)
            if (header.size != headerSize) break
            val id = text(header, 0, if (version == 2) 3 else 4)
            if (id.all { it == '\u0000' }) break
            val length = when (version) {
                2 -> (((header[3].toInt() and 255) shl 16) or ((header[4].toInt() and 255) shl 8) or (header[5].toInt() and 255)).toLong()
                4 -> sync32(header, 4).toLong()
                else -> be32(header, 4)
            }
            if (length <= 0 || length > end - pos - headerSize) break
            val flags = if (version == 2) 0 else header[9].toInt() and 255
            val compressedOrEncrypted = if (version == 4) flags and 12 != 0 else flags and 192 != 0
            if (id in setOf("USLT", "SYLT", "ULT", "SLT") && length <= MAX_TAG && !compressedOrEncrypted) {
                var payload = readAt(pos + headerSize, length.toInt())
                if (payload.size != length.toInt()) break
                if (version == 4 && ((head[5].toInt() and 128) != 0 || flags and 2 != 0)) payload = deUnsync(payload)
                if (version == 4 && flags and 1 != 0 && payload.size >= 4) payload = payload.copyOfRange(4, payload.size)
                val lyrics = if (id == "SYLT" || id == "SLT") sylt(payload) else uslt(payload)
                if ((id == "SYLT" || id == "SLT") && lyrics.synced) return lyrics
                if (lyrics.synced || (!fallback.synced && fallback.plainText.isEmpty())) fallback = lyrics
            }
            pos += headerSize + length
        }
        return fallback
    }

    private fun encoding(code: Int): Charset = when (code) {
        1 -> Charsets.UTF_16; 2 -> Charsets.UTF_16BE; 3 -> Charsets.UTF_8; else -> Charsets.ISO_8859_1
    }
    private fun terminatedEnd(a: ByteArray, start: Int, code: Int): Int {
        val width = if (code == 1 || code == 2) 2 else 1
        var p = start
        while (p + width <= a.size) {
            if (a[p] == 0.toByte() && (width == 1 || a[p + 1] == 0.toByte())) return p
            p += width
        }
        return a.size
    }
    private fun decoded(a: ByteArray, start: Int, end: Int, code: Int): String =
        if (end <= start) "" else String(a, start, end - start, encoding(code)).trim('\uFEFF', '\u0000')
    private fun uslt(a: ByteArray): Lyrics {
        if (a.size < 5) return Lyrics()
        val code = a[0].toInt() and 255
        val end = terminatedEnd(a, 4, code)
        val start = end + if (code in 1..2) 2 else 1
        return if (start < a.size) LyricsReader.parse(decoded(a, start, a.size, code)) else Lyrics()
    }
    private fun sylt(a: ByteArray): Lyrics {
        if (a.size < 7) return Lyrics()
        val code = a[0].toInt() and 255
        val width = if (code in 1..2) 2 else 1
        var pos = terminatedEnd(a, 6, code) + width
        val lines = mutableListOf<LyricLine>()
        while (pos < a.size) {
            val end = terminatedEnd(a, pos, code)
            val next = end + width
            if (next + 4 > a.size) break
            val value = decoded(a, pos, end, code)
            lines.add(LyricLine(be32(a, next), value))
            pos = next + 4
        }
        return if (a[4].toInt() == 2) Lyrics(lines.sortedBy { it.timeMs })
        else Lyrics(plainText = lines.joinToString("\n") { it.text })
    }

    private fun comments(a: ByteArray, offset: Int = 0): Lyrics {
        var p = offset
        if (p + 4 > a.size) return Lyrics()
        val vendor = le32(a, p)
        if (vendor > a.size || vendor < 0) return Lyrics()
        p += 4 + vendor.toInt()
        if (p + 4 > a.size) return Lyrics()
        val count = le32(a, p).coerceAtMost(100_000).toInt(); p += 4
        var fallback = ""
        repeat(count) {
            if (p + 4 > a.size) return@repeat
            val len = le32(a, p); p += 4
            if (len > MAX_TAG || len < 0 || p.toLong() + len > a.size) return Lyrics()
            val value = String(a, p, len.toInt(), Charsets.UTF_8); p += len.toInt()
            val key = value.substringBefore('=', "").uppercase()
            if (key in setOf("LYRICS", "UNSYNCEDLYRICS", "UNSYNCED LYRICS")) {
                val parsed = LyricsReader.parse(value.substringAfter('=', ""))
                if (parsed.synced) return parsed
                if (fallback.isEmpty()) fallback = parsed.plainText
            }
        }
        return Lyrics(plainText = fallback)
    }
    private fun readFlac(source: LyricsByteSource): Lyrics {
        if (String(source.read(0, 4), Charsets.ISO_8859_1) != "fLaC") return Lyrics()
        var pos = 4L
        repeat(128) {
            val head = source.read(pos, 4)
            if (head.size < 4) return Lyrics()
            val type = head[0].toInt() and 127
            val len = ((head[1].toInt() and 255) shl 16) or ((head[2].toInt() and 255) shl 8) or (head[3].toInt() and 255)
            if (type == 4 && len <= MAX_TAG) return comments(source.read(pos + 4, len))
            pos += 4 + len
            if (head[0].toInt() and 128 != 0 || pos > MAX_SCAN) return Lyrics()
        }
        return Lyrics()
    }
    private fun readOgg(source: LyricsByteSource): Lyrics {
        var pos = 0L
        var packet = ByteArrayOutputStream()
        repeat(256) {
            val header = source.read(pos, 27)
            if (header.size != 27 || text(header, 0, 4) != "OggS") return Lyrics()
            val segments = header[26].toInt() and 255
            val lace = source.read(pos + 27, segments)
            if (lace.size != segments) return Lyrics()
            val bodySize = lace.sumOf { it.toInt() and 255 }
            val body = source.read(pos + 27 + segments, bodySize)
            if (body.size != bodySize) return Lyrics()
            var p = 0
            lace.forEach { byte ->
                val len = byte.toInt() and 255
                if (packet.size() + len > MAX_TAG) return Lyrics()
                packet.write(body, p, len); p += len
                if (len < 255) {
                    val a = packet.toByteArray()
                    if (a.size >= 7 && a[0] == 3.toByte() && text(a, 1, 6) == "vorbis") return comments(a, 7)
                    if (a.size >= 8 && text(a, 0, 8) == "OpusTags") return comments(a, 8)
                    packet = ByteArrayOutputStream()
                }
            }
            pos += 27 + segments + bodySize
            if (pos > MAX_SCAN) return Lyrics()
        }
        return Lyrics()
    }
    private fun readM4a(source: LyricsByteSource): Lyrics {
        if (source.length < 8) return Lyrics()
        var atomCount = 0
        fun walk(start: Long, end: Long, depth: Int, inLyrics: Boolean = false): Lyrics {
            if (depth > 8) return Lyrics()
            var p = start
            while (p + 8 <= end && ++atomCount <= 10_000) {
                val header = source.read(p, 16)
                if (header.size < 8) return Lyrics()
                var len = be32(header, 0)
                val type = text(header, 4, 4)
                var headerLen = 8L
                if (len == 1L) {
                    if (header.size < 16) return Lyrics()
                    val upper = be32(header, 8)
                    if (upper > Int.MAX_VALUE) return Lyrics()
                    len = (upper shl 32) or be32(header, 12); headerLen = 16
                } else if (len == 0L) len = end - p
                if (len < headerLen || len > end - p) return Lyrics()
                val payload = p + headerLen
                if (inLyrics && type == "data" && len >= headerLen + 8 && len - headerLen - 8 <= MAX_TAG) {
                    val flags = source.read(payload, 8)
                    if (flags.size < 8) return Lyrics()
                    val encoding = be32(flags, 0) and 0xFFFFFF
                    val bytes = source.read(payload + 8, (len - headerLen - 8).toInt())
                    val charset = if (encoding == 2L) Charsets.UTF_16BE else Charsets.UTF_8
                    return LyricsReader.parse(String(bytes, charset))
                }
                if (type in setOf("moov", "udta", "meta", "ilst", "©lyr")) {
                    val childStart = payload + if (type == "meta") 4 else 0
                    val result = walk(childStart, p + len, depth + 1, type == "©lyr")
                    if (result.synced || result.plainText.isNotEmpty()) return result
                }
                p += len
            }
            return Lyrics()
        }
        return walk(0, source.length, 0)
    }
}
