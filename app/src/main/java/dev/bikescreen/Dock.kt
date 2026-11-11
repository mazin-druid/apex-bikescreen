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

class BikeActivity : Activity() {
    private lateinit var root: FrameLayout
    private lateinit var screen: ProjectionScreen

    // dashboard
    private lateinit var dashboard: View
    private lateinit var clock: TextClock
    private lateinit var linkDot: TextView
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
    private lateinit var chipArrow: Icon
    private lateinit var chipText: TextView
    private lateinit var mapToggle: TextView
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
    private var homeMoon: View? = null
    private var lastPhoneDark: Boolean? = null

    // ride game (rewards smooth riding, never speed)
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var profile = RideProfile.STREET
    private var rideStats = RideStats()

    // lean angle from this phone's gyro (it's bolted to the bike); see LeanEstimator
    private val leanEst = LeanEstimator()
    private var lastGyroNs = 0L
    private var levelPill: View? = null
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
            rideStats.lean(leanEst.lean)
            // a simulated lean from the main phone wins (bench testing)
            if (BikeState.lean == null && ::roadScene.isInitialized) roadScene.measuredLean = leanEst.lean
        }
        override fun onAccuracyChanged(s: android.hardware.Sensor?, a: Int) = Unit
    }

    private fun startLeanSensors() {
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
    private lateinit var speedLines: SpeedLines
    private lateinit var roadScene: RoadScene
    private lateinit var stopCard: FrameLayout
    private lateinit var stopVerdict: TextView
    private lateinit var stopTop: TextView
    private lateinit var stopSmooth: TextView
    private lateinit var stopTime: TextView
    private var lastManeuver: String? = null
    private var pulse: android.animation.ValueAnimator? = null
    private var lastPinnedKey = ""
    private var bikeBattery = "--"
    private val render = { render() }

    private val battery = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val (pct, charging) = batteryOf(i)
            bikeBattery = "$pct%" + if (charging) "⚡" else ""
            render()
        }
    }

    private fun send(cmd: String) = BikeState.send?.invoke(cmd)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Palette.BG
        preferFastestRefresh()
        window.navigationBarColor = Palette.BG
        AppStore.init(this)
        mapMode = getSharedPreferences("bikescreen", MODE_PRIVATE).getBoolean("mapMode", false)
        profile = RideProfile.of(getSharedPreferences("bikescreen", MODE_PRIVATE).getString("rideProfile", null))
        rideStats = RideStats(profile.harshAccel, profile.harshBrake)
        getSharedPreferences("bikescreen", MODE_PRIVATE).getString("leanUp", null)
            ?.split(',')?.mapNotNull { it.toFloatOrNull() }?.takeIf { it.size == 3 }
            ?.let { leanEst.setUp(it.toFloatArray()) }
        build()
        if (mapMode) showMapOnHome()
        startForegroundService(Intent(this, BikeLinkService::class.java))
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val wasOpen = openPkg
        val launcherOpen = ::launcher.isInitialized && launcher.visibility == View.VISIBLE
        build()
        wasOpen?.let { openApp(it) } ?: run { if (mapMode) showMapOnHome() }
        if (launcherOpen) openLauncher()
        render()
    }

    override fun onStart() {
        super.onStart()
        BikeState.listeners.add(render)
        registerReceiver(battery, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        window.insetsController?.hide(WindowInsets.Type.statusBars())
        main.removeCallbacks(rideTick); main.post(rideTick)
        startLeanSensors()
        render()
    }

    override fun onStop() {
        BikeState.listeners.remove(render)
        getSystemService(android.hardware.SensorManager::class.java)?.unregisterListener(leanSensors)
        runCatching { unregisterReceiver(battery) } // never crash if it wasn't registered
        main.removeCallbacks(rideTick)
        super.onStop()
    }

    /** Back always lands on the dashboard (your home screen); in-app back is the rail's Back button. */
    @Deprecated("Still called for apps without predictive back")
    override fun onBackPressed() {
        runCatching {
            when {
                ::launcher.isInitialized && launcher.visibility == View.VISIBLE -> closeLauncher()
                openPkg != null -> goHome()
                else -> Unit // already home: a riding screen never closes itself (leave via Apps → hold Exit)
            }
        }
    }

    // ---------- premium surfaces ----------

    /** A raised "key": solid fill with a faint top-light, like a backlit button. */
    private fun keyBg(color: Int, radius: Int = 20): LayerDrawable {
        val base = rounded(color, radius)
        val gloss = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x14FFFFFF, 0x00FFFFFF, 0x10000000)
        ).apply { cornerRadius = dp(radius).toFloat() }
        return LayerDrawable(arrayOf(base, gloss))
    }

    private fun roundButton(kind: String, diameter: Int = 56, bg: Int = 0xCC20242B.toInt(), action: () -> Unit): View =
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
        appStage = buildAppStage()
        rail = buildRail()
        launcher = buildLauncher()
        callBanner = buildCallBanner()

        // The app sits BESIDE the control rail (its own slim gutter), so controls never hide content.
        stageCell = FrameLayout(this).apply {
            setBackgroundColor(Palette.BG)
            addView(screen.view, FrameLayout.LayoutParams(-1, -1))
            addView(appStage, FrameLayout.LayoutParams(-1, -1))
            addView(railSpeed, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
                val m = dp(10); setMargins(m, m, m, m)
            })
        }
        appArea = LinearLayout(this).apply {
            orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            setBackgroundColor(Palette.BG)
            visibility = View.GONE
            if (landscape) {
                addView(rail, LinearLayout.LayoutParams(dp(66), -1))
                addView(stageCell, LinearLayout.LayoutParams(0, -1, 1f))
            } else {
                addView(stageCell, LinearLayout.LayoutParams(-1, 0, 1f))
                addView(rail, LinearLayout.LayoutParams(-1, dp(66)))
            }
        }

        root = FrameLayout(this).apply {
            setBackgroundColor(Palette.BG)
            addView(dashboard, FrameLayout.LayoutParams(-1, -1))             // idle dashboard
            addView(appArea, FrameLayout.LayoutParams(-1, -1))               // rail + app, side by side
            addView(callBanner, FrameLayout.LayoutParams(-1, dp(118), Gravity.TOP).apply {
                val m = dp(10); setMargins(m, m, m, m)
            })
            addView(launcher, FrameLayout.LayoutParams(-1, -1))              // app deck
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
        linkDot = text(14f, Palette.DIM, bold = true)
        batteryPhone = batteryPill("Phone")
        batteryBike = batteryPill("Bike")
        // Slim top row: time, link, two batteries. Speed and the phone-screen toggle live elsewhere
        // (the row used to overflow in portrait and push the moon off the screen).
        val status = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(4))
            addView(clock, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(14) })
            addView(linkDot, LinearLayout.LayoutParams(0, -2, 1f))
            addView(batteryPhone, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8) })
            addView(batteryBike, LinearLayout.LayoutParams(-2, -2))
        }
        // The speed sits inside a cel-shaded gauge; the number gets a hard ink shadow like a title card.
        speedView = text(if (landscape) 24f else 22f, Palette.TEXT, bold = true, lines = 1).apply {
            includeFontPadding = false
            letterSpacing = -0.02f
            gravity = Gravity.CENTER
            setShadowLayer(0.01f, dp(2).toFloat(), dp(3).toFloat(), 0xFF0A0B0D.toInt())
        }
        gauge = SpeedGauge(this)
        smoothScore = text(16f, Palette.GREEN, bold = true, lines = 1).apply {
            setShadowLayer(0.01f, dp(2).toFloat(), dp(2).toFloat(), 0xFF0A0B0D.toInt())
        }
        smoothCaption = text(13f, Palette.DIM, lines = 1)

        navArrow = Icon(this, "turn_straight").apply { tint = Palette.INK }
        navDist = text(if (landscape) 60f else 70f, Palette.INK, bold = true, lines = 1).apply {
            letterSpacing = -0.03f; includeFontPadding = false
        }
        navInstruction = text(22f, 0xDD0C0E11.toInt(), lines = 2)
        navCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP // text rides in the sky, above the road and rider
            background = keyBg(Palette.SIGN, 22)
            setPadding(dp(18), dp(16), dp(24), dp(16))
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
        song = text(19f, Palette.TEXT, bold = true, lines = 1)
        artist = text(14f, Palette.DIM, lines = 1)
        play = Icon(this, "play")
        // one accent only: yellow belongs to the turn sign, so the play key stays neutral
        play.apply { background = keyBg(Palette.RAISED, 30); tint = Palette.TEXT; setPadding(dp(15), dp(15), dp(15), dp(15)); onTap { send("PLAY") } }
        val titleBlock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(song); addView(artist)
            onTap { BikeState.media?.getOrNull(4)?.takeIf { it.isNotEmpty() }?.let { openApp(it) } }
        }
        val controls = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            addView(roundButton("prev", 44, Palette.RAISED) { send("PREV") },
                LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(8) })
            addView(play, LinearLayout.LayoutParams(dp(56), dp(56)).apply { marginEnd = dp(8) })
            addView(roundButton("next", 44, Palette.RAISED) { send("NEXT") }, LinearLayout.LayoutParams(dp(44), dp(44)))
        }
        // Volume as one rocker, like the switch on a handlebar: + over − in portrait, − | + lying down
        // in landscape. Each half is a full 44 dp glove target.
        val volume = LinearLayout(this).apply {
            orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            background = keyBg(Palette.RAISED, 22)
            fun half(kind: String, cmd: String, label: String) = Icon(context, kind).apply {
                tint = Palette.TEXT
                val p = dp(13); setPadding(p, p, p, p)
                background = pressable(Color.TRANSPARENT, 22)
                contentDescription = label
                onTap { send(cmd) }
            }
            fun seam() = View(context).apply { setBackgroundColor(0x22FFFFFF) }
            val first = if (landscape) half("minus", "VDN", "Volume down") else half("plus", "VUP", "Volume up")
            val second = if (landscape) half("plus", "VUP", "Volume up") else half("minus", "VDN", "Volume down")
            addView(first, LinearLayout.LayoutParams(dp(44), dp(44)))
            addView(seam(), if (landscape) LinearLayout.LayoutParams(dp(1), dp(24)).apply { gravity = Gravity.CENTER_VERTICAL }
                else LinearLayout.LayoutParams(dp(24), dp(1)).apply { gravity = Gravity.CENTER_HORIZONTAL })
            addView(second, LinearLayout.LayoutParams(dp(44), dp(44)))
        }
        // Landscape's narrow right column: song on top, buttons underneath. Portrait: one row.
        val nowPlaying = LinearLayout(this).apply {
            orientation = if (landscape) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = keyBg(Palette.CARD, 22)
            if (landscape) {
                setPadding(dp(16), dp(12), dp(16), dp(12))
                addView(titleBlock, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
                addView(LinearLayout(context).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(controls, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(volume, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
                }, LinearLayout.LayoutParams(-1, -2))
            } else {
                setPadding(dp(16), dp(6), dp(8), dp(6))
                addView(titleBlock, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
                addView(controls, LinearLayout.LayoutParams(-2, -2))
                addView(volume, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
            }
        }
        // landscape: as tall as its content (title + key row); portrait: fits the + / − rocker
        val mediaHeight = if (landscape) -2 else dp(101)

        // Pinned apps + All apps + Phone screen, laid out in rows by fillPinned().
        pinnedStrip = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val hero = buildTopCell() // the live map or the road sign — the thing you ride by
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
            addView(cluster(gaugeSize), LinearLayout.LayoutParams(dp(gaugeSize), dp(gaugeSize)))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(0xE6121519.toInt(), 12)
                setPadding(dp(10), dp(4), dp(10), dp(4))
                minimumWidth = dp(92) // room for "smooth" even when the score is short
                addView(smoothScore); addView(smoothCaption)
            }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        }, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply {
            val m = dp(10); setMargins(m, m, m, m)
        })
        roadScene.floor = dp(gaugeSize + 14).toFloat()

        val body = if (landscape) {
            // Two columns: the hero gets full height on the left; music and apps on the right.
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(12), dp(2), dp(12), dp(12))
                addView(hero, LinearLayout.LayoutParams(0, -1, 1.7f).apply { rightMargin = dp(12) })
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(nowPlaying, LinearLayout.LayoutParams(-1, mediaHeight).apply { bottomMargin = dp(10) })
                    addView(pinnedStrip, LinearLayout.LayoutParams(-1, -2))
                }, LinearLayout.LayoutParams(0, -1, 1f))
            }
        } else {
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(2), dp(12), dp(12))
                addView(hero, LinearLayout.LayoutParams(-1, 0, 1f).apply { bottomMargin = dp(10) })
                addView(nowPlaying, LinearLayout.LayoutParams(-1, mediaHeight).apply { bottomMargin = dp(10) })
                addView(pinnedStrip, LinearLayout.LayoutParams(-1, dp(92)))
            }
        }

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.BG)
            addView(status, LinearLayout.LayoutParams(-1, -2))
            addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        }
    }

    private fun batteryPill(label: String) = text(13f, Palette.DIM, bold = true).apply {
        background = rounded(Palette.CARD, 11)
        setPadding(dp(10), dp(5), dp(10), dp(5))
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

    private fun buildRail(): LinearLayout {
        val r = LinearLayout(this).apply {
            orientation = if (landscape) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = rounded(Palette.CARD, 0) // slim solid gutter, flush to the edge
            setPadding(dp(5), dp(5), dp(5), dp(5))
        }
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
            background = rounded(0xD9121519.toInt(), 14)
            setPadding(dp(12), dp(5), dp(12), dp(5))
            elevation = dp(4).toFloat()
        }
        // Home first and in the accent colour: one tap from any app back to the bike home screen
        r.addView(Icon(this, "home").apply {
            tint = Palette.INK
            background = keyBg(Palette.SIGN, d / 2)
            val p = dp(d / 4); setPadding(p, p, p, p)
            onTap { goHome() }
        }, lp())
        r.addView(roundButton("grid", d, Palette.RAISED) { openLauncher() }, lp())
        r.addView(roundButton("back", d) { if (screen.streaming) screen.back() else goHome() }, lp())
        r.addView(roundButton("minus", d) { send("VDN") }, lp())
        r.addView(roundButton("plus", d) { send("VUP") }, lp())
        railMoon = roundButton("moon", d) { togglePhoneScreen() }
        r.addView(railMoon, lp())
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
                Toast.makeText(this@BikeActivity, "Hold Exit to leave BikeScreen", Toast.LENGTH_SHORT).show()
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
            setBackgroundColor(0xF60C0E11.toInt())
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
    private val rideTick = object : Runnable {
        override fun run() {
            BikeState.speed?.let { kmh ->
                when (rideStats.update(kmh, android.os.SystemClock.elapsedRealtime())) {
                    RideStats.Event.HARSH_ACCEL, RideStats.Event.HARSH_BRAKE -> {
                        // a short amber flash on the gauge, nothing more — no drama while moving
                        gauge.tone = Palette.AMBER
                        main.removeCallbacks(calm); main.postDelayed(calm, 2500)
                    }
                    RideStats.Event.STOPPED -> if (rideStats.movingMs >= 60_000 && openPkg == null) showStopCard()
                    RideStats.Event.MOVING -> hideStopCard()
                    else -> Unit
                }
                updateRideUi()
            }
            // GPS drifts above walking pace indoors, so only clearly riding hides it; level() itself
            // refuses unless the phone is physically still
            levelPill?.visibility = if ((BikeState.speed ?: 0) >= LEVEL_MAX_KMH || mapMode) View.GONE else View.VISIBLE
            main.postDelayed(this, 1000)
        }
    }

    private val calm = Runnable { gauge.tone = Palette.GREEN }

    private fun updateRideUi() {
        val sm = rideStats.smooth
        smoothScore.text = sm.toString()
        smoothScore.setTextColor(when { sm >= 85 -> Palette.GREEN; sm >= 70 -> Palette.AMBER; else -> Palette.RED })
        val streakMin = rideStats.streakMs / 60_000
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
                speedLines.burst()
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
        rideStats = RideStats(profile.harshAccel, profile.harshBrake) // a fresh ride with the new bike's rules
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
        mapToggle = pill("Map", Palette.INK, 14f, Palette.SIGN) { setMapMode(!mapMode) }.apply {
            setPadding(dp(16), dp(8), dp(16), dp(8))
            elevation = dp(4).toFloat()
        }
        return FrameLayout(this).apply {
            roadScene = RoadScene(context)
            addView(roadScene, FrameLayout.LayoutParams(-1, -1))
            addView(navCard, FrameLayout.LayoutParams(-1, -1))
            addView(mapHolder, FrameLayout.LayoutParams(-1, -1))
            // speed lines streak in from the edges over the sign / map
            speedLines = SpeedLines(context)
            addView(speedLines, FrameLayout.LayoutParams(-1, -1))
            addView(turnChip, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
                val m = dp(10); setMargins(m, m, m, m)
            })
            addView(mapToggle, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
                val m = dp(10); setMargins(m, m, m, m)
            })
            // lean angle: park upright and still, tap Level (only while stopped)
            levelPill = pill("Level lean", 0xCC121519.toInt(), 13f, Palette.TEXT) { levelLean() }.apply {
                setPadding(dp(14), dp(7), dp(14), dp(7))
            }
            addView(levelPill, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { // opposite the gauge
                val m = dp(12); setMargins(m, m, m, m)
            })
            stopCard = buildStopCard()
            addView(stopCard, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        }
    }

    /** The "episode result" card shown when you stop: slanted title, counting stats, halftone tone. */
    private fun buildStopCard(): FrameLayout {
        fun stat(label: String) = text(if (landscape) 30f else 26f, Palette.TEXT, bold = true, lines = 1).apply {
            gravity = Gravity.CENTER
            setShadowLayer(0.01f, dp(2).toFloat(), dp(2).toFloat(), 0xFF0A0B0D.toInt())
            tag = label
        }
        stopVerdict = text(if (landscape) 34f else 30f, Palette.SIGN, bold = true, lines = 1).apply {
            gravity = Gravity.CENTER
            rotation = -4f // the slanted title of a 90s eyecatch
            setShadowLayer(0.01f, dp(3).toFloat(), dp(4).toFloat(), 0xFF0A0B0D.toInt())
        }
        stopTop = stat("Top km/h"); stopSmooth = stat("Smooth"); stopTime = stat("Minutes"); stopLean = stat("Max lean°")
        fun col(v: TextView) = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(v)
            addView(text(12f, Palette.DIM, bold = true).apply { text = v.tag as String; gravity = Gravity.CENTER })
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(22), dp(16), dp(22), dp(18))
            addView(stopVerdict, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(12) })
            addView(LinearLayout(context).apply {
                addView(col(stopTop), LinearLayout.LayoutParams(dp(80), -2))
                addView(col(stopSmooth), LinearLayout.LayoutParams(dp(80), -2))
                addView(col(stopTime), LinearLayout.LayoutParams(dp(80), -2))
                addView(col(stopLean), LinearLayout.LayoutParams(dp(80), -2)) // hidden until the lean is levelled
            })
        }
        return FrameLayout(this).apply {
            // ink-outlined cel panel over a halftone screen-tone
            background = android.graphics.drawable.LayerDrawable(arrayOf(
                GradientDrawable().apply { setColor(0xF2121519.toInt()); cornerRadius = dp(20).toFloat(); setStroke(dp(3), 0xFF0A0B0D.toInt()) },
                Halftone(0x33FFC629, resources.displayMetrics.density),
            ))
            elevation = dp(10).toFloat()
            visibility = View.GONE
            isClickable = true
            setOnClickListener { hideStopCard() }
            addView(panel)
        }
    }

    private fun showStopCard() {
        val st = rideStats
        stopVerdict.text = st.verdict()
        stopCard.visibility = View.VISIBLE
        stopCard.alpha = 0f; stopCard.scaleX = 0.82f; stopCard.scaleY = 0.82f; stopCard.rotation = 3f
        stopCard.animate().alpha(1f).scaleX(1f).scaleY(1f).rotation(0f)
            .setDuration(520).setInterpolator(Motion.spring).withLayer().start()
        stopCard.impactFlash()
        speedLines.burst()
        countUp(stopTop, st.topKmh)
        countUp(stopSmooth, st.smooth)
        countUp(stopTime, (st.movingMs / 60_000L).toInt())
        val maxLean = maxOf(st.maxLeanLeft, st.maxLeanRight)
        (stopLean.parent as View).visibility = if (maxLean > 0) View.VISIBLE else View.GONE
        countUp(stopLean, maxLean)
        main.removeCallbacks(hideStop)
        main.postDelayed(hideStop, 12_000)
    }

    private val hideStop = Runnable { hideStopCard() }

    private fun hideStopCard() {
        if (stopCard.visibility != View.VISIBLE) return
        stopCard.animate().alpha(0f).scaleX(0.9f).scaleY(0.9f).setDuration(180).setInterpolator(Motion.leave)
            .withEndAction { stopCard.visibility = View.GONE }.start()
    }

    /** Numbers tick up from zero — the score-tally beat. */
    private fun countUp(v: TextView, to: Int) {
        android.animation.ValueAnimator.ofInt(0, to).apply {
            duration = 900
            interpolator = Motion.arrive
            addUpdateListener { v.text = (it.animatedValue as Int).toString() }
            start()
        }
    }

    /** The live picture moves between the home-screen map and the full app stage. */
    private fun placeScreen(target: FrameLayout) {
        val v = screen.view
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
        val pins = BikeState.catalog.pins.mapNotNull { BikeState.catalog.apps[it] }.take(if (landscape) 6 else 3)
        val cells = ArrayList<View>()
        pins.forEach { app ->
            cells += cell(appIcon(app), app.label, { openApp(app.pkg) }, {
                BikeState.catalog.togglePin(app.pkg); AppStore.savePrefs(); fillPinned()
            })
        }
        cells += cell(Icon(this, "grid").apply { tint = Palette.TEXT }, "All apps", { openLauncher() })
        // phone screen on/off lives here now, so it's never pushed off a crowded top row
        val moon = Icon(this, "moon").apply { tint = if (BikeState.phoneDark) Palette.SIGN else Palette.TEXT }
        homeMoon = moon
        cells += cell(moon, "Phone screen", { togglePhoneScreen() })

        cells.chunked(columns).forEach { rowCells ->
            pinnedStrip.addView(LinearLayout(this).apply {
                rowCells.forEach { addView(it, LinearLayout.LayoutParams(0, -2, 1f)) }
                // keep tiles the same width in a short last row
                repeat(columns - rowCells.size) { addView(View(context), LinearLayout.LayoutParams(0, 1, 1f)) }
            }, LinearLayout.LayoutParams(-1, -2))
        }
    }

    private fun exit() {
        stopService(Intent(this, BikeLinkService::class.java))
        getSharedPreferences("bikescreen", MODE_PRIVATE).edit().remove("role").apply()
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    private fun render() {
        val s = BikeState
        val projecting = openPkg != null && s.projection != null
        val live = projecting && screen.streaming

        // which layer shows
        dashboard.visibility = if (openPkg == null) View.VISIBLE else View.GONE
        appArea.visibility = if (openPkg != null) View.VISIBLE else View.GONE
        // home screen can show the live map (Map / Turns toggle) instead of the road-sign card
        val mapOnHome = openPkg == null && mapMode && s.connected && s.projection != null
        screen.view.visibility = if (projecting || mapOnHome) View.VISIBLE else View.GONE
        mapHolder.visibility = if (mapOnHome) View.VISIBLE else View.GONE
        navCard.visibility = if (mapOnHome) View.INVISIBLE else View.VISIBLE
        mapToggle.visibility = if (s.connected && s.projection != null) View.VISIBLE else View.GONE
        gaugeOverlay?.visibility = if (mapMode) View.GONE else View.VISIBLE
        mapToggle.text = if (mapMode) "Turns" else "Map"
        appStage.visibility = if (openPkg != null && !live) View.VISIBLE else View.GONE
        appStageNote.text = if (s.projection == null)
            "Your phone isn't sharing its apps yet.\nOn the main phone, tap the BikeScreen notification and choose Start."
        else screen.note

        // status row
        linkDot.text = if (s.connected) "● Connected" else "○ ${s.status}"
        linkDot.setTextColor(if (s.connected) Palette.GREEN else Palette.AMBER)
        val mb = s.mainBattery
        setBattery(batteryPhone, "Phone", mb?.let { it.getOrElse(1) { "?" } + "%" + if (it.getOrNull(2) == "1") "⚡" else "" } ?: "--")
        setBattery(batteryBike, "Bike", bikeBattery)

        // the road sign
        if (!s.connected) {
            clearTurn()
            navCard.background = keyBg(Palette.RAISED, 22)
            roadScene.visibility = View.GONE
            navArrow.visibility = View.GONE
            navDist.setTextColor(Palette.TEXT); navInstruction.setTextColor(Palette.DIM)
            navDist.maxLines = 2
            navDist.textSize = 30f
            navDist.text = "Waiting for your phone"
            navInstruction.text = "Open BikeScreen on your main phone and tap Connect."
        } else {
            // the road scene is the backdrop; text sits in its sky over a soft shade so it always reads
            navCard.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xB3000000.toInt(), 0x66000000, 0x00000000, 0x00000000))
            // on the live map the scene is covered: hide it (it stops drawing, saving battery) and the
            // gauge overlay with it, so nothing sits on top of the map
            roadScene.visibility = if (mapMode) View.GONE else View.VISIBLE
            navDist.setTextColor(Palette.TEXT); navInstruction.setTextColor(0xE6ECEEF0.toInt())
            navArrow.tint = Palette.TEXT
            val nav = s.nav
            if (nav == null) {
                clearTurn()
                navArrow.visibility = View.GONE
                navDist.maxLines = 1
                navDist.textSize = 34f
                navDist.text = "Ready to ride"
                navInstruction.text = "Tap Map for the live map"
            } else {
                val step = Maneuver.parse(nav.getOrElse(1) { "" }, nav.getOrElse(2) { "" })
                animateTurn(step)
                navArrow.visibility = View.GONE // the road bends and the roadside chevron shows the way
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
        artist.text = s.media?.getOrNull(2)?.ifEmpty { null } ?: " "
        play.kind = if (s.media?.getOrNull(3) == "1") "pause" else "play"

        if (openPkg == null) fillPinned()

        // phone screen state reported by the main phone: moon glows while it's dark
        mainOff = s.phoneDark
        val glow = if (s.phoneDark) Palette.SIGN else Palette.TEXT
        (railMoon as? Icon)?.tint = glow
        (homeMoon as? Icon)?.tint = glow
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
        // speed lines grow with speed (as a share of this bike's range), only while actually moving
        speedLines.setIntensity(if (kmh != null && kmh >= RideStats.MOVING_KMH && openPkg == null) kmh.toFloat() / profile.gaugeMax * 0.9f else 0f)
        speedView.setTextColor(if (kmh == null) Palette.DIM else Palette.TEXT) // dim 0 until GPS has a fix
        speedView.visibility = if (kmh == null && !landscape) View.GONE else View.VISIBLE
        railSpeed.text = kmh?.let { "$it km/h" } ?: ""
        railSpeed.visibility = if (kmh == null) View.GONE else View.VISIBLE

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
