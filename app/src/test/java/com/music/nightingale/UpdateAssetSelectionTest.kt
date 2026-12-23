package com.music.nightingale

import com.music.nightingale.data.AppUpdateChecker
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateAssetSelectionTest {

    private val release = Json.parseToJsonElement(
        """
        {"assets":[
          {"name":"Nightingale-v1.9.1.apk","browser_download_url":"https://x/universal","state":"uploaded","digest":"sha256:${"a".repeat(64)}","size":100},
          {"name":"Nightingale-v1.9.1_arm64-v8a.apk","browser_download_url":"https://x/arm64","state":"uploaded","digest":"sha256:${"b".repeat(64)}","size":70},
          {"name":"Nightingale-v1.9.1_armeabi-v7a.apk","browser_download_url":"https://x/arm","state":"uploaded","digest":"sha256:${"c".repeat(64)}","size":60},
          {"name":"NightingaleTV-v1.9.1.apk","browser_download_url":"https://x/tv","state":"uploaded","digest":"sha256:${"d".repeat(64)}","size":90}
        ]}
        """.trimIndent(),
    ).jsonObject

    @Test
    fun `the device ABI split wins over the universal APK`() {
        val asset = AppUpdateChecker.selectUpdateApk(release, listOf("arm64-v8a", "armeabi-v7a"), "Nightingale-")
        assertEquals("Nightingale-v1.9.1_arm64-v8a.apk", asset?.name)
        assertEquals("https://x/arm64", asset?.url)
        assertEquals("b".repeat(64), asset?.sha256)
        assertEquals(70L, asset?.size)
    }

    @Test
    fun `the universal APK is the fallback when no ABI matches`() {
        val asset = AppUpdateChecker.selectUpdateApk(release, listOf("x86_64"), "Nightingale-")
        assertEquals("Nightingale-v1.9.1.apk", asset?.name)
    }

    @Test
    fun `the TV APK is never selected by the phone prefix`() {
        val asset = AppUpdateChecker.selectUpdateApk(release, listOf("arm64-v8a"), "Nightingale-")
        assertEquals("Nightingale-v1.9.1_arm64-v8a.apk", asset?.name)
        assertNull(AppUpdateChecker.selectUpdateApk(release, emptyList(), "NoSuchPrefix-"))
    }

    @Test
    fun `a different or unreadable package is refused, never thrown`() {
        assertEquals(true, AppUpdateChecker.isExpectedPackage("com.music.nightingale", "com.music.nightingale"))
        // A dev build offered the release APK.
        assertEquals(false, AppUpdateChecker.isExpectedPackage("com.music.nightingale", "com.dev.nightingale"))
        assertEquals(false, AppUpdateChecker.isExpectedPackage(null, "com.music.nightingale"))
    }

    @Test
    fun `current release naming picks the matching ABI and never the TV APK`() {
        val release = Json.parseToJsonElement(
            """
            {"assets":[
              {"name":"Nightingale-Music-TV-android4.4+.apk","browser_download_url":"https://x/tv","state":"uploaded"},
              {"name":"Nightingale-Music-universal.apk","browser_download_url":"https://x/universal","state":"uploaded"},
              {"name":"Nightingale-Music-x86_64.apk","browser_download_url":"https://x/x86_64","state":"uploaded"},
              {"name":"Nightingale-Music-arm64-v8a.apk","browser_download_url":"https://x/arm64","state":"uploaded"},
              {"name":"Nightingale-Music-armeabi-v7a.apk","browser_download_url":"https://x/arm","state":"uploaded"},
              {"name":"Nightingale-Music-1.20-windows-x64-setup.exe","browser_download_url":"https://x/exe","state":"uploaded"}
            ]}
            """.trimIndent(),
        ).jsonObject
        assertEquals(
            "Nightingale-Music-arm64-v8a.apk",
            AppUpdateChecker.selectUpdateApk(release, listOf("arm64-v8a", "armeabi-v7a"), "Nightingale-")?.name,
        )
        assertEquals(
            "Nightingale-Music-x86_64.apk",
            AppUpdateChecker.selectUpdateApk(release, listOf("x86_64"), "Nightingale-")?.name,
        )
        assertEquals(
            "Nightingale-Music-armeabi-v7a.apk",
            AppUpdateChecker.selectUpdateApk(release, listOf("armeabi-v7a"), "Nightingale-")?.name,
        )
        assertEquals(
            "Nightingale-Music-universal.apk",
            AppUpdateChecker.selectUpdateApk(release, listOf("riscv64"), "Nightingale-")?.name,
        )
    }

    @Test
    fun `a TV-only release has no phone update asset`() {
        val release = Json.parseToJsonElement(
            """
            {"assets":[
              {"name":"Nightingale-Music-TV-android4.4+.apk","browser_download_url":"https://x/tv","state":"uploaded"}
            ]}
            """.trimIndent(),
        ).jsonObject
        assertNull(AppUpdateChecker.selectUpdateApk(release, listOf("arm64-v8a"), "Nightingale-"))
    }

    @Test
    fun `release tag suffix is ignored but beta suffixes still sort before releases`() {
        assertEquals("1.10.1", AppUpdateChecker.normalizeReleaseVersion("v1.10.1-nightingale"))
        assertEquals("1.20", AppUpdateChecker.normalizeReleaseVersion("v1.20-nightingale"))
        assertEquals("1.10.1-beta2", AppUpdateChecker.normalizeReleaseVersion("1.10.1-beta2"))
        assertFalse(AppUpdateChecker.isNewer("v1.10.1-nightingale", "1.10.1"))
        assertTrue(AppUpdateChecker.isNewer("v1.10.1-nightingale", "1.10.1-beta2"))
        assertTrue(AppUpdateChecker.isNewer("v1.20-nightingale", "1.10.1"))
        assertFalse(AppUpdateChecker.isNewer("v1.20-nightingale", "1.20"))
    }
}
