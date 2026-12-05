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
    // ColorOS-style surfaces that follow the phone: light grey page with white cards by day, true
    // black (OLED pixels off) with graphite cards by night. Apex amber is the one accent in both.
    const val SIGN = 0xFF2F6BFF.toInt()   // Apex blue (ColorOS's own accent): buttons, switches, the selected tab
    const val INK = 0xFFFFFFFF.toInt()    // text and glyphs on the blue
    // row icon circles, ColorOS style (white glyph on top, readable in light and dark)
    const val BLUE = 0xFF3D7BF7.toInt()
    const val ORANGE = 0xFFFF8A1F.toInt()
    const val TEAL = 0xFF14AFA0.toInt()
    const val PURPLE = 0xFF8B6CEF.toInt()
    const val INDIGO = 0xFF5E5CE6.toInt()
    const val ROSE = 0xFFF2545B.toInt()
    const val GREY = 0xFF8E8E93.toInt()
    var dark = true; private set
    var BG = 0; private set
    var CARD = 0; private set
    var RAISED = 0; private set           // buttons on a card, pressed
    var TEXT = 0; private set
    var DIM = 0; private set
    var GREEN = 0; private set
    var RED = 0; private set
    var AMBER = 0; private set            // warnings as text
    var HAIRLINE = 0; private set         // dividers between rows
    var GLASS = 0; private set            // floating controls over maps and apps
    var FROST = 0; private set            // the thin tint over frosted glass (see Glass)
    var RIPPLE = 0; private set

    init { use(true) }

    /** Follow the phone's dark mode (the bike screen always passes dark: it's a riding display). */
    fun use(ctx: Context, forceDark: Boolean = false) = use(forceDark ||
        (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES)

    fun use(night: Boolean) {
        dark = night
        if (night) {
            BG = 0xFF000000.toInt(); CARD = 0xFF1C1C1E.toInt(); RAISED = 0xFF2C2C2E.toInt()
            TEXT = 0xFFF5F5F7.toInt(); DIM = 0xFF98989D.toInt()
            GREEN = 0xFF30D158.toInt(); RED = 0xFFFF453A.toInt(); AMBER = 0xFFFF9F0A.toInt()
            HAIRLINE = 0x1FFFFFFF; GLASS = 0xF51C1C1E.toInt(); FROST = 0x9E26262A.toInt(); RIPPLE = 0x40FFFFFF
        } else {
            BG = 0xFFF2F2F4.toInt(); CARD = 0xFFFFFFFF.toInt(); RAISED = 0xFFECECEF.toInt()
            TEXT = 0xFF1A1A1C.toInt(); DIM = 0xFF84848A.toInt()
            GREEN = 0xFF1FA64A.toInt(); RED = 0xFFE5352B.toInt(); AMBER = 0xFFD07A00.toInt()
            HAIRLINE = 0x17000000; GLASS = 0xF7FFFFFF.toInt(); FROST = 0xA8FFFFFF.toInt(); RIPPLE = 0x22000000
        }
    }
}

/** Page, bar and dialog colours for the current [Palette] (call after [Palette.use], before building views). */
internal fun Activity.applyPalette() {
    window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Palette.BG))
    window.statusBarColor = Palette.BG
    window.navigationBarColor = Palette.BG
    if (Build.VERSION.SDK_INT >= 30) {
        val light = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
            android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.decorView.windowInsetsController?.setSystemBarsAppearance(if (Palette.dark) 0 else light, light) // decorView first: it creates the controller
    } else @Suppress("DEPRECATION") {
        val light = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val d = window.decorView
        d.systemUiVisibility = if (Palette.dark) d.systemUiVisibility and light.inv() else d.systemUiVisibility or light
    }
}

/** The system bars' (and cutout's) insets on any Android: WindowInsets.Type is Android 11+. */
@Suppress("DEPRECATION")
internal fun WindowInsets.barInsets(): android.graphics.Insets =
    if (Build.VERSION.SDK_INT >= 30) getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
    else systemWindowInsets

/** Full screen; a swipe brings the bars back for a moment. Any Android. */
@Suppress("DEPRECATION")
internal fun Activity.hideSystemBars() {
    if (Build.VERSION.SDK_INT >= 30) window.insetsController?.apply {
        hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
        systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    } else window.decorView.systemUiVisibility = window.decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_FULLSCREEN or
        View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
}

/** System dialogs in the same light/dark as the app. */
internal val dialogTheme get() =
    if (Palette.dark) android.R.style.Theme_DeviceDefault_Dialog_Alert else android.R.style.Theme_DeviceDefault_Light_Dialog_Alert

internal fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

internal fun Context.rounded(color: Int, radius: Int = 22, edge: Int = 0) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = dp(radius).toFloat()
    if (edge != 0) setStroke(maxOf(1, dp(1) / 2 + 1), edge) // a one-pixel-ish hairline, not a border
}

/** Floating glass: translucent surface with the hairline edge (tab bar, ball, its menu). */
internal fun Context.glass(radius: Int) = rounded(Palette.GLASS, radius, Palette.HAIRLINE)

/** A floating card that holds reading (results, menus): near-solid, so nothing shows through the text. */
internal fun Context.sheet(radius: Int) = rounded(Palette.CARD, radius, Palette.HAIRLINE)

/**
 * ColorOS frosted glass: a blurred, slightly richer copy of what's [behind] it (views drawn under this
 * one, never its own parents) under a thin [Palette.FROST] tint; children sit on top. It redraws only
 * when something behind changed. Video can't be copied (it's on its own layer): over it, just the tint.
 */
internal class Glass(ctx: Context, radiusDp: Int, private vararg val behind: View) : FrameLayout(ctx) {
    private val radius = ctx.dp(radiusDp).toFloat()
    // blur is Android 12+; older phones get a near-solid card instead (a sharp copy behind text reads badly)
    private val blurs = Build.VERSION.SDK_INT >= 31
    @delegate:SuppressLint("NewApi") // only created when blurs
    private val node by lazy { android.graphics.RenderNode("glass").apply {
        val blur = ctx.dp(26).toFloat()
        setRenderEffect(android.graphics.RenderEffect.createChainEffect(
            android.graphics.RenderEffect.createColorFilterEffect( // a touch more colour, like ColorOS
                android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix().apply { setSaturation(1.5f) })),
            android.graphics.RenderEffect.createBlurEffect(blur, blur, android.graphics.Shader.TileMode.CLAMP)))
    } }
    private val tint = Paint()
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = maxOf(1, ctx.dp(1) / 2 + 1).toFloat() }
    private val me = IntArray(2)
    private val them = IntArray(2)
    private val watch = android.view.ViewTreeObserver.OnPreDrawListener {
        if (behind.any { it.isShown && it.isDirty }) invalidate(); true
    }

    init {
        setWillNotDraw(false)
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: View, o: android.graphics.Outline) = o.setRoundRect(0, 0, v.width, v.height, radius)
        }
        clipToOutline = true
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); viewTreeObserver.addOnPreDrawListener(watch) }
    override fun onDetachedFromWindow() { viewTreeObserver.removeOnPreDrawListener(watch); super.onDetachedFromWindow() }

    override fun draw(c: Canvas) {
        if (blurs && c.isHardwareAccelerated && width > 0 && height > 0) {
            getLocationInWindow(me)
            node.setPosition(0, 0, width, height)
            val rc = node.beginRecording()
            for (b in behind) if (b.isShown) {
                b.getLocationInWindow(them)
                rc.save(); rc.translate((them[0] - me[0]).toFloat(), (them[1] - me[1]).toFloat()); b.draw(rc); rc.restore()
            }
            node.endRecording()
            c.drawRenderNode(node)
        }
        tint.color = if (blurs) Palette.FROST else Palette.CARD
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), tint)
        super.draw(c)
        edge.color = Palette.HAIRLINE
        val h = edge.strokeWidth / 2
        c.drawRoundRect(h, h, width - h, height - h, radius, radius, edge)
    }
}

