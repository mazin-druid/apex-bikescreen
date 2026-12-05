package dev.bikescreen

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.View
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/*
 * BikeScreen's 90s-anime toolkit — an original take on the era's cel-animation language:
 * thick ink outlines, flat cel colour with hard (unblurred) shadows, radial speed lines,
 * halftone screen-tone and white impact flashes. No existing characters or artwork.
 */

internal const val INK = 0xFF0A0B0D.toInt()

/** Speed ring, ColorOS style: soft track, round-ended progress, hairline edge. Springs to each new value. */
internal class SpeedGauge(ctx: Context) : View(ctx) {
    /** Green while riding smoothly; flashes amber on a harsh moment. */
    var tone = Palette.GREEN
        set(v) { field = v; invalidate() }

    private var shown = 0f
    private var anim: ValueAnimator? = null
    private val d = ctx.resources.displayMetrics.density

    private val face = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Palette.CARD }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = INK; style = Paint.Style.STROKE }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Palette.RAISED; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = INK; style = Paint.Style.STROKE; strokeCap = Paint.Cap.BUTT
    }
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Palette.DIM; strokeCap = Paint.Cap.ROUND }
    private val box = RectF()

    fun setSpeed(kmh: Int?, maxKmh: Int) {
        val target = ((kmh ?: 0).toFloat() / maxKmh).coerceIn(0f, 1f)
        if (target == shown && anim?.isRunning != true) return
        anim?.cancel()
        anim = ValueAnimator.ofFloat(shown, target).apply {
            duration = 650
            interpolator = Motion.spring
            addUpdateListener { shown = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDraw(c: Canvas) {
        val size = min(width, height).toFloat()
        val cx = width / 2f
        val cy = height / 2f
        val stroke = size * 0.11f
        val outline = 3f * d
        val r = size / 2f - stroke / 2f - outline
        val start = 135f
        val sweep = 270f

        face.color = Palette.CARD
        c.drawCircle(cx, cy, size / 2f - outline, face)

        box.set(cx - r, cy - r, cx + r, cy + r)
        track.strokeWidth = stroke
        c.drawArc(box, start, sweep, false, track)

        // tick marks every 10 % of the range
        for (i in 0..10) {
            val a = Math.toRadians((start + sweep * i / 10f).toDouble())
            val r1 = r - stroke * 0.95f
            val r2 = r - stroke * (if (i % 5 == 0) 1.45f else 1.2f)
            tick.strokeWidth = if (i % 5 == 0) 2.5f * d else 1.5f * d
            c.drawLine(
                cx + (cos(a) * r1).toFloat(), cy + (sin(a) * r1).toFloat(),
                cx + (cos(a) * r2).toFloat(), cy + (sin(a) * r2).toFloat(), tick
            )
        }

        if (shown > 0.002f) {
            fill.color = tone
            fill.strokeWidth = stroke
            c.drawArc(box, start, sweep * shown, false, fill)
        }

        // hairline edge, so the dial holds its shape on a white card too
        ink.color = Palette.HAIRLINE
        ink.strokeWidth = d
        c.drawCircle(cx, cy, size / 2f - outline / 2f, ink)
    }
}

/** Halftone screen-tone: dot grid that grows toward one corner, like printed manga shading. */
internal class Halftone(private val dotColor: Int, private val density: Float) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = dotColor }
    override fun draw(c: Canvas) {
        val b = bounds
        val step = 9f * density
        var y = b.top.toFloat()
        var row = 0
        while (y < b.bottom) {
            var x = b.left.toFloat() + if (row % 2 == 0) 0f else step / 2
            while (x < b.right) {
                // bigger dots toward the bottom-right
                val t = ((x - b.left) / b.width() + (y - b.top) / b.height()) / 2f
                c.drawCircle(x, y, step * 0.42f * t * t, paint)
                x += step
            }
            y += step * 0.87f; row++
        }
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(cf: ColorFilter?) { paint.colorFilter = cf }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** A white impact frame: flashes over a view and fades — the classic big-moment cut. */
internal fun View.impactFlash() {
    val parent = parent as? android.view.ViewGroup ?: return
    val flash = View(context).apply { setBackgroundColor(0xFFFFFFFF.toInt()); alpha = 0f; isClickable = false }
    parent.addView(flash, android.view.ViewGroup.LayoutParams(-1, -1))
    flash.animate().alpha(0.55f).setDuration(60).withEndAction {
        flash.animate().alpha(0f).setDuration(260).withEndAction { parent.removeView(flash) }.start()
    }.start()
}
