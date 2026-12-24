package dev.orbit.launcher

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ThumbnailUtils
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One file or folder shown in Orbit Files and the remote's file manager. */
data class FileItem(val file: File, val label: String = file.name) {
    val isDir get() = file.isDirectory
    val kind get() = Files.kind(file)
}

/**
 * File access for Orbit Files (TV) and the remote's file manager (phone/laptop).
 * Only paths under /storage (internal shared storage and USB drives) are allowed.
 */
object Files {
    val internal: File get() = Environment.getExternalStorageDirectory()

    fun receivedDir(): File =
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Orbit").apply { mkdirs() }

    /** Mounted USB drives / SD cards, e.g. /storage/1A2B-3C4D. */
    fun usbRoots(): List<File> =
        File("/storage").listFiles()?.filter {
            it.isDirectory && it.name != "emulated" && it.name != "self" && it.canRead()
        }?.sortedBy { it.name } ?: emptyList()

    fun roots(): List<FileItem> =
        listOf(FileItem(internal, "TV storage"), FileItem(receivedDir(), "Received files")) +
            usbRoots().map { FileItem(it, "USB drive (${it.name})") }

    /** Returns the file only if it is inside an allowed root (no ../ tricks). */
    fun resolve(path: String): File? {
        if (path.isBlank()) return null
        val f = File(path).canonicalFile
        val allowed = listOf(internal.canonicalFile) + usbRoots().map { it.canonicalFile }
        return if (allowed.any { f == it || f.path.startsWith(it.path + "/") }) f else null
    }

    fun list(dir: File, showHidden: Boolean = false): List<FileItem> =
        (dir.listFiles() ?: emptyArray())
            .filter { showHidden || !it.name.startsWith(".") }
            .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
            .map { FileItem(it) }

    fun kind(f: File): String {
        if (f.isDirectory) return "folder"
        val ext = f.extension.lowercase()
        if (ext == "apk") return "apk"
        val mime = mime(f)
        return when {
            mime.startsWith("image/") -> "image"
            mime.startsWith("video/") -> "video"
            mime.startsWith("audio/") -> "audio"
            mime.startsWith("text/") || ext in setOf("pdf", "json", "xml", "log") -> "doc"
            else -> "file"
        }
    }

    fun mime(f: File): String {
        val ext = f.extension.lowercase()
        if (ext == "apk") return "application/vnd.android.package-archive"
        if (ext == "mkv") return "video/x-matroska"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    fun toJson(items: List<FileItem>): JSONArray {
        val arr = JSONArray()
        for (i in items) {
            arr.put(JSONObject()
                .put("name", i.label)
                .put("path", i.file.path)
                .put("dir", i.isDir)
                .put("kind", i.kind)
                .put("size", if (i.isDir) 0 else i.file.length())
                .put("modified", i.file.lastModified())
                .put("writable", i.file.canWrite()))
        }
        return arr
    }

    /** Photos / videos / music from Android's media index (internal storage and USB). */
    fun media(ctx: Context, kind: String, limit: Int = 600): List<FileItem> {
        val uri = when (kind) {
            "image" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            "video" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            else -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }
        val out = ArrayList<FileItem>()
        try {
            ctx.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null,
                MediaStore.MediaColumns.DATE_MODIFIED + " DESC")?.use { c ->
                while (c.moveToNext() && out.size < limit) {
                    val p = c.getString(0) ?: continue
                    val f = File(p)
                    if (f.exists()) out += FileItem(f)
                }
            }
        } catch (_: Exception) {}
        return out
    }

    /** Small preview picture for images and videos, or null. */
    fun thumbnail(f: File, size: Int): Bitmap? = try {
        when (kind(f)) {
            "image" -> {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(f.path, o)
                var s = 1
                while (o.outWidth / (s * 2) >= size && o.outHeight / (s * 2) >= size) s *= 2
                BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply {
                    inSampleSize = s; inPreferredConfig = Bitmap.Config.RGB_565
                })?.let { ThumbnailUtils.extractThumbnail(it, size, size * 3 / 4, ThumbnailUtils.OPTIONS_RECYCLE_INPUT) }
            }
            "video" -> ThumbnailUtils.createVideoThumbnail(f.path, MediaStore.Video.Thumbnails.MINI_KIND)
                ?.let { ThumbnailUtils.extractThumbnail(it, size, size * 3 / 4, ThumbnailUtils.OPTIONS_RECYCLE_INPUT) }
            else -> null
        }
    } catch (_: Throwable) { null }

    /** Opens a file on the TV: photos and videos in Orbit, APKs in the installer, others in any app. */
    fun open(ctx: Context, f: File, siblings: List<File> = emptyList()): Boolean {
        val k = kind(f)
        val intent = when (k) {
            "image" -> Intent(ctx, ViewerActivity::class.java)
                .putExtra("path", f.path)
                .putExtra("list", siblings.filter { kind(it) == "image" }.map { it.path }.toTypedArray())
            "video", "audio" -> Intent(ctx, PlayerActivity::class.java).putExtra("path", f.path)
            else -> Intent(Intent.ACTION_VIEW)
                .setDataAndType(FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f), mime(f))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return try {
            ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
        } catch (_: Exception) { false }
    }

    fun sizeText(bytes: Long): String = when {
        bytes >= 1L shl 30 -> "%.1f GB".format(bytes / 1073741824.0)
        bytes >= 1L shl 20 -> "%.1f MB".format(bytes / 1048576.0)
        bytes >= 1L shl 10 -> "${bytes / 1024} KB"
        else -> "$bytes B"
    }
}
