package dev.bikescreen

import android.os.Handler
import android.os.Looper
import android.util.Log
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom

/**
 * MAIN phone side of projection, two routes:
 *  - helper: BikeScreen's own adb ([SelfAdb]) runs [HelperMain] as the shell user: apps on a hidden
 *    display, the phone's panel can be truly off. Needs a one-time pairing.
 *  - Mirror: screen recording, works everywhere, but the phone's screen has to stay on.
 * Then tells the bike how to reach it over Wi-Fi:  W|ip,ip|port|secret   (w = not available)
 */
object ProjectionHost {
    var status = "Not started"
        private set
    /** Either route is live: helper (screen can be off) or mirror (works on every phone). */
    val running get() = helper != null || MirrorService.running

    /** Use the helper route when this phone has been paired; otherwise Mirror. */
    fun useHelper(ctx: android.content.Context) = SelfAdb.isPaired(ctx)

    private val main = Handler(Looper.getMainLooper())
    private val io = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var helper: IHelper? = null
    private var hooked = false
    private var starting = false
    private var appCtx: android.content.Context? = null

    /** Shared with the bike and the helper. Kept across app restarts, so a running helper stays reachable. */
    internal val secret: String by lazy {
        val prefs = appCtx?.getSharedPreferences("bikescreen", 0)
        prefs?.getString("helperSecret", null)
            ?: ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
                .also { prefs?.edit()?.putString("helperSecret", it)?.apply() }
    }

    private fun say(text: String) {
        status = text
        MainState.changed()
    }

    /** Call once from the link service; picks up (or starts) the helper when this phone is paired. */
    fun hook(ctx: android.content.Context) {
        if (hooked) return
        hooked = true
        appCtx = ctx.applicationContext
        if (useHelper(ctx)) start(ctx)
    }

    /** Safe to call repeatedly (e.g. from the Fix button). [failed] runs when the helper can't start. */
    fun start(from: android.content.Context, failed: (() -> Unit)? = null) {
        if (helper != null) return advertise()
        val ctx = appCtx ?: from.applicationContext.also { appCtx = it }
        if (starting) return
        starting = true
        say("Starting…")
        io.execute {
            val err = SelfAdb.startHelper(ctx, secret)
            main.post {
                starting = false
                if (err == null) {
                    helper = LocalHelper
                    heal()
                    say("Ready")
                    advertise()
                    if (wantDark) screen(false) // dark was asked for before the helper was up
                } else {
                    say(err)
                    failed?.invoke()
                    // Wi-Fi blips switch Wireless debugging off for a moment: keep trying while the bike is here
                    main.removeCallbacks(retry)
                    if (SelfAdb.isPaired(ctx)) main.postDelayed(retry, 10_000)
                }
            }
        }
    }

    /** Leaving the main role: the helper quits, and the bike's screen with the apps on it goes too. */
    fun quit(ctx: android.content.Context) {
        appCtx = ctx.applicationContext
        helper = null
        io.execute { SelfAdb.control(secret, "EXIT") }
    }

    /** Let the helper grant our permissions and revive Touch control if Android stopped it. */
    fun heal() {
        if (helper == null) return
        val touchDown = TouchService.instance == null
        android.util.Log.i("BikeScreen", "heal, touch control ${if (touchDown) "restarting" else "up"}")
        io.execute { SelfAdb.control(secret, if (touchDown) "HEAL touch" else "HEAL") }
    }

    private val retry = Runnable { appCtx?.let { if (helper == null && MainState.connectedId != null) start(it) } }

    /** The helper as seen from the app: same calls as before, sent over loopback off the main thread. */
    private object LocalHelper : IHelper.Stub() {
        override fun destroy() { io.execute { SelfAdb.control(secret, "EXIT") } }
        override fun start(token: String) = "ok"
        override fun screen(on: Boolean) {
            io.execute {
                if (SelfAdb.control(secret, "SCREEN ${if (on) 1 else 0}") != "ok") main.post { lost("Helper stopped") }
            }
        }
    }

