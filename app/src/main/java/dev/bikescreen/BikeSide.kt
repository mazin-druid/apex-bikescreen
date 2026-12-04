package dev.bikescreen

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.provider.Settings
import java.security.SecureRandom

/**
 * BIKE phone: a Bluetooth server that announces "I'm a bike screen called <name>".
 * The main phone picks it from a list and connects. Everything runs on the main thread.
 */
@SuppressLint("MissingPermission") // MainActivity requests permissions before starting this
class BikeLinkService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var bt: BluetoothManager
    private var server: BluetoothGattServer? = null
    private lateinit var commandChar: BluetoothGattCharacteristic
    private var phone: BluetoothDevice? = null // the connected main phone
    private var payload = 20
    private val outbox = ArrayDeque<String>()
    /** Ride slices for the main phone: sent only when no button press is waiting. */
    private val rideBox = ArrayDeque<String>()
    private var inFlight = false // one notification at a time
    private var advertising = false

    /** "I'm alive" every 5 s while linked, so the main phone notices if this app goes away. */
    private val ping = object : Runnable {
        override fun run() {
            if (phone != null && "PING" !in outbox) { outbox.add("PING"); pump() }
            handler.postDelayed(this, 5000)
        }
    }

    override fun onBind(intent: Intent?) = null

    /** "Stop" in the notification: drop the link and the bike Wi-Fi, and leave the dashboard. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP_ACTION) { BikeState.exit?.invoke(); stopSelf(); return START_NOT_STICKY }
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onCreate() {
        super.onCreate()
        startForeground(2, serviceNotification("Starting…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        bt = getSystemService(BluetoothManager::class.java)
        BikeState.name = screenName()
        handler.postDelayed(ping, 5000)
        AppStore.init(this)
        BikeState.send = { cmd ->
            if (outbox.size < 10) outbox.add(cmd) // ignore button mashing while disconnected
            pump()
        }
        registerReceiver(btState, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
        BikeState.restartWifi = { if (BikeState.connected) { BikeWifi.stop(); startWifi() } }
        BikeState.syncRides = { handler.post { syncRides() } }
        if (bt.adapter?.isEnabled == true) openServer() else status("Turn on Bluetooth")
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        runCatching { unregisterReceiver(btState) }
        stopAdvertising()
        BikeWifi.stop()
        BikeState.restartWifi = null
        BikeState.wifiProblem = null
        server?.close()
        server = null
        BikeState.send = null
        BikeState.syncRides = null
        BikeState.connected = false
        BikeState.status = "Stopped"
        BikeState.changed()
        super.onDestroy()
    }

    /** Start (or restart) the bike Wi-Fi; a few retries, because ColorOS often says BUSY at first. */
    private fun startWifi(attempt: Int = 1) {
        BikeState.wifiProblem = null; BikeState.changed()
        BikeWifi.start(this, { name, pass ->
            BikeState.wifiProblem = ""
            BikeState.changed()
            BikeState.send?.invoke("H|$name|$pass")
        }, { why ->
            if (attempt < 3 && BikeWifi.retryable(why)) {
                handler.postDelayed({ startWifi(attempt + 1) }, 2000L * attempt)
            } else {
                BikeState.wifiProblem = why
                BikeState.changed()
            }
        })
    }

    private fun status(text: String) {
        BikeState.status = text
        BikeState.changed()
        getSystemService(NotificationManager::class.java).notify(2, serviceNotification(text))
    }

    /** The phone's own name (Settings → About), e.g. "Redmi K20 Pro". */
    private fun screenName() =
        (Settings.Global.getString(contentResolver, Settings.Global.DEVICE_NAME) ?: Build.MODEL).trim()

    /** A random id made once, so the main phone recognises this screen even when Bluetooth addresses rotate. */
    private fun screenId(): ByteArray = screenIdHex(this).chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun openServer() {
        val s = bt.openGattServer(this, callback) ?: return status("Could not start Bluetooth")
        server = s
        // *_ENCRYPTED permissions force pairing, so strangers can't connect or answer your calls.
        val state = BluetoothGattCharacteristic(
            Protocol.STATE,
            BluetoothGattCharacteristic.PROPERTY_WRITE,
            BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED
        )
        commandChar = BluetoothGattCharacteristic(
            Protocol.COMMAND,
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED
        )
        commandChar.addDescriptor(
            BluetoothGattDescriptor(
                Protocol.CCCD,
                BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED or BluetoothGattDescriptor.PERMISSION_WRITE_ENCRYPTED
            )
        )
        val service = BluetoothGattService(Protocol.SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        service.addCharacteristic(state)
        service.addCharacteristic(commandChar)
        s.addService(service) // announcing starts in onServiceAdded
    }

    private val callback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            handler.post {
                // A link left over from before this app (re)started has no subscription on our new
                // server, so the main phone would think it is connected while we wait forever.
                // Drop it; the main phone sees the disconnect and reconnects cleanly.
                runCatching {
                    bt.getConnectedDevices(BluetoothProfile.GATT_SERVER).forEach { server?.cancelConnection(it) }
                }
                startAdvertising()
            }
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            if (newState != BluetoothProfile.STATE_DISCONNECTED) return
            handler.post { if (device == phone) lost() }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            handler.post { payload = mtu - 3 }
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?
        ) {
            if (responseNeeded) server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
            val on = value?.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == true
            handler.post {
                if (on) {
                    phone = device
                    inFlight = false
                    stopAdvertising() // saves battery; starts again when the phone leaves
                    BikeState.connected = true
                    status("Connected")
                    BikeState.send?.invoke("APPS") // refresh the main phone's app list every connection
                    syncRides() // and hand over any rides it hasn't got
                    // start the private Wi-Fi and hand its details to the main phone (like a car unit)
                    startWifi()
                    pump()
                } else if (device == phone) {
                    lost()
                }
            }
        }

        override fun onDescriptorReadRequest(
            device: BluetoothDevice, requestId: Int, offset: Int, descriptor: BluetoothGattDescriptor
        ) {
            server?.sendResponse(
                device, requestId, BluetoothGatt.GATT_SUCCESS, 0, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            )
        }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice, requestId: Int, offset: Int, characteristic: BluetoothGattCharacteristic
        ) {
            server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, ByteArray(0))
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice, requestId: Int, characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?
        ) {
            if (responseNeeded) server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
            val msg = value?.toString(Charsets.UTF_8) ?: return
            // "A|<start>": the main phone saved that ride (only then is it off the to-send list)
            if (msg.startsWith("Y|")) { handler.post { syncRides() }; return } // Sync tapped on the main phone
            if (msg.startsWith("A|")) { msg.substring(2).toLongOrNull()?.let { a -> handler.post { if (a > syncedUpTo) syncedUpTo = a } }; return }
            if (characteristic.uuid == Protocol.STATE && msg.isNotEmpty()) handler.post { if (!AppStore.handle(msg)) BikeState.apply(msg) }
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            handler.post {
                handler.removeCallbacks(unstick)
                inFlight = false
                pump()
            }
        }
    }

    /** The main phone went away (out of range, Disconnect, Bluetooth off). */
    private fun lost() {
        phone = null
        inFlight = false
        outbox.clear()
        rideBox.clear() // unsent rides go again next connection
        BikeState.connected = false
        BikeState.call = null // don't leave a stale call screen up
        BikeState.speed = null // nor a speed from before the link dropped
        status("Waiting for your phone")
        startAdvertising()
    }

    private val unstick = Runnable { inFlight = false; pump() }

    private var syncedUpTo: Long
        get() = getSharedPreferences("bikescreen", MODE_PRIVATE).getLong("ridesAcked", 0)
        set(v) { getSharedPreferences("bikescreen", MODE_PRIVATE).edit().putLong("ridesAcked", v).apply() }

    /** Queue every ride newer than the last one the main phone got, as "R|start|i|n|base64" slices. */
    private fun syncRides() {
        if (phone == null || rideBox.isNotEmpty()) return
        val slice = payload - 32 // room for "R|<start>|i|n|"
        if (slice < 40) { handler.postDelayed({ syncRides() }, 3000); return } // MTU not agreed yet: try again shortly
        RideLog.all(this).filter { it.start > syncedUpTo }.sortedBy { it.start }.forEach { r ->
            val parts = IconChunks.split(RideLog.pack(this, r), slice)
            parts.forEachIndexed { i, d -> rideBox.add("R|${r.start}|$i|${parts.size}|$d") }
        }
        pump()
    }

    /** Send the next button press to the main phone. */
    @Suppress("DEPRECATION")
    private fun pump() {
        val s = server ?: return
        val d = phone ?: return
        if (inFlight) return
        val cmd = outbox.removeFirstOrNull() ?: rideBox.removeFirstOrNull() ?: return
        val bytes = Protocol.fit(cmd, payload)
        inFlight = if (Build.VERSION.SDK_INT >= 33) {
            s.notifyCharacteristicChanged(d, commandChar, false, bytes) == BluetoothStatusCodes.SUCCESS
        } else {
            commandChar.value = bytes
            s.notifyCharacteristicChanged(d, commandChar, false)
        }
        if (inFlight) handler.postDelayed(unstick, 1500) else pump()
    }

    // ---- announcing ----

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
            handler.post { if (phone == null) status("Waiting for your phone") }
        }

        override fun onStartFailure(errorCode: Int) {
            handler.post { advertising = false; status("Bluetooth announce failed ($errorCode)") }
        }
    }

    private fun startAdvertising() {
        if (advertising || server == null) return
        val adv = bt.adapter?.bluetoothLeAdvertiser ?: return status("Turn on Bluetooth")
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY) // bike phone is on bike power
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(true)
            .build()
        val data = AdvertiseData.Builder()
            .addServiceUuid(ParcelUuid(Protocol.SERVICE))
            .setIncludeDeviceName(false)
            .build()
        // id + name go in the scan response, which is sent to phones that are searching
        val reply = AdvertiseData.Builder()
            .addManufacturerData(Protocol.MAKER, screenId() + Protocol.fit(BikeState.name, Protocol.NAME_BYTES))
            .setIncludeDeviceName(false)
            .build()
        adv.startAdvertising(settings, data, reply, advertiseCallback)
        advertising = true
    }

    private fun stopAdvertising() {
        if (!advertising) return
        bt.adapter?.bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback)
        advertising = false
    }

    /** Survive Bluetooth being switched off and on. */
    private val btState = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                BluetoothAdapter.STATE_ON -> if (server == null) openServer()
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                    server?.close()
                    server = null
                    advertising = false
                    if (phone != null) lost()
                    status("Turn on Bluetooth")
                }
            }
        }
    }
}

/** This bike screen's id, made once. Also in the pairing QR, so it exists even before Bluetooth is on. */
fun screenIdHex(ctx: android.content.Context): String {
    val prefs = ctx.getSharedPreferences("bikescreen", android.content.Context.MODE_PRIVATE)
    return prefs.getString("screenId", null) ?: ByteArray(Protocol.ID_BYTES)
        .also { SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(it) }
        .also { prefs.edit().putString("screenId", it).apply() }
}
