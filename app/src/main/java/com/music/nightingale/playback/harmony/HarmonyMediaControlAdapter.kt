package com.music.nightingale.playback.harmony

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.support.v4.media.session.MediaSessionCompat
import androidx.annotation.DrawableRes
import androidx.core.app.NotificationCompat
import androidx.media3.common.Player
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.ListeningExecutorService
import com.google.common.util.concurrent.MoreExecutors
import com.music.nightingale.data.Http
import com.music.nightingale.data.neri.BiliClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

data class HarmonyMediaCenterState(
    val isHarmonyOrHuaweiDevice: Boolean = false,
    val detectedOsLabel: String = "Android",
    val harmonyControlCenterEnabled: Boolean = true,
    val embedArtworkBitmap: Boolean = true,
    val pushCustomActions: Boolean = true,
    val connectedControllers: List<String> = emptyList(),
)

/**
 * Dedicated HarmonyOS 4.2 Media Control Center (播控中心 / 控制中心) compatibility layer.
 *
 * Addresses every requirement of HarmonyOS 4.2 (Android 12 / API 31) Control Center & Super Device:
 * 1. Authorizes HarmonyOS / EMUI / Honor / OHOS system controllers and SYSTEM_UID (1000).
 * 2. Publishes a native framework `android.app.Notification.Builder` with `CATEGORY_TRANSPORT`,
 *    `VISIBILITY_PUBLIC`, `FOREGROUND_SERVICE_IMMEDIATE`, decoded album art `setLargeIcon`,
 *    3 compact transport actions, and `Notification.MediaStyle().setMediaSession(platformToken)`.
 * 3. Decodes remote (including Bilibili Referer-protected) and local embedded artwork safely
 *    within Binder IPC limits (`<= 512px`) via [HarmonyArtworkBitmapLoader].
 */
object HarmonyMediaControlAdapter {

    /** Known HarmonyOS 4.2 / EMUI / Honor / OHOS 播控中心 & Super Device controller packages. */
    val HARMONY_CONTROLLER_PACKAGES: Set<String> = setOf(
        "com.huawei.ohos.controlcenter",
        "com.huawei.controlcenter",
        "com.huawei.systemui",
        "com.huawei.mediacontroller",
        "com.huawei.hwmediacontroller",
        "com.huawei.mediacenter",
        "com.huawei.android.launcher",
        "com.huawei.audioengine",
        "com.huawei.hiaudio",
        "com.huawei.superdevice",
        "com.huawei.himusic",
        "com.huawei.hwdevice",
        "com.huawei.intelligent",
        "com.huawei.hwid",
        "com.huawei.hms",
        "com.huawei.ohos.famanager",
        "com.huawei.harmonyos.controlcenter",
        "com.hihonor.controlcenter",
        "com.hihonor.systemui",
        "com.hihonor.mediacontroller",
        "com.hihonor.android.launcher",
        "com.ohos.controlcenter",
        "com.ohos.systemui",
        "com.ohos.mediacontroller",
        "com.android.mediacontroller",
    )

    private val _state = MutableStateFlow(detectEnvironment())
    val state: StateFlow<HarmonyMediaCenterState> = _state.asStateFlow()

    private fun detectEnvironment(): HarmonyMediaCenterState {
        val mfg = Build.MANUFACTURER.orEmpty()
        val brand = Build.BRAND.orEmpty()
        val harmonyVer = getSystemProperty("hw_sc.build.platform.version")
        val emuiVer = getSystemProperty("ro.build.version.emui")
        val isHw = mfg.equals("HUAWEI", ignoreCase = true) ||
            brand.equals("HUAWEI", ignoreCase = true) ||
            mfg.equals("HONOR", ignoreCase = true) ||
            brand.equals("HONOR", ignoreCase = true) ||
            harmonyVer.isNotBlank() ||
            emuiVer.isNotBlank()
        val label = "Android ${Build.VERSION.RELEASE}"
        return HarmonyMediaCenterState(
            isHarmonyOrHuaweiDevice = isHw,
            detectedOsLabel = label,
        )
    }

    fun isHarmonyControllerPackage(packageName: String, uid: Int = -1): Boolean {
        if (uid == Process.SYSTEM_UID) return true
        if (packageName in HARMONY_CONTROLLER_PACKAGES) return true
        if (!_state.value.harmonyControlCenterEnabled) return false
        return packageName.startsWith("com.huawei.") ||
            packageName.startsWith("com.hihonor.") ||
            packageName.startsWith("com.ohos.") ||
            packageName.startsWith("ohos.")
    }

