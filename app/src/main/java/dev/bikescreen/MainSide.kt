package dev.bikescreen

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.telecom.TelecomManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager

/**
 * MAIN phone: finds bike screens, connects to the one you pick (or a paired one, automatically),
 * writes updates to it and receives its button presses. Everything runs on the main thread.
 */
// MissingPermission: MainActivity requests permissions before starting this. NewApi: main phone only,
// and the main role needs Android 12+ (see showPicker)
@SuppressLint("MissingPermission", "NewApi")
class MainLinkService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var bt: BluetoothManager
    private lateinit var saved: Saved
    private var gatt: BluetoothGatt? = null
    private var gattId: String? = null
    private var stateChar: BluetoothGattCharacteristic? = null
    private var payload = 20 - Link.TAG // max message bytes per write (a sealed packet adds a tag); grows after MTU exchange
    /** Apex's own link (see Link): the bike's key from its QR, this connection's session, and the handshake packet waiting to go. */
    private var bikeKey: String? = null
    private var link: Link? = null
    private var nm = ByteArray(0)
    private var handshake: ByteArray? = null
    private val queue = LinkedHashSet<Char>() // message types waiting to be sent
    private var writing = false // Android allows one GATT operation at a time
    private var retries = 0

    /** The bike says "PING" every 5 s. Silence for 15 s means its app is gone even if Bluetooth looks up. */
    private var lastBikeSeen = 0L
    private var linkedAt = 0L
    private val watchdog = object : Runnable {
        override fun run() {
            if (MainState.connectedId != null && SystemClock.elapsedRealtime() - lastBikeSeen > 15_000) {
                drop("Lost the bike screen, searching…")
            }
            handler.postDelayed(this, 5000)
        }
    }
    private var scanning = false
    private var telephony: TelephonyManager? = null
    private var callWatcher: TelephonyCallback? = null

    override fun onBind(intent: Intent?) = null

    /** "Stop" in the notification: disconnect, give the phone its screen back, and go. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP_ACTION) { ProjectionHost.screen(true); stopSelf(); return START_NOT_STICKY }
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onCreate() {
        super.onCreate()
        // Only claim the location type when allowed — claiming it without permission crashes the service.
        val type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
            (if (hasLocation()) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0)
        startForeground(1, serviceNotification("Starting…"), type)
        MainState.running = true
        if (!MirrorService.running) PhoneRotation.restore(this) // casting that ended in a crash left the phone turned
        bt = getSystemService(BluetoothManager::class.java)
        saved = Saved(this)

        MainState.onChange = { key -> queue.add(key); pump() }
        MainState.connect = { id ->
            saved.pause(id, false)
            MainState.nearby[id]?.let { connect(it, MainState.pairKey.takeIf { MainState.pairId == id }) }
        }
        MainState.disconnect = { id ->
            saved.pause(id, true)
            if (gattId == id) drop("Disconnected")
        }
        MainState.forget = { id -> forget(id) }
        MainState.refreshScan = { updateScan() }
        MainState.kick = { pump() }
        ProjectionHost.hook(this)

        registerReceiver(btState, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
        registerReceiver(battery, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        // Power button pressed twice (sleep → wake) while riding-dark: the rider wants the phone back.
        registerReceiver(powerButton, IntentFilter(Intent.ACTION_SCREEN_ON))
        if (BuildConfig.DEBUG) { // ride simulator for testing on the bench (see `simulator`)
            val f = IntentFilter("dev.bikescreen.SIM")
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(simulator, f, Manifest.permission.DUMP, handler, Context.RECEIVER_EXPORTED)
            else registerReceiver(simulator, f, Manifest.permission.DUMP, handler)
        }
        watchCalls()
        watchSpeed()
        status("Looking for bike screens…")
        updateScan()
        handler.postDelayed(watchdog, 5000)
    }

    private fun hasLocation() =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private var speedListener: android.location.LocationListener? = null

    /** Riding speed from this phone's GPS (already running for navigation): S|kmh, at most once a second. */
    @SuppressLint("MissingPermission")
    private fun watchSpeed() {
        if (!hasLocation()) return
        val lm = getSystemService(android.location.LocationManager::class.java)
        // Standing still, GPS often sends fixes without a speed, or stops sending; either way it's 0,
        // otherwise the bike keeps showing the last moving speed.
        val stale = Runnable { if (!simulating) MainState.publish(Protocol.encode("S", 0)) }
        val listener = android.location.LocationListener { loc ->
            if (simulating) return@LocationListener
            val kmh = if (loc.hasSpeed()) kotlin.math.round(loc.speed * 3.6f).toInt().coerceIn(0, 400) else 0
            MainState.publish(Protocol.encode("S", kmh)) // unchanged values are dropped, so no spam
            handler.removeCallbacks(stale); handler.postDelayed(stale, 5_000)
        }
        runCatching {
            lm.requestLocationUpdates(android.location.LocationManager.GPS_PROVIDER, 1000L, 0f, listener, mainLooper)
            speedListener = listener
        }
    }

    override fun onDestroy() {
        drop("Link is off")
        stopScan()
        handler.removeCallbacksAndMessages(null)
        runCatching { unregisterReceiver(battery) }
        runCatching { unregisterReceiver(powerButton) }
        runCatching { unregisterReceiver(simulator) }
        runCatching { unregisterReceiver(btState) }
        callWatcher?.let { telephony?.unregisterTelephonyCallback(it) }
        speedListener?.let { runCatching { getSystemService(android.location.LocationManager::class.java).removeUpdates(it) } }
        MainWifi.leave(this)
        MainState.apply {
            running = false
            onChange = null; connect = null; disconnect = null; forget = null; refreshScan = null; kick = null
            nearby.clear()
            status = "Link is off"
            changed()
        }
        super.onDestroy()
    }

    /** Debug builds: link events in files/link.log (ColorOS hides app logs). */
    private fun dlog(msg: String) {
        if (BuildConfig.DEBUG) runCatching { java.io.File(filesDir, "link.log").appendText("${System.currentTimeMillis() % 10_000_000} $msg\n") }
    }

    private fun status(text: String) {
        dlog("status: $text")
        MainState.status = text
        MainState.changed()
        getSystemService(NotificationManager::class.java).notify(1, serviceNotification(text))
    }

    // ---- finding bike screens ----

    /** Search while not connected, or while the app is open (to keep the Nearby list fresh). */
    /** Search only while we have no bike. Once connected, scanning stops to save battery. */
    /**
     * Searching: a normal scan. Connected: a low-power one, because the bike only advertises while
     * nobody is connected, so seeing the connected bike advertise means its app restarted (see [seen]).
     */
    private fun updateScan() = when {
        gatt == null -> scan(ScanSettings.SCAN_MODE_BALANCED)
        MainState.connectedId != null -> scan(ScanSettings.SCAN_MODE_LOW_POWER)
        else -> stopScan()
    }

    private var scanMode = -1

    private fun scan(mode: Int) {
        if (scanning && scanMode == mode) return
        stopScan()
        val scanner = bt.adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner ?: return status("Bluetooth is off")
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(Protocol.SERVICE)).build()
        val settings = ScanSettings.Builder().setScanMode(mode).build()
        scanner.startScan(listOf(filter), settings, scanCallback)
        scanning = true
        scanMode = mode
    }

    private fun stopScan() {
        if (!scanning) return
        bt.adapter?.bluetoothLeScanner?.stopScan(scanCallback)
        scanning = false
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, r: ScanResult) {
            val data = r.scanRecord?.getManufacturerSpecificData(Protocol.MAKER) ?: return
            if (data.size < Protocol.ID_BYTES) return
            val id = data.copyOfRange(0, Protocol.ID_BYTES).joinToString("") { "%02x".format(it) }
            val name = String(data, Protocol.ID_BYTES, data.size - Protocol.ID_BYTES, Charsets.UTF_8)
                .ifBlank { "Bike screen" }
            handler.post { seen(Screen(id, name, r.device, r.rssi, SystemClock.elapsedRealtime())) }
        }

        override fun onScanFailed(errorCode: Int) {
            handler.post {
                scanning = false
                status("Search failed ($errorCode), retrying…")
                handler.postDelayed({ updateScan() }, 5000)
            }
        }
    }

    private fun seen(s: Screen) {
        // the connected bike advertising again: its app restarted and our link is a dead one. Hang up now
        // (not after the 15 s heartbeat), and give the old radio link a moment to close before reconnecting.
        if (s.id == MainState.connectedId && SystemClock.elapsedRealtime() - linkedAt > 5000) {
            dlog("connected bike is advertising: it restarted")
            quietUntil = SystemClock.elapsedRealtime() + 3000
            drop("Bike screen restarted, reconnecting…")
        }
        val before = MainState.nearby[s.id]
        MainState.nearby[s.id] = s
        // redraw only when something visible changed, not on every radio packet
        if (before == null || before.name != s.name || s.seenAt - before.seenAt > 2000) MainState.changed()
        if (gatt == null && s.id == MainState.pairId) { MainState.pairId = null; saved.pause(s.id, false); connect(s, MainState.pairKey) }
        if (gatt == null && s.id in saved.all() && s.id !in saved.paused() && SystemClock.elapsedRealtime() >= quietUntil) connect(s)
    }

    // ---- connecting ----

    /** [scanned]: the key from the bike's QR; otherwise the one saved when it was first scanned. */
    private fun connect(s: Screen, scanned: String? = null) {
        if (gatt != null) return
        bikeKey = scanned ?: saved.all()[s.id]?.key?.takeIf { it.isNotEmpty() } ?: return status("Scan the code on ${s.name} to connect")
        gattId = s.id
        MainState.connectingId = s.id
        status("Connecting to ${s.name}…")
        dlog("connect ${s.device.address} rssi=${s.rssi} age=${SystemClock.elapsedRealtime() - s.seenAt}")
        val g = s.device.connectGatt(this, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        gatt = g
        updateScan()
        // never sit on "Connecting…"
        handler.postDelayed({ if (gatt === g && MainState.connectedId == null) drop("Couldn't connect. Try again.") }, 20_000)
    }

    /** Close the connection. Paired screens are picked up again automatically unless paused. */
    private fun drop(why: String) {
        ProjectionHost.screen(true) // bike gone: give the rider their phone screen back
        val g = gatt ?: return
        android.util.Log.i("BikeScreen", "link dropped: $why")
        g.disconnect()
        g.close()
        gatt = null
        gattId = null
        stateChar = null
        link = null
        handshake = null
        writing = false
        retries = 0
        MainState.bulk.clear()
        payload = 20 - Link.TAG
        MainState.payload = payload
        MainState.connectedId = null
        MainState.connectingId = null
        status(why)
        updateScan()
    }

    /** Its key goes with it: using that bike again means scanning its code again. */
    private fun forget(id: String) {
        if (gattId == id) drop("Forgot screen")
        saved.remove(id)
        saved.pause(id, false)
        MainState.changed()
    }

    private fun linked(g: BluetoothGatt) {
        val id = gattId ?: return
        val name = MainState.nearby[id]?.name ?: saved.all()[id]?.name ?: "Bike screen"
        saved.put(id, name, g.device.address, bikeKey ?: return)
        if (MainState.pairId == id) MainState.pairId = null
        MainState.connectingId = null
        MainState.connectedId = id
        lastBikeSeen = SystemClock.elapsedRealtime()
        linkedAt = lastBikeSeen
        status("Connected to $name")
        ProjectionHost.advertise() // fresh IP/secret before the snapshot goes out
        queue.addAll(MainState.latest.keys) // full snapshot
        NavArrow.resend() // the turn arrow too: anything queued before the link came up was dropped
        pump()
        updateScan()
    }

    private var mtuWait: BluetoothGatt? = null
    private var discovering: BluetoothGatt? = null
    /** No automatic reconnect before this: lets a dead radio link really close first. */
    private var quietUntil = 0L

    /**
     * Find the bike's service, fresh: a restarted bike app registers it again, so Android's cached copy
     * is stale. On the radio link left over from before the restart the bike never answers at all, and
     * reconnecting straight away lands on that same link again: so hang up, wait for it to close, retry.
     */
    private fun discover(g: BluetoothGatt) {
        mtuWait = null
        discovering = g
        runCatching { g.javaClass.getMethod("refresh").invoke(g) }
        g.discoverServices()
        handler.postDelayed({
            if (gatt === g && discovering === g) {
                dlog("services: no answer, closing the old link")
                quietUntil = SystemClock.elapsedRealtime() + 3000
                drop("Reconnecting…")
            }
        }, 4000)
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            handler.post {
                dlog("state status=$status new=$newState current=${g === gatt}")
                if (g !== gatt) return@post
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    // After the bike app restarts, the radio link underneath is often still up: Android
                    // reports "connected" at once, and the bike never answers a second MTU request on it
                    // (it's agreed once per link). Waiting for that answer stalled every reconnect.
                    mtuWait = g
                    if (!g.requestMtu(247)) discover(g)
                    else handler.postDelayed({
                        if (gatt === g && mtuWait === g) { dlog("mtu: no answer, going on"); discover(g) }
                    }, 1500)
                } else {
                    drop("Lost connection, searching…")
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            handler.post {
                dlog("mtu $mtu status=$status")
                if (g !== gatt || mtuWait !== g) return@post
                if (status == BluetoothGatt.GATT_SUCCESS) { payload = mtu - 3 - Link.TAG; MainState.payload = payload }
                discover(g)
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            handler.post {
                dlog("services status=$status found=${g.getService(Protocol.SERVICE) != null}")
                if (discovering === g) discovering = null
                if (g === gatt) subscribe(g)
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            handler.post {
                dlog("subscribed status=$status")
                if (g !== gatt) return@post
                when {
                    status == BluetoothGatt.GATT_SUCCESS -> { // subscribed: start the handshake (see Link)
                        retries = 0; writing = false
                        nm = Link.random16()
                        handshake = byteArrayOf(Link.HELLO) + nm
                        pump()
                    }
                    retries++ < 3 -> handler.postDelayed({ if (gatt === g) subscribe(g) }, 1000)
                    else -> drop("Couldn't connect. Try again.")
                }
            }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            handler.post { handler.removeCallbacks(unstick); writing = false; pump() }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            val v = value.copyOf()
            handler.post { if (g === gatt) received(g, v) }
        }

        @Deprecated("Android 12 and older")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT >= 33) return
            val v = c.value.copyOf()
            handler.post { if (g === gatt) received(g, v) }
        }
    }

    /** Everything the bike sends: its handshake reply, then sealed messages. */
    private fun received(g: BluetoothGatt, value: ByteArray) {
        val l = link
        if (l == null) {
            dlog("handshake reply ${value.size} bytes")
            val k = bikeKey ?: return
            if (value.size != 33 || value[0] != Link.REPLY) return
            val nb = value.copyOfRange(1, 17)
            if (!java.security.MessageDigest.isEqual(value.copyOfRange(17, 33), Link.proof(Link.unhex(k), "bike", nm, nb))) {
                // the bike's key changed (its app was reinstalled or its data cleared): its new QR is needed
                gattId?.let { saved.pause(it, true) }
                return drop("That bike screen has a new code. Scan it again.")
            }
            link = Link(Link.unhex(k), nm, nb, isMain = true)
            handshake = byteArrayOf(Link.PROOF) + Link.proof(Link.unhex(k), "main", nm, nb)
            linked(g) // the proof goes out first: pump sends the handshake packet before anything sealed
            return
        }
        // one packet that doesn't open means the counters disagree: reconnecting starts afresh
        val cmd = l.open(value)?.toString(Charsets.UTF_8)
            ?: return drop("Reconnecting… (a ${value.size}-byte packet didn't open)")
        lastBikeSeen = SystemClock.elapsedRealtime() // anything from the bike proves it's alive
        if (cmd == "PING") return
        if (cmd.startsWith("R|")) { rideSlice(cmd); return }
        if (cmd.startsWith("H|")) {
            val p = cmd.split('|')
            if (p.size >= 3) MainWifi.join(this, p[1], p[2]) { handler.post { ProjectionHost.advertise() } }
            return
        }
        if (cmd in Protocol.COMMANDS || AppMessages.parseOpen(cmd) != null) Commands.run(this, cmd)
    }

    private val rides = IconChunks.Assembler()

    /** A ride from the bike, slice by slice; saved here once whole (viewed and shared from this phone). */
    private fun rideSlice(cmd: String) {
        val p = cmd.split('|')
        if (p.size < 5) return
        val part = AppMessages.IconPart(p[1], p[2].toIntOrNull() ?: return, p[3].toIntOrNull() ?: return, p[4])
        val bytes = rides.add(part) ?: return
        Thread {
            val r = RideLog.unpack(this, bytes) ?: return@Thread
            handler.post {
                MainState.publish("A|${r.start}") // receipt: the bike stops resending it
                MainState.changed() // the Rides tab refreshes
            }
        }.start()
    }

    /** Ask for button presses; the handshake starts once the bike has the subscription. */
    @Suppress("DEPRECATION")
    private fun subscribe(g: BluetoothGatt) {
        val service = g.getService(Protocol.SERVICE) ?: return drop("Not a bike screen")
        val state = service.getCharacteristic(Protocol.STATE) ?: return drop("Not a bike screen")
        val command = service.getCharacteristic(Protocol.COMMAND) ?: return drop("Not a bike screen")
        val cccd = command.getDescriptor(Protocol.CCCD) ?: return drop("Not a bike screen")
        stateChar = state
        g.setCharacteristicNotification(command, true)
        writing = true
        val on = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(cccd, on) else { cccd.value = on; g.writeDescriptor(cccd) }
    }

    /** If Android never confirms a write, don't stay stuck forever. */
    private val unstick = Runnable { writing = false; pump() }

    /** Send the next waiting update, one at a time. */
    @Suppress("DEPRECATION")
    private fun pump() {
        val g = gatt ?: return
        val c = stateChar ?: return
        if (writing) return
        handshake?.let { hs -> // unsealed, and before anything else
            if (write(g, c, hs)) handshake = null else handler.postDelayed({ pump() }, 100)
            return
        }
        val l = link ?: return
        if (MainState.connectedId == null) return
        // live updates (music, calls, turns) always go before bulk app-list traffic
        val key = queue.firstOrNull()
        val msg: String
        if (key != null) {
            queue.remove(key)
            msg = MainState.latest[key] ?: return pump()
        } else {
            msg = MainState.bulk.removeFirstOrNull() ?: return
        }
        if (!write(g, c, l.seal(Protocol.fit(msg, payload)))) { // radio busy: put it back and retry shortly
            l.undo()
            if (key != null) queue.add(key) else MainState.bulk.addFirst(msg)
            handler.postDelayed({ pump() }, 100)
        }
    }

    @Suppress("DEPRECATION")
    private fun write(g: BluetoothGatt, c: BluetoothGattCharacteristic, bytes: ByteArray): Boolean {
        val type = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        writing = if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(c, bytes, type) == BluetoothStatusCodes.SUCCESS
        } else {
            c.writeType = type
            c.value = bytes
            g.writeCharacteristic(c)
        }
        if (writing) handler.postDelayed(unstick, 3000)
        return writing
    }

    // ---- phone events ----

    /** Survive Bluetooth being switched off and on. */
    private val btState = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                BluetoothAdapter.STATE_ON -> { status("Looking for bike screens…"); updateScan() }
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                    scanning = false
                    MainState.nearby.clear()
                    drop("Bluetooth is off")
                    status("Bluetooth is off")
                }
            }
        }
    }

    /**
     * Debug-only ride simulator, driven from the PC:  adb shell am broadcast -a dev.bikescreen.SIM
     *   --ei kmh 45                      fake speed (real GPS is ignored until  --ez gps true)
     *   --es nav "200 m|Turn right onto Main St"   fake next turn;   --ez navoff true  ends it
     *   --ei lean -30                    fake lean angle, left negative;   --ez leanoff true  back to auto
     * Needs the DUMP permission to send, which the adb shell has and normal apps don't.
     */
    @Volatile private var simulating = false
    private val simulator = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.hasExtra("kmh")) {
                simulating = true
                MainState.publish(Protocol.encode("S", i.getIntExtra("kmh", 0).coerceIn(0, 400)))
            }
            i.getStringExtra("nav")?.let {
                val p = it.split('|')
                MainState.publish(Protocol.encode("N", p.getOrElse(0) { "" }, p.getOrElse(1) { "" }))
            }
            if (i.getBooleanExtra("navoff", false)) MainState.publish("n")
            if (i.hasExtra("lean")) MainState.publish(Protocol.encode("A", i.getIntExtra("lean", 0).coerceIn(-60, 60)))
            if (i.getBooleanExtra("leanoff", false)) MainState.publish("a")
            if (i.getBooleanExtra("gps", false)) simulating = false
        }
    }

    private val powerButton = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (ProjectionHost.isDark) ProjectionHost.screen(true)
        }
    }

    private val battery = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val (pct, charging) = batteryOf(i)
            MainState.publish(Protocol.encode("B", pct, if (charging) 1 else 0))
        }
    }

    private fun watchCalls() {
        if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return
        val tm = getSystemService(TelephonyManager::class.java)
        val watcher = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
            override fun onCallStateChanged(state: Int) {
                CallInfo.state = state
                if (state == TelephonyManager.CALL_STATE_IDLE) CallInfo.name = ""
                CallInfo.publish()
            }
        }
        tm.registerTelephonyCallback(mainExecutor, watcher)
        telephony = tm
        callWatcher = watcher
    }
}

