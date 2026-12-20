package com.mek.carmusic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class UpdateLogicTest {
    @Test fun parsesAndComparesVersions() {
        assertEquals(listOf(2, 2, 0), UpdateLogic.parseVersion("v2.2.0")?.toList())
        assertEquals("2.2.0", UpdateLogic.versionFromTag("v2.2.0"))
        assertEquals("2.6.2", UpdateLogic.versionFromTag("2.6.2"))
        assertNull(UpdateLogic.parseVersion("2.2"))
        assertTrue(UpdateLogic.isNewer("2.2.1", "2.2.0"))
        assertTrue(UpdateLogic.isNewer("2.3.0", "2.2.9"))
        assertTrue(UpdateLogic.isNewer("3.0.0", "2.9.9"))
        assertFalse(UpdateLogic.isNewer("2.2.0", "2.2.0"))
        assertFalse(UpdateLogic.isNewer("2.1.9", "2.2.0"))
        assertFalse(UpdateLogic.isNewer("garbage", "2.2.0"))
    }

    @Test fun parsesHotUpdateManifest() {
        val manifest = """
            {
              "version": "2.6.2",
              "url": "https://oss.030399.xyz/files/LocalMusic-2.6.2-release.apk",
              "md5": "900150983CD24FB0D6963F7D28E17F72",
              "releaseNotes": "  修复若干问题\n新增功能  ",
              "forceUpdate": true
            }
        """.trimIndent()
        val release = UpdateLogic.parseManifest(manifest)
        assertEquals("2.6.2", release.versionName)
        assertEquals("https://oss.030399.xyz/files/LocalMusic-2.6.2-release.apk", release.apkUrl)
        assertEquals("LocalMusic-2.6.2-release.apk", release.apkName)
        assertEquals("900150983cd24fb0d6963f7d28e17f72", release.md5Digest)
        assertEquals("修复若干问题\n新增功能", release.notes)
        assertEquals(0L, release.apkSize)
        assertTrue(release.forceUpdate)
        assertEquals("2.7.0", UpdateLogic.parseManifest(manifest.replace("2.6.2", "v2.7.0")).versionName)
    }

    @Test fun manifestDefaultsForceUpdateAndDerivesSafeApkName() {
        val base = """{"version":"2.7.0","url":"%s","md5":"900150983cd24fb0d6963f7d28e17f72"}"""
        val downloadUrl = "https://oss.030399.xyz/download?id=1"
        val release = UpdateLogic.parseManifest(base.format(downloadUrl))
        assertEquals("LocalMusic-2.7.0.apk", release.apkName)
        assertFalse(release.forceUpdate)
        assertEquals("", release.notes)
        val badName = UpdateLogic.parseManifest(base.format("https://oss.030399.xyz/..%2Fevil.apk"))
        assertEquals("LocalMusic-2.7.0.apk", badName.apkName)
    }

    @Test fun rejectsInvalidManifests() {
        fun invalid(json: String, allowLocalHttp: Boolean = false): String? =
            runCatching { UpdateLogic.parseManifest(json, allowLocalHttp) }.exceptionOrNull()?.message
        assertTrue(invalid("not json")!!.contains("JSON"))
        assertTrue(invalid("""{"url":"https://oss.030399.xyz/a.apk","md5":"900150983cd24fb0d6963f7d28e17f72"}""")!!.contains("version"))
        assertTrue(invalid("""{"version":"2.7","url":"https://oss.030399.xyz/a.apk","md5":"900150983cd24fb0d6963f7d28e17f72"}""")!!.contains("version"))
        assertTrue(invalid("""{"version":"2.7.0","md5":"900150983cd24fb0d6963f7d28e17f72"}""")!!.contains("url"))
        assertTrue(invalid("""{"version":"2.7.0","url":"http://oss.030399.xyz/a.apk","md5":"900150983cd24fb0d6963f7d28e17f72"}""")!!.contains("https"))
        assertTrue(invalid("""{"version":"2.7.0","url":"https://oss.030399.xyz/a.apk","md5":"1234"}""")!!.contains("md5"))
        assertTrue(invalid("""{"version":"2.7.0","url":"https://oss.030399.xyz/a.apk"}""")!!.contains("md5"))
        assertTrue(invalid("""{"version":"2.7.0","url":"https://oss.030399.xyz/a.apk","md5":null}""")!!.contains("md5"))
        assertNull(invalid("""{"version":"2.7.0","url":"http://127.0.0.1:8080/a.apk","md5":"900150983cd24fb0d6963f7d28e17f72"}""", allowLocalHttp = true))
        assertTrue(invalid("""{"version":"2.7.0","url":"http://example.com/a.apk","md5":"900150983cd24fb0d6963f7d28e17f72"}""", allowLocalHttp = true)!!.contains("https"))
    }

    @Test fun validatesUpdateUrls() {
        assertTrue(UpdateLogic.isAllowedUpdateUrl("https://oss.030399.xyz/localMusic.json"))
        assertTrue(UpdateLogic.isAllowedUpdateUrl("https://oss.030399.xyz/files/LocalMusic-2.6.2-release.apk?sig=x"))
        assertFalse(UpdateLogic.isAllowedUpdateUrl("http://oss.030399.333.xyz/localMusic.json"))
        assertFalse(UpdateLogic.isAllowedUpdateUrl("https://user:pass@oss.030399.xyz/a.apk"))
        assertFalse(UpdateLogic.isAllowedUpdateUrl("https://oss.030399.xyz/a.apk#frag"))
        assertFalse(UpdateLogic.isAllowedUpdateUrl("ftp://oss.030399.xyz/a.apk"))
        assertTrue(UpdateLogic.isAllowedUpdateUrl("http://127.0.0.1:8080/a.apk", allowLocalHttp = true))
        assertTrue(UpdateLogic.isAllowedUpdateUrl("http://localhost:8080/a.apk", allowLocalHttp = true))
        assertFalse(UpdateLogic.isAllowedUpdateUrl("http://127.0.0.1:8080/a.apk"))
    }

    @Test fun parsesMd5AndComputesFileMd5() {
        val bytes = "abc".toByteArray()
        val expected = "900150983cd24fb0d6963f7d28e17f72"
        assertEquals(expected, UpdateLogic.md5Hex(bytes))
        val temp = File.createTempFile("localmusic-update", ".apk")
        try {
            temp.writeBytes(bytes)
            assertEquals(expected, UpdateLogic.md5Hex(temp))
        } finally {
            temp.delete()
        }
        assertEquals(expected, UpdateLogic.parseMd5(" 900150983CD24FB0D6963F7D28E17F72 "))
        assertNull(UpdateLogic.parseMd5("not-a-checksum"))
        assertNull(UpdateLogic.parseMd5("1234"))
        assertNull(UpdateLogic.parseMd5("900150983cd24fb0d6963f7d28e17f72 extra"))
    }

    @Test fun validatesDownloadedApkIdentityAndVersion() {
        assertNull(UpdateLogic.validateInstalledApk("com.mek.carmusic", 34, "com.mek.carmusic", 33))
        assertTrue(UpdateLogic.validateInstalledApk("com.other.app", 34, "com.mek.carmusic", 33) != null)
        assertTrue(UpdateLogic.validateInstalledApk("com.mek.carmusic", 33, "com.mek.carmusic", 33) != null)
        assertTrue(UpdateLogic.validateInstalledApk("com.mek.carmusic", 32, "com.mek.carmusic", 33) != null)
        assertTrue(UpdateLogic.validateInstalledApk(null, 34, "com.mek.carmusic", 33) != null)
    }

    @Test fun formatsDownloadSize() {
        assertEquals("18.0 MB", UpdateLogic.formatSize(18875154L))
        assertEquals("", UpdateLogic.formatSize(0L))
    }
}
