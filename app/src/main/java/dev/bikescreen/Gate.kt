package dev.bikescreen

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build

/**
 * Something Apex can't work without. [runtime]: Android permissions, asked with Android's own dialog;
 * otherwise [open] takes the rider to the exact Settings page.
 */
data class Need(
    val title: String,
    val why: String,
    val runtime: List<String> = emptyList(),
    val optional: Boolean = false,
    val done: () -> Boolean,
    val open: () -> Unit = {},
)

/** Every time Apex comes to the front it asks for the first thing missing; each thing once per visit (Later never loops). */
object Gate {
    const val REQUEST = 7

    fun next(needs: List<Need>): Need? = needs.firstOrNull { !it.optional && !it.done() }

    /** True unless [title] was the last thing asked: fixing one moves on to the next, Later doesn't repeat it. */
    class Once {
        private var asked: String? = null
        fun take(title: String): Boolean = (asked != title).also { asked = title }
        fun reset() { asked = null }
    }
}

/** The Android permissions each role uses. */
fun rolePermissions(role: String) = buildList {
    when (role) {
        "main" -> {
            add(Manifest.permission.BLUETOOTH_CONNECT)
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.READ_PHONE_STATE)
            add(Manifest.permission.ANSWER_PHONE_CALLS)
            add(Manifest.permission.ACCESS_FINE_LOCATION)   // riding speed from GPS
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        "bike" -> {
            if (Build.VERSION.SDK_INT >= 31) { // Android 10-11: Bluetooth needs no runtime permission
                add(Manifest.permission.BLUETOOTH_CONNECT)
                add(Manifest.permission.BLUETOOTH_ADVERTISE)
            }
            // creating the private bike Wi-Fi
            add(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_FINE_LOCATION) // the ride's route, distance and climb
            add(Manifest.permission.ACCESS_COARSE_LOCATION) // Android asks for both together
        }
        else -> { // "solo": this phone's own GPS
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
    }
    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
}.distinct()

fun Activity.missingPermissions(role: String) =
    rolePermissions(role).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

/** The runtime-permissions need for a role. */
fun Activity.permissionsNeed(role: String, why: String) =
    Need("Permissions", why, runtime = rolePermissions(role), done = { missingPermissions(role).isEmpty() })

/** Battery unrestricted: without it the phone stops Apex in the background. */
@android.annotation.SuppressLint("BatteryLife")
fun Activity.batteryNeed() = Need(
    "Battery unrestricted", "Without it this phone stops Apex in the middle of a ride.",
    done = { getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(packageName) },
    open = {
        startActivity(android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            android.net.Uri.parse("package:$packageName")))
    })

/** Bluetooth switched on: the link between the two phones. */
fun Activity.bluetoothNeed(why: String) = Need(
    "Bluetooth on", why,
    done = { getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter?.isEnabled == true },
    open = {
        runCatching { startActivity(android.content.Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
            .onFailure { startActivity(android.content.Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)) }
    })

/** Wi-Fi switched on: the bike's private network (no internet needed). */
fun Activity.wifiNeed(why: String) = Need(
    "Wi-Fi on", why,
    done = { getSystemService(android.net.wifi.WifiManager::class.java)?.isWifiEnabled == true },
    open = { startActivity(android.content.Intent(android.provider.Settings.Panel.ACTION_WIFI)) })

/** Display over other apps: the ride bubble floats over Google Maps. */
fun Activity.overlayNeed() = Need(
    "Display over other apps", "The ride bubble with your speed and lean floats over Google Maps.",
    done = { android.provider.Settings.canDrawOverlays(this) },
    open = {
        startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            android.net.Uri.parse("package:$packageName")))
    })

/** Location switched on: GPS speed, finding the bike over Bluetooth, and Android only names Wi-Fi networks with it on. */
fun Activity.locationNeed(why: String) = Need(
    "Location on", why,
    done = { getSystemService(android.location.LocationManager::class.java).isLocationEnabled },
    open = { startActivity(android.content.Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)) })

/**
 * Auto-rotate on: Simple casting turns this phone to the bike screen's shape, and Android only lets
 * apps turn a phone that rotates. While casting Apex holds the phone itself, so it isn't asked then.
 */
fun Activity.autoRotateNeed(why: String) = Need(
    "Auto-rotate on", why,
    done = {
        MirrorService.running || android.provider.Settings.System.getInt(contentResolver,
            android.provider.Settings.System.ACCELEROMETER_ROTATION, 0) == 1
    },
    open = {
        // with "Modify system settings" (asked for Dark while riding) Apex can switch it on itself
        if (android.provider.Settings.System.canWrite(this)) android.provider.Settings.System.putInt(
            contentResolver, android.provider.Settings.System.ACCELEROMETER_ROTATION, 1)
        else startActivity(android.content.Intent(android.provider.Settings.ACTION_DISPLAY_SETTINGS))
    })

/**
 * Ask for the first missing need, at most once per return to the app. A moment late: just after
 * Apex starts, services such as Touch control haven't reported in yet and would look switched off.
 */
fun Activity.askNeeds(once: Gate.Once, needs: List<Need>) {
    window.decorView.postDelayed({ askNow(once, needs) }, 1500)
}

private fun Activity.askNow(once: Gate.Once, needs: List<Need>) {
    if (isFinishing || isDestroyed || !hasWindowFocus()) return
    val n = Gate.next(needs) ?: return
    if (!once.take(n.title)) return
    if (n.runtime.isNotEmpty()) {
        val missing = n.runtime.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), Gate.REQUEST)
        return
    }
    android.app.AlertDialog.Builder(this, dialogTheme)
        .setTitle("Apex needs: ${n.title}")
        .setMessage(n.why)
        .setNegativeButton("Later", null)
        .setPositiveButton("Turn on") { _, _ -> runCatching { n.open() } }
        .showGlass()
}
