package de.kontoklar.app

import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ComdirectSessionAndroidTest {
    private val credentials = ComdirectCredentials("id", "secret")
    private val store = ComdirectCredentialStore(InstrumentationRegistry.getInstrumentation().targetContext)

    private fun waitUntil(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < end) {
            var met = false
            InstrumentationRegistry.getInstrumentation().runOnMainSync { met = condition() }
            if (met) return
            Thread.sleep(50)
        }
        error("Zeitüberschreitung")
    }

    /** Turning the phone recreates the activity. A lost sign-in would waste a TAN request. */
    @Test fun openDialogSurvivesTurningThePhone() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var before: ComdirectSession
            scenario.onActivity { before = ViewModelProvider(it)[ComdirectSession::class.java].apply { open = true } }
            scenario.recreate()
            scenario.onActivity {
                val after = ViewModelProvider(it)[ComdirectSession::class.java]
                assertSame(before, after)
                assertTrue(after.open)
            }
        }
    }

    @Test fun keepsLoadedDataWhenSavingFails() {
        val session = ComdirectSession(ComdirectClient { method, path, _, _ ->
            when {
                path == "/oauth/token" -> ComdirectResponse(200, """{"access_token":"token"}""")
                path.endsWith("/validate") -> ComdirectResponse(201, "{}", """{"id":"1","typ":"P_TAN_PUSH"}""")
                path.endsWith("/sessions") -> ComdirectResponse(200, """[{"identifier":"S"}]""")
                method == "PATCH" || method == "DELETE" -> ComdirectResponse(200, "{}")
                else -> ComdirectResponse(200, """{"paging":{"index":0,"matches":0},"values":[]}""")
            }
        })
        val main = InstrumentationRegistry.getInstrumentation()
        try {
            main.runOnMainSync { session.signIn(credentials, "1", "2", store) }
            waitUntil { !session.busy }
            assertNotNull(session.message, session.login)
            main.runOnMainSync { session.download("") }
            waitUntil { !session.busy }
            main.runOnMainSync { session.save { error("Speicher voll") } }
            assertEquals("Speicher voll", session.message)
            assertNotNull(session.snapshot)
            var saved = 0
            main.runOnMainSync { session.save { saved++ } }
            assertEquals(1, saved)
            assertEquals(null, session.login)
        } finally {
            store.delete()
        }
    }

    @Test fun cancellingEndsTheAccessAtTheBank() {
        val signOuts = AtomicInteger()
        val session = ComdirectSession(ComdirectClient { _, path, _, _ ->
            when {
                path == "/oauth/token" -> ComdirectResponse(200, """{"access_token":"token"}""")
                path == "/oauth/revoke" -> ComdirectResponse(204, "").also { signOuts.incrementAndGet() }
                path.endsWith("/validate") -> ComdirectResponse(201, "{}", """{"id":"1","typ":"P_TAN_PUSH"}""")
                else -> ComdirectResponse(200, """[{"identifier":"S"}]""")
            }
        })
        val main = InstrumentationRegistry.getInstrumentation()
        try {
            main.runOnMainSync { session.signIn(credentials, "1", "2", store) }
            waitUntil { !session.busy }
            assertNotNull(session.message, session.login)
            main.runOnMainSync { session.close() }
            waitUntil { signOuts.get() == 1 }
            assertEquals(null, session.login)
        } finally {
            store.delete()
        }
    }
}
