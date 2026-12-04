package dev.bikescreen

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkTest {
    private val key = ByteArray(16) { it.toByte() }
    private val nm = ByteArray(16) { (it + 40).toByte() }
    private val nb = ByteArray(16) { (it + 90).toByte() }

    @Test fun bothSidesAgreeAndMessagesRoundTrip() {
        // each side can check the other's proof only with the same key
        assertTrue(Link.proof(key, "bike", nm, nb).contentEquals(Link.proof(key, "bike", nm, nb)))
        assertFalse(Link.proof(ByteArray(16), "bike", nm, nb).contentEquals(Link.proof(key, "bike", nm, nb)))

        val main = Link(key, nm, nb, isMain = true)
        val bike = Link(key, nm, nb, isMain = false)
        for (msg in listOf("M|Song|Artist|1", "PING", "H|DIRECT-bs|secret")) {
            assertArrayEquals(msg.toByteArray(), bike.open(main.seal(msg.toByteArray())))
            assertArrayEquals(msg.toByteArray(), main.open(bike.seal(msg.toByteArray())))
        }
    }

    @Test fun tamperedReplayedOrForeignMessagesAreRejected() {
        val main = Link(key, nm, nb, isMain = true)
        val bike = Link(key, nm, nb, isMain = false)
        val sealed = main.seal("ANS".toByteArray())
        val bad = sealed.copyOf().also { it[0] = (it[0] + 1).toByte() }
        assertNull(bike.open(bad))
        val ok = Link(key, nm, nb, isMain = false)
        ok.open(sealed)
        assertNull(ok.open(sealed)) // the same packet twice: replay
        assertNull(Link(ByteArray(16), nm, nb, isMain = false).open(main.seal("ANS".toByteArray()))) // wrong key
        assertNull(bike.open(bike.seal("PLAY".toByteArray()))) // own direction's packet bounced back
    }

    @Test fun undoLetsAFailedSendGoAgain() {
        val main = Link(key, nm, nb, isMain = true)
        val bike = Link(key, nm, nb, isMain = false)
        main.seal("lost".toByteArray()); main.undo() // the radio refused it
        assertArrayEquals("next".toByteArray(), bike.open(main.seal("next".toByteArray())))
    }
}
