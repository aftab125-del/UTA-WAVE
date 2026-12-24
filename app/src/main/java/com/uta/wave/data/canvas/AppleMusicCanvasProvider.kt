package com.uta.wave.data.canvas

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

object AppleMusicCanvasProvider {

    private const val AMP_BASE_URL = "https://amp-api.music.apple.com"
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private const val CACHE_TTL_MS = 1000L * 60 * 60 * 24 // 24 hours

    internal data class EditorialVideoPair(
        val squareUrl: String?,
        val tallUrl: String?
    ) {
        val primaryUrl: String? get() = squareUrl ?: tallUrl
    }

    internal data class SearchCandidate(
        val score: Int,
        val albumId: String,
        val resultType: String,
        val title: String,
        val artistName: String,
        val collectionName: String?,
        val directEditorialVideoUrl: String?,
        val directEditorialVideoTallUrl: String? = null
    )

    fun defaultStorefront(): String {
        val country = Locale.getDefault().country
        return if (country.length == 2) country.lowercase(Locale.ROOT) else "us"
    }

    internal data class FetchResult(
        val artwork: CanvasArtwork? = null,
        val networkFailed: Boolean = false
    )

    private data class CacheEntry(
        val value: CanvasArtwork?,
        val expiresAtMs: Long
    )

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    private val memCache = ConcurrentHashMap<String, CacheEntry>()

    suspend fun getBySongArtistResult(
        song: String,
        artist: String,
        album: String? = null,
        storefront: String = defaultStorefront()
    ): CanvasProviderOutcome = withContext(Dispatchers.IO) {
        if (song.isBlank() || artist.isBlank()) return@withContext CanvasProviderOutcome()

        val normStorefront = storefront.trim().lowercase(Locale.ROOT).ifBlank { "us" }
        val key = cacheKey("song", song, artist, album.orEmpty(), normStorefront)
        val now = System.currentTimeMillis()
        memCache[key]?.takeIf { it.expiresAtMs > now }?.let { cached ->
            return@withContext CanvasProviderOutcome(artwork = cached.value)
        }

        var fetched = searchAndFetchMotion(
            term = song,
            artist = artist,
            album = album,
            storefront = normStorefront,
            type = "songs"
        )
        if (fetched.artwork == null && !fetched.networkFailed && normStorefront != "us") {
            fetched = searchAndFetchMotion(
                term = song,
                artist = artist,
                album = album,
                storefront = "us",
                type = "songs"
            )
        }
        if (fetched.artwork != null) {
            memCache[key] = CacheEntry(fetched.artwork, now + CACHE_TTL_MS)
        }
        CanvasProviderOutcome(artwork = fetched.artwork, networkFailed = fetched.networkFailed)
    }

    suspend fun getByAlbumArtistResult(
        album: String,
        artist: String,
        storefront: String = defaultStorefront()
    ): CanvasProviderOutcome = withContext(Dispatchers.IO) {
        if (album.isBlank() || artist.isBlank()) return@withContext CanvasProviderOutcome()

        val normStorefront = storefront.trim().lowercase(Locale.ROOT).ifBlank { "us" }
        val key = cacheKey("album", album, artist, normStorefront)
        val now = System.currentTimeMillis()
        memCache[key]?.takeIf { it.expiresAtMs > now }?.let { cached ->
            return@withContext CanvasProviderOutcome(artwork = cached.value)
        }

        var fetched = searchAndFetchMotion(
            term = album,
            artist = artist,
            album = album,
            storefront = normStorefront,
            type = "albums"
        )
        if (fetched.artwork == null && !fetched.networkFailed && normStorefront != "us") {
            fetched = searchAndFetchMotion(
                term = album,
                artist = artist,
                album = album,
                storefront = "us",
                type = "albums"
            )
        }
        if (fetched.artwork != null) {
            memCache[key] = CacheEntry(fetched.artwork, now + CACHE_TTL_MS)
        }
        CanvasProviderOutcome(artwork = fetched.artwork, networkFailed = fetched.networkFailed)
    }

