package com.music.nightingale.playback.harmony

import android.app.Notification
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import org.json.JSONObject
import java.util.Locale

/**
 * Multi-OEM Media Center & Dynamic Island / Live Capsule adapter inspired by open-source
 * Android live-notification projects (HyperIsland Toolkit, FluidCapsule, LyricGetter,
 * Salt Player / Spotify / Kuwo media session conventions).
 *
 * Covers:
 * - Huawei HarmonyOS 4/5 & Honor MagicOS (Control Center + Live Capsule)
 * - Xiaomi / Redmi / POCO HyperOS 2/3 (Focus Notification & Super Island `miui.focus.param`)
 * - OPPO / OnePlus / Realme ColorOS (Fluid Cloud + Android 15/16 Promoted Ongoing)
 * - vivo / iQOO OriginOS (Atomic Island via standard MediaSessionCompat + MediaStyle)
 * - Samsung One UI (Now Bar + Promoted Live Updates)
 * - Meizu Flyme & Universal Status-Bar Lyric / Capsule (`FLAG_ALWAYS_SHOW_TICKER` + ticker extras)
 * - Google Pixel / AOSP (Android 15/16 Live Updates)
 */
object UniversalIslandAdapter {

    private const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"
    private const val EXTRA_MIUI_FOCUS_PARAM = "miui.focus.param"
    private const val EXTRA_MIUI_FOCUS_TICKER = "miui.focus.ticker"
    private const val EXTRA_FLYME_TICKER_ICON = "ticker_icon"
    private const val EXTRA_FLYME_TICKER_ICON_SWITCH = "ticker_icon_switch"
    private const val EXTRA_CUSTOM_LYRIC = "is_custom_lyric"

    /** Standard Flyme / LyricGetter flag to display active status-bar lyric ticker. */
    const val FLAG_ALWAYS_SHOW_TICKER = 0x01000000
    const val FLAG_ONLY_UPDATE_TICKER = 0x02000000

    private val manufacturerLower: String by lazy {
        Build.MANUFACTURER.orEmpty().lowercase(Locale.ROOT)
    }
    private val brandLower: String by lazy {
        Build.BRAND.orEmpty().lowercase(Locale.ROOT)
    }

    val isXiaomiFamily: Boolean
        get() = "xiaomi" in manufacturerLower || "redmi" in manufacturerLower || "poco" in manufacturerLower ||
            "xiaomi" in brandLower || "redmi" in brandLower || "poco" in brandLower

    val isFlymeFamily: Boolean
        get() = "meizu" in manufacturerLower || "meizu" in brandLower ||
            Build.DISPLAY.orEmpty().contains("flyme", ignoreCase = true)

    val isOppoFamily: Boolean
        get() = "oppo" in manufacturerLower || "oneplus" in manufacturerLower || "realme" in manufacturerLower

    val isVivoFamily: Boolean
        get() = "vivo" in manufacturerLower || "iqoo" in manufacturerLower

    val isSamsungFamily: Boolean
        get() = "samsung" in manufacturerLower || "samsung" in brandLower

    /** Queries Xiaomi HyperOS focus notification protocol version (0 = none, 2 = HyperOS 2, 3 = HyperOS 3 Super Island). */
    fun hyperOsFocusProtocolVersion(context: Context): Int {
        if (!isXiaomiFamily) return 0
        return runCatching {
            Settings.System.getInt(context.contentResolver, "notification_focus_protocol", 0)
        }.getOrDefault(0)
    }

    /**
     * Returns true if [packageName] is a trusted system media controller / control center /
     * island / car / wearable host on any major Android OEM.
     */
    fun isTrustedSystemController(packageName: String, uid: Int): Boolean {
        if (HarmonyMediaControlAdapter.isHarmonyControllerPackage(packageName, uid)) return true
        val pkg = packageName.lowercase(Locale.ROOT)
        return pkg == "android" ||
            pkg == "com.android.systemui" ||
            pkg == "com.android.bluetooth" ||
            pkg.startsWith("com.miui.") ||
            pkg.startsWith("com.xiaomi.") ||
            pkg.startsWith("com.oplus.") ||
            pkg.startsWith("com.coloros.") ||
            pkg.startsWith("com.heytap.") ||
            pkg.startsWith("com.oneplus.") ||
            pkg.startsWith("com.vivo.") ||
            pkg.startsWith("com.iqoo.") ||
            pkg.startsWith("com.samsung.") ||
            pkg.startsWith("com.sec.") ||
            pkg.startsWith("com.meizu.") ||
            pkg.startsWith("com.flyme.") ||
            pkg.startsWith("com.google.android.")
    }

