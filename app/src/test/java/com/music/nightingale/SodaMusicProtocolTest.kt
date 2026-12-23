package com.music.nightingale

import com.music.nightingale.data.domestic.advanceSodaFeedState
import com.music.nightingale.data.domestic.buildSodaFeedRequestBody
import com.music.nightingale.data.domestic.buildSodaH5TrackQuery
import com.music.nightingale.data.domestic.buildSodaPlaylistDetailBody
import com.music.nightingale.data.domestic.buildSodaQrCreateUrl
import com.music.nightingale.data.domestic.buildSodaQrPollForm
import com.music.nightingale.data.domestic.buildSodaQrPollUrl
import com.music.nightingale.data.domestic.buildSodaSearchQuery
import com.music.nightingale.data.domestic.buildSodaUserPlaylistsQuery
import com.music.nightingale.data.domestic.classifySodaQrPoll
import com.music.nightingale.data.domestic.evaluateSodaEntitlement
import com.music.nightingale.data.domestic.isTrustedSodaCallbackHost
import com.music.nightingale.data.domestic.parseSodaApiError
import com.music.nightingale.data.domestic.parseSodaFeedResponse
import com.music.nightingale.data.domestic.parseSodaPlaylistDetailResponse
import com.music.nightingale.data.domestic.parseSodaQrCreateResponse
import com.music.nightingale.data.domestic.parseSodaSearchResponse
import com.music.nightingale.data.domestic.parseSodaUserPlaylistsResponse
import com.music.nightingale.data.domestic.resolveSodaCallbackUrl
import com.music.nightingale.data.domestic.sodaAbsorbCookies
import com.music.nightingale.data.domestic.sodaFeedStateFor
import com.music.nightingale.data.domestic.SodaQrStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

class SodaMusicProtocolTest {

    // ---- QR create / poll / cookie jar -------------------------------------

    @Test
    fun `qr create keeps official qrcode_index_url verbatim and returns token`() {
        val body = """
            {"status_code":0,"data":{"token":"tok123",
             "qrcode_index_url":"https://www.qishui.com/ucenter_web/app/sdk-next?token=abc&uc_sdk=scan-auth",
             "is_frontier":false,"expire_time":1700000000}}
        """.trimIndent()
        val parsed = parseSodaQrCreateResponse(body)
        assertTrue(parsed.ok)
        assertEquals("tok123", parsed.token)
        assertEquals(
            "https://www.qishui.com/ucenter_web/app/sdk-next?token=abc&uc_sdk=scan-auth",
            parsed.scanContent,
        )
        assertFalse(parsed.isFrontier)
        assertEquals(1700000000L, parsed.expireAtSec)
    }

    @Test
    fun `qr create rejects a response without token`() {
        val parsed = parseSodaQrCreateResponse("""{"status_code":0,"data":{"token":""}}""")
        assertFalse(parsed.ok)
        assertTrue(parsed.errorMessage.contains("登录二维码"))
    }

    @Test
    fun `qr urls and poll form pin iid is_new_login and is_frontier`() {
        val create = buildSodaQrCreateUrl("iid-1", deviceId = "dev-1", cdid = "cdid-1")
        assertTrue(create.startsWith("https://api.qishui.com/passport/web/get_qrcode/?"))
        assertTrue(create.contains("iid=iid-1"))
        assertTrue(create.contains("device_id=dev-1"))
        assertTrue(create.contains("cdid=cdid-1"))
        assertTrue(create.contains("device_platform=PC"))
        assertTrue(create.contains("version_name=3.7.0"))
        assertTrue(create.contains("passport_jssdk_version=4.2.3"))
        assertTrue(create.contains("passport_jssdk_type=lite"))
        assertTrue(create.contains("account_sdk_source=web"))
        assertTrue(create.contains("is_new_login=1"))

        val poll = buildSodaQrPollUrl("iid-1", deviceId = "dev-1", cdid = "cdid-1")
        assertTrue(poll.startsWith("https://api.qishui.com/passport/web/check_qrconnect/?"))
        assertTrue(poll.contains("iid=iid-1"))
        assertTrue(poll.contains("device_id=dev-1"))
        assertTrue(poll.contains("cdid=cdid-1"))
        assertTrue(poll.contains("account_sdk_source=web"))

        val form = buildSodaQrPollForm("tok123")
        assertEquals("true", form["is_frontier"])
        assertEquals("tok123", form["token"])
        assertEquals("1", form["is_new_login"])
        assertEquals("false", form["need_logo"])
    }

