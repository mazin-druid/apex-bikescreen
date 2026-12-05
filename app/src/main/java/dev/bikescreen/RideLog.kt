package dev.bikescreen

import android.content.Context
import android.location.Location
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.roundToInt

/**
 * BIKE phone: ride history (files/rides.jsonl, one ride per line) plus each ride's route
 * (files/tracks/<start>.csv: lat,lon,kmh[,metres above sea]). A ride runs from Start to End (or a Maps route).
 */
object RideLog {
    data class Ride(
        val start: Long, val minutes: Int, val topKmh: Int, val smooth: Int,
        val leanLeft: Int, val leanRight: Int, val harsh: Int,
        val km: Double = 0.0, val climb: Int = 0, val maxAlt: Int? = null,
        val cornersL: Int = 0, val cornersR: Int = 0, val hardestCorner: Int = 0,
        val cornerLat: Double? = null, val cornerLon: Double? = null,
        val best060: Double? = null, val best0100: Double? = null, val brake: Double = 0.0,
        val nightPct: Int = 0, val lat: Double? = null, val lon: Double? = null,
        val weather: String? = null,
        val stops: Int = 0, val stoppedS: Int = 0, val descent: Int = 0,
        val marks: List<RideTrack.Mark> = emptyList(),
        val crawlS: Int = 0, val best1km: Double? = null,
        val endLat: Double? = null, val endLon: Double? = null, val elapsedS: Int = 0, // elapsed: Start to End, stops included
    ) {
        // ponytail: minutes are whole, so a short ride's average runs high; capped at the top speed
        val avgKmh get() = if (minutes > 0) (km / (minutes / 60.0)).coerceAtMost(topKmh.toDouble()) else 0.0
    }

    private fun file(ctx: Context) = File(ctx.filesDir, "rides.jsonl")
    private fun trackFile(ctx: Context, start: Long) = File(File(ctx.filesDir, "tracks").apply { mkdirs() }, "$start.csv")

    private fun JSONObject.optD(k: String) = if (has(k)) getDouble(k) else null
    private fun JSONObject.optI(k: String) = if (has(k)) getInt(k) else null

    fun decode(line: String): Ride? = runCatching {
        val j = JSONObject(line)
        Ride(j.getLong("start"), j.getInt("min"), j.getInt("top"), j.getInt("smooth"),
            j.optInt("leanL"), j.optInt("leanR"), j.optInt("harsh"),
            j.optDouble("km", 0.0), j.optInt("climb"), j.optI("maxAlt"),
            j.optInt("cL"), j.optInt("cR"), j.optInt("cMax"), j.optD("cLat"), j.optD("cLon"),
            j.optD("b60"), j.optD("b100"), j.optDouble("brake", 0.0), j.optInt("night"),
            j.optD("lat"), j.optD("lon"), j.optString("wx").ifEmpty { null },
            j.optInt("stops"), j.optInt("stopS"), j.optInt("desc"),
            j.optJSONArray("marks")?.let { a ->
                (0 until a.length()).map { i -> a.getJSONArray(i).let { m -> RideTrack.Mark(m.getDouble(0), m.getDouble(1), m.getInt(2) == 1) } }
            } ?: emptyList(),
            crawlS = j.optInt("crawlS"), best1km = j.optD("b1k"), endLat = j.optD("eLat"), endLon = j.optD("eLon"),
            elapsedS = j.optInt("elapsed"))
    }.getOrNull()

    fun encode(x: Ride): String =
        JSONObject().put("start", x.start).put("min", x.minutes).put("top", x.topKmh).put("smooth", x.smooth)
            .put("leanL", x.leanLeft).put("leanR", x.leanRight).put("harsh", x.harsh)
            .put("km", x.km).put("climb", x.climb).putOpt("maxAlt", x.maxAlt)
            .put("cL", x.cornersL).put("cR", x.cornersR).put("cMax", x.hardestCorner)
            .putOpt("cLat", x.cornerLat).putOpt("cLon", x.cornerLon)
            .putOpt("b60", x.best060).putOpt("b100", x.best0100).put("brake", x.brake).put("night", x.nightPct)
            .putOpt("lat", x.lat).putOpt("lon", x.lon).putOpt("wx", x.weather)
            .put("stops", x.stops).put("stopS", x.stoppedS).put("desc", x.descent)
            .put("crawlS", x.crawlS).putOpt("b1k", x.best1km).putOpt("eLat", x.endLat).putOpt("eLon", x.endLon).put("elapsed", x.elapsedS)
            .putOpt("marks", x.marks.takeIf { it.isNotEmpty() }?.let { ms ->
                JSONArray(ms.map { JSONArray(listOf(round5(it.lat), round5(it.lon), if (it.brake) 1 else 0)) })
            }).toString()

    private fun round5(d: Double) = kotlin.math.round(d * 100_000) / 100_000

