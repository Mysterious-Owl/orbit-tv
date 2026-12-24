package dev.orbit.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Orbit Browser runs in its own process (":browser") so that closing it frees
 * all of its memory. The home screen and the phone-remote server live in the
 * main process and talk to the browser with broadcasts that only Orbit itself
 * can send or receive (signature permission).
 */
object BrowserLink {
    const val PERMISSION = "dev.orbit.launcher.permission.INTERNAL"
    const val ACTION_CMD = "dev.orbit.launcher.BROWSER_CMD"
    const val ACTION_STATE = "dev.orbit.launcher.BROWSER_STATE"

    /** Id used for the browser in favourites and the app list (it is not a real package). */
    const val APP_ID = "dev.orbit.launcher.browser"

    /** True while the browser is on screen. Kept in the main process. */
    @Volatile var visible = false

    fun send(ctx: Context, cmd: String, extras: Intent.() -> Unit = {}) {
        val i = Intent(ACTION_CMD).setPackage(ctx.packageName).putExtra("cmd", cmd)
        i.extras()
        ctx.sendBroadcast(i, PERMISSION)
    }

    fun open(ctx: Context, url: String?) {
        val i = Intent(ctx, BrowserActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (url != null) i.data = android.net.Uri.parse(url)
        ctx.startActivity(i)
    }

    /** Turns what the user typed into a web address (or a search). */
    fun fixUrl(raw: String): String {
        val t = raw.trim()
        return when {
            t.isEmpty() -> ""
            t.contains("://") || t.startsWith("about:") -> t
            t.contains(' ') || !t.contains('.') -> "https://www.google.com/search?q=" + android.net.Uri.encode(t)
            else -> "https://$t"
        }
    }
}

/** Main process: remembers whether the browser is on screen. */
class BrowserStateReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        BrowserLink.visible = i.getBooleanExtra("visible", false)
    }
}
