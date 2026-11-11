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

private const val INK = 0xFF0A0B0D.toInt()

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

/**
 * The road scene that replaces the plain sign: a perspective road under a dusk sky, driven by
 * Google Maps' next manoeuvre. The road bends toward the turn and the bend tightens as the
 * distance counts down; lane dashes and roadside posts rush by with speed; an original rider
 * (seen from behind, cel-shaded) leans into the turn. Redraws while on screen.
 */
internal class RoadScene(ctx: Context) : View(ctx) {
    /** 0..1 share of this bike's gauge range. */
    var speed = 0f
    /** Which way the next turn goes. */
    var kind = Maneuver.Kind.NONE
    /** 0 = turn far away, 1 = at the turn. */
    var approach = 0f
    /** Pixels at the bottom covered by overlays (gauge); the rider stands above them. */
    var floor = 0f

    private val d = ctx.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = INK; style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }
    private val path = android.graphics.Path()
    private val arc = RectF()
    private var scroll = 0f
    private var bend = 0f
    private var lean = 0f
    private var last = 0L

    override fun onAttachedToWindow() {
        super.onAttachedToWindow(); last = 0L; postInvalidateOnAnimation()
    }

    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis()
        val dt = if (last == 0L) 0.016f else ((now - last) / 1000f).coerceAtMost(0.1f)
        last = now
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0 || h <= 0) return

        // ease toward the targets so everything glides
        val dir = when (kind) {
            Maneuver.Kind.LEFT, Maneuver.Kind.UTURN -> -1f
            Maneuver.Kind.RIGHT, Maneuver.Kind.ROUNDABOUT -> 1f
            else -> 0f
        }
        bend += (dir * approach - bend) * min(1f, dt * 3f)
        val leanTarget = if (speed < 0.02f) 0f // nobody leans at a standstill
            else dir * (if (approach > 0.55f) (approach - 0.55f) / 0.45f else 0f) * 22f
        lean += (leanTarget - lean) * min(1f, dt * 2.5f)
        scroll = (scroll + dt * speed * 3.2f) % 1f // stopped means the road stands still

        val horizon = h * 0.40f
        drawSky(c, w, horizon)
        p.shader = null; p.color = 0xFF14161B.toInt()
        c.drawRect(0f, horizon, w, h, p)
        // the sunset glints off the tarmac near the horizon
        p.shader = android.graphics.LinearGradient(0f, horizon, 0f, horizon + (h - horizon) * 0.5f,
            0x66F59E42, 0x00F59E42, android.graphics.Shader.TileMode.CLAMP)
        c.drawRect(0f, horizon, w, h, p)
        p.shader = null

        // road in perspective: slices from near (t=0, bottom) to far (t=1, horizon)
        val slices = 28
        fun cx(t: Float) = w / 2f + bend * w * 0.42f * t * t
        fun half(t: Float) = w * 0.46f * (1f - t * 0.93f)
        fun y(t: Float) = h - (h - horizon) * (1f - (1f - t) * (1f - t))
        for (i in 0 until slices) {
            val t0 = i / slices.toFloat(); val t1 = (i + 1) / slices.toFloat()
            path.reset()
            path.moveTo(cx(t0) - half(t0), y(t0)); path.lineTo(cx(t0) + half(t0), y(t0))
            path.lineTo(cx(t1) + half(t1), y(t1)); path.lineTo(cx(t1) - half(t1), y(t1)); path.close()
            p.color = if (i % 2 == 0) 0xFF2A2E35.toInt() else 0xFF262A30.toInt()
            c.drawPath(path, p)
            // centre dashes scroll toward the rider
            if (((t0 * 10f + scroll * 2f) % 1f) < 0.45f && t1 < 0.95f) {
                p.color = 0xFFECEEF0.toInt()
                val dw = kotlin.math.max(1.2f * d, half(t0) * 0.035f)
                path.reset()
                path.moveTo(cx(t0) - dw, y(t0)); path.lineTo(cx(t0) + dw, y(t0))
                path.lineTo(cx(t1) + dw * 0.8f, y(t1)); path.lineTo(cx(t1) - dw * 0.8f, y(t1)); path.close()
                c.drawPath(path, p)
            }
        }
        // road edges in road-sign yellow
        p.color = Palette.SIGN; p.strokeWidth = 3f * d; p.style = Paint.Style.STROKE
        for (side in intArrayOf(-1, 1)) {
            path.reset(); path.moveTo(cx(0f) + side * half(0f), y(0f))
            for (i in 1..slices) { val t = i / slices.toFloat(); path.lineTo(cx(t) + side * half(t), y(t)) }
            c.drawPath(path, p)
        }
        p.style = Paint.Style.FILL

        // roadside posts streaking past
        for (k in 0 until 6) {
            val tt = 1f - ((k / 6f) + scroll) % 1f
            for (side in intArrayOf(-1, 1)) {
                val x = cx(tt) + side * (half(tt) + 10f * d * (1.2f - tt))
                val ph = (h - horizon) * 0.16f * (1f - tt * 0.9f)
                p.color = 0xFF9AA1A9.toInt()
                c.drawRect(x - 1.6f * d, y(tt) - ph, x + 1.6f * d, y(tt), p)
                p.color = 0xFFE5484D.toInt()
                c.drawRect(x - 2.2f * d, y(tt) - ph, x + 2.2f * d, y(tt) - ph * 0.82f, p)
            }
        }

        // the turn sign at the bend, growing as the turn approaches
        if (dir != 0f) {
            val t = 0.78f - approach * 0.25f
            val s = (14f + 26f * approach) * d
            val sx = cx(t) + dir * (half(t) + s * 0.9f)
            val sy = y(t) - s * 1.6f
            p.color = INK; c.drawRect(sx - 1.5f * d, sy, sx + 1.5f * d, y(t), p)
            p.color = Palette.SIGN
            c.drawRoundRect(sx - s, sy - s * 0.7f, sx + s, sy + s * 0.7f, s * 0.2f, s * 0.2f, p)
            ink.strokeWidth = 2f * d
            c.drawRoundRect(sx - s, sy - s * 0.7f, sx + s, sy + s * 0.7f, s * 0.2f, s * 0.2f, ink)
            ink.strokeWidth = s * 0.22f
            path.reset()
            path.moveTo(sx - dir * s * 0.35f, sy - s * 0.4f); path.lineTo(sx + dir * s * 0.25f, sy)
            path.lineTo(sx - dir * s * 0.35f, sy + s * 0.4f)
            c.drawPath(path, ink)
        }

        drawRider(c, w, h)
        postInvalidateOnAnimation()
    }

    /** Dusk sky: deep indigo into magenta into orange, with a sun sliced by horizontal bands. */
    private fun drawSky(c: Canvas, w: Float, horizon: Float) {
        p.shader = android.graphics.LinearGradient(0f, 0f, 0f, horizon,
            intArrayOf(0xFF161A3A.toInt(), 0xFF5B2A6E.toInt(), 0xFFE25B7A.toInt(), 0xFFF59E42.toInt()),
            floatArrayOf(0f, 0.45f, 0.8f, 1f), android.graphics.Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, horizon, p)
        p.shader = null
        val r = w * 0.16f
        val sx = w / 2f + bend * w * 0.25f
        val sy = horizon - r * 0.45f
        c.save()
        c.clipRect(0f, 0f, w, horizon)
        // airbrushed glow around the sun
        p.shader = android.graphics.RadialGradient(sx, sy, r * 2.4f, 0x88FFB04A.toInt(), 0x00FFB04A,
            android.graphics.Shader.TileMode.CLAMP)
        c.drawCircle(sx, sy, r * 2.4f, p)
        p.shader = null
        p.color = 0xFFFFD66B.toInt()
        c.drawCircle(sx, sy, r, p)
        p.color = 0xFFE25B7A.toInt()
        var band = sy - r * 0.05f; var gap = r * 0.06f
        while (band < sy + r) { c.drawRect(sx - r, band, sx + r, band + gap, p); band += gap * 2.6f; gap *= 1.25f }
        c.restore()
        p.color = 0x99FFFFFF.toInt()
        for (i in 0 until 14) {
            val x = ((i * 137) % 100) / 100f * w
            val y = ((i * 61) % 100) / 100f * horizon * 0.5f
            c.drawCircle(x, y, (if (i % 3 == 0) 1.6f else 1f) * d, p)
        }
        // painted cloud streaks, lit from below by the sunset (hand-painted background-cel feel)
        for (i in 0 until 5) {
            val cy = horizon * (0.18f + i * 0.13f)
            val cw = w * (0.45f + (i % 3) * 0.12f)
            val cx = ((i * 0.31f + scroll * 0.02f + bend * 0.05f) % 1f) * (w + cw) - cw / 2f
            p.shader = android.graphics.LinearGradient(0f, cy - 6 * d, 0f, cy + 6 * d,
                intArrayOf(0x00FFFFFF, 0x66FFB38A, 0x00FFFFFF), null, android.graphics.Shader.TileMode.CLAMP)
            c.drawOval(cx - cw / 2f, cy - 5 * d, cx + cw / 2f, cy + 5 * d, p)
        }
        p.shader = null
        // two layers of far mountains, with a rim of sunlight on the near ridge
        for (layer in 0..1) {
            path.reset(); path.moveTo(0f, horizon)
            val peaks = 7 + layer * 3
            for (i in 0..peaks) {
                val px = i * w / peaks - bend * (10 + layer * 14) * d
                val ph = horizon * (0.05f - layer * 0.02f + ((i * 47 + layer * 29) % 10) / 10f * (0.08f - layer * 0.03f))
                path.lineTo(px, horizon - ph)
            }
            path.lineTo(w, horizon); path.close()
            p.color = if (layer == 0) 0xFF4A2A5E.toInt() else 0xFF35204A.toInt()
            c.drawPath(path, p)
            if (layer == 1) { ink.color = 0x99FF9A5A.toInt(); ink.strokeWidth = 1.2f * d; c.drawPath(path, ink); ink.color = INK }
        }
        // city skyline silhouette with a few lit windows along the horizon
        var x = -40f * d - bend * 20f * d
        var k = 0
        while (x < w) {
            val bw = (18 + (k * 37) % 26) * d
            val bh = (8 + (k * 53) % 22) * d
            p.color = 0xFF2B1B3D.toInt()
            c.drawRect(x, horizon - bh, x + bw - 2 * d, horizon, p)
            p.color = 0xCCFFD66B.toInt()
            var wy = horizon - bh + 5 * d
            while (wy < horizon - 4 * d) {
                if ((k + wy.toInt()) % 3 == 0) c.drawRect(x + 4 * d, wy, x + 7 * d, wy + 2.5f * d, p)
                wy += 7 * d
            }
            x += bw; k++
        }
    }

    /**
     * An original rider seen from behind, drawn in a late-80s/90s cel style: heavy ink lines, flat
     * colour with hard shadow bands, airbrushed highlights. Charcoal bike, black and orange leathers,
     * black helmet with an orange stripe. When leaning, the inside knee goes out with a slider puck.
     */
    private fun drawRider(c: Canvas, w: Float, h: Float) {
        val u = min(w, h) * 0.013f
        val bx = w / 2f
        val by = h - floor - 4 * u
        val side = if (lean < 0) -1f else 1f // which way we lean (inside of the turn)
        val kneeOut = (kotlin.math.abs(lean) / 22f).coerceIn(0f, 1f)

        // motion streaks on the tarmac, stronger with speed
        p.color = 0x55FFFFFF
        for (i in 0 until (speed * 14).toInt()) {
            val sx = bx + ((i * 73) % 100 - 50) / 50f * w * 0.42f
            val sy = by - ((i * 41 + scroll * 900) % 100) / 100f * h * 0.35f
            c.drawRect(sx - 0.4f * d, sy, sx + 0.4f * d, sy + (10 + speed * 40) * d, p)
        }

        c.save()
        c.rotate(lean, bx, by)
        ink.color = INK; ink.strokeWidth = 0.8f * u

        // hard cel shadow under the bike
        p.color = 0x77000000
        c.drawOval(bx - 10 * u, by - 1.5f * u, bx + 10 * u, by + 2.2f * u, p)

        // rear tyre with a hard highlight
        p.color = 0xFF0F1012.toInt()
        c.drawRoundRect(bx - 3.4f * u, by - 12 * u, bx + 3.4f * u, by, 3f * u, 3f * u, p)
        c.drawRoundRect(bx - 3.4f * u, by - 12 * u, bx + 3.4f * u, by, 3f * u, 3f * u, ink)
        p.color = 0x55FFFFFF
        c.drawRect(bx - 2.4f * u, by - 10.5f * u, bx - 1.6f * u, by - 2 * u, p)
        // tread blocks scrolling with the road
        p.color = 0xFF2A2D33.toInt()
        for (i in 0 until 4) {
            val ty = by - 11 * u + ((i / 4f + scroll * 3f) % 1f) * 10 * u
            c.drawRect(bx - 0.8f * u, ty, bx + 2.6f * u, ty + 0.7f * u, p)
        }

        // twin exhausts: chrome cylinders with a painted gleam
        for (s in intArrayOf(-1, 1)) {
            val ex = bx + s * 7.2f * u
            p.color = 0xFFB9C0C8.toInt()
            c.drawRoundRect(ex - 2.1f * u, by - 13 * u, ex + 2.1f * u, by - 6.5f * u, 1.6f * u, 1.6f * u, p)
            c.drawRoundRect(ex - 2.1f * u, by - 13 * u, ex + 2.1f * u, by - 6.5f * u, 1.6f * u, 1.6f * u, ink)
            p.color = 0xFFFFFFFF.toInt()
            c.drawRect(ex - 1.2f * u, by - 12.2f * u, ex - 0.6f * u, by - 7.4f * u, p)
            p.color = 0xFF2A2E35.toInt()
            c.drawCircle(ex, by - 9.7f * u, 0.9f * u, p)
        }

        // tail cowl: charcoal with an orange stripe and a glowing tail light
        p.color = 0xFF2E333A.toInt()
        path.reset()
        path.moveTo(bx - 8 * u, by - 13 * u); path.lineTo(bx + 8 * u, by - 13 * u)
        path.lineTo(bx + 5.5f * u, by - 19 * u); path.lineTo(bx - 5.5f * u, by - 19 * u); path.close()
        c.drawPath(path, p); c.drawPath(path, ink)
        p.color = 0xFFFF7A1A.toInt()
        c.drawRect(bx - 7.2f * u, by - 15.2f * u, bx + 7.2f * u, by - 14 * u, p)
        p.color = 0x66FF2E3E // tail-light bloom
        c.drawRoundRect(bx - 5f * u, by - 18.8f * u, bx + 5f * u, by - 15.3f * u, 2 * u, 2 * u, p)
        p.color = 0xFFFF2E3E.toInt()
        c.drawRoundRect(bx - 3.6f * u, by - 17.9f * u, bx + 3.6f * u, by - 16.2f * u, u, u, p)
        p.color = 0xFFFFC2C7.toInt()
        c.drawRect(bx - 2.6f * u, by - 17.5f * u, bx + 2.6f * u, by - 17.1f * u, p)
        // number plate on the hugger
        p.color = 0xFFF2F4F7.toInt()
        c.drawRect(bx - 2.6f * u, by - 12.6f * u, bx + 2.6f * u, by - 10.4f * u, p)
        c.drawRect(bx - 2.6f * u, by - 12.6f * u, bx + 2.6f * u, by - 10.4f * u, ink)
        p.color = INK
        for (i in 0 until 4) c.drawRect(bx - 2f * u + i * 1.1f * u, by - 12f * u, bx - 1.4f * u + i * 1.1f * u, by - 11f * u, p)

        // the inside knee out on the lean, slider puck skimming the road
        if (kneeOut > 0.15f) {
            val kx = bx + side * (7 + 6 * kneeOut) * u
            val ky = by - (13 - 4 * kneeOut) * u
            ink.strokeWidth = 3.2f * u; ink.color = 0xFF16181C.toInt()
            c.drawLine(bx + side * 4 * u, by - 19 * u, kx, ky, ink)
            ink.color = INK; ink.strokeWidth = 0.8f * u
            p.color = 0xFFF2F4F7.toInt()
            c.drawOval(kx - 1.8f * u, ky - 1.1f * u, kx + 1.8f * u, ky + 1.1f * u, p)
            c.drawOval(kx - 1.8f * u, ky - 1.1f * u, kx + 1.8f * u, ky + 1.1f * u, ink)
        }

        // leathers: black back with orange shoulder panels and a hump
        p.color = 0xFF16181C.toInt()
        path.reset()
        path.moveTo(bx - 6.5f * u, by - 19 * u); path.lineTo(bx + 6.5f * u, by - 19 * u)
        path.lineTo(bx + 6f * u, by - 29 * u); path.lineTo(bx - 6f * u, by - 29 * u); path.close()
        c.drawPath(path, p); c.drawPath(path, ink)
        p.color = 0xFFFF7A1A.toInt()
        c.drawRect(bx - 6f * u, by - 29 * u, bx - 3.5f * u, by - 24 * u, p)
        c.drawRect(bx + 3.5f * u, by - 29 * u, bx + 6f * u, by - 24 * u, p)
        p.color = 0xFF2E333A.toInt() // aero hump
        c.drawRoundRect(bx - 2.6f * u, by - 30.5f * u, bx + 2.6f * u, by - 25.5f * u, 2f * u, 2f * u, p)
        c.drawRoundRect(bx - 2.6f * u, by - 30.5f * u, bx + 2.6f * u, by - 25.5f * u, 2f * u, 2f * u, ink)
        // arms to the clip-ons
        ink.strokeWidth = 2.4f * u; ink.color = 0xFF16181C.toInt()
        c.drawLine(bx - 5.5f * u, by - 27 * u, bx - 11 * u, by - 21 * u, ink)
        c.drawLine(bx + 5.5f * u, by - 27 * u, bx + 11 * u, by - 21 * u, ink)
        ink.color = INK; ink.strokeWidth = 0.8f * u
        p.color = 0xFFFF7A1A.toInt() // gloves
        c.drawCircle(bx - 11.3f * u, by - 20.6f * u, 1.5f * u, p)
        c.drawCircle(bx + 11.3f * u, by - 20.6f * u, 1.5f * u, p)

        // helmet: black shell, orange stripe, airbrushed gloss highlight
        val hy = by - 33.5f * u
        p.color = 0xFF0F1012.toInt()
        c.drawCircle(bx, hy, 4.8f * u, p)
        p.color = 0xFFFF7A1A.toInt()
        c.drawRect(bx - 1.1f * u, hy - 4.7f * u, bx + 1.1f * u, hy + 4.7f * u, p)
        p.shader = android.graphics.RadialGradient(bx - 1.8f * u, hy - 2f * u, 3.4f * u,
            intArrayOf(0xCCFFFFFF.toInt(), 0x00FFFFFF), null, android.graphics.Shader.TileMode.CLAMP)
        c.drawCircle(bx, hy, 4.8f * u, p)
        p.shader = null
        c.drawCircle(bx, hy, 4.8f * u, ink)
        // sunset rim light along the top of the helmet and the shoulders
        ink.color = 0xCCFFB04A.toInt(); ink.strokeWidth = 0.7f * u
        arc.set(bx - 4.3f * u, hy - 4.3f * u, bx + 4.3f * u, hy + 4.3f * u)
        c.drawArc(arc, 200f, 140f, false, ink)
        c.drawLine(bx - 5.6f * u, by - 28.6f * u, bx - 3.2f * u, by - 28.6f * u, ink)
        c.drawLine(bx + 3.2f * u, by - 28.6f * u, bx + 5.6f * u, by - 28.6f * u, ink)
        // suit seams
        ink.color = 0xFF3A3F47.toInt(); ink.strokeWidth = 0.35f * u
        c.drawLine(bx, by - 25 * u, bx, by - 19.5f * u, ink)
        c.drawLine(bx - 5.8f * u, by - 22 * u, bx + 5.8f * u, by - 22 * u, ink)
        ink.color = INK
        c.restore()
    }

    /** Previous simpler rider, kept for reference while the new one beds in. */
    @Suppress("unused")
    private fun drawRiderSimple(c: Canvas, w: Float, h: Float) {
        val u = min(w, h) * 0.012f
        val bx = w / 2f
        val by = h - 4 * u
        c.save()
        c.rotate(lean, bx, by) // lean into the turn, pivoting on the tyre
        p.color = 0x66000000
        c.drawOval(bx - 9 * u, by - 1.5f * u, bx + 9 * u, by + 2f * u, p)
        ink.strokeWidth = 0.55f * u
        // rear tyre
        p.color = 0xFF111214.toInt()
        c.drawRoundRect(bx - 3 * u, by - 11 * u, bx + 3 * u, by, 2.5f * u, 2.5f * u, p)
        c.drawRoundRect(bx - 3 * u, by - 11 * u, bx + 3 * u, by, 2.5f * u, 2.5f * u, ink)
        // tail unit with a cel shadow band and a glowing tail light
        p.color = 0xFF1FA3A3.toInt()
        path.reset()
        path.moveTo(bx - 7 * u, by - 12 * u); path.lineTo(bx + 7 * u, by - 12 * u)
        path.lineTo(bx + 5 * u, by - 17 * u); path.lineTo(bx - 5 * u, by - 17 * u); path.close()
        c.drawPath(path, p); c.drawPath(path, ink)
        p.color = 0xFF0E6E6E.toInt()
        c.drawRect(bx - 6.4f * u, by - 13.6f * u, bx + 6.4f * u, by - 12.4f * u, p)
        p.color = 0xFFFF3B47.toInt()
        c.drawRoundRect(bx - 3.5f * u, by - 15.6f * u, bx + 3.5f * u, by - 14f * u, u, u, p)
        // jacket
        p.color = 0xFF23305E.toInt()
        path.reset()
        path.moveTo(bx - 6 * u, by - 17 * u); path.lineTo(bx + 6 * u, by - 17 * u)
        path.lineTo(bx + 5 * u, by - 27 * u); path.lineTo(bx - 5 * u, by - 27 * u); path.close()
        c.drawPath(path, p); c.drawPath(path, ink)
        p.color = 0xFF3A4C8A.toInt()
        c.drawRect(bx - 4.6f * u, by - 25.5f * u, bx - 3f * u, by - 18 * u, p)
        // arms to the bars
        ink.strokeWidth = 2.2f * u; ink.color = 0xFF23305E.toInt()
        c.drawLine(bx - 5 * u, by - 25 * u, bx - 10 * u, by - 20 * u, ink)
        c.drawLine(bx + 5 * u, by - 25 * u, bx + 10 * u, by - 20 * u, ink)
        ink.color = INK; ink.strokeWidth = 0.55f * u
        p.color = 0xFF111214.toInt()
        c.drawCircle(bx - 10.5f * u, by - 19.6f * u, 1.3f * u, p)
        c.drawCircle(bx + 10.5f * u, by - 19.6f * u, 1.3f * u, p)
        // helmet: white shell, yellow stripe, cel shadow on one side
        p.color = 0xFFF2F4F7.toInt()
        c.drawCircle(bx, by - 30.5f * u, 4.4f * u, p)
        c.drawCircle(bx, by - 30.5f * u, 4.4f * u, ink)
        p.color = Palette.SIGN
        c.drawRect(bx - 0.9f * u, by - 34.8f * u, bx + 0.9f * u, by - 26.3f * u, p)
        p.color = 0x55000000
        arc.set(bx - 4.4f * u, by - 34.9f * u, bx + 4.4f * u, by - 26.1f * u)
        c.drawArc(arc, -60f, 150f, false, p)
        c.restore()
    }
}
