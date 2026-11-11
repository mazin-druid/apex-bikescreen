package dev.bikescreen

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.Bundle
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextClock
import android.widget.TextView
import android.widget.Toast

/**
 * BIKE phone: the riding dock. Status strip on top, a stage (home or an app) in the middle,
 * and a dock that never moves (left rail in landscape, bottom bar in portrait).
 * Every app here belongs to the MAIN phone; the bike phone never opens its own apps.
 */
class BikeActivity : Activity() {
    private lateinit var linkView: TextView
    private lateinit var batteryView: TextView
    private lateinit var dockApps: LinearLayout
    private lateinit var home: View
    private lateinit var appStage: LinearLayout
    private lateinit var appStageIcon: FrameLayout
    private lateinit var appStageName: TextView
    private lateinit var appStageNote: TextView
    private lateinit var screen: ProjectionScreen
    private lateinit var navCard: LinearLayout
    private lateinit var navArrow: Icon
    private lateinit var navMain: TextView
    private lateinit var navSub: TextView
    private lateinit var song: TextView
    private lateinit var artist: TextView
    private lateinit var play: Icon
    private lateinit var callBanner: LinearLayout
    private lateinit var callKind: TextView
    private lateinit var caller: TextView
    private lateinit var accept: TextView
    private lateinit var decline: TextView
    private lateinit var sheet: ScrollView
    private lateinit var sheetBody: LinearLayout
    private var landscape = false
    private var openPkg: String? = null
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
        AppStore.init(this)
        build()
        startForegroundService(Intent(this, BikeLinkService::class.java))
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        build()
        openPkg?.let { openApp(it) }
        render()
    }

    override fun onStart() {
        super.onStart()
        BikeState.listeners.add(render)
        registerReceiver(battery, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        window.insetsController?.hide(WindowInsets.Type.statusBars()) // nav bar stays: Back/Home always work
        render()
    }

    override fun onStop() {
        BikeState.listeners.remove(render)
        unregisterReceiver(battery)
        super.onStop()
    }

    /** Back closes the app sheet, then the open app, then leaves to the phone's home screen. */
    @Deprecated("Still called for apps without predictive back")
    override fun onBackPressed() {
        when {
            sheet.visibility == View.VISIBLE -> sheet.visibility = View.GONE
            openPkg != null && screen.streaming -> screen.back() // back inside the projected app
            openPkg != null -> goHome()
            else -> moveTaskToBack(true)
        }
    }

    // ---------- layout ----------

    private fun build() {
        landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

        val strip = buildStatusStrip()
        home = buildHome()
        appStage = buildAppStage()
        screen = ProjectionScreen(this) { render() }
        val stage = FrameLayout(this).apply {
            addView(home)
            addView(screen.view.apply { visibility = View.GONE })
            addView(appStage)
        }
        val dock = buildDock()
        callBanner = buildCallBanner()
        sheet = buildSheet()

        val main = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        main.addView(strip, LinearLayout.LayoutParams(-1, -2))
        main.addView(stage, LinearLayout.LayoutParams(-1, 0, 1f))

        val shell = if (landscape) {
            LinearLayout(this).apply {
                addView(dock, LinearLayout.LayoutParams(dp(104), -1))
                // dashed road marking between the dock and the stage
                addView(LaneLine(context, vertical = true), LinearLayout.LayoutParams(dp(3), -1).apply {
                    setMargins(dp(6), dp(18), dp(6), dp(18))
                })
                addView(main, LinearLayout.LayoutParams(0, -1, 1f))
            }
        } else {
            main.apply {
                addView(LaneLine(context, vertical = false), LinearLayout.LayoutParams(-1, dp(3)).apply {
                    setMargins(dp(18), dp(6), dp(18), dp(6))
                })
                addView(dock, LinearLayout.LayoutParams(-1, dp(96)))
            }
        }

        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Palette.BG)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            addView(shell)
            addView(callBanner, FrameLayout.LayoutParams(-1, dp(120), Gravity.BOTTOM).apply {
                setMargins(if (landscape) dp(116) else dp(6), 0, dp(6), if (landscape) dp(6) else dp(108))
            })
            addView(sheet)
        })
    }

    private fun buildStatusStrip(): View {
        linkView = text(14f, Palette.DIM, bold = true)
        batteryView = text(14f, Palette.DIM, bold = true)
        val clock = TextClock(this).apply {
            textSize = 15f
            setTextColor(Palette.TEXT)
            typeface = android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD)
        }
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(6))
            addView(clock, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(14) })
            addView(linkView, LinearLayout.LayoutParams(0, -2, 1f))
            addView(batteryView, LinearLayout.LayoutParams(-2, -2))
        }
    }

    private fun buildHome(): View {
        // The road sign: drawn arrow on the left, distance in big numerals, the street underneath.
        navArrow = Icon(this, "turn_straight").apply { tint = Palette.INK }
        navMain = text(if (landscape) 54f else 64f, Palette.INK, bold = true, lines = 2).apply {
            letterSpacing = -0.02f
            includeFontPadding = false
        }
        navSub = text(21f, 0xCC121416.toInt(), lines = 3)
        navCard = card(vertical = false).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(Palette.SIGN, 8)
            setPadding(dp(14), dp(16), dp(22), dp(16))
            addView(navArrow, LinearLayout.LayoutParams(dp(if (landscape) 104 else 120), -1))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                addView(navMain)
                addView(navSub.apply { setPadding(0, dp(4), 0, 0) })
            }, LinearLayout.LayoutParams(0, -1, 1f).apply { leftMargin = dp(6) })
            onTap { if (BikeState.connected) openApp(PhoneListener.MAPS) }
        }

        song = text(22f, bold = true)
        artist = text(16f, Palette.DIM)
        play = iconButton("play") { send("PLAY") }
        val music = card().apply {
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(song)
                addView(artist.apply { setPadding(0, 0, 0, dp(10)) })
                onTap { BikeState.media?.getOrNull(4)?.takeIf { it.isNotEmpty() }?.let { openApp(it) } }
            })
            addView(LinearLayout(context).apply {
                addView(iconButton("prev") { send("PREV") }, fill(1f, vertical = false, gap = 5))
                addView(play, fill(1.3f, vertical = false, gap = 5))
                addView(iconButton("next") { send("NEXT") }, fill(1f, vertical = false, gap = 5))
            }, LinearLayout.LayoutParams(-1, 0, 1f))
        }

        return LinearLayout(this).apply {
            orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            addView(navCard, fill(1.2f, vertical = !landscape))
            addView(music, fill(1f, vertical = !landscape))
        }
    }

    private fun buildAppStage(): LinearLayout {
        appStageIcon = FrameLayout(this)
        appStageName = text(28f, bold = true).apply { gravity = Gravity.CENTER }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(dp(32), dp(24), dp(32), dp(24))
            addView(appStageIcon, LinearLayout.LayoutParams(dp(88), dp(88)))
            addView(appStageName, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
            addView(text(16f, Palette.DIM, lines = 4).also { appStageNote = it }.apply {
                gravity = Gravity.CENTER
                text = "Connecting to your phone…"
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            addView(pill("Back to home", Palette.RAISED, 17f) { goHome() },
                LinearLayout.LayoutParams(-2, dp(52)).apply { topMargin = dp(24) })
        }
    }

    private fun buildDock(): View {
        dockApps = LinearLayout(this).apply {
            orientation = if (landscape) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        fun slot(v: View) = if (landscape) LinearLayout.LayoutParams(-1, 0, 1f) else LinearLayout.LayoutParams(0, -1, 1f)
        return LinearLayout(this).apply {
            orientation = if (landscape) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            background = rounded(Palette.CARD, 26)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            val homeBtn = iconButton("home", Palette.CARD) { goHome() }
            addView(homeBtn, slot(homeBtn).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
            addView(dockApps, if (landscape) LinearLayout.LayoutParams(-1, 0, 3f) else LinearLayout.LayoutParams(0, -1, 3f))
            val all = iconButton("grid", Palette.CARD) { showSheet() }
            addView(all, slot(all).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
            val down = iconButton("minus", Palette.CARD) { send("VDN") }
            addView(down, slot(down).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
            val up = iconButton("plus", Palette.CARD) { send("VUP") }
            addView(up, slot(up).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
        }
    }

    private fun buildCallBanner(): LinearLayout {
        callKind = text(14f, Palette.DIM)
        caller = text(26f, bold = true)
        decline = pill("Decline", Palette.RED, 20f) { send("END") }
        accept = pill("Answer", Palette.GREEN, 20f) { send("ANS") }
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(Palette.RAISED, 26)
            setPadding(dp(18), dp(12), dp(12), dp(12))
            visibility = View.GONE
            isClickable = true
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(callKind)
                addView(caller)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(decline, LinearLayout.LayoutParams(dp(130), -1).apply { leftMargin = dp(8) })
            addView(accept, LinearLayout.LayoutParams(dp(130), -1).apply { leftMargin = dp(8) })
        }
    }

    private fun buildSheet(): ScrollView {
        sheetBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }
        return ScrollView(this).apply {
            setBackgroundColor(Palette.BG)
            visibility = View.GONE
            isClickable = true
            addView(sheetBody)
        }
    }

    // ---------- behaviour ----------

    private fun appIcon(app: AppCatalog.App): View {
        val bmp = BikeState.icons[app.pkg]
        return if (bmp != null) {
            ImageView(this).apply { setImageBitmap(bmp); scaleType = ImageView.ScaleType.FIT_CENTER }
        } else {
            text(22f, bold = true).apply {
                text = app.label.take(1).uppercase()
                gravity = Gravity.CENTER
                background = rounded(Palette.RAISED, 14)
            }
        }
    }

    private fun openApp(pkg: String) {
        val app = BikeState.catalog.apps[pkg] ?: AppCatalog.App(pkg, if (pkg == PhoneListener.MAPS) "Maps" else pkg)
        openPkg = pkg
        BikeState.catalog.opened(pkg)
        AppStore.savePrefs()
        send(AppMessages.open(pkg))
        if (BikeState.projection != null) screen.open(pkg)
        appStageIcon.removeAllViews()
        appStageIcon.addView(appIcon(app), FrameLayout.LayoutParams(-1, -1))
        appStageName.text = app.label
        sheet.visibility = View.GONE
        render()
    }

    private fun goHome() {
        openPkg = null
        render()
    }

    private fun showSheet() {
        sheetBody.removeAllViews()
        sheetBody.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(text(28f, bold = true).apply { text = "Your phone's apps" }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(pill("Close", Palette.RAISED, 16f) { sheet.visibility = View.GONE }, LinearLayout.LayoutParams(-2, dp(48)))
        })
        sheetBody.addView(text(14f, Palette.DIM, lines = 2).apply {
            text = "Tap to open. Hold to pin it to the dock."
            setPadding(0, dp(4), 0, dp(12))
        })

        val apps = BikeState.catalog.sorted()
        if (apps.isEmpty()) {
            sheetBody.addView(card().apply {
                addView(text(17f, lines = 3).apply {
                    text = if (BikeState.connected) "Loading your phone's apps…" else "Connect to your phone to see its apps."
                })
            }, wrap())
        }
        val perRow = if (landscape) 6 else 4
        apps.chunked(perRow).forEach { row ->
            sheetBody.addView(LinearLayout(this).apply {
                row.forEach { app ->
                    addView(LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER_HORIZONTAL
                        background = pressable(Palette.BG, 18)
                        setPadding(dp(4), dp(10), dp(4), dp(10))
                        addView(appIcon(app), LinearLayout.LayoutParams(dp(56), dp(56)))
                        addView(text(13f, if (app.pkg in BikeState.catalog.pins) Palette.SIGN else Palette.TEXT).apply {
                            text = app.label
                            gravity = Gravity.CENTER
                        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
                        onTap { openApp(app.pkg) }
                        setOnLongClickListener {
                            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            val pinned = BikeState.catalog.togglePin(app.pkg)
                            AppStore.savePrefs()
                            Toast.makeText(context, if (pinned) "Pinned ${app.label} to the dock" else "Removed ${app.label} from the dock", Toast.LENGTH_SHORT).show()
                            showSheet()
                            render()
                            true
                        }
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                }
                repeat(perRow - row.size) { addView(View(context), LinearLayout.LayoutParams(0, 1, 1f)) }
            }, wrap(0))
        }

        sheetBody.addView(pill("Exit BikeScreen (hold)", Palette.RAISED, 16f, Palette.DIM) {
            Toast.makeText(this, "Hold to exit", Toast.LENGTH_SHORT).show()
        }.apply { setOnLongClickListener { exit(); true } }, wrap().apply { topMargin = dp(24) })
        sheet.visibility = View.VISIBLE
    }

    private fun exit() {
        stopService(Intent(this, BikeLinkService::class.java))
        getSharedPreferences("bikescreen", MODE_PRIVATE).edit().remove("role").apply()
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    private fun render() {
        val s = BikeState

        linkView.text = if (s.connected) "● Connected" else "○ ${s.status}"
        linkView.setTextColor(if (s.connected) Palette.GREEN else Palette.AMBER)
        val main = s.mainBattery?.let { it.getOrElse(1) { "?" } + "%" + if (it.getOrNull(2) == "1") " ⚡" else "" } ?: "--"
        batteryView.text = "Phone $main    Screen $bikeBattery"

        // stage
        home.visibility = if (openPkg == null) View.VISIBLE else View.GONE
        // projected picture when available; the icon panel covers it until the first frame arrives
        val projecting = openPkg != null && BikeState.projection != null
        screen.view.visibility = if (projecting) View.VISIBLE else View.GONE
        appStage.visibility = if (openPkg != null && !(projecting && screen.streaming)) View.VISIBLE else View.GONE
        appStageNote.text = if (BikeState.projection == null) "Your phone isn't sharing its apps yet. On the main phone, tap the BikeScreen notification and choose Start." else screen.note
        appStage.setBackgroundColor(Palette.BG)

        if (!s.connected) {
            navCard.background = rounded(Palette.RAISED, 8)
            navArrow.visibility = View.GONE
            navMain.setTextColor(Palette.TEXT)
            navSub.setTextColor(Palette.DIM)
            navMain.textSize = 36f
            navMain.text = "Waiting for your phone"
            navSub.text = "On your main phone, open BikeScreen and tap Connect next to “${s.name.ifEmpty { "this phone" }}”."
        } else {
            navCard.background = rounded(Palette.SIGN, 8)
            navMain.setTextColor(Palette.INK)
            navSub.setTextColor(0xCC121416.toInt())
            val nav = s.nav
            if (nav == null) {
                navArrow.visibility = View.GONE
                navMain.textSize = 40f
                navMain.text = "No route"
                navSub.text = "Tap to open Maps from your phone"
            } else {
                val step = Maneuver.parse(nav.getOrElse(1) { "" }, nav.getOrElse(2) { "" })
                navArrow.visibility = if (step.kind == Maneuver.Kind.NONE) View.GONE else View.VISIBLE
                navArrow.kind = "turn_" + step.kind.name.lowercase()
                if (step.distance.isNotEmpty()) {
                    navMain.textSize = if (landscape) 54f else 64f
                    navMain.text = step.distance
                    navSub.text = step.instruction
                } else {
                    navMain.textSize = 34f
                    navMain.text = step.instruction
                    navSub.text = ""
                }
            }
        }

        song.text = s.media?.getOrNull(1)?.ifEmpty { null } ?: "Nothing playing"
        artist.text = s.media?.getOrNull(2)?.ifEmpty { null } ?: " "
        play.kind = if (s.media?.getOrNull(3) == "1") "pause" else "play"

        // dock: pinned + recent apps from the main phone (max 3)
        dockApps.removeAllViews()
        s.catalog.dock().take(3).forEach { app ->
            val tile = FrameLayout(this).apply {
                background = pressable(if (app.pkg == openPkg) Palette.RAISED else Palette.CARD, 18)
                setPadding(dp(10), dp(10), dp(10), dp(10))
                addView(appIcon(app), FrameLayout.LayoutParams(-1, -1))
                onTap { if (openPkg == app.pkg) goHome() else openApp(app.pkg) }
            }
            val lp = if (landscape) LinearLayout.LayoutParams(-1, 0, 1f) else LinearLayout.LayoutParams(0, -1, 1f)
            dockApps.addView(tile, lp.apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
        }

        // call banner over everything except the app sheet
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
