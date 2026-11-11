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

/** Cel-shaded speed ring: flat fill, hard drop shadow, thick ink outline. Springs to each new value. */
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
        color = 0xFF2E333A.toInt(); style = Paint.Style.STROKE; strokeCap = Paint.Cap.BUTT
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.BUTT }
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = INK; style = Paint.Style.STROKE; strokeCap = Paint.Cap.BUTT
    }
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF5A616B.toInt() }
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

        // hard drop shadow under the whole dial (cel style: offset, no blur)
        face.color = INK
        c.drawCircle(cx + 3 * d, cy + 4 * d, size / 2f - outline, face)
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
            // the "cel" fill: a darker band offset inward reads as a painted shadow
            shadow.strokeWidth = stroke
            shadow.alpha = 110
            box.offset(2 * d, 3 * d)
            c.drawArc(box, start, sweep * shown, false, shadow)
            box.offset(-2 * d, -3 * d)
            fill.color = tone
            fill.strokeWidth = stroke
            c.drawArc(box, start, sweep * shown, false, fill)
        }

        // thick ink outline: the 90s animation-cel edge
        ink.strokeWidth = outline
        c.drawCircle(cx, cy, size / 2f - outline / 2f, ink)
    }
}

/**
 * Radial speed lines streaking in from the edges. Intensity 0..1 follows speed; [burst] fires a
 * one-shot impact (new turn, stop card). Lines stay in the outer ring so they never cover the
 * middle of the map or the turn instruction.
 */
internal class SpeedLines(ctx: Context) : View(ctx) {
    var color = INK
    private var intensity = 0f
    private var burstUntil = 0L
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val seeds = FloatArray(56) { (Math.random() * 360).toFloat() }
    private val lengths = FloatArray(56) { (0.15 + Math.random() * 0.25).toFloat() }
    private var lastFrame = 0L

    init { isClickable = false; isFocusable = false }

    fun setIntensity(v: Float) {
        intensity = v.coerceIn(0f, 1f)
        if (intensity > 0.05f) postInvalidateOnAnimation() else invalidate()
    }

    fun burst() {
        burstUntil = SystemClock.uptimeMillis() + 420
        postInvalidateOnAnimation()
    }

    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis()
        val bursting = now < burstUntil
        val level = if (bursting) 1f else intensity
        if (level <= 0.05f) return
        // ~30 fps is plenty for streaks and halves the work
        if (now - lastFrame < 33 && !bursting) { postInvalidateOnAnimation(); return }
        lastFrame = now

        val cx = width / 2f
        val cy = height / 2f
        val far = hypot(cx, cy)
        val count = (8 + 48 * level).toInt().coerceAtMost(seeds.size)
        paint.color = color
        for (i in 0 until count) {
            // jitter each line a little every frame so they flicker like hand-drawn streaks
            val a = Math.toRadians((seeds[i] + (Math.random() * 2 - 1) * 1.5).toDouble())
            val inner = far * (1f - lengths[i] * (0.6f + level))
            val ca = cos(a).toFloat(); val sa = sin(a).toFloat()
            paint.alpha = ((if (bursting) 200 else 90) * level).toInt()
            paint.strokeWidth = (1.5f + 4f * level) * resources.displayMetrics.density * (0.5f + (i % 3) * 0.35f)
            c.drawLine(cx + ca * inner, cy + sa * inner, cx + ca * far, cy + sa * far, paint)
        }
        postInvalidateOnAnimation()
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
