package com.music.nightingale.data.canvas

import com.music.nightingale.data.DebugLog as Log
import com.music.nightingale.data.Http
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.util.Base64
import java.util.Locale

/**
 * Apple Music's motion artwork — the animated sleeves the web player shows on
 * an album page, exposed on the catalog API as `editorialVideo`.
 *
 * The richest of the three sources and the fussiest to reach. Two problems to
 * solve: the endpoint needs a bearer token, and a free-text search will return
 * a plausible-looking wrong album for almost any query.
 *
 * The token is the same read-only one the web player mints for anonymous
 * visitors, so it is scraped rather than owned — see [token]. The search is
 * scored rather than trusted: results are ranked on how well the artist, track
 * and album line up, compilations and radio-style playlists are dropped
 * outright, and anything that doesn't clear the bar is skipped even if it is
 * the only hit. A wrong canvas is worse than none.
 *
 * The clips are HLS, which is why the app carries the Media3 HLS extension.
 */
object AppleMusicCanvas {

    private const val TAG = "AppleMusicCanvas"
    private const val AMP = "https://amp-api.music.apple.com/v1/catalog"
    private const val WEB_PLAYER_CN = "https://music.apple.com/cn/browse"
    private const val WEB_PLAYER = "https://music.apple.com/us/browse"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** Prefer CN storefront in China with graceful fallback to US for global catalog. */
    val storefront: String by lazy {
        val country = Locale.getDefault().country.takeIf { it.length == 2 }?.lowercase(Locale.ROOT)
        if (country == "cn" || Locale.getDefault().language.equals("zh", ignoreCase = true)) "cn"
        else country ?: "cn"
    }

    fun search(title: String, artist: String, album: String?): CanvasArtwork? {
        val bearer = token() ?: return null
        val storefronts = listOf(storefront, "cn", "us", "hk").distinct()
        for (sf in storefronts) {
            searchInStorefront(sf, bearer, title, artist, album, includeAlbumInTerm = true)?.let { return it }
            if (!album.isNullOrBlank()) {
                searchInStorefront(sf, bearer, title, artist, album, includeAlbumInTerm = false)?.let { return it }
            }
        }
        return null
    }

    private fun searchInStorefront(
        sf: String,
        bearer: String,
        title: String,
        artist: String,
        album: String?,
        includeAlbumInTerm: Boolean = true,
    ): CanvasArtwork? {
        val cleanTitle = title.stripEditionSuffix()
        val term = buildString {
            if (!cleanTitle.contains(artist, ignoreCase = true)) append(artist).append(' ')
            append(cleanTitle)
            if (includeAlbumInTerm && !album.isNullOrBlank() && !cleanTitle.contains(album, ignoreCase = true)) {
                append(' ').append(album.stripEditionSuffix())
            }
        }.trim()

        val url = "$AMP/$sf/search".toHttpUrl().newBuilder()
            .addQueryParameter("term", term)
            .addQueryParameter("types", "songs")
            .addQueryParameter("limit", "10")
            .addQueryParameter("extend", "editorialVideo")
            .addQueryParameter("include", "albums")
            .build()
            .toString()

        val body = get(url, bearer) ?: return null
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        val hits = root["results"]?.jsonObject
            ?.get("songs")?.jsonObject
            ?.get("data")?.jsonArray
            ?: return null

        val ranked = hits.mapNotNull { hit ->
            val song = hit as? JsonObject ?: return@mapNotNull null
            val score = score(song, title, artist, album) ?: return@mapNotNull null
            score to song
        }.sortedByDescending { it.first }

        for ((score, song) in ranked) {
            if (score < MIN_SCORE) {
                Log.d(TAG, "no hit scored above $MIN_SCORE for '$title' in $sf (best was $score)")
                break
            }
            val attributes = song["attributes"]?.jsonObject ?: continue
            val songName = attributes["name"]?.jsonPrimitive?.contentOrNull
            val songArtist = attributes["artistName"]?.jsonPrimitive?.contentOrNull
            val albumName = attributes["albumName"]?.jsonPrimitive?.contentOrNull

            attributes["editorialVideo"]?.jsonObject?.let { video ->
                motionUrls(video)?.let { (primary, alternate) ->
                    Log.d(TAG, "inline motion artwork for '$songName' ($sf)")
                    return CanvasArtwork(
                        primary, alternate, songName, songArtist, albumName,
                        source = CanvasSource.APPLE,
                        portraitUrl = tallUrl(video),
                    )
                }
            }

            val albumId = albumId(song) ?: continue
            fetchAlbum(sf, albumId, bearer, songName, songArtist)?.let { return it }
        }
        return null
    }

