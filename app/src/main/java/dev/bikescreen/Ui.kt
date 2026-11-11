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

private object Palette {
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

private fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

private fun Context.rounded(color: Int, radius: Int = 22) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = dp(radius).toFloat()
}

private fun Context.pressable(color: Int, radius: Int = 22) =
    RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), rounded(color, radius), null)

private fun Context.text(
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
private fun Context.caption(s: String) = text(14f, Palette.DIM).apply { text = s }

private fun View.onTap(action: () -> Unit) {
    isClickable = true
    setOnClickListener { performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); action() }
}

/** A rounded button with a text label. */
private fun Context.pill(
    label: String, color: Int = Palette.RAISED, size: Float = 18f, fg: Int = Palette.TEXT, action: () -> Unit
) =
    text(size, fg, bold = true).apply {
        text = label
        gravity = Gravity.CENTER
        background = pressable(color)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        onTap(action)
    }

private fun Context.card(vertical: Boolean = true) = LinearLayout(this).apply {
    orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
    background = rounded(Palette.CARD, 26)
    setPadding(dp(20), dp(16), dp(20), dp(16))
}

private fun Context.fill(weight: Float, vertical: Boolean, gap: Int = 6) =
    (if (vertical) LinearLayout.LayoutParams(-1, 0, weight) else LinearLayout.LayoutParams(0, -1, weight))
        .apply { val m = dp(gap); setMargins(m, m, m, m) }

private fun Context.wrap(gap: Int = 6) =
    LinearLayout.LayoutParams(-1, -2).apply { val m = dp(gap); setMargins(m, m, m, m) }

/** Crisp, resolution-independent media icons drawn in code (no image files needed). */
private class Icon(ctx: Context, kind: String) : View(ctx) {
    var kind = kind
        set(v) { field = v; invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Palette.TEXT }
    private val path = Path()

    override fun onDraw(c: Canvas) {
        val s = minOf(width, height) * 0.22f
        val x = width / 2f
        val y = height / 2f
        path.reset()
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
        }
        c.drawPath(path, paint)
    }
}

private fun Context.iconButton(kind: String, color: Int = Palette.RAISED, action: () -> Unit) =
    Icon(this, kind).apply { background = pressable(color); onTap(action) }

// ---------- role picker + main phone setup ----------

