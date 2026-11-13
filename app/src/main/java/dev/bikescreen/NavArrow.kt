package dev.bikescreen

import android.app.Notification
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import java.io.ByteArrayOutputStream

/**
 * MAIN phone: Google Maps draws the next manoeuvre as the navigation notification's large icon.
 * That picture is right in every language, so it goes to the bike as-is ([KEY] in the icon store),
 * and its shape gives the turn direction when the words can't (any language but English).
 */
object NavArrow {
    const val KEY = "#nav" // reserved "package" name in the bike's icon store
    private const val PX = 144 // Maps draws it at 144 px; anything less looks soft blown up on the bike
    private var lastHash = 0
    private var lastPng: ByteArray? = null

    /** (PNG of the arrow, direction it points) or null if Maps sent no picture. */
    fun from(ctx: Context, n: Notification): Pair<ByteArray, Maneuver.Kind>? = runCatching {
        // newer Maps (progress-style notification) draws the manoeuvre as the SMALL icon, a picture
        // (not the app logo); older versions used the large icon. Small icons are a mask: paint it white.
        val small = n.smallIcon?.takeIf { it.type == android.graphics.drawable.Icon.TYPE_BITMAP ||
            it.type == android.graphics.drawable.Icon.TYPE_ADAPTIVE_BITMAP }
        val d = (n.getLargeIcon()?.loadDrawable(ctx)
            ?: small?.loadDrawable(ctx))
            ?: return null
        val bmp = Bitmap.createBitmap(PX, PX, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, PX, PX); d.draw(Canvas(bmp))
        // use only the arrow's SHAPE: keep each pixel's alpha, paint it white (Maps/skins draw it black,
        // grey or coloured; on the bike's black screen it has to be white to be seen)
        val px = IntArray(PX * PX)
        bmp.getPixels(px, 0, PX, 0, 0, PX, PX)
        for (i in px.indices) px[i] = (px[i] and 0xFF000000.toInt()) or 0x00FFFFFF
        bmp.setPixels(px, 0, PX, 0, 0, PX, PX)
        val png = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        if (BuildConfig.DEBUG) runCatching { java.io.File(ctx.cacheDir, "navarrow.png").writeBytes(png) } // for checking on the bench
        png to direction(bmp)
    }.getOrNull()

    /**
     * Which way the arrow points: where its ink sits in the top half (the head and the turned part),
     * relative to the centre. A straight arrow is balanced; a turn leans clearly to one side.
     */
    fun direction(bmp: Bitmap): Maneuver.Kind {
        var mass = 0.0; var moment = 0.0
        val w = bmp.width; val h = bmp.height
        for (y in 0 until h / 2) for (x in 0 until w) {
            val a = (bmp.getPixel(x, y) ushr 24) / 255.0
            mass += a; moment += a * (x - w / 2.0)
        }
        if (mass < 1) return Maneuver.Kind.NONE
        val lean = moment / mass / w // -0.5 … 0.5
        return when {
            lean < -0.08 -> Maneuver.Kind.LEFT
            lean > 0.08 -> Maneuver.Kind.RIGHT
            else -> Maneuver.Kind.STRAIGHT
        }
    }

    /** Send the picture to the bike in slices (only when it changed; a turn keeps its arrow for a while). */
    fun send(png: ByteArray) {
        val hash = png.contentHashCode()
        if (hash == lastHash) return
        lastHash = hash
        lastPng = png
        queue(png)
    }

    /** Send the current arrow again (the bike just connected). */
    fun resend() { lastPng?.let { queue(it) } }

    private fun queue(png: ByteArray) {
        val slice = (MainState.payload - KEY.length - 16).coerceAtLeast(16)
        val parts = IconChunks.split(png, slice)
        parts.forEachIndexed { i, d -> MainState.bulk.add(AppMessages.iconPart(KEY, i, parts.size, d)) }
        MainState.kick?.invoke()
    }

    fun reset() { lastHash = 0; lastPng = null }
}