    /**
     * Motion artwork for a release rather than a track, for the album page.
     *
     * Simpler than the song path: albums carry `editorialVideo` inline on the
     * search result, so there is no second lookup to resolve an id first.
     */
    fun searchAlbum(album: String, artist: String): CanvasArtwork? {
        val bearer = token() ?: return null
        val term = if (album.contains(artist, ignoreCase = true)) album else "$artist $album"
        val storefronts = listOf(storefront, "cn", "us", "hk").distinct()

        for (sf in storefronts) {
            val url = "$AMP/$sf/search".toHttpUrl().newBuilder()
                .addQueryParameter("term", term)
                .addQueryParameter("types", "albums")
                .addQueryParameter("limit", "10")
                .addQueryParameter("extend", "editorialVideo")
                .build()
                .toString()

            val body = get(url, bearer) ?: continue
            val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: continue
            val hits = root["results"]?.jsonObject
                ?.get("albums")?.jsonObject
                ?.get("data")?.jsonArray
                ?: continue

            val ranked = hits.mapNotNull { hit ->
                val record = hit as? JsonObject ?: return@mapNotNull null
                val score = score(record, album, artist, album, albumIsSelf = true)
                    ?: return@mapNotNull null
                score to record
            }.sortedByDescending { it.first }

            for ((score, record) in ranked) {
                if (score < MIN_SCORE) break
                val attributes = record["attributes"]?.jsonObject ?: continue
                val name = attributes["name"]?.jsonPrimitive?.contentOrNull
                if (name != null && isCompilation(name)) continue
                val video = attributes["editorialVideo"]?.jsonObject ?: continue
                val (primary, alternate) = motionUrls(video) ?: continue

                Log.d(TAG, "motion artwork for album '$name' ($sf)")
                return CanvasArtwork(
                    url = primary,
                    fallbackUrl = alternate,
                    title = name,
                    artist = attributes["artistName"]?.jsonPrimitive?.contentOrNull,
                    album = name,
                    source = CanvasSource.APPLE,
                    portraitUrl = tallUrl(video),
                )
            }
        }
        return null
    }

    // ---- Search scoring ------------------------------------------------

    /**
     * The floor a hit has to clear. An exact artist and an exact title alone
     * reach 25, so this only ever admits a result that matched on both, or one
     * that matched the artist plus a fuzzy title and the right album.
     */
    private const val MIN_SCORE = 12

    /**
     * How well a search hit lines up with what's playing, or null to reject it
     * outright. Artist is a gate rather than a score: a clip credited to
     * someone else is never the right one, however well the title reads.
     */
    private fun score(
        song: JsonObject,
        title: String,
        artist: String,
        album: String?,
        // An album result has no `albumName` of its own — it *is* the album.
        albumIsSelf: Boolean = false,
    ): Int? {
        val attributes = song["attributes"]?.jsonObject ?: return null
        val hitName = attributes["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val hitArtist = attributes["artistName"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val hitAlbum = if (albumIsSelf) {
            hitName
        } else {
            attributes["albumName"]?.jsonPrimitive?.contentOrNull.orEmpty()
        }

        if (isCompilation(hitName) || isCompilation(hitAlbum)) return null

        val wanted = splitArtists(artist)
        val credited = splitArtists(hitArtist)
        if (wanted.isEmpty() || credited.isEmpty()) return null
        val matchedArtists = wanted.count { want ->
            credited.any { got ->
                got == want || (want.length >= 2 && got.length >= 2 && (got.contains(want) || want.contains(got)))
            }
        }
        if (matchedArtists == 0) return null

        var score = if (matchedArtists == wanted.size) 12 else 8

        val wantTitle = title.stripEditionSuffix().normalizeForMatch()
        val hitTitle = hitName.stripEditionSuffix().normalizeForMatch()
        score += when {
            hitTitle == wantTitle -> 15
            hitTitle.contains(wantTitle) || wantTitle.contains(hitTitle) -> 9
            // Same artist, different song. Apple returns these freely and
            // they are exactly the mismatch that has to be kept out.
            else -> -12
        }

        if (!album.isNullOrBlank() && hitAlbum.isNotBlank()) {
            val wantAlbum = album.stripEditionSuffix().normalizeForMatch()
            val gotAlbum = hitAlbum.stripEditionSuffix().normalizeForMatch()
            score += when {
                gotAlbum == wantAlbum -> 20
                gotAlbum.contains(wantAlbum) || wantAlbum.contains(gotAlbum) -> 12
                else -> 0
            }
        }

        // A "(Deluxe)" or "(Remastered)" on one side only is a different
        // master of the same track, and often a different clip.
        for (word in EDITION_WORDS) {
            val inWanted = title.contains(word, ignoreCase = true)
            val inHit = hitName.contains(word, ignoreCase = true)
            if (inWanted && inHit) score += 5 else if (inHit) score -= 3
        }

        return score
    }

