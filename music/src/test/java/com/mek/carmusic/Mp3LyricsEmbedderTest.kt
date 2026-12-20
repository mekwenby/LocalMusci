package com.mek.carmusic

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.Locale

class Mp3LyricsEmbedderTest {
    private lateinit var dir: File

    @Before fun setUp() {
        dir = Files.createTempDirectory("mp3-lyrics-test").toFile()
    }

    @After fun tearDown() {
        dir.deleteRecursively()
    }

    private fun source(bytes: ByteArray): LyricsByteSource = object : LyricsByteSource {
        override val length = bytes.size.toLong()
        override fun read(offset: Long, count: Int): ByteArray =
            if (offset >= bytes.size) byteArrayOf()
            else bytes.copyOfRange(offset.toInt(), minOf(bytes.size, offset.toInt() + count))
    }

    private fun big(value: Int): ByteArray = ByteBuffer.allocate(4).putInt(value).array()
    private fun sync(value: Int) = byteArrayOf(
        ((value ushr 21) and 0x7F).toByte(),
        ((value ushr 14) and 0x7F).toByte(),
        ((value ushr 7) and 0x7F).toByte(),
        (value and 0x7F).toByte(),
    )

    private fun id3Frame(id: String, body: ByteArray, version: Int = 3): ByteArray {
        val header = ByteArray(10)
        id.toByteArray(Charsets.ISO_8859_1).copyInto(header, 0)
        val size = if (version == 4) sync(body.size) else big(body.size)
        size.copyInto(header, 4)
        return header + body
    }

    private fun tag(version: Int, vararg frames: ByteArray, padding: Int = 32): ByteArray {
        val body = frames.fold(ByteArray(0)) { a, b -> a + b } + ByteArray(padding)
        val header = ByteArray(10)
        "ID3".toByteArray(Charsets.ISO_8859_1).copyInto(header, 0)
        header[3] = version.toByte()
        sync(body.size).copyInto(header, 6)
        return header + body
    }