    suspend fun getByAlbumArtist(
        album: String,
        artist: String,
        storefront: String = defaultStorefront()
    ): CanvasArtwork? = getByAlbumArtistResult(album, artist, storefront).artwork

    private suspend fun searchAndFetchMotion(
        term: String,
        artist: String,
        album: String?,
        storefront: String,
        type: String
    ): FetchResult {
        var query = if (term.contains(artist, ignoreCase = true)) term else "$artist $term"
        if (!album.isNullOrBlank() && !query.contains(album, ignoreCase = true)) {
            query = "$query $album"
        }

        val url = "$AMP_BASE_URL/v1/catalog/$storefront/search".toHttpUrl().newBuilder()
            .addQueryParameter("term", query)
            .addQueryParameter("types", type)
            .addQueryParameter("limit", "10")
            .addQueryParameter("extend", "editorialVideo")
            .addQueryParameter("include", "albums")
            .build()
            .toString()

        val responsePair = executeAmpGetWithAuthRetry(url) ?: return FetchResult(networkFailed = true)
        val root = responsePair
        val results = root.optJSONObject("results")
            ?.optJSONObject(type)
            ?.optJSONArray("data")
            ?: return FetchResult()

        val scoredCandidates = scoreSearchResults(
            items = results,
            term = term,
            artist = artist,
            album = album,
            expectedType = type
        )

        var anyNetworkFailure = false
        for (candidate in scoredCandidates) {
            if (!candidate.directEditorialVideoUrl.isNullOrBlank()) {
                val resolvedAlbumName = if (candidate.resultType == "songs") {
                    candidate.collectionName
                } else {
                    candidate.title
                }
                return FetchResult(
                    artwork = CanvasArtwork(
                        name = candidate.title,
                        artist = candidate.artistName,
                        albumName = resolvedAlbumName,
                        videoUrl = null,
                        animated = candidate.directEditorialVideoUrl,
                        tallVideoUrl = candidate.directEditorialVideoTallUrl,
                        source = "APPLE_MUSIC"
                    )
                )
            }

            val albumLookup = fetchAlbumMotionArtwork(
                albumId = candidate.albumId,
                storefront = storefront,
                fallbackArtist = candidate.artistName,
                titleOverride = if (candidate.resultType == "songs") candidate.title else null,
                artistOverride = if (candidate.resultType == "songs") candidate.artistName else null
            )
            if (albumLookup.networkFailed) {
                anyNetworkFailure = true
            }
            if (albumLookup.artwork != null) {
                return albumLookup
            }
        }
        return FetchResult(networkFailed = anyNetworkFailure)
    }

    private suspend fun fetchAlbumMotionArtwork(
        albumId: String,
        storefront: String,
        fallbackArtist: String?,
        titleOverride: String? = null,
        artistOverride: String? = null
    ): FetchResult {
        if (albumId.isBlank() || albumId.startsWith("pl.")) return FetchResult()

        val url = "$AMP_BASE_URL/v1/catalog/$storefront/albums/$albumId".toHttpUrl().newBuilder()
            .addQueryParameter("extend", "editorialVideo")
            .addQueryParameter("include", "tracks")
            .addQueryParameter("platform", "web")
            .build()
            .toString()

        val root = executeAmpGetWithAuthRetry(url) ?: return FetchResult(networkFailed = true)
        val artwork = parseAlbumResponse(
            root = root,
            albumId = albumId,
            fallbackArtist = fallbackArtist,
            titleOverride = titleOverride,
            artistOverride = artistOverride
        )
        return FetchResult(artwork = artwork)
    }

    private suspend fun executeAmpGetWithAuthRetry(url: String): JSONObject? {
        repeat(2) { attempt ->
            val token = AppleMusicTokenProvider.getToken()
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $token")
                .header("Origin", "https://music.apple.com")
                .header("Referer", "https://music.apple.com/")
                .header("User-Agent", USER_AGENT)
                .build()

            try {
                client.newCall(request).execute().use { response ->
                    if (response.code == 401 && attempt == 0) {
                        AppleMusicTokenProvider.clearToken()
                        return@use
                    }
                    if (!response.isSuccessful) return null
                    val body = response.body?.string() ?: return null
                    return JSONObject(body)
                }
            } catch (_: Exception) {
                return null
            }
        }
        return null
    }

