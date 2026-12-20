package com.mek.carmusic

/** Mapping remote names to safe local FAT/SAF-compatible names. Remote names are never treated as paths. */
internal object WebDavPaths {
    private const val MAX_SEGMENT_BYTES = 100
    private val INVALID = Regex("[\\\\/:*?\"<>|\\u0000-\\u001f\\u007f]")
    private val RESERVED = setOf("CON", "PRN", "AUX", "NUL") +
        (1..9).flatMap { listOf("COM$it", "LPT$it") }

    fun targetForRemotePath(remotePath: String): Pair<List<String>, String>? {
        val segments = remotePath.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return null
        val directories = segments.dropLast(1).map(::sanitizeSegment)
        val fileName = sanitizeSegment(segments.last())
        return directories to fileName
    }

    fun sanitizeSegment(raw: String): String {
        var value = raw.replace(INVALID, "_")
        value = value.trim().trimEnd('.', ' ')
        value = value.trimStart().ifEmpty { "file" }
        if (value == "." || value == "..") return "file"
        // Leading dots hide files on Unix/Android; keep the name visible without losing its identity.
        while (value.startsWith('.')) value = "_" + value.drop(1)
        val stem = value.substringBeforeLast('.', value).trim().ifEmpty { "file" }
        if (stem.uppercase() in RESERVED) value = "_$value"
        if (value.toByteArray(Charsets.UTF_8).size > MAX_SEGMENT_BYTES) {
            value = truncatePreservingExtension(value)
        }
        return value.ifEmpty { "file" }
    }

    fun uniqueName(fileName: String, exists: (String) -> Boolean, limit: Int = 10_000): String {
        if (!exists(fileName)) return fileName
        val dot = fileName.lastIndexOf('.')
        val hasExtension = dot > 0 && dot < fileName.length - 1
        val stem = if (hasExtension) fileName.substring(0, dot) else fileName
        val extension = if (hasExtension) fileName.substring(dot) else ""
        for (index in 1..limit) {
            val suffix = " ($index)"
            val candidateStem = trimBytes(stem, MAX_SEGMENT_BYTES - extension.toByteArray(Charsets.UTF_8).size - suffix.length.coerceAtMost(suffix.length))
            val candidate = candidateStem + suffix + extension
            if (!exists(candidate)) return candidate
        }
        return stem + " (${System.currentTimeMillis()})" + extension
    }

    fun partName(finalName: String): String = ".$finalName.localmusic-part"

    fun backupName(finalName: String): String = ".$finalName.localmusic-bak"

    private fun truncatePreservingExtension(value: String): String {
        val dot = value.lastIndexOf('.')
        val hasExtension = dot > 0 && dot < value.length - 1
        val extension = if (hasExtension && value.length - dot <= 17) value.substring(dot) else ""
        val stem = if (extension.isNotEmpty()) value.substring(0, dot) else value
        val available = (MAX_SEGMENT_BYTES - extension.toByteArray(Charsets.UTF_8).size).coerceAtLeast(1)
        return trimBytes(stem, available) + extension
    }

    private fun trimBytes(value: String, maxBytes: Int): String {
        if (value.toByteArray(Charsets.UTF_8).size <= maxBytes) return value
        val builder = StringBuilder()
        var used = 0
        var index = 0
        while (index < value.length) {
            val codePoint = value.codePointAt(index)
            val text = String(Character.toChars(codePoint))
            val size = text.toByteArray(Charsets.UTF_8).size
            if (used + size > maxBytes) break
            builder.append(text)
            used += size
            index += Character.charCount(codePoint)
        }
        return builder.toString().ifEmpty { "file" }
    }
}