package com.uta.wave.auto

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.ParcelFileDescriptor
import com.uta.wave.player.AppLogger
import java.io.FileNotFoundException

/**
 * Read-only ContentProvider serving HMAC-signed cached covers to Android Auto & Automotive OS.
 */
class AutoArtworkProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Artwork is read-only")
        val ctx = context ?: throw FileNotFoundException(uri.toString())
        val url = AutoArtwork.originalUrl(ctx, uri)
        if (url == null) {
            val caller = ctx.packageManager?.getNameForUid(Binder.getCallingUid())
            AppLogger.w("AutoArtworkProvider: Rejected unsigned artwork request from $caller")
            throw FileNotFoundException("Unknown artwork")
        }
        val file = AutoArtwork.artworkFile(ctx, url)
            ?: throw FileNotFoundException("Artwork unavailable")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String = "image/jpeg"

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0
}
