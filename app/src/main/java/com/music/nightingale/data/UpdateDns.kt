package com.music.nightingale.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.UnknownHostException
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * A DNS resolver used only by the updater's HTTP clients.
 *
 * The updater talks to GitHub, which is not always reachable through the
 * phone's system resolver on every domestic network. It races a few DoH
 * providers, accepts the first valid answer (the fastest healthy line),
 * orders the returned addresses by TCP connect latency, caches the result for
 * a short TTL, and falls back to the system resolver if every DoH line fails.
 *
 * It deliberately does not alter [Dns.SYSTEM] or any other client in the app.
 */
internal fun interface UpdateDnsProvider {
    fun resolve(hostname: String): List<InetAddress>
}

internal class DohDnsProvider(
    private val label: String,
    private val endpoint: String,
    private val client: OkHttpClient,
) : UpdateDnsProvider {
    override fun resolve(hostname: String): List<InetAddress> {
        val url = endpoint.toHttpUrl().newBuilder()
            .addQueryParameter("name", hostname)
            .addQueryParameter("type", "A")
            .build()
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/dns-json")
            .header("User-Agent", "NightingaleMusic-Updater")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return emptyList()
            return parseDohAnswers(response.body?.string().orEmpty())
        }
    }

    override fun toString(): String = label
}

internal class UpdateDns(
    private val providers: List<UpdateDnsProvider>,
    private val systemLookup: (String) -> List<InetAddress> = { Dns.SYSTEM.lookup(it) },
    private val probePort: Int = 443,
    private val probeConnectTimeoutMs: Int = 650,
    private val providerBudgetMs: Long = 2_200,
    private val probeBudgetMs: Long = 900,
    private val cacheTtlMs: Long = 10 * 60 * 1000L,
    private val clock: () -> Long = System::currentTimeMillis,
    private val latencyProbe: (InetAddress, Int, Int) -> Long? = ::probeTcpLatency,
    private val executor: ExecutorService = UPDATE_DNS_EXECUTOR,
) : Dns {

    private data class CacheEntry(val addresses: List<InetAddress>, val atMs: Long)

    private data class Attempt(
        val provider: String,
        val addresses: List<InetAddress>,
        val elapsedMs: Long,
    )

    private val cache = ConcurrentHashMap<String, CacheEntry>()
    private val hostLocks = ConcurrentHashMap<String, Any>()

    override fun lookup(hostname: String): List<InetAddress> {
        val now = clock()
        cached(hostname, now)?.let { return it }
        val hostLock = hostLocks.computeIfAbsent(hostname.lowercase()) { Any() }
        synchronized(hostLock) {
            val again = clock()
            cached(hostname, again)?.let { return it }
            val addresses = resolveViaProviders(hostname).ifEmpty { resolveSystem(hostname) }
            if (addresses.isEmpty()) throw UnknownHostException("No address for $hostname")
            val ordered = orderByConnectLatency(addresses)
            cache[hostname] = CacheEntry(ordered, clock())
            return ordered
        }
    }

    private fun cached(hostname: String, now: Long): List<InetAddress>? {
        val entry = cache[hostname] ?: return null
        val age = now - entry.atMs
        if (age in 0 until cacheTtlMs) return entry.addresses
        cache.remove(hostname, entry)
        return null
    }

    private fun resolveViaProviders(hostname: String): List<InetAddress> {
        if (providers.isEmpty()) return emptyList()
        val completions = ExecutorCompletionService<Attempt>(executor)
        val providerFutures = providers.map { provider ->
            completions.submit(Callable {
                val started = System.nanoTime()
                val addresses = runCatching { provider.resolve(hostname) }.getOrDefault(emptyList())
                Attempt(
                    provider = provider.toString(),
                    addresses = addresses,
                    elapsedMs = (System.nanoTime() - started) / 1_000_000L,
                )
            })
        }
        val systemFuture = executor.submit(Callable {
            runCatching { systemLookup(hostname) }.getOrDefault(emptyList())
        })
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(providerBudgetMs)
        var remaining = providers.size
        while (remaining > 0) {
            val left = deadline - System.nanoTime()
            if (left <= 0L) break
            val future = completions.poll(left, TimeUnit.NANOSECONDS) ?: break
            val attempt = runCatching { future.get() }.getOrNull() ?: continue
            remaining--
            if (attempt.addresses.isNotEmpty()) {
                providerFutures.forEach { if (!it.isDone) it.cancel(true) }
                systemFuture.cancel(true)
                DebugLog.d(
                    "UpdateDns",
                    "$hostname via ${attempt.provider} in ${attempt.elapsedMs}ms",
                )
                return attempt.addresses
            }
        }
        providerFutures.forEach { if (!it.isDone) it.cancel(true) }
        val systemAddresses = runCatching { systemFuture.get(0, TimeUnit.MILLISECONDS) }
            .getOrNull()
            .orEmpty()
        return systemAddresses.ifEmpty { resolveSystem(hostname) }
    }

    private fun resolveSystem(hostname: String): List<InetAddress> =
        runCatching { systemLookup(hostname) }.getOrDefault(emptyList())

    private fun orderByConnectLatency(addresses: List<InetAddress>): List<InetAddress> {
        if (addresses.size <= 1) return addresses
        val completions = ExecutorCompletionService<Pair<InetAddress, Long?>>(executor)
        val futures = addresses.map { address ->
            completions.submit(Callable {
                val latency = runCatching {
                    latencyProbe(address, probePort, probeConnectTimeoutMs)
                }.getOrNull()
                address to latency
            })
        }
        val results = HashMap<InetAddress, Long?>()
        var remaining = addresses.size
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(probeBudgetMs)
        while (remaining > 0) {
            val left = deadline - System.nanoTime()
            if (left <= 0L) break
            val future = completions.poll(left, TimeUnit.NANOSECONDS) ?: break
            val result = runCatching { future.get() }.getOrNull() ?: continue
            results[result.first] = result.second
            remaining--
        }
        futures.forEach { if (!it.isDone) it.cancel(true) }
        return addresses.sortedWith(compareBy<InetAddress> { results[it] ?: Long.MAX_VALUE })
    }
}

