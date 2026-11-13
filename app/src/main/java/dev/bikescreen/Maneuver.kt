package dev.bikescreen

/**
 * Turns Google Maps' two notification lines into a road sign: distance, instruction, arrow.
 * Maps puts the distance in either line, sometimes together with the instruction. Pure Kotlin.
 */
object Maneuver {
    enum class Kind { LEFT, RIGHT, STRAIGHT, UTURN, ROUNDABOUT, ARRIVE, NONE }

    data class Step(val distance: String, val instruction: String, val kind: Kind)

    private val DISTANCE = Regex("""^\s*(\d+(?:[.,]\d+)?\s*(?:km|mi|yd|ft|m))\b""", RegexOption.IGNORE_CASE)
    private val LEFT = Regex("""\bleft\b""")
    private val RIGHT = Regex("""\bright\b""")

    fun parse(line1: String, line2: String): Step {
        val m1 = DISTANCE.find(line1)
        val m2 = if (m1 == null) DISTANCE.find(line2) else null
        val match = m1 ?: m2
        if (match == null) {
            val text = listOf(line1, line2).map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ")
            return Step("", text, kind(text))
        }
        val distanceLine = if (m1 != null) line1 else line2
        val otherLine = if (m1 != null) line2 else line1
        val rest = distanceLine.substring(match.range.last + 1).trim(' ', '-', '–', '·', ',', ':')
        val instruction = listOf(rest, otherLine.trim()).filter { it.isNotEmpty() }.joinToString(" ")
        val distance = match.groupValues[1].replace(Regex("""\s+"""), " ")
        return Step(distance, instruction, kind(instruction))
    }

    /** "200 m" → 200.0, "1.2 km" → 1200.0, "350 ft" → 106.68; null if there's no distance. */
    fun meters(distance: String): Double? {
        val m = Regex("""(\d+(?:[.,]\d+)?)\s*(km|mi|yd|ft|m)\b""", RegexOption.IGNORE_CASE).find(distance) ?: return null
        val v = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        return when (m.groupValues[2].lowercase()) {
            "km" -> v * 1000
            "mi" -> v * 1609.344
            "yd" -> v * 0.9144
            "ft" -> v * 0.3048
            else -> v
        }
    }

    fun kind(text: String): Kind {
        val s = text.lowercase()
        return when {
            "u-turn" in s || "uturn" in s -> Kind.UTURN
            "roundabout" in s -> Kind.ROUNDABOUT
            "arriv" in s || "destination" in s -> Kind.ARRIVE
            // the verb decides before any "left"/"right" in a street name ("Head north on Left Bank Rd")
            s.startsWith("head ") || s.startsWith("continue") || s.startsWith("merge") -> Kind.STRAIGHT
            else -> {
                // "Turn right onto Left Ave": the first direction word is the manoeuvre
                val l = LEFT.find(s)?.range?.first ?: Int.MAX_VALUE
                val r = RIGHT.find(s)?.range?.first ?: Int.MAX_VALUE
                when {
                    l < r -> Kind.LEFT
                    r < l -> Kind.RIGHT
                    "straight" in s || "continue" in s || "exit" in s || "merge" in s -> Kind.STRAIGHT
                    else -> Kind.NONE
                }
            }
        }
    }
}