/** Call state from the phone system + caller name from the dialer's notification. */
object CallInfo {
    var state = TelephonyManager.CALL_STATE_IDLE
    var name = ""

    fun publish() = MainState.publish(
        when (state) {
            TelephonyManager.CALL_STATE_RINGING -> Protocol.encode("C", name.ifEmpty { "Incoming call" }, "r")
            TelephonyManager.CALL_STATE_OFFHOOK -> Protocol.encode("C", name.ifEmpty { "On call" }, "a")
            else -> "c"
        }
    )
}

/** Button presses coming from the bike screen. */
object Commands {
    @Suppress("DEPRECATION") // acceptRingingCall/endCall still work with ANSWER_PHONE_CALLS
    @SuppressLint("MissingPermission")
    fun run(ctx: Context, cmd: String) {
        val controller = PhoneListener.controller
        val media = controller?.transportControls
        when (cmd) {
            "PLAY" -> if (controller?.playbackState?.state == PlaybackState.STATE_PLAYING) media?.pause() else media?.play()
            "NEXT" -> media?.skipToNext()
            "PREV" -> media?.skipToPrevious()
            "VUP", "VDN" -> {
                val stream = if (CallInfo.state == TelephonyManager.CALL_STATE_IDLE) AudioManager.STREAM_MUSIC
                else AudioManager.STREAM_VOICE_CALL
                val dir = if (cmd == "VUP") AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
                ctx.getSystemService(AudioManager::class.java).adjustStreamVolume(stream, dir, 0)
            }
            "ANS", "END" -> {
                if (ctx.checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) != PackageManager.PERMISSION_GRANTED) return
                val telecom = ctx.getSystemService(TelecomManager::class.java)
                if (cmd == "ANS") telecom.acceptRingingCall() else telecom.endCall()
            }
            "APPS" -> AppSource.send(ctx)
            "DARK" -> ProjectionHost.screen(false)   // bike: black out the phone while riding
            "LIGHT" -> ProjectionHost.screen(true)
            // The bike opens apps over the video link; this only fires when that link isn't up yet.
            else -> AppMessages.parseOpen(cmd)?.let {
                if (!ProjectionHost.running) {
                    // helper first (panel can go off); Mirror if it can't start
                    if (ProjectionHost.useHelper(ctx)) ProjectionHost.start(ctx) { MirrorActivity.ask(ctx) } else MirrorActivity.ask(ctx)
                }
            }
        }
    }
}

