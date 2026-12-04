package dev.bikescreen

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.BatteryManager
import java.util.UUID

/**
 * Everything both phones agree on.
 *
 * The BIKE phone is the Bluetooth server: it announces itself (with a stable id + its name),
 * and the MAIN phone lists nearby screens and connects to the one you pick.
 *
 * Main -> bike (write to STATE):
 *   M|title|artist|1   music (last field 1 = playing)
 *   N|line1|line2      Google Maps instruction     n = navigation ended
 *   C|name|r           call ringing   C|name|a = call active   c = no call
 *   B|85|1             main phone battery % | charging (1/0)
 * Bike -> main (notify on COMMAND): one of COMMANDS.
 */
object Protocol {
    val SERVICE: UUID = UUID.fromString("6b1e0001-4f3a-4c8e-9a51-2d6f1b7c0a01")
    val STATE: UUID = UUID.fromString("6b1e0002-4f3a-4c8e-9a51-2d6f1b7c0a01")
    val COMMAND: UUID = UUID.fromString("6b1e0003-4f3a-4c8e-9a51-2d6f1b7c0a01")
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    /** Bluetooth "no company" id: our announcement carries 6 id bytes + the screen's name. */
    const val MAKER = 0xFFFF
    const val ID_BYTES = 6
    const val NAME_BYTES = 15

    val COMMANDS = setOf("PLAY", "NEXT", "PREV", "VUP", "VDN", "ANS", "END", "APPS", "DARK", "LIGHT")

    fun encode(vararg parts: Any): String =
        parts.joinToString("|") { it.toString().replace('|', '/').take(80) }

    fun decode(msg: String): List<String> = msg.split('|')

    /** Shorten a message until it fits one BLE packet. */
    fun fit(msg: String, maxBytes: Int): ByteArray {
        var s = msg
        var bytes = s.toByteArray(Charsets.UTF_8)
        while (bytes.size > maxBytes) {
            s = s.dropLast(1)
            bytes = s.toByteArray(Charsets.UTF_8)
        }
        return bytes
    }
}

/** Battery % and charging flag from an ACTION_BATTERY_CHANGED intent. */
fun batteryOf(i: Intent): Pair<Int, Boolean> {
    val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
    val pct = i.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / scale
    return pct to (i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0)
}

/** A bike screen the main phone has seen announcing itself. */
data class Screen(val id: String, val name: String, val device: BluetoothDevice, val rssi: Int, val seenAt: Long)

/** Bike screens the main phone has paired with, kept across restarts. */
class Saved(ctx: Context) {
    /** key: the bike's link key from its QR (hex); empty for screens saved before Apex had its own link. */
    data class Entry(val name: String, val address: String, val key: String = "")

    private val prefs = ctx.getSharedPreferences("bikescreen", Context.MODE_PRIVATE)

    fun all(): Map<String, Entry> = prefs.getStringSet("saved", emptySet())!!.mapNotNull {
        val p = it.split('|')
        if (p.size >= 3) p[0] to Entry(p[1], p[2], p.getOrElse(3) { "" }) else null
    }.toMap()

    fun put(id: String, name: String, address: String, key: String) = write(all() + (id to Entry(name.replace('|', '/'), address, key)))
    fun remove(id: String) = write(all() - id)

    private fun write(m: Map<String, Entry>) =
        prefs.edit().putStringSet("saved", m.map { "${it.key}|${it.value.name}|${it.value.address}|${it.value.key}" }.toSet()).apply()

    /** Screens you tapped Disconnect on: stay paired, but don't auto-reconnect. */
    fun paused(): Set<String> = prefs.getStringSet("paused", emptySet())!!
    fun pause(id: String, on: Boolean) =
        prefs.edit().putStringSet("paused", if (on) paused() + id else paused() - id).apply()
}

/** Main phone state. All access happens on the main thread. */
object MainState {
    val latest = LinkedHashMap<Char, String>() // last value of each message type
    /** Bulk messages (app list, icons) sent in order whenever no live update is waiting. */
    val bulk = ArrayDeque<String>()
    var kick: (() -> Unit)? = null
    var payload = 20
    var onChange: ((Char) -> Unit)? = null
    var running = false
    var status = "Link is off"

    val nearby = LinkedHashMap<String, Screen>()
    var connectedId: String? = null
    var connectingId: String? = null
    /** Screen id scanned from the bike's QR: connect to it as soon as it's heard. */
    var pairId: String? = null
    var pairKey: String? = null // and its link key
    var uiVisible = false

