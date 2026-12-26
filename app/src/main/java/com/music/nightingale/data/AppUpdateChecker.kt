package com.music.nightingale.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.music.nightingale.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * 夜莺音乐 ships as a sideloaded APK off GitHub Releases rather than through
 * a store, so there's nothing to push an update notice on its own — this
 * polls the repo's "latest release" once per launch and compares its tag
 * against the running build.
 *
 * The update itself is also handled here: the release's `.apk` asset is
 * downloaded into the app's cache and handed to the system package installer,
 * so the whole round trip stays inside the app instead of bouncing out to a
 * browser.
 */
object AppUpdateChecker {

    data class UpdateInfo(
        val version: String,
        val releaseUrl: String,
        val apkUrl: String?,
        /** SHA-256 GitHub published for the asset, without the `sha256:` prefix. */
        val apkSha256: String? = null,
        val apkSize: Long? = null,
        /** The release's own Markdown body, shown as this update's "what's new". */
        val notes: String?,
    )

    internal data class UpdateAsset(
        val name: String,
        val url: String,
        val sha256: String?,
        val size: Long?,
    )

    private const val CACHE_SUBDIR = "updates"

    private const val LATEST_RELEASE_URL =
        "https://api.github.com/repos/nekomi66/Nightingale-Music/releases/latest"

    private val json = Json { ignoreUnknownKeys = true }

    private val _available = MutableStateFlow<UpdateInfo?>(null)
    val available = _available.asStateFlow()

    private val _checking = MutableStateFlow(false)
    val checking = _checking.asStateFlow()

    private val _lastCheckError = MutableStateFlow<String?>(null)
    val lastCheckError = _lastCheckError.asStateFlow()

    private val checkMutex = Mutex()

    private val updateDns: UpdateDns by lazy { defaultUpdateDns() }

    private val updateApiClient: OkHttpClient by lazy {
        Http.transportClient.newBuilder()
            .dns(updateDns)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    private val updateDownloadClient: OkHttpClient by lazy {
        val dispatcher = okhttp3.Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = DOWNLOAD_THREADS
        }
        Http.transportClient.newBuilder()
            .dns(updateDns)
            .dispatcher(dispatcher)
            .connectionPool(okhttp3.ConnectionPool(DOWNLOAD_THREADS, 2, TimeUnit.MINUTES))
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .build()
    }

    private val updateProbeClient: OkHttpClient by lazy {
        Http.transportClient.newBuilder()
            .dns(updateDns)
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(6, TimeUnit.SECONDS)
            .build()
    }

    private const val CLOUDFLARE_DOWNLOAD_BASE = "https://music.7319520.xyz/dl"
    internal const val CLOUDFLARE_DOWNLOAD_THREADS = 2
    internal const val GITHUB_DOWNLOAD_THREADS = 32
    private const val DOWNLOAD_THREADS = GITHUB_DOWNLOAD_THREADS
    private const val MIN_SEGMENTED_BYTES = 2L * 1024 * 1024

    /** Where this update's APK download currently stands, for the dialog's progress row. */
    sealed interface DownloadState {
        data object Idle : DownloadState
        data class Downloading(
            val fraction: Float,
            val detail: String = "",
        ) : DownloadState
        data class Ready(val file: File) : DownloadState
        data class Failed(val message: String) : DownloadState
    }

    private val _download = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val download = _download.asStateFlow()

    /** Set from the UI thread when the user cancels; polled between network reads. */
    @Volatile
    private var downloadCancelled = false

