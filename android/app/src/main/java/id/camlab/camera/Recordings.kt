package id.camlab.camera

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Finished recordings. Android 10+: Movies/CamLab, visible in the gallery. Android 9: the app's own folder. */
object Recordings {
    class Item(val id: String, val name: String, val timeMs: Long, val durationMs: Long, val size: Long, val uri: Uri?)

    /** A file being written; hidden from the gallery until [finish]. */
    class Pending(val name: String, val fd: ParcelFileDescriptor, private val done: (Boolean) -> Unit) {
        fun finish(ok: Boolean) { fd.close(); done(ok) }
    }

    private const val FOLDER = "Movies/CamLab"
    private val media get() = Build.VERSION.SDK_INT >= 29

    private fun folder(c: Context) = File(c.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "CamLab").apply { mkdirs() }

    fun freeBytes(c: Context): Long = StatFs((c.getExternalFilesDir(null) ?: c.filesDir).path).availableBytes

    fun create(c: Context): Pending {
        val name = "CamLab_${SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())}.mp4"
        return if (media) createMedia(c, name) else {
            val part = File(folder(c), "$name.part")
            Pending(name, ParcelFileDescriptor.open(part, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE)) { ok ->
                if (ok) part.renameTo(File(folder(c), name)) else part.delete()
            }
        }
    }

    @RequiresApi(29)
    private fun createMedia(c: Context, name: String): Pending {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, FOLDER)
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val r = c.contentResolver
        val uri = r.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: throw IllegalStateException("tidak bisa membuat file")
        val fd = try { r.openFileDescriptor(uri, "rw") } catch (e: Exception) { r.delete(uri, null, null); throw e }
            ?: throw IllegalStateException("tidak bisa membuka file")
        return Pending(name, fd) { ok ->
            if (ok) r.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null) else r.delete(uri, null, null)
        }
    }

    /** Newest first. Without a storage permission Android only returns files this app made. */
    fun list(c: Context, max: Int = 100): List<Item> {
        if (!media) return folder(c).listFiles { f -> f.name.endsWith(".mp4") }.orEmpty().sortedByDescending { it.name }.take(max)
            .map { Item(it.nameWithoutExtension, it.name, it.lastModified(), 0, it.length(), null) }
        return listMedia(c, max)
    }

    @RequiresApi(29)
    private fun listMedia(c: Context, max: Int): List<Item> {
        val m = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val columns = arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.DATE_ADDED,
            MediaStore.Video.Media.DURATION, MediaStore.Video.Media.SIZE)
        val out = mutableListOf<Item>()
        c.contentResolver.query(m, columns, "${MediaStore.Video.Media.RELATIVE_PATH} = ? AND ${MediaStore.Video.Media.IS_PENDING} = 0",
            arrayOf("$FOLDER/"), "${MediaStore.Video.Media.DATE_ADDED} DESC")?.use {
            while (it.moveToNext() && out.size < max) {
                val id = it.getLong(0)
                out += Item("$id", it.getString(1), it.getLong(2) * 1000, it.getLong(3), it.getLong(4), ContentUris.withAppendedId(m, id))
            }
        }
        return out
    }

    /** Only ids from [list] can be opened, so a request can never reach another file. */
    fun open(c: Context, id: String): ParcelFileDescriptor? {
        val item = list(c, Int.MAX_VALUE).firstOrNull { it.id == id } ?: return null
        return if (item.uri != null) c.contentResolver.openFileDescriptor(item.uri, "r")
        else ParcelFileDescriptor.open(File(folder(c), item.name), ParcelFileDescriptor.MODE_READ_ONLY)
    }
}
