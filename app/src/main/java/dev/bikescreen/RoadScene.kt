package dev.bikescreen

import android.content.Context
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
    private var scroll = 0f
    private var bend = 0f
    private var lean = 0f
    private var zoom = 1.05f
    private var last = 0L
    private var light = Daylight.DUSK
    private var lightAt = 0L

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
        val zoomTarget = 1.05f + speed * 0.30f + (abs(lean) / MAX_LEAN).coerceAtMost(1f) * 0.10f
        zoom += (zoomTarget - zoom) * min(1f, dt * 1.4f) // a slow push, like a dolly
        scroll = (scroll + dt * speed * 3.2f) % 1f

        val horizon = h * 0.40f
        val s = min(w * 0.0054f, h * 0.0040f) // rider scale: px per unit (rider is ~125 units tall)
        val bx = w / 2f
        val by = h - floor - 2 * d
        val pivotY = by - 30 * s // low pivot: the bike stays in frame when the camera rolls

        c.drawColor(light.ground.c())
        c.save()
        // the camera rolls with the bike (horizon tilts the other way) and pushes in on the rider
        c.translate(bx, pivotY); c.rotate((-lean * ROLL).coerceIn(-MAX_ROLL, MAX_ROLL)); c.scale(zoom, zoom); c.translate(-bx, -pivotY)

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
        fun half(t: Float) = w * 0.46f * (1f - t * 0.93f)
        fun y(t: Float) = h - (h - horizon) * (1f - (1f - t) * (1f - t))
        for (i in -10 until slices) {
            val t0 = i / slices.toFloat(); val t1 = (i + 1) / slices.toFloat()
            path.reset()
            path.moveTo(cx(t0) - half(t0), y(t0)); path.lineTo(cx(t0) + half(t0), y(t0))
            path.lineTo(cx(t1) + half(t1), y(t1)); path.lineTo(cx(t1) - half(t1), y(t1)); path.close()
            p.color = (if (i % 2 == 0) light.roadA else light.roadB).c()
            c.drawPath(path, p)
            if ((((t0 + 10f) * 10f + scroll * 2f) % 1f) < 0.45f && t1 < 0.95f) { // centre dashes
                p.color = 0xFFECEEF0.toInt()
                val dw = kotlin.math.max(1.2f * d, half(t0) * 0.035f)
                path.reset()
                path.moveTo(cx(t0) - dw, y(t0)); path.lineTo(cx(t0) + dw, y(t0))
                path.lineTo(cx(t1) + dw * 0.8f, y(t1)); path.lineTo(cx(t1) - dw * 0.8f, y(t1)); path.close()
                c.drawPath(path, p)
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

        // the bike: ground shadow stays flat, everything else leans
        p.color = if (light == Daylight.DAY) 0x88000000.toInt() else 0x66000000
        c.drawOval(bx - 30 * s + lean * 0.6f * s, by - 3 * s, bx + 30 * s + lean * 0.6f * s, by + 4 * s, p)
        c.save()
        c.translate(bx, by); c.rotate(lean); c.scale(s, s)
        drawRider(c)
        c.restore()

        c.restore()
        postInvalidateOnAnimation()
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
                    val pr = half(tt) * 0.55f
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

    // -------------------------------------------------------------- rider

    /**
     * An original sport-bike rider seen from behind in a racing tuck, drawn in unit space (origin at
     * the rear tyre's contact patch, y up is negative, ~125 units tall). Each part is cel-shaded:
     * flat base, a hard shadow band on the side away from the light, an ink outline, and a rim of
     * the scene's light along its upper-left edge. Black and orange leathers, black helmet with an
     * orange stripe, charcoal bike with an under-tail LED and a side exhaust.
     */
    private fun drawRider(c: Canvas) {
        val side = if (lean < 0) -1f else 1f // inside of the turn
        val hang = (abs(lean) / MAX_LEAN).coerceIn(0f, 1f) // how far the rider hangs off
        ink.strokeWidth = 1.1f
        val leather = 0xFF1C1E23.toInt(); val leatherShade = 0xFF0F1013.toInt()
        val orange = 0xFFFF7A1A.toInt(); val orangeShade = 0xFFC2530A.toInt()

        // --- front of the bike, mostly hidden: clip-ons, bar ends, mirrors
        for (sd in intArrayOf(-1, 1)) {
            ink.color = 0xFF2A2D33.toInt(); ink.strokeWidth = 2.4f
            c.drawLine(sd * 24f, -77f, sd * 39f, -79f, ink)
            ink.color = INK; ink.strokeWidth = 1.1f
            p.color = 0xFFB9C0C8.toInt(); c.drawCircle(sd * 40f, -79f, 1.8f, p)
            ink.color = 0xFF2A2D33.toInt(); ink.strokeWidth = 1.6f
            c.drawLine(sd * 30f, -84f, sd * 37f, -90f, ink) // mirror stalk
            ink.color = INK; ink.strokeWidth = 1.1f
            box.set(if (sd < 0) -47f else 33f, -95f, if (sd < 0) -33f else 47f, -87f)
            p.color = 0xFF1E2025.toInt(); c.drawOval(box, p)
            box.inset(1.6f, 1.6f)
            p.color = if (light == Daylight.DAY) 0xFF8FA9C4.toInt() else 0xFF3A4458.toInt(); c.drawOval(box, p)
            box.inset(-1.6f, -1.6f); c.drawOval(box, ink)
        }

        c.save()
        c.translate(side * hang * 4f, 0f) // upper body shifts to the inside of the turn

        // --- arms (behind the back, reaching forward to the bars)
        for (sd in intArrayOf(-1, 1)) {
            // limbs as rounded tubes: an ink tube, the leather inside it, a sheen along the top
            path2.reset()
            path2.moveTo(sd * 20f, -98f); path2.quadTo(sd * 30f, -97f, sd * 34f, -90f); path2.quadTo(sd * 34f, -84f, sd * 32f, -79f)
            ink.strokeWidth = 9.5f; c.drawPath(path2, ink)
            ink.color = leather; ink.strokeWidth = 7.3f; c.drawPath(path2, ink)
            ink.color = 0xFF3A3F48.toInt(); ink.strokeWidth = 1.4f
            c.save(); c.translate(-sd * 1.6f, -1.6f); c.drawPath(path2, ink); c.restore()
            ink.color = INK; ink.strokeWidth = 1.1f
            shape { addOval(sd * 34f - 3.6f, -93.5f, sd * 34f + 3.6f, -87f, Path.Direction.CW) }
            part(c, orange, orangeShade, sd * 34f + 1f) // elbow armour
            // glove on the grip
            shape { addRoundRect(if (sd < 0) -37f else 27f, -83f, if (sd < 0) -27f else 37f, -74f, 3f, 3f, Path.Direction.CW) }
            part(c, 0xFF121316.toInt(), 0xFF08090A.toInt(), if (sd < 0) 99f else 32f)
            p.color = orange
            c.drawRect(if (sd < 0) -36f else 28f, -83f, if (sd < 0) -28f else 36f, -81f, p) // knuckle guard
        }

        // --- helmet: tucked down, its lower half behind the back
        shape { addOval(-12.5f, -125f, 12.5f, -98f, Path.Direction.CW) }
        part(c, 0xFF15161A.toInt(), 0xFF09090B.toInt(), 4f, rim = true)
        c.save(); c.clipPath(path)
        p.color = orange; c.drawRect(-2.8f, -126f, 2.8f, -96f, p)
        p.color = 0xFFECEEF0.toInt()
        c.drawRect(-4.6f, -126f, -3.6f, -96f, p); c.drawRect(3.6f, -126f, 4.6f, -96f, p)
        p.shader = RadialGradient(-5f, -118f, 8f, 0xBBFFFFFF.toInt(), 0x00FFFFFF, CLAMP) // airbrushed gloss
        c.drawRect(-13f, -126f, 13f, -96f, p); p.shader = null
        c.restore()
        c.drawPath(path, ink)
        shape { moveTo(-8f, -122f); quadTo(0f, -127f, 8f, -122f); lineTo(7f, -119f); quadTo(0f, -123f, -7f, -119f); close() }
        part(c, 0xFF2A2D33.toInt(), 0xFF1A1C20.toInt(), 3f) // rear spoiler

        c.restore() // legs stay with the bike

        // --- legs: thigh out to the knee, shin down to the boot on the peg; inside knee out on a lean
        for (sd in intArrayOf(-1, 1)) {
            val out = if (sd.toFloat() == side) hang * 9f else 0f
            val kx = sd * (25f + out); val ky = -60f + out * 0.35f
            shape {
                moveTo(sd * 8f, -67f); lineTo(sd * 21f, -67f); lineTo(kx + sd * 2f, ky - 1f)
                lineTo(kx, ky + 8f); lineTo(sd * 22f, -42f); lineTo(sd * 15f, -42f)
                lineTo(sd * 17f, -52f); lineTo(sd * 12f, -58f); close()
            }
            part(c, leather, leatherShade, if (sd < 0) 99f else 18f)
            // white thigh stripe
            ink.color = 0xFFDADDE2.toInt(); ink.strokeWidth = 1.2f
            c.drawLine(sd * 14f, -66f, kx, ky - 1f, ink)
            ink.color = INK; ink.strokeWidth = 1.1f
            // knee slider puck
            shape { addRoundRect(kx - 3.2f, ky - 4f, kx + 3.2f, ky + 2.5f, 1.6f, 1.6f, Path.Direction.CW) }
            part(c, 0xFFE3E6EA.toInt(), 0xFFAEB4BB.toInt(), kx + 0.8f)
            // boot
            shape { addRoundRect(sd * (if (sd < 0) 23.5f else 14f), -46f, sd * (if (sd < 0) 14f else 23.5f), -36.5f, 2.2f, 2.2f, Path.Direction.CW) }
            part(c, 0xFF0F1012.toInt(), 0xFF070708.toInt(), 99f)
            p.color = 0xFFDADDE2.toInt()
            c.drawRect(if (sd < 0) -22f else 15.5f, -41.5f, if (sd < 0) -15.5f else 22f, -40.3f, p)
        }

        c.save()
        c.translate(side * hang * 4f, 0f)
        // --- back: shoulders to hips in a tuck, with the aero hump and stretch panels
        shape {
            // broad shoulders tapering to the waist, hips flaring onto the seat
            moveTo(-16f, -64f)
            quadTo(-19f, -69f, -15.5f, -76f)
            cubicTo(-20f, -84f, -26f, -92f, -24f, -100f)
            quadTo(0f, -108f, 24f, -100f)
            cubicTo(26f, -92f, 20f, -84f, 15.5f, -76f)
            quadTo(19f, -69f, 16f, -64f)
            quadTo(0f, -61f, -16f, -64f); close()
        }
        part(c, leather, leatherShade, 5f, rim = true)
        c.save(); c.clipPath(path)
        // orange shoulder panels and a white spine stripe
        p.color = orange
        shapeTo { moveTo(-26f, -101f); quadTo(-16f, -106f, -10f, -105f); lineTo(-13f, -92f); quadTo(-21f, -91f, -27f, -93f); close() }
        c.drawPath(path2, p)
        shapeTo { moveTo(26f, -101f); quadTo(16f, -106f, 10f, -105f); lineTo(13f, -92f); quadTo(21f, -91f, 27f, -93f); close() }
        p.color = orangeShade; c.drawPath(path2, p)
        // stretch panel on the lower back
        ink.color = 0xFF30343B.toInt(); ink.strokeWidth = 0.8f
        for (i in 0 until 4) {
            val yy = -72f - i * 3f
            path2.reset(); path2.moveTo(-11f, yy); path2.quadTo(0f, yy - 2.2f, 11f, yy); c.drawPath(path2, ink)
        }
        ink.color = 0xFF30343B.toInt(); ink.strokeWidth = 0.6f
        c.drawLine(0f, -84f, 0f, -64f, ink)
        ink.color = INK; ink.strokeWidth = 1.1f
        c.restore()
        c.drawPath(path, ink)
        // aero hump
        shape { moveTo(-8f, -90f); cubicTo(-9f, -105f, 9f, -105f, 8f, -90f); quadTo(0f, -86f, -8f, -90f); close() }
        part(c, 0xFF2A2D33.toInt(), 0xFF191B1F.toInt(), 2f, rim = true)
        c.restore()

        // --- rear tyre with tread scrolling
        shape { addRoundRect(-10f, -36f, 10f, 0f, 9f, 9f, Path.Direction.CW) }
        part(c, 0xFF15161A.toInt(), 0xFF0B0C0E.toInt(), 3f)
        c.save(); c.clipPath(path)
        p.color = 0xFF26282D.toInt()
        for (i in 0 until 6) { val ty = -36f + ((i / 6f + scroll * 4f) % 1f) * 36f; c.drawRect(-7f, ty, 7f, ty + 1.3f, p) }
        p.color = 0x44FFFFFF; c.drawRect(-7.5f, -30f, -6.3f, -6f, p) // sidewall sheen
        c.restore()
        c.drawPath(path, ink)
        // hugger
        shape { addRoundRect(-11.5f, -40f, 11.5f, -31f, 4f, 4f, Path.Direction.CW) }
        part(c, 0xFF23262C.toInt(), 0xFF16181C.toInt(), 3f)

        // --- side exhaust: we see its round outlet end-on
        shape { addRoundRect(14f, -48f, 25f, -30f, 5f, 5f, Path.Direction.CW) }
        part(c, 0xFF8A9098.toInt(), 0xFF5A6068.toInt(), 21.5f)
        p.color = 0xCCFFFFFF.toInt(); c.drawRect(16f, -45.5f, 17f, -36f, p)
        shape { addOval(14.6f, -37.5f, 24.4f, -29.5f, Path.Direction.CW) }
        part(c, 0xFF2B2E34.toInt(), 0xFF1C1E22.toInt(), 99f)
        p.color = 0xFF0B0B0C.toInt(); c.drawOval(16.6f, -35.8f, 22.4f, -31.2f, p)

        // --- tail tidy: number plate and indicators
        p.color = 0xFF1A1C20.toInt(); c.drawRect(-1.5f, -49f, 1.5f, -44f, p)
        shape { addRect(-10f, -46f, 10f, -37f, Path.Direction.CW) }
        part(c, 0xFFE9ECEF.toInt(), 0xFFC4C9CF.toInt(), 5f)
        p.color = INK
        for (i in 0 until 5) c.drawRect(-8f + i * 3.4f, -44f, -6f + i * 3.4f, -39.5f, p)
        for (sd in intArrayOf(-1, 1)) {
            ink.strokeWidth = 1.3f; c.drawLine(sd * 8f, -47.5f, sd * 16f, -48.5f, ink); ink.strokeWidth = 1.1f
            p.color = 0xFFFFA000.toInt(); c.drawOval(sd * 18f - 2.4f, -50f, sd * 18f + 2.4f, -47f, p)
        }

        // --- tail cowl with an under-tail LED and orange accent
        shape { moveTo(-9f, -47f); lineTo(9f, -47f); lineTo(16f, -58f); quadTo(0f, -64f, -16f, -58f); close() }
        part(c, 0xFF262A30.toInt(), 0xFF17191D.toInt(), 4f, rim = true)
        ink.color = orange; ink.strokeWidth = 1.2f
        path2.reset(); path2.moveTo(-15.5f, -58.5f); path2.quadTo(0f, -64.2f, 15.5f, -58.5f); c.drawPath(path2, ink)
        // the tail light: bloom, then the bright V
        ink.color = 0x66FF2B3A; ink.strokeWidth = 6.5f
        path2.reset(); path2.moveTo(-11f, -54f); path2.lineTo(0f, -50.5f); path2.lineTo(11f, -54f); c.drawPath(path2, ink)
        ink.color = 0xFFFF2B3A.toInt(); ink.strokeWidth = 2.4f; c.drawPath(path2, ink)
        ink.color = 0xFFFFC2C7.toInt(); ink.strokeWidth = 0.8f; c.drawPath(path2, ink)
        ink.color = INK; ink.strokeWidth = 1.1f
        if (light != Daylight.DAY) { // the red glow throws light behind the bike after dark
            p.shader = RadialGradient(0f, -52f, 34f, 0x66FF2B3A, 0x00FF2B3A, CLAMP)
            c.drawCircle(0f, -52f, 34f, p); p.shader = null
        }
    }

    private val path2 = Path()
    private inline fun shape(build: Path.() -> Unit) { path.reset(); path.build() }
    private inline fun shapeTo(build: Path.() -> Unit) { path2.reset(); path2.build() }

    /**
     * Cel-shade the current [path]: flat base, hard shadow right of [shadeX] (light from the left),
     * ink outline, and optionally a rim of the scene's light along the upper-left edge.
     */
    private fun part(c: Canvas, base: Int, shade: Int, shadeX: Float, rim: Boolean = false) {
        p.color = base; c.drawPath(path, p)
        c.save(); c.clipPath(path)
        p.color = shade; c.drawRect(shadeX, -200f, 200f, 200f, p)
        if (rim) { // the path shifted down-right, stroked: only its upper-left edge stays inside the clip
            path.offset(1.4f, 1.6f)
            ink.color = (light.rim and 0x00FFFFFFL or 0xCC000000L).c(); ink.strokeWidth = 1.6f
            c.drawPath(path, ink)
            ink.color = INK; ink.strokeWidth = 1.1f
            path.offset(-1.4f, -1.6f)
        }
        c.restore()
        c.drawPath(path, ink)
    }

    companion object {
        /** Cinematic: the bike leans up to this many degrees… */
        const val MAX_LEAN = 34f
        /** …and the camera rolls this share of it the other way (≈15° of horizon tilt). */
        const val ROLL = 0.45f
        /** Never tilt the horizon past this, whatever the lean. */
        const val MAX_ROLL = 18f
    }
}
