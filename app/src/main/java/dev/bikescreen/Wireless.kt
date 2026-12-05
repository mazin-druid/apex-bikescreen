package dev.bikescreen

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Looper
import java.security.SecureRandom

/*
 * The private Wi-Fi link, the way wireless car units do it:
 *   bike phone  = access point (Wi-Fi Direct group, fixed name + password)
 *   main phone  = joins it in the background; internet stays on mobile data
 * Name and password travel over the paired, encrypted Bluetooth link as  H|name|password
 */

/** BIKE phone: owns the private network. */
@SuppressLint("MissingPermission") // requested in MainActivity before the bike role starts
object BikeWifi {
    private var p2p: WifiP2pManager? = null
    private var channel: WifiP2pManager.Channel? = null

    /** Same name/password every time, so the main phone only has to approve it once. */
    private fun credentials(ctx: Context): Pair<String, String> {
        val prefs = ctx.getSharedPreferences("bikescreen", Context.MODE_PRIVATE)
        val name = prefs.getString("wifiName", null) ?: ("DIRECT-bs-BikeScreen-" + hex(2)).also {
            prefs.edit().putString("wifiName", it).apply()
        }
        val pass = prefs.getString("wifiPass", null) ?: hex(8).also { prefs.edit().putString("wifiPass", it).apply() }
        return name to pass
    }

    private fun hex(bytes: Int) = ByteArray(bytes).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

    /** The bike Wi-Fi's name and password if it has ever been started on this phone. */
    fun saved(ctx: Context): Pair<String, String>? {
        val prefs = ctx.getSharedPreferences("bikescreen", Context.MODE_PRIVATE)
        val name = prefs.getString("wifiName", null) ?: return null
        val pass = prefs.getString("wifiPass", null) ?: return null
        return name to pass
    }

    fun start(ctx: Context, ready: (name: String, pass: String) -> Unit, failed: (String) -> Unit) {
        val wifi = ctx.getSystemService(WifiManager::class.java)
        if (!wifi.isWifiEnabled) return failed(WIFI_OFF)
        val manager = p2p ?: ctx.getSystemService(WifiP2pManager::class.java)?.also { p2p = it }
            ?: return failed("This phone has no Wi-Fi Direct")
        val ch = channel ?: manager.initialize(ctx, Looper.getMainLooper(), null).also { channel = it }
        val (name, pass) = credentials(ctx)
        val config = WifiP2pConfig.Builder()
            .setNetworkName(name)
            .setPassphrase(pass)
            .enablePersistentMode(true) // same group (and address) each time: Wireless debugging trusts it by address
            .build()
        val create = {
            manager.createGroup(ch, config, object : WifiP2pManager.ActionListener {
                override fun onSuccess() = ready(name, pass)
                override fun onFailure(reason: Int) = failed(when (reason) {
                    WifiP2pManager.BUSY -> BUSY
                    WifiP2pManager.P2P_UNSUPPORTED -> "This phone can't host a Wi-Fi network for the main phone"
                    // ColorOS / OneUI refuse while the app is battery-restricted or Location is off
                    else -> "Couldn't start the bike Wi-Fi. Turn on Location, set Apex's battery to Unrestricted, then tap to retry"
                })
            })
        }
        // a leftover group makes createGroup fail with BUSY, so clear it first either way
        manager.removeGroup(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() = create()
            override fun onFailure(reason: Int) = create()
        })
    }

    const val WIFI_OFF = "Turn on Wi-Fi on this bike phone (it hosts the link; no internet needed)"
    private const val BUSY = "Wi-Fi is busy, retrying"
    fun retryable(why: String) = why == BUSY || why.startsWith("Couldn't start")

    fun stop() {
        val ch = channel ?: return
        p2p?.removeGroup(ch, null)
    }
}

/** What Android's "Save network?" answered. */
object WifiSave {
    /**
     * Saved for sure only on a clean SUCCESS. "Already saved" (One UI, or Apex's own connection still
     * up) and no answer at all fall back to the camera QR, which saves it as a normal network anywhere.
     */
    fun saved(resultCode: Int, results: List<Int>?): Boolean =
        resultCode == android.app.Activity.RESULT_OK && results?.size == 1 &&
            results[0] == android.provider.Settings.ADD_WIFI_RESULT_SUCCESS
}

/**
 * MAIN phone: joins the bike's private network without touching your internet.
 * Two ways in: the phone's own connection to it (it's saved as a normal network by Setup's helper,
 * so on the road the phone joins it by itself and keeps mobile data for internet), or, when the
 * phone is on another Wi-Fi (home), Apex's own request for it. The phone's own way is preferred:
 * Wireless debugging only runs on a Wi-Fi the phone joined itself.
 */
