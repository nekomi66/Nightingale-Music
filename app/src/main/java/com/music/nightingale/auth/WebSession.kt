package com.music.nightingale.auth

/**
 * Legacy account-browser mode kept only so existing call sites compile.
 * Google/YouTube sign-in has been removed from this build.
 */
enum class WebSessionMode {
    SIGN_IN,
    SWITCH_CHANNEL,
}

/**
 * A legacy captured browser session. No Google login flow creates one any
 * more; the type remains for the domestic account plumbing that serializes it.
 */
data class CapturedSession(
    val cookie: String,
    val pageId: String?,
    val dataSyncId: String?,
    val authUser: String?,
    val visitorData: String?,
    val clientVersion: String?,
    val loggedIn: Boolean,
)

/**
 * Google/YouTube web sessions are no longer installed or cleared by this app.
 * The cookie jar is left alone; the domestic login dialogs manage their own
 * WebView state.
 */
object BrowserSession {
    @Suppress("UNUSED_PARAMETER")
    fun installGoogleCookies(cookieHeader: String) = Unit

    fun clearGoogleCookies() = Unit
}
