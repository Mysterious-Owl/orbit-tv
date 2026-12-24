package dev.orbit.remote

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Finds Orbit TVs on the Wi-Fi (the TV announces "_orbit._tcp"; as a fallback
 * every address on the network is tried) and pairs with the PIN shown on the TV.
 * If a TV is already paired and answers, the remote opens straight away.
 */
class ConnectActivity : Activity() {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private lateinit var spinner: ProgressBar
    private val found = LinkedHashMap<String, TvAddress>()
    private var nsd: NsdManager? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private var multicast: WifiManager.MulticastLock? = null
    private var dp = 1f
    private var scanning = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dp = resources.displayMetrics.density
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((22 * dp).toInt(), (36 * dp).toInt(), (22 * dp).toInt(), (22 * dp).toInt())
        }
        root.addView(text("Orbit Remote", 26f, R.color.text))
        root.addView(text("Phone and TV must be on the same Wi-Fi.", 14f, R.color.dim).apply {
            setPadding(0, (6 * dp).toInt(), 0, (18 * dp).toInt())
        })
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        spinner = ProgressBar(this).apply { isIndeterminate = true }
        status = text("Looking for your TV...", 15f, R.color.dim).apply { setPadding((10 * dp).toInt(), 0, 0, 0) }
        row.addView(spinner, LinearLayout.LayoutParams((24 * dp).toInt(), (24 * dp).toInt()))
        row.addView(status)
        root.addView(row)
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (16 * dp).toInt(), 0, (8 * dp).toInt())
        }
        root.addView(list)
        root.addView(button("Search again", false) { scan() })
        root.addView(button("Enter the TV's address", false) { manual() })
        root.addView(text("\nOn the TV: Orbit home \u2192 Connect phone shows the address and PIN.", 13f, R.color.dim))
        setContentView(ScrollView(this).apply { addView(root) })

        val saved = TvStore.current(this)
        val pin = TvStore.pin(this)
        if (saved != null && pin != null && !intent.getBooleanExtra("choose", false)) {
            status.text = "Connecting to ${saved.name}..."
            Thread {
                val code = TvApi.checkPin(saved, pin)
                main.post {
                    when (code) {
                        200 -> openRemote()
                        401 -> { status.text = "The PIN changed on the TV. Choose the TV again."; scan() }
                        else -> { status.text = "${saved.name} is not answering. Is it on?"; scan() }
                    }
                }
            }.start()
        } else {
            scan()
        }
    }

    override fun onDestroy() {
        stopDiscovery()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ discovery

    private fun scan() {
        if (scanning) return
        scanning = true
        spinner.visibility = View.VISIBLE
        if (found.isEmpty()) status.text = "Looking for your TV..."
        startDiscovery()
        // Fallback: try every address on this network (takes a few seconds).
        Thread {
            val ip = TvApi.phoneIp(this)
            if (ip != null) {
                val prefix = ip.substringBeforeLast('.')
                val pool = Executors.newFixedThreadPool(48)
                val left = AtomicInteger(254)
                for (i in 1..254) {
                    val host = "$prefix.$i"
                    pool.execute {
                        TvApi.ping(host)?.let { name -> main.post { add(TvAddress(name, host)) } }
                        left.decrementAndGet()
                    }
                }
                pool.shutdown()
                pool.awaitTermination(20, java.util.concurrent.TimeUnit.SECONDS)
            }
            main.post {
                scanning = false
                spinner.visibility = View.INVISIBLE
                status.text = when {
                    ip == null -> "Not on Wi-Fi. Connect the phone to the TV's Wi-Fi."
                    found.isEmpty() -> "No TV found. Is Orbit's phone remote on? You can also enter the address."
                    else -> "Choose your TV:"
                }
            }
        }.start()
    }

    private fun startDiscovery() {
        stopDiscovery()
        try {
            multicast = getSystemService(WifiManager::class.java)?.createMulticastLock("orbit")?.apply {
                setReferenceCounted(false); acquire()
            }
            val m = getSystemService(NsdManager::class.java)
            val l = object : NsdManager.DiscoveryListener {
                override fun onServiceFound(s: NsdServiceInfo) {
                    @Suppress("DEPRECATION")
                    m.resolveService(s, object : NsdManager.ResolveListener {
                        override fun onServiceResolved(r: NsdServiceInfo) {
                            @Suppress("DEPRECATION")
                            val host = r.host?.hostAddress ?: return
                            if (host.contains(':')) return   // IPv6 link-local: use the IPv4 scan result instead
                            main.post { add(TvAddress(r.serviceName, host, r.port)) }
                        }
                        override fun onResolveFailed(s: NsdServiceInfo, e: Int) {}
                    })
                }
                override fun onServiceLost(s: NsdServiceInfo) {}
                override fun onDiscoveryStarted(t: String) {}
                override fun onDiscoveryStopped(t: String) {}
                override fun onStartDiscoveryFailed(t: String, e: Int) {}
                override fun onStopDiscoveryFailed(t: String, e: Int) {}
            }
            m.discoverServices("_orbit._tcp", NsdManager.PROTOCOL_DNS_SD, l)
            nsd = m; discovery = l
        } catch (_: Exception) {}
    }

    private fun stopDiscovery() {
        try { discovery?.let { nsd?.stopServiceDiscovery(it) } } catch (_: Exception) {}
        discovery = null
        try { multicast?.release() } catch (_: Exception) {}
        multicast = null
    }

    private fun add(tv: TvAddress) {
        if (found.containsKey(tv.host)) return
        found[tv.host] = tv
        status.text = "Choose your TV:"
        list.addView(button("\uD83D\uDCFA  ${tv.name}\n${tv.host}", true) { choose(tv) })
    }

    // ------------------------------------------------------------------ pairing

    private fun choose(tv: TvAddress) {
        val known = TvStore.pinFor(this, tv.host)
        if (known != null) {
            verify(tv, known, askOnFail = true)
        } else askPin(tv, null)
    }

    private fun askPin(tv: TvAddress, error: String?) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "6-digit PIN"
            textSize = 22f
            gravity = Gravity.CENTER
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((24 * dp).toInt(), (8 * dp).toInt(), (24 * dp).toInt(), 0)
            if (error != null) addView(text(error, 14f, R.color.dim))
            addView(input)
        }
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("PIN for ${tv.name}")
            .setMessage("Shown on the TV: Orbit home \u2192 Connect phone (or Orbit Settings).")
            .setView(box)
            .setPositiveButton("Connect") { _, _ -> verify(tv, input.text.toString().trim(), askOnFail = true) }
            .setNegativeButton("Cancel", null)
            .show()
        input.requestFocus()
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    }

    private fun verify(tv: TvAddress, pin: String, askOnFail: Boolean) {
        status.text = "Connecting to ${tv.name}..."
        Thread {
            val code = TvApi.checkPin(tv, pin)
            main.post {
                when (code) {
                    200 -> { TvStore.save(this, tv, pin); openRemote() }
                    401 -> if (askOnFail) askPin(tv, "Wrong PIN, try again.")
                    429 -> status.text = "Too many wrong PINs. Wait a minute."
                    else -> status.text = "${tv.name} is not answering."
                }
            }
        }.start()
    }

    private fun manual() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            hint = "e.g. 192.168.1.50"
        }
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("TV address")
            .setView(LinearLayout(this).apply {
                setPadding((24 * dp).toInt(), 0, (24 * dp).toInt(), 0); addView(input, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            })
            .setPositiveButton("Next") { _, _ ->
                val raw = input.text.toString().trim().removePrefix("http://").substringBefore('/')
                val host = raw.substringBefore(':')
                val port = raw.substringAfter(':', "8080").toIntOrNull() ?: 8080
                if (host.isEmpty()) return@setPositiveButton
                status.text = "Checking $host..."
                Thread {
                    val name = TvApi.ping(host, port, 2000)
                    main.post {
                        if (name == null) status.text = "No Orbit TV at $host"
                        else { add(TvAddress(name, host, port)); choose(TvAddress(name, host, port)) }
                    }
                }.start()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun openRemote() {
        stopDiscovery()
        startActivity(Intent(this, RemoteActivity::class.java))
        finish()
    }

    // ------------------------------------------------------------------ views

    private fun text(s: String, size: Float, color: Int) = TextView(this).apply {
        text = s; textSize = size; setTextColor(getColor(color))
    }

    private fun button(label: String, primary: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 16f
        setTextColor(getColor(if (primary) R.color.text else R.color.accent))
        background = GradientDrawable().apply {
            cornerRadius = 14 * dp
            setColor(getColor(R.color.card))
        }
        setPadding((16 * dp).toInt(), (14 * dp).toInt(), (16 * dp).toInt(), (14 * dp).toInt())
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = (10 * dp).toInt()
        }
    }

    companion object {
        fun choose(ctx: Context) =
            ctx.startActivity(Intent(ctx, ConnectActivity::class.java).putExtra("choose", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
