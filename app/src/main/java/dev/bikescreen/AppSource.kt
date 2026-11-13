package dev.bikescreen

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import java.io.ByteArrayOutputStream

/** MAIN phone: sends every launchable app (names first, icons after) to the bike screen. */
object AppSource {
    private const val ICON_PX = 48

    fun send(ctx: Context) {
        val pm = ctx.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(launcher, 0)
            .filter { it.activityInfo.packageName != ctx.packageName }
            .distinctBy { it.activityInfo.packageName }
            .map { Triple(it.activityInfo.packageName, it.loadLabel(pm).toString().replace('\n', ' ').replace('\t', ' '), it) }
            .sortedBy { it.second.lowercase() }

        val msgs = ArrayList<String>()
        apps.forEachIndexed { i, (pkg, label, _) -> msgs += AppMessages.entry(i, apps.size, pkg, label) }
        apps.forEach { (pkg, _, info) ->
            // header "I|pkg|nn|nn|" must fit next to the slice in one packet
            val slice = (MainState.payload - pkg.length - 16).coerceAtLeast(16)
            val parts = IconChunks.split(png(info.loadIcon(pm)), slice)
            parts.forEachIndexed { n, d -> msgs += AppMessages.iconPart(pkg, n, parts.size, d) }
        }
        // replace the old app list, but keep the turn arrow's slices (they go out alongside)
        MainState.bulk.removeAll { !it.startsWith("I|#") } // keep live pictures (nav arrow, cover)
        MainState.bulk.addAll(msgs)
        MainState.kick?.invoke()
    }

    private fun png(d: Drawable): ByteArray {
        val bmp = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, ICON_PX, ICON_PX)
        d.draw(Canvas(bmp))
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }
}
