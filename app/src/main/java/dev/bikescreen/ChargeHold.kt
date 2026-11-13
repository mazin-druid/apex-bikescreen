package dev.bikescreen

import android.content.Context
import android.util.Log
import java.io.File

/**
 * BIKE phone, ROOTED only: while on the charger, run the phone from the charger and rest the battery.
 *
 *  - Charge hold: at [HOLD_AT]% battery charging pauses (the charger keeps powering the phone);
 *    below [RESUME_AT]% it charges again. A battery parked at 65-75% on a hot handlebar lives far longer.
 *  - Heat guard: at [HOT_C] °C charging pauses whatever the level; it resumes below [COOL_C] °C.
 *  - Everything is put back (charging enabled) when the charger is unplugged or BikeScreen stops.
 *
 * Kernels name the switch differently, and some "pause" switches cut the charger off entirely (the
 * phone would then drain). So each candidate is TESTED before it's trusted: pause, wait, then the
 * battery must read "Not charging" with the charger still online and no real discharge. Anything
 * else is undone at once and never used.
 */
object ChargeHold {
    private const val TAG = "BikeScreenCharge"
    const val HOLD_AT = 75
    const val RESUME_AT = 65
    const val HOT_C = 42
    const val COOL_C = 38

    /** (path, value that pauses charging, value that allows it) — common kernels first. */
    private val candidates = listOf(
        Triple("/sys/class/power_supply/battery/battery_charging_enabled", "0", "1"), // Qualcomm (Xiaomi, older OnePlus)
        Triple("/sys/class/power_supply/battery/charging_enabled", "0", "1"),
        Triple("/sys/class/power_supply/battery/batt_slate_mode", "1", "0"),          // Samsung
        Triple("/sys/class/power_supply/battery/store_mode", "1", "0"),               // Samsung (older)
        Triple("/sys/class/power_supply/battery/charge_disable", "1", "0"),           // MediaTek
        Triple("/sys/class/power_supply/battery/stop_charge", "1", "0"),
        Triple("/sys/class/power_supply/main/adapter_cc_mode", "1", "0"),
    )

    private val io = java.util.concurrent.Executors.newSingleThreadExecutor()
    @Volatile private var node: Triple<String, String, String>? = null
    @Volatile private var paused = false
    @Volatile private var cooling = false
    @Volatile var rooted: Boolean? = null // null = not checked yet
        private set
    /** What the hold is doing, for the bike screen ("Holding at 75%", "Cooling", null = off). */
    @Volatile var state: String? = null
        private set

    private fun su(cmd: String): String? = runCatching {
        val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        if (p.waitFor() == 0) out else null
    }.getOrNull()

    private fun read(path: String) = runCatching { File(path).readText().trim() }.getOrNull()
        ?: su("cat $path")?.trim()

    /** Called on every battery update (main thread is fine; the work runs on its own thread). */
    fun update(ctx: Context, pct: Int, plugged: Boolean, tempC: Float) {
        io.execute {
            if (rooted == null) {
                rooted = su("id")?.contains("uid=0") == true
                Log.i(TAG, if (rooted == true) "root: yes, charge hold available" else "root: no (grant BikeScreen in KernelSU/Magisk for charge hold)")
            }
            if (rooted != true) return@execute
            if (!plugged) { release(); state = null; return@execute }
            val n = node ?: find(ctx) ?: run { state = null; return@execute }
            cooling = if (tempC >= HOT_C) true else if (tempC <= COOL_C) false else cooling
            // between RESUME_AT and HOLD_AT keep doing what we're doing, so it doesn't flap
            val wantPause = cooling || pct >= HOLD_AT || (paused && pct > RESUME_AT)
            if (wantPause != paused) {
                su("echo ${if (wantPause) n.second else n.third} > ${n.first}")
                paused = wantPause
                Log.i(TAG, "charging ${if (wantPause) "paused" else "resumed"} at $pct% ${tempC}°C")
            }
            state = when { !paused -> "Charging"; cooling -> "Cooling"; else -> "On charger power" }
        }
    }

    /** Charging back on (unplugged, or BikeScreen stopping). Safe to call any time. */
    fun release() {
        val n = node ?: return
        if (paused) { su("echo ${n.third} > ${n.first}"); paused = false; Log.i(TAG, "charging restored") }
    }

    fun shutdown() = io.execute { release() }

    /** Find a switch that really bypasses: pause, check, and undo anything that doesn't behave. */
    private fun find(ctx: Context): Triple<String, String, String>? {
        val prefs = ctx.getSharedPreferences("bikescreen", Context.MODE_PRIVATE)
        prefs.getString("chargeNode", null)?.let { saved ->
            candidates.firstOrNull { it.first == saved }?.let { node = it; return it }
        }
        if (prefs.getBoolean("chargeNoNode", false)) return null
        // the test needs a battery that IS charging, or "Not charging" proves nothing
        if (!read("/sys/class/power_supply/battery/status").orEmpty().equals("Charging", true)) return null
        for (c in candidates) {
            if (su("test -w ${c.first} && echo ok")?.trim() != "ok") continue
            val before = read(c.first)
            su("echo ${c.second} > ${c.first}")
            Thread.sleep(6000) // give the charger IC time to settle
            val status = read("/sys/class/power_supply/battery/status").orEmpty()
            val usbOnline = read("/sys/class/power_supply/usb/online") == "1"
            // current_now is µA on most kernels; positive or negative sign varies, so judge size only
            val currentMa = (read("/sys/class/power_supply/battery/current_now")?.toLongOrNull() ?: 0L) / 1000
            val bypass = status.equals("Not charging", true) && usbOnline && kotlin.math.abs(currentMa) < 150
            su("echo ${before ?: c.third} > ${c.first}") // always undo the test
            Log.i(TAG, "test ${c.first}: status=$status usb=$usbOnline current=${currentMa}mA -> ${if (bypass) "bypass" else "rejected"}")
            if (bypass) {
                prefs.edit().putString("chargeNode", c.first).apply()
                node = c
                return c
            }
        }
        prefs.edit().putBoolean("chargeNoNode", true).apply() // nothing safe on this phone: stop trying
        return null
    }
}