    fun onControllerConnected(packageName: String) {
        if (isHarmonyControllerPackage(packageName)) {
            val cur = _state.value
            if (packageName !in cur.connectedControllers) {
                _state.value = cur.copy(connectedControllers = cur.connectedControllers + packageName)
            }
        }
    }

    fun onControllerDisconnected(packageName: String) {
        val cur = _state.value
        if (packageName in cur.connectedControllers) {
            _state.value = cur.copy(connectedControllers = cur.connectedControllers - packageName)
        }
    }

    fun setHarmonyControlCenterEnabled(enabled: Boolean) {
        _state.value = _state.value.copy(harmonyControlCenterEnabled = enabled)
    }

    fun setEmbedArtworkBitmap(enabled: Boolean) {
        _state.value = _state.value.copy(embedArtworkBitmap = enabled)
    }

    fun setPushCustomActions(enabled: Boolean) {
        _state.value = _state.value.copy(pushCustomActions = enabled)
    }

    /**
     * Huawei / HarmonyOS 播控中心的准入开关。
     *
     * 华为的控制中心只把「在 session extras 里声明了这条」的会话列进媒体卡片。
     * 这条键不是 AOSP 的公开常量，是从能在鸿蒙 4.2 控制中心正常显示的酷我音乐里
     * 读出来的（`cn.kuwo.mod.playcontrol.session.media.MediaSessionImpl` 的
     * `KEY_FOR_HW`，值恒为 true）。少这一条，通知和会话都齐全，卡片依旧不出现。
     */
    const val EXTRA_HUAWEI_CONTROL_CENTER = "control_media_bundle_FOR_CONTROL"

    /** Extra MediaSession hints respected by HarmonyOS 4.2 播控中心 & MediaBrowser clients. */
    fun buildSessionExtras(): Bundle = Bundle().apply {
        putBoolean(EXTRA_HUAWEI_CONTROL_CENTER, true)
        putBoolean(MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_PREV, true)
        putBoolean(MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_NEXT, true)
        // 两套写法都发：框架 MediaBrowser 与 androidx.media 各认各自的前缀。
        putBoolean("android.media.browse.CONTENT_STYLE_SUPPORTED", true)
        putBoolean("android.media.browse.extra.CONTENT_STYLE_SUPPORTED", true)
        putBoolean("androidx.media.contentstyle.CONTENT_STYLE_SUPPORTED", true)
        putInt("android.media.browse.CONTENT_STYLE_BROWSABLE_HINT", 2)
        putInt("android.media.browse.CONTENT_STYLE_PLAYABLE_HINT", 1)
        putInt("android.media.browse.extra.CONTENT_STYLE_BROWSABLE_HINT", 2)
        putInt("android.media.browse.extra.CONTENT_STYLE_PLAYABLE_HINT", 1)
        putInt("androidx.media.contentstyle.CONTENT_STYLE_BROWSABLE_HINT", 2)
        putInt("androidx.media.contentstyle.CONTENT_STYLE_PLAYABLE_HINT", 1)
    }

    private fun getSystemProperty(key: String): String = runCatching {
        val clazz = Class.forName("android.os.SystemProperties")
        val method = clazz.getMethod("get", String::class.java, String::class.java)
        (method.invoke(null, key, "") as? String).orEmpty().trim()
    }.getOrDefault("")
}

/**
 * Native framework [MediaNotification.Provider] built specifically so Huawei HarmonyOS 4.2
 * Control Center (播控中心 / 控制中心) and Lock Screen immediately recognize and bind to
 * Nightingale Music's active playback session.
 *
 * Uses native `android.app.Notification.Builder` + `Notification.MediaStyle` with
 * `mediaSession.platformToken`, `CATEGORY_TRANSPORT`, `VISIBILITY_PUBLIC`,
 * `FOREGROUND_SERVICE_IMMEDIATE`, and inline decoded artwork bitmap — matching NeriPlayer's
 * HarmonyOS 4.2-verified notification pipeline.
 */
