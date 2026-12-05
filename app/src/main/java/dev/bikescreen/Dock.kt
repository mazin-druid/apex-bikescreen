package dev.bikescreen

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextClock
import android.widget.TextView
import android.widget.Toast

/**
 * BIKE phone — the riding experience.
 *
 * Full-bleed stage: the dashboard when idle, the projected main-phone app when one is open.
 * A slim translucent control rail floats over the leading edge (Apps, Home, Back, Volume).
 * "Apps" slides up the launcher — a premium grid of the main phone's apps.
 * The bike phone never opens its own apps.
 */
/** Level lean hides above this: real riding, not GPS drift while parked indoors. */
private const val LEVEL_MAX_KMH = 15
/** The split bar's touch strip, the portrait app dock, and the height where the music card gets its big cover. */
private const val SPLIT_BAR_DP = 22
private const val DOCK_DP = 112
private const val MUSIC_TALL_DP = 240
/** Narrower than this, the tall music card stacks its cover over the song (the landscape column). */
private const val MUSIC_NARROW_DP = 320
/** Density of Google Maps in the Map panel compared with full screen (smaller = more map, smaller buttons). */
private const val MAP_PANEL_SCALE = 0.62f

class BikeActivity : Activity() {
    private lateinit var root: FrameLayout
    private lateinit var screen: ProjectionScreen

    // dashboard
    private lateinit var dashboard: View
    private lateinit var clock: TextClock
    private lateinit var linkDot: TextView
    private var wifiFails = 0
    private lateinit var speedView: TextView
    private lateinit var railSpeed: TextView
    private lateinit var batteryPhone: TextView
    private lateinit var batteryBike: TextView
    private lateinit var navCard: LinearLayout
    private lateinit var navArrow: Icon
    private lateinit var navDist: TextView
    private lateinit var navInstruction: TextView

    // live map on the home screen (Map / Turns toggle)
    private var mapMode = false
    /** Gauge + smooth score riding on the road scene; hidden over the live map. */
    private var gaugeOverlay: View? = null
    private lateinit var mapHolder: FrameLayout
    private lateinit var stageCell: FrameLayout
    private lateinit var turnChip: LinearLayout
    private lateinit var navImage: android.widget.ImageView
    private lateinit var cover: android.widget.ImageView
    private lateinit var musicCard: LinearLayout
    private var cardTint: Int? = null

