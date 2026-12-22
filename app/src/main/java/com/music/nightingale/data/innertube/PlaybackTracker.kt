package com.music.nightingale.data.innertube

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Legacy YouTube play-history reporter.
 *
 * YouTube history and its stats endpoints are removed from this build, so
 * this object keeps only the public contract its callers still compile
 * against. Listening history for the app itself is recorded by
 * ListeningRecorder/ListeningStats instead.
 */
object PlaybackTracker {

    private val _registeredPlays = MutableStateFlow(0)

    /** Never bumped any more; retained for the home-feed observer. */
    val registeredPlays: StateFlow<Int> = _registeredPlays.asStateFlow()

    fun onPlaying(videoId: String) = Unit

    fun onVersionSwapped(fromVideoId: String, toVideoId: String) = Unit

    fun onTrackChanged(positionSeconds: Long) = Unit

    fun onProgress(videoId: String, positionSeconds: Long) = Unit

    fun onPlaybackFinished(positionSeconds: Long) = Unit
}
