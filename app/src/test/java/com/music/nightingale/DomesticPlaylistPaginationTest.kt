package com.music.nightingale

import com.music.nightingale.data.neri.NeteaseClient
import com.music.nightingale.data.settings.AudioQuality
import com.music.nightingale.data.settings.DownloadQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DomesticPlaylistPaginationTest {

    @Test
    fun neteaseMissingPlaylistTrackIdsPreservesOrderAndExcludesPresentIds() {
        val allIds = listOf(101L, 102L, 103L, 104L, 105L, 106L)
        val present = mapOf(
            101L to "a",
            103L to "c",
            106L to "f",
        )
        val missing = NeteaseClient.missingPlaylistTrackIds(allIds, present)
        assertEquals(listOf(102L, 104L, 105L), missing)
    }

    @Test
    fun neteaseMissingPlaylistTrackIdsChunkingCoversLargePlaylists() {
        val allIds = (1L..750L).toList()
        val present = (1L..20L).associateWith { "t$it" }
        val missing = NeteaseClient.missingPlaylistTrackIds(allIds, present)
        assertEquals(730, missing.size)
        val chunks = missing.chunked(300)
        assertEquals(listOf(300, 300, 130), chunks.map { it.size })
        assertEquals(21L, chunks.first().first())
        assertEquals(750L, chunks.last().last())
    }

    @Test
    fun qualityDefaultsDoNotReferenceYouTubeGoogleOrOpus() {
        AudioQuality.entries.forEach { q ->
            val combined = "${q.detail} ${q.hourly}"
            assertFalse("Unexpected YouTube ref in $q: $combined", combined.contains("YouTube", ignoreCase = true))
            assertFalse("Unexpected Google ref in $q: $combined", combined.contains("Google", ignoreCase = true))
            assertFalse("Unexpected JioSaavn ref in $q: $combined", combined.contains("JioSaavn", ignoreCase = true))
            assertFalse("Unexpected Opus ref in $q: $combined", combined.contains("Opus", ignoreCase = true))
        }
        DownloadQuality.entries.forEach { q ->
            assertFalse("Unexpected YouTube ref in $q: ${q.detail}", q.detail.contains("YouTube", ignoreCase = true))
            assertFalse("Unexpected Opus ref in $q: ${q.detail}", q.detail.contains("Opus", ignoreCase = true))
        }
    }
}
