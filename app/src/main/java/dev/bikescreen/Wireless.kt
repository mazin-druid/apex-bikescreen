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

    fun start(ctx: Context, ready: (name: String, pass: String) -> Unit, failed: (String) -> Unit) {
        val wifi = ctx.getSystemService(WifiManager::class.java)
        if (!wifi.isWifiEnabled) return failed("Turn on Wi-Fi on this phone (it doesn't need to join a network)")
        val manager = p2p ?: ctx.getSystemService(WifiP2pManager::class.java)?.also { p2p = it }
            ?: return failed("This phone has no Wi-Fi Direct")
        val ch = channel ?: manager.initialize(ctx, Looper.getMainLooper(), null).also { channel = it }
        val (name, pass) = credentials(ctx)
        val config = WifiP2pConfig.Builder()
            .setNetworkName(name)
            .setPassphrase(pass)
            .build()
        val create = {
            manager.createGroup(ch, config, object : WifiP2pManager.ActionListener {
                override fun onSuccess() = ready(name, pass)
                override fun onFailure(reason: Int) = failed("Couldn't start the bike Wi-Fi ($reason)")
            })
        }
        // a leftover group makes createGroup fail with BUSY, so clear it first either way
        manager.removeGroup(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() = create()
            override fun onFailure(reason: Int) = create()
        })
    }

    fun stop() {
        val ch = channel ?: return
        p2p?.removeGroup(ch, null)
    }
}

/** MAIN phone: joins the bike's private network without touching your internet. */
object MainWifi {
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var joined: String? = null
    var network: Network? = null
        private set

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var appCtx: Context? = null
    private var creds: Pair<String, String>? = null
    private var onChanged: (() -> Unit)? = null
    private var want = false
    private val rejoin = Runnable { request() }

    fun join(ctx: Context, name: String, pass: String, changed: () -> Unit) {
        appCtx = ctx.applicationContext
        creds = name to pass
        onChanged = changed
        want = true
        request()
    }

    private fun request() {
        val ctx = appCtx ?: return
        val (name, pass) = creds ?: return
        if (!want) return
        unregister()
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val spec = WifiNetworkSpecifier.Builder().setSsid(name).setWpa2Passphrase(pass).build()
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) // local link only
            .setNetworkSpecifier(spec)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) { network = n; onChanged?.invoke() }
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

    fun leave(ctx: Context) {
        want = false
        main.removeCallbacks(rejoin)
        unregister()
        joined = null
        network = null
        creds = null
    }
}
