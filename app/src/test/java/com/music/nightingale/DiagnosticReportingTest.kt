package com.music.nightingale

import com.music.nightingale.data.DiagnosticReporting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * Sentry noise filtering and the crash-reporting opt-in gate.
 *
 * The filter is deliberately free of Sentry event construction so it can be
 * exercised on the JVM: it accepts the throwable and the mechanism types, which
 * is everything the [DiagnosticReporting.sync] callback extracts from an event.
 */
class DiagnosticReportingTest {

    @Test
    fun `okhttp interceptor and event listener events are transport noise`() {
        assertTrue(
            DiagnosticReporting.isTransportNoiseEvent(
                RuntimeException("HTTP 530"),
                listOf("SentryOkHttpInterceptor"),
            ),
        )
        assertTrue(
            DiagnosticReporting.isTransportNoiseEvent(
                null,
                listOf("SentryOkHttpEventListener"),
            ),
        )
    }

    @Test
    fun `an unrelated exception is still reported`() {
        assertFalse(
            DiagnosticReporting.isTransportNoiseEvent(
                IllegalStateException("real app bug"),
                listOf("uncaughtException"),
            ),
        )
        assertFalse(DiagnosticReporting.isTransportNoiseEvent(null, emptyList()))
    }

    @Test
    fun `the transport exception class is noise even without a mechanism`() {
        assertTrue(
            DiagnosticReporting.isTransportNoiseEvent(
                RuntimeException("HTTP 530"),
                emptyList(),
                transportExceptionClass = RuntimeException::class.java.name,
            ),
        )
    }

    @Test
    fun `a transport exception nested in another cause is still noise`() {
        val outer = IOException("resolution failed", RuntimeException("HTTP 567"))
        assertTrue(
            DiagnosticReporting.isTransportNoiseEvent(
                outer,
                emptyList(),
                transportExceptionClass = RuntimeException::class.java.name,
            ),
        )
    }

    @Test
    fun `enabling crash reporting requires confirmation and cancelling leaves it unchanged`() {
        assertTrue(DiagnosticReporting.requiresConfirmation(currentlyEnabled = false, requestedEnabled = true))
        assertFalse(DiagnosticReporting.requiresConfirmation(currentlyEnabled = true, requestedEnabled = true))
        assertFalse(DiagnosticReporting.requiresConfirmation(currentlyEnabled = false, requestedEnabled = false))

        // Cancel/dismiss: no change.
        assertNull(
            DiagnosticReporting.nextCrashReportingValue(
                currentlyEnabled = false,
                requestedEnabled = true,
                confirmed = false,
            ),
        )
        // Confirm: switch turns on.
        assertEquals(
            true,
            DiagnosticReporting.nextCrashReportingValue(
                currentlyEnabled = false,
                requestedEnabled = true,
                confirmed = true,
            ),
        )
        // Turning off is immediate and never needs a dialog.
        assertEquals(
            false,
            DiagnosticReporting.nextCrashReportingValue(
                currentlyEnabled = true,
                requestedEnabled = false,
                confirmed = false,
            ),
        )
        assertNull(
            DiagnosticReporting.nextCrashReportingValue(
                currentlyEnabled = false,
                requestedEnabled = false,
                confirmed = true,
            ),
        )
    }
}
