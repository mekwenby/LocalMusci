package com.mek.carmusic

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.FileNotFoundException

/** Exercises exported-provider reads from a different UID, rather than simulating Binder identity. */
@RunWith(AndroidJUnit4::class)
class ArtworkReadDiagnosticsDeviceTest {
    @Test fun externalArtworkReadsRecordResultWhileLocalReadsPreserveIt() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val repository = (context.applicationContext as MusicApplication).repository
        val prefs = context.getSharedPreferences("flyme_media", Context.MODE_PRIVATE)
        val keys = listOf("artworkReadAt", "artworkReadUid", "artworkReadOk", "artworkReadError")
        val previous = keys.associateWith { prefs.all[it] }
        var sourceId: Long? = null
        try {
            TestFixtures.call(context, "reset")
            val tree = TestFixtures.call(context, "grant", "primary:Music")!!.getString("treeUri")!!
            sourceId = repository.addSource(Uri.parse(tree))
            val deadline = SystemClock.uptimeMillis() + 30_000
            while (SystemClock.uptimeMillis() < deadline &&
                repository.snapshot().sources.none { it.treeUri == tree && it.status == SourceStatus.READY }) {
                SystemClock.sleep(50)
            }
            assertEquals(SourceStatus.READY, repository.snapshot().sources.first { it.id == sourceId }.status)
            val track = repository.snapshot().tracks.first { it.fileName == "晚风.mp3" }
            val artwork = requireNotNull(MusicArtworkProvider.artworkUri(context, track))
            // UiAutomation executes a command directly, rather than through a shell:
            // shell quote characters become literal URI characters in the content tool.
            val encoded = ParcelFileDescriptor.AutoCloseInputStream(
                instrumentation.uiAutomation.executeShellCommand("content read --uri $artwork")
            ).use { it.readBytes() }
            val bitmap = BitmapFactory.decodeByteArray(encoded, 0, encoded.size)
            java.io.File(context.cacheDir, "artwork-diagnostic-shell-read.bin").writeBytes(encoded)
            assertNotNull("external shell UID can decode real cached artwork; failure bytes saved in cache", bitmap)
            bitmap?.recycle()
            assertTrue(prefs.getLong("artworkReadAt", 0) > 0)
            assertTrue(prefs.getInt("artworkReadUid", -1) >= 0)
            assertNotEquals(Process.myUid(), prefs.getInt("artworkReadUid", -1))
            assertTrue(prefs.getBoolean("artworkReadOk", false))
            assertEquals("", prefs.getString("artworkReadError", null))

            val absent = Uri.parse("content://${context.packageName}.artwork/9223372036854775807")
            ParcelFileDescriptor.AutoCloseInputStream(
                instrumentation.uiAutomation.executeShellCommand("content read --uri $absent")
            ).use { it.readBytes() }
            assertFalse("failed external opens are distinguished from successful opens",
                prefs.getBoolean("artworkReadOk", true))
            assertEquals("FileNotFoundException", prefs.getString("artworkReadError", null))
            val externalResult = keys.associateWith { prefs.all[it] }

            context.contentResolver.openFileDescriptor(artwork, "r")!!.use { }
            try {
                context.contentResolver.openFileDescriptor(absent, "r")?.close()
                fail("unknown local artwork must still fail")
            } catch (_: FileNotFoundException) { }
            assertEquals("our own UI/artwork cache must not overwrite external-read evidence",
                externalResult, keys.associateWith { prefs.all[it] })
        } finally {
            sourceId?.let(repository::removeSource)
            prefs.edit().apply {
                keys.forEach { key ->
                    when (val value = previous[key]) {
                        is Long -> putLong(key, value)
                        is Int -> putInt(key, value)
                        is Boolean -> putBoolean(key, value)
                        is String -> putString(key, value)
                        else -> remove(key)
                    }
                }
            }.apply()
        }
    }
}
