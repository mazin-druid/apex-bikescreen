package dev.bikescreen

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * BIKE phone: ride history (files/rides.jsonl, one ride per line) plus each ride's route
 * (files/tracks/<start>.csv: lat,lon,kmh). A ride runs from Start to End (or a Maps route).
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
    ) {
        val avgKmh get() = if (minutes > 0) km / (minutes / 60.0) else 0.0
    }

    private fun file(ctx: Context) = File(ctx.filesDir, "rides.jsonl")
    private fun trackFile(ctx: Context, start: Long) = File(File(ctx.filesDir, "tracks").apply { mkdirs() }, "$start.csv")

    private fun JSONObject.optD(k: String) = if (has(k)) getDouble(k) else null
    private fun JSONObject.optI(k: String) = if (has(k)) getInt(k) else null

    fun all(ctx: Context): List<Ride> = runCatching {
        file(ctx).readLines().mapNotNull { line ->
            runCatching {
                val j = JSONObject(line)
                Ride(j.getLong("start"), j.getInt("min"), j.getInt("top"), j.getInt("smooth"),
                    j.optInt("leanL"), j.optInt("leanR"), j.optInt("harsh"),
                    j.optDouble("km", 0.0), j.optInt("climb"), j.optI("maxAlt"),
                    j.optInt("cL"), j.optInt("cR"), j.optInt("cMax"), j.optD("cLat"), j.optD("cLon"),
                    j.optD("b60"), j.optD("b100"), j.optDouble("brake", 0.0), j.optInt("night"),
                    j.optD("lat"), j.optD("lon"), j.optString("wx").ifEmpty { null })
            }.getOrNull()
        }
    }.getOrDefault(emptyList())

    /** Add this ride, or update it (same start time). Keeps the last 200 rides and their routes. */
    fun save(ctx: Context, r: Ride, track: List<RideTrack.Pt>? = null) {
        val rides = (all(ctx).filter { it.start != r.start } + r).sortedBy { it.start }
        rides.dropLast(200).forEach { trackFile(ctx, it.start).delete() }
        file(ctx).writeText(rides.takeLast(200).joinToString("\n") { x ->
            JSONObject().put("start", x.start).put("min", x.minutes).put("top", x.topKmh).put("smooth", x.smooth)
                .put("leanL", x.leanLeft).put("leanR", x.leanRight).put("harsh", x.harsh)
                .put("km", x.km).put("climb", x.climb).putOpt("maxAlt", x.maxAlt)
                .put("cL", x.cornersL).put("cR", x.cornersR).put("cMax", x.hardestCorner)
                .putOpt("cLat", x.cornerLat).putOpt("cLon", x.cornerLon)
                .putOpt("b60", x.best060).putOpt("b100", x.best0100).put("brake", x.brake).put("night", x.nightPct)
                .putOpt("lat", x.lat).putOpt("lon", x.lon).putOpt("wx", x.weather).toString()
        })
        if (track != null) trackFile(ctx, r.start).writeText(track.joinToString("\n") { "${it.lat},${it.lon},${it.kmh}" })
    }

    fun track(ctx: Context, start: Long): List<RideTrack.Pt> = runCatching {
        trackFile(ctx, start).readLines().mapNotNull { l ->
            l.split(',').takeIf { it.size == 3 }?.let { RideTrack.Pt(it[0].toDouble(), it[1].toDouble(), it[2].toInt()) }
        }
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