internal fun parseDohAnswers(body: String): List<InetAddress> {
    if (body.isBlank()) return emptyList()
    val root = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
        ?: return emptyList()
    val status = (root["Status"] as? JsonPrimitive)?.intOrNull ?: 0
    if (status != 0) return emptyList()
    val answers = root["Answer"] as? JsonArray ?: return emptyList()
    return answers.mapNotNull { element ->
        val answer = element as? JsonObject ?: return@mapNotNull null
        val type = (answer["type"] as? JsonPrimitive)?.intOrNull
        if (type != 1) return@mapNotNull null
        val data = (answer["data"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
        parseIpv4Literal(data)
    }.distinct()
}

internal fun parseIpv4Literal(raw: String): InetAddress? {
    val parts = raw.trim().split('.')
    if (parts.size != 4) return null
    val bytes = ByteArray(4)
    for ((index, part) in parts.withIndex()) {
        if (part.isEmpty() || part.length > 3 || part.any { it !in '0'..'9' }) return null
        if (part.length > 1 && part[0] == '0') return null
        val value = part.toIntOrNull() ?: return null
        if (value !in 0..255) return null
        bytes[index] = value.toByte()
    }
    return InetAddress.getByAddress(bytes)
}

internal fun probeTcpLatency(address: InetAddress, port: Int, timeoutMs: Int): Long? {
    val started = System.nanoTime()
    return runCatching {
        Socket().use { socket ->
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(address, port), timeoutMs)
            (System.nanoTime() - started) / 1_000_000L
        }
    }.getOrNull()
}

internal fun defaultUpdateDns(): UpdateDns {
    val dohClient = Http.transportClient.newBuilder()
        .connectTimeout(1_200, TimeUnit.MILLISECONDS)
        .readTimeout(1_500, TimeUnit.MILLISECONDS)
        .callTimeout(1_800, TimeUnit.MILLISECONDS)
        .build()
    return UpdateDns(
        providers = listOf(
            DohDnsProvider("AliDNS", "https://dns.alidns.com/resolve", dohClient),
            DohDnsProvider("DNSPod", "https://doh.pub/dns-query", dohClient),
            DohDnsProvider("360DoH", "https://doh.360.cn/resolve", dohClient),
            DohDnsProvider("Cloudflare", "https://cloudflare-dns.com/dns-query", dohClient),
            DohDnsProvider("Quad9", "https://dns.quad9.net:5053/dns-query", dohClient),
        ),
    )
}

private val UPDATE_DNS_EXECUTOR: ExecutorService = Executors.newCachedThreadPool { runnable ->
    Thread(runnable, "nightingale-update-dns").apply { isDaemon = true }
}