    private fun lost(why: String) {
        if (helper == null) return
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

    /** Phone screen on/off while riding: helper = panel truly off; Mirror = dimmed (it records this screen). */
    fun screen(on: Boolean) {
        if (!on && helper == null) {
            // No Shizuku. Mirror records this very screen, so a black cover would black out the
            // bike too; instead drop the backlight to minimum (recording sees pixels, not backlight).
            if (MirrorService.running) {
                if (!Dim.on(TouchService.instance)) {
                    Log.w("BikeScreen", "screen off failed: 'Modify system settings' not allowed")
                    MainState.publish(Protocol.encode("P", 1))
                    return
                }
                wantDark = true
                main.removeCallbacks(darkHeartbeat)
                main.postDelayed(darkHeartbeat, 10_000)
                MainState.publish(Protocol.encode("P", 0))
                return
            }
            // the Accessibility service may start activities from the background; plain apps may not
            val ctx: android.content.Context? = TouchService.instance
            val shown = ctx != null && runCatching {
                ctx.startActivity(android.content.Intent(ctx, RideBlankActivity::class.java)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            }.isSuccess
            if (!shown) {
                // never let the moon claim "dark" when the phone isn't
                Log.w("BikeScreen", "screen off failed: Touch control ${if (ctx == null) "is off" else "couldn't open the cover"}")
                MainState.publish(Protocol.encode("P", 1))
                return
            }
        }
        if (on) Dim.off(TouchService.instance)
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
    private fun addresses(): List<String> {
        // 1. Exactly the address Android gave us on the bike's network (what the bike can reach).
        val onBike = runCatching {
            val n = MainWifi.network ?: return@runCatching emptyList<String>()
            val cm = appCtx?.getSystemService(android.net.ConnectivityManager::class.java) ?: return@runCatching emptyList<String>()
            cm.getLinkProperties(n)?.linkAddresses.orEmpty().map { it.address }
                .filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }
        }.getOrDefault(emptyList())
        if (onBike.isNotEmpty()) return onBike
        // 2. Fallback: real Wi-Fi interfaces only. Never virtual ones (ColorOS "vgate0", VPN "tun"),
        //    whose addresses the bike can't reach: advertising one of those left the bike unable to connect.
        return runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && (it.name.startsWith("wlan") || it.name.startsWith("p2p") || it.name.startsWith("swlan")) }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .mapNotNull { it.hostAddress }
                .sortedByDescending { it.startsWith("192.168.49.") } // stock Android's Wi-Fi Direct range first
        }.getOrDefault(emptyList())
    }
}

/**
 * Riding-dark while mirroring: system brightness to minimum, then put back exactly as it was.
 * Needs "Modify system settings" (granted once). The saved level survives app restarts.
 */
object Dim {
    private const val SAVED = "dimSaved" // "level|mode", present only while dimmed
    private const val LEVEL = android.provider.Settings.System.SCREEN_BRIGHTNESS
    private const val MODE = android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE

    fun allowed(ctx: android.content.Context) = android.provider.Settings.System.canWrite(ctx)

    /** Extra dim can go below minimum brightness; needs WRITE_SECURE_SETTINGS, granted once over adb. */
    fun extraDimAllowed(ctx: android.content.Context) =
        ctx.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private const val DIM_ON = "reduce_bright_colors_activated"
    private const val DIM_LEVEL = "reduce_bright_colors_level"
    private const val DIM_SAVED = "extraDimSaved" // present while we hold Extra dim

    /** Display-level filter: the panel draws darker, but screen recording (the bike) is unaffected. */
    private fun extraDim(ctx: android.content.Context, on: Boolean) {
        if (!extraDimAllowed(ctx)) return
        val cr = ctx.contentResolver
        val prefs = ctx.getSharedPreferences("bikescreen", 0)
        runCatching {
            // Android lets us write these keys but not read them, so remember only that WE turned it on
            if (on) {
                android.provider.Settings.Secure.putInt(cr, DIM_LEVEL, 100)
                android.provider.Settings.Secure.putInt(cr, DIM_ON, 1)
                prefs.edit().putString(DIM_SAVED, "1").commit()
            } else if (prefs.contains(DIM_SAVED)) {
                android.provider.Settings.Secure.putInt(cr, DIM_ON, 0)
                prefs.edit().remove(DIM_SAVED).apply()
            }
        }.onFailure { Log.w("BikeScreen", "extra dim failed", it) }
    }

    fun on(ctx: android.content.Context?): Boolean {
        if (ctx == null || !allowed(ctx)) return false
        val cr = ctx.contentResolver
        val prefs = ctx.getSharedPreferences("bikescreen", 0)
        return runCatching {
            if (!prefs.contains(SAVED)) {
                val level = android.provider.Settings.System.getInt(cr, LEVEL, 128)
                val mode = android.provider.Settings.System.getInt(cr, MODE, 1)
                prefs.edit().putString(SAVED, "$level|$mode").commit()
            }
            android.provider.Settings.System.putInt(cr, MODE, android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            android.provider.Settings.System.putInt(cr, LEVEL, 0)
            extraDim(ctx, true)
        }.isSuccess
    }

    fun off(ctx: android.content.Context?) {
        if (ctx == null || !allowed(ctx)) return
        val prefs = ctx.getSharedPreferences("bikescreen", 0)
        val saved = prefs.getString(SAVED, null)?.split("|") ?: return
        runCatching {
            val cr = ctx.contentResolver
            android.provider.Settings.System.putInt(cr, LEVEL, saved[0].toInt())
            android.provider.Settings.System.putInt(cr, MODE, saved[1].toInt())
            extraDim(ctx, false)
        }
        prefs.edit().remove(SAVED).apply()
    }
}
