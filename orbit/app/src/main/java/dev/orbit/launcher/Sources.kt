package dev.orbit.launcher

import android.content.Context
import android.content.Intent
import android.media.tv.TvContract
import android.media.tv.TvInputInfo
import android.media.tv.TvInputManager
import android.os.Environment
import android.os.storage.StorageManager

/** A picture source: an HDMI/AV/antenna input, or a USB drive. */
data class Source(
    val id: String,          // TV input id, or "usb:<uuid>"
    val label: String,       // "HDMI 2", "AV", "USB: SanDisk"
    val kind: String,        // hdmi, av, tuner, usb
    val live: Boolean,       // something is plugged in / mounted
)

object Sources {

    /** All TV inputs plus mounted USB drives, live ones first. */
    fun list(ctx: Context): List<Source> {
        val out = mutableListOf<Source>()
        val tim = ctx.getSystemService(TvInputManager::class.java)
        tim?.tvInputList?.forEach { info ->
            if (info.isHidden(ctx)) return@forEach
            val kind = InputKind.of(info.type)
            if (kind == "other") return@forEach
            out += Source(
                id = info.id,
                label = info.loadCustomLabel(ctx)?.toString()
                    ?: if (kind == "tuner") "Antenna / Live TV"
                    else info.loadLabel(ctx).toString().replace(Regex("^HDMI(\\d)$"), "HDMI $1"),
                kind = kind,
                live = InputDetect.isLive(ctx, tim, info),
            )
        }
        out += usbDrives(ctx)
        return out.sortedWith(compareByDescending<Source> { it.live }.thenBy { order(it.kind) }.thenBy { it.label })
    }

    fun live(ctx: Context) = list(ctx).filter { it.live && it.kind != "tuner" }

    private fun order(kind: String) = listOf("hdmi", "usb", "av", "tuner").indexOf(kind)

    private fun usbDrives(ctx: Context): List<Source> {
        val sm = ctx.getSystemService(StorageManager::class.java)
        return sm.storageVolumes
            .filter { it.isRemovable && it.state == Environment.MEDIA_MOUNTED }
            .map { Source("usb:${it.uuid}", "USB: ${it.getDescription(ctx)}", "usb", true) }
    }

    /** Switch the TV to a source. Returns false if nothing can open it. */
    fun open(ctx: Context, s: Source): Boolean {
        val intent = when (s.kind) {
            "usb" -> usbBrowser(ctx) ?: return false
            "tuner" -> ctx.packageManager.getLeanbackLaunchIntentForPackage(LIVE_TV)
                ?: Intent(Intent.ACTION_VIEW, TvContract.buildChannelsUriForInput(s.id))
            else -> Intent(Intent.ACTION_VIEW, TvContract.buildChannelUriForPassthroughInput(s.id))
        }
        return try {
            ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
        } catch (e: Exception) {
            false
        }
    }

    /** First installed app that can browse a USB drive. */
    private fun usbBrowser(ctx: Context): Intent? {
        val pm = ctx.packageManager
        for (pkg in USB_APPS) {
            (pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg))?.let { return it }
        }
        return null
    }

    const val LIVE_TV = "com.android.tv"
    private val USB_APPS = listOf(
        "com.xiaomi.mitv.mediaexplorer",   // Mi media explorer (built in)
        "com.mitv.videoplayer",
        "com.mitv.gallery",
    )
}

/**
 * Is anything plugged into this input? The standard API reports "unknown" on this
 * TV's hardware layer, so this is filled in from the Amlogic library after probing.
 */
object InputDetect {
    // NOTE: Amlogic's TvControlManager / SystemControlManager must NOT be used: SELinux
    // blocks ordinary apps from the 'tvserver' and 'systemcontrol' daemons, and their
    // getInstance() retries forever (froze Orbit -> ANR). Detection is done by
    // InputScanner instead (tune each input in a hidden TvView, wait for video).

    /** Live state per input id from the last InputScanner run. */
    @Volatile var known: Map<String, Boolean> = emptyMap()
    @Volatile var lastScan = 0L   // SystemClock.elapsedRealtime() of the last scan

    /** True once a detector has produced real data. */
    val available get() = known.isNotEmpty()

    fun isLive(ctx: Context, tim: TvInputManager, info: TvInputInfo): Boolean {
        if (info.type == TvInputInfo.TYPE_TUNER) return true
        known[info.id]?.let { return it }
        return try {
            // Trust only an explicit DISCONNECTED/CONNECTED from hardware that reports it.
            tim.getInputState(info.id) == TvInputManager.INPUT_STATE_CONNECTED && reportsCableState
        } catch (t: Throwable) {
            false
        }
    }

    /** This TV's HAL reports cable_connection_status=0 (unknown) for every input. */
    private const val reportsCableState = false
}


object InputKind {
    fun of(t: Int) = when (t) {
        TvInputInfo.TYPE_HDMI -> "hdmi"
        TvInputInfo.TYPE_COMPOSITE, TvInputInfo.TYPE_SVIDEO, TvInputInfo.TYPE_COMPONENT, TvInputInfo.TYPE_SCART -> "av"
        TvInputInfo.TYPE_TUNER -> "tuner"
        else -> "other"
    }
}
