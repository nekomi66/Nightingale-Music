package com.music.nightingale.playback.harmony

import android.content.ComponentName
import android.os.Bundle
import android.os.Process
import android.support.v4.media.MediaBrowserCompat
import androidx.media.MediaBrowserServiceCompat
import androidx.media3.common.util.UnstableApi
import com.music.nightingale.playback.PlaybackService
import com.music.nightingale.data.DebugLog as Log

/**
 * 应答系统媒体绑定的那条服务。
 *
 * 华为 / 鸿蒙的控制中心先按 `android.media.browse.MediaBrowserService` 绑上来，
 * 再伸手要 session token；以前这个 action 挂在 Media3 的播放服务上，交出去的是
 * Media3 的 token，控制中心不认。Spotify 把 Media3 那条整个停用、只留旧式这条，
 * 酷我从头到尾都是旧式——这里照同一条路：由本服务应答绑定，交出
 * [HarmonySessionHub] 那条 MediaSessionCompat 的 token。
 *
 * 曲库浏览没有丢：本服务同时作为一个旧式客户端连回 Media3 的播放服务，把根节点、
 * 子节点、单项与搜索原样转发过去，所以 Android Auto 那类要翻曲库的客户端照常。
 */
@UnstableApi
class HarmonyBrowserService : MediaBrowserServiceCompat() {

    private var upstream: MediaBrowserCompat? = null
    private var connected = false
    private val waiting = mutableListOf<(MediaBrowserCompat) -> Unit>()
    private val failed = mutableListOf<() -> Unit>()

    override fun onCreate() {
        super.onCreate()
        // 不等播放开始：控制中心可能在放歌之前就来绑，那时也要拿得到 token。
        sessionToken = HarmonySessionHub.ensure(this).token
        Log.d(TAG, "harmony browser service ready")
    }

    override fun onDestroy() {
        runCatching { upstream?.disconnect() }
        upstream = null
        connected = false
        waiting.clear()
        failed.clear()
        super.onDestroy()
    }

    /** 连回 Media3 那条播放服务；显式组件绑定，不依赖它的 intent-filter。 */
    private fun upstream(): MediaBrowserCompat {
        upstream?.let { return it }
        val browser = MediaBrowserCompat(
            this,
            ComponentName(this, PlaybackService::class.java),
            object : MediaBrowserCompat.ConnectionCallback() {
                override fun onConnected() {
                    connected = true
                    val queued = waiting.toList()
                    waiting.clear()
                    failed.clear()
                    queued.forEach { runCatching { it(upstream ?: return@forEach) } }
                }

                override fun onConnectionFailed() {
                    connected = false
                    runCatching { upstream?.disconnect() }
                    upstream = null
                    val queued = failed.toList()
                    waiting.clear()
                    failed.clear()
                    queued.forEach { runCatching { it() } }
                }

                override fun onConnectionSuspended() {
                    connected = false
                    runCatching { upstream?.disconnect() }
                    upstream = null
                }
            },
            null,
        )
        upstream = browser
        runCatching { browser.connect() }
        return browser
    }

    private fun withUpstream(action: (MediaBrowserCompat) -> Unit, onFail: () -> Unit) {
        val browser = upstream()
        if (connected) {
            runCatching { action(browser) }.onFailure { onFail() }
        } else {
            waiting += action
            failed += onFail
        }
    }

    override fun onGetRoot(
        clientPackageName: String,
        clientUid: Int,
        rootHints: Bundle?,
    ): BrowserRoot? {
        val allowed = clientPackageName == packageName ||
            clientUid == Process.SYSTEM_UID ||
            UniversalIslandAdapter.isTrustedSystemController(clientPackageName, clientUid)
        if (!allowed) return null
        upstream()
        return BrowserRoot(ROOT_ID, HarmonyMediaControlAdapter.buildSessionExtras())
    }

    override fun onLoadChildren(
        parentId: String,
        result: Result<MutableList<MediaBrowserCompat.MediaItem>>,
    ) {
        result.detach()
        withUpstream({ browser ->
            val id = if (parentId == ROOT_ID) browser.root else parentId
            browser.subscribe(id, object : MediaBrowserCompat.SubscriptionCallback() {
                override fun onChildrenLoaded(
                    parentId: String,
                    children: MutableList<MediaBrowserCompat.MediaItem>,
                ) {
                    runCatching { browser.unsubscribe(parentId, this) }
                    runCatching { result.sendResult(children) }
                }

                override fun onError(parentId: String) {
                    runCatching { result.sendResult(mutableListOf()) }
                }
            })
        }, { runCatching { result.sendResult(mutableListOf()) } })
    }

    override fun onLoadItem(
        itemId: String,
        result: Result<MediaBrowserCompat.MediaItem>,
    ) {
        result.detach()
        withUpstream({ browser ->
            browser.getItem(itemId, object : MediaBrowserCompat.ItemCallback() {
                override fun onItemLoaded(item: MediaBrowserCompat.MediaItem?) {
                    runCatching { result.sendResult(item) }
                }

                override fun onError(itemId: String) {
                    runCatching { result.sendResult(null) }
                }
            })
        }, { runCatching { result.sendResult(null) } })
    }

    override fun onSearch(
        query: String,
        extras: Bundle?,
        result: Result<MutableList<MediaBrowserCompat.MediaItem>>,
    ) {
        result.detach()
        withUpstream({ browser ->
            browser.search(query, extras, object : MediaBrowserCompat.SearchCallback() {
                override fun onSearchResult(
                    query: String,
                    extras: Bundle?,
                    items: MutableList<MediaBrowserCompat.MediaItem>,
                ) {
                    runCatching { result.sendResult(items) }
                }

                override fun onError(query: String, extras: Bundle?) {
                    runCatching { result.sendResult(mutableListOf()) }
                }
            })
        }, { runCatching { result.sendResult(mutableListOf()) } })
    }

    companion object {
        private const val TAG = "NightingaleHarmony"
        private const val ROOT_ID = "nightingale_root"
    }
}
