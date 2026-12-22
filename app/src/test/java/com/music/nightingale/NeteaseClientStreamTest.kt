package com.music.nightingale

import com.music.nightingale.data.neri.NeteaseClient
import com.music.nightingale.data.neri.NeteaseCookieStore
import com.music.nightingale.data.neri.NeteaseStream
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.system.measureTimeMillis

/**
 * NET-002: the quality ladder is fetched in parallel and the highest full-length
 * tier wins. The request function is injected so this never touches the network.
 */
class NeteaseClientStreamTest {

    private fun stream(
        level: String,
        isPreview: Boolean = false,
        fee: Int = 0,
    ) = NeteaseStream(
        url = "https://cdn.example/$level",
        bitrateKbps = if (level == "jymaster") 4608 else 320,
        type = if (level == "jymaster") "flac" else "mp3",
        level = level,
        isPreview = isPreview,
        fee = fee,
    )

    @Test
    fun `all quality tiers are requested in parallel`() = runBlocking {
        val elapsed = measureTimeMillis {
            val result = NeteaseClient.resolveStreamUrlWith(
                songId = 1L,
                preferredLevel = "jymaster",
                expectedDurationMs = 180_000L,
                allowPreview = false,
            ) { _, level, _ ->
                delay(200)
                stream(level)
            }
            assertEquals("jymaster", result?.level)
        }
        // Six serial 200ms requests would take >= 1200ms; parallel is one delay.
        assertTrue("took ${elapsed}ms, so tiers were fetched serially", elapsed < 900)
    }

    @Test
    fun `the highest full-length tier wins even when lower tiers arrive first`() = runBlocking {
        val result = NeteaseClient.resolveStreamUrlWith(
            songId = 1L,
            preferredLevel = "jymaster",
            expectedDurationMs = 180_000L,
            allowPreview = false,
        ) { _, level, _ ->
            delay(if (level == "jymaster") 250 else 20)
            stream(level)
        }
        assertEquals("jymaster", result?.level)
    }

    @Test
    fun `a preview is returned only when the caller allows it`() = runBlocking {
        val request: suspend (Long, String, Long) -> NeteaseStream? = { _, level, _ ->
            delay(20)
            stream(level, isPreview = true)
        }
        assertNull(
            NeteaseClient.resolveStreamUrlWith(
                songId = 1L,
                preferredLevel = "lossless",
                expectedDurationMs = 180_000L,
                allowPreview = false,
                request = request,
            ),
        )
        assertEquals(
            "lossless",
            NeteaseClient.resolveStreamUrlWith(
                songId = 1L,
                preferredLevel = "lossless",
                expectedDurationMs = 180_000L,
                allowPreview = true,
                request = request,
            )?.level,
        )
    }

    @Test
    fun `a vip preview cancels the lower tiers and still reports no full stream`() = runBlocking {
        val elapsed = measureTimeMillis {
            val result = NeteaseClient.resolveStreamUrlWith(
                songId = 1L,
                preferredLevel = "jymaster",
                expectedDurationMs = 180_000L,
                allowPreview = false,
            ) { _, level, _ ->
                if (level == "jymaster") {
                    stream(level, isPreview = true, fee = 1)
                } else {
                    delay(3_000)
                    stream(level)
                }
            }
            assertNull(result)
        }
        assertTrue("lower tiers were not cancelled (${elapsed}ms)", elapsed < 1_000)
    }

    @Test
    fun `cancelling the caller cancels every in-flight tier`() = runBlocking {
        val elapsed = measureTimeMillis {
            val result = withTimeoutOrNull(80) {
                NeteaseClient.resolveStreamUrlWith(
                    songId = 1L,
                    preferredLevel = "jymaster",
                    expectedDurationMs = 180_000L,
                    allowPreview = false,
                ) { _, _, _ ->
                    delay(5_000)
                    null
                }
            }
            assertNull(result)
        }
        assertTrue("cancellation waited for the requests (${elapsed}ms)", elapsed < 1_000)
    }

    @Test
    fun `the netease account key changes with the account and is empty when logged out`() {
        assertEquals("", NeteaseCookieStore.accountKeyFor(emptyMap()))
        assertEquals("", NeteaseCookieStore.accountKeyFor(mapOf("MUSIC_U" to " ")))
        val first = NeteaseCookieStore.accountKeyFor(mapOf("MUSIC_U" to "account-a"))
        val second = NeteaseCookieStore.accountKeyFor(mapOf("MUSIC_U" to "account-b"))
        assertTrue(first.isNotBlank())
        assertNotEquals(first, second)
        assertEquals(first, NeteaseCookieStore.accountKeyFor(mapOf("MUSIC_U" to "account-a", "os" to "pc")))
    }
}