    /** Apple Music style: the card takes the cover's colour at the top, fading into graphite. */
    private fun tintMusicCard(art: android.graphics.Bitmap?) {
        // the cover's average colour, deepened so white text stays readable on it
        val c = art?.let {
            val px = android.graphics.Bitmap.createScaledBitmap(it, 1, 1, true).getPixel(0, 0)
            val hsv = FloatArray(3).also { h -> android.graphics.Color.colorToHSV(px, h) }
            hsv[1] = (hsv[1] * 1.3f).coerceAtMost(0.85f) // a little richer
            hsv[2] = hsv[2].coerceIn(0.22f, 0.42f)      // never too bright for white text
            android.graphics.Color.HSVToColor(hsv)
        }
        if (c == cardTint) return
        val from = cardTint ?: Palette.CARD
        cardTint = c
        val to = c ?: Palette.CARD
        android.animation.ValueAnimator.ofArgb(from, to).apply {
            duration = 500
            addUpdateListener { a ->
                val top = a.animatedValue as Int
                musicCard.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(top, Palette.CARD)).apply {
                    cornerRadius = dp(22).toFloat()
                }
            }
        }.start()
    }

    /** Pairing QR ("bikescreen:<screen id>:<link key>"), black on white so any camera reads it in sunlight. */
    private val pairQr: android.graphics.Bitmap? by lazy { qrBitmap("bikescreen:${screenIdHex(this)}:${linkKeyHex(this)}") }

    private fun qrBitmap(text: String): android.graphics.Bitmap? =
        runCatching {
            val m = com.google.zxing.qrcode.QRCodeWriter()
                .encode(text, com.google.zxing.BarcodeFormat.QR_CODE, 0, 0)
            val q = 2 // quiet zone, in modules
            val n = m.width + 2 * q
            android.graphics.Bitmap.createBitmap(n, n, android.graphics.Bitmap.Config.ARGB_8888).apply {
                eraseColor(android.graphics.Color.WHITE)
                for (y in 0 until m.height) for (x in 0 until m.width)
                    if (m[x, y]) setPixel(x + q, y + q, android.graphics.Color.BLACK)
            }.let { android.graphics.Bitmap.createScaledBitmap(it, n * 10, n * 10, false) } // crisp, not blurred
        }.getOrNull()

    /** Over everything while the main phone's Setup wants to scan its Wireless-debugging QR. */
    private lateinit var setupQr: LinearLayout
    private lateinit var setupQrImage: ImageView
    private var setupQrText: String? = null
    private lateinit var setupQrTitle: TextView
    private lateinit var setupQrHint: TextView
    private lateinit var viewToggle: TextView
    private lateinit var chipArrow: Icon
    private lateinit var chipText: TextView
    /** Turns | Map switch on the main panel, and the button that opens the map full screen. */
    private lateinit var modeSwitch: LinearLayout
    private lateinit var turnsTab: TextView
    private lateinit var mapTab: TextView
    private lateinit var fullMap: TextView
    private lateinit var mapNote: TextView
    /** The music card's two arrangements: one row (short) or cover on top, keys below (tall). */
    private lateinit var musicTitle: View
    private lateinit var musicControls: View
    private var musicTall: Boolean? = null
    private var musicNarrow = false
    private lateinit var song: TextView
    private lateinit var artist: TextView
    private lateinit var play: Icon
    private lateinit var pinnedStrip: LinearLayout

    // app stage placeholder (shown until the first frame arrives)
    private lateinit var appStage: LinearLayout
    private lateinit var appStageIcon: FrameLayout
    private lateinit var appStageName: TextView
    private lateinit var appStageNote: TextView

    // chrome over an open app
    private lateinit var rail: LinearLayout
    private lateinit var railApp: ImageView
    private lateinit var appArea: View

    // overlays
    private lateinit var launcher: FrameLayout
    private lateinit var launcherGrid: GridLayout
    private lateinit var callBanner: LinearLayout
    private lateinit var callKind: TextView
    private lateinit var caller: TextView
    private lateinit var accept: TextView
    private lateinit var decline: TextView

    private var landscape = false
    private var openPkg: String? = null
    private var mainOff = false
    private var railMoon: View? = null
    private var railPlay: Icon? = null
    private var homeMoon: View? = null
    private var lastPhoneDark: Boolean? = null

    // ride game (rewards smooth riding, never speed)
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var profile = RideProfile.STREET
    private val recorder = RideRecorder()
    private val recording get() = recorder.recording

    // lean angle from this phone's gyro (it's bolted to the bike); see LeanEstimator
    private val leanEst = LeanEstimator()
    private var lastGyroNs = 0L
    private var levelPill: View? = null
    private var leanLive: TextView? = null

    /** "◀ 23°" / "23° ▶" / "0°"; shown in Turns once the lean is levelled (or simulated). */
    private fun showLean(deg: Float?) {
        val v = leanLive ?: return
        if (!turnsMode || deg == null) { v.visibility = View.GONE; return }
        v.visibility = View.VISIBLE
        val d = kotlin.math.abs(kotlin.math.round(deg).toInt())
        v.text = when { deg <= -1f -> "◀ $d°"; deg >= 1f -> "$d° ▶"; else -> "0°" }
    }
    private lateinit var stopLean: TextView
    private val leanSensors = object : android.hardware.SensorEventListener {
        override fun onSensorChanged(e: android.hardware.SensorEvent) {
            val v = e.values
            if (e.sensor.type == android.hardware.Sensor.TYPE_ACCELEROMETER) { leanEst.onAccel(v[0], v[1], v[2]); return }
            val dt = if (lastGyroNs == 0L) 0f else (e.timestamp - lastGyroNs) / 1e9f
            lastGyroNs = e.timestamp
            val was = leanEst.calibrated
            leanEst.onGyro(v[0], v[1], v[2], dt, (BikeState.speed ?: 0) / 3.6f)
            if (!leanEst.calibrated) return
            if (!was) saveLevel() // it just levelled itself
            if (BikeState.lean == null) recorder.lean(leanEst.lean) // a simulated lean replaces the sensor
            // a simulated lean from the main phone wins (bench testing)
            if (BikeState.lean == null && ::roadScene.isInitialized) roadScene.measuredLean = leanEst.lean
            if (BikeState.lean == null) showLean(leanEst.lean)
        }
        override fun onAccuracyChanged(s: android.hardware.Sensor?, a: Int) = Unit
    }

    /** Point the scene and the lean sensors at the current battery mode. */
    private fun applyPower() {
        val m = PowerMode.effective
        if (::roadScene.isInitialized) roadScene.power = m.ordinal - 1 // 0 performance, 1 balanced, 2 saver
        val sm = getSystemService(android.hardware.SensorManager::class.java)
        if (m == PowerMode.Mode.SAVER) sm?.unregisterListener(leanSensors) else if (started) startLeanSensors()
    }

    private var started = false

    private fun startLeanSensors() {
        if (PowerMode.effective == PowerMode.Mode.SAVER) return // Saver: no lean sensors
        val sm = getSystemService(android.hardware.SensorManager::class.java) ?: return
        lastGyroNs = 0L
        for (type in intArrayOf(android.hardware.Sensor.TYPE_ACCELEROMETER, android.hardware.Sensor.TYPE_GYROSCOPE)) {
            sm.getDefaultSensor(type)?.let { sm.registerListener(leanSensors, it, android.hardware.SensorManager.SENSOR_DELAY_GAME, main) }
        }
    }

    /** "Level": the bike is upright and still right now — remember that as 0°. */
    private fun levelLean() {
        val msg = when {
            (BikeState.speed ?: 0) >= LEVEL_MAX_KMH -> "Stop first, then level"
            !leanEst.level() -> "Hold the bike still and upright, then tap Level again"
            else -> { saveLevel(); "Level set: this is upright" }
        }
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun saveLevel() {
        val u = leanEst.upVector ?: return
        getSharedPreferences("bikescreen", MODE_PRIVATE).edit().putString("leanUp", u.joinToString(",")).apply()
    }
    private lateinit var gauge: SpeedGauge
    private lateinit var smoothScore: TextView
    private lateinit var smoothCaption: TextView
    private var smoothBox: View? = null
    private lateinit var roadScene: RoadScene
    private lateinit var stopCard: FrameLayout
    private lateinit var stopVerdict: TextView
    private lateinit var stopBests: TextView
    private lateinit var stopTop: TextView
    private lateinit var stopSmooth: TextView
    private lateinit var stopTime: TextView
    private lateinit var stopHarsh: TextView
    private lateinit var stopLeanL: TextView
    private lateinit var stopLeanR: TextView
    private lateinit var stopHero: View
    private var rideByNav = false   // started by Google Maps: ends when the route ends
    private var hadNav = false

    /** The bike phone's own GPS: the route, distance and climb for the ride report. */
    private val gps = android.location.LocationListener { l ->
        val kmh = BikeState.speed ?: (l.speed * 3.6f).toInt()
        seaLevel(l) { alt -> recorder.location(l.latitude, l.longitude, alt, if (l.hasAccuracy()) l.accuracy else 99f, kmh) }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun startGps() {
        if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        runCatching {
            getSystemService(android.location.LocationManager::class.java)
                .requestLocationUpdates(android.location.LocationManager.GPS_PROVIDER, 2000L, 5f, gps, main.looper)
        }
    }

    private fun startRide(byNav: Boolean) {
        if (recording) return
        recorder.begin(profile); rideByNav = byNav
        startGps()
        Toast.makeText(this, if (byNav) "Ride started with your route" else "Ride started", Toast.LENGTH_SHORT).show()
        render()
    }

    private fun endRide() {
        if (!recording) return
        getSystemService(android.location.LocationManager::class.java)?.removeUpdates(gps)
        val ride = recorder.end()
        if (ride == null) {
            Toast.makeText(this, "Ride under a minute: not saved", Toast.LENGTH_SHORT).show()
        } else {
            showStopCard(RideLog.bests(ride.first, RideLog.all(this)))
            Thread { RideLog.save(applicationContext, ride.first, ride.second); BikeState.syncRides?.invoke() }.start()
        }
        render()
    }
    private var lastManeuver: String? = null
    private var pulse: android.animation.ValueAnimator? = null
    private var lastPinnedKey = ""
    private var bikeBattery = "--"
    private val render = { render() }

    private val battery = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val (pct, charging) = batteryOf(i)
            bikeBattery = "$pct%" + if (charging) "⚡" else ""
            PowerMode.battery(pct, charging)
            // rooted phones: run from the charger and rest the battery (no-op without root)
            val tempC = i.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, 0) / 10f
            ChargeHold.update(this@BikeActivity, pct, charging, tempC)
            applyPower()
            render()
        }
    }

    private fun send(cmd: String) = BikeState.send?.invoke(cmd)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PowerMode.load(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Palette.use(Daylight.uiDark()) // light by day, dark after sunset, whatever the phone's own theme
        applyPalette()
        preferFastestRefresh()
        AppStore.init(this)
        turnsMode = true // Vibe (animated road) removed: Turns is the clearer glance while riding
        // Turns | Map on the main panel, like a car unit: the live map sits beside music and apps
        mapMode = getSharedPreferences("bikescreen", MODE_PRIVATE).getBoolean("mapMode", false)
        profile = RideProfile.of(getSharedPreferences("bikescreen", MODE_PRIVATE).getString("rideProfile", null))
        recorder.reset(profile)
        getSharedPreferences("bikescreen", MODE_PRIVATE).getString("leanUp", null)
            ?.split(',')?.mapNotNull { it.toFloatOrNull() }?.takeIf { it.size == 3 }
            ?.let { leanEst.setUp(it.toFloatArray()) }
        build()
        if (mapMode) showMapOnHome()
        startForegroundService(Intent(this, BikeLinkService::class.java))
        // target 36 on Android 16+: Back reaches only this callback, never onBackPressed
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) { handleBack() }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        rebuild()
    }

    /** Day or night by the clock: switch the whole screen over, keeping whatever app is open. */
    private fun followDaylight() {
        if (Daylight.uiDark() == Palette.dark) return
        Palette.use(Daylight.uiDark())
        applyPalette()
        rebuild()
    }

    /** Build every view again (turned sideways, or day/night), then reopen what was showing. */
    private fun rebuild() {
        val wasOpen = openPkg
        val launcherOpen = ::launcher.isInitialized && launcher.visibility == View.VISIBLE
        build()
        wasOpen?.let { openApp(it) } ?: run { if (mapMode) showMapOnHome() }
        if (launcherOpen) openLauncher()
        render()
    }

    /** Rain lock: the bike screen ignores every touch; holding a volume button unlocks (buttons work wet). */
    private var touchLocked = false
    private var lockHintAt = 0L
    private fun isVolume(k: Int) = k == android.view.KeyEvent.KEYCODE_VOLUME_UP || k == android.view.KeyEvent.KEYCODE_VOLUME_DOWN

    private fun setTouchLock(on: Boolean) {
        touchLocked = on
        Toast.makeText(this, if (on) "Touch locked. Hold a volume button to unlock" else "Touch unlocked", Toast.LENGTH_SHORT).show()
        render()
    }

    /** The bike phone's own volume buttons change the MAIN phone's volume (that's where the music plays). */
    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean {
        // locked: a short press still changes volume (sent on release), a long press unlocks instead
        if (touchLocked && isVolume(keyCode)) { if (event.repeatCount == 0) event.startTracking(); return true }
        when (keyCode) {
            android.view.KeyEvent.KEYCODE_VOLUME_UP -> { send("VUP"); return true }
            android.view.KeyEvent.KEYCODE_VOLUME_DOWN -> { send("VDN"); return true }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyLongPress(keyCode: Int, event: android.view.KeyEvent): Boolean {
        if (touchLocked && isVolume(keyCode)) { setTouchLock(false); return true }
        return super.onKeyLongPress(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean {
        if (touchLocked && isVolume(keyCode)) {
            if (!event.isCanceled) send(if (keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP) "VUP" else "VDN")
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onStart() {
        super.onStart()
        BikeState.exit = { exit() }
        BikeState.listeners.add(render)
        registerReceiver(battery, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        window.insetsController?.apply {
            hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
            systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        followDaylight()
        main.removeCallbacks(rideTick); main.post(rideTick)
        started = true
        startLeanSensors()
        render()
    }

    private val gateOnce = Gate.Once()

    override fun onResume() {
        super.onResume()
        checkGate()
    }

    /** Back from the quick-settings shade (Bluetooth, Wi-Fi or Location switched off there). */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) checkGate()
    }

    private fun checkGate() {
        // the bike screen can't host its Wi-Fi or reach the phone without these: ask straight away
        askNeeds(gateOnce, listOf(
            permissionsNeed("bike", "Bluetooth to reach your phone, Wi-Fi to host the bike network, location for the ride's route."),
            bluetoothNeed("The bike screen talks to your phone over Bluetooth."),
            wifiNeed("The bike screen hosts a small private Wi-Fi for your phone (no internet needed)."),
            locationNeed("The bike Wi-Fi only starts with Location on, and your ride's route needs it."),
            batteryNeed()))
    }

    override fun onStop() {
        gateOnce.reset()
        ChargeHold.shutdown() // charging back to normal whenever the dashboard isn't running
        BikeState.listeners.remove(render)
        started = false
        getSystemService(android.hardware.SensorManager::class.java)?.unregisterListener(leanSensors)
        runCatching { unregisterReceiver(battery) } // never crash if it wasn't registered
        main.removeCallbacks(rideTick)
        super.onStop()
    }

    /** Android 12–15 call this; 16+ use the callback registered in onCreate. */
    @Deprecated("Still called for apps without predictive back")
    override fun onBackPressed() = handleBack()

    /** Back lands on the dashboard; on the dashboard it asks before this phone stops being the bike screen. */
    private fun handleBack() {
        runCatching {
            when {
                ::launcher.isInitialized && launcher.visibility == View.VISIBLE -> closeLauncher()
                controls != null -> hideControls()
                openPkg != null -> goHome()
                else -> confirmChangeRole() // a bump can't do it: it needs a second, deliberate tap
            }
        }
    }

    private fun confirmChangeRole() {
        android.app.AlertDialog.Builder(this, dialogTheme)
            .setTitle("Leave bike screen?")
            .setMessage("Apex stops here and asks which phone this is, so you can use it as your main phone instead.")
            .setNegativeButton("Stay", null)
            .setPositiveButton("Leave") { _, _ -> changeRole() }
            .showGlass()
    }

    /** Like Exit, but forgets the bike role: Apex opens on "Which phone is this?". */
    private fun changeRole() {
        stopBike()
        getSharedPreferences("bikescreen", MODE_PRIVATE).edit().remove("role").apply()
        startActivity(Intent(this, MainActivity::class.java))
        finish() // not finishAndRemoveTask: the picker opens in this same task
    }

    // ---------- premium surfaces ----------

    /** A raised "key": solid fill with a faint top-light, like a backlit button. */
    private fun keyBg(color: Int, radius: Int = 20): LayerDrawable {
        val base = rounded(color, radius)
        if (!Palette.dark) return LayerDrawable(arrayOf(base)) // by day: flat, like ColorOS cards
        val gloss = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x14FFFFFF, 0x00FFFFFF, 0x10000000)
        ).apply { cornerRadius = dp(radius).toFloat() }
        return LayerDrawable(arrayOf(base, gloss))
    }

    private fun roundButton(kind: String, diameter: Int = 56, bg: Int = Palette.RAISED, action: () -> Unit): View =
        Icon(this, kind).apply {
            background = keyBg(bg, diameter / 2)
            setPadding(dp(diameter / 4), dp(diameter / 4), dp(diameter / 4), dp(diameter / 4))
            onTap(action)
        }

    // ---------- layout ----------

    private fun build() {
        landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

        screen = ProjectionScreen(this) { render() }
        screen.onAppClosed = { goHome() } // app closed on the phone → back to the bike's home screen
        dashboard = buildDashboard()
        applyNavLayout()
        appStage = buildAppStage()
        rail = buildRail()
        launcher = buildLauncher()
        callBanner = buildCallBanner()

        // Floating dock: the app fills the whole screen; the rail floats over its edge and tucks away
        // behind a small handle (tap to pull it out / push it in), so Maps is fully visible.
        stageCell = FrameLayout(this).apply {
            setBackgroundColor(Palette.BG)
            addView(screen.view, FrameLayout.LayoutParams(-1, -1))
            addView(appStage, FrameLayout.LayoutParams(-1, -1))
            addView(railSpeed, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
                val m = dp(10); setMargins(m, m, m, m)
            })
        }
        // Assistive ball: one small floating button over the app. Drag it anywhere (it snaps to the
        // nearest side); tap it for the controls. Fades when idle so the map stays clear.
        dockHandle = FrameLayout(this).apply {
            background = glass(30)
            elevation = dp(10).toFloat()
            contentDescription = "Controls"
            addView(View(context).apply { background = rounded(Palette.SIGN, 11) },
                FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
            setOnTouchListener(ballTouch)
        }
        appArea = FrameLayout(this).apply {
            setBackgroundColor(Palette.BG)
            visibility = View.GONE
            addView(stageCell, FrameLayout.LayoutParams(-1, -1))
            // Android 15+ draws edge-to-edge: keep the app picture, the dock and its handle clear of
            // the phone's own navigation/gesture bar and cutout, or the handle sits on the home gesture
            setOnApplyWindowInsetsListener { v, ins ->
                val bars = ins.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                // only the real bars (the floating ball needs no gutter; gestures still work over the app)
                v.setPadding(bars.left, 0, bars.right, bars.bottom)
                ins
            }
            addView(rail, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START))
            addView(dockHandle, FrameLayout.LayoutParams(dp(BALL), dp(BALL), Gravity.TOP or Gravity.START))
            // tap anywhere outside the open menu closes it (the touch still reaches the app)
            setOnTouchListener { _, _ -> if (dockOut) setDock(false); false }
        }
        rail.visibility = View.INVISIBLE
        appArea.post { placeBall(); setDock(false) }

        root = FrameLayout(this).apply {
            setBackgroundColor(Palette.BG)
            addView(dashboard, FrameLayout.LayoutParams(-1, -1))             // idle dashboard
            addView(appArea, FrameLayout.LayoutParams(-1, -1))               // rail + app, side by side
            addView(callBanner, FrameLayout.LayoutParams(-1, dp(118), Gravity.TOP).apply {
                val m = dp(10); setMargins(m, m, m, m)
            })
            addView(launcher, FrameLayout.LayoutParams(-1, -1))              // app deck
            setupQr = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundColor(Palette.BG)
                isClickable = true // nothing underneath reacts while it's up
                setupQrImage = ImageView(context)
                addView(setupQrImage, LinearLayout.LayoutParams(dp(260), dp(260)))
                setupQrTitle = TextView(context).apply {
                    textSize = 26f; setTextColor(Palette.TEXT); gravity = Gravity.CENTER
                    setPadding(0, dp(20), 0, dp(8))
                }
                addView(setupQrTitle)
                setupQrHint = TextView(context).apply {
                    textSize = 17f; setTextColor(Palette.TEXT); gravity = Gravity.CENTER
                    setPadding(dp(24), 0, dp(24), dp(20))
                }
                addView(setupQrHint)
                addView(TextView(context).apply {
                    text = "Not now"
                    textSize = 17f; setTextColor(Palette.DIM); gravity = Gravity.CENTER
                    setPadding(dp(24), dp(12), dp(24), dp(12))
                    setOnClickListener { BikeState.adbQr = null; BikeState.wifiQr = null; BikeState.changed() }
                })
                visibility = View.GONE
            }
            addView(setupQr, FrameLayout.LayoutParams(-1, -1))
        }
        setContentView(root)
    }

    // ----- dashboard -----

    private fun buildDashboard(): View {
        lastPinnedKey = "" // a fresh pinned row needs filling once
        clock = TextClock(this).apply {
            format12Hour = "h:mm"; format24Hour = "H:mm"
            textSize = 16f; setTextColor(Palette.TEXT)
            typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        }
        linkDot = text(14f, Palette.DIM, bold = true).apply {
            // tap = fix the bike Wi-Fi when it's the problem: Wi-Fi panel if it's off, else restart it
            setOnClickListener {
                if (!BikeState.connected) { // not connected: show the Wi-Fi details, for joining by hand
                    BikeWifi.saved(context)?.let { (name, pass) ->
                        Toast.makeText(context, "Bike Wi-Fi: $name\nPassword: $pass\n(Apex joins it by itself once the phones are connected)", Toast.LENGTH_LONG).show()
                    }
                    return@setOnClickListener
                }
                val why = BikeState.wifiProblem?.takeIf { it.isNotEmpty() } ?: run { showControls(); return@setOnClickListener }
                Toast.makeText(context, why, Toast.LENGTH_LONG).show()
                when {
                    why == BikeWifi.WIFI_OFF -> runCatching { startActivity(Intent(android.provider.Settings.Panel.ACTION_WIFI)) }
                    // a second failure on ColorOS / One UI / HyperOS: it's the battery or auto-start setting
                    wifiFails++ >= 1 && PhoneTips.steps(bike = true).isNotEmpty() -> {
                        Toast.makeText(context, PhoneTips.steps(bike = true).joinToString("\n"), Toast.LENGTH_LONG).show()
                        PhoneTips.openAppInfo(context)
                    }
                    else -> BikeState.restartWifi?.invoke()
                }
            }
        }
        batteryPhone = batteryPill("Phone")
        batteryBike = batteryPill("Bike")
        // Slim top row: time, link, two batteries. Speed and the phone-screen toggle live elsewhere
        // (the row used to overflow in portrait and push the moon off the screen).
        // the top bar opens Control Center: tap it, or swipe down starting ON it (the very top edge
        // stays Android's notification shade)
        val status = object : LinearLayout(this) {
            private var downY = 0f
            override fun onInterceptTouchEvent(e: android.view.MotionEvent): Boolean {
                when (e.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> downY = e.rawY
                    android.view.MotionEvent.ACTION_MOVE -> if (e.rawY - downY > dp(28)) { showControls(); return true }
                }
                return false
            }
        }.apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(4))
            onTap { showControls() }
            addView(clock, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(14) })
            addView(linkDot, LinearLayout.LayoutParams(-2, -2)) // its own width: the rest of the bar opens Control Center
            addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            addView(batteryPhone, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8) })
            addView(batteryBike, LinearLayout.LayoutParams(-2, -2))
        }
        // The speed sits inside a cel-shaded gauge; the number gets a hard ink shadow like a title card.
        speedView = text(if (landscape) 24f else 22f, Palette.TEXT, bold = true, lines = 1).apply {
            includeFontPadding = false
            letterSpacing = -0.02f
            gravity = Gravity.CENTER
            setShadowLayer(0.01f, dp(2).toFloat(), dp(3).toFloat(), if (Palette.dark) 0xFF0A0B0D.toInt() else 0)
        }
        gauge = SpeedGauge(this)
        smoothScore = text(16f, Palette.GREEN, bold = true, lines = 1).apply {
            setShadowLayer(0.01f, dp(2).toFloat(), dp(2).toFloat(), if (Palette.dark) 0xFF0A0B0D.toInt() else 0)
        }
        smoothCaption = text(13f, Palette.DIM, lines = 1)

        navArrow = Icon(this, "turn_straight").apply { tint = Palette.INK }
        navDist = text(if (landscape) 60f else 70f, Palette.INK, bold = true, lines = 1).apply {
            letterSpacing = -0.03f; includeFontPadding = false
        }
        navInstruction = text(22f, Palette.INK, lines = 3)
        navImage = android.widget.ImageView(this).apply {
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
            // soft corners on the picture (QR tile, Maps' arrow) to match the panels
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) {
                    val d = (v as android.widget.ImageView).drawable ?: return o.setRect(0, 0, v.width, v.height)
                    // the drawn picture's box inside the view (FIT_CENTER), rounded
                    val k = minOf(v.width.toFloat() / d.intrinsicWidth, v.height.toFloat() / d.intrinsicHeight)
                    val w = (d.intrinsicWidth * k).toInt(); val h = (d.intrinsicHeight * k).toInt()
                    val l = (v.width - w) / 2; val t = (v.height - h) / 2
                    o.setRoundRect(l, t, l + w, t + h, dp(16).toFloat())
                }
            }
            clipToOutline = true
        }
        navCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP // text rides in the sky, above the road and rider
            background = keyBg(Palette.SIGN, 22)
            setPadding(dp(18), dp(16), dp(24), dp(16))
            addView(navImage, LinearLayout.LayoutParams(dp(if (landscape) 96 else 112), -1))
            addView(navArrow, LinearLayout.LayoutParams(dp(if (landscape) 96 else 112), -1))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.TOP // in the sky, clear of the road and the rider
                addView(navDist)
                addView(navInstruction.apply { setPadding(0, dp(2), 0, 0) })
            }, LinearLayout.LayoutParams(0, -1, 1f).apply { leftMargin = dp(10); rightMargin = dp(72) }) // clear of the Map pill
            // no tap here: the scene is to look at; Maps opens only from the Map button
        }

        // Proper media control: title + artist on the left, real prev / play-pause / next on the right.
        song = text(19f, Palette.TEXT, bold = true, lines = 1) // two lines beside the big cover (arrangeMusic)
        artist = text(14f, Palette.DIM, lines = 1)
        play = Icon(this, "play")
        // one accent only: yellow belongs to the turn sign, so the play key stays neutral
        play.apply { background = keyBg(Palette.RAISED, 30); tint = Palette.TEXT; setPadding(dp(15), dp(15), dp(15), dp(15)); onTap { send("PLAY") } }
        cover = android.widget.ImageView(this).apply {
            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            background = rounded(Palette.RAISED, if (landscape) 16 else 12)
            elevation = dp(6).toFloat() // the cover lifts off the card
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            visibility = View.GONE
        }
        val titleBlock = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            // album cover beside the song, like every music player
            addView(cover, LinearLayout.LayoutParams(dp(64), dp(64))) // sized by arrangeMusic
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(song); addView(artist)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            onTap { BikeState.media?.getOrNull(4)?.takeIf { it.isNotEmpty() }?.let { openApp(it) } }
        }
        val controls = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            addView(roundButton("prev", 44, Palette.RAISED) { send("PREV") },
                LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(8) })
            addView(play, LinearLayout.LayoutParams(dp(56), dp(56)).apply { marginEnd = dp(8) })
            addView(roundButton("next", 44, Palette.RAISED) { send("NEXT") }, LinearLayout.LayoutParams(dp(44), dp(44)))
        }
        // (no volume rocker here: the bike phone's own volume buttons change the main phone's volume)
        musicTitle = titleBlock; musicControls = controls; musicTall = null
        val nowPlaying = LinearLayout(this).apply {
            musicCard = this
            gravity = Gravity.CENTER_VERTICAL
            background = keyBg(Palette.CARD, 22)
            // dragged taller in portrait: the big-cover arrangement; landscape's column always has it
            addOnLayoutChangeListener { v, l, t, r, b, ol, ot, or, ob ->
                // responsive: tall gets the big cover, a narrow card stacks the cover over the song
                if (b - t != ob - ot || r - l != or - ol) v.post { arrangeMusic(landscape || b - t >= dp(MUSIC_TALL_DP), r - l < dp(MUSIC_NARROW_DP)) }
            }
        }
        arrangeMusic(landscape)

        // Pinned apps + All apps + Phone screen, laid out in rows by fillPinned().
        pinnedStrip = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val hero = buildTopCell() // the live map or the road sign — the thing you ride by
        // one rounded graphite panel in every mode: the road clips to its corners, Turns sits on graphite
        hero.background = rounded(Palette.CARD, 24)
        hero.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: View, o: android.graphics.Outline) = o.setRoundRect(0, 0, v.width, v.height, dp(24).toFloat())
        }
        hero.clipToOutline = true
        // gauge with the number (and km/h) centred inside it
        fun cluster(size: Int) = FrameLayout(this).apply {
            addView(gauge, FrameLayout.LayoutParams(-1, -1))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                addView(speedView, LinearLayout.LayoutParams(-2, -2))
                addView(text(if (landscape) 11f else 9f, Palette.DIM, bold = true).apply { text = "km/h" },
                    LinearLayout.LayoutParams(-2, -2)) // own width, or a 1-digit speed squeezes it to "k…"
            }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            minimumWidth = dp(size); minimumHeight = dp(size)
        }

        // The gauge and smooth score ride on the hero's bottom-left; the rider stands above them.
        val gaugeSize = if (landscape) 84 else 78
        hero.addView(LinearLayout(this).apply {
            gaugeOverlay = this
            gravity = Gravity.CENTER_VERTICAL
            addView(cluster(gaugeSize).apply {
                // re-level the lean any time (the "Level lean" pill only shows until the first level)
                setOnLongClickListener { levelLean(); true }
            }, LinearLayout.LayoutParams(dp(gaugeSize), dp(gaugeSize)))
            addView(LinearLayout(context).apply {
                smoothBox = this
                visibility = View.GONE // shown only while moving (see rideTick)
                orientation = LinearLayout.VERTICAL
                background = rounded(Palette.GLASS, 12)
                setPadding(dp(10), dp(4), dp(10), dp(4))
                minimumWidth = dp(92) // room for "smooth" even when the score is short
                addView(smoothScore); addView(smoothCaption)
            }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
            // Turns view: live lean beside the speed (the Vibe view shows it as the rider)
            leanLive = text(if (landscape) 30f else 28f, Palette.TEXT, bold = true, lines = 1).apply {
                background = rounded(Palette.GLASS, 16, Palette.HAIRLINE)
                setPadding(dp(14), dp(6), dp(14), dp(6))
                visibility = View.GONE
            }
            addView(leanLive, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        }, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply {
            val m = dp(10); setMargins(m, m, m, m)
        })
        roadScene.floor = dp(gaugeSize + 14).toFloat()

        // the split the rider dragged to last time in this orientation (dp of the music side; <0 = default)
        val saved = getSharedPreferences("bikescreen", MODE_PRIVATE).getFloat(if (landscape) "splitLand" else "splitPort", -1f)
        val body = if (landscape) {
            // Two columns: the hero gets full height on the left; music and apps on the right.
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(12), dp(2), dp(12), dp(12))
                val column = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    // top-aligned with the hero: music fills the column, apps underneath
                    addView(nowPlaying, LinearLayout.LayoutParams(-1, 0, 1f).apply { bottomMargin = dp(10) })
                    addView(dockWithGrabber(), LinearLayout.LayoutParams(-1, -2))
                }
                addView(hero, LinearLayout.LayoutParams(0, -1, 1.7f))
                addView(splitBar(column), LinearLayout.LayoutParams(dp(SPLIT_BAR_DP), -1))
                addView(column, if (saved > 0) LinearLayout.LayoutParams(dp(saved.toInt()), -1) else LinearLayout.LayoutParams(0, -1, 1f))
            }
        } else {
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(2), dp(12), dp(12))
                addView(hero, LinearLayout.LayoutParams(-1, 0, 1f))
                addView(splitBar(nowPlaying), LinearLayout.LayoutParams(-1, dp(SPLIT_BAR_DP)))
                addView(nowPlaying, LinearLayout.LayoutParams(-1, dp(if (saved > 0) saved.toInt() else 84)).apply { bottomMargin = dp(10) })
                addView(dockWithGrabber(), LinearLayout.LayoutParams(-1, dp(DOCK_DP)))
            }
        }
        // a split saved on a taller screen (or before rotation changed the room) is re-clamped once laid out
        if (saved > 0) body.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                v.removeOnLayoutChangeListener(this)
                v.post { setPaneSize(if (landscape) nowPlaying.parent as View else nowPlaying, dp(saved.toInt())) }
            }
        })
        // a shorter panel needs a smaller turn arrow, or the street name runs off the bottom
        hero.addOnLayoutChangeListener { v, _, t, _, b, _, ot, _, ob -> if (b - t != ob - ot) v.post { applyNavLayout() } }

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.BG)
            addView(status, LinearLayout.LayoutParams(-1, -2))
            addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        }
    }

    /** Short card: one row (cover, song, keys). Tall card: big cover and song on top, keys along the bottom. */
    private fun arrangeMusic(tall: Boolean, narrow: Boolean = musicNarrow) {
        if (musicTall == tall && musicNarrow == narrow) return
        musicTall = tall; musicNarrow = narrow
        val card = musicCard
        card.removeAllViews()
        val stack = tall && narrow // a narrow column: cover on top, the song gets the full width under it
        (musicTitle as LinearLayout).orientation = if (stack) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        (musicTitle as LinearLayout).gravity = if (stack) Gravity.START else Gravity.CENTER_VERTICAL
        val s = dp(if (tall) (if (stack) 80 else 128) else 64)
        cover.layoutParams = (cover.layoutParams as LinearLayout.LayoutParams).apply {
            width = s; height = s; marginEnd = if (stack) 0 else dp(if (tall) 18 else 12); bottomMargin = if (stack) dp(12) else 0
        }
        (musicTitle as LinearLayout).getChildAt(1).layoutParams =
            if (stack) LinearLayout.LayoutParams(-1, -2) else LinearLayout.LayoutParams(0, -2, 1f)
        song.maxLines = if (tall) 2 else 1
        if (tall) {
            card.orientation = LinearLayout.VERTICAL
            card.setPadding(dp(20), dp(18), dp(20), dp(18))
            card.addView(musicTitle, LinearLayout.LayoutParams(-1, -2))
            card.addView(View(this), LinearLayout.LayoutParams(-1, 0, 1f)) // song on top, keys at the bottom
            card.addView(musicControls, LinearLayout.LayoutParams(-1, -2))
        } else {
            card.orientation = LinearLayout.HORIZONTAL
            card.setPadding(dp(16), dp(6), dp(8), dp(6))
            card.addView(musicTitle, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
            card.addView(musicControls, LinearLayout.LayoutParams(-2, -2))
        }
    }

    /**
     * The bar between the main panel and the music: drag it to give either side more room, like a
     * car unit's split screen. Free size, clamped so both sides stay usable; remembered per orientation.
     * [pane] is the music side (the card in portrait, the music + apps column in landscape).
     */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun splitBar(pane: View): View {
        val grip = View(this).apply { background = rounded(Palette.DIM, 3) }
        return FrameLayout(this).apply {
            contentDescription = "Drag to resize"
            addView(grip, if (landscape) FrameLayout.LayoutParams(dp(5), dp(44), Gravity.CENTER)
                else FrameLayout.LayoutParams(dp(44), dp(5), Gravity.CENTER))
            var from = 0f; var fromSize = 0
            setOnTouchListener { v, e ->
                val at = if (landscape) e.rawX else e.rawY
                when (e.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        from = at; fromSize = if (landscape) pane.width else pane.height
                        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        grip.background = rounded(Palette.SIGN, 3) // lit while you hold it
                    }
                    // the bar sits before the music side: moving toward the panel grows the music
                    android.view.MotionEvent.ACTION_MOVE -> setPaneSize(pane, fromSize + (from - at).toInt())
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                        grip.background = rounded(Palette.DIM, 3)
                        val px = if (landscape) pane.width else pane.height
                        getSharedPreferences("bikescreen", MODE_PRIVATE).edit()
                            .putFloat(if (landscape) "splitLand" else "splitPort", px / resources.displayMetrics.density).apply()
                    }
                }
                true
            }
        }
    }

    /** Size the music side, keeping room for both: music never below its one-row size, the panel never too small to read. */
    private fun setPaneSize(pane: View, px: Int) {
        val body = pane.parent as? View ?: return
        val lp = pane.layoutParams as LinearLayout.LayoutParams
        val room = if (landscape) body.width - body.paddingLeft - body.paddingRight - dp(SPLIT_BAR_DP)
            else body.height - body.paddingTop - body.paddingBottom - dp(SPLIT_BAR_DP) - dp(10) - dp(DOCK_DP)
        if (room <= 0) return // not laid out yet
        val min = dp(if (landscape) 220 else 84)
        val max = (room - dp(if (landscape) 420 else 360)).coerceAtLeast(min)
        val size = px.coerceIn(min, max)
        if (landscape) { lp.width = size; lp.weight = 0f } else lp.height = size
        pane.layoutParams = lp
    }

    // plain status-bar text, no chips: the number carries the meaning
    private fun batteryPill(label: String) = text(14f, Palette.DIM, bold = true).apply {
        setPadding(dp(6), dp(5), dp(6), dp(5))
    }

    /** Battery reads amber under 35%, red under 15% — the number carries the warning. */
    private fun setBattery(view: TextView, label: String, value: String) {
        view.text = "$label $value"
        val n = value.filter { it.isDigit() }.toIntOrNull() ?: 100
        view.setTextColor(if (value == "--") Palette.DIM else when {
            n <= 15 -> Palette.RED
            n <= 35 -> Palette.AMBER
            else -> Palette.DIM
        })
    }

    // ----- app placeholder (until first frame) -----

    private fun buildAppStage(): LinearLayout {
        appStageIcon = FrameLayout(this)
        appStageName = text(26f, Palette.TEXT, bold = true, lines = 1).apply { gravity = Gravity.CENTER }
        appStageNote = text(16f, Palette.DIM, lines = 4).apply { gravity = Gravity.CENTER }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setBackgroundColor(Palette.BG)
            setPadding(dp(40), dp(24), dp(40), dp(24))
            addView(appStageIcon, LinearLayout.LayoutParams(dp(76), dp(76)))
            addView(appStageName, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(16) })
            addView(appStageNote, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(8) })
        }
    }

    // ----- floating control rail -----

    private lateinit var dockHandle: View
    private var dockOut = false
    private val tuckDock = Runnable { if (openPkg != null) setDock(false) }
    private val dimBall = Runnable { dockHandle.animate().alpha(0.45f).setDuration(400).start() }
    private val BALL = 56

    /** Open the controls menu beside the ball (or close it); it closes itself after a few seconds. */
    private fun setDock(out: Boolean) {
        dockOut = out
        main.removeCallbacks(tuckDock)
        if (out) {
            val parent = rail.parent as View
            val ballOnRight = dockHandle.x + dp(BALL) / 2 > parent.width / 2
            rail.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            val w = rail.measuredWidth; val h = rail.measuredHeight
            rail.x = if (ballOnRight) dockHandle.x - w - dp(10) else dockHandle.x + dp(BALL + 10)
            rail.y = (dockHandle.y + dp(BALL) / 2 - h / 2).coerceIn(dp(8).toFloat(), (parent.height - h - dp(8)).toFloat().coerceAtLeast(dp(8).toFloat()))
            rail.visibility = View.VISIBLE
            rail.alpha = 0f; rail.scaleX = 0.85f; rail.scaleY = 0.85f
            rail.pivotX = if (ballOnRight) w.toFloat() else 0f; rail.pivotY = h / 2f
            rail.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(200).setInterpolator(Motion.spring).start()
            main.postDelayed(tuckDock, 6000)
        } else {
            rail.animate().alpha(0f).scaleX(0.85f).scaleY(0.85f).setDuration(150)
                .withEndAction { if (!dockOut) rail.visibility = View.INVISIBLE }.start()
        }
        wakeBall()
    }

    /** Tap anywhere outside the open menu closes it (the app stream underneath would eat the tap otherwise). */
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (touchLocked) {
            val now = android.os.SystemClock.uptimeMillis()
            if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN && now - lockHintAt > 4000) {
                lockHintAt = now // rain taps a lot: remind at most every few seconds
                Toast.makeText(this, "Touch locked. Hold a volume button to unlock", Toast.LENGTH_SHORT).show()
            }
            return true
        }
        if (dockOut && ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
            val r = android.graphics.Rect()
            val inMenu = rail.getGlobalVisibleRect(r) && r.contains(ev.rawX.toInt(), ev.rawY.toInt())
            val onBall = dockHandle.getGlobalVisibleRect(r) && r.contains(ev.rawX.toInt(), ev.rawY.toInt())
            if (!inMenu && !onBall) { setDock(false); return true }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun bumpDock() {
        main.removeCallbacks(tuckDock)
        if (dockOut) main.postDelayed(tuckDock, 6000)
        wakeBall()
    }

    private fun wakeBall() {
        main.removeCallbacks(dimBall)
        dockHandle.animate().alpha(1f).setDuration(120).start()
        if (!dockOut) main.postDelayed(dimBall, 3000)
    }

    /** Dragging the ball along the screen edge must not trigger Android's Back swipe. */
    private fun guardBall() {
        dockHandle.systemGestureExclusionRects = listOf(android.graphics.Rect(0, 0, dockHandle.width, dockHandle.height))
    }

    /** Put the ball where the rider left it (side + height are remembered). */
    private fun placeBall() {
        val parent = dockHandle.parent as? View ?: return
        if (parent.height < dp(BALL * 3)) return // not laid out yet (hidden until an app opens)
        val prefs = getSharedPreferences("bikescreen", MODE_PRIVATE)
        val right = prefs.getBoolean("ballRight", false) // left by default: Maps keeps its buttons on the right
        val frac = prefs.getFloat("ballY", 0.5f)
        val margin = dp(10).toFloat()
        dockHandle.x = if (right) parent.width - parent.paddingRight - dp(BALL) - margin else parent.paddingLeft + margin
        dockHandle.y = ((parent.height - dp(BALL)) * frac).coerceIn(margin, parent.height - dp(BALL) - margin)
        guardBall()
    }

    /** Drag to move (snaps to the nearest side when let go); a tap without moving opens the menu. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private val ballTouch = View.OnTouchListener { v, e ->
        val parent = v.parent as View
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                v.tag = floatArrayOf(e.rawX, e.rawY, v.x, v.y, 0f); wakeBall()
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                val t = v.tag as FloatArray
                val dx = e.rawX - t[0]; val dy = e.rawY - t[1]
                if (t[4] == 0f && dx * dx + dy * dy > dp(8) * dp(8)) { t[4] = 1f; if (dockOut) setDock(false) }
                if (t[4] == 1f) {
                    v.x = (t[2] + dx).coerceIn(0f, (parent.width - v.width).toFloat())
                    v.y = (t[3] + dy).coerceIn(0f, (parent.height - v.height).toFloat())
                }
            }
            android.view.MotionEvent.ACTION_UP -> {
                val t = v.tag as FloatArray
                if (t[4] == 0f) {
                    v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                    setDock(!dockOut)
                } else {
                    val right = v.x + v.width / 2 > parent.width / 2
                    val margin = dp(10).toFloat()
                    val x = if (right) parent.width - parent.paddingRight - v.width - margin else parent.paddingLeft + margin
                    v.animate().x(x).setDuration(220).setInterpolator(Motion.spring).start()
                    getSharedPreferences("bikescreen", MODE_PRIVATE).edit()
                        .putBoolean("ballRight", right)
                        .putFloat("ballY", (v.y / (parent.height - v.height).coerceAtLeast(1)).coerceIn(0f, 1f)).apply()
                }
            }
        }
        true
    }

    private fun buildRail(): LinearLayout {
        val r = object : LinearLayout(this) {
            // any touch on the dock keeps it out a little longer
            override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean { bumpDock(); return super.dispatchTouchEvent(ev) }
        }.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = glass(30) // floating glass, like the ball
            elevation = dp(8).toFloat()
            setPadding(dp(5), dp(5), dp(5), dp(5))
        }
        // two columns: the controls, and music (so a song can be skipped without leaving the app)
        val keys = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        val music = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        r.addView(keys); r.addView(music)
        val d = 48
        fun lp() = LinearLayout.LayoutParams(dp(d), dp(d)).apply { val m = dp(3); setMargins(m, m, m, m) }
        railApp = ImageView(this).apply {
            background = keyBg(Palette.SIGN, d / 2)
            val p = dp(8); setPadding(p, p, p, p)
            onTap { goHome() } // the live app's own key → back to dashboard
        }
        // speed rides as a small badge over the app (see stageCell), so the rail keeps room for all six keys
        railSpeed = text(16f, Palette.TEXT, bold = true, lines = 1).apply {
            gravity = Gravity.CENTER
            background = rounded(Palette.GLASS, 14)
            setPadding(dp(12), dp(5), dp(12), dp(5))
            elevation = dp(4).toFloat()
        }
        // Home first and in the accent colour: one tap from any app back to the bike home screen
        keys.addView(Icon(this, "home").apply {
            tint = Palette.INK
            background = keyBg(Palette.SIGN, d / 2)
            val p = dp(d / 4); setPadding(p, p, p, p)
            onTap { goHome() }
        }, lp())
        keys.addView(roundButton("grid", d, Palette.RAISED) { openLauncher() }, lp())
        keys.addView(roundButton("back", d) { if (screen.streaming) screen.back() else goHome() }, lp())
        railMoon = roundButton("moon", d) { togglePhoneScreen() }
        keys.addView(railMoon, lp())
        music.addView(roundButton("prev", d) { send("PREV") }, lp())
        railPlay = roundButton("play", d, Palette.RAISED) { send("PLAY") } as Icon
        music.addView(railPlay, lp())
        music.addView(roundButton("next", d) { send("NEXT") }, lp())
        music.addView(roundButton("minus", d) { send("VDN") }, lp())
        music.addView(roundButton("plus", d) { send("VUP") }, lp())
        return r
    }

    // ----- launcher (the deck) -----

    private fun buildLauncher(): FrameLayout {
        launcherGrid = GridLayout(this).apply {
            columnCount = if (landscape) 6 else 4
            alignmentMode = GridLayout.ALIGN_MARGINS
        }
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(10))
            addView(text(26f, Palette.TEXT, bold = true).apply { text = "Apps" }, LinearLayout.LayoutParams(0, -2, 1f))
            // which bike: sets the gauge range and what counts as harsh
            addView(pill("Bike: ${profile.label}", Palette.CARD, 15f, Palette.DIM) {}.apply {
                setPadding(dp(18), dp(10), dp(18), dp(10))
                setOnClickListener {
                    val p = cycleProfile()
                    text = "Bike: ${p.label}"
                    Toast.makeText(this@BikeActivity, "${p.label}: gauge to ${p.gaugeMax} km/h", Toast.LENGTH_SHORT).show()
                }
            }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8) })
            addView(pill("Home", Palette.RAISED, 15f) { goHome(); closeLauncher() }.apply {
                setPadding(dp(18), dp(10), dp(18), dp(10))
            }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8) })
            addView(pill("Exit", Palette.CARD, 15f, Palette.DIM) {
                Toast.makeText(this@BikeActivity, "Hold Exit to leave Apex", Toast.LENGTH_SHORT).show()
            }.apply {
                setPadding(dp(18), dp(10), dp(18), dp(10))
                setOnLongClickListener { exit(); true }
            }, LinearLayout.LayoutParams(-2, -2))
        }
        val hint = text(13f, Palette.DIM, lines = 1).apply {
            text = "Tap to open · hold to pin"; setPadding(dp(22), 0, dp(20), dp(8))
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(launcherGrid, FrameLayout.LayoutParams(-1, -2))
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.BG)
            addView(header, LinearLayout.LayoutParams(-1, -2))
            addView(hint, LinearLayout.LayoutParams(-1, -2))
            addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        return FrameLayout(this).apply {
            visibility = View.GONE
            isClickable = true
            setOnClickListener { closeLauncher() } // tap the scrim edge to dismiss
            addView(panel, FrameLayout.LayoutParams(-1, -1))
        }
    }

    private fun fillLauncher() {
        launcherGrid.removeAllViews()
        val cols = launcherGrid.columnCount
        val apps = BikeState.catalog.dock() + BikeState.catalog.sorted().filter { it.pkg !in BikeState.catalog.dock().map { d -> d.pkg } }
        if (apps.isEmpty()) {
            launcherGrid.addView(text(16f, Palette.DIM, lines = 3).apply {
                text = if (BikeState.connected) "Loading your phone's apps…" else "Connect to your phone to see its apps."
                setPadding(dp(10), dp(20), dp(10), dp(20))
            })
            return
        }
        apps.forEach { app ->
            val pinned = app.pkg in BikeState.catalog.pins
            val tile = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                background = pressable(Color.TRANSPARENT, 20)
                setPadding(dp(6), dp(14), dp(6), dp(12))
                val key = FrameLayout(context).apply {
                    background = keyBg(Palette.RAISED, 22)
                    addView(appIcon(app).also { it.setPadding(dp(12), dp(12), dp(12), dp(12)) }, FrameLayout.LayoutParams(-1, -1))
                    if (pinned) addView(View(context).apply { background = rounded(Palette.SIGN, 3) },
                        FrameLayout.LayoutParams(dp(18), dp(4), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(7) })
                }
                addView(key, LinearLayout.LayoutParams(dp(68), dp(68)))
                addView(text(13f, Palette.TEXT, lines = 1).apply {
                    text = app.label; gravity = Gravity.CENTER
                }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
                onTap { openApp(app.pkg); closeLauncher() }
                setOnLongClickListener {
                    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    val nowPinned = BikeState.catalog.togglePin(app.pkg)
                    AppStore.savePrefs()
                    Toast.makeText(context, if (nowPinned) "Pinned ${app.label}" else "Unpinned ${app.label}", Toast.LENGTH_SHORT).show()
                    fillLauncher(); render()
                    true
                }
            }
            launcherGrid.addView(tile, GridLayout.LayoutParams().apply {
                width = 0; height = -2
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1, 1f)
                setGravity(Gravity.FILL_HORIZONTAL)
            })
            // GridLayout wraps every `cols` children automatically via columnCount
        }
    }

    /** The app deck glides up and settles on a soft spring; closing is quick and drops away. */
    private fun openLauncher() {
        fillLauncher()
        val panel = launcher.getChildAt(0)
        launcher.animate().cancel(); panel.animate().cancel()
        launcher.visibility = View.VISIBLE
        launcher.alpha = 0f
        panel.translationY = dp(48).toFloat()
        panel.scaleX = 0.98f; panel.scaleY = 0.98f
        launcher.animate().alpha(1f).setDuration(200).setInterpolator(Motion.arrive).start()
        panel.animate().translationY(0f).scaleX(1f).scaleY(1f).setDuration(460)
            .setInterpolator(Motion.spring).withLayer().start()
    }

    private fun closeLauncher() {
        val panel = launcher.getChildAt(0)
        panel.animate().translationY(dp(28).toFloat()).setDuration(170).setInterpolator(Motion.leave).withLayer().start()
        launcher.animate().alpha(0f).setDuration(170).setInterpolator(Motion.leave)
            .withEndAction { launcher.visibility = View.GONE; panel.translationY = 0f }.start()
    }

    /** Screens arrive instead of snapping: a short fade with a slight lift and spring. */
    private fun arrive(v: View) {
        v.animate().cancel()
        v.alpha = 0f
        v.translationY = dp(14).toFloat()
        v.animate().alpha(1f).translationY(0f).setDuration(360).setInterpolator(Motion.spring).withLayer().start()
    }

    // ----- call banner -----

    private fun buildCallBanner(): LinearLayout {
        callKind = text(13f, Palette.DIM, bold = true)
        caller = text(24f, Palette.TEXT, bold = true, lines = 1)
        decline = pill("Decline", Palette.RED, 19f) { send("END") }
        accept = pill("Answer", Palette.GREEN, 19f) { send("ANS") }
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = keyBg(Palette.RAISED, 24)
            elevation = dp(10).toFloat()
            setPadding(dp(20), dp(10), dp(12), dp(10))
            visibility = View.GONE
            isClickable = true
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(callKind); addView(caller)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(decline, LinearLayout.LayoutParams(dp(120), dp(56)).apply { marginStart = dp(8) })
            addView(accept, LinearLayout.LayoutParams(dp(120), dp(56)).apply { marginStart = dp(8) })
        }
    }

    // ---------- behaviour ----------

    private fun appIcon(app: AppCatalog.App): ImageView {
        val bmp = BikeState.icons[app.pkg]
        return ImageView(this).apply {
            if (bmp != null) setImageBitmap(bmp) else {
                // a clean lettered fallback tile
                setImageDrawable(null)
                background = rounded(Palette.CARD, 16)
            }
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
    }

    private fun openApp(pkg: String) {
        val app = BikeState.catalog.apps[pkg] ?: AppCatalog.App(pkg, if (pkg == PhoneListener.MAPS) "Maps" else pkg)
        openPkg = pkg
        mainOff = true // the phone blacks itself out when an app is on the bike; moon turns it back on
        send("DARK") // tells the main phone to keep renewing dark mode while we're connected
        BikeState.catalog.opened(pkg)
        AppStore.savePrefs()
        send(AppMessages.open(pkg))
        placeScreen(stageCell)
        if (BikeState.projection != null) screen.open(pkg)
        appStageIcon.removeAllViews()
        appStageIcon.addView(appIcon(app), FrameLayout.LayoutParams(-1, -1))
        appStageName.text = app.label
        BikeState.icons[pkg]?.let { railApp.setImageBitmap(it) } ?: railApp.setImageDrawable(null)
        render()
        arrive(appArea)
        appArea.post { placeBall(); setDock(false) } // just the ball; tap it for controls
    }

    /** Black out / light up the main phone (over Bluetooth, so it works from anywhere on the bike). */
    private fun togglePhoneScreen() {
        // the main phone reports back (P message); the moon and the notice follow that, not a guess
        send(if (BikeState.phoneDark) "LIGHT" else "DARK")
    }

    private fun goHome() {
        openPkg = null
        if (mapMode) showMapOnHome() else screen.leave()
        render()
        arrive(dashboard)
    }

    // ---------- the ride game: smooth riding scores, speed never does ----------

    /** Once a second: feed the speed into the stats and react to what happened. */
    private var ticks = 0
    private val rideTick = object : Runnable {
        override fun run() {
            if (++ticks % 60 == 0) followDaylight() // once a minute: day/night by the clock
            BikeState.speed?.takeIf { recording }?.let { kmh ->
                when (recorder.tick(kmh, android.os.SystemClock.elapsedRealtime())) {
                    RideStats.Event.HARSH_ACCEL, RideStats.Event.HARSH_BRAKE -> {
                        // a short amber flash on the gauge, nothing more — no drama while moving
                        gauge.tone = Palette.AMBER
                        main.removeCallbacks(calm); main.postDelayed(calm, 2500)
                    }
                    else -> Unit
                }
                updateRideUi()
            }
            // GPS drifts above walking pace indoors, so only clearly riding hides it; level() itself
            // refuses unless the phone is physically still
            val kmh = BikeState.speed ?: 0
            levelPill?.visibility = View.GONE // Level lean lives in Control Center now
            smoothBox?.visibility = if (kmh >= RideStats.MOVING_KMH && !mapMode) View.VISIBLE else View.GONE
            main.postDelayed(this, 1000)
        }
    }

    private val calm = Runnable { gauge.tone = Palette.GREEN }

    private fun updateRideUi() {
        val sm = recorder.stats.smooth
        smoothScore.text = sm.toString()
        smoothScore.setTextColor(when { sm >= 85 -> Palette.GREEN; sm >= 70 -> Palette.AMBER; else -> Palette.RED })
        val streakMin = recorder.stats.streakMs / 60_000
        smoothCaption.text = if (streakMin >= 1) "smooth, $streakMin min streak" else "smooth"
    }

    /** The turn sign comes alive: a new instruction slides in, the bar fills, the arrow pulses close in. */
    private fun animateTurn(step: Maneuver.Step) {
        if (step.instruction != lastManeuver) {
            val first = lastManeuver == null
            lastManeuver = step.instruction
            if (!first) {
                navCard.translationX = dp(70).toFloat(); navCard.alpha = 0f
                navCard.animate().translationX(0f).alpha(1f).setDuration(480).setInterpolator(Motion.spring).withLayer().start()
            }
        }
        val m = Maneuver.meters(step.distance)
        if (m == null) {
            stopPulse()
            return
        }
        roadScene.kind = step.kind
        // the scene builds over the last 400 m, however far away the turn was when we first heard of it
        roadScene.approach = (1 - m / 400.0).toFloat().coerceIn(0f, 1f)
        if (m <= 80) startPulse() else stopPulse()
    }

    private fun clearTurn() {
        if (::roadScene.isInitialized) { roadScene.kind = Maneuver.Kind.NONE; roadScene.approach = 0f }
        lastManeuver = null
        stopPulse()
    }

    private fun startPulse() {
        if (pulse?.isRunning == true) return
        pulse = android.animation.ValueAnimator.ofFloat(1f, 1.16f).apply {
            duration = 420
            repeatMode = android.animation.ValueAnimator.REVERSE
            repeatCount = android.animation.ValueAnimator.INFINITE
            addUpdateListener { val v = it.animatedValue as Float; navArrow.scaleX = v; navArrow.scaleY = v }
            start()
        }
    }

    private fun stopPulse() {
        pulse?.cancel(); pulse = null
        navArrow.scaleX = 1f; navArrow.scaleY = 1f
    }

    /** 125 cc / Street / Superbike: gauge range and what counts as harsh. */
    private fun cycleProfile(): RideProfile {
        profile = profile.next()
        getSharedPreferences("bikescreen", MODE_PRIVATE).edit().putString("rideProfile", profile.name).apply()
        recorder.reset(profile) // a fresh ride with the new bike's rules
        updateRideUi()
        render()
        return profile
    }

    /** Top of the home screen: the road-sign card, or the live map. Toggle sits in the corner. */
    private fun buildTopCell(): FrameLayout {
        mapHolder = FrameLayout(this).apply {
            background = rounded(Palette.CARD, 22)
            clipToOutline = true
            visibility = View.GONE
        }
        chipArrow = Icon(this, "turn_straight").apply { tint = Palette.INK }
        chipText = text(17f, Palette.INK, bold = true, lines = 1)
        turnChip = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = keyBg(Palette.SIGN, 16)
            setPadding(dp(8), dp(6), dp(14), dp(6))
            elevation = dp(4).toFloat()
            visibility = View.GONE
            addView(chipArrow, LinearLayout.LayoutParams(dp(30), dp(30)))
            addView(chipText, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
        }
        // Turns | Map: the next turn big, or the live Google Maps right here beside music and apps
        fun tab(label: String, map: Boolean) = text(14f, Palette.TEXT, bold = true).apply {
            text = label
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(8), dp(16), dp(8))
            onTap { if (mapMode != map) setMapMode(map) }
        }
        turnsTab = tab("Turns", false)
        mapTab = tab("Map", true)
        modeSwitch = LinearLayout(this).apply {
            background = glass(20)
            elevation = dp(4).toFloat()
            setPadding(dp(3), dp(3), dp(3), dp(3))
            addView(turnsTab); addView(mapTab)
        }
        fullMap = pill("Full screen", Palette.GLASS, 14f, Palette.TEXT) { openApp(PhoneListener.MAPS) }.apply {
            setPadding(dp(16), dp(8), dp(16), dp(8))
            elevation = dp(4).toFloat()
        }
        mapNote = text(16f, Palette.DIM, lines = 4).apply {
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(56), dp(28), dp(20)) // below the switch
        }
        mapHolder.addView(mapNote, FrameLayout.LayoutParams(-1, -1))
        // switch between the animated road (Vibe) and a calm turn-by-turn view (Turns)
        viewToggle = pill("Start ride", Palette.GLASS, 14f, Palette.TEXT) { if (recording) endRide() else startRide(byNav = false) }.apply {
            setPadding(dp(16), dp(8), dp(16), dp(8))
            elevation = dp(4).toFloat()
        }
        return FrameLayout(this).apply {
            roadScene = RoadScene(context)
            addView(roadScene, FrameLayout.LayoutParams(-1, -1))
            addView(navCard, FrameLayout.LayoutParams(-1, -1))
            addView(mapHolder, FrameLayout.LayoutParams(-1, -1))
            // over the map the gauge is hidden, so the next turn rides in its corner
            addView(turnChip, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply {
                val m = dp(10); setMargins(m, m, m, m)
            })
            addView(modeSwitch, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
                val m = dp(10); setMargins(m, m, m, m)
            })
            addView(viewToggle, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
                val m = dp(10); setMargins(m, m, m, m)
            })
            addView(fullMap, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
                val m = dp(10); setMargins(m, m, m, m)
            })
            // lean angle: park upright and still, tap Level (only while stopped)
            levelPill = pill("Level lean", Palette.GLASS, 13f, Palette.TEXT) { levelLean() }.apply {
                setPadding(dp(14), dp(7), dp(14), dp(7))
            }
            addView(levelPill, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { // opposite the gauge
                val m = dp(12); setMargins(m, m, m, m)
            })
            stopCard = buildStopCard()
            addView(stopCard, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        }
    }

    /** End-of-ride card: one hero (max lean, left | right) over a quiet row of four numbers. */
    private fun buildStopCard(): FrameLayout {
        fun num(size: Float) = text(size, Palette.TEXT, bold = true, lines = 1).apply { gravity = Gravity.CENTER }
        fun label(s: String) = text(12f, Palette.DIM).apply { text = s; gravity = Gravity.CENTER }
        stopVerdict = text(20f, Palette.TEXT, bold = true, lines = 1)
        stopBests = text(15f, Palette.SIGN, bold = true, lines = 2).apply { visibility = View.GONE }
        stopLeanL = num(if (landscape) 54f else 48f)
        stopLeanR = num(if (landscape) 54f else 48f)
        stopTop = num(22f); stopSmooth = num(22f); stopTime = num(22f); stopHarsh = num(22f)
        stopLean = stopLeanR // the old single field now means "right"; left has its own
        fun cell(v: TextView, l: String) = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            addView(v); addView(label(l))
        }
        val hero = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            addView(cell(stopLeanL, "left"), LinearLayout.LayoutParams(0, -2, 1f))
            addView(text(13f, Palette.DIM).apply { text = "max lean"; gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(6), 0, dp(6), dp(14)) })
            addView(cell(stopLeanR, "right"), LinearLayout.LayoutParams(0, -2, 1f))
        }
        stopHero = hero
        val row = LinearLayout(this).apply {
            addView(cell(stopTop, "top km/h"), LinearLayout.LayoutParams(0, -2, 1f))
            addView(cell(stopSmooth, "smooth"), LinearLayout.LayoutParams(0, -2, 1f))
            addView(cell(stopTime, "minutes"), LinearLayout.LayoutParams(0, -2, 1f))
            addView(cell(stopHarsh, "harsh"), LinearLayout.LayoutParams(0, -2, 1f))
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(20), dp(24), dp(22))
            addView(stopVerdict, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
            addView(stopBests, LinearLayout.LayoutParams(-1, -2).apply { topMargin = -dp(8); bottomMargin = dp(14) })
            addView(hero, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) })
            addView(View(context).apply { setBackgroundColor(Palette.HAIRLINE) }, LinearLayout.LayoutParams(-1, maxOf(1, dp(1) / 2)))
            addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
        }
        return FrameLayout(this).apply {
            background = sheet(28) // near-solid: the turn text behind must not show through the numbers
            elevation = dp(12).toFloat()
            visibility = View.GONE
            isClickable = true
            // tap the summary: the full report (saved on a background thread, so give it a moment)
            setOnClickListener { hideStopCard(); val id = recorder.start; main.postDelayed({ openReport(id) }, 300) }
            addView(panel, FrameLayout.LayoutParams(dp(if (landscape) 420 else 330), -2))
        }
    }

    private fun showStopCard(bests: List<String>) {
        val st = recorder.stats
        stopVerdict.text = st.verdict()
        stopBests.text = "New best: " + bests.joinToString("  ·  ")
        stopBests.visibility = if (bests.isEmpty()) View.GONE else View.VISIBLE
        stopCard.visibility = View.VISIBLE
        stopCard.alpha = 0f; stopCard.scaleX = 0.94f; stopCard.scaleY = 0.94f
        stopCard.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(420).setInterpolator(Motion.spring).withLayer().start()
        countUp(stopTop, st.topKmh)
        countUp(stopSmooth, st.smooth)
        countUp(stopTime, (st.movingMs / 60_000L).toInt())
        countUp(stopHarsh, st.harshEvents)
        // the hero only when lean was measured (needs Level once); otherwise the numbers carry the card
        stopHero.visibility = if (maxOf(st.maxLeanLeft, st.maxLeanRight) > 0) View.VISIBLE else View.GONE
        countUp(stopLeanL, st.maxLeanLeft, "°")
        countUp(stopLeanR, st.maxLeanRight, "°")
        main.removeCallbacks(hideStop)
        main.postDelayed(hideStop, 12_000)
    }

    private val hideStop = Runnable { hideStopCard() }

    /** One ride's full report, over everything. */
    private fun openReport(start: Long) {
        val all = RideLog.all(this)
        val ride = all.firstOrNull { it.start == start } ?: return
        var v: View? = null
        v = RideReport.build(this, ride, all) { v?.pop { root.removeView(v) } }
        root.push(v)
    }

    /** Ride history: totals on top, newest ride first; tap a ride for its report. Clear needs two taps. */
    private fun showRides() {
        val rides = RideLog.all(this).sortedByDescending { it.start }
        val overlay = FrameLayout(this).apply { setBackgroundColor(Palette.BG); isClickable = true } // its own screen
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(28), dp(20), dp(24)) }
        list.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(text(30f, bold = true).apply { text = "Rides" }, LinearLayout.LayoutParams(0, -2, 1f))
            var armed = false
            if (rides.isNotEmpty()) addView(pill("Clear", Palette.RAISED, 15f, Palette.RED) {
                if (!armed) { armed = true; Toast.makeText(context, "Tap Clear again to delete all rides", Toast.LENGTH_SHORT).show() }
                else { RideLog.clear(context); root.removeView(overlay) }
            }, LinearLayout.LayoutParams(-2, dp(44)).apply { marginEnd = dp(8) })
            addView(pill("Sync", Palette.RAISED, 15f) {
                if (!BikeState.connected) Toast.makeText(context, "Connect your phone first", Toast.LENGTH_SHORT).show()
                else { BikeState.syncRides?.invoke(); Toast.makeText(context, "Sending rides to your phone…", Toast.LENGTH_SHORT).show() }
            }, LinearLayout.LayoutParams(-2, dp(44)).apply { marginEnd = dp(8) })
            addView(pill("Done", Palette.SIGN, 15f, Palette.INK) { root.removeView(overlay) }, LinearLayout.LayoutParams(-2, dp(44)))
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
        RideReport.fillList(this, list, rides) { openReport(it) }
        overlay.addView(ScrollView(this).apply { addView(list) }, FrameLayout.LayoutParams(-1, -1))
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
    }

    /** The dock with a grabber under it: tap the grabber, or swipe up starting on the icons, for all apps. */
    private fun dockWithGrabber(): View {
        val wrap = object : LinearLayout(this) {
            private var downY = 0f
            override fun onInterceptTouchEvent(e: android.view.MotionEvent): Boolean {
                when (e.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> downY = e.rawY
                    android.view.MotionEvent.ACTION_MOVE -> if (downY - e.rawY > dp(36)) { openLauncher(); return true }
                }
                return false
            }
        }
        wrap.orientation = LinearLayout.VERTICAL
        wrap.addView(pinnedStrip, LinearLayout.LayoutParams(-1, 0, 1f))
        wrap.addView(FrameLayout(this).apply {
            contentDescription = "All apps"
            onTap { openLauncher() }
            addView(View(context).apply { background = rounded(Palette.DIM, 3) },
                FrameLayout.LayoutParams(dp(44), dp(5), Gravity.CENTER))
        }, LinearLayout.LayoutParams(-1, dp(20)))
        return wrap
    }

    // ---------- Control Center (tap the top bar) ----------
    private var controls: View? = null
    private var ccMoon: Icon? = null
    private var ccMoonSub: TextView? = null
    private val closeControls = Runnable { hideControls() }

    private fun showControls() {
        if (controls != null) return
        fun tile(icon: View, title: String, sub: TextView, action: () -> Unit) = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Palette.RAISED, 22)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            addView(icon, LinearLayout.LayoutParams(dp(30), dp(30)))
            addView(text(16f, bold = true).apply { text = title; setPadding(0, dp(8), 0, 0) })
            addView(sub)
            onTap { action(); bumpControls() }
        }
        fun sub(t: String) = text(13f, Palette.DIM, lines = 2).apply { text = t }
        val moon = Icon(this, "moon").apply { tint = if (BikeState.phoneDark) Palette.SIGN else Palette.TEXT }
        val moonSub = sub(if (BikeState.phoneDark) "Off" else "On")
        ccMoon = moon; ccMoonSub = moonSub
        val modeSub = sub(PowerMode.chosen.label)
        val grid = android.widget.GridLayout(this).apply { columnCount = if (landscape) 4 else 2 } // landscape is short: 4 across keeps it to two rows
        fun cell(v: View) = android.widget.GridLayout.LayoutParams(
            android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED), // rows: their own height, never stretched
            android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f)).apply {
            width = 0; val m = dp(5); setMargins(m, m, m, m)
        }.also { grid.addView(v, it) }
        cell(tile(moon, "Phone screen", moonSub) { togglePhoneScreen() })
        cell(tile(Icon(this, "turn_straight").apply { tint = Palette.TEXT }, "Battery", modeSub) {
            val m = PowerMode.next(this); modeSub.text = m.label
            Toast.makeText(this, "${m.label}: ${m.about}", Toast.LENGTH_SHORT).show()
            applyPower(); render()
        })
        cell(tile(Icon(this, "turn_arrive").apply { tint = Palette.TEXT }, "Rides", sub("History")) { hideControls(); showRides() })
        cell(tile(Icon(this, "turn_uturn").apply { tint = Palette.TEXT }, "Level lean", sub("Bike upright and still")) { levelLean() })
        cell(tile(Icon(this, "lock").apply { tint = Palette.TEXT }, "Lock touch", sub("For rain. Hold volume to unlock")) { hideControls(); setTouchLock(true) })
        cell(tile(Icon(this, "turn_arrive").apply { tint = Palette.TEXT }, "Check connection", sub("Test every link")) { hideControls(); showSelfCheck() })
        cell(tile(Icon(this, "back").apply { tint = Palette.RED }, "Exit Apex", sub("Stops the link and bike Wi-Fi")) { hideControls(); exit() })
        cell(tile(Icon(this, "home").apply { tint = Palette.TEXT }, "Change role", sub("Use this as your main phone")) { hideControls(); confirmChangeRole() })
        val volume = LinearLayout(this).apply {
            background = rounded(Palette.RAISED, 22)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
            addView(roundButton("minus", 52, Palette.CARD) { send("VDN"); bumpControls() }, LinearLayout.LayoutParams(dp(52), dp(52)))
            addView(text(16f, bold = true).apply { text = "Volume"; gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(roundButton("plus", 52, Palette.CARD) { send("VUP"); bumpControls() }, LinearLayout.LayoutParams(dp(52), dp(52)))
        }
        // frosted, like ColorOS's control centre: the dashboard shows through blurred; the tiles stay solid
        val panel = Glass(this, 30, dashboard, appArea).apply {
            elevation = dp(16).toFloat()
            isClickable = true // taps inside don't close it
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(12), dp(12), dp(12))
                addView(grid, LinearLayout.LayoutParams(-1, -2))
                addView(volume, LinearLayout.LayoutParams(-1, -2).apply { val m = dp(5); setMargins(m, m, m, m) })
            }, FrameLayout.LayoutParams(-1, -2))
        }
        val scrim = FrameLayout(this).apply {
            setBackgroundColor(if (Palette.dark) 0x59000000 else 0x29000000) // the blur does the separating
            isClickable = true
            setOnClickListener { hideControls() } // tap outside closes
            addView(panel, FrameLayout.LayoutParams(if (landscape) minOf(dp(780), resources.displayMetrics.widthPixels - dp(24)) else dp(360), -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = dp(12)
            })
        }
        root.addView(scrim, FrameLayout.LayoutParams(-1, -1))
        controls = scrim
        panel.translationY = -dp(40).toFloat(); panel.alpha = 0f
        panel.animate().translationY(0f).alpha(1f).setDuration(260).setInterpolator(Motion.spring).start()
        bumpControls()
    }

    /** Self-check: test each link for real, show ✓ / ✗ with what to do. */
    private fun showSelfCheck() {
        val overlay = FrameLayout(this).apply { setBackgroundColor(Palette.BG); isClickable = true }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(28), dp(20), dp(24)) }
        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun runIt() {
            rows.removeAllViews()
            rows.addView(text(16f, Palette.DIM).apply { text = "Testing…" })
            Thread {
                val results = SelfCheck.run(this@BikeActivity)
                main.post {
                    rows.removeAllViews()
                    results.forEach { r ->
                        rows.addView(card(vertical = false).apply {
                            gravity = Gravity.CENTER_VERTICAL
                            addView(text(24f, if (r.ok) Palette.GREEN else Palette.AMBER, bold = true).apply {
                                text = if (r.ok) "✓" else "!"; gravity = Gravity.CENTER
                            }, LinearLayout.LayoutParams(dp(36), -2))
                            addView(LinearLayout(context).apply {
                                orientation = LinearLayout.VERTICAL
                                addView(text(17f, bold = true).apply { text = r.name })
                                addView(text(14f, Palette.DIM, lines = 4).apply { text = r.detail })
                            }, LinearLayout.LayoutParams(0, -2, 1f))
                        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
                    }
                }
            }.start()
        }
        list.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(text(28f, bold = true).apply { text = "Connection" }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(pill("Done", Palette.SIGN, 15f, Palette.INK) { root.removeView(overlay) }, LinearLayout.LayoutParams(-2, dp(44)))
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
        list.addView(rows, LinearLayout.LayoutParams(-1, -2))
        list.addView(LinearLayout(this).apply {
            addView(pill("Test again", Palette.RAISED, 15f) { runIt() }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) })
            addView(pill("Restart bike Wi-Fi", Palette.RAISED, 15f) {
                BikeState.restartWifi?.invoke()
                Toast.makeText(this@BikeActivity, "Restarting the bike Wi-Fi… test again in 10 s", Toast.LENGTH_LONG).show()
            }, LinearLayout.LayoutParams(0, dp(48), 1f))
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        overlay.addView(ScrollView(this).apply { addView(list) }, FrameLayout.LayoutParams(-1, -1))
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        runIt()
    }

    private fun bumpControls() { main.removeCallbacks(closeControls); main.postDelayed(closeControls, 8000) }

    private fun hideControls() {
        val c = controls ?: return
        controls = null; ccMoon = null; ccMoonSub = null
        main.removeCallbacks(closeControls)
        c.animate().alpha(0f).setDuration(160).withEndAction { root.removeView(c) }.start()
    }

    // ---------- Vibe (animated road) or Turns (just the next turn) ----------
    private var turnsMode = false

    /** Turns: one centred column (big arrow, huge distance, street) below the pills. Vibe: the sign row. */
    private var navLayoutKey = ""
    private fun applyNavLayout() {
        val text = navDist.parent as LinearLayout
        // pairing screen (QR) uses the same calm layout as Turns
        val centred = turnsMode || !BikeState.connected
        navLayoutKey = "$centred"
        if (centred && landscape) {
            // wide and short: big picture left, words right, both centred top-to-bottom
            navCard.orientation = LinearLayout.HORIZONTAL
            navCard.gravity = Gravity.CENTER_VERTICAL
            navCard.setPadding(dp(28), dp(56), dp(28), dp(20)) // clear of the pills
            val big = LinearLayout.LayoutParams(dp(170), dp(170))
            navArrow.layoutParams = big
            navImage.layoutParams = LinearLayout.LayoutParams(dp(170), dp(170))
            text.layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(28) }
            text.gravity = Gravity.CENTER_VERTICAL
            navDist.gravity = Gravity.START; navInstruction.gravity = Gravity.START
        } else if (centred) {
            navCard.orientation = LinearLayout.VERTICAL
            navCard.gravity = Gravity.CENTER_HORIZONTAL
            navCard.setPadding(dp(20), dp(72), dp(20), dp(16)) // clear of the Turns | Map switch
            // the arrow takes what the panel has left after the pills, the words and the gauge (split bar dragged up)
            val panelH = (navCard.parent as? View)?.height ?: 0
            val a = if (panelH <= 0) dp(190) else (panelH - dp(320)).coerceIn(dp(90), dp(190))
            navArrow.layoutParams = LinearLayout.LayoutParams(a, a)
            navImage.layoutParams = LinearLayout.LayoutParams(a, a)
            text.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
            text.gravity = Gravity.CENTER_HORIZONTAL
            navDist.gravity = Gravity.CENTER; navInstruction.gravity = Gravity.CENTER
        } else {
            navCard.orientation = LinearLayout.HORIZONTAL
            navCard.gravity = Gravity.TOP
            navCard.setPadding(dp(18), dp(16), dp(24), dp(16))
            navArrow.layoutParams = LinearLayout.LayoutParams(dp(if (landscape) 96 else 112), -1)
            navImage.layoutParams = LinearLayout.LayoutParams(dp(if (landscape) 96 else 112), -1)
            text.layoutParams = LinearLayout.LayoutParams(0, -1, 1f).apply { leftMargin = dp(10); rightMargin = dp(72) }
            text.gravity = Gravity.TOP
            navDist.gravity = Gravity.START; navInstruction.gravity = Gravity.START
        }
    }

    private fun setTurnsMode(on: Boolean) {
        turnsMode = on
        applyNavLayout()
        getSharedPreferences("bikescreen", MODE_PRIVATE).edit().putBoolean("turnsMode", on).apply()
        viewToggle.text = if (on) "Vibe" else "Turns"
        render()
    }

    private fun hideStopCard() {
        if (stopCard.visibility != View.VISIBLE) return
        stopCard.animate().alpha(0f).scaleX(0.9f).scaleY(0.9f).setDuration(180).setInterpolator(Motion.leave)
            .withEndAction { stopCard.visibility = View.GONE }.start()
    }

    /** Numbers tick up from zero — the score-tally beat. */
    private fun countUp(v: TextView, to: Int, unit: String = "") {
        android.animation.ValueAnimator.ofInt(0, to).apply {
            duration = 900
            interpolator = Motion.arrive
            addUpdateListener { v.text = "${it.animatedValue as Int}$unit" }
            start()
        }
    }

    /** The live picture moves between the home-screen map and the full app stage. */
    private fun placeScreen(target: FrameLayout) {
        val v = screen.view
        // the Map panel is small: Maps draws its buttons and sheets smaller there, so the map shows
        screen.scale = if (target === mapHolder) MAP_PANEL_SCALE else 1f
        if (v.parent === target) return
        (v.parent as? android.view.ViewGroup)?.removeView(v)
        target.addView(v, 0, FrameLayout.LayoutParams(-1, -1))
    }

    private fun setMapMode(on: Boolean) {
        mapMode = on
        getSharedPreferences("bikescreen", MODE_PRIVATE).edit().putBoolean("mapMode", on).apply()
        if (openPkg == null) { if (on) showMapOnHome() else screen.leave() }
        render()
    }

    private fun showMapOnHome() {
        placeScreen(mapHolder)
        screen.open(PhoneListener.MAPS)
    }

    /** Dashboard quick-launch: your pinned apps, then an "All apps" tile. */
    private fun fillPinned() {
        // only rebuild when the pins (or their icons) changed — not on every battery or song update
        val key = BikeState.catalog.pins.joinToString() + "|" + BikeState.catalog.pins.count { it in BikeState.icons } + "|" + landscape
        if (key == lastPinnedKey) return
        lastPinnedKey = key
        pinnedStrip.removeAllViews()
        fun cell(content: View, label: String, tap: () -> Unit, hold: (() -> Unit)? = null): View =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                background = pressable(Color.TRANSPARENT, 18)
                if (landscape) setPadding(dp(4), dp(4), dp(4), dp(4)) else setPadding(dp(4), dp(8), dp(4), dp(8))
                addView(FrameLayout(context).apply {
                    background = keyBg(Palette.RAISED, 18)
                    addView(content, FrameLayout.LayoutParams(-1, -1).apply { val p = dp(9); setMargins(p, p, p, p) })
                }, LinearLayout.LayoutParams(dp(50), dp(50)))
                // landscape: icons only (the right column is short); portrait keeps the labels
                if (!landscape) addView(text(12f, Palette.DIM, lines = 1).apply { text = label; gravity = Gravity.CENTER },
                    LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) })
                contentDescription = label
                onTap(tap)
                hold?.let { setOnLongClickListener { performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); it(); true } }
            }

        // Portrait: one row of 5 (3 pins + All apps + Phone screen). Landscape: rows of 3.
        // landscape: two rows of 4 always fit under the music card
        val columns = if (landscape) 4 else 5
        // apps only (Apple's rule): 5 in portrait, two rows of 4 in landscape; controls live in Control Center
        val pins = BikeState.catalog.pins.mapNotNull { BikeState.catalog.apps[it] }.take(if (landscape) 8 else 5)
        val cells = ArrayList<View>()
        pins.forEach { app ->
            cells += cell(appIcon(app), app.label, { openApp(app.pkg) }, {
                BikeState.catalog.togglePin(app.pkg); AppStore.savePrefs(); fillPinned()
            })
        }
        if (cells.isEmpty()) { // nothing docked yet: say how
            cells += cell(Icon(this, "grid").apply { tint = Palette.TEXT }, "Add apps", { openLauncher() })
        }

        cells.chunked(columns).forEach { rowCells ->
            pinnedStrip.addView(LinearLayout(this).apply {
                rowCells.forEach { addView(it, LinearLayout.LayoutParams(0, -2, 1f)) }
                // keep tiles the same width in a short last row
                repeat(columns - rowCells.size) { addView(View(context), LinearLayout.LayoutParams(0, 1, 1f)) }
            }, LinearLayout.LayoutParams(-1, -2))
        }
    }

    /** Leave for real: save a ride in progress, stop the link and bike Wi-Fi, back to Android's home screen.
     *  The role is kept, so opening Apex again goes straight to the dashboard. */
    private fun exit() {
        stopBike()
        startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finishAndRemoveTask()
    }

    private fun stopBike() {
        if (recording) endRide()
        BikeState.exit = null
        stopService(Intent(this, BikeLinkService::class.java))
    }

    private fun render() {
        val s = BikeState
        // a setup code for the phone to scan: Wireless debugging pairing, or the bike Wi-Fi for its camera
        val adbQr = (s.adbQr ?: s.wifiQr).takeIf { s.connected }
        if (adbQr != setupQrText) {
            setupQrText = adbQr
            setupQrImage.setImageBitmap(adbQr?.let { qrBitmap(it) })
            val wifi = s.adbQr == null
            setupQrTitle.text = if (wifi) "Save the bike Wi-Fi" else "Set up your phone"
            setupQrHint.text = if (wifi) "Scan this with your phone's camera and tap Join. Your phone then joins the bike by itself on every ride."
                else "On your phone: Wireless debugging → Pair device with QR code, then point it here."
        }
        setupQr.visibility = if (adbQr != null) View.VISIBLE else View.GONE
        val projecting = openPkg != null && s.projection != null
        val live = projecting && screen.streaming

        // which layer shows
        dashboard.visibility = if (openPkg == null) View.VISIBLE else View.GONE
        appArea.visibility = if (openPkg != null) View.VISIBLE else View.GONE
        // home screen can show the live map (Map / Turns toggle) instead of the road-sign card
        val mapOnHome = openPkg == null && mapMode && s.connected && s.projection != null
        val mapPanel = openPkg == null && mapMode && s.connected // the Map side, live or explaining why not
        screen.view.visibility = if (projecting || mapOnHome) View.VISIBLE else View.GONE
        mapHolder.visibility = if (mapPanel) View.VISIBLE else View.GONE
        navCard.visibility = if (mapPanel) View.INVISIBLE else View.VISIBLE
        mapNote.visibility = if (mapPanel && !(mapOnHome && screen.streaming)) View.VISIBLE else View.GONE
        mapNote.text = if (s.projection == null)
            "The live map needs app sharing.\nOn your phone: Apex → Setup → Apps on the bike → Fix."
        else screen.note
        modeSwitch.visibility = if (s.connected) View.VISIBLE else View.GONE
        for ((tab, on) in listOf(turnsTab to !mapMode, mapTab to mapMode)) {
            tab.background = if (on) rounded(Palette.SIGN, 17) else null
            tab.setTextColor(if (on) Palette.INK else Palette.DIM)
        }
        fullMap.visibility = if (mapOnHome) View.VISIBLE else View.GONE
        viewToggle.visibility = if (s.connected) View.VISIBLE else View.GONE
        viewToggle.text = if (recording) "●  End ride" else "Start ride"
        viewToggle.setTextColor(if (recording) Palette.RED else Palette.TEXT)
        // Google Maps decides too: a route starting starts the ride, the route ending ends it
        val navNow = s.nav != null
        if (navNow && !hadNav) startRide(byNav = true)
        if (!navNow && hadNav && rideByNav) endRide()
        hadNav = navNow
        gaugeOverlay?.visibility = if (mapMode || !s.connected) View.GONE else View.VISIBLE // no gauges before a phone connects
        appStage.visibility = if (openPkg != null && !live) View.VISIBLE else View.GONE
        appStageNote.text = if (s.projection == null)
            "Your phone isn't sharing its apps yet.\nOn the main phone: Apex → Setup → Apps on the bike → Fix."
        else screen.note

        // status row
        val wifiBad = s.connected && !s.wifiProblem.isNullOrEmpty()
        linkDot.text = when {
            !s.connected -> "○ Not connected" // the big heading says what to do
            wifiBad -> "⚠ Bike Wi-Fi: tap to fix"
            s.wifiProblem == null -> "● Wi-Fi starting…"
            else -> "●" // all good: just the green light
        }
        if (touchLocked) linkDot.text = "${linkDot.text}  Touch locked"
        linkDot.setTextColor(if (s.connected && !wifiBad) Palette.GREEN else Palette.AMBER)
        val mb = s.mainBattery
        setBattery(batteryPhone, "Phone", mb?.let { it.getOrElse(1) { "?" } + "%" + if (it.getOrNull(2) == "1") "⚡" else "" } ?: "--")
        setBattery(batteryBike, "Bike", bikeBattery)
        // rooted + on the charger: say the battery is resting ("Bike 75% · charger power" / "· cooling")
        when (ChargeHold.state) {
            "On charger power" -> batteryBike.text = "${batteryBike.text} · charger power"
            "Cooling" -> batteryBike.text = "${batteryBike.text} · cooling"
        }
        // a mode you picked yourself rides along ("Bike 64% · Saver"); Auto stays quiet
        if (PowerMode.chosen != PowerMode.Mode.AUTO) batteryBike.text = "${batteryBike.text} · ${PowerMode.chosen.label}"

        // the road sign
        if (navLayoutKey != "${turnsMode || !s.connected}") applyNavLayout() // pairing ↔ connected changes the layout
        if (!s.connected) {
            clearTurn()
            navCard.background = keyBg(Palette.RAISED, 22)
            roadScene.visibility = View.GONE
            navArrow.visibility = View.GONE
            navDist.setTextColor(Palette.TEXT); navInstruction.setTextColor(Palette.DIM)
            navDist.maxLines = 2
            navDist.textSize = 26f
            navDist.text = "Pair with your phone"
            // this phone not ready (Wi-Fi/Location off, battery limited)? say so first: pairing would fail anyway
            val notReady = SelfCheck.setup(this).firstOrNull { !it.ok }
            navInstruction.text = notReady?.let { "${it.detail}\nTap here to check everything." } ?: "Open Apex on your phone and scan this code."
            navCard.setOnClickListener(if (notReady != null) View.OnClickListener { showSelfCheck() } else null)
            navCard.isClickable = notReady != null
            pairQr?.let { navImage.setImageBitmap(it); navImage.visibility = View.VISIBLE }
        } else {
            // the road scene is the backdrop; text sits in its sky over a soft shade so it always reads
            navCard.background = null // plain graphite panel (the sky shade was for the old road scene)
            // on the live map the scene is covered: hide it (it stops drawing, saving battery) and the
            // gauge overlay with it, so nothing sits on top of the map
            roadScene.visibility = if (mapMode || turnsMode) View.GONE else View.VISIBLE
            navDist.setTextColor(Palette.TEXT); navInstruction.setTextColor(Palette.TEXT)
            navArrow.tint = Palette.TEXT
            val nav = s.nav
            if (nav == null) {
                clearTurn()
                navArrow.visibility = View.GONE
                navImage.visibility = View.GONE // was the pairing code
                navDist.maxLines = 1
                navDist.textSize = 34f
                navDist.text = "Ready to ride"
                navDist.gravity = Gravity.CENTER // nothing beside it: centre it
                navInstruction.text = ""
            } else {
                val parsed = Maneuver.parse(nav.getOrElse(1) { "" }, nav.getOrElse(2) { "" })
                // the main phone sends the direction (from the words, or Maps' arrow shape in any language)
                val sent = nav.getOrNull(3)?.let { runCatching { Maneuver.Kind.valueOf(it) }.getOrNull() }
                val step = if (parsed.kind == Maneuver.Kind.NONE && sent != null) parsed.copy(kind = sent) else parsed
                animateTurn(step)
                navDist.gravity = if (landscape) Gravity.START else Gravity.CENTER
                // Vibe: the road bends and the roadside chevron shows the way; Turns: a big arrow
                // Turns: Google Maps' own arrow picture when we have it (right in every language)
                val mapsArrow = BikeState.icons[NavArrow.KEY]
                navImage.setImageBitmap(mapsArrow)
                navImage.visibility = if (turnsMode && mapsArrow != null) View.VISIBLE else View.GONE
                navArrow.visibility = if (turnsMode && mapsArrow == null) View.VISIBLE else View.GONE
                navArrow.kind = "turn_" + step.kind.name.lowercase()
                if (step.distance.isNotEmpty()) {
                    navDist.maxLines = 1
                    navDist.textSize = if (landscape) 52f else 60f
                    navDist.text = step.distance
                    navInstruction.text = step.instruction
                } else {
                    navDist.maxLines = 2 // long street names wrap instead of running under the pill
                    navDist.textSize = 30f
                    navDist.text = step.instruction
                    navInstruction.text = ""
                }
            }
        }

        // small turn chip over the live map while navigating
        val step = s.nav?.let { Maneuver.parse(it.getOrElse(1) { "" }, it.getOrElse(2) { "" }) }
        turnChip.visibility = if (mapOnHome && step != null) View.VISIBLE else View.GONE
        if (step != null) {
            chipArrow.visibility = if (step.kind == Maneuver.Kind.NONE) View.GONE else View.VISIBLE
            chipArrow.kind = "turn_" + step.kind.name.lowercase()
            chipText.text = step.distance.ifEmpty { step.instruction }
        }

        song.text = s.media?.getOrNull(1)?.ifEmpty { null } ?: "Nothing playing"
        val art = BikeState.icons[CoverArt.KEY]?.takeIf { !s.media?.getOrNull(1).isNullOrEmpty() }
        if (cover.tag !== art) { cover.setImageBitmap(art); cover.tag = art }
        cover.visibility = if (art != null) View.VISIBLE else View.GONE
        tintMusicCard(art)
        artist.text = s.media?.getOrNull(2)?.ifEmpty { null } ?: " "
        play.kind = if (s.media?.getOrNull(3) == "1") "pause" else "play"
        railPlay?.kind = play.kind

        if (openPkg == null) fillPinned()

        // phone screen state reported by the main phone: moon glows while it's dark
        mainOff = s.phoneDark
        val glow = if (s.phoneDark) Palette.SIGN else Palette.TEXT
        (railMoon as? Icon)?.tint = glow
        (homeMoon as? Icon)?.tint = glow
        ccMoon?.tint = glow
        ccMoonSub?.text = if (s.phoneDark) "Off" else "On"
        val was = lastPhoneDark
        if (was != null && was != s.phoneDark) {
            Toast.makeText(this, if (s.phoneDark) "Phone screen off" else "Phone screen is on", Toast.LENGTH_SHORT).show()
        }
        lastPhoneDark = s.phoneDark

        // riding speed (from the main phone's GPS); blank until we have a fix
        val kmh = s.speed
        // number only: the gauge itself carries "km/h"
        speedView.text = kmh?.toString() ?: "0"
        gauge.setSpeed(kmh, profile.gaugeMax)
        roadScene.speed = ((kmh ?: 0).toFloat() / profile.gaugeMax).coerceIn(0f, 1f)
        roadScene.measuredLean = BikeState.lean?.toFloat() ?: leanEst.lean.takeIf { leanEst.calibrated }
        showLean(BikeState.lean?.toFloat() ?: leanEst.lean.takeIf { leanEst.calibrated })
        BikeState.lean?.let { recorder.lean(it.toFloat()) } // a simulated lean counts like a measured one
        speedView.setTextColor(if (kmh == null) Palette.DIM else Palette.TEXT) // dim 0 until GPS has a fix
        speedView.visibility = if (kmh == null && !landscape) View.GONE else View.VISIBLE
        railSpeed.text = kmh?.let { "$it km/h" } ?: ""
        // Maps shows its own speedometer and its turn banner sits where this badge is: hide it there
        railSpeed.visibility = if (kmh == null || openPkg == PhoneListener.MAPS) View.GONE else View.VISIBLE

        // call banner over everything except the launcher
        val call = s.call
        callBanner.visibility = if (call == null) View.GONE else View.VISIBLE
        if (call != null) {
            val ringing = call.getOrNull(2) == "r"
            callKind.text = if (ringing) "Incoming call" else "On call"
            caller.text = call.getOrNull(1) ?: "Call"
            accept.visibility = if (ringing) View.VISIBLE else View.GONE
            decline.text = if (ringing) "Decline" else "Hang up"
        }
    }
}
