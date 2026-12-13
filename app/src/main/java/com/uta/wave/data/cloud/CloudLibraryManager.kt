package com.uta.wave.data.cloud

import android.content.Context
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.data.local.LocalDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * Coordinates credentials, browsing, LocalDatabase playlist sync, and stream URL resolution for
 * self-hosted Navidrome/Subsonic and Jellyfin libraries.
 */
class CloudLibraryManager private constructor(context: Context) {

    companion object {
        private const val PREFS_NAME = "uta_wave_cloud_servers"
        private const val KEY_SUB_CONNECTED = "subsonic_connected"
        private const val KEY_SUB_URL = "subsonic_url"
        private const val KEY_SUB_USER = "subsonic_user"
        private const val KEY_SUB_PASS = "subsonic_pass"
        private const val KEY_SUB_METHOD = "subsonic_method"

        private const val KEY_JF_CONNECTED = "jellyfin_connected"
        private const val KEY_JF_URL = "jellyfin_url"
        private const val KEY_JF_USER = "jellyfin_user"
        private const val KEY_JF_TOKEN = "jellyfin_token"
        private const val KEY_JF_USER_ID = "jellyfin_user_id"
        private const val KEY_JF_SERVER_ID = "jellyfin_server_id"

        @Volatile
        private var INSTANCE: CloudLibraryManager? = null

        fun getInstance(context: Context): CloudLibraryManager =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: CloudLibraryManager(context.applicationContext).also { INSTANCE = it }
            }
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val localDb = LocalDatabase.getInstance(context)
    val subsonicApi = SubsonicApiClient()
    val jellyfinApi = JellyfinApiClient()

    private val _subsonicConnected = MutableStateFlow(false)
    val subsonicConnected: StateFlow<Boolean> = _subsonicConnected.asStateFlow()
    private val _subsonicServerUrl = MutableStateFlow<String?>(null)
    val subsonicServerUrl: StateFlow<String?> = _subsonicServerUrl.asStateFlow()
    private val _subsonicUsername = MutableStateFlow<String?>(null)
    val subsonicUsername: StateFlow<String?> = _subsonicUsername.asStateFlow()

    private val _jellyfinConnected = MutableStateFlow(false)
    val jellyfinConnected: StateFlow<Boolean> = _jellyfinConnected.asStateFlow()
    private val _jellyfinServerUrl = MutableStateFlow<String?>(null)
    val jellyfinServerUrl: StateFlow<String?> = _jellyfinServerUrl.asStateFlow()
    private val _jellyfinUsername = MutableStateFlow<String?>(null)
    val jellyfinUsername: StateFlow<String?> = _jellyfinUsername.asStateFlow()

    init {
        refreshFlows()
    }

    private fun refreshFlows() {
        val sub = getSubsonicCredentials()
        _subsonicConnected.value = prefs.getBoolean(KEY_SUB_CONNECTED, false) && sub?.isValid == true
        _subsonicServerUrl.value = sub?.serverUrl
        _subsonicUsername.value = sub?.username

        val jf = getJellyfinCredentials()
        _jellyfinConnected.value = prefs.getBoolean(KEY_JF_CONNECTED, false) && jf?.isValid == true
        _jellyfinServerUrl.value = jf?.serverUrl
        _jellyfinUsername.value = jf?.username
    }

    fun getSubsonicCredentials(): NavidromeCredentials? {
        val url = prefs.getString(KEY_SUB_URL, null) ?: return null
        val user = prefs.getString(KEY_SUB_USER, null) ?: return null
        val pass = prefs.getString(KEY_SUB_PASS, null) ?: return null
        val methodStr = prefs.getString(KEY_SUB_METHOD, NavidromeAuthMethod.TOKEN.name)
        val method = runCatching { NavidromeAuthMethod.valueOf(methodStr ?: "") }
            .getOrDefault(NavidromeAuthMethod.TOKEN)
        return NavidromeCredentials(url, user, pass, method)
    }

    fun getJellyfinCredentials(): JellyfinCredentials? {
        val url = prefs.getString(KEY_JF_URL, null) ?: return null
        val user = prefs.getString(KEY_JF_USER, null) ?: return null
        val token = prefs.getString(KEY_JF_TOKEN, null) ?: return null
        val userId = prefs.getString(KEY_JF_USER_ID, null)
        val serverId = prefs.getString(KEY_JF_SERVER_ID, null)
        return JellyfinCredentials(url, user, token, userId, serverId)
    }