    /**
     * Builds unified notification extras for all OEM media centers and Dynamic Islands.
     */
    fun buildNotificationExtras(
        context: Context,
        title: String,
        artist: String,
        isPlaying: Boolean,
        smallIconRes: Int,
        activeLyric: String? = null,
    ): Bundle = Bundle().apply {
        // 1. Huawei / Honor HarmonyOS Control Center
        putBoolean(HarmonyMediaControlAdapter.EXTRA_HUAWEI_CONTROL_CENTER, true)

        // 2. Android 15/16+ Native Live Updates / Promoted Ongoing (ColorOS 16 Fluid Cloud, One UI Now Bar, Pixel)
        if (Build.VERSION.SDK_INT >= 35 && isPlaying) {
            putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true)
        }

        // 3. Xiaomi HyperOS 2/3 Focus Notification & Super Island (only when device reports focus protocol >= 2)
        val focusVer = hyperOsFocusProtocolVersion(context)
        if (focusVer >= 2 && isPlaying) {
            val summary = activeLyric?.takeIf { it.isNotBlank() } ?: "$title - $artist"
            val shortTitle = title.take(18)
            val shortSub = (activeLyric?.takeIf { it.isNotBlank() } ?: artist).take(20)
            putString(EXTRA_MIUI_FOCUS_TICKER, summary.take(36))
            putString(
                EXTRA_MIUI_FOCUS_PARAM,
                buildHyperOsIslandJson(
                    title = shortTitle,
                    subtitle = shortSub,
                    ticker = summary.take(36),
                    cancel = false,
                ),
            )
        }

        // 4. Flyme / Universal Status-Bar Lyric & Capsule hooks (LyricGetter / SuperLyric compatible)
        if (!activeLyric.isNullOrBlank() && isPlaying) {
            putInt(EXTRA_FLYME_TICKER_ICON, smallIconRes)
            putBoolean(EXTRA_FLYME_TICKER_ICON_SWITCH, true)
            putBoolean(EXTRA_CUSTOM_LYRIC, true)
        }
    }

    /**
     * Applies post-build notification flags for Flyme / LyricGetter status-bar lyrics when active.
     */
    fun applyPostBuildFlags(
        notification: Notification,
        isPlaying: Boolean,
        activeLyric: String?,
        statusBarLyricEnabled: Boolean,
    ): Notification {
        if (statusBarLyricEnabled && isPlaying && !activeLyric.isNullOrBlank()) {
            notification.tickerText = activeLyric
            notification.flags = notification.flags or FLAG_ALWAYS_SHOW_TICKER
        }
        return notification
    }

    private fun buildHyperOsIslandJson(
        title: String,
        subtitle: String,
        ticker: String,
        cancel: Boolean,
    ): String = runCatching {
        val island = JSONObject().apply {
            put("islandProperty", 1)
            put(
                "bigIslandArea",
                JSONObject().apply {
                    put(
                        "imageTextInfoLeft",
                        JSONObject().apply {
                            put("type", 1)
                            put(
                                "textInfo",
                                JSONObject().apply {
                                    put("title", title)
                                    put("content", subtitle)
                                },
                            )
                        },
                    )
                },
            )
            put(
                "smallIslandArea",
                JSONObject().apply {
                    put(
                        "combinePicInfo",
                        JSONObject().apply {
                            put("title", title)
                        },
                    )
                },
            )
        }
        val paramV2 = JSONObject().apply {
            put("protocol", 1)
            put("enableFloat", false)
            put("updatable", true)
            put("cancel", cancel)
            put("ticker", ticker)
            put("aodTitle", "$title · $subtitle")
            put("param_island", island)
        }
        JSONObject().put("param_v2", paramV2).toString()
    }.getOrDefault("{}")
}