    internal fun scoreSearchResults(
        items: JSONArray,
        term: String,
        artist: String,
        album: String?,
        expectedType: String
    ): List<SearchCandidate> {
        val editionWords = listOf("deluxe", "expanded", "remastered", "remix", "version", "edit", "mix", "bonus")
        val out = mutableListOf<SearchCandidate>()

        for (i in 0 until items.length()) {
            val obj = items.optJSONObject(i) ?: continue
            val attributes = obj.optJSONObject("attributes") ?: continue
            val resultArtistName = attributes.optString("artistName", "")
            val resultName = attributes.optString("name", "")
            val resultCollectionName = attributes.optString("collectionName", "")

            if (isBlacklistedName(resultName) || isBlacklistedName(resultCollectionName)) {
                continue
            }

            val artistMatch = resultArtistName.equals(artist, ignoreCase = true)
            val artistFuzzy = resultArtistName.contains(artist, ignoreCase = true) ||
                artist.contains(resultArtistName, ignoreCase = true)
            if (!artistFuzzy) continue

            var score = if (artistMatch) 10 else 5

            val nameMatch = resultName.equals(term, ignoreCase = true)
            val nameFuzzy = resultName.contains(term, ignoreCase = true) ||
                term.contains(resultName, ignoreCase = true)
            score += when {
                nameMatch -> 15
                nameFuzzy -> 7
                else -> -10
            }

            for (word in editionWords) {
                val inTerm = term.contains(word, ignoreCase = true)
                val inResult = resultName.contains(word, ignoreCase = true)
                if (inTerm && inResult) score += 5 else if (inTerm != inResult && inResult) score -= 3
            }

            if (!album.isNullOrBlank() && resultCollectionName.isNotBlank()) {
                val albumMatch = resultCollectionName.equals(album, ignoreCase = true)
                val albumFuzzy = resultCollectionName.contains(album, ignoreCase = true) ||
                    album.contains(resultCollectionName, ignoreCase = true)
                if (albumMatch) score += 20 else if (albumFuzzy) score += 10
            }

            if (score < 12) continue

            val type = obj.optString("type", expectedType)
            var targetAlbumId: String? = null
            if (type == "songs") {
                val relAlbumData = obj.optJSONObject("relationships")
                    ?.optJSONObject("albums")
                    ?.optJSONArray("data")
                targetAlbumId = relAlbumData?.optJSONObject(0)?.optString("id")?.takeIf { it.isNotBlank() }
                    ?: attributes.optString("collectionId").takeIf { it.isNotBlank() }

                if (targetAlbumId == null) {
                    val itemUrl = attributes.optString("url", "")
                    if (itemUrl.isNotBlank()) {
                        val albumPart = itemUrl.substringAfter("/album/", "").substringBefore("?")
                        val id = albumPart.substringAfterLast("/", "")
                        if (id.isNotBlank() && id.all { it.isDigit() }) {
                            targetAlbumId = id
                        }
                    }
                }
            } else if (type == "albums") {
                targetAlbumId = obj.optString("id").takeIf { it.isNotBlank() }
            }

            if (targetAlbumId.isNullOrBlank() || targetAlbumId.startsWith("pl.")) continue

            val ev = attributes.optJSONObject("editorialVideo")
            val evPair = if (ev != null) extractEditorialVideoPair(ev) else null

            out.add(
                SearchCandidate(
                    score = score,
                    albumId = targetAlbumId,
                    resultType = type,
                    title = resultName,
                    artistName = resultArtistName,
                    collectionName = resultCollectionName.takeIf { it.isNotBlank() },
                    directEditorialVideoUrl = evPair?.primaryUrl,
                    directEditorialVideoTallUrl = evPair?.tallUrl
                )
            )
        }

        return out.sortedByDescending { it.score }
    }

