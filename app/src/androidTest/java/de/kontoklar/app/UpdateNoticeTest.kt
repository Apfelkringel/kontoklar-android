package de.kontoklar.app

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class UpdateNoticeTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var update: AppUpdate

    private fun show(version: String) {
        compose.setContent {
            val scope = rememberCoroutineScope()
            update = remember { AppUpdate(context, scope, mayInstall = { false }) { AppRelease(version, "https://github.com/a.apk", "0".repeat(64), "") } }
            KontoKlarTheme { Column { AppUpdateCard(update) } }
        }
        compose.waitUntil(5_000) { !update.checking && update.latest != null }
    }

    @Test fun aNewerVersionCanBeInstalledAndAsksForPermissionFirst() {
        show("999.0.0")
        var asked = 0
        update.askForPermission = { asked++ }
        compose.onNodeWithText("Update installieren").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(1, asked)
        update.permissionAnswered()
        compose.onNodeWithText("Ohne diese Erlaubnis kann KontoKlar das Update nicht installieren.").assertIsDisplayed()
        compose.onNodeWithText("Update installieren").assertIsDisplayed()
    }

    /** Android 11 ends the app when the permission is granted. The answer then reaches a fresh screen. */
    @Test fun installsAfterThePermissionEvenWhenTheAppWasRestarted() {
        var allowed = 0
        compose.setContent {
            val scope = rememberCoroutineScope()
            update = remember { AppUpdate(context, scope, mayInstall = { allowed++; true }) { AppRelease("999.0.0", "https://example.com/a.apk", "0".repeat(64), "") } }
        }
        compose.runOnIdle { update.permissionAnswered() }
        // The address is refused, which proves that the installation went on by itself.
        compose.waitUntil(5_000) { update.error != null }
        assertEquals(refused, update.error)
        assertEquals(2, allowed)
    }

    @Test fun theCurrentVersionOffersNothing() {
        show(BuildConfig.VERSION_NAME)
        compose.onNodeWithText("Das ist die aktuelle Version").assertIsDisplayed()
        compose.onNodeWithText("Update installieren").assertDoesNotExist()
    }

    private val release = AppRelease("999.0.0", "https://example.com/a.apk", "0".repeat(64), "")
    private val refused = "Die APK-Weiterleitung führt zu einem nicht erlaubten Ziel."

    /** A check may delete downloads, so the installation waits for it. */
    @Test fun anInstallationWaitsForTheRunningCheck() {
        val answers = Channel<AppRelease>(1)
        compose.setContent {
            val scope = rememberCoroutineScope()
            update = remember { AppUpdate(context, scope, mayInstall = { true }) { answers.receive() } }
        }
        compose.runOnIdle { update.check() }
        answers.trySend(release)
        compose.waitUntil(5_000) { update.available != null && !update.checking }
        compose.runOnIdle { update.check(quiet = true); update.install() }
        compose.runOnIdle {
            assertEquals("Lädt …", update.activity)
            assertEquals(null, update.error)
        }
        answers.trySend(release)
        compose.waitUntil(5_000) { update.error != null && update.activity == null }
        assertEquals(refused, update.error)
    }

    @Test fun beingOfflineIsQuietAndNotRetriedAtOnce() {
        var time = 0L
        var attempts = 0
        compose.setContent {
            val scope = rememberCoroutineScope()
            update = remember { AppUpdate(context, scope, mayInstall = { false }, now = { time }) { attempts++; throw IOException("offline") } }
        }
        fun comeBack() { compose.runOnIdle { update.checkNowAndThen() }; compose.waitUntil(5_000) { !update.checking } }
        comeBack(); comeBack()
        assertEquals(1, attempts)
        assertEquals(null, update.error)
        compose.runOnIdle { update.permissionAnswered() }
        time = 16 * 60 * 1000L
        comeBack()
        assertEquals(2, attempts)
        assertEquals("Ohne diese Erlaubnis kann KontoKlar das Update nicht installieren.", update.error)
        compose.runOnIdle { update.check() }
        compose.waitUntil(5_000) { !update.checking }
        assertEquals("Die Suche hat nicht geklappt. Prüfe deine Internetverbindung.", update.error)
    }
}
