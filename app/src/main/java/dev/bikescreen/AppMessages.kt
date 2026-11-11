package dev.bikescreen

/**
 * Messages that move the main phone's app list to the bike phone. Pure Kotlin (unit-tested).
 *   L|index|total|package|label     one app (index 0 starts a fresh list)
 *   I|package|part|parts|base64     one slice of a 48 px PNG icon
 *   O|package                       bike asks the main phone to open an app
 */
object AppMessages {
    data class Entry(val index: Int, val total: Int, val pkg: String, val label: String)
    data class IconPart(val pkg: String, val part: Int, val parts: Int, val data: String)

    fun entry(index: Int, total: Int, pkg: String, label: String) = Protocol.encode("L", index, total, pkg, label)

    // base64 never contains '|', and can be longer than encode()'s 80-char field limit
    fun iconPart(pkg: String, part: Int, parts: Int, data: String) = "I|$pkg|$part|$parts|$data"

    fun open(pkg: String) = "O|$pkg"

    fun parseEntry(p: List<String>): Entry? {
        if (p.size < 5 || p[0] != "L") return null
        val index = p[1].toIntOrNull() ?: return null
        val total = p[2].toIntOrNull() ?: return null
        return Entry(index, total, p[3], p[4])
    }

    fun parseIconPart(p: List<String>): IconPart? {
        if (p.size < 5 || p[0] != "I") return null
        val part = p[2].toIntOrNull() ?: return null
        val parts = p[3].toIntOrNull() ?: return null
        return IconPart(p[1], part, parts, p[4])
    }

    fun parseOpen(msg: String): String? =
        if (msg.startsWith("O|")) msg.substring(2).takeIf { it.isNotEmpty() } else null
}
