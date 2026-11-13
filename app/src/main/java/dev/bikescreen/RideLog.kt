package dev.bikescreen

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * BIKE phone: a small history of rides, kept on the phone (files/rides.jsonl, one ride per line).
 * One entry per ride session, rewritten at each stop, so a ride with ten traffic lights is one line.
 */
object RideLog {
    data class Ride(
        val start: Long, val minutes: Int, val topKmh: Int, val smooth: Int,
        val leanLeft: Int, val leanRight: Int, val harsh: Int,
    )

    private fun file(ctx: Context) = File(ctx.filesDir, "rides.jsonl")

    fun all(ctx: Context): List<Ride> = runCatching {
        file(ctx).readLines().mapNotNull { line ->
            runCatching {
                val j = JSONObject(line)
                Ride(j.getLong("start"), j.getInt("min"), j.getInt("top"), j.getInt("smooth"),
                    j.optInt("leanL"), j.optInt("leanR"), j.optInt("harsh"))
            }.getOrNull()
        }
    }.getOrDefault(emptyList())

    /** Add this ride, or update it if it's already logged (same start time). Keeps the last 200. */
    fun save(ctx: Context, r: Ride) {
        val rides = all(ctx).filter { it.start != r.start } + r
        file(ctx).writeText(rides.takeLast(200).joinToString("\n") { x ->
            JSONObject().put("start", x.start).put("min", x.minutes).put("top", x.topKmh).put("smooth", x.smooth)
                .put("leanL", x.leanLeft).put("leanR", x.leanRight).put("harsh", x.harsh).toString()
        })
    }

    fun clear(ctx: Context) { file(ctx).delete() }
}
