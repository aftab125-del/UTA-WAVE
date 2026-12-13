package com.uta.wave.data.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateManagerTest {

    @Test
    fun parseUpdateJsonReturnsInfoWhenRemoteVersionIsNewer() {
        val payload = """
            {
              "versionCode": 14,
              "versionName": "1.2.0",
              "title": "UTA-wave 1.2.0",
              "changelog": "Live Canvas & Audio upgrades",
              "downloadUrl": "https://example.com/app-latest.apk",
              "mandatory": true
            }
        """.trimIndent()

        val parsed = AppUpdateManager.parseUpdateJson(payload, currentCode = 13)

        assertNotNull(parsed)
        assertEquals(14, parsed?.versionCode)
        assertEquals("1.2.0", parsed?.versionName)
        assertEquals("UTA-wave 1.2.0", parsed?.title)
        assertEquals("Live Canvas & Audio upgrades", parsed?.changelog)
        assertEquals("https://example.com/app-latest.apk", parsed?.downloadUrl)
        assertTrue(parsed?.isMandatory == true)
    }

    @Test
    fun parseUpdateJsonReturnsNullWhenVersionIsEqualOrOlder() {
        val payload = """
            {
              "versionCode": 13,
              "versionName": "1.1.11",
              "downloadUrl": "https://example.com/app-latest.apk"
            }
        """.trimIndent()

        assertNull(AppUpdateManager.parseUpdateJson(payload, currentCode = 13))
        assertNull(AppUpdateManager.parseUpdateJson(payload, currentCode = 14))
    }

    @Test
    fun parseUpdateJsonReturnsNullWhenDownloadUrlIsBlank() {
        val payload = """
            {
              "versionCode": 20,
              "versionName": "2.0.0",
              "downloadUrl": ""
            }
        """.trimIndent()

        assertNull(AppUpdateManager.parseUpdateJson(payload, currentCode = 13))
    }

    @Test
    fun parseUpdateJsonHandlesBlankBodyAndOptionalDefaults() {
        assertNull(AppUpdateManager.parseUpdateJson("   ", currentCode = 13))

        val minimal = """
            {
              "versionCode": 15,
              "versionName": "1.3.0",
              "downloadUrl": "https://example.com/uta.apk"
            }
        """.trimIndent()
        val parsed = AppUpdateManager.parseUpdateJson(minimal, currentCode = 13)
        assertNotNull(parsed)
        assertFalse(parsed?.isMandatory ?: true)
        assertEquals("New UTA-wave Update", parsed?.title)
    }
}