/**
 * MAIN phone: with notification access this can see every app's music session
 * (Spotify, ReVanced, …), Google Maps' turn-by-turn notification and caller names.
 */
class PhoneListener : NotificationListenerService() {
    companion object {
        const val MAPS = "com.google.android.apps.maps"
        var controller: MediaController? = null
            private set
    }

    private lateinit var sessions: MediaSessionManager
    private val component by lazy { ComponentName(this, PhoneListener::class.java) }

    private val sessionsChanged = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        pick(list ?: emptyList())
    }

    private val mediaCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = publishMedia()
        override fun onPlaybackStateChanged(state: PlaybackState?) = publishMedia()
        override fun onSessionDestroyed() = pick(sessions.getActiveSessions(component))
    }

    override fun onListenerConnected() {
        sessions = getSystemService(MediaSessionManager::class.java)
        sessions.addOnActiveSessionsChangedListener(sessionsChanged, component)
        pick(sessions.getActiveSessions(component))
        activeNotifications?.forEach { onNotificationPosted(it) }
    }

    override fun onListenerDisconnected() {
        if (::sessions.isInitialized) sessions.removeOnActiveSessionsChangedListener(sessionsChanged)
        controller?.unregisterCallback(mediaCallback)
        controller = null
    }

    /** Follow whichever app is playing (or the most recent one). */
    private fun pick(list: List<MediaController>) {
        val best = list.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: list.firstOrNull()
        if (best?.sessionToken != controller?.sessionToken) {
            controller?.unregisterCallback(mediaCallback)
            controller = best
            best?.registerCallback(mediaCallback)
        }
        publishMedia()
    }

    private fun publishMedia() {
        val c = controller ?: return MainState.publish(Protocol.encode("M", "", "", 0))
        val m = c.metadata
        MainState.publish(
            Protocol.encode(
                "M",
                m?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "",
                m?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: "",
                if (c.playbackState?.state == PlaybackState.STATE_PLAYING) 1 else 0,
                c.packageName
            )
        )
        CoverArt.send(m)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val n = sbn.notification
        val title = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
        val text = n.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""
        when {
            sbn.packageName == MAPS && sbn.isOngoing -> {
                // the arrow Maps draws is the same in every language: send it, and the direction its shape points
                val arrow = NavArrow.from(this, n)
                val kind = Maneuver.kind(text).takeIf { it != Maneuver.Kind.NONE }
                    ?: Maneuver.kind(title).takeIf { it != Maneuver.Kind.NONE }
                    ?: arrow?.second ?: Maneuver.Kind.NONE
                MainState.publish(Protocol.encode("N", title, text, kind.name))
                arrow?.first?.let { NavArrow.send(it) }
            }
            n.category == Notification.CATEGORY_CALL && title.isNotEmpty() -> {
                CallInfo.name = title
                if (CallInfo.state != TelephonyManager.CALL_STATE_IDLE) CallInfo.publish()
            }
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.packageName == MAPS && sbn.isOngoing) { MainState.publish("n"); NavArrow.reset() }
    }
}
