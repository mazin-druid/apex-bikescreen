package dev.bikescreen

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader.TileMode.CLAMP
import android.os.SystemClock
import android.view.View
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** The scene's light, by the clock. Colours are ARGB. */
internal enum class Daylight(
    val sky: LongArray, val ground: Long, val roadA: Long, val roadB: Long,
    val farHills: Long, val nearHills: Long, val town: Long,
    val rim: Long, // light catching the rider's edges
    val lampsOn: Boolean, val stars: Int,
) {
    DAY(longArrayOf(0xFF2A74C9, 0xFF4F9BE0, 0xFF8DC6EE, 0xFFD5ECF7), 0xFF3B5532, 0xFF50555D, 0xFF4B5058,
        0xFF8BA6BF, 0xFF6A88A3, 0xFF7088A0, 0xFFFFFFFF, false, 0),
    DUSK(longArrayOf(0xFF161A3A, 0xFF5B2A6E, 0xFFE25B7A, 0xFFF59E42), 0xFF15161C, 0xFF2C3037, 0xFF282C32,
        0xFF4A2A5E, 0xFF35204A, 0xFF2B1B3D, 0xFFFFB04A, true, 10),
    NIGHT(longArrayOf(0xFF03040A, 0xFF070A15, 0xFF0D1224, 0xFF161C33), 0xFF07080B, 0xFF25282E, 0xFF212429,
        0xFF0F1220, 0xFF0A0C16, 0xFF0C0F1D, 0xFFFF9A3C, true, 40);

    companion object {
        /** Debug builds: force a look for testing (am start ... --es light NIGHT). */
        var forced: Daylight? = null
        fun now(): Daylight = forced ?: when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
            in 7..16 -> DAY
            5, 6, 17, 18, 19 -> DUSK
            else -> NIGHT
        }
    }
}

private fun Long.c() = toInt()

/**
 * The road scene behind the turn text: a perspective road driven by Google Maps' next manoeuvre,
 * shot like a late-80s anime chase scene. A low camera sits close behind an original rider; it
 * pushes in as you speed up and rolls into the turn as it gets close (capped and eased, never a
 * snap). Ink speed lines rush to the vanishing point; streetlights fly past; day, sunset and night
 * follow the clock. Stopped means still: nothing scrolls at 0 km/h. The text sits in separate views
 * on top, so it never moves.
 */
internal class RoadScene(ctx: Context) : View(ctx) {
    /** 0..1 share of this bike's gauge range. */
    var speed = 0f
    /** Which way the next turn goes. */
    var kind = Maneuver.Kind.NONE
    /** 0 = turn far away, 1 = at the turn. */
    var approach = 0f
    /** Pixels at the bottom covered by overlays (gauge); the bike stands above them. */
    var floor = 0f
    /** A real lean angle (degrees, left negative) when we have one; otherwise it's animated from the turns. */
    var measuredLean: Float? = null

