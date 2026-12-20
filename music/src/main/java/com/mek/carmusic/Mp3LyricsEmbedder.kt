package com.mek.carmusic

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Rewrites only the ID3v2 lyrics frames of a local MP3 file.
 * Audio bytes, cover art and all unrelated frames are copied unchanged; a failed write leaves the
 * original file untouched.
 */
internal object Mp3LyricsEmbedder {
    private const val TAG_PADDING = 1024
    private const val COPY_BUFFER = 64 * 1024
    private const val MAX_TAG_SIZE = 0x0FFFFFFFL
    private val FRAME_ID = Regex("[A-Z0-9]{4}")

    data class Result(val size: Long, val modifiedMs: Long)

    private data class FrameRange(val offset: Long, val length: Int)
    private data class Layout(
        val version: Int,
        val revision: Int,
        val flags: Int,
        val audioStart: Long,
        val extendedHeader: FrameRange?,
        val frames: List<FrameRange>,
    )

    @Throws(IOException::class, IllegalArgumentException::class)
    fun embed(file: File, lrc: String): Result {
        if (!file.isFile) throw IOException("MP3 文件不存在")
        if (!file.canWrite()) throw IOException("MP3 文件为只读，无法写入")
        val lyricBytes = lrc.toByteArray(Charsets.UTF_8)
        if (lrc.isBlank()) throw IllegalArgumentException("歌词为空，未写入文件")
        if (lyricBytes.size > LyricsReader.MAX_BYTES) throw IllegalArgumentException("歌词文件过大，未写入文件")
        val parent = file.absoluteFile.parentFile ?: throw IOException("无法访问 MP3 所在目录")
        val temp = File(parent, ".localmusic-${System.nanoTime()}.tmp")
        var random: RandomAccessFile? = null
        try {
            random = RandomAccessFile(file, "r")
            val length = random.length()
            val layout = readLayout(random, length)
            val uslt = buildUsltFrame(layout.version, lrc)
            val extLength = layout.extendedHeader?.length ?: 0
            val framesLength = layout.frames.sumOf { it.length.toLong() }
            val bodyLength = extLength.toLong() + framesLength + uslt.size + TAG_PADDING
            if (bodyLength <= 0L || bodyLength > MAX_TAG_SIZE) {
                throw IllegalArgumentException("ID3 标签过大，未写入文件")
            }
            val header = ByteArray(10)
            "ID3".toByteArray(Charsets.ISO_8859_1).copyInto(header, 0)
            header[3] = layout.version.toByte()
            header[4] = layout.revision.toByte()
            header[5] = layout.flags.toByte()
            writeSyncSafe(header, 6, bodyLength.toInt())
            val audioLength = length - layout.audioStart
            FileOutputStream(temp).use { fos ->
                val out = BufferedOutputStream(fos, COPY_BUFFER)
                out.write(header)
                layout.extendedHeader?.let { copyRange(random, out, it.offset, it.length.toLong()) }
                layout.frames.forEach { copyRange(random, out, it.offset, it.length.toLong()) }
                out.write(uslt)
                out.write(ByteArray(TAG_PADDING))
                copyRange(random, out, layout.audioStart, audioLength)
                out.flush()
                fos.fd.sync()
            }
            random.close()
            random = null
            val expectedLength = 10L + bodyLength + audioLength
            if (temp.length() != expectedLength) throw IOException("写入 MP3 校验失败，未替换原文件")
            moveReplacing(temp, file)
            return Result(file.length(), file.lastModified())
        } catch (e: Exception) {
            runCatching { random?.close() }
            temp.delete()
            throw when (e) {
                is IllegalArgumentException, is IOException -> e
                else -> IOException(e.message ?: "写入 MP3 失败", e)
            }
        }
    }

