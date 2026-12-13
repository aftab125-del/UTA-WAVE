package com.uta.wave.ui.player

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import androidx.core.graphics.drawable.toBitmap
import androidx.palette.graphics.Palette
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.uta.wave.data.innertube.LyricLine
import com.uta.wave.data.innertube.TrackItem
import java.io.File
import java.io.FileOutputStream
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class PosterAspectRatio(
    val label: String,
    val ratio: Float,
    val widthPx: Int,
    val heightPx: Int
) {
    SQUARE("1:1", 1f, 1440, 1440),
    PORTRAIT("4:5", 4f / 5f, 1440, 1800),
    STORY("9:16", 9f / 16f, 1080, 1920)
}

enum class PosterThemeStyle(val label: String) {
    PALETTE_GLOW("Palette Glow"),
    BLURRED_COVER("Blurred Cover"),
    MIDNIGHT_VIOLET("Midnight Violet"),
    PAPER_LIGHT("Editorial Light")
}

data class LyricPosterConfig(
    val aspectRatio: PosterAspectRatio = PosterAspectRatio.PORTRAIT,
    val themeStyle: PosterThemeStyle = PosterThemeStyle.PALETTE_GLOW,
    val centerAlign: Boolean = true,
    val showCoverArt: Boolean = true,
    val showSubtitles: Boolean = true,
    val showBranding: Boolean = true,
    val romanizeAsMain: Boolean = false
)

data class PosterPaletteColors(
    val startArgb: Int,
    val endArgb: Int,
    val primaryTextArgb: Int,
    val secondaryTextArgb: Int
)

/**
 * Pure-Kotlin typography/text formatting math + Canvas/Bitmap PNG poster renderer and Android
 * ShareSheet FileProvider exporter for shareable lyric quote cards.
 */
object LyricsPosterRenderer {

    const val MAX_SELECTED_LINES = 6

    fun formatSelectedLyricsText(
        selectedLines: List<LyricLine>,
        includeSubtitles: Boolean,
        romanizeAsMain: Boolean = false
    ): String {
        if (selectedLines.isEmpty()) return ""
        return selectedLines
            .take(MAX_SELECTED_LINES)
            .mapNotNull { line ->
                val raw = line.text.trim()
                if (raw.isEmpty()) return@mapNotNull null
                val main = if (romanizeAsMain && !line.romanizedText.isNullOrBlank()) {
                    line.romanizedText.trim()
                } else {
                    raw
                }
                if (!includeSubtitles) {
                    main
                } else {
                    val tr = line.translatedText?.trim()?.takeIf { it.isNotEmpty() && !it.equals(main, true) }
                    val rom = if (!romanizeAsMain) {
                        line.romanizedText?.trim()?.takeIf { it.isNotEmpty() && !it.equals(main, true) }
                    } else {
                        null
                    }
                    val sub = tr ?: rom
                    if (sub != null) "$main\n$sub" else main
                }
            }
            .joinToString("\n")
    }

    fun computePosterTextSizeSp(text: String, maxCharsHint: Int = 220): Float {
        val len = text.trim().length
        val lineCount = text.lines().size.coerceAtLeast(1)
        val base = when {
            len <= 42 && lineCount <= 2 -> 30f
            len <= 90 && lineCount <= 4 -> 25f
            len <= 150 && lineCount <= 6 -> 21f
            len <= maxCharsHint -> 18f
            else -> 15f
        }
        return base.coerceIn(14f, 32f)
    }