    // ── Subsonic / Navidrome ──────────────────────────────────────────────────

    suspend fun loginSubsonic(
        serverUrl: String,
        username: String,
        password: String
    ): Result<NavidromeCredentials> = withContext(Dispatchers.IO) {
        val normalizedUrl = CloudServerUtils.normalizeServerUrl(serverUrl)
        if (normalizedUrl.isBlank() || username.isBlank() || password.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Server URL, username, and password are required"))
        }
        val initial = NavidromeCredentials(normalizedUrl, username.trim(), password, NavidromeAuthMethod.TOKEN)
        val pingRes = subsonicApi.ping(initial)
        pingRes.onSuccess { verified ->
            prefs.edit()
                .putString(KEY_SUB_URL, verified.serverUrl)
                .putString(KEY_SUB_USER, verified.username)
                .putString(KEY_SUB_PASS, verified.password)
                .putString(KEY_SUB_METHOD, verified.authMethod.name)
                .putBoolean(KEY_SUB_CONNECTED, true)
                .apply()
            refreshFlows()
        }
        pingRes
    }

    fun logoutSubsonic() {
        prefs.edit()
            .remove(KEY_SUB_CONNECTED)
            .remove(KEY_SUB_URL)
            .remove(KEY_SUB_USER)
            .remove(KEY_SUB_PASS)
            .remove(KEY_SUB_METHOD)
            .apply()
        refreshFlows()
    }

    suspend fun pingSubsonic(): Result<String> {
        val creds = getSubsonicCredentials() ?: return Result.failure(IllegalStateException("Not connected"))
        return subsonicApi.ping(creds).map { "Connected to ${it.serverUrl} (${it.authMethod.name})" }
    }

    suspend fun loadSubsonicPlaylists(): Result<List<NavidromePlaylist>> {
        val creds = getSubsonicCredentials() ?: return Result.failure(IllegalStateException("Not connected"))
        return subsonicApi.getPlaylists(creds)
    }

    suspend fun loadSubsonicPlaylistTracks(playlistId: String): Result<List<TrackItem>> {
        val creds = getSubsonicCredentials() ?: return Result.failure(IllegalStateException("Not connected"))
        val salt = subsonicApi.newSalt()
        return subsonicApi.getPlaylistSongs(creds, playlistId).map { songs ->
            songs.map { CloudServerUtils.toTrackItem(it, creds, salt) }
        }
    }

    suspend fun loadSubsonicTracks(query: String = ""): Result<List<TrackItem>> {
        val creds = getSubsonicCredentials() ?: return Result.failure(IllegalStateException("Not connected"))
        val salt = subsonicApi.newSalt()
        val songsRes = if (query.isBlank()) {
            subsonicApi.getRandomSongs(creds, size = 60)
        } else {
            subsonicApi.searchSongs(creds, query = query, songCount = 50)
        }
        return songsRes.map { songs ->
            songs.map { CloudServerUtils.toTrackItem(it, creds, salt) }
        }
    }

    suspend fun syncSubsonicPlaylistsToLibrary(): Result<Int> = withContext(Dispatchers.IO) {
        val creds = getSubsonicCredentials() ?: return@withContext Result.failure(IllegalStateException("Not connected"))
        val playlists = subsonicApi.getPlaylists(creds).getOrElse { return@withContext Result.failure(it) }
        var totalTracks = 0
        for (pl in playlists) {
            val songs = subsonicApi.getPlaylistSongs(creds, pl.id).getOrNull().orEmpty()
            val salt = subsonicApi.newSalt()
            val tracks = songs.map { CloudServerUtils.toTrackItem(it, creds, salt) }
            localDb.replaceLocalPlaylistTracks(
                playlistId = "cloud_sub_${pl.id}",
                name = "[Subsonic] ${pl.name}",
                description = "Synced from ${creds.serverUrl}",
                tracks = tracks
            )
            totalTracks += tracks.size
        }
        Result.success(totalTracks)
    }

