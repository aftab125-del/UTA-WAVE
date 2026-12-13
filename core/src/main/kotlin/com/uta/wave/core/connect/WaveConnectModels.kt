package com.uta.wave.core.connect

import kotlinx.serialization.Serializable

object WaveConnectDefaults {
    const val SERVICE_TYPE = "_utawave._tcp."
    const val ANDROID_PORT = 45870
    const val DESKTOP_PORT = 45871
    const val DISCOVERY_UDP_PORT = 45872
    const val PAIR_CODE_TTL_MS = 60_000L
}

@Serializable
data class ConnectPeer(
    val id: String,
    val name: String,
    val platform: String,
    val host: String,
    val port: Int,
    val lastSeenMs: Long = 0L
) {
    val baseUrl: String
        get() = "http://$host:$port"
}

@Serializable
data class ConnectTrackDto(
    val videoId: String,
    val title: String,
    val artist: String,
    val album: String? = null,
    val artworkUrl: String = "",
    val durationSec: Int = 0,
    val isPodcast: Boolean = false
)

@Serializable
data class ConnectEpisodeDto(
    val videoId: String,
    val positionMs: Long,
    val durationMs: Long = 0L,
    val finished: Boolean = false,
    val updatedAt: Long = 0L,
    val title: String? = null,
    val show: String? = null,
    val artworkUrl: String? = null
)

@Serializable
data class ConnectPlaylistDto(
    val syncId: String,
    val title: String,
    val artworkUrl: String? = null,
    val isSpotify: Boolean = false,
    val updatedAtMs: Long = 0L,
    val tracks: List<ConnectTrackDto> = emptyList()
)

@Serializable
data class ConnectAccountBundle(
    val cookie: String,
    val sapisid: String? = null,
    val name: String = "",
    val email: String = "",
    val handle: String? = null
)

@Serializable
data class ConnectPeerState(
    val deviceId: String,
    val deviceName: String,
    val platform: String,
    val playing: Boolean = false,
    val volume: Float = 1f,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val current: ConnectTrackDto? = null,
    val queue: List<ConnectTrackDto> = emptyList(),
    val index: Int = 0,
    val source: String? = null,
    val shuffle: Boolean = false,
    val repeat: String = "off",
    val episodes: List<ConnectEpisodeDto> = emptyList(),
    val updatedAtMs: Long = 0L
)

@Serializable
data class ConnectControlRequest(
    val action: String,
    val positionMs: Long? = null,
    val volume: Float? = null,
    val index: Int? = null,
    val shuffle: Boolean? = null,
    val repeat: String? = null,
    val controllerPeerId: String? = null
)

@Serializable
data class ConnectHandoffRequest(
    val items: List<ConnectTrackDto>,
    val index: Int = 0,
    val positionMs: Long = 0L,
    val source: String? = null,
    val playImmediately: Boolean = true,
    val episodes: List<ConnectEpisodeDto> = emptyList()
)

@Serializable
data class ConnectEpisodesSyncRequest(
    val episodes: List<ConnectEpisodeDto> = emptyList()
)

@Serializable
data class ConnectPairStartRequest(
    val deviceId: String,
    val deviceName: String,
    val platform: String,
    val host: String? = null,
    val port: Int,
    val expiresAtMs: Long
)

@Serializable
data class ConnectPairVerifyRequest(
    val deviceId: String,
    val deviceName: String,
    val code: String
)

@Serializable
data class ConnectPairVerifyResponse(
    val ok: Boolean,
    val pairToken: String? = null,
    val error: String? = null
)

@Serializable
data class ConnectUnpairRequest(
    val deviceId: String
)

@Serializable
data class ConnectSyncBundle(
    val senderId: String,
    val senderName: String,
    val sentAtMs: Long,
    val googleAccount: ConnectAccountBundle? = null,
    val playlists: List<ConnectPlaylistDto> = emptyList(),
    val episodes: List<ConnectEpisodeDto> = emptyList()
)

@Serializable
data class ConnectDiscoveryBeacon(
    val deviceId: String,
    val deviceName: String,
    val platform: String,
    val host: String,
    val httpPort: Int
)

data class ConnectSyncDetails(
    val lastSyncAtMs: Long = 0L,
    val accountStatus: String = "Not synced yet",
    val playlistsStatus: String = "Not synced yet",
    val spotifyStatus: String = "Not synced yet",
    val episodesStatus: String = "Not synced yet"
)
