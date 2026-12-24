package dev.orbit.launcher

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.util.Log

/** Keeps the phone-remote web server running in the background. */
class RemoteService : Service() {

    private var server: RemoteServer? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Phone remote", NotificationManager.IMPORTANCE_MIN)
        )
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(getString(R.string.notification_title))
            .setOngoing(true)
            .build()
        startForeground(1, n)

        server = RemoteServer(applicationContext, Prefs.PORT).also {
            try {
                it.start()
            } catch (e: Exception) {
                Log.e("Orbit", "Remote server failed to start", e)
            }
        }
        // Connect the Orbit Agent (TV's own ADB). The first time this shows "Allow USB debugging?" on the TV.
        Agent.connectAsync(applicationContext, waitMs = 120_000)
        announce()
        Cast.start(applicationContext)   // screen sharing from the Orbit Remote phone app (port 8081)
    }

    private var nsdListener: android.net.nsd.NsdManager.RegistrationListener? = null

    /** Announces the remote on the Wi-Fi (mDNS "_orbit._tcp") so the Orbit Remote phone app finds the TV. */
    private fun announce() {
        val info = android.net.nsd.NsdServiceInfo().apply {
            serviceName = "Orbit TV (${android.os.Build.MODEL})"
            serviceType = "_orbit._tcp"
            port = Prefs.PORT
        }
        val l = object : android.net.nsd.NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: android.net.nsd.NsdServiceInfo) { Log.i("Orbit", "Announced as ${i.serviceName}") }
            override fun onRegistrationFailed(i: android.net.nsd.NsdServiceInfo, e: Int) { Log.w("Orbit", "Announce failed: $e") }
            override fun onServiceUnregistered(i: android.net.nsd.NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: android.net.nsd.NsdServiceInfo, e: Int) {}
        }
        try {
            getSystemService(android.net.nsd.NsdManager::class.java)
                .registerService(info, android.net.nsd.NsdManager.PROTOCOL_DNS_SD, l)
            nsdListener = l
        } catch (e: Exception) { Log.w("Orbit", "Announce failed", e) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY

    override fun onDestroy() {
        nsdListener?.let { try { getSystemService(android.net.nsd.NsdManager::class.java).unregisterService(it) } catch (_: Exception) {} }
        server?.stop()
        server = null
        Cast.stop()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL = "remote"

        /** Start or stop the service to match the user's setting. */
        fun syncWithPrefs(ctx: Context) {
            val i = Intent(ctx, RemoteService::class.java)
            if (Prefs(ctx).remoteEnabled) ctx.startForegroundService(i) else ctx.stopService(i)
        }
    }
}
