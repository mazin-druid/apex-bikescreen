package dev.bikescreen

import java.util.Base64

/** Icons are too big for one Bluetooth packet, so they travel as base64 slices. Pure Kotlin. */
object IconChunks {
    fun split(png: ByteArray, size: Int): List<String> =
        Base64.getEncoder().encodeToString(png).chunked(size.coerceAtLeast(4))

    /** Collects slices per app and returns the PNG once every slice has arrived. */
    class Assembler {
        private val pending = HashMap<String, Array<String?>>()

        fun add(p: AppMessages.IconPart): ByteArray? {
            if (p.parts <= 0 || p.part !in 0 until p.parts) return null
            var slots = pending.getOrPut(p.pkg) { arrayOfNulls(p.parts) }
            if (slots.size != p.parts) slots = arrayOfNulls<String>(p.parts).also { pending[p.pkg] = it }
            slots[p.part] = p.data
            if (slots.any { it == null }) return null
            pending.remove(p.pkg)
            return runCatching { Base64.getDecoder().decode(slots.joinToString("")) }.getOrNull()
        }
    }
}
