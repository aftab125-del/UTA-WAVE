package com.uta.wave.data.canvas

data class CanvasArtwork(
    val name: String? = null,
    val artist: String? = null,
    val albumName: String? = null,
    val videoUrl: String? = null,
    val animated: String? = null,
    val source: String? = null,
    val clipStartMs: Long? = null,
    val clipEndMs: Long? = null
) {
    val preferredAnimationUrl: String?
        get() = animated?.takeIf { it.isNotBlank() } ?: videoUrl?.takeIf { it.isNotBlank() }
}

data class CanvasProviderOutcome(
    val artwork: CanvasArtwork? = null,
    val networkFailed: Boolean = false
)
