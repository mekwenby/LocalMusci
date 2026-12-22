package com.mek.carmusic

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import java.io.File
import java.util.concurrent.ConcurrentHashMap

data class StorageRoot(val directory: File, val label: String, val removable: Boolean)

/** Discovers mounted storage without walking the filesystem or bypassing Android grants. */
object LocalStorageAccess {
    private data class Mount(val root: StorageRoot, val mounted: Boolean?)
    private val rememberedRoots = ConcurrentHashMap<String, StorageRoot>()
    private val mountedStates = setOf(Environment.MEDIA_MOUNTED, Environment.MEDIA_MOUNTED_READ_ONLY)

    @Suppress("UNUSED_PARAMETER")
    fun hasFullAccess(context: Context): Boolean = Environment.isExternalStorageManager()

    fun hasAudioReadAccess(context: Context): Boolean = context.checkSelfPermission(
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE,
    ) == PackageManager.PERMISSION_GRANTED

    /** App-owned Android/media directories, readable and writable without any storage permission. */
    @Suppress("DEPRECATION")
    fun appMediaDirs(context: Context): List<File> =
        runCatching { context.externalMediaDirs.filterNotNull().toList() }.getOrDefault(emptyList())

    /**
     * Built-in download folder for devices without a system directory picker or all-files access.
     * Prefers Android/media/<package>/Music so the vehicle media service can traverse it; falls back
     * to internal app storage only when external media storage is unavailable.
     */
    fun appDownloadDirectory(context: Context): File? {
        val candidates = buildList {
            appMediaDirs(context).firstOrNull()?.let { add(File(it, "Music")) }
            add(File(context.filesDir, "Music"))
        }
        for (candidate in candidates) {
            val folder = runCatching { candidate.canonicalFile }.getOrNull() ?: continue
            if (folder.isDirectory || folder.mkdirs()) return folder
        }
        return null
    }

    fun roots(context: Context): List<StorageRoot> = mounts(context).values
        .filter { it.mounted != false && it.root.directory.isDirectory && !restricted(it.root.directory, context) }
        .filter { !it.root.directory.path.startsWith("/mnt/media_rw/") || canList(it.root.directory) }
        .map { it.root }
        .filter { root ->
            val path = root.directory.path
            when {
                path.startsWith("/mnt/media_rw/") -> {
                    val public = canonical(File("/storage/${root.directory.name}"))
                    public == null || public == root.directory || !canList(public)
                }
                path.startsWith("/storage/") && root.removable && !canList(root.directory) -> {
                    val raw = canonical(File("/mnt/media_rw/${root.directory.name}"))
                    raw == null || raw == root.directory || !canList(raw)
                }
                else -> true
            }
        }
        .sortedWith(compareBy<StorageRoot> { it.removable }.thenBy { it.label }.thenBy { it.directory.path })

    fun statusForDirectory(context: Context, directory: File): SourceStatus {
        val target = canonical(directory) ?: return SourceStatus.PERMISSION_REQUIRED
        val appPrivate = appPrivate(target, context)
        if (!appPrivate && restricted(target, context)) return SourceStatus.PERMISSION_REQUIRED

        val mount = mounts(context).values.filter { inside(target, it.root.directory) }
            .maxByOrNull { it.root.directory.path.length }
        // Volume state wins over permission checks: unplugged media remains offline
        // even if the user also revoked the app's shared-storage permission.
        if (mount?.mounted == false) return SourceStatus.OFFLINE
        val sharedStorage = mount != null || sharedRoot(target) != null
        val granted = hasFullAccess(context) || hasAudioReadAccess(context)
        if (!appPrivate && sharedStorage && !granted) {
            val mounted = mount?.mounted == true || mount?.root?.directory?.let(::canList) == true
            if (mounted || target.exists()) return SourceStatus.PERMISSION_REQUIRED
            return SourceStatus.OFFLINE
        }
        return try {
            when {
                !target.exists() || !target.isDirectory -> SourceStatus.OFFLINE
                canList(target) -> SourceStatus.READY
                else -> SourceStatus.PERMISSION_REQUIRED
            }
        } catch (_: SecurityException) { SourceStatus.PERMISSION_REQUIRED }
    }