@android.annotation.SuppressLint("NewApi") // main phone only, and the main role needs Android 12+ (see showPicker)
object MainWifi {
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var watch: ConnectivityManager.NetworkCallback? = null
    private var system: Network? = null // the bike Wi-Fi as the phone joined it itself
    /** Runs once when the phone is seen joining the bike Wi-Fi by itself (it's saved): Setup's next step. */
    var afterSave: (() -> Unit)? = null
    private var joined: String? = null
    var network: Network? = null
        private set

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var appCtx: Context? = null
    private var creds: Pair<String, String>? = null
    /** The bike Wi-Fi's name and password, once the bike has sent them (shown to join by hand). */
    val credentials get() = creds
    private var onChanged: (() -> Unit)? = null
    private var want = false
    private val rejoin = Runnable { request() }

    fun join(ctx: Context, name: String, pass: String, changed: () -> Unit) {
        appCtx = ctx.applicationContext
        creds = name to pass
        onChanged = changed
        want = true
        watchSystem()
        // give the phone's own join a moment to be seen before asking for the network ourselves
        main.removeCallbacks(rejoin)
        main.postDelayed(rejoin, 2000)
    }

    private fun watchSystem() {
        val ctx = appCtx ?: return
        if (watch != null) return
        val cb = object : ConnectivityManager.NetworkCallback(ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO) {
            override fun onCapabilitiesChanged(n: Network, caps: NetworkCapabilities) {
                val ssid = (caps.transportInfo as? android.net.wifi.WifiInfo)?.ssid?.removeSurrounding("\"")
                main.post {
                    if (ssid == null || ssid != creds?.first || system == n) return@post
                    system = n
                    // up while Apex isn't asking for it: the phone joined by itself, so it's saved (camera QR
                    // or "Save network?"). (Once Apex asks, Android hands it the same connection: no telling.)
                    if (callback == null) saved(ssid)
                    if (want && network == null) { unregister(); network = n; onChanged?.invoke() }
                }
            }
            override fun onLost(n: Network) {
                main.post {
                    if (system != n) return@post
                    system = null
                    if (network == n) { network = null; onChanged?.invoke(); scheduleRejoin() }
                }
            }
        }
        watch = cb
        ctx.getSystemService(ConnectivityManager::class.java).registerNetworkCallback(
            NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), cb)
    }

    private fun saved(ssid: String) {
        val ctx = appCtx ?: return
        val prefs = ctx.getSharedPreferences("bikescreen", Context.MODE_PRIVATE)
        if (prefs.getString("wifiSaved", null) != ssid) prefs.edit().putString("wifiSaved", ssid).apply()
        MainState.publish("j") // the bike can drop its Wi-Fi code
        afterSave?.invoke(); afterSave = null
    }

    /** Try joining the bike Wi-Fi again now (Setup's Fix button). */
    fun retry() { main.removeCallbacks(rejoin); request() }

    private fun request() {
        val ctx = appCtx ?: return
        val (name, pass) = creds ?: return
        if (!want) return
        unregister()
        system?.let { network = it; onChanged?.invoke(); return } // the phone is on it already
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val spec = WifiNetworkSpecifier.Builder().setSsid(name).setWpa2Passphrase(pass).build()
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) // local link only
            .setNetworkSpecifier(spec)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) { network = n; onChanged?.invoke() }
            // the IP often arrives after onAvailable: re-advertise when it does, or the bike gets a stale address
            override fun onLinkPropertiesChanged(n: Network, lp: android.net.LinkProperties) {
                if (network == n) onChanged?.invoke()
            }
            override fun onLost(n: Network) {
                if (network == n) network = null
                onChanged?.invoke()
                scheduleRejoin() // dropped mid-ride: keep trying to get back on the bike Wi-Fi
            }
            override fun onUnavailable() { network = null; onChanged?.invoke(); scheduleRejoin() }
        }
        callback = cb
        joined = name
        // The first time Android asks "Connect to BikeScreen?"; after that it reconnects on its own.
        cm.requestNetwork(req, cb)
    }

    private fun scheduleRejoin() {
        if (!want) return
        main.removeCallbacks(rejoin)
        main.postDelayed(rejoin, 3000)
    }

    private fun unregister() {
        val ctx = appCtx ?: return
        callback?.let { runCatching { ctx.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } }
        callback = null
    }

    /**
     * Step off the bike Wi-Fi for a while and back on (keeps its password). Wireless debugging only
     * pairs on a Wi-Fi the phone joined itself, not one an app asked for, so Setup's pairing needs this.
     */
    fun hold(off: Boolean) {
        if (off) { want = false; main.removeCallbacks(rejoin); unregister(); network = null }
        else if (!want && creds != null) { want = true; retry() }
    }

    fun leave(ctx: Context) {
        want = false
        main.removeCallbacks(rejoin)
        unregister()
        watch?.let { runCatching { ctx.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } }
        watch = null
        system = null
        joined = null
        network = null
        creds = null
    }
}
