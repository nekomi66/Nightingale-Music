package com.music.nightingale

import com.music.nightingale.playback.playbackFailureMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * RES-001 at the UI edge: the player error shown to the listener now carries
 * the resolver's reason instead of only Media3's generic error code.
 */
class PlaybackFailureMessageTest {

    @Test
    fun `the deepest cause message is shown with the error code`() {
        val root = IOException("No enabled source could serve Pano: Netease failed: IOException: HTTP 403")
        val wrapped = RuntimeException("Source error", root)
        val message = playbackFailureMessage("ERROR_CODE_IO_BAD_HTTP_STATUS", wrapped)
        assertTrue(message.startsWith("Playback failed: ERROR_CODE_IO_BAD_HTTP_STATUS"))
        assertTrue(message.contains("No enabled source could serve Pano"))
        assertTrue(message.contains("HTTP 403"))
    }

    @Test
    fun `without a cause it keeps the previous error code only`() {
        assertEquals(
            "Playback failed: ERROR_CODE_IO_BAD_HTTP_STATUS",
            playbackFailureMessage("ERROR_CODE_IO_BAD_HTTP_STATUS", null),
        )
    }

    @Test
    fun `a very long cause message is capped`() {
        val message = playbackFailureMessage("ERROR_CODE_IO_UNSPECIFIED", RuntimeException("x".repeat(500)))
        assertTrue(message.length <= "Playback failed: ERROR_CODE_IO_UNSPECIFIED — ".length + 200)
    }
}
