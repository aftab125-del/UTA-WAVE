package com.uta.wave.ui.wrapped

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.FileProvider
import com.uta.wave.data.wrapped.WrappedReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

enum class WrappedPosterTheme(
    val displayName: String,
    val bgTop: Color,
    val bgBottom: Color,
    val accent: Color,
    val cardBg: Color
) {
    ROSE_AURORA(
        displayName = "Rose Aurora",
        bgTop = Color(0xFF28102D),
        bgBottom = Color(0xFF0E0812),
        accent = Color(0xFFF3D7EC),
        cardBg = Color(0xFF1F1226)
    ),
    ELECTRIC_VIOLET(
        displayName = "Electric Violet",
        bgTop = Color(0xFF2A145E),
        bgBottom = Color(0xFF0B0A1A),
        accent = Color(0xFFB388FF),
        cardBg = Color(0xFF1A1333)
    ),
    CRIMSON_GOLD(
        displayName = "Crimson Gold",
        bgTop = Color(0xFF5C1124),
        bgBottom = Color(0xFF12080C),
        accent = Color(0xFFFFD54F),
        cardBg = Color(0xFF260D15)
    ),
    EMERALD_CYBER(
        displayName = "Emerald Cyber",
        bgTop = Color(0xFF063D34),
        bgBottom = Color(0xFF061010),
        accent = Color(0xFF4ADE80),
        cardBg = Color(0xFF0C231F)
    ),
    OBSIDIAN_NOIR(
        displayName = "Obsidian Gold",
        bgTop = Color(0xFF1E1E24),
        bgBottom = Color(0xFF09090B),
        accent = Color(0xFFFDE047),
        cardBg = Color(0xFF16161B)
    )
}

object WrappedShareHelper {

    fun renderPosterBitmap9x16(
        report: WrappedReport,
        theme: WrappedPosterTheme
    ): Bitmap {
        val width = 1080
        val height = 1920
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, width.toFloat(), height.toFloat(),
                theme.bgTop.toArgb(), theme.bgBottom.toArgb(),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        // Subtle atmospheric radial glow circle
        val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = theme.accent.copy(alpha = 0.14f).toArgb()
        }
        canvas.drawCircle(width * 0.85f, height * 0.14f, 340f, glowPaint)

        val accentInt = theme.accent.toArgb()
        val cardFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = theme.cardBg.copy(alpha = 0.86f).toArgb()
        }
        val cardStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
            color = android.graphics.Color.argb(40, 255, 255, 255)
        }

        val eyebrowPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentInt
            textSize = 32f
            letterSpacing = 0.14f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textSize = 72f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val statBigPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentInt
            textSize = 68f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.argb(195, 255, 255, 255)
            textSize = 32f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }
        val rowBoldPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textSize = 38f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }

        fun drawCard(top: Float, bottom: Float) {
            val rect = RectF(72f, top, width - 72f, bottom)
            canvas.drawRoundRect(rect, 38f, 38f, cardFillPaint)
            canvas.drawRoundRect(rect, 38f, 38f, cardStrokePaint)
        }

        fun ellipsize(text: String, paint: TextPaint, maxW: Float): String {
            return TextUtils.ellipsize(text, paint, maxW, TextUtils.TruncateAt.END).toString()
        }

        var y = 148f
        canvas.drawText("UTA-WAVE WRAPPED • ${report.yearLabel.uppercase()}", 72f, y, eyebrowPaint)
        y += 88f
        canvas.drawText(ellipsize(report.soundStatus.title, titlePaint, width - 144f), 72f, y, titlePaint)
        y += 52f
        canvas.drawText(ellipsize(report.soundStatus.subtitle, labelPaint, width - 144f), 72f, y, labelPaint)

        // Metrics Strip
        y += 64f
        drawCard(y, y + 230f)
        canvas.drawText("${report.totalMinutes}", 118f, y + 115f, statBigPaint)
        canvas.drawText("MINUTES PLAYED", 118f, y + 172f, eyebrowPaint.apply { textSize = 24f })

        canvas.drawText("${report.circadian.longestStreakDays}d", 570f, y + 115f, statBigPaint)
        canvas.drawText("BEST STREAK", 570f, y + 172f, eyebrowPaint.apply { textSize = 24f })

        // Top Songs Card
        y += 276f
        drawCard(y, y + 480f)
        canvas.drawText("TOP SONGS", 118f, y + 66f, eyebrowPaint.apply { textSize = 26f })
        var rowY = y + 136f
        report.topSongs.take(5).forEachIndexed { idx, (track, plays) ->
            val line = "${idx + 1}. ${track.title} — ${track.artist}"
            canvas.drawText(ellipsize(line, rowBoldPaint, width - 290f), 118f, rowY, rowBoldPaint)
            canvas.drawText("${plays}x", width - 180f, rowY, labelPaint)
            rowY += 68f
        }
        if (report.topSongs.isEmpty()) {
            canvas.drawText("No song plays logged in this period yet", 118f, rowY, labelPaint)
        }

        // Top Artists & Vibe Card
        y += 526f
        drawCard(y, y + 480f)
        canvas.drawText("TOP ARTISTS", 118f, y + 66f, eyebrowPaint.apply { textSize = 26f })
        rowY = y + 136f
        report.topArtists.take(5).forEachIndexed { idx, (artist, plays) ->
            canvas.drawText(ellipsize("${idx + 1}. $artist", rowBoldPaint, width - 290f), 118f, rowY, rowBoldPaint)
            canvas.drawText("${plays}x", width - 180f, rowY, labelPaint)
            rowY += 68f
        }
        if (report.topArtists.isEmpty()) {
            canvas.drawText("Start listening to rank your top artists", 118f, rowY, labelPaint)
        }

        // Footer Archetype & Signature
        y += 548f
        canvas.drawText(
            ellipsize("Dominant Vibe: ${report.dominantStyle} • Listening Age ${report.listeningAge}", labelPaint, width - 144f),
            72f,
            y,
            labelPaint
        )
        canvas.drawText("utawave.music", 72f, height - 88f, eyebrowPaint.apply { textSize = 28f })

        return bitmap
    }

    suspend fun savePosterToGallery(
        context: Context,
        bitmap: Bitmap,
        fileName: String
    ): Boolean = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return@withContext false
        runCatching {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "$fileName.png")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/UTA-wave")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return@withContext false
            resolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            } ?: return@withContext false
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            true
        }.getOrDefault(false)
    }

    suspend fun sharePoster(
        context: Context,
        bitmap: Bitmap,
        report: WrappedReport
    ) = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "wrapped_posters").apply { mkdirs() }
        val file = File(dir, "uta_wrapped_${UUID.randomUUID()}.png")
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)

        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(
                Intent.EXTRA_TEXT,
                "My ${report.yearLabel} UTA-wave Wrapped — ${report.totalMinutes} mins • ${report.soundStatus.title}"
            )
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(shareIntent, "Share UTA-wave Wrapped").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }
}
