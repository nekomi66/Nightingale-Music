package com.music.nightingale.data

import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.Source
import okio.buffer
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * One shared OkHttp transport for the whole app, with a WebDAV-authenticated
 * wrapper for the configured WebDAV server. Both clients share the dispatcher,
 * connection pool and DNS. Callers talking to third-party source endpoints use
 * [transportClient], so a hostname match cannot attach the WebDAV credential.
 *
 * Sharing matters: googlevideo binds a stream URL to the connection context of
 * the `player` request that minted it. If Innertube and ExoPlayer used
 * separate HTTP stacks they could resolve to different addresses (v4 vs v6)
 * and the media fetch would come back 403. Sharing the transport keeps DNS,
 * address family and connection pooling identical for both.
 *
 * That sharing has a cost the defaults don't budget for. Every request the
 * app makes — [Innertube]'s player/browse calls, NewPipe's own signature and
 * `next`-endpoint fetches, [ChunkedDataSource][com.music.nightingale.playback.ChunkedDataSource]
 * and [AudioCache][com.music.nightingale.playback.AudioCache]'s multi-megabyte
 * chunk downloads, and every [StreamResolver] probe — funnels through this
 * transport, and OkHttp's stock [Dispatcher] allows only 5 requests in
 * flight to a single host at a time. A track streaming while its successor
 * pre-caches is two or three of those requests already; a resolve running
 * alongside them queues behind whichever is occupying the rest — invisibly,
 * since a request stuck in OkHttp's queue and a slow server both just look
 * like a request that took several extra seconds. Sized well past anything
 * this app actually drives concurrently, so the queue is never the reason a
 * request was slow.
 */
object Http {

    // ---- Temporary data-usage instrumentation --------------------------
    //
    // Added to answer, with real numbers instead of code-reading, which of
    // this app's network callers actually account for the reported data
    // usage (issue #48): every request funnels through this one client, so
    // a network interceptor here sees every byte the app receives,
    // regardless of which subsystem asked for it. Categorised by host —
    // googlevideo.com is YouTube's own audio bytes (and StreamResolver's
    // probes, distinguishable by their small actual read against a 2MB
    // Range ask), a canvas provider's CDN is motion artwork, youtube.com /
    // youtubei is API/extraction traffic. Grep logcat for "BCDataUsage"
    // during a play session; each line is one response with its actual
    // transferred bytes and the running total for its host.
    //
    // Left in place rather than deleted — the investigation this served is
    // not the last one this app will need — but off by default: flip to
    // true only while actively measuring. Wrapping every response body in a
    // counting source and writing a log line per request is not free, and
    // paying that on every install for a question already answered is the
    // wrong trade.
    private const val USAGE_LOGGING_ENABLED = false
    private const val USAGE_TAG = "BCDataUsage"
    private val usageTotals = ConcurrentHashMap<String, AtomicLong>()

    private class CountingSource(source: Source, private val onClose: (Long) -> Unit) :
        ForwardingSource(source) {
        private var bytes = 0L
        override fun read(sink: Buffer, byteCount: Long): Long {
            val read = super.read(sink, byteCount)
            if (read > 0) bytes += read
            return read
        }
        override fun close() {
            super.close()
            onClose(bytes)
        }
    }

    private class CountedBody(
        private val delegate: ResponseBody,
        private val counted: BufferedSource,
    ) : ResponseBody() {
        override fun contentType() = delegate.contentType()
        override fun contentLength() = delegate.contentLength()
        override fun source() = counted
    }

    private val usageInterceptor = okhttp3.Interceptor { chain ->
        val request = chain.request()
        val response = chain.proceed(request)
        val body = response.body
        if (body == null) {
            response
        } else {
            val host = request.url.host
            val range = request.header("Range")
            val counting = CountingSource(body.source()) { bytes ->
                val total = usageTotals.computeIfAbsent(host) { AtomicLong() }.addAndGet(bytes)
                DebugLog.d(
                    USAGE_TAG,
                    "$host ${request.method} ${request.url.encodedPath} " +
                        "range=$range status=${response.code} bytes=$bytes total[$host]=$total",
                )
            }.buffer()
            response.newBuilder().body(CountedBody(body, counting)).build()
        }
    }
    // ---- End temporary instrumentation ----------------------------------

