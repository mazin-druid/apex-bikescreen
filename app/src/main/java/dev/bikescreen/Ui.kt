package dev.bikescreen

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

// ---------- look & feel ----------

internal object Palette {
    // "Road sign" cluster: asphalt greys, chalk text, one road-marking yellow sign.
    const val BG = 0xFF1A1D21.toInt()     // asphalt
    const val CARD = 0xFF23272C.toInt()
    const val RAISED = 0xFF2E333A.toInt() // kerb
    const val TEXT = 0xFFECEEF0.toInt()   // chalk
    const val DIM = 0xFF9AA1A9.toInt()    // dust
    const val SIGN = 0xFFFFC629.toInt()   // road-marking yellow
    const val INK = 0xFF121416.toInt()    // text on the sign
    const val GREEN = 0xFF3DBE6B.toInt()
    const val RED = 0xFFE5484D.toInt()
    const val AMBER = 0xFFF2994A.toInt()
}

internal fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

internal fun Context.rounded(color: Int, radius: Int = 22) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = dp(radius).toFloat()
}

internal fun Context.pressable(color: Int, radius: Int = 22) =
    RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), rounded(color, radius), null)

internal fun Context.text(
    size: Float, color: Int = Palette.TEXT, bold: Boolean = false, lines: Int = 1
) = TextView(this).apply {
    textSize = size
    setTextColor(color)
    // Condensed bold reads like road signage and fits long street names.
    if (bold) typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    maxLines = lines
    ellipsize = TextUtils.TruncateAt.END
}

/** Quiet grey label. */
internal fun Context.caption(s: String) = text(14f, Palette.DIM).apply { text = s }

/** BikeScreen's motion: one soft spring for things settling, one ease-out for things arriving. */
internal object Motion {
    /** Damped spring: settles with a ~4 % overshoot, so presses feel physical without wobbling. */
    val spring = android.animation.TimeInterpolator { t ->
        (1 - Math.exp(-7.0 * t) * Math.cos(7.0 * t)).toFloat()
    }
    /** Fast start, long gentle landing — for panels and screens coming in. */
    val arrive = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
    /** Quick exit. */
    val leave = android.view.animation.PathInterpolator(0.4f, 0f, 1f, 1f)
}

/**
 * Tap with feel: the control sinks a little under your finger and springs back on release.
 * Returning false from the touch listener keeps normal clicks and ripples working.
 */
@android.annotation.SuppressLint("ClickableViewAccessibility")
internal fun View.onTap(action: () -> Unit) {
    isClickable = true
    setOnClickListener { performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); action() }
    setOnTouchListener { v, e ->
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN ->
                v.animate().scaleX(0.94f).scaleY(0.94f).setDuration(90).setInterpolator(Motion.arrive).start()
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL ->
                v.animate().scaleX(1f).scaleY(1f).setDuration(380).setInterpolator(Motion.spring).start()
        }
        false
    }
}

/** Pick the display's fastest refresh rate (120 Hz on the OnePlus) at the current resolution. */
internal fun Activity.preferFastestRefresh() {
    runCatching {
        val d = display ?: return
        val now = d.mode
        val best = d.supportedModes
            .filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }
            .maxByOrNull { it.refreshRate } ?: return
        window.attributes = window.attributes.apply { preferredDisplayModeId = best.modeId }
    }
}

/** A rounded button with a text label. */
internal fun Context.pill(
    label: String, color: Int = Palette.RAISED, size: Float = 18f, fg: Int = Palette.TEXT, action: () -> Unit
) =
    text(size, fg, bold = true).apply {
        text = label
        gravity = Gravity.CENTER
        background = pressable(color)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        onTap(action)
    }

internal fun Context.card(vertical: Boolean = true) = LinearLayout(this).apply {
    orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
    background = rounded(Palette.CARD, 26)
    setPadding(dp(20), dp(16), dp(20), dp(16))
}

internal fun Context.fill(weight: Float, vertical: Boolean, gap: Int = 6) =
    (if (vertical) LinearLayout.LayoutParams(-1, 0, weight) else LinearLayout.LayoutParams(0, -1, weight))
        .apply { val m = dp(gap); setMargins(m, m, m, m) }

