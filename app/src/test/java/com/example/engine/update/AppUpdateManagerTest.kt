package com.example.engine.update

import com.example.domain.model.AppUpdateInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateManagerTest {

    @Test
    fun parseVersionJson_extractsMetadataCorrectly() {
        val raw = """
            {
              "versionCode": 14,
              "versionName": "1.0.13",
              "commitSha": "abc1234567890",
              "shortSha": "abc1234",
              "commitMessage": "Mejora el motor de descargas",
              "apkUrl": "https://github.com/Derek-VeMo/D1dm/releases/latest/download/app-debug.apk"
            }
        """.trimIndent()

        val parsed = AppUpdateManager.parseVersionJson(raw)
        assertNotNull(parsed)
        assertEquals(14, parsed?.versionCode)
        assertEquals("1.0.13", parsed?.versionName)
        assertEquals("abc1234", parsed?.shortSha)
        assertEquals("Mejora el motor de descargas", parsed?.commitMessage)
        assertEquals(
            "https://github.com/Derek-VeMo/D1dm/releases/latest/download/app-debug.apk",
            parsed?.apkUrl
        )
    }

    @Test
    fun parseGitHubReleaseApi_findsApkAsset() {
        val raw = """
            {
              "tag_name": "latest",
              "target_commitish": "def567891011",
              "body": "Release notes line 1\nLine 2",
              "assets": [
                {
                  "name": "version.json",
                  "browser_download_url": "https://example.com/version.json"
                },
                {
                  "name": "app-debug.apk",
                  "browser_download_url": "https://example.com/app-debug.apk"
                }
              ]
            }
        """.trimIndent()

        val parsed = AppUpdateManager.parseGitHubReleaseApi(raw)
        assertNotNull(parsed)
        assertEquals("https://example.com/app-debug.apk", parsed?.apkUrl)
        assertEquals("def5678", parsed?.shortSha)
        assertEquals("Release notes line 1", parsed?.commitMessage)
    }

    @Test
    fun parseGitHubReleaseApi_returnsNullWhenNoApkAsset() {
        val raw = """
            {
              "tag_name": "v1.0.0",
              "assets": []
            }
        """.trimIndent()

        assertNull(AppUpdateManager.parseGitHubReleaseApi(raw))
    }

    @Test
    fun parseGitHubReleasesList_findsFirstValidRelease() {
        val raw = """
            [
              {
                "tag_name": "v1.0.15",
                "target_commitish": "11223344",
                "body": "Release 15",
                "assets": [
                  {
                    "name": "app-debug.apk",
                    "browser_download_url": "https://example.com/v15/app-debug.apk"
                  }
                ]
              }
            ]
        """.trimIndent()

        val parsed = AppUpdateManager.parseGitHubReleasesList(raw)
        assertNotNull(parsed)
        assertEquals("https://example.com/v15/app-debug.apk", parsed?.apkUrl)
        assertEquals("1122334", parsed?.shortSha)
    }

    @Test
    fun isUpdateNewer_detectsHigherVersionCode() {
        val remote = AppUpdateInfo(
            versionCode = 5,
            versionName = "1.0.4",
            shortSha = "abc1234",
            commitMessage = "Update",
            apkUrl = "https://example.com/app-debug.apk"
        )
        assertTrue(AppUpdateManager.isUpdateNewer(remote, currentVersionCode = 1, currentBuildSha = "local"))
        assertTrue(AppUpdateManager.isUpdateNewer(remote, currentVersionCode = 4, currentBuildSha = "oldsha1"))
    }

    @Test
    fun isUpdateNewer_detectsDifferentShaOnSameVersionCode() {
        val remote = AppUpdateInfo(
            versionCode = 5,
            versionName = "1.0.4",
            shortSha = "newsha9",
            commitMessage = "Update",
            apkUrl = "https://example.com/app-debug.apk"
        )
        assertTrue(AppUpdateManager.isUpdateNewer(remote, currentVersionCode = 5, currentBuildSha = "oldsha1"))
        assertFalse(AppUpdateManager.isUpdateNewer(remote, currentVersionCode = 5, currentBuildSha = "newsha9"))
    }

    @Test
    fun isUpdateNewer_ignoresOlderVersion() {
        val remote = AppUpdateInfo(
            versionCode = 3,
            versionName = "1.0.2",
            shortSha = "abc1234",
            commitMessage = "Old",
            apkUrl = "https://example.com/app-debug.apk"
        )
        assertFalse(AppUpdateManager.isUpdateNewer(remote, currentVersionCode = 5, currentBuildSha = "def5678"))
        assertFalse(AppUpdateManager.isUpdateNewer(remote, currentVersionCode = 5, currentBuildSha = "local"))
    }

    @Test
    fun hasMatchingSigningCertificate_detectsMatchesAndMismatches() {
        assertTrue(
            AppUpdateManager.hasMatchingSigningCertificate(
                installedSha256Set = setOf("596bcbf8d38a"),
                archiveSha256Set = setOf("596bcbf8d38a")
            )
        )
        assertFalse(
            AppUpdateManager.hasMatchingSigningCertificate(
                installedSha256Set = setOf("596bcbf8d38a"),
                archiveSha256Set = setOf("328ad10d5953")
            )
        )
        assertTrue(
            AppUpdateManager.hasMatchingSigningCertificate(
                installedSha256Set = emptySet(),
                archiveSha256Set = setOf("328ad10d5953")
            )
        )
    }
}