    @Test
    fun `qr status maps waiting scanned confirmed expired`() {
        val none = emptyMap<String, String>()
        assertEquals(
            SodaQrStatus.WAITING,
            classifySodaQrPoll("""{"status_code":0,"data":{"status":"1"}}""", none, none).status,
        )
        assertEquals(
            SodaQrStatus.WAITING,
            classifySodaQrPoll("""{"status_code":0,"data":{"status":"new"}}""", none, none).status,
        )
        assertEquals(
            SodaQrStatus.SCANNED,
            classifySodaQrPoll("""{"status_code":0,"data":{"status":"2"}}""", none, none).status,
        )
        assertEquals(
            SodaQrStatus.SCANNED,
            classifySodaQrPoll("""{"status_code":0,"data":{"status":"scanned"}}""", none, none).status,
        )
        assertEquals(
            SodaQrStatus.CONFIRMED,
            classifySodaQrPoll("""{"status_code":0,"data":{"status":"3"}}""", none, none).status,
        )
        assertEquals(
            SodaQrStatus.CONFIRMED,
            classifySodaQrPoll("""{"status_code":0,"data":{"logged_in":true}}""", none, none).status,
        )
        assertEquals(
            SodaQrStatus.EXPIRED,
            classifySodaQrPoll("""{"status_code":0,"data":{"status":"expired"}}""", none, none).status,
        )
        assertEquals(
            SodaQrStatus.EXPIRED,
            classifySodaQrPoll("""{"data":{"error_code":2}}""", none, none).status,
        )
    }

    @Test
    fun `error 7 wins only when no new session cookie accompanies it`() {
        val none = emptyMap<String, String>()
        val rate = classifySodaQrPoll(
            """{"data":{"error_code":7,"description":"busy"}}""",
            none,
            none,
        )
        assertEquals(SodaQrStatus.RATE_LIMITED, rate.status)
        assertEquals(7, rate.errorCode)

        val withSession = classifySodaQrPoll(
            """{"data":{"error_code":7,"description":"busy"}}""",
            mapOf("sessionid" to "fresh-session", "ttwid" to "dev"),
            none,
        )
        assertEquals(SodaQrStatus.CONFIRMED, withSession.status)
    }

    @Test
    fun `an unchanged stale session cookie does not count as confirmation`() {
        val initial = mapOf("sessionid" to "old-session")
        val decision = classifySodaQrPoll(
            """{"data":{"status":"2"}}""",
            mapOf("sessionid" to "old-session"),
            initial,
        )
        assertEquals(SodaQrStatus.SCANNED, decision.status)
    }

    @Test
    fun `verification required and malformed responses are explicit`() {
        val none = emptyMap<String, String>()
        assertEquals(
            SodaQrStatus.VERIFICATION_REQUIRED,
            classifySodaQrPoll("""{"data":{"error_code":2046}}""", none, none).status,
        )
        assertEquals(
            SodaQrStatus.ERROR,
            classifySodaQrPoll("", none, none, httpCode = 500).status,
        )
        assertEquals(
            SodaQrStatus.CONFIRMED,
            classifySodaQrPoll(
                "",
                none,
                none,
                redirected = true,
                location = "https://sso.douyin.com/callback",
                httpCode = 302,
            ).status,
        )
    }

    @Test
    fun `cookie jar absorbs set-cookie and removes expired ones`() {
        val jar = sodaAbsorbCookies(
            emptyMap(),
            listOf(
                "sessionid=abc; Path=/; Domain=.qishui.com",
                "ttwid=t1; Path=/",
                "sid_tt=; Max-Age=0",
            ),
        )
        assertEquals("abc", jar["sessionid"])
        assertEquals("t1", jar["ttwid"])
        assertFalse(jar.containsKey("sid_tt"))

        val afterLogout = sodaAbsorbCookies(jar, listOf("sessionid=; Max-Age=0"))
        assertFalse(afterLogout.containsKey("sessionid"))
        assertEquals("t1", afterLogout["ttwid"])
    }