internal fun Context.wrap(gap: Int = 6) =
    LinearLayout.LayoutParams(-1, -2).apply { val m = dp(gap); setMargins(m, m, m, m) }

/** Crisp, resolution-independent media icons drawn in code (no image files needed). */
internal class Icon(ctx: Context, kind: String) : View(ctx) {
    var kind = kind
        set(v) { field = v; invalidate() }
    /** Colour of the drawing (chalk by default, ink on the yellow sign). */
    var tint = Palette.TEXT
        set(v) { field = v; paint.color = v; line.color = v; invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Palette.TEXT }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Palette.TEXT
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()

    override fun onDraw(c: Canvas) {
        val s = minOf(width, height) * 0.22f
        val x = width / 2f
        val y = height / 2f
        path.reset()
        if (kind.startsWith("turn_")) return drawTurn(c, x, y, minOf(width, height) * 0.36f)
        fun triangle(tip: Float, base: Float) {
            path.moveTo(base, y - s); path.lineTo(tip, y); path.lineTo(base, y + s); path.close()
        }
        when (kind) {
            "play" -> triangle(x + s, x - s * 0.7f)
            "pause" -> {
                c.drawRoundRect(x - s * 0.8f, y - s, x - s * 0.2f, y + s, s / 6, s / 6, paint)
                c.drawRoundRect(x + s * 0.2f, y - s, x + s * 0.8f, y + s, s / 6, s / 6, paint)
            }
            "next" -> { triangle(x + s * 0.4f, x - s * 0.8f); c.drawRect(x + s * 0.45f, y - s, x + s * 0.8f, y + s, paint) }
            "prev" -> { triangle(x - s * 0.4f, x + s * 0.8f); c.drawRect(x - s * 0.8f, y - s, x - s * 0.45f, y + s, paint) }
            "minus" -> c.drawRoundRect(x - s, y - s * 0.14f, x + s, y + s * 0.14f, s / 6, s / 6, paint)
            "plus" -> {
                c.drawRoundRect(x - s, y - s * 0.14f, x + s, y + s * 0.14f, s / 6, s / 6, paint)
                c.drawRoundRect(x - s * 0.14f, y - s, x + s * 0.14f, y + s, s / 6, s / 6, paint)
            }
            "home" -> {
                path.moveTo(x - s, y - s * 0.05f); path.lineTo(x, y - s); path.lineTo(x + s, y - s * 0.05f); path.close()
                c.drawRoundRect(x - s * 0.7f, y - s * 0.1f, x + s * 0.7f, y + s, s / 6, s / 6, paint)
            }
            "grid" -> for (i in 0..1) for (j in 0..1) {
                val l = x - s + i * s * 1.1f
                val t = y - s + j * s * 1.1f
                c.drawRoundRect(l, t, l + s * 0.9f, t + s * 0.9f, s / 5, s / 5, paint)
            }
            "back" -> {
                line.strokeWidth = s * 0.34f
                path.moveTo(x + s * 0.55f, y - s); path.lineTo(x - s * 0.45f, y); path.lineTo(x + s * 0.55f, y + s)
                c.drawPath(path, line); path.reset()
            }
            "moon" -> { // screen off
                val full = Path().apply { addCircle(x, y, s, Path.Direction.CW) }
                val bite = Path().apply { addCircle(x + s * 0.5f, y - s * 0.35f, s * 0.85f, Path.Direction.CW) }
                full.op(bite, Path.Op.DIFFERENCE)
                c.drawPath(full, paint)
            }
        }
        c.drawPath(path, paint)
    }

