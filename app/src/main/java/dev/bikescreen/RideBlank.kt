package dev.bikescreen

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView

/**
 * MAIN phone, Shizuku mode: a black, near-zero-brightness screen that keeps the phone AWAKE.
 *
 * The trouble it solves: pressing power puts the whole phone to sleep, which freezes the hidden
 * display and stops touch injection. Instead we keep the device interactive but paint it black —
 * on the OnePlus's OLED the pixels are off, so it looks and powers down like a dark screen while
 * Maps keeps running on the hidden display and your taps from the bike keep working.
 */
class RideBlankActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) // device stays interactive → input works
        window.attributes = window.attributes.apply {
            screenBrightness = 0.01f // panel as dark as allowed; black OLED pixels do the rest
        }
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK

        val hint = TextView(this).apply {
            text = "Screen off — your apps are on the bike.\nHold anywhere to wake this phone."
            setTextColor(0xFF404040.toInt()) // barely visible; fades out
            textSize = 15f
            gravity = Gravity.CENTER
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            isClickable = true
            addView(hint, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            setOnLongClickListener {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                ProjectionHost.screen(true) // also undo a bike-side black-out
                finish() // give the phone back
                true
            }
            postDelayed({ hint.visibility = View.GONE }, 6000)
        })
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) window.insetsController?.hide(WindowInsets.Type.systemBars())
    }
}
