package com.music.nightingale.playback.harmony

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaButtonReceiver
import com.music.nightingale.data.DebugLog as Log

/**
 * 鸿蒙 4.2 控制中心认的那一路会话。
 *
 * Media3 自己那条会话在 AOSP 上处处都好，但华为的播控中心不认它——能在鸿蒙
 * 4.2 控制中心正常显示的应用（比如酷我音乐）走的是旧式 [MediaSessionCompat]：
 * 显式的媒体按键接收器、`setFlags` 三个标志位、`setPlaybackToLocal`，以及
 * extras 里那条华为专用的准入开关。这里照着补一条**影子会话**：它只负责把
 * 「现在在放什么、放到哪儿了」讲给系统听，真正的播放仍然归 Media3 管。
 *
 * 只在华为 / 荣耀机型上创建；别处一概不建，免得控制中心里冒出两张卡片。
 * 用户按控制中心的按钮时，回调直接转给同一个 player，所以两条会话不会打架。
 */
@UnstableApi
class HarmonyLegacySession(
    private val context: Context,
) : Player.Listener {

    /** 播放服务还没起来时先发布一条空会话，控制中心随时绑上来都拿得到 token。 */
    private var player: Player? = null

    private var session: MediaSessionCompat? = null

    /** 通知的 MediaStyle 要绑这个 token，控制中心才把通知和会话对上。 */
    val token: MediaSessionCompat.Token? get() = session?.sessionToken

    fun start() {
        if (session != null) return
        runCatching {
            val receiver = ComponentName(context, MediaButtonReceiver::class.java)
            runCatching {
                context.packageManager.setComponentEnabledSetting(
                    receiver,
                    android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    android.content.pm.PackageManager.DONT_KILL_APP,
                )
            }
            val intent = Intent(Intent.ACTION_MEDIA_BUTTON).apply {
                component = receiver
                setPackage(context.packageName)
            }
            var buttonFlags = PendingIntent.FLAG_UPDATE_CURRENT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                buttonFlags = buttonFlags or PendingIntent.FLAG_MUTABLE
            }
            var activityFlags = PendingIntent.FLAG_UPDATE_CURRENT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                activityFlags = activityFlags or PendingIntent.FLAG_IMMUTABLE
            }
            val mediaButton = PendingIntent.getBroadcast(context, 0, intent, buttonFlags)
            val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val sessionActivity = launchIntent?.let {
                PendingIntent.getActivity(context, 1, it, activityFlags)
            }

            session = MediaSessionCompat(context, TAG, receiver, mediaButton).apply {
                setFlags(
                    MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS or
                        MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS or
                        MediaSessionCompat.FLAG_HANDLES_QUEUE_COMMANDS,
                )
                setMediaButtonReceiver(mediaButton)
                setRatingType(android.support.v4.media.RatingCompat.RATING_HEART)
                if (sessionActivity != null) setSessionActivity(sessionActivity)
                @Suppress("DEPRECATION")
                setPlaybackToLocal(AudioManager.STREAM_MUSIC)
                setCallback(object : MediaSessionCompat.Callback() {
                    override fun onPlay() {
                        val p = player
                        if (p != null) {
                            p.play()
                        } else {
                            runCatching {
                                val start = Intent(context, com.music.nightingale.playback.PlaybackService::class.java)
                                androidx.core.content.ContextCompat.startForegroundService(context, start)
                            }
                        }
                    }
                    override fun onPause() { player?.pause() }
                    override fun onStop() { player?.pause() }
                    override fun onSkipToNext() { player?.seekToNext() }
                    override fun onSkipToPrevious() { player?.seekToPrevious() }
                    override fun onSeekTo(pos: Long) { player?.seekTo(pos) }
                    override fun onFastForward() { player?.let { it.seekTo(it.currentPosition + 10_000L) } }
                    override fun onRewind() { player?.let { it.seekTo((it.currentPosition - 10_000L).coerceAtLeast(0L)) } }
                    override fun onSetRating(rating: android.support.v4.media.RatingCompat?) {
                        onToggleFavorite?.invoke()
                    }
                    override fun onSetRating(rating: android.support.v4.media.RatingCompat?, extras: android.os.Bundle?) {
                        onToggleFavorite?.invoke()
                    }
                })
                setExtras(HarmonyMediaControlAdapter.buildSessionExtras())
                isActive = true
            }
            sync()
            Log.d(TAG, "harmony legacy session published")
        }.onFailure {
            Log.w(TAG, "harmony legacy session failed to start: ${it.message}")
            session = null
        }
    }

    fun attach(target: Player) {
        detach()
        player = target
        runCatching { target.addListener(this) }
        sync()
    }

    fun detach() {
        player?.let { runCatching { it.removeListener(this) } }
        player = null
        sync()
    }

    fun stop() {
        detach()
        session?.let {
            runCatching {
                it.isActive = false
                it.setCallback(null)
                it.release()
            }
        }
        session = null
    }

    private var lastMetadataKey: String? = null
    private var cachedArtKey: String? = null
    private var cachedArtBitmap: android.graphics.Bitmap? = null
    private var onToggleFavorite: (() -> Unit)? = null
    private val artExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()

    fun setFavoriteHandler(handler: (() -> Unit)?) {
        onToggleFavorite = handler
    }

    /** 播控中心是轮询会话状态的，位置每次事件都刷新，进度条才跟得上。 */
    override fun onEvents(player: Player, events: Player.Events) {
        sync()
    }

    internal fun sync() {
        val s = session ?: return
        val player = this.player
        if (player == null) {
            runCatching {
                s.setPlaybackState(
                    PlaybackStateCompat.Builder().setActions(ACTIONS)
                        .setState(PlaybackStateCompat.STATE_NONE, 0L, 0f).build(),
                )
            }
            return
        }
        runCatching {
            val metadata = player.mediaMetadata
            val title = metadata.title?.toString().orEmpty()
            val artist = metadata.artist?.toString().orEmpty()
            val album = metadata.albumTitle?.toString().orEmpty()
            val artUri = metadata.artworkUri?.toString()
            val duration = player.duration.takeIf { it > 0L } ?: 0L
            val artKey = artUri ?: metadata.artworkData?.contentHashCode()?.toString() ?: "$title|$artist"

            if (artKey != cachedArtKey) {
                cachedArtKey = artKey
                cachedArtBitmap = null
                val rawData = metadata.artworkData
                val expectedKey = artKey
                artExecutor.execute {
                    val bmp = runCatching {
                        when {
                            rawData != null && rawData.isNotEmpty() -> {
                                android.graphics.BitmapFactory.decodeByteArray(rawData, 0, rawData.size)
                            }
                            !artUri.isNullOrBlank() && artUri.startsWith("http") -> {
                                val req = okhttp3.Request.Builder()
                                    .url(artUri.replaceFirst("http://", "https://"))
                                    .header("User-Agent", "Mozilla/5.0")
                                    .apply {
                                        if (artUri.contains("hdslb.com") || artUri.contains("bilibili.com")) {
                                            header("Referer", "https://www.bilibili.com/")
                                        }
                                    }
                                    .build()
                                com.music.nightingale.data.Http.client.newCall(req).execute().use { resp ->
                                    if (!resp.isSuccessful) null
                                    else resp.body?.bytes()?.let { bytes ->
                                        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                                    }
                                }
                            }
                            else -> null
                        }
                    }.getOrNull()
                    if (bmp != null && cachedArtKey == expectedKey) {
                        cachedArtBitmap = bmp
                        lastMetadataKey = null
                        android.os.Handler(android.os.Looper.getMainLooper()).post { sync() }
                    }
                }
            }

            val externalArtist = com.music.nightingale.data.neri.NeriLyricsBridge.formatExternalMetadataLine(artist)
            val metaKey = "$title|$externalArtist|$album|$duration|${cachedArtBitmap != null}"
            if (metaKey != lastMetadataKey) {
                lastMetadataKey = metaKey
                val builder = MediaMetadataCompat.Builder()
                    .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
                    .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, externalArtist)
                    .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, album)
                    .putString(MediaMetadataCompat.METADATA_KEY_ALBUM_ART_URI, artUri)
                    .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, title)
                    .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, externalArtist)
                    .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, duration)
                cachedArtBitmap?.let { bmp ->
                    builder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, bmp)
                    builder.putBitmap(MediaMetadataCompat.METADATA_KEY_ART, bmp)
                }
                s.setMetadata(builder.build())
            }

            val playing = player.playWhenReady && player.playbackState == Player.STATE_READY
            val state = when {
                player.playbackState == Player.STATE_BUFFERING -> PlaybackStateCompat.STATE_BUFFERING
                playing -> PlaybackStateCompat.STATE_PLAYING
                else -> PlaybackStateCompat.STATE_PAUSED
            }
            s.setPlaybackState(
                PlaybackStateCompat.Builder()
                    .setActions(ACTIONS)
                    .setState(
                        state,
                        player.currentPosition.coerceAtLeast(0L),
                        if (playing) player.playbackParameters.speed else 0f,
                    )
                    .build(),
            )
        }
    }

    companion object {
        private const val TAG = "NightingaleHarmony"

        private const val ACTIONS = PlaybackStateCompat.ACTION_PLAY or
            PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_PLAY_PAUSE or
            PlaybackStateCompat.ACTION_STOP or
            PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
            PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
            PlaybackStateCompat.ACTION_SET_RATING or
            PlaybackStateCompat.ACTION_SEEK_TO or
            PlaybackStateCompat.ACTION_FAST_FORWARD or
            PlaybackStateCompat.ACTION_REWIND
    }
}

/**
 * 影子会话的唯一持有者。
 *
 * 播放服务和那条给控制中心用的 browse 服务都要拿同一条会话：谁先起来谁创建，
 * 另一个直接复用。播放服务起来后把 player 接上，销毁时只摘掉 player，会话留着，
 * 这样控制中心不会因为一次播放结束就丢掉卡片。
 */
@UnstableApi
object HarmonySessionHub {

    @Volatile
    private var session: HarmonyLegacySession? = null

    val token: MediaSessionCompat.Token? get() = session?.token

    @Synchronized
    fun ensure(context: Context): HarmonyLegacySession =
        session ?: HarmonyLegacySession(context.applicationContext).also {
            it.start()
            session = it
        }

    @Synchronized
    fun attach(player: Player) { session?.attach(player) }

    @Synchronized
    fun detach() { session?.detach() }

    @Synchronized
    fun sync() { session?.sync() }

    @Synchronized
    fun release() {
        session?.stop()
        session = null
    }
}