class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("bikescreen", MODE_PRIVATE) }
    private val saved by lazy { Saved(this) }
    private val handler = Handler(Looper.getMainLooper())
    private var refreshUi: (() -> Unit)? = null
    private val refresher = object : Runnable {
        override fun run() { refreshUi?.invoke(); handler.postDelayed(this, 1000) }
    }

    private fun permissions(role: String) = buildList {
        add(Manifest.permission.BLUETOOTH_CONNECT)
        if (role == "main") {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.READ_PHONE_STATE)
            add(Manifest.permission.ANSWER_PHONE_CALLS)
        } else {
            add(Manifest.permission.BLUETOOTH_ADVERTISE)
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
        window.navigationBarColor = Palette.BG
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
        class Step(title: String, hint: String, val done: () -> Boolean, fix: () -> Unit) {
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
        )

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
            searching.text = if (MainState.running) "Searching…" else ""
            val fresh = MainState.nearby.values
                .filter { it.id !in pairs && now - it.seenAt < 8000 }
                .sortedByDescending { it.rssi }
            if (!MainState.running) {
                nearbyBox.addView(card().apply {
                    addView(text(17f, lines = 2).apply { text = "The link is off, so nothing is being searched." })
                    addView(pill("Turn on link", Palette.GREEN, 17f) { startLink() }, wrap(0).apply { topMargin = dp(12) })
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

// ---------- the riding screen ----------

class BikeActivity : Activity() {
    private lateinit var link: TextView
    private lateinit var batteries: TextView
    private lateinit var navMain: TextView
    private lateinit var navSub: TextView
    private lateinit var navCard: LinearLayout
    private lateinit var song: TextView
    private lateinit var artist: TextView
    private lateinit var play: Icon
    private lateinit var callLayer: LinearLayout
    private lateinit var callKind: TextView
    private lateinit var caller: TextView
    private lateinit var accept: TextView
    private lateinit var decline: TextView
    private var bikeBattery = "--"
    private val render = { render() }

    private val battery = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val (pct, charging) = batteryOf(i)
            bikeBattery = "$pct%" + if (charging) " ⚡" else ""
            render()
        }
    }

    private fun send(cmd: String) = BikeState.send?.invoke(cmd)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Palette.BG
        window.navigationBarColor = Palette.BG
        build()
        startForegroundService(Intent(this, BikeLinkService::class.java))
    }

    /** Rebuild for portrait/landscape when the phone is rotated in its mount. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        build()
        render()
    }

    private fun build() {
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

        // header: link state + both batteries
        link = text(15f, Palette.DIM, bold = true)
        batteries = text(15f, Palette.DIM, bold = true).apply { gravity = Gravity.END }
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(4), dp(10), dp(4))
            addView(link, LinearLayout.LayoutParams(0, -2, 1f))
            addView(batteries, LinearLayout.LayoutParams(-2, -2))
        }

        // navigation card
        // The one bold element: the next turn as a yellow road sign.
        navMain = text(if (landscape) 44f else 52f, Palette.INK, bold = true, lines = 2)
        navSub = text(20f, 0xCC121416.toInt(), lines = 2)
        navCard = card().apply {
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(Palette.SIGN, 8)
            setPadding(dp(22), dp(18), dp(22), dp(18))
            addView(navMain.apply { setPadding(0, 0, 0, dp(4)) })
            addView(navSub)
        }

        // music card
        song = text(22f, bold = true)
        artist = text(16f, Palette.DIM)
        play = iconButton("play") { send("PLAY") }
        val controls = LinearLayout(this).apply {
            addView(iconButton("prev") { send("PREV") }, fill(1f, vertical = false, gap = 5))
            addView(play, fill(1.3f, vertical = false, gap = 5))
            addView(iconButton("next") { send("NEXT") }, fill(1f, vertical = false, gap = 5))
        }
        val music = card().apply {
            addView(song)
            addView(artist.apply { setPadding(0, 0, 0, dp(10)) })
            addView(controls, LinearLayout.LayoutParams(-1, 0, 1f))
        }

        // volume
        val volume = card(vertical = false).apply {
            setPadding(dp(8), dp(8), dp(8), dp(8))
            gravity = Gravity.CENTER_VERTICAL
            addView(iconButton("minus") { send("VDN") }, fill(1f, vertical = false, gap = 4))
            addView(caption("Volume").apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0, -2, 0.8f))
            addView(iconButton("plus") { send("VUP") }, fill(1f, vertical = false, gap = 4))
        }

        // bottom actions
        val actions = LinearLayout(this).apply {
            addView(pill("Maps", Palette.CARD, 16f) { openMaps() }, fill(1f, vertical = false, gap = 4))
            addView(pill("Apps", Palette.CARD, 16f) { showApps() }, fill(1f, vertical = false, gap = 4))
            addView(pill("Home", Palette.CARD, 16f) { moveTaskToBack(true) }, fill(1f, vertical = false, gap = 4))
            addView(pill("Exit", Palette.CARD, 16f) {
                Toast.makeText(this@BikeActivity, "Hold to exit", Toast.LENGTH_SHORT).show()
            }.apply { setOnLongClickListener { exit(); true } }, fill(1f, vertical = false, gap = 4))
        }

        val content = if (landscape) {
            LinearLayout(this).apply {
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(header, LinearLayout.LayoutParams(-1, -2))
                    addView(navCard, fill(1f, vertical = true))
                }, LinearLayout.LayoutParams(0, -1, 1.1f))
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(music, fill(2.2f, vertical = true))
                    addView(volume, fill(1f, vertical = true))
                    addView(actions, LinearLayout.LayoutParams(-1, dp(64)))
                }, LinearLayout.LayoutParams(0, -1, 1f))
            }
        } else {
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(header, LinearLayout.LayoutParams(-1, -2))
                addView(navCard, fill(1.6f, vertical = true))
                addView(music, fill(1.9f, vertical = true))
                addView(volume, fill(0.75f, vertical = true))
                addView(actions, LinearLayout.LayoutParams(-1, dp(68)))
            }
        }

        // call screen, shown on top of everything
        callKind = caption("Incoming call").apply { gravity = Gravity.CENTER }
        caller = text(38f, bold = true, lines = 2).apply { gravity = Gravity.CENTER }
        decline = pill("Decline", Palette.RED, 24f) { send("END") }
        accept = pill("Answer", Palette.GREEN, 24f) { send("ANS") }
        callLayer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xF20B0D10.toInt())
            setPadding(dp(16), dp(16), dp(16), dp(16))
            visibility = View.GONE
            isClickable = true // block taps reaching the screen underneath
            addView(callKind, LinearLayout.LayoutParams(-1, -2))
            addView(caller, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(12), 0, dp(40)) })
            addView(LinearLayout(context).apply {
                addView(decline, fill(1f, vertical = false))
                addView(accept, fill(1f, vertical = false))
            }, LinearLayout.LayoutParams(-1, dp(150)))
        }

        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Palette.BG)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            addView(content)
            addView(callLayer)
        })
    }

    override fun onStart() {
        super.onStart()
        BikeState.listeners.add(render)
        registerReceiver(battery, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        // Hide only the status bar; the navigation bar stays so Back/Home always work.
        window.insetsController?.hide(WindowInsets.Type.statusBars())
        render()
    }

    override fun onStop() {
        BikeState.listeners.remove(render)
        unregisterReceiver(battery)
        super.onStop()
    }

    /** Back = go to the home screen. The link keeps running in the background. */
    @Deprecated("Still called for apps without predictive back")
    override fun onBackPressed() {
        moveTaskToBack(true)
    }

    private fun render() {
        val s = BikeState
        link.text = if (s.connected) "● Connected" else "○ ${s.status}"
        link.setTextColor(if (s.connected) Palette.GREEN else Palette.AMBER)
        val main = s.mainBattery?.let { it.getOrElse(1) { "?" } + "%" + if (it.getOrNull(2) == "1") " ⚡" else "" } ?: "--"
        batteries.text = "Phone $main     Screen $bikeBattery"

        // Not paired/connected: the sign turns grey and tells you exactly what to do on the main phone.
        if (!s.connected) {
            navCard.background = rounded(Palette.RAISED, 8)
            navMain.setTextColor(Palette.TEXT)
            navSub.setTextColor(Palette.DIM)
            navMain.text = "Waiting for your phone"
            navSub.text = "On your main phone, open BikeScreen and tap Connect next to “${s.name.ifEmpty { "this phone" }}”."
        } else {
            navCard.background = rounded(Palette.SIGN, 8)
            navMain.setTextColor(Palette.INK)
            navSub.setTextColor(0xCC121416.toInt())
            val nav = s.nav
            navMain.text = nav?.getOrNull(1)?.ifEmpty { null } ?: "No route"
            navSub.text = nav?.getOrNull(2)?.ifEmpty { null } ?: "Start Google Maps on your phone"
        }

        val media = s.media
        song.text = media?.getOrNull(1)?.ifEmpty { null } ?: "Nothing playing"
        artist.text = media?.getOrNull(2)?.ifEmpty { null } ?: " "
        play.kind = if (media?.getOrNull(3) == "1") "pause" else "play"

        val call = s.call
        callLayer.visibility = if (call == null) View.GONE else View.VISIBLE
        if (call != null) {
            val ringing = call.getOrNull(2) == "r"
            callKind.text = if (ringing) "Incoming call" else "On call"
            caller.text = call.getOrNull(1) ?: "Call"
            accept.visibility = if (ringing) View.VISIBLE else View.GONE
            decline.text = if (ringing) "Decline" else "Hang up"
        }
    }

    /** Google Maps, or an offline map app if this phone has no Google apps; otherwise let the rider pick. */
    private fun openMaps() {
        val maps = listOf(PhoneListener.MAPS, "net.osmand.plus", "net.osmand", "app.organicmaps")
        val i = maps.firstNotNullOfOrNull { packageManager.getLaunchIntentForPackage(it) }
        if (i != null) startActivity(i) else showApps()
    }

    /** Every app on this phone (ReVanced, Maps, …) — open one, come back with Back or Home. */
    private fun showApps() {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = packageManager.queryIntentActivities(launcher, 0)
            .filter { it.activityInfo.packageName != packageName }
            .map { it.loadLabel(packageManager).toString() to it.activityInfo }
            .sortedBy { it.first.lowercase() }
        android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Open app")
            .setItems(apps.map { it.first }.toTypedArray()) { _, which ->
                val a = apps[which].second
                startActivity(Intent(launcher).setClassName(a.packageName, a.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            .show()
    }

    /** Long-press only, so a bump in the road can't close the screen. */
    private fun exit() {
        stopService(Intent(this, BikeLinkService::class.java))
        getSharedPreferences("bikescreen", MODE_PRIVATE).edit().remove("role").apply()
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }
}
