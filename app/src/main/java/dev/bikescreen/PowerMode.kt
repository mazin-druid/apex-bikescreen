package dev.bikescreen

import android.content.Context

/**
 * BIKE phone battery modes. Auto (default) follows the power source: on the bike's USB power it
 * looks its best, on battery it saves, and below 20% it saves hard.
 *
 *   Performance  road scene 24 fps, app stream 60 fps, lean sensors on
 *   Balanced     road scene animates only while moving, stream 30 fps
 *   Saver        road scene redraws once a second, stream 30 fps, lean sensors off
 */
object PowerMode {
    enum class Mode(val label: String, val about: String) {
        AUTO("Auto", "Performance on bike power, Balanced on battery, Saver below 20%"),
        PERFORMANCE("Performance", "Smoothest animation and app picture"),
        BALANCED("Balanced", "Animates only while moving; app picture at 30 fps"),
        SAVER("Saver", "Still road scene, app picture at 30 fps, lean sensors off"),
    }

    var chosen = Mode.AUTO
        private set
    private var pct = 100
    private var charging = false

    /** The mode in force right now (Auto resolved against the battery). */
    val effective: Mode get() = if (chosen != Mode.AUTO) chosen else when {
        charging -> Mode.PERFORMANCE
        pct <= 20 -> Mode.SAVER
        else -> Mode.BALANCED
    }

    /** Frames per second the bike asks the main phone to stream. */
    val streamFps get() = if (effective == Mode.PERFORMANCE) 60 else 30

    fun load(ctx: Context) {
        chosen = runCatching { Mode.valueOf(prefs(ctx).getString("powerMode", "AUTO")!!) }.getOrDefault(Mode.AUTO)
    }

    fun battery(percent: Int, isCharging: Boolean) { pct = percent; charging = isCharging }

    /** Auto → Performance → Balanced → Saver → Auto. */
    fun next(ctx: Context): Mode {
        chosen = Mode.entries[(chosen.ordinal + 1) % Mode.entries.size]
        prefs(ctx).edit().putString("powerMode", chosen.name).apply()
        return chosen
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("bikescreen", Context.MODE_PRIVATE)
}
