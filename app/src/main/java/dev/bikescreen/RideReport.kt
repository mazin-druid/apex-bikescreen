package dev.bikescreen

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import kotlin.math.cos

/** BIKE phone: one ride, as a full report that can be shared as an image. */
object RideReport {

    const val BRAKE_COLOR = 0xFFE5484D.toInt()
    val LAUNCH_COLOR = Palette.PURPLE

    /** The route, coloured by speed (green calm → amber → red fast), start and end dots, hard brakes and launches, hardest corner. */
    class RouteView(ctx: Context, private val pts: List<RideTrack.Pt>, private val corner: Pair<Double, Double>?, private val cornerDeg: Int,
                    private val marks: List<RideTrack.Mark> = emptyList()) : View(ctx) {
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = ctx.dp(2).toFloat(); color = Palette.CARD }
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
            strokeWidth = ctx.dp(5).toFloat()
        }
        private val glow = Paint(line).apply { strokeWidth = ctx.dp(12).toFloat(); color = if (Palette.dark) 0x22FFFFFF else 0x14000000 }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
        private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Palette.INK; textSize = ctx.dp(13).toFloat(); typeface = android.graphics.Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }

        override fun onDraw(c: Canvas) {
            if (pts.size < 2) return
            val pad = context.dp(44).toFloat() // room for the corner label above the line
            // flat projection is fine at ride scale; squeeze longitude by cos(lat)
            val k = cos(Math.toRadians(pts[0].lat))
            val xs = pts.map { it.lon * k }; val ys = pts.map { it.lat }
            val minX = xs.min(); val maxX = xs.max(); val minY = ys.min(); val maxY = ys.max()
            val s = minOf((width - 2 * pad) / (maxX - minX).coerceAtLeast(1e-9), (height - 2 * pad) / (maxY - minY).coerceAtLeast(1e-9))
            val ox = (width - (maxX - minX) * s) / 2; val oy = (height - (maxY - minY) * s) / 2
            fun x(lon: Double) = (ox + (lon * k - minX) * s).toFloat()
            fun y(lat: Double) = (height - oy - (lat - minY) * s).toFloat()
            val path = Path().apply { moveTo(x(pts[0].lon), y(pts[0].lat)); pts.drop(1).forEach { lineTo(x(it.lon), y(it.lat)) } }
            c.drawPath(path, glow)
            val top = pts.maxOf { it.kmh }.coerceAtLeast(1)
            for (i in 1 until pts.size) {
                line.color = speedColor(pts[i].kmh.toFloat() / top)
                c.drawLine(x(pts[i - 1].lon), y(pts[i - 1].lat), x(pts[i].lon), y(pts[i].lat), line)
            }
            val r = context.dp(7).toFloat()
            for (m in marks) {
                dot.color = if (m.brake) BRAKE_COLOR else LAUNCH_COLOR
                c.drawCircle(x(m.lon), y(m.lat), r * 0.75f, dot); c.drawCircle(x(m.lon), y(m.lat), r * 0.75f, ring)
            }
            dot.color = Palette.GREEN; c.drawCircle(x(pts[0].lon), y(pts[0].lat), r, dot)
            dot.color = Palette.TEXT; c.drawCircle(x(pts.last().lon), y(pts.last().lat), r, dot)
            corner?.let { (la, lo) ->
                val cx = x(lo); val cy = y(la); val w = context.dp(22).toFloat()
                dot.color = Palette.SIGN
                c.drawRoundRect(cx - w, cy - w * 1.6f, cx + w, cy - w * 0.4f, w / 2, w / 2, dot)
                c.drawCircle(cx, cy, r * 0.7f, dot)
                c.drawText("$cornerDeg°", cx, cy - w * 0.75f, label)
            }
        }

        private fun speedColor(f: Float): Int {
            val ev = android.animation.ArgbEvaluator()
            return if (f < 0.5f) ev.evaluate(f * 2, Palette.GREEN, Palette.AMBER) as Int
            else ev.evaluate((f - 0.5f) * 2, Palette.AMBER, Palette.RED) as Int
        }
    }

    /** Speed (blue line) and height (grey hills) along the ride's distance. Stops take no distance, so they don't show. */
    class ChartView(ctx: Context, private val pts: List<RideTrack.Pt>) : View(ctx) {
        private val speed = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = ctx.dp(5) / 2f; color = Palette.SIGN; strokeJoin = Paint.Join.ROUND
        }
        private val hills = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Palette.DIM and 0x00FFFFFF or 0x38000000 }
        private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = ctx.dp(12).toFloat(); color = Palette.DIM }

        override fun onDraw(c: Canvas) {
            if (pts.size < 2) return
            val d = DoubleArray(pts.size)
            for (i in 1 until pts.size) d[i] = d[i - 1] + RideTrack.distance(pts[i - 1].lat, pts[i - 1].lon, pts[i].lat, pts[i].lon)
            val total = d.last().coerceAtLeast(1.0)
            val l = context.dp(16).toFloat(); val r = width - l
            val top = context.dp(30).toFloat(); val bottom = height - context.dp(26).toFloat()
            fun x(i: Int) = (l + (r - l) * d[i] / total).toFloat()
            // height: relative to the ride's lowest point; a flat ride stays flat (at least 40 m of scale)
            val alts = pts.indices.filter { pts[it].alt != null }
            var rise = 0
            if (alts.size >= 2) {
                val lo = alts.minOf { pts[it].alt!! }; val hi = alts.maxOf { pts[it].alt!! }
                rise = (hi - lo).toInt()
                val span = maxOf(hi - lo, 40.0)
                c.drawPath(Path().apply {
                    moveTo(x(alts.first()), bottom)
                    alts.forEach { lineTo(x(it), (bottom - (bottom - top) * 0.8 * (pts[it].alt!! - lo) / span).toFloat()) }
                    lineTo(x(alts.last()), bottom); close()
                }, hills)
            }
            val topKmh = pts.maxOf { it.kmh }.coerceAtLeast(1)
            c.drawPath(Path().apply {
                pts.indices.forEach { i -> val y = bottom - (bottom - top) * pts[i].kmh / topKmh; if (i == 0) moveTo(x(i), y) else lineTo(x(i), y) }
            }, speed)
            val f = java.util.Locale.getDefault()
            label.textAlign = Paint.Align.LEFT; label.color = Palette.SIGN
            c.drawText("Speed  ·  top $topKmh km/h", l, top - context.dp(12), label)
            label.color = Palette.DIM
            c.drawText("0 km", l, height - context.dp(8).toFloat(), label)
            label.textAlign = Paint.Align.RIGHT
            // short form when the long one would run into the speed label (portrait screens)
            val speedEnd = l + label.measureText("Speed  ·  top $topKmh km/h") + context.dp(16)
            val heightText = "Height  ·  $rise m from lowest to highest".takeIf { r - label.measureText(it) > speedEnd }
                ?: "Height range $rise m"
            if (alts.size >= 2) c.drawText(heightText, r, top - context.dp(12), label)
            c.drawText(String.format(f, "%.1f km", total / 1000), r, height - context.dp(8).toFloat(), label)
        }
    }

    /** Mileage and fuel price, asked once (tap Fuel in any report to change them). */
    private fun askFuel(ctx: Context, done: (Double, Double) -> Unit) {
        val now = RideLog.fuel(ctx)
        val dialog = android.app.AlertDialog.Builder(ctx, dialogTheme)
        val dc = dialog.context // the dialog's own theme, so typed text is readable on it
        fun field(hint: String, v: Double?) = android.widget.EditText(dc).apply {
            this.hint = hint
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            v?.let { setText(String.format(java.util.Locale.US, "%.1f", it).removeSuffix(".0")) }
        }
        val kmpl = field("Mileage, km per litre (e.g. 40)", now?.first)
        val price = field("Fuel price per litre (e.g. 105)", now?.second)
        val form = LinearLayout(dc).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(22), ctx.dp(8), ctx.dp(22), 0)
            addView(kmpl); addView(price)
        }
        dialog
            .setTitle("Fuel")
            .setMessage("Your bike's mileage and today's fuel price. Every ride's fuel and cost use them.")
            .setView(form)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val k = kmpl.text.toString().replace(',', '.').toDoubleOrNull()
                val p = price.text.toString().replace(',', '.').toDoubleOrNull()
                if (k != null && k > 0 && p != null && p > 0) { RideLog.setFuel(ctx, k, p); done(k, p) }
                else android.widget.Toast.makeText(ctx, "Enter both numbers", android.widget.Toast.LENGTH_SHORT).show()
            }
            .showGlass()
    }

    private fun partOfDay(t: Long): String = when (java.util.Calendar.getInstance().apply { timeInMillis = t }.get(java.util.Calendar.HOUR_OF_DAY)) {
        in 5..11 -> "Morning ride"; in 12..16 -> "Afternoon ride"; in 17..20 -> "Evening ride"; else -> "Night ride"
    }

    /** The report screen. [onClose] removes it. */
    fun build(ctx: Context, ride: RideLog.Ride, all: List<RideLog.Ride>, onClose: () -> Unit): View {
        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.BG)
            setPadding(ctx.dp(20), ctx.dp(24), ctx.dp(20), ctx.dp(24))
        }
        val fmt = java.text.SimpleDateFormat("EEEE d MMMM, HH:mm", java.util.Locale.getDefault())
        content.addView(ctx.text(30f, bold = true).apply { text = partOfDay(ride.start) })
        content.addView(ctx.text(15f, Palette.DIM).apply { text = fmt.format(java.util.Date(ride.start)) })
        val weather = ctx.text(15f, Palette.DIM).apply { text = ride.weather ?: ""; visibility = if (ride.weather != null) View.VISIBLE else View.GONE }
        content.addView(weather)

        // personal bests: what this ride beat among the rides before it
        val bests = RideLog.bests(ride, all)
        if (bests.isNotEmpty()) content.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = ctx.rounded(Palette.CARD, 24)
            setPadding(ctx.dp(20), ctx.dp(14), ctx.dp(20), ctx.dp(14))
            addView(ctx.text(14f, Palette.SIGN, bold = true).apply { text = if (bests.size == 1) "Personal best" else "${bests.size} personal bests" })
            bests.forEach { b -> addView(ctx.text(18f, bold = true).apply { text = b; setPadding(0, ctx.dp(4), 0, 0) }) }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ctx.dp(16) })

        // the map: the picture people share
        val track = RideLog.track(ctx, ride.start)
        if (track.size >= 2) {
            val corner = if (ride.cornerLat != null && ride.cornerLon != null) ride.cornerLat to ride.cornerLon else null
            content.addView(FrameLayout(ctx).apply {
                background = ctx.rounded(Palette.CARD, 24)
                addView(RouteView(ctx, track, corner, ride.hardestCorner, ride.marks), FrameLayout.LayoutParams(-1, -1))
            }, LinearLayout.LayoutParams(-1, ctx.dp(260)).apply { topMargin = ctx.dp(16) })
            if (ride.marks.isNotEmpty()) content.addView(ctx.text(13f, Palette.DIM).apply {
                text = android.text.SpannableStringBuilder().apply {
                    fun dot(color: Int) { val s = length; append("●"); setSpan(android.text.style.ForegroundColorSpan(color), s, length, 0) }
                    if (ride.marks.any { it.brake }) { dot(BRAKE_COLOR); append(" Hard braking      ") }
                    if (ride.marks.any { !it.brake }) { dot(LAUNCH_COLOR); append(" Hard acceleration") }
                }
                setPadding(ctx.dp(8), ctx.dp(8), 0, 0)
            })
            content.addView(FrameLayout(ctx).apply {
                background = ctx.rounded(Palette.CARD, 24)
                addView(ChartView(ctx, track), FrameLayout.LayoutParams(-1, -1))
            }, LinearLayout.LayoutParams(-1, ctx.dp(170)).apply { topMargin = ctx.dp(10) })
        }

        // headline numbers, 2 per row
        fun stat(value: String, label: String) = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = ctx.rounded(Palette.CARD, 20)
            setPadding(ctx.dp(16), ctx.dp(12), ctx.dp(16), ctx.dp(12))
            addView(ctx.text(26f, bold = true, lines = 1).apply { text = value })
            addView(ctx.text(13f, Palette.DIM, lines = 1).apply { text = label })
        }
        fun row(vararg v: View) = LinearLayout(ctx).apply {
            v.forEachIndexed { i, s -> addView(s, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) marginStart = ctx.dp(10) }) }
        }
        fun f1(d: Double) = String.format(java.util.Locale.getDefault(), "%.1f", d)
        val rows = listOfNotNull(
            row(stat("${f1(ride.km)} km", "Distance"), stat("${ride.minutes} min", "Riding time")),
            row(stat("${ride.avgKmh.toInt()} km/h", "Average"), stat("${ride.topKmh} km/h", "Top speed")),
            if (ride.stops > 0) row(stat("${ride.stops}", if (ride.stops == 1) "Stop" else "Stops"),
                stat(if (ride.stoppedS < 60) "${ride.stoppedS} s" else "${ride.stoppedS / 60} min", "Stopped")) else null,
            if (ride.climb > 0 || ride.descent > 0) row(stat("${ride.climb} m", "Climbed"), stat("${ride.descent} m", "Descended")) else null,
        )
        fun header(t: String) = content.addView(ctx.text(15f, Palette.DIM, bold = true).apply { text = t; setPadding(ctx.dp(6), ctx.dp(24), 0, 0) })
        /** One card of "label → value" lines; Fuel opens the mileage box. */
        fun linesCard(lines: List<Pair<String, String>>) = content.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = ctx.rounded(Palette.CARD, 24)
            setPadding(ctx.dp(20), ctx.dp(8), ctx.dp(20), ctx.dp(8))
            lines.forEachIndexed { i, (k, v) ->
                addView(LinearLayout(ctx).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, ctx.dp(12), 0, ctx.dp(12))
                    addView(ctx.text(16f, Palette.DIM).apply { text = k }, LinearLayout.LayoutParams(-2, -2))
                    val unset = k == "Fuel" && RideLog.fuel(ctx) == null
                    val value = ctx.text(16f, if (unset) Palette.SIGN else Palette.TEXT, bold = true, lines = 2).apply { text = v; gravity = Gravity.END }
                    addView(value, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = ctx.dp(12) })
                    if (k == "Fuel") onTap { askFuel(ctx) { kmpl, price -> value.text = RideLog.fuelText(ride.km, kmpl, price); value.setTextColor(Palette.TEXT) } }
                })
                if (i < lines.size - 1) addView(View(ctx).apply { setBackgroundColor(Palette.HAIRLINE) }, LinearLayout.LayoutParams(-1, 1))
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ctx.dp(10) })
        fun mins(s: Int) = if (s < 60) "$s s" else "${(s + 30) / 60} min"

        // TRIP: getting there (commuters first)
        header("Trip")
        rows.forEach { content.addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ctx.dp(10) }) }
        val usual = RideLog.usualTrip(ride, all)
        val traffic = ride.crawlS + ride.stoppedS
        linesCard(listOfNotNull(
            usual?.let { (u, n) ->
                val diff = (u - ride.elapsedS + 30) / 60
                "Same trip" to "${mins(ride.elapsedS)}  ·  " + when {
                    diff >= 1 -> "$diff min faster than usual"
                    diff <= -1 -> "${-diff} min slower than usual"
                    else -> "your usual time"
                } + " ($n trips)"
            },
            (traffic >= 60).takeIf { it }?.let { "In traffic" to "${mins(traffic)} under ${RideTrack.CRAWL_KMH} km/h" },
            (ride.km >= 0.1).takeIf { it }?.let { "Fuel" to (RideLog.fuel(ctx)?.let { (k, p) -> RideLog.fuelText(ride.km, k, p) } ?: "Tap to set your mileage") },
            ride.maxAlt?.let { "Highest point" to "$it m above sea" },
            (ride.nightPct > 0).takeIf { it }?.let { "After dark" to "${ride.nightPct}% of the ride" },
        ))

        // RIDING: how it was ridden
        header("Riding")
        if (ride.leanLeft + ride.leanRight > 0) {
            content.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = ctx.rounded(Palette.CARD, 24)
                setPadding(ctx.dp(20), ctx.dp(16), ctx.dp(20), ctx.dp(16))
                addView(ctx.text(13f, Palette.DIM).apply { text = "Max lean" })
                addView(LinearLayout(ctx).apply {
                    addView(ctx.text(44f, bold = true).apply { text = "${ride.leanLeft}°"; gravity = Gravity.START }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(ctx.text(44f, bold = true).apply { text = "${ride.leanRight}°"; gravity = Gravity.END }, LinearLayout.LayoutParams(0, -2, 1f))
                })
                addView(LinearLayout(ctx).apply {
                    addView(ctx.text(13f, Palette.DIM).apply { text = "left · ${ride.cornersL} corners" }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(ctx.text(13f, Palette.DIM).apply { text = "right · ${ride.cornersR} corners"; gravity = Gravity.END }, LinearLayout.LayoutParams(0, -2, 1f))
                })
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ctx.dp(10) })
        }
        val per100 = if (ride.km >= 1) ride.harsh * 100 / ride.km else null
        val smoother = all.filter { it.start != ride.start }.let { o -> if (o.size >= 3) o.count { it.smooth < ride.smooth } * 100 / o.size else null }
        val corners = ride.cornersL + ride.cornersR
        linesCard(listOfNotNull(
            "Smoothness" to "${ride.smooth}" + (smoother?.takeIf { it > 0 }?.let { "  ·  smoother than $it% of your rides" } ?: ""),
            per100?.let { "Harsh moments" to "${ride.harsh}  ·  ${f1(it)} per 100 km" + if (track.size >= 2 && ride.marks.isNotEmpty()) "  ·  on the map" else "" },
            (corners > 0 && ride.km >= 1).takeIf { it }?.let { "Corners" to "$corners  ·  ${f1(corners / ride.km)} per km" },
            (ride.hardestCorner > 0).takeIf { it }?.let { "Hardest corner" to "${ride.hardestCorner}°" + if (track.size >= 2 && ride.cornerLat != null) "  ·  on the map" else "" },
            (ride.brake >= 5).takeIf { it }?.let { "Hardest stop" to "${f1(ride.brake / 3.6 / 9.81)} g" },
        ))

        // RECORDS: the fast numbers, only when measured
        val records = listOfNotNull(
            ride.best1km?.let { s -> "Fastest km" to (if (s >= 60) String.format(java.util.Locale.getDefault(), "%d:%02d", s.toInt() / 60, s.toInt() % 60) else "${s.toInt()} s") + "  ·  ${(3600 / s).toInt()} km/h" },
            ride.best060?.let { "0–60 km/h" to "${f1(it)} s" },
            ride.best0100?.let { "0–100 km/h" to "${f1(it)} s" },
        )
        if (records.isNotEmpty()) { header("Records"); linesCard(records) }

        // quiet brand line (shows on the shared image)
        content.addView(ctx.text(13f, Palette.DIM).apply { text = "Recorded with Apex"; gravity = Gravity.CENTER; setPadding(0, ctx.dp(18), 0, 0) })

        // fill in the weather once (online only), and remember it
        if (ride.weather == null && ride.lat != null) Thread {
            val wx = RideLog.fetchWeather(ride) ?: return@Thread
            RideLog.save(ctx, ride.copy(weather = wx))
            weather.post { weather.text = wx; weather.visibility = View.VISIBLE }
        }.start()

        val bar = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(16), ctx.dp(12), ctx.dp(16), ctx.dp(12))
            setBackgroundColor(Palette.BG)
            addView(ctx.iconButton("back") { onClose() }, LinearLayout.LayoutParams(ctx.dp(44), ctx.dp(44)))
            addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
            addView(ctx.pill("Share", Palette.SIGN, 15f, Palette.INK) { share(ctx, content) }, LinearLayout.LayoutParams(-2, ctx.dp(44)))
        }
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.BG)
            isClickable = true
            elevation = ctx.dp(40).toFloat() // above the main app's floating tab bar
            // clear of the status and gesture bars on the main phone (the bike runs full screen: no-op there)
            setOnApplyWindowInsetsListener { v, ins ->
                val b = ins.getInsets(android.view.WindowInsets.Type.systemBars())
                v.setPadding(0, b.top, 0, b.bottom); ins
            }
            // added on top of a laid-out screen, it gets no insets unless it asks once attached
            addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = v.requestApplyInsets()
                override fun onViewDetachedFromWindow(v: View) = Unit
            })
            addView(bar, LinearLayout.LayoutParams(-1, -2))
            addView(ScrollView(ctx).apply { addView(content) }, LinearLayout.LayoutParams(-1, 0, 1f))
        }
    }

    /** Ride history under a header: totals and streaks, then newest ride first; tap one to [open] it. */
    fun fillList(ctx: Context, list: LinearLayout, rides: List<RideLog.Ride>, open: (Long) -> Unit) {
        val fmt = java.text.SimpleDateFormat("EEE d MMM, HH:mm", java.util.Locale.getDefault())
        if (rides.isEmpty()) list.addView(ctx.text(16f, Palette.DIM, lines = 4).apply {
            text = "No rides yet. Tap Start ride on the dashboard, or start a route in Google Maps: the ride is recorded until you end it."
        })
        else {
            // totals: this week (last 7 days) and this calendar month, fuel spent, streak, longest
            val now = java.util.Calendar.getInstance()
            val month = rides.filter { java.util.Calendar.getInstance().apply { timeInMillis = it.start }.let { c -> c.get(java.util.Calendar.MONTH) == now.get(java.util.Calendar.MONTH) && c.get(java.util.Calendar.YEAR) == now.get(java.util.Calendar.YEAR) } }
            val week = rides.filter { System.currentTimeMillis() - it.start < 7 * 86_400_000L }
            fun n(l: List<RideLog.Ride>) = if (l.size == 1) "1 ride" else "${l.size} rides"
            val monthMin = month.sumOf { it.minutes }
            val streak = RideLog.streakDays(rides.map { it.start })
            fun tot(v: String, l: String) = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = ctx.rounded(Palette.CARD, 20)
                setPadding(ctx.dp(14), ctx.dp(12), ctx.dp(14), ctx.dp(12))
                addView(ctx.text(22f, bold = true, lines = 1).apply { text = v })
                addView(ctx.text(12f, Palette.DIM, lines = 2).apply { text = l })
            }
            val tiles = listOfNotNull(
                tot("${week.sumOf { it.km }.toInt()} km", "This week  ·  ${n(week)}"),
                tot("${month.sumOf { it.km }.toInt()} km", "This month  ·  ${n(month)}"),
                tot(if (monthMin >= 60) String.format(java.util.Locale.getDefault(), "%.1f h", monthMin / 60.0) else "$monthMin min", "Riding this month"),
                RideLog.fuel(ctx)?.let { (k, p) -> tot(RideLog.money(month.sumOf { it.km } / k * p), "Fuel this month") },
                if (streak >= 2) tot("$streak days", "Riding streak") else null,
                tot("${rides.maxOf { it.km }.toInt()} km", "Longest ride"),
            )
            tiles.chunked(3).forEach { rowTiles ->
                list.addView(LinearLayout(ctx).apply {
                    rowTiles.forEachIndexed { i, t -> addView(t, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) marginStart = ctx.dp(8) }) }
                    repeat(3 - rowTiles.size) { addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = ctx.dp(8) }) }
                }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ctx.dp(8) })
            }
            list.addView(View(ctx), LinearLayout.LayoutParams(-1, ctx.dp(8)))
        }
        rides.forEach { r ->
            list.addView(ctx.card(vertical = false).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(ctx.text(14f, Palette.DIM).apply { text = fmt.format(java.util.Date(r.start)) })
                    addView(ctx.text(20f, bold = true, lines = 1).apply {
                        text = (if (r.km > 0) String.format(java.util.Locale.getDefault(), "%.1f km  ·  ", r.km) else "") + "${r.minutes} min  ·  ${r.topKmh} km/h"
                        setPadding(0, ctx.dp(4), 0, 0)
                    })
                    if (r.leanLeft + r.leanRight > 0) addView(ctx.text(14f, Palette.DIM).apply { text = "lean ${r.leanLeft}° left  ·  ${r.leanRight}° right  ·  smooth ${r.smooth}" })
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(Icon(ctx, "chevron").apply { tint = Palette.DIM }, LinearLayout.LayoutParams(ctx.dp(22), ctx.dp(22)))
                onTap { open(r.start) }
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ctx.dp(10) })
        }
    }

    /** Draw the whole report (not just what's on screen) to a PNG in Pictures/Apex and open the share sheet. */
    private fun share(ctx: Context, content: View) {
        runCatching {
            val bmp = Bitmap.createBitmap(content.width, content.height, Bitmap.Config.ARGB_8888)
            content.draw(Canvas(bmp))
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "Apex ride ${System.currentTimeMillis()}.png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Apex")
            }
            val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!
            ctx.contentResolver.openOutputStream(uri)!!.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "image/png"; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }, "Share ride").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { Toast.makeText(ctx, "Couldn't make the image: ${it.message}", Toast.LENGTH_LONG).show() }
    }
}