    /**
     * Separable 2-pass ARGB integer box blur so blurred cover posters work reliably across
     * every Android API level without hardware/RenderScript quirks.
     */
    fun boxBlurArgbPixels(pixels: IntArray, width: Int, height: Int, radius: Int) {
        if (width <= 0 || height <= 0 || radius <= 0 || pixels.size < width * height) return
        val temp = IntArray(width * height)
        val window = radius * 2 + 1

        // Horizontal pass
        for (y in 0 until height) {
            val rowOffset = y * width
            var rSum = 0
            var gSum = 0
            var bSum = 0
            for (k in -radius..radius) {
                val sample = pixels[rowOffset + k.coerceIn(0, width - 1)]
                rSum += (sample ushr 16) and 0xFF
                gSum += (sample ushr 8) and 0xFF
                bSum += sample and 0xFF
            }
            for (x in 0 until width) {
                temp[rowOffset + x] = (0xFF shl 24) or
                    ((rSum / window) shl 16) or
                    ((gSum / window) shl 8) or
                    (bSum / window)
                val removePx = pixels[rowOffset + (x - radius).coerceIn(0, width - 1)]
                val addPx = pixels[rowOffset + (x + radius + 1).coerceIn(0, width - 1)]
                rSum += ((addPx ushr 16) and 0xFF) - ((removePx ushr 16) and 0xFF)
                gSum += ((addPx ushr 8) and 0xFF) - ((removePx ushr 8) and 0xFF)
                bSum += (addPx and 0xFF) - (removePx and 0xFF)
            }
        }

        // Vertical pass
        for (x in 0 until width) {
            var rSum = 0
            var gSum = 0
            var bSum = 0
            for (k in -radius..radius) {
                val sample = temp[k.coerceIn(0, height - 1) * width + x]
                rSum += (sample ushr 16) and 0xFF
                gSum += (sample ushr 8) and 0xFF
                bSum += sample and 0xFF
            }
            for (y in 0 until height) {
                pixels[y * width + x] = (0xFF shl 24) or
                    ((rSum / window) shl 16) or
                    ((gSum / window) shl 8) or
                    (bSum / window)
                val removePx = temp[(y - radius).coerceIn(0, height - 1) * width + x]
                val addPx = temp[(y + radius + 1).coerceIn(0, height - 1) * width + x]
                rSum += ((addPx ushr 16) and 0xFF) - ((removePx ushr 16) and 0xFF)
                gSum += ((addPx ushr 8) and 0xFF) - ((removePx ushr 8) and 0xFF)
                bSum += (addPx and 0xFF) - (removePx and 0xFF)
            }
        }
    }

    fun resolveDefaultPaletteColors(themeStyle: PosterThemeStyle): PosterPaletteColors =
        when (themeStyle) {
            PosterThemeStyle.PALETTE_GLOW -> PosterPaletteColors(
                startArgb = 0xFF3E1C56.toInt(),
                endArgb = 0xFF100B18.toInt(),
                primaryTextArgb = AndroidColor.WHITE,
                secondaryTextArgb = 0xB8FFFFFF.toInt()
            )
            PosterThemeStyle.BLURRED_COVER -> PosterPaletteColors(
                startArgb = 0xFF20152B.toInt(),
                endArgb = 0xFF0B0712.toInt(),
                primaryTextArgb = AndroidColor.WHITE,
                secondaryTextArgb = 0xB8FFFFFF.toInt()
            )
            PosterThemeStyle.MIDNIGHT_VIOLET -> PosterPaletteColors(
                startArgb = 0xFF2B123F.toInt(),
                endArgb = 0xFF0E0816.toInt(),
                primaryTextArgb = AndroidColor.WHITE,
                secondaryTextArgb = 0xCCF2AEC7.toInt()
            )
            PosterThemeStyle.PAPER_LIGHT -> PosterPaletteColors(
                startArgb = 0xFFF8F4EF.toInt(),
                endArgb = 0xFFE9E0D6.toInt(),
                primaryTextArgb = 0xFF17121E.toInt(),
                secondaryTextArgb = 0xB317121E.toInt()
            )
        }

    suspend fun loadCoverBitmap(context: Context, artworkUrl: String): Bitmap? =
        withContext(Dispatchers.IO) {
            if (artworkUrl.isBlank()) return@withContext null
            runCatching {
                val request = ImageRequest.Builder(context)
                    .data(artworkUrl)
                    .allowHardware(false)
                    .size(512)
                    .build()
                val res = context.imageLoader.execute(request) as? SuccessResult ?: return@runCatching null
                res.drawable.toBitmap(config = Bitmap.Config.ARGB_8888)
            }.getOrNull()
        }

    fun extractPaletteColors(
        coverBitmap: Bitmap?,
        themeStyle: PosterThemeStyle
    ): PosterPaletteColors {
        val fallback = resolveDefaultPaletteColors(themeStyle)
        if (themeStyle != PosterThemeStyle.PALETTE_GLOW || coverBitmap == null) return fallback
        return runCatching {
            val palette = Palette.from(coverBitmap).generate()
            val start = palette.getDarkVibrantColor(
                palette.getVibrantColor(
                    palette.getMutedColor(fallback.startArgb)
                )
            )
            val end = palette.getDarkMutedColor(0xFF0D0814.toInt())
            PosterPaletteColors(
                startArgb = darkenArgb(start, 0.72f),
                endArgb = darkenArgb(end, 0.52f),
                primaryTextArgb = AndroidColor.WHITE,
                secondaryTextArgb = 0xBFFFFFFF.toInt()
            )
        }.getOrDefault(fallback)
    }