    internal fun parseAlbumResponse(
        root: JSONObject,
        albumId: String,
        fallbackArtist: String? = null,
        titleOverride: String? = null,
        artistOverride: String? = null
    ): CanvasArtwork? {
        val data = root.optJSONArray("data") ?: return null
        if (data.length() == 0) return null
        val albumObj = data.optJSONObject(0) ?: return null
        val attributes = albumObj.optJSONObject("attributes") ?: return null
        val albumName = attributes.optString("name", "")
        if (isBlacklistedName(albumName)) return null

        val artistName = attributes.optString("artistName").takeIf { it.isNotBlank() } ?: fallbackArtist
        val finalTitle = titleOverride ?: albumName
        val finalArtist = artistOverride ?: artistName

        val ev = attributes.optJSONObject("editorialVideo") ?: return null
        val pair = extractEditorialVideoPair(ev)
        val primaryUrl = pair.primaryUrl ?: return null
        return CanvasArtwork(
            name = finalTitle,
            artist = finalArtist,
            albumName = albumName.ifBlank { albumId },
            videoUrl = null,
            animated = primaryUrl,
            tallVideoUrl = pair.tallUrl,
            source = "APPLE_MUSIC"
        )
    }

    internal fun extractEditorialVideoUrl(ev: JSONObject): String? {
        return extractEditorialVideoPair(ev).primaryUrl
    }

    internal fun extractEditorialVideoPair(ev: JSONObject): EditorialVideoPair {
        val squareKeys = listOf("motionSquareVideo1x1", "motionDetailSquare")
        val tallKeys = listOf("motionTallVideo3x4", "motionDetailTall")

        var squareUrl: String? = null
        for (key in squareKeys) {
            val url = ev.optJSONObject(key)?.let(::extractAssetVideoUrl)
            if (!url.isNullOrBlank()) {
                squareUrl = url
                break
            }
        }

        var tallUrl: String? = null
        for (key in tallKeys) {
            val url = ev.optJSONObject(key)?.let(::extractAssetVideoUrl)
            if (!url.isNullOrBlank()) {
                tallUrl = url
                break
            }
        }

        if (squareUrl == null) {
            val fallbackKeys = listOf("motionDetailRaw", "motionDetailStatic")
            for (key in fallbackKeys) {
                val url = ev.optJSONObject(key)?.let(::extractAssetVideoUrl)
                if (!url.isNullOrBlank()) {
                    squareUrl = url
                    break
                }
            }
        }

        if (squareUrl == null || tallUrl == null) {
            val keys = ev.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val asset = ev.optJSONObject(key) ?: continue
                val url = extractAssetVideoUrl(asset) ?: continue
                if (squareUrl == null && !key.contains("Tall", ignoreCase = true)) {
                    squareUrl = url
                } else if (tallUrl == null && key.contains("Tall", ignoreCase = true)) {
                    tallUrl = url
                }
            }
        }

        return EditorialVideoPair(squareUrl = squareUrl, tallUrl = tallUrl)
    }

    private fun extractAssetVideoUrl(asset: JSONObject): String? {
        return asset.optString("video").takeIf { it.isNotBlank() }
            ?: asset.optString("videoUrl").takeIf { it.isNotBlank() }
            ?: asset.optString("hlsUrl").takeIf { it.isNotBlank() }
            ?: asset.optString("url").takeIf { it.isNotBlank() }
    }

    private fun isBlacklistedName(value: String): Boolean {
        if (value.isBlank()) return false
        val lower = value.lowercase(Locale.ROOT)
        return lower.contains("playlist") ||
            lower.contains("set list") ||
            lower.contains("essentials") ||
            lower.contains("dj mix") ||
            lower.contains("mixed") ||
            lower.contains("apple music") ||
            lower.contains("today's hits") ||
            lower.contains("session")
    }

    private fun cacheKey(prefix: String, vararg parts: String): String {
        return "$prefix|" + parts.joinToString("|") { it.trim().lowercase(Locale.ROOT) }
    }
}