    // set by MainLinkService while it runs
    var connect: ((String) -> Unit)? = null
    var disconnect: ((String) -> Unit)? = null
    var forget: ((String) -> Unit)? = null
    var refreshScan: (() -> Unit)? = null

    val listeners = mutableSetOf<() -> Unit>()
    fun changed() = listeners.toList().forEach { it() }

    fun publish(msg: String) {
        val key = msg[0].uppercaseChar() // 'n' replaces 'N', 'c' replaces 'C'
        if (latest[key] == msg) return
        latest[key] = msg
        onChange?.invoke(key)
    }
}

/** Bike phone: what the screen shows. All access happens on the main thread. */
object BikeState {
    var connected = false
    var status = "Starting…"
    var name = ""
    var nav: List<String>? = null
    var media: List<String>? = null
    var call: List<String>? = null
    var mainBattery: List<String>? = null
    var projection: ProjectionInfo? = null
    var speed: Int? = null // km/h from the main phone's GPS
    var lean: Int? = null // measured lean in degrees (left negative); null = animate from the turns
    var phoneDark = false // the main phone's own screen is blacked out for riding
    /** A Wireless-debugging pairing QR for the main phone to scan (Setup on the main phone), or null. */
    var adbQr: String? = null
    /** The bike Wi-Fi as a standard Wi-Fi QR, for a phone that couldn't save it from Apex (One UI). */
    var wifiQr: String? = null
    /** The bike's private Wi-Fi: null = not started, "" = up, otherwise what's wrong (shown on the bike). */
    var wifiProblem: String? = null
    var restartWifi: (() -> Unit)? = null
    val catalog = AppCatalog()
    val icons = HashMap<String, Bitmap>()
    var send: ((String) -> Unit)? = null
    /** Send rides the main phone doesn't have yet (they're viewed and shared from there). */
    var syncRides: (() -> Unit)? = null
    /** Close the dashboard (set while it's open), saving a ride in progress. */
    var exit: (() -> Unit)? = null
    val listeners = mutableSetOf<() -> Unit>()

    fun apply(msg: String) {
        val p = Protocol.decode(msg)
        when (p[0]) {
            "M" -> media = p
            "N" -> nav = p
            "n" -> { nav = null; icons.remove(NavArrow.KEY) } // no stale arrow on the next trip
            "C" -> call = p
            "c" -> call = null
            "B" -> mainBattery = p
            "S" -> speed = p.getOrNull(1)?.toIntOrNull()
            "A" -> lean = p.getOrNull(1)?.toIntOrNull()
            "a" -> lean = null
            "P" -> phoneDark = p.getOrNull(1) == "0"
            "W" -> projection = p.takeIf { it.size >= 4 }?.let { ProjectionInfo(it[1].split(',').filter { h -> h.isNotBlank() }, it[2].toIntOrNull() ?: return@let null, it[3]) }
            "w" -> projection = null
            "Q" -> adbQr = p.takeIf { it.size >= 3 }?.let { "WIFI:T:ADB;S:${it[1]};P:${it[2]};;" }
            "q" -> adbQr = null
            "J" -> wifiQr = p.takeIf { it.size >= 3 }?.let { "WIFI:S:${wifiEscape(it[1])};T:WPA;P:${wifiEscape(it[2])};;" }
            "j" -> wifiQr = null
        }
        changed()
    }

    fun changed() = listeners.toList().forEach { it() }
}

/** Characters a Wi-Fi QR field must escape. */
fun wifiEscape(s: String) = s.replace(Regex("""([\\;,:"])"""), """\\$1""")

const val STOP_ACTION = "dev.bikescreen.STOP"

/** The small always-on notification both background services need. */
fun Context.serviceNotification(text: String): Notification {
    val nm = getSystemService(NotificationManager::class.java)
    nm.createNotificationChannel(NotificationChannel("link", "Phone link", NotificationManager.IMPORTANCE_LOW))
    val open = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
    )
    val b = Notification.Builder(this, "link")
        .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
        .setContentTitle("Apex")
        .setContentText(text)
        .setContentIntent(open)
        .setOngoing(true)
    // "Stop": the way out from anywhere (sent to whichever link service posted this)
    if (this is android.app.Service) {
        val stop = PendingIntent.getService(this, 1, Intent(this, javaClass).setAction(STOP_ACTION), PendingIntent.FLAG_IMMUTABLE)
        b.addAction(Notification.Action.Builder(null, "Stop", stop).build())
    }
    return b.build()
}