    private fun mounts(context: Context): LinkedHashMap<String, Mount> {
        val result = LinkedHashMap<String, Mount>()
        fun add(directory: File?, label: String, removable: Boolean, mounted: Boolean?, authoritative: Boolean = false) {
            val file = directory?.let(::canonical) ?: return
            if (file.path in setOf("/", "/storage", "/storage/emulated", "/storage/self", "/mnt", "/mnt/media_rw")) return
            if (restricted(file, context)) return
            val root = StorageRoot(file, label, removable)
            val existing = result[file.path]
            if (existing == null || authoritative) result[file.path] = Mount(root, mounted)
            rememberedRoots[file.path] = result[file.path]!!.root
        }

        // Prefer Android's primary public directory instead of /sdcard or
        // /storage/self aliases, so the same folder has one stable source identity.
        @Suppress("DEPRECATION")
        val primary = canonical(Environment.getExternalStorageDirectory())
        add(primary, "内置存储", false, storageState(primary))
        runCatching { context.getSystemService(StorageManager::class.java)?.storageVolumes.orEmpty() }
            .getOrDefault(emptyList()).forEach { volume ->
                val mounted = runCatching { volume.state in mountedStates }.getOrDefault(false)
                val label = if (volume.isPrimary) "内置存储" else runCatching { volume.getDescription(context) }
                    .getOrDefault("").ifBlank { if (volume.isRemovable) "U盘／外置存储" else "存储空间" }
                val directory = runCatching { volume.directory }.getOrNull()
                add(directory, label, volume.isRemovable, mounted, authoritative = true)
                // Some OEMs return null for directory while an ejected volume is
                // still listed. Its UUID still lets us distinguish it from a
                // mounted volume whose permission was revoked.
                volume.uuid?.takeIf { it.matches(Regex("[A-Za-z0-9_-]+")) }?.let { uuid ->
                    if (directory == null) add(File("/storage/$uuid"), label, volume.isRemovable, mounted, authoritative = true)
                    add(File("/mnt/media_rw/$uuid"), label, volume.isRemovable, mounted, authoritative = true)
                }
            }

        runCatching { context.getExternalFilesDirs(null).filterNotNull() }.getOrDefault(emptyList()).forEach { privateDir ->
            val path = privateDir.absolutePath
            val androidAt = path.indexOf("/Android/")
            if (androidAt > 0) {
                val root = File(path.substring(0, androidAt))
                val removable = primary == null || canonical(root) != primary
                add(root, if (removable) "U盘／外置存储 · ${root.name}" else "内置存储", removable, storageState(root))
            }
        }

        // Only inspect immediate public mount children. Never crawl /mnt or /,
        // and only expose raw media mounts when the current app can read them.
        listOf(File("/storage"), File("/mnt/media_rw")).forEach { parent ->
            runCatching { parent.listFiles()?.take(64).orEmpty() }.getOrDefault(emptyList()).forEach childLoop@{ child ->
                if (child.name !in setOf("self", "emulated", "enc_emulated", "Android") && !child.name.startsWith(".") && canList(child)) {
                    val file = canonical(child) ?: return@childLoop
                    val removable = primary == null || file != primary
                    add(file, if (removable) "U盘／外置存储 · ${child.name}" else "内置存储", removable, storageState(file))
                }
            }
        }
        // Remember OEM roots discovered through StorageManager, including
        // unusual mount paths, without carrying an old mounted=true state.
        rememberedRoots.values.toList().forEach { root ->
            if (root.directory.path !in result) add(root.directory, root.label, root.removable, storageState(root.directory))
        }
        return result
    }

    private fun storageState(directory: File?): Boolean? = directory?.let {
        when (runCatching { Environment.getExternalStorageState(it) }.getOrNull()) {
            in mountedStates -> true
            Environment.MEDIA_UNKNOWN, null -> null
            else -> false
        }
    }

    private fun canonical(file: File): File? = try { file.canonicalFile } catch (_: Exception) { null }
    private fun inside(file: File, root: File): Boolean = file == root || file.path.startsWith(root.path.trimEnd('/') + "/")
    private fun canList(file: File): Boolean = try { file.isDirectory && file.canRead() && file.list() != null } catch (_: Exception) { false }

    private fun appPrivate(directory: File, context: Context): Boolean {
        val privateRoots = buildList {
            add(File(context.applicationInfo.dataDir))
            addAll(runCatching { context.getExternalFilesDirs(null).filterNotNull() }.getOrDefault(emptyList()))
            addAll(runCatching { context.externalCacheDirs.filterNotNull() }.getOrDefault(emptyList()))
            addAll(appMediaDirs(context))
        }
        return privateRoots.any { root -> canonical(root)?.let { inside(directory, it) } == true }
    }

    private fun restricted(directory: File, context: Context): Boolean {
        val path = directory.path.replace('\\', '/')
        val androidAt = path.indexOf("/Android/")
        if (androidAt < 0) return false
        val relative = path.substring(androidAt + "/Android/".length)
        return (relative == "data" || relative.startsWith("data/") || relative == "obb" || relative.startsWith("obb/")) && !appPrivate(directory, context)
    }

    private fun sharedRoot(directory: File): File? {
        val path = directory.path
        for (prefix in listOf("/storage/", "/mnt/media_rw/")) {
            if (path.startsWith(prefix)) {
                val name = path.removePrefix(prefix).substringBefore('/')
                if (name.isNotEmpty()) return File(prefix + name)
            }
        }
        return null
    }
}