    @Test
    fun `callback resolution only trusts https qishui and douyin hosts`() {
        val base = "https://api.qishui.com/passport/web/check_qrconnect/"
        assertNotNull(resolveSodaCallbackUrl(base, "https://sso.douyin.com/oauth/callback?code=1"))
        assertNotNull(resolveSodaCallbackUrl(base, "/passport/callback"))
        assertNull(resolveSodaCallbackUrl(base, "https://evil.example/callback"))
        assertNull(resolveSodaCallbackUrl(base, "http://sso.douyin.com/callback"))
        assertNull(resolveSodaCallbackUrl(base, "https://user@evil.qishui.com.attacker.test/"))
        assertTrue(isTrustedSodaCallbackHost("api.qishui.com"))
        assertTrue(isTrustedSodaCallbackHost("douyin.com"))
        assertFalse(isTrustedSodaCallbackHost("notqishui.com"))
    }

    // ---- Search / stream request builders ----------------------------------

    @Test
    fun `search query uses official non-pc endpoint params and never debug_params`() {
        val query = buildSodaSearchQuery("  周杰伦 ", cursor = "0", searchId = "sid-1")
        assertEquals("track", query["search_type"])
        assertEquals("周杰伦", query["q"])
        assertEquals("0", query["cursor"])
        assertEquals("sid-1", query["search_id"])
        assertFalse(query.containsKey("debug_params"))
    }

    @Test
    fun `h5 track query carries track_id and device_platform web`() {
        val query = buildSodaH5TrackQuery("123")
        assertEquals("123", query["track_id"])
        assertEquals("web", query["device_platform"])
    }

    // ---- Search parsing ----------------------------------------------------

    @Test
    fun `search parses new items entity track structure`() {
        val body = """
            {"status_code":0,"result_groups":[{"id":"tracks","has_more":true,"next_cursor":"20",
             "items":[{"entity":{"track":{"id":"123","name":"晴天","duration":269000,
               "artists":[{"name":"周杰伦"}],
               "album":{"name":"叶惠美","url_cover":"https://img.example/a.jpg"}}}}]}]}
        """.trimIndent()
        val parsed = parseSodaSearchResponse(body)
        assertNull(parsed.error)
        assertEquals(1, parsed.tracks.size)
        val track = parsed.tracks.single()
        assertEquals("123", track.id)
        assertEquals("晴天", track.title)
        assertEquals("周杰伦", track.artist)
        assertEquals("叶惠美", track.album)
        assertEquals(269000L, track.durationMs)
        assertEquals("https://img.example/a.jpg", track.coverUrl)
        assertEquals("20", parsed.nextCursor)
        assertTrue(parsed.hasMore)
    }

    @Test
    fun `search keeps parsing legacy result_groups data track_wrapper`() {
        val body = """
            {"status_code":0,"result_groups":[{"data":[
              {"entity":{"track_wrapper":{"track":{"id":"456","name":"旧结构","duration":1000,
                "artists":[{"name":"A"}]}}}}
            ]}]}
        """.trimIndent()
        val parsed = parseSodaSearchResponse(body)
        assertNull(parsed.error)
        assertEquals("456", parsed.tracks.single().id)
        assertEquals("旧结构", parsed.tracks.single().title)
    }

    @Test
    fun `search exposes login and risk errors instead of silently empty`() {
        val login = parseSodaSearchResponse(
            """{"status_code":1000016,"status_info":{"status_code":1000016,"status_msg":"请登录"}}""",
        )
        assertTrue(login.tracks.isEmpty())
        assertNotNull(login.error)
        assertTrue(login.error!!.requiresLogin)

        val risk = parseSodaSearchResponse("""{"status_code":7}""")
        assertTrue(risk.tracks.isEmpty())
        assertTrue(risk.error!!.riskControlled)
        assertTrue(risk.error!!.message.contains("风控"))
    }

    @Test
    fun `unparseable search body returns explicit error`() {
        val parsed = parseSodaSearchResponse("<html>blocked</html>")
        assertTrue(parsed.tracks.isEmpty())
        assertNotNull(parsed.error)
        assertFalse(parsed.error!!.requiresLogin)
    }

    @Test
    fun `feed parser handles media entities`() {
        val body = """
            {"status_code":0,"media":[
              {"entity":{"track_wrapper":{"track":{"id":"f1","name":"推荐歌","artists":[{"name":"B"}]}}}}
            ]}
        """.trimIndent()
        val parsed = parseSodaFeedResponse(body)
        assertNull(parsed.error)
        assertEquals("f1", parsed.tracks.single().id)
    }

    // ---- Playlists ---------------------------------------------------------

