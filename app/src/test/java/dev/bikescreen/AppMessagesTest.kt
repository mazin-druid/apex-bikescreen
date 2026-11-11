package dev.bikescreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppMessagesTest {
    @Test fun entryRoundTrip() {
        val msg = AppMessages.entry(3, 10, "app.revanced.android.youtube", "YouTube ReVanced")
        assertEquals(
            AppMessages.Entry(3, 10, "app.revanced.android.youtube", "YouTube ReVanced"),
            AppMessages.parseEntry(Protocol.decode(msg))
        )
    }

    @Test fun pipeInLabelIsReplaced() {
        val msg = AppMessages.entry(0, 1, "a.b", "Rock|Roll")
        assertEquals("Rock/Roll", AppMessages.parseEntry(Protocol.decode(msg))!!.label)
    }

    @Test fun badEntryIsNull() {
        assertNull(AppMessages.parseEntry(listOf("L", "x", "1", "a", "b")))
        assertNull(AppMessages.parseEntry(listOf("M", "1", "1", "a", "b")))
    }

    @Test fun iconPartRoundTrip() {
        val msg = AppMessages.iconPart("com.x", 2, 5, "QUJD")
        assertEquals(AppMessages.IconPart("com.x", 2, 5, "QUJD"), AppMessages.parseIconPart(Protocol.decode(msg)))
    }

    @Test fun openParse() {
        assertEquals("com.x", AppMessages.parseOpen(AppMessages.open("com.x")))
        assertNull(AppMessages.parseOpen("PLAY"))
        assertNull(AppMessages.parseOpen("O|"))
    }
}