    /**
     * Checks the latest stable GitHub release. Safe to call on every app start:
     * callers are serialized, failures are recorded instead of thrown, and a
     * successful "up to date" answer clears any stale availability state.
     */
    suspend fun check() = withContext(Dispatchers.IO) {
        checkMutex.withLock {
            _checking.value = true
            try {
                val release = fetchLatestRelease()
                if (release == null) {
                    _available.value = null
                    _lastCheckError.value = null
                    return@withLock
                }
                val tag = release["tag_name"]?.jsonPrimitive?.contentOrNull
                    ?: error("release has no tag_name")
                val url = release["html_url"]?.jsonPrimitive?.contentOrNull
                    ?: error("release has no html_url")
                val version = normalizeReleaseVersion(tag)
                val asset = selectUpdateApk(release, Build.SUPPORTED_ABIS.toList(), BuildConfig.UPDATE_APK_PREFIX)
                val notes = release["body"]?.jsonPrimitive?.contentOrNull
                if (version.isNotBlank() && isNewer(version, BuildConfig.VERSION_NAME)) {
                    _available.value = UpdateInfo(
                        version = version,
                        releaseUrl = url,
                        apkUrl = asset?.url,
                        apkSha256 = asset?.sha256,
                        apkSize = asset?.size,
                        notes = notes,
                    )
                } else {
                    _available.value = null
                }
                _lastCheckError.value = null
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _lastCheckError.value = error.message?.takeIf { it.isNotBlank() } ?: "检查更新失败"
            } finally {
                _checking.value = false
            }
        }
    }

    private fun fetchLatestRelease(): JsonObject? {
        val request = Request.Builder().url(LATEST_RELEASE_URL).build()
        updateApiClient.newCall(request).execute().use { response ->
            if (response.code == 404) return null
            if (!response.isSuccessful) {
                throw IOException("GitHub API HTTP ${response.code}")
            }
            val body = response.body?.string().orEmpty()
            if (body.isBlank()) throw IOException("GitHub API returned empty body")
            return json.parseToJsonElement(body) as? JsonObject
                ?: throw IOException("GitHub API returned invalid JSON")
        }
    }

    /**
     * Wipes any APK left over from a previous run. Called once at cold start
     * so a downloaded update is only ever "Install Now" for the session that
     * downloaded it — the next launch starts clean rather than trying to work
     * out whether a leftover file is still good.
     */
    suspend fun clearCache(context: Context) = withContext(Dispatchers.IO) {
        File(context.cacheDir, CACHE_SUBDIR).listFiles()?.forEach { it.delete() }
    }

