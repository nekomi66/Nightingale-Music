package com.music.nightingale

import com.music.nightingale.data.domestic.domesticCookieMarker
import com.music.nightingale.data.domestic.domesticCookieValue
import com.music.nightingale.data.domestic.mergeDomesticCookies
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DomesticLoginSupportTest {

    @Test
    fun `first cookie source wins so a stale domain cannot overwrite a fresh session`() {
        val merged = mergeDomesticCookies(
            listOf(
                "sessionid=fresh; ttwid=new",
                "sessionid=old; sid_tt=old_tt",
                "   ",
                "sessionid=; ttwid=old_twid",
            ),
        )
        assertTrue(merged.contains("sessionid=fresh"))
        assertFalse(merged.contains("sessionid=old"))
        assertTrue(merged.contains("ttwid=new"))
        assertFalse(merged.contains("ttwid=old_twid"))
        assertTrue(merged.contains("sid_tt=old_tt"))
    }

    @Test
    fun `empty values are skipped and do not mask a later non-empty cookie`() {
        val merged = mergeDomesticCookies(
            listOf("sessionid=; sid_tt=; other=1", "sessionid=good; sid_tt=good_ss"),
        )
        assertTrue(merged.contains("sessionid=good"))
        assertTrue(merged.contains("sid_tt=good_ss"))
        assertTrue(merged.contains("other=1"))
    }

    @Test
    fun `compound KuGoo cookie still expands missing token and userid`() {
        val merged = mergeDomesticCookies(
            listOf("KuGoo=token=abc&userid=42&t=xyz; foo=bar"),
        )
        assertTrue(merged.contains("token=abc"))
        assertTrue(merged.contains("userid=42"))
        assertTrue(merged.contains("t=xyz"))
        assertTrue(merged.contains("foo=bar"))
    }

    @Test
    fun `KuGoo expansion does not overwrite an explicitly supplied cookie`() {
        val merged = mergeDomesticCookies(
            listOf("token=direct; userid=7", "KuGoo=token=compound&userid=99&t=fromjar"),
        )
        assertTrue(merged.contains("token=direct"))
        assertTrue(merged.contains("userid=7"))
        assertFalse(merged.contains("token=compound"))
        assertTrue(merged.contains("t=fromjar"))
    }

    @Test
    fun `cookie value lookup is case insensitive`() {
        val header = "MUSIC_U=abc123; __csrf=csrf; SESSDATA=sess"
        assertEquals("abc123", domesticCookieValue(header, "music_u"))
        assertEquals("sess", domesticCookieValue(header, "SESSDATA"))
        assertEquals("", domesticCookieValue(header, "missing"))
    }

    @Test
    fun `marker skips zero values and returns the first identity cookie`() {
        val header = "userid=0; KugooID=12345; token=tok"
        assertEquals(
            "KugooID=12345",
            domesticCookieMarker(header, listOf("userid", "KugooID", "token")),
        )
        assertEquals("", domesticCookieMarker("userid=0", listOf("userid")))
    }
}
