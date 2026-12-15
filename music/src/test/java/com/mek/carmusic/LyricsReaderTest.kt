package com.mek.carmusic

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset

class LyricsReaderTest {
    @Test fun repeatedTagsOffsetsFractionsAndSeeking() {
        val lyrics = LyricsReader.parse("[ar:歌手]\n[offset:-250]\n[00:01.5][00:05.050]晚风\n[00:00.10]开场\n[00:06:250]微光")
        assertEquals(listOf(0L, 1250L, 4800L, 6000L), lyrics.lines.map { it.timeMs })
        assertEquals(listOf("开场", "晚风", "晚风", "微光"), lyrics.lines.map { it.text })
        assertEquals(1, lyrics.currentIndex(3000)); assertEquals(0, lyrics.currentIndex(0))
        assertEquals(3, lyrics.currentIndex(10000)); assertEquals(0, lyrics.currentIndex(500))
    }
    @Test fun strictChineseEncodingAndBom() {
        val text = "[00:01.00]沿途都是微光"
        assertEquals("沿途都是微光", LyricsReader.parse(text.toByteArray(Charset.forName("GB18030"))).lines.single().text)
        assertEquals(text, LyricsReader.decode(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE)))
        assertEquals(text, LyricsReader.decode(byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + text.toByteArray(Charsets.UTF_16BE)))
        assertEquals(text, LyricsReader.decode(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + text.toByteArray()))
    }
    @Test fun plainLyricsAndAbsentLyrics() {
        assertEquals("第一行\n第二行", LyricsReader.parse("[ti:晚风]\n第一行\n第二行").plainText)
        assertFalse(LyricsReader.parse("[ar:测试]\n[00:99.00]invalid").synced)
        assertEquals(-1, LyricsReader.parse("[00:05]下一句").currentIndex(4000))
        assertEquals(Lyrics(), LyricsReader.parse(""))
    }
    @Test fun rejectsOversizedLocalLyrics() {
        try { LyricsReader.decode(ByteArray(LyricsReader.MAX_BYTES + 1)); fail("oversize must fail") }
        catch (_: IllegalArgumentException) { }
    }

    private fun source(bytes: ByteArray): LyricsByteSource = object : LyricsByteSource {
        override val length = bytes.size.toLong()
        override fun read(offset: Long, count: Int): ByteArray = if (offset >= bytes.size) byteArrayOf()
            else bytes.copyOfRange(offset.toInt(), minOf(bytes.size, offset.toInt() + count))
    }
    private fun big(value: Int): ByteArray = ByteBuffer.allocate(4).putInt(value).array()
    private fun little(value: Int): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
    private fun sync(value: Int) = byteArrayOf(((value ushr 21) and 127).toByte(), ((value ushr 14) and 127).toByte(), ((value ushr 7) and 127).toByte(), (value and 127).toByte())
    private fun id3Frame(id: String, body: ByteArray) = id.toByteArray() + big(body.size) + byteArrayOf(0, 0) + body
    private fun id3(vararg frames: ByteArray): ByteArray {
        val body = frames.fold(byteArrayOf()) { a, b -> a + b }
        return "ID3".toByteArray() + byteArrayOf(3, 0, 0) + sync(body.size) + body
    }
    @Test fun mp3ReadsActualUsltAndSyltFrames() {
        val plain = byteArrayOf(3) + "chi".toByteArray() + byteArrayOf(0) + "这是内嵌歌词".toByteArray()
        assertEquals("这是内嵌歌词", EmbeddedLyricsReader.read(source(id3(id3Frame("USLT", plain))), "song.mp3").plainText)
        val timed = byteArrayOf(3) + "chi".toByteArray() + byteArrayOf(2, 1, 0) + "晚风".toByteArray() + byteArrayOf(0) + big(1500) + "微光".toByteArray() + byteArrayOf(0) + big(3000)
        val result = EmbeddedLyricsReader.read(source(id3(id3Frame("USLT", plain), id3Frame("SYLT", timed))), "song.mp3")
        assertEquals(listOf(LyricLine(1500, "晚风"), LyricLine(3000, "微光")), result.lines)
    }
    @Test fun largeMp3ArtworkIsSkippedWithoutReadingItsPayload() {
        val artworkSize = 6 * 1024 * 1024
        val plain = byteArrayOf(3) + "chi".toByteArray() + byteArrayOf(0) + "封面很大，歌词仍然可见".toByteArray()
        val timed = byteArrayOf(3) + "chi".toByteArray() + byteArrayOf(2, 1, 0) + "微光".toByteArray() + byteArrayOf(0) + big(2500)
        listOf("USLT" to plain, "SYLT" to timed).forEach { (id, payload) ->
            val lyricFrame = id3Frame(id, payload)
            val tagSize = 10 + artworkSize + lyricFrame.size
            val prefix = "ID3".toByteArray() + byteArrayOf(3, 0, 0) + sync(tagSize) +
                "APIC".toByteArray() + big(artworkSize) + byteArrayOf(0, 0)
            val lyricOffset = prefix.size.toLong() + artworkSize
            var bytesRead = 0
            val virtual = object : LyricsByteSource {
                override val length = lyricOffset + lyricFrame.size
                override fun read(offset: Long, count: Int): ByteArray {
                    bytesRead += count
                    return when {
                        offset < prefix.size -> source(prefix).read(offset, count)
                        offset >= lyricOffset -> source(lyricFrame).read(offset - lyricOffset, count)
                        else -> throw AssertionError("APIC payload must never be read")
                    }
                }
            }
            val result = EmbeddedLyricsReader.read(virtual, "artwork.mp3")
            if (id == "USLT") assertEquals("封面很大，歌词仍然可见", result.plainText)
            else assertEquals(listOf(LyricLine(2500, "微光")), result.lines)
            assertTrue("read only headers and the tiny lyric frame", bytesRead < 1024)
        }
    }
    private fun comment(value: String): ByteArray {
        val bytes = value.toByteArray()
        return little(4) + "test".toByteArray() + little(1) + little(bytes.size) + bytes
    }
    @Test fun flacReadsVorbisLyricsComments() {
        val bytes = comment("LYRICS=[00:01.25]沿途")
        val block = byteArrayOf(0x84.toByte(), (bytes.size ushr 16).toByte(), (bytes.size ushr 8).toByte(), bytes.size.toByte()) + bytes
        assertEquals(listOf(LyricLine(1250, "沿途")), EmbeddedLyricsReader.read(source("fLaC".toByteArray() + block), "song.flac").lines)
    }
    @Test fun oggReassemblesContinuedCommentPacket() {
        val packet = byteArrayOf(3) + "vorbis".toByteArray() + comment("UNSYNCEDLYRICS=" + "微光".repeat(70))
        fun page(payload: ByteArray, segments: ByteArray): ByteArray = "OggS".toByteArray() + ByteArray(22) + byteArrayOf(segments.size.toByte()) + segments + payload
        val bytes = page(packet.copyOfRange(0, 255), byteArrayOf(255.toByte())) +
            page(packet.copyOfRange(255, packet.size), byteArrayOf((packet.size - 255).toByte()))
        assertEquals("微光".repeat(70), EmbeddedLyricsReader.read(source(bytes), "song.ogg").plainText)
    }
    private fun atom(type: String, body: ByteArray): ByteArray = big(body.size + 8) + type.toByteArray(Charsets.ISO_8859_1) + body
    @Test fun m4aReadsCopyrightLyricsAndSkipsAudioPayload() {
        val tag = atom("moov", atom("udta", atom("meta", ByteArray(4) + atom("ilst", atom("©lyr", atom("data", big(1) + big(0) + "[00:02]雨后".toByteArray()))))))
        val audioLength = 100 * 1024 * 1024
        val audioHeader = big(audioLength) + "mdat".toByteArray()
        var readBytes = 0
        val virtual = object : LyricsByteSource {
            override val length = audioLength.toLong() + tag.size
            override fun read(offset: Long, count: Int): ByteArray {
                readBytes += count
                return when {
                    offset == 0L -> audioHeader + ByteArray((count - 8).coerceAtLeast(0))
                    offset >= audioLength -> source(tag).read(offset - audioLength, count)
                    else -> error("audio payload must not be read")
                }
            }
        }
        assertEquals(listOf(LyricLine(2000, "雨后")), EmbeddedLyricsReader.read(virtual, "song.m4a").lines)
        assertTrue(readBytes < 1024)
    }
    @Test fun corruptEmbeddedTagIsBoundedAndIgnored() {
        val oversize = "ID3".toByteArray() + byteArrayOf(3, 0, 0) + sync(LyricsReader.MAX_BYTES + 1)
        assertEquals(Lyrics(), EmbeddedLyricsReader.read(source(oversize), "broken.mp3"))
        assertEquals(Lyrics(), EmbeddedLyricsReader.read(source(byteArrayOf(1, 2, 3)), "broken.flac"))
    }
}