/** Show a dialog the ColorOS way: everything behind it softly blurred, only lightly dimmed. */
internal fun android.app.AlertDialog.Builder.showGlass(): android.app.AlertDialog = show().apply {
    window?.apply {
        if (Build.VERSION.SDK_INT >= 31) {
            addFlags(android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            attributes = attributes.apply { blurBehindRadius = context.dp(30) }
            setDimAmount(if (Palette.dark) 0.35f else 0.18f)
        } else setDimAmount(0.5f) // no blur before Android 12: dim more so the dialog stands out
    }
}

internal fun Context.pressable(color: Int, radius: Int = 22) =
    RippleDrawable(ColorStateList.valueOf(Palette.RIPPLE), rounded(color, radius), null)

internal fun Context.text(
    size: Float, color: Int = Palette.TEXT, bold: Boolean = false, lines: Int = 1
) = TextView(this).apply {
    textSize = size
    setTextColor(color)
    if (bold) {
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        if (size >= 22f) letterSpacing = -0.02f // large titles sit tighter, like a printed heading
    }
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

/**
 * ColorOS-style entrance: glide in from a little way off and fade up, fast start and a long soft
 * landing. Drawn on a hardware layer while it moves, so it stays smooth at 120 Hz.
 */
internal fun View.enter(dx: Float = 0f, dy: Float = 0f, duration: Long = 380) {
    animate().cancel()
    alpha = 0f; translationX = dx; translationY = dy
    animate().alpha(1f).translationX(0f).translationY(0f).setDuration(duration)
        .setInterpolator(Motion.arrive).withLayer().start()
}

/** Slide a full-screen panel (ride report) in from the right, like opening a page in Settings. */
internal fun FrameLayout.push(panel: View) {
    addView(panel, FrameLayout.LayoutParams(-1, -1))
    panel.enter(dx = width * 0.35f, duration = 420)
}

/** ...and back out to the right, then [gone]. */
internal fun View.pop(gone: () -> Unit) {
    animate().cancel()
    animate().alpha(0f).translationX(width * 0.35f).setDuration(240)
        .setInterpolator(Motion.leave).withLayer().withEndAction(gone).start()
}

/** Pick the display's fastest refresh rate (120 Hz on the OnePlus) at the current resolution. */
internal fun Activity.preferFastestRefresh() {
    runCatching {
        @Suppress("DEPRECATION") val d = (if (Build.VERSION.SDK_INT >= 30) display else windowManager.defaultDisplay) ?: return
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
    background = rounded(Palette.CARD, 22)
    setPadding(dp(20), dp(18), dp(20), dp(18))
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
            // settings-row glyphs (white on a coloured circle)
            "chevron" -> {
                line.strokeWidth = s * 0.26f
                path.moveTo(x - s * 0.25f, y - s * 0.55f); path.lineTo(x + s * 0.3f, y); path.lineTo(x - s * 0.25f, y + s * 0.55f)
                c.drawPath(path, line); path.reset()
            }
            "check" -> {
                line.strokeWidth = s * 0.26f
                path.moveTo(x - s * 0.7f, y); path.lineTo(x - s * 0.15f, y + s * 0.55f); path.lineTo(x + s * 0.75f, y - s * 0.5f)
                c.drawPath(path, line); path.reset()
            }
            "bluetooth" -> {
                line.strokeWidth = s * 0.2f
                path.moveTo(x - s * 0.55f, y - s * 0.45f); path.lineTo(x + s * 0.5f, y + s * 0.45f); path.lineTo(x, y + s * 0.95f)
                path.lineTo(x, y - s * 0.95f); path.lineTo(x + s * 0.5f, y - s * 0.45f); path.lineTo(x - s * 0.55f, y + s * 0.45f)
                c.drawPath(path, line); path.reset()
            }
            "wifi" -> {
                line.strokeWidth = s * 0.22f
                for (r in floatArrayOf(0.6f, 1.15f)) {
                    c.drawArc(x - s * r, y + s * 0.6f - s * r, x + s * r, y + s * 0.6f + s * r, 225f, 90f, false, line)
                }
                c.drawCircle(x, y + s * 0.55f, s * 0.17f, paint)
            }
            "pin" -> {
                path.addCircle(x, y - s * 0.3f, s * 0.68f, Path.Direction.CW)
                path.moveTo(x - s * 0.6f, y - s * 0.02f); path.lineTo(x, y + s); path.lineTo(x + s * 0.6f, y - s * 0.02f); path.close()
                path.op(Path().apply { addCircle(x, y - s * 0.3f, s * 0.26f, Path.Direction.CW) }, Path.Op.DIFFERENCE)
            }
            "bell" -> {
                c.drawRoundRect(x - s * 0.62f, y - s * 0.8f, x + s * 0.62f, y + s * 0.5f, s * 0.6f, s * 0.6f, paint)
                c.drawRect(x - s * 0.62f, y - s * 0.1f, x + s * 0.62f, y + s * 0.5f, paint)
                c.drawRoundRect(x - s * 0.9f, y + s * 0.35f, x + s * 0.9f, y + s * 0.55f, s * 0.1f, s * 0.1f, paint)
                c.drawCircle(x, y + s * 0.75f, s * 0.2f, paint)
            }
            "battery" -> {
                line.strokeWidth = s * 0.16f
                c.drawRoundRect(x - s * 0.48f, y - s * 0.75f, x + s * 0.48f, y + s * 0.95f, s * 0.18f, s * 0.18f, line)
                c.drawRect(x - s * 0.2f, y - s * 1.0f, x + s * 0.2f, y - s * 0.75f, paint)
                c.drawRect(x - s * 0.26f, y - s * 0.05f, x + s * 0.26f, y + s * 0.72f, paint)
            }
            "touch" -> {
                line.strokeWidth = s * 0.16f
                c.drawCircle(x, y, s * 0.85f, line)
                c.drawCircle(x, y, s * 0.38f, paint)
            }
            "phone" -> {
                line.strokeWidth = s * 0.18f
                c.drawRoundRect(x - s * 0.55f, y - s, x + s * 0.55f, y + s, s * 0.22f, s * 0.22f, line)
                c.drawRoundRect(x - s * 0.2f, y + s * 0.62f, x + s * 0.2f, y + s * 0.74f, s * 0.06f, s * 0.06f, paint)
            }
            "screen" -> { // the handlebar phone, sideways
                line.strokeWidth = s * 0.18f
                c.drawRoundRect(x - s, y - s * 0.62f, x + s, y + s * 0.62f, s * 0.22f, s * 0.22f, line)
                c.drawCircle(x, y, s * 0.24f, paint)
            }
            "lock" -> {
                line.strokeWidth = s * 0.2f
                c.drawArc(x - s * 0.45f, y - s * 0.95f, x + s * 0.45f, y - s * 0.05f, 180f, 180f, false, line)
                c.drawLine(x - s * 0.45f, y - s * 0.5f, x - s * 0.45f, y - s * 0.1f, line)
                c.drawLine(x + s * 0.45f, y - s * 0.5f, x + s * 0.45f, y - s * 0.1f, line)
                c.drawRoundRect(x - s * 0.7f, y - s * 0.15f, x + s * 0.7f, y + s * 0.9f, s * 0.15f, s * 0.15f, paint)
            }
            "route" -> { // a ride: two dots joined by a winding line
                line.strokeWidth = s * 0.18f
                path.moveTo(x - s * 0.6f, y + s * 0.65f)
                path.cubicTo(x + s * 0.9f, y + s * 0.5f, x - s * 0.9f, y - s * 0.5f, x + s * 0.6f, y - s * 0.65f)
                c.drawPath(path, line); path.reset()
                c.drawCircle(x - s * 0.6f, y + s * 0.65f, s * 0.24f, paint)
                c.drawCircle(x + s * 0.6f, y - s * 0.65f, s * 0.24f, paint)
            }
            "book" -> {
                line.strokeWidth = s * 0.16f
                c.drawRoundRect(x - s * 0.75f, y - s * 0.85f, x + s * 0.75f, y + s * 0.85f, s * 0.15f, s * 0.15f, line)
                c.drawLine(x - s * 0.35f, y - s * 0.3f, x + s * 0.4f, y - s * 0.3f, line)
                c.drawLine(x - s * 0.35f, y + s * 0.15f, x + s * 0.4f, y + s * 0.15f, line)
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
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x40FFFFFF }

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

// ---------- ColorOS-style settings kit: big title, grouped cards of rows, switches ----------

internal fun Context.largeTitle(s: String) = text(34f, bold = true).apply { text = s; setPadding(dp(8), dp(16), dp(8), dp(2)) }

/** Small grey label over a group of rows. */
internal fun Context.sectionLabel(s: String) = text(14f, Palette.DIM).apply { text = s; setPadding(dp(22), dp(22), dp(22), dp(8)) }

/** A rounded card holding rows, with hairlines between them that start where the row text does. */
internal fun Context.group(inset: Int = 68) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    background = rounded(Palette.CARD, 22)
    clipToOutline = true // the first and last row's press ripple keeps the card's round corners
    showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
    dividerDrawable = android.graphics.drawable.InsetDrawable(
        GradientDrawable().apply { setColor(Palette.HAIRLINE); setSize(1, maxOf(1, dp(1) / 2)) }, dp(inset), 0, dp(16), 0)
}

/** A coloured circle with a white glyph: the icon at the start of a row. */
internal fun Context.badge(kind: String, color: Int) = Icon(this, kind).apply {
    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
    tint = 0xFFFFFFFF.toInt()
}

/** One settings row: [icon] title / grey summary ... trailing switch, value or chevron. */
internal class Row(ctx: Context, icon: String?, color: Int, label: String) : LinearLayout(ctx) {
    val title = ctx.text(17f, lines = 2).apply { text = label }
    val summary = ctx.text(13f, Palette.DIM, lines = 5).apply { visibility = GONE; setPadding(0, ctx.dp(2), 0, 0) }
    /** Trailing slot: a [Toggle], a value, a chevron. */
    val end = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
    val icon = icon?.let { ctx.badge(it, color) }

    init {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = ctx.dp(62)
        setPadding(ctx.dp(16), ctx.dp(12), ctx.dp(14), ctx.dp(12))
        this.icon?.let { addView(it, LayoutParams(ctx.dp(36), ctx.dp(36)).apply { rightMargin = ctx.dp(16) }) }
        addView(LinearLayout(ctx).apply { orientation = VERTICAL; addView(title); addView(summary) }, LayoutParams(0, -2, 1f))
        addView(end, LayoutParams(-2, -2).apply { leftMargin = ctx.dp(10) })
    }

    fun summary(s: String?) = apply { summary.text = s; summary.visibility = if (s.isNullOrEmpty()) GONE else VISIBLE }

    /** Rows press flat (a ripple, no shrinking), like the phone's own Settings. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    fun tap(action: () -> Unit) = apply {
        background = RippleDrawable(ColorStateList.valueOf(Palette.RIPPLE), null, android.graphics.drawable.ColorDrawable(-1))
        setOnClickListener { performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); action() }
        // the row sinks a touch under the finger and springs back: ColorOS's press feel
        setOnTouchListener { v, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN ->
                    v.animate().scaleX(0.97f).scaleY(0.97f).setDuration(120).setInterpolator(Motion.arrive).start()
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setDuration(420).setInterpolator(Motion.spring).start()
            }
            false
        }
    }

    /** Grey value text then a chevron, e.g. "Connected  >". */
    fun value(s: String?, chevron: Boolean = true) = apply {
        end.removeAllViews()
        if (!s.isNullOrEmpty()) end.addView(context.text(15f, Palette.DIM).apply { text = s })
        if (chevron) end.addView(Icon(context, "chevron").apply { tint = Palette.DIM }, LayoutParams(context.dp(22), context.dp(22)))
    }

    fun toggle(t: Toggle) = apply { end.removeAllViews(); end.addView(t, LayoutParams(context.dp(50), context.dp(30))) }
}

/** The amber switch. It shows a state; the row it sits in decides what a tap does. */
internal class Toggle(ctx: Context) : View(ctx) {
    var checked = false
        set(v) {
            if (field == v) return
            field = v
            android.animation.ValueAnimator.ofFloat(pos, if (v) 1f else 0f).apply {
                duration = 360; interpolator = Motion.spring
                addUpdateListener { pos = it.animatedValue as Float; invalidate() }
            }.start()
        }
    private var pos = 0f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val off = if (Palette.dark) 0xFF48484A.toInt() else 0xFFD6D6DB.toInt()

    /** Set without the slide (first draw). */
    fun set(v: Boolean) { checked = v; pos = if (v) 1f else 0f; invalidate() }

    override fun onDraw(c: Canvas) {
        val h = height.toFloat(); val w = width.toFloat()
        val p = pos.coerceIn(0f, 1f)
        paint.color = android.animation.ArgbEvaluator().evaluate(p, off, Palette.SIGN) as Int
        c.drawRoundRect(0f, 0f, w, h, h / 2, h / 2, paint)
        // the thumb stretches mid-slide and settles round (the spring lets it overshoot a hair)
        val r = h / 2 - h * 0.1f
        val stretch = (Math.sin(p * Math.PI) * h * 0.3).toFloat()
        val cx = h / 2 + (w - h) * pos.coerceIn(-0.04f, 1.04f)
        paint.color = 0xFFFFFFFF.toInt()
        c.drawRoundRect(cx - r - stretch / 2, h / 2 - r, cx + r + stretch / 2, h / 2 + r, r, r, paint)
    }
}

// ---------- role picker + main phone setup ----------

private const val SAVE_WIFI = 41

class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("bikescreen", MODE_PRIVATE) }
    private val saved by lazy { Saved(this) }
    private val handler = Handler(Looper.getMainLooper())
    private var ridesFill: (() -> Unit)? = null
    private var refreshUi: (() -> Unit)? = null
    private var onPicker = false
    private var lastMainSig = ""
    private var mainTab = 0
    private var setupBadge: ((Int) -> Unit)? = null
    private val refresher = object : Runnable {
        override fun run() { refreshUi?.invoke(); handler.postDelayed(this, 1000) }
    }

    /** Back on the main setup screen returns to the role picker, not out of the app. */
    @Deprecated("Still called for apps without predictive back")
    override fun onBackPressed() {
        if (onPicker) moveTaskToBack(true) else showPicker()
    }

    private fun missing(role: String) = missingPermissions(role)

    /** What the gate asks for on every open/resume (set once the main screen is built). */
    private var gateNeeds: List<Need>? = null
    private val gateOnce = Gate.Once()

    private fun checkGate() { gateNeeds?.let { askNeeds(gateOnce, it) } }

    /** Bluetooth is the only must-have; the rest just switch features off. */
    private fun bluetoothReady(role: String) = missing(role).none { it.startsWith("android.permission.BLUETOOTH") }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Palette.use(this) // light or dark, as the phone is (switching recreates the screen)
        applyPalette()
        preferFastestRefresh()
        if (BuildConfig.DEBUG) intent.getStringExtra("light")?.let { Daylight.forced = runCatching { Daylight.valueOf(it) }.getOrNull() }
        when (val role = prefs.getString("role", null)) {
            null -> showPicker()
            else -> continueAs(role)
        }
        debugPair(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        debugPair(intent)
        openReport(intent)
    }

    /** Test builds: adb shell am start -n dev.bikescreen/.MainActivity --es pair "bikescreen:<id>:<key>" stands in for the camera. */
    private fun debugPair(i: Intent) {
        if (BuildConfig.DEBUG) i.getStringExtra("pair")?.let { onScanned(it) }
        if (BuildConfig.DEBUG && i.getBooleanExtra("savewifi", false)) saveBikeWifi() // --ez savewifi true
    }

    private fun choose(role: String) {
        prefs.edit().putString("role", role).apply()
        gateOnce.reset() // a new role has its own list of needs
        continueAs(role)
    }

    private fun continueAs(role: String) {
        val need = missing(role)
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 1) else afterPermissions(role)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, results: IntArray) {
        if (requestCode == Gate.REQUEST) { refreshUi?.invoke(); return }
        afterPermissions(prefs.getString("role", null) ?: return)
    }

    private fun afterPermissions(role: String) {
        if (role == "bike") {
            if (!bluetoothReady("bike")) {
                Toast.makeText(this, "Bluetooth permission is required", Toast.LENGTH_LONG).show()
                prefs.edit().remove("role").apply()
                return showPicker()
            }
            // ColorOS / OneUI won't let a battery-restricted app start its Wi-Fi network: ask once
            // the bike screen first, the battery prompt on top of it (the other way round hid the prompt)
            val bike = Intent(this, BikeActivity::class.java)
            val pm = getSystemService(PowerManager::class.java)
            if (pm.isIgnoringBatteryOptimizations(packageName)) startActivity(bike)
            else runCatching {
                startActivities(arrayOf(bike, Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))))
            }.onFailure { startActivity(bike) }
            finish()
        } else {
            if (role == "solo") showSolo() else showMain()
            checkGate() // straight on to anything else this phone still needs
        }
    }

    // ---------- Just this phone ----------

    private var soloRoot: FrameLayout? = null

    private fun showSolo() {
        onPicker = false
        ProjectionHost.quit(this) // a helper left from the two-phone setup would keep Maps on the bike's screen
        val root = FrameLayout(this)
        soloRoot = root
        val ridesList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val ride = pill("Start ride", Palette.SIGN, 22f, Palette.INK) {
            if (SoloRideService.running) startService(Intent(this, SoloRideService::class.java).setAction(STOP_ACTION))
            else startSolo()
        }
        var shown = -1
        refreshUi = {
            ride.text = if (SoloRideService.running) "Stop ride" else "Start ride"
            val all = RideLog.all(this).sortedByDescending { it.start }
            if (all.size != shown) {
                shown = all.size
                ridesList.removeAllViews()
                if (all.isEmpty()) ridesList.addView(text(16f, Palette.DIM, lines = 4).apply {
                    text = "No rides yet. Tap Start ride: Google Maps opens with your speed and lean floating over it."
                })
                else RideReport.fillList(this, ridesList, all) { showReport(it) }
            }
        }
        root.addView(page {
            addView(largeTitle("Apex"))
            addView(text(15f, Palette.DIM).apply { text = "Just this phone"; setPadding(dp(8), dp(2), dp(8), dp(20)) })
            addView(ride, LinearLayout.LayoutParams(-1, dp(64)).apply { bottomMargin = dp(8) })
            addView(sectionLabel("Rides"))
            addView(ridesList, wrap(0))
            addView(sectionLabel("Apex"))
            addView(group(inset = 16).apply {
                addView(Row(context, null, 0, "Change role").summary("Main phone, bike screen or just this phone").value(null).tap {
                    stopService(Intent(this@MainActivity, SoloRideService::class.java))
                    prefs.edit().remove("role").apply()
                    showPicker()
                })
            }, wrap(0))
        }, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        refreshUi?.invoke()
        gateNeeds = listOf(
            permissionsNeed("solo", "Apex reads your speed and route from this phone's GPS."),
            locationNeed("Apex needs Location on for your speed and route."),
            overlayNeed(),
            batteryNeed(),
        )
        openReport(intent)
    }

    private fun startSolo() {
        val need = missing("solo")
        if (need.isNotEmpty()) return requestPermissions(need.toTypedArray(), Gate.REQUEST)
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Allow Apex to display over other apps, then tap Start ride", Toast.LENGTH_LONG).show()
            return overlayNeed().open()
        }
        startForegroundService(Intent(this, SoloRideService::class.java))
        // on this phone's own screen (not a bike screen left over from the two-phone setup)
        val here = android.app.ActivityOptions.makeBasic().setLaunchDisplayId(android.view.Display.DEFAULT_DISPLAY).toBundle()
        packageManager.getLaunchIntentForPackage(PhoneListener.MAPS)?.let { startActivity(it, here) }
            ?: Toast.makeText(this, "Install Google Maps for directions; Apex still records the ride", Toast.LENGTH_LONG).show()
    }

    /** A ride just stopped from the bubble: show its report. */
    private fun openReport(i: Intent) {
        val start = i.getLongExtra("report", 0L).takeIf { it != 0L } ?: return
        i.removeExtra("report")
        showReport(start)
    }

    private fun showReport(start: Long) {
        val root = soloRoot ?: return
        val all = RideLog.all(this)
        val ride = all.firstOrNull { it.start == start } ?: return
        var v: View? = null
        v = RideReport.build(this, ride, all) { v?.pop { root.removeView(v) } }
        root.push(v)
    }

    private fun page(build: LinearLayout.() -> Unit) = ScrollView(this).apply {
        setBackgroundColor(Palette.BG)
        isFillViewport = true
        // Android 15 draws apps under the status bar: scroll below it, not behind the clock
        setOnApplyWindowInsetsListener { v, ins ->
            v.setPadding(0, ins.barInsets().top, 0, 0); ins
        }
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
            build()
        })
    }

    private fun showPicker() {
        soloRoot = null
        refreshUi = null
        onPicker = true
        // Android 10-11 phones can only be the bike screen: the main phone and solo need Android 12 features
        fun choice(icon: String, color: Int, title: String, sub: String, role: String) =
            if (role != "bike" && Build.VERSION.SDK_INT < 31)
                Row(this, icon, Palette.DIM, title).summary("Needs Android 12 or newer. This phone can be the bike screen.").value(null).tap {
                    Toast.makeText(this, "This phone runs an older Android, so it can only be the bike screen", Toast.LENGTH_LONG).show()
                }
            else Row(this, icon, color, title).summary(sub).value(null).tap { choose(role) }
        setContentView(page {
            addView(largeTitle("Apex"))
            addView(text(15f, Palette.DIM).apply { text = "Which phone is this?"; setPadding(dp(8), dp(2), dp(8), dp(20)) })
            addView(group().apply {
                addView(choice("phone", Palette.SIGN, "Main phone", "Stays in your pocket. Shares music, Maps and calls.", "main"))
                addView(choice("screen", Palette.TEAL, "Bike screen", "Mounted on the handlebar. Shows everything big.", "bike"))
                addView(choice("pin", Palette.GREEN, "Just this phone", "Ride with Google Maps on this phone. Apex adds speed, lean and your ride stats.", "solo"))
            }, wrap(0))
        })
    }

    @SuppressLint("NewApi") // the main role needs Android 12+ (see showPicker)
    private fun showMain() {
        soloRoot = null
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

        /**
         * One row of Setup, ColorOS style. Settings Apex needs show a switch (on = granted; tapping opens
         * the phone's own page for it). Links show their state and, until they're up, what to tap.
         */
        class Step(val title: String, val hint: String, val done: () -> Boolean, val live: (() -> String)? = null, val show: () -> Boolean = { true }, val optional: Boolean = false, val perm: Boolean = false, val icon: String = "check", val color: Int = Palette.GREY, val fix: () -> Unit) {
            val sw = Toggle(this@MainActivity)
            val view = Row(this@MainActivity, icon, color, title).tap { if (perm || !done()) fix() }
            private var shown: String? = null

            init { if (perm) view.toggle(sw.apply { set(done()) }) }

            fun refresh() {
                val ok = done()
                // granted settings stay quiet; anything not done yet says how to fix it
                view.summary(live?.invoke() ?: hint.takeIf { !ok })
                if (perm) sw.checked = ok
                val value = if (ok) "" else if (optional) "Set up" else "Fix"
                if (!perm && value != shown) {
                    shown = value
                    view.value(value, chevron = !ok)
                    if (ok) view.end.addView(Icon(this@MainActivity, "check").apply { tint = Palette.GREEN }, LinearLayout.LayoutParams(dp(26), dp(26)))
                }
            }
        }

        val steps = listOf(
            // The two links everything else needs: Bluetooth (control) and the bike's Wi-Fi (apps, video).
            Step("Bluetooth link to the bike", "Scan the code on the bike screen once. No Bluetooth pairing needed.", {
                MainState.connectedId != null
            }, live = {
                val saved = saved.all()
                when {
                    MainState.connectedId != null -> "Connected"
                    saved.isEmpty() -> "Not paired yet. Tap Fix and scan the code on the bike screen."
                    !MainState.running -> "The link is off. Turn it on from Home."
                    MainState.connectingId != null -> "Connecting…"
                    else -> "Not connected. Keep the bike screen open nearby, or tap Fix to scan its code again."
                }
            }, icon = "bluetooth", color = Palette.BLUE) { scanBike() },
            Step("Bike Wi-Fi", "Apps and video travel over the bike phone's own Wi-Fi. To stay on it, turn off Auto-connect for your other saved Wi-Fi (home, office).", {
                MainWifi.network != null
            }, live = {
                val creds = MainWifi.credentials
                when {
                    MainWifi.network != null -> "Joined ${creds?.first ?: "the bike Wi-Fi"}"
                    MainState.connectedId == null -> "Needs the Bluetooth link first"
                    creds == null -> "Waiting for the bike to start its Wi-Fi (bike phone: Wi-Fi and Location on)"
                    else -> "Joining ${creds.first}… tap Connect if Android asks"
                }
            }, icon = "wifi", color = Palette.TEAL) {
                MainWifi.retry()
                Toast.makeText(this, "Joining the bike Wi-Fi…", Toast.LENGTH_SHORT).show()
            },
            Step("Permissions", "Bluetooth, phone calls, notifications", { missing("main").isEmpty() }, perm = true, icon = "lock", color = Palette.GREEN) {
                continueAs("main")
            },
            Step(
                "Notification access",
                "Needed for music, Maps and caller names. Greyed out? App info → ⋮ → Allow restricted settings",
                { nm.isNotificationListenerAccessGranted(listener) }, perm = true, icon = "bell", color = Palette.ROSE
            ) {
                // straight to Apex's switch, not the list of every app
                runCatching {
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                        .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, android.content.ComponentName(this, PhoneListener::class.java).flattenToString()))
                }.onFailure { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
            },
            Step("Battery unrestricted", "Stops the phone killing the link", {
                pm.isIgnoringBatteryOptimizations(packageName)
            }, perm = true, icon = "battery", color = Palette.GREEN) {
                @SuppressLint("BatteryLife")
                val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
                startActivity(i)
            },
            // Touch control (Accessibility): taps in Mirror mode, and the volume-hold wake in every mode.
            Step(
                "Touch control",
                "Lets the bike open Maps and apps and tap them (Mirror mode: Android won't let Apex open apps from the background without it), and the 3-second volume hold that wakes this phone. Greyed out? App info → ⋮ → Allow restricted settings",
                { TouchService.instance != null },
                perm = true, icon = "touch", color = Palette.PURPLE
            ) {
                if (ProjectionHost.running && !MirrorService.running) {
                    ProjectionHost.heal() // the helper switches it on for us
                    Toast.makeText(this, "Turning Touch control on…", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Downloaded apps → Apex touch control → On", Toast.LENGTH_LONG).show() // some phones open the whole list
                    // straight to Apex's own switch (Android 13+), not the whole Accessibility list
                    runCatching {
                        startActivity(Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS")
                            .putExtra(Intent.EXTRA_COMPONENT_NAME, android.content.ComponentName(this, TouchService::class.java).flattenToString()))
                    }.onFailure { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                }
            },
            // Mirror needs the panel on, so "dark" = backlight to minimum, which needs this permission.
            Step("Dark while riding", "Lets Apex turn this phone's brightness right down while its apps are on the bike.", {
                Dim.allowed(this)
            }, optional = SelfAdb.isPaired(this), perm = true, icon = "moon", color = Palette.INDIGO) {
                if (ProjectionHost.running && !MirrorService.running) ProjectionHost.heal()
                else startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName")))
            },
            Step("Apps on the bike", "Shows your phone's apps on the bike screen.", {
                ProjectionHost.running
            }, live = {
                if (ProjectionHost.running) ProjectionHost.status
                else if (ProjectionHost.useHelper(this)) ProjectionHost.status.takeIf { it != "Not started" }
                    ?: "Tap Fix to start (the screen can be off while riding)."
                else "Tap Fix, then Share screen, at the start of each ride."
            }, icon = "grid", color = Palette.ORANGE) {
                if (ProjectionHost.useHelper(this)) {
                    ProjectionHost.start(this) { Toast.makeText(this, ProjectionHost.status, Toast.LENGTH_LONG).show() }
                } else {
                    startActivity(Intent(this, MirrorActivity::class.java))
                }
            },
            // One-time pairing with this phone's own Wireless debugging: Apex's helper then switches on
            // everything below by itself, apps run on a hidden display, and the screen can be truly off.
            Step("Screen-off mode", "This phone's screen can be fully off while riding, and there's no \"Start recording?\" each ride. Needs Developer options, once. Without it everything still works: the screen just stays on, dimmed.", {
                SelfAdb.isPaired(this)
            }, optional = true, icon = "screen", color = Palette.GREY, live = {
                when {
                    SelfAdb.isPaired(this) -> "On: the screen can be fully off while riding"
                    Settings.Global.getInt(contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 0 ->
                        "First turn on Developer options: tap Fix, then tap Build number 7 times."
                    MainState.connectedId != null -> "Tap Fix, then tap the words Wireless debugging → Pair device with QR code, and point this phone at the bike screen."
                    else -> "Tap Fix. In Wireless debugging tap Pair device with pairing code: Apex then asks for the 6 digits it shows."
                }
            }) {
                if (Settings.Global.getInt(contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 0) {
                    Toast.makeText(this, "Tap Build number 7 times, then come back", Toast.LENGTH_LONG).show()
                    startActivity(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))
                } else if (!saveBikeWifi()) SelfAdb.startPairing(this)
            },
        ).filter { it.show() }
        gateNeeds = steps.filter { it.perm }.map { st ->
            if (st.title == "Permissions") permissionsNeed("main", "Bluetooth to reach the bike, phone for calls, location for speed, and notifications.")
            else Need(st.title, st.hint, optional = st.optional, done = st.done, open = st.fix)
        }.toMutableList().apply {
            add(1, bluetoothNeed("Apex talks to the bike screen over Bluetooth."))
            add(2, locationNeed("Your riding speed comes from this phone's GPS, and this phone finds the bike and its Wi-Fi with Location on."))
            add(3, wifiNeed("The bike's apps and screen come over the bike's own Wi-Fi (it doesn't use your internet)."))
            add(4, autoRotateNeed("Apex turns this phone sideways to match the bike screen, so the map fills it."))
        }

        val savedBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val nearbyBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val nearbyHeader = LinearLayout(this)
        val setupSummary = text(16f, Palette.GREEN, bold = true)
        val searching = text(14f, Palette.DIM).apply { gravity = Gravity.END }
        val linkToggle = Row(this, null, 0, "Stop Apex").tap {
            val svc = Intent(this@MainActivity, MainLinkService::class.java)
            when {
                // Stop Apex: disconnect, screen back on, close the app (nothing keeps running)
                MainState.running -> { ProjectionHost.screen(true); stopService(svc); finishAndRemoveTask() }
                bluetoothReady("main") -> startForegroundService(svc)
                else -> continueAs("main")
            }
        }

        fun heading(s: String) = sectionLabel(s)

        // ---- three screens behind a bottom bar: Home, Setup, Guide ----
        // Home shows only the next setup step, as one row; tapping it does that step's Fix
        val homeSetupCard = group().apply { visibility = View.GONE }
        var nextShown: Step? = null
        var nextRow: Row? = null

        val home = page {
            addView(largeTitle("Apex"))
            addView(text(15f, Palette.DIM).apply { text = "Main phone"; setPadding(dp(8), dp(2), dp(8), 0) })

            addView(heading("Your bike"))
            addView(savedBox, wrap(0))
            addView(homeSetupCard, wrap(0).apply { topMargin = dp(12) })

            addView(nearbyHeader.apply {
                gravity = Gravity.BOTTOM
                addView(heading("Nearby"), LinearLayout.LayoutParams(0, -2, 1f))
                addView(searching, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(6), dp(6)) })
            })
            addView(nearbyBox, wrap(0))

            addView(heading("Apex"))
            addView(group(inset = 16).apply {
                addView(linkToggle)
                addView(Row(context, null, 0, "Change role").summary("Main phone, bike screen or just this phone").value(null).tap {
                    stopService(Intent(this@MainActivity, MainLinkService::class.java))
                    ProjectionHost.quit(this@MainActivity)
                    prefs.edit().remove("role").apply()
                    showPicker()
                })
            }, wrap(0))
        }

        val setup = page {
            addView(largeTitle("Setup"))
            addView(setupSummary.apply { setPadding(dp(8), dp(2), dp(8), 0) })
            // links first, then the phone settings Apex needs, then the extra
            listOf(
                "Connection" to steps.filter { !it.perm && !it.optional },
                "Allowed on this phone" to steps.filter { it.perm },
                "Extra" to steps.filter { !it.perm && it.optional },
            ).filter { it.second.isNotEmpty() }.forEach { (label, list) ->
                addView(sectionLabel(label))
                addView(group().apply { list.forEach { addView(it.view) } }, wrap(0))
            }
        }

        // Guide: search box + one card per brand, this phone first
        fun guideText(g: PhoneTips.Guide) = buildString {
            append(g.steps.joinToString("\n") { "• $it" })
            if (g.bikeSteps.isNotEmpty()) append("\nOn the bike phone:\n" + g.bikeSteps.joinToString("\n") { "• $it" })
        }
        val mine = PhoneTips.mine
        val ordered = listOf(mine) + PhoneTips.guides.filter { it !== mine }
        val guideCards = ordered.map { g ->
            g to card().apply {
                addView(text(17f, bold = true, lines = 2).apply {
                    text = if (g === mine) "${g.brands}  ·  this phone" else g.brands
                }, wrap(0))
                addView(text(13f, Palette.DIM).apply { text = g.system; setPadding(0, dp(2), 0, 0) }, wrap(0))
                addView(text(14f, Palette.TEXT, lines = 30).apply {
                    text = guideText(g); setPadding(0, dp(10), 0, dp(4))
                }, wrap(0))
                if (g === mine) addView(pill("Open Apex's App info", Palette.RAISED, 15f) {
                    PhoneTips.openAppInfo(this@MainActivity)
                }, wrap(0).apply { topMargin = dp(10) })
            }
        }
        val noMatch = text(15f, Palette.DIM, lines = 2).apply {
            visibility = View.GONE; setPadding(dp(6), dp(16), dp(6), 0)
            text = "No guide matches. Most phones need: App info → Battery → Unrestricted."
        }
        val search = android.widget.EditText(this).apply {
            hint = "Search your phone brand, e.g. Samsung"
            setHintTextColor(Palette.DIM); setTextColor(Palette.TEXT); textSize = 17f
            setSingleLine(); background = rounded(Palette.CARD, 22)
            setPadding(dp(18), dp(14), dp(18), dp(14))
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(e: android.text.Editable?) {
                    val q = e?.toString()?.trim()?.lowercase().orEmpty()
                    var shown = 0
                    guideCards.forEach { (g, v) ->
                        val hay = (g.brands + " " + g.system + " " + g.makers.joinToString(" ") + " " + g.steps.joinToString(" ")).lowercase()
                        val hit = q.isEmpty() || q.split(' ').all { it in hay }
                        v.visibility = if (hit) View.VISIBLE else View.GONE
                        if (hit) shown++
                    }
                    noMatch.visibility = if (shown == 0) View.VISIBLE else View.GONE
                }
            })
        }
        val guide = page {
            addView(largeTitle("Phone guide"))
            addView(text(15f, Palette.DIM, lines = 2).apply {
                text = "Settings each brand needs so Apex keeps running"; setPadding(dp(8), dp(2), dp(8), dp(14))
            })
            addView(search, wrap(0))
            guideCards.forEach { (_, v) -> addView(v, wrap().apply { topMargin = dp(10) }) }
            addView(noMatch, wrap(0))
        }

        // Rides: recorded on the bike, synced here over Bluetooth, viewed and shared from this phone
        val ridesList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val ridesPage = page {
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(largeTitle("Rides"), LinearLayout.LayoutParams(0, -2, 1f))
                addView(pill("Sync", Palette.RAISED, 15f) {
                    if (MainState.connectedId == null) Toast.makeText(context, "Connect to your bike first", Toast.LENGTH_SHORT).show()
                    else {
                        MainState.publish("Y|${System.currentTimeMillis()}") // ask the bike for anything new
                        Toast.makeText(context, "Getting rides from your bike…", Toast.LENGTH_SHORT).show()
                    }
                }, LinearLayout.LayoutParams(-2, dp(44)))
            })
            addView(text(15f, Palette.DIM, lines = 2).apply {
                text = "Recorded on your bike. Tap a ride to see it and share it."; setPadding(dp(8), dp(2), dp(8), dp(14))
            })
            addView(ridesList, wrap(0))
        }
        var mainRoot: FrameLayout? = null
        var shownRides = -1
        fun fillRides() {
            val all = RideLog.all(this).sortedByDescending { it.start }
            if (all.size == shownRides) return
            shownRides = all.size
            ridesList.removeAllViews()
            if (all.isEmpty()) ridesList.addView(text(16f, Palette.DIM, lines = 4).apply {
                text = "No rides yet. On the bike, tap Start ride or start a route in Google Maps. When the ride ends it appears here."
            })
            else RideReport.fillList(this, ridesList, all) { start ->
                val ride = all.firstOrNull { it.start == start } ?: return@fillList
                var v: View? = null
                v = RideReport.build(this, ride, all) { v?.pop { mainRoot?.removeView(v) } }
                mainRoot?.push(v)
            }
        }
        ridesFill = { fillRides() }

        val pages = listOf(home, setup, guide, ridesPage)
        val content = FrameLayout(this).apply { pages.forEach { addView(it, FrameLayout.LayoutParams(-1, -1)) } }
        val tabLabels = listOf("Home", "Setup", "Guide", "Rides")
        val tabIcons = listOf("home", "check", "book", "route").map { Icon(this, it) }
        val tabs = tabLabels.map { label -> text(12f, Palette.DIM, bold = true).apply { text = label; gravity = Gravity.CENTER } }
        val tabCells = tabs.indices.map { i ->
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                addView(tabIcons[i], LinearLayout.LayoutParams(dp(30), dp(30)))
                addView(tabs[i], LinearLayout.LayoutParams(-1, -2))
            }
        }
        val tabOn = Palette.SIGN
        val tabRow = LinearLayout(this).apply {
            setPadding(dp(6), dp(6), dp(6), dp(6))
            tabCells.forEach { addView(it, LinearLayout.LayoutParams(0, dp(56), 1f)) }
        }
        // the selected tab sits on a soft pill that glides to the tab you tap, stretching a little on the way
        val tabPill = View(this).apply { background = rounded((Palette.SIGN and 0x00FFFFFF) or 0x1F000000, 26) }
        var pillMove: android.animation.ValueAnimator? = null
        fun movePill(i: Int, glide: Boolean) {
            val cell = tabCells[i]
            if (cell.width == 0) { cell.post { movePill(i, false) }; return }
            tabPill.layoutParams = tabPill.layoutParams.apply { width = cell.width; height = cell.height }
            tabPill.translationY = cell.top.toFloat()
            val from = tabPill.translationX
            val to = cell.left.toFloat()
            pillMove?.cancel()
            if (!glide) { tabPill.translationX = to; tabPill.scaleX = 1f; return }
            pillMove = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 520
                addUpdateListener { a ->
                    val t = a.animatedFraction
                    tabPill.translationX = from + (to - from) * Motion.spring.getInterpolation(t)
                    tabPill.scaleX = 1f + 0.18f * Math.sin(Math.PI * minOf(1f, t * 1.6f)).toFloat()
                }
                start()
            }
        }
        fun select(i: Int) {
            val from = mainTab
            mainTab = i
            movePill(i, glide = from != i)
            pages.forEachIndexed { j, v -> v.visibility = if (j == i) View.VISIBLE else View.GONE }
            if (from != i) {
                // the new page glides in from the side it sits on, the tab's icon gives a small bounce
                pages[i].enter(dx = dp(if (i > from) 28 else -28).toFloat(), duration = 340)
                tabIcons[i].scaleX = 0.8f; tabIcons[i].scaleY = 0.8f
                tabIcons[i].animate().scaleX(1f).scaleY(1f).setDuration(420).setInterpolator(Motion.spring).start()
            }
            tabs.forEachIndexed { j, t ->
                t.setTextColor(if (j == i) tabOn else Palette.DIM)
                tabIcons[j].tint = if (j == i) tabOn else Palette.DIM
            }
            if (i == 3) fillRides()
            if (i != 2) (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                .hideSoftInputFromWindow(search.windowToken, 0)
        }
        tabCells.forEachIndexed { i, t -> t.onTap { select(i) } }
        val bar = Glass(this, 32, content).apply { // frosted: pages scroll under it, blurred
            elevation = dp(8).toFloat()
            addView(tabPill, FrameLayout.LayoutParams(0, 0))
            addView(tabRow, FrameLayout.LayoutParams(-1, -2))
        }
        // the bar floats over the content, clear of the phone's own gesture bar
        val barLp = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(20), 0, dp(20), dp(12)) }
        setContentView(FrameLayout(this).apply {
            mainRoot = this
            setBackgroundColor(Palette.BG)
            addView(content, FrameLayout.LayoutParams(-1, -1))
            addView(bar, barLp)
            setOnApplyWindowInsetsListener { _, ins ->
                val nav = ins.barInsets()
                barLp.bottomMargin = dp(12) + nav.bottom; bar.layoutParams = barLp
                // pages scroll under the bar but can always reach their last line
                pages.forEach { p -> (p as? ScrollView)?.getChildAt(0)?.let { c -> c.setPadding(c.paddingLeft, c.paddingTop, c.paddingRight, dp(100) + nav.bottom) } }
                ins
            }
        })
        select(mainTab)
        setupBadge = { left -> tabs[1].text = if (left > 0) "Setup · $left" else "Setup" }

        refreshUi = {
            if (mainTab == 3) ridesFill?.invoke() // a ride just arrived from the bike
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
                    addView(text(22f, bold = true).apply { text = "Pair your bike" })
                    addView(text(15f, Palette.DIM, lines = 3).apply {
                        text = "Open Apex on the bike phone and scan the code it shows. That's all: no Bluetooth pairing."
                        setPadding(0, dp(4), 0, 0)
                    })
                    addView(pill("Scan the bike's code", Palette.SIGN, 17f, Palette.INK) { scanBike() },
                        LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(14) })
                }, wrap())
            }
            pairs.forEach { (id, entry) ->
                val connected = MainState.connectedId == id
                val connecting = MainState.connectingId == id
                val (label, tone) = when {
                    connected -> "Connected" to Palette.GREEN
                    connecting -> "Connecting…" to Palette.AMBER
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
                    // BikeScreen joins this itself; shown for joining by hand from Wi-Fi settings
                    if (connected) MainWifi.credentials?.let { (name, pass) ->
                        addView(text(13f, Palette.DIM, lines = 2).apply {
                            text = "Bike Wi-Fi: $name\nPassword: $pass"
                            setTextIsSelectable(true)
                            setPadding(0, 0, 0, dp(12))
                        })
                    }
                    addView(LinearLayout(context).apply {
                        val primary = if (connected || connecting) {
                            pill("Disconnect", Palette.RAISED, 17f) { MainState.disconnect?.invoke(id); refreshUi?.invoke() }
                        } else {
                            pill("Connect", Palette.SIGN, 17f, Palette.INK) {
                                when {
                                    entry.key.isEmpty() -> scanBike() // saved before Apex had its own link
                                    !MainState.running -> continueAs("main").also { startLink() }
                                    !inRange(id) -> Toast.makeText(context, "${entry.name} isn't in range. Open Apex on it.", Toast.LENGTH_LONG).show()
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
                // connected: nothing to pick, so no Nearby section at all
            } else if (fresh.isEmpty() && !getSystemService(android.location.LocationManager::class.java).isLocationEnabled) {
                nearbyBox.addView(card().apply {
                    addView(text(17f, bold = true).apply { text = "Turn on Location to find your bike" })
                    addView(text(14f, Palette.DIM, lines = 3).apply {
                        text = "Some phones (ColorOS, One UI) find no Bluetooth devices while Location is off."
                    })
                    addView(pill("Open Location settings", Palette.RAISED, 15f) {
                        startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                    }, wrap(0).apply { topMargin = dp(10) })
                }, wrap())
            } else if (fresh.isEmpty() && pairs.isNotEmpty()) {
                // a saved bike is just out of range: its own card already says so
            } else if (fresh.isEmpty()) {
                nearbyBox.addView(card().apply {
                    addView(text(17f, bold = true).apply { text = "No bike screens found" })
                    addView(text(14f, Palette.DIM, lines = 3).apply {
                        text = "On the handlebar phone, open Apex and choose Bike screen. Keep it within a few metres."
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
                    // its key is only in its QR, so connecting a new bike always starts with the camera
                    val busy = MainState.connectingId == s.id
                    addView(pill(if (busy) "Connecting…" else "Scan its code", Palette.SIGN, 17f, Palette.INK) {
                        if (!busy) scanBike()
                    }, LinearLayout.LayoutParams(-2, dp(52)))
                }, wrap())
            }
            } // end: lists only redraw when something changed

            linkToggle.title.text = if (MainState.running) "Stop Apex" else "Start Apex"
            linkToggle.title.setTextColor(if (MainState.running) Palette.RED else Palette.TEXT)
            nearbyHeader.visibility = if (nearbyBox.childCount == 0) View.GONE else View.VISIBLE
            steps.forEach { it.refresh() }
            val required = steps.filter { !it.optional }
            val left = required.count { !it.done() }
            // guided first run: Home shows the next required step, one at a time, with one button
            val next = required.firstOrNull { !it.done() }
            // not while the Pair card above already says the same thing
            val showNext = next != null && !(pairs.isEmpty() && next === steps.first())
            homeSetupCard.visibility = if (showNext) View.VISIBLE else View.GONE
            if (showNext && next != null) {
                if (next !== nextShown) {
                    nextShown = next
                    homeSetupCard.removeAllViews()
                    nextRow = Row(this, next.icon, next.color, next.title).tap { next.fix() }.also { homeSetupCard.addView(it) }
                }
                nextRow?.summary(next.live?.invoke() ?: next.hint)
                nextRow?.value("${left} left")
            }
            setupSummary.text = if (left > 0) "$left step${if (left > 1) "s" else ""} left" else "All set"

            setupSummary.setTextColor(if (left > 0) Palette.AMBER else Palette.GREEN)
            setupBadge?.invoke(left)
        }
        startLink()
        refreshUi?.invoke()
    }

    /** The link runs whenever this is the main phone and Bluetooth permission is granted. */
    /** Scan the bike's QR (Google's scanner: no camera permission), then connect to exactly that bike. */
    private fun scanBike() {
        com.google.mlkit.vision.codescanner.GmsBarcodeScanning.getClient(this,
            com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions.Builder()
                .setBarcodeFormats(com.google.mlkit.vision.barcode.common.Barcode.FORMAT_QR_CODE).build())
            .startScan()
            .addOnSuccessListener { code -> onScanned(code.rawValue.orEmpty()) }
            .addOnFailureListener {
                // no Google Play services (e.g. Huawei): Nearby still works
                Toast.makeText(this, "Can't open the scanner on this phone. Pick your bike under Nearby.", Toast.LENGTH_LONG).show()
            }
    }

    /** A scanned bike code: bikescreen:<screen id>:<link key>. */
    private fun onScanned(raw: String) {
        val m = Regex("bikescreen:([0-9a-f]{${Protocol.ID_BYTES * 2}})(?::([0-9a-f]{32}))?").matchEntire(raw)
        if (m == null) {
            Toast.makeText(this, "That isn't an Apex code. Scan the one on the bike phone.", Toast.LENGTH_LONG).show()
            return
        }
        if (m.groupValues[2].isEmpty()) {
            Toast.makeText(this, "The bike phone has an older Apex. Update it there, then scan again.", Toast.LENGTH_LONG).show()
            return
        }
        val id = m.groupValues[1]
        MainState.pairId = id
        MainState.pairKey = m.groupValues[2]
        if (!MainState.running) { continueAs("main"); startLink() }
        else if (MainState.nearby.containsKey(id)) MainState.connect?.invoke(id)
        Toast.makeText(this, "Found your bike. Connecting…", Toast.LENGTH_LONG).show()
        refreshUi?.invoke()
    }

    /**
     * Android's "Save network?" for the bike Wi-Fi, once: saved like any Wi-Fi you add yourself, the phone
     * joins it on its own on the road (internet stays on mobile data), and Wireless debugging runs on it,
     * which it won't on a Wi-Fi an app asked for. So pairing never needs a home Wi-Fi. False if not needed.
     */
    @SuppressLint("NewApi") // main phone only
    private fun saveBikeWifi(): Boolean {
        val (name, pass) = MainWifi.credentials ?: return false
        if (getSharedPreferences("bikescreen", MODE_PRIVATE).getString("wifiSaved", null) == name) return false
        val bike = android.net.wifi.WifiNetworkSuggestion.Builder().setSsid(name).setWpa2Passphrase(pass).build()
        // off Apex's own connection first: until Android has dropped it (about half a second), it counts
        // the network as already saved, and its "Save network?" closes without saving anything
        MainWifi.hold(true)
        window.decorView.postDelayed({
            runCatching {
                startActivityForResult(Intent(Settings.ACTION_WIFI_ADD_NETWORKS)
                    .putParcelableArrayListExtra(Settings.EXTRA_WIFI_NETWORK_LIST, arrayListOf(bike)), SAVE_WIFI)
            }.onFailure { SelfAdb.startPairing(this) }
        }, 2000)
        return true
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != SAVE_WIFI) return super.onActivityResult(requestCode, resultCode, data)
        val results = data?.getIntegerArrayListExtra(Settings.EXTRA_WIFI_NETWORK_RESULT_LIST)
        android.util.Log.i("BikeScreen", "save bike Wi-Fi: result $resultCode $results")
        val (name, pass) = MainWifi.credentials ?: return SelfAdb.startPairing(this)
        if (WifiSave.saved(resultCode, results)) {
            getSharedPreferences("bikescreen", MODE_PRIVATE).edit().putString("wifiSaved", name).apply()
            return SelfAdb.startPairing(this)
        }
        // Not saved for sure (One UI skips the dialog, or says "already saved"): the bike shows a standard
        // Wi-Fi code; the camera saves it as a normal network, and pairing carries on once the phone joins
        // (Apex stays off its own bike Wi-Fi join meanwhile, so the phone's own join is what's seen)
        MainState.publish(Protocol.encode("J", name, pass))
        MainWifi.afterSave = { SelfAdb.startPairing(applicationContext) }
        handler.postDelayed({ // skipped: back on Apex's own join, code off the bike
            if (MainWifi.afterSave != null) { MainWifi.afterSave = null; MainState.publish("j"); MainWifi.hold(false) }
        }, 120_000)
        Toast.makeText(this, "Scan the code on the bike screen with this phone's camera and tap Join.", Toast.LENGTH_LONG).show()
    }

    private fun startLink() {
        if (!MainState.running && bluetoothReady("main")) {
            startForegroundService(Intent(this, MainLinkService::class.java))
        }
    }

    private fun confirmForget(id: String, name: String) {
        android.app.AlertDialog.Builder(this, dialogTheme)
            .setTitle("Forget $name?")
            .setMessage("It will disconnect and won't reconnect. To use it again, scan its code.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Forget") { _, _ ->
                MainState.forget?.invoke(id) ?: saved.remove(id)
                refreshUi?.invoke()
            }
            .showGlass()
    }

    private val redraw = { refreshUi?.invoke(); Unit }

    override fun onResume() {
        super.onResume()
        MainState.uiVisible = true
        MainState.listeners.add(redraw)
        MainState.refreshScan?.invoke()
        handler.post(refresher)
        checkGate()
    }

    override fun onStop() {
        super.onStop()
        gateOnce.reset() // coming back from another app asks again
    }

    /** Back from the quick-settings shade (Bluetooth, Wi-Fi or Location switched off there). */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) checkGate()
    }

    override fun onPause() {
        MainState.uiVisible = false
        MainState.listeners.remove(redraw)
        MainState.refreshScan?.invoke()
        handler.removeCallbacks(refresher)
        super.onPause()
    }
}

