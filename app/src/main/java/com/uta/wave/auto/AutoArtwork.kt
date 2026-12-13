package com.uta.wave.auto

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Base64
import android.util.LruCache
import androidx.core.graphics.drawable.toBitmap
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.uta.wave.player.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Signed local `content://` artwork delivery for Android Auto, Automotive OS, and instrument clusters.
 * External head-unit processes ignore remote `https://` URLs across Media3 IPC, so remote covers
 * are exposed via HMAC-signed URIs served lazily by [AutoArtworkProvider].
 */
object AutoArtwork {

    private const val TAG = "AutoArtwork"
    private const val PROVIDER_SIZE_PX = 1024
    private const val PROVIDER_LOAD_TIMEOUT_MS = 10_000L
    private const val PROVIDER_JPEG_QUALITY = 90
    private const val PATH_ART = "art"
    private const val CACHE_DIR = "automotive_artwork"
    private const val MAX_CACHE_DIR_BYTES = 64L * 1024L * 1024L
    private const val TRIMMED_CACHE_DIR_BYTES = 48L * 1024L * 1024L
    private const val PREFS = "automotive_artwork"
    private const val PREF_SECRET = "uri_secret"
    private const val BASE64_FLAGS = Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING

    private val AUTOMOTIVE_PACKAGES = setOf(
        "com.google.android.projection.gearhead",
        "com.google.android.gms.car",
        "com.android.systemui"
    )

    private val contentUriCache = LruCache<String, Uri>(1024)

    @Volatile
    private var secret: ByteArray? = null

    fun authority(context: Context): String = "${context.packageName}.artwork"

    fun isAutomotivePackage(packageName: String?): Boolean =
        !packageName.isNullOrBlank() && packageName in AUTOMOTIVE_PACKAGES

    fun contentUriFor(context: Context, uri: Uri?): Uri? {
        if (uri == null) return null
        val scheme = uri.scheme?.lowercase(Locale.US)
        if (scheme != "http" && scheme != "https") return uri
        val url = uri.toString()
        contentUriCache.get(url)?.let { return it }
        val encodedUrl = encodeUrlSegment(url.toByteArray(Charsets.UTF_8))
        val signature = signWithSecret(secret(context), url)
        val mapped = Uri.Builder()
            .scheme(ContentResolver.SCHEME_CONTENT)
            .authority(authority(context))
            .appendPath(PATH_ART)
            .appendPath(encodedUrl)
            .appendPath(signature)
            .build()
        contentUriCache.put(url, mapped)
        return mapped
    }

    fun originalUrl(context: Context, uri: Uri): String? {
        return parseAndVerifyPathSegments(
            scheme = uri.scheme,
            uriAuthority = uri.authority,
            expectedAuthority = authority(context),
            segments = uri.pathSegments,
            secret = secret(context)
        )
    }

    fun MediaMetadata.withAutomotiveArtworkUri(context: Context): MediaMetadata {
        val mapped = contentUriFor(context, artworkUri)
        return if (mapped == artworkUri) this else buildUpon().setArtworkUri(mapped).build()
    }

    fun MediaItem.withAutomotiveArtworkUri(context: Context): MediaItem {
        val updatedMeta = mediaMetadata.withAutomotiveArtworkUri(context)
        return if (updatedMeta === mediaMetadata) this else buildUpon().setMediaMetadata(updatedMeta).build()
    }

    fun artworkFile(context: Context, url: String): File? {
        val dir = File(context.cacheDir, CACHE_DIR).apply { mkdirs() }
        val file = File(dir, sha256Hex(url) + ".jpg")
        if (file.exists() && file.length() > 0L) {
            file.setLastModified(System.currentTimeMillis())
            return file
        }
        val data = runBlocking {
            fetchJpeg(context, url)
        } ?: return null
        val tmp = File(dir, "${file.name}.${System.nanoTime()}.tmp")
        try {
            tmp.writeBytes(data)
            if (!tmp.renameTo(file)) tmp.delete()
        } catch (e: Exception) {
            AppLogger.w("$TAG: Could not store cached artwork: ${e.message}")
            tmp.delete()
        }
        trimCacheDir(dir)
        return file.takeIf { it.exists() && it.length() > 0L }
    }