    private fun darkenArgb(color: Int, factor: Float): Int {
        val r = ((AndroidColor.red(color) * factor).toInt()).coerceIn(0, 255)
        val g = ((AndroidColor.green(color) * factor).toInt()).coerceIn(0, 255)
        val b = ((AndroidColor.blue(color) * factor).toInt()).coerceIn(0, 255)
        return AndroidColor.rgb(r, g, b)
    }

    private fun createBlurredBackgroundBitmap(source: Bitmap): Bitmap {
        val scaled = Bitmap.createScaledBitmap(source, 160, 160, true)
        val w = scaled.width
        val h = scaled.height
        val pixels = IntArray(w * h)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)
        boxBlurArgbPixels(pixels, w, h, radius = 14)
        boxBlurArgbPixels(pixels, w, h, radius = 10)
        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }

    fun renderPosterBitmap(
        track: TrackItem,
        lyricText: String,
        coverBitmap: Bitmap?,
        config: LyricPosterConfig
    ): Bitmap {
        val w = config.aspectRatio.widthPx
        val h = config.aspectRatio.heightPx
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val scale = w / 1080f
        val pad = 96f * scale

        val colors = extractPaletteColors(coverBitmap, config.themeStyle)

        // Background
        if (config.themeStyle == PosterThemeStyle.BLURRED_COVER && coverBitmap != null) {
            val blurred = createBlurredBackgroundBitmap(coverBitmap)
            val srcSize = min(blurred.width, blurred.height)
            val srcRect = Rect(0, 0, srcSize, srcSize)
            val dstSize = maxOf(w, h)
            val dx = (w - dstSize) / 2f
            val dy = (h - dstSize) / 2f
            canvas.drawBitmap(blurred, srcRect, RectF(dx, dy, dx + dstSize, dy + dstSize), Paint(Paint.FILTER_BITMAP_FLAG))

            val scrimPaint = Paint().apply {
                shader = LinearGradient(
                    0f, 0f, 0f, h.toFloat(),
                    0x77090610, 0xCC090610.toInt(),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), scrimPaint)
        } else {
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, w.toFloat(), h.toFloat(),
                    colors.startArgb, colors.endArgb,
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bgPaint)
        }

        // Subtle inner glass frame
        val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f * scale
            color = if (config.themeStyle == PosterThemeStyle.PAPER_LIGHT) {
                0x2417121E
            } else {
                0x26FFFFFF
            }
        }
        val frameMargin = 28f * scale
        canvas.drawRoundRect(
            RectF(frameMargin, frameMargin, w - frameMargin, h - frameMargin),
            36f * scale,
            36f * scale,
            framePaint
        )

        // Header row: Artwork + Title + Artist
        var headerBottomY = pad
        val artSize = 152f * scale
        if (config.showCoverArt && coverBitmap != null) {
            val artRect = RectF(pad, pad, pad + artSize, pad + artSize)
            val clipPath = Path().apply { addRoundRect(artRect, 22f * scale, 22f * scale, Path.Direction.CW) }
            canvas.save()
            canvas.clipPath(clipPath)
            canvas.drawBitmap(coverBitmap, null, artRect, Paint(Paint.FILTER_BITMAP_FLAG))
            canvas.restore()
            headerBottomY = pad + artSize
        }

        val textLeftX = if (config.showCoverArt && coverBitmap != null) pad + artSize + 34f * scale else pad
        val headerMaxW = (w - pad - textLeftX).toInt().coerceAtLeast(100)

        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.primaryTextArgb
            textSize = 44f * scale
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.secondaryTextArgb
            textSize = 33f * scale
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }

        val titleLayout = StaticLayout.Builder
            .obtain(track.title, 0, track.title.length, titlePaint, headerMaxW)
            .setMaxLines(2)
            .build()
        val artistLayout = StaticLayout.Builder
            .obtain(track.artist, 0, track.artist.length, artistPaint, headerMaxW)
            .setMaxLines(1)
            .build()

        val headerTextHeight = titleLayout.height + 10f * scale + artistLayout.height
        val headerStartY = if (config.showCoverArt && coverBitmap != null) {
            pad + ((artSize - headerTextHeight) / 2f).coerceAtLeast(0f)
        } else {
            pad
        }
        canvas.save()
        canvas.translate(textLeftX, headerStartY)
        titleLayout.draw(canvas)
        canvas.translate(0f, titleLayout.height + 10f * scale)
        artistLayout.draw(canvas)
        canvas.restore()

        headerBottomY = maxOf(headerBottomY, headerStartY + headerTextHeight)

        // Footer branding
        val footerReserve = if (config.showBranding) 118f * scale else pad
        if (config.showBranding) {
            val brandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = colors.secondaryTextArgb
                textSize = 30f * scale
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                letterSpacing = 0.08f
            }
            val brandText = "UTA-WAVE"
            val baselineY = h - pad + brandPaint.textSize * 0.25f
            canvas.drawText(brandText, pad, baselineY, brandPaint)
        }

        // Main lyric quote block centered vertically in middle area
        val bodyTop = headerBottomY + 56f * scale
        val bodyBottom = h - footerReserve - 48f * scale
        val availableH = (bodyBottom - bodyTop).coerceAtLeast(160f)
        val bodyWidth = (w - 2f * pad).toInt().coerceAtLeast(120)

        val safeText = lyricText.trim().ifEmpty { track.title }
        var quoteFontPx = computePosterTextSizeSp(safeText) * 2.35f * scale
        var quoteLayout: StaticLayout
        val quotePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.primaryTextArgb
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val alignment = if (config.centerAlign) {
            Layout.Alignment.ALIGN_CENTER
        } else {
            Layout.Alignment.ALIGN_NORMAL
        }

        while (true) {
            quotePaint.textSize = quoteFontPx
            quoteLayout = StaticLayout.Builder
                .obtain(safeText, 0, safeText.length, quotePaint, bodyWidth)
                .setAlignment(alignment)
                .setLineSpacing(10f * scale, 1.18f)
                .build()
            if (quoteLayout.height <= availableH || quoteFontPx <= 26f * scale) break
            quoteFontPx *= 0.90f
        }

        val bodyStartY = bodyTop + ((availableH - quoteLayout.height) / 2f).coerceAtLeast(0f)
        canvas.save()
        canvas.translate(pad, bodyStartY)
        quoteLayout.draw(canvas)
        canvas.restore()

        return out
    }

    suspend fun exportAndSharePoster(
        context: Context,
        track: TrackItem,
        lyricText: String,
        config: LyricPosterConfig
    ): Boolean {
        val shareIntent = withContext(Dispatchers.IO) {
            runCatching {
                val coverBmp = if (config.showCoverArt ||
                    config.themeStyle == PosterThemeStyle.PALETTE_GLOW ||
                    config.themeStyle == PosterThemeStyle.BLURRED_COVER
                ) {
                    loadCoverBitmap(context, track.artworkUrl)
                } else {
                    null
                }
                val poster = renderPosterBitmap(track, lyricText, coverBmp, config)

                val cardsDir = File(context.cacheDir, "lyric_cards").apply { mkdirs() }
                // Clean old cached poster PNGs beyond 8 most recent
                cardsDir.listFiles()
                    ?.sortedByDescending { it.lastModified() }
                    ?.drop(8)
                    ?.forEach { it.delete() }

                val outFile = File(cardsDir, "uta_lyric_${System.currentTimeMillis()}.png")
                FileOutputStream(outFile).use { fos ->
                    poster.compress(Bitmap.CompressFormat.PNG, 100, fos)
                }
                poster.recycle()

                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    outFile
                )
                Intent(Intent.ACTION_SEND).apply {
                    type = "image/png"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_TEXT, "\"${lyricText.lines().firstOrNull().orEmpty()}\" — ${track.title} (${track.artist})")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }.getOrNull()
        } ?: return false

        return withContext(Dispatchers.Main) {
            runCatching {
                val chooser = Intent.createChooser(shareIntent, "Share Lyric Poster").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(chooser)
                true
            }.getOrDefault(false)
        }
    }
}
