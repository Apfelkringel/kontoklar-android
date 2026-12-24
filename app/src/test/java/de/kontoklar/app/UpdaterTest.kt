package de.kontoklar.app

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdaterTest {
    @Test fun onlySamePackageWithHigherVersionCodeCanBeInstalled() {
        assertTrue(isInstallablePackageUpdate("de.kontoklar.app", 19, "de.kontoklar.app", 20))
        assertFalse(isInstallablePackageUpdate("de.kontoklar.app", 19, "de.other.app", 20))
        assertFalse(isInstallablePackageUpdate("de.kontoklar.app", 19, "de.kontoklar.app", 19))
        assertFalse(isInstallablePackageUpdate("de.kontoklar.app", 19, "de.kontoklar.app", 18))
        assertFalse(isInstallablePackageUpdate("de.kontoklar.app", 19, null, 20))
    }

    @Test fun signingCertificateSetMustMatchExactlyAndCannotBeEmpty() {
        assertTrue(sameSigningCertificates(setOf("cert-a"), setOf("cert-a")))
        assertFalse(sameSigningCertificates(setOf("cert-a"), setOf("cert-b")))
        assertFalse(sameSigningCertificates(setOf("cert-a", "cert-b"), setOf("cert-a")))
        assertFalse(sameSigningCertificates(emptySet(), emptySet()))
    }

    @Test fun dottedReleaseVersionsCompareNumerically() {
        assertTrue(isNewerVersion("0.20.0", "0.19.0"))
        assertTrue(isNewerVersion("1.0.0", "0.99.99"))
        assertFalse(isNewerVersion("0.19.0", "0.19.0"))
        assertFalse(isNewerVersion("0.18.9", "0.19.0"))
    }

    @Test fun anUpdateThatWasAlreadyLoadedIsNotLoadedAgain() {
        val cache = Files.createTempDirectory("updates").toFile()
        try {
            val updates = cache.resolve("updates").apply { mkdirs() }
            val old = updates.resolve("kontoklar-1.0.0.apk").apply { writeText("old") }
            val loaded = updates.resolve("kontoklar-1.1.0.apk").apply { writeText("abc") }
            // The address is not allowed, so any attempt to load would fail.
            val release = AppRelease("1.1.0", "https://example.com/app.apk", "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", "")
            assertEquals(loaded, runBlocking { downloadVerifiedApk(cache, release) })
            assertFalse(old.exists())
            loaded.writeText("changed")
            assertTrue(runCatching { runBlocking { downloadVerifiedApk(cache, release) } }.isFailure)
        } finally {
            cache.deleteRecursively()
        }
    }

    /** Refuses changes after the answer arrived, as the real connection does. */
    private class Answer(url: URL, private val status: Int, private val location: String?, private val body: String) : HttpURLConnection(url) {
        override fun connect() { connected = true }
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getResponseCode(): Int { connect(); return status }
        override fun getHeaderField(name: String) = location.takeIf { name == "Location" }
        override fun getContentLengthLong() = body.length.toLong()
        override fun getInputStream() = body.byteInputStream()
    }

    @Test fun loadsTheFileThroughTheRedirectOfGithub() {
        val cache = Files.createTempDirectory("updates").toFile()
        try {
            val seen = mutableListOf<Int>()
            val connect = { url: URL ->
                when (url.host) {
                    "github.com" -> Answer(url, 302, "https://release-assets.githubusercontent.com/app.apk", "")
                    "release-assets.githubusercontent.com" -> Answer(url, 200, null, "abc")
                    else -> throw IOException(url.host)
                }
            }
            val release = AppRelease("1.1.0", "https://github.com/app.apk", "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", "")
            assertEquals("abc", runBlocking { downloadVerifiedApk(cache, release, connect) { seen += it } }.readText())
            assertEquals(listOf(100), seen)
            assertTrue(runCatching { runBlocking { downloadVerifiedApk(cache, release.copy(version = "1.2.0", sha256 = "0".repeat(64)), connect) } }.isFailure)
            assertEquals(emptyList<String>(), cache.resolve("updates").list().orEmpty().toList())
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test fun updateRedirectsAreRestrictedToGithubHosts() {
        assertTrue(isAllowedUpdateHost("github.com"))
        assertTrue(isAllowedUpdateHost("release-assets.githubusercontent.com"))
        assertFalse(isAllowedUpdateHost("example.com"))
        assertFalse(isAllowedUpdateHost("api.github.com"))
    }
}
