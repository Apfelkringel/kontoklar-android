package de.kontoklar.app

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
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

    @Test fun parseContentRangeAcceptsOnlyMatchingSatisfiedRanges() {
        listOf(
            "bytes 50-99/100" to ByteRange(50, 99, 100),
            "BYTES 50-99/*" to ByteRange(50, 99, null),
            "bytes 50-50/51" to ByteRange(50, 50, 51)
        ).forEach { (hdr, expected) -> assertEquals(expected, parseContentRange(hdr, 50)) }

        listOf(
            null, "", "bytes */100", "bytes 0-99/100", "bytes 51-99/100", "bytes 50-49/100",
            "bytes 50-79/100", "bytes 50-100/100", "items 50-99/100",
            "bytes 50-${Long.MAX_VALUE}/*", "bytes 50-99999999999999999999999/100"
        ).forEach { hdr -> assertEquals("Must reject $hdr", null, parseContentRange(hdr, 50)) }
    }

    @Test fun missingEmptyOtherReleaseAndRedirectRulesMatch088() {
        val payload = syntheticPayload(128 * 1024, seed = 1)
        val sha = sha256Hex(payload)
        val release = AppRelease("1.1.0", "https://github.com/releases/app.apk", sha, "")
        val partName = "kontoklar-1.1.0-${sha.take(16)}.apk.part"

        // States: missing, empty partial, partial/apk from older release, partial/apk from replaced release under same version.
        val setups = listOf<Pair<String, (File) -> Unit>>(
            "missing" to { },
            "empty" to { dir -> dir.resolve(partName).writeBytes(ByteArray(0)) },
            "other-version" to { dir ->
                dir.resolve("kontoklar-0.9.0.apk").writeText("old")
                dir.resolve("kontoklar-0.9.0-aaaa.apk.part").writeText("old-part")
            },
            "replaced-same-version" to { dir ->
                dir.resolve("kontoklar-1.1.0.apk").writeText("old-verified")
                dir.resolve("kontoklar-1.1.0-0000000000000000.apk.part").writeBytes(syntheticPayload(32 * 1024, seed = 9))
            }
        )
        for ((label, setup) in setups) {
            withLocalServer(payload) { cache, server ->
                val updates = cache.resolve("updates").apply { mkdirs() }
                setup(updates)
                val progress = mutableListOf<Int>()
                val file = runBlocking { downloadVerifiedApk(cache, release, server.connect) { progress += it } }
                assertArrayEquals("State $label", payload, file.readBytes())
                assertEquals(listOf("kontoklar-1.1.0.apk"), updates.list().orEmpty().toList())
                assertEquals(null, server.assetRequests.single().headers["range"])
                assertEquals(100, progress.last())
                assertTrue(progress.zipWithNext().all { (a, b) -> a <= b })
            }
        }

        // Disallowed/HTTP redirects and server-side wrong checksum still fail identically to 0.88.0.
        withLocalServer(payload) { cache, server ->
            val updates = cache.resolve("updates").apply { mkdirs() }
            for (badTarget in listOf("https://example.com/app.apk", "http://release-assets.githubusercontent.com/app.apk")) {
                server.redirectLocation = badTarget
                assertTrue(runCatching { runBlocking { downloadVerifiedApk(cache, release, server.connect) } }.isFailure)
            }
            assertEquals(0, server.assetRequests.size)

            server.redirectLocation = DEFAULT_ASSET_URL
            val err = runCatching { runBlocking { downloadVerifiedApk(cache, release.copy(sha256 = "0".repeat(64)), server.connect) } }.exceptionOrNull()
            assertTrue(err is IllegalArgumentException)
            assertEquals(emptyList<String>(), updates.list().orEmpty().toList())
        }
    }

    @Test fun resumesAfterBreaksAt1_50_90_99PercentHardResetAndExactEnd() {
        val payload = syntheticPayload(200 * 1024, seed = 11)
        val release = AppRelease("1.1.0", "https://github.com/releases/app.apk", sha256Hex(payload), "")

        for ((percent, hardReset) in listOf(1 to false, 50 to false, 90 to false, 99 to false, 50 to true)) {
            val dropAt = (payload.size.toLong() * percent) / 100L
            withLocalServer(payload) { cache, server ->
                val prefixRead = CountDownLatch(1)
                val call = AtomicInteger(0)
                server.assetBehavior = {
                    if (call.getAndIncrement() == 0) {
                        AssetPlan(dropAfterBytes = dropAt, hardReset = hardReset, waitBeforeDrop = if (hardReset) prefixRead else null)
                    } else AssetPlan()
                }
                assertTrue("Break at $percent% (rst=$hardReset) must fail", runCatching {
                    runBlocking {
                        downloadVerifiedApk(cache, release, server.connect) { pct -> if (pct >= 25) prefixRead.countDown() }
                    }
                }.isFailure)

                val part = cache.resolve("updates").listFiles().orEmpty().single { it.name.endsWith(".apk.part") }
                val saved = part.length()
                if (!hardReset) assertEquals(dropAt, saved) else assertTrue(saved in 1L until payload.size.toLong())
                assertFalse(cache.resolve("updates/kontoklar-1.1.0.apk").exists())

                val progress = mutableListOf<Int>()
                val finished = runBlocking { downloadVerifiedApk(cache, release, server.connect) { progress += it } }
                assertArrayEquals(payload, finished.readBytes())
                assertEquals(listOf("kontoklar-1.1.0.apk"), cache.resolve("updates").list().orEmpty().toList())
                assertEquals("bytes=$saved-", server.redirectRequests[1].headers["range"])
                assertEquals("bytes=$saved-", server.assetRequests[1].headers["range"])
                if (!hardReset) {
                    assertEquals(payload.size.toLong(), server.totalAssetBodyBytesSent.get())
                    assertEquals(percent, progress.first())
                }
                assertEquals(100, progress.last())
                assertTrue(progress.zipWithNext().all { (a, b) -> a < b })
            }
        }

        // Complete partial (break exactly at end): next attempt gets 416, checks full SHA-256, promotes with 0 extra body bytes.
        withLocalServer(payload) { cache, server ->
            val call = AtomicInteger(0)
            server.assetBehavior = { if (call.getAndIncrement() == 0) AssetPlan(chunkedMissingTerminator = true) else AssetPlan() }
            assertTrue(runCatching { runBlocking { downloadVerifiedApk(cache, release, server.connect) } }.isFailure)
            assertEquals(payload.size.toLong(), cache.resolve("updates").listFiles().orEmpty().single().length())

            val progress = mutableListOf<Int>()
            val finished = runBlocking { downloadVerifiedApk(cache, release, server.connect) { progress += it } }
            assertArrayEquals(payload, finished.readBytes())
            assertEquals(listOf(100), progress)
            assertEquals(payload.size.toLong(), server.totalAssetBodyBytesSent.get())
        }
    }

    @Test fun continuedFailureDiscardsPartialAndRecoversInSameAttemptOnce() {
        val payload = syntheticPayload(100 * 1024, seed = 14)
        val sha = sha256Hex(payload)
        val release = AppRelease("1.1.0", "https://github.com/releases/app.apk", sha, "")
        val partName = "kontoklar-1.1.0-${sha.take(16)}.apk.part"
        val half = 50 * 1024L

        // Every bad server answer on Range (refused, wrong 206 Content-Range/Content-Length, or 200 ignoring Range) finishes in the SAME attempt.
        val rangeFailurePlans = listOf(
            "ignore-200" to AssetPlan(ignoreRange = true),
            "refused-400" to AssetPlan(overrideStatus = 400),
            "refused-403" to AssetPlan(overrideStatus = 403),
            "refused-416" to AssetPlan(overrideStatus = 416, overrideContentRange = "bytes */${payload.size}"),
            "refused-404" to AssetPlan(overrideStatus = 404),
            "refused-429" to AssetPlan(overrideStatus = 429),
            "refused-500" to AssetPlan(overrideStatus = 500),
            "refused-501" to AssetPlan(overrideStatus = 501),
            "206-no-cr" to AssetPlan(overrideStatus = 206, omitContentRange = true),
            "206-start-0" to AssetPlan(overrideStatus = 206, overrideContentRange = "bytes 0-${payload.size - 1}/${payload.size}"),
            "206-start-off" to AssetPlan(overrideStatus = 206, overrideContentRange = "bytes ${half + 1}-${payload.size - 1}/${payload.size}"),
            "206-star-cr" to AssetPlan(overrideStatus = 206, overrideContentRange = "bytes */${payload.size}"),
            "206-short-end" to AssetPlan(overrideStatus = 206, overrideContentRange = "bytes $half-${payload.size - 2}/${payload.size}"),
            "206-bad-len" to AssetPlan(overrideStatus = 206, overrideContentRange = "bytes $half-${payload.size - 1}/${payload.size}", overrideContentLength = 10L)
        )
        for ((label, badPlan) in rangeFailurePlans) {
            withLocalServer(payload) { cache, server ->
                cache.resolve("updates").apply { mkdirs() }.resolve(partName).writeBytes(payload.copyOfRange(0, half.toInt()))
                server.assetBehavior = { req -> if (req.headers["range"] != null) badPlan else AssetPlan() }

                val file = runBlocking { downloadVerifiedApk(cache, release, server.connect) }
                assertArrayEquals("Recovery failed for $label", payload, file.readBytes())
                assertEquals(listOf("kontoklar-1.1.0.apk"), cache.resolve("updates").list().orEmpty().toList())
                val expectedReqs = if (label == "ignore-200") 1 else 2
                assertEquals("Request count for $label", expectedReqs, server.assetRequests.size)
            }
        }

        // Bad local partial states: longer than expected, oversized (>150 MiB), damaged bytes, read-only file, unreadable file, directory -> all recover in the SAME attempt.
        val badPartStates = listOf<Pair<String, (File) -> Unit>>(
            "longer" to { f -> f.writeBytes(syntheticPayload(payload.size + 4096, seed = 99)) },
            "oversized" to { f -> RandomAccessFile(f, "rw").use { it.setLength(150L * 1024 * 1024 + 4096) } },
            "damaged" to { f ->
                val bad = payload.copyOfRange(0, half.toInt()).also { it[100] = (it[100].toInt() xor 0xFF).toByte() }
                f.writeBytes(bad)
            },
            "not-writable" to { f -> f.writeBytes(payload.copyOfRange(0, half.toInt())); f.setWritable(false) },
            "unreadable" to { f -> f.writeBytes(payload.copyOfRange(0, half.toInt())); f.setReadable(false) },
            "directory" to { f -> f.mkdirs(); f.resolve("junk").writeText("x") }
        )
        for ((label, makePart) in badPartStates) {
            withLocalServer(payload) { cache, server ->
                val part = cache.resolve("updates").apply { mkdirs() }.resolve(partName)
                makePart(part)
                try {
                    val file = runBlocking { downloadVerifiedApk(cache, release, server.connect) }
                    assertArrayEquals("Bad partial state $label", payload, file.readBytes())
                    assertEquals(listOf("kontoklar-1.1.0.apk"), cache.resolve("updates").list().orEmpty().toList())
                } finally {
                    part.setReadable(true); part.setWritable(true)
                }
            }
        }

        // Never more than one restart per attempt: persistent 416, persistent bad 206, or persistent bad server checksum stops cleanly with exact 0.88.0 errors.
        for ((label, plan) in listOf(
            "always-416" to AssetPlan(overrideStatus = 416, overrideContentRange = "bytes */${payload.size}"),
            "always-206" to AssetPlan(overrideStatus = 206, omitContentRange = true)
        )) {
            withLocalServer(payload) { cache, server ->
                val part = cache.resolve("updates").apply { mkdirs() }.resolve(partName).apply { writeBytes(payload.copyOfRange(0, half.toInt())) }
                server.assetBehavior = { plan }
                assertTrue("Persistent $label must fail", runCatching { runBlocking { downloadVerifiedApk(cache, release, server.connect) } }.isFailure)
                assertEquals("At most 1 restart (2 requests) for $label", 2, server.assetRequests.size)
                assertFalse(part.exists())
                assertFalse(cache.resolve("updates/kontoklar-1.1.0.apk").exists())
                // Second attempt once server is healthy succeeds.
                server.assetBehavior = { AssetPlan() }
                assertArrayEquals(payload, runBlocking { downloadVerifiedApk(cache, release, server.connect) }.readBytes())
            }
        }

        // Server itself serves wrong bytes -> checksum still rejects on restart and deletes partial; second attempt when server is fixed succeeds.
        withLocalServer(syntheticPayload(payload.size, seed = 77)) { cache, server ->
            cache.resolve("updates").apply { mkdirs() }.resolve(partName).writeBytes(payload.copyOfRange(0, half.toInt()))
            val err = runCatching { runBlocking { downloadVerifiedApk(cache, release, server.connect) } }.exceptionOrNull()
            assertTrue(err is IllegalArgumentException)
            assertEquals(2, server.assetRequests.size)
            assertEquals(emptyList<String>(), cache.resolve("updates").list().orEmpty().toList())

            server.payload = payload
            assertArrayEquals(payload, runBlocking { downloadVerifiedApk(cache, release, server.connect) }.readBytes())
        }

        // Temporary 503 outage must NOT discard a valid partial file; next attempt resumes.
        withLocalServer(payload) { cache, server ->
            val part = cache.resolve("updates").apply { mkdirs() }.resolve(partName).apply { writeBytes(payload.copyOfRange(0, half.toInt())) }
            server.assetBehavior = { AssetPlan(overrideStatus = 503) }
            assertTrue(runCatching { runBlocking { downloadVerifiedApk(cache, release, server.connect) } }.isFailure)
            assertTrue("Partial must survive 503 outage", part.exists())
            assertEquals("Resume + single fresh attempt only", 2, server.assetRequests.size)

            server.assetBehavior = { AssetPlan() }
            assertArrayEquals(payload, runBlocking { downloadVerifiedApk(cache, release, server.connect) }.readBytes())
            assertEquals("bytes=$half-", server.assetRequests[2].headers["range"])
        }
    }

    @Test fun unwritableDirNoSpaceLeftAndAppKilledWhileWriting() {
        val payload = syntheticPayload(128 * 1024, seed = 22)
        val sha = sha256Hex(payload)
        val release = AppRelease("1.1.0", "https://github.com/releases/app.apk", sha, "")
        val partName = "kontoklar-1.1.0-${sha.take(16)}.apk.part"
        val half = 64 * 1024

        // Unwritable partial + unwritable updates dir (neither delete nor write possible): same IOException as 0.88.0; second attempt once writable succeeds.
        withLocalServer(payload) { cache, server ->
            val updates = cache.resolve("updates").apply { mkdirs() }
            val part = updates.resolve(partName).apply { writeBytes(payload.copyOfRange(0, half)) }
            part.setWritable(false)
            updates.setWritable(false)
            try {
                if (!updates.canWrite() && !part.canWrite()) {
                    val err = runCatching { runBlocking { downloadVerifiedApk(cache, release, server.connect) } }.exceptionOrNull()
                    assertTrue("Expected IOException when partial and updates dir are read-only, got $err", err is IOException)
                    assertFalse(updates.resolve("kontoklar-1.1.0.apk").exists())
                }
            } finally {
                updates.setWritable(true)
                part.setWritable(true)
            }
            assertArrayEquals(payload, runBlocking { downloadVerifiedApk(cache, release, server.connect) }.readBytes())
        }

        // No space left on device (ENOSPC): fails with IOException like 0.88.0, deletes partial so disk is not wedged, second attempt succeeds once space is free.
        withLocalServer(payload) { cache, server ->
            val updates = cache.resolve("updates").apply { mkdirs() }
            val part = updates.resolve(partName).apply { writeBytes(payload.copyOfRange(0, half)) }
            val diskFull = AtomicBoolean(true)
            val spaceOutput: (File, Boolean) -> OutputStream = { file, append ->
                val delegate = FileOutputStream(file, append)
                object : OutputStream() {
                    override fun write(b: Int) { if (diskFull.get()) throw IOException("No space left on device"); delegate.write(b) }
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        if (diskFull.get()) throw IOException("No space left on device")
                        delegate.write(b, off, len)
                    }
                    override fun flush() = delegate.flush()
                    override fun close() = delegate.close()
                }
            }
            val err = runCatching { runBlocking { downloadVerifiedApk(cache, release, server.connect, spaceOutput) } }.exceptionOrNull()
            assertTrue("Expected ENOSPC IOException, got $err", err is IOException && err.message == "No space left on device")
            assertEquals("Resume + single fresh attempt only", 2, server.assetRequests.size)
            assertFalse("Must not leave partial wedged on full disk", part.exists())

            diskFull.set(false)
            assertArrayEquals(payload, runBlocking { downloadVerifiedApk(cache, release, server.connect, spaceOutput) }.readBytes())
        }

        // App killed while writing: (a) truncated clean prefix resumes via Range; (b) torn write with garbage tail self-heals via single fresh restart.
        withLocalServer(payload) { cache, server ->
            val part = cache.resolve("updates").apply { mkdirs() }.resolve(partName)
            FileOutputStream(part).use { out -> out.write(payload, 0, half); out.flush() } // abrupt stop without rename
            assertArrayEquals(payload, runBlocking { downloadVerifiedApk(cache, release, server.connect) }.readBytes())
            assertEquals(1, server.assetRequests.size)
            assertEquals("bytes=$half-", server.assetRequests.single().headers["range"])
        }
        withLocalServer(payload) { cache, server ->
            val part = cache.resolve("updates").apply { mkdirs() }.resolve(partName)
            val torn = payload.copyOfRange(0, half).also { it.fill(0, half - 512, half) } // zeroed crash tail
            part.writeBytes(torn)
            assertArrayEquals(payload, runBlocking { downloadVerifiedApk(cache, release, server.connect) }.readBytes())
            assertEquals(listOf("bytes=$half-", null), server.assetRequests.map { it.headers["range"] })
        }
    }

    @Test fun concurrentDownloadsAndCancelSerializeViaMutex() {
        val payload = syntheticPayload(256 * 1024, seed = 20)
        val sha = sha256Hex(payload)
        val release = AppRelease("1.1.0", "https://github.com/releases/app.apk", sha, "")
        val partName = "kontoklar-1.1.0-${sha.take(16)}.apk.part"

        // Two downloads at once: mutex serializes them; second reuses verified APK with 0 extra requests.
        withLocalServer(payload) { cache, server ->
            cache.resolve("updates").apply { mkdirs() }.resolve(partName).writeBytes(payload.copyOfRange(0, 64 * 1024))
            val firstInFlight = CountDownLatch(1)
            val allowFinish = CountDownLatch(1)
            server.assetBehavior = { AssetPlan(pauseAfterBytes = 64 * 1024L, onPaused = firstInFlight, resumeGate = allowFinish) }
            val active = AtomicInteger(0)
            val maxConcurrent = AtomicInteger(0)
            val connect = trackConcurrency(server.connect, active, maxConcurrent)

            runBlocking {
                val results = CopyOnWriteArrayList<ByteArray>()
                val j1 = launch(Dispatchers.IO) { results += downloadVerifiedApk(cache, release, connect).readBytes() }
                assertTrue(firstInFlight.await(5, TimeUnit.SECONDS))
                val j2 = launch(Dispatchers.IO) { results += downloadVerifiedApk(cache, release, connect).readBytes() }
                allowFinish.countDown()
                j1.join(); j2.join()

                assertEquals(1, maxConcurrent.get())
                assertEquals(1, server.assetRequests.size)
                assertEquals(2, results.size)
                results.forEach { assertArrayEquals(payload, it) }
            }
        }

        // Cancelled download finishes closing before next starts, keeps partial, and next resumes via Range.
        withLocalServer(payload) { cache, server ->
            val wrotePrefix = CountDownLatch(1)
            val releaseServer = CountDownLatch(1)
            val call = AtomicInteger(0)
            server.assetBehavior = {
                if (call.getAndIncrement() == 0) AssetPlan(pauseAfterBytes = 128 * 1024L, resumeGate = releaseServer)
                else AssetPlan()
            }
            val active = AtomicInteger(0)
            val maxConcurrent = AtomicInteger(0)
            val connect = trackConcurrency(server.connect, active, maxConcurrent)

            runBlocking {
                var firstError: Throwable? = null
                val first = launch(Dispatchers.IO) {
                    firstError = runCatching {
                        downloadVerifiedApk(cache, release, connect) { pct -> if (pct >= 25) wrotePrefix.countDown() }
                    }.exceptionOrNull()
                }
                assertTrue(wrotePrefix.await(5, TimeUnit.SECONDS))
                first.cancel()
                val secondBytes = CopyOnWriteArrayList<ByteArray>()
                val second = launch(Dispatchers.IO) { secondBytes += downloadVerifiedApk(cache, release, connect).readBytes() }
                releaseServer.countDown()
                first.join(); second.join()

                assertTrue(firstError is CancellationException)
                assertEquals(1, maxConcurrent.get())
                assertArrayEquals(payload, secondBytes.single())
                val range = server.assetRequests[1].headers["range"]
                val resumedFrom = range?.removePrefix("bytes=")?.removeSuffix("-")?.toLongOrNull() ?: 0L
                assertTrue("Expected Range resume after cancel, got $range", resumedFrom in 1L until payload.size.toLong())
            }
        }
    }

    @Test fun flakyLineDroppingEvery5MbFinishesInFiveAttempts() {
        val totalBytes = 25L * 1024 * 1024
        val dropEvery = 5L * 1024 * 1024
        val pattern = syntheticPayload(64 * 1024, seed = 21)
        val release = AppRelease("1.1.0", "https://github.com/releases/app.apk", sha256PatternHex(pattern, totalBytes), "")
        withLocalServer(pattern = pattern, patternTotalBytes = totalBytes) { cache, server ->
            server.assetBehavior = { req ->
                val start = req.headers["range"]?.removePrefix("bytes=")?.substringBefore("-")?.toLongOrNull() ?: 0L
                if (totalBytes - start > dropEvery) AssetPlan(dropAfterBytes = dropEvery) else AssetPlan()
            }
            var finished: File? = null
            var attempts = 0
            while (finished == null && attempts < 10) {
                attempts++
                finished = runCatching { runBlocking { downloadVerifiedApk(cache, release, server.connect) } }.getOrNull()
            }
            assertEquals(5, attempts)
            assertEquals(totalBytes, finished?.length())
            assertEquals(totalBytes, server.totalAssetBodyBytesSent.get())
            assertEquals(
                listOf(null, "bytes=5242880-", "bytes=10485760-", "bytes=15728640-", "bytes=20971520-"),
                server.assetRequests.map { it.headers["range"] }
            )
            assertEquals(listOf("kontoklar-1.1.0.apk"), cache.resolve("updates").list().orEmpty().toList())
        }
    }

    @Test fun limitOf150MbCountsWholeFile() {
        val sha = "1".repeat(64)
        val max = 150L * 1024 * 1024
        val oneMb = 1024L * 1024L
        data class LimitCase(val existing: Long, val rangeCr: String?, val rangeLen: Long, val rangeStream: Long, val freshLen: Long, val freshStream: Long)
        val cases = listOf(
            LimitCase(0L, null, -1L, 0L, max + 1024, max + 1024),
            LimitCase(oneMb, "bytes $oneMb-$max/${max + 1}", max + 1 - oneMb, 0L, max + 1, 0L),
            LimitCase(oneMb, "bytes $oneMb-${oneMb + 1024}/*", -1L, max - oneMb + 64 * 1024, max + 1, 0L)
        )
        for (case in cases) {
            val cache = Files.createTempDirectory("updates-limit").toFile()
            try {
                val updates = cache.resolve("updates").apply { mkdirs() }
                if (case.existing > 0L) updates.resolve("kontoklar-1.1.0-${sha.take(16)}.apk.part").writeBytes(ByteArray(case.existing.toInt()))
                val served = AtomicLong(0)
                val connect: (URL) -> HttpURLConnection = { url ->
                    object : HttpURLConnection(url) {
                        private var hasRange = false
                        override fun setRequestProperty(key: String?, value: String?) {
                            super.setRequestProperty(key, value)
                            if (key.equals("Range", ignoreCase = true)) hasRange = true
                        }
                        override fun connect() { connected = true }
                        override fun disconnect() = Unit
                        override fun usingProxy() = false
                        override fun getResponseCode(): Int { connect(); return if (hasRange) 206 else 200 }
                        override fun getHeaderField(name: String?): String? =
                            case.rangeCr.takeIf { hasRange && name.equals("Content-Range", ignoreCase = true) }
                        override fun getContentLengthLong(): Long = if (hasRange) case.rangeLen else case.freshLen
                        override fun getInputStream(): InputStream = object : InputStream() {
                            private var remaining = if (hasRange) case.rangeStream else case.freshStream
                            override fun read(): Int = if (remaining-- > 0) 0 else -1
                            override fun read(b: ByteArray, off: Int, len: Int): Int {
                                if (remaining <= 0) return -1
                                val n = minOf(len.toLong(), remaining).toInt()
                                b.fill(0, off, off + n)
                                remaining -= n
                                served.addAndGet(n.toLong())
                                return n
                            }
                        }
                    }
                }
                val failure = runCatching {
                    runBlocking { downloadVerifiedApk(cache, AppRelease("1.1.0", "https://github.com/app.apk", sha, ""), connect) }
                }.exceptionOrNull()
                assertTrue(failure is IllegalArgumentException)
                assertTrue(failure?.message.orEmpty().contains("groß"))
                assertTrue(served.get() < max)
                assertEquals(emptyList<String>(), updates.list().orEmpty().toList())
            } finally {
                cache.deleteRecursively()
            }
        }
    }

    private fun trackConcurrency(
        delegate: (URL) -> HttpURLConnection,
        active: AtomicInteger,
        maxConcurrent: AtomicInteger
    ): (URL) -> HttpURLConnection = { url ->
        val raw = delegate(url)
        if (url.host != "release-assets.githubusercontent.com") raw else object : HttpURLConnection(url) {
            private var counted = false
            override fun connect() = raw.connect()
            override fun setRequestProperty(key: String?, value: String?) = raw.setRequestProperty(key, value)
            override fun setInstanceFollowRedirects(followRedirects: Boolean) { raw.instanceFollowRedirects = followRedirects }
            override fun getResponseCode(): Int {
                if (!counted) {
                    counted = true
                    maxConcurrent.accumulateAndGet(active.incrementAndGet(), ::maxOf)
                }
                return raw.responseCode
            }
            override fun getHeaderField(name: String?): String? = raw.getHeaderField(name)
            override fun getContentLengthLong(): Long = raw.contentLengthLong
            override fun getInputStream(): InputStream = raw.inputStream
            override fun usingProxy(): Boolean = raw.usingProxy()
            override fun disconnect() {
                if (counted) {
                    counted = false
                    active.decrementAndGet()
                }
                raw.disconnect()
            }
        }
    }

    private fun withLocalServer(
        payload: ByteArray = ByteArray(0),
        pattern: ByteArray? = null,
        patternTotalBytes: Long = 0L,
        block: (File, LocalUpdateServer) -> Unit
    ) {
        val cache = Files.createTempDirectory("updates").toFile()
        val server = LocalUpdateServer(payload, pattern, patternTotalBytes)
        try {
            block(cache, server)
        } finally {
            server.close()
            cache.deleteRecursively()
        }
    }

    private data class RecordedRequest(val method: String, val path: String, val headers: Map<String, String>)

    private data class AssetPlan(
        val dropAfterBytes: Long = -1L,
        val hardReset: Boolean = false,
        val waitBeforeDrop: CountDownLatch? = null,
        val ignoreRange: Boolean = false,
        val chunkedMissingTerminator: Boolean = false,
        val overrideStatus: Int? = null,
        val omitContentRange: Boolean = false,
        val overrideContentRange: String? = null,
        val overrideContentLength: Long? = null,
        val pauseAfterBytes: Long = -1L,
        val onPaused: CountDownLatch? = null,
        val resumeGate: CountDownLatch? = null
    )

    private class LocalUpdateServer(
        @Volatile var payload: ByteArray = ByteArray(0),
        private val pattern: ByteArray? = null,
        private val patternTotalBytes: Long = 0L,
        @Volatile var redirectLocation: String = DEFAULT_ASSET_URL,
        @Volatile var assetBehavior: (RecordedRequest) -> AssetPlan = { AssetPlan() }
    ) {
        private val redirectSocket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        private val assetSocket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        @Volatile private var running = true

        val redirectRequests = CopyOnWriteArrayList<RecordedRequest>()
        val assetRequests = CopyOnWriteArrayList<RecordedRequest>()
        val totalAssetBodyBytesSent = AtomicLong(0)

        private val redirectThread = Thread({ acceptLoop(redirectSocket, true) }, "test-redirect").apply { isDaemon = true; start() }
        private val assetThread = Thread({ acceptLoop(assetSocket, false) }, "test-asset").apply { isDaemon = true; start() }

        val connect: (URL) -> HttpURLConnection = { url ->
            val port = when (url.host.lowercase()) {
                "github.com" -> redirectSocket.localPort
                "release-assets.githubusercontent.com" -> assetSocket.localPort
                else -> throw IOException("Unexpected host ${url.host}")
            }
            URL("http://127.0.0.1:$port${url.file}").openConnection() as HttpURLConnection
        }

        private fun acceptLoop(server: ServerSocket, isRedirect: Boolean) {
            while (running) {
                val client = try { server.accept() } catch (_: IOException) { break }
                Thread({ client.use { handleClient(it, isRedirect) } }, "test-http").apply { isDaemon = true; start() }
            }
        }

        private fun handleClient(socket: Socket, isRedirect: Boolean) {
            socket.tcpNoDelay = true
            val input = socket.getInputStream()
            val parts = (readAsciiLine(input) ?: return).split(' ')
            if (parts.size < 2) return
            val headers = linkedMapOf<String, String>()
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
            }
            val request = RecordedRequest(parts[0], parts[1], headers)
            val output = BufferedOutputStream(socket.getOutputStream())
            if (isRedirect) {
                redirectRequests += request
                output.write("HTTP/1.1 302 Found\r\nLocation: $redirectLocation\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                output.flush()
                return
            }
            assetRequests += request
            val plan = assetBehavior(request)
            val totalSize = if (pattern != null) patternTotalBytes else payload.size.toLong()
            val requestedRangeStart = if (plan.ignoreRange) null else {
                headers["range"]?.takeIf { it.startsWith("bytes=") }?.removePrefix("bytes=")?.substringBefore("-")?.toLongOrNull()
            }
            if (plan.overrideStatus != null && plan.overrideStatus !in 200..299) {
                val cr = plan.overrideContentRange?.let { "Content-Range: $it\r\n" }.orEmpty()
                output.write("HTTP/1.1 ${plan.overrideStatus} Error\r\n${cr}Content-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                output.flush()
                return
            }
            if (requestedRangeStart != null && requestedRangeStart >= totalSize && plan.overrideStatus == null) {
                output.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$totalSize\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                output.flush()
                return
            }
            val startOffset = when {
                plan.overrideStatus == 206 -> requestedRangeStart?.coerceIn(0L, totalSize) ?: 0L
                requestedRangeStart != null -> requestedRangeStart
                else -> 0L
            }
            val status = plan.overrideStatus ?: if (requestedRangeStart != null) 206 else 200
            val bodyLen = (totalSize - startOffset).coerceAtLeast(0L)
            if (plan.chunkedMissingTerminator) {
                output.write("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nAccept-Ranges: bytes\r\nConnection: close\r\n\r\n${bodyLen.toString(16)}\r\n".toByteArray(Charsets.US_ASCII))
                writeRange(output, startOffset, bodyLen)
                output.write("\r\n".toByteArray(Charsets.US_ASCII))
                output.flush()
                totalAssetBodyBytesSent.addAndGet(bodyLen)
                return
            }
            val hdr = buildString {
                append("HTTP/1.1 ").append(status).append(if (status == 206) " Partial Content" else " OK").append("\r\n")
                append("Accept-Ranges: bytes\r\n")
                append("Content-Length: ").append(plan.overrideContentLength ?: bodyLen).append("\r\n")
                if (status == 206 && !plan.omitContentRange) {
                    append("Content-Range: ").append(plan.overrideContentRange ?: "bytes $startOffset-${totalSize - 1}/$totalSize").append("\r\n")
                }
                append("Connection: close\r\n\r\n")
            }
            output.write(hdr.toByteArray(Charsets.US_ASCII))
            output.flush()

            val toWrite = if (plan.dropAfterBytes >= 0L) minOf(bodyLen, plan.dropAfterBytes) else bodyLen
            var sent = 0L
            var paused = false
            try {
                while (sent < toWrite) {
                    var step = minOf(16L * 1024L, toWrite - sent)
                    if (!paused && plan.pauseAfterBytes >= 0L && sent + step > plan.pauseAfterBytes) {
                        step = (plan.pauseAfterBytes - sent).coerceAtLeast(1L)
                    }
                    writeRange(output, startOffset + sent, step)
                    output.flush()
                    sent += step
                    totalAssetBodyBytesSent.addAndGet(step)
                    if (!paused && plan.pauseAfterBytes >= 0L && sent >= plan.pauseAfterBytes) {
                        paused = true
                        plan.onPaused?.countDown()
                        plan.resumeGate?.await(5, TimeUnit.SECONDS)
                    }
                }
            } catch (_: IOException) {
                return
            }
            plan.waitBeforeDrop?.await(5, TimeUnit.SECONDS)
            if (plan.hardReset && plan.dropAfterBytes in 0L until bodyLen) runCatching { socket.setSoLinger(true, 0) }
        }

        private fun writeRange(output: BufferedOutputStream, start: Long, length: Long) {
            val pat = pattern ?: return output.write(payload, start.toInt(), length.toInt())
            var remaining = length
            var pos = start
            while (remaining > 0L) {
                val off = (pos % pat.size).toInt()
                val step = minOf(remaining, (pat.size - off).toLong()).toInt()
                output.write(pat, off, step)
                pos += step
                remaining -= step
            }
        }

        private fun readAsciiLine(input: InputStream): String? {
            val sb = StringBuilder()
            var any = false
            while (true) {
                val b = input.read()
                if (b < 0) return if (any) sb.toString() else null
                any = true
                if (b == '\n'.code) break
                if (b != '\r'.code) sb.append(b.toChar())
            }
            return sb.toString()
        }

        fun close() {
            running = false
            runCatching { redirectSocket.close() }
            runCatching { assetSocket.close() }
            redirectThread.join(1000)
            assetThread.join(1000)
        }
    }

    private fun syntheticPayload(size: Int, seed: Int): ByteArray = ByteArray(size) { i ->
        ((i * 31 + seed * 17 + (i ushr 8) * 13) and 0xFF).toByte()
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun sha256PatternHex(pattern: ByteArray, totalBytes: Long): String {
        val md = MessageDigest.getInstance("SHA-256")
        var remaining = totalBytes
        while (remaining > 0L) {
            val step = minOf(remaining, pattern.size.toLong()).toInt()
            md.update(pattern, 0, step)
            remaining -= step
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val DEFAULT_ASSET_URL = "https://release-assets.githubusercontent.com/assets/app.apk"
    }
}
