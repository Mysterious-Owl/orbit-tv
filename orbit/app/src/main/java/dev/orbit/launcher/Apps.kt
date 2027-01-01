package dev.orbit.launcher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import java.net.Inet4Address
import java.net.NetworkInterface

/** One launchable app. Apps are identified by package name everywhere in Orbit. */
data class AppEntry(
    val label: String,
    val pkg: String,
    val activity: String,
    val icon: Drawable?,      // null when loaded without icons
    val isSystem: Boolean,
    val owner: String = pkg,  // real package that holds [activity] (differs only for Orbit Browser)
)

object Apps {
    /**
     * Every launchable app: TV apps (LEANBACK_LAUNCHER) first, then phone apps
     * (LAUNCHER) such as sideloaded Firefox, which the stock TV home hides.
     */
    fun load(ctx: Context, icons: Boolean = true): List<AppEntry> {
        val pm = ctx.packageManager
        val byPkg = LinkedHashMap<String, AppEntry>()
        for (category in listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)) {
            val query = Intent(Intent.ACTION_MAIN).addCategory(category)
            for (ri in pm.queryIntentActivities(query, 0)) {
                val ai = ri.activityInfo
                if (ai.packageName == ctx.packageName || byPkg.containsKey(ai.packageName)) continue
                byPkg[ai.packageName] = AppEntry(
                    // The "YouTube" tile is the browser version (ad-free); the real app is labelled apart.
                    label = if (ai.packageName == YT_APP) "YouTube app" else ri.loadLabel(pm).toString(),
                    pkg = ai.packageName,
                    activity = ai.name,
                    icon = if (icons) ri.loadIcon(pm) else null,
                    isSystem = (ai.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                )
            }
        }
        // Orbit's own apps (not separate packages).
        for ((id, label, cls) in listOf(
            Triple(BrowserLink.APP_ID, ctx.getString(R.string.browser_name), BrowserActivity::class.java),
            Triple(FILES_ID, ctx.getString(R.string.files_name), FilesActivity::class.java),
            Triple(YT_ID, "YouTube", BrowserActivity::class.java),
        )) {
            byPkg[id] = AppEntry(
                label = label,
                pkg = id,
                activity = cls.name,
                icon = if (icons) ctx.getDrawable(iconFor(id)) else null,
                isSystem = true,
                owner = ctx.packageName,
            )
        }
        return byPkg.values.sortedBy { it.label.lowercase() }
    }

    const val FILES_ID = "dev.orbit.launcher.files"
    /** "YouTube": YouTube's TV layout in Orbit Browser, with ad blocking. */
    const val YT_ID = "dev.orbit.launcher.youtube"
    const val YT_URL = "https://www.youtube.com/tv"
    /** The real YouTube app, shown as "YouTube app". */
    const val YT_APP = "com.google.android.youtube.tv"

    fun isOwn(id: String) = id == BrowserLink.APP_ID || id == FILES_ID || id == YT_ID

    /** Name of one installed app, or null when it is not on the TV. */
    fun label(ctx: Context, pkg: String): String? = when (pkg) {
        BrowserLink.APP_ID -> ctx.getString(R.string.browser_name)
        FILES_ID -> ctx.getString(R.string.files_name)
        YT_ID -> "YouTube"
        YT_APP -> "YouTube app"
        else -> try {
            ctx.packageManager.run { getApplicationLabel(getApplicationInfo(pkg, 0)).toString() }
        } catch (e: android.content.pm.PackageManager.NameNotFoundException) {
            null
        }
    }

    fun iconFor(id: String) = when (id) {
        FILES_ID -> R.drawable.ic_files
        YT_ID -> R.drawable.ic_youtube_web
        else -> R.drawable.ic_browser
    }

    fun launchIntent(app: AppEntry): Intent =
        Intent(Intent.ACTION_MAIN)
            .setComponent(ComponentName(app.owner, app.activity))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            // Not for Orbit's own screens: Files opens in the home screen's task, and resetting that one closes it again.
            .also { if (!isOwn(app.pkg)) it.addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED) }
            .also { if (app.pkg == YT_ID) it.data = android.net.Uri.parse(YT_URL) }

    /** Launch by package name (used by the phone remote). */
    fun launch(ctx: Context, pkg: String): Boolean {
        val app = load(ctx, icons = false).firstOrNull { it.pkg == pkg } ?: return false
        ctx.startActivity(launchIntent(app))
        return true
    }

    fun iconBitmap(d: Drawable, size: Int): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        d.setBounds(0, 0, size, size)
        d.draw(c)
        return bmp
    }
}

