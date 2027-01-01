package dev.orbit.remote

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import android.widget.Toast
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.Executors

/**
 * Saves files from the TV in the phone's Download folder, one after the other. Android's own download manager
 * can't do this: it doesn't know the TV's certificate. A service, so that big files go on in the background.
 */
class DownloadService : Service() {

    companion object {
        private const val CHANNEL = "download"
        private const val ID = 12

        /** [path] is the link with the one-time ticket that the page got from the TV. */
        fun start(ctx: Context, path: String, name: String, mime: String?) {
            ctx.startForegroundService(Intent(ctx, DownloadService::class.java)
                .putExtra("path", path).putExtra("name", name).putExtra("mime", mime))
        }
    }

    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = notification("Starting...", -1)
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(ID, n)
        val path = intent?.getStringExtra("path")
        val name = intent?.getStringExtra("name") ?: "file"
        if (path == null) stopSelf(startId)
        else worker.execute {
            val error = TvApi.download(this, path) { data, size -> save(name, intent.getStringExtra("mime"), data, size) }
            main.post { Toast.makeText(this, error ?: "Saved in Downloads: $name", Toast.LENGTH_LONG).show() }
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    /** Android 15 stops long transfers after some hours. */
    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun save(name: String, mime: String?, data: InputStream, size: Long) {
        if (Build.VERSION.SDK_INT < 29) {
            // Android 8 and 9 want a permission for the shared folder; the app's own folder needs none.
            val dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: throw IOException("No storage")
            val f = File(dir, name)
            try { f.outputStream().use { copy(name, data, it, size) } } catch (e: IOException) { f.delete(); throw e }
            return
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime ?: "application/octet-stream")
            put(MediaStore.MediaColumns.IS_PENDING, 1)   // other apps see it only when it is whole
        }
        val uri: Uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException("No storage")
        try {
            (contentResolver.openOutputStream(uri) ?: throw IOException("No storage")).use { copy(name, data, it, size) }
            contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            contentResolver.delete(uri, null, null)
            throw e
        }
    }

    private fun copy(name: String, from: InputStream, to: java.io.OutputStream, size: Long) {
        val nm = getSystemService(NotificationManager::class.java)
        val buf = ByteArray(64 * 1024)
        var done = 0L
        var shown = 0L
        while (true) {
            val n = from.read(buf)
            if (n < 0) break
            to.write(buf, 0, n)
            done += n
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - shown > 1000) { shown = now; nm.notify(ID, notification(name, if (size > 0) (done * 100 / size).toInt() else -1)) }
        }
        if (size >= 0 && done != size) throw IOException("The connection broke off")
    }

    private fun notification(text: String, percent: Int): Notification {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Downloads from the TV", NotificationManager.IMPORTANCE_LOW))
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("Downloading from the TV").setContentText(text)
            .setProgress(100, percent.coerceAtLeast(0), percent < 0).setOngoing(true).build()
    }
}