    private val EDITION_WORDS =
        listOf("deluxe", "expanded", "remastered", "remix", "version", "edit", "mix", "bonus")

    /**
     * Editorial playlists and radio mixes have motion artwork of their own,
     * and Apple returns them alongside albums. Theirs belongs to the playlist,
     * not to the track, so putting one behind a sleeve is always wrong.
     */
    private fun isCompilation(name: String): Boolean {
        val lower = name.lowercase(Locale.ROOT)
        return COMPILATION_MARKERS.any { lower.contains(it) }
    }

    private val COMPILATION_MARKERS = listOf(
        "playlist", "set list", "essentials", "dj mix", "mixed",
        "apple music", "today's hits", "session",
    )

    // ---- Album lookup --------------------------------------------------

    private fun albumId(song: JsonObject): String? {
        val fromRelationship = song["relationships"]?.jsonObject
            ?.get("albums")?.jsonObject
            ?.get("data")?.jsonArray?.firstOrNull()
            ?.jsonObject?.get("id")?.jsonPrimitive?.contentOrNull
        if (fromRelationship != null) return fromRelationship.takeUnless { it.startsWith("pl.") }

        // Not every hit expands its relationships, but the web URL always ends
        // in the album id: .../album/<slug>/<id>?i=<song id>
        val url = song["attributes"]?.jsonObject?.get("url")?.jsonPrimitive?.contentOrNull
            ?: return null
        return url.substringAfter("/album/", "")
            .substringBefore("?")
            .substringAfterLast("/")
            .takeIf { it.isNotBlank() && it.all(Char::isDigit) }
    }