    @Test
    fun `user playlists parse id name count isLike ownerId and cover`() {
        val body = """
            {"status_code":0,"total_num":2,"playlists":[
              {"id":"p1","title":"我喜欢的音乐","count_tracks":12,"type":1,
               "url_cover":"https://img.example/p1.jpg","owner":{"id":"999"}},
              {"id":"p2","name":"自建歌单","count_tracks":3,"owner_id":"999","is_private":true}
            ]}
        """.trimIndent()
        val parsed = parseSodaUserPlaylistsResponse(body)
        assertNull(parsed.error)
        assertEquals(2, parsed.total)
        val liked = parsed.playlists[0]
        assertEquals("p1", liked.id)
        assertEquals("我喜欢的音乐", liked.name)
        assertEquals(12, liked.trackCount)
        assertTrue(liked.isLike)
        assertEquals("999", liked.ownerId)
        assertEquals("https://img.example/p1.jpg", liked.coverUrl)
        val own = parsed.playlists[1]
        assertEquals("p2", own.id)
        assertEquals("自建歌单", own.name)
        assertFalse(own.isLike)
        assertEquals("999", own.ownerId)
        assertTrue(own.isPrivate)
    }

    @Test
    fun `user playlists distinguish login error from an empty library`() {
        val error = parseSodaUserPlaylistsResponse("""{"status_code":1000016}""")
        assertTrue(error.playlists.isEmpty())
        assertTrue(error.error!!.requiresLogin)
        val empty = parseSodaUserPlaylistsResponse("""{"status_code":0,"playlists":[]}""")
        assertTrue(empty.playlists.isEmpty())
        assertNull(empty.error)
    }

    @Test
    fun `playlist detail parses media_resources and next cursor`() {
        val body = """
            {"status_code":0,"playlist":{"title":"我喜欢的音乐","count_tracks":2},
             "media_resources":[
               {"entity":{"track_wrapper":{"track":{"id":"t1","name":"歌一","duration":1000,"artists":[{"name":"歌手"}]}}}},
               {"entity":{"track":{"id":"t2","name":"歌二","artists":[{"name":"歌手2"}]}}}
             ],"next_cursor":"2","has_more":true}
        """.trimIndent()
        val parsed = parseSodaPlaylistDetailResponse(body, requestedCursor = "0")
        assertNull(parsed.error)
        assertEquals("我喜欢的音乐", parsed.title)
        assertEquals(2, parsed.tracks.size)
        assertEquals("t1", parsed.tracks[0].id)
        assertEquals("t2", parsed.tracks[1].id)
        assertEquals("2", parsed.nextCursor)
        assertTrue(parsed.hasMore)
        assertEquals(2, parsed.total)

        val noMore = parseSodaPlaylistDetailResponse(body, requestedCursor = "2")
        assertFalse(noMore.hasMore)
    }

    @Test
    fun `playlist detail login failure is explicit`() {
        val parsed = parseSodaPlaylistDetailResponse("""{"status_code":1000016}""")
        assertTrue(parsed.tracks.isEmpty())
        assertTrue(parsed.error!!.requiresLogin)
    }

    @Test
    fun `playlist request builders use required fields`() {
        val query = buildSodaUserPlaylistsQuery()
        assertEquals("386088", query["aid"])
        assertEquals("27960026095955", query["iid"])
        assertEquals("30020100", query["version_code"])

        val noCursor = buildSodaPlaylistDetailBody("p1", 50)
        assertTrue(noCursor.contains("\"playlist_id\":\"p1\""))
        assertTrue(noCursor.contains("\"count\":50"))
        assertFalse(noCursor.contains("cursor"))

        val withCursor = buildSodaPlaylistDetailBody("p1", 50, "20")
        assertTrue(withCursor.contains("\"cursor\":\"20\""))
    }

    // ---- Feed state --------------------------------------------------------

    @Test
    fun `feed first request is true then false with played ids`() {
        val empty = sodaFeedStateFor(null, "account-a", "default")
        assertFalse(empty.hasRequested)
        val first = buildSodaFeedRequestBody(empty)
        assertTrue(first.contains("\"is_first_request\":true"))
        assertTrue(first.contains("\"played_media\":[]"))

        val after = advanceSodaFeedState(empty, listOf("a", "b"))
        assertTrue(after.hasRequested)
        val second = buildSodaFeedRequestBody(after)
        assertTrue(second.contains("\"is_first_request\":false"))
        assertTrue(second.contains("\"media_id\":\"a\""))
        assertTrue(second.contains("\"media_id\":\"b\""))
    }

