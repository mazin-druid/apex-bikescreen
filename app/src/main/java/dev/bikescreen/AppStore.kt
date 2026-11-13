package dev.bikescreen

import android.content.Context
import android.content.SharedPreferences
import android.graphics.BitmapFactory
import java.io.File

/** BIKE phone: keeps the main phone's app list, icons, pins and recents across restarts. */
object AppStore {
    private lateinit var dir: File
    private lateinit var prefs: SharedPreferences
    private val assembler = IconChunks.Assembler()
    private var loaded = false

    fun init(ctx: Context) {
        if (loaded) return
        loaded = true
        dir = File(ctx.filesDir, "apps").apply { mkdirs() }
        prefs = ctx.getSharedPreferences("bikescreen", Context.MODE_PRIVATE)
        val list = File(dir, "apps.txt").takeIf { it.exists() }?.readLines().orEmpty().mapNotNull { line ->
            val tab = line.indexOf('\t')
            if (tab > 0) AppCatalog.App(line.substring(0, tab), line.substring(tab + 1)) else null
        }
        BikeState.catalog.load(list)
        prefs.getString("pins", "")!!.split(',').filter { it in BikeState.catalog.apps }
            .forEach { BikeState.catalog.pins.add(it) }
        prefs.getString("recents", "")!!.split(',').filter { it in BikeState.catalog.apps }
            .forEach { BikeState.catalog.recents.addLast(it) }
        list.forEach { app ->
            File(dir, "${app.pkg}.png").takeIf { it.exists() }
                ?.let { BitmapFactory.decodeFile(it.path) }
                ?.let { BikeState.icons[app.pkg] = it }
        }
    }

    /** Handles L/I messages. Returns false for anything else. */
    fun handle(msg: String): Boolean {
        val p = Protocol.decode(msg)
        when (p[0]) {
            "L" -> {
                val e = AppMessages.parseEntry(p) ?: return true
                if (BikeState.catalog.receive(e)) {
                    File(dir, "apps.txt").writeText(BikeState.catalog.sorted().joinToString("\n") { "${it.pkg}\t${it.label}" })
                    savePrefs()
                    BikeState.changed()
                }
            }
            "I" -> {
                val part = AppMessages.parseIconPart(p) ?: return true
                val png = assembler.add(part) ?: return true
                if (!part.pkg.startsWith("#")) File(dir, "${part.pkg}.png").writeBytes(png) // the nav arrow is live-only
                BitmapFactory.decodeByteArray(png, 0, png.size)?.let {
                    BikeState.icons[part.pkg] = it
                    BikeState.changed()
                }
            }
            else -> return false
        }
        return true
    }

    fun savePrefs() {
        prefs.edit()
            .putString("pins", BikeState.catalog.pins.joinToString(","))
            .putString("recents", BikeState.catalog.recents.joinToString(","))
            .apply()
    }
}