    private val d = ctx.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = INK; style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }
    private val path = Path()
    private val box = RectF()
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    /** Paints only onto pixels already drawn in the layer (the bike): glare and tyre streaks. */
    private val atop = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_ATOP)
    }
    private val mesh = FloatArray((MESH_X + 1) * (MESH_Y + 1) * 2)
    private fun smooth(a: Float, b: Float, x: Float) = ((x - a) / (b - a)).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
    private var scroll = 0f
    private var ride = 0f
    private var parked = 0f // 0 riding … 1 stopped with a foot down
    private var bend = 0f
    private var lean = 0f
    private var cam = 0f
    private var last = 0L
    private var light = Daylight.DUSK
    private var lightAt = 0L

    /** Hidden (e.g. under the live map) it stops drawing; shown again, it picks up where it was. */
    override fun onVisibilityChanged(changed: View, visibility: Int) {
        super.onVisibilityChanged(changed, visibility)
        if (visibility == VISIBLE) { last = 0L; postInvalidateOnAnimation() }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow(); last = 0L; lightAt = 0L; postInvalidateOnAnimation()
    }

    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis()
        val dt = if (last == 0L) 0.016f else ((now - last) / 1000f).coerceAtMost(0.1f)
        last = now
        if (now - lightAt > 30_000 || lightAt == 0L) { light = Daylight.now(); lightAt = now }
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0 || h <= 0) return

        // ---- camera: everything eases toward its target ----
        val dir = when (kind) {
            Maneuver.Kind.LEFT, Maneuver.Kind.UTURN -> -1f
            Maneuver.Kind.RIGHT, Maneuver.Kind.ROUNDABOUT -> 1f
            else -> 0f
        }
        val moving = speed >= 0.02f
        val turnIn = if (approach > 0.5f) (approach - 0.5f) / 0.5f else 0f // the last half of the approach
        // a measured lean bends the road the way you're leaning; otherwise the next turn does
        val bendTarget = measuredLean?.let { (it / 45f).coerceIn(-1f, 1f) } ?: (dir * approach)
        bend += (bendTarget - bend) * min(1f, dt * 3f)
        val leanTarget = measuredLean?.coerceIn(-60f, 60f)
            ?: if (moving) dir * turnIn * MAX_LEAN else 0f // nobody leans at a standstill
        lean += (leanTarget - lean) * min(1f, dt * 2.2f)
        // camera height: 0 = high and wide behind the bike, 1 = down just behind the helmet.
        // it comes down as speed builds (fully down at 70% of this bike's gauge), slowly, like a crane
        val camTarget = (speed / 0.7f).coerceIn(0f, 1f)
        cam += (camTarget - cam) * min(1f, dt * 1.2f)
        scroll = (scroll + dt * speed * 3.2f) % 1f
        if (moving) ride += dt // drives the suspension bob and engine shake; frozen when stopped
        // stopped and upright → the rider puts a foot down (when that painted pose exists)
        val parkTarget = if (!moving && abs(lean) < 6f) 1f else 0f
        parked += (parkTarget - parked) * min(1f, dt * 4f)

        val horizon = h * 0.36f
        val s = min(w * 0.0034f, h * 0.0026f) // bike scale: small in a big world, so the camera has room to push in
        val by = h - floor - 2 * d
        val leanShare = (lean / MAX_LEAN).coerceIn(-1f, 1f)

        // The bike and the road get separate cameras so the horizon (the road ahead) never leaves:
        // - as speed builds the camera closes in: the bike grows, always WHOLE (standing on its tyre
        //   just above the gauge, never cropped), with the road ahead over the rider's helmet;
        // - leaning, we look over the inside shoulder: the bike slides to the outside of the frame
        //   and the road pans so the corner opens up on the inside.
        val k = 1f + cam * 0.9f                                  // bike size
        val bikeH = SPRITE_UNITS * s * k
        val contactY = by
        val helmetTop = contactY - bikeH
        val roll = (-lean * ROLL).coerceIn(-MAX_ROLL, MAX_ROLL)
        // lean right → the rider's body sits on the left and the corner opens on the right. A leaning
        // bike's body is well to the side of its tyre, so place the tyre such that the BODY lands there
        val bodyX = w / 2f - leanShare * w * 0.18f
        val bx = bodyX - sin(Math.toRadians((lean + roll).toDouble())).toFloat() * bikeH * 0.5f
        // roll about the middle of the part of the bike that's on screen, so the bike stays where
        // it's put instead of swinging across the frame
        val pivotY = helmetTop + (min(contactY, h) - helmetTop) / 2f

        c.drawColor(light.ground.c())
        c.save()
        // the road rolls about the rider (horizon tilts against the lean), pans toward the corner,
        // and pushes toward the vanishing point a little with speed
        c.translate(bodyX, pivotY); c.rotate(roll); c.translate(-bodyX, -pivotY)
        c.translate(-leanShare * w * 0.10f, 0f)
        val push = 1f + cam * 0.12f
        c.scale(push, push, w / 2f, horizon)

        drawSky(c, w, horizon)
        p.color = light.ground.c()
        c.drawRect(-w, horizon, 2 * w, h * 2.5f, p)
        if (light == Daylight.DUSK) { // the sunset glints off the tarmac
            p.shader = LinearGradient(0f, horizon, 0f, horizon + (h - horizon) * 0.5f, 0x66F59E42, 0x00F59E42, CLAMP)
            c.drawRect(-w, horizon, 2 * w, h, p); p.shader = null
        }

        // road in perspective: t=0 at the bottom edge, 1 at the horizon; negative t runs off-screen
        // so the road still fills the frame when the camera rolls
        val slices = 28
        fun cx(t: Float) = w / 2f + bend * w * 0.42f * t * t
        fun half(t: Float) = w * 0.80f * (1f - t * 0.96f) // a wide road that runs off both edges up close
        fun y(t: Float) = h - (h - horizon) * (1f - (1f - t) * (1f - t))
        /** A strip of road between depths [ta]..[tb], centred [at] (share of the half-width) and [wide] wide. */
        fun strip(ta: Float, tb: Float, at: Float, wide: (Float) -> Float) {
            val a = ta.coerceAtMost(1f); val b = tb.coerceAtMost(1f)
            if (b <= a) return
            path.reset()
            path.moveTo(cx(a) + at * half(a) - wide(a), y(a)); path.lineTo(cx(a) + at * half(a) + wide(a), y(a))
            path.lineTo(cx(b) + at * half(b) + wide(b), y(b)); path.lineTo(cx(b) + at * half(b) - wide(b), y(b)); path.close()
            c.drawPath(path, p)
        }
        p.color = light.roadA.c()
        for (i in -10 until slices) strip(i / slices.toFloat(), (i + 1) / slices.toFloat(), 0f, ::half)
        // everything painted on the road slides toward you continuously (never in slice-sized steps)
        val phase = (scroll * 2f) % 1f
        for (k in -4..10) {
            val ta = (k - phase) / 10f
            p.color = light.roadB.c()
            strip(ta, ta + 0.05f, 0f, ::half) // tarmac bands
            p.color = 0xFFECEEF0.toInt()
            val dash = { t: Float -> kotlin.math.max(1f * d, half(t) * 0.022f) }
            if (ta < 0.93f) {
                strip(ta, ta + 0.045f, 0f, dash)      // centre line
                strip(ta, ta + 0.045f, -0.5f, dash)   // lane lines
                strip(ta, ta + 0.045f, 0.5f, dash)
            }
        }
        p.color = Palette.SIGN; p.strokeWidth = 3f * d; p.style = Paint.Style.STROKE
        for (side in intArrayOf(-1, 1)) {
            path.reset(); path.moveTo(cx(-0.35f) + side * half(-0.35f), y(-0.35f))
            for (i in -9..slices) { val t = i / slices.toFloat(); path.lineTo(cx(t) + side * half(t), y(t)) }
            c.drawPath(path, p)
        }
        p.style = Paint.Style.FILL

        drawLamps(c, h, horizon, ::cx, ::half, ::y)

        // the turn sign at the bend, growing as the turn approaches
        if (dir != 0f) {
            val t = 0.78f - approach * 0.25f
            val sz = (14f + 26f * approach) * d
            val sx = cx(t) + dir * (half(t) + sz * 0.9f)
            val sy = y(t) - sz * 1.6f
            p.color = INK; c.drawRect(sx - 1.5f * d, sy, sx + 1.5f * d, y(t), p)
            p.color = Palette.SIGN
            c.drawRoundRect(sx - sz, sy - sz * 0.7f, sx + sz, sy + sz * 0.7f, sz * 0.2f, sz * 0.2f, p)
            ink.strokeWidth = 2f * d
            c.drawRoundRect(sx - sz, sy - sz * 0.7f, sx + sz, sy + sz * 0.7f, sz * 0.2f, sz * 0.2f, ink)
            ink.strokeWidth = sz * 0.22f
            path.reset()
            path.moveTo(sx - dir * sz * 0.35f, sy - sz * 0.4f); path.lineTo(sx + dir * sz * 0.25f, sy)
            path.lineTo(sx - dir * sz * 0.35f, sy + sz * 0.4f)
            c.drawPath(path, ink)
        }

        drawSpeedLines(c, w, h, cx(1f), horizon, now)
        c.restore()

        // the bike, on the same roll as the road so it sits on it; ground shadow stays flat
        val sk = s * k
        c.save()
        c.translate(bodyX, pivotY); c.rotate(roll); c.translate(-bodyX, -pivotY)
        p.color = if (light == Daylight.DAY) 0x88000000.toInt() else 0x66000000
        c.drawOval(bx - 30 * sk + lean * 0.6f * sk, contactY - 3 * sk, bx + 30 * sk + lean * 0.6f * sk, contactY + 4 * sk, p)
        drawBike(c, bx, contactY, sk)
        c.restore()
        postInvalidateDelayed(1000L / FPS) // anime cadence: 24 drawings a second
    }

    // ---------------------------------------------------------------- sky

    private fun drawSky(c: Canvas, w: Float, horizon: Float) {
        val L = light
        p.shader = LinearGradient(0f, 0f, 0f, horizon, L.sky.map { it.c() }.toIntArray(),
            floatArrayOf(0f, 0.45f, 0.8f, 1f), CLAMP)
        c.drawRect(-w, -horizon * 2, 2 * w, horizon, p)
        p.shader = null

        c.save(); c.clipRect(-w, -horizon * 2, 2 * w, horizon)
        when (L) {
            Daylight.DAY -> { // high white sun with a soft halo
                val sx = w * 0.74f; val sy = horizon * 0.28f; val r = w * 0.06f
                p.shader = RadialGradient(sx, sy, r * 4, 0x99FFFBE6.toInt(), 0x00FFFBE6, CLAMP)
                c.drawCircle(sx, sy, r * 4, p); p.shader = null
                p.color = 0xFFFFFBEA.toInt(); c.drawCircle(sx, sy, r, p)
            }
            Daylight.DUSK -> { // big banded sun on the horizon
                val r = w * 0.16f; val sx = w / 2f + bend * w * 0.25f; val sy = horizon - r * 0.45f
                p.shader = RadialGradient(sx, sy, r * 2.4f, 0x88FFB04A.toInt(), 0x00FFB04A, CLAMP)
                c.drawCircle(sx, sy, r * 2.4f, p); p.shader = null
                p.color = 0xFFFFD66B.toInt(); c.drawCircle(sx, sy, r, p)
                p.color = 0xFFE25B7A.toInt()
                var band = sy - r * 0.05f; var gap = r * 0.06f
                while (band < sy + r) { c.drawRect(sx - r, band, sx + r, band + gap, p); band += gap * 2.6f; gap *= 1.25f }
            }
            Daylight.NIGHT -> { // pale moon with a cold glow and a few craters
                val sx = w * 0.78f; val sy = horizon * 0.26f; val r = w * 0.045f
                p.shader = RadialGradient(sx, sy, r * 5, 0x55A8C4FF, 0x00A8C4FF, CLAMP)
                c.drawCircle(sx, sy, r * 5, p); p.shader = null
                p.color = 0xFFE9EEF8.toInt(); c.drawCircle(sx, sy, r, p)
                p.color = 0xFFC9D1E0.toInt()
                c.drawCircle(sx - r * 0.3f, sy - r * 0.2f, r * 0.22f, p)
                c.drawCircle(sx + r * 0.35f, sy + r * 0.3f, r * 0.15f, p)
            }
        }
        c.restore()

        p.color = 0x99FFFFFF.toInt()
        for (i in 0 until L.stars) {
            val x = ((i * 137 + i * i * 7) % 100) / 100f * w
            val y = ((i * 61 + i * 13) % 100) / 100f * horizon * 0.6f
            c.drawCircle(x, y, (if (i % 4 == 0) 1.6f else 0.9f) * d, p)
        }
        // painted cloud streaks
        val cloud = when (L) { Daylight.DAY -> 0xAAFFFFFF.toInt(); Daylight.DUSK -> 0x66FFB38A; Daylight.NIGHT -> 0x22A0B4E0 }
        for (i in 0 until 5) {
            val cy = horizon * (0.16f + i * 0.13f)
            val cw = w * (0.45f + (i % 3) * 0.12f)
            val cx = ((i * 0.31f + scroll * 0.02f + bend * 0.05f) % 1f) * (w + cw) - cw / 2f
            p.shader = LinearGradient(0f, cy - 6 * d, 0f, cy + 6 * d, intArrayOf(cloud and 0xFFFFFF, cloud, cloud and 0xFFFFFF), null, CLAMP)
            c.drawOval(cx - cw / 2f, cy - 5 * d, cx + cw / 2f, cy + 5 * d, p)
        }
        p.shader = null
        // two layers of far hills
        for (layer in 0..1) {
            path.reset(); path.moveTo(-w, horizon)
            val peaks = 7 + layer * 3
            for (i in -3..peaks + 3) {
                val px = i * w / peaks - bend * (10 + layer * 14) * d
                val ph = horizon * (0.05f - layer * 0.02f + (((i + 30) * 47 + layer * 29) % 10) / 10f * (0.08f - layer * 0.03f))
                path.lineTo(px, horizon - ph)
            }
            path.lineTo(2 * w, horizon); path.close()
            p.color = (if (layer == 0) L.farHills else L.nearHills).c()
            c.drawPath(path, p)
            if (layer == 1 && L != Daylight.DAY) {
                ink.color = (L.rim and 0x00FFFFFFL or 0x88000000L).c(); ink.strokeWidth = 1.2f * d
                c.drawPath(path, ink); ink.color = INK
            }
        }
        // town on the horizon; windows light up after dark
        var x = -w - bend * 20f * d
        var k = 0
        while (x < 2 * w) {
            val bw = (18 + (k * 37) % 26) * d
            val bh = (8 + (k * 53) % 22) * d
            p.color = L.town.c()
            c.drawRect(x, horizon - bh, x + bw - 2 * d, horizon, p)
            if (L != Daylight.DAY) {
                p.color = 0xCCFFD66B.toInt()
                var wy = horizon - bh + 5 * d
                while (wy < horizon - 4 * d) {
                    if ((k + wy.toInt()) % (if (L == Daylight.NIGHT) 2 else 3) == 0) c.drawRect(x + 4 * d, wy, x + 7 * d, wy + 2.5f * d, p)
                    wy += 7 * d
                }
            }
            x += bw; k++
        }
    }

    // ------------------------------------------------------- streetlights

    private fun drawLamps(
        c: Canvas, h: Float, horizon: Float,
        cx: (Float) -> Float, half: (Float) -> Float, y: (Float) -> Float,
    ) {
        val n = 6
        for (k in 0 until n) {
            val tt = 1f - ((k / n.toFloat()) + scroll) % 1f // far → near as the road scrolls
            if (tt < 0.04f) continue
            val near = 1f - tt * 0.92f
            for (side in intArrayOf(-1, 1)) {
                val x = cx(tt) + side * (half(tt) + 12f * d * near)
                val ph = (h - horizon) * 0.72f * near
                val top = y(tt) - ph
                val armX = x - side * ph * 0.28f
                // pole and arm
                ink.color = 0xFF3C4148.toInt(); ink.strokeWidth = 3f * d * near + 0.6f * d
                c.drawLine(x, y(tt), x, top, ink)
                c.drawLine(x, top, armX, top + ph * 0.03f, ink)
                ink.color = INK
                // lamp head
                val lw = 9f * d * near + 2 * d; val lh = 2.6f * d * near + 1 * d
                p.color = if (light.lampsOn) 0xFFFFC46B.toInt() else 0xFFB7BEC6.toInt()
                c.drawRect(armX - lw / 2, top, armX + lw / 2, top + lh, p)
                if (light.lampsOn) {
                    val gr = ph * 0.11f + 4 * d
                    p.shader = RadialGradient(armX, top, gr, 0x88FF9A3C.toInt(), 0x00FF9A3C, CLAMP)
                    c.drawCircle(armX, top, gr, p); p.shader = null
                    // pool of sodium light on the tarmac below
                    p.color = if (light == Daylight.NIGHT) 0x22FF9A3C else 0x14FF9A3C
                    val pr = ph * 0.22f // sized by the lamp, not the (now very wide) road
                    c.drawOval(armX - pr, y(tt) - pr * 0.18f, armX + pr, y(tt) + pr * 0.18f, p)
                }
            }
        }
    }

    // -------------------------------------------------------- speed lines

    /** Manga focus lines rushing to the vanishing point; more and longer the faster you go. */
    private fun drawSpeedLines(c: Canvas, w: Float, h: Float, vx: Float, vy: Float, now: Long) {
        val count = ((speed - 0.05f) * 60).toInt()
        if (count <= 0) return
        var seed = (now / 70).toInt() * 1103515245 + 12345 // reshuffle every few frames, like hand-drawn cels
        fun rnd(): Float { seed = seed * 1103515245 + 12345; return ((seed ushr 8) and 0xFFFF) / 65535f }
        ink.color = if (light == Daylight.NIGHT) 0x40FFFFFF else 0x77000000
        val reach = w + h
        for (i in 0 until count) {
            val a = Math.toRadians((-20.0 + rnd() * 220.0)) // the lower fan and the sides
            val r0 = reach * (0.32f + rnd() * 0.15f)
            val r1 = r0 + reach * (0.15f + speed * 0.4f) * (0.5f + rnd())
            ink.strokeWidth = (0.8f + rnd() * 2.2f) * d
            c.drawLine(vx + cos(a).toFloat() * r0, vy + sin(a).toFloat() * r0,
                vx + cos(a).toFloat() * r1, vy + sin(a).toFloat() * r1, ink)
        }
        ink.color = INK
    }

    // -------------------------------------------------------------- bike

    /**
     * The hand-painted bike: pick the painted frame nearest the lean (frames are 15° apart), then
     * tilt the last few degrees so the lean still moves smoothly between frames. After dark the
     * tail light throws a red glow.
     */
    private fun drawBike(c: Canvas, bx: Float, by: Float, s: Float) {
        val set = sprites(context)
        val n = set.frames.size
        val step = 90f / (n - 1) // frames span 45° left .. 45° right, evenly
        val f = ((lean + 45f) / step).coerceIn(0f, n - 1f)
        val i0 = f.toInt().coerceAtMost(n - 2); val t = f - i0
        // across the middle of each gap, dissolve into the next painted frame instead of popping
        val mix = ((t - 0.3f) / 0.4f).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
        // fixed order (i0 under, i0+1 over) so the fade is continuous: the top frame fades in, then
        // the one underneath fades out; the bike stays solid throughout
        val underAlpha = if (mix < 0.5f) 1f else (1f - mix) * 2f
        val front = if (mix < 0.5f) i0 else i0 + 1 // whose tail light glows
        // riding cycle: one painted frame per tick at 24 fps while moving; the first frame when stopped
        fun cyc(k: Int) = set.frames[k].let { it[if (speed >= 0.02f) (ride * FPS).toInt() % it.size else 0] }
        val b = cyc(i0)
        val hgt = SPRITE_UNITS * s; val wid = hgt * b.width / b.height
        // riding, not parked: the suspension breathes, the engine buzzes, the bars weave a touch.
        // all three scale with speed and are exactly zero at a standstill
        val sp = if (speed >= 0.02f) speed else 0f
        val bob = (sin(ride * 9.0) * (0.5 + sp * 1.2) + sin(ride * 23.0) * 0.25 * sp).toFloat() * s
        val buzz = (sin(ride * 71.0) * 0.35 * sp).toFloat() * s
        val weave = (sin(ride * 2.3) * 0.8 * sp).toFloat()
        c.save()
        c.translate(bx + buzz, by - abs(bob)); c.rotate(weave)
        box.set(-wid / 2, -hgt, wid / 2, 0f)
        val amp = sp * 1.6f * s // how far the leathers flap
        // each frame is tilted by whatever its painted lean is short of the real lean; at speed it's
        // drawn through a mesh whose back-and-shoulders band ripples (helmet and bike stay rigid)
        fun frame(k: Int, alpha: Int) {
            c.save(); c.rotate(lean - (k * step - 45f))
            bmpPaint.alpha = alpha
            if (amp > 0.3f) {
                var idx = 0
                for (yy in 0..MESH_Y) {
                    val v = yy / MESH_Y.toFloat()
                    val band = smooth(0.14f, 0.24f, v) * (1f - smooth(0.48f, 0.66f, v))
                    for (xx in 0..MESH_X) {
                        val u = xx / MESH_X.toFloat()
                        val edge = 0.4f + 1.2f * abs(u - 0.5f) // the suit's edges flap more than the spine
                        val wave = sin(ride * 20.0 - v * 14.0 + u * 3.0).toFloat() // ripples run down the back
                        mesh[idx++] = box.left + u * wid + wave * amp * band * edge
                        mesh[idx++] = box.top + v * hgt + cos(ride * 17.0 + u * 5.0).toFloat() * amp * 0.4f * band * edge
                    }
                }
                c.drawBitmapMesh(cyc(k), MESH_X, MESH_Y, mesh, 0, null, 0, bmpPaint)
            } else c.drawBitmap(cyc(k), null, box, bmpPaint)
            c.restore()
        }
        val fx = sp > 0.05f // speed effects on; drawn into a layer so they only touch the bike's pixels
        val layer = if (fx) c.saveLayer(-wid, -hgt * 1.3f, wid, hgt * 0.3f, null) else -1
        val foot = set.stop?.takeIf { parked > 0.02f }
        val ridingAlpha = if (foot != null) 1f - parked else 1f
        if (underAlpha > 0.02f && ridingAlpha > 0.02f) frame(i0, (underAlpha * ridingAlpha * 255).toInt())
        if (mix > 0.02f && ridingAlpha > 0.02f) frame(i0 + 1, (mix * ridingAlpha * 255).toInt())
        if (foot != null) { // the foot-down pose dissolves in as the bike stops
            val fw = hgt * foot.width / foot.height
            c.save(); c.rotate(lean)
            bmpPaint.alpha = (parked * 255).toInt()
            c.drawBitmap(foot, null, RectF(-fw / 2, -hgt, fw / 2, 0f), bmpPaint)
            c.restore()
        }
        bmpPaint.alpha = 255
        if (fx) {
            // glare sweeping over the bike: each passing streetlight after dark, a slow sun glint by day
            val sweep = if (light == Daylight.DAY) (ride * 0.35f) % 1.8f else ((scroll * 6f) % 1f) * 1.4f
            val gy = -hgt + sweep * hgt * 1.2f
            val glare = if (light == Daylight.DAY) 0xFFFFFF or ((0x70 * sp).toInt().coerceAtMost(0x70) shl 24)
                else 0xFFD9A0 or ((0xA0 * sp).toInt().coerceAtMost(0xA0) shl 24)
            atop.shader = LinearGradient(-wid * 0.2f, gy - hgt * 0.12f, wid * 0.2f, gy + hgt * 0.12f,
                intArrayOf(glare and 0xFFFFFF, glare, glare and 0xFFFFFF), null, CLAMP)
            c.drawRect(-wid, -hgt * 1.3f, wid, hgt * 0.3f, atop)
            atop.shader = null
            // the rear tyre spinning: tread streaks running up it, reshuffled each drawing like a blur
            c.save(); c.rotate(lean)
            var seed = (ride * FPS).toInt() * 1103515245 + 7
            fun rnd(): Float { seed = seed * 1103515245 + 12345; return ((seed ushr 8) and 0xFFFF) / 65535f }
            val tyreH = hgt * 0.40f; val tyreW = hgt * 0.16f
            atop.color = 0xFFFFFF or ((0x66 * sp).toInt().coerceAtMost(0x66) shl 24)
            atop.strokeWidth = 1.3f * d
            repeat(6) {
                val yy = -tyreH * (0.1f + rnd() * 0.85f); val half = tyreW * (0.25f + rnd() * 0.2f)
                c.drawLine(-half, yy, half, yy, atop)
            }
            c.restore()
            c.restoreToCount(layer)
            // wind streaming past the rider's sides
            ink.color = 0xFFFFFF or ((0x55 * sp).toInt().coerceAtMost(0x55) shl 24); ink.strokeWidth = 1.2f * d
            repeat((sp * 10).toInt()) {
                val side = if (it % 2 == 0) -1f else 1f
                val x = side * wid * (0.30f + rnd() * 0.16f)
                val y0 = -hgt * (0.95f - rnd() * 0.5f)
                c.drawLine(x, y0, x + side * wid * 0.03f, y0 + hgt * (0.12f + sp * 0.25f), ink)
            }
            ink.color = INK
        }
        c.rotate(lean - (front * step - 45f))
        if (light != Daylight.DAY) set.tailLights[front]?.let { (fx, fy) ->
            val x = box.left + fx * wid; val y = box.top + fy * hgt; val r = 30 * s
            p.shader = RadialGradient(x, y, r, 0x88FF2B3A.toInt(), 0x00FF2B3A, CLAMP)
            c.drawCircle(x, y, r, p); p.shader = null
        }
        c.restore()
    }

    /**
     * Painted frames as [lean][cycle]: lean columns run 45° left → 45° right, and each lean has a
     * riding cycle (wheel turning, suspension, fabric) played at [FPS] while moving.
     */
    /** [stop] is the optional foot-down pose (bike_<style>stop_0_0.png, cut from its own sheet). */
    private class Sprites(val frames: List<List<Bitmap>>, val tailLights: List<Pair<Float, Float>?>, val stop: Bitmap?)

    companion object {
        /** Anime cadence: the whole scene (rider and backdrop) draws at this rate. */
        const val FPS = 24
        private var cached: Sprites? = null

        /**
         * Loaded once per process. Files are drawable-nodpi/bike_sport_<lean>_<cycle>.png, as made by
         * tools/cut-bike-sprites.ps1; any number of leans and cycle frames is picked up.
         */
        @android.annotation.SuppressLint("DiscouragedApi") // names are discovered, not known at build time
        private fun sprites(ctx: Context): Sprites = cached ?: run {
            fun id(lean: Int, cyc: Int) = ctx.resources.getIdentifier("bike_sport_${lean}_$cyc", "drawable", ctx.packageName)
            val frames = generateSequence(0) { it + 1 }.takeWhile { id(it, 0) != 0 }.map { lean ->
                generateSequence(0) { it + 1 }.takeWhile { id(lean, it) != 0 }
                    .map { BitmapFactory.decodeResource(ctx.resources, id(lean, it)) }.toList()
            }.toList()
            val stopId = ctx.resources.getIdentifier("bike_sportstop_0_0", "drawable", ctx.packageName)
            val stop = if (stopId != 0) BitmapFactory.decodeResource(ctx.resources, stopId) else null
            Sprites(frames, frames.map { tailLight(it[0]) }, stop).also { cached = it }
        }

        /** Centre of the bright red tail light, as a 0..1 position in the frame; null if none. */
        private fun tailLight(b: Bitmap): Pair<Float, Float>? {
            val w = b.width; val px = IntArray(w * b.height)
            b.getPixels(px, 0, w, 0, 0, w, b.height)
            var sx = 0L; var sy = 0L; var n = 0
            for (k in px.indices) {
                val c = px[k]
                if ((c ushr 24) > 200 && (c shr 16 and 255) > 190 && (c shr 8 and 255) < 70 && (c and 255) < 80) {
                    sx += k % w; sy += k / w; n++
                }
            }
            return if (n < 20) null else (sx.toFloat() / n / w) to (sy.toFloat() / n / b.height)
        }

        /** Cinematic: the bike leans up to this many degrees… */
        const val MAX_LEAN = 34f
        /** …and the camera rolls this share of it the other way (≈15° of horizon tilt). */
        const val ROLL = 0.45f
        /** Never tilt the horizon past this, whatever the lean. */
        const val MAX_ROLL = 18f
        /** Painted bike height in scene units (times the scene scale = pixels). */
        const val SPRITE_UNITS = 132f
        /** Mesh used to ripple the leathers at speed. */
        const val MESH_X = 6
        const val MESH_Y = 12
    }
}