    @Test
    fun `feed state resets on mode or account switch`() {
        val state = advanceSodaFeedState(sodaFeedStateFor(null, "a", "default"), listOf("t1"))
        val otherMode = sodaFeedStateFor(state, "a", "fresh")
        assertFalse(otherMode.hasRequested)
        assertTrue(otherMode.playedTrackIds.isEmpty())
        assertEquals("fresh", otherMode.mode)

        val otherAccount = sodaFeedStateFor(state, "b", "default")
        assertFalse(otherAccount.hasRequested)
        assertTrue(otherAccount.playedTrackIds.isEmpty())
    }

    @Test
    fun `feed seeds are bounded to thirty newest ids`() {
        var state = sodaFeedStateFor(null, "a", "default")
        state = advanceSodaFeedState(state, (1..40).map { "t$it" })
        assertEquals(30, state.playedTrackIds.size)
        assertTrue(state.playedTrackIds.contains("t40"))
        assertFalse(state.playedTrackIds.contains("t1"))
    }

    @Test
    fun `familiar mode sends preference_mode`() {
        val body = buildSodaFeedRequestBody(sodaFeedStateFor(null, "a", "familiar"))
        assertTrue(body.contains("\"preference_mode\":\"familiar\""))
    }

    // ---- Entitlements ------------------------------------------------------

    private val today: String = ZonedDateTime.now(ZoneId.of("Asia/Shanghai"))
        .format(DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US))

    @Test
    fun `active membership is recognised with expiry check`() {
        val futureSec = 4_102_444_800L // 2100-01-01
        val body = """
            {"status_code":0,"data":{"membership":{
              "is_membership":true,"membership_type":"vip","expire_time":$futureSec}}}
        """.trimIndent()
        val active = evaluateSodaEntitlement(body, sessionIsVip = false, today = today, nowMs = 1_700_000_000_000L)
        assertNotNull(active)
        assertTrue(active!!.active)
        assertEquals("汽水音乐会员有效", active.message)
    }

    @Test
    fun `expired membership is not active and asks to finish ad task in Soda app`() {
        val body = """
            {"status_code":0,"data":{"membership":{
              "is_membership":true,"membership_type":"vip","expire_time":1}}}
        """.trimIndent()
        val result = evaluateSodaEntitlement(body, sessionIsVip = false, today = today, nowMs = 1_700_000_000_000L)
        assertNotNull(result)
        assertFalse(result!!.active)
        assertTrue(result.message.contains("需在汽水 App 内完成广告任务"))
    }

    @Test
    fun `active free listening entitlement reports its expiry`() {
        val nowSec = 1_700_000_000L
        val body = """
            {"status_code":0,"data":{"play_entitlements":{"expire_at":${nowSec + 3600}}}}
        """.trimIndent()
        val result = evaluateSodaEntitlement(
            body,
            sessionIsVip = false,
            today = today,
            nowMs = nowSec * 1000L,
        )
        assertNotNull(result)
        assertTrue(result!!.active)
        assertTrue(result.message.startsWith("今日畅听权益有效至"))
    }

    @Test
    fun `today's previously claimed activity vip still counts`() {
        val body = """
            {"status_code":0,"data":{"activity_free_vip":{"latest_apply_date":"$today"}}}
        """.trimIndent()
        val result = evaluateSodaEntitlement(body, sessionIsVip = false, today = today, nowMs = 0L)
        assertNotNull(result)
        assertTrue(result!!.active)
        assertEquals("今日活动VIP已领取", result.message)
    }

    @Test
    fun `session vip fallback applies only when commerce omits membership`() {
        val body = """{"status_code":0,"data":{"benefit_base":{}}}"""
        val result = evaluateSodaEntitlement(body, sessionIsVip = true, today = today, nowMs = 0L)
        assertNotNull(result)
        assertTrue(result!!.active)
        assertEquals("汽水音乐会员有效", result.message)
    }

    @Test
    fun `api error or malformed commerce body returns null`() {
        assertNull(evaluateSodaEntitlement("""{"status_code":1000016}""", false, today, 0L))
        assertNull(evaluateSodaEntitlement("not-json", false, today, 0L))
    }

    @Test
    fun `api error parser classifies login and risk codes`() {
        val login = parseSodaApiError("""{"error_code":1000016}""")
        assertNotNull(login)
        assertTrue(login!!.requiresLogin)
        val risk = parseSodaApiError("""{"status_info":{"code":2156}}""")
        assertTrue(risk!!.riskControlled)
        assertNull(parseSodaApiError("""{"status_code":0}"""))
    }
}
