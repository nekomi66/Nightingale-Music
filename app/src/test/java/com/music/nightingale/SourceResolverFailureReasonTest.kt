package com.music.nightingale

import com.music.nightingale.data.model.Song
import com.music.nightingale.data.sources.DeviceCodecs
import com.music.nightingale.data.sources.MusicSource
import com.music.nightingale.data.sources.SourceHealth
import com.music.nightingale.data.sources.SourceKind
import com.music.nightingale.data.sources.SourceResolver
import com.music.nightingale.data.sources.SourceStream
import com.music.nightingale.data.sources.StreamFormat
import com.music.nightingale.data.sources.StreamRequest
import com.music.nightingale.data.sources.TrackMatcher
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

/**
 * RES-001: a failed resolve must not collapse into a bare null. Playback gets
 * the last actionable reason (an HTTP error, a missing source, a preview-only
 * answer) so the player error and log can say why the track did not start.
 */
class SourceResolverFailureReasonTest {

    private companion object {
        const val TITLE = "Pano"
        const val ARTIST = "Artist"
    }

    @Before
    fun allowAtmosOff() {
        // Avoid probing the Android MediaCodec list from a JVM unit test.
        DeviceCodecs.forced = false
    }

    @After
    fun resetAtmos() {
        DeviceCodecs.forced = null
    }

    private fun target() = TrackMatcher.Target(TITLE, ARTIST, durationSec = null)

    private class FakeSource(
        override val displayName: String,
        override val configId: String = displayName,
        override val kind: SourceKind = SourceKind.ADDON,
        private val failure: Exception? = null,
        private val stream: SourceStream? = null,
    ) : MusicSource {
        override suspend fun health() = SourceHealth.Ok()

        override suspend fun search(
            query: String,
            limit: Int,
            waitForAll: Boolean,
            request: StreamRequest?,
            target: TrackMatcher.Target?,
        ): List<Song> {
            failure?.let { throw it }
            if (stream == null) return emptyList()
            return listOf(
                Song(
                    videoId = "row-1",
                    title = TITLE,
                    artist = ARTIST,
                    thumbnailUrl = null,
                    durationText = "2:00",
                ),
            )
        }

        override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? {
            failure?.let { throw it }
            return stream
        }
    }

    private fun okStream() = SourceStream(
        url = "https://cdn.example/track.mp3",
        format = StreamFormat(codec = "mp3", kbps = 320),
    )

    @Test
    fun `the pinned source failure is kept in the outcome`() = runBlocking {
        val source = FakeSource("TestSource", failure = IOException("HTTP 403 Forbidden"))
        val outcome = SourceResolver.resolveOutcome(
            active = listOf(source),
            configId = "TestSource",
            trackId = "1",
            target = target(),
            request = StreamRequest.Best,
        )
        assertTrue(outcome is SourceResolver.ResolveOutcome.Failure)
        val reason = (outcome as SourceResolver.ResolveOutcome.Failure).reason
        assertTrue("reason was: $reason", reason.contains("TestSource"))
        assertTrue("reason was: $reason", reason.contains("HTTP 403"))
    }

    @Test
    fun `a peer failure is kept when the pinned source has nothing`() = runBlocking {
        val pinned = FakeSource("Pinned")
        val peer = FakeSource("Peer", failure = IOException("HTTP 403 Forbidden"))
        val outcome = SourceResolver.resolveOutcome(
            active = listOf(pinned, peer),
            configId = "Pinned",
            trackId = "1",
            target = target(),
            request = StreamRequest.Best,
        )
        val reason = (outcome as SourceResolver.ResolveOutcome.Failure).reason
        assertTrue("reason was: $reason", reason.contains("Peer"))
        assertTrue("reason was: $reason", reason.contains("HTTP 403"))
    }

    @Test
    fun `no enabled source is named in the outcome`() = runBlocking {
        val outcome = SourceResolver.resolveOutcome(
            active = emptyList(),
            configId = "missing-source",
            trackId = "1",
            target = target(),
            request = StreamRequest.Best,
        )
        val reason = (outcome as SourceResolver.ResolveOutcome.Failure).reason
        assertTrue("reason was: $reason", reason.contains("missing-source"))
    }

    @Test
    fun `a successful resolve still returns the stream`() = runBlocking {
        val source = FakeSource("TestSource", stream = okStream())
        val outcome = SourceResolver.resolveOutcome(
            active = listOf(source),
            configId = "TestSource",
            trackId = "1",
            target = target(),
            request = StreamRequest.Best,
        )
        assertTrue(outcome is SourceResolver.ResolveOutcome.Success)
        val success = outcome as SourceResolver.ResolveOutcome.Success
        assertEquals("https://cdn.example/track.mp3", success.stream.url)
        assertEquals("TestSource", success.stream.sourceConfigId)
    }
}