    private fun fetchAlbum(
        sf: String,
        albumId: String,
        bearer: String,
        songTitle: String?,
        songArtist: String?,
    ): CanvasArtwork? {
        val url = "$AMP/$sf/albums/$albumId".toHttpUrl().newBuilder()
            .addQueryParameter("extend", "editorialVideo")
            .build()
            .toString()

        val body = get(url, bearer) ?: return null
        val album = runCatching {
            json.parseToJsonElement(body).jsonObject["data"]?.jsonArray?.firstOrNull()?.jsonObject
        }.getOrNull() ?: return null

        val attributes = album["attributes"]?.jsonObject ?: return null
        val albumName = attributes["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (isCompilation(albumName)) return null

        val video = attributes["editorialVideo"]?.jsonObject ?: return null
        val (primary, alternate) = motionUrls(video) ?: return null

        Log.d(TAG, "motion artwork on album '$albumName' ($albumId, $sf)")
        return CanvasArtwork(
            url = primary,
            fallbackUrl = alternate,
            title = songTitle,
            artist = songArtist ?: attributes["artistName"]?.jsonPrimitive?.contentOrNull,
            album = albumName,
            source = CanvasSource.APPLE,
            portraitUrl = tallUrl(video),
        )
    }

    private fun link(video: JsonObject, key: String): String? = video[key]?.jsonObject?.let { asset ->
        asset["video"]?.jsonPrimitive?.contentOrNull
            ?: asset["videoUrl"]?.jsonPrimitive?.contentOrNull
            ?: asset["hlsUrl"]?.jsonPrimitive?.contentOrNull
            ?: asset["url"]?.jsonPrimitive?.contentOrNull
    }?.takeIf { it.isNotBlank() }

    /** The 3:4 rendition Apple's own player runs under its whole phone screen. */
    private fun tallUrl(video: JsonObject): String? =
        link(video, "motionDetailTall") ?: link(video, "motionTallVideo3x4")

    /**
     * The square rendition first — it fills a square sleeve without cropping.
     * The tall one is the same clip framed for a phone-shaped surface; the
     * phone player takes it from [CanvasArtwork.portraitUrl], and it is the
     * retry everywhere else when the square won't play.
     */
    private fun motionUrls(video: JsonObject): Pair<String, String?>? {
        val square = link(video, "motionDetailSquare") ?: link(video, "motionSquareVideo1x1")
        val raw = link(video, "motionDetailRaw")
        val tall = tallUrl(video)
        val primary = square ?: raw ?: tall ?: return null
        val alternate = listOfNotNull(square, raw, tall).firstOrNull { it != primary }
        return primary to alternate
    }

    // ---- Token ---------------------------------------------------------

    private var cachedToken: String? = null
    private var tokenExpiresAtMs = 0L
    private var retryTokenAfterMs = 0L

    /** Tokens the catalog API has already turned down. See [get]. */
    private val rejected = mutableSetOf<String>()

    @Synchronized
    private fun token(): String? {
        val now = System.currentTimeMillis()
        cachedToken?.let { if (now < tokenExpiresAtMs - 60_000) return it }
        if (now < retryTokenAfterMs) return null

        val html = canvasGet(WEB_PLAYER_CN, mapOf("User-Agent" to CANVAS_UA))
            ?: canvasGet(WEB_PLAYER, mapOf("User-Agent" to CANVAS_UA))
        val scripts = html?.let { page ->
            val all = Regex("""/assets/[A-Za-z0-9._~-]+\.js""")
                .findAll(page).map(MatchResult::value).distinct().toList()
            all.sortedByDescending { it.contains("index", ignoreCase = true) }
        }.orEmpty()

        for (path in scripts.take(8)) {
            val script = canvasGet("https://music.apple.com$path", mapOf("User-Agent" to CANVAS_UA))
                ?: continue
            val candidates = Regex("""ey[A-Za-z0-9_-]+\.ey[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+""")
                .findAll(script)
                .map(MatchResult::value)
                .distinct()
                .filter { it !in rejected }
                .mapNotNull { jwt -> expiry(jwt)?.let { jwt to it } }
                .filter { it.second > now }
                .toList()
            if (candidates.isEmpty()) continue

            val (jwt, expiresAt) = candidates.firstOrNull { isWebPlayerToken(it.first) }
                ?: candidates.first()
            cachedToken = jwt
            tokenExpiresAtMs = expiresAt
            Log.d(TAG, "web player token good until ${java.util.Date(expiresAt)}")
            return jwt
        }

        Log.w(TAG, "no usable web player token in ${scripts.size} bundle(s); backing off")
        retryTokenAfterMs = now + TOKEN_RETRY_MS
        return null
    }

    private const val TOKEN_RETRY_MS = 2L * 60 * 1000

    /**
     * An authenticated catalog read. A 401 means the token we picked out of
     * the bundle isn't the one this endpoint honours, so it is struck off and
     * the next lookup re-scrapes and picks a different one — the alternative
     * is being locked out until the app restarts.
     */
    private fun get(url: String, bearer: String): String? {
        val request = Request.Builder().url(url).apply {
            authHeaders(bearer).forEach { (name, value) -> header(name, value) }
        }.build()
        return runCatching {
            Http.client.newCall(request).execute().use { response ->
                when {
                    response.isSuccessful -> response.body?.string()
                    response.code == 401 -> {
                        Log.w(TAG, "token rejected by the catalog API; will re-scrape")
                        synchronized(this) {
                            rejected += bearer
                            if (cachedToken == bearer) {
                                cachedToken = null
                                tokenExpiresAtMs = 0L
                            }
                        }
                        null
                    }
                    else -> null
                }
            }
        }.getOrNull()
    }

    /** The web player's token names itself in the header `kid` and payload `iss`. */
    private fun isWebPlayerToken(jwt: String): Boolean = runCatching {
        val parts = jwt.split(".")
        val header = String(Base64.getUrlDecoder().decode(parts[0]), Charsets.UTF_8)
        val payload = String(Base64.getUrlDecoder().decode(parts[1]), Charsets.UTF_8)
        header.contains("WebPlayKid") || payload.contains("AMPWebPlay")
    }.getOrDefault(false)

    /** A JWT's `exp` in millis, or null if this isn't one we can read. */
    private fun expiry(jwt: String): Long? = runCatching {
        val payload = String(
            Base64.getUrlDecoder().decode(jwt.split(".")[1]),
            Charsets.UTF_8,
        )
        val seconds = Regex("\"exp\"\\s*:\\s*(\\d+)").find(payload)?.groupValues?.get(1)
        seconds?.toLong()?.times(1000)
    }.getOrDefault(null)

    private fun authHeaders(bearer: String) = mapOf(
        "Authorization" to "Bearer $bearer",
        "Origin" to "https://music.apple.com",
        "Referer" to "https://music.apple.com/",
        "User-Agent" to CANVAS_UA,
    )
}
