package com.music.nightingale.data.sources

import com.music.nightingale.data.model.Song

/**
 * Disabled placeholder for YouTubeSource — YouTube Music playback is removed in this build.
 */
class YouTubeSource(
    override val config: SourceConfig,
) : MusicSource, SourceRegistry.ConfigBacked {

    override val configId: String get() = config.id
    override val kind: SourceKind get() = SourceKind.YOUTUBE
    override val displayName: String get() = config.label.ifBlank { SourceKind.YOUTUBE.label }

    override suspend fun health(): SourceHealth =
        SourceHealth.Unreachable("YouTube Music playback is removed")

    override suspend fun search(
        query: String,
        limit: Int,
        waitForAll: Boolean,
        request: StreamRequest?,
        target: TrackMatcher.Target?,
    ): List<Song> = emptyList()

    override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? = null
}