    private fun audio(): ByteArray =
        byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00) + ByteArray(4096) { (it % 251).toByte() }

    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }

    private fun frameIds(tagBytes: ByteArray): List<String> {
        val size = ((tagBytes[6].toInt() and 0x7F) shl 21) or ((tagBytes[7].toInt() and 0x7F) shl 14) or
            ((tagBytes[8].toInt() and 0x7F) shl 7) or (tagBytes[9].toInt() and 0x7F)
        val version = tagBytes[3].toInt()
        var pos = 10
        val end = 10 + size
        val ids = ArrayList<String>()
        while (pos + 10 <= end) {
            if (tagBytes[pos].toInt() == 0) break
            val id = String(tagBytes, pos, 4, Charsets.ISO_8859_1)
            val frameSize = if (version == 4) {
                ((tagBytes[pos + 4].toInt() and 0x7F) shl 21) or ((tagBytes[pos + 5].toInt() and 0x7F) shl 14) or
                    ((tagBytes[pos + 6].toInt() and 0x7F) shl 7) or (tagBytes[pos + 7].toInt() and 0x7F)
            } else {
                ((tagBytes[pos + 4].toInt() and 0xFF) shl 24) or ((tagBytes[pos + 5].toInt() and 0xFF) shl 16) or
                    ((tagBytes[pos + 6].toInt() and 0xFF) shl 8) or (tagBytes[pos + 7].toInt() and 0xFF)
            }
            ids.add(id)
            pos += 10 + frameSize
        }
        return ids
    }

    @Test fun replacesOldLyricsFramesAndPreservesArtworkTitleAndAudio() {
        val title = id3Frame("TIT2", byteArrayOf(3) + "晴天".toByteArray(Charsets.UTF_8))
        val artworkPayload = byteArrayOf(0) + "image/jpeg".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(0, 3, 0) +
            ByteArray(2048) { (it % 200 + 1).toByte() }
        val artwork = id3Frame("APIC", artworkPayload)
        val oldUslt = id3Frame(
            "USLT",
            byteArrayOf(3) + "chi".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(0) + "旧歌词".toByteArray(Charsets.UTF_8),
        )
        val oldSylt = id3Frame(
            "SYLT",
            byteArrayOf(3) + "chi".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(2, 1, 0) +
                "旧同步".toByteArray(Charsets.UTF_8) + byteArrayOf(0) + big(1000) +
                "旧词".toByteArray(Charsets.UTF_8) + byteArrayOf(0) + big(2000),
        )
        val audioBytes = audio()
        val file = File(dir, "song.mp3")
        file.writeBytes(tag(3, title, artwork, oldUslt, oldSylt) + audioBytes)

        val lrc = "[00:01.00]<00:01.00>新<00:01.40>歌<00:01.80>词\n[00:05.00]第二句"
        val result = Mp3LyricsEmbedder.embed(file, lrc)
        val bytes = file.readBytes()
        assertEquals(bytes.size.toLong(), result.size)
        assertEquals(3, bytes[3].toInt())
        // Audio tail is copied byte-for-byte after the new tag.
        val newTagSize = ((bytes[6].toInt() and 0x7F) shl 21) or ((bytes[7].toInt() and 0x7F) shl 14) or
            ((bytes[8].toInt() and 0x7F) shl 7) or (bytes[9].toInt() and 0x7F)
        assertArrayEquals(audioBytes, bytes.copyOfRange(10 + newTagSize, bytes.size))
        assertTrue(indexOf(bytes, title) >= 0)
        assertTrue(indexOf(bytes, artwork) >= 0)
        assertEquals(-1, indexOf(bytes, oldUslt))
        assertEquals(-1, indexOf(bytes, oldSylt))
        val ids = frameIds(bytes)
        assertEquals(1, ids.count { it == "USLT" })
        assertEquals(0, ids.count { it == "SYLT" })
        assertEquals(1, ids.count { it == "APIC" })
        assertEquals(1, ids.count { it == "TIT2" })

        val parsed = EmbeddedLyricsReader.read(source(bytes), "song.mp3")
        assertEquals(listOf("新歌词", "第二句"), parsed.lines.map { it.text })
        assertEquals(listOf(1000L, 5000L), parsed.lines.map { it.timeMs })
        assertEquals(listOf(1000L, 1400L, 1800L), parsed.lines[0].words.map { it.timeMs })
        assertEquals(1, dir.listFiles()!!.size)
    }

    @Test fun updatesV24TagWithUtf8AndPreservesSyncSafeFrames() {
        val title = id3Frame("TIT2", byteArrayOf(3) + "歌名".toByteArray(Charsets.UTF_8), version = 4)
        val composer = id3Frame("TCOM", byteArrayOf(3) + "作曲".toByteArray(Charsets.UTF_8), version = 4)
        val audioBytes = audio()
        val file = File(dir, "v24.mp3")
        file.writeBytes(tag(4, title, composer, padding = 0) + audioBytes)
        Mp3LyricsEmbedder.embed(file, "[00:02.50]新歌词")
        val bytes = file.readBytes()
        assertEquals(4, bytes[3].toInt())
        assertTrue(indexOf(bytes, title) >= 0)
        assertTrue(indexOf(bytes, composer) >= 0)
        assertTrue(frameIds(bytes).contains("USLT"))
        val parsed = EmbeddedLyricsReader.read(source(bytes), "v24.mp3")
        assertEquals(listOf("新歌词"), parsed.lines.map { it.text })
        val newTagSize = ((bytes[6].toInt() and 0x7F) shl 21) or ((bytes[7].toInt() and 0x7F) shl 14) or
            ((bytes[8].toInt() and 0x7F) shl 7) or (bytes[9].toInt() and 0x7F)
        assertArrayEquals(audioBytes, bytes.copyOfRange(10 + newTagSize, bytes.size))
    }

    @Test fun createsId3v23TagWhenMp3HasNoTag() {
        val audioBytes = audio()
        val file = File(dir, "plain.mp3")
        file.writeBytes(audioBytes)
        Mp3LyricsEmbedder.embed(file, "[00:03.00]无标签文件")
        val bytes = file.readBytes()
        assertEquals("ID3", String(bytes, 0, 3, Charsets.ISO_8859_1))
        assertEquals(3, bytes[3].toInt())
        val parsed = EmbeddedLyricsReader.read(source(bytes), "plain.mp3")
        assertEquals(listOf("无标签文件"), parsed.lines.map { it.text })
        assertEquals(3000L, parsed.lines.single().timeMs)
        val newTagSize = ((bytes[6].toInt() and 0x7F) shl 21) or ((bytes[7].toInt() and 0x7F) shl 14) or
            ((bytes[8].toInt() and 0x7F) shl 7) or (bytes[9].toInt() and 0x7F)
        assertArrayEquals(audioBytes, bytes.copyOfRange(10 + newTagSize, bytes.size))
    }

    @Test fun reembeddingReplacesThePreviousUsltFrame() {
        val file = File(dir, "repeat.mp3")
        file.writeBytes(audio())
        Mp3LyricsEmbedder.embed(file, "[00:01.00]第一版")
        Mp3LyricsEmbedder.embed(file, "[00:02.00]第二版")
        val bytes = file.readBytes()
        assertEquals(1, frameIds(bytes).count { it == "USLT" })
        val parsed = EmbeddedLyricsReader.read(source(bytes), "repeat.mp3")
        assertEquals(listOf("第二版"), parsed.lines.map { it.text })
        assertEquals(1, dir.listFiles()!!.size)
    }

    @Test fun rejectsUnsupportedTagsWithoutChangingTheFileOrLeavingTemps() {
        val audioBytes = audio()
        val cases = listOf(
            "v22" to (byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 2, 0, 0) + sync(16) + ByteArray(16) + audioBytes),
            "unsync" to (byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0x80.toByte()) + sync(16) + ByteArray(16) + audioBytes),
            "footer" to (byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 4, 0, 0x10) + sync(16) + ByteArray(16) + audioBytes),
        )
        for ((name, bytes) in cases) {
            val file = File(dir, "$name.mp3")
            file.writeBytes(bytes)
            try {
                Mp3LyricsEmbedder.embed(file, "[00:01.00]歌词")
                fail("$name must be rejected")
            } catch (_: IllegalArgumentException) {
            }
            assertArrayEquals(bytes, file.readBytes())
            assertEquals(File(dir, "$name.mp3").exists(), true)
        }
        assertEquals(cases.size, dir.listFiles()!!.size)
    }

    @Test fun corruptFrameSizeIsRejectedAndKeepsOriginal() {
        val header = ByteArray(10)
        "ID3".toByteArray(Charsets.ISO_8859_1).copyInto(header, 0)
        header[3] = 3
        sync(64).copyInto(header, 6)
        val frameHeader = ByteArray(10)
        "TIT2".toByteArray(Charsets.ISO_8859_1).copyInto(frameHeader, 0)
        big(5000).copyInto(frameHeader, 4)
        val original = header + frameHeader + ByteArray(54) + audio()
        val file = File(dir, "corrupt.mp3")
        file.writeBytes(original)
        try {
            Mp3LyricsEmbedder.embed(file, "[00:01.00]歌词")
            fail("corrupt frame size must be rejected")
        } catch (_: IllegalArgumentException) {
        }
        assertArrayEquals(original, file.readBytes())
        assertEquals(1, dir.listFiles()!!.size)
    }
}
