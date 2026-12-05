package dev.bikescreen

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView

/**
 * MAIN phone, riding mode: a black touch-catcher on the phone's own screen.
 *
 * - Keeps pocket touches from opening anything on the phone while you ride.
 * - **Hold anywhere for 5 seconds** to take the phone back: the screen wakes, riding-dark ends,
 *   and the bike is told (its moon button stops glowing).
 * - When the bike lights the phone up itself, this screen closes on its own.
 */
@android.annotation.SuppressLint("NewApi") // main phone only, and the main role needs Android 12+ (see showPicker)
class RideBlankActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val holdMs = 5_000L
    private var holdStart = 0L
    private lateinit var ring: HoldRing
    private lateinit var hint: TextView

    /** Fills the ring while the finger is down; wakes the phone when it completes. */
    private val holdTick = object : Runnable {
        override fun run() {
            val p = ((System.currentTimeMillis() - holdStart).toFloat() / holdMs).coerceIn(0f, 1f)
            ring.progress = p
            if (p >= 1f) wake() else main.postDelayed(this, 16)
        }
    }

    /** Opened by the helper for riding mode: close when riding-dark ends from the bike. */
    private val watch = object : Runnable {
        override fun run() {
            if (!ProjectionHost.isDark) { finish(); return }
            main.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) // device stays interactive → input works
        window.attributes = window.attributes.apply { screenBrightness = 0.01f }
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK

        ring = HoldRing(this).apply { alpha = 0f }
        hint = TextView(this).apply {
            text = "Riding — your apps are on the bike.\nTo use this phone: hold a volume button for 3 seconds, or press power twice."
            // bold, white and big: the panel sits at minimum brightness, so faint grey was unreadable
            setTextColor(Color.WHITE)
            textSize = 20f
            typeface = android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD)
            setLineSpacing(0f, 1.15f)
            gravity = Gravity.CENTER
            setPadding(dpx(28), 0, dpx(28), 0)
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(ring, FrameLayout.LayoutParams(dpx(140), dpx(140), Gravity.CENTER))
            addView(hint, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM).apply {
                bottomMargin = dpx(120)
            })
            setOnTouchListener { _, e -> onHold(e); true }
        })
        main.postDelayed({ hint.animate().alpha(0f).setDuration(600).start() }, 6000)
        main.postDelayed(watch, 1500) // every cover follows riding-dark, so the moon can always close it
    }

    private fun onHold(e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                holdStart = System.currentTimeMillis()
                ring.progress = 0f
                ring.animate().alpha(1f).setDuration(150).start()
                hint.alpha = 1f
                main.post(holdTick)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                main.removeCallbacks(holdTick) // let go early: stay in riding mode
                ring.animate().alpha(0f).setDuration(200).start()
            }
        }
    }

    /**
     * With the panel powered off the touch layer is off too, so touches can't reach us — but the
     * buttons still work. Hold a volume button for 3 s to take the phone back. A short press still
     * changes the volume as normal; held repeats are swallowed so the volume doesn't run away.
     */
    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean {
        if (keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP) {
            if (event.eventTime - event.downTime >= 3_000) { wake(); return true }
            if (event.repeatCount > 0) return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun wake() {
        main.removeCallbacks(holdTick)
        main.removeCallbacks(watch)
        window.decorView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        ProjectionHost.screen(true) // screen back on, riding-dark off, bike is told
        finish()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) window.insetsController?.hide(WindowInsets.Type.systemBars())
    }

    private fun dpx(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** A thin road-yellow ring that fills over the 5-second hold. */
    private class HoldRing(ctx: Context) : View(ctx) {
        var progress = 0f
            set(v) { field = v; invalidate() }
        private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; color = 0xFF222222.toInt()
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; color = Palette.SIGN; strokeCap = Paint.Cap.ROUND
        }
        private val box = RectF()

        override fun onDraw(c: Canvas) {
            val w = width * 0.06f
            track.strokeWidth = w; fill.strokeWidth = w
            box.set(w, w, width - w, height - w)
            c.drawArc(box, 0f, 360f, false, track)
            c.drawArc(box, -90f, 360f * progress, false, fill)
        }
    }
}