    /**
     * Adds the WebDAV Basic credential to requests aimed at the configured
     * server, so both PROPFIND listings and ExoPlayer's media fetches (which
     * share this client via OkHttpDataSource) authenticate the same way.
     *
     * Read off [com.music.nightingale.data.webdav.WebDavAuth] rather than prefs
     * so the network layer never touches storage: AppSettings publishes here.
     */
    private val webDavInterceptor = okhttp3.Interceptor { chain ->
        val request = chain.request()
        if (request.header("Authorization") == null &&
            com.music.nightingale.data.webdav.WebDavAuth.shouldAuthorize(request.url.host)
        ) {
            val header = com.music.nightingale.data.webdav.WebDavAuth.authHeader
            if (!header.isNullOrBlank()) {
                return@Interceptor chain.proceed(
                    request.newBuilder().header("Authorization", header).build(),
                )
            }
        }
        chain.proceed(request)
    }

    private val baseClient: OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain ->
            // YouTube/Google support is removed. Refuse their hosts at the
            // transport boundary so stale playlists, cached artwork URLs or
            // any missed call site cannot create a blocked overseas request.
            val host = chain.request().url.host.lowercase()
            if (host == "google.com" || host.endsWith(".google.com") ||
                host.endsWith(".googleusercontent.com") ||
                host.endsWith(".gstatic.com") ||
                host.endsWith(".youtube.com") ||
                host.endsWith(".googlevideo.com") ||
                host.endsWith(".ytimg.com")
            ) {
                throw IOException("Google/YouTube hosts are disabled in this build")
            }
            chain.proceed(chain.request())
        }
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .dispatcher(Dispatcher().apply { maxRequestsPerHost = 16 })
        .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
        .apply { if (USAGE_LOGGING_ENABLED) addNetworkInterceptor(usageInterceptor) }
        .build()

    /**
     * Shared transport without ambient WebDAV credentials.
     *
     * Untrusted and third-party endpoints must use this client. A hostname that
     * happens to match the configured WebDAV server must not receive its Basic
     * credential just because another subsystem is making the request.
     */
    val transportClient: OkHttpClient = baseClient

    /**
     * Short-lived client for catalogue/JSON API calls (search, stream URL
     * resolution, health checks). Audio bytes keep using [client] with its
     * long read timeout, but a metadata request that has not answered in a few
     * seconds is a source that should lose the race, not hold it open for the
     * 20s connect / 30s read defaults.
     *
     * A call-level timeout is essential here: the domestic clients use
     * blocking `execute()` inside IO dispatchers, and coroutine timeouts
     * cannot interrupt a socket that is already waiting.
     */
    val apiClient: OkHttpClient = transportClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .writeTimeout(6, TimeUnit.SECONDS)
        .callTimeout(7, TimeUnit.SECONDS)
        .build()

    /**
     * The shared client plus the WebDAV credential for requests aimed at the
     * configured server. WebDAV listings, its media fetches and WebDAV cover
     * loads use this client; addon and module endpoints use [transportClient].
     */
    val client: OkHttpClient = baseClient.newBuilder()
        .addInterceptor(webDavInterceptor)
        .build()

    /**
     * Evicts all idle pooled TCP/TLS sockets shared across [baseClient],
     * [transportClient], [apiClient], and [client].
     *
     * Call after network transitions (Wi-Fi ↔ cellular/VPN) or long Doze idle
     * so retries and fresh stream requests do not hang on half-open sockets
     * bound to a dead interface.
     */
    fun evictIdleConnections() {
        runCatching { baseClient.connectionPool.evictAll() }
    }
}