    /** One route point as a line: ~1 m precision, height in whole metres when known. */
    private fun line(p: RideTrack.Pt) =
        "%.5f,%.5f,%d".format(java.util.Locale.US, p.lat, p.lon, p.kmh) + (p.alt?.let { ",${it.roundToInt()}" } ?: "")

    private fun parse(l: String): RideTrack.Pt? = l.split(',').takeIf { it.size in 3..4 }?.let {
        runCatching { RideTrack.Pt(it[0].toDouble(), it[1].toDouble(), it[2].toInt(), it.getOrNull(3)?.toDouble()) }.getOrNull()
    }

    /** What [r] beat among the rides before it, e.g. "Top speed 112 km/h". Nothing for the very first ride. */
    fun bests(r: Ride, all: List<Ride>): List<String> {
        val before = all.filter { it.start < r.start }
        if (before.isEmpty()) return emptyList()
        fun s(d: Double) = String.format(java.util.Locale.getDefault(), "%.1f", d)
        val lean = maxOf(r.leanLeft, r.leanRight)
        return listOfNotNull(
            if (r.topKmh > before.maxOf { it.topKmh }) "Top speed ${r.topKmh} km/h" else null,
            if (lean > 0 && lean > before.maxOf { maxOf(it.leanLeft, it.leanRight) }) "Lean $lean°" else null,
            r.best060?.let { b -> if (before.all { o -> o.best060.let { it == null || b < it } }) "0–60 in ${s(b)} s" else null },
            r.best0100?.let { b -> if (before.all { o -> o.best0100.let { it == null || b < it } }) "0–100 in ${s(b)} s" else null },
            r.best1km?.let { b -> if (before.all { o -> o.best1km.let { it == null || b < it } }) "Fastest km in ${b.toInt()} s" else null },
            if (r.km >= 1 && r.km > before.maxOf { it.km }) "Longest ride ${s(r.km)} km" else null,
            if (r.climb >= 50 && r.climb > before.maxOf { it.climb }) "Most climbing ${r.climb} m" else null,
        )
    }

    /** The rider's mileage (km per litre) and fuel price per litre, kept on this phone; null until set. */
    fun fuel(ctx: Context): Pair<Double, Double>? = ctx.getSharedPreferences("bikescreen", Context.MODE_PRIVATE).let { p ->
        val kmpl = p.getFloat("fuelKmpl", 0f); val price = p.getFloat("fuelPrice", 0f)
        if (kmpl > 0 && price > 0) kmpl.toDouble() to price.toDouble() else null
    }

    fun setFuel(ctx: Context, kmpl: Double, price: Double) =
        ctx.getSharedPreferences("bikescreen", Context.MODE_PRIVATE).edit().putFloat("fuelKmpl", kmpl.toFloat()).putFloat("fuelPrice", price.toFloat()).apply()

    /** "1.2 L  ·  ₹126" for [km], in the phone's currency. Uses today's price, not the price on the ride's day. */
    fun fuelText(km: Double, kmpl: Double, price: Double): String {
        val litres = km / kmpl
        return String.format(java.util.Locale.getDefault(), "%.1f L  ·  %s", litres, money(litres * price))
    }

    /** Whole money in the phone's currency, e.g. "₹1,240". */
    fun money(x: Double): String = java.text.NumberFormat.getCurrencyInstance().apply { maximumFractionDigits = 0 }.format(x)

    /**
     * The usual time for this trip: earlier rides that started and ended within 300 m of this one's
     * start and end and were about as long (so loops from home don't count as one trip).
     * Returns (median Start-to-End seconds, how many trips), or null under 2 earlier trips.
     */
    fun usualTrip(r: Ride, all: List<Ride>): Pair<Int, Int>? {
        val la = r.lat ?: return null; val lo = r.lon ?: return null
        val ela = r.endLat ?: return null; val elo = r.endLon ?: return null
        if (r.elapsedS <= 0) return null
        val same = all.filter { o ->
            o.start < r.start && o.elapsedS > 0 && kotlin.math.abs(o.km - r.km) <= maxOf(1.0, r.km * 0.25) &&
                o.lat != null && o.lon != null && o.endLat != null && o.endLon != null &&
                RideTrack.distance(la, lo, o.lat, o.lon) < 300 && RideTrack.distance(ela, elo, o.endLat, o.endLon) < 300
        }
        if (same.size < 2) return null
        val t = same.map { it.elapsedS }.sorted()
        return t[t.size / 2] to same.size
    }

    /** Days in a row with a ride, up to today (a streak still counts until a day without riding ends). */
    fun streakDays(starts: List<Long>, now: Long = System.currentTimeMillis()): Int {
        val tz = java.util.TimeZone.getDefault()
        fun day(t: Long) = (t + tz.getOffset(t)) / 86_400_000L
        val days = starts.map { day(it) }.toSet()
        var d = day(now); if (d !in days) d--
        var n = 0
        while (d in days) { n++; d-- }
        return n
    }

    fun all(ctx: Context): List<Ride> = runCatching { file(ctx).readLines().mapNotNull { decode(it) } }.getOrDefault(emptyList())

