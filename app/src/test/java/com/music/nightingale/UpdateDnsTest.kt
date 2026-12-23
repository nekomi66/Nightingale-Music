package com.music.nightingale

import com.music.nightingale.data.UpdateDns
import com.music.nightingale.data.UpdateDnsProvider
import com.music.nightingale.data.parseDohAnswers
import com.music.nightingale.data.parseIpv4Literal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class UpdateDnsTest {

    private fun ip(value: String): InetAddress = InetAddress.getByName(value)

    @Test
    fun `DoH answers keep only valid IPv4 A records`() {
        val body = """
            {"Status":0,"Answer":[
              {"name":"api.github.com.","type":1,"TTL":34,"data":"20.205.243.168"},
              {"name":"alias.","type":5,"data":"other.example"},
              {"name":"bad.","type":1,"data":"999.1.1.1"}
            ]}
        """.trimIndent()
        assertEquals(listOf("20.205.243.168"), parseDohAnswers(body).map { it.hostAddress })
        assertTrue(parseDohAnswers("""{"Status":3}""").isEmpty())
        assertNull(parseIpv4Literal("01.2.3.4"))
        assertNull(parseIpv4Literal("1.2.3"))
    }

    @Test
    fun `fastest healthy DoH provider wins and the result is cached`() {
        val executor = Executors.newFixedThreadPool(4)
        val firstCalls = AtomicInteger()
        val secondCalls = AtomicInteger()
        try {
            val dns = UpdateDns(
                providers = listOf(
                    UpdateDnsProvider {
                        firstCalls.incrementAndGet()
                        Thread.sleep(400)
                        listOf(ip("192.0.2.10"))
                    },
                    UpdateDnsProvider {
                        secondCalls.incrementAndGet()
                        listOf(ip("192.0.2.20"))
                    },
                    UpdateDnsProvider { emptyList() },
                ),
                systemLookup = { listOf(ip("192.0.2.99")) },
                clock = { 1_000L },
                latencyProbe = { address, _, _ ->
                    if (address.hostAddress == "192.0.2.20") 5L else 50L
                },
                executor = executor,
            )
            val first = dns.lookup("api.github.com")
            assertEquals(listOf("192.0.2.20"), first.map { it.hostAddress })
            val second = dns.lookup("api.github.com")
            assertEquals(first, second)
            assertEquals(1, firstCalls.get())
            assertEquals(1, secondCalls.get())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `failed DoH providers fall back to the system resolver`() {
        val executor = Executors.newFixedThreadPool(3)
        try {
            val dns = UpdateDns(
                providers = listOf(
                    UpdateDnsProvider { emptyList() },
                    UpdateDnsProvider { error("offline") },
                ),
                systemLookup = { listOf(ip("192.0.2.99")) },
                clock = { 1_000L },
                latencyProbe = { _, _, _ -> 10L },
                executor = executor,
            )
            assertEquals(
                listOf("192.0.2.99"),
                dns.lookup("github.com").map { it.hostAddress },
            )
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `resolved addresses are ordered by TCP connect latency`() {
        val executor = Executors.newFixedThreadPool(4)
        try {
            val dns = UpdateDns(
                providers = listOf(
                    UpdateDnsProvider {
                        listOf(ip("192.0.2.30"), ip("192.0.2.10"), ip("192.0.2.20"))
                    },
                ),
                systemLookup = { emptyList() },
                clock = { 1_000L },
                latencyProbe = { address, _, _ ->
                    when (address.hostAddress) {
                        "192.0.2.10" -> 40L
                        "192.0.2.20" -> 10L
                        else -> 70L
                    }
                },
                executor = executor,
            )
            assertEquals(
                listOf("192.0.2.20", "192.0.2.10", "192.0.2.30"),
                dns.lookup("api.github.com").map { it.hostAddress },
            )
        } finally {
            executor.shutdownNow()
        }
    }
}