    /**
     * One release carries the phone app and the TV app, each as a universal
     * APK plus per-ABI splits. The same release is also served to users on
     * older naming conventions:
     *
     *     Nightingale-Music-arm64-v8a.apk   (current)
     *     Nightingale-Music-universal.apk   (current)
     *     Nightingale-Music-TV-android4.4+.apk (TV, never for the phone)
     *     Nightingale-v1.9.1_arm64-v8a.apk  (legacy)
     *     Nightingale-v1.9.1.apk            (legacy universal)
     *
     * Pick this device's own ABI split first, then the universal file. A TV
     * APK is never a fallback, and a release with no phone APK returns null so
     * the dialog opens the releases page instead of installing the wrong file.
     */
    internal fun selectUpdateApk(
        release: JsonObject,
        supportedAbis: List<String>,
        prefix: String,
    ): UpdateAsset? {
        val apks = release["assets"]?.jsonArray
            ?.mapNotNull { it as? JsonObject }
            ?.mapNotNull { asset ->
                val name = asset["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val url = asset["browser_download_url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val ours = name.startsWith(prefix, ignoreCase = true) &&
                    name.endsWith(".apk", ignoreCase = true) &&
                    asset["state"]?.jsonPrimitive?.contentOrNull == "uploaded"
                if (!ours) return@mapNotNull null
                val digest = asset["digest"]?.jsonPrimitive?.contentOrNull
                    ?.removePrefix("sha256:")
                    ?.takeIf { it.length == 64 }
                val size = asset["size"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
                UpdateAsset(name, url, digest, size)
            }
            .orEmpty()

        val phoneApks = apks.filterNot { isTvAsset(it.name) }
        supportedAbis.forEach { abi ->
            phoneApks.firstOrNull { matchesUpdateAbi(it.name, abi) }?.let { return it }
        }
        return phoneApks.firstOrNull { isUniversalUpdateApk(it.name, prefix) }
    }

    private fun isTvAsset(name: String): Boolean =
        name.contains("-TV-", ignoreCase = true) ||
            name.startsWith("NightingaleTV", ignoreCase = true)

    internal fun matchesUpdateAbi(name: String, abi: String): Boolean {
        if (abi.isBlank()) return false
        val stem = name.substringBeforeLast('.')
        return stem.endsWith("_$abi", ignoreCase = true) ||
            stem.endsWith("-$abi", ignoreCase = true)
    }

    internal fun isUniversalUpdateApk(name: String, prefix: String): Boolean {
        val stem = name.substringBeforeLast('.')
        if (stem.endsWith("-universal", ignoreCase = true) ||
            stem.endsWith("_universal", ignoreCase = true)
        ) {
            return true
        }
        // Legacy universal name: Nightingale-v1.9.1.apk. Requiring the "v"
        // plus no underscore keeps a legacy ABI split from being mistaken for
        // universal when the device's ABI is not present.
        val tail = stem.substringAfter(prefix, "")
        return tail.startsWith("v") &&
            tail.drop(1).firstOrNull()?.isDigit() == true &&
            !tail.contains('_')
    }

    internal data class CandidateRoute(
        val label: String,
        val url: String,
        val maxThreads: Int,
        val priority: Int,
    )

    private data class DownloadRoute(
        val label: String,
        val url: String,
        val supportsRange: Boolean,
        val totalBytes: Long?,
        val latencyMs: Long,
        val maxThreads: Int,
        val priority: Int,
    )

    /**
     * Maps a GitHub release asset URL for `nekomi66/Nightingale-Music` to the
     * custom Cloudflare Worker edge proxy (`https://music.7319520.xyz/dl/<tag>/<file>`).
     * Falls back to the latest shortcut path if the URL carries only a recognized APK filename.
     */
    internal fun cloudflareMirrorUrl(originalUrl: String): String? {
        val marker = "/nekomi66/Nightingale-Music/releases/download/"
        val idx = originalUrl.indexOf(marker, ignoreCase = true)
        if (idx >= 0) {
            val tail = originalUrl.substring(idx + marker.length).trimStart('/')
            val slash = tail.indexOf('/')
            if (slash > 0 && slash < tail.lastIndex) {
                val tag = tail.substring(0, slash)
                val filename = tail.substring(slash + 1).substringBefore('?')
                if (tag.isNotBlank() && filename.isNotBlank()) {
                    return "$CLOUDFLARE_DOWNLOAD_BASE/$tag/$filename"
                }
            }
        }
        val filename = originalUrl.substringAfterLast('/').substringBefore('?')
        val shortcut = when {
            filename.contains("TV", ignoreCase = true) -> "tv"
            filename.contains("arm64-v8a", ignoreCase = true) -> "android"
            filename.contains("armeabi-v7a", ignoreCase = true) -> "android-armv7"
            filename.contains("universal", ignoreCase = true) -> "android-universal"
            filename.contains("x86_64", ignoreCase = true) -> "android-x86_64"
            else -> null
        } ?: return null
        return "$CLOUDFLARE_DOWNLOAD_BASE/$shortcut"
    }

    internal fun candidateDownloadRoutes(originalUrl: String): List<CandidateRoute> {
        val routes = mutableListOf<CandidateRoute>()
        cloudflareMirrorUrl(originalUrl)?.let { cfUrl ->
            routes += CandidateRoute(
                label = "Cloudflare 边缘加速",
                url = cfUrl,
                maxThreads = CLOUDFLARE_DOWNLOAD_THREADS,
                priority = 0,
            )
        }
        routes += CandidateRoute(
            label = "GitHub 直连",
            url = originalUrl,
            maxThreads = GITHUB_DOWNLOAD_THREADS,
            priority = 1,
        )
        if (originalUrl.startsWith("https://github.com/", ignoreCase = true)) {
            routes += CandidateRoute(
                label = "GitHub 备选节点 A",
                url = "https://ghfast.top/$originalUrl",
                maxThreads = GITHUB_DOWNLOAD_THREADS,
                priority = 1,
            )
            routes += CandidateRoute(
                label = "GitHub 备选节点 B",
                url = "https://gh-proxy.com/$originalUrl",
                maxThreads = GITHUB_DOWNLOAD_THREADS,
                priority = 1,
            )
            routes += CandidateRoute(
                label = "GitHub 备选节点 C",
                url = "https://ghproxy.net/$originalUrl",
                maxThreads = GITHUB_DOWNLOAD_THREADS,
                priority = 1,
            )
        }
        return routes
    }

    private suspend fun probeFastestRoutes(originalUrl: String, knownSize: Long?): List<DownloadRoute> =
        kotlinx.coroutines.coroutineScope {
            val candidates = candidateDownloadRoutes(originalUrl)
            val jobs = candidates.map { candidate ->
                async(Dispatchers.IO) {
                    val started = System.nanoTime()
                    runCatching {
                        val req = Request.Builder()
                            .url(candidate.url)
                            .header("Range", "bytes=0-0")
                            .build()
                        updateProbeClient.newCall(req).execute().use { resp ->
                            if (!resp.isSuccessful && resp.code != 206) return@use null
                            val elapsedMs = ((System.nanoTime() - started) / 1_000_000L).coerceAtLeast(1L)
                            val rangeHeader = resp.header("Content-Range")
                            val rangeTotal = rangeHeader
                                ?.substringAfter('/', "")
                                ?.trim()
                                ?.toLongOrNull()
                                ?.takeIf { it > 0L }
                            val total = rangeTotal
                                ?: resp.body.contentLength().takeIf { it > 1L }
                                ?: knownSize
                            val supportsRange = resp.code == 206 ||
                                resp.header("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true
                            DownloadRoute(
                                label = candidate.label,
                                url = resp.request.url.toString(),
                                supportsRange = supportsRange && total != null && total >= MIN_SEGMENTED_BYTES,
                                totalBytes = total,
                                latencyMs = elapsedMs,
                                maxThreads = candidate.maxThreads,
                                priority = candidate.priority,
                            )
                        }
                    }.getOrNull()
                }
            }
            // Prefer Cloudflare edge proxy (priority 0, 2 threads) by default; fall back to
            // fastest GitHub route (priority 1, 32 threads) if Cloudflare is unreachable or fails.
            val probed = jobs.mapNotNull { it.await() }
                .sortedWith(compareBy<DownloadRoute> { it.priority }.thenBy { it.latencyMs })
            if (probed.isNotEmpty()) {
                probed
            } else {
                buildList {
                    cloudflareMirrorUrl(originalUrl)?.let { cfUrl ->
                        add(
                            DownloadRoute(
                                label = "Cloudflare 边缘加速",
                                url = cfUrl,
                                supportsRange = false,
                                totalBytes = knownSize,
                                latencyMs = 0L,
                                maxThreads = CLOUDFLARE_DOWNLOAD_THREADS,
                                priority = 0,
                            ),
                        )
                    }
                    add(
                        DownloadRoute(
                            label = "GitHub 直连",
                            url = originalUrl,
                            supportsRange = false,
                            totalBytes = knownSize,
                            latencyMs = 0L,
                            maxThreads = GITHUB_DOWNLOAD_THREADS,
                            priority = 1,
                        ),
                    )
                }
            }
        }

    private fun formatSpeed(bytesPerSec: Double): String = when {
        bytesPerSec >= 1024.0 * 1024.0 -> String.format(java.util.Locale.ROOT, "%.1f MB/s", bytesPerSec / (1024.0 * 1024.0))
        bytesPerSec >= 1024.0 -> String.format(java.util.Locale.ROOT, "%.0f KB/s", bytesPerSec / 1024.0)
        else -> "${bytesPerSec.toLong()} B/s"
    }

    private fun sha256OfFile(file: File): Pair<String, Long> {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(128 * 1024)
        var total = 0L
        file.inputStream().use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
                total += n
            }
        }
        val hex = digest.digest().joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }
        return hex to total
    }

