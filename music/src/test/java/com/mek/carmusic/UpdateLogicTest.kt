package com.mek.carmusic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class UpdateLogicTest {
    @Test fun parsesAndComparesVersions() {
        assertEquals(listOf(2, 2, 0), UpdateLogic.parseVersion("v2.2.0")?.toList())
        assertEquals("2.2.0", UpdateLogic.versionFromTag("v2.2.0"))
        assertNull(UpdateLogic.parseVersion("2.2"))
        assertTrue(UpdateLogic.isNewer("2.2.1", "2.2.0"))
        assertTrue(UpdateLogic.isNewer("2.3.0", "2.2.9"))
        assertTrue(UpdateLogic.isNewer("3.0.0", "2.9.9"))
        assertFalse(UpdateLogic.isNewer("2.2.0", "2.2.0"))
        assertFalse(UpdateLogic.isNewer("2.1.9", "2.2.0"))
        assertFalse(UpdateLogic.isNewer("garbage", "2.2.0"))
    }

    @Test fun selectsReleaseAssetAndChecksum() {
        val repo = "example/LocalMusic"
        val digest = "A".repeat(64)
        val assets = listOf(
            ReleaseAsset("notes.txt", "https://github.com/$repo/releases/download/v2.2.1/notes.txt", 10, null),
            ReleaseAsset(
                "LocalMusic-2.2.1-release.apk",
                "https://github.com/$repo/releases/download/v2.2.1/LocalMusic-2.2.1-release.apk",
                12345678,
                "sha256:$digest",
            ),
            ReleaseAsset(
                "LocalMusic-2.2.1-release.apk.sha256",
                "https://github.com/$repo/releases/download/v2.2.1/LocalMusic-2.2.1-release.apk.sha256",
                96,
                null,
            ),
        )
        val release = UpdateLogic.selectRelease("v2.2.1", false, false, "  更新说明  ", assets, repo)
        assertNotNull(release)
        release!!
        assertEquals("2.2.1", release.versionName)
        assertEquals("LocalMusic-2.2.1-release.apk", release.apkName)
        assertEquals(12345678L, release.apkSize)
        assertEquals("更新说明", release.notes)
        assertEquals(digest.lowercase(), release.sha256Digest)
        assertEquals(
            "https://github.com/$repo/releases/download/v2.2.1/LocalMusic-2.2.1-release.apk.sha256",
            release.sha256Url,
        )

        assertNull(UpdateLogic.selectRelease("v2.2.1", draft = true, prerelease = false, "", assets, repo))
        assertNull(UpdateLogic.selectRelease("v2.2.1", draft = false, prerelease = true, "", assets, repo))
        assertNull(UpdateLogic.selectRelease("not-a-tag", false, false, "", assets, repo))
        assertNull(UpdateLogic.selectRelease("v2.2.2", false, false, "", assets, repo))
    }

    @Test fun rejectsAssetsOutsideGitHubReleaseHosts() {
        val repo = "example/LocalMusic"
        val assets = listOf(
            ReleaseAsset(
                "LocalMusic-2.2.1-release.apk",
                "http://github.com/$repo/releases/download/v2.2.1/LocalMusic-2.2.1-release.apk",
                1,
                null,
            ),
        )
        assertNull(UpdateLogic.selectRelease("v2.2.1", false, false, "", assets, repo))
        val wrongRepo = assets.map { it.copy(url = "https://github.com/other/LocalMusic/releases/download/v2.2.1/LocalMusic-2.2.1-release.apk") }
        assertNull(UpdateLogic.selectRelease("v2.2.1", false, false, "", wrongRepo, repo))
        assertTrue(
            UpdateLogic.isAllowedAssetUrl(
                "https://objects.githubusercontent.com/github-production-release-asset/1/2?file=x.apk",
                repo,
            ),
        )
        assertFalse(UpdateLogic.isAllowedAssetUrl("https://evil.example/LocalMusic-2.2.1-release.apk", repo))
        assertTrue(
            UpdateLogic.isAllowedAssetUrl(
                "http://127.0.0.1:8080/LocalMusic-2.2.1-release.apk",
                repo,
                allowNonGitHubHosts = true,
            ),
        )
    }

    @Test fun parsesChecksumsAndComputesSha256() {
        val bytes = "abc".toByteArray()
        val expected = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        assertEquals(expected, UpdateLogic.sha256Hex(bytes))
        val temp = File.createTempFile("localmusic-update", ".apk")
        try {
            temp.writeBytes(bytes)
            assertEquals(expected, UpdateLogic.sha256Hex(temp))
        } finally {
            temp.delete()
        }
        assertEquals(
            expected,
            UpdateLogic.parseChecksum("BA7816BF8F01CFEA414140DE5DAE2223B00361A396177A9CB410FF61F20015AD  LocalMusic-2.2.1-release.apk\n"),
        )
        assertNull(UpdateLogic.parseChecksum("not a checksum"))
        assertNull(UpdateLogic.parseChecksum("1234"))
    }

    @Test fun validatesDownloadedApkIdentityAndVersion() {
        assertNull(UpdateLogic.validateInstalledApk("com.mek.carmusic", 34, "com.mek.carmusic", 33))
        assertNotNull(UpdateLogic.validateInstalledApk("com.other.app", 34, "com.mek.carmusic", 33))
        assertNotNull(UpdateLogic.validateInstalledApk("com.mek.carmusic", 33, "com.mek.carmusic", 33))
        assertNotNull(UpdateLogic.validateInstalledApk("com.mek.carmusic", 32, "com.mek.carmusic", 33))
        assertNotNull(UpdateLogic.validateInstalledApk(null, 34, "com.mek.carmusic", 33))
    }

    @Test fun formatsDownloadSize() {
        assertEquals("18.0 MB", UpdateLogic.formatSize(18875154L))
        assertEquals("", UpdateLogic.formatSize(0L))
    }
}