    private fun readLayout(raf: RandomAccessFile, length: Long): Layout {
        val headSize = minOf(length, 10L).toInt()
        val head = ByteArray(headSize)
        raf.seek(0L)
        raf.readFully(head)
        val hasId3 = headSize == 10 && String(head, 0, 3, Charsets.ISO_8859_1) == "ID3"
        if (!hasId3) return Layout(3, 0, 0, 0L, null, emptyList())
        val version = head[3].toInt() and 255
        val revision = head[4].toInt() and 255
        val flags = head[5].toInt() and 255
        if (version == 2) {
            throw IllegalArgumentException("不支持 ID3v2.2 标签，请先转换为 ID3v2.3/2.4 后再写入")
        }
        if (version != 3 && version != 4) {
            throw IllegalArgumentException("不支持 ID3v2.$version 标签，未写入文件")
        }
        if ((flags and 0x80) != 0) {
            throw IllegalArgumentException("该 MP3 使用整标签去同步编码，为安全起见未写入文件")
        }
        if (version == 4 && (flags and 0x10) != 0) {
            throw IllegalArgumentException("该 MP3 使用 ID3v2.4 页脚，为安全起见未写入文件")
        }
        val tagSize = syncSafe(head, 6)
        val bodyStart = 10L
        val bodyEnd = bodyStart + tagSize
        if (tagSize < 0L || bodyEnd > length) throw IllegalArgumentException("ID3 标签大小异常，未写入文件")
        var pos = bodyStart
        var extendedHeader: FrameRange? = null
        if ((flags and 0x40) != 0) {
            if (pos + 4 > bodyEnd) throw IllegalArgumentException("ID3 扩展头异常，未写入文件")
            val sizeBytes = readBytes(raf, pos, 4)
            val extLength = if (version == 4) syncSafe(sizeBytes, 0) else bigEndian32(sizeBytes, 0) + 4L
            if (extLength < 4L || extLength > Int.MAX_VALUE || pos + extLength > bodyEnd) {
                throw IllegalArgumentException("ID3 扩展头异常，未写入文件")
            }
            extendedHeader = FrameRange(pos, extLength.toInt())
            pos += extLength
        }
        val frames = ArrayList<FrameRange>()
        while (pos + 10 <= bodyEnd) {
            val frameHeader = readBytes(raf, pos, 10)
            if ((frameHeader[0].toInt() and 255) == 0) break
            val id = String(frameHeader, 0, 4, Charsets.ISO_8859_1)
            if (!FRAME_ID.matches(id)) break
            val frameSize = if (version == 4) syncSafe(frameHeader, 4) else bigEndian32(frameHeader, 4)
            if (frameSize <= 0L || pos + 10 + frameSize > bodyEnd) {
                throw IllegalArgumentException("ID3 帧大小异常，未写入文件")
            }
            val total = 10 + frameSize
            if (total > Int.MAX_VALUE) throw IllegalArgumentException("ID3 帧过大，未写入文件")
            if (id != "USLT" && id != "SYLT") frames.add(FrameRange(pos, total.toInt()))
            pos += total
        }
        return Layout(version, revision, flags, bodyEnd, extendedHeader, frames)
    }

    private fun buildUsltFrame(version: Int, lrc: String): ByteArray {
        val language = "chi".toByteArray(Charsets.ISO_8859_1)
        val payload = if (version == 4) {
            byteArrayOf(3) + language + byteArrayOf(0) + lrc.toByteArray(Charsets.UTF_8)
        } else {
            byteArrayOf(1) + language + byteArrayOf(0, 0) +
                byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + lrc.toByteArray(Charsets.UTF_16LE)
        }
        val frame = ByteArray(10 + payload.size)
        "USLT".toByteArray(Charsets.ISO_8859_1).copyInto(frame, 0)
        if (version == 4) writeSyncSafe(frame, 4, payload.size) else writeBigEndian32(frame, 4, payload.size.toLong())
        payload.copyInto(frame, 10)
        return frame
    }

    private fun copyRange(raf: RandomAccessFile, out: OutputStream, offset: Long, length: Long) {
        if (length <= 0L) return
        raf.seek(offset)
        val buffer = ByteArray(COPY_BUFFER)
        var remaining = length
        while (remaining > 0L) {
            val count = minOf(buffer.size.toLong(), remaining).toInt()
            raf.readFully(buffer, 0, count)
            out.write(buffer, 0, count)
            remaining -= count
        }
    }

    private fun readBytes(raf: RandomAccessFile, offset: Long, count: Int): ByteArray {
        val data = ByteArray(count)
        raf.seek(offset)
        raf.readFully(data)
        return data
    }

    private fun moveReplacing(temp: File, target: File) {
        try {
            try {
                Files.move(
                    temp.toPath(), target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: Exception) {
            if (temp.exists() && temp.renameTo(target)) return
            throw IOException(e.message ?: "无法替换原 MP3 文件", e)
        }
    }

    private fun syncSafe(a: ByteArray, at: Int): Long =
        ((a[at].toLong() and 0x7FL) shl 21) or
            ((a[at + 1].toLong() and 0x7FL) shl 14) or
            ((a[at + 2].toLong() and 0x7FL) shl 7) or
            (a[at + 3].toLong() and 0x7FL)

    private fun bigEndian32(a: ByteArray, at: Int): Long =
        ((a[at].toLong() and 0xFFL) shl 24) or
            ((a[at + 1].toLong() and 0xFFL) shl 16) or
            ((a[at + 2].toLong() and 0xFFL) shl 8) or
            (a[at + 3].toLong() and 0xFFL)

    private fun writeSyncSafe(a: ByteArray, at: Int, value: Int) {
        a[at] = ((value ushr 21) and 0x7F).toByte()
        a[at + 1] = ((value ushr 14) and 0x7F).toByte()
        a[at + 2] = ((value ushr 7) and 0x7F).toByte()
        a[at + 3] = (value and 0x7F).toByte()
    }

    private fun writeBigEndian32(a: ByteArray, at: Int, value: Long) {
        a[at] = ((value ushr 24) and 0xFF).toByte()
        a[at + 1] = ((value ushr 16) and 0xFF).toByte()
        a[at + 2] = ((value ushr 8) and 0xFF).toByte()
        a[at + 3] = (value and 0xFF).toByte()
    }
}