    private suspend fun downloadSegmented(
        route: DownloadRoute,
        target: File,
        totalBytes: Long,
        threads: Int = DOWNLOAD_THREADS,
    ): Boolean = kotlinx.coroutines.coroutineScope {
        val actualThreads = threads.coerceIn(2, DOWNLOAD_THREADS)
        val chunkSize = (totalBytes + actualThreads - 1L) / actualThreads
        java.io.RandomAccessFile(target, "rw").use { raf ->
            raf.setLength(totalBytes)
        }
        val downloaded = java.util.concurrent.atomic.AtomicLong(0L)
        val lastPublishAt = java.util.concurrent.atomic.AtomicLong(0L)
        val startedNs = System.nanoTime()

        fun publishProgress(force: Boolean = false) {
            val now = System.currentTimeMillis()
            val prev = lastPublishAt.get()
            if (!force && now - prev < 120L) return
            if (!force && !lastPublishAt.compareAndSet(prev, now)) return
            val bytes = downloaded.get().coerceAtMost(totalBytes)
            val frac = (bytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            val elapsedSec = ((System.nanoTime() - startedNs) / 1_000_000_000.0).coerceAtLeast(0.1)
            val speed = formatSpeed(bytes / elapsedSec)
            val pct = (frac * 100f).toInt().coerceIn(0, 100)
            _download.value = DownloadState.Downloading(
                fraction = frac,
                detail = "${route.label} · ${actualThreads} 线程 · $speed · $pct%",
            )
        }

        val workers = (0 until actualThreads).map { part ->
            val start = part * chunkSize
            val end = minOf(totalBytes - 1L, start + chunkSize - 1L)
            async(Dispatchers.IO) {
                if (start > end) return@async
                var partWritten = 0L
                var attempt = 0
                var lastError: Exception? = null
                while (attempt < 3) {
                    if (downloadCancelled) throw CancellationException("Download cancelled")
                    val rangeStart = start + partWritten
                    if (rangeStart > end) return@async
                    try {
                        val req = Request.Builder()
                            .url(route.url)
                            .header("Range", "bytes=$rangeStart-$end")
                            .build()
                        updateDownloadClient.newCall(req).execute().use { resp ->
                            if (resp.code != 206 && !(rangeStart == 0L && resp.isSuccessful)) {
                                throw IOException("Segment HTTP ${resp.code}")
                            }
                            val body = resp.body
                            java.io.RandomAccessFile(target, "rw").use { raf ->
                                raf.seek(rangeStart)
                                val buffer = ByteArray(64 * 1024)
                                body.byteStream().use { input ->
                                    while (true) {
                                        if (downloadCancelled) throw CancellationException("Download cancelled")
                                        val maxRemaining = (end - (start + partWritten) + 1L).coerceAtMost(buffer.size.toLong()).toInt()
                                        if (maxRemaining <= 0) break
                                        val read = input.read(buffer, 0, maxRemaining)
                                        if (read == -1) break
                                        raf.write(buffer, 0, read)
                                        partWritten += read
                                        downloaded.addAndGet(read.toLong())
                                        publishProgress()
                                    }
                                }
                            }
                        }
                        if (start + partWritten > end) return@async
                        throw IOException("Truncated segment $part ($partWritten/${end - start + 1})")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        lastError = e
                        attempt++
                        if (attempt < 3) kotlinx.coroutines.delay(350L * attempt)
                    }
                }
                throw lastError ?: IOException("Segment $part failed")
            }
        }
        workers.forEach { it.await() }
        publishProgress(force = true)
        true
    }

    private fun downloadSingleStream(route: DownloadRoute, target: File) {
        val startedNs = System.nanoTime()
        var lastPublishAt = 0L
        var readTotal = 0L
        val request = Request.Builder().url(route.url).build()
        updateDownloadClient.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "Download failed: HTTP ${response.code}" }
            val body = response.body
            val total = body.contentLength().takeIf { it > 0 } ?: route.totalBytes
            body.byteStream().use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (downloadCancelled) throw CancellationException("Download cancelled")
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        readTotal += read
                        val now = System.currentTimeMillis()
                        if (now - lastPublishAt >= 120L) {
                            lastPublishAt = now
                            val elapsedSec = ((System.nanoTime() - startedNs) / 1_000_000_000.0).coerceAtLeast(0.1)
                            val speed = formatSpeed(readTotal / elapsedSec)
                            val frac = total?.let { (readTotal.toFloat() / it).coerceIn(0f, 1f) } ?: 0f
                            val pct = (frac * 100f).toInt().coerceIn(0, 100)
                            _download.value = DownloadState.Downloading(
                                fraction = frac,
                                detail = "${route.label} · $speed · $pct%",
                            )
                        }
                    }
                }
            }
        }
    }

    /**
     * Streams the current update's APK into the app cache, racing DNS/mirrors
     * and downloading with up to 32 parallel HTTP Range threads when supported,
     * with full SHA-256 verification before install.
     */
    suspend fun downloadApk(context: Context): Unit = withContext(Dispatchers.IO) {
        val info = _available.value ?: return@withContext
        val url = info.apkUrl ?: return@withContext
        downloadCancelled = false
        _download.value = DownloadState.Downloading(0f, "正在 DNS 与多线路测速择优…")

        runCatching {
            val dir = File(context.cacheDir, CACHE_SUBDIR).apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val target = File(dir, "nightingale-${info.version}.apk")

            val routes = probeFastestRoutes(url, info.apkSize)
            if (downloadCancelled) {
                target.delete()
                _download.value = DownloadState.Idle
                return@withContext
            }

            var downloadedOk = false
            var lastFailure: Throwable? = null
            for (route in routes) {
                if (downloadCancelled) {
                    target.delete()
                    _download.value = DownloadState.Idle
                    return@withContext
                }
                if (target.exists()) target.delete()
                val attempt = runCatching {
                    val total = route.totalBytes ?: info.apkSize
                    val routeThreads = route.maxThreads.coerceIn(2, DOWNLOAD_THREADS)
                    if (route.supportsRange && total != null && total >= MIN_SEGMENTED_BYTES) {
                        _download.value = DownloadState.Downloading(
                            0f,
                            "${route.label} (${route.latencyMs}ms) · ${routeThreads} 线程加速中…",
                        )
                        downloadSegmented(route, target, total, routeThreads)
                    } else {
                        _download.value = DownloadState.Downloading(
                            0f,
                            "${route.label} (${route.latencyMs}ms) · 连接中…",
                        )
                        downloadSingleStream(route, target)
                    }
                }
                if (attempt.isSuccess) {
                    val (actualSha, actualSize) = sha256OfFile(target)
                    val expectedSize = info.apkSize
                    val verifyError = when {
                        expectedSize != null && actualSize != expectedSize ->
                            "Downloaded APK size does not match the release"
                        info.apkSha256 != null && !info.apkSha256.equals(actualSha, ignoreCase = true) ->
                            "Downloaded APK failed its SHA-256 check"
                        else -> null
                    }
                    if (verifyError == null) {
                        downloadedOk = true
                        break
                    } else {
                        target.delete()
                        lastFailure = IllegalStateException(verifyError)
                    }
                } else {
                    val err = attempt.exceptionOrNull()
                    if (err is CancellationException || downloadCancelled) {
                        target.delete()
                        _download.value = DownloadState.Idle
                        return@withContext
                    }
                    target.delete()
                    lastFailure = err
                }
            }
            if (!downloadedOk) {
                throw lastFailure ?: IOException("Download failed")
            }
            _download.value = DownloadState.Ready(target)
        }.onFailure { error ->
            _download.value = if (downloadCancelled || error is CancellationException) {
                DownloadState.Idle
            } else {
                DownloadState.Failed(error.message ?: "Download failed")
            }
        }
    }

    /** Stops an in-flight download; the next read loop sees this and bails. */
    fun cancelDownload() {
        downloadCancelled = true
    }

    /** Back to square one after a failure, so the dialog offers Download again. */
    fun resetDownload() {
        _download.value = DownloadState.Idle
    }

    /**
     * Hands a downloaded APK to the system installer.
     *
     * Sideloaded apps need the user's blessing per app ("install unknown apps");
     * without it the installer intent silently does nothing on most ROMs, so
     * the user is sent to that one switch first and taps Install again after.
     * Some TV builds have no such settings screen; there the installer is
     * launched anyway and shows its own "not allowed" prompt with a way in.
     */
    fun installApk(context: Context, file: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            val opened = runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                        .setData(Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }.isSuccess
            if (opened) return
        }
        // Digest and size are checked before this point; also refuse an APK
        // that is a different package, which would otherwise hand the user a
        // silent failed install after a 100 MB download.
        //
        // Reported through the download state, never thrown: both the phone
        // and TV dialogs call this straight from a click handler, so an
        // exception here would crash the app (e.g. a dev build offered the
        // release package).
        val archive = runCatching { context.packageManager.getPackageArchiveInfo(file.absolutePath, 0) }.getOrNull()
        if (!isExpectedPackage(archive?.packageName, context.packageName)) {
            file.delete()
            _download.value = DownloadState.Failed("Downloaded APK is not ${context.packageName}")
            return
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        context.startActivity(
            Intent(Intent.ACTION_INSTALL_PACKAGE)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
                .putExtra(Intent.EXTRA_RETURN_RESULT, true)
                .addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_ACTIVITY_NEW_TASK,
                ),
        )
    }

    /** Whether a downloaded APK's package is the one installed; an unreadable archive is not. */
    internal fun isExpectedPackage(archivePackage: String?, ownPackage: String): Boolean =
        archivePackage != null && archivePackage == ownPackage

    /** A version split into its numeric dotted parts and whether it carries a "-suffix" (e.g. "-beta2"). */
    private data class ParsedVersion(val parts: List<Int>, val isPreRelease: Boolean)

    internal fun normalizeReleaseVersion(raw: String): String {
        var value = raw.trim()
        if (value.startsWith("v", ignoreCase = true)) value = value.substring(1)
        if (value.endsWith("-nightingale", ignoreCase = true)) {
            value = value.dropLast("-nightingale".length)
        }
        return value
    }

    private fun parseVersion(raw: String): ParsedVersion {
        val normalized = normalizeReleaseVersion(raw)
        val dash = normalized.indexOf('-')
        val base = if (dash >= 0) normalized.substring(0, dash) else normalized
        return ParsedVersion(base.split(".").map { it.toIntOrNull() ?: 0 }, dash >= 0)
    }

    /**
     * Numeric, dot-separated comparison — "1.10" outranks "1.9" — with one
     * extra rule: a "-betaN" build (see the debug build type's
     * `versionNameSuffix` in app/build.gradle.kts) is treated as older than a
     * plain release of the same numbers, since the beta by definition predates
     * the tag it was testing toward. Without this, a beta and the release it
     * matches compare equal and testers never get nudged onto the real build.
     */
    internal fun isNewer(latest: String, current: String): Boolean {
        val l = parseVersion(latest)
        val c = parseVersion(current)
        for (i in 0 until maxOf(l.parts.size, c.parts.size)) {
            val a = l.parts.getOrElse(i) { 0 }
            val b = c.parts.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return c.isPreRelease && !l.isPreRelease
    }
}
