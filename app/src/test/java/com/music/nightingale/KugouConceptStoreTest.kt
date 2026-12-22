package com.music.nightingale

import com.music.nightingale.data.domestic.KugouConceptStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class KugouConceptStoreTest {

    @Before
    fun reset() {
        KugouConceptStore.clear()
        KugouConceptStore.saveLogin(token = "", userid = "", dfid = "-")
    }

    @After
    fun cleanup() {
        KugouConceptStore.clear()
    }

    @Test
    fun `same account keeps the real nickname when a later login has no nickname`() {
        KugouConceptStore.saveLogin(
            token = "old-token",
            userid = "10001",
            dfid = "DF",
            nickname = "真实昵称",
            vipType = 6,
            vipToken = "VIPTOKEN",
        )
        KugouConceptStore.saveLogin(token = "new-token", userid = "10001", nickname = "")
        val state = KugouConceptStore.state.value
        assertEquals("真实昵称", state.nickname)
        assertEquals(6, state.vipType)
        assertEquals("VIPTOKEN", state.vipToken)
        assertEquals("new-token", state.token)
    }

    @Test
    fun `new account without nickname stays blank instead of inheriting`() {
        KugouConceptStore.saveLogin(token = "a", userid = "10001", nickname = "旧昵称")
        KugouConceptStore.saveLogin(token = "b", userid = "20002", nickname = "")
        val state = KugouConceptStore.state.value
        assertEquals("20002", state.userid)
        assertEquals("", state.nickname)
    }

    @Test
    fun `explicit zero from token refresh clears VIP while an absent field keeps it`() {
        KugouConceptStore.saveLogin(
            token = "a", userid = "10001", nickname = "昵称", vipType = 6, vipToken = "V",
        )
        KugouConceptStore.applyTokenRefresh(
            token = "b", userid = "10001", vipType = 0, vipToken = "",
            vipTypePresent = true, vipTokenPresent = true,
        )
        assertEquals(0, KugouConceptStore.state.value.vipType)
        assertEquals("", KugouConceptStore.state.value.vipToken)
        assertEquals("昵称", KugouConceptStore.state.value.nickname)

        KugouConceptStore.saveLogin(
            token = "c", userid = "10001", nickname = "昵称", vipType = 6, vipToken = "V2",
        )
        KugouConceptStore.applyTokenRefresh(token = "d", userid = "10001")
        assertEquals(6, KugouConceptStore.state.value.vipType)
        assertEquals("V2", KugouConceptStore.state.value.vipToken)
    }

    @Test
    fun `refresh into another account clears account-level fields`() {
        KugouConceptStore.saveLogin(
            token = "a", userid = "10001", nickname = "旧昵称", vipType = 6, vipToken = "V",
        )
        KugouConceptStore.recordCheckIn("2026-12-23", "ok", 6)
        KugouConceptStore.applyTokenRefresh(token = "b", userid = "20002", vipType = 0)
        val state = KugouConceptStore.state.value
        assertEquals("20002", state.userid)
        assertEquals("", state.nickname)
        assertEquals("", state.lastCheckInDay)
        assertEquals("", state.lastCheckInMessage)
        assertEquals(0, state.vipType)
        assertEquals("", state.vipToken)
    }

    @Test
    fun `imported cookie credentials are marked unverified so the next call refreshes`() {
        assertTrue(KugouConceptStore.saveFromCookieOrPair("10001:imported-token"))
        val imported = KugouConceptStore.state.value
        assertTrue(imported.isLoggedIn)
        assertEquals("imported-token", imported.token)
        assertEquals(0L, imported.lastTokenRefresh)

        KugouConceptStore.saveLogin(
            token = "qr-token", userid = "10002", nickname = "", tokenFresh = true,
        )
        assertTrue(KugouConceptStore.state.value.lastTokenRefresh > 0L)
    }

    @Test
    fun `cookie re-login of the same account keeps the stored nickname`() {
        KugouConceptStore.saveLogin(token = "a", userid = "10001", nickname = "真实昵称")
        assertTrue(KugouConceptStore.saveFromCookieOrPair("10001:new-token"))
        assertEquals("真实昵称", KugouConceptStore.state.value.nickname)
        assertEquals("new-token", KugouConceptStore.state.value.token)
    }

    @Test
    fun `logout clears credentials but keeps the device dfid and mid`() {
        KugouConceptStore.saveLogin(
            token = "a", userid = "10001", dfid = "DEVICE-DF", nickname = "昵称",
        )
        val mid = KugouConceptStore.state.value.mid
        KugouConceptStore.clear()
        val state = KugouConceptStore.state.value
        assertFalse(state.isLoggedIn)
        assertEquals("DEVICE-DF", state.dfid)
        assertEquals(mid, state.mid)
        assertEquals("", state.nickname)
        assertEquals("", state.token)
        assertEquals("", state.userid)
    }

    @Test
    fun `invalid cookie input leaves the store alone`() {
        KugouConceptStore.saveLogin(token = "a", userid = "10001", nickname = "昵称")
        assertFalse(KugouConceptStore.saveFromCookieOrPair("token=NEWT; userid=OLD; KuGoo=t=NEWT"))
        assertEquals("a", KugouConceptStore.state.value.token)
        assertEquals("10001", KugouConceptStore.state.value.userid)
        assertEquals("昵称", KugouConceptStore.state.value.nickname)
    }
}