    /** Road-sign manoeuvre arrows: turn_left, turn_right, turn_straight, turn_uturn, turn_roundabout, turn_arrive. */
    private fun drawTurn(c: Canvas, x: Float, y: Float, k: Float) {
        line.strokeWidth = k * 0.26f
        val stem = Path()
        val head = Path()
        fun headAt(tx: Float, ty: Float, dx: Float, dy: Float) { // arrow head pointing along (dx, dy)
            val w = k * 0.42f
            head.moveTo(tx + dx * w, ty + dy * w)
            head.lineTo(tx - dy * w, ty + dx * w)
            head.lineTo(tx + dy * w, ty - dx * w)
            head.close()
        }
        when (kind) {
            "turn_straight" -> { stem.moveTo(x, y + k); stem.lineTo(x, y - k * 0.3f); headAt(x, y - k * 0.45f, 0f, -1f) }
            "turn_right" -> {
                stem.moveTo(x - k * 0.45f, y + k); stem.lineTo(x - k * 0.45f, y - k * 0.05f)
                stem.quadTo(x - k * 0.45f, y - k * 0.45f, x - k * 0.05f, y - k * 0.45f); stem.lineTo(x + k * 0.25f, y - k * 0.45f)
                headAt(x + k * 0.4f, y - k * 0.45f, 1f, 0f)
            }
            "turn_left" -> {
                stem.moveTo(x + k * 0.45f, y + k); stem.lineTo(x + k * 0.45f, y - k * 0.05f)
                stem.quadTo(x + k * 0.45f, y - k * 0.45f, x + k * 0.05f, y - k * 0.45f); stem.lineTo(x - k * 0.25f, y - k * 0.45f)
                headAt(x - k * 0.4f, y - k * 0.45f, -1f, 0f)
            }
            "turn_uturn" -> {
                stem.moveTo(x + k * 0.45f, y + k); stem.lineTo(x + k * 0.45f, y - k * 0.3f)
                stem.cubicTo(x + k * 0.45f, y - k * 1.0f, x - k * 0.45f, y - k * 1.0f, x - k * 0.45f, y - k * 0.3f)
                stem.lineTo(x - k * 0.45f, y + k * 0.1f)
                headAt(x - k * 0.45f, y + k * 0.25f, 0f, 1f)
            }
            "turn_roundabout" -> {
                c.drawCircle(x, y + k * 0.15f, k * 0.45f, line)
                stem.moveTo(x, y + k * 0.6f); stem.lineTo(x, y + k * 1.0f)
                stem.moveTo(x + k * 0.32f, y - k * 0.17f); stem.lineTo(x + k * 0.55f, y - k * 0.55f)
                headAt(x + k * 0.62f, y - k * 0.67f, 0.5f, -0.87f)
            }
            "turn_arrive" -> {
                c.drawCircle(x, y - k * 0.2f, k * 0.5f, paint)
                head.moveTo(x - k * 0.42f, y + k * 0.05f); head.lineTo(x, y + k); head.lineTo(x + k * 0.42f, y + k * 0.05f); head.close()
                c.drawPath(head, paint)
                paint.color = if (tint == Palette.INK) Palette.SIGN else Palette.BG
                c.drawCircle(x, y - k * 0.2f, k * 0.2f, paint)
                paint.color = tint
                return
            }
            else -> return
        }
        c.drawPath(stem, line)
        c.drawPath(head, paint)
    }
}

/** A dashed road-marking line: the seam between the dock and the stage. */
internal class LaneLine(ctx: Context, private val vertical: Boolean) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66FFC629 }

    override fun onDraw(c: Canvas) {
        val thick = if (vertical) width.toFloat() else height.toFloat()
        val dash = thick * 6
        val gap = thick * 4
        var p = gap / 2
        val end = if (vertical) height.toFloat() else width.toFloat()
        while (p < end) {
            if (vertical) c.drawRoundRect(0f, p, thick, minOf(p + dash, end), thick / 2, thick / 2, paint)
            else c.drawRoundRect(p, 0f, minOf(p + dash, end), thick, thick / 2, thick / 2, paint)
            p += dash + gap
        }
    }
}

internal fun Context.iconButton(kind: String, color: Int = Palette.RAISED, action: () -> Unit) =
    Icon(this, kind).apply { background = pressable(color); onTap(action) }

// ---------- role picker + main phone setup ----------

