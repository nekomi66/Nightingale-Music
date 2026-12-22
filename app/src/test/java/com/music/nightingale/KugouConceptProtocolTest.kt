package com.music.nightingale

import com.music.nightingale.data.domestic.KugouAuthSnapshot
import com.music.nightingale.data.domestic.KugouGatewayFailure
import com.music.nightingale.data.domestic.KugouLoginVerification
import com.music.nightingale.data.domestic.KugouResult
import com.music.nightingale.data.domestic.KugouTrack
import com.music.nightingale.data.domestic.buildKugouGatewayRequest
import com.music.nightingale.data.domestic.buildKugouPlaylistTracksLegacyPayload
import com.music.nightingale.data.domestic.buildKugouPlaylistTracksV3Payload
import com.music.nightingale.data.domestic.buildKugouPrivUrlPayload
import com.music.nightingale.data.domestic.buildKugouUserPlaylistPayload
import com.music.nightingale.data.domestic.buildKugouV5QueryParams
import com.music.nightingale.data.domestic.classifyKugouGatewayException
import com.music.nightingale.data.domestic.classifyKugouGatewayResponse
import com.music.nightingale.data.domestic.kugouBitrateAllowed
import com.music.nightingale.data.domestic.kugouEffectiveVip
import com.music.nightingale.data.domestic.kugouFailProcessFlag
import com.music.nightingale.data.domestic.kugouIsDailyVipComplete
import com.music.nightingale.data.domestic.kugouPlaylistOutcome
import com.music.nightingale.data.domestic.kugouQrNickname
import com.music.nightingale.data.domestic.kugouRedactForLog
import com.music.nightingale.data.domestic.kugouSignAndroid
import com.music.nightingale.data.domestic.kugouTokenRefreshDue
import com.music.nightingale.data.domestic.parseKugouCookieOrPair
import com.music.nightingale.data.domestic.parseKugouLoginVerification
import com.music.nightingale.data.domestic.parseKugouPlaylistTracks
import com.music.nightingale.data.domestic.parseKugouPrivStream
import com.music.nightingale.data.domestic.parseKugouRewardResult
import com.music.nightingale.data.domestic.parseKugouSearchLists
import com.music.nightingale.data.domestic.parseKugouUserPlaylists
import com.music.nightingale.data.domestic.parseKugouV5Stream
import com.music.nightingale.data.domestic.planKugouQualities
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException

class KugouConceptProtocolTest {

    // ------------------------------------------------------------------
    // Search parsing (Suffix / nested SQ & HQ / VIP & trial flags)
    // ------------------------------------------------------------------

    @Test
    fun `v3 search keeps suffix, nested quality hashes and paid-trial flags`() {
        val body = """
            {"status":1,"data":{"lists":[
              {"FileName":"周杰伦 - 晴天","FileHash":"BASEHASH","OriSongName":"晴天","Suffix":"(Live)",
               "SingerName":"周杰伦","AlbumName":"叶惠美","AlbumID":"123","MixSongID":"456","Duration":269,
               "Image":"http://imge.kugou.com/stdmusic/{size}/cover.jpg",
               "SQ":{"Hash":"SQHASH","FileSize":31633244,"Privilege":10},
               "HQ":{"Hash":"HQHASH","FileSize":10792943,"Privilege":10},
               "PayType":3,"FailProcess":4,
               "trans_param":{"hash_offset":{"start_ms":0,"end_ms":60000}}}
            ]}}
        """.trimIndent()
        val track = parseKugouSearchLists(body).single()
        assertEquals("晴天 (Live)", track.title)
        assertEquals("周杰伦", track.artist)
        assertEquals("叶惠美", track.album)
        assertEquals("123", track.albumId)
        assertEquals("456", track.albumAudioId)
        assertEquals(269, track.durationSec)
        assertEquals("BASEHASH", track.hash)
        assertEquals("SQHASH", track.sqHash)
        assertEquals("HQHASH", track.hqHash)
        assertEquals("https://imgessl.kugou.com/stdmusic/480/cover.jpg", track.coverUrl)
        assertEquals(3, track.payType)
        assertEquals(4, track.failProcess)
        assertEquals(10, track.sqPrivilege)
        assertEquals(10, track.hqPrivilege)
        assertEquals(60000, track.hashOffsetEndMs)
        assertTrue(track.paid)
        assertTrue(track.vipRequired)
        assertTrue(track.trialOnly)
        assertTrue(track.sqNeedsVip)
        assertFalse(track.fullyPlayableWithoutVip)
    }

