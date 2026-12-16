package com.efira.app.ui.shot

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import java.io.File
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Saves the app's own screenshots to Pictures › Efira. Android 10+ lets the app write, change and delete its own
 * pictures there without a permission; Android 9 needs storage access first ([canSave]). All calls run off the main
 * thread.
 */
internal object ShotStore {
    const val FOLDER = "Efira"

    /** A gallery picture: its URI, and on Android 9 its file. */
    class Item(val uri: Uri, val file: File?)

    fun canSave(context: Context): Boolean =
        Build.VERSION.SDK_INT >= 29 || ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    /** Saves [png] to Pictures › Efira as "[name].png", taken [at]. */
    suspend fun insert(context: Context, name: String, png: ByteArray, at: Long): Item {
        if (Build.VERSION.SDK_INT >= 29) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "$name.png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/" + FOLDER)
                put(MediaStore.Images.Media.DATE_TAKEN, at)
                // Hidden from the gallery until fully written.
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
                ?: error("the gallery took no picture")
            try {
                resolver.openOutputStream(uri, "w")?.use { it.write(png) } ?: error("the gallery gave nowhere to write")
                resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            } catch (failure: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw failure
            }
            return Item(uri, null)
        }
        @Suppress("DEPRECATION")
        val folder = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), FOLDER)
        if (!folder.isDirectory && !folder.mkdirs()) error("no folder ${folder.path}")
        val file = File(folder, "$name.png")
        file.writeBytes(png)
        return Item(scan(context, file) ?: Uri.fromFile(file), file)
    }

    /** Rewrites the picture (caption turned on or off). */
    suspend fun rewrite(context: Context, item: Item, png: ByteArray) {
        if (item.file != null) {
            item.file.writeBytes(png)
            scan(context, item.file)
            return
        }
        context.contentResolver.openOutputStream(item.uri, "wt")?.use { it.write(png) } ?: error("the gallery gave nowhere to write")
    }

    fun delete(context: Context, item: Item) {
        runCatching { context.contentResolver.delete(item.uri, null, null) }
        item.file?.delete()
    }

    /** Android 9: tells the media scanner about the file and returns its URI. */
    private suspend fun scan(context: Context, file: File): Uri? = suspendCancellableCoroutine { going ->
        MediaScannerConnection.scanFile(context, arrayOf(file.path), arrayOf("image/png")) { _, uri -> if (going.isActive) going.resume(uri) }
    }
}
