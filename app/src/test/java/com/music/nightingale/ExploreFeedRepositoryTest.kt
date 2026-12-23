package com.music.nightingale

import com.music.nightingale.data.domestic.ExploreFeedItem
import com.music.nightingale.data.domestic.ExploreFeedRepository
import com.music.nightingale.data.domestic.ExploreFeedSource
import com.music.nightingale.data.domestic.parseKugouRecommendList
import com.music.nightingale.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExploreFeedRepositoryTest {

    private fun song(id: String, title: String, artist: String) = Song(
        videoId = id,
        title = title,
        artist = artist,
        thumbnailUrl = null,
    )

    @Test
    fun sourceFromKeyHandlesAllValuesAndFallback() {
        assertEquals(ExploreFeedSource.MIXED, ExploreFeedSource.fromKey(null))
        assertEquals(ExploreFeedSource.MIXED, ExploreFeedSource.fromKey("unknown"))
        assertEquals(ExploreFeedSource.SODA, ExploreFeedSource.fromKey("soda"))
        assertEquals(ExploreFeedSource.NETEASE, ExploreFeedSource.fromKey("NETEASE"))
        assertEquals(ExploreFeedSource.KUGOU, ExploreFeedSource.fromKey(" kugou "))
    }

    @Test
    fun interleaveAlternatesSourcesAndDeduplicatesAcrossPlatforms() {
        val soda = listOf(
            ExploreFeedItem(song("s1", "哪里都是你", "队长"), ExploreFeedSource.SODA, "汽水"),
            ExploreFeedItem(song("s2", "晴天", "周杰伦"), ExploreFeedSource.SODA, "汽水"),
        )
        val netease = listOf(
            ExploreFeedItem(song("n1", "哪里都是你 (Live)", "队长"), ExploreFeedSource.NETEASE, "网易云"),
            ExploreFeedItem(song("n2", "晴天", "周杰伦"), ExploreFeedSource.NETEASE, "网易云"), // duplicate of s2
            ExploreFeedItem(song("n3", "夜曲", "周杰伦"), ExploreFeedSource.NETEASE, "网易云"),
        )
        val kugou = listOf(
            ExploreFeedItem(song("k1", "稻香", "周杰伦"), ExploreFeedSource.KUGOU, "酷狗"),
        )

        val merged = ExploreFeedRepository.interleave(listOf(soda, netease, kugou), limit = 10)
        assertEquals(listOf("s1", "n1", "k1", "s2", "n3"), merged.map { it.song.videoId })
    }

    @Test
    fun parseKugouRecommendListHandlesEverydayAndRankShapes() {
        val everydayJson = """
            {
              "status": 1,
              "data": {
                "song_list": [
                  {
                    "hash": "AABBCC112233",
                    "songname": "孤勇者",
                    "author_name": "陈奕迅",
                    "album_name": "孤勇者",
                    "timelength": 256000
                  }
                ]
              }
            }
        """.trimIndent()
        val everyday = parseKugouRecommendList(everydayJson)
        assertEquals(1, everyday.size)
        assertEquals("孤勇者", everyday[0].title)
        assertEquals("陈奕迅", everyday[0].artist)
        assertEquals(256, everyday[0].durationSec)

        val rankJson = """
            {
              "status": 1,
              "data": {
                "info": [
                  {
                    "hash": "DDEEFF445566",
                    "filename": "队长 - 哪里都是你",
                    "duration": 223
                  }
                ]
              }
            }
        """.trimIndent()
        val rank = parseKugouRecommendList(rankJson)
        assertEquals(1, rank.size)
        assertEquals("哪里都是你", rank[0].title)
        assertEquals("队长", rank[0].artist)
        assertTrue(rank[0].hash == "DDEEFF445566")
    }

    @Test
    fun sessionPersistenceTracksHeardKeysAndActiveIndex() {
        com.music.nightingale.data.domestic.ExploreFeedSession.resetForTest()
        val items = listOf(
            ExploreFeedItem(song("id1", "歌A", "歌手1"), ExploreFeedSource.NETEASE, "网易云"),
            ExploreFeedItem(song("id2", "歌B", "歌手2"), ExploreFeedSource.KUGOU, "酷狗"),
            ExploreFeedItem(song("id3", "歌C", "歌手3"), ExploreFeedSource.SODA, "汽水"),
        )
        com.music.nightingale.data.domestic.ExploreFeedSession.update {
            it.copy(source = ExploreFeedSource.MIXED, items = items, activeIndex = 0, nextPage = 2)
        }
        com.music.nightingale.data.domestic.ExploreFeedSession.setActiveIndex(2)
        val snap = com.music.nightingale.data.domestic.ExploreFeedSession.state.value
        assertEquals(2, snap.activeIndex)
        assertTrue(ExploreFeedRepository.dedupKey("歌C", "歌手3") in snap.seenKeys)
        assertEquals(25, com.music.nightingale.data.domestic.ExploreFeedSession.AUTO_REFRESH_AT_TRACK)
    }

    @Test
    fun trackMatcherRejectsPianoRearrangeForOriginalSong() {
        val target = com.music.nightingale.data.sources.TrackMatcher.Target(
            title = "桃源郷で救済を (feat. 桃寝ちのい)",
            artist = "ぺぽよ",
            durationSec = 210,
        )
        val pianoCover = song("cover1", "桃源郷で救済を (piano rearrange)", "ぺぽよ")
        val score = com.music.nightingale.data.sources.TrackMatcher.score(pianoCover, target)
        assertEquals(null, score)
    }

    @Test
    fun localMediaRepositoryExcludesExactAndNestedFoldersOnly() {
        val excluded = setOf("/storage/emulated/0/FL Studio Mobile")
        assertTrue(
            com.music.nightingale.data.LocalMediaRepository.isExcludedFolder(
                "/storage/emulated/0/FL Studio Mobile/kick.wav",
                excluded,
            ),
        )
        assertTrue(
            com.music.nightingale.data.LocalMediaRepository.isExcludedFolder(
                "/storage/emulated/0/FL Studio Mobile/My Samples/synth.mp3",
                excluded,
            ),
        )
        assertTrue(
            !com.music.nightingale.data.LocalMediaRepository.isExcludedFolder(
                "/storage/emulated/0/FL Studio Mobile Exports/song.flac",
                excluded,
            ),
        )
        assertTrue(
            !com.music.nightingale.data.LocalMediaRepository.isExcludedFolder(
                "/storage/emulated/0/Music/song.flac",
                excluded,
            ),
        )
    }
}
