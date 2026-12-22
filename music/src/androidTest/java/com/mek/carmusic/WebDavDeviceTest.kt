package com.mek.carmusic

import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(AndroidJUnit4::class)
class WebDavDeviceTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as MusicApplication
    private val manager get() = app.webDavManager
    private val repository get() = app.repository
    private lateinit var server: MockWebServer
    private lateinit var destination: File

    @Before fun setUp() {
        server = MockWebServer().apply { start() }
        manager.tasks().forEach { manager.requestCancel(it.id) }
        manager.mounts().forEach { manager.removeMount(it.id) }
        destination = File(app.filesDir, "webdav-device-${System.nanoTime()}").apply { mkdirs() }
    }

    @After fun tearDown() {
        app.stopService(Intent(app, WebDavDownloadService::class.java))
        manager.mounts().forEach { manager.removeMount(it.id) }
        val canonical = runCatching { destination.canonicalFile }.getOrDefault(destination)
        repository.snapshot().sources.filter {
            it.treeUri == Uri.fromFile(canonical).toString() || it.path == canonical.absolutePath || it.path.contains("webdav-device-")
        }.forEach { repository.removeSource(it.id) }
        destination.deleteRecursively()
        runCatching { server.shutdown() }
    }

    private fun await(message: String, timeoutMs: Long = 15_000, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end && !condition()) Thread.sleep(50)
        assertTrue(message, condition())
    }

    private fun mount(credentials: WebDavCredentials = WebDavCredentials("u", "p")): Long {
        val destination = WebDavDestination(Uri.fromFile(this.destination).toString(), this.destination.absolutePath)
        return manager.saveMount(null, "QA WebDAV", server.url("/dav/").toString(), credentials, destination, allowCleartext = true, certSha256 = null)
    }

    private fun listing(vararg items: Pair<String, Long>): String {
        val body = items.joinToString("") { (name, size) ->
            val encoded = WebDavUrl.encodeSegment(name)
            """<d:response><d:href>/dav/$encoded</d:href><d:propstat><d:prop><d:resourcetype/><d:getcontentlength>$size</d:getcontentlength><d:getetag>"e-$encoded"</d:getetag></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"""
        }
        return """<?xml version="1.0" encoding="utf-8"?><d:multistatus xmlns:d="DAV:"><d:response><d:href>/dav/</d:href><d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>$body</d:multistatus>"""
    }

    @Test fun downloadsAllFilesAndOnlyAudioEntersLibrary() {
        val wav = wavBytes()
        server.enqueue(MockResponse().setResponseCode(207).setBody(listing("hello.txt" to 11L, "tone.wav" to wav.size.toLong())))
        server.enqueue(MockResponse().setResponseCode(200).setBody("hello world"))
        server.enqueue(MockResponse().setResponseCode(200).setBody(okio.Buffer().write(wav)))
        val id = mount()
        assertEquals(WebDavCredentials("u", "p"), manager.credentials(id))
        assertEquals(WebDavCredentials("u", "p").username, manager.credentials(id).username)

        val plan = manager.planBatch(id, listOf(WebDavSelection(server.url("/dav/").toString(), "", true)), WebDavConflictPolicy.SKIP)
        assertTrue("plan failed: $plan", plan is WebDavResult.Success)
        val batch = (plan as WebDavResult.Success).value
        assertEquals(listOf("hello.txt", "tone.wav"), batch.files.map { it.fileName })
        assertEquals(2, manager.enqueuePlan(id, batch))
        repeat(2) {
            val task = manager.takeNextQueued() ?: error("missing queued task")
            val outcome = WebDavDownloadWorker(app, manager).run(task)
            assertEquals(TransferOutcomeKind.DONE, outcome.kind)
            manager.finishTask(task.id, task.mountId, WebDavTaskState.DONE, "", outcome.bytesDone, outcome.bytesTotal, outcome.etag, outcome.lastModified)
        }
        assertEquals("hello world", File(destination, "hello.txt").readText())
        assertTrue(File(destination, "tone.wav").readBytes().contentEquals(wav))
        assertFalse(File(destination, ".hello.txt.localmusic-part").exists())
        manager.flushCompletedScans()
        await("downloaded wav should be indexed as a local track") {
            repository.snapshot().tracks.any { it.fileName == "tone.wav" }
        }
        val tracks = repository.snapshot().tracks
        assertTrue(tracks.any { it.fileName == "tone.wav" })
        assertFalse(tracks.any { it.fileName == "hello.txt" })
        assertTrue(manager.tasks().all { it.state == WebDavTaskState.DONE })
    }

    @Test fun foregroundServiceCompletesQueuedDownload() {
        val wav = wavBytes()
        server.enqueue(MockResponse().setResponseCode(207).setBody(listing("tone.wav" to wav.size.toLong())))
        server.enqueue(MockResponse().setResponseCode(200).setBody(okio.Buffer().write(wav)))
        val id = mount()
        val plan = manager.planBatch(id, listOf(WebDavSelection(server.url("/dav/").toString(), "", true)), WebDavConflictPolicy.SKIP)
        assertTrue("plan failed: $plan", plan is WebDavResult.Success)
        manager.enqueuePlan(id, (plan as WebDavResult.Success).value)
        ActivityScenario.launch(MainActivity::class.java).use {
            manager.startDownloads()
            await("foreground service should finish the queued download", 30_000) {
                manager.tasks().singleOrNull()?.state == WebDavTaskState.DONE && File(destination, "tone.wav").isFile
            }
        }
        assertTrue(File(destination, "tone.wav").readBytes().contentEquals(wav))
        await("service completion should scan the destination") {
            repository.snapshot().tracks.any { it.fileName == "tone.wav" }
        }
    }

    @Test fun planAppliesConflictPoliciesWithoutTouchingExistingFile() {
        File(destination, "hello.txt").writeText("old")
        server.enqueue(MockResponse().setResponseCode(207).setBody(listing("hello.txt" to 5L)))
        server.enqueue(MockResponse().setResponseCode(207).setBody(listing("hello.txt" to 5L)))
        server.enqueue(MockResponse().setResponseCode(207).setBody(listing("hello.txt" to 5L)))
        val id = mount()
        val selection = listOf(WebDavSelection(server.url("/dav/").toString(), "", true))
        val renamedResult = manager.planBatch(id, selection, WebDavConflictPolicy.RENAME)
        assertTrue("rename plan failed: $renamedResult", renamedResult is WebDavResult.Success)
        val renamed = (renamedResult as WebDavResult.Success).value
        assertEquals("hello (1).txt", renamed.files.single().fileName)
        assertFalse(renamed.files.single().overwrite)
        val skipped = (manager.planBatch(id, selection, WebDavConflictPolicy.SKIP) as WebDavResult.Success).value
        assertTrue(skipped.files.isEmpty())
        assertEquals(1, skipped.skippedConflicts)
        val overwritten = (manager.planBatch(id, selection, WebDavConflictPolicy.OVERWRITE) as WebDavResult.Success).value
        assertEquals("hello.txt", overwritten.files.single().fileName)
        assertTrue(overwritten.files.single().overwrite)
        assertEquals("old", File(destination, "hello.txt").readText())
    }

    @Test fun appOwnedMediaDirectoryIsWritableAndIndexedWithoutSystemPicker() {
        val appFolder = LocalStorageAccess.appDownloadDirectory(app) ?: error("app download directory unavailable")
        val mediaRoot = app.externalMediaDirs.filterNotNull().firstOrNull()?.canonicalFile
            ?: error("app Android/media directory unavailable")
        assertEquals(mediaRoot, appFolder.parentFile)
        assertTrue(appFolder.isDirectory)
        assertTrue("app download folder must be writable without storage permission",
            LocalFolderAccess.probeWritable(app, Uri.fromFile(appFolder).toString()).isSuccess)

        val sourceFolder = File(mediaRoot, "webdav-media-${System.nanoTime()}").apply { assertTrue(mkdirs()) }
        try {
            val file = File(sourceFolder, "app-media.wav")
            file.writeBytes(wavBytes())
            assertTrue(LocalFolderAccess.probeWritable(app, Uri.fromFile(sourceFolder).toString()).isSuccess)
            val source = repository.addFileSource(sourceFolder)
            repository.scanSource(source)
            await("audio in app-owned Android/media folder should be indexed") {
                repository.snapshot().tracks.any { it.fileName == "app-media.wav" }
            }
        } finally {
            repository.snapshot().sources.filter {
                it.treeUri == Uri.fromFile(sourceFolder).toString() || it.treeUri == Uri.fromFile(sourceFolder.canonicalFile).toString()
            }.forEach { repository.removeSource(it.id) }
            sourceFolder.deleteRecursively()
        }
    }

    private fun wavBytes(): ByteArray {
        val samples = 4000
        val dataSize = samples * 2
        val buffer = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray()).putInt(36 + dataSize).put("WAVE".toByteArray())
        buffer.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(8000).putInt(16000).putShort(2).putShort(16)
        buffer.put("data".toByteArray()).putInt(dataSize).put(ByteArray(dataSize))
        return buffer.array()
    }
}