    fun resolveSubsonicStreamUrl(rawSongId: String): String? {
        val creds = getSubsonicCredentials() ?: return null
        if (!prefs.getBoolean(KEY_SUB_CONNECTED, false)) return null
        return CloudServerUtils.buildSubsonicStreamUrl(creds, rawSongId, subsonicApi.newSalt())
    }

    // ── Jellyfin ──────────────────────────────────────────────────────────────

    suspend fun loginJellyfin(
        serverUrl: String,
        username: String,
        password: String
    ): Result<JellyfinCredentials> = withContext(Dispatchers.IO) {
        val normalizedUrl = CloudServerUtils.normalizeServerUrl(serverUrl)
        if (normalizedUrl.isBlank() || username.isBlank() || password.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Server URL, username, and password are required"))
        }
        val authRes = jellyfinApi.authenticate(normalizedUrl, username.trim(), password)
        authRes.onSuccess { verified ->
            prefs.edit()
                .putString(KEY_JF_URL, verified.serverUrl)
                .putString(KEY_JF_USER, verified.username)
                .putString(KEY_JF_TOKEN, verified.accessToken)
                .putString(KEY_JF_USER_ID, verified.userId)
                .putString(KEY_JF_SERVER_ID, verified.serverId)
                .putBoolean(KEY_JF_CONNECTED, true)
                .apply()
            refreshFlows()
        }
        authRes
    }

    fun logoutJellyfin() {
        prefs.edit()
            .remove(KEY_JF_CONNECTED)
            .remove(KEY_JF_URL)
            .remove(KEY_JF_USER)
            .remove(KEY_JF_TOKEN)
            .remove(KEY_JF_USER_ID)
            .remove(KEY_JF_SERVER_ID)
            .apply()
        refreshFlows()
    }

    suspend fun pingJellyfin(): Result<String> {
        val creds = getJellyfinCredentials() ?: return Result.failure(IllegalStateException("Not connected"))
        return jellyfinApi.ping(creds)
    }

    suspend fun loadJellyfinPlaylists(): Result<List<JellyfinPlaylist>> {
        val creds = getJellyfinCredentials() ?: return Result.failure(IllegalStateException("Not connected"))
        return jellyfinApi.getPlaylists(creds)
    }

    suspend fun loadJellyfinPlaylistTracks(playlistId: String): Result<List<TrackItem>> {
        val creds = getJellyfinCredentials() ?: return Result.failure(IllegalStateException("Not connected"))
        return jellyfinApi.getPlaylistSongs(creds, playlistId).map { songs ->
            songs.map { CloudServerUtils.toTrackItem(it, creds) }
        }
    }

    suspend fun loadJellyfinTracks(query: String = ""): Result<List<TrackItem>> {
        val creds = getJellyfinCredentials() ?: return Result.failure(IllegalStateException("Not connected"))
        return jellyfinApi.getSongs(creds, limit = 100, searchTerm = query.takeIf { it.isNotBlank() }).map { songs ->
            songs.map { CloudServerUtils.toTrackItem(it, creds) }
        }
    }

    suspend fun syncJellyfinPlaylistsToLibrary(): Result<Int> = withContext(Dispatchers.IO) {
        val creds = getJellyfinCredentials() ?: return@withContext Result.failure(IllegalStateException("Not connected"))
        val playlists = jellyfinApi.getPlaylists(creds).getOrElse { return@withContext Result.failure(it) }
        var totalTracks = 0
        for (pl in playlists) {
            val songs = jellyfinApi.getPlaylistSongs(creds, pl.id).getOrNull().orEmpty()
            val tracks = songs.map { CloudServerUtils.toTrackItem(it, creds) }
            localDb.replaceLocalPlaylistTracks(
                playlistId = "cloud_jf_${pl.id}",
                name = "[Jellyfin] ${pl.name}",
                description = "Synced from ${creds.serverUrl}",
                tracks = tracks
            )
            totalTracks += tracks.size
        }
        Result.success(totalTracks)
    }

    fun resolveJellyfinStreamUrl(rawSongId: String): String? {
        val creds = getJellyfinCredentials() ?: return null
        if (!prefs.getBoolean(KEY_JF_CONNECTED, false)) return null
        return CloudServerUtils.buildJellyfinStreamUrl(creds, rawSongId)
    }
}
