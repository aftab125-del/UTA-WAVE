package com.uta.wave.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.loadImageBitmap
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

object DesktopImageCache {
    private val memoryCache = ConcurrentHashMap<String, ImageBitmap>()

    fun get(url: String): ImageBitmap? = memoryCache[url]
    fun put(url: String, bitmap: ImageBitmap) {
        if (memoryCache.size > 500) {
            memoryCache.clear() // Prevent memory exhaustion on large sessions
        }
        memoryCache[url] = bitmap
    }
}

/**
 * Reusable high-performance image thumbnail loader for Windows Desktop.
 * Utilizes an in-memory cache to prevent flickering and network churn during scrolling.
 */
@Composable
fun DesktopNetworkImage(
    url: String,
    contentDescription: String? = null,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    placeholderColor: Color = Color(0xFF1E1728)
) {
    var bitmap by remember(url) { mutableStateOf(DesktopImageCache.get(url)) }

    LaunchedEffect(url) {
        if (bitmap == null && url.isNotBlank()) {
            withContext(Dispatchers.IO) {
                try {
                    val bytes = URI(url).toURL().readBytes()
                    val loaded = loadImageBitmap(ByteArrayInputStream(bytes))
                    DesktopImageCache.put(url, loaded)
                    bitmap = loaded
                } catch (_: Exception) {}
            }
        }
    }

    if (bitmap != null) {
        Image(
            bitmap = bitmap!!,
            contentDescription = contentDescription,
            modifier = modifier,
            contentScale = contentScale
        )
    } else {
        Box(
            modifier = modifier.background(placeholderColor),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Filled.MusicNote,
                contentDescription = null,
                tint = UtaDesktopColors.Secondary.copy(alpha = 0.55f),
                modifier = Modifier.size(24.dp)
            )
        }
    }
}
