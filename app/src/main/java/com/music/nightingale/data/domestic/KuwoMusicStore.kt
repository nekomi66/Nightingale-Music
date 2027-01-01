package com.music.nightingale.data.domestic

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Persistent account store for Kuwo Music (酷我音乐) WebView / Cookie sign-in.
 */
object KuwoMusicStore {
    private const val PREF_NAME = "nightingale_kuwo_account"
    private var prefs: SharedPreferences? = null

    data class Credentials(
        val cookie: String = "",
        val userid: String = "",
        val websid: String = "",
        val nickname: String = "",
    ) {
        val isLoggedIn: Boolean
            get() = (userid.isNotBlank() && userid != "0") || websid.isNotBlank() || cookie.contains("userid=", ignoreCase = true)
    }

    private val _state = MutableStateFlow(Credentials())
    val state: StateFlow<Credentials> = _state.asStateFlow()

    val isLoggedIn: Boolean get() = _state.value.isLoggedIn

    fun init(context: Context) {
        val store = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs = store
        _state.value = Credentials(
            cookie = store.getString("cookie", "").orEmpty(),
            userid = store.getString("userid", "").orEmpty(),
            websid = store.getString("websid", "").orEmpty(),
            nickname = store.getString("nickname", "").orEmpty(),
        )
    }

    fun saveCookie(rawCookie: String, nickname: String = "") {
        val cleaned = rawCookie.trim()
        val pairs = cleaned.split(';').mapNotNull { seg ->
            val eq = seg.indexOf('=')
            if (eq <= 0) null else seg.substring(0, eq).trim() to seg.substring(eq + 1).trim()
        }.toMap()
        val uid = pairs["userid"] ?: pairs["uid"] ?: pairs["kw_uid"] ?: ""
        val sid = pairs["websid"] ?: pairs["sid"] ?: pairs["kw_sid"] ?: ""
        val nick = nickname.ifBlank { pairs["uname"] ?: pairs["nickname"] ?: "" }
        val next = Credentials(
            cookie = cleaned,
            userid = uid,
            websid = sid,
            nickname = nick,
        )
        _state.value = next
        prefs?.edit()
            ?.putString("cookie", next.cookie)
            ?.putString("userid", next.userid)
            ?.putString("websid", next.websid)
            ?.putString("nickname", next.nickname)
            ?.apply()
    }

    fun clear() {
        _state.value = Credentials()
        prefs?.edit()?.clear()?.apply()
    }
}