/** Small settings store. */
class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("orbit", Context.MODE_PRIVATE)

    var favourites: List<String>
        get() {
            val saved = sp.getString("favourites", null)?.split(",")?.filter { it.isNotBlank() }
                ?: return DEFAULT_FAVOURITES
            var list = saved.map { if (it in OLD_BROWSERS) BrowserLink.APP_ID else it }.distinct()
            if (!sp.getBoolean("filesFav", false)) {   // v0.3: add Files once
                if (Apps.FILES_ID !in list) list = list + Apps.FILES_ID
                sp.edit().putBoolean("filesFav", true).putString("favourites", list.joinToString(",")).apply()
            }
            if (!sp.getBoolean("ytFav", false)) {
                // 21 Dec: "YouTube" (browser) takes the YouTube app's place; the app moves to the end.
                val m = list.toMutableList()
                val at = m.indexOf(Apps.YT_APP).takeIf { it >= 0 } ?: 0
                m.remove(Apps.YT_APP); m.remove(Apps.YT_ID)
                m.add(at.coerceAtMost(m.size), Apps.YT_ID)
                m.add(Apps.YT_APP)
                list = m
                sp.edit().putBoolean("ytFav", true).putString("favourites", list.joinToString(",")).apply()
            }
            return list
        }
        set(v) = sp.edit().putString("favourites", v.joinToString(",")).apply()

    var hidden: Set<String>
        get() {
            // v0.3: Orbit Files replaces both Gallery apps, so hide them once (can be un-hidden in Settings).
            if (!sp.getBoolean("galleriesHidden", false)) {
                val h = (sp.getStringSet("hidden", emptySet())!! + GALLERIES)
                sp.edit().putStringSet("hidden", h).putBoolean("galleriesHidden", true).apply()
                return h
            }
            return sp.getStringSet("hidden", emptySet())!!.toSet()
        }
        set(v) = sp.edit().putStringSet("hidden", v).apply()

    var use24h: Boolean
        get() = sp.getBoolean("use24h", false)
        set(v) = sp.edit().putBoolean("use24h", v).apply()

    /** Show Orbit after power-on instead of the Live TV screen Xiaomi opens. */
    var bootToOrbit: Boolean
        get() = sp.getBoolean("bootToOrbit", true)
        set(v) = sp.edit().putBoolean("bootToOrbit", v).apply()

    /** Links sent from the phone (including YouTube links) open in Orbit Browser. */
    var linksInBrowser: Boolean
        get() = sp.getBoolean("linksInBrowser", true)
        set(v) = sp.edit().putBoolean("linksInBrowser", v).apply()

    var remoteEnabled: Boolean
        get() = sp.getBoolean("remoteEnabled", true)
        set(v) = sp.edit().putBoolean("remoteEnabled", v).apply()

    /** Web browsers may be a remote too. Their connection is not encrypted. */
    var browsersAllowed: Boolean
        get() = sp.getBoolean("browsersAllowed", true)
        set(v) = sp.edit().putBoolean("browsersAllowed", v).apply()

    /** The paired phones, as [PhoneAuth] writes them (names and hashes, no tokens). */
    var phones: String?
        get() = sp.getString("phones", null)
        set(v) = sp.edit().putString("phones", v).remove("pin").remove("pairKey").apply()   // pin, pairKey: before each phone had its own token

    companion object {
        val DEFAULT_FAVOURITES = listOf(
            Apps.YT_ID,
            BrowserLink.APP_ID,
            Apps.FILES_ID,
            "com.android.tv",
            Apps.YT_APP,
        )
        private val OLD_BROWSERS = setOf("org.mozilla.firefox", "org.mozilla.fennec_fdroid")
        private val GALLERIES = setOf("com.mitv.gallery", "com.android.gallery3d")
        const val PORT = 8080       // plain: web browsers, and finding the TV
        const val TLS_PORT = 8443   // encrypted: the phone app
    }
}

/** The one [PhoneAuth] of this TV, shared by the pairing screen, Settings, the web server and screen sharing. */
object Phones {
    @Volatile private var auth: PhoneAuth? = null

    fun auth(ctx: Context): PhoneAuth = auth ?: synchronized(this) {
        auth ?: Prefs(ctx.applicationContext).let { p ->
            PhoneAuth({ p.phones }, { p.phones = it }, android.os.SystemClock::elapsedRealtime)
        }.also { auth = it }
    }
}

object Net {
    /** The TV's LAN IPv4 address (Wi-Fi or Ethernet), or null when offline. */
    fun localIp(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress }
            ?.hostAddress
    } catch (e: Exception) {
        null
    }

    /** The remote page. With a [code], as in the QR code: after the #, so the browser doesn't send it along with the page request. */
    fun remoteUrl(code: String?): String? {
        val ip = localIp() ?: return null
        return "http://$ip:${Prefs.PORT}/" + if (code != null) "#k=$code" else ""
    }
}
