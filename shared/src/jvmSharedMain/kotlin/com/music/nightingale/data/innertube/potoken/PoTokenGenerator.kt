package com.music.nightingale.data.innertube.potoken

/**
 * BotGuard PoToken minter interface (unused since YouTube Music playback is removed).
 */
interface PoTokenMinter {
    val isExpired: Boolean
    val isDead: Boolean
    suspend fun generatePoToken(identifier: String): String
    fun close()
}

class PoTokenGenerator(
    private val createMinter: suspend () -> PoTokenMinter,
    private val available: () -> Boolean = { false },
) {
    suspend fun getWebClientPoToken(videoId: String, sessionId: String): PoTokenResult? = null
    suspend fun close() {}
    fun asTokenProvider(): Any? = null
}
