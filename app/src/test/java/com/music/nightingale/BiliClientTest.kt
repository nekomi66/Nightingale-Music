package com.music.nightingale

import com.music.nightingale.data.neri.BiliClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure parts of the Bilibili stream resolution: backup CDN ordering and the
 * Dolby/E-AC-3 device capability gate.
 */
class BiliClientTest {

    @Test
    fun `backup cdn urls are kept behind the preferred primary`() {
        val (primary, fallbacks) = BiliClient.selectBiliStreamUrls(
            listOf(
                "https://backup-a.example/audio.m4s",
                "https://upos-sz-mirror.bilivideo.com/audio.m4s",
                "https://backup-b.example/audio.m4s",
                "https://backup-a.example/audio.m4s",
            ),
        )!!

        assertEquals("https://upos-sz-mirror.bilivideo.com/audio.m4s", primary)
        assertEquals(
            listOf(
                "https://backup-a.example/audio.m4s",
                "https://backup-b.example/audio.m4s",
            ),
            fallbacks,
        )
    }

    @Test
    fun `non-http and empty url lists produce no stream`() {
        assertNull(BiliClient.selectBiliStreamUrls(emptyList()))
        assertNull(BiliClient.selectBiliStreamUrls(listOf("", "ftp://example/audio.m4s")))
    }

    @Test
    fun `dolby eac3 is skipped when no platform decoder declares it`() {
        val asked = mutableListOf<String>()
        assertFalse(
            BiliClient.isAudioCodecPlayable("eac3", "audio/mp4") { mime ->
                asked += mime
                false
            },
        )
        // Both the JOC and the plain E-AC-3 decoder count, as in DeviceCodecs.
        assertEquals(listOf("audio/eac3", "audio/eac3-joc"), asked)
    }

    @Test
    fun `dolby eac3 is kept when a platform decoder declares it`() {
        assertTrue(BiliClient.isAudioCodecPlayable("eac3", "audio/mp4") { it == "audio/eac3" })
        assertTrue(BiliClient.isAudioCodecPlayable("ec-3", "audio/mp4") { it == "audio/eac3-joc" })
        assertTrue(BiliClient.isAudioCodecPlayable("eac3", "audio/eac3") { true })
    }

    @Test
    fun `aac and flac do not consult the dolby decoder list`() {
        var asked = false
        val supports = { _: String ->
            asked = true
            false
        }
        assertTrue(BiliClient.isAudioCodecPlayable("aac", "audio/mp4", supports))
        assertTrue(BiliClient.isAudioCodecPlayable("flac", "audio/flac", supports))
        assertFalse("non-Dolby codecs must not need a MediaCodec query", asked)
    }
}
