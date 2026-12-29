package com.music.nightingale.data.sources

/**
 * The kinds of source this build knows how to talk to.
 *
 * Fixed and small on purpose. **[rank] is the order sources are tried** — see
 * `SourceRegistry.active()`, which sorts on it — so the sources a user added
 * come first, then the legacy built-in module kind, then JioSaavn, then
 * YouTube Music. Adding a source means adding a [MusicSource]
 * implementation and an entry here, which is the point — every protocol the
 * app speaks is one someone can read in this repo, and a source can't teach
 * the app a new way to behave after it ships.
 *
 * What varies per *instance* — which index, whose module — is [SourceConfig].
 */
enum class SourceKind(
    val label: String,
    val detail: String,
    /** The chips under the name on the sources screen. */
    val labels: List<String>,
    /** Whether an instance needs a URL before it can do anything — and so needs an editor. */
    val needsServer: Boolean,
    /** Whether this kind can serve bit-exact audio when asked. */
    val canServeLossless: Boolean,
    /**
     * Whether this kind answers quickly enough to be worth asking *before* a
     * track is played, so its copy can be pinned and cached ahead of time.
     *
     * Measured on this device, the gap is not close: JioSaavn answers a search
     * and hands back a stream URL in about 0.4s, while a module index takes
     * 7-13s to walk its backends — and read-ahead runs on the track *after* the
     * one playing, so a lookup that slow is usually still going when the
     * listener arrives. A wasted JioSaavn resolve costs one HTTP round trip; a
     * wasted module resolve costs a QuickJS engine, an index fetch and several
     * backend searches. The first is worth spending speculatively and the
     * second is not.
     *
     * False for [YOUTUBE] as well, though it *is* warmed ahead of time — that
     * happens through its own read-ahead in
     * [AudioCache][com.music.nightingale.playback.AudioCache], which speaks video
     * ids directly and needs no cross-source match to find the track.
     */
    val worthPrefetching: Boolean = false,
    /**
     * Where this kind sits in the walk, low first.
     *
     * Separate from [ordinal] because two kinds share a position: an addon and
     * a module index are both sources the user added on purpose, and which of
     * *those* is asked first is theirs to set by dragging — see
     * [SourceRegistry.reorderAddons][com.music.nightingale.data.sources.SourceRegistry.reorderAddons].
     * Sorting on `ordinal` made that impossible to express: a stable sort would
     * always put every addon ahead of every module index whatever order the
     * list was in, so the drag would have moved a row on screen and changed
     * nothing about what was actually asked first.
     */
    val rank: Int,
) {
    /**
     * An addon server the user pointed at themselves.
     *
     * The one kind that can be added on the sources screen, and the answer to
     * "who supplies the catalogue" now that it is nobody this app ships with.
     * An addon is a plain HTTP server — `/manifest.json`, `/search`, `/stream`,
     * JSON both ways — so unlike [MODULE] there is no code to download and
     * nothing to sandbox: the app asks questions and reads answers.
     *
     * Any number may be configured, tried in the order they were added, which
     * is why this carries no single-instance rule of the sort [CUSTOM_MODULE]
     * had. Declared first so a source the user chose on purpose is asked before
     * anything the app fell back to.
     */
    ADDON(
        label = "Addon",
        detail = "An addon server you host or were given a link to. Searched and streamed over " +
            "plain HTTP — no code is downloaded or run.",
        labels = listOf("FLAC", "Lossless", "Hi-Res"),
        needsServer = true,
        canServeLossless = true,
        // Literal, not [USER_ADDED]: an enum entry is constructed before
        // its own companion exists.
        rank = 0,
    ),

    /**
     * A module index the user pointed at themselves.
     *
     * Legacy, and no longer offered: the sources screen has no way to add one
     * and [ADDON] is what that entry point creates now. Kept as a kind so an
     * index configured by an earlier build keeps working for whoever still has
     * one — same protocol as [MODULE], served by the same [ModuleSource].
     */
    CUSTOM_MODULE(
        label = "Custom module",
        detail = "Your own compatible module index. Tried before the built-in one.",
        labels = listOf("FLAC", "Lossless", "Hi-Res", "Plugins"),
        needsServer = true,
        canServeLossless = true,
        // Literal, not [USER_ADDED]: an enum entry is constructed before
        // its own companion exists.
        rank = 0,
    ),

    /**
     * A URL to a compatible module-index JSON.
     *
     * The index lists JS plugin descriptors; each plugin ships a JS file
     * that exports `searchTracks()` and `getTrackStreamUrl()`. The app
     * fetches the index, loads each plugin's JS into a QuickJS sandbox,
     * and calls those functions.
     *
     * The JS runs in a sandboxed QuickJS VM with no access to the Android
     * runtime, only to a wired-in `fetch()` implementation.
     *
     * Legacy, and no longer created by anything: this kind was only ever
     * seeded from a build-time index URL, which this build no longer carries.
     * [SourceRegistry.init] drops any left over from an install that did. Kept
     * so the enum a stored config names still exists — see the decode there,
     * which loses an entry whose kind it cannot resolve.
     */
    MODULE(
        label = "Module source",
        detail = "A URL to a compatible module index. Modules are JS plugins that " +
            "can search and stream from services like Tidal, Qobuz, Apple Music and more.",
        labels = listOf("FLAC", "Lossless", "Hi-Res", "Plugins"),
        needsServer = true,
        canServeLossless = true,
        rank = 1,
    ),

    SUBSONIC(
        label = "Navidrome / OpenSubsonic",
        detail = "Self-hosted Navidrome or OpenSubsonic music server with lossless streaming and structured lyrics.",
        labels = listOf("FLAC", "Self-Hosted", "OpenSubsonic"),
        needsServer = true,
        canServeLossless = true,
        worthPrefetching = true,
        rank = 0,
    ),

    NETEASE(
        label = "网易云音乐",
        detail = "Netease Cloud Music streaming with lossless/Hi-Res tiers, playlists, charts, and word-synced YRC lyrics.",
        labels = listOf("Hi-Res", "FLAC", "YRC Lyrics"),
        needsServer = false,
        canServeLossless = true,
        worthPrefetching = true,
        rank = 1,
    ),

    BILIBILI(
        label = "Bilibili 音乐",
        detail = "Bilibili music zone streaming with DASH FLAC/Dolby audio, rankings, and CC subtitle lyrics.",
        labels = listOf("FLAC", "Dolby", "CC Lyrics"),
        needsServer = false,
        canServeLossless = true,
        worthPrefetching = true,
        rank = 2,
    ),

    KUWO(
        label = "酷我音乐",
        detail = "Kuwo Music streaming with lossless FLAC / 320kbps MP3, curated charts, and synced LRC lyrics.",
        labels = listOf("FLAC", "320kbps", "LRC Lyrics"),
        needsServer = false,
        canServeLossless = true,
        worthPrefetching = true,
        rank = 2,
    ),

    KUGOU_CONCEPT(
        label = "酷狗音乐概念版",
        detail = "酷狗音乐概念版（appid=3116）直连搜索、无损/320k 解析与每日自动签到领 VIP。",
        labels = listOf("FLAC", "概念版VIP", "自动签到"),
        needsServer = false,
        canServeLossless = true,
        worthPrefetching = true,
        rank = 2,
    ),

    QISHUI(
        label = "汽水音乐",
        detail = "汽水音乐（Soda Music / Luna）搜索、推荐流与扫码登录个人歌单；公开播放通常为 AAC/M4A，按实际返回识别试听。",
        labels = listOf("扫码登录", "个人歌单", "AAC/M4A"),
        needsServer = false,
        canServeLossless = false,
        worthPrefetching = true,
        rank = 2,
    ),

    JIOSAAVN(
        label = "JioSaavn",
        detail = "可选海外源（最高 320kbps AAC），曲库匹配偶尔可能偏差",
        labels = listOf("高品", "320kbps"),
        needsServer = false,
        canServeLossless = false,
        worthPrefetching = true,
        rank = 3,
    ),

    YOUTUBE(
        label = "YouTube Music (Removed)",
        detail = "Removed in this build.",
        labels = emptyList(),
        needsServer = false,
        canServeLossless = false,
        rank = 99,
    ),
    ;

    /** Whether this is a source the user configured, rather than one that ships. */
    val isUserAdded: Boolean get() = rank == USER_ADDED

    companion object {
        /**
         * The shared rank of every source the user added. Their order among
         * themselves is the stored list order, which is what a drag rewrites.
         */
        const val USER_ADDED = 0
    }
}