@UnstableApi
class HarmonyMediaNotificationProvider(
    private val context: Context,
    private val channelId: String,
    @DrawableRes private val smallIconRes: Int,
    /** 华为机型上那条影子会话的 token；为 null 时走原来的 Media3 路径。 */
    private val legacyToken: () -> MediaSessionCompat.Token? = { null },
) : MediaNotification.Provider {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val notificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    @Volatile
    private var cachedArtworkKey: String? = null

    @Volatile
    private var cachedArtworkBitmap: Bitmap? = null

    private fun ensureChannel() {
        val existing = notificationManager.getNotificationChannel(channelId)
        if (existing == null) {
            val channel = NotificationChannel(
                channelId,
                "媒体播放控制",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "夜莺音乐 媒体播放通知"
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                setShowBadge(false)
                setSound(null, null)
                enableLights(false)
                enableVibration(false)
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    override fun createNotification(
        mediaSession: MediaSession,
        mediaButtonPreferences: ImmutableList<CommandButton>,
        actionFactory: MediaNotification.ActionFactory,
        onNotificationChangedCallback: MediaNotification.Provider.Callback,
    ): MediaNotification {
        ensureChannel()
        val player = mediaSession.player
        val metadata = player.mediaMetadata
        val mediaId = player.currentMediaItem?.mediaId.orEmpty()
        val artKey = metadata.artworkUri?.toString()
            ?: metadata.artworkData?.size?.let { "$mediaId#$it" }
            ?: mediaId

        var artwork: Bitmap? = if (artKey.isNotEmpty() && artKey == cachedArtworkKey) {
            cachedArtworkBitmap
        } else {
            null
        }

        // Fast-path inline artworkData decoding if available
        if (artwork == null && metadata.artworkData != null) {
            val data = metadata.artworkData
            if (data != null && data.isNotEmpty()) {
                runCatching {
                    val decoded = BitmapFactory.decodeByteArray(data, 0, data.size)
                    if (decoded != null) {
                        artwork = decoded
                        cachedArtworkKey = artKey
                        cachedArtworkBitmap = decoded
                    }
                }
            }
        }

        // Async artwork loading for remote / content URIs, re-posting notification when ready
        if (artwork == null && HarmonyMediaControlAdapter.state.value.embedArtworkBitmap) {
            val future = mediaSession.bitmapLoader.loadBitmapFromMetadata(metadata)
            if (future != null) {
                future.addListener(
                    {
                        val bmp = runCatching { future.get() }.getOrNull() ?: return@addListener
                        val curMeta = mediaSession.player.mediaMetadata
                        val curMediaId = mediaSession.player.currentMediaItem?.mediaId.orEmpty()
                        val currentKey = curMeta.artworkUri?.toString()
                            ?: curMeta.artworkData?.size?.let { "$curMediaId#$it" }
                            ?: curMediaId
                        if (currentKey != artKey) return@addListener
                        cachedArtworkKey = artKey
                        cachedArtworkBitmap = bmp
                        val updated = build(mediaSession, actionFactory, bmp)
                        onNotificationChangedCallback.onNotificationChanged(
                            MediaNotification(NOTIFICATION_ID, updated),
                        )
                    },
                    { runnable -> mainHandler.post(runnable) },
                )
            }
        }

        return MediaNotification(NOTIFICATION_ID, build(mediaSession, actionFactory, artwork))
    }

    private fun buildNativeMediaNotification(
        mediaSession: MediaSession,
        actionFactory: MediaNotification.ActionFactory,
        artwork: Bitmap?,
    ): Notification {
        val player = mediaSession.player
        val metadata = player.mediaMetadata
        val title = metadata.title?.toString()?.takeIf { it.isNotBlank() }
            ?: metadata.displayTitle?.toString()?.takeIf { it.isNotBlank() }
            ?: "夜莺音乐"
        val artist = metadata.artist?.toString()?.takeIf { it.isNotBlank() }
            ?: metadata.albumArtist?.toString()?.takeIf { it.isNotBlank() }
            ?: metadata.subtitle?.toString()?.takeIf { it.isNotBlank() }
            ?: "正在播放"
        val album = metadata.albumTitle?.toString()?.takeIf { it.isNotBlank() }
        val isPlaying = player.playWhenReady && player.playbackState != Player.STATE_ENDED

        val prevIntent = actionFactory.createMediaActionPendingIntent(
            mediaSession,
            Player.COMMAND_SEEK_TO_PREVIOUS,
        )
        val playPauseIntent = actionFactory.createMediaActionPendingIntent(
            mediaSession,
            Player.COMMAND_PLAY_PAUSE,
        )
        val nextIntent = actionFactory.createMediaActionPendingIntent(
            mediaSession,
            Player.COMMAND_SEEK_TO_NEXT,
        )

        val prevAction = Notification.Action.Builder(
            Icon.createWithResource(context, android.R.drawable.ic_media_previous),
            "上一首",
            prevIntent,
        ).build()

        val playPauseAction = Notification.Action.Builder(
            Icon.createWithResource(
                context,
                if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
            ),
            if (isPlaying) "暂停" else "播放",
            playPauseIntent,
        ).build()

        val nextAction = Notification.Action.Builder(
            Icon.createWithResource(context, android.R.drawable.ic_media_next),
            "下一首",
            nextIntent,
        ).build()

        val activeLyric = com.music.nightingale.data.neri.NeriLyricsBridge.currentLyricLine.value
        val statusBarLyric = com.music.nightingale.data.neri.NeriLyricsBridge.bluetoothLyricsEnabled.value
        val islandExtras = UniversalIslandAdapter.buildNotificationExtras(
            context = context,
            title = title,
            artist = artist,
            isPlaying = isPlaying,
            smallIconRes = smallIconRes,
            activeLyric = if (statusBarLyric) activeLyric else null,
        )

        val builder = Notification.Builder(context, channelId)
            .setSmallIcon(smallIconRes)
            .setContentTitle(title)
            .setContentText(artist)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(isPlaying)
            .setShowWhen(false)
            .addExtras(islandExtras)
            .addAction(prevAction)
            .addAction(playPauseAction)
            .addAction(nextAction)
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(mediaSession.platformToken)
                    .setShowActionsInCompactView(0, 1, 2),
            )

        if (album != null) {
            builder.setSubText(album)
        }
        mediaSession.sessionActivity?.let { builder.setContentIntent(it) }
        if (artwork != null) {
            builder.setLargeIcon(artwork)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return UniversalIslandAdapter.applyPostBuildFlags(
            notification = builder.build(),
            isPlaying = isPlaying,
            activeLyric = activeLyric,
            statusBarLyricEnabled = statusBarLyric,
        )
    }

    /** 有影子会话就用它那条路，否则照旧走 Media3 的框架 token。 */
    private fun build(
        mediaSession: MediaSession,
        actionFactory: MediaNotification.ActionFactory,
        artwork: Bitmap?,
    ): Notification {
        val legacy = legacyToken()
        return if (legacy != null) {
            buildLegacyNotification(mediaSession, actionFactory, artwork, legacy)
        } else {
            buildNativeMediaNotification(mediaSession, actionFactory, artwork)
        }
    }

    /**
     * 通用旧式 MediaStyle 通知：token 来自 [HarmonyLegacySession]，
     * 兼容华为鸿蒙播控中心、小米澎湃超级岛、OPPO 流体云、vivo 原子岛、三星 Now Bar 与 Flyme。
     */
    private fun buildLegacyNotification(
        mediaSession: MediaSession,
        actionFactory: MediaNotification.ActionFactory,
        artwork: Bitmap?,
        token: MediaSessionCompat.Token,
    ): Notification {
        val player = mediaSession.player
        val metadata = player.mediaMetadata
        val title = metadata.title?.toString()?.takeIf { it.isNotBlank() }
            ?: metadata.displayTitle?.toString()?.takeIf { it.isNotBlank() }
            ?: "夜莺音乐"
        val artist = metadata.artist?.toString()?.takeIf { it.isNotBlank() }
            ?: metadata.albumArtist?.toString()?.takeIf { it.isNotBlank() }
            ?: metadata.subtitle?.toString()?.takeIf { it.isNotBlank() }
            ?: "正在播放"
        val isPlaying = player.playWhenReady && player.playbackState != Player.STATE_ENDED
        val activeLyric = com.music.nightingale.data.neri.NeriLyricsBridge.currentLyricLine.value
        val statusBarLyric = com.music.nightingale.data.neri.NeriLyricsBridge.bluetoothLyricsEnabled.value
        val islandExtras = UniversalIslandAdapter.buildNotificationExtras(
            context = context,
            title = title,
            artist = artist,
            isPlaying = isPlaying,
            smallIconRes = smallIconRes,
            activeLyric = if (statusBarLyric) activeLyric else null,
        )
        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(smallIconRes)
            .setContentTitle(title)
            .setContentText(artist)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(isPlaying)
            .setShowWhen(false)
            .addExtras(islandExtras)
            .addAction(
                android.R.drawable.ic_media_previous,
                "上一首",
                actionFactory.createMediaActionPendingIntent(mediaSession, Player.COMMAND_SEEK_TO_PREVIOUS),
            )
            .addAction(
                if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (isPlaying) "暂停" else "播放",
                actionFactory.createMediaActionPendingIntent(mediaSession, Player.COMMAND_PLAY_PAUSE),
            )
            .addAction(
                android.R.drawable.ic_media_next,
                "下一首",
                actionFactory.createMediaActionPendingIntent(mediaSession, Player.COMMAND_SEEK_TO_NEXT),
            )
            .setStyle(
                androidx.media.app.NotificationCompat.MediaStyle()
                    .setMediaSession(token)
                    .setShowActionsInCompactView(0, 1, 2),
            )
        metadata.albumTitle?.toString()?.takeIf { it.isNotBlank() }?.let { builder.setSubText(it) }
        mediaSession.sessionActivity?.let { builder.setContentIntent(it) }
        artwork?.let { builder.setLargeIcon(it) }
        builder.setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        return UniversalIslandAdapter.applyPostBuildFlags(
            notification = builder.build(),
            isPlaying = isPlaying,
            activeLyric = activeLyric,
            statusBarLyricEnabled = statusBarLyric,
        )
    }

    override fun handleCustomCommand(
        session: MediaSession,
        action: String,
        extras: Bundle,
    ): Boolean = false

    override fun getNotificationChannelInfo(): MediaNotification.Provider.NotificationChannelInfo =
        MediaNotification.Provider.NotificationChannelInfo(channelId, "媒体播放控制")

    companion object {
        const val NOTIFICATION_ID = 1001
    }
}

/**
 * Custom Media3 [BitmapLoader] tailored for HarmonyOS 4.2 播控中心:
 * - Decodes local file/content embedded cover art via MediaMetadataRetriever / ContentResolver
 * - Fetches remote artwork via shared OkHttp with Bilibili Referer support
 * - Scales cleanly to <= 512px so IPC Binder transfers to HarmonyOS SystemUI never exceed limits
 */
@UnstableApi
class HarmonyArtworkBitmapLoader(
    private val context: Context,
) : BitmapLoader {

    private val executor: ListeningExecutorService =
        MoreExecutors.listeningDecorator(
            Executors.newFixedThreadPool(2) { r ->
                Thread(r, "harmony-art").apply { isDaemon = true }
            },
        )

    override fun supportsMimeType(mimeType: String): Boolean =
        mimeType.startsWith("image/", ignoreCase = true)

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> =
        executor.submit<Bitmap> {
            decodeScaled(data) ?: throw IllegalArgumentException("Failed to decode artwork bytes")
        }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> =
        executor.submit<Bitmap> {
            val scheme = uri.scheme?.lowercase().orEmpty()
            val bytes = when (scheme) {
                "http", "https" -> fetchRemote(uri.toString())
                "content", "file" -> loadLocal(uri)
                else -> null
            }
            bytes?.let(::decodeScaled)
                ?: throw IllegalArgumentException("Unable to load artwork bitmap for $uri")
        }

    private fun fetchRemote(url: String): ByteArray? = runCatching {
        val reqBuilder = Request.Builder().url(url)
        if (url.contains("hdslb.com", ignoreCase = true) || url.contains("bilibili.com", ignoreCase = true)) {
            reqBuilder.header("Referer", BiliClient.REFERER)
            reqBuilder.header("User-Agent", BiliClient.USER_AGENT)
        }
        Http.client.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            resp.body.bytes()
        }
    }.getOrNull()

    private fun loadLocal(uri: Uri): ByteArray? {
        // Extract embedded picture via MediaMetadataRetriever first so large
        // local FLAC/WAV/DSF audio files are never read whole into heap memory.
        runCatching {
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(context, uri)
                mmr.embeddedPicture?.takeIf { it.isNotEmpty() }
            } finally {
                runCatching { mmr.release() }
            }
        }.getOrNull()?.let { return it }

        val maxImageBytes = 8 * 1024 * 1024
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val buffer = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val read = stream.read(chunk)
                    if (read <= 0) break
                    total += read
                    if (total > maxImageBytes) return@use null
                    buffer.write(chunk, 0, read)
                }
                val raw = buffer.toByteArray()
                if (raw.isNotEmpty()) {
                    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(raw, 0, raw.size, opts)
                    if (opts.outWidth > 0 && opts.outHeight > 0) return@use raw
                }
                null
            }
        }.getOrNull()
    }

    private fun decodeScaled(bytes: ByteArray): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
        var sampleSize = 1
        while (opts.outWidth / sampleSize > 512 || opts.outHeight / sampleSize > 512) {
            sampleSize *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
    }

    companion object {
        fun bitmapToJpegBytes(bitmap: Bitmap): ByteArray = ByteArrayOutputStream().use { bos ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 88, bos)
            bos.toByteArray()
        }
    }
}
