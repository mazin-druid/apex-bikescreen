package dev.bikescreen

import android.annotation.SuppressLint
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.LocationListener
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.round

/**
 * Just this phone: Google Maps on the handlebar, Apex alongside it. Records the ride the way the bike
 * screen does and floats a small bubble over Maps with speed, lean and ride time.
 */
class SoloRideService : Service() {
    companion object {
        var running = false
            private set
    }

    private val main = Handler(Looper.getMainLooper())
    private val recorder = RideRecorder()
    private val leanEst = LeanEstimator()
    private var kmh = 0
    private var lastGyroNs = 0L
    private var window: LinearLayout? = null
    private lateinit var speed: TextView
    private lateinit var detail: TextView
    private lateinit var menu: LinearLayout
    private lateinit var lp: WindowManager.LayoutParams

    /** The overlay window wraps its content, so it's re-laid out whenever the menu opens or closes. */
    private fun showMenu(on: Boolean) {
        menu.visibility = if (on) View.VISIBLE else View.GONE
        window?.let { runCatching { getSystemService(WindowManager::class.java).updateViewLayout(it, lp) } }
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP_ACTION) { stop(); return START_NOT_STICKY }
        if (running) return START_NOT_STICKY
        startForeground(3, serviceNotification("Recording your ride"), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        running = true
        val prefs = getSharedPreferences("bikescreen", MODE_PRIVATE)
        prefs.getString("leanUp", null)?.split(',')?.mapNotNull { it.toFloatOrNull() }?.takeIf { it.size == 3 }
            ?.let { leanEst.setUp(it.toFloatArray()) }
        recorder.begin(RideProfile.of(prefs.getString("rideProfile", null)))
        startGps()
        val sm = getSystemService(SensorManager::class.java)
        for (type in intArrayOf(Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GYROSCOPE)) {
            sm?.getDefaultSensor(type)?.let { sm.registerListener(sensors, it, SensorManager.SENSOR_DELAY_GAME, main) }
        }
        showBubble()
        main.post(tick)
        if (BuildConfig.DEBUG) { // bench test: adb shell am broadcast -a dev.bikescreen.SIM --ei kmh 30
            val f = android.content.IntentFilter("dev.bikescreen.SIM")
            if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(simulator, f, android.Manifest.permission.DUMP, main, RECEIVER_EXPORTED)
            else registerReceiver(simulator, f, android.Manifest.permission.DUMP, main)
        }
        return START_NOT_STICKY
    }

    private var simulating = false
    private val simulator = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: Intent) {
            if (i.hasExtra("kmh")) { simulating = true; kmh = i.getIntExtra("kmh", 0) }
        }
    }

    private val gps = LocationListener { l ->
        if (!simulating) kmh = if (l.hasSpeed()) (l.speed * 3.6f).toInt() else kmh
        recorder.location(l.latitude, l.longitude, if (l.hasAltitude()) l.altitude else null,
            if (l.hasAccuracy()) l.accuracy else 99f, kmh)
    }

    @SuppressLint("MissingPermission") // Start ride only runs once location is granted
    private fun startGps() {
        runCatching {
            getSystemService(LocationManager::class.java)
                .requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, gps, main.looper)
        }
    }

    private val sensors = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val v = e.values
            if (e.sensor.type == Sensor.TYPE_ACCELEROMETER) { leanEst.onAccel(v[0], v[1], v[2]); return }
            val dt = if (lastGyroNs == 0L) 0f else (e.timestamp - lastGyroNs) / 1e9f
            lastGyroNs = e.timestamp
            val was = leanEst.calibrated
            leanEst.onGyro(v[0], v[1], v[2], dt, kmh / 3.6f)
            if (!leanEst.calibrated) return
            if (!was) leanEst.upVector?.let { u ->
                getSharedPreferences("bikescreen", MODE_PRIVATE).edit().putString("leanUp", u.joinToString(",")).apply()
            }
            recorder.lean(leanEst.lean)
        }
        override fun onAccuracyChanged(s: Sensor?, a: Int) = Unit
    }

    private val tick = object : Runnable {
        override fun run() {
            recorder.tick(kmh, SystemClock.elapsedRealtime())
            speed.text = kmh.toString()
            val min = (System.currentTimeMillis() - recorder.start) / 60_000
            val lean = if (leanEst.calibrated) {
                val d = abs(round(leanEst.lean).toInt())
                when { leanEst.lean <= -1f -> "◀ $d°"; leanEst.lean >= 1f -> "$d° ▶"; else -> "0°" }
            } else null
            detail.text = listOfNotNull(lean, "%d:%02d".format(min / 60, min % 60)).joinToString("  ")
            main.postDelayed(this, 1000)
        }
    }

    /** Glass bubble over Maps: drag it anywhere (it settles on the nearer side), tap for its menu. */
    @SuppressLint("ClickableViewAccessibility")
    private fun showBubble() {
        val wm = getSystemService(WindowManager::class.java)
        lp = WindowManager.LayoutParams(-2, -2, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0; y = resources.displayMetrics.heightPixels / 3
        }
        speed = text(30f, bold = true).apply { gravity = Gravity.CENTER; text = "0" }
        detail = text(12f, Palette.DIM).apply { gravity = Gravity.CENTER }
        val bubble = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = sheet(52) // near-solid: readable over the map
            addView(speed)
            addView(text(11f, Palette.DIM).apply { text = "km/h"; gravity = Gravity.CENTER })
            addView(detail)
        }
        menu = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(6), 0, 0)
            addView(pill("Stop ride", Palette.SIGN, 15f, Palette.INK) { stop() }, LinearLayout.LayoutParams(dp(132), -2))
            addView(pill("Open Apex", Palette.GLASS, 15f) {
                showMenu(false)
                startActivity(Intent(this@SoloRideService, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }, LinearLayout.LayoutParams(dp(132), -2).apply { topMargin = dp(6) })
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(bubble, LinearLayout.LayoutParams(dp(104), dp(104)))
            addView(menu, LinearLayout.LayoutParams(-2, -2)) // its own width, so the window grows to fit it
        }
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var moved = false
        bubble.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y; moved = false }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(e.rawX - downX) > slop || abs(e.rawY - downY) > slop) moved = true
                    if (moved) { lp.x = startX + (e.rawX - downX).toInt(); lp.y = startY + (e.rawY - downY).toInt(); wm.updateViewLayout(root, lp) }
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) showMenu(menu.visibility != View.VISIBLE)
                    else {
                        val w = resources.displayMetrics.widthPixels
                        lp.x = if (lp.x + root.width / 2 < w / 2) 0 else w - root.width
                        wm.updateViewLayout(root, lp)
                    }
                }
            }
            true
        }
        runCatching { wm.addView(root, lp); window = root }
    }

    /** Save the ride (a minute or more of moving) and open its report in Apex. */
    private fun stop() {
        if (!running) { stopSelf(); return }
        val ride = recorder.end()
        if (ride == null) Toast.makeText(this, "Ride under a minute: not saved", Toast.LENGTH_SHORT).show()
        else Thread {
            RideLog.save(applicationContext, ride.first, ride.second)
            main.post {
                startActivity(Intent(this, MainActivity::class.java).putExtra("report", ride.first.start)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
            }
        }.start()
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        main.removeCallbacks(tick)
        runCatching { unregisterReceiver(simulator) }
        getSystemService(LocationManager::class.java)?.removeUpdates(gps)
        getSystemService(SensorManager::class.java)?.unregisterListener(sensors)
        window?.let { runCatching { getSystemService(WindowManager::class.java).removeView(it) } }
        window = null
        super.onDestroy()
    }
}