    internal fun encodeUrlSegment(bytes: ByteArray): String =
        java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    internal fun decodeUrlSegment(segment: String): String? = try {
        val bytes = java.util.Base64.getUrlDecoder().decode(segment)
        String(bytes, Charsets.UTF_8)
    } catch (_: IllegalArgumentException) {
        null
    }

    internal fun signWithSecret(secretBytes: ByteArray, url: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secretBytes, "HmacSHA256"))
        val digest = mac.doFinal(url.toByteArray(Charsets.UTF_8))
        return digest.take(16).joinToString("") { "%02x".format(Locale.US, it) }
    }

    internal fun verifySignature(secretBytes: ByteArray, url: String, candidateSig: String): Boolean {
        val expected = signWithSecret(secretBytes, url).toByteArray(Charsets.UTF_8)
        return MessageDigest.isEqual(expected, candidateSig.toByteArray(Charsets.UTF_8))
    }

    internal fun parseAndVerifyPathSegments(
        scheme: String?,
        uriAuthority: String?,
        expectedAuthority: String,
        segments: List<String>,
        secret: ByteArray
    ): String? {
        if (!ContentResolver.SCHEME_CONTENT.equals(scheme, ignoreCase = true)) return null
        if (uriAuthority != expectedAuthority) return null
        if (segments.size != 3 || segments[0] != PATH_ART) return null
        val decodedUrl = decodeUrlSegment(segments[1]) ?: return null
        if (!decodedUrl.startsWith("https://") && !decodedUrl.startsWith("http://")) return null
        return decodedUrl.takeIf { verifySignature(secret, decodedUrl, segments[2]) }
    }

    private suspend fun fetchJpeg(context: Context, url: String): ByteArray? =
        withTimeoutOrNull(PROVIDER_LOAD_TIMEOUT_MS) {
            try {
                val request = ImageRequest.Builder(context)
                    .data(Uri.parse(url))
                    .size(PROVIDER_SIZE_PX)
                    .allowHardware(false)
                    .build()
                var result = context.imageLoader.execute(request)
                if (result is ErrorResult) {
                    result = context.imageLoader.execute(
                        request.newBuilder().networkCachePolicy(CachePolicy.READ_ONLY).build()
                    )
                }
                when (result) {
                    is SuccessResult -> withContext(Dispatchers.Default) {
                        val bmp = result.drawable.toBitmap(
                            width = result.drawable.intrinsicWidth.coerceIn(1, PROVIDER_SIZE_PX),
                            height = result.drawable.intrinsicHeight.coerceIn(1, PROVIDER_SIZE_PX),
                            config = Bitmap.Config.ARGB_8888
                        )
                        compress(bmp)
                    }
                    is ErrorResult -> null
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                AppLogger.w("$TAG: Artwork load failed for $url: ${e.message}")
                null
            }
        }

    private fun compress(bitmap: Bitmap): ByteArray? = try {
        ByteArrayOutputStream().use { out ->
            if (bitmap.compress(Bitmap.CompressFormat.JPEG, PROVIDER_JPEG_QUALITY, out)) {
                out.toByteArray()
            } else {
                null
            }
        }
    } catch (_: Exception) {
        null
    }

    private fun trimCacheDir(dir: File) {
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        var total = files.sumOf { it.length() }
        if (total <= MAX_CACHE_DIR_BYTES) return
        for (file in files.sortedBy { it.lastModified() }) {
            if (total <= TRIMMED_CACHE_DIR_BYTES) break
            val size = file.length()
            if (file.delete()) total -= size
        }
    }

    private fun secret(context: Context): ByteArray =
        secret ?: synchronized(this) {
            secret ?: run {
                val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val existing = prefs.getString(PREF_SECRET, null)
                val bytes = if (!existing.isNullOrBlank()) {
                    Base64.decode(existing, Base64.NO_WRAP)
                } else {
                    ByteArray(32).also { generated ->
                        SecureRandom().nextBytes(generated)
                        prefs.edit()
                            .putString(PREF_SECRET, Base64.encodeToString(generated, Base64.NO_WRAP))
                            .apply()
                    }
                }
                bytes.also { secret = it }
            }
        }

    private fun sha256Hex(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(Locale.US, it) }
}
