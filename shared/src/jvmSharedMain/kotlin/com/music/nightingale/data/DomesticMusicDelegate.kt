package com.music.nightingale.data

import com.music.nightingale.data.model.ArtistPage
import com.music.nightingale.data.model.HomeFeed
import com.music.nightingale.data.model.HomeShelf
import com.music.nightingale.data.model.KeyedMix
import com.music.nightingale.data.model.LibraryPage
import com.music.nightingale.data.model.MoodGenreSection
import com.music.nightingale.data.model.SearchFilter
import com.music.nightingale.data.model.ShelfItem
import com.music.nightingale.data.model.Song
import com.music.nightingale.data.model.WatchTarget

/**
 * Domestic China music backend delegate (Netease Cloud Music + Bilibili + Navidrome + Local Library)
 * injected into [YtMusicRepository] at application startup so every Home, Radio, Explore,
 * Moods/Genres, Search, Artist, Playlist, and Recommendation surface operates 100% in mainland
 * China without YouTube Music or Google network access.
 */
interface DomesticMusicDelegate {
    suspend fun home(): HomeFeed
    suspend fun homeRecentlyPlayed(): HomeShelf?
    suspend fun homeSupplement(browseId: String): List<HomeShelf>
    suspend fun quickPicks(excludeSongIds: Set<String>): List<Song>
    suspend fun moodAndGenres(): List<MoodGenreSection>
    suspend fun moodGenreShelves(browseId: String, params: String?): List<HomeShelf>
    suspend fun searchPage(query: String, filter: SearchFilter): YtMusicRepository.SearchPage
    suspend fun searchSuggestions(input: String): List<String>
    suspend fun searchTypeahead(input: String): YtMusicRepository.SearchPage
    suspend fun radio(videoId: String): List<Song>
    suspend fun findArtistPageId(name: String): String?
    suspend fun trackLinks(videoId: String): Song?
    suspend fun browseSongs(browseId: String): YtMusicRepository.SongPage
    suspend fun artistPage(browseId: String): ArtistPage
    suspend fun watchQueue(target: WatchTarget): List<Song>
    suspend fun mixedForYou(): List<ShelfItem>
    suspend fun mixedForYouKeyed(): List<KeyedMix>
    suspend fun library(): LibraryPage
    suspend fun recentHistory(): List<Song>
}
