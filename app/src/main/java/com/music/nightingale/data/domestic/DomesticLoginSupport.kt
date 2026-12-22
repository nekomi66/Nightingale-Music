package com.music.nightingale.data.domestic

import java.util.Locale

/**
 * Pure cookie helpers shared by the domestic login dialog.
 *
 * Kept outside the Compose/WebView file so JVM unit tests can exercise the
 * merge priority without an Android WebView provider.
 */

/**
 * Merges cookie headers in priority order (first non-empty value wins).
 *
 * The dialog passes the freshest source first (`extraRaw` from the page or a
 * manual paste, then the current URL, then the platform's cookie domains).
 * Previously the last domain won, so a stale or empty `sessionid` on one
 * Douyin/Qishui domain could overwrite the fresh login on another.
 *
 * KuGoo's compound `KuGoo=token=…&userid=…&…` value is still unpacked into
 * its individual cookies, but only for names not already supplied directly.
 */
fun mergeDomesticCookies(rawCookiesInPriorityOrder: List<String>): String {
    val map = LinkedHashMap<String, String>()
    for (raw in rawCookiesInPriorityOrder) {
        if (raw.isBlank()) continue
        raw.split(';').forEach { part ->
            val idx = part.indexOf('=')
            if (idx <= 0) return@forEach
            val key = part.substring(0, idx).trim()
            val value = part.substring(idx + 1).trim()
            if (key.isEmpty() || value.isEmpty()) return@forEach
            map.putIfAbsent(key, value)
        }
    }
    val kuGoo = map.entries.firstOrNull { it.key.equals("KuGoo", ignoreCase = true) }?.value
    if (kuGoo != null && kuGoo.contains('&') && kuGoo.contains('=')) {
        kuGoo.split('&').forEach { sub ->
            val si = sub.indexOf('=')
            if (si > 0) {
                val subKey = sub.substring(0, si).trim()
                val subValue = sub.substring(si + 1).trim()
                if (subKey.isNotEmpty() && subValue.isNotEmpty()) {
                    map.putIfAbsent(subKey, subValue)
                }
            }
        }
    }
    return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
}

fun domesticCookieValue(header: String, name: String): String {
    val wanted = name.lowercase(Locale.ROOT)
    header.split(';').forEach { part ->
        val idx = part.indexOf('=')
        if (idx > 0 && part.substring(0, idx).trim().lowercase(Locale.ROOT) == wanted) {
            return part.substring(idx + 1).trim()
        }
    }
    return ""
}

/**
 * Platform identity marker used to distinguish a fresh login from stale
 * WebView cookies left by a previous account. Returns "" when no marker name
 * has a non-blank, non-"0" value.
 */
fun domesticCookieMarker(header: String, names: List<String>): String {
    names.forEach { name ->
        val value = domesticCookieValue(header, name)
        if (value.isNotBlank() && value != "0") return "$name=$value"
    }
    return ""
}