class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("bikescreen", MODE_PRIVATE) }
    private val saved by lazy { Saved(this) }
    private val handler = Handler(Looper.getMainLooper())
    private var refreshUi: (() -> Unit)? = null
    private var onPicker = false
    private var lastMainSig = ""
    private val refresher = object : Runnable {
        override fun run() { refreshUi?.invoke(); handler.postDelayed(this, 1000) }
    }

    /** Back on the main setup screen returns to the role picker, not out of the app. */
    @Deprecated("Still called for apps without predictive back")
    override fun onBackPressed() {
        if (onPicker) moveTaskToBack(true) else showPicker()
    }

    private fun permissions(role: String) = buildList {
        add(Manifest.permission.BLUETOOTH_CONNECT)
        if (role == "main") {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.READ_PHONE_STATE)
            add(Manifest.permission.ANSWER_PHONE_CALLS)
            add(Manifest.permission.ACCESS_FINE_LOCATION)   // riding speed from GPS
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
        } else {
            add(Manifest.permission.BLUETOOTH_ADVERTISE)
            // creating the private bike Wi-Fi
            add(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun missing(role: String) =
        permissions(role).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

    /** Bluetooth is the only must-have; the rest just switch features off. */
    private fun bluetoothReady(role: String) = missing(role).none { it.startsWith("android.permission.BLUETOOTH") }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Palette.BG
        preferFastestRefresh()
        window.navigationBarColor = Palette.BG
        if (BuildConfig.DEBUG) intent.getStringExtra("light")?.let { Daylight.forced = runCatching { Daylight.valueOf(it) }.getOrNull() }
        when (val role = prefs.getString("role", null)) {
            null -> showPicker()
            else -> continueAs(role)
        }
    }

    private fun choose(role: String) {
        prefs.edit().putString("role", role).apply()
        continueAs(role)
    }

    private fun continueAs(role: String) {
        val need = missing(role)
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 1) else afterPermissions(role)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, results: IntArray) {
        afterPermissions(prefs.getString("role", null) ?: return)
    }

    private fun afterPermissions(role: String) {
        if (role == "bike") {
            if (!bluetoothReady("bike")) {
                Toast.makeText(this, "Bluetooth permission is required", Toast.LENGTH_LONG).show()
                prefs.edit().remove("role").apply()
                return showPicker()
            }
            startActivity(Intent(this, BikeActivity::class.java))
            finish()
        } else {
            showMain()
        }
    }

    private fun page(build: LinearLayout.() -> Unit) = ScrollView(this).apply {
        setBackgroundColor(Palette.BG)
        isFillViewport = true
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(40), dp(18), dp(24))
            build()
        })
    }

    private fun showPicker() {
        refreshUi = null
        onPicker = true
        fun choice(title: String, sub: String, accent: Int, role: String) = card().apply {
            gravity = Gravity.CENTER_VERTICAL
            background = pressable(Palette.CARD, 26)
            setPadding(dp(24), dp(28), dp(24), dp(28))
            addView(View(context).apply { background = rounded(accent, 6) }, LinearLayout.LayoutParams(dp(36), dp(6)))
            addView(text(24f, bold = true).apply { text = title; setPadding(0, dp(14), 0, dp(4)) })
            addView(text(15f, Palette.DIM, lines = 2).apply { text = sub })
            onTap { choose(role) }
        }
        setContentView(page {
            addView(text(32f, bold = true).apply { text = "BikeScreen" })
            addView(text(16f, Palette.DIM).apply { text = "Which phone is this?"; setPadding(0, dp(4), 0, dp(20)) })
            addView(choice("Main phone", "Stays in your pocket. Shares music, Maps and calls.", Palette.SIGN, "main"), wrap())
            addView(choice("Bike screen", "Mounted on the handlebar. Shows everything big.", Palette.GREEN, "bike"), wrap())
        })
    }

    private fun showMain() {
        onPicker = false
        lastMainSig = "" // fresh boxes: draw once
        val nm = getSystemService(NotificationManager::class.java)
        val pm = getSystemService(PowerManager::class.java)
        val listener = ComponentName(this, PhoneListener::class.java)

        val dot = text(16f, Palette.DIM, bold = true)
        val status = text(20f, bold = true, lines = 2)
        val toggle = pill("Start link", Palette.GREEN, 20f) {
            val svc = Intent(this, MainLinkService::class.java)
            when {
                MainState.running -> stopService(svc)
                bluetoothReady("main") -> startForegroundService(svc)
                else -> continueAs("main")
            }
        }

        /** One line of the setup checklist: title, hint, and a "Fix" button while not done. */
        class Step(title: String, hint: String, val done: () -> Boolean, val live: (() -> String)? = null, val show: () -> Boolean = { true }, fix: () -> Unit) {
            val mark = text(18f, bold = true)
            val hintView = text(13f, Palette.DIM, lines = 3).apply { text = hint }
            val button = pill("Fix", Palette.RAISED, 15f, action = fix)
            val view = LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, dp(10))
                addView(mark, LinearLayout.LayoutParams(dp(34), -2))
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(text(17f, bold = true).apply { text = title })
                    addView(hintView)
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(button, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) })
            }

            fun refresh() {
                live?.let { hintView.text = it() }
                val ok = done()
                mark.text = if (ok) "✓" else "!"
                mark.setTextColor(if (ok) Palette.GREEN else Palette.AMBER)
                button.visibility = if (ok) View.GONE else View.VISIBLE
            }
        }

        val steps = listOf(
            Step("Permissions", "Bluetooth, phone calls, notifications", { missing("main").isEmpty() }) {
                continueAs("main")
            },
            Step(
                "Notification access",
                "Needed for music, Maps and caller names. Greyed out? App info → ⋮ → Allow restricted settings",
                { nm.isNotificationListenerAccessGranted(listener) }
            ) { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) },
            Step("Battery unrestricted", "Stops the phone killing the link", {
                pm.isIgnoringBatteryOptimizations(packageName)
            }) {
                @SuppressLint("BatteryLife")
                val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
                startActivity(i)
            },
            // Touch control (Accessibility): taps in Mirror mode, and the volume-hold wake in every mode.
            Step(
                "Touch control",
                "Taps from the bike (Mirror mode) and the 3-second volume hold that wakes this phone while riding. Greyed out? App info → ⋮ → Allow restricted settings",
                { TouchService.instance != null },
                show = { true }
            ) {
                if (ProjectionHost.running && !MirrorService.running) {
                    ProjectionHost.heal() // the helper switches it on for us
                    Toast.makeText(this, "Turning Touch control on…", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Open Installed apps → BikeScreen touch control → On", Toast.LENGTH_LONG).show()
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }
            },
            // Mirror needs the panel on, so "dark" = backlight to minimum, which needs this permission.
            Step("Dark while riding", "Lets BikeScreen turn this phone's brightness right down while its apps are on the bike.", {
                Dim.allowed(this)
            }) {
                if (ProjectionHost.running && !MirrorService.running) ProjectionHost.heal()
                else startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName")))
            },
            // One-time pairing with this phone's own Wireless debugging: then apps run on a hidden
            // display and this phone's screen can be truly off while riding. No Shizuku app.
            Step("Phone screen off while riding", "Pair once with Wireless debugging. Then apps on the bike keep working with this phone's screen off.", {
                SelfAdb.isPaired(this)
            }, live = {
                if (SelfAdb.isPaired(this)) "Paired"
                else "Tap Fix, then Pair device with pairing code, and type the code into BikeScreen's notification."
            }) {
                SelfAdb.askForCode(this)
                SelfAdb.openWirelessDebugging(this)
            },
            Step("Apps on the bike", "Shows your phone's apps on the bike screen.", {
                ProjectionHost.running
            }, live = {
                if (ProjectionHost.running) ProjectionHost.status
                else if (ProjectionHost.useHelper(this)) ProjectionHost.status.takeIf { it != "Not started" }
                    ?: "Tap Fix to start (the screen can be off while riding)."
                else "Tap Fix, then Start, at the start of each ride."
            }) {
                if (ProjectionHost.useHelper(this)) {
                    ProjectionHost.start(this) { Toast.makeText(this, ProjectionHost.status, Toast.LENGTH_LONG).show() }
                } else {
                    startActivity(Intent(this, MirrorActivity::class.java))
                }
            },
        ).filter { it.show() }

        val savedBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val nearbyBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val searching = text(14f, Palette.DIM).apply { gravity = Gravity.END }
        val linkToggle = text(15f, Palette.DIM).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(18), 0, dp(6))
            onTap {
                val svc = Intent(this@MainActivity, MainLinkService::class.java)
                when {
                    MainState.running -> stopService(svc)
                    bluetoothReady("main") -> startForegroundService(svc)
                    else -> continueAs("main")
                }
            }
        }

        fun heading(s: String) = text(20f, bold = true).apply { text = s; setPadding(dp(6), dp(22), dp(6), dp(4)) }

        setContentView(page {
            addView(text(32f, bold = true).apply { text = "BikeScreen" })
            addView(text(16f, Palette.DIM).apply { text = "Main phone"; setPadding(0, dp(4), 0, 0) })

            addView(heading("Your bike screen"))
            addView(savedBox, wrap(0))

            addView(LinearLayout(context).apply {
                gravity = Gravity.BOTTOM
                addView(heading("Nearby"), LinearLayout.LayoutParams(0, -2, 1f))
                addView(searching, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(6), dp(6)) })
            })
            addView(nearbyBox, wrap(0))

            addView(heading("Setup"))
            addView(card().apply { steps.forEach { addView(it.view) } }, wrap())

            // Big, obvious: black this phone out for riding (keeps it awake so the bike keeps working).
            addView(pill("Turn screen off for riding", Palette.SIGN, 18f, Palette.INK) {
                // same path as the bike's moon, so the bike always knows and can light it back up
                ProjectionHost.screen(false)
                if (!ProjectionHost.isDark) Toast.makeText(this@MainActivity,
                    "Finish Setup above first: Touch control and Dark while riding", Toast.LENGTH_LONG).show()
            }, wrap().apply { topMargin = dp(4) })
            addView(text(13f, Palette.DIM, lines = 2).apply {
                text = "Near-black and low power; your apps keep running on the bike. Hold a volume button 3 s or press power to wake it."
                setPadding(dp(6), dp(2), dp(6), 0)
            }, wrap(0))

            addView(linkToggle, wrap())
            addView(text(15f, Palette.DIM).apply {
                text = "Change role"
                gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, dp(18))
                onTap {
                    stopService(Intent(this@MainActivity, MainLinkService::class.java))
                    prefs.edit().remove("role").apply()
                    showPicker()
                }
            }, wrap())
        })

        refreshUi = {
            val now = SystemClock.elapsedRealtime()
            val pairs = saved.all()
            val paused = saved.paused()
            fun inRange(id: String) = MainState.nearby[id]?.let { now - it.seenAt < 8000 } == true

            // --- your bike screen(s) ---
            // Redraw the lists only when what they show actually changed (they used to rebuild every
            // second, which made the screen stutter and flicker).
            val sig = buildString {
                append(MainState.running).append(MainState.connectedId).append(MainState.connectingId).append(paused)
                pairs.forEach { (id, e) -> append(id).append(e.name).append(inRange(id)) }
                MainState.nearby.values.filter { it.id !in pairs && now - it.seenAt < 8000 }.sortedBy { it.id }
                    .forEach { append(it.id).append(it.name).append(if (it.rssi > -60) 2 else if (it.rssi > -80) 1 else 0) }
            }
            if (sig != lastMainSig) {
            lastMainSig = sig
            savedBox.removeAllViews()
            if (pairs.isEmpty()) {
                savedBox.addView(card().apply {
                    addView(text(17f, lines = 3).apply { text = "Not paired yet. Pick your bike screen from Nearby." })
                }, wrap())
            }
            pairs.forEach { (id, entry) ->
                val connected = MainState.connectedId == id
                val connecting = MainState.connectingId == id
                val (label, tone) = when {
                    connected -> "Connected" to Palette.GREEN
                    connecting -> "Connecting… if a code appears, check it matches on both phones and tap Pair" to Palette.AMBER
                    id in paused -> "Disconnected" to Palette.DIM
                    !MainState.running -> "Link is off" to Palette.DIM
                    inRange(id) -> "In range" to Palette.AMBER
                    else -> "Out of range" to Palette.DIM
                }
                savedBox.addView(card().apply {
                    addView(text(24f, bold = true).apply { text = entry.name })
                    addView(LinearLayout(context).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, dp(4), 0, dp(14))
                        addView(View(context).apply { background = rounded(tone, 6) }, LinearLayout.LayoutParams(dp(10), dp(10)).apply { rightMargin = dp(10) })
                        addView(text(15f, tone, lines = 3).apply { text = label }, LinearLayout.LayoutParams(0, -2, 1f))
                    })
                    addView(LinearLayout(context).apply {
                        val primary = if (connected || connecting) {
                            pill("Disconnect", Palette.RAISED, 17f) { MainState.disconnect?.invoke(id); refreshUi?.invoke() }
                        } else {
                            pill("Connect", Palette.SIGN, 17f, Palette.INK) {
                                when {
                                    !MainState.running -> continueAs("main").also { startLink() }
                                    !inRange(id) -> Toast.makeText(context, "${entry.name} isn't in range. Open BikeScreen on it.", Toast.LENGTH_LONG).show()
                                    else -> MainState.connect?.invoke(id)
                                }
                                refreshUi?.invoke()
                            }
                        }
                        addView(primary, LinearLayout.LayoutParams(0, dp(52), 1.4f).apply { rightMargin = dp(8) })
                        addView(pill("Forget", Palette.RAISED, 17f, Palette.RED) { confirmForget(id, entry.name) },
                            LinearLayout.LayoutParams(0, dp(52), 1f))
                    }, LinearLayout.LayoutParams(-1, -2))
                }, wrap())
            }

            // --- nearby, not yet paired ---
            nearbyBox.removeAllViews()
            searching.text = if (MainState.running && MainState.connectedId == null) "Searching…" else ""
            val fresh = MainState.nearby.values
                .filter { it.id !in pairs && now - it.seenAt < 8000 }
                .sortedByDescending { it.rssi }
            if (!MainState.running) {
                nearbyBox.addView(card().apply {
                    addView(text(17f, lines = 2).apply { text = "The link is off, so nothing is being searched." })
                    addView(pill("Turn on link", Palette.GREEN, 17f) { startLink() }, wrap(0).apply { topMargin = dp(12) })
                }, wrap())
            } else if (MainState.connectedId != null) {
                nearbyBox.addView(card().apply {
                    addView(text(17f, bold = true).apply { text = "Search paused" })
                    addView(text(14f, Palette.DIM, lines = 3).apply {
                        text = "You're connected, so BikeScreen stopped searching to save battery. It searches again if the bike disconnects."
                    })
                }, wrap())
            } else if (fresh.isEmpty()) {
                nearbyBox.addView(card().apply {
                    addView(text(17f, bold = true).apply { text = "No bike screens found" })
                    addView(text(14f, Palette.DIM, lines = 3).apply {
                        text = "On the handlebar phone, open BikeScreen and choose Bike screen. Keep it within a few metres."
                    })
                }, wrap())
            }
            fresh.forEach { s ->
                val signal = when {
                    s.rssi > -60 -> "Strong signal"
                    s.rssi > -80 -> "Good signal"
                    else -> "Weak signal"
                }
                nearbyBox.addView(card(vertical = false).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        addView(text(20f, bold = true).apply { text = s.name })
                        addView(text(14f, Palette.DIM).apply { text = signal })
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    val busy = MainState.connectingId == s.id
                    addView(pill(if (busy) "Connecting…" else "Connect", Palette.SIGN, 17f, Palette.INK) {
                        if (!busy) MainState.connect?.invoke(s.id)
                        refreshUi?.invoke()
                    }, LinearLayout.LayoutParams(-2, dp(52)))
                }, wrap())
            }
            } // end: lists only redraw when something changed

            linkToggle.text = if (MainState.running) "Turn off link" else "Turn on link"
            steps.forEach { it.refresh() }
        }
        startLink()
        refreshUi?.invoke()
    }

    /** The link runs whenever this is the main phone and Bluetooth permission is granted. */
    private fun startLink() {
        if (!MainState.running && bluetoothReady("main")) {
            startForegroundService(Intent(this, MainLinkService::class.java))
        }
    }

    private fun confirmForget(id: String, name: String) {
        android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Forget $name?")
            .setMessage("It will disconnect and won't reconnect. To use it again, pair it from Nearby.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Forget") { _, _ ->
                val unpaired = MainState.forget?.invoke(id) ?: run { saved.remove(id); false }
                if (!unpaired) {
                    Toast.makeText(this, "Also tap $name → Unpair in Bluetooth settings", Toast.LENGTH_LONG).show()
                    startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                }
                refreshUi?.invoke()
            }
            .show()
    }

    private val redraw = { refreshUi?.invoke(); Unit }

    override fun onResume() {
        super.onResume()
        MainState.uiVisible = true
        MainState.listeners.add(redraw)
        MainState.refreshScan?.invoke()
        handler.post(refresher)
    }

    override fun onPause() {
        MainState.uiVisible = false
        MainState.listeners.remove(redraw)
        MainState.refreshScan?.invoke()
        handler.removeCallbacks(refresher)
        super.onPause()
    }
}

