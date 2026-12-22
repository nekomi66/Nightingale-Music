package com.music.nightingale.data.booming

import android.content.Context
import android.content.SharedPreferences
import com.music.nightingale.auth.EncryptedPrefs
import com.music.nightingale.data.Http
import com.music.nightingale.data.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Ported from BoomingMusic (GPL-3.0): Native ListenBrainz scrobbling client
 * running alongside 夜莺音乐's Last.fm ScrobbleManager.
 */
object ListenBrainzScrobbler {
    private const val PREF_ENC = "nightingale_booming_listenbrainz"
    private const val PREF_PLAIN = "nightingale_booming_listenbrainz_plain"
    private const val KEY_TOKEN = "user_token"
    private const val KEY_USERNAME = "username"
    private const val KEY_ENABLED = "enabled"

    private var prefs: SharedPreferences? = null
    private val _username = MutableStateFlow<String?>(null)
    val username: StateFlow<String?> = _username.asStateFlow()

    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    fun init(context: Context) {
        val store = EncryptedPrefs.open(context, PREF_ENC, PREF_PLAIN)
        prefs = store
        _username.value = store.getString(KEY_USERNAME, null)
        _enabled.value = store.getBoolean(KEY_ENABLED, false) && !store.getString(KEY_TOKEN, null).isNullOrBlank()
    }

    suspend fun loginWithToken(token: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = token.trim()
            require(clean.isNotBlank()) { "Token 不能为空" }
            val req = Request.Builder()
                .url("https://api.listenbrainz.org/1/validate-token")
                .header("Authorization", "Token $clean")
                .get()
                .build()
            Http.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("ListenBrainz 验证失败: HTTP ${resp.code}")
                val obj = JSONObject(resp.body.string())
                if (!obj.optBoolean("valid", false)) error("无效的 ListenBrainz Token")
                val user = obj.optString("user_name").ifBlank { "ListenBrainz User" }
                prefs?.edit()
                    ?.putString(KEY_TOKEN, clean)
                    ?.putString(KEY_USERNAME, user)
                    ?.putBoolean(KEY_ENABLED, true)
                    ?.apply()
                _username.value = user
                _enabled.value = true
                user
            }
        }
    }

    fun logout() {
        prefs?.edit()?.clear()?.apply()
        _username.value = null
        _enabled.value = false
    }

    fun setEnabled(enabled: Boolean) {
        _enabled.value = enabled && !prefs?.getString(KEY_TOKEN, null).isNullOrBlank()
        prefs?.edit()?.putBoolean(KEY_ENABLED, _enabled.value)?.apply()
    }

    suspend fun submitNowPlaying(song: Song) = submit("playing_now", song, null)

    suspend fun scrobble(song: Song, listenedAtSec: Long = System.currentTimeMillis() / 1000L) =
        submit("single", song, listenedAtSec)

    private suspend fun submit(listenType: String, song: Song, listenedAtSec: Long?) = withContext(Dispatchers.IO) {
        if (!_enabled.value) return@withContext
        val token = prefs?.getString(KEY_TOKEN, null)?.takeIf { it.isNotBlank() } ?: return@withContext
        runCatching {
            val trackMeta = JSONObject().apply {
                put("artist_name", song.artist)
                put("track_name", song.title)
                song.albumName?.takeIf { it.isNotBlank() }?.let { put("release_name", it) }
            }
            val listenObj = JSONObject().apply {
                put("track_metadata", trackMeta)
                if (listenedAtSec != null) put("listened_at", listenedAtSec)
            }
            val body = JSONObject().apply {
                put("listen_type", listenType)
                put("payload", JSONArray().put(listenObj))
            }
            val req = Request.Builder()
                .url("https://api.listenbrainz.org/1/submit-listens")
                .header("Authorization", "Token $token")
                .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            Http.client.newCall(req).execute().close()
        }
    }
}
