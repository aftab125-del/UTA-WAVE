package com.uta.wave.data.cloud

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * HTTP client for Subsonic / Navidrome / Airsonic / Gonic / Ampache servers.
 */
class SubsonicApiClient(
    private val httpClient: OkHttpClient = defaultClient()
) {
    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    fun newSalt(): String = UUID.randomUUID().toString().replace("-", "").take(8)

    suspend fun ping(credentials: NavidromeCredentials): Result<NavidromeCredentials> =
        withContext(Dispatchers.IO) {
            val (res, effectiveMethod) = executeWithFallback(credentials, "ping")
            res.map { credentials.copy(authMethod = effectiveMethod) }
        }

    suspend fun getPlaylists(credentials: NavidromeCredentials): Result<List<NavidromePlaylist>> =
        withContext(Dispatchers.IO) {
            val (res, _) = executeWithFallback(credentials, "getPlaylists")
            res.map { CloudServerUtils.parseSubsonicPlaylists(it) }
        }

    suspend fun getPlaylistSongs(
        credentials: NavidromeCredentials,
        playlistId: String
    ): Result<List<NavidromeSong>> = withContext(Dispatchers.IO) {
        val (res, _) = executeWithFallback(credentials, "getPlaylist", mapOf("id" to playlistId))
        res.map { json ->
            val arr = json.optJSONObject("subsonic-response")
                ?.optJSONObject("playlist")
                ?.optJSONArray("entry")
            CloudServerUtils.parseSubsonicSongsArray(arr)
        }
    }

    suspend fun getRandomSongs(
        credentials: NavidromeCredentials,
        size: Int = 60
    ): Result<List<NavidromeSong>> = withContext(Dispatchers.IO) {
        val (res, _) = executeWithFallback(credentials, "getRandomSongs", mapOf("size" to size.toString()))
        res.map { json ->
            val arr = json.optJSONObject("subsonic-response")
                ?.optJSONObject("randomSongs")
                ?.optJSONArray("song")
            CloudServerUtils.parseSubsonicSongsArray(arr)
        }
    }

    suspend fun searchSongs(
        credentials: NavidromeCredentials,
        query: String,
        songCount: Int = 50
    ): Result<List<NavidromeSong>> = withContext(Dispatchers.IO) {
        val (res, _) = executeWithFallback(
            credentials,
            "search3",
            mapOf("query" to query.trim(), "songCount" to songCount.toString(), "albumCount" to "0", "artistCount" to "0")
        )
        res.map { json ->
            val arr = json.optJSONObject("subsonic-response")
                ?.optJSONObject("searchResult3")
                ?.optJSONArray("song")
            CloudServerUtils.parseSubsonicSongsArray(arr)
        }
    }

    private fun executeWithFallback(
        credentials: NavidromeCredentials,
        endpoint: String,
        extraParams: Map<String, String> = emptyMap()
    ): Pair<Result<JSONObject>, NavidromeAuthMethod> {
        var method = credentials.authMethod
        val first = executeRequest(credentials, endpoint, method, extraParams)
        if (first.isSuccess) return first to method

        val err = first.exceptionOrNull()
        if (method == NavidromeAuthMethod.TOKEN && err is SubsonicApiException && err.code == 41) {
            method = NavidromeAuthMethod.PASSWORD
            val second = executeRequest(credentials, endpoint, method, extraParams)
            return second to method
        }
        return first to method
    }

    private fun executeRequest(
        credentials: NavidromeCredentials,
        endpoint: String,
        method: NavidromeAuthMethod,
        extraParams: Map<String, String>
    ): Result<JSONObject> {
        return try {
            val salt = newSalt()
            val url = CloudServerUtils.buildSubsonicUrl(
                creds = credentials,
                endpoint = endpoint,
                salt = salt,
                method = method,
                extraParams = extraParams
            )
            val request = Request.Builder().url(url).get().build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return Result.failure(Exception("HTTP ${response.code}: ${response.message}"))
                }
                val body = response.body?.string().orEmpty()
                val json = JSONObject(body)
                val sub = json.optJSONObject("subsonic-response")
                if (sub?.optString("status") == "ok") {
                    Result.success(json)
                } else {
                    val errObj = sub?.optJSONObject("error")
                    val code = errObj?.optInt("code", -1) ?: -1
                    val msg = errObj?.optString("message", "Subsonic API error") ?: "Subsonic API error"
                    Result.failure(SubsonicApiException(code, msg))
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}

/**
 * HTTP client for personal Jellyfin media servers.
 */
class JellyfinApiClient(
    private val httpClient: OkHttpClient = SubsonicApiClient.defaultClient()
) {
    suspend fun authenticate(
        serverUrl: String,
        username: String,
        password: String
    ): Result<JellyfinCredentials> = withContext(Dispatchers.IO) {
        try {
            val base = CloudServerUtils.normalizeServerUrl(serverUrl)
            val url = "$base/Users/AuthenticateByName"
            val body = JSONObject().apply {
                put("Username", username.trim())
                put("Pw", password)
            }.toString().toRequestBody("application/json".toMediaType())

            val request = Request.Builder()
                .url(url)
                .header("Authorization", CloudServerUtils.jellyfinAuthHeader(null))
                .header("Content-Type", "application/json")
                .post(body)
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext Result.failure(Exception("HTTP ${response.code}: ${response.message}"))
                }
                val json = JSONObject(response.body?.string().orEmpty())
                val creds = CloudServerUtils.parseJellyfinAuth(base, username, json)
                    ?: return@withContext Result.failure(Exception("Invalid authentication response from Jellyfin"))
                Result.success(creds)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun ping(credentials: JellyfinCredentials): Result<String> =
        withContext(Dispatchers.IO) {
            try {
                val base = CloudServerUtils.normalizeServerUrl(credentials.serverUrl)
                val request = Request.Builder()
                    .url("$base/System/Info")
                    .header("Authorization", CloudServerUtils.jellyfinAuthHeader(credentials.accessToken))
                    .get()
                    .build()

                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        return@withContext Result.failure(Exception("HTTP ${response.code}: ${response.message}"))
                    }
                    val json = JSONObject(response.body?.string().orEmpty())
                    val name = json.optString("ServerName", "Jellyfin Server")
                    val version = json.optString("Version", "")
                    Result.success(if (version.isNotBlank()) "$name (v$version)" else name)
                }
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    suspend fun getPlaylists(credentials: JellyfinCredentials): Result<List<JellyfinPlaylist>> =
        withContext(Dispatchers.IO) {
            try {
                val userId = credentials.userId ?: return@withContext Result.failure(Exception("Missing User ID"))
                val base = CloudServerUtils.normalizeServerUrl(credentials.serverUrl)
                val url = "$base/Users/$userId/Items".toHttpUrl().newBuilder()
                    .addQueryParameter("includeItemTypes", "Playlist")
                    .addQueryParameter("recursive", "true")
                    .build()

                val request = Request.Builder()
                    .url(url)
                    .header("Authorization", CloudServerUtils.jellyfinAuthHeader(credentials.accessToken))
                    .get()
                    .build()

                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        return@withContext Result.failure(Exception("HTTP ${response.code}: ${response.message}"))
                    }
                    val json = JSONObject(response.body?.string().orEmpty())
                    Result.success(CloudServerUtils.parseJellyfinPlaylists(json))
                }
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    suspend fun getPlaylistSongs(
        credentials: JellyfinCredentials,
        playlistId: String
    ): Result<List<JellyfinSong>> = withContext(Dispatchers.IO) {
        try {
            val userId = credentials.userId ?: return@withContext Result.failure(Exception("Missing User ID"))
            val base = CloudServerUtils.normalizeServerUrl(credentials.serverUrl)
            val url = "$base/Playlists/$playlistId/Items".toHttpUrl().newBuilder()
                .addQueryParameter("userId", userId)
                .addQueryParameter("fields", "ItemCounts,PrimaryImageAspectRatio,Path,MediaSources")
                .build()

            val request = Request.Builder()
                .url(url)
                .header("Authorization", CloudServerUtils.jellyfinAuthHeader(credentials.accessToken))
                .get()
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext Result.failure(Exception("HTTP ${response.code}: ${response.message}"))
                }
                val json = JSONObject(response.body?.string().orEmpty())
                Result.success(CloudServerUtils.parseJellyfinSongsArray(json.optJSONArray("Items")))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun getSongs(
        credentials: JellyfinCredentials,
        limit: Int = 100,
        searchTerm: String? = null
    ): Result<List<JellyfinSong>> = withContext(Dispatchers.IO) {
        try {
            val userId = credentials.userId ?: return@withContext Result.failure(Exception("Missing User ID"))
            val base = CloudServerUtils.normalizeServerUrl(credentials.serverUrl)
            val builder = "$base/Users/$userId/Items".toHttpUrl().newBuilder()
                .addQueryParameter("includeItemTypes", "Audio")
                .addQueryParameter("recursive", "true")
                .addQueryParameter("sortBy", "DateCreated")
                .addQueryParameter("sortOrder", "Descending")
                .addQueryParameter("limit", limit.toString())
                .addQueryParameter("fields", "ItemCounts,PrimaryImageAspectRatio,Path,MediaSources")
            if (!searchTerm.isNullOrBlank()) {
                builder.addQueryParameter("searchTerm", searchTerm.trim())
            }

            val request = Request.Builder()
                .url(builder.build())
                .header("Authorization", CloudServerUtils.jellyfinAuthHeader(credentials.accessToken))
                .get()
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext Result.failure(Exception("HTTP ${response.code}: ${response.message}"))
                }
                val json = JSONObject(response.body?.string().orEmpty())
                Result.success(CloudServerUtils.parseJellyfinSongsArray(json.optJSONArray("Items")))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
