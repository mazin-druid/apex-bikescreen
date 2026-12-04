package dev.bikescreen

import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket

/**
 * BIKE phone: test every link for real and say what's wrong in plain words.
 * Runs off the main thread (it makes a real connection to the main phone's video port).
 */
object SelfCheck {
    data class Result(val name: String, val ok: Boolean, val detail: String)

    /** What the bike phone itself needs: Bluetooth on, Wi-Fi on, Location on (Wi-Fi Direct needs it), no battery limits. */
    fun setup(ctx: android.content.Context): List<Result> {
        val bt = ctx.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter?.isEnabled == true
        val wifi = ctx.getSystemService(android.net.wifi.WifiManager::class.java)?.isWifiEnabled == true
        val loc = ctx.getSystemService(android.location.LocationManager::class.java)?.isLocationEnabled == true
        val batt = ctx.getSystemService(android.os.PowerManager::class.java)?.isIgnoringBatteryOptimizations(ctx.packageName) == true
        return listOf(
            Result("Bluetooth on", bt, if (bt) "On" else "Turn on Bluetooth: the bike and your phone pair over it."),
            Result("Wi-Fi on", wifi, if (wifi) "On" else "Turn on Wi-Fi on this phone (it doesn't need to join a network)."),
            Result("Location on", loc, if (loc) "On" else "Turn on Location: Android needs it to start the bike Wi-Fi."),
            Result("Battery unrestricted", batt, if (batt) "Apex can run with the screen locked"
                else "Settings → Apps → Apex → Battery → Unrestricted, or the bike Wi-Fi may stop."),
        )
    }

    fun run(ctx: android.content.Context): List<Result> {
        val out = ArrayList<Result>(setup(ctx))
        val bt = BikeState.connected
        out += Result("Bluetooth link", bt,
            if (bt) "Connected to your main phone"
            else "Not connected. Open Apex on the main phone. If it keeps failing, forget the bike there and pair again.")

        val wifiProblem = BikeState.wifiProblem
        val myIp = runCatching {
            NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && it.name.startsWith("p2p") }
                .flatMap { it.inetAddresses.toList() }.filterIsInstance<java.net.Inet4Address>()
                .firstNotNullOfOrNull { it.hostAddress }
        }.getOrNull()
        val wifiOk = wifiProblem == "" && myIp != null
        out += Result("Bike Wi-Fi", wifiOk, when {
            wifiOk -> "Running on $myIp"
            !bt -> "Starts once the Bluetooth link is up"
            !wifiProblem.isNullOrEmpty() -> wifiProblem
            else -> "Not running yet. Tap Restart bike Wi-Fi below."
        })

        val info = BikeState.projection
        val prefix = myIp?.substringBeforeLast('.')?.plus(".")
        val onNet = info?.hosts?.filter { prefix != null && it.startsWith(prefix) }.orEmpty()
        out += Result("Main phone's address", info != null && onNet.isNotEmpty(), when {
            info == null -> "The main phone isn't sharing its apps yet. On the main phone: Setup → Apps on the bike."
            onNet.isEmpty() -> "It sent ${info.hosts.joinToString()}, which isn't on the bike Wi-Fi. The main phone may be on another Wi-Fi."
            else -> onNet.joinToString()
        })

        // the real test: can this phone open the video connection right now?
        val reach = onNet.firstNotNullOfOrNull { host ->
            val t0 = System.nanoTime()
            runCatching { Socket().use { it.connect(InetSocketAddress(host, info!!.port), 3000) } }
                .map { (System.nanoTime() - t0) / 1_000_000 }.getOrNull()?.let { host to it }
        }
        out += Result("Video connection", reach != null, when {
            reach != null -> "Reached ${reach.first} in ${reach.second} ms"
            onNet.isEmpty() -> "Needs the address above first"
            else -> "Can't open a connection. Tap Restart bike Wi-Fi below."
        })

        val nav = BikeState.nav
        out += Result("Turn-by-turn", nav != null,
            if (nav != null) "Getting turns from Google Maps"
            else "No navigation right now. Start a route in Google Maps on the main phone.")
        return out
    }
}
