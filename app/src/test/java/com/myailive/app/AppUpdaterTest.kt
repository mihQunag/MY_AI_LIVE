package com.myailive.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {

    @Test
    fun isNewerVersion_comparesSemanticVersionsCorrectly() {
        assertTrue(AppUpdater.isNewerVersion("v1.2.0", "1.1.1"))
        assertTrue(AppUpdater.isNewerVersion("1.10.0", "1.2.9"))
        assertTrue(AppUpdater.isNewerVersion("2.0", "1.9.9"))
        assertTrue(AppUpdater.isNewerVersion("1.2.0", "1.2.0-beta"))

        assertFalse(AppUpdater.isNewerVersion("v1.2.0", "1.2.0"))
        assertFalse(AppUpdater.isNewerVersion("1.2", "1.2.0"))
        assertFalse(AppUpdater.isNewerVersion("v1.1.1", "1.2.0"))
        assertFalse(AppUpdater.isNewerVersion("1.2.0-beta", "1.2.0"))
    }

    @Test
    fun parseLatestRelease_returnsUpdateInfoWhenNewerApkExists() {
        val json = """
            {
              "tag_name": "v1.3.0",
              "draft": false,
              "body": "## My AI Live v1.3.0\n- Hỗ trợ **cập nhật trực tiếp** trong app",
              "assets": [
                {
                  "name": "checksums.txt",
                  "size": 128,
                  "browser_download_url": "https://example.com/checksums.txt"
                },
                {
                  "name": "MyAILive-v1.3.0.apk",
                  "size": 5242880,
                  "browser_download_url": "https://example.com/MyAILive-v1.3.0.apk"
                }
              ]
            }
        """.trimIndent()

        val result = AppUpdater.parseLatestRelease(json, currentVersion = "1.2.0")
        assertTrue(result.isSuccess)
        val info = result.getOrNull()
        assertNotNull(info)
        assertEquals("1.3.0", info!!.versionName)
        assertEquals("v1.3.0", info.tagName)
        assertEquals("MyAILive-v1.3.0.apk", info.apkFileName)
        assertEquals("https://example.com/MyAILive-v1.3.0.apk", info.downloadUrl)
        assertEquals(5242880L, info.apkSizeBytes)
        assertTrue(info.releaseNotes.contains("cập nhật trực tiếp"))
        assertFalse(info.releaseNotes.contains("**"))
    }

    @Test
    fun parseLatestRelease_returnsNullWhenAlreadyUpToDate() {
        val json = """
            {
              "tag_name": "v1.2.0",
              "draft": false,
              "body": "Same version",
              "assets": [
                {
                  "name": "MyAILive-v1.2.0.apk",
                  "size": 5000000,
                  "browser_download_url": "https://example.com/MyAILive-v1.2.0.apk"
                }
              ]
            }
        """.trimIndent()

        val result = AppUpdater.parseLatestRelease(json, currentVersion = "1.2.0")
        assertTrue(result.isSuccess)
        assertNull(result.getOrNull())
    }

    @Test
    fun parseLatestRelease_failsWhenNewerReleaseHasNoApkAsset() {
        val json = """
            {
              "tag_name": "v2.0.0",
              "draft": false,
              "body": "No APK yet",
              "assets": []
            }
        """.trimIndent()

        val result = AppUpdater.parseLatestRelease(json, currentVersion = "1.2.0")
        assertTrue(result.isFailure)
    }

    @Test
    fun formatSize_formatsKbAndMb() {
        assertEquals("5.0 MB", AppUpdater.formatSize(5L * 1024 * 1024))
        assertEquals("512 KB", AppUpdater.formatSize(512L * 1024))
        assertEquals("", AppUpdater.formatSize(0L))
    }
}