    @Test
    fun `free search row is not marked VIP or trial`() {
        val body = """
            {"data":{"lists":[{"FileName":"蓝心羽 - 晴天","FileHash":"FREEHASH","OriSongName":"晴天",
              "SingerName":"蓝心羽","PayType":0,"FailProcess":0,
              "SQ":{"Hash":"FSQ","Privilege":0}}]}}
        """.trimIndent()
        val track = parseKugouSearchLists(body).single()
        assertEquals("晴天", track.title)
        assertFalse(track.paid)
        assertFalse(track.vipRequired)
        assertFalse(track.trialOnly)
        assertTrue(track.fullyPlayableWithoutVip)
    }

    @Test
    fun `v2 flat quality hashes parse and an existing suffix is not duplicated`() {
        val body = """
            {"data":{"lists":[
              {"SongName":"晴天(Live)","Suffix":"(Live)","SingerName":"周杰伦","FileHash":"B",
               "SQFileHash":"S","HQFileHash":"H","Duration":269}
            ]}}
        """.trimIndent()
        val track = parseKugouSearchLists(body).single()
        assertEquals("晴天(Live)", track.title)
        assertEquals("S", track.sqHash)
        assertEquals("H", track.hqHash)
    }

    @Test
    fun `free copyright privilege 8 is not treated as VIP`() {
        val body = """
            {"data":{"lists":[{"SongName":"免费版权","FileHash":"H","SingerName":"A",
              "Privilege":8,"PayType":0,"FailProcess":0}]}}
        """.trimIndent()
        val track = parseKugouSearchLists(body).single()
        assertFalse(track.vipRequired)
        assertTrue(track.fullyPlayableWithoutVip)
    }

    // ------------------------------------------------------------------
    // Request construction
    // ------------------------------------------------------------------

    private val auth = KugouAuthSnapshot(
        token = "TOKEN",
        userid = "123456",
        dfid = "DFID",
        mid = "MID",
        vipType = 6,
        vipToken = "VTOKEN",
    )

    @Test
    fun `signed gateway request carries defaults, playlist query and a body signature`() {
        val body = buildKugouUserPlaylistPayload("123456", "TOKEN", 1, 50)
        val request = buildKugouGatewayRequest(
            auth = auth,
            path = "/v7/get_all_list",
            nowSec = 1_700_000_000L,
            method = "POST",
            extraParams = mapOf("plat" to "1", "userid" to "123456", "token" to "TOKEN"),
            jsonBody = body,
            routerHost = "cloudlist.service.kugou.com",
        )
        assertEquals("POST", request.method)
        assertEquals(body, request.body)
        assertEquals("application/json; charset=utf-8", request.contentType)
        assertEquals("cloudlist.service.kugou.com", request.headers["x-router"])
        assertEquals("DFID", request.headers["dfid"])
        assertEquals("MID", request.headers["mid"])
        assertEquals("1700000000", request.headers["clienttime"])
        assertEquals("1", request.queryParams["plat"])
        assertEquals("123456", request.queryParams["userid"])
        assertEquals("TOKEN", request.queryParams["token"])
        assertEquals("3116", request.queryParams["appid"])
        assertEquals("11440", request.queryParams["clientver"])
        val unsigned = request.queryParams - "signature"
        assertEquals(kugouSignAndroid(unsigned, body), request.queryParams["signature"])
        assertTrue(request.url.contains("signature="))
    }

    @Test
    fun `form body is signed exactly as sent instead of an empty body`() {
        val request = buildKugouGatewayRequest(
            auth = auth,
            path = "/example",
            nowSec = 1_700_000_000L,
            method = "POST",
            formBody = mapOf("a" to "1", "b" to "two words"),
        )
        assertNotNull(request.body)
        val unsigned = request.queryParams - "signature"
        assertEquals(kugouSignAndroid(unsigned, request.body!!), request.queryParams["signature"])
        assertTrue(request.body!!.startsWith("a=1&b=two+words"))
        assertFalse(
            kugouSignAndroid(unsigned, "") == request.queryParams["signature"],
        )
    }

