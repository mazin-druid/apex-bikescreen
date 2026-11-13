package dev.bikescreen

import android.graphics.Bitmap
import android.media.MediaMetadata
import java.io.ByteArrayOutputStream

/** MAIN phone: the playing song's cover, small JPEG (~5 KB) sent to the bike like the nav arrow. */
object CoverArt {
    const val KEY = "#art" // reserved "package" name in the bike's icon store
    private const val PX = 128
    private var lastHash = 0

    fun send(m: MediaMetadata?) {
        val art = m?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: m?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: m?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON) ?: return
        val small = Bitmap.createScaledBitmap(art, PX, PX, true)
        val jpg = ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
        val hash = jpg.contentHashCode()
        if (hash == lastHash) return // same cover (play/pause, next metadata tick)
        lastHash = hash
        MainState.bulk.removeAll { it.startsWith("I|$KEY|") } // an older cover still queued: drop it
        val parts = IconChunks.split(jpg, (MainState.payload - KEY.length - 16).coerceAtLeast(16))
        parts.forEachIndexed { i, d -> MainState.bulk.add(AppMessages.iconPart(KEY, i, parts.size, d)) }
        MainState.kick?.invoke()
    }

    fun reset() { lastHash = 0 }
}
