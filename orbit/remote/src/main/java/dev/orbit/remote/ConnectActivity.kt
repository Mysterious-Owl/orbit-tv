package dev.orbit.remote

import dev.orbit.shared.Updates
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
import android.provider.MediaStore
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Finds Orbit TVs on the Wi-Fi (the TV announces "_orbit._tcp"; as a fallback
 * every address on the network is tried) and pairs with the code shown on the TV, or
 * with the "Open in the app" link of the remote page the TV's QR code opens.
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
    private var reconnect = false   // open the paired TV by itself as soon as the search finds it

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
        root.addView(button("Scan the code on the TV", false) { openCamera() })
        root.addView(button("Search again", false) { scan() })
        root.addView(button("Enter the TV's address", false) { manual() })
        root.addView(text("\nOn the TV: Orbit home \u2192 Phone shows the pairing code and address. The code works only while that screen is open.", 13f, R.color.dim))
        val update = button("", false) { Updates.tap(this) }
        fun drawUpdate() { update.text = "App update\n" + Updates.status(this) }
        drawUpdate()
        root.addView(update)
        Updates.onChange = ::drawUpdate
        Updates.checkDaily(this)
        setContentView(ScrollView(this).apply { addView(root) })

        if (savedInstanceState == null && pairFromLink(intent)) return
        val saved = TvStore.current(this)
        if (saved != null && !intent.getBooleanExtra("choose", false)) connect(saved) else scan()
    }

    override fun onStop() {
        stopDiscovery()   // it keeps the Wi-Fi awake
        super.onStop()
    }

    override fun onDestroy() {
        Updates.onChange = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------ discovery

    private fun scan() {
        if (scanning) return
        scanning = true
        spinner.visibility = View.VISIBLE
        if (found.isEmpty() && !reconnect) status.text = "Looking for your TV..."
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
                        TvApi.find(this, host)?.let { tv -> main.post { add(tv) } }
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
                            Thread { TvApi.find(this@ConnectActivity, host, r.port, 2000)?.let { tv -> main.post { add(tv) } } }.start()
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
        if (isDestroyed || found.containsKey(tv.host)) return
        found[tv.host] = tv
        status.text = "Choose your TV:"
        list.addView(button("\uD83D\uDCFA  ${tv.name}\n${tv.host}", true) { choose(tv) })
        if (reconnect && TvStore.current(this)?.host == tv.host) {
            reconnect = false
            connect(tv)
        }
    }

    // ------------------------------------------------------------------ pairing

    private fun choose(tv: TvAddress) = connect(tv)

    /** Opens the remote if [tv] proves that it is paired with this phone; else asks for the code. */
    private fun connect(tv: TvAddress) {
        status.text = "Connecting to ${tv.name}..."
        Thread {
            val known = TvStore.token(this, tv.host) != null
            val state = TvApi.check(this, tv)
            main.post {
                if (isDestroyed) return@post
                when (state) {
                    TvState.OK -> { TvStore.select(this, tv); openRemote() }
                    TvState.SILENT -> { status.text = "Looking for ${tv.name}..."; reconnect = true; scan() }
                    TvState.TOO_OLD -> { spinner.visibility = View.INVISIBLE; status.text = TvApi.tooOld(tv) }
                    TvState.STRANGER -> {
                        add(tv)
                        askPin(tv, when {
                            TvStore.fromPinTimes(this) -> "Orbit was updated and now gives every phone its own key. Pair this phone once more."
                            known -> "This TV does not know this phone any more. Pair again only if this is your TV."
                            else -> null
                        })
                    }
                }
            }
        }.start()
    }

    private fun askPin(tv: TvAddress, error: String?) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "6-digit code"
            textSize = 22f
            gravity = Gravity.CENTER
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((24 * dp).toInt(), (8 * dp).toInt(), (24 * dp).toInt(), 0)
            if (error != null) addView(text(error, 15f, R.color.text))
            addView(input)
        }
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Pairing code for ${tv.name}")
            .setMessage("On the TV, open Orbit home \u2192 Phone and leave it open. Type the code it shows.")
            .setView(box)
            .setPositiveButton("Connect") { _, _ -> pair(tv, input.text.toString().filter { it.isDigit() }) }
            .setNegativeButton("Cancel", null)
            .show()
        input.requestFocus()
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    }

    private fun pair(tv: TvAddress, secret: String) {
        status.text = "Connecting to ${tv.name}..."
        Thread {
            val old = TvApi.check(this, tv) == TvState.TOO_OLD
            val error = if (old) null else TvApi.pair(this, tv, secret)
            main.post {
                when {
                    isDestroyed -> {}
                    old -> status.text = TvApi.tooOld(tv)
                    error == null -> openRemote()
                    else -> { add(tv); askPin(tv, error) }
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
                    val tv = TvApi.find(this, host, port, 2000)
                    main.post {
                        if (tv == null) status.text = "No Orbit TV at $host"
                        else { add(tv); choose(tv) }
                    }
                }.start()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** The phone's own camera app reads the code; the page it opens has an "Open in the app" button. */
    private fun openCamera() {
        try {
            startActivity(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))
            Toast.makeText(this, "Point at the code on the TV, open the link, then tap \u201COpen in the app\u201D", Toast.LENGTH_LONG).show()
        } catch (_: Exception) {
            Toast.makeText(this, "Open your camera app and point it at the code on the TV", Toast.LENGTH_LONG).show()
        }
    }

    /**
     * "Open in the app" on the remote page: orbitremote://pair?h=<address>&p=<port>&k=<one-time ticket>.
     * Any page could make such a link, so only home-network addresses count and the user confirms.
     */
    private fun pairFromLink(i: Intent): Boolean {
        val u = i.data?.takeIf { it.scheme == "orbitremote" && it.host == "pair" } ?: return false
        val host = u.getQueryParameter("h").orEmpty()
        val port = u.getQueryParameter("p")?.toIntOrNull() ?: 8080
        val ticket = u.getQueryParameter("k").orEmpty()
        if (!HOME_ADDRESS.matches(host) || port !in 1..65535 || !Regex("[0-9a-f]{32}").matches(ticket)) return false
        spinner.visibility = View.INVISIBLE
        status.text = "TV at $host"
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Pair with this TV?")
            .setMessage("The TV at $host. Only continue if you just scanned the code on your own TV.")
            .setPositiveButton("Pair") { _, _ ->
                status.text = "Connecting..."
                Thread {
                    val tv = TvApi.find(this, host, port, 2000)
                    main.post {
                        when {
                            isDestroyed -> {}
                            tv == null -> { status.text = "No Orbit TV at $host"; scan() }
                            else -> pair(tv, ticket)
                        }
                    }
                }.start()
            }
            .setNegativeButton("Cancel") { _, _ -> scan() }
            .setOnCancelListener { scan() }
            .show()
        return true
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
        /** 10.x, 172.16-31.x and 192.168.x: addresses that only exist inside a home network. */
        private val HOME_ADDRESS =
            Regex("(10\\.\\d{1,3}|172\\.(1[6-9]|2\\d|3[01])|192\\.168)\\.\\d{1,3}\\.\\d{1,3}")

        fun choose(ctx: Context) =
            ctx.startActivity(Intent(ctx, ConnectActivity::class.java).putExtra("choose", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
