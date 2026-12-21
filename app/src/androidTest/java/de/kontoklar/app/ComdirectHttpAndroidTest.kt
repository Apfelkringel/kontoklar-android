package de.kontoklar.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.net.HttpURLConnection
import java.net.URL
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ComdirectHttpAndroidTest {
    /** The desktop JVM rejects PATCH, which activates the session TAN, so only a device can prove this. */
    @Test fun platformConnectionAcceptsPatch() {
        val connection = URL("https://api.comdirect.de/").openConnection() as HttpURLConnection
        connection.requestMethod = "PATCH"
        assertEquals("PATCH", connection.requestMethod)
    }
}
