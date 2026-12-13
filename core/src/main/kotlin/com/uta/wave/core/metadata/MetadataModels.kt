package com.uta.wave.core.metadata

enum class VersionType {
    ORIGINAL,
    REMIX,
    LIVE,
    ACOUSTIC,
    REMASTER,
    INSTRUMENTAL,
    COVER,
    EDIT,
    EXTENDED,
    RADIO_EDIT,
    SLOWED,
    SPED_UP,
    OTHER_VERSION
}

data class VersionInfo(
    val type: VersionType,
    val description: String
)

data class CleanedMetadata(
    val rawTitle: String,
    val rawArtist: String,
    val cleanTitle: String,
    val primaryArtist: String,
    val cleanArtist: String = primaryArtist,
    val featuredArtists: List<String> = emptyList(),
    val version: VersionInfo? = null,
    val junkTags: List<String> = emptyList()
) {
    fun toDisplayTitle(): String {
        return if (version != null && version.type != VersionType.ORIGINAL) {
            "$cleanTitle (${version.description})"
        } else {
            cleanTitle
        }
    }

    fun toSearchQuery(): Pair<String, String> = cleanTitle to cleanArtist
}
