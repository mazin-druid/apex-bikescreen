package dev.bikescreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiSaveTest {
    private val ok = -1 // Activity.RESULT_OK
    private val canceled = 0
    private val success = 0 // Settings.ADD_WIFI_RESULT_SUCCESS
    private val exists = 2 // Settings.ADD_WIFI_RESULT_ALREADY_EXISTS

    @Test fun onlyACleanSaveCounts() {
        assertTrue(WifiSave.saved(ok, listOf(success)))
        assertFalse(WifiSave.saved(ok, listOf(exists))) // One UI / a leftover connection: prove it with the camera QR
        assertFalse(WifiSave.saved(canceled, null))
        assertFalse(WifiSave.saved(ok, emptyList()))
    }

    @Test fun wifiQrFieldsAreEscaped() {
        assertEquals("""a\;b\:c\\d\,e\"f""", wifiEscape("""a;b:c\d,e"f"""))
        assertEquals("DIRECT-bs-BikeScreen-bd59", wifiEscape("DIRECT-bs-BikeScreen-bd59"))
    }
}
