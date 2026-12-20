package com.mek.carmusic

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * Write access to a user-granted local folder. Regular music sources stay read-only; WebDAV downloads
 * obtain a separate writable destination and only ever stage complete files under their final names.
 */
internal class LocalFolderSession private constructor(
    private val context: Context,
    val descriptor: String,
) : AutoCloseable {
    private val uri = Uri.parse(descriptor)
    private val fileRoot: File? = if (uri.scheme == "file") uri.path?.let(::File) else null
    private val treeUri: Uri? = if (uri.scheme == "content" && DocumentsContract.isTreeUri(uri)) uri else null
    private val resolver = context.contentResolver
    private val directoryCache = HashMap<String, Uri>()
    private val childCache = HashMap<String, Map<String, Child>>()

    private data class Child(val uri: Uri, val isDirectory: Boolean, val size: Long)

    init {
        require(fileRoot != null || treeUri != null) { "不支持的下载目录" }
    }

    fun available(): Boolean = try {
        if (fileRoot != null) fileRoot.isDirectory
        else children("") != null
    } catch (_: Exception) { false }

    /** SAF append streams are provider-dependent; only plain files resume by seeking/appending at an offset. */
    fun supportsRandomAccess(): Boolean = fileRoot != null

    fun exists(relativeDir: String, fileName: String): Boolean = try {
        if (fileRoot != null) File(directory(relativeDir, false), fileName).exists()
        else children(relativeDir)?.containsKey(fileName) == true
    } catch (_: Exception) { false }

    fun partLength(relativeDir: String, finalName: String): Long {
        val part = WebDavPaths.partName(finalName)
        return try {
            if (fileRoot != null) {
                val file = File(directory(relativeDir, false), part)
                if (file.isFile) file.length() else -1L
            } else {
                val child = children(relativeDir)?.get(part) ?: return -1L
                if (child.isDirectory) -1L else child.size
            }
        } catch (_: Exception) { -1L }
    }

    fun openPart(relativeDir: String, finalName: String, append: Boolean, expectedOffset: Long): OutputStream {
        val partName = WebDavPaths.partName(finalName)
        if (fileRoot != null) {
            val dir = directory(relativeDir, true)
            val part = File(dir, partName)
            if (append) {
                require(part.isFile && part.length() == expectedOffset) { "临时文件大小与续传位置不一致" }
            }
            return FileOutputStream(part, append)
        }
        val tree = treeUri ?: error("缺少目录")
        val dirUri = ensureTreeDirectory(relativeDir)
        val existing = children(relativeDir)?.get(partName)
        val target: Uri = if (append) {
            require(existing != null && !existing.isDirectory && existing.size == expectedOffset) { "临时文件大小与续传位置不一致" }
            existing.uri
        } else {
            if (existing != null) {
                DocumentsContract.deleteDocument(resolver, existing.uri)
                childCache.remove(relativeDir)
            }
            val created = DocumentsContract.createDocument(resolver, dirUri, "application/octet-stream", partName)
                ?: throw IOException("无法在下载目录创建临时文件")
            childCache.remove(relativeDir)
            DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getDocumentId(created))
        }
        return resolver.openOutputStream(target, if (append) "wa" else "wt")
            ?: throw IOException("无法写入下载目录")
    }

    fun commit(relativeDir: String, finalName: String, overwrite: Boolean) {
        val partName = WebDavPaths.partName(finalName)
        if (fileRoot != null) {
            val dir = directory(relativeDir, true)
            val part = File(dir, partName)
            require(part.isFile) { "临时文件不存在" }
            val destination = File(dir, finalName)
            if (destination.exists() && !overwrite) throw IOException("目标位置已有同名文件：$finalName")
            try {
                moveFile(part, destination, overwrite, true)
            } catch (e: AtomicMoveNotSupportedException) {
                moveFile(part, destination, overwrite, false)
            }
            if (!destination.isFile) throw IOException("保存文件失败：$finalName")
            return
        }
        val tree = treeUri ?: error("缺少目录")
        val entries = children(relativeDir) ?: throw IOException("下载目录不可用")
        val part = entries[partName]?.takeIf { !it.isDirectory } ?: throw IOException("临时文件不存在")
        val existing = entries[finalName]?.takeIf { !it.isDirectory }
        if (existing != null && !overwrite) throw IOException("目标位置已有同名文件：$finalName")
        var backup: Child? = null
        if (existing != null) {
            val backupName = ".$finalName.localmusic-bak-${System.currentTimeMillis()}"
            val backupUri = DocumentsContract.renameDocument(resolver, existing.uri, backupName)
                ?: throw IOException("无法替换已有文件：$finalName")
            backup = Child(DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getDocumentId(backupUri)), false, existing.size)
            childCache.remove(relativeDir)
        }
        val renamed = try {
            DocumentsContract.renameDocument(resolver, part.uri, finalName)
        } catch (e: Exception) {
            restoreBackup(relativeDir, backup, finalName)
            throw IOException("保存文件失败：${e.message ?: finalName}", e)
        }
        childCache.remove(relativeDir)
        val confirmed = children(relativeDir)?.get(finalName)?.takeIf { !it.isDirectory }
        if (renamed == null || confirmed == null) {
            restoreBackup(relativeDir, backup, finalName)
            throw IOException("文件提供方不支持安全重命名，无法保存 $finalName")
        }
        backup?.let { runCatching { DocumentsContract.deleteDocument(resolver, it.uri) }; childCache.remove(relativeDir) }
    }

    fun discardPart(relativeDir: String, finalName: String) {
        runCatching {
            val partName = WebDavPaths.partName(finalName)
            if (fileRoot != null) File(directory(relativeDir, false), partName).delete()
            else children(relativeDir)?.get(partName)?.let { DocumentsContract.deleteDocument(resolver, it.uri) }
            childCache.remove(relativeDir)
        }
    }

    fun probeWritable() {
        val token = UUID.randomUUID().toString().take(8)
        if (fileRoot != null) {
            val root = fileRoot
            if (!root.isDirectory) throw IOException("下载目录不存在或存储未连接")
            val probeDir = File(root, ".localmusic-probe-$token")
            if (!probeDir.mkdir()) throw IOException("无法在下载目录创建文件夹")
            try {
                val first = File(probeDir, "write.tmp")
                first.writeBytes(byteArrayOf(1, 2, 3))
                val second = File(probeDir, "renamed.tmp")
                if (!first.renameTo(second)) throw IOException("目录不支持安全重命名")
                if (!second.delete()) throw IOException("无法删除目录中的测试文件")
            } finally {
                probeDir.deleteRecursively()
            }
            return
        }
        val tree = treeUri ?: error("缺少目录")
        val rootUri = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val dirName = ".localmusic-probe-$token"
        val dirUri = DocumentsContract.createDocument(resolver, rootUri, DocumentsContract.Document.MIME_TYPE_DIR, dirName)
            ?: throw IOException("无法在下载目录创建文件夹")
        val dirId = DocumentsContract.getDocumentId(dirUri)
        try {
            val file = DocumentsContract.createDocument(resolver, dirUri, "application/octet-stream", "write.tmp")
                ?: throw IOException("无法写入下载目录")
            resolver.openOutputStream(file, "wt")?.use { it.write(byteArrayOf(1, 2, 3)) }
                ?: throw IOException("无法写入下载目录")
            val renamed = DocumentsContract.renameDocument(resolver, file, "renamed.tmp")
                ?: throw IOException("文件提供方不支持安全重命名")
            if (!DocumentsContract.deleteDocument(resolver, renamed)) throw IOException("无法清理测试文件")
        } finally {
            runCatching { DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, dirId)) }
        }
    }

    override fun close() {
        directoryCache.clear()
        childCache.clear()
    }

    private fun moveFile(part: File, destination: File, overwrite: Boolean, atomic: Boolean) {
        val options = ArrayList<StandardCopyOption>()
        if (overwrite) options += StandardCopyOption.REPLACE_EXISTING
        if (atomic) options += StandardCopyOption.ATOMIC_MOVE
        Files.move(part.toPath(), destination.toPath(), *options.toTypedArray())
    }

    private fun restoreBackup(relativeDir: String, backup: Child?, finalName: String) {
        if (backup == null) return
        runCatching { DocumentsContract.renameDocument(resolver, backup.uri, finalName) }
        childCache.remove(relativeDir)
    }

    private fun directory(relativeDir: String, create: Boolean): File {
        val root = fileRoot ?: error("缺少目录")
        var current = root
        for (segment in relativeDir.split('/').filter { it.isNotEmpty() }) {
            current = File(current, segment)
            if (!isInside(current, root)) throw IOException("目标路径超出下载目录")
        }
        if (create && !current.isDirectory && !current.mkdirs()) throw IOException("无法创建下载文件夹")
        return current
    }

    private fun isInside(target: File, root: File): Boolean {
        val canonicalRoot = try { root.canonicalFile } catch (_: Exception) { root.absoluteFile }
        val canonicalTarget = try { target.canonicalFile } catch (_: Exception) { target.absoluteFile }
        return canonicalTarget == canonicalRoot || canonicalTarget.path.startsWith(canonicalRoot.path.trimEnd(File.separatorChar) + File.separatorChar)
    }

    private fun ensureTreeDirectory(relativeDir: String): Uri {
        directoryCache[relativeDir]?.let { return it }
        val tree = treeUri ?: error("缺少目录")
        var current = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        var path = ""
        for (segment in relativeDir.split('/').filter { it.isNotEmpty() }) {
            path = if (path.isEmpty()) segment else "$path/$segment"
            val cached = directoryCache[path]
            if (cached != null) { current = cached; continue }
            val entries = queryChildren(current) ?: throw IOException("下载目录不可用")
            val found = entries[segment]
            current = when {
                found != null && found.isDirectory -> found.uri
                found != null -> throw IOException("下载路径中的 $segment 不是文件夹")
                else -> {
                    val created = DocumentsContract.createDocument(resolver, current, DocumentsContract.Document.MIME_TYPE_DIR, segment)
                        ?: throw IOException("无法创建下载文件夹：$segment")
                    childCache.remove(path.substringBeforeLast('/', ""))
                    DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getDocumentId(created))
                }
            }
            directoryCache[path] = current
        }
        directoryCache[relativeDir] = current
        return current
    }

    private fun children(relativeDir: String): Map<String, Child>? {
        childCache[relativeDir]?.let { return it }
        val dir = if (treeUri == null) null else ensureTreeDirectoryReadOnly(relativeDir)
        dir ?: return null
        val loaded = queryChildren(dir) ?: return null
        childCache[relativeDir] = loaded
        return loaded
    }

    private fun ensureTreeDirectoryReadOnly(relativeDir: String): Uri? {
        directoryCache[relativeDir]?.let { return it }
        val tree = treeUri ?: return null
        var current = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        if (relativeDir.isEmpty()) {
            directoryCache[""] = current
            return current
        }
        var path = ""
        for (segment in relativeDir.split('/').filter { it.isNotEmpty() }) {
            path = if (path.isEmpty()) segment else "$path/$segment"
            val cached = directoryCache[path]
            if (cached != null) { current = cached; continue }
            val entries = queryChildren(current) ?: return null
            val child = entries[segment]?.takeIf { it.isDirectory } ?: return null
            current = child.uri
            directoryCache[path] = current
        }
        return current
    }

    private fun queryChildren(dirUri: Uri): Map<String, Child>? {
        val tree = treeUri ?: return null
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(dirUri))
        val result = LinkedHashMap<String, Child>()
        try {
            resolver.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE,
                ),
                null, null, null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: continue
                    val mime = cursor.getString(2).orEmpty()
                    val size = if (cursor.isNull(3)) -1L else cursor.getLong(3)
                    val childUri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                    result[name] = Child(childUri, mime == DocumentsContract.Document.MIME_TYPE_DIR, size)
                }
            } ?: return null
        } catch (_: SecurityException) {
            return null
        } catch (_: Exception) {
            return null
        }
        return result
    }

    companion object {
        fun open(context: Context, descriptor: String): LocalFolderSession = LocalFolderSession(context.applicationContext, descriptor)

        fun probeWritable(context: Context, descriptor: String): Result<Unit> = runCatching {
            open(context, descriptor).use { it.probeWritable() }
        }
    }
}

internal object LocalFolderAccess {
    fun open(context: Context, descriptor: String): LocalFolderSession = LocalFolderSession.open(context, descriptor)
    fun probeWritable(context: Context, descriptor: String): Result<Unit> = LocalFolderSession.probeWritable(context, descriptor)
}