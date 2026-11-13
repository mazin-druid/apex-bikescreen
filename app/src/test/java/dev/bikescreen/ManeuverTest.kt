package dev.bikescreen

import org.junit.Assert.assertEquals
import org.junit.Test

class ManeuverTest {
    @Test fun distanceInTitle() {
        assertEquals(
            Maneuver.Step("200 m", "Turn right onto Main St", Maneuver.Kind.RIGHT),
            Maneuver.parse("200 m", "Turn right onto Main St")
        )
    }

    @Test fun distanceInText() {
        assertEquals(
            Maneuver.Step("1.2 km", "Turn left", Maneuver.Kind.LEFT),
            Maneuver.parse("Turn left", "1.2 km")
        )
    }

    @Test fun distanceAndInstructionOnOneLine() {
        assertEquals(
            Maneuver.Step("350 ft", "Keep left at the fork", Maneuver.Kind.LEFT),
            Maneuver.parse("350 ft - Keep left at the fork", "")
        )
    }

    @Test fun firstDirectionWordWins() {
        assertEquals(Maneuver.Kind.RIGHT, Maneuver.kind("Turn right onto Left Ave"))
        assertEquals(Maneuver.Kind.LEFT, Maneuver.kind("Turn left onto Right St"))
    }

    @Test fun otherKinds() {
        assertEquals(Maneuver.Kind.STRAIGHT, Maneuver.kind("Head north on Ring Rd"))
        assertEquals(Maneuver.Kind.ROUNDABOUT, Maneuver.kind("At the roundabout, take the 2nd exit"))
        assertEquals(Maneuver.Kind.UTURN, Maneuver.kind("Make a U-turn"))
        assertEquals(Maneuver.Kind.ARRIVE, Maneuver.kind("You have arrived"))
        assertEquals(Maneuver.Kind.NONE, Maneuver.kind("Rerouting…"))
    }

    @Test fun metersFromAnyUnit() {
        assertEquals(200.0, Maneuver.meters("200 m")!!, 0.01)
        assertEquals(1200.0, Maneuver.meters("1.2 km")!!, 0.01)
        assertEquals(1200.0, Maneuver.meters("1,2 km")!!, 0.01)
        assertEquals(106.68, Maneuver.meters("350 ft")!!, 0.01)
        assertEquals(482.8, Maneuver.meters("0.3 mi")!!, 0.1)
        assertEquals(null, Maneuver.meters("Turn left"))
    }

    @Test fun noDistance() {
        assertEquals(
            Maneuver.Step("", "Rerouting…", Maneuver.Kind.NONE),
            Maneuver.parse("Rerouting…", "")
        )
    }

    /** Phrasings Google Maps actually uses (English); each must give the right board. */
    @Test fun googleMapsPhrasings() {
        val cases = mapOf(
            "Turn left onto MG Rd" to Maneuver.Kind.LEFT,
            "Sharp right onto Link Rd" to Maneuver.Kind.RIGHT,
            "Slight left toward Thane" to Maneuver.Kind.LEFT,
            "Keep left at the fork" to Maneuver.Kind.LEFT,
            "Keep right to continue on Western Express Hwy" to Maneuver.Kind.RIGHT,
            "Turn right to stay on LBS Marg" to Maneuver.Kind.RIGHT,
            "Take the ramp on the left to Eastern Express Hwy" to Maneuver.Kind.LEFT,
            "At the roundabout, take the 2nd exit onto JVLR" to Maneuver.Kind.ROUNDABOUT,
            "Make a U-turn" to Maneuver.Kind.UTURN,
            "Your destination is on the right" to Maneuver.Kind.ARRIVE,
            "Head southwest on Kanjur Village Rd" to Maneuver.Kind.STRAIGHT,
            "Head north on Left Bank Rd" to Maneuver.Kind.STRAIGHT,
            "Continue onto Eastern Express Hwy" to Maneuver.Kind.STRAIGHT,
            "Continue straight to stay on LBS Marg" to Maneuver.Kind.STRAIGHT,
            "Merge onto Eastern Express Hwy" to Maneuver.Kind.STRAIGHT,
            "Take the exit toward Thane" to Maneuver.Kind.STRAIGHT,
        )
        cases.forEach { (text, want) -> assertEquals(text, want, Maneuver.kind(text)) }
    }
}
