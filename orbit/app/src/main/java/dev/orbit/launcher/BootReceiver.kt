package dev.orbit.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper

/**
 * Starts the phone remote after the TV boots or Orbit is updated.
 * After a real boot it also brings Orbit to the front, because the Xiaomi
 * system opens Live TV on power-on (can be turned off in Orbit settings).
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        RemoteService.syncWithPrefs(context)
        if (intent.action != Intent.ACTION_BOOT_COMPLETED || !Prefs(context).bootToOrbit) return

        val pending = goAsync()
        val app = context.applicationContext
        Handler(Looper.getMainLooper()).postDelayed({
            try {
                app.startActivity(
                    Intent(app, HomeActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                )
            } finally {
                pending.finish()
            }
        }, 3000)
    }
}
