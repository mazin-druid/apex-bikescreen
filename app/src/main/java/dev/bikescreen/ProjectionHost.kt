package dev.bikescreen

import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import rikka.shizuku.Shizuku
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom

/**
 * MAIN phone side of projection. Asks Shizuku to run [HelperService] with shell rights,
 * then tells the bike how to reach it over Wi-Fi:  W|ip,ip|port|secret   (w = not available)
 */
object ProjectionHost {
    const val SHIZUKU_APP = "moe.shizuku.privileged.api"

    var status = "Not started"
        private set
    /** Either route is live: Shizuku helper (screen can be off) or mirror (works on every phone). */
    val running get() = helper != null || MirrorService.running
    val shizukuReady get() = runCatching {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    /** Which route to use: Auto picks Shizuku when this phone allows it, otherwise Mirror. */
    enum class Route(val label: String) { AUTO("Auto"), SHIZUKU("Shizuku"), MIRROR("Mirror") }

    fun route(ctx: android.content.Context): Route = runCatching {
        Route.valueOf(ctx.getSharedPreferences("bikescreen", 0).getString("route", "AUTO")!!)
    }.getOrDefault(Route.AUTO)

    fun nextRoute(ctx: android.content.Context): Route {
        val next = Route.entries[(route(ctx).ordinal + 1) % Route.entries.size]
        ctx.getSharedPreferences("bikescreen", 0).edit().putString("route", next.name).apply()
        return next
    }

    fun useShizuku(ctx: android.content.Context) = when (route(ctx)) {
        Route.SHIZUKU -> true
        Route.MIRROR -> false
        Route.AUTO -> shizukuReady
    }

    private val main = Handler(Looper.getMainLooper())
    private var helper: IHelper? = null
    private var hooked = false
    internal val secret =ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

    private fun say(text: String) {
        status = text
        MainState.changed()
    }

    /** Call once from the link service; starts the helper as soon as Shizuku is ready. */
    fun hook() {
        if (hooked) return
        hooked = true
        // Only start by itself when already allowed; asking would pop Shizuku dialogs on locked-down phones.
        Shizuku.addBinderReceivedListenerSticky { main.post { if (shizukuReady) start() } }
        Shizuku.addBinderDeadListener { main.post { lost("Shizuku stopped. Open Shizuku and start it again.") } }
        Shizuku.addRequestPermissionResultListener { _, result ->
            main.post { if (result == PackageManager.PERMISSION_GRANTED) start() else say("Allow BikeScreen in Shizuku") }
        }
    }

    /** Safe to call repeatedly (e.g. from the Fix button). */
    fun start() {
        if (helper != null) return advertise()
        if (!Shizuku.pingBinder()) return say("Shizuku isn't running. Open Shizuku and tap Start.")
        if (Shizuku.isPreV11()) return say("Please update Shizuku")
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            Shizuku.requestPermission(7)
            return say("Allow BikeScreen in the Shizuku prompt")
        }
        say("Starting…")
        runCatching { Shizuku.bindUserService(serviceArgs(), link) }
            .onFailure { say("Couldn't start helper: ${it.message}") }
    }

    private fun serviceArgs() =
        Shizuku.UserServiceArgs(ComponentName(BuildConfig.APPLICATION_ID, HelperService::class.java.name))
            .processNameSuffix("projection")
            .daemon(false)
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)

    private val link = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val h = binder?.let { IHelper.Stub.asInterface(it) } ?: return lost("Helper didn't answer")
            val reply = runCatching { h.start(secret) }.getOrElse { return lost("Helper failed: ${it.message}") }
            if (reply != "ok") return lost("Helper said: $reply")
            helper = h
            say("Ready")
            advertise()
        }

        override fun onServiceDisconnected(name: ComponentName?) = lost("Helper stopped")
    }

    private fun lost(why: String) {
        helper = null
        MainState.publish("w")
        say(why)
    }

    /** The bike asked for the phone to be dark; renewed every 10 s only while the bike is connected. */
    private var wantDark = false
    private val darkHeartbeat = object : Runnable {
        override fun run() {
            if (!wantDark) return
            if (MainState.connectedId == null) { screen(true); return } // bike gone → screen back
            runCatching { helper?.screen(false) } // renews the helper's 30 s lease
            main.postDelayed(this, 10_000)
        }
    }

    /** True while riding-dark is on (the phone's own screen is blacked out). */
    val isDark get() = wantDark

    /** Phone screen on/off while riding (Shizuku helper only; mirror needs the screen on). */
    fun screen(on: Boolean) {
        wantDark = !on
        main.removeCallbacks(darkHeartbeat)
        runCatching { helper?.screen(on) }
        if (!on) main.postDelayed(darkHeartbeat, 10_000)
        // Tell the bike, so its moon button always matches the phone (P|0 = dark, P|1 = on).
        MainState.publish(Protocol.encode("P", if (on) 1 else 0))
    }

    /** (Re)send connection details; called when the bike links and when the helper starts. */

    fun advertise() {
        val port = when {
            helper != null -> ProjectionServer.PORT
            MirrorService.running -> MirrorService.PORT
            else -> return MainState.publish("w")
        }
        val mode = if (helper != null) "Ready (screen can be off)" else "Mirroring"
        val ips = addresses()
        if (ips.isEmpty()) {
            MainState.publish("w")
            return say("$mode. Waiting for the bike screen's Wi-Fi…")
        }
        say("$mode on ${ips.first()}")
        MainState.publish(Protocol.encode("W", ips.joinToString(","), port, secret))
    }

    /** This phone's IPv4 addresses on Wi-Fi / hotspot interfaces (mobile data excluded). */
    private fun addresses(): List<String> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && !it.name.startsWith("rmnet") && !it.name.startsWith("ccmni") }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .mapNotNull { it.hostAddress }
            .sortedByDescending { it.startsWith("192.168.49.") } // the bike's private Wi-Fi first
    }.getOrDefault(emptyList())
}
