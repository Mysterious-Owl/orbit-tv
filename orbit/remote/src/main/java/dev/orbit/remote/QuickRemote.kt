package dev.orbit.remote

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.widget.Toast

/**
 * Notification remote: Vol−, Play/Pause, Vol+, Back, Home from the notification
 * shade or lock screen, without opening the app.
 */
object QuickRemote {
    private const val CHANNEL = "quick"
    private const val ID = 7

    private val KEYS = listOf(
        "voldown" to "Vol \u2212", "playpause" to "\u23EF", "volup" to "Vol +", "back" to "Back", "home" to "Home",
    )

    fun enabled(ctx: Context) = ctx.getSharedPreferences("tv", Context.MODE_PRIVATE).getBoolean("quick", true)

    fun setEnabled(ctx: Context, on: Boolean) {
        ctx.getSharedPreferences("tv", Context.MODE_PRIVATE).edit().putBoolean("quick", on).apply()
        if (on) show(ctx) else hide(ctx)
    }

    fun show(ctx: Context) {
        val tv = TvStore.current(ctx) ?: return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "TV remote", NotificationManager.IMPORTANCE_LOW).apply {
            setShowBadge(false)
        })
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, RemoteActivity::class.java), flags)
        val b = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(tv.name)
            .setContentText("Remote: volume, play/pause, back, home")
            .setContentIntent(open)
            .setOngoing(true)
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setStyle(Notification.MediaStyle().setShowActionsInCompactView(0, 1, 2))
        KEYS.forEachIndexed { i, (key, label) ->
            val pi = PendingIntent.getBroadcast(ctx, 100 + i,
                Intent(ctx, QuickRemoteReceiver::class.java).putExtra("key", key), flags)
            b.addAction(Notification.Action.Builder(Icon.createWithResource(ctx, R.drawable.ic_notify), label, pi).build())
        }
        try { nm.notify(ID, b.build()) } catch (_: SecurityException) {}
    }

    fun hide(ctx: Context) = ctx.getSystemService(NotificationManager::class.java).cancel(ID)
}

class QuickRemoteReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val key = intent.getStringExtra("key") ?: return
        val done = goAsync()
        val app = ctx.applicationContext
        Thread {
            val err = TvApi.post(app, "/api/key?key=$key")
            if (err != null) android.os.Handler(android.os.Looper.getMainLooper()).post {
                Toast.makeText(app, err, Toast.LENGTH_SHORT).show()
            }
            done.finish()
        }.start()
    }
}