    /**
     * One ride for the trip to the main phone over Bluetooth: its stats line, then the route
     * thinned to at most 400 points (plenty for the map), rounded to ~1 m.
     */
    fun pack(ctx: Context, r: Ride): ByteArray {
        val t = track(ctx, r.start)
        val step = (t.size + 399) / 400
        val thin = t.filterIndexed { i, _ -> step <= 1 || i % step == 0 || i == t.size - 1 }
        return (encode(r) + "\n" + thin.joinToString("\n") { line(it) }).toByteArray()
    }

    /** The main phone's side of [pack]: save the ride and its route there too. */
    fun unpack(ctx: Context, bytes: ByteArray): Ride? {
        val lines = String(bytes).split('\n')
        val r = decode(lines.firstOrNull() ?: return null) ?: return null
        save(ctx, r, lines.drop(1).mapNotNull { parse(it) })
        return r
    }

    /** Add this ride, or update it (same start time). Keeps the last 200 rides and their routes. */
    fun save(ctx: Context, r: Ride, track: List<RideTrack.Pt>? = null) {
        val rides = (all(ctx).filter { it.start != r.start } + r).sortedBy { it.start }
        rides.dropLast(200).forEach { trackFile(ctx, it.start).delete() }
        file(ctx).writeText(rides.takeLast(200).joinToString("\n") { encode(it) })
        if (track != null) trackFile(ctx, r.start).writeText(track.joinToString("\n") { line(it) })
    }

    fun track(ctx: Context, start: Long): List<RideTrack.Pt> = runCatching {
        trackFile(ctx, start).readLines().mapNotNull { parse(it) }
    }.getOrDefault(emptyList())

    fun clear(ctx: Context) { file(ctx).delete(); File(ctx.filesDir, "tracks").deleteRecursively() }

    /**
     * Weather at the ride's start, from Open-Meteo (free, no key). Sends only a rounded position
     * (~1 km) and the date. Returns e.g. "24°  ·  Light rain  ·  wind 12 km/h", or null offline.
     */
    fun fetchWeather(r: Ride): String? = runCatching {
        val lat = r.lat ?: return null; val lon = r.lon ?: return null
        val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(r.start))
        val url = java.net.URL("https://api.open-meteo.com/v1/forecast?latitude=%.2f&longitude=%.2f".format(java.util.Locale.US, lat, lon) +
            "&hourly=temperature_2m,weather_code,wind_speed_10m&timezone=auto&start_date=$day&end_date=$day")
        val c = (url.openConnection() as java.net.HttpURLConnection).apply { connectTimeout = 5000; readTimeout = 5000 }
        val h = JSONObject(c.inputStream.bufferedReader().readText()).getJSONObject("hourly")
        val hour = java.util.Calendar.getInstance().apply { timeInMillis = r.start }.get(java.util.Calendar.HOUR_OF_DAY)
        val temp = h.getJSONArray("temperature_2m").getDouble(hour)
        val code = h.getJSONArray("weather_code").getInt(hour)
        val wind = h.getJSONArray("wind_speed_10m").getDouble(hour)
        "${temp.toInt()}°  ·  ${sky(code)}  ·  wind ${wind.toInt()} km/h"
    }.getOrNull()

    private fun sky(code: Int) = when (code) {
        0 -> "Clear"; 1, 2 -> "Partly cloudy"; 3 -> "Cloudy"; 45, 48 -> "Fog"
        in 51..57 -> "Drizzle"; 61, 80 -> "Light rain"; 63, 81 -> "Rain"; 65, 82 -> "Heavy rain"
        in 66..67 -> "Freezing rain"; in 71..77, 85, 86 -> "Snow"; in 95..99 -> "Thunderstorm"
        else -> "—"
    }
}

private val altitudeThread = java.util.concurrent.Executors.newSingleThreadExecutor()
@delegate:android.annotation.SuppressLint("NewApi") // only touched under SDK_INT >= 34
private val seaLevelConverter by lazy { android.location.altitude.AltitudeConverter() }

/**
 * A fix's height above sea level, or null, handed to [done] on the main thread. Raw GPS height is
 * measured from a model ellipsoid (60-100 m off in India), so it's converted (Android 14+, a disk
 * read: done off the main thread); fixes with poor vertical accuracy are dropped.
 */
fun Context.seaLevel(l: Location, done: (Double?) -> Unit) {
    val main = android.os.Handler(android.os.Looper.getMainLooper())
    altitudeThread.execute {
        val alt = if (!l.hasAltitude() || (l.hasVerticalAccuracy() && l.verticalAccuracyMeters > 15f)) null
        else if (android.os.Build.VERSION.SDK_INT >= 34) runCatching {
            if (!l.hasMslAltitude()) seaLevelConverter.addMslAltitudeToLocation(this, l)
            l.mslAltitudeMeters
        }.getOrNull()
        else null
        main.post { done(alt) }
    }
}