    @Test
    fun `priv_url body keeps album_audio_id as a JSON string and sends the real VIP type`() {
        val payload = buildKugouPrivUrlPayload(
            hash = "HASH",
            albumAudioId = "32100650",
            qualities = listOf("flac", "320", "128"),
            token = "TOKEN",
            vipType = 0,
            vipToken = "VTOKEN",
            mid = "MID",
            userId = "0",
            trackerKey = "tracker-key",
            collectTimeMs = 123456789L,
        )
        val root = Json.parseToJsonElement(payload).jsonObject
        val resource = root["resource"]!!.jsonObject
        assertTrue(resource["album_audio_id"]!!.jsonPrimitive.isString)
        assertEquals("32100650", resource["album_audio_id"]!!.jsonPrimitive.content)
        assertEquals("HASH", resource["hash"]!!.jsonPrimitive.content)
        assertEquals(
            listOf("flac", "320", "128"),
            root["qualities"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals(0, root["vip"]!!.jsonPrimitive.int)
        assertEquals("0", root["userid"]!!.jsonPrimitive.content)
        assertEquals("TOKEN", root["token"]!!.jsonPrimitive.content)
        val tracker = root["tracker_param"]!!.jsonObject
        assertEquals("6", tracker["priv_vip_type"]!!.jsonPrimitive.content)
        assertEquals("VTOKEN", tracker["viptoken"]!!.jsonPrimitive.content)
        assertEquals("tracker-key", tracker["key"]!!.jsonPrimitive.content)
        // Even an invalid id is normalised to the safe "0" string.
        val invalid = buildKugouPrivUrlPayload(
            hash = "H", albumAudioId = "not-a-number", qualities = listOf("128"),
            token = "", vipType = 0, vipToken = "", mid = "M", userId = "0",
            trackerKey = "k", collectTimeMs = 1L,
        )
        val invalidResource = Json.parseToJsonElement(invalid).jsonObject["resource"]!!.jsonObject
        assertEquals("0", invalidResource["album_audio_id"]!!.jsonPrimitive.content)
    }

    @Test
    fun `playlist payloads match the reference field sets`() {
        val v7 = Json.parseToJsonElement(
            buildKugouUserPlaylistPayload("123456", "TOKEN", 1, 50),
        ).jsonObject
        assertEquals(123456L, v7["userid"]!!.jsonPrimitive.content.toLong())
        assertEquals("TOKEN", v7["token"]!!.jsonPrimitive.content)
        assertEquals(979, v7["total_ver"]!!.jsonPrimitive.int)
        assertEquals(2, v7["type"]!!.jsonPrimitive.int)
        assertEquals(1, v7["page"]!!.jsonPrimitive.int)
        assertEquals(50, v7["pagesize"]!!.jsonPrimitive.int)

        val v3 = Json.parseToJsonElement(
            buildKugouPlaylistTracksV3Payload("98765", "123456", "TOKEN", 1, 60, 0),
        ).jsonObject
        assertEquals("98765", v3["listid"]!!.jsonPrimitive.content)
        assertEquals("123456", v3["userid"]!!.jsonPrimitive.content)
        assertEquals(0, v3["type"]!!.jsonPrimitive.int)
        assertEquals(1, v3["page"]!!.jsonPrimitive.int)
        assertEquals(60, v3["pagesize"]!!.jsonPrimitive.int)
        assertEquals(1, v3["area_code"]!!.jsonPrimitive.int)
        assertEquals(1, v3["allplatform"]!!.jsonPrimitive.int)
        assertEquals(1, v3["show_cover"]!!.jsonPrimitive.int)
        assertEquals("TOKEN", v3["token"]!!.jsonPrimitive.content)

        val legacy = Json.parseToJsonElement(
            buildKugouPlaylistTracksLegacyPayload("collection_1_2", "123456", "TOKEN", 1, 60),
        ).jsonObject
        assertEquals("collection_1_2", legacy["global_collection_id"]!!.jsonPrimitive.content)
        assertEquals("TOKEN", legacy["token"]!!.jsonPrimitive.content)
        assertEquals(1, legacy["need_sort"]!!.jsonPrimitive.int)
        assertEquals("CloudMusic", legacy["module"]!!.jsonPrimitive.content)
    }

    @Test
    fun `v5 query keeps album ids numeric and sends the quality and hash`() {
        val query = buildKugouV5QueryParams(
            albumId = "12",
            hash = "HASH",
            quality = "128",
            albumAudioId = "34",
            trackerKey = "KEY",
        )
        assertEquals("12", query["album_id"])
        assertEquals("HASH", query["hash"])
        assertEquals("128", query["quality"])
        assertEquals("34", query["album_audio_id"])
        assertEquals("IsFreePart", query.keys.first { it.equals("IsFreePart", ignoreCase = true) })
        assertEquals("0", query["IsFreePart"])
        assertEquals("KEY", query["key"])
        assertEquals("1", query["area_code"])
    }

    // ------------------------------------------------------------------
    // Quality plan / bitrate ceiling
    // ------------------------------------------------------------------

    @Test
    fun `quality plan honours lossless, best and capped requests`() {
        assertEquals(
            listOf("flac", "320", "128"),
            planKugouQualities(true, null, "base", "sq", "hq").map { it.apiQuality },
        )
        assertEquals(
            listOf("320", "128"),
            planKugouQualities(false, null, "base", "sq", "hq").map { it.apiQuality },
        )
        assertEquals(
            listOf("320", "128"),
            planKugouQualities(true, 320, "base", "sq", "hq").map { it.apiQuality },
        )
        assertEquals(
            listOf("128"),
            planKugouQualities(false, 128, "base", "sq", "hq").map { it.apiQuality },
        )
        assertEquals(
            listOf("128"),
            planKugouQualities(true, 64, "base", "sq", "hq").map { it.apiQuality },
        )
        assertEquals(
            listOf("128"),
            planKugouQualities(true, 128, "base", "sq", "hq").map { it.apiQuality },
        )
        val lossless = planKugouQualities(true, null, "base", "sq", "hq")
        assertEquals("sq", lossless.first().hash)
        assertEquals("hq", lossless[1].hash)
        assertEquals("base", lossless[2].hash)
    }

    @Test
    fun `bitrate ceiling rejects higher tiers and the lowest tier is 128`() {
        assertTrue(kugouBitrateAllowed(128, false, 128))
        assertFalse(kugouBitrateAllowed(320, false, 128))
        assertFalse(kugouBitrateAllowed(320, false, 64))
        assertTrue(kugouBitrateAllowed(128, false, 64))
        assertFalse(kugouBitrateAllowed(1000, true, 320))
        assertTrue(kugouBitrateAllowed(1000, true, 1000))
    }

    // ------------------------------------------------------------------
    // Stream parsing (v6 and v5)
    // ------------------------------------------------------------------

    @Test
    fun `v6 stream keeps every tracker URL and preserves http`() {
        val body = """
            {"status":1,"data":[{"status":1,"fail_process":0,"info":{
              "tracker_type":"full","duration":269000,"filesize":4317292,"bitrate":128,"extname":"mp3",
              "tracker_url":[
                "http://fs.youthandroid2.kugou.com/a.mp3",
                "http://fs.youthandroid.kugou.com/a.mp3"
              ]
            }}]}
        """.trimIndent()
        val stream = parseKugouPrivStream(body, expectedDurationSec = 269)
        assertNotNull(stream)
        assertEquals("http://fs.youthandroid2.kugou.com/a.mp3", stream!!.url)
        assertEquals(listOf("http://fs.youthandroid.kugou.com/a.mp3"), stream.fallbackUrls)
        assertEquals(2, stream.allUrls.size)
        assertEquals(269, stream.durationSec)
        assertEquals(128, stream.bitrateKbps)
        assertEquals("mp3", stream.codec)
    }

    @Test
    fun `v6 rejects trial and blocked responses even without fail_process`() {
        val part = """
            {"data":[{"status":1,"fail_process":0,"info":{
              "tracker_type":"part","duration":269000,"bitrate":128,"extname":"mp3",
              "tracker_url":["http://fs.youthandroid2.kugou.com/p.mp3"]}}]}
        """.trimIndent()
        assertNull(parseKugouPrivStream(part, expectedDurationSec = 269))

        val fail = """
            {"data":[{"status":1,"fail_process":12,"info":{
              "tracker_type":"full","duration":269000,"bitrate":128,"extname":"mp3",
              "tracker_url":["http://fs.youthandroid2.kugou.com/p.mp3"]}}]}
        """.trimIndent()
        assertNull(parseKugouPrivStream(fail, expectedDurationSec = 269))

        val statusZero = """
            {"data":[{"status":0,"fail_process":0,"info":{
              "tracker_type":"full","duration":269000,"bitrate":128,"extname":"mp3",
              "tracker_url":["http://fs.youthandroid2.kugou.com/p.mp3"]}}]}
        """.trimIndent()
        assertNull(parseKugouPrivStream(statusZero, expectedDurationSec = 269))
    }

    @Test
    fun `v6 expected duration rejects a short full-metadata stream`() {
        val body = """
            {"data":[{"status":1,"fail_process":0,"info":{
              "tracker_type":"full","duration":60000,"filesize":960115,"bitrate":128,"extname":"mp3",
              "tracker_url":["http://fs.youthandroid2.kugou.com/short.mp3"]}}]}
        """.trimIndent()
        assertNull(parseKugouPrivStream(body, expectedDurationSec = 269))
    }

    @Test
    fun `v6 candidate selection respects the bitrate cap`() {
        val body = """
            {"data":[
              {"status":1,"fail_process":0,"info":{"tracker_type":"full","duration":269000,
                "bitrate":1000,"extname":"flac","tracker_url":["http://a/x.flac"]}},
              {"status":1,"fail_process":0,"info":{"tracker_type":"full","duration":269000,
                "bitrate":320,"extname":"mp3","tracker_url":["http://a/x320.mp3"]}},
              {"status":1,"fail_process":0,"info":{"tracker_type":"full","duration":269000,
                "bitrate":128,"extname":"mp3","tracker_url":["http://a/x128.mp3"]}}
            ]}
        """.trimIndent()
        assertEquals("http://a/x.flac", parseKugouPrivStream(body, 269, maxKbps = null)!!.url)
        assertEquals("http://a/x320.mp3", parseKugouPrivStream(body, 269, maxKbps = 320)!!.url)
        assertEquals("http://a/x128.mp3", parseKugouPrivStream(body, 269, maxKbps = 128)!!.url)
    }

    @Test
    fun `v5 stream uses seconds for timeLength and keeps url plus backupUrl`() {
        val body = """
            {"status":1,"timeLength":36036,"fileSize":4281379,"bitRate":128000,"extName":"mp3",
             "url":["http://fs.youthandroid2.kugou.com/a.mp3","http://fs.youthandroid.kugou.com/a.mp3"],
             "backupUrl":["http://fs.youthandroid.kugou.com/a.mp3"]}
        """.trimIndent()
        val stream = parseKugouV5Stream(body, expectedDurationSec = 0)
        assertNotNull(stream)
        assertEquals(36036, stream!!.durationSec)
        assertEquals("http://fs.youthandroid2.kugou.com/a.mp3", stream.url)
        assertEquals(listOf("http://fs.youthandroid.kugou.com/a.mp3"), stream.fallbackUrls)
        assertEquals(2, stream.allUrls.size)
        assertEquals(128, stream.bitrateKbps)
    }

    @Test
    fun `v5 rejects status 2 and non-numeric fail_process arrays`() {
        val statusTwo = """
            {"status":2,"fail_process":["pkg","buy"],"url":[]}
        """.trimIndent()
        assertNull(parseKugouV5Stream(statusTwo, expectedDurationSec = 0))
        assertEquals(-1, kugouFailProcessFlag(Json.parseToJsonElement("""["pkg","buy"]""")))
        val flagged = """
            {"status":1,"timeLength":269,"fileSize":4317292,"bitRate":128000,
             "url":["http://fs.youthandroid2.kugou.com/a.mp3"],"fail_process":["pkg","buy"]}
        """.trimIndent()
        assertNull(parseKugouV5Stream(flagged, expectedDurationSec = 0))
    }

    @Test
    fun `v5 cap filters a 320 stream when 128 was requested`() {
        val body = """
            {"status":1,"timeLength":176,"bitRate":320000,"extName":"mp3",
             "url":["http://fs.youthandroid2.kugou.com/a.mp3"]}
        """.trimIndent()
        assertEquals(320, parseKugouV5Stream(body, 0, maxKbps = null)!!.bitrateKbps)
        assertNull(parseKugouV5Stream(body, 0, maxKbps = 128))
    }

    // ------------------------------------------------------------------
    // User playlists
    // ------------------------------------------------------------------

    @Test
    fun `user playlist parser keeps listid and global collection id`() {
        val body = """
            {"status":1,"data":{"info":[
              {"listid":"11","list_create_gid":"collection_1_2","name":"我的歌单","count":3,
               "pic":"http://imge.kugou.com/stdmusic/{size}/p.jpg","type":0},
              {"listid":"1","global_collection_id":"collection_9","name":"我喜欢","count":5,"type":1}
            ]}}
        """.trimIndent()
        val playlists = parseKugouUserPlaylists(body)
        assertEquals(2, playlists.size)
        val mine = playlists[0]
        assertEquals("11", mine.id)
        assertEquals("collection_1_2", mine.globalCollectionId)
        assertEquals("我的歌单", mine.name)
        assertEquals(3, mine.count)
        assertEquals("https://imgessl.kugou.com/stdmusic/480/p.jpg", mine.coverUrl)
        assertFalse(mine.isLikeList)
        val liked = playlists[1]
        assertEquals("1", liked.id)
        assertEquals("collection_9", liked.globalCollectionId)
        assertTrue(liked.isLikeList)
    }

    @Test
    fun `playlist tracks parse old flat names and new nested structures`() {
        val body = """
            {"status":1,"data":{"info":[
              {"hash":"H1","mixsongid":"999","album_id":"88","name":"歌手A - 歌名A","timelen":269000,
               "cover":"http://imge.kugou.com/stdmusic/{size}/x.jpg"},
              {"hash":"H2","songname":"歌名B","singername":"歌手B","Suffix":"(Live)",
               "album_info":{"album_id":"77","album_name":"专辑B",
                 "sizable_cover":"http://imge.kugou.com/y.jpg"},
               "audio_info":{"hash":"H2","timelength":180000,"audio_id":"888",
                 "privilege":10,"pay_type":3,"fail_process":4}}
            ]}}
        """.trimIndent()
        val tracks = parseKugouPlaylistTracks(body)
        assertEquals(2, tracks.size)
        val old = tracks[0]
        assertEquals("H1", old.hash)
        assertEquals("999", old.albumAudioId)
        assertEquals("88", old.albumId)
        assertEquals("歌手A", old.artist)
        assertEquals("歌名A", old.title)
        assertEquals(269, old.durationSec)
        assertEquals("https://imgessl.kugou.com/stdmusic/480/x.jpg", old.coverUrl)
        val new = tracks[1]
        assertEquals("H2", new.hash)
        assertEquals("888", new.albumAudioId)
        assertEquals("77", new.albumId)
        assertEquals("歌手B", new.artist)
        assertEquals("歌名B (Live)", new.title)
        assertEquals("专辑B", new.album)
        assertEquals(180, new.durationSec)
        assertEquals("https://imgessl.kugou.com/y.jpg", new.coverUrl)
        assertTrue(new.vipRequired)
        assertTrue(new.paid)
        assertTrue(new.trialOnly)
    }

    @Test
    fun `playlist outcome distinguishes failure, empty and success`() {
        val ok = classifyKugouGatewayResponse(200, """{"status":1,"data":{}}""")
        val failed = classifyKugouGatewayResponse(
            200,
            """{"status":0,"error_code":20010,"message":"param error"}""",
        )
        assertTrue(kugouPlaylistOutcome(ok, emptyList<Int>()) is KugouResult.Empty)
        assertTrue(kugouPlaylistOutcome(failed, emptyList<Int>()) is KugouResult.Failed)
        assertTrue(kugouPlaylistOutcome(ok, listOf(1)) is KugouResult.Success)
    }

    // ------------------------------------------------------------------
    // Gateway result, rewards, auth verification and safe logs
    // ------------------------------------------------------------------

    @Test
    fun `gateway response classification keeps bodies for HTTP and API failures`() {
        val api = classifyKugouGatewayResponse(
            200,
            """{"status":0,"error_code":20010,"message":"param error, unmarshal failed."}""",
        )
        assertEquals(KugouGatewayFailure.API, api.failure)
        assertEquals(200, api.httpStatus)
        assertEquals(0, api.apiStatus)
        assertEquals(20010, api.errorCode)
        assertEquals("param error, unmarshal failed.", api.errorMessage)
        assertNotNull(api.body)
        assertFalse(api.isSuccess)

        val http = classifyKugouGatewayResponse(
            500,
            """{"status":0,"error_code":500,"msg":"boom"}""",
        )
        assertEquals(KugouGatewayFailure.HTTP, http.failure)
        assertEquals(500, http.httpStatus)
        assertEquals(500, http.errorCode)
        assertNotNull(http.body)

        val success = classifyKugouGatewayResponse(200, """{"status":1,"error_code":0,"data":{}}""")
        assertTrue(success.isSuccess)
        assertNull(success.failure)

        assertEquals(
            KugouGatewayFailure.PARSE,
            classifyKugouGatewayResponse(200, "<html>blocked</html>").failure,
        )
        assertEquals(KugouGatewayFailure.PARSE, classifyKugouGatewayResponse(200, "  ").failure)
    }

    @Test
    fun `gateway exceptions classify timeout and network without leaking tokens`() {
        val timeout = classifyKugouGatewayException(SocketTimeoutException("timeout"))
        assertEquals(KugouGatewayFailure.TIMEOUT, timeout.failure)
        assertNull(timeout.httpStatus)

        val network = classifyKugouGatewayException(
            java.io.IOException("failed https://gateway.kugou.com/v5/url?token=SECRET&userid=1"),
        )
        assertEquals(KugouGatewayFailure.NETWORK, network.failure)
        assertFalse(network.failureMessage.orEmpty().contains("SECRET"))
    }

    @Test
    fun `auth failure codes are recognized`() {
        val expired = classifyKugouGatewayResponse(200, """{"status":0,"error_code":20017}""")
        assertTrue(expired.authInvalid)
        val errcode = classifyKugouGatewayResponse(200, """{"status":0,"errcode":20018}""")
        assertTrue(errcode.authInvalid)
        assertEquals(20018, errcode.errorCode)
        val forbidden = classifyKugouGatewayResponse(403, "forbidden")
        assertTrue(forbidden.authInvalid)
        val ok = classifyKugouGatewayResponse(200, """{"status":1,"error_code":0}""")
        assertFalse(ok.authInvalid)
    }

    @Test
    fun `reward parsing keeps Kugou business codes and transport failures distinct`() {
        val claimed = parseKugouRewardResult(
            classifyKugouGatewayResponse(200, """{"status":0,"error_code":130012}"""),
        )
        assertEquals(0, claimed.status)
        assertEquals(130012, claimed.code)

        val exhausted = parseKugouRewardResult(
            classifyKugouGatewayResponse(200, """{"status":0,"error_code":30002}"""),
        )
        assertEquals(30002, exhausted.code)

        val noResponse = parseKugouRewardResult(
            classifyKugouGatewayException(SocketTimeoutException("timeout")),
        )
        assertEquals(-1, noResponse.code)
        assertEquals("请求未返回", noResponse.message)

        val html = parseKugouRewardResult(classifyKugouGatewayResponse(500, "<html>down</html>"))
        assertTrue(html.message.contains("HTTP 500"))

        val jsonError = parseKugouRewardResult(
            classifyKugouGatewayResponse(500, """{"status":0,"error_code":500,"msg":"boom"}"""),
        )
        assertEquals(500, jsonError.code)
        assertEquals("boom", jsonError.message)
    }

    @Test
    fun `daily VIP completion keeps partial ad failures retryable`() {
        assertTrue(kugouIsDailyVipComplete(true, 8, false, null))
        assertTrue(kugouIsDailyVipComplete(true, 3, true, null))
        assertTrue(kugouIsDailyVipComplete(true, 0, true, null))
        assertFalse(kugouIsDailyVipComplete(true, 2, false, "第3次失败"))
        assertFalse(kugouIsDailyVipComplete(true, 0, false, null))
        assertFalse(kugouIsDailyVipComplete(false, 8, false, null))
    }

    @Test
    fun `login verification accepts valid auth and rejects invalid or unavailable checks`() {
        val valid = parseKugouLoginVerification(
            classifyKugouGatewayResponse(
                200,
                """{"status":1,"error_code":0,"data":{"valid":1,"auth":"a:b","nickname":"小雨","vip_type":6}}""",
            ),
            expectedUserid = "123",
        )
        assertTrue(valid is KugouLoginVerification.Valid)
        assertEquals("小雨", (valid as KugouLoginVerification.Valid).nickname)
        assertEquals(6, valid.vipType)

        val invalid = parseKugouLoginVerification(
            classifyKugouGatewayResponse(200, """{"status":0,"error_code":20017}"""),
        )
        assertTrue(invalid is KugouLoginVerification.Invalid)
        assertEquals(20017, (invalid as KugouLoginVerification.Invalid).code)

        val noAuth = parseKugouLoginVerification(
            classifyKugouGatewayResponse(200, """{"status":1,"data":{"valid":0}}"""),
        )
        assertTrue(noAuth is KugouLoginVerification.Invalid)

        val network = parseKugouLoginVerification(
            classifyKugouGatewayException(java.io.IOException("down")),
        )
        assertTrue(network is KugouLoginVerification.Unavailable)

        val wrongUser = parseKugouLoginVerification(
            classifyKugouGatewayResponse(
                200,
                """{"status":1,"data":{"valid":1,"auth":"a:b","userid":"999"}}""",
            ),
            expectedUserid = "123",
        )
        assertTrue(wrongUser is KugouLoginVerification.Invalid)
    }

    @Test
    fun `log redaction removes tokens, signatures and URL queries`() {
        val text = "GET https://gateway.kugou.com/v5/url?token=SECRET&userid=1 failed " +
            "token=SECRET2&signature=SIG p=PORTRAIT"
        val redacted = kugouRedactForLog(text)
        assertFalse(redacted.contains("SECRET"))
        assertFalse(redacted.contains("SIG"))
        assertFalse(redacted.contains("PORTRAIT"))
        assertTrue(redacted.contains("https://gateway.kugou.com/v5/url?***"))
    }

    // ------------------------------------------------------------------
    // Cookie parsing, QR nickname, token timing
    // ------------------------------------------------------------------

    @Test
    fun `compound cookie credentials are never mixed with stale independent cookies`() {
        // Compound has token but no userid: must not borrow the old independent uid.
        assertNull(parseKugouCookieOrPair("token=NEWT; userid=OLD; KuGoo=t=NEWT"))
        // Compound has userid but no token: must not borrow the old independent token.
        assertNull(parseKugouCookieOrPair("token=OLD; userid=OLD; KuGoo=KugooID=NEW"))
    }

    @Test
    fun `complete compound cookie wins over independent leftovers`() {
        val parsed = parseKugouCookieOrPair("KuGoo=KugooID=NEW&t=NEWT; t=OLD; userid=OLD")
        assertNotNull(parsed)
        assertEquals("NEW", parsed!!.userid)
        assertEquals("NEWT", parsed.token)
    }

    @Test
    fun `composite cookie is decoded exactly once`() {
        val parsed = parseKugouCookieOrPair("KuGoo=KugooID=123&t=abc%2525def")
        assertNotNull(parsed)
        assertEquals("abc%25def", parsed!!.token)
        val plus = parseKugouCookieOrPair(
            "KuGoo=KugooID=123&t=a%2Bb&NickName=%E5%BC%A0%E4%B8%89",
        )
        assertNotNull(plus)
        assertEquals("a+b", plus!!.token)
        assertEquals("张三", plus.nickname)
    }

    @Test
    fun `userid colon token is accepted even when token contains equals or percent escapes`() {
        val withEquals = parseKugouCookieOrPair("123:abc=")
        assertNotNull(withEquals)
        assertEquals("123", withEquals!!.userid)
        assertEquals("abc=", withEquals.token)

        val encoded = parseKugouCookieOrPair("123:abc%2Fdef")
        assertNotNull(encoded)
        assertEquals("abc/def", encoded!!.token)

        val cookie = parseKugouCookieOrPair("token=abc=; userid=123")
        assertNotNull(cookie)
        assertEquals("abc=", cookie!!.token)
        assertEquals("123", cookie.userid)
    }

    @Test
    fun `independent cookie pair still works when no compound credentials exist`() {
        val parsed = parseKugouCookieOrPair("token=abc; userid=123; dfid=DF; nickname=小明")
        assertNotNull(parsed)
        assertEquals("abc", parsed!!.token)
        assertEquals("123", parsed.userid)
        assertEquals("DF", parsed.dfid)
        assertEquals("小明", parsed.nickname)
    }

    @Test
    fun `qr nickname keeps the stored name only for the same account`() {
        assertEquals("真实昵称", kugouQrNickname("", "10001", "真实昵称", "10001"))
        assertEquals("", kugouQrNickname("", "10001", "真实昵称", "20002"))
        assertEquals("", kugouQrNickname("", "", "", "20002"))
        assertEquals("新昵称", kugouQrNickname("新昵称", "10001", "旧昵称", "20002"))
    }

    @Test
    fun `token refresh is due when absent or six days old`() {
        val now = 1_000_000_000_000L
        assertTrue(kugouTokenRefreshDue(0L, now))
        assertFalse(kugouTokenRefreshDue(now - 5 * 24 * 3600_000L, now))
        assertTrue(kugouTokenRefreshDue(now - 6 * 24 * 3600_000L, now))
    }

    @Test
    fun `effective VIP never promotes a non-VIP logged-in account`() {
        assertEquals(0, kugouEffectiveVip(true, 0))
        assertEquals(6, kugouEffectiveVip(true, 6))
        assertEquals(0, kugouEffectiveVip(false, 6))
    }
}
