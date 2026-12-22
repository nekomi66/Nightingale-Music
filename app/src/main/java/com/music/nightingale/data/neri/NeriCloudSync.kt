package com.music.nightingale.data.neri

import android.content.Context
import android.content.SharedPreferences
import com.music.nightingale.auth.EncryptedPrefs
import com.music.nightingale.data.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.Base64

@Serializable
data class CloudSyncConfig(
    val webDavUrl: String = "",
    val webDavUser: String = "",
    val webDavPassword: String = "",
    val githubToken: String = "",
    val githubRepo: String = "", // owner/repo
    val githubBranch: String = "main",
)

@Serializable
data class MusicLibrarySnapshot(
    val version: Int = 1,
    val exportedAtMs: Long = System.currentTimeMillis(),
    val favoriteIds: List<String> = emptyList(),
    val folderWhitelist: List<String> = emptyList(),
    val folderBlacklist: List<String> = emptyList(),
    val autoMasterEnabled: Boolean = false,
    val autoMasterIntensity: Float = 0.5f,
    val eqBands15Db: List<Float> = emptyList(),
    val activeAutoEqName: String? = null,
)

/**
 * Self-hosted WebDAV & GitHub library sync engine inspired by NeriPlayer.
 * Syncs favorites, folder filters, EQ/AutoEQ profiles, and Auto-Mastering preferences
 * without requiring Google Drive or third-party cloud lock-in.
 */
object NeriCloudSync {
    private const val PREF_ENC = "nightingale_neri_sync"
    private const val PREF_PLAIN = "nightingale_neri_sync_plain"
    private const val KEY_CONFIG = "sync_config"
    private const val SNAPSHOT_FILENAME = "nightingale-fusion-sync-v1.json"

    private var prefs: SharedPreferences? = null
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }

    fun init(context: Context) {
        prefs = EncryptedPrefs.open(context, PREF_ENC, PREF_PLAIN)
    }

    fun loadConfig(): CloudSyncConfig {
        val raw = prefs?.getString(KEY_CONFIG, null) ?: return CloudSyncConfig()
        return runCatching { json.decodeFromString(CloudSyncConfig.serializer(), raw) }
            .getOrDefault(CloudSyncConfig())
    }

    fun saveConfig(config: CloudSyncConfig) {
        prefs?.edit()?.putString(KEY_CONFIG, json.encodeToString(CloudSyncConfig.serializer(), config))?.apply()
    }

    suspend fun pushWebDav(snapshot: MusicLibrarySnapshot): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = loadConfig()
            require(cfg.webDavUrl.isNotBlank()) { "WebDAV URL 未配置" }
            val targetUrl = "${cfg.webDavUrl.trimEnd('/')}/$SNAPSHOT_FILENAME"
            val body = json.encodeToString(MusicLibrarySnapshot.serializer(), snapshot)
                .toRequestBody("application/json; charset=utf-8".toMediaType())
            val req = Request.Builder()
                .url(targetUrl)
                .header("Authorization", Credentials.basic(cfg.webDavUser, cfg.webDavPassword))
                .put(body)
                .build()
            Http.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("WebDAV PUT 失败: HTTP ${resp.code}")
            }
        }
    }

    suspend fun pullWebDav(): Result<MusicLibrarySnapshot> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = loadConfig()
            require(cfg.webDavUrl.isNotBlank()) { "WebDAV URL 未配置" }
            val targetUrl = "${cfg.webDavUrl.trimEnd('/')}/$SNAPSHOT_FILENAME"
            val req = Request.Builder()
                .url(targetUrl)
                .header("Authorization", Credentials.basic(cfg.webDavUser, cfg.webDavPassword))
                .get()
                .build()
            Http.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("WebDAV GET 失败: HTTP ${resp.code}")
                json.decodeFromString(MusicLibrarySnapshot.serializer(), resp.body.string())
            }
        }
    }

    suspend fun pushGitHub(snapshot: MusicLibrarySnapshot): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = loadConfig()
            require(cfg.githubToken.isNotBlank() && cfg.githubRepo.contains('/')) { "GitHub Token 或仓库未配置" }
            val apiUrl = "https://api.github.com/repos/${cfg.githubRepo.trim()}/contents/$SNAPSHOT_FILENAME"
            // Fetch existing sha if present
            val existingSha = runCatching {
                val getReq = Request.Builder()
                    .url("$apiUrl?ref=${cfg.githubBranch}")
                    .header("Authorization", "Bearer ${cfg.githubToken}")
                    .header("Accept", "application/vnd.github+json")
                    .get()
                    .build()
                Http.client.newCall(getReq).execute().use { resp ->
                    if (resp.isSuccessful) JSONObject(resp.body.string()).optString("sha").takeIf { it.isNotBlank() } else null
                }
            }.getOrNull()

            val encoded = Base64.getEncoder().encodeToString(
                json.encodeToString(MusicLibrarySnapshot.serializer(), snapshot).toByteArray(Charsets.UTF_8),
            )
            val payload = JSONObject().apply {
                put("message", "sync: update 夜莺音乐 Fusion library snapshot")
                put("content", encoded)
                put("branch", cfg.githubBranch.ifBlank { "main" })
                if (existingSha != null) put("sha", existingSha)
            }
            val putReq = Request.Builder()
                .url(apiUrl)
                .header("Authorization", "Bearer ${cfg.githubToken}")
                .header("Accept", "application/vnd.github+json")
                .put(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            Http.client.newCall(putReq).execute().use { resp ->
                if (!resp.isSuccessful) error("GitHub 同步失败: HTTP ${resp.code}")
            }
        }
    }

    suspend fun pullGitHub(): Result<MusicLibrarySnapshot> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = loadConfig()
            require(cfg.githubToken.isNotBlank() && cfg.githubRepo.contains('/')) { "GitHub Token 或仓库未配置" }
            val apiUrl = "https://api.github.com/repos/${cfg.githubRepo.trim()}/contents/$SNAPSHOT_FILENAME?ref=${cfg.githubBranch}"
            val req = Request.Builder()
                .url(apiUrl)
                .header("Authorization", "Bearer ${cfg.githubToken}")
                .header("Accept", "application/vnd.github+json")
                .get()
                .build()
            Http.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("GitHub 拉取失败: HTTP ${resp.code}")
                val rawContent = JSONObject(resp.body.string()).optString("content").replace("\n", "")
                val decoded = String(Base64.getDecoder().decode(rawContent), Charsets.UTF_8)
                json.decodeFromString(MusicLibrarySnapshot.serializer(), decoded)
            }
        }
    }
